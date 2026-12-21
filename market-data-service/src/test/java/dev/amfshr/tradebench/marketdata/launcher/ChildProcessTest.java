package dev.amfshr.tradebench.marketdata.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The real spawner: a child's environment is exactly what it is given — none of the launcher's own (E10-T5, R4). */
class ChildProcessTest {

    @TempDir
    Path dir;

    private String script(String body) throws Exception {
        Path file = dir.resolve("child.sh");
        Files.writeString(file, "#!/bin/sh\n" + body + "\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return file.toString();
    }

    @Test
    void aChildSeesOnlyTheEnvironmentItIsGiven() throws Exception {
        // exit 7 only if its one setting is there and the launcher's own (HOME, and with it any IG_*) is not — the shell
        // sets a PATH of its own, so PATH proves nothing
        String command = script("[ \"$ONLY\" = \"this\" ] && [ -z \"$HOME\" ] && exit 7; exit 1");

        ChildProcess child = ChildProcess.spawner(command).start("synthetic-key", Map.of("ONLY", "this"));

        assertTrue(child.awaitExit(Duration.ofSeconds(10)));
        assertEquals(7, child.exit().getAsInt());
    }

    @Test
    void aStoppedChildExitsAndItsExitIsSeen() throws Exception {
        ChildProcess child = ChildProcess.spawner(script("exec sleep 30")).start("synthetic-key", Map.of());
        assertTrue(child.exit().isEmpty(), "running");

        child.stop();

        assertTrue(child.awaitExit(Duration.ofSeconds(10)), "SIGTERM ends it");
        assertTrue(child.exit().isPresent());
    }
}
