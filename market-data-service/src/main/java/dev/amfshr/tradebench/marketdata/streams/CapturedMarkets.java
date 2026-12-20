package dev.amfshr.tradebench.marketdata.streams;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The markets this key captures now (E10-T4): the key's markets at boot, then changed in place as a reconcile is
 * applied — on the sweep thread, which owns the stream — and read from any thread. What a removed market is still owed —
 * its last day's heal and archive — is the record's to say (its {@code market_removed} row), never this memory's, so a
 * restart cannot lose it. Listeners hear
 * an add before the market is subscribed (a metric's series exists at zero before its first count, B29) and a removal
 * after it is unsubscribed.
 */
public final class CapturedMarkets {

    private volatile List<String> now;
    private final List<Consumer<String>> onAdded = new CopyOnWriteArrayList<>();
    private final List<Consumer<String>> onRemoved = new CopyOnWriteArrayList<>();

    public CapturedMarkets(List<String> atBoot) {
        this.now = List.copyOf(atBoot);
    }

    public List<String> now() {
        return now;
    }

    public boolean contains(String epic) {
        return now.contains(epic);
    }

    public void onAdded(Consumer<String> listener) {
        onAdded.add(listener);
    }

    public void onRemoved(Consumer<String> listener) {
        onRemoved.add(listener);
    }

    /** Captured from now; false if it already was. */
    public synchronized boolean add(String epic) {
        if (now.contains(epic)) {
            return false;
        }
        List<String> next = new ArrayList<>(now);
        next.add(epic);
        onAdded.forEach(listener -> listener.accept(epic));
        now = List.copyOf(next);
        return true;
    }

    /** No longer captured; false if it was not. */
    public synchronized boolean remove(String epic) {
        if (!now.contains(epic)) {
            return false;
        }
        List<String> next = new ArrayList<>(now);
        next.remove(epic);
        now = List.copyOf(next);
        onRemoved.forEach(listener -> listener.accept(epic));
        return true;
    }
}
