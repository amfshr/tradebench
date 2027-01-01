# CLAUDE.md

Guidance for Claude Code when working in this repository.

## What Tradebench is

A multi-user web platform for the full algorithmic-trading pipeline — data collection →
charting/exploration → strategy DSL → backtesting (visual + jobs) → paper/demo/live bots with
risk management and analytics. **Backtest-first, live-last**; the product thesis is *compressing
the loop between idea and verdict*. Owner/admin: Alex (SWE); future users: his brother and Dad
(a returning strategy author whose models must slot in as data, never as platform code).

**Status: building.** Requirements complete; the DSL's core semantics are ruled (D7–D9). **E0** (the AI operating
framework, D38) and **E1** (the 24/7 collection service — streaming, Postgres, the resilience belt, the daily heal and Parquet
archive, the deploy, metrics and dashboards) are complete. **E10, multi-key collection** (D41–D46), is closing: `v0.3.1` has been live on
the production box since 2026-12-30 — a launcher runs one collector process per IG key (the demo key and Alex's live key),
each key's markets read from `/etc/tradebench/streams/streams.yaml` and changed in place, 14 days of ticks in Postgres with
older days only in the Parquet lake (D43), per-key metrics and three Grafana dashboards. It closes before `v0.4.0` deploys, once
`v0.3.1` has run a full trading session. **E11, the readable collector** (D48–D50), is built and releases as `v0.4.0`
(T7): the collector packaged by feature with its boundaries pinned by an ArchUnit test, its largest classes split, and the
code standard (G9) applied — no history in code comments, names that read out of their package; the release is proved
locally on the demo key first, local being the only staging (D50). Next: **E12** (the docs overhaul), B51, then
`control-service` (E9, D45's control-plane pattern); **E13** (the pipelines) after E12. The board holds the history; this paragraph only the
state.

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
