package dev.amfshr.tradebench.marketdata.store;

import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.store.SingleInstanceLock.Standing;

class SingleInstanceLockTest extends PostgresTestBase {

    private static final String KEY = "platform-demo";

    @Test
    void twoKeysRunSideBySideEachHoldingItsOwnLock() {
        // E10-T5, R1: the launcher's children — one a key — never refuse each other
        try (SingleInstanceLock demo = SingleInstanceLock.acquire(database, KEY);
                SingleInstanceLock live = SingleInstanceLock.acquire(database, "platform-live")) {
            assertEquals(Standing.HELD, demo.verify());
            assertEquals(Standing.HELD, live.verify());
            assertThrows(IllegalStateException.class, () -> SingleInstanceLock.acquire(database, "platform-live"),
                    "a second collector for one key is still refused");
        }
    }

    @Test
    void aKeyWhoseNameHashesNegativeIsLockedAndFoundInPgLocksToo() throws Exception {
        String negative = "platform-demo-z";
        assertTrue(SingleInstanceLock.keyHalf(negative) < 0, "the case pg_locks reads as an unsigned oid");
        try (SingleInstanceLock lock = SingleInstanceLock.acquire(database, negative);
                Connection admin = database.dedicatedConnection();
                PreparedStatement held = admin.prepareStatement("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory'"
                        + " AND classid::bigint = ? AND objid::bigint = ? AND objsubid = 2")) {
            held.setLong(1, SingleInstanceLock.SERVICE & 0xFFFF_FFFFL);
            held.setLong(2, SingleInstanceLock.keyHalf(negative) & 0xFFFF_FFFFL);
            try (ResultSet result = held.executeQuery()) {
                result.next();
                assertEquals(1, result.getLong(1), "the two-int lock, its key half read back as the unsigned oid");
            }
            assertThrows(IllegalStateException.class, () -> SingleInstanceLock.acquire(database, negative));
        }
    }

    @Test
    void secondInstanceIsRefusedWhileTheFirstHoldsTheLock() {
        // Each acquire opens its own dedicated session, so this is a genuine
        // cross-session exclusivity check, not advisory-lock re-entrancy.
        try (SingleInstanceLock first = SingleInstanceLock.acquire(database, KEY)) {
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> SingleInstanceLock.acquire(database, KEY));
            assertTrue(thrown.getMessage().contains("refusing to run"));
        }
    }

    @Test
    void closeReleasesTheLockForANewSession() {
        SingleInstanceLock first = SingleInstanceLock.acquire(database, KEY);
        first.close();

        // A NEW dedicated session must succeed — this pins release itself: if close()
        // leaked the session (the pooled-connection defect), this acquire is refused.
        try (SingleInstanceLock second = SingleInstanceLock.acquire(database, KEY)) {
            assertTrue(true);
        }
    }

    @Test
    void aHeartbeatOnAHeldLockFindsItHeld() {
        try (SingleInstanceLock lock = SingleInstanceLock.acquire(database, KEY)) {
            assertEquals(Standing.HELD, lock.verify());
            assertThrows(IllegalStateException.class, () -> SingleInstanceLock.acquire(database, KEY),
                    "still exclusive after the check");
        }
    }

    @Test
    void aLockWhoseSessionDiedIsReacquiredOnAFreshSession() throws Exception {
        // Re-review 1: a Postgres restart the sink holds through (D28) ends every session; the idle
        // lock connection never learns it, and the process would stream on holding no lock. The
        // heartbeat must find the dead session and take the lock again.
        try (SingleInstanceLock lock = SingleInstanceLock.acquire(database, KEY)) {
            terminateTheLockHoldersSession();

            assertEquals(Standing.REACQUIRED, lock.verify());
            assertThrows(IllegalStateException.class, () -> SingleInstanceLock.acquire(database, KEY),
                    "the fresh session holds it — a second launch is refused again");
            assertEquals(Standing.HELD, lock.verify());
        }
    }

    @Test
    void aLockTakenByAnotherInstanceWhileOurSessionWasDeadIsRefusedLoud() throws Exception {
        // Fail closed: whoever holds the lock runs. If a second launch took it in the gap, we leave.
        SingleInstanceLock ours = SingleInstanceLock.acquire(database, KEY);
        terminateTheLockHoldersSession();
        try (SingleInstanceLock theirs = SingleInstanceLock.acquire(database, KEY)) {
            IllegalStateException thrown = assertThrows(IllegalStateException.class, ours::verify);
            assertTrue(thrown.getMessage().contains("refusing to run"));
        }
    }

    @Test
    void aLockUnverifiableWhileTheDatabaseIsDownIsAskedAgainNotAbandoned() throws Exception {
        // The hold-through case itself: the database is gone, so is our session — and so is every
        // other instance's chance at the lock. Report, keep capturing, take it back when it returns.
        AtomicBoolean down = new AtomicBoolean();
        SingleInstanceLock.SessionSource sessions = () -> {
            if (down.get()) {
                throw new SQLException("connection refused", "08001");
            }
            return database.dedicatedConnection();
        };
        try (SingleInstanceLock lock = SingleInstanceLock.acquire(sessions, KEY)) {
            terminateTheLockHoldersSession();
            down.set(true);

            assertEquals(Standing.UNVERIFIABLE, lock.verify());
            assertEquals(Standing.UNVERIFIABLE, lock.verify(), "asked again, never given up on");

            down.set(false);
            assertEquals(Standing.REACQUIRED, lock.verify());
        }
    }

    @Test
    void aSessionWhoseLockQueryFailsIsClosedNotLeaked() throws Exception {
        // Asked every heartbeat, a session opened and then left unasked would leak one raw connection
        // per minute of a wedged outage (the server answers the connect, the lock query times out).
        Connection real = database.dedicatedConnection();
        AtomicBoolean closed = new AtomicBoolean();
        Connection unanswering = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        throw new SQLException("canceling statement due to statement timeout", "57014");
                    }
                    if (method.getName().equals("close")) {
                        closed.set(true);
                    }
                    return method.invoke(real, args);
                });

        assertThrows(PersistenceException.class, () -> SingleInstanceLock.acquire(() -> unanswering, KEY));

        assertTrue(closed.get(), "the session that could not be asked is closed, not kept");
    }

    /** What a database restart does to the lock's session, without restarting the container: the
     * backend holding our advisory key is terminated and the lock released with it. */
    private static void terminateTheLockHoldersSession() throws Exception {
        String holder = "FROM pg_locks WHERE locktype = 'advisory'"
                + " AND classid::bigint = ? AND objid::bigint = ? AND pid <> pg_backend_pid()";
        try (Connection admin = database.dedicatedConnection()) {
            try (PreparedStatement terminate = admin.prepareStatement("SELECT pg_terminate_backend(pid) " + holder)) {
                terminate.setLong(1, SingleInstanceLock.SERVICE & 0xFFFF_FFFFL);
                terminate.setLong(2, SingleInstanceLock.keyHalf(KEY) & 0xFFFF_FFFFL);
                try (ResultSet result = terminate.executeQuery()) {
                    assertTrue(result.next(), "a session holding the lock to terminate");
                    assertTrue(result.getBoolean(1));
                }
            }
            try (PreparedStatement gone = admin.prepareStatement("SELECT count(*) " + holder)) {
                gone.setLong(1, SingleInstanceLock.SERVICE & 0xFFFF_FFFFL);
                gone.setLong(2, SingleInstanceLock.keyHalf(KEY) & 0xFFFF_FFFFL);
                for (int attempt = 0; attempt < 50; attempt++) { // the backend exits asynchronously
                    try (ResultSet result = gone.executeQuery()) {
                        result.next();
                        if (result.getLong(1) == 0) {
                            return;
                        }
                    }
                    Thread.sleep(100);
                }
            }
            throw new AssertionError("the lock holder's session did not end within 5s");
        }
    }
}
