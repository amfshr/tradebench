package dev.amfshr.tradebench.marketdata.store;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.OhlcPrices;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.marketdata.archive.ArchiveStore;
import dev.amfshr.tradebench.marketdata.archive.ArchivedBar;

/** E1-T6 ④: the archive reads the day's streamed ticks and every source's bars, and keeps one manifest row per object. */
class PostgresArchiveStoreTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NDX = "IX.D.NASDAQ.CASH.IP";
    private static final Instant DAY = Instant.parse("2026-10-15T00:00:00Z");
    private PostgresStore stream;
    private PostgresArchiveStore archive;

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ticks, bars_1m, archives RESTART IDENTITY");
        }
        stream = new PostgresStore(database.dataSource(), "platform", "ig-stream-demo");
        archive = new PostgresArchiveStore(database.dataSource(), "platform", "ig-stream-demo", "ig-rest-demo");
    }

    @AfterEach
    void close() {
        stream.close();
    }

    @Test
    void theDaysTicksAreItsOwnAndInOrder() throws Exception {
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T07:00:02Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T07:00:01Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-16T00:00:00Z"), BigDecimal.ONE, BigDecimal.TWO)); // the next day
        stream.flush();

        assertEquals(List.of(Instant.parse("2026-10-15T07:00:01Z"), Instant.parse("2026-10-15T07:00:02Z")),
                ticks(DAY, DAY.plusSeconds(86_400)).stream().map(t -> t.tsUtc()).toList(),
                "midnight belongs to the next day; oldest first");
    }

    @Test
    void theDaysBarsComeFromEverySourceAndSayWhich() {
        stream.write(bar("2026-10-15T07:00:00Z"));
        PostgresStore healed = new PostgresStore(database.dataSource(), "platform", "ig-rest-demo");
        healed.write(bar("2026-10-15T07:01:00Z"));
        healed.close();

        List<ArchivedBar> bars = archive.bars(DAX, DAY, DAY.plusSeconds(86_400));

        assertEquals(List.of("ig-stream-demo", "ig-rest-demo"), bars.stream().map(ArchivedBar::source).toList());
    }

    @Test
    void anotherKeysBarsOnTheSameMarketAreNotInThisKeysDay() {
        stream.write(bar("2026-10-15T07:00:00Z"));
        PostgresStore healed = new PostgresStore(database.dataSource(), "platform", "ig-rest-demo");
        healed.write(bar("2026-10-15T07:01:00Z"));
        healed.close();
        for (String other : List.of("ig-stream-live", "ig-rest-live")) { // the platform's live key, the same market
            PostgresStore live = new PostgresStore(database.dataSource(), "platform", other);
            live.write(bar("2026-10-15T07:02:00Z"));
            live.close();
        }

        assertEquals(List.of("ig-stream-demo", "ig-rest-demo"),
                archive.bars(DAX, DAY, DAY.plusSeconds(86_400)).stream().map(ArchivedBar::source).toList());
        assertEquals(List.of("ig-rest-live", "ig-stream-live"),
                new PostgresArchiveStore(database.dataSource(), "platform", "ig-stream-live", "ig-rest-live")
                        .bars(DAX, DAY, DAY.plusSeconds(86_400)).stream().map(ArchivedBar::source).toList());
    }

    @Test
    void aReRunReplacesItsManifestRowRatherThanAddingOne() throws Exception {
        stream.write(bar("2026-10-15T07:00:00Z")); // registers the instrument
        LocalDate d = LocalDate.of(2026, 10, 15);
        archive.record(DAX, d, "parquet_bars_day", "platform/ig-stream-demo/x/2026-10-15/bars.parquet", 10, "a".repeat(64), 1);
        archive.record(DAX, d, "parquet_bars_day", "platform/ig-stream-demo/x/2026-10-15/bars.parquet", 12, "b".repeat(64), 2);

        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT count(*), max(bytes), max(sha256) FROM archives")) {
            r.next();
            assertEquals(1, r.getInt(1), "one object per market-day per kind");
            assertEquals(12, r.getLong(2));
            assertEquals("b".repeat(64), r.getString(3));
        }
    }

    @Test
    void readsTheManifest() {
        stream.write(bar("2026-10-15T07:00:00Z"));
        LocalDate d = LocalDate.of(2026, 10, 15);
        archive.record(DAX, d, "parquet_ticks_day", "user=1/x/ticks.parquet", 10, "a".repeat(64), 7);

        assertEquals(java.util.Optional.of(new ArchiveStore.Manifest("user=1/x/ticks.parquet", "a".repeat(64), 7L)),
                archive.manifest(DAX, d, "parquet_ticks_day"));
        assertEquals(java.util.Optional.empty(), archive.manifest(DAX, d, "parquet_bars_day"), "another kind");
        assertEquals(java.util.Optional.empty(), archive.manifest(DAX, d.plusDays(1), "parquet_ticks_day"), "another day");
    }

    @Test
    void anOldRowsCountIsUnknown() throws Exception {
        stream.write(bar("2026-10-15T07:00:00Z"));
        LocalDate d = LocalDate.of(2026, 10, 15);
        archive.record(DAX, d, "parquet_ticks_day", "user=1/x/ticks.parquet", 10, "a".repeat(64), 7);
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("UPDATE archives SET row_count = NULL");
        }

        assertEquals(null, archive.manifest(DAX, d, "parquet_ticks_day").orElseThrow().rowCount());
    }

    @Test
    void oldestTickDayPerMarketForThisKey() throws Exception {
        stream.write(new Tick(DAX, Instant.parse("2026-10-14T23:59:59Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-16T08:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(NDX, Instant.parse("2026-10-15T00:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        PostgresStore live = new PostgresStore(database.dataSource(), "platform", "ig-stream-live");
        live.write(new Tick(DAX, Instant.parse("2026-10-01T08:00:00Z"), BigDecimal.ONE, BigDecimal.TWO)); // another key's
        live.flush();
        live.close();

        assertEquals(java.util.Map.of(DAX, LocalDate.of(2026, 10, 14), NDX, LocalDate.of(2026, 10, 15)),
                archive.oldestTickDays());
    }

    @Test
    void deletesOnlyTheVerifiedDay() throws Exception {
        stream.write(new Tick(DAX, Instant.parse("2026-10-14T23:59:59.999999Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T00:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T23:59:59.999999Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(DAX, Instant.parse("2026-10-16T00:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.write(new Tick(NDX, Instant.parse("2026-10-15T08:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        PostgresStore live = new PostgresStore(database.dataSource(), "platform", "ig-stream-live");
        live.write(new Tick(DAX, Instant.parse("2026-10-15T08:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        live.flush();
        live.close();
        Instant to = DAY.plusSeconds(86_400);
        assertEquals(2, archive.countTicks(DAX, DAY, to), "midnight in, the next midnight out");

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> archive.deleteTicks(DAX, DAY, to, 1));
        assertTrue(refused.getMessage().contains("2 ticks would have gone, not the 1 verified"), refused.getMessage());
        assertEquals(6, totalTicks(), "rolled back: nothing went");

        archive.deleteTicks(DAX, DAY, to, 2);
        assertEquals(0, archive.countTicks(DAX, DAY, to));
        assertEquals(4, totalTicks(), "the days either side, the other market and the other key's stay");
    }

    @Test
    void readsTicksThroughACursor() throws Exception {
        // the driver streams only inside a transaction with a fetch size: without both it holds the whole day
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T07:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        List<String> seen = new java.util.ArrayList<>();
        javax.sql.DataSource real = database.dataSource();
        javax.sql.DataSource watched = proxy(javax.sql.DataSource.class, real, (method, args, result) -> {
            if (!method.getName().equals("getConnection")) {
                return result;
            }
            java.sql.Connection c = (java.sql.Connection) result;
            return proxy(java.sql.Connection.class, c, (m, a, r) -> !m.getName().equals("prepareStatement")
                    || !String.valueOf(a[0]).contains("FROM ticks t") ? r
                    : proxy(java.sql.PreparedStatement.class, (java.sql.PreparedStatement) r, (sm, sa, sr) -> {
                        if (sm.getName().equals("executeQuery")) {
                            seen.add("autocommit " + c.getAutoCommit() + ", fetch "
                                    + ((java.sql.PreparedStatement) r).getFetchSize());
                        }
                        return sr;
                    }));
        });
        List<Object> ticks = new java.util.ArrayList<>();

        new PostgresArchiveStore(watched, "platform", "ig-stream-demo", "ig-rest-demo").eachTick(DAX, DAY, DAY.plusSeconds(86_400), ticks::add);

        assertEquals(1, ticks.size());
        assertEquals(List.of("autocommit false, fetch 10000"), seen);
    }

    @FunctionalInterface
    private interface After {
        Object apply(java.lang.reflect.Method method, Object[] args, Object result) throws Exception;
    }

    private static <T> T proxy(Class<T> type, T target, After after) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, method, args) -> {
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
            return after.apply(method, args, result);
        }));
    }

    private static long totalTicks() throws Exception {
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT count(*) FROM ticks")) {
            r.next();
            return r.getLong(1);
        }
    }

    private static Bar1m bar(String iso) {
        OhlcPrices p = new OhlcPrices(BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE, BigDecimal.TWO);
        return new Bar1m(DAX, Instant.parse(iso), p, p, null);
    }

    @Test
    void theOwnersIdIsTheDatabasesWord() throws Exception {
        // the lake's user= folder (E10-T9): the id the users table gave the owner, never a constant
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO users (name) VALUES ('a-second-owner') ON CONFLICT (name) DO NOTHING");
            try (var r = s.executeQuery("SELECT id FROM users WHERE name = 'a-second-owner'")) {
                r.next();
                assertEquals(r.getShort(1), new PostgresArchiveStore(database.dataSource(), "a-second-owner", "ig-stream-demo", "ig-rest-demo").userId());
            }
        }
        assertEquals(1, archive.userId(), "the platform user, seeded first");
    }

    private List<dev.amfshr.tradebench.marketdata.archive.ArchivedTick> ticks(Instant from, Instant to) {
        List<dev.amfshr.tradebench.marketdata.archive.ArchivedTick> ticks = new java.util.ArrayList<>();
        archive.eachTick(DAX, from, to, ticks::add);
        return ticks;
    }
}
