#!/usr/bin/env bash
# PC side of speaker mode: creates a virtual output called "PhoneSpeaker" and
# streams whatever is played to it to the phone, and keeps it as the default
# output while this script runs. Start the speaker in the app first.
set -u

usage() {
  cat <<'E'
usage: pc-speaker.sh [--usb | --net | --host IP] [--no-pin]

  (default)   USB if the phone is attached through adb, otherwise the network
  --usb       connect through adb (USB cable, or adb over Wi-Fi)
  --net       connect over the network; the phone is found automatically
  --host IP   connect over the network to this address (implies --net)
  --no-pin    do not change the default output device

Network mode needs the same password as in the app. You are asked for it once
and it is saved to ~/.config/phonemic/secret (or set PHONEMIC_SECRET).
E
}

HERE="$(cd "$(dirname "$0")" && pwd)"
PORT=5001
RATE=48000          # must match SAMPLE_RATE in SpeakerService.java
SINK=phonespk
MODULE_ID=""
PIN=1               # keep PhoneSpeaker as the default output; --no-pin turns this off
WATCH_PID=""
PREV_SINK=""
MODE=auto
HOST="${PHONEMIC_HOST:-}"
[ -n "$HOST" ] && MODE=net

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
need parec "sudo apt install pulseaudio-utils"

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

# Create the virtual output once; remember its module id so we only remove
# what this run created.
if ! pactl list short sinks | awk '{print $2}' | grep -qx "$SINK"; then
  MODULE_ID="$(pactl load-module module-null-sink \
    sink_name="$SINK" format=s16le rate="$RATE" channels=2 \
    sink_properties=device.description=PhoneSpeaker)" || exit 1
fi

# ---- keeping PhoneSpeaker as the default output -----------------------------
default_sink() {
  # `pactl get-default-sink` does not exist in the PulseAudio on Ubuntu 20.04.
  pactl info | sed -n 's/^Default Sink: //p'
}

pin_once() {
  if [ "$(default_sink)" != "$SINK" ]; then
    pactl set-default-sink "$SINK" 2>/dev/null
  fi

  # Move playing streams that sit on another output to PhoneSpeaker. Apps whose
  # last output was remembered (e.g. your headset) would otherwise keep going
  # there. Streams that refuse to be moved just fail.
  local sinks id sink name
  sinks="$(pactl list short sinks)"
  pactl list short sink-inputs | while read -r id sink _; do
    name="$(printf '%s\n' "$sinks" | awk -v i="$sink" '$1 == i { print $2; exit }')"
    [ "$name" = "$SINK" ] || pactl move-sink-input "$id" "$SINK" 2>/dev/null
  done
}

watch_pin() {
  pin_once
  # Re-pin when the default changes, a new output appears, or a new playback
  # stream starts. A stream you move by hand afterwards is left where you put it.
  pactl subscribe | while read -r line; do
    case "$line" in
      *" on server"*|*"'new' on sink"*|*"'new' on sink-input"*) pin_once ;;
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
  # Restore the default first, so streams on PhoneSpeaker fall back to it when
  # the sink is removed below.
  if [ -n "$PREV_SINK" ]; then
    pactl set-default-sink "$PREV_SINK" 2>/dev/null
    echo "Default output restored to: $PREV_SINK"
  fi
  if [ -n "$MODULE_ID" ]; then
    pactl unload-module "$MODULE_ID" 2>/dev/null
    echo "Stopped and removed the PhoneSpeaker output."
  else
    echo "Stopped. PhoneSpeaker was already loaded before this run, so it was left in place."
  fi
  exit 0
}
trap cleanup INT TERM

# Runs in a subshell: connects, then sends the sink's audio to the phone until
# either side goes away. The phone never sends anything after the handshake, so
# a read on the connection returning means the phone hung up; without that we
# would only find out on the next write.
stream_once() {
  if [ "$MODE" = usb ]; then
    { exec 3<>"/dev/tcp/127.0.0.1/$PORT"; } 2>/dev/null || return 1
  else
    net_open "$1" "$PORT" || return $?
  fi
  parec --device="$SINK.monitor" --format=s16le --rate="$RATE" --channels=2 \
        --latency-msec=20 >&3 &
  local p1=$!
  cat <&3 >/dev/null &
  local p2=$!
  wait -n
  kill "$p1" "$p2" 2>/dev/null
  wait 2>/dev/null
  return 0
}

if (( PIN )); then
  prev="$(default_sink)"
  case "$prev" in
    ""|"$SINK") ;;
    *) PREV_SINK="$prev" ;;
  esac
  watch_pin &
  WATCH_PID=$!
  echo "Pinning PhoneSpeaker as the default output (playing streams on other outputs are moved to it)."
  echo "Run with --no-pin to leave your output settings alone."
else
  echo "Not pinning: choose PhoneSpeaker as the output device in Sound settings."
fi
echo "Start the speaker in the app. Ctrl+C to stop."

host="$HOST"
warned=0
pw_warned=0
while true; do
  if [ "$MODE" = net ] && [ -z "$host" ]; then
    (( warned == 0 )) && echo "Looking for the phone on the network..."
    host="$(find_phone "$PORT")"
    if [ -z "$host" ]; then
      if (( warned == 0 )); then
        echo "Phone not found. Is the app open with the speaker started and network mode on, on the same network? Retrying..."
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
      echo "Connection to the phone dropped. Is the speaker started in the app?"
      warned=1
    fi
    # Forget a discovered address so the next attempt looks again.
    [ "$MODE" = net ] && [ -z "$HOST" ] && host=""
  else
    warned=0
  fi
  sleep 1
done
