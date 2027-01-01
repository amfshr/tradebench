package dev.amfshr.tradebench.marketdata.launcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** What a child is given: the launcher's environment less its credentials, and the key's own resource attributes. */
class ChildEnvironmentTest {

    private static final String KEY = "platform-demo";
    private static final Map<String, String> CREDENTIALS = Map.of("IG_DEMO_API_KEY", "synthetic-demo-api");

    private static Map<String, String> childEnv(Map<String, String> launcherEnv) {
        return new ChildEnvironment(launcherEnv, "box-01", 4242L, "512m").childEnv(KEY, CREDENTIALS);
    }

    private static String attributes(String launcherAttributes) {
        return childEnv(Map.of("OTEL_RESOURCE_ATTRIBUTES", launcherAttributes)).get("OTEL_RESOURCE_ATTRIBUTES");
    }

    @Test
    void noLauncherAttributesGiveTheChildNone() {
        assertFalse(childEnv(Map.of("TRADEBENCH_DB_URL", "jdbc:postgresql://db.example:5432/synthetic"))
                .containsKey("OTEL_RESOURCE_ATTRIBUTES"), "the agent's own defaults stand: nothing invented");
    }

    @Test
    void blankEntriesAreDropped() {
        assertEquals("service.instance.id=box-01-platform-demo,tradebench.key=platform-demo,deployment.environment=production,"
                + "region=eu", attributes("deployment.environment=production, ,,  region=eu "),
                "a blank entry or a padded one never reaches the child as an empty attribute");
    }

    @Test
    void staleInstanceAndKeyAreReplaced() {
        assertEquals("service.instance.id=box-01-platform-demo,tradebench.key=platform-demo,deployment.environment=production",
                attributes(" tradebench.key=a-stale-key,deployment.environment=production, service.instance.id=box-01"),
                "the launcher's own instance and key, padded or not, never reach the child beside its own");
    }

    @Test
    void theInstanceComesFirst() {
        assertEquals("service.instance.id=box-01-platform-demo,tradebench.key=platform-demo,a=1,b=2", attributes("a=1,b=2"),
                "the child's instance, then its key, then the box's others in their order");
    }

    @Test
    void everyIgEntryIsStripped() {
        Map<String, String> env = childEnv(Map.of("IG_LIVE_API_KEY", "a-stray-credential", "IG_", "a-bare-prefix",
                "TRADEBENCH_IG_NOTE", "a-setting"));

        assertFalse(env.containsKey("IG_LIVE_API_KEY"), "a credential in the launcher's environment never reaches a child");
        assertFalse(env.containsKey("IG_"), "the prefix alone is a credential's");
        assertEquals("a-setting", env.get("TRADEBENCH_IG_NOTE"), "only a name that starts IG_ is a credential");
        assertEquals("synthetic-demo-api", env.get("IG_DEMO_API_KEY"), "its own key's file, added after the strip");
    }
}
