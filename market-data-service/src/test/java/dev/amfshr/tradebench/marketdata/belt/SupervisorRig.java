package dev.amfshr.tradebench.marketdata.belt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.streams.CapturedMarkets;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;

/** A {@link Supervisor} on fakes, driven one sweep at a time: the belt's parts are tested through it, their only
 * caller. Jitter is 1.0, so every backoff delay is exact. */
final class SupervisorRig {

    static final String STREAMING = "CONNECTED:WS-STREAMING";
    static final String WILL_RETRY = "DISCONNECTED:WILL-RETRY";
    static final String DISCONNECTED = "DISCONNECTED";
    static final String DAX = "IX.D.DAX.DAILY.IP";
    static final String NASDAQ = "IX.D.NASDAQ.CASH.IP";

    final FakeClock clock = new FakeClock(Instant.parse("2026-09-28T09:00:00Z"));
    final RecordingEventLog events = new RecordingEventLog();
    final List<String> log = new ArrayList<>();
    final FakeStream stream = new FakeStream();
    final FakeFreshness freshness = new FakeFreshness();
    final CapturedMarkets markets = new CapturedMarkets(List.of(DAX, NASDAQ));
    int giveUps;
    final Supervisor supervisor;

    SupervisorRig() {
        this(BeltTuning.playbook());
    }

    SupervisorRig(BeltTuning tuning) {
        supervisor = new Supervisor(clock, tuning, () -> 1.0, new BestEffortEventLog(events, log::add), log::add,
                stream, freshness, () -> giveUps++, Sleeper.SYSTEM, Duration.ofSeconds(1), markets);
    }

    void status(String status) {
        supervisor.onStatusChange(stream.generation, status);
    }

    void advance(Duration by) {
        clock.advance(by);
    }

    void sweep() {
        supervisor.sweep();
    }

    void advanceAndSweep(Duration by) {
        clock.advance(by);
        supervisor.sweep();
    }

    /** Sweeps every five seconds, under the watchdog's freeze threshold, until {@code total} has passed. */
    void sweepEveryFiveSecondsFor(Duration total) {
        for (long elapsed = 0; elapsed < total.toSeconds(); elapsed += 5) {
            advanceAndSweep(Duration.ofSeconds(5));
        }
    }

    /** NASDAQ confirmed on both legs, so DAX's rejections have a healthy witness and end in a quarantine. */
    void witnessNasdaq() {
        supervisor.watch(DAX);
        supervisor.watch(NASDAQ);
        status(STREAMING);
        sweep();
        supervisor.onSubscribed(stream.generation, NASDAQ, WitnessQuarantine.Kind.PRICE);
        supervisor.onSubscribed(stream.generation, NASDAQ, WitnessQuarantine.Kind.CHART);
    }

    /** Rejects a market's pair, each rejection stamped after the attempt it answers, up to the strike ceiling. */
    void failToTheStrikeCeiling(String epic) {
        for (int strike = 0; strike < BeltTuning.playbook().subscriptionStrikes(); strike++) {
            clock.advance(Duration.ofMillis(1));
            supervisor.onSubscriptionError(stream.generation, epic, WitnessQuarantine.Kind.PRICE, 40, "rejected");
            supervisor.sweep();
        }
    }

    Instant wallAt(long monotonicNanos) {
        return Instant.parse("2026-09-28T09:00:00Z").plusNanos(monotonicNanos);
    }

    List<ServiceEvent> ofType(EventType type) {
        return events.ofType(type);
    }

    int count(EventType type) {
        return ofType(type).size();
    }

    ServiceEvent single(EventType type) {
        List<ServiceEvent> matches = ofType(type);
        assertEquals(1, matches.size(), "expected exactly one " + type + ": " + matches);
        return matches.getFirst();
    }

    static final class FakeStream implements StreamControl {
        int rebuilds;
        int generation;
        boolean failed; // rebuild() reports that no connection came up
        boolean removeRefused;
        final List<String> resubscribed = new ArrayList<>();
        final List<String> changed = new ArrayList<>();

        @Override
        public Outcome rebuild() {
            rebuilds++;
            generation++;
            return failed ? Outcome.FAILED : Outcome.CONNECTED;
        }

        @Override
        public int generation() {
            return generation;
        }

        @Override
        public void resubscribe(String epic) {
            resubscribed.add(epic);
        }

        @Override
        public boolean quarantine(String epic) {
            changed.add("quarantine " + epic);
            return true;
        }

        @Override
        public void release(String epic) {
            changed.add("release " + epic);
        }

        @Override
        public void add(String epic) {
            changed.add("add " + epic);
        }

        @Override
        public boolean remove(String epic) {
            changed.add("remove " + epic);
            return !removeRefused;
        }
    }

    static final class FakeFreshness implements MarketFreshness {
        final Map<String, Long> tick = new HashMap<>();
        final Map<String, Long> updates = new HashMap<>();
        final Map<String, String> flag = new HashMap<>();

        @Override
        public long lastTickMono(String epic) {
            return tick.getOrDefault(epic, Long.MIN_VALUE);
        }

        @Override
        public long updates(String epic) {
            return updates.getOrDefault(epic, 0L);
        }

        @Override
        public long lastBarMono(String epic) {
            return Long.MIN_VALUE;
        }

        @Override
        public @Nullable String dealFlag(String epic) {
            return flag.get(epic);
        }
    }
}
