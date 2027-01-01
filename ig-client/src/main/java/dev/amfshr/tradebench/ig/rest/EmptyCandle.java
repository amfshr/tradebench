package dev.amfshr.tradebench.ig.rest;

import java.time.Instant;

import org.jspecify.annotations.Nullable;

/**
 * A candle IG served with no price at all — every bid and ask of its four points null — though it may carry a
 * volume (seen on a US holiday: a volume of 8, nothing else). It is not a bar: the client reports
 * it beside the candles, and a caller decides what IG's empty minute means. Only this exact shape;
 * any other partial candle is still refused.
 */
public record EmptyCandle(Instant snapshotTimeUtc, @Nullable Long lastTradedVolume) {
}
