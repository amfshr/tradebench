package dev.amfshr.tradebench.marketdata.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

import org.jspecify.annotations.Nullable;

/**
 * The JDBC idioms every feature's Postgres store shares. SQL failures pass through as
 * {@link SQLException}: each store's own catch decides what a failure means — the capture path breaks
 * its sink, the others throw a {@link PersistenceException} for the caller to count.
 */
public final class Jdbc {

    private Jdbc() {
    }

    /** One seeded id by name. The schema seeds are the source of truth, so an unknown name is
     * refused, never invented. */
    public static short lookupId(Connection on, String sql, String name, String kind) throws SQLException {
        try (PreparedStatement statement = on.prepareStatement(sql)) {
            statement.setString(1, name);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new IllegalStateException("unknown " + kind + " '" + name
                            + "' — schema seeds are the source of truth; refusing to invent one");
                }
                return result.getShort(1);
            }
        }
    }

    /** A seeded user's id by name; an unknown name is refused as {@link #lookupId} refuses it. */
    public static short userId(Connection on, String name) throws SQLException {
        return lookupId(on, "SELECT id FROM users WHERE name = ?", name, "user");
    }

    /** A seeded source's id by name; an unknown name is refused as {@link #lookupId} refuses it. */
    public static short sourceId(Connection on, String name) throws SQLException {
        return lookupId(on, "SELECT id FROM sources WHERE name = ?", name, "source");
    }

    public static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public static @Nullable OffsetDateTime utcOrNull(@Nullable Instant instant) {
        return instant == null ? null : utc(instant);
    }
}
