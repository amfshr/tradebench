/** How the collector gets its stream jobs (E10-T3): through {@link dev.amfshr.tradebench.marketdata.streams.JobSource} —
 * a local file until {@code control-service} serves them (E9-T8). What a job is, and the rules it keeps, is the shared
 * contract in {@code dev.amfshr.tradebench.core.jobs}; the collector judges what it loads by them, never trusting it. */
@NullMarked
package dev.amfshr.tradebench.marketdata.streams;

import org.jspecify.annotations.NullMarked;
