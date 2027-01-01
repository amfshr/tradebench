# Tradebench Decision Log

> One entry per real decision: the choice, the **why**, and a status (Accepted / Provisional /
> Open). Inherited principles are NOT re-recorded here — they live in the PRD (P1–P10) and
> `docs/inherited/decisions-triage.md` (45 prototype decisions triaged carry/lesson/re-decide/
> retire). This log records decisions made in **Tradebench's own context**, starting at D1.

---

## D1 — Inherit by seed pack, not by port — **Accepted** (2026-09-25)

`docs/inherited/` is a read-only snapshot of the prototype's seed pack (PRD, grill records,
playbooks, triage, matured ideas). Tradebench adopts its *lessons and principles*, never its
code. Supersede inherited docs by writing Tradebench docs, not by editing the snapshot.
**Why:** the prototype proved concepts and banked scar tissue; porting Python would import its
structure along with its lessons, which is exactly what the rebuild exists to avoid.

## D2 — Deploy-first: the collection service ships before anything else — **Accepted** (2026-09-25)

The first built and cloud-deployed artifact is the standalone market-data collection service
(IG client + provider port + streaming app + the daily heal→Parquet-archive→digest cycle),
running 24/7. **Why:** data is the only asset the calendar destroys — every unstreamed week is
gone forever (ticks are unrecoverable from IG REST); everything else waits better than data
does. The Python appliance streams in parallel as the shadow-diff oracle. (PRD §7/§11.)

## D3 — One public monorepo, frontend included — **Accepted** (2026-09-25)

`github.com/amfshr/tradebench`: Gradle multi-module Java services + `frontend/` (React/TS, own
toolchain). **Why:** single-checkout context for AI-assisted development, atomic cross-boundary
PRs, one portfolio repo; the frontend has no independent release cadence. Extraction later is
cheap if ever earned. Public = free branch protection + portfolio; the only unpublishables are
credentials and strategy definitions (PRD §9).

## D4 — Messaging: Redis Streams by default; Kafka is a gated re-decision — **Provisional** (2026-09-25)

Inter-service messaging starts on Redis Streams (prototype-proven; fits the ~£20/mo and
minimal-maintenance NFRs). Event contracts are explicitly schema'd so a later Kafka migration is
mechanical. **Re-decide when:** service count, retention needs, or throughput actually demand a
log-structured broker — not before. (Triage: prototype D8.)

## D5 — The name: Tradebench — **Accepted** (2026-09-25)

Not broker-linked (provider identity is abstracted from product identity); lives under
`amfshr.dev` (`tradebench.amfshr.dev`). **Why:** it names the product's centrepiece — the bench
you work at (charts, backtests, the workbench). Collision check done: nearest existing
"TradeBench" products are a manual trading journal and small tools — acceptably sleepy for a
personal product in its own namespace.

## D6 — Daily completeness job is a plain scheduled task, not Spring Batch — **Accepted** (2026-09-25)

The end-of-day cycle (1m-bar REST heal → Parquet export to object storage → digest email) runs
as a Spring `@Scheduled` task writing an audited `job_runs` row on every run, clean or not.
**Why:** Spring Batch's machinery (job repository, chunking, restartability) is for large
multi-step ETL; this is "find gaps, call REST paced, write a file, send an email." The audit row
carries the D29-style doctrine: the *absence* of the row/digest is itself the alarm. Quartz is
the middle step if persistent cron scheduling is ever needed; Batch is not on the path.
*Amended 2026-10-11 (D30): the digest leaves this job. The EOD cycle is heal → Parquet archive, each
run writing its audited `job_runs` row; the digest email and every alert belong to the operator
console (E9), which reads those rows. Until E9 is deployed there is no email: the `job_runs` rows
and the heartbeat are checked by hand each evening (Alex's ruling).* *Amended 2026-10-15 (D31 session,
R7): "a plain scheduled task" means a plain scheduled executor inside the collector's own process —
no Spring in the collector; `@Scheduled` was the wording, never the requirement. Spring's earning
moment is `control-service` (D31).*

## D7 — One DSL grammar; declarative; predicates are boolean indicators — **Accepted** (2026-09-27)

One expression grammar shared by two declaration kinds (`indicator` / `strategy`); the language
is declarative (pure expressions + recursive series definitions — no statements, loops, or
mutation); a predicate is simply a boolean-typed expression, with fitted-shape matching
decomposed into fit-functions returning records plus comparisons. **Why:** one language means
transferable knowledge and one compiler; declarative purity is what makes compile-time
look-ahead rejection (P3) and the batch ≡ step invariant provable rather than aspirational.
Resolves PRD open Q#6. (Design session 2026-09-27.)

## D8 — Compiler/engine shape: EBNF → AST → visitors → dataflow DAG — **Accepted** (ANTLR provisional, 2026-09-27)

Grammar in EBNF, parsed (ANTLR4 — provisional) to our own dumb-node AST (parser-swappable);
compiler passes as visitors (type check, index/look-ahead analysis, warm-up derivation,
volatility marking); lowered to an incremental dataflow DAG whose nodes declare
seed/step/batch, with batch ≡ step byte-identity tested per node family. Teaching-quality
compile errors are a requirement (prototype D33). **Why:** the DAG buys look-ahead rejection,
derived warm-up, workbench fast-fill, and composition by construction — the synthesis of the
industry survey (Pine-family surface on a dataflow engine). (Design session 2026-09-27.)

## D9 — `[0]` is the forming bar; determinism comes from the event clock — **Accepted** (2026-09-27)

Relative index `[0]` denotes the newest bar of the referenced timeframe that has printed data
as-of the evaluation instant — the industry-standard convention both calibrated users expected
— and may therefore be partially formed. Safety is engine-level, not a language ban:
evaluation happens only at deterministic event-clock instants (home-TF seal by default; tick
events in tick-trigger states); forming higher-TF views are always derived from our own finer
atoms by the one shared aggregation (never the broker's forming candle — broker bars stay the
oracle); `closed()` gives explicit sealed-only access; volatile-vs-stable is compiler-marked
and surfaced, never gated (P10); backtests lacking the finer atoms a volatile reference needs
fail loud and named (P9). **Why:** forming data is partial *present* information, not
look-ahead — P3 stands uncompromised (negative indexes remain compile errors); Pine's repaint
disease came from backtests that couldn't reproduce live's samples, which this engine design
removes by construction. (Design session 2026-09-27, ruling by Alex.)

## D10 — AI operating framework: contract, guardrails G1–G8, protocol skills — **Accepted** (2026-09-27)

AI work on Tradebench runs under an explicit contract (`.claude/ai-framework.md`): Alex holds
rulings/merges/money/broker/deploys; AI proposes, implements ticket-scoped work, reviews, and
keeps records — never rules. Eight citable guardrails (public-repo discipline incl. the
strategy-content ban, logged decisions, board as truth, PR-only, testing doctrine, no external
sends, named-target destructive ops, honest reporting); session protocols codified as skills
(`/sanity-lap`, `/design-session`, `/start-ticket`); two project agents (`doctrine-reviewer`,
`seed-pack-librarian`); a standard `.claude/` + `docs/` directory layout. **Why:** AI is the
standing development partner (PRD §9 AI-workable NFR) and Alex's time is bursty — the rules
must hold in every session, however cold, without re-negotiation. Framework changes are
themselves decisions (G2). Enforcement (pre-commit/CI scans, permissions) is E0-T4.

## D11 — Board viewer: markdown is the write model, the web app is the read model — **Accepted** (2026-09-27)

The in-repo markdown board (`.claude/tasks/board.md`) stays the canonical **write model** —
agents edit it, git versions it. E2's locally-served React/TS app renders it (plus
epics/vision docs) **read-only** for humans, as the first frontend warm-up project. GitHub
Issues get linked only if outside collaborators ever arrive. **Why:** agent-editable planning
artifacts are a PRD §9 NFR (AI-workable codebase); a read-only render adds daily human value
without forking the source of truth. Resolves PRD open Q#10 (grill S5-Q8's ⚖️ recommendation,
confirmed by Alex).

## D12 — Foundation choices at first code: Java 25 LTS, `dev.amfshr.tradebench`, Gradle Kotlin DSL — **Accepted** (2026-09-27)

E1-T1 (PR #1) fixed three durable choices. **Java 25 LTS toolchain** — Alex's ruling: start on
the current LTS rather than last cycle's; supersedes the phase-1 build plan's "Java 21 LTS"
(written before Java 25 had a year of maturity); CLAUDE.md's "Java 21+" convention is
unchanged, 25 satisfies it. **Package root `dev.amfshr.tradebench`** — derived from the
product's own domain (`tradebench.amfshr.dev`, D5); the plan's `com.amfshr.trading.*` was a
pre-Tradebench placeholder. **Gradle multi-module, Kotlin DSL, version catalog,
wrapper-pinned (9.8.0)** — the PRD §10 ⚖️ "Gradle confirm at design" is hereby confirmed in
practice (half of PRD open Q#4; tick-lake storage format remains open). **Why:** a greenfield
platform with years of runway should not plan a mid-life JDK bump; domain-derived packages
match product identity; the wrapper pins every machine and CI to one Gradle.

## D13 — Design nod before implementation on substantial tickets — **Accepted** (2026-09-27)

`/start-ticket` gains a mandatory step: before implementation code is written on any
substantial ticket, AI posts the intended design (modules/packages, key interfaces and
injection seams, in-ticket decisions with recommendations) and waits for Alex's nod or
amendments. Trivial/mechanical tickets may skip, saying so. **Why:** E1-T2 landed
fully-formed and Alex's ruling is that "Claude proposes, Alex rules" applies to code design,
not just product design — the say happens before the code exists, not in review after.
(Framework change per G2.)

## D14 — Null-safety: JSpecify, `@NullMarked` packages from birth — **Accepted** (2026-09-27)

Every production package carries `@NullMarked` in its `package-info.java` from the day it
is born: non-null is the default, `@Nullable` marks genuine domain absence, and
"unspecified" third-party returns are normalised at the boundary. `org.jspecify:jspecify`
rides as an `api` dependency. Tests stay unannotated. **Why:** JSpecify is the standard the
ecosystem converged on; marking the default inverts the annotation burden onto the rare
nullable spots where reader attention belongs — and the adoption pass immediately proved
its worth by surfacing that `PricePoint.bid/ask` were silently nullable (fixed fail-loud,
consistent with the no-guessing ruling). Convention detail: `docs/design/tech-notes.md` §3.

## D15 — Aggregation ruling: healed 1m is the canonical base; ticks are precision; own tick→1m is the oracle — **Accepted** (2026-09-28, Alex)

(a) **Every derived timeframe (10m, 1h, …) aggregates from the healed sealed-1m record** in
one shared implementation — completeness beats fineness for chart/backtest series, and only
the 1m record is healable (ticks are unrecoverable from IG REST by provider design).
(b) **Ticks remain the finest stored truth** — tick-precise triggers (the ARMED pattern),
the forming bar's final partial minute, research — the precision path, never the
completeness path. (c) **Own tick→1m aggregation runs continuously as a verification
oracle** against IG's streamed 1m (PRD §7's verification job, the prototype's oracle
pattern) — a data-quality tripwire that also exposes silently-degraded tick streams; never
the record. (d) **Derivation rule pinned for oracle compatibility:** per-field mid is
computed at 1m and higher timeframes aggregate the 1m *mid* series — aggregating bid/ask
upward and then midding yields different highs/lows whenever the bid-max and ask-max land
in different minutes, which would break T8's shadow-diff against the prototype's proven
formula. Bid+ask OHLC is what is *stored* at 1m (T3 Q1 ruling), so nothing is destroyed
and other derivations stay possible later, clearly labelled.

## D16 — Secrets & config: env-only apps, env-file injection, one key per service — **Accepted** (2026-09-28)

Apps read plain environment variables only; injectors vary by context (local `.env` +
loader script/direnv; deployed `/etc/tradebench/<service>.env` 0600 via compose
`env_file:`; CI carries no broker secrets ever; optional 1Password `op run` locally).
`TRADEBENCH_IG_ENV=demo|live` pins an instance and selects the `IG_DEMO_*`/`IG_LIVE_*`
credential set so environment and credentials can never mix — and it is deliberately
independent of the application's own staging/prod axis (pairings are convention, explicit
per instance). **Corrected same day (Alex):** IG issues ONE key per account (playbook §6
empirical; the per-service-keys draft followed the scraped reference and is retracted) —
all processes share the account key, isolated by the login stagger, per-service
single-instance guards, and connection-count discipline.
Multi-user era: platform users' broker credentials are data (app-encrypted DB columns,
master key from env), never env-file entries. Full design:
`docs/design/secrets-and-config.md`. **Why:** the injector is the only part that varies
across the platform's growth (more services, staging/prod, other users) — freezing the
app-side contract as "plain env" makes every later move mechanical; the playbook's leak
scars (§1.7) drive the tiny-radioactive-file shape and the never-in-CI rule.

## D17 — Database topology: one instance per environment, one database per service; the market-data DB is a published read-only data product — **Accepted** (2026-09-28)

One Postgres **instance** per environment (compose-managed: local dev, the Mac soak,
staging, prod on-box — never RDS-per-service; £20/mo NFR). Inside it, **one database per
service** (`market_data` now; the OMS gets its own later): plain Postgres cannot query
across databases, so "never reach into another service's tables" is enforced by the
engine, not discipline, and per-service credentials scope naturally (D22). **The
exception that makes this a data platform:** the `market_data` database is additionally a
**published data product** — its schema is a versioned contract (the drift gate already
pins it), and other services may hold **read-only** credentials to it for bulk reads
(backtester, charts) that would be absurd over an API; writes remain the collection
service's alone, and everything that isn't the shared data product integrates via events
(D4). One compose file grows from today's dev Postgres into the T7 deploy stack.
**Why:** database-per-service orthodoxy exists to prevent shared-table coupling — we keep
that protection where it matters (operational state) while admitting honestly that the
capture record IS the platform's shared asset, and treating its schema as an API with a
CI-enforced contract is stronger than pretending consumers won't need it.

## D18 — Web naming: one docs site; `web/` workspace; apps named for their domains — **Accepted** (2026-09-28, Alex)

All static documentation is ONE site — `web/docs`, served at `docs.tradebench.amfshr.dev`
(public; the Cloudflare-gated platform SPA at `tradebench.amfshr.dev` links to it): product
docs, the Field Manual, architecture, decisions, the board section, and later the DSL reference and
REST API/integration docs. No second docs site until something real forces it (P7). The
workspace root is `web/` (supersedes `frontend/` — D3's monorepo ruling unchanged), and web
apps are named for the subdomain they serve: `web/docs` live, `web/platform` seat reserved.
**Why:** one static build, one deploy, one place to look; dir↔domain symmetry keeps naming
honest; "frontend" names a layer, `web/` names the artifact family.

## D19 — Brand & visual identity: Quiet Terminal — **Accepted** (2026-09-29, Alex)

Ruled via the 2026-09-29 design session (R1–R11): dark-first Quiet Terminal direction;
token palette (brand.md) with blue accent; Inter + JetBrains Mono; `tradebench▊` wordmark;
two-candles mark; amber attention used at most once per screen; scar callouts with mono
spine and Lesson line. **Standing doctrine from R8: green/red exist only as the market's
up/down + P&L pair — strategy elements use the brand accent; the market and the strategy
never share a colour** (binds all chart UI, E4+). Evidence: Alex's design-tool exploration
(self-documenting decision log, archived under docs/design/research/). Spec:
`docs/design/brand.md`. **Why:** with red/green reserved for market semantics, attention
must be amber, and a brass/amber *brand* would collide with it — restraint that leaves
data loudest wins on the product's own logic.

## D20 — Board & ticket format: a lean template, maintained by an agent — **Accepted** (2026-09-30, Alex)

Tickets and epics follow a formal but lean markdown structure (`docs/reference/board-format.md`)
so the docs site can render them as board/epic/ticket pages: epics carry
`**Since** · **Decisions** · **Manual**`; tickets carry an optional per-section metadata line
`**Type** · **Branch** · **Started** · **Blocked by**` in their epic plan file. The
**`board-steward` agent** (E0-T5) owns authoring and keeping this truthful. Field set is
deliberately **lean** — information that serves a decision (what kind of work, which branch,
when it started, what blocks it), not data for its own sake (Alex); new fields are proposed,
not invented. Existing tickets are retrofitted over time; the site renders whatever is
present, degrading gracefully. **Why:** the write model must carry exactly the structure the
read model needs and no more — and an agent enforcing one template beats hand-kept drift.

## D21 — Docs split by audience: the Field Manual (build) vs the User Guide (use) — **Accepted** (2026-09-30, Alex)

The docs site serves two distinct audiences and must not conflate them. **Build track**
(builder/contributor-facing): the engineering internals — how the app works and why, with
scars — renamed from "the book" to **The Field Manual** (`docs/field-manual/`), alongside
Architecture and Decisions. **Use track** (end-user-facing: Dad, brother): the Product
overview, a future **User Guide** (`docs/guide/`, reserved seat), and the **DSL /
strategy-language reference** — task-oriented, assuming no knowledge of Java, buffers, or
threads. The DSL explainer belongs in the Use track, never the Field Manual. Site nav groups
by these two tracks once the Use track has real content (E3/E4 era). **Why:** a single "book"
serves neither reader — an end user hitting "ack-after-apply" is lost, a builder wading
through "click New Bot" is annoyed; audience is the right top-level axis for docs.

## D22 — Within the Build track: Field Manual teaches, Architecture specs — **Accepted** (2026-09-30, Alex)

The two Build-track docs have distinct jobs and grow differently. **The Field Manual** is
*narrative teaching* — how it works and why, with scars, read front-to-back; it grows by
adding chapters (and sections within a chapter). **Architecture** is *spec + reference* —
the system shape (`architecture/README.md`) plus a **component reference**
(`architecture/components/<module>.md`), one page per built module, read by lookup; it grows
a sub-tree as modules are added. Detailed per-component technical docs live in the component
reference, never the Field Manual; the two cross-link. Rule of thumb: a plot and a scar →
Field Manual; something you'd look up → Architecture. Extends D21. The docs site's nested
sidebar (E2-T6) renders these sub-trees. **Why:** teaching and reference are different reading
modes — conflating them (a spec buried in a story, or a story you can't look things up in)
serves neither; separating them lets each grow in its own shape.

## D23 — Licence: PolyForm Noncommercial 1.0.0 (source-available, commercial rights reserved) — **Accepted** (2026-09-30, Alex)

The public repo carries the **PolyForm Noncommercial License 1.0.0** (`LICENSE.md`), © 2026
Alexander Fisher. Anyone may read, run, and adapt the code for **non-commercial** purposes
(study, research, hobby); **all commercial rights are reserved** — no productizing, no
deploying as a service, no competing use without written permission. The repo is public for
portfolio and transparency (D3), not as an open-source grant. **Why:** the product is owned by
one person who may monetise it ("beer money", PRD §3) and the PRD forbids productizing for
strangers (§12), so a permissive OSS licence is wrong; but strict all-rights-reserved would
waste the public repo's learning value. PolyForm Noncommercial is a real, lawyer-drafted
licence that lets learners genuinely use the code while keeping every commercial right —
the honest fit for a public craft repo. Considered and rejected: MIT/Apache (gives away
commercial use), bespoke all-rights-reserved (needlessly strict + hand-rolled wording).

## D24 — Operator console: a read-model surface, edge-gated; mTLS reserved for machines — **Accepted** (2026-09-30, Alex)

The deployed collection service is observed and its data retrieved **without SSH** by a
**separate read-model app** — a static SPA + a thin (Spring Boot) read-only service over the
`market_data` data product (D17 read-only creds) + R2 object storage (pre-signed download
links) — **never by an inbound surface on the collector**, which stays outbound-only and
single-purpose (P7) and merely *produces* everything observable into its own DB
(`service_events` v2, status/heartbeat rows, gap rows) and R2. **Human access is edge-gated by
Cloudflare Tunnel + Access:** `cloudflared` dials out (zero inbound ports on the box — the
inherited outbound-only posture survives), Cloudflare authenticates per person (email/SSO, free
< 50 users) at the edge. **mTLS/service-tokens are reserved for future machine clients**
(Access can enforce client certs there). **v1 is read-only** (observe + download); control
actions are deferred to the event/command plane, never REST-into-the-collector. Hosting: a
single small VPS (**Hetzner** leading, ~€4–7/mo) running docker-compose (collector + Postgres +
`cloudflared` + nightly `pg_dump → R2`); owned-hardware migration deferred and trivial (compose
is portable); the **formal host ruling lands in E1-T7**. **Why:** it delivers no-SSH
observability while *preserving* the outbound-only posture the seed pack mandated; matches the
D11 read-model and D17 data-product patterns; and is the lowest-toil, best-auth option
(per-person identity, instant revoke, zero install) for a three-person tool. **Considered and
reserved:** mTLS + a baked-cert Electron app — set aside for humans because it is
"possession = access" (extractable from the build), can't revoke one person without rotating
all, and drags a signed-desktop-app pipeline onto non-technical family, all to avoid a free
edge that also seals the box; it remains the right tool for machine consumers. **Spawns epic
E9** (Operator Console / Market Data Manager v0); its **T1** designs the event/metric/data
model, which feeds E1-T5 slice B before the event log is built. (Design session
`docs/design/sessions/2026-09-30-collection-service-operability.md`.)

*Amended 2026-10-15 (D31): the console is not a separate app — it is the role-gated admin area of the one
platform front end (`web/platform`), and its backend is `control-service`, the platform's control plane;
R5's command plane is confirmed and shaped by D32 (notify, then fetch). Edge gating, the outbound-only
collector and mTLS-reserved-for-machines stand.*

## D25 — Observability & data model: `service_events` v2, `capture_status`, `bar_gaps`, `archives`; metrics/Grafana split; generous window + expected calendar — **Accepted** (2026-09-30, Alex)

The collection service's self-record and the Operator Console's read model, ruled at E9-T1
(spec: `docs/design/observability-and-data-model.md`, rulings R1–R7). **`service_events` v2**
supersedes the V1 first pass: user/source/instrument dimensions, a stored `category`, `severity`
(info/warn/error), an occurrence-vs-recorded time split (D38 doctrine), `correlation_id`, and
`jsonb` detail; `event_type` is free text governed by a Java enum (no DB enum — new types must
not need a migration). New tables: **`bar_gaps`** (GapDetector.Gap persisted,
`healed_at`/`heal_outcome` for T6), **`capture_status`** (per-heartbeat UPSERT — the console's
near-live health source; a stale `updated_at_utc` *is* the box-down signal), **`archives`**
(manifest of Parquet/`pg_dump` files the console pre-signs). **Grafana/DIY split:** the
SPA-over-DB owns current status + domain views and ships in v1; Prometheus/Grafana owns
time-series trends + alerting and is additive; a healthchecks.io dead-man's-switch is the v1
serious-tier alarm. **Scheduling (resolves the carried Q1):** three clocks — a per-market
**stream window** (config, venue-local, subscribe/unsubscribe only; DAX defaults *generous*
~06:00–22:00, not a tight 06:00–17:00), the **`DLG_FLAG` watchdog** (alarms on silence, no
calendar), and an **expected trading calendar** (`market_calendar`, XETRA sessions + German
holidays) that — not the window — defines a real gap. **Timeframe scope:** monitoring stays 1m +
tick scoped because higher timeframes are *derived on read* (D15/D9), never separately captured
(a 10m "gap" is a 1m gap); a broker-TF oracle, if ever wanted, arrives as a new `source_id` with
a `timeframe` dimension added then. **Why:** the first `service_events` was a provisional pass;
designing v2 before E1-T5 slice B builds the event log means the collector writes the right shape
once, and the console reads a data product built for it — not one worked around. **Feeds:**
E1-T5 slice B (writes `service_events` v2 + `bar_gaps` + `capture_status`), E1-T6 (writes
`archives` + `heal_outcome`), E9-T2/T3 (read model + SPA). *Amended 2026-10-10 (E1-T12 ruling 3):
the catalogue gains `connection_status` (resilience, info) — every raw Lightstreamer status transition as
the SDK said it, that reaches the Supervisor: a superseded connection's farewell is gated out (D29 (4)), so our
own record of a rebuild shows no `DISCONNECTED` for the torn-down connection and a replay cut from our rows
models the teardown — so an outage Tradebench lives through replays with its real connection sequence; the
classified outcomes (`reconnect`, `connection_dead`, …) were all the record held before.*

*Amended 2026-10-16 (E1-T6's design nod, ruling 4, re-ruled the same evening on the wire's evidence —
Alex): **there is no hand-kept `market_calendar`.** IG publishes no hours for the DAX epic (`GET /markets`
returns `openingHours: null`, captured 2026-10-16), and a calendar nobody can source cannot be maintained.
"Open" is IG's own word: inside a recorded `DEAL` span a missing bar is a gap; inside any other flag's span
it is not; where the collector was not observing — from its last sign of life before a boot to that boot's
`service_start` — the window is **unknown** and the heal asks IG's REST history, whose candles say whether
the market was open. Holidays need no list: IG never flags them `DEAL`. **The user's control:** auto-heal is
on by default for the platform tier; with it off, gaps are recorded and left open, to be fetched and healed
on demand (E9's command plane). Revisit once weeks of history show what is wanted (Alex: "not a major thing
until we use it every day").*
*Amended 2026-10-16 (E1-T6 as built): `bar_gaps.heal_outcome` is `healed` | `tickless_at_source` |
`closed_at_source` (a gap inside IG's own closure — the pump records gaps across the overnight close,
which were never gaps); a failed heal writes no outcome — the row stays open for the retry and the
failure is in `job_runs`. `job_runs` gains user, source, market and day (V5); `archives` gains user and
source (V4).*
*Refined 2026-10-17 (Alex, ruled at the E1-T6 PR; proposed from its doctrine review, finding 1): "observing" means
streaming, not merely running —
within each run of the process, the spans a recorded `connection_status` says streaming (D27's one rule).
A stream outage inside one run is therefore unknown, so a reopen the stream missed is asked of IG rather
than read as the closed flag still in force; closed spans cost nothing, since IG returns no candles there.
History recorded before boots and statuses were written is taken as observed.*
*Ruled the same day (Alex, 2026-10-17), the two cases left open: a **quarantined** market counts as not
observing — the belt deliberately dropped its subscription — built when a second market arrives (a
single-market collector never quarantines its last market; it rebuilds the session instead); a **long
CLOSED stand-down** stays observed — a reopen arrives as a recorded flag change on the live stream, and the
zombie-item case already has its guard, the 12-hour teaching resubscribe; revisit only if production shows
that guard catching real zombies.*
*Amended 2026-10-15 (D33): the "Prometheus/Grafana additive, later" line becomes operational telemetry
over OpenTelemetry to Grafana Cloud's free tier, wired at E1-T7; the healthchecks.io dead-man ping is sent
by the collector's heartbeat (D30 clarified). Domain truth stays in the rows.*

## D26 — Field Manual organised in Parts: a Foundations part + one per subsystem, formed organically — **Accepted** (2026-10-02, Alex)

The Field Manual (D21 Build track) grows by **parts**, not a flat chapter list: a **Foundations**
part for the cross-cutting engineering primitives that every service reuses (threads & the
callback boundary, buffers/queues/backpressure, the single-instance lock, clocks), then **one part
per subsystem** — today **The market-data service** (the IG domain: sockets/Lightstreamer, the
capture pipeline, the capture store, the resilience belt, busses); the DSL engine, backtester, and
bots get their own parts as E3+ build them. Parts are folders under `docs/field-manual/`, which the
docs-site nested sidebar (E2-T6) renders as groups. Extends **D22** (Field Manual *teaches*,
Architecture *specs*): the **per-component deep-dive reference** (deps, API surface, resilience
posture) lives in Architecture's component section (backlog B3), never duplicated in the Field
Manual. **Why:** a teaching manual reads best as "learn this subsystem", the cross-cutting
primitives belong to no single subsystem so they sit in Foundations and get referenced, and parts
scale (each epic adds a part, not more flat numbers) matching the infra-vs-domain split naturally.
**Migration (Alex's ruling):** the existing nine chapters were regrouped into the two parts
**keeping their reading-order numbers** (non-breaking — the ~31 in-body cross-references stay
valid); clean per-part renumbering + making those cross-references name-based is **deferred to the
chapter-merge pass** (backlog B6), which renumbers anyway. The redundant hand-written prev/next
footers were dropped — the site generates nav from the tree.

## D27 — The resilience belt's operating contract: DB-write tiers, exhaustion as a time budget with `exit(1)`, one streaming rule — **Accepted** (2026-10-03, Alex)

*Amended 2026-12-21 (E10-T5, B48 — Alex at PR #43: retrying a rejected login forever "seems wrong"): a give-up for
`fatal_config`, and a start IG refuses or whose settings are refused, exits **78** (`Launcher.EXIT_REFUSED`, EX_CONFIG),
not 1: the launcher parks that key — never on the back-off; started again once its key file or its streams change — since
a rejected login retried risks the key (broker playbook §1.6). A parked key is also tried again once a day, in case it
was fixed at IG — one rejected login a day at most, as R7 caps a quarantine's retry (built beyond his words; accepted by
Alex at PR #43, 2026-12-22). Every other give-up and crash still
exits 1 for the launcher's back-off. A streams file a child refuses at its start is a crash (the launcher had checked it:
the file changed underneath).*

Three cross-cutting rulings from E1-T5 slice C, logged because T7 (deploy), T9 (sink
hold-and-retry) and every later service inherit them. **(1) DB-write tiers.** Tier 1 — product data
(ticks, bars) — is **fail-closed**: a failed write halts the pump and the process exits for the outer
loop to restart (P9; the hold-and-retry refinement is T9). Tier 2 — observability (service events,
gaps, capture status) — is **best-effort-but-loud**: caught, counted (`obsFailures=` /
`eventWriteFailures=` / `statusFailures=` in the heartbeat), never propagated, so the product plane
can never halt to protect a breadcrumb. Tier 3 — decisions — never touch the DB: the cores run on
in-memory state (the DB is downstream of decisions, never upstream). **(2) Exhaustion.** Recovery is
a **time budget** — `Tuning.giveUpAfter` = 10 min of continuous no-streaming from an outage's first
rebuild (the 10-rebuild ceiling stays as a cap) — not a count, because rung cadence is
detector-driven (a 10-rung ladder spans 20 min–3.5 h). Giving up is
`FEED_DEAD{reason: budget | ceiling | fatal_config}` then an orderly **`exit(1)`**, so any restart
policy brings the job back and none is load-bearing (the policy itself is T7's deploy contract);
boot retries retryable IG errors every 30s inside the same budget and fails loud at once on a
rejected configuration (`IgFatalConfigException`, now including `error.security.invalid-details`).
**(3) One streaming rule.** `ReconnectClassifier.isStreaming` — any `CONNECTED:*` substate except the
`STREAM-SENSING` handshake — is the single definition of "data flowing", shared by the reconnect
classifier and the health view: a resume onto a polling fallback ends an outage and resets the
ladder (the degradation is `TRANSPORT_DOWNGRADED`), and the two voices cannot disagree. *Amended
2026-10-11 (E1-T13 ruling 2, the re-review's finding 2): the rule is the escalator's clock too —
`StuckSubstateEscalator` measures time-not-streaming, cleared only by a streaming status or a bare
`DISCONNECTED`, so the retry cycle through `CONNECTING` and a handshake that hangs at boot are watched by
it; before, each non-retry status reset its substate clock and nothing watched them before the first
rebuild.* **Why:** each
was ruled in-ticket (E1 plan T5 §; chapter 10 "The rulings behind it"), but they are contracts other
work depends on, and G2 says a decision lives in the log, not only in the plan that made it.
Supersedes the 09-28 nod's "exhaustion = clean exit(0)".

## D28 — Tier 1 refined: the capture sink holds and retries, with no time budget; the blip taxonomy; terminal failures exit at once — **Accepted** (2026-10-04, Alex)

Refines D27's Tier 1 (E1-T9). **(1) No time budget.** A retryable sink failure holds: bars stay
queued (ack-after-apply), `PostgresStore` keeps its own copy of the pending tick batch, the pump
backs off and asks the sink to `recover()` until it does. The hold is bounded by the queues — bars
unbounded (one a minute per market), ticks shed-oldest at 100 000 (≈ 18 h) — and the moment the tick
queue begins shedding is announced. **Why not a budget:** a restart gains nothing against a database
outage and loses everything held, the opposite of P8; the belt's `exit(1)` is about the JVM or the
stream possibly being at fault, and a retry loop failing only on the database proves the JVM is
fine. The 10-minute alternative (symmetry with `Tuning.giveUpAfter`) is on record with that cost.
**(2) The blip taxonomy** — `PersistenceException.retryable()`, known-transient only: SQLSTATE
classes 08 (connection), 57 (operator intervention), 53 (insufficient resources), 40 (transaction
rollback), plus the pool's connection timeout; the first state in the cause chain decides (so a
rotated password, which the pool surfaces as its timeout wrapping `28P01`, holds — loudly — rather
than exits: holding loses nothing, an exit loses everything held). Anything
else — integrity, syntax, authorisation, data, an unknown or missing state — is terminal and fails
closed at once. This inverts the ig-client taxonomy's lesson: unknown-means-retryable is what forced
a bounded boot loop. **(3) Backoff** is the belt's `BackoffPolicy` with the playbook tuning (5s
floor, doubling, 60s cap) — no new policy record (P6). The floor also clears HikariCP's 500ms
alive-bypass window, so the second attempt gets a validated connection. **(4) Recording:** nothing
is attempted while the database is down; one `SINK_FAILURE{cause, outageMs, attempts,
ticksShed, queuedAtRecovery}` on recovery, dated from the first failure, written Tier-2; `sinkFailures=` on the
heartbeat line counts episodes; the dead-man alarm fires meanwhile. `DB_ERROR{cause, queued}` is
written best-effort before a terminal exit, so the console learns why capture died. **(5) Immediate exit:** the pump reports a terminal failure through `onDeath` and
`Main` exits 1 from its own thread at once — never on a deliberate stop, since an exit from inside
the shutdown hook would deadlock. **(6) The shared pool's `connectionTimeout` is 5s**
(`Database.CONNECTION_TIMEOUT`): the heartbeat is held at most 5s per market during an outage and
`recover()` fails fast into the backoff; no dedicated Tier-2 pool (since E1-T13 the same 5s bounds every
raw connect too, as `connectTimeout` — the lock's heartbeat re-connect included). *Amended 2026-10-10 (E1-T10 #22):
per heartbeat, not per market — every market's row goes as one batch on one pooled connection.*
*Amended 2026-10-11 (E1-T13, the re-review's finding 1): the single-instance advisory lock is
re-verified every heartbeat — its session dies with the restart the sink holds through, and an idle
connection never learns it. A live session still holds the lock; a dead one is replaced by a fresh
session that takes it again; a refusal (another instance took it meanwhile) exits loud, the newcomer
runs; an unreachable database leaves the lock unverifiable — reported and asked again, never an exit,
since nobody can take the lock from a database that is down and an exit would drop what the sink
holds.* Field Manual ch. 10 "When the database fails" carries the full argument.

## D29 — Belt hardening rulings from the PR #14 review: a bounded CLOSED stand-down, a JDBC socket timeout, Tier-2 writes off the sweep thread, the hush retired — **Accepted** (2026-10-05, Alex)

Four rulings on the 2026-10-05 independent review of the whole resilience belt
(`.claude/reviews/2026-10-05-pr14-resilience-belt.md`, 32 findings; the fixes are **E1-T10**, the
scenario harness **E1-T11**). **(1) The CLOSED/SUSPEND stand-down is bounded.** The watchdog stands
down on a market's last `DLG_FLAG` (chapter 08); that remembered flag is cleared on every rebuild and
resubscribe (the new subscription's snapshot re-teaches it), and a market that has read
CLOSED/SUSPEND for more than 12 hours gets one teaching resubscribe per 12 hours — documented-harmless
on a closed market — so a server-side zombie cannot hide behind a weekend (finding 3). **(2) A JDBC
socket timeout.** `socketTimeout` 30s and `tcpKeepAlive` on, on the pool and the lock's dedicated
connection: a half-open connection must surface as a `PersistenceException` the hold can see, never a
silent hang; our longest statement is a 500-row batch (finding 7). **(3) Tier-2 writes leave the
sweep thread.** The Supervisor's service events are handed to a bounded queue drained by one writer
thread, drops counted in `eventWriteFailures`, so the sweep never blocks on Postgres (the pump's and the
pacer's events are written in place on their own threads, by the E1-T10 design) — a blocked sweep trips the
process-freeze detector and rebaselines every staleness clock (finding 12). **(4) The `closing()`
hush is retired.** The generation gate is the §3.6 hush — a torn-down connection's farewell never
reaches the Supervisor — so `closing()`/`GRACEFUL_CLOSE` are dead code with a data race; deleted,
chapter 10 naming the gate as the mechanism (finding 29). **Why:** each closes a confirmed gap
between chapter 10's promises and the code; (1) and (3) add policy (a stand-down bound, an async
writer) rather than restate it, hence the log entry. The review's two highs — a quarantined market
re-admitted by its twin-leg rejection, and a bare `DISCONNECTED`/`onServerError` with CLOSED flags
triggering no rebuild — implement no new policy and are fixed first (E1-T10 slice A1). Sequencing
(Alex): the two highs → the harness → the remaining findings as scenarios → E1-T6. **Also ruled:**
AI review records live in `.claude/reviews/` (dated `YYYY-MM-DD-<scope>.md`), never in `docs/` — a
review is transient evidence, the docs are the product (framework §4). *Amended 2026-10-10 (E1-T12
ruling 4, Alex): **(5) the watchdog's session ladder closes on data, not on the connection.** The replay of
the 2026-08-04 scar showed a session that answers `CONNECTED:WS-STREAMING` and sends nothing being rebuilt
every 90s for as long as the silence lasts — the ladder (60s doubling) was reset whenever the rebuilt
connection reported streaming or the rebaselined markets read non-stale. Now the ladder is
time-decayed, never data-reset (E1-T13, ruled 2026-10-11 on the re-review's findings 3, 5 and 6, superseding
the first-tick reset of 2026-10-10/11): a verdict's doubled grace stands until the grace and a whole cap have
passed with no further verdict, so a thin-but-open pair converges to one rebuild per cap, a sealed candle or a
subscribe snapshot cannot restart it, and a market's own episode survives the rebuild it earned; and it has its own cap, `Tuning.sessionGraceCap` = 10 minutes (the per-market ladder
keeps 30): a login every ten minutes at the limit, a recovery that needs a rebuild caught within ten,
and the belt never gives up a feed that may return.*

## D30 — The collection service streams and stores; reporting, alerts and the digest belong to the operator console (E9) — **Accepted** (2026-10-11, Alex)

The market-data service's responsibility is the data: stream it, store it, and in time publish its
streams to other sinks and captures (P7 — the service stands alone as a deployable artefact). It
runs its own data jobs — the daily 1m-bar heal and the Parquet archive (D6, amended) — from
configuration, and writes what each run did. It does **not** email, alert or report: the capture
digest, the stale-heartbeat alarm and every other notification are the **operator console's** (E9),
which reads what the service wrote — `capture_status`, `bar_gaps`, `job_runs`, the archive rows —
and is also where jobs are configured, performance is viewed and exports are downloaded.
**Why:** the digest is a report over stored data, so a reader should produce it; mail transport,
templates and credentials are a configuration surface unrelated to streaming and would widen the
collector's deploy and its secrets for no data benefit; and the boundary is the one that lets the
same service feed future consumers without carrying their reporting. **The P9 proof-of-life
moves with it:** the digest's content proves the collector lived (heartbeat freshness over the day,
the heal's and archive's `job_runs` rows, open gaps), and the digest's own absence alarms the
reporter — two loud layers in place of one. **Accepted cost, ruled explicitly:** there is no email
until E9 is deployed. From the first deploy (E1-T7) until then Alex checks the service by hand each
evening — the heartbeat line, `capture_status` freshness and the day's `job_runs` row. The
alternative, a thin reporter pulled forward before E9, was declined: it would widen the collection
service's scope, and the sooner E9 is up the better. Supersedes the PRD's placement of the digest in
the EOD job (§ "capture digest … the absence of the daily email is itself the alarm") and D6's third
phase; E1-T6 is re-scoped to heal + archive; E9 gains the digest and alerts.
*Clarified 2026-10-15 (D33, R8–R9): two outbound signals are not reporting and stay in the collector —
operational telemetry (logs and metrics over OpenTelemetry) and the one-GET-per-heartbeat dead-man
ping to healthchecks.io, a liveness signal for the deaths that leave no row.*

## D31 — The platform app and its control plane: one front end, `control-service`, vertical slices — **Accepted** (2026-10-15, Alex)

One platform front end, `web/platform` (D18), serves every platform page; the operator console is
its role-gated admin area, not a separate app. Behind it sits one Spring Boot service,
**`control-service`** — the platform's *control plane* to `market-data-service`'s *data plane*: it owns
the `control` database (users, roles, jobs, settings), holds the read model over `market_data`
(read-only credentials, D17), sends the digest and alerts (D30), and later carries the control actions
and the kill switches execution needs. Spring's earning moment is here and nowhere else. E9 builds it
in **vertical slices** (the health view end to end first), never a backend without the page that
consumes it. D17 stands — one database per service, a strategy or backtest service brings its own —
with one refinement: a bounded context that will plausibly become its own service (saved strategies,
DSL indicators, backtest runs) gets its own database from birth, owned by `control-service` until the
split, so the split is a credential change, not a data migration. The platform tier's owner — the
user the deployed collector persists as — is named **`platform`** (renamed from `default-user` before
the first production rows; `TRADEBENCH_USER` names it per instance; admin is Alex, mapped at login).
**Why:** a service named for its role ("platform service" says nothing; "tradebench service" conflates
the product with an app); a BFF with nothing behind it is the distributed monolith (P7); the console
outlives its first pages. Amends D24 R1/R4. Session record:
`docs/design/sessions/2026-10-15-platform-shell-identity-and-telemetry.md`.

## D32 — Identity and trust: edge identity then app roles; the service-to-service trust ladder; the collector's command plane is notify-then-fetch — **Accepted** (2026-10-15, Alex)

**(1) Humans.** Cloudflare Access authenticates every person at the edge; `control-service`
verifies the Access JWT on every request (JWKS) and maps the email to a user and role in `control`
(`admin`, `member`). No self-minted user token until a client exists that cannot pass through Access
— PRD §2's "no heavyweight auth in v1", with roles real. **(2) Services.** The architecture spec's
§6 ladder (agreed 2026-09-28) is now a decision: the private Docker network is the trust boundary
now; service JWTs or mTLS from an internal CA when a second HTTP service exists; Cloudflare Access
service tokens for machine clients through the edge. A user's token is never forwarded between
services; the actor travels as a claim in a service-signed message. mTLS-for-practice is a ticket
when the second Spring app arrives, not before. **(3) The collector's command plane.** The control
service writes the job row in `control` — the durable truth — and publishes a nudge on a Redis
stream (D4; Redis joins the compose stack); the collector fetches the definition from a small
internal endpoint on `control-service` on the nudge, on boot and on a slow periodic resync, applies
it idempotently by `(job id, version)`, and writes its own `job_runs` into `market_data`. The
collector keeps **zero inbound ports** and never reads another service's tables (D17). Confirms D24
R5. **Why:** the identity-aware-proxy pattern gives identity for free and the app keeps
authorisation; each trust rung is adopted at its trigger, never before (£20/mo, minimal
maintenance); notify-then-fetch keeps the durable truth in one place and the collector coupled to an
API contract, not a schema — Alex's first instinct (the collector reading the control database) was
argued once and he took the fetch.

## D33 — Operational telemetry beside the domain record: OpenTelemetry to Grafana Cloud; the dead-man ping — **Accepted** (2026-10-15, Alex)

Two kinds of observability, kept apart. **Business observability** is what happened to the data
and stays in the database as rows (`service_events`, `capture_status`, `bar_gaps`, `job_runs` — D25);
the platform renders it. **Operational telemetry** — structured JSON logs, metrics, later traces —
leaves every JVM through the OpenTelemetry Java agent over OTLP to **Grafana Cloud's free tier**;
the admin area links out to Grafana rather than re-rendering it. Wired at E1-T7 so the first deploy
is observable. **The dead-man ping:** the collector's heartbeat makes one outbound HTTPS GET per
minute to a healthchecks.io check (the URL holds a secret and lives in `.env`, G1; no data leaves) —
a liveness signal for the deaths that leave no row (`kill -9`, OOM, a reboot, a database down at the
moment of death); the orderly ones already write theirs. Neither is reporting: D30 stands. **Why:**
OpenTelemetry is vendor-neutral and needs no framework in the collector; self-hosting the Grafana
stack is gigabytes of RAM on a €5 box while the free tier keeps the NFR; the ping is the only thing
that tells Alex the box died at 02:00 before E9-T5 exists. Amends D25's metrics line.

## D34 — The deploy: Hetzner CAX11 in Nuremberg, R2 for the archive and backups, Tailscale-only access, images from GitHub Actions — **Accepted** (2026-10-17, Alex)

One environment — production on IG demo — runs on a **Hetzner CAX11** (ARM, 2 vCPU, 4 GB, 40 GB;
€5.99/month; the x86 CX23 the fallback) in **Nuremberg**, Ubuntu 24.04 LTS, one `docker compose` stack.
The archive and the nightly `pg_dump` (seven daily, four weekly) go to **Cloudflare R2**; Hetzner's daily
whole-box backups are the fast restore. **No public inbound port**: SSH over **Tailscale**, Hetzner's
firewall blocking all inbound. **GitHub Actions builds the `linux/arm64` image on a release tag** and
pushes it to **GHCR**; a deploy script on the box pulls a tag and restarts, and a rollback re-runs it with
the previous one. A plain Dockerfile on the Temurin 25 JRE carries the OpenTelemetry agent and the ARM
DuckDB jar. Host metrics are a weekly hand check until E9; Grafana Cloud's stack is in the EU. About
€7.20/month (~£6.30) against the ~£20 envelope. **Why:** twice the memory of the $12 x86 alternatives for
half the price, and IG's own timestamps make London latency irrelevant to the data; the offsite copy
belongs at a different company from the box; zero inbound ports keeps D24's posture; a tag always means
the same tested bytes. **Accepted risk:** Hetzner raised prices twice in 2026 — the compose stack makes a
move a weekend's work. Makes D24 R3's direction formal. Session record:
`docs/design/sessions/2026-10-17-the-deploy-provider-analysis.md`.

**Amended 2026-10-18 (Alex):** the box is a **Hetzner CPX22** — x86 (AMD), 2 vCPU, 4 GB, 80 GB, €23.39/month as the
console quoted it — because Hetzner's whole cost-optimized line, the CAX11 and the CX23 fallback included, has been
unorderable since 2026-09-02. Alex: "that gives room to grow, is what it is". So the release builds `linux/amd64`
with DuckDB's `linux_amd64` jar on an x86 runner. The rest of D34 stands. With Hetzner's backups (+20%) the box
is about €28/month, over the ~£20 envelope (about €23) — accepted by Alex as the price of the 4 GB the design needs;
a CAX11 back in stock is a cheaper move later, not a reason to wait.


## D35 — One word for dealing; a snapshot is not news — **Accepted** (2026-10-18, Alex)

**Dealing** means IG's `DLG_FLAG` reads `DEAL`, `DEALNOEDIT` or `CLOSINGSONLY`: prices stream under all
three. Every other known flag (`CLOSED`, `CALL`, `EDIT`, `SUSPEND`, `AUCTION`, `AUCTIONNOEDIT`) is not
dealing. The watchdog stands down on it, and the heal counts the minute closed. One definition serves both
(`ig.stream.DealFlag`). A flag IG has never been seen to send counts as dealing, so the watchdog keeps
watching (P9). **A tick is news** only if its IG timestamp moved on, or its prices changed at the same
instant. A subscription's snapshot repeats the last tick: it is stored (the dedupe keeps it once) and
counted as an update, never as life. So it heals no watchdog episode, and the live tick counter is no longer
inflated by snapshots. An update after a re-ask still re-teaches the flag, ordered by an update count, not the clock.
**Why:** the first live weekend (2026-10-16). The Friday close read `CALL` then `EDIT`, which the
`CLOSED`/`SUSPEND` set missed. Each resubscribe's snapshot then healed the episode it answered, so the
watchdog re-asked every 90.3s whenever the host was awake and never escalated: 503 rows from 21:01Z Friday
to 22:04Z Saturday, no rebuild. The heal's
`DEAL`-only open would also have under-healed a `DEALNOEDIT` day. Amends D29 (1)'s stand-down set and D25's
open minute. **Not a finding:** the same weekend's two silences while streaming were the host suspended (the
Mac's power log matches them to the second); no verdict across a suspension is the design, and the box does
not sleep. E1-T15.

## D36 — Tradebench is the primary capture; the Python prototype is retired — **Accepted** (2026-10-30, Alex)

The shadow-diff week (E1-T8, `docs/operations/2026-10-30-shadow-diff-week.md`) compared nine trading days of
both systems capturing the same DAX feed. **Tradebench held 645,871 of the prototype's 645,877 ticks** — the six
it lacks are its one 644 ms session rebuild and four rapid updates Lightstreamer's MERGE mode collapsed
differently per session — **plus 375,172 the prototype missed**: its host asleep, and one silent stall of its
own (2026-10-27, 2 h 36 min awake with no data and no warning). Every bar the prototype streamed live matches
Tradebench exactly; the 159 that differ are its REST backfill disagreeing with IG's live stream at volatile
minutes. **Alex ruled** on the result: "after this I really want to kill all the plist jobs on my Mac and fully
retire/forget about the Python prototype." So Tradebench's production collector is the system of record for
captured market data from 2026-10-18; the prototype's launchd jobs are stopped and its capture ends; its
database is dumped (verified by a restore) and archived with its ops and data folders in
`ig-algorithmic-trader/_retired-2026-10-30/`, outside that repository's git; the comparison's exports and queries
live in `~/development/amfshr/tradebench-data/archive/2026-10-30-shadow-diff/`. Supersedes the prototype's
role as the capture oracle (the T8 plan's "the oracle already runs"). The shared IG key's historical allowance
(D16) stops being drawn by the prototype's backfill.

## D37 — One logging convention for every service: a level in the line, a line per outcome — **Accepted** (2026-10-30, Alex)

A service's console line is its log record, and the OpenTelemetry agent (D33) exports it to Loki, where Grafana
filters by level and searches by text. So every service logs to one shape. **A level in the line:** a line that
reports something degraded starts `WARN `, one that reports work lost or not recoverable on its own starts
`ERROR ` (`LogLine.warn` / `LogLine.error`); a `FATAL…` line is an error by its own word; anything else is
INFO. The tag is read once, where the line leaves the process (`Main.log`), and mapped to the logger's level —
the console keeps the tag, the exported record carries the level and the text without it. **A line per
meaningful outcome:** each job run says `jobs: <job> <market> <day> succeeded — <detail>` or fails as an
`ERROR `; the heartbeat stays the one summary a minute; no line per tick or per write. **The libraries' logs
are kept:** SLF4J's JUL binding routes HikariCP's and the AWS SDK's logs into the same exporter, not the void
(what they carry is checked live at `v0.2.0`).
**The same labels:** what a log line is about is in its words; the service's name and instance are also resource
labels the agent adds. **No `.env` value in a line but one** (G1): every line starts with `[instance]`, because
everything names its instance before acting (CLAUDE.md) — the same value the agent already exports as a label.
Nothing else: no database URL, bucket, account or path; "the configured database" and "the configured bucket"
say it. Enforced in the
collector by `LogLevelsLintTest`: a log call whose text reports a failure without a tag fails the build. **Why:**
Alex ruled 2026-10-30 — "that's the point, to have the consistency and be able to filter and query on this known
structure; if we really need to improve or add to it later we can". Plain text over structured JSON for now: the
lines are short and greppable, and Loki's level and pattern detection read them as they are — this amends D33's
"structured JSON logs". E1-T16, and every service after it.

## D38 — The AI contract reviewed at E0's close: the practice of the first epics written in — **Accepted** (2026-11-22, Alex)

`.claude/ai-framework.md` §6 asks for a review at every epic boundary; E1 shipped and E0 closes with T4, so it was
reviewed against how the work has actually run since 2026-09-27. Nothing in it was wrong; several practices that the
sessions settled had never been written down, and are now: **production is read, never touched, by AI** — commands on
the box are Alex's, AI reads production only through read-only paths (the Grafana stack, the read-only R2 remote);
**a leak found is fixed, not just reported** (Alex, 2026-10-10, into G1); **the mutation practice** — one mutant at a
time, restores asserted, a survivor resolved as a gap or a bad mutant before anything else, claims copied from the
run log (G5); **observe before recording** — a finding reaches a record only after its scenario has run (G8, after a
review finding was once recorded from an inferred premise); **the review loop** — findings fixed on the branch with a red-under-mutant test, a FAIL
re-reviewed, a departure from a nod listed in the PR (§3); **agents' reports are model output**, checked before they
are relayed, and agents leave the committing to the session (§5). §4 gains T4's seats (`settings.json` born,
`.githooks/`, `.gitleaks.toml`, `scripts/guardrails/`). Outside the contract, CLAUDE.md's conventions were trued:
Java 25, Spring Boot for the HTTP services only (the collector is framework-free, D33), and D37's logging. Next
review: at E9's start. **Why:** the contract is the cold-start truth for any session (PRD §9); practice that lives
only in memory or habit is lost at the next cold start. Alex: "go ahead with the contract review and close e0".

## D39 — The nightly dump leaves the ticks to the Parquet archive — **Accepted** (2026-11-22, Alex)

The dump runs with `pg_dump --exclude-table-data=ticks`: it carries what only the database holds — the schema, the
bars, the events, the gaps, the job runs — and the Parquet archive in R2 is the record for ticks (P8). A restore is
the dump, then the ticks reloaded from Parquet (a DuckDB script; built instead as a Java command reading the Parquet
through DuckDB, so it is tested like the archiver — E1-T17's nod, ruling 3, 2026-11-22); it is proven by a restore
drill before it is relied on. Retention is unchanged. **The accepted cost:** ticks from midnight to the 02:30 dump are in neither copy until the
next night's archive — at most 2.5 overnight hours in a worst-case restore, **while the archive is current** (a
restore's `--clean` empties `ticks`, so days the archive has failed to write would be lost too; the runbook's restore
checks the archive first — E1-T17's review, 2026-11-22) (today's full dumps already lose everything
after 02:30; the heal recovers those minutes as bars). **Why:** in the 2026-11-22 dump ticks were 98.6% of the data
(254 MB of 258 MB uncompressed) and every dump copied all of them again — R2 grew ~100 MiB a week and accelerating;
without them a dump is ~1–2 MB and R2 grows by the Parquet's ~5.5 MB a week per market. Amends D34's backup line. B26,
the one-month review (`docs/design/sessions/2026-11-22-the-one-month-review.md`, R1–R2).

## D40 — The data scope after the first month: NASDAQ is the second market; per-second data is derived from ticks — **Accepted** (2026-11-22, Alex)

**NASDAQ** (`IX.D.NASDAQ.CASH.IP`, the PRD's named second market) is added in its own ticket after the collector
follow-ups; capacity is no constraint — the collector at 0.13% CPU, 591 of Grafana's 10,000 series, 2 of IG's 40
subscriptions a connection, the history allowance untouched — the work is the two-market design D25 left for "when a
second market arrives". **Per-second data** is built from the stored ticks on read, with no `CHART:SECOND`
subscription and no extra storage; IG's own second candles are added only if a strategy needs exact intra-second
extremes the conflated tick stream can lose, as their own source (D25). **The DAX's hours** are recorded, not coded
(`docs/reference/ig-dax-hours.md`: IG runs the epic on New York time). **Why:** the ticks are the superset (P6), and
every limit has an order of magnitude to spare. B26 (R3–R5).

## D41 — Users, keys and jobs: one demo and one live key per user; every job names its environment; public means every platform user — **Accepted** (2026-12-13, Alex)

Every user logs in through Cloudflare Access — **invite-only**: Alex admits users, and no one else can sign up — and
uploads their own IG keys: **at most one demo key and one live key each** (IG provisions no more per environment). A
key is used only by its owner, can be **hard-deleted** by them at any time, and a live key's upload carries a warning: a
live key is a trading credential, and IG has no read-only key. **Every job has a mandatory environment** (`demo` or
`live`); the system sets up its streams — and, later, its trades — against that environment's key. Demo jobs stream
demo markets; live streams will feed a later service that applies the patterns and trades. **Stream data is keyed on
(user, source, market)**: with one key per environment the key is the source (`ig-stream-demo`, `ig-stream-live`), so
the schema stands as it is. **Public** is an optional flag per stream meaning visible to every platform user;
`control-service`'s read model shows a user their own data and everyone's public data, and two users streaming one
market keep two copies (P8). **Quotas** — a cap on streams per user (e.g. three; paid tiers a horizon idea) — are the
admin's, enforced by `control-service` when a job is saved; the collector enforces only IG's hard limits (20 markets a
key: 40 subscriptions, two a market) and refuses an invalid job (P9). **Why:** IG's own provisioning makes a key and an
environment one thing; keyed data and public reads then need no new dimension. Refines D16's multi-user era and D31's
user model. Session record: `docs/design/sessions/2026-12-13-multi-key-collection.md` (R1–R5).

## D42 — The multi-key collector: a launcher runs one process per key; a key's markets change in place, never by restart — **Accepted** (2026-12-13, Alex)

A **launcher** — a separate small process in the collector's image, plain Java, no Spring, no Docker socket — runs
**one child process per key**: it starts a key's child when the key gets its first job, stops it when the key's last
job goes or the key is deleted, and restarts it **only on a crash**. The single-instance lock moves from global to per
key. **A key's child changes its markets in place:** it watches its own job definition and reconciles — subscribing an
added market on the live connection, unsubscribing a removed one — and never touches the others; the heal observes per
market, so a market added mid-session is owed nothing from before it. The one restart is the key itself changed or
deleted. **Each key heals and archives its own data** inside its child, on today's daily schedule, spending its own
key's IG history allowance. **Jobs come from a source behind an interface:** a local file now; `control-service`'s
nudge and fetch (D32) when E9-T8 lands, and the file slots out. Until then one env file per key on the box holds the
credentials; the job file names a key and never holds a secret. **Monitoring:** Grafana is the admin's — an overview
and a lookup dashboard, fed by a per-stream metric and the launcher's health, one healthchecks.io check for the
launcher; each user's own pages (their jobs, keys, shared data, downloads) are E9's. **Why:** one process per key keeps
one key's fatal fault from ending another's capture (B1's 2026-10-03 finding — the collector exits the JVM on fatal
conditions); a restart to apply a change would lose every market's ticks for its seconds, and ticks cannot be healed
— the heal refills whole minutes of bars, never ticks (Alex, correcting the first strawman); and there is no quiet hour
to restart in, since markets trade at different times. Session record: R6–R10. Epic E10.

## D43 — The tick store: Parquet in object storage is the record; DuckDB in-process reads it; Postgres keeps only the hot window — **Accepted** (2026-12-15, Alex)

**The record** of ticks and bars is Parquet in object storage (R2), mirrored to a local drive — written once a market-day
is sealed, never edited (D25, D39). **The read engine** for backtests and research is DuckDB, in-process — Java and
Python read the same files; backtests read a **local copy** of the lake (the box's, or the home mirror), not R2 per run.
**Postgres keeps only the hot window** of ticks (E10-T7); no TimescaleDB. A time-series database (QuestDB, ClickHouse,
Timescale) is added only as a **serving layer, loaded from the record**, and only if a measurement shows the need — the
benchmark spike before E3's engine (B40) is that measurement. **The lake's layout** (E10-T9): Hive-style partitions
`user=…/source=…/market=…/date=…` *(refined 2026-12-16 at E10-T9's nod, R1–R3: `user=<id>/feed=<feed>/market=<epic>/date=<day>/` — the user's immutable id, and `feed=` the capture that wrote the files, since a bars file mixes streamed and healed rows whose own `source` column stays; files `ticks.parquet`, `bars_1m.parquet`)*, files sorted by time with zstd compression, one-minute bars stored and every other
timeframe derived on read (D15), vendor history in the same layout under its own source; no table format (Iceberg, Delta)
until several writers or schema evolution need one — the `archives` table is the catalogue. **Why:** the backtester's
read pattern is ordered scans of a few markets over weeks to years, which a columnar file and an embedded engine serve
best; Parquet is the cheapest storage (≈6 bytes a tick against ≈175 in Postgres), portable, rebuildable and already
proven by the restore drill; a database as the only record would lock the data to one engine and one disk (Timescale's
tiering to object storage is a cloud-only feature) and grow the dumps back. Answers the PRD's open question #4 and the
seed pack's data-platform design §8. Session record: `docs/design/sessions/2026-12-15-tick-storage-format.md`.

## D44 — The collector's entry point: configuration, the key's capture and its threads apart; the jsonl sink retired — **Accepted** (2026-12-19, Alex)

`Main` reads as four steps: **`CollectorConfig`** reads and checks the environment once, every refusal before anything
opens, its `toString()` naming settings and never values; **`ApiKeyCapture`** holds everything one IG API key runs —
opened in today's order (the single-instance lock before any IG contact), run as the boot and the heartbeat, stopped in
today's shutdown order; **`Workers`** owns the named threads and reports the first essential one that died; and
**`ConsoleLog`** is the line every part says. No lifecycle framework and no new dependency: `CaptureAssembly`'s explicit,
conditional shutdown order stays. **The jsonl sink is retired** — the collector always writes to Postgres. **A dead jobs
thread or event writer** leaves capture running and is said as an `ERROR` line on every heartbeat *(the event writer added
2026-12-19 at PR #41's review, Alex: "yes watch the event writer too")*; a dead pump or sweep still exits the process. **Why:** `Main` had become a second
composition root that also parsed configuration and ran threads in three different patterns, with a liveness check that
watched two of five; T5 makes it the per-key child and T4 adds a reconciler, and both would have landed in it. A
lifecycle manager's generic reverse-order stop would close the sink under a pump still writing. The jsonl sink was
E1-T3's evidence path and drove most of the nullable state. A restart for a dead jobs thread would lose ticks the heal
cannot refill. Session record: `docs/design/sessions/2026-12-19-the-collectors-entry-point.md`. Epic E10, T10.

## D45 — The control-plane pattern: `control-service` owns desired state; every service is nudged, fetches its slice and reconciles; market data is read directly — **Accepted** (2026-12-20, Alex)

D32's notify-then-fetch, extended from the collector to every service that acts on users' input — the backtester's,
analytics' and the trading bots' jobs as they come. **`control-service` owns desired state:** jobs, streams,
backtests, bots, validated when saved (shared rules in `core`, as the stream contract already is — E10-T3) and each
carrying `(id, version)`. **A save sends a nudge:** a small Redis message naming what changed — type, id, version —
never the state and never a secret; written through a **transactional outbox** (the change and its outbox row in one
transaction, a relay publishing the row), so a saved change is never left without its nudge. **Each service fetches its
own slice** from `control-service`'s API and **reconciles level-triggered**: the whole desired state against what runs,
the difference applied — a repeated nudge a no-op, a lost one caught by a periodic re-read (E10-T4's reconcile is the
first). **A service keeps running its last-fetched state** while `control-service` is away (P7: collection stands
alone). **No service reads another's control database,** not even through views. **Market data is the exception, being
data, not control state:** ticks and bars are read directly — the `market_data` database as a published read-only
product (D17) and the Parquet lake through DuckDB (D43) — never through an API built for small documents. **Why:**
shared reads couple every service to one schema, so a migration breaks its readers silently, and views turn the tables
into a public contract kept with the same care as an API but with none of its validation, authorisation or versioning;
an API owns its rules in one place. The outbox closes the gap between a save and its message; level-triggered
reconciles make the messages safe to lose or repeat. Alex, 2026-12-20: "the putting in the effort to maintain contract
and client in the controller service and using get requests will be better than allowing other apps to have read
permissions on other dbs via VIEWs". Extends D31, D32; the endpoints, the outbox and the message format are E9's design.

## D46 — Postgres keeps 14 days of ticks; the lake is the tick record and the only long-term copy; a day is pruned only once its file is read back and checked — **Accepted** (2026-12-23, Alex)

**The window:** 14 UTC days of ticks stay in Postgres; a day older than that is pruned, its bars, gaps and events kept.
The daily jobs re-archive a day for at most 7 days after it, so a week separates the last possible re-archive from the
prune. **Pruned only once verified:** each key's collector prunes its own market-days — the manifest's ticks file
fetched from the bucket, its SHA-256 the manifest's, its tick count the database's, then deleted in one transaction
that refuses any other count; any failed check keeps the day and says so (P9). **Row deletes, not partitions:** each
key owns its rows and needs no new rights; the disk stops growing rather than shrinking, at a few GB. Partitioning by
day, with retention as one database-level job, is the model for many keys (backlog B49). **Guards against an
overwrite:** the archive refuses a day past the window and a ticks file holding fewer rows than the lake's
(`archives.row_count`). **A restore** reloads the window, not every day; older days are read from the lake with DuckDB
(D43). **The second copy** is the home mirror, refreshed before the first prune and kept by habit (B41). **Why:** since
D39 the Parquet archive is the tick record and `reload-ticks` is proven on production, so Postgres needs only the days
the jobs still work on; NASDAQ grew the ticks table by ~120 MB a weekday. Alex, 2026-12-13: "it seems fine to have the
most recent week or two, and cull the rest once it is in the bucket"; 2026-12-23: "build it with row deletes, add the
partition backlog item". Amends D39. Epic E10, T7.

## D47 — Every epic closes with its docs true — **Accepted** (2026-12-29, Alex)

Every epic's DoD ends with **the docs true**: every document that cites the epic's code or describes its behaviour — the
Field Manual, the runbook, the component and design specs, the product overview, CLAUDE.md, the READMEs, the docs site —
is audited against the code as shipped and made true before the epic closes. A ticket still keeps the docs it touches true
as it goes; the epic's last ticket is the audit, so what a ticket missed is caught while the change is fresh. **Why:** the
docs drifted ticket by ticket — E10 left the retired jsonl sink, `TRADEBENCH_KEY` and one-market wording in several
places — and drift found late costs more to fix than drift found at the epic's close. Alex, 2026-12-29: "the docs should
have to be updated as a part of every epic as a dod to make sure they dont become stale, and the amount of work becomes
larger to fix". The epic template in `docs/reference/board-format.md` carries it; E10's is T11.

## D48 — The code standard: javadoc on contracts, comments only for the invisible, names that read out of their package — a guardrail, G9 — **Accepted** (2026-12-31, Alex)

**Comments:** javadoc states a contract, mainly on interfaces and public types; an implementation inherits it, never
repeats it. An inline comment only for a constraint the code cannot show. No ticket, decision, review or PR reference in
code or tests: history lives in git and on the board. A comment that no longer says what its code does is a defect.
**Names:** a type's name reads when imported elsewhere — a generic noun takes its domain word (`HealRun`, not `Run`);
stutter is fine where it reads better. A test name states the behaviour in camelCase, under about 50 characters; the why
goes in the assertion message; no `@DisplayName`. **Size:** one responsibility a class, about 300 lines a soft cap.
**Where it lives:** `docs/design/code-standards.md`; guardrail **G9** in `.claude/ai-framework.md` (AI-authored code meets
it); checked mechanically where it can be (the boundary test, D49) and by the `doctrine-reviewer` otherwise — no Sonar or
Checkmarx. **Why:** E10 left 270 history-citing comment lines in main code and 181 in tests, six classes over 370 lines,
and names that only read inside their package. Alex, 2026-12-31: "the comments are for the code, not referencing heaps of
decisions and ticket numbers"; "mainly javadoc and then minimal comments, and also mainly on interfaces"; "a simple
guardrail documentation and AI specialist task". Session `docs/design/sessions/2026-12-31-the-readable-collector.md`
(R5, R6, R10). Epic E11, T10 (the standard) and T6 (applied).

## D49 — The collector is packaged by feature, each feature owning its Postgres code; ArchUnit pins the boundaries — **Accepted** (2026-12-31, Alex)

**The map:** `app` (entry points and wiring only), `launcher`, `streams`, `capture` (ingest and coverage), `belt` (the
resilience belt, renamed from `supervise`), `heal`, `archive`, `jobs`, `events`, `metrics`, and `db` for the shared JDBC
plumbing alone. Each feature's Postgres adapter lives beside the port it implements; the `store` layer package goes.
**The boundary test** (ArchUnit, test-only, in the build): only `app` wires everything; no package cycles; `belt`,
`capture`, `heal` and `archive` independent of each other, `jobs` running heal and archive; `db`, `events` and `metrics`
below the features; `core` and `ig-client` depend on nothing of ours. **Why:** `store` held every feature's Postgres code,
so it and the features depended on each other in cycles — the "loops" Alex finds hardest to read; by feature, classes can
stay package-private and a feature reads in one folder. Alex, 2026-12-31: "happy with the strawman, and the rename yes";
ArchUnit "a good thing to learn and be able to add to the pipeline". Session
`docs/design/sessions/2026-12-31-the-readable-collector.md` (R2, R3). Epic E11, T3.
**Amended 2026-12-31 (Alex, at E11-T3's PR #51 — "go with your recommendations"):** `metrics` sits *above* the features,
not below — it reads the buffers, job runs and launcher health it reports on — so the rule is "only `app` uses `metrics`";
`db` and `events` stay below every other package. Capture's use of the belt's `MarketTelemetry` (a port the belt owns,
capture implements) and `BackoffPolicy` stays, named in the test. The heal's reach into the belt (`isStreaming`) and into
capture (`PostgresStore` for healed bars) are named exceptions until E11-T4 removes them; T4 also splits
`PostgresObservabilityStore` so each adapter sits beside its port. `StatusStore` lives in `events`.

## D50 — Local is the staging environment; the IG demo key is reserved for staging — **Accepted** (2027-01-01, Alex)

**What:** there is no staging server. A release is run locally on the IG demo key, against a local Postgres, before it
deploys to production. Its lake, backups, dead-man ping and telemetry are kept apart from production's. The local build
and its run are kept up to date as new components arrive, so each one can be run and debugged against IG locally.
**The demo key is reserved for staging:** production keeps it loaded but streams nothing on it, and it is the key used
to test, locally and on production. **Not enforced in the app:** which key streams what stays a matter of config
(`streams.yaml`). **Why:** E11 restructured the collector with no behaviour change, and the only real proof of that is
a real IG session before production. Alex expects to run locally far more once other components need IG for API
testing and debugging. Alex, 2027-01-01: "running it in demo mode locally using the demo key would be advisable, making
the local dev the only staging"; "i want builds made and updated when new components come along, and the demo key
reserved in my case for staging". Epic E11, T7 (the first local run); closes B47.
