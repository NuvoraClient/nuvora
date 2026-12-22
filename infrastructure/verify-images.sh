#!/usr/bin/env bash
set -euo pipefail
# Validate both saved images before the first registry write.
for arch in amd64 arm64; do
  test -s "notices-$arch.txt"
  test -s "server-$arch.spdx.json"
  docker load -i "$arch.tar"
  image="nuvora-server:$arch"
  test "$(docker image inspect "$image" --format '{{.Os}}/{{.Architecture}}')" = "linux/$arch"
  test "$(docker image inspect "$image" --format '{{index .Config.Labels "org.opencontainers.image.revision"}}')" = "$GITHUB_SHA"
done
