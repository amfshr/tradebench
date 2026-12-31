package dev.amfshr.tradebench.marketdata.belt;

import java.util.concurrent.atomic.AtomicInteger;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.stream.StreamTransport;

/**
 * Gates each connection's callbacks by its generation: a listener made for a generation forwards to the bound
 * {@link StreamObserver} only while that generation is current, so once its connection is superseded nothing it says
 * is heard. A listener captures the observer when it is made.
 *
 * <p>Threads: {@link #bind}, {@link #supersede} and the listener factories run on the boot thread, then on the
 * supervisor's sweep thread. The listeners run on the transport's callback threads, where they only compare a
 * generation and forward.
 */
final class GenerationGate {

    private final AtomicInteger generation = new AtomicInteger(); // bumped as a connection is superseded
    private @Nullable StreamObserver observer;

    /** Binds the observer every listener reports to, before the first listener is made. */
    void bind(StreamObserver observer) {
        this.observer = observer;
    }

    /** The live connection's generation. */
    int current() {
        return generation.get();
    }

    /** Supersedes the live connection: its listeners are silent from here on. */
    void supersede() {
        generation.incrementAndGet();
    }

    /** The connection listener for generation {@code gen}: forwards only while that connection is
     * the live one (§3.6 — the farewell of a torn-down connection is not an outage). */
    StreamTransport.ConnectionListener connectionListener(int gen) {
        StreamObserver target = observer();
        return new StreamTransport.ConnectionListener() {
            @Override
            public void onStatusChange(String status) {
                if (live(gen)) {
                    target.onStatusChange(gen, status);
                }
            }

            @Override
            public void onServerError(int code, String message) {
                if (live(gen)) {
                    target.onServerError(gen, code, message);
                }
            }
        };
    }

    /** A market leg's listener for generation {@code gen}, gated the same way. */
    StreamTransport.StateListener legListener(String epic, WitnessQuarantine.Kind kind, int gen) {
        StreamObserver target = observer();
        return new StreamTransport.StateListener() {
            @Override
            public void onSubscribed() {
                if (live(gen)) {
                    target.onSubscribed(gen, epic, kind);
                }
            }

            @Override
            public void onSubscriptionError(int code, String message) {
                if (live(gen)) {
                    target.onSubscriptionError(gen, epic, kind, code, message);
                }
            }
        };
    }

    private boolean live(int gen) {
        return gen == generation.get();
    }

    /** The bound observer.
     * @throws IllegalStateException if none is bound yet */
    StreamObserver observer() {
        StreamObserver bound = observer;
        if (bound == null) {
            throw new IllegalStateException("IgStreamControl used before bind(observer)");
        }
        return bound;
    }
}
