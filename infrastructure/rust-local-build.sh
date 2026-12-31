#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
base="$HOME/.local/share/nuvora-shield-test"
if (( $# == 0 )) && [[ -z ${NUVORA_RUST_HOME:-} && ( -e "$base/instance" || -e "$base/accounts.json" || -e "$base/server" ) ]]; then
  exec bash infrastructure/library-server.sh start
fi
if ! command -v cargo >/dev/null; then
  export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:$PATH"
fi
if [[ -z ${CONTAINER_ENGINE:-} ]] && ! command -v docker >/dev/null; then
  export CONTAINER_ENGINE=podman
fi
if [[ ${1:-} != recover-owner && ${1:-} != transfer-owner ]]; then
  # A new checkout can start with one command. Leave existing installs alone.
  if [[ ! -d node_modules ]]; then npm ci; fi
  npm run build:web
fi
features=()
if [[ -z ${OPENSSL_DIR:-}${OPENSSL_INCLUDE_DIR:-} ]] && ! pkg-config --exists openssl 2>/dev/null; then
  # Only this local build uses the locked source fallback. Alpine links its distribution libraries.
  features=(--features local-openssl)
fi
if [[ ${1:-} == --build-release ]]; then
  exec cargo build --locked --release -p nuvora-server "${features[@]}"
fi
cargo build --locked -p nuvora-server "${features[@]}"
exec bash infrastructure/rust-local.sh "$@"
