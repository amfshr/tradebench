# Chapter 10 — The failure playbook: what breaks, what we do, what it costs

Part of the Tradebench Field Manual. Chapter 8 is the *tour* of the resilience belt — each pure
core, then the `Supervisor` shell that runs them — read bottom-up, class by class. This chapter
is its companion, read top-down: **a failure happens; what does the service do, how long does
it take, what is lost, who finds out, and how does it heal?** It also gathers in one place the
*policy* behind every number in `BeltTuning.playbook()` and `CaptureAssembly`, with the rulings and their
reasons, so the design can be judged as a whole rather than one constant at a time.

Where this chapter says *ruled*, the decision is recorded (the E1 plan's T5 section carries the dated nods and amendments).

## The jargon

- **Fail closed** — when in doubt, do the safe thing. The whole chapter turns on noticing that
  "safe" differs by what is at stake: for irreplaceable data it means *hold the data*; for a
  broken session it means *stop and start clean*. The two are often conflated; here they are
  kept apart on purpose.
- **Fail loud** — a failure is never silent: an event row, a heartbeat counter, a FATAL log line,
  a non-zero exit — something an alarm can key off.
- **Product plane / observability plane** — the data we are paid to keep (ticks, bars) versus
  the data about the service (events, gaps, status). Different planes, different failure rules.
- **Outage** — the span from the feed stopping to streaming resuming, as the classifier sees it.
- **Rung** — one rebuild attempt in the recovery ladder; **budget** — the clock that ends the
  ladder; **give up** — the belt's deliberate stop, as opposed to a crash.
- **Outer loop** — the launcher that restarts a key's collector process after the belt gives up
  (one collector a key; compose's restart policy brings the launcher itself back). The belt is the
  inner loop; it never retries forever.
- **Generation** — a counter identifying *which* connection a Lightstreamer callback belongs to,
  so a superseded connection's late words can be ignored.

## The failure model — one table

Every row is a real failure the service is built to meet. "Cost" is what is lost by design;
"heals" is how the record is repaired afterwards (bars are *healable* from IG's REST history by
the E1-T6 job; ticks are not — a tick missed is gone, P8 notwithstanding, because IG never
re-serves them).

| What breaks | How we notice | What we do | Cost | Who finds out | Heals |
|---|---|---|---|---|---|
| The server stops talking but the socket stays up (*silent while connected*, the 2h56m scar) | `StalenessWatchdog`: no tick for **90s** while the market's `DLG_FLAG` says open; or ticks flowing but no sealed bar for **210s** (a dead CHART leg); no verdict while the connection itself is down — that silence is the escalator's; a market reading CLOSED/SUSPEND for **12h** gets one teaching resubscribe, so a zombie cannot hide behind a weekend (D29) | per-market **resubscribe** ×2 (T+90s, then T+210s — the grace doubles before each wait: 120s, 240s), then a session **rebuild** (T+450s); ≥2 markets stale in the same round → rebuild at once, however far apart they crossed their thresholds (a lone stale market whose neighbour is one sweep from its own threshold waits that sweep, so feeds dying together earn one verdict) | ticks from the stop to the resume; a bar gap | `WATCHDOG_STALE` events (WARN; the teaching resubscribe's, `signal=STAND_DOWN_TEACHING`, at INFO); `RECONNECT{replayed=false}` on resume; `BAR_GAP` | heal backfills the bars |
| The SDK hangs in `DISCONNECTED:WILL-RETRY` (it gave up without saying so); or cycles `WILL-RETRY → CONNECTING → …` against a stale endpoint; or a handshake sits in `CONNECTING`/`STREAM-SENSING` from boot | `StuckSubstateEscalator`: **120s** not streaming (**300s** when the last retry substate seen was TRYING-RECOVERY — the server may still replay there); the stopwatch runs across every non-streaming status, so nothing the SDK calls the wait launders it (E1-T13 ruling 2) | **rebuild**, paced by backoff | as above | `STUCK_SUBSTATE_ESCALATED` | heal |
| The client gives up for good — a bare `DISCONNECTED` (the server's refusal follows it as `onServerError`) | `ReconnectClassifier.isTerminal`: exactly `DISCONNECTED`, never the two retry substates | **rebuild now**, paced by backoff, the budget starts — no substate will ever escalate this, and the watchdog stands down on closed markets | the outage | `CONNECTION_DEAD{status | code, message}` + `IG_API_ERROR{code, message}` (both set one latch: one death, one rebuild — asked again every sweep until a rebuild runs, this one or any other's) | heal |
| A normal drop and reconnect | `ReconnectClassifier` on any streaming substate | nothing — report | none if the server replayed (no WILL-RETRY seen); otherwise the outage's data | `RECONNECT{replayed, wallOutage, awakeOutage, hostSlept}` | heal when `replayed=false` |
| One market's subscription is rejected three attempts running (a pair's two legs are one strike) while another market's pair is confirmed — a verdict due while that witness is still inside its 30s confirm window waits, and is rendered the moment it confirms or the window lapses | `WitnessQuarantine` (§3.5) | **quarantine** that market — unsubscribe its pair, leave it off, and ignore its later rejections (the pair's other leg, a late one — never re-subscribed while quarantined); exit is the back-off: re-admitted after 1 h, doubling, at most daily, on a fresh ladder (E10-T4) | that market until its retry | `MARKET_QUARANTINED`, then `MARKET_RELEASED` | the retry; the heal's span ends at the release |
| The same, but no healthy witness | `WitnessQuarantine` | treat as session-shaped: **rebuild** | the outage | `SUBSCRIPTION_REJECTED` | heal |
| The host is suspended and resumes — a paused or migrated VM, a hibernated instance | wall clock jumped, monotonic did not (`hostSleepSkew` 5s) | **re-baseline**, no alarm; annotate the resume | none that we can act on | `RECONNECT{hostSlept=true}` | — |
| The WebSocket silently downgrades to HTTP polling | `noteFor(CONNECTED:HTTP-POLLING)` | report only | latency | `TRANSPORT_DOWNGRADED` | — |
| Recovery keeps failing | the **budget**: 10 min from an outage's first rebuild without streaming resuming (ceiling: ten rebuilds that connected, as a cap — a rebuild that could not connect is asked for again, paced, until the clock runs out) | **give up**: `FEED_DEAD`, orderly `exit(1)`; the launcher restarts us | the whole outage until IG returns | `FEED_DEAD{reason=budget|ceiling}`, exit code 1, `tradebench_launcher_restarts_total{key}` | heal |
| IG rejects the configuration itself (key, account, **wrong password**) | `IgFatalConfigException` — the §1.6 taxonomy's fatal families, now including `error.security.invalid-details` | **stop at once** — never climb a ladder against a lockout; at boot, fail before retrying | everything until a human fixes config | `FEED_DEAD{reason=fatal_config}` or a FATAL boot line, exit 78 — the launcher parks the key (B48): never retried until its key file or streams change, or a day passes | human |
| IG unreachable at boot (we restarted into an outage) | login fails with a retryable error | **retry every 30s under the login gate, for the same 10-min budget**, then exit 1; any other exception at boot fails loud at once (exit 1 with its trace) | the outage | "boot attempt N" lines, then FATAL | heal |
| IG enforces a smaller REST budget than it publishes (demo keys: 10/min, not 30) | `GET /operations/application` after login | start at 10/min, then apply min(`allowanceAccountOverall`, `allowanceApplicationOverall`) minus 5 headroom (≥1); an unlisted key or a failed read keeps the start | nothing — the pacer paces every REST caller | `PACER_DISCOVERED{account, application, published, used, headroom}`, or an `IG_API_ERROR` naming the read plus a "keeping the conservative start" line | — |
| Postgres blips while we write an **event/gap/status** row | `PersistenceException` from the event log, the gap store or the status store (`PostgresEventLog`, `PostgresGapStore`, `PostgresStatusStore`) | **count and continue** — the belt and the pump never die for a breadcrumb | the breadcrumbs written during the blip | `obsFailures=` / `eventWriteFailures=` / `statusFailures=` in the heartbeat | coverage truth is recomputed from `bars_1m` — except the rows that are coverage truth themselves (a market added, removed, quarantined or released): the event writer holds and retries those until they land (B34) |
| Postgres blips while we write a **tick or bar** | a `PersistenceException` the taxonomy calls **retryable** (SQLSTATE 08 / 57 / 53 / 40, or the pool's timeout) | **hold**: bars stay queued, the store keeps its tick batch; back off 5s → 60s; `recover()` re-acquires a pooled connection and re-binds the held ticks; resume. No time budget — the queues bound the hold (ticks shed-oldest at 100 000, one queue for every market of the key — ≈ 18 h of DAX alone, less beside busier markets; bars unbounded) and the moment shedding starts is announced | nothing while the hold is lossless; ticks once the queue sheds | `sinkFailures=` in the heartbeat, the log's narration, `SINK_FAILURE{cause, outageMs, attempts, ticksShed, queuedAtRecovery}` once the episode is proven over — the recovery landing the held batch, or the first write after it; the dead-man alarm (stale `capture_status`) fires meanwhile, correctly | — (nothing to heal while lossless) |
| Postgres rejects a tick/bar write for a reason that is **not weather** (integrity, schema, authorisation, data, an unknown or missing state) | `PersistenceException.retryable() == false` | **stop at once**: the pump dies, a best-effort `DB_ERROR{cause, queued}` is written, `onDeath` logs the cause, `exit(1)` now — not a heartbeat later | whatever was held | `DB_ERROR` + a FATAL line with the cause, exit 1 | human |
| The pump or the supervisor thread dies for any other reason | at once: the pump's `onDeath`, the sweep's own catch (`FEED_DEAD{reason=fatal}`); the heartbeat's `Workers.check` is the backstop (`ApiKeyCapture.backstop`) | exit 1 | until restart | FATAL line | heal |
| The event writer, the streams watcher or the daily jobs die (D44) | the heartbeat's `Workers.check` (`JobsRunner.died()`) | capture runs on — a restart would lose ticks the heal cannot refill | service events (queued, then dropped and counted); edits to the streams file, unapplied; the day's heal and archive, until a restart | an ERROR line every heartbeat | human: restart when markets allow |
| A key's collector process exits — a give-up, a dead pump or sweep, a crash | the launcher sees its child's exit, each second's turn | **restart that key alone** after 5s, doubling to 5 min, never giving up; the ladder starts afresh once a child has run 10 min; the other keys stream on. An exit 0 is a clean stop, not restarted; 78 parks the key (above) | that key's outage, from the exit to the new process streaming | an ERROR `launcher: <key> exited 1 — restarted in …` line, `tradebench_launcher_restarts_total{key}`, `tradebench_launcher_children{key,state}`; the dead-man ping stays quiet for 5 min after any crash, so a crash loop is heard | heal |
| A key's env file is missing or unreadable | the launcher, starting the key | refuse that key, said once; the other keys run; the next look starts it once the file is right | that key's capture | an ERROR `launcher: <key> has no env file …` line, `state="refused"`; no dead-man ping while a key is not running | human |
| The streams file is invalid, or a stream's markets changed without its `version` raised | each 30s look — the key's own (`StreamReconciler`) and the launcher's | **refuse the edit**: the running markets and the running keys are kept | nothing — the edit waits | an ERROR `streams: … — refused` line once per distinct refusal, a `streams_refused` event | — |
| The launcher itself exits | compose's `restart: unless-stopped` | the container restarts; every child, tied to the launcher's pid, exits loud at once (`the launcher is gone`), so no orphan holds a key's connection or its lock | every key's outage, until the new launcher's children stream | the FATAL lines, the container's restart count | heal |

## The principles — eight rules and the reason for each

1. **Decisions run on in-memory state; the database is downstream, never upstream.** No remedy
   waits on a query, so a database problem can never stall a recovery decision.
2. **Fail closed means *hold the data* for the product plane and *stop clean* for a session.**
   Bars are removed from their queue only after the write returns (ack-after-apply); a broken
   session is torn down and rebuilt, never patched. These are different reflexes and the
   chapter never lets one masquerade as the other.
3. **Observability is best-effort, counted, never fatal.** A failing event, gap or status write
   is counted and surfaced by the heartbeat; it is never allowed to kill the thread that
   decides. The alternative — a healthy capture process exiting because an audit row could not
   be written — inverts the priorities, and was exactly the hole the step-6 review found.
4. **Decide; don't wait to be told.** When the Supervisor *causes* a state change (tearing a
   connection down), it records that itself, synchronously, on its own thread. It never relies
   on the superseded connection reporting its own death — that report may be late, or never
   come. (The generation gate makes the stale report impossible; `rebuilding()` supplies the
   fact we already know.)
5. **Everything is bounded by a clock, not a count.** Rebuild attempts have cadences set by
   detectors that vary tenfold between failure modes, so "ten attempts" meant anything from
   twenty minutes to half a day. The budget is a clock: ten minutes from the first rebuild.
   Boot retry has the same budget. The error taxonomy's own rule — *callers must never loop on
   RETRYABLE unbounded* — holds at both ends.
6. **Restart is cheap; use it.** A JVM restart during an IG outage costs nothing (the feed is
   already dead; the pump drains to the sink on shutdown) and is the only cure for the rare
   wedged-process case. So the belt errs *short* and hands over to the outer loop. `exit(1)`
   rather than `0` because the mission failed, and because the launcher reads 0 as a clean stop
   it does not restart; 1 is a crash, restarted on the launcher's back-off.
7. **Cheap work only on the socket's thread.** Lightstreamer callbacks stamp a clock and enqueue;
   everything else runs on the pump or the supervisor thread. Backpressure never reaches the
   socket (chapter 2, chapter 3).
8. **One process per key.** The isolation boundary for multi-key capture is the process — the
   launcher runs one collector a key: a dead feed, a give-up or a config error in one key can
   never touch another, because the remedy of last resort is `System.exit`.

## The clocks, and how they interact

```mermaid
flowchart TD
    A["the feed stops<br><i>ticks/bars silent, or status WILL-RETRY</i>"] --> B["detectors<br>tick-silent 90s · bar-silent 210s<br>WILL-RETRY 120s · TRYING-RECOVERY 300s"]
    B --> C["per-market remedies<br>resubscribe ×2, grace 60s → 120s"]
    C --> D["session rebuild<br>paced: 5s floor → 60s cap, jitter ±50%"]
    D -->|"streaming resumes"| R["RECONNECT · ladder and budget reset"]
    D -->|"still dead"| E["recovery budget<br>10 min from the first rebuild<br><i>ceiling 10 rebuilds as a cap · fatal config: at once</i>"]
    E --> F["FEED_DEAD{reason} · orderly exit(1)"]
    F --> G["the launcher restarts the key's collector<br><i>after 5s, doubling to 5 min · the other keys untouched</i>"]
    G --> H["boot: login under the gate, retry every 30s<br>within the same 10-min budget · fatal config fails at once"]
    H -->|"IG back"| I["connect · subscribe · capture resumes"]
    H -->|"still unreachable"| F
    I --> J["E1-T6 heals the bar gap · ticks in the window are gone"]
```

Every number, where it lives, and what it means:

| Number | Where | Meaning |
|---|---|---|
| 90s / 210s | `BeltTuning.tickSilent` / `barSilentWhileTicksFlow` | a quiet-but-open market is dead / a dead CHART leg while PRICE lives |
| 120s / 300s | `willRetryRebuild` / `tryingRecoveryRebuild` | how long a connection may sit not streaming — less when the last retry substate seen says the server has given up (or none was seen), more when it may still replay |
| 60s → 30 min | `watchdogGraceBase` / `watchdogGraceCap`, `watchdogMaxResubscribes` 2 | per-market remedy episodes: doubling grace so a genuinely quiet market decays to one remedy per half hour |
| 10 min | `sessionGraceCap` | the session ladder's own cap: a session that answers "streaming" and sends nothing earns one login per cap at the limit, and a recovery that needs a rebuild is caught within it (E1-T12 ruling 4, D29 (5)) |
| 5s floor, 1s·2ⁿ, 60s cap | `rebuildFloor` / `backoffBase` / `backoffCap` | rebuild pacing — the floor is IG's login cache lesson (§3.2); the cap keeps the ladder responsive |
| **10 min** | `giveUpAfter` | the recovery budget — the number an operator can actually reason about |
| 10 | `maxConsecutiveFailures` | belt-and-braces cap behind the budget — rebuilds that connected, never failed attempts |
| 3 / 30s | `subscriptionStrikes` / `subscribeConfirmWindow` | the witness rule's strikes and confirm window (§3.5) |
| 1 h → 24 h | `readmitAfter` / `readmitCap` | a quarantined market's retry: the first after an hour, doubling each time it is quarantined again, at most a day |
| 12h | `standDownTeach` | the stand-down's bound: one teaching resubscribe per period (D29 (1)) |
| 5s / 10s | `hostSleepSkew` / `processFreezeJump` | the clock-divergence discriminators (chapter 7) |
| 1s | `CaptureAssembly.SWEEP_INTERVAL` | the supervisor's cadence — the detectors assume it |
| 30s / 10 min | `CaptureAssembly.BOOT_RETRY` / the same `giveUpAfter` | boot retry spacing and budget |
| 60s | `CaptureAssembly.HEARTBEAT` | the `capture_status` cadence, and the backstop for a dead supervisor thread (a dead pump is reported by `onDeath` at once); a Postgres outage adds at most the pool's 5s timeout per heartbeat — every market's row on one pooled connection (E1-T10 #22) — plus the lock's re-verify, whose liveness check and raw re-connect are each bounded by the same 5s (`connectTimeout`, E1-T13) |
| 5s floor → 60s cap | the belt's `BackoffPolicy`, via the pump's `SinkHold` | the sink's retry pacing during a hold — the floor also clears HikariCP's 500ms alive-bypass window, so the second attempt gets a validated connection |
| 5s | `Database.CONNECTION_TIMEOUT` | how long a Tier-2 write or a sink recovery waits for a pooled connection while Postgres is down — the heartbeat's worst case per publish, one connection for every market's row (E1-T10 #22) |
| 250ms | `SinkHold.HOLD_SLICE` | how quickly a hold notices `stop()` |
| 61s | `LoginRateGate.MIN_INTERVAL` | spacing between logins — IG caches login responses, so faster re-logins get stale tokens |
| 10/min → published − 5 | `RequestPacer.CONSERVATIVE_START` → `PacerDiscovery.HEADROOM` | the REST budget: a conservative start, then the tighter of the account's and the key's real allowance (never the published constant — demo enforces 10/min) minus headroom for T6's heal, which spends the same key |
| 30s | `StreamPoller.INTERVAL` | how often a key's collector, and the launcher, read the streams file |
| 20 | `StreamCatalog.MARKETS_A_KEY` | markets a key may stream — IG's 40 subscriptions a connection, two a market |
| 5s → 5 min, 10 min | `KeyChild.BACKOFF_BASE` / `BACKOFF_CAP` / `HEALTHY` | the outer loop's cadence: a crashed key's collector restarted after 5s, doubling, capped, never giving up; the ladder starts afresh once a child has run 10 min |
| 24 h | `KeyChild.PARKED_RETRY` | a parked key (exit 78) tried again — at once instead if its key file or its streams change |
| 25s | `Launcher.GRACE` | how long a stopping child has to drain and close before it is killed — inside compose's 30s stop grace |
| 5 min | `Launcher.PING_QUIET` | the dead-man ping held after any crash, so one crash passes and a crash loop is heard |

**A worked timeline — the server goes silent at T+0, one market open, IG down for twenty
minutes.** T+90s the watchdog fires: `WATCHDOG_STALE`, resubscribe DAX; the market's grace
doubles to 120s. T+210s still silent: second resubscribe; grace 240s. T+450s resubscribes
exhausted: **rebuild #1** — `rebuilding()` opens the outage and the `RebuildLadder` starts the budget clock; the old
connection is torn down (its generation retired), the session is validated-or-renewed, a new
connection is opened. IG is down, so the new client reports `DISCONNECTED:WILL-RETRY`; T+570s
the escalator forces **rebuild #2**, and so on at roughly two-minute rungs, each paced by
backoff. At **T+1050s** — ten minutes after rebuild #1 — the budget expires:
`FEED_DEAD{reason=budget}`, orderly `exit(1)`. The launcher restarts the key's collector 5s
later; boot logs in under the gate, fails, retries every 30s. When IG returns at T+20min the boot succeeds,
capture resumes, and E1-T6 later heals the bar gap from T+0. Twenty minutes of ticks are gone;
every bar comes back.

**The same outage, five seconds long.** T+5s ticks resume; nothing fired. Had the drop shown
as a status change, the classifier reports one `RECONNECT{replayed=true}` — the server
replayed, no gap, nothing owed.

## Threads and hand-offs

Six threads touch the belt, in each key's collector process. Knowing which owns what is most of
what there is to know.

| Thread | Owns | Allowed to do |
|---|---|---|
| Lightstreamer callback threads | nothing of ours | stamp a clock, enqueue — and that is all |
| `capture-supervisor` (the sweep) | the cores and the Supervisor's parts (`WatchdogFeed` and its watched markets, `RebuildLadder`, `StreamStatusTracker`, `QuarantineSchedule`), `IgStreamControl`'s handles (`MarketSubscriptions`) | everything decided and executed |
| `capture-pump` | the sink, the gap detector | write market data; derive gaps and state events; hold and retry through a sink outage (`SinkHold`, E1-T9) |
| `capture-streams` (the streams watcher) | the key's markets as last read | read the streams file every 30s and queue the difference — markets removed, then added — for the sweep to apply; a refused edit changes nothing |
| `capture-events` (the Tier-2 writer) | the event queue | hand the sweep's queued service events to Postgres, off the sweep thread (D29 (3)); a refused write is counted and dropped, never blocking a sweep — a coverage-truth row (a market added, removed, quarantined or released) held and retried each turn until it lands (B34) |
| main (heartbeat) | the health probe | watch the sweep and the pump live; exit 1 if one dies; publish `capture_status` through the shared pool — a Postgres outage holds it at most 5s per heartbeat, every market's row on one pooled connection (`Database.CONNECTION_TIMEOUT`, E1-T10 #22); a dead pump is reported by `onDeath` at once, so this check is the backstop |

Three fences make the hand-offs safe. **Queue** — what a callback wrote before `add()` is visible
to the sweep after `poll()` (`SweepInbox`); the pump has the same contract with `Buffers`. **`Thread.start()`**
— everything `start()` and `watch()` wrote before the supervisor thread was started is visible
to it, so boot needs no locks. **`join()`** — on shutdown the hook stops the sweep thread and
*waits for it* — up to five seconds — before closing the stream, exactly as it stops, joins and
only then closes the pump's sink; closing underneath a thread that is mid-rebuild would be two
threads in one `HashMap` (the step-6 review's F3). Past the five seconds it closes anyway: the
interrupt has broken the login gate and the HTTP waits by then, so the bound is a backstop, not a
race. The hook is registered before boot, so a SIGTERM during a slow start still closes the
stream and the sink (E1-T10 #24). The event writer is stopped last and its queue drained by the
hook, so the sweep's last words land.

**The one race that no fence covers — and the gate that closes it.** A rebuild tears one
Lightstreamer client down and starts another. Each is an independent state machine on its own
threads, and their callbacks are *notifications*, dispatched later: `disconnect()` returns at
once and the `DISCONNECTED` arrives whenever that client's teardown completes. Nothing orders
the old client's farewell against the new client's greeting — and the old client is the one
holding a *zombie* socket, the slowest to tear down, exactly when a healthy new connection comes
up fastest.

```mermaid
sequenceDiagram
    participant S as capture-supervisor
    participant O as old LS client (gen g)
    participant N as new LS client (gen g+1)
    participant Q as SweepInbox
    S->>S: rebuilding() — outage open, resume will be a replacement
    S->>O: generation g → g+1, then disconnect()
    S->>N: connect(), subscribe
    N-->>Q: CONNECTED:WS-STREAMING  (gen g+1 — forwarded)
    O-->>Q: DISCONNECTED  (gen g — dropped at the gate)
    Note over Q: the resume closes the outage the rebuild opened → RECONNECT, ladder reset
```

Without the gate, `[STREAMING(new), DISCONNECTED(old)]` meant: no outage open when the resume
arrived → no `RECONNECT` → the budget kept running → a *healthy* feed exited ten minutes later;
then the late farewell opened a phantom outage nothing would close; and a torn-down leg's
`onSubscriptionError` could strike a healthy market in the new session. Two mechanisms, each
necessary: the **generation gate** (`GenerationGate`) drops anything a superseded connection says (no phantoms,
whatever the order), and **`rebuilding()`** supplies the fact the Supervisor already knows (the
outage is open; the resume is a replacement), so the reset is driven by our decision, not by a
report from the thing we just killed.

## When the database fails

Three kinds of write, three answers — decided by *what the write protects*:

| Tier | Writes | Policy | Why |
|---|---|---|---|
| 1 — the product | ticks, bars (`PostgresStore`, pump thread, one pooled connection kept for the store's life — swapped by `recover()` after a blip) | **fail closed, by holding**: a retryable failure keeps bars queued and the tick batch held, backs off 5s → 60s, recovers the connection, resumes — no time budget; anything not known-transient stops the pump and the process exits 1 at once | irreplaceable data must never be silently dropped — and a restart would drop exactly what the hold protects; a broken sink must never be written into, so only a *recovered* one is |
| 2 — observability | the Supervisor's events (queued; one writer thread hands them on — D29 (3)); the pump's `BAR_GAP` / `MARKET_STATE_CHANGE` / `SINK_FAILURE` / `DB_ERROR` and the pacer's one event, written in place on their own threads by design (the pump may wait up to the pool's 5s on one — bounded, and the bar is acked before `detectGap` runs); gaps; status (`PostgresEventLog`, `PostgresGapStore`, `PostgresStatusStore` — a pooled connection per write) | **best-effort, counted, continue** | breadcrumbs; the store self-heals on the next write; coverage truth is recomputed from `bars_1m`, but for the rows that are it, which the writer holds and retries (B34) |
| 3 — decisions | none | never touch the DB | principle 1 |

**The Tier-1 ruling (2026-10-04, E1-T9).** Stop-and-restart was *a* fail-closed answer but a
crude one: a five-second Postgres blip cost a minute or two of ticks we were holding perfectly
well in memory. The landed answer is **hold and retry**, and it has **no time budget** —
deliberately. The data is already safe while we hold: bars stay queued (ack-after-apply) and
`PostgresStore` keeps its own copy of the pending tick batch, added before anything about a write
can fail and acknowledged only once `executeBatch` returns, so a connection that dies mid-batch
loses nothing; `recover()` re-acquires a pooled connection, re-prepares, re-binds the held ticks and
executes the batch — recovered means a write landed (E1-T10 #6) — and only then discards the dead
objects; a recovery that fails changes nothing. Until `recover()`
runs, the store **refuses** every write and flush: the driver drops its batch on a failed
`executeBatch`, so a retry on the same statement would send nothing and acknowledge everything (the
ticket's review found exactly that path in the shutdown tail drain). A restart would
gain nothing against a database outage and would lose everything held, the opposite of P8; the
belt's `exit(1)` is about the JVM or the stream possibly being the fault, and a retry loop that
fails only on the database proves the JVM is fine. What bounds the hold is the queues: bars are
unbounded (and tiny — one a minute per market), ticks shed-oldest at 100 000 (about eighteen
hours of DAX alone — one queue holds every market of the key, so less beside busier ones), and the moment shedding starts the pump says so (`the hold is now lossy`). What
makes it loud: `sinkFailures=` on the heartbeat line, the log's narration, one
`SINK_FAILURE{cause, outageMs, attempts, ticksShed, queuedAtRecovery}` dated from the first failure and
written once the database is back (nothing is attempted while it is down — it would fail and count
as noise), and the dead-man alarm — `capture_status` goes stale too — firing in the console
meanwhile, correctly. What counts as a blip is the **taxonomy** on
`PersistenceException.retryable()`: known-transient only — SQLSTATE classes 08 (connection), 57
(operator intervention: a shutdown, a crash), 53 (insufficient resources), 40 (transaction
rollback), plus the pool's own connection timeout; the first state in the cause chain decides.
One consequence to know: through the pool, a rotated password surfaces as the pool's timeout wrapping
`28P01`, so a bad password at recovery **holds forever, loudly** rather than exiting — the pool
timeout is retryable whatever it wraps, and holding loses nothing where an exit would lose everything
held (P8); the dead-man alarm says so meanwhile.
Everything else — 23 integrity, 42 syntax, 28 authorisation, 22 data, an unknown or missing
state — is terminal: the pump dies, `onDeath` logs the cause and exits 1 *now*, not a heartbeat
later (never on a deliberate stop, where an exit from inside the shutdown hook would deadlock).
The retry pacing is the belt's own `BackoffPolicy` — 5s floor, doubling, 60s cap — and the floor
earns its keep twice: it spaces reconnects, and it clears HikariCP's 500ms alive-bypass window,
inside which the pool hands a just-returned dead connection out unvalidated (the Testcontainers
tests had to evict the pool by hand to see what backoff gives production for free). The shared
pool's `connectionTimeout` is **5s** (`Database.CONNECTION_TIMEOUT`): a Tier-2 write or a sink
recovery waits at most that long while Postgres is down, so the heartbeat's worst case is 5s per
publish — one batch for every market's row (E1-T10 #22) — and `recover()` fails fast into the backoff instead of hanging. All six choices were ruled
on 2026-10-04 and are logged as **D28**. **Proven in anger on 2026-10-05:** a 152-second
`docker stop` of the dev Postgres mid-capture — the failure fired on the idle flush, seven retries at
5 / 5 / 5 / 11 / 13 / 43 / 39 s, `sink recovered after 152s and 7 attempt(s); 303 queued writes to
drain`, every minute's bars and ticks present afterwards, one `sink_failure` row, no `bar_gaps` row.
The drill routine, the log and the verification queries live in the E1 plan (T9 §).

**The lock across a held outage (2026-10-11, E1-T13 — the re-review's finding 1).** The
single-instance advisory lock (foundations ch. 06) is session-scoped and rides its own dedicated
connection; a Postgres restart ends every session, and an idle connection learns nothing until it
is next asked. Pre-belt that could not matter — the database failure killed the pump and the
restart re-ran `acquire`. Now the sink holds through exactly that restart, so the process would
have streamed on for the rest of its life holding no lock, and a second launch would have been
let in (P9's fail-open). So the heartbeat re-verifies it — `SingleInstanceLock.verify()`, through
`ApiKeyCapture.verifyLock`, every 60s beside the status rows: a live session still holds its lock (nothing but session end releases
one), a dead session is replaced by a fresh one that takes the lock again (`advisory lock
re-acquired on a fresh session`), a refusal — another instance took it while ours was gone — is a
`FATAL` and `exit(1)`: whoever holds the lock runs, and the newcomer does; and while the database is
unreachable the lock is *unverifiable*, reported every heartbeat and asked again — never an exit,
which would drop what the sink is holding, and nobody else can take the lock from a database that is
down either. The exposure that remains is one heartbeat: a second launch in the minute after the
database returns streams beside us until our next check finds the lock taken and we leave.

## Giving up, loudly

Recovery ends in exactly four ways, and `FEED_DEAD.detail.reason` names which: **`budget`**
(ten minutes without streaming since the outage's first rebuild), **`ceiling`** (ten rebuilds,
the cap), **`fatal_config`** (IG rejected the configuration mid-ladder — stop now, never hammer
a lockout), and **`fatal`** (the sweep itself threw; its `cause` is in the detail). Give-up latches:
one event, sweeping stops, `onExhausted` runs once — in the collector, `CollectorExit`'s
`FATAL: recovery exhausted — the feed is dead` line and `System.exit(1)` from its own `capture-exit`
thread, or `78` for `fatal_config`, which the launcher parks.

What the operator sees, in order: `WATCHDOG_STALE` / `STUCK_SUBSTATE_ESCALATED` /
`CONNECTION_DEAD` / `SUBSCRIPTION_REJECTED` reason events as rebuilds happen; `RECONNECT` with `replayed` saying
whether a heal is owed; `FEED_DEAD{reason}`; the exit code; the heartbeat line's counters
(`dropped`, `malformed`, `sinkFailures`, `obsFailures`, `eventsQueued`, `eventWriteFailures`, `statusFailures`) every minute until then. Two alarms
are distinct and must stay so (the probe writes them — step 4; reading them is E9's): **box down** — `capture_status.updated_at_utc`
stale, nothing is running; **feed dead** — the process is up and heartbeating but
`last_tick_at_utc` is stale **while `market_state` says the market is open** (a `CLOSED` market is
quiet by the watchdog's own rule — never alarm on it), or `stream_state` is not
`connected_streaming`, or `FEED_DEAD` was written. `stream_state = window_closed` is not produced
until R4's stream windows exist. A restarting job keeps the first fresh while
the second fires; conflating them would hide an outage behind a healthy-looking heartbeat.

The **outer loop** is the launcher (`launcher.Launcher`): any exit but 0 or 78 is a crash, and
the key's collector is restarted after 5s, doubling to 5 minutes, never giving up — the ladder
starts afresh once a child has run ten minutes; the launcher itself is brought back by compose's
`restart: unless-stopped`. With the belt's boot budget, a restart into an ongoing outage costs
one paced login every 30s for ten minutes, then another exit — a slow, visible loop that
respects IG's login cache. Only a configuration IG rejected (exit 78) parks the key: a rejected
login retried risks the key, so it is started again only when its key file or its streams
change, or once a day.

## Many keys: why the process is the isolation boundary

The belt is entirely per-instance state — nothing static, nothing shared — so one `Supervisor`
+ `IgStreamControl` + `Buffers` + `Pump` per connection is the natural unit, and several keys
(your live key, your demo key, a brother's own key) are independent sessions with their own
rate budgets. But the remedies of last resort are `System.exit`, so keys must be **processes**,
never threads in one JVM: a give-up in one must not take the others down. So the container runs
a launcher (`app.LauncherMain`), and the launcher runs one collector process (`app.Main`) a key
the streams file names: each its own instance `<box>-<key>`, its own single-instance lock (taken
per key, `SingleInstanceLock`), its own key's env file and nothing of another's, its user and
markets from the streams. A key's markets change in place inside its process; a key added,
removed, or given another owner or environment is the launcher's start, stop or restart of that
key alone.

## The rulings behind it

The cross-cutting ones — the DB-write tiers, exhaustion as a time budget with `exit(1)`, the one
streaming rule — are logged as **D27** (`docs/decisions.md`); the dated lines below are the
in-ticket record.

- **2026-09-28 (E1 plan nod):** witness quarantine built now; exhaustion = clean exit(0) with the
  container restart policy as the outer loop; all §8 timings in one `Tuning` record (now `BeltTuning`).
- **2026-10-03 — slice C step 3:** observability writes in the pump are best-effort-but-loud;
  the sink stays fail-closed.
- **2026-10-03 — step 6:** the Supervisor ↔ `StreamControl` cycle is tied off by one `bind()`
  at the composition root; remedies are total (never throw); the Supervisor runs in both sink
  modes; sweep cadence 1s.
- **2026-10-03 — exhaustion re-ruled:** a **time budget** (10 min) rather than a count; **`exit(1)`**
  rather than 0; boot retries retryable errors under the gate within the same budget and fails
  loud on a rejected configuration; a rejected configuration mid-ladder stops recovery at once;
  `error.security.invalid-details` classified fatal.
- **2026-10-03 — step-6 review:** the belt's own event writes made best-effort (F1); boot bounded
  (F2); shutdown joins the sweep thread before closing (F3); the generation gate and
  `rebuilding()` (F5).
- **2026-10-03 — step 4:** the heartbeat publishes `capture_status` through `HealthProbe` (per-market
  telemetry from `Buffers`, stream state and reconnects from the Supervisor's `BeltView`);
  `last_bar_at_utc` is the bar's start; dropped ticks are charged to the shed tick's market;
  `db_pending` is bars + ticks queued; every market's row goes in one batch on one connection, and a
  failing publish is counted once, never thrown (E1-T10 #22). **Ruled the same
  day:** the view and `ReconnectClassifier` share one rule — any `CONNECTED:*` substate except the
  `STREAM-SENSING` handshake is streaming, so a resume onto a polling fallback ends the outage and
  resets the ladder (the degradation itself is `TRANSPORT_DOWNGRADED`); the two voices cannot
  disagree about what "resumed" means.
- **2026-10-03 — step 5:** the REST pacer starts at 10/min and is set after login from
  `GET /operations/application`: min(`allowanceAccountOverall`, `allowanceApplicationOverall`) − 5
  headroom, at least 1 — the account figure is shared by every key on the account (a demo and a
  live key both draw on it), so whichever is tighter is the one IG enforces first (ruled
  2026-10-03, Alex) — recorded as `PACER_DISCOVERED{account, application, published, used,
  headroom}`; an unlisted key or a failed read keeps the start
  and says so — an `IG_API_ERROR` and a log line (never a stand-in from another key); an entry
  without a usable figure is refused at the boundary, never laundered into a 1/min budget.
- **2026-10-04 — E1-T9:** Tier 1 refined to hold-and-retry with **no time budget** (the queues
  bound it; shedding is announced); the blip taxonomy on `PersistenceException.retryable()`
  (SQLSTATE 08 / 57 / 53 / 40 + the pool timeout retry; all else terminal, at once); the belt's
  `BackoffPolicy` reused for the sink; one `SINK_FAILURE` on recovery; `onDeath` → immediate
  `exit(1)` (never on a stop); the pool's `connectionTimeout` 5s. Logged as **D28**.
- **Once pending, since built:** the outer loop and multi-key capture — the launcher, one
  collector process a key (above).

## Where this chapter is tested

The table above is executable. The belt's scenario harness (E1-T11) lives in
`market-data-service/src/test/java/dev/amfshr/tradebench/marketdata/scenario/`: `ScenarioRunner`
drives the production composition — `CaptureAssembly`, the same wiring `ApiKeyCapture` boots — through a
scripted timeline with no threads and no real waiting. Time is a fake clock's and passes only when
the pump sleeps; each time it moves, the events now due go onto a fake wire, then every sweep that
fell due runs, then every heartbeat — chapter 2's callback-thread / sweep-thread hand-off, in one
deterministic order. A scenario asserts on **five observables** and nothing else: the remedies
issued on the wire (connect, disconnect, subscribe, unsubscribe — with their offsets), the events
recorded, the sink writes landed, the heartbeat's rows, and how the run ended. The expected numbers
are this chapter's, each derived in a comment beside its assertion, so policy drift is a failing
test.

`BeltScenariosTest` holds two kinds of scenario. Policy scenarios are written in a small Java DSL
(`Scenario.named(…).markets(…).at(offset, events…)`) with every answer IG gives scripted. Replays
are captured outages loaded from JSONL (`Replays.load`; the format and the two exporters — the
prototype's `igtrader` tables and our own `ticks`/`bars_1m` — in
`market-data-service/src/test/resources/replays/`). The 2026-08-04 scar is the first replay, and
the heartbeat reading `CONNECTED_STREAMING` through the first minute of its silence is the scar,
asserted. A scenario for a promise the code does not yet keep is written to this chapter and
marked `@Disabled`, its reason saying what it exposes; its fix enables it as the exposing test.

**The replay library (E1-T12).** Captured windows live beside the scar in
`market-data-service/src/test/resources/replays/` (the README's table says what each is): the scar
extended to the ceiling, two dawn silences of DAX while NASDAQ ticks, a busy ten minutes — and,
from Tradebench's own capture, a Friday close and two silences of a suspended host. Each header
carries two curator sections — `recorded`, what the source recorded and the expectations may anchor on,
and `modelled`, what the harness supplies because the source did not record it (the prototype stored no
Lightstreamer statuses, so its replays are greeted by our own healthy-server answers, named as ours).
The rule (the T12 nod, 2026-10-10): replay what was recorded; model what was not and label it; never
pass a reconstructed connection sequence off as IG's. A new outage becomes a fixture with
`scripts/export-replay.sh` (one command, database → JSONL, both schemas); since E1-T12 the belt records
every raw status transition as a `connection_status` event, so an outage Tradebench itself lives through
replays with its real sequence — every transition *that reaches the Supervisor*: a superseded connection's
farewell is gated out (D29 (4)), so our own record of a rebuild shows the reason row and the new connection's
statuses with no `DISCONNECTED` for the torn-down one, and a replay cut from our rows models the teardown. **Acceptance mode** runs the same replays through the real `Pump`,
`PostgresStore`, `PostgresEventLog`, `PostgresGapStore` and `PostgresStatusStore` (`PostgresStores`) into a Testcontainers Postgres and reads the rows back
as the observables (`ReplayAcceptanceTest`, tag `acceptance`): `./gradlew
:market-data-service:replayAcceptance`, nightly and on demand in the `replay-acceptance` workflow, out of
the default `test` run. Red there is a finding about the belt against real life — the first run found
two (T12 §).

## The scars this chapter answers

Silent-while-connected (2h56m) → the watchdog's worldview and the escalator. The remedy storm →
episodes, grace, pacing. IG's login cache → the backoff floor and the login gate. "0.4s offline"
→ dual-duration reporting and host-sleep immunity. A review's eye → the belt dying for a
breadcrumb, an unbounded login loop, a shutdown that didn't wait, a farewell that could arrive
after the greeting. A five-second blip that cost minutes → the sink that holds. None of these are hypothetical; that is why the numbers live in code under
version control and the reasons live here.
