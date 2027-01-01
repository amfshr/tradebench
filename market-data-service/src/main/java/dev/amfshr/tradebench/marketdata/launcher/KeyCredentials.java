package dev.amfshr.tradebench.marketdata.launcher;

import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import dev.amfshr.tradebench.marketdata.events.LogLine;

/**
 * Each key's credentials from its env file, and the keys refused for want of a readable one. A refusal is said once, and
 * again only when its reason changes. Not thread-safe: used only under the launcher's lock.
 */
final class KeyCredentials {

    private final KeyFiles keys;
    private final Consumer<String> log;
    private final Map<String, String> refusedKeys = new HashMap<>(); // a key → the refusal last said for it

    KeyCredentials(KeyFiles keys, Consumer<String> log) {
        this.keys = keys;
        this.log = log;
    }

    /** The key's entries, its refusal cleared; empty, the key refused, if its file is missing or unreadable. */
    Optional<Map<String, String>> of(String key) {
        String refusal;
        try {
            Optional<Map<String, String>> found = keys.of(key);
            if (found.isPresent()) {
                refusedKeys.remove(key);
                return found;
            }
            refusal = key + " has no env file in the keys folder";
        } catch (UncheckedIOException unreadable) {
            refusal = key + "'s env file cannot be read — the keys folder and its files are the image user's (uid 10001),"
                    + " 0700 and 0600";
        }
        if (!refusal.equals(refusedKeys.put(key, refusal))) {
            log.accept(LogLine.error("launcher: " + refusal + " — refused; the other keys run"));
        }
        return Optional.empty();
    }

    boolean isRefused(String key) {
        return refusedKeys.containsKey(key);
    }

    /** The keys refused now, a read-only view. */
    Set<String> refused() {
        return Collections.unmodifiableSet(refusedKeys.keySet());
    }

    /** Forgets the refusal of every key not in {@code wanted}. */
    void retainOnly(Set<String> wanted) {
        refusedKeys.keySet().retainAll(wanted);
    }
}
