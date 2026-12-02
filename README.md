<p align="center"><img src="docs/icon.png" width="96" alt="PhoneMic icon"></p>

# PhoneMic

Use an Android phone as the **microphone** and/or **speaker** of a Linux PC
(PulseAudio or PipeWire), over USB or over the network (Wi-Fi, or either device's hotspot).

Written for the case where a Bluetooth headset's microphone does not work on
Ubuntu 20.04 and the phone in your pocket is a perfectly good mic. No Gradle, no
third-party libraries: one small Android app, built with the plain SDK tools,
plus two bash scripts.

> Written entirely by [Claude](https://www.anthropic.com/claude) (Claude Sonnet 5.5, by Anthropic):
> the Android app, the PC scripts, the build script, the icon and this README.
> Review the code before you trust it with your network, as with any code you did not write yourself.

## Requirements

- **PC:** Linux with PulseAudio **or PipeWire** (Ubuntu 22.10 and later use
  PipeWire by default, with its PulseAudio-compatible server `pipewire-pulse`; the
  scripts only talk to that PulseAudio interface, so both work). You need `pactl`,
  `parec` (and `paplay` for testing) from `pulseaudio-utils`, `adb` for USB, and
  the usual `bash`, `coreutils`, `iproute2`. Developed on Ubuntu 20.04.
- **Phone:** Android 4.4 or newer (`MIN_API` in `build.sh`), including the latest releases; developed and used on Android 8.1.
- **To build:** a JDK (`openjdk-17-jdk-headless`), `zip`, `unzip`, `curl`, and
  roughly 1 GB of disk for the Android SDK pieces.

Used on real hardware: Ubuntu 20.04 (PulseAudio) with an Android 8.1 phone, over
USB and over Wi-Fi/hotspot. The PC scripts were additionally tested, with fake
phones and virtual audio devices (no real sound hardware), against PulseAudio 16.1
and PipeWire 1.0.5 on Ubuntu 24.04. Android versions newer than 8.1 are untested
on real phones; see "Android versions" below.

## How it works

Two independent services in one app, each listening on a port:

| Mode    | Direction   | Port | Format                               |
|---------|-------------|------|--------------------------------------|
| Mic     | phone to PC | 5000 | raw PCM, 16-bit LE, mono, 44100 Hz   |
| Speaker | PC to phone | 5001 | raw PCM, 16-bit LE, stereo, 48000 Hz |

The PC reaches them in one of two ways:

- **USB:** `adb forward` tunnels the port over the cable. The app listens on the
  phone's loopback address only, so nothing on the network can connect.
- **Network:** with "Also accept connections over the network" ticked (and a
  password set), the app also listens on all interfaces. Network clients must
  prove they know the password; USB (loopback) clients never need it.

On the PC, `pc-mic.sh` feeds the mic stream into a PulseAudio input called
"PhoneMic" and keeps it as the default input; `pc-speaker.sh` creates an output
called "PhoneSpeaker" and sends everything played to it to the phone.

## Build

```
./build.sh            # build phonemic.apk
./build.sh install    # build, then adb install -r onto the attached phone
```

The first run downloads the Android command-line tools, platform and build-tools
into `~/android-sdk` (or `$ANDROID_HOME`) and shows you the SDK license to accept.
If the download URL at the top of `build.sh` has gone stale, copy the current
"Command line tools only" Linux link from
<https://developer.android.com/studio#command-line-tools-only>.

`build.sh` creates its own throwaway `debug.keystore` on first run (password
`phonemic`). Keep it between builds: an APK signed with a different key will not
install over the old one (`adb uninstall dev.phonemic` first if that happens).
It is git-ignored; do not publish the APK or the key.

## Install

```
sudo apt install adb
# phone: Settings > Developer options > USB debugging (tap "Build number" 7 times
# in About phone to reveal Developer options)
./build.sh install
```

## Use over USB

1. In the app, tap "Start microphone" and/or "Start speaker" (the first mic start
   asks for microphone permission).
2. On the PC, in separate terminals: `./pc-mic.sh` and/or `./pc-speaker.sh`.
   Nothing needs picking in Sound settings: each script makes its device the
   default while it runs ("PhoneMic" as the input, "PhoneSpeaker" as the output),
   moves streams that are already using another device onto it, and puts the
   default back if a Bluetooth headset or anything else grabs it later. Your
   previous defaults are restored on Ctrl+C. `--no-pin` skips all of this.

## Use over the network

1. In the app, tick "Also accept connections over the network" and type a
   password (it is masked; "Show password" lets you check it). Then start the
   microphone and/or speaker. Network settings are read when a service starts,
   so stop and start it after changing them. The status line says
   "Listening: network and USB" when it took effect.
2. On the PC: `./pc-mic.sh --net` and/or `./pc-speaker.sh --net`. The first time
   you are asked for the password; it is saved to `~/.config/phonemic/secret`
   (mode 600). Or set `PHONEMIC_SECRET`.

The scripts find the phone by themselves, trying in order: the address that
worked last time, the default gateway, the clients of a NetworkManager hotspot
on this laptop, the neighbour table, and finally every address on the local /24
networks. That covers both setups:

- **Phone is the hotspot, laptop joined it:** the phone is the laptop's gateway.
- **Laptop is the hotspot, phone joined it:** the phone shows up among the
  hotspot's clients.

To skip the search: `--host 192.168.43.1` (the phone's own address is shown in
the app). With no option the scripts use USB if `adb devices` lists a phone and
the network otherwise; `--usb` forces USB.

## Security and privacy

- The password is never sent. The phone sends a random challenge and the PC
  answers with a SHA-256 of the challenge and the password, so sniffing the
  network does not reveal it and probing the wrong host leaks nothing. A wrong
  answer is delayed one second and dropped.
- The audio itself is **not encrypted**. Fine on your own hotspot; on a network
  you do not control, anyone on it could listen to a stream that is running
  (but not start one without the password).
- Network mode is off by default. Leave it off when you only use USB. Turning it
  on without a password does nothing: the app stays loopback-only.
- Anything running on the phone itself can connect to the loopback port without
  a password. The microphone is only opened while a PC is connected, and the
  notification is shown the whole time a service runs.
- The password is stored in the app's private preferences on the phone
  (`allowBackup` is off) and in `~/.config/phonemic/secret` on the PC.
- There is no analytics, no internet access beyond the local sockets, and no
  account.

## Android versions

One APK covers everything from Android 4.4 up to Android 17: there is no native
code, so there is nothing to split by CPU or screen. The app targets API 36 and
checks the Android version at run time where behaviour differs.

| Android | What the app does there |
|---|---|
| 8.1 (what it was developed on) | Foreground service with a notification; asks for the microphone on first use. |
| 12+ | The notification appears immediately and the PendingIntent is marked immutable. Android shows a microphone indicator while streaming. |
| 13+ | On first Start it asks for permission to show notifications. Saying no is fine: the service still runs, Android just hides its notification. |
| 14+ | A microphone service must be declared with its type and permission (done in the manifest) and may only start with the microphone permission granted. The app waits for your answer before starting it. |
| 15+ | Apps are drawn edge to edge; the screen is padded so nothing sits under the status or navigation bar. |
| 17 | Background-audio and local-network restrictions are aimed at apps targeting 37 or newer, which this is not. |

Do **not** raise `TARGET_API` to 37 or higher yet: Android 17 then blocks local
network access by default, which network mode needs. The app would have to ask for
the `ACCESS_LOCAL_NETWORK` permission first. USB mode would be unaffected.

None of this was run on a phone newer than Android 8.1; it was checked by building
the package with the real `aapt2`, `zipalign` and `apksigner` and by running the
service logic on a computer. Sources: Android's behavior-change pages for
[Android 16](https://developer.android.com/about/versions/16/behavior-changes-16) and
[Android 17](https://developer.android.com/about/versions/17/behavior-changes-17),
and the [foreground service rules](https://developer.android.com/develop/background-work/services/fgs/changes).

Installing: Android 14+ refuses apps that target below API 23 (24 from Android 15),
which does not affect this one. Google's developer-verification programme for
sideloaded apps says that `adb install` stays exempt
([Google's explanation](https://support.google.com/android-developer-console/answer/16561738)),
so install with `./build.sh install` or `adb install -r phonemic.apk`. Tapping the
APK file on the phone may go through Android's "unverified developer" steps instead.

## Using Bluetooth headphones on the phone

Connect your earbuds to the **phone** as usual. By default the app then records
from the **earbuds' microphone** instead of the phone's own. Android does not do
that by itself for an app like this: the app has to bring up the earbuds' voice
link and record from it, and it does so whenever the box "Use the Bluetooth
headset's microphone when one is connected" is ticked. It follows the earbuds
while streaming: connect them and it switches within about a second, disconnect
them and it goes back to the phone mic, without dropping the PC connection. The
line under the microphone button says which mic is in use.

What it costs, which is how Bluetooth works rather than a quirk of this app:

- The voice link is phone-call quality: 16 kHz (or 8 kHz) mono. The app converts
  it to the 44.1 kHz the PC expects, which cannot add the missing quality.
- While the voice link is up, sound played to the earbuds drops to the same call
  quality, including the speaker mode. Untick the box to get full-quality sound
  and the phone's own microphone back.
- Android 12 and later asks for "Nearby devices" permission; if you refuse, the
  phone's own microphone is used. Android 5 and older cannot be asked whether a
  headset is connected, so the option does nothing there.
- If the earbuds' voice link does not come up, the phone's mic is used and the
  app tries again after 30 seconds.

This has not been run with real earbuds yet: the switching logic, the sample-rate
conversion and both Android code paths were tested against a simulated phone and
headset. The app's
"Microphones Android sees" line lists what the phone reports, which is the first
thing to look at if the earbuds are not picked up.

## Phone calls and other apps

- Ordinary phone use is untouched: calls, texts and apps all work while
  PhoneMic is running, and the speaker service does not take audio focus.
- Only the **microphone** can conflict. The app holds the mic only while a PC is
  connected. On Android 8.1 only one app can record at a time, and a phone call
  wins; Android 9 silences an app whose mic is taken by another. If the mic stops
  working during a call, the app shows a "Problem:" line. Stop `pc-mic.sh`
  around calls you take on the phone itself, or take the call on the PC.
- Not verified here: exactly how every Android version and maker's audio stack
  behaves when a call starts while PhoneMic is streaming.
  See Android's notes on [sharing audio input](https://developer.android.com/media/platform/sharing-audio-input).

## Latency and behaviour on a network

- Speaker: the AudioTrack buffer is 40 ms and uses Android's low-latency mode
  where the phone supports it. If the PC runs ahead of the phone (or a stalled
  network catches up), the app trims the backlog back to about 40 ms instead of
  letting delay build up, which can cause a rare tiny click. If you hear
  crackling, raise `TRACK_BUFFER_BYTES` in `SpeakerService.java`. Not measured.
- Mic: the phone keeps its send queue small, so a stalled network drops audio
  instead of delivering seconds-old audio later.
- While audio is streaming the app holds a CPU wake lock (and a Wi-Fi lock in
  network mode), so the stream keeps running with the screen off. They are
  released when the PC disconnects.
- Only one PC is served at a time per service, and the newest connection wins.
  Reconnecting after a Wi-Fi drop therefore works even if the phone never
  noticed the old connection die.
- Wi-Fi has more jitter than USB. Some routers and guest networks block devices
  from reaching each other ("client isolation"); a hotspot does not.

## Troubleshooting

| Symptom | Try |
|---|---|
| `pc-mic.sh` says it is waiting for the app | Is the service started in the app? For USB, does `adb devices` show the phone as `device` (not `unauthorized`)? |
| Password rejected | Retype it in the app and delete `~/.config/phonemic/secret` on the PC. |
| Phone not found over the network | Check the phone's address in the app and use `--host IP`. Make sure network mode was ticked **before** the service was started (look for "Listening: network and USB"). |
| Silence or "Problem:" in the app | Another app or a call has the microphone; also check microphone permission. |
| `Could not create the PhoneMic input` | The audio server refused the virtual mic. Check `pactl info` works, then run `pactl list short modules` and unload a stale `module-pipe-source`. |
| A headset still takes over the input or output | Make sure `pc-mic.sh` / `pc-speaker.sh` is still running and `--no-pin` was not used. |
| Earbuds connected to the phone but the phone's mic is still used | Is the box ticked? Does "Microphones Android sees" (shown while the microphone is stopped) list a Bluetooth headset? If not, Android does not report the earbuds as having a microphone, and the app cannot use it. |
| Stream drops with the screen off | Exempt PhoneMic from battery optimization in Android settings. |
| Crackling speaker | Raise `TRACK_BUFFER_BYTES` in `SpeakerService.java` and rebuild. |
| Build fails downloading the SDK | See the URL note under Build. |

## Known limits

- Mic is mono with no echo cancellation or noise suppression (plain MIC source).
  Using the phone as mic and speaker in a call at the same time will echo: use
  headphones on the phone for the speaker side.
- If the Wi-Fi drops completely and audio stops without recovering once the
  network is back, press Ctrl+C and run the script again.
- The Android audio code has only been run on an Android 8.1 phone; the
  password handshake, the service logic and the PC scripts were also tested
  against each other on a computer.

## Layout

```
AndroidManifest.xml   app manifest (permissions, services, icon)
build.sh              Gradle-free build + signing (+ "install")
src/dev/phonemic/     the app: MainActivity, MicService, SpeakerService,
                      BridgeService (shared listen/auth/newest-wins), Auth, Prefs,
                      Notifications, EdgeToEdge, BluetoothMic (headset mic link),
                      Upsampler (8/16 kHz to 44.1 kHz)
res/                  launcher icon (adaptive + PNG fallbacks) and notification icon
docs/                 icon source (SVG) and README image
common.sh             shared PC-side helpers (password, phone discovery)
pc-mic.sh             phone mic -> PulseAudio input "PhoneMic"
pc-speaker.sh         PulseAudio output "PhoneSpeaker" -> phone
```

## License

Add a `LICENSE` file of your choice before publishing (MIT or Apache-2.0 are
common). Until then, all rights are reserved by default.
