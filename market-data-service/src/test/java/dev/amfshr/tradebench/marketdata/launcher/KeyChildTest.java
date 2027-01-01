package dev.amfshr.tradebench.marketdata.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.List;
import java.util.OptionalInt;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyState;

/** One key's child: its back-off ladder across a park, and where it stands when more than one thing is true of it. */
class KeyChildTest {

    private static final KeyAssignment KEY = StreamCatalog.from(List.of(new UncheckedMarketStream(1L, 1L, "platform",
            "demo", "platform-demo", List.of("IX.D.DAX.DAILY.IP"), null))).forKey("platform-demo");

    private static final ChildProcess RUNNING = new ChildProcess() {
        @Override
        public OptionalInt exit() {
            return OptionalInt.empty();
        }

        @Override
        public void stop() {
        }

        @Override
        public void kill() {
        }

        @Override
        public boolean awaitExit(Duration wait) {
            return false;
        }
    };

    @Test
    void unparkStartsTheLadderAfresh() {
        KeyChild child = new KeyChild(KEY);
        assertEquals(Duration.ofSeconds(5), child.crashed(0));
        assertEquals(Duration.ofSeconds(10), child.crashed(1), "the ladder climbs: the next would be 20 s");
        child.park(2);

        child.unpark();

        assertEquals(Duration.ofSeconds(5), child.crashed(3), "started again after a park, its first crash waits 5 s");
    }

    @Test
    void stateFollowsItsPrecedence() {
        KeyChild child = new KeyChild(KEY);
        assertEquals(KeyState.BACKING_OFF, child.state(false), "nothing else true: waiting out its back-off");
        child.stoppedCleanly = true;
        assertEquals(KeyState.STOPPED, child.state(false));
        child.park(0);
        assertEquals(KeyState.PARKED, child.state(false), "parked outranks stopped");
        assertEquals(KeyState.REFUSED, child.state(true), "a refused file outranks parked: the keys folder is fixed first");
        child.predecessor = RUNNING;
        assertEquals(KeyState.STOPPING, child.state(true), "an old child letting go outranks a refusal");
        child.process = RUNNING;
        assertEquals(KeyState.RUNNING, child.state(true), "a running child outranks everything");
    }
}
