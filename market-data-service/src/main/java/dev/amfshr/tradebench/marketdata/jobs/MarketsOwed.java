package dev.amfshr.tradebench.marketdata.jobs;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/** The markets the key owed at some point of a day — the daily jobs' work list, read from the record so a restart cannot
 * lose a removed market's last day (E10-T4). */
public interface MarketsOwed {

    /** @param capturedNow the markets captured now: candidates the record may not name yet */
    List<String> on(LocalDate day, Collection<String> capturedNow);
}
