package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Every line to the console and to java.util.logging, at its own level (E1-T7, E1-T16). */
class ConsoleLogTest {

    @Test
    void theLibrariesSlf4jLogsReachJavaLoggingNotTheVoid() {
        // E1-T16: HikariCP and the AWS SDK log through SLF4J; with no binding their warnings were dropped
        // ("No SLF4J providers were found"). The JUL binding routes them to the console and the agent.
        assertTrue(org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName().contains("JDK14"),
                "SLF4J is bound to java.util.logging: " + org.slf4j.LoggerFactory.getILoggerFactory().getClass().getName());
    }
    @Test
    void aLineIsExportedAtItsOwnLevelWithoutItsTag() {
        // E1-T16: Grafana filters by level, so a warning or an error must not arrive as INFO
        List<java.util.logging.LogRecord> seen = new ArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                seen.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        ConsoleLog.LOG.addHandler(capture);
        try {
            new ConsoleLog("capture-demo-01").accept("boot");
            new ConsoleLog("capture-demo-01").accept(dev.amfshr.tradebench.marketdata.events.LogLine.warn("sink unavailable"));
            new ConsoleLog("capture-demo-01").accept(dev.amfshr.tradebench.marketdata.events.LogLine.error("jobs: heal failed"));
            new ConsoleLog("capture-demo-01").accept("FATAL: recovery exhausted");
        } finally {
            ConsoleLog.LOG.removeHandler(capture);
        }
        assertEquals(List.of(java.util.logging.Level.INFO, java.util.logging.Level.WARNING,
                java.util.logging.Level.SEVERE, java.util.logging.Level.SEVERE), seen.stream().map(java.util.logging.LogRecord::getLevel).toList());
        assertEquals(List.of("[capture-demo-01] boot", "[capture-demo-01] sink unavailable",
                "[capture-demo-01] jobs: heal failed", "[capture-demo-01] FATAL: recovery exhausted"),
                seen.stream().map(java.util.logging.LogRecord::getMessage).toList(), "the level is the record's, not its text's");
    }
    @Test
    void theCollectorsLinesGoThroughJavaLoggingSoTheAgentCanExportThem() {
        // E1-T7, in-ticket ruling 2: the OpenTelemetry agent exports java.util.logging records, not println
        List<java.util.logging.LogRecord> seen = new ArrayList<>();
        java.util.logging.Handler capture = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                seen.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        ConsoleLog.LOG.addHandler(capture);
        try {
            new ConsoleLog("capture-demo-01").accept("boot");
        } finally {
            ConsoleLog.LOG.removeHandler(capture);
        }
        assertEquals(1, seen.size());
        assertEquals("[capture-demo-01] boot", seen.getFirst().getMessage());
        assertEquals(java.util.logging.Level.INFO, seen.getFirst().getLevel());
    }
    @Test
    void aLineReachesTheConsoleEvenAfterTheLoggingSystemShutsDown() throws Exception {
        // the doctrine review's finding 2: at exit the JDK's logging hook closes every handler — a console
        // handler would close System.out and lose the shutdown hook's own last lines
        java.io.PrintStream real = System.out;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(captured, true, java.nio.charset.StandardCharsets.UTF_8));
        try {
            java.util.logging.LogManager.getLogManager().reset(); // what the JDK's shutdown hook does
            new ConsoleLog("capture-demo-01").accept("shutting down");
        } finally {
            System.setOut(real);
            java.util.logging.LogManager.getLogManager().readConfiguration(); // the rest of the JVM's tests get logging back
        }
        assertTrue(captured.toString(java.nio.charset.StandardCharsets.UTF_8).contains("[capture-demo-01] shutting down"));
    }
}
