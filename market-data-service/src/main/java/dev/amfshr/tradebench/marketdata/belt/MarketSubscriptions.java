package dev.amfshr.tradebench.marketdata.belt;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

import org.jspecify.annotations.Nullable;

import dev.amfshr.tradebench.ig.stream.IgStreamSession;
import dev.amfshr.tradebench.ig.stream.StreamTransport;
import dev.amfshr.tradebench.marketdata.events.LogLine;

/**
 * One connection's market subscriptions: the session they live on and each market's PRICE and CHART pair, held leg by
 * leg. A pair is subscribed whole or not at all, and dropped leg by leg, so nothing live is forgotten and nothing
 * already gone is handed to the SDK again. Closing the session is its owner's.
 *
 * <p>Not thread-safe: used on the boot thread for the boot connect, then on the supervisor's sweep thread only.
 */
final class MarketSubscriptions {

    /** A market's pair, leg by leg: a leg is forgotten the moment its own unsubscribe succeeds, so
     * a refused twin never leaves an inactive handle to be re-passed to the SDK (E1-T10 #15). */
    private static final class Pair {
        StreamTransport.@Nullable SubscriptionHandle price;
        StreamTransport.@Nullable SubscriptionHandle chart;

        Pair(StreamTransport.SubscriptionHandle price, StreamTransport.SubscriptionHandle chart) {
            this.price = price;
            this.chart = chart;
        }
    }

    private final IgStreamSession live;
    private final GenerationGate gate;
    private final Consumer<String> log;
    private final Map<String, Pair> legs = new HashMap<>();

    MarketSubscriptions(IgStreamSession live, GenerationGate gate, Consumer<String> log) {
        this.live = live;
        this.gate = gate;
        this.log = log;
    }

    IgStreamSession session() {
        return live;
    }

    /** Subscribes {@code epic}'s pair, its legs reporting through the gate as generation {@code gen}.
     * @throws RuntimeException the subscribe's own failure, with nothing of the pair left subscribed */
    void subscribe(String epic, int gen) {
        legs.put(epic, subscribePair(epic, gen));
    }

    /** Both legs or neither: a CHART subscribe that throws rolls the PRICE leg back, so no handle
     * streams without an owner and the next attempt starts clean (#16). */
    private Pair subscribePair(String epic, int gen) {
        StreamTransport.SubscriptionHandle price =
                live.subscribePrice(epic, gate.legListener(epic, WitnessQuarantine.Kind.PRICE, gen));
        try {
            return new Pair(price, live.subscribeChart1m(epic, gate.legListener(epic, WitnessQuarantine.Kind.CHART, gen)));
        } catch (RuntimeException e) {
            try {
                live.unsubscribe(price);
            } catch (RuntimeException rollback) {
                log.accept(LogLine.error("rollback of " + epic + " PRICE refused — a leg streams unowned: " + rollback));
            }
            throw e;
        }
    }

    /** Drop a market's pair, leg by leg: each leg is forgotten as its own unsubscribe succeeds, a
     * refused one is kept for the next attempt — so nothing live is ever forgotten, and nothing
     * already gone is ever re-passed to the SDK (#15). The first refusal is rethrown. */
    void drop(String epic) {
        Pair pair = legs.get(epic);
        if (pair == null) {
            return;
        }
        RuntimeException refused = null;
        if (pair.price != null) {
            try {
                live.unsubscribe(pair.price);
                pair.price = null;
            } catch (RuntimeException e) {
                refused = e;
            }
        }
        if (pair.chart != null) {
            try {
                live.unsubscribe(pair.chart);
                pair.chart = null;
            } catch (RuntimeException e) {
                refused = refused == null ? e : refused;
            }
        }
        if (pair.price == null && pair.chart == null) {
            legs.remove(epic);
        }
        if (refused != null) {
            throw refused;
        }
    }
}
