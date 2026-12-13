package dev.amfshr.tradebench.ig.rest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.amfshr.tradebench.ig.IgCredentials;
import dev.amfshr.tradebench.ig.IgEnvironment;
import dev.amfshr.tradebench.ig.error.IgRetryableException;
import dev.amfshr.tradebench.ig.error.IgFatalConfigException;
import dev.amfshr.tradebench.ig.http.HttpCall;
import dev.amfshr.tradebench.ig.session.IgSession;
import dev.amfshr.tradebench.ig.session.IgTokens;
import dev.amfshr.tradebench.ig.testutil.FakeTime;
import dev.amfshr.tradebench.ig.testutil.FakeTransport;
import dev.amfshr.tradebench.ig.testutil.Wire;

/** Golden-fixture contract tests: pinned wire bytes in, exact typed values out. */
class IgRestClientTest {

    private static final String DAX_EPIC = "IX.D.DAX.DAILY.IP";

    private FakeTransport transport;
    private IgRestClient client;
    private IgSession session;

    @BeforeEach
    void setUp() {
        transport = new FakeTransport();
        FakeTime time = new FakeTime();
        client = new IgRestClient(transport, IgEnvironment.DEMO,
                new IgCredentials("demo-trader", "pw", "placeholder-key", "AB12CE"),
                new RequestPacer(30, time.clock(), time.sleeper()));
        session = new IgSession(new IgTokens("cstA", "xstA"), "AB12CE",
                "https://demo-apd.marketdatasystems.com", List.of());
    }

    @Test
    void marketDetailsParsesIdentityStatusAndDealingRulesExactly() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("market-details-dax.json")));

        MarketDetails details = client.marketDetails(session, DAX_EPIC);

        assertEquals(DAX_EPIC, details.epic());
        assertEquals("Germany 40", details.instrumentName());
        assertEquals("TRADEABLE", details.marketStatus());
        assertTrue(details.streamingPricesAvailable());
        // The load-bearing, drifting rule (§5.2) — with its unit, because units change env↔env.
        assertEquals(new DealingRule("POINTS", new BigDecimal("8.0")),
                details.dealingRules().get("minNormalStopOrLimitDistance"));
        assertEquals(new DealingRule("PERCENTAGE", new BigDecimal("2.0")),
                details.dealingRules().get("minControlledRiskStopDistance"));
        assertEquals(new DealingRule("POINTS", new BigDecimal("0.04")),
                details.dealingRules().get("minDealSize"));
        assertEquals(6, details.dealingRules().size(),
                "the six {unit,value} rules; string preferences are separate fields");
        assertEquals("AVAILABLE_DEFAULT_OFF", details.marketOrderPreference());
        assertEquals("AVAILABLE", details.trailingStopsPreference());
    }

    @Test
    void marketDetailsRequestCarriesV3AndSessionTokens() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("market-details-dax.json")));

        client.marketDetails(session, DAX_EPIC);

        HttpCall call = transport.calls.get(0);
        assertEquals("GET", call.method());
        assertEquals("https://demo-api.ig.com/gateway/deal/markets/" + DAX_EPIC,
                call.uri().toString());
        assertEquals("3", call.headers().get("VERSION"));
        assertEquals("cstA", call.headers().get("CST"));
        assertEquals("xstA", call.headers().get("X-SECURITY-TOKEN"));
        assertEquals("placeholder-key", call.headers().get("X-IG-API-KEY"));
    }

    @Test
    void recentPricesParsesCandlesKeyedOnSnapshotTimeUtc() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("prices-minute.json")));

        PriceHistory history = client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 3);

        assertEquals(3, history.candles().size());
        PriceCandle first = history.candles().get(0);
        // 15:57 London in the fixture's snapshotTime; the UTC field is authoritative (§4.2).
        assertEquals(Instant.parse("2026-09-25T14:57:00Z"), first.snapshotTimeUtc());
        assertEquals(new BigDecimal("24510.5"), first.open().bid());
        assertEquals(new BigDecimal("24511.7"), first.open().ask());
        assertNull(first.open().lastTraded());
        assertEquals(new BigDecimal("24514.8"), first.high().bid());
        assertEquals(new BigDecimal("24508.3"), first.low().bid());
        assertEquals(new BigDecimal("24512.0"), first.close().bid());
        assertEquals(321L, first.lastTradedVolume());
        assertEquals(Instant.parse("2026-09-25T14:59:00Z"),
                history.candles().get(2).snapshotTimeUtc());
    }

    @Test
    void recentPricesParsesTheAllowanceBudget() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("prices-minute.json")));

        PriceHistory history = client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 3);

        assertEquals(new Allowance(9970, 10000, 518400), history.allowance());
    }

    @Test
    void recentPricesRequestsLastNWithoutDates() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("prices-minute.json")));

        client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 3);

        // Date-free by design: from/to timezone semantics are unverified (§4.2).
        assertEquals("https://demo-api.ig.com/gateway/deal/prices/" + DAX_EPIC
                        + "?resolution=MINUTE&max=3&pageSize=3",
                transport.calls.get(0).uri().toString());
    }

    @Test
    void candleWithoutUtcFieldFailsLoudInsteadOfGuessing() {
        // snapshotTime is account-timezone; keying a bar on it as UTC silently mislabels the
        // data spine — §4.2's trap. The client must refuse, never guess (P9).
        String body = """
                {"prices":[{"snapshotTime":"2026/09/25 15:57:00",
                  "openPrice":{"bid":1.0,"ask":2.0},"closePrice":{"bid":1.0,"ask":2.0},
                  "highPrice":{"bid":1.0,"ask":2.0},"lowPrice":{"bid":1.0,"ask":2.0},
                  "lastTradedVolume":1}],
                 "metadata":{"allowance":{"remainingAllowance":1,"totalAllowance":2,
                  "allowanceExpiry":3}}}""";
        transport.enqueue(FakeTransport.json(200, body));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 1));

        assertTrue(thrown.getMessage().contains("snapshotTimeUTC"),
                "the refusal must name the missing field, got: " + thrown.getMessage());
    }

    @Test
    void pricePointMissingBidOrAskFailsLoud() {
        // bid/ask are the candle's substance; a point without them is refused, never
        // nulled through (consistent with the no-guessing ruling — heal classifies failed).
        String body = """
                {"prices":[{"snapshotTimeUTC":"2026-09-25T14:57:00",
                  "openPrice":{"bid":1.0},"closePrice":{"bid":1.0,"ask":2.0},
                  "highPrice":{"bid":1.0,"ask":2.0},"lowPrice":{"bid":1.0,"ask":2.0},
                  "lastTradedVolume":1}],
                 "metadata":{"allowance":{"remainingAllowance":1,"totalAllowance":2,
                  "allowanceExpiry":3}}}""";
        transport.enqueue(FakeTransport.json(200, body));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 1));

        assertTrue(thrown.getMessage().contains("'ask'"),
                "the refusal must name the missing field, got: " + thrown.getMessage());
    }

    @Test
    void aCandleWithEveryPriceNullIsReportedEmptyBesideTheOthers() throws Exception {
        // captured 2026-11-26 (US Thanksgiving): 21:03Z came with all eight bids and asks null and a volume of 8;
        // the heal failed on it four nights running (B31). It is IG's empty minute, not a refusal of the page
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-prices-empty-candle.json")));

        PriceHistory history = client.minuteCandlesBetween(onUtc(), DAX_EPIC,
                Instant.parse("2026-11-26T20:59:00Z"), Instant.parse("2026-11-26T21:16:00Z"));

        assertEquals(List.of(new EmptyCandle(Instant.parse("2026-11-26T21:03:00Z"), 8L)), history.empty());
        assertEquals(List.of(Instant.parse("2026-11-26T20:59:00Z"), Instant.parse("2026-11-26T21:00:00Z"),
                Instant.parse("2026-11-26T21:04:00Z"), Instant.parse("2026-11-26T21:16:00Z")),
                history.candles().stream().map(PriceCandle::snapshotTimeUtc).toList(), "the four priced candles, in order");
        assertEquals(new BigDecimal("25219.8"), history.candles().get(2).open().bid());
        assertEquals(new Allowance(8699, 10000, 362798), history.allowance(), "the captured budget after the call");
    }

    @Test
    void anEmptyCandleOutsideTheAskedWindowStillFailsLoud() {
        // the window check reads every served stamp, the empty minute's too: the captured 21:00 and 21:03 alone,
        // asked 21:00–21:02Z — only the empty candle lies outside, and a wrong offset looks just like it
        String body = """
                {"prices":[{"snapshotTime":"2026/11/26 21:00:00","snapshotTimeUTC":"2026-11-26T21:00:00",
                  "openPrice":{"bid":25219.3,"ask":25227.0,"lastTraded":null},"closePrice":{"bid":25219.3,"ask":25227.0,"lastTraded":null},
                  "highPrice":{"bid":25219.3,"ask":25227.0,"lastTraded":null},"lowPrice":{"bid":25219.3,"ask":25227.0,"lastTraded":null},
                  "lastTradedVolume":1},
                 {"snapshotTime":"2026/11/26 21:03:00","snapshotTimeUTC":"2026-11-26T21:03:00",
                  "openPrice":{"bid":null,"ask":null,"lastTraded":null},"closePrice":{"bid":null,"ask":null,"lastTraded":null},
                  "highPrice":{"bid":null,"ask":null,"lastTraded":null},"lowPrice":{"bid":null,"ask":null,"lastTraded":null},
                  "lastTradedVolume":8}],
                 "metadata":{"allowance":{"remainingAllowance":1,"totalAllowance":2,"allowanceExpiry":3},
                  "pageData":{"pageSize":3,"pageNumber":1,"totalPages":1}}}""";
        transport.enqueue(FakeTransport.json(200, body));

        AccountZoneMismatch thrown = assertThrows(AccountZoneMismatch.class, () -> client.minuteCandlesBetween(onUtc(),
                DAX_EPIC, Instant.parse("2026-11-26T21:00:00Z"), Instant.parse("2026-11-26T21:02:00Z")));
        assertTrue(thrown.getMessage().contains("2026-11-26T21:03:00Z"), thrown.getMessage());
    }

    @Test
    void aPageOfOnlyAnEmptyCandleIsStillCheckedForTheOffsetIgServedAt() {
        // IG at +1h answering a request sent at +0: the empty minute's stamps say so, though 21:03Z lies inside the
        // asked window — unchecked, the wrong minute would close tickless_at_source
        String body = """
                {"prices":[{"snapshotTime":"2026/11/26 22:03:00","snapshotTimeUTC":"2026-11-26T21:03:00",
                  "openPrice":{"bid":null,"ask":null,"lastTraded":null},"closePrice":{"bid":null,"ask":null,"lastTraded":null},
                  "highPrice":{"bid":null,"ask":null,"lastTraded":null},"lowPrice":{"bid":null,"ask":null,"lastTraded":null},
                  "lastTradedVolume":8}],
                 "metadata":{"allowance":{"remainingAllowance":1,"totalAllowance":2,"allowanceExpiry":3},
                  "pageData":{"pageSize":6,"pageNumber":1,"totalPages":1}}}""";
        transport.enqueue(FakeTransport.json(200, body));

        AccountZoneMismatch thrown = assertThrows(AccountZoneMismatch.class, () -> client.minuteCandlesBetween(onUtc(),
                DAX_EPIC, Instant.parse("2026-11-26T21:00:00Z"), Instant.parse("2026-11-26T21:05:00Z")));
        assertEquals(Duration.ofHours(1), thrown.observedOffset());
    }

    @Test
    void aCandleMissingOnlySomeOfItsPricesIsStillRefused() {
        // only the captured shape is IG's empty minute: one side gone on every point is a guess we never made
        String body = """
                {"prices":[{"snapshotTimeUTC":"2026-09-25T14:57:00",
                  "openPrice":{"bid":null,"ask":2.0},"closePrice":{"bid":null,"ask":2.0},
                  "highPrice":{"bid":null,"ask":2.0},"lowPrice":{"bid":null,"ask":2.0},
                  "lastTradedVolume":1}],
                 "metadata":{"allowance":{"remainingAllowance":1,"totalAllowance":2,
                  "allowanceExpiry":3}}}""";
        transport.enqueue(FakeTransport.json(200, body));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 1));

        assertTrue(thrown.getMessage().contains("'bid'"), thrown.getMessage());
    }

    @Test
    void aCandleWithAnyOnePriceLeftIsStillRefused() {
        // seven of eight null is not empty: whichever single price is left — every point, either side — keeps it a
        // refusal (the rule's boundary)
        for (String point : List.of("openPrice", "highPrice", "lowPrice", "closePrice")) {
            for (String side : List.of("bid", "ask")) {
                StringBuilder candle = new StringBuilder("{\"snapshotTimeUTC\":\"2026-09-25T14:57:00\",\"lastTradedVolume\":1");
                for (String p : List.of("openPrice", "highPrice", "lowPrice", "closePrice")) {
                    candle.append(",\"").append(p).append("\":{\"bid\":").append(p.equals(point) && side.equals("bid") ? "1.0" : "null")
                            .append(",\"ask\":").append(p.equals(point) && side.equals("ask") ? "2.0" : "null").append('}');
                }
                transport.enqueue(FakeTransport.json(200, "{\"prices\":[" + candle + "}],\"metadata\":{\"allowance\":"
                        + "{\"remainingAllowance\":1,\"totalAllowance\":2,\"allowanceExpiry\":3}}}"));

                assertThrows(IllegalStateException.class, () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 1),
                        point + "." + side + " alone");
            }
        }
    }

    @Test
    void pagedPricesResponseFailsLoudInsteadOfTruncating() {
        // trading-ig field data: the endpoint genuinely pages; a truncated window reported
        // as success is the exact silent corruption the client exists to prevent.
        String body = Wire.fixture("prices-minute.json")
                .replace("\"totalPages\": 1", "\"totalPages\": 3");
        transport.enqueue(FakeTransport.json(200, body));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 3));

        assertTrue(thrown.getMessage().contains("totalPages=3"),
                "the refusal must name the paging, got: " + thrown.getMessage());
    }

    @Test
    void allowanceExhaustionIsRetryableWithTheCodePreserved() {
        transport.enqueue(FakeTransport.json(403,
                "{\"errorCode\":\"error.public-api.exceeded-account-historical-data-allowance\"}"));

        IgRetryableException thrown = assertThrows(IgRetryableException.class,
                () -> client.recentPrices(session, DAX_EPIC, Resolution.MINUTE, 3));

        assertEquals("error.public-api.exceeded-account-historical-data-allowance",
                thrown.errorCode());
        assertEquals(403, thrown.httpStatus());
    }

    @Test
    void applicationAllowanceReturnsOurKeysEntryExactly() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("application-allowance.json")));

        ApplicationAllowance allowance = client.applicationAllowance(session);

        // Ours is the SECOND entry in the fixture — the key match, not position, selects it.
        assertEquals(new ApplicationAllowance("placeholder-key", 10, 60, 100, 10000, 40), allowance);
        assertTrue(transport.calls.get(0).uri().toString().endsWith("/operations/application"));
        assertEquals("1", transport.calls.get(0).headers().get("VERSION"));
    }

    @Test
    void theCapturedApplicationListGivesOurKeysRealBudget() throws Exception {
        // E1-T17 (B28): IG demo's real list, 2026-11-22, names and keys synthetic — ours second, the other DISABLED;
        // demo publishes 30 a minute per account, not the 10 the authored fixture took from trading-ig
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-application.json")));

        assertEquals(new ApplicationAllowance("placeholder-key", 30, 60, 100, 10000, 40), client.applicationAllowance(session));
    }

    @Test
    void applicationAllowanceIsNullWhenOurKeyIsNotListed() throws Exception {
        transport.enqueue(FakeTransport.json(200,
                "[{\"apiKey\":\"other-key\",\"allowanceAccountOverall\":30}]"));

        assertNull(client.applicationAllowance(session), "never a stand-in from another key");
    }

    @Test
    void applicationAllowanceFailureIsClassifiedLikeEveryOtherCall() {
        transport.enqueue(FakeTransport.json(403, "{\"errorCode\":\"error.security.api-key-invalid\"}"));

        assertThrows(IgFatalConfigException.class, () -> client.applicationAllowance(session));
    }

    @Test
    void applicationAllowanceRefusesOurEntryWithoutAUsableOverallFigure() {
        // A missing or renamed field must never be laundered into "0 published" (then 1/min for life).
        transport.enqueue(FakeTransport.json(200,
                "[{\"apiKey\":\"placeholder-key\",\"allowanceApplicationOverall\":60}]"));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.applicationAllowance(session));

        assertTrue(thrown.getMessage().contains("allowanceAccountOverall"));
    }

    @Test
    void applicationAllowanceRefusesOurEntryWithoutAUsableApplicationFigure() {
        // The key's own figure is load-bearing too (min(account, application)) — same refusal.
        transport.enqueue(FakeTransport.json(200,
                "[{\"apiKey\":\"placeholder-key\",\"allowanceAccountOverall\":30}]"));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.applicationAllowance(session));

        assertTrue(thrown.getMessage().contains("allowanceApplicationOverall"));
    }

    @Test
    void applicationAllowanceRefusesAnExplicitZeroButAcceptsOne() throws Exception {
        transport.enqueue(FakeTransport.json(200, "[{\"apiKey\":\"placeholder-key\","
                + "\"allowanceAccountOverall\":0,\"allowanceApplicationOverall\":60}]"));
        assertThrows(IllegalStateException.class, () -> client.applicationAllowance(session),
                "0 is not a budget — it would become 1/min for life");

        transport.enqueue(FakeTransport.json(200, "[{\"apiKey\":\"placeholder-key\","
                + "\"allowanceAccountOverall\":1,\"allowanceApplicationOverall\":60}]"));
        assertEquals(new ApplicationAllowance("placeholder-key", 1, 60, 0, 0, 0),
                client.applicationAllowance(session), "1 is the floor — accepted");
    }

    // --- the dated window (E1-T6), against bytes captured from IG demo on 2026-10-16 ---------

    private IgSession onUtc() {
        return new IgSession(new IgTokens("cstA", "xstA"), "AB12CE", "https://demo-apd.marketdatasystems.com",
                List.of(), Duration.ZERO);
    }

    private IgSession onUtcPlusOne() {
        return new IgSession(new IgTokens("cstA", "xstA"), "AB12CE", "https://demo-apd.marketdatasystems.com",
                List.of(), Duration.ofHours(1));
    }

    @Test
    void aDatedWindowIsSentInTheAccountsZoneAndServedInUtc() throws Exception {
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-prices-dated-window.json")));

        PriceHistory history = client.minuteCandlesBetween(onUtcPlusOne(), DAX_EPIC,
                Instant.parse("2026-10-16T07:00:00Z"), Instant.parse("2026-10-16T07:10:00Z"));

        String uri = transport.calls.getFirst().uri().toString();
        assertTrue(uri.contains("from=2026-10-16T08:00:00&to=2026-10-16T08:10:00"),
                "the UTC window shifted into the account's zone, as IG read it on the wire: " + uri);
        assertTrue(uri.contains("max=11&pageSize=11"), "both ends inclusive: eleven minutes");
        assertEquals(11, history.candles().size());
        assertEquals(Instant.parse("2026-10-16T07:00:00Z"), history.candles().getFirst().snapshotTimeUtc());
        assertEquals(Instant.parse("2026-10-16T07:10:00Z"), history.candles().getLast().snapshotTimeUtc());
        assertEquals(new Allowance(9957, 10000, 588980), history.allowance(), "the captured budget after the call");
    }

    @Test
    void aCandleOutsideTheAskedWindowFailsLoud() throws Exception {
        // the same served bytes, asked for a minute later: 07:00Z is outside 07:01–07:10Z, which is
        // what a wrong offset looks like — fail rather than heal the wrong minutes
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-prices-dated-window.json")));

        AccountZoneMismatch thrown = assertThrows(AccountZoneMismatch.class, () -> client.minuteCandlesBetween(
                onUtcPlusOne(), DAX_EPIC, Instant.parse("2026-10-16T07:01:00Z"), Instant.parse("2026-10-16T07:10:00Z")));
        assertTrue(thrown.getMessage().contains("outside the asked window"));
        assertEquals(Duration.ofHours(1), thrown.observedOffset(), "IG's own word, read off the served candles' stamps");
    }

    @Test
    void aStaleOffsetIsReportedWithTheOffsetIgActuallyUsed() throws Exception {
        // a session that logged in thinking UTC+0 asks for 07:00–07:10Z as 07:00 local; IG, at UTC+1,
        // serves 06:00–06:10Z — read off the served candles, the offset IG used is +1h, not the +0 sent
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-prices-dated-window.json")));
        IgSession staleAtUtc = new IgSession(new IgTokens("cstA", "xstA"), "AB12CE",
                "https://demo-apd.marketdatasystems.com", List.of(), Duration.ZERO);

        AccountZoneMismatch thrown = assertThrows(AccountZoneMismatch.class, () -> client.minuteCandlesBetween(
                staleAtUtc, DAX_EPIC, Instant.parse("2026-10-16T08:00:00Z"), Instant.parse("2026-10-16T08:10:00Z")));

        assertEquals(Duration.ofHours(1), thrown.observedOffset());
    }

    @Test
    void aWrongOffsetIsCaughtEvenWhenEveryServedCandleFallsInsideTheWindow() throws Exception {
        // asked 06:00–07:30Z at +0: IG, at +1, serves 05:00–06:30Z's minutes — but this fixture's candles
        // (07:00–07:10Z) all fall inside the asked window, which the window check alone cannot see
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-prices-dated-window.json")));
        IgSession staleAtUtc = new IgSession(new IgTokens("cstA", "xstA"), "AB12CE",
                "https://demo-apd.marketdatasystems.com", List.of(), Duration.ZERO);

        AccountZoneMismatch thrown = assertThrows(AccountZoneMismatch.class, () -> client.minuteCandlesBetween(
                staleAtUtc, DAX_EPIC, Instant.parse("2026-10-16T06:00:00Z"), Instant.parse("2026-10-16T07:30:00Z")));

        assertEquals(Duration.ofHours(1), thrown.observedOffset());
    }

    @Test
    void aSessionWithoutTheAccountsOffsetRefusesADatedRequest() {
        assertThrows(IllegalStateException.class, () -> client.minuteCandlesBetween(session, DAX_EPIC,
                Instant.parse("2026-10-16T07:00:00Z"), Instant.parse("2026-10-16T07:10:00Z")));
        assertTrue(transport.calls.isEmpty(), "refused before anything was sent");
    }

    @Test
    void theCapturedMarketDetailsParse() throws Exception {
        // the real /markets bytes (2026-10-16, a Friday evening): the authored fixture's shape holds
        transport.enqueue(FakeTransport.json(200, Wire.fixture("captured-market-details-dax.json")));

        MarketDetails details = client.marketDetails(session, DAX_EPIC);

        assertEquals(DAX_EPIC, details.epic());
        assertEquals("EDITS_ONLY", details.marketStatus(), "IG's own word for the closed evening");
        assertTrue(details.streamingPricesAvailable());
        assertTrue(details.dealingRules().containsKey("minNormalStopOrLimitDistance"));
    }
}
