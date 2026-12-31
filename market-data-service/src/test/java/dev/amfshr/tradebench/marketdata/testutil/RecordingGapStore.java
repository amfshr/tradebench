package dev.amfshr.tradebench.marketdata.testutil;

import java.util.ArrayList;
import java.util.List;

import dev.amfshr.tradebench.marketdata.capture.GapDetector;
import dev.amfshr.tradebench.marketdata.capture.GapStore;

/** Every gap recorded, in order; {@link #down} makes each write fail (Tier 2). */
public final class RecordingGapStore implements GapStore {

    public final List<GapDetector.Gap> gaps = new ArrayList<>();
    public boolean down;

    @Override
    public void record(GapDetector.Gap gap) {
        if (down) {
            throw new IllegalStateException("bar_gaps unavailable");
        }
        gaps.add(gap);
    }
}
