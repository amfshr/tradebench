# Grafana dashboards (E1-T16)

The collector's three dashboards, kept as code (E1-T16; E10-T6). They live in the Grafana Cloud stack's **Tradebench** folder.

| File | Dashboard | For |
|---|---|---|
| `collector-overview.json` | Collector — overview | Every key at a glance: the launcher, each key's state and restarts, its markets' last ticks, each process's heap, the series in use |
| `collector-lookup.json` | Collector — lookup | By user, key and market: ticks and bars, gaps by origin, the heal, job runs, the tick-gap rhythm (B24) |
| `collector-operations.json` | Collector — operations | A process's deep dive: alive, the belt, outbound calls, the runtime, warnings and errors |

**Trends only.** The record views — the coverage map, gap lists, the catalogue — belong to the platform app,
which reads Postgres (D25 R3). These dashboards answer "is it healthy, and how is it trending".

**The contract.** The `tradebench_*` series the panels query are the collector's metrics
(`market-data-service/…/metrics/CollectorMetrics.java`, `JobMetrics.java`) and the launcher's (`LauncherMetrics.java`),
under the names Grafana Cloud stores them by. Every collector series carries `user`, `source` and `key`, and `market`
where it is a market's; a child's log lines carry the key as `tradebench_key` (its resource attribute `tradebench.key`).
`DashboardsTest` fails the build if a panel queries a series the collector does not emit, calls an unknown
function, or names a data source or an instance of its own (G1: both are personal to the stack) — and if a lookup query
ignores the user or key picked, an overview chart sums across keys, or an operations query reads processes not picked.

**Changing one.** Edit the JSON here, run the build, then push it to the stack under the same `uid` — through the
Grafana MCP server (`update_dashboard`, folder `tradebench`, overwrite), or by importing the file in Grafana's
UI. Edits made only in Grafana's UI are lost at the next push: export them back to this file first.

The data sources are dashboard variables (`$prom`, `$logs`). In the lookup, `$user`, `$key` and `$market` pick what
is shown; in operations, `$instance` picks the processes — the launcher is the box's instance, each key's collector
`<box>-<key>`.

**The series budget (E10-T6, R4).** Grafana Cloud's free tier holds 10,000 active series. A collector costs about 200 for
its runtime and about 110 a market; the launcher 7 a key. The overview's *Metric series, this service now* is the check — a proxy for the account's count, close while this is the only service sending metrics: past
7,000 it turns orange — trim the agent's runtime metrics in the children before adding keys.

**From `v0.3.0` (E10-T8).** The `key` label and the per-key instances exist only from that release; the three were pushed
at its deploy and the old *Collector — domain* (`tradebench-collector-domain`) deleted — the lookup replaces it.
