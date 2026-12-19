package dev.amfshr.tradebench.marketdata.app;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.events.LogLine;

/**
 * The capture's worker threads (D44): created before the boot — so the shutdown hook, registered before it, can join
 * them even when a SIGTERM lands first — started together after it, joined within {@link #JOIN} each, and checked every
 * heartbeat. An essential worker's death ends the process for its supervisor to restart; any other's is an ERROR line
 * on every beat until the restart, never a single line that is easy to miss.
 */
final class Workers {

    static final Duration JOIN = Duration.ofSeconds(5);

    private record Watched(BooleanSupplier alive, boolean essential, Supplier<String> death) {
    }

    private final Map<String, Thread> threads = new LinkedHashMap<>();
    private final List<Watched> watched = new ArrayList<>();

    /** A named thread for {@code body}, started by {@link #start()}; {@code death} says what is void once it is gone. */
    void thread(String name, Runnable body, boolean essential, Supplier<String> death) {
        Thread thread = new Thread(body, name);
        threads.put(name, thread);
        watched.add(new Watched(thread::isAlive, essential, death));
    }

    /** Work that runs on a thread of its own making — watched, never essential. */
    void watch(BooleanSupplier alive, Supplier<String> death) {
        watched.add(new Watched(alive, false, death));
    }

    void start() {
        threads.values().forEach(Thread::start);
    }

    void interrupt(String name) {
        thread(name).interrupt();
    }

    boolean join(String name) {
        return join(thread(name));
    }

    private Thread thread(String name) {
        return Objects.requireNonNull(threads.get(name), name);
    }

    /** Up to {@link #JOIN}. A thread never started — a SIGTERM during boot — has nothing to wait for; asking the JDK to
     * join it throws, which would end the hook before it closed anything. */
    static boolean join(Thread thread) {
        if (thread.getState() == Thread.State.NEW) {
            return true;
        }
        try {
            return thread.join(JOIN);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The heartbeat's check, once the workers have started: every dead worker that is not essential said as an ERROR
     * line, then the first dead essential worker's FATAL line returned — null while they all live. */
    @Nullable String check(Consumer<String> log) {
        String fatal = null;
        for (Watched worker : watched) {
            if (worker.alive().getAsBoolean()) {
                continue;
            }
            if (!worker.essential()) {
                log.accept(LogLine.error(worker.death().get()));
            } else if (fatal == null) {
                fatal = "FATAL: " + worker.death().get();
            }
        }
        return fatal;
    }
}
