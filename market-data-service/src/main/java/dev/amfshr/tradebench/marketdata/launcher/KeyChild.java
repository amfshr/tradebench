package dev.amfshr.tradebench.marketdata.launcher;

import java.time.Duration;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyState;

/**
 * One key's child as the launcher keeps it: its process, its crash back-off, its park and the old child it may wait on.
 * Times are the launcher's monotonic nanos. It never logs. Not thread-safe: used only under the launcher's lock.
 */
final class KeyChild {

    static final Duration BACKOFF_BASE = Duration.ofSeconds(5);
    static final Duration BACKOFF_CAP = Duration.ofMinutes(5);
    static final Duration HEALTHY = Duration.ofMinutes(10);
    static final Duration PARKED_RETRY = Duration.ofHours(24);

    KeyAssignment assignment;
    @Nullable ChildProcess process;
    long startedAt;
    int crashes;
    long restartAt;
    boolean stoppedCleanly;
    // a restart-level change: the old child, still letting go of the key's lock, and when it is killed if it has not
    @Nullable ChildProcess predecessor;
    long predecessorDeadline;
    // what it was started with — its streams and its key file's entries — compared, never logged
    @Nullable String startedOn;
    // refused (EXIT_REFUSED): parked on what it was started with — started again once either changes, or a day on
    @Nullable String parkedOn;
    long parkedAt;

    KeyChild(KeyAssignment assignment) {
        this.assignment = assignment;
    }

    /** A crash at {@code now}: the wait before its restart, taken from the crashes before this one — the count reset
     * first if the child ran {@link #HEALTHY} — then this crash counted. */
    Duration crashed(long now) {
        if (now - startedAt >= HEALTHY.toNanos()) {
            crashes = 0; // it ran well: this crash starts the ladder afresh
        }
        Duration wait = backoff(crashes);
        crashes++;
        restartAt = now + wait.toNanos();
        return wait;
    }

    /** True once a crashed child's back-off has passed; never for a child that stopped cleanly. */
    boolean isRestartDue(long now) {
        return !stoppedCleanly && now - restartAt >= 0;
    }

    void park(long now) {
        // what was refused is what it was started with: a fix made while it ran is a change, seen at once
        parkedOn = startedOn == null ? "" : startedOn;
        parkedAt = now;
    }

    /** No longer parked, its back-off ladder started afresh. */
    void unpark() {
        parkedOn = null;
        crashes = 0;
    }

    boolean isParkRetryDue(long now) {
        return now - parkedAt >= PARKED_RETRY.toNanos();
    }

    /** True if parked and {@code fingerprint} — what it would be started with now, null while its file is refused — is
     * known and differs from what it was parked on. */
    boolean isParkedOnOtherThan(@Nullable String fingerprint) {
        return parkedOn != null && fingerprint != null && !parkedOn.equals(fingerprint);
    }

    /** Where it stands; {@code refused} is whether its key file is refused now. */
    KeyState state(boolean refused) {
        return process != null ? KeyState.RUNNING
                : predecessor != null ? KeyState.STOPPING
                : refused ? KeyState.REFUSED
                : parkedOn != null ? KeyState.PARKED
                : stoppedCleanly ? KeyState.STOPPED
                : KeyState.BACKING_OFF;
    }

    static Duration backoff(int crashes) {
        Duration wait = BACKOFF_BASE.multipliedBy(1L << Math.min(crashes, 30));
        return wait.compareTo(BACKOFF_CAP) > 0 ? BACKOFF_CAP : wait;
    }

    /** What a start depended on — its streams and its key file's entries — compared, never logged. */
    static String fingerprint(KeyAssignment key, Map<String, String> credentials) {
        return key.hashCode() + ":" + credentials.hashCode();
    }
}
