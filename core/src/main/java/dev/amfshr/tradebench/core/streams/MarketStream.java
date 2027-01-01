package dev.amfshr.tradebench.core.streams;

import java.util.List;

/** A stream that passed {@link StreamCatalog}'s rules. {@code isPublic} is carried, not acted on: who may read the
 * data is {@code control-service}'s read model. */
public record MarketStream(long id, long version, String user, BrokerEnvironment environment, String key,
        List<String> markets, boolean isPublic) {
}
