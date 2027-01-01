# Chapter 8 — The resilience belt: pure cores, one impure shell

Part of the Tradebench Field Manual. T5's supervision layer exists because the prototype ran
long enough, unattended enough, to collect real outages — and every class in
`market-data-service/.../belt/`, and the capture feature's `GapDetector`, is a specific incident with a
name. This chapter explains the pattern they share, tours each core, then follows the
`Supervisor` shell (slice C) that composes them into a running service. Chapter 10 is its
companion read the other way round — the **failure playbook**: what breaks, what we do, what it
costs, and the rulings behind every number used here.

## The jargon

- **Pure core / impure shell** (a.k.a. *functional core, imperative shell*) — decision
  logic that only computes **values** (no I/O, no threads, no real clocks), wrapped by
  one thin component that owns all the effects.
- **Remedy / verdict / judgment** — the value a core returns: *what should be done*, not
  the doing of it.
- **Episode** — one continuous run of a problem, tracked so repeated evaluations don't
  re-punish the same incident every second.
- **Storm guard** — anything that stops a remedy firing repeatedly for one ongoing cause.
- **Backoff with jitter** — retry delays that grow exponentially and are randomised so a
  fleet of clients doesn't retry in lockstep (the *thundering herd*).

## The concept

A supervisor's logic is the hardest kind to test naively: it is *about* time, sockets,
and failure. Written conventionally — timers firing callbacks that call reconnect inside
themselves — you can only test it with real sleeps and fake sockets, so you barely test
it at all, and 3am is when you learn what it actually does.

The belt inverts that. Every decision lives in a class whose inputs are observations plus
a `long` clock reading, and whose output is a value:

```mermaid
flowchart LR
    O["observations<br><i>ticks · bars · flags · statuses</i>"]
    C{{"pure cores<br>Watchdog · Escalator · Backoff<br>Classifier · Quarantine · GapDetector"}}
    S["Supervisor — the ONE impure shell<br><i>(slice C)</i>"]
    W["the world: the IG session"]
    O --> C
    C -->|"Remedy · Judgment · Gap · boolean<br><i>values, never actions</i>"| S
    S -->|"~1s cadence, both clocks"| C
    S -->|"resubscribe · rebuild · back off · exit(1)"| W
    W -.->|new observations| O
```

Consequences: the §3.4 scenario scripts run as millisecond unit tests (the
`StalenessWatchdogTest.runTo()` harness replays whole outages as loops over seconds);
every test is deterministic; and the shell becomes so thin it is mostly a switch
statement — the only part left that *can't* be unit-tested is the part with almost no
logic in it. This echoes the platform-wide rule that business logic runs on in-memory
state with the DB downstream — here, decisions run on in-memory state with the *world*
downstream.

## Our code path — the tour

**`BeltTuning`** — every load-bearing number from playbook §8 in one record, built via
`BeltTuning.playbook()`. These are *policy constants proven against live incidents*, not
machine config (the T5 nod ruled code defaults deliberate here). The compact constructor
enforces the one cross-parameter invariant: `willRetryRebuild ≤ tryingRecoveryRebuild` —
an abandoned recovery must never be tolerated longer than an in-progress one.

**`StalenessWatchdog`** — §3.4 ported whole: *a connected socket is not a live feed*;
data freshness is truth, connection status is hearsay. Per market, two signals:

- `TICK_SILENT` — no tick for 90s. Exact and unambiguous: in-window DAX prints ~90/min.
- `BAR_SILENT_TICKS_FLOWING` — ticks arriving but no sealed bar for 210s. This is the
  **only** way to see a dead CHART subscription while PRICE lives, because bar-silence
  alone proves nothing (a quiet minute legitimately has no bar); the combination convicts.
  When both are silent, tick-silence wins (`staleSignal` checks it first) — a dead feed
  must not be misread as a dead chart.

Around the signals, seven pieces of judgment, each visible in the code:

- *Stand-down by the market's own flag*: any `DLG_FLAG` that is not dealing suppresses —
  `CLOSED`, `CALL`, `EDIT`, `SUSPEND` and the two auctions (`ig.stream.DealFlag`, the one
  definition the heal shares; E1-T15) — so weekends need no calendar and no hours config.
  `DEAL`, `DEALNOEDIT` and `CLOSINGSONLY` are dealing: prices stream under all three. A flag IG
  has never been seen to send deliberately does **not** suppress (P9): the market is judged like an
  open one, and since its snapshot only repeats the same word, the ladder climbs loudly — two
  resubscribes, then rebuilds — until the word is added to `DealFlag`. Loud and wrong beats quiet
  and wrong.
- *A snapshot is not news* (E1-T15): Lightstreamer answers every new subscription with the item's
  state — the last tick again. `Buffers` counts it as an update, never as a fresh tick, so it heals
  no episode; but it does re-teach the flag after a re-ask, which the Supervisor's `WatchdogFeed` orders by the
  update count taken at the re-ask, not by the clock.
- *The stand-down is bounded* (`standDownTeach`, 12h — D29 (1), E1-T10 #3): a closing flag is
  dated when it arrives (`onDealFlag`); a market that has read it for the whole period gets one
  teaching resubscribe per period (`STAND_DOWN_TEACHING`), its silence counted from the fresh
  subscription. A live item re-teaches its flag within a tick; a dead one is then judged like any
  open, silent market. The shell's `WatchdogFeed` forgets a market's remembered flag whenever its pair is re-asked
  for (`clearDealFlag`) and feeds a flag back only when a newer update carries it — so a server-side
  zombie cannot hide behind a weekend.
- *No verdict while the connection is down* (`onConnection`, E1-T10 #5): a retry substate, the
  handshake, a rebuild in flight — that silence is the connection's, the escalator's domain; when
  streaming resumes every stopwatch starts afresh, so the new session gets its full window and the
  watchdog never fires into a recovery — but a market's episode survives the rebuild it earned (E1-T13,
  the re-review's finding 3): its grace keeps doubling instead of restarting at base every ~450s for as
  long as the item is dead.
- *Episodes with doubling grace* (`remedyFor`): first remedy at the threshold (90s tick-silent);
  the grace then doubles **before** each wait — 120s, 240s, 480s … capped at 30min (the 60s base
  is the seed, never itself waited) — so the second resubscribe lands at T+210s and the
  escalation to `REBUILD` at T+450s (two resubscribes, then rebuild). A
  genuinely-quiet-but-open market decays to about one remedy per half hour — never a
  storm. Healing (`healIf`) is **same-signal-kind only**: flowing ticks must never reset
  a dead-CHART episode, or the failure mode this signal exists for becomes undetectable. One
  exception runs the other way: when a tick-silence episode heals, the market's CHART clock
  restarts with its ticks — no candle was owed while they were gone — so a market returning from
  a judged silence is not judged bar-silent as it returns (E1-T12 finding 1, the 2026-08-10
  dawn replay: a spurious pair resubscribe two seconds after DAX came back) — and a market leaving its stand-down starts its CHART clock at
  the opening, for the same reason (the T12 review's finding 1, ruled 2026-10-10).
- *Session-shaped verdict*: ≥2 markets stale in the same round, and at least half of the markets
  judged (a quarantined market is not judged), is never market noise — one `REBUILD`, not N
  remedies; two thin markets among five streaming are two markets' remedies, never a rebuild that
  tears down the healthy three — however far apart they crossed their thresholds (DAX stale from 90,
  NASDAQ from 390 → one session verdict at 390, pre-empting DAX's next rung and NASDAQ's surgery).
  The one-sweep rule is the *hold* (`anotherWithinASweep`, E1-T10 #33): a lone stale market whose
  neighbour is one sweep from its own threshold waits a round, so two feeds dying 584ms apart earn
  one verdict, not a stray resubscribe the sweep before it. It carries its own doubling grace
  (`lastSessionVerdict`/`sessionGraceNanos`), added after the test harness caught the
  verdict re-firing every round — and since E1-T12/T13 (ruling 4, D29 (5), amended 2026-10-11) that ladder is time-decayed, never
  data-reset: a rebuilt connection that reports streaming does not reset it, nor does any tick,
  candle or snapshot — its grace stands until the grace and a whole `sessionGraceCap` have passed
  with no verdict — so the
  verdicts space out 120s → 240 → 480 → `sessionGraceCap` (10 minutes) — the base grace is doubled
  before it first gates, so a mute session's verdicts fall at 90, 210, 450, 930, 1530, 2130 — instead of
  re-firing every 90s for the whole silence, as the 2026-08-04 scar's replay showed they did.
- *Clock-anomaly immunity*: chapter 7's discriminator; anomalous rounds re-baseline every
  stopwatch and return nothing. The contract is a **~1s evaluation cadence** — the freeze
  detector *defines* coarser jumps as anomalies, which is why the tests advance
  second-by-second.

A market's episode, as a state machine:

```mermaid
stateDiagram-v2
    [*] --> Healthy
    Healthy --> Episode: 90s tick-silent / 210s bar-silent-while-ticks-flow
    state Episode {
        [*] --> Resubscribe1: remedy fires at T+90s, next wait 120s
        Resubscribe1 --> Resubscribe2: still silent at T+210s → remedy, next wait 240s
        Resubscribe2 --> Rebuild: still silent at T+450s, resubscribes exhausted (max 2) → next wait 480s
        Rebuild --> Rebuild: grace keeps doubling, capped 30min
    }
    Episode --> Healthy: same-signal-kind data arrives (fresh budget)
    Healthy --> StoodDown: DLG_FLAG not dealing (CLOSED, CALL, EDIT, SUSPEND, auctions)
    StoodDown --> StoodDown: 12h stood down → one teaching resubscribe, flag forgotten
    StoodDown --> Healthy: flag clears, or forgotten at a re-ask
```

**`StuckSubstateEscalator`** — the 2h56m scar (§3.3): the SDK hung in
`DISCONNECTED:WILL-RETRY`, which trips no disconnect handler — it had given up without
saying so. The escalator measures **time-not-streaming** on the monotonic clock — the D27
one-streaming rule applied here (E1-T13, the re-review's finding 2, ruled 2026-10-11): the
stopwatch starts at the first status that is not streaming and runs across every non-streaming
status the connection reports — `CONNECTING`, the `STREAM-SENSING` handshake, `STALLED`, the two
retry substates — until one streams; a chattily re-fired status, or the SDK's own retry cycle
`WILL-RETRY → CONNECTING → WILL-RETRY`, cannot launder the elapsed time. It declares
`rebuildDue` past a threshold set by the retry substate most recently seen — **120s for
WILL-RETRY, 300s for TRYING-RECOVERY**, and WILL-RETRY's for a connection that never reached
one (a handshake that hangs at boot). The asymmetry is informed patience: in TRYING-RECOVERY
the server may still complete a *lossless replay*, so waiting can win back data; in WILL-RETRY
the server has abandoned recovery, so every waited second is pure loss. Before the ruling the
escalator timed the *substate*: each `CONNECTING` between retries reset it, the watchdog stands
down while not streaming, no death is latched and the budget is inert before the first rebuild —
so a stale endpoint cycling every few seconds, or a boot into a hung handshake, was watched by
nothing. A bare `DISCONNECTED` clears the stopwatch: the death latch (`RebuildLadder.latchDeath`) owns that path.

**`BackoffPolicy`** — `base·2^(attempt−1)`, jittered ±50% (injectable `DoubleSupplier`,
so tests are exact), capped at 60s — then the part IG taught us: a **5s floor on every
rebuild, including the first**, because rapid re-logins hit IG's response cache and come
back with stale tokens; being slower here is being correct. And nothing retries forever:
recovery is **budgeted** — `giveUpAfter`, 10 minutes of continuous no-streaming from an
outage's first rebuild (the 10-rebuild ceiling stays as a cap, counting rebuilds that connected (#18); rung cadence is set by the
detectors, so a full ten-rung ladder spans anywhere from 20 minutes to 3.5 hours depending
on which one drives it — which is why the budget is a clock, not a count) → the Supervisor gives up with `FEED_DEAD` and the runner exits **1** — a deliberate
stop with a written record, restarted by the launcher on its back-off, not a crash loop hammering
a broker at 3am.

**`ReconnectClassifier`** — after streaming resumes, the only operational question: *did
we lose data?* Lightstreamer's contract makes it answerable: if the outage contained a
`WILL-RETRY` sighting, the server discarded its replay buffer → **replaced**, data is
gone, a heal is owed; no sighting → **replayed**, no gap. The returned `Reconnect` value
carries `wallOutage`, `awakeOutage`, and `hostSleptDuring` (the 16-minute host suspend that
once logged as "0.4s offline"). One more note from `noteFor`: `CONNECTED:HTTP-POLLING` is
flagged — a silent WebSocket→polling downgrade degrades latency and often precedes a drop. A
torn-down connection's farewell `DISCONNECTED` never reaches the classifier at all:
`IgStreamControl`'s `GenerationGate` supersedes the connection's generation before closing it, and drops everything the dying
connection says from then on — the §3.6 hush, with no flag to set and no race to lose (D29 (4),
E1-T10 #29). The principle it guards stands: **quiet must stay meaningful** (P9's inverse — if
routine shutdowns print scare-lines, real ones stop being read). And one
static rule on the classifier: `isTerminal` (its sibling `isStreaming` now lives in `events.ConnectionStatus`,
so the belt and the heal read a status one way) — a bare `DISCONNECTED`, the client having given up
for good (playbook §3.1), never the two retry substates the escalator paces. The Supervisor rebuilds
on it at once, backoff-paced, because nothing else can: no substate will escalate it, and the
watchdog stands down on closed markets (E1-T10 #2). The `onServerError` the SDK sends after it latches
the same death — one death, one rebuild, however many callbacks announce it — and because the
latch is asked again every sweep, a refusal that recurs inside the pacing floor climbs the ladder
like any other outage instead of stalling at one rung until the budget.

**`WitnessQuarantine`** — §3.5's blast-radius rule for a key streaming several markets, built
before it did so N=1 is the degenerate case rather than a rewrite. The inference: a subscription
failing its third strike *while another market's PRICE+CHART pair is fully confirmed*
means the session is provably fine and the epic is the only differing variable →
market-shaped → `Quarantine` just it. No witness → session-shaped → `Rebuild`. The middle
case is the craft: a would-be witness still inside its 30s confirm window returns `Wait` —
the strike stands and the verdict is held, rendered by `rejudge` the moment that witness confirms
or its window lapses (E1-T10 #4) — never race a fast rejection into a whole-service rebuild.
Two held verdicts can render in one sweep (every market rejected — a config-shaped fault): the
first `Rebuild` resets every held verdict, so the loop stops at the first it cannot find rather
than treating the rest as a missing record (re-review 4 — the old `requireNonNull` there died the
sweep thread as `FEED_DEAD{fatal}` and tore down the session it had just re-logged into). And the
cores consume a verdict as they render it, so a `Rebuild` the pacing floor refuses is latched
(`RebuildLadder`'s `pendingRebuild`) and re-asked every sweep until a rebuild runs for any reason (re-review 8) —
otherwise the rejected market sat unjudged until the watchdog's 90s, and a refused unsubscribe's
kept leg stayed an orphan on the wire.
Strikes are per-session attempt counts — a pair's two legs are one strike, and a leg of a pair
already replaced is none (#8) — so a flapping error code can't reset them;
quarantine exit is the Supervisor's **back-off** (kept by `QuarantineSchedule`), never a rebuild — retried after an hour, the wait doubling with
each quarantine to a cap of a day, each retry a fresh ladder and a `MARKET_RELEASED` row (E10-T4; once restart-only, but the box has no daily restart); a refused
unsubscribe always rebuilds (it would double-deliver every update). At N=1 the structure
guarantees the last market dies loud, never quarantined into a silently idle service — and when a
market removed from the key leaves only quarantined ones, they are retried at once for the same reason.
A quarantined market is no longer watched: the watchdog forgets it until its release. Once quarantined, a market's further rejections
return `Ignored` — every market is two legs, and the pair's second rejection is already on the
queue when the verdict falls (E1-T10 #1); `IgStreamControl.resubscribe` refuses a quarantined epic
too, the second lock on the same door.

**`capture.GapDetector`** — sealed bars land on a minute grid, so coverage is checkable
*online*: per epic, a watermark of the latest bar start; a bar landing more than one
minute past it names the hole — `missing = minutesBetween − 1` (the bars at both ends
exist). Two guards, both from live behaviour: IG re-sends completed candles, so
duplicates (`compareTo ≤ 0`) return null; and a *late redelivery of an older bar* can
never regress the watermark and conjure a phantom gap. Gaps are **information, not
errors** — facts T6's heal consumes. The Sunday 17:00–17:15 outage is pinned literally:
`theLiveOutageSpecimenIsNamedExactly` asserts bars at 17:02 then 17:15 yield
`Gap(17:03, 17:14, 12)`.

## The shell: the Supervisor

Slice A is pure judgment with nowhere to run; **slice C gives it a process.** `Supervisor`
is the *one impure shell* the title promises — it owns the threads, the clock readings, the
event writes, and the calls into the real session. Everything hard to test was pushed into
the cores; what is left here is composition and timing, and it is deliberately thin. The state it
keeps sits in a handful of small classes it owns, all worked on the sweep thread: `SweepInbox`
(the hand-off queues the callback threads fill), `WatchdogFeed` (the watchdog and what it has been fed), `StreamStatusTracker`
(each connection status recorded, classified and fed on), `RebuildLadder` (the pacing, the budget,
the ceiling and the latches — a pure core of its own) and `QuarantineSchedule` (who is quarantined,
and when each is retried).

**Two threads, mirroring the pump.** A Lightstreamer connection calls back on its own
thread, and chapter 2's rule is absolute: *do only cheap work there*. So `onStatusChange` /
`onServerError` do exactly two things — read the clocks and drop an `Observation` onto
`SweepInbox`'s `ConcurrentLinkedQueue` — then return. The real work runs on a dedicated
`capture-supervisor` thread whose `run()` loop is just `sweep(); sleeper.sleep(interval)` at
a ~1s cadence. That thread owns the cores, and `WatchdogFeed`'s `watched` set and `lastFed*` maps,
*alone* — so the cores stay single-threaded and lock-free, exactly as the pump's consumer
owns its state. The queue is the one hand-off, and it is the happens-before fence: what the
callback thread wrote before `add()` is visible to the sweep thread after `poll()`
(chapter 3).

**Events and ticks do not share a queue.** This surprises people, so state it plainly.
There are *two* freshness paths, each shaped by its traffic:

- *Control observations* — status changes and server errors — are **pushed** onto the
  Supervisor's own control queue (`SweepInbox`). They are rare (a handful a day) and each one matters, so
  none may be dropped.
- *Tick and bar freshness* is **pulled**, never queued. Ticks arrive ~90/min; the watchdog
  needs not each one but *the latest arrival time*. So `Buffers` stamps a last-seen monotonic
  clock on the LS callback thread (O(1)), and `checkStaleness()` has `WatchdogFeed` read it through the `MarketFreshness` seam each
  sweep. Pushing every tick through the control queue would be pointless traffic for a value
  the watchdog overwrites ninety times a minute.

That push/pull split is the whole reason the control queue stays tiny and the sweep stays
cheap — and it is why the ticks you see flowing in chapter 4 never appear in this chapter's
queue. One more queue sits beside it, as rare and as lossless: *market changes* — a market added
to or removed from the key's streams file — pushed from the `capture-streams` thread through
`Supervisor.change` onto `SweepInbox`'s second queue and applied on the sweep thread, which owns the stream.

**The sweep.** One pass does three things, in order — after it applies any market changes
queued since the last (the removes first, freeing their subscriptions, then the adds, each a
`MARKET_REMOVED` or `MARKET_ADDED` row; an added market is subscribed on the live connection and
watched from now, the others untouched). First it drains the observation queue:
each `Status` goes to `StreamStatusTracker.applyStatus`, which feeds `ReconnectClassifier` and
`StuckSubstateEscalator` (emitting a `RECONNECT` or `TRANSPORT_DOWNGRADED` event when the classifier
returns one); each `ServerError` writes an `IG_API_ERROR`; a bare `DISCONNECTED` or a `ServerError`
latches a death on the `RebuildLadder` (E1-T10 #2); then any quarantine whose back-off is due is released (`readmitDue`), and verdicts held for a
witness are rendered. Second, the recovery budget: if the first rebuild of
this outage was `giveUpAfter` ago and streaming never resumed, give up — checked here, after
the drain (a queued resume resets it first) and before any detector, so it never depends on
how often a detector re-fires. Third, the detectors — a latched death first (asked again every sweep until the pacing lets the
rebuild run, so a refusal that recurs inside the floor still climbs the ladder), a latched verdict next,
then the escalator if a rebuild is due, then `checkStaleness()`. Every latch is cleared by
*whichever* rebuild runs, inside `rebuild()` once the pacing check passes (`RebuildLadder.answerOwed`) — any rebuild supersedes the
connection a death described and answers every verdict still waiting (re-review 7: a death latched in
the sweep that rebuilt for a held verdict used to fire a second rebuild against the new, streaming
session once the floor passed). Nothing in the pass waits on the database:
event writes go onto a bounded queue that one writer thread drains (`QueuedEventLog`, D29 (3),
E1-T10 #12) — a full queue refuses the event and the sweep counts the drop, a write Postgres refuses
is counted by the writer and dropped (`eventWriteFailures`, surfaced by the heartbeat), never
retried and never allowed to kill a thread; only a rebuild's re-login blocks, and that is the
sweep's own remedy. Observability is downstream of the decision — and every event the belt records is
also one console line, an in-place retry saying so itself, so the operator reads the story even while the
row is refused (E1-T10 #9). **Every event named here is a `ServiceEvent` written through the
`EventLog` seam into
`service_events`** — slice B (merged, PR #11) gave the belt its durable voice, so the reason
a 3am rebuild happened is a row, not a lost log line; the catalogue is D25's `EventType`, the
schema lives in `docs/design/observability-and-data-model.md`.

**Feeding the watchdog only on advance.** This is the subtle line. `MarketFreshness`
returns a *fixed* value — the last arrival — and keeps returning it until a real new tick
moves it. The watchdog's `onTick` *heals* a staleness episode. So if the sweep fed that
last-seen value every second, a market that went silent at 14:00 would be "healed" at
14:00:01, :02, :03 … forever, and a dead feed would read as eternally healthy. The guard is
one comparison, in `WatchdogFeed.remedies`:

```java
long tick = freshness.lastTickMono(epic);
if (tick != Long.MIN_VALUE && tick != lastFedTick.get(epic)) {
    watchdog.onTick(epic, tick); // only on advance — a replayed last-seen must not heal
    lastFedTick.put(epic, tick);
}
```

A *new* tick (the value changed) heals; a *frozen* last-seen (same as last sweep) is
ignored, and silence accrues as it should. The `aRealTickHealsThenRenewedSilence…` test pins
it: one real tick heals, then renewed quiet trips *exactly one* resubscribe — not zero
(healed forever), not many (re-fed each round). The same guard is why `WatchdogFeed.watch` seeds the
`lastFed*` maps with the buffers' current values: a market added back on the key, or released
from quarantine, is judged from its next arrival, never healed by its last one before it left.

The watchdog never reads a clock itself — the sweep hands it two `long`s, `monotonicNanos`
and `wallMillis`, every round. It measures staleness as *now − last-arrival* on the
**monotonic** clock (chapter 7: monotonic cannot jump when the wall clock is adjusted). It
compares the two clocks only to catch the host having slept: if wall advanced far more than
monotonic, the host was suspended, every market's "silence" is really that sleep, and the
round **re-baselines** instead of firing. That is why the tests advance in 5-second steps
(`advanceAndSweep`) — one jump over the 10s freeze threshold would itself look like a process
freeze and re-baseline, so production's second-by-second cadence has to be modelled.

**Executing the remedy.** The watchdog returns `Remedy` *values*; the shell does them. A
`RESUBSCRIBE` writes a `WATCHDOG_STALE` event for that epic (a WARN, or INFO for the scheduled
teaching resubscribe, which is housekeeping) and calls
`reask(epic)` — the market's remembered flag forgotten, its confirm window restarted, then
`stream.resubscribe(epic)` — surgical, one market's PRICE+CHART pair re-subscribed in place
via the per-market handles `MarketSubscriptions` keeps, the connection and every other market untouched (§3.5). A
`REBUILD` is the session-shaped remedy and goes through the paced `rebuild()`.

**Pacing, and giving up loud.** `rebuild()` carries the backoff discipline the core only
describes. It refuses to fire again inside the current backoff window (`RebuildLadder.isPacedOut` — so a run of sweeps
cannot become a re-login storm against IG, §3.2); otherwise the ladder bumps `consecutiveFailures`
and stamps the monotonic time (`onRebuildBegun`), and the shell writes the reason event and calls `stream.rebuild()`. Recovery
ends in one of four ways — the **time budget** (`giveUpAfter`, checked every sweep, so it
does not depend on how often a detector re-fires), the rebuild **ceiling** as a cap, or
`stream.rebuild()` reporting that the broker **rejected the configuration** (never climb a
ladder against a lockout), or the sweep itself throwing (`fatal`, through `die`). Each writes `FEED_DEAD` with a `reason`, latches, and calls
`onExhausted` — an injected `Runnable` that in `ApiKeyCapture` is `CollectorExit.onRecoveryEnded`: `exit(1)`
(`exit(78)` for `fatal_config`, which the launcher parks rather than restarts — B48): a deliberate stop with a
written record, restarted from a clean slate by the launcher on its back-off (an exit 0 is a
clean stop it never restarts). It is not a crash loop: boot retries a merely-unreachable IG under the login gate,
within the same budget, and fails loud on a rejected configuration or an exhausted budget. A
successful reconnect (a `RECONNECT` from the classifier) resets the ladder and its budget
(`RebuildLadder.onStreamingResumed`) so the next outage starts fresh. `rebuild()` also tells the
classifier the outage is open (through `StreamStatusTracker.onRebuildBegun`) — so
that reset never depends on the old connection's farewell `DISCONNECTED` beating the new
connection's `STREAMING` to the queue — and `IgStreamControl` gates each connection's
callbacks by generation (`GenerationGate`), so nothing a superseded connection says can open a phantom outage
or strike the new session.

**The seams, and why they are interfaces.** The shell touches the world through exactly two
injected ports — `StreamControl` (`rebuild()` / `resubscribe(epic)` / `quarantine(epic)` /
`release(epic)`, and `add(epic)` / `remove(epic)` for the key's markets changed in place)
and `MarketFreshness` (the pulled last-seen clocks) — plus the `onExhausted` hook and an
injected `Clock` and `Sleeper`. In production `CaptureAssembly.compose` wires `StreamControl` to
`IgStreamControl` — the one class that owns the IG session and the Lightstreamer stream,
over the `IgSessions` and `StreamTransport` seams — and `MarketFreshness` to the pump's
`Buffers`, which stamps each market's last arrival on the monotonic clock as it queues it.
The control loop has one back-edge — the stream reports status and subscription outcomes to
the Supervisor as a `StreamObserver` — and `CaptureAssembly.compose` ties it off with a single
`bind()`; `ApiKeyCapture` hands it the ports, read from the environment by `CollectorConfig`. In tests
they are fakes — and *that is the point*. Because every effect is
a seam and every core takes a `long` clock, `SupervisorTest` drives `sweep()` directly with a
`FakeClock` and asserts on recorded events and fake rebuild/resubscribe counts: more than forty whole
outages —
replayed reconnect, stuck substate, backoff-then-give-up, host-sleep, open-market silence,
two-markets-together — run as millisecond unit tests with no real sleeps and no sockets. The
same seam is the hook for the recorded-fixture replay tester (the simulator pillar): a
`MarketFreshness` fed from a *captured* session, driving the real `Supervisor` against
recorded silence.

**Landed (PR #12, merged 2026-10-04).** Connection resilience, the watchdog, witness quarantine,
the gap and `market_state_change` events, the `Main` rewiring (the belt drives the real session),
the heartbeat writing `capture_status` through `HealthProbe`, and pacer discovery are all on
`main`; the whole-slice doctrine review's findings were fixed before the merge. Chapter 10 carries
the policy and the rulings.

## The scars, in one line each

> **Scar** — **Silent while connected** · 2h56m of lost data
>
> The prototype's SDK reported a healthy connection for 2 hours 56 minutes while no data
> arrived — the socket was up, the feed was dead, and nothing noticed.
>
> **Lesson.** A connected socket is not a live feed. The watchdog trusts data freshness over
> connection status; the stuck-substate escalator forces a rebuild when a substate hangs.
>
> **Replayed.** The scar is now a fixture —
> `market-data-service/src/test/resources/replays/2026-08-04-silent-while-connected.jsonl`, six
> minutes of the real feed and the first hundred seconds of the silence, run by the scenario
> harness (chapter 10, *Where this chapter is tested*). Replaying it taught one more thing: the
> two markets died 584ms apart, straddling a sweep, so the first earned a per-market resubscribe
> one sweep before the session verdict the playbook promises — a wasted remedy, now E1-T10
> finding #33 (low).

Silent-while-connected (2h56m) → the escalator and the watchdog's worldview. The remedy
storm risk → episodes, doubling grace, the session guard. IG's login cache → the backoff
floor. "0.4s offline" → dual-duration reporting. The 17:00 Sunday outage → GapDetector's
literal test fixture. The first live weekend (2026-10-16, E1-T15) → the stand-down on every flag
that is not dealing (the Friday close read `CALL` then `EDIT`, which the old `CLOSED`/`SUSPEND` set
missed) and the snapshot that is not news (each resubscribe's repeated tick healed the episode it
answered, so the watchdog re-asked every 90.3s whenever the host was awake — 503 rows from 21:01Z Friday to 22:04Z
Saturday — and never climbed). The same weekend's
two silences while streaming were the host suspended, not the belt: no verdict across a suspension
is the design. None of these numbers are guesses; that is why they live in
`BeltTuning.playbook()` under version control rather than in anyone's memory.