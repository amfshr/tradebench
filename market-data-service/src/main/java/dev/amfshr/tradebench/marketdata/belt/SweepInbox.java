package dev.amfshr.tradebench.marketdata.belt;

import java.time.Instant;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.time.Clock;

/**
 * The hand-off to the supervisor's sweep: each connection's reports, stamped by the clock as they arrive, and each
 * change to the key's markets, queued in arrival order. Enqueueing is cheap and never blocks, so it is safe on the
 * transport's callback threads; the queue is the happens-before edge between the reporting thread and the sweep.
 *
 * <p>Threads: any thread enqueues; only the sweep thread polls.
 */
final class SweepInbox implements StreamObserver {

    private final Clock clock;
    private final Queue<Observation> observations = new ConcurrentLinkedQueue<>();
    private final Queue<MarketsChange> changes = new ConcurrentLinkedQueue<>();

    SweepInbox(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void onStatusChange(int generation, String status) {
        observations.add(new Observation.Status(generation, status, clock.monotonicNanos(),
                clock.wallInstant().toEpochMilli()));
    }

    @Override
    public void onServerError(int generation, int code, String message) {
        observations.add(new Observation.ServerError(generation, code, message, clock.wallInstant()));
    }

    @Override
    public void onSubscribed(int generation, String epic, WitnessQuarantine.Kind kind) {
        observations.add(new Observation.Subscribed(generation, epic, kind));
    }

    @Override
    public void onSubscriptionError(int generation, String epic, WitnessQuarantine.Kind kind, int code,
            String message) {
        observations.add(new Observation.SubscriptionError(generation, epic, kind, code, message,
                clock.monotonicNanos(), clock.wallInstant()));
    }

    /** Queues a change to the key's markets, its lists copied. */
    void change(List<String> removed, List<String> added) {
        changes.add(new MarketsChange(List.copyOf(removed), List.copyOf(added)));
    }

    /** The oldest queued change, or null when none waits. */
    @Nullable MarketsChange nextChange() {
        return changes.poll();
    }

    /** The oldest queued observation, or null when none waits. */
    @Nullable Observation nextObservation() {
        return observations.poll();
    }

    record MarketsChange(List<String> removed, List<String> added) {
    }

    /** A connection's report, naming the generation that made it. */
    sealed interface Observation {
        int generation();

        record Status(int generation, String status, long monotonicNanos, long wallMillis) implements Observation {
        }

        record ServerError(int generation, int code, String message, Instant at) implements Observation {
        }

        record Subscribed(int generation, String epic, WitnessQuarantine.Kind kind) implements Observation {
        }

        record SubscriptionError(int generation, String epic, WitnessQuarantine.Kind kind, int code,
                String message, long monotonicNanos, Instant at) implements Observation {
        }
    }
}
