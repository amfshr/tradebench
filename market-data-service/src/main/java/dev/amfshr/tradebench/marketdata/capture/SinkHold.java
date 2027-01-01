package dev.amfshr.tradebench.marketdata.capture;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.databind.ObjectMapper;

import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.belt.BackoffPolicy;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;
import dev.amfshr.tradebench.marketdata.events.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;

/** The pump's hold through a retryable sink failure: the sink outage as one episode, recovered on a backoff and over only
 * once a write lands, then recorded as one {@code SINK_FAILURE} event. The pump thread's alone, save
 * {@link #sinkFailures()}. */
final class SinkHold {

    /** A hold sleeps in slices this long, so {@link Pump#stop()} is honoured within one of them. */
    private static final Duration HOLD_SLICE = Duration.ofMillis(250);

    private final CaptureStore sink;
    private final Buffers queues;
    private final Clock clock;
    private final Sleeper sleeper;
    private final BackoffPolicy backoff;
    private final Consumer<String> log;
    private final BestEffortEventLog events;
    private final BooleanSupplier running;
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicLong sinkFailures = new AtomicLong();
    private @Nullable Episode episode;

    /** The sink outage in progress: opened by a retryable failure, closed only once a write lands
     * after a recovery. A recovery that only reconnected is provisional — if the next write fails
     * before one lands, the same episode continues and the ladder keeps climbing (E1-T10 #6). */
    private static final class Episode {
        final PersistenceException cause;
        final long since;
        final Instant failedAt;
        final long droppedBefore;
        int attempts;
        boolean lossy;
        boolean recovered;
        long shed;
        int queuedAtRecovery;
        int ticksWrittenSinceRecovery;

        Episode(PersistenceException cause, long since, Instant failedAt, long droppedBefore) {
            this.cause = cause;
            this.since = since;
            this.failedAt = failedAt;
            this.droppedBefore = droppedBefore;
        }
    }

    SinkHold(CaptureStore sink, Buffers queues, Clock clock, Sleeper sleeper, BackoffPolicy backoff,
            Consumer<String> log, BestEffortEventLog events, BooleanSupplier running) {
        this.sink = sink;
        this.queues = queues;
        this.clock = clock;
        this.sleeper = sleeper;
        this.backoff = backoff;
        this.log = log;
        this.events = events;
        this.running = running;
    }

    /** A bar landed in the sink: a bar is its own round trip. */
    void barLanded() {
        landed();
    }

    /** A tick went into the sink's batch. */
    void tickWritten() {
        if (episode != null) {
            episode.ticksWrittenSinceRecovery++; // batched: the flush is the round trip
        }
    }

    /** Hold-and-retry (E1-T9): the data is already safe — bars queued, the store's batch held —
     * so wait, paced by backoff from its floor, until the sink recovers. One episode is one
     * {@link #sinkFailures()} count and one {@code SINK_FAILURE} event, dated from its first
     * failure and written once a write has landed again (nothing is attempted while it is down). A
     * failure after a recovery that only reconnected continues the episode (E1-T10 #6). */
    void hold(PersistenceException cause) throws InterruptedException {
        Episode current = episode;
        if (current == null) {
            current = new Episode(cause, clock.monotonicNanos(), clock.wallInstant(), queues.droppedTicks());
            episode = current;
            sinkFailures.incrementAndGet();
            log.accept(LogLine.warn("sink unavailable — holding " + queues.pendingWrites() + " queued writes: " + cause));
        } else {
            current.recovered = false;
            log.accept(LogLine.warn("sink failed again before a write landed — the episode continues at attempt "
                    + (current.attempts + 1) + ": " + cause));
        }
        while (running.getAsBoolean()) {
            current.attempts++;
            Duration wait = backoff.delayFor(current.attempts);
            log.accept("sink retry " + current.attempts + " in " + wait.toSeconds() + "s");
            if (!holdFor(wait)) {
                return; // stopped mid-hold — the shutdown path takes over
            }
            if (!current.lossy && queues.droppedTicks() > current.droppedBefore) {
                current.lossy = true;
                log.accept(LogLine.error("the hold is now lossy — the tick queue has begun shedding"));
            }
            boolean landedHeld;
            try {
                landedHeld = sink.recover();
            } catch (PersistenceException e) {
                if (!e.retryable()) {
                    throw e;
                }
                log.accept(LogLine.warn("sink still unavailable after attempt " + current.attempts + ": " + e));
                continue;
            }
            recovered(current, landedHeld);
            return;
        }
    }

    /** A recovery returned: the episode is over if the recovery itself landed held writes, else
     * provisional until one lands. */
    private void recovered(Episode current, boolean landedHeld) {
        current.recovered = true;
        current.ticksWrittenSinceRecovery = 0;
        current.shed = queues.droppedTicks() - current.droppedBefore;
        current.queuedAtRecovery = queues.pendingWrites();
        log.accept("sink recovered after " + Duration.ofNanos(clock.monotonicNanos() - current.since).toSeconds()
                + "s and " + current.attempts + " attempt(s); " + current.queuedAtRecovery
                + " queued writes to drain"
                + (current.shed > 0 ? "; " + current.shed + " ticks shed during the hold" : "")
                + (landedHeld ? "; the held batch landed" : ""));
        if (landedHeld) {
            landed();
        }
    }

    /** A write landed after a recovery: the episode is over, and only now is it recorded — a
     * recovery that merely reconnected proves nothing (E1-T10 #6). */
    private void landed() {
        Episode current = episode;
        if (current != null && current.recovered) {
            episode = null;
            recordRecovery(current, Duration.ofNanos(clock.monotonicNanos() - current.since));
        }
    }

    /** The idle flush: a round trip only if ticks were batched since the recovery — an empty flush
     * is a no-op in the store and proves nothing. */
    void flush() {
        sink.flush();
        Episode current = episode;
        if (current != null && current.ticksWrittenSinceRecovery > 0) {
            landed();
        }
    }

    /** Sleep in slices so {@link Pump#stop()} is honoured promptly; false if stopped before the wait
     * elapsed. */
    private boolean holdFor(Duration wait) throws InterruptedException {
        long deadline = clock.monotonicNanos() + wait.toNanos();
        while (running.getAsBoolean()) {
            long remaining = deadline - clock.monotonicNanos();
            if (remaining <= 0) {
                return true;
            }
            sleeper.sleep(Duration.ofNanos(Math.min(remaining, HOLD_SLICE.toNanos())));
        }
        return false;
    }

    /** The stop-time recovery: one attempt with no wait, an attempt of the episode in progress or of one opened here. */
    void recoverAtStop(PersistenceException e) {
        Episode current = episode;
        if (current == null) { // broken by this very drain: an episode of one attempt
            current = new Episode(e, clock.monotonicNanos(), clock.wallInstant(), queues.droppedTicks());
            episode = current;
            sinkFailures.incrementAndGet();
        }
        current.attempts++;
        recovered(current, sink.recover());
    }

    private void recordRecovery(Episode over, Duration outage) {
        events.write(ServiceEvent.of(EventType.SINK_FAILURE, over.failedAt)
                .withDetail(mapper.createObjectNode()
                        .put("cause", over.cause.getMessage() + " — " + over.cause.getCause())
                        .put("outageMs", outage.toMillis())
                        .put("attempts", over.attempts)
                        .put("ticksShed", over.shed)
                        .put("queuedAtRecovery", over.queuedAtRecovery)));
    }

    /** Sink outages held through — one per episode, however many retries or provisional
     * recoveries — the database blinked. */
    long sinkFailures() {
        return sinkFailures.get();
    }
}
