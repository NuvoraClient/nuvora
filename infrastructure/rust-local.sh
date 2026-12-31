#!/usr/bin/env bash
# Persistent local development only. Never source .env or adopt the beta 4 home.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
engine=${CONTAINER_ENGINE:-docker}
home=${NUVORA_RUST_HOME:-${XDG_DATA_HOME:-$HOME/.local/share}/nuvora-rust}
source_dir=
maintenance=()
binary=target/debug/nuvora-server
export NUVORA_HOME="$home" NUVORA_HOST=127.0.0.1
unset NUVORA_ORIGIN NUVORA_TEST_DATABASE_URL NUVORA_ALSO_LOOPBACK
if [[ $# -ge 1 && $# -le 2 && $1 == --release ]]; then
  binary=target/release/nuvora-server
  if [[ -n ${2:-} ]]; then
    export NUVORA_HOST="$2" NUVORA_ORIGIN="http://$2:$NUVORA_PORT" NUVORA_ALSO_LOOPBACK=1
  fi
  shift "$#"
fi
if [[ $# == 2 && $1 == --from-pglite ]]; then
  source_dir=$(realpath -e "$2")
  test -f "$source_dir/database/PG_VERSION"
  test -f "$source_dir/media.key"
elif [[ ($# == 2 && $1 == recover-owner) || ($# == 3 && $1 == transfer-owner) ]]; then
  if [[ ! -f "$home/instance" || ! -f "$home/volume" ]]; then
    echo "An existing local installation is required." >&2
    exit 1
  fi
  maintenance=("$@")
elif (( $# )); then
  echo 'Usage: npm run dev [-- --from-pglite PATH | recover-owner OWNER | transfer-owner OWNER MEMBER]' >&2
  exit 2
fi
mkdir -p "$home"
if [[ -L "$home" || ! -O "$home" || $(stat -c %a "$home") != 700 ]]; then
  echo "Use an owner-only directory (0700) for NUVORA_RUST_HOME." >&2
  exit 1
fi
exec 9<"$home"
flock -n 9 || { echo "Local server is already running." >&2; exit 1; }
if [[ ! -e "$home/instance" ]]; then
  if [[ -n $(find "$home" -mindepth 1 -maxdepth 1 -print -quit) ]]; then
    echo "Use an empty server home. Existing files were left untouched." >&2
    exit 1
  fi
  if [[ -n $source_dir ]]; then
    key=$(cat "$source_dir/media.key")
    [[ $key =~ ^[a-fA-F0-9]{64}$ ]]
    printf '%s\n' "$key" >"$home/media.key"
    printf '%s\n' "$source_dir" >"$home/transfer.pending"
  else
    openssl rand -hex 32 >"$home/media.key"
  fi
  openssl rand -hex 32 >"$home/postgres.key"
  openssl rand -hex 12 >"$home/instance"
fi
id=$(cat "$home/instance")
[[ $id =~ ^[a-f0-9]{24}$ ]]
name=nuvora-local-$id
NUVORA_MEDIA_KEY=$(cat "$home/media.key")
POSTGRES_PASSWORD=$(cat "$home/postgres.key")
[[ $NUVORA_MEDIA_KEY =~ ^[a-fA-F0-9]{64}$ && $POSTGRES_PASSWORD =~ ^[a-f0-9]{64}$ ]]
export NUVORA_MEDIA_KEY POSTGRES_PASSWORD
if [[ -e "$home/transfer.pending" ]]; then
  if [[ -z $source_dir || $source_dir != "$(cat "$home/transfer.pending")" ]]; then
    echo "Repeat the transfer with the same offline copy." >&2
    exit 1
  fi
elif [[ -n $source_dir ]]; then
  echo "Transfer requires a new local installation." >&2
  exit 1
fi
if [[ ! -e "$home/volume" ]]; then
  "$engine" volume create "$name" >/dev/null
  touch "$home/volume"
fi
# Refuse a different container engine or a missing volume instead of silently
# creating an empty installation with the existing key.
"$engine" volume inspect "$name" >/dev/null
db=$("$engine" run -d --rm --name "$name" -p 127.0.0.1::5432 \
  -v "$name:/var/lib/postgresql" -e POSTGRES_PASSWORD -e POSTGRES_DB=nuvora \
  docker.io/library/postgres:18)
server=
cleanup() {
  if [[ -n $server ]]; then
    kill -TERM "$server" 2>/dev/null || true
    wait "$server" || true
  fi
  "$engine" stop --time 30 "$db" >/dev/null || true
  # Podman may return before --rm has released the volume and container name.
  for _ in {1..100}; do
    if ! "$engine" container inspect "$db" &>/dev/null; then break; fi
    sleep .1
  done
}
trap cleanup EXIT
trap 'exit 0' INT TERM
for _ in {1..60}; do
  if "$engine" exec "$db" pg_isready -h 127.0.0.1 -U postgres -d nuvora >/dev/null; then break; fi
  sleep 1
done
"$engine" exec "$db" pg_isready -h 127.0.0.1 -U postgres -d nuvora >/dev/null
port=$("$engine" port "$db" 5432/tcp | head -1)
export NUVORA_DATABASE_URL="postgresql://postgres:$POSTGRES_PASSWORD@$port/nuvora"
unset POSTGRES_PASSWORD
if [[ -n $source_dir ]]; then
  if [[ -d "$source_dir/backups" ]]; then
    test -z "$(find "$source_dir/backups" ! -type d ! -type f -print -quit)"
    mkdir -p "$home/backups"
    cp -R "$source_dir/backups/." "$home/backups/"
  fi
  node packages/database/transfer-pglite.ts "$source_dir"
  mv "$home/transfer.pending" "$home/transfer.complete"
fi
echo "Local server data in $home and PostgreSQL volume $name" >&2
if (( ${#maintenance[@]} )); then
  # Run in the foreground to preserve the terminal for hidden password prompts.
  target/debug/nuvora-server "${maintenance[@]}"
  exit
fi
"$binary" &
server=$!
wait "$server"
server=
