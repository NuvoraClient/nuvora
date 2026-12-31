#!/usr/bin/env bash
# The real-data library has its own home, user service and Docker volume.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
base="$HOME/.local/share/nuvora-shield-test"
home="$base/server"
unit=nuvora-library.service
url=http://127.0.0.1:18787
action=${1:-start}
fail() { echo "$1" >&2; exit 1; }
case "$action" in start|restart|stop|test|picker|serve) ;; *) fail "Unknown server action." ;; esac
mkdir -p "$base"
[[ ! -L "$base" && -O "$base" && $(stat -c %a "$base") == 700 ]] || fail "The library home must be private (0700)."
# The parent command holds this lock until the service has started.
if [[ "$action" != serve ]]; then
  exec 8<"$base"
  flock -w 120 8 || fail "Another server command is still running."
fi
active() { systemctl --user is-active --quiet "$unit"; }
stop() {
  if active; then systemctl --user stop "$unit"; fi
}
if [[ "$action" == stop ]]; then
  stop
  echo "Stopped. Your library and accounts are saved."
  exit 0
fi

# A wired or Wi-Fi interface is selected locally. Never guess from a VPN,
# Docker bridge or a connected Android device.
lan=
if [[ -e "$base/lan-interface" ]]; then
  interface=$(cat "$base/lan-interface")
  lan=$(ip -4 -o address show dev "$interface" scope global primary 2>/dev/null |
    awk '{split($4, address, "/"); print address[1]}') ||
    fail "The configured LAN interface is unavailable."
  [[ "$lan" =~ ^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[0-1])\.) && "$lan" != *$'\n'* ]] ||
    fail "Select an interface with one private IPv4 address for the library."
fi

# Refuse to initialize an empty replacement when a key or the volume disappears.
if [[ -f "$base/instance" ]]; then
  cmp -s "$base/instance" "$home/instance" &&
    [[ -f "$home/volume" && -s "$home/media.key" && -s "$home/postgres.key" ]] ||
    fail "Server data is missing or changed. Restore the matching library home before starting."
  database="nuvora-local-$(cat "$base/instance")"
  docker volume inspect "$database" >/dev/null 2>&1 ||
    fail "Cannot find the saved database. Check Docker and the selected context."
elif [[ -e "$base/provision.done" || -e "$base/instance" ]]; then
  fail "Missing library identity. Restore the matching library home before starting."
elif [[ "$action" == test || "$action" == picker ]]; then
  fail "Start the persistent library with npm run server first."
fi
if [[ "$action" == serve ]]; then
  export NUVORA_RUST_HOME="$home" NUVORA_PORT=18787 CONTAINER_ENGINE=docker
  unset NUVORA_SETUP_CODE
  if [[ -f "$base/setup.key" ]]; then
    NUVORA_SETUP_CODE=$(cat "$base/setup.key")
    export NUVORA_SETUP_CODE
  fi
  exec bash infrastructure/rust-local.sh --release "$lan"
fi

# Both sockets must belong to the same server under our user service.
listeners_match() {
  local pid parent sockets
  sockets=$(ss -Hlnpt 'sport = :18787' | sed -nE 's/.* ([0-9.]+):18787 .*"nuvora-server",pid=([0-9]+),.*/\1 \2/p')
  pid=$(awk '$1=="127.0.0.1" {print $2}' <<< "$sockets")
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  parent=$(systemctl --user show --value -p MainPID "$unit")
  [[ "$parent" != 0 && $(ps -p "$pid" -o ppid= | tr -d ' ') == "$parent" ]] || return 1
  [[ $(awk -v pid="$pid" '$2==pid && $1!="127.0.0.1" {print $1}' <<< "$sockets") == "$lan" ]]
}
ready() {
  listeners_match && curl --noproxy '*' -fs --max-time 3 "$url/health" >/dev/null &&
    { [[ -z "$lan" ]] || curl --noproxy '*' -fs --max-time 4 "http://$lan:18787/api/status" >/dev/null; }
}
run_checks() {
  ready || fail "Nuvora is unreachable on a configured address on port 18787. Run npm run server first."
  [[ -f "$base/accounts.json" && ! -L "$base/accounts.json" ]] ||
    fail "Configure the private accounts file as described in docs/local-library.md."
  NODE_USE_ENV_PROXY=0 node tests/live-library.ts "$@" 3<"$base/accounts.json"
}
if [[ "$action" == picker ]]; then
  shift
  # Read only aggregate PostgreSQL counters from the verified local container.
  snapshot() {
    docker exec "$database" psql -U postgres -d nuvora -XAtq -c \
      "SELECT json_build_object('databaseBytes',pg_database_size(current_database()),'tempBytes',temp_bytes,
      'media',(SELECT count(*) FROM media),'pins',(SELECT count(*) FROM catalog_pins))
      FROM pg_stat_database WHERE datname=current_database()" 2>/dev/null
    docker exec "$database" sh -c 'grep -hE "^(usage_usec |anon |file |some |full )" /sys/fs/cgroup/cpu.stat /sys/fs/cgroup/memory.stat /sys/fs/cgroup/memory.pressure' 2>/dev/null
  }
  snapshot
  run_checks --picker "$@"
  snapshot
  exit
fi
if [[ "$action" == test ]]; then
  run_checks
  exit
fi

# A changed LAN address needs a fresh listener and updated relay URLs.
if [[ "$action" == start ]] && active && ! listeners_match; then
  action=restart
elif [[ "$action" == start && -n ${database:-} ]] && active && ! ready; then
  # Docker can remove the temporary container while the user service survives.
  running=$(docker ps -aq --filter "name=^/${database}$") ||
    fail "Could not verify the saved database container."
  if [[ -z "$running" ]]; then action=restart; fi
fi

if [[ "$action" == restart ]] || ! active; then
  if ! active && [[ -n $(ss -Hln 'sport = :18787') ]]; then
    fail "Port 18787 is already in use. The existing process was left alone."
  fi
  docker info >/dev/null 2>&1 || fail "Start Docker Engine and check your Docker permissions."
  if [[ -n "$lan" && ! -s "$base/setup.key" ]]; then
    openssl rand -hex 32 > "$base/setup.key"
  fi
  bash infrastructure/rust-local-build.sh --build-release
  if [[ ! -e "$base/instance" && ! -e "$home/instance" && -f "$base/accounts.json" ]]; then
    # Only the first start of a new installation may provision accounts.
    if [[ ! -s "$base/setup.key" ]]; then openssl rand -hex 32 > "$base/setup.key"; fi
    touch "$base/provision.pending"
  fi
  stop
  systemd-run --user --quiet --collect --unit="$unit" --working-directory="$PWD" \
    --property=KillMode=mixed --property=TimeoutStopSec=75s \
    /bin/bash "$PWD/infrastructure/library-server.sh" serve
fi
for _ in {1..300}; do
  if ready; then break; fi
  active || fail "Server startup failed. Inspect the private user service journal for nuvora-library."
  sleep 0.5
done
ready || fail "Server is still starting. Run npm run server again to check readiness."
if [[ ! -e "$base/instance" ]]; then cp "$home/instance" "$base/instance"; fi
if [[ -e "$base/provision.pending" ]]; then
  run_checks --provision
  mv "$base/provision.pending" "$base/provision.done"
fi
echo "Nuvora is running at $url"
if [[ -n "$lan" && -t 1 ]]; then
  echo "TV on the same LAN  http://$lan:18787"
fi
