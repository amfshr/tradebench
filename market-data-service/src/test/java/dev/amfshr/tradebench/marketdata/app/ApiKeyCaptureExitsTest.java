package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.db.SingleInstanceLock.Standing;

/** The heartbeat's two exits: a lock another instance took, and a dead essential worker. */
class ApiKeyCaptureExitsTest {

    private final List<String> lines = new ArrayList<>();
    private final List<Integer> exits = new ArrayList<>();

    @Test
    void aTakenLockEndsTheProcessLoud() {
        ApiKeyCapture.verifyLock(() -> {
            throw new IllegalStateException("advisory lock lost");
        }, lines::add, exits::add);

        assertEquals(List.of("FATAL: advisory lock lost — it was taken while our session was gone"), lines);
        assertEquals(List.of(1), exits);
    }

    @Test
    void aHeldLockSaysNothing() {
        ApiKeyCapture.verifyLock(() -> Standing.HELD, lines::add, exits::add);

        assertEquals(List.of(), lines);
        assertEquals(List.of(), exits);
    }

    @Test
    void aReacquiredLockWarnsAndCarriesOn() {
        ApiKeyCapture.verifyLock(() -> Standing.REACQUIRED, lines::add, exits::add);

        assertEquals(List.of("WARN advisory lock re-acquired on a fresh session — the database restarted under us"
                + " and took the old session with it"), lines);
        assertEquals(List.of(), exits, "the lock is ours again: nothing to end");
    }

    @Test
    void anUnverifiableLockWarnsAndCarriesOn() {
        ApiKeyCapture.verifyLock(() -> Standing.UNVERIFIABLE, lines::add, exits::add);

        assertEquals(List.of("WARN advisory lock unverifiable — the database is unreachable, so nobody can take it"
                + " either; asking again next heartbeat"), lines);
        assertEquals(List.of(), exits, "an unreachable database is asked again, never abandoned");
    }

    @Test
    void aDeadWorkersFatalLineEndsTheProcess() {
        ApiKeyCapture.backstop("FATAL: the pump died", lines::add, exits::add);

        assertEquals(List.of("FATAL: the pump died"), lines);
        assertEquals(List.of(1), exits);
    }

    @Test
    void noFatalLineNoExit() {
        ApiKeyCapture.backstop(null, lines::add, exits::add);

        assertEquals(List.of(), lines);
        assertEquals(List.of(), exits);
    }
}
