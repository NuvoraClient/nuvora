#!/usr/bin/env bash
# Only disposable containers, synthetic media and a single private network.
set -euo pipefail
cd "$(dirname "$0")/.."
engine=${CONTAINER_ENGINE:-docker}
image=${1:?Pass the image tag to test}
previous=${PREVIOUS_IMAGE:-$image}

prefix=nuvora-test-$(openssl rand -hex 8)
tmp=$(mktemp -d)
db=$prefix-db
app=$prefix-app
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
export NUVORA_MEDIA_KEY=$(openssl rand -hex 32)
export NUVORA_SETUP_CODE=$(openssl rand -hex 32)
"$engine" network create --internal "$prefix" >/dev/null
cleanup() {
  "$engine" rm -fv "$app" >/dev/null 2>&1 || true
  "$engine" rm -fv "$db" >/dev/null 2>&1 || true
  rm -rf -- "$tmp"
  "$engine" network rm "$prefix" >/dev/null
}
trap cleanup EXIT
# Inspect the exported filesystem from the host. Production has no shell.
test "$("$engine" image inspect -f '{{.Config.User}}' "$image")" = 1000:1000
"$engine" create --network none --name "$app" "$image" >/dev/null
"$engine" export "$app" | python3 -c '
import sys, tarfile
with tarfile.open(fileobj=sys.stdin.buffer, mode="r|") as archive:
    entries = {entry.name.removeprefix("./"): entry for entry in archive}
for path in ("data", "data/backups"):
    directory = entries[path]
    assert directory.isdir() and directory.uid == directory.gid == 1000
    assert directory.mode & 0o700 == 0o700
assert entries["data/backups"].mode & 0o077 == 0
assert entries["srv/server"].mode & 0o001
for path in ("srv/LICENSE", "srv/dist/web/THIRD_PARTY.txt", "lib/apk/db/installed", "etc/ssl/certs/ca-certificates.crt"):
    assert entries[path].size > 0
for path in entries:
    assert path.split("/")[-1] not in ("node", "npm", "java", "javac", "sqlite3", "busybox", "sh"), path
'
"$engine" rm -v "$app" >/dev/null
"$engine" run -d --name "$db" --network "$prefix" -e POSTGRES_PASSWORD -e POSTGRES_DB=test docker.io/library/postgres:18 >/dev/null
for _ in {1..60}; do
  if "$engine" exec "$db" pg_isready -h 127.0.0.1 -U postgres -d test >/dev/null; then break; fi
  sleep 1
done
ip=$("$engine" inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$db")
test -n "$ip"
exercise() {
  export NUVORA_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$ip/$1"
  "$engine" run -d --name "$app" --network "$prefix" -e NUVORA_DATABASE_URL -e NUVORA_MEDIA_KEY \
    -e NUVORA_SETUP_CODE -e NUVORA_ORIGIN=http://127.0.0.1:8787 "$2" >/dev/null
  # The test client shares loopback with the service. No test code or JS runtime in the image.
  "$engine" run -i --rm --network "container:$app" -e NUVORA_SETUP_CODE -e PHASE="$3" \
    -v "$tmp:/fixture" docker.io/library/node:24-bookworm-slim node --input-type=module < infrastructure/check-image.mjs
  if [[ "$2" == "$image" ]]; then "$engine" exec "$app" /srv/server healthcheck; fi
  "$engine" stop "$app" >/dev/null
  "$engine" rm -v "$app" >/dev/null
}
ffmpeg -v error -f lavfi -i testsrc2=size=320x180:rate=24:duration=2 -c:v libx264 -f mpegts "$tmp/fixture.ts"
exercise test "$previous" setup
ffmpeg -xerror -v error -i "$tmp/received.ts" -f null -
"$engine" exec "$db" pg_dump -U postgres -Fc test >"$tmp/test.dump"
exercise test "$image" upgrade
if [[ "$previous" != "$image" ]]; then
  "$engine" run --rm --network "$prefix" -e NUVORA_DATABASE_URL -e NUVORA_MEDIA_KEY "$image" /srv/server rollback-catalog
fi
exercise test "$previous" rollback
exercise test "$image" reupgrade
"$engine" exec "$db" createdb -U postgres restored
"$engine" exec -i "$db" pg_restore -U postgres -d restored --exit-on-error --single-transaction <"$tmp/test.dump"
exercise restored "$previous" restore
if [[ "$previous" != "$image" ]]; then
  "$engine" exec "$db" createdb -U postgres fresh
  exercise fresh "$image" setup
  ffmpeg -xerror -v error -i "$tmp/received.ts" -f null -
fi
