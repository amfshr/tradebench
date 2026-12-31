# E12 📚 The docs overhaul — ticket plans

> The per-ticket planning layer for E12: a design-first rethink of what the docs are missing and how
> they are organised — beyond D47's per-epic truth. The board row stays the index + DoD; this file
> holds the how. **Plans here are living sketches**; real scope changes go through the board.
>
> Sources: Alex, 2026-12-30 — "essentially the docs need a major rehaul", a chapter on "operations, dev ops, deploy, etc, and also
> grafana and the reporting"; backlog **B3**, **B6** and **B7**'s "how we build" guide (folded 2026-12-30); D21 (the docs split
> by audience), D22 (the Field Manual teaches, Architecture specifies), D26 (the Field Manual in parts), D33 (telemetry to Grafana
> Cloud), D34 (the deploy), D47 (the docs true).

**Status: PLANNED** — born 2026-12-30; **not ruled**. T1, the design session, cuts the rest; T2 (the board view) added 2026-12-30 by Alex; T4 (the Grafana dashboards) added 2026-12-31 by Alex. No ticket started.

## Epic shape

**Order** (Claude's recommendation, for Alex at the design sessions): after E11 — the operations chapters may start alongside E11,
since they barely depend on code layout; the code-path chapters wait for E11's moves.

**Candidate new chapters** (for the session — not ruled):
- **The box** — provisioning; what lives where: `/opt/tradebench` (the repo checkout), `/etc/tradebench` (config and secrets),
  Docker's storage under `/var/lib/docker`, the volumes, the systemd units, Tailscale, host patching.
- **The release pipeline** — CI, tags, the image (its Dockerfile and entrypoint), GHCR, `deploy.sh`, rollback.
- **Configuration and secrets** — the env files, the key files, the streams file: who reads what.
- **Backups and restores** — the dumps, the lake, the home mirror, the drills.
- **Monitoring** — Grafana Cloud, each dashboard and panel, the Loki and Prometheus queries, healthchecks.io, what to do when it
  alerts.
- **Operations playbooks** — today's runbook and deploy documents, reorganised.

**Folded from the backlog (2026-12-30):** **B3** (component-reference docs, full per-jar coverage) · **B6** (the Field Manual's
per-part renumbering and name-based cross-references) · **B7**'s "how we build" guide part only (B7's board hygiene and
retrospective practice stay in the backlog).

## T1 — The design session ⬜ (born 2026-12-30)

**Type** design · **Branch** `—` · **Started** — · **Blocked by** —

What is missing; the structure (where each candidate chapter sits against D21/D22/D26 — Field Manual, Architecture, a new
operations track, the User Guide); the audiences — Alex, his brother, Dad, an AI agent — and what each needs to find; B3, B6 and
B7's guide placed; the rest of the epic cut. Output: a dated record in `docs/design/sessions/`, every item ruled by Alex (D13).

## T2 — The board view: a short epic summary on each card, cards of even height, and paging as the epics grow ⬜ (born 2026-12-30)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** —

**Why** (Alex, 2026-12-30): "we need to add to the epic to fix the view in the epic button as the full text drags the obj so far
down … there should be a metadata option to have a concise epic description which is rendered so the epics become boxy and not
unevenly long, and also maybe a click button to scroll/paginate pages as the epics are just going to grow and grow". Today the docs
site (`web/docs`, its board parser `web/docs/src/board.ts`) renders each epic's whole `**Mission:**` paragraph on its card — E9's runs
to ~20 lines — and the list grows with every epic (E0–E12 today, E4–E8 on the horizon).

**Scope (a sketch — the build's to refine):**
- **The field:** a one-line (≤ ~200 characters) epic **summary** in the epic header format — e.g. a `**Summary:**` line beside
  `**Mission:**`; the exact form proposed here and documented in `docs/reference/board-format.md` (a new template field, so Alex
  rules it — D20's lean-fields rule: it earns its place by what the card shows). Note the parser already has a ticket-level
  `summary` (the row's text after the bold title); the epic field is distinct.
- **The parser** reads it; the **card** shows it; the full mission stays on the epic's own page.
- **Even cards:** the summary clamped, the rest behind the epic's page; an epic without a summary falls back to a clamped mission.
- **Paging:** paging, or a "show more"/scroll control, for the epic list.
- **The content:** every open and closed epic on the board given its summary (board-steward's part, once the field is ruled).

**DoD:** the format documented; the parser and its vitest tests extended — an epic without a summary still renders (the clamped
mission as the fallback); every epic on the board given its summary; the site deployed and checked live.

**Order:** not design-gated beyond T1's structure — it is the site's view, not the docs' content, so it can be built before or
alongside T1 (Alex's call at T1).

## T4 — The Grafana dashboards made Alex's: every stream tracked, the panels and knobs friendly ⬜ (born 2026-12-31)

**Type** build · **Branch** `—` · **Started** — · **Blocked by** —

**Why** (Alex, 2026-12-31, right after adding a third market, the Dow `IX.D.DOW.DAILY.IP`, to the live key in place): the
dashboards must track every stream dynamically as markets and keys are added, and the views, panels and variables (the "knobs")
need a touch-up so they are user friendly and show what Alex wants.

**Starting point** (as committed today): three dashboards from E10-T6, `deploy/grafana/collector-overview.json`,
`collector-lookup.json` and `collector-operations.json`. None hard-codes a market. The lookup dashboard has `user`, `key` and
`market` variables from `label_values(tradebench_capture_ticks_total…)`; operations has an `instance` variable; overview has only
its datasource variables. No panel uses `repeat`.

**Scope (a sketch, refined at the session):**
- **A short session first:** Alex says what he wants from each dashboard; Claude brings a strawman (per-stream repeated rows or
  panels, variable defaults and refresh, the layout, and deploy and market-change annotations on the charts so a start-up is not
  read as a fault). Alex's wants recorded.
- **A "minutes without a bar" panel, by key and market — required** (Alex, 2026-12-31): zero on a normal day, a spike only when
  a minute is really lost. It replaces reading the lookup dashboard's "Bars per hour" panel
  (`increase(tradebench_capture_bars_total[1h])`) by eye. Why, observed on production 2026-12-31: that panel is a rolling hour,
  so a market added in place ramps 0→60 over its first hour, a deploy shows as an hour-long dip or ramp (the series relabel at
  `v0.3.0`, the minute lost at a restart), and `increase()`'s extrapolation shows fractions like 58.98 or 61.02 — Alex read these
  as blips though every market made exactly one bar a minute. The panel must not count as missing a minute the market is closed
  or a minute before the market's first record (the same *owed* idea the heal uses), so a quiet overnight DAX minute with no
  trades is distinguishable from a lost one — at the least shown apart. **Question for the session:** how — a metric from the
  collector, or a query over what exists.
- **The rebuild:** the three dashboards rebuilt to it, every panel driven by labels, so a new market or key shows up with no
  dashboard edit; pushed to Grafana Cloud and committed under `deploy/grafana/`.

**DoD:** Alex's wants recorded; every panel driven by labels, none by a named market or key; a market added in place appears on
all three dashboards without an edit (checked on production); the minutes-without-a-bar panel live and reading zero on a clean
day on production; the dashboards' JSON committed and matching what's live; E12's monitoring docs describe the new dashboards.

**Order:** before T3 (the docs audit), so the audit documents the rebuilt dashboards. Not gated on E11. Buildable any time after
T1, or earlier if Alex chooses (like T2).

## T3 — The docs true for E12 ⬜ (born 2026-12-30 — D47; renumbered T2 → T3 2026-12-30; renumbered last once T1 cuts the rest)

**Type** docs · **Branch** `—` · **Started** — · **Blocked by** T1, T2, T4

Blocked, once T1 cuts them, by the epic's last build ticket. Comes after T4, so it documents the rebuilt dashboards. D47's closing audit: every chapter the epic wrote or moved audited against the code and the box as they stand, and made true; the
docs site renders it; a short list of what changed in the PR.
