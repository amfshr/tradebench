# Chapter 6 — The advisory lock and single-instance discipline

Before the capture runner speaks a single byte to IG, it takes a lock in Postgres. This
chapter explains what an advisory lock is, why the *connection it rides on* is the whole
design, and why running two of this service is the one mistake the code refuses to let
you make.

## The jargon

- **Row/table locks** — Postgres's ordinary locks, tied to data: they protect *rows and
  tables* during transactions, and Postgres decides their meaning.
- **Advisory lock** — a lock whose meaning is entirely yours. It protects no data;
  it's a 64-bit key that Postgres will let exactly one session hold. "Advisory" because
  it only constrains code that *asks* — nothing stops a writer that never takes it.
- **Session** — one client connection to Postgres; one backend process on the server.
  Session-scoped advisory locks live exactly as long as their session.
- **Session-scoped vs transaction-scoped** — `pg_advisory_lock` family (held until
  released or the session ends) vs `pg_advisory_xact_lock` (released at commit/rollback).
- **`pg_try_advisory_lock`** — the non-blocking variant: returns `true`/`false`
  immediately instead of queueing. Ours.
- **Re-entrancy** — the same session may acquire the same advisory lock again,
  successfully, any number of times. Within one session, the lock never says no.

## The concept

A single-instance guard needs a mutex that (a) is visible across processes and machines,
and (b) **cannot go stale**. PID files fail (b) famously: the process dies, the file
remains, and every restart script grows a "check if the PID is really alive" wart. A
session-scoped advisory lock is the elegant fix: the lock *is* the connection. Process
dies → TCP drops → Postgres reaps the backend → lock freed. There is no cleanup code
because there is nothing to clean up.

But that elegance has a precondition that pooled connections quietly destroy. A pool like
Hikari doesn't close connections — `close()` *returns the session to the pool, alive*.
Two lies follow:

1. **Release is a lie.** You "close" the lock's connection; the session lives on in the
   pool, still holding the lock. Your service now blocks its own restarts.
2. **The test of the lie passes.** Ask the pool for a connection to verify the lock is
   free, and it may hand you *the same session* — which, by re-entrancy, acquires the
   lock "successfully". Green test, broken release.

Rule worth keeping: **a lock whose lifetime must equal a session's lifetime must own a
dedicated, non-pooled session.** The pool is for statements; the lock is for the process.

## Our code path

`market-data-service/src/main/java/dev/amfshr/tradebench/marketdata/db/SingleInstanceLock.java`:

```java
connection = sessions.open();   // Database::dedicatedConnection — a raw DriverManager session
... SELECT pg_try_advisory_lock(?, ?)                     // (0x7472_6462, the key name's hash)
if (!result.getBoolean(1)) {
    connection.close();
    throw new IllegalStateException("another market-data-service instance holds this key's
        advisory lock — refusing to run (playbook §7); if no other runs this key, another key's
        name hashes the same — rename one");
}
```

`Database.dedicatedConnection()` goes straight to `DriverManager` — deliberately around
Hikari. The class then holds that raw connection as its session; `close()` closes the
session, and closing the session *is* the release. The lock has two halves (E10-T5, R1):
`SERVICE`, a stable, documented constant (`0x7472_6462` — "trdb") so another service takes
its own, and the IG key's name, hashed — so the launcher's collectors, one a key, never refuse
each other, while a second collector for the *same* key still dies before its first byte. The
thing protected was always the key's one streaming connection; now the lock says so.

**The session can die under you.** A session-scoped lock lives exactly as long as its session —
and a Postgres restart ends every session, while an idle connection learns nothing until it is
next asked (keep-alive and `socketTimeout` only bite during a read). The capture sink holds
through exactly such a restart (D28), so without a second look the process would stream on for the
rest of its life holding no lock, and a second launch would be let in. Hence `verify()`, called
from `ApiKeyCapture`'s heartbeat loop every 60s, through `ApiKeyCapture.verifyLock` (E1-T13, the re-review's finding 1): a live session still
holds its lock, so liveness (`isValid`) is the whole check — `HELD`; a dead session is closed and a
fresh one takes the lock again — `REACQUIRED`; a fresh session that is *refused* means another
instance took the lock while ours was gone, and `verify()` throws the same `IllegalStateException`
as `acquire` for `ApiKeyCapture.verifyLock` to exit loud (`FATAL: … — it was taken while our session was gone`,
then exit 1) — whoever holds the lock runs; and a fresh session that cannot
be opened at all means the database is still down, so nobody can take the lock either —
`UNVERIFIABLE`, reported and asked again next heartbeat, never an exit (which would drop what the
sink is holding). What the heartbeat does with each standing is pinned apart from the database by
`ApiKeyCaptureExitsTest` (`aTakenLockEndsTheProcessLoud`, `anUnverifiableLockWarnsAndCarriesOn`, …). The session source is a one-method seam (`SessionSource`,
`Database::dedicatedConnection` in production) so the database-down case can be tested without
stopping the container.

Contention is a **try**-lock plus a loud refusal, not a wait. A second instance is a
config mistake (two terminals, a stray systemd unit), and mistakes should fail with a
named reason (P9) — queueing politely behind the real instance would just hide the
mistake until it fired at the worst time.

**The ordering rule lives in `app/ApiKeyCapture.java`:** in `open`, the sequence is
`Database.connect` → `SingleInstanceLock.acquire` → build the store — and only *after*
all that does the runner log into IG and open a Lightstreamer connection. The loser of
the lock race must die **before touching the broker**, because the thing being protected
isn't really the database (the schema's idempotency would absorb duplicate writes — see
chapter 5). It's the *IG account*: D16's hard constraint is **one API key per account**,
shared by everything Alex runs. A second capture instance means a second Lightstreamer
connection and a doubled request pattern on that one shared key — both instances wobble,
and so does anything else using the account. The lock is single-*writer* discipline
enforced at the cheapest possible point: before the first byte.

The tests, `SingleInstanceLockTest`, are shaped by the scar below:

- `secondInstanceIsRefusedWhileTheFirstHoldsTheLock` — a **genuine cross-session** check:
  each `acquire` opens its own dedicated session, so the refusal proves exclusivity
  between sessions, not re-entrancy within one.
- `closeReleasesTheLockForANewSession` — close the first, acquire with a **new** session.
  This is the test that pins release itself: if `close()` leaked the session (the pooled
  defect), this acquire is refused and the test goes red.
- `aLockWhoseSessionDiedIsReacquiredOnAFreshSession` — the lock holder's backend is terminated
  from another session (`pg_terminate_backend` on the pid holding our key in `pg_locks` — what a
  database restart does to the session, without restarting the container); `verify()` reports
  `REACQUIRED` and a second launch is refused again.
- `aLockTakenWhileOursWasDeadIsRefused` — the same death, but a second
  `acquire` lands in the gap: `verify()` throws, the newcomer keeps the lock.
- `unverifiableLockIsAskedAgainNotAbandoned` — a `SessionSource` that
  refuses connections while a flag is set: `UNVERIFIABLE` twice, then `REACQUIRED` when it clears.
- `aHeartbeatOnAHeldLockFindsItHeld` — the ordinary minute: `HELD`, and still exclusive.

## The scars

> **Scar** — **The pooled lock that lied** · doctrine review F1, 2026-09-28
>
> T4's first single-instance lock rode a Hikari **pooled** connection: `close()` returned the
> connection to the pool still holding the session-level lock, and the release test passed
> *via re-entrancy* — a green test over a broken release.
>
> **Lesson.** A lock whose lifetime must equal a session's must own a dedicated, non-pooled
> connection; and a test must be able to fail — anchor it independently of the code (G5).

Two, and they compound. Playbook §7 records the prototype's original sin — an observed
double launch (a restart race, a stray process a kill missed) that caused upsert
deadlocks, doubled warnings, duplicate stream entries, and two Lightstreamer connections
on one IG key, the last being a terms-of-service risk; "single instance, enforced, before
broker contact" came out of that. Then this repo re-learned the pooled half the hard way:
T4's first lock rode a Hikari connection. The doctrine review (finding F1, 2026-09-28)
caught that `close()` returned the connection to the pool still holding the session-level
lock — and that the release test was passing *via re-entrancy*, the exact false-positive
described above. The fix was structural, not a patch: `dedicatedConnection()`, the raw
session as the lock's identity, and a test rewritten so the defect it exists to catch
would actually turn it red (testing doctrine G5 — anchor expectations independently of
the code under test).