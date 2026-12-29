#!/usr/bin/env bash
# Keep the debug provider fixture binary separate from the normal server.
set -euo pipefail
cd "$(dirname "$0")/.."
host=$(rustc -vV | sed -n 's/^host: //p')
cargo build --locked --target "$host" --features nuvora-providers/test-fixture -p nuvora-server
export NUVORA_QUERY_STATS=1
export NUVORA_FIXTURE_BINARY="$PWD/target/$host/debug/nuvora-server"
exec bash infrastructure/rust-postgres.sh "$@"
