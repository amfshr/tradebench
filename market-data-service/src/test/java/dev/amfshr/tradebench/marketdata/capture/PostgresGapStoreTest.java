package dev.amfshr.tradebench.marketdata.capture;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostgresGapStoreTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";

    private PostgresGapStore store;

    @BeforeEach
    void setUp() throws SQLException {
        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement()) {
            s.execute("TRUNCATE service_events, bar_gaps, capture_status, instruments"
                    + " RESTART IDENTITY CASCADE");
        }
        // 'ig-stream-live' seeds to id 2 (platform is id 1), so a user/source swap or a
        // dropped dimension is value-detectable, not hidden by an id collision.
        store = new PostgresGapStore(database.dataSource(), "platform",
                "ig-stream-live");
    }

    @Test
    void gapPersistsOpenWithSpanDimensionsAndDedupes() throws SQLException {
        GapDetector.Gap gap = new GapDetector.Gap(DAX, Instant.parse("2026-09-28T09:01:00Z"),
                Instant.parse("2026-09-28T09:03:00Z"), 3);
        store.record(gap);
        store.record(gap); // a re-detected span must not create a second row

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT count(*) AS n, max(missing_minutes) AS mins,"
                        + " count(*) FILTER (WHERE healed_at_utc IS NULL) AS open,"
                        + " min(gap_from_utc) AS gfrom, min(gap_to_utc) AS gto,"
                        + " max(u.name) AS usr, max(src.name) AS source FROM bar_gaps g"
                        + " JOIN users u ON g.user_id = u.id JOIN sources src ON g.source_id = src.id")) {
            r.next();
            assertEquals(1, r.getInt("n"));
            assertEquals(3, r.getInt("mins"));
            assertEquals(1, r.getInt("open")); // open until the heal closes it
            assertEquals(Instant.parse("2026-09-28T09:01:00Z"), instant(r, "gfrom"));
            assertEquals(Instant.parse("2026-09-28T09:03:00Z"), instant(r, "gto"));
            assertEquals("platform", r.getString("usr"));
            assertEquals("ig-stream-live", r.getString("source"));
        }
    }

    private static Instant instant(ResultSet r, String column) throws SQLException {
        return r.getObject(column, OffsetDateTime.class).toInstant();
    }
}
