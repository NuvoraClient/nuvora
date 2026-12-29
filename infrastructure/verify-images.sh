#!/usr/bin/env bash
set -euo pipefail
# Validate both saved images before the first registry write. Extract metadata
# from stopped containers so the arm64 binary never runs on the amd64 publisher.
work=$(mktemp -d)
container=
cleanup() {
  if [[ -n "$container" ]]; then docker rm -v "$container" >/dev/null; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
for arch in amd64 arm64; do
  test -s "notices-$arch.txt"
  test -s "server-$arch.spdx.json"
  test -s "server-$arch.cdx.json"
  docker load -i "$arch.tar"
  image="nuvora-server:$arch"
  test "$(docker image inspect "$image" --format '{{.Os}}/{{.Architecture}}')" = "linux/$arch"
  test "$(docker image inspect "$image" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')" = "$GITHUB_SHA"
  container=$(docker create --network none --platform "linux/$arch" "$image")
  docker cp "$container:/srv/dist/web/THIRD_PARTY.txt" "$work/$arch.txt"
  docker cp "$container:/srv/rust-sbom.cdx.json" "$work/$arch.cdx.json"
  cmp "$work/$arch.txt" "notices-$arch.txt"
  cmp "$work/$arch.cdx.json" "server-$arch.cdx.json"
  docker rm -v "$container" >/dev/null
  container=
done
