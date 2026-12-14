package dev.amfshr.tradebench.core.jobs;

import java.util.List;

/** What one key streams: its owner, its environment, and the markets of every job on it — each market once, in the
 * order first named (data is keyed (user, source, market), so two jobs naming one market share its stream). */
public record KeyJobs(String key, String user, Environment environment, List<String> markets, List<StreamJob> jobs) {
}
