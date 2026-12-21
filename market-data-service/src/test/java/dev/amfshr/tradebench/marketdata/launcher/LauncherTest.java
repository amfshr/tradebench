package dev.amfshr.tradebench.marketdata.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.events.Severity;

/** One collector a key (E10-T5): the keys reconciled, the crash back-off, each child's environment its own. */
class LauncherTest {

    private static final String DEMO = "platform-demo";
    private static final String LIVE = "platform-live";

    /** A child the test ends at will: an exit code, or a stop that it obeys (or not). */
    private static final class FakeChild implements ChildProcess {
        final String key;
        final Map<String, String> env;
        Integer exitCode;
        boolean stopped;
        boolean killed;
        boolean obeysStop = true;

        FakeChild(String key, Map<String, String> env) {
            this.key = key;
            this.env = env;
        }

        @Override
        public OptionalInt exit() {
            return exitCode == null ? OptionalInt.empty() : OptionalInt.of(exitCode);
        }

        @Override
        public void stop() {
            stopped = true;
            if (obeysStop) {
                exitCode = 143;
            }
        }

        @Override
        public void kill() {
            killed = true;
            exitCode = 137;
        }

        @Override
        public boolean awaitExit(Duration wait) {
            if (exitCode == null) {
                clock[0] += wait.toNanos(); // waited the whole of it, in vain
            }
            return exitCode != null;
        }
    }

    @TempDir
    Path keysDir;

    private static final long[] clock = new long[1]; // the fake monotonic clock, shared with the children's waits
    private final List<FakeChild> started = new ArrayList<>();
    private final List<String> log = new ArrayList<>();
    private List<UncheckedMarketStream> streams;
    private Launcher launcher;

    private static UncheckedMarketStream stream(long id, String user, String environment, String key, String... markets) {
        return new UncheckedMarketStream(id, 1L, user, environment, key, List.of(markets), null);
    }

    private void keyFile(String key, String body) throws IOException {
        Files.writeString(keysDir.resolve(key + ".env"), body);
    }

    @BeforeEach
    void setUp() throws IOException {
        clock[0] = 0;
        keyFile(DEMO, "IG_DEMO_IDENTIFIER='synthetic-demo-user'\nIG_DEMO_API_KEY=synthetic-demo-api\n");
        keyFile(LIVE, "# the live key: a trading credential\nIG_LIVE_IDENTIFIER=\"synthetic-live-user\"\nIG_LIVE_API_KEY='synthetic-live-api'\n");
        streams = List.of(stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher = new Launcher(() -> streams, new KeyFiles(keysDir), (key, env) -> {
            FakeChild child = new FakeChild(key, env);
            started.add(child);
            return child;
        }, () -> clock[0], log::add, Map.of("TRADEBENCH_STREAMS_FILE", "/synthetic/streams/streams.yaml",
                "TRADEBENCH_DB_URL", "jdbc:postgresql://db.example:5432/synthetic", "TRADEBENCH_KEYS_DIR", "/synthetic/keys",
                "TRADEBENCH_PING_URL", "https://ping.example/synthetic", "TRADEBENCH_CHILD_HEAP", "512m",
                "TRADEBENCH_CHILD_COMMAND", "/synthetic/bin/market-data-service", "IG_DEMO_PASSWORD", "a-stray-credential",
                "OTEL_RESOURCE_ATTRIBUTES", "service.instance.id=box-01,deployment.environment=production"), "box-01", 4242L,
                "512m");
    }

    private FakeChild child(String key) {
        return started.stream().filter(c -> c.key.equals(key)).reduce((first, second) -> second).orElseThrow();
    }

    private void advance(Duration by) {
        clock[0] += by.toNanos();
        launcher.tick();
    }

    @Test
    void eachKeyGetsOneChildAndEachChildOnlyItsOwnKeysCredentials() throws Exception {
        launcher.reconcile();

        assertEquals(List.of(DEMO, LIVE), started.stream().map(c -> c.key).toList());
        Map<String, String> demo = child(DEMO).env;
        assertEquals("synthetic-demo-user", demo.get("IG_DEMO_IDENTIFIER"), "its own key's file, unquoted");
        assertFalse(demo.containsKey("IG_LIVE_API_KEY"), "never another key's");
        assertFalse(demo.containsKey("IG_DEMO_PASSWORD"), "never a credential from the launcher's own environment");
        assertEquals("synthetic-live-api", child(LIVE).env.get("IG_LIVE_API_KEY"));
        assertEquals(DEMO, demo.get("TRADEBENCH_KEY"));
        assertEquals("box-01-" + DEMO, demo.get("TRADEBENCH_INSTANCE"), "an instance a child (R5)");
        assertEquals("service.instance.id=box-01-" + DEMO + ",deployment.environment=production",
                demo.get("OTEL_RESOURCE_ATTRIBUTES"), "its own instance, the box's other attributes kept");
        assertEquals("4242", demo.get("TRADEBENCH_LAUNCHER_PID"), "the launcher's pid: it never outlives it (R3)");
        assertEquals("-Xmx512m", demo.get("JAVA_OPTS"), "a fixed heap (R6)");
        assertEquals("/synthetic/streams/streams.yaml", demo.get("TRADEBENCH_STREAMS_FILE"), "the rest of its settings");
        for (String launcherOnly : List.of("TRADEBENCH_PING_URL", "TRADEBENCH_KEYS_DIR", "TRADEBENCH_CHILD_HEAP",
                "TRADEBENCH_CHILD_COMMAND")) {
            assertFalse(demo.containsKey(launcherOnly), launcherOnly + " is the launcher's alone — one dead-man check (R8)");
        }
    }

    @Test
    void aCrashedChildIsRestartedOnTheBackOffAndTheOtherNeverTouched() throws Exception {
        launcher.reconcile();
        FakeChild live = child(LIVE);
        List<Duration> waits = new ArrayList<>();
        for (int crash = 0; crash < 8; crash++) {
            int before = started.size();
            child(DEMO).exitCode = 1;
            launcher.tick();
            long crashedAt = clock[0];
            while (started.size() == before) {
                advance(Duration.ofSeconds(1));
            }
            waits.add(Duration.ofNanos(clock[0] - crashedAt));
        }

        assertEquals(List.of(Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(20), Duration.ofSeconds(40),
                Duration.ofSeconds(80), Duration.ofSeconds(160), Duration.ofMinutes(5), Duration.ofMinutes(5)), waits,
                "5 s, doubling, capped at 5 minutes — never giving up (R2)");
        assertTrue(started.stream().filter(c -> c.key.equals(LIVE)).count() == 1 && !live.stopped,
                "the other key's child never touched");
        assertEquals(8, launcher.restarts());
        assertEquals(Severity.ERROR, LogLine.severityOf(log.stream().filter(l -> l.contains("exited 1")).findFirst().orElseThrow()));
    }

    @Test
    void aRestartIsNotOneMomentEarlyAndTenHealthyMinutesStartTheLadderAfresh() throws Exception {
        launcher.reconcile();
        child(DEMO).exitCode = 1;
        launcher.tick();
        clock[0] += Duration.ofSeconds(5).toNanos() - 1;
        launcher.tick();
        assertEquals(2, started.size(), "a nanosecond early: not yet");
        clock[0] += 1;
        launcher.tick();
        assertEquals(3, started.size(), "the five seconds, exactly");

        clock[0] += Launcher.HEALTHY.toNanos(); // it runs ten minutes, then crashes
        child(DEMO).exitCode = 1;
        launcher.tick();
        clock[0] += Duration.ofSeconds(5).toNanos();
        launcher.tick();
        assertEquals(4, started.size(), "the ladder starts again at five seconds, not ten");
    }

    @Test
    void aChildThatExitsCleanlyIsNotRestarted() throws Exception {
        launcher.reconcile();
        child(DEMO).exitCode = 0;
        launcher.tick();

        advance(Duration.ofMinutes(10));
        launcher.reconcile();

        assertEquals(2, started.size(), "a clean stop is the operator's — never restarted (R2)");
        assertTrue(log.contains("launcher: " + DEMO + " exited cleanly — not restarted"));
    }

    @Test
    void aKeyLeavingTheStreamsStopsItsChildAndAChangedOwnerOrEnvironmentRestartsIt() throws Exception {
        launcher.reconcile();
        streams = List.of(stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP", "IX.D.FTSE.DAILY.IP"));

        launcher.reconcile();

        assertTrue(child(LIVE).stopped, "its key left: stopped");
        assertFalse(child(DEMO).stopped, "a markets change is the child's own (E10-T4): never a restart");
        advance(Duration.ofMinutes(10));
        assertEquals(2, started.size(), "a stopped key is never restarted");

        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile();
        launcher.tick(); // its successor starts once it has let go of the key's lock
        assertTrue(started.get(0).stopped, "a changed owner is the restart-level change (D42)");
        assertEquals(3, started.size());
        assertEquals(DEMO, started.get(2).key);
    }

    @Test
    void aKeyWithNoEnvFileIsRefusedOnceAndTheOtherKeysRunUntilItsFileArrives() throws Exception {
        Files.delete(keysDir.resolve(LIVE + ".env"));

        launcher.reconcile();
        launcher.reconcile();

        assertEquals(List.of(DEMO), started.stream().map(c -> c.key).toList());
        List<String> refusals = log.stream().filter(l -> l.contains("has no env file")).toList();
        assertEquals(1, refusals.size(), "said once, not every look");
        assertEquals(Severity.ERROR, LogLine.severityOf(refusals.getFirst()));
        keyFile(LIVE, "IG_LIVE_API_KEY=synthetic-live-api\n");
        launcher.reconcile();
        assertEquals(List.of(DEMO, LIVE), started.stream().map(c -> c.key).toList());
    }

    @Test
    void invalidStreamsKeepEveryChildAndAreSaidOnce() throws Exception {
        launcher.reconcile();
        streams = List.of(stream(1L, "platform", "demo", DEMO), stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP"));

        launcher.reconcile();
        launcher.reconcile();

        assertFalse(child(DEMO).stopped || child(LIVE).stopped, "nothing stopped on a bad file");
        assertEquals(1, log.stream().filter(l -> l.contains("the streams are invalid")).count());
    }

    @Test
    void stopAllStopsEveryChildAndKillsOneThatDoesNotStopInTheGrace() throws Exception {
        launcher.reconcile();
        child(LIVE).obeysStop = false;

        launcher.stopAll(Launcher.GRACE);

        assertTrue(child(DEMO).stopped && !child(DEMO).killed, "asked, and it stopped");
        assertTrue(child(LIVE).stopped && child(LIVE).killed, "asked, then killed past the grace");
        assertEquals(0, launcher.running());
    }

    @Test
    void onceStoppingNothingStartsAgainThoughTheLoopTurnsOn() throws Exception {
        // the shutdown hook stops the children while the loop thread runs on: a crashed child's due restart must not fire
        launcher.reconcile();
        child(DEMO).exitCode = 1;
        launcher.tick();

        launcher.stopAll(Launcher.GRACE);
        advance(Duration.ofMinutes(1));
        launcher.reconcile();

        assertEquals(2, started.size(), "no child started after the stop began");
    }

    @Test
    void theTenMinuteResetIsExactOnBothSides() throws Exception {
        launcher.reconcile();
        child(DEMO).exitCode = 1;
        launcher.tick();
        advance(Duration.ofSeconds(5)); // crash 1 waited 5 s; this child started now
        clock[0] += Launcher.HEALTHY.toNanos() - 1; // one nanosecond short of ten healthy minutes
        child(DEMO).exitCode = 1;
        launcher.tick();
        assertTrue(log.getLast().contains("restarted in PT10S"), "short of ten minutes: the ladder climbs — " + log.getLast());

        advance(Duration.ofSeconds(10));
        clock[0] += Launcher.HEALTHY.toNanos(); // ten minutes exactly
        child(DEMO).exitCode = 1;
        launcher.tick();
        assertTrue(log.getLast().contains("restarted in PT5S"), "ten minutes: afresh — " + log.getLast());
    }

    @Test
    void everyCrashIsItsOwnErrorLine() throws Exception {
        launcher.reconcile();
        for (int crash = 0; crash < 3; crash++) {
            child(DEMO).exitCode = 1;
            launcher.tick();
            advance(Duration.ofMinutes(5));
        }

        List<String> crashes = log.stream().filter(l -> l.contains(DEMO + " exited 1")).toList();
        assertEquals(3, crashes.size());
        assertTrue(crashes.stream().allMatch(l -> LogLine.severityOf(l) == Severity.ERROR));
    }

    @Test
    void stopAllGivesEveryChildOneSharedGraceNeverOneEach() throws Exception {
        launcher.reconcile();
        child(DEMO).obeysStop = false;
        child(LIVE).obeysStop = false;

        launcher.stopAll(Launcher.GRACE);

        assertEquals(Launcher.GRACE.toNanos(), clock[0], "25 s in all — inside compose's 30 s — not 25 s a child");
        assertTrue(child(DEMO).killed && child(LIVE).killed);
    }

    @Test
    void aKeyGoneIsAskedToStopWithoutHoldingTheLoopAndKilledPastTheGrace() throws Exception {
        launcher.reconcile();
        child(LIVE).obeysStop = false;
        streams = List.of(stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP"));

        launcher.reconcile();
        assertEquals(0, clock[0], "the look never waited for it");
        assertTrue(child(LIVE).stopped && !child(LIVE).killed);
        advance(Launcher.GRACE.minusNanos(1));
        assertFalse(child(LIVE).killed, "inside the grace");
        advance(Duration.ofNanos(1));
        assertTrue(child(LIVE).killed, "past it");
    }

    @Test
    void aReplacedChildsSuccessorWaitsForItToLetGoOfTheKeysLock() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false; // still draining
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));

        launcher.reconcile();
        advance(Duration.ofSeconds(1));
        assertEquals(2, started.size(), "not while the old one holds the key's lock");
        old.exitCode = 143;
        advance(Duration.ofSeconds(1));
        assertEquals(3, started.size(), "the moment it let go");
        assertEquals(DEMO, started.get(2).key);
    }

    @Test
    void aKeyFileGoneDuringABackOffIsRefusedOnceAndNotRestartedUntilItIsBack() throws Exception {
        launcher.reconcile();
        child(DEMO).exitCode = 1;
        launcher.tick();
        Files.delete(keysDir.resolve(DEMO + ".env"));

        advance(Duration.ofSeconds(5));
        advance(Duration.ofSeconds(5));

        assertEquals(2, started.size());
        assertEquals(1, log.stream().filter(l -> l.contains(DEMO + " has no env file")).count());
        keyFile(DEMO, "IG_DEMO_API_KEY=synthetic-demo-api\n");
        launcher.reconcile();
        assertEquals(3, started.size(), "its file back: the next look starts it");
    }

    @Test
    void anUnreadableKeyFileIsRefusedByNameAndTheOtherKeysRun() throws Exception {
        java.nio.file.Files.setPosixFilePermissions(keysDir.resolve(DEMO + ".env"),
                java.nio.file.attribute.PosixFilePermissions.fromString("---------"));

        launcher.reconcile();
        launcher.reconcile();

        assertEquals(List.of(LIVE), started.stream().map(c -> c.key).toList(), "the key after it still runs");
        List<String> refusals = log.stream().filter(l -> l.contains("env file cannot be read")).toList();
        assertEquals(1, refusals.size(), "said once, by name — the operator's likely mistake at a deploy");
        assertTrue(refusals.getFirst().contains("uid 10001"), refusals.getFirst());
    }

    @Test
    void aChildThatCannotBeStartedIsACrashOnTheBackOff() throws Exception {
        List<Boolean> fail = new ArrayList<>(List.of(true));
        launcher = new Launcher(() -> streams, new KeyFiles(keysDir), (key, env) -> {
            if (fail.getFirst()) {
                throw new java.io.UncheckedIOException("no such command", new IOException());
            }
            FakeChild child = new FakeChild(key, env);
            started.add(child);
            return child;
        }, () -> clock[0], log::add, Map.of(), "box-01", 4242L, "512m");

        launcher.reconcile();
        fail.set(0, false);
        advance(Duration.ofSeconds(5));

        assertTrue(log.stream().anyMatch(l -> l.contains("could not be started") && l.contains("restarted in PT5S")));
        assertEquals(2, started.size(), "both started on the back-off");
    }

    @Test
    void theDeadManPingIsHealthyOnlyWhileEveryKeyHasItsChildRunning() throws Exception {
        launcher.reconcile();
        assertTrue(launcher.everyKeyRunning());

        child(DEMO).exitCode = 1;
        launcher.tick();
        assertFalse(launcher.everyKeyRunning(), "a key between restarts: no ping (P9)");
        advance(Duration.ofSeconds(5));
        assertTrue(launcher.everyKeyRunning());

        Files.delete(keysDir.resolve(LIVE + ".env"));
        child(LIVE).exitCode = 1;
        launcher.tick();
        advance(Duration.ofSeconds(5));
        assertFalse(launcher.everyKeyRunning(), "a refused key: no ping");
    }
}
