#!/usr/bin/env bash
# The nightly dump (E1-T7, D34 R4; D39): pg_dump from the Postgres container — every table but the ticks — compressed (custom format), copied to
# the backup bucket with rclone, under postgres/<database>/ (E10-T9: a folder per engine and database, so a second database
# sits beside this one); every Sunday's also kept as a weekly. Retention: dailies older than 8 days and weeklies older
# than 29 days are deleted. Run by tradebench-backup.timer; needs /etc/tradebench/backup.env.
set -euo pipefail
cd "$(dirname "$0")"
set -a; . /etc/tradebench/backup.env; set +a
: "${TRADEBENCH_BACKUP_BUCKET:?}"
day=$(date -u +%F)
db=market_data
to="r2:$TRADEBENCH_BACKUP_BUCKET/postgres/$db"
dump="/var/backups/tradebench/$db-$day.dump"
mkdir -p /var/backups/tradebench
trap 'rm -f "$dump"' EXIT
# the ticks stay out: the Parquet archive holds them, and a restore reloads them from it (D39, bin/reload-ticks)
docker compose -f compose.prod.yaml exec -T postgres pg_dump -U postgres -Fc --exclude-table-data=ticks "$db" > "$dump"
[ -s "$dump" ] || { echo "backup: the dump is empty — refusing to upload it" >&2; exit 1; }
rclone copyto "$dump" "$to/daily/$db-$day.dump"
if [ "$(date -u +%u)" = 7 ]; then
    rclone copyto "$dump" "$to/weekly/$db-$day.dump"
fi
rclone delete --min-age 8d "$to/daily"
rclone delete --min-age 29d "$to/weekly"
echo "backup: postgres/$db/daily/$db-$day.dump ($(stat -c %s "$dump") bytes) uploaded"
if [ -n "${TRADEBENCH_BACKUP_PING_URL:-}" ]; then
    curl -fsS -m 10 --retry 3 "$TRADEBENCH_BACKUP_PING_URL" > /dev/null || echo "backup: ping failed" >&2
fi
