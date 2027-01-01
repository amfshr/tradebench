package dev.amfshr.tradebench.marketdata.capture;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;
import dev.amfshr.tradebench.marketdata.belt.BackoffPolicy;

/**
 * Single consumer of the capture queues. Bars drain first (the must-persist backbone) straight
 * to the sink. A <b>retryable</b> sink failure ({@link PersistenceException#retryable()} — the
 * blip taxonomy) <b>holds</b>: bars stay queued (ack-after-apply), the store keeps its tick
 * batch, and the pump backs off, asks the sink to {@link CaptureStore#recover() recover}, and
 * resumes — loud ({@link #sinkFailures()}, the log, one {@code SINK_FAILURE} on recovery), with no
 * time budget (ruled 2026-10-04: a restart would lose what is held and fix nothing about the
 * database — the queues bound the hold, and shedding is announced the moment it starts), and
 * {@link #stop()} is honoured mid-hold. Any other failure is terminal: kept in {@link #failure()},
 * {@code onDeath} fires at once, never re-drained into a broken sink (P9 fail-closed). Each sealed
 * bar then feeds gap detection, {@code DLG_FLAG} transitions become {@code market_state_change}
 * events, and malformed updates {@code malformed_update} events (capped a market a day): all derived
 * observability, and — unlike the sink — <b>best-effort</b> (ruled
 * 2026-10-03): the event log is a {@link BestEffortEventLog}, whose failures are its own, and a
 * failing gap write is counted in {@link #gapWriteFailures()} — surfaced in the heartbeat (loud),
 * never thrown. Ticks are best-effort by design (shed-oldest queue).
 */
public final class Pump implements Runnable {

    private static final Duration IDLE_WAIT = Duration.ofMillis(250);
    private static final int TICK_BATCH = 5_000;

    private final Buffers queues;
    private final CaptureStore sink;
    private final GapDetector gapDetector;
    private final GapStore gaps;
    private final BestEffortEventLog events;
    private final Sleeper sleeper;
    private final Clock clock;
    private final Consumer<RuntimeException> onDeath;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong gapWriteFailures = new AtomicLong();
    private final SinkHold sinkHold;
    private final MalformedUpdates malformed;
    private volatile boolean running = true;
    private volatile @Nullable RuntimeException failure;

    public Pump(Buffers queues, CaptureStore sink, GapDetector gapDetector, GapStore gaps,
            BestEffortEventLog events, Sleeper sleeper, Clock clock, BackoffPolicy backoff,
            Consumer<String> log, Consumer<RuntimeException> onDeath) {
        this.queues = queues;
        this.sink = sink;
        this.gapDetector = gapDetector;
        this.gaps = gaps;
        this.events = events;
        this.sleeper = sleeper;
        this.clock = clock;
        this.onDeath = onDeath;
        this.sinkHold = new SinkHold(sink, queues, clock, sleeper, backoff, log, events, () -> running);
        this.malformed = new MalformedUpdates(events, clock);
    }

    int drainOnce() {
        int count = 0;
        Bar1m bar;
        while ((bar = queues.peekBarNow()) != null) {
            sink.write(bar);
            sinkHold.barLanded(); // a bar is its own round trip
            queues.removeBarNow();
            written.incrementAndGet();
            detectGap(bar);
            count++;
        }
        Buffers.StateChange state;
        while ((state = queues.peekStateChangeNow()) != null) {
            recordStateChange(state);
            queues.removeStateChangeNow();
            count++;
        }
        Buffers.Malformed update;
        while ((update = queues.pollMalformedNow()) != null) {
            malformed.record(update);
            count++;
        }
        Tick tick;
        for (int i = 0; i < TICK_BATCH && (tick = queues.pollTickNow()) != null; i++) {
            sink.write(tick);
            sinkHold.tickWritten();
            written.incrementAndGet();
            count++;
        }
        return count;
    }

    // Best-effort by ruling: the bar is already persisted and acked before we get here, so a
    // failing gap write is counted (loud) and swallowed — never allowed to halt capture.
    private void detectGap(Bar1m bar) {
        try {
            GapDetector.Gap gap = gapDetector.onSealedBar(bar.epic(), bar.startUtc());
            if (gap != null) {
                gaps.record(gap);
                events.write(ServiceEvent.of(EventType.BAR_GAP, bar.startUtc())
                        .forEpic(bar.epic())
                        .withDetail(mapper.createObjectNode()
                                .put("gapFromUtc", gap.gapFromUtc().toString())
                                .put("gapToUtc", gap.gapToUtc().toString())
                                .put("missingMinutes", gap.missingMinutes())));
            }
        } catch (RuntimeException e) {
            gapWriteFailures.incrementAndGet();
        }
    }

    private void recordStateChange(Buffers.StateChange state) {
        events.write(ServiceEvent.of(EventType.MARKET_STATE_CHANGE, state.atUtc())
                .forEpic(state.epic())
                .withDetail(mapper.createObjectNode().put("dealFlag", state.dealFlag())));
    }

    /** One pass — drain, or flush and idle; a retryable sink failure holds here. The unit
     * {@link #run()} repeats and the scenario harness drives directly. */
    public void cycle() throws InterruptedException {
        try {
            if (drainOnce() == 0) {
                sinkHold.flush();
                sleeper.sleep(IDLE_WAIT);
            }
        } catch (PersistenceException e) {
            if (!e.retryable()) {
                throw e; // configuration, schema or data — never retry what we cannot name
            }
            sinkHold.hold(e);
        }
    }

    @Override
    public void run() {
        try {
            while (running) {
                cycle();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (RuntimeException e) {
            die(e);
            return;
        }
        drainTail();
    }

    /** A death in service: the cause is kept, recorded best-effort so the console learns why
     * capture died (D28), and announced at once — unless {@link #stop()} already ran, in which case
     * the shutdown path owns it. {@link #run()} does this on the pump thread; the scenario harness
     * calls it in run()'s place when {@link #cycle()} throws. */
    public void die(RuntimeException cause) {
        failure = cause;
        if (running) {
            recordDeath(cause);
            onDeath.accept(cause);
        }
    }

    /** The tail after {@link #stop()}: drain everything and flush into whatever sink there is. A
     * sink broken at stop gets one recovery attempt with no wait — a restart must not lose what
     * the database would take (E1-T10 #20) — and a failure past that is recorded, not held: the
     * process is already leaving. {@link #run()} does this on the pump thread; the scenario
     * harness calls it in run()'s place. */
    public void drainTail() {
        try {
            drainAll();
        } catch (PersistenceException e) {
            if (!e.retryable()) {
                failure = e;
                return;
            }
            try {
                sinkHold.recoverAtStop(e);
                drainAll();
            } catch (RuntimeException again) {
                failure = again;
            }
        } catch (RuntimeException e) {
            failure = e;
        }
    }

    private void drainAll() {
        while (drainOnce() > 0) {
            // every batch, not one — a stop with a backlog lands all of it
        }
        sinkHold.flush();
    }

    private void recordDeath(RuntimeException cause) {
        events.write(ServiceEvent.of(EventType.DB_ERROR, clock.wallInstant())
                .withDetail(mapper.createObjectNode()
                        .put("cause", String.valueOf(cause))
                        .put("queued", queues.pendingWrites())));
    }

    public void stop() {
        running = false;
    }

    /** Writes the sink accepted — a batched tick counts when the store takes it, not when it
     * lands — the heartbeat's honest number, within one per tick-side blip. */
    public long writtenCount() {
        return written.get();
    }

    /** Gap writes that failed and were swallowed — nonzero is the alarm; the event log counts its own. */
    public long gapWriteFailures() {
        return gapWriteFailures.get();
    }

    /** Sink outages held through — one per episode, however many retries or provisional
     * recoveries — the database blinked. */
    public long sinkFailures() {
        return sinkHold.sinkFailures();
    }

    public @Nullable RuntimeException failure() {
        return failure;
    }
}
