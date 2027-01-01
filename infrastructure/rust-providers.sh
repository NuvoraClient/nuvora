#!/usr/bin/env bash
# Isolated end-to-end tests. No host services or provider credentials required.
set -euo pipefail
cd "$(dirname "$0")/.."
name=nuvora-test-$(openssl rand -hex 8)
pg=docker.io/library/postgres:18
node=docker.io/library/node:24-bookworm-slim
samba=${NUVORA_TEST_SAMBA_IMAGE:-localhost/nuvora-test-samba:latest}
binary=${NUVORA_TEST_BINARY:-$PWD/target/debug/nuvora-server}
server=${NUVORA_TEST_IMAGE:-$pg}
mount=()
if [[ -z ${NUVORA_TEST_IMAGE:-} ]]; then
  test -x "$binary"
  mount=(-v "$binary:/srv/server:ro")
fi
network=()
if [[ " $* " == *" --ipv6 "* ]]; then network=(--ipv6); fi
podman network create --internal "${network[@]}" "$name" >/dev/null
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
  truncate -s 4294967296 /media/series/large.mkv
  printf nuvora >>/media/series/large.mkv
  echo skipped >/media/series/note.txt
  test "$(testparm -s --parameter-name="server signing" 2>/dev/null)" = required
  printf "fixture9\nfixture9\n" | smbpasswd -as viewer
  exec smbd -F --no-process-group' >/dev/null
ip(){ podman inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$1"; }
export NUVORA_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$(ip "$name-db")/nuvora_test"
export NUVORA_SMB_TEST_HOST=$(ip "$name-share")
if [[ " $* " == *" --ipv6 "* ]]; then
  address=$(podman inspect -f '{{range .NetworkSettings.Networks}}{{.GlobalIPv6Address}}{{end}}' "$name-share")
  test -n "$address"
  export NUVORA_SMB_TEST_HOST="[$address]"
fi
test -n "$NUVORA_SMB_TEST_HOST" || { podman logs "$name-share"; exit 1; }
for _ in {1..60}; do
  if podman exec "$name-db" pg_isready -h 127.0.0.1 -U postgres >/dev/null; then break; fi
  sleep .25
done
podman run -d --name "$name-server" --network "$name" --user 1000:1000 \
  "${mount[@]}" -e NUVORA_SETUP_CODE -e NUVORA_MEDIA_KEY -e NUVORA_DATABASE_URL \
  -e NUVORA_ORIGIN=http://127.0.0.1:8787 -e NUVORA_HOME=/tmp/nuvora --entrypoint /srv/server "$server" >/dev/null
for _ in {1..60}; do
  if podman exec "$name-server" /srv/server healthcheck &>/dev/null; then break; fi
  sleep .25
done
if [[ " $* " == *" --schedule "* ]]; then
  # Pause only the fixture's scheduled retry. A session insert needs a key
  # share lock on its profile while the publisher holds its writer lock.
  guide_db(){ podman exec -i "$name-db" psql -XAtq -v ON_ERROR_STOP=1 -U postgres -d nuvora_test "$@"; }
  guide_db <<'SQL'
CREATE TABLE login_checked(done boolean);
CREATE FUNCTION check_guide_writer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(82731);
  FOR i IN 1..150 LOOP
    IF EXISTS (SELECT FROM login_checked) THEN
      IF current_setting('statement_timeout')='0' THEN RAISE EXCEPTION 'unbounded guide publication'; END IF;
      RETURN NEW;
    END IF;
    PERFORM pg_sleep(0.1);
  END LOOP;
  RAISE EXCEPTION 'no concurrent login check';
END $$;
CREATE TRIGGER check_guide_writer BEFORE INSERT ON programmes FOR EACH ROW
  WHEN (NEW.title='Morning Retry') EXECUTE FUNCTION check_guide_writer();
SQL
  # Advance only the synthetic failed guide's retry time. The service still runs its normal timer.
  (
    for _ in {1..60}; do
      updated=$(podman exec "$name-db" psql -U postgres -d nuvora_test -Atq -c \
        "UPDATE connections SET lease=now()-interval '1 minute',guide_due=now()-interval '1 minute' WHERE kind='m3u' AND last_error IS NOT NULL AND guide_hours>0 AND refreshed IS NOT NULL RETURNING id;")
      if [[ -n "$updated" ]]; then break; fi
      sleep .5
    done
    for _ in {1..150}; do
      if [[ $(guide_db -c "SELECT 1 FROM pg_locks WHERE locktype='advisory' AND objid=82731 AND granted") == 1 ]]; then
        guide_db -c 'BEGIN; SELECT id FROM profiles FOR KEY SHARE NOWAIT; INSERT INTO login_checked VALUES(true); COMMIT' >/dev/null
        exit 0
      fi
      sleep .5
    done
    exit 1
  ) &
  retry=$!
fi
podman run --rm --network "container:$name-server" -e NUVORA_SETUP_CODE -e NUVORA_SMB_TEST_HOST \
  -v "$PWD/tests/rust-providers.ts:/test.ts:ro" "$node" node /test.ts "$@" || {
  podman logs "$name-server" 2>&1 | tail -10
  exit 1
}
if [[ -n ${retry:-} ]]; then wait "$retry"; fi
