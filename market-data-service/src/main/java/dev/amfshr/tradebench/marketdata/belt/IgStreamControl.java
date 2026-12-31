package dev.amfshr.tradebench.marketdata.belt;

import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.ig.error.IgRetryableException;
import dev.amfshr.tradebench.ig.session.IgSession;
import dev.amfshr.tradebench.ig.session.IgSessions;
import dev.amfshr.tradebench.ig.stream.IgStreamClient;
import dev.amfshr.tradebench.ig.stream.IgStreamSession;
import dev.amfshr.tradebench.ig.stream.StreamEvents;
import dev.amfshr.tradebench.ig.time.Sleeper;

/**
 * The real {@link StreamControl}: owns one collector's IG session + Lightstreamer stream
 * lifecycle — the boot connect and every rebuild take the same path. Each market streams its
 * PRICE+CHART pair (E1 doctrine: ticks for precision, broker 1m bars for the healable record),
 * every leg reporting to the bound {@link StreamObserver}. <b>Threading contract:</b>
 * {@link #start()} runs on the boot thread before the supervisor thread exists; the three
 * remedies, and a market's add and remove (E10-T4), run on the supervisor's sweep thread only — so the handle bookkeeping needs no
 * locking. {@code start()} retries while IG is merely unreachable — within a budget — and
 * fails loud on a rejected configuration or when that budget runs out; the remedies never
 * throw — a failed rebuild is logged and leaves the stream down for the Supervisor's backoff
 * ladder, and a rejected configuration reports {@code Outcome.FATAL} so the ladder stops (ruled
 * 2026-10-03). Every connection's callbacks are gated by generation: once it is superseded,
 * nothing it says reaches the observer — a late farewell cannot open a phantom outage, a dead
 * leg cannot strike the new session.
 */
public final class IgStreamControl implements StreamControl, AutoCloseable {

    private final IgSessions sessions;
    private final IgStreamClient client;
    private final StreamEvents events;
    private final Set<String> markets; // the sweep thread's, after boot
    private final Consumer<String> log;
    private final Sleeper sleeper;
    private final Duration bootRetry;
    private final LongSupplier monotonicNanos;
    private final Duration bootBudget;
    private final Set<String> quarantined = new HashSet<>();
    private final GenerationGate gate = new GenerationGate();
    private @Nullable MarketSubscriptions subscriptions;

    public IgStreamControl(IgSessions sessions, IgStreamClient client, StreamEvents events,
            List<String> epics, Consumer<String> log, Sleeper sleeper, Duration bootRetry,
            LongSupplier monotonicNanos, Duration bootBudget) {
        this.sessions = sessions;
        this.client = client;
        this.events = events;
        this.markets = new LinkedHashSet<>(epics);
        this.log = log;
        this.sleeper = sleeper;
        this.bootRetry = bootRetry;
        this.monotonicNanos = monotonicNanos;
        this.bootBudget = bootBudget;
    }

    /** Bind the observer every connect and subscribe reports to — once, before {@link #start()}.
     * The one back-edge of the control loop: the Supervisor drives this; this reports to it. */
    public void bind(StreamObserver observer) {
        gate.bind(observer);
    }

    /** Boot: log in and connect, retrying while IG is merely unreachable (the login gate paces
     * the logins; {@code bootRetry} paces the attempts) so a restart during an outage never
     * becomes a login storm — but only for {@code bootBudget}: the error taxonomy defaults
     * unknown codes to retryable, so an unbounded loop would retry a permanent failure forever.
     * Past the budget, and for a configuration the broker rejects, boot fails loud at once. */
    public void start() throws InterruptedException {
        gate.observer(); // a programming error must fail before a login is spent on it
        long since = monotonicNanos.getAsLong();
        for (int attempt = 1; ; attempt++) {
            try {
                connect(sessions.current());
                return;
            } catch (IgFatalConfigException e) {
                log.accept("FATAL: IG rejected the configuration at boot — not retrying: "
                        + e.getMessage());
                throw e;
            } catch (IgRetryableException | IOException e) {
                if (monotonicNanos.getAsLong() - since >= bootBudget.toNanos()) {
                    log.accept("FATAL: IG unreachable for " + bootBudget + " at boot — giving up"
                            + " for the process supervisor to restart: " + e);
                    throw new IllegalStateException("boot budget exhausted — IG unreachable for "
                            + bootBudget, e);
                }
                log.accept(LogLine.warn("boot attempt " + attempt + " — IG unreachable, retrying in "
                        + bootRetry + ": " + e));
                sleeper.sleep(bootRetry);
            } catch (RuntimeException e) {
                log.accept("FATAL: the stream could not be set up at boot — not retrying: " + e);
                throw e; // like rebuild()'s arm, but boot fails loud: nothing is left half-built (#17)
            }
        }
    }

    @Override
    public Outcome rebuild() {
        closeStream();
        try {
            connect(sessions.afterFailure());
            return Outcome.CONNECTED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.accept(LogLine.warn("rebuild interrupted — stream left down"));
        } catch (IgFatalConfigException e) {
            log.accept("FATAL: IG rejected the configuration — recovery is pointless: "
                    + e.getMessage());
            return Outcome.FATAL;
        } catch (IOException | RuntimeException e) {
            log.accept(LogLine.warn("rebuild failed — stream left down for the backoff ladder: " + e));
        }
        return Outcome.FAILED;
    }

    @Override
    public int generation() {
        return gate.current();
    }

    @Override
    public void resubscribe(String epic) {
        MarketSubscriptions live = subscriptions;
        if (live == null) {
            log.accept("resubscribe " + epic + " skipped — no live stream");
            return;
        }
        if (quarantined.contains(epic)) {
            log.accept(LogLine.warn("resubscribe " + epic + " refused — quarantined (its release is the Supervisor's back-off)"));
            return; // the second lock on the door: whoever asks, a quarantined pair never comes back
        }
        try {
            live.drop(epic);
            live.subscribe(epic, gate.current());
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("resubscribe " + epic + " failed: " + e));
        }
    }

    @Override
    public boolean quarantine(String epic) {
        // Excluded from every later rebuild whether or not the unsubscribe is accepted — the
        // Supervisor has already stopped watching it, and its exit is the Supervisor's back-off (§3.5, E10-T4).
        quarantined.add(epic);
        MarketSubscriptions live = subscriptions;
        if (live == null) {
            return true; // nothing is subscribed while the stream is down
        }
        try {
            live.drop(epic);
            return true;
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("quarantine " + epic + " — unsubscribe refused: " + e));
            return false;
        }
    }

    @Override
    public void release(String epic) {
        if (!quarantined.remove(epic)) {
            return;
        }
        MarketSubscriptions live = subscriptions;
        if (live == null) {
            return; // the next connect subscribes it
        }
        try {
            live.drop(epic);
            live.subscribe(epic, gate.current());
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("release " + epic + " — subscribe failed; the watchdog re-asks, or the next rebuild subscribes it: " + e));
        }
    }

    @Override
    public void add(String epic) {
        if (!markets.add(epic)) {
            return;
        }
        MarketSubscriptions live = subscriptions;
        if (live == null) {
            return; // the next connect subscribes it
        }
        try {
            live.subscribe(epic, gate.current());
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("add " + epic + " — subscribe failed; the watchdog re-asks, or the next rebuild subscribes it: " + e));
        }
    }

    @Override
    public boolean remove(String epic) {
        markets.remove(epic);
        quarantined.remove(epic);
        MarketSubscriptions live = subscriptions;
        if (live == null) {
            return true; // nothing is subscribed while the stream is down
        }
        try {
            live.drop(epic);
            return true;
        } catch (RuntimeException e) {
            log.accept(LogLine.warn("remove " + epic + " — unsubscribe refused: " + e));
            return false;
        }
    }

    @Override
    public void close() {
        closeStream();
    }

    /** Connect and subscribe every market; the stream is published only once whole — a subscribe
     * that throws closes the half-built connection and leaves nothing live-but-unknown (#17). */
    private void connect(IgSession session) {
        int gen = gate.current();
        IgStreamSession live = client.connect(session, events, gate.connectionListener(gen));
        MarketSubscriptions subscribed = new MarketSubscriptions(live, gate, log);
        try {
            for (String epic : markets) {
                if (!quarantined.contains(epic)) {
                    subscribed.subscribe(epic, gen);
                }
            }
        } catch (RuntimeException e) {
            gate.supersede(); // its farewell is nobody's
            try {
                live.close();
            } catch (RuntimeException closing) {
                log.accept(LogLine.warn("half-built stream close failed: " + closing));
            }
            throw e;
        }
        subscriptions = subscribed;
        // never the account id: it is an .env value (G1, B21) — and the session manager has already switched
        // to the configured account, so naming it says nothing the configuration does not
        log.accept("stream connected: the configured account, via " + session.lightstreamerEndpoint());
    }

    private void closeStream() {
        gate.supersede(); // whatever the dying connection says from here on is stale
        MarketSubscriptions live = subscriptions;
        subscriptions = null;
        if (live != null) {
            try {
                live.session().close();
            } catch (RuntimeException e) {
                log.accept(LogLine.warn("stream close failed: " + e));
            }
        }
    }
}
