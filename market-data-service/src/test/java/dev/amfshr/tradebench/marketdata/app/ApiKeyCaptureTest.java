package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.ig.stream.FakeStreamTransport;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.capture.Buffers;
import dev.amfshr.tradebench.marketdata.belt.Tuning;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;
import dev.amfshr.tradebench.marketdata.testutil.FakeSessions;
import dev.amfshr.tradebench.marketdata.testutil.FakeSleeper;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;
import dev.amfshr.tradebench.marketdata.testutil.RecordingGapStore;
import dev.amfshr.tradebench.marketdata.testutil.RecordingStatusStore;
import dev.amfshr.tradebench.marketdata.testutil.ScriptedCaptureStore;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;

/** The key's capture: its wiring pins (the reconciler's change reaching the sweep, the tie to the launcher) and what each
 * worker's death means. */
class ApiKeyCaptureTest {

    @Test
    void thePumpAndTheSweepEndTheProcessTheWriterAndTheJobsAreSaidEveryBeat() {
        // D44, R3: capture outranks the day's heal and archive — a restart loses ticks the heal cannot refill.
        // Never started, every worker counts as dead: the essential ones are the fatal line, the others ERROR lines.
        FakeClock clock = new FakeClock();
        CaptureAssembly capture = CaptureAssembly.compose(new CaptureAssembly.Ports("test", List.of("IX.D.DAX.DAILY.IP"),
                clock, new FakeSleeper(clock), () -> 1.0, Tuning.playbook(), new FakeSessions(), new FakeStreamTransport(),
                new ScriptedCaptureStore(), new RecordingEventLog(), new RecordingGapStore(), new RecordingStatusStore(),
                message -> { }, () -> { }, cause -> { }, Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
        Workers workers = new Workers();
        ApiKeyCapture.enlist(workers, capture, () -> true, () -> { });
        List<String> log = new ArrayList<>();

        assertEquals("FATAL: capture pump died — capture is void from here", workers.check(log::add));
        assertEquals(List.of(LogLine.error("event writer died — service events queue and then drop until a restart"),
                LogLine.error("streams watcher died — edits to the streams file are not applied until a restart"),
                LogLine.error("jobs runner died — the daily heal and archive are void until a restart")), log,
                "the sweep is essential too: never an ERROR line");
    }

    @Test
    void livingJobsAreNotSaid() {
        FakeClock clock = new FakeClock();
        CaptureAssembly capture = CaptureAssembly.compose(new CaptureAssembly.Ports("test", List.of("IX.D.DAX.DAILY.IP"),
                clock, new FakeSleeper(clock), () -> 1.0, Tuning.playbook(), new FakeSessions(), new FakeStreamTransport(),
                new ScriptedCaptureStore(), new RecordingEventLog(), new RecordingGapStore(), new RecordingStatusStore(),
                message -> { }, () -> { }, cause -> { }, Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
        Workers workers = new Workers();
        ApiKeyCapture.enlist(workers, capture, () -> false, () -> { });
        List<String> log = new ArrayList<>();

        workers.check(log::add);

        assertTrue(log.stream().noneMatch(line -> line.contains("jobs runner")), log.toString());
    }

    @Test
    void aDeadPumpsFatalLineCarriesItsCause() {
        FakeClock clock = new FakeClock();
        CaptureAssembly capture = CaptureAssembly.compose(new CaptureAssembly.Ports("test", List.of("IX.D.DAX.DAILY.IP"),
                clock, new FakeSleeper(clock), () -> 1.0, Tuning.playbook(), new FakeSessions(), new FakeStreamTransport(),
                new ScriptedCaptureStore(), new RecordingEventLog(), new RecordingGapStore(), new RecordingStatusStore(),
                message -> { }, () -> { }, cause -> { }, Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
        capture.pump.die(new IllegalStateException("the sink refused a bar"));
        Workers workers = new Workers();
        ApiKeyCapture.enlist(workers, capture, () -> false, () -> { });

        assertEquals("FATAL: capture pump died — capture is void from here; cause: java.lang.IllegalStateException:"
                + " the sink refused a bar", workers.check(line -> { }));
    }

    // --- the key's markets wired through (E10-T4: the review's finding 4) -----------------------------

    private static CaptureAssembly composeOver(String... epics) {
        FakeClock clock = new FakeClock();
        return CaptureAssembly.compose(new CaptureAssembly.Ports("test", List.of(epics), clock, new FakeSleeper(clock),
                () -> 1.0, Tuning.playbook(), new FakeSessions(), new FakeStreamTransport(), new ScriptedCaptureStore(),
                new RecordingEventLog(), new RecordingGapStore(), new RecordingStatusStore(), message -> { }, () -> { },
                cause -> { }, Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
    }

    @Test
    void theReconcilersChangeReachesTheSweep() {
        CaptureAssembly capture = composeOver("IX.D.DAX.DAILY.IP");
        List<UncheckedMarketStream> file = List.of(new UncheckedMarketStream(1L, 2L, "platform", "demo", "platform-demo",
                List.of("IX.D.DAX.DAILY.IP", "IX.D.FTSE.DAILY.IP"), null));
        KeyAssignment boot = StreamCatalog.from(List.of(new UncheckedMarketStream(1L, 1L, "platform", "demo",
                "platform-demo", List.of("IX.D.DAX.DAILY.IP"), null))).forKey("platform-demo");

        ApiKeyCapture.reconciler(capture, boot, () -> file, line -> { }, Instant::now).reconcile();
        capture.supervisor.sweep();

        assertEquals(List.of("IX.D.DAX.DAILY.IP", "IX.D.FTSE.DAILY.IP"), capture.markets.now());
    }

    @Test
    void aLaunchedChildHearsItsLaunchersEndAndAnAlreadyGoneOneAtOnce() throws Exception {
        // E10-T5, R3: an orphan would hold the key's IG connection and lock
        java.util.concurrent.CountDownLatch gone = new java.util.concurrent.CountDownLatch(1);
        Process parent = new ProcessBuilder("sleep", "0.2").start();

        ApiKeyCapture.watchParent(java.util.Optional.of(parent.toHandle()), gone::countDown);

        assertTrue(gone.await(5, java.util.concurrent.TimeUnit.SECONDS), "the child is told when its launcher ends");
        java.util.concurrent.atomic.AtomicBoolean already = new java.util.concurrent.atomic.AtomicBoolean();
        ApiKeyCapture.watchParent(java.util.Optional.empty(), () -> already.set(true));
        assertTrue(already.get(), "no parent at all: gone already");
    }

    @Test
    void aChildIsTiedToTheLaunchersPidNotItsParentAndAProcessRunByHandToNothing() throws Exception {
        // the review's finding 2: production watches a process that is not its parent's — the pid it was given
        java.util.concurrent.CountDownLatch gone = new java.util.concurrent.CountDownLatch(1);
        Process launcher = new ProcessBuilder("sleep", "0.3").start();

        ApiKeyCapture.tieToLauncher(launcher.pid(), gone::countDown);

        assertTrue(gone.await(10, java.util.concurrent.TimeUnit.SECONDS), "its launcher gone, it hears it");
        java.util.concurrent.atomic.AtomicBoolean heard = new java.util.concurrent.atomic.AtomicBoolean();
        ApiKeyCapture.tieToLauncher(null, () -> heard.set(true));
        Thread.sleep(500);
        assertTrue(!heard.get(), "run by hand: no launcher to watch");
    }

    @Test
    void aStartThatThrewIsExportedByItsKindNeverItsMessageUnlessItIsOurOwnRefusal() {
        // found by the B48 smoke run: a pool's message named the database's host and port — .env values (G1)
        String line = Main.startFailure(new IllegalStateException("Connection to db.example:5432 refused"));
        assertTrue(!line.contains("db.example"), line);
        assertTrue(line.contains("java.lang.IllegalStateException"), line);
        assertTrue(Main.startFailure(new dev.amfshr.tradebench.ig.error.IgFatalConfigException("Missing required environment"
                + " variable 'IG_LIVE_IDENTIFIER'")).contains("'IG_LIVE_IDENTIFIER'"), "our refusal names the setting");
    }

    @Test
    void anIgCredentialRefusalNeverExportsTheValueItRefused() {
        // the B48 review's finding 1: IgCredentials refused with the value inside its message
        dev.amfshr.tradebench.ig.error.IgFatalConfigException refused = org.junit.jupiter.api.Assertions.assertThrows(
                dev.amfshr.tradebench.ig.error.IgFatalConfigException.class,
                () -> new dev.amfshr.tradebench.ig.IgCredentials("synthetic.user", "x", "y", "SYNTH-1"));
        String line = Main.startFailure(refused);
        assertTrue(!line.contains("synthetic.user"), line);
        assertTrue(line.contains("identifier"), "it still says which: " + line);
        dev.amfshr.tradebench.ig.error.IgFatalConfigException account = org.junit.jupiter.api.Assertions.assertThrows(
                dev.amfshr.tradebench.ig.error.IgFatalConfigException.class,
                () -> new dev.amfshr.tradebench.ig.IgCredentials("synthetic-user", "x", "y", "SYNTH_1"));
        assertTrue(!Main.startFailure(account).contains("SYNTH_1"), Main.startFailure(account));
    }
}
