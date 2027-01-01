package dev.amfshr.tradebench.marketdata.app;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.opentelemetry.api.GlobalOpenTelemetry;

import dev.amfshr.tradebench.core.time.SystemClock;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.MarketsOwed;
import dev.amfshr.tradebench.marketdata.launcher.Launcher;
import dev.amfshr.tradebench.marketdata.streams.StreamSource;
import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.ig.http.JdkHttpTransport;
import dev.amfshr.tradebench.ig.rest.IgRestClient;
import dev.amfshr.tradebench.ig.rest.RequestPacer;
import dev.amfshr.tradebench.ig.session.IgSessionManager;
import dev.amfshr.tradebench.ig.session.IgSessions;
import dev.amfshr.tradebench.ig.session.LoginRateGate;
import dev.amfshr.tradebench.ig.stream.LightstreamerTransport;
import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.archive.ArchiveLayout;
import dev.amfshr.tradebench.marketdata.archive.Archiver;
import dev.amfshr.tradebench.marketdata.archive.Retention;
import dev.amfshr.tradebench.marketdata.archive.S3ObjectStore;
import dev.amfshr.tradebench.marketdata.archive.TickPrune;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.heal.Healer;
import dev.amfshr.tradebench.marketdata.heal.IgHistory;
import dev.amfshr.tradebench.marketdata.heal.RetryingCandleSource;
import dev.amfshr.tradebench.marketdata.capture.Buffers;
import dev.amfshr.tradebench.marketdata.jobs.DailyJobs;
import dev.amfshr.tradebench.marketdata.jobs.DayPhase;
import dev.amfshr.tradebench.marketdata.jobs.JobTuning;
import dev.amfshr.tradebench.marketdata.jobs.JobsRunner;
import dev.amfshr.tradebench.marketdata.metrics.JobMetrics;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.db.Database;
import dev.amfshr.tradebench.marketdata.archive.PostgresArchiveStore;
import dev.amfshr.tradebench.marketdata.heal.PostgresHealStore;
import dev.amfshr.tradebench.marketdata.jobs.PostgresJobRunStore;
import dev.amfshr.tradebench.marketdata.capture.PostgresGapStore;
import dev.amfshr.tradebench.marketdata.events.PostgresEventLog;
import dev.amfshr.tradebench.marketdata.events.PostgresStatusStore;
import dev.amfshr.tradebench.marketdata.capture.PostgresStore;
import dev.amfshr.tradebench.marketdata.db.SingleInstanceLock;
import dev.amfshr.tradebench.marketdata.streams.StreamPoller;
import dev.amfshr.tradebench.marketdata.streams.StreamReconciler;
import dev.amfshr.tradebench.marketdata.streams.YamlStreamSource;
import dev.amfshr.tradebench.marketdata.belt.PacerDiscovery;
import dev.amfshr.tradebench.marketdata.belt.Tuning;

/**
 * Everything the collector runs for one IG API key (D44): its one streaming connection, its markets stored, healed and
 * archived, and its heartbeat. {@link #open} migrates the database and takes the single-instance lock before any IG
 * contact, then composes the pipeline ({@link CaptureAssembly}) and the daily jobs; {@link #run} boots the stream,
 * starts the workers and beats until a fatal exit; {@link #stop} is the shutdown hook's body. A fatal condition exits the
 * process for its supervisor to restart — or, for a configuration IG rejected, refused (78), for the launcher to park
 * (B48).
 */
final class ApiKeyCapture {

    /** Points of the week's 10,000 the daily heal never spends: kept for manual heals (E9-T8) and anything else that
     * shares the key's historical allowance. */
    static final long HEAL_ALLOWANCE_RESERVE = 2_000;

    static final String PUMP = "capture-pump";
    static final String SUPERVISOR = "capture-supervisor";
    static final String EVENTS = "capture-events";
    static final String STREAMS = "capture-streams";

    private final String instance;
    private final Consumer<String> log;
    private final Database database;
    private final SingleInstanceLock lock;
    private final PostgresEventLog eventLog;
    private final JobsRunner jobs;
    private final CaptureAssembly capture;
    private final IgSessionManager sessions;
    private final IgRestClient rest;
    private final RequestPacer pacer;
    private final SystemClock clock;
    private final StreamPoller streams;
    private final @Nullable URI pingUrl;
    private final Workers workers = new Workers();

    private ApiKeyCapture(CollectorConfig config, Consumer<String> log) {
        this.instance = config.instance();
        this.log = log;
        this.pingUrl = config.pingUrl();
        // first, before the database and the lock: an orphan must never come to hold them
        tieToLauncher(config.launcherPid(), () -> exitLoud("FATAL: the launcher is gone — a child never outlives it (E10-T5, R3)"));
        String user = config.keyAssignment().user();
        List<String> epics = config.keyAssignment().markets();
        int streamCount = config.keyAssignment().streams().size();
        log.accept("streams: the configured key streams " + epics.size() + " market" + (epics.size() == 1 ? "" : "s")
                + " in " + config.igEnvironment().name().toLowerCase(java.util.Locale.ROOT) + " for " + streamCount
                + " stream" + (streamCount == 1 ? "" : "s")); // never the key's name or the file's path: .env values (G1)
        // the agent's meter when it is attached (OTEL_EXPORTER_OTLP_ENDPOINT set); a no-op otherwise (E1-T16)
        CaptureAssembly.Telemetry telemetry = config.telemetry(GlobalOpenTelemetry.get().getMeter("tradebench.market-data"));
        clock = new SystemClock();

        CollectorConfig.DbConfig db = config.db();
        database = Database.connect(db.url(), db.user(), db.password(), db.migrator());
        lock = SingleInstanceLock.acquire(database, config.keyAssignment().key());
        eventLog = new PostgresEventLog(
                database.dataSource(), user, config.source(), instance);
        log.accept("capturing to the configured database (migrated; advisory lock held)"); // never the URL: an .env value (G1)

        JdkHttpTransport http = new JdkHttpTransport();
        pacer = new RequestPacer(RequestPacer.CONSERVATIVE_START,
                clock::monotonicNanos, Sleeper.SYSTEM); // discovery sets the real budget after login
        sessions = new IgSessionManager(http, config.igEnvironment(), config.credentials(), pacer,
                new LoginRateGate(clock::monotonicNanos, Sleeper.SYSTEM));
        rest = new IgRestClient(http, config.igEnvironment(), config.credentials(), pacer);
        // The daily heal (E1-T6): stopped first at shutdown, so a heal in flight is interrupted before the stores it
        // writes to close.
        List<DayPhase> phases = new ArrayList<>();
        PostgresHealStore healStore = new PostgresHealStore(database.dataSource(), user, config.source(), config.restSource(),
                instance);
        phases.add(new Healer(healStore, new RetryingCandleSource(new IgHistory(healSessions(sessions), rest::minuteCandlesBetween), 3,
                        Duration.ofSeconds(2)),
                clock, 720, HEAL_ALLOWANCE_RESERVE));
        CollectorConfig.ArchiveConfig archive = config.archive();
        PostgresArchiveStore archiveStore = null;
        S3ObjectStore bucket = null;
        if (archive != null) {
            archiveStore = new PostgresArchiveStore(database.dataSource(), user, config.source(), config.restSource());
            bucket = new S3ObjectStore(archive.endpoint(), archive.region(), archive.bucket(), archive.accessKeyId(),
                    archive.secretAccessKey());
            phases.add(new Archiver(archiveStore, bucket,
                    new ArchiveLayout(archiveStore.userId(), ArchiveLayout.feedOf(config.source())), clock, Retention.PLAYBOOK));
            log.accept("daily job: heal, then archive to the configured bucket; ticks older than " + Retention.PLAYBOOK.days()
                    + " days pruned once their archive is read back"); // never the bucket's name: an .env value (G1)
        } else {
            log.accept("daily job: heal only — no TRADEBENCH_ARCHIVE_* set, so nothing is archived off the box and no"
                    + " tick is pruned");
        }
        capture = CaptureAssembly.compose(new CaptureAssembly.Ports(instance, epics,
                clock, Sleeper.SYSTEM, () -> 0.5 + ThreadLocalRandom.current().nextDouble(),
                Tuning.playbook(), sessions, new LightstreamerTransport(),
                new PostgresStore(database.dataSource(), user, config.source()), eventLog,
                new PostgresGapStore(database.dataSource(), user, config.source()),
                new PostgresStatusStore(database.dataSource(), instance), log,
                onRecoveryEnded(this::whyRecoveryEnded, this::exitLoud),
                cause -> exitLoud("FATAL: capture pump died — capture is void from here;"
                        + " cause: " + cause),
                Buffers.DEFAULT_TICK_CAPACITY,
                telemetry));
        JobMetrics jobMetrics = jobMetrics(telemetry, epics, jobNames(phases, archiveStore != null));
        PostgresJobRunStore runStore = new PostgresJobRunStore(database.dataSource(), user, config.source(), instance);
        DailyJobs daily = dailyJobs(capture, jobMetrics, clock, phases, runStore, healStore, log);
        TickPrune prune = archiveStore == null ? null : new TickPrune(archiveStore, archiveStore, bucket,
                jobMetrics.counting(runStore), clock, JobTuning.playbook(), Retention.PLAYBOOK, log);
        jobs = new JobsRunner(work(daily::tick, prune == null ? null : prune::tick), JobTuning.playbook().wake(), log);
        // the key's markets kept to its streams file, in place (E10-T4): a look every 30 s, applied on the sweep thread
        streams = new StreamPoller(reconciler(capture, config.keyAssignment(), new YamlStreamSource(config.streamsFile()),
                log, clock::wallInstant), Sleeper.SYSTEM, log);
        enlist(workers, capture, jobs::died, streams);
    }

    /** The jobs a key runs — its phases, and the prune when an archive is there to verify against — each one's series
     * at 0 from the start. */
    static List<String> jobNames(List<DayPhase> phases, boolean pruning) {
        List<String> names = new ArrayList<>(phases.stream().map(DayPhase::name).toList());
        if (pruning) {
            names.add(TickPrune.NAME);
        }
        return names;
    }

    /** A wake: the daily jobs, then the prune — so a day archived this wake is never pruned unverified. */
    static JobsRunner.Work work(JobsRunner.Work daily, JobsRunner.@Nullable Work prune) {
        return prune == null ? daily : () -> {
            daily.tick();
            prune.tick();
        };
    }

    /** Opens the key's capture: the database migrated and the lock held before any IG contact, the pipeline composed,
     * its workers created but not started. */
    static ApiKeyCapture open(CollectorConfig config, Consumer<String> log) {
        return new ApiKeyCapture(config, log);
    }

    /** The daily jobs over the markets the key owed on each day — the record's word, so a restart cannot lose a removed
     * market's last day (E10-T4) — their runs counted, and their metrics told of a market added on the running key: its
     * job series start at 0 (B29). */
    static DailyJobs dailyJobs(CaptureAssembly capture, JobMetrics jobMetrics, Clock clock, List<DayPhase> phases,
            JobRunStore store, MarketsOwed owed, Consumer<String> log) {
        capture.markets.onAdded(jobMetrics::register);
        return new DailyJobs(clock, day -> owed.on(day, capture.markets.now()), phases, jobMetrics.counting(store), JobTuning.playbook(), log);
    }

    /** The key's markets kept to its streams (E10-T4): each look's difference handed to the sweep, its refusals counted
     * and queued for the writer like every service event. */
    static StreamReconciler reconciler(CaptureAssembly capture, KeyAssignment atBoot, StreamSource source,
            Consumer<String> log, Supplier<Instant> now) {
        return new StreamReconciler(atBoot, source, capture.supervisor::change,
                new BestEffortEventLog(capture.metrics.counting(capture.events), log), log, now);
    }

    /** The workers and what each one's death means (D44): the pump and the sweep are capture and its resilience, so
     * their death ends the process; the event writer's, the streams watcher's and the daily jobs' leave capture running,
     * said every beat. */
    static void enlist(Workers workers, CaptureAssembly capture, BooleanSupplier jobsDied, Runnable streams) {
        workers.thread(PUMP, capture.pump, true, () -> "capture pump died — capture is void from here"
                + (capture.pump.failure() != null ? "; cause: " + capture.pump.failure() : ""));
        workers.thread(SUPERVISOR, capture.supervisor, true, () -> "capture supervisor died — resilience is void from here");
        workers.thread(EVENTS, capture.events, false,
                () -> "event writer died — service events queue and then drop until a restart");
        workers.thread(STREAMS, streams, false,
                () -> "streams watcher died — edits to the streams file are not applied until a restart");
        workers.watch(() -> !jobsDied.getAsBoolean(),
                () -> "jobs runner died — the daily heal and archive are void until a restart");
    }

    /** Boot, start the workers, then beat every {@link CaptureAssembly#HEARTBEAT} until a fatal exit. */
    void run() throws IOException, InterruptedException {
        capture.boot();
        workers.start();
        jobs.start();
        // Log-only: discovery runs once, here at boot, so a refused breadcrumb is a console line,
        // never a heartbeat term (doctrine review 2026-10-10, finding 3).
        new PacerDiscovery(rest::applicationAllowance, pacer::setPerMinute,
                new BestEffortEventLog(capture.metrics.counting(eventLog), log), log, clock)
                .discover(sessions.current());

        DeadManPing ping = pingUrl == null ? null : new DeadManPing(pingUrl, log);
        log.accept(pingUrl == null ? "dead-man ping off — no TRADEBENCH_PING_URL set"
                : "dead-man ping on — once a heartbeat");
        Heartbeat heartbeat = new Heartbeat(this::verifyLock, capture.probe::publish, ping == null ? null : ping::ping,
                capture::summary, log);
        while (true) {
            Sleeper.SYSTEM.sleep(CaptureAssembly.HEARTBEAT);
            String fatal = workers.check(log); // the backstop — a dying pump has normally exited already
            if (fatal != null) {
                log.accept(fatal);
                System.exit(1);
            }
            heartbeat.beat();
        }
    }

    /** A launched child's tie to its launcher (E10-T5, R3): when the launcher is gone, so is the child — an orphan
     * would hold the key's IG connection and its lock, refusing the next launcher's child. Gone already: at once. */
    static void tieToLauncher(@Nullable Long launcherPid, Runnable onGone) {
        if (launcherPid != null) {
            watchParent(ProcessHandle.of(launcherPid), onGone);
        }
    }

    static void watchParent(Optional<ProcessHandle> parent, Runnable onGone) {
        parent.ifPresentOrElse(handle -> handle.onExit().thenRun(onGone), onGone);
    }

    /** The shutdown hook's body, in order: the jobs, then the pipeline ({@link CaptureAssembly#shutdown}), then — only if
     * the pump stopped — the lock and the database. */
    void stop() {
        log.accept("shutting down");
        streams.stop(); // no change queued for a sweep that is stopping
        workers.interrupt(STREAMS);
        workers.join(STREAMS);
        try {
            if (!jobs.stop(Workers.JOIN)) {
                log.accept(LogLine.warn("jobs did not stop within 5s — a heal may be mid-write; its row is not recorded"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        boolean pumpStopped = capture.shutdown(
                () -> {
                    workers.interrupt(SUPERVISOR);
                    return workers.join(SUPERVISOR);
                },
                () -> workers.join(PUMP),
                () -> workers.join(EVENTS));
        if (pumpStopped) {
            closeQuietly(lock);
            closeQuietly(database);
        }
        log.accept(capture.summary());
    }

    /** The lock's session dies with the database restart the sink holds through (D28); a live session still holds it, a
     * dead one is replaced, a refusal means another instance took it while ours was gone — fail closed, the newcomer runs
     * (E1-T13, re-review finding 1). */
    private void verifyLock() {
        try {
            switch (lock.verify()) {
                case HELD -> { }
                case REACQUIRED -> log.accept(LogLine.warn("advisory lock re-acquired on a fresh session — the"
                        + " database restarted under us and took the old session with it"));
                case UNVERIFIABLE -> log.accept(LogLine.warn("advisory lock unverifiable — the database is"
                        + " unreachable, so nobody can take it either; asking again next heartbeat"));
            }
        } catch (IllegalStateException refused) {
            log.accept("FATAL: " + refused.getMessage()
                    + " — it was taken while our session was gone");
            System.exit(1);
        }
    }

    /** Fail loud and leave: the launcher restarts us, or parks us for a refused exit. Off the calling thread, because the shutdown hook joins
     * the worker threads and a thread parked inside Runtime.exit never finishes — the join would time out every time. */
    private void exitLoud(String message) {
        exitLoud(message, 1);
    }

    private void exitLoud(String message, int code) {
        log.accept(message + (code == Launcher.EXIT_REFUSED ? "; exiting " + Launcher.EXIT_REFUSED + " — a restart cannot help (B48)"
                : "; exiting for the process supervisor to restart"));
        new Thread(() -> System.exit(code), "capture-exit").start();
    }

    /** What the supervisor's give-up does: exits loud, refused (78) when IG rejected the configuration mid-run — a key whose
     * password was rotated under it — else 1, a crash (B48). */
    static Runnable onRecoveryEnded(java.util.function.Supplier<@Nullable String> why, java.util.function.ObjIntConsumer<String> exit) {
        return () -> exit.accept("FATAL: recovery exhausted — the feed is dead", exitCodeFor(why.get()));
    }

    /** Read when recovery has ended — long after the capture is composed. */
    private @Nullable String whyRecoveryEnded() {
        return capture.supervisor.gaveUpFor();
    }

    /** The exit for recovery that ended {@code why}: a configuration IG rejected is refused (B48), anything else a crash. */
    static int exitCodeFor(@Nullable String why) {
        return "fatal_config".equals(why) ? Launcher.EXIT_REFUSED : 1;
    }

    /** The exit for a start that threw: a refused setting or a configuration IG rejected — anywhere in its causes — is
     * refused (B48), anything else a crash. */
    static int exitCodeFor(Throwable thrown) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof IgFatalConfigException) {
                return Launcher.EXIT_REFUSED;
            }
        }
        return 1;
    }

    private void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            log.accept(LogLine.warn("close failed: " + e));
        }
    }

    /** The daily jobs' metrics: the job-run record is counted on its way in (E1-T16) — the jobs panels read what its
     * wrapper sees. */
    static JobMetrics jobMetrics(CaptureAssembly.Telemetry telemetry, List<String> epics, List<String> jobs) {
        return new JobMetrics(telemetry.meter(), telemetry.user(), telemetry.source(), telemetry.key(), epics, jobs);
    }

    /** The heal's sessions: the current one, or — on a retry — the failure path, which validates the token and logs in
     * fresh only if it is dead (a retry must never reuse a dead session). */
    static IgHistory.Sessions healSessions(IgSessions sessions) {
        return afterFailure -> afterFailure ? sessions.afterFailure() : sessions.current();
    }
}
