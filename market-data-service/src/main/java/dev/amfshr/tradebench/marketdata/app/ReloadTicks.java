package dev.amfshr.tradebench.marketdata.app;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.Stream;

import javax.sql.DataSource;

import dev.amfshr.tradebench.marketdata.archive.ArchiveLayout;
import dev.amfshr.tradebench.marketdata.archive.DayParquet;
import dev.amfshr.tradebench.marketdata.events.LogLine;
import dev.amfshr.tradebench.marketdata.store.Database;
import dev.amfshr.tradebench.marketdata.store.TickReload;

/**
 * {@code reload-ticks <archive root> <epic> <first day> <last day>} — a restore's second step (D39, E1-T17): the
 * archived ticks of each UTC day put back into the configured database, after {@code pg_restore} of a dump that
 * left them out. Reads {@code <root>/user=<id>/feed=<feed>/market=<epic>/date=<day>/ticks.parquet} — a local copy of the
 * lake, the layout the archiver writes (E10-T9). Exits non-zero, naming the day, if a day comes back short or the range holds no file.
 */
public final class ReloadTicks {

    private ReloadTicks() {
    }

    public static void main(String[] args) throws IOException {
        Map<String, String> env = System.getenv();
        if (args.length != 4) {
            System.err.println("usage: reload-ticks <archive root> <epic> <first day> <last day>   (days as YYYY-MM-DD)");
            System.exit(2);
        }
        String instance = env.getOrDefault("TRADEBENCH_INSTANCE", "");
        if (instance.isBlank()) {
            System.err.println("reload-ticks: TRADEBENCH_INSTANCE is not set — every job names its instance before acting");
            System.exit(2);
        }
        Consumer<String> out = line -> System.out.println("[" + instance + "] " + line);
        out.accept("reload-ticks into the configured database"); // never its URL: an .env value (G1)
        try (Database db = Database.connect(CollectorConfig.required(env, "TRADEBENCH_DB_URL"),
                CollectorConfig.required(env, "TRADEBENCH_DB_USER"), CollectorConfig.required(env, "TRADEBENCH_DB_PASSWORD"))) {
            boolean whole;
            try {
                whole = run(Path.of(args[0]), CollectorConfig.keyAssignment(env).user(), args[1], LocalDate.parse(args[2]),
                        LocalDate.parse(args[3]), db.dataSource(), out);
            } catch (RuntimeException e) { // an unknown user, a refused streams file: a line, not a stack trace (D37)
                out.accept(LogLine.error("reload-ticks: refused before any day — " + e.getMessage()));
                whole = false;
            }
            System.exit(whole ? 0 : 1);
        }
    }

    /** Reloads every archived day in the range; true only if there was at least one and every one came back whole. */
    static boolean run(Path root, String user, String epic, LocalDate first, LocalDate last, DataSource db,
            Consumer<String> out) throws IOException {
        TickReload reload = new TickReload(db, user, epic);
        Path userRoot = root.resolve("user=" + reload.userId());
        Set<LocalDate> days = new TreeSet<>();
        boolean whole = true;
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            for (Path file : files(userRoot, epic, day)) {
                String feed = file.getParent().getParent().getParent().getFileName().toString().substring("feed=".length());
                String what = "reload-ticks: " + epic + " " + day + " (" + feed + ")";
                days.add(day);
                TickReload.Day result;
                try {
                    result = reload.reload(day, each -> {
                        try {
                            DayParquet.eachTick(file, each);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
                } catch (RuntimeException e) { // refused — the day's transaction rolled back; the other days go on
                    whole = false;
                    out.accept(LogLine.error(what + " — refused, nothing written: " + e.getMessage()));
                    continue;
                }
                whole &= result.whole();
                String line = what + " — " + result.inFile() + " archived, " + result.inserted() + " inserted, "
                        + result.inDatabase() + " in the database";
                out.accept(result.whole() ? line : LogLine.error(line + " — SHORT: archived ticks are missing"));
            }
        }
        if (days.isEmpty()) {
            out.accept(LogLine.error("reload-ticks: no archived ticks for " + epic + " from " + first + " to " + last
                    + " under " + root));
            return false;
        }
        out.accept(whole ? "reload-ticks: " + days.size() + " days, every one whole"
                : LogLine.error("reload-ticks: " + days.size() + " days, some SHORT or refused"));
        return whole;
    }

    private static List<Path> files(Path userRoot, String epic, LocalDate day) throws IOException {
        if (!Files.isDirectory(userRoot)) {
            return List.of();
        }
        try (Stream<Path> feeds = Files.list(userRoot)) {
            return feeds.map(feed -> feed.resolve("market=" + epic).resolve("date=" + day).resolve(ArchiveLayout.TICKS_FILE))
                    .filter(Files::isRegularFile).sorted().toList();
        }
    }
}
