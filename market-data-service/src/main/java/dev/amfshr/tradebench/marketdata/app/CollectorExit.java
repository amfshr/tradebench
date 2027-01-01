package dev.amfshr.tradebench.marketdata.app;

import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.marketdata.launcher.Launcher;

/**
 * How the collector leaves when it cannot go on: the exit code that tells the launcher to restart it (1) or park its key
 * ({@link Launcher#EXIT_REFUSED}), and the fatal line said before it goes.
 */
final class CollectorExit {

    private final Consumer<String> log;

    CollectorExit(Consumer<String> log) {
        this.log = log;
    }

    /** Fail loud and leave: the launcher restarts us, or parks us for a refused exit. Off the calling thread, because the shutdown hook joins
     * the worker threads and a thread parked inside Runtime.exit never finishes — the join would time out every time. */
    void exitLoud(String message) {
        exitLoud(message, 1);
    }

    void exitLoud(String message, int code) {
        log.accept(message + (code == Launcher.EXIT_REFUSED ? "; exiting " + Launcher.EXIT_REFUSED + " — a restart cannot help (B48)"
                : "; exiting for the process supervisor to restart"));
        new Thread(() -> System.exit(code), "capture-exit").start();
    }

    /** What the supervisor's give-up does: exits loud, refused (78) when IG rejected the configuration mid-run — a key whose
     * password was rotated under it — else 1, a crash (B48). */
    static Runnable onRecoveryEnded(java.util.function.Supplier<@Nullable String> why, java.util.function.ObjIntConsumer<String> exit) {
        return () -> exit.accept("FATAL: recovery exhausted — the feed is dead", codeFor(why.get()));
    }

    /** The exit for recovery that ended {@code why}: a configuration IG rejected is refused (B48), anything else a crash. */
    static int codeFor(@Nullable String why) {
        return "fatal_config".equals(why) ? Launcher.EXIT_REFUSED : 1;
    }

    /** The exit for a start that threw: a refused setting or a configuration IG rejected — anywhere in its causes — is
     * refused (B48), anything else a crash. */
    static int codeFor(Throwable thrown) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof IgFatalConfigException) {
                return Launcher.EXIT_REFUSED;
            }
        }
        return 1;
    }
}
