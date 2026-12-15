package dev.amfshr.tradebench.core.streams;

import java.util.List;

import org.jspecify.annotations.Nullable;

/** A stream as its source holds it, unchecked — every field may be missing; {@link StreamCatalog} judges them. There is
 * no credential field: a stream names its key, and the key's credentials stay in that key's env file (D42 R9). */
public record UncheckedMarketStream(@Nullable Long id, @Nullable Long version, @Nullable String user,
        @Nullable String environment, @Nullable String key, @Nullable List<String> markets, @Nullable Boolean isPublic) {
}
