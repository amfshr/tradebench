# Observability & data model — the collection service's captured truth and its read model

> **Ruled 2026-09-30 (E9-T1 design session; rulings R1–R7 below, Alex).** The enduring spec for
> what the 24/7 collection service *records* about itself and its data, and the read model the
> Operator Console (E9) serves over it. Supersedes the first-pass `service_events` (V1). Decision
> **D25**; console architecture **D24**; data-product topology **D17**; dataTime doctrine D38.
>
> **Who builds what:** the tables here are written by **E1** (the collector: `service_events`
> v2, `bar_gaps`, `capture_status`) and **E1-T6** (the EOD job: `archives`, `job_runs`,
> `heal_outcome`). **E9** reads them (read-only creds, D17) and serves the console. **E1-T5
> slice B builds to the `service_events` v2 + `bar_gaps` + `capture_status` shapes here** — this
> spec is its input, so the collector writes the right rows the first time.

## Rulings (R1–R7, Alex, 2026-09-30)

- **R1 — `service_events` v2** carries severity + user/source/instrument dimensions + an
  occurrence/recorded time split + `jsonb` detail; `category` is a stored column;
  `correlation_id` is included (nullable); `event_type` is free text governed by a Java enum
  (no DB enum — adding a type must not need a migration).
- **R2 — `capture_status`** is a per-heartbeat UPSERT table: the console's near-live health
  source, read from the data product (a stale `updated_at_utc` *is* the box-down signal). Not
  dependent on Prometheus for "is it alive."
- **R3 — the Grafana/DIY split:** the SPA-over-DB owns current status + domain views (health,
  coverage, gaps, catalogue, downloads, event log) and ships in v1; Prometheus/Grafana owns
  time-series *trends + alerting* and is **additive** (a later ticket, a container behind the
  same tunnel); a healthchecks.io dead-man's-switch gives the serious-tier "box down" alarm in
  v1 without Prometheus.
- **R4 — scheduling (three clocks):** the per-market **stream window** is config (venue-local,
  subscribe/unsubscribe only — host is 24/7, the prototype's D37 in `docs/inherited/decisions-triage.md`) and defaults **generous** (not a tight
  06:00–17:00); the **`DLG_FLAG` watchdog** (T5) governs whether silence alarms; the **expected
  trading calendar** — not the window — is the gap-truth.
- **R5 — the expected calendar** is a small config-encoded `market_calendar` (XETRA sessions +
  German holidays) now; a library (exchange-calendars-style) only when markets multiply.
  *Superseded 2026-10-16 (D25 amended, E1-T6): IG publishes no hours for the DAX epic, so there is no
  `market_calendar` table — "open" is IG's own recorded deal flag, and an unobserved window is asked of
  IG's history (Field Manual chapter 12 §3).*
- **R6 — `archives`** is a manifest table (E1-T6 writes a row per Parquet/`pg_dump`); the
  console lists it and pre-signs `object_key` (no live bucket-listing).
- **R7 — timeframe generalisation** (Alex's forward question): higher timeframes are *derived
  on read* from healed 1m (D15/D9), never separately captured — so the monitoring schema stays
  **1m + tick scoped**; `source_id` is the escape hatch if a broker-TF oracle is ever wanted.
  See "Timeframe generalisation" below.

## Schema (V2 migration — supersedes/extends V1)

```sql
-- service_events v2: the audit log. Dimensions + severity + occurrence/recorded split.
service_events (
  id, instance,
  user_id       NOT NULL → users,        -- the platform user for now (D31)
  source_id     → sources,               -- nullable: not all events are source-scoped
  instrument_id → instruments,           -- nullable: global events have no market
  category      NOT NULL,   -- lifecycle|resilience|data_liveness|data_quality|heal|error|rate_budget
  event_type    NOT NULL,   -- documented vocabulary, owned by a Java enum → text
  severity      NOT NULL,   -- info|warn|error
  event_time_utc  NOT NULL,               -- when it occurred (D38 occurrence/data time)
  recorded_at_utc NOT NULL DEFAULT now(),
  correlation_id,                          -- nullable: threads a reconnect storm together
  detail jsonb )                           -- typed per event_type in code
  -- idx: (event_time_utc DESC); (severity, event_time_utc DESC); (instrument_id, event_time_utc DESC)

-- bar_gaps: GapDetector.Gap persisted (E1-T5 slice B); healed_at for E1-T6.
bar_gaps (
  id, user_id NOT NULL, source_id NOT NULL, instrument_id NOT NULL,
  gap_from_utc NOT NULL, gap_to_utc NOT NULL, missing_minutes NOT NULL,
  detected_at_utc NOT NULL DEFAULT now(),
  healed_at_utc,                           -- null = open
  heal_outcome )                           -- null (open)|healed|tickless_at_source|closed_at_source (E1-T6;
                                           --   a failed heal leaves the row open — the failure is in job_runs)
  -- UNIQUE(user,source,instrument,gap_from,gap_to); partial idx WHERE healed_at_utc IS NULL

-- capture_status: per-heartbeat UPSERT — the console's near-live health source.
capture_status (
  instance, instrument_id NOT NULL → instruments,
  updated_at_utc NOT NULL,                 -- stale => box down (dead-man's read)
  stream_state NOT NULL,                   -- CONNECTED_STREAMING|RECONNECTING|WINDOW_CLOSED|QUARANTINED
  market_state,                            -- last DLG_FLAG
  last_tick_at_utc, last_bar_at_utc,
  ticks_total, bars_total, dropped_ticks, malformed, reconnects_total, db_pending,
  PRIMARY KEY(instance, instrument_id) )

-- archives: manifest written by E1-T6; the console pre-signs object_key.
archives (
  id, kind,                                -- parquet_day | pg_dump
  instrument_id → instruments,             -- null for pg_dump
  covers_date,                             -- the day (parquet) or null
  object_key NOT NULL, bytes, sha256,
  created_at_utc NOT NULL DEFAULT now() )
```

`job_runs` gained its dimensions at E1-T6 (V5: `user_id`, `source_id`, `instrument_id`, `covers_date`,
and a `status` check — `succeeded` | `failed`): one row per phase per market-day attempt; its absence is
the alarm (D6). `archives` as built (V4) also carries `user_id` and `source_id`, and holds one object per
market-day per kind — `kind` is `parquet_ticks_day` | `parquet_bars_day` | `pg_dump`, `object_key` unique — and
`row_count` (V7), the rows the object holds: a re-archive that would replace a ticks file with a smaller one is
refused, and the prune deletes a day's ticks past the 14-day window only once the file read back matches its digest
and count. The nightly dump is not a manifest row: it goes to its own backup bucket from the host's
`deploy/backup.sh`, so no `pg_dump` row is written. Each key is one collector process with its own `instance`
(`<box instance>-<key>`), writing under its environment's sources, so `capture_status` and `job_runs` hold a row set
per key.

### The `event_type` vocabulary (the Java enum → text)

| category | event_types |
|---|---|
| lifecycle | `service_start` (its detail lists the boot's markets — E10-T4) · `service_stop` · `config_loaded` · `window_open` · `window_close` · `market_added` · `market_removed` · `streams_refused` |
| resilience | `reconnect` · `stuck_substate_escalated` · `connection_dead` · `session_refreshed` · `transport_downgraded` · `unsubscribe_refused` · `connection_status` (every raw Lightstreamer status transition) |
| data_liveness | `watchdog_stale` · `watchdog_recovered` · `market_quarantined` · `market_released` · `subscription_rejected` · `market_state_change` · `host_suspend` · `feed_dead` |
| data_quality | `bar_gap` · `bucket_void` · `oracle_mismatch` · `malformed_update` |
| heal | `daily_heal` · `backfill` · `parquet_archived` · `pg_dump` · `digest_sent` · `digest_suppressed` |
| error | `ig_api_error` · `db_error` · `sink_failure` |
| rate_budget | `pacer_discovered` · `allowance_low` · `allowance_exhausted` |

The monotonic-vs-wall discriminator is a watchdog *input*, not a column: it produces the
*classification* (`host_suspend` vs `feed_dead`), which is the recorded `event_type`.

## Metrics + the Grafana/DIY split (R3)

*As built (E1-T16, 2026-10-30):* the collector records through the OpenTelemetry API alone (no
Micrometer, no Actuator — D33's agent bridges it), as `tradebench.<area>.<thing>` with `user`,
`source` and `key` on every series and `market` where there is one; the app's name and `instance` are resource
labels the agent adds, and a child's `tradebench.key` resource attribute reaches Loki as `tradebench_key`. The set — capture counts (`tradebench.capture.ticks`, `.bars`, `.ticks.dropped`,
`.updates.malformed`), ages and the queue (`.tick.age`, `.bar.age`, `.queue.pending`), the tick-gap
histogram (`.tick.gap`), `tradebench.events` by type and severity, `tradebench.gap.minutes` by origin,
`tradebench.store.write.duration`, the jobs (`tradebench.jobs.runs`, `.duration`) and the heal
(`tradebench.heal.minutes`, `.points_spent`, `tradebench.ig.allowance.remaining`) — and the launcher's
(`tradebench.launcher.children` by key and state, `tradebench.launcher.restarts` by key) are pinned by
name, unit and kind in `CollectorMetricsTest`, `JobMetricsTest` and `LauncherMetricsTest`, the contract
`deploy/grafana/`'s three dashboards (overview, lookup, operations) read — `DashboardsTest` checks them against it. JVM,
pool and HTTP metrics are the agent's own. Grafana is for trends, not alarms (R3); the logs follow
D37's convention.

- **DB (SPA, v1):** current status (`capture_status`), coverage map, gaps, catalogue, event
  log, downloads.
- **Operational telemetry (D33, 2026-10-15):** plain-text logs (D37 amends D33's "structured JSON") and these metrics leave every
  JVM through the OpenTelemetry Java agent over OTLP to Grafana Cloud's free tier, wired at E1-T7;
  the admin area links out to Grafana. (Supersedes "Prometheus/Grafana additive, later".)
- **healthchecks.io (v1, D33):** the dead-man ping — one outbound GET per heartbeat from the
  launcher, sent only while every key the streams name has its collector running — the serious-tier
  "box down" for the deaths that leave no row.

## Scheduling — the three clocks (R4)

| Clock | Governs | Where |
|---|---|---|
| **Stream window** (per-market config, venue-local) | subscribe/unsubscribe — not process lifecycle (host 24/7, the prototype's D37) | collector config; DAX default **generous** (~06:00–22:00 venue-local, warm-up + post-close) — *not built: the streams carry no window and every market streams around the clock* |
| **`DLG_FLAG` watchdog** (from stream) | whether silence *alarms*; self-suppresses weekends/holidays (D25/D25-triage) | T5 `StalenessWatchdog` |
| **Expected calendar** — *as built (E1-T6): IG's recorded deal flags, no table* | classifies **gap vs closure**: a missing bar inside a `DEAL` span is a gap, under any other flag it is not, an unobserved window is unknown | `service_events` `market_state_change` + `service_start` rows (Field Manual ch. 12); what a key owed, from its boots' markets and its `market_added` / `market_removed` rows, and what was quarantined (`market_quarantined` / `market_released`) |

A tight 06:00–17:00 window on an always-on box buys ~nothing (a closed DAX just sends
`DLG_FLAG=CLOSED`, no ticks) while risking clipped data — so the window is generous and the
**calendar**, not the window, defines a real gap.

## Read-model SQL (per console view)

- **Health:** `capture_status` for the instance (one a key) + `now() - updated_at_utc` freshness + open-gap
  counts per market. Stale = `now() − updated_at_utc` > 2–3 × the collector's heartbeat
  (`CaptureAssembly.HEARTBEAT`, 60s) → **box down**; a fresh row with a stale `last_tick_at_utc` while
  `market_state` is open, or `stream_state ≠ connected_streaming`, → **feed dead** (ruled
  2026-10-03). `window_closed` is not produced until R4's stream windows exist.
- **Coverage map:** per market×day — expected minutes (the open spans from IG's recorded
  `market_state_change` flags, as the heal reads them — no `market_calendar` table, D25 amended
  2026-10-16) `LEFT JOIN` present bar-minutes (`bars_1m`, any source) → `complete | partial(gaps) |
  closed`.
- **Gaps:** `bar_gaps WHERE healed_at_utc IS NULL` (open) + healed history with `heal_outcome`.
- **Catalogue:** `min/max(ts_utc), count GROUP BY instrument, source` over ticks/bars.
- **Event log:** `service_events WHERE severity IN (…) [AND instrument_id=…] ORDER BY
  event_time_utc DESC LIMIT …` — the errors/warns filter.
- **Data-quality:** `oracle_mismatch` rate (own tick→1m vs IG 1m, D15) + `malformed_update`
  rate over time.
- **Downloads:** `archives` rows → pre-signed `object_key`.

## Timeframe generalisation (R7 — the "what if I want 5m/10m later" answer)

IG offers CHART `SECOND|1MINUTE|5MINUTE|HOUR` — **no native 10m**. Doctrine (D15/D9): capture
the finest atoms (ticks + broker sealed 1m) and **derive** every higher timeframe by one shared
aggregation, computed on read — cheaper, complete (only 1m is healable), and required for T8's
oracle byte-match. A separately-streamed broker 5m is a *different* number that can diverge, so
it is only ever an extra verification oracle or a deliberately-labelled alt-source, never the
canonical series.

**Because higher TFs are derived on read, there is no independent 5m/10m capture to monitor** —
a 10m "gap" *is* a 1m gap. So this schema stays 1m + tick scoped; adding a `timeframe` column
now would be speculative. The generalisation path if a broker-TF oracle is ever wanted: it
arrives as a new **`source_id`**, at which point `bar_gaps`/`capture_status`/coverage gain a
`timeframe` dimension and the watchdog gains **per-timeframe silence thresholds** (a 5m stream
is "silent" after ~6 min, not the 1m stream's 210s) and a bar-interval gap-grid. Lighter load ≠
less monitoring — just different expectations. The seams (generic `SubscriptionSpec`, PRD §5.1's
multi-timeframe stream-job config, the `source_id` dimension) already exist; the doctrine simply
means you rarely reach for them.
