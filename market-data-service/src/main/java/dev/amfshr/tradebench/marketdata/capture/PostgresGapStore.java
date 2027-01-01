package dev.amfshr.tradebench.marketdata.capture;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import dev.amfshr.tradebench.marketdata.db.InstrumentIds;
import dev.amfshr.tradebench.marketdata.db.Jdbc;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;

/** The bar gaps capture detects, in Postgres under one user and source. Each record borrows a pooled connection for its
 * one statement, off the capture hot path. Thread-safe. */
public final class PostgresGapStore implements GapStore {

    private static final String INSERT_GAP = """
            INSERT INTO bar_gaps (user_id, source_id, instrument_id, gap_from_utc, gap_to_utc,
                missing_minutes)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT ON CONSTRAINT bar_gaps_span DO NOTHING""";

    private final DataSource dataSource;
    private final short userId;
    private final short sourceId;
    private final InstrumentIds instruments = new InstrumentIds(new ConcurrentHashMap<>());

    public PostgresGapStore(DataSource dataSource, String userName, String sourceName) {
        this.dataSource = dataSource;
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
    public void record(GapDetector.Gap gap) {
        try (Connection connection = dataSource.getConnection();
                PreparedStatement statement = connection.prepareStatement(INSERT_GAP)) {
            statement.setShort(1, userId);
            statement.setShort(2, sourceId);
            statement.setShort(3, instruments.idFor(connection, gap.epic()));
            statement.setObject(4, Jdbc.utc(gap.gapFromUtc()));
            statement.setObject(5, Jdbc.utc(gap.gapToUtc()));
            statement.setInt(6, Math.toIntExact(gap.missingMinutes()));
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new PersistenceException("gap write failed", e);
        }
    }
}
