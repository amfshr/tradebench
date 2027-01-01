package dev.amfshr.tradebench.marketdata.heal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.marketdata.db.BarUpsert;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/** A market's bars as the heal sees them: the minutes present from either source, those healed, and healed bars written
 * under the REST source. */
final class HealBars {

    private final HealQueries queries;
    private final short userId;
    private final short streamSourceId;
    private final short restSourceId;

    HealBars(HealQueries queries) {
        this.queries = queries;
        this.userId = queries.userId();
        this.streamSourceId = queries.streamSourceId();
        this.restSourceId = queries.restSourceId();
    }

    Set<Instant> barMinutes(String epic, Instant from, Instant to) {
        return queries.query("""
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

    Set<Instant> healedMinutes(String epic, Instant from, Instant to) {
        return queries.query("""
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

    /** Each bar its own autocommitted upsert, on one pooled connection for the call. A failure reads as capture's sink
     * reads: opening ({@code initialisation failed}), a bar ({@code bar write failed}), or closing ({@code close
     * failed}, which replaces any earlier failure). */
    void writeHealed(List<Bar1m> bars) {
        if (bars.isEmpty()) {
            return;
        }
        Connection c;
        PreparedStatement upsert;
        try {
            c = queries.connection();
        } catch (SQLException e) {
            throw new PersistenceException("PostgresStore initialisation failed", e);
        }
        try {
            queries.lookUpWriter(c);
            upsert = c.prepareStatement(BarUpsert.SQL);
        } catch (SQLException e) {
            closeQuietly(c);
            throw new PersistenceException("PostgresStore initialisation failed", e);
        }
        try {
            for (Bar1m bar : bars) {
                write(upsert, c, bar);
            }
        } finally {
            close(upsert, c); // throws from finally: a close failure replaces the write's
        }
    }

    private static void close(PreparedStatement upsert, Connection c) {
        try {
            upsert.close();
            c.close();
        } catch (SQLException e) {
            throw new PersistenceException("PostgresStore close failed", e);
        }
    }

    private static void closeQuietly(Connection c) {
        try {
            c.close();
        } catch (SQLException ignored) {
            // the opening failure is the one to report
        }
    }

    private void write(PreparedStatement upsert, Connection on, Bar1m bar) {
        try {
            BarUpsert.bind(upsert, userId, restSourceId, queries.idFor(on, bar.epic()), bar);
            upsert.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("bar write failed", e);
        }
    }
}
