package dev.amfshr.tradebench.marketdata.metrics;

import static io.opentelemetry.api.common.AttributeKey.stringKey;

import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;

import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyHealth;
import dev.amfshr.tradebench.marketdata.launcher.Launcher.KeyState;

/**
 * The launcher's health (E10-T6, R2), read at export from {@link dev.amfshr.tradebench.marketdata.launcher.Launcher#health}:
 * for each key it knows, a gauge per state — 1 for where the key stands, 0 for every other, so each state's series exists
 * from the key's first export (B29) — and its child's restarts after a crash. A key the launcher no longer knows is not
 * reported, so its series end. Its names are a contract with {@code deploy/grafana/}, as {@link CollectorMetrics}' are.
 */
public final class LauncherMetrics {

    public static final String CHILDREN = "tradebench.launcher.children";
    public static final String RESTARTS = "tradebench.launcher.restarts";
    public static final AttributeKey<String> STATE = stringKey("state");

    public LauncherMetrics(Meter meter, Supplier<Map<String, KeyHealth>> health) {
        meter.gaugeBuilder(CHILDREN).ofLongs().setUnit("{child}")
                .setDescription("Each key's child, by state: 1 for the state it is in, 0 for the others").buildWithCallback(m ->
                        health.get().forEach((key, now) -> {
                            for (KeyState state : KeyState.values()) {
                                m.record(state == now.state() ? 1 : 0, Attributes.of(CollectorMetrics.KEY, key, STATE,
                                        state.name().toLowerCase(Locale.ROOT)));
                            }
                        }));
        meter.counterBuilder(RESTARTS).setUnit("{restart}")
                .setDescription("Each key's child restarted after a crash, once its back-off was due").buildWithCallback(m ->
                        health.get().forEach((key, now) -> m.record(now.restarts(), Attributes.of(CollectorMetrics.KEY, key))));
    }
}
