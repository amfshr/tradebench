package dev.amfshr.tradebench.marketdata.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** E10-T9: the lake move — copied, checked, then repointed; never a row ahead of its object; nothing deleted. */
class RelayoutTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final LocalDate DAY = LocalDate.of(2026, 10, 15);
    private static final String OLD_TICKS = "platform/ig-stream-demo/IX.D.DAX.DAILY.IP/2026-10-15/ticks.parquet";
    private static final String OLD_BARS = "platform/ig-stream-demo/IX.D.DAX.DAILY.IP/2026-10-15/bars.parquet";
    private static final String NEW_TICKS = "user=1/feed=ig-demo/market=IX.D.DAX.DAILY.IP/date=2026-10-15/ticks.parquet";
    private static final String NEW_BARS = "user=1/feed=ig-demo/market=IX.D.DAX.DAILY.IP/date=2026-10-15/bars_1m.parquet";

    private final FakeBucket bucket = new FakeBucket();
    private final FakeCatalogue catalogue = new FakeCatalogue();
    private final List<String> out = new ArrayList<>();

    {
        catalogue.calls = bucket.calls; // one log, so the order across the two is visible
    }

    private Relayout.Row row(long id, String kind, String key) {
        bucket.objects.put(key, "sha-" + id);
        return new Relayout.Row(id, 1, "ig-stream-demo", DAX, kind, DAY, key, "sha-" + id);
    }

    @Test
    void eachObjectIsCopiedCheckedAndOnlyThenRepointed() throws Exception {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));
        catalogue.rows.add(row(2, Archiver.BARS, OLD_BARS));

        Relayout.Report report = new Relayout(catalogue, bucket, out::add).run(false);

        assertEquals(new Relayout.Report(2, 0), report);
        assertEquals(List.of("read " + NEW_TICKS, "copy " + OLD_TICKS + " → " + NEW_TICKS, "read " + NEW_TICKS,
                "point 1 → " + NEW_TICKS, "read " + NEW_BARS, "copy " + OLD_BARS + " → " + NEW_BARS, "read " + NEW_BARS,
                "point 2 → " + NEW_BARS), bucket.calls,
                "the target looked at first, then the copy and its check, and only then the row — every time");
        assertTrue(bucket.objects.containsKey(OLD_TICKS) && bucket.objects.containsKey(OLD_BARS), "nothing deleted");
    }

    @Test
    void aCopyThatDoesNotMatchTheCatalogueStopsTheRunAndLeavesItsRow() {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));
        catalogue.rows.add(row(2, Archiver.BARS, OLD_BARS));
        bucket.corrupt = NEW_TICKS;

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> new Relayout(catalogue, bucket, out::add).run(false));

        assertTrue(thrown.getMessage().contains("does not match"), thrown.getMessage());
        assertTrue(catalogue.points.isEmpty(), "no row repointed — the first one's copy was wrong, and the run stopped");
    }

    @Test
    void aDayReArchivedSinceTheRunBeganIsNeverOverwritten() {
        // the doctrine review's race: the archiver re-archived the day under the new key (sha-B) after the run read its
        // rows (old key, sha-1) — copying would put the older file back over the newer one
        catalogue.rows.add(row(1, Archiver.BARS, OLD_BARS));
        bucket.objects.put(NEW_BARS, "sha-B");

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> new Relayout(catalogue, bucket, out::add).run(false));

        assertTrue(thrown.getMessage().contains("not overwritten"), thrown.getMessage());
        assertEquals("sha-B", bucket.objects.get(NEW_BARS), "the newer file is kept");
        assertEquals(List.of("read " + NEW_BARS), bucket.calls, "looked at, never copied over");
        assertTrue(catalogue.points.isEmpty());
    }

    @Test
    void aStoppedRunsCopyAlreadyAtTheTargetIsRepointedToNotCopiedAgain() throws Exception {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));
        bucket.objects.put(NEW_TICKS, "sha-1"); // the same bytes, copied by a run that stopped before its repoint

        assertEquals(new Relayout.Report(1, 0), new Relayout(catalogue, bucket, out::add).run(false));
        assertEquals(List.of("read " + NEW_TICKS, "point 1 → " + NEW_TICKS), bucket.calls);
    }

    @Test
    void aFailedCopyNamesTheObjectItWasMoving() {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));
        bucket.copyFails = true;

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> new Relayout(catalogue, bucket, out::add).run(false));

        assertTrue(thrown.getMessage().contains(OLD_TICKS) && thrown.getMessage().contains("the specified key does not exist"),
                thrown.getMessage());
    }

    @Test
    void aRowChangedUnderTheRunStopsIt() {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));
        catalogue.refuse = true;

        assertThrows(IllegalStateException.class, () -> new Relayout(catalogue, bucket, out::add).run(false));
    }

    @Test
    void anObjectAlreadyAtItsKeyIsSkippedSoARunCanBeRepeated() throws Exception {
        catalogue.rows.add(row(1, Archiver.TICKS, NEW_TICKS));
        catalogue.rows.add(row(2, Archiver.BARS, OLD_BARS));

        assertEquals(new Relayout.Report(1, 1), new Relayout(catalogue, bucket, out::add).run(false));
        assertEquals(List.of(2L), catalogue.points.stream().map(p -> p.id).toList(), "only the one not yet moved");
    }

    @Test
    void aDryRunListsTheMovesAndChangesNothing() throws Exception {
        catalogue.rows.add(row(1, Archiver.TICKS, OLD_TICKS));

        assertEquals(new Relayout.Report(1, 0), new Relayout(catalogue, bucket, out::add).run(true));
        assertEquals(List.of("relayout: would move " + OLD_TICKS + " → " + NEW_TICKS), out);
        assertTrue(bucket.calls.isEmpty(), "no copy, no read, no row: " + bucket.calls);
    }

    @Test
    void anotherUsersAndTheLiveFeedsObjectsGoToTheirOwnFolders() {
        Relayout.Row live = new Relayout.Row(9, 7, "ig-stream-live", DAX, Archiver.BARS, DAY, "x", "s");

        assertEquals("user=7/feed=ig-live/market=IX.D.DAX.DAILY.IP/date=2026-10-15/bars_1m.parquet", Relayout.target(live));
    }

    private record Point(long id, String to) {
    }

    private static final class FakeCatalogue implements Relayout.Catalogue {
        final List<Relayout.Row> rows = new ArrayList<>();
        final List<Point> points = new ArrayList<>();
        boolean refuse;
        List<String> calls;

        @Override
        public List<Relayout.Row> parquetRows() {
            return rows;
        }

        @Override
        public boolean point(long id, String from, String to) {
            if (refuse) {
                return false;
            }
            points.add(new Point(id, to));
            if (calls != null) {
                calls.add("point " + id + " → " + to);
            }
            return true;
        }
    }

    private static final class FakeBucket implements ObjectStore {
        final Map<String, String> objects = new LinkedHashMap<>(); // key → the sha-256 of its bytes
        final List<String> calls = new ArrayList<>();
        String corrupt = "";
        boolean copyFails;

        @Override
        public void put(String key, Path file, String sha256) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void copy(String from, String to) {
            calls.add("copy " + from + " → " + to);
            if (copyFails) {
                throw new IllegalStateException("the specified key does not exist"); // S3's words: no key named
            }
            objects.put(to, to.equals(corrupt) ? "garbled" : objects.get(from));
        }

        @Override
        public String sha256(String key) {
            calls.add("read " + key);
            return objects.get(key);
        }
    }
}
