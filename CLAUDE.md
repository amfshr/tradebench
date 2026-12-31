# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What Tradebench is

A multi-user web platform for the full algorithmic-trading pipeline — data collection →
charting/exploration → strategy DSL → backtesting (visual + jobs) → paper/demo/live bots with
risk management and analytics. **Backtest-first, live-last**; the product thesis is *compressing
the loop between idea and verdict*. Owner/admin: Alex (SWE); future users: his brother and Dad
(a returning strategy author whose models must slot in as data, never as platform code).

**Status: building.** Requirements complete; the DSL's core semantics are ruled (D7–D9,
design session 2026-09-27); the AI operating framework (E0) is in place. Epic 1 (the 24/7
collection service) is complete (2026-10-31) — T1–T16 done (foundations, IG client,
streaming, Postgres persistence, a sink that holds through database blips, the resilience belt
hardened through every finding of its independent review, proven against real captured outages on
a replay rig in acceptance mode and re-reviewed as a whole, the `platform` user, and the daily heal
and Parquet archive, the first live weekend's fixes, and the deploy — production on IG demo since 2026-10-18 on a Hetzner box, archiving to R2, and the shadow-diff week: Tradebench is the primary capture, the Python prototype retired, D36; and the collector's metrics and Grafana dashboards, `v0.2.0` deployed 2026-10-31). E0 (the AI
operating framework) is complete too (2026-11-22: G1 enforced by machine, the contract reviewed, D38), and the
one-month review ruled D39–D40 (dumps leave the ticks to Parquet; NASDAQ next; per-second derived from ticks). E1 closed again
2026-12-13 with **T17** (tick-free dumps and a restore drilled on production, counters at zero, `v0.2.1` live).
The multi-key design session the same day (D41–D42) gave **E10, multi-key
collection**: one process per IG key under a launcher, markets changed in place, jobs from a file now and
`control-service` later. **E10-T1** (PR #36: IG's empty candle no longer fails a heal; malformed updates recorded as events),
**E10-T2** (PR #37: NASDAQ beside the DAX on one key; a quarantined market stops observing, B17) and **E10-T3** (PR #38:
what a key streams comes from `streams.yaml` behind `StreamSource`; the shared stream contract lives in `core.streams` —
`MarketStream`, `StreamCatalog`, `KeyAssignment`) are done and live in `v0.2.4` (deployed 2026-12-15). The tick store is
ruled D43 (Parquet in object storage is the record; DuckDB reads it). **E10-T9** (PR #39, #40: the lake in its own
bucket, `user=<id>/feed=<feed>/market=<epic>/date=<day>/`; the dumps in a backup bucket under `postgres/<database>/`)
is done and live in `v0.2.5` (deployed and the archive moved 2026-12-19). **E10-T10** (PR #41, D44: `Main` split into
`CollectorConfig`, `ApiKeyCapture`, `Workers`, `ConsoleLog`; the jsonl sink retired) is merged as `v0.2.6`, deployed midweek
after Monday 2026-12-21's archive check. **E10-T4** — live market add and remove, quarantine re-admission, B14, B34; the heal's *owed* apart from *observed* — is
done (PR #42, merged 2026-12-21; ships in `v0.3.0`), and **D45** sets the control-plane pattern (control-service owns desired state; each service is
nudged, fetches its slice and reconciles; market data read directly); the rest
of E10 (T4–T7) ships as one release, `v0.3.0` (T8). **E10-T5** — the launcher: one collector process a key, a crash back-off, each child its own key's credentials
alone (nod R1–R11); a key IG refuses parked, not retried on the back-off (B48) — is done (PR #43, merged 2026-12-22; ships in `v0.3.0`).
**E10-T6** — per-key observability: a `key` label on every collector series, the launcher's health as metrics, three
Grafana dashboards (overview, lookup, operations) — is done (PR #44, merged 2026-12-23; ships in `v0.3.0`). **E10-T7** — 14 days of
ticks in Postgres, a day past the window pruned only once its archived file is read back (D46); the archive streamed — is
done (PR #45, merged 2026-12-26; ships in `v0.3.0`). **E10-T8** — `v0.3.0` — started 2026-12-26, its nod ruled: straight from `v0.2.5`, the IG live
key beside the demo key, deployed Sunday 2026-12-27 (`docs/operations/2026-12-27-v0.3.0-deploy.md`). After a week's watch: B46.

## Read-first order

1. `docs/inherited/product-requirements.md` — **the PRD.** Product truth: vision, principles
   P1–P10, the platform surface, phasing, open questions. Cite principles by number.
2. `.claude/tasks/board.md` — the board: the single source of truth for epics/tickets. GitHub is
   for PRs only, never issues.
3. `docs/decisions.md` — this repo's decision log (why + status). Add to it when a real decision
   lands; never re-litigate silently. Design truth: `docs/design/sessions/` (dated answered
   records) and `docs/design/` (enduring technical specs).
4. `.claude/ai-framework.md` — **how AI works here**: roles (Claude proposes, Alex rules),
   guardrails G1–G9, session protocols, directory standard, and the agents/skills inventory.
5. For anything IG or engineering-doctrine: `docs/inherited/ig-broker-playbook.md` and
   `docs/inherited/prototype-engineering-playbook.md`. For why a prototype decision does/doesn't
   apply here: `docs/inherited/decisions-triage.md`.
6. `docs/README.md` — the documentation map: the product overview (`docs/product/`), the
   teaching book (`docs/field-manual/` — jargon + code paths + scars, per chapter), and reference
   digests. Human-readable docs live there; keep them true when the code they cite moves.

`docs/inherited/` is a **read-only snapshot** of the Python prototype's seed pack (2026-09-25).
Do not edit it; supersede it in this repo's own docs. Links inside it that point outside the
pack refer to the private prototype repo (`FisherNE/ig-algorithmic-trader`) and won't resolve
here.

## Load-bearing principles (PRD §4 — the short form)

P1 backtest-first, live-last · P2 immutable strategy identity (any tweak = a new strategy;
results never conflated) · P3 no look-ahead, ever (compile-time rejection) · P4 internal trade
management (broker orders are clamped failsafes, never the mechanism) · P5 the DSL is the
product's ceiling (power > hand-holding) · P6 implement the superset, degrade implicitly to the
simple case · P7 decoupling is a means (deployable-artifact boundaries; the collection service
stands alone) · P8 data collected forever, source-attributed always · P9 fail closed, fail loud
(digest email absence = alarm) · P10 surface indicators, never gate the user.

## Engineering conventions

- **Java 25, Gradle multi-module**; Spring Boot for the HTTP services only (`control-service`, E9) — never in
  libraries, and not in the collector (D33: it needs no framework); **React/TypeScript** in
  `web/` with its own toolchain (`web/docs` = the docs site; `web/platform` = the future SPA). PostgreSQL via Flyway migrations. Redis Streams for
  inter-service messaging (provisional — decisions.md D4). Docker; Linux targets only.
- **Injectable clocks everywhere**; distinguish monotonic/awake time from wall time. Business
  logic on in-memory state; the DB is downstream of decisions, never upstream.
- Language/stack conventions: `docs/design/tech-notes.md` — Java 25 LTS feature policy,
  **JSpecify `@NullMarked` packages from birth** (D14), BigDecimal-for-prices, dependency
  policy. System shape: `docs/design/architecture/README.md`.
- **Code standard (G9):** `docs/design/code-standards.md` — javadoc on contracts, inline comments only for what the code
  can't show, **no ticket or decision references in code**, names that read out of their package, ~300-line classes,
  packaged by feature with the boundaries tested (D48, D49).
- **Logs follow D37** (a `WARN `/`ERROR ` tag via `LogLine`, a line per meaningful outcome, no `.env` value in a
  line); metrics through the OpenTelemetry API only (tech-notes §7).
- Cheap work only on transport callback threads; queue the rest. At-least-once consumers,
  idempotent by key, ack-after-apply.
- **User and data-source are first-class dimensions in every schema/API from day one** (the
  platform runs as the `platform` user — the admin-owned platform tier's owner, D31 — until login lands).
- **Testing doctrine** (engineering playbook §2): every new behavioural test is
  mutation-verified (apply the exact break it exists to catch → red); anchor expectations
  independently of the code under test; golden bytes for wire contracts; fail-closed paths get
  failure-mode tests; boundary equalities get exact tests.
- **Config discipline:** no code defaults for anything machine-specific; secrets in env files
  beside config, never committed; every CLI/job names its instance before acting.

## Ways of working

- Work is tracked on `.claude/tasks/board.md` (see `.claude/task-workflow.md`). Tickets carry a
  DoD; don't add scope; surface `Decision: (TBD)` items instead of implementing past them.
- Session protocols are project skills: `/sanity-lap` (cold start), `/design-session` (design
  deep-dives), `/start-ticket` (build work). Project agents: `doctrine-reviewer` (pre-PR),
  `seed-pack-librarian` (prototype knowledge). Contract: `.claude/ai-framework.md`.
- **PR-only to `main`** with CI green. The one exception: documentation-only changes may go
  direct to main.
- This is a **public repository**. Never commit credentials, `.env*`, or **strategy
  definitions** (real strategy content lives only in deploy config/DB — the two things that must
  never leak). Example/teaching strategies are fine. **Everything in `.env*` is sensitive by
  definition** — URLs, usernames, account ids, instance names included, not only secrets: it is
  in that file because it is personal. Tests, fixtures and docs use synthetic values of the same
  shape (G1; the doctrine reviewer's `.env` leak check).
- Commit style: `<area>: <emoji> <summary>` (inherited habit — e.g. `docs: 📈 …`,
  `collection: 📡 …`).
- **Turn on the G1 hook once per clone:** `git config core.hooksPath .githooks` (needs `gitleaks`). It refuses a
  commit carrying any local env value or credential shape; CI scans the whole history with the same rules
  (`.claude/ai-framework.md` §2, Enforcement).
