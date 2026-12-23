package dev.amfshr.tradebench.marketdata.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.amfshr.tradebench.core.time.Clock;
import dev.amfshr.tradebench.marketdata.jobs.DayPhase;
import dev.amfshr.tradebench.marketdata.jobs.MarketDay;

/**
 * The archive: a market's UTC day as two Parquet files — its ticks and its bars, streamed and healed — put off the box,
 * then a manifest row each. The row is written only after the object landed, so a row always names an object that
 * exists; a re-run replaces both. A day with nothing recorded archives nothing and says so. A day past the retention
 * window is refused, and so is a ticks file holding fewer rows than the one it would replace: either would put a day
 * whose ticks were pruned over the lake's good copy.
 */
public final class Archiver implements DayPhase {

    public static final String NAME = "archive";
    static final String TICKS = "parquet_ticks_day";
    static final String BARS = "parquet_bars_day";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ArchiveStore store;
    private final ObjectStore bucket;
    private final ArchiveLayout layout;
    private final Clock clock;
    private final Retention retention;

    public Archiver(ArchiveStore store, ObjectStore bucket, ArchiveLayout layout, Clock clock, Retention retention) {
        this.store = store;
        this.bucket = bucket;
        this.layout = layout;
        this.clock = clock;
        this.retention = retention;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public ObjectNode run(MarketDay day) throws Exception {
        if (day.day().isBefore(retention.oldestKept(clock.wallInstant()))) {
            throw new IllegalStateException("refused: " + day.day() + " is past the " + retention.days()
                    + "-day window — its ticks may be pruned, and the lake's file is the record");
        }
        Instant from = day.day().atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant to = from.plusSeconds(86_400);
        Path dir = Files.createTempDirectory("archive-");
        try {
            Path ticksFile = dir.resolve(ArchiveLayout.TICKS_FILE);
            long ticks = DayParquet.writeTicks(ticksFile, each -> store.eachTick(day.epic(), from, to, each));
            List<ArchivedBar> bars = store.bars(day.epic(), from, to);
            ObjectNode detail = MAPPER.createObjectNode().put("ticks", ticks).put("bars", bars.size());
            if (ticks == 0 && bars.isEmpty()) {
                return detail.put("archived", 0).put("reason", "nothing recorded for this market-day");
            }
            Long archived = store.manifest(day.epic(), day.day(), TICKS).map(ArchiveStore.Manifest::rowCount).orElse(null);
            if (archived != null && archived > ticks) {
                throw new IllegalStateException("refused: the lake holds " + archived + " ticks for this day and the"
                        + " database " + ticks + " — the lake's file is kept");
            }
            Path barsFile = dir.resolve(ArchiveLayout.BARS_FILE);
            DayParquet.writeBars(barsFile, bars);
            long bytes = put(day, TICKS, ArchiveLayout.TICKS_FILE, ticksFile, ticks)
                    + put(day, BARS, ArchiveLayout.BARS_FILE, barsFile, bars.size());
            return detail.put("archived", 2).put("bytes", bytes).put("prefix", layout.prefix(day.epic(), day.day()));
        } finally {
            try (var files = Files.list(dir)) {
                for (Path f : files.toList()) {
                    Files.deleteIfExists(f);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    private long put(MarketDay day, String kind, String name, Path file, long rows) throws Exception {
        String sha256 = sha256(file);
        String key = layout.prefix(day.epic(), day.day()) + "/" + name;
        long bytes = Files.size(file);
        bucket.put(key, file, sha256);
        store.record(day.epic(), day.day(), kind, key, bytes, sha256, rows); // only once the object landed
        return bytes;
    }

    static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
}
