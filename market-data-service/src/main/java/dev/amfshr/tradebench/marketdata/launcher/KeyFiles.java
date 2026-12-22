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
 * {@code NAME=value} lines, blank lines and {@code #} comments skipped; a value read as the shell reads it — inside its
 * quotes (a backslash-escaped quote kept in double quotes), else up to a {@code  #} comment — the way G1's own value check
 * reads the same files ({@code scripts/guardrails/env-value-check.py}). Only the launcher reads them, and each child is handed its own key's alone.
 */
public final class KeyFiles {

    private final Path dir;

    public KeyFiles(Path dir) {
        this.dir = dir;
    }

    /** The key's entries; empty if it has no file — a key the launcher refuses, loudly. */
    public Optional<Map<String, String>> of(String key) {
        if (!Files.isDirectory(dir) || !Files.isExecutable(dir)) { // a folder it cannot enter is unreadable, never "no file"
            throw new UncheckedIOException(new IOException("the keys folder cannot be entered"));
        }
        Path file = dir.resolve(key + ".env");
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            Map<String, String> entries = new LinkedHashMap<>();
            for (String line : Files.readAllLines(file)) {
                String trimmed = line.strip();
                if (trimmed.startsWith("export ")) {
                    trimmed = trimmed.substring("export ".length()).strip(); // as G1's check reads it
                }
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

    static String unquoted(String value) {
        if (value.startsWith("#")) {
            return "";
        }
        if (value.startsWith("'") || value.startsWith("\"")) {
            char quote = value.charAt(0);
            StringBuilder out = new StringBuilder();
            for (int i = 1; i < value.length() && value.charAt(i) != quote; i++) {
                if (value.charAt(i) == '\\' && quote == '"' && i + 1 < value.length()) {
                    i++;
                }
                out.append(value.charAt(i));
            }
            return out.toString();
        }
        int comment = value.indexOf(" #");
        int tabComment = value.indexOf("\t#");
        int end = comment < 0 ? tabComment : tabComment < 0 ? comment : Math.min(comment, tabComment);
        return (end < 0 ? value : value.substring(0, end)).strip();
    }
}
