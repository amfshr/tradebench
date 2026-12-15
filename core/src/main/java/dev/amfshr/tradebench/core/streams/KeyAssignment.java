package dev.amfshr.tradebench.core.streams;

import java.util.List;

/** What one key streams: its owner, its environment, and the markets of every stream on it — each market once, in the
 * order first named (data is keyed (user, source, market), so two streams naming one market share one subscription). */
public record KeyStreams(String key, String user, Environment environment, List<String> markets, List<Stream> streams) {
}
