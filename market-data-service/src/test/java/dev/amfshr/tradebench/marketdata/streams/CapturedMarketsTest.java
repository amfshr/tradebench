package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The markets a key captures now, changed in place (E10-T4). */
class CapturedMarketsTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NASDAQ = "IX.D.NASDAQ.CASH.IP";
    private static final String FTSE = "IX.D.FTSE.DAILY.IP";
    private static final LocalDate REMOVED_ON = LocalDate.of(2026, 12, 21);

    private final CapturedMarkets markets = new CapturedMarkets(List.of(DAX, NASDAQ));
    private final List<String> heard = new ArrayList<>();

    @Test
    void aRemovedMarketIsOwedTheDailyJobsExactlyWhileItsRemovalDayIsInTheirLookBack() {
        markets.remove(NASDAQ, REMOVED_ON);

        assertEquals(List.of(DAX), markets.now());
        assertEquals(List.of(DAX, NASDAQ), markets.forDaysFrom(REMOVED_ON), "its removal day is still owed its heal and archive");
        assertEquals(List.of(DAX, NASDAQ), markets.forDaysFrom(REMOVED_ON.minusDays(6)));
        assertEquals(List.of(DAX), markets.forDaysFrom(REMOVED_ON.plusDays(1)), "the look-back past its removal day owes it nothing");
    }

    @Test
    void aMarketAddedBackIsCapturedAndNoLongerOwedAsARemovedOne() {
        markets.remove(NASDAQ, REMOVED_ON);
        markets.add(NASDAQ);

        assertEquals(List.of(DAX, NASDAQ), markets.now());
        assertEquals(List.of(DAX, NASDAQ), markets.forDaysFrom(REMOVED_ON.plusDays(1)), "once, as a captured market");
    }

    @Test
    void theListenersHearEachRealChangeOnceAndANoOpIsNoChange() {
        markets.onAdded(epic -> heard.add("added " + epic));
        markets.onRemoved(epic -> heard.add("removed " + epic));

        assertTrue(markets.add(FTSE));
        assertFalse(markets.add(DAX), "already captured");
        assertTrue(markets.remove(DAX, REMOVED_ON));
        assertFalse(markets.remove(DAX, REMOVED_ON), "already gone");

        assertEquals(List.of("added " + FTSE, "removed " + DAX), heard);
        assertEquals(List.of(NASDAQ, FTSE), markets.now());
    }
}
