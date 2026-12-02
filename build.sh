#!/usr/bin/env bash
# Builds phonemic.apk with plain SDK tools (no Gradle).
# Usage: ./build.sh            build only
#        ./build.sh install    build, then adb install -r onto the attached phone
# First run downloads the Android command-line tools, platform and build-tools
# into $SDK (about 1 GB of disk, so make sure there is room). sdkmanager will
# ask you to read and accept the Android SDK license.
set -euo pipefail

# ---- settings you may want to change ---------------------------------------
MIN_API=19          # oldest Android the APK installs on (19 = Android 4.4)
# One APK for every version, 4.4 up to the newest. The code checks the Android
# version at run time where behaviour differs. Do NOT raise this to 37 without
# adding the ACCESS_LOCAL_NETWORK runtime permission: Android 17 blocks LAN
# access (which network mode needs) for apps targeting 37 or higher.
TARGET_API=36
PLATFORM=android-34 # only used to compile against; does not limit the phone
BUILD_TOOLS=34.0.0
VERSION_CODE=4
VERSION_NAME=1.3
# If this URL ever 404s, copy the "Command line tools only" Linux link from
# https://developer.android.com/studio#command-line-tools-only
CMDLINE_URL=https://dl.google.com/android/repository/commandlinetools-linux-14742923_latest.zip
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
# -----------------------------------------------------------------------------

HERE="$(cd "$(dirname "$0")" && pwd)"
cd "$HERE"

need() {
  command -v "$1" >/dev/null 2>&1 || { echo "Missing '$1'. Try: $2" >&2; exit 1; }
}
need javac   "sudo apt install openjdk-17-jdk-headless"
need keytool "sudo apt install openjdk-17-jdk-headless"
need zip     "sudo apt install zip"
need unzip   "sudo apt install unzip"
need curl    "sudo apt install curl"

# 1. SDK ----------------------------------------------------------------------
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  echo ">> Downloading Android command-line tools to $SDK"
  mkdir -p "$SDK/cmdline-tools"
  tmp="$(mktemp -d)"
  curl -fL -o "$tmp/cmdline.zip" "$CMDLINE_URL"
  unzip -q "$tmp/cmdline.zip" -d "$tmp"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$tmp"
fi

BT="$SDK/build-tools/$BUILD_TOOLS"
JAR="$SDK/platforms/$PLATFORM/android.jar"
if [ ! -f "$JAR" ] || [ ! -d "$BT" ]; then
  echo ">> Installing platform $PLATFORM and build-tools $BUILD_TOOLS (license prompt follows)"
  "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" \
    "platforms;$PLATFORM" "build-tools;$BUILD_TOOLS"
fi

OUT="$HERE/build"
rm -rf "$OUT"
mkdir -p "$OUT/classes"

# 2. Signing key (kept across builds so a new build installs over the old one) --
KS="$HERE/debug.keystore"
if [ ! -f "$KS" ]; then
  echo ">> Creating a debug signing key"
  keytool -genkeypair -keystore "$KS" -storepass phonemic -keypass phonemic \
    -alias phonemic -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=PhoneMic debug" >/dev/null
fi

# 3. Resources (icon) + manifest -> APK without code ----------------------------
echo ">> aapt2 compile + link"
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" -I "$JAR" \
  --manifest AndroidManifest.xml \
  --min-sdk-version "$MIN_API" --target-sdk-version "$TARGET_API" \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  "$OUT/res.zip"

# 4. Java -> .class ------------------------------------------------------------
echo ">> javac"
# shellcheck disable=SC2046
javac --release 8 -Xlint:-options -classpath "$JAR" -d "$OUT/classes" \
  $(find src -name '*.java')

# 5. .class -> classes.dex ----------------------------------------------------
echo ">> d8"
# shellcheck disable=SC2046
"$BT/d8" --lib "$JAR" --min-api "$MIN_API" --output "$OUT" \
  $(find "$OUT/classes" -name '*.class')

# 6. Add dex, align, sign ------------------------------------------------------
echo ">> package + sign"
(cd "$OUT" && zip -q base.apk classes.dex)
"$BT/zipalign" -f -p 4 "$OUT/base.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:phonemic --key-pass pass:phonemic \
  --out "$HERE/phonemic.apk" "$OUT/aligned.apk"

# 7. Check the result: signature (Android 11+ needs v2+), alignment, manifest ----
echo ">> verify"
"$BT/apksigner" verify --min-sdk-version "$MIN_API" "$HERE/phonemic.apk"
"$BT/zipalign" -c -p 4 "$HERE/phonemic.apk"
"$BT/aapt2" dump badging "$HERE/phonemic.apk" | grep -E "^(package|sdkVersion|targetSdkVersion|application-label:)"

echo
echo "Built: $HERE/phonemic.apk"

if [ "${1:-}" = "install" ]; then
  need adb "sudo apt install adb"
  adb install -r "$HERE/phonemic.apk"
else
  echo "Install with:  adb install -r phonemic.apk   (or ./build.sh install)"
fi
