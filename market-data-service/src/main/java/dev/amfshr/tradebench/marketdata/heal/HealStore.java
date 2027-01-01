package dev.amfshr.tradebench.marketdata.heal;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.domain.Bar1m;

/** What the heal reads from and writes to the record, for one instance's user and sources. */
public interface HealStore {

    /** The collector's first record of this market, or null if it has none: minutes before it
     * were never claimed, so the heal never asks for them (backfilling history is another job). */
    @Nullable Instant firstRecord(String epic);

    /** The flag in force at {@code at}: the latest change strictly before it, or null if none. */
    @Nullable String flagBefore(String epic, Instant at);

    /** The changes in {@code [from, to)}, oldest first. */
    List<FlagChange> flagChanges(String epic, Instant from, Instant to);

    /** The runs of the collector's process — each boot to its last sign of life before the next —
     * that overlap {@code [from, to)}, whether streaming or not. */
    List<ObservedWindow> processRuns(String epic, Instant from, Instant to);

    /** The spans the collector was observing that overlap {@code [from, to)}. */
    List<ObservedWindow> observed(String epic, Instant from, Instant to);

    /** The spans the market was the key's that overlap {@code [from, to)}: a minute outside them is owed
     * nothing — never a gap, never asked of IG — so a market added at 14:32 is not owed a morning, nor a removed one
     * the rest of its day. */
    List<ObservedWindow> owed(String epic, Instant from, Instant to);

    /** Minute starts in {@code [from, to)} that hold a bar of this key's — streamed or healed; another key's never counts. */
    Set<Instant> barMinutes(String epic, Instant from, Instant to);

    /** Minute starts in {@code [from, to)} already healed — a bar under the REST source, from this
     * attempt or an earlier one. */
    Set<Instant> healedMinutes(String epic, Instant from, Instant to);

    /** Write healed bars under the REST source; idempotent by minute. */
    void writeHealed(List<Bar1m> bars);

    /** Open gap rows whose last minute falls in {@code [from, to)}. */
    List<OpenGap> openGapsEnding(String epic, Instant from, Instant to);

    void closeGap(long id, Instant healedAt, String outcome);

    /** Record a gap the pump never saw, already closed with its outcome. */
    void recordHealedGap(String epic, MinuteRun run, Instant healedAt, String outcome);
}
