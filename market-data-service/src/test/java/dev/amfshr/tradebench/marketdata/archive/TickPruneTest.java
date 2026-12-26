package dev.amfshr.tradebench.marketdata.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.events.Severity;
import dev.amfshr.tradebench.marketdata.jobs.JobRun;
import dev.amfshr.tradebench.marketdata.jobs.JobRunStore;
import dev.amfshr.tradebench.marketdata.jobs.JobTuning;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;

/** Ticks past the window go only once their archived file is read back and agrees with the database. */
class TickPruneTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final String NDX = "IX.D.NASDAQ.CASH.IP";
    // 2026-12-23 less 14 days: 2026-12-09 is the oldest day kept, by hand
    private static final Instant NOW = Instant.parse("2026-12-23T00:20:00Z");
    private static final LocalDate EDGE = LocalDate.of(2026, 12, 9);
    private static final LocalDate PAST = LocalDate.of(2026, 12, 8);

    @TempDir
    Path dir;

    private final FakeClock clock = new FakeClock(NOW);
    private final Ticks ticks = new Ticks();
    private final Manifests manifests = new Manifests();
    private final Bucket bucket = new Bucket();
    private final Runs runs = new Runs();
    private final List<String> log = new ArrayList<>();
    private TickPrune prune;

    @BeforeEach
    void setUp() {
        prune = new TickPrune(manifests, ticks, bucket, runs, clock,
                new JobTuning(Duration.ofMinutes(5), Duration.ofMinutes(10), 7, Duration.ofHours(1), Duration.ofHours(24)),
                new Retention(14), log::add);
    }

    /** A day's ticks in the database and, if {@code archived} is not null, that many in its file in the lake. */
    private void day(String epic, LocalDate day, long inDatabase, Integer archived) throws Exception {
        ticks.counts.computeIfAbsent(epic, e -> new TreeMap<>()).put(day, inDatabase);
        if (archived != null) {
            Path file = dir.resolve(epic + "-" + day + ".parquet");
            List<ArchivedTick> rows = new ArrayList<>();
            Instant start = day.atStartOfDay().toInstant(ZoneOffset.UTC);
            for (int i = 0; i < archived; i++) {
                rows.add(new ArchivedTick(start.plusSeconds(i), BigDecimal.ONE, BigDecimal.TWO, "ig-stream-demo"));
            }
            DayParquet.writeTicks(file, rows);
            String key = "user=1/feed=ig-demo/market=" + epic + "/date=" + day + "/ticks.parquet";
            bucket.objects.put(key, Files.readAllBytes(file));
            manifests.rows.put(epic + " " + day, new ArchiveStore.Manifest(key, Archiver.sha256(file), (long) archived));
        }
    }

    @Test
    void prunesPastTheWindowAndKeepsTheEdge() throws Exception {
        day(DAX, PAST, 3, 3);
        day(DAX, EDGE, 4, 4);

        prune.tick();

        assertEquals(List.of(DAX + " " + PAST + " 3"), ticks.deleted, "only the day older than 14 days");
        assertEquals(List.of("prune " + DAX + " " + PAST + " succeeded {\"ticks\":3}"), runs.summary());
        assertTrue(log.contains("jobs: prune " + DAX + " " + PAST + " succeeded — {\"ticks\":3}"), log.toString());
    }

    @Test
    void keepsADayNeverArchived() throws Exception {
        day(DAX, PAST, 3, null);

        prune.tick();

        assertKept("no archived ticks file is recorded");
    }

    @Test
    void keepsOnADigestMismatch() throws Exception {
        day(DAX, PAST, 3, 3);
        String key = manifests.rows.get(DAX + " " + PAST).objectKey();
        bucket.objects.get(key)[0] ^= 1; // corrupted in the bucket

        prune.tick();

        assertKept("digest is not the manifest's");
    }

    @Test
    void keepsWhenTheFileHoldsFewer() throws Exception {
        day(DAX, PAST, 3, 2); // a tick written after the day was archived

        prune.tick();

        assertKept("holds 2 ticks and the database 3");
    }

    @Test
    void keepsWhenTheFileHoldsMore() throws Exception {
        day(DAX, PAST, 3, 4);

        prune.tick();

        assertKept("holds 4 ticks and the database 3");
    }

    @Test
    void keepsWhenTheBucketFails() throws Exception {
        day(DAX, PAST, 3, 3);
        bucket.failing = true;

        prune.tick();

        assertKept("bucket unreachable");
    }

    @Test
    void retriesOnTheJobsBackOff() throws Exception {
        day(DAX, PAST, 3, 3);
        bucket.failing = true;
        prune.tick();

        clock.advance(Duration.ofHours(1).minusNanos(1));
        prune.tick();
        assertEquals(1, runs.recorded.size(), "a nanosecond short of the hour: not yet");

        bucket.failing = false;
        clock.advance(Duration.ofNanos(1));
        prune.tick();
        assertEquals(List.of(DAX + " " + PAST + " 3"), ticks.deleted, "the hour, exactly");
    }

    @Test
    void skipsADayWithNoTicks() throws Exception {
        day(DAX, LocalDate.of(2026, 12, 6), 2, 2);
        day(DAX, LocalDate.of(2026, 12, 7), 0, null); // a Saturday
        day(DAX, PAST, 3, 3);

        prune.tick();

        assertEquals(List.of(DAX + " 2026-12-06 2", DAX + " " + PAST + " 3"), ticks.deleted, "oldest first");
        assertEquals(2, runs.recorded.size());
    }

    @Test
    void marketsPruneApart() throws Exception {
        day(DAX, PAST, 3, null);
        day(NDX, PAST, 5, 5);

        prune.tick();

        assertEquals(List.of(NDX + " " + PAST + " 5"), ticks.deleted);
        assertEquals(List.of("prune " + DAX + " " + PAST + " failed", "prune " + NDX + " " + PAST + " succeeded {\"ticks\":5}"),
                runs.summary());
    }

    @Test
    void laterDaysPrunePastAFailedOne() throws Exception {
        day(DAX, LocalDate.of(2026, 12, 7), 2, null);
        day(DAX, PAST, 3, 3);

        prune.tick();

        assertEquals(List.of(DAX + " " + PAST + " 3"), ticks.deleted);
    }

    @Test
    void aDuckDbThatWillNotLoadFailsTheDayNotTheRunner() throws Exception {
        day(DAX, PAST, 3, 3);
        bucket.thrown = new NoClassDefFoundError("org/duckdb/DuckDBNative");

        prune.tick();

        assertKept("DuckDBNative");
    }

    @Test
    void aShutdownMidPruneIsNoFailure() throws Exception {
        day(DAX, PAST, 3, 3);
        bucket.interrupting = true;

        try {
            org.junit.jupiter.api.Assertions.assertThrows(InterruptedException.class, prune::tick);
        } finally {
            Thread.interrupted();
        }
        assertTrue(runs.recorded.isEmpty(), "no failed run: the day is due at the next wake, not an hour on");
        assertTrue(log.stream().noneMatch(l -> l.contains("prune")), log.toString());
        assertTrue(ticks.deleted.isEmpty());
    }

    @Test
    void leavesNoFileBehind() throws Exception {
        day(DAX, LocalDate.of(2026, 12, 7), 2, 2);
        day(DAX, PAST, 3, 4); // kept: its file is fetched and checked all the same

        prune.tick();

        assertEquals(2, bucket.fetched.size());
        for (Path file : bucket.fetched) {
            assertFalse(Files.exists(file), "no fetched file left: " + file);
            assertFalse(Files.exists(file.getParent()), "nor its directory");
        }
    }

    private void assertKept(String why) {
        assertTrue(ticks.deleted.isEmpty(), "nothing deleted");
        assertEquals(1, runs.recorded.size());
        assertFalse(runs.recorded.getFirst().succeeded(), "a failed run");
        String line = log.stream().filter(l -> l.contains("prune")).findFirst().orElseThrow();
        assertEquals(Severity.ERROR, LogLine.severityOf(line), line);
        assertTrue(line.contains("its 3 ticks kept") && line.contains(why), line);
    }

    private static final class Ticks implements TickStore {
        final Map<String, TreeMap<LocalDate, Long>> counts = new LinkedHashMap<>();
        final List<String> deleted = new ArrayList<>();

        @Override
        public Map<String, LocalDate> oldestTickDays() {
            Map<String, LocalDate> oldest = new LinkedHashMap<>();
            counts.forEach((epic, days) -> oldest.put(epic, days.firstKey()));
            return oldest;
        }

        @Override
        public long countTicks(String epic, Instant from, Instant to) {
            assertEquals(Duration.ofDays(1), Duration.between(from, to), "a UTC day");
            return counts.getOrDefault(epic, new TreeMap<>()).getOrDefault(from.atOffset(ZoneOffset.UTC).toLocalDate(), 0L);
        }

        @Override
        public void deleteTicks(String epic, Instant from, Instant to, long expected) {
            assertEquals(Duration.ofDays(1), Duration.between(from, to), "a UTC day");
            deleted.add(epic + " " + from.atOffset(ZoneOffset.UTC).toLocalDate() + " " + expected);
        }
    }

    private static final class Manifests implements ArchiveStore {
        final Map<String, Manifest> rows = new HashMap<>();

        @Override
        public void eachTick(String epic, Instant from, Instant to, Consumer<ArchivedTick> each) {
            throw new AssertionError("the prune never reads the database's ticks");
        }

        @Override
        public List<ArchivedBar> bars(String epic, Instant from, Instant to) {
            throw new AssertionError("nor its bars");
        }

        @Override
        public Optional<Manifest> manifest(String epic, LocalDate day, String kind) {
            assertEquals(Archiver.TICKS, kind);
            return Optional.ofNullable(rows.get(epic + " " + day));
        }

        @Override
        public void record(String epic, LocalDate day, String kind, String objectKey, long bytes, String sha256, long rowCount) {
            throw new AssertionError("nor writes the manifest");
        }
    }

    private static final class Bucket implements ObjectStore {
        final Map<String, byte[]> objects = new HashMap<>();
        final List<Path> fetched = new ArrayList<>();
        boolean failing;
        boolean interrupting;
        Error thrown;

        @Override
        public void put(String key, Path file, String sha256) {
            throw new AssertionError("the prune never uploads");
        }

        @Override
        public void get(String key, Path file) throws IOException {
            fetched.add(file);
            if (thrown != null) {
                throw thrown;
            }
            if (interrupting) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted mid-download");
            }
            if (failing) {
                throw new IOException("bucket unreachable");
            }
            assertFalse(Files.exists(file), "a fresh file, never one left over");
            Files.write(file, objects.get(key));
        }
    }

    private static final class Runs implements JobRunStore {
        final List<JobRun> recorded = new ArrayList<>();

        @Override
        public List<JobRun> runs(String job, MarketDay day) {
            return recorded.stream().filter(r -> r.job().equals(job) && r.day().equals(day)).toList();
        }

        @Override
        public void record(JobRun run) {
            recorded.add(run);
        }

        List<String> summary() {
            return recorded.stream().map(r -> r.job() + " " + r.day().epic() + " " + r.day().day() + " "
                    + (r.succeeded() ? "succeeded " + r.detailJson() : "failed")).toList();
        }
    }
}
