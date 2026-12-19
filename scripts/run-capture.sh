#!/usr/bin/env bash
# A local capture run into the configured database (compose: docker compose up -d postgres). Reads secrets from .env at repo root — never committed.
# TRADEBENCH_DEBUG=1 suspends the JVM on port 5005 for an IntelliJ Remote JVM Debug attach.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ ! -f .env ]]; then
  echo "No .env at repo root — copy .env.example, fill it in (single-quote the password)." >&2
  exit 1
fi
set -a; source .env; set +a
for var in TRADEBENCH_INSTANCE TRADEBENCH_STREAMS_FILE TRADEBENCH_KEY TRADEBENCH_DB_URL TRADEBENCH_DB_USER TRADEBENCH_DB_PASSWORD; do
  [[ -n "${!var:-}" ]] || { echo "Missing $var in .env" >&2; exit 1; }
done
# The key's environment, its markets and its owner are the streams file's (E10-T3); the collector checks the rest at start.
debug_flag=""
[[ "${TRADEBENCH_DEBUG:-}" == "1" ]] && debug_flag="--debug-jvm"
# shellcheck disable=SC2086 — debug_flag is empty or a single option, splitting is intended
exec ./gradlew --console=plain -q :market-data-service:run $debug_flag
