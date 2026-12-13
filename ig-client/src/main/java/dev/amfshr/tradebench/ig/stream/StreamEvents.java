package dev.amfshr.tradebench.ig.stream;

import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * Parsed-update sink. Called on the Lightstreamer session thread — implementations must be
 * cheap, non-blocking, and non-throwing (golden rule 5: hand off to a queue and return).
 */
public interface StreamEvents {

    void onTick(TickUpdate tick);

    void onSealedBar(SealedBarUpdate bar);

    /** A structurally broken update was dropped (in-progress candles are NOT malformed): the
     * market it was subscribed for, the item it arrived on, and its fields as they came — the
     * transport's map, so an implementation that keeps them copies them. */
    void onMalformed(String epic, String itemName, Map<String, @Nullable String> fields);
}
