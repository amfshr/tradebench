package dev.amfshr.tradebench.marketdata.heal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;
import dev.amfshr.tradebench.marketdata.jobs.MarketsOwed;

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

    private final HealQueries queries;
    private final ObservedSpans observedSpans;
    private final OwedSpans owedSpans;
    private final HealBars healBars;
    private final short userId;
    private final short streamSourceId;

    public PostgresHealStore(DataSource dataSource, String userName, String streamSourceName, String restSourceName,
            String instance) {
        this.queries = new HealQueries(dataSource, userName, streamSourceName, restSourceName);
        this.observedSpans = new ObservedSpans(queries, instance);
        this.owedSpans = new OwedSpans(queries, instance);
        this.healBars = new HealBars(queries);
        this.userId = queries.userId();
        this.streamSourceId = queries.streamSourceId();
    }

    @Override
    public @Nullable Instant firstRecord(String epic) {
        return owedSpans.firstRecord(epic);
    }

    @Override
    public @Nullable String flagBefore(String epic, Instant at) {
        return queries.query("""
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
        return queries.query("""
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
        return observedSpans.processRuns(epic, from, to);
    }

    @Override
    public List<Window> observed(String epic, Instant from, Instant to) {
        return observedSpans.observed(epic, from, to);
    }

    @Override
    public List<String> on(LocalDate day, Collection<String> capturedNow) {
        return owedSpans.on(day, capturedNow);
    }

    @Override
    public List<Window> owed(String epic, Instant from, Instant to) {
        return owedSpans.owed(epic, from, to);
    }

    @Override
    public Set<Instant> barMinutes(String epic, Instant from, Instant to) {
        return healBars.barMinutes(epic, from, to);
    }

    @Override
    public Set<Instant> healedMinutes(String epic, Instant from, Instant to) {
        return healBars.healedMinutes(epic, from, to);
    }

    @Override
    public void writeHealed(List<Bar1m> bars) {
        healBars.writeHealed(bars);
    }

    @Override
    public List<OpenGap> openGapsEnding(String epic, Instant from, Instant to) {
        return queries.query("""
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
        queries.update("UPDATE bar_gaps SET healed_at_utc = ?, heal_outcome = ? WHERE id = ?", s -> {
            s.setObject(1, Jdbc.utc(healedAt));
            s.setString(2, outcome);
            s.setLong(3, id);
        });
    }

    @Override
    public void recordHealedGap(String epic, Run run, Instant healedAt, String outcome) {
        try (Connection c = queries.connection(); PreparedStatement s = c.prepareStatement("""
                INSERT INTO bar_gaps (user_id, source_id, instrument_id, gap_from_utc, gap_to_utc, missing_minutes,
                    healed_at_utc, heal_outcome)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT ON CONSTRAINT bar_gaps_span DO UPDATE SET
                    healed_at_utc = EXCLUDED.healed_at_utc, heal_outcome = EXCLUDED.heal_outcome""")) {
            s.setShort(1, userId);
            s.setShort(2, streamSourceId);
            s.setShort(3, queries.idFor(c, epic));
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
}
