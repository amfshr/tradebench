package dev.amfshr.tradebench.marketdata.scenario;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.stream.FakeStreamTransport;
import dev.amfshr.tradebench.ig.stream.Ohlc;
import dev.amfshr.tradebench.ig.stream.StreamTransport;
import dev.amfshr.tradebench.marketdata.app.CaptureAssembly;
import dev.amfshr.tradebench.marketdata.ingest.Buffers;
import dev.amfshr.tradebench.marketdata.store.Database;
import dev.amfshr.tradebench.marketdata.store.PersistenceException;
import dev.amfshr.tradebench.marketdata.supervise.Tuning;
import dev.amfshr.tradebench.marketdata.testutil.FakeClock;
import dev.amfshr.tradebench.marketdata.testutil.FakeSessions;
import dev.amfshr.tradebench.marketdata.testutil.FakeSleeper;

/**
 * Drives the production composition ({@link CaptureAssembly}) through a {@link Scenario} with no
 * threads and no real waiting — over scripted stores ({@link #run}) or, in acceptance mode, the
 * real ones into a Postgres ({@link #accept}, E1-T12). Time is the fake clock's and passes only when the pump sleeps —
 * an idle wait, or a hold during a database outage — so between sleeps the pump cycles as fast as
 * it would on a real thread, until it has nothing left to drain. Each time the clock moves, the
 * same hook gives the other threads their turn in one deterministic order: the events now due go
 * onto the fake wire (enqueue-on-the-callback-thread), then every sweep that fell due (apply-on-
 * the-next-sweep), then the event writer's turn, then every heartbeat. An exit the shell asks for — recovery exhausted, the pump
 * dead — runs the shutdown order exactly as the JVM's exit hook would, once the step that asked
 * for it has returned.
 */
public final class ScenarioRunner {

    /** Cycles the pump may take at one instant before the harness calls it a runaway. */
    private static final int BUSY_LIMIT = 100_000;

    /** The instrument failed — a fixture that cannot be applied, a guard tripped, a sweep that
     * threw. Never a verdict on the system under test: it ends the run as an error, not an exit. */
    public static final class HarnessError extends RuntimeException {
        HarnessError(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final Scenario scenario;
    private final FakeClock clock;
    private final FakeSleeper sleeper;
    private final FakeStreamTransport transport = new FakeStreamTransport();
    private final FakeSessions sessions = new FakeSessions();
    private final Stores stores;
    private final Observed observed = new Observed();
    private final CaptureAssembly capture;
    private final Instant start;

    private Duration nextSweep = Duration.ZERO;
    private Duration nextHeartbeat = CaptureAssembly.HEARTBEAT;
    private int delivered;
    private boolean inHook;
    private boolean stopped;
    private boolean pumpDead;
    private @Nullable String exitAsked;
    private int connectionsSeen;
    private final Set<StreamTransport.SubscriptionHandle> handlesSeen = new HashSet<>();
    private final Set<StreamTransport.SubscriptionHandle> inactiveRecorded = new HashSet<>();
    private final Set<FakeStreamTransport.FakeConnection> closedRecorded = new HashSet<>();
    private final Map<String, Map<String, @Nullable String>> lastPriceFields = new HashMap<>();

    /** The policy scenarios' mode: scripted stores, database weather on cue. */
    public static Observed run(Scenario scenario) throws InterruptedException {
        return new ScenarioRunner(scenario, new ScriptedStores()).run();
    }

    /** Acceptance mode (E1-T12): the same replay through the real stores into {@code database}
     * (migrated, empty); what landed and what was recorded are read back as rows. */
    public static Observed accept(Scenario scenario, Database database) throws InterruptedException {
        return new ScenarioRunner(scenario, new PostgresStores(database)).run();
    }

    private ScenarioRunner(Scenario scenario, Stores stores) {
        this.scenario = scenario;
        this.stores = stores;
        this.clock = new FakeClock(scenario.origin != null ? scenario.origin : FakeClock.DEFAULT_START);
        this.sleeper = new FakeSleeper(clock);
        // one idle wait is 250ms; a scenario that stands down for twelve hours sleeps 170 000 times
        sleeper.maxSleeps = (int) Math.max(FakeSleeper.RUNAWAY, scenario.until.toMillis() / 50);
        this.start = clock.wallInstant();
        capture = CaptureAssembly.compose(new CaptureAssembly.Ports("scenario", scenario.epics,
                clock, sleeper, () -> 1.0, Tuning.playbook(), sessions, transport, stores.sink(),
                stores.events(), stores.gaps(), stores.status(), observed.log::add,
                () -> exitAsked = "FEED_DEAD → exit(1)",
                cause -> exitAsked = "pump died → exit(1): " + cause,
                Buffers.DEFAULT_TICK_CAPACITY, CaptureAssembly.Telemetry.none()));
        sleeper.onSleep = this::onTimePassed;
    }

    private Observed run() throws InterruptedException {
        capture.boot();
        observeWire();
        int busy = 0;
        while (!stopped && now().compareTo(scenario.until) < 0) {
            onTimePassed();
            if (stopped) {
                break;
            }
            long before = clock.monotonicNanos();
            try {
                capture.pump.cycle();
            } catch (HarnessError e) {
                throw e; // the instrument failed, not the pump — never laundered into a death
            } catch (RuntimeException e) {
                pumpDead = true;
                capture.pump.die(e); // Pump.run()'s catch, in its place
            }
            exitIfAsked();
            if (clock.monotonicNanos() == before) {
                if (++busy > BUSY_LIMIT) {
                    throw new IllegalStateException("the pump never idled at " + now());
                }
            } else {
                busy = 0;
            }
        }
        return finish();
    }

    /** The other threads' turn: deliver what is due, then every sweep and heartbeat now due. */
    private void onTimePassed() {
        if (inHook) {
            return;
        }
        inHook = true;
        try {
            if (deliverDue()) {
                clock.advance(Duration.ofNanos(1)); // a callback's stamp precedes the sweep that reads it
            }
            while (!stopped && now().compareTo(nextSweep) >= 0) {
                try {
                    capture.supervisor.sweep();
                } catch (RuntimeException e) {
                    capture.supervisor.die(e); // Supervisor.run()'s catch, in its place
                }
                observeWire();
                nextSweep = nextSweep.plus(CaptureAssembly.SWEEP_INTERVAL);
                exitIfAsked();
            }
            if (!stopped) {
                capture.events.drainOnce(); // the writer thread's turn — after a shutdown, the hook's drain was its last
            }
            while (!stopped && now().compareTo(nextHeartbeat) >= 0) {
                capture.probe.publish();
                for (String epic : capture.markets.now()) { // what the heartbeat publishes: the markets captured now
                    var row = capture.probe.snapshot(epic);
                    observed.heartbeats.add(new Observed.Heartbeat(nextHeartbeat, epic,
                            row.streamState(), row.dbPending()));
                }
                nextHeartbeat = nextHeartbeat.plus(CaptureAssembly.HEARTBEAT);
            }
        } finally {
            inHook = false;
        }
    }

    /** Delivers every event now due; true if there was one. A fixture that cannot be applied is
     * a harness error, never a fact about the system under test. */
    private boolean deliverDue() {
        boolean any = false;
        while (!stopped && delivered < scenario.steps.size()
                && scenario.steps.get(delivered).at().compareTo(now()) <= 0
                && scenario.steps.get(delivered).at().compareTo(scenario.until) < 0) {
            Scenario.Step step = scenario.steps.get(delivered++);
            try {
                apply(step.event());
            } catch (HarnessError e) {
                throw e;
            } catch (RuntimeException e) {
                throw new HarnessError("the fixture could not be applied at " + step.at() + ": " + step.event(), e);
            }
            any = true;
        }
        return any;
    }

    private void apply(Event event) {
        FakeStreamTransport.FakeConnection wire = transport.last();
        switch (event) {
            case Event.Status(String s) -> wire.listener.onStatusChange(s);
            case Event.ServerError(int code, String message) -> wire.listener.onServerError(code, message);
            case Event.Confirm(String epic, Event.Leg leg) -> wire.confirm(item(epic, leg));
            case Event.Reject(String epic, Event.Leg leg, int code, String message) ->
                    wire.reject(item(epic, leg), code, message);
            case Event.Tick(String epic, String bid, String ask, String flag, Instant tsUtc) -> {
                Instant stamp = tsUtc != null ? tsUtc : clock.wallInstant();
                Map<String, @Nullable String> fields = FakeStreamTransport.Wire.tick(stamp.toEpochMilli(), bid, ask, flag);
                wire.deliver(item(epic, Event.Leg.PRICE), fields);
                lastPriceFields.put(item(epic, Event.Leg.PRICE), fields);
                observed.ticksDelivered++;
            }
            case Event.Bar(String epic, Event.Quote bid, Event.Quote ask, Instant startUtc, Long ltv) -> {
                Instant start = startUtc != null ? startUtc
                        : clock.wallInstant().truncatedTo(ChronoUnit.MINUTES).minus(Duration.ofMinutes(1));
                wire.deliver(item(epic, Event.Leg.CHART),
                        FakeStreamTransport.Wire.sealedBar(start.toEpochMilli(), ohlc(bid), ohlc(ask), ltv));
                observed.barsDelivered++;
            }
            case Event.DbDown(), Event.DbUp(), Event.DbBroken(), Event.DbWritesRefused() -> stores.apply(event);
            case Event.HostSleep(Duration by) -> clock.advanceWallOnly(by);
            case Event.IgDown() -> {
                transport.refuseConnects = true;
                sessions.unreachable = true;
            }
            case Event.IgUp() -> {
                transport.refuseConnects = false;
                sessions.unreachable = false;
            }
            case Event.AddMarket(String epic) -> capture.supervisor.change(List.of(), List.of(epic));
            case Event.RemoveMarket(String epic) -> capture.supervisor.change(List.of(epic), List.of());
            case Event.Stop() -> shutdown("stopped");
        }
    }

    /** The JVM's exit hook, run once the sweep or cycle that asked to exit has returned. */
    private void exitIfAsked() {
        if (exitAsked != null && !stopped) {
            shutdown(exitAsked);
        }
    }

    /** {@code Main}'s shutdown hook: the pump's tail runs here in its thread's place — unless the
     * pump is already dead, when {@code run()} would have returned without one. */
    private void shutdown(String how) {
        capture.shutdown(() -> true, () -> {
            if (!pumpDead) {
                capture.pump.drainTail();
            }
            return true;
        }, () -> true);
        observeWire();
        observed.exits.add(new Observed.Exit(now(), how));
        stopped = true;
    }

    /** What the wire saw since last time: a new connection, new subscriptions, dropped ones —
     * and, when the scenario says the server answers, the healthy answer to each new thing. */
    private void observeWire() {
        List<FakeStreamTransport.FakeConnection> connections = transport.connections;
        for (int i = connectionsSeen; i < connections.size(); i++) {
            observed.remedies.add(new Observed.Remedy(now(), "connect", null));
            if (scenario.serverAnswers) {
                connections.get(i).listener.onStatusChange(Events.STREAMING);
            }
        }
        connectionsSeen = connections.size();
        for (FakeStreamTransport.FakeConnection connection : connections) {
            if (connection.closed && closedRecorded.add(connection)) {
                observed.remedies.add(new Observed.Remedy(now(), "disconnect", null));
            }
            for (FakeStreamTransport.Subscribed s : connection.subscriptions) {
                if (handlesSeen.add(s.handle())) {
                    String item = s.spec().items().get(0);
                    observed.remedies.add(new Observed.Remedy(now(), "subscribe", item));
                    Integer refusal = scenario.serverRejects.entrySet().stream()
                            .filter(e -> item.contains(e.getKey())).map(Map.Entry::getValue).findFirst().orElse(null);
                    if (refusal != null) {
                        connection.reject(item, refusal, "rejected");
                    } else {
                        if (scenario.serverAnswers) {
                            connection.confirm(item);
                        }
                        Map<String, @Nullable String> snapshot = lastPriceFields.get(item);
                        if (scenario.snapshots && snapshot != null) {
                            connection.deliver(item, snapshot);
                            observed.snapshotsDelivered++;
                        }
                    }
                }
                if (!s.handle().active() && inactiveRecorded.add(s.handle())) {
                    observed.remedies.add(new Observed.Remedy(now(), "unsubscribe", s.spec().items().get(0)));
                }
            }
        }
    }

    private Observed finish() throws InterruptedException {
        observeWire();
        if (!stopped) {
            // The pump's last turn (E1-T12): what the final sleep's hook delivered is drained, and the
            // batch flushed as its next idle cycle would have — without that cycle's sleep, so no time
            // passes and no sweep falls due past the window. A sink still down keeps its batch held.
            if (capture.queues.pendingWrites() > 0) {
                capture.pump.cycle();
            }
            try {
                stores.sink().flush();
            } catch (PersistenceException e) {
                // reported by ticksHeldAtEnd
            }
            capture.events.drainOnce(); // a run that ended by the clock: the writer catches up
        }
        stores.collect(observed, start);
        observed.statusFailures = capture.probe.statusFailures();
        observed.summary = capture.summary();
        stores.close();
        return observed;
    }

    private static Ohlc ohlc(Event.Quote q) {
        return new Ohlc(new BigDecimal(q.open()), new BigDecimal(q.high()), new BigDecimal(q.low()), new BigDecimal(q.close()));
    }

    private Duration now() {
        return Duration.ofNanos(clock.monotonicNanos());
    }

    private static String item(String epic, Event.Leg leg) {
        return leg == Event.Leg.PRICE ? "PRICE:" + FakeSessions.ACCOUNT + ":" + epic
                : "CHART:" + epic + ":1MINUTE";
    }
}
