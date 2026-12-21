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
            return exitCode != null;
        }
    }

    @TempDir
    Path keysDir;

    private long now;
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
        keyFile(DEMO, "IG_DEMO_IDENTIFIER='synthetic-demo-user'\nIG_DEMO_API_KEY=synthetic-demo-api\n");
        keyFile(LIVE, "# the live key: a trading credential\nIG_LIVE_IDENTIFIER=\"synthetic-live-user\"\nIG_LIVE_API_KEY='synthetic-live-api'\n");
        streams = List.of(stream(1L, "platform", "demo", DEMO, "IX.D.DAX.DAILY.IP"),
                stream(2L, "platform", "live", LIVE, "IX.D.DAX.DAILY.IP"));
        launcher = new Launcher(() -> streams, new KeyFiles(keysDir), (key, env) -> {
            FakeChild child = new FakeChild(key, env);
            started.add(child);
            return child;
        }, () -> now, log::add, Map.of("TRADEBENCH_STREAMS_FILE", "/synthetic/streams/streams.yaml",
                "TRADEBENCH_DB_URL", "jdbc:postgresql://db.example:5432/synthetic", "TRADEBENCH_KEYS_DIR", "/synthetic/keys",
                "TRADEBENCH_PING_URL", "https://ping.example/synthetic", "TRADEBENCH_CHILD_HEAP", "512m",
                "TRADEBENCH_CHILD_COMMAND", "/synthetic/bin/market-data-service", "IG_DEMO_PASSWORD", "a-stray-credential",
                "OTEL_RESOURCE_ATTRIBUTES", "service.instance.id=box-01"), "box-01", "512m");
    }

    private FakeChild child(String key) {
        return started.stream().filter(c -> c.key.equals(key)).reduce((first, second) -> second).orElseThrow();
    }

    private void advance(Duration by) {
        now += by.toNanos();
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
        assertEquals("service.instance.id=box-01-" + DEMO, demo.get("OTEL_RESOURCE_ATTRIBUTES"));
        assertEquals("true", demo.get("TRADEBENCH_LAUNCHED"), "so it never outlives the launcher (R3)");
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
            long crashedAt = now;
            while (started.size() == before) {
                advance(Duration.ofSeconds(1));
            }
            waits.add(Duration.ofNanos(now - crashedAt));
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
        now += Duration.ofSeconds(5).toNanos() - 1;
        launcher.tick();
        assertEquals(2, started.size(), "a nanosecond early: not yet");
        now += 1;
        launcher.tick();
        assertEquals(3, started.size(), "the five seconds, exactly");

        now += Launcher.HEALTHY.toNanos(); // it runs ten minutes, then crashes
        child(DEMO).exitCode = 1;
        launcher.tick();
        now += Duration.ofSeconds(5).toNanos();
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
}
