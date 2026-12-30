package dev.amfshr.tradebench.marketdata.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import javax.sql.DataSource;

import dev.amfshr.tradebench.core.domain.OhlcPrices;
import dev.amfshr.tradebench.marketdata.archive.ArchiveStore;
import dev.amfshr.tradebench.marketdata.archive.ArchivedBar;
import dev.amfshr.tradebench.marketdata.archive.ArchivedTick;
import dev.amfshr.tradebench.marketdata.archive.TickStore;

/** The archive's reads (the day's ticks and bars), its manifest ({@code archives}) and the prune's view of the ticks, for
 * one key: its user, its stream source and the source its heal writes. Another key of the same user on the same market
 * keeps its own rows. */
public final class PostgresArchiveStore implements ArchiveStore, TickStore {

    /** Rows a tick read fetches at a time: the driver streams through a cursor rather than hold the day. */
    static final int FETCH = 10_000;

    private final DataSource dataSource;
    private final short userId;
    private final short streamSourceId;
    private final short restSourceId;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    public PostgresArchiveStore(DataSource dataSource, String userName, String streamSourceName, String restSourceName) {
        this.dataSource = dataSource;
        try (Connection c = dataSource.getConnection()) {
            this.userId = Jdbc.lookupId(c, "SELECT id FROM users WHERE name = ?", userName, "user");
            this.streamSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", streamSourceName, "source");
            this.restSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", restSourceName, "source");
        } catch (SQLException e) {
            throw new PersistenceException("archive store initialisation failed", e);
        }
    }

    /** The owner's immutable id — the lake's {@code user=} folder (E10-T9). */
    public short userId() {
        return userId;
    }

    @Override
    public void eachTick(String epic, Instant from, Instant to, Consumer<ArchivedTick> each) {
        try (Connection c = dataSource.getConnection()) {
            short instrumentId = instruments.idFor(c, epic);
            c.setAutoCommit(false); // the driver keeps a cursor only inside a transaction
            try (PreparedStatement s = c.prepareStatement("""
                    SELECT t.ts_utc, t.bid, t.ask, so.name FROM ticks t JOIN sources so ON so.id = t.source_id
                    WHERE t.user_id = ? AND t.source_id = ? AND t.instrument_id = ? AND t.ts_utc >= ? AND t.ts_utc < ?
                    ORDER BY t.ts_utc, t.id""")) {
                s.setFetchSize(FETCH);
                s.setShort(1, userId);
                s.setShort(2, streamSourceId);
                s.setShort(3, instrumentId);
                s.setObject(4, Jdbc.utc(from));
                s.setObject(5, Jdbc.utc(to));
                try (ResultSet r = s.executeQuery()) {
                    while (r.next()) {
                        each.accept(new ArchivedTick(r.getObject(1, OffsetDateTime.class).toInstant(), r.getBigDecimal(2),
                                r.getBigDecimal(3), r.getString(4)));
                    }
                }
            } finally {
                c.rollback();
            }
        } catch (SQLException e) {
            throw new PersistenceException("archive tick read failed", e);
        }
    }

    @Override
    public List<ArchivedBar> bars(String epic, Instant from, Instant to) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT b.start_utc, b.bid_o, b.bid_h, b.bid_l, b.bid_c, b.ask_o, b.ask_h, b.ask_l, b.ask_c, b.ltv, so.name
                FROM bars_1m b JOIN sources so ON so.id = b.source_id
                WHERE b.user_id = ? AND b.source_id IN (?, ?) AND b.instrument_id = ? AND b.start_utc >= ? AND b.start_utc < ?
                ORDER BY b.start_utc, so.name""")) {
            s.setShort(1, userId);
            s.setShort(2, streamSourceId);
            s.setShort(3, restSourceId);
            s.setShort(4, instruments.idFor(c, epic));
            s.setObject(5, Jdbc.utc(from));
            s.setObject(6, Jdbc.utc(to));
            List<ArchivedBar> bars = new ArrayList<>();
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    long ltv = r.getLong(10);
                    bars.add(new ArchivedBar(r.getObject(1, OffsetDateTime.class).toInstant(),
                            new OhlcPrices(r.getBigDecimal(2), r.getBigDecimal(3), r.getBigDecimal(4), r.getBigDecimal(5)),
                            new OhlcPrices(r.getBigDecimal(6), r.getBigDecimal(7), r.getBigDecimal(8), r.getBigDecimal(9)),
                            r.wasNull() ? null : ltv, r.getString(11)));
                }
            }
            return bars;
        } catch (SQLException e) {
            throw new PersistenceException("archive bar read failed", e);
        }
    }

    @Override
    public Optional<Manifest> manifest(String epic, LocalDate day, String kind) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT object_key, sha256, row_count FROM archives
                WHERE user_id = ? AND source_id = ? AND instrument_id = ? AND kind = ? AND covers_date = ?""")) {
            s.setShort(1, userId);
            s.setShort(2, streamSourceId);
            s.setShort(3, instruments.idFor(c, epic));
            s.setString(4, kind);
            s.setObject(5, day);
            try (ResultSet r = s.executeQuery()) {
                if (!r.next()) {
                    return Optional.empty();
                }
                long rows = r.getLong(3);
                Long rowCount = r.wasNull() ? null : rows;
                return Optional.of(new Manifest(r.getString(1), r.getString(2), rowCount));
            }
        } catch (SQLException e) {
            throw new PersistenceException("archives read failed", e);
        }
    }

    @Override
    public void record(String epic, LocalDate day, String kind, String objectKey, long bytes, String sha256, long rowCount) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                INSERT INTO archives (user_id, source_id, instrument_id, kind, covers_date, object_key, bytes, sha256,
                    row_count)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, source_id, instrument_id, kind, covers_date) DO UPDATE SET
                    object_key = EXCLUDED.object_key, bytes = EXCLUDED.bytes, sha256 = EXCLUDED.sha256,
                    row_count = EXCLUDED.row_count, created_at_utc = now()""")) {
            s.setShort(1, userId);
            s.setShort(2, streamSourceId);
            s.setShort(3, instruments.idFor(c, epic));
            s.setString(4, kind);
            s.setObject(5, day);
            s.setString(6, objectKey);
            s.setLong(7, bytes);
            s.setString(8, sha256);
            s.setLong(9, rowCount);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("archives write failed", e);
        }
    }

    @Override
    public Map<String, LocalDate> oldestTickDays() {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT i.epic, (SELECT min(t.ts_utc) FROM ticks t
                                WHERE t.instrument_id = i.id AND t.source_id = ? AND t.user_id = ?) AS oldest
                FROM instruments i ORDER BY i.epic""")) {
            s.setShort(1, streamSourceId);
            s.setShort(2, userId);
            Map<String, LocalDate> oldest = new LinkedHashMap<>();
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    OffsetDateTime at = r.getObject(2, OffsetDateTime.class);
                    if (at != null) {
                        oldest.put(r.getString(1), at.withOffsetSameInstant(ZoneOffset.UTC).toLocalDate());
                    }
                }
            }
            return oldest;
        } catch (SQLException e) {
            throw new PersistenceException("the oldest ticks could not be read", e);
        }
    }

    @Override
    public long countTicks(String epic, Instant from, Instant to) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT count(*) FROM ticks
                WHERE user_id = ? AND source_id = ? AND instrument_id = ? AND ts_utc >= ? AND ts_utc < ?""")) {
            bindRange(s, c, epic, from, to);
            try (ResultSet r = s.executeQuery()) {
                r.next();
                return r.getLong(1);
            }
        } catch (SQLException e) {
            throw new PersistenceException("the ticks could not be counted", e);
        }
    }

    @Override
    public void deleteTicks(String epic, Instant from, Instant to, long expected) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement s = c.prepareStatement("""
                    DELETE FROM ticks
                    WHERE user_id = ? AND source_id = ? AND instrument_id = ? AND ts_utc >= ? AND ts_utc < ?""")) {
                bindRange(s, c, epic, from, to);
                int deleted = s.executeUpdate();
                if (deleted != expected) {
                    c.rollback();
                    throw new IllegalStateException("refused: " + deleted + " ticks would have gone, not the " + expected
                            + " verified — rolled back");
                }
                c.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    c.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new PersistenceException("the ticks could not be deleted", e);
        }
    }

    private void bindRange(PreparedStatement s, Connection c, String epic, Instant from, Instant to) throws SQLException {
        s.setShort(1, userId);
        s.setShort(2, streamSourceId);
        s.setShort(3, instruments.idFor(c, epic));
        s.setObject(4, Jdbc.utc(from));
        s.setObject(5, Jdbc.utc(to));
    }
}
