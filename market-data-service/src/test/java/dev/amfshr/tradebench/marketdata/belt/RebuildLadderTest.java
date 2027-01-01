package dev.amfshr.tradebench.marketdata.belt;

import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.DAX;
import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.DISCONNECTED;
import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.NASDAQ;
import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.STREAMING;
import static dev.amfshr.tradebench.marketdata.belt.SupervisorRig.WILL_RETRY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/** The rebuild ladder's pacing, budget, ceiling and owed rebuilds, through the Supervisor that acts on them. */
class RebuildLadderTest {

    // the playbook's floor: with jitter 1.0 the first rung's one second is lifted to five
    private static final Duration FLOOR = Duration.ofSeconds(5);
    private static final Duration BUDGET = Duration.ofMinutes(10);
    private static final int CEILING = 10;

    @Test
    void pacingIsExactAtTheBoundary() {
        SupervisorRig rig = new SupervisorRig();
        rig.stream.failed = true;
        rig.status(WILL_RETRY);
        rig.sweep();
        rig.advanceAndSweep(Duration.ofSeconds(120)); // the stuck substate's rebuild, which leaves the stream down
        assertEquals(1, rig.stream.rebuilds);

        rig.advanceAndSweep(FLOOR.minusNanos(1));
        assertEquals(1, rig.stream.rebuilds, "a nanosecond inside the floor: paced out");

        rig.advanceAndSweep(Duration.ofNanos(1));
        assertEquals(2, rig.stream.rebuilds, "the floor, exactly: asked again");
    }

    @Test
    void theBudgetRunsFromTheFirstRebuild() {
        SupervisorRig rig = new SupervisorRig();
        rig.stream.failed = true;
        rig.status(DISCONNECTED);
        rig.sweep(); // the death's rebuild, at once: the budget starts here
        assertEquals(1, rig.stream.rebuilds);

        for (int step = 0; step < BUDGET.toSeconds() / 5 - 1; step++) {
            rig.advanceAndSweep(Duration.ofSeconds(5));
        }
        rig.advanceAndSweep(Duration.ofSeconds(5).minusNanos(1));
        assertEquals(0, rig.count(EventType.FEED_DEAD), "a nanosecond inside the budget");
        assertTrue(rig.stream.rebuilds > 2, "later rebuilds ran and did not restart it: " + rig.stream.rebuilds);

        rig.advanceAndSweep(Duration.ofNanos(1));
        assertEquals("budget", rig.single(EventType.FEED_DEAD).detail().get("reason").asText(),
                "the budget, exactly, from the first rebuild");
    }

    @Test
    void onlyConnectedRebuildsCountTowardTheCeiling() {
        SupervisorRig rig = new SupervisorRig(BeltTuning.playbook().withGiveUpAfter(Duration.ofDays(1)));
        rig.stream.failed = true;
        rig.status(DISCONNECTED);
        rig.sweep();
        for (int failed = 1; failed < 16; failed++) {
            rig.advanceAndSweep(Duration.ofSeconds(60)); // the backoff's cap
        }
        assertEquals(16, rig.stream.rebuilds);
        assertEquals(0, rig.count(EventType.FEED_DEAD), "sixteen rebuilds that never connected: no ceiling");

        rig.stream.failed = false;
        for (int connected = 0; connected < CEILING; connected++) {
            rig.advanceAndSweep(Duration.ofSeconds(60));
            rig.status(DISCONNECTED); // each new connection dies too
        }
        assertEquals(16 + CEILING, rig.stream.rebuilds);
        assertEquals(0, rig.count(EventType.FEED_DEAD), "ten connected: the ceiling is reached, not passed");

        rig.advanceAndSweep(Duration.ofSeconds(60));
        assertEquals(16 + CEILING, rig.stream.rebuilds);
        assertEquals("ceiling", rig.single(EventType.FEED_DEAD).detail().get("reason").asText());
    }

    @Test
    void theFirstDeathWins() {
        SupervisorRig rig = new SupervisorRig();
        rig.status(DISCONNECTED);
        rig.sweep(); // a rebuild, so the next is paced
        long firstSignal = rig.clock.monotonicNanos() + Duration.ofSeconds(1).toNanos();

        rig.advance(Duration.ofSeconds(1));
        rig.supervisor.onServerError(rig.stream.generation, 41, "first");
        rig.sweep();
        rig.advance(Duration.ofSeconds(1));
        rig.status(DISCONNECTED);
        rig.sweep();
        assertEquals(1, rig.stream.rebuilds, "both deaths latched inside the floor");

        rig.advanceAndSweep(FLOOR.minusSeconds(2));
        assertEquals(2, rig.stream.rebuilds, "one rebuild answers both");
        ServiceEvent dead = rig.ofType(EventType.CONNECTION_DEAD).getLast();
        assertEquals(rig.wallAt(firstSignal), dead.eventTimeUtc(), "dated by the first signal");
        assertEquals("{\"code\":41,\"message\":\"first\"}", String.valueOf(dead.detail()));
    }

    @Test
    void theFirstOwedAskKeepsItsPlace() {
        SupervisorRig rig = new SupervisorRig();
        rig.status(DISCONNECTED);
        rig.sweep();
        rig.stream.removeRefused = true;
        long firstAsk = rig.clock.monotonicNanos() + Duration.ofSeconds(1).toNanos();

        rig.advance(Duration.ofSeconds(1));
        rig.supervisor.change(List.of(DAX), List.of());
        rig.sweep();
        rig.advance(Duration.ofSeconds(1));
        rig.supervisor.change(List.of(NASDAQ), List.of());
        rig.sweep();
        assertTrue(rig.log.contains("belt UNSUBSCRIBE_REFUSED " + NASDAQ
                + " paced out — answered by the UNSUBSCRIBE_REFUSED rebuild already asked for"), rig.log.toString());

        rig.advanceAndSweep(FLOOR.minusSeconds(2));
        assertEquals(2, rig.stream.rebuilds, "one rebuild answers both asks");
        ServiceEvent reason = rig.single(EventType.UNSUBSCRIBE_REFUSED);
        assertEquals(DAX, reason.epic(), "the record keeps the first ask");
        assertEquals(rig.wallAt(firstAsk), reason.eventTimeUtc());
    }

    @Test
    void aResumeResetsThePacing() {
        SupervisorRig rig = new SupervisorRig();
        rig.status(DISCONNECTED);
        rig.sweep();
        rig.advance(Duration.ofSeconds(1));
        rig.status(STREAMING);
        rig.sweep();
        assertEquals(1, rig.count(EventType.RECONNECT));

        rig.status(DISCONNECTED);
        rig.sweep();
        assertEquals(2, rig.stream.rebuilds, "a second outage's first rebuild is never paced by the first's");
    }
}
