package dev.amfshr.tradebench.marketdata.launcher;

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

    /** How long a stopped child is given to drain and close — inside compose's 30 s stop grace. */
    public static final Duration GRACE = Duration.ofSeconds(25);
    /** How long after any crash the dead-man ping stays quiet: the healthchecks.io check alerts past 6 minutes without one
     * (a minute's period, five minutes' grace — runbook §1), so one crash passes and a crash loop is heard (P9). */
    public static final Duration PING_QUIET = Duration.ofMinutes(5);

    /** A child's exit when IG rejected its key's credentials or account, or it refused a setting — EX_CONFIG (B48): a
     * restart cannot help and a rejected login retried risks the key (broker playbook §1.6), so the key is parked — started
     * again at once when its key file or its streams change, else once {@link KeyChild#PARKED_RETRY} has passed (a fix made at IG,
     * an account re-enabled, changes nothing here: one rejected login a day at most, as a quarantine's retry is capped). */
    public static final int EXIT_REFUSED = 78;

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
    private final KeyCredentials keys;
    private final ChildEnvironment environment;
    private final ChildProcess.Spawner spawner;
    private final LongSupplier monotonicNanos;
    private final Consumer<String> log;
    private final Map<String, KeyChild> children = new LinkedHashMap<>();
    // a child asked to stop (its key gone, or replaced), and when it is killed if it has not
    private final List<Leaving> leaving = new java.util.ArrayList<>();
    private @Nullable String lastRefusal;
    private int keysWanted;
    private long restarts;
    private final Map<String, Long> restartsByKey = new HashMap<>();
    private long lastCrashAt = Long.MIN_VALUE;
    private volatile boolean stopping;

    public Launcher(StreamSource source, KeyFiles keys, ChildProcess.Spawner spawner, LongSupplier monotonicNanos,
            Consumer<String> log, Map<String, String> launcherEnv, String boxInstance, long launcherPid, String childHeap) {
        this.source = source;
        this.keys = new KeyCredentials(keys, log);
        this.environment = new ChildEnvironment(launcherEnv, boxInstance, launcherPid, childHeap);
        this.spawner = spawner;
        this.monotonicNanos = monotonicNanos;
        this.log = log;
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
        keys.retainOnly(wanted.keySet());
        long now = monotonicNanos.getAsLong();
        for (KeyAssignment key : wanted.values()) {
            KeyChild child = children.get(key.key());
            if (child == null) {
                start(key);
            } else if (!child.assignment.user().equals(key.user()) || child.assignment.environment() != key.environment()) {
                log.accept("launcher: restarting " + key.key() + " — its owner or environment changed (D42)");
                KeyChild next = new KeyChild(key);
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
                if (child.isParkedOnOtherThan(current)) {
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
        for (Map.Entry<String, KeyChild> entry : List.copyOf(children.entrySet())) {
            String key = entry.getKey();
            KeyChild child = entry.getValue();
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
                    child.park(now);
                    lastCrashAt = now; // the ping stays quiet: a key is not running
                    log.accept(LogLine.error("launcher: " + key + " was refused — IG rejected its credentials or account, or"
                            + " it refused a setting (exit " + EXIT_REFUSED + "); not restarted until its key file or its"
                            + " streams change, else tried again in " + KeyChild.PARKED_RETRY));
                    continue;
                }
                crashed(key, child, "exited " + exit.getAsInt(), now);
            } else if (child.parkedOn != null) {
                if (child.isParkRetryDue(now)) {
                    log.accept("launcher: " + key + " parked " + KeyChild.PARKED_RETRY + " — tried again, in case it was fixed at IG");
                    unpark(child);
                }
            } else if (child.isRestartDue(now)) {
                Optional<Map<String, String>> credentials = keys.of(key);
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
        keys.refused().forEach(key -> health.put(key, health(key, KeyState.REFUSED)));
        children.forEach((key, child) -> health.put(key, health(key, child.state(keys.isRefused(key)))));
        return health;
    }

    private KeyHealth health(String key, KeyState state) {
        return new KeyHealth(state, restartsByKey.getOrDefault(key, 0L));
    }

    /** What a parked key's start depended on — its streams and its key file's entries — compared, never logged; null while
     * its file is missing or unreadable (refused, said once), which changes nothing: it stays parked. */
    private @Nullable String fingerprint(KeyAssignment key) {
        return keys.of(key.key()).map(entries -> KeyChild.fingerprint(key, entries)).orElse(null);
    }

    private void unpark(KeyChild child) {
        child.unpark();
        launch(child);
    }

    /** A key back in the streams while its old child still lets go of the key's lock waits for it, as a replacement does —
     * started at once, it would meet the lock held and exit, a crash that never was. */
    private void start(KeyAssignment key) {
        KeyChild child = new KeyChild(key);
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
    private void launch(KeyChild child) {
        Optional<Map<String, String>> credentials = keys.of(child.assignment.key());
        if (credentials.isEmpty()) {
            children.remove(child.assignment.key());
            return;
        }
        spawn(child, credentials.get());
    }

    private void spawn(KeyChild child, Map<String, String> credentials) {
        String key = child.assignment.key();
        long now = monotonicNanos.getAsLong();
        child.startedAt = now;
        child.startedOn = KeyChild.fingerprint(child.assignment, credentials);
        try {
            child.process = spawner.start(key, environment.childEnv(key, credentials));
        } catch (RuntimeException e) {
            crashed(key, child, "could not be started (" + e.getMessage() + ")", now);
            return;
        }
        log.accept("launcher: " + key + " started as " + environment.instanceOf(key));
    }

    private void crashed(String key, KeyChild child, String how, long now) {
        Duration wait = child.crashed(now);
        lastCrashAt = now;
        log.accept(LogLine.error("launcher: " + key + " " + how + " — restarted in " + wait + " (crash " + child.crashes + ")"));
    }

    /** Asked to stop, never waited for here: the loop turns on, and {@link #tick} kills it past the grace. */
    private void stop(String key, String why) {
        KeyChild child = children.remove(key);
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
}
