package dev.amfshr.tradebench.marketdata.app;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.streams.BrokerEnvironment;
import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.ig.IgCredentials;
import dev.amfshr.tradebench.ig.IgEnvironment;
import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.marketdata.store.Database;
import dev.amfshr.tradebench.marketdata.streams.StreamSource;
import dev.amfshr.tradebench.marketdata.streams.YamlStreamSource;

/**
 * What one collector process runs, read from its environment once and checked before anything opens (D44, P9): its
 * instance, its key's streams and credentials, the database, and the archive and the dead-man ping when configured. A
 * refusal is an {@link IgFatalConfigException} naming the setting. Every value here is an {@code .env} value, so
 * {@link #toString()} names the settings and never shows one (G1).
 */
record CollectorConfig(String instance, Path streamsFile, KeyAssignment keyAssignment, IgCredentials credentials,
        DbConfig db, @Nullable ArchiveConfig archive, @Nullable URI pingUrl, @Nullable Long launcherPid) {

    static CollectorConfig fromEnv(Map<String, String> env) {
        String instance = required(env, "TRADEBENCH_INSTANCE");
        Path streamsFile = Path.of(required(env, "TRADEBENCH_STREAMS_FILE"));
        KeyAssignment keyAssignment = keyAssignment(env, new YamlStreamSource(streamsFile));
        return new CollectorConfig(instance, streamsFile, keyAssignment, credentials(env, keyAssignment),
                DbConfig.fromEnv(env), archiveConfig(env), pingUrl(env), launcherPid(env));
    }

    /** The stream's capture, as every row it writes names it (P8): {@code ig-stream-demo} or {@code ig-stream-live}. */
    String source() {
        return "ig-stream-" + environmentName();
    }

    /** What every series this key's process exports carries: its user, its source and its key (E1-T16; E10-T6, R1). */
    CaptureAssembly.Telemetry telemetry(io.opentelemetry.api.metrics.Meter meter) {
        return new CaptureAssembly.Telemetry(meter, keyAssignment.user(), source(), keyAssignment.key());
    }

    /** The heal's bars, fetched over REST (P8). */
    String restSource() {
        return "ig-rest-" + environmentName();
    }

    IgEnvironment igEnvironment() {
        return igEnvironment(keyAssignment.environment());
    }

    private String environmentName() {
        return igEnvironment().name().toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return "CollectorConfig[instance, streamsFile, keyAssignment, credentials, " + db + (archive == null ? "" : ", " + archive)
                + (pingUrl == null ? "" : ", pingUrl") + (launcherPid == null ? "" : ", launcherPid") + "]";
    }

    /** The database the collector writes to, and the owner's login for migrations when the service itself runs as the
     * DML-only app role (E1-T7). */
    record DbConfig(String url, String user, String password, Database.@Nullable Credentials migrator) {

        static DbConfig fromEnv(Map<String, String> env) {
            return new DbConfig(required(env, "TRADEBENCH_DB_URL"), required(env, "TRADEBENCH_DB_USER"),
                    required(env, "TRADEBENCH_DB_PASSWORD"), CollectorConfig.migrator(env));
        }

        @Override
        public String toString() {
            return "DbConfig[url, user, password" + (migrator == null ? "" : ", migrator") + "]";
        }
    }

    /** Where the daily archive goes: a bucket over the S3 protocol (E1-T6). */
    record ArchiveConfig(URI endpoint, String region, String bucket, String accessKeyId, String secretAccessKey) {

        @Override
        public String toString() {
            return "ArchiveConfig[endpoint, region, bucket, accessKeyId, secretAccessKey]";
        }
    }

    /** The owner's login for migrations: both or neither — one without the other is a mistake, refused before anything
     * runs. */
    static Database.@Nullable Credentials migrator(Map<String, String> env) {
        String user = env.get("TRADEBENCH_DB_MIGRATE_USER");
        String password = env.get("TRADEBENCH_DB_MIGRATE_PASSWORD");
        boolean hasUser = user != null && !user.isBlank();
        boolean hasPassword = password != null && !password.isBlank();
        if (hasUser != hasPassword) {
            throw new IgFatalConfigException("TRADEBENCH_DB_MIGRATE_USER and TRADEBENCH_DB_MIGRATE_PASSWORD go together"
                    + " — set both, or neither to migrate with the service's own login");
        }
        return hasUser ? new Database.Credentials(user, password) : null;
    }

    /** Set by the launcher on each child it starts (E10-T5): the launcher's pid, so the child never outlives it (R3) —
     * whoever its parent turns out to be. */
    static final String LAUNCHER_PID = "TRADEBENCH_LAUNCHER_PID";

    static @Nullable Long launcherPid(Map<String, String> env) {
        String pid = env.get(LAUNCHER_PID);
        if (pid == null || pid.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(pid.strip());
        } catch (NumberFormatException e) {
            throw new IgFatalConfigException(LAUNCHER_PID + " is not a process id");
        }
    }

    static final List<String> ARCHIVE_KEYS = List.of("TRADEBENCH_ARCHIVE_ENDPOINT", "TRADEBENCH_ARCHIVE_REGION",
            "TRADEBENCH_ARCHIVE_BUCKET", "TRADEBENCH_ARCHIVE_ACCESS_KEY_ID", "TRADEBENCH_ARCHIVE_SECRET_ACCESS_KEY");

    /** All five settings or none — none leaves the archive off, and the boot says so; some is a mistake, refused. */
    static @Nullable ArchiveConfig archiveConfig(Map<String, String> env) {
        List<String> missing = ARCHIVE_KEYS.stream().filter(k -> env.get(k) == null || env.get(k).isBlank()).toList();
        if (missing.size() == ARCHIVE_KEYS.size()) {
            return null;
        }
        if (!missing.isEmpty()) {
            throw new IgFatalConfigException("the archive's bucket is half configured — set " + missing
                    + " too, or none of TRADEBENCH_ARCHIVE_*");
        }
        return new ArchiveConfig(url(env, "TRADEBENCH_ARCHIVE_ENDPOINT"), env.get("TRADEBENCH_ARCHIVE_REGION"),
                env.get("TRADEBENCH_ARCHIVE_BUCKET"), env.get("TRADEBENCH_ARCHIVE_ACCESS_KEY_ID"),
                env.get("TRADEBENCH_ARCHIVE_SECRET_ACCESS_KEY"));
    }

    /** Entries the collector no longer reads, each with what replaced it: still set, they would be a second word on
     * what the process does. */
    static final Map<String, String> RETIRED = Map.of(
            "TRADEBENCH_EPICS", "the streams file now says it (E10-T3)",
            "TRADEBENCH_USER", "the streams file now says it (E10-T3)",
            "TRADEBENCH_IG_ENV", "the streams file now says it (E10-T3)",
            "TRADEBENCH_SINK", "the collector always writes to the database now (D44)",
            "TRADEBENCH_CAPTURE_DIR", "the collector always writes to the database now (D44)");

    /** What this process streams: the streams for its key ({@code TRADEBENCH_KEY}) in the streams file
     * ({@code TRADEBENCH_STREAMS_FILE}) — one key a process until the launcher (E10-T5). Refused before anything starts if
     * a retired entry is still set, or the streams are invalid (P9). */
    static KeyAssignment keyAssignment(Map<String, String> env) {
        return keyAssignment(env, new YamlStreamSource(Path.of(required(env, "TRADEBENCH_STREAMS_FILE"))));
    }

    static KeyAssignment keyAssignment(Map<String, String> env, StreamSource source) {
        RETIRED.keySet().stream().sorted().filter(env::containsKey).findFirst().ifPresent(retired -> {
            throw new IgFatalConfigException(retired + " is set, but " + RETIRED.get(retired) + " — remove it");
        });
        String key = required(env, "TRADEBENCH_KEY");
        try {
            return StreamCatalog.from(source.load()).forKey(key);
        } catch (InvalidStreamsException e) {
            throw new StreamsRefusedException("the streams file is refused: " + e.getMessage());
        }
    }

    /** The key's credentials, from its env file (D16) — the set its streams' environment names: a live stream given only
     * {@code IG_DEMO_*} is refused, never streamed against the wrong wire (E10-T3, R3). */
    static IgCredentials credentials(Map<String, String> env, KeyAssignment keyAssignment) {
        return IgCredentials.fromEnv(env, igEnvironment(keyAssignment.environment()));
    }

    /** A stream's environment as IG's client knows it — the contract (core) names no broker library. */
    static IgEnvironment igEnvironment(BrokerEnvironment environment) {
        return switch (environment) {
            case DEMO -> IgEnvironment.DEMO;
            case LIVE -> IgEnvironment.LIVE;
        };
    }

    /** The dead-man ping's URL, if this instance has one (D33): absent leaves the ping off, said at boot. */
    static @Nullable URI pingUrl(Map<String, String> env) {
        String url = env.get("TRADEBENCH_PING_URL");
        return url == null || url.isBlank() ? null : url(env, "TRADEBENCH_PING_URL");
    }

    /** A malformed URL is refused by its setting's name alone: the JDK's own message quotes the value (G1). */
    private static URI url(Map<String, String> env, String key) {
        try {
            return URI.create(required(env, key));
        } catch (IllegalArgumentException malformed) {
            throw new IgFatalConfigException(key + " is not a valid URL — its value is not shown (G1)");
        }
    }

    static String required(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            throw new IgFatalConfigException("Missing required environment variable '" + key
                    + "' — the runner names its instance and its outputs before acting");
        }
        return value;
    }
}
