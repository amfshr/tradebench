# Multi-key collection: users, keys, jobs and streams

**Status: CLOSED** (2026-12-13). Resolves how the platform runs many users' IG keys and many markets per key, and
how the collector gets there before `control-service` exists. Decisions **D41** (users, keys and jobs) and **D42**
(the collector: a launcher per key, markets changed in place). Spawns **epic E10, multi-key collection**, and a scope
note for E9 (the user-facing pages).

## Why now

E1 closed again on 2026-12-13 after two months of unattended production capture: the belt, the heal, the archive, the
restore, the metrics — all proven live. Alex: "I think I'm in a justifiable position to start work on making sure it's
ready for multiple streams and users." The collector today runs one IG key, one market set fixed at startup, under a
global single-instance lock.

## Settled before the session

- **D16** — IG issues one API key per account; users' broker credentials become app-encrypted data, never env entries.
- **D31 / D32** — `control-service` owns the `control` database (users, roles, jobs); the collector never reads it — it
  is nudged on a Redis stream and fetches its job definitions, applying them by `(job id, version)`.
- **D17** — the schema is multi-job ready: `user` and `source` in every key; the archive laid out
  `<user>/<source>/<market>/<day>`.
- **B1's codebase review (2026-10-03)** — the collector exits the JVM on fatal conditions, so jobs co-hosted as threads
  would kill each other: one process per job is the isolation boundary. Gaps: the global lock; nothing runs N jobs.
- **IG's limits** (the broker playbook §6) — 40 subscriptions a connection (each market takes two: prices and candles —
  so 20 markets a key); extra connections to exceed it breach IG's terms; REST and history allowances per account.

## The survey, condensed

**Where to draw the isolation line.** One process hosting every key as threads is memory-cheap, but one key's fatal
fault — a native library, out-of-memory, the collector's own exit on a dead feed — takes every key down. One process
per key under a supervisor fails alone, at ~250 MB a key (the CPX22 fits ~8). The second is the standard shape when
isolation matters more than density, and it is what "one connection must not break another" requires.

**Changing a running stream.** Restarting a key's process to apply a change loses every market's ticks for the
restart's seconds, and ticks cannot be recovered — the heal refills whole minutes of bars from IG's history, never
ticks. There is no safe hour: markets trade at different times. Long-lived streaming systems reconcile in place —
subscribe what was added, unsubscribe what was removed, on the live connection — and the collector's transport already
does per-item subscribe and unsubscribe (built for the belt's surgical recovery).

## Rulings

From Alex, 2026-12-13, through the session ("does that make sense", "yes that looks right, go ahead and write up E10").

- **R1 — Users and keys.** Every user logs in (Cloudflare Access, invite-only: Alex admits users; anyone else who finds
  the page cannot sign up) and uploads their own IG keys: **at most one demo key and one live key per user** — IG
  provisions no more per environment. A key is used only by its owner. Users can **hard-delete** a key at any time; a
  live key's upload carries a warning (a live key is a trading credential — IG has no read-only key). Keys are a given:
  the platform's purpose requires them. → D41
- **R2 — Jobs carry a mandatory environment.** A job names `demo` or `live`, and the system sets up its streams (and,
  later, trades) against that environment's key. Demo jobs stream demo markets; live streams will feed a later service
  that applies the patterns and trades. → D41
- **R3 — Stream data is keyed on (user, source, market).** With one key per environment, the key *is* the source
  (`ig-stream-demo`, `ig-stream-live`) — the schema as it stands, no migration. → D41
- **R4 — Public means visible to every platform user.** An optional flag per stream; `control-service`'s read model
  shows a user their own data and everyone's public data. Two users streaming one market keep two copies. → D41
- **R5 — Quotas are the admin's.** A cap on streams per user (Alex, e.g. three; paid tiers a horizon idea), enforced by
  `control-service` when a job is saved. The collector enforces only IG's hard limits and refuses an invalid job
  definition (P9). → D41
- **R6 — A launcher runs one child process per key.** A separate small process in the collector's image (plain Java,
  no Spring, no Docker socket): it starts a key's child when the key gets its first job, stops it when the key's last
  job goes or the key is deleted, and restarts it **only if it crashes**. The single-instance lock moves from global to
  per key. → D42
- **R7 — Markets change in place, never by restart.** A key's child watches its own job definition and reconciles: it
  subscribes an added market on the live connection and unsubscribes a removed one; the other markets are never
  touched. The heal observes per market, so a market added at 14:32 is not owed a morning. The one restart is a key
  itself changed or deleted — rare, the user's own action, and only that key's markets. (Alex corrected the first
  strawman, which restarted on any change: "restarting the child process will cause the other market to miss data";
  and "the heal doesn't cover seconds, only minutes".) → D42
- **R8 — Each key heals and archives its own data,** inside its child, on the daily schedule as today, spending its own
  key's IG history allowance and writing under its own `<user>/<source>` archive prefix. → D42
- **R9 — Jobs come from a source behind an interface:** a local file now, `control-service`'s nudge and fetch (D32)
  when E9-T8 lands — the file slots out. Until then one env file per key on the box holds the credentials; the job
  file names the key and never holds a secret. → D42
- **R10 — Monitoring: Grafana is the admin's; the user pages are E9's.** Two Grafana dashboards for Alex — an
  overview (every running key, its markets, last-tick ages, heartbeats, restarts) and a lookup (by user, key or market)
  — fed by a per-stream metric and the launcher's health; one healthchecks.io check for the launcher, per-key liveness
  in Grafana. Each user's own page — their jobs, writing new jobs, managing keys, the platform data shared with them,
  downloads — is E9's priority once `control-service` exists. → D42, and E9's scope

## Spawned work

**Epic E10 — multi-key collection** (the board): T1 collector correctness (B31, B32) · T2 several markets on one key at
startup (NASDAQ — B30; B17) · T3 the job model and its source · T4 live market add and remove on a running key · T5 the
launcher · T6 per-key observability · T7 tick retention in Postgres (B33, triggered by NASDAQ) · T8 release `v0.3.0`
with two keys and a market added mid-session. B1's remainder folds into T3–T5.

**E9's scope note:** the per-user pages (jobs, keys, shared data, downloads) and quotas are the priority when E9 resumes;
another user joining cannot be tested before `control-service` exists.

## Illustrative (not committed)

```yaml
# the job file the source reads until E9-T8 (no secret in it: a key is named, its credentials are an env file)
jobs:
  - id: 1
    version: 3
    user: platform
    environment: demo
    key: platform-demo          # → /etc/tradebench/keys/platform-demo.env
    markets: [IX.D.DAX.DAILY.IP, IX.D.NASDAQ.CASH.IP]
    public: true
```
