package dev.amfshr.tradebench.marketdata.belt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** Anchors the ruled numbers other tests derive from, so a drift is caught here, not there. */
class BeltTuningTest {

    @Test
    void theRecoveryBudgetIsTheRuledTenMinutes() {
        // a clock, not a count: rung cadence is detector-driven
        assertEquals(Duration.ofMinutes(10), BeltTuning.playbook().giveUpAfter());
    }

    @Test
    void withGiveUpAfterChangesOnlyTheBudget() {
        BeltTuning tuned = BeltTuning.playbook().withGiveUpAfter(Duration.ofDays(1));

        assertEquals(Duration.ofDays(1), tuned.giveUpAfter());
        assertEquals(BeltTuning.playbook(), tuned.withGiveUpAfter(Duration.ofMinutes(10)),
                "a round trip is the identity — every other field is carried");
    }

    @Test
    void ceilingAndStrikeCountAreThePlaybookNumbers() {
        // Engineering playbook §8: ten consecutive failures exhaust the ladder; three strikes judge
        // a subscription. SupervisorTest reads these at run time, so they are pinned here.
        assertEquals(10, BeltTuning.playbook().maxConsecutiveFailures());
        assertEquals(3, BeltTuning.playbook().subscriptionStrikes());
    }

    @Test
    void watchdogScheduleIsNinetyTwoTenAndTwoResubscribes() {
        // Playbook §8 / chapters 8 and 10: remedies at T+90s and T+210s, rebuild at T+450s.
        BeltTuning playbook = BeltTuning.playbook();
        assertEquals(Duration.ofSeconds(90), playbook.tickSilent());
        assertEquals(Duration.ofSeconds(210), playbook.barSilentWhileTicksFlow());
        assertEquals(Duration.ofSeconds(60), playbook.watchdogGraceBase());
        assertEquals(2, playbook.watchdogMaxResubscribes());
        assertEquals(Duration.ofHours(12), playbook.standDownTeach(), "the stand-down is bounded");
    }
}
