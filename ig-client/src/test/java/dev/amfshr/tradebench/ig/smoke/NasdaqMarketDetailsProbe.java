package dev.amfshr.tradebench.ig.smoke;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.amfshr.tradebench.ig.IgCredentials;
import dev.amfshr.tradebench.ig.IgEnvironment;
import dev.amfshr.tradebench.ig.http.HttpCall;
import dev.amfshr.tradebench.ig.http.HttpResult;
import dev.amfshr.tradebench.ig.http.JdkHttpTransport;
import dev.amfshr.tradebench.ig.rest.RequestPacer;
import dev.amfshr.tradebench.ig.session.IgSession;
import dev.amfshr.tradebench.ig.session.IgSessionManager;
import dev.amfshr.tradebench.ig.session.LoginRateGate;
import dev.amfshr.tradebench.ig.time.Sleeper;

/**
 * E10-T2: before NASDAQ streams beside the DAX, read it off IG demo — that the epic exists there, its opening hours
 * (null for the DAX, 2026-10-16), its status and dealing rules, and that its minute history answers (the heal's
 * source). One login, the market's details, and the last five minute candles (five points of the week's 10,000). The
 * raw bodies land in build/wire-capture/ (gitignored; market data only). Gated like the smoke: IG_SMOKE=1 and
 * IG_DEMO_* set — scripts/ig-demo-probe.sh NasdaqMarketDetailsProbe. Run 2026-12-13 (a Sunday, before the open):
 * 200, "US Tech 100", INDICES, USD, streaming prices available; {@code openingHours} null, as the DAX's; status
 * EDITS_ONLY; the minute history answered, its last candle Friday 2026-12-11 22:00Z (volume 0) — the US close.
 */
@Tag("ig-demo")
class NasdaqMarketDetailsProbe {

    private static final String EPIC = "IX.D.NASDAQ.CASH.IP";

    @Test
    @EnabledIfEnvironmentVariable(named = "IG_SMOKE", matches = "1")
    void capturesNasdaqsDetailsAndRecentHistory() throws Exception {
        IgCredentials credentials = IgCredentials.fromEnv(System.getenv(), IgEnvironment.DEMO);
        JdkHttpTransport http = new JdkHttpTransport();
        RequestPacer pacer = new RequestPacer(RequestPacer.CONSERVATIVE_START, System::nanoTime, Sleeper.SYSTEM);
        IgSession session = new IgSessionManager(http, IgEnvironment.DEMO, credentials, pacer,
                new LoginRateGate(System::nanoTime, Sleeper.SYSTEM)).current();
        Path out = Path.of("build/wire-capture");
        Files.createDirectories(out);
        ObjectMapper mapper = new ObjectMapper();

        HttpResult market = get(http, credentials, session, pacer, "/markets/" + EPIC, 3);
        Files.writeString(out.resolve("market-details-nasdaq.json"), market.body());
        System.out.println("[probe] GET /markets/" + EPIC + ": " + market.status());
        assertEquals(200, market.status(), "GET /markets");
        JsonNode details = mapper.readTree(market.body());
        JsonNode instrument = details.path("instrument");
        System.out.println("[probe] name=" + instrument.path("name").asText() + " type=" + instrument.path("type").asText()
                + " currency=" + instrument.path("currencies").path(0).path("code").asText()
                + " streamingPricesAvailable=" + instrument.path("streamingPricesAvailable").asText());
        System.out.println("[probe] openingHours=" + instrument.path("openingHours"));
        System.out.println("[probe] marketStatus=" + details.path("snapshot").path("marketStatus").asText()
                + " bid=" + details.path("snapshot").path("bid").asText() + " offer=" + details.path("snapshot").path("offer").asText()
                + " updateTime=" + details.path("snapshot").path("updateTime").asText());
        System.out.println("[probe] dealingRules=" + details.path("dealingRules"));

        HttpResult prices = get(http, credentials, session, pacer, "/prices/" + EPIC + "?resolution=MINUTE&max=5&pageSize=5", 3);
        Files.writeString(out.resolve("prices-recent-nasdaq.json"), prices.body());
        System.out.println("[probe] GET /prices/" + EPIC + " (last 5 minutes): " + prices.status());
        assertEquals(200, prices.status(), "GET /prices");
        for (JsonNode candle : mapper.readTree(prices.body()).path("prices")) {
            System.out.println("[probe]   " + candle.path("snapshotTimeUTC").asText() + " bid close "
                    + candle.path("closePrice").path("bid").asText() + " volume " + candle.path("lastTradedVolume").asText());
        }
    }

    private static HttpResult get(JdkHttpTransport http, IgCredentials credentials, IgSession session,
            RequestPacer pacer, String pathAndQuery, int version) throws Exception {
        pacer.acquire();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-IG-API-KEY", credentials.apiKey());
        headers.put("VERSION", String.valueOf(version));
        headers.put("Accept", "application/json; charset=UTF-8");
        headers.put("CST", session.tokens().cst());
        headers.put("X-SECURITY-TOKEN", session.tokens().securityToken());
        return http.exchange(new HttpCall("GET", URI.create(IgEnvironment.DEMO.baseUrl() + pathAndQuery), headers, null));
    }
}
