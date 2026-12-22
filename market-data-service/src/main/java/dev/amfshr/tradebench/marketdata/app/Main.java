package dev.amfshr.tradebench.marketdata.app;

/**
 * The collector's entrypoint (D44): the environment read and checked, the key's capture opened — the database migrated
 * and the single-instance lock held before any IG contact — the shutdown hook registered before the boot, so a SIGTERM
 * during a slow start still closes the stream and the database (E1-T10 #24), then the capture runs until the process
 * ends. A start that cannot be made exits {@link dev.amfshr.tradebench.marketdata.launcher.Launcher#EXIT_REFUSED} for a
 * setting refused or a configuration IG rejected — the launcher parks the key — else 1, a crash.
 */
public final class Main {

    private Main() {
    }

    static void main() {
        try {
            CollectorConfig config = CollectorConfig.fromEnv(System.getenv());
            ApiKeyCapture capture = ApiKeyCapture.open(config, new ConsoleLog(config.instance()));
            Runtime.getRuntime().addShutdownHook(new Thread(capture::stop, "capture-shutdown"));
            capture.run();
        } catch (Exception e) { // a start that could not be made: one line and the exit that says why (B48)
            String instance = System.getenv().getOrDefault("TRADEBENCH_INSTANCE", "collector");
            new ConsoleLog(instance).accept(startFailure(e));
            e.printStackTrace(); // the whole of it on stderr, never exported: a driver's message can carry a URL (G1)
            System.exit(ApiKeyCapture.exitCodeFor(e));
        }
    }

    /** The exported line for a start that threw: a refusal of ours says which setting — it never shows a value — and
     * anything else its kind alone, since a library's message can carry an {@code .env} value (D37, G1). */
    static String startFailure(Exception e) {
        return "FATAL: the collector could not start — " + (e instanceof dev.amfshr.tradebench.ig.error.IgFatalConfigException
                || e instanceof StreamsRefusedException ? e.getMessage() : e.getClass().getName() + " (its detail on stderr)");
    }
}
