# core — the shared domain

**What it is.** The Gradle module every service depends on and nothing depends back on: the
value objects and SPIs that define what Tradebench *means* by a market event, by time and by a stream.
No I/O, no framework, no vendor.

## Responsibilities

- **Domain types** (`core.domain`): `MarketEvent` (sealed, permits `Tick` | `Bar1m`),
  `Tick`, `Bar1m`, `OhlcPrices`. Prices are `BigDecimal` at exact wire scale (the prototype's D36); a
  `Bar1m`'s `mid()` is the per-field 1m mid that higher timeframes aggregate from (D15).
- **Time SPI** (`core.time`): `Clock` — two methods, deliberately split: `wallInstant()`
  for stamps and `monotonicNanos()` for spans. `SystemClock` is the only place the platform
  reads a real clock; everything else takes readings as arguments (see the Field Manual on
  [clocks](../../../field-manual/foundations/07-clocks-wall-monotonic-and-sleep.md)).
- **The stream contract** (`core.streams`): what a stream is and the rules every stream keeps,
  shared by whoever saves streams (`control-service`, later) and whoever runs them (the
  collector), so the two can never disagree. `UncheckedMarketStream` is a stream as its source
  holds it; `StreamCatalog` judges them whole — one invalid stream refuses them all
  (`InvalidStreamsException`, naming the stream by id and the rule) — into `MarketStream`s and
  each key's `KeyAssignment` (its owner, `BrokerEnvironment` `demo` | `live`, and markets). The
  rules: ids unique, a key one user's and one environment's, a user at most one demo and one
  live key, at most 20 markets a key (`MARKETS_A_KEY` — IG's 40 subscriptions a
  connection, two a market). No credential field exists; the per-user stream quota is
  `control-service`'s policy, not here.

## Boundaries

- Depended on by `market-data-service`; depends on nothing in-repo (`ig-client` depends on
  nothing of ours either) — both pinned by the collector's `ArchitectureTest` (ArchUnit, in the build).
- The event-stream SPI (one ordered mixed feed) is **parked to E3** — `MarketEvent` and the
  domain types stand; the engine feeder is designed at the E3 engine session.

## Conventions

JSpecify `@NullMarked` from birth (D14); Java 25 (D12). No validating constructors on wire
DTOs — judging market data is a consumer concern (tech-notes).

*Teaches the concepts: Field Manual [ch. 7 — Clocks](../../../field-manual/foundations/07-clocks-wall-monotonic-and-sleep.md).*
