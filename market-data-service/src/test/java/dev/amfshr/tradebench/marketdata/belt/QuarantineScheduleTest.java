package dev.amfshr.tradebench.marketdata.belt;

import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.DAX;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.events.StreamState;

/** When a quarantined market is retried, through the Supervisor that quarantines and releases it: an hour first,
 * doubling each time, never more than a day. DAX is rejected; NASDAQ is its healthy witness. */
class QuarantineScheduleTest {

    @Test
    void releasedAtTheExactInstantNotBefore() {
        SupervisorRig rig = new SupervisorRig();
        rig.witnessNasdaq();
        quarantineAndRelease(rig, Duration.ofHours(1));

        rig.failToTheStrikeCeiling(DAX);
        rig.advanceAndSweep(Duration.ofHours(2).minusNanos(1));
        assertEquals(StreamState.QUARANTINED, rig.supervisor.stateOf(DAX), "a nanosecond short of the doubled wait");
        assertEquals(1, rig.count(EventType.MARKET_RELEASED));

        rig.advanceAndSweep(Duration.ofNanos(1));
        assertEquals(StreamState.CONNECTED_STREAMING, rig.supervisor.stateOf(DAX), "two hours, exactly");
        assertEquals(2, rig.count(EventType.MARKET_RELEASED));
    }

    @Test
    void theWaitDoublesAndStopsAtTheCap() {
        SupervisorRig rig = new SupervisorRig();
        rig.witnessNasdaq();
        for (Duration wait : List.of(Duration.ofHours(1), Duration.ofHours(2), Duration.ofHours(4),
                Duration.ofHours(8), Duration.ofHours(16), Duration.ofHours(24), Duration.ofHours(24))) {
            quarantineAndRelease(rig, wait);
        }
        List<String> times = rig.ofType(EventType.MARKET_RELEASED).stream()
                .map(event -> event.detail().get("quarantines").asText()).toList();
        assertEquals(List.of("1", "2", "3", "4", "5", "6", "7"), times);
    }

    @Test
    void forgetClearsTheCount() {
        SupervisorRig rig = new SupervisorRig();
        rig.witnessNasdaq();
        quarantineAndRelease(rig, Duration.ofHours(1));
        rig.failToTheStrikeCeiling(DAX);
        assertEquals(StreamState.QUARANTINED, rig.supervisor.stateOf(DAX));

        rig.supervisor.change(List.of(DAX), List.of());
        rig.sweep();
        rig.supervisor.change(List.of(), List.of(DAX));
        rig.sweep();
        assertEquals(StreamState.CONNECTED_STREAMING, rig.supervisor.stateOf(DAX), "removed: its quarantine went with it");

        quarantineAndRelease(rig, Duration.ofHours(1));
        ServiceEvent released = rig.ofType(EventType.MARKET_RELEASED).getLast();
        assertEquals(1, released.detail().get("quarantines").asInt(), "counted afresh from its return");
    }

    /** Quarantines DAX, then asserts it is held until exactly {@code wait} has passed and released then. */
    private static void quarantineAndRelease(SupervisorRig rig, Duration wait) {
        int released = rig.count(EventType.MARKET_RELEASED);
        rig.failToTheStrikeCeiling(DAX);
        assertEquals(StreamState.QUARANTINED, rig.supervisor.stateOf(DAX));
        rig.advanceAndSweep(wait.minusNanos(1));
        assertEquals(released, rig.count(EventType.MARKET_RELEASED), "held a nanosecond short of " + wait);
        rig.advanceAndSweep(Duration.ofNanos(1));
        assertEquals(released + 1, rig.count(EventType.MARKET_RELEASED), "released at " + wait + ", exactly");
    }
}
