package dev.amfshr.tradebench.marketdata.heal;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.db.InstrumentIds;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/** The heal's JDBC for one user and its stream and REST sources: their ids resolved once, a pooled connection per call,
 * and an epic's instrument id handed to the binder of the query that reads it. Thread-safe. */
final class HealQueries {

    /** The open end of a span that has not ended. */
    static final Instant FAR_FUTURE = Instant.parse("9999-12-31T00:00:00Z");

    private final DataSource dataSource;
    private final String userName;
    private final String restSourceName;
    private final short userId;
    private final short streamSourceId;
    private final short restSourceId;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    HealQueries(DataSource dataSource, String userName, String streamSourceName, String restSourceName) {
        this.dataSource = dataSource;
        this.userName = userName;
        this.restSourceName = restSourceName;
        try (Connection c = dataSource.getConnection()) {
            this.userId = Jdbc.lookupId(c, "SELECT id FROM users WHERE name = ?", userName, "user");
            this.streamSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", streamSourceName, "source");
            this.restSourceId = Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", restSourceName, "source");
        } catch (SQLException e) {
            throw new PersistenceException("heal store initialisation failed", e);
        }
    }

    short userId() {
        return userId;
    }

    short streamSourceId() {
        return streamSourceId;
    }

    short restSourceId() {
        return restSourceId;
    }

    Connection connection() throws SQLException {
        return dataSource.getConnection();
    }

    /** The user and the REST source looked up again on {@code c}: the first statements a healed-bar write runs. */
    void lookUpWriter(Connection c) throws SQLException {
        Jdbc.lookupId(c, "SELECT id FROM users WHERE name = ?", userName, "user");
        Jdbc.lookupId(c, "SELECT id FROM sources WHERE name = ?", restSourceName, "source");
    }

    short idFor(Connection on, String epic) throws SQLException {
        return instruments.idFor(on, epic);
    }

    @FunctionalInterface
    interface Binder {
        void bind(PreparedStatement statement, short instrumentId) throws SQLException;
    }

    @FunctionalInterface
    interface Reader<T> {
        T read(ResultSet result) throws SQLException;
    }

    <T> T query(String sql, String epic, Binder binder, Reader<T> reader) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            binder.bind(s, instruments.idFor(c, epic));
            try (ResultSet r = s.executeQuery()) {
                return reader.read(r);
            }
        } catch (SQLException e) {
            throw new PersistenceException("heal read failed", e);
        }
    }

    @Nullable Instant instant(String sql, String epic, Binder binder) {
        return query(sql, epic, binder, r -> {
            if (!r.next()) {
                return null;
            }
            OffsetDateTime t = r.getObject(1, OffsetDateTime.class);
            return t == null ? null : t.toInstant();
        });
    }

    @FunctionalInterface
    interface Setter {
        void set(PreparedStatement statement) throws SQLException;
    }

    void update(String sql, Setter setter) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            setter.set(s);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("heal write failed", e);
        }
    }
}
