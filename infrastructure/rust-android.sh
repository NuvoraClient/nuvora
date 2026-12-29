#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
host=$(rustc -vV | sed -n 's/^host: //p')
cargo build --locked --target "$host" --features nuvora-providers/android-fixture -p nuvora-server
export NUVORA_RUST_BINARY="$PWD/target/$host/debug/nuvora-server"
bash infrastructure/rust-postgres.sh node tests/android.ts --rust "$@"
