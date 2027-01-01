package dev.amfshr.tradebench.marketdata.belt;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feeds the {@link StalenessWatchdog} it owns from the buffers' {@link MarketFreshness}: a watched market's tick and
 * sealed bar only when they advance, so a repeated last-seen never heals a silence, and its deal flag only once an
 * update has followed the market's last re-ask. It returns the watchdog's remedies; acting on them is its caller's.
 *
 * <p>Threads: the boot thread watches the boot's markets before the sweep thread starts; from then on only the sweep
 * thread uses it.
 */
final class WatchdogFeed {

    private final StalenessWatchdog watchdog;
    private final MarketFreshness freshness;
    private final Set<String> watched = new HashSet<>();
    private final Map<String, Long> lastFedTick = new HashMap<>();
    private final Map<String, Long> lastFedBar = new HashMap<>();
    // When each market's pair was last re-asked for: a remembered flag older than that is the old
    // subscription's and is not fed back (D29 (1)).
    private final Map<String, Long> flagClearedAtUpdate = new HashMap<>();

    WatchdogFeed(Tuning tuning, Duration sweepInterval, MarketFreshness freshness) {
        this.watchdog = new StalenessWatchdog(tuning, sweepInterval);
        this.freshness = freshness;
    }

    /** Starts watching {@code epic} at {@code now}, judged from now. */
    void watch(String epic, long now) {
        watched.add(epic);
        watchdog.track(epic, now);
        // only an advance from here feeds the watchdog: a market back on the key, or out of quarantine, is judged from
        // now — never by its last tick before it left, which the buffers still hold (E10-T4)
        lastFedTick.put(epic, freshness.lastTickMono(epic));
        lastFedBar.put(epic, freshness.lastBarMono(epic));
    }

    /** Stop watching a market (e.g. once it is quarantined — slice C step 2b). */
    void forget(String epic) {
        watched.remove(epic);
        watchdog.forget(epic);
        lastFedTick.remove(epic);
        lastFedBar.remove(epic);
        flagClearedAtUpdate.remove(epic);
    }

    /** The markets being watched, as a read-only view. */
    Set<String> watched() {
        return Collections.unmodifiableSet(watched);
    }

    /** A market's pair is being re-asked for: its remembered flag belongs to the old subscription. */
    void reasking(String epic) {
        reasking(epic, freshness.updates(epic)); // before the resubscribe goes out
    }

    /** @param updatesBefore the market's update count before its new subscription went out */
    private void reasking(String epic, long updatesBefore) {
        watchdog.clearDealFlag(epic);
        flagClearedAtUpdate.put(epic, updatesBefore);
    }

    /** Each watched market's update count now: the mark a re-ask about to go out is measured from. */
    Map<String, Long> updatesNow() {
        Map<String, Long> updatesBefore = new HashMap<>();
        for (String survivor : watched) {
            updatesBefore.put(survivor, freshness.updates(survivor));
        }
        return updatesBefore;
    }

    /** Every watched market was re-asked for, each from its count in {@code updatesBefore}, or zero if it has none. */
    void reaskFrom(Map<String, Long> updatesBefore) {
        for (String survivor : watched) {
            reasking(survivor, updatesBefore.getOrDefault(survivor, 0L));
        }
    }

    /** The connection's state, for the watchdog: down means no verdicts, streaming again means fresh windows. */
    void onConnection(boolean streaming, long now) {
        watchdog.onConnection(streaming, now);
    }

    /** Samples each watched market's freshness, feeds the watchdog what changed, and returns its remedies for this
     * round. */
    List<StalenessWatchdog.Remedy> remedies(long now, long wallMillis) {
        for (String epic : watched) {
            long tick = freshness.lastTickMono(epic);
            if (tick != Long.MIN_VALUE && tick != lastFedTick.get(epic)) {
                watchdog.onTick(epic, tick); // only on advance — a replayed last-seen must not heal
                lastFedTick.put(epic, tick);
            }
            long bar = freshness.lastBarMono(epic);
            if (bar != Long.MIN_VALUE && bar != lastFedBar.get(epic)) {
                watchdog.onSealedBar(epic, bar);
                lastFedBar.put(epic, bar);
            }
            String flag = freshness.dealFlag(epic);
            Long cleared = flagClearedAtUpdate.get(epic);
            if (flag != null && (cleared == null || freshness.updates(epic) > cleared)) {
                // the flag rides the update: only one after the re-ask teaches — its snapshot does (E1-T15);
                // counted from before the new subscription went out, so a snapshot cannot be mistaken for an
                // old update, whatever the clock reads; a dead item sends nothing, so stays untaught
                watchdog.onDealFlag(epic, flag, now);
            }
        }
        return watchdog.evaluate(now, wallMillis);
    }
}
