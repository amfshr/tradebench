package dev.amfshr.tradebench.marketdata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.archive.Relayout;
import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

/** E10-T9: the manifest as the lake move reads and repoints it — every Parquet row with its source and market, never
 * a dump's; a row repointed only while it still names the old key. */
class PostgresRelayoutCatalogueTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private PostgresRelayoutCatalogue catalogue;

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE archives RESTART IDENTITY");
        }
        PostgresArchiveStore archive = new PostgresArchiveStore(database.dataSource(), "platform", "ig-stream-demo");
        archive.record(DAX, LocalDate.of(2026, 10, 16), "parquet_bars_day", "old/16/bars.parquet", 12, "b".repeat(64));
        archive.record(DAX, LocalDate.of(2026, 10, 15), "parquet_ticks_day", "old/15/ticks.parquet", 10, "a".repeat(64));
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("""
                    INSERT INTO archives (user_id, kind, object_key, bytes, sha256)
                    VALUES (1, 'pg_dump', 'dumps/daily/market_data-2026-10-15.dump', 5, '%s')""".formatted("c".repeat(64)));
        }
        catalogue = new PostgresRelayoutCatalogue(database.dataSource());
    }

    @Test
    void everyParquetRowIsListedWithItsSourceAndMarketInDayOrderAndNoDump() {
        List<Relayout.Row> rows = catalogue.parquetRows();

        assertEquals(2, rows.size(), "the dump's row is not the move's");
        Relayout.Row first = rows.getFirst();
        assertEquals(new Relayout.Row(first.id(), 1, "ig-stream-demo", DAX, "parquet_ticks_day", LocalDate.of(2026, 10, 15),
                "old/15/ticks.parquet", "a".repeat(64)), first);
        assertEquals(LocalDate.of(2026, 10, 16), rows.get(1).day());
    }

    @Test
    void aRowIsRepointedOnlyWhileItStillNamesTheOldKey() throws Exception {
        long id = catalogue.parquetRows().getFirst().id();

        assertTrue(catalogue.point(id, "old/15/ticks.parquet", "user=1/feed=ig-demo/market=" + DAX + "/date=2026-10-15/ticks.parquet"));
        assertFalse(catalogue.point(id, "old/15/ticks.parquet", "elsewhere"), "already moved: the old key no longer matches");

        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
                ResultSet r = s.executeQuery("SELECT object_key FROM archives WHERE id = " + id)) {
            r.next();
            assertEquals("user=1/feed=ig-demo/market=" + DAX + "/date=2026-10-15/ticks.parquet", r.getString(1));
        }
    }
}
