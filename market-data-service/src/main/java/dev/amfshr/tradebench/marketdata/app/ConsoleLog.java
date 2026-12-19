package dev.amfshr.tradebench.marketdata.app;

import java.time.Instant;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import dev.amfshr.tradebench.marketdata.events.LogLine;

/**
 * Every line the collector says goes to two places (E1-T7, in-ticket ruling 2): the console, by println as ever — which
 * survives the JDK's logging shutdown hook, the one that closes every handler and would take the shutdown hook's own
 * last lines with it — and java.util.logging, handler-less, for the OpenTelemetry agent to export to Grafana when it
 * rides. Each line names its instance.
 */
final class ConsoleLog implements Consumer<String> {

    static final Logger LOG = exportOnlyLogger();

    private final String instance;

    ConsoleLog(String instance) {
        this.instance = instance;
    }

    private static Logger exportOnlyLogger() {
        Logger logger = Logger.getLogger("tradebench.market-data");
        logger.setUseParentHandlers(false); // no console handler: the console line is println's
        return logger;
    }

    /** The console line as given; the exported record at the line's own level (E1-T16 — {@link LogLine}). */
    @Override
    public void accept(String message) {
        System.out.println(Instant.now() + " [" + instance + "] " + message);
        Level level = switch (LogLine.severityOf(message)) {
            case ERROR -> Level.SEVERE;
            case WARN -> Level.WARNING;
            case INFO -> Level.INFO;
        };
        LOG.log(level, "[" + instance + "] " + LogLine.text(message));
    }
}
