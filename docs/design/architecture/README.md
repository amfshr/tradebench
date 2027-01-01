# Tradebench Architecture

> **What this is.** The living architecture document — context → containers (deployables) →
> components (per module) → key behaviours, C4-style. It describes **what exists now** and
> the **E1 target shape** it is growing into; horizon epics (E4+) appear only as reserved
> seats. **Keep-current duty:** update this doc at the close-out of any ticket that changes
> the system's shape (new module, new deployable, new boundary, changed dataflow). Rulings
> trace to `docs/decisions.md`; deep design history to `docs/design/sessions/`.
>
> Status: v4, 2027-01-01 — the collector as built in `v0.4.0` (the launcher, one collector
> process a key, the streams file, the daily heal, archive and prune; packaged by feature, D49); the control plane is design.
>
> **The system level:** [the platform](platform.md) — every deployable, what each owns, and
> identity at three levels (people, services, database roles).
>
> **Per-module reference:** the [component reference](components/README.md) has a spec page
> per built module (core · ig-client · market-data-service) — the lookup companion to this
> overview and to the Field Manual's narrative (D22).

## 1. Context — who and what Tradebench talks to

```mermaid
flowchart LR
    subgraph users [Users]
        A[Alex — builder/admin]
        R[Dad — strategy author]
        B[Brother]
    end
    TB["Tradebench platform\n(this repo)"]
    IG["IG Markets\nREST + Lightstreamer"]
    DB2["Databento\n(platform datasets, E4-era)"]
    OS["Object storage — Cloudflare R2\n(the Parquet lake; the nightly dumps\nin their own backup bucket)"]
    MAIL["Email\n(digest + serious alerts — sent by the\noperator console, E9; D30)"]
    A & R & B --> TB
    TB <--> IG
    DB2 -.-> TB
    TB --> OS
    TB --> MAIL
```

The platform is provider-agnostic (D5): IG is the first integration, never the identity.
Every series knows its source; user + data-source are first-class dimensions in every
schema/API from day one (the platform runs as the `platform` user — the admin-owned platform tier's owner, D31 — until login lands, PRD §2).

## 2. Containers — deployables and the artifacts they're built from

```mermaid
flowchart TB
    subgraph libs [Library jars — no framework, no deploy of their own]
        CORE["core\ndomain types + clock SPI\n+ the stream contract\n(event-stream SPI parked to E3)"]
        IGC["ig-client\nIG REST session/pricing\n+ Lightstreamer wrapper"]
    end
    subgraph apps [Deployable apps]
        MDS["market-data-service\na launcher + one plain Main a key, 24/7\nthe data plane — D2: ships first; no Spring (D6)"]
        CTL["control-service\nSpring Boot (E9, D31)\nthe control plane: users · roles · jobs · settings;\nread model over market_data; digest + alerts"]
        FE["web/\nReact/TS apps — docs site live (E2),\nweb/platform: the one platform SPA (D31)"]
    end
    PG[(PostgreSQL\nFlyway-migrated — T4)]
    IGX["IG Markets"]
    OSX["Object storage"]
    RD[(Redis Streams\nthe nudge — D4, D32)]
    MDS --> CORE
    MDS --> IGC
    MDS --> PG
    MDS <--> IGX
    MDS --> OSX
    CTL --> PG
    CTL --> RD
    RD -.->|nudge| MDS
    MDS -.->|fetch the job (internal API)| CTL
    FE -->|JSON API, behind Cloudflare Access| CTL
```

**Dependency rules (enforced from commit 1, build plan §2; the first pinned since E11 by the collector's ArchUnit
`ArchitectureTest`):** `core` and `ig-client` depend
on **nothing of ours**; apps depend on libraries, never sideways on other apps; `ig-client`
stays **framework-free** (its consumers include the future OMS, the simulator's contract
tests, and throwaway CLIs — none should drag Spring in). Reserved module seats for later
epics: `indicator-lib`, `strategy-dsl`, `engine`, `execution-oms`, `ig-simulator`,
`backtester`, `workbench`.

**Runtime posture (T7):** one `docker compose` stack (`deploy/compose.prod.yaml`: the collector's
container — the launcher and one collector process a key — `postgres:16` and `redis`; `cloudflared` and
`control-service` join at E9) on one Hetzner box; the nightly `pg_dump` is the host's
(`deploy/backup.sh` on a systemd timer) → the backup bucket. One environment, production — streaming an IG
demo key and an IG live key side by side — its image built on a release tag and deployed by
`deploy/deploy.sh`; the collector outbound-only (IG, the database, the OpenTelemetry export and the
dead-man ping — D33); Linux containers only, never Windows.

**Database topology (D17):** one Postgres *instance* per environment (the repo's `compose.yaml` for
dev; `deploy/compose.prod.yaml` on the box); one *database* per service
(`market_data` now — cross-database queries are impossible in plain Postgres, so ownership
is engine-enforced); the `market_data` DB doubles as a **published read-only data product**
(schema = versioned contract, CI drift gate) for bulk consumers like the backtester, while
all non-data-product integration goes via events (D4). Writes: owner only, always.

## 3. Components

### 3.1 `ig-client` (state: built — session, REST and streaming)

| Package | Components | Responsibility |
|---|---|---|
| root | `IgEnvironment`, `IgCredentials` | one flag picks env (base URL + credential prefix); env-var loading fails naming the missing key; regexes enforced; secrets masked in `toString` |
| `error` | `IgErrorClass`, `IgErrorClassifier`, `IgErrors`, exceptions | the §1.6 taxonomy: FATAL_CONFIG (stop — lockout risk) vs RETRYABLE (rebuild fixes); session-dead is a **context** handled by the session manager, not an enum value |
| `http` | `HttpCall`, `HttpResult`, **`HttpTransport`**, `JdkHttpTransport` | **the wire seam** — the app injects the transport and may decorate it (retries, circuit breaker); timeouts injectable, library defaults 10s/30s |
| `session` | `IgSessions` (the seam), `IgSessionManager`, `LoginRateGate`, `IgSession`, `IgTokens`, `IgAccount` | login → switch → token re-read (§1.1); validate-before-relogin (§1.2); 61s stagger on monotonic clock |
| `rest` | `IgRestClient`, `RequestPacer`, price/market records | paced REST — a conservative 10/min start, then the budget discovered from `GET /operations/application` v1 (`ApplicationAllowance`, our key only); v3 market details + dealing rules; prices last-N and dated minute ranges (the heal's), keyed on `snapshotTimeUTC` only, an empty candle reported apart (`EmptyCandle`), allowance parsed |
| `time` | `Sleeper` | injectable sleep seam; monotonic time enters as `LongSupplier` |
| `stream` | **`StreamTransport`**, `LightstreamerTransport`, `IgStreamClient`, `IgStreamSession`, `StreamParsers`, DTOs | the stream seam (simulator seed) + LS impl; subscribePrice/subscribeChart1m as separate capabilities (pairing is service policy), unsubscribe for a market removed in place; pure never-throw parsers, sealed-only candles, malformed counted |

**Resilience split (settled with Alex, 2026-09-27):** *IG-semantic mechanism* lives in this
library (pacing, login stagger, taxonomy, dead-socket retry-once later) because every caller
needs it to stay inside IG's rules; *policy* (backoff ladders, retry ceilings, circuit
breaking) lives in the consuming service — T5's supervisor is the domain-tuned circuit
breaker, and generic breakers compose as `HttpTransport` decorators without library changes.

### 3.2 `core` (state: domain, time SPI and the stream contract live; event-stream SPI parked to E3)

Live: `core.domain` — sealed `MarketEvent` (`Tick` | `Bar1m`), bid+ask OHLC with the
per-field `mid()` (D15d), `dataTime` = causality stamp (D38); `core.time` — Clock SPI
(monotonic + wall, injectable) + `SystemClock`; `core.streams` — the stream contract
(`MarketStream`, `StreamCatalog`, `KeyAssignment`): what a stream is and the rules every stream
keeps, shared by whoever saves streams and whoever runs them. Parked (Alex, 2026-09-28): the
event-stream SPI — designed at the E3 engine session against
`docs/inherited/ideas/event-source-and-clock-model.md` §8 (pull vs push, tick/bar
tie-break, seek/stepBack, forming bars, series-store interplay); T3's push placeholder had
zero consumers and contradicted the idea doc's pull leaning.

**Event model — three consumer shapes, no conflict:** the *engine feeder* is one
dataTime-ordered stream of mixed events so tick/bar interleaving and tie-breaks are
defined once, identically live and in replay (idea doc §7 parity — E3-era); *readers*
(DSL, indicators, charts) never see a stream — they read the always-current, typed,
by-time series store (Layer 1, `step ≡ seek`); *transport* splits by criticality (bars
unbounded and sacred, ticks shed-oldest and counted — `capture.Buffers`, live today).

### 3.3 `market-data-service` (state: live in production, one collector process a key under the launcher)

The pipeline (T3→T6), with the **anti-corruption boundary** at its entry: an adapter maps
IG-shaped DTOs to `core` domain types, stamping **user + source** exactly once — nothing
downstream ever sees an IG shape.

```mermaid
flowchart LR
    LS["Lightstreamer callbacks\n(IG's thread — cheap work ONLY)"] -->|parse to DTO, enqueue| Q
    subgraph Q [Queues]
        QB["bars: unbounded\n(never dropped)"]
        QT["ticks: bounded 100k\n(shed-oldest, counted)"]
    end
    Q --> CONS["Consumer thread\nIG DTO → domain Bar/Tick\n+ user + source stamp"]
    CONS --> W["Writer\nbatch upserts, idempotent by key,\nack-after-apply"]
    W --> PG[(Postgres\n14 days of ticks)]
    SUP["Supervisor + watchdog (T5)\nreconnect ladder, staleness,\ngap rows"] -.-> LS
    HEAL["Daily jobs (T6, D6 amended)\nheal → Parquet archive → prune\n+ an audited job_runs row"] --> PG
    HEAL --> OS["Object storage"]
    PG -.-> CONSOLE["Operator console (E9, D30)\nreads capture_status, bar_gaps, job_runs;\nsends the digest + alerts (absence = alarm, P9)"]
```

Startup takes the key's single-instance **advisory lock** before any IG contact (no persistence ⇒
do not run). The DB is downstream of decisions, never upstream (golden rule 4).

In the container the **launcher** (`app.LauncherMain`, `launcher.Launcher`) runs this pipeline once
a key: one collector process for each key the streams file names, each given only its own key's
credentials file and the instance `<box instance>-<key>`, a crashed child restarted on a back-off (5 s
doubling to 5 minutes), a key IG refuses parked rather than retried. A key's markets change in place:
each process re-reads its streams every 30 s and `streams.StreamReconciler` hands the difference to the
supervisor, which subscribes an added market and unsubscribes a removed one on the live connection; an
owner or environment changed is the launcher's restart.

**The code is packaged by feature** (D49, E11): `app` the entry points and wiring alone, then `launcher`, `streams`,
`capture` (the pipeline above and its gap detection), `belt` (the resilience belt), `heal`, `archive` and `jobs`, over
`events` and `db` (the shared JDBC plumbing), with `metrics` above the features it reads; each feature's Postgres adapter
beside its port. `ArchitectureTest` (ArchUnit, in the build) pins the boundaries — no cycles, the four features `belt`,
`capture`, `heal` and `archive` independent of each other but for capture's two uses of the belt — and the
[component page](components/market-data-service.md) has the map class by class.

### 3.4 The app's trajectory — from capture runner to the stream-jobs service

The streams-file-configured collector is deliberately the **degenerate case** of the PRD
§5.1 product: users will configure *stream jobs* (provider · account · market · window ·
desired timeframes), view and manage them over REST, and consume the data live and in
backtests. Each element already has its seat:

| Config-screen concept | Where it lands |
|---|---|
| `provider: ig` (later Databento) | the seam story — nothing above `StreamTransport`/`HttpTransport` knows IG; a second provider is a second adapter family writing to the same schema under its own `source` |
| `account` | per-user broker credentials are *data* (D16 §4: encrypted rows, E8) — a job references a credential id, never embeds one |
| `market`, `timeframes: [ticks, 1m, 10m]` | capture stays atoms (ticks + 1m, D15); a job's timeframe list records **desired outputs** — higher TFs derive from healed 1m, never stream separately |
| `start/end time` | playbook §4.4 windows (market properties + job windows) — not built: every market streams around the clock and IG's deal flag says when it is open |
| jobs CRUD + status over REST | `control-service` owns the jobs table in the `control` database and the REST surface (D31); the collector learns by **notify, then fetch** (D32): a nudge on Redis Streams, the definition fetched from the control service's internal endpoint, applied idempotently by `(job id, version)` — the streams file behind `streams.StreamSource` becomes "fetch the key's streams", and the reconcile that applies them in place stays; the launcher already runs one process a key |
| multi-user attribution | physically present on every row since V1 (`user_id`, `source_id`) — each stream names its owner (`platform` today, D31) |
| serving live + backtests | D17: `market_data` is the published read product; D4 events when the first live consumer arrives |

Nothing in E1's build closes a door on this; the door-openers (dimensions from V1,
capability-split subscriptions, provider seams, composition-root `Main`, `CaptureAssembly`
as one key's unit, the `StreamSource` seam) were chosen for it. The jobs model + REST surface is E9's command-plane
ticket (D32; backlog B1's control half); the collector never gets Spring (D6 amended) — this
section exists so the trajectory stays in view.

### 3.5 Serving the data outward — the fan-out plan (provisional until the first consumer)

The capture pipeline (Buffers → Pump → CaptureStore) is deliberately **not** the
distribution mechanism — it is the get-it-off-the-socket-durably mechanism, single-consumer
by design. Distribution starts *after* durability, in three consumer shapes (§3.2 note):

1. **Backtest bulk reads** — read `market_data` directly (D17: the DB *is* the published
   read product, via a read-only role, T6 design item). Backtests want the healed,
   canonical record, which only exists post-heal (T6) — a streaming path would serve them
   worse, not better.
2. **Live consumers** (dashboards, live/paper bots) — D4 events (Redis Streams,
   provisional). The tee point is the **CaptureStore seam**: a composite store —
   persist leg first, then a best-effort publish leg — so the pump, queues, and
   ack-after-apply chain are untouched. **Persist-then-publish is the invariant**: the
   stream must never advertise an event the database could lose in a crash. Publishing is
   at-least-once; consumers are idempotent by key (already platform doctrine). Cost: a
   consumer's latency includes the pump's write cadence (ticks batch at 500 a flush) — fine
   for charts and analytics; if a consumer ever needs sub-batch latency, that is a new
   requirement to rule on, not a silent tee-relocation.
3. **Continuous backtest / catch-up ("follow")** — replay-then-tail: bulk-read the DB to a
   watermark, subscribe the live stream from it, dedupe on the natural key where they
   overlap. The engine-side contract (one deterministic time-ordered feed) is the parked
   E3 event-model design.

None of this is built in E1 (P7: the collection service stands alone; D4: the bus is built
when its first consumer exists). This section exists so the current shape is read as the
capture stage of a fan-out, not as the whole pipeline.

## 4. Key behaviours

### 4.1 Session bring-up (implemented, T2)

```mermaid
sequenceDiagram
    participant S as market-data-service
    participant M as IgSessionManager
    participant IG as IG REST
    S->>M: current()
    M->>M: LoginRateGate (≥61s since last fresh login)
    M->>IG: POST /session (v2)
    IG-->>M: 200 + CST/XST headers (lands on PREFERRED account)
    alt preferred ≠ configured account
        M->>IG: PUT /session {accountId, defaultAccount:false}
        IG-->>M: 200 + REFRESHED CST/XST (re-read, or refuse loudly)
    end
    M-->>S: IgSession(tokens, accountId, lightstreamerEndpoint)
    Note over S: T3: LS setUser(accountId), setPassword("CST-…|XST-…"), connect, subscribe
```

After any failure: `afterFailure()` → cheap `GET /session` validation → reuse if alive;
fresh login only when tokens are genuinely dead (IG's login cache serves stale tokens to
rapid re-logins). Fatal-config errors stop immediately — no retry storms into a key lockout.

### 4.2 Failure & recovery ladder (T5 target, playbook §3)

Transient blips → Lightstreamer auto-reconnect (observed only) → supervisor rebuild with
backoff (`1.0·2^(n-1)` ±50% jitter, cap 60s, floor 5s; give-up once ten rebuilds connected and
none streamed, or failures outlast a 10-minute budget — `FEED_DEAD` and an exit the launcher restarts) →
stuck-substate escalation (WILL-RETRY 120s / TRYING-RECOVERY 300s, monotonic clock) →
staleness watchdog (tick-silent 90s; bar-silent-while-ticks-flow 210s; market state from the
stream's `DLG_FLAG`, no calendar) → witness-rule quarantine when multi-market (a quarantined
market retried after an hour, doubling to a day). All pure
logic on injectable clocks returning *values* the service executes.

### 4.3 Daily completeness cycle (E1-T6, D6 amended)

A plain scheduled executor in each key's collector process (no Spring), waking every five minutes:
each market's UTC day — every market the key owed that day, read from the record — is due ten minutes
after it ends. **Heal**: every minute is classified open,
closed or unknown from IG's own recorded flags and the collector's boots (no hand-kept calendar —
D25 amended); the missing open-or-unknown minutes are asked of IG's REST history by gap-sized dated
requests (read in the account's zone, every candle checked against the UTC window), written under
the environment's REST source (P8), and each gap row closed `healed`, `tickless_at_source` or
`closed_at_source` (ticks are stream-only, never "healed"). **Archive**: the day as two Parquet files
in an S3-protocol bucket at `user=<id>/feed=<feed>/market=<epic>/date=<day>/`, a manifest row in
`archives` each with its digest and row count. **Prune**: Postgres keeps 14 days of ticks; a day past
that has its ticks deleted only once its archived file is fetched back and its digest and count agree.
An audited `job_runs` row per phase per attempt, clean or not. Field Manual chapter 12. **No email from
this service** (D30, 2026-10-11): the digest and every alert are the operator console's (E9), read
from `job_runs`, `capture_status` and `bar_gaps` — the digest's content proves the collector lived,
its own absence alarms the reporter (P9). Until E9 is deployed, the row and the heartbeat are
checked by hand each evening.

## 5. Frontend (shape reserved)

React/TS apps in `web/`, own toolchain (D3/D18); backend does the work, streams data to a
thin visual client (PRD §10). First resident: the **E2 docs site** (D11 — markdown stays the
write model; the app renders the read model). **The platform is one front end** (D31):
`web/platform` serves every platform page with a role-gated admin area (the operator console,
E9's first vertical slices), behind Cloudflare Access, over `control-service`'s JSON API.
Component/state/dataflow documentation gets its own section here when E9's slices cut
tickets — same keep-current duty as the backend.

## 6. Platform integration & security posture (agreed 2026-09-28)

- **Edge identity, then tokens — credentials never travel** (now D32). Nothing platform-facing is
  internet-reachable except through an identity-aware edge (Cloudflare Access; PRD §9's
  edge-gating). The edge authenticates the user once; `control-service` verifies the Access
  assertion on every request and maps it to a user and role in `control` — no self-minted user
  token until a client exists that cannot pass through Access; no service ever sees or forwards
  a password, and a user's token is never forwarded between services (the actor travels as a
  claim in a service-signed message). Broker credentials never travel at all (D16 §4: encrypted DB data,
  decrypted only inside the service that talks to the broker). Identity moves; secrets
  stay put.
- **Service-to-service trust ladder** (D32): single-host compose → private Docker network (only
  accepted apps, by construction, zero cert ceremony) → service JWTs or mTLS from an internal CA
  when a second HTTP service exists → Tailscale between boxes if multi-host ever comes. Each rung
  is adopted when its trigger arrives, never before (£20/mo + minimal-maintenance NFRs). Commands
  to the collector are **notify, then fetch** (D32): a nudge on Redis Streams, the definition
  fetched from `control-service`; the collector never reads another service's tables.
- **Live data sharing = single writer + published events (D4).** The collection service
  remains the sole writer of the capture record and, when the first second consumer
  exists, additionally publishes ticks/sealed-bars to Redis Streams under explicitly
  schema'd contracts; consumers follow the standing contract (at-least-once, idempotent by
  key, ack-after-apply). The publisher is a `capture.CaptureStore` fan-out — built when a real
  consumer arrives, not speculatively.
- **The collection service needs no inbound at all** (outbound-only: IG, its database, Redis,
  the control service's internal endpoint, the OpenTelemetry export and the dead-man ping —
  D33) — its deploy posture is firewall-closed regardless of the edge story.
- **Jobs:** operational jobs are in-process scheduled tasks with audited `job_runs` rows (D6,
  amended 2026-10-15: a plain scheduled executor, no Spring in the collector); compute jobs
  (backtests) are E3-era job-runner work — deliberately no shared framework.

## 7. Cross-cutting rules

- **Injectable clocks everywhere**; monotonic (`nanoTime`-style) vs wall time explicitly
  split — the sleep/freeze discriminators depend on comparing them.
- **UTC in storage, always**; local wall-clock window conversions happen in code at
  check-time, never in config or stored data.
- **Exact decimals** (`BigDecimal`, wire scale preserved) through the whole data path (D36).
- **User + source dimensions** stamped at every system boundary.
- **Fail closed, fail loud** (P9): missing config names the key and stops; ambiguous wire
  data is refused, never guessed; quiet is healthy, silence where noise is expected is an
  alarm.
- **Null-safety**: JSpecify `@NullMarked` packages from birth; `@Nullable` = genuine domain
  absence, never a substitute for validation (D14, tech-notes §3).
