package dev.amfshr.tradebench.marketdata.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The collector's exit: refused for a configuration IG rejected, else a crash. */
class CollectorExitTest {

    @Test
    void aConfigurationIgRejectedOrASettingRefusedExitsRefusedAndAnythingElseACrash() {
        // B48: the launcher parks a key that exits 78, and restarts one that exits 1
        assertEquals(78, CollectorExit.codeFor("fatal_config"));
        assertEquals(1, CollectorExit.codeFor("budget"));
        assertEquals(1, CollectorExit.codeFor((String) null));
        assertEquals(78, CollectorExit.codeFor(new dev.amfshr.tradebench.ig.error.IgFatalConfigException("a refused setting")));
        assertEquals(78, CollectorExit.codeFor(new IllegalStateException("boot failed",
                new dev.amfshr.tradebench.ig.error.IgFatalConfigException("IG rejected the key"))), "anywhere in its causes");
        assertEquals(1, CollectorExit.codeFor(new IllegalStateException("boot budget exhausted")));
    }

    @Test
    void aStreamsRefusalAtTheStartIsACrashAndSaysWhy() {
        StreamsRefusedException refused = new StreamsRefusedException("the streams file is refused: stream 3 is defined twice");
        assertEquals(1, CollectorExit.codeFor(refused), "a restart reads the file again — never parked");
        assertTrue(Main.startFailure(refused).contains("stream 3 is defined twice"));
    }

    @Test
    void recoveryEndingForARejectedConfigurationExitsRefusedAndAnyOtherEndACrash() {
        // the B48 review's finding 4: the mid-run path — a key whose password was rotated under it
        List<Integer> exits = new ArrayList<>();
        CollectorExit.onRecoveryEnded(() -> "fatal_config", (message, code) -> exits.add(code)).run();
        CollectorExit.onRecoveryEnded(() -> "budget", (message, code) -> exits.add(code)).run();

        assertEquals(List.of(78, 1), exits);
    }
}
