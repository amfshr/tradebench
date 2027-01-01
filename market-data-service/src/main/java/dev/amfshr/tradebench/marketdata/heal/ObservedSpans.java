package dev.amfshr.tradebench.marketdata.heal;

import static dev.amfshr.tradebench.marketdata.heal.HealQueries.FAR_FUTURE;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.events.ConnectionStatus;

/** What one instance observed of a market, read from its record: its process runs, each run's streaming spans, less the
 * spans the market was held quarantined. */
final class ObservedSpans {

    private final HealQueries queries;
    private final String instance;
    private final short userId;
    private final short streamSourceId;

    ObservedSpans(HealQueries queries, String instance) {
        this.queries = queries;
        this.instance = instance;
        this.userId = queries.userId();
        this.streamSourceId = queries.streamSourceId();
    }

    List<ObservedWindow> processRuns(String epic, Instant from, Instant to) {
        return runs(epic).stream().map(r -> new ObservedWindow(r.from(), r.to()))
                .filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }

    List<ObservedWindow> observed(String epic, Instant from, Instant to) {
        List<ObservedWindow> windows = new ArrayList<>();
        for (ProcessRun run : runs(epic)) {
            List<ObservedWindow> streamed = new ArrayList<>();
            streaming(epic, run.from(), run.to(), run.streamingAtStart(), streamed);
            windows.addAll(without(streamed, quarantined(epic, run)));
        }
        return windows.stream().filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }

    /** A boot to its last sign of life; a recorded boot starts not streaming, history before boots were
     * recorded is taken as streaming, as it was before the rows existed. */
    private record ProcessRun(Instant from, Instant to, boolean streamingAtStart) {
    }

    private List<ProcessRun> runs(String epic) {
        List<Instant> starts = queries.query("""
                SELECT event_time_utc FROM service_events WHERE event_type = 'service_start' AND instance = ?
                ORDER BY event_time_utc""", epic, (s, id) -> s.setString(1, instance), r -> {
                    List<Instant> all = new ArrayList<>();
                    while (r.next()) {
                        all.add(r.getObject(1, OffsetDateTime.class).toInstant());
                    }
                    return all;
                });
        List<ProcessRun> runs = new ArrayList<>();
        if (starts.isEmpty()) {
            runs.add(new ProcessRun(Instant.EPOCH, FAR_FUTURE, true));
            return runs;
        }
        @Nullable Instant beforeFirst = lastSignBefore(epic, starts.getFirst());
        if (beforeFirst != null) {
            runs.add(new ProcessRun(Instant.EPOCH, beforeFirst, true));
        }
        for (int i = 0; i < starts.size(); i++) {
            Instant end = i + 1 < starts.size() ? lastSignBefore(epic, starts.get(i + 1)) : FAR_FUTURE;
            if (end != null && !end.isBefore(starts.get(i))) {
                runs.add(new ProcessRun(starts.get(i), end, false));
            }
        }
        return runs;
    }

    /** The streaming spans of one process window, from its recorded connection statuses. */
    private void streaming(String epic, Instant from, Instant to, boolean streamingAtStart, List<ObservedWindow> into) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> streams = new ArrayList<>();
        queries.query("""
                SELECT event_time_utc, detail->>'status' FROM service_events
                WHERE event_type = 'connection_status' AND instance = ? AND event_time_utc >= ? AND event_time_utc <= ?
                ORDER BY event_time_utc, id""", epic, (s, id) -> {
                    s.setString(1, instance);
                    s.setObject(2, Jdbc.utc(from));
                    s.setObject(3, Jdbc.utc(to));
                }, r -> {
                    while (r.next()) {
                        at.add(r.getObject(1, OffsetDateTime.class).toInstant());
                        streams.add(ConnectionStatus.isStreaming(r.getString(2)));
                    }
                    return null;
                });
        boolean streaming = streamingAtStart;
        Instant since = from;
        for (int i = 0; i < at.size(); i++) {
            if (streaming && !streams.get(i)) {
                into.add(new ObservedWindow(since, at.get(i)));
            } else if (!streaming && streams.get(i)) {
                since = at.get(i);
            }
            streaming = streams.get(i);
        }
        if (streaming) {
            into.add(new ObservedWindow(since, to));
        }
    }

    /** The spans of a run the belt held this market quarantined: from its quarantine to its
     * release or the run's end — it observes nothing in them, whatever the connection said. A quarantine
     * while one is open, or a release with none open, changes nothing. */
    private List<ObservedWindow> quarantined(String epic, ProcessRun run) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> quarantine = new ArrayList<>();
        queries.query("""
                SELECT event_time_utc, event_type = 'market_quarantined' FROM service_events
                WHERE event_type IN ('market_quarantined', 'market_released') AND instance = ? AND user_id = ?
                  AND source_id = ? AND instrument_id = ? AND event_time_utc >= ? AND event_time_utc <= ?
                ORDER BY event_time_utc, id""", epic, (s, id) -> {
                    s.setString(1, instance);
                    s.setShort(2, userId);
                    s.setShort(3, streamSourceId);
                    s.setShort(4, id);
                    s.setObject(5, Jdbc.utc(run.from()));
                    s.setObject(6, Jdbc.utc(run.to()));
                }, r -> {
                    while (r.next()) {
                        at.add(r.getObject(1, OffsetDateTime.class).toInstant());
                        quarantine.add(r.getBoolean(2));
                    }
                    return null;
                });
        List<ObservedWindow> spans = new ArrayList<>();
        @Nullable Instant since = null;
        for (int i = 0; i < at.size(); i++) {
            if (since == null && quarantine.get(i)) {
                since = at.get(i);
            } else if (since != null && !quarantine.get(i)) {
                spans.add(new ObservedWindow(since, at.get(i)));
                since = null;
            }
        }
        if (since != null) {
            spans.add(new ObservedWindow(since, run.to()));
        }
        return spans;
    }

    /** {@code windows} with every span of {@code cut} taken out of them. */
    private static List<ObservedWindow> without(List<ObservedWindow> windows, List<ObservedWindow> cut) {
        List<ObservedWindow> left = new ArrayList<>(windows);
        for (ObservedWindow c : cut) {
            List<ObservedWindow> next = new ArrayList<>();
            for (ObservedWindow w : left) {
                if (!c.from().isAfter(w.from()) && !c.to().isBefore(w.to())) {
                    continue; // wholly inside the cut
                }
                if (c.to().isBefore(w.from()) || c.from().isAfter(w.to())) {
                    next.add(w); // untouched
                    continue;
                }
                if (w.from().isBefore(c.from())) {
                    next.add(new ObservedWindow(w.from(), c.from()));
                }
                if (c.to().isBefore(w.to())) {
                    next.add(new ObservedWindow(c.to(), w.to()));
                }
            }
            left = next;
        }
        return left;
    }

    private @Nullable Instant lastSignBefore(String epic, Instant boot) {
        return queries.instant("""
                SELECT greatest((SELECT max(ts_utc) FROM ticks WHERE user_id = ? AND source_id = ? AND instrument_id = ?
                                   AND ts_utc < ?),
                                (SELECT max(event_time_utc) FROM service_events WHERE instance = ? AND event_time_utc < ?))""",
                epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, id);
                    s.setObject(4, Jdbc.utc(boot));
                    s.setString(5, instance);
                    s.setObject(6, Jdbc.utc(boot));
                });
    }
}
