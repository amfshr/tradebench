# Code standards

How Tradebench's Java reads. The aim is code a reader understands from the code alone: what a type
promises, why a line is the way it is when that isn't visible, and names that say what a thing is
wherever it is imported. Ruled in D48 (comments, names, size) and D49 (packages); guardrail **G9**
(`.claude/ai-framework.md` §2) binds AI-authored code to it. Language and stack policy, null-safety and
wire conventions stay in `docs/design/tech-notes.md`; the testing doctrine is G5's.

## Comments

**Javadoc states a contract.** What a type or method promises, what it requires, what it throws or
returns when things go wrong. Put it where callers look: on interfaces and public types first. An
implementation inherits its interface's javadoc and does not repeat it; it says something only where it
adds to the contract (a bound, a cost, a thread it must run on).

**An inline comment only for what the code cannot show.** An ordering that matters, a value that looks
wrong but is right, a constraint from outside (IG's wire, Postgres's behaviour), a thread rule. If a
better name or a small method would say it, use that instead.

**No history in code.** No ticket, decision, backlog, review, PR or session reference — not `E10-T4`,
not `D29`, not `B34`, not `the T6 review's finding 2`. History lives in git, on the board and in
`docs/`. A comment that explains *why* says the reason itself, not where it was decided.

**A comment that no longer matches its code is a defect**, fixed with the code that drifted.

```java
// Not this:
// E10-T4 (R6): changes applied on the sweep thread — the T5 review's finding 3
// Loop over the markets and resubscribe each one
for (String epic : markets) { … }

// This, if the constraint is real and invisible:
// on the sweep thread: the transport's callbacks must never block
for (String epic : markets) { … }
```

## Names

**A type's name reads when imported elsewhere.** A generic noun takes its domain word: `MinuteRun`, not
`Run`; `ObservedWindow`, not `Window`; `BeltTuning`, not `Tuning`. The package does not travel with the
name into another file's imports, field types and logs. Stutter is fine where it reads better
(`belt.BeltTuning`); a role suffix with its technology names an adapter (`PostgresHealStore`,
`S3ObjectStore`).

**Methods and fields say what, not how.** A boolean reads as a question (`isStreaming`, `isQuarantined`); a
method that does work is a verb; abbreviations only where the domain uses them (`epic`, `tick`, `bar`).

**Test names state the behaviour, in camelCase, under about 50 characters.** The why goes in the
assertion message, where a failure prints it. No `@DisplayName`, no sentence-long names.

```java
// Not this (the heal's test, before the rename):
void aMinuteTheKeyDidNotOweIsNeverAskedOfIgFromTheAddsOwnMinuteToTheRemovalsLast()
// This (the same test now):
void unowedMinutesAreNeverAsked()   // its assertion message: "the add's own minute first; the removal's minute is not wholly owed, …"
```

## Size and responsibility

**One responsibility a class.** If describing it needs "and", it is probably two. About **300 lines** is
a soft cap: past it, look for the second responsibility; a class may stay longer when splitting would
scatter one idea. A method that needs a comment to mark its sections wants those sections as methods.

**Complex logic reads straight.** Prefer a small type or a lookup over a long `switch` on a string or a
flag; prefer early returns over nesting; keep a decision in one place rather than re-derived in several.

## Packages and boundaries

**Packaged by feature, never by layer** (D49). In `market-data-service`: `app` (entry points and wiring
only), `launcher`, `streams`, `capture`, `belt` (the resilience belt), `heal`, `archive`, `jobs`,
`events`, `metrics`, and `db` for the shared JDBC plumbing alone. A feature's Postgres adapter lives
beside the port it implements, so a feature reads in one folder and its classes can stay
package-private.

**The boundaries are a test**, run in the build (ArchUnit, `ArchitectureTest`):
- only `app` depends on every feature; nothing depends on `app`;
- no cycles between packages;
- `belt`, `capture`, `heal` and `archive` don't depend on each other, save the exceptions the test names (capture
  implements the belt's `MarketTelemetry` and uses its `BackoffPolicy`); only `jobs` runs `heal` and `archive`;
- `db` and `events` sit below every other package;
- `metrics` sits above the features it reads: only `app` uses it;
- `core` and `ig-client` depend on nothing of ours.

The test is the truth; this list says it in words. An exception is named class by class in the test, never a whole
package.

A new package or a new dependency between packages that breaks a rule is a design change: raise it,
don't loosen the rule.

**Visibility is as narrow as it can be.** Package-private by default; public only for what another
package calls.

## How it is checked

- **Mechanically, in the build:** the boundary rules (ArchUnit). Mechanical checks are preferred where a
  rule can be written down exactly.
- **By review:** the `doctrine-reviewer`'s code-quality pass reads every diff for names that only read
  inside their package, classes past the cap or holding two responsibilities, comments that cite history
  or have drifted from their code, and long test names.
- No Sonar or Checkmarx: the rules are few enough to state, and the reviewer applies them with the
  context a scanner lacks.
