# The collector's entry point: `Main` and its runnables

**Status: CLOSED** (2026-12-19). Resolves the shape of the collector's entry point before E10's launcher (T5) makes it
the per-key child and T4 adds a reconciler to it. Decision **D44**. Spawns **E10-T10**, the collector's entry point,
built before T4.

## Why now

Alex raised it on 2026-12-14, before T4: "clean up the runnables in collection service, i.e. making main cleaner". On
the day: "I was concerned with the complexity in main."

`Main` had grown to 435 lines; `main()` alone about 190. It did five jobs:

- **read and checked the environment** (instance, streams file and key, sink, credentials, five archive settings, the
  migration login, the ping URL), some in helpers, some inline;
- **wired** the stores (a jsonl-or-db `switch`), the IG clients, the heal and archive phases and `CaptureAssembly`;
- **owned the threads**, building, naming, starting and joining `capture-pump`, `capture-supervisor` and
  `capture-events` by hand;
- **shut down in order**: the jobs first, then `CaptureAssembly.shutdown`, then the lock and the database only if the
  pump stopped;
- **ran the main thread**: a sleep loop that checked two of the worker threads were alive, then heartbeat.

Three patterns ran the background work: plain `Runnable`s whose threads `Main` built (the pump, the supervisor, the
event writer), a self-owned scheduled executor (`JobsRunner`), and the main thread's loop (the heartbeat). The liveness
check watched two of the five; a dead jobs thread said one `FATAL` line and the process lived on. The jsonl sink
accounted for most of the nullable state (`database`, `lock`, `jobs`, the heartbeat's lock check). `ReloadTicks`
reached into `Main`'s statics. The class javadoc still said "Spring earns its way in at T6", which D33 contradicts.

T5 makes this the per-key child and adds the launcher's entry point beside it; the per-key lock needs the key's name;
T4 adds a reconciler, a fourth kind of background work. Both would have landed in that `main()`.

## The survey, condensed

- **Composition root** (Seemann): wire the object graph once, near the entry point. `CaptureAssembly` already is one
  for the pipeline, and the scenario harness drives the same wiring. `Main` had become a second root that also parsed
  configuration and ran threads.
- **Typed configuration, checked up front** (twelve-factor): read the environment once into a typed object and refuse
  bad configuration before anything opens. One place for every refusal; tests build a configuration without an
  environment. The trap in Java: a `record`'s `toString()` prints every field, so a record holding a password leaks it
  the first time anything logs it.
- **Lifecycle managers** (Guava's `ServiceManager`, Dropwizard's `Managed`, Spring's `SmartLifecycle`): each component
  gets start and stop, and a manager starts them in order and stops them in reverse. One owner for threads, order and
  failure. The failure mode here: the collector's shutdown order is conditional (the sink is closed only if the pump
  really stopped), and a generic reverse-order stop would close the sink under a pump still writing. They also cost a
  dependency or a framework (D33 rules Spring out of the collector).
- **Let it crash** (Erlang/OTP supervisors): a worker that meets a fatal fault dies and a supervisor above restarts it.
  The collector already does this at the process level, and T5's launcher becomes that supervisor per key; it holds
  only if every essential worker is watched.
- **Structured concurrency** (`StructuredTaskScope`): children cannot outlive their scope. Still a preview in Java 25;
  tech-notes rules preview features out of `main`.

## Rulings

From Alex, 2026-12-19 ("agree with all six, go ahead"; "yes retire the json sink"; the name chosen from four).

- **R1 — `Main` splits into four.** `CollectorConfig` reads and checks the environment once, every refusal before
  anything opens; its `toString()` names settings, never values. `ApiKeyCapture` holds what runs: `open` is today's
  wiring in today's order (the lock before any IG contact), `run` is the boot and the heartbeat, `stop` is today's
  shutdown order word for word. `Workers` owns the named threads: starts them, joins them within the 5 s bound, and
  reports the first essential worker that died. `ConsoleLog` is today's `Main.log` (the console line and the exported
  record), built once. No lifecycle framework and no new dependency; `CaptureAssembly`'s explicit shutdown order stays.
  `ReloadTicks` stops reaching into `Main`. → D44
- **R2 — The jsonl sink is retired.** It was E1-T3's evidence path; production and the example env both write to
  Postgres, and a local run has compose's Postgres. `JsonlStore`, its test, `TRADEBENCH_SINK` and
  `TRADEBENCH_CAPTURE_DIR` go, with the script, the env examples and the docs that cite them. → D44
- **R3 — A dead jobs thread keeps capture running and says so every heartbeat.** A restart would lose ticks the heal
  cannot refill, so capture outranks the day's heal and archive; but one `FATAL` line is easy to miss, so the dead
  worker is an `ERROR` line on every beat. The one behaviour change. *Amended 2026-12-19 at PR #41's review (Alex: "yes
  watch the event writer too"): the event writer, unwatched before, is treated the same — capture runs on, an `ERROR`
  line every beat.* → D44
- **R4 — The name is `ApiKeyCapture`.** Alex, against `KeyCollector`: "a key can be anything". The name says what
  bounds it — one IG API key: its one streaming connection, its markets stored, healed and archived, its heartbeat. It
  stays in `marketdata.app`; T5's launcher runs one per key.
- **R5 — Its own ticket and PR, before T4**, released alone as `v0.2.6` on a weekend with the markets shut, so T4's
  release has one suspect (as `v0.2.5` was released alone).
- **R6 — Left to T4's nod:** the sweep thread owns the stream's handles, so T4's subscribe and unsubscribe likely hand
  over to the supervisor's thread rather than run on a new one. T10 leaves room for that and decides nothing.

## Illustrative (not committed)

```java
public final class Main {
    static void main() throws Exception {
        CollectorConfig config = CollectorConfig.fromEnv(System.getenv()); // every refusal, before anything opens (P9)
        ApiKeyCapture capture = ApiKeyCapture.open(config);                 // the lock, before any IG contact
        Runtime.getRuntime().addShutdownHook(new Thread(capture::stop, "capture-shutdown"));
        capture.run();                                                     // boot, start the workers, heartbeat until a fatal exit
    }
}
```

## Spawned work

**E10-T10 — the collector's entry point** (the board): R1–R3 built behaviour-preserving apart from R3, released alone
as `v0.2.6`. E10's order becomes T10 → T4 → T5 → T6 → T7 (with B39) → T8.

## PRD open-question register

No effect.
