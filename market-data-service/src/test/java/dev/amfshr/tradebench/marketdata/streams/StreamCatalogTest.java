package dev.amfshr.tradebench.marketdata.streams;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import dev.amfshr.tradebench.core.streams.BrokerEnvironment;
import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.StreamCatalog;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;
import dev.amfshr.tradebench.core.streams.KeyAssignment;
import dev.amfshr.tradebench.core.streams.MarketStream;

/**
 * E10-T3: the stream rules, each run against both sources — the YAML file and an in-memory list — so the interface is
 * the seam (the DoD). Users, keys and markets are synthetic (G1).
 */
class StreamCatalogTest {

    private static final String A = "IX.D.SYNTHA.CASH.IP";
    private static final String B = "IX.D.SYNTHB.CASH.IP";
    private static final String C = "IX.D.SYNTHC.CASH.IP";

    @TempDir
    static Path dir;

    /** A source of the given streams: the YAML file (each stream written out as a person would) or the list as it is. */
    static List<Function<List<UncheckedMarketStream>, StreamSource>> sources() {
        Function<List<UncheckedMarketStream>, StreamSource> yaml = streams -> {
            try {
                Path file = Files.createTempFile(dir, "streams", ".yaml");
                Files.writeString(file, yaml(streams));
                return new YamlStreamSource(file);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        Function<List<UncheckedMarketStream>, StreamSource> memory = InMemoryStreamSource::new;
        return List.of(named("yaml", yaml), named("memory", memory));
    }

    private static Function<List<UncheckedMarketStream>, StreamSource> named(String name, Function<List<UncheckedMarketStream>, StreamSource> f) {
        return new Function<>() {
            @Override
            public StreamSource apply(List<UncheckedMarketStream> streams) {
                return f.apply(streams);
            }

            @Override
            public String toString() {
                return name;
            }
        };
    }

    private static UncheckedMarketStream stream(long id, String user, @Nullable String environment, String key, String... markets) {
        return new UncheckedMarketStream(id, 1L, user, environment, key, List.of(markets), null);
    }

    private static StreamCatalog book(Function<List<UncheckedMarketStream>, StreamSource> source, UncheckedMarketStream... streams) {
        return StreamCatalog.from(source.apply(List.of(streams)).load());
    }

    private static String refusal(Function<List<UncheckedMarketStream>, StreamSource> source, UncheckedMarketStream... streams) {
        return assertThrows(InvalidStreamsException.class, () -> book(source, streams)).getMessage();
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aKeysJobsGiveItsOwnerItsEnvironmentAndItsMarkets(Function<List<UncheckedMarketStream>, StreamSource> source) {
        KeyAssignment keyAssignment = book(source, stream(7, "owner-a", "demo", "owner-a-demo", A, B)).forKey("owner-a-demo");

        assertEquals("owner-a", keyAssignment.user());
        assertEquals(BrokerEnvironment.DEMO, keyAssignment.environment());
        assertEquals(List.of(A, B), keyAssignment.markets());
        assertEquals(List.of(7L), keyAssignment.streams().stream().map(MarketStream::id).toList());
        assertFalse(keyAssignment.streams().getFirst().isPublic(), "public left out is not public");
    }

    @ParameterizedTest
    @MethodSource("sources")
    void twoJobsOnOneKeyStreamTheirMarketsOnceInTheOrderFirstNamed(Function<List<UncheckedMarketStream>, StreamSource> source) {
        KeyAssignment keyAssignment = book(source, stream(1, "owner-a", "live", "k", B, A), stream(2, "owner-a", "live", "k", A, C))
                .forKey("k");

        assertEquals(List.of(B, A, C), keyAssignment.markets());
        assertEquals(BrokerEnvironment.LIVE, keyAssignment.environment());
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aKeyStreamsTwentyMarketsButNotTwentyOne(Function<List<UncheckedMarketStream>, StreamSource> source) {
        // the union counts: 12 + 10 sharing two is 20, accepted; one more market is 21
        String[] first = markets(0, 12);
        String[] second = markets(10, 20);
        assertEquals(20, book(source, stream(1, "o", "demo", "k", first), stream(2, "o", "demo", "k", second))
                .forKey("k").markets().size());

        String message = refusal(source, stream(1, "o", "demo", "k", first), stream(2, "o", "demo", "k", markets(10, 21)));
        assertTrue(message.contains("21 markets"), message);
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aUserHoldsOneDemoKeyAndOneLiveKey(Function<List<UncheckedMarketStream>, StreamSource> source) {
        StreamCatalog both = book(source, stream(1, "o", "demo", "o-demo", A), stream(2, "o", "live", "o-live", A));
        assertEquals(BrokerEnvironment.LIVE, both.forKey("o-live").environment());

        String message = refusal(source, stream(1, "o", "demo", "o-demo", A), stream(2, "o", "demo", "o-demo-2", B));
        assertTrue(message.contains("two demo keys"), message);
        assertTrue(refusal(source, stream(1, "o", "live", "l1", A), stream(2, "o", "live", "l2", B)).contains("two live keys"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void twoUsersEachWithADemoKeyIsFine(Function<List<UncheckedMarketStream>, StreamSource> source) {
        StreamCatalog two = book(source, stream(1, "o", "demo", "o-demo", A), stream(2, "p", "demo", "p-demo", A));

        assertEquals("p", two.forKey("p-demo").user());
    }

    @ParameterizedTest
    @MethodSource("sources")
    void anEnvironmentMustBeDemoOrLiveExactly(Function<List<UncheckedMarketStream>, StreamSource> source) {
        assertTrue(refusal(source, stream(1, "o", null, "k", A)).contains("names no environment"));
        assertTrue(refusal(source, stream(1, "o", "paper", "k", A)).contains("'paper'"));
        assertTrue(refusal(source, stream(1, "o", "DEMO", "k", A)).contains("'DEMO'"), "the spelling is the contract");
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aKeyIsOneUsersAndOneEnvironments(Function<List<UncheckedMarketStream>, StreamSource> source) {
        assertTrue(refusal(source, stream(1, "o", "demo", "k", A), stream(2, "p", "demo", "k", B)).contains("two users"));
        assertTrue(refusal(source, stream(1, "o", "demo", "k", A), stream(2, "o", "live", "k", B)).contains("both demo and live"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aJobIdIsUniqueAndPositive(Function<List<UncheckedMarketStream>, StreamSource> source) {
        assertTrue(refusal(source, stream(3, "o", "demo", "k", A), stream(3, "o", "demo", "k", B)).contains("stream 3 is defined twice"));
        assertTrue(refusal(source, stream(0, "o", "demo", "k", A)).contains("positive id"));
        assertEquals(List.of(A), book(source, stream(1, "o", "demo", "k", A)).forKey("k").markets(), "1 is the first id");
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aJobVersionIsPositive(Function<List<UncheckedMarketStream>, StreamSource> source) {
        UncheckedMarketStream zero = new UncheckedMarketStream(1L, 0L, "o", "demo", "k", List.of(A), null);

        assertTrue(assertThrows(InvalidStreamsException.class, () -> StreamCatalog.from(source.apply(List.of(zero)).load()))
                .getMessage().contains("positive version"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aJobNamesItsUserItsKeyAndItsMarketsEachOnce(Function<List<UncheckedMarketStream>, StreamSource> source) {
        assertTrue(refusal(source, stream(1, " ", "demo", "k", A)).contains("names no user"));
        assertTrue(refusal(source, stream(1, "o", "demo", "", A)).contains("names no key"));
        assertTrue(refusal(source, stream(1, "o", "demo", "k")).contains("names no market"));
        assertTrue(refusal(source, stream(1, "o", "demo", "k", A, B, A)).contains("names " + A + " twice"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aBlankMarketIsRefused(Function<List<UncheckedMarketStream>, StreamSource> source) {
        assertTrue(refusal(source, stream(1, "o", "demo", "k", A, "")).contains("names a blank market"));
        assertTrue(refusal(source, stream(1, "o", "demo", "k", " ", A)).contains("names a blank market"));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aJobWithoutAnIdAVersionOrItsMarketsIsRefused(Function<List<UncheckedMarketStream>, StreamSource> source) {
        UncheckedMarketStream noId = new UncheckedMarketStream(null, 1L, "o", "demo", "k", List.of(A), null);
        UncheckedMarketStream noVersion = new UncheckedMarketStream(2L, null, "o", "demo", "k", List.of(A), null);
        UncheckedMarketStream noMarkets = new UncheckedMarketStream(3L, 1L, "o", "demo", "k", null, null);

        assertEquals("a stream without an id needs a positive id", refusal(source, noId));
        assertEquals("stream 2 needs a positive version", refusal(source, noVersion));
        assertEquals("stream 3 names no market", refusal(source, noMarkets));
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aRefusalNamesJobsNeverAKeyOrAUser(Function<List<UncheckedMarketStream>, StreamSource> source) {
        // the key and the user are the operator's own words — the line names the streams by id (D37, G1)
        for (String message : List.of(
                refusal(source, stream(1, "owner-x", "demo", "key-x", A), stream(2, "owner-x", "demo", "key-y", B)),
                refusal(source, stream(1, "owner-x", "demo", "key-x", A), stream(2, "owner-y", "demo", "key-x", B)),
                refusal(source, stream(1, "owner-x", "demo", "key-x", A), stream(2, "owner-x", "live", "key-x", B)),
                refusal(source, stream(1, "owner-x", "demo", "key-x", markets(0, 21))))) {
            assertTrue(message.contains("streams") && message.contains("1"), message);
            assertFalse(message.contains("owner-") || message.contains("key-"), message);
        }
    }

    @ParameterizedTest
    @MethodSource("sources")
    void thePublicFlagIsCarried(Function<List<UncheckedMarketStream>, StreamSource> source) {
        UncheckedMarketStream shared = new UncheckedMarketStream(1L, 1L, "o", "demo", "k", List.of(A), true);

        assertTrue(StreamCatalog.from(source.apply(List.of(shared)).load()).forKey("k").streams().getFirst().isPublic());
    }

    @ParameterizedTest
    @MethodSource("sources")
    void aKeyNoJobNamesIsRefused(Function<List<UncheckedMarketStream>, StreamSource> source) {
        StreamCatalog book = book(source, stream(1, "o", "demo", "k", A));

        String message = assertThrows(InvalidStreamsException.class, () -> book.forKey("other")).getMessage();
        assertTrue(message.contains("no stream names the configured key"), message);
        assertFalse(message.contains("other"), "a key's name is the operator's, kept out of the line: " + message);
    }

    private static String[] markets(int from, int to) {
        return IntStream.range(from, to).mapToObj(i -> "IX.D.SYNTH" + i + ".CASH.IP").toArray(String[]::new);
    }

    /** The streams as a person writes them in the file — every field the definition carries, in the file's own names. */
    static String yaml(List<UncheckedMarketStream> streams) {
        List<String> lines = new ArrayList<>(List.of("streams:"));
        for (UncheckedMarketStream j : streams) {
            lines.add("  - id: " + j.id());
            lines.add("    version: " + j.version());
            lines.add("    user: '" + j.user() + "'");
            if (j.environment() != null) {
                lines.add("    environment: '" + j.environment() + "'");
            }
            lines.add("    key: '" + j.key() + "'");
            if (j.markets() != null) {
                lines.add("    markets: [" + String.join(", ", j.markets().stream().map(m -> "'" + m + "'").toList()) + "]");
            }
            if (j.isPublic() != null) {
                lines.add("    public: " + j.isPublic());
            }
        }
        return String.join("\n", lines) + "\n";
    }

    @Test
    void everyKeyTheStreamsNameIsListedOnceInTheOrderFirstNamed() {
        StreamCatalog catalog = StreamCatalog.from(List.of(
                new UncheckedMarketStream(1L, 1L, "platform", "demo", "platform-demo", List.of("IX.D.DAX.DAILY.IP"), null),
                new UncheckedMarketStream(2L, 1L, "platform", "live", "platform-live", List.of("IX.D.DAX.DAILY.IP"), null),
                new UncheckedMarketStream(3L, 1L, "platform", "demo", "platform-demo", List.of("IX.D.FTSE.DAILY.IP"), null)));

        assertEquals(List.of("platform-demo", "platform-live"), catalog.keys().stream().map(KeyAssignment::key).toList());
    }

    @Test
    void aKeyNameThatIsNotPlainIsRefusedAndAPlainOneAccepted() {
        // the review's finding 4: a key name is a file name, an instance and a telemetry label
        for (String unsafe : List.of("../outside", "a/b", "demo,service.name=x", ".hidden", "-dash", "a".repeat(65))) {
            InvalidStreamsException thrown = assertThrows(InvalidStreamsException.class, () -> StreamCatalog.from(List.of(
                    new UncheckedMarketStream(1L, 1L, "platform", "demo", unsafe, List.of("IX.D.DAX.DAILY.IP"), null))), unsafe);
            assertTrue(thrown.getMessage().contains("not a plain name"), thrown.getMessage());
            assertFalse(thrown.getMessage().contains(unsafe), "a refusal never names the key");
        }
        String longest = "a".repeat(64);
        assertEquals(longest, StreamCatalog.from(List.of(new UncheckedMarketStream(1L, 1L, "platform", "live", longest,
                List.of("IX.D.DAX.DAILY.IP"), null))).keys().getFirst().key(), "64, exactly, accepted");
        assertEquals("platform-live_2.b", StreamCatalog.from(List.of(new UncheckedMarketStream(1L, 1L, "platform", "live",
                "platform-live_2.b", List.of("IX.D.DAX.DAILY.IP"), null))).keys().getFirst().key());
    }
}
