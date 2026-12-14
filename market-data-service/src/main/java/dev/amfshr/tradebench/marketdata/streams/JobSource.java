package dev.amfshr.tradebench.marketdata.streams;

import java.util.List;

/** Where the stream jobs come from: a file on the box now ({@link YamlJobSource}), {@code control-service}'s
 * fetch later (E9-T8, D32 (3)). It reports what it holds; {@link JobBook} decides whether it is valid. */
public interface JobSource {

    /** Every job the source holds; an unreadable or malformed source throws {@link InvalidJobsException}. */
    List<JobDefinition> load();
}
