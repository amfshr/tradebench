# The tick store for the backtester era: Parquet as the record, engines as serving layers

**Status: CLOSED** (2026-12-15). Resolves the PRD's open question #4 (§10, §13: "tick-lake storage format — Postgres
partitions vs Parquet files vs hybrid") and the seed pack's open engine question (data-platform design §8: "plain
Postgres vs TimescaleDB hypertables"), before the backtest engine (E3) starts reading. Decision **D43**. Spawns the
lake-layout points into **E10-T9**, a **lake benchmark spike** before E3's engine (B40), the archive's **streamed
export** (B39) and an **automated home mirror** (B41).

## Why now

Alex, 2026-12-15: "is parquet even the appropriate storage format, why not use a time series db … I would like to have
that conversation now before I start consuming it for the actual backtester engine." Two markets have streamed for two
days (NASDAQ ≈700,000 ticks a day, the DAX ≈140,000), the target is three users with three or four streams each, and a
home 8 TB drive is available for copies.

## Settled before the session

- **The seed pack's shape** (data-platform design §5, parked/forward-looking): "give each a job (don't pick one)" — a
  database as the write-and-heal store, "Parquet … = immutable published archive … fast backtest scans across years";
  "treat Parquet as write-once". §8 left Timescale "adoptable when analytics queries hurt". No other time-series
  database is named anywhere in the pack, and none was tried by the prototype.
- **D25 / D39** — the Parquet archive in R2 is the tick record (P8); the nightly dump leaves ticks to it; a restore
  reloads them through DuckDB (`reload-ticks`, proven on production 2026-12-13).
- **D15** — healed one-minute bars are the canonical base for charts and backtests; ticks are the precision path; every
  other timeframe derives from the 1m record.
- **D17** — the market-data database is a read-only data product for bulk reads (the backtester, charts).
- **D40** — per-second data is derived from ticks on read.
- **E10-T7** — Postgres keeps a hot window of ticks; older days live only in Parquet.

## The read patterns (the seed pack and the PRD)

| Reader | Pattern |
|---|---|
| Headless backtest | one or a few markets, in time order, start to finish, weeks to years — "no seek, no skip" |
| Visual workbench | seek to an instant, step forward and back, a day of ticks on screen (level of detail) |
| Research | ad-hoc SQL, Java and Python |
| Live charts | recent bars — today's data is in Postgres |
| Vendor history | ~2 years of bought-in ticks (DAX, NASDAQ), normalised into the same layout under their own source |
| Monte Carlo | over trade results, not market data |

Speed targets are tiers, not numbers (grill session 1, probe 3): a 1–2-week-to-a-month run "should be quick";
full-dataset runs overnight are fine.

## The survey, condensed

- **Files plus an engine (Parquet with DuckDB, Polars or Spark — the "lakehouse").** Cheapest storage (≈6 bytes a tick
  here against ≈175 in Postgres), durable object storage, read by Java and Python alike, no server, backups are file
  copies; very fast ordered scans with whole files skipped by date. No in-place updates (our days are sealed) and no
  real-time (today stays in Postgres).
- **TimescaleDB** (a Postgres extension). One system; columnar compression of old chunks (~10–20×), continuous
  aggregates, retention policies. But the data stays on the box's disk — tiering to object storage is a Timescale Cloud
  feature — so growth means a bigger box, the dumps grow back (undoing D39), and the data is locked to one engine.
- **ClickHouse** (a columnar server). The fastest aggregations and concurrent serving; a memory-hungry server to run,
  awkward with updates; overkill for three users.
- **QuestDB** (a market-data time-series database). Fast ingest, time-series SQL (`SAMPLE BY`, `ASOF JOIN`), Parquet
  export; another server, a smaller ecosystem.
- **Others.** InfluxDB is metrics-oriented (its new engine is itself Parquet underneath); kdb+ is the banks' standard
  but licensed and in q; ArcticDB is Python-centred.
- **The lesson.** "Parquet or a time-series database" is usually a false choice: the modern pattern keeps **immutable
  columnar files on object storage as the record** and puts engines on top as **serving layers** — caches rebuildable
  from the record. Parquet as the record leaves every engine open later (each can load Parquet); a database as the only
  record locks the data to one engine and one disk.

## Rulings

From Alex, 2026-12-15 — "no that sounds all fine to me" (to the five recommendations below).

- **R1 — The record is Parquet in object storage, mirrored locally.** R2 holds the tick and bar record; the home drive
  holds a copy. A time-series database is added only as a serving layer, loaded from the record, and only if a
  measurement shows the need. *Why:* cheapest, portable, rebuildable, already proven by the restore drill; nothing is
  locked to an engine. → D43
- **R2 — DuckDB in-process is the read engine** for backtests and research — the engine already in the collector, no
  server to run, and Python reads the same files. *Why:* the read pattern is ordered scans of a few markets, which is
  what a columnar file and an embedded engine do best. → D43
- **R3 — Postgres keeps only the hot window (E10-T7); no TimescaleDB now.** Revisit only if hot-window queries hurt.
  *Why:* T7's cull answers the box's disk; Timescale's compression would keep the data on the box and grow the dumps.
  → D43
- **R4 — A benchmark spike before E3's engine** — replay a month of NASDAQ ticks through DuckDB from local Parquet and
  time it; seconds settles R1–R2, anything slower is the evidence for a serving layer. → B40
- **R5 — Backtests read a local copy of the lake** (the box's, or the Mac's mirror), not R2 per run — speed, and no
  per-read cost. → D43
- **R6 — The lake's layout** (folded into **E10-T9**, beside its bucket-layout ruling): Hive-style partitions
  `user=…/source=…/market=…/date=…`; files sorted by time with sensible row groups and zstd compression; one-minute bars
  stored and every other timeframe derived on read (D15); vendor history in the same layout under its own source. No
  table format (Iceberg, Delta Lake) yet — the `archives` table is the catalogue; revisit with several writers or schema
  evolution.

## Capacity at the stated scale (an estimate, to re-measure)

About 12 market streams (three users, three or four each — two users streaming one market keep two copies, D41 R4):
Parquet ≈25 MB a day, ≈9 GB a year; vendor history tens of GB. The home 8 TB drive holds it for decades. Postgres is the
pressure (≈25 MB a day for the DAX, ≈120 MB a day for NASDAQ at ≈175 bytes a tick) — T7's job.

## Spawned work

- **E10-T9** gains R6's layout points.
- **B39** — the archive streams a day from Postgres to Parquet (memory flat), instead of holding it in the heap
  (observed 2026-12-15: 322 MB after GC while archiving NASDAQ's first full weekday; the heap limit is ≈512 MB).
- **B40** — the lake benchmark spike, before E3's engine (R4).
- **B41** — an automated mirror of the R2 lake to the home drive (Alex: "I may need to do more automated backups").
- **E3** — its gate notes D43: the engine reads the Parquet lake through DuckDB, from a local copy.

## PRD open-question register

- **Q4 (tick-lake storage format)** — answered: Parquet in object storage as the record, Postgres as the hot window,
  DuckDB as the engine; a time-series database only as a measured serving layer (D43).

## Illustrative (not committed)

```sql
-- a month of NASDAQ ticks, in time order, from the local mirror (DuckDB) — the R4 spike's shape
SELECT ts_utc, bid, ask
FROM read_parquet('<mirror>/user=platform/source=ig-stream-demo/market=IX.D.NASDAQ.CASH.IP/date=2026-12-*/ticks.parquet',
                  hive_partitioning = true)
ORDER BY ts_utc;
```
