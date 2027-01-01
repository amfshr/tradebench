package dev.amfshr.tradebench.marketdata.events;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class PostgresEventLogTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PostgresEventLog store;

    @BeforeEach
    void setUp() throws SQLException {
        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement()) {
            s.execute("TRUNCATE service_events, bar_gaps, capture_status, instruments"
                    + " RESTART IDENTITY CASCADE");
        }
        // 'ig-stream-live' seeds to id 2 (platform is id 1), so a user/source swap or a
        // dropped dimension is value-detectable, not hidden by an id collision.
        store = new PostgresEventLog(database.dataSource(), "platform",
                "ig-stream-live", "test-run");
    }

    @Test
    void marketEventRecordsCategorySeverityDimensionsAndDetail() throws SQLException {
        store.write(ServiceEvent.of(EventType.RECONNECT, Instant.parse("2026-09-28T09:15:00Z"))
                .forEpic(DAX)
                .withDetail(MAPPER.createObjectNode().put("attempt", 3)));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT e.event_type, e.category, e.severity,"
                        + " e.instance, u.name AS usr, src.name AS source, i.epic AS market,"
                        + " e.detail->>'attempt' AS attempt, e.event_time_utc"
                        + " FROM service_events e JOIN users u ON e.user_id = u.id"
                        + " LEFT JOIN sources src ON e.source_id = src.id"
                        + " LEFT JOIN instruments i ON e.instrument_id = i.id")) {
            r.next();
            // Expectations hand-derived from the ruled catalogue (D25), not from the enum.
            assertEquals("reconnect", r.getString("event_type"));
            assertEquals("resilience", r.getString("category"));
            assertEquals("warn", r.getString("severity"));
            assertEquals("test-run", r.getString("instance"));
            assertEquals("platform", r.getString("usr"));
            assertEquals("ig-stream-live", r.getString("source"));
            assertEquals(DAX, r.getString("market"));
            assertEquals("3", r.getString("attempt"));
            assertEquals(Instant.parse("2026-09-28T09:15:00Z"), instant(r, "event_time_utc"));
        }
    }

    @Test
    void globalEventHasNoMarketButKeepsUserAndSource() throws SQLException {
        store.write(ServiceEvent.of(EventType.DB_ERROR, Instant.parse("2026-09-28T09:16:00Z")));

        try (Connection c = database.dataSource().getConnection();
                Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT e.category, e.severity, u.name AS usr,"
                        + " src.name AS source, e.instrument_id FROM service_events e"
                        + " JOIN users u ON e.user_id = u.id"
                        + " LEFT JOIN sources src ON e.source_id = src.id")) {
            r.next();
            assertEquals("error", r.getString("category"));
            assertEquals("error", r.getString("severity"));
            assertEquals("platform", r.getString("usr"));
            assertEquals("ig-stream-live", r.getString("source"));
            assertNull(r.getObject("instrument_id"));
        }
    }

    private static Instant instant(ResultSet r, String column) throws SQLException {
        return r.getObject(column, OffsetDateTime.class).toInstant();
    }
}
