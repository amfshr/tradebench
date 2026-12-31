# The readable collector: packages, classes, comments and names

**Status: CLOSED** (2026-12-31). This session resolves E11-T1 and sets **D48** (the code standard as a guardrail) and
**D49** (the collector's package map and its boundary test). It reshapes E11's tickets and spawns **E13**, the pipelines.

## Why now

Before E11 rewrites anything, the epic needs its map and its conventions. E11 restructures `market-data-service`, `core`
and `ig-client` so they read easily, with no behaviour change. The target is the code at `v0.3.1`:

- 11.3k lines of main code and 17.4k of tests;
- 777 tests, with names averaging 43 characters and 112 of them over 60;
- 270 comment lines in main and 181 in tests that cite a ticket, decision or review;
- six classes over 370 lines: `Supervisor` 680, `PostgresHealStore` 530, `Launcher` 453, `Pump` 426, `IgStreamControl` 384
  and `ApiKeyCapture` 372.

What Alex finds hardest to read (Q1): "the loops and dependency on packages, definitely the long classes in places, and
complex logic, like the switch on the capture store json sink, which is gone now"; the comments that cite board tickets
("the comments are for the code"); and names that are "sometimes too simple, they become cryptic", though "on the whole I
don't think it's bad".

## What the seed pack holds

The pack has nothing on splitting big classes, comment conventions or test naming, and no refactor scar. Three lessons
carry over:

- **Dependency direction enforced from the first commit**, in CI where possible (the build plan §2; triage D14).
- **Ports only where a change is plausible** (engineering playbook §1.5).
- **A passing suite is not proof of unchanged behaviour.** Fourteen of nineteen mutants once survived (§2.2). For a refactor,
  the reference to compare against is the replay acceptance runs, the existing behavioural tests and a check on production.

## The survey, condensed

- **By layer** (`controller`/`service`/`repository`) spreads one feature over every package. Java has no visibility between
  sibling packages, so everything becomes `public`. The collector's `store` package is a layer package: it holds every
  feature's Postgres code. So `store` depends on `archive`, `heal`, `jobs`, `supervise` and `coverage`, while `supervise`,
  `streams` and `ingest` depend back on it. These are the package cycles Alex reads as loops.
- **By feature:** each feature owns what it needs, its Postgres code included. Most classes can stay package-private, and a
  feature reads top to bottom in one folder. Its known failure is features reaching into each other, which a boundary test
  prevents.
- **Hexagonal** (ports and adapters): the collector already does this lightly, with `HealStore`, `ArchiveStore` and
  `CaptureStore`. Taken fully it means an interface on every class.
- **Java modules (JPMS):** strong encapsulation, but heavy inside one deployable. The Gradle modules already give it at
  the library boundary.

## Rulings

- **R1 — What E11 is for** (Alex): code that is easy to read. That means:
  - package dependencies without loops;
  - long classes split, and complex logic made plain;
  - comments that explain the code, never cite the board;
  - names a little more descriptive where they have gone cryptic.

  In Alex's words, "just a natural clean up and standards sweep".
- **R2 — The package map** (Alex: "happy with the strawman, and the rename yes"). It is organised by feature, and each
  feature owns its Postgres code. `db` keeps only the shared JDBC plumbing. `supervise` is renamed `belt`, the Field
  Manual's resilience belt; its `package-info` says so. The sketch below is illustrative; T3 places each class, and a class
  that doesn't fit is raised, not forced.
- **R3 — The boundary test** (Alex: "a good thing to learn and be able to add to the pipeline"). It uses ArchUnit as a
  test-only dependency and runs in the build. Its rules:
  - only `app` wires everything together;
  - no cycles between packages;
  - `belt`, `capture`, `heal` and `archive` never depend on each other, except that `jobs` runs `heal` and `archive`;
  - `db`, `events` and `metrics` sit below the features;
  - `core` and `ig-client` depend on nothing of ours.

  It is proven by a planted wrong import that turns it red.
- **R4 — The big classes** (Alex: yes, as recommended). The principle is one responsibility a class, with about 300
  lines as a soft cap. All six splits are proposed together at T4's start, in a single nod.
- **R5 — Comments** (Alex: "comments are for the code"; "mainly javadoc and then minimal comments, and also mainly on
  interfaces"; "maintained and kept in sync with what the code does"):
  - Javadoc states the contract, mostly on interfaces and public types; an implementation inherits it rather than
    repeating it.
  - An inline comment is kept only for a constraint the code can't show.
  - No ticket, decision, review or PR reference. History lives in git and on the board.
  - A comment that no longer matches its code is a defect, and the reviewer checks for it.

  This becomes a standing rule in D48.
- **R6 — Names and tests** (Alex: names "a little more detail", with "broad guidelines"):
  - A type's name is understandable when it is imported elsewhere. A generic noun gets its domain word: `Run`, `Window`
    and `Tuning` would become, for example, `HealRun`, `OwedWindow` and `BeltTuning`, which T6 rules case by case.
    Stutter is fine where it reads better.
  - A test name states the behaviour in camelCase, in under about 50 characters, with the why moved into the assertion
    message. No `@DisplayName`.
- **R7 — B37 and B50** (Alex: yes, as recommended). Both change output: an event's severity, and the count in a heal's
  `job_runs` detail. They go in one small PR landed before the package move, and `v0.4.0`'s notes name them as its only two
  output changes. Every other commit in E11 is behaviour-neutral.
- **R8 — The version is `v0.4.0`** (Alex, after the semantic-versioning convention below was explained: "yes v0.4.0").
  Each component moves to 1.0 once its contract is declared stable for users other than Alex.
- **R9 — The ticket cut** (Alex: "happy with the deferrals, we will do them later at a better time, and not bundle too
  much into the release"):
  - T5 (`ig-client`'s default assembly and its REST client split by category) goes back to the backlog as B4 and B5. No
    second consumer of `ig-client` exists, and `control-service` won't call IG.
  - E10-T5's R11 (per-service `deploy/<service>/` folders) goes back to the backlog. It is a change to the production
    deploy path for little readability gain.
- **R10 — The standard as a guardrail** (Alex: "could be made a part of the AI operating guardrails — sensible naming, code
  quality checks; I'm not going to use Checkmarx or Sonar etc but a simple guardrail documentation and AI specialist task to
  complete"). It has three parts:
  - **The standard itself**, `docs/design/code-standards.md`, covering R4–R6 and the boundary rules.
  - **A new guardrail, G9**, in `.claude/ai-framework.md`: AI-authored code meets the standard.
  - **The checks**, done by the `doctrine-reviewer`, which gains a code-quality pass: names, class size, comments that
    cite history or have drifted from their code, and the boundary. Mechanical rules go to ArchUnit in the build, the
    rest to the reviewer. A specialist agent of its own is B51's to decide.

  This is D48, built as E11-T10, before T6 applies it.
- **R11 — The pipelines are E13** (Alex: "yes E13 for pipelines"). Alex wants a small epic for GitHub Actions:
  - a pipeline per component, with its own test lanes: unit and integration in the build, then acceptance (shell
    scripts, CLI checks);
  - each component built and versioned on its own, with jobs that can be triggered;
  - "a dashboard diagram view instead of the plain GitHub Actions list".

  E13 is born PLANNED with a design session first. E11-T2 stays in E11 but small (the actions off Node 20, B42 with B27; test reports kept on a failed build, B18), because it is the
  safe base for E11's large diff.

## Versioning (for R8)

Semantic versioning (semver.org) reads `MAJOR.MINOR.PATCH`, counted against a **public contract**, meaning whatever
something outside the component relies on:

- **`0.y.z` is initial development.** The contract may still change in any release. The convention inside `0.x` is that
  MINOR carries features *and* breaking changes, and PATCH carries fixes. Semver's rule 7 allows MINOR "if substantial new
  functionality or improvements are introduced within the private code". A large internal restructure therefore fits
  `0.4.0`, while `0.3.2` would read as a small fix.
- **`1.0.0` is a promise:** the contract is declared stable. From then on, a breaking change raises MAJOR, a
  backward-compatible feature raises MINOR, and a fix raises PATCH.
- **The collector's contract today** is what others read: the lake's layout (the backtester will read it), the
  `market_data` schema, the streams file's format, its settings and its metric names. The REST API is `control-service`'s.
  The collector serves no HTTP and has no REST API of its own.
- **When to move to 1.0:** once components are versioned apart (E13), each moves to 1.0 when its contract is declared
  stable for users other than Alex. For `control-service`, that is its REST API once his brother and Dad use it. For the
  collector, it is once the lake layout and the streams format are frozen for the backtester and for `control-service`'s
  fetch, which is likely at E9.

Ruled (R8): `v0.4.0` for E11, and 1.0 per component as above.

## The package map (illustrative, not committed)

```
marketdata/
  app/       entry points and wiring only: Main, LauncherMain, ReloadTicks, CollectorConfig,
             ApiKeyCapture, CaptureAssembly, Workers, Heartbeat, DeadManPing, ConsoleLog
  launcher/  ChildProcess, KeyFiles, Launcher
  streams/   StreamPoller, StreamReconciler, YamlStreamSource, StreamSource …
  capture/   ingest and coverage with their store: Buffers, Pump, StreamAdapter, GapDetector,
             CaptureStore, PostgresStore, GapStore, StatusStore
  belt/      the resilience belt (supervise renamed): Supervisor, StalenessWatchdog, IgStreamControl …
  heal/      with PostgresHealStore
  archive/   with PostgresArchiveStore, TickReload
  jobs/      with PostgresJobRunStore
  events/    with EventLog, QueuedEventLog, BestEffortEventLog, PostgresObservabilityStore, LogLine
  metrics/   CollectorMetrics, JobMetrics, LauncherMetrics
  db/        Database, Jdbc, PersistenceException, SingleInstanceLock, InstrumentIds
```

## Spawned work

**E11, re-cut** (proposed order: T1 → T2, T9 and T10 → T3 → T4 → T6 → T7 → T8):

| Ticket | What |
|---|---|
| T1 | this session ✅ |
| T2 | CI, small: B42 with B27, B18 |
| T3 | the packages, with the ArchUnit test (R2, R3) |
| T4 | the six splits, one nod (R4) |
| T6 | comments and names, applying D48 (R5, R6), and B15's small cleanups |
| T7 | release `v0.4.0` (R8) |
| T8 | the docs true (D47) |
| T9 | B37 and B50, before the move (R7) |
| T10 | the code standard and G9 (R10, D48) |

T5 goes back to the backlog as B4 and B5.

**E13, the pipelines** (R11): born PLANNED, with a design session first.

**Backlog:** E10-T5's R11, the `deploy/<service>/` folders, returned (R9).

## PRD open-question register

No effect.
