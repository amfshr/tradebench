package dev.amfshr.tradebench.marketdata.launcher;

import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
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
 * restarts it once the old child has let go of the key's lock; a key's markets are its child's own to change in place
 * (E10-T4). {@link #tick} restarts a crashed child on a back-off — 5 s, doubling to 5 minutes, never giving up, reset once a
 * child ran 10 minutes (R2) — and kills a stopping child that overran the grace; a child that exits 0 stopped cleanly and is
 * not restarted. Stopping never blocks the loop. Each child gets the launcher's environment less every credential and the
 * launcher's own settings, plus its key's env file alone, its key, its instance {@code <box>-<key>}, the launcher's pid and
 * its heap (R3–R6). The shutdown hook's {@link #stopAll} runs beside the loop thread, so every entry point holds the monitor
 * and nothing starts once it has begun.
 */
public final class Launcher {

    public static final Duration BACKOFF_BASE = Duration.ofSeconds(5);
    public static final Duration BACKOFF_CAP = Duration.ofMinutes(5);
    public static final Duration HEALTHY = Duration.ofMinutes(10);
    /** How long a stopped child is given to drain and close — inside compose's 30 s stop grace. */
    public static final Duration GRACE = Duration.ofSeconds(25);
    /** How long after any crash the dead-man ping stays quiet: the healthchecks.io check alerts past 6 minutes without one
     * (a minute's period, five minutes' grace — runbook §1), so one crash passes and a crash loop is heard (P9). */
    public static final Duration PING_QUIET = Duration.ofMinutes(5);

    /** A child's exit when IG rejected its key's credentials or account, or it refused a setting — EX_CONFIG (B48): a
     * restart cannot help and a rejected login retried risks the key (broker playbook §1.6), so the key is parked — started
     * again at once when its key file or its streams change, else once {@link #PARKED_RETRY} has passed (a fix made at IG,
     * an account re-enabled, changes nothing here: one rejected login a day at most, as a quarantine's retry is capped). */
    public static final int EXIT_REFUSED = 78;
    public static final Duration PARKED_RETRY = Duration.ofHours(24);

    /** The resource attribute naming a child's key on everything it exports — Loki's {@code tradebench_key} (E10-T6); a
     * key's name is plain (letters, digits, {@code . _ -}), so it needs no escaping in {@code OTEL_RESOURCE_ATTRIBUTES}. */
    public static final String KEY_ATTRIBUTE = "tradebench.key";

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
        // a restart-level change: the old child, still letting go of the key's lock, and when it is killed if it has not
        @Nullable ChildProcess predecessor;
        long predecessorDeadline;
        // what it was started with — its streams and its key file's entries — compared, never logged
        @Nullable String startedOn;
        // refused (EXIT_REFUSED): parked on what it was started with — started again once either changes, or a day on
        @Nullable String parkedOn;
        long parkedAt;

        Child(KeyAssignment assignment) {
            this.assignment = assignment;
        }
    }

    private record Leaving(String key, String name, ChildProcess process, long deadline) {
    }

    /** Where a key stands (E10-T6): its child running; waiting out its back-off after a crash; parked, refused by IG or
     * refusing a setting (B48); refused here, its env file missing or unreadable; stopped cleanly (exit 0); or stopping —
     * its key gone from the streams, or its child being replaced. */
    public enum KeyState {
        RUNNING, BACKING_OFF, PARKED, REFUSED, STOPPED, STOPPING
    }

    /** A key's health as the metrics read it: where it stands, and its child's restarts after a crash since the launcher
     * started — never reset, so a counter. */
    public record KeyHealth(KeyState state, long restarts) {
    }

    private final StreamSource source;
    private final KeyFiles keys;
    private final ChildProcess.Spawner spawner;
    private final LongSupplier monotonicNanos;
    private final Consumer<String> log;
    private final Map<String, String> launcherEnv;
    private final String boxInstance;
    private final long launcherPid;
    private final String childHeap;
    private final Map<String, Child> children = new LinkedHashMap<>();
    // a child asked to stop (its key gone, or replaced), and when it is killed if it has not
    private final List<Leaving> leaving = new java.util.ArrayList<>();
    private final Map<String, String> refusedKeys = new HashMap<>(); // a key → the refusal last said for it
    private @Nullable String lastRefusal;
    private int keysWanted;
    private long restarts;
    private final Map<String, Long> restartsByKey = new HashMap<>();
    private long lastCrashAt = Long.MIN_VALUE;
    private volatile boolean stopping;

    public Launcher(StreamSource source, KeyFiles keys, ChildProcess.Spawner spawner, LongSupplier monotonicNanos,
            Consumer<String> log, Map<String, String> launcherEnv, String boxInstance, long launcherPid, String childHeap) {
        this.source = source;
        this.keys = keys;
        this.spawner = spawner;
        this.monotonicNanos = monotonicNanos;
        this.log = log;
        this.launcherEnv = Map.copyOf(launcherEnv);
        this.boxInstance = boxInstance;
        this.launcherPid = launcherPid;
        this.childHeap = childHeap;
    }

    /** One look at the streams: the keys they name against the children running. Refused streams keep every child. */
    public synchronized void reconcile() {
        if (stopping) {
            return;
        }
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
        keysWanted = wanted.size();
        for (String key : List.copyOf(children.keySet())) {
            if (!wanted.containsKey(key)) {
                stop(key, "its key left the streams");
            }
        }
        refusedKeys.keySet().retainAll(wanted.keySet());
        long now = monotonicNanos.getAsLong();
        for (KeyAssignment key : wanted.values()) {
            Child child = children.get(key.key());
            if (child == null) {
                start(key);
            } else if (!child.assignment.user().equals(key.user()) || child.assignment.environment() != key.environment()) {
                log.accept("launcher: restarting " + key.key() + " — its owner or environment changed (D42)");
                Child next = new Child(key);
                children.put(key.key(), next);
                if (child.process != null) {
                    child.process.stop();
                    next.predecessor = child.process; // started once it lets go of the key's lock
                    next.predecessorDeadline = now + GRACE.toNanos();
                } else if (child.predecessor != null) {
                    next.predecessor = child.predecessor; // still letting go: its successor waits on, its deadline kept
                    next.predecessorDeadline = child.predecessorDeadline;
                } else {
                    launch(next);
                }
            } else {
                String parkedOn = child.parkedOn;
                child.assignment = key; // its markets: the child's own to change in place (E10-T4)
                String current = parkedOn == null ? null : fingerprint(key);
                if (parkedOn != null && current != null && !parkedOn.equals(current)) {
                    log.accept("launcher: " + key.key() + " — its key file or its streams changed; started again");
                    unpark(child);
                }
            }
        }
    }

    /** One second's turn: a child that exited is judged, a crashed one restarted once its back-off is due, a stopping one
     * killed once it overran the grace. */
    public synchronized void tick() {
        if (stopping) {
            return; // stopAll holds the children now: a child it stopped is not a crash
        }
        long now = monotonicNanos.getAsLong();
        for (Leaving gone : List.copyOf(leaving)) {
            if (gone.process().exit().isPresent()) {
                leaving.remove(gone);
            } else if (now - gone.deadline() >= 0) {
                log.accept(LogLine.warn("launcher: " + gone.name() + " did not stop within " + GRACE + " — killed"));
                gone.process().kill();
                leaving.remove(gone);
            }
        }
        for (Map.Entry<String, Child> entry : List.copyOf(children.entrySet())) {
            String key = entry.getKey();
            Child child = entry.getValue();
            ChildProcess predecessor = child.predecessor;
            if (predecessor != null) {
                if (predecessor.exit().isEmpty()) {
                    if (now - child.predecessorDeadline < 0) {
                        continue;
                    }
                    log.accept(LogLine.warn("launcher: " + key + " did not stop within " + GRACE + " — killed"));
                    predecessor.kill();
                }
                child.predecessor = null;
                launch(child);
            } else if (child.process != null) {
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
                if (exit.getAsInt() == EXIT_REFUSED) {
                    // what was refused is what it was started with: a fix made while it ran is a change, seen at once
                    child.parkedOn = child.startedOn == null ? "" : child.startedOn;
                    child.parkedAt = now;
                    lastCrashAt = now; // the ping stays quiet: a key is not running
                    log.accept(LogLine.error("launcher: " + key + " was refused — IG rejected its credentials or account, or"
                            + " it refused a setting (exit " + EXIT_REFUSED + "); not restarted until its key file or its"
                            + " streams change, else tried again in " + PARKED_RETRY));
                    continue;
                }
                crashed(key, child, "exited " + exit.getAsInt(), now);
            } else if (child.parkedOn != null) {
                if (now - child.parkedAt >= PARKED_RETRY.toNanos()) {
                    log.accept("launcher: " + key + " parked " + PARKED_RETRY + " — tried again, in case it was fixed at IG");
                    unpark(child);
                }
            } else if (!child.stoppedCleanly && now - child.restartAt >= 0) {
                Optional<Map<String, String>> credentials = credentials(key);
                if (credentials.isEmpty()) {
                    children.remove(key); // refused, said once; the next look starts it when its file is right
                    continue;
                }
                restarts++;
                restartsByKey.merge(key, 1L, Long::sum);
                spawn(child, credentials.get());
            }
        }
    }

    /** Stops every child — each asked, all given the grace together, any still running then killed — and starts nothing
     * after: the shutdown hook calls it while the loop thread still turns. */
    public void stopAll(Duration grace) throws InterruptedException {
        stopping = true;
        synchronized (this) {
            List<Leaving> running = new java.util.ArrayList<>(leaving);
            children.forEach((key, child) -> {
                if (child.predecessor != null) {
                    running.add(new Leaving(key, key + " (being replaced)", child.predecessor, 0));
                }
                if (child.process != null) {
                    running.add(new Leaving(key, key, child.process, 0));
                }
            });
            running.forEach(gone -> gone.process().stop());
            long deadline = monotonicNanos.getAsLong() + grace.toNanos();
            for (Leaving gone : running) {
                long left = Math.max(0, deadline - monotonicNanos.getAsLong());
                if (!gone.process().awaitExit(Duration.ofNanos(left))) {
                    log.accept(LogLine.warn("launcher: " + gone.name() + " did not stop within " + grace + " — killed"));
                    gone.process().kill();
                }
            }
            children.clear();
            leaving.clear();
        }
    }

    public synchronized int running() {
        return (int) children.values().stream().filter(child -> child.process != null).count();
    }

    /** True while every key the streams name has its child running and none has crashed within {@link #PING_QUIET} — the
     * dead-man ping's condition (P9): a launcher whose keys are refused, or crash-looping, is not healthy however alive it
     * is. A refused key has no child, so it is never counted running. */
    public synchronized boolean everyKeyRunning() {
        return keysWanted > 0 && running() == keysWanted
                && (lastCrashAt == Long.MIN_VALUE || monotonicNanos.getAsLong() - lastCrashAt >= PING_QUIET.toNanos());
    }

    public synchronized long restarts() {
        return restarts;
    }

    /** Every key the launcher knows, and where it stands: each key the streams name — a refused one too — and a key gone
     * from them until its child has stopped. A key it no longer knows is absent, so its series end. A parked key whose
     * file has since gone reads refused: the keys folder is what to fix first, not IG. */
    public synchronized Map<String, KeyHealth> health() {
        Map<String, KeyHealth> health = new LinkedHashMap<>();
        leaving.forEach(gone -> health.put(gone.key(), health(gone.key(), KeyState.STOPPING)));
        refusedKeys.keySet().forEach(key -> health.put(key, health(key, KeyState.REFUSED)));
        children.forEach((key, child) -> health.put(key, health(key, child.process != null ? KeyState.RUNNING
                : child.predecessor != null ? KeyState.STOPPING
                : refusedKeys.containsKey(key) ? KeyState.REFUSED
                : child.parkedOn != null ? KeyState.PARKED
                : child.stoppedCleanly ? KeyState.STOPPED
                : KeyState.BACKING_OFF)));
        return health;
    }

    private KeyHealth health(String key, KeyState state) {
        return new KeyHealth(state, restartsByKey.getOrDefault(key, 0L));
    }

    static Duration backoff(int crashes) {
        Duration wait = BACKOFF_BASE.multipliedBy(1L << Math.min(crashes, 30));
        return wait.compareTo(BACKOFF_CAP) > 0 ? BACKOFF_CAP : wait;
    }

    /** What a parked key's start depended on — its streams and its key file's entries — compared, never logged; null while
     * its file is missing or unreadable (refused, said once), which changes nothing: it stays parked. */
    private @Nullable String fingerprint(KeyAssignment key) {
        return credentials(key.key()).map(entries -> fingerprint(key, entries)).orElse(null);
    }

    private static String fingerprint(KeyAssignment key, Map<String, String> credentials) {
        return key.hashCode() + ":" + credentials.hashCode();
    }

    private void unpark(Child child) {
        child.parkedOn = null;
        child.crashes = 0;
        launch(child);
    }

    /** A key back in the streams while its old child still lets go of the key's lock waits for it, as a replacement does —
     * started at once, it would meet the lock held and exit, a crash that never was. */
    private void start(KeyAssignment key) {
        Child child = new Child(key);
        children.put(key.key(), child);
        for (Leaving gone : List.copyOf(leaving)) {
            if (gone.key().equals(key.key())) {
                leaving.remove(gone);
                child.predecessor = gone.process(); // its grace runs on from when it was asked to stop
                child.predecessorDeadline = gone.deadline();
                return;
            }
        }
        launch(child);
    }

    /** Starts a child with its key's credentials; a missing or unreadable file refuses the key (said once) and drops it,
     * for the next look to try again. */
    private void launch(Child child) {
        Optional<Map<String, String>> credentials = credentials(child.assignment.key());
        if (credentials.isEmpty()) {
            children.remove(child.assignment.key());
            return;
        }
        spawn(child, credentials.get());
    }

    private Optional<Map<String, String>> credentials(String key) {
        String refusal;
        try {
            Optional<Map<String, String>> found = keys.of(key);
            if (found.isPresent()) {
                refusedKeys.remove(key);
                return found;
            }
            refusal = key + " has no env file in the keys folder";
        } catch (UncheckedIOException unreadable) {
            refusal = key + "'s env file cannot be read — the keys folder and its files are the image user's (uid 10001),"
                    + " 0700 and 0600";
        }
        if (!refusal.equals(refusedKeys.put(key, refusal))) {
            log.accept(LogLine.error("launcher: " + refusal + " — refused; the other keys run"));
        }
        return Optional.empty();
    }

    private void spawn(Child child, Map<String, String> credentials) {
        String key = child.assignment.key();
        long now = monotonicNanos.getAsLong();
        child.startedAt = now;
        child.startedOn = fingerprint(child.assignment, credentials);
        try {
            child.process = spawner.start(key, childEnv(key, credentials));
        } catch (RuntimeException e) {
            crashed(key, child, "could not be started (" + e.getMessage() + ")", now);
            return;
        }
        log.accept("launcher: " + key + " started as " + instanceOf(key));
    }

    private void crashed(String key, Child child, String how, long now) {
        if (now - child.startedAt >= HEALTHY.toNanos()) {
            child.crashes = 0; // it ran well: this crash starts the ladder afresh
        }
        Duration wait = backoff(child.crashes);
        child.crashes++;
        lastCrashAt = now;
        child.restartAt = now + wait.toNanos();
        log.accept(LogLine.error("launcher: " + key + " " + how + " — restarted in " + wait + " (crash " + child.crashes + ")"));
    }

    /** Asked to stop, never waited for here: the loop turns on, and {@link #tick} kills it past the grace. */
    private void stop(String key, String why) {
        Child child = children.remove(key);
        if (child == null) {
            return;
        }
        log.accept("launcher: stopping " + key + " — " + why);
        if (child.predecessor != null) { // already asked: its grace runs from then, never afresh
            leaving.add(new Leaving(key, key + " (being replaced)", child.predecessor, child.predecessorDeadline));
        }
        if (child.process != null) {
            child.process.stop();
            leaving.add(new Leaving(key, key, child.process, monotonicNanos.getAsLong() + GRACE.toNanos()));
        }
    }

    /** What a child is given: the launcher's environment less every credential and the launcher's own settings, then its
     * key's env file, its key, its instance, the launcher's pid (its tie to the launcher, R3) and its heap (R4–R6). */
    Map<String, String> childEnv(String key, Map<String, String> credentials) {
        Map<String, String> env = new LinkedHashMap<>(launcherEnv);
        env.keySet().removeIf(name -> name.startsWith("IG_") || LAUNCHER_ONLY.contains(name));
        env.putAll(credentials);
        String instance = instanceOf(key);
        env.put("TRADEBENCH_KEY", key);
        env.put("TRADEBENCH_INSTANCE", instance);
        env.put("TRADEBENCH_LAUNCHER_PID", Long.toString(launcherPid));
        env.put("JAVA_OPTS", "-Xmx" + childHeap);
        String attributes = env.get("OTEL_RESOURCE_ATTRIBUTES");
        if (attributes != null) { // its own instance and key — its log lines filtered by key (E10-T6) — the box's others kept
            StringBuilder own = new StringBuilder("service.instance.id=" + instance + "," + KEY_ATTRIBUTE + "=" + key);
            for (String attribute : attributes.split(",")) {
                if (!attribute.isBlank() && !attribute.strip().startsWith("service.instance.id=")
                        && !attribute.strip().startsWith(KEY_ATTRIBUTE + "=")) {
                    own.append(',').append(attribute.strip());
                }
            }
            env.put("OTEL_RESOURCE_ATTRIBUTES", own.toString());
        }
        return env;
    }

    String instanceOf(String key) {
        return boxInstance + "-" + key;
    }
}
