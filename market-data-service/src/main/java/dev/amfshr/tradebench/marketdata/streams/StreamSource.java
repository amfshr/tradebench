package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.StreamBook;
import dev.amfshr.tradebench.core.streams.StreamDefinition;

/** Where the streams come from: a file on the box now ({@link YamlStreamSource}), {@code control-service}'s
 * fetch later (E9-T8, D32 (3)). It reports what it holds; {@link dev.amfshr.tradebench.core.streams.StreamBook} decides whether it is valid. */
public interface StreamSource {

    /** Every stream the source holds; an unreadable or malformed source throws {@link InvalidStreamsException}. */
    List<StreamDefinition> load();
}
