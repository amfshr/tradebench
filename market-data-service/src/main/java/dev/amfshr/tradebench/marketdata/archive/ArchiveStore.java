package dev.amfshr.tradebench.marketdata.archive;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

/** What the archive reads from the record and writes to its manifest, for one instance's user. */
public interface ArchiveStore {

    /** An object the manifest names: where it is, its digest, and how many rows it holds — unknown for a row older than
     * the count. */
    record Manifest(String objectKey, String sha256, @Nullable Long rowCount) {
    }

    /** Each streamed tick in {@code [from, to)}, oldest first, handed over as it is read. */
    void eachTick(String epic, Instant from, Instant to, Consumer<ArchivedTick> each);

    /** This key's bars in {@code [from, to)}, streamed and healed, oldest first; another key's are never in its day. */
    List<ArchivedBar> bars(String epic, Instant from, Instant to);

    /** The manifest's row for a market-day's object of this kind, if one was recorded. */
    Optional<Manifest> manifest(String epic, LocalDate day, String kind);

    /** The manifest row for one object; a re-run replaces it (one per market-day per kind). */
    void record(String epic, LocalDate day, String kind, String objectKey, long bytes, String sha256, long rowCount);
}
