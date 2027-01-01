package dev.amfshr.tradebench.marketdata.belt;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.amfshr.tradebench.marketdata.belt.SweepInbox.Observation;
import dev.amfshr.tradebench.marketdata.events.ConnectionStatus;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.events.Severity;

/**
 * The connection's status as the belt reads it. Each status is recorded as it was said, then classified for a
 * downgrade and a reconnect, fed to the stuck-substate escalator, the watchdog and the rebuild ladder, and latched as a
 * death when the client has given up; a server error is recorded and latched as a death too. It answers whether the
 * stream is streaming and counts the reconnects. Events go to the recorder it is given, in the order they happen.
 *
 * <p>Threads: statuses, server errors and rebuilds are applied on the sweep thread; {@link #isStreaming} and
 * {@link #reconnectsTotal} are read on the heartbeat thread.
 */
final class StreamStatusTracker {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RebuildLadder ladder;
    private final WatchdogFeed feed;
    private final Consumer<ServiceEvent> recorder;
    private final ReconnectClassifier reconnects;
    private final StuckSubstateEscalator stuck;
    private final AtomicLong reconnectsTotal = new AtomicLong();
    // The heartbeat's view: written here on the sweep thread, read on the heartbeat thread.
    private volatile boolean streaming;
    private volatile boolean rebuilding;

    StreamStatusTracker(Tuning tuning, RebuildLadder ladder, WatchdogFeed feed, Consumer<ServiceEvent> recorder) {
        this.ladder = ladder;
        this.feed = feed;
        this.recorder = recorder;
        this.reconnects = new ReconnectClassifier(tuning);
        this.stuck = new StuckSubstateEscalator(tuning);
    }

    /** Applies one status on the sweep thread: recorded first, as it was said, then classified. */
    void applyStatus(Observation.Status status) {
        // The raw transition first, before any classification: the record a future replay is cut from
        // (E1-T12 ruling 3) — and, through record(), the status line on the console.
        record(ServiceEvent.of(EventType.CONNECTION_STATUS, Instant.ofEpochMilli(status.wallMillis()))
                .withDetail(MAPPER.createObjectNode().put("status", status.status())));
        if (reconnects.noteFor(status.status()) == ReconnectClassifier.Note.TRANSPORT_DOWNGRADED) {
            record(ServiceEvent.of(EventType.TRANSPORT_DOWNGRADED,
                    Instant.ofEpochMilli(status.wallMillis())));
        }
        ReconnectClassifier.Reconnect reconnect =
                reconnects.onStatus(status.status(), status.monotonicNanos(), status.wallMillis());
        if (reconnect != null) {
            reconnectsTotal.incrementAndGet();
            ladder.onStreamingResumed();
            record(new ServiceEvent(EventType.RECONNECT,
                    reconnect.replayed() ? Severity.INFO : Severity.WARN, null,
                    Instant.ofEpochMilli(status.wallMillis()), null,
                    MAPPER.createObjectNode()
                            .put("replayed", reconnect.replayed())
                            .put("wallOutageMs", reconnect.wallOutage().toMillis())
                            .put("awakeOutageMs", reconnect.awakeOutage().toMillis())
                            .put("hostSlept", reconnect.hostSleptDuring())));
        }
        stuck.onStatus(status.status(), status.monotonicNanos());
        streaming = ConnectionStatus.isStreaming(status.status());
        feed.onConnection(streaming, status.monotonicNanos()); // down: no verdicts; up: fresh windows
        if (streaming) {
            rebuilding = false;
        }
        if (ReconnectClassifier.isTerminal(status.status())) {
            // The client gave up: no retry substate will ever escalate this, and the watchdog stands
            // down on closed markets — so the rebuild is ours to ask for, and the sweep keeps asking.
            ladder.latchDeath(Instant.ofEpochMilli(status.wallMillis()),
                    MAPPER.createObjectNode().put("status", status.status()));
        }
    }

    /** A server error: recorded, and latched as the connection's death. */
    void onServerError(Observation.ServerError error) {
        ObjectNode detail = MAPPER.createObjectNode()
                .put("code", error.code())
                .put("message", error.message());
        record(ServiceEvent.of(EventType.IG_API_ERROR, error.at()).withDetail(detail));
        ladder.latchDeath(error.at(), detail.deepCopy());
    }

    /** A rebuild begins at {@code now}: the stream reads as reconnecting until the new connection streams. */
    void onRebuildBegun(long now, long wallMillis) {
        reconnects.rebuilding(now, wallMillis); // the outage opens now, on both clocks (#21)
        rebuilding = true; // the view reads RECONNECTING until the new connection streams
        feed.onConnection(false, now); // and the watchdog waits for it
    }

    /** The rebuild replaced the connection, whatever its outcome. */
    void onRebuildDone() {
        stuck.reset(); // the old connection's substate died with it; a new one reports its own (#18)
    }

    /** True when the connection has sat in a retry substate past its threshold at {@code now}: rebuild it. */
    boolean isStuckPastThreshold(long now) {
        return stuck.rebuildDue(now);
    }

    /** True while the connection streams and no rebuild is in flight. Any thread. */
    boolean isStreaming() {
        return streaming && !rebuilding;
    }

    /** Reconnects since start. Any thread. */
    long reconnectsTotal() {
        return reconnectsTotal.get();
    }

    private void record(ServiceEvent event) {
        recorder.accept(event);
    }
}
