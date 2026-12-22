#!/usr/bin/env bash
set -euo pipefail
version=$(node -p "require('./package.json').version")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+-beta\.[0-9]+$ ]]
test "$version" = "$(node -p "require('./package-lock.json').packages[''].version")"
grep -Fq "versionName = \"$version\"" apps/android/app/build.gradle.kts
grep -Fq "title: \"Nuvora Server\", version: \"$version\"" server/app.ts
grep -Fxq "# Nuvora $version" docs/beta.md
grep -Fxq "# NUVORA_IMAGE=ghcr.io/nuvoraclient/nuvora-server:$version" .env.example
if [[ "${1:-}" == publish ]]; then
  test "$GITHUB_REPOSITORY" = NuvoraClient/nuvora
  test "$GITHUB_REF" = "refs/tags/v$version"
  test "$GITHUB_SHA" = "$(git rev-parse HEAD)"
  test "$(git cat-file -t "$GITHUB_REF")" = tag
  test "$(git rev-parse "$GITHUB_REF^{commit}")" = "$GITHUB_SHA"
  test "$(git for-each-ref --format='%(contents:subject)' "$GITHUB_REF")" = "SHIELD-Commit: $GITHUB_SHA"
  test "$GITHUB_REF_PROTECTED" = true
fi
printf '%s\n' "$version"
