package dev.amfshr.tradebench.marketdata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;

/** V7 gives the rows archived before it the count their run reported; a row no successful run reported stays unknown. */
class ArchiveRowCountMigrationTest {

    @Test
    void eachArchivedObjectTakesTheCountOfTheLatestSuccessfulRunOfItsMarketDay() throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .target("6").load().migrate();
            try (Connection c = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                    Statement s = c.createStatement()) {
                s.execute("INSERT INTO instruments (epic) VALUES ('IX.D.DAX.DAILY.IP')");
                String market = "(SELECT id FROM users WHERE name = 'platform'), (SELECT id FROM sources WHERE name = 'ig-stream-demo'),"
                        + " (SELECT id FROM instruments)";
                for (String[] object : new String[][] {{"parquet_ticks_day", "2026-10-15"}, {"parquet_bars_day", "2026-10-15"},
                        {"parquet_ticks_day", "2026-10-16"}}) {
                    s.execute("INSERT INTO archives (user_id, source_id, instrument_id, kind, covers_date, object_key, bytes, sha256)"
                            + " VALUES (" + market + ", '" + object[0] + "', DATE '" + object[1] + "', '" + object[0] + "/"
                            + object[1] + "', 1, '" + "a".repeat(64) + "')");
                }
                for (String[] run : new String[][] {
                        {"archive", "2026-10-16T00:10:00Z", "succeeded", "{\"ticks\": 5, \"bars\": 50}"},
                        {"archive", "2026-10-18T00:10:00Z", "succeeded", "{\"ticks\": 7, \"bars\": 60}"}, // the latest: its object
                        {"archive", "2026-10-19T00:10:00Z", "failed", "{\"ticks\": 9, \"bars\": 70}"},
                        {"heal", "2026-10-20T00:10:00Z", "succeeded", "{\"ticks\": 11, \"bars\": 80}"}}) {
                    s.execute("INSERT INTO job_runs (job_name, instance, started_utc, finished_utc, status, detail, user_id,"
                            + " source_id, instrument_id, covers_date) VALUES ('" + run[0] + "', 'synthetic', '" + run[1] + "', '"
                            + run[1] + "', '" + run[2] + "', '" + run[3] + "', " + market + ", DATE '2026-10-15')");
                }

                Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                        .load().migrate();

                Map<String, Long> counts = new LinkedHashMap<>();
                try (ResultSet r = s.executeQuery("SELECT kind, covers_date, row_count FROM archives ORDER BY covers_date, kind")) {
                    while (r.next()) {
                        String object = r.getString(1) + " " + r.getString(2);
                        long n = r.getLong(3);
                        counts.put(object, r.wasNull() ? null : n);
                    }
                }
                Map<String, Long> expected = new LinkedHashMap<>();
                expected.put("parquet_bars_day 2026-10-15", 60L);
                expected.put("parquet_ticks_day 2026-10-15", 7L);
                expected.put("parquet_ticks_day 2026-10-16", null);
                assertEquals(expected, counts, "the latest success's counts; a failed run's and a heal's never; no run, unknown");
            }
        }
    }
}
