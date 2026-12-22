#!/usr/bin/env bash
# Build the same standalone deployment file for rehearsals and publication.
set -euo pipefail
out=${1:?Pass a new output directory}
version=$(bash infrastructure/check-version.sh)
image="ghcr.io/nuvoraclient/nuvora-server:$version"
mkdir "$out"
cp .env.example "$out/env.example"
sed -e "s|image: .*nuvora-server:local.*|image: $image|" -e '/^    build:$/,+2d' compose.yaml > "$out/compose.yaml"
grep -Fxq "    image: $image" "$out/compose.yaml"
if grep -Eq '^[[:space:]]+build:|nuvora-server:local' "$out/compose.yaml"; then exit 1; fi
