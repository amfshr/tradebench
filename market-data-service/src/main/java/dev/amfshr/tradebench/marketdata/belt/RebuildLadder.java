package dev.amfshr.tradebench.marketdata.belt;

import java.time.Instant;
import java.util.function.DoubleSupplier;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.events.EventType;

/**
 * The session-rebuild ladder: whether a rebuild may run yet, when recovery must end, and which rebuilds are still
 * owed. It decides; its caller acts. A rebuild is paced by {@link BackoffPolicy} from the last one; the recovery budget
 * runs from an outage's first rebuild; only rebuilds that connected count toward the ceiling; a resume of streaming
 * resets the ladder.
 *
 * <p>A pure core on a {@code long} monotonic clock, used on the sweep thread only.
 */
final class RebuildLadder {

    private final BackoffPolicy backoff;
    private final long giveUpAfterNanos;
    private int consecutiveFailures;
    private long lastRebuildMono = Long.MIN_VALUE;
    private long firstFailureMono = Long.MIN_VALUE;
    // A terminal disconnect, latched until a rebuild actually runs for it: the client gave up, so no
    // status will ever re-fire — the latch is what re-asks past the pacing floor (E1-T10 #2).
    private @Nullable Instant deadAt;
    private @Nullable ObjectNode deadDetail;
    // A rebuild verdict the pacing floor refused, latched until a rebuild runs for any reason: the
    // cores consume a verdict as they render it, so nothing else would ever re-ask (re-review 8).
    private @Nullable PendingRebuild pendingRebuild;
    // A rebuild whose connect failed leaves no connection to report anything: the sweep asks
    // again, paced, until one connects — and only connected rebuilds count toward the ceiling, so
    // an unreachable broker ends by the budget, the clock, not the count (E1-T10 #18).
    private boolean streamDown;
    private @Nullable EventType downReason;
    private int rebuildsConnected;

    RebuildLadder(Tuning tuning, DoubleSupplier jitter) {
        this.giveUpAfterNanos = tuning.giveUpAfter().toNanos();
        this.backoff = new BackoffPolicy(tuning, jitter);
    }

    /** True once the recovery budget has run out at {@code now}: an outage's first rebuild was that long ago and
     * streaming has not resumed since. */
    boolean isBudgetSpent(long now) {
        return consecutiveFailures > 0
                && now - firstFailureMono >= giveUpAfterNanos;
    }

    /** True while the backoff's delay since the last rebuild has not passed at {@code now}: ask again later. The
     * jitter is drawn once for each call, and only while the ladder has climbed since streaming last resumed. */
    boolean isPacedOut(long now) {
        return consecutiveFailures > 0
                && now - lastRebuildMono < backoff.delayFor(consecutiveFailures).toNanos();
    }

    /** A rebuild got past the pacing: it answers the latched death and the owed verdict, whatever it is for. */
    void answerOwed() {
        deadAt = null;
        deadDetail = null;
        pendingRebuild = null;
    }

    /** True when the ceiling's number of connected rebuilds has run and none of them streamed. */
    boolean isAtCeiling() {
        return backoff.exhausted(rebuildsConnected);
    }

    /** A rebuild begins at {@code now}. */
    void onRebuildBegun(long now) {
        if (consecutiveFailures == 0) {
            firstFailureMono = now; // the recovery budget runs from an outage's first rebuild
        }
        consecutiveFailures++;
        lastRebuildMono = now;
    }

    /** The rebuild left no connection: {@link #downReason()} asks again for {@code reason}. */
    void onRebuildFailed(EventType reason) {
        streamDown = true; // no connection to report anything: the sweep asks again, paced (#18)
        downReason = reason;
    }

    /** The rebuild connected: it counts toward the ceiling. */
    void onRebuildConnected() {
        streamDown = false;
        downReason = null;
        rebuildsConnected++;
    }

    /** Streaming resumed: the ladder starts again from its foot. */
    void onStreamingResumed() {
        consecutiveFailures = 0; // streaming resumed — the ladder resets; the next outage's
        lastRebuildMono = Long.MIN_VALUE; // first rebuild restarts the budget clock
        rebuildsConnected = 0;
        streamDown = false;
        downReason = null;
    }

    /** The first signal dates the death; a second announcement of the same death changes nothing
     * (playbook §3.1: the first {@code onServerError} is a death, a bare DISCONNECTED is a death). */
    void latchDeath(Instant at, ObjectNode detail) {
        if (deadAt == null) {
            deadAt = at;
            deadDetail = detail;
        }
    }

    /** When the latched death was first signalled, or null when none is latched. */
    @Nullable Instant deadAt() {
        return deadAt;
    }

    /** The latched death's detail, or null when none is latched. */
    @Nullable ObjectNode deadDetail() {
        return deadDetail;
    }

    /** Latches a paced-out verdict's rebuild until a rebuild runs. The first unanswered ask keeps its place.
     * @return the ask already owed, which answers this one too, or null when this one was latched */
    @Nullable PendingRebuild owe(EventType reason, Instant occurredAt, @Nullable String epic,
            @Nullable ObjectNode detail) {
        if (pendingRebuild == null) {
            pendingRebuild = new PendingRebuild(reason, occurredAt, epic, detail);
            return null;
        }
        return pendingRebuild;
    }

    /** The owed verdict's rebuild, or null when none is owed. */
    @Nullable PendingRebuild pending() {
        return pendingRebuild;
    }

    /** Why to rebuild again while the last rebuild left no connection, or null while one is up. */
    @Nullable EventType downReason() {
        return streamDown ? downReason : null;
    }

    record PendingRebuild(EventType reason, Instant occurredAt, @Nullable String epic,
            @Nullable ObjectNode detail) { }
}
