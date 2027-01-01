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
docker compose -f deploy/compose.staging.yaml logs -f market-data | grep -E 'launcher:|FATAL|ERROR|WARN|Migrat|streams:|belt|daily job|dead-man|ticks='
```

Expected within a minute:
- `launcher: one collector a key, … dead-man ping off`, then `launcher: <key> started as <instance>-<key>`;
- Flyway migrating an empty database to the latest version once;
- `daily job: heal only — no TRADEBENCH_ARCHIVE_* set, …` and `dead-man ping off — no TRADEBENCH_PING_URL set`;
- the subscribes confirmed and a heartbeat line `[<instance>-<key>] ticks=… bars=… dropped=0 …` every minute.

If the launcher says a key's file is unreadable, the bind mount hid it: check the folder is 0700 and the file 0600 and
owned by you.

## 3. What to check

**On a closed market** (a weekend or holiday): the boot above; each market's state read as closed and the watchdog
standing down, with a `watchdog_stale` resubscribe at INFO while it teaches the flag; no `ERROR`; `dropped=0`.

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
