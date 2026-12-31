package dev.amfshr.tradebench.marketdata.heal;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.OhlcPrices;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.marketdata.capture.GapDetector;
import dev.amfshr.tradebench.marketdata.capture.PostgresGapStore;
import dev.amfshr.tradebench.marketdata.capture.PostgresStore;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.PostgresEventLog;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/** E1-T6 ③: the heal's view of the record, read back from rows the stream really writes. */
class PostgresHealStoreTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NASDAQ = "IX.D.NASDAQ.CASH.IP";
    private static final String FTSE = "IX.D.FTSE.DAILY.IP";
    private static final Instant FAR = Instant.parse("9999-12-31T00:00:00Z"); // the last run's open end
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private PostgresStore stream;
    private PostgresEventLog events;
    private PostgresHealStore heal;

    @BeforeEach
    void clean() throws Exception {
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE ticks, bars_1m, service_events, bar_gaps RESTART IDENTITY");
        }
        stream = new PostgresStore(database.dataSource(), "platform", "ig-stream-demo");
        events = new PostgresEventLog(database.dataSource(), "platform", "ig-stream-demo", "test-run");
        heal = new PostgresHealStore(database.dataSource(), "platform", "ig-stream-demo", "ig-rest-demo", "test-run");
    }

    @AfterEach
    void closeTheStream() {
        stream.close(); // it holds a pooled connection for its life
    }

    @Test
    void aHealedBarIsWrittenUnderTheRestSourceAndCountsAsPresent() throws Exception {
        stream.write(bar("2026-10-15T10:00:00Z"));
        heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z")));

        assertEquals(Set.of(at("10:00:00"), at("10:01:00")),
                heal.barMinutes(DAX, at("00:00:00"), at("23:59:00")), "a minute is present from either source");
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT so.name FROM bars_1m b JOIN sources so ON so.id = b.source_id"
                     + " ORDER BY b.start_utc")) {
            r.next();
            assertEquals("ig-stream-demo", r.getString(1));
            r.next();
            assertEquals("ig-rest-demo", r.getString(1), "a healed minute is always told from a streamed one (P8)");
        }
    }

    @Test
    void aReHealedMinuteIsUpdatedInPlace() throws Exception {
        heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z")));
        OhlcPrices again = new OhlcPrices(new BigDecimal("3"), new BigDecimal("4"), new BigDecimal("3"), new BigDecimal("4"));
        heal.writeHealed(List.of(new Bar1m(DAX, Instant.parse("2026-10-15T10:01:00Z"), again, again, 7L)));

        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT count(*) OVER (), bid_c, ask_c, ltv FROM bars_1m")) {
            r.next();
            assertEquals(1, r.getInt(1), "a heal run again never writes the minute twice");
            assertEquals(new BigDecimal("4"), r.getBigDecimal(2), "the later heal's bid replaces the earlier's");
            assertEquals(new BigDecimal("4"), r.getBigDecimal(3), "and its ask");
            assertEquals(7L, r.getLong(4));
        }
    }

    @Test
    void everyBarOfOneHealIsWritten() {
        heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z"), bar("2026-10-15T10:02:00Z")));

        assertEquals(Set.of(at("10:01:00"), at("10:02:00")),
                heal.healedMinutes(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")), "each bar handed in lands");
    }

    @Test
    void healedMinutesAreTheRestSourcesOnly() {
        stream.write(bar("2026-10-15T10:00:00Z"));
        heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z")));

        assertEquals(Set.of(at("10:01:00")), heal.healedMinutes(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")),
                "a streamed minute is present but was never healed");
    }

    @Test
    void theFlagsAreReadBackInOrderAndTheOneInForceBeforeADay() {
        flag("2026-10-14T21:00:00Z", "CLOSED");
        flag("2026-10-15T06:00:00Z", "DEAL");
        flag("2026-10-15T21:00:00Z", "CLOSED");

        assertEquals("CLOSED", heal.flagBefore(DAX, at("00:00:00")), "the last change before midnight");
        assertEquals(List.of(new FlagChange(at("06:00:00"), "DEAL"), new FlagChange(at("21:00:00"), "CLOSED")),
                heal.flagChanges(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")));
        assertNull(heal.flagBefore(DAX, Instant.parse("2026-10-14T21:00:00Z")), "nothing before the first");
    }

    @Test
    void observationRunsFromEachBootsFirstStreamingStatusToTheLastSignOfLifeBeforeTheNext() throws Exception {
        lifecycle(EventType.SERVICE_START, "2026-10-15T10:00:00Z");
        status("2026-10-15T10:00:04Z", "CONNECTED:STREAM-SENSING");
        status("2026-10-15T10:00:05Z", "CONNECTED:WS-STREAMING");
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T11:00:30Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        lifecycle(EventType.SERVICE_START, "2026-10-15T12:00:00Z");
        status("2026-10-15T12:00:06Z", "CONNECTED:WS-STREAMING");

        List<Window> windows = heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z"));

        assertEquals(new Window(at("10:00:05"), at("11:00:30")), windows.get(0),
                "from the first streaming status — the handshake is not observing — to the last tick before the reboot");
        assertEquals(at("12:00:06"), windows.get(1).from());
        assertEquals(2, windows.size());
    }

    @Test
    void aProcessRunSpansItsBootToItsLastSignOfLifeStreamingOrNot() throws Exception {
        // the pump's view: it sees a gap if one process was up before and past it, outage or not
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        status("2026-10-15T21:10:00Z", "DISCONNECTED:WILL-RETRY");
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T23:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        lifecycle(EventType.SERVICE_START, "2026-10-16T01:00:00Z");

        List<Window> runs = heal.processRuns(DAX, at("00:00:00"), Instant.parse("2026-10-17T00:00:00Z"));

        assertEquals(new Window(at("08:00:00"), at("23:00:00")), runs.get(0),
                "one run from its boot through the outage to its last tick");
        assertEquals(Instant.parse("2026-10-16T01:00:00Z"), runs.get(1).from());
    }

    @Test
    void aStreamOutageInsideOneRunIsNotObserved() {
        // the doctrine review's finding 1: the process stays up while the stream is down, so a
        // reopen during the outage must read as unknown, not as the CLOSED flag still in force
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        status("2026-10-15T21:10:00Z", "DISCONNECTED:WILL-RETRY");
        status("2026-10-15T21:10:02Z", "CONNECTING");
        status("2026-10-15T22:30:00Z", "CONNECTED:WS-STREAMING");

        List<Window> windows = heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z"));

        assertEquals(new Window(at("08:00:05"), at("21:10:00")), windows.get(0));
        assertEquals(at("22:30:00"), windows.get(1).from(), "observed again only once it streamed");
    }

    @Test
    void aQuarantinedMarketObservesNothingFromItsQuarantineToTheRunsEndWhileTheOtherMarketDoes() {
        // B17: the connection streams on, so only the market's own row says it stopped observing — and only its release
        // row lifts it (E10-T4), never the stream coming back after an outage
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        quarantined(DAX, "2026-10-15T10:15:30Z");
        status("2026-10-15T10:30:00Z", "DISCONNECTED:WILL-RETRY");
        status("2026-10-15T11:00:00Z", "CONNECTED:WS-STREAMING");
        status("2026-10-15T12:00:00Z", "CONNECTED:WS-STREAMING"); // the run's last sign of life
        lifecycle(EventType.SERVICE_START, "2026-10-15T13:00:00Z");
        status("2026-10-15T13:00:05Z", "CONNECTED:WS-STREAMING");
        quarantined(NASDAQ, "2026-10-15T14:00:00Z"); // the later run's: it reaches back into no earlier one
        Instant dayEnd = Instant.parse("2026-10-16T00:00:00Z");

        List<Window> dax = heal.observed(DAX, at("00:00:00"), dayEnd);
        List<Window> nasdaq = heal.observed(NASDAQ, at("00:00:00"), dayEnd);

        assertEquals(List.of(new Window(at("08:00:05"), at("10:15:30"))), dax.subList(0, 1),
                "observed up to the quarantine's own instant, and not after the outage either");
        assertEquals(2, dax.size());
        assertEquals(at("13:00:05"), dax.get(1).from(), "the next run starts afresh: a quarantine never leaks across a boot");
        assertEquals(List.of(new Window(at("08:00:05"), at("10:30:00")), new Window(at("11:00:00"), at("12:00:00"))),
                nasdaq.subList(0, 2), "the other market observes as the connection says");
        assertEquals(new Window(at("13:00:05"), at("14:00:00")), nasdaq.get(2));
        assertEquals(3, nasdaq.size());
    }

    @Test
    void aMarketQuarantinedTwiceInOneRunStoppedObservingAtTheFirst() {
        // the belt writes one row a process (a quarantined market is never judged again) — but should two ever exist,
        // the first is when it stopped
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        quarantined(DAX, "2026-10-15T09:00:00Z");
        quarantined(DAX, "2026-10-15T09:20:00Z");

        assertEquals(List.of(new Window(at("08:00:05"), at("09:00:00"))),
                heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")));
    }

    @Test
    void aQuarantineAtTheInstantAMarketWouldStartObservingLeavesItUnobservedAllRun() {
        // the boundary: the quarantine row and the first streaming status at the same instant — nothing observed
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        quarantined(DAX, "2026-10-15T08:00:05Z");

        assertEquals(List.of(), heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")));
        assertEquals(1, heal.observed(NASDAQ, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")).size());
    }

    @Test
    void aMarketAddedMidRunIsOwedFromItsAddAndARemovedOneToItsRemoval() {
        // E10-T4: owed is not observed — a minute the key did not owe is never a gap and never asked of IG, so a market
        // added at 14:32 is not owed a morning, nor a removed one the rest of its day
        boot("2026-10-15T08:00:00Z", DAX, NASDAQ);
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        membership(EventType.MARKET_ADDED, FTSE, "2026-10-15T14:32:00Z");
        membership(EventType.MARKET_REMOVED, NASDAQ, "2026-10-15T16:45:10Z");
        Instant dayEnd = Instant.parse("2026-10-16T00:00:00Z");

        assertEquals(List.of(new Window(at("14:32:00"), FAR)),
                heal.owed(FTSE, at("00:00:00"), dayEnd), "left out of the boot, owed from its add's own instant");
        assertEquals(List.of(new Window(at("08:00:00"), at("16:45:10"))), heal.owed(NASDAQ, at("00:00:00"), dayEnd),
                "owed from the boot that lists it to the removal's own instant");
        assertEquals(List.of(new Window(at("08:00:00"), FAR)), heal.owed(DAX, at("00:00:00"), dayEnd));
        assertEquals(List.of(new Window(at("08:00:05"), FAR)), heal.observed(NASDAQ, at("00:00:00"), dayEnd),
                "what was observed is the connection's word still — owed is apart from it");
    }

    @Test
    void aRemovedMarketIsOwedAgainFromABootThatListsItAndABootThatNamesNoMarketsOwesThemAll() {
        lifecycle(EventType.SERVICE_START, "2026-10-15T07:00:00Z"); // before boots named their markets
        boot("2026-10-15T08:00:00Z", DAX);
        membership(EventType.MARKET_REMOVED, DAX, "2026-10-15T09:00:00Z");
        boot("2026-10-15T13:00:00Z", DAX, NASDAQ); // put back in the file, picked up by a restart
        Instant dayEnd = Instant.parse("2026-10-16T00:00:00Z");

        assertEquals(List.of(new Window(at("07:00:00"), at("09:00:00")), new Window(at("13:00:00"), FAR)),
                heal.owed(DAX, at("00:00:00"), dayEnd), "a downtime the market was the key's is owed — the heal is for it");
        assertEquals(List.of(new Window(at("07:00:00"), at("08:00:00")), new Window(at("13:00:00"), FAR)),
                heal.owed(NASDAQ, at("00:00:00"), dayEnd));
    }

    @Test
    void aReleasedQuarantineObservesNothingOnlyUntilItsReleaseAndASecondQuarantineStartsAnotherSpan() {
        // E10-T4, R7: B17's span ends at the release row — a quarantine is no longer the run's end
        lifecycle(EventType.SERVICE_START, "2026-10-15T08:00:00Z");
        status("2026-10-15T08:00:05Z", "CONNECTED:WS-STREAMING");
        quarantined(DAX, "2026-10-15T09:00:00Z");
        membership(EventType.MARKET_RELEASED, DAX, "2026-10-15T10:00:00Z");
        quarantined(DAX, "2026-10-15T11:00:00Z");

        assertEquals(List.of(new Window(at("08:00:05"), at("09:00:00")), new Window(at("10:00:00"), at("11:00:00"))),
                heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")));
    }

    @Test
    void aMarketRemovedOnADayIsOwedThatDayWhateverRestartCameAfterAndNotTheNext() {
        // E10-T4: the record says what the daily jobs owe a removed market — never a memory a restart loses
        LocalDate d = LocalDate.of(2026, 10, 15);
        boot("2026-10-14T20:00:00Z", DAX, NASDAQ);
        membership(EventType.MARKET_REMOVED, NASDAQ, "2026-10-15T16:45:10Z");
        boot("2026-10-15T22:00:00Z", DAX); // restarted before the 00:10 jobs: nothing in memory remembers NASDAQ

        assertEquals(List.of(DAX, NASDAQ), heal.on(d, List.of(DAX)), "the removal day is owed");
        assertEquals(List.of(DAX), heal.on(d.plusDays(1), List.of(DAX)), "and nothing after it");
    }

    @Test
    void aMarketDroppedByARestartIsOwedItsLastDayAndOneAddedLaterIsNotOwedTheDaysBefore() {
        LocalDate d = LocalDate.of(2026, 10, 15);
        boot("2026-10-14T20:00:00Z", DAX, NASDAQ);
        boot("2026-10-15T12:00:00Z", DAX); // NASDAQ left the file, picked up by a restart: no market_removed row
        membership(EventType.MARKET_ADDED, FTSE, "2026-10-16T09:00:00Z");

        assertEquals(List.of(DAX, NASDAQ), heal.on(d, List.of(DAX, FTSE)),
                "the boot before the day still names NASDAQ; FTSE, captured now, was owed nothing on the day");
        assertEquals(List.of(DAX, FTSE), heal.on(d.plusDays(1), List.of(DAX, FTSE)));
    }

    @Test
    void aMarketAddedAndRemovedBetweenTwoBootsIsFoundByItsOwnRowsAndOwedItsDay() {
        LocalDate d = LocalDate.of(2026, 10, 15);
        boot("2026-10-14T20:00:00Z", DAX);
        membership(EventType.MARKET_ADDED, NASDAQ, "2026-10-15T09:00:00Z");
        membership(EventType.MARKET_REMOVED, NASDAQ, "2026-10-15T16:00:00Z");
        boot("2026-10-15T22:00:00Z", DAX);

        assertEquals(List.of(DAX, NASDAQ), heal.on(d, List.of(DAX)), "no boot names it: only its add and removal rows do");
    }

    @Test
    void anotherKeysChildsBootNeverEndsWhatThisOneOwes() {
        // E10-T5, R5: each child its own instance — another key's boot, which lists none of this key's markets, is its own
        boot("2026-10-15T08:00:00Z", DAX);
        new PostgresEventLog(database.dataSource(), "platform", "ig-stream-live", "another-run").write(
                ServiceEvent.of(EventType.SERVICE_START, Instant.parse("2026-10-15T12:00:00Z")).withDetail(
                        MAPPER.createObjectNode().put("instance", "another-run").set("markets",
                                MAPPER.createArrayNode().add(NASDAQ))));

        assertEquals(List.of(new Window(at("08:00:00"), FAR)), heal.owed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")),
                "owed straight through the other instance's boot");
    }

    @Test
    void aNewKeyOwesNothingBeforeItsFirstBoot() {
        boot("2026-10-15T22:13:00Z", DAX);

        assertEquals(List.of(new Window(at("22:13:00"), FAR)), heal.owed(DAX, Instant.parse("2026-10-08T00:00:00Z"), FAR));
        assertEquals(List.of(), heal.on(LocalDate.of(2026, 10, 14), List.of(DAX)), "the day before it existed is no one's");
        assertEquals(List.of(DAX), heal.on(LocalDate.of(2026, 10, 15), List.of(DAX)));
    }

    @Test
    void aKeysHistoryUnderAnEarlierInstanceIsOwedFromItsFirstRecord() {
        stream.write(new Tick(DAX, Instant.parse("2026-10-10T09:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        boot("2026-10-15T08:00:00Z", DAX); // this instance's first row: the earlier instance's rows are not its

        assertEquals(List.of(new Window(Instant.parse("2026-10-10T09:00:00Z"), FAR)),
                heal.owed(DAX, Instant.parse("2026-10-08T00:00:00Z"), FAR));
        assertEquals(List.of(), heal.owed(NASDAQ, Instant.parse("2026-10-08T00:00:00Z"), FAR), "a market it never recorded");
    }

    @Test
    void aMarketIsOwedFromTheBootThatListsItThoughItsFirstTickCameAfter() {
        boot("2026-10-15T08:00:00Z", DAX);
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T08:00:13Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();

        assertEquals(List.of(new Window(at("08:00:00"), FAR)), heal.owed(DAX, at("00:00:00"), FAR));
    }

    @Test
    void aFirstRecordAfterABootThatLeftTheMarketOutOwesNoBackwardSpan() {
        boot("2026-10-15T08:00:00Z", NASDAQ);
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T10:00:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();

        assertEquals(List.of(), heal.owed(DAX, at("00:00:00"), FAR));
    }

    @Test
    void aBootRecordedBeforeBootsNamedTheirMarketsOwesTheMarketsCapturedNow() {
        // the days before v0.3.0's first boot: their rows name no markets, so they owe every market, as before T4
        lifecycle(EventType.SERVICE_START, "2026-10-14T20:00:00Z");

        assertEquals(List.of(DAX, NASDAQ), heal.on(LocalDate.of(2026, 10, 15), List.of(DAX, NASDAQ)));
    }

    @Test
    void historyBeforeAnyBootWasRecordedIsObservedToItsLastSignOfLife() throws Exception {
        // pre-E1-T6 history: no boot rows existed yet — taking it as unobserved would ask IG for every
        // minute of it and spend the week's allowance on days the stream did capture
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T09:30:00Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();
        lifecycle(EventType.SERVICE_START, "2026-10-15T12:00:00Z");

        List<Window> windows = heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z"));

        assertEquals(new Window(Instant.EPOCH, at("09:30:00")), windows.getFirst());
    }

    @Test
    void aRecordWithNoBootsAtAllIsObservedThroughout() {
        List<Window> windows = heal.observed(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z"));

        assertEquals(1, windows.size());
        assertEquals(Instant.EPOCH, windows.getFirst().from());
        assertTrue(windows.getFirst().to().isAfter(Instant.parse("2026-10-16T00:00:00Z")));
    }

    @Test
    void theFirstRecordIsTheEarliestStreamedTickOrBar() throws Exception {
        assertNull(heal.firstRecord(DAX), "nothing yet");
        stream.write(bar("2026-10-15T09:00:00Z"));
        stream.write(new Tick(DAX, Instant.parse("2026-10-15T08:59:10Z"), BigDecimal.ONE, BigDecimal.TWO));
        stream.flush();

        assertEquals(Instant.parse("2026-10-15T08:59:10Z"), heal.firstRecord(DAX));
    }

    @Test
    void anotherKeysBarsAndGapsOnTheSameMarketAreNotThisKeys() throws Exception {
        stream.write(bar("2026-10-15T10:00:00Z"));
        heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z")));
        PostgresStore live = new PostgresStore(database.dataSource(), "platform", "ig-stream-live");
        live.write(bar("2026-10-15T10:02:00Z"));
        live.close();
        PostgresHealStore liveHeal = new PostgresHealStore(database.dataSource(), "platform", "ig-stream-live", "ig-rest-live",
                "test-run-live");
        liveHeal.writeHealed(List.of(bar("2026-10-15T10:03:00Z")));
        new PostgresGapStore(database.dataSource(), "platform", "ig-stream-live")
                .record(new GapDetector.Gap(DAX, at("11:00:00"), at("11:02:00"), 3));

        assertEquals(Set.of(at("10:00:00"), at("10:01:00")), heal.barMinutes(DAX, at("00:00:00"), at("23:59:00")));
        assertEquals(Set.of(at("10:02:00"), at("10:03:00")), liveHeal.barMinutes(DAX, at("00:00:00"), at("23:59:00")));
        assertTrue(heal.openGapsEnding(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")).isEmpty(),
                "the live key's gap is never the demo heal's to close");
        assertEquals(1, liveHeal.openGapsEnding(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")).size());
    }

    @Test
    void anOpenGapIsClosedWithItsOutcomeAndAHealFoundGapIsRecordedOnce() throws Exception {
        new PostgresGapStore(database.dataSource(), "platform", "ig-stream-demo")
                .record(new GapDetector.Gap(DAX, at("10:00:00"), at("10:02:00"), 3));
        List<OpenGap> open = heal.openGapsEnding(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z"));
        assertEquals(1, open.size());

        heal.closeGap(open.getFirst().id(), at("23:59:00"), "healed");
        heal.recordHealedGap(DAX, new Run(at("12:30:00"), at("12:59:00")), at("23:59:00"), "tickless_at_source");
        heal.recordHealedGap(DAX, new Run(at("12:30:00"), at("12:59:00")), at("23:59:30"), "healed"); // a re-run

        assertTrue(heal.openGapsEnding(DAX, at("00:00:00"), Instant.parse("2026-10-16T00:00:00Z")).isEmpty());
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT heal_outcome, missing_minutes FROM bar_gaps ORDER BY gap_from_utc")) {
            r.next();
            assertEquals("healed", r.getString(1));
            r.next();
            assertEquals("healed", r.getString(1), "a re-run updates the row in place");
            assertEquals(30, r.getInt(2));
            assertTrue(!r.next(), "never a second row for the same span");
        }
    }

    private void flag(String iso, String dealFlag) {
        events.write(ServiceEvent.of(EventType.MARKET_STATE_CHANGE, Instant.parse(iso)).forEpic(DAX)
                .withDetail(MAPPER.createObjectNode().put("dealFlag", dealFlag)));
    }

    private void status(String iso, String status) {
        events.write(ServiceEvent.of(EventType.CONNECTION_STATUS, Instant.parse(iso))
                .withDetail(MAPPER.createObjectNode().put("status", status)));
    }

    private void quarantined(String epic, String iso) {
        events.write(ServiceEvent.of(EventType.MARKET_QUARANTINED, Instant.parse(iso)).forEpic(epic)
                .withDetail(MAPPER.createObjectNode().put("code", "21").put("leg", "PRICE")));
    }

    private void boot(String iso, String... markets) {
        com.fasterxml.jackson.databind.node.ObjectNode detail = MAPPER.createObjectNode().put("instance", "test-run");
        for (String market : markets) {
            detail.withArray("markets").add(market);
        }
        events.write(ServiceEvent.of(EventType.SERVICE_START, Instant.parse(iso)).withDetail(detail));
    }

    private void membership(EventType type, String epic, String iso) {
        events.write(ServiceEvent.of(type, Instant.parse(iso)).forEpic(epic));
    }

    private void lifecycle(EventType type, String iso) {
        events.write(ServiceEvent.of(type, Instant.parse(iso)).withDetail(MAPPER.createObjectNode().put("instance", "test-run")));
    }

    private static Instant at(String time) {
        return Instant.parse("2026-10-15T" + time + "Z");
    }

    private static Bar1m bar(String iso) {
        OhlcPrices p = new OhlcPrices(BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE, BigDecimal.TWO);
        return new Bar1m(DAX, Instant.parse(iso), p, p, null);
    }
}
