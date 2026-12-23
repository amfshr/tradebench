package dev.amfshr.tradebench.marketdata.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.LongPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;

import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyHealth;
import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyState;

/** The launcher's health as Grafana reads it (E10-T6, R2), from an in-memory OpenTelemetry SDK. */
class LauncherMetricsTest {

    private static final String DEMO = "platform-demo";
    private static final String LIVE = "platform-live";

    private final Map<String, KeyHealth> health = new LinkedHashMap<>();
    private InMemoryMetricReader reader;

    @BeforeEach
    void setUp() {
        reader = InMemoryMetricReader.create();
        new LauncherMetrics(SdkMeterProvider.builder().registerMetricReader(reader).build().get("test"), () -> Map.copyOf(health));
    }

    /** "key state" → value, for one metric. */
    private Map<String, Long> read(String name) {
        Map<String, Long> points = new TreeMap<>();
        for (MetricData m : reader.collectAllMetrics()) {
            if (m.getName().equals(name)) {
                for (var p : m.getData().getPoints()) {
                    String state = p.getAttributes().get(AttributeKey.stringKey("state"));
                    points.put(p.getAttributes().get(AttributeKey.stringKey("key")) + (state == null ? "" : " " + state),
                            ((LongPointData) p).getValue());
                }
            }
        }
        return points;
    }

    @Test
    void eachKeyReportsEveryStateOneOfThemOne() {
        health.put(DEMO, new KeyHealth(KeyState.BACKING_OFF, 3));
        health.put(LIVE, new KeyHealth(KeyState.PARKED, 0));

        Map<String, Long> children = read(LauncherMetrics.CHILDREN);

        // anchored on the nod's six states, not on the enum: a state renamed or dropped breaks the overview's queries
        Set<String> states = Set.of("running", "backing_off", "parked", "refused", "stopped", "stopping");
        Map<String, Long> expected = new TreeMap<>();
        for (String state : states) {
            expected.put(DEMO + " " + state, state.equals("backing_off") ? 1L : 0L);
            expected.put(LIVE + " " + state, state.equals("parked") ? 1L : 0L);
        }
        assertEquals(expected, children, "every state's series from the key's first export (B29), exactly one at 1");
        assertEquals(Map.of(DEMO, 3L, LIVE, 0L), read(LauncherMetrics.RESTARTS), "each key's own restarts, a new key's at 0");
    }

    @Test
    void aKeyTheLauncherNoLongerKnowsIsNotReported() {
        health.put(DEMO, new KeyHealth(KeyState.RUNNING, 1));
        health.put(LIVE, new KeyHealth(KeyState.RUNNING, 0));
        read(LauncherMetrics.CHILDREN);

        health.remove(LIVE);

        assertEquals(Set.of(DEMO), read(LauncherMetrics.CHILDREN).keySet().stream().map(k -> k.split(" ")[0])
                .collect(Collectors.toSet()), "its series end");
        assertEquals(Map.of(DEMO, 1L), read(LauncherMetrics.RESTARTS));
    }

    @Test
    void theMetricNamesAreTheDashboardsContract() {
        health.put(DEMO, new KeyHealth(KeyState.RUNNING, 0));
        Set<String> contract = new TreeSet<>();
        reader.collectAllMetrics().forEach(m -> contract.add(m.getName() + " " + m.getUnit() + " " + m.getType()));

        // anchored on the nod (R2): Prometheus reads tradebench_launcher_children and tradebench_launcher_restarts_total
        assertEquals(new TreeSet<>(Set.of("tradebench.launcher.children {child} LONG_GAUGE",
                "tradebench.launcher.restarts {restart} LONG_SUM")), contract);
        assertTrue(reader.collectAllMetrics().stream().filter(m -> m.getName().equals(LauncherMetrics.RESTARTS)).findFirst()
                .orElseThrow().getLongSumData().isMonotonic(), "a counter: Prometheus adds _total only to a monotonic sum");
    }
}
