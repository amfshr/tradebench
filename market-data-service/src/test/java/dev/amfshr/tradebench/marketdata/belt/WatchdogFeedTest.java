package dev.amfshr.tradebench.marketdata.belt;

import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.DAX;
import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.STREAMING;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.EventType;

/** What the watchdog is fed from the buffers, through the Supervisor's sweep: one market watched, so each verdict is a
 * resubscribe of it. The playbook's numbers: silent at 90 s; an episode's second remedy 120 s after its first. */
class WatchdogFeedTest {

    @Test
    void aReplayedLastSeenNeverFeeds() {
        SupervisorRig rig = new SupervisorRig();
        rig.supervisor.watch(DAX);
        rig.status(STREAMING);
        rig.sweep();
        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(5));
        rig.freshness.tick.put(DAX, rig.clock.monotonicNanos() + Duration.ofSeconds(5).toNanos());
        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(5)); // the one tick, at 10 s; the buffer repeats it from here

        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(85));
        assertEquals(List.of(), rig.stream.resubscribed, "95 s: silent 85 s");
        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(5));
        assertEquals(List.of(DAX), rig.stream.resubscribed, "100 s: silent 90 s since its one tick");

        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(115));
        assertEquals(List.of(DAX), rig.stream.resubscribed,
                "the same last-seen, read every sweep, never heals the episode and re-arms its remedy");
        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(5));
        assertEquals(List.of(DAX, DAX), rig.stream.resubscribed, "the episode's grace, exactly");
    }

    @Test
    void aWatchedMarketStartsFromTheBuffersCurrentValue() {
        SupervisorRig rig = new SupervisorRig();
        rig.freshness.tick.put(DAX, Duration.ofSeconds(5).toNanos()); // a tick from before it was watched
        rig.advance(Duration.ofHours(1));
        rig.supervisor.watch(DAX);
        rig.status(STREAMING);
        rig.sweep();

        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(85));
        rig.advanceAndSweep(Duration.ofSeconds(5).minusNanos(1));
        assertEquals(List.of(), rig.stream.resubscribed, "a nanosecond short of 90 s from its watch");

        rig.advanceAndSweep(Duration.ofNanos(1));
        assertEquals(List.of(DAX), rig.stream.resubscribed, "90 s from its watch, never from the old tick");
    }

    @Test
    void aFlagFeedsOnlyPastTheReaskMark() {
        SupervisorRig rig = new SupervisorRig();
        rig.supervisor.watch(DAX);
        rig.status(STREAMING);
        rig.sweep();
        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(90));
        assertEquals(List.of(DAX), rig.stream.resubscribed); // re-asked with its update count at 0
        rig.freshness.flag.put(DAX, "CLOSED"); // the old subscription's flag, no update since the re-ask

        rig.sweepEveryFiveSecondsFor(Duration.ofSeconds(120));
        assertEquals(List.of(DAX, DAX), rig.stream.resubscribed,
                "an update count equal to the re-ask's is not past it: the flag stood nothing down");

        rig.freshness.updates.put(DAX, 1L); // the new subscription's snapshot
        rig.sweepEveryFiveSecondsFor(Duration.ofMinutes(10));
        assertEquals(List.of(DAX, DAX), rig.stream.resubscribed, "one update past it: CLOSED is fed and stands it down");
        assertEquals(2, rig.count(EventType.WATCHDOG_STALE));
    }
}
