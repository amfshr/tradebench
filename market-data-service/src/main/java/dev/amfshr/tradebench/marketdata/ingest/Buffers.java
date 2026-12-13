package dev.amfshr.tradebench.marketdata.ingest;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.core.domain.Bar1m;
import dev.amfshr.tradebench.core.domain.Tick;
import dev.amfshr.tradebench.ig.stream.SealedBarUpdate;
import dev.amfshr.tradebench.ig.stream.StreamEvents;
import dev.amfshr.tradebench.ig.stream.TickUpdate;
import dev.amfshr.tradebench.marketdata.supervise.MarketTelemetry;

/**
 * The queue pair behind the callback (§2.4): bars unbounded (the must-persist backbone),
 * ticks bounded shed-oldest (freshest wins; backpressure must never reach the socket).
 * Adapts to domain on the LS thread — record allocation is within the cheap-work budget.
 * Also the per-market telemetry the belt and the heartbeat read: every arrival counts as one of its
 * market's updates; a tick that is news — IG's timestamp moved on, or its prices
 * changed at the same instant — also stamps its last-tick time (the watchdog's pull, O(1)) and data
 * time and bumps its counts. A subscription's snapshot repeats the last tick and is not news (E1-T15).
 * Read by other threads, never pushed onto a control queue. Every tick is still queued for storage:
 * the store's dedupe makes a repeat idempotent.
 */
public final class Buffers implements StreamEvents, MarketTelemetry {

    public static final int DEFAULT_TICK_CAPACITY = 100_000;

    public record StateChange(String epic, Instant atUtc, String dealFlag) {
    }

    /** A malformed update as it came, for the pump to record (E10-T1, B32): its market, its subscription ({@code PRICE}
     * or {@code CHART} — the item itself never leaves the callback: a price item carries the account id, G1) and its
     * fields. */
    public record Malformed(String epic, String subscription, Map<String, @Nullable String> fields) {
    }

    /** Malformed updates waiting for the pump; past this many the rest are only counted. */
    static final int MALFORMED_CAPACITY = 1_000;

    /** Told the gap, in seconds of IG's own time, between a market's consecutive ticks that are news — on
     * the LS thread, so it must be cheap (E1-T16: the tick-gap histogram, B24's evidence). */
    @FunctionalInterface
    public interface TickGaps {
        TickGaps NONE = (epic, seconds) -> { };

        void onTickGap(String epic, double seconds);
    }

    /** One market's running telemetry — adders and volatile stamps, written on the LS thread. */
    private static final class Market {
        final LongAdder ticks = new LongAdder();
        final LongAdder bars = new LongAdder();
        final LongAdder dropped = new LongAdder();
        final LongAdder malformed = new LongAdder();
        volatile long lastTickMono = Long.MIN_VALUE;
        final LongAdder updates = new LongAdder();
        @Nullable TickUpdate lastTick; // the LS thread's alone
        volatile long lastBarMono = Long.MIN_VALUE;
        volatile @Nullable Instant lastTickAt;
        volatile @Nullable Instant lastBarAt;
    }

    private final LongSupplier monotonicNanos;
    private final TickGaps tickGaps;
    private final LinkedBlockingQueue<Bar1m> bars = new LinkedBlockingQueue<>();
    private final ArrayBlockingQueue<Tick> ticks;
    private final Queue<StateChange> stateChanges = new ConcurrentLinkedQueue<>();
    private final ArrayBlockingQueue<Malformed> malformed = new ArrayBlockingQueue<>(MALFORMED_CAPACITY);
    private final ConcurrentHashMap<String, String> lastDealFlag = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Market> markets = new ConcurrentHashMap<>();
    private final AtomicLong droppedTicks = new AtomicLong();
    private final AtomicLong malformedUpdates = new AtomicLong();
    private final AtomicLong tickCount = new AtomicLong();
    private final AtomicLong barCount = new AtomicLong();

    public Buffers(int tickCapacity, LongSupplier monotonicNanos) {
        this(tickCapacity, monotonicNanos, TickGaps.NONE);
    }

    public Buffers(int tickCapacity, LongSupplier monotonicNanos, TickGaps tickGaps) {
        this.ticks = new ArrayBlockingQueue<>(tickCapacity);
        this.monotonicNanos = monotonicNanos;
        this.tickGaps = tickGaps;
    }

    @Override
    public void onTick(TickUpdate update) {
        long now = monotonicNanos.getAsLong();
        Market market = market(update.epic());
        TickUpdate last = market.lastTick;
        if (isNews(last, update)) {
            if (last != null) {
                tickGaps.onTickGap(update.epic(),
                        Duration.between(last.timestampUtc(), update.timestampUtc()).toNanos() / 1e9);
            }
            tickCount.incrementAndGet();
            market.ticks.increment();
            market.lastTickMono = now;
            market.lastTickAt = update.timestampUtc();
            market.lastTick = update;
        }
        String previous = lastDealFlag.put(update.epic(), update.dealFlag());
        if (!update.dealFlag().equals(previous)) {
            stateChanges.add(new StateChange(update.epic(), update.timestampUtc(),
                    update.dealFlag()));
        }
        market.updates.increment(); // after the flag: a sweep that sees the count sees its flag
        Tick tick = StreamAdapter.toDomain(update);
        while (!ticks.offer(tick)) {
            Tick shed = ticks.poll();
            if (shed != null) {
                droppedTicks.incrementAndGet();
                market(shed.epic()).dropped.increment(); // the shed tick's market pays, not the arriving one
            }
        }
    }

    private static boolean isNews(@Nullable TickUpdate last, TickUpdate update) {
        if (last == null || update.timestampUtc().isAfter(last.timestampUtc())) {
            return true;
        }
        return update.timestampUtc().equals(last.timestampUtc())
                && (update.bid().compareTo(last.bid()) != 0 || update.ask().compareTo(last.ask()) != 0);
    }

    @Override
    public void onSealedBar(SealedBarUpdate update) {
        barCount.incrementAndGet();
        Market market = market(update.epic());
        market.bars.increment();
        market.lastBarMono = monotonicNanos.getAsLong();
        market.lastBarAt = update.startUtc();
        bars.add(StreamAdapter.toDomain(update));
    }

    @Override
    public void onMalformed(String epic, String itemName, Map<String, @Nullable String> fields) {
        malformedUpdates.incrementAndGet();
        market(epic).malformed.increment();
        int colon = itemName.indexOf(':');
        malformed.offer(new Malformed(epic, colon < 0 ? itemName : itemName.substring(0, colon),
                Collections.unmodifiableMap(new LinkedHashMap<>(fields))));
    }

    private Market market(String epic) {
        return markets.computeIfAbsent(epic, k -> new Market());
    }

    public @Nullable Bar1m peekBarNow() {
        return bars.peek();
    }

    public void removeBarNow() {
        bars.poll();
    }

    public @Nullable Tick pollTickNow() {
        return ticks.poll();
    }

    public @Nullable StateChange peekStateChangeNow() {
        return stateChanges.peek();
    }

    public void removeStateChangeNow() {
        stateChanges.poll();
    }

    public @Nullable Malformed pollMalformedNow() {
        return malformed.poll();
    }

    public long droppedTicks() {
        return droppedTicks.get();
    }

    public long malformedUpdates() {
        return malformedUpdates.get();
    }

    public long tickCount() {
        return tickCount.get();
    }

    public long barCount() {
        return barCount.get();
    }

    @Override
    public long lastTickMono(String epic) {
        Market market = markets.get(epic);
        return market == null ? Long.MIN_VALUE : market.lastTickMono;
    }

    @Override
    public long updates(String epic) {
        Market market = markets.get(epic);
        return market == null ? 0 : market.updates.sum();
    }

    @Override
    public long lastBarMono(String epic) {
        Market market = markets.get(epic);
        return market == null ? Long.MIN_VALUE : market.lastBarMono;
    }

    @Override
    public @Nullable String dealFlag(String epic) {
        return lastDealFlag.get(epic);
    }

    @Override
    public MarketCounts countsFor(String epic) {
        Market market = markets.get(epic);
        if (market == null) {
            return MarketCounts.NONE;
        }
        return new MarketCounts(market.ticks.sum(), market.bars.sum(), market.dropped.sum(),
                market.malformed.sum(), market.lastTickAt, market.lastBarAt);
    }

    @Override
    public int pendingWrites() {
        return bars.size() + ticks.size();
    }
}
