package dev.amfshr.tradebench.marketdata.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.jobs.JobRetry;
import dev.amfshr.tradebench.marketdata.jobs.JobRun;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.JobTuning;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;

/**
 * Deletes the key's ticks for each market-day past the retention window, once the day's archived file has been read
 * back: fetched from the bucket, its digest the manifest's, its tick count the database's. A day that fails any check
 * keeps its ticks and is a failed run, tried again on the jobs' back-off; a day with no ticks has nothing to prune.
 */
public final class TickPrune {

    public static final String NAME = "prune";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ArchiveStore manifests;
    private final TickStore ticks;
    private final ObjectStore bucket;
    private final JobRunStore runs;
    private final Clock clock;
    private final JobTuning tuning;
    private final Retention retention;
    private final Consumer<String> log;

    public TickPrune(ArchiveStore manifests, TickStore ticks, ObjectStore bucket, JobRunStore runs, Clock clock,
            JobTuning tuning, Retention retention, Consumer<String> log) {
        this.manifests = manifests;
        this.ticks = ticks;
        this.bucket = bucket;
        this.runs = runs;
        this.clock = clock;
        this.tuning = tuning;
        this.retention = retention;
        this.log = log;
    }

    /** One wake: every market-day with ticks older than the window, oldest first. */
    public void tick() throws InterruptedException {
        LocalDate oldestKept = retention.oldestKept(clock.wallInstant());
        for (Map.Entry<String, LocalDate> market : ticks.oldestTickDays().entrySet()) {
            for (LocalDate day = market.getValue(); day.isBefore(oldestKept); day = day.plusDays(1)) {
                MarketDay marketDay = new MarketDay(market.getKey(), day);
                Instant from = day.atStartOfDay().toInstant(ZoneOffset.UTC);
                long count = ticks.countTicks(marketDay.epic(), from, from.plusSeconds(86_400));
                if (count > 0 && JobRetry.due(runs.runs(NAME, marketDay), tuning, clock.wallInstant())) {
                    runs.record(attempt(marketDay, from, count));
                }
            }
        }
    }

    private JobRun attempt(MarketDay day, Instant from, long count) throws InterruptedException {
        Instant started = clock.wallInstant();
        try {
            verify(day, count);
            ticks.deleteTicks(day.epic(), from, from.plusSeconds(86_400), count);
            String detail = MAPPER.createObjectNode().put("ticks", count).toString();
            log.accept("jobs: " + NAME + " " + day.epic() + " " + day.day() + " succeeded — " + detail);
            return new JobRun(NAME, day, started, clock.wallInstant(), true, detail);
        } catch (InterruptedException e) {
            throw e;
        } catch (Exception | LinkageError e) { // a DuckDB that will not load is this day's failure, never the runner's end
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("stopped during " + NAME);
            }
            log.accept(LogLine.error("jobs: " + NAME + " " + day.epic() + " " + day.day() + " failed — its " + count
                    + " ticks kept: " + e.getMessage()));
            String detail = MAPPER.createObjectNode().put("ticks", count).put("error", String.valueOf(e)).toString();
            return new JobRun(NAME, day, started, clock.wallInstant(), false, detail);
        }
    }

    private void verify(MarketDay day, long count) throws Exception {
        ArchiveStore.Manifest manifest = manifests.manifest(day.epic(), day.day(), Archiver.TICKS)
                .orElseThrow(() -> new IllegalStateException("no archived ticks file is recorded for the day"));
        Path dir = Files.createTempDirectory("prune-");
        Path file = dir.resolve(ArchiveLayout.TICKS_FILE);
        try {
            bucket.get(manifest.objectKey(), file);
            if (!Archiver.sha256(file).equals(manifest.sha256())) {
                throw new IllegalStateException("the archived file's digest is not the manifest's");
            }
            long inFile = DayParquet.countTicks(file);
            if (inFile != count) {
                throw new IllegalStateException("the archived file holds " + inFile + " ticks and the database " + count);
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }
}
