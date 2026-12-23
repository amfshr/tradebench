package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.ig.stream.FakeStreamTransport;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.ingest.Buffers;
import dev.amfshr.tradebench.marketdata.supervise.Tuning;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;
import dev.amfshr.tradebench.marketdata.testutil.FakeSessions;
import dev.amfshr.tradebench.marketdata.testutil.FakeSleeper;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;
import dev.amfshr.tradebench.marketdata.testutil.RecordingGapStore;
import dev.amfshr.tradebench.marketdata.testutil.RecordingStatusStore;
import dev.amfshr.tradebench.marketdata.testutil.ScriptedCaptureStore;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.jobs.DailyJobs;
import dev.amfshr.tradebench.marketdata.jobs.DayPhase;
import dev.amfshr.tradebench.marketdata.metrics.CollectorMetrics;
import dev.amfshr.tradebench.marketdata.metrics.JobMetrics;
import dev.amfshr.tradebench.marketdata.jobs.JobRun;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;

/** The key's capture: its wiring pins (the job-run record counted, the heal's sessions) and what each worker's death means. */
class ApiKeyCaptureTest {

    @Test
    void theJobRunRecordIsCountedAndStillWritten() {
        // the review's F3: the capture's job-run store goes through the metrics, or the jobs panels stay empty
        var reader = InMemoryMetricReader.create();
        var provider = SdkMeterProvider.builder().registerMetricReader(reader).build();
        List<JobRun> written = new ArrayList<>();
        JobRunStore store = new JobRunStore() {
            @Override
            public List<JobRun> runs(String job,
                    MarketDay day) {
                return List.of();
            }

            @Override
            public void record(JobRun run) {
                written.add(run);
            }
        };
        var run = new JobRun("archive",
                new MarketDay("IX.D.DAX.DAILY.IP", LocalDate.of(2026, 10, 29)),
                Instant.EPOCH, Instant.EPOCH.plusSeconds(3), true, "{}");

        ApiKeyCapture.jobMetrics(new CaptureAssembly.Telemetry(provider.get("test"), "platform", "ig-stream-demo", "platform-demo"),
                List.of("IX.D.DAX.DAILY.IP"), List.of("archive")).counting(store).record(run);

        assertEquals(List.of(run), written);
        var runs = reader.collectAllMetrics().stream().filter(m -> m.getName().equals("tradebench.jobs.runs")).findFirst()
                .orElseThrow().getLongSumData().getPoints().stream()
                .filter(p -> "succeeded".equals(p.getAttributes().get(AttributeKey.stringKey("outcome")))).findFirst().orElseThrow();
        assertEquals(1, runs.getValue());
        assertEquals("platform", runs.getAttributes().get(AttributeKey.stringKey("user")));
        assertEquals("platform-demo", runs.getAttributes().get(AttributeKey.stringKey("key")), "the key's own series (E10-T6)");
        assertEquals("archive", runs.getAttributes().get(AttributeKey.stringKey("job_name")));
    }
    @Test
    void theHealsRetryTakesTheSessionsFailurePathAndItsFirstAskTheCurrentSession() throws Exception {
        // the re-review's N7: swapping these would reuse a dead token on every retry
        dev.amfshr.tradebench.marketdata.testutil.FakeSessions sessions = new dev.amfshr.tradebench.marketdata.testutil.FakeSessions();
        ApiKeyCapture.healSessions(sessions).get(false);
        assertEquals(0, sessions.reLogins, "a first ask takes the current session");
        ApiKeyCapture.healSessions(sessions).get(true);
        assertEquals(1, sessions.reLogins, "a retry takes the failure path");
    }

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
    void theDailyJobsWorkARemovedMarketsLastDayAndAnAddedMarketsJobSeriesStartAtZero() throws Exception {
        CaptureAssembly capture = composeOver("IX.D.DAX.DAILY.IP", "IX.D.NASDAQ.CASH.IP");
        var reader = InMemoryMetricReader.create();
        JobMetrics metrics = new JobMetrics(SdkMeterProvider.builder().registerMetricReader(reader).build().get("test"),
                "platform", "ig-stream-demo", "platform-demo", List.of("IX.D.DAX.DAILY.IP"), List.of("heal"));
        List<MarketDay> worked = new ArrayList<>();
        DayPhase heal = new DayPhase() {
            @Override
            public String name() {
                return "heal";
            }

            @Override
            public com.fasterxml.jackson.databind.node.ObjectNode run(MarketDay day) {
                worked.add(day);
                return new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
            }
        };
        LocalDate removedOn = LocalDate.of(2026, 12, 21);
        FakeClock clock = new FakeClock(Instant.parse("2026-12-22T01:00:00Z"));
        DailyJobs jobs = ApiKeyCapture.dailyJobs(capture, metrics, clock, List.of(heal), new JobRunStore() {
            @Override
            public List<JobRun> runs(String job, MarketDay day) {
                return List.of();
            }

            @Override
            public void record(JobRun run) {
            }
        }, (day, capturedNow) -> day.equals(removedOn) && capturedNow.contains("IX.D.FTSE.DAILY.IP")
                ? List.of("IX.D.DAX.DAILY.IP", "IX.D.NASDAQ.CASH.IP") : List.of("IX.D.DAX.DAILY.IP"), line -> { });

        capture.markets.add("IX.D.FTSE.DAILY.IP");
        jobs.tick();

        assertTrue(worked.contains(new MarketDay("IX.D.NASDAQ.CASH.IP", removedOn)), "the markets owed, day by day, asked with those captured now: " + worked);
        assertTrue(reader.collectAllMetrics().stream().filter(m -> m.getName().equals(CollectorMetrics.JOB_RUNS))
                .flatMap(m -> m.getLongSumData().getPoints().stream())
                .anyMatch(p -> p.getValue() == 0 && "IX.D.FTSE.DAILY.IP".equals(p.getAttributes().get(AttributeKey.stringKey("market")))),
                "the added market's job series at 0");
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
    void aConfigurationIgRejectedOrASettingRefusedExitsRefusedAndAnythingElseACrash() {
        // B48: the launcher parks a key that exits 78, and restarts one that exits 1
        assertEquals(78, ApiKeyCapture.exitCodeFor("fatal_config"));
        assertEquals(1, ApiKeyCapture.exitCodeFor("budget"));
        assertEquals(1, ApiKeyCapture.exitCodeFor((String) null));
        assertEquals(78, ApiKeyCapture.exitCodeFor(new dev.amfshr.tradebench.ig.error.IgFatalConfigException("a refused setting")));
        assertEquals(78, ApiKeyCapture.exitCodeFor(new IllegalStateException("boot failed",
                new dev.amfshr.tradebench.ig.error.IgFatalConfigException("IG rejected the key"))), "anywhere in its causes");
        assertEquals(1, ApiKeyCapture.exitCodeFor(new IllegalStateException("boot budget exhausted")));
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

    @Test
    void aStreamsRefusalAtTheStartIsACrashAndSaysWhy() {
        StreamsRefusedException refused = new StreamsRefusedException("the streams file is refused: stream 3 is defined twice");
        assertEquals(1, ApiKeyCapture.exitCodeFor(refused), "a restart reads the file again — never parked");
        assertTrue(Main.startFailure(refused).contains("stream 3 is defined twice"));
    }

    @Test
    void recoveryEndingForARejectedConfigurationExitsRefusedAndAnyOtherEndACrash() {
        // the B48 review's finding 4: the mid-run path — a key whose password was rotated under it
        List<Integer> exits = new ArrayList<>();
        ApiKeyCapture.onRecoveryEnded(() -> "fatal_config", (message, code) -> exits.add(code)).run();
        ApiKeyCapture.onRecoveryEnded(() -> "budget", (message, code) -> exits.add(code)).run();

        assertEquals(List.of(78, 1), exits);
    }

    @Test
    void theJobsPruneOnlyWithAnArchiveAndAlwaysAfterTheDailyJobs() throws Exception {
        List<String> ran = new ArrayList<>();
        ApiKeyCapture.work(() -> ran.add("daily"), () -> ran.add("prune")).tick();
        ApiKeyCapture.work(() -> ran.add("daily"), null).tick();

        assertEquals(List.of("daily", "prune", "daily"), ran);
        DayPhase heal = new DayPhase() {
            @Override
            public String name() {
                return "heal";
            }

            @Override
            public com.fasterxml.jackson.databind.node.ObjectNode run(MarketDay day) {
                throw new AssertionError();
            }
        };
        assertEquals(List.of("heal", "prune"), ApiKeyCapture.jobNames(List.of(heal), true), "its series at 0 from the start");
        assertEquals(List.of("heal"), ApiKeyCapture.jobNames(List.of(heal), false));
    }
}
