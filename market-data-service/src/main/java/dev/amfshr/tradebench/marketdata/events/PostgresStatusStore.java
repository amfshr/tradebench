package dev.amfshr.tradebench.marketdata.events;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import dev.amfshr.tradebench.marketdata.db.InstrumentIds;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/** The capture status rows in Postgres for one instance: the upsert and the deletion of the rows left out share one
 * pooled connection a call. Thread-safe. */
public final class PostgresStatusStore implements StatusStore {

    private static final String UPSERT_STATUS = """
            INSERT INTO capture_status (instance, instrument_id, updated_at_utc, stream_state,
                market_state, last_tick_at_utc, last_bar_at_utc, ticks_total, bars_total,
                dropped_ticks, malformed, reconnects_total, db_pending)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (instance, instrument_id) DO UPDATE SET
                updated_at_utc = EXCLUDED.updated_at_utc, stream_state = EXCLUDED.stream_state,
                market_state = EXCLUDED.market_state, last_tick_at_utc = EXCLUDED.last_tick_at_utc,
                last_bar_at_utc = EXCLUDED.last_bar_at_utc, ticks_total = EXCLUDED.ticks_total,
                bars_total = EXCLUDED.bars_total, dropped_ticks = EXCLUDED.dropped_ticks,
                malformed = EXCLUDED.malformed, reconnects_total = EXCLUDED.reconnects_total,
                db_pending = EXCLUDED.db_pending""";

    private final DataSource dataSource;
    private final String instance;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    public PostgresStatusStore(DataSource dataSource, String instance) {
        this.dataSource = dataSource;
        this.instance = instance;
    }

    /** Every row in one batch on one connection: the heartbeat waits for the pool once (#22). */
    @Override
    public void upsert(List<CaptureStatus> rows) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(UPSERT_STATUS)) {
            for (CaptureStatus status : rows) {
                bind(statement, connection, status);
                statement.addBatch();
            }
            statement.executeBatch();
            retireStatuses(connection, rows);
        } catch (SQLException e) {
            throw new PersistenceException("status upsert failed", e);
        }
    }

    private void retireStatuses(Connection connection, List<CaptureStatus> kept) throws SQLException {
        Short[] ids = new Short[kept.size()];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = instruments.idFor(connection, kept.get(i).epic());
        }
        try (PreparedStatement delete = connection.prepareStatement(
                "DELETE FROM capture_status WHERE instance = ? AND NOT (instrument_id = ANY (?))")) {
            delete.setString(1, instance);
            delete.setArray(2, connection.createArrayOf("smallint", ids));
            delete.executeUpdate();
        }
    }

    private void bind(PreparedStatement statement, Connection connection, CaptureStatus status)
            throws SQLException {
        statement.setString(1, instance);
        statement.setShort(2, instruments.idFor(connection, status.epic()));
        statement.setObject(3, Jdbc.utc(status.updatedAtUtc()));
        statement.setString(4, status.streamState().db());
        statement.setString(5, status.marketState());
        statement.setObject(6, Jdbc.utcOrNull(status.lastTickAtUtc()));
        statement.setObject(7, Jdbc.utcOrNull(status.lastBarAtUtc()));
        statement.setLong(8, status.ticksTotal());
        statement.setLong(9, status.barsTotal());
        statement.setLong(10, status.droppedTicks());
        statement.setLong(11, status.malformed());
        statement.setLong(12, status.reconnectsTotal());
        if (status.dbPending() != null) {
            statement.setInt(13, status.dbPending());
        } else {
            statement.setNull(13, Types.INTEGER);
        }
    }
}
