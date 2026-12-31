# Tech Notes — language, stack, and code conventions

> **What this is.** The technical-choices companion to `architecture/README.md`: what we build
> with, which language features we use and avoid, and the code conventions that don't fit
> in CLAUDE.md's short form. Each section links its ruling (D-numbers). Living document —
> grows a section per settled area; **frontend section reserved** (Alex has ideas; written
> with E2 planning). Status: v1, 2026-09-27.

## 1. Stack at a glance

| Layer | Choice | Ruling / why |
|---|---|---|
| Language | **Java 25 LTS** (toolchain-pinned per module) | D12 — start on the current LTS, no mid-life JDK bump |
| Build | **Gradle 9.8, Kotlin DSL, version catalog, wrapper-pinned** | D12; catalog = one place for every version |
| App framework | **Spring Boot — apps only, never libraries** | build plan §2; `ig-client`/`core` stay framework-free |
| JSON | Jackson (databind) | boring, universal; exact-decimal config mandatory (see §4) |
| Null-safety | **JSpecify 1.0, `@NullMarked` packages** | D14 (see §3) |
| Testing | JUnit 6, fakes-first; Testcontainers (T4+); golden wire fixtures | doctrine: playbook §2 / G5 |
| DB | PostgreSQL + Flyway from V1 | PRD §10; user + source columns from day one |
| Messaging | Redis Streams (provisional) | D4 — Kafka is a gated re-decision |
| Web | React/TypeScript apps, own toolchain in `web/` (`docs` live, `platform` seat) | D3/D11/D18; §6 |
| Deploy | Docker, Linux only; production by release tag (`deploy/deploy.sh <tag>`) | PRD §10 — no Windows target, ever |

## 2. Java language & feature policy

- **LTS-only runtime** (currently 25); non-LTS features wait. **No preview features** on
  `main` — anything `--enable-preview` is someone's experiment branch, not the build.
- **Records for value types** — wire DTOs, domain values, config carriers. A record with
  validation lives in a compact constructor (`IgCredentials` is the pattern).
- **Sealed hierarchies** where the domain is genuinely closed (expected: DSL AST nodes,
  engine events). Don't seal speculatively.
- **Virtual threads** are the intended concurrency model for the service's blocking work
  (JDBC, queue drains) — decided properly at T4/T5 when the writer lands, not by default.
  *(As built, the collector uses none: its workers are a handful of named platform threads,
  watched by `app.Workers` — the daily jobs' a single-thread scheduled executor.)*
- **`BigDecimal` for every price/money value, wire scale preserved** (D36 exact-arithmetic
  discipline). `double` never touches a price. Jackson must be configured:
  `USE_BIG_DECIMAL_FOR_FLOATS` + `STRIP_TRAILING_BIGDECIMAL_ZEROES=false`.
- **`Optional` as a return type only** — never a field, parameter, or collection element.
  Absent fields inside types use `@Nullable` (§3); absent results at API boundaries may use
  `Optional`.
- **Time**: injectable clocks everywhere; monotonic (`nanoTime`-shaped `LongSupplier`) vs
  wall time explicitly distinct; UTC in storage, zone conversions in code at check-time.
- **Package-by-feature** inside modules (`ig.session`, `ig.rest`), not package-by-layer.
- **Comments are lean** (Alex's ruling, 2026-09-28): javadoc for public contracts,
  one-liners preferred; inline comments only for invisible constraints (doctrine that the
  code cannot show); no narration of what the next line does.
- **Package taxonomy is function-named, never layer-named** (Alex, 2026-09-28 —
  market-data-service: `app` / `ingest` / `store`, with `supervise` / `coverage` / `eod`
  seats reserved; as built, `eod` became `jobs` / `heal` / `archive`, beside `events`,
  `metrics`, `streams` and `launcher`); **a class never repeats its package name as a redundant prefix**
  (`ingest.Buffers`, not `ingest.IngestBuffers`; role *suffixes* like `store.PostgresStore`
  are fine); stores are named role-with-technology (`PostgresStore`, `S3ObjectStore` — the
  `JdkHttpTransport` pattern).
- **Nesting rule:** nest types that form one contract with no independent life (the
  `StreamTransport` seam family — JDK precedent: `Flow`, `Map.Entry`); top-level for anything
  callers hold in its own right (`IgStreamSession`). Private impl/test helpers nest freely;
  promote on second use.

## 3. Null-safety: JSpecify `@NullMarked` (D14)

**The convention:** every production package is `@NullMarked` from birth via
`package-info.java` — *everything is non-null unless annotated `@Nullable`*. The
annotation burden lands on the rare nullable spots, which is exactly where reader
attention belongs. `org.jspecify:jspecify` is an `api`-scope dependency (annotations
appear in public signatures; it's ~3KB, zero transitive deps).

Rules of thumb:

- `@Nullable` marks **genuine domain absence** (`PricePoint.lastTraded` — not every
  instrument trades; `IgApiException.errorCode` — not every failure carries a code).
  If null would be a *bug* rather than a meaning, don't mark it — **enforce it** (throw
  naming the field; see `requireDecimal` in `IgRestClient` — adopting D14 immediately
  surfaced that bid/ask were silently nullable, and the fix was fail-loud, not
  `@Nullable`). Annotations describe contracts; they are not a substitute for validation.
- **New package ⇒ new `package-info.java` with `@NullMarked`** — part of the package's
  birth, never retrofitted later.
- **Tests are not annotated** — signal belongs in production contracts.
- **Interop caveat:** unannotated third-party APIs (Jackson, the JDK's older corners)
  yield "unspecified nullness" — treat their returns as nullable at the boundary and
  normalise immediately (null-check or fail loud); never launder them straight into a
  non-null field.
- Why JSpecify over the alternatives (JetBrains/`javax.annotation`/Checker): it's the
  spec the ecosystem converged on (JetBrains, Google, Spring aligned); one standard,
  tool-enforced in IntelliJ, no framework baggage.

## 4. Wire & serialization conventions

- Parsing is **tree-based and explicit** (`readTree` + typed extraction), not annotated
  DTO binding — the wire shape stays visible, and partial/malformed input hits explicit
  policy instead of silent defaults.
- **Never guess about ambiguous wire data** — a candle without `snapshotTimeUTC`, a price
  point without bid/ask: throw naming the field (P9). Callers own blast-radius policy. The one
  named exception is a *shape seen on the wire*, typed rather than guessed: IG's **empty
  candle** — all eight bids and asks `null` (captured 2026-11-26) — is reported beside the
  candles as `EmptyCandle`; any other partial candle is still refused (E10-T1, B31).
- **Wire DTO records carry no validating constructors** — the stream parsers' never-throw
  contract depends on it: an odd-but-well-formed update (ask < bid, high < low) must parse
  and flow; judging market data is a consumer concern, never the wire layer's. Validation
  in a wire record = a hidden throw inside "never throws".
- **Golden fixtures carry provenance** (`ig-client/src/test/resources/wire/README.md`):
  playbook-anchored vs authored vs corroborated, re-goldened at first live contact.
- External API knowledge lives in `docs/reference/` (e.g. the scraped IG reference), never
  only in code comments.
- **SQL naming** (Alex, 2026-09-28): snake_case, plural table names; **every timestamp
  column carries the `_utc` suffix** and is `timestamptz` (`ts_utc`, `start_utc`,
  `event_time_utc`, `started_utc`); databases are service-named inside the platform-named instance
  (`tradebench-postgres` → `market_data`, D17); Tradebench's local Postgres port is 5435
  (5432–5434 are other projects on Alex's machine).
- **Wire vs domain naming:** wire DTOs are named by wire concept (`TickUpdate`,
  `PriceCandle`); the plain nouns (`Tick`, `Bar1m`) belong to the domain. Compact wire
  keys (`ltv`) are fine when the Java name spells it out.

## 5. Dependency policy

Every dependency earns its place. The libraries' production set is small: `core` has
JSpecify alone; `ig-client` adds Jackson and the Lightstreamer SDK. The collector adds what
its jobs need — Jackson's YAML (the streams file), Resilience4j's retry, the OpenTelemetry
API, the Postgres driver, HikariCP, Flyway, DuckDB (the archive's Parquet), the AWS S3 SDK
on its URL-connection client, and SLF4J's JUL binding at runtime. Libraries
(`core`, `ig-client`) stay framework-free — their consumers include contract tests and
throwaway CLIs that must not drag Spring. Version catalog is the single source of
versions; wrapper pins Gradle; toolchain pins Java.

## 6. Frontend — reserved (provisional shape agreed 2026-09-28)

Structure ruled 2026-09-28 (D18, supersedes the provisional `frontend/` naming):
**`web/` is the workspace root** (own lockfile/toolchain; CI job keyed on `web/**`),
its apps named for the domains they serve: **`web/docs/`** — the one docs site, live at
`docs.tradebench.amfshr.dev` (all static documentation: product, book, architecture,
decisions, the board section, later DSL + API references — one site, never a second until
something real forces it) — and **`web/platform/`** (seat) — the product SPA at
`tradebench.amfshr.dev` (PRD sub-platforms as feature folders/routes, never
micro-frontends: P7 applies to JS too). `shared/` is born only when both apps prove a
need. The pleasing symmetry is deliberate: `/docs` is the words, `web/docs` the site that
renders them.
Docs split by altitude: frontend design truth in `docs/design/`, component-level docs with
the code.

## 7. Logs and metrics (E1-T16)

- **Logs follow D37:** a `WARN ` or `ERROR ` tag leads any line that reports something degraded or lost
  (`LogLine`), one line per meaningful outcome, the libraries' SLF4J routed to JUL, no `.env` value
  in a line beyond the `[instance]` prefix every line carries. A service's `LogLevelsLintTest` keeps the tags from drifting.
- **Metrics through the OpenTelemetry API only** — no Micrometer, no Spring; the Java agent (D33) supplies
  the SDK and the export. Names are `tradebench.<area>.<thing>`; `user`, `source` and `key` on every collector
  series (CLAUDE.md's first-class dimensions; the key, E10-T6), `market` where there is one; the service name and
  `instance` are the agent's resource labels. A resource attribute the stack does not promote to a label stays out of
  the metrics but reaches Loki as structured metadata — so a child's `tradebench.key` filters its log lines. A label named `job` collides with Prometheus's own, hence `job_name`.
- **A metric's name, unit and kind are a contract** with `deploy/grafana/` (Prometheus derives the stored
  name from all three); a test pins them, and the dashboards are checked-in JSON a test reads against that contract.
