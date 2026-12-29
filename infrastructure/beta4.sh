#!/usr/bin/env bash
# Materialize the published server-v0.2.0-beta.4 sources only for comparisons.
# No current server command, deployment or image needs the reference service.
set -euo pipefail
cd "$(dirname "$0")/.."
commit=d10573c91050700dc68e54d297a0f299f5eea07f
if ! git cat-file -e "$commit^{commit}" 2>/dev/null; then
  echo 'Missing beta 4 history. Run git fetch origin tag server-v0.2.0-beta.4 and retry.' >&2
  exit 1
fi
mkdir -p dist
ref=dist/beta4
if [[ -e "$ref" || -L "$ref" ]]; then
  if [[ -L "$ref" || ! -f "$ref/.nuvora-baseline" || $(cat "$ref/.nuvora-baseline") != "$commit" ]]; then
    echo "Refusing to overwrite $ref" >&2
    exit 1
  fi
  rm -rf -- "$ref"
fi
work=$(mktemp -d dist/.beta4.XXXXXXXX)
trap 'rm -rf -- "$work"' EXIT
git archive --format=tar "$commit" | tar -xf - -C "$work"
npm --prefix "$work" ci --ignore-scripts
npm --prefix "$work" run build
# The original module doesn't export its Zod schema. Expose it in a test-only
# sibling after building, leaving both the source and compiled server untouched.
cat "$work/server/archive.ts" > "$work/server/fixture-schema.ts"
printf '\nexport {archive};\n' >> "$work/server/fixture-schema.ts"
printf '%s\n' "$commit" > "$work/.nuvora-baseline"
mv -T "$work" "$ref"
echo "Prepared isolated beta 4 source at $commit"
