# E13 🚦 The pipelines — ticket plans

> The per-ticket planning layer for E13: every component built, tested, versioned and released on a
> pipeline of its own, with jobs that can be triggered by hand and a dashboard view of the pipelines.
> The board row stays the index + DoD; this file holds the how. **Plans here are living sketches**;
> real scope changes go through the board.
>
> Sources: the E11 design session `docs/design/sessions/2026-12-31-the-readable-collector.md` — **R11** (the pipelines as an
> epic of their own; confirmed by Alex 2026-12-31) and its versioning section (when a component goes to 1.0); the CI
> pipeline stages sketch (the board's Waits, 2026-09-28 — PR lane, main lane, release lane; artifact naming, required checks);
> D13 (the design session first), D34 (images from GitHub Actions), D47 (the docs true), D49 (the ArchUnit boundary test, "a good
> thing to learn and be able to add to the pipeline").

**Status: PLANNED** — born 2026-12-31 from the E11 design session; **not ruled**. Every ticket below is *proposed — for the design
session*: T1 cuts, reshapes or drops T2–T6. No ticket started, no branch cut.

## Why

Alex, 2026-12-31: "maybe a small epic to improve and update the github actions; when i have multiple components i will want to be
able to automate the builds and version the components separately, and be able to trigger certain jobs; i think the best thing we
could add is a dashboard diagram view instead of the plain github actions list; like each component should have its own pipeline,
with its own relevant test suites, like unit integration which happen in the build and then any extra acceptance tests, like sh
scripts, and other cli tool checks".

## Epic shape

**Today** (`.github/workflows/` on main, 2026-12-31): five workflows —
- `ci.yml` — one `build` job for everything, on every PR and push to main: the G1 gitleaks scan, `./gradlew build` over every
  module, then the shell tests `deploy/test/deploy-test.sh`, `deploy/test/backup-test.sh` and `scripts/test/r2-mirror-test.sh`;
- `web-ci.yml` — the docs site, on PRs touching `web/`, `docs/` or the board;
- `pages.yml` — the docs site deployed on a push to main touching those paths;
- `release.yml` — one image, on a `vX.Y.Z` tag or by hand;
- `replay-acceptance.yml` — the replay acceptance, nightly 03:17 UTC and by hand.

One version line (`v0.3.1` today) covers every component.

**Not here:** E11-T2 — the Actions off Node 20, `setup-java@v5`, test reports kept on a failed build (B42, B27, B18) — stays in
E11, small, as the safe base for E11's diff (R11).

**Order across epics:** after E11 and E12, before or alongside E9 — Alex's call. Alex's own order (2026-12-31) after E11 runs E12,
then B51, then `control-service` (E9); E13 is not yet placed in it.

## T1 — The design session ⬜ (proposed — for the design session)

**Type** design · **Branch** `—` · **Started** — · **Blocked by** —

Claude proposing and Alex ruling (D13). The items:
- **The pipeline per component** — which components (`market-data-service`, `core`, `ig-client`, `web/docs`; later
  `control-service`, `web/platform`); a workflow each or path-filtered jobs; the lanes — unit and integration in the build, then
  acceptance (the shell tests, the replay acceptance, CLI checks); what a library's change re-runs downstream.
- **Per-component versioning and release** — the tag form (e.g. `market-data-service/v0.4.0`), what triggers a release, what
  `release.yml` and `deploy.sh` accept.
- **When a component goes to 1.0** — the record's versioning section: each component once its contract is declared stable for
  users other than Alex (for `control-service`, its REST API; for the collector, the lake layout and the streams format frozen —
  likely at E9).
- **Triggerable jobs** — which jobs Alex wants to run by hand, and with what inputs.
- **The dashboard view** — where it lives (e.g. the docs site reading the GitHub API, or another view) and what it shows.
- **The CI pipeline stages sketch** (2026-09-28, the board's Waits) — PR, main and release lanes, artifact naming, required checks.
- **Backlog B52** — per-service `deploy/<service>/` folders, if a per-component layout earns them.

Output: a dated record in `docs/design/sessions/`; a decision entry for any standing rule; T2–T6 cut or reshaped from it.

## T2 — A pipeline per component, with its lanes ⬜ (proposed — for the design session)

**Type** ops · **Branch** `—` · **Started** — · **Blocked by** T1

Each component's own workflow or path-filtered job: unit and integration tests in the build; its acceptance lanes after — the
shell tests (`deploy/test/*.sh`, `scripts/test/*.sh`), the replay acceptance, CLI checks. A workflow change is not docs-only — its
own PR.

**DoD:** each component's pipeline green on a PR touching it, and only its own lanes run; every check today's CI runs still runs
somewhere; CI green on the PR.

## T3 — Per-component versioning and release ⬜ (proposed — for the design session)

**Type** ops · **Branch** `—` · **Started** — · **Blocked by** T1, T2

Each component tagged and released on its own (the tag form T1's — e.g. `market-data-service/v0.4.0`); `release.yml` and
`deploy.sh` following.

**DoD:** a component released from its own tag without another's; the release lane proven by a dry run or a throwaway tag; the
runbook's release steps true.

## T4 — Triggerable jobs ⬜ (proposed — for the design session)

**Type** ops · **Branch** `—` · **Started** — · **Blocked by** T1

The jobs T1 rules runnable by hand (`workflow_dispatch`, with inputs where they serve). Today only `release.yml` and
`replay-acceptance.yml` can be.

**DoD:** each ruled job runnable by hand from GitHub, proven by a run.

## T5 — The pipeline dashboard view ⬜ (proposed — for the design session)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** T1, T2

"A dashboard diagram view instead of the plain github actions list": each component's pipeline and its lanes drawn as a diagram
with each lane's latest state — e.g. on the docs site (`web/docs`) from the GitHub API, or another view (T1's).

**DoD:** the view live, showing every component's pipeline and the latest run of each lane; checked live.

## T6 — The docs true for E13 ⬜ (proposed — for the design session; renumbered last once T1 cuts the rest)

**Type** docs · **Branch** `—` · **Started** — · **Blocked by** the epic's last build ticket (T3, T4 and T5 until T1 cuts them)

D47: every doc describing CI, the release or the deploy — the runbook, the deploy documents, the Field Manual, CLAUDE.md, the
READMEs, the docs site — audited against the pipelines as shipped and made true, each fix described by what it describes; a short
list of what changed in the PR.
