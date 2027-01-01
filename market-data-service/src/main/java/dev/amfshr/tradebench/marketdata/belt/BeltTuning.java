package dev.amfshr.tradebench.marketdata.belt;

import java.time.Duration;

/**
 * Every load-bearing resilience number (playbook §8) in one place. These are policy
 * constants proven against live incidents, not machine config — code defaults are
 * deliberate; env overrides arrive only if we ever actually tune.
 * {@code giveUpAfter} bounds a whole recovery: rung cadence is
 * detector-driven, so the budget is a clock, not a count.
 */
public record BeltTuning(
        Duration tickSilent,
        Duration barSilentWhileTicksFlow,
        Duration willRetryRebuild,
        Duration tryingRecoveryRebuild,
        Duration watchdogGraceBase,
        Duration watchdogGraceCap,
        /** The session ladder's own cap: how long a session that answers "streaming" and sends
         * nothing is left alone between rebuilds — one login per cap at the limit, a recovery that
         * needs a rebuild caught within it. */
        Duration sessionGraceCap,
        int watchdogMaxResubscribes,
        Duration backoffBase,
        Duration backoffCap,
        Duration rebuildFloor,
        int maxConsecutiveFailures,
        Duration giveUpAfter,
        int subscriptionStrikes,
        Duration subscribeConfirmWindow,
        Duration hostSleepSkew,
        Duration processFreezeJump,
        /** How long a market may read CLOSED/SUSPEND before one teaching resubscribe re-learns its
         * flag — the bound on the watchdog's stand-down. */
        Duration standDownTeach,
        /** A quarantined market's first retry, doubling each time it is quarantined again — a rejection that was IG's
         * passing word recovers on its own. */
        Duration readmitAfter,
        /** The retry's cap: a genuinely bad epic costs one rejected request a day. */
        Duration readmitCap) {

    public BeltTuning {
        if (willRetryRebuild.compareTo(tryingRecoveryRebuild) > 0) {
            throw new IllegalArgumentException(
                    "invariant will_retry <= trying_recovery violated (§3.3): abandoned"
                            + " recovery must escalate no later than in-progress recovery");
        }
    }

    public static BeltTuning playbook() {
        return new BeltTuning(
                Duration.ofSeconds(90),
                Duration.ofSeconds(210),
                Duration.ofSeconds(120),
                Duration.ofSeconds(300),
                Duration.ofSeconds(60),
                Duration.ofMinutes(30),
                Duration.ofMinutes(10),
                2,
                Duration.ofSeconds(1),
                Duration.ofSeconds(60),
                Duration.ofSeconds(5),
                10,
                Duration.ofMinutes(10),
                3,
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                Duration.ofHours(12),
                Duration.ofHours(1),
                Duration.ofHours(24));
    }

    /** The same policy with a different recovery budget — lets a test pin the rebuild ceiling
     * (or the budget) in isolation. */
    public BeltTuning withGiveUpAfter(Duration giveUpAfter) {
        return new BeltTuning(tickSilent, barSilentWhileTicksFlow, willRetryRebuild,
                tryingRecoveryRebuild, watchdogGraceBase, watchdogGraceCap, sessionGraceCap,
                watchdogMaxResubscribes, backoffBase, backoffCap, rebuildFloor,
                maxConsecutiveFailures, giveUpAfter, subscriptionStrikes, subscribeConfirmWindow,
                hostSleepSkew, processFreezeJump, standDownTeach, readmitAfter, readmitCap);
    }
}
