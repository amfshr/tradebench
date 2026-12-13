package dev.amfshr.tradebench.ig.rest;

import java.util.List;

/** A /prices page: the candles, the minutes IG served empty, and the allowance state after this request. */
public record PriceHistory(List<PriceCandle> candles, List<EmptyCandle> empty, Allowance allowance) {

    public PriceHistory(List<PriceCandle> candles, Allowance allowance) {
        this(candles, List.of(), allowance);
    }
}
