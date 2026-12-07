#!/usr/bin/env bash
# Build, install and launch the phone app on an emulator, simulator or device.
#
#   scripts/run.sh android [--avd NAME] [--plan FILE]
#       A running emulator or a USB device (with USB debugging on). With no device connected,
#       boots --avd, or the first emulator in `emulator -list-avds`.
#       --plan copies a .lipplan to the device's Downloads, to open with "Open a plan…".
#
#   scripts/run.sh ios-sim [--sim NAME] [--plan FILE]
#       A booted iOS 17.2+ simulator, or boots --sim (default "iPhone 15 Pro"), or any iPhone.
#       --plan opens a .lipplan in the app straight away.
#
#   scripts/run.sh ios-build [--sim NAME]
#       Only builds for a simulator, without booting or launching it (what CI runs).
#
#   scripts/run.sh ios-device --team TEAM_ID [--device UDID]
#       A connected iPhone or iPad (iOS 17.2+, Developer Mode on). TEAM_ID is your Apple
#       developer team (Xcode ▸ Settings ▸ Accounts). With one device connected, --device
#       can be left out. Copy plans to the device through Files, iCloud Drive or AirDrop.
#
# Run from anywhere; paths are relative to this script.
set -euo pipefail

MOBILE="$(cd "$(dirname "$0")/.." && pwd)"
APP_ID_ANDROID="com.wcherry.lifetimeincomeplanner"
ACTIVITY="dev.williamcherry.lifetimeincome.app.MainActivity"
BUNDLE_ID_IOS="com.wcherry.lifetimeincomeplanner.mobile"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ADB="$SDK/platform-tools/adb"
EMULATOR="$SDK/emulator/emulator"
DERIVED="$MOBILE/iosApp/build"

# The Gradle wrapper needs JDK 17: keep JAVA_HOME if it is one, else ask macOS for it.
if ! "${JAVA_HOME:-/nonexistent}/bin/java" -version 2>&1 | grep -q 'version "17'; then
  export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
fi

die() { echo "error: $*" >&2; exit 1; }
step() { echo "==> $*"; }

usage() { awk 'NR > 1 && !/^#/ { exit } NR > 1 { sub(/^# ?/, ""); print }' "$0"; exit 1; }

target="${1:-}"; [ -n "$target" ] || usage; shift
avd="" sim="iPhone 15 Pro" plan="" team="" device=""
while [ $# -gt 0 ]; do
  case "$1" in
    --avd) avd="$2"; shift 2 ;;
    --sim) sim="$2"; shift 2 ;;
    --plan) plan="$2"; shift 2 ;;
    --team) team="$2"; shift 2 ;;
    --device) device="$2"; shift 2 ;;
    -h|--help) usage ;;
    *) die "unknown option $1" ;;
  esac
done
[ -z "$plan" ] || [ -f "$plan" ] || die "no such plan file: $plan"

generate_xcode_project() {
  command -v xcodegen >/dev/null || die "xcodegen not found (brew install xcodegen)"
  (cd "$MOBILE/iosApp" && xcodegen generate --quiet)
}

# A simulator running at least the app's minimum iOS: a booted one if there is one, else --sim on
# the newest iOS that has it, else any iPhone on the newest iOS. Sets sim_id, sim_state, sim_name.
pick_simulator() {
  local pick
  pick="$(xcrun simctl list devices available -j | python3 -c '
import json, re, sys
want, minimum = sys.argv[1], (17, 2)
sims = []
for runtime, devices in json.load(sys.stdin)["devices"].items():
    m = re.search(r"\.iOS-(\d+)-(\d+)$", runtime)
    if not m or (int(m[1]), int(m[2])) < minimum:
        continue
    for d in devices:
        sims.append(((int(m[1]), int(m[2])), d))
sims.sort(key=lambda s: s[0], reverse=True)
for test in (lambda d: d["state"] == "Booted", lambda d: d["name"] == want, lambda d: d["name"].startswith("iPhone")):
    match = next((d for _, d in sims if test(d)), None)
    if match:
        print(match["udid"], match["state"], match["name"])
        break
' "$sim")"
  [ -n "$pick" ] || die "no iOS 17.2+ simulator installed (add one in Xcode ▸ Settings ▸ Components)"
  read -r sim_id sim_state sim_name <<<"$pick"
  step "Simulator: $sim_name ($sim_id)"
}

build_for_simulator() {
  generate_xcode_project
  step "Building (the first build takes a few minutes)"
  xcodebuild -quiet -project "$MOBILE/iosApp/IncomePlanner.xcodeproj" -scheme IncomePlanner \
    -configuration Debug -destination "platform=iOS Simulator,id=$sim_id" -derivedDataPath "$DERIVED" \
    CODE_SIGNING_ALLOWED=NO build
}

case "$target" in
android)
  [ -x "$ADB" ] || die "adb not found in $SDK (set ANDROID_HOME)"
  if ! "$ADB" devices | awk 'NR>1 && $2=="device"' | grep -q .; then
    [ -n "$avd" ] || avd="$("$EMULATOR" -list-avds | head -1)"
    [ -n "$avd" ] || die "no device connected and no emulator set up (create one in Android Studio)"
    step "Booting emulator $avd"
    nohup "$EMULATOR" -avd "$avd" >/dev/null 2>&1 &
    "$ADB" wait-for-device
    until [ "$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 2; done
  fi
  step "Building and installing"
  (cd "$MOBILE" && ./gradlew -q :composeApp:installDebug)
  if [ -n "$plan" ]; then
    step "Copying $(basename "$plan") to Downloads"
    "$ADB" push "$plan" "/sdcard/Download/$(basename "$plan")" >/dev/null
  fi
  step "Launching"
  "$ADB" shell am start -n "$APP_ID_ANDROID/$ACTIVITY" >/dev/null
  ;;

ios-build)
  pick_simulator
  build_for_simulator
  ;;

ios-sim)
  pick_simulator
  if [ "$sim_state" != "Booted" ]; then
    step "Booting $sim_name"
    xcrun simctl boot "$sim_id"
  fi
  open "$(xcode-select -p)/Applications/Simulator.app" 2>/dev/null || true
  build_for_simulator
  step "Installing and launching"
  xcrun simctl install "$sim_id" "$DERIVED/Build/Products/Debug-iphonesimulator/Income Planner.app"
  xcrun simctl launch "$sim_id" "$BUNDLE_ID_IOS" >/dev/null
  if [ -n "$plan" ]; then
    sleep 2
    step "Opening $(basename "$plan")"
    abs="$(cd "$(dirname "$plan")" && pwd)/$(basename "$plan")"
    xcrun simctl openurl "$sim_id" "file://$(python3 -c 'import sys, urllib.parse; print(urllib.parse.quote(sys.argv[1]))' "$abs")"
  fi
  ;;

ios-device)
  [ -n "$team" ] || die "--team TEAM_ID is required to sign for a device"
  if [ -z "$device" ]; then
    device="$(xcrun devicectl list devices 2>/dev/null | awk '/connected/ {for (i=1;i<=NF;i++) if ($i ~ /^[0-9A-F-]{25,}$/) print $i}' | head -1)"
    [ -n "$device" ] || die "no connected device found (see: xcrun devicectl list devices)"
  fi
  generate_xcode_project
  step "Building for device $device (the first build takes a few minutes)"
  xcodebuild -quiet -project "$MOBILE/iosApp/IncomePlanner.xcodeproj" -scheme IncomePlanner \
    -configuration Debug -destination "generic/platform=iOS" -derivedDataPath "$DERIVED" \
    -allowProvisioningUpdates DEVELOPMENT_TEAM="$team" build
  step "Installing and launching"
  xcrun devicectl device install app --device "$device" "$DERIVED/Build/Products/Debug-iphoneos/Income Planner.app"
  xcrun devicectl device process launch --device "$device" "$BUNDLE_ID_IOS"
  ;;

*) usage ;;
esac
step "Done"
