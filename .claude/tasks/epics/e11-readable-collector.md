# E11 🧹 The readable collector — ticket plans

> The per-ticket planning layer for E11: `market-data-service`, `core` and `ig-client` restructured
> and cleaned so they read easily — packages to a ruled map, the oversized classes split, comments
> that explain instead of narrating, names that scan — with **no behaviour change**, as a release of
> its own (`v0.4.0`). The board row stays the index + DoD; this file holds the how. **Plans here are
> living sketches**, refined (not re-approved) when `/start-ticket` picks a ticket up; real scope
> changes go through the board.
>
> Sources: backlog **B46** (the core — captured 2026-12-19, widened 2026-12-23; its *When* ruled
> 2026-12-23: after E10-T8 and `v0.3.0` settled, before E9-T8); B4, B5, B15, B18, B27, B37, B42, B50
> (folded 2026-12-30); E10-T5's R11 (per-service config folders, "done with B46" — the E10 plan
> §T5); D13 (the design session first), D14 (`@NullMarked` packages from birth — every new package),
> D44 (the collector's entry point — `CollectorConfig`, `ApiKeyCapture`, `Workers`), D45 (the
> control-plane pattern E9-T8 builds on), D47 (the docs true).

**Status: PLANNED** — born 2026-12-30 (Alex: "can we also plan the epic where we restructure and clean up the collector, we could
pull some relevant backlog items off the board"); **not ruled**. Every ticket below is *proposed — for the design session*: T1
rules the map and cuts, reshapes or drops T2–T8. No ticket started, no branch cut.

## Epic shape

**Why now, and why not later.** B46's *When* (ruled 2026-12-23): after `v0.3.x` has run settled — a structural change under the
four bundled E10 tickets would make a bad deploy undiagnosable — and before **E9-T8** (the control-service fetch), which rewrites
`StreamSource`, the launcher and `app` and needs the `core` boundary this epic draws. Better written into the new structure than
moved after.

**No behaviour change.** Every move is mechanical; every behavioural test stays green and none is deleted without a recorded
reason. The two folded items that do change observable output — **B37** (an event's severity) and **B50** (a count in the heal's
`job_runs` detail) — are for the session: ride `v0.4.0`, or ship as a small fix before it.

**Build order (proposed):** T1 the session → T2 CI first (a safe base for a large diff) → T3 the packages → T4 the classes and T5
`ig-client` (either order, both after T3) → T6 comments and names (after the splits, so no comment is rewritten twice) → T7 the
release → T8 the docs true (D47, the epic's last ticket).

**Order across epics** (Claude's recommendation, for Alex at the design sessions): E10 closes (T8, T10, T11) → **E11** → **E12**
(the docs overhaul — its operations chapters may start alongside E11, since they barely depend on code layout) → E9.

## Folded from the backlog (2026-12-30)

| Item | What | Proposed home |
|---|---|---|
| **B46** | readable code — the packages, the oversized classes, the history-narrating comments, the sentence names (the core of the epic) | T1, T3, T4, T6 |
| **B42** with **B27** | the GitHub Actions off Node 20, `setup-java@v5` (B27 superseded by B42) | T2 |
| **B18** | CI keeps no test reports; the intermittent store test (`PostgresStoreTest`) | T2 |
| E10-T5's **R11** | per-service config folders, `deploy/<service>/` (Dockerfile, entrypoint, env examples) | T3 |
| **B4** | `ig-client` default assembly — its trigger, a second composition root, judged met by the launcher (E10-T5); T1 confirms | T5 |
| **B5** | `ig-client` REST segregated by category | T5 |
| **B15** | the belt re-review's remaining lows and small cleanups — each re-checked against E10's code first (e.g. 20 (h) names `TRADEBENCH_EPICS`, retired at E10-T3) | T6 |
| **B37** | the teaching resubscribe at INFO, not WARN | T6, or a small fix (the session) |
| **B50** | the heal's `expected` counts minutes a key did not owe | T6, or a small fix (the session) |

## For the design session (T1)

- **Which of B46's four parts felt hardest** — packages, oversized classes, comments, names (Alex has not said; B46 asks).
- **The package map** for each module — B46's paradigms (package-by-layer, by-feature, hexagonal, Java modules) and its
  illustrative target (`app`, `capture`, `belt`, `heal`, `archive`, `jobs`, `telemetry`, `domain`, `db`); its cautions: Java has no
  sub-package visibility, so prefer one package per feature with a shallow split; a shared package holds only values several
  features share.
- **The boundary test** — ArchUnit (a test dependency) or a plain test over the class graph; what it pins.
- **Each oversized class's split** — after the map.
- **The comment and test-naming conventions** — sparse comments, contracts in javadoc, inline only for invisible constraints;
  how short a test name is.
- **B37 and B50** — in `v0.4.0` or a small fix before it (both change observable output).
- **The version** — `v0.4.0` (an internal move changes no deployable contract; B46's versioning note) or Alex's "1.x → 2.x".
- **The ticket cut** — T2–T8 as proposed, or reshaped.

## T1 — The design session ⬜ (proposed — for the design session)

**Type** design · **Branch** `—` · **Started** — · **Blocked by** E10-T8, E10-T10, E10-T11

The items above, Claude proposing and Alex ruling (D13). Output: a dated record in `docs/design/sessions/`; a decision entry if a
ruling sets a standing rule (the package map and the comment convention likely do); T2–T8 cut or reshaped from it.

## T2 — CI first ⬜ (proposed — for the design session)

**Type** ops · **Branch** `—` · **Started** — · **Blocked by** T1

B42 with B27: every pinned action to its current major (read each release's notes; SHA pins kept), the release lane proven by a dry
run or a throwaway tag. B18: test reports (`**/build/test-results/**`) uploaded on a failed build; the intermittent
`PostgresStoreTest` case fixed from that evidence, or quarantined with its reason. A workflow change is not docs-only — its own PR.

## T3 — The packages ⬜ (proposed — for the design session)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** T2

The mechanical move to T1's map across `core`, `ig-client` and `market-data-service`; `@NullMarked` package-info on every new
package (D14); the boundary test, mutation-verified (a planted cross-boundary import turns it red); `deploy/<service>/` for each
service's Dockerfile, entrypoint and env examples (R11), with `deploy.sh`, the compose files and the release workflow following.
Git follows the renames (`git log --follow`). No behaviour change.

## T4 — The oversized classes split ⬜ (proposed — for the design session)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** T3

Counted 2026-12-23 on main `d7a610e` (B46): `Supervisor` 680 lines, `PostgresHealStore` 519, `Launcher` 453, `Pump` 426,
`IgStreamControl` 384, `ApiKeyCapture` 345 — re-counted at the start. Each split to T1's shape; the existing tests green without
loosening; each new seam's tests mutation-verified.

## T5 — `ig-client`: a default assembly and REST by category ⬜ (proposed — for the design session)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** T3

B4: a factory or builder wiring the behavioural defaults only (`SystemClock`, `Sleeper.SYSTEM`, the pacer policy) — never machine
config (G1) — the full constructors kept for tests. B5: `IgRestClient` split into category role interfaces (market data, dealing,
accounts, history, operations), each consumer depending on its slice.

## T6 — Comments and names ⬜ (proposed — for the design session)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** T4, T5

The ~250 comment lines that cite a ticket, decision or review (248 counted 2026-12-23 on `d7a610e`) removed or rewritten to say
only what the code cannot; test names shortened to T1's convention; B15's small cleanups, each fixed or recorded moot with its
reason; B37 and B50 if T1 places them here.

## T7 — Release `v0.4.0` ⬜ (proposed — for the design session)

**Type** ops · **Branch** `—` · **Started** — · **Blocked by** T3, T4, T5, T6

No behaviour change, proved on production: tagged and deployed with an ordered deploy document and its rollback to `v0.3.x`; the
same live checks as `v0.3.0`'s — both keys streaming, clean heartbeats, the next archive and prune per key, the dashboards
unchanged.

## T8 — The docs true for E11 ⬜ (proposed — for the design session)

**Type** docs · **Branch** `—` · **Started** — · **Blocked by** T7

D47: every doc citing the moved code — the Field Manual's code paths, the component specs (`docs/design/architecture/components/`),
the runbook's and the deploy's paths, CLAUDE.md, the READMEs, the docs site — audited against `v0.4.0` and made true, each fix
described by the code it describes; a short list of what changed in the PR.
