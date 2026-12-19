package dev.amfshr.tradebench.marketdata.app;

/**
 * The collector's entrypoint (D44): the environment read and checked, the key's capture opened — the database migrated
 * and the single-instance lock held before any IG contact — the shutdown hook registered before the boot, so a SIGTERM
 * during a slow start still closes the stream and the database (E1-T10 #24), then the capture runs until the process
 * ends.
 */
public final class Main {

    private Main() {
    }

    static void main() throws Exception {
        CollectorConfig config = CollectorConfig.fromEnv(System.getenv());
        ApiKeyCapture capture = ApiKeyCapture.open(config, new ConsoleLog(config.instance()));
        Runtime.getRuntime().addShutdownHook(new Thread(capture::stop, "capture-shutdown"));
        capture.run();
    }
}
