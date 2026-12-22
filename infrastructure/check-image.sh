#!/usr/bin/env bash
# No published ports, shared volumes or operator credentials.
set -euo pipefail
engine=${CONTAINER_ENGINE:-docker}
image=${1:?Pass the image tag to test}
# The runtime needs Node and the Java SMB reader, without the builder's npm installation.
"$engine" run --rm --network none "$image" sh -ec '
  test "$(id -u):$(id -g)" = 1000:1000
  test -w /data/backups
  test -s /usr/local/LICENSE
  test -s /opt/nuvora-smb/NuvoraShare.class
  java -version
  node -e "require(\"node:assert\").match(process.version, /^v24[.]/)"
  if command -v npm >/dev/null; then exit 1; fi
'
prefix=nuvora-test-$(openssl rand -hex 8)
tmp=$(mktemp -d)
db=$prefix-db
app=$prefix-app
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
export NUVORA_MEDIA_KEY=$(openssl rand -hex 32)
export NUVORA_SETUP_CODE=$(openssl rand -hex 32)
"$engine" network create "$prefix" >/dev/null
cleanup(){
 "$engine" rm -fv "$app" "$db" >/dev/null 2>&1 || true
 "$engine" network rm "$prefix" >/dev/null
 rm -f "$tmp/fixture.ts" "$tmp/received.ts" "$tmp/test.dump"
 rmdir "$tmp"
}
trap cleanup EXIT
"$engine" run -d --name "$db" --network "$prefix" -e POSTGRES_PASSWORD -e POSTGRES_DB=test docker.io/library/postgres:18 >/dev/null
for i in {1..60}; do
 if "$engine" exec "$db" pg_isready -h 127.0.0.1 -U postgres -d test >/dev/null; then break; fi
 sleep 1
done
start(){
 export NUVORA_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$db/$1"
 "$engine" run -d --name "$app" --network "$prefix" -e NUVORA_DATABASE_URL -e NUVORA_MEDIA_KEY -e NUVORA_SETUP_CODE -e NUVORA_ORIGIN=http://127.0.0.1:8787 "${2:-$image}" >/dev/null
}
stop(){
 "$engine" stop "$app" >/dev/null
 "$engine" rm -v "$app" >/dev/null
}
start test "${PREVIOUS_IMAGE:-$image}"
ffmpeg -v error -f lavfi -i testsrc2=size=320x180:rate=24:duration=2 -c:v libx264 -f mpegts "$tmp/fixture.ts"
"$engine" cp "$tmp/fixture.ts" "$app:/tmp/fixture.ts"
"$engine" exec -i "$app" node --input-type=module < infrastructure/check-image.mjs
"$engine" cp "$app:/tmp/received.ts" "$tmp/received.ts"
ffmpeg -xerror -v error -i "$tmp/received.ts" -f null -
stop
"$engine" exec "$db" pg_dump -U postgres -Fc test >"$tmp/test.dump"
# Upgrade a populated database, then restore its pre-upgrade dump separately.
"$engine" exec "$db" psql -v ON_ERROR_STOP=1 -U postgres -d test -c "DELETE FROM sessions"
start test
"$engine" exec -i -e RESTORED=1 "$app" node --input-type=module < infrastructure/check-image.mjs
stop
"$engine" exec "$db" createdb -U postgres restored
"$engine" exec -i "$db" pg_restore -U postgres -d restored --exit-on-error --single-transaction <"$tmp/test.dump"
"$engine" exec "$db" psql -v ON_ERROR_STOP=1 -U postgres -d restored -c "DELETE FROM sessions"
start restored "${PREVIOUS_IMAGE:-$image}"
"$engine" exec -i -e RESTORED=1 "$app" node --input-type=module < infrastructure/check-image.mjs
