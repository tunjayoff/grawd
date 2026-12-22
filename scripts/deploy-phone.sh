#!/usr/bin/env bash
# Builds the app, installs it on the USB-connected phone and opens the pairing link there.
#
# Usage: deploy-phone.sh [--debug]
#   --debug   install the debug build instead of the smaller and faster release build
set -euo pipefail

GRADLE_TASK=assembleRelease
APK_FILE=release/app-release.apk
for arg in "$@"; do
  case "$arg" in
    --debug) GRADLE_TASK=assembleDebug; APK_FILE=debug/app-debug.apk ;;
    *) echo "usage: $(basename "$0") [--debug]" >&2; exit 2 ;;
  esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

if [ "$(uname -s)" = "Darwin" ]; then
  if [ -z "${JAVA_HOME:-}" ]; then
    # Homebrew's openjdk is not registered with java_home, so look for it explicitly
    for candidate in \
      "$(/usr/libexec/java_home -F -v 17 2>/dev/null || true)" \
      /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
      /usr/local/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
      "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
      if [ -x "$candidate/bin/java" ]; then JAVA_HOME="$candidate"; break; fi
    done
  fi
  [ -n "${JAVA_HOME:-}" ] || { echo "error: JDK 17 not found (brew install openjdk@17)" >&2; exit 1; }
  export JAVA_HOME
  export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
  export PATH="$PATH:$ANDROID_HOME/platform-tools"
else
  export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}"
  export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
fi

echo "==> Building Android APK ($GRADLE_TASK)..."
(cd "$ROOT_DIR/android" && ./gradlew "$GRADLE_TASK" --no-daemon)

APK_PATH="$ROOT_DIR/android/app/build/outputs/apk/$APK_FILE"
# The USB endpoint comes last in the link and names the configured port
PAIR_URI="$(node "$ROOT_DIR/daemon/src/index.js" --pair --uri-only)"
PORT="${PAIR_URI##*%3A}"
case "$PORT" in
  ""|*[!0-9]*) echo "error: the pairing link contains no port" >&2; exit 1 ;;
esac

echo "==> Setting up ADB reverse (tcp:$PORT -> tcp:$PORT)..."
adb reverse "tcp:$PORT" "tcp:$PORT"

echo "==> Installing APK on device..."
adb install -r "$APK_PATH"

echo "==> Sending the pairing link to the phone..."
adb shell "am start -a android.intent.action.VIEW -d '$PAIR_URI' com.tunjayoff.grawd/.MainActivity"

echo "==> Installed. Confirm the pairing on the phone; its fingerprint must match the one printed by:"
echo "    node $ROOT_DIR/daemon/src/index.js --pair"
