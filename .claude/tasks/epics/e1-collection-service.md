# E1 plan — Collection service, deployed 24/7

> **What this is.** The per-ticket planning layer for E1: approach, build order, test plan,
> and the decisions each ticket must settle *inside itself*. The board row stays the index +
> DoD; this file holds the how. **Plans here are living sketches** — refined (not
> re-approved) when `/start-ticket` picks the ticket up; real scope changes still go through
> the board.
>
> Sources: broker playbook §1–§7 (the porting spec), phase-1 build plan §3–§7 (porting order,
> module design, deploy analysis), data-platform-design (atoms, healing, coverage),
> decisions D2/D6 (amended 2026-10-15 — no Spring in the collector)/D12; the 2026-10-15 session
> (D31–D33) for the `platform` user, the command plane, telemetry and the dead-man ping.

**Status: ✅ complete 2026-10-31** (Alex approved the close-out) — T1–T16 done; the collector in production on IG demo since
2026-10-18, the primary capture since 2026-10-30 (D36), `v0.2.0` with its metrics and dashboards since 2026-10-31 (T16 § "Done
(2026-10-31)"). Open after the close: PR #33 (the dashboard fixes), the week's monitoring, the gated demo smoke's captures
(the known residual since T6); then the pause, re-entry at backlog B26.

**Reopened 2026-11-22 for T17** (Alex: "yes cut the follow-ups ticket and do the nod") — the collector follow-ups after the
first month, from B26's design session (D39) and backlog B29, B25, B22, B28. E1 closes again when T17 merges (T17 §).

**Status: ✅ complete again 2026-12-13** (Alex closed T17: "yes to all") — T1–T17 done, no ticket open; `v0.2.1` in production
since 2026-11-22 (T17 § "Done (2026-12-13)").

## Epic shape

**Dependency spine:** T2 (session/REST) → T3 (streaming) → T4 (persistence) → T5 (resilience)
→ T14 (the platform user — the `platform` seed before the first production rows, R10/D31) → T6 (EOD cycle)
→ T7 (deploy — its first production deploy after T15, the first live weekend's findings: Alex, 2026-10-18) → T8 (shadow-diff acceptance). Genuine parallelism: T4's
schema/migrations can start alongside T3; T6's Parquet half only needs T2+T4 (its digest left for E9 — D30).
**Risk concentrates in T5** (the resilience belt is most of what the playbook exists to
transfer — budget it as the long tail) and in T6's provider-allowance realities.
**Trust arrives only at T8** — until the shadow week diffs clean, the Python appliance
remains the capture of record. (Arrived 2026-10-30: D36, Tradebench the primary capture.)

---

## T1 — Foundations ✅ (PR #1, 2026-09-27)

Done: Gradle 9.8 Kotlin DSL multi-module (`core`, `ig-client`, `market-data-service`),
Java 25 LTS toolchain, CI + branch protection, walking skeletons mutation-verified. D12.

## T2 — `ig-client`: session + REST core ✅ (PR #2, 2026-09-27)

**Goal:** an authenticated, paced, typed IG REST core the whole platform stands on.
**Build order** (build plan §3 — the playbook's own recommendation):
1. **Error taxonomy first**: fatal-config vs retryable — prevents both classic failure
   modes (retrying a fatal into a lockout; dying on a transient). *(Refined in-build
   2026-09-27: the enum is two-class; "session-dead" is a context, not an error code —
   handled behaviourally by `IgSessionManager.afterFailure()` (cheap GET /session
   validation → fresh login only when tokens are dead, §1.2/§1.6). T5's supervisor calls
   `afterFailure()`; there is no SESSION_DEAD class to look for.)*
2. **Session**: v2/v3 login → account switch → token store (CST/XST from response headers,
   token↔account binding, no login cache); re-login policy; demo/live selected by ONE flag
   that also picks base URL + API key (playbook §1.1–§1.5, §1.7 — preferred-account trap).
3. **REST endpoints E1 needs**: market details (incl. dealing-rules snapshot, §5.1),
   historical prices v3 (T6's heal path — numpoints+1 and TZ traps, §4.2; parse the
   allowance metadata for T6's budget). *(Refined at start 2026-09-27: positions/orders
   stubs dropped — dead uncalled code invites rot; the OMS era adds them against real
   contract tests.)*
4. **Pacing guard**: request budget honouring IG's real session limits (§6).
**Stack:** JDK `HttpClient` + Jackson; zero Spring in this module (rule from T1).
**Config:** typed, no code defaults, secrets via env beside config (G1); instance-named.
**Tests:** unit on fakes/WireMock; **golden bytes** for wire contracts (login + prices
responses); failure-mode tests fail closed (rejected key, expired tokens, 4xx vs 5xx per
taxonomy); one env-gated integration smoke: log into demo, print account + LS endpoint —
excluded from CI by default.
**In-ticket decisions:** none expected to escalate; endpoint DTO shapes settle here.

## T3 — Streaming: ticks + sealed 1m bars ✅ (PR #4, 2026-09-28; live-proven Sunday, Alex's ruling)

*(Design nod ruled by Alex 2026-09-28: bar domain = bid+ask OHLC stored, mid derived
per-field at 1m then aggregated upward — D15; tick = (epic, instant, bid, ask), DLG_FLAG
routed to state machinery not per-tick storage; core.time SPI born now;
core.events revised same-era (Alex 2026-09-28): the event-stream SPI is PARKED to E3's
engine design session (idea doc §8: pull vs push, tick/bar tie-break, seek/stepBack,
forming bars) — nothing consumed the T3 placeholder and its push shape contradicted the
idea doc's pull leaning; library hands parsed DTOs to a caller-supplied consumer, the service owns
the queues; DoD vehicle = env-gated JSONL capture runner, no Spring yet; Lightstreamer
`ls-javase-client:5.3.3`.)*

**Goal:** live DAX ticks + sealed 1m bars flowing through our own transport seam.
**Approach:** wrap `com.lightstreamer:ls-javase-client` (5.2.x — official, maintained;
hand-rolling TLCP buys nothing): connect with `CST-…|XST-…` wiring (§1.1), subscribe PRICE
(ticks) + CHART:1MINUTE per market, **accept `CONS_END=1` only** — in-progress candle
updates die at the parser. Callback discipline (§2.4): parse cheap on the LS thread, hand
off to queues — `ArrayBlockingQueue` shed-oldest for ticks, unbounded for bars; backpressure
never reaches the socket. Connection-status events exposed for T5's supervisor.
Per-market subscriptions (identity-vs-addressing, triage D16).
**Tests:** fake stream behind our own transport interface (these fakes are the seed of the
future simulator pillar); golden fixtures of real LS field maps (§2.1–§2.3 — per-field-mid
consolidation, epoch-ms UTC); sealing-rule tests exact on the CONS_END boundary.
**DoD anchor:** a live demo session captures a full DAX day of ticks + 1m bars locally.
**In-ticket decisions:** tick field set (bid/ask/last per playbook §2.1) recorded in the DTO.

## T4 — Persistence ✅ (PR #5, 2026-09-28)

**Goal:** captured data lands in Postgres through the real write path, schema born right.
**Approach:** Flyway from V1: `instruments`, `ticks`, `bars_1m` (**user + source columns
from day one** — the two first-class dimensions), `service_events`, `job_runs`.
Least-privilege roles (triage D22). Writer consumes T3's queues with **batch upserts,
idempotent by key, ack-after-apply** (at-least-once doctrine). **Single-instance advisory
lock** (`pg_try_advisory_lock`, playbook §7) — no persistence ⇒ do not run (fail closed).
Generated schema render + CI drift gate (triage D23).
**Tests:** Testcontainers suite through the real path; idempotency test = same batch twice,
one row set; drift gate red on an uncommitted schema change (mutation-verify the gate
itself).
**Design nod ruled (Alex, 2026-09-28):** capture rows belong to `default-user` (platform
tier formalised at E4) · tick key = surrogate PK + UNIQUE(user,source,instrument,ts,bid,ask)
ON CONFLICT DO NOTHING (exact dupes drop; same-ms distinct prices both survive —
finest-truth) · `instruments` FK table, not inline epics · plain JDBC + HikariCP + Flyway,
Spring waits for T6 · JSONL back-import deferred.
**In-ticket decisions:** none — tick-lake *format* (PRD Q#4's open half) explicitly does NOT
block: Postgres rows now, Parquet export is T6's job, revisit at scale.

## T5 — Resilience belt ✅ (slices A + B PR #11, 2026-10-01 · slice C PR #12, 2026-10-04 — complete)

**Type** build · **Branch** `e1-t5-resilience` (slices A + B; slice C on `e1-t5c-supervisor-shell`) · **Started** 2026-09-28 · **Blocked by** —

**Goal:** the service self-heals and self-reports; quiet is healthy, silence is an alarm.
**Pieces** (all pure logic on injectable clocks, no wall-clock reads):
- **Reconnect supervisor** with backoff + ceiling and the **stuck-substate escalation
  ladder** (triage D25 — the WILL-RETRY/TRYING-RECOVERY hang the prototype never fixed:
  build the full ladder from day one).
- **Staleness watchdog**: should-be-ticking derived from the stream itself (a connected
  socket is not a live feed); **monotonic vs wall discriminator** separates host-suspend
  from feed-death (§3.4).
- **Gap detection** writing gap rows as information, not errors (gaps are facts about the
  world; T6 acts on them).
- Structured `service_events` + quiet-is-healthy warnings stream.
**Tests:** scripted failure scenarios on fakes — dead socket, silent-while-connected, host
suspend — **each mutation-verified** (per DoD); boundary tests exact on escalation
thresholds.
**Design nod ruled (Alex, 2026-09-28):** witness quarantine built now (complete belt;
N=1 parity structural) · dedicated `bar_gaps` table (V2, healed_at for T6, coverage seed)
· pacer budget discovery via GET /operations/application in-ticket (start 10/min
conservative, adjust minus headroom post-login) · exhaustion = clean exit(0), container
restart policy is the outer loop at T7 · all §8 timings in one `Tuning` record with
playbook defaults as named constants (policy, not machine config; env overrides only when
actually needed).
**Amended (Alex, 2026-10-03, slice C step 6) — exhaustion re-ruled:** recovery is a **time
budget**, not a rebuild count — `Tuning.giveUpAfter` = **10 min** of continuous no-streaming
from an outage's first rebuild (the 10-rebuild ceiling stays as a cap; rung cadence is
detector-driven — a 10-rung ladder spans 20 min–3.5 h depending on which detector drives
it — so a count was never the number it looked like) →
`FEED_DEAD` (detail `reason`: budget · ceiling · fatal_config) → orderly **`exit(1)`**, not 0:
the mission failed, and 1 restarts under every policy (`always` / `unless-stopped` /
`on-failure`) instead of making `restart: always` load-bearing. Boot retries *retryable* IG
errors under the login gate (30s between attempts, bounded by the same 10-min budget — the
error taxonomy defaults unknown codes to retryable, so an unbounded boot loop would retry a
wrong password forever) and fails loud on a rejected configuration or an exhausted budget, so
a restart during an outage never becomes a login storm; a rejected configuration mid-ladder
stops recovery at once, and `error.security.invalid-details` (wrong identifier/password) is
now classified fatal. A rebuild opens the outage in the classifier (the resume is a
replacement) and superseded connections are gated, so the ladder reset never races the
farewell `DISCONNECTED`. *Why:* a JVM restart is ≈ free during an IG
outage (the feed is already dead; one process per job, B1) and the only cure for a wedged
process — so err short. **Also ruled 2026-10-03:** observability writes are best-effort-but-loud in
both the pump (step 3) and the belt (step-6 review) — counted, surfaced by the heartbeat, never
fatal — while the sink stays fail-closed (its hold-and-retry refinement is **T9**); shutdown stops
and joins the sweep thread before closing the stream. Pacer discovery (step 5): start at 10/min,
then min(`allowanceAccountOverall`, `allowanceApplicationOverall`) − **5** headroom (≥1) from
`GET /operations/application` — ruled 2026-10-03 (Alex): the account figure is shared by every key
on the account, so the tighter of the two binds; both are refused at the boundary when missing or
non-positive; an unlisted key or a failed read keeps the start and says so (`IG_API_ERROR` + log).
**Build slices:** A pure cores (supervise/coverage decision logic + scenario tests) →
B store side (EventLog, V2 bar_gaps, drift regen) → C shell (Supervisor, HealthProbe,
Main rewiring, heartbeat, pacer discovery).
**Slice B builds to the E9-T1 data-model spec** (D25, `docs/design/observability-and-data-model.md`):
the event log = **`service_events` v2** (dimensions + severity + occurrence/recorded split), the
**`bar_gaps`** table (persist `GapDetector.Gap` + `healed_at`/`heal_outcome`), and a
**`capture_status`** per-heartbeat UPSERT (the console's health source) — so the collector writes
the console-ready shapes once. Q1 (streaming schedule) is ruled there too (three clocks; generous
window; expected `market_calendar`).
**Slice B — ✅ done** (PR #11, 2026-09-30): `service_events` v2 + `bar_gaps` + `capture_status` +
the `marketdata.events` vocabulary + the `EventLog`/`GapStore`/`StatusStore` seam over
`PostgresObservabilityStore`; 8 mutations verified; doctrine review pass-with-findings (F1–F4 fixed).
**Slice C — design nod ruled (Alex, 2026-09-30):** the Supervisor is a **per-session `CaptureJob`
unit** (not a global singleton) so multi-user later = run N (backlog B1); observations cheap on the
LS callback, remedies on a dedicated `capture-supervisor` thread composing the five slice-A cores;
**per-item subscribe/unsubscribe built into the transport** (surgical `RESUBSCRIBE` + quarantine,
§3.5 — never a full rebuild for one market's hiccup; also the primitive B1's dynamic reload reuses);
`GapDetector` fed on the pump thread → `GapStore.record` + a `bar_gap` event (DB work off the
callback); decision #1 completed — the pump gains an `EventLog` and emits `market_state_change`
(events are **db-only**; jsonl stays market-data-only); the watchdog reads per-market last-seen
times exposed by `Buffers`; `RequestPacer` gains `setPerMinute(int)` for post-login pacer discovery.
Out of scope → **backlog B1** (stream-jobs): the config/profiles DB, multi-user job manager, dynamic
reload.
**Post-sweep refinement (2026-09-28, trading-ig comparison):** the REST pacer's budget is
discovered at service startup from `GET /operations/application` (minus headroom) or
config-injected — field data shows demo keys enforce 10/min, not the published 30; never
assume the constant.
**Slice C — ✅ landed (PR #12 from `e1-t5c-supervisor-shell`, merged by Alex 2026-10-04 — completes T5):**
the `Supervisor` shell composing the slice-A cores on a dedicated 1s sweep thread; `IgStreamControl` as
the real `StreamControl` (boot + rebuild on one path, per-item subscribe/unsubscribe, generation-gated
callbacks, bounded boot); `HealthProbe` publishing `capture_status` each 60s heartbeat; gaps + market
state onto the `EventLog` (the capture sink is market-data-only); post-login pacer discovery
(`RequestPacer.CONSERVATIVE_START` 10/min → min(account, application) − 5 via
`GET /operations/application`); `java-test-fixtures` (`FakeStreamTransport`); Field Manual ch. 10 "The
failure playbook" + ch. 08 brought true; component page refreshed. DoD scenarios on fakes — dead socket
(`SupervisorTest`, `IgStreamControlTest`), silent-while-connected (`SupervisorTest`,
`StalenessWatchdogTest`), host suspend (`SupervisorTest.hostSleep…` ×2, `StalenessWatchdogTest`) — each
mutation-verified. 89 mutations killed across steps 2a–6 + the whole-slice review (step 6: 36 of 37 —
the survivor exposed redundant code, removed); doctrine reviews per-step (3–6) + whole-slice
pass-with-findings F1–F10, fixed on-branch except F9 (a declared residual). Tests at merge: ig-client 92
· market-data-service 143 · docs site 63 · 0 failures. The 2026-10-03 rulings above are logged as **D27**.
**Residuals (recorded 2026-10-04 — not tickets; Alex decides whether to ticket). Update 2026-10-05: residuals
2 and 3 are now E1-T11's DoD** — the scenario harness; the PR #14 review confirmed the missing composed-loop test
as the root of its findings 1, 2, 4, 5, 8 and 11. Residual 1 is folded into E1-T6 by its nod (ruling 5, 2026-10-16). **Update 2026-10-08: residual 2 is closed,
final at T11's merge (PR #16); residual 3 is closed in its rebaseline half at the same merge, and its rebuild half
closed with T10 A2 on 2026-10-09 — ruled 2026-10-08 (Alex); the 2026-10-09 update below** (`BeltScenariosTest` drives the composed loop over `CaptureAssembly`;
the host-suspend scenario pins the rebaseline — a 16-minute wall jump raises no `WATCHDOG_STALE` and is annotated
`hostSlept`, no rebuild, the client reconnects itself; the rebuild half — the host wakes with the Lightstreamer client
stuck in `DISCONNECTED:WILL-RETRY` and the escalator rebuilds 120s after the wake, measured in awake time — was pinned
at T11 only by the `@Disabled` dead-socket scenario, without the suspend (T11's doctrine review, finding 6), and is
now an A2 scenario: that scenario with a 16-minute host suspend in front of the hang, as ruled — built the hang then the
suspend, below; T11's DoD wording stays as written). **Update 2026-10-09: residual 3 is closed, final — its rebuild half at A2,
`aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime` (PR #17, merged by Alex 2026-10-09, merge `2a2f289`), the hang then
the suspend as reordered at A2's doctrine review (finding 1) so it discriminates awake from wall time — recorded as a deviation
from the 2026-10-08 ruling's "suspend in front of the hang", with the reason (with the suspend first the scenario did not
discriminate awake from wall time; reordered and `hostSlept=true` asserted, a consistent-wall-clock escalator fails it —
rebuild at 60, not 180); its rebaseline half at T11 (PR #16, 2026-10-08).**
1. The gated demo smoke (`IG_SMOKE=1 ./gradlew :ig-client:demoSmoke`) has not run, so the
   `application-allowance.json` wire fixture is *authored*, not captured — run it and re-golden before
   T6's heal budget leans on pacer discovery. A skew fails safe today: refused at the boundary, 10/min kept.
2. No composed-loop test — `Supervisor` ↔ `IgStreamControl` ↔ `FakeStreamTransport` through the single
   `bind()`. Each layer is tested; the composition is not. **→ E1-T11 (DoD) — closed, final at T11's merge (PR #16, 2026-10-08).**
3. No shell-level suspend → wake → `WILL-RETRY` → rebuild scenario — the rebaseline path is pinned only
   in slice A's `StalenessWatchdogTest`. **→ E1-T11 (DoD) — closed in its rebaseline half at T11's merge
   (PR #16, 2026-10-08)** (`aLidCloseIsAnnotatedNotTreatedAsAnOutage` — renamed `aHostSuspendIsAnnotatedNotTreatedAsAnOutage`
   at A2, ruling 3, PR #17: a 16-minute wall jump, no `WATCHDOG_STALE`, annotated `hostSlept`, no rebuild); **the rebuild
   half → T10 A2 (ruled 2026-10-08, Alex) — closed at A2, final (PR #17, merged 2026-10-09, `2a2f289`):**
   `aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime` — a variant of the dead-socket scenario
   (`aDeadSocketIsTheEscalatorsToRebuildAtOneHundredAndTwentySeconds`, #5) with a 16-minute host suspend; the ruling placed
   the suspend in front of the hang, and A2's doctrine review (finding 1, medium) reordered it — the hang, then the suspend,
   `hostSlept=true` asserted — so a consistent-wall-clock escalator fails it (rebuild at 60, not 180); recorded as a deviation
   from the ruling's ordering, for that reason: the host wakes with the Lightstreamer client stuck in `DISCONNECTED:WILL-RETRY`
   and the escalator rebuilds it, measured in awake time. **Residual 3 is closed, final (2026-10-09).**

## T6 — Daily completeness + archive (D6 amended, D30) ✅ (done 2026-10-17 — PR #27, merged by Alex, merge `de62833`; the DoD's staging item carried to T7; started 2026-10-16; design nod held 2026-10-16, Alex; ruling 4 re-ruled and ruling 5 verified the same evening; re-scoped 2026-10-11 by D30; unblocked 2026-10-11 by E1-T13's merge, PR #25; trued 2026-10-15 — no Spring, R7; T14 first — ✅ merged 2026-10-16, PR #26)

**Type** build · **Branch** `e1-t6-heal-and-archive` (cut from main 2026-10-11; merged from it, PR #27 → `main`, 2026-10-17 — branch deleted) · **Started** 2026-10-16 · **Blocked by** —

**Re-scoped 2026-10-11 (Alex — D30; D6 amended):** the collection service streams and stores; it
does not email, alert or report. The digest phase leaves this ticket for **E9-T5** — the capture
digest, the stale-heartbeat alarm, every notification, and the email-transport decision (SMTP vs
API service) go with it. The P9 proof-of-life moves too: the digest's *content* proves the collector
lived, its own *absence* alarms the reporter. What stays here is the data work and its audit trail.
**Accepted cost (ruled explicitly):** no email until E9 is deployed — from the first deploy (T7)
until then Alex checks the service by hand each evening: the heartbeat line, `capture_status`
freshness, the day's `job_runs` row. A thin reporter pulled forward was declined (it would widen
this service's scope; "the sooner the E9 service is up the better"). Alex's plan: heal + archive
this week, deploy (T7) next weekend. Branch `e1-t6-heal-and-archive` cut from `main` 2026-10-11;
Alex starts it next session with the design nod (D13).

**Trued 2026-10-15 (the design session — R7, R10, D31; the calendar-source item handed to this nod):**
**no Spring in the collector** — the EOD job runs on a plain scheduled executor inside the existing
process (D6 amended 2026-10-15: "a plain scheduled task" never needed the framework; Spring's earning
moment is `control-service`, D31); the architecture spec's §3.4 trued the same evening. **T14 lands
first** (the platform user, R10): the heal's and the archive's rows carry the user `platform` from the
start — not a blocker, sequenced ahead so this ticket's fixtures are born right; T6's nod on 2026-10-16
does not wait for it. The nod sheet gains **the expected calendar's source** (below). Alex's plan
stands: heal + archive this week, deploy (T7) this weekend (2026-10-17).

**Goal:** every trading day ends healed and archived off-box, with an audited `job_runs` row per
run — or the row's absence itself alarms (P9).
**Approach:** one EOD job on **a plain scheduled executor in the existing process — no Spring in the
collector** (D6 amended 2026-10-15, R7; NOT Spring Batch, never was), two phases, each run
writing its audited `job_runs` row, clean or not:
1. **Heal**: diff expected-vs-present 1m bars (expected = IG's own word — recorded `DEAL` spans open,
   other flags' spans closed, unobserved windows unknown and asked of IG's REST history — the nod's
   ruling (4) as re-ruled, below); gap-sized dated requests (ruling 5, verified); REST v3 backfill window-clipped and paced
   (the ~10k-points/week allowance is real — §4.3); outcomes classified
   `healed / tickless-at-source / failed`. **Ticks are stream-only** — provably
   unrecoverable from IG REST; the job never claims otherwise.
   *(Ruling 2026-09-27: `IgRestClient` throws on a candle without `snapshotTimeUTC` — the
   healer catches per-request and classifies the outcome `failed`; blast-radius policy is
   the healer's, never the wire layer's.)*
2. **Archive**: day's capture → Parquet → object storage (offsite copy, backtest-ready); the
   archive recorded as a row (D25's `archives`) so E9 can list and link it.
**The alarm:** the `job_runs` row's absence — read by E9-T5's digest once it lands; until then
checked by hand each evening (the runbook documents the check: heartbeat line ·
`capture_status` freshness · the day's `job_runs` row).
**Tests:** heal classification table-driven and exact; allowance/pacing boundary tests; a failed
phase still writes its `job_runs` row (failure-mode test — the row is the audit, clean or not);
Parquet schema-and-values contract (as built — a byte golden was dropped: DuckDB's bytes carry its version, so a golden would break on every upgrade without the contract changing) for the day-export contract.
**Nod (Alex, 2026-10-16)** — the design nod (D13), held the day the ticket started; it replaces the
open in-ticket decisions and the two queued nod items (the schema/role story, 2026-09-28; the expected
calendar's source, 2026-10-15) and the B2 retry choice this § carried:
1. **Object store: Cloudflare R2 for now**, written through an **`ObjectStore` port over the S3
   protocol** (R2, AWS S3, GCS, Backblaze B2 and Hetzner all speak it) — T6 is provider-neutral; the
   bucket, endpoint and keys are env config chosen at T7. Tests run against **MinIO in Testcontainers**.
2. **The S3 client: the AWS SDK v2 S3 module** — a code library only, pointed at R2's endpoint; no AWS
   account.
3. **Parquet stays in T6** — the offsite, backtest-ready copy and the console's download (E9-T6);
   Postgres stays the primary store (D17). Writer **`parquet-java` with Hadoop trimmed**; the jar is
   measured in the archive increment (④); **DuckDB JDBC the fallback**.
4. **The calendar — re-ruled the same evening on the wire's evidence (Alex, 2026-10-16; D25 amended):
   no hand-kept `market_calendar`.** IG publishes no hours for the epic (`GET /markets/IX.D.DAX.DAILY.IP`
   returns `openingHours: null` — the probe, below), and a calendar nobody can source cannot be
   maintained. "Open" is IG's own word: inside a recorded `DEAL` span a missing bar is a gap; inside any
   other flag's span it is not; where the collector was not observing — its last sign of life before a
   boot → that boot's `service_start` — the window is **unknown** and the heal asks IG's REST history,
   whose candles say whether the market was open (this answers the original objection: derivation
   failed exactly when the collector was down). Holidays need no list — IG never flags them `DEAL`.
   Auto-heal on by default for the platform tier; the off switch and an on-demand heal are E9-T8's.
   Revisit once weeks of history show what is wanted (Alex: "not a major thing until we use it every
   day"). The heal's classification tests anchor on the flag spans' boundaries (a gap on a `DEAL`
   span's edge; a minute under another flag never a gap; an unobserved minute unknown).
   *Superseded wording (the nod, earlier that day): D25 R5's static `market_calendar` the primary truth,
   refined by recorded CLOSED/SUSPEND flags, seeded with IG's hours for the epic.*
5. **Dated REST requests**: verified first by a **demo smoke call** (this folds in T5 residual 1 — the
   gated `IG_SMOKE=1 ./gradlew :ig-client:demoSmoke`, re-golden `application-allowance.json`);
   gap-sized requests if they hold, last-N bounded by the scan otherwise.
   **Verified 2026-10-16** — `MarketHoursAndDatedPricesProbe` (ig-client smoke, gated `IG_SMOKE=1`),
   run once against demo: a dated `GET /prices?from&to` works, reads `from`/`to` in the **account's
   local time** (asked 08:00–08:10, got 07:00–07:10Z — BST), both ends inclusive, one allowance point
   per candle (9,957 of 10,000 left this week). The heal therefore asks **exactly a gap's minutes**,
   converting UTC to the account's zone; the last-N fallback is not needed.
6. **REST retry: Resilience4j's retry** — one standard for resilience across every service, as for logs
   and metrics (Alex; D33's reasoning). A plain-Java library: ig-client stays framework-free (never Spring
   Retry / Spring Cloud CB). The belt's own `BackoffPolicy` stays for session rebuilds. This supersedes
   the plan's "hand-roll vs Resilience4j" and backlog B2's first slice (noted in B2). The weekly
   `exceeded-account-historical-data-allowance` stays budget-exhausted, never retried (below).
7. **Archive day = the UTC calendar day**, one file per market per day per kind (ticks, bars);
   cross-day indicator warm-up reads several days — no weekly files.
8. **No `TRADEBENCH_EOD_AT`**: the job is driven at runtime — it wakes every few minutes and does every
   market-day that has closed and has no `job_runs` row (catch-up for free). *Trued by ruling 4's
   re-ruling:* "closed" is read off the recorded flags, not a calendar, and the clause about editing
   the calendar from the platform lapses with the calendar.
9. **Database roles: owner / app (DML only) / read-only**, per service database, created by T7's ops
   script; stay on `public` with `CREATE` revoked from the app and read-only roles (no named schema).

**Increments (revised 2026-10-16 with ruling 4's re-ruling):** ① migration (the `archives` table only —
no `market_calendar`) · ② the job runner, driven by the recorded flags, + `job_runs` per phase, plus
**`SERVICE_START` at boot and `SERVICE_STOP` on an orderly stop** (catalogued since D25, never written —
they bound the unknown windows) · ③ the heal (scan, classify open / closed / unknown, fetch exactly the
gap's minutes, upsert) · ④ the archive (Parquet schema-and-values contract (as built — a byte golden was dropped: DuckDB's bytes carry its version, so a golden would break on every upgrade without the contract changing), upload, manifest row) · ⑤ docs + runbook.
The probe's captures become the **re-goldened `/markets` and `/prices` wire fixtures** (the wire
README asked T6 to re-golden them from captured bytes).

**Alongside (Alex asked at this nod):** a **platform architecture page** — context, deployables,
ownership of databases/streams/buckets, identity at three levels (people, services, database roles) —
is being written docs-only to `main` first.

**Post-sweep refinement (2026-09-28):** `exceeded-account-historical-data-allowance` resets
*weekly* — the heal treats it as budget-exhausted (plan via the parsed `Allowance` metadata
before firing), never as a backoff-and-retry error.
**ig-client REST resilience (backlog B2):** the healer is the **first consumer of transient
REST retry** on the ig-client — Resilience4j's retry (ruling 6); the broad OMS/enquiries surface rolls
it out at E6.



**Ruled 2026-10-17 (Alex, at the T6 PR) — was Decision (TBD), the re-review's N6:** quarantined → *unknown*, built when a second market arrives (backlog B17); long CLOSED stand-down → *stays observed* (the teaching resubscribe is its guard). The question as it was put: Observation reads only the
connection's status, so two cases still count as observing: a **quarantined** market (its pair unsubscribed,
`MARKET_QUARANTINED`, never released within a process) and a **long CLOSED stand-down** the 12-hour teaching
resubscribe has not yet confirmed (a reopen during it reads as closed until the next teach). Treating both as
*unknown* would ask IG — free on closed spans, since IG returns no candles there. Not built: it extends ruling 4
beyond D27's one streaming rule.

**At the PR (2026-10-17)** — superseded by the close-out below. PR #27 opened (GitHub stamps 2026-10-16T23:45Z), CI green (`build`, `web`, GitGuardian). Commits on the
branch: ① `6915f5d` · ② `c12ccbb` · ③ `dae3e38` · ④ `a37039e` · ⑤ `4f6e772` · the doctrine review's fixes `b9dc94e` ·
the re-review's fixes `babfd5b` · board `a8bc216` `5ba663c` `87a7bef` · main merged in `f176dd1`. `./gradlew build` 449
tests (+74 on main); `replayAcceptance` 6/6; docs site 65/65; 66 mutations. Doctrine review FAIL (12 findings), all fixed;
the focused re-review PASS-WITH-FINDINGS, its code findings fixed (its N6 is the Decision (TBD) above). **DoD not fully
met by this PR:** "staging produces the archive end-to-end" — staging is E1-T7's; the path is proven in tests against
real Postgres and an S3-protocol server, not on staging. **For Alex at the merge:** (a) the proposed refinement of
ruling 4 — observing = streaming (D25, marked proposed; merging rules it); (b) the Decision (TBD) above. **Surfaced at
the PR as decisions:** the archive's Parquet writer is DuckDB JDBC (ruling 3's fallback, not `parquet-java`); the heal
keeps a 2,000-point allowance reserve.

**Closed out 2026-10-17 — ✅ merged.** PR #27 merged by Alex (GitHub stamps 2026-10-17T17:19:45Z), merge `de62833`; the
branch deleted locally and on origin; CI green on the merged head (`build`, `web`, GitGuardian) — one `build` attempt on
`19bfebc` failed on the pre-existing intermittent `PostgresStoreTest.aTickHeldBeforeItsBindFailsIsStillRecovered` and passed
on re-run (0 of 20 local runs failed; cause unknown — CI keeps no test reports; backlog B18). **Ruled at the merge (Alex,
2026-10-17; `19bfebc`):** (a) D25 refined — observing means streaming; (b) a quarantined market is unknown (backlog B17, built
at the second market), a long CLOSED stand-down stays observed (the paragraph above). The decisions surfaced at the PR —
DuckDB JDBC as the writer, the 2,000-point reserve, the schema-and-values Parquet contract in place of a byte golden — merged as
built. **DoD:** a `job_runs` row every run, clean or not — met (failure-mode tests); the row's absence the alarm, the evening
hand check documented in the runbook — met; **"staging produces the archive end-to-end" — carried to E1-T7** (staging is
T7's; the path proven in tests against real Postgres and an S3-protocol server). Evidence: `./gradlew build` 449 tests (+74 on
the pre-T6 main), `replayAcceptance` 6/6, docs site 65/65, 66 mutations killed (each listed in its commit). Record: the board's
Done history entry tagged E1-T6.

## T7 — Deploy ✅ (done 2026-10-30 — PRs #28, #30, #31; `v0.1.0` deployed 2026-10-18 17:46Z, twelve days unattended, the archive end to end; started 2026-10-17 on `e1-t7-deploy`; its nod held 2026-10-17, Alex; the provider analysis + design session held 2026-10-17 → D34; re-scoped 2026-10-17 to one environment, production on IG demo, no Mac soak — Alex; the first production deploy waited for T15 — unblocked 2026-10-18 by its merge, PR #29; T6's gated demo smoke captures carried to the E1 close-out)

**Type** ops · **Branch** `e1-t7-deploy` (merged PR #28; with `e1-t7-x86-box` PR #30 and `e1-t7-rclone-current` PR #31 — all deleted 2026-10-30) · **Started** 2026-10-17 · **Blocked by** —

**Carried from E1-T6 (2026-10-17, at its merge — PR #27):** the DoD item **"staging produces the archive end-to-end"** (T6
proved the path in tests against real Postgres and an S3-protocol server; staging is this ticket's) — **now "production produces
the archive end-to-end"**, re-worded with the 2026-10-17 re-scope below. Notes for the build, from
T6: **pick the Linux DuckDB jar for the host's CPU** (the archive's Parquet writer loads a native library) — settled by D34 R7:
the `linux_arm64` jar for the CAX11 · **confirm R2 (D34 R3) verifies `x-amz-checksum-sha256` from AWS SDK 2.56** · **capture `application-allowance.json` and the login's
`timezoneOffset` at the gated demo smoke** (the wire README's open items — `ig-client/src/test/resources/wire/README.md`).

**Opened with a provider analysis and design session (Alex, 2026-10-16) — held 2026-10-17 → D34** (Alex: "I think I agree
with all"; record `docs/design/sessions/2026-10-17-the-deploy-provider-analysis.md`, `95d5490`). AWS, GCP, Cloudflare, Hetzner
and others compared; D24 R3's direction (a small VPS, Hetzner leading) made formal. The rulings the build works against:
- **R1 the box** (*amended 2026-10-18, D34: a **CPX22**, x86, since the cost-optimized line is unorderable*): Hetzner **CAX11** (ARM, 2 vCPU, 4 GB, 40 GB, €5.99/month); the x86 **CX23** the fallback if ARM stock is short;
  Ubuntu 24.04 LTS with unattended security upgrades. **R2 the region:** Nuremberg.
- **R3 the bucket:** Cloudflare **R2** for the archive (the bucket, endpoint and keys env config — E1-T6 nod (1), T6 is S3-protocol
  and provider-neutral). **R4 backups, two layers:** a nightly `pg_dump` to R2 keeping seven daily and four weekly copies, and
  Hetzner's daily whole-box backups.
- **R5 access:** SSH over **Tailscale**; no public inbound port — Hetzner's cloud firewall blocks all inbound. Outbound only: IG,
  R2, Grafana Cloud, healthchecks.io, the image registry, OS updates (Cloudflare Tunnel joins at E9-T4).
- **R6 shipping:** GitHub Actions builds the `linux/arm64` image on a release tag and pushes it to **GHCR**; a deploy script on the
  box pulls the tag and restarts the stack; a rollback re-runs it with the previous tag.
- **R7 the image:** a plain Dockerfile on the **Temurin 25 JRE** carrying the OpenTelemetry agent and the `linux_arm64` DuckDB jar.
- **R8 host metrics:** a weekly hand check from the runbook (disk, memory); Grafana Alloy waits for E9. **R9:** Grafana Cloud's
  stack in the **EU**.

The ops script still creates each service database's owner / app / read-only roles (E1-T6 nod (9)).

**Re-scoped 2026-10-17 (both Alex, at the session's start):** **one environment** — production on IG demo; staging is added when
a second environment earns its keep — superseding this plan's "staging + prod, promoted by release tag" (a release tag still
promotes, to the one environment); and **no Mac soak** — a week of local running stands as the soak — superseding the 2026-09-28
pre-cloud runway below.

**Prerequisite — the accounts Alex creates** (no secret reaches the repository, G1): Hetzner Cloud · Cloudflare R2 (a bucket and
an access key) · Grafana Cloud, EU stack (the OTLP endpoint and token) · healthchecks.io (one check) · Tailscale.

**Goal:** one environment — production on IG demo — promoted by release tag (was "staging + prod, promoted by release tag";
superseded 2026-10-17, Alex); runs unattended — and observable from its first day (D33).
**Pre-cloud runway (Alex, 2026-09-28) — superseded 2026-10-17 (Alex): no Mac soak.** It read: before any cloud deploy, the
deployable stack runs a multi-day soak on Alex's Mac — the confidence gate T3's single-day capture no longer carries.
**Approach:** a plain Dockerfile on the Temurin 25 JRE with the OTel agent and the `linux_arm64` DuckDB jar (D34 R7 — settles
the plan's "jib or buildpacks — pick in-ticket") + `docker compose`
(service + `postgres:16` + **Redis** — the command stream's home, in the stack from the first deploy
so E9-T8's nudge has somewhere to land (D32 (3), R6) — + nightly
`pg_dump` → R2, seven daily and four weekly kept, beside Hetzner's whole-box backups — D34 R4); one environment's databases
(separate DBs per env return with staging); secrets injected via env files on the box, never
committed; outbound-only network posture — no public inbound port, SSH over Tailscale (D34 R5); out: IG, R2, the OTLP export,
the ping, GHCR, OS updates. **Shipping (D34 R6):** the release workflow builds `linux/arm64` on a tag → GHCR; the deploy/rollback
script on the box.
**Operational telemetry (D33, R8) — this ticket wires the collector; E9-T7 wires `control-service`:**
structured JSON logs (for the collector, as ruled at the nod, 2026-10-17 — ruling (2) below: its log lines go through
`java.util.logging` so the agent exports them, plain text on the console); the OpenTelemetry Java agent attached to the collector's JVM in its container,
exporting metrics + logs over OTLP to Grafana Cloud's free tier, its EU stack (D34 R9; the account stood up here; the
endpoint + credentials in `.env`, G1; service name + instance as resource attributes). Domain truth
stays in the rows (D25) — this is exhaust, not reporting (D30 stands). **The dead-man ping (D33, R9):**
the heartbeat loop makes one outbound HTTPS GET per minute to a healthchecks.io check — the URL
carries a random secret and lives in `.env` (G1); no data leaves; a liveness signal for the deaths that
leave no row (`kill -9`, OOM, a reboot, a database down at the moment of death — the orderly ones
already write theirs). B15's judgment 1 rides with it (**narrowed 2026-10-17** — this ticket took the step order only, as `Heartbeat`; see "B15's judgment 1 — narrowed 2026-10-17" below): a testable `heartbeat()` on `CaptureAssembly`
taking the lock and the ping as ports, so the harness drives the heartbeat's checks and the ping
(proposed, settle in-ticket: a failed ping logs and never stops the collector — the check's silence is
the alarm, not the collector's — **settled at the nod, 2026-10-17: ruling (4) below**). Host: **settled by D34** — the Hetzner CAX11 in Nuremberg, ~€7.20/month against the ~£20/mo envelope (the build-plan §6
analysis — Lightsail $12 vs Hetzner ~€4 — an input; the plan's "decision recorded in-ticket" met by the 2026-10-17 session).
Host metrics: a weekly hand check (D34 R8).
**DoD anchor:** production produces E1-T6's archive end-to-end (carried from E1-T6); production runs 24/7 for 3 consecutive unattended days, each evening's hand check
clean — the heartbeat line, `capture_status` freshness, the day's `job_runs` rows, and the
healthchecks.io check green on the ping (D30: no digest until E9-T5 lands; D33).
**Runbook:** deploy, rollback (the deploy script re-run with the previous tag), the weekly host hand check (disk, memory — D34 R8), secrets rotation (the OTLP credentials and the ping URL
included), the evening check (heartbeat line · `capture_status` freshness · the day's `job_runs` rows ·
the healthchecks.io check · a glance at Grafana Cloud) and the `job_runs`-absence response (D30;
the digest and its absence alarm are E9-T5's).

**Started 2026-10-17** on `e1-t7-deploy`, cut from `main` at `0d4852d` the same day.

**Nod (Alex, 2026-10-17 — "I agree, proceed")** — the build's nod, held the day the ticket started, on the increments and
the five in-ticket rulings below.

**Increments:** ① the image + release workflow (a Temurin 25 Dockerfile; the `linux_arm64` DuckDB jar selected by a Gradle
property; the OpenTelemetry agent pinned and checksum-verified; `linux/arm64` pushed to GHCR on `v*` tags) · ② the production
compose + provisioning + the deploy/rollback script · ③ the nightly dump to R2 + the database roles · ④ telemetry + the ping in
the collector · ⑤ the runbook, then the real deploy.

**In-ticket rulings:**
1. **Database roles:** optional `TRADEBENCH_DB_MIGRATE_USER` / `TRADEBENCH_DB_MIGRATE_PASSWORD` — Flyway runs as the owner, the
   pool as the DML-only app role; unchanged when unset.
2. **Logs:** the collector's log lines go through `java.util.logging` so the OTel agent exports them; plain text on the console.
3. **The nightly dump:** a host systemd timer — `pg_dump` from the Postgres container, compressed, to R2 with rclone configured
   from env vars; retention: dailies older than 8 days and weeklies older than 29 days deleted.
4. **The ping:** one optional `TRADEBENCH_PING_URL` — absent: no ping, said at boot; a failed ping logs and never stops the
   collector.
5. **The agent:** the image attaches the OTel agent only when `OTEL_EXPORTER_OTLP_ENDPOINT` is set.

**B15's judgment 1 — narrowed 2026-10-17** (the T7 doctrine re-review, PASS-WITH-FINDINGS, finding F2: record the narrowing,
don't leave it implied). This ticket took the **step-order part** only: `Heartbeat` (`market-data-service/…/app/Heartbeat.java`,
a class of its own rather than a `heartbeat()` on `CaptureAssembly`) and `HeartbeatTest`, `480b22d` — one heartbeat's steps in
order, as ports (re-verify the single-instance lock, publish `capture_status`, ping the dead-man check, log the summary line), a
step the instance lacks skipped; two mutations killed (the order, the skips). **Not delivered — stays open on B15** (backlog),
none driven by a test yet: the thread-liveness backstops (the pump and supervisor `isAlive` exits stay in `Main`), the
lock-refused-to-exit path, and `Main`'s null wiring of the lock and the ping into `Heartbeat`.

**In review (2026-10-17) — PR #28** (https://github.com/amfshr/tradebench/pull/28), `e1-t7-deploy` → `main`, opened by Claude;
Alex merges. Commits: `f85074f` ① the image + release workflow · `64ea7b4` ②–④ the production stack, the box's setup,
deploy/rollback, the nightly dump, the database roles, the logs and the ping · `9982f90` ⑤ the runbook
(`docs/operations/runbook.md`) · `480b22d` the doctrine review's fixes · `0ad3c87` the re-review's fixes · `bc26e35` the roles
test's passwords made at run time · `250d163`, `4769ef7` board.
- **Doctrine review 2026-10-17: FAIL**, 12 findings, all fixed in `480b22d`. **Re-review the same day: PASS-WITH-FINDINGS**, no
  high — F1 and F3–F7 fixed in `0ad3c87`; F2 (B15's narrowed scope) recorded on the backlog and in the paragraph above.
- **Evidence:** 18 mutations killed (8 + 7 + 3); `./gradlew build` 464 tests; the new `deploy/test/deploy-test.sh` runs in CI;
  CI on the head: `build` and `web` pass.
- **GitGuardian fails** — a false positive: a generic-password hit on a synthetic Testcontainers role password in `64ea7b4`'s
  `DatabaseRolesTest`. The literal is removed in `bc26e35`, but the old commit stays flagged until Alex resolves the incident in
  the GitGuardian dashboard.
- **Not re-run:** the production-stack rehearsal, on the review fixes — local Docker hung.
- **Open:** the DoD's two items come after the merge, on the box — production produces the archive end-to-end, and three
  consecutive unattended days — so T7 stays 🔶 until they are met. From T6, still open: capture `application-allowance.json` and
  the login's `timezoneOffset` with the gated demo smoke, on the Mac; R2's `x-amz-checksum-sha256` check is the first day's
  check in the runbook §1 (step 10).
- **Next:** Alex resolves the GitGuardian incident, merges #28 and creates the accounts; then the first deploy, by the runbook §1.

**Merged (2026-10-18) — not done.** PR #28 merged by Alex — GitHub stamps 2026-10-18T13:24:23Z — merge `9da0961`; `CI` green on
the merged head. The branch `e1-t7-deploy` was deleted 2026-10-30, locally and on origin. The PR's GitGuardian check reads skipped on
the head `f7d7c90` at the merge; whether the dashboard incident is resolved is not verified here.
- **Stays 🔶:** the DoD — production produces the archive end-to-end, then three consecutive unattended days — is met only on the box.
- **Ruled (Alex, 2026-10-18): the first production deploy waits for T15**, the first live weekend's three findings — "will happily spend today fixing these issues before pushing to prod — that is my decision".
- **Next, after T15's merge:** Alex creates the accounts; the first release tag, `v0.1.0`; the first deploy, by the runbook §1.
  No Done history entry until the DoD is met.

**Unblocked (2026-10-18).** T15 merged — PR #29, merge `d69cdf1`. The next steps, by the runbook §1 (`docs/operations/runbook.md`):
1. Alex creates the accounts: Hetzner Cloud, the Cloudflare R2 bucket and its token, Grafana Cloud EU, healthchecks.io, Tailscale — plus a
   GitHub classic token with `read:packages` only, if the GHCR package stays private.
2. Provision the box.
3. Tag `v0.1.0` from `main`.
4. Stop the Mac collector.
5. Deploy.
6. The DoD on the box: the first archive end-to-end, then three consecutive unattended days, each evening's hand check clean.

**First production deploy (2026-10-18) — not done.** The runbook §1 steps 1–9 done; T7 stays 🔶. Nothing below names the IG
account, the box's address, the Grafana stack, the instance or any env-file URL (G1) — "the box" and "the instance".
- **The box:** a Hetzner CPX22 in Nuremberg (D34 as amended 2026-10-18), Ubuntu 24.04, provisioned by `deploy/provision.sh`;
  packages upgraded and rebooted; joined to Tailscale with SSH, key expiry disabled; the Hetzner firewall's SSH rule deleted —
  a probe of port 22 on the public address timed out, so no public inbound port remains (D34 R5).
- **The env files:** all three written on the box, mode 0600; the four Postgres passwords generated on the box with openssl.
- **The release:** `v0.1.0` tagged on `main` at `c8cad7a`, PR #30's merge (the x86 release — GitHub stamps 2026-10-18T17:13:44Z).
  The Release run (39150550002) published `ghcr.io/amfshr/tradebench-market-data:v0.1.0`, `linux/amd64`. The package is public:
  an anonymous manifest fetch returned HTTP 200, so the box needs no `read:packages` token.
- **The Mac collector** was already stopped before the deploy (step 7).
- **The deploy:** `deploy.sh v0.1.0` started 17:46Z. Flyway applied V1–V6 as the owner role (ruling (1)). The log read
  "capturing … (migrated; advisory lock held)", "daily job: heal, then archive to bucket …" and "dead-man ping on"; the stream
  reached `CONNECTED:WS-STREAMING`; heartbeats followed each minute with `dropped=0 sinkFailures=0`. The market was closed and no
  `watchdog_stale` resubscribe appeared — the T15 fix (D35) holding live. healthchecks.io's collector check went green; Grafana
  Cloud received the log lines, labelled `deployment_environment=production`.
- **The nightly dump, proven by hand (step 9):** the 17:56Z run uploaded the daily and the weekly copy, 39,275 bytes each; each
  upload was refused once with R2 `501 NotImplemented` and succeeded on rclone's retry — Ubuntu's rclone was v1.60.1. After the
  current rclone was installed from rclone.org, the 17:59Z run was clean. **PR #31** (`e1-t7-rclone-current`, opened 2026-10-18)
  makes provisioning install it that way — ✅ merged by Alex 2026-10-18T18:58:05Z, merge `bfa2da4`.
- **Open:** step 10, tomorrow (2026-10-19) — the first archive: its `job_runs` `archive` row `succeeded` and its Parquet files in
  R2 (R2's `x-amz-checksum-sha256` check, carried from T6) · then the DoD's three consecutive unattended days, each evening's hand
  check clean — the soak started 2026-10-18 17:46Z. From T6, still open: the gated demo smoke's captures
  (`application-allowance.json`, the login's `timezoneOffset`), on the Mac. Found at the deploy: the `stream connected` log line
  prints the IG account id — backlog **B21**. No Done history entry until the DoD is met.

**Done (2026-10-30).** The DoD is met: production produced E1-T6's archive end to end, and has run unattended for twelve days —
well past the three. Evidence as of 2026-10-30 ~20:12Z, observed by Claude through Grafana and the Cloudflare API; the database
rows by Alex's queries on the box, 2026-10-25. Nothing below names the IG account, the box's address, the Grafana stack or any
env value (G1).
- **Unattended since the 2026-10-18 17:46Z deploy of `v0.1.0`.** One process start in the whole span, with no exit and no lock
  loss. A heartbeat every minute, 1,439–1,440 a day. healthchecks.io pinged 10,075 times in the first week, all HTTP 200. No
  warning or error log line. ~1.62 million ticks and ~14,200 bars, with `dropped=0 sinkFailures=0`.
- **The belt.** Server-side reconnects, each recovered in under a second. Twice (2026-10-21 10:20Z and 2026-10-27) IG refused an
  expired session ("User/password check failed"); the belt treated it as a dead connection and logged in afresh within a
  second. The overnight resubscribes on a thin market are noise — backlog **B24**.
- **The archive, end to end.** R2 holds a ticks + bars Parquet pair for every trading day (2026-10-18..23 seen on 2026-10-25),
  each written ~00:11–00:15Z the next night. `job_runs`: 14 heal + 14 archive rows, all `succeeded` (2026-10-25). The 54
  `bar_gaps` rows are all `tickless_at_source`, IG confirming no candle (`pointsSpent` 0 on every heal run) — the pre-box
  weekend, and genuinely untraded minutes overnight and 21:00–22:00Z.
- **The nightly dump** runs at 02:30Z every night into R2's daily and weekly prefixes.
- **The runtime.** Heap after GC flat at ~32 MB of a 519 MB limit; CPU 0.13% mean; GC pauses 3.4 ms mean; the DB pool never
  waited.
- **From T6.** R2's `x-amz-checksum-sha256` check is met by the archive uploads succeeding. **Still open, unchanged:** the gated
  demo smoke's captures (`application-allowance.json`, the login's `timezoneOffset`), on the Mac — carried onto the E1
  close-out list as a known residual, not a T7 blocker.
- **The PRs:** #28 (the build, merge `9da0961`) · #30 (the x86 release, merge `c8cad7a`, tagged `v0.1.0`) · #31 (provisioning's
  current rclone, merge `bfa2da4`). The branches were deleted 2026-10-30, locally and on origin. The Done history entry tagged E1-T7.

## T8 — Acceptance: shadow-diff week ✅ (done 2026-10-30 — the report `docs/operations/2026-10-30-shadow-diff-week.md`; Alex's ruling D36)

**Type** test · **Branch** — · **Started** 2026-10-30 · **Blocked by** —

**Goal:** the trust gate. Both systems (this service in the cloud, the Python appliance on
the Air) capture the same DAX sessions for a full week.
**Diff:** tick coverage, 1m bars row-by-row, and own-aggregated 10m vs the prototype's
(the oracle pattern — the strongest argument for capture-first: the oracle already runs).
**Output:** the diff report with **every delta explained** (not just counted), then Alex's
ruling on making Tradebench the primary capture — recorded in `docs/decisions.md`.
**Note:** deltas are expected (clock edges, reconnect windows); the bar is *explained*, not
*zero*.
**Plan (2026-10-25):** Tradebench's side read from the week's R2 Parquet (no access to the box's database needed), the prototype's from its local Postgres on the Mac. Expected deltas: the Mac's sleep (the prototype is down while the host is suspended — E1-T15 finding 2), the nightly thin minutes both should agree on, reconnect windows. Also note the shared IG key: the prototype draws the historical allowance the collector's heal relies on (D16).

### Done (2026-10-30)

- **Run** 2026-10-30 over nine trading days, 2026-10-19..23 and 26..29; Tradebench's side from the R2 Parquet, the
  prototype's from its local Postgres (market data only, G1). The figures and every delta's explanation: the report,
  `docs/operations/2026-10-30-shadow-diff-week.md`.
- **Ticks:** 645,871 of the prototype's 645,877 held — the 6 missing are 2 in Tradebench's one 644 ms session rebuild
  (2026-10-21 10:20Z) and 4 MERGE-collapsed updates; plus 375,172 the prototype lacks (373,096 in its 89 silences over three
  minutes, 2,058 in 73 shorter ones, 18 single ticks). The silences are the Mac asleep — 33 of the 34 the power log covers
  at least 90% sleep — bar one: the prototype's own silent stall on 2026-10-27, 07:21–13:04Z, 2 h 36 min of it with the Mac
  awake.
- **1m bars:** every streamed bar identical; the 159 that differ are all prototype REST backfills. **10m bars:** 662 of 683
  identical; all 21 that differ contain one of those backfilled minutes.
- **The ruling:** D36, Accepted 2026-10-30 (Alex) — Tradebench is the primary capture; the prototype retired. Retired the same
  evening: its 8 launchd jobs unloaded and their plists moved out of `~/Library/LaunchAgents` into the data folder; both
  containers stopped with restart off; its database volume kept until Alex deletes it.
- **The archive inspection** (the close-out menu's step 2), the same day: the Parquet integrity checks clean — 0 duplicate
  ticks, 0 crossed prices, 0 bad OHLC, 0 off-day ticks; the busiest hour, 08:00–09:00 UK, ~12,000–13,500 ticks every
  weekday; coverage solid in every hour, the one daily dip the market's own pause; the archive matching the heartbeat's
  counts to within a few dozen ticks.

## T9 — Sink blip resilience: hold-and-retry for the capture sink ✅ (PR #13, 2026-10-05 — complete)

**Type** build · **Branch** `e1-t9-sink-hold-and-retry` · **Started** 2026-10-04 · **Blocked by** —

**Goal:** a Postgres blip during a tick/bar write costs *nothing* the queues were already holding —
the sink holds the data, reconnects, retries, and says so loudly; it stops (and the process exits 1
at once) only on a failure the taxonomy calls terminal — never on a time budget (ruled 2026-10-04,
D28). Refines the fail-closed contract, never removes it (P8 data
collected forever · P9 fail closed, fail loud · CLAUDE.md: the DB is downstream of decisions, never
upstream).

**Problem — as it stood before this ticket (the 2026-10-03 step-6 doctrine-review discussion; Field
Manual ch. 10, then headed "When the database fails — the pending decision"):** a failed tick/bar write (`PersistenceException`
from `PostgresStore`, which holds one dedicated connection + its prepared statements for its
lifetime) stops the pump; `Main`'s heartbeat notices within ≤60s (`Main.HEARTBEAT`) and
`System.exit(1)`s; the outer loop restarts the job. Fail-closed, but crude: a five-second blip costs
~1–2 min of ticks (never healable — IG does not re-serve ticks) plus a bar gap (healed later by T6
from IG REST) — while the data sat safely in memory: bars stay queued (ack-after-apply, ch. 4) and
the tick queue holds `Buffers.DEFAULT_TICK_CAPACITY` = 100 000 ticks (ch. 10's estimate: ~18 h of
DAX at normal rate). Tier-2 observability writes already self-heal — pooled connection per write,
best-effort-but-loud (ruled 2026-10-03: slice C step 3 for the pump, the step-6 review's F1 for the
belt; both recorded in ch. 10, "The rulings behind it").

**Approach (the ticket's scope):**
1. **Hold the data.** Bars remain queued (already true — ack-after-apply). The pending tick batch
   (≤ `PostgresStore.TICK_BATCH_LIMIT` = 500 ticks `addBatch`'d into the `PreparedStatement`) is
   retained by the store across a reconnect — today it is lost with the dead statement.
2. **Reconnect.** `PostgresStore` re-acquires its connection from the Hikari pool (which hands back
   a healthy connection once Postgres is up) and re-prepares its statements; the pump then retries
   with backoff.
3. **Loud.** A sink-failure counter surfaced in the heartbeat line (like `obsFailures=` /
   `eventWriteFailures=`), plus a `SINK_FAILURE` / `DB_ERROR` service event once the DB is writable
   again (both already in the D25 `EventType` catalogue). The dead-man (box-down) alarm — stale
   `capture_status`, slice C step 4 — fires meanwhile, correctly.
4. **Bounded by the queues, not a clock** (ruled 2026-10-04 — D28 (1)): no retry budget. The hold
   is bounded by what the queues can hold (bars unbounded; ticks shed-oldest at 100 000 ≈ 18 h) and
   the moment shedding starts is announced; a terminal failure stops the pump and exits 1 at once.
   The 10-min default stays on record with its cost: a restart loses what is held and fixes nothing.
5. **Pump death → immediate exit.** Not today's up-to-60s heartbeat latency: an uncaught-exception
   path or a fatal callback from the pump to `Main`.
6. **Tests to doctrine (G5).** A failing sink write against a recovering fake DB → no data lost,
   the retry succeeds, the counter is incremented, the event is written on recovery; boundaries
   exact (the 5s floor, the ladder, the 500th write); failure-mode tests on the terminal,
   stop-mid-hold and still-down paths; every behavioural test mutation-verified. `PumpTest.sinkFailureStopsThePumpKeepsTheBarAndKeepsTheCause` is the current
   fail-closed contract this ticket refines, not removes.

**Not in scope:** the Tier-2 best-effort policy; the belt; the schema.

**Sequencing:** T5 slice C merged (PR #12, 2026-10-04) — unblocked.
**Sequence vs T6 (the EOD heal): ruled 2026-10-04 (Alex) — T9 first.** It is small and fully in hand
and protects live capture now; T6 leans on pacer discovery and the unrun demo smoke (T5 residual 1).

**In-ticket decisions — ruled 2026-10-04 (Alex, the design nod; logged as D28):** (1) **no time
budget** — the queues bound the hold and shedding is announced (the 10-min default is on record with
its cost: a restart loses what is held and fixes nothing); (2) the **blip taxonomy** — SQLSTATE 08 /
57 / 53 / 40 + the pool timeout retry, all else terminal at once; (3) **backoff** = the belt's
`BackoffPolicy` with the playbook tuning; (4) **recording** — one `SINK_FAILURE` on recovery, nothing
attempted while down, `sinkFailures=` on the heartbeat; (5) **immediate exit** via `onDeath` (never on
a stop); (6) **pool `connectionTimeout` 5s**, no dedicated Tier-2 pool.
**Increments — all merged in PR #13 (Alex, 2026-10-05, merge commit `64bb872`):** A store side
(`5e0b7aa`: `PersistenceException.retryable`, `CaptureStore.recover`, `PostgresStore` holds its batch;
9 tests, 8 mutations) · B the pump (`bf78387`: hold / backoff / recover / `SINK_FAILURE` / `onDeath`;
6 scenarios, 9 mutations) · C composition + docs (`a7773f3`: heartbeat `sinkFailures=`,
`Database.CONNECTION_TIMEOUT` 5s pinned; ch. 4, 5, 10 + foundations ch. 2; D28; 1 mutation) · the
ticket-level doctrine review (`215ad09`: pass-with-findings F1–F8, all fixed on-branch — **F1 a real
defect**: pgjdbc drops its batch on a failed `executeBatch`, so a retry on the same statement would have
acknowledged nothing; the store now refuses every write/flush until `recover()` succeeds; the terminal,
idle-flush and tick-write paths pinned; `DB_ERROR` written before a terminal exit; 8 mutations). 26
mutations in all, every restore identical (the PR body carries the per-test table). Tests at merge:
market-data-service 164 · ig-client 92 · docs site 63 · 0 failures.

**Cross-references:** P8 · P9 · CLAUDE.md "the DB is downstream of decisions" · Field Manual ch. 10
(`docs/field-manual/market-data-service/10-the-failure-playbook.md`, "When the database fails" — the
Tier-1 row — now the landed policy — and the former "the pending decision", which this ticket closed) · ch. 4 (the pump, ack-after-apply)
· ch. 5 (the capture store) · D25 (`EventType.SINK_FAILURE` / `DB_ERROR`) · the 2026-10-03 slice C
step-3 pump ruling (observability best-effort-but-loud, sink fail-closed — ch. 10, "The rulings
behind it").

**Refined by E1-T10 (the PR #14 review, 2026-10-05):** findings **6** (`recover()` makes a round trip — the held
batch executes inside recovery, so "recovered" means a write landed — and carries attempt/since across consecutive
episodes; today a database that accepts connections but rejects writes "recovers" every 5s and the ladder never
climbs), **7** (JDBC `socketTimeout` 30s + `tcpKeepAlive` on the pool and `dedicatedConnection()` — D29 (2); a
half-open connection otherwise parks `executeBatch` forever with no `PersistenceException` for the hold to see)
and **20** (the shutdown tail drains everything, makes one `recover()` attempt if the sink is broken at stop, logs
`pendingWrites()` unconditionally) refine this ticket's hold. They landed on T10 slice B, as scenarios on the E1-T11
harness (its eighth and ninth scenarios, plus its container-pause scenario for the socket timeout) — PR #19, merged 2026-10-10.

**DoD anchor (amended 2026-10-04 to D28) — met 2026-10-05 (the tests at merge + the outage drill below):** any outage while the tick queue is not shedding loses zero
bars and zero ticks; the heartbeat shows the failure count; a `SINK_FAILURE` event records the episode
on recovery (a `DB_ERROR` the terminal exit); a terminal failure stops the pump and the process exits
1 immediately; all behavioural tests mutation-verified; ch. 10's Tier-1 row updated from "today: stop
and restart" to the landed policy.

**Added 2026-10-03 (step-4 doctrine review, F3):** the observability pool (`Database`: Hikari, max 4,
default 30s `connectionTimeout`) is shared by the belt's event writes and the heartbeat's
`capture_status` upserts, so a Postgres outage can hold the sweep thread ~30s per event and the
heartbeat ~30s per market — delaying the dead-pump notice past the ≤60s promise. Decide here: a
short `connectionTimeout` for observability writes, or a dedicated small pool (config — Alex).
**Ruled 2026-10-04 (D28 (6)):** a 5s `connectionTimeout` on the shared pool
(`Database.CONNECTION_TIMEOUT`, pinned); no dedicated pool.

**Proven in anger — the outage drill (2026-10-05; Alex at the keyboard, Claude verifying the DB).** The
DoD's "zero bars and zero ticks" claim exercised against the real stack during live DAX capture: the local
Postgres stopped, a 152-second sink outage held and drained. Written so it can be repeated.

*Gate:* the drill only proves anything **while the market is ticking** — confirm `ticks=` rising across two
heartbeats before stopping the database; a flat `ticks=` proves nothing either way.

*Setup:* the local Postgres is compose service `postgres` (`compose.yaml`: container `tradebench-postgres`,
host port 5435, db `market_data`, user from `.env`'s `TRADEBENCH_DB_USER`); capture runs via
`scripts/run-capture.sh`, which sources `.env` (`TRADEBENCH_SINK=db`).

*Routine (UTC):*
1. `docker compose up -d postgres`
2. `scripts/run-capture.sh` — this run: capture began 16:31:00Z; Flyway applied V2 on this start.
3. Wait for two heartbeats with `ticks=` rising (the gate).
4. `docker stop tradebench-postgres`
5. `sleep 90` — the pump notices recovery only at its next scheduled attempt, so the outage it measures
   runs longer than the database's actual downtime (152s here).
6. `docker start tradebench-postgres`
7. Read the log: the `sink unavailable — holding` line, the `sink retry n in …` ladder, `sink recovered
   after …`, and the heartbeats around them.
8. Verify with psql — `docker exec -it tradebench-postgres psql -U tradebench -d market_data` — the five
   queries below.

*Pre-drill scar (recorded so it is not re-learned):* Flyway refused to start — **checksum mismatch on
V1**: the 2026-09-28 date sweep had edited a comment in `V1__baseline.sql` after the dev database had
already run it. Fixed by the `flyway repair` equivalent — `UPDATE flyway_schema_history SET checksum =
<resolved> WHERE version = '1'` — after which V2 applied normally. Lesson: **an applied migration is
immutable, comments included.**

*Log (trimmed, UTC):*

```
16:34:01 ticks=295 bars=3 written=298 dropped=0 … sinkFailures=0 … statusFailures=0
16:34:26 sink unavailable — holding 0 queued writes: PersistenceException: tick batch flush failed
16:34:26 sink retry 1 in 5s
16:34:36 sink still unavailable after attempt 1: … sink recovery failed — still unavailable
16:34:46 sink still unavailable after attempt 2 … retry 3 in 5s
16:34:56 sink still unavailable after attempt 3 … retry 4 in 11s
16:35:06 ticks=397 bars=4 written=333 … sinkFailures=1 … statusFailures=1
16:35:12 sink still unavailable after attempt 4 … retry 5 in 13s
16:35:31 sink still unavailable after attempt 5 … retry 6 in 43s
16:36:11 ticks=525 bars=5 written=333 … sinkFailures=1 … statusFailures=2
16:36:20 sink still unavailable after attempt 6 … retry 7 in 39s
16:36:59 sink recovered after 152s and 7 attempt(s); 303 queued writes to drain
16:37:11 ticks=653 bars=6 written=659 … sinkFailures=1 … statusFailures=2
16:40:11 ticks=932 bars=9 written=940 … sinkFailures=1 … statusFailures=2
```

*Reading the log:* the failure fired on the **idle-flush path** (the review's F3 case); each retry took
~5s longer than its wait — the pool's 5s `connectionTimeout` (D28 (6)) failing fast inside `recover()`;
the waits 5 / 5 / 5 / 11 / 13 / 43 / 39s show the floor, the jittered doubling and the 60s cap of the belt's
`BackoffPolicy` (D28 (3)); `written=` froze at 333 while `ticks=` kept rising — **held, not lost**;
heartbeats slipped ~5s during the outage (the Tier-2 `capture_status` upsert timing out — the documented
worst case; `statusFailures=` 0 → 1 → 2 on the two in-outage heartbeats); recovery drained 303 queued
writes and `written=` (659) matched `ticks=` + `bars=` (653 + 6) on the next heartbeat.

*Verification (psql — the five queries; replace `<drill start>` with the capture start, here
`2026-10-05 16:31:00Z`):*

```sql
select event_time_utc, event_type, severity, detail from service_events where upper(event_type) in ('SINK_FAILURE','DB_ERROR') order by event_time_utc desc limit 5;
select start_utc, start_utc - lag(start_utc) over (order by start_utc) as step from bars_1m b join instruments i on i.id = b.instrument_id where i.epic = 'IX.D.DAX.DAILY.IP' and start_utc >= '<drill start>' order by start_utc;
select gap_from_utc, gap_to_utc, missing_minutes, detected_at_utc from bar_gaps order by detected_at_utc desc limit 5;
select date_trunc('minute', ts_utc) as minute, count(*) from ticks where ts_utc >= '<drill start>' group by 1 order by 1;
select instance, updated_at_utc, stream_state, db_pending, ticks_total, dropped_ticks from capture_status;
```

Results, this run:
1. **Events:** one `sink_failure` row at 16:34:26.59Z — detail `attempts` 7, `outageMs` 152678,
   `ticksShed` 0, `queuedAtRecovery` 303, `cause` = the batch's `BatchUpdateException … FATAL: terminating
   connection due to administrator command` (SQLSTATE 57P01 — class 57, retryable per D28 (2)); **no
   `db_error` row.**
2. **Bars:** `bars_1m` 16:31 → 16:40 present with every `start_utc - lag(start_utc)` step = `00:01:00`,
   including 16:34 / 16:35 / 16:36 — the outage minutes.
3. **Gaps:** `bar_gaps` — 0 rows.
4. **Ticks per minute** 16:31–16:41: 86, 97, 107, 98, 126, 117, 108, 80, 86, 92, 101 — the outage minutes
   (16:34 / 16:35 / 16:36 = 98 / 126 / 117) in line with their neighbours; 302 ticks inside
   16:34:26Z–16:36:59Z, the earliest (16:34:26.337) being the failed batch's own first entry — **the held
   batch landed.**
5. **Status:** `capture_status` fresh at 16:41:11Z — `connected_streaming`, `db_pending` 0,
   `dropped_ticks` 0, `ticks_total` 1020.

**Verdict:** zero bars and zero ticks lost across a 152-second outage — the DoD's central claim, met on the
real stack. `written=` lagging `ticks=` + `bars=` by one on two later heartbeats is a snapshot artefact (a
tick sitting in the queue at the instant the line is printed), not a loss.

## T10 — Resilience belt hardening: the PR #14 review ✅ (ticketed 2026-10-05; started 2026-10-08; done 2026-10-10 — A1 PR #15, merged 2026-10-08; A2 PR #17, merged 2026-10-09; B PR #19, merged 2026-10-10; C PR #20, merged 2026-10-10 — every finding of the PR #14 review resolved)

**Type** build · **Branch** `e1-t10-c-loudness-reuse-docs` (slice C, from main `897fb99`, merged PR #20; A1 merged from `e1-t10-belt-hardening`, PR #15; A2 merged from `e1-t10-a2-detectors-verdicts`, PR #17; B merged from `e1-t10-b-sink-and-database-edge`, PR #19) · **Started** 2026-10-08 · **Blocked by** —

**Goal:** the belt's 32 review findings fixed or answered, each fix carrying the test that would have caught
it — so chapter 10's promises hold on the code, not only in prose.

**Source of truth per finding:** `.claude/reviews/2026-10-05-pr14-resilience-belt.md` — the 2026-10-05
`/code-review ultra` run over the whole belt (E1-T5 slices A–C + E1-T9) as **PR #14**, a review-only PR (base
pinned at `ee35f9b`, head = main; 103 files, +7492/−599; closed unmerged, branches deleted). 32 verified, ranked
findings: two high (#1, #2), eight medium (#3–#10), 22 low (#11–#32); every verdict CONFIRMED except #15
(PLAUSIBLE — it rests on the Lightstreamer SDK's documented throw-on-inactive contract). This plan cites finding
numbers and does not restate the file. **Addendum (2026-10-08):** finding **#33** — one stray per-market resubscribe
the sweep before the session verdict — found by E1-T11's replay of the 2026-08-04 scar and recorded in the review
file's addendum (§33, rewritten the same day to the observed behaviour with a correction note per G8, after T11's
doctrine review proved the first account — "the session verdict never fired; rebuild at T+450" — wrong); **low**
(first recorded as medium); triaged to slice A2 (below). Its one policy call is made: **ruled 2026-10-08 (Alex) — fix in
A2, mechanically, the one-sweep hold; no separate decision entry** (the fix shape and the chapter-10 clause are in the
A2 bullet).

**Policy the fixes stand on — D29 (Alex, 2026-10-05), nothing beyond it:** (1) the watchdog's CLOSED/SUSPEND
stand-down is bounded — the remembered flag is cleared on every rebuild/resubscribe, and a market stood down
for more than 12 hours gets one teaching resubscribe per 12 hours (finding 3); (2) JDBC `socketTimeout` 30s +
`tcpKeepAlive` on the pool and the lock's dedicated connection (finding 7); (3) Tier-2 event writes leave the
sweep thread via a bounded queue drained by one writer thread, drops counted in `eventWriteFailures`
(finding 12); (4) the `closing()`/`GRACEFUL_CLOSE` hush is deleted — the generation gate is the §3.6 hush
(finding 29).

**Slices (Alex's sequencing, 2026-10-08, standing: A1 first with targeted tests — ✅ PR #15 → E1-T11 the harness — ✅ PR #16,
merged 2026-10-08 → A2 as scenarios on it — ✅ PR #17, merged 2026-10-09 → B as scenarios — ✅ PR #19, merged 2026-10-10 → C,
the last slice, one PR — ✅ PR #20, merged 2026-10-10; T10 complete → E1-T12 replay acceptance — ✅ PR #23, merged 2026-10-11 → the belt's single cloud re-review, both its gates met — ✅ run 2026-10-11, PASS-WITH-FINDINGS
(the close-out ruling, below) → E1-T13 the re-review's fixes (✅ PR #25, merged 2026-10-11; T13 §) → E1-T6 — next):**

- **A1 — the two highs, targeted tests, first.** **#1** a quarantined market's twin-leg rejection re-admits it:
  gate `SubscriptionError`s for epics in `quarantinedMarkets` in `Supervisor.sweep()`;
  `IgStreamControl.resubscribe` refuses quarantined epics; exposing test `failToTheStrikeCeiling` with four
  errors instead of exactly three. **#2** a bare `DISCONNECTED` or `onServerError` on the live generation
  triggers no rebuild when the markets' last flag reads CLOSED: treat both as a rebuild trigger; test — a bare
  `DISCONNECTED` with CLOSED flags → a rebuild. May ship on its own PR if Alex wants the highs on main quickly.
  **Landed: PR #15, merged 2026-10-08 (`92c0181`)** — 7 scenarios, 9 mutations; the slice review's F1 made the
  terminal trigger a latch asked every sweep (an edge-triggered rebuild paced out inside the 5s floor would have
  stalled the ladder until the budget) and `onServerError` a death too (the nod's "both" restored); F5 (a stray
  `onSubscribeStarted` on a quarantined epic) recorded, not fixed — the witness loop already excludes
  quarantined epics, no observable effect; revisit at A2 #14.
- **A2 — detectors and verdicts, as E1-T11 scenarios.** **#5** the watchdog stands down while the escalator
  holds a substate / the connection is not streaming (no rebuild before the 300s patience); **#18** clear the
  escalator's substate on rebuild so an IG outage ends by the ten-minute budget, not the ceiling; **#4** a `Wait`
  verdict is re-judged when the witness confirms or its window lapses; **#8** strikes once per (epic, attempt) —
  carry the leg `Kind` on `onSubscriptionError`; **#14** `witness.onSubscribeStarted` before a watchdog
  resubscribe; **#13** `giveUp()` short-circuits the rest of the sweep and is idempotent; **#11** observations
  stamped with the connection generation (or the queue drained-and-discarded after `stream.rebuild()`); **#19**
  a `RuntimeException` escaping `sweep()` records `FEED_DEAD{reason: fatal, cause}` and calls `onExhausted`;
  **#21** `rebuilding()` takes the `SubscriptionError`'s own clock stamps; **#3** the bounded CLOSED stand-down
  (D29 (1)); **#29** delete the hush (D29 (4)); **#33** one stray per-market resubscribe the sweep before the session
  verdict — the session verdict ("≥2 markets stale together → rebuild at once") does fire at the second market's 90s
  mark, but staleness is purely time-based and the scar's two feeds died 584ms apart, so at the sweep 90s after DAX's
  last tick only DAX is stale and gets market surgery (the pair dropped and re-asked, a misleading
  `WATCHDOG_STALE{resubscribe}` row); one sweep later both are stale and the session is rebuilt as promised. Low.
  **Ruled 2026-10-08 (Alex): fix in A2, mechanically — the one-sweep hold; no separate decision entry.** The fix: when a
  market crosses its tick-silent threshold and another market is within one sweep of crossing too, the per-market
  remedy waits that one sweep so both are judged together and the session verdict is rendered without the stray
  resubscribe. Chapter 10's row ("≥2 markets stale together → rebuild at once") gains a clause defining "together" as
  within one sweep of each other. `theScarsTwoDeadMarketsEarnOneSessionVerdictAtNinetySeconds` is the exposing test.
  **Also in A2, ruled 2026-10-08 (Alex) after T11's close-out:** **T5 residual 3's rebuild half** — the host wakes with the
  Lightstreamer client stuck in `DISCONNECTED:WILL-RETRY` and the escalator rebuilds 120s after the wake, measured in
  awake time — as a new scenario: the dead-socket scenario (`aDeadSocketIsTheEscalatorsToRebuildAtOneHundredAndTwentySeconds`,
  #5) with a 16-minute host suspend in front of the hang, as ruled (the rebaseline half closed at T11; T11's DoD wording
  stays) — built the hang then the suspend, reordered at A2's doctrine review (finding 1) so the scenario discriminates
  awake from wall time: a recorded deviation from the ruling's ordering, with the reason (T5 § residual 3).
  **Housekeeping — server-first language:** the service is designed for and deployed on a server; the laptop problems
  of the past were problems of running a server on a laptop and are not baked into the program or its language. The
  mechanism stays wherever it adds coverage and resilience — the wall/monotonic clock-divergence discriminator, the
  `hostSlept` annotation, `Tuning.hostSleepSkew`, the `HostSleep` fixture event — but scenarios, test names, code
  comments and docs frame it as a **suspended host** (a paused or live-migrated VM, a hibernated instance, a frozen
  process), never a laptop lid. In A2 (code, rides the slice's PR): rename `aLidCloseIsAnnotatedNotTreatedAsAnOutage` to a
  host-suspend name and purge the lid/laptop framing from `BeltScenariosTest`, `Event.HostSleep`'s javadoc,
  `ReconnectClassifier`'s javadoc, `ReconnectClassifierTest` and `StalenessWatchdogTest`. Field Manual chapters 07, 08
  and 10 reworded 2026-10-08 direct to main (docs-only, the build session). On this plan and the board, "lid close"
  describing our scenario reads "host suspend"; the prototype's captured `host_slept` outages keep the fact with "the
  prototype ran on a laptop" (T12 §). **Started 2026-10-09, merged 2026-10-09 — PR #17; the record in "A2 — merged", below.**
- **B — the sink and the database edge.** **#6** `recover()` makes a round trip — executes the held batch inside
  recovery, so "recovered" means a write landed — and carries attempt/since across consecutive episodes; **#7**
  `socketTimeout` 30s + `tcpKeepAlive` (D29 (2)) on the pool and `dedicatedConnection()`, with a Testcontainers
  pause test; **#20** the shutdown tail drains everything (`while (drainOnce() > 0)`), makes one `recover()`
  attempt if the sink is broken at stop, and logs `pendingWrites()` unconditionally; **#15/#16** per-leg handle
  tracking — forget each leg as its own unsubscribe succeeds, subscribe a new pair into locals and roll back the
  first leg if the second throws, give `FakeStreamTransport` per-handle state (#15 is PLAUSIBLE — it rests on
  the SDK's throw-on-inactive contract); **#17** `connect()` publishes `stream` only after subscribing and
  `start()` catches `RuntimeException` like `rebuild()`; **#30** `@Nullable` on `PostgresStore.brokenBy`;
  **#24** the shutdown hook registered before `control.start()` and chapter 10's join-fence sentence corrected;
  **#12** Tier-2 writes via the bounded queue + writer (D29 (3)). **Started 2026-10-09, merged 2026-10-10 — PR #19; the
  record in "B — merged", below.**
- **C — loudness, reuse, docs.** **#9** a log consumer for the Supervisor (lines on Retry,
  `SUBSCRIPTION_REJECTED`, `MARKET_QUARANTINED`, `IG_API_ERROR`); **#10** shared JDBC helpers (`InstrumentIds`
  + a `Jdbc` holder) instead of the copies in `PostgresObservabilityStore`; **#22** `HealthProbe.publish()` one
  connection/batch per heartbeat, or short-circuit after the first pool-timeout failure — supersedes the
  heartbeat fail-fast note backlog B1 captured 2026-10-05 from the T9 drill (folded here; B1 keeps a pointer);
  **#26** a `CountingEventLog` decorator replacing the six copied best-effort blocks (PacerDiscovery's copy has
  no counter today); **#27** one `FakeClock` and one `RecordingEventLog` test util — a prerequisite shared with
  E1-T11, done in whichever lands first; **#28** `FlakySink` holds a failed tick as the real store does,
  asserting `tick@10, tick@11`; **#31** `StreamEvents.onMalformed(epic, item)` so `Buffers.epicOf` and its tests
  go (closes the slice C step-4 review's `epicOf` follow-up — `41969a7`); **#32** `.gitignore` un-ignores
  `**/src/**/build|out|tmp/`; **#25** the three field-manual links broken by D26 (`components/ig-client.md:26`,
  `core.md:15`, `:28`). **Started 2026-10-10, merged 2026-10-10 — PR #20; the record in "C — merged", below.**
- **#23** (no combined-detector test) *is* the harness — **E1-T11**.

**A2 — merged (PR #17, 2026-10-09).** **Started 2026-10-09** on `e1-t10-a2-detectors-verdicts` (branched from main at `c2d46e8`); design nod
posted and accepted by Alex 2026-10-09 ("I accept your recommendations"). **Four increments, one PR for the slice:** **1 the
watchdog** (#5, #33, #3) · **2 the witness** (#8, #4, #14) · **3 the session** (#18, #11, #13, #19, #21, #29) · **4
housekeeping** (the host-suspend-then-stuck scenario — T5 residual 3's rebuild half; the ruling-3 rename of
`aLidCloseIsAnnotatedNotTreatedAsAnOutage` and the lid/laptop comment purge; chapter 10's known-deviations note removed and
its "together" clause added). **In-ticket decisions accepted at the nod:** `StreamControl.rebuild()` returns an outcome
(CONNECTED / FAILED / FATAL) — a failed connect is re-asked next sweep and only connected rebuilds count toward the ceiling
(#18); observations carry the connection generation and are applied only when current (#11); the teaching resubscribe
reuses the watchdog's resubscribe remedy with a new signal `STAND_DOWN_TEACHING`, recorded as `WATCHDOG_STALE`, the twelve
hours as `Tuning.standDownTeach` (#3); the one-sweep hold window is the sweep interval passed to the watchdog, not a
tunable (#33); the leg kind rides on the rejection (#8); `Supervisor.die(cause)` mirrors the pump's (#19).
**Increment 1 — the watchdog, `92d73f3` (2026-10-09)** (`StalenessWatchdog`, `Supervisor`, `Tuning`, their
tests, and `BeltScenariosTest`): `StalenessWatchdog` renders no verdict while the connection is not streaming and starts
every stopwatch afresh on resume (`onConnection`); the one-sweep hold (`anotherWithinASweep`); the bounded stand-down —
`onDealFlag` now stamps when a closing flag began, `clearDealFlag` forgets it on a re-ask, and a market closed for
`standDownTeach` (12h, D29 (1)) gets one `RESUBSCRIBE` with signal `STAND_DOWN_TEACHING` per period, its silence counted
from the fresh subscription. `Supervisor` feeds a remembered flag only when a tick newer than the market's last re-ask
carries it (`reasking` on retry, watchdog resubscribe and rebuild) and tells the watchdog the connection's state. Four
scenarios switched on: `tryingRecoveryIsGivenItsThreeHundredSecondsBeforeAnyRebuild` and
`aDeadSocketIsTheEscalatorsToRebuildAtOneHundredAndTwentySeconds` (#5),
`theScarsTwoDeadMarketsEarnOneSessionVerdictAtNinetySeconds` (#33),
`aWeekendZombieBehindAClosedFlagIsFoundByTheTwelveHourTeachingResubscribe` (#3 — tightened to exact offsets: the teach at
43201, resubscribes at 43291 and 43411, the session rebuild at 43651). Five new `StalenessWatchdogTest` tests, one new
`SupervisorTest` test, `TuningTest` pins the 12h. Tests: market-data-service 199 (6 skipped), 0 failures. Eight mutations
red and restored byte-identical (judging a down connection; no fresh window on resume; no hold; the teaching period
doubled; teaching every sweep; the teach not restarting the silence; the stale flag fed back; the shell never telling the
watchdog the connection's state). **Remaining `@Disabled` after increment 1:** #4 ×2, #8 (increment 2); #6, #20 ×2 (slice
B).
**Increment 2 — the witness, `a21e8d7` (2026-10-09):** **#8** one strike per (epic, attempt), the leg named on the rejection;
**#4** a `Wait` keeps its strike and `rejudge` renders the held verdict when the witness confirms or its window lapses,
`Judgment.Rebuild` carrying the epic; **#14** a watchdog resubscribe opens a fresh confirm window; **#21** (planned for
increment 3, landed here) verdicts dated when rendered with the rejection in the detail, the outage opened on the sweep's
own clocks. Scenarios switched on: both #4 arms (`aRejectionHeldForAnUnconfirmedWitnessIsJudgedWhenTheWitnessConfirms`,
`aVerdictHeldForAWitnessThatNeverConfirmsIsSessionShapedWhenTheWindowLapses`) and #8
(`aMarketWhoseBothLegsAreRejectedGetsItsTwoSurgicalRetries`). Eight mutations red and restored byte-identical.
**Increment 3 — the session, `6e0a82d` (2026-10-09):** **#18** `StreamControl.rebuild()` returns `Outcome {CONNECTED, FAILED,
FATAL}` — a failed connect is latched and re-asked next sweep, paced; only connected rebuilds count toward the ceiling; the
escalator's substate is reset after a rebuild; **#11** observations carry the connection generation (a generation-carrying
`StreamObserver`, `StreamControl.generation()`) and the shell applies only `expectedGeneration`; **#13** `giveUp` once, the
sweep short-circuits; **#19** `Supervisor.die(cause)` writes `FEED_DEAD{reason: fatal, cause}` and hands over — `run()` and
the harness use it; **#29** `closing()`/`GRACEFUL_CLOSE` deleted, chapter 08 naming the generation gate as the §3.6 hush. One
new scenario: `aFeedThatCannotBeRebuiltDiesByTheBudgetNotTheCeiling` — IG unreachable for good dies by the budget at 780
with fifteen reason rows. Five mutations red and restored byte-identical.
**Increment 4 — housekeeping, `ba7fe45` (2026-10-09):** the stuck-after-a-suspend scenario
`aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime` (T5 residual 3's rebuild half); the server-first rename
`aLidCloseIsAnnotatedNotTreatedAsAnOutage` → `aHostSuspendIsAnnotatedNotTreatedAsAnOutage` and the last laptop framing out
of the code (ruling 3); chapters 08/10 updated — chapter 10's rows carry the one-sweep "together", the 12h stand-down bound
with a `standDownTeach` numbers-table row, the per-attempt strike and the held verdict, the ceiling counting connected
rebuilds; its known-deviations note reduced to slice B's #6 and #20. One mutation red and restored byte-identical.
**Doctrine review 2026-10-09 — pass-with-findings; seven findings, all fixed on the branch in `3e7ca9a`:** (1) **medium** —
the stuck-after-a-suspend scenario had the suspend before the hang, so it did not discriminate awake from wall time;
reordered — the hang, then the suspend — with `hostSlept=true` asserted; a consistent-wall-clock escalator now fails it
(rebuild at 60, not 180); (2) low — the per-attempt straggler rule could drop a rebuilt pair's first rejection stamped
before the shell read its clock; narrowed to after a surgical retry only, with a unit test; (3) low — `run()`'s catch lost
the stack trace; it now rethrows after `die()`; (4) low — the one-sweep hold's boundary pinned to the nanosecond with two
unit tests; (5) low — the held rejection required non-null by name; (6) low — chapter 08's watchdog section gained the
stand-down bound, the connection stand-down and the one-sweep "together" (seven pieces of judgment; the state diagram's
teach edge); (7) low — the shutdown javadoc lost the hush. Observations accepted, not changed: FAILED re-asks reuse the
original reason row (fifteen `STUCK_SUBSTATE_ESCALATED` rows for one escalation — a slice-C loudness nicety); two mutants
equivalent (the escalator reset behind the re-ask latch; the give-up guard behind the short-circuits). Three mutations red
and restored byte-identical.
**Totals at the PR:** all twelve A2 findings fixed with their exposing tests (#3, #4, #5, #8, #11, #13, #14, #18, #19, #21,
#29, #33); T5 residual 3's rebuild half closed by the reordered scenario (final at the merge, 2026-10-09 — residual 3 closed, final); the server-first rename
done. 25 mutations red and restored byte-identical (8 + 8 + 5 + 1 across the increments, 3 on the review's fixes).
`BeltScenariosTest` at 23: seven scenarios switched on (#3, #4 ×2, #5 ×2, #8, #33), two new
(`aFeedThatCannotBeRebuiltDiesByTheBudgetNotTheCeiling`, `aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime`) plus the
rename; three remain `@Disabled` for slice B (`aDatabaseThatRefusesWritesIsOneEpisodeClimbingTheLadder`,
`aStopWithABacklogDrainsAllOfItIntoAHealthySink`, `aStopDuringAHoldAfterPostgresReturnedRecoversOnceAndLandsEverything`).
Tests at the PR and at merge: market-data-service 212 (3 skipped — slice B's) · ig-client 99 · docs site 63 · 0 failures;
`./gradlew build` and the docs build green as CI runs them. **PR #17** opened 2026-10-09
(https://github.com/amfshr/tradebench/pull/17), **merged by Alex 2026-10-09 into `main`, merge commit `2a2f289`**; CI green on
the merged head (`build` 52s, GitGuardian pass); the local branch deleted. Commits as merged: `92d73f3` (1/4) · `a21e8d7` (2/4)
· `6e0a82d` (3/4) · `ba7fe45` (4/4) · `3e7ca9a` (the review fixes) · `fb24eb5` (board). The board's Done history carries the
entry (tagged E1-T10); T5 § residual 3 is closed, final. **Next:** slice B as scenarios on the harness (#6, #20 ×2 — the three
`@Disabled`; with #7, #12, #15/#16, #17, #24, #30) → C, one PR per slice — the next build work → E1-T12 (✅ PR #23, merged 2026-10-11) → the belt's single cloud
re-review (✅ run 2026-10-11, PASS-WITH-FINDINGS — the close-out ruling below) → E1-T13 the re-review's fixes (✅ PR #25, merged 2026-10-11) → E1-T6 — next.

**B — merged (PR #19, 2026-10-10).** **Started 2026-10-09** on `e1-t10-b-sink-and-database-edge` (branched from main at `034a9ea`);
design nod posted and accepted by Alex 2026-10-09 ("pls proceed with your recommendations"). **Four increments, one PR
for the slice:** **1 the store and the pool** (#30; #6a — recovery lands the held batch; #7 — `socketTimeout` + `tcpKeepAlive`
with a container-pause test) · **2 the pump** (#6b — the episode survives a provisional recovery until a write lands,
`SINK_FAILURE` once per episode; #20 — the shutdown tail drains everything, one recovery attempt at stop, the pending count
logged unconditionally) — enables the three `@Disabled` scenarios · **3 the stream control** (#15/#16 per-leg handle tracking
with rollback; #17 the stream published only after every market subscribed, `start()` catching runtime exceptions) with new
fake-transport knobs · **4 the Tier-2 writer and the hook** (#12 a bounded queue before the Supervisor's event log drained by
one writer thread, the harness draining it in its hook, drops and writer failures counted; #24 the shutdown hook registered
before boot and chapter 10's join sentence aligned with the 5s-bounded wait; chapter 10's known-deviations note removed).
**In-ticket decisions accepted at the nod:** only the Supervisor's events go through the queue; a failed write on the writer is
dropped and counted (D29 (3)), not retried; an episode ends only when a write lands after a recovery, attempts counting every
retry; #24 aligns the chapter text rather than changing the hook; the socket timeout is injectable (production 30s per D29 (2),
the pause test 2s); the hook registration order in `Main` has no test seam and is verified by inspection.
**Increment 1 — the store and the pool, `54d6ab2` (2026-10-09)** (`Database`,
`PostgresStore`, `DatabaseTest`, `PostgresStoreTest`): `Database` carries `socketTimeout` 30s and `tcpKeepAlive` on the pool and
the lock's dedicated connection (`SOCKET_TIMEOUT`; an injectable overload for tests) (#7, D29 (2)); `PostgresStore.recover()`
executes the held batch inside recovery, so a database that answers connections but refuses writes fails to recover (#6a);
`brokenBy` is `@Nullable` (#30). Tests: `PostgresStoreTest` +2 (a 53100 trigger makes recovery fail retryably and keep the batch,
then land once the trigger is gone; a paused container surfaces as a retryable failure within the timeout and recovers after
unpause), `DatabaseTest` +1 (every connection carries the timeout and keep-alive, pooled and dedicated). market-data-service 215
tests (3 skipped — B's scenarios), 0 failures. Three mutations red and restored byte-identical (recovery only reconnects; the
pool without the timeout — the pause test times out; the dedicated connection without it). **Remaining `@Disabled` after
increment 1:** #6, #20 ×2 (increment 2).
**Increment 2 — the pump, `cb7ec46` (2026-10-09):** **#6b** the pump half — a hold is an episode that survives a provisional recovery
until a write lands: a bar is its own round trip, a flush counts only if ticks were batched since the recovery, an empty flush proves
nothing; `SINK_FAILURE` once per episode, when it is proven over. **#20** the tail drains every batch, makes one no-wait recovery
attempt if the sink is broken at stop, and logs the queued count unconditionally. The fake store recovers with a round trip, as the
real one does (T11's review note closed). The last three `@Disabled` scenarios switched on — #6
`aDatabaseThatRefusesWritesIsOneEpisodeClimbingTheLadder`, #20 `aStopWithABacklogDrainsAllOfItIntoAHealthySink` +
`aStopDuringAHoldAfterPostgresReturnedRecoversOnceAndLandsEverything` — so all 23 scenarios are green and none remain `@Disabled`.
Four mutations red and restored byte-identical; one equivalent mutant recorded (the fake store's round trip — pinned by the real
store's own test).
**Increment 3 — the stream control, `1d3d351` (2026-10-09)** (`IgStreamControl`, `IgStreamControlTest`, `FakeStreamTransport`):
**#15** legs are forgotten one by one as their own unsubscribe succeeds, a refused one kept; **#16** a pair is subscribed into
locals, the PRICE leg rolled back if CHART throws — a pair is both legs or neither; **#17** `connect()` subscribes every market
before publishing the stream, closes a half-built connection after bumping its generation, and `start()` catches
`RuntimeException` and fails loud. `FakeStreamTransport` gained `refuseUnsubscribeOf` / `failSubscribeOf`; four new
`IgStreamControlTest` tests. Five mutations red and restored byte-identical.
**Increment 4 — the Tier-2 writer and the hook, `58fff49` (2026-10-09)** (`QueuedEventLog`, `CaptureAssembly`, `Main`, their
tests, chapters 08/10): **#12** `QueuedEventLog` — the Supervisor's events go onto a bounded queue
(`CaptureAssembly.EVENT_QUEUE_CAPACITY` = 1,000) drained by one writer thread `capture-events`; a full queue refuses and the sweep
counts the drop; a refused write is counted and dropped, never retried (D29 (3)); the shutdown stops the writer last and drains the
rest; `CaptureAssemblyTest` pins the wiring; the harness gives the writer its turn in the hook. **#24** the shutdown hook registered
before boot in `Main` (the hook's registration moved before boot as the nod planned; what the nod declined was changing the join's behaviour, aligning the chapter text to the 5s bound instead — and the review's finding 1 showed the moved hook needed a guard to survive that window). Chapters 08/10 —
five threads, the bounded join, the Tier-2 row — and chapter 10's known-deviations note removed: nothing in it remains true (the
reviewer agreed slice C's findings are not deviations from chapter 10's promises). Four mutations red and restored byte-identical.
**Doctrine review 2026-10-09/10 — pass-with-findings; seven findings, all fixed on the branch in `d5b4ef9` except (6), the board
record, committed as `381d06a`:** (1) **medium** — `Main.join` used the JDK's timed join, which throws on a thread never started, so the hook moved
before boot would have died before closing anything in exactly #24's window; guarded (`Thread.State.NEW` returns at once), `join`
made package-private and pinned by `MainTest` (two tests) — #24 now delivered; (2) low — a hold ended by the tail's own recovery
was never recorded: the tail now marks its recovery as `hold()` does (an episode of one attempt if the drain itself broke the sink),
and the stop-at-38 scenario asserts the `SINK_FAILURE` row; (3) low — a provisional episode across a quiet market merged a later
blip into it: `CaptureStore.recover()` now returns whether it landed held writes, and an episode so proven closes at once
(`PumpTest.aRecoveryThatLandedTheHeldBatchClosesTheEpisodeAtOnce`) — the reviewer offered this as a `Decision: (TBD)`; the build
session took the mechanism option, as it is information the store already has and keeps the nod's rule — **flagged for Alex
(below)**; (4) low — stale docs: chapter 04 (the tail), chapters 05 and 10 (recovery executes the batch; `SINK_FAILURE` once the
episode is proven over), chapter 10's heartbeat counters gained `eventsQueued`; (5) low — the hook's Tier-2 drain was unbounded
while Postgres is down: `QueuedEventLog.drainRemainder()` stops at the first refused write and counts the rest as dropped, with a
test; (6) the board record stopped at increment 1 — the board + this plan brought up to the branch head (`381d06a`, on the branch); (7) nits —
an unused import, a test message, import order, a comment. Four mutations red and restored byte-identical.
**Totals at the PR:** all eight B findings fixed with their exposing tests (#6, #7, #12, #15/#16, #17, #20, #24, #30); three
scenarios switched on, none `@Disabled` remain — `BeltScenariosTest` 23 green; chapter 10's known-deviations note gone. Mutations:
**20 red and restored byte-identical** — 3 + 4 + 5 + 4 across the increments, 4 on the review's fixes; one equivalent mutant
recorded at increment 2 (the fake store's round trip, pinned by the real store's own test). Tests at merge: market-data-service 230
(0 skipped) · ig-client 99 · docs site 63 · 0 failures; `./gradlew build` and the docs build green as CI runs them. **PR #19**
(https://github.com/amfshr/tradebench/pull/19), **merged by Alex 2026-10-10 into `main`, merge commit `8324c74`** (GitHub stamps the
merge 2026-10-09T23:31Z); CI green on the merged head (`build` 48s, GitGuardian pass); the local branch deleted. Commits as merged:
`54d6ab2` (1/4) · `cb7ec46` (2/4) · `1d3d351` (3/4) · `58fff49` (4/4) · `d5b4ef9` (the review fixes) · `381d06a` (board). The
board's Done history carries the entry (tagged E1-T10). **Open for Alex:** whether the `boolean recover()` mechanism (review
finding 3) stands as taken — noted, not a blocker. **Next:** **slice C — the last slice of T10, one PR; T10 closes with it** (#9,
#10, #22, #25, #26, #28, #31, #32; #27 done at T11; **started 2026-10-10, merged 2026-10-10 — PR #20; the record in "C — merged", below**) → E1-T12 (✅ PR #23, merged 2026-10-11) → the
belt's single cloud re-review (✅ run 2026-10-11, PASS-WITH-FINDINGS — the close-out ruling below) → E1-T13 the re-review's fixes (✅ PR #25, merged 2026-10-11) → E1-T6 — next.

**C — merged (PR #20, 2026-10-10).** **Started 2026-10-10** on `e1-t10-c-loudness-reuse-docs` (branched from main at `897fb99`); design nod posted and accepted by Alex
2026-10-10 ("okay fab proceed"). **Three increments, one PR for the slice — the last slice of T10; T10 closes with it:** **1 loudness**
(#9, #26) · **2 reuse and seams** (#10, #31, #28, #22) · **3 docs and conventions** (#25, #32); #27 was done at T11. **In-ticket
decisions accepted at the nod:** **#26** the decorator is `BestEffortEventLog` — the codebase's own term, not the review's
`CountingEventLog`: a refused write is counted and logged, never thrown; one per producer (pump, supervisor, pacer); the heartbeat
line keeps its D27 vocabulary — `obsFailures=` stays the pump's Tier-2 total (the gap store + its events), `eventWriteFailures=`
the belt's (the supervisor's decorator + the queue writer); the pacer's decorator is log-only — discovery runs once at boot,
before the heartbeat exists, so its one possible refusal is a console line, not a heartbeat term (doctrine review 2026-10-10,
finding 3: recorded, not summed); **#9** every event the Supervisor records is also one console line, plus a line on the Retry
verdict (a superset of the four lines the review names); **#22** the batch, not the short-circuit — the status store takes the
list of rows, one pooled connection, one statement, so a failed publish counts once (one acquire timeout per heartbeat, not one
per market); **#25** the three links fixed plus a real dead-link check — a vitest test in the docs site walks the repo's docs and
board on disk and fails on any relative markdown link whose target is missing (a census on 2026-10-10 found exactly the three
review-named links dead), and the web PR lane's paths widened to `docs/**` and `.claude/tasks/**` so it runs on docs-only PRs;
**#28** test fidelity only — the flaky sink holds a failed tick and replays it in `recover`, as the real store does — the faithful
fake exposed `anIdleFlushAfterAProvisionalRecoveryProvesNothing` as pinning a state the real store cannot reach (a tick failure is
never a provisional recovery: the store holds the tick); replaced by
`aProvisionalRecoveryIsProvenByTheBarThatLandsNotByTheReconnect`, which also pins #6's rule; **#31** `onMalformed(epic, itemName)`
as the review wrote; `Buffers` charges the market by epic.
**Totals at the PR:** all eight C findings fixed with their exposing tests (#9, #10, #22, #25, #26, #28, #31, #32; #27 done at T11).
Mutations: **16 red and restored byte-identical** — M1–M14 across the three increments, M15–M16 on the review's fixes. **Doctrine review
2026-10-10 over the whole slice — pass-with-findings:** four low and three nits, all fixed on the branch before the PR (`92e1204`): F1 the
heartbeat's two decorator terms (`obsFailures=`, `eventWriteFailures=`) had no pin → two `CaptureAssemblyTest` tests, mutations M15/M16;
F2 chapter 10 said "per market" in three places about the heartbeat's outage cost → per heartbeat, and D28 (6) carries a dated
amendment; F3 the pacer's decorator is log-only → recorded (the #26 decision above); F4 the dead-link walk's `> 50 files` guard →
sentinels. Judged sound on request: the producers taking `BestEffortEventLog` as a type; `docs/inherited` included in the dead-link
walk; the Supervisor's console line as a change detector, not a wire contract. Tests at merge: `./gradlew build` green, 341 tests;
docs site 65 tests + tsc + build green; `BeltScenariosTest` 23/23, none `@Disabled`. The slice also widened the web PR lane
(`.github/workflows/web-ci.yml`) to `docs/**`, `.claude/tasks/**`, `README.md`, `CLAUDE.md` so the dead-link check runs on docs-only
PRs (noted on E2 T3; the `web` lane is still not a required check). **PR #20** (https://github.com/amfshr/tradebench/pull/20), **merged
by Claude at Alex's word ("okay good go ahead") 2026-10-10 into `main`, merge commit `c0c0407`** (GitHub stamps the merge
2026-10-10T19:46:54Z); CI green on the merged head (`build` 52s, `web` 30s, GitGuardian pass); the branch deleted. Commits as merged:
`6ec21f8` (1/3 loudness — #9, #26) · `cc3a95e` (2/3 reuse and seams — #10, #31, #28, #22) · `8953ec1` (3/3 docs and conventions —
#25, #32) · `eca724d` (the self-check — the snapshot inside the publish's guard) · `92e1204` (the review fixes). The board's Done
history carries the entry (tagged E1-T10). **Two observations from the review, outside the slice:** (1) nothing pins
`Jdbc.lookupId`'s refusal of an unknown user/source ("refusing to invent one" — a fail-closed path, playbook §2.3;
`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/store/Jdbc.java`) — a pre-existing gap → backlog **B10** (small:
one Testcontainers test per store; mutation: return 0 instead of throwing); (2) Alex's real IG account ids (now redacted) sat in
pre-existing test literals (`ig-client` and `market-data-service` tests) and the wire fixture
`ig-client/src/test/resources/wire/login-response.json` on main — G1's text did not then call an account id a credential and slice C
did not add it — surfaced as open for Alex, not a finding; **closed by PR #21 the same day** (merge `5735640`: both ids replaced
with the synthetic pair `AB12CD`/`AB12CE`; the rule — everything in `.env` is sensitive — now in G1, `27e30d0`; the check's two further hits, the IG login identifier and the instance name, redacted by PR #22, merge `200ca52`). **T10 closes with this merge: every finding
of the PR #14 review is resolved** (A1 #1, #2 · A2 twelve · B nine — #15 and #16 counted apart, fixed together · T11 two, #23 and #27 · C eight — 33 findings,
four slices plus the harness). **Next:** E1-T12 (✅ PR #23, merged 2026-10-11) → the belt's single cloud re-review (✅ run 2026-10-11, PASS-WITH-FINDINGS — the close-out ruling below) → E1-T13 the re-review's fixes (✅ PR #25, merged 2026-10-11) → E1-T6 — next.

**The A2/B backlog on the harness (E1-T11 — merged 2026-10-08, PR #16; written 2026-10-08, the tenth, #4's window-lapse arm, added at T11's
doctrine review; each verified red for its finding's reason):** the ten `@Disabled` scenarios in `BeltScenariosTest` —
A2: #3 `aWeekendZombieBehindAClosedFlagIsFoundByTheTwelveHourTeachingResubscribe`,
#4 `aRejectionHeldForAnUnconfirmedWitnessIsJudgedWhenTheWitnessConfirms`
+ `aVerdictHeldForAWitnessThatNeverConfirmsIsSessionShapedWhenTheWindowLapses` (no witness when the 30s window lapses →
a session-shaped rebuild at 30), #5 `tryingRecoveryIsGivenItsThreeHundredSecondsBeforeAnyRebuild`
+ `aDeadSocketIsTheEscalatorsToRebuildAtOneHundredAndTwentySeconds`, #8 `aMarketWhoseBothLegsAreRejectedGetsItsTwoSurgicalRetries`
(on a standing `serverRejects(epic, code)` rule — the server refuses the epic, the belt decides each attempt's timing),
#33 `theScarsTwoDeadMarketsEarnOneSessionVerdictAtNinetySeconds` (ruled 2026-10-08: the one-sweep hold; its
session-rebuild-at-451 assertion already holds; the "no market surgery" assertion is the exposing one); B: #6
`aDatabaseThatRefusesWritesIsOneEpisodeClimbingTheLadder`,
#20 `aStopWithABacklogDrainsAllOfItIntoAHealthySink` + `aStopDuringAHoldAfterPostgresReturnedRecoversOnceAndLandsEverything`.
Each fix enables its scenario as the exposing test; the remaining A2/B findings get their exposing tests as each slice
lands (per the DoD). **A2 also carries two items that are not `@Disabled` scenarios (ruled 2026-10-08, Alex):** a new
scenario — the host-suspend-then-stuck variant of #5's dead-socket scenario (T5 residual 3's rebuild half: a 16-minute host
suspend in front of the hang as ruled — built the hang then the suspend at A2, a recorded deviation with its reason, T5 § —
the rebuild 120s after the wake in awake time) — and the server-first rename of
`aLidCloseIsAnnotatedNotTreatedAsAnOutage` (green today) to a host-suspend name, with the lid/laptop framing purged from
the test and code comments (the A2 bullet above). **Noted for the slices (T11's doctrine review, 2026-10-08):** the fake store's `recover()`
deliberately models the unfixed #6 — slice B must give it a round trip with the production fix; the #3 scenario's window
assertions tighten to exact offsets when A2 enables it; a `Supervisor.sweep()` exception is modelled as a harness error
(a test error) until #19 lands. **Update 2026-10-09 (A2 merged — PR #17, `2a2f289`):** all seven A2 scenarios are switched on — #3, #5 ×2 and #33 at
increment 1 (the #3 window assertions tightened to exact offsets as noted), #4 ×2 and #8 at increment 2; the two ruled
additions are built (`aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime`, reordered at A2's doctrine review so the hang
precedes the suspend; `aLidCloseIsAnnotatedNotTreatedAsAnOutage` → `aHostSuspendIsAnnotatedNotTreatedAsAnOutage`); a
throwing `Supervisor.sweep()` now dies loud (#19 landed). Only slice B's three remain `@Disabled` — #6
`aDatabaseThatRefusesWritesIsOneEpisodeClimbingTheLadder`, #20 `aStopWithABacklogDrainsAllOfItIntoAHealthySink` +
`aStopDuringAHoldAfterPostgresReturnedRecoversOnceAndLandsEverything` (the suite at 212, 3 skipped, 0 failures). **Update 2026-10-10 (B merged — PR #19, `8324c74`):** the last three switched on at B's
increment 2 (`cb7ec46`) — #6 and both #20 arms; none remain `@Disabled` (the suite at 230, 0 skipped, 0 failures).

**Tests to doctrine (G5):** each fix carries the exposing test the review names, mutation-verified (apply the
exact break → red); A2 and B land as scenarios on the E1-T11 harness with chapter 10's numbers as the expected
offsets; the pure-core unit tests stay.

**Not in scope:** new policy beyond D29; the belt's detectors' numbers (chapter 10's table stays as ruled).

**Workflow:** the standard one — design nod → increments → mutation evidence → doctrine review → PR; Alex
merges. Alex may have the cloud review session re-verify afterwards. Chapter 10 carried a "Known deviations"
note (added 2026-10-05) naming what the findings made untrue; it came out as the deviations went — removed at B (increment 4,
`58fff49`; merged PR #19, 2026-10-10).

**DoD (met 2026-10-10 at slice C's merge, PR #20 — every one of the 33 findings resolved across A1/A2/B/C and T11; the A2/B scenarios
green on the harness; chapter 10's known-deviations note removed at B; a doctrine review before each slice's PR; the cloud re-verification
is Alex's option — the single re-review, after T12):** every finding fixed or recorded why not, each fix carrying the exposing test the review names
(mutation-verified per G5); the A2/B findings' scenarios green on the E1-T11 harness; chapter 10's "known
deviations" note removed when the deviations are gone; doctrine review before the PR; Alex may have the cloud
review session re-verify.

**Close-out ruling (Alex, 2026-10-08):** once every finding is resolved **and E1-T12's replay acceptance is
green** (sequenced 2026-10-08: T12 lands before the re-review, so the re-review judges a belt proven against real
captured outages), a review-only branch (base `ee35f9b`, head `main`, as PR #14 was) carries all the belt work —
T10, T11 and T12 — for the cloud review session's re-review; a pass gates E1-T6. **Clarified (Alex, 2026-10-09):** the
re-review runs **once, after all of T10 is complete** — slices B and C merged — in his words, "i only want to re do the
review once all of t10 is complete then i will do the full review once with cloud claude"; no interim pass after A2. His
clarification named only T10, so T12 before the re-review confirmed by Alex 2026-10-10 ("part C, then T12, then review"). A
review-only PR opened 2026-10-09 after A2 on a misreading of that intent (**PR #18**, base pinned at `ee35f9b`, head =
main) was closed unmerged the same day and its two branches deleted; nothing of it stands. **T10 complete (2026-10-10, PR #20):**
every finding is resolved, so the re-review is now gated only on E1-T12 — T12 lands first, per this ruling and Alex's 2026-10-10
confirmation; a pass gates E1-T6. **Both gates met (2026-10-11):** T10 complete 2026-10-10 (PR #20) and E1-T12's replay acceptance
green and merged 2026-10-11 (PR #23, merge `9bae528`; the acceptance lane 6/6, `ReplayAcceptanceTest` through Testcontainers) — the
re-review can run: a review-only PR, base pinned at `ee35f9b`, head = main, as PR #14 was, carrying T10, T11 and T12; Alex runs it
with the cloud review session; a pass gates E1-T6. **Opened 2026-10-11 as draft PR #24** (Alex's ask the same day: "prepare a
review branch which is read only, and prepare a statement task for cloud code"): `review/belt-after-t12`, a copy of `main` at
`d8ca9de` → `review-base/ee35f9b`, pinned at `ee35f9b` as PR #14's base was; titled "REVIEW ONLY — the resilience belt after
E1-T10, T11 and T12 — do not merge"; a draft, so it cannot be merged; 170 files, +25,912 / −749, eleven merged PRs (#11–#13,
#15–#17, #19–#23). **The brief** — the task statement for the cloud review session — is the PR's body and lives at
`.claude/reviews/2026-10-11-belt-re-review-brief.md` (`d8ca9de`; the PR number filled in at `d9332ae`): the range; the record to
review against (the first review's 33 findings and their fixes, D25/D27/D28/D29 (1–5), the T12 nod, chapters 04/05/08/10); what to
look at hardest first (the 33 fixes re-verified, the harness as an instrument, the replays and what they prove, the new policy's
consequences, concurrency/failure/queue contracts, G1 including the `.env` leak check, docs truth); the known/open items not to
re-raise (B's `boolean recover()`, B10, the accepted boot-into-quiet-pair rebuild, the two dropped fixture families, the
`tradebench` exporter unexercised in anger, the lane not a required check); how to run things; and what to hand back — ranked
findings in the first review's shape plus a one-line gate verdict PASS / PASS-WITH-FINDINGS / FAIL. Alex runs `/code-review ultra 24`
in the cloud review session; the local session saves the result as `.claude/reviews/2026-10-11-belt-re-review.md` and triages it
(Alex rules). **Run 2026-10-11 — gate verdict PASS-WITH-FINDINGS** (the record at that path, committed `45ffb46`): 20 findings — 2 high
(1, 2), 10 medium (3–12), 8 low (13–20); CONFIRMED unless marked PLAUSIBLE; every verdict by trace with lines quoted — the review
environment could not provision the Java 25 toolchain, so no mutation was executed there; the 33 fixes of this ticket re-traced and
found sound, letter and risk (the one place a fix answered the letter but opened a sibling path: #4 → finding 4; #5's stand-down →
findings 2 and 3). The gate's conditions — findings 1, 3, 4, 5, 7, 8 and the policy-table docs lines in 12 fixed before T6; rulings on
2 and 6 (with 3 and 5 as one family) — are **E1-T13** (T13 §, below; ruled 2026-10-11, Alex: "proceed with your recommendations… make
the ticket and do the fixes"; both rulings taken as recommended and recorded there); the deferred findings are backlog B11–B15. PR #24
closed 2026-10-11 and its two branches deleted once the record was saved. **Sequencing stood as T13 before T6:** the re-review is a
pass with conditions, and T6 starts on T13's merge — **E1-T13 ✅ merged 2026-10-11 (PR #25, merge `287e14e`); T6 is next.**

## T11 — The belt's scenario harness ✅ (PR #16, 2026-10-08 — complete; ticketed 2026-10-05, started 2026-10-08, design nod ruled 2026-10-08)

**Type** build · **Branch** `e1-t11-belt-scenario-harness` · **Started** 2026-10-08 · **Blocked by** —

**Goal:** chapter 10 as executable expectations — the composed loop (`Supervisor` ↔ `IgStreamControl` ↔ `Pump`
↔ the stores) driven through scripted outages with no real waiting, so the belt's fixes can land together
safely and policy drift fails a test.

**Plan — the review's side-task proposal, adopted as written**
(`.claude/reviews/2026-10-05-pr14-testing-framework.md`; summarised here, the file rules):
- **Synchronous driving.** A scenario runner calls `Supervisor.sweep()` and `Pump.cycle()` on a deterministic
  schedule: advance the injected `Clock` by the sweep interval, deliver the fixture events due at that time on
  the runner thread (modelling enqueue-on-the-LS-thread / apply-on-the-next-sweep), one sweep, one pump cycle,
  repeat. The `Sleeper` is a clock-advancer with a runaway guard (as `PumpTest` already does). No real threads
  — until a dedicated concurrency scenario needs them, and then only with a latch-driven fake.
- **Where it lives.** `market-data-service/src/test/.../scenario` (it needs `Supervisor`, `Pump`, `Buffers`,
  `HealthProbe` and the stores). `FakeStreamTransport` (ig-client `testFixtures`) gains scripted
  per-subscription outcomes (confirm after N ms / reject with code / stay silent / confirm then die), delivery
  of ticks and sealed bars to a connection's listeners by item name, and per-handle state so unsubscribing an
  inactive handle throws as the SDK does. One consolidated `FakeClock` and one `RecordingEventLog` first (the
  four and three hand-rolled copies — T10 #27; whichever ticket lands first does it).
- **Fixtures.** A timeline per scenario, one row per event — `{at, kind ∈ {status, tick, bar, confirm, reject,
  silence, db-down, db-up, host-sleep, stop}, payload}`, `at` an offset from scenario start — with the expected
  outcomes beside it: the ordered remedies (resubscribe / rebuild / quarantine, with offsets), the ordered
  events (type, reason, epic), what the sink received and in what order, the heartbeat row at chosen offsets,
  how the run ended. A captured real outage becomes a fixture from its `service_events` rows + the
  Lightstreamer status lines in the log (why T10 #9's status log line matters beyond operability).
- **Assertions — five observables, nothing else:** remedies issued · events recorded · sink writes landed ·
  heartbeat state · exit path. Never the cores' internal fields. Chapter 10's numbers table supplies the
  expected offsets, so policy drift is a failing test.
- **Postgres.** Real (Testcontainers) only for the store/hold scenarios that already exist, plus one
  container-pause scenario for the socket timeout (T10 #7); everywhere else a scripted `CaptureStore` /
  `EventLog` that can be told "fail retryably from T1 to T2", so a db-down can coincide with stream events by
  the clock.
- **The nine scenarios, in the proposal's order:** ① both-legs rejection with a healthy witness (findings 1, 8)
  → ② bare `DISCONNECTED` after `onServerError` with CLOSED flags (2) → ③ `TRYING-RECOVERY` for 200s with ticks
  silent — no rebuild before 300s (5) → ④ `Wait`, then the witness confirms at 31s (4) → ⑤ the weekend zombie:
  CLOSED flag, a dead leg, the Monday open (3) → ⑥ dead socket: `WILL-RETRY` to the 120s rebuild with the
  watchdog standing down → ⑦ host suspend → wake → `WILL-RETRY` → rebuild (T5 residual 3) → ⑧ Postgres restart
  mid-capture: the held batch lands, the ladder climbs when it should (6) → ⑨ shutdown mid-hold: what is lost
  and what is logged (20).
- **What stays, what goes.** Every pure-core unit test stays (the fast, exact, mutation-verified layer). The
  `SupervisorTest` scenarios that exercise one detector against the fake retire as their harness scenario
  lands. `IgStreamControlTest` stays, run against the extended fake.

**Estimate:** ≈ two days — the fixture extensions, a ~200-line runner, the first five scenarios (estimated
2026-10-05, before the nod confirmed the loader, the exporter and the replay in scope; not re-estimated).

**Design nod — ruled (Alex, 2026-10-08).** Four rulings; the first settles the fixture format, open since ticketing:
1. **Fixture format: a typed Java DSL** for the nine policy scenarios (refactor-safe). **Captured replays are
   JSONL** — one event per line `{at, kind, payload}`, read with the Jackson already in the build — not YAML;
   produced by an exporter.
2. **Scenarios for findings not yet fixed are written now**, with chapter 10's expectations, and marked
   `@Disabled("E1-T10 <slice> — finding #n")`; each fix enables its scenario as the exposing test.
3. **`Main`'s wiring is extracted into a `CaptureAssembly`** shared by `Main` and the harness rig, so the harness
   exercises the real composition and shutdown order — closes the reviews' "Main is untested".
4. **No real-thread scenario in T11** — the runner is synchronous. A latch-driven concurrency reproduction is its
   own ticket only if a real race ever surfaces in the drills/soaks.

**Scope confirmed at the nod:** the nine policy scenarios **plus** the JSONL loader, the exporter (two schemas:
the prototype's `igtrader` tables and Tradebench's own `ticks`/`bars_1m`/`service_events` v2), and **one replay
as scenario ten** — the 2026-08-04 silent-while-connected scar (a window of minutes around it, a few hundred KB).
The full captured-outage library and the acceptance-mode rig are **E1-T12**, not this ticket.

**Increments:**
1. The consolidated `FakeClock`/`FakeSleeper`/`RecordingEventLog` (T10 #27) + the `FakeStreamTransport`
   extensions — scripted per-subscription outcomes; update delivery by item name; per-handle state throwing on
   an inactive unsubscribe — each tested. *(Landed `ac79cdd`, 2026-10-08.)*
2. The DSL, the runner, the rig over `CaptureAssembly`, and the six scenarios planned: a quiet healthy stretch;
   quarantine beside a healthy witness (the quarantine half of ①); the bare `DISCONNECTED` overnight (②); a host
   suspend annotated `hostSlept` with no rebuild — the client reconnects itself (the rebaseline half of ⑦, not its
   rebuild arm); the Postgres blip (the hold-and-recover core of ⑧); a stop mid-hold (⑨) — plus three added during
   the build: a stream blink inside a hold, the server's refusal, a schema error. *(Landed `2f16773`, 2026-10-08 —
   nine scenarios green at that point. Not ⑥ dead socket — born `@Disabled` in increment 3 for #5 — and not a
   "suspend → wake → `WILL-RETRY` → rebuild" path; the first wording here claimed both and was corrected at the
   doctrine review, finding 6.)*
3. The `@Disabled` scenarios for #3/#4/#5/#6/#8/#20; retiring the `SupervisorTest` one-detector tests the harness
   subsumes; the loader + the exporter + the scar replay; chapter 08/10 touches. *(Landed `a95022a`, 2026-10-08.)*
4. The doctrine review's fixes (below). *(Landed `59238f0`, 2026-10-08.)*

**Built — what landed (merged 2026-10-08 in PR #16, merge `65b4912`; the commits as merged — the branch was rebased onto main before the merge — `ac79cdd` / `2f16773` / `a95022a`, the doctrine review's fixes `59238f0`):**
- **The harness** — `market-data-service/src/test/java/dev/amfshr/tradebench/marketdata/scenario/`: `Event` (the
  sealed vocabulary: `Status`, `ServerError`, `Confirm`/`Reject` per leg, `Tick`, `Bar` with bid + ask quotes,
  `DbDown`/`DbUp`/`DbBroken`/`DbWritesRefused`, `HostSleep`, `IgDown`/`IgUp`, `Stop`), `Events`, `Scenario` (the DSL
  builder: `markets`, `at`, `every`, `until` — the run ends there: nothing scheduled at or past it is delivered, the
  sweeps and heartbeats due exactly at it still run — `serverAnswers`, `serverRejects`, `origin`), `Observed` (the five observables only —
  remedies connect/disconnect/subscribe/unsubscribe with offsets, events, sink writes landed, heartbeat rows, exit
  path), `ScenarioRunner` (synchronous; time passes only when the pump sleeps — the sleeper hook delivers due events,
  then due sweeps, then due heartbeats; a callback's stamp precedes the sweep that reads it by 1ns; the fake sleeper's
  runaway guard is sized from the scenario's `until`; an exit runs the shutdown order as the JVM hook would;
  `HarnessError` ends the run as a test error when a fixture cannot be applied or `Supervisor.sweep()` throws — never
  a pump death) + `ScenarioRunnerTest` (3 tests), `Replays` (the JSONL loader, fails loud — numbers required for
  `at`/`untilMs`/`code`/`ms`; a replay's clock starts at the header's `origin`, so its ticks keep their fixture
  instants; candles carry `ltv`) + `ReplaysTest` (8 tests). Fakes in `testutil/`: `FakeClock`, `FakeSleeper`, `RecordingEventLog`
  (T10 #27, done here), `FakeSessions`, `ScriptedCaptureStore` (held ticks; a full 500-tick batch flushed as
  `PostgresStore` does; broken-until-recover; the retryable blip `08006`, the write refusal `53100`, the terminal
  `42P01`; its `recover()` deliberately models the unfixed #6), `RecordingStatusStore`, `RecordingGapStore`. Production
  seams: `CaptureAssembly` (the composition root shared by `Main` and the rig), `Supervisor.sweep()` public,
  `Pump.cycle()` / `drainTail()` / `die()` public.
- **`BeltScenariosTest` — 21 scenarios, 11 green:** a quiet healthy stretch (no remedy, every write landed) · a bad
  market quarantined beside a healthy witness · a bare `DISCONNECTED` overnight with CLOSED flags (rebuild at 30; the
  refused rebuild paced to exactly the 5s floor at 35) · the server's refusal in the SDK's order (`DISCONNECTED` then
  `onServerError`: one death, the first signal wins) · a host suspend annotated `hostSlept`, no rebuild (T5 residual 3's rebaseline half) ·
  a Postgres blip held with zero loss (episode dated 100; outage 131s; 7 attempts; 2 heartbeat write failures;
  backlog 82 at the 180s heartbeat) · a stream blink inside a database hold (the supervisor keeps sweeping; the
  `RECONNECT` breadcrumb refused and counted — flips when D29 (3)'s Tier-2 queue lands) · a schema error is terminal
  (the pump dies, `DB_ERROR`, the exit hook runs the shutdown order) · a stop mid-hold drains the tail and logs the
  loss · one market silent beside a streaming neighbour climbs its own ladder (resubscribe 150, 270; rebuild 510) ·
  the 2026-08-04 scar replayed from JSONL (3,177 ticks and 10 candles landed exactly once; no remedy before the
  watchdog's 90s; the heartbeat says `CONNECTED_STREAMING` through the first minute of the silence). **10 `@Disabled`**,
  each written to chapter 10's expectations and verified red today for its finding's reason — the A2/B backlog listed
  by test name in T10 § (#3 · #4 ×2 · #5 ×2 · #6 · #8 · #20 ×2 · **#33**, the new finding below). **Mutation evidence
  (2026-10-08; the per-mutation table goes in the PR body):** 23 production/harness mutations in all — 20 in the build
  session (among them the fake store's hold-before-fail fidelity, the runner's event/sweep/heartbeat ordering, and a
  wrong expected offset — the DoD's own check) and 3 at the doctrine review (harness-error laundering, the guard left
  at default, the generation gate opened) — each red, each restored byte-identical.
- **`SupervisorTest`:** 10 one-detector scenarios retired as subsumed by green harness scenarios
  (`rebuildsHoldOffWithinTheBackoffWindow`, `hostSleepIsAnnotatedNotCountedAsAWildOutage`,
  `hostSleepRebaselinesRatherThanAlarming`, `openMarketGoneTickSilentIsResubscribed`, `closedMarketSilenceStandsDown`,
  `persistentSilenceEscalatesResubscribeThenRebuild`, `subscriptionFailingThriceWithAHealthyWitnessIsQuarantinedNotRebuilt`,
  `aSubCeilingRejectionIsRetriedInPlaceNotLeftToTheWatchdog`, `aBareDisconnectRebuildsEvenWhenEveryMarketReadsClosed`,
  `aServerErrorIsRecordedAndTheDisconnectThatPrecedesItRebuildsOnce`); 29 remain, including
  `aServerErrorAloneIsADeathToo`, which still catches the "`onServerError` is not a death" mutation. **Tests at
  increment 3:** ig-client 99 · market-data-service 185 (9 skipped — the disabled scenarios) · docs site 63 · 0 failures;
  **after the review fixes (the tests at merge):** ig-client 99 · market-data-service 193 (10 skipped) · docs site 63 · 0 failures;
  `./gradlew build` and the docs build green as CI runs them.
- **Replays** — `market-data-service/src/test/resources/replays/`: `README.md` (the format, the library table);
  `export-prototype.sql` (the prototype's `igtrader_demo`: `igtrader.dax_ticks` / `nasdaq_ticks`, bars synthesised per
  minute; **G1** market data only); `export-tradebench.sql` (our `ticks` / `bars_1m` by user and source; validated
  against the local `market_data` database); the fixture `2026-08-04-silent-while-connected.jsonl` (3,188 lines,
  ~378 KB; origin 12:32:08.916Z, anchor = the last DAX tick at offset 360s; both markets' feeds died within 584ms).
  Replays set `serverAnswers` — the harness answers as a healthy server — because the prototype stored no
  Lightstreamer statuses. Replay ticks keep their fixture instants (the clock starts at the header's `origin`) and
  candles carry `ltv` (the review's fidelity finding); the prototype exporter's username is a placeholder.
- **Docs touched:** chapter 10 gained "Where this chapter is tested", and its known-deviations note now lists #33 and
  names the disabled scenarios; chapter 08's scar callout gained a "Replayed" paragraph. Both corrected at the doctrine
  review to #33's observed behaviour (the stray resubscribe; low), as was the review addendum (§33, with a same-day
  correction note per G8).
- **Found by the scar replay — finding #33** (recorded 2026-10-08 as an addendum in
  `.claude/reviews/2026-10-05-pr14-resilience-belt.md`, §33): one stray per-market resubscribe the sweep before the
  session verdict. The session verdict ("≥2 markets stale together → rebuild at once") does fire at the second market's
  90s mark — the scenario's connect assertion `[0, 451]` passes today — but the scar's two feeds died 584ms apart, so
  at the sweep 90s after DAX's last tick only DAX is stale and gets market surgery (the pair dropped and re-asked, a
  misleading `WATCHDOG_STALE{resubscribe}` row); one sweep later both are stale and the session is rebuilt as promised.
  **Low**; triaged to **T10 slice A2**; ruled 2026-10-08 (Alex): fix in A2, the one-sweep hold — no separate decision
  entry (T10 §). *The first
  account — "two per-market ladders instead of the session verdict, rebuild at T+450 instead of T+90", medium — was
  inferred, not observed; the doctrine review proved it wrong and the addendum, chapters 08/10 and this plan were
  corrected the same day (G8).*
- **T5 residual 2** (the composed-loop test) is closed by this work; **residual 3** in its rebaseline half — a
  16-minute wall jump raises no `WATCHDOG_STALE` and is annotated `hostSlept` (`aLidCloseIsAnnotatedNotTreatedAsAnOutage`,
  renamed `aHostSuspendIsAnnotatedNotTreatedAsAnOutage` at A2 — ruling 3); the rebuild half was pinned here only by the
  `@Disabled` dead-socket scenario, without the suspend (doctrine review, finding 6), and closed with T10 A2 as the
  host-suspend-then-stuck variant of that scenario — `aHostThatWakesWithTheClientStuckIsRebuiltInAwakeTime`, PR #17, merged
  2026-10-09 (ruled 2026-10-08, Alex; built the hang then the suspend, a recorded deviation from the ruling's "suspend in
  front of the hang" so the scenario discriminates awake from wall time — T5 §; see "Closed", below). Residual 2 final at
  this merge (PR #16, 2026-10-08); residual 3 final at A2's (PR #17, 2026-10-09).

**Doctrine review (2026-10-08) — pass-with-findings.** Verdict: the harness sound, the production extraction
(`CaptureAssembly`, the public `sweep()`/`cycle()` seams) faithful, every chapter-10 derivation re-derived and right,
G1 clean, all ten `SupervisorTest` retirements confirmed subsumed with no coverage lost, the 20 mutations traced to
their assertions. Findings fixed on the branch before the PR (commit `59238f0`): (1) #33's account
corrected as above; (2) the runner no longer launders a failure of the harness or fixture into a pump death —
`ScenarioRunner.HarnessError` wraps fixture errors and a throwing `Supervisor.sweep()` (review #19) and ends the run
as a test error; (3) the fake sleeper's runaway guard is sized by the runner from the scenario's `until`, so the
12-hour #3 scenario now reaches its window and is red for its genuine reason (the missing teaching resubscribe); (4)
replay fidelity — replay ticks keep their fixture instants (the clock starts at the header's `origin`), candles carry
`ltv`; (5) a callback's stamp strictly precedes the sweep that reads it (1ns); (6) increment 2's wording corrected
(above); (7) the loader requires numbers for `at`/`untilMs`/`code`/`ms` — a missing offset can never mean zero — with
failure-mode tests; (8) the #4 window-lapse arm written as a second `@Disabled` scenario (no witness when the 30s
window lapses → a session-shaped rebuild at 30); (9) the fake connection's `close()` fires the SDK's farewell
`DISCONNECTED` so the generation gate is exercised on every rebuild (a broken gate now shows as a rebuild storm in
three scenarios), and the fake store flushes a full 500-tick batch as `PostgresStore` does; (10) `until`'s contract
stated exactly; the prototype exporter's username is a placeholder. Also: the #8 scenario now uses a standing
`serverRejects(epic, code)` rule (the server refuses the epic; the belt decides each attempt's timing), so it unfolds
under today's behaviour and is red for its reason. Three mutations at the review (harness-error laundering, the guard
left at default, the generation gate opened) → 23 killed in all. **Deferred, noted for the slices:** the fake store's
`recover()` deliberately models the unfixed #6 (slice B gives it a round trip with the production fix); the #3
scenario's window assertions tighten to exact offsets when A2 enables it; a sweep exception is modelled as a test
error until #19 lands. Counts after the fixes: `BeltScenariosTest` 21 (11 green, 10 `@Disabled` — #3, #4 ×2, #5 ×2,
#6, #8, #20 ×2, #33, each run once enabled and red for its finding's reason) · `ScenarioRunnerTest` 3 · `ReplaysTest`
8; tests ig-client 99 · market-data-service 193 (10 skipped) · docs site 63 · 0 failures; `./gradlew build` and the
docs build green as CI runs them.

**Closed 2026-10-08:** PR #16 (`https://github.com/amfshr/tradebench/pull/16`) merged by Alex into `main`, merge commit
`65b4912`; CI green on the merged head (`build` 51s, GitGuardian pass). The board's Done history carries the entry (tagged
E1-T11); T12 is unblocked; T5 residual 2 and residual 3's rebaseline half are final. **Ruled 2026-10-08 (Alex, after the
close-out):** (1) the DoD's "residuals 2 and 3 closed" is met in full for 2 and in its rebaseline half for 3; the rebuild
half is ticketed into T10 A2 as the host-suspend-then-stuck variant of the dead-socket scenario — the DoD wording below
stays as written (**closed 2026-10-09 at A2's merge, PR #17** — built the hang then the suspend, a recorded deviation from
this ruling's ordering, with the reason; residual 3 final); (2) #33 is fixed in A2, mechanically — the one-sweep hold; no separate decision entry; (3) server-first
language — the belt's scenarios, test names, comments and docs frame a **suspended host**, never a laptop lid: the
`aLidCloseIsAnnotatedNotTreatedAsAnOutage` rename and the comment purge ride A2's PR, Field Manual ch. 07/08/10 reworded
2026-10-08 direct to main (docs-only). All three enacted at A2 (PR #17, merged 2026-10-09). Detail: T10 § A2.

**Sequencing (Alex, 2026-10-08, standing):** E1-T10 slice A1 is on main (PR #15, merged 2026-10-08); this harness
is on main (PR #16, merged 2026-10-08); **T10 A2 is on main (PR #17, merged 2026-10-09)** — its seven scenarios switched on
(#3 · #4 ×2 · #5 ×2 · #8 · #33), the host-suspend-then-stuck variant and the ruling-3 rename built; **T10 B is on main (PR #19, merged 2026-10-10)** — its three
scenarios switched on here (#6 · #20 ×2), none `@Disabled` remain; **T10 C is on main (PR #20, merged 2026-10-10) — T10 ✅ complete, every finding resolved**. **E1-T12 is on main (PR #23, merged 2026-10-11) — T12 ✅ complete**, unblocked by this merge. Next: the belt's single cloud
re-review, both its gates met (T10 § close-out ruling; Alex's 2026-10-09 clarification named only T10; T12 before the re-review
confirmed by Alex 2026-10-10 — "part C, then T12, then review") — opened 2026-10-11 as draft **PR #24** (`review/belt-after-t12` →
`review-base/ee35f9b`); the brief at `.claude/reviews/2026-10-11-belt-re-review-brief.md`; Alex runs `/code-review ultra 24` →
E1-T6 (a re-review pass gates it).

**DoD (met at the merge, 2026-10-08; residual 3 closed in its rebaseline half here and in its rebuild half at T10 A2, PR #17,
2026-10-09 — ruled 2026-10-08, see "Closed" above; residual 3 final; wording kept as written):** the nine policy scenarios run deterministically with no real waiting, the scar replay as scenario ten
through the JSONL loader; each scenario's expectations are chapter 10's numbers; the `@Disabled` scenarios for
#3/#4/#5/#6/#8/#20 written to chapter 10's expectations, each awaiting its fix; `Main` and the rig share
`CaptureAssembly`; the harness's own behaviour mutation-verified (a wrong expected offset fails); T5's
residuals 2 and 3 (the composed-loop test; the suspend → wake → `WILL-RETRY` → rebuild shell path) are closed
by it; the subsumed `SupervisorTest` scenarios removed, the pure-core unit tests kept, `IgStreamControlTest` on
the extended fake.

## T12 — Replay acceptance: the captured-outage library and the rig in acceptance mode ✅ (ticketed 2026-10-08; started 2026-10-10; done 2026-10-11 — PR #23, merged by Alex, merge `9bae528` — complete)

**Type** build · **Branch** `e1-t12-replay-acceptance` (cut from main `1d09cc4`; merged from `e1-t12-replay-acceptance`, PR #23 — branch deleted) · **Started** 2026-10-10 · **Blocked by** —

**Goal:** the belt proven against real captured outages — the gold standard short of the real IG socket: real
parsers, buffers, pump, store and database under a replayed stream. The re-review that closes T10 should judge a
belt proven this way, and T6's heal consumes exactly these bar-gap windows.

**Hard dependency — met:** E1-T11 — the harness, its JSONL loader and its exporter are what this ticket extends; all
three are on main since T11's merge (PR #16, 2026-10-08), so this ticket is unblocked.

**The source — the prototype's capture** (facts read from the prototype database `igtrader_demo`, schema
`igtrader`, 2026-10-08):
- `dax_ticks`: 3.5M rows, 2026-07-29 → 2026-10-08 and still capturing, with a `dealflag` column — so real
  `DLG_FLAG` transitions.
- `service_events`: `offline_seconds` and `detail {replayed, host_slept}` — 728 reconnects, 103 session
  rebuilds, 58 bar gaps, 3 watchdog resubscribes, 1 forced rebuild. The 2h56m silent-while-connected scar is a
  10,569-second reconnect on 2026-08-04; a dozen host-suspend outages of 18–32 minutes carry `host_slept: true` (the
  prototype ran on a laptop).
- `dax_bars_1m` (38k rows): mid-price OHLC with derived indicators — so replay bars are timing-only /
  synthesised from ticks (ours are bid/offer OHLC from the CHART feed).
- The prototype did not store the Lightstreamer status sequence: a replay reconstructs status transitions from
  each reconnect's `offline_seconds` and says so. *(T11's loader: a replay header's `serverAnswers` flag makes the
  harness answer as a healthy server — `CONNECTED:WS-STREAMING`, every subscription confirmed — when the source stored
  no statuses; that is the scar fixture's case. Reconstructing a reconnect's status transitions from `offline_seconds`
  was this ticket's (b) at ticketing — **superseded by the design nod's ruling 1 (Alex, 2026-10-10, below): a connection
  answer the capture did not record is modelled and labelled as our rig speaking, never reconstructed and passed off as
  IG's.**)*
- Tick rate ≈ 10–15k/hour on a busy day — a day is ~140k ticks (~12 MB) — so fixtures are windows of minutes
  around an event.

**Plan:**
- **(a) The exporter** — T11 delivered both schemas (2026-10-08: `export-prototype.sql` for the prototype's
  `igtrader` tables, `export-tradebench.sql` for our `ticks`/`bars_1m`; SQL → JSONL, parameters and commands
  documented in `market-data-service/src/test/resources/replays/README.md`), so (a) reduces to the wrapper script (one
  command: database → fixture) and the curated library. **G1: market data only** — never `strategy_events` or the OMS
  tables.
- **(b) A curated fixture set**, each with expectations written from `service_events`/`bar_gaps` independently
  of the code: the 2026-08-04 scar; three or four `host_slept` host-suspend outages (the prototype ran on a laptop);
  two days with bar gaps; a weekend CLOSED → open transition; one busy hour with no events, expecting "no remedy, no
  event, every tick and bar landed exactly once". **Shaped by the design nod (Alex, 2026-10-10, below), rulings 1 and 2:**
  each fixture's header carries a *recorded* and a *modelled* section; expectations are anchored on recorded facts only;
  where a connection answer is needed the harness's `serverAnswers` healthy-server mode speaks, named as our rig — the
  status reconstruction from `offline_seconds` noted above is superseded, never done; a fixture whose value depends mainly
  on the status sequence is dropped, not faked.
- **(c) The rig in acceptance mode** — the same replay through the real `Pump` and `PostgresStore` into a
  Testcontainers Postgres instead of the scripted stores, asserting the data invariants as rows: every replayed
  tick/bar landed exactly once; `bar_gaps` matches the known gaps; no spurious remedies in healthy windows.
- **(d) Packaging** as a tagged suite excluded from the default unit run, with its own Gradle task and a CI lane
  (nightly or on demand) — the way ig-client's `ig-demo` smoke is gated (`@Tag("ig-demo")`, `excludeTags` on
  `test`, `includeTags` on the registered `demoSmoke` task — `ig-client/build.gradle.kts`).
- **(e) The raw-status event** (added at the nod, ruling 3): every raw Lightstreamer status transition recorded as a
  low-severity event — today the belt records only the classified outcome of a status change (RECONNECT,
  TRANSPORT_DOWNGRADED, CONNECTION_DEAD), not the raw string — so each outage Tradebench itself lives through becomes a
  complete fixture through the existing `export-tradebench.sql`. T12's first change to belt code (the second is (f)); the
  cloud re-review after T12 will see both.
- **(f) The session-ladder fix** (added at the nod's amendment, ruling 4, 2026-10-10): the watchdog's session ladder resets
  on the first tick after a rebuild — not on the rebuilt connection reporting streaming, not on the rebaseline — and gets
  its own cap, **10 minutes** (`Tuning.sessionGraceCap`, new); the per-market ladder keeps its 30-minute `watchdogGraceCap`.
  Found by increment 2's probe of the extended-scar fixture (`2026-08-04-silent-while-connected-ceiling.jsonl`): the belt
  rebuilt the session every 90s for the whole 23-minute silence and would never have given up. T12's second change to belt
  code; the extended-scar fixture's acceptance expectations anchor on the fixed behaviour; a scenario on the harness is its
  exposing test.

**Not in scope:** real threads (ruled at T11's nod); the live tier — the live outage drill (T9 §), T8's
shadow-diff week, T7's staging soak.

**DoD:** the curated set green in both modes (scripted stores and acceptance); expectations anchored on the
prototype's recorded events; the exporter documented; the suite runnable on demand and in its CI lane; a
field-manual note on the replay library (where it lives, how a new outage becomes a fixture); raw status transitions
recorded as events from this ticket on (added at the 2026-10-10 nod, ruling 3); the session ladder resets on data, capped at
10 minutes (ruling 4, 2026-10-10).

**Estimate:** ≈ two sessions (the ticket's own; reaffirmed at the nod 2026-10-10 — possibly three with the export session;
roughly 1,000 lines of code plus 2–3 MB of fixture data).

**Design nod — ruled (Alex, 2026-10-10: "okay record that as the t12 nod and start increment 1"); started 2026-10-10** on
`e1-t12-replay-acceptance` (branched from main at `1d09cc4`). Raised by Alex's concern that the prototype never stored the
Lightstreamer status sequence, so a reconstructed sequence "won't be real life". Three rulings at the nod, and a fourth the
same day — an amendment from increment 2's probe:
1. **Replay what was recorded; model what was not, and label it.** A fixture's header carries two sections — *recorded*
   (ticks, bars, `DLG_FLAG` transitions, the prototype's `service_events` and `bar_gaps`, `offline_seconds`) and *modelled*
   (any connection answer). Expectations are anchored on recorded facts only: every replayed tick and bar landed exactly
   once; `bar_gaps` equal the recorded gaps; remedies fire within the recorded outage window. Where a connection answer is
   needed, the harness's existing healthy-server mode (T11's `serverAnswers` flag — our own fake transport answering
   `CONNECTED:WS-STREAMING`, every subscription confirmed) is used and named as our rig speaking — never a reconstructed
   sequence passed off as IG's.
2. **The fixture set leans to what the captures can prove.** The silent-while-connected family (the 2026-08-04 scar —
   status said connected throughout, so its sequence would have proved nothing) is the gold fixture and needs no status
   sequence; gap days, the weekend CLOSED → open transition and the busy healthy hour are pure data invariants;
   host-suspend outages carry real clock divergence and real silence, with only the status at wake modelled and labelled.
   A fixture whose value depends mainly on the status sequence is dropped, not faked — the status-driven detectors
   (`ReconnectClassifier`, `StuckSubstateEscalator`, `CONNECTION_DEAD`) stay proven by the 23-scenario harness, which is
   what it was built for.
3. **Record raw status transitions from now on.** Today the belt records the classified outcome of a status change
   (RECONNECT, TRANSPORT_DOWNGRADED, CONNECTION_DEAD), not the raw string. T12 adds every raw Lightstreamer status
   transition as a low-severity event, so each outage Tradebench itself lives through becomes a complete fixture through
   the existing `export-tradebench.sql` — the first real outage our own service survives is the first fully real one.
   T12's first change to belt code (the second: ruling 4's session-ladder fix); the cloud re-review after T12 will see both.
4. **Ruling 4 (2026-10-10) — the session ladder resets on data, capped at 10 minutes.** An amendment to the nod (Alex,
   2026-10-10: "i go with your recommendation make the change pls"). A probe of the extended-scar fixture
   (`2026-08-04-silent-while-connected-ceiling.jsonl`, increment 2) showed the belt rebuilding the session every 90s for the
   whole 23-minute silence — sixteen logins; about 117 over the real 2h56m scar — and never giving up: the watchdog's session
   ladder (60s doubling to the 30-minute `watchdogGraceCap`) is reset to zero whenever the rebuilt connection reports
   streaming ("the new session gets its full window") and again whenever the rebaselined markets read non-stale, so for a
   session that reports streaming and sends nothing the ladder never climbs; the playbook's "nothing retries forever" is
   broken in this one case. Not a rate-limit risk — the 61s `LoginRateGate` and the 5s floor hold, and IG's allowances are
   per-minute REST — but a design defeated by its reset condition. **Ruled:** the session ladder resets on the first tick
   after a rebuild (refined 2026-10-11: a tick from a market that was stale at the verdict — the doctrine review's finding 4,
   ruled and fixed below), not on the connection reporting streaming or the rebaseline; the session ladder gets its own cap,
   **10 minutes** (`Tuning.sessionGraceCap`, new); the per-market ladder keeps its 30-minute cap. Consequence: over the
   scar's 2h56m about 18 logins instead of ~117, and a recovery that needs a rebuild is caught within 10 minutes. T12's
   second belt change, beside ruling 3's raw-status event; the extended-scar fixture's acceptance expectations anchor on
   the fixed behaviour; a scenario on the harness is its exposing test (increment 3). The probe's second observation — a
   boot into a quiet but open pair costs one session rebuild at 90s — **accepted by Alex as fine** ("the market is dead so
   we are not missing anything"). The acceptance stands as Alex's ruling, but no fixture exercises it now: the dawn window as
   landed starts as NASDAQ wakes, so the final quiet-dawn test asserts no session verdict at all (`connect == [0]`, one DAX
   pair re-ask at 90s) — corrected 2026-10-10 at the doctrine review (finding 6).

**Increments — three, one PR:** **1 the rig in acceptance mode ✅ 2026-10-10 (commit `9a2b3c0`)** — the scar replay through
the real `Pump`, `PostgresStore` and `PostgresObservabilityStore` into a Testcontainers Postgres instead of the scripted
stores; the data invariants asserted as rows (exactly once; `bar_gaps` as recorded; no spurious remedy); gated behind a JUnit
tag and its own Gradle task, the `demoSmoke` pattern — built alone, proven on the scar before any export. · **2 the fixture
library ✅ 2026-10-10 (commit `8b07cb9`)** — planned as the one-command exporter wrapper and six or seven captured windows
from the prototype database (a session with Alex present: read-only selects over market data and the event log, never
strategy or OMS tables — G1), each fixture's header with its recorded/modelled sections; landed as **four** fixtures from
the prototype's `igtrader_demo` (market data only, G1), about 1 MB — `2026-08-04-silent-while-connected-ceiling.jsonl` (the
scar extended: 60s of health, 23 minutes of the silence), `2026-08-05-dax-thin-at-dawn.jsonl` (DAX silent 157s, 72s, 64s
while NASDAQ ticks — one silence over the 90s line, two under; the prototype resubscribed once and recorded `bar_gap` 2),
`2026-08-10-dax-quiet-at-dawn.jsonl` (NASDAQ wakes at the anchor, DAX silent 207s more, flag DEAL; the prototype resubscribed
twice and recorded `bar_gap` 4), `2026-09-23-busy-ten-minutes.jsonl` (4,384 ticks, 16 candles, no event recorded) — each
header carrying `recorded` and `modelled` sections (ruling 1); `scripts/export-replay.sh` the one-command exporter (the
prototype via its Docker container, tradebench via a psql URL; nothing machine-specific defaulted); the export session run
with Alex present 2026-10-10. Dropped, not modelled (ruling 2): the host-suspend windows (the record shows the host awake and
without network inside the gaps, and its `offline_seconds` do not match the tick gaps, so it cannot say how long the host
slept) and the weekend CLOSED → open transition (neither source stored the deal flag; our `MARKET_STATE_CHANGE` events do,
so a future exporter can join them). The `tradebench` branch of the script is unexercised until our own capture holds an
outage. The probe of each fixture surfaced ruling 4 (above) and the accepted boot-into-a-quiet-pair observation. ·
**3 expectations, the lane, the note, the status event, the session-ladder fix ✅ committed 2026-10-10 (commit `2dddbdc`)**
— planned as per-fixture expectations from the recorded events (the extended
scar's anchored on the fixed ladder; the dawn fixture's stating the one rebuild at 90s — as landed it does not: the window
starts as NASDAQ wakes and the test asserts no session verdict, `connect == [0]`; the accepted observation has no fixture, ruling 4
above), both modes green, a nightly/on-demand
CI lane, the field-manual note, the raw-status event (ruling 3) and the session-ladder fix with its harness scenario as the
exposing test (ruling 4). Built:

- **The session-ladder fix (ruling 4)** in `StalenessWatchdog`: the ladder closes only on data (`fedSinceVerdict`), not on the
  connection reporting streaming or the rebaseline; `Tuning.sessionGraceCap` = 10 minutes, new. Two `StalenessWatchdogTest`
  tests (the ladder climbs 90 → 210 → 450 → 930 → 1530 → 2130s; data closes it) and one harness scenario,
  `aSessionThatAnswersAndSendsNothingIsRebuiltOnTheLadderNotEveryNinetySeconds` (connects at 0, 149, 269, 509, 989, 1589s;
  never gives up). Three mutations killed: the connection resets the ladder again; the ladder resets whenever fewer than two
  are stale; data never closes it. D29 gains (5), dated 2026-10-10.
- **The raw-status event (ruling 3):** `EventType.CONNECTION_STATUS` (resilience, info); `Supervisor.applyStatus` records
  every raw transition before classifying it — and, through #9's console line, every status is now a log line too;
  `export-tradebench.sql` emits the recorded statuses as `status` lines and sets `serverAnswers` false when a window holds
  any; a new Testcontainers test, `ExportTradebenchSqlTest`, runs the Tradebench exporter end to end (rows in → a replay with
  the real sequence out), so the script's `tradebench` branch is no longer unexercised. D25 amended for the catalogue, dated
  2026-10-10. Two mutations killed: the raw row not recorded; the exporter leaving statuses out. Four existing tests
  re-anchored for the extra rows — two counts of refused writes during a DB outage rise by the status rows; two "only event"
  lists gain the boot's transition.
- **Acceptance expectations** for the four fixtures in `ReplayAcceptanceTest`: the scar to the ceiling
  (`theScarToTheCeilingCostsALoginEveryTenMinutesAtTheLimitAndNeverGivesUp`) — connects at 0, 151, 271, 511, 991s, four
  verdict rows, never gives up; DAX thin at dawn (`daxThinAtDawnEarnsOneResubscribeAndTheGapTheRecordShows`) — one DAX
  resubscribe at 233s (the prototype's own 05:08:53.662Z), `bar_gaps` 2 minutes from 05:08Z (the prototype's `missing_bars`
  2), NASDAQ untouched; a busy ten minutes (`aBusyTenMinutesLandsExactlyOnceWithNothingRemediedAndNothingRecorded`) — exactly
  once, nothing remedied, only the boot's status row and the two DEAL flags recorded; DAX quiet at dawn
  (`daxQuietAtDawnIsMarketSurgeryWhileNasdaqIsLeftAlone`) — written `@Disabled` at `2dddbdc` pending finding 1; re-enabled
  and green on the real data by finding 1's fix `318df94` (below): subscribes at 90, 90 — one DAX pair re-ask, none at 210.
- **The CI lane** `.github/workflows/replay-acceptance.yml`: nightly 03:17 UTC and on demand (`workflow_dispatch`); runs
  `./gradlew :market-data-service:replayAcceptance` and uploads the results.
- **Docs:** chapter 10 gains "The replay library (E1-T12)" (where it lives, the recorded/modelled rule, the exporter,
  acceptance mode and the lane); chapter 08's session-ladder paragraph carries ruling 4; the replay README's table names the
  acceptance tests.
- **A harness fix** — finding 2 (below): `ScenarioRunner.finish()` gives the pump its last turn.

Estimate unchanged at ≈ two sessions (the ticket's own), possibly three with the export session; roughly 1,000 lines of code
plus 2–3 MB of fixture data (the library landed at ~1 MB).

**Findings from the first acceptance runs (2026-10-10)** — both observed by probes in acceptance mode, not inferred:
1. **Finding 1 — ruled and fixed 2026-10-10 (`318df94`) — Alex: "proceed": a market returning from a long tick silence was
   judged bar-silent the instant its ticks resumed.** `StalenessWatchdog`'s bar stopwatch (`lastBar`) ran from boot, and the
   `BAR_SILENT_TICKS_FLOWING` rule fires when ticks flow and no candle has closed for 210s — so in the 2026-08-10 dawn
   replay DAX, silent 207s into the window, earned a second pair resubscribe at 210s, two seconds after its ticks returned
   (observed in acceptance mode: subscribes at 90, 90, 210, 210 against an expectation of 90, 90). With the real SDK that is
   a pair dropped and re-asked right as data returns — the first ticks after resumption are at risk. Claude's recommendation
   — rebase the bar stopwatch when a tick silence heals — was put to Alex as "fix it now in this increment, or leave the test
   disabled"; **ruled "proceed" (Alex, 2026-10-10)**, the recommendation taken. **The fix (`318df94`):** when a `TICK_SILENT`
   episode heals, `StalenessWatchdog.onTick` rebases the market's `lastBar` to the returning tick — no candle was owed while
   the ticks were gone — so a market back from a judged silence gets its own 210s before `BAR_SILENT_TICKS_FLOWING` can fire.
   Tests: one `StalenessWatchdogTest` unit test, `aMarketReturningFromAJudgedSilenceIsNotJudgedBarSilentAsItReturns` (DAX
   silent 29s → 230s, NASDAQ alive; the only remedy is the tick one at 119s), and the dawn fixture's acceptance expectation
   `daxQuietAtDawnIsMarketSurgeryWhileNasdaqIsLeftAlone` re-enabled and green on the real data (subscribes at 90, 90 — one
   DAX pair re-ask, none at 210). Mutation (no restart) turns both red; restored byte-identical. Chapter 08's healing rule
   carries the clause. The `Decision: (TBD)` is closed.
2. **Finding 2 — harness, fixed in this increment: a clock-ended run landed one tick short.** A replay whose last tick falls
   inside the pump's final idle sleep before the window's end landed one tick short (the busy and thin-dawn fixtures: written
   4400, landed 4399 — the busy fixture's 4,384 ticks and 16 candles). The pump wrote it, but a clock-ended run never gave the
   pump the flush its next idle cycle would have done. `ScenarioRunner.finish()` now gives the pump its last turn — drain,
   then flush, without that cycle's sleep so no sweep falls due past the window; a sink still down keeps its batch held.
   Mutation: no flush → both fixtures red. The T11 scar escaped it only because its window ends in silence.

**Doctrine review (2026-10-10) — pass-with-findings**, the pre-PR review over the whole branch (`1d09cc4..318df94`): one medium
(pre-existing on main, outside T12's DoD), six low, four nits. The small ones fixed on the branch (`7ebc19e`): the acceptance lane
pins `bar_gaps` rows; the exporter's no-statuses test gains its missing mutation; chapter 10's tuning table gains the
`sessionGraceCap` row; the workflow gets `permissions: contents: read` and `timeout-minutes: 30`; the stale anchor comment
60.056 → 60.584s; the exporter header's example command and the script's comment trued; finding 6 — stale board and plan text
("staged, not yet committed", "one open `Decision: (TBD)`", the dawn fixture "stating" observation 2) — is trued by this record.
Two findings were decisions for Alex — surfaced 2026-10-10, not enacted; **both ruled and fixed 2026-10-11** (`df028d1`, one
commit; `./gradlew build` 348 tests green, the acceptance lane 6/6; chapter 08 and D29 (5) carry both):
1. **Ruled and fixed 2026-10-11 — a market leaving a CLOSED/SUSPEND stand-down is judged bar-silent on the first sweep after
   its first tick** (review finding 1, medium; pre-existing on main — surfaced by the boundary question on T12's finding 1
   above). The finding-1 fix rebases the CHART clock only when a `TICK_SILENT` episode heals; a stood-down market has no
   episode by design (its verdicts are suppressed), and `onDealFlag` rebased nothing when the flag turned to DEAL — so every
   daily DAX break and every weekend open earned a spurious pair resubscribe exactly as the data returned, plus a
   `WATCHDOG_STALE` row per open. Observed by the reviewer with a scratch driver: DAX's last tick flagged CLOSED at 10s, NASDAQ
   alive, reopen at 3610s → `RESUBSCRIBE BAR_SILENT_TICKS_FLOWING` at 3610s. Fix: one line and one unit test — in `onTick`,
   also rebase `lastBar` when the market is stood down (the Supervisor feeds the tick before the flag, so the old flag is
   still in place), or rebase both clocks in `onDealFlag` on the suppressing → open transition. **Claude's recommendation:**
   fix it as finding 1 was, in this PR — the same defect family, and the epic's mission is that no streaming opportunity is
   missed; it is beyond the T12 DoD (G3), so Alex rules. **Ruled (Alex, 2026-10-11): "i take ur recommendation" → fixed.**
   `StalenessWatchdog.onDealFlag` starts the market's CHART clock (`lastBar`) at the suppressing → open transition — no
   candle was owed while it was closed, so its first tick back is no longer judged bar-silent and its pair re-asked for as the
   data returns. Unit test `aMarketLeavingItsStandDownIsNotJudgedBarSilentAsItReopens` (DAX CLOSED from 10s, reopening at
   3610s, NASDAQ alive — no remedy at all); mutation (the opening does not restart the clock) → red; restored byte-identical.
2. **Ruled and fixed 2026-10-11 — ruling 4 with three or more markets** (review finding 4, low). `fedSinceVerdict` was set by
   any market's tick; after a rebuild a live third market's first tick closed the session ladder, so two markets dead in a live
   three-market session would have been rebuilt every ~95s for ever — the storm ruling 4 fixed, in a configuration not yet
   deployed (two markets today). Within the ruling's letter ("the first tick after a rebuild"), against its intent. Candidate:
   close the ladder only on a tick from a market that was stale at the verdict; offered as not urgent — a TBD for the nod that
   adds a third market, or the cloud re-review. **Ruled (Alex, 2026-10-11):** he asked for a recommendation ("when there are
   several users, it will be easy to have sessions with more than two markets, i only run dax, but i know dad wants nasdaq and
   richard could run 3-5 or even more markets at once"); recommended fix now — the three-market session is the deployed case
   soon and the change is small — and taken. The session ladder closes only on data from a market that was stale at the
   verdict (`staleAtVerdict`): a live third market's ticks say nothing about the dead two; ruling 4's text above carries the
   refinement. Unit test `aLiveThirdMarketsTicksDoNotCloseTheSessionLadder` (DAX and NASDAQ dead, FTSE alive through every
   rebuild — verdicts at 90, 210, 450, 930, 1530s); mutation (any market's tick closes the ladder) → red; restored
   byte-identical.

**State (2026-10-11) — done.** All three increments (`9a2b3c0` · `8b07cb9` · `2dddbdc`), finding 1 (`318df94`), the doctrine
review's small findings (`7ebc19e`) and its two decisions (`df028d1`, 2026-10-11 — above) are on main: **PR #23
(`e1-t12-replay-acceptance` → `main`, https://github.com/amfshr/tradebench/pull/23) merged by Alex 2026-10-11 — GitHub stamps the
merge 2026-10-10T23:10:33Z, 00:10 in London — merge commit `9bae528`;** CI green on the PR head (`build` · `web` · GitGuardian);
the branch deleted. Commits as merged: `9a2b3c0` (1/3) · `8b07cb9` (2/3) · `2dddbdc` (3/3) · `318df94` (finding 1) · `7ebc19e`
(the review's small findings) · `df028d1` (the review's two decisions) · `16f45ad` (board). At the merge: `./gradlew build` 350
tests green (the acceptance suite out of the default lane), the acceptance lane 6/6 — `ReplayAcceptanceTest` through
Testcontainers, nothing `@Disabled`; `BeltScenariosTest` 24 scenarios including the ladder scenario; 14 mutations killed across
the ticket, restores byte-identical. **DoD met**, every clause: both modes green; expectations anchored on the recorded events
(the `recorded`/`modelled` headers, ruling 1); the exporter documented (`scripts/export-replay.sh`, both SQL headers, the replay
README) and its `tradebench` branch exercised by `ExportTradebenchSqlTest`; the suite on demand
(`./gradlew :market-data-service:replayAcceptance`) and in its lane (`replay-acceptance.yml`, nightly 03:17 UTC + dispatch);
chapter 10 "The replay library (E1-T12)"; raw status transitions as `connection_status` events (ruling 3; D25 amended); the
session ladder on data from a market stale at the verdict, capped at 10 minutes (ruling 4, refined; D29 (5)). The board's Done
history carries the entry (tagged E1-T12). **T12 ✅ complete 2026-10-11.**

**Sequencing (Alex, 2026-10-08, standing):** T11 (✅ PR #16, merged 2026-10-08) → T10 A2 as scenarios (✅ PR #17,
merged 2026-10-09) → T10 B as scenarios (✅ PR #19, merged 2026-10-10) → T10 C (✅ PR #20, merged 2026-10-10 — T10 ✅ complete) → **T12 (✅ PR #23, merged 2026-10-11 — T12 ✅ complete)** → **the belt's single cloud re-review — ✅ run 2026-10-11, PASS-WITH-FINDINGS**: both its gates were met
(T10 § close-out ruling — every T10 finding resolved, T12's replay acceptance green and merged; Alex's 2026-10-09 clarification named only T10 — T12 before the re-review confirmed by Alex 2026-10-10);
a review-only PR with base pinned at `ee35f9b` and head = main, as PR #14 was — draft **PR #24** (`review/belt-after-t12` → `review-base/ee35f9b`; closed 2026-10-11, branches deleted); the brief at `.claude/reviews/2026-10-11-belt-re-review-brief.md`; Alex ran `/code-review ultra 24` in the cloud review session; the record `.claude/reviews/2026-10-11-belt-re-review.md` — 20 findings, the 33 fixes re-traced and found sound; its ruling on the ladder family (T13 § ruling 1: the session ladder is time-decayed, not data-reset) supersedes this ticket's ruling 4 and its 2026-10-11 refinement
→ **E1-T13 the re-review's fixes (✅ PR #25, merged 2026-10-11 — the gate's conditions; T13 §)** → **T6 (next)**.

**Cross-references:** G1 (market data only — never strategy content) · P8 · E1-T6 (the heal consumes these
bar-gap windows) · E1-T8 (the live-tier acceptance this does not replace) · Field Manual ch. 10 ·
`ig-client/build.gradle.kts` (the `demoSmoke` gating pattern).

## T13 — The re-review's fixes: the ladder family, the Supervisor's latent paths, the lock across a held outage ✅ (ticketed 2026-10-11; started 2026-10-11; done 2026-10-11 — PR #25, merged by Alex, merge `287e14e` — complete)

**Type** build · **Branch** `e1-t13-re-review-fixes` (cut from main `45ffb46`, 2026-10-11; merged from it, PR #25 → `main`, 2026-10-11 — branch deleted) · **Started** 2026-10-11 · **Blocked by** —

**Goal:** every finding the belt's cloud re-review says must be fixed before E1-T6, fixed — each with an executed exposing
test and a killed mutation, the evidence the review could only trace — and the two rulings the review needed, taken as Claude
recommended and recorded. The belt then goes to T6, and to production, with a review record that has no open condition
(Alex, 2026-10-11: keen to finish the belt and monitor it in production).

**Source of truth per finding:** `.claude/reviews/2026-10-11-belt-re-review.md` (committed `45ffb46`) — the cloud re-review of
**PR #24** (`review-base/ee35f9b` → `review/belt-after-t12` at `d8ca9de`; 170 files, +25,912/−749; PRs #11–#13, #15–#17,
#19–#23), run by Alex as `/code-review ultra 24` on 2026-10-11 against the brief at
`.claude/reviews/2026-10-11-belt-re-review-brief.md`. **Gate verdict PASS-WITH-FINDINGS.** 20 findings — 2 high (1, 2), 10 medium
(3–12), 8 low (13–20); CONFIRMED unless marked PLAUSIBLE (2, 15, 16, 13 (e) and parts of 20 — the Java 25 toolchain could not be
provisioned in the review environment and the Lightstreamer javadoc was unreachable, so every verdict is by trace with lines quoted
and no mutation was executed there); the 33 fixes of the PR #14 review re-traced and found sound, letter and risk. This plan cites
finding numbers and does not restate the file. **The gate's conditions:** fixed before T6 — 1, 3, 4, 5, 7, 8 and the policy-table
docs lines in 12 (a)–(e), (g), (h); rulings before T6 — 2 and 6 (3, 5 and 6 as one family); everything else rides a later ticket.
**Triage (Alex, 2026-10-11): "proceed with your recommendations… make the ticket and do the fixes"** — this ticket; the deferred
findings are backlog B11–B15 (below). PR #24 closed 2026-10-11 and its two branches deleted once the record was saved.

**Rulings (Alex, 2026-10-11, on Claude's recommendation) — two; this ticket records both in the decision log:**
1. **The session ladder is time-decayed, not data-reset** (findings 3, 5, 6 — one decision, as the review asked). A verdict's
   doubled grace is kept until the grace and a whole `sessionGraceCap` (10 minutes) have passed with no further verdict — the
   horizon is **grace + cap** after a verdict, as the code and D29 (5) have it (this text first read "`sessionGraceCap` passes";
   corrected at the doctrine review, finding 6) — then the ladder forgets; data no longer resets it at all. This supersedes T12 ruling 4's "closes on the first tick after a rebuild" (2026-10-10) and its 2026-10-11
   "stale at the verdict" refinement — both become unnecessary; D29 (5) is amended, dated. **Why not the per-data-event decay the
   review sketched (finding 6's "halve on data"):** halving the grace on each data arrival does not reach "≤ 1 rebuild per cap" for
   silences longer than the decayed grace — a pair ticking every 200s still earns a verdict per silence; time-decay does: a
   thin-but-open pair converges to one rebuild per 10 minutes, a fully mute session keeps the 90 → 210 → 450 → 930 → 1530s climb
   (grace + `sessionGraceCap` the forgetting horizon, so a new verdict inside it climbs on), and a genuinely healthy 10 minutes resets the
   ladder for the next real outage. Finding 5 (a sealed bar closing the ladder) and low 16 (a subscribe snapshot counting as data)
   become moot by the same change — there is no data door left. **Finding 3, the per-market half of the family:** a market's
   per-market episode (its grace, its `resubscribesUsed`) survives the rebuild it caused — `onConnection(true)` rebaselines the
   stopwatches but no longer discards episodes; healing stays same-kind via `healIf` — so the per-market ladder climbs 510 → 990
   across a rebuild, as chapter 08 promises and the review found unreachable.
2. **The escalator accrues time-not-streaming** (finding 2 — PLAUSIBLE on the SDK's status lifecycle, confirmed line by line on our
   code). `StuckSubstateEscalator`'s substate clock is cleared only by a streaming status (D27 (3)'s one-streaming rule,
   `ReconnectClassifier.isStreaming`) or a bare `DISCONNECTED`, so `CONNECTING` / `CONNECTED:STREAM-SENSING` / `STALLED` cycles and
   a boot hang are rebuilt by the 120s rung instead of being watched by nothing before the first rebuild. Cheap, and it closes the
   boot specimen too; the `CONNECTION_STATUS` rows the belt now records will show the real cadence at the first endpoint outage.

**Increments — four, one PR:**
1. **The ladder family** (findings 3, 5, 6 — ruling 1). `StalenessWatchdog`: the session grace decays by time, not by data; the data
   door (`fedSinceVerdict` / `staleAtVerdict`, the bar's `fed()`) is no longer a reset path; per-market episodes kept across
   `onConnection(true)`. Tests — watchdog unit tests: the thin pair (ticks every ~200s → one rebuild per cap, not one per silence);
   the mute session unchanged (90 → 210 → 450 → 930 → 1530s); the per-market ladder climbing 510 → 990 across a rebuild (finding 3's
   exposing shape — `oneMarketGoneSilent…` run past its first rebuild with `serverAnswers`, the second REBUILD at 510 + 960, not
   510 + 450); the 10-minute reset (a healthy 10 minutes, then a fresh outage starts at base) — and a harness scenario; the T12 tests
   pinning the data reset (`theSessionLadderClosesOnTheFirstTickAfterARebuild`, `aLiveThirdMarketsTicksDoNotCloseTheSessionLadder`)
   re-anchored or retired to the ruling. Chapter 08's session-ladder paragraph and D29 (5) updated.
2. **The Supervisor's latent paths** (findings 4, 7, 8). The rejudge loop stops when a rebuild has already cleared the held verdicts
   (a null held verdict or `gaveUp` ends the loop — no NPE → `FEED_DEAD{fatal}` crash loop); a death latch (`deadAt`/`deadDetail`) is
   cleared by any rebuild that runs, not only the `CONNECTION_DEAD` arm (no second spurious rebuild); a paced-out witness `Rebuild` —
   the refused-unsubscribe case included — is latched (`pendingRebuild`) and re-asked each sweep, as the death latch is. *The
   `unsubscribe_refused` detail marker this text named was **not implemented** (recorded at the doctrine review, finding 6): the
   Rebuild arm does not know its caller, and the `MARKET_QUARANTINED` row for the same epic in the same second already identifies
   a refused-unsubscribe rebuild.* Tests in `SupervisorTest` (findings 7 and 8's mutation tests as the review wrote them) and `BeltScenariosTest` (a
   two-bad-epics scenario — both markets rejected on every attempt — one rebuild at ~32s and no `FEED_DEAD`).
3. **The lock across a held outage and the escalator's middle states** (findings 1, 2). `SingleInstanceLock.verify()` on each
   heartbeat from `Main` — **built as:** a live session still holds its lock (HELD); a dead session is replaced by a fresh one that
   takes the lock again (REACQUIRED); exit 1 loud **only when refused** — another instance took the lock meanwhile; UNVERIFIABLE
   while the database is unreachable **continues and is asked again** (nobody can take the lock from a database that is down; an
   exit would drop what the sink holds) — `SessionSource` the one-method seam. *Not the "exit 1 if the session is gone" this text
   first planned; the divergence recorded at the doctrine review (finding 6) and reasoned in D28's 2026-10-11 amendment and
   foundations chapter 06.* The `SingleInstanceLockTest` (Testcontainers) **terminates the holder's backend with
   `pg_terminate_backend`** rather than restarting the database, and asserts HELD → REACQUIRED, a refusal, and UNVERIFIABLE →
   REACQUIRED; D28 and chapter 10 "When the database fails" say what happens to the lock across a held outage. The escalator per ruling 2, with two harness scenarios:
   `WILL_RETRY`/`CONNECTING` alternating every 4s → a rebuild by 120s; a boot into `STREAM-SENSING` held 300s → a rebuild; chapter 10's
   table gains the middle-state row.
4. **Docs truth** (finding 12 (a)–(e), (g), (h); the nits (f), (i), (j) and 20 (g)). The named chapter lines — ch. 10, 08, 05, 04, 07,
   foundations 02/03, `docs/design/observability-and-data-model.md`, D25's amendment — and the `StreamControl` / `IgStreamControl`
   javadocs brought to the code as merged.

**Deferred to the backlog (the review's "can ride a later ticket"):** **B11** recovery accounting — 9, 10, 17, the inputs to the open
`boolean recover()` decision; **B12** harness hygiene — 11, 14; **B13** replay curation — 13; **B14** the session verdict's `≥ 2` for
N > 2 markets — 15; **B15** the remaining lows — 18, 19, 20 (a)–(h) ((g) is the javadoc nit increment 4 takes as 12 (j)), and 16,
moot once increment 1 lands. 20 (i) — the G1 note on PR #24's own diff page — is closed by the PR's closure and its branches' deletion.

**Not in scope:** new policy beyond the two rulings; the detectors' numbers; anything in B11–B15.

**DoD:** every finding above fixed with its exposing test and a killed mutation (G5 — the review could only trace, so this ticket
supplies the executed evidence); the two rulings recorded (D29 (5) amended; D27/D28 touched where named); `./gradlew build` and the
acceptance lane green; doctrine review before the PR; T6 may start on the merge.

**DoD — met at the merge (2026-10-11):** ✅ every finding fixed with its exposing test and a killed mutation — 17 mutations (① 3 · ② 4 ·
③ 6 · ⑤ 4), each listed in its commit message with the tests it turned red, restores byte-identical · ✅ the two rulings recorded — D29 (5)
amended (ruling 1), D27 (3) amended (ruling 2, `4a44188`); D28 amended (the lock across a held outage; (6) for `connectTimeout`), D25's
amendment trued (④) · ✅ `./gradlew build` green, 372 tests (main 353 → +19); the acceptance lane `replayAcceptance` 6/6; docs site 65/65 ·
✅ doctrine review before the PR (2026-10-11, pass-with-findings — eight, none blocking, fixed on-branch in ⑤) · ✅ CI green on the PR
head (`build`, `web`, GitGuardian) · T6 starts now.

**Merged — ✅ done 2026-10-11: PR #25 (`e1-t13-re-review-fixes` → `main`; opened 2026-10-11, GitHub stamps 16:16Z; merged by Alex,
GitHub stamps the merge 17:41Z — merge `287e14e`; CI green on the PR head — `build`, `web`, GitGuardian; the branch deleted); T6 starts
now.** Commits as merged, in
order: `319b52c` **①** the ladder family (findings 3, 5, 16; ruling 1 closes 6 — `StalenessWatchdog`'s session grace decays on time,
`fedSinceVerdict`/`staleAtVerdict`/`fed()` gone; `onConnection(true)` rebaselines the stopwatches but keeps each market's episode;
scenario: a dead market's ladder climbs across the rebuild it earned, connects 0, 509, 989) · `e46f5cd` board (the ticket) ·
`7167b36` **②** the Supervisor's latent paths (4, 7, 8 — the rejudge loop breaks at the first verdict whose held record a rebuild
reset; `rebuild()` clears the death latch and the new `pendingRebuild` latch once pacing passes; `rebuildOrLatch` re-asks a
paced-out Rebuild verdict; scenario: every market rejected → connects 0, 31, 63, 95, no exit) · `859ca56` **③** the escalator's
clock and the lock (2, 1 — `StuckSubstateEscalator` measures time-not-streaming, cleared only by a streaming status or a bare
`DISCONNECTED`, the threshold following the last retry substate seen; scenarios: the retry cycle through `CONNECTING` → connects
0, 130, 254, a boot into `STREAM-SENSING` → 0, 120; `SingleInstanceLock.verify()` as built above, four Testcontainers tests) ·
`9ecea0a` **④** docs (12 (a)–(j), 20 (g) — the chapters, D25's amendment and the two `rebuild()` javadocs true to the code) ·
`4a44188` D27 (3) amended for ruling 2 · `a276b62` **⑤** the doctrine review's findings · `a103050` board (the record at PR). **Doctrine review (in-session agent,
2026-10-11): pass-with-findings — eight, none blocking, G1 leak check clean**; fixed on-branch in ⑤: (1) the escalator threshold
pinned in its other direction (TRYING-RECOVERY → WILL-RETRY shortens to 120); (2) the ladder's decay horizon pinned at exact equality
(stale exactly at grace + cap → judged at base, the next verdict 120 on); (3) the rejudge loop's `|| gaveUp` guard tested — it is
behavioural, not defensive as commit ② said: the ceiling path returns before the held verdicts are cleared; (4)
`SingleInstanceLock.lock()` closes a session whose lock query failed (before: a leaked raw connection per heartbeat of a wedged
outage), with a proxied-connection test; (5) `connectTimeout` = `Database.CONNECTION_TIMEOUT` on every raw connect — chapter 10's
60s row and D28 (6) updated; (6) the plan-text divergences, recorded above in rulings 1 and increments 2–3; (7) chapter 02 counts
six threads; (8) two comment nits. Also added: a console line when a paced-out verdict is superseded by the one already latched
(first-wins keeps the earliest ask's row — accepted as unpinned; the remedy is identical either way). The review's judgment 1 — the
`Main.verifyLock` wiring is untested (three lines, the same shape as the thread-alive exits beside it; the lock's logic and all three
standings plus the refusal are tested on a real Postgres) — is backlog **B15**: a testable `heartbeat()` on `CaptureAssembly` taking
the lock as a port, to ride E1-T7. **Evidence:** every behavioural test mutation-verified (applied → red → restored byte-identical) —
① 3 · ② 4 · ③ 6 · ⑤ 4 mutations listed in the commit messages, each with the tests it turned red; `./gradlew build` green, 372 tests
(main 353 → +19); `replayAcceptance` 6/6 on the branch after ③; docs site 65/65 (the PR body's figures, 2026-10-11). **Accepted by the
merge (Alex, 2026-10-11):** the one in-ticket policy choice — UNVERIFIABLE continues rather than exits while the database is down (nobody can take
the lock from a down database; an exit would drop what the sink holds) — logged in D28's 2026-10-11 amendment and flagged for his
conscious acceptance at the merge; he merged with it.

**Estimate:** ≈ one session, possibly two — the lock test (a database restart under Testcontainers) and the escalator scenarios are
the larger pieces. *Actual: one session — ticketed, built, reviewed, PR'd and merged 2026-10-11.*

**Sequencing:** T12 (✅ PR #23, merged 2026-10-11) → the belt's single cloud re-review (✅ run 2026-10-11, PASS-WITH-FINDINGS) →
**T13 — ✅ merged 2026-10-11, PR #25 (merge `287e14e`)** → **E1-T6 (next)**.

**Cross-references:** `.claude/reviews/2026-10-11-belt-re-review.md` (the findings; the source of truth) ·
`.claude/reviews/2026-10-11-belt-re-review-brief.md` (what was asked) · D27 (3) (the one-streaming rule, now the escalator's clock
too) · D28 (Tier 1's hold — gains the lock's fate across a held outage) · D29 (5) (amended by ruling 1) · T10 § close-out ruling ·
T12 § ruling 4 (superseded by ruling 1) · P9 (the lock is a fail-closed guard) · IG playbook §7 (single-instance discipline) · Field
Manual ch. 08 (the ladders), ch. 10 (the failure playbook) · backlog B11–B15.

## T14 — The platform user ✅ (born 2026-10-15 from the design session — R10, D31; sequenced before T6; started 2026-10-16; done 2026-10-16 — PR #26, merged by Alex, merge `b61b740` — complete)

**Type** build · **Branch** `e1-t14-platform-user` (cut from main `acf0bd8`, 2026-10-16; merged from it, PR #26 → `main`, 2026-10-16 — branch deleted) · **Started** 2026-10-16 · **Blocked by** —

**Why (R10, D31):** the deployed collector persists rows under the admin-owned platform tier —
PRD §7's platform-provided datasets every user sees — so the tier's owner is the user **`platform`**,
not `default-user`. The rename happens **now, before the first production rows** (T7's deploy this
weekend): after it, a rename is a migration over live rows. `TRADEBENCH_USER` names the owner per
instance (B1's plan — its gap 2, closed here); admin is Alex, mapped at login in `control-service`
(E9-T2). Supersedes PRD §2's `default-user` phrasing.

**Sequencing — the `board-steward`'s call, recorded so it can be re-ruled:** its own small PR,
**before T6 starts**, rather than T6's first increment: it needs no nod (R10 is ruled), lands in an
hour, and T6's fixtures are then born under `platform` — fewer files for the rename to touch and T6's
branch stays about heal + archive. The hard constraint is only "before T7's first production rows";
T6's nod on 2026-10-16 does not wait for it. Branch `e1-t14-platform-user`, cut from `main` at `acf0bd8` on
2026-10-16.

**Started 2026-10-16 — no nod held (R10/D31 ruled it; the ticket is mechanical).** Built as one small PR
on `e1-t14-platform-user`: a new migration `V3__platform_user.sql` renaming the seed in place; `Main` reads
`TRADEBENCH_USER` through `required()` — no code default — with its failure-mode test; the test fixtures,
`scripts/export-replay.sh` (**`TRADEBENCH_USER`, required** — refined at start from the `TRADEBENCH_USER_NAME`
default named under Surfaces), `.env.example` and the live docs follow. **B10 is not folded in** — Alex has not
ruled it; it stays in `backlog.md`.

**Surfaces (verified 2026-10-15 by `git grep default-user`):**
- `market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/app/Main.java` line 53 —
  `private static final String USER = "default-user";` → read `TRADEBENCH_USER` with the same
  `required()` discipline as the other env vars: **no code default** (CLAUDE.md config discipline;
  G1). An unknown name still refuses at startup via `Jdbc.lookupId` ("schema seeds are the source of
  truth") — B10's unpinned path, the natural rider for this ticket if Alex wants it.
- `V1__baseline.sql` (the seed `INSERT INTO users (name) VALUES ('default-user')`) and
  `V2__observability.sql` (a lookup by that name at migration time) are **immutable** under Flyway's
  checksum — the rename is a **new migration** (`UPDATE users SET name = 'platform' WHERE name =
  'default-user'`): the row's id is unchanged, so nothing keyed by `user_id` moves and the constraints
  hold. The generated schema render and the drift gate (T4) follow.
- Tests and fixtures: `scenario/PostgresStores`, `store/PostgresStoreTest`,
  `store/PostgresObservabilityStoreTest`, `store/JsonlStoreTest`, `scenario/ExportTradebenchSqlTest`.
- `scripts/export-replay.sh` — the `TRADEBENCH_USER_NAME` default.
- `.env.example` gains `TRADEBENCH_USER` (a synthetic value, G1); the live docs that name
  `default-user` — `docs/design/architecture/README.md`, `docs/design/observability-and-data-model.md`,
  Field Manual ch. 05, `docs/product/overview.md`, `CLAUDE.md`'s "runs as `default-user`" line —
  updated; dated records (decisions, session records, the Done history, backlog captures) keep theirs.

**Tests (as built — trued at the close-out 2026-10-16):** `Main` started without `TRADEBENCH_USER` refuses
loud (`MainTest`, failure-mode — mutations: restore a code default → red; read the wrong key → both
`MainTest` tests red). **The write-then-migrate test planned here was not built:** `PlatformUserSeedTest`
checks the renamed seed after a fresh migration run, and the live-rows case is covered by the 17 store tests
(all run under `platform` — a no-op `V3` turns them and the seed test red) plus the SQL's semantics — the
`UPDATE` touches only `name`, and every table references `users.id`, so no row keyed by `user_id` moves.
Recorded at the doctrine review.

**DoD:**
- [x] no `default-user` literal left in code, the live seed, tests, scripts or the live docs — `V1`/`V2`
  keep theirs (immutable under the checksum); `V3__platform_user.sql` renames the seed in place
- [x] `TRADEBENCH_USER` required with no code default — a `Main` started without it refuses loud
  (failure-mode test, mutation-verified)
- [x] the schema render + drift gate green (unchanged)
- [x] `./gradlew build` green — 375 tests (+3)
- [x] merged before T7's first production rows — T7 has not run

**Merged 2026-10-16 — PR #26** (`e1-t14-platform-user` → `main`; merged by Alex — GitHub stamps
2026-10-16T19:02:47Z — merge `b61b740`; CI green — `build`, `web`, GitGuardian; the branch deleted locally
and on origin). Commits as merged: `32f5cd5` (the migration; `Main` via `required()`; fixtures,
`scripts/export-replay.sh`, `.env.example`, the live docs) · `2eb4441` (board) · `d767af0` (the doctrine
review's fixes — `export-replay.sh` checks `TRADEBENCH_USER` before its pipeline, where the redirection
would have truncated `--out`; `run-capture.sh`'s required list; the component doc and the secrets spec
name the variable; `MainTest` uses a synthetic owner). Evidence: 3 mutations killed; docs site 65/65; the
doctrine review pass-with-findings, four fixed on-branch; G1 clean. Closes backlog B1's gap 2. **B10 not
folded in** — it stays in `backlog.md`. Its close-out the Done history entry tagged E1-T14.

## T15 — The first live weekend's three findings ✅ (born and started 2026-10-18; done 2026-10-18 — PR #29, merged by Alex, merge `d69cdf1` — complete; it unblocked T7's deploy)

**Type** build · **Branch** `e1-t15-first-weekend-findings` (merged from it, PR #29 → `main`, 2026-10-18 — branch deleted 2026-10-30) · **Started** 2026-10-18 · **Blocked by** —

**Source.** The local collector's own database, which ran the pre-T6 main build (schema V3) from Fri 2026-10-16 19:23 UTC; Alex
asked to look at it. Every figure below was observed by query and is quoted. Each finding is an **observation with an open
cause** — none is a diagnosed defect (observe before recording). **Alex ruled on 2026-10-18 that the first production deploy
waits for this ticket:** "will happily spend today fixing these issues before pushing to prod — that is my decision".

**Finding 1 — the watchdog does not stand down for IG's weekend flags.**
- At the Friday close (2026-10-16 21:00:00Z), `market_state_change` rows show DAX's flag going to `CALL`, then `EDIT`.
- The last tick was at 21:18:24Z.
- From 21:01:31Z Friday to 22:04:12Z Saturday there are 503 `watchdog_stale` rows, all resubscribes (`TICK_SILENT`), 90.3 s
  apart while the host was awake, and never a rebuild. The database went away on Sat 22:05Z. (Trued 2026-10-18 from the
  query; the "504" and "about 40 an hour" first written here were approximate.)
- `StalenessWatchdog`'s `SUPPRESSING_FLAGS` is `CLOSED` and `SUSPEND` only.
- The heal is not affected: T6 treats only `DEAL` as open.

**Finding 2 — two silent-while-connected stretches drew no watchdog verdict.**
- First stretch: ticks stopped at about 19:40Z. A 145-tick burst in the 19:49 minute, then nothing until 20:05Z.
- Second stretch: from about 20:30Z to 20:47Z, with one burst at 20:39.
- `connection_status` read `CONNECTED:WS-STREAMING` throughout. Zero `watchdog_stale` rows in either window.
- Each stretch ended at a Lightstreamer server-side reconnect: `DISCONNECTED:TRYING-RECOVERY`, then streaming again at 19:49:06,
  20:05:41, 20:39:06 and 20:47:11.
- `bar_gap` rows were recorded: 26 minutes (19:39–20:04) and 17 minutes (20:30–20:46).

**Finding 3 — the live tick counter is ahead of the stored rows.**
- `capture_status.ticks_total` is 4,613 since the boot at 19:23:06Z; 3,967 tick rows are stored for that span.
- `dropped_ticks` is 0 and `db_pending` is 0.
- **Hypothesis, unverified:** a resubscribe or reconnect snapshot re-sends the last tick — counted live, collapsed by the tick
  table's dedupe. If so, the same repeated tick may reset the watchdog's episode, which would be why finding 1 never backed off
  past 90 s.

**Plan — four phases; implementation only after the nod.**
- **A — fixtures:**
  - Extend `scripts/export-replay.sh`'s Tradebench query (`replays/export-tradebench.sql`) to carry the `market_state_change`
    flags. Today it omits the deal flag, and the rig defaults ticks to `DEAL`.
  - Export three windows from the local database: the Friday close (~20:55–21:30Z), the first silence (~19:36–20:10Z) and the
    second (~20:26–20:50Z).
  - Market data and statuses only, with no instance name (G1).
- **B — observe:**
  - Run each fixture on the T12 rig in acceptance mode and set its output beside the production rows.
  - Expected divergence for finding 2: the stored record has no ticks in the silence, so the rig should judge it silent at ~90 s.
    If it does, the live process saw updates the database did not keep, and the database alone cannot say what they were.
  - Then a raw-arrival capture is needed — **a decision for Alex**: a diagnostic tap logging each raw update and its arrival time,
    run on the live market when it reopens.
- **C — design nod (D13):** the findings written up with their evidence, and the rulings proposed:
  - which IG flags stand the watchdog down (the recommendation: everything except `DEAL`, matching T6);
  - whether a snapshot's repeated tick counts as fresh evidence (the recommendation: no);
  - finding 2's remedy, once its cause is known.
- **D — build:** fixes, tests and mutations; doctrine review; the PR; Alex merges; then `v0.1.0` and T7's deploy.

**DoD:**
- Each finding is reproduced or explained from a fixture, and the actual behaviour quoted, before any fix is designed.
- Each fix is ruled at a design nod (D13).
- Each fix has an exposing test and a killed mutation.
- Doctrine review before the PR. `./gradlew build` and `replayAcceptance` green.
- After the merge: the first release tag and T7's deploy.

**In review (2026-10-18).** PR #29.
- **Rulings (Alex, 2026-10-18, "can we go with your recommendations pls") → D35:**
  1. Dealing is `DEAL`, `DEALNOEDIT` or `CLOSINGSONLY`. Every other known flag stands the watchdog down and closes the heal's
     minute. An unknown flag counts as dealing (P9). One definition, `ig.stream.DealFlag`.
  2. A snapshot's repeated tick is not news. A tick counts as fresh only if IG's timestamp moved on, or its prices changed at
     the same instant. Every arrival still counts as an update, which re-teaches the flag after a re-ask, ordered by the update
     count taken before the new subscription went out.
  3. Finding 2 needs no code: the host was suspended, and the Mac's power log matches each silence to the second.
- **Commits:** `0899c2a` phase A — the fixtures, and the exporter carries the deal flag · `2331fc2` the fixes, 12 mutations ·
  `aacdcc6` the doctrine review's findings, 2 mutations.
- **Doctrine review 2026-10-18:** PASS-WITH-FINDINGS, none blocking, G1 clean. Findings 1–5 and 7 fixed in `aacdcc6`;
  finding 6 (a CHART snapshot may heal a bar-silent episode; unobserved) → backlog B19.
- **Phase B, recorded:** the reconnect rows after a host suspension read `hostSlept:false` → backlog B20 (cosmetic).
- **Evidence** (as reported in the commits; not re-run for this record): `./gradlew build` 476 tests; `replayAcceptance` 9/9;
  docs site 65/65. 17 mutations in all: 3 in phase A, 12, then 2.
- **Next:** PR #29 opened 2026-10-18; Alex merges; then `v0.1.0` and T7's deploy.

**Merged (2026-10-18) — done.** PR #29 merged by Alex — GitHub stamps 2026-10-18T14:45:53Z — merge `d69cdf1`. CI green on the PR head:
`build`, `web` and GitGuardian passed. The branch `e1-t15-first-weekend-findings` was deleted 2026-10-30, locally and on origin.
- **DoD:** met — the findings reproduced or explained from fixtures; the fixes ruled (D35), each with an exposing test and a killed mutation;
  doctrine review before the PR; `./gradlew build` and `replayAcceptance` green. Its last item — the first release tag and T7's deploy — is T7's.
- **Deferred:** backlog B19 (a CHART snapshot) and B20 (the reconnect row's host-sleep label).
- **Next:** T7's first deploy, by the runbook §1 (the T7 § "Unblocked (2026-10-18)"). Its close-out is the Done history entry tagged E1-T15.

## T16 — The collector's metrics and its Grafana dashboards ✅ (done 2026-10-31 — PR #32, merged by Alex, merge `16ac140`; `v0.2.0` deployed 2026-10-31; started 2026-10-30; the design nod held 2026-10-30, Alex — D13; born 2026-10-19 — complete; closes E1)

**Type** build · **Branch** `e1-t16-metrics-and-dashboards` (cut from main `d2d39fa`, 2026-10-30) · **Started** 2026-10-30 · **Blocked by** —

**Source.** Alex's ask, 2026-10-19: "make a ticket for all of the dashboard work, and when we do that we can do any code
changes to emit appropriate metrics, the idea being that I can simply view a dashboard to see the performance and the domain
stuff like bar counts per market/user and healed etc." Nothing blocks it: T7 deployed the telemetry pipeline (the agent, the
OTLP export, Grafana Cloud).

**What exists today** (observed through the Grafana MCP access, 2026-10-19):
- The agent's JVM metrics, `db_client_connections_*` and `http_client_*` by server address — IG REST, IG stream, hc-ping.
- The Loki stream `service_name=market-data-service`, with `deployment_environment` and `service_instance_id`.
- A heartbeat line every minute, parseable with LogQL; the `belt <KIND>` lines (D35's log kinds).
- No domain metrics. Only Grafana Cloud's built-in dashboards.

**Scope.**
1. **Domain metrics from the collector** — through the OpenTelemetry API, which the agent already attached in the container
   bridges (D33). No Micrometer and no Spring (D6 as amended).
   - The set already ruled in `docs/design/observability-and-data-model.md` § "Metrics (Micrometer) + the Grafana/DIY split
     (R3)": **counters** — ticks, bars, ticks dropped, malformed updates, events written, publish failures, reconnects, gaps
     detected; **gauges** — tick age, bar age, queue pending, pacer budget remaining; **timers** — write latency, heal duration.
   - Plus the heal's own outcomes, which the spec names only as "later": minutes healed, gaps closed per outcome, heal and
     archive runs by outcome, IG allowance remaining.
   - **The gap between consecutive ticks** (added 2026-10-19, Alex), a histogram per market, readable by hour of day. It
     is evidence beside B24 (whose own evidence now comes from the Parquet archive, 2026-10-30): how long a market's normal quiet stretches really are, overnight and in session.
   - Dimensions: market (the epic), user and source (CLAUDE.md — every schema and API). The instance comes from the resource
     attribute.
   - **In-ticket decision for the nod:** the metric names and the OTel instrument kinds — ruled 2026-10-30 (the nod below).
2. **Dashboards as code** — JSON in the repository under `deploy/grafana/`, pushed to the stack through the Grafana MCP access
   (a `claude-code` Editor service account, configured in Alex's user-scope Claude config, not in the repo). One folder,
   "Tradebench". Two dashboards:
   - **Collector — operations:** the evening check on one screen — heartbeat present, ticks and bars per minute,
     dropped/failures, belt verdicts and reconnects by kind — **resubscribes shown as routine market surgery, apart from
     rebuilds, escalations and failures, which are what stand out** (Alex, 2026-10-19: the overnight resubscribes read as
     noise) — connection status, outbound IG/healthchecks.io calls, the JVM,
     the DB pool, warning and error logs. It can be built from logs alone before the metrics land.
   - **Collector — domain:** bars and ticks per market and per user over time, gaps detected and healed, heal and archive
     runs by outcome, IG allowance, and the tick-gap distribution by hour of day.
3. **No Grafana alert rules.** Alerting belongs to E9 (D30); healthchecks.io covers the box dying.

**Decision: the R3 boundary — ruled 2026-10-30 (the nod below, ruling (a)).** Under D25 R3, Grafana owns trends and the platform app owns record views (the coverage
map, gap lists, the catalogue). This ticket is trends only. Whether any record view should also appear in Grafana is Alex's
call at the nod — not to be built past.

**Notes from the first production week (2026-10-25):**
- **Gap totals double-count overlapping rows.** The stream's gap detector recorded the weekend span as one row (Fri 2026-10-16 21:00Z → Sun 22:01Z, 2,942 minutes) while the heal recorded the same span per day (180 + 720 + 720 + 720 + 347). The data is right; a sum of `missing_minutes` overstates distinct minutes by ~2,700. A gaps metric must count distinct minutes, or the overlap must be prevented at the source — an in-ticket decision (ruled 2026-10-30: an `origin` label, not merging — the nod below).
- **Unobserved closed minutes read `tickless_at_source`**, not closed: with no flag on record for minutes the box never watched, "IG has nothing" is the honest label. The domain dashboard should show the outcome split so a weekend before first boot does not read as a data problem.
- **The IG historical allowance is drawn by something else on the key.** The heal spent 0 points all week, yet `allowanceRemaining` fell 9,957 → 8,484 before the weekly reset (9,964) — almost certainly the Python prototype on the same key (D16). The allowance gauge should be read as the account's, not the collector's spend; a "points spent by the heal" counter beside it tells them apart.

**DoD:**
- The metrics are emitted from production and visible in Grafana per market, user and source.
- Both dashboards are in the repo and live in the stack, every panel's query checked against live data.
- G1: no `.env` value in any metric label or dashboard JSON, beyond the instance as the already-exported resource attribute;
  the leak check runs over the dashboard JSON.
- The metric code is mutation-verified (G5).
- Doctrine review before the PR.
- Released as the next collector tag, `v0.2.0`, and deployed.
- The design nod (D13) before the code.

**Relates to:** D25 R3 · D33 · D35's log kinds · T7 (the telemetry pipeline) · E9-T1 (the ruled metric set) · E9-T7 (re-scoped
2026-10-19: `control-service`'s panels beside these dashboards) · backlog B19 · backlog B21 (the account id in a log line — folded in
2026-10-30, the nod's ruling (b)) · D37 (one logging convention for every service — Alex's ruling 2026-10-30, from the
doctrine review).

**Nod (Alex, 2026-10-30 — "yes on all the three rulings, I go with your recommendations"; then "go with OpenTelemetry")** —
the design nod (D13), held the day the ticket started. It settles the scope's in-ticket decision (the metric names and
instrument kinds), the gap double-count, and the § "Decision" above:
1. **Instrumentation is the OpenTelemetry API only.**
   - `io.opentelemetry:opentelemetry-api`; the agent supplies the SDK in production, and the API is a no-op without it.
   - No Spring, no Micrometer in the collector. Alex weighed Micrometer and chose OpenTelemetry: one model end to end,
     exact histogram buckets, no bridge.
   - `Main` hands a `Meter` to the assembly; tests inject an in-memory SDK.
2. **The metric set:**
   - observable counters from the ingest buffer's per-market counts: ticks, bars, ticks dropped, malformed updates;
   - gauges: tick age, bar age, queue pending;
   - a tick-gap histogram, in seconds, with fixed buckets, recorded on each tick that is news;
   - `tradebench.events` by type (plus `action` for watchdog verdicts), via one wrapper around the event log;
   - `tradebench.gap.minutes` by origin (stream or heal);
   - `tradebench.jobs.runs` by job and outcome, plus `tradebench.jobs.duration`, via one wrapper around the job-run store;
   - `tradebench.heal.minutes` by outcome, and `tradebench.heal.points_spent`;
   - `tradebench.ig.allowance.remaining`, labelled as the account's, not the collector's spend;
   - `tradebench.store.write.duration`.

   Labels are market, user and source; the instance comes from the resource.
3. **The gap double-count** is solved by the `origin` label, not merging.
4. **Dashboards as code** in `deploy/grafana/`, pushed via the Grafana MCP into a "Tradebench" folder: "Collector —
   operations" and "Collector — domain". The data source is a dashboard variable. Resubscribes are shown as routine, apart
   from rebuilds and escalations.
5. **Tests:**
   - the metric names and labels pinned as a contract (golden);
   - a test that every metric a dashboard queries is in that pinned list;
   - each instrument tested against the in-memory SDK and mutation-verified.

**Rulings on the ticket's open questions:**
- (a) **The R3 boundary:** Grafana for trends only; record views (coverage map, gap lists, catalogue) stay with the platform
  app.
- (b) **B21 is folded in:** mask the IG account id in the `stream connected` log line.
- (c) **Released as `v0.2.0`** after the merge, deployed with `deploy.sh`, every panel then verified live.

**Increments:** ① metrics plumbing + capture metrics ✅ · ② event, job and heal metrics ✅ · ③ B21 ✅ · ④ dashboards + their tests ✅ ·
⑤ the doctrine review's fixes (added 2026-10-30) ✅ · ⑥ after the merge, the release, deploy and live check ✅ (2026-10-31; its two
dashboard fixes in PR #33, open).

**Progress (2026-10-30) — built, reviewed, not done.** On the branch, in commit order:
① `1317151` the capture metrics · ② `89b2dad` events, gaps, jobs and the heal as metrics, real log levels, a line per job
run, the libraries' SLF4J bridged · ③ `599f035` B21 — the stream-connected line names the endpoint, never the IG account ·
④ `fa57e78` the two dashboards as code, pushed to the stack's "Tradebench" folder · ⑤ `05f184b` the doctrine review's
findings fixed. Build at 508 tests; mutants killed per commit: 11 · 22 · 1 · 6 · 15.

**Doctrine review (2026-10-30) — pass-with-findings; eleven findings, Alex approved fixing all of them (2026-10-30), all fixed
in `05f184b`:** store-write buckets; the pacer's and the belt's events counted (the belt's at the queue's door); an assembly
wiring test with a real SDK meter, and `Main`'s job-run counting pinned in its helper (`countedRuns`) — the call sites in `Main.main`, it and the pacer's counted event log, are a known residual, untestable short of a Main integration test; the metric contract pinned by name, unit and kind;
the dashboards' instance guard; log tags on every failure-shaped line, kept by a lint test; a heal that fails part-way records
and counts its spend (`PhaseFailure`); docs as built; no database URL or bucket in a log line (G1). The review's logging
finding became **D37** (`docs/decisions.md`): one logging convention for every service — WARN/ERROR tags via `LogLine`, a
line per meaningful outcome, the libraries' SLF4J routed to JUL, no `.env` value in a line beyond the `[instance]` prefix.
**Re-review of `05f184b` (2026-10-30) — pass-with-findings, fixed on the branch:** the heal's partial-failure wrap now covers
closing the gaps too; D37 names the `[instance]` prefix and the dev jsonl line no longer prints its path; the design doc's
"structured JSON logs" corrected; a failed job's line names the real cause. **Ruled (Alex, 2026-10-30):** a rejected leg's
`belt RETRY` line is a `WARN `, and the lint learns `rejected`; a resubscribe skipped with no live stream stays INFO (routine).

**Remaining before the ticket closes** (as written 2026-10-30; all done 2026-10-31 — below): the PR (next) → Alex's merge → increment ⑥ at a weekend: tag `v0.2.0`,
deploy, and validate live — the agent bridges the API; the histogram buckets' `le` values; the stored names match the
contract; the `job_name` and `instance` labels; Loki's `detected_level` from JUL WARNING/SEVERE; what the Hikari and AWS SDK
lines carry; every domain panel against real data → the close-out. E1 closes after T16.

### Done (2026-10-31)

Alex approved the close-out 2026-10-31 ("yes do both, close out the epic").

- **Merged:** PR #32 (`e1-t16-metrics-and-dashboards` → `main`, opened 2026-10-30T23:17:00Z), merged by Alex — GitHub stamps
  2026-10-31T15:55:16Z — merge `16ac140`; CI green on the PR (`build`, `web`, GitGuardian). After the progress note above, the
  branch also carried `6426cef` (the re-review's fixes) and `bf3e0d6` (the rejected-leg `WARN` ruling) and `1ae82e3` (backlog
  B26). 509 tests; 57 mutants killed (11 · 22 · 1 · 6 · 15 · 2 — the PR body's figures). The branch not yet deleted.
- **Released:** `v0.2.0` tagged on `16ac140`; the Release workflow run 41217617307 succeeded.
- **Deployed:** `deploy.sh` 2026-10-31 ~16:05Z, replacing `v0.1.0`; Flyway at 6, no migration. The box then took its OS updates
  and a reboot (a new kernel); the collector capturing again 16:21:45Z, streaming 16:21:48Z. The lesson in the runbook §3
  (`59f06f0`): updates and reboots at a weekend inside tmux, the Hetzner console for a Tailscale lock-out, a rebuild rather
  than `do-release-upgrade` — the box stays on Ubuntu 24.04 (Alex, 2026-10-31).
- **The live check (⑥, via the Grafana MCP):**
  - the agent bridges the API: 11 `tradebench_*` series in Prometheus, names matching the contract (e.g.
    `tradebench_capture_ticks_total`, `_tick_age_seconds`, `_store_write_duration_seconds_bucket`);
  - labels `market`, `user=platform`, `source=ig-stream-demo`, the instance from the resource;
  - the store-write histogram's buckets exactly 0.001…10 s;
  - the pacer's events counted — `PACER_DISCOVERED` in `tradebench_events_total` (the review's F2, live);
  - Loki reads `detected_level` warn from JUL WARNING through the SLF4J bridge — six HikariCP "Failed to validate connection"
    lines during the apt upgrade's Postgres restart; the heartbeats showed `sinkFailures=0`.
- **Two dashboard bugs found live → PR #33** (`e1-t16-dashboard-fixes`, open; `build` and GitGuardian green on its head; already
  pushed to the stack as version 2 of each dashboard): (1) the logs data-source variable defaulted to the alphabetically first
  Loki source — the stack's alert-state history — so the log panels read No data; both variables now pick by name regex,
  `/-prom$/` and `/-logs$/`; (2) stats over never-occurred series read No data — now `or vector(0)`. `DashboardsTest` pins both;
  the test task declares `deploy/grafana` an input.
- **DoD:** the metrics emitted from production, visible per market, user and source — met · both dashboards in the repo and live
  in the stack, every query checked against live data — met, with PR #33's two fixes; the panels whose series have not yet
  occurred are the week's monitoring (below) · G1 — met (`DashboardsTest`; the `.env` leak check over the diff) · G5 — met ·
  the doctrine review before the PR — met · released as `v0.2.0` and deployed — met · the design nod before the code — met.
- **The week's monitoring — data-dependent, not code, not open DoD** (Alex, 2026-10-31): the job and heal series
  (`tradebench.jobs.*`, `heal.*`, `ig.allowance.remaining`, `gap.minutes`, the `job_name` label) after the first `v0.2.0` daily
  job, 00:10 UTC 2026-11-01; the tick-gap histogram and the per-minute rates after the DAX reopens (Sunday night).
- **E1 closes with T16.** Then a week of monitoring, then the project pauses with no fixed return date; the re-entry point is
  backlog B26 (the board's next-session menu).

## T17 — Collector follow-ups after the first month ✅ (done 2026-12-13 — PR #35, merged by Alex 2026-11-22, merge `ce3f550`; `v0.2.1` deployed 2026-11-22; born and started 2026-11-22; the design nod held 2026-11-22, Alex — D13; E1 reopened for it — complete; closes E1 again)

**Type** build · **Branch** `e1-t17-collector-follow-ups` (cut from main `5037fa5`, 2026-11-22) · **Started** 2026-11-22 · **Blocked by** —

**Source.** The follow-ups the first month of production left, proposed on the board's next-session menu since 2026-11-15
and cut 2026-11-22 (Alex: "yes cut the follow-ups ticket and do the nod"):
- **D39** — B26's design session (`docs/design/sessions/2026-11-22-the-one-month-review.md`, R1–R2): the nightly dump leaves
  the ticks to the Parquet archive; a restore is the dump, then the ticks reloaded from Parquet, proven by a restore drill
  before it is relied on. It answers **B22** (leave the archived days out of the dump).
- **B29** both halves — the counters created at zero, and ERROR lines reaching the warnings panel.
- **B25** — the Mac-side mirror of the R2 bucket.
- **B28** — the two authored IG wire fixtures captured at the gated demo smoke.

**Nod (Alex, 2026-11-22 — "yes i agree with all seven, go ahead")** — the design nod (D13), held the day the ticket started.
Seven rulings, all accepted:
1. **Placement:** E1-T17, E1 reopened for it; E1 closes again when T17 merges.
2. **Backups (D39):** `deploy/backup.sh` adds `--exclude-table-data=ticks`; live from the `v0.2.1` deploy. The old dumps age
   out under the current retention (dailies 8 days, weeklies 29 days).
3. **The reload:** a Java command in `market-data-service`, `reload-ticks <day range>` (D39's "a DuckDB script", as ruled
   here: DuckDB the reader, the command the loader).
   - It reads each day's `ticks.parquet` (the local mirror or R2) through DuckDB.
   - It inserts with `ON CONFLICT DO NOTHING` against the `ticks_dedupe` key.
   - It compares the per-day counts with the Parquet.
   - Test: a Testcontainers round trip — archive a day of synthetic ticks, delete them, reload; every tick back exactly once,
     and idempotent on a second run. Mutation-verified.
4. **The restore drill:** on the Mac, with real data, in a throwaway Postgres 16 container (never the dev database).
   - `pg_restore` the latest dump, `reload-ticks` over the mirror, per-day counts against the Parquet.
   - The result (counts and timings, no data) recorded in the runbook; its §6 rewritten as the two-step restore.
   - The same drill repeated on the first tick-free dump after the deploy.
5. **B29:**
   - (a) the operations dashboard's "Warnings and errors" filter also matches `severe|fatal|critical` (Loki labels JUL SEVERE
     as `SEVERE`); pinned in `DashboardsTest`; pushed to the stack. No release.
   - (b) counters created at 0 at startup for every series the dashboards read — per market: job runs (heal, archive ×
     outcome), heal minutes by outcome, gap minutes by origin, points spent; every event type at its fixed severity
     (`WATCHDOG_STALE` with both actions). A test reads every pinned series at 0 before anything happens.
6. **B25:** `scripts/r2-mirror.sh` on the Mac, run by hand (no scheduler — Alex retired the launchd jobs).
   - It mirrors `platform/` (dumps optional) via the read-only remote into `~/development/amfshr/tradebench-data/r2/` with
     `copy`, never `sync`, then prints the per-day summary.
   - The summary query moves into the repo as `scripts/analysis/archive-summary.sql`.
7. **B28 last, only with Alex's go at the time:** a real IG demo login (G6); more than 60 s from the collector's login; the
   captured responses made synthetic before commit (G1).

**Increments:** ① the dashboard filter · ② counters at zero · ③ `reload-ticks` + its tests + `backup.sh` · ④ the restore
drill + the runbook §6 · ⑤ the mirror script · ⑥ B28, with Alex's go · ⑦ release `v0.2.1` at a weekend, deploy, and drill
the first tick-free dump.

**DoD:**
- The dump excludes ticks, and a restore (dump + reload) is drilled on real data and recorded.
- Every dashboard series exists at 0 from startup.
- The warnings panel shows ERROR lines.
- The mirror script works.
- Every behavioural test mutation-verified (G5).
- Doctrine review before the PR.
- `v0.2.1` deployed and validated live.
- B28 done, or explicitly deferred.

**Relates to:** D39 (amends D34's backup line) · D34 R4 (the nightly dump, its retention) · D37 · E1-T6 (the Parquet archive)
· E1-T7 (`deploy/backup.sh`, the runbook) · E1-T16 (`CollectorMetrics`, `JobMetrics`, `DashboardsTest`, the dashboards) ·
backlog B22, B25, B28, B29 (folded in 2026-11-22) · B30 (NASDAQ, next after this ticket — D40).

### Done (2026-12-13)

Alex closed it 2026-12-13 ("yes to all").

- **Merged:** PR #35 (`e1-t17-collector-follow-ups` → `main`), merged by Alex — GitHub stamps 2026-11-22T19:26:00Z — merge
  `ce3f550`. Increments as committed: ① `45d64ce` · ② `4d48792` · ③ `0fd09aa` · ④ `e5cfe80` · ⑤ `229e234` · ⑥ `2c6fb9e` ·
  `6451689` (the mirror's rclone config notice) · `29187b4` (the doctrine review's findings); ⑦'s drill record `e13a1da`,
  docs-only on `main`. 528 tests (the PR body's figure). The branch not yet deleted (on `origin` 2026-12-13).
- **Released and deployed:** `v0.2.1` tagged on `ce3f550`; the Release workflow run 45060872194 succeeded; deployed
  2026-11-22 19:31Z (Alex).
- **Since the deploy** (Alex, 2026-12-13): the nightly dumps tick-free, 0.77–1.2 MB a night since 2026-11-23 (up to 38.8 MB
  before); R2 down to 112 MiB from 393.
- **The restore, drilled twice on the Mac** (runbook §6): production's 2026-11-22 dump — 31 days back, identical to a full
  restore; the first tick-free dump, 2026-11-26 — 35 days, 5,189,075 ticks, 94 s.
- **The box-side step 2 on production** (2026-12-13, Alex — the doctrine review's finding 4): `reload-ticks` over the archive,
  49 days 2026-10-16..2026-12-11, every day whole, 0 inserted, exit 0.
- **DoD:** the dump excludes ticks, and a restore drilled on real data and recorded — met · every dashboard series at 0 from
  startup — met (live since `v0.2.1`; e.g. the jobs panel counted 4 of 4 runs the first week) · the warnings panel shows ERROR
  lines — met · the mirror script works — met · every behavioural test mutation-verified — met · the doctrine review before the
  PR — met (pass-with-findings, all fixed) · `v0.2.1` deployed and validated live — met · B28 done — met (captured 2026-11-22).
- **E1 closes again with T17** — T1–T17 done, no ticket open. Next (the board's next-session menu, 2026-12-13): a design
  session on multiple accounts, streams and users; the collector-correctness side ticket (backlog B31 + B32).
