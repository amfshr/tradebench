package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;

/** Streams held in memory — the seam's second implementation, as {@code control-service}'s fetch will be (E9-T8). */
public record InMemoryStreamSource(List<UncheckedMarketStream> streams) implements StreamSource {

    @Override
    public List<UncheckedMarketStream> load() {
        return streams;
    }
}
