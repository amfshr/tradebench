package dev.amfshr.tradebench.core.streams;

import java.util.List;

/** A stream that passed {@link StreamBook}'s rules. {@code isPublic} is carried, not acted on: who may read the
 * data is {@code control-service}'s read model (D41, E9). */
public record Stream(long id, long version, String user, Environment environment, String key,
        List<String> markets, boolean isPublic) {
}
