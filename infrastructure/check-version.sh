#!/usr/bin/env bash
set -euo pipefail
mode=${1:-check}
component=${2:-server}
gradle=apps/android/app/build.gradle.kts
case "$component" in
  server)
    version=$(node -p "require('./package.json').version")
    test "$version" = "$(node -p "require('./package-lock.json').version")"
    test "$version" = "$(node -p "require('./package-lock.json').packages[''].version")"
    grep -Fxq "version = \"$version\"" Cargo.toml
    test "$version" = "$(awk -F'"' '/^name = "nuvora-server"$/ {getline; print $2}' Cargo.lock)"
    grep -Fxq "export const serverVersion = \"$version\";" core/releases.ts
    grep -Fxq "# NUVORA_IMAGE=ghcr.io/nuvoraclient/nuvora-server:$version" .env.example
    ;;
  android)
    version=$(sed -nE 's/^ +versionName = "([^"]+)"$/\1/p' "$gradle")
    grep -Eq '^ +versionCode = [1-9][0-9]*$' "$gradle"
    grep -Eq 'buildConfigField\("int", "CONNECT_PROTOCOL", "[1-9][0-9]*"\)' "$gradle"
    ;;
  *) exit 1 ;;
esac
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-beta\.[0-9]+)?$ ]]
grep -Fxq "# Nuvora ${component^} $version" "docs/releases/$component.md"
if [[ "$mode" == release ]]; then
  test "$GITHUB_EVENT_NAME" = workflow_dispatch
  test "$GITHUB_REPOSITORY" = NuvoraClient/nuvora
  test "$GITHUB_REF" = refs/heads/main
  test "$GITHUB_SHA" = "$(git rev-parse HEAD)"
  if git ls-remote --exit-code --refs origin "refs/tags/$component-v$version" >/dev/null; then
    echo "Tag $component-v$version already exists. Choose a new version." >&2
    exit 1
  else
    test "$?" -eq 2
  fi
else
  test "$mode" = check
fi
printf '%s\n' "$version"
