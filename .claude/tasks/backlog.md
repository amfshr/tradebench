# Tradebench Backlog

> **The pre-ticket staging area.** Requirements and ideas that pop up mid-work land here —
> *captured, not committed* — so they persist across sessions without being re-explained, and
> without forcing a ticket/epic/doc before they're ready. The **board** (`board.md`) holds
> committed work (tickets with a DoD); this file holds what hasn't earned that yet. Items
> graduate from here into an epic/ticket on the board, or into an enduring `docs/` spec; when the
> ticket they were folded into merges they are **closed in place, kept for their evidence** — a
> "— closed <date> (…)" suffix on the heading and a closing line, no entry text deleted *(trued
> 2026-12-13, Alex; was "struck through (or removed)")*. Lean entries, stable `B<n>` ids. The `board-steward`
> agent maintains this alongside the board; the docs site may render it as a "Backlog" view later.

---

## B1 — Stream-jobs service (multi-user, multi-market capture) — its remainder folded into E10-T3–T5 (2026-12-13) — closed 2026-12-22 (E10-T5, PR #43)

**Captured** 2026-09-30 · **Likely home** a future epic (post-E1 spine) · **Trigger** E9 Operator Console gains save-credentials + save-jobs (Alex, 2026-10-03) · **Relates to** PRD §5.1 (stream-job setup), §2 (tenancy/admin) · D16 (one key per account; multi-user creds as encrypted DB data), D17 (DB topology) · IG playbook §7 (single-instance & single-key discipline) · E1-T5 slice C (the belt), E1-T7 (host ruling), E8 (multi-user goes real), E9 (the trigger) · architecture §3.4 (stream-jobs trajectory)

**Folded in part 2026-10-15 (the design session — D32 (3), R6/R11; Alex):** the **control half** — save
credentials, save jobs, the jobs table and its REST + pages — is **E9-T8** (the command plane + jobs
control), after E9's read-only slices. The jobs table lives in the **`control` database owned by
`control-service`**, and **the collector never reads it**: it is nudged on a Redis stream and fetches the
definition from `control-service`'s internal endpoint, applying by `(job id, version)` with a boot and a
slow periodic resync (D32 (3) — the collector reads no other service's tables, D17). **The collector's
consumer side is E9/E1 joint work under E9-T8.** Gap 2 below (`TRADEBENCH_USER` + a `users` row per user)
was closed by **E1-T14** (PR #26, merged 2026-10-16 — the seed renamed `platform`, R10). **What stays here, as is:** N jobs as N
processes (the job manager as a process launcher), gap 1 (the per-job advisory lock), gap 3 (the env file +
unit per job → E1-T7), the isolation findings. The "Config/profiles DB the service reads" bullet below is
superseded by the fetch — kept as the record of the first shape.

The market-data-service's wider role: a **central service running N capture jobs**, not one
hardwired market. Each platform user's broker key = account = **one Lightstreamer session**
multiplexing *that user's* markets (D16: one key per account). So N users → N sessions (one
connection each); markets are subscriptions on the shared connection, not connections of their
own. Threads scale ~linearly with *users* (a capture job = `{session + queues + pump +
supervisor}`), the data rates are tiny, and a single small VM handles family-scale easily; shard
users across containers only if it ever outgrows one box (P7).

Three pieces, all **out of scope for E1-T5** (which stays single-user, config-at-startup):
- **Config/profiles DB** — a `stream_jobs` table (user, provider, account, **encrypted
  credentials** per D16, market set, schedule, enabled) that the service reads to know which jobs
  to run. Adding Dad's market = a row. *(Trued 2026-10-15, D32 (3): the table is E9-T8's jobs table in
  `control`, owned by `control-service`; the collector never reads it — it is nudged, then fetches.)*
- **Multi-user job manager** — reads the config and starts/stops a `CaptureJob` per enabled row.
- **Dynamic reload** — add/remove a market (or a job) to a *live* session without a restart and
  without wobbling the other markets.

**Foundations E1-T5 slice C already lays that this epic reuses** (so it's a slot-in, not a
rewrite): (a) **per-item subscribe/unsubscribe** in the transport — built for §3.5 surgical
recovery, and exactly the primitive dynamic add/remove needs; (b) the **per-session `CaptureJob`
unit** structure — multi-user is then "run N of them." The per-item-vs-rebuild choice is a
transport-layer concern *below* the connection/user layer, independent of the number of users.

**Codebase review 2026-10-03 — the three concrete gaps B1 must close** (each verified against the code):
1. **`SingleInstanceLock` is one global advisory key per service** (`pg_try_advisory_lock(0x7472_6462_0001L)`,
   `market-data-service/…/store/SingleInstanceLock.java`): a 2nd/3rd collector job against the same DB is
   **refused at startup** ("another market-data-service instance holds the advisory lock"). The guard exists
   to protect the **IG key** — no accidental second Lightstreamer connection on a shared key (IG playbook
   §7) — not the database, so B1 scopes it to what it protects: **per job** (keyed on the instance name, or
   better on `(user, source)`). A double-launch of the *same* job stays refused.
2. **Closed 2026-10-16 by E1-T14 (PR #26)** — `Main` reads `TRADEBENCH_USER` through `required()`, no code
   default; `V3__platform_user.sql` renames the seed `platform`. *As captured:* **`Main` hardcodes `USER = "default-user"`** and `V1__baseline.sql` seeds only that user: B1 needs a
   `TRADEBENCH_USER` config + a `users` row per platform user (e.g. Alex's brother). Env-file-per-job is fine
   until D16's multi-user era moves users' broker credentials into app-encrypted DB columns (E8 — pulled
   to **E9-T8** by R11, 2026-10-15: save credentials is B1's control half).
3. **One env file + one service unit per job** (three jobs = three processes) — belongs to the deploy/host
   ticket (E1-T7 host ruling), not the service code.

**Trigger (Alex, 2026-10-03):** "my main concern with the ability to run multiple jobs realistically comes
when I make the E9 dashboard and add user functionality to save credentials and jobs — then we will need to
run multiple jobs." B1 becomes necessary when the **E9 Operator Console gains save-credentials + save-jobs**;
until then single-job is fine. (D16 already places users' broker credentials as encrypted DB data in the
multi-user era / E8 — not re-litigated here; E9 is Alex's stated trigger.)

**Isolation findings (2026-10-03 — design intent, so it isn't lost):**
- **Process-per-job is the isolation boundary.** The service exits the JVM on fatal conditions —
  `System.exit(1)` on pump death today (`Main`); the ruled exhaustion exit via the Supervisor's
  `onExhausted` (slice C rewired `Main` — PR #12, 2026-10-04). Co-hosting jobs as threads in one JVM would let one job's exit
  kill the others — so **B1 = one process per job, never threads-in-one-JVM**; that is what makes "one
  connection must not break another" (Alex's paramount requirement) hold. *Sharpens the "run N" picture
  above — N processes, not N threads; the job manager becomes a process launcher. Alex confirms when B1 is cut.*
- The resilience belt (E1-T5 slice C: `Supervisor` + cores + `StreamControl` + `Buffers` + `Pump`) is
  entirely per-connection instance state — nothing static/shared. Nothing in the belt, the pump, or the
  schema changes for B1.
- **IG level is naturally isolated when keys are distinct** (Alex prod key / Alex demo key / brother's own
  key = three sessions, three LS connections, three rate budgets — `RequestPacer`/`LoginRateGate` are per
  process). D16's "all processes share the account key" caveat only bites when two processes share *one*
  key (e.g. the future EOD heal job sharing Alex's prod key with the live collector — the login stagger).
- **Schema is already multi-job-ready:** `user_id + source_id` in every key (`ticks_dedupe UNIQUE(user,
  source, instrument, ts, bid, ask)`, `bars_1m PK(user, source, instrument, start)`, `bar_gaps_span`
  likewise), `capture_status` keyed `(instance, instrument)`, `service_events` carries `instance`; Flyway
  migrates at connect under its own lock. Different `(user, source)` never collide; the same market captured
  twice by one `(user, source)` dedupes idempotently.
- Witness quarantine (§3.5) needs ≥2 markets per connection to ever quarantine; a 1-market job degrades to
  rebuild-only (by design — no witness ⇒ session-shaped).

**Example job mapping** (jobs 1 and 2 are already distinguishable today — same user, different source):

| Job | user | source | key | instance |
|---|---|---|---|---|
| 1 — Alex, prod, 2 markets | `platform` (R10 — was `default-user`) | `ig-stream-live` | Alex `IG_LIVE_*` | `alex-live` |
| 2 — Alex, demo, 3 markets | `platform` (R10 — was `default-user`) | `ig-stream-demo` | Alex `IG_DEMO_*` | `alex-demo` |
| 3 — brother, his choice, several | new `users` row | `ig-stream-live` or `-demo` | his own `IG_*` set | `brother-…` |

**Its remainder folded 2026-12-13 into E10** (the design session `docs/design/sessions/2026-12-13-multi-key-collection.md`, D41,
D42; Alex): N jobs as N processes — one child process per **key** under a launcher, restarted only on a crash — and gap 1, the lock
scoped per key, are **E10-T5**; the job model behind a `JobSource` interface (a local file now; E9-T8's fetch its second
implementation) is **E10-T3**; the dynamic reload — a market added or removed on a live session, the others untouched, never a
restart — is **E10-T4**; gap 3 is answered by one env file per key on the box (D42). The isolation findings above stand as the
design intent D42 ruled. It leaves the backlog when those tickets merge.

**2026-12-15 — E10-T3 merged** (PR #38, merge `d920d56`, `v0.2.4`): the job model behind a source interface is built — named
`StreamSource` there (R8: the collector's jobs are streams), the contract shared in `core` (R7). B1 stays open for E10-T4 (the
dynamic reload) and E10-T5 (the launcher, the per-key lock).

**2026-12-21 — E10-T4 merged** (PR #42, merge `8133ce7`; ships in `v0.3.0`): the dynamic reload is built — a key's markets
added and removed in place on the running connection, the others untouched, no restart. B1 stays open for E10-T5 (the launcher,
the per-key lock).

**Closed 2026-12-22:** the last of its remainder shipped with **E10-T5**, **PR #43** (merged by Alex 2026-12-22T10:41:13Z; merge
`781c9e7`) — N jobs as N processes: one collector child a key under a launcher, restarted only on a crash (`45bc017`); gap 1, the
lock scoped per key — Postgres's two-int advisory lock on the key's name (`05ae068`); gap 3 answered by one env file a key, each
child given only its own (R4). The control half stays **E9-T8**'s (folded 2026-10-15). **Not deployed:** E10-T4 and E10-T5 ship in
`v0.3.0` (E10-T8). The entry stays here, closed, for its evidence.

**Heartbeat fail-fast during a database outage** (captured here 2026-10-05 from the T9 outage drill) → graduated to
**E1-T10 #22** (the PR #14 review's finding 22: `HealthProbe.publish()` one connection/batch per heartbeat, or
short-circuit after the first pool-timeout failure); no longer a B1 item.

## B2 — ig-client REST resilience (platform-wide), and revisit "resilience lives in the consumer"

**Captured** 2026-10-02 · **First consumer** E1-T6 (heal retry) · **Broad surface** E6 Execution (OMS) · **Relates to** E1-T2 (ig-client), D16, `docs/design/architecture/components/ig-client.md`, the trading-ig research (retry patterns)

**First slice ruled 2026-10-16 (E1-T6's design nod, ruling 6 — Alex):** **Resilience4j's retry** — one
standard for resilience across every service, as for logs and metrics (D33's reasoning); a plain-Java
library, so ig-client stays framework-free; the belt's own `BackoffPolicy` stays for session rebuilds.
This settles the "hand-roll vs standalone Resilience4j" choice below for the healer; the broad rollout
(the wrapper's shape, the "resilience-in-the-consumer" revisit) stays open here until E6.

The **ig-client is the platform's REST foundation, not just the stream wrapper.** As the platform
grows, it carries the whole IG REST surface — OMS orders, market enquiries, dealing rules,
account/positions, activity & transaction history, watchlists, `/operations/application` — consumed
by many services and (via the jar) downstream apps. Today's stance is *"resilience policy lives in
the consumer; the client throws typed errors and lets the service rule"* — right for one consumer,
wrong once there are many (every caller re-implementing retry, and the **failure reason must be
carried through** each hop). When the REST surface broadens we want **basic retry/resilience built
into or wrapped around the client**: typed failure-reason propagation (the taxonomy already carries
it) + retry-with-backoff on transient failures + allowance/rate-limit awareness (the `RequestPacer`),
so every caller inherits sane behaviour by default.

**Decision when it lands:** hand-roll vs **standalone Resilience4j** — *never* Spring Retry /
Spring Cloud CircuitBreaker (ig-client is framework-free by design, T1). A **circuit breaker is
largely the wrong tool for IG** (single downstream, no fallback, no inbound load) — but a shared
**retry + rate-limit + typed-error** wrapper is right. This likely **revisits the
"resilience-in-the-consumer" stance**: a client-side resilience wrapper (an opt-in policy object)
rather than per-consumer loops. **First concrete slice: E1-T6's healer** — transient REST retry,
allowance-aware (weekly `exceeded-allowance` = budget-exhausted, *not* retry). Broad rollout: E6.


**The next slice, ruled 2026-10-16 (Alex):** HTTP-level resilience — retries *and* rate limits on every
IG REST call, logins included — is one standard library everywhere, Resilience4j, as the heal's retry
already is. So `RequestPacer` (IG's requests-per-minute allowance, adjusted at runtime by discovery) and
`LoginRateGate` (≥ 61 s between logins) become Resilience4j `RateLimiter`s, and every ig-client REST call
gets a Resilience4j `Retry` with an explicit transient-only predicate (never a lockout, never an exhausted
allowance). ig-client stays framework-free: Resilience4j is a plain library. **Not** the belt: it decides
*when* the stream session needs rebuilding — silence, deal flags, stuck SDK states, the give-up budget —
domain logic no library knows; the login inside a rebuild is just a REST call through the same limiter
and retry. **Timing:** after E1-T7's first deploy, not before — the pacer and the gate are IG-specific,
tested and proven live, and replacing working code the week of a first deploy is risk for no data benefit.
## B3 — Component-reference docs: full per-jar coverage (the pages are too thin) — folded into E12 (2026-12-30)

**Captured** 2026-10-02 · **Likely home** an Architecture docs pass (D22; docs-only → main, G4), per component as it matures · **Relates to** E2-T6 (component reference born), D22

The `docs/design/architecture/components/*.md` pages are currently a few bullets each — too thin.
Each component/jar deserves **full reference coverage**: **dependencies** (what it pulls in + why)
· **purpose** · **consumers** (who uses it, now + planned) · **client/transport choices + the *why*
not the alternative** (e.g. JDK vs Apache HttpClient; the Lightstreamer SDK) · **ins/outs** (the
API surface — key interfaces in and out) · **resilience model** (what it handles vs delegates, and
the growth path — see B2 for ig-client) · **principles** (the design stances) · **growth seams**
(what's there for future features). Scope: `core`, `ig-client`, `market-data-service`, and each new
module. **ig-client is the first to deepen** (stable + about to be heavily used). Stays *reference*
(D22) — complements, never duplicates, the Field Manual's narrative teaching; can ride the epic that
grows each component or a dedicated docs pass.

**Folded 2026-12-30 into E12** (the docs overhaul — PLANNED, not ruled; Alex, 2026-12-30: "essentially the docs need a major rehaul"): placed at its design session, E12-T1. Closed here when the ticket it lands in merges; the text above is kept.

## B4 — ig-client: a default-assembly convenience (composition-root ergonomics) — ~~folded into E11 (2026-12-30)~~ open again (2026-12-31, E11-T1 R9)

**Captured** 2026-10-02 · **Trigger** a 2nd composition root (today only `Main`) · **Relates to** B2, P6, config discipline (G1)

Observation (Alex): the explicit-DI constructors make every caller re-wire the same standard
collaborators (clock, `Sleeper.SYSTEM`, the `RequestPacer` policy, `LoginRateGate`,
`JdkHttpTransport`) — so `Main` is the de-facto composition root, and a 2nd service would copy that
assembly (duplication + drift risk). The DI itself is **right** (keep it — it's what makes the seams
testable and vendor-swappable); what's missing is a **convenience factory/builder** that wires the
standard **behavioural** defaults so the common case is one call (**P6** — degrade to the simple
case), with the full constructors kept for tests/injection. **Guardrail:** the factory wires
behavioural defaults only (`SystemClock`, `Sleeper.SYSTEM`, the pacer rate policy) — **never
machine-specific config** (env + credentials stay caller-supplied from env, G1). Not now (one
consumer); lands with the 2nd.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled; Alex: "we could pull some relevant backlog items off the board"): proposed home **E11-T5**; its trigger — a second composition root — judged met by the launcher (E10-T5) at the planning, E11-T1 confirms. Closed here when that ticket merges; the text above is kept.

**Returned 2026-12-31 — open again** (E11-T1, R9 — Alex: "happy with the deferrals, we will do them later at a better time, and not bundle too much into the release"): E11-T5 dropped. No second consumer of `ig-client` exists and `control-service` won't call IG (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`), so the trigger stands as captured. Not scheduled; the text above is kept.

## B5 — ig-client REST: segregate by category as the surface grows — ~~folded into E11 (2026-12-30)~~ open again (2026-12-31, E11-T1 R9)

**Captured** 2026-10-02 · **Trigger** the REST surface + consumers multiply (E6 OMS, backtester, charts) · **Relates to** B2, D22, ISP

Observation (Alex): `IgRestClient` is a concrete class with no interface; IG's REST API is large and
splits into natural categories (market data, dealing/OMS, accounts, activity/history, watchlists,
operations). One concrete class is **right today** (YAGNI — one impl, one consumer; T2's "add methods
as needed, drop unused stubs"). As the surface + consumers grow, split into **category-segregated
role interfaces** (e.g. `MarketDataApi`, `DealingApi`, `AccountApi`, `HistoryApi`) so each consumer
depends only on its slice (**ISP**) and can fake it in tests — mirroring the stream side's
role-named-interface / vendor-named-impl pattern. The value is the *category* split (a single giant
interface is no better than the god-class); deferred to multi-consumer, not built speculatively.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T5**, placed at its design session (E11-T1). Closed here when that ticket merges; the text above is kept.

**Returned 2026-12-31 — open again** (E11-T1, R9 — Alex: "happy with the deferrals, we will do them later at a better time, and not bundle too much into the release"): E11-T5 dropped. No second consumer of `ig-client` exists and `control-service` won't call IG (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`), so the trigger stands as captured. Not scheduled; the text above is kept.

## B6 — Field Manual: clean per-part renumbering + name-based cross-references (the merge pass) — folded into E12 (2026-12-30)

**Captured** 2026-10-02 · **Trigger** the "bigger chapters" merge pass · **Relates to** D26, D22

The nine chapters were regrouped into parts (D26) **keeping their original reading-order numbers**,
so within a part the numbers aren't contiguous (Foundations = 2,3,6,7; The market-data service =
1,4,5,8,9). Renumbering now would have broken ~31 in-body cross-references ("chapter 5 is
line-framed", "chapter 8's watchdog", …) and the 9 `Chapter N —` headings. The clean pass:
**renumber per part (1…n) and convert every chapter cross-reference to name-based** ("the
capture-store chapter") so the numbering is reorg-proof for good. Fold it into the **chapter-merge
pass** (making chapters bigger — the other organic Field Manual job) since that renumbers and
rewrites prose anyway; doing it standalone would be pure churn. Also covers the matching heading
cleanup (drop `Chapter N —` from H1s, or renumber them).

**Folded 2026-12-30 into E12** (the docs overhaul — PLANNED, not ruled): placed at its design session, E12-T1 — the overhaul is the "bigger chapters" pass this entry waits for. Closed here when the ticket it lands in merges; the text above is kept.

## B7 — AI operating framework (E0): legible board state, a "how we build" (SDLC) guide on the docs site, and a retrospective practice — its "how we build" guide folded into E12 (2026-12-30)

**Captured** 2026-10-03 · **Likely home** E0 — extend it with tickets, or close it and open a successor (Alex's call; framework §5 records new agents/skills on the E0 family, §6 already schedules a contract review "when E1 ships … and at every epic boundary") + a Build-track docs pass (docs-only → main, G4) · **Trigger** Alex (2026-10-03): "after this epic" — a retrospective session once E1 closes (nearest checkpoint: E1-T5's close — reached 2026-10-04, PR #12) · **Relates to** PRD §9 (AI-workable NFR) · E0 (T1 the contract, T2 agents v1, T3 skills v1, T5 `board-steward` — all done; T4 guardrail enforcement — queued) · `.claude/ai-framework.md` (§1 roles, §2 G1–G8, §3 session protocols, §4 directory standard, §5 agents & skills inventory, §6 evolution) · `.claude/task-workflow.md` · `docs/reference/board-format.md` · D10, D13 (the framework's own decisions) · D20 (lean template; new fields proposed, never invented) · D21/D22 (docs split: Build track = Field Manual + Architecture + Decisions; Use track = Product + User Guide + DSL reference) · D26 (Field Manual parts) · E1 plan T5 § (slices A/B/C + numbered steps — the worked precedent) · E1-T9 (born from a step review)

**The problem, as a reader of the board and the docs site (Alex, 2026-10-03):** "as a reader I don't
understand why it's open or what its tickets were, and there is no user guide or SDLC section in the
[docs] pages — an explanation of what and why: the agents and skills and the intended flows we take
during development." Checked against the artefacts: E0's header reads `ACTIVE (born urgent
2026-09-27)` with four of five tickets done; the one open ticket, **T4 guardrail enforcement**
(pre-commit + CI secret scan, `.claude/settings.json` permissions baseline — neither exists yet),
carries the note "pairs with E1-T1's CI", and E1-T1 closed 2026-09-27; the *why open* lives in one
clause of the board's guide prose ("E0 lacks enforcement (T4)"), not on the epic itself. **E0 has no
plan file** (`.claude/tasks/epics/` holds e1, e2, e9 only), so its tickets carry no metadata lines
and no plan bodies — their detail pages render from the board rows alone. On the site, the contract
(`.claude/ai-framework.md`) and `task-workflow.md` are **not rendered at all** (the content glob
covers `.claude/tasks/**` only; nav groups: Product · Field Manual · Design · Decisions · Reference ·
Inherited · Board) — a site reader meets the framework only second-hand, via the E0 rows and
D10/D13 in the decision log. Note: the D21 **User Guide** seat (`docs/guide/`) is the *end-user* Use
track (Dad, brother) — not the home for this.

**Scope sketch (not ruled — ideation):**
- **A "how we build" section in the Build track** (name and seat TBD — Alex rules; it is neither a
  Field Manual chapter (D22: teaches code paths, with scars) nor an Architecture spec): the roles
  ("Claude proposes, Alex rules"), G1–G8 in plain words, the skills (`/sanity-lap`,
  `/design-session`, `/start-ticket`) and agents (`doctrine-reviewer`, `board-steward`,
  `seed-pack-librarian`, `db-admin`) and when each is used, and the intended flows: cold start →
  design session (answered record filed same day) → ticket (`/start-ticket`: scope check → design
  nod, D13 → branch → build in **slices and numbered steps**, each staged for Alex's review →
  `doctrine-reviewer` → PR restating the DoD, Alex merges) → close-out (board, done history, menu).
  Worked precedent: E1-T5 — slices A/B/C, numbered steps in the commit log (`1/6`, `2a/6`,
  `2b-i/6`, `2b-ii/6`, `3/6`, `4/6`, `5/6`, `6/6` — all landed, PR #12), and a step-6 review that re-ruled exhaustion
  and ticketed E1-T9.
- **Board hygiene for E0:** make its state legible — why it is open, what its tickets were and are
  (a plan file with metadata lines + plan bodies, per `board-format.md`), and **close or extend it
  explicitly** (T4's "pairs with E1-T1" note is stale; the §6 review clause is unexercised).
- **A retrospective practice:** a retro session after each epic and/or spontaneously — what went
  well, what the reviews caught that planning should have, what to change in skills/agents/docs;
  possibly a `retrospective` skill or agent added to the pipeline (framework §5's bar: a repeated
  need, recorded on the board).
- **Strengthen the AI side for** (Alex's list): retrospectives · multi-workflow sessions ·
  support/operations flows · docs-update flows (keeping docs true when the code they cite moves) ·
  end-to-end tasks and **validation tickets** · more formal structuring of tickets into slices and
  build steps. Anything that adds a template field (a slice/step field, a validation ticket type) is
  proposed to Alex first, never invented (D20).

**Alex's words (2026-10-03):** "I'm thinking, after this epic, of having a retrospective session and
maybe creating an agent/skill for this and adding that to the AI pipeline and SDLC lifecycle as
random/spontaneous or after each epic — strengthen the skills and AI to do retrospectives,
multiple-workflow sessions, support, docs updates, end-to-end tasks and validation tickets,
structuring the tickets into slices and build steps more formally, etc."

**Its "how we build" guide folded 2026-12-30 into E12** (the docs overhaul — PLANNED, not ruled): the first scope bullet above only, placed at E12-T1. The board-hygiene and retrospective-practice parts stay open here. The text above is kept.

## B8 — Tick-queue overflow during a prolonged sink hold: spill-to-disk (jsonl) vs simply raising `Buffers.DEFAULT_TICK_CAPACITY`

**Captured** 2026-10-05 (Alex's question during the E1-T9 ticket review; his own assessment: "unlikely") · **Trigger** a real outage that ever approaches the tick-queue bound (`ticksShed` > 0 in a `SINK_FAILURE`, or the shedding announcement in the log) — not scheduled · **Relates to** E1-T9 / D28 (1) (the hold is bounded by the queues; shedding announced) · D27 (Tier 1 fail-closed) · `Buffers.DEFAULT_TICK_CAPACITY` = 100 000 · `ticks_dedupe` (V1 — replay idempotent) · the dead-man alarm (E1-T5 slice C, stale `capture_status`) · P8 · P9 · Field Manual ch. 10 "When the database fails"

The hold (E1-T9) is **lossless until the tick queue sheds** — 100 000 ticks ≈ 18 h of DAX at the normal
rate; bars are unbounded. The dead-man alarm fires within minutes of an outage, so a multi-hour database
outage is an **operator problem first** — the queue bound is the backstop behind a human, not the first
line. Two ways to move the bound if it ever matters:
- **Spill-to-disk (jsonl):** a second durability path — and with it disk-full handling, replay ordering,
  dedupe on replay (though `ticks_dedupe` already makes a replay idempotent), and a replayer to test. Real
  machinery for a case Alex rates unlikely.
- **Simply raise `Buffers.DEFAULT_TICK_CAPACITY`:** the cheap alternative — 100k ticks ≈ 10 MB, so several
  times that is still small; one constant, no new path.

Not scheduled; revisit if a real outage ever approaches the queue bound (the 2026-10-05 drill's 152s outage
shed 0 ticks and peaked at 303 queued writes — far below it).

## B9 — REST-fetch collection jobs (non-streaming) and allowance visibility

**Captured** 2026-10-08 (Alex) · **Likely home** a cross-cutting epic once both apps are deployed and past v0 — the platform web app (E9) *and* the market-data service, one spine exercise · **Trigger** after E1 (T6, T7) and E9's platform app are deployed and off v0 — Alex's call when; not scheduled · **Relates to** E1-T6 (the heal is the same REST primitive — a REST-only job is a scheduled backfill with no stream to heal; D6: a plain scheduled task) · E9 (jobs and the allowance view belong in the console) · B1 (per-user jobs and credentials — the job model B9 extends) · D27/D28 (the collector's resilience tiers apply) · D16 + IG playbook §7 (a REST job on a key a live stream also uses — the shared-key case B1 flags) · P8 (source-attributed always) · IG playbook §4.3 (historical-data allowance — 10,000 candle points/week; 1m depth ≤ 40 days), §6 (request allowances) · `IgRestClient` → `ApplicationAllowance` (`GET /operations/application`; golden `wire/application-allowance.json`), `RequestPacer`, `PacerDiscovery` · the seeded `sources` (`V1__baseline.sql`: `ig-stream-demo`, `ig-stream-live`, `ig-rest-heal`)

**Folded in part 2026-10-15 (R11; Alex):** the **allowance view** folds into **E9-T8** (the command plane +
jobs control) — the request allowances and the historical-data budget shown in the admin area beside the
jobs; the figures' source (the collector's recorded budget events vs `control-service` asking IG itself —
D16's one-key rule) is E9-T8's in-ticket decision. **The REST-fetch job type stays here, as is**, its trigger
unchanged; when it comes it is a second job type in E9-T8's jobs table and a plain scheduled task in the
collector (D6 amended 2026-10-15: a plain executor, no Spring in the collector).

Not every user wants to stream. A **second job type pulls bars by REST** — e.g. one end-of-day fetch of
the day's 1-minute bars per market (other timeframes later), scheduled — instead of a 24/7 Lightstreamer
stream, and the platform **shows the IG allowances that bound it**: the per-account / per-application
request allowances `GET /operations/application` already parses (`IgRestClient` → `ApplicationAllowance`;
`PacerDiscovery` sets the REST budget from the tighter of the two, minus `HEADROOM` because T6's heal spends
the same key), and the historical-data allowance of ~10,000 candle points / week per account (playbook
§4.3, §6 — shared across keys and services) that the T6 heal is also budgeted against. A REST collector
would be another spender on those same per-account budgets — hence *visibility*, not just pacing.

Why it is a growth area for the spine: it is **cross-cutting**, and a clean exercise in thinking the spine
further once both apps are deployed and past v0 —
- **Platform web app (E9):** job definition and UI, the allowance view, per-user credentials — B1's job
  model gains a second job type.
- **Market-data service:** a scheduled REST collector reusing **E1-T6's heal path** (window-clipped, paced,
  allowance-aware — a REST-only job *is* a scheduled backfill with no stream to heal), the
  `RequestPacer`/`PacerDiscovery` budget and the allowance parsing; **its own source name**, e.g.
  `ig-rest-<env>`, so REST-collected rows carry their provenance (P8) beside the seeded `ig-stream-<env>`
  and `ig-rest-heal` sources — never conflated with streamed bars. D27/D28's resilience tiers apply; a REST
  job sharing a live stream's key is the D16 shared-key case B1 already flags (login stagger, one request
  budget).

Not scheduled. Trigger: after E1 (T6, T7) and E9's platform app are deployed and off v0 — Alex's call when.


**Placement, discussed 2026-10-16 (Alex asked where a scheduled Databento download would live):** a
scheduled REST fetch is a second *job type* of `market-data-service` — the data plane, provider-neutral by
name — not a new service and not a reason for Spring there. The job and the user's provider credentials
are saved in `control-service` (D31, D16); the provider client is its own framework-free library jar
(`databento-client`, like `ig-client`); the collector runs the job on its plain scheduled executor (E1-T6's
runner gains a second job type), learns of it by notify-then-fetch (D32) and writes under a `databento-…`
source (P8). **Split into its own deployable** only when bulk downloads need their own lifecycle — memory,
restarts or cost competing with the 24/7 stream (P7). **Open for that epic's design:** D16 decrypts a
user's provider credentials only inside the service that talks to the provider, so how `control-service`
hands the collector a user's Databento key, and who holds the decryption key, is unruled.
## B10 — `Jdbc.lookupId`'s fail-closed refusal of an unknown user/source is unpinned

**Captured** 2026-10-10 (an observation of E1-T10 slice C's doctrine review, outside the slice — a pre-existing gap) · **Likely home** a small E1 test ticket, or folded into E1-T12's acceptance-mode work (the same Testcontainers rig) · **Trigger** the next time a store test is touched, or when E1-T12 stands up the acceptance rig — Alex's call; not scheduled · **Relates to** `market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/store/Jdbc.java` (`lookupId` — E1-T10 #10's shared helper) · engineering playbook §2.3 (fail-closed paths get failure-mode tests) · P9 (fail closed, fail loud) · the seeded `users`/`sources` rows (`V1__baseline.sql` — "schema seeds are the source of truth")

`Jdbc.lookupId` throws `IllegalStateException("unknown <kind> '<name>' — schema seeds are the source of truth; refusing to
invent one")` when a user or source name has no row. That is the fail-closed path the stores lean on, and nothing pins it:
no test asserts the throw. **Small:** one Testcontainers test per store that looks up an unseeded name and expects the
`IllegalStateException`; mutation to verify it — make `lookupId` return `0` instead of throwing → red.

## B11 — Recovery accounting: the inputs to the open `boolean recover()` decision

**Captured** 2026-10-11 (the belt's cloud re-review, `.claude/reviews/2026-10-11-belt-re-review.md` — findings 9, 10 and 17; none gates E1-T6) · **Likely home** the ticket that rules `boolean recover()` — Alex's open item from E1-T10 slice B (its doctrine review's finding 3: `CaptureStore.recover()` returns whether it landed held writes, so a proven episode closes at once — the mechanism option taken on-branch, open for Alex, not a blocker) · **Trigger** that ruling, or the first real outage whose `SINK_FAILURE` row reads wrong — not scheduled · **Relates to** D28 (4) (one `SINK_FAILURE` per episode, `sinkFailures=` counts episodes; the episode dated from its first failure) · E1-T10 #6 ("recovered means a write landed") and #20 (the tail's one no-wait recovery) · `Pump` (`hold()`, `recover()`, `landed()`, `drainTail`), `PostgresStore.recover()`, `Main.join` / `Database.CONNECTION_TIMEOUT` · Field Manual ch. 04, 05, 10

Three accounting gaps in the hold's bookkeeping, each verified by trace in the re-review; no data at risk in any of them — the breadcrumbs lie, the ticks and bars do not:
- **Review 9 (medium) — a bar-side failure with ticks held is counted as a new episode every ~5s.** `recover()` reports `landsHeld` true because the tick batch lands, so `landed()` closes the episode and writes `SINK_FAILURE`; the still-queued bar fails again on the next cycle with the same cause → a fresh episode, `sinkFailures` climbing and `attempts` restarting while the store hammers the failing upsert. Needs a cause that fails `bars_1m` while tick inserts succeed (a row lock held > 30s on the same bar by a manual repair or T6's heal; a statement-scoped cancel). Review's fix: record the write kind that opened the episode and keep it provisional until that kind lands, or carry `attempts`/`since` across an episode closed in the same hold-return cycle.
- **Review 10 (medium) — the stop-mid-hold tail's one recovery cannot finish inside the hook's 5s join.** `drainTail`'s single `recover()` blocks for the pool's full `CONNECTION_TIMEOUT` (5s) while Postgres is down; `Main.join` bounds the pump join at the same 5s, so the hook logs "pump did not stop within 5s" (the wrong story — the pump was doing #20's recovery), skips `sink.close()`, and the "pump failure at shutdown" line is a race. The harness never sees it (`ScenarioRunner.shutdown` joins with `() -> true` and runs `drainTail` inline). Review's fix: join the pump for longer than one pool acquire (e.g. `CONNECTION_TIMEOUT + 2s`, a `CaptureAssembly` constant; the sweep keeps 5s), or have `drainTail` log its own failure/pending line on the pump thread before returning; align chapter 04.
- **Review 17 (low) — `SINK_FAILURE.outageMs` is measured when the episode is proven, not when the sink recovered.** A provisional recovery (`landsHeld=false`) stays provisional until the next bar or batched tick lands, so the quiet gap until the proving write is booked as outage — a 10s Friday-night blip over a closed weekend becomes a row claiming ~49h on Sunday, and a second blip joins the same episode under #6's "episode continues" rule; the console's "sink recovered after Ns" and the row disagree. Review's fix: stamp `recoveredMono` in `recovered()` and write `outageMs` from it (a separate `provenAfterMs` if the proof delay is wanted on the row); exposing test: provisional recovery at t=5s, advance `FakeClock` 3,600s with no data, land a bar, assert `outageMs == 5_000`.

## B12 — Harness hygiene: the runaway guard laundered into a pump death, and where the harness could lie green

**Captured** 2026-10-11 (the belt's cloud re-review, `.claude/reviews/2026-10-11-belt-re-review.md` — findings 11 and 14; neither a belt defect, neither gates E1-T6) · **Likely home** the next ticket that touches the harness (`market-data-service/src/test/…/scenario`) — the review's own suggestion · **Trigger** that ticket; not scheduled · **Relates to** E1-T11 (the harness; its contract — a guard tripping "ends the run as an error, not an exit", `59238f0`) · E1-T10 #19 (a throwing sweep is deliberately `supervisor.die(e)`) · E1-T12 (acceptance mode's observables) · `ScenarioRunner`, `FakeSleeper`, `FakeStreamTransport`/`FakeConnection`, `ScriptedCaptureStore`, `PostgresStores`, `Observed` · G5 (a test that can pass for the wrong reason)

- **Review 11 (medium) — the harness launders its own runaway guard into a verdict on the system.** `FakeSleeper`'s guard throws a plain `IllegalStateException` inside `Pump.cycle()`; the runner rethrows only `HarnessError` and treats every other RuntimeException as the pump dying — a `DB_ERROR{cause: "…runaway wait…"}` row, `exitAsked = "pump died → exit(1)"` and the full shutdown — so a stop()/deadline bug that makes the pump spin, or a fixture whose `dbUp` is scheduled past `until`, is reported as a system verdict a test asserting `exits.size()==1 && how().startsWith("pump died")` can accept. The `BUSY_LIMIT` guard and a `probe.publish()` throw inside the hook launder the same way; the runner's contract comment is stale on its third item. Review's fix: give the guard its own type (or have the runner's `onSleep` wrapper throw `HarnessError` when `sleeps > maxSleeps`), wrap `observeWire`'s throws likewise, reword the contract to the current `die()` semantics.
- **Review 14 (low) — where the harness could lie green: the instrument's limits worth writing down.** (a) `finish()` flushes the store directly, bypassing `Pump.flush()`/`landed()` — a provisional episode whose closing ticks arrive in the last hook never records its `SINK_FAILURE`, and the single `cycle()` can enter `hold()` on a broken sink and run to the guard; (b) acceptance observables are presence-by-timestamp (`tick@ms`/`bar@s`, no bid/ask/OHLC/epic), the dedupe constraint hides a doubled write, heartbeats are in-memory snapshots in both modes, `capture_status`/`bar_gaps` are `count(*)`'d and `severity`/`category` are not read — chapter 10's "reads the rows back as the observables" over-claims and the test names' "exactly once" is unprovable from these rows; (c) unexpressible orderings — the clock never advances inside `stream.rebuild()`, `FakeConnection.close()` fires the farewell synchronously so chapter 10's `[STREAMING(new), DISCONNECTED(old)]` race is never produced at system level, `serverAnswers` always greets and confirms, the fake's refusal knobs (`refuseUnsubscribe`/`failSubscribeOf`) reach no `Event`, a status aimed at a torn-down connection vanishes at the generation gate with no `HarnessError`, handles stay active after `close()` and update listeners are not generation-gated; (d) fidelity — `ScriptedCaptureStore` fails a tick at `write()` where `PostgresStore` fails at `flush()`, and `Observed.landed` means different things per mode; (e) anchoring — three stale comments, a weak inequality (`landed.size() < ticksDelivered` where 29 of 40 is derivable), `ReplaysTest` covering 4 of 14 line kinds. Review's fix: `finish()` through a `Pump` method; a `failAtFlush` mode and one flush-edge scenario; read tuples and `capture_status` rows back in acceptance mode; expose the refusal knobs as Events; `activeFor` throws when closed; state `landed`'s per-mode meaning; fix the comments and the test name. The two mutation claims the finders made were checked by the review and hold (deleting the pump's idle flush is caught; replacing the post-rebuild clock re-read with `now` is caught at unit level).

## B13 — Replay curation: the scar header, the busy test's count, the `DLG_FLAG` premise, the exporter's truncation

**Captured** 2026-10-11 (the belt's cloud re-review, `.claude/reviews/2026-10-11-belt-re-review.md` — finding 13, low; its (e) PLAUSIBLE) · **Likely home** the next fixture added to the replay library (`market-data-service/src/test/resources/replays/`) — the first outage Tradebench itself survives, exported through `scripts/export-replay.sh`'s `tradebench` branch · **Trigger** that fixture; not scheduled · **Relates to** E1-T12 (ruling 1 — every header carries `recorded`/`modelled`; ruling 2 — the two dropped fixture families and the weekend drop's evidence) · E1-T11 (the T11-era scar export) · `Replays.parse`, `ReplayAcceptanceTest`, `scripts/export-replay.sh`, the replay README · Field Manual ch. 10 "The replay library (E1-T12)" · the E1 plan T12 § and the board's T12 row (the premise to true — planning markdown, the `board-steward`'s surface)

Four small gaps, none a belt defect: **(a)** the gold scar fixture (`2026-08-04-silent-while-connected.jsonl`, the T11-era export) carries no `recorded`/`modelled` sections while chapter 10 and ruling 1 say every header carries both, and `Replays.parse` requires neither — the two tests that lean on it hardest anchor on a comment; **(b)** `ReplayAcceptanceTest`'s busy window pins `CONNECTION_STATUS == 1` and the allowed row types but not the `MARKET_STATE_CHANGE` count its comment claims ("the two DEAL flags are the only rows") — derivable as 2 from `Buffers` with all 4,384 ticks DEAL, and absent; **(c)** the E1 plan T12 § and the board's T12 row still say the prototype's `dealflag` column gives "real `DLG_FLAG` transitions" while the replay README and the weekend-drop ruling say every row reads DEAL — the drop's evidence and its premise contradict each other in the record; **(d)** `scripts/export-replay.sh` truncates `$out` before `psql` has succeeded (under `set -euo pipefail` an abort leaves an emptied tracked fixture) and validates nothing about the header; **(e)** PLAUSIBLE, for the curator: the 2026-08-10 header's own arithmetic implies a prototype-side clock reset ~11s into the window that `recorded` does not mention — whether it was a connect/rebuild is unproven, and the test's `connect == [0]` is a claim about our rig's modelled boot, consistent with the nod. Review's fix: add the two sections to the scar header and make `Replays.parse` require them; `assertEquals(2, o.events(MARKET_STATE_CHANGE).size())`; true the plan's premise; write the export to a temp file, validate the header, then `mv`.

## B14 — The session verdict's `≥ 2` is absolute, not relative to the session's size (N > 2 markets) — folded into E10-T4 (2026-12-20) — closed 2026-12-21 (E10-T4, PR #42)

**Captured** 2026-10-11 (the belt's cloud re-review, `.claude/reviews/2026-10-11-belt-re-review.md` — finding 15, low, PLAUSIBLE; a design question, not a defect) · **Likely home** the nod that adds a third market — Dad's NASDAQ, Richard's three to five (Alex, 2026-10-11, at E1-T12's doctrine review: "when there are several users, it will be easy to have sessions with more than two markets") · **Trigger** that nod; not scheduled · **Relates to** IG playbook §3.4 (the two-market argument the rule ports — "at N=1 the ladder always runs") · `StalenessWatchdog` (`stale.size() >= 2` renders the session verdict) · E1-T10 #33 (the one-sweep hold) · E1-T12 ruling 4 and E1-T13 ruling 1 (the session ladder's reset) · B1 (multi-market sessions per user) · Field Manual ch. 08

`stale.size() >= 2` renders a session REBUILD with no per-market surgery first, whatever N is. The rule is a port of the playbook's two-market argument; nothing argues it for N > 2, and the record now expects three-to-five-market sessions soon. Five markets, two thin at dawn (the recorded 2026-08-05/08-10 DAX pattern), three streaming: at 90s both thin markets are stale → every healthy feed is torn down, each with a candle gap and a `RECONNECT{replayed=false}`. A decision for Alex when the third market lands: all (or a ruled majority of) non-stood-down markets stale together, a minority getting market surgery first.

**Folded 2026-12-20 into E10-T4** (its design nod, R8; Alex): the session verdict becomes relative — a whole-session rebuild
needs at least 2 stale markets and at least half of the non-quarantined ones. It leaves the backlog when T4 merges.

**Closed 2026-12-21:** shipped with **E10-T4**, **PR #42** (merged 2026-12-21; merge `8133ce7`; commit `9347e76`) — the session
verdict relative: a whole-session rebuild needs at least 2 stale markets and at least half of the non-quarantined ones, tested at
exactly half and at the floor of two; nothing changes for up to four markets (the PR body). **Not deployed:** it ships in `v0.3.0`
(E10-T8); production runs `v0.2.5`. The entry stays here, closed, for its evidence.

## B15 — The remaining lows of the belt's re-review: the Tier-2 writer's liveness, small cleanups, the config-shaped lows; the heartbeat's untested lock wiring (E1-T13's doctrine review) — folded into E11 (2026-12-30) — homed in E11-T6 (2026-12-31)

**Captured** 2026-10-11 (the belt's cloud re-review, `.claude/reviews/2026-10-11-belt-re-review.md` — findings 18, 19, 20 (a)–(h), and 16; each verified by trace, none gates E1-T6) · **Likely home** a hygiene slice after E1-T6, or the cloud review of T6 — Alex's call · **Trigger** either; not scheduled · **Relates to** D29 (3) (the Tier-2 writer) · D29 (1) (the stand-down bound rests on the snapshot re-teaching the flag — 20 (d)) · D29 (5) as E1-T13 amends it (16) · D27 (2) · `QueuedEventLog`, `Main`'s heartbeat loop, `Supervisor`, `IgStreamControl`, `Database`, `PostgresStore`/`PostgresObservabilityStore`, `FakeClock`/`FakeSleeper` · config discipline (CLAUDE.md: every CLI/job names its instance before acting) · Field Manual ch. 10 · E1-T13 (`SingleInstanceLock.verify()`, `Main.verifyLock`, `CaptureAssembly`) · E1-T7 (the deploy ticket, where the heartbeat/exit contract is next touched)

- **E1-T13's doctrine review, judgment 1 (2026-10-11) — a testable `heartbeat()` on `CaptureAssembly`, the lock as a port.** `Main.verifyLock`'s wiring — three lines, the same shape as the untested thread-alive exits beside it — is driven by no test: `SingleInstanceLockTest` covers the lock's logic and all three standings (HELD / REACQUIRED / UNVERIFIABLE) plus the refusal on a real Postgres, but nothing exercises the heartbeat loop calling it and exiting on a refusal. Judged acceptable at T13 (the untested lines are wiring). The fix: a `heartbeat()` on `CaptureAssembly` taking the lock as a port, so the harness drives the heartbeat's checks (lock, thread liveness) and the exit they ask for. **To ride E1-T7** (deploy), where the heartbeat/exit contract is next touched. **Narrowed 2026-10-17 — E1-T7 took the step-order part; the rest stays open here and waits for its next trigger** (recorded at the T7 doctrine re-review's request, 2026-10-17, PASS-WITH-FINDINGS, finding F2). Delivered by T7 (`480b22d`): `market-data-service/…/app/Heartbeat.java` (a class of its own, not a `heartbeat()` on `CaptureAssembly`) and `HeartbeatTest` — one heartbeat's steps in order, as ports: re-verify the single-instance lock, publish `capture_status`, ping the dead-man check, log the summary line; a step the instance lacks is skipped; two mutations killed (the order, the skips). **Still open, none driven by a test yet:** the thread-liveness backstops (the pump and supervisor `isAlive` exits stay in `Main`); the lock-refused-to-exit path; `Main`'s null wiring of the lock and the ping into `Heartbeat`.
- **Review 18 — the Tier-2 writer thread has no liveness backstop.** `QueuedEventLog.deliver` catches `RuntimeException` only, so an `Error` from the delegate (an OOM in Jackson's `detail().toString()`, a `NoClassDefFoundError` on first driver use) ends the `capture-events` thread; `Main`'s heartbeat loop checks the pump and supervisor threads and never `eventsThread`. After 1,000 more belt events the queue is full and every later `RECONNECT`/`WATCHDOG_STALE`/`FEED_DEAD` row is dropped while the process lives on — not silent (the JVM prints the Error, `eventsQueued=1000` pins, `eventWriteFailures=` climbs, each drop a console line), but the pump and the supervisor get an exit on death and the writer does not (chapter 10 names only those two threads). Fix: `if (!eventsThread.isAlive())` in the heartbeat loop (log FATAL and exit, or restart the writer); `catch (Throwable)` in `deliver()` so the cause is logged.
- **Review 19 — small cleanups the range leaves.** (a) `streamDown` ≡ `downReason != null` everywhere — one fact checked twice; (b) the re-arm sequence spelled at two live sites in two orders (inert) and half again on the rebuild path — one `rearm(epic, mono)` would fold the two live sites; (c) `PostgresStore` and `PostgresObservabilityStore` spell the same two user/source SQL literals (the two `InstrumentIds` caches are deliberate, #10; the lookups are not); (d) the watchdog's session verdict is four coupled fields, `fed()`'s `isEmpty()` arm setting the flag on every tick in steady state; (e) `FakeClock`/`FakeSleeper` beside ig-client's `FakeTime` (constrained by ig-client's "depends on nothing of ours"; `PumpTest`'s `NO_SLEEP` lambda could be a `FakeSleeper`); (f) `Database` renders `socketTimeout` with `toSeconds()`, so a sub-second value becomes "0" = disabled — only the package-private test overload can pass one.
- **Review 20 (a)–(h) — the remaining lows**, each verified; (g) is the `rebuild()` "returns false" javadoc nit E1-T13's docs increment takes as 12 (j). **(h) is the one with a data consequence:** `TRADEBENCH_EPICS` is split, stripped and filtered but never de-duplicated or checked for emptiness — a repeated epic makes `IgStreamControl.connect()` subscribe two PRICE+CHART pairs and keep only the second's handles (a `HashMap.put` overwrite), so every tick is delivered twice into `Buffers` and a later RESUBSCRIBE or quarantine drops only the owned pair while the orphan streams until the next `closeStream()`; and `TRADEBENCH_EPICS=','` passes `required()` (non-blank) → `epics=[]` → a service that connects, subscribes nothing and heartbeats healthy with `ticks=0`. The empty case is pre-belt; the orphan-handle consequence is new to the per-market bookkeeping. Fix: `.distinct()` the stream and throw `IgFatalConfigException` on an empty list (config discipline: the runner names its outputs before acting). The others: (a) PLAUSIBLE — the rebuild path stamps `flagClearedMono` after the subscribes went out, so a PRICE snapshot landing in the microseconds before the stamp reads a CLOSED market as open and tick-silent, one extra rebuild if the race is ever won (run `reasking(survivor)` before the rebuild); (b) PLAUSIBLE — `Observation.Subscribed` carries no stamp, so a confirm from a pair a Retry replaced is credited to the new attempt — harmful only under a leg-alternating flap; fix (a) and (b) together by stamping before the subscribes; (c) CONFIRMED — the FAILED re-ask `rebuild(downReason, now)` drops the epic and detail the first attempt carried, so re-asked `SUBSCRIPTION_REJECTED`/`CONNECTION_DEAD` rows name nothing (keep `downEpic`/`downDetail` beside `downReason`); (d) PLAUSIBLE — the weekend stand-down bound rests on a CLOSED item's snapshot parsing as a full tick (`parseTick` needs TIMESTAMP, BID, ASK and DLG_FLAG all present); if IG sends the flag with blank prices the flag is never re-taught and the closed pair is judged dead from Saturday 10:00 — teach the flag independently of a full tick parse, and capture one real weekend snapshot before T6 leans on the bound; (e) PLAUSIBLE — the 1,000-slot refuse-newest queue has no severity-aware admission, so a backlog of INFO `connection_status` rows could refuse a later `FEED_DEAD` — no paced belt path sustains the rate it would take, and `FEED_DEAD`'s console line always precedes the write; belt-and-braces only; (f) PLAUSIBLE — the `synchronized setPerMinute` can wait up to a window behind an `acquire()` sleeping under the monitor (pre-range code), practically unreachable at boot. 20 (i), the G1 note on PR #24's own diff page (pre-redaction values at `-` lines, inherent to the pinned base), is closed by the PR's closure and its branches' deletion.
- **Review 16 — a subscribe snapshot counts as "data" and closes the D29 (5) ladder (PLAUSIBLE).** `fed()` closes the session ladder on any `lastTickMono` advance, `Buffers.onTick` stamps receipt time regardless of the update's own TIMESTAMP, and the MERGE default (no `isSnapshot()` filter, no `setRequestedSnapshot`) delivers each item's last known values on every (re)subscribe — the very snapshot D29 (1) relies on to re-teach the flag — so a zombie that answers every subscribe with a snapshot and then sends nothing would be rebuilt every ~90s plus the handshake, not every 10 minutes; the 2026-08-04 scar cannot settle it (the prototype never asked the zombie) and the harness's `serverAnswers` never delivers a snapshot. **Moot: E1-T13 ruling 1 merged 2026-10-11 (PR #25)** (`319b52c`, merge `287e14e` — the session ladder is time-decayed; data no longer resets it at all, so there is no data door for the snapshot to open) — noted here so the record shows why no fix was made. If that change were ever reverted the review's fix stands: close the ladder on data-time advance (`lastTickAt` newer than at the verdict), or carry `ItemUpdate.isSnapshot()` through `TickUpdate` and skip only the ladder reset for snapshots.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T6**; each item re-checked against E10's code first (e.g. 20 (h) names `TRADEBENCH_EPICS`, retired at E10-T3) and fixed or recorded moot with its reason. Closed here when that ticket merges; the text above is kept.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T6** (comments and names, D48), its small cleanups. An item that would change behaviour (e.g. review 18's exit when the events thread dies) is raised to Alex, not built there — E11 changes output only at E11-T9 (R7).

**Settled at E11-T6 (2027-01-01)** (branch `e11-t6-comments-names`; Alex: "yep i go with your recommendations"). Closed here when
T6 merges; the text above is kept.

- **Fixed on the branch, no behaviour change:**
  - 19 (a): `RebuildLadder`'s `streamDown` flag folded into `downReason`.
  - 19 (b): one `Supervisor.reask(epic)` replaces the two re-ask sites.
  - 19 (c): `Jdbc.userId` and `Jdbc.sourceId` replace 19 copies of the two SQL texts in seven stores.
  - 19 (f): documented — `Database.connect`'s socket timeout counts whole seconds; less than a second means none.
  - Judgment 1 (a), (b): the heartbeat's lock-refused exit and the dead-worker backstop exit static over an exit port, driven by `ApiKeyCaptureExitsTest` (6 tests, mutation-verified).
- **Moot, with the reason:**
  - Judgment 1 (c): the lock is a final field, never null; the jsonl sink is retired; a null ping is `Heartbeat`'s own tested contract.
  - 18 (liveness): the `capture-events` writer is watched; its death is an ERROR line every beat (`Workers`, `ApiKeyCapture`).
  - 19 (d): the watchdog's session verdict is two fields and time-decayed; `fed()` is gone.
  - 19 (e): kept by design — ig-client depends on nothing of ours; `PumpTest`'s `NO_SLEEP` deliberately holds the clock still.
  - 20 (a): the re-ask is measured by the update count taken before the rebuild, not by a stamp.
  - 20 (g): `rebuild()` returns an `Outcome` now.
  - 20 (h): the stream catalogue refuses empty and repeated market lists, de-duplicates shared markets and refuses a key with no stream, at boot and on every reconcile (`StreamCatalog`, `StreamReconciler`, `CollectorConfig`).
  - 16: already moot (above).
- **Closed as accepted (Alex, 2027-01-01):**
  - 18, `catch (Throwable)`: the writer's death is already loud every beat.
  - 20 (e), no severity-aware admission to the event queue: `record()` logs before it writes; no paced path sustains the rate.
  - 20 (f), `setPerMinute` behind a sleeping `acquire`: practically unreachable at boot.
- **Moved to B57:** 20 (b), 20 (c), 20 (d).

## B16 — A session that streams but confirms no subscription should give up

**Captured** 2026-10-11 (while writing Field Manual chapter 11, `docs/field-manual/market-data-service/11-the-belt-end-to-end.md` §7 "Every market rejected" — an E1-T13 follow-up; the premise about what the SDK reports is **unverified**) · **Likely home** E1, a belt follow-up — Alex's call · **Trigger** the first real all-rejected outage (its `connection_status` rows settle what the SDK says), or E1-T7's deploy; not scheduled · **Relates to** the re-review's finding 4 (`.claude/reviews/2026-10-11-belt-re-review.md`) · E1-T13 ② the Supervisor's latent paths (`7167b36`) · chapter 11 §7

**Mechanism:** when every market's subscription is rejected, the witness core renders a Rebuild per lapse (~32s cadence);
`Supervisor.applyStatus` resets `consecutiveFailures`, `rebuildsConnected` and the budget clock on any streaming status. So if
the Lightstreamer SDK reports `CONNECTED:WS-STREAMING` for a session with no live subscription — **unverified**: the harness
models the rebuilt connection as *not* streaming, which is why `everyMarketRejectedIsOneSessionShapedRebuildPerWindowNotACrash`
would meet the ceiling — the belt re-logs in about once a minute (the login gate) indefinitely: loud in the record (a
`subscription_rejected` row per rebuild, markets never `connected_streaming`) but never `FEED_DEAD`. **Fix candidates:** count
"connected but nothing confirmed for N minutes" toward the ceiling, or a config-shaped give-up.

## B17 — A quarantined market's span counts as not observing — folded into E10-T2 (2026-12-13) — closed 2026-12-13 (E10-T2, PR #37)

**Captured** 2026-10-17 (Alex's ruling at the E1-T6 PR; the re-review's N6) · **Likely home** the ticket that adds a second market (Dad's NASDAQ the likely trigger) · **Trigger** a second market in one collector · **Relates to** D25 (refined 2026-10-17), E1-T6's heal, `PostgresHealStore.observed`, `MARKET_QUARANTINED`

The heal counts a minute as observed while the connection streams. A **quarantined** market — its pair
unsubscribed by the belt, never re-admitted within a process — still reads as observed, so a missing bar
there could be read as closed. Ruled: treat a quarantined market's span, from its `market_quarantined` row
to the process run's end, as **unknown**, so the heal asks IG (free on closed spans). Not built now: a
single-market collector never quarantines its last market — the belt rebuilds the session instead — so the
case cannot arise until a second market streams beside it.

**The second market is ruled (2026-11-22, D40):** NASDAQ, its own ticket after the collector follow-ups — **B30**, where
this ruling is built.

**Folded 2026-12-13 into E10-T2** (the design session, D41, D42; Alex): built with NASDAQ beside the DAX on the platform demo
key. It leaves the backlog when T2 merges.

**Closed 2026-12-13:** shipped with **E10-T2**, **PR #37** (merged 2026-12-13; commit `05f8b41`) — `PostgresHealStore.observed`
ends a market's observation, within each process run, at its first `market_quarantined` row; the next run starts afresh. Deployed
in `v0.2.2` (2026-12-13 21:26Z); no quarantine occurred at the live check (2026-12-14), so the rule has not yet run on production.
Two lows from T2's doctrine review follow it: B34, B35. The entry stays here, closed, for its evidence.

## B18 — CI keeps no test reports; an intermittent store test — folded into E11 (2026-12-30) — homed in E11-T2 (2026-12-31)

**Captured** 2026-10-17 (E1-T6's merge — a CI `build` attempt on PR #27's head `19bfebc` failed, then passed on re-run) · **Likely home** a small ops/test ticket in E1, or folded into E1-T7 (the CI lane is next touched there) — Alex's call · **Trigger** now (small), or the next CI failure · **Relates to** `.github/workflows/ci.yml` (the `build` job runs `./gradlew build` and uploads nothing; `replay-acceptance.yml` already uploads its test results — the pattern to copy) · `market-data-service/src/test/java/dev/amfshr/tradebench/marketdata/store/PostgresStoreTest.java` (`aTickHeldBeforeItsBindFailsIsStillRecovered`) · E1-T9 / D28 (the sink's hold-and-retry the test pins) · G5 (a test that can fail or pass for the wrong reason)

**Observed once** on CI 2026-10-17 (run 39049703557, attempt 1, head `19bfebc`); passed on re-run (attempt 2); 0 of 20
local runs failed. The error was at line 236 — `sink.recover()` — a `PSQLException` whose message CI did not keep, so the
cause is **unknown**. Two steps, in order: **(1)** make the CI workflow upload the test reports (JUnit XML,
`**/build/test-results/**`) when a build fails (`actions/upload-artifact`, `if: failure()`); **(2)** fix the test (or the
store) from that evidence the next time it fails — not before, since nothing on record says why it failed.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T2**, CI first — a safe base for the large mechanical change. Closed here when that ticket merges; the text above is kept.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T2** (CI, small — R11).

**Step (1) done 2026-12-31 — kept open for step (2):** **E11-T2**, **PR #50** (merged by Alex 2026-12-31T20:21:14Z; merge `a2cf961`;
commit `116e594`) — a failed build now uploads its test reports as the `test-reports` artifact (the failure path proven by run
53027010595, a deliberate red build, then reverted). Its cause is still unknown (nothing captured yet); E11-T2's DoD item was
**amended** (Alex, 2026-12-31: "go with your recommendations") to *fixed from the first captured failure*. This entry stays open until
the next failure's report shows the cause and the test (or the store) is fixed from it. **Trigger** the next CI failure of
`aTickHeldBeforeItsBindFailsIsStillRecovered` — read its `test-reports` artifact first. Since E11-T3 (PR #51) the test lives at
`market-data-service/src/test/java/dev/amfshr/tradebench/marketdata/capture/PostgresStoreTest.java`.

## B19 — A CHART snapshot may heal a bar-silent episode

**Captured** 2026-10-18 (E1-T15's doctrine review, finding 6) · **Likely home** the next belt ticket (E1) · **Trigger** observe it on the box's logs, or the next belt ticket · **Relates to** D35 (a snapshot is not news — the PRICE leg) · E1-T15 · `Buffers.onSealedBar`, `lastBarMono`

`Buffers.onSealedBar` stamps `lastBarMono` on every sealed candle. If IG's CHART snapshot repeats the last sealed
candle, a dead CHART leg would be healed by each resubscribe, the way the PRICE leg was before D35. **Unobserved:**
no record shows a CHART snapshot.

## B20 — The reconnect row mislabels a host suspension

**Captured** 2026-10-18 (E1-T15 phase B) · **Likely home** a belt follow-up (E1) — Alex's call · **Trigger** none set — it matters only on a host that sleeps, which the box does not · **Relates to** E1-T15 finding 2 (the host suspended — D35) · `ReconnectClassifier`, `Supervisor` (the reconnect row's `wallOutageMs`, `hostSlept`)

On 2026-10-16 the reconnect rows after an eight-minute suspension read `hostSlept:false`, with `wallOutageMs` of about
600. The connection noticed the drop only after waking, so the outage measured was the short one after the wake. The
watchdog itself was right and rendered no verdict. Cosmetic for the record.

## B21 — The `stream connected` log line prints the IG account id — folded into E1-T16 (2026-10-30) — closed 2026-10-31 (E1-T16, PR #32)

**Captured** 2026-10-18 (E1-T7's first production deploy) · **Likely home** the next collector release (E1) — small · **Trigger** the next collector release · **Relates to** G1 (everything in `.env*` is personal — Alex, 2026-10-10) · E1-T7 (the logs exported to Grafana Cloud, D33) · `market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/supervise/IgStreamControl.java` (`stream connected: account …`)

The line logs `session.activeAccountId()` in full. The account id is an `.env` value, so personal under G1. It reaches
the console and Grafana Cloud's logs — neither is public. **Fix:** log the account masked, or omit it.

**Folded 2026-10-30 into E1-T16 (the design nod's ruling (b); Alex):** the account id is masked in the `stream connected`
line — T16's increment ③, released with it as `v0.2.0`. It leaves the backlog when T16 merges.

**Closed 2026-10-31:** shipped with **E1-T16**, **PR #32** (merged 2026-10-31, `v0.2.0`; commit `599f035`). The entry stays
here, closed, for its evidence.

## B22 — Leave the archived days out of the nightly dump — folded into E1-T17 (2026-11-22) — closed 2026-11-22 (E1-T17, PR #35)

**Captured** 2026-10-18 (Alex, after the first deploy: "erase previous dumps … keep the latest three") · **Likely home** an ops follow-up (E1) — small · **Trigger** R2 storage passing the free 10 GB · **Relates to** E1-T7 (`deploy/backup.sh`: dailies > 8 days and weeklies > 29 days deleted, D34 R4) · E1-T6 (the Parquet archive) · runbook §6 (restores)

Ticks dominate the dump's size, and every closed day's ticks and bars are already in R2 as Parquet, the permanent
copy. Shrinking retention to three dumps would cost restore points for the small tables that exist nowhere else
(events, `job_runs`, later profiles and configuration). Excluding archived days keeps every restore point and a
small dump. A restore then needs the archive re-imported for history — the runbook would say how.

**Answered 2026-11-22 by D39** (B26's design session): the dump leaves out *all* the ticks, not only the archived days'
(`--exclude-table-data=ticks`; the bars stay in it — small), with the DuckDB reload and a restore drill. The work is the
backup item of the proposed "Collector follow-ups after the first month" ticket; this entry leaves the backlog when it lands.

**Folded 2026-11-22 into E1-T17** (Alex cut the ticket: "yes cut the follow-ups ticket and do the nod"): the nod's ruling 2
(`backup.sh` with `--exclude-table-data=ticks`, live from the `v0.2.1` deploy), ruling 3 (`reload-ticks`, a Java command in
`market-data-service` reading the Parquet through DuckDB) and ruling 4 (the restore drill, the runbook §6 rewritten). It
leaves the backlog when T17 merges.

**Closed 2026-11-22:** shipped with **E1-T17**, **PR #35** (merged 2026-11-22, `v0.2.1`; the ticket closed by Alex 2026-12-13) —
as D39 answered it, the dump leaves out all the ticks, not only the archived days'; the restore drilled twice and
`reload-ticks` run on production 2026-12-13. The entry stays here, closed, for its evidence.

## B23 — Review a managed Postgres against the box's own

**Captured** 2026-10-18 (Alex: "maybe look at other providers for the dbs") · **Likely home** E9 or later — a design question · **Trigger** real money trading, or the box's Postgres outgrowing its disk · **Relates to** D17 (database topology) · D34 (the box) · B22

Market data is the heavy database and grows every trading second; profiles, configuration and analytics stay light.
Postgres on the box costs nothing beyond the server. Managed free tiers stop around half a gigabyte, and paid
plans start above the box's whole price. A managed service earns its keep when someone else should own uptime
and point-in-time recovery.

## B24 — An adaptive tick-silence threshold, so a thin market is not judged dead

**Captured** 2026-10-19 (Alex: the overnight resubscribes "feel like noise") · **Likely home** a belt ticket (E1) with its own design nod (D13) · **Trigger** whenever the archive holds enough weeks — computed from the Parquet, not Grafana (2026-10-30; was: two weeks of E1-T16's tick-gap histogram in production) · **Relates to** D27/D29 (the watchdog's per-market resubscribe at 90 s) · D35 · E1-T6 (the Parquet archive) · E1-T16 (the tick-gap metric) · the replay fixture `2026-08-05-dax-thin-at-dawn.jsonl` · P9

Observed on the first production night: 15 `resubscribe · TICK_SILENT` verdicts on DAX between Mon 2026-10-19 00:52Z
and 04:37Z, while it ran at 430–750 ticks an hour (thousands after the 07:00Z open). No rebuild and no data loss: each
resubscribe takes milliseconds and its snapshot restores the latest price. With one market subscribed there is no
witness to tell "quiet" from "dead". The standard remedy is a threshold learnt per market from its own recent gaps —
silent only when the gap exceeds both 90 s and a multiple of the market's typical gap at that hour — with no trading
calendar, keeping the "no hours config" principle. Decide with the evidence — the archive's tick gaps, by market and hour (2026-10-30) — not before. The cost of a
false alarm stays low; a missed dead feed stays the expensive error (P9).

**The evidence is already in the archive (2026-10-30).** It need not wait for E1-T16's tick-gap histogram: every tick's
timestamp is in the R2 Parquet archive, so the gap distribution by market and hour of day can be computed from the archive at
any time, over months. The archive is the better source anyway — the Grafana free tier keeps 14 days, so telemetry ages out;
the archive does not.

**Evidence 2026-11-22 — the thin hour (the one-month review, B26 R5; `docs/design/sessions/2026-11-22-the-one-month-review.md`,
`docs/reference/ig-dax-hours.md`).** The DAX on IG trades around the clock on weekdays, with one thin hour every weekday:
**17:00–18:00 New York** (21:00 UTC while the US is on summer time, 22:00 after) — the US index futures' daily break. About
250–500 ticks in it (256–472 observed) against 9,000–12,000 in a busy hour; most of the archive's missing bar-minutes fall in
it (the heal finds IG has no candles there either). Overnight runs ~5,000–7,000 ticks an hour. The hour moves with the US
clock change, not the EU one. A per-market, per-hour threshold learnt from the archive would see this hour as quiet, not dead.

**Note 2026-12-13 — the feed thinned in December (Alex's review of the archive).** About 40% fewer ticks from the week of
2026-11-30: 160–206k ticks a weekday in October and November, 103–124k in December; the busy hours' seconds carrying a tick
fell from 95% to 89%. Partly a calmer market — the week of 11-30 ranged 274 points a day — but the week of 12-07 moved
normally (426 points a day) on fewer ticks. Nothing was lost.

## B25 — A weekly mirror of the R2 bucket on the Mac — folded into E1-T17 (2026-11-22) — closed 2026-11-22 (E1-T17, PR #35)

**Captured** 2026-10-25 (Alex: "a weekly backup job that I can set to run on the Mac to file and backup all the stored objects in R2") · **Likely home** an ops follow-up (E1, after T16) — small · **Trigger** Alex's call — he asked for it after the E1 close-out · **Relates to** D34 R4 (the dumps and Hetzner's backups) · E1-T6 (the Parquet archive) · B22 · G1 (the R2 credentials stay out of the repo)

A third copy, at home: `rclone sync r2:<bucket> <a local folder>` once a week from a launchd job on the Mac,
with a read-only R2 token of its own (not the box's read-write one), its env file outside the repository, a log, and a
check it ran. `sync` mirrors deletions, so the dumps the box retires leave the mirror too; `copy` keeps everything.
Which one — and whether the mirror keeps its own history — is the decision. The Parquet archive is the part worth
keeping forever; the dumps are rolling by design.

**Evidence 2026-11-15 (done once by hand, the data-and-storage review).** The read-only remote exists: `r2ro`, from
`~/.config/tradebench/r2-readonly.env` (outside the repository; loaded with `set -a; . <file>; set +a`, its values never
printed). `rclone copy r2ro:<bucket>/platform ~/development/amfshr/tradebench-data/r2/<bucket>/platform`
brought down 50 files, 21 MB locally. The per-day summary query is saved outside the repository at
`~/development/amfshr/tradebench-data/archive/2026-11-15-data-review/summary.sql`, with that day's output beside it. So the
script this item makes should mirror `platform/` (the dumps optional) and can run that query after each mirror.

**Folded 2026-11-22 into E1-T17** (the nod's ruling 6; Alex): `scripts/r2-mirror.sh`, run by hand on the Mac — no
scheduler (Alex retired the launchd jobs), so not weekly — mirrors `platform/` (dumps optional) via the read-only remote with
`copy`, never `sync`, then prints the per-day summary; the query moves into the repo as `scripts/analysis/archive-summary.sql`.
The `sync`-or-`copy` question above is answered: `copy`. It leaves the backlog when T17 merges.

**Closed 2026-11-22:** shipped with **E1-T17**, **PR #35** (merged 2026-11-22; commit `229e234`, `scripts/r2-mirror.sh`; the
ticket closed by Alex 2026-12-13) — as ruling 6 shaped it: run by hand, not weekly, no scheduler. The entry stays here,
closed, for its evidence.

## B26 — A one-month review of the data and the limits: room for a second market, or per-second data? — closed 2026-11-22 (design session; D39, D40)

**Captured** 2026-10-30 (Alex: "in a month's time review/analyse the data and limit usages, as we could feasibly start streaming another market and doing secs potentially if we had enough usage left, and we can analyse the market open and close times, at least for the DAX") · **Likely home** a dated analysis doc in `docs/operations/` and a recommendation for Alex to rule on (a design nod, D13) — not code · **Trigger** earliest ~2026-12-01: a month of data after `v0.2.0` deploys (the weekend of 2026-10-31/11-01) and its week of monitoring · **Relates to** E1-T16 (the metrics it reads) · D16 (the shared IG key's historical allowance) · D36 (the prototype no longer draws on it) · D25 R4 (the three clocks: the stream window and session config) · B24 (the adaptive tick-silence threshold) · B25 (the Mac-side R2 mirror, which makes the archive analysis cheap)

Two questions, answered with a month of production evidence:

1. **Usage against the limits, to decide whether a second market can be streamed and whether per-second data is
   affordable** (a `SECOND`/`5SECOND` CHART subscription, or second bars built from ticks). IG's historical-data
   allowance (`tradebench.ig.allowance.remaining`, `heal.points_spent`); Lightstreamer's subscription and connection
   limits; the box's own headroom (CPU, memory, disk); R2 storage growth; Grafana Cloud's free-tier series and log
   volume.
2. **The DAX's real open and close times as captured**, from the deal-flag record (`market_state_change`) and tick
   density by minute in the R2 Parquet archive, to inform the stream window and session config.

Not blocked — it waits only for the month of data. The suggested re-entry point after the pause that follows the E1
close-out (see the board's next-session menu).

**Evidence 2026-11-15 — R2 storage (question 1; Alex's data-and-storage review, observed through the Mac's read-only
remote).** The bucket holds 291 MiB in 63 objects: `dumps/daily` 8 objects, 202 MiB (69%); `dumps/weekly` 5 objects,
71 MiB (24%); the Parquet archive `platform/` 50 objects, 18.5 MiB (6%). Retention works as `deploy/backup.sh` writes it
(dailies older than 8 days and weeklies older than 29 days deleted): exactly 8 dailies (2026-11-08 → 11-15), weeklies
2026-10-18 → 11-15. **The growth is the shape:** every dump is the whole database, which keeps every tick (P8). The weekly
dumps grew 7.1 → 14.1 → 22.9 → 29.8 MB (~7.5 MB a week); with ~13 copies retained that is ~100 MB a week of R2 growth,
itself growing — R2's free 10 GB reached in roughly two years on this course. The same ticks are ~30 MB in a dump against
~18 MB as Parquet. Options, most to least effective:
(a) **dump only what the Parquet archive does not already hold** — exclude the archived days' ticks and bars; restore =
the dump plus a reload from Parquet. A design decision for Alex (the restore path, D34 R4).
(b) **fewer copies**, e.g. 3 dailies + 4 weeklies — about half; a two-line `backup.sh` change, the quick win.
(c) **`pg_dump --compress=zstd`** (Postgres 16) — likely 20–40% smaller.

**Evidence 2026-11-15 — the archive and the box (question 2, and question 1's headroom; read from the Parquet with
DuckDB and from Grafana).** 25 archived days: every weekday 2026-10-19 → 11-13, plus the Sunday opens. Weekdays hold
135k–232k ticks and 1,400–1,440 bars; missing bar-minutes run 0–17 a day, nearly all 21:00–22:35 UTC (thin evening trade —
IG had no candles there either); the longest hole in four weeks is 4 minutes; only 3 bars were ever healed from REST, 2 of
them after a 72 s session rebuild on 2026-11-10 08:55Z ("User/password check failed"). **The DAX's open and close:** the
Sunday open moved 22:02 → 23:02 UTC ~~at the EU clock change (2026-10-25)~~ *[corrected 2026-11-22: on 2026-11-01, the US
change — 2026-10-25 still opened at 22:02; the record's "Correction" §]*, while the Friday close moved ~21:00 → 21:59 UTC only
after the US change (2026-11-01) — IG's DAX Friday close follows US time. **The app** (Grafana, 14 days): CPU 0.13% on
average; heap ~70 MB after GC, of ~360 MB; DB write p99 ~4 ms; 0 dropped ticks; queue max 3.

**Closed 2026-11-22 by its design session** (record `docs/design/sessions/2026-11-22-the-one-month-review.md`; Alex ruled
all five recommendations: "i agree with all your recommendations"). **R1–R2 → D39:** the nightly dump leaves the ticks to
the Parquet archive (`pg_dump --exclude-table-data=ticks`; a restore = the dump, then the ticks reloaded from Parquet with
a DuckDB script, proven by a restore drill); the ≤2.5 h overnight tick cost accepted; retention unchanged, so options (b)
and (c) above are no longer needed. **R3–R4 → D40:** NASDAQ (`IX.D.NASDAQ.CASH.IP`) is the second market, its own ticket
after the collector follow-ups (**B30**); per-second data is derived from ticks on read, no `CHART:SECOND`. **R5:** the DAX's
hours are recorded, not coded — `docs/reference/ig-dax-hours.md` (IG runs the epic on New York time); the thin hour
becomes **B24**'s evidence. The backup work goes into the "Collector follow-ups after the first month" ticket (cut 2026-11-22 as
**E1-T17**). The entry stays here, closed, for its evidence.

## B27 — Bump the GitHub Actions to their Node-24 majors — superseded by B42; folded with it into E11 (2026-12-30) — homed in E11-T2 (2026-12-31) — closed 2026-12-31 (E11-T2, PR #50)

**Captured** 2026-10-31 (the E1 close-out — deprecation warnings only today) · **Likely home** a small CI chore, its own PR (workflows are not docs-only) · **Trigger** Alex's call — before GitHub stops running Node-20 actions, or at the next CI change · **Relates to** E1-T1 (CI) · E2-T3 (the Pages and `web` lanes) · E1-T7 (the release workflow) · E1-T12 (the replay-acceptance lane)

The runs warn that the pinned actions run on Node 20. Pinned today across `ci.yml`, `release.yml`,
`replay-acceptance.yml`, `pages.yml` and `web-ci.yml`: `actions/checkout@v4`, `actions/setup-java@v4`,
`actions/setup-node@v4`, `actions/upload-artifact@v4`, `actions/deploy-pages@v4`, `actions/upload-pages-artifact@v3`,
`gradle/actions/setup-gradle@v4`, `docker/build-push-action@v6`, `docker/login-action@v3`, `docker/setup-buildx-action@v3`.
Which major of each runs on Node 24 (e.g. `checkout@v5`, `setup-java@v5`) is checked per action at the time, with its
breaking changes read; the release lane is proven by a dry run before the next tag.

**Superseded by B42 and folded with it 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T2**. Closed here when that ticket merges; the text above is kept.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T2**, with B42.

**Closed 2026-12-31:** shipped with **E11-T2**, **PR #50** (merged by Alex 2026-12-31T20:21:14Z; merge `a2cf961`; commit `f326b23`),
with B42 — see B42's closing line, including `setup-gradle` held at v5. The entry is kept, closed, for its evidence.

## B28 — Capture the two authored IG wire fixtures at the gated demo smoke — folded into E1-T17 (2026-11-22) — closed 2026-11-22 (E1-T17, PR #35)

**Captured** 2026-10-31 (Alex, at the E1 close-out: "make the smoke residual a backlog item") · **Likely home** a small
`ig-client` test chore, its own PR (fixtures and tests are not docs-only) · **Trigger** any session with the demo
credentials at hand; before anything new leans on the login's `timezoneOffset` or the pacer's discovery for a second
market (B26) · **Relates to** E1-T3's residual 1 · E1-T6 · E1-T7 (carried through both, open at E1's close) ·
`ig-client/src/test/resources/wire/README.md` (its "still to capture" items) · D16

Two wire fixtures are still *authored* from IG's documentation rather than captured from IG: `application-allowance.json`
(`GET /operations/application`, the pacer's discovery) and the login response's `timezoneOffset`. Run the gated smoke on
the Mac (`IG_SMOKE=1 ./gradlew :ig-client:demoSmoke`, with the demo credentials from the local `.env`), save both
responses, replace every personal value with a synthetic one of the same shape (G1 — account ids, client ids, API key
names), re-golden the fixtures and mark them captured in the wire README. **Already known:** production reads the
endpoint correctly — v0.2.0's boot logged "IG publishes 30/min for the account and 60/min for our key" (2026-10-31),
so the field names hold; what is missing is the captured bytes, not a working parser. A skew still fails safe:
refused at the boundary, 10/min kept.

**Folded 2026-11-22 into E1-T17** (the nod's ruling 7; Alex): the ticket's last increment, run only with Alex's go at the
time — a real IG demo login (G6), more than 60 s from the collector's login, the captured responses made synthetic before
commit (G1). T17's DoD: done, or explicitly deferred. It leaves the backlog when T17 merges.

**Closed 2026-11-22:** shipped with **E1-T17**, **PR #35** (merged 2026-11-22; commit `2c6fb9e` — both fixtures captured from IG
demo 2026-11-22, made synthetic; the ticket closed by Alex 2026-12-13). The entry stays here, closed, for its evidence.

## B29 — The collector's dashboards undercount: counters start at zero, and ERROR lines reach the warnings panel — folded into E1-T17 (2026-11-22) — closed 2026-11-22 (E1-T17, PR #35)

**Captured** 2026-11-02 (the week's monitoring after `v0.2.0`; Alex: "yes add B29 to the backlog"); the second defect
2026-11-15 (Alex's data-and-storage review) · **Likely home** a small `market-data-service` fix and a `v0.2.1` release (the
counters); the dashboard half needs no release · **Trigger** with B26, or before the next release · **Relates to**
E1-T16 (`CollectorMetrics`, `JobMetrics`, `DashboardsTest`, `deploy/grafana/collector-operations.json`) · B26 (its analysis
reads these panels) · D37

**1. Counters start at zero.**

Prometheus's `increase()` cannot see a counter's first value: a series that appears already holding *n* has no earlier
sample to measure from. The collector creates each counter series the first time it records one, so **the first count of
every series after a process start is lost** to the dashboards. Seen live 2026-11-02: two `WATCHDOG_STALE` resubscribes
in the log, `increase()` showed 1; the 2026-10-31 heal found 13 unobserved minutes (all `absent_at_source`, 13 gap
minutes by origin `heal`) and the domain panels showed 0, because it was the first heal record since that day's restart.
After the first record each series counts correctly, so the loss is one record per series per restart — small with
restarts only at deploys, but it hits the rare series (the heal's outcomes, gap minutes, job runs) hardest. The record
itself is whole: `job_runs`, `bar_gaps` and `service_events` hold every row.

**The fix:** at construction, record 0 for each label set already known — per watched market: `tradebench.jobs.runs` by
`job_name` (heal, archive) × outcome, `tradebench.heal.minutes` by outcome, `tradebench.gap.minutes` by origin,
`tradebench.heal.points_spent`, and `tradebench.events` for the types the dashboards query (the observable capture
counters already report from start). A test reads every pinned series at zero before anything happens; the mutation
removes one pre-registration. Release as `v0.2.1` at a weekend, as `v0.2.0` was.

**2. ERROR lines never reach the warnings panel (2026-11-15).** Loki labels the collector's ERROR lines
`detected_level="SEVERE"` — the JUL level name — not `error`, so the operations dashboard's "Warnings and errors" panel
(filter `detected_level=~"(?i)warn|error"`) never shows them. Seen live: three
`belt IG_API_ERROR {"code":1,"message":"User/password check failed"}` lines (2026-11-05 22:00Z, 11-09 11:25Z, 11-10 08:55Z),
absent from that panel. **The fix:** the filter also matches `severe|fatal|critical`; a `DashboardsTest` pin (the mutation
drops `severe` from the filter); the dashboard pushed to the stack via the Grafana MCP. No release needed for this half.

**Folded 2026-11-22 into E1-T17** (the nod's ruling 5; Alex): (a) the filter half first, increment ①, no release; (b) the
counters at zero, increment ② — every series the dashboards read, including every event type at its fixed severity
(`WATCHDOG_STALE` with both actions) — released as `v0.2.1`. It leaves the backlog when T17 merges.

**Closed 2026-11-22:** shipped with **E1-T17**, **PR #35** (merged 2026-11-22, `v0.2.1`; both halves — commits `45d64ce` the
filter, `4d48792` the counters at zero; the ticket closed by Alex 2026-12-13). The entry stays here, closed, for its evidence.

## B30 — NASDAQ as the second market (`IX.D.NASDAQ.CASH.IP`): the two-market design D25 left open — folded into E10-T2 (2026-12-13) — closed 2026-12-13 (E10-T2, PR #37)

**Captured** 2026-11-22 (B26's design session, R3 → D40; Alex: "i agree with all your recommendations") · **Likely home**
its own ticket after the collector follow-ups, with its own design nod (D13) — proposed on the board's next-session menu,
not cut · **Trigger** the follow-ups ticket (E1-T17, cut 2026-11-22) done — ✅ closed 2026-12-13 — and Alex cuts it; first, the
design session on multiple accounts, streams and users the board's menu names next (Alex, 2026-12-13) · **Relates to** D40 · D25 (refined 2026-10-17: a
quarantined market counts as not observing, built "when a second market arrives") · B17 (that ruling) · B14 (the session
verdict's `≥ 2`, its nod at the third market) · B28 (the pacer's captured discovery, wanted before a second market leans on
it) · E1-T16 (the dashboards) · PRD §7 ("DAX and NASDAQ first") · `docs/design/sessions/2026-11-22-the-one-month-review.md`

Capacity is not the constraint (the one-month review: the collector at 0.13% CPU, 591 of Grafana Cloud's 10,000 series,
2 of IG's 40 subscriptions a connection, the historical allowance untouched); the design work is. **What the ticket
settles:** the witness-quarantine path with two markets in one collector, and B17's ruling — a quarantined market's span,
from its `market_quarantined` row to the process run's end, counts as not observing, so the heal asks IG. **Already in
place:** the domain dashboard's `market` variable is multi-select (`deploy/grafana/collector-domain.json`). Per-second
data stays derived from ticks (D40), for NASDAQ as for the DAX.

**Folded 2026-12-13 into E10-T2** (the design session on multiple keys, streams and users — record
`docs/design/sessions/2026-12-13-multi-key-collection.md`, D41, D42; Alex): several markets on one key at startup, B17 built, a live check with
two markets. It leaves the backlog when T2 merges.

**Closed 2026-12-13:** shipped with **E10-T2**, **PR #37** (merged 2026-12-13) and released in `v0.2.2`, deployed 2026-12-13
21:26Z with the DAX and NASDAQ. The live check (2026-12-14) passed: both markets streamed overnight; NASDAQ's first heal and archive
ran at 00:10Z (`platform/ig-stream-demo/IX.D.NASDAQ.CASH.IP/2026-12-13`, 21,695 ticks, 60 bars). The nod's disk estimate was
low — NASDAQ ticks several times the DAX's (the E10 plan §T7, 2026-12-14). The entry stays here, closed, for its evidence.

## B31 — ~~A one-sided~~ An empty IG candle counts as absent at IG, not a failed heal — folded into E10-T1 (2026-12-13; premise corrected 2026-12-13) — closed 2026-12-13 (E10-T1, PR #36)

**Captured** 2026-12-13 (Alex's review of the heal's runs; ruling direction Alex, 2026-12-13) · **Likely home** one small
collector-correctness ticket with **B32** — the two folded together; not cut · **Trigger** when convenient — a side ticket
(the board's next-session menu, 2026-12-13) · **Relates to** E1-T6 (the heal) · `docs/design/tech-notes.md` §4 (never
guess about ambiguous wire data) · `ig-client`'s `IgRestClient` (`price point missing required field`) · D25 · P8

On 2026-11-26 (US Thanksgiving) IG's price history returned ~~a candle with no bid~~ *[corrected 2026-12-13: an empty candle —
all eight prices null; see "Correction" below]*. The heal refuses partial candles (tech-notes
§4: never guess), so it failed that day four nights running, 2026-11-27..11-30
(`IllegalStateException: price point missing required field 'bid'`), until the day aged out of the 7-day lookback. The day's
140 missing minutes stay open.

**Correction (2026-12-13, observed by a gated probe — the premise above was inferred from the exception text).** A gated
probe, `EmptyCandleProbe`, run by Alex on 2026-12-13, read the whole of 2026-11-26 in one request (1,301 candles): the candle
at **21:03Z** had **all eight** bids and asks null and `lastTradedVolume` 8 — an **empty** candle, not a one-sided one; **no
candle that day was one-sided**. The refusal's "missing 'bid'" was only the first field the client checked. E10-T1's design
nod (2026-12-13, R1) rules to the observed shape: exactly the empty shape is IG's empty minute; any other partial candle — a
truly one-sided one included — stays a refusal.

**Ruling direction (Alex, 2026-12-13; refined by E10-T1's nod R1, above):** treat a candle missing a side as absent at source — no bar written, the minute closed
`tickless_at_source`, the candle noted in the run's detail. Small.

**Folded 2026-12-13 into E10-T1** (collector correctness, with B32; Alex). It leaves the backlog when T1 merges.

**Closed 2026-12-13:** shipped with **E10-T1**, **PR #36** (merged 2026-12-13; commit `6d74493`) — **in part, to the nod's R1**:
the empty candle (all eight prices null) is IG's empty minute; a one-sided candle is still refused, so the ruling direction
above ("a candle missing a side") is not built as worded. **2026-11-26's 140 missing minutes stay open** (R5 — E9-T8's
manual fetch-and-heal is the pointer). **Not deployed:** it ships with `v0.3.0` (E10-T8); production runs `v0.2.1`. The entry
stays here, closed, for its evidence.

## B32 — Record malformed updates as events — folded into E10-T1 (2026-12-13) — closed 2026-12-13 (E10-T1, PR #36)

**Captured** 2026-12-13 (Alex's review of the heartbeat and the dashboards) · **Likely home** the same small
collector-correctness ticket as **B31** — the two folded together · **Trigger** with B31 · **Relates to** E1-T5 (the event
log) · E1-T16 (the malformed-updates counter, the dashboards) · D25 (`service_events` v2) · P9

The heartbeat showed `malformed=1` between 2026-11-22 and 2026-11-30, but what IG sent is unrecoverable: `Buffers.onMalformed`
only counts it; the `MALFORMED_UPDATE` event type exists but nothing writes it; and the per-market observable counter never
showed an increase (born at 1, or before Grafana's 14-day window).

**Direction (Alex, 2026-12-13):** write a `MALFORMED_UPDATE` event with the item name and a truncated raw update, counted so
the dashboard shows it.

**Folded 2026-12-13 into E10-T1** (collector correctness, with B31; Alex). It leaves the backlog when T1 merges.

**Closed 2026-12-13:** shipped with **E10-T1**, **PR #36** (merged 2026-12-13; commit `5695113`) — **to the nod's R2–R4, not the
direction above as worded**: the event carries the subscription and the market, never the item name (G1); each value cut at
64 characters; at most 100 a market a UTC day; the counter counts every one. **Not deployed:** it ships with `v0.3.0`
(E10-T8); production runs `v0.2.1`. The entry stays here, closed, for its evidence.

## B33 — Tick retention in Postgres — folded into E10-T7 (2026-12-13) — closed 2026-12-26 (E10-T7, PR #45)

**Captured** 2026-12-13 (Alex, on the box) · **Likely home** a collector/ops ticket with its own design nod (D13) · **Trigger**
decide when the disk passes 50% or NASDAQ lands, whichever first (Alex, 2026-12-13) · **Relates to** D39 (the Parquet archive is
the tick record; `reload-ticks`) · E1-T17 (`reload-ticks` proven on production 2026-12-13) · B23 · B30 · D34 (the box)

Measured 2026-12-13 on the box: the database 1,192 MB, of which ticks 1,175 MB (98.6%) — about 175 bytes a tick, growing about
0.6 GB a month for one market; the disk 10.2% of 75 GB. Since D39 the Parquet archive is the tick record, and `reload-ticks`
is proven on production (49 days, every one whole). **The likely shape:** keep ~90 days of ticks in Postgres, older days
only in Parquet, reloadable.

**Folded 2026-12-13 into E10-T7** (the design session, D41, D42; Alex): its trigger is NASDAQ landing (E10-T2), so T7 follows T2,
its own design nod first. It leaves the backlog when T7 merges.

**Closed 2026-12-26:** shipped with **E10-T7**, **PR #45** (merged by Alex 2026-12-26T11:32:50Z; merge `ed0ef4f`; commits `a5b58f1`,
`9f02fc2`) — to its nod's R1–R8, not the ~90 days above: 14 UTC days of ticks in Postgres; a key's market-day past the window
pruned only once its archive is read back (SHA-256 and row count matched), in one transaction, else kept and loud; row deletes,
not partitions (B49); the re-archive guards; the rule recorded as **D46**. **Not deployed:** it ships in `v0.3.0` (E10-T8). The
entry stays here, closed, for its evidence.

**2026-12-23 — T7's nod ruled** (R1–R8, the E10 plan §T7): 14 days in Postgres, not ~90; row deletes, not partitions (the partition
model is B49).

## B34 — B17 fails open when the `market_quarantined` row is lost — folded into E10-T4 (2026-12-20) — closed 2026-12-21 (E10-T4, PR #42)

**Captured** 2026-12-13 (E10-T2's doctrine review, low) · **Likely home** E10-T4 (it touches the quarantine and release rows) or a
note on D25 · **Trigger** E10-T4's design nod · **Relates to** B17 · E10-T2 (`PostgresHealStore.observed`) · D25 · D27 (Tier-2 writes;
`connection_status`'s accepted loss) · B35

`QueuedEventLog` drops a write the real log refuses and never retries
(`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/store/QueuedEventLog.java`). A database blip at the
quarantine instant loses the `market_quarantined` row, and the heal reads the span as observed — as before B17: if the market's
last flag was non-dealing, those minutes read CLOSED and are never asked of IG. Same class as D27's `connection_status` loss
(accepted), but the writer's javadoc ("a breadcrumb, and coverage truth is recomputed from `bars_1m`") is no longer true for
this row: B17 makes it coverage truth.

**Folded 2026-12-20 into E10-T4** (its design nod, R7 — quarantine re-admission, which writes the release rows beside
the quarantine rows; Alex): B17's fail-open on a lost `market_quarantined` row fixed there. It leaves the backlog when T4 merges.

**Closed 2026-12-21:** shipped with **E10-T4**, **PR #42** (merged 2026-12-21; merge `8133ce7`; commit `ad9c449`) — the rows the
heal depends on (market added, removed, quarantined, released) are held by the event writer and retried until they land, a
coverage-truth row refused by the database landing on a later turn (tested); other events are still dropped on a refusal (D27's
accepted loss). **Not deployed:** it ships in `v0.3.0` (E10-T8); production runs `v0.2.5`. The entry stays here, closed, for its
evidence.

## B35 — A quarantined span's healed minutes get no `bar_gaps` row and no heal-origin missing-minutes count

**Captured** 2026-12-13 (E10-T2's doctrine review, low) · **Likely home** E10-T4 (re-admission changes when the pump sees the
market again) · **Trigger** E10-T4's design nod · **Relates to** B17 · E10-T2 · D25 (`bar_gaps`) · `Healer.pumpCanSee` · B34

`Healer.pumpCanSee` assumes a process running before and past a gap means the pump writes its `bar_gaps` row; a quarantined
market's pump never seals another bar in that process, so neither the pump nor the heal records the gap. Bookkeeping only —
the healed bars land. Already true for OPEN minutes after a quarantine; B17 extends it to UNKNOWN ones.

**Left out at E10-T4's design nod (2026-12-20, R7; Alex):** heal reporting, not T4's re-admission — B34 folded in, this one
not. Its trigger stays open; its home is to be decided.

## B36 — A teaching resubscribe at a market's learned reopen

**Captured** 2026-12-13 (Alex: "yes add both to the backlog") · **Likely home** a belt ticket after E10's spine, or alongside
E10-T4 (it touches the watchdog's per-market state) · **Trigger** Alex's call — not cut, not scheduled · **Relates to** D29 · D25 ·
D35 · B24 · Field Manual ch. 08 (`docs/field-manual/market-data-service/08-the-resilience-belt.md`) · B37

Today the watchdog's bounded stand-down (D29 (1); `StalenessWatchdog.teachingRemedies`, `Tuning.standDownTeach` = 12 h) re-asks
a stood-down market once per 12 h, timed from when it stood down — the only guard against a server-side zombie subscription
hiding behind a closed flag. A normal open needs no timer: IG's DEAL flag arrives in-band and ends the stand-down at once. But a
zombie formed while the market is closed loses ticks from the reopen to the next teaching tick — up to 12 h (on an undisturbed
weekend, DAX closes Fri 22:00 UTC so teaching falls Sun 22:00, an hour before the 23:00 open; a weekend restart shifts the
phase).

The flag changes are already recorded (`market_state_change` events), so the collector could learn each market's usual reopen
from its own history and schedule one extra teaching resubscribe a few minutes after it — shrinking the zombie's worst case to
minutes. **It must not become a calendar:** the learned time only schedules an extra check, never decides open/closed (D25,
D35; the one-month review's R5, "the hours recorded, not coded"; `docs/reference/ig-dax-hours.md`). Bars in such a window are
healed already; only ticks are at stake.

## B37 — Log the teaching resubscribe at INFO, not WARN — folded into E11 (2026-12-30) — homed in E11-T9 (2026-12-31) — closed 2026-12-31 (E11-T9, PR #49)

**Captured** 2026-12-13 (Alex: "yes add both to the backlog") · **Likely home** — (small; not placed) · **Trigger** Alex's call —
not cut, not scheduled · **Relates to** D29 · D37 · E1-T16 (the dashboards) · B29 · B36

`WATCHDOG_STALE` is WARN in the event catalogue (`EventType`), so a scheduled teaching resubscribe (`signal:
STAND_DOWN_TEACHING`, seen 2026-12-13 ~10:00 UTC on the DAX over the weekend) lands on the operations dashboard's *Warnings and
errors* panel as if something went wrong — it is routine housekeeping. Record it at INFO (the event's severity for that signal,
as RECONNECT's replayed INFO already does — keep its series pre-registered at zero, B29's rule) or give it its own event type;
the nod chooses. D37's log convention applies. Small.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T6**, or a small fix before `v0.4.0` — it changes an event's severity, so E11-T1 rules which. Closed here when the ticket it lands in merges; the text above is kept.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T9** (R7) — with B50, one small PR before the package move; `v0.4.0`'s notes name the two as its only output changes. The form (INFO for that signal, or an event type of its own) chosen with Alex at the ticket's start.

**Closed 2026-12-31:** shipped with **E11-T9**, **PR #49** (merged by Alex 2026-12-31T20:09:18Z; merge `d6a8ef0`; commit `820bdf6`) —
the form ruled at the merge (Alex: "go with your recommendations"): INFO for the `STAND_DOWN_TEACHING` signal on the existing event,
not an event type of its own. Released in `v0.4.0` (E11-T7), whose notes name it as one of the two output changes. The entry is kept,
closed, for its evidence.

## B38 — A process's end is lost when its database stops first — a quiet weekend reads as the collector down

**Captured** 2026-12-14 (Alex's E10-T2 live check; observed, not inferred) · **Likely home** a small collector ticket, or with
E10-T4/T5 (the launcher changes process lifecycle) · **Trigger** Alex's call — not cut, not scheduled · **Relates to** D27 · E1-T6
(the heal's observation) · B34 · B35 · `PostgresHealStore` (`lastSignBefore`)

**Observed.** The 2026-12-13 box patch stopped Postgres together with the collector, so neither shutdown — 14:49:59Z and
14:52:30Z — wrote its `service_stop`: `service_events` show only `service_start` at 14:50:15 and 14:53:01, and the deploy's clean
`service_stop` at 21:26:38. The Hikari "connection has been closed" warnings at those instants were that. The heal ends a process
run at its last sign of life (the latest tick or event row, `PostgresHealStore.lastSignBefore`); on a closed weekend the last sign
was the 10:00:04Z teaching resubscribe, so 10:00–14:53 read as the collector down for every market: `bar_gaps` rows 10:00→14:53
(294 min) for the DAX and NASDAQ, `tickless_at_source`, 0 points spent (IG closed) — and the weekend close gaps (Fri 22:00 → Sun
~23:00) closed `tickless_at_source` instead of `closed_at_source`.

**Why it matters.** Harmless on a closed market — conservative (unknown → ask IG, free when closed) — but phantom missing minutes
on the dashboard; on an open-but-thin market it would spend points.

**Direction (a sketch for its nod).** A periodic liveness row — e.g. a once-a-minute heartbeat `process_alive` stamp per
instance, upserted or appended — that `lastSignBefore` reads, so a run's end is known to the heartbeat's resolution whatever
stopped first; optionally compose/systemd ordering so the collector stops before Postgres on a host shutdown (not guaranteed on a
reboot).

## B39 — The archive streams a day from Postgres to Parquet, instead of holding it in the heap — folded into E10-T7 (2026-12-23) — closed 2026-12-26 (E10-T7, PR #45)

**Captured** 2026-12-15 (Alex's dashboard check of two markets; observed) · **Likely home** E10-T7 (it reshapes how ticks leave
Postgres) or its own small ticket — **before more markets are added** · **Trigger** Alex's call — not cut, not scheduled · **Relates
to** D43 · D39 · E1-T6 (the archive) · E10-T7 · `PostgresArchiveStore.ticks`, `DayParquet.writeTicks`, `DayParquet.readTicks`
(`reload-ticks`)

**Observed.** The heap in use after GC peaked at **322 MB** in the hour 00:00–01:00 UTC on 2026-12-15 — the 00:10 job archiving
NASDAQ's first full weekday (≈700,000 ticks); the night before (NASDAQ's one Sunday hour) there was no peak, and the steady state is
≈34 MB. The archiver loads the whole market-day into a Java list (`PostgresArchiveStore.ticks` → `DayParquet.writeTicks`) and the
collector's heap limit is ≈512 MB (`-XX:MaxRAMPercentage=50` of a 1 GB container), inside the process that streams — so a busy US
news day (1–1.5 million NASDAQ ticks) could run it out of memory. `reload-ticks` reads a file the same way.

**Direction (a sketch for its nod).** Stream the rows: either DuckDB reads Postgres itself (its `postgres` extension, `COPY (SELECT
…) TO 'day.parquet'`), bounded memory outside the Java heap, or Java reads with a cursor (JDBC fetch size) and appends batches to
DuckDB. Memory stays flat whatever the day's size; the Parquet output is unchanged. A stopgap, if needed first: a larger container
memory limit (the box has 4 GB).

**2026-12-22 — a pointer (Alex, at PR #43; no scope change):** E10-T5's launcher gives each key's child a 512 MB heap, sized for
this peak; Alex: streaming the archive to R2 in batches should keep memory from capping out — B39 is what would let that heap come
down later.

**Folded 2026-12-23 into E10-T7** (its design nod, R5; Alex: "okay i accept the recommendations"): the archive streams rows from
Postgres in batches into DuckDB; `reload-ticks` and the prune's row count read Parquet the same way; memory flat. The child heap is
re-measured at E10-T8 before any change — lowering it is out of T7's scope. It leaves the backlog when T7 merges.

**Closed 2026-12-26:** shipped with **E10-T7**, **PR #45** (merged by Alex 2026-12-26T11:32:50Z; merge `ed0ef4f`; commits `a5b58f1`,
`9f02fc2`) — the archive reads Postgres through a cursor (autocommit off, a fetch size of 10,000) and writes DuckDB in batches;
`reload-ticks` and the prune's count read Parquet the same way; a `memoryTest` lane in `check` exports 250,000 ticks under a 40 MB
heap; the probe (not committed) archived a 1.5M-tick day under a 160 MB heap where main's code ran out of memory. The child heap is
still 512 MB — re-measured at E10-T8 before any change. **Not deployed:** it ships in `v0.3.0` (E10-T8). The entry stays here,
closed, for its evidence.

## B40 — The lake benchmark: a month of NASDAQ ticks through DuckDB, before E3's engine

**Captured** 2026-12-15 (the tick-store design session, R4; Alex) · **Likely home** a small spike ticket ahead of E3's backtest
engine · **Trigger** E3's build tickets being cut · **Relates to** D43 · D15 · E3 · `docs/design/sessions/2026-12-15-tick-storage-format.md`

Replay a month of NASDAQ ticks, in time order, through DuckDB from a local Parquet copy, and time it (and a day's window read, the
visual workbench's seek). Seconds settles D43's engine; anything slower is the evidence for a serving layer (QuestDB, ClickHouse,
Timescale — loaded from the record, never the record). Record the numbers in the session record.

## B41 — An automated mirror of the R2 lake to the home drive

**Captured** 2026-12-15 (Alex: "given that I have an 8 TB HDD I may need to do more automated backups") · **Likely home** a small
ops ticket · **Trigger** Alex's call — not cut, not scheduled · **Relates to** D43 (the local copy backtests read) · B25 (closed:
`scripts/r2-mirror.sh`, run by hand) · E1-T17

`scripts/r2-mirror.sh` copies the archive to the Mac with a read-only token, by hand (B25 ruled no scheduler then). Schedule it —
weekly, via launchd on the Mac — onto the 8 TB drive, with a line in its log per run and a failure that says so; `copy`, never
`sync`, as now. The home copy is D43's local lake.

## B42 — Bump the GitHub Actions off Node 20 and the deprecated `setup-java@v4` — folded into E11 (2026-12-30) — homed in E11-T2 (2026-12-31) — closed 2026-12-31 (E11-T2, PR #50)

**Captured** 2026-12-15 (the `v0.2.4` release run's annotations; Alex) · **Likely home** a small CI PR · **Trigger** Alex's call — not
urgent: the actions still run (GitHub forces them onto Node 24) · **Relates to** `.github/workflows/` (ci, release, pages, web-ci) ·
E0-T4 (gitleaks SHA-pinned in CI)

The release run warned: "Node.js 20 is deprecated … actions/checkout@v4, actions/setup-java@v4, docker/build-push-action@v6,
docker/login-action@v3, docker/setup-buildx-action@v3, gradle/actions/setup-gradle@v4 [are] forced to run on Node.js 24", and
"setup-java v4 is deprecated … migrate to actions/setup-java@v5". Bump each to its current major (read each release's notes for
breaking changes), keep any SHA pins, and let CI prove it on the PR — the release workflow on a throwaway tag or a manual run.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled), with **B27** (superseded by this entry): proposed home **E11-T2**, CI first. Closed here when that ticket merges; the text above is kept.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T2** (CI, small — R11; the pipeline redesign is E13's).

**Closed 2026-12-31:** shipped with **E11-T2**, **PR #50** (merged by Alex 2026-12-31T20:21:14Z; merge `a2cf961`; commit `f326b23`) —
every action on its Node 24 major; the release lane proven by a dry run (run 53026303429, nothing published). **One held back, ruled
at the merge** (Alex, 2026-12-31: "go with your recommendations"): `gradle/actions/setup-gradle` **stays at v5** — v6 needs Gradle's
Terms of Use accepted (its caching moved to a closed-source component; v5 is MIT and already on Node 24). A later bump to v6 is that
decision, raised to Alex, not a routine major bump. The entry is kept, closed, for its evidence.

## B43 — The user identity model: an immutable id, a handle, a changeable email

**Captured** 2026-12-16 (Alex, at E10-T9's nod: "when someone signs up should we ask for a username handle like github does which
becomes taken and immutable forever, the email we ask for can be changed") · **Likely home** E9's user management (with
`control-service` and the Cloudflare Access login) · **Trigger** E9's user-management ticket and its nod · **Relates to** D31 (the
platform app, Access then roles) · D41 (users, keys and jobs) · D17 (`user_id` in every key) · E10-T9 R1 (lake folders `user=<id>`)

**The standard model** (GitHub's): an immutable numeric account id is the identity; the `login` handle is unique but changeable,
with redirects kept and old names eventually released; emails are changeable, and an account may hold several; login goes through
an identity provider linked to the id. The identity is a surrogate key; handles and emails are attributes with uniqueness rules;
login methods are linked identities. Making the email the identity is what welds an account to it.

**Where Tradebench stands.** Everything is already keyed on `users.id` — every row's `user_id`, and T9's `user=<id>` lake paths — so
the lake is right whatever the handle policy. `users` today is `id smallint` (identity) and `name text UNIQUE`
(`V1__baseline.sql`).

**Open for E9's nod:** the handle chosen at invite, unique; changeable by the user or only by the admin; never reused once released
(Claude leans: admin-only changes and no reuse, for three users); the email changeable; the Cloudflare Access identity linked to the
id; `users.id` is `smallint` — enough for invite-only, revisit if the platform opens.

## B44 — Remove the lake move's one-off code once E10-T9 has closed — closed 2026-12-19 (the E10-T9 cleanup, PR #40)

**Captured** 2026-12-16 (Alex: "I don't want to have migration code lying about indefinitely … in a few months that can be
cleaned up"; tightened 2026-12-18 — "once the migration has occurred … it should almost be within the code, at least, not
visible that this ever took place") · **Likely home** a small cleanup PR, **straight after the move is verified** · **Trigger**
the move verified: the manifest count `0`, the restore drill over the new layout passed, the old `platform/…` keys deleted
(the checklist's step 11) — not the old dumps' deletion eight days later, which needs no code · **Relates to** E10-T9 (R4) · D43

`relayout-archive` exists for one run on one box. Once T9 has closed, delete it with everything that only it uses: `app/RelayoutArchive`,
`archive/Relayout` and `RelayoutTest`, `store/PostgresRelayoutCatalogue` and its test, the `relayoutArchiveScripts` start script in
`market-data-service/build.gradle.kts`, the runbook's "Moving the archive into the lake layout" section, and the dated checklist
`docs/operations/2026-12-17-v0.2.5-lake-move.md` (the result stays recorded in the board's Done history and the epic — history, not
code). Keep `ObjectStore.copy` / `sha256` only if something else uses them by then — otherwise they go too, with their
`S3ObjectStoreTest` cases. A user added before the cleanup never needs it: the archiver already writes the lake layout.

## B45 — One database per service, or one database with a schema per service

**Captured** 2026-12-18 (Alex, organising the backup bucket by database: "I feel like each service will have a separate table, and
the ACLs will be managed accordingly, as this will be less overhead than multiple DBs") · **Likely home** E9's design, when
`control-service` brings the second service's data · **Trigger** that design session — not before · **Relates to** **D17** (one
Postgres instance per environment, one *database* per service — ruled 2026-09-28), D22, D31 (`control-service` owns the `control`
database), E10-T9 (the backup bucket's `postgres/<database>/` folders)

D17 chose a database per service so Postgres itself enforces "never reach into another service's tables" — plain Postgres cannot
query across databases — and each service's credentials see only its own; `market_data` is additionally a published read-only data
product. Alex's alternative, raised 2026-12-18, is less overhead: one database with **a schema per service** and per-schema grants
(`GRANT USAGE ON SCHEMA control TO control_app`, revoked for the others) — still separated by the engine's permissions, one
connection pool and one dump, and cross-service reads possible only where granted (e.g. the backtester reading `market_data`).
Trade-offs to weigh at the nod: isolation by default (databases) vs by grant (schemas); one dump and restore vs one per service;
moving a service to its own instance later (a database moves whole; a schema needs a dump of just that schema); Flyway per schema.
Revisiting D17 is Alex's call (G2); the backup layout `postgres/<database>/` fits either.

**The users, carried into the same session** (Alex, 2026-12-18 — kept integers in the lake, deferred the rest to E9):
today `market_data.users` is the owner dimension only — `id smallint` identity and a unique `name`, one row, `1 | platform`
(V1, renamed by V3); every fact table and the lake path (`user=<id>`) carry the id; the code looks it up by the name
`streams.yaml` gives. No accounts, logins or roles yet — D31 puts those in `control-service`. To settle then:
- **One id across services.** `user=2` in the lake, `user_id = 2` in `market_data` and the account `control-service` knows
  as 2 must be the same person — one source of truth (`control-service` mints the user, `market_data` receives the same id)
  or one shared `users` table (the schema-per-service option above).
- **Internal integer, public UUID.** Ids stay integers inside (the lake's paths, the foreign keys); anything shown outside
  (API responses, URLs) carries a separate `public_id uuid` on the account (`DEFAULT gen_random_uuid()`, so existing rows
  get one at the migration). Guessing an integer path grants nothing — the bucket is private and access is authorised by
  `control-service` (presigned URLs, if ever, are signed and expire); the UUID only stops ids leaking counts or being walked.
- **`smallint` caps at 32,767 users** — widening is an `ALTER` and leaves every lake path as it is.
- **Until then, one row.** No second user is inserted by hand before this is ruled, so the ids the session adopts start
  from a single, known row.

## B46 — Readable code: the packages, the oversized classes, the comments and the names — a clean-up release of its own — folded into E11 (2026-12-30)

**Captured** 2026-12-19 (Alex, after reading E10-T10's code: "there is not much depth in the structure, it's quite flat and records
and domains are amidst the services … the code file structure is not that readable in terms of what sits together … to me the
resilience belt should be a package with the various components as sub packages and domain objects being separated … a rethink
might be worth it … it's quite invasive") · **widened** 2026-12-23 from packages to readable code (Alex: "i feel like the code is
quite messy and hard to understand and i think we need to do a refactor and clean up", then "yes widen B46") · **Likely home** a
design session (D13), then mechanical moves, in a release of its own — no behaviour change · **Trigger** E10-T8 done and `v0.3.0`
live and settled a few days; before E9-T8 (ruled 2026-12-23, below) — open, not on the board · **Relates to** D13 · E10-T4, E10-T5
(they rewrote `supervise` and `app`) · E10-T8 (`v0.3.0`) · E9-T8 (`control-service` consumes `core`'s shared contract; it rewrites
`StreamSource`, the launcher and `app`) · `docs/field-manual/`, `docs/design/` (they cite code paths)

**What:** readable code, in four parts. **Ask Alex at the session which of the four felt hardest** — he has not said yet.

**1. Packages (as captured 2026-12-19)**

**Today** (counted on E10-T10's branch): `market-data-service`'s `marketdata` is 11 flat packages — `app` 10 files, `archive` 9,
`coverage` 2, `events` 8, `heal` 12, `ingest` 4, `jobs` 9, `metrics` 3, `store` 18, `streams` 4, `supervise` 16. `supervise` (the
resilience belt) holds its pure cores, its impure shell, its value types and its tuning side by side; `store` holds every Postgres
adapter for every feature plus the lock and the database; value records (`StreamState`, `ServiceEvent`, `JobRun`, `OpenGap`…) sit
beside the services that use them.

**The packages' part:** a design session first (D13) — survey the paradigms (package-by-layer; package-by-feature; hexagonal ports and adapters,
with domain/application/adapter sub-packages; Java modules, `module-info`, as an enforced boundary) and rule a target map for every
module (`core`, `ig-client`, `market-data-service`); then a mechanical move, no behaviour change, optionally with an ArchUnit-style
test so the boundaries hold.

**The findings behind it** (Claude's, checked 2026-12-19 on E10-T10's branch):
- **Two ways of organising, mixed.** Most packages are by feature (`heal`, `archive`, `jobs`, `supervise`), but `store` is by
  layer — the Postgres adapters for the heal, the archive, the jobs and observability, plus the lock and the database. Reading "the
  heal" means `heal/` and `store/PostgresHealStore`. This is the strongest argument for the move.
- **The packages hide almost nothing.** 76 of `marketdata`'s 84 top-level classes are public (all 15 in `supervise`). The move can
  put real boundaries in: a few public entry points per feature, held by an ArchUnit test.
- **`supervise` is more than the belt.** It holds the belt's pure cores (`StalenessWatchdog`, `BackoffPolicy`, `ReconnectClassifier`,
  `WitnessQuarantine`), its shell (`Supervisor`), the IG stream adapter (`IgStreamControl`) and `Tuning` side by side — plus two
  things that are not the belt: `PacerDiscovery` (REST rate limits) and `HealthProbe` (status publishing).

**Cautions for the session:**
- **Java has no sub-package visibility.** `belt.core` and `belt.shell` are unrelated packages to the compiler, so a deep tree forces
  classes public. Prefer one package per feature with a shallow split inside, not deep nesting.
- **A shared domain package holds only shared values.** Only values several features use go there (`StreamState`, `ServiceEvent`); a
  value one feature uses (e.g. `heal.OpenGap`) stays in that feature.

**An illustrative target** (a sketch for the session, not a ruling — Claude's recommendation, Alex to rule):

```
marketdata/
  app/        entry point, config, workers
  capture/    stream → queues → pump  (ingest + the capture store)
  belt/       the resilience belt, its pure cores and its shell
  heal/       the heal and its Postgres store
  archive/    the archive, the lake layout, the object store
  jobs/       the daily schedule
  telemetry/  metrics, health probe, status
  domain/     only the values several features share
  db/         the database, migrations, the lock
```

**2. Oversized classes**

Counted 2026-12-23 on main `d7a610e` (`market-data-service`'s main code): `supervise/Supervisor` 680 lines,
`store/PostgresHealStore` 519, `launcher/Launcher` 453 (its state machine, process control and health in one), `ingest/Pump` 426,
`supervise/IgStreamControl` 384, `app/ApiKeyCapture` 345 (still the wiring for everything). How each splits is the session's, after the
package map.

**3. Comments that narrate history instead of explaining**

248 lines of `market-data-service`'s main code cite a ticket or decision (E10-T4, B29, R3…) — counted 2026-12-23 on `d7a610e`; the
exact figure turns on what the count takes as a citation. The history belongs in the commits, the board and the docs; a comment says
only what the code cannot — Alex's standing preference: sparse comments, contracts in javadoc, inline only for invisible constraints.
Claude's own writing habit: **to stop in new code now**, not only at the clean-up.

**4. Names written as sentences**

Names that read as sentences — test method names especially — are hard to scan. The convention is the session's to rule.

**When** — **ruled 2026-12-23** (Claude's recommendation, accepted by Alex's "yes widen B46"): **after E10-T8** (`v0.3.0` live and
settled a few days) and **before E9-T8** (the control-service fetch), as its own release, no behaviour change. Not before `v0.3.0`:
a structural change under four bundled tickets would make a bad deploy undiagnosable. Not after E9-T8: that ticket rewrites
`StreamSource`, the launcher and `app` — better written into the new structure — and it needs the `core` boundary this item draws.
*(Was, 2026-12-19: after E10 closes and before E9-T8; not mid-E10, as T4 and T5 rewrote `supervise` and `app` — interim rule, their
new classes take a shape the session can keep.)*

**Versioning:** an internal move changes no deployable contract (env, schema, lake layout, wire), so under semantic versioning it is
not a major bump; the project is at `0.x`, and a `1.0.0` is better reserved for a product milestone (e.g. multi-user collection with
`control-service` reading it). Alex floated "1.x → 2.x" — his call at the session.

**Cost to weigh:** every Field Manual chapter and design doc cites code paths (`docs/field-manual/`, `docs/design/`), so the move
carries a docs sweep; git history follows the renames with `git log --follow`.

**Folded 2026-12-30 into E11** — the readable collector, this entry made an epic (PLANNED, not ruled; Alex: "can we also plan the epic where we restructure and clean up the collector"): its design session **E11-T1** (the four parts, the package map, the cautions above), then T3 the packages, T4 the classes, T6 the comments and names; `v0.4.0`, no behaviour change, its *When* as ruled above. Closed here when E11 closes; the text above is kept.

**Ruled 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`; **D48**, **D49**): the hardest parts, Alex — the package loops, the long classes and complex logic, the board-citing comments, the cryptic names; homes **E11-T3** (the packages by feature and the ArchUnit test, D49), **E11-T4** (the six splits), **E11-T6** (comments and names, D48) and **E11-T10** (the code standard as guardrail G9, D48). E11 started 2026-12-31, before E10's close (Alex); its release still waits on E10's close. Its config-folder part (E10-T5's R11) returned to the backlog as **B52** (R9).

**Part 1 (packages) delivered 2026-12-31:** **E11-T3**, **PR #51** (merged by Alex 2026-12-31T20:31:01Z; merge `d21fb27`) — the
collector packaged by feature, ArchUnit pinning the boundaries; D49 amended at the merge (`78070d9`), the heal's two remaining named
exceptions E11-T4's to remove. Parts 2–4 (E11-T4, E11-T6) open; this entry closes when E11 closes, as ruled above.

## B47 — Laptop staging: the collector run on the laptop against the demo key, with a short checklist

**Captured** 2026-12-21 (E10-T5's design nod — noted with it, not a ruling; Alex: "i think we can try using the demo key for both") ·
**Likely home** E10-T8's proving · **Trigger** E10-T5 merged · **Relates to** E10-T5 (R10 — staging and production share the
demo key) · E10-T8 (`v0.3.0`) · the broker playbook §6 (two concurrent connections on one demo key, the 2026-07-23 drill; never a
third) and §1.2 (logins >60 s apart) · `docs/operations/runbook.md`

**What:** a `staging` env — local Postgres, the same image, instance `staging-…`, the archive off or a separate staging bucket,
**never the production lake** — and a short checklist: boot lines, `CONNECTED:WS-STREAMING`, ticks per market, one in-place add
and remove, clean heartbeats. Staging's connection is the demo key's second; production's log watched the first time (E10-T5's
R10).

**Folded 2027-01-01 into E11-T7** by D50 (Alex: local is the staging environment; the demo key reserved for staging): T7's first local run on the demo key, with its runbook, is this item. Closed when T7 merges; the text above is kept.

## B48 — A fatal-config exit the launcher does not restart — built in E10-T5 (PR #43), 2026-12-21 — closed 2026-12-22 (E10-T5, PR #43)

**Captured** 2026-12-21 (E10-T5's build — built beyond the nod, for Alex at the PR) · **Likely home** — (Alex's scope call) ·
**Trigger** E10-T5 merged · **Relates to** E10-T5 (R2 — the crash back-off; R8 — the launcher's dead-man ping) · the broker playbook
§1.6 (fatal vs retryable — stop hammering a rejected login) · `IgFatalConfigException` (`ig-client`)

**What:** as built in E10-T5, a child that exits on a fatal config (`IgFatalConfigException`) is restarted forever on R2's back-off,
as Docker restarted the collector before the launcher; the broker playbook §1.6 says a rejected login is not to be retried. A
possible follow-up: a distinct exit code for `IgFatalConfigException` that the launcher does not restart — the key left down,
loudly (P9). Whether to do it is Alex's call.

**Built 2026-12-21 in E10-T5** (PR #43, open): Alex, reviewing PR #43 — "im not sure about this, why is this the case it seems
wrong", then "yes add it to the PR". **`381a0e4`** — the collector exits 78 (`Launcher.EXIT_REFUSED`, EX_CONFIG) when IG rejects
the key's credentials or account, or it refuses a setting — at the start (`Main`), at boot, or when recovery ends for
`fatal_config` mid-run; the launcher parks the key (one `ERROR` line, never on the back-off, the dead-man ping quiet) and starts
it again when its key file or its streams change. A smoke run of the real image: a key with no credentials parked; a key whose
database was missing restarted at 5 s, 10 s. The smoke run also caught the new start-failure line exporting a library's message
(the database's host and port) — only the exception's kind is exported now. **Its focused doctrine review failed** (a G1 leak:
`IgCredentials`' refusal carried the identifier and account id) → fixed in **`8a8ed0b`**, with: a parked key tried again once a
day (`PARKED_RETRY`, in case it was fixed at IG — one rejected login a day at most, like R7's quarantine cap — **built beyond
Alex's words; accepted by Alex at the PR, 2026-12-22**); a streams file a child refuses at its start is a crash (exit 1), never a park; the
mid-run refusal pinned; a parked key whose file goes missing stays parked; **D27 amended** (exit 78). The re-review of `8a8ed0b`
passed with findings → addressed in **`5c60ea4`** (a key parked on what its child was started with; the park time pinned; the texts
true); CI green. ~~**Not merged, not deployed:** it ships with E10-T5 in `v0.3.0` (E10-T8).~~ The entry stays here for its evidence.

**Closed 2026-12-22:** shipped with **E10-T5**, **PR #43** (merged by Alex 2026-12-22T10:41:13Z; merge `781c9e7`; commits `381a0e4`,
`8a8ed0b`, `5c60ea4`) — a key IG refuses parked (exit 78), tried again once a day, D27 amended. **Not deployed:** it ships in
`v0.3.0` (E10-T8). The entry stays here, closed, for its evidence.

## B49 — Partition `ticks` by UTC day, retention as one database-level job

**Captured** 2026-12-23 (E10-T7's design nod; Alex: "build it with row deletes, add the partition backlog item") · **Likely home** —
(Alex's call; the trigger names E9's operations side) · **Trigger** nightly deletes becoming noticeable (many keys), or a home for
the job existing (E9's operations side) · **Relates to** E10-T7 (R3 — row deletes chosen; R2 — the verification) · D46 · D43 · E9

**What:** the textbook model for time-series retention (TimescaleDB's chunks, pg_partman): `ticks` partitioned by UTC day — a few days
created ahead, a default partition so a tick is never refused — and retention dropping a day's partition once every key's
market-days for it are verified (E10-T7's R2 check), run as **one database-level job outside the collectors** (DDL rights in one
place, one actor). Instant, no per-row WAL, no bloat, the space returned to the OS, and partition pruning for range queries.

**Costs:** owner rights for the job; partitions kept ahead; unique constraints must include `ts_utc` (the `id` primary key goes);
all-or-nothing per day across keys; a migration of the biggest table (rehearse on a restored copy).

**What carries over from E10-T7:** the verification, the re-archive guards and the streamed archive are identical; only "delete this
market-day" becomes "drop this day once every key passes".


## B50 — The heal's `expected` counts minutes a key did not owe — folded into E11 (2026-12-30) — homed in E11-T9 (2026-12-31) — closed 2026-12-31 (E11-T9, PR #49)

**Captured** 2026-12-30 (the first night of `v0.3.0` — the deploy document's `v0.3.1` section, step E) · **Likely home** E11-T6,
or a small fix before `v0.4.0` — E11-T1 rules which · **Trigger** — (folded at capture) · **Relates to** E10-T4 (the heal's
*owed* apart from *observed*) · E10-T8 (`v0.3.1` — a key owes a market from its first record of it) · D25 ·
`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/heal/Healer.java`

**What:** a key's heal reports `expected` in its `job_runs` detail as every minute of the day the market was not closed, owed or
not (`Healer`, the `expected` count — line 137 on main `0065a0f`), so the live key's first day read 1,440 for ~107 minutes
streamed. `missing` and `healedMinutes` are right (owed-limited). Cosmetic, but misleading in the record: count `expected` over
the owed minutes only, or name the field for what it counts. Small.

**Folded 2026-12-30 into E11** (the readable collector — PLANNED, not ruled): proposed home **E11-T6**, or a small fix before it.
Closed here when the ticket it lands in merges.

**Homed 2026-12-31 at E11-T1** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`): **E11-T9** (R7) — with B37, one small PR before the package move; `v0.4.0`'s notes name the two as its only output changes.

**Closed 2026-12-31:** shipped with **E11-T9**, **PR #49** (merged by Alex 2026-12-31T20:09:18Z; merge `d6a8ef0`; commit `8390ea3`) —
`expected` counted over the minutes the key owed. Unchanged on a day a key owed in full; it differs only on a day a market was added or
removed mid-day, or a day the market's first record falls inside — the wording for `v0.4.0`'s notes (E11-T7). The entry is kept,
closed, for its evidence.

## B51 — The AI framework extended: a virtual dev team — component-specialist agents, an epic orchestrator, a testing agent

**Captured** 2026-12-30 (Alex) · **Likely home** an epic of its own — a successor to E0 (the AI operating framework, complete
2026-11-22), its design session first (D13) · **Trigger** Alex's call — after E11's design session, or alongside E11 with E11 (a
multi-component refactor) as its first trial · **Relates to** E0 · D38 · B7 (its board-legibility and retrospective parts) ·
`.claude/ai-framework.md` (§1 roles, §5 the agents and skills inventory, §6 the contract review at epic boundaries)

**Why** (Alex): "i would also like to add a ticket to the backlog which extends the ai framework, and way of working … we could
define agents that are component specialists, and that can fetch info like its release, version, deploy state, and functional
capabilities, etc, known bugs, or fixes … an ai workflow that includes an epic orchestrator, that calls and sets sub agents to make
the PRs for their respective components, or have it do multiple epics at a time, like a virtual dev team, to increase the speed of
delivery … we could have a testing agent etc … i do like to oversee the work and not be pushing too much but … the point of paying
for claude code top tier amounts is to use it".

**What:**
- **Component specialists** — one per deployable or library (`market-data-service`, `ig-client`, `core`, `web/docs`; later
  `control-service`, `web/platform`). Each knows its component's current release and version, its deploy state (what runs on the
  box — from Loki/Grafana and the release record), its functional capabilities (the component spec, the Field Manual), its open bugs
  and backlog items, and its recent fixes; it answers questions about the component and prepares that component's PRs.
- **An epic orchestrator** — plans an epic's tickets into work, hands each to the component specialists (in isolated worktrees),
  collects their PRs and runs the reviews; able to drive more than one epic at a time.
- **A testing agent** — owns the testing doctrine (mutation verification, independent anchors, failure-mode tests) across PRs.

**What stays:** Alex rules and merges (Claude proposes, Alex rules — `.claude/ai-framework.md` §1); PR-only to main; CI green; the
doctrine review before each PR; G1–G8. Alex oversees without being the bottleneck — **the shape of that oversight** (what he
reviews, at what cadence, what agents may do without him) is the design session's main question.

**What exists to build on:** the project agents (`doctrine-reviewer`, `board-steward`, `db-admin`, `seed-pack-librarian`); the
skills (`/start-ticket`, `/design-session`, `/sanity-lap`); Claude Code's subagents, worktrees and multi-agent workflows.

## B52 — Per-service config folders: `deploy/<service>/` for each service's Dockerfile, entrypoint and env examples — returned from E11 (2026-12-31)

**Captured** 2026-12-21 (E10-T5's nod, R11 — "done with B46, not in T5") · **returned** 2026-12-31 (E11-T1, R9 — Alex: "happy with
the deferrals, we will do them later at a better time, and not bundle too much into the release") · **Likely home** — (not placed;
for E13-T1 if a per-component layout earns it) · **Trigger** Alex's call — not scheduled · **Relates to** E10-T5 (the nod's R11) ·
E11-T3 (its first proposed home, dropped) · E13 (a pipeline and a version per component) · `deploy/` (`deploy.sh`, the compose files,
`deploy/env/*.example`) · `.github/workflows/release.yml`

**What:** a service's Dockerfile, entrypoint and env examples under `deploy/<service>/` — today's `deploy/env/*.example` split per
service — with `deploy.sh`, the compose files and the release workflow following the new paths.

**Why returned** (the session record `docs/design/sessions/2026-12-31-the-readable-collector.md`, R9): a change to the production
deploy path for little readability gain, so it stays out of E11's release. E13's per-component pipelines and versioning may give it
a reason of its own — for that session.

## B53 — The instrument id sequence burns a value on every miss

**Captured** 2027-01-01 (E11-T4's reviews) · **Likely home** the backlog — no epic yet · **Trigger** the next change to
`InstrumentIds`, or the sequence nearing its `smallint` ceiling · **Relates to** E11-T4 · `market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/db/InstrumentIds.java`

**What:** `InstrumentIds.idFor` inserts with `ON CONFLICT` before it selects, so each cache miss burns a sequence value. Production had
used 217 of 32,767 by 2026-12-31, about 3 a day. The fix: select first, insert only on a miss. Not urgent.

## B54 — The belt's edge cases seen during E11-T4

**Captured** 2027-01-01 (E11-T4's reviews) · **Likely home** the backlog — no epic yet · **Trigger** the next change to the belt
(`market-data-service/.../marketdata/belt/`), or one of these seen live · **Relates to** E11-T4 (PR #53) · B15

**What:** seen during T4, none changed by it (T4 changed no behaviour): a removed market can be resubscribed by a stale rejection;
give-up is not honoured inside one change or remedy list; the park fingerprint is compared by `hashCode`; the jitter is re-drawn on
every pacing check; the severity lint misses `.at(...)`. Each to be checked and fixed or recorded moot.

## B55 — The launcher's edge cases seen during E11-T4

**Captured** 2027-01-01 (E11-T4's reviews) · **Likely home** the backlog — no epic yet · **Trigger** the next change to the launcher
(`market-data-service/.../marketdata/launcher/`), or one of these seen live · **Relates to** E11-T4 (PR #52) · E10-T5 · B48

**What:** seen during T4, none changed by it: a killed predecessor's successor meets the lock; `health()` blocks during `stopAll`; an
interrupted hook leaves the lock open; a refused restart drops the crash count. Each to be checked and fixed or recorded moot.

## B56 — The heal's read-path costs

**Captured** 2027-01-01 (E11-T4's reviews) · **Likely home** the backlog — no epic yet · **Trigger** the heal's run time growing
noticeably, or the next change to the heal's store (`market-data-service/.../marketdata/heal/`) · **Relates to** E11-T4 (PR #54) · B53

**What:** seen during T4, none changed by it: the heal reads all `service_start` history on every heal; the heal's reads create
instrument rows; `runs()` resolves an id it does not use.

## B57 — The belt's recorded detail: three small gaps in what its events say

**Captured** 2027-01-01 (E11-T6's B15 re-check) · **Likely home** the backlog — no epic yet · **Trigger** the next change to the
belt's events or the heartbeat, or the 20 (d) query below · **Relates to** B15 (review 20 (b), (c), (d)) · E11-T6

**What:** from B15, none changed by E11-T6:
- **20 (b):** `Observation.Subscribed` carries no stamp, so a late confirm from a pair a Retry replaced is credited to the new attempt. Harmful only under a flap that alternates legs.
- **20 (c):** a re-asked `SUBSCRIPTION_REJECTED`, `CONNECTION_DEAD` or `UNSUBSCRIBE_REFUSED` row names no epic and no detail, because the ladder keeps only the reason. Keep the epic and detail beside it.
- **20 (d):** the DEAL flag is only taught by a full tick parse (`StreamParsers` needs TIMESTAMP, BID, ASK and DLG_FLAG), so a flag sent with blank prices would never re-teach the stand-down. Its check: one SQL query on the box for a weekend `TICK_SILENT`, or malformed rows, after a `STAND_DOWN_TEACHING`. If there are none, recorded moot by observation.
- **The heartbeat's two exits** (lock and backstop) print their FATAL line without `CollectorExit`'s restart wording.
