package dev.amfshr.tradebench.marketdata.streams;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

import dev.amfshr.tradebench.core.streams.InvalidStreamsException;
import dev.amfshr.tradebench.core.streams.UncheckedMarketStream;

/**
 * The streams file on the box (E10-T3, R1): YAML, a list under {@code streams}, hand-edited until {@code control-service}
 * serves the streams. A field the model does not know is refused — so a credential typed into the file never loads —
 * and so is a field named twice. A refusal names the place and the field, never a value from the file nor the file's
 * path (an {@code .env} value) — G1.
 */
public final class YamlStreamSource implements StreamSource {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS) // a second document after `---` is not ignored
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT); // `id: 2.9` is not stream 2

    private final Path file;

    public YamlStreamSource(Path file) {
        this.file = file;
    }

    @Override
    public List<UncheckedMarketStream> load() {
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            throw new InvalidStreamsException("the streams file (TRADEBENCH_STREAMS_FILE) cannot be read: " + e.getClass().getSimpleName());
        }
        return parse(text);
    }

    static List<UncheckedMarketStream> parse(String text) {
        try {
            // an empty (or comment-only) file is no tree; otherwise read the text itself, so a refusal keeps its place
            @Nullable File parsed = YAML.readTree(text).isMissingNode() ? null : YAML.readValue(text, File.class);
            if (parsed == null || parsed.streams() == null) {
                throw new InvalidStreamsException("the streams file holds no 'streams' list");
            }
            if (parsed.streams().contains(null)) {
                throw new InvalidStreamsException("the streams file holds an empty stream entry");
            }
            return parsed.streams().stream().map(j -> new UncheckedMarketStream(j.id(), j.version(), j.user(), j.environment(), j.key(),
                    j.markets(), j.isPublic())).toList();
        } catch (JsonProcessingException e) {
            // never the parser's own message, nor the exception as a cause: both quote the file, and a value typed
            // where it does not belong may be a secret (the E10-T3 doctrine review) — the place and the field name only
            throw new InvalidStreamsException("the streams file is malformed at " + where(e) + ": " + what(e));
        }
    }

    private static String where(JsonProcessingException e) {
        JsonLocation at = e.getLocation();
        return at == null || at.getLineNr() < 1 ? "an unknown place" : "line " + at.getLineNr() + ", column " + at.getColumnNr();
    }

    private static String what(JsonProcessingException e) {
        if (e instanceof UnrecognizedPropertyException unknown) {
            return "'" + unknown.getPropertyName() + "' is not a stream's field";
        }
        String original = e.getOriginalMessage();
        if (original != null && original.startsWith("Duplicate field '")) {
            return "a field is named twice ('" + original.substring(17, original.indexOf('\'', 17)) + "')";
        }
        if (e instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
            return "'" + path(mapping) + "' holds the wrong kind of value";
        }
        return "not readable as YAML";
    }

    private static String path(JsonMappingException e) {
        StringBuilder path = new StringBuilder();
        for (JsonMappingException.Reference step : e.getPath()) {
            if (step.getFieldName() != null) {
                path.append(path.isEmpty() ? "" : ".").append(step.getFieldName());
            } else {
                path.append('[').append(step.getIndex()).append(']');
            }
        }
        return path.toString();
    }

    private record File(@Nullable List<@Nullable MarketStream> streams) {
    }

    private record MarketStream(@Nullable Long id, @Nullable Long version, @Nullable String user, @Nullable String environment,
            @Nullable String key, @Nullable List<String> markets, @JsonProperty("public") @Nullable Boolean isPublic) {
    }
}
