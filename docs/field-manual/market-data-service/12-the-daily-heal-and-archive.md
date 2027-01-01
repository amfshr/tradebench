# Chapter 12 — The daily heal and archive

The stream is the collector's main job; this is its second. Every day, for every market its key
owed, each key's collector looks back at what it recorded, fills the 1-minute bars it missed from IG's REST history,
and writes the day off the box as two Parquet files. This chapter is how that works, what it
decides, and how to read what it did. Everything here is true of the code as built in E1-T6, with the prune and the
archive's streaming and guards from E10-T7, and the heal's `job_runs` detail as `v0.4.0` counts it (§7).

## 1. Three jobs, one runner

**The heal** fills missing 1-minute bars from IG's REST history. It cannot fill ticks: IG's REST
API has no tick history, so ticks are stream-only and the heal never claims otherwise. **The
archive** writes a market's day as Parquet into a bucket off the box: an offsite copy that
survives the server, and a backtest-ready file that needs no database to read. **The prune**
deletes a market-day's ticks from Postgres once the day is older than 14 days and its archived
file has been read back and checked (§6a): the lake is the tick record (D43, D46).

All three run on one plain scheduled executor inside each key's collector process, the `capture-jobs`
thread (`jobs.DailyJobs`, `jobs.JobsRunner`), over that key's own rows only. There is no Spring and no
extra process (D6 amended 2026-10-15). Every attempt of every phase writes one `job_runs` row, clean or failed: the row's
absence is the alarm.

## 2. When a day is due

Nothing here runs at a configured time. The runner wakes every five minutes and asks the data a
question: which market-days have ended, settled, and not yet succeeded?

| Rule | Number | Why |
|---|---|---|
| A UTC day is due once it has ended and **settled** | 10 minutes after midnight UTC | the last minute's bar seals and IG's history catches up |
| A phase is due **until it succeeds** | — | a failure is retried, a success is never repeated |
| The archive waits for the heal to be **attempted**, not to succeed | — | a day stuck on a failing heal is still archived |
| The archive is due again whenever the heal **succeeds after it** | — | a heal that finally works gets its bars into a fresh archive |
| A failed phase is retried on a doubling backoff | 1 h, 2 h, 4 h … capped at 24 h | a weekend's exhausted allowance does not write a row every five minutes |
| Only the last seven complete days are considered | 7 days | bounds catch-up; the allowance's own guards (§4) bound what it can spend |

A collector that was down at midnight does the work when it comes back: catch-up is the same
question asked later. Nothing in the runner can stop the collector — a phase's failure is a failed
row (a native library that will not load included), a database failure ends the tick, and the next
wake tries again. A stop during a phase is not recorded as a failure, so the next start is not held
back by the backoff.

## 3. What "open" means — IG's own word

IG publishes no trading hours for the DAX epic (`GET /markets` returns `openingHours: null`,
captured 2026-10-16), so there is no hand-kept calendar. The heal reads "open" from what IG said,
as the stream recorded it (D25 amended 2026-10-16). Every minute of the day gets one of three
states (`heal.DaySpans`):

- **Open** — the collector was observing, and IG's deal flag said dealing (`DEAL`, `DEALNOEDIT` or
  `CLOSINGSONLY` — `ig.stream.DealFlag`, the word the belt stands down by, E1-T15) at some point in
  the minute. A missing bar here is a real gap.
- **Closed** — the collector was observing, and IG's flag said something not dealing (`CLOSED`,
  `CALL`, `EDIT`, `SUSPEND`, the auctions) for the whole minute. Never a gap; never asked for.
- **Unknown** — the collector was not observing the whole minute, or IG had not yet said anything.
  The heal asks IG, whose candles answer whether the market was open.

**When was the collector observing?** (`heal.ObservedSpans`) Only while it was *streaming*. Within each run of the key's
process — from its boot (`service_start`) to its last sign of life before the next boot, the latest tick or
event row — the windows are the spans a recorded `connection_status` says streaming (D27's one rule).
A run starts not streaming, so the handshake after a boot is not observing; a stream outage inside
one run is not observing either, which matters at a reopen: if the stream drops under `CLOSED` at
21:10 and only streams again at 22:30, the reopen at 22:00 was not seen, so 22:00–22:29 is unknown
and asked of IG, not read as closed. Between runs the collector was down. An orderly stop writes
`service_stop`; a crash writes nothing, which is why the last sign of life ends the run. History
recorded before boots and statuses were written (before E1-T6) is taken as observed, as it was.

**A quarantined market stops observing on its own** (B17, E10-T2). With several markets on one
connection the belt can quarantine one — unsubscribe its pair and leave it out — while the
connection streams on for the others. The connection's statuses would still call that market
observed, so a missing bar there could read as closed. So a market observes nothing from a
`market_quarantined` row to its `market_released` row — the belt's retry, E10-T4 — or its run's
end; the stream recovering from an outage does not lift it. The next run starts afresh. The heal
then asks IG for those minutes, which costs nothing where IG was closed. Those two rows are
coverage truth, so the event writer holds and retries them through a database blip (B34).

**Owed is apart from observed** (E10-T4, `heal.OwedSpans`). A market added to a running key, or removed from it,
changes what the key *owes*, not what it observed: an unobserved minute is one the heal asks IG for,
so if a removal merely ended observation the heal would buy a removed market's rest-of-day, every
day of the look-back. A market is owed from a boot whose `service_start` row lists it, or from its
`market_added` row, to its `market_removed` row or a boot that leaves it out — through a downtime
too, which the heal is for. These rows are read from the key's own instance (`<box>-<key>`); before
its first, the market is owed from the key's first tick or bar of it — history recorded under an
earlier instance name. The heal never asks for a minute the key did not owe; a removed
market's partial last minute is not wholly owed, so it is never asked either. The daily jobs work,
for each day, exactly the markets owed at some point of it (`jobs.MarketsOwed`, answered by `OwedSpans` through
`PostgresHealStore.on`):
the record says so, not a memory, so a removed market's last day is healed and archived whatever
restart came between.

**Two guards keep the allowance safe.** Minutes before the key's first record of the market — its
first streamed tick or bar — are out of scope: the platform never claimed to have captured them, and backfilling history is a different
job (backlog B9). And closed minutes are never asked for, so IG's own closures cost nothing.

Holidays need no list: IG never flags them `DEAL`.

## 4. The heal, step by step

`heal.Healer` runs once per market-day:

1. **Classify** every minute of the day (§3).
2. **Find the missing minutes**: open or unknown, with no bar of this key's — streamed or healed; another key on the same market keeps its own bars.
3. **Group them into runs** of contiguous minutes, at most 720 each (`heal.MinuteRun`).
4. **Ask IG** for each run with a dated history request
   (`IgRestClient.minuteCandlesBetween`). IG reads the window's `from` and `to` in the **account's
   local time**, not UTC (captured 2026-10-16: asked 08:00–08:10 on a UTC+1 account, served
   07:00–07:10Z), so the window is shifted by the account's offset, which IG reports at login.
   Every returned candle is checked against the UTC window asked for; one outside it means IG read
   another zone — the call fails loud rather than heal the wrong minutes. Both ends are inclusive,
   and the allowance is one point per candle returned.
5. **Write what IG has** under the REST source of the environment (`ig-rest-demo` or
   `ig-rest-live`; `heal.HealBars`), so a healed minute is always told from a streamed one (P8).
6. **Close each gap row** whose last minute falls in the day, with IG's answer.
7. **Record any gap the pump could not see**, straight after healing that run, so a later stop in
   the same attempt cannot lose it. The pump writes a gap row when the first bar after it seals,
   from a watermark it set before the gap — so a gap is the pump's whenever one run of the process
   was up before it began and past its end, whatever day the pump writes the row on (across midnight,
   across a weekend's maintenance window). A gap across a restart is the heal's: the new process has
   no watermark from before it.

**Before each run** the heal checks the allowance IG last reported — remembered across attempts until
IG says it resets, so a retry never spends as if the week were fresh — and keeps a reserve of 2,000
points for manual heals and anything else sharing the key. The allowance is known only from IG's
answers, so after a restart the first run is unchecked: it can spend up to one run, 720 points, into
the reserve before the check has a figure to apply. If the next run would
go below the reserve, the heal stops loud: the bars it healed stay, the rest of the rows stay open,
and the runner retries later.

**The account's offset can go stale.** IG reports it at login, and a clock change (British Summer
Time ends on the last Sunday of October) makes the login's wrong for the rest of that session.
Every non-empty answer is checked: each served candle carries both its local and its UTC stamp, so
the offset IG actually served at is read off the answer and compared with the one sent — even when
the shifted window happens to hold candles inside the asked one. On a mismatch the heal asks once
more at IG's offset and keeps it until IG says otherwise. One wasted request per change, never a
retry storm. An *empty* answer cannot be checked: a wrong offset whose shifted window falls entirely
in a closed hour would read as `tickless_at_source`; the first non-empty answer after it corrects the
offset for everything that follows. A retry also takes the session's failure
path, so a dead token is replaced rather than reused.

**Retries** (`heal.RetryingCandleSource`, Resilience4j): three attempts, doubling from two seconds,
for transient failures only — an I/O error, or an IG error the classifier calls retryable. Never a
lockout, and never the week's historical allowance running out: IG's code for that classifies as
retryable by default, but waiting minutes cannot refill a weekly budget, so it fails at once.

## 5. The outcomes

Each gap row in `bar_gaps` ends with one `heal_outcome`:

| Outcome | Means | Your action |
|---|---|---|
| `healed` | IG filled some or all of the gap's minutes | none — the bars are in, under the REST source |
| `tickless_at_source` | IG had no candle for any of them — or only an *empty* one, every price `null` (see below): nobody traded at a price | none — nothing of ours was lost |
| `closed_at_source` | every minute was inside a span IG itself flagged closed | none — it was never a gap (the pump records gaps across the overnight close) |
| *(still open)* | the heal has not run on it yet, or failed | look at the day's `job_runs` row for the reason |

A heal that fails writes no outcome: the row stays open for the retry, and the failure is in the
`job_runs` row's detail.

**The empty candle (a scar, 2026-11-26).** On US Thanksgiving IG's history served 21:03Z with all
eight bids and asks `null` and a volume of 8. The client then refused the whole answer ("price point
missing required field 'bid'" — the first field it happened to check), so the heal failed that day
four nights running until it left the 7-day lookback, and all 140 of the day's missing minutes stayed
open over one minute IG had no price for. Since E10-T1 the client reports exactly that shape as an `EmptyCandle` beside the candles
(`ig-client`'s `PriceHistory.empty`): no bar is written for it, so its minute stays unfilled — a
gap holding nothing else closes `tickless_at_source` — and the run's detail lists it under `emptyCandles` with its volume. IG
charges a point for it like any candle. Any *other* partial candle — one side missing, one price
left — is still refused: only a shape seen on the wire is typed, never a guess.

## 6. The archive

`archive.Archiver` turns one market's UTC day into two files (`archive.DayParquet` holds the
contract):

| File | Columns |
|---|---|
| `ticks.parquet` | `ts_utc` (UTC, microseconds), `bid`, `ask`, `source` |
| `bars_1m.parquet` | `start_utc`, `bid_o`…`bid_c`, `ask_o`…`ask_c`, `ltv` (optional), `source` |

Prices are `DECIMAL(18,6)`: exact, and a price that needs more than six decimals fails the export
rather than be rounded. Every row carries its source, so a healed bar is visible in the file.
Files are Zstandard-compressed. They are written through an in-memory DuckDB, because the usual
Java Parquet library needs Hadoop at runtime; DuckDB also reads a folder of daily files as one
table, which is how a backtest will read them.

The files go into the lake bucket (`TRADEBENCH_ARCHIVE_BUCKET`; the database dumps keep a backup bucket of their own) at `user=<id>/feed=<feed>/market=<epic>/date=<day>/ticks.parquet` (and
`bars_1m.parquet`) — the lake layout (E10-T9, D43). The names are Hive-style, so DuckDB reads the user, feed, market
and date from the path (`read_parquet('…/*/*/*/*/ticks.parquet', hive_partitioning = true)`). The user is the
immutable id, never the name. The feed is the capture that wrote the files (`ig-demo`, `ig-live`) — not the rows'
`source`, because a bars file holds streamed and healed rows and each row keeps its own. Uploaded with their SHA-256 so S3 and R2 verify the bytes they received. Then one row per file goes
into `archives` — only after the file landed, so a row always names an object that exists. A re-run
replaces both. A day with nothing recorded archives nothing, and its row says so.

**Never a whole day on the heap.** The ticks are read from Postgres through a cursor, 10,000 rows
at a time, and handed to DuckDB in batches of 10,000; DuckDB holds the day in its own memory, outside
Java's. A 1.5-million-tick day archives under a 160 MB heap — the same day ran the old export, which
built the day as a Java list, out of memory.

**Two refusals guard the lake.** Once a day's ticks are pruned, the database holds none of them, and
an archive re-run would write a near-empty file over the real one. So the archive refuses a day older
than the 14-day window, and refuses to replace a ticks file with one holding fewer rows than the
manifest says the lake's file has (`archives.row_count`, counted for every object written; rows from
before the count were given the count their run reported). Either refusal is a failed run, and the
lake's file stays.

**Switching it on:** the archive runs only when all five `TRADEBENCH_ARCHIVE_*` variables are set
(endpoint, region, bucket, access key, secret). With none, the daily job heals only and says so at
boot — and nothing is pruned, since there is no archive to verify against. With some, the
collector refuses to start: half a bucket configuration is a mistake. Production archives to R2; the
code speaks the S3 protocol, so AWS S3, Google Cloud Storage, Backblaze and Hetzner work as well.

## 6a. The prune

`archive.TickPrune` runs after the daily jobs each wake. For each market the key holds ticks of —
streamed now or not — it walks the
UTC days of ticks older than the window (`archive.Retention`: today less 14 days is the oldest day
kept), and for each day that has ticks:

1. reads the manifest's row for the day's ticks file;
2. downloads that file from the bucket (a few MB; R2 charges no egress, and these reads sit well inside its free tier);
3. checks its SHA-256 is the manifest's;
4. counts its ticks with DuckDB, and checks the count is the database's for that market-day;
5. deletes the market-day's ticks in one transaction that rolls back unless exactly that many went.

Anything else keeps the day's ticks: a failed `prune` run in `job_runs`, an `ERROR` line naming
why, and another try on the jobs' back-off (an hour, doubling). Each key prunes its own ticks only,
so a failing key's days never hold another's. Postgres reuses the space a delete frees rather than
handing it back, so the database stops growing at about its size when the prune began; partitioning
the table by day is the model for many keys (backlog B49).

A restore reloads the window's 14 days, not every day (runbook §6); older days are read from the
lake with DuckDB.

## 7. Reading what it did

```sql
-- the day's runs: one row per phase per key and market-day attempt (instance is <box>-<key>)
SELECT instance, instrument_id, job_name, covers_date, status, started_utc, detail
FROM job_runs WHERE covers_date >= current_date - 2 ORDER BY started_utc;

-- what the heal decided about each gap
SELECT source_id, instrument_id, gap_from_utc, gap_to_utc, missing_minutes, heal_outcome
FROM bar_gaps WHERE gap_from_utc >= current_date - 2 ORDER BY gap_from_utc;

-- what is off the box, and how many rows each file holds
SELECT source_id, instrument_id, kind, covers_date, object_key, bytes, row_count FROM archives
ORDER BY covers_date DESC, kind;

-- what the prune did, and any day it kept
SELECT instance, instrument_id, covers_date, status, detail FROM job_runs WHERE job_name = 'prune'
ORDER BY started_utc DESC LIMIT 20;
```

A heal row's `detail` says how many minutes were expected and missing, how many runs were asked,
how many minutes IG filled (`healedMinutes`), the points spent and the allowance left. `expected`
counts the minutes the heal could ask for — not closed, owed by the key, from its first record of the
market on — and `missing` is `expected` less the minutes that already hold a bar, so a market added,
removed or first recorded that day is counted only for what the key owed. An archive row's says how many
ticks and bars it wrote and their bytes. A prune row's says how many ticks went, or why they were kept.

Chapter 11 §8 is the evening check that reads these by hand until the operator console (E9) does.
