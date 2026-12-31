package dev.amfshr.tradebench.marketdata.events;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.db.InstrumentIds;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/**
 * The service events in Postgres, under one user, source and instance. Each write borrows a pooled connection for its
 * one statement: the callers are several low-frequency threads, never the capture hot path. Thread-safe.
 */
public final class PostgresEventLog implements EventLog {

    private static final String INSERT_EVENT = """
            INSERT INTO service_events (instance, user_id, source_id, instrument_id, category,
                event_type, severity, event_time_utc, correlation_id, detail)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)""";

    private final DataSource dataSource;
    private final String instance;
    private final short userId;
    private final short sourceId;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    public PostgresEventLog(DataSource dataSource, String userName, String sourceName,
            String instance) {
        this.dataSource = dataSource;
        this.instance = instance;
        try (Connection connection = dataSource.getConnection()) {
            this.userId = Jdbc.lookupId(connection, "SELECT id FROM users WHERE name = ?", userName,
                    "user");
            this.sourceId = Jdbc.lookupId(connection, "SELECT id FROM sources WHERE name = ?",
                    sourceName, "source");
        } catch (SQLException e) {
            throw new PersistenceException("observability store initialisation failed", e);
        }
    }

    @Override
    public void write(ServiceEvent event) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(INSERT_EVENT)) {
            statement.setString(1, instance);
            statement.setShort(2, userId);
            statement.setShort(3, sourceId);
            setInstrument(statement, 4, connection, event.epic());
            statement.setString(5, event.category().db());
            statement.setString(6, event.type().db());
            statement.setString(7, event.severity().db());
            statement.setObject(8, Jdbc.utc(event.eventTimeUtc()));
            statement.setString(9, event.correlationId());
            statement.setString(10, event.detail() == null ? null : event.detail().toString());
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("event write failed", e);
        }
    }

    private void setInstrument(PreparedStatement statement, int index, Connection connection,
            @Nullable String epic) throws SQLException {
        if (epic == null) {
            statement.setNull(index, Types.SMALLINT);
        } else {
            statement.setShort(index, instruments.idFor(connection, epic));
        }
    }
}
