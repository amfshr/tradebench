package dev.amfshr.tradebench.marketdata.app;

import java.util.Map;
import java.util.function.Consumer;

import dev.amfshr.tradebench.marketdata.archive.Relayout;
import dev.amfshr.tradebench.marketdata.archive.S3ObjectStore;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.store.Database;
import dev.amfshr.tradebench.marketdata.store.PostgresRelayoutCatalogue;

/**
 * {@code relayout-archive [--dry-run]} — the archive's one-off move into the lake layout (E10-T9, D43), run once on the
 * box after the release that writes the new layout: every Parquet object the {@code archives} manifest lists is copied
 * to its new key, checked, and its row repointed ({@link Relayout}). Safe to run again; deletes nothing. With
 * {@code --dry-run} it lists the moves and changes nothing. Names its instance first; exits non-zero on any refusal.
 */
public final class RelayoutArchive {

    private RelayoutArchive() {
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> env = System.getenv();
        if (args.length > 1 || (args.length == 1 && !args[0].equals("--dry-run"))) {
            System.err.println("usage: relayout-archive [--dry-run]");
            System.exit(2);
        }
        boolean dryRun = args.length == 1;
        String instance = Main.required(env, "TRADEBENCH_INSTANCE");
        Consumer<String> out = line -> System.out.println("[" + instance + "] " + line);
        Main.ArchiveConfig archive = Main.archiveConfig(env);
        if (archive == null) {
            out.accept(LogLine.error("relayout: no TRADEBENCH_ARCHIVE_* set — there is no bucket to move"));
            System.exit(2);
        }
        out.accept("relayout: the configured bucket's archive into the lake layout" + (dryRun ? " — a dry run" : ""));
        try (Database db = Database.connect(Main.required(env, "TRADEBENCH_DB_URL"),
                Main.required(env, "TRADEBENCH_DB_USER"), Main.required(env, "TRADEBENCH_DB_PASSWORD"));
                S3ObjectStore bucket = new S3ObjectStore(archive.endpoint(), archive.region(), archive.bucket(),
                        archive.accessKeyId(), archive.secretAccessKey())) {
            Relayout.Report report = new Relayout(new PostgresRelayoutCatalogue(db.dataSource()), bucket, out).run(dryRun);
            out.accept("relayout: " + report.moved() + (dryRun ? " to move, " : " moved, ") + report.already()
                    + " already in place" + (dryRun ? "" : " — the old keys are kept"));
        } catch (Exception e) {
            out.accept(LogLine.error("relayout: stopped — " + e.getMessage()));
            System.exit(1);
        }
    }
}
