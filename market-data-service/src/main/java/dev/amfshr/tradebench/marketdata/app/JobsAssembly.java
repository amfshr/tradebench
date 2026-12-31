package dev.amfshr.tradebench.marketdata.app;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.ig.rest.IgRestClient;
import dev.amfshr.tradebench.ig.session.IgSessions;
import dev.amfshr.tradebench.marketdata.archive.ArchiveLayout;
import dev.amfshr.tradebench.marketdata.archive.Archiver;
import dev.amfshr.tradebench.marketdata.archive.PostgresArchiveStore;
import dev.amfshr.tradebench.marketdata.archive.Retention;
import dev.amfshr.tradebench.marketdata.archive.S3ObjectStore;
import dev.amfshr.tradebench.marketdata.archive.TickPrune;
import dev.amfshr.tradebench.marketdata.db.Database;
import dev.amfshr.tradebench.marketdata.heal.Healer;
import dev.amfshr.tradebench.marketdata.heal.IgHistory;
import dev.amfshr.tradebench.marketdata.heal.PostgresHealStore;
import dev.amfshr.tradebench.marketdata.heal.RetryingCandleSource;
import dev.amfshr.tradebench.marketdata.jobs.DailyJobs;
import dev.amfshr.tradebench.marketdata.jobs.DayPhase;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.JobTuning;
import dev.amfshr.tradebench.marketdata.jobs.JobsRunner;
import dev.amfshr.tradebench.marketdata.jobs.MarketsOwed;
import dev.amfshr.tradebench.marketdata.jobs.PostgresJobRunStore;
import dev.amfshr.tradebench.marketdata.metrics.JobMetrics;

/**
 * The daily jobs one key runs, composed over its database: the heal, then — when a bucket is configured — the archive and
 * the prune of ticks whose archive was read back, each run recorded and counted. Composed after the key's capture, whose
 * markets the jobs follow; composing starts nothing.
 */
final class JobsAssembly {

    /** Points of the week's 10,000 the daily heal never spends: kept for manual heals (E9-T8) and anything else that
     * shares the key's historical allowance. */
    static final long HEAL_ALLOWANCE_RESERVE = 2_000;

    private JobsAssembly() {
    }

    /** The key's jobs, their runner created but not started. */
    static JobsRunner compose(CollectorConfig config, Database database, CaptureAssembly capture,
            CaptureAssembly.Telemetry telemetry, IgSessions sessions, IgRestClient rest, Clock clock, Consumer<String> log) {
        String instance = config.instance();
        String user = config.keyAssignment().user();
        List<String> epics = config.keyAssignment().markets();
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
        JobMetrics jobMetrics = jobMetrics(telemetry, epics, jobNames(phases, archiveStore != null));
        PostgresJobRunStore runStore = new PostgresJobRunStore(database.dataSource(), user, config.source(), instance);
        DailyJobs daily = dailyJobs(capture, jobMetrics, clock, phases, runStore, healStore, log);
        TickPrune prune = archiveStore == null ? null : new TickPrune(archiveStore, archiveStore, bucket,
                jobMetrics.counting(runStore), clock, JobTuning.playbook(), Retention.PLAYBOOK, log);
        return new JobsRunner(work(daily::tick, prune == null ? null : prune::tick), JobTuning.playbook().wake(), log);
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

    /** The daily jobs over the markets the key owed on each day — the record's word, so a restart cannot lose a removed
     * market's last day (E10-T4) — their runs counted, and their metrics told of a market added on the running key: its
     * job series start at 0 (B29). */
    static DailyJobs dailyJobs(CaptureAssembly capture, JobMetrics jobMetrics, Clock clock, List<DayPhase> phases,
            JobRunStore store, MarketsOwed owed, Consumer<String> log) {
        capture.markets.onAdded(jobMetrics::register);
        return new DailyJobs(clock, day -> owed.on(day, capture.markets.now()), phases, jobMetrics.counting(store), JobTuning.playbook(), log);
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
