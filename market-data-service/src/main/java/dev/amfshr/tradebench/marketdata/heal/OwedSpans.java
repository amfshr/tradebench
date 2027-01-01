package dev.amfshr.tradebench.marketdata.heal;

import static dev.amfshr.tradebench.marketdata.heal.HealQueries.FAR_FUTURE;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/** What one instance's key owed of a market, read from its record: from a boot that lists it or its add, to its removal
 * or a boot that leaves it out; and the markets owed on a day. */
final class OwedSpans {

    private final HealQueries queries;
    private final String instance;
    private final short userId;
    private final short streamSourceId;

    OwedSpans(HealQueries queries, String instance) {
        this.queries = queries;
        this.instance = instance;
        this.userId = queries.userId();
        this.streamSourceId = queries.streamSourceId();
    }

    @Nullable Instant firstRecord(String epic) {
        return queries.instant("""
                SELECT least((SELECT min(ts_utc) FROM ticks WHERE user_id = ? AND source_id = ? AND instrument_id = ?),
                             (SELECT min(start_utc) FROM bars_1m WHERE user_id = ? AND source_id = ? AND instrument_id = ?))""",
                epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, id);
                    s.setShort(4, userId);
                    s.setShort(5, streamSourceId);
                    s.setShort(6, id);
                });
    }

    /** The markets the key owed at some point of {@code day}: the daily jobs work exactly these, so a market
     * removed during the day gets its last day's heal and archive — whatever restart came between — and one added after
     * it none. The candidates are those captured now and every market the record names from the last boot before the
     * day to its end — a boot's list, an add, a removal — each kept only if what it was owed meets the day. */
    List<String> on(LocalDate day, Collection<String> capturedNow) {
        Instant from = day.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = from.plusSeconds(86_400);
        Set<String> candidates = new LinkedHashSet<>(capturedNow);
        try (Connection c = queries.connection();
                PreparedStatement s = c.prepareStatement("""
                        WITH since AS (
                            SELECT coalesce(max(event_time_utc), '-infinity'::timestamptz) AS at FROM service_events
                            WHERE instance = ? AND event_type = 'service_start' AND event_time_utc <= ?)
                        SELECT jsonb_array_elements_text(e.detail -> 'markets') FROM service_events e, since
                        WHERE e.instance = ? AND e.event_type = 'service_start' AND e.detail -> 'markets' IS NOT NULL
                          AND e.event_time_utc >= since.at AND e.event_time_utc < ?
                        UNION
                        SELECT i.epic FROM service_events e JOIN instruments i ON i.id = e.instrument_id, since
                        WHERE e.instance = ? AND e.user_id = ? AND e.source_id = ?
                          AND e.event_type IN ('market_added', 'market_removed')
                          AND e.event_time_utc >= since.at AND e.event_time_utc < ?""")) {
            s.setString(1, instance);
            s.setObject(2, Jdbc.utc(from));
            s.setString(3, instance);
            s.setObject(4, Jdbc.utc(to));
            s.setString(5, instance);
            s.setShort(6, userId);
            s.setShort(7, streamSourceId);
            s.setObject(8, Jdbc.utc(to));
            try (ResultSet r = s.executeQuery()) {
                while (r.next()) {
                    candidates.add(r.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new PersistenceException("the markets owed on " + day + " could not be read", e);
        }
        return candidates.stream().filter(epic -> !owed(epic, from, to).isEmpty()).toList();
    }

    List<ObservedWindow> owed(String epic, Instant from, Instant to) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> owes = new ArrayList<>();
        queries.query("""
                SELECT event_time_utc,
                       CASE WHEN event_type = 'service_start'
                            THEN detail -> 'markets' IS NULL OR detail -> 'markets' @> jsonb_build_array(?::text)
                            ELSE event_type = 'market_added' END
                FROM service_events
                WHERE instance = ? AND event_time_utc < ?
                  AND (event_type = 'service_start'
                       OR (event_type IN ('market_added', 'market_removed') AND user_id = ? AND source_id = ? AND instrument_id = ?))
                ORDER BY event_time_utc, id""", epic, (s, id) -> {
                    s.setString(1, epic);
                    s.setString(2, instance);
                    s.setObject(3, Jdbc.utc(to));
                    s.setShort(4, userId);
                    s.setShort(5, streamSourceId);
                    s.setShort(6, id);
                }, r -> {
                    while (r.next()) {
                        at.add(r.getObject(1, OffsetDateTime.class).toInstant());
                        owes.add(r.getBoolean(2));
                    }
                    return null;
                });
        // before this instance's first row the market is owed from the key's first record of it — its history under an
        // earlier instance, or from before boots named their markets — and not at all if the key never recorded it
        @Nullable Instant first = firstRecord(epic);
        List<ObservedWindow> spans = new ArrayList<>();
        boolean owing = first != null;
        Instant since = first != null ? first : Instant.EPOCH;
        for (int i = 0; i < at.size(); i++) {
            Instant t = at.get(i);
            if (owing && !owes.get(i)) {
                if (since.isBefore(t)) {
                    spans.add(new ObservedWindow(since, t));
                }
            } else if (!owing && owes.get(i)) {
                since = t;
            } else if (owing && t.isBefore(since)) {
                since = t; // owed from a boot that lists it before its first tick or bar
            }
            owing = owes.get(i);
        }
        if (owing) {
            spans.add(new ObservedWindow(since, FAR_FUTURE));
        }
        return spans.stream().filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }
}
