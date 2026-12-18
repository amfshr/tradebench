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
   cp key.example.env /etc/tradebench/keys/platform-demo.env && cp streams.example.yaml /etc/tradebench/streams.yaml
   chmod 600 /etc/tradebench/*.env /etc/tradebench/keys/*.env && chmod 644 /etc/tradebench/streams.yaml
   nano /etc/tradebench/market-data.env   # and the others
   ```
   The role passwords in `postgres.env` must match `TRADEBENCH_DB_PASSWORD` and `TRADEBENCH_DB_MIGRATE_PASSWORD`
   in `market-data.env`. Pick a new `TRADEBENCH_INSTANCE` name for the box. The key's IG credentials go in
   `keys/platform-demo.env`; what it streams — owner, environment, markets — in `streams.yaml` (E10-T3). **`streams.yaml` is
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

**The quick way (E1-T16):** Grafana's **Tradebench → Collector — operations** dashboard shows the heartbeat,
ticks per minute, drops and errors, the belt, and warnings and errors on one screen; **Collector — domain**
shows the day's job runs and the heal. The five looks below are the long way, and the record of truth.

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
migration broke it — check the release notes before rolling back across a migration.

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

### Adding or removing a market (E10-T2; until E10-T4 changes markets in place)

The markets are fixed at startup: the `markets` of the key's streams in `/etc/tradebench/streams.yaml` (E10-T3; at most 20
a key across its streams — IG allows 40 subscriptions a connection, two a market). Edit the stream — and raise its
`version` — then restart the container, **not** `up -d` (the streams file is a mount, and `up -d` sees no change in it, so
it leaves the old process running on the old markets):
```
docker compose -f /opt/tradebench/deploy/compose.prod.yaml restart market-data
```
Every stream is checked at startup: an invalid one stops the start, naming the stream and the rule, and the old process is
already gone — so read the edit back before restarting, keep the `logs market-data` window open, and look for the
`streams:` line with the new count. **The
restart costs every market its ticks for those seconds, and ticks cannot be recovered** (the heal refills whole
minutes of bars, never ticks) — choose a quiet moment for the markets already streaming. Then check:
- the operations dashboard's *Ticks per minute, by market* shows the new market within a minute of its trading hours;
- the next morning, the new market's `heal` and `archive` rows in `job_runs`, and its folder
  `user=<id>/feed=<feed>/market=<epic>/date=<day>` in the archive bucket (the lake layout, E10-T9). The heal never asks IG
  for minutes before a market's first record.
Removing a market stops its capture and its daily jobs, so the day of the restart — its last captured day — is never
healed or archived. So remove it on a day it does not trade (a Saturday), after the 00:10 UTC jobs have worked its
last trading day: first confirm that day's `heal` and `archive` rows in `job_runs` succeeded (a failed one may still
be retrying). Its data stays. A market named twice in a stream, or a stream with none, is refused at startup.

### Moving a box onto the streams file (E10-T3 — once, with the release that carries it)

The release before it and this one cannot share an env file: the old one needs `TRADEBENCH_USER`, `_EPICS`,
`_IG_ENV` and `IG_DEMO_*` in `market-data.env`, and the new one refuses the first three. So **keep the old file**, and
put it back before any rollback across the move.
```
cp -p /etc/tradebench/market-data.env /etc/tradebench/market-data.env.pre-e10t3   # the way back (see below)
install -d -m 0700 /etc/tradebench/keys
nano /etc/tradebench/keys/platform-demo.env   # the four IG_DEMO_* lines, moved from market-data.env
cp /opt/tradebench/deploy/env/streams.example.yaml /etc/tradebench/streams.yaml && nano /etc/tradebench/streams.yaml
chmod 600 /etc/tradebench/keys/platform-demo.env && chmod 644 /etc/tradebench/streams.yaml
nano /etc/tradebench/market-data.env
```
In `streams.yaml`, the markets `TRADEBENCH_EPICS` named. In `market-data.env`, **delete** `TRADEBENCH_EPICS`,
`TRADEBENCH_USER`, `TRADEBENCH_IG_ENV` and the four `IG_DEMO_*` lines (the collector refuses to start while any of the
first three is set — one source of truth), and add `TRADEBENCH_STREAMS_FILE='/etc/tradebench/streams.yaml'` and
`TRADEBENCH_KEY='platform-demo'`. Then deploy, and watch `logs market-data`: a `streams:` line before the lock says how
many markets the key streams, for how many streams.

Keep a copy of the moved file as well (`cp -p /etc/tradebench/market-data.env /etc/tradebench/market-data.env.e10t3`),
so a second attempt is a copy, not the edits again — and never re-run the block above from the top once `streams.yaml`
holds your markets: its `cp` would overwrite them with the example's.

**The deploy's own signal is the `streams:` line, not `deploy.sh`'s "running".** `deploy.sh` says running once the
container starts, even if the collector then refuses its config and the container restarts in a loop. So after the
deploy, read `logs market-data`: a `streams:` line, the lock, `CONNECTED:WS-STREAMING` — or a `FATAL:` naming what is
wrong. The way back depends on how it went:

- **`deploy.sh` failed and put the old tag back itself** (it says so — compose refused, e.g. the key's env file or
  `streams.yaml` missing). The old tag is now running on the moved `market-data.env` and cannot start on it. Put the old
  file back and recreate the container — `up -d`, not `restart`: a restart keeps the environment the container was
  created with. **Not** `rollback.sh`: a failed deploy never became the current release, so its rollback target is
  the release *before* the old one.
  ```
  cp -p /etc/tradebench/market-data.env.pre-e10t3 /etc/tradebench/market-data.env
  docker compose -f /opt/tradebench/deploy/compose.prod.yaml up -d market-data
  ```
- **`deploy.sh` said running, but there is no `streams:` line** (the collector refused — a `FATAL:` says why), **or you
  roll back later:** the new release is current, so `rollback.sh` targets the old one:
  ```
  cp -p /etc/tradebench/market-data.env.pre-e10t3 /etc/tradebench/market-data.env
  /opt/tradebench/deploy/rollback.sh
  ```

Either way the key file and `streams.yaml` can stay where they are: the old compose file reads only `market-data.env`.
To try again, copy `market-data.env.e10t3` back over `market-data.env` and deploy. Once the new release has run a day,
delete both copies — the `.pre-e10t3` one holds the IG credentials too.

### Moving the archive into the lake layout (E10-T9 — once, with the release that carries it)

*As run on 2026-12-18 (Alex): into a **new archive bucket** — the old one copied across as it is (`rclone copy`, keys
unchanged), the collector pointed at the new one at the deploy, the steps below run there, and the old bucket deleted
whole once verified; the evening's checklist is `docs/operations/2026-12-17-v0.2.5-lake-move.md`.*

From that release the archiver writes `user=<id>/feed=<feed>/market=<epic>/date=<day>/` (`ticks.parquet`,
`bars_1m.parquet`), and the dumps go to **their own bucket**. The archive's older days move once, by a command in the image
that copies each object inside the bucket, reads the copy back and checks its SHA-256 against the `archives` row, and only
then points the row at it — it deletes nothing, and a second run skips what moved.

1. **In Cloudflare, before the deploy:** create the backup bucket, and an API token read-write on it alone. Put both in
   `/etc/tradebench/backup.env` (`TRADEBENCH_BACKUP_BUCKET`, `RCLONE_CONFIG_R2_ACCESS_KEY_ID`, `…_SECRET_ACCESS_KEY`). The
   nightly dump goes there from the next night. The old `dumps/` in the archive bucket does **not** age out by itself —
   `backup.sh`'s retention now prunes the backup bucket only — so it is deleted by hand in step 6. Give the Mac's
   read-only token read on the backup bucket too, and add `TRADEBENCH_BACKUP_BUCKET` to
   `~/.config/tradebench/r2-readonly.env`.
2. **Deploy** the release as usual. Its first archive (00:10 UTC) writes the new layout.
3. **Move the older days** — a dry run first, then the run. **Only while no archive can land:** after the daily jobs
   have finished, finished well before the next 00:10 UTC, and with no failed `heal` or `archive` waiting to retry (a
   retry, or a heal that finally succeeds, re-archives its day). A re-archive the move sees is refused, not copied over —
   but one landing in the instant between its look and its copy would be, so this guard is what keeps the record whole.
   First this must return **no rows** (the latest run of each market-day, every job, the last 8 days):
   ```
   docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec -T postgres psql -U postgres -d market_data -c \
     "SELECT * FROM (SELECT DISTINCT ON (job_name, user_id, source_id, instrument_id, covers_date)
        job_name, instrument_id, covers_date, status FROM job_runs
        WHERE job_name IN ('heal', 'archive') AND covers_date >= current_date - 8
        ORDER BY job_name, user_id, source_id, instrument_id, covers_date, started_utc DESC) latest
      WHERE status <> 'succeeded'"
   ```
   Then:
   ```
   docker compose -f /opt/tradebench/deploy/compose.prod.yaml run --rm --no-deps \
       --entrypoint /opt/market-data-service/bin/relayout-archive market-data --dry-run
   docker compose -f /opt/tradebench/deploy/compose.prod.yaml run --rm --no-deps \
       --entrypoint /opt/market-data-service/bin/relayout-archive market-data
   ```
   Each line names an object's old and new key; the last says how many moved and how many were already in place. A
   mismatch stops it loud, that row untouched — run it again once the cause is known. **After any
   rollback to an earlier release, run it again** (the earlier archiver writes the old layout).
4. **Check every row moved** — this must print `0` before anything is deleted:
   ```
   docker compose -f /opt/tradebench/deploy/compose.prod.yaml exec -T postgres psql -U postgres -d market_data -tAc \
     "SELECT count(*) FROM archives WHERE kind <> 'pg_dump' AND object_key NOT LIKE 'user=%'"
   ```
   Then the restore drill (§6, step 2 only, into the box's own database — a tick already there is skipped) over the new
   layout, every day whole; then `scripts/r2-mirror.sh` on the Mac.
5. **Only when step 4 printed `0` and the drill passed**, delete the old keys — `platform/…` in the archive bucket — by
   hand, once, with the collector's archive key: the dry run lists what would go, then the delete.
   ```
   ( set -a; . /etc/tradebench/market-data.env; set +a
     export RCLONE_CONFIG=/dev/null RCLONE_CONFIG_LAKE_TYPE=s3 RCLONE_CONFIG_LAKE_PROVIDER=Cloudflare \
       RCLONE_CONFIG_LAKE_NO_CHECK_BUCKET=true RCLONE_CONFIG_LAKE_ENDPOINT="$TRADEBENCH_ARCHIVE_ENDPOINT" \
       RCLONE_CONFIG_LAKE_ACCESS_KEY_ID="$TRADEBENCH_ARCHIVE_ACCESS_KEY_ID" \
       RCLONE_CONFIG_LAKE_SECRET_ACCESS_KEY="$TRADEBENCH_ARCHIVE_SECRET_ACCESS_KEY"
     rclone delete --dry-run "lake:$TRADEBENCH_ARCHIVE_BUCKET/platform" )
   ```
   Read the list — every path starts `platform/`, none `user=` — then run the same block with `--dry-run` removed.
6. **Once the backup bucket holds a week of dailies and a Sunday's weekly** (about eight days after step 1), delete the
   old dumps from the archive bucket: the same block with `/dumps` in place of `/platform` (every listed path starts
   `dumps/`). From then the archive bucket holds the lake alone.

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
docker compose -f /opt/tradebench/deploy/compose.prod.yaml run --rm --no-deps \
    -v /var/backups/tradebench/lake:/lake:ro --entrypoint /opt/market-data-service/bin/reload-ticks \
    market-data /lake IX.D.DAX.DAILY.IP <first archived day> <last archived day>
docker compose -f /opt/tradebench/deploy/compose.prod.yaml start market-data
```

It runs in the collector's image with the collector's settings — `market-data.env`, the key's env file and the
mounted `streams.yaml`, whose stream for `TRADEBENCH_KEY` names the user it reloads for (an invalid streams file refuses it
too); naming its own entrypoint skips
the OpenTelemetry agent, so a restore's lines never pass for the collector's in Grafana. `reload-ticks` prints a line a day — archived, inserted, now in the database — and exits non-zero naming any day that
came back short; run it again safely (a tick already there is skipped). One market per run. **What a restore cannot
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
| a `job_runs` row `failed` | a heal or an archive failed | its `detail` says why (`error`) and, for a heal that failed part-way, what it had already healed and spent; it retries on its own (1 h, then doubling) — act only if it keeps failing |
| a `WARN ` or `ERROR ` line — on the console, or in the operations dashboard's *Warnings and errors* panel | the collector said something needs a look (D37) | read the line — it names what failed; an `ERROR ` is work lost or not recoverable on its own, a `WARN ` something degraded that the collector is riding out |
| no `job_runs` row for yesterday | the daily job never ran | the collector was down past 00:10 UTC, or the jobs thread died (a `FATAL: jobs runner died` line) — restart the collector; the job catches up |
| a `MARKET_QUARANTINED` in the operations dashboard's *Problems* panel (and a `WARN belt` line) | IG refused one market's subscription while another market streamed: the belt unsubscribed that market alone | its ticks stop until the collector restarts — a quarantine is never lifted inside a process; restart once the rejection's reason (the row's `code`/`message`) is understood. The heal backfills its bars, never its ticks |
| `sinkFailures` above 0 | Postgres blinked and the sink held through it | nothing, if `written` caught up; the episode is a `sink_failure` row |
