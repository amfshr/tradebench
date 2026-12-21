package dev.amfshr.tradebench.marketdata.streams;

import java.time.Duration;
import java.util.function.Consumer;

import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.LogLine;

/** The file source's trigger (E10-T4, R1): a look every {@link #INTERVAL} on the {@code capture-streams} thread.
 * {@code control-service}'s nudge replaces it at E9-T8; the reconcile stays. A look that throws is said and the next
 * one tries again. */
public final class StreamPoller implements Runnable {

    public static final Duration INTERVAL = Duration.ofSeconds(30);

    private final StreamReconciler reconciler;
    private final Sleeper sleeper;
    private final Consumer<String> log;
    private volatile boolean running = true;

    public StreamPoller(StreamReconciler reconciler, Sleeper sleeper, Consumer<String> log) {
        this.reconciler = reconciler;
        this.sleeper = sleeper;
        this.log = log;
    }

    @Override
    public void run() {
        try {
            while (running) {
                sleeper.sleep(INTERVAL);
                look();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void look() {
        try {
            reconciler.reconcile();
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("streams: a look failed — " + e + "; the next tries again"));
        }
    }

    public void stop() {
        running = false;
    }
}
