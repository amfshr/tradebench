package dev.amfshr.tradebench.marketdata.belt;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.jspecify.annotations.Nullable;

/**
 * Which markets are quarantined and when each is retried: the first retry {@code readmitAfter} after its quarantine,
 * the wait doubling each time the market is quarantined again, never more than {@code readmitCap}. It keeps the
 * schedule; lifting a quarantine on the stream is its caller's.
 *
 * <p>Threads: {@link #isQuarantined} may be asked from any thread; everything else runs on the sweep thread.
 */
final class QuarantineSchedule {

    private final Set<String> quarantinedMarkets = ConcurrentHashMap.newKeySet();
    // A quarantined market's retry (E10-T4, R7): when it is due, and how many times it has been quarantined.
    private final Map<String, Long> readmitAtMono = new HashMap<>();
    private final Map<String, Integer> quarantines = new HashMap<>();
    private final Duration readmitAfter;
    private final Duration readmitCap;

    QuarantineSchedule(Tuning tuning) {
        this.readmitAfter = tuning.readmitAfter();
        this.readmitCap = tuning.readmitCap();
    }

    /** Quarantines {@code epic} at {@code now}, its retry due after the wait its count of quarantines earns. */
    void quarantine(String epic, long now) {
        quarantinedMarkets.add(epic);
        int times = quarantines.merge(epic, 1, Integer::sum);
        readmitAtMono.put(epic, now + readmitDelay(times).toNanos());
    }

    /** The retry's wait: the first after {@code readmitAfter}, doubling each time, capped (R7). */
    private Duration readmitDelay(int times) {
        Duration delay = readmitAfter.multipliedBy(1L << Math.min(times - 1, 30));
        return delay.compareTo(readmitCap) > 0 ? readmitCap : delay;
    }

    /** The markets whose retry is due at {@code now}, as a list of their own: releasing one leaves it intact. */
    List<String> dueAt(long now) {
        List<String> due = new ArrayList<>();
        for (String epic : List.copyOf(readmitAtMono.keySet())) {
            if (now - readmitAtMono.get(epic) < 0) {
                continue;
            }
            due.add(epic);
        }
        return due;
    }

    /** Lifts {@code epic}'s quarantine and its retry. Its count stays, so a quarantine again waits twice as long. */
    void release(String epic) {
        readmitAtMono.remove(epic);
        quarantinedMarkets.remove(epic);
    }

    /** Forgets {@code epic} altogether: its quarantine, its retry and its count. */
    void forget(String epic) {
        quarantinedMarkets.remove(epic);
        readmitAtMono.remove(epic);
        quarantines.remove(epic);
    }

    /** How many times {@code epic} has been quarantined since it was last forgotten, or null if never. */
    @Nullable Integer timesQuarantined(String epic) {
        return quarantines.get(epic);
    }

    boolean isQuarantined(String epic) {
        return quarantinedMarkets.contains(epic);
    }

    /** True when every one of {@code markets} is quarantined. */
    boolean coversAll(Collection<String> markets) {
        return quarantinedMarkets.containsAll(markets);
    }

    /** Makes each of {@code markets} due for its retry at {@code now}. */
    void retryAllNow(Collection<String> markets, long now) {
        markets.forEach(epic -> readmitAtMono.put(epic, now));
    }
}
