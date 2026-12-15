package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;

import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.marketdata.jobs.JobRun;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.marketdata.streams.InMemoryStreamSource;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;

/** The shutdown hook is registered before boot (E1-T10 #24): its joins must survive the window. */
class MainTest {

    @Test
    void joiningAThreadThatWasNeverStartedReturnsAtOnce() {
        // A SIGTERM during the boot budget finds the worker threads created but not started; the
        // JDK's timed join throws on such a thread, which would end the hook before it closed anything.
        Thread neverStarted = new Thread(() -> { }, "capture-pump");

        assertTrue(Main.join(neverStarted));
    }

    @Test
    void joiningAFinishedThreadReportsItStopped() throws InterruptedException {
        Thread finished = new Thread(() -> { }, "capture-pump");
        finished.start();
        finished.join();

        assertTrue(Main.join(finished));
    }

    @Test
    void noArchiveSettingsLeaveTheArchiveOff() {
        assertEquals(null, Main.archiveConfig(Map.of("TRADEBENCH_INSTANCE", "capture-demo-01")));
    }

    @Test
    void halfAnArchiveConfigurationRefusesToStartNamingWhatIsMissing() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> Main.archiveConfig(Map.of(
                "TRADEBENCH_ARCHIVE_ENDPOINT", "https://bucket.example", "TRADEBENCH_ARCHIVE_BUCKET", "archive")));
        assertTrue(thrown.getMessage().contains("TRADEBENCH_ARCHIVE_ACCESS_KEY_ID"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("TRADEBENCH_ARCHIVE_REGION"));
    }

    @Test
    void theFullArchiveConfigurationIsTheEnvironmentsWord() {
        Map<String, String> env = new java.util.HashMap<>();
        for (String key : Main.ARCHIVE_KEYS) {
            env.put(key, "a-synthetic-" + key.toLowerCase());
        }
        env.put("TRADEBENCH_ARCHIVE_ENDPOINT", "https://bucket.example");
        Main.ArchiveConfig config = Main.archiveConfig(env);
        assertEquals("https://bucket.example", config.endpoint().toString());
        assertEquals("a-synthetic-tradebench_archive_bucket", config.bucket());
        assertEquals("a-synthetic-tradebench_archive_secret_access_key", config.secretAccessKey());
    }

    @Test
    void theJobRunRecordIsCountedAndStillWritten() {
        // the review's F3: Main's job-run store goes through the metrics, or the jobs panels stay empty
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

        Main.countedRuns(new CaptureAssembly.Telemetry(provider.get("test"), "platform", "ig-stream-demo"),
                List.of("IX.D.DAX.DAILY.IP"), List.of("archive"), store).record(run);

        assertEquals(List.of(run), written);
        var runs = reader.collectAllMetrics().stream().filter(m -> m.getName().equals("tradebench.jobs.runs")).findFirst()
                .orElseThrow().getLongSumData().getPoints().stream()
                .filter(p -> "succeeded".equals(p.getAttributes().get(AttributeKey.stringKey("outcome")))).findFirst().orElseThrow();
        assertEquals(1, runs.getValue());
        assertEquals("platform", runs.getAttributes().get(AttributeKey.stringKey("user")));
        assertEquals("archive", runs.getAttributes().get(AttributeKey.stringKey("job_name")));
    }

    @Test
    void theHealsRetryTakesTheSessionsFailurePathAndItsFirstAskTheCurrentSession() throws Exception {
        // the re-review's N7: swapping these would reuse a dead token on every retry
        dev.amfshr.tradebench.marketdata.testutil.FakeSessions sessions = new dev.amfshr.tradebench.marketdata.testutil.FakeSessions();
        Main.healSessions(sessions).get(false);
        assertEquals(0, sessions.reLogins, "a first ask takes the current session");
        Main.healSessions(sessions).get(true);
        assertEquals(1, sessions.reLogins, "a retry takes the failure path");
    }

    @Test
    void migrationCredentialsGoTogether() {
        assertEquals(null, Main.migrator(Map.of()), "neither: the service's own login migrates");
        assertThrows(IgFatalConfigException.class, () -> Main.migrator(Map.of("TRADEBENCH_DB_MIGRATE_USER", "owner")));
        assertThrows(IgFatalConfigException.class, () -> Main.migrator(Map.of("TRADEBENCH_DB_MIGRATE_PASSWORD", "x")));
        assertEquals("a-synthetic-owner", Main.migrator(Map.of("TRADEBENCH_DB_MIGRATE_USER", "a-synthetic-owner",
                "TRADEBENCH_DB_MIGRATE_PASSWORD", "x")).user());
    }

    @Test
    void theLibrariesSlf4jLogsReachJavaLoggingNotTheVoid() {
        // E1-T16: HikariCP and the AWS SDK log through SLF4J; with no binding their warnings were dropped
        // ("No SLF4J providers were found"). The JUL binding routes them to the console and the agent.
        assertTrue(org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName().contains("JDK14"),
                "SLF4J is bound to java.util.logging: " + org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName());
    }

    @Test
    void aLineIsExportedAtItsOwnLevelWithoutItsTag() {
        // E1-T16: Grafana filters by level, so a warning or an error must not arrive as INFO
        List<java.util.logging.LogRecord> seen = new ArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                seen.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Main.LOG.addHandler(capture);
        try {
            Main.log("capture-demo-01", "boot");
            Main.log("capture-demo-01", dev.amfshr.tradebench.marketdata.events.LogLine.warn("sink unavailable"));
            Main.log("capture-demo-01", dev.amfshr.tradebench.marketdata.events.LogLine.error("jobs: heal failed"));
            Main.log("capture-demo-01", "FATAL: recovery exhausted");
        } finally {
            Main.LOG.removeHandler(capture);
        }
        assertEquals(List.of(java.util.logging.Level.INFO, java.util.logging.Level.WARNING,
                java.util.logging.Level.SEVERE, java.util.logging.Level.SEVERE), seen.stream().map(java.util.logging.LogRecord::getLevel).toList());
        assertEquals(List.of("[capture-demo-01] boot", "[capture-demo-01] sink unavailable",
                "[capture-demo-01] jobs: heal failed", "[capture-demo-01] FATAL: recovery exhausted"),
                seen.stream().map(java.util.logging.LogRecord::getMessage).toList(), "the level is the record's, not its text's");
    }

    @Test
    void theCollectorsLinesGoThroughJavaLoggingSoTheAgentCanExportThem() {
        // E1-T7, in-ticket ruling 2: the OpenTelemetry agent exports java.util.logging records, not println
        List<java.util.logging.LogRecord> seen = new ArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                seen.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Main.LOG.addHandler(capture);
        try {
            Main.log("capture-demo-01", "boot");
        } finally {
            Main.LOG.removeHandler(capture);
        }
        assertEquals(1, seen.size());
        assertEquals("[capture-demo-01] boot", seen.getFirst().getMessage());
        assertEquals(java.util.logging.Level.INFO, seen.getFirst().getLevel());
    }

    @Test
    void aLineReachesTheConsoleEvenAfterTheLoggingSystemShutsDown() throws Exception {
        // the doctrine review's finding 2: at exit the JDK's logging hook closes every handler — a console
        // handler would close System.out and lose the shutdown hook's own last lines
        java.io.PrintStream real = System.out;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            java.util.logging.LogManager.getLogManager().reset(); // what the JDK's shutdown hook does
            Main.log("capture-demo-01", "shutting down");
        } finally {
            System.setOut(real);
            java.util.logging.LogManager.getLogManager().readConfiguration(); // the rest of the JVM's tests get logging back
        }
        assertTrue(captured.toString(java.nio.charset.StandardCharsets.UTF_8).contains("[capture-demo-01] shutting down"));
    }

    @Test
    void migrationCredentialsNeverPrintTheirPassword() {
        assertEquals("Credentials[user=owner, password=***]", new dev.amfshr.tradebench.marketdata.store.Database
                .Credentials("owner", "a-synthetic-secret").toString());
    }

    // --- the streams file (E10-T3) -------------------------------------------------------------------

    private static final InMemoryStreamSource STREAMS = new InMemoryStreamSource(List.of(new UncheckedMarketStream(1L, 1L, "a-synthetic-owner",
            "demo", "synthetic-key", List.of("IX.D.SYNTHA.CASH.IP", "IX.D.SYNTHB.CASH.IP"), null)));

    @Test
    void theProcessStreamsItsKeysStreams() {
        KeyAssignment keyAssignment = Main.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS);

        assertEquals("a-synthetic-owner", keyAssignment.user(), "the owner is the stream's word now, not TRADEBENCH_USER");
        assertEquals(List.of("IX.D.SYNTHA.CASH.IP", "IX.D.SYNTHB.CASH.IP"), keyAssignment.markets());
    }

    @Test
    void aRetiredEntryStillSetRefusesToStart() {
        // one source of truth: the streams file (E10-T3, R2) — each entry it replaced is refused on its own
        for (String retired : List.of("TRADEBENCH_EPICS", "TRADEBENCH_USER", "TRADEBENCH_IG_ENV")) {
            IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                    () -> Main.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key", retired, "x"), STREAMS), retired);
            assertTrue(thrown.getMessage().startsWith(retired + " is set"), thrown.getMessage());
        }
    }

    @Test
    void aProcessWithoutItsKeyRefusesToStart() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> Main.keyAssignment(Map.of(), STREAMS));

        assertTrue(thrown.getMessage().contains("'TRADEBENCH_KEY'"), thrown.getMessage());
    }

    @Test
    void refusedStreamsStopTheStartAsAConfigRefusal() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                () -> Main.keyAssignment(Map.of("TRADEBENCH_KEY", "another-key"), STREAMS));

        assertTrue(thrown.getMessage().contains("no stream names the configured key"), thrown.getMessage());
    }

    @Test
    void theCredentialsAreTheSetTheStreamsEnvironmentNames() {
        Map<String, String> demoOnly = Map.of("IG_DEMO_IDENTIFIER", "synthetic-user", "IG_DEMO_PASSWORD", "synthetic-pass",
                "IG_DEMO_API_KEY", "synthetic-api-key", "IG_DEMO_ACCOUNT_ID", "SYNTH1");
        KeyAssignment live = Main.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-live"), new InMemoryStreamSource(List.of(new UncheckedMarketStream(
                1L, 1L, "a-synthetic-owner", "live", "synthetic-live", List.of("IX.D.SYNTHA.CASH.IP"), null))));

        assertEquals("SYNTH1", Main.credentials(demoOnly, Main.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS))
                .accountId(), "a demo stream reads the demo set");
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> Main.credentials(demoOnly, live));
        assertTrue(thrown.getMessage().contains("IG_LIVE_"), "a live stream never runs on the demo set: " + thrown.getMessage());
    }

    @Test
    void theStreamsFilesPlaceIsTheEnvironmentsWord() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                () -> Main.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key")));

        assertTrue(thrown.getMessage().contains("'TRADEBENCH_STREAMS_FILE'"), thrown.getMessage());
    }
}
