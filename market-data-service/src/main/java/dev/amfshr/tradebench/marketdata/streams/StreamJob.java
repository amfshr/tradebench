package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

import dev.amfshr.tradebench.ig.IgEnvironment;

/** A stream job that passed {@link JobBook}'s rules. {@code isPublic} is carried, not acted on: who may read the
 * data is {@code control-service}'s read model (D41, E9). */
public record StreamJob(long id, long version, String user, IgEnvironment environment, String key,
        List<String> markets, boolean isPublic) {
}
