package dev.amfshr.tradebench.marketdata.archive;

import java.time.LocalDate;

/**
 * Where a market-day's files sit in the lake (E10-T9, D43): {@code user=<id>/feed=<feed>/market=<epic>/date=<day>/},
 * then {@value #TICKS_FILE} and {@value #BARS_FILE}. Hive-style names, so DuckDB and Spark read the user, the feed, the
 * market and the date from the path. The user is the immutable id, never the name (names change or get reused, and a
 * name is personal). The feed is the capture that wrote the files — {@code ig-demo} or {@code ig-live}, one key an
 * environment (D41) — not the rows' own {@code source}: a bars file holds streamed and healed rows, and each row keeps
 * its true source (P8).
 */
public record ArchiveLayout(int userId, String feed) {

    public static final String TICKS_FILE = "ticks.parquet";
    public static final String BARS_FILE = "bars_1m.parquet";
    private static final String STREAM_SOURCE = "ig-stream-";

    public ArchiveLayout {
        if (userId < 1) {
            throw new IllegalArgumentException("a user id is positive, got " + userId);
        }
        refuseSeparators(feed, "feed");
    }

    /** The feed a stream source's files belong to: {@code ig-stream-demo} → {@code ig-demo}. */
    public static String feedOf(String streamSource) {
        if (!streamSource.startsWith(STREAM_SOURCE) || streamSource.length() == STREAM_SOURCE.length()) {
            throw new IllegalArgumentException("not an IG stream source: " + streamSource);
        }
        return "ig-" + streamSource.substring(STREAM_SOURCE.length());
    }

    /** The folder of one market-day, without a trailing slash. */
    public String prefix(String epic, LocalDate day) {
        refuseSeparators(epic, "market");
        return "user=" + userId + "/feed=" + feed + "/market=" + epic + "/date=" + day;
    }

    private static void refuseSeparators(String value, String what) {
        if (value.isBlank() || value.contains("/") || value.contains("=")) {
            throw new IllegalArgumentException("a " + what + " cannot be blank or hold '/' or '=': " + value);
        }
    }
}
