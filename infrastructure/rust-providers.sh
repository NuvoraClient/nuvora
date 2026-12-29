#!/usr/bin/env bash
# Isolated end-to-end tests. No host services or provider credentials required.
set -euo pipefail
cd "$(dirname "$0")/.."
name=nuvora-test-$(openssl rand -hex 8)
pg=docker.io/library/postgres:18
node=docker.io/library/node:24-bookworm-slim
samba=${NUVORA_TEST_SAMBA_IMAGE:-localhost/nuvora-test-samba:latest}
binary=${NUVORA_TEST_BINARY:-$PWD/target/debug/nuvora-server}
test -x "$binary"
podman network create --internal "$name" >/dev/null
cleanup(){
  podman rm --ignore -fv "$name-db" "$name-share" "$name-server" 2>/dev/null >/dev/null || true
  podman network rm "$name" >/dev/null
}
trap cleanup EXIT
export NUVORA_SETUP_CODE=$(openssl rand -hex 32)
export POSTGRES_PASSWORD=$(openssl rand -hex 16)
export NUVORA_MEDIA_KEY=$(openssl rand -hex 32)
podman run -d --name "$name-db" --network "$name" -e POSTGRES_PASSWORD -e POSTGRES_DB=nuvora_test "$pg" >/dev/null
podman run -d --name "$name-share" --network "$name" --tmpfs /media:rw,notmpcopyup --entrypoint sh "$samba" -ec '
  mkdir -p /media/series
  dd if=/dev/zero of=/media/series/clip.mp4 bs=8192 count=1 2>/dev/null
  echo skipped >/media/series/note.txt
  test "$(testparm -s --parameter-name="server signing" 2>/dev/null)" = required
  printf "fixture9\nfixture9\n" | smbpasswd -as viewer
  exec smbd -F --no-process-group' >/dev/null
ip(){ podman inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$1"; }
export NUVORA_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$(ip "$name-db")/nuvora_test"
export NUVORA_SMB_TEST_HOST=$(ip "$name-share")
test -n "$NUVORA_SMB_TEST_HOST" || { podman logs "$name-share"; exit 1; }
for _ in {1..60}; do
  if podman exec "$name-db" pg_isready -h 127.0.0.1 -U postgres >/dev/null; then break; fi
  sleep .25
done
podman run -d --name "$name-server" --network "$name" --user 65534:65534 \
  -v "$binary:/srv/server:ro" -e NUVORA_SETUP_CODE -e NUVORA_MEDIA_KEY -e NUVORA_DATABASE_URL \
  -e NUVORA_ORIGIN=http://127.0.0.1:8787 -e NUVORA_HOME=/tmp/nuvora --entrypoint /srv/server "$pg" >/dev/null
for _ in {1..60}; do
  if podman exec "$name-server" /srv/server healthcheck &>/dev/null; then break; fi
  sleep .25
done
podman run --rm --network "container:$name-server" -e NUVORA_SETUP_CODE -e NUVORA_SMB_TEST_HOST \
  -v "$PWD/tests/rust-providers.ts:/test.ts:ro" "$node" node /test.ts || {
  podman logs "$name-server" 2>&1 | tail -10
  exit 1
}
