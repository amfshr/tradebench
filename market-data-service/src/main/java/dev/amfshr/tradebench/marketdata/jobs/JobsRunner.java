package dev.amfshr.tradebench.marketdata.jobs;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.events.LogLine;

/** The daily job's thread, {@code capture-jobs}: a tick every {@code wake}. A scheduled task that
 * throws is never run again, so every tick is caught; an {@link Error} is said loud first, and from then the runner has
 * {@linkplain #died() died} — capture runs on, and the heartbeat says so every beat (D44). */
public final class JobsRunner {

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
            r -> new Thread(r, "capture-jobs"));
    /** One wake's work: the daily jobs, then the prune. */
    @FunctionalInterface
    public interface Work {
        void tick() throws InterruptedException;
    }

    private final Work jobs;
    private final Duration wake;
    private final Consumer<String> log;
    private volatile @Nullable ScheduledFuture<?> schedule;

    public JobsRunner(Work jobs, Duration wake, Consumer<String> log) {
        this.jobs = jobs;
        this.wake = wake;
        this.log = log;
    }

    public void start() {
        schedule = executor.scheduleWithFixedDelay(this::tick, wake.toMillis(), wake.toMillis(), TimeUnit.MILLISECONDS);
    }

    void tick() { // package-private: its failure paths are tested one tick at a time
        try {
            jobs.tick();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("jobs: tick failed — " + e + "; next wake tries again"));
        } catch (Error e) {
            log.accept(LogLine.error("jobs runner died — the daily heal and archive are void until a restart: " + e));
            throw e;
        }
    }

    /** True once the schedule has ended without a {@link #stop}: an {@link Error} ended it. */
    public boolean died() {
        ScheduledFuture<?> started = schedule;
        return started != null && started.isDone() && !executor.isShutdown();
    }

    /** Stop scheduling and interrupt a phase in flight; true if it ended within {@code wait}. */
    public boolean stop(Duration wait) throws InterruptedException {
        executor.shutdownNow();
        return executor.awaitTermination(wait.toMillis(), TimeUnit.MILLISECONDS);
    }
}
