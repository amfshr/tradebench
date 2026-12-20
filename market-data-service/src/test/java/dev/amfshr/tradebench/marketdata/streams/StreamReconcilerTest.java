package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.events.Severity;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;

/** The key's markets kept to its streams, in place (E10-T4): a level-triggered reconcile and its refusals. */
class StreamReconcilerTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NASDAQ = "IX.D.NASDAQ.CASH.IP";
    private static final String FTSE = "IX.D.FTSE.DAILY.IP";
    private static final Instant NOW = Instant.parse("2026-12-21T14:32:00Z");

    private final List<String> changes = new ArrayList<>();
    private final RecordingEventLog events = new RecordingEventLog();
    private final List<String> log = new ArrayList<>();
    private List<UncheckedMarketStream> file = List.of(stream(1L, 1L, "platform", "demo", "platform-demo", DAX, NASDAQ));
    private final StreamReconciler reconciler = new StreamReconciler(assignment(file), () -> file,
            (removed, added) -> changes.add("-" + removed + " +" + added), events, log::add, () -> NOW);

    private static UncheckedMarketStream stream(long id, long version, String user, String environment, String key,
            String... markets) {
        return new UncheckedMarketStream(id, version, user, environment, key, List.of(markets), null);
    }

    private static KeyAssignment assignment(List<UncheckedMarketStream> streams) {
        return StreamCatalog.from(streams).forKey("platform-demo");
    }

    @Test
    void anEditIsHandedOverAsTheDifferenceWithWhatRunsAndARepeatedLookIsANoOp() {
        file = List.of(stream(1L, 2L, "platform", "demo", "platform-demo", DAX, FTSE));

        reconciler.reconcile();
        reconciler.reconcile(); // level-triggered (R10): the same desired state, nothing more to do

        assertEquals(List.of("-[" + NASDAQ + "] +[" + FTSE + "]"), changes);
        assertTrue(log.getLast().startsWith("streams: applied in place — 1 market added"), log.getLast());
        assertTrue(events.written.isEmpty(), "an applied change is the supervisor's to record, market by market");
    }

    @Test
    void aMarketMovedBetweenTwoOfTheKeysStreamsIsNoChange() {
        file = List.of(stream(1L, 2L, "platform", "demo", "platform-demo", DAX),
                stream(2L, 1L, "platform", "demo", "platform-demo", NASDAQ));

        reconciler.reconcile();

        assertEquals(List.of(), changes, "still streamed once, by the key: nothing to subscribe or unsubscribe");
    }

    @Test
    void marketsChangedWithTheVersionUnchangedAreRefusedOnceAndTheRunningMarketsKept() {
        // R5: every change bumps the version — a half-made edit is caught, as control-service will catch it
        file = List.of(stream(1L, 1L, "platform", "demo", "platform-demo", DAX, FTSE));

        reconciler.reconcile();
        reconciler.reconcile(); // the same refusal: said once, not every look (R4)

        assertEquals(List.of(), changes);
        assertEquals(1, events.written.size());
        assertEquals(EventType.STREAMS_REFUSED, events.written.getFirst().type());
        assertEquals(NOW, events.written.getFirst().eventTimeUtc());
        assertEquals(1, log.size());
        assertEquals(Severity.ERROR, LogLine.severityOf(log.getFirst()));
        assertTrue(log.getFirst().contains("stream 1's markets changed but its version did not go up"), log.getFirst());
    }

    @Test
    void aRestartLevelChangeIsRefusedAndTheRunningMarketsKept() {
        // R3: the key's owner or environment is the launcher's restart, never an in-place change
        file = List.of(stream(1L, 2L, "platform", "live", "platform-demo", DAX, NASDAQ));

        reconciler.reconcile();

        assertEquals(List.of(), changes);
        assertTrue(log.getFirst().contains("a restart-level change"), log.getFirst());
    }

    @Test
    void aChangedOwnerIsARestartLevelChangeToo() {
        file = List.of(stream(1L, 2L, "another-user", "demo", "platform-demo", DAX, NASDAQ));

        reconciler.reconcile();

        assertEquals(List.of(), changes);
        assertTrue(log.getFirst().contains("a restart-level change"), log.getFirst());
    }

    @Test
    void anInvalidFileIsRefusedAgainOnlyWhenItChangesAndAFixClearsTheRefusal() {
        file = List.of(stream(1L, 2L, "platform", "demo", "another-key", DAX)); // the key gone from the file
        reconciler.reconcile();
        reconciler.reconcile();
        file = List.of(stream(1L, 3L, "platform", "demo", "another-key", FTSE)); // edited, still without the key
        reconciler.reconcile();

        assertEquals(2, events.written.size(), "a refusal a distinct content, never one a look");
        assertTrue(log.getFirst().contains("no stream names the configured key"), log.getFirst());

        file = List.of(stream(1L, 4L, "platform", "demo", "platform-demo", DAX, NASDAQ));
        reconciler.reconcile();
        file = List.of(stream(1L, 3L, "platform", "demo", "another-key", FTSE)); // the same bad edit, made again
        reconciler.reconcile();

        assertEquals(3, events.written.size(), "a fix in between: the next refusal is said again");
        assertEquals(List.of(), changes, "the fix changed no market");
    }
}
