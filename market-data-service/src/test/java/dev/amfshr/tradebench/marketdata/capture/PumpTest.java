package dev.amfshr.tradebench.marketdata.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;
import dev.amfshr.tradebench.marketdata.testutil.FakeSleeper;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.ig.stream.Ohlc;
import dev.amfshr.tradebench.ig.stream.SealedBarUpdate;
import dev.amfshr.tradebench.ig.stream.TickUpdate;
import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.EventCategory;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.events.Severity;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.events.EventLog;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;
import dev.amfshr.tradebench.marketdata.belt.BackoffPolicy;
import dev.amfshr.tradebench.marketdata.belt.Tuning;

class PumpTest {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final Sleeper NO_SLEEP = duration -> {
    };
    /** jitter = 1.0: the playbook ladder exactly — 1s base doubling under a 5s floor, 60s cap. */
    private static final BackoffPolicy BACKOFF = new BackoffPolicy(Tuning.playbook(), () -> 1.0);
    private static final Consumer<String> LOG_NOWHERE = message -> {
    };
    private static final Consumer<RuntimeException> NO_DEATH = cause -> {
    };

    /** As the assembly wires it: the pump's log is best-effort by type (E1-T10 #26). */
    private static BestEffortEventLog bestEffort(EventLog delegate) {
        return new BestEffortEventLog(delegate, LOG_NOWHERE);
    }

    private static class RecordingSink implements CaptureStore {
        final List<String> order = new ArrayList<>();
        int flushes;
        int recoveries;

        @Override
        public void write(Bar1m bar) {
            order.add("bar@" + bar.startUtc().getEpochSecond());
        }

        @Override
        public void write(Tick tick) {
            order.add("tick@" + tick.timestamp().getEpochSecond());
        }

        @Override
        public void flush() {
            flushes++;
        }

        @Override
        public boolean recover() {
            recoveries++;
            return false; // holds nothing, so proves nothing
        }

        @Override
        public void close() {
        }
    }


    private static final class FakeGapStore implements GapStore {
        final List<GapDetector.Gap> gaps = new ArrayList<>();

        @Override
        public void record(GapDetector.Gap gap) {
            gaps.add(gap);
        }
    }

    private static TickUpdate tick(long second) {
        return new TickUpdate(DAX, Instant.ofEpochSecond(second), BigDecimal.ONE,
                BigDecimal.TWO, "DEAL");
    }

    private static SealedBarUpdate bar(long second) {
        return new SealedBarUpdate(DAX, Instant.ofEpochSecond(second),
                new Ohlc(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE),
                new Ohlc(BigDecimal.TWO, BigDecimal.TWO, BigDecimal.TWO, BigDecimal.TWO),
                null);
    }

    @Test
    void drainsBarsFirstThenTicksAndRoutesStateChangesToTheEventLog() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingSink sink = new RecordingSink();
        FakeGapStore gaps = new FakeGapStore();
        RecordingEventLog events = new RecordingEventLog();
        queues.onTick(tick(10));   // null -> DEAL is a transition: one state change
        queues.onTick(tick(11));   // still DEAL: no new state change
        queues.onSealedBar(bar(60));
        Pump pump = new Pump(queues, sink, new GapDetector(), gaps, bestEffort(events), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);

        int worked = pump.drainOnce();

        assertEquals(List.of("bar@60", "tick@10", "tick@11"), sink.order,
                "the sink carries market data only (decision #1) — no state row");
        assertEquals(1, events.written.size(), "the DLG_FLAG transition becomes one event");
        ServiceEvent stateEvent = events.written.get(0);
        assertEquals(EventType.MARKET_STATE_CHANGE, stateEvent.type());
        // Pin the catalogue pairing (D25) — the only place it is now anchored.
        assertEquals(EventCategory.DATA_LIVENESS, stateEvent.category());
        assertEquals(Severity.INFO, stateEvent.severity());
        assertEquals("DEAL", stateEvent.detail().get("dealFlag").asText());
        assertEquals(4, worked, "bar + state + two ticks were all drained");
        assertEquals(3, pump.writtenCount(),
                "writtenCount is sink writes — observability events are not sink writes");
    }

    // --- malformed updates become events (E10-T1, B32) ------------------------------------------

    private static final String FTSE = "IX.D.FTSE.DAILY.IP";
    private static final String SIXTY_FOUR = "0123456789".repeat(6) + "abcd";

    private Pump malformedPump(Buffers queues, RecordingEventLog events, FakeClock clock) {
        return new Pump(queues, new RecordingSink(), new GapDetector(), new FakeGapStore(), bestEffort(events), NO_SLEEP,
                clock, BACKOFF, LOG_NOWHERE, NO_DEATH);
    }

    @Test
    void aMalformedUpdateBecomesOneEventNamingItsSubscriptionNeverTheItem() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingEventLog events = new RecordingEventLog();
        FakeClock clock = new FakeClock(Instant.parse("2026-11-25T14:30:00Z"));
        Map<String, @Nullable String> fields = new LinkedHashMap<>();
        fields.put("TIMESTAMP", "garbage");
        fields.put("BIDPRICE1", null);
        queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, fields);

        int worked = malformedPump(queues, events, clock).drainOnce();

        assertEquals(1, worked);
        assertEquals(1, events.written.size());
        ServiceEvent event = events.written.getFirst();
        assertEquals(EventType.MALFORMED_UPDATE, event.type());
        assertEquals(Severity.WARN, event.severity());
        assertEquals(DAX, event.epic());
        assertEquals(Instant.parse("2026-11-25T14:30:00Z"), event.eventTimeUtc(), "when the pump met it: the update's own stamp may be the broken part");
        assertEquals("{\"subscription\":\"PRICE\",\"fields\":{\"TIMESTAMP\":\"garbage\",\"BIDPRICE1\":null}}",
                event.detail().toString(), "the account id in the item never reaches the row (G1)");
    }

    @Test
    void aChartUpdatesSubscriptionIsChart() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingEventLog events = new RecordingEventLog();
        queues.onMalformed(DAX, "CHART:" + DAX + ":1MINUTE", Map.of("UTM", "1"));

        malformedPump(queues, events, new FakeClock()).drainOnce();

        assertEquals("CHART", events.written.getFirst().detail().get("subscription").asText());
    }

    @Test
    void aFieldValueIsKeptToSixtyFourCharactersAndACutOneSaysSo() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingEventLog events = new RecordingEventLog();
        queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, Map.of("TIMESTAMP", SIXTY_FOUR));
        queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, Map.of("TIMESTAMP", SIXTY_FOUR + "e"));

        malformedPump(queues, events, new FakeClock()).drainOnce();

        JsonNode exactly = events.written.get(0).detail();
        assertEquals(SIXTY_FOUR, exactly.get("fields").get("TIMESTAMP").asText(), "exactly at the bound: whole");
        assertFalse(exactly.has("truncated"));
        JsonNode onePast = events.written.get(1).detail();
        assertEquals(SIXTY_FOUR, onePast.get("fields").get("TIMESTAMP").asText(), "one past: cut to the bound");
        assertTrue(onePast.get("truncated").asBoolean());
    }

    @Test
    void aMarketsHundredthMalformedEventOfTheDaySaysItIsTheLastAndTheRestAreOnlyCounted() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingEventLog events = new RecordingEventLog();
        FakeClock clock = new FakeClock(Instant.parse("2026-11-25T00:00:00Z"));
        Pump pump = malformedPump(queues, events, clock);
        for (int i = 0; i < 101; i++) {
            queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, Map.of("TIMESTAMP", String.valueOf(i)));
        }
        queues.onMalformed(FTSE, "PRICE:AB12CE:" + FTSE, Map.of("TIMESTAMP", "x"));

        pump.drainOnce();

        List<ServiceEvent> dax = events.written.stream().filter(e -> DAX.equals(e.epic())).toList();
        assertEquals(100, dax.size(), "a hundred a market a day");
        assertTrue(dax.get(99).detail().get("capReached").asBoolean(), "the hundredth says the rest go quiet");
        assertFalse(dax.get(98).detail().has("capReached"));
        assertEquals("99", dax.get(99).detail().get("fields").get("TIMESTAMP").asText());
        assertEquals(1, events.written.stream().filter(e -> FTSE.equals(e.epic())).count(), "another market's day is its own");
        assertEquals(102, queues.malformedUpdates(), "the counter saw every one");
    }

    @Test
    void theCapStartsAgainAtTheNextUtcMidnight() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingEventLog events = new RecordingEventLog();
        FakeClock clock = new FakeClock(Instant.parse("2026-11-25T23:59:59Z"));
        Pump pump = malformedPump(queues, events, clock);
        for (int i = 0; i < 101; i++) {
            queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, Map.of("TIMESTAMP", "late"));
        }
        pump.drainOnce();

        clock.advanceWallOnly(Duration.ofSeconds(1));
        queues.onMalformed(DAX, "PRICE:AB12CE:" + DAX, Map.of("TIMESTAMP", "midnight"));
        pump.drainOnce();

        assertEquals(101, events.written.size(), "a hundred on the 25th, and the 26th's first");
        assertEquals("midnight", events.written.getLast().detail().get("fields").get("TIMESTAMP").asText());
    }

    @Test
    void aSealedBarRevealingAGapRecordsItAndEmitsABarGapEvent() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingSink sink = new RecordingSink();
        FakeGapStore gaps = new FakeGapStore();
        RecordingEventLog events = new RecordingEventLog();
        queues.onSealedBar(bar(0));     // minute 0 seeds the watermark
        queues.onSealedBar(bar(180));   // minute 3 -> minutes 1 and 2 are missing
        Pump pump = new Pump(queues, sink, new GapDetector(), gaps, bestEffort(events), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);

        pump.drainOnce();

        assertEquals(1, gaps.gaps.size(), "the hole is recorded once");
        GapDetector.Gap gap = gaps.gaps.get(0);
        assertEquals(DAX, gap.epic());
        assertEquals(2, gap.missingMinutes());
        assertEquals(Instant.ofEpochSecond(60), gap.gapFromUtc());
        assertEquals(Instant.ofEpochSecond(120), gap.gapToUtc());
        assertEquals(1, events.written.size(), "and is announced as one bar_gap event");
        ServiceEvent event = events.written.get(0);
        assertEquals(EventType.BAR_GAP, event.type());
        assertEquals(DAX, event.epic());
        assertEquals(2, event.detail().get("missingMinutes").asInt());
    }

    @Test
    void aFailingObservabilityWriteNeitherStopsThePumpNorStallsTheProductPlane() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingSink sink = new RecordingSink();
        queues.onSealedBar(bar(0));
        queues.onSealedBar(bar(180));   // reveals a gap -> gaps.record is attempted and fails
        GapStore boom = gap -> {
            throw new RuntimeException("bar_gaps insert failed");
        };
        Pump pump = new Pump(queues, sink, new GapDetector(), boom, bestEffort(new RecordingEventLog()), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);
        pump.stop();

        pump.run();

        assertNull(pump.failure(),
                "a derived-observability write must never halt capture (ruled 2026-10-03)");
        assertEquals(1, pump.gapWriteFailures(),
                "but the failure is counted — loud, not silent");
        assertEquals(List.of("bar@0", "bar@180"), sink.order,
                "both bars persisted — the product plane never stalled on a breadcrumb");
    }

    @Test
    void aFailingEventWriteOnAStateChangeDoesNotHaltCapture() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingSink sink = new RecordingSink();
        queues.onTick(tick(10));     // null -> DEAL: a state change whose event write will fail
        queues.onSealedBar(bar(60)); // a seed bar -> no gap, so only the state path writes an event
        EventLog boom = event -> {
            throw new RuntimeException("service_events insert failed");
        };
        BestEffortEventLog events = bestEffort(boom);
        Pump pump = new Pump(queues, sink, new GapDetector(), new FakeGapStore(), events, NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);
        pump.stop();

        pump.run();

        assertNull(pump.failure(),
                "a failing market_state_change write must not halt capture (ruled 2026-10-03)");
        assertEquals(1, events.failures(),
                "the state-event failure is counted — loud, not silent");
        assertEquals(List.of("bar@60", "tick@10"), sink.order,
                "the bar and tick still persisted — the product plane never stalled");
    }

    @Test
    void idleCycleFlushesTheSink() throws InterruptedException {
        RecordingSink sink = new RecordingSink();
        Pump pump = new Pump(new Buffers(10, () -> 0L), sink, new GapDetector(), new FakeGapStore(),
                bestEffort(new RecordingEventLog()), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);

        pump.cycle();

        assertEquals(1, sink.flushes, "idle moments flush buffered writes to disk");
    }

    @Test
    void stoppedRunStillDrainsTheTail() {
        Buffers queues = new Buffers(10, () -> 0L);
        RecordingSink sink = new RecordingSink();
        queues.onSealedBar(bar(60));
        Pump pump = new Pump(queues, sink, new GapDetector(), new FakeGapStore(),
                bestEffort(new RecordingEventLog()), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, NO_DEATH);
        pump.stop();

        pump.run();

        assertEquals(List.of("bar@60"), sink.order,
                "the day's last minute must survive shutdown");
        assertEquals(1, sink.flushes);
    }

    @Test
    void sinkFailureStopsThePumpKeepsTheBarAndKeepsTheCause() {
        Buffers queues = new Buffers(10, () -> 0L);
        queues.onSealedBar(bar(60));
        UncheckedIOException boom = new UncheckedIOException("disk full",
                new java.io.IOException("disk full"));
        var failingSink = new RecordingSink() {
            int barAttempts;

            @Override
            public void write(Bar1m bar) {
                barAttempts++;
                throw boom;
            }
        };
        List<RuntimeException> deaths = new ArrayList<>();
        Pump pump = new Pump(queues, failingSink, new GapDetector(), new FakeGapStore(),
                bestEffort(new RecordingEventLog()), NO_SLEEP, new FakeClock(), BACKOFF, LOG_NOWHERE, deaths::add);

        pump.run();

        assertSame(boom, pump.failure(), "the cause survives for the runner to report");
        assertEquals(List.of(boom), deaths, "onDeath fires at once — not a heartbeat later");
        assertEquals(1, failingSink.barAttempts,
                "no re-drain into a broken sink — it would mask the original failure");
        assertNotNull(queues.peekBarNow(),
                "ack-after-apply: the unwritten bar stays queued, not silently lost");
    }

    // --- E1-T9: hold-and-retry -----------------------------------------------------------------

    private static PersistenceException retryable(String what) {
        return new PersistenceException(what, new SQLException(what, "08006"));
    }

    private static PersistenceException terminal(String what) {
        return new PersistenceException(what, new SQLException(what, "23505"));
    }



    /** A sink whose next writes/flushes fail as armed, in order, and whose recover() may refuse. */
    private static final class FlakySink extends RecordingSink {
        final Deque<RuntimeException> armed = new ArrayDeque<>();
        final List<Long> recoverCalledAtSeconds = new ArrayList<>();
        int recoverRefusals;
        @Nullable RuntimeException recoverFailure; // thrown by the next recover(), once
        boolean recoverLands; // when true, recover() reports that it landed held writes
        @Nullable Tick held; // a tick taken but not landed — re-sent by recover(), as PostgresStore does (E1-T10 #28)
        private final FakeClock clock;

        FlakySink(FakeClock clock) {
            this.clock = clock;
        }

        private void failIfArmed() {
            RuntimeException next = armed.poll();
            if (next != null) {
                throw next;
            }
        }

        @Override
        public void write(Bar1m bar) {
            failIfArmed();
            super.write(bar);
        }

        @Override
        public void write(Tick tick) {
            try {
                failIfArmed();
            } catch (RuntimeException e) {
                held = tick; // the store took it: the pump never sees this tick again
                throw e;
            }
            super.write(tick);
        }

        @Override
        public void flush() {
            failIfArmed();
            super.flush();
        }

        @Override
        public boolean recover() {
            recoverCalledAtSeconds.add(clock.seconds());
            super.recover();
            if (recoverFailure != null) {
                RuntimeException once = recoverFailure;
                recoverFailure = null;
                throw once;
            }
            if (recoverRefusals-- > 0) {
                throw retryable("still down");
            }
            if (held != null) {
                super.write(held);
                held = null;
                return true; // the held batch landed — the recovery is its own proof
            }
            return recoverLands;
        }
    }

    private record Rig(Buffers queues, FlakySink sink, RecordingEventLog events, FakeClock clock,
            FakeSleeper sleeper, List<String> log, List<RuntimeException> deaths, Pump pump) {
    }

    private static Rig rig(int tickCapacity) {
        FakeClock clock = new FakeClock();
        FakeSleeper sleeper = new FakeSleeper(clock);
        Buffers queues = new Buffers(tickCapacity, clock::monotonicNanos);
        FlakySink sink = new FlakySink(clock);
        RecordingEventLog events = new RecordingEventLog();
        List<String> log = new ArrayList<>();
        List<RuntimeException> deaths = new ArrayList<>();
        Pump pump = new Pump(queues, sink, new GapDetector(), new FakeGapStore(), bestEffort(events), sleeper,
                clock, BACKOFF, log::add, deaths::add);
        return new Rig(queues, sink, events, clock, sleeper, log, deaths, pump);
    }

    @Test
    void aRetryableSinkFailureHoldsThenRecoversAndTheBarLandsExactlyOnce() throws InterruptedException {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));

        r.pump().cycle(); // the write fails → hold → one wait → recover
        r.pump().cycle(); // the bar is re-drained into the recovered sink

        assertEquals(List.of("bar@60"), r.sink().order, "held, then written once — never lost, never doubled");
        assertEquals(List.of(5L), r.sink().recoverCalledAtSeconds, "the first retry waits the 5s floor");
        assertEquals(1, r.pump().sinkFailures());
        assertTrue(r.deaths().isEmpty(), "a blip is not a death");
        ServiceEvent event = r.events().written.get(0);
        assertEquals(EventType.SINK_FAILURE, event.type());
        assertEquals(Instant.parse("2026-09-28T09:00:00Z"), event.eventTimeUtc(),
                "the episode is dated from its first failure, not its recovery");
        assertEquals(5_000, event.detail().get("outageMs").asLong());
        assertEquals(1, event.detail().get("attempts").asInt());
        assertEquals(0, event.detail().get("ticksShed").asLong());
        assertEquals(1, event.detail().get("queuedAtRecovery").asInt(), "the bar, still queued");
        assertTrue(event.detail().get("cause").asText().contains("bar write failed"));
        assertTrue(r.log().get(0).contains("holding 1 queued write"), r.log().get(0));
        assertEquals(Severity.WARN, LogLine.severityOf(r.log().get(0)), "a held outage is a warning (E1-T16)");
    }

    @Test
    void recoveryAttemptsAreBackoffPacedFromTheFloor() throws InterruptedException {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        r.sink().recoverRefusals = 3; // the database stays down through three retries

        r.pump().cycle(); // the hold: four attempts, the fourth recovers
        r.pump().cycle(); // the bar lands — the episode is proven over and recorded

        assertEquals(List.of(5L, 10L, 15L, 23L), r.sink().recoverCalledAtSeconds,
                "playbook §8 backoff: 1s base doubling under a 5s floor — 5, 5, 5, then 8");
        ServiceEvent episode = r.events().ofType(EventType.SINK_FAILURE).get(0);
        assertEquals(4, episode.detail().get("attempts").asInt());
        assertEquals(23_000, episode.detail().get("outageMs").asLong());
        assertEquals(1, r.pump().sinkFailures(), "one episode, however many retries");
    }

    @Test
    void aTerminalSinkFailureStopsThePumpAtOnceAndReportsTheDeath() {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        PersistenceException boom = terminal("unique violation");
        r.sink().armed.add(boom);

        r.pump().run();

        assertSame(boom, r.pump().failure());
        assertEquals(List.of(boom), r.deaths(), "the runner hears it now, not a heartbeat later");
        assertTrue(r.sink().recoverCalledAtSeconds.isEmpty(), "never retry what we cannot name");
        assertNotNull(r.queues().peekBarNow(), "ack-after-apply: the bar stays queued");
        ServiceEvent death = r.events().written.get(0);
        assertEquals(EventType.DB_ERROR, death.type(), "the console learns why capture died");
        assertTrue(death.detail().get("cause").asText().contains("unique violation"));
        assertEquals(1, death.detail().get("queued").asInt());
    }

    @Test
    void aFailingDeathEventStillReportsTheDeath() {
        FakeClock clock = new FakeClock();
        Buffers queues = new Buffers(10, clock::monotonicNanos);
        FlakySink sink = new FlakySink(clock);
        queues.onSealedBar(bar(60));
        PersistenceException boom = terminal("unique violation");
        sink.armed.add(boom);
        EventLog down = event -> {
            throw new RuntimeException("service_events insert failed");
        };
        BestEffortEventLog events = bestEffort(down);
        List<RuntimeException> deaths = new ArrayList<>();
        Pump pump = new Pump(queues, sink, new GapDetector(), new FakeGapStore(), events,
                new FakeSleeper(clock), clock, BACKOFF, LOG_NOWHERE, deaths::add);

        pump.run();

        assertEquals(List.of(boom), deaths, "the breadcrumb is Tier 2 — it never blocks the exit");
        assertEquals(1, events.failures());
    }

    @Test
    void aTerminalFailureDuringRecoveryStopsThePumpAtOnce() {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        PersistenceException boom = terminal("relation ticks does not exist"); // back, without our table
        r.sink().recoverFailure = boom;

        r.pump().run();

        assertSame(boom, r.pump().failure());
        assertEquals(List.of(boom), r.deaths());
        assertEquals(1, r.sink().recoverCalledAtSeconds.size(), "one attempt — never retry what we cannot name");
        assertTrue(r.events().written.stream().noneMatch(e -> e.type() == EventType.SINK_FAILURE),
                "no recovery happened, so no recovery is recorded");
    }

    @Test
    void aSinkBrokenByTheTailDrainCountsOneEpisode() {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed")); // the tail drain meets the blip
        r.pump().stop();
        r.pump().run();

        assertEquals(List.of("bar@60"), r.sink().order, "the stop-time recovery lands the bar");
        assertEquals(1, r.pump().sinkFailures(), "a break in the tail drain is an episode of its own");
        assertEquals(1, r.events().count(EventType.SINK_FAILURE));
    }

    @Test
    void aProvisionalRecoveryIsProvenByAFlushedTick() throws InterruptedException {
        Rig r = rig(10);
        r.sink().armed.add(retryable("tick batch flush failed")); // nothing held: the recovery only reconnects
        r.pump().cycle();
        r.pump().cycle();
        assertEquals(0, r.events().count(EventType.SINK_FAILURE), "an empty flush is no round trip");

        r.queues().onTick(tick(11));
        r.pump().cycle(); // into the batch
        r.pump().cycle(); // the idle flush lands it
        assertEquals(1, r.events().count(EventType.SINK_FAILURE), "the flushed tick proved the recovery");
    }

    @Test
    void anIdleFlushBlipHoldsLikeAnyOther() throws InterruptedException {
        Rig r = rig(10); // nothing queued — the quiet-market case
        r.sink().armed.add(retryable("tick batch flush failed"));

        r.pump().cycle(); // idle → the flush fails → hold → recover at 5s
        r.pump().cycle(); // idle again → the flush succeeds

        assertEquals(List.of(5L), r.sink().recoverCalledAtSeconds);
        assertEquals(1, r.pump().sinkFailures());
        assertEquals(1, r.sink().flushes, "the retried flush is the first that counts");
        assertTrue(r.deaths().isEmpty());
    }

    @Test
    void aTickWriteBlipHoldsAndTheStreamResumes() throws InterruptedException {
        Rig r = rig(10);
        r.queues().onTick(tick(10));
        r.sink().armed.add(retryable("tick write failed")); // the store holds the tick; the pump holds the line

        r.pump().cycle(); // the write fails → hold → recover at 5s
        r.queues().onTick(tick(11));
        r.pump().cycle();

        assertEquals(List.of(5L), r.sink().recoverCalledAtSeconds);
        assertEquals(1, r.pump().sinkFailures());
        assertEquals(List.of("tick@10", "tick@11"), r.sink().order,
                "the store re-sends the tick it held as it recovers, then capture resumes (chapter 5)");
        assertTrue(r.deaths().isEmpty());
    }

    @Test
    void stopDuringAHoldEndsItAtTheNextSliceWithoutADeath() {
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        r.sink().armed.add(retryable("still down at shutdown")); // the tail drain meets a dead sink
        r.sink().recoverRefusals = Integer.MAX_VALUE; // the database never comes back
        r.sleeper().onSleep = () -> {
            if (r.sleeper().sleeps == 7) {
                r.pump().stop(); // Ctrl-C mid-wait
            }
        };

        r.pump().run();

        assertEquals(7, r.sleeper().sleeps,
                "stop() is honoured at the next 250ms slice, not at the end of the 5s wait");
        assertEquals(List.of(1L), r.sink().recoverCalledAtSeconds,
                "one no-wait recovery attempt in the tail — the database is still down");
        assertNotNull(r.pump().failure(), "the tail drain's failure is recorded for the summary");
        assertTrue(r.deaths().isEmpty(),
                "a stop is not a death — an exit from inside the shutdown hook would deadlock");
        assertNotNull(r.queues().peekBarNow());
    }

    @Test
    void aFalseRecoveryContinuesTheEpisodeUntilAWriteLands() throws InterruptedException {
        // E1-T10 #6: the database answers connections but refuses writes. A recovery that only
        // reconnected proves nothing; the next failure continues the same episode — the ladder
        // climbs, one SINK_FAILURE — instead of a fresh attempt one every five seconds forever.
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        r.pump().cycle(); // fails → hold → recover at 5 (provisional)
        r.sink().armed.add(retryable("bar write failed again"));
        r.pump().cycle(); // fails again before anything landed → the episode continues
        r.pump().cycle(); // lands

        assertEquals(List.of("bar@60"), r.sink().order);
        assertEquals(List.of(5L, 10L), r.sink().recoverCalledAtSeconds, "the second retry waited its own floor");
        assertEquals(1, r.pump().sinkFailures(), "one episode");
        assertEquals(1, r.events().written.size(), "recorded once, when a write landed");
        ServiceEvent event = r.events().written.get(0);
        assertEquals(2, event.detail().get("attempts").asInt());
        assertEquals(10_000, event.detail().get("outageMs").asLong());
        assertTrue(r.log().stream().anyMatch(line -> line.contains("the episode continues at attempt 2")));
    }

    @Test
    void aProvisionalRecoveryIsProvenByTheBarThatLandsNotByTheReconnect() throws InterruptedException {
        // A bar failure holds nothing in the store (the bar stays queued), so its recovery only
        // reconnects — provisional. The episode closes when the re-sent bar lands, one cycle later.
        Rig r = rig(10);
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        r.pump().cycle(); // fails → hold → recover at 5s (provisional)
        assertEquals(0, r.events().count(EventType.SINK_FAILURE), "reconnected, nothing landed — the episode is still open");

        r.pump().cycle(); // the queued bar is re-sent and lands
        assertEquals(List.of("bar@60"), r.sink().order);
        assertEquals(1, r.events().count(EventType.SINK_FAILURE), "the bar landed: now it is over");
    }

    @Test
    void aRecoveryThatLandedTheHeldBatchClosesTheEpisodeAtOnce() throws InterruptedException {
        // The store's recovery re-sends what it held — a real round trip. When it reports that, the
        // episode needs no further proof: recorded now, not at the next write (which on a quiet
        // market could be days away).
        Rig r = rig(10);
        r.queues().onTick(tick(1));
        r.sink().armed.add(retryable("tick write failed"));
        r.sink().recoverLands = true;

        r.pump().cycle(); // fails → hold → recover at 5, landing the held tick

        assertEquals(1, r.events().count(EventType.SINK_FAILURE), "recorded with the recovery");
        assertEquals(1, r.events().ofType(EventType.SINK_FAILURE).get(0).detail().get("attempts").asInt());
    }

    @Test
    void aFailingRecoveryEventIsCountedNotThrown() throws InterruptedException {
        FakeClock clock = new FakeClock();
        FakeSleeper sleeper = new FakeSleeper(clock);
        Buffers queues = new Buffers(10, clock::monotonicNanos);
        FlakySink sink = new FlakySink(clock);
        queues.onSealedBar(bar(60));
        sink.armed.add(retryable("bar write failed"));
        EventLog boom = event -> {
            throw new RuntimeException("service_events insert failed");
        };
        BestEffortEventLog events = bestEffort(boom);
        Pump pump = new Pump(queues, sink, new GapDetector(), new FakeGapStore(), events, sleeper,
                clock, BACKOFF, LOG_NOWHERE, NO_DEATH);

        pump.cycle();
        pump.cycle();

        assertEquals(List.of("bar@60"), sink.order);
        assertEquals(1, events.failures(), "the breadcrumb is Tier 2 — counted, never thrown");
    }

    @Test
    void aHoldThatOutlivesTheTickQueueIsAnnouncedAsLossy() throws InterruptedException {
        Rig r = rig(2); // a tiny tick queue: shedding starts on the third tick
        for (int i = 0; i < 5; i++) {
            r.queues().onTick(tick(100 + i)); // 3 shed before the outage — the episode must not count them
        }
        r.queues().onSealedBar(bar(60));
        r.sink().armed.add(retryable("bar write failed"));
        r.sleeper().onSleep = () -> r.queues().onTick(tick(r.sleeper().sleeps)); // ticks keep arriving

        r.pump().cycle(); // the hold
        r.pump().cycle(); // the bar lands — the episode is recorded

        assertEquals(23, r.queues().droppedTicks(), "3 before + 20 during the 5s hold into a full queue");
        assertTrue(r.log().stream().anyMatch(line -> line.contains("lossy")),
                "the moment the hold stops being lossless is announced");
        assertEquals(20, r.events().ofType(EventType.SINK_FAILURE).get(0).detail().get("ticksShed").asLong(),
                "the episode's own shedding, not the lifetime count");
    }
}
