# Local staging — a release on the demo key before production (D50)

There is no staging server. A release runs here first, on the IG demo key, against a local Postgres, from
`deploy/compose.staging.yaml`. It shares nothing with production: no archive (so no prune), no dead-man ping, no telemetry,
its own database. **The demo key is reserved for staging:** production keeps its credentials but streams nothing on it,
so a local run never shares an IG session with production. Keep this page and the compose file up to date as new
components arrive, so each one can be run and debugged against IG here.

**Never paste a value from an env file.** Every command here prints names, counts or lines the collector already logs.

## 1. The config — once, Alex

Outside the repo, in `~/.config/tradebench/staging/` (the compose file reads it from there):

```
mkdir -p ~/.config/tradebench/staging/keys ~/.config/tradebench/staging/streams
chmod 700 ~/.config/tradebench/staging ~/.config/tradebench/staging/keys
```

- **`staging.env`**, mode 0600, three names:
  - `POSTGRES_PASSWORD` and `TRADEBENCH_DB_PASSWORD`, the same value of your choosing (the local database only);
  - `TRADEBENCH_INSTANCE`, a name of your own for this machine, never the box's. The collector is `<instance>-<key>`.
- **`keys/<key>.env`**, mode 0600: the demo key's credentials, in the same form as the box's `keys/<key>.env`
  (`deploy/env/key.example.env`). The file's name is the key's name in the streams file.
- **`streams/streams.yaml`**: the demo stream from `deploy/env/streams.example.yaml`, naming that key.

Check by names only:
```
grep -o '^[A-Z_]*' ~/.config/tradebench/staging/staging.env ~/.config/tradebench/staging/keys/*.env
```

## 2. Build and start

From the repo root, on the branch or tag under test:
```
./gradlew :market-data-service:installDist
docker build -f deploy/market-data/Dockerfile -t tradebench-market-data:local .
docker compose -f deploy/compose.staging.yaml up -d
docker compose -f deploy/compose.staging.yaml logs -f market-data | grep -E 'launcher:|FATAL|ERROR|WARN|Migrat|migrat|up to date|capturing to|stream connected|streams:|belt|daily job|dead-man|ticks='
```

Expected within a minute:
- `launcher: one collector a key, … dead-man ping off`, then `launcher: <key> started as <instance>-<key>`;
- Flyway migrating an empty database to the latest version once (`Successfully applied …`; on a database already there,
  `Schema "public" is up to date`), then `capturing to the configured database (migrated; advisory lock held)`;
- `stream connected: the configured account, via …`, the IG login and the stream open;
- `daily job: heal only — no TRADEBENCH_ARCHIVE_* set, …` and `dead-man ping off — no TRADEBENCH_PING_URL set`;
- each market's subscription answered: a `belt MARKET_STATE_CHANGE <epic> …` line per market with IG's state (no line
  says "subscribed"; on an open market, `ticks=` rising is the proof);
- a heartbeat line `[<instance>-<key>] ticks=… bars=… written=… dropped=0 …` every minute.

**Before the first start, a pre-flight** that the container can read its config, printing no value:
```
docker compose -f deploy/compose.staging.yaml run --rm --no-deps --entrypoint sh market-data -c \
  'test -x /etc/tradebench/keys && test -r /etc/tradebench/keys/<key>.env && test -r /etc/tradebench/streams/streams.yaml && echo readable'
```
On the box the keys folder and files belong to the image's user (uid 10001), and the launcher's refusal says so. On the
Mac, Docker Desktop shows your own files to the container as readable, so they stay yours at 0700 and 0600. If the
pre-flight fails, the ownership is the first suspect.

## 3. What to check

**On a closed market** (a weekend or holiday): the boot above; each market's state read as closed and the watchdog
standing down, with `belt WATCHDOG_STALE <epic> {"action":"resubscribe","signal":"STAND_DOWN_TEACHING"}` and no `WARN ` tag
while it teaches the flag; no `ERROR`; `dropped=0`.

**On an open market** (IG's indices reopen on Sunday evening): `ticks=` rising on every heartbeat; bars each minute;
no `WARN` run beyond the open's usual resubscribes. Compare the tick rate with production's live key on the same markets:
different accounts, so close, not equal.

The database, over the loopback or in the container:
```
docker compose -f deploy/compose.staging.yaml exec -T postgres psql -U postgres -d market_data -c \
  "SELECT event_type, severity, count(*) FROM service_events GROUP BY 1, 2 ORDER BY 1, 2"
docker compose -f deploy/compose.staging.yaml exec -T postgres psql -U postgres -d market_data -c \
  "SELECT i.epic, count(*) AS bars, max(b.start_utc) AS last FROM bars_1m b JOIN instruments i ON i.id = b.instrument_id GROUP BY 1"
```

**What it does not test:** the stack logs in as one Postgres superuser, not the box's owner and app roles. A release
whose migration needs a grant is checked against the box's roles as well.

## 4. A rollback rehearsal

The release before, built the same way and run against the database this one wrote. It proves the older collector
starts clean on the newer one's data before production relies on it:
```
git worktree add ../tradebench-previous <previous tag>
(cd ../tradebench-previous && ./gradlew :market-data-service:installDist \
  && docker build -f deploy/market-data/Dockerfile -t tradebench-market-data:previous .)
TRADEBENCH_LOCAL_IMAGE=tradebench-market-data:previous docker compose -f deploy/compose.staging.yaml up -d market-data
```
The same checks as §2 and §3, then back to the release under test with `docker compose -f deploy/compose.staging.yaml up -d
market-data`, and `git worktree remove ../tradebench-previous`.

## 5. Stopping

```
docker compose -f deploy/compose.staging.yaml down        # the database kept for the next run
docker compose -f deploy/compose.staging.yaml down -v     # the database wiped
```
