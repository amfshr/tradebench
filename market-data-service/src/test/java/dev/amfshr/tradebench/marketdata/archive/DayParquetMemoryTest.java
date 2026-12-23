package dev.amfshr.tradebench.marketdata.archive;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Run by {@code memoryTest} under a 96 MB heap: a day this busy, held whole, does not fit. */
@Tag("memory")
class DayParquetMemoryTest {

    private static final int BUSY_DAY = 250_000;

    @TempDir
    Path dir;

    @Test
    void aBusyDayExportsWithoutBeingHeldWhole() throws Exception {
        Instant start = Instant.parse("2026-12-21T00:00:00Z");
        Path file = dir.resolve("ticks.parquet");

        long written = DayParquet.writeTicks(file, row -> {
            for (int i = 0; i < BUSY_DAY; i++) {
                row.accept(new ArchivedTick(start.plusMillis(50L * i), BigDecimal.valueOf(2_100_050 + i % 97, 2),
                        BigDecimal.valueOf(2_100_170 + i % 89, 2), "ig-stream-demo"));
            }
        });

        assertEquals(BUSY_DAY, written);
        assertEquals(BUSY_DAY, DayParquet.countTicks(file));
        long[] read = {0};
        assertEquals(BUSY_DAY, DayParquet.eachTick(file, tick -> read[0]++), "read back without being held whole either");
    }
}
