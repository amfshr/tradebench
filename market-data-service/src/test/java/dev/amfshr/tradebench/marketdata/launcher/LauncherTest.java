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
    private static class FakeChild implements ChildProcess {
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
                "OTEL_RESOURCE_ATTRIBUTES", "service.instance.id=box-01,tradebench.key=a-stale-key,deployment.environment=production"),
                "box-01", 4242L,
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
        assertEquals("service.instance.id=box-01-" + DEMO + ",tradebench.key=" + DEMO + ",deployment.environment=production",
                demo.get("OTEL_RESOURCE_ATTRIBUTES"), "its own instance and key (E10-T6), the box's other attributes kept");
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

        clock[0] += KeyChild.HEALTHY.toNanos(); // it runs ten minutes, then crashes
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
        clock[0] += KeyChild.HEALTHY.toNanos() - 1; // one nanosecond short of ten healthy minutes
        child(DEMO).exitCode = 1;
        launcher.tick();
        assertTrue(log.getLast().contains("restarted in PT10S"), "short of ten minutes: the ladder climbs — " + log.getLast());

        advance(Duration.ofSeconds(10));
        clock[0] += KeyChild.HEALTHY.toNanos(); // ten minutes exactly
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
        assertFalse(launcher.everyKeyRunning(), "running again, but crashed within the quiet: a crash loop must be heard");
        clock[0] += Launcher.PING_QUIET.toNanos() - Duration.ofSeconds(5).toNanos() - 1;
        assertFalse(launcher.everyKeyRunning(), "a nanosecond short of five quiet minutes");
        clock[0] += 1;
        assertTrue(launcher.everyKeyRunning(), "five minutes since the crash, exactly");

        Files.delete(keysDir.resolve(LIVE + ".env"));
        child(LIVE).exitCode = 1;
        launcher.tick();
        advance(Duration.ofSeconds(5));
        assertFalse(launcher.everyKeyRunning(), "a refused key: no ping");
    }

    /** A child whose stop is seen only after a real wait — the window in which the loop thread turns beside the hook. */
    private static class SlowChild extends FakeChild {
        SlowChild(String key, Map<String, String> env) {
            super(key, env);
        }

        @Override
        public boolean awaitExit(Duration wait) {
            try {
                Thread.sleep(300);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return true;
        }
    }

    @Test
    void theLoopTurningBesideTheShutdownNeverStartsAChild() throws Exception {
        // the first review's defect 1, observed concurrently: a SIGTERM'd child exits 143 — never a crash to restart
        java.util.concurrent.CountDownLatch asked = new java.util.concurrent.CountDownLatch(1);
        launcher = new Launcher(() -> streams, new KeyFiles(keysDir), (key, env) -> {
            FakeChild child = new SlowChild(key, env) {
                @Override
                public void stop() {
                    super.stop();
                    asked.countDown();
                }
            };
            started.add(child);
            return child;
        }, () -> clock[0], log::add, Map.of(), "box-01", 4242L, "512m");
        launcher.reconcile();
        Thread hook = new Thread(() -> {
            try {
                launcher.stopAll(Launcher.GRACE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        hook.start();
        asked.await();
        launcher.tick(); // the children have exited 143, the hook still waiting on them
        clock[0] += Duration.ofMinutes(1).toNanos();
        launcher.tick();
        hook.join();

        assertEquals(2, started.size(), "no child started during the shutdown");
        assertTrue(log.stream().noneMatch(l -> l.contains("exited 143")), "and no stop mistaken for a crash: " + log);
    }

    @Test
    void aReplacedChildIsKilledExactlyAtItsGraceAndItsSuccessorStartedThen() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false;
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile();

        advance(Launcher.GRACE.minusNanos(1));
        assertFalse(old.killed, "inside its grace");
        assertEquals(2, started.size());
        advance(Duration.ofNanos(1));
        assertTrue(old.killed, "its grace, exactly");
        assertEquals(3, started.size(), "and its successor started then");
    }

    @Test
    void aSecondChangeWhileTheOldChildStillLetsGoWaitsOnIt() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false;
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile();
        streams = List.of(stream(1L, "a-third-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));

        launcher.reconcile(); // inside the old child's grace

        assertEquals(2, started.size(), "never a second child on the key while the old one holds its lock");
        old.exitCode = 143;
        advance(Duration.ofSeconds(1));
        assertEquals(3, started.size());
        assertEquals(DEMO, started.get(2).key, "the key's one new child, once the old one let go");
    }

    @Test
    void aKeyRemovedWhileItsOldChildLetsGoKeepsThatChildsOwnGrace() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false;
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile(); // asked to stop at t = 0
        clock[0] += Duration.ofSeconds(10).toNanos();
        streams = List.of(stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile(); // the key gone at t = 10

        advance(Duration.ofSeconds(15).minusNanos(1));
        assertFalse(old.killed);
        advance(Duration.ofNanos(1));
        assertTrue(old.killed, "at 25 s from its own ask — never a fresh grace from the removal");
        assertEquals(2, started.size(), "and the key gone: no successor");
    }

    @Test
    void stopAllStopsAndKillsTheLeavingAndTheBeingReplacedToo() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false;
        FakeChild live = child(LIVE);
        live.obeysStop = false;
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP")); // DEMO replaced, LIVE gone
        launcher.reconcile();

        launcher.stopAll(Launcher.GRACE);

        assertTrue(old.killed, "the child being replaced");
        assertTrue(live.killed, "the child leaving");
    }

    @Test
    void theGraceIsShorterThanTheLookSoAStoppingChildIsSettledBeforeTheNextLook() {
        // the invariant the stop paths lean on: a look never meets a child still inside its grace from the look before
        assertTrue(Launcher.GRACE.compareTo(dev.amfshr.tradebench.marketdata.streams.StreamPoller.INTERVAL) < 0);
    }

    @Test
    void aKeysFolderItCannotEnterIsUnreadableNeverNoFile() throws Exception {
        java.nio.file.Files.setPosixFilePermissions(keysDir, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        try {
            launcher.reconcile();
        } finally {
            java.nio.file.Files.setPosixFilePermissions(keysDir, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }

        assertEquals(List.of(), started);
        assertTrue(log.stream().anyMatch(l -> l.contains("cannot be read") && l.contains("uid 10001")), log.toString());
        assertTrue(log.stream().noneMatch(l -> l.contains("has no env file")), "the likely deploy mistake, named as such");
    }

    // --- B48: a key IG refused is parked, never restarted until its key file or its streams change -------------

    @Test
    void aRefusedKeyIsParkedNeverRestartedAndSaidOnce() throws Exception {
        launcher.reconcile();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();

        advance(Duration.ofHours(1));
        launcher.reconcile();
        advance(Duration.ofHours(1));
        launcher.reconcile();

        assertEquals(2, started.size(), "never restarted — a rejected login retried risks the key (playbook §1.6)");
        List<String> refusals = log.stream().filter(l -> l.contains(LIVE + " was refused")).toList();
        assertEquals(1, refusals.size());
        assertEquals(Severity.ERROR, LogLine.severityOf(refusals.getFirst()));
        assertFalse(launcher.everyKeyRunning(), "the ping goes quiet: the check alerts");
        assertFalse(child(DEMO).stopped, "the other key runs on");
    }

    @Test
    void aParkedKeyStartsAgainOnceItsKeyFileChanges() throws Exception {
        launcher.reconcile();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();

        keyFile(LIVE, "IG_LIVE_IDENTIFIER=synthetic-live-user\nIG_LIVE_API_KEY=a-corrected-synthetic-api\n");
        launcher.reconcile();

        assertEquals(3, started.size(), "its credentials corrected: started at the next look");
        assertEquals("a-corrected-synthetic-api", child(LIVE).env.get("IG_LIVE_API_KEY"));
    }

    @Test
    void aParkedKeyStartsAgainOnceItsStreamsChange() throws Exception {
        launcher.reconcile();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();

        streams = List.of(stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                new UncheckedMarketStream(2L, 2L, "platform", "live", LIVE, List.of("IX.D.FTSE.DAILY.IP"), null));
        launcher.reconcile();

        assertEquals(3, started.size(), "its stream edited: started at the next look");
    }

    @Test
    void aParkedKeyIsTriedAgainADayFromItsRefusalAndADayFromTheNext() throws Exception {
        // the B48 review's finding 2: an account re-enabled at IG changes nothing here; the clock far from zero, so the
        // park's own time is what is measured
        clock[0] = Duration.ofDays(3).toNanos();
        launcher.reconcile();
        clock[0] += Duration.ofHours(5).toNanos();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();

        advance(KeyChild.PARKED_RETRY.minusNanos(1));
        assertEquals(2, started.size(), "a nanosecond short of a day");
        advance(Duration.ofNanos(1));
        assertEquals(3, started.size(), "a day, exactly — one rejected login a day at most");

        clock[0] += Duration.ofMinutes(3).toNanos();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED; // refused again
        launcher.tick();
        advance(KeyChild.PARKED_RETRY.minusNanos(1));
        assertEquals(3, started.size(), "re-parked: a day from the second refusal, not the first");
        advance(Duration.ofNanos(1));
        assertEquals(4, started.size());
    }

    @Test
    void aKeyFileFixedWhileTheChildStillRanIsSeenOnceTheChildIsRefused() throws Exception {
        // the B48 re-review's finding 1: what was refused is what the child was started with, not the file at its exit
        launcher.reconcile();
        keyFile(LIVE, "IG_LIVE_IDENTIFIER=synthetic-live-user\nIG_LIVE_API_KEY=a-rotated-synthetic-api\n");
        clock[0] += Duration.ofHours(3).toNanos();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED; // the old password, rejected mid-run

        launcher.tick();
        launcher.reconcile();

        assertEquals(3, started.size(), "the rotated credentials started at the next look");
        assertEquals("a-rotated-synthetic-api", child(LIVE).env.get("IG_LIVE_API_KEY"));
    }

    @Test
    void aKeyFileMissingAsTheChildIsRefusedAndRestoredUnchangedLeavesItParked() throws Exception {
        // the mirror order: the same rejected credentials are never tried again
        launcher.reconcile();
        String body = Files.readString(keysDir.resolve(LIVE + ".env"));
        Files.delete(keysDir.resolve(LIVE + ".env"));
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();

        Files.writeString(keysDir.resolve(LIVE + ".env"), body);
        launcher.reconcile();

        assertEquals(2, started.size());
    }

    @Test
    void aParkedKeysFileGoneAndBackUnchangedLeavesItParked() throws Exception {
        // the B48 review's finding 5: a missing file is no fix
        launcher.reconcile();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();
        String body = Files.readString(keysDir.resolve(LIVE + ".env"));

        Files.delete(keysDir.resolve(LIVE + ".env"));
        launcher.reconcile();
        Files.writeString(keysDir.resolve(LIVE + ".env"), body);
        launcher.reconcile();

        assertEquals(2, started.size(), "the same rejected credentials never tried again");
        assertTrue(log.stream().noneMatch(l -> l.contains("started again")), log.toString());
    }

    // --- E10-T6: each key's health, as the launcher's metrics read it -----------------------------------------

    private static Launcher.KeyHealth at(Launcher.KeyState state, long restarts) {
        return new Launcher.KeyHealth(state, restarts);
    }

    @Test
    void eachKeyIsWhereItStandsAndItsRestartsAreItsOwn() throws Exception {
        launcher.reconcile();
        assertEquals(Map.of(DEMO, at(Launcher.KeyState.RUNNING, 0), LIVE, at(Launcher.KeyState.RUNNING, 0)), launcher.health());

        child(DEMO).exitCode = 1;
        launcher.tick();
        assertEquals(at(Launcher.KeyState.BACKING_OFF, 0), launcher.health().get(DEMO), "crashed, its back-off not yet due");
        advance(KeyChild.BACKOFF_BASE);
        child(DEMO).exitCode = 1;
        launcher.tick();
        advance(KeyChild.BACKOFF_BASE.multipliedBy(2));
        assertEquals(Map.of(DEMO, at(Launcher.KeyState.RUNNING, 2), LIVE, at(Launcher.KeyState.RUNNING, 0)), launcher.health(),
                "two restarts, both the demo key's");

        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        child(DEMO).exitCode = 0;
        launcher.tick();
        assertEquals(Map.of(DEMO, at(Launcher.KeyState.STOPPED, 2), LIVE, at(Launcher.KeyState.PARKED, 0)), launcher.health(),
                "a clean exit stopped, a refusal parked — and a count never reset");
    }

    @Test
    void aKeysRestartsOutliveItsParkingAndItsRemovalSoTheCounterNeverFalls() throws Exception {
        // a counter that fell would read to Prometheus as a reset — its increase() wrong for that window
        launcher.reconcile();
        child(LIVE).exitCode = 1;
        launcher.tick();
        advance(KeyChild.BACKOFF_BASE);
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();
        keyFile(LIVE, "IG_LIVE_API_KEY=synthetic-live-api-rotated\n");

        launcher.reconcile();

        assertEquals(at(Launcher.KeyState.RUNNING, 1), launcher.health().get(LIVE), "started again, its one restart kept");

        List<UncheckedMarketStream> both = streams;
        streams = List.of(both.getFirst());
        launcher.reconcile();
        launcher.tick();
        assertFalse(launcher.health().containsKey(LIVE), "gone from the streams and stopped: its series end");
        streams = both;
        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.RUNNING, 1), launcher.health().get(LIVE), "back in the streams, its count where it was");
    }

    @Test
    void aRefusedKeyIsKnownAndAKeyGoneIsStoppingUntilItsChildHasStopped() throws Exception {
        Files.delete(keysDir.resolve(LIVE + ".env"));
        launcher.reconcile();
        assertEquals(Map.of(DEMO, at(Launcher.KeyState.RUNNING, 0), LIVE, at(Launcher.KeyState.REFUSED, 0)), launcher.health(),
                "a key the streams name with no file is refused, not absent: the overview shows it");

        child(DEMO).obeysStop = false;
        streams = List.of(stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.STOPPING, 0), launcher.health().get(DEMO), "gone from the streams, still draining");
        advance(Launcher.GRACE);
        assertFalse(launcher.health().containsKey(DEMO), "killed past the grace: no longer known, its series end");
    }

    @Test
    void aParkedKeyWhoseFileHasGoneReadsRefusedAndParkedOnceItIsBack() throws Exception {
        // the T6 review's finding 2: the launcher's ERROR names the missing file — the overview must not send the operator to IG
        launcher.reconcile();
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();
        String body = Files.readString(keysDir.resolve(LIVE + ".env"));

        Files.delete(keysDir.resolve(LIVE + ".env"));
        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.REFUSED, 0), launcher.health().get(LIVE));
        Files.writeString(keysDir.resolve(LIVE + ".env"), body);
        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.PARKED, 0), launcher.health().get(LIVE), "the same credentials: still parked");
    }

    @Test
    void aKeyReAddedWhileItsOldChildStillLetsGoWaitsForItNeverCountingACrash() throws Exception {
        // the T6 review's pointer: started at once, the new child met the key's lock still held, exited 1 — a false crash
        launcher.reconcile();
        FakeChild old = child(LIVE);
        old.obeysStop = false; // still draining
        List<UncheckedMarketStream> both = streams;
        streams = List.of(both.getFirst());
        launcher.reconcile();
        streams = both;

        launcher.reconcile();
        advance(Duration.ofSeconds(1));
        assertEquals(2, started.size(), "not while the old one holds the key's lock");
        assertEquals(at(Launcher.KeyState.STOPPING, 0), launcher.health().get(LIVE));
        old.exitCode = 143;
        advance(Duration.ofSeconds(1));
        assertEquals(3, started.size(), "the moment it let go");
        assertEquals(at(Launcher.KeyState.RUNNING, 0), launcher.health().get(LIVE), "no crash, no restart");
    }

    @Test
    void aKeyReAddedWhileItsOldChildStillLetsGoKeepsThatChildsOwnGrace() throws Exception {
        launcher.reconcile();
        FakeChild old = child(LIVE);
        old.obeysStop = false; // never stops
        List<UncheckedMarketStream> both = streams;
        streams = List.of(both.getFirst());
        launcher.reconcile();
        advance(Launcher.GRACE.minusSeconds(10));
        streams = both;
        launcher.reconcile();

        advance(Duration.ofSeconds(10).minusNanos(1));
        assertFalse(old.killed, "its grace runs from when it was asked to stop, never afresh");
        advance(Duration.ofNanos(1));
        assertTrue(old.killed, "killed at its own deadline");
        assertEquals(3, started.size(), "its successor started then");
    }

    @Test
    void aChildBeingReplacedIsStoppingUntilItsSuccessorRuns() throws Exception {
        launcher.reconcile();
        FakeChild old = child(DEMO);
        old.obeysStop = false;
        streams = List.of(stream(1L, "another-user", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));

        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.STOPPING, 0), launcher.health().get(DEMO));
        old.exitCode = 143;
        launcher.tick();
        assertEquals(at(Launcher.KeyState.RUNNING, 0), launcher.health().get(DEMO), "a replacement is not a restart");
    }

    @Test
    void aParkKeepsThePingQuietFiveMinutes() throws Exception {
        clock[0] = Duration.ofHours(1).toNanos();
        launcher.reconcile();
        assertTrue(launcher.everyKeyRunning());
        child(LIVE).exitCode = Launcher.EXIT_REFUSED;
        launcher.tick();
        keyFile(LIVE, "IG_LIVE_IDENTIFIER=synthetic-live-user\nIG_LIVE_API_KEY=a-corrected-synthetic-api\n");

        launcher.reconcile();

        assertEquals(3, started.size(), "fixed and started again at once");
        assertFalse(launcher.everyKeyRunning(), "every key runs, but a refusal is a crash to the ping: it stays quiet");
        clock[0] += Launcher.PING_QUIET.toNanos() - 1;
        assertFalse(launcher.everyKeyRunning(), "a nanosecond short of five minutes since the refusal");
        clock[0] += 1;
        assertTrue(launcher.everyKeyRunning(), "five minutes since the refusal, exactly");
    }

    @Test
    void aRefusalIsSaidAgainWhenItsReasonChanges() throws Exception {
        Path file = keysDir.resolve(LIVE + ".env");
        Files.delete(file);
        launcher.reconcile();
        launcher.reconcile();
        keyFile(LIVE, "IG_LIVE_API_KEY=synthetic-live-api\n");
        Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));

        launcher.reconcile();
        launcher.reconcile();

        List<String> refusals = log.stream().filter(l -> l.contains(LIVE) && l.contains("refused")).toList();
        assertEquals(List.of(LogLine.error("launcher: " + LIVE + " has no env file in the keys folder — refused; the other keys run"),
                LogLine.error("launcher: " + LIVE + "'s env file cannot be read — the keys folder and its files are the image"
                        + " user's (uid 10001), 0700 and 0600 — refused; the other keys run")), refusals,
                "each reason said once, the new one as soon as it differs");
    }

    @Test
    void aRefusedKeyLeavingTheStreamsIsForgotten() throws Exception {
        Files.delete(keysDir.resolve(LIVE + ".env"));
        launcher.reconcile();
        assertEquals(at(Launcher.KeyState.REFUSED, 0), launcher.health().get(LIVE));

        streams = List.of(streams.getFirst());
        launcher.reconcile();

        assertFalse(launcher.health().containsKey(LIVE), "a key the streams no longer name is not known: its series end");
    }
}
