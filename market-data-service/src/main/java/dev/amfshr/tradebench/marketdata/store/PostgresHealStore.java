package dev.amfshr.tradebench.marketdata.store;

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
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.marketdata.heal.FlagChange;
import dev.amfshr.tradebench.marketdata.jobs.MarketsOwed;
import dev.amfshr.tradebench.marketdata.heal.HealStore;
import dev.amfshr.tradebench.marketdata.heal.OpenGap;
import dev.amfshr.tradebench.marketdata.heal.Run;
import dev.amfshr.tradebench.marketdata.heal.Window;
import dev.amfshr.tradebench.marketdata.supervise.ReconnectClassifier;

/**
 * The heal's reads and writes for one instance (E1-T6). It reads what the stream recorded — the
 * flags, the boots, the connection statuses, the bars and gaps — and writes healed bars under the
 * REST source, so a healed minute is always told from a streamed one (P8). The collector was
 * observing only while it was streaming: within each boot ({@code service_start} to the last sign
 * of life before the next — the latest tick or event row), the spans a recorded
 * {@code connection_status} says streaming (D27's one rule), less the spans the belt held the market quarantined
 * in that boot — to its release, or the boot's end (B17, E10-T4). A boot starts not streaming; history recorded before either kind
 * of row existed is taken as observed, as it was before them. What the key owed is apart from what it
 * observed (E10-T4): a market is owed from a boot that lists it, or its {@code market_added} row, to its
 * {@code market_removed} row or a boot that leaves it out — through a downtime too, which the heal is for.
 * A pooled connection per call; the heal runs on the jobs thread only.
 */
public final class PostgresHealStore implements HealStore, MarketsOwed {

    private static final Instant FAR_FUTURE = Instant.parse("9999-12-31T00:00:00Z");

    private final DataSource dataSource;
    private final String userName;
    private final String restSourceName;
    private final String instance;
    private final short userId;
    private final short streamSourceId;
    private final short restSourceId;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    public PostgresHealStore(DataSource dataSource, String userName, String streamSourceName, String restSourceName,
            String instance) {
        this.dataSource = dataSource;
        this.userName = userName;
        this.restSourceName = restSourceName;
        this.instance = instance;
        try (Connection c = dataSource.getConnection()) {
            this.userId = Jdbc.lookupId(c, "SELECT id FROM users WHERE name = ?", userName, "user");
            this.streamSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", streamSourceName, "source");
            this.restSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", restSourceName, "source");
        } catch (SQLException e) {
            throw new PersistenceException("heal store initialisation failed", e);
        }
    }

    @Override
    public @Nullable Instant firstRecord(String epic) {
        return instant("""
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

    @Override
    public @Nullable String flagBefore(String epic, Instant at) {
        return query("""
                SELECT detail->>'dealFlag' FROM service_events
                WHERE event_type = 'market_state_change' AND user_id = ? AND source_id = ? AND instrument_id = ?
                  AND event_time_utc < ? ORDER BY event_time_utc DESC, id DESC LIMIT 1""", epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, id);
                    s.setObject(4, Jdbc.utc(at));
                }, r -> r.next() ? r.getString(1) : null);
    }

    @Override
    public List<FlagChange> flagChanges(String epic, Instant from, Instant to) {
        return query("""
                SELECT event_time_utc, detail->>'dealFlag' FROM service_events
                WHERE event_type = 'market_state_change' AND user_id = ? AND source_id = ? AND instrument_id = ?
                  AND event_time_utc >= ? AND event_time_utc < ? ORDER BY event_time_utc, id""", epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, id);
                    s.setObject(4, Jdbc.utc(from));
                    s.setObject(5, Jdbc.utc(to));
                }, r -> {
                    List<FlagChange> changes = new ArrayList<>();
                    while (r.next()) {
                        changes.add(new FlagChange(r.getObject(1, OffsetDateTime.class).toInstant(), r.getString(2)));
                    }
                    return changes;
                });
    }

    @Override
    public List<Window> processRuns(String epic, Instant from, Instant to) {
        return runs(epic).stream().map(r -> new Window(r.from(), r.to()))
                .filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }

    @Override
    public List<Window> observed(String epic, Instant from, Instant to) {
        List<Window> windows = new ArrayList<>();
        for (ProcessRun run : runs(epic)) {
            List<Window> streamed = new ArrayList<>();
            streaming(epic, run.from(), run.to(), run.streamingAtStart(), streamed);
            windows.addAll(without(streamed, quarantined(epic, run)));
        }
        return windows.stream().filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }

    /** A boot to its last sign of life; a recorded boot starts not streaming, history before boots were
     * recorded (pre-E1-T6) is taken as streaming, as it was before the rows existed. */
    private record ProcessRun(Instant from, Instant to, boolean streamingAtStart) {
    }

    private List<ProcessRun> runs(String epic) {
        List<Instant> starts = query("""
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
    private void streaming(String epic, Instant from, Instant to, boolean streamingAtStart, List<Window> into) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> streams = new ArrayList<>();
        query("""
                SELECT event_time_utc, detail->>'status' FROM service_events
                WHERE event_type = 'connection_status' AND instance = ? AND event_time_utc >= ? AND event_time_utc <= ?
                ORDER BY event_time_utc, id""", epic, (s, id) -> {
                    s.setString(1, instance);
                    s.setObject(2, Jdbc.utc(from));
                    s.setObject(3, Jdbc.utc(to));
                }, r -> {
                    while (r.next()) {
                        at.add(r.getObject(1, OffsetDateTime.class).toInstant());
                        streams.add(ReconnectClassifier.isStreaming(r.getString(2)));
                    }
                    return null;
                });
        boolean streaming = streamingAtStart;
        Instant since = from;
        for (int i = 0; i < at.size(); i++) {
            if (streaming && !streams.get(i)) {
                into.add(new Window(since, at.get(i)));
            } else if (!streaming && streams.get(i)) {
                since = at.get(i);
            }
            streaming = streams.get(i);
        }
        if (streaming) {
            into.add(new Window(since, to));
        }
    }

    /** The markets the key owed at some point of {@code day} (E10-T4): the daily jobs work exactly these, so a market
     * removed during the day gets its last day's heal and archive — whatever restart came between — and one added after
     * it none. The candidates are those captured now and every market the record names from the last boot before the
     * day to its end — a boot's list, an add, a removal — each kept only if what it was owed meets the day. */
    @Override
    public List<String> on(LocalDate day, Collection<String> capturedNow) {
        Instant from = day.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = from.plusSeconds(86_400);
        Set<String> candidates = new LinkedHashSet<>(capturedNow);
        try (Connection c = dataSource.getConnection();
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

    @Override
    public List<Window> owed(String epic, Instant from, Instant to) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> owes = new ArrayList<>();
        query("""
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
        List<Window> spans = new ArrayList<>();
        boolean owing = first != null;
        Instant since = first != null ? first : Instant.EPOCH;
        for (int i = 0; i < at.size(); i++) {
            Instant t = at.get(i);
            if (owing && !owes.get(i)) {
                if (since.isBefore(t)) {
                    spans.add(new Window(since, t));
                }
            } else if (!owing && owes.get(i)) {
                since = t;
            } else if (owing && t.isBefore(since)) {
                since = t; // owed from a boot that lists it before its first tick arrived
            }
            owing = owes.get(i);
        }
        if (owing) {
            spans.add(new Window(since, FAR_FUTURE));
        }
        return spans.stream().filter(w -> w.to().isAfter(from) && w.from().isBefore(to)).toList();
    }

    /** The spans of a run the belt held this market quarantined (B17, D25 refined 2026-10-17): from its quarantine to its
     * release (E10-T4, R7) or the run's end — it observes nothing in them, whatever the connection said. A quarantine
     * while one is open, or a release with none open, changes nothing. */
    private List<Window> quarantined(String epic, ProcessRun run) {
        List<Instant> at = new ArrayList<>();
        List<Boolean> quarantine = new ArrayList<>();
        query("""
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
        List<Window> spans = new ArrayList<>();
        @Nullable Instant since = null;
        for (int i = 0; i < at.size(); i++) {
            if (since == null && quarantine.get(i)) {
                since = at.get(i);
            } else if (since != null && !quarantine.get(i)) {
                spans.add(new Window(since, at.get(i)));
                since = null;
            }
        }
        if (since != null) {
            spans.add(new Window(since, run.to()));
        }
        return spans;
    }

    /** {@code windows} with every span of {@code cut} taken out of them. */
    private static List<Window> without(List<Window> windows, List<Window> cut) {
        List<Window> left = new ArrayList<>(windows);
        for (Window c : cut) {
            List<Window> next = new ArrayList<>();
            for (Window w : left) {
                if (!c.from().isAfter(w.from()) && !c.to().isBefore(w.to())) {
                    continue; // wholly inside the cut
                }
                if (c.to().isBefore(w.from()) || c.from().isAfter(w.to())) {
                    next.add(w); // untouched
                    continue;
                }
                if (w.from().isBefore(c.from())) {
                    next.add(new Window(w.from(), c.from()));
                }
                if (c.to().isBefore(w.to())) {
                    next.add(new Window(c.to(), w.to()));
                }
            }
            left = next;
        }
        return left;
    }

    private @Nullable Instant lastSignBefore(String epic, Instant boot) {
        return instant("""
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

    @Override
    public Set<Instant> barMinutes(String epic, Instant from, Instant to) {
        return query("""
                SELECT start_utc FROM bars_1m WHERE user_id = ? AND source_id IN (?, ?) AND instrument_id = ?
                  AND start_utc >= ? AND start_utc < ?""",
                epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, restSourceId);
                    s.setShort(4, id);
                    s.setObject(5, Jdbc.utc(from));
                    s.setObject(6, Jdbc.utc(to));
                }, r -> {
                    Set<Instant> minutes = new HashSet<>();
                    while (r.next()) {
                        minutes.add(r.getObject(1, OffsetDateTime.class).toInstant());
                    }
                    return minutes;
                });
    }

    @Override
    public Set<Instant> healedMinutes(String epic, Instant from, Instant to) {
        return query("""
                SELECT start_utc FROM bars_1m WHERE user_id = ? AND source_id = ? AND instrument_id = ?
                  AND start_utc >= ? AND start_utc < ?""", epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, restSourceId);
                    s.setShort(3, id);
                    s.setObject(4, Jdbc.utc(from));
                    s.setObject(5, Jdbc.utc(to));
                }, r -> {
                    Set<Instant> minutes = new HashSet<>();
                    while (r.next()) {
                        minutes.add(r.getObject(1, OffsetDateTime.class).toInstant());
                    }
                    return minutes;
                });
    }

    @Override
    public void writeHealed(List<Bar1m> bars) {
        if (bars.isEmpty()) {
            return;
        }
        PostgresStore healed = new PostgresStore(dataSource, userName, restSourceName);
        try {
            for (Bar1m bar : bars) {
                healed.write(bar);
            }
        } finally {
            healed.close();
        }
    }

    @Override
    public List<OpenGap> openGapsEnding(String epic, Instant from, Instant to) {
        return query("""
                SELECT id, gap_from_utc, gap_to_utc FROM bar_gaps WHERE user_id = ? AND source_id = ? AND instrument_id = ?
                  AND healed_at_utc IS NULL AND gap_to_utc >= ? AND gap_to_utc < ? ORDER BY gap_from_utc""",
                epic, (s, id) -> {
                    s.setShort(1, userId);
                    s.setShort(2, streamSourceId);
                    s.setShort(3, id);
                    s.setObject(4, Jdbc.utc(from));
                    s.setObject(5, Jdbc.utc(to));
                }, r -> {
                    List<OpenGap> gaps = new ArrayList<>();
                    while (r.next()) {
                        gaps.add(new OpenGap(r.getLong(1), r.getObject(2, OffsetDateTime.class).toInstant(),
                                r.getObject(3, OffsetDateTime.class).toInstant()));
                    }
                    return gaps;
                });
    }

    @Override
    public void closeGap(long id, Instant healedAt, String outcome) {
        update("UPDATE bar_gaps SET healed_at_utc = ?, heal_outcome = ? WHERE id = ?", s -> {
            s.setObject(1, Jdbc.utc(healedAt));
            s.setString(2, outcome);
            s.setLong(3, id);
        });
    }

    @Override
    public void recordHealedGap(String epic, Run run, Instant healedAt, String outcome) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                INSERT INTO bar_gaps (user_id, source_id, instrument_id, gap_from_utc, gap_to_utc, missing_minutes,
                    healed_at_utc, heal_outcome)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT ON CONSTRAINT bar_gaps_span DO UPDATE SET
                    healed_at_utc = EXCLUDED.healed_at_utc, heal_outcome = EXCLUDED.heal_outcome""")) {
            s.setShort(1, userId);
            s.setShort(2, streamSourceId);
            s.setShort(3, instruments.idFor(c, epic));
            s.setObject(4, Jdbc.utc(run.from()));
            s.setObject(5, Jdbc.utc(run.to()));
            s.setLong(6, run.minutes());
            s.setObject(7, Jdbc.utc(healedAt));
            s.setString(8, outcome);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("bar_gaps write failed", e);
        }
    }

    // --- plumbing ---------------------------------------------------------------------------

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement statement, short instrumentId) throws SQLException;
    }

    @FunctionalInterface
    private interface Reader<T> {
        T read(ResultSet result) throws SQLException;
    }

    private <T> T query(String sql, String epic, Binder binder, Reader<T> reader) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            binder.bind(s, instruments.idFor(c, epic));
            try (ResultSet r = s.executeQuery()) {
                return reader.read(r);
            }
        } catch (SQLException e) {
            throw new PersistenceException("heal read failed", e);
        }
    }

    private @Nullable Instant instant(String sql, String epic, Binder binder) {
        return query(sql, epic, binder, r -> {
            if (!r.next()) {
                return null;
            }
            OffsetDateTime t = r.getObject(1, OffsetDateTime.class);
            return t == null ? null : t.toInstant();
        });
    }

    @FunctionalInterface
    private interface Setter {
        void set(PreparedStatement statement) throws SQLException;
    }

    private void update(String sql, Setter setter) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            setter.set(s);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("heal write failed", e);
        }
    }
}
