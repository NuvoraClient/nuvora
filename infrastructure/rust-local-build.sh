#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if ! command -v cargo >/dev/null; then
  export PATH="${CARGO_HOME:-$HOME/.cargo}/bin:$PATH"
fi
if [[ -z ${CONTAINER_ENGINE:-} ]] && ! command -v docker >/dev/null; then
  export CONTAINER_ENGINE=podman
fi
features=()
if [[ -z ${OPENSSL_DIR:-}${OPENSSL_INCLUDE_DIR:-} ]] && ! pkg-config --exists openssl 2>/dev/null; then
  # Only this local build uses the locked source fallback. Alpine links its distribution libraries.
  features=(--features local-openssl)
fi
cargo build --locked -p nuvora-server "${features[@]}"
exec bash infrastructure/rust-local.sh "$@"
