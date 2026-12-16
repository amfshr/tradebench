package dev.amfshr.tradebench.marketdata.store;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import javax.sql.DataSource;

import dev.amfshr.tradebench.marketdata.archive.Relayout;

/** The {@code archives} manifest as the lake move reads and repoints it (E10-T9): every user's Parquet rows, each with
 * the stream source and market it names. The dumps' rows are not the move's. */
public final class PostgresRelayoutCatalogue implements Relayout.Catalogue {

    private final DataSource dataSource;

    public PostgresRelayoutCatalogue(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public List<Relayout.Row> parquetRows() {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement("""
                SELECT a.id, a.user_id, so.name, i.epic, a.kind, a.covers_date, a.object_key, a.sha256
                FROM archives a JOIN sources so ON so.id = a.source_id JOIN instruments i ON i.id = a.instrument_id
                WHERE a.kind IN ('parquet_ticks_day', 'parquet_bars_day')
                ORDER BY a.covers_date, i.epic, a.kind""");
                ResultSet r = s.executeQuery()) {
            List<Relayout.Row> rows = new ArrayList<>();
            while (r.next()) {
                rows.add(new Relayout.Row(r.getLong(1), r.getShort(2), r.getString(3), r.getString(4), r.getString(5),
                        r.getObject(6, LocalDate.class), r.getString(7), r.getString(8)));
            }
            return rows;
        } catch (SQLException e) {
            throw new PersistenceException("the archive manifest could not be read", e);
        }
    }

    @Override
    public boolean point(long id, String from, String to) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(
                "UPDATE archives SET object_key = ? WHERE id = ? AND object_key = ?")) {
            s.setString(1, to);
            s.setLong(2, id);
            s.setString(3, from);
            return s.executeUpdate() == 1;
        } catch (SQLException e) {
            throw new PersistenceException("the archive manifest row " + id + " could not be repointed", e);
        }
    }
}
