package dev.amfshr.tradebench.marketdata.capture;

/** Persists detected bar gaps (bar_gaps). Idempotent by span — a re-detected gap is a no-op. */
public interface GapStore {

    void record(GapDetector.Gap gap);
}
