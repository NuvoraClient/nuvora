#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
base="$HOME/.local/share/nuvora-shield-test"
if [[ -z ${CI:-} && ( -e "$base/instance" || -e "$base/accounts.json" || -e "$base/server" ) ]]; then
  exec bash infrastructure/library-server.sh test
fi
exec npm run test:isolated -- "$@"
