package dev.amfshr.tradebench.marketdata.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** A key's env file read as the shell — and G1's value check — read it (the review's finding 7). */
class KeyFilesTest {

    @Test
    void aValueIsReadAsTheShellReadsIt() {
        assertEquals("synthetic-api", KeyFiles.unquoted("'synthetic-api' # the demo key"), "a comment after a quoted value");
        assertEquals("synthetic-api", KeyFiles.unquoted("synthetic-api # the demo key"), "a comment after a bare value");
        assertEquals("a # inside", KeyFiles.unquoted("'a # inside'"), "a hash inside quotes is the value's");
        assertEquals("say \"hi\"", KeyFiles.unquoted("\"say \\\"hi\\\"\""), "an escaped quote kept in double quotes");
        assertEquals("", KeyFiles.unquoted("# only a comment"));
        assertEquals("bare", KeyFiles.unquoted("bare"));
    }

    @Test
    void anExportedEntryIsReadByItsNameAsG1ReadsIt(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Files.writeString(dir.resolve("k.env"), "export IG_DEMO_API_KEY='synthetic-api'\n");

        assertEquals(java.util.Map.of("IG_DEMO_API_KEY", "synthetic-api"), new KeyFiles(dir).of("k").orElseThrow());
    }
}
