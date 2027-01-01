/** How the collector gets its streams: through {@link dev.amfshr.tradebench.marketdata.streams.StreamSource} —
 * a local file until {@code control-service} serves them. What a stream is, and the rules it keeps, is the shared
 * contract in {@code dev.amfshr.tradebench.core.streams}; the collector judges what it loads by them, never trusting it. */
@NullMarked
package dev.amfshr.tradebench.marketdata.streams;

import org.jspecify.annotations.NullMarked;
