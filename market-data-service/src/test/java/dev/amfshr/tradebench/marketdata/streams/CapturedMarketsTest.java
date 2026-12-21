package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The markets a key captures now, changed in place (E10-T4). */
class CapturedMarketsTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NASDAQ = "IX.D.NASDAQ.CASH.IP";
    private static final String FTSE = "IX.D.FTSE.DAILY.IP";

    private final CapturedMarkets markets = new CapturedMarkets(List.of(DAX, NASDAQ));
    private final List<String> heard = new ArrayList<>();

    @Test
    void theListenersHearEachRealChangeOnceAndANoOpIsNoChange() {
        markets.onAdded(epic -> heard.add("added " + epic));
        markets.onRemoved(epic -> heard.add("removed " + epic));

        assertTrue(markets.add(FTSE));
        assertFalse(markets.add(DAX), "already captured");
        assertTrue(markets.remove(DAX));
        assertFalse(markets.remove(DAX), "already gone");

        assertEquals(List.of("added " + FTSE, "removed " + DAX), heard);
        assertEquals(List.of(NASDAQ, FTSE), markets.now());
    }
}
