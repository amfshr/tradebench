package dev.amfshr.tradebench.marketdata.launcher;

import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.streams.StreamSource;

/**
 * One collector process a key (E10-T5, D42). {@link #reconcile} compares the keys the streams name with the children it
 * runs — level-triggered (D45): a key added starts its child, a key gone stops it, a key whose owner or environment changed
 * restarts it; a key's markets are its child's own to change in place (E10-T4). {@link #tick} restarts a crashed child on a
 * back-off — 5 s, doubling to 5 minutes, never giving up, reset once a child ran 10 minutes (R2); a child that exits 0
 * stopped cleanly and is not restarted. Each child gets the launcher's environment less every credential and the launcher's
 * own settings, plus its key's env file alone, its key, its instance {@code <box>-<key>} and its heap (R4–R6).
 */
public final class Launcher {

    public static final Duration BACKOFF_BASE = Duration.ofSeconds(5);
    public static final Duration BACKOFF_CAP = Duration.ofMinutes(5);
    public static final Duration HEALTHY = Duration.ofMinutes(10);
    /** How long a stopped child is given to drain and close — inside compose's 30 s stop grace. */
    public static final Duration GRACE = Duration.ofSeconds(25);

    /** The launcher's own settings — read by it, never handed to a child. */
    public static final List<String> LAUNCHER_ONLY = List.of("TRADEBENCH_KEYS_DIR", "TRADEBENCH_CHILD_HEAP",
            "TRADEBENCH_CHILD_COMMAND", "TRADEBENCH_PING_URL");

    private static final class Child {
        KeyAssignment assignment;
        @Nullable ChildProcess process;
        long startedAt;
        int crashes;
        long restartAt;
        boolean stoppedCleanly;

        Child(KeyAssignment assignment) {
            this.assignment = assignment;
        }
    }

    private final StreamSource source;
    private final KeyFiles keys;
    private final ChildProcess.Spawner spawner;
    private final LongSupplier monotonicNanos;
    private final Consumer<String> log;
    private final Map<String, String> launcherEnv;
    private final String boxInstance;
    private final String childHeap;
    private final Map<String, Child> children = new LinkedHashMap<>();
    private final Set<String> keysWithoutFile = new HashSet<>();
    private @Nullable String lastRefusal;
    private long restarts;

    public Launcher(StreamSource source, KeyFiles keys, ChildProcess.Spawner spawner, LongSupplier monotonicNanos,
            Consumer<String> log, Map<String, String> launcherEnv, String boxInstance, String childHeap) {
        this.source = source;
        this.keys = keys;
        this.spawner = spawner;
        this.monotonicNanos = monotonicNanos;
        this.log = log;
        this.launcherEnv = Map.copyOf(launcherEnv);
        this.boxInstance = boxInstance;
        this.childHeap = childHeap;
    }

    /** One look at the streams: the keys they name against the children running. Refused streams keep every child. */
    public void reconcile() throws InterruptedException {
        Map<String, KeyAssignment> wanted = new LinkedHashMap<>();
        try {
            StreamCatalog.from(source.load()).keys().forEach(key -> wanted.put(key.key(), key));
        } catch (InvalidStreamsException e) {
            String refusal = "the streams are invalid: " + e.getMessage();
            if (!refusal.equals(lastRefusal)) {
                log.accept(LogLine.error("launcher: " + refusal + " — refused; the running children are kept"));
                lastRefusal = refusal;
            }
            return;
        }
        lastRefusal = null;
        for (String key : List.copyOf(children.keySet())) {
            if (!wanted.containsKey(key)) {
                stop(key, "its key left the streams");
            }
        }
        keysWithoutFile.retainAll(wanted.keySet());
        for (KeyAssignment key : wanted.values()) {
            Child child = children.get(key.key());
            if (child == null) {
                start(key);
            } else if (!child.assignment.user().equals(key.user()) || child.assignment.environment() != key.environment()) {
                stop(key.key(), "its owner or environment changed — a restart-level change (D42)");
                start(key);
            } else {
                child.assignment = key; // its markets: the child's own to change in place (E10-T4)
            }
        }
    }

    /** One second's turn: a child that exited is judged, a crashed one restarted once its back-off is due. */
    public void tick() {
        long now = monotonicNanos.getAsLong();
        for (Map.Entry<String, Child> entry : List.copyOf(children.entrySet())) {
            String key = entry.getKey();
            Child child = entry.getValue();
            if (child.process != null) {
                OptionalInt exit = child.process.exit();
                if (exit.isEmpty()) {
                    continue;
                }
                child.process = null;
                if (exit.getAsInt() == 0) {
                    child.stoppedCleanly = true;
                    log.accept("launcher: " + key + " exited cleanly — not restarted");
                    continue;
                }
                if (now - child.startedAt >= HEALTHY.toNanos()) {
                    child.crashes = 0; // it ran well: this crash starts the ladder afresh
                }
                Duration wait = backoff(child.crashes);
                child.crashes++;
                child.restartAt = now + wait.toNanos();
                log.accept(LogLine.error("launcher: " + key + " exited " + exit.getAsInt() + " — restarted in " + wait
                        + " (crash " + child.crashes + ")"));
            } else if (!child.stoppedCleanly && now - child.restartAt >= 0) {
                Optional<Map<String, String>> credentials = keys.of(key);
                if (credentials.isEmpty()) {
                    children.remove(key);
                    noFile(key);
                    continue;
                }
                restarts++;
                spawn(child, credentials.get());
            }
        }
    }

    /** Stops every child — each asked, all given the grace together, any still running then killed. */
    public void stopAll(Duration grace) throws InterruptedException {
        for (Child child : children.values()) {
            if (child.process != null) {
                child.process.stop();
            }
        }
        long deadline = monotonicNanos.getAsLong() + grace.toNanos();
        for (Map.Entry<String, Child> entry : children.entrySet()) {
            ChildProcess process = entry.getValue().process;
            if (process != null && !process.awaitExit(Duration.ofNanos(Math.max(0, deadline - monotonicNanos.getAsLong())))) {
                log.accept(LogLine.warn("launcher: " + entry.getKey() + " did not stop within " + grace + " — killed"));
                process.kill();
            }
        }
        children.clear();
    }

    public int running() {
        return (int) children.values().stream().filter(child -> child.process != null).count();
    }

    public long restarts() {
        return restarts;
    }

    static Duration backoff(int crashes) {
        Duration wait = BACKOFF_BASE.multipliedBy(1L << Math.min(crashes, 30));
        return wait.compareTo(BACKOFF_CAP) > 0 ? BACKOFF_CAP : wait;
    }

    private void start(KeyAssignment key) {
        Optional<Map<String, String>> credentials = keys.of(key.key());
        if (credentials.isEmpty()) {
            noFile(key.key());
            return;
        }
        keysWithoutFile.remove(key.key());
        Child child = new Child(key);
        children.put(key.key(), child);
        spawn(child, credentials.get());
    }

    private void noFile(String key) {
        if (keysWithoutFile.add(key)) {
            log.accept(LogLine.error("launcher: " + key + " has no env file in the keys folder — refused; the other keys run"));
        }
    }

    private void spawn(Child child, Map<String, String> credentials) {
        String key = child.assignment.key();
        child.process = spawner.start(key, childEnv(key, credentials));
        child.startedAt = monotonicNanos.getAsLong();
        log.accept("launcher: " + key + " started as " + instanceOf(key));
    }

    private void stop(String key, String why) throws InterruptedException {
        Child child = children.remove(key);
        if (child == null || child.process == null) {
            return;
        }
        log.accept("launcher: stopping " + key + " — " + why);
        child.process.stop();
        if (!child.process.awaitExit(GRACE)) {
            log.accept(LogLine.warn("launcher: " + key + " did not stop within " + GRACE + " — killed"));
            child.process.kill();
        }
    }

    /** What a child is given: the launcher's environment less every credential and the launcher's own settings, then its
     * key's env file, its key, its instance, its tie to the launcher and its heap (R3–R6). */
    Map<String, String> childEnv(String key, Map<String, String> credentials) {
        Map<String, String> env = new LinkedHashMap<>(launcherEnv);
        env.keySet().removeIf(name -> name.startsWith("IG_") || LAUNCHER_ONLY.contains(name));
        env.putAll(credentials);
        String instance = instanceOf(key);
        env.put("TRADEBENCH_KEY", key);
        env.put("TRADEBENCH_INSTANCE", instance);
        env.put("TRADEBENCH_LAUNCHED", "true");
        env.put("JAVA_OPTS", "-Xmx" + childHeap);
        if (env.containsKey("OTEL_RESOURCE_ATTRIBUTES")) {
            env.put("OTEL_RESOURCE_ATTRIBUTES", "service.instance.id=" + instance); // its metrics its own (T6)
        }
        return env;
    }

    String instanceOf(String key) {
        return boxInstance + "-" + key;
    }
}
