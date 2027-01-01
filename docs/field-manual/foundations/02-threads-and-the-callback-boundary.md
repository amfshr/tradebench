# Chapter 2 — Threads and the callback boundary

Why one rule — *cheap work only on transport callbacks* — shapes the whole service.

## The jargon

- **Thread** — an independent line of execution with its own call stack. The JVM runs many at
  once; they share the same heap (the same objects).
- **Blocking** — a thread waiting: on I/O, a lock, a full queue, `sleep`. A blocked thread
  does nothing else — whatever work only it can do simply stops.
- **Callback** — a method *you* wrote that a *library's* thread calls. The critical, easily
  forgotten consequence: your code runs on their thread, and their thread has other duties.
- **Memory visibility / happens-before** — threads may cache values; a write by one thread is
  only *guaranteed* visible to another across a synchronisation edge (lock, `volatile`,
  or — our choice — a `java.util.concurrent` queue: everything written before `offer` is
  visible after `poll`).
- **Shutdown hook** — a thread the JVM starts on Ctrl-C/SIGTERM; your last chance to close
  cleanly.

## The concept

Lightstreamer always delivers updates by calling your listener **from its own internal
thread** (playbook §2.4). That thread is the session's workhorse: it dispatches every
subscription's updates and services the connection's own protocol duties. So:

> Block the LS thread and you don't slow one subscription — you stall the session.
> A slow DB write inside a callback becomes "IG sees an unresponsive client".

Hence the doctrine, inherited as a golden rule and written into CLAUDE.md: **cheap work only
on transport callback threads; queue the rest.** The callback may do microseconds of pure
work — extract, parse, enqueue — and must never throw (an exception would surface *inside*
the library's machinery, which is exactly where the prototype's DB exceptions once landed).

The hand-off is a queue for a second reason besides latency: **it is the memory fence.** Our
code contains no `synchronized`, no manual locks; producer and consumer share domain objects
safely because `LinkedBlockingQueue`/`ArrayBlockingQueue`/`ConcurrentLinkedQueue` provide the
happens-before edge. The domain objects themselves are records — immutable, so once safely
published they are safe forever.

## Our code path

The running capture process — one per IG key, each a child the launcher starts
(`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/launcher/Launcher.java`) — is **eight threads of ours** — six working, one dormant until a stop,
one born only to exit — plus the Lightstreamer SDK's own internal pool:

| Thread | Born where | Does |
|---|---|---|
| `main` | JVM | reads the config and builds the object graph (`app/Main.main` → `ApiKeyCapture.open` → `CaptureAssembly.compose`), then becomes the heartbeat loop (`ApiKeyCapture.run`): sleep 60s, check the workers (`Workers.check`: the pump or the supervisor dead is fatal; the event writer or the jobs dead is an ERROR line every beat, D44), re-verify the single-instance lock (chapter 6), publish `capture_status`, ping the dead-man check when one is configured, log honest counters |
| `capture-pump` | `Workers` (`ApiKeyCapture.enlist`) | the single consumer: drains queues into the store — chapter 4 |
| `capture-supervisor` | `Workers` | the resilience belt's sweep, every second — the service book's chapter 8 |
| `capture-events` | `Workers` | the Tier-2 event writer: drains the Supervisor's bounded event queue into Postgres, so the sweep never waits on a write (D29 (3)) |
| `capture-streams` | `Workers` | the streams file re-read every 30 s and the key's markets reconciled in place (E10-T4: `StreamPoller` → `StreamReconciler` → `Supervisor.change`, applied on the sweep thread); its death an ERROR every beat |
| `capture-jobs` | `JobsRunner` (its own scheduled executor) | the daily heal and archive, then the prune of ticks past Postgres's window, a wake every 5 minutes (E1-T6); an `Error` ends it and the heartbeat says so every beat (`JobsRunner.died()`, D44) |
| `capture-shutdown` | JVM shutdown hook | dormant until a stop, then the orderly close (`ApiKeyCapture.stop` → `CaptureAssembly.shutdown`) |
| `capture-exit` | `CollectorExit.exitLoud`, on a fatal | born only to call `System.exit(1)` — or `78` for a configuration IG rejected, which the launcher parks (B48) — off the reporting thread — the hook joins the workers, and a thread parked inside `exit` would never finish its join |
| LS SDK threads | `LightstreamerClient` (inside `LightstreamerTransport.connect`) | not ours — a small pool the SDK manages; owns the socket and delivers every `onItemUpdate`/`onStatusChange` — the callback boundary |

So at steady state **six of ours** are doing work — `main` (the heartbeat), `capture-pump`
(the consumer), `capture-supervisor` (the sweep), `capture-events` (the writer), `capture-streams`
(the reconcile) and `capture-jobs` (the daily heal and archive);
`capture-shutdown` sleeps until a stop, and the SDK's pool delivers the callbacks from the far
side of the boundary.

The boundary crossing, concretely
(`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/capture/Buffers.java`):
the LS thread runs `IgStreamSession`'s lambda → `StreamParsers` (pure) →
`Buffers.onTick/onSealedBar` → `StreamAdapter.toDomain` (record allocation — within the
cheap-work budget) → `queue.offer` → **return**. Total: microseconds, no I/O, nothing that
can throw. Everything slow — JDBC, batching, flushing — lives on `capture-pump`,
on the far side of the queues.

```mermaid
sequenceDiagram
    participant LS as LS SDK thread
    participant B as Buffers (the queues)
    participant P as capture-pump thread
    participant S as CaptureStore
    LS->>B: parse → toDomain → offer (microseconds, never blocks)
    Note over LS: returns immediately — the session never waits on us
    P->>B: peekBarNow()
    P->>S: write(bar) — JDBC, the slow part
    P->>B: removeBarNow() — ack, strictly after apply
```

Two lifecycle behaviours in `app/ApiKeyCapture.java` and `app/CaptureAssembly.java` complete the picture:

- **Pump death is fatal, loudly** (`ApiKeyCapture`'s `onDeath` callback, since E1-T9): if the consumer
  died of a terminal store failure (the pump captures the cause, chapter 4), capture is void from
  that moment, so the pump reports it at once and `CollectorExit.exitLoud` logs the cause and
  `System.exit(1)`s from its own thread (`capture-exit`); the heartbeat's `Workers.check`, acted on by
  `ApiKeyCapture.backstop`, is the backstop. A capture that is silently not persisting is worse than a dead one — P9, fail
  closed and loud. A *blip* is different: the pump holds and retries (chapter 10).
- **Shutdown order is load-bearing** (`CaptureAssembly.shutdown`, run by `ApiKeyCapture.stop` from the shutdown hook once
  it has stopped the streams watcher and the jobs): stop and join the supervisor *first* — it owns the stream handles — then `control.close()` (stop the
  faucet), then `pump.stop()` and `join(5s)` (the pump's `drainTail`: every queued batch, plus one
  recovery attempt if the sink is broken), only then `sink.close()`; then the event writer is
  stopped, joined and its queue drained right there — the sweep's last words, a `FEED_DEAD` among
  them, must land; and `ApiKeyCapture.stop` closes the lock and the database last. Reverse any pair and you lose
  the tail: close the sink first and the drain writes into a closed store; stop the pump first and
  the still-open stream keeps filling queues nobody drains. And if the pump *doesn't* stop within
  5s, the sink is deliberately left open — a close racing a write is worse than a store missing its
  tail.

This is also why `IgStreamSession` isn't in a try-with-resources block despite the IDE's
warning: its lifetime is the process's, its close happens on a different thread (the hook)
in a specific order — a lexical `try` can express none of that. `IgStreamControl` makes the
ownership structural: it holds the session (through `MarketSubscriptions`) and closes it in
`control.close()`, once the sweep that drives it has stopped.

## The scars

> **Scar** — **DB work on the library's thread** · playbook §2.4
>
> The prototype built and committed SQL batches **on the Lightstreamer callback thread**. A
> locked DB write blocked the very thread IG needed to deliver updates; a DB exception
> surfaced inside library machinery.
>
> **Lesson.** Cheap, non-throwing work on transport callbacks; queue everything slow. Every
> seam in this chapter exists so that cannot be re-created.

- **The debugger scar (this repo, T3 live testing).** Alex set a breakpoint inside the stream
  path while capturing live — and the stream stalled. Obvious in hindsight: a breakpoint
  *pauses the thread that hit it*, and in a callback that thread **is** the LS delivery
  thread — the debugger did precisely what a slow DB write would do. Debugging doctrine that
  fell out of it: breakpoints go on the consumer side of the queues (the pump, the store), or
  you watch the heartbeat counters instead; the callback side gets logging, never pauses.
- **The 5s join guard** is the honest compromise of shutdown: prefer a lost tail with a
  logged warning over a corrupt store from a close/write race.