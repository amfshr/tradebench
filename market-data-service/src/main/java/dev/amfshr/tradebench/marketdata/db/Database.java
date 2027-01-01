package dev.amfshr.tradebench.marketdata.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Properties;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.jspecify.annotations.Nullable;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * Pooled Postgres access; Flyway migrates at connect — no persistence ⇒ do not run. The pool waits
 * {@link #CONNECTION_TIMEOUT} for a connection, not Hikari's 30s: while Postgres is down a Tier-2
 * write or the sink's recovery fails fast into its caller's backoff, and the heartbeat is held at
 * most that long per market. Every connection — pooled or dedicated —
 * carries a {@link #SOCKET_TIMEOUT}, a {@code connectTimeout} of {@link #CONNECTION_TIMEOUT} (so a raw
 * connect against a host that drops packets — the lock's heartbeat re-connect — is bounded by
 * us, not the driver's default) and TCP keep-alive: a half-open connection must
 * surface as a {@link PersistenceException} the hold can see, never a silent hang in a socket
 * read. The longest statements are the prune's delete of one market-day's ticks and the archive's read of them
 * (a busy day's delete took 0.4 s on a laptop); one that overran would fail and roll back, keeping the day.
 */
public final class Database implements AutoCloseable {

    static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(5);
    static final Duration SOCKET_TIMEOUT = Duration.ofSeconds(30);

    private final HikariDataSource dataSource;
    private final String jdbcUrl;
    private final Properties connectionProperties;

    private Database(HikariDataSource dataSource, String jdbcUrl, Properties connectionProperties) {
        this.dataSource = dataSource;
        this.jdbcUrl = jdbcUrl;
        this.connectionProperties = connectionProperties;
    }

    /** A login for the database's owner, kept apart from the app's: Flyway's DDL needs it, the
     * running service never should. */
    public record Credentials(String user, String password) {
        @Override
        public String toString() {
            return "Credentials[user=" + user + ", password=***]"; // never a password in a log line (G1)
        }
    }

    public static Database connect(String jdbcUrl, String user, String password) {
        return connect(jdbcUrl, user, password, null, SOCKET_TIMEOUT);
    }

    /** As above, migrating as {@code migrator} when given — the owner role — while the pool connects as
     * {@code user}, the DML-only app role (deploy/postgres/roles.sql). Without one, the pool's own login
     * migrates, as a local database's single superuser does. */
    public static Database connect(String jdbcUrl, String user, String password, @Nullable Credentials migrator) {
        return connect(jdbcUrl, user, password, migrator, SOCKET_TIMEOUT);
    }

    /** As above with the socket timeout chosen — a test pauses the server and must not wait 30s. The driver
     * counts it in whole seconds: a fraction is dropped, and under a second means none at all. */
    public static Database connect(String jdbcUrl, String user, String password, Duration socketTimeout) {
        return connect(jdbcUrl, user, password, null, socketTimeout);
    }

    private static Database connect(String jdbcUrl, String user, String password, @Nullable Credentials migrator,
            Duration socketTimeout) {
        Properties properties = new Properties();
        properties.setProperty("user", user);
        properties.setProperty("password", password);
        properties.setProperty("socketTimeout", String.valueOf(socketTimeout.toSeconds()));
        properties.setProperty("connectTimeout", String.valueOf(CONNECTION_TIMEOUT.toSeconds()));
        properties.setProperty("tcpKeepAlive", "true");
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(jdbcUrl);
        config.setUsername(user);
        config.setPassword(password);
        config.setMaximumPoolSize(4);
        config.setConnectionTimeout(CONNECTION_TIMEOUT.toMillis());
        config.addDataSourceProperty("socketTimeout", properties.getProperty("socketTimeout"));
        config.addDataSourceProperty("connectTimeout", properties.getProperty("connectTimeout"));
        config.addDataSourceProperty("tcpKeepAlive", "true");
        HikariDataSource dataSource = new HikariDataSource(config);
        if (migrator == null) {
            Flyway.configure().dataSource(dataSource).load().migrate();
        } else {
            Flyway.configure().dataSource(jdbcUrl, migrator.user(), migrator.password()).load().migrate();
        }
        return new Database(dataSource, jdbcUrl, properties);
    }

    public DataSource dataSource() {
        return dataSource;
    }

    /** A raw, non-pooled session — for locks whose lifetime must equal the connection's. */
    public Connection dedicatedConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, connectionProperties);
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
