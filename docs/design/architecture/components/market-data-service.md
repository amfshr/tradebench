# market-data-service — the capture service

**What it is.** Tradebench's first deployed artifact (D2): a standalone service that streams
IG ticks + sealed 1m bars into Postgres, losslessly and self-reportingly, heals the bars it missed from IG's history,
archives each market-day as Parquet off the box, and keeps 14 days of ticks in Postgres — the lake is the tick record
(D43, D46). The entry point is plain `Main` — no Spring, ever (D33); the container's is the launcher, one collector a key.

## Package map

Packaged by feature, never by layer (D49, E11-T3): each feature's Postgres adapter sits beside the port it implements,
and `db` holds only the JDBC plumbing the features share.

- **`app`** (D44) — the entry points and the wiring, nothing else: `Main` reads as config → open → shutdown hook → run.
  `CollectorConfig` reads and checks the environment once (every refusal before anything opens; its text names
  settings, never values); `ApiKeyCapture` is everything one IG API key runs — `open` migrates, takes the
  single-instance lock *before any IG contact* and composes the graph (`CaptureAssembly` the capture pipeline,
  `JobsAssembly` the daily jobs, the REST pacer at a conservative 10/min), `run` boots, starts the workers, lets
  discovery set the pacer's real budget after login and beats every 60 s (`Heartbeat`: the lock re-verified,
  `capture_status` published, the dead-man ping, the summary line), `stop` is the shutdown hook's ordered body;
  `Workers` owns the threads (the pump or the supervisor dead ends the process; the event writer, the streams watcher
  or the jobs dead is an ERROR line every beat); `CollectorExit` is how it leaves — exit 1 for the launcher to restart
  it, or 78 (`Launcher.EXIT_REFUSED`) for a configuration IG rejected, which the launcher parks (B48); `ConsoleLog` is
  every line, to the console and java.util.logging. `DeadManPing` is the heartbeat's GET to healthchecks.io — the
  launcher's own under the launcher, which keeps `TRADEBENCH_PING_URL` from its children. `LauncherMain` is the
  container's entrypoint (`bin/launcher`). `ReloadTicks` (`bin/reload-ticks`) is a restore's second step: a range of
  archived days' ticks put back into the database (`archive.TickReload`).
- **`launcher`** (E10-T5, D42): `Launcher` — one collector process a key the streams name, reconciled
  level-triggered every 30 s (a key added starts its child, gone stops it, a changed owner or environment
  restarts it; markets are the child's own), a crashed child restarted at 5 s doubling to 5 minutes (reset
  after 10 healthy minutes; an exit 0 never restarted); `KeyChild` is one key's child as it keeps it (its
  process, back-off and park), `ChildEnvironment` what every child is given — the launcher's environment less
  every credential and the launcher's own settings, its instance `<box>-<key>` and a fixed heap — and
  `KeyCredentials` each key's credentials from its own file alone (`KeyFiles`), refusing a key with no readable one;
  `ChildProcess` the seam over a real process. A launched child exits when its launcher is gone. `health()` says
  where each key stands — running, backing off, parked, refused, stopped or stopping — and its restarts, which
  `metrics.LauncherMetrics` exports (E10-T6).
- **`streams`** (E10-T3, T4): `StreamSource` (the seam — `YamlStreamSource` now, `control-service`'s fetch at E9-T8),
  `CapturedMarkets` (the markets captured now, changed on the sweep thread), `StreamReconciler` (level-triggered: the key's
  whole assignment against what runs, the difference handed to `Supervisor.change`; restart-level changes and markets
  changed without a version bump refused, `STREAMS_REFUSED` once per distinct refusal) and `StreamPoller` (the file's
  30 s trigger — E9-T8's nudge replaces it, the reconcile stays).
- **`capture`** (ingest and coverage): `StreamAdapter` (anti-corruption to `core` domain), `Buffers` (the two
  criticality-split queues — bars unbounded/sacred, ticks 100k shed-oldest/counted — and the per-market telemetry the
  belt and the heartbeat read), `Pump` (single consumer, bars-first, peek→write→remove ack-after-apply) with
  `SinkHold` (its hold through a retryable sink failure, one `SINK_FAILURE` an episode) and `MalformedUpdates` (the
  `malformed_update` events, bounded and capped a day); the `CaptureStore` seam with `PostgresStore` (market data
  only); `GapDetector` — a watermark grid over sealed bars, fed on the pump thread — its gaps persisted through
  `GapStore` (`PostgresGapStore`, to `bar_gaps`) and announced as `BAR_GAP` events.
- **`belt`** (the resilience belt, T5; `supervise` until E11): the pure cores (`StalenessWatchdog`,
  `StuckSubstateEscalator`, `BackoffPolicy`, `ReconnectClassifier`, `WitnessQuarantine`, `BeltTuning`) returning
  values; the one impure `Supervisor` shell (the `capture-supervisor` sweep thread; give-up → `FEED_DEAD`, then
  `app.CollectorExit`'s exit 1, or 78 for `fatal_config`) and its parts — `SweepInbox` (each connection's reports and
  each market change, queued for the sweep), `StreamStatusTracker` (each connection status classified and fed on),
  `WatchdogFeed` (the watchdog fed from `MarketFreshness`), `RebuildLadder` (whether a rebuild may run yet, the
  recovery budget, the ceiling) and `QuarantineSchedule` (when a quarantined market is retried); `IgStreamControl`
  (the real `StreamControl` — session + stream lifecycle) with `GenerationGate` (each connection's callbacks heard
  only while its generation is current) and `MarketSubscriptions` (one connection's PRICE+CHART pairs, leg by leg);
  `StreamObserver` (the single `bind()` back-edge); `MarketFreshness` / `MarketTelemetry` (pulled from `Buffers`);
  `BeltView` + `HealthProbe` (the heartbeat's `capture_status` rows); `PacerDiscovery`.
- **`jobs`**: `DailyJobs` — which market-days are due and their phases in order (the heal, then the archive), each
  attempt a `job_runs` row (`JobRunStore`, `PostgresJobRunStore`), a failure retried on `JobRetry`'s back-off, over
  the markets the key owed that day (`MarketsOwed`, read from the record, so a removed market's last day survives a
  restart); `JobsRunner` the `capture-jobs` thread, a wake every 5 minutes running the daily jobs, then the prune.
- **`heal`**: `Healer` — a market-day's missing bars from IG's REST history (`IgHistory` behind
  `RetryingCandleSource`), run by `MinuteRun`, paced inside the account's allowance; `DaySpans` classifies each minute
  (`MinuteState`) from the flags and the `ObservedWindow`s. `HealStore` the port, `PostgresHealStore` its adapter (and
  the jobs' `MarketsOwed`), composed of `HealQueries` (the JDBC), `ObservedSpans` (what the instance observed),
  `OwedSpans` (what its key owed) and `HealBars` (the bars present, and the healed ones written under the REST
  source).
- **`archive`**: `Archiver` — a market-day as `ticks.parquet` and `bars_1m.parquet` (`DayParquet`, through DuckDB,
  rows streamed in batches) in the lake's layout (`ArchiveLayout`), then a manifest row each with its digest and row
  count; refuses a day past the window and a ticks file smaller than the lake's. `TickPrune` — a market-day's ticks
  past `Retention`'s 14 days deleted once its file is fetched back and its digest and count agree. `TickReload` — a
  restore's archived ticks put back. `ObjectStore` (`S3ObjectStore`), `ArchiveStore` and `TickStore` the seams;
  `PostgresArchiveStore` implements both stores.
- **`events`**: `ServiceEvent` and its `EventType` vocabulary (the `service_events` rows) through `EventLog`
  (`PostgresEventLog`; written off the sweep thread through `QueuedEventLog`, a refused write counted by
  `BestEffortEventLog`); `CaptureStatus` through `StatusStore` (`PostgresStatusStore`, every market's row on one
  pooled connection: a batched upsert, then the gone markets deleted); `ConnectionStatus` (what counts as streaming — the belt's and the heal's one rule); and `LogLine` — the
  `WARN `/`ERROR ` tag a console line leads with.
- **`metrics`**: `CollectorMetrics` and `JobMetrics` (every series carrying `user`, `source` and `key`) and
  `LauncherMetrics` (`tradebench.launcher.children` by key and state, `tradebench.launcher.restarts` by key) — through
  the OpenTelemetry API only; their names are the contract `deploy/grafana/` reads.
- **`db`** — the shared JDBC plumbing alone: `Database` (the pool; Flyway migrates at connect), `Jdbc`,
  `PersistenceException` (the retryable taxonomy), `InstrumentIds`, `BarUpsert` (the one-minute bar's insert, which
  capture and the heal share) and `SingleInstanceLock` (one a key, on a dedicated non-pooled session). The migrations
  are `src/main/resources/db/migration`; the schema drift gate is `SchemaDriftTest`.

## Boundaries & data

- **The package boundaries are a test** — `ArchitectureTest` (ArchUnit, in the build; `docs/design/code-standards.md`
  says it in words): nothing depends on `app`; no package cycles; `belt`, `capture`, `heal` and `archive` independent
  of each other, save capture's two named uses of the belt (it implements `MarketTelemetry` and paces on
  `BackoffPolicy`); only `jobs` and `app` reach `heal` and `archive`; `db` and `events` use none of the collector's other
  packages; only `app` uses `metrics`; `core` and `ig-client` depend on nothing of ours.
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
