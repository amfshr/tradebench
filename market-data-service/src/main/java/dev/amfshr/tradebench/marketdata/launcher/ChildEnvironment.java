package dev.amfshr.tradebench.marketdata.launcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What every child is given, built from the launcher's own environment; immutable. */
final class ChildEnvironment {

    /** The resource attribute naming a child's key on everything it exports — Loki's {@code tradebench_key} (E10-T6); a
     * key's name is plain (letters, digits, {@code . _ -}), so it needs no escaping in {@code OTEL_RESOURCE_ATTRIBUTES}. */
    static final String KEY_ATTRIBUTE = "tradebench.key";

    /** The launcher's own settings — read by it, never handed to a child. */
    static final List<String> LAUNCHER_ONLY = List.of("TRADEBENCH_KEYS_DIR", "TRADEBENCH_CHILD_HEAP",
            "TRADEBENCH_CHILD_COMMAND", "TRADEBENCH_PING_URL");

    private final Map<String, String> launcherEnv;
    private final String boxInstance;
    private final long launcherPid;
    private final String childHeap;

    ChildEnvironment(Map<String, String> launcherEnv, String boxInstance, long launcherPid, String childHeap) {
        this.launcherEnv = Map.copyOf(launcherEnv);
        this.boxInstance = boxInstance;
        this.launcherPid = launcherPid;
        this.childHeap = childHeap;
    }

    /** What a child is given: the launcher's environment less every credential and the launcher's own settings, then its
     * key's env file, its key, its instance, the launcher's pid (its tie to the launcher, R3) and its heap (R4–R6). */
    Map<String, String> childEnv(String key, Map<String, String> credentials) {
        Map<String, String> env = new LinkedHashMap<>(launcherEnv);
        env.keySet().removeIf(name -> name.startsWith("IG_") || LAUNCHER_ONLY.contains(name));
        env.putAll(credentials);
        String instance = instanceOf(key);
        env.put("TRADEBENCH_KEY", key);
        env.put("TRADEBENCH_INSTANCE", instance);
        env.put("TRADEBENCH_LAUNCHER_PID", Long.toString(launcherPid));
        env.put("JAVA_OPTS", "-Xmx" + childHeap);
        String attributes = env.get("OTEL_RESOURCE_ATTRIBUTES");
        if (attributes != null) { // its own instance and key — its log lines filtered by key (E10-T6) — the box's others kept
            StringBuilder own = new StringBuilder("service.instance.id=" + instance + "," + KEY_ATTRIBUTE + "=" + key);
            for (String attribute : attributes.split(",")) {
                if (!attribute.isBlank() && !attribute.strip().startsWith("service.instance.id=")
                        && !attribute.strip().startsWith(KEY_ATTRIBUTE + "=")) {
                    own.append(',').append(attribute.strip());
                }
            }
            env.put("OTEL_RESOURCE_ATTRIBUTES", own.toString());
        }
        return env;
    }

    String instanceOf(String key) {
        return boxInstance + "-" + key;
    }
}
