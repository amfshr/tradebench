package dev.amfshr.tradebench.marketdata.launcher;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Each key's credentials, one env file a key in the keys folder ({@code <dir>/<key>.env}, mounted read-only — E10-T5, R4):
 * {@code NAME=value} lines, a value single- or double-quoted or bare, blank lines and {@code #} comments skipped — the form
 * the env files on the box already take. Only the launcher reads them, and each child is handed its own key's alone.
 */
public final class KeyFiles {

    private final Path dir;

    public KeyFiles(Path dir) {
        this.dir = dir;
    }

    /** The key's entries; empty if it has no file — a key the launcher refuses, loudly. */
    public Optional<Map<String, String>> of(String key) {
        Path file = dir.resolve(key + ".env");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            Map<String, String> entries = new LinkedHashMap<>();
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.strip();
                int equals = trimmed.indexOf('=');
                if (trimmed.isEmpty() || trimmed.startsWith("#") || equals < 1) {
                    continue;
                }
                entries.put(trimmed.substring(0, equals).strip(), unquoted(trimmed.substring(equals + 1).strip()));
            }
            return Optional.of(entries);
        } catch (IOException e) {
            throw new UncheckedIOException("a key's env file could not be read", e); // never its path or values (G1)
        }
    }

    private static String unquoted(String value) {
        if (value.length() >= 2 && (value.startsWith("'") && value.endsWith("'")
                || value.startsWith("\"") && value.endsWith("\""))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}
