#!/usr/bin/env bash
# Runs one gated IG demo probe or smoke (ig-client's @Tag("ig-demo") tests) with the demo credentials, then prints only
# its [probe] lines. Raw bodies land in ig-client/build/wire-capture/ (gitignored).
#   Usage: scripts/ig-demo-probe.sh <TestClassName>      e.g. scripts/ig-demo-probe.sh NasdaqMarketDetailsProbe
# Reads TRADEBENCH_IG_DEMO_ENV (default ~/.config/tradebench/ig-demo.env), which holds IG_DEMO_IDENTIFIER, _PASSWORD,
# _API_KEY and _ACCOUNT_ID — personal (G1), so none of them is here, and this prints none of them. The credentials live
# only in this script's process and the one Gradle it starts (--no-daemon: no daemon keeps them).
set -euo pipefail
cd "$(dirname "$0")/.."
[ $# -eq 1 ] || { echo "usage: scripts/ig-demo-probe.sh <TestClassName>" >&2; exit 2; }
env_file=${TRADEBENCH_IG_DEMO_ENV:-$HOME/.config/tradebench/ig-demo.env}
[ -r "$env_file" ] || { echo "ig-demo-probe: no readable env file at TRADEBENCH_IG_DEMO_ENV or ~/.config/tradebench/ig-demo.env" >&2; exit 2; }
set -a; . "$env_file"; set +a
export IG_SMOKE=1
log=ig-client/build/probe.log # gitignored, like the bodies
mkdir -p ig-client/build
status=0
./gradlew --no-daemon :ig-client:demoSmoke --tests "*$1" -i > "$log" 2>&1 || status=$?
grep '\[probe\]' "$log" || true
if [ "$status" -ne 0 ]; then
    echo "ig-demo-probe: $1 failed (exit $status) — see ig-client/build/reports/tests/demoSmoke/index.html" >&2
fi
exit "$status"
