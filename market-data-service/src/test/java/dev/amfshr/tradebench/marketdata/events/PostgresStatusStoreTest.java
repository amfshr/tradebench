package dev.amfshr.tradebench.marketdata.events;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostgresStatusStoreTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";

    private PostgresStatusStore store;

    @BeforeEach
    void setUp() throws SQLException {
        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement()) {
            s.execute("TRUNCATE service_events, bar_gaps, capture_status, instruments"
                    + " RESTART IDENTITY CASCADE");
        }
        store = new PostgresStatusStore(database.dataSource(), "test-run");
    }

    @Test
    void statusUpsertReplacesEveryFieldLatestWins() throws SQLException {
        // Two snapshots differing in EVERY field, so each DO UPDATE SET column is load-bearing.
        store.upsert(List.of(new CaptureStatus("test-run", DAX, Instant.parse("2026-09-28T09:20:00Z"),
                StreamState.CONNECTED_STREAMING, "DEAL", Instant.parse("2026-09-28T09:19:59Z"),
                Instant.parse("2026-09-28T09:19:00Z"), 10, 2, 1, 0, 0, 5)));
        store.upsert(List.of(new CaptureStatus("test-run", DAX, Instant.parse("2026-09-28T09:21:00Z"),
                StreamState.RECONNECTING, "CLOSED", Instant.parse("2026-09-28T09:20:30Z"),
                Instant.parse("2026-09-28T09:20:00Z"), 25, 4, 3, 1, 2, 7)));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT count(*) OVER () AS n, updated_at_utc,"
                        + " stream_state, market_state, last_tick_at_utc, last_bar_at_utc,"
                        + " ticks_total, bars_total, dropped_ticks, malformed, reconnects_total,"
                        + " db_pending FROM capture_status")) {
            r.next();
            assertEquals(1, r.getInt("n")); // the upsert replaced, not appended
            assertEquals(Instant.parse("2026-09-28T09:21:00Z"), instant(r, "updated_at_utc"));
            assertEquals("reconnecting", r.getString("stream_state"));
            assertEquals("CLOSED", r.getString("market_state"));
            assertEquals(Instant.parse("2026-09-28T09:20:30Z"), instant(r, "last_tick_at_utc"));
            assertEquals(Instant.parse("2026-09-28T09:20:00Z"), instant(r, "last_bar_at_utc"));
            assertEquals(25, r.getLong("ticks_total"));
            assertEquals(4, r.getLong("bars_total"));
            assertEquals(3, r.getLong("dropped_ticks"));
            assertEquals(1, r.getLong("malformed"));
            assertEquals(2, r.getLong("reconnects_total"));
            assertEquals(7, r.getInt("db_pending"));
        }
    }

    @Test
    void statusUpsertStoresNullDbPending() throws SQLException {
        store.upsert(List.of(new CaptureStatus("test-run", DAX, Instant.parse("2026-09-28T09:22:00Z"),
                StreamState.WINDOW_CLOSED, null, null, null, 0, 0, 0, 0, 0, null)));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT db_pending FROM capture_status")) {
            r.next();
            assertNull(r.getObject("db_pending"));
        }
    }

    @Test
    void statusUpsertLandsEveryMarketOfTheBatch() throws SQLException {
        // E1-T10 #22: the heartbeat sends every market's row in one call — each must land.
        store.upsert(List.of(
                new CaptureStatus("test-run", DAX, Instant.parse("2026-09-28T09:23:00Z"),
                        StreamState.CONNECTED_STREAMING, "DEAL", null, null, 11, 1, 0, 0, 0, 0),
                new CaptureStatus("test-run", "IX.D.FTSE.DAILY.IP", Instant.parse("2026-09-28T09:23:00Z"),
                        StreamState.CONNECTED_STREAMING, "CLOSED", null, null, 22, 2, 0, 0, 0, 0)));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT i.epic, cs.ticks_total FROM capture_status cs"
                        + " JOIN instruments i ON cs.instrument_id = i.id ORDER BY i.epic")) {
            r.next();
            assertEquals(DAX, r.getString("epic"));
            assertEquals(11, r.getLong("ticks_total"));
            r.next();
            assertEquals("IX.D.FTSE.DAILY.IP", r.getString("epic"));
            assertEquals(22, r.getLong("ticks_total"));
            assertFalse(r.next(), "two markets, two rows");
        }
    }


    @Test
    void aMarketLeftOutOfTheHeartbeatsRowsHasItsRowDeletedAndAnotherInstancesRowsStay() throws SQLException {
        // E10-T4: a removed market's row would read as stale forever
        CaptureStatus dax = new CaptureStatus("test-run", DAX, Instant.parse("2026-09-28T09:23:00Z"),
                StreamState.CONNECTED_STREAMING, "DEAL", null, null, 11, 1, 0, 0, 0, 0);
        store.upsert(List.of(dax, new CaptureStatus("test-run", "IX.D.FTSE.DAILY.IP", Instant.parse("2026-09-28T09:23:00Z"),
                StreamState.CONNECTED_STREAMING, "CLOSED", null, null, 22, 2, 0, 0, 0, 0)));
        new PostgresStatusStore(database.dataSource(), "another-run").upsert(List.of(
                new CaptureStatus("another-run", "IX.D.FTSE.DAILY.IP", Instant.parse("2026-09-28T09:23:00Z"),
                        StreamState.CONNECTED_STREAMING, "CLOSED", null, null, 5, 0, 0, 0, 0, 0)));

        store.upsert(List.of(dax));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT cs.instance, i.epic FROM capture_status cs"
                        + " JOIN instruments i ON cs.instrument_id = i.id ORDER BY cs.instance, i.epic")) {
            r.next();
            assertEquals("another-run IX.D.FTSE.DAILY.IP", r.getString(1) + " " + r.getString(2), "another instance's row stays");
            r.next();
            assertEquals("test-run " + DAX, r.getString(1) + " " + r.getString(2));
            assertFalse(r.next(), "the left-out market's row is gone");
        }
    }
    private static Instant instant(ResultSet r, String column) throws SQLException {
        return r.getObject(column, OffsetDateTime.class).toInstant();
    }
}
