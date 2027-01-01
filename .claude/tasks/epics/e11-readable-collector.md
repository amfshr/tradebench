# E11 🧹 The readable collector — ticket plans

> The per-ticket planning layer for E11: `market-data-service`, `core` and `ig-client` restructured
> and cleaned so they read easily — packages without loops to a ruled map, the oversized classes split,
> comments that explain the code instead of citing the board, names that read out of their package —
> with **no behaviour change** beyond T9's two output fixes and T6's cosmetic message change, as a release of its own (`v0.4.0`, R8
> open). The board row stays the index + DoD; this file holds the how. **Plans here are living
> sketches**, refined (not re-approved) when `/start-ticket` picks a ticket up; real scope changes go
> through the board.
>
> Sources: the design session `docs/design/sessions/2026-12-31-the-readable-collector.md` (E11-T1, R1–R11); **D48** (the code
> standard, a guardrail, G9) and **D49** (packaged by feature; ArchUnit pins the boundaries); backlog **B46** (the core —
> captured 2026-12-19, widened 2026-12-23); B15, B18, B27, B37, B42, B50 (folded 2026-12-30, homed 2026-12-31); D13 (the design
> session first), D14 (`@NullMarked` packages from birth — every new package), D44 (the collector's entry point), D45 (the
> control-plane pattern E9-T8 builds on), D47 (the docs true).

**Status: ACTIVE** — born 2026-12-30 (Alex: "can we also plan the epic where we restructure and clean up the collector, we could
pull some relevant backlog items off the board"); **ruled 2026-12-31 by T1** (D48, D49), with **R8** (the version, `v0.4.0`)
and **R11** (E13 takes the pipelines; E11-T2 stays small) confirmed by Alex the same day ("yes v0.4.0, and yes E13 for pipelines,
start building"). **Started early, 2026-12-31**, before E10 closes (Alex: "can we start epic e11, so we are not sitting and wasting, if
changes are made for minor correction we can manage the changes") — T1's block on E10-T8, E10-T10 and E10-T11 lifted; the
*release* (T7) still waits on E10's close (E10-T8's done criteria) and Alex's sign-off. **Progress 2026-12-31:** T1 and T10 done; T9 (PR #49), T2 (PR #50) and T3 (PR #51) merged by Alex the same evening, every
open item ruled as recommended ("go with your recommendations"; D49 amended, `78070d9`); T4 started, its nod in preparation.
**Progress 2027-01-01:** T4 done — three PRs (#54, #53, #52) merged by Alex; T6 started; **T8 ahead of T7** (Alex: "yes t6 before docs
so docs reference the right names") — the docs made true against main after T6, then the release. **T6 done 2027-01-01** — PR #55
merged by Alex; T8 (PR #56, open, stacked on PR #48) next, then T7.

## Epic shape

**What it is for** (R1, Alex): code that is easy to read — package dependencies without loops; long classes split and complex
logic made plain; comments that explain the code, never cite the board; names a little more descriptive where they have gone
cryptic. "Just a natural clean up and standards sweep."

**No behaviour change, except T9.** Every move is mechanical; every behavioural test stays green and none is deleted without a
recorded reason; each new seam's tests mutation-verified; the boundary test proven by a planted wrong import. **B37** (an event's
severity) and **B50** (a count in a heal's `job_runs` detail) are the only two output changes (R7): one small PR, T9, landed
before the package move, and named in `v0.4.0`'s notes. **Amended 2027-01-01 (Alex, "strip them"):** T6 also strips the
ticket and decision numbers from 13 log and refusal messages — cosmetic, named in the notes as a third. A passing suite is not proof of unchanged behaviour (the engineering
playbook §2.2): the references are the replay acceptance runs, the existing behavioural tests and the live checks on production.

**Build order** (the record's "Spawned work"; T8 and T7 swapped 2027-01-01, Alex): T1 → **T2, T9 and T10** → **T3** → **T4** →
**T6** → **T8** → **T7**. T2 (CI) is the safe base for the large diff; T9 lands before the move (R7); T10 (the standard) lands before
T6 applies it; T8 is built against main after T6 — nothing changes in the code between T6 and the release, so the docs match `v0.4.0`.

**The plan (Claude's, given 2026-12-31 against Alex's aim):** Alex wants E11 done fast — "potentially by tmr" — with the weekend
for E10's final close, monitoring and the E12 docs overhaul; then B51, then `control-service` (E9). Claude's realistic plan: T1
Thursday night (done); T2, T9, T10 and T3 Friday; T4 and T6 Saturday; T7 Sunday or Monday evening, after E10 closes. A plan, not a
commitment — each PR still to Alex's merge. *Changed 2027-01-01 (Alex):* T8 is no longer folded into E12's audit week — it comes
before T7 (the build order above); E12 stays the wider overhaul that corrects anything left stale (Alex: "that is also why we have a
separate epic to do a large overhaul").

**Order across epics:** E11 now, alongside E10's close → E12 → B51 → E9 (Alex, 2026-12-31). **E13** (the pipelines, born
2026-12-31 from R11) after E11 and E12, before or alongside E9 — Alex's call.

## Folded from the backlog — homes ruled at T1 (2026-12-31)

| Item | What | Home |
|---|---|---|
| **B46** | readable code — the packages, the oversized classes, the history-citing comments, the cryptic names (the core of the epic) | T1, T3, T4, T6, T10 |
| **B42** with **B27** | the GitHub Actions off Node 20, `setup-java@v5` (B27 superseded by B42) | T2 |
| **B18** | CI keeps no test reports; the intermittent store test (`PostgresStoreTest`) | T2 |
| **B37** | the teaching resubscribe at INFO, not WARN | T9 (R7) |
| **B50** | the heal's `expected` counts minutes a key did not owe | T9 (R7) |
| **B15** | the belt re-review's remaining lows and small cleanups — each re-checked against E10's code first | T6 |
| ~~**B4**~~ | ~~`ig-client` default assembly~~ — back to the backlog 2026-12-31 (R9) | ~~T5~~ |
| ~~**B5**~~ | ~~`ig-client` REST by category~~ — back to the backlog 2026-12-31 (R9) | ~~T5~~ |
| ~~E10-T5's **R11**~~ | ~~per-service config folders, `deploy/<service>/`~~ — back to the backlog as **B52** 2026-12-31 (R9) | ~~T3~~ |

## T1 — The design session ✅ done 2026-12-31

**Type** design · **Branch** `—` · **Started** 2026-12-31 · **Blocked by** ~~E10-T8, E10-T10, E10-T11~~ — lifted 2026-12-31 (Alex: start E11 now)

Held and closed 2026-12-31, Claude proposing and Alex ruling (D13). The record: `docs/design/sessions/2026-12-31-the-readable-collector.md`.
- **R1** what E11 is for · **R2** the package map, by feature (D49; `supervise` renamed `belt`) · **R3** the ArchUnit boundary
  test (D49) · **R4** the six splits, one nod at T4's start · **R5** comments, **R6** names and tests (D48) · **R7** B37 and B50
  in one small PR before the move (T9) · **R9** the cut — T5 back to the backlog as B4 and B5; E10-T5's R11 back to the backlog
  (B52) · **R10** the standard as a guardrail — `docs/design/code-standards.md`, G9, the reviewer's code-quality pass (D48, T10).
- **Confirmed by Alex 2026-12-31** ("yes v0.4.0, and yes E13 for pipelines"): **R8** — the version, `v0.4.0` (semver's `0.y.z`: a large internal restructure is a
  MINOR; 1.0 per component once its contract is declared stable, likely at E9 for the collector — the record's versioning section);
  **R11** — the pipelines as **E13**, born PLANNED with its own design session, and E11-T2 kept small in E11.

## T2 — CI, small ✅ done 2026-12-31 (PR #50)

**Type** ops · **Branch** `e11-t2-ci` · **Started** 2026-12-31 · **Blocked by** — *(was T1, done 2026-12-31)*

**Done 2026-12-31:** PR #50 merged by Alex (GitHub stamps 2026-12-31T20:21:14Z; merge `a2cf961`; on its head `a293ea1` `build`, `web`
and GitGuardian green). **Ruled at the merge** (Alex: "go with your recommendations"): (1) `gradle/actions/setup-gradle` **held at
v5** — v6 needs Gradle's Terms of Use accepted (its caching moved to a closed-source component; v5 is MIT and already on Node 24); a
later bump to v6 is that decision, raised to Alex, not a routine major bump; (2) the store-test DoD item **amended** to *fixed from the
first captured failure* — B18 kept open in the backlog, the `test-reports` artifact now there to capture it. B42 and B27 closed.

**State before the merge:** PR #50 open, CI green. The release lane's dry run (run 53026303429) green, nothing published; the failure path
proven by run 53027010595 (a deliberate red build kept `test-reports`), the deliberate failure then reverted; `replay-acceptance`
(run 53026962513) green. Doctrine review pass-with-findings. **Open for Alex in the PR:** (1) `gradle/actions/setup-gradle` held at
v5 — v6 needs Gradle's Terms of Use accepted (its caching moved to a closed-source component; v5 is MIT and already on Node 24);
(2) the store-test DoD item — not done, its cause not shown from the code; the recommendation is to amend it to *fixed from the
first captured failure*, B18 kept open until then.

**B42 with B27:** every pinned action to its current major (read each release's notes for breaking changes; major-tag pins kept) — the
actions off Node 20, `setup-java@v6`; the release lane proven by a dry run or a throwaway tag. **B18:** test reports
(`**/build/test-results/**`) uploaded on a failed build (`actions/upload-artifact`, `if: failure()` — `replay-acceptance.yml`
already does it, the pattern to copy); the intermittent `PostgresStoreTest` case (`aTickHeldBeforeItsBindFailsIsStillRecovered`)
fixed from that evidence, or quarantined with its reason. Kept small on purpose (R11): it is the safe base for E11's large diff;
the pipeline redesign is E13's. A workflow change is not docs-only — its own PR.

**DoD:** every workflow on its current major, CI green on the PR, the release lane proven by a dry run; test reports uploaded on a
failed build; ~~the store test's cause recorded and fixed, or quarantined with its reason~~ the store test fixed from the first captured
failure *(amended 2026-12-31, Alex — B18 kept open for it)*.

## T9 — B37 and B50: the only two output changes ✅ done 2026-12-31 (PR #49; born 2026-12-31, R7)

**Type** build · **Branch** `e11-t9-output-fixes` · **Started** 2026-12-31 · **Blocked by** —

**Done 2026-12-31:** PR #49 merged by Alex (GitHub stamps 2026-12-31T20:09:18Z; merge `d6a8ef0`; on its head `3e92c21` `build`, `web`
and GitGuardian green; B37 `820bdf6`, B50 `8390ea3`), before T3. Doctrine review pass-with-findings, every finding addressed in the PR
body. **Ruled at the merge** (Alex: "go with your recommendations"): B37's form — INFO for the `STAND_DOWN_TEACHING` signal on the
existing event, not an event type of its own. B37 and B50 closed. **The record for `v0.4.0`'s notes** (kept here for T7): `expected` is unchanged on a day a
key owed in full; it differs only on a day a market was added or removed mid-day, or a day the market's first record falls inside.

One small PR, landed before T3's move, so the move stays behaviour-neutral (R7). **B37:** the teaching resubscribe
(`WATCHDOG_STALE`, signal `STAND_DOWN_TEACHING`) recorded at INFO, not WARN — at INFO for that signal, or an event type of its
own (B37's two forms; the form chosen with Alex at the start); its series pre-registered at zero (B29's rule); D37's log
convention. **B50:** a key's heal reports `expected` in its `job_runs` detail over the minutes the key owed, or the field is named
for what it counts (`Healer`'s `expected` count); `missing` and `healedMinutes` untouched. Not released on its own: it ships in
`v0.4.0`, whose notes name these two as its only output changes.

**DoD:** both fixed with mutation-verified tests (each red under the old behaviour); merged before T3; recorded for `v0.4.0`'s
notes as the release's only two output changes.

## T10 — The code standard and G9 ✅ done 2026-12-31 (born 2026-12-31, R10, D48)

**Type** docs · **Branch** `—` · **Started** 2026-12-31 · **Blocked by** —

**Done 2026-12-31:** docs-only, direct to main in `aa55057` (framework §1's exception). It delivered `docs/design/code-standards.md`,
guardrail G9 in `.claude/ai-framework.md` and the `doctrine-reviewer`'s code-quality pass; tech-notes §2 now points at the standard
(its old naming and comment bullets replaced).

D48 written down where the work reads it (R10):
- **The standard**, `docs/design/code-standards.md` — R4 (one responsibility a class, about 300 lines a soft cap), R5 (javadoc
  states the contract, mostly on interfaces and public types, an implementation inheriting it; an inline comment only for a
  constraint the code can't show; no ticket, decision, review or PR reference; a comment that no longer matches its code is a
  defect), R6 (a type's name reads when imported elsewhere — a generic noun takes its domain word, stutter fine where it reads
  better; a test name states the behaviour in camelCase under about 50 characters, the why in the assertion message, no
  `@DisplayName`), and D49's boundary rules.
- **Guardrail G9** in `.claude/ai-framework.md`: AI-authored code meets the standard.
- **The checks:** the `doctrine-reviewer` gains a code-quality pass — names, class size, comments that cite history or have drifted
  from their code, the boundary. Mechanical rules go to ArchUnit in the build (T3); the rest to the reviewer. No Sonar or
  Checkmarx; a specialist agent of its own is B51's to decide.

**DoD:** the standard on main; G9 in the framework; the reviewer's code-quality pass in its definition; landed before T6.

## T3 — The packages and the boundary test ✅ done 2026-12-31 (PR #51)

**Type** build · **Branch** `e11-t3-packages` · **Started** 2026-12-31 · **Blocked by** ~~T2, T9~~ — both merged 2026-12-31 *(T10 alongside — it gates T6, not the move)*

**Done 2026-12-31:** PR #51 merged by Alex (GitHub stamps 2026-12-31T20:31:01Z; merge `d21fb27`; on its head `1b2138f` `build` and
GitGuardian green; `9ba6b38`, `f388805`, `b5cfcc7`, main merged in after T9 and T2); doctrine review pass-with-findings. **Ruled at the
merge** (Alex: "go with your recommendations") — **D49 amended** in `78070d9`, with `docs/design/code-standards.md`: `metrics` sits
*above* the features (it reads the buffers, job runs and launcher health it reports on) — only `app` uses it; `db` and `events` below
every other package; capture's two exceptions — the belt's `MarketTelemetry` (a port the belt owns, capture implements) and
`BackoffPolicy` — stay, named class by class in the test; the heal's two — `isStreaming` into the belt, and capture's `PostgresStore`
for healed bars — are named exceptions until **T4** removes them; T4 also splits `PostgresObservabilityStore` so each adapter sits
beside its port; `StatusStore` lives in `events`.

**State before the merge:** built on `e11-t3-packages`; three deviations from D49 raised to Alex (`metrics` above the features; four
named exceptions to the features-apart rule; where `StatusStore` and `PostgresObservabilityStore` are placed) — ruled as above.

The mechanical move to D49's map in `market-data-service` (R2 — the record's sketch is illustrative; T3 places each class, and a
class that doesn't fit is raised, not forced): `app` (entry points and wiring only), `launcher`, `streams`, `capture` (ingest and
coverage with their store), `belt` (`supervise` renamed — its `package-info` says it is the Field Manual's resilience belt), `heal`,
`archive`, `jobs`, `events`, `metrics`, and `db` for the shared JDBC plumbing alone; each feature's Postgres adapter beside the port
it implements; the `store` layer package gone. `@NullMarked` package-info on every new package (D14). Git follows the renames
(`git log --follow`).

**The boundary test** (R3): ArchUnit, a test-only dependency, run in the build — only `app` wires everything; no package cycles;
`belt`, `capture`, `heal` and `archive` independent of each other, `jobs` running `heal` and `archive`; `db`, `events` and
`metrics` below the features; `core` and `ig-client` depend on nothing of ours. Proven by a planted wrong import that turns it red.

*Dropped from the sketch 2026-12-31 (R9):* the `deploy/<service>/` folders (E10-T5's R11) — back to the backlog, **B52**.

**DoD:** every class in its D49 package, or raised; `store` gone; `@NullMarked` on every new package; the boundary test green in the
build and proven by a planted wrong import (red); every behavioural test green, none deleted without a recorded reason. No
behaviour change.

## T4 — The six splits ✅ done 2027-01-01 (PR #54, #53, #52)

**Type** build · **Branch** `e11-t4-heal-capture`, `e11-t4-belt`, `e11-t4-launcher` · **Started** 2026-12-31 · **Blocked by** ~~T3~~ — merged 2026-12-31

**Done 2027-01-01:** three PRs, merged by Alex in this order (GitHub stamps):
- **PR #54**, the heal store, the pump and the observability store (2027-01-01T15:48:11Z; merge `0a4dd06`): `PostgresHealStore` 529 →
  179, split into `HealQueries`, `ObservedSpans`, `OwedSpans` and `HealBars`; `db.BarUpsert` shared; `events.ConnectionStatus.isStreaming`;
  `PostgresObservabilityStore` split into `events.PostgresEventLog`, `events.PostgresStatusStore` and `capture.PostgresGapStore`; `Pump`
  423 → 237, `SinkHold` and `MalformedUpdates` split out; the heal's two `ArchitectureTest` exceptions deleted. The first doctrine review
  failed it on two narrow points, both fixed; the re-review passed with findings, also fixed.
- **PR #53**, the belt (2027-01-01T16:04:17Z; merge `fdf3014`): `Supervisor` 681 → 488, split into `SweepInbox`, `RebuildLadder`,
  `WatchdogFeed`, `QuarantineSchedule` and `StreamStatusTracker` — Alex accepted about 490 lines; `IgStreamControl` 384 → 262, split
  into `GenerationGate` and `MarketSubscriptions`.
- **PR #52**, the launcher (2027-01-01T16:55:01Z; merge `69d82cf`): `Launcher` 453 → 342, split into `ChildEnvironment`, `KeyCredentials`
  and `KeyChild`; `ApiKeyCapture` 372 → 249, split into `CollectorExit` and `JobsAssembly`.

Tests 768 → 810. No behaviour change. The DoD met. Edge cases the reviews saw, none changed by T4, captured as backlog **B53–B56**.

**State 2026-12-31:** started (Alex: "start T4"); the nod in preparation — the six splits and the three items below proposed together,
Alex ruling them in one go.

R4: one responsibility a class, about 300 lines a soft cap. **One nod at the start** proposes all six splits together; Alex rules
them in one go. Counted at `v0.3.1` (the record): `Supervisor` 680 lines, `PostgresHealStore` 530, `Launcher` 453, `Pump` 426,
`IgStreamControl` 384, `ApiKeyCapture` 372 — re-counted after T3.

**Ruled at T3 for T4** (D49's amendment, `78070d9`, 2026-12-31) — part of the same nod:
1. **The heal's `isStreaming` exception** — the heal's reach into the belt (`isStreaming`) removed, so `heal` no longer depends on
   `belt`; the exception gone from `ArchitectureTest`.
2. **The heal's bar-writer exception** — the heal's use of capture's `PostgresStore` to write healed bars removed, so `heal` no longer
   depends on `capture`; the exception gone from `ArchitectureTest`.
3. **`PostgresObservabilityStore` split** — so each adapter sits beside the port it implements (D49: each feature's Postgres adapter
   beside its port).

How each is done is the nod's to propose; capture's two exceptions (`MarketTelemetry`, `BackoffPolicy`) stay as ruled.

**DoD:** the nod held and ruled at the start; each class split to it; the existing tests green without loosening; each new seam's
tests mutation-verified; the line counts re-measured in the PR; the heal's two named exceptions gone from the boundary test and
`PostgresObservabilityStore` split, the test green. No behaviour change.

## T5 — ~~`ig-client`: a default assembly and REST by category~~ 🧊 dropped 2026-12-31 — back to the backlog as B4 and B5 (R9)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** —

Dropped at T1 (R9, Alex: "happy with the deferrals, we will do them later at a better time, and not bundle too much into the
release"): no second consumer of `ig-client` exists, and `control-service` won't call IG. B4 (the default assembly) and B5 (REST by
category) are open in the backlog again, their text kept. The section is kept so the cut stays visible; nothing here is built.

## T6 — Comments and names ✅ done 2027-01-01 (PR #55)

**Type** build · **Branch** `e11-t6-comments-names` · **Started** 2027-01-01 · **Blocked by** ~~T4, T10~~ — done 2027-01-01 and 2026-12-31

**Done 2027-01-01:** **PR #55**, merged by Alex (GitHub stamps 2027-01-01T19:34:37Z; merge `9464ac2`; on its head `f72aee4` `build`
and GitGuardian green). The comments and test names to D48, as built below; `ApiKeyCaptureExitsTest` added (the heartbeat's two
exits, a taken lock and a dead worker); the narrow review of the rename commit passed with findings, its one finding fixed
(`df250a6`). Every DoD item ticked in the PR body — the code-quality pass's item as pass-with-findings, all low.

**State 2027-01-01:** started before T8 (Alex: "yes t6 before docs so docs reference the right names"). Built on the branch:
- **Comments:** every history-citing comment gone.
- **Test names:** 269 shortened to 50 characters or less; where a reason was lost, it moved into the assertion message.
- **Renamed:** `heal.Run` → `MinuteRun`, `heal.Window` → `ObservedWindow`, `belt.Tuning` → `BeltTuning`.
- **Output:** 13 log and exception messages lost their trailing citation (Alex, 2027-01-01: "yep strip them") — a third output change,
  cosmetic, for `v0.4.0`'s notes beside B37 and B50 (T9).
- **B15:** settled — each item fixed, moot with its reason, or closed as accepted (Alex, 2027-01-01: "yep i go with your
  recommendations"); 20 (b), (c), (d) and the heartbeat exits' wording moved to **B57** (the backlog's B15 entry).
- **Tests:** 810 → 816.
- **Review:** the doctrine review passed with findings; the narrow review of the rename commit passed with findings, fixed.

D48 applied (R5, R6), after the splits so no comment is rewritten twice: the comment lines that cite a ticket, decision, review or
PR — 270 in main and 181 in tests at `v0.3.1` — removed, or rewritten to say only what the code cannot; javadoc on the contracts,
mostly interfaces and public types, implementations inheriting it; generic type names given their domain word (`Run`, `Window`,
`Tuning` → e.g. `HealRun`, `OwedWindow`, `BeltTuning` — ruled case by case here, R6); test names to the convention (777 tests at
`v0.3.1`, 112 over 60 characters). **B15's small cleanups**, each re-checked against E10's code first (e.g. 20 (h) names
`TRADEBENCH_EPICS`, retired at E10-T3) and fixed or recorded moot with its reason. *For Alex:* some B15 items would change
behaviour (e.g. review 18's exit when the events thread dies) — under R7 only T9 changes output, so such an item is raised, not
built here.

**DoD:** no comment cites a ticket, decision, review or PR; the javadoc and inline comments to D48; names and test names to D48;
each B15 item fixed or recorded moot with its reason; the doctrine-reviewer's code-quality pass (T10) clean. No behaviour change.

## T7 — Release `v0.4.0` ⬜ (the version, R8)

**Type** ops · **Branch** `e11-t7-release` · **Started** 2027-01-01 · **Blocked by** ~~T9, T3, T4, T6~~ — all done; T8; E10's close (E10-T8's done criteria); Alex's sign-off

Proved on production: tagged and deployed with an ordered deploy document and its rollback to `v0.3.x`; the release notes name
three output changes: B37 and B50 (T9, R7), B50's worded from T9's record (PR #49's body; T9's section above), and the third,
cosmetic — 13 log and exception messages without their trailing citation (T6, Alex 2027-01-01: "strip them"); the same live checks as `v0.3.0`'s — ~~both keys streaming~~ the live key's markets streaming *(amended 2027-01-01, Alex — D50: production no longer streams on the demo key)*, clean heartbeats,
the next archive and prune per key, the dashboards unchanged. Waits on E10's close and Alex's sign-off however early the build
finishes. **Before the production deploy** (added 2027-01-01, Alex; D50 (local is the staging environment; the demo key reserved for
staging)): `v0.4.0` run locally on the IG demo key.

**DoD:** the version confirmed by Alex (R8); `v0.4.0` run locally on the IG demo key against a local Postgres, the demo key reserved
for staging, its lake, backups, dead-man ping and telemetry kept apart from production's, before the production deploy (D50); `v0.4.0`
tagged and deployed from an ordered deploy document with its rollback to `v0.3.x`; the notes naming the three output changes (T9's two, T6's cosmetic third); the live
checks above passed.

## T8 — The docs true for E11 ⬜

**Type** docs · **Branch** `e11-t8-docs-true` · **Started** 2027-01-01 · **Blocked by** ~~T6~~ — done 2027-01-01 (PR #55) *(was T7 — reordered 2027-01-01, Alex)*

D47: every doc citing the moved code — the Field Manual's code paths, the component specs (`docs/design/architecture/components/`),
the runbook's and the deploy's paths, CLAUDE.md, the READMEs, the docs site — audited and made true, each fix described by the code it
describes; a short list of what changed in the PR. **Before T7** (Alex, 2027-01-01: "yes t6 before docs so docs reference the right
names"): built against main after T6 — nothing changes in the code between T6 and the release, so the docs match `v0.4.0`. No longer
folded into E12's audit week; E12 stays the wider overhaul that corrects anything left stale.
