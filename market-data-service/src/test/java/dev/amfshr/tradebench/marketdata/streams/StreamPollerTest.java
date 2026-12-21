package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.testutil.RecordingEventLog;

/** The file's trigger: a look that throws is said, and the thread lives on to look again. */
class StreamPollerTest {

    @Test
    void aLookThatThrowsIsAWarningAndTheNextLookTriesAgain() {
        List<String> log = new ArrayList<>();
        KeyAssignment boot = StreamCatalog.from(List.of(new UncheckedMarketStream(1L, 1L, "platform", "demo", "platform-demo",
                List.of("IX.D.DAX.DAILY.IP"), null))).forKey("platform-demo");
        StreamPoller poller = new StreamPoller(new StreamReconciler(boot, () -> {
            throw new IllegalStateException("the disk went away");
        }, (removed, added) -> { }, new RecordingEventLog(), log::add, java.time.Instant::now), duration -> { }, log::add);

        poller.look();

        assertEquals(List.of(LogLine.warn("streams: a look failed — java.lang.IllegalStateException: the disk went away;"
                + " the next tries again")), log);
    }
}
