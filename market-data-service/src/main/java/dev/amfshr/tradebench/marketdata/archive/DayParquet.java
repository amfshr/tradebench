package dev.amfshr.tradebench.marketdata.archive;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * The day-export contract (E1-T6): the two files a market-day becomes, written through an in-memory
 * DuckDB (nod ruling 3's fallback — parquet-java needs Hadoop at runtime). Timestamps are UTC
 * ({@code TIMESTAMP WITH TIME ZONE}, microseconds); prices are {@code DECIMAL(18,6)}, exact — a
 * price needing more than six decimals fails the export rather than be rounded; every row carries
 * its source (P8). Zstandard-compressed. Rows pass through in batches, never a whole day on the heap.
 */
public final class DayParquet {

    static final int SCALE = 6;
    static final int BATCH = 10_000;

    /** Rows handed over one at a time, as their source reads them. */
    @FunctionalInterface
    public interface Feed<T> {
        void into(Consumer<T> row);
    }

    static final String TICKS_TABLE = """
            CREATE TABLE ticks (ts_utc TIMESTAMPTZ NOT NULL, bid DECIMAL(18,6) NOT NULL,
                ask DECIMAL(18,6) NOT NULL, source VARCHAR NOT NULL)""";

    static final String BARS_TABLE = """
            CREATE TABLE bars (start_utc TIMESTAMPTZ NOT NULL,
                bid_o DECIMAL(18,6) NOT NULL, bid_h DECIMAL(18,6) NOT NULL,
                bid_l DECIMAL(18,6) NOT NULL, bid_c DECIMAL(18,6) NOT NULL,
                ask_o DECIMAL(18,6) NOT NULL, ask_h DECIMAL(18,6) NOT NULL,
                ask_l DECIMAL(18,6) NOT NULL, ask_c DECIMAL(18,6) NOT NULL,
                ltv BIGINT, source VARCHAR NOT NULL)""";

    private DayParquet() {
    }

    /** @return how many ticks the file holds */
    public static long writeTicks(Path file, Feed<ArchivedTick> ticks) throws IOException {
        return export(file, TICKS_TABLE, "ticks", "INSERT INTO ticks VALUES (?, ?, ?, ?)", ticks, (s, t) -> {
            s.setObject(1, utc(t.tsUtc()));
            s.setBigDecimal(2, exact(t.bid()));
            s.setBigDecimal(3, exact(t.ask()));
            s.setString(4, t.source());
        });
    }

    public static long writeTicks(Path file, List<ArchivedTick> ticks) throws IOException {
        return writeTicks(file, ticks::forEach);
    }

    public static void writeBars(Path file, List<ArchivedBar> bars) throws IOException {
        export(file, BARS_TABLE, "bars", "INSERT INTO bars VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", bars::forEach, (s, b) -> {
            s.setObject(1, utc(b.startUtc()));
            s.setBigDecimal(2, exact(b.bid().open()));
            s.setBigDecimal(3, exact(b.bid().high()));
            s.setBigDecimal(4, exact(b.bid().low()));
            s.setBigDecimal(5, exact(b.bid().close()));
            s.setBigDecimal(6, exact(b.ask().open()));
            s.setBigDecimal(7, exact(b.ask().high()));
            s.setBigDecimal(8, exact(b.ask().low()));
            s.setBigDecimal(9, exact(b.ask().close()));
            if (b.lastTradedVolume() == null) {
                s.setNull(10, Types.BIGINT);
            } else {
                s.setLong(10, b.lastTradedVolume());
            }
            s.setString(11, b.source());
        });
    }

    /** A day's ticks read back from its file in time order, each handed over as it is read — what a restore reloads. */
    public static long eachTick(Path file, Consumer<ArchivedTick> each) throws IOException {
        try (Connection duck = streaming();
                PreparedStatement s = duck.prepareStatement(
                        "SELECT ts_utc, bid, ask, source FROM read_parquet(?) ORDER BY ts_utc")) {
            try (Statement utc = duck.createStatement()) {
                utc.execute("SET TimeZone = 'UTC'");
            }
            s.setString(1, file.toAbsolutePath().toString());
            long n = 0;
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    each.accept(new ArchivedTick(r.getObject(1, OffsetDateTime.class).toInstant(), r.getBigDecimal(2),
                            r.getBigDecimal(3), r.getString(4)));
                    n++;
                }
            }
            return n;
        } catch (SQLException e) {
            throw new IOException("reading the ticks of " + file + " failed", e);
        }
    }

    public static List<ArchivedTick> readTicks(Path file) throws IOException {
        List<ArchivedTick> ticks = new ArrayList<>();
        eachTick(file, ticks::add);
        return ticks;
    }

    /** How many ticks a day's file holds, counted by DuckDB without reading them out. */
    public static long countTicks(Path file) throws IOException {
        try (Connection duck = DriverManager.getConnection("jdbc:duckdb:");
                PreparedStatement s = duck.prepareStatement("SELECT count(*) FROM read_parquet(?)")) {
            s.setString(1, file.toAbsolutePath().toString());
            try (ResultSet r = s.executeQuery()) {
                r.next();
                return r.getLong(1);
            }
        } catch (SQLException e) {
            throw new IOException("counting the ticks of " + file + " failed", e);
        }
    }

    private static Connection streaming() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("jdbc_stream_results", "true"); // a result read in chunks, not materialised whole
        return DriverManager.getConnection("jdbc:duckdb:", properties);
    }

    @FunctionalInterface
    private interface Binder<T> {
        void bind(PreparedStatement statement, T row) throws SQLException;
    }

    private static <T> long export(Path file, String create, String table, String insert, Feed<T> rows,
            Binder<T> binder) throws IOException {
        try (Connection duck = DriverManager.getConnection("jdbc:duckdb:")) {
            try (Statement s = duck.createStatement()) {
                s.execute("SET TimeZone = 'UTC'");
                s.execute(create);
            }
            duck.setAutoCommit(false);
            long[] n = {0};
            try (PreparedStatement s = duck.prepareStatement(insert)) {
                try {
                    rows.into(row -> {
                        try {
                            binder.bind(s, row);
                            s.addBatch();
                            if (++n[0] % BATCH == 0) {
                                s.executeBatch();
                            }
                        } catch (SQLException e) {
                            throw new Unchecked(e);
                        }
                    });
                } catch (Unchecked e) {
                    throw e.getCause();
                }
                s.executeBatch();
            }
            duck.commit();
            try (Statement s = duck.createStatement()) {
                s.execute("COPY " + table + " TO '" + file.toAbsolutePath().toString().replace("'", "''")
                        + "' (FORMAT PARQUET, COMPRESSION ZSTD)");
            }
            return n[0];
        } catch (SQLException e) {
            throw new IOException("parquet export of " + table + " failed", e);
        }
    }

    private static final class Unchecked extends RuntimeException {
        Unchecked(SQLException cause) {
            super(cause);
        }

        @Override
        public synchronized SQLException getCause() {
            return (SQLException) super.getCause();
        }
    }

    private static OffsetDateTime utc(Instant t) {
        return t.atOffset(ZoneOffset.UTC);
    }

    /** Exact or refused: a price needing more than six decimals is never silently rounded. */
    static BigDecimal exact(BigDecimal price) {
        return price.setScale(SCALE, RoundingMode.UNNECESSARY);
    }
}
