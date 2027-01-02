#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
engine=${CONTAINER_ENGINE:-docker}
image=${NUVORA_RUST_IMAGE:-nuvora-server:rust-candidate}
case "$(uname -sm)" in
  'Linux x86_64') arch=amd64 ;;
  'Linux aarch64') arch=arm64 ;;
  *) echo "Build on native Linux amd64 or arm64" >&2; exit 1 ;;
esac
flags=()
if [[ "$engine" == podman ]]; then flags+=(--format docker --layers); fi
if [[ -n ${GITHUB_SHA:-} ]]; then
  flags+=(--label "org.opencontainers.image.source=https://github.com/NuvoraClient/nuvora"
    --label "org.opencontainers.image.revision=$GITHUB_SHA")
fi
"$engine" build "${flags[@]}" -t "$image" -f infrastructure/Dockerfile .
test "$("$engine" image inspect --format '{{.Os}}/{{.Architecture}}' "$image")" = "linux/$arch"
container=$("$engine" create --network none "$image")
contents=$(mktemp)
trap '"$engine" rm -v "$container" >/dev/null; rm -f -- "$contents"' EXIT
"$engine" export "$container" | tar tf - >"$contents"
grep -q 'srv/dist/web/index.html$' "$contents"
grep -q 'srv/dist/web/THIRD_PARTY.txt$' "$contents"
if grep -Eq '(^|/)(node|npm|java|javac|sqlite3|libsqlite3[^/]*|node_modules|NuvoraShare.class)$' "$contents"; then exit 1; fi
test "$("$engine" inspect --format '{{.Config.User}}' "$container")" = "1000:1000"
mkdir -p dist
"$engine" cp "$container:/srv/dist/web/THIRD_PARTY.txt" "dist/notices-$arch.txt"
grep -Fq 'LibreSSL libcrypto' "dist/notices-$arch.txt"
"$engine" cp "$container:/srv/rust-sbom.cdx.json" dist/rust-sbom.cdx.json
test -s dist/rust-sbom.cdx.json
echo "Verified Linux $arch server runtime, user and inventory"
