package dev.amfshr.tradebench.marketdata.app;

import java.time.Duration;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.metrics.Meter;

import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.ig.session.IgSessions;
import dev.amfshr.tradebench.ig.stream.IgStreamClient;
import dev.amfshr.tradebench.ig.stream.StreamTransport;
import dev.amfshr.tradebench.ig.time.Sleeper;
import dev.amfshr.tradebench.marketdata.coverage.GapDetector;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.ingest.Buffers;
import dev.amfshr.tradebench.marketdata.ingest.Pump;
import dev.amfshr.tradebench.marketdata.metrics.CollectorMetrics;
import dev.amfshr.tradebench.marketdata.store.BestEffortEventLog;
import dev.amfshr.tradebench.marketdata.store.CaptureStore;
import dev.amfshr.tradebench.marketdata.store.EventLog;
import dev.amfshr.tradebench.marketdata.store.GapStore;
import dev.amfshr.tradebench.marketdata.store.QueuedEventLog;
import dev.amfshr.tradebench.marketdata.store.StatusStore;
import dev.amfshr.tradebench.marketdata.streams.CapturedMarkets;
import dev.amfshr.tradebench.marketdata.supervise.BackoffPolicy;
import dev.amfshr.tradebench.marketdata.supervise.HealthProbe;
import dev.amfshr.tradebench.marketdata.supervise.IgStreamControl;
import dev.amfshr.tradebench.marketdata.supervise.Supervisor;
import dev.amfshr.tradebench.marketdata.supervise.Tuning;

/**
 * The capture pipeline's composition root — queues, pump, stream control, supervisor and health
 * probe wired exactly once, in one place, with the boot and shutdown <i>orders</i> that keep them
 * safe. {@link Main} composes it from the environment and gives it real threads, a real
 * Lightstreamer transport and real stores; the scenario harness (E1-T11) composes the same object
 * over fakes at the edges and drives {@link Supervisor#sweep()} and {@link Pump#cycle()} itself,
 * so what the harness exercises is the production wiring, not a copy that can drift.
 */
public final class CaptureAssembly {

    /** The supervisor's sweep cadence — an internal rhythm, not a tunable: the watchdog thresholds
     * are 90s/210s, so a 1s sweep is responsive and cheap. */
    public static final Duration SWEEP_INTERVAL = Duration.ofSeconds(1);
    /** The heartbeat cadence: {@code capture_status} rows and the summary line (ch. 10). */
    public static final Duration HEARTBEAT = Duration.ofSeconds(60);
    /** Between boot attempts while IG is merely unreachable — the login gate paces the logins
     * themselves; this keeps a restart during an outage from spinning. */
    public static final Duration BOOT_RETRY = Duration.ofSeconds(30);
    /** The Tier-2 event queue's bound (D29 (3)) — hours of normal traffic; past it, drops are counted. */
    public static final int EVENT_QUEUE_CAPACITY = 1_000;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Everything the pipeline is composed from — the application supplies the real ones, a test
     * the fakes; nothing here is machine-specific. */
    public record Ports(String instance, List<String> epics, Clock clock, Sleeper sleeper,
            DoubleSupplier jitter, Tuning tuning, IgSessions sessions, StreamTransport transport,
            CaptureStore sink, EventLog events, GapStore gaps, StatusStore status,
            Consumer<String> log, Runnable onExhausted, Consumer<RuntimeException> onPumpDeath,
            int tickCapacity, Telemetry telemetry) {
    }

    /** Where the collector's metrics go (E1-T16): the OpenTelemetry meter and the dimensions every series
     * carries. {@code Main} passes the agent's global meter; a test passes {@link #none()} or an in-memory SDK. */
    public record Telemetry(Meter meter, String user, String source, String key) {

        public static Telemetry none() {
            return new Telemetry(OpenTelemetry.noop().getMeter("tradebench.market-data"), "none", "none", "none");
        }
    }

    public final Buffers queues;
    public final CollectorMetrics metrics;
    public final Pump pump;
    public final IgStreamControl control;
    public final Supervisor supervisor;
    public final HealthProbe probe;
    /** The supervisor's events, queued for one writer thread — never written on the sweep thread. */
    public final QueuedEventLog events;
    /** The markets this key captures now (E10-T4): the boot's, then changed in place on the sweep thread. */
    public final CapturedMarkets markets;

    // Best-effort by type (E1-T10 #26): one per producer, so the heartbeat says whose writes failed.
    private final BestEffortEventLog pumpEvents;
    private final BestEffortEventLog beltEvents;
    private final BestEffortEventLog lifecycleEvents;
    private final String instance;
    private final Clock clock;
    private final CaptureStore sink;
    private final Consumer<String> log;

    public static CaptureAssembly compose(Ports ports) {
        return new CaptureAssembly(ports);
    }

    private CaptureAssembly(Ports p) {
        this.markets = new CapturedMarkets(p.epics());
        this.instance = p.instance();
        this.clock = p.clock();
        this.log = p.log();
        metrics = new CollectorMetrics(p.telemetry().meter(), p.telemetry().user(), p.telemetry().source(),
                p.telemetry().key(), p.epics());
        markets.onAdded(metrics::register);
        markets.onRemoved(metrics::forget);
        queues = new Buffers(p.tickCapacity(), p.clock()::monotonicNanos, metrics.tickGaps());
        metrics.observe(queues, p.clock()::monotonicNanos);
        EventLog counted = metrics.counting(p.events());
        events = new QueuedEventLog(p.events(), EVENT_QUEUE_CAPACITY);
        this.sink = metrics.timed(p.sink(), p.clock()::monotonicNanos);
        pumpEvents = new BestEffortEventLog(counted, p.log());
        lifecycleEvents = new BestEffortEventLog(counted, p.log());
        pump = new Pump(queues, sink, new GapDetector(), p.gaps(), pumpEvents, p.sleeper(),
                p.clock(), new BackoffPolicy(p.tuning(), p.jitter()), p.log(), p.onPumpDeath());
        control = new IgStreamControl(p.sessions(), new IgStreamClient(p.transport()), queues, p.epics(),
                p.log(), p.sleeper(), BOOT_RETRY, p.clock()::monotonicNanos, p.tuning().giveUpAfter());
        // counted at the queue's door, so an event the full queue refuses is still counted: it happened
        beltEvents = new BestEffortEventLog(metrics.counting(events), p.log());
        supervisor = new Supervisor(p.clock(), p.tuning(), p.jitter(), beltEvents, p.log(), control,
                queues, p.onExhausted(), p.sleeper(), SWEEP_INTERVAL, markets);
        control.bind(supervisor); // the one back-edge of the control loop, tied off here
        probe = new HealthProbe(p.instance(), markets::now, queues, supervisor, p.clock(), p.status());
    }

    /** Boot, in order: connect the stream (bounded; fails loud), then watch every market. Threads
     * are the caller's: start them after this returns. */
    public void boot() throws InterruptedException {
        // The record's word that the collector is observing from here: the daily heal treats the
        // span from the last sign of life before a boot to this row as unknown, never as closed.
        lifecycleEvents.write(lifecycle(EventType.SERVICE_START));
        control.start();
        for (String epic : markets.now()) {
            supervisor.watch(epic);
        }
    }

    /**
     * Shutdown, in order: stop the sweep and wait for it
     * (the sweep thread owns the stream's handles), close the stream, stop the pump and wait for
     * it, and only then close the sink — never a sink a pump might still be writing to. The two
     * waits are the caller's joins (a real thread's, or a harness running the pump's tail inline).
     * Last, the event writer: stopped, waited for, and its queue drained here — the sweep's last
     * words (a {@code FEED_DEAD} among them) must land. Returns whether the pump stopped in time, so
     * the caller knows what else it may close.
     */
    public boolean shutdown(BooleanSupplier joinSweep, BooleanSupplier joinPump, BooleanSupplier joinWriter) {
        lifecycleEvents.write(lifecycle(EventType.SERVICE_STOP)); // dated when the stop began
        supervisor.stop();
        if (!joinSweep.getAsBoolean()) {
            log.accept(LogLine.warn("supervisor did not stop within 5s — closing the stream anyway"));
        }
        control.close(); // only once the sweep thread is done — it owns the handles
        pump.stop();
        boolean pumpStopped = joinPump.getAsBoolean();
        if (pumpStopped) {
            try {
                sink.close();
            } catch (RuntimeException e) {
                log.accept(LogLine.warn("sink close failed: " + e));
            }
        } else {
            log.accept(LogLine.warn("pump did not stop within 5s — leaving sink open to avoid a close/write"
                    + " race; file may miss its tail"));
        }
        events.stop(); // the sweep has stopped: what is queued is the last word — FEED_DEAD among them
        if (!joinWriter.getAsBoolean()) {
            log.accept(LogLine.warn("event writer did not stop within 5s — draining its queue anyway"));
        }
        events.drainRemainder();
        log.accept("queued writes at shutdown: " + queues.pendingWrites());
        if (pump.failure() != null) {
            log.accept(LogLine.error("pump failure at shutdown: " + pump.failure() + " — " + queues.pendingWrites()
                    + " queued writes and the sink's held batch were not written"));
        }
        return pumpStopped;
    }

    /** The heartbeat line — the honest numbers, every minute. */
    private ServiceEvent lifecycle(EventType type) {
        ObjectNode detail = MAPPER.createObjectNode().put("instance", instance);
        if (type == EventType.SERVICE_START) {
            // the boot's markets: what the key owed from here, until a market_added or market_removed row (E10-T4)
            markets.now().forEach(detail.putArray("markets")::add);
        }
        return ServiceEvent.of(type, clock.wallInstant()).withDetail(detail);
    }

    public String summary() {
        return "ticks=" + queues.tickCount() + " bars=" + queues.barCount()
                + " written=" + pump.writtenCount()
                + " dropped=" + queues.droppedTicks() + " malformed=" + queues.malformedUpdates()
                + " sinkFailures=" + pump.sinkFailures()
                + " obsFailures=" + (pump.gapWriteFailures() + pumpEvents.failures())
                + " eventsQueued=" + events.queued()
                + " eventWriteFailures=" + (beltEvents.failures() + events.writeFailures() + lifecycleEvents.failures())
                + " statusFailures=" + probe.statusFailures();
    }
}
