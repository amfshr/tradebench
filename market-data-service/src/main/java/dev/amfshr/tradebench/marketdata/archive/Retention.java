package dev.amfshr.tradebench.marketdata.archive;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

/** How many UTC days of ticks Postgres keeps (D46): a day older than that is pruned once its archive is verified, and
 * never archived again — its ticks may be gone, and the lake's file is the record. */
public record Retention(int days) {

    public static final Retention PLAYBOOK = new Retention(14);

    /** The oldest UTC day still kept at {@code now}: today less {@link #days}. */
    public LocalDate oldestKept(Instant now) {
        return now.atOffset(ZoneOffset.UTC).toLocalDate().minusDays(days);
    }
}
