package dev.amfshr.tradebench.marketdata.app;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.launcher.ChildProcess;
import dev.amfshr.tradebench.marketdata.launcher.KeyFiles;
import dev.amfshr.tradebench.marketdata.launcher.Launcher;
import dev.amfshr.tradebench.marketdata.streams.StreamPoller;
import dev.amfshr.tradebench.marketdata.streams.YamlStreamSource;

/**
 * The container's entrypoint (E10-T5, D42): the launcher, one collector process a key. A second a turn, a look at the
 * streams every {@link StreamPoller#INTERVAL}, a heartbeat — the summary line and the one dead-man ping (R8) — every
 * {@link CaptureAssembly#HEARTBEAT}. A stop stops every child, in their own shutdown order, within the grace.
 */
public final class LauncherMain {

    private LauncherMain() {
    }

    static void main() throws Exception {
        Map<String, String> env = System.getenv();
        String instance = CollectorConfig.required(env, "TRADEBENCH_INSTANCE");
        ConsoleLog log = new ConsoleLog(instance);
        Launcher launcher = new Launcher(
                new YamlStreamSource(Path.of(CollectorConfig.required(env, "TRADEBENCH_STREAMS_FILE"))),
                new KeyFiles(Path.of(CollectorConfig.required(env, "TRADEBENCH_KEYS_DIR"))),
                ChildProcess.spawner(CollectorConfig.required(env, "TRADEBENCH_CHILD_COMMAND")), System::nanoTime, log, env,
                instance, CollectorConfig.required(env, "TRADEBENCH_CHILD_HEAP"));
        URI pingTo = CollectorConfig.pingUrl(env);
        DeadManPing ping = pingTo == null ? null : new DeadManPing(pingTo, log);
        log.accept("launcher: one collector a key, from the configured streams file" // never its path: an .env value (G1)
                + (pingTo == null ? "; dead-man ping off" : "; dead-man ping on — once a heartbeat"));
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.accept("launcher: shutting down — stopping every child");
            try {
                launcher.stopAll(Launcher.GRACE);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "launcher-shutdown"));

        long second = 0;
        while (true) {
            if (second % StreamPoller.INTERVAL.toSeconds() == 0) {
                try {
                    launcher.reconcile();
                } catch (RuntimeException e) {
                    log.accept(LogLine.warn("launcher: a look at the streams failed — " + e + "; the next tries again"));
                }
            }
            launcher.tick();
            if (second > 0 && second % CaptureAssembly.HEARTBEAT.toSeconds() == 0) {
                log.accept("launcher: " + launcher.running() + " running, restarts=" + launcher.restarts());
                if (ping != null) {
                    ping.ping();
                }
            }
            Sleeper.SYSTEM.sleep(Duration.ofSeconds(1));
            second++;
        }
    }
}
