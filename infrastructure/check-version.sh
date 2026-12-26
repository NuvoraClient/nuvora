#!/usr/bin/env bash
set -euo pipefail
version=$(node -p "require('./package.json').version")
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+-beta\.[0-9]+$ ]]
test "$version" = "$(node -p "require('./package-lock.json').version")"
test "$version" = "$(node -p "require('./package-lock.json').packages[''].version")"
grep -Fq "versionName = \"$version\"" apps/android/app/build.gradle.kts
grep -Fq "\"Nuvora Android/$version\"" apps/android/app/src/main/java/dev/nuvora/player/Connect.kt
grep -Fq "title: \"Nuvora Server\", version: \"$version\"" server/app.ts
grep -Fxq "# Nuvora $version" docs/beta.md
grep -Fxq "# NUVORA_IMAGE=ghcr.io/nuvoraclient/nuvora-server:$version" .env.example
if [[ $# -gt 0 ]]; then
  test "$1" = release
  test "$GITHUB_EVENT_NAME" = workflow_dispatch
  test "$GITHUB_REPOSITORY" = NuvoraClient/nuvora
  test "$GITHUB_REF" = refs/heads/main
  test "$GITHUB_SHA" = "$(git rev-parse HEAD)"
  # Only exit status 2 means the exact tag is absent. Fail closed on network errors.
  if git ls-remote --exit-code --refs origin "refs/tags/v$version" >/dev/null; then
    echo "Tag v$version already exists. Choose a new version." >&2
    exit 1
  else
    test "$?" -eq 2
  fi
fi
printf '%s\n' "$version"
