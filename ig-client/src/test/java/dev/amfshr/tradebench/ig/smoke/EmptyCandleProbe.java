package dev.amfshr.tradebench.ig.smoke;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
 * E10-T1 (B31): capture the real wire for the day the heal failed on — 2026-11-26, US Thanksgiving, refused as "price
 * point missing required field 'bid'". One login and one dated read of the whole UTC day (a point a candle served). The
 * raw body lands in build/wire-capture/ (gitignored; market data only); this prints each candle that lacks a price
 * field, so the shape is read off IG, not assumed. Run 2026-12-13: 1,301 candles, one of them — 21:03Z — with all eight
 * bids and asks null and a volume of 8; nothing one-sided (captured-prices-empty-candle.json). Gated like the smoke:
 * IG_SMOKE=1 and IG_DEMO_* set.
 */
@Tag("ig-demo")
class EmptyCandleProbe {

    private static final String EPIC = "IX.D.DAX.DAILY.IP";
    private static final DateTimeFormatter ACCOUNT_LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final LocalDateTime FROM_UTC = LocalDateTime.parse("2026-11-26T00:00:00");

    @Test
    @EnabledIfEnvironmentVariable(named = "IG_SMOKE", matches = "1")
    void capturesThanksgivingsMinuteHistory() throws Exception {
        IgCredentials credentials = IgCredentials.fromEnv(System.getenv(), IgEnvironment.DEMO);
        JdkHttpTransport http = new JdkHttpTransport();
        RequestPacer pacer = new RequestPacer(RequestPacer.CONSERVATIVE_START, System::nanoTime, Sleeper.SYSTEM);
        IgSession session = new IgSessionManager(http, IgEnvironment.DEMO, credentials, pacer,
                new LoginRateGate(System::nanoTime, Sleeper.SYSTEM)).current();
        Duration offset = session.accountUtcOffset();
        if (offset == null) {
            throw new AssertionError("the login carries no timezoneOffset");
        }
        Path out = Path.of("build/wire-capture");
        Files.createDirectories(out);

        // IG reads from/to in the account's zone (captured 2026-10-16), so the UTC day is sent shifted
        LocalDateTime from = FROM_UTC.plus(offset);
        LocalDateTime to = from.plusMinutes(1_439);
        pacer.acquire();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-IG-API-KEY", credentials.apiKey());
        headers.put("VERSION", "3");
        headers.put("Accept", "application/json; charset=UTF-8");
        headers.put("CST", session.tokens().cst());
        headers.put("X-SECURITY-TOKEN", session.tokens().securityToken());
        HttpResult prices = http.exchange(new HttpCall("GET", URI.create(IgEnvironment.DEMO.baseUrl() + "/prices/" + EPIC
                + "?resolution=MINUTE&from=" + from + "&to=" + to + "&max=1440&pageSize=1440"), headers, null));
        Files.writeString(out.resolve("prices-2026-11-26.json"), prices.body());
        System.out.println("[probe] GET /prices 2026-11-26: " + prices.status());
        assertEquals(200, prices.status(), "GET /prices");

        JsonNode candles = new ObjectMapper().readTree(prices.body()).path("prices");
        int partial = 0;
        for (JsonNode candle : candles) {
            StringBuilder missing = new StringBuilder();
            for (String point : new String[] {"openPrice", "highPrice", "lowPrice", "closePrice"}) {
                for (String side : new String[] {"bid", "ask"}) {
                    if (!candle.path(point).hasNonNull(side)) {
                        missing.append(' ').append(point).append('.').append(side);
                    }
                }
            }
            if (!missing.isEmpty()) {
                partial++;
                System.out.println("[probe] " + candle.path("snapshotTimeUTC").asText() + " lacks" + missing);
            }
        }
        System.out.println("[probe] " + candles.size() + " candles, " + partial + " missing a price field");
    }
}
