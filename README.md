# Tradebench

[![CI](https://github.com/amfshr/tradebench/actions/workflows/ci.yml/badge.svg)](https://github.com/amfshr/tradebench/actions/workflows/ci.yml)

**The bench you work at** — a multi-user web platform covering the whole algorithmic-trading
pipeline: collect and store market data, explore it visually with custom indicators, define
strategies in a DSL, backtest them visually or as jobs, and promote proven models to automated
trading bots with risk management and results analytics.

**Backtest-first, live-last.** The product exists to compress the loop between idea and verdict:
run a strategy over years of data and learn it doesn't work *before* caring about a live trade.

- **Product truth:** [`docs/inherited/product-requirements.md`](docs/inherited/product-requirements.md)
  — the PRD (vision, principles P1–P10, platform surface, phasing).
- **Evidence base:** [`docs/inherited/`](docs/inherited/) — the complete seed pack from the
  Python prototype era ([reading order](docs/inherited/seed-pack.md)): the IG broker playbook,
  the engineering playbook, the decisions triage, and the five grill-session records the PRD was
  calibrated from.
- **Work:** [`.claude/tasks/board.md`](.claude/tasks/board.md) — the board (single source of
  truth for epics/tickets).

**Stack:** Java 25 — plain Java for the collector, Spring Boot for the HTTP services to come · React/TypeScript web apps
in `web/` (this monorepo) · PostgreSQL, with Parquet in object storage for the tick record · Redis Streams
(provisional) · Docker · one production environment, deployed by release tag.

**Status:** building. The 24/7 market-data collection service is in production: one collector
process per IG API key under a launcher, ticks and 1-minute bars into Postgres, a daily heal from
IG's history, and a Parquet archive in object storage. The platform app and the strategy DSL come next.

*Predecessor: a private Python prototype (2026) that ran live on IG demo; Tradebench inherits
its lessons, not its code. Strategy definitions and credentials never enter this repository.*

## Licence

© 2026 Alexander Fisher. Source-available under the **[PolyForm Noncommercial
License 1.0.0](LICENSE.md)** (D23). You may read, run, and adapt this code for **non-commercial**
purposes — personal study, research, hobby projects. **All commercial rights are reserved**:
no productizing, deploying as a service, or competing use without written permission. This
repository is public for portfolio and transparency, not as an invitation to commercialise it.
