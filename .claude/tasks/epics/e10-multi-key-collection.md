# E10 🗝️ Multi-key collection — ticket plans

> The per-ticket planning layer for E10: the collector runs any number of IG keys, one process per
> key, each streaming several markets; it takes its jobs from a source that is a local file today and
> `control-service` tomorrow; it changes a key's markets in place without disturbing the others; and
> it is monitored per key and per market. The board row stays the index + DoD; this file holds the
> how. **Plans here are living sketches**, refined (not re-approved) when `/start-ticket` picks a
> ticket up; real scope changes go through the board.
>
> Sources: the design session `docs/design/sessions/2026-12-13-multi-key-collection.md` (CLOSED,
> R1–R10; Alex: "yes that looks right, go ahead and write up E10"); decisions **D41** (users, keys
> and jobs) and **D42** (the launcher per key; markets changed in place); D16 (one key per account;
> users' credentials as app-encrypted data), D25 (the heal's observation; the event log), D32 (3)
> (notify-then-fetch — E9-T8), D40 (NASDAQ the second market), D39 (the Parquet archive is the tick
> record; `reload-ticks`); backlog B1 (its remainder), B17, B30, B31, B32, B33 (all folded in
> 2026-12-13); the broker playbook §6–§7 (40 subscriptions a connection; one connection a key).
> Added 2026-12-19: the session `docs/design/sessions/2026-12-19-the-collectors-entry-point.md` (CLOSED, R1–R6)
> and **D44** (the collector's entry point — T10).
> Added 2026-12-20: **D45** (the control-plane pattern — `control-service` owns desired state, a nudge through a
> transactional outbox, each service fetches its slice and reconciles level-triggered and keeps its last state while
> `control-service` is away; no service reads another's control database, not even through views; market data read
> directly, D17, D43 — T4's reconcile is its first instance; main `f23ec9e`).
> Added 2026-12-29: **D47** (every epic closes with its docs true — T11, the epic's last ticket).

**Status: ACTIVE** — born 2026-12-13 from the design session; **T1 ✅ done 2026-12-13** (PR #36, merge `32c20bd`); **T2 ✅ done 2026-12-14** (PR #37, merge `35f2230`); **T3 ✅ done 2026-12-15** (PR #38, merge `d920d56`; the job model and its source — streams, R1–R9, §T3); **T9 ✅ done 2026-12-19** (PR #39, merge `40c78bf`; the lake layout `user=<id>/feed=<feed>/market=<epic>/date=<day>/` and its own buckets, D43, §T9; B44's cleanup PR #40, merge `958aa7c`); production runs **`v0.2.5`** (tagged on `40c78bf`, deployed 2026-12-19 09:56Z) — `v0.2.4` before it (tagged on `d920d56`, deployed 2026-12-15 22:15Z, DAX and NASDAQ from `/etc/tradebench/streams.yaml`), `v0.2.2` before that; **`v0.2.3` is a stray tag** (on `ff5aa91`, the same code as `v0.2.2`, never deployed). **T10 🔶 started 2026-12-19** (the collector's entry point — the `Main`/runnables discussion made a ticket, R1–R6, D44, §T10) — **merged 2026-12-19** (PR #41, merge `72e174d`, tagged **`v0.2.6`**; D44 amended the same day, `951b519`), ~~**not deployed**: midweek after 22:00 UTC, after Monday 2026-12-21's archive check (Alex, 2026-12-19) *(the check passed 2026-12-21 — the deploy any weekday evening after 22:00 UTC)*~~ — **never deployed** (T8's nod, R1, 2026-12-26: straight to `v0.3.0`; T10 closes with T8's live check). **T4 ✅ done 2026-12-21** (PR #42, merged by Alex 2026-12-21T10:29:45Z, merge `8133ce7`; started 2026-12-19, its design nod ruled 2026-12-20, R1–R10, §T4 — designed for the database source, R10; built 2026-12-20 on `e10-t4-live-markets`, the doctrine review pass-with-findings all addressed, finding 9 a constraint carried to T5's nod; two additions ruled at the build, Alex, 2026-12-20 — the removed market's last day read from the record; **D45**, the control-plane pattern; B14 and B34 closed with it); not deployed — ships in `v0.3.0` (T8), its live check T8's. **T5 ✅ done 2026-12-22** (PR #43, merged by Alex 2026-12-22T10:41:13Z, merge `781c9e7`; its design nod ruled 2026-12-21, R1–R11, §T5 — Alex's amendment on keys and environments R10; built 2026-12-21 on `e10-t5-launcher`; the four items built beyond the nod accepted at the PR 2026-12-22; B48 built in it at Alex's word on the PR; B48 and B1 closed with it); not deployed — ships in `v0.3.0` (T8), its live check T8's. **T6 ✅ done 2026-12-23** (PR #44, merged by Alex 2026-12-23T10:39:23Z, merge `d7a610e`; its design nod ruled 2026-12-22, R1–R7, §T6; built 2026-12-22 on `e10-t6-observability`; the doctrine review passed with findings → addressed; the five items built beyond the nod accepted by Alex's merge); not deployed — ships in `v0.3.0` (T8), its live check and the dashboards' push T8's. **T7 ✅ done 2026-12-26** (PR #45, merged by Alex 2026-12-26T11:32:50Z, merge `ed0ef4f`; tick retention — its design nod ruled 2026-12-23, R1–R8, §T7: 14 days in Postgres, a day pruned only once its archive is verified, row deletes not partitions (the partition model backlog B49), the re-archive guards, B39 folded in; the rule recorded as D46; built 2026-12-23 on `e10-t7-tick-retention`, the doctrine review passed with findings → all addressed, 32 breaks all red; the three items for the PR accepted by Alex's merge, not ruled in words, §T7; B33 and B39 closed with it); not deployed — ships in `v0.3.0` (T8), its live check T8's. **T8 🔶 started 2026-12-26** (release `v0.3.0` — its design nod ruled 2026-12-26, R1–R7, §T8: straight over `v0.2.5`, `v0.2.6` never deployed; Sunday 2026-12-27 before 23:00 UTC; the second key Alex's IG live key `platform-live`; the in-place add Monday 2026-12-28; the restore drill per key Tuesday 2026-12-29; one ordered deploy document; done after 48 h of both keys, then E10 closes); not deployed. *The window moved 2026-12-29 (Alex): the deploy Tuesday 2026-12-29 ~22:15 UTC, the in-place add Wednesday 2026-12-30, the restore drill Thursday 2026-12-31 (§T8).* **T11 ⬜ cut 2026-12-29** (the docs true for E10, D47 — after T8's deploy; E10 closes after T8's R7 and T11, §T11). **The rest of E10 ships as one release** (Alex, 2026-12-19): T4–T7 merged as each is done, released together as `v0.3.0` (T8).

## Epic shape

**Build order:** T1 is independent — it can go first or alongside anything. The spine is
T2 (several markets, at startup) → T3 (the job model and its source) → T9 (the archive bucket layout)
→ T10 (the collector's entry point) → T4 (live add and remove) → T5 (the launcher) → T6 (per-key
observability) → T8 (release `v0.3.0`) → T11 (the docs true, D47 — after T8's deploy; E10 closes after T8's R7
and T11).
T9 must land before T5 (where each key writes its own prefix, D42 R8); whether it runs before T4 or
alongside it is T9's nod's call (*T9 cut 2026-12-14, the T3 nod's R6*). T10 lands before T4 — its own
PR and its own release (*T10 cut 2026-12-19, D44, R5*). T7 (tick retention) follows T2 — NASDAQ is
B33's trigger.

**The release plan for the rest of the epic (Alex, 2026-12-19):** "i think we might try and not cut and bundle in the
rest of the epic in a single cut" — no more per-ticket releases after `v0.2.6` (T10): T4, T5, T6 and T7 merge to main as
each is done and ship together as **`v0.3.0`** (T8). So T4 no longer waits on `v0.2.6`'s deploy — only on T10's merge
(PR #41, 2026-12-19); a ticket's "live" check moves to T8.

*Alex's sequencing (2026-12-16, after T3):* T9 ✅ → T10 (the `Main`/runnables discussion, now a ticket) → T4 →
T5 → T6 → T7 (with B39) → T8. *(Amended 2026-12-19: the discussion on the collector's `Main` and its
runnables — "Alex's item, not a ticket" — was held and made a ticket, T10, D44.)*

**Every ticket:** a design nod (D13) before the code; every behavioural test mutation-verified
(G5); the doctrine review before the PR. Docs that cite moved code kept true (the Field Manual,
the runbook, `docs/design/architecture/components/market-data-service.md`). *(Added 2026-12-29, D47:)* the epic's last
ticket, T11, audits every doc citing the epic's code or behaviour and makes it true; E10 does not close until it is done.

**What carries over unchanged** (B1's 2026-10-03 review): the belt is per-connection instance
state, nothing static; the schema already keys every row on `(user, source, …)` (D17) and, with
one key per environment, the key *is* the source (D41 — no migration); the transport already does
per-item subscribe and unsubscribe (E1-T5 slice C). **What is new:** a job model and its source,
a runtime-changeable watch list, a process launcher, a per-key lock, per-stream metrics.

**Out of scope here** (E9's, D42/R10): each user's own pages — their jobs, writing jobs, managing
keys, the platform data shared with them, downloads — and the per-user stream quota
(`control-service` enforces it when a job is saved, D41). The collector enforces only IG's hard
limits and refuses an invalid job (P9).

---

## T1 — Collector correctness ✅ (done 2026-12-13 — PR #36, merged by Alex, merge `32c20bd`; not deployed — ships with `v0.3.0`, T8; started and the design nod held 2026-12-13, Alex — D13; *2026-12-13, Alex's T2 ruling: now ships with `v0.2.2`, carrying T1 and T2*)

**Type** build · **Branch** `e10-t1-collector-correctness` (cut from main `0664e50`, 2026-12-13) · **Started** 2026-12-13 · **Blocked by** —

**What it is:** two small findings from Alex's 2026-12-13 review of the heal and the dashboards,
folded together (B31, B32). Independent of the rest of the epic.

- **B31 — ~~a one-sided~~ an empty IG candle counts as absent at IG** *[premise corrected 2026-12-13 — see
  "Correction" below]*. On 2026-11-26 IG's price history returned ~~a candle with no bid~~ an empty
  candle; the heal refuses partial candles (tech-notes §4: never guess), so it failed that day four
  nights running and the day's 140 missing minutes stay open. Ruled direction (Alex,
  2026-12-13): a candle missing a side writes **no bar**, the minute is closed `tickless_at_source`, and
  the candle is noted in the run's detail. Where the refusal lives today: `ig-client`'s
  `IgRestClient` (`price point missing required field`) — the nod settles whether the client hands the
  heal a typed one-sided point or the heal reads the refusal; a malformed candle of any other shape
  stays a refusal (never guess). *[Superseded by the nod's R1, below: only the empty shape is
  absent at source; a one-sided candle stays a refusal.]*

  **Correction (2026-12-13, observed — not inferred).** The original text above said IG returned "a candle
  with no bid" (a one-sided candle). A gated probe, `EmptyCandleProbe`, run by Alex on 2026-12-13, read the
  whole of 2026-11-26 in one request (1,301 candles): the candle at **21:03Z** had **all eight** bids and asks
  null (open/high/low/close, bid and ask) and `lastTradedVolume` 8 — an **empty** candle, not a one-sided one;
  **no candle that day was one-sided**. The refusal's "missing 'bid'" named only the first field the client
  checked. The ruling below (R1) is written to the observed shape.
- **B32 — malformed updates recorded as events.** `Buffers.onMalformed` only counts; the
  `MALFORMED_UPDATE` event type exists but nothing writes it, so the `malformed=1` seen in the heartbeat
  2026-11-22..11-30 is unrecoverable. Direction (Alex, 2026-12-13): write a `MALFORMED_UPDATE` event with
  the item name and a truncated raw update, counted so the dashboard shows it. Cheap work only on the
  callback thread — the event is queued, not written there. *[Refined by the nod's R2–R4, below: the
  subscription and the market, never the item name.]*

**For the nod** *(held 2026-12-13 — the rulings follow)*: the truncation bound; whether the raw update can carry anything personal (G1 — the
item names carry the account id's shape on some subscriptions) and how it is redacted; whether the
2026-11-26 day, aged out of the heal's 7-day lookback, is re-healed by hand once this lands (surfaced,
not scope); the release — with `v0.3.0` (T8) or a patch release before it (Alex's call).

**Design nod — ruled 2026-12-13** (D13; Alex: "i agree with all five"):

- **R1 — exactly the empty shape is IG's empty minute.** A candle with all eight prices null (bid and ask,
  open/high/low/close) is IG's empty minute: `ig-client` reports it as an `EmptyCandle` beside the candles
  (`PriceHistory.empty`); the heal writes **no bar**, the minute closes `tickless_at_source`, and the run's
  detail lists `emptyCandles` (minute, volume). Every other partial candle — a truly one-sided one included —
  **stays a refusal** (never guess, tech-notes §4). IG charges a point of the historical allowance for the
  empty candle.
- **R2 — the `MALFORMED_UPDATE` event stores the subscription (`PRICE` / `CHART`) and the market, never the
  item name** — a PRICE item carries the account id (G1).
- **R3 — each field value kept to 64 characters**, with `truncated: true` when one is cut.
- **R4 — at most 100 events a market a UTC day**; the 100th carries `capReached: true`; the counter still
  counts every malformed update. The buffer's event queue is bounded at 1,000.
- **R5 — 2026-11-26 is left un-healed** (past the 7-day lookback; no manual heal command exists today). Alex:
  "later when we have the control service we can do a heal function for other bits" — the pointer is
  **E9-T8**'s manual "fetch and heal this market-day" command (already captured there, D25 amended
  2026-10-16), no new backlog item. **Release:** with `v0.3.0` (T8), not a patch.

**Tests** *(updated 2026-12-13 to the nod's rulings)*: a heal over a day whose history holds one empty
candle (all eight prices null) among full ones — no bar for that minute, the minute `tickless_at_source`, the
candle in the run's `emptyCandles` detail (minute, volume), every other minute's bar written (mutation: write
a bar for the empty candle → red); a candle missing only some prices (a one-sided one included) still
refused (R1); a malformed update writes exactly one event with the subscription and the market, never the
item name (R2), each field cut at 64 characters with `truncated: true` (boundary: exactly at, and one past —
R3); the per-market daily cap exact at the 100th event (`capReached: true`) and the 101st not written while
the counter still counts it (R4);
the counter series pre-registered at zero (B29's rule) and pinned in `DashboardsTest`.

**DoD:** the board row.

**Merged (2026-12-13).** PR #36, merged by Alex — GitHub stamps 2026-12-13T19:52:43Z — merge `32c20bd`; CI green on the head
`492a7da` (`build`, `web`, GitGuardian). The PR body's figures: 31 mutants, all killed; the doctrine review pass-with-findings, all
five fixed on the branch (`492a7da`); `./gradlew build` 542 tests green. Not deployed: production runs `v0.2.1`; T1 ships with
`v0.3.0` (T8), as R5 ruled. The close-out is the board's Done history entry tagged E10-T1.

**Deployed (2026-12-13).** Per Alex's T2 ruling, T1 shipped in **`v0.2.2`** (tagged on `35f2230`, carrying T1 and T2), deployed
2026-12-13 21:26Z — see §T2.

## T2 — Several markets on one key, at startup ✅ (done 2026-12-14 — PR #37, merged by Alex 2026-12-13T21:19:46Z, merge `35f2230`, `v0.2.2`; deployed 2026-12-13 21:26Z; the live check 2026-12-14; design nod held 2026-12-13, Alex — D13)

**Type** build · **Branch** `e10-t2-two-markets` · **Started** 2026-12-13 · **Blocked by** —

**The nod (2026-12-13, Alex):** "complete this ticket and deploy tonight so we can observe the behaviour
this week" — the live check runs on production as **`v0.2.2`**, carrying T1 and T2 (T1 no longer waits for
`v0.3.0`). The NASDAQ market-details probe ran on the demo key: 200, `openingHours` null, the price history
answers.

**What it is:** NASDAQ (`IX.D.NASDAQ.CASH.IP`) beside the DAX on the platform demo key (B30, D40), the
market set still fixed at startup (`TRADEBENCH_EPICS`), and the two-market design D25 left open.

- **B17's rule built:** a quarantined market's span — from its `market_quarantined` row to the process
  run's end — counts as **not observing**, so the heal asks IG for it (free on closed spans).
  `PostgresHealStore.observed` is where the heal reads observation today.
- **The witness-quarantine path exercised with two markets** — the belt's per-market surgery has only
  ever run in the harness; with one market the belt rebuilds the session instead.
- **Per market throughout:** the heal and the archive per market (the archive's
  `<user>/<source>/<market>/<day>` layout, D17); the domain dashboard's `market` variable is already
  multi-select (`deploy/grafana/collector-domain.json`).
- **Capacity is not the constraint** (the one-month review: 0.13% CPU, 591 of Grafana Cloud's 10,000
  series, 2 of IG's 40 subscriptions).

**For the nod:** the live check's venue — a key holds one connection (the broker playbook §7), so the
check runs either on production (a patch release) or locally with production stopped; per-second data
stays derived from ticks (D40). **Watch, not scope:** B14 (the session verdict's absolute `≥ 2`) bites
at the third market — T4 or T8 may add one, so its nod is due then.

**Tests:** a two-market scenario quarantines one market and the heal treats its span as unknown while
the other's stays observed (mutation: count the quarantined span observed → red); the span's edges exact
(the `market_quarantined` row's instant; the run's end).

**DoD:** the board row.

**Merged (2026-12-13).** PR #37 (`e10-t2-two-markets` → `main`, opened 2026-12-13T20:53:31Z), merged by Alex — GitHub stamps
2026-12-13T21:19:46Z — merge `35f2230`; CI green on the head `a642492` (`build`, `web`, GitGuardian); the branch deleted from
`origin`. Release tag **`v0.2.2`** on `35f2230`, carrying T1 and T2. The PR body's figures: B17 8 mutants, 7 killed, 1 equivalent
(the reviewer agreed); the dashboard 4 killed; the review fixes 3 killed; the doctrine review pass-with-findings, fixed in
`4bd2a5a`, two lows backlogged (B34, B35).

**Deployed (2026-12-13 21:26Z)** with `TRADEBENCH_EPICS` naming the DAX and NASDAQ: a clean start (schema 6, the lock held,
streaming); the Grafana dashboards patched to main the same evening (domain v3, operations v4).

**The live check (2026-12-14, Alex).** Both markets streamed overnight — no quarantine, no session rebuild, no rejection, no
malformed update, one routine resubscribe. Ticks in the 8 h to ~08:00Z: NASDAQ ≈217,000, the DAX ≈31,000. The 00:10Z jobs
succeeded for both markets: NASDAQ's first archive, `platform/ig-stream-demo/IX.D.NASDAQ.CASH.IP/2026-12-13` (21,695 ticks, 60
bars — Sunday's 23:00–23:59), the DAX's beside it; the heals spent 0 points.

**Correction (2026-12-14, observed).** The nod's disk estimate — "NASDAQ roughly doubles tick growth, ~1.2 GB a month" — was too
low: NASDAQ ticks several times the DAX's overnight. To be re-measured over a full weekday; it may bring T7 forward (pointer on
§T7).

**Found at the live check (2026-12-14):** a process's end is lost when its database stops first — **B38** (the backlog); not T2's
scope.

## T3 — The job model and its source ✅ (done 2026-12-15 — PR #38, merged by Alex 2026-12-15T20:29:43Z, merge `d920d56`, `v0.2.4`; deployed 2026-12-15 22:15Z; the live check 2026-12-16; design nod held 2026-12-14, Alex — D13)

**Type** build · **Branch** `e10-t3-job-model` (cut from main `ff5aa91`, 2026-12-14) · **Started** 2026-12-14 · **Blocked by** —

**What it is (D41, D42 / R9):** the job definition — id, version, user, a **mandatory** environment
(`demo` | `live`), a key reference, markets, a public flag — read through an interface, `JobSource`,
whose first implementation is a local file. The job file names a key; that key's credentials stay in
one env file per key on the box; **no secret in the job file**. With one key per environment the
source follows from the environment (`ig-stream-demo` / `ig-stream-live`, D41 — the schema as it is).
Designed so E9-T8's nudge-and-fetch (D32 (3)) is a **second implementation** of the same interface,
and the file slots out.

**Validation (P9 — refused loudly, never half-applied):** more than 20 markets on one key (IG's 40
subscriptions, two a market); more than one demo key or more than one live key for one user (D41); an
environment missing or not `demo` | `live`; ~~a key reference with no env file~~ *(moved to T5 —
amended 2026-12-14, the T3 nod, R3)*; the job file unreadable or malformed. The per-user stream quota
is **not** the collector's (D41 — `control-service` enforces it).

**For the nod** *(held 2026-12-14 — the rulings follow)*: the file's format and its place on the box; which startup env entries the job file
retires (`TRADEBENCH_EPICS`, and how `TRADEBENCH_USER`, `TRADEBENCH_IG_ENV`, `TRADEBENCH_INSTANCE` relate
to a job); how a key's env file is named and found; what the public flag does in the collector before
`control-service` reads it (recorded only, D41's read model is E9's).

**Design nod — ruled 2026-12-14** (D13; Alex: "i agree with all six"):

- **R1 — Format and place.** YAML, read with Jackson's YAML module — one small dependency from the
  Jackson family already in use; the file is hand-edited until E9, and comments are wanted. Its path is
  given by `TRADEBENCH_JOBS_FILE` (on the box `/etc/tradebench/jobs.yaml`); a committed example,
  `deploy/env/jobs.example.yaml`.
- **R2 — What leaves the env file.** `TRADEBENCH_EPICS` is retired — the collector **refuses to start** if
  it is still set (one source of truth). `TRADEBENCH_USER` and `TRADEBENCH_IG_ENV` move into the job (its
  user, its environment). `TRADEBENCH_INSTANCE` stays (the service's identity). Until T5's launcher, one
  process runs one key: the env names it (`TRADEBENCH_KEY`, e.g. `platform-demo`), and the collector takes
  every job for that key from the file.
- **R3 — Credentials in T3 keep D16.** Apps read plain env only; compose loads the key's env file
  (`/etc/tradebench/keys/<key>.env`) as a second `env_file`, so `IG_*` arrive as today; the collector
  checks that the job's environment matches the credential set it was given. T5's launcher becomes the
  injector (it reads each key's file and hands it to the key's child) — so the DoD's "a key with no env
  file" refusal **moves to T5**, where the launcher can see the files (*T3's DoD and T5's DoD amended
  2026-12-14, the T3 nod*).
- **R4 — Several jobs on one key** are combined: a market in two jobs on the same key is subscribed once
  (data is keyed `(user, source, market)`); the 20-market cap applies to the union; duplicate job ids are
  refused.
- **R5 — The public flag** is parsed and validated only; the collector does not act on it —
  `control-service`'s read model (E9, D41) will.
- **R6 — The archive bucket layout** (Alex's point, 2026-12-14: "so when we add users their data isn't
  mushed together"). Ruled here, **built in its own small ticket — T9** (not T3: no scope added):
  backups (the nightly dumps) move to their own bucket (they hold every user's data, need different
  access, and a user named `dumps` would collide with today's top-level `dumps/`); user folders keyed by
  an **immutable user id**, never the display name (names change or get reused); Hive-style partition
  names `user=…/source=…/market=…/date=…/` so DuckDB and Spark read the dimensions from the path; the
  `archives` table stays the index (one row per object — the manifest D25 names). **Build order:**
  T3 → T9 → T4 → T5, or T9 alongside T4 — T9's nod's call.
- **R7 — The job contract is shared, in `core`** (Alex, 2026-12-14, at the PR: "move the job contract into core on the
  T3 branch" — `control-service` will save and version jobs, E9-T8). `JobDefinition`, `StreamJob`, `KeyJobs`,
  `JobBook`'s rules and `InvalidJobsException` move to `core` (`dev.amfshr.tradebench.core.jobs`), with the contract's
  own `Environment` (`DEMO`|`LIVE` — `core` depends on nothing of ours, so not `IgEnvironment`; the collector maps it).
  `control-service` refuses a bad job when it is saved by the same rules; the collector still judges what it loads
  (P9). Stays the collector's: `JobSource` and the YAML file (how it gets jobs). Stays `control-service`'s: the per-user
  stream quota (D41).
- **R8 — They are streams, not jobs** (Alex, 2026-12-14: "i dont like the name its too vague … there will be the need
  for other types of jobs" — backtests, Monte Carlo runs, trading bots). Renamed before anything deployed: package
  `core.streams`; `JobDefinition` → `StreamDefinition`, `StreamJob` → `Stream`, `JobBook` → `StreamBook`, `KeyJobs` →
  `KeyStreams`, `InvalidJobsException` → `InvalidStreamsException`; the collector's `StreamSource`,
  `YamlStreamSource`, `InMemoryStreamSource`; the file `streams.yaml` (a `streams:` list) at `TRADEBENCH_STREAMS_FILE`.
  No shared `Job` supertype yet — its common ground is clearer once a second kind exists. D41's "jobs" wording stays as
  the record of its day; in this epic, "job" in R1–R7 means a stream.
- **R9 — The shared names, settled** (Alex, 2026-12-15: "looks good please do the renaming" — the cross-service types
  are a contract, so the names are chosen once): `Stream` → **`MarketStream`** (no clash with `java.util.stream.Stream`
  or IG's "subscription"), `StreamDefinition` → **`UncheckedMarketStream`** (the raw form, before the rules),
  `StreamBook` → **`StreamCatalog`** ("book" means an order book in trading), `KeyStreams` → **`KeyAssignment`** (what a
  key must stream), `Environment` → **`BrokerEnvironment`** (never the app's own staging/prod). Kept:
  `InvalidStreamsException`, the package `core.streams`, the collector's `StreamSource` family, `streams.yaml`. R7 and R8
  above keep the names of their day.

**The job file — the nod's sketch** (the shape `deploy/env/jobs.example.yaml` starts from):

```yaml
jobs:
  - id: 1
    version: 1
    user: platform
    environment: demo
    key: platform-demo   # its credentials: /etc/tradebench/keys/platform-demo.env — never in this file
    markets: [IX.D.DAX.DAILY.IP, IX.D.NASDAQ.CASH.IP]
    public: true
```

**Tests:** each refusal its own failure-mode test, mutation-verified, with the 20-market boundary exact
(20 accepted, 21 refused); a job file holding no credential field; the same tests run against an
in-memory `JobSource`, proving the interface is the seam.

**DoD:** the board row.

**Merged (2026-12-15).** PR #38 (`e10-t3-job-model` → `main`, opened 2026-12-14T20:04:42Z), merged by Alex — GitHub stamps
2026-12-15T20:29:43Z — merge `d920d56`; on the head `89169c2` `build` and `web` green, the GitGuardian check reads skipped. Commits:
`8f1c3d9` the `JobSource` seam and the YAML file · `e302937` the key's credentials matched to the jobs' environment (R3) · `dc59413` the
box moves onto the job file (examples, compose, provisioning, the runbook, the design docs) · `e42ece6` the doctrine review's findings ·
`0824f04` the re-review's findings · `3574a6f` the synthetic fixture reworded · `778621c` R7 (the contract to `core`) · `705b97d`,
`184dcbc` R8 (streams) · `0338cca`, `28c7795` R9 (the shared names — `0338cca` carries only the file renames and does not build alone;
`28c7795` completes it). **Evidence** (the PR body's figures): 37 mutants killed, one survivor removed as dead code; the 35-mutant set
re-run on the moved and renamed code — all killed; `./gradlew build` 592 tests green. **Reviews:** the doctrine review **FAIL** (the
job file unreadable by the container's uid at 0600 — reproduced; the rollback across the move broken) → fixed in `e42ece6`; the
re-review **PASS-with-findings** → fixed in `0824f04`. **GitGuardian:** incident 43264944 flagged the synthetic
`password: not-a-real-one` fixture in the first commit — a false positive, the fixture replaced (`3574a6f`), no history rewrite;
whether the incident is resolved on the dashboard is not verified here.

**Released (2026-12-15).** **`v0.2.4`** tagged on `d920d56`. **`v0.2.3` is a stray tag** on `ff5aa91` (the
board commit after E10-T2 — pushed before PR #38 merged; the same code as `v0.2.2`, only planning files differ) — **never deployed**;
recorded so nobody wonders.

**Deployed (2026-12-15 22:15Z).** The box moved onto `/etc/tradebench/streams.yaml` (0644) and the key's env file
`/etc/tradebench/keys/platform-demo.env`; the collector's line `streams: the configured key streams 2 markets in demo for 1 stream`;
`CONNECTED:WS-STREAMING` 22:15:06Z; a ~9 s streaming gap across the deploy.

**The live check (2026-12-16, Alex).** The 00:10Z jobs under `v0.2.4` all succeeded: the DAX's 2026-12-15 heal (8 minutes missing —
IG's empty minutes, 0 points) and archive (136,231 ticks, 0.73 MB); NASDAQ's heal (nothing missing) and archive (697,480 ticks,
4.06 MB). Production health: CPU ~0.4%, heap after GC flat at ~34 MB, ~5 minor GCs an hour at ~2.2 ms (the Serial collector), 28
threads steady.

**Housekeeping (Alex's, open 2026-12-16):** delete `/etc/tradebench/market-data.env.pre-e10t3` and `.e10t3` on the box after a day;
delete the branch `e10-t3-job-model` (still on `origin` and local, 2026-12-16). *2026-12-19: the box's `.pre-e10t3` and `.e10t3` copies removed with T9's clean-up; the branch still listed locally and in the local `origin` refs.*

## T4 — Live market add and remove on a running key ✅ (done 2026-12-21 — PR #42, merged by Alex 2026-12-21T10:29:45Z, merge `8133ce7`; not deployed — ships in `v0.3.0`, T8, its live check T8's; started 2026-12-19; design nod ruled 2026-12-20, Alex — D13; built 2026-12-20)

**Type** build · **Branch** `e10-t4-live-markets` (cut from main `29b9921`, 2026-12-20) · **Started** 2026-12-19 · **Blocked by** —

*Unblocked 2026-12-15 by T3's merge (PR #38). Alex's sequencing (2026-12-16): after T9 and the `Main`/runnables discussion. T9 done 2026-12-19 (PR #39) — T4 is next after the `Main`/runnables discussion, its design nod (D13) first.* *Blocked by T10 from 2026-12-19: the discussion was held and made a ticket (D44); T10's own PR and `v0.2.6` land first (R5), so T4's release has one suspect. T10's R6 is handed to this nod: the sweep thread owns the stream's handles, so T4's subscribe and unsubscribe likely hand to the supervisor's thread — T10 leaves room for that and decides nothing.* *Started 2026-12-19: T10 merged that day (PR #41, merge `72e174d`, `v0.2.6`), and with the bundled release (Alex, 2026-12-19 — T4–T7 ship together as `v0.3.0`, §Epic shape) T4 no longer waits on `v0.2.6`'s deploy — the block lifted; its design nod (D13) posed the same day and being presented to Alex, not ruled; the branch to be cut from main once the nod rules.* *Nod ruled 2026-12-20 (Alex — R1–R10 below, with his constraint that the streams move to a database, R10); the branch `e10-t4-live-markets` to be cut from main once the nod's docs commit lands.* *Branch cut from main `29b9921` (the nod's docs commit) 2026-12-20; built the same day — "Built (2026-12-20)" below.*

**What it is (D42 / R7):** a key's child watches its own job definition and **reconciles in place** —
an added market's pair (prices and candles) subscribed on the live connection, a removed market's
unsubscribed, the other markets never touched. Never a restart: ticks lost in a restart cannot be
healed (the heal refills whole minutes of bars, never ticks — Alex, correcting the first strawman), and
there is no quiet hour across markets.

- **The supervisor's watch list changes at runtime** — an added market judged from its arrival, a
  removed one never judged again.
- **Metrics register a market when it arrives**, every series at zero (B29's rule).
- **Observation per market:** the heal owes a market nothing before it was added (a market added at
  14:32 is not owed a morning).
- **A removed market's buffers drained** to the store before it leaves.
- **Applied by `(job id, version)`** (D32 (3)) — a re-read of the same version is a no-op.

**For the nod** *(held 2026-12-20 — the rulings follow, R1–R6, R8, R10)*: how the child notices a change (file watch or poll — the file source only; E9-T8's
nudge replaces it); an edited definition that fails validation — the running markets kept, the refusal
loud; ordering when one edit adds and removes at once; B14 if the edit makes a third market.

**Tests:** a market added and one removed on a running session with no gap on the others — their ticks
continuous, no resubscribe, no rebuild (mutation: reconcile by resubscribing everything → red); the
heal's ~~observation~~ **owed** span for an added market starting at its add, exact at the instant *(trued 2026-12-20 at the
build — observation unchanged; owed apart, the doctrine review agreed)*; a removed market's
buffered ticks all stored; an invalid edit leaving the running set untouched.

### Re-admitting a quarantined market on a back-off *(amended 2026-12-13, Alex)*

Alex, discussing quarantine: "if it gets to quarantine we tried enough times… why not if a reconnection
happens try subscribe again, is there a back-off period to allow the market to 'work' again" → "can you
amend the t4 ticket".

- **Today quarantine exit is restart-only** (`WitnessQuarantine`; the broker playbook §3.5: config-shaped
  failures don't self-heal, and "the daily 06:00 restart is a free daily retry"). Tradebench runs 24/7 with
  no daily restart, so a quarantine lasts until a deploy or a crash — days.
- **T4's in-place add is exactly the re-admission mechanism:** a quarantined market is re-subscribed after
  a back-off (**sketch for the nod:** 1 h, doubling, capped at once a day), with a fresh strike ladder each
  time. A genuinely bad epic then costs one rejected request a day; a transient IG-side rejection recovers
  on its own.
- **A `MARKET_RELEASED` row** marks the re-admission — the EventType exists, nothing writes it today.
- **B17's span then ends at re-admission:** the heal's not-observing span for a quarantined market (built
  in E10-T2, `PostgresHealStore.observed`) runs from its `market_quarantined` row to its `market_released`
  row or the run's end, whichever first; a market quarantined again later starts a new span.

**For the nod** *(held 2026-12-20 — the ruling follows, R7)*: the back-off schedule and its cap; whether a re-admission waits for a reconnect or runs
on its own timer; the operator still told — the Problems panel shows `MARKET_QUARANTINED`; add the
release.

**Tests:** a quarantined market re-admitted at the back-off's exact instant (and not one tick before); a
re-admission rejected again re-quarantines with the back-off doubled; the heal's span ends at the release
row (mutation: ignore the release → red).

**Related backlog (E10-T2's doctrine review, 2026-12-13):** B34 (B17 fails open when the
`market_quarantined` row is lost) and B35 (a quarantined span's healed minutes get no `bar_gaps` row) —
both name T4 as a likely home; not folded in (Alex's call at the nod). *(2026-12-20, the nod's R7: B34 folded in, B35 left out.)*

**Design nod — ruled 2026-12-20** (D13; Alex: "i think the recommendations seem fine, the one thing i want to be mindful is
that in the long run these configs will be stored in dbs and not stream files so i want the transition to be natural and easy
as possible, so we design in mind for that" — the constraint is R10):

- **R1 — Noticing a change (the file source):** the streams file re-read every 30 s and compared by content; no
  `WatchService` (it misses a file replaced rather than rewritten). E9-T8's nudge-and-fetch (D32 (3)) replaces the poll.
- **R2 — The streams file in a mounted folder:** `/etc/tradebench/streams/streams.yaml` (T3 put it at
  `/etc/tradebench/streams.yaml`), the folder bind-mounted read-only — a single-file bind mount keeps showing the container
  the original inode once an editor or `sed -i` replaces the file, so live edits would never arrive. Not the whole
  `/etc/tradebench` (it holds the secrets). Done at `v0.3.0`'s deploy (T8).
- **R3 — Only the process's own key's markets change in place.** A key's environment or owner changing, or the key leaving
  the file, is a restart-level change (D42), the launcher's (T5); until then refused loudly, the running set kept.
- **R4 — An invalid edit keeps the running markets:** an `ERROR` line once per distinct refused content (not every poll) and
  a new `STREAMS_REFUSED` service event.
- **R5 — Every change bumps `version`:** a stream whose markets changed with its version unchanged is refused loudly
  (D32 (3); catches half-edits; how `control-service` will behave).
- **R6 — One edit that adds and removes: removes first, then adds** (frees subscription slots — 20 markets a key); a market
  moved between two of the key's streams is no change (subscribed once — T3's R4).
- **R7 — Quarantine re-admission:** a quarantined market retried after 1 h, doubling, capped at once a day, on its own timer
  (not waiting for a reconnect); each retry a fresh strike ladder and a `MARKET_RELEASED` row; B17's not-observing span ends
  at that row. **B34 folded in** (B17 fails open when the `market_quarantined` row is lost); **B35 left out** (heal
  reporting).
- **R8 — B14 folded in:** the session verdict becomes relative — a whole-session rebuild needs at least 2 stale markets and
  at least half of the non-quarantined ones.
- **R9 — T4 ships inside `v0.3.0`** (the bundle, ruled 2026-12-19 — §Epic shape), no deploy of its own; proven by the
  scenario harness (E1-T11) and the new exact-instant tests.
- **R10 — Designed for the database source (Alex's constraint):** the collector reconciles to a **desired state,
  level-triggered** — each read yields the key's whole assignment (a validated `StreamCatalog` → `KeyAssignment`), compared
  with what runs, never a stream of add/remove events. A missed or repeated signal is harmless, and a periodic resync stays
  correct when the nudge arrives (Redis is at-least-once, D32). **The trigger and the source are separate seams:** today a
  30 s timer and `YamlStreamSource`; at E9-T8 the Redis nudge and a `control-service` fetch — the reconciler, the diff, the
  version rule and the apply on the sweep thread unchanged. Everything file-only stays in the file adapter (the content
  compare, the poll, the folder mount). The validation rules stay in `core.streams` (T3's R7), so `control-service` refuses a
  bad stream at save and the collector's refusal is the backstop. `(id, version)` is exactly what a database row will carry.

**The build's shape** (recorded with the nod, 2026-12-20 — the plan, not rulings):

- The change reaches the stream through the `Supervisor`'s thread-safe observation queue and is applied on the sweep
  thread, which owns the stream's handles — **T10's R6 resolved**.
- The six components built with a fixed market list — `IgStreamControl`, `HealthProbe`, `DailyJobs`, `CollectorMetrics`,
  `JobMetrics`, `CaptureAssembly` — each take an add and a remove.
- New event types `MARKET_ADDED`, `MARKET_REMOVED`, `STREAMS_REFUSED` (`MARKET_RELEASED` exists; T4 is its first writer,
  R7).
- ~~The heal's observation per market starts at `MARKET_ADDED` and ends at `MARKET_REMOVED`.~~ What the key **owed** per
  market starts at its `MARKET_ADDED` row (or a boot listing it) and ends at its `MARKET_REMOVED` row (or a boot leaving it
  out); the heal's observation is unchanged *(trued 2026-12-20 at the build — observation unchanged; owed apart, the doctrine
  review agreed — "Owed refines observation" below)*.
- ~~The daily jobs keep a removed market until its last day is archived.~~ *(Superseded 2026-12-20 by Alex's ruling (a) below
  — the last day read from the record, not held in the process.)*

**Owed refines observation** (the build's reading, confirmed by the doctrine review, 2026-12-20): the heal's **observation** is
unchanged — unobserved minutes are what the heal asks IG for. A separate **owed** notion bounds what the key owed: a boot's
`service_start` row now lists its markets; a market is owed from a boot listing it or its `market_added` row to its
`market_removed` row or a boot leaving it out; the heal never asks IG for a minute not owed (`HealerTest`).

**Ruled at the build (Alex, 2026-12-20 — "yes to both, build it then open the PR"):**

- **(a) A removed market's last day is read from the record, not a shutdown-hook file:** the daily jobs work, each day, the
  markets owed at some point of it (`MarketsOwed.on`, `PostgresHealStore`) — so a removed market's last day is healed and
  archived across any restart or crash. Built in `7a8a2c2`.
- **(b) D45 recorded** on main (`f23ec9e`, merged into the branch at `0b8947d`): the control-plane pattern — `control-service`
  owns desired state; a nudge through a transactional outbox; each service fetches its slice and reconciles level-triggered,
  keeping its last state while `control-service` is away; no service reads another's control database, not even through
  views; market data read directly (D17, D43). T4's reconcile (R10) is its first instance.

**Build notes:**

- The scenario harness proves a mid-session add and remove through the production wiring and the real buffers
  (`BeltScenariosTest` — `aMarketAddedAndOneRemovedMidSessionLeaveTheOtherStreamingUntouched`, `899117a`).
- A market removed while it is the last healthy one: the quarantined are retried at once, not left to their back-off (P9,
  `0552f55`).
- The Problems panel (`deploy/grafana/collector-operations.json`) counts `MARKET_RELEASED`, `STREAMS_REFUSED` and
  `UNSUBSCRIBE_REFUSED`.
- The box moves `streams.yaml` into `/etc/tradebench/streams/` (R2) and `TRADEBENCH_STREAMS_FILE` changes to
  `/etc/tradebench/streams/streams.yaml` at `v0.3.0`'s deploy — a step on §T8.

**DoD:** the board row.

**Built (2026-12-20).** On `e10-t4-live-markets` (cut from main `29b9921`), 12 commits: `732a748` increment 1 (markets added
and removed in place, on the sweep thread, removes first; owed apart from observed) · `8052d1d` increment 2 (the reconcile,
level-triggered, trigger and source separate seams) · `ad9c449` increment 3 (quarantine re-admitted on a back-off; B34) ·
`9347e76` B14 (the session verdict relative) · `7dcfe8b` the streams file in a mounted folder (R2) and the docs · the doctrine
review's fixes `4f1863a`, `0552f55`, `899117a`, `28f74e5`, `6fc1d11` · `7a8a2c2` ruling (a) · `0b8947d` main merged in (D45).
**Doctrine review:** pass-with-findings, all addressed except **finding 9** — a constraint for T5's nod (§T5). **Mutation:** 63
mutants across T4, all red (the commit messages' counts). ~~**PR #42 open, awaiting Alex's review.**~~ Not deployed — ships in `v0.3.0` (T8).

**Merged (2026-12-21).** PR #42 (opened 2026-12-20T21:37:07Z), merged by Alex — GitHub stamps 2026-12-21T10:29:45Z — merge
`8133ce7`; `build`, `web` and GitGuardian green on the head `0360d32` (the board commits `f9d3f0b`, `0360d32` on top of the build).
Every DoD item met but **"live at T8"** — moved to §T8's DoD and live check (T4 ships in `v0.3.0`, the bundle ruled 2026-12-19,
no deploy of its own). **B14 and B34 closed** (backlog); B1's T4 part landed, B1 open for T5. The board's Done history entry is
tagged E10-T4.

## T5 — The launcher ✅ (done 2026-12-22 — PR #43, merged by Alex 2026-12-22T10:41:13Z, merge `781c9e7`; not deployed — ships in `v0.3.0`, T8, its live check T8's; started 2026-12-21; design nod ruled 2026-12-21, Alex — D13; built 2026-12-21; B48 built in it at Alex's word on the PR)

**Type** build · **Branch** `e10-t5-launcher` (cut from main `6fac8d5`) · **Started** 2026-12-21 · **Blocked by** —

*Unblocked 2026-12-21 by T4's merge (PR #42, merge `8133ce7`). Started the same day: its design nod (D13) posed 2026-12-21 and
being presented to Alex, not ruled; the branch to be cut from main once the nod rules. The nod carries T4's finding 9 (below).*
*Nod ruled 2026-12-21 (Alex — R1–R11 below, with his amendment on keys and environments, R10; finding 9 answered by R5); the
branch `e10-t5-launcher` to be cut from main once the nod's docs commit lands.*

**What it is (D42 / R6):** a separate small process in the collector's image — plain Java, no Spring
(D6 as amended), **no Docker socket** — running **one child process per key**: started when the key gets
its first job, stopped when its last job goes or the key is deleted, restarted **only on a crash**, with
backoff. The one restart of a healthy child is its key itself changed or deleted (D42). Process per key
is the isolation boundary: the collector exits the JVM on fatal conditions, so keys co-hosted as threads
would kill each other (B1's 2026-10-03 finding).

- **The single-instance lock scoped per key** (B1 gap 1 — today one global advisory key,
  `SingleInstanceLock`); a double launch of the **same** key still refused (the guard protects the IG
  key — no second Lightstreamer connection on it, the broker playbook §7).
- **Each key heals and archives its own data** inside its child (R8), spending its own key's history
  allowance, under its own `<user>/<source>` prefix.
- **B1 gap 3** (one env file + unit per job) is answered by the env file per key the launcher hands
  each child.
- **The launcher is the credential injector** *(amended 2026-12-14, the T3 nod, R3)*: it reads each
  key's env file (`/etc/tradebench/keys/<key>.env`) and hands it to the key's child (in T3, compose loads
  the file as a second `env_file`). **A key with no env file is refused here**, loudly (P9) — moved from
  T3, where the collector cannot see the files; its own failure-mode test.
- **After T9** (the archive bucket layout, ruled at the T3 nod's R6): each key's child archives under
  T9's per-user layout.

**For the nod** *(held 2026-12-21 — the rulings follow: the lock R1, the backoff R2, the launcher's death R3, the env file R4, the
compose R4 and R6, finding 9 R5)*: what the lock is keyed on (the key name, or `(user, source)`); the backoff's shape and
ceiling; what happens to the children when the launcher itself dies; how the launcher passes a child its
key's env file; the production compose (the launcher replaces the collector as the container's entry);
*(added 2026-12-20 — E10-T4's doctrine review, finding 9, a constraint)* **each child carries its own `TRADEBENCH_INSTANCE`**, or
`capture_status` and the boot rows are scoped by key — today a heartbeat deletes every `capture_status` row of its instance it
did not list (`PostgresObservabilityStore`), and the heal reads `service_start` rows by instance (`PostgresHealStore`), so
children sharing an instance would delete each other's status rows and end each other's owed spans.

**Tests:** a failure-mode test — one key's child killed (and one crashing) while another key's capture
runs: the other's ticks continuous, the crashed child restarted after its backoff (mutation: restart
every child on any exit → red); a clean stop not restarted; a second child for one key refused; two keys
side by side both holding their own lock; *(amended 2026-12-14, the T3 nod)* a key with no env file
refused.

**Design nod — ruled 2026-12-21** (D13; Alex: "agree with all, go ahead … i think we can try using the demo key for both as ig
might actually allow it and as long as its not done regularly it should be fine, if it doesnt work on the first time we can temp
remove it from prod … longer term i will probs only run the live key as there is no point in duplicating streams, although i will
do it for a short period to see how the live key performs compared to demo and to see how close the data is" — the amendment is
R10):

- **R1 — The lock is keyed on the key's name:** Postgres's two-int advisory lock — the service's id and a hash of the key name
  (B1 gap 1; today one global key, `SingleInstanceLock`); a second child for one key refused, two keys side by side.
- **R2 — A crashed child restarts on a back-off:** 5 s, doubling, capped at 5 minutes, never giving up, reset after 10 minutes
  healthy; each restart an `ERROR` line (D37; T6 counts them); a child that exits 0 — a clean stop — is never restarted.
- **R3 — Children never outlive the launcher:** it stops them on its way out, and each child exits when its parent is gone (an
  orphan would hold the IG connection and the lock, refusing the new launcher's child); Docker restarts the container.
- **R4 — Least-privilege credentials:** `/etc/tradebench/keys/` mounted read-only — no IG credentials in the container's
  environment, nor in `docker inspect`; the launcher passes each child only its own key's `IG_*` values, `TRADEBENCH_KEY` and its
  instance; a key with no env file refused loudly (P9), the others run.
- **R5 — One instance per child** (E10-T4's doctrine review, finding 9 — above): `TRADEBENCH_INSTANCE` = `<box instance>-<key>`.
  Key names are non-secret config (they are in `streams.yaml`), so they may appear in log lines and Grafana labels.
- **R6 — Memory:** each child a fixed heap (~384 MB, `-Xmx`); the container's limit = keys × child + the launcher (a percentage
  of RAM is wrong with several JVMs in one container); the CPX22 fits ~8 keys.
- **R7 — Code home:** a `launcher` package in `market-data-service`, reusing the stream contract (`core.streams`) and
  `StreamSource`; B46 settles its final place.
- **R8 — The launcher stays small:** no database, no IG — its logs, its own dead-man ping (D42's one healthchecks.io check) and
  T6's restart metrics. It reconciles keys level-triggered from `streams.yaml` every 30 s (D45's pattern, T4's R10): a key added
  starts a child, a key removed stops it, its owner or environment changed restarts it (T4's R3 handed here); a key's market
  changes stay the child's (T4).
- **R9 — Ships in `v0.3.0`** (the bundle, ruled 2026-12-19 — §Epic shape), no deploy of its own.
- **R10 — Keys and environments (Alex's amendment):** staging (the laptop) and production share the **demo key** — the broker
  playbook §6 records two concurrent connections on one demo key working (the 2026-07-23 drill); logins spaced >60 s (§1.2);
  production's log watched the first time — a `CONNECTION_DEAD` or a rebuild means IG is pushing one off: stop staging, and pause
  demo in production's streams file. **Never a third connection** (the ToS line, §6). For a short period production runs the
  **live and demo keys side by side** to compare how close the data is (a new feed, `feed=ig-live`); **longer term production
  runs the live key only**. The live key is a trading credential (the collector has no order code): mode 600, its own file, only
  its child sees it.
- **R11 — Per-service config folders:** `deploy/<service>/` holds a service's Dockerfile, entrypoint and env examples (today's
  `deploy/env/*.example` split per service) — done with B46, not in T5.

*Noted with the nod, not a ruling:* **laptop staging** — a `staging` env (local Postgres, the same image, instance `staging-…`,
the archive off or a separate staging bucket — never the production lake) and a short checklist (boot lines,
`CONNECTED:WS-STREAMING`, ticks per market, one in-place add and remove, clean heartbeats) — a small follow-up, backlog **B47**
(trigger T5 merged; likely home T8's proving).

**Built (2026-12-21)** on `e10-t5-launcher`, cut from main `6fac8d5`, in three increments:
- **① `05ae068`** — the lock is a key's (R1): keys side by side, one key still refused twice; a launched child never outlives its
  launcher — the child's parent watch (R3).
- **② `45bc017`** — the launcher (R2, R4, R5, R7, R8): one collector a key, reconciled from the streams, restarted on a crash's
  back-off, each child its own key's credentials alone.
- **③ `cdecc77`** — the deploy (R4, R6): the launcher the container's entrypoint, the keys folder mounted read-only, no IG
  credential in the container's environment, a fixed heap a child; the runbook.

**The doctrine review failed** — two defects reproduced: a shutdown racing the reconcile loop that had just started a new child;
one unreadable key file stopping the keys after it. Both fixed, with the review's other findings, in **`02bc1d0`** (the shutdown
never races the loop, an unreadable key file refuses its key alone, stopping never blocks, key names are plain). **The re-review:
pass-with-findings, all addressed in `ce03eae`** — the shutdown fix, the child's tie to the launcher's pid and the stop paths
pinned; a removed key keeps its old child's own grace; the dead-man ping quiet 5 minutes after any crash. ~~**PR #43 open**
(2026-12-21T11:43:41Z), awaiting Alex's review.~~ *(merged 2026-12-22 — below)* The deploy steps the build adds are carried in §T8. **B48 built at Alex's
word on the PR (2026-12-21)** — `381a0e4` (a key IG refuses is parked, exit 78), its focused review failed (a G1 leak) → fixed
in `8a8ed0b`; the re-review of `8a8ed0b` pass-with-findings → addressed in **`5c60ea4`** (a key parked on what its child was
started with; the park time pinned; the texts true); `build`, `web` and GitGuardian green on the head `5c60ea4`.

**Built beyond the nod — all accepted by Alex at PR #43, 2026-12-22** ("i agree on all"; each departs from or goes past a ruling above):
- **R6's heap:** 512m a child, not the nod's ~384 MB — the archive's heap peaked at 322 MB on a NASDAQ weekday (B39). At ~700 MB
  a key the CPX22 fits fewer than the nod's ~8 keys (≈4–5 beside Postgres and Redis). Alex, accepting it: the archive streamed to
  R2 in batches (B39, likely home T7) should keep memory from capping out — what would let the heap come down later.
- **The dead-man ping** is sent only while every key the streams name has its child running **and none has crashed in the last
  5 minutes** (P9; `PING_QUIET` — the healthchecks period + grace is 6 minutes, so one crash passes and a crash loop is heard) —
  a launcher alive with a refused or crash-looping key goes silent, where R8 said only "the launcher's one check".
- **Ruled at the PR (Alex): parked, not retried (B48, built — `381a0e4`, `8a8ed0b`, `5c60ea4`)**; the daily retry of a parked key
  accepted (Alex, 2026-12-22). Alex, 2026-12-21: "im not sure about this, why is this the case it seems wrong", then "yes add it to the PR". The
  collector exits 78 (`Launcher.EXIT_REFUSED`) when IG rejects the key's credentials or account, or it refuses a setting — at the
  start, at boot, or when recovery ends for `fatal_config` mid-run; the launcher parks the key (one `ERROR` line, never on the
  back-off, the dead-man ping quiet) and starts it again when its key file or its streams change, else once a day
  (`PARKED_RETRY` — one rejected login a day at most, like R7's quarantine cap; built beyond Alex's words, accepted 2026-12-22). A streams file a
  child refuses at its start is a crash (exit 1), never a park; D27 amended. Its focused review failed (a G1 leak:
  `IgCredentials`' refusal carried the identifier and account id) → fixed in `8a8ed0b`; its re-review pass-with-findings → addressed in `5c60ea4`.
- **R4's limit:** every process in the container runs as uid 10001, so the separation between keys is the launcher's code, not
  the OS's (a child could read another key's file); per-child users would need a root launcher — not done.

**Merged (2026-12-22).** PR #43 (opened 2026-12-21T11:43:41Z), merged by Alex — GitHub stamps 2026-12-22T10:41:13Z — merge
`781c9e7`; `build`, `web` and GitGuardian green on the head `24b811f` (the board commit `24b811f` on top of `5c60ea4`). Every DoD
item ticked in the PR body (51 deliberate breaks across T5, every one caught — its figure); the live check is T8's by the DoD's
own R9 — carried to §T8, as T4's was. **B48 closed** (backlog; built here); **B1 closed** (its remainder — T3, T4, T5 — all
landed; the control half is E9-T8's); B47's trigger met. The board's Done history entry is tagged E10-T5.

**DoD:** the board row.

## T6 — Per-key observability ✅ (done 2026-12-23 — PR #44, merged by Alex 2026-12-23T10:39:23Z, merge `d7a610e`; not deployed — ships in `v0.3.0`, T8, its live check and the dashboards' push T8's; started 2026-12-22; design nod ruled 2026-12-22, Alex — D13; built 2026-12-22; the five items beyond the nod accepted by Alex's merge)

**Type** build · **Branch** `e10-t6-observability` (cut from main `a2529d9`) · **Started** 2026-12-22 · **Blocked by** —

*Unblocked 2026-12-22 by T5's merge (PR #43, merge `781c9e7`). Started the same day (Alex: "close T5 and start the T6 nod"):
its design nod (D13) being posed, not ruled; the branch to be cut at the build.* ~~Blocked by T5.~~
*Nod ruled 2026-12-22 (Alex — R1–R7 below); built the same day on `e10-t6-observability`; PR #44 opened 2026-12-22 (20:34:33Z, head `916c873`).*

**What it is (D42 / R10):** Grafana is the admin's. A **per-stream metric** labelled user,
environment/source, market and instance; **the launcher's health** — children up, restarts per key.
Alex's **two dashboards**: an **overview** (every running key, its markets, last-tick ages, heartbeats,
restarts) and a **lookup** (by user, key or market). **One healthchecks.io check for the launcher**
(D33's dead-man ping); per-key liveness lives in Grafana. Dashboards as code in `deploy/grafana`,
`DashboardsTest`'s contract extended to both.

**For the nod** *(held 2026-12-22 — the rulings follow: the cardinality R1, R2 and R4, the dashboards R3, the pings R5)*: the
labels' cardinality against Grafana Cloud's 10,000-series free tier (591 in use at the one-month review); whether the existing
operations and domain dashboards fold into the new two or stay beside them; the children's own pings (none — R10: one check, for
the launcher).

**Tests:** `DashboardsTest` pins each new dashboard's variables and queries (mutation: drop a label from
a query → red); every new series pre-registered at zero (B29's rule).

**The nod (ruled 2026-12-22)** (D13; Alex: "agree with all, go ahead" — R1–R7):

- **R1 — A `key` label on every collector series**, beside user, source and market — no new series (one key is one process); the
  lookup's handle.
- **R2 — The launcher's health as metrics:** `tradebench.launcher.children` (a gauge per key and state) and
  `tradebench.launcher.restarts` (a counter per key), both at zero from a key's appearance (B29); a removed key's series end;
  ~5 series a key.
- **R3 — Three dashboards:** an **overview** (new — the landing page), a **lookup** (the domain dashboard reworked: user, key,
  market), and **operations** kept as the per-process drill-down — D42/R10's two dashboards, plus operations.
- **R4 — The series budget:** 464 of 10,000 today; ~1,100 projected for `v0.3.0`'s two keys; ~460 for each further two-market
  key. The overview's usage panel is the check, and the runbook and `deploy/grafana/README.md` say so.
- **R5 — No new alerts in T6:** the healthchecks.io check covers a key not running (T5's ping); a per-key alert is E9's digest
  (D30).
- **R6 — Tests:** `DashboardsTest` pins the new dashboards; the launcher's metrics read through an in-memory OTel reader; the
  `key` label pinned on every series.
- **R7 — Ships in `v0.3.0`;** the dashboards are pushed at T8's deploy, not before (carried to §T8).

**Built (2026-12-22)** on `e10-t6-observability`, cut from main `a2529d9` — two commits, then the review's (below):
- **`f7d8855`** — the code, tests and dashboards: the `key` label on the collector's and the jobs' series (R1); `LauncherMetrics`
  — the launcher's health per key and state, and its restarts (R2); `collector-overview.json` new, `collector-domain.json`
  reworked into `collector-lookup.json` (uid `tradebench-collector-lookup`), `collector-operations.json` kept (R3);
  `DashboardsTest`, `LauncherMetricsTest` and the key-label pins (R6).
- **`6d7fa89`** — the docs: `deploy/grafana/README.md`, the runbook, `docs/design/tech-notes.md` and the market-data-service
  component page — the three dashboards, the key label, the launcher's health, the series budget (R4), `v0.3.0`'s push (R7).

Mutation-verified (G5): 33 breaks, every one red — five survived at first and got tests (K3, K4, H9, H10, LM4; `f7d8855`'s message says four) (the assembly's and the daily jobs'
key wiring; a key's restarts reset on unpark or on its removal — they are never reset; the restarts counter made non-monotonic) — the figures from
`f7d8855`'s message. A smoke run of the real image (the same message): a key with no file `refused`, a crashing one `backing_off`
then restarted with its restarts counted; a child's resource carrying its instance and its key.

After the review:
- **The doctrine review passed with findings → addressed in `20aa1fe`:** a parked key whose key file has gone reads `refused`
  (`parked` again once the file is back); the dashboards' state names pinned; two descriptions made true — 4 more breaks, red.
- **`916c873` — built at Alex's word ("yes pls", 2026-12-22):** the review's pointer into T5's code. A key removed and re-added
  while its old child still let go of the key's lock was started at once; the new child met the lock held and exited 1 — a false
  crash, an `ERROR` line and a restart on T6's own counter. Observed failing first; now it waits as a replacement does — the old
  child its predecessor, its grace running on from when it was asked to stop. Mutation: W1, W2 red; W3 an equivalent mutant (the
  same process stopped or killed twice).

**Mutation across T6:** 39 breaks — 38 red on assertions, 1 equivalent (W3). **G1:** the pre-commit value check over every
commit's content; the messages and diff scanned for the production identifiers seen in the session — none (the build session's
report). **PR #44** opened 2026-12-22 (https://github.com/amfshr/tradebench/pull/44; head `916c873`) — CI green on that head (`build`, `web`,
GitGuardian); ~~awaiting Alex's review.~~ *(merged 2026-12-23 — below)*

**Beyond the nod — five items for Alex's ruling at the PR (#44)** *(accepted by his merge 2026-12-23 — below)*:
- **R3's one row per key as a table, plus two charts** — status lines from Loki, heap per process.
- **Six launcher states, not four:** `running`, `backing_off`, `parked`, `refused`, `stopped`, `stopping` (`Launcher.KeyState`) —
  `refused` and `stopped` added. With the restarts counter that is **7 launcher series a key**, where R2's ~5 counted four states.
- **Each child's `OTEL_RESOURCE_ATTRIBUTES` gains `tradebench.key=<key>`,** so its Loki lines filter by key.
- **The operations dashboard's log panels filter by the picked instance.**
- **The re-add fix (`916c873`)** — in T5's code, built at Alex's word, above.

**Merged (2026-12-23).** PR #44 (opened 2026-12-22T20:34:33Z), merged by Alex — GitHub stamps 2026-12-23T10:39:23Z — merge
`d7a610e`; `build`, `web` and GitGuardian green on the head `dc05fca` (the board commit `dc05fca` on top of `916c873`). Every DoD
item ticked in the PR body but "pushed to the stack and live at T8" — T8's by the nod's own R7, carried to §T8 with T6's deploy
steps (the three dashboards pushed, the old *Collector — domain* deleted). **The five items beyond the nod** (above) are accepted
by Alex's merge ("merged #44", 2026-12-23) — he gave no separate words on them; they stand as built, not as ruled in words. The
board's Done history entry is tagged E10-T6.

**DoD:** the board row.

## T7 — Tick retention in Postgres ✅ (done 2026-12-26 — PR #45, merged by Alex 2026-12-26T11:32:50Z, merge `ed0ef4f`; not deployed — ships in `v0.3.0`, T8, its live check T8's; started 2026-12-23; design nod ruled 2026-12-23, Alex — D13, R1–R8: 14 days in Postgres, row deletes not partitions, B39 folded in; built 2026-12-23, D46 recorded; the three items for the PR accepted by Alex's merge)

**Type** build · **Branch** `e10-t7-tick-retention` (cut from main `801dfbc`) · **Started** 2026-12-23 · **Blocked by** —

*Started 2026-12-23; its design nod (D13) posed and ruled the same day (Alex: "okay i accept the recommendations", then, after
an explanation of partitions against row deletes, "build it with row deletes, add the partition backlog item" — R1–R8 below).
The partition model captured as backlog **B49**; **B39** folded in (R5). Built on `e10-t7-tick-retention`.*
*Built 2026-12-23 (below); PR #45 opened 2026-12-23 (12:26:18Z, head `9f02fc2`); merged 2026-12-26 (below).*

**What it is (B33):** decide and build how long ticks stay in Postgres. Measured 2026-12-13 on the box:
the database 1,192 MB, ticks 1,175 MB (98.6%), about 175 bytes a tick, growing about 0.6 GB a month for
one market; the disk 10.2% of 75 GB. Since D39 the Parquet archive is the tick record, and `reload-ticks`
is proven on production. **The likely shape** (Alex, 2026-12-13, not ruled): ~90 days of ticks in
Postgres, older days only in Parquet, reloadable with `reload-ticks`. B33's trigger is the disk passing
50% or NASDAQ landing, whichever first — so it follows T2.

**2026-12-14 — the growth estimate was low (a pointer, not a scope change).** T2's nod estimated NASDAQ would roughly double
tick growth (~1.2 GB a month); on the first night NASDAQ ticked several times the DAX's (≈217,000 against ≈31,000 in the 8 h to
~08:00Z). To be re-measured over a full weekday; the figure may bring T7 forward (Alex's call). See §T2's correction.

**2026-12-22 — B39 and the launcher's heap (a pointer, not a scope change).** T5 gives each key's child 512 MB, sized for the
archive's peak (accepted by Alex at PR #43); Alex: the archive streamed to R2 in batches (B39) should keep memory from capping
out — what would let that heap come down later.

**Alex, 2026-12-13:** "it seems fine to have the most recent week or two, and cull the rest once it is in the bucket,
and then it's down to me to duplicate the bucket data sporadically." The shape is standard tiered storage — a hot,
writable store for recent ticks and compressed columnar files on object storage for history (kdb+'s intraday/
historical split, TimescaleDB's retention policies, Parquet lakes) — so the window narrows to **~14 days**: the heal
looks back 7, the archive runs nightly, and Postgres then holds ~2 GB for two markets, flat. **Four faults to design
out at the nod:**
1. **The archive becomes the only copy of old ticks** (the dumps hold none since D39). R2 is durable against hardware
   loss, not against a mistaken delete, an account problem or a bucket wiped by a bug. The second copy is Alex's
   mirror (`scripts/r2-mirror.sh` — copy, never sync); consider a habit (monthly) and R2's object versioning or lock.
2. **A re-run archive could overwrite good history with nothing — the serious one.** The archiver exports whatever the
   database holds for a day: re-run on a culled day (by hand or by a bug), it would write an empty ticks file over the
   real one. The cull ships with a guard: never archive a day beyond the window, and never replace a Parquet file with
   one holding fewer ticks (fail closed, P9).
3. **Cull only what is verifiably archived:** the day's `archives` row present, the object in R2 with a matching
   checksum, the day older than the window — otherwise kept, and said so.
4. **Postgres does not return space after a `DELETE`** (dead rows are reused, never handed back). ~~Partition `ticks` by
   day or week so a cull drops a partition — instant, the space freed. A migration, so the nod rules it.~~ *Superseded
   2026-12-23 by R3 (Alex: "build it with row deletes"):* each collector prunes its own key's rows with the rights it already
   has; partitioning needs owner (DDL) rights, a day's partition is all-or-nothing across keys, and it migrates the biggest
   table — so retention as one database-level job waits for a home for that job (backlog **B49**). With row deletes the space is
   reused, not returned: the disk plateaus at ~2–3 GB.

**Its design nod comes first** — it changes what the database holds. **For the nod** *(held 2026-12-23 — the rulings follow:
the window R1, the verification and the prune's `job_runs` row R2, partitions R3, the decision entry R8)*: the window (~14 days,
above); that a day is pruned only once its archive is verified present (fail closed, P9); how the prune runs (the daily
job, its own `job_runs` row); whether the rule is a decision entry (Alex's call).

**The nod (ruled 2026-12-23)** (D13; Alex: "okay i accept the recommendations", then "build it with row deletes, add the
partition backlog item" — R1–R8):

- **R1 — 14 days of ticks in Postgres.** A UTC day is pruned once it is more than 14 days old — the edge exact. The archive's
  last possible re-run is 7 days after a day (the daily jobs' look-back), so the window leaves a week's margin.
- **R2 — Prune only what is verifiably archived,** per key's market-day: the manifest row present; the ticks file downloaded
  from the bucket; its SHA-256 equal to the manifest's; its row count equal to Postgres's for that market-day; the market-day's
  rows deleted in one transaction. Otherwise kept, and loud (P9). Each prune its own `job_runs` row (`prune`). The archive
  token may need read access — checked at the build and the deploy (§T8).
- **R3 — Row deletes, not partitions.** Each collector prunes its own key's rows with the rights it has; no migration of the
  `ticks` table; the disk plateaus at ~2–3 GB (space reused, not returned to the OS). This reverses the lean of fault 4
  above; the partition model is backlog **B49**.
- **R4 — The re-archive guards:** the archive refuses a day older than the window, and refuses to replace a ticks file with
  one holding fewer rows. The manifest gains a row count — a migration, backfilled from past `job_runs` details.
- **R5 — B39 folded in:** the archive streams rows from Postgres in batches into DuckDB; `reload-ticks` and the prune's count
  read Parquet the same way; memory flat. The child heap is re-measured at T8 before any change (§T8).
- **R6 — The second copy:** the R4 guards; a fresh home mirror (`scripts/r2-mirror.sh`) as a T8 deploy step, before the first
  prune runs (§T8); B41 (the automated mirror) recommended soon after.
- **R7 — A restore reloads the window's 14 days,** not everything; older days stay in the lake (DuckDB, D43).
- **R8 — The rule recorded as D46.**

**Out of scope (the nod):** partitioning (B49), B41, lowering the heap.

**Tests:** a day inside the window kept; a day outside it pruned only when its archive is present, kept
(and loud) when not (failure-mode, mutation: skip the archive check → red); the window's edge exact; a re-archive of a
culled day refused, never an empty file written over a full one (mutation: drop the guard → red).

**Built (2026-12-23)** on `e10-t7-tick-retention`, cut from main `801dfbc` — three commits on the nod's board commit
`24b91fe`, then the review's (below):
- **`a5b58f1`** — the code and tests: `Retention`, 14 UTC days kept (R1); `TickPrune` — after the daily jobs each wake, a
  key's market-days past the window fetched from the bucket, SHA-256 and tick count checked, deleted in one transaction,
  else a failed `prune` run, an `ERROR` line and a retry on the jobs' back-off (R2); row deletes per key in `TickStore`, no
  change to `ticks` (R3); the archive's two guards and the manifest's row count (V7, `archives.row_count`, backfilled from
  each market-day's latest successful archive run) (R4); the archive read through a cursor and written in batches,
  `reload-ticks` and the prune reading Parquet the same way (R5, B39).
- **`8dd60ba`** — the docs: **D46** recorded in `docs/decisions.md` (R8); the prune and the archive's guards in the Field
  Manual; a restore reloads the window (R7); the component map gains jobs, heal and archive.
- **`e85b514`** — a javadoc tidy (no decision reference in `Retention`'s).

After the review:
- **The doctrine review passed with findings → all addressed in `9f02fc2`:** a DuckDB that will not load fails the day, not
  the jobs runner (the prune catches `LinkageError` too); the prune's interrupt, temp-file and later-day paths tested; the
  streamed read pinned — autocommit off and a fetch size of 10,000 — and a **`memoryTest`** lane in `check` exporting
  250,000 ticks under a 40 MB heap; the runbook's remedy for a never-archived day corrected; T8's steps sharpened (§T8).

**Mutation across T7:** 32 breaks, all red — 25 in `a5b58f1`, 7 in `9f02fc2` (the figures from the commit messages). **The
B39 memory proof** is a probe, not committed: a 1.5M-tick day archived under a 160 MB heap, where main's code ran out of
memory on the same day (`a5b58f1`'s message). **PR #45** opened 2026-12-23 (https://github.com/amfshr/tradebench/pull/45;
head `9f02fc2`) — CI green on that head (`build`, `web`, GitGuardian); ~~awaiting Alex's review.~~ *(merged 2026-12-26 — below)*

**For Alex's ruling at the PR (#45)** *(accepted by his merge 2026-12-26 — below)*:
1. **A never-archived day past the window** can be neither pruned nor archived — its ticks stay and its `ERROR` repeats
   daily. Expected none (every archive since 2026-10-16 succeeded); T8 has the query to find any. Keep them, or a one-off
   export and delete — Alex's call.
2. **The first wake prunes ~65 market-days in one pass,** and there is no setting to deploy with the prune off — a small
   change if he wants one.
3. **Beyond the nod:** `JobRetry` extracted (the daily jobs' back-off, shared with the prune); `JobsRunner` takes any work;
   the `memoryTest` lane.

**Merged (2026-12-26).** PR #45 (opened 2026-12-23T12:26:18Z), merged by Alex — GitHub stamps 2026-12-26T11:32:50Z — merge
`ed0ef4f`; `build`, `web` and GitGuardian green on the head `5011669` (the board commit on top of `9f02fc2`). **The three items
for his ruling** (above) are accepted by Alex's merge — he gave no separate words on them; they stand as built, not as ruled in
words: a never-archived day past the window is kept, its `ERROR` daily (expected none; T8 has the query); the first wake prunes
~65 market-days in one pass, with no setting to deploy the prune off; `JobRetry` extracted, `JobsRunner` taking any work, the
`memoryTest` lane. **Not deployed:** it ships in `v0.3.0` (T8); its live check is T8's, with its deploy steps (§T8). **B33** and
**B39** closed with it. The board's Done history entry is tagged E10-T7.

**DoD:** the board row.

## T8 — Release `v0.3.0` 🔶 (started 2026-12-26; design nod ruled 2026-12-26, R1–R7 — the deploy moved to Tuesday 2026-12-29 ~22:15 UTC; ~~not deployed~~ `v0.3.1` deployed 2026-12-30 21:16 UTC; step 16 proven 2026-12-31)

**Type** ops · **Branch** `—` · **Started** 2026-12-26 · **Blocked by** —

**Progress 2026-12-31** (the record: `docs/operations/2026-12-27-v0.3.0-deploy.md`): `v0.3.1` deployed 2026-12-30 21:16 UTC,
superseding `v0.3.0`. Step 16 (R4) proven — NASDAQ added to the live key in place at 13:25:42 UTC and the Dow
(`IX.D.DOW.DAILY.IP`) at 14:41:42, the live DAX unbroken, the demo key untouched. Wednesday 2026-12-30's archives succeeded for
every key's market. The window verified — Postgres's oldest demo ticks 2026-12-17. **Remaining (R7):** 48 h clean (to
2027-01-01 ~21:16 UTC); Thursday 2026-12-31's archives; the restore drill (R5), moved to 2027-01-01 (Alex). Then T8 closes on
Alex's confirmation, and T11's PR merges.

*T6 merged 2026-12-23 (PR #44, merge `d7a610e`); T7 the last ticket the release bundles (Alex, 2026-12-19) — merged 2026-12-26
(PR #45, merge `ed0ef4f`). Unblocked 2026-12-26; started the same day, its design nod posed and ruled (below).* ~~Blocked by T6.~~ ~~Blocked by T7.~~

**What it is:** the epic proven on production. Two keys live — e.g. the platform demo key and a second
key (which one is Alex's call); a market added mid-session on a running key with the other markets'
ticks continuous; the restore drill per key (the runbook §6); the runbook updated for adding a key and
adding a market.

**For the nod:** ~~whether T1 and T7 must be merged before the tag (Alex's call — the build order puts
only T6 in front)~~ *answered 2026-12-19 (Alex): the release bundles T4, T5, T6 and T7, each merged to main as done —
T7 is in `v0.3.0`; T1 shipped already in `v0.2.2`*; ~~the deploy's window (a weekend, as `v0.2.0` and `v0.2.1`)~~ *ruled 2026-12-26 — Sunday 2026-12-27, R2 below*; ~~B14 if the added market is
a key's third~~ *(built in E10-T4, R8 — the session verdict relative; B14 closed 2026-12-21)*.

**The nod (ruled 2026-12-26)** (D13; Alex: "i agree on all, i want to have all the code out to be able to see how it performs this
coming week, if its good and as expected we can move onto a refactor restructure job which will finish the app bar any new features
and requirements later when we do control service" — R1–R7):
- **R1 — Straight to `v0.3.0`; `v0.2.6` never deployed.** `v0.2.6`'s one step — `TRADEBENCH_SINK` removed from
  `/etc/tradebench/market-data.env`, a copy kept (§T10) — joins `v0.3.0`'s steps; T10's live check moves into this ticket's
  (T10 closes with it). The rollback is the runbook §4 "Across `v0.3.0`" to `v0.2.5`, which now also needs `TRADEBENCH_SINK` put
  back (`v0.2.5` requires it).
- **R2 — The window:** ~~Sunday 2026-12-27, before the markets open at 23:00 UTC~~ *(moved 2026-12-29, below)* Tuesday
  2026-12-29, ~22:15 UTC, before the markets open at 23:00 UTC.
- **R3 — The second key is Alex's IG live key:** the platform user, environment `live`, key `platform-live`, the lake
  `feed=ig-live`, starting with the DAX only. Its key file is created on the box at the deploy and checked by eye; its
  credentials never pass through Claude.
- **R4 — The in-place add, proven ~~Monday 2026-12-28~~ Wednesday 2026-12-30 mid-session** (T4's live check): NASDAQ added to the live key while its DAX
  streams — NASDAQ ticking within ~30 s, the live DAX's ticks continuous, the demo key untouched, a `market_added` row, the
  overview showing it.
- **R5 — The restore drill per key, on the Mac, ~~Tuesday 2026-12-29~~ Thursday 2026-12-31:** ~~Monday~~ Wednesday night's dump into a throwaway Postgres, then
  `reload-ticks` over the 14-day window for each key's markets (demo from `feed=ig-demo`, live from `feed=ig-live`), every day
  whole.
- **R6 — One ordered deploy document,** `docs/operations/2026-12-27-v0.3.0-deploy.md`, collecting every step carried from T4–T7
  (below) plus R1's. ~~*Being written at this update; not on main.*~~ *On main since `82e1c01` (2026-12-26); re-dated to the
  new window 2026-12-29.*
- **R7 — Done means:** both keys streaming 48 h with no unexplained restart; ~~Monday's and Tuesday's~~ Wednesday's and
  Thursday's archives succeeding for every key's market; the first prune verified, Postgres's ticks down to the window; R4
  proven; R5 whole. Then E10 closes — *(amended 2026-12-29, D47)* once T11 is done too.

**The window moved (Alex, 2026-12-29):** "i can probably tonight deploy at ~10:15 then tmr we can monitor and carry on with the
tickets in the epic" — the prep and the deploy Tuesday 2026-12-29, the deploy ~22:15 UTC; Wednesday 2026-12-30 monitored, the
in-place add (R4) mid-session; the restore drill (R5) Thursday 2026-12-31 from Wednesday night's dump; 1 January the markets are
shut. The deploy document keeps its filename and carries the new dates. ~~Not deployed at this update.~~ *(Deployed — the progress note above.)*

**After E10 (Alex, 2026-12-26 — the direction, not a ruling on B46's content):** watch `v0.3.0` perform this week; if it is good and
as expected, the refactor/restructure — backlog B46, its design session once T8 is done and settled (B46's *When*, ruled 2026-12-23:
after T8, before E9-T8) — "which will finish the app bar any new features and requirements later when we do control service".

**E10-T4's live check carried here** *(added 2026-12-21 — T4 merged, PR #42, merge `8133ce7`)*: T4's DoD item "live at T8"
moved to this ticket — T4 is live when `v0.3.0` is deployed and checked (the board row's DoD).

**E10-T5's live check carried here** *(added 2026-12-22 — T5 merged, PR #43, merge `781c9e7`)*: T5 has no deploy of its own
(its R9) — T5 is live when `v0.3.0` is deployed and checked (the board row's DoD); its deploy steps are below.

**E10-T6's live check carried here** *(added 2026-12-23 — T6 merged, PR #44, merge `d7a610e`)*: T6's DoD item "pushed to the
stack" moved here by its R7 — T6 is live when `v0.3.0` is deployed, its three dashboards pushed and the old domain dashboard
deleted (the deploy steps below), and checked (the board row's DoD).

**E10-T7's live check carried here** *(added 2026-12-26 — T7 merged, PR #45, merge `ed0ef4f`)*: T7 has no deploy of its own —
T7 is live when `v0.3.0` is deployed with its deploy steps (below — the home mirror before the first prune, the token's read
access, the never-prunable days' query, the first wake's pass, the heap re-measured) and checked (the board row's DoD).

**Deploy steps carried here** *(added 2026-12-26 — the T8 nod, R1)*: delete `TRADEBENCH_SINK` from `/etc/tradebench/market-data.env`,
a copy kept (`v0.3.0` refuses it, `v0.2.5` requires it — a rollback to `v0.2.5` puts it back), and from the local `.env`.
*(added 2026-12-20 — E10-T4's R2, built in `7dcfe8b`)*: move the box's `streams.yaml` into the
folder `/etc/tradebench/streams/` (the folder 0755, the file 0644 — bind-mounted read-only, so live edits arrive) and change
`TRADEBENCH_STREAMS_FILE` to `/etc/tradebench/streams/streams.yaml` in `/etc/tradebench/market-data.env`, as `v0.3.0` deploys.
*(added 2026-12-21 — E10-T5's build, §T5)*:
- **The keys folder readable by the image's user:** `chown -R 10001 /etc/tradebench/keys && chmod 700 /etc/tradebench/keys &&
  chmod 600 /etc/tradebench/keys/*.env` — the launcher reads the keys folder itself as the image's user; left at root's `0600`
  it refuses each key ("env file cannot be read").
- **`TRADEBENCH_KEY` out of `/etc/tradebench/market-data.env`** — the launcher names each child's key; the value is overwritten
  anyway, but stale.
- **The instance becomes `<box instance>-<key>` per child (R5):** the old instance's `capture_status` rows stay frozen (each
  instance deletes only its own) — delete them once after the deploy, as the owner role:
  `DELETE FROM capture_status WHERE instance = '<old box instance>'`. Grafana panels filtering by instance (T6) follow the new
  names.
- **The live key's file checked by eye before it is added:** a trailing comment after a value is now read as the shell reads it
  (fixed in T5), but look.
- **Roll-forward after a rollback** reverses the runbook §4 "Across `v0.3.0`" steps: the streams back into the folder,
  `TRADEBENCH_KEY` out, `TRADEBENCH_STREAMS_FILE` the folder's.
- **Production's key names checked plain:** letters, digits, `.`, `_` and `-`, starting with a letter or digit, at most 64 —
  one that is not refuses every stream (the whole streams file is rejected; `02bc1d0`).
- **The container's memory watched at the first night:** `mem_limit: 2g` is unmeasured for two keys archiving at 00:10 (§T5,
  R6's heap as built).
*(added 2026-12-22 — E10-T6's build, §T6, R7)*:
- **The three dashboards pushed after the deploy** — `deploy/grafana/collector-overview.json`, `collector-lookup.json` and
  `collector-operations.json` (the `key` label and the per-key instances exist only from then) — and the old *Collector —
  domain* (`tradebench-collector-domain`) deleted: the lookup replaces it. Watch the overview's *Metric series in use* panel
  (R4: ~1,100 projected for two keys; orange past 7,000).
*(added 2026-12-23 — E10-T7's nod, §T7)*:
- **A fresh home mirror before the deploy** (R6) — `scripts/r2-mirror.sh` run to the home drive, so the lake has a
  second copy before Postgres stops holding old days. *Before the deploy, not after* (the T7 review's finding 5): the
  first prune runs on the first wake, ~5 minutes after start, and there is no setting to deploy with it off.
- **The archive token's read access checked** (R2) — the prune downloads each ticks file to verify it. **Not checked at
  the build** (no access to the token from the laptop); on the box before the deploy. Without read, every prune fails
  closed — the day kept, an `ERROR` line a day — so it is safe but does nothing.
- **Days that can never be pruned, checked before the deploy** — a market-day with ticks past the window and no archived
  ticks file can no longer be archived (the archive refuses a day past the window), so its ticks stay and its `ERROR`
  repeats daily. Expected none (every archive since 2026-10-16 succeeded); the query, as the reader role:
  `SELECT i.epic, t.ts_utc::date, count(*) FROM ticks t JOIN instruments i ON i.id = t.instrument_id WHERE t.ts_utc <
  current_date - 14 AND NOT EXISTS (SELECT 1 FROM archives a WHERE a.kind = 'parquet_ticks_day' AND a.instrument_id =
  t.instrument_id AND a.source_id = t.source_id AND a.user_id = t.user_id AND a.covers_date = t.ts_utc::date) GROUP BY 1, 2`.
  What to do with any it finds is Alex's call (keep them, or a one-off export and delete).
- **The first wake prunes ~65 market-days in one pass** (2026-10-16 onward, NASDAQ from 2026-12-13): minutes on the jobs
  thread, a burst of WAL and a long autovacuum of `ticks` after; the disk does not shrink (space is reused). Re-measure a
  busy day's delete on the box (0.4 s on a laptop).
- **The child heap re-measured before any change** (R5) — the streamed archive should keep it flat; the 512 MB stays until
  measured.

**DoD:** the board row.

## T9 — The archive bucket layout per user ✅ (done 2026-12-19 — PR #39, merged by Alex 2026-12-18T18:16:19Z, merge `40c78bf`, `v0.2.5`; deployed 2026-12-19 09:56Z; B44's cleanup PR #40, merge `958aa7c`; design nod ruled 2026-12-16, Alex — D13; cut 2026-12-14 — the T3 nod's R6)

**Type** build · **Branch** `e10-t9-lake-layout` (cut from main `5d8bd01`, 2026-12-16) · **Started** 2026-12-16 · **Blocked by** —

*Unblocked 2026-12-15 by T3's merge (PR #38). Started 2026-12-16 — Alex: "start the T9 nod now"; the branch cut the same day.
Alex's sequencing (2026-12-16) puts T9 before T4. Built on the branch 2026-12-16 (`51e216d` the layout and `relayout-archive`,
`f859b89` the mirror, the restore, the runbook and the dumps' own bucket); no PR opened yet; not deployed.* *(Done 2026-12-19 — the closing note at the end of this section.)*

**What it is (the T3 nod's R6, 2026-12-14 — Alex: "so when we add users their data isn't mushed
together"):** the archive's layout made ready for more than one user, before T5 has each key write its
own prefix (D42 R8). Cut as its own small ticket so T3 takes no scope. Today the archive is
`<user>/<source>/<market>/<day>` (D17) with the nightly dumps beside it under a top-level `dumps/`.

- **Backups to their own bucket** — the nightly dumps hold every user's data, need different access, and
  a user named `dumps` would collide with today's top-level `dumps/`. Their own token.
- **User folders keyed by an immutable user id**, never the display name (names change or get reused).
- **Hive-style partition names** — `user=…/source=…/market=…/date=…/` — so DuckDB and Spark read the
  dimensions from the path. *(The second level is `feed=`, not `source=` — the T9 nod, R2.)*
- **The `archives` table stays the index** — one row per object (the manifest D25 names).
- **The move:** the ~240 existing objects copied to the new keys, the `archives` rows updated;
  `reload-ticks`, `scripts/r2-mirror.sh`, `deploy/backup.sh` and the runbook updated.
- **The lake's layout for the backtester** *(added 2026-12-15 — D43, the tick-store session's R6)*: each file sorted by
  time, with sensible row groups and zstd compression; one-minute bars stored and every other timeframe derived on read
  (D15); vendor history (Databento) in the same layout under its own source; no table format (Iceberg, Delta) — the
  `archives` table is the catalogue. ~~The move rewrites the existing files into this shape, so it happens once.~~
  *(The existing files are already time-sorted and zstd, so the move is a rename, no rewrite — the T9 nod, R4.)*

**Build order** (the T3 nod): T3 → T9 → T4 → T5, or T9 alongside T4 — this ticket's nod's call. It
must land before T5.

**Design nod — ruled 2026-12-16** (D13; Alex: "i agree with all six, go ahead"):

- **R1 — User folders keyed by the immutable numeric user id** (`user=1`), never the name — names change or
  get reused, and a name is personal.
- **R2 — The second level is the feed**, `feed=ig-demo` / `feed=ig-live` (the capture that wrote the files;
  vendor history later `feed=databento`), not `source=` — a bars file holds streamed and healed rows, and
  each row keeps its own `source` column (P8).
- **R3 — The files are `ticks.parquet` and `bars_1m.parquet`** — the timeframe in the name (D15, D43).
- **R4 — The move is a one-off command in the image, `relayout-archive`:** from the `archives` manifest, a
  server-side copy; the copy read back and its SHA-256 checked against the row; only then the row repointed
  (and only if it still names the old key). Already-moved objects are skipped, so a stopped run is rerun;
  `--dry-run`; it deletes nothing — the old keys go by hand after a restore drill over the new layout. The
  existing files are already time-sorted and zstd, so it is a rename, no rewrite.
- **R5 — The nightly dumps move to their own backup bucket with their own token** (Alex creates both in
  Cloudflare); the old `dumps/` prefix ages out under its 8/29-day retention; the collector's key then
  reaches only the archive bucket.
  *Corrected 2026-12-16 (the doctrine review's finding 2): the old `dumps/` does **not** age out — `backup.sh`'s retention
  prunes only `$TRADEBENCH_BACKUP_BUCKET`, so once that names the new bucket nothing deletes the archive bucket's dumps.
  They are deleted by hand once the backup bucket holds a week of dailies and a weekly (the runbook's move, step 6).
  Claude's premise was wrong; the outcome R5 wants — the archive bucket holding the lake alone — stands.*
- **R6 — Released alone as `v0.2.5` and watched:** Alex creates the bucket and token and updates
  `backup.env` → deploy → `relayout-archive` dry run, then the run → every row resolves (a `reload-ticks`
  drill over the new layout) → the mirror updated → only then the old keys deleted. Not tied to the quiet
  hour.

**The resulting layout:** `user=<id>/feed=<feed>/market=<epic>/date=<day>/{ticks,bars_1m}.parquet`.

**DoD:** the board row.

**Done (2026-12-19).** **PR #39** merged by Alex 2026-12-18T18:16:19Z, merge `40c78bf`; on its head `0c8ff9d` `build`, `web` and
GitGuardian green; tagged **`v0.2.5`** (the release build green, the image pre-pulled). The PR body's figures: `./gradlew build` 613
tests; 25 mutants killed and 1 equivalent on the code (the catalogue's kind filter, which the joins already enforce), 5 killed on the
mirror script; the doctrine review **FAIL** (a move racing a re-archive could overwrite the newer file; the irreversible delete
ungated; the old dumps never ageing out) → fixed in `7b382f9`, the re-review **PASS-with-findings** → fixed in `679df6b`.

**Ruled during the move (Alex, 2026-12-18).** The lake moved into a **new, better-named archive bucket** — the old one copied across
with rclone, keys unchanged, and `relayout-archive` run there — rather than relaid in place; the old bucket then deleted whole. The
backup bucket is organised by engine and database: `postgres/<database>/{daily,weekly}/`. Integer user ids stay in the lake (a public
UUID only if ids are ever exposed — B45, for E9). The new bucket's name is kept, although an early checklist commit on the branch
(`d88fa6d`) named it. **B45** (a schema or a database per service, and the users carried) added for E9's design.

**The move, in brief.** 2026-12-18: the old dumps (8 dailies, 4 weeklies) copied into the backup bucket's `postgres/market_data/`
with their original dates (`rclone check` 12 matching); the archive's 120 files copied, 0 differences. 2026-12-19 (a Saturday,
markets closed — no ticks lost): the re-copy 124 matching (Friday's 4 files added); the retry query 0 rows; `v0.2.5` deployed 09:56Z
(the streams line, the lock, `CONNECTED:WS-STREAMING`); `relayout-archive` dry run 124 to move, then 124 moved, 0 already in place;
0 rows left on an old key; a restore drill from the new layout into the box's database — the DAX 55 days, NASDAQ 7, every day whole,
0 inserted; the Mac mirror with the new script summarised both markets; the 124 old-layout copies deleted from the new bucket (dry run
124), `user=1/` left alone (124 objects, 56.6 MiB); the old archive bucket emptied (a guarded delete, 136) and deleted in Cloudflare
with its token; the box's leftover env copies and the drill's copy removed (`/etc/tradebench` now holds `backup.env`, `keys/`,
`market-data.env`, `postgres.env`, `release`, `release.previous`, `streams.yaml`). The 02:30Z dump on 2026-12-19 landed in the backup
bucket's `postgres/market_data/daily/`.

**B44 closed.** **PR #40** (`e10-t9-b44-cleanup`) removed the move's code, tests, start script, runbook section and checklist
(`ObjectStore` back to its pre-T9 form), and the runbook's finished E10-T3 one-off section; the runbook §4 now says never roll back
below `v0.2.5`. The doctrine review pass-with-findings, all four addressed; merged by Alex 2026-12-19T10:31:30Z, merge `958aa7c`.

**Still to see (the next session's check-up):** the first archive written by `v0.2.5` runs 2026-12-20 00:10Z (Saturday's — nothing
traded); the first real new-layout files 2026-12-21 00:10Z, for Sunday's open. **Housekeeping (Alex's):** delete the branches
`e10-t9-lake-layout` and `e10-t9-b44-cleanup`.

## T10 — The collector's entry point 🔶 (started 2026-12-19; the `Main`/runnables discussion its design nod, held 2026-12-19, Alex — D13, D44; merged 2026-12-19 — PR #41, merge `72e174d`, `v0.2.6`; never deployed — closes with T8's live check, T8's nod R1, 2026-12-26)

**Type** build · **Branch** `e10-t10-entry-point` (cut from main `0c93346`, 2026-12-19) · **Started** 2026-12-19 · **Blocked by** —

*The `Main`/runnables discussion — Alex's item (raised 2026-12-14: "clean up the runnables in collection service, i.e.
making main cleaner"), sequenced 2026-12-16 after T9 and before T4 as "not a ticket" — held 2026-12-19 and resolved
into this ticket. The discussion was its design nod (D13). Record: `docs/design/sessions/2026-12-19-the-collectors-entry-point.md`
(CLOSED); decision **D44**. Blocks T4 (R5). Built on the branch 2026-12-19 (`4eaa452` the code, `2243fad` the docs);
doctrine review pass-with-findings, all addressed (`fe5eb88`); PR #41 open, awaiting Alex's review; not deployed.*

*Merged 2026-12-19: PR #41, merged by Alex — GitHub stamps 15:45:00Z — merge `72e174d`; `build`, `web` and GitGuardian
green on the head `392b4c9`; tagged **`v0.2.6`** — the release build failed on its first run (Maven Central answered
`429 Too Many Requests` fetching the DuckDB jar — not the code) and passed on the re-run. **D44 amended** the same day
(main `951b519`; Alex, at PR #41's review: "yes watch the event writer too") — the event writer watched like the jobs
thread: capture runs on, an `ERROR` line every heartbeat. **Not deployed:** 🔶 until `v0.2.6` is deployed and the live
check is clean (the DoD's last item).*

*The deploy's timing (Alex, 2026-12-19 — replaces R5's "on a weekend" for T10):* "okay wait till monday … we will see how
mondays performs, and then if we need to do a deploy midweek we can do it after 10:00pm". `v0.2.6` waits for Monday
2026-12-21's check of the first new-layout archive (00:10Z — the first written by `v0.2.5` with real data), then deploys
midweek after 22:00 UTC, the quiet window (as `v0.2.4`, 2026-12-15 22:15Z) — not on a weekend. Deploying first would
have `v0.2.6` write Monday's archive and leave two suspects if it failed.

**What it is:** `Main` had grown into a second composition root that also parsed configuration and ran threads (the
session record's "Why now"); T5 makes it the per-key child and T4 adds a reconciler to it. Split it before either lands,
behaviour unchanged apart from R3.

**Design nod — ruled 2026-12-19** (D13; Alex: "agree with all six, go ahead, yes retire the json sink, and also yes i was
concerned with the complexity in main"):

- **R1 — `Main` splits into four:** `CollectorConfig` (the env read and checked once, every refusal before anything opens;
  its `toString()` names settings, never values) · `ApiKeyCapture` (open = today's wiring in today's order, the lock before
  any IG contact; run = boot + heartbeat; stop = today's shutdown hook's order, word for word) · `Workers` (the named
  threads: start, join within the 5 s bound, report the first essential worker that died) · `ConsoleLog` (today's
  `Main.log`, a `Consumer` built once). No lifecycle framework, no new dependency; `CaptureAssembly`'s explicit shutdown
  order stays; `ReloadTicks` stops reaching into `Main`'s statics.
- **R2 — The jsonl sink is retired:** `JsonlStore`, its test, `TRADEBENCH_SINK` and `TRADEBENCH_CAPTURE_DIR`;
  `scripts/run-capture.sh`, `.env.example`, `deploy/env/market-data.env.example` and the docs that cite it updated. The
  collector always writes to Postgres.
- **R3 — A dead jobs thread keeps capture running** (a restart loses ticks the heal cannot refill), said as an `ERROR`
  line on every heartbeat, not one `FATAL` line. The one behaviour change.
- **R4 — The name is `ApiKeyCapture`**, over `KeyCollector` (Alex: "a key can be anything" — it names the broker
  credential), in `marketdata.app`. T5's launcher runs one `ApiKeyCapture` per IG API key.
- **R5 — Its own ticket and PR before T4;** released alone as `v0.2.6` on a weekend with markets shut, so T4's release
  has one suspect. *(2026-12-19, Alex: the deploy midweek after 22:00 UTC, after Monday 2026-12-21's archive check, not on
  a weekend; and T4 ships in the bundled `v0.3.0` with T5–T7, so it no longer waits on `v0.2.6`'s deploy.)*
- **R6 — Left to T4's nod:** the sweep thread owns the stream's handles, so T4's subscribe/unsubscribe likely hand to the
  supervisor's thread; T10 leaves room for that, decides nothing.

**R2's doc surface** (a grep of the tree, 2026-12-19 — a starting list, not a scope bound): `docs/design/tech-notes.md`
(the naming example), `docs/design/architecture/components/market-data-service.md`, the Field Manual's
`foundations/06-the-advisory-lock-and-single-instance.md` and `market-data-service/` chapters 04 and 05. The board, the
epic plans, D44 and the session record cite it as history and stay as written.

**Before `v0.2.6` deploys** *(superseded 2026-12-26 — T8's nod, R1: `v0.2.6` is never deployed; this step joins `v0.3.0`'s, §T8, and T10's live check is T8's)*: delete `TRADEBENCH_SINK` from `/etc/tradebench/market-data.env` on the box, keeping a copy
(`v0.2.6` refuses it, `v0.2.5` requires it — the runbook §4 covers the rollback), and from the local `.env`.

**DoD:** the board row.

## T11 — The docs true for E10 🔶 (started 2026-12-31; cut 2026-12-29 — D47; the PR waits on T8's close, before E10 closes)

**Type** docs · **Branch** `e10-t11-docs-true` (cut from main `20d722e`) · **Started** 2026-12-31 · **Blocked by** T8 (the deploy — met; the merge waits on T8's close)

**Started 2026-12-31.** No design nod held: a docs audit whose scope this ticket already fixes — the start-ticket protocol's
step 3 trivial/mechanical skip, said explicitly; anything needing a ruling goes in the PR. **The audit target is `v0.3.1`**, the
deployed release (`v0.3.1` superseded `v0.3.0` on 2026-12-30) — the target amended below *(2026-12-31)*.
**The PR waits (Alex, 2026-12-31):** "can we get a pr open for the docs, and that can sit and wait until the dpeloy has been
verifed over 48hrs, then if all good we can merge and close the epic" — the PR opens now and merges once T8's done criteria
(R7) are met: 48 h clean from the `v0.3.1` deploy (2026-12-30 21:16 UTC), Thursday 2026-12-31's archives, the restore drill
(Alex, 2027-01-01).

**What it is (D47, Alex 2026-12-29):** "i also think we need to have a ticket to update all the docs, im thinking that the docs
should have to be updated as a part of every epic as a dod to make sure they dont become stale, and the amount of work becomes
larger to fix". E10's closing audit: every doc citing `market-data-service`, `core.streams` or the deploy audited against the code
at ~~`v0.3.0`~~ `v0.3.1` and made true — the Field Manual, the runbook, the component and design specs, the product overview, `CLAUDE.md`, the
READMEs, and the docs site (`web/docs`) rendering them.

**Known stale on main `82e1c01`** (Alex, 2026-12-29 — a starting list, not a scope bound):
- `docs/design/architecture/components/market-data-service.md` and the Field Manual ch.8
  (`docs/field-manual/market-data-service/08-the-resilience-belt.md`) still name the retired jsonl sink.
- The component spec, `docs/operations/runbook.md` and `docs/design/secrets-and-config.md` still describe `TRADEBENCH_KEY` and
  `TRADEBENCH_SINK` as current.
- The Field Manual's belt chapters (8, 10, 11) are written for one market.
- `CLAUDE.md`'s status paragraph — long; tightened.

**How:** each fix written by the code it describes, not by the ticket history — no ticket refs in prose beyond what the docs
already use. The board, the epic plans, the decisions and the session records cite history and stay as written.

**Order:** after T8's deploy, before E10 closes — T8's done criteria (R7) and T11 both done = E10 closes (Alex's confirmation).
*(2026-12-31: the deploy met; the PR merges after T8's close — above.)*

**B46 (the refactor) moves code paths,** so B46's own epic carries the same docs-true DoD (D47). T11 makes the docs true to
behaviour and to the current paths at ~~`v0.3.0`~~ `v0.3.1`; B46 then keeps the paths true as it moves them.

**DoD:** every doc citing `market-data-service`, `core.streams` or the deploy audited against ~~`v0.3.0`~~ `v0.3.1` and made
true, the known-stale list fixed; the docs site rendering them; a short list of what changed in the PR ~~(docs-only — may go
direct to main, framework §1)~~ *(amended 2026-12-31, Alex — merged by its PR once T8 closes, above)*.
