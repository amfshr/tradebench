package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.ig.stream.FakeStreamTransport;
import dev.amfshr.tradebench.marketdata.capture.Buffers;
import dev.amfshr.tradebench.marketdata.belt.Tuning;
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

import dev.amfshr.tradebench.marketdata.jobs.DailyJobs;
import dev.amfshr.tradebench.marketdata.jobs.DayPhase;
import dev.amfshr.tradebench.marketdata.metrics.CollectorMetrics;
import dev.amfshr.tradebench.marketdata.metrics.JobMetrics;
import dev.amfshr.tradebench.marketdata.jobs.JobRun;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;

/** The key's daily jobs: the job-run record counted, the heal's sessions, the markets owed and the prune after the jobs. */
class JobsAssemblyTest {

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

        JobsAssembly.jobMetrics(new CaptureAssembly.Telemetry(provider.get("test"), "platform", "ig-stream-demo", "platform-demo"),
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
        JobsAssembly.healSessions(sessions).get(false);
        assertEquals(0, sessions.reLogins, "a first ask takes the current session");
        JobsAssembly.healSessions(sessions).get(true);
        assertEquals(1, sessions.reLogins, "a retry takes the failure path");
    }

    private static CaptureAssembly composeOver(String... epics) {
        FakeClock clock = new FakeClock();
        return CaptureAssembly.compose(new CaptureAssembly.Ports("test", List.of(epics), clock, new FakeSleeper(clock),
                () -> 1.0, Tuning.playbook(), new FakeSessions(), new FakeStreamTransport(), new ScriptedCaptureStore(),
                new RecordingEventLog(), new RecordingGapStore(), new RecordingStatusStore(), message -> { }, () -> { },
                cause -> { }, Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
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
        DailyJobs jobs = JobsAssembly.dailyJobs(capture, metrics, clock, List.of(heal), new JobRunStore() {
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
    void prunesAfterTheDailyJobsWithAnArchive() throws Exception {
        List<String> ran = new ArrayList<>();
        JobsAssembly.work(() -> ran.add("daily"), () -> ran.add("prune")).tick();
        JobsAssembly.work(() -> ran.add("daily"), null).tick();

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
        assertEquals(List.of("heal", "prune"), JobsAssembly.jobNames(List.of(heal), true), "its series at 0 from the start");
        assertEquals(List.of("heal"), JobsAssembly.jobNames(List.of(heal), false));
    }
}
