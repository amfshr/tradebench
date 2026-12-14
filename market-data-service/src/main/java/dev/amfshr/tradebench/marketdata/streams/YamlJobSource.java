package dev.amfshr.tradebench.marketdata.streams;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.jspecify.annotations.Nullable;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;

/**
 * The job file on the box (E10-T3, R1): YAML, a list under {@code jobs}, hand-edited until {@code control-service}
 * serves the jobs. A field the model does not know is refused — so a credential typed into the file never loads —
 * and so is a field named twice. A refusal never names the path: it is an {@code .env} value (G1).
 */
public final class YamlJobSource implements JobSource {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION))
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);

    private final Path file;

    public YamlJobSource(Path file) {
        this.file = file;
    }

    @Override
    public List<JobDefinition> load() {
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            throw new InvalidJobsException("the job file (TRADEBENCH_JOBS_FILE) cannot be read: " + e.getClass().getSimpleName());
        }
        return parse(text);
    }

    static List<JobDefinition> parse(String text) {
        try {
            @Nullable File parsed = YAML.treeToValue(YAML.readTree(text), File.class); // an empty file is no tree, so null
            if (parsed == null || parsed.jobs() == null) {
                throw new InvalidJobsException("the job file holds no 'jobs' list");
            }
            if (parsed.jobs().contains(null)) {
                throw new InvalidJobsException("the job file holds an empty job entry");
            }
            return parsed.jobs().stream().map(j -> new JobDefinition(j.id(), j.version(), j.user(), j.environment(), j.key(),
                    j.markets(), j.isPublic())).toList();
        } catch (JsonProcessingException e) {
            throw new InvalidJobsException("the job file is malformed: " + e.getOriginalMessage(), e);
        }
    }

    private record File(@Nullable List<@Nullable Job> jobs) {
    }

    private record Job(@Nullable Long id, @Nullable Long version, @Nullable String user, @Nullable String environment,
            @Nullable String key, @Nullable List<String> markets, @JsonProperty("public") @Nullable Boolean isPublic) {
    }
}
