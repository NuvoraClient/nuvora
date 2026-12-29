#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
engine=${CONTAINER_ENGINE:-docker}
image=${NUVORA_RUST_IMAGE:-nuvora-server:rust-candidate}
host=$(rustc -vV | sed -n 's/^host: //p')
case "$host" in
  x86_64-unknown-linux-gnu|aarch64-unknown-linux-gnu) ;;
  *) echo "Build on native Linux amd64 or arm64 with the GNU toolchain" >&2; exit 1 ;;
esac
npm run build:rust-web
target=${host%-gnu}-musl
cargo fetch --locked --target "$target"
context=$(mktemp -d)
trap 'rm -rf -- "$context"' EXIT
cp LICENSE Cargo.lock "$context/"
cp -r dist/rust-web "$context/web"
cp --parents -r Cargo.toml rust-toolchain.toml server/Cargo.toml server/src core/rust \
  packages/database/rust packages/database/migrations packages/iptv/rust packages/providers/rust \
  tests/fixtures/beta4/openapi.json "$context/"
cp infrastructure/Dockerfile.rust "$context/Dockerfile"
node infrastructure/rust-notices.mjs "$target" "$context/web/THIRD_PARTY.txt" dist/rust-sbom.cdx.json
format=()
if [[ $engine == podman ]]; then format=(--format docker --layers); fi
"$engine" build "${format[@]}" -t "$image" "$context"
container=$("$engine" create --network none "$image")
trap '"$engine" rm -v "$container" >/dev/null; rm -rf -- "$context"' EXIT
"$engine" export "$container" | tar tf - >"$context/contents"
grep -q 'srv/dist/rust-web/index.html$' "$context/contents"
grep -q 'srv/dist/rust-web/THIRD_PARTY.txt$' "$context/contents"
if grep -Eq '(^|/)(node|java|sqlite3|libsqlite3[^/]*)$' "$context/contents"; then exit 1; fi
test "$("$engine" inspect --format '{{.Config.User}}' "$container")" = "1000:1000"
echo "Verified candidate runtime files and user"
