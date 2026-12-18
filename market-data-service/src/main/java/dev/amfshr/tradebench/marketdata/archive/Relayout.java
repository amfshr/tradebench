package dev.amfshr.tradebench.marketdata.archive;

import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

/**
 * The archive's one-off move into the lake layout (E10-T9, D43). For each Parquet object the catalogue lists: copy it to
 * its {@link ArchiveLayout} key inside the bucket, read the copy back and check its SHA-256 against the catalogue's, and
 * only then point the catalogue row at it — so a row never names an object that is not there, whole. <b>A target found
 * already holding bytes is never copied over:</b> the same bytes (a stopped run's copy) are only repointed to; other bytes
 * (a day the archiver re-archived meanwhile) stop the run loud, the newer file kept. The look and the copy are two calls,
 * so an archive landing between them would still be copied over — the runbook runs the move only while no archive can
 * land (the daily jobs done, nothing waiting to retry). A row already at its key is skipped, so a stopped run is simply
 * run again. Nothing is deleted: the old keys stay until every row has moved and a drill has read the new ones.
 */
public final class Relayout {

    /** One catalogue row: an archived object, its owner, the stream source it was captured on, and its checksum. */
    public record Row(long id, int userId, String source, String epic, String kind, LocalDate day, String key, String sha256) {
    }

    /** The catalogue ({@code archives}): its Parquet rows, and a row pointed at a new key only if it still names the old. */
    public interface Catalogue {

        List<Row> parquetRows();

        /** @return false if the row no longer names {@code from} — someone else moved it */
        boolean point(long id, String from, String to);
    }

    /** What a run did: objects moved (or, in a dry run, that would be), and objects already at their key. */
    public record Report(int moved, int already) {
    }

    private final Catalogue catalogue;
    private final ObjectStore bucket;
    private final Consumer<String> out;

    public Relayout(Catalogue catalogue, ObjectStore bucket, Consumer<String> out) {
        this.catalogue = catalogue;
        this.bucket = bucket;
        this.out = out;
    }

    public Report run(boolean dryRun) throws Exception {
        int moved = 0;
        int already = 0;
        for (Row row : catalogue.parquetRows()) {
            String target = target(row);
            if (row.key().equals(target)) {
                already++;
                continue;
            }
            if (dryRun) {
                out.accept("relayout: would move " + row.key() + " → " + target);
                moved++;
                continue;
            }
            @Nullable String there = read(target, row);
            if (there != null && !there.equals(row.sha256())) {
                throw new IllegalStateException(target + " already holds other bytes than the catalogue's for " + row.key()
                        + " (re-archived since the run began?) — not overwritten; stopped, that row still names the old key");
            }
            if (there == null) {
                try {
                    bucket.copy(row.key(), target);
                } catch (Exception e) {
                    throw new IllegalStateException("copying " + row.key() + " → " + target + " failed: " + e.getMessage(), e);
                }
                @Nullable String landed = read(target, row);
                if (!row.sha256().equals(landed)) {
                    throw new IllegalStateException("the copy at " + target + " does not match the catalogue's"
                            + " checksum for " + row.key() + " — stopped; that row still names the old key");
                }
            }
            if (!catalogue.point(row.id(), row.key(), target)) {
                throw new IllegalStateException("the catalogue row for " + row.key() + " changed under the run — stopped."
                        + " The archive wrote meanwhile: check " + target + " against its row before running again");
            }
            out.accept("relayout: moved " + row.key() + " → " + target);
            moved++;
        }
        return new Report(moved, already);
    }

    private @Nullable String read(String key, Row row) {
        try {
            return bucket.sha256(key);
        } catch (Exception e) {
            throw new IllegalStateException("reading " + key + " (for " + row.key() + ") failed: " + e.getMessage(), e);
        }
    }

    /** The key a row's object belongs at in the lake. */
    static String target(Row row) {
        String file = switch (row.kind()) {
            case Archiver.TICKS -> ArchiveLayout.TICKS_FILE;
            case Archiver.BARS -> ArchiveLayout.BARS_FILE;
            default -> throw new IllegalArgumentException("not a Parquet object: " + row.kind());
        };
        return new ArchiveLayout(row.userId(), ArchiveLayout.feedOf(row.source())).prefix(row.epic(), row.day()) + "/" + file;
    }
}
