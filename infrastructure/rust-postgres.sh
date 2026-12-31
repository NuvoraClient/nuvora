#!/usr/bin/env bash
# Run a command against a private, disposable PostgreSQL 18 instance.
set -euo pipefail
if (( !$# )); then echo "Supply a command to run" >&2; exit 2; fi
if [[ ${1##*/} == nuvora-server || ( ${1##*/} == cargo && ${2:-} == run ) ]]; then
  echo "This runner deletes its database on exit. Use npm run server for a persistent library." >&2
  exit 2
fi
engine=${CONTAINER_ENGINE:-docker}
name=nuvora-rust-$(openssl rand -hex 10)
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
settings=()
if [[ ${NUVORA_QUERY_STATS:-} == 1 ]]; then settings+=(-c shared_preload_libraries=pg_stat_statements); fi
if [[ ${NUVORA_EXPLAIN:-} == 1 && "$*" == 'node tests/browse-benchmark.ts' ]]; then
  settings+=(-c session_preload_libraries=auto_explain -c auto_explain.log_min_duration=1
    -c auto_explain.log_analyze=on -c auto_explain.log_buffers=on -c auto_explain.log_timing=off)
  explain=yes
fi
id=$("$engine" run -d --name "$name" -p 127.0.0.1::5432 -e POSTGRES_PASSWORD \
  -e POSTGRES_DB=nuvora_test docker.io/library/postgres:18 "${settings[@]}")
work=$(mktemp -d)
cleanup() {
  "$engine" rm -fv "$id" >/dev/null
  rm -rf -- "$work"
}
trap cleanup EXIT
for i in {1..60}; do
  if "$engine" exec "$id" pg_isready -h 127.0.0.1 -U postgres -d nuvora_test >/dev/null; then break; fi
  sleep 1
done
"$engine" exec "$id" pg_isready -h 127.0.0.1 -U postgres -d nuvora_test
port=$("$engine" port "$id" 5432/tcp | head -1)
export NUVORA_TEST_PG_CONTAINER="$id"
export NUVORA_TEST_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$port/nuvora_test"
export NUVORA_DATABASE_URL="$NUVORA_TEST_DATABASE_URL" NUVORA_HOME="$work"
export NUVORA_MEDIA_KEY=$(openssl rand -hex 32)
unset POSTGRES_PASSWORD NUVORA_ORIGIN NUVORA_SETUP_CODE
export NUVORA_HOST=127.0.0.1
"$@"
if [[ ${explain:-} == yes ]]; then
  # Extract only plan counters from the synthetic browse fixture. Exclude SQL and bind values.
  "$engine" logs "$id" 2>&1 | awk '
    /^[ \t]*(-[>] +)?([[:alpha:] ]*Scan (on|using) |Buffers: shared|Rows Removed by |Workers Launched:)/ {
      print substr($0,1,140); seen=1
    }
    END {exit !seen}'
fi
