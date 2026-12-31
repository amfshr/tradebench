# market-data-service — the capture service

**What it is.** Tradebench's first deployed artifact (D2): a standalone service that streams
IG ticks + sealed 1m bars into Postgres, losslessly and self-reportingly, heals the bars it missed from IG's history,
archives each market-day as Parquet off the box, and keeps 14 days of ticks in Postgres — the lake is the tick record
(D43, D46). The entry point is plain `Main` — no Spring, ever (D33); the container's is the launcher, one collector a key.

## Package map

- **`app`** (D44): `Main` reads as config → open → shutdown hook → run. `CollectorConfig` reads and
  checks the environment once (every refusal before anything opens; its text names settings, never
  values); `ApiKeyCapture` is everything one IG API key runs — `open` migrates, takes the
  single-instance lock *before any IG contact* and composes the graph (`CaptureAssembly`, the daily
  jobs, the REST pacer at a conservative 10/min), `run` boots, starts the workers, lets discovery set
  the pacer's real budget after login and runs the 60s heartbeat (publishes `capture_status`), `stop`
  is the shutdown hook's ordered body; `Workers` owns the threads (the pump or the supervisor dead
  exits 1; the event writer, the streams watcher or the jobs dead is an ERROR line every beat); `ConsoleLog` is every
  line, to the console and java.util.logging. `DeadManPing` is the heartbeat's GET to healthchecks.io — the
  launcher's own under the launcher, which keeps `TRADEBENCH_PING_URL` from its children. `ReloadTicks`
  (`bin/reload-ticks`) is a restore's second step: a range of archived days' ticks put back into the database
  (`store.TickReload`).
- **`ingest`**: `StreamAdapter` (anti-corruption to `core` domain), `Buffers` (the two
  criticality-split queues — bars unbounded/sacred, ticks 100k shed-oldest/counted), `Pump`
  (single consumer, bars-first, peek→write→remove ack-after-apply).
- **`store`**: `CaptureStore` seam with `PostgresStore` (market data only; the jsonl evidence
  store retired, D44); `PostgresObservabilityStore` (`EventLog` / `GapStore` / `StatusStore`
  — service events, bar gaps, `capture_status`; a pooled connection per write), its events written off the sweep
  thread through `QueuedEventLog`; `PostgresHealStore`, `PostgresJobRunStore`, `PostgresArchiveStore` the jobs' stores;
  `SingleInstanceLock` (one a key, on a dedicated non-pooled session); Flyway migrations; the schema drift gate.
- **`supervise`** (T5): the pure resilience cores (`StalenessWatchdog`, `StuckSubstateEscalator`,
  `BackoffPolicy`, `ReconnectClassifier`, `WitnessQuarantine`, `Tuning`) returning values; the
  one impure `Supervisor` shell (sweep thread, recovery budget, give-up → `FEED_DEAD` + `exit(1)`, or
  `exit(78)` for `fatal_config` — parked by the launcher, B48);
  `IgStreamControl` (the real `StreamControl` — session + stream lifecycle, generation-gated
  callbacks) and `StreamObserver` (the single `bind()` back-edge); `MarketFreshness` /
  `MarketTelemetry` (pulled from `Buffers`); `BeltView` + `HealthProbe` (the heartbeat's
  `capture_status` rows); `PacerDiscovery`.
- **`launcher`** (E10-T5, D42): `Launcher` — one collector process a key the streams name, reconciled
  level-triggered every 30 s (a key added starts its child, gone stops it, a changed owner or environment
  restarts it; markets are the child's own), a crashed child restarted at 5 s doubling to 5 minutes (reset
  after 10 healthy minutes; an exit 0 never restarted); each child's environment the launcher's less every
  credential and the launcher's own settings, plus its key's file alone (`KeyFiles`), its instance
  `<box>-<key>` and a fixed heap; `ChildProcess` the seam over a real process. `app.LauncherMain` is the
  container's entrypoint (`bin/launcher`); a launched child exits when its launcher is gone. `health()` says where each
  key stands — running, backing off, parked, refused, stopped or stopping — and its restarts, which
  `metrics.LauncherMetrics` exports (E10-T6).
- **`streams`** (E10-T3, T4): `StreamSource` (the seam — `YamlStreamSource` now, `control-service`'s fetch at E9-T8),
  `CapturedMarkets` (the markets captured now, changed on the sweep thread), `StreamReconciler` (level-triggered: the key's
  whole assignment against what runs, the difference handed to `Supervisor.change`; restart-level changes and markets
  changed without a version bump refused, `STREAMS_REFUSED` once per distinct refusal) and `StreamPoller` (the file's
  30 s trigger — E9-T8's nudge replaces it, the reconcile stays).
- **`coverage`** (T5): `GapDetector` — a watermark grid over sealed bars, fed on the pump
  thread; gaps persist to `bar_gaps` and announce as `BAR_GAP` events.
- **`jobs`**: `DailyJobs` — which market-days are due and their phases in order (the heal, then the archive), each
  attempt a `job_runs` row, a failure retried on `JobRetry`'s back-off, over the markets the key owed that day
  (`MarketsOwed`, read from the record, so a removed market's last day survives a restart); `JobsRunner` the
  `capture-jobs` thread, a wake every 5 minutes running the daily jobs, then the prune.
- **`heal`**: `Healer` — a market-day's missing bars from IG's REST history, paced inside the account's allowance.
- **`archive`**: `Archiver` — a market-day as `ticks.parquet` and `bars_1m.parquet` (`DayParquet`, through DuckDB,
  rows streamed in batches) in the lake's layout (`ArchiveLayout`), then a manifest row each with its digest and row
  count; refuses a day past the window and a ticks file smaller than the lake's. `TickPrune` — a market-day's ticks
  past `Retention`'s 14 days deleted once its file is fetched back and its digest and count agree. `ObjectStore`
  (`S3ObjectStore`), `ArchiveStore` and `TickStore` the seams; `store.PostgresArchiveStore` implements both stores.
- **`events`**: `ServiceEvent` and its `EventType` vocabulary (the `service_events` rows), `CaptureStatus`, and
  `LogLine` — the `WARN `/`ERROR ` tag a console line leads with.
- **`metrics`**: `CollectorMetrics` and `JobMetrics` (every series carrying `user`, `source` and `key`) and
  `LauncherMetrics` (`tradebench.launcher.children` by key and state, `tradebench.launcher.restarts` by key) — through
  the OpenTelemetry API only; their names are the contract `deploy/grafana/` reads.

## Boundaries & data

- Single **writer** of the `market_data` database (D17) — the published read product; other
  services read it read-only, or consume events (D4) when the first live consumer exists.
- User + source dimensions on every row from V1; idempotency lives in the schema, not code.

## Config (env only, D16)

**A collector process** (`Main`, one key): `TRADEBENCH_INSTANCE`, `TRADEBENCH_STREAMS_FILE` and `TRADEBENCH_KEY` — what the
process streams is its key's streams in the streams file (E10-T3: owner, environment `demo`|`live`, markets — the stream
contract and its rules are shared, in `core`'s `core.streams`; `StreamSource` is the seam `control-service` replaces in
E9-T8; `TRADEBENCH_USER`, `_EPICS` and `_IG_ENV` retired and refused if set, as are `TRADEBENCH_SINK` and `_CAPTURE_DIR`, D44) —
`TRADEBENCH_DB_URL` / `_USER` / `_PASSWORD` (and `TRADEBENCH_DB_MIGRATE_USER` / `_PASSWORD`, both or neither: Flyway as the
owner role), IG creds via `IG_DEMO_*` / `IG_LIVE_*` (the set its key's environment names), the archive's bucket — all
five of `TRADEBENCH_ARCHIVE_ENDPOINT`, `_REGION`, `_BUCKET`, `_ACCESS_KEY_ID`, `_SECRET_ACCESS_KEY` or none (E1-T6) — and
`TRADEBENCH_PING_URL`, optional. Under the launcher, a child's `TRADEBENCH_KEY`, its `TRADEBENCH_INSTANCE`
(`<box instance>-<key>`), its IG credentials (its key's file), `TRADEBENCH_LAUNCHER_PID` and its heap are the launcher's to
set; an operator sets `TRADEBENCH_KEY` by hand only for a collector run alone (`scripts/run-capture.sh`) or
`bin/reload-ticks`.

**The launcher** (`LauncherMain`, the container's entrypoint): `TRADEBENCH_INSTANCE` (the box's), `TRADEBENCH_STREAMS_FILE`,
`TRADEBENCH_KEYS_DIR` (the folder of `<key>.env` files), `TRADEBENCH_CHILD_COMMAND`, `TRADEBENCH_CHILD_HEAP` and the
optional `TRADEBENCH_PING_URL` — its own settings, never handed to a child, nor is any `IG_*` entry of its own environment.
No machine-specific code defaults.

*Teaches the concepts: Field Manual
[chapter 2](../../../field-manual/foundations/02-threads-and-the-callback-boundary.md) onward (the
pipeline), [chapter 8 — the resilience belt](../../../field-manual/market-data-service/08-the-resilience-belt.md)
(the cores and the shell) and
[chapter 10 — the failure playbook](../../../field-manual/market-data-service/10-the-failure-playbook.md)
(the policy and the rulings).*
