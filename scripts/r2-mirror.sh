#!/usr/bin/env bash
# The lake's copy at home (B25, E1-T17; the lake layout E10-T9, D43): the R2 archive bucket's Parquet copied to this
# machine with a read-only token, then a line per archived day of each market. `copy`, never `sync`: nothing here is ever
# deleted because R2 dropped it — the dumps R2 retires stay too. Run by hand, before an analysis or a restore drill.
#   Usage: scripts/r2-mirror.sh [--dumps]      (--dumps: the database dumps as well, from the backup bucket)
# Reads TRADEBENCH_R2_ENV (default ~/.config/tradebench/r2-readonly.env), which holds the read-only remote
# RCLONE_CONFIG_R2RO_*, the archive bucket TRADEBENCH_ARCHIVE_BUCKET, the backup bucket TRADEBENCH_BACKUP_BUCKET (for
# --dumps) and the local folder TRADEBENCH_MIRROR_DIR — all personal (G1), so none of them is here. It prints none of them
# itself; an error rclone raises names the path it failed on. The lake lands in <mirror>/lake/user=…/feed=…/market=…/date=…/,
# the dumps in <mirror>/backups/postgres/<database>/{daily,weekly}/.
set -euo pipefail
cd "$(dirname "$0")/.."
env_file=${TRADEBENCH_R2_ENV:-$HOME/.config/tradebench/r2-readonly.env}
[ -r "$env_file" ] || { echo "r2-mirror: no readable env file at TRADEBENCH_R2_ENV or ~/.config/tradebench/r2-readonly.env" >&2; exit 2; }
set -a; . "$env_file"; set +a
: "${TRADEBENCH_ARCHIVE_BUCKET:?r2-mirror: TRADEBENCH_ARCHIVE_BUCKET is not set in the env file}"
: "${TRADEBENCH_MIRROR_DIR:?r2-mirror: TRADEBENCH_MIRROR_DIR is not set in the env file}"
if [ "${1:-}" = --dumps ]; then
    : "${TRADEBENCH_BACKUP_BUCKET:?r2-mirror: TRADEBENCH_BACKUP_BUCKET is not set in the env file — the dumps live there}"
fi
export RCLONE_CONFIG=/dev/null # the remote is the env file's RCLONE_CONFIG_R2RO_*; no config file to look for

# only the lake's folders: the bucket may still hold the old layout's keys until they are deleted (E10-T9)
rclone copy "r2ro:$TRADEBENCH_ARCHIVE_BUCKET" "$TRADEBENCH_MIRROR_DIR/lake" --include 'user=*/**'
if [ "${1:-}" = --dumps ]; then
    rclone copy "r2ro:$TRADEBENCH_BACKUP_BUCKET/postgres" "$TRADEBENCH_MIRROR_DIR/backups/postgres"
fi

summary="$(pwd)/scripts/analysis/archive-summary.sql"
for market in "$TRADEBENCH_MIRROR_DIR"/lake/user=*/feed=*/market=*/; do
    [ -d "$market" ] || continue
    feed=$(basename "$(dirname "$market")"); user=$(basename "$(dirname "$(dirname "$market")")")
    echo "== $(basename "$market" | sed 's/^market=//') (${feed#feed=}, user ${user#user=})"
    (cd "$market" && duckdb -no-agent -markdown < "$summary")
done
