package dev.amfshr.tradebench.marketdata.archive;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** The key's streamed ticks in Postgres, as the prune sees them. */
public interface TickStore {

    /** Each market with ticks, and the UTC day of its oldest. */
    Map<String, LocalDate> oldestTickDays();

    long countTicks(String epic, Instant from, Instant to);

    /** Deletes the ticks in {@code [from, to)} in one transaction — rolled back, and refused, unless exactly
     * {@code expected} went. */
    void deleteTicks(String epic, Instant from, Instant to, long expected);
}
