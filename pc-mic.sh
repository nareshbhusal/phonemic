#!/usr/bin/env bash
# PC side of the phone microphone: receives the phone's mic stream and exposes
# it as a PulseAudio input called "PhoneMic", and keeps it as the default input
# while this script runs.
set -u

usage() {
  cat <<'E'
usage: pc-mic.sh [--usb | --net | --host IP] [--no-pin]

  (default)   USB if the phone is attached through adb, otherwise the network
  --usb       connect through adb (USB cable, or adb over Wi-Fi)
  --net       connect over the network; the phone is found automatically
  --host IP   connect over the network to this address (implies --net)
  --no-pin    do not change the default input device

Network mode needs the same password as in the app. You are asked for it once
and it is saved to ~/.config/phonemic/secret (or set PHONEMIC_SECRET).
E
}

HERE="$(cd "$(dirname "$0")" && pwd)"
PORT=5000
RATE=44100          # must match SAMPLE_RATE in MicService.java
NAME=phonemic
FIFO="${XDG_RUNTIME_DIR:-/tmp}/phonemic.fifo"   # per-user directory, mode 0700
PIN=1               # keep PhoneMic as the default input; --no-pin turns this off
MODE=auto
HOST="${PHONEMIC_HOST:-}"
[ -n "$HOST" ] && MODE=net
WATCH_PID=""
PREV_SOURCE=""

while [ $# -gt 0 ]; do
  case "$1" in
    --usb) MODE=usb ;;
    --net) MODE=net ;;
    --host)
      [ $# -ge 2 ] || { echo "--host needs an address" >&2; exit 1; }
      HOST="$2"; MODE=net; shift ;;
    --no-pin) PIN=0 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown option: $1 (try --help)" >&2; exit 1 ;;
  esac
  shift
done

# shellcheck source=common.sh
. "$HERE/common.sh"
need pactl "sudo apt install pulseaudio-utils"

if [ "$MODE" = auto ]; then
  if command -v adb >/dev/null 2>&1 && adb get-state >/dev/null 2>&1; then
    MODE=usb
  else
    MODE=net
  fi
fi

if [ "$MODE" = usb ]; then
  need adb "sudo apt install adb"
  if ! adb get-state >/dev/null 2>&1; then
    echo "adb sees no phone. Turn on USB debugging, plug in, accept the prompt, check 'adb devices'." >&2
    echo "Or use the network instead: $0 --net" >&2
    exit 1
  fi
  adb forward "tcp:$PORT" "tcp:$PORT" >/dev/null || exit 1
  echo "Connection: USB (adb)"
else
  load_secret || exit 1
  echo "Connection: network${HOST:+ (host $HOST)}"
fi

# Create the virtual input once per login session.
if pactl list short sources | awk '{print $2}' | grep -qx "$NAME"; then
  # Already loaded (earlier run): feed the FIFO it was loaded with.
  loaded="$(pactl list short modules | awk -v n="source_name=$NAME" \
    '$2 == "module-pipe-source" && index($0, n) { print; exit }' |
    sed -n 's/.*[ \t]file=\([^ \t]*\).*/\1/p')"
  [ -n "$loaded" ] && FIFO="$loaded"
else
  # The two servers disagree about the FIFO: PulseAudio creates it itself and
  # fails if the file already exists, while PipeWire's PulseAudio layer (the
  # default from Ubuntu 22.10) needs it to exist already. So prepare it for the
  # server we detect, and if that load fails try the other way once.
  load_pipe_source() {
    pactl load-module module-pipe-source \
      source_name="$NAME" file="$FIFO" format=s16le rate="$RATE" channels=1 \
      source_properties=device.description=PhoneMic >/dev/null 2>&1
  }
  make_fifo()  { [ -p "$FIFO" ] || { rm -f "$FIFO"; mkfifo -m 600 "$FIFO"; }; }
  clear_fifo() { rm -f "$FIFO"; }
  if pactl info | grep -q '^Server Name:.*PipeWire'; then
    first=make_fifo; second=clear_fifo
  else
    first=clear_fifo; second=make_fifo
  fi
  $first
  if ! load_pipe_source; then
    $second
    load_pipe_source || { echo "Could not create the PhoneMic input (pactl load-module module-pipe-source failed)." >&2; exit 1; }
  fi
fi

# ---- keeping PhoneMic as the default input ----------------------------------
default_source() {
  # `pactl get-default-source` does not exist in the PulseAudio on Ubuntu 20.04.
  pactl info | sed -n 's/^Default Source: //p'
}

pin_once() {
  if [ "$(default_source)" != "$NAME" ]; then
    pactl set-default-source "$NAME" 2>/dev/null
  fi

  # Move recording streams that sit on a real input to PhoneMic. Streams on a
  # monitor source (e.g. the speaker bridge in pc-speaker.sh) are left alone,
  # and streams that refuse to be moved (pavucontrol's level meters) just fail.
  local srcs id src name
  srcs="$(pactl list short sources)"
  pactl list short source-outputs | while read -r id src _; do
    name="$(printf '%s\n' "$srcs" | awk -v i="$src" '$1 == i { print $2; exit }')"
    case "$name" in
      "$NAME"|*.monitor) ;;
      *) pactl move-source-output "$id" "$NAME" 2>/dev/null ;;
    esac
  done
}

watch_pin() {
  pin_once
  # Re-pin when the default changes, a new input appears, or a new recording
  # stream starts. A stream you move by hand afterwards is left where you put it.
  pactl subscribe | while read -r line; do
    case "$line" in
      *" on server"*|*"'new' on source"*) pin_once ;;
    esac
  done
}

STREAM_PID=""
cleanup() {
  trap '' INT TERM
  echo
  if [ -n "$STREAM_PID" ]; then
    pkill -P "$STREAM_PID" 2>/dev/null   # cat / parec of the running stream
    kill "$STREAM_PID" 2>/dev/null
  fi
  if [ -n "$WATCH_PID" ]; then
    pkill -P "$WATCH_PID" 2>/dev/null
    kill "$WATCH_PID" 2>/dev/null
  fi
  if [ -n "$PREV_SOURCE" ]; then
    pactl set-default-source "$PREV_SOURCE" 2>/dev/null
    echo "Default input restored to: $PREV_SOURCE"
  fi
  echo "Stopped. The PhoneMic input stays loaded; remove it with:"
  echo "  pactl list short modules | awk '/module-pipe-source/ {print \$1}' | xargs -r -n1 pactl unload-module"
  exit 0
}
trap cleanup INT TERM

if (( PIN )); then
  prev="$(default_source)"
  case "$prev" in
    ""|"$NAME"|*.monitor) ;;
    *) PREV_SOURCE="$prev" ;;
  esac
  watch_pin &
  WATCH_PID=$!
  echo "Pinning PhoneMic as the default input (recording streams on other inputs are moved to it)."
  echo "Run with --no-pin to leave your input settings alone."
fi

# Runs in a subshell: connects and copies the phone's audio into the FIFO until
# the connection ends. bash's built-in /dev/tcp, so no netcat is needed.
stream_once() {
  if [ "$MODE" = usb ]; then
    { exec 3<>"/dev/tcp/127.0.0.1/$PORT"; } 2>/dev/null || return 1
  else
    net_open "$1" "$PORT" || return $?
  fi
  cat <&3 > "$FIFO"
}

echo "Open the PhoneMic app and tap Start microphone. Ctrl+C to stop."

host="$HOST"
warned=0
pw_warned=0
while true; do
  if [ "$MODE" = net ] && [ -z "$host" ]; then
    (( warned == 0 )) && echo "Looking for the phone on the network..."
    host="$(find_phone "$PORT")"
    if [ -z "$host" ]; then
      if (( warned == 0 )); then
        echo "Phone not found. Is the app open with the microphone started and network mode on, on the same network? Retrying..."
        warned=1
      fi
      sleep 3
      continue
    fi
    echo "Found the phone at $host"
    save_host "$host"
    warned=0
  fi

  start=$SECONDS
  ( stream_once "$host" ) &
  STREAM_PID=$!
  wait "$STREAM_PID"
  rc=$?
  if (( rc == 2 )); then
    if (( pw_warned == 0 )); then
      echo "The phone rejected the password. It must match the one set in the app. Retrying..."
      [ -f "$SECRET_FILE" ] && echo "(Saved password: $SECRET_FILE. Delete it to be asked again.)"
      pw_warned=1
    fi
    sleep 4
  elif (( SECONDS - start < 2 )); then
    pw_warned=0
    if (( warned == 0 )); then
      echo "Waiting for the app (is the microphone started on the phone?)..."
      warned=1
    fi
    # Forget a discovered address so the next attempt looks again.
    [ "$MODE" = net ] && [ -z "$HOST" ] && host=""
  else
    warned=0
  fi
  sleep 1
done
