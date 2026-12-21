package dev.amfshr.tradebench.marketdata.launcher;

import java.time.Duration;
import java.util.Map;
import java.util.OptionalInt;

/** One key's collector, as the launcher sees it — a real process in production ({@link #spawner}), a fake in its tests. */
public interface ChildProcess {

    /** Its exit code once it has exited; empty while it runs. */
    OptionalInt exit();

    /** Asks it to stop (SIGTERM — its shutdown hook drains and closes in order). */
    void stop();

    /** Ends it at once (SIGKILL) — only after it did not stop within the grace. */
    void kill();

    /** Waits up to {@code wait} for it to exit; true if it did. */
    boolean awaitExit(Duration wait) throws InterruptedException;

    /** Starts a child with exactly {@code env} as its environment. */
    @FunctionalInterface
    interface Spawner {
        ChildProcess start(String key, Map<String, String> env);
    }

    /** The real one: {@code command} run with nothing of the launcher's environment but what it is given, its output the
     * container's — each line already names its child's instance. */
    static Spawner spawner(String command) {
        return (key, env) -> {
            ProcessBuilder builder = new ProcessBuilder(command).inheritIO();
            builder.environment().clear();
            builder.environment().putAll(env);
            Process process;
            try {
                process = builder.start();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException("the child for " + key + " could not be started", e);
            }
            return new ChildProcess() {
                @Override
                public OptionalInt exit() {
                    return process.isAlive() ? OptionalInt.empty() : OptionalInt.of(process.exitValue());
                }

                @Override
                public void stop() {
                    process.destroy();
                }

                @Override
                public void kill() {
                    process.destroyForcibly();
                }

                @Override
                public boolean awaitExit(Duration wait) throws InterruptedException {
                    return process.waitFor(wait.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            };
        };
    }
}
