package dev.amfshr.tradebench.marketdata.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

/** E10-T9: the lake's keys, written out by hand — the layout DuckDB, the mirror and the backtester read (D43). */
class ArchiveLayoutTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 15);

    @Test
    void aMarketDayLivesUnderItsUsersIdItsFeedItsMarketAndItsDate() {
        assertEquals("user=1/feed=ig-demo/market=IX.D.NASDAQ.CASH.IP/date=2026-12-15",
                new ArchiveLayout(1, "ig-demo").prefix("IX.D.NASDAQ.CASH.IP", DAY));
        assertEquals("user=7/feed=ig-live/market=IX.D.DAX.DAILY.IP/date=2026-12-15",
                new ArchiveLayout(7, "ig-live").prefix("IX.D.DAX.DAILY.IP", DAY), "another user, the live feed");
        assertEquals("bars_1m.parquet", ArchiveLayout.BARS_FILE, "the timeframe in the name: other frames derive on read (D15)");
        assertEquals("ticks.parquet", ArchiveLayout.TICKS_FILE);
    }

    @Test
    void aStreamSourcesFeedIsItsEnvironment() {
        assertEquals("ig-demo", ArchiveLayout.feedOf("ig-stream-demo"));
        assertEquals("ig-live", ArchiveLayout.feedOf("ig-stream-live"));
        assertThrows(IllegalArgumentException.class, () -> ArchiveLayout.feedOf("ig-rest-demo"), "a heal's source writes no files");
        assertThrows(IllegalArgumentException.class, () -> ArchiveLayout.feedOf("ig-stream-"), "no environment");
    }

    @Test
    void aUserIdIsPositive() {
        assertThrows(IllegalArgumentException.class, () -> new ArchiveLayout(0, "ig-demo"));
        assertEquals("user=1/feed=ig-demo/market=M/date=2026-12-15", new ArchiveLayout(1, "ig-demo").prefix("M", DAY), "1 is the first");
    }

    @Test
    void noPartOfAKeyCanStepOutOfItsFolder() {
        ArchiveLayout layout = new ArchiveLayout(1, "ig-demo");
        assertThrows(IllegalArgumentException.class, () -> layout.prefix("IX.D/../x", DAY));
        assertThrows(IllegalArgumentException.class, () -> layout.prefix("market=x", DAY));
        assertThrows(IllegalArgumentException.class, () -> layout.prefix(" ", DAY));
        assertThrows(IllegalArgumentException.class, () -> new ArchiveLayout(1, "ig/demo"));
    }
}
