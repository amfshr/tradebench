# E12 📚 The docs overhaul — ticket plans

> The per-ticket planning layer for E12: a design-first rethink of what the docs are missing and how
> they are organised — beyond D47's per-epic truth. The board row stays the index + DoD; this file
> holds the how. **Plans here are living sketches**; real scope changes go through the board.
>
> Sources: Alex, 2026-12-30 — "essentially the docs need a major rehaul", a chapter on "operations, dev ops, deploy, etc, and also
> grafana and the reporting"; backlog **B3**, **B6** and **B7**'s "how we build" guide (folded 2026-12-30); D21 (the docs split
> by audience), D22 (the Field Manual teaches, Architecture specifies), D26 (the Field Manual in parts), D33 (telemetry to Grafana
> Cloud), D34 (the deploy), D47 (the docs true).

**Status: PLANNED** — born 2026-12-30; **not ruled**. T1, the design session, cuts the rest. No ticket started.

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

## T2 — The docs true for E12 ⬜ (born 2026-12-30 — D47; renumbered last once T1 cuts the rest)

**Type** docs · **Branch** `—` · **Started** — · **Blocked by** T1

Blocked, once T1 cuts them, by the epic's last build ticket. D47's closing audit: every chapter the epic wrote or moved audited against the code and the box as they stand, and made true; the
docs site renders it; a short list of what changed in the PR.
