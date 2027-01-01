package dev.amfshr.tradebench.marketdata.streams;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.MarketStream;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.events.EventType;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.events.ServiceEvent;
import dev.amfshr.tradebench.marketdata.events.EventLog;

/**
 * Keeps the running key's markets to what its streams say. Each look reads the key's whole assignment from the source
 * and hands the difference with what runs to the stream — level-triggered, so a repeated look is a no-op and a missed
 * one is caught by the next: the file's poll now, {@code control-service}'s nudge later, either can trigger it. Only the
 * key's markets change in place: an owner or environment changed, or the key gone, is the launcher's restart; a stream
 * whose markets changed with its version unchanged is refused, since every change bumps the version; and a refusal
 * keeps the running markets, said once per distinct refusal, never every look.
 */
public final class StreamReconciler {

    /** Where a change goes: the supervisor's queue, applied on the sweep thread — removes first, then adds. */
    public interface Apply {
        void change(List<String> removed, List<String> added);
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final StreamSource source;
    private final Apply apply;
    private final EventLog events;
    private final Consumer<String> log;
    private final Supplier<Instant> now;
    private KeyAssignment running;
    private @Nullable String lastRefusal;

    /** @param atBoot what the key streams as the process starts */
    public StreamReconciler(KeyAssignment atBoot, StreamSource source, Apply apply, EventLog events, Consumer<String> log,
            Supplier<Instant> now) {
        this.running = atBoot;
        this.source = source;
        this.apply = apply;
        this.events = events;
        this.log = log;
        this.now = now;
    }

    /** One look: read, check, compare with what runs, hand the difference over. */
    public void reconcile() {
        @Nullable List<UncheckedMarketStream> read = null;
        KeyAssignment desired;
        try {
            read = source.load();
            desired = StreamCatalog.from(read).forKey(running.key());
        } catch (InvalidStreamsException e) {
            refuse("the streams are invalid: " + e.getMessage(), read);
            return;
        }
        if (!desired.user().equals(running.user()) || desired.environment() != running.environment()) {
            refuse("the key's owner or environment changed — a restart-level change (D42), never applied in place", read);
            return;
        }
        @Nullable String unbumped = unbumped(desired);
        if (unbumped != null) {
            refuse(unbumped, read);
            return;
        }
        List<String> removed = new ArrayList<>(running.markets());
        removed.removeAll(desired.markets());
        List<String> added = new ArrayList<>(desired.markets());
        added.removeAll(running.markets());
        running = desired;
        lastRefusal = null;
        if (removed.isEmpty() && added.isEmpty()) {
            return;
        }
        apply.change(removed, added);
        log.accept("streams: applied in place — " + added.size() + " market" + (added.size() == 1 ? "" : "s") + " added "
                + added + ", " + removed.size() + " removed " + removed); // public epics, never the key's name: that is the operator's own word
    }

    /** A stream whose markets changed while its version did not go up — a half-made edit, or one made past the rule. */
    private @Nullable String unbumped(KeyAssignment desired) {
        Map<Long, MarketStream> before = new HashMap<>();
        running.streams().forEach(stream -> before.put(stream.id(), stream));
        for (MarketStream stream : desired.streams()) {
            MarketStream was = before.get(stream.id());
            if (was != null && !was.markets().equals(stream.markets()) && stream.version() <= was.version()) {
                return "stream " + stream.id() + "'s markets changed but its version did not go up — every change bumps"
                        + " the version (D32 (3))";
            }
        }
        return null;
    }

    private void refuse(String reason, @Nullable List<UncheckedMarketStream> read) {
        String refusal = reason + "|" + (read == null ? 0 : read.hashCode());
        if (refusal.equals(lastRefusal)) {
            return;
        }
        lastRefusal = refusal;
        log.accept(LogLine.error("streams: " + reason + " — refused; the running markets are kept"));
        events.write(ServiceEvent.of(EventType.STREAMS_REFUSED, now.get())
                .withDetail(MAPPER.createObjectNode().put("reason", reason)));
    }
}
