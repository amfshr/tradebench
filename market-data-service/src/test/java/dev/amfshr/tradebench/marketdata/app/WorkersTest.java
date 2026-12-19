package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.LogLine;

/** The workers' threads: the shutdown hook is registered before boot (E1-T10 #24), so its joins must survive the window. */
class WorkersTest {

    @Test
    void joiningAThreadThatWasNeverStartedReturnsAtOnce() {
        // A SIGTERM during the boot budget finds the worker threads created but not started; the
        // JDK's timed join throws on such a thread, which would end the hook before it closed anything.
        Thread neverStarted = new Thread(() -> { }, "capture-pump");

        assertTrue(Workers.join(neverStarted));
    }
    @Test
    void joiningAFinishedThreadReportsItStopped() throws InterruptedException {
        Thread finished = new Thread(() -> { }, "capture-pump");
        finished.start();
        finished.join();

        assertTrue(Workers.join(finished));
    }

    @Test
    void aDeadWorkerThatIsNotEssentialIsAnErrorOnEveryBeatAndCaptureRunsOn() {
        // D44, R3: one line is easy to miss — the dead worker is said every beat until the restart
        Workers workers = new Workers();
        workers.watch(() -> false, () -> "jobs runner died");
        List<String> log = new ArrayList<>();

        assertNull(workers.check(log::add), "not essential: the process lives on");
        assertNull(workers.check(log::add));

        assertEquals(List.of(LogLine.error("jobs runner died"), LogLine.error("jobs runner died")), log);
    }

    @Test
    void aDeadEssentialWorkerIsTheFatalLineAndTheOthersAreStillSaid() throws InterruptedException {
        Workers workers = new Workers();
        workers.thread("capture-pump", () -> { }, true, () -> "capture pump died");
        workers.watch(() -> false, () -> "jobs runner died");
        workers.watch(() -> true, () -> "never said");
        workers.start();
        assertTrue(workers.join("capture-pump"));
        List<String> log = new ArrayList<>();

        assertEquals("FATAL: capture pump died", workers.check(log::add));
        assertEquals(List.of(LogLine.error("jobs runner died")), log);
    }

    @Test
    void livingWorkersSayNothing() {
        Workers workers = new Workers();
        workers.watch(() -> true, () -> "never said");
        List<String> log = new ArrayList<>();

        assertNull(workers.check(log::add));
        assertEquals(List.of(), log);
    }
}
