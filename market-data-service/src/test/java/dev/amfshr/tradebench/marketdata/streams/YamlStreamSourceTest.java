package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.amfshr.tradebench.core.streams.BrokerEnvironment;
import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.core.streams.KeyAssignment;

/** E10-T3: what only a file can get wrong — unreadable, malformed, a field the model does not know (a credential typed
 * in), a field named twice — and the committed example, which must load as it stands. */
class YamlStreamSourceTest {

    private static final String ONE_JOB = """
            streams:
              - id: 1
                version: 1
                user: synthetic-owner
                environment: demo
                key: synthetic-key
                markets: [IX.D.SYNTHA.CASH.IP]
            """;

    @TempDir
    Path dir;

    private String refusal(String text) throws IOException {
        Path file = dir.resolve("streams.yaml");
        Files.writeString(file, text);
        return assertThrows(InvalidStreamsException.class, () -> new YamlStreamSource(file).load()).getMessage();
    }

    @Test
    void aWellFormedFileLoads() throws IOException {
        Path file = dir.resolve("streams.yaml");
        Files.writeString(file, ONE_JOB);

        assertEquals(List.of(new UncheckedMarketStream(1L, 1L, "synthetic-owner", "demo", "synthetic-key",
                List.of("IX.D.SYNTHA.CASH.IP"), null)), new YamlStreamSource(file).load());
    }

    @Test
    void anUnreadableFileIsRefusedWithoutNamingItsPath() {
        Path missing = dir.resolve("nowhere-synthetic.yaml");

        String message = assertThrows(InvalidStreamsException.class, () -> new YamlStreamSource(missing).load()).getMessage();

        assertTrue(message.contains("cannot be read"), message);
        assertFalse(message.contains("nowhere-synthetic"), "the path is an .env value (G1): " + message);
    }

    @Test
    void aCredentialTypedIntoTheFileIsRefusedNotLoaded() throws IOException {
        // the model has no credential field, and an unknown field refuses the file: a secret never rides along
        String message = refusal(ONE_JOB + "    password: x\n");

        assertEquals("the streams file is malformed at line 9, column 1: 'password' is not a stream's field", message,
                "the field's name and its place — never its value");
    }

    @Test
    void aFieldNamedTwiceIsRefused() throws IOException {
        String message = refusal(ONE_JOB.replace("    version: 1\n", "    version: 1\n    version: 2\n"));

        assertTrue(message.contains("version"), message);
    }

    @Test
    void aRefusalNeverQuotesAValueFromTheFile() throws IOException {
        // the parser's own message quotes the file; a secret typed in the wrong place must not reach the log (G1)
        for (String planted : List.of(
                ONE_JOB.replace("id: 1", "id: SYNTHETIC-PLANTED-1"),
                ONE_JOB + "    public: SYNTHETIC-PLANTED-2\n",
                ONE_JOB.replace("markets: [IX.D.SYNTHA.CASH.IP]", "markets: SYNTHETIC-PLANTED-3"),
                ONE_JOB.replace("user: synthetic-owner", "user: \"SYNTHETIC-PLANTED-4"),
                ONE_JOB + "\tenvironment: SYNTHETIC-PLANTED-5\n")) {
            String message = refusal(planted);
            assertTrue(message.startsWith("the streams file is malformed at line "), message);
            assertFalse(message.contains("PLANTED"), message);
        }
    }

    @Test
    void aTypeMismatchNamesItsField() throws IOException {
        String message = refusal(ONE_JOB.replace("version: 1", "version: SYNTHETIC-PLANTED"));

        assertTrue(message.contains("at line 3, column "), "the place, as the operator counts it: " + message);
        assertTrue(message.contains("'streams[0].version' holds the wrong kind of value"), message);
    }

    @Test
    void aFractionalIdIsNotAWholeOne() throws IOException {
        String message = refusal(ONE_JOB.replace("id: 1", "id: 2.9"));

        assertTrue(message.contains("'streams[0].id' holds the wrong kind of value"), message);
    }

    @Test
    void aSecondDocumentAfterTheJobsIsRefusedNotIgnored() throws IOException {
        String message = refusal(ONE_JOB + "---\nnote: SYNTHETIC-PLANTED-6\n");

        assertTrue(message.startsWith("the streams file is malformed at line "), message);
        assertFalse(message.contains("PLANTED"), message);
    }

    @Test
    void malformedYamlIsRefused() throws IOException {
        assertTrue(refusal("streams: [ { id: 1, \n").contains("malformed"));
    }

    @Test
    void aFileWithoutAJobsListIsRefused() throws IOException {
        assertTrue(refusal("stream:\n  - id: 1\n").contains("malformed"), "an unknown top-level field");
        String empty = refusal("# nothing yet\n");
        assertTrue(empty.contains("no 'streams' list"), empty);
        assertTrue(refusal("streams:\n").contains("no 'streams' list"));
    }

    @Test
    void anEmptyJobEntryIsRefused() throws IOException {
        assertTrue(refusal("streams:\n  -\n").contains("empty stream entry"));
    }

    @Test
    void theCommittedExampleLoadsAsItStands() {
        KeyAssignment example = StreamCatalog.from(new YamlStreamSource(Path.of("../deploy/env/streams.example.yaml")).load()).forKey("platform-demo");

        assertEquals(BrokerEnvironment.DEMO, example.environment());
        assertEquals(2, example.markets().size());
        assertTrue(example.streams().getFirst().isPublic());
    }
}
