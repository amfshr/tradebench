package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.ig.IgCredentials;
import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.marketdata.store.Database;
import dev.amfshr.tradebench.marketdata.streams.InMemoryStreamSource;

/** The environment, read and checked once (D44): every refusal names its setting, and no value is ever shown. */
class CollectorConfigTest {

    @Test
    void noArchiveSettingsLeaveTheArchiveOff() {
        assertEquals(null, CollectorConfig.archiveConfig(Map.of("TRADEBENCH_INSTANCE", "capture-demo-01")));
    }
    @Test
    void halfAnArchiveConfigurationRefusesToStartNamingWhatIsMissing() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> CollectorConfig.archiveConfig(Map.of(
                "TRADEBENCH_ARCHIVE_ENDPOINT", "https://bucket.example", "TRADEBENCH_ARCHIVE_BUCKET", "archive")));
        assertTrue(thrown.getMessage().contains("TRADEBENCH_ARCHIVE_ACCESS_KEY_ID"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("TRADEBENCH_ARCHIVE_REGION"));
    }
    @Test
    void theFullArchiveConfigurationIsTheEnvironmentsWord() {
        Map<String, String> env = new HashMap<>();
        for (String key : CollectorConfig.ARCHIVE_KEYS) {
            env.put(key, "a-synthetic-" + key.toLowerCase());
        }
        env.put("TRADEBENCH_ARCHIVE_ENDPOINT", "https://bucket.example");
        CollectorConfig.ArchiveConfig config = CollectorConfig.archiveConfig(env);
        assertEquals("https://bucket.example", config.endpoint().toString());
        assertEquals("a-synthetic-tradebench_archive_bucket", config.bucket());
        assertEquals("a-synthetic-tradebench_archive_secret_access_key", config.secretAccessKey());
    }
    @Test
    void migrationCredentialsGoTogether() {
        assertEquals(null, CollectorConfig.migrator(Map.of()), "neither: the service's own login migrates");
        assertThrows(IgFatalConfigException.class, () -> CollectorConfig.migrator(Map.of("TRADEBENCH_DB_MIGRATE_USER", "owner")));
        assertThrows(IgFatalConfigException.class, () -> CollectorConfig.migrator(Map.of("TRADEBENCH_DB_MIGRATE_PASSWORD", "x")));
        assertEquals("a-synthetic-owner", CollectorConfig.migrator(Map.of("TRADEBENCH_DB_MIGRATE_USER", "a-synthetic-owner",
                "TRADEBENCH_DB_MIGRATE_PASSWORD", "x")).user());
    }
    @Test
    void migrationCredentialsNeverPrintTheirPassword() {
        assertEquals("Credentials[user=owner, password=***]", new Database.Credentials("owner", "a-synthetic-secret").toString());
    }

    // --- the streams file (E10-T3) -------------------------------------------------------------------

    private static final InMemoryStreamSource STREAMS = new InMemoryStreamSource(List.of(new UncheckedMarketStream(1L, 1L, "a-synthetic-owner",
            "demo", "synthetic-key", List.of("IX.D.SYNTHA.CASH.IP", "IX.D.SYNTHB.CASH.IP"), null)));

    @Test
    void theProcessStreamsItsKeysStreams() {
        KeyAssignment keyAssignment = CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS);

        assertEquals("a-synthetic-owner", keyAssignment.user(), "the owner is the stream's word now, not TRADEBENCH_USER");
        assertEquals(List.of("IX.D.SYNTHA.CASH.IP", "IX.D.SYNTHB.CASH.IP"), keyAssignment.markets());
    }
    @Test
    void aRetiredEntryStillSetRefusesToStart() {
        // one source of truth: the streams file (E10-T3, R2) — each entry it replaced is refused on its own
        for (String retired : List.of("TRADEBENCH_EPICS", "TRADEBENCH_USER", "TRADEBENCH_IG_ENV")) {
            IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                    () -> CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key", retired, "x"), STREAMS), retired);
            assertTrue(thrown.getMessage().startsWith(retired + " is set"), thrown.getMessage());
        }
    }
    @Test
    void aProcessWithoutItsKeyRefusesToStart() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> CollectorConfig.keyAssignment(Map.of(), STREAMS));

        assertTrue(thrown.getMessage().contains("'TRADEBENCH_KEY'"), thrown.getMessage());
    }
    @Test
    void refusedStreamsStopTheStartAsACrashNeverAParkedKey() {
        // B48: the launcher checked the file before starting the child, so a refusal raced an edit — read it again
        StreamsRefusedException thrown = assertThrows(StreamsRefusedException.class,
                () -> CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "another-key"), STREAMS));

        assertTrue(thrown.getMessage().contains("no stream names the configured key"), thrown.getMessage());
    }
    @Test
    void theCredentialsAreTheSetTheStreamsEnvironmentNames() {
        Map<String, String> demoOnly = Map.of("IG_DEMO_IDENTIFIER", "synthetic-user", "IG_DEMO_PASSWORD", "synthetic-pass",
                "IG_DEMO_API_KEY", "synthetic-api-key", "IG_DEMO_ACCOUNT_ID", "SYNTH1");
        KeyAssignment live = CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-live"), new InMemoryStreamSource(List.of(new UncheckedMarketStream(
                1L, 1L, "a-synthetic-owner", "live", "synthetic-live", List.of("IX.D.SYNTHA.CASH.IP"), null))));

        assertEquals("SYNTH1", CollectorConfig.credentials(demoOnly, CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS))
                .accountId(), "a demo stream reads the demo set");
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class, () -> CollectorConfig.credentials(demoOnly, live));
        assertTrue(thrown.getMessage().contains("IG_LIVE_"), "a live stream never runs on the demo set: " + thrown.getMessage());
    }
    @Test
    void theStreamsFilesPlaceIsTheEnvironmentsWord() {
        IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                () -> CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key")));

        assertTrue(thrown.getMessage().contains("'TRADEBENCH_STREAMS_FILE'"), thrown.getMessage());
    }

    @Test
    void theRetiredSinkSettingsRefuseToStart() {
        // D44: the collector always writes to the database; a sink setting left in an env file is a second word on it
        for (String retired : List.of("TRADEBENCH_SINK", "TRADEBENCH_CAPTURE_DIR")) {
            IgFatalConfigException thrown = assertThrows(IgFatalConfigException.class,
                    () -> CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key", retired, "db"), STREAMS), retired);
            assertTrue(thrown.getMessage().startsWith(
                    retired + " is set, but the collector always writes to the database now (D44) — remove it"), thrown.getMessage());
        }
    }

    @Test
    void theMetricsCarryTheKeysUserSourceAndName() {
        // E10-T6, R1: the lookup's handle is the key's name — the process's own, from the launcher
        CollectorConfig config = new CollectorConfig("capture-synthetic-01", java.nio.file.Path.of("/synthetic/streams.yaml"),
                CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS),
                new IgCredentials("synthetic-ig-user", "synthetic-ig-secret", "synthetic-api-key", "SYNTH1"),
                new CollectorConfig.DbConfig("jdbc:postgresql://db.example:5432/synthetic", "synthetic-app", "synthetic-db-secret",
                        new Database.Credentials("synthetic-owner", "synthetic-owner-secret")),
                new CollectorConfig.ArchiveConfig(URI.create("https://bucket.example"), "synthetic-region", "synthetic-bucket",
                        "synthetic-access-key", "synthetic-archive-secret"), null, null);

        CaptureAssembly.Telemetry telemetry = config.telemetry(io.opentelemetry.api.OpenTelemetry.noop().getMeter("test"));

        assertEquals(List.of("a-synthetic-owner", "ig-stream-demo", "synthetic-key"),
                List.of(telemetry.user(), telemetry.source(), telemetry.key()));
    }

    @Test
    void theConfigsTextNamesItsSettingsAndNeverShowsAValue() {
        // every value is an .env value (G1): a config that reaches a log line must not carry one with it
        List<String> values = List.of("capture-synthetic-01", "jdbc:postgresql://db.example:5432/synthetic", "synthetic-app",
                "synthetic-db-secret", "synthetic-owner", "synthetic-owner-secret", "https://bucket.example",
                "synthetic-region", "synthetic-bucket", "synthetic-access-key", "synthetic-archive-secret",
                "https://ping.example/synthetic", "synthetic-ig-user", "synthetic-ig-secret", "synthetic-api-key", "SYNTH1");
        CollectorConfig config = new CollectorConfig(values.get(0), java.nio.file.Path.of("/synthetic/streams.yaml"),
                CollectorConfig.keyAssignment(Map.of("TRADEBENCH_KEY", "synthetic-key"), STREAMS),
                new IgCredentials(values.get(12), values.get(13), values.get(14), values.get(15)),
                new CollectorConfig.DbConfig(values.get(1), values.get(2), values.get(3),
                        new Database.Credentials(values.get(4), values.get(5))),
                new CollectorConfig.ArchiveConfig(URI.create(values.get(6)), values.get(7), values.get(8), values.get(9),
                        values.get(10)),
                URI.create(values.get(11)), 4242L);

        String text = config.toString();

        for (String value : values) {
            assertFalse(text.contains(value), "the config's text shows " + value + ": " + text);
        }
        assertFalse(text.contains("synthetic-key") || text.contains("a-synthetic-owner"), "nor the key's streams: " + text);
        assertFalse(text.contains("synthetic/streams.yaml"), "nor the streams file's path: " + text);
        assertEquals("CollectorConfig[instance, streamsFile, keyAssignment, credentials, DbConfig[url, user, password, migrator],"
                + " ArchiveConfig[endpoint, region, bucket, accessKeyId, secretAccessKey], pingUrl, launcherPid]", text);
    }

    @Test
    void aMalformedUrlIsRefusedByItsSettingsNameAndNeverShowsItsValue() {
        // the JDK's URI message quotes the whole value — a ping URL carries its check's token (G1)
        String value = "https://hc-ping.example/a synthetic-check";
        IgFatalConfigException ping = assertThrows(IgFatalConfigException.class,
                () -> CollectorConfig.pingUrl(Map.of("TRADEBENCH_PING_URL", value)));
        Map<String, String> archive = new HashMap<>();
        for (String key : CollectorConfig.ARCHIVE_KEYS) {
            archive.put(key, "a-synthetic-value");
        }
        archive.put("TRADEBENCH_ARCHIVE_ENDPOINT", value);
        IgFatalConfigException endpoint = assertThrows(IgFatalConfigException.class, () -> CollectorConfig.archiveConfig(archive));

        assertTrue(ping.getMessage().startsWith("TRADEBENCH_PING_URL is not a valid URL"), ping.getMessage());
        assertTrue(endpoint.getMessage().startsWith("TRADEBENCH_ARCHIVE_ENDPOINT is not a valid URL"), endpoint.getMessage());
        assertFalse(ping.getMessage().contains("synthetic-check") || endpoint.getMessage().contains("synthetic-check"));
        assertEquals(null, ping.getCause(), "nor in a cause's message");
    }

    @Test
    void theLaunchersPidMakesAProcessALaunchedChildAndAnythingElseIsRefused() {
        assertEquals(4242L, CollectorConfig.launcherPid(Map.of("TRADEBENCH_LAUNCHER_PID", "4242")));
        assertEquals(null, CollectorConfig.launcherPid(Map.of()), "a process run by hand watches no launcher");
        assertThrows(IgFatalConfigException.class, () -> CollectorConfig.launcherPid(Map.of("TRADEBENCH_LAUNCHER_PID", "yes")));
    }
}
