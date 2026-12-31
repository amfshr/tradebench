package dev.amfshr.tradebench.core.ciprobe;

import static org.junit.jupiter.api.Assertions.fail;

import org.junit.jupiter.api.Test;

class FailedBuildKeepsReportsTest {

    @Test
    void failsOnPurpose() {
        fail("a deliberate red build: the test-reports artifact must carry this report");
    }
}
