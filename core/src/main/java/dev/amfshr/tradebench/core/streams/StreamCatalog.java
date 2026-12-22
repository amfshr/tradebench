package dev.amfshr.tradebench.core.streams;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

/**
 * The streams, judged whole (E10-T3): one invalid stream refuses them all, naming the stream and the rule (P9). The
 * rules are the collector's — IG's hard limits and D41's shape; the per-user stream quota is {@code control-service}'s
 * (D41). A stream needs an id and a version (both positive), a user, an environment {@code demo} or {@code live}, a key
 * and at least one market, none named twice; {@code public} may be left out (not public). Across the streams: ids are
 * unique; a key belongs to one user and one environment; a user holds at most one demo key and one live key (D41);
 * and a key streams at most {@value #MARKETS_A_KEY} markets — IG's 40 subscriptions a connection, two a market.
 * A refusal names streams by id, never a key or a user: those are the operator's own words, kept out of logs (D37, G1).
 */
public final class StreamCatalog {

    public static final int MARKETS_A_KEY = 20;

    /** A key's name is a file name (its env file), part of an instance name and a telemetry label (E10-T5): plain, so it can
     * never reach outside the keys folder nor add a label of its own. */
    private static final java.util.regex.Pattern KEY_NAME = java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private final Map<String, KeyAssignment> byKey;

    private StreamCatalog(Map<String, KeyAssignment> byKey) {
        this.byKey = byKey;
    }

    public static StreamCatalog from(List<UncheckedMarketStream> definitions) {
        List<MarketStream> streams = new ArrayList<>();
        Set<Long> ids = new HashSet<>();
        for (UncheckedMarketStream definition : definitions) {
            MarketStream stream = checked(definition);
            if (!ids.add(stream.id())) {
                throw new InvalidStreamsException("stream " + stream.id() + " is defined twice");
            }
            streams.add(stream);
        }
        Map<String, List<MarketStream>> grouped = new LinkedHashMap<>();
        streams.forEach(stream -> grouped.computeIfAbsent(stream.key(), k -> new ArrayList<>()).add(stream));
        Map<String, KeyAssignment> byKey = new LinkedHashMap<>();
        Map<String, KeyAssignment> keyFor = new HashMap<>(); // "<user> <environment>" → its one key
        for (Map.Entry<String, List<MarketStream>> entry : grouped.entrySet()) {
            KeyAssignment key = keyAssignment(entry.getValue());
            String slot = key.user() + " " + key.environment();
            KeyAssignment other = keyFor.putIfAbsent(slot, key);
            if (other != null) {
                throw new InvalidStreamsException("streams " + other.streams().getFirst().id() + " and "
                        + key.streams().getFirst().id() + " give one user two " + name(key.environment())
                        + " keys — one demo key and one live key a user (D41)");
            }
            byKey.put(key.key(), key);
        }
        return new StreamCatalog(byKey);
    }

    /** Every key the streams name, each with what it streams, in the order first named — the launcher's work list
     * (E10-T5): one collector a key. */
    public List<KeyAssignment> keys() {
        return List.copyOf(byKey.values());
    }

    /** What this key streams; a key no stream names is refused — a process for it would stream nothing. */
    public KeyAssignment forKey(String key) {
        KeyAssignment found = byKey.get(key);
        if (found == null) {
            throw new InvalidStreamsException("no stream names the configured key (TRADEBENCH_KEY)");
        }
        return found;
    }

    private static KeyAssignment keyAssignment(List<MarketStream> streams) {
        MarketStream first = streams.getFirst();
        Set<String> markets = new LinkedHashSet<>();
        for (MarketStream stream : streams) {
            if (!stream.user().equals(first.user())) {
                throw new InvalidStreamsException("streams " + first.id() + " and " + stream.id() + " name one key for two users"
                        + " — a key is its owner's alone (D41)");
            }
            if (stream.environment() != first.environment()) {
                throw new InvalidStreamsException("streams " + first.id() + " and " + stream.id()
                        + " name one key for both demo and live — a key belongs to one environment");
            }
            markets.addAll(stream.markets());
        }
        if (markets.size() > MARKETS_A_KEY) {
            throw new InvalidStreamsException("the key of streams " + streams.stream().map(s -> String.valueOf(s.id())).toList()
                    + " would stream " + markets.size() + " markets — at most "
                    + MARKETS_A_KEY + " (IG's 40 subscriptions a connection, two a market)");
        }
        return new KeyAssignment(first.key(), first.user(), first.environment(), List.copyOf(markets), List.copyOf(streams));
    }

    private static MarketStream checked(UncheckedMarketStream d) {
        String which = d.id() == null ? "a stream without an id" : "stream " + d.id();
        long id = positive(d.id(), which, "id");
        long version = positive(d.version(), which, "version");
        String user = present(d.user(), which, "user");
        BrokerEnvironment environment = environment(d.environment(), which);
        String key = present(d.key(), which, "key");
        if (!KEY_NAME.matcher(key).matches()) {
            throw new InvalidStreamsException(which + "'s key is not a plain name — letters, digits, '.', '_' and '-', starting"
                    + " with a letter or digit, at most 64 (it names the key's file, its collector and its telemetry)");
        }
        List<String> markets = d.markets();
        if (markets == null || markets.isEmpty()) {
            throw new InvalidStreamsException(which + " names no market");
        }
        Set<String> seen = new HashSet<>();
        for (String market : markets) {
            if (market == null || market.isBlank()) {
                throw new InvalidStreamsException(which + " names a blank market");
            }
            if (!seen.add(market)) {
                throw new InvalidStreamsException(which + " names " + market + " twice");
            }
        }
        return new MarketStream(id, version, user, environment, key, List.copyOf(markets), Boolean.TRUE.equals(d.isPublic()));
    }

    private static long positive(@Nullable Long value, String which, String field) {
        if (value == null || value < 1) {
            throw new InvalidStreamsException(which + " needs a positive " + field);
        }
        return value;
    }

    private static String present(@Nullable String value, String which, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidStreamsException(which + " names no " + field);
        }
        return value;
    }

    private static BrokerEnvironment environment(@Nullable String value, String which) {
        if ("demo".equals(value)) {
            return BrokerEnvironment.DEMO;
        }
        if ("live".equals(value)) {
            return BrokerEnvironment.LIVE;
        }
        throw new InvalidStreamsException(which + (value == null ? " names no environment" : " names environment '" + value
                + "'") + " — it must be demo or live (D41)");
    }

    private static String name(BrokerEnvironment environment) {
        return environment == BrokerEnvironment.DEMO ? "demo" : "live";
    }
}
