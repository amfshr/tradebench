package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

/** Jobs held in memory — the seam's second implementation, as {@code control-service}'s fetch will be (E9-T8). */
public record InMemoryJobSource(List<JobDefinition> jobs) implements JobSource {

    @Override
    public List<JobDefinition> load() {
        return jobs;
    }
}
