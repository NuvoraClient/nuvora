#!/usr/bin/env bash
# Each beta 4 test file expects a new installation, including an empty audit log.
set -euo pipefail
cd "$(dirname "$0")/.."
run_workflow() {
  bash infrastructure/rust-postgres.sh env NUVORA_TEST_RUST=1 node --test \
    --test-name-pattern="$2" "tests/$1.test.ts"
}
run_workflow server 'connected workflow'
run_workflow profiles 'profiles separate'
run_workflow session-duration 'only opted-in'
run_workflow account-sync 'two installations'
run_workflow client-versions 'server declares'
