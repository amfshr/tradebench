package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

import dev.amfshr.tradebench.ig.IgEnvironment;

/** What one key streams: its owner, its environment, and the markets of every job on it — each market once, in the
 * order first named (data is keyed (user, source, market), so two jobs naming one market share its stream). */
public record KeyJobs(String key, String user, IgEnvironment environment, List<String> markets, List<StreamJob> jobs) {
}
