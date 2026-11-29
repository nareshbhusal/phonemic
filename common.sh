# Shared by pc-mic.sh and pc-speaker.sh. Source it; do not run it.

CONF_DIR="${XDG_CONFIG_HOME:-$HOME/.config}/phonemic"
SECRET_FILE="$CONF_DIR/secret"
HOST_FILE="$CONF_DIR/last_host"
SECRET=""

need() {
  command -v "$1" >/dev/null 2>&1 || { echo "Missing '$1'. Try: $2" >&2; exit 1; }
}

# Password for network mode: $PHONEMIC_SECRET, else the saved file, else ask once
# and save it (mode 600).
load_secret() {
  SECRET="${PHONEMIC_SECRET:-}"
  if [ -z "$SECRET" ] && [ -r "$SECRET_FILE" ]; then
    SECRET="$(head -n1 "$SECRET_FILE")"
  fi
  if [ -z "$SECRET" ]; then
    if [ ! -t 0 ]; then
      echo "No password. Set PHONEMIC_SECRET or put it in $SECRET_FILE" >&2
      return 1
    fi
    IFS= read -rsp "PhoneMic network password (the one set in the app): " SECRET
    echo
    [ -n "$SECRET" ] || return 1
    mkdir -p "$CONF_DIR" && ( umask 077; printf '%s\n' "$SECRET" > "$SECRET_FILE" )
    echo "Saved to $SECRET_FILE (delete that file to be asked again)."
  fi
}

save_host() {
  mkdir -p "$CONF_DIR" && printf '%s\n' "$1" > "$HOST_FILE"
}

sha_hex() {
  printf '%s' "$1" | sha256sum | cut -d' ' -f1
}

# Succeeds if HOST:PORT answers with the PhoneMic banner. Sends nothing, so the
# password is never offered to a host that is not the phone.
probe_host() {
  timeout 1.5 bash -c '
    exec 3<>"/dev/tcp/$0/$1" || exit 1
    read -r -t 1 line <&3 || exit 1
    case "$line" in PHONEMIC1\ *) exit 0 ;; esac
    exit 1' "$1" "$2" 2>/dev/null
}
export -f probe_host

# Likely addresses for the phone, best guess first:
#  - the one that worked last time
#  - the default gateway (the phone, when the phone is the hotspot)
#  - clients of a NetworkManager hotspot on this laptop
#  - anything in the neighbour table
candidates() {
  [ -s "$HOST_FILE" ] && head -n1 "$HOST_FILE"
  ip -4 route show default 2>/dev/null |
    awk '{ for (i = 1; i < NF; i++) if ($i == "via") print $(i + 1) }'
  cat /var/lib/NetworkManager/dnsmasq-*.leases 2>/dev/null | awk '{ print $3 }'
  ip -4 neigh show 2>/dev/null |
    awk '$NF != "FAILED" && $NF != "INCOMPLETE" { print $1 }'
}

# Last resort: try every address on the local /24 networks, in parallel.
scan_for_phone() {
  local port="$1"
  command -v ip >/dev/null 2>&1 || return 1
  ip -4 -o addr show scope global 2>/dev/null | awk '{ print $4 }' |
    while IFS=/ read -r addr pfx; do
      [ "${pfx:-0}" -ge 24 ] || continue
      seq 1 254 | sed "s/^/${addr%.*}./"
    done |
    xargs -P 64 -I{} bash -c 'probe_host "$1" "$2" && echo "$1"' _ {} "$port" |
    head -n1
}

# Prints the phone's address, or fails.
find_phone() {
  local port="$1" h
  for h in $(candidates | grep -E '^[0-9]+(\.[0-9]+){3}$' | awk '!seen[$0]++'); do
    if probe_host "$h" "$port"; then
      echo "$h"
      return 0
    fi
  done
  echo "Not at a known address; scanning the local network..." >&2
  h="$(scan_for_phone "$port")"
  if [ -n "$h" ]; then
    echo "$h"
    return 0
  fi
  return 1
}

# Opens fd 3 to the phone and completes the password handshake.
# Returns 0 on success, 2 if the phone rejected the password, 1 otherwise.
# Run it inside a subshell: it leaves fd 3 open for the caller.
net_open() {
  local host="$1" port="$2" banner nonce ok
  { exec 3<>"/dev/tcp/$host/$port"; } 2>/dev/null || return 1
  if ! read -r -t 3 banner <&3; then
    exec 3>&-
    return 1
  fi
  case "$banner" in
    PHONEMIC1\ *) ;;
    *) exec 3>&-; return 1 ;;
  esac
  nonce="${banner#PHONEMIC1 }"
  if ! printf '%s\n' "$(sha_hex "$nonce:$SECRET")" >&3; then
    exec 3>&-
    return 1
  fi
  if ! read -r -t 5 ok <&3 || [ "$ok" != "OK" ]; then
    exec 3>&-
    return 2
  fi
  return 0
}
