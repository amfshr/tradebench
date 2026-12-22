package dev.amfshr.tradebench.marketdata.app;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import io.opentelemetry.api.GlobalOpenTelemetry;

import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.launcher.ChildProcess;
import dev.amfshr.tradebench.marketdata.launcher.KeyFiles;
import dev.amfshr.tradebench.marketdata.launcher.Launcher;
import dev.amfshr.tradebench.marketdata.metrics.LauncherMetrics;
import dev.amfshr.tradebench.marketdata.streams.StreamPoller;
import dev.amfshr.tradebench.marketdata.streams.YamlStreamSource;

/**
 * The container's entrypoint (E10-T5, D42): the launcher, one collector process a key. A second a turn, a look at the
 * streams every {@link StreamPoller#INTERVAL}, a heartbeat — the summary line and the one dead-man ping (R8) — every
 * {@link CaptureAssembly#HEARTBEAT}, the ping only while every key the streams name has its collector running (P9); each
 * key's state and restarts as metrics (E10-T6). A stop stops every child, in their own shutdown order, within the grace.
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
                instance, ProcessHandle.current().pid(), CollectorConfig.required(env, "TRADEBENCH_CHILD_HEAP"));
        // the agent's meter when it is attached, as the collector's (E1-T16); a no-op otherwise
        new LauncherMetrics(GlobalOpenTelemetry.get().getMeter("tradebench.market-data"), launcher::health);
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
            try {
                if (second % StreamPoller.INTERVAL.toSeconds() == 0) {
                    launcher.reconcile();
                }
                launcher.tick();
            } catch (RuntimeException e) { // never the loop's end: the keys it runs would all go with it
                log.accept(LogLine.warn("launcher: a turn failed — " + e + "; the next tries again"));
            }
            if (second > 0 && second % CaptureAssembly.HEARTBEAT.toSeconds() == 0) {
                boolean healthy = launcher.everyKeyRunning();
                log.accept("launcher: " + launcher.running() + " running, restarts=" + launcher.restarts()
                        + (healthy ? "" : " — not every key is running, so no dead-man ping"));
                if (ping != null && healthy) {
                    ping.ping(); // the one check (R8) says the launcher is alive and every key's collector with it (P9)
                }
            }
            Sleeper.SYSTEM.sleep(Duration.ofSeconds(1));
            second++;
        }
    }
}
