#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
exec bash infrastructure/rust-fixtures.sh node tests/android.ts "$@"
