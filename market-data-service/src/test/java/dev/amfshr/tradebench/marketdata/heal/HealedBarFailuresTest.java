package dev.amfshr.tradebench.marketdata.heal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.OhlcPrices;
import dev.amfshr.tradebench.marketdata.db.PersistenceException;
import dev.amfshr.tradebench.marketdata.testutil.PostgresTestBase;

/** What a failed healed-bar write says: the text lands in the heal's job run record. */
class HealedBarFailuresTest extends PostgresTestBase {

    private static final String DAX = "IX.D.DAX.DAILY.IP";
    private static final Set<String> STATEMENT_RUNS = Set.of("execute", "executeQuery", "executeUpdate");

    private boolean connectionsRefused;
    private boolean statementsRefused;
    private boolean writesFail;
    private boolean closesFail; // the connection's close: the statements still close
    private PostgresHealStore heal;

    @BeforeEach
    void store() throws Exception {
        try (Connection c = database.dedicatedConnection(); Statement s = c.createStatement()) {
            s.execute("TRUNCATE bars_1m RESTART IDENTITY");
        }
        heal = new PostgresHealStore(failing(database.dataSource()), "platform", "ig-stream-demo", "ig-rest-demo",
                "test-run");
    }

    @Test
    void aRefusedConnectionFailsTheOpening() {
        connectionsRefused = true;
        assertEquals("PostgresStore initialisation failed", failure());
    }

    @Test
    void refusedStatementsFailTheOpening() {
        statementsRefused = true;
        assertEquals("PostgresStore initialisation failed", failure(), "the writer's lookups are its first statements");
    }

    @Test
    void aRefusedBarFailsItsWrite() {
        writesFail = true;
        assertEquals("bar write failed", failure());
    }

    @Test
    void aFailedCloseSaysSo() {
        closesFail = true;
        assertEquals("PostgresStore close failed", failure(), "the bars landed; only the close failed");
    }

    @Test
    void aFailedCloseReplacesTheWritesFailure() {
        writesFail = true;
        closesFail = true;
        assertEquals("PostgresStore close failed", failure(), "the close runs last and its failure is the one thrown");
    }

    private String failure() {
        return assertThrows(PersistenceException.class,
                () -> heal.writeHealed(List.of(bar("2026-10-15T10:01:00Z")))).getMessage();
    }

    private DataSource failing(DataSource real) {
        return proxy(DataSource.class, real, (method, result) -> {
            if (!method.getName().equals("getConnection")) {
                return result;
            }
            if (connectionsRefused) {
                ((Connection) result).close();
                throw new SQLException("synthetic connection failure");
            }
            return connection((Connection) result);
        });
    }

    private Connection connection(Connection real) {
        return proxy(Connection.class, real, (method, result) -> {
            if (method.getName().equals("close") && closesFail) {
                throw new SQLException("synthetic close failure");
            }
            return method.getName().equals("prepareStatement") ? statement((PreparedStatement) result) : result;
        });
    }

    private PreparedStatement statement(PreparedStatement real) {
        return proxy(PreparedStatement.class, real, (method, result) -> {
            boolean runs = STATEMENT_RUNS.contains(method.getName());
            if (runs && (statementsRefused || writesFail && method.getName().equals("executeUpdate"))) {
                throw new SQLException("synthetic statement failure");
            }
            return result;
        });
    }

    @FunctionalInterface
    private interface After {
        Object apply(Method method, Object result) throws Exception;
    }

    /** {@code target} called first, always — a refused close still closes — then {@code after} decides. */
    private static <T> T proxy(Class<T> type, T target, After after) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, method, args) -> {
            Object result;
            try {
                result = method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
            return after.apply(method, result);
        }));
    }

    private static Bar1m bar(String iso) {
        OhlcPrices p = new OhlcPrices(BigDecimal.ONE, BigDecimal.TWO, BigDecimal.ONE, BigDecimal.TWO);
        return new Bar1m(DAX, Instant.parse(iso), p, p, null);
    }
}
