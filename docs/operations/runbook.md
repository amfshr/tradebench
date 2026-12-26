# Runbook — the collector in production

> The operating manual for the deployed collection service (E1-T7, D34): one environment, production on IG
> demo, on a Hetzner CPX22 (x86) in Nuremberg. Every secret lives in `/etc/tradebench/*.env` on the box and in no
> repository (G1, D16). The design behind it: `docs/design/sessions/2026-10-17-the-deploy-provider-analysis.md`;
> the platform's shape: `docs/design/architecture/platform.md`.

## 1. First deploy, from zero

**The accounts** (once; keep each value in a password manager, never in a chat or a commit):

| Account | What to create | What to keep |
|---|---|---|
| Hetzner Cloud | an account and a project | — |
| Cloudflare R2 | **two buckets** (their names are env values, G1): the archive (the Parquet lake) and the backups (the nightly dumps — every user's data, so their own access, E10-T9). Three API tokens: the collector's, read-write on the archive alone; the backup's, read-write on the backups alone; and the Mac's, read-only on both | each token's access key id and secret, the account's S3 endpoint |
| Grafana Cloud | a free stack in the **EU** region | its OTLP endpoint, and an access-policy token with metrics and logs write — base64 of `<instance id>:<token>` is the header's value |
| healthchecks.io | one check: period 1 minute, grace 5 minutes (a second, period 1 day, for the nightly dump — optional) | each check's ping URL |
| Tailscale | a free personal account, installed on your Mac | — |

**The box.** In Hetzner's console: a **CPX22** (x86, 2 vCPU, 4 GB) in **Nuremberg**, image **Ubuntu 26.04 LTS** (24.04
also works), public IPv4 and IPv6 both on, your SSH key,
**Backups on**, and a **firewall** allowing inbound SSH (22) only — it is removed again in step 4. Then:

1. SSH in as root and run the provisioning script from the repository:
   ```
   curl -fsSL https://raw.githubusercontent.com/amfshr/tradebench/main/deploy/provision.sh | bash
   ```
2. `tailscale up --ssh` — follow the login link; the box now appears in your tailnet.
3. From your Mac, check you can reach it over Tailscale: `ssh root@<its tailscale name>`.
4. In Hetzner's console, **delete the firewall's SSH rule.** The box now has no public inbound port at all.
5. Write the env files and the streams file from the templates, with real values, mode 600:
   ```
   cd /opt/tradebench/deploy/env
   for f in market-data postgres backup; do cp $f.env.example /etc/tradebench/$f.env; done
   mkdir -p /etc/tradebench/streams /etc/tradebench/keys && cp key.example.env /etc/tradebench/keys/platform-demo.env
   cp streams.example.yaml /etc/tradebench/streams/streams.yaml
   chmod 600 /etc/tradebench/*.env && chmod 755 /etc/tradebench/streams && chmod 644 /etc/tradebench/streams/streams.yaml
   chown -R 10001 /etc/tradebench/keys && chmod 700 /etc/tradebench/keys && chmod 600 /etc/tradebench/keys/*.env
   nano /etc/tradebench/market-data.env   # and the others
   ```
   The role passwords in `postgres.env` must match `TRADEBENCH_DB_PASSWORD` and `TRADEBENCH_DB_MIGRATE_PASSWORD`
   in `market-data.env`. Pick a new `TRADEBENCH_INSTANCE` name for the box. The key's IG credentials go in
   `keys/platform-demo.env` — one file a key, `<key>.env`, named as its streams name it — and what each key streams — owner,
   environment, markets — in `streams.yaml` (E10-T3). **The keys folder belongs to the image's user** (uid 10001, `0700`,
   the files `0600`): the launcher reads it itself, through a read-only mount, and hands each key's collector its own
   file's credentials alone (E10-T5) — no IG credential is in the container's environment. **`streams.yaml` is
   `0644`, not `0600`:** the collector reads it itself, as the image's own user (uid 10001), through a read-only mount
   that keeps the host's owner and mode — at `0600` it cannot be read and the collector refuses to start. It holds no
   secret by rule (a field the stream model does not know refuses the file, and so does a second document after `---`),
   and `/etc/tradebench` stays `0700`. The `.env` files are read by
   compose, as root, so they stay `0600`.
6. **Release.** On your Mac: `git tag v0.1.0 && git push origin v0.1.0`. GitHub Actions builds and tests on ARM and
   publishes `ghcr.io/amfshr/tradebench-market-data:v0.1.0` (the Release workflow; a few minutes). The first time,
   either make the package public in GitHub's package settings, or log the box in to GHCR once with a classic
   token that has only `read:packages` (paste it at the prompt, never on the command line):
   ```
   docker login ghcr.io -u <your GitHub username> --password-stdin
   ```
7. **Stop the local collector** on your Mac *before* the box starts: two collectors on one IG key is a second
   Lightstreamer connection on the shared key, and the advisory lock cannot see across two databases. The minutes
   between are a gap the box's first heal fills from IG's history.
8. **Deploy.** On the box: `/opt/tradebench/deploy/deploy.sh v0.1.0`, then watch it:
   `docker compose -f /opt/tradebench/deploy/compose.prod.yaml logs -f market-data`. You want `capturing to the
   configured database (migrated; advisory lock held)`, `daily job: heal, then archive to the configured bucket`,
   `dead-man ping on`, and the stream's `CONNECTED:WS-STREAMING` — and no line starting `WARN ` or `ERROR ` (D37).
   `deploy.sh`'s "running" only means the container started: a collector that refuses its config exits and restarts in
   a loop, so the log decides — the `streams:` line, the lock and the connection, or a `FATAL:` naming what is wrong.
   No line names the database URL, the bucket or the IG account: those are `.env` values (G1). The deploy writes the running tag to `/opt/tradebench/deploy/.env`, so
   every later `docker compose` command on the box — this runbook's and the nightly dump's — finds the same image.

   **If Postgres's first start failed** (a typo in `postgres.env`, say), its role script never runs again on that
   volume — and Postgres comes back healthy on it, so the deploy can look fine. The sign is the collector's FATAL
   on password authentication, or a missing role `market_data_app`. Before any data exists, and only then, start
   the database afresh:
   `docker compose -f /opt/tradebench/deploy/compose.prod.yaml down -v`, fix the file, and deploy again.
9. **Prove the nightly dump once**, rather than waiting for 02:30:
   ```
   systemctl start tradebench-backup.service
   journalctl -u tradebench-backup --no-pager | tail     # no error; then `rclone ls "r2:$TRADEBENCH_BACKUP_BUCKET/postgres/market_data"` (backup.env loaded) shows it
   systemctl list-timers tradebench-backup.timer          # the next run, tonight
   ```
10. **The first day's check** (carried from E1-T6, which could only fake it): the first archive lands in R2 with
    its checksum accepted. R2 verifies `x-amz-checksum-sha256` on upload, so the day's `archive` row `succeeded` in
    `job_runs`, and its two Parquet files listed under the archive's key prefix in the bucket, are the proof.

## 2. Every evening (until E9's digest — D30)

**The quick way (E1-T16, E10-T6):** Grafana's **Tradebench → Collector — overview** shows every key on one screen:
its state (running, backing off, parked, refused), restarts, its markets' last ticks, each process's heap, and the
metric series this service sends against the free tier's 10,000 — past 7,000 (orange), trim the children's runtime
metrics before adding a key (`deploy/grafana/README.md`). **Collector — lookup** picks a user, key or market for the
day's ticks, gaps, job runs and the heal; **Collector — operations** is one process's belt, calls and runtime. The five looks below are the long way, and the record of truth.

Five looks, two minutes. Field Manual chapter 11 §8 has the queries; on the box, open SQL with:
```
docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec postgres psql -U market_data_reader -d market_data
```
1. **healthchecks.io** — the collector's check green (and the dump's, if you made it).
2. **The heartbeat line** — `docker compose … logs --tail 3 market-data`: ticks climbing, `dropped=0`, `sinkFailures=0`.
3. **`capture_status`** — `updated_at_utc` within two minutes, `stream_state` `connected_streaming`.
4. **The day's `job_runs`** — yesterday's `heal` (and `archive`) rows `succeeded`; a missing row is the alarm.
5. **Grafana Cloud** — a glance at the JVM's memory and the log stream for anything loud.

## 3. Every week — the host (D34 R8)

```
df -h /                       # disk: well under 80% (a full DAX year is ~10 GB)
free -m                       # memory: the collector capped at 1 GB, Postgres beside it
docker system df              # images: prune old releases with `docker image prune -a` when it grows
ls /var/run/reboot-required   # present: an update (often the kernel) waits for a reboot
```

**Updates and reboots.** Security updates install themselves (`unattended-upgrades`, from `provision.sh`); the rest,
and any reboot they need, are by hand — **on a weekend**, when the markets are closed and the heal covers the minute
or so the collector is down. Every container restarts with the box (`restart: unless-stopped`).

```
tmux new -s upgrade           # an apt run that survives a dropped session — reattach: tmux attach -t upgrade
apt update && apt upgrade -y
reboot                        # only at a root@tradebench-prod prompt — check it is the box, not the Mac
```

- **Always inside `tmux`.** Upgrading `tailscale` restarts it and drops every SSH session over it, mid-upgrade
  (2026-10-31): the session falls back to the Mac's shell without saying so, and the box can be left with Tailscale
  stopped — reachable by nobody, the collector still capturing.
- **Locked out:** the Hetzner Cloud console (the server's `>_ Console`), as `root`, with the root password kept in
  Proton Pass (if it is lost: the server's Rescue tab → Reset root password; nothing restarts). Then
  `dpkg --configure -a && apt upgrade -y && systemctl restart tailscaled && tailscale status`, and check
  `ssh root@tradebench-prod` works from the Mac before any reboot.
- **No release upgrades in place** (`do-release-upgrade`): the box stays on Ubuntu 24.04 LTS (Alex, 2026-10-31;
  supported to 2029). When it has to move, rebuild — a fresh box from `provision.sh`, the last dump restored (§6),
  `deploy.sh`, the old box retired.

## 4. Rolling back

```
/opt/tradebench/deploy/rollback.sh          # the tag before the current one
/opt/tradebench/deploy/deploy.sh v0.1.0     # or any tag, by name
```
A deploy that fails part-way puts the box back on the release it replaced and says so; the rollback target is
untouched, so `rollback.sh` still means the release before the running one.
A release only ever adds Flyway migrations, so an older collector runs against a newer schema only if no
migration broke it — check the release notes before rolling back across a migration. **Never below `v0.2.5`:** an
earlier collector archives outside the lake's `user=…/` folders, where the mirror and the restore never look — fix
forward instead. **Across `v0.3.0`** (E10-T4, T5): `v0.3.0` reads the streams from `/etc/tradebench/streams/streams.yaml`
and runs the launcher, which needs no `TRADEBENCH_KEY`; a release before it reads `/etc/tradebench/streams.yaml`, takes its
key from `TRADEBENCH_KEY` and its credentials from `keys/platform-demo.env` as an env file — rolling back below `v0.3.0`,
first copy `streams/streams.yaml` back to `/etc/tradebench/streams.yaml`, set `TRADEBENCH_STREAMS_FILE` to it and put
`TRADEBENCH_KEY='platform-demo'` back in `market-data.env`. **Across `v0.2.6`** (E10-T10, D44): from `v0.2.6` the collector refuses `TRADEBENCH_SINK`, and
`v0.2.5` requires it — rolling back from `v0.2.6` to `v0.2.5`, put `TRADEBENCH_SINK='db'` back in
`/etc/tradebench/market-data.env` first. **From `v0.3.0` straight to `v0.2.5`** (the box skipped `v0.2.6`): both of the
above — the `.pre-v030` copy of `market-data.env` kept at that deploy holds them all
(`docs/operations/2026-12-27-v0.3.0-deploy.md`, the way back).

## 5. Rotating a secret

Edit the value in `/etc/tradebench/<file>.env`, then restart the one service that reads it:
`docker compose -f /opt/tradebench/deploy/compose.prod.yaml up -d market-data`. For the IG password, the R2 key,
the Grafana token or the ping URL that is all. **A database role's password** changes in Postgres too — the env
file is read only at the volume's first start. `\password` prompts for it, so the new value never lands in the
shell's history or the process list:
```
docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec postgres psql -U postgres -d market_data
market_data=# \password market_data_app
```
Then put the same value in both env files and restart `market-data`.

### Adding or removing a key (E10-T5)

The launcher runs one collector a key the streams name, and looks at `streams/streams.yaml` every 30 s. To add a key: write
its credentials to `/etc/tradebench/keys/<key>.env` (`chown 10001`, `chmod 600` — the form of `deploy/env/key.example.env`,
the live key's `IG_LIVE_*`), then add its streams (`key: <key>`, a raised `version` where a stream changes). Within 30 s:
`launcher: <key> started as <instance>-<key>`, then that child's own boot lines, each tagged `[<instance>-<key>]`. A key
named with no env file is one `ERROR launcher: <key> has no env file` line, and one the launcher cannot read — the folder
or the file not the image user's, `0700`/`0600` — one `ERROR launcher: <key>'s env file cannot be read` line; the other
keys run on, and the next look after the fix starts it. A key's name is plain — letters, digits, `.`, `_`, `-`, at most 64
— or the streams file is refused. To remove a key, take its streams out: `launcher: stopping <key>` and its child drains and stops
(its last day still healed and archived — E10-T4). A key whose owner or environment changes is restarted; its markets
change in place. A child that crashes is restarted after 5 s, doubling to 5 minutes (an `ERROR launcher: <key> exited …
restarted in …` line each time) — the other keys never notice. A collector that IG refuses — its credentials or account
rejected, or a setting it refuses — exits 78 and is **parked** — not on the back-off (a rejected login retried risks the key,
broker playbook §1.6): one `ERROR launcher: <key> was refused …` line, its collector's `FATAL: the collector could not
start — …` line above it naming the setting, and the dead-man ping quiet. Fix the key's file or its stream and the next
look starts it; a fix made at IG (an account re-enabled, an API key turned back on) is tried again within a day, or at
once by restarting the container; a refused setting from `market-data.env` itself needs the container recreated anyway
(`deploy.sh` or `docker compose up -d`). A streams file a collector refuses at its start is a crash, not a refusal — it
is read again on the back-off. The heartbeat's `launcher: N running, restarts=R` line says
the rest. The dead-man ping is the launcher's alone, and it is sent only while every key the streams name has its
collector running and none has crashed in the last five minutes — so a refused key or a crash loop goes quiet and the
healthchecks.io check alerts, while one crash does not (its period and grace make six minutes).

### Adding or removing a market (in place — E10-T4)

The markets are the `markets` of the key's streams in `/etc/tradebench/streams/streams.yaml` (E10-T3; at most 20 a key
across its streams — IG allows 40 subscriptions a connection, two a market). The running collector re-reads the file every
30 s and changes its markets **in place**: an added market subscribed on the live connection, a removed one unsubscribed,
the others never touched — no restart, no lost ticks. Edit the stream and **raise its `version`** (a markets change with
the version unchanged is refused), then watch the log:
```
docker compose -f /opt/tradebench/deploy/compose.prod.yaml logs -f market-data | grep -E 'streams:|MARKET_'
```
Within 30 s, `streams: applied in place — 1 market added [<epic>], 0 removed []`. A refused edit — invalid, the version not
raised, or the key's owner or environment changed (a restart-level change: restart the container for those) — is one
`ERROR streams: … refused; the running markets are kept` line and a `streams_refused` row; fix the file, and the next look
applies it. Then check:
- the operations dashboard's *Ticks per minute, by market* shows the new market within a minute of its trading hours;
- the next morning, the new market's `heal` and `archive` rows in `job_runs`, and its folder
  `user=<id>/feed=<feed>/market=<epic>/date=<day>` in the archive bucket (the lake layout, E10-T9). The heal never asks IG
  for minutes before a market's first record, nor for minutes before it was added.
Removing a market stops its capture; its daily jobs still heal and archive its removal day the next night (owed only up to
the instant it left) — read from its `market_removed` row, so a restart in between loses nothing. Its data stays. A quarantined market is retried on its own — after an hour, doubling,
at most once a day (`market_released` rows) — so a quarantine no longer needs a restart to clear.

## 6. Restoring from a dump

A dump holds everything but the ticks' rows (D39); the ticks come back from the Parquet archive in a second step.
**Before restoring, check the archive is current.** `pg_restore --clean` empties the `ticks` table, so any tick the
archive does not hold is lost. On the box:

```
docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec -T postgres psql -U postgres -d market_data -c \
  "SELECT DISTINCT ON (covers_date) covers_date, status FROM job_runs WHERE job_name = 'archive'
   ORDER BY covers_date DESC, started_utc DESC LIMIT 7"
```

Every day up to yesterday should read `succeeded` (its latest run). If an archive has been failing, don't restore yet: run the daily job until
it catches up (or, if only bars or events need repairing and the `ticks` table itself is intact, restore from a
`pg_restore -l` list with the `TABLE DATA public ticks` line removed, which leaves the box's ticks as they are). Then,
with `backup.env` loaded (`set -a; . /etc/tradebench/backup.env; set +a`) — its remote `r2` reaches the backup bucket
only (E10-T9); step 2 reaches the archive bucket with the collector's own archive key:

```
# 1 — the dump: schema, bars, events, gaps, job runs (seconds)
rclone ls "r2:$TRADEBENCH_BACKUP_BUCKET/postgres/market_data/daily"
rclone copyto "r2:$TRADEBENCH_BACKUP_BUCKET/postgres/market_data/daily/market_data-<day>.dump" /tmp/restore.dump
docker compose -f /opt/tradebench/deploy/compose.prod.yaml stop market-data
docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec -T postgres \
    pg_restore -U postgres -d market_data --clean --if-exists < /tmp/restore.dump

# 2 — the ticks, from the lake (about a minute a month of DAX; NASDAQ is ~5×): the archive key, in a subshell
( set -a; . /etc/tradebench/market-data.env; set +a
  RCLONE_CONFIG_LAKE_TYPE=s3 RCLONE_CONFIG_LAKE_PROVIDER=Cloudflare RCLONE_CONFIG_LAKE_NO_CHECK_BUCKET=true \
  RCLONE_CONFIG_LAKE_ENDPOINT="$TRADEBENCH_ARCHIVE_ENDPOINT" RCLONE_CONFIG_LAKE_ACCESS_KEY_ID="$TRADEBENCH_ARCHIVE_ACCESS_KEY_ID" \
  RCLONE_CONFIG_LAKE_SECRET_ACCESS_KEY="$TRADEBENCH_ARCHIVE_SECRET_ACCESS_KEY" \
  rclone copy "lake:$TRADEBENCH_ARCHIVE_BUCKET" /var/backups/tradebench/lake --include 'user=*/**' )
docker compose -f /opt/tradebench/deploy/compose.prod.yaml run --rm --no-deps -e TRADEBENCH_KEY=platform-demo \
    -e JAVA_OPTS=-Xmx512m -v /var/backups/tradebench/lake:/lake:ro --entrypoint /opt/market-data-service/bin/reload-ticks \
    market-data /lake IX.D.DAX.DAILY.IP <14 days before today> <last archived day>
docker compose -f /opt/tradebench/deploy/compose.prod.yaml start market-data
```

It runs in the collector's image with the collector's settings — `market-data.env` and the mounted `streams.yaml`, whose
stream for the key named (`-e TRADEBENCH_KEY=…`, the key whose market it is) names the user it reloads for; its heap is
given, since the container's own `JAVA_OPTS` is the launcher's (an invalid streams file refuses it
too); naming its own entrypoint skips
the OpenTelemetry agent, so a restore's lines never pass for the collector's in Grafana. `reload-ticks` prints a line a day — archived, inserted, now in the database — and exits non-zero naming any day that
came back short; run it again safely (a tick already there is skipped). One market per run. **Reload the window only:**
Postgres keeps 14 days of ticks (D46) — a day reloaded older than that is pruned again the next wake once it checks
against its file, so reloading it only costs time; older days are read from the lake with DuckDB. **What a restore cannot
bring back:** ticks after the last archived day — up to the dump's 02:30 on the dump's day are in neither copy (D39's
accepted cost), and everything after the dump was taken. The heal refills those minutes as bars, up to seven days
back (Field Manual chapter 12); ticks have no history at IG.

**Drilled 2026-11-22** (E1-T17), on the Mac in a throwaway Postgres 16 with production's 2026-11-22 dump and the
mirrored archive: the dump restored without its ticks' rows in under a second (schema V6, 35,562 bars, 447 events);
`reload-ticks` brought back 31 archived days, 4,493,329 ticks, in 75 seconds, every day whole; and the result matched
a full restore of the same dump day by day — every day's count and every tick's time and prices identical.
**Drilled again 2026-11-26 on the first tick-free dump** (production's 2026-11-26 02:30 dump, 0.86 MB where the full
ones had reached 38.8 MB): restored as it is, it held no tick rows and the `ticks` table with its three indexes, 40,078
bars and 500 events; `reload-ticks` then brought back 35 archived days, 5,189,075 ticks, in 94 seconds, every day whole.
**And step 2 run on production itself, 2026-12-13** (E1-T17's last evidence): the archive copied to the box and
`reload-ticks` run through `docker compose run` exactly as above, over 2026-10-16..2026-12-11 — 49 days, every one
whole, 0 inserted (every tick already present), exit 0. The box-side commands work where a real restore would run them.

A whole-box failure is faster from Hetzner's daily backup: restore the server from the console, then check the
collector came back (§2).

## 7. When something is wrong

| You see | It means | Do |
|---|---|---|
| healthchecks.io alarming, the box unreachable | the box or its network is down | Hetzner's console: status, the server's console, a reboot; the restart policy brings the stack back |
| alarming, the box up, the container restarting | the collector exits (`FEED_DEAD`, a config refusal) | `logs market-data` — the `FATAL:` line says why; a config refusal names the variable |
| an `ERROR jobs: prune … failed — its N ticks kept: …` line (a `failed` `prune` row) | a day past the 14-day window could not be checked against its archived file, so its ticks stay | the line says which check: no manifest row (the day was never archived, and is now past the window the archive accepts — its ticks stay and the line repeats daily until someone decides: keep them, or export the day by hand and delete it; ask before deleting), the file could not be fetched (the archive key needs read access as well as write), its digest or its count differs (the lake's file is suspect — compare it with the home mirror before anything else). It retries on the jobs' back-off; nothing is deleted until every check passes |
| a `job_runs` row `failed` | a heal or an archive failed | its `detail` says why (`error`) and, for a heal that failed part-way, what it had already healed and spent; it retries on its own (1 h, then doubling) — act only if it keeps failing |
| a `WARN ` or `ERROR ` line — on the console, or in the operations dashboard's *Warnings and errors* panel | the collector said something needs a look (D37) | read the line — it names what failed; an `ERROR ` is work lost or not recoverable on its own, a `WARN ` something degraded that the collector is riding out |
| no `job_runs` row for yesterday | the daily job never ran | the collector was down past 00:10 UTC, or the jobs thread died (an `ERROR jobs runner died` line, repeated every heartbeat) — restart the collector; the job catches up |
| a `MARKET_QUARANTINED` in the operations dashboard's *Problems* panel (and a `WARN belt` line) | IG refused one market's subscription while another market streamed: the belt unsubscribed that market alone | its ticks stop until the belt retries it — after an hour, doubling, at most once a day (a `MARKET_RELEASED` row each time, E10-T4); no restart, which would cost every market its ticks. Read the rejection's reason (the row's `code`/`message`): a bad epic belongs out of the streams file; IG's passing word clears on the retry. The heal backfills its bars, never its ticks |
| `sinkFailures` above 0 | Postgres blinked and the sink held through it | nothing, if `written` caught up; the episode is a `sink_failure` row |
