#!/usr/bin/env bash
# Builds the release APK and installs it on the USB-connected phone, keeping app data (install -r).
#
# Installs the dex metadata (.dm) AGP writes next to the APK as well, so ART compiles the Baseline Profile at install
# time, as Play does. A plain "adb install" leaves the app interpreted/JIT until the phone's idle-time compile.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
ADB="${ADB:-$HOME/Android/Sdk/platform-tools/adb}"
APK_DIR="$ROOT/app/build/outputs/apk/release"
"${GRADLE[@]}" -q :app:assembleRelease

SDK="$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')"
DM="$(python3 - "$APK_DIR/output-metadata.json" "$SDK" <<'PY'
import json, sys
sdk = int(sys.argv[2])
for p in json.load(open(sys.argv[1])).get("baselineProfiles", []):
    if p["minApi"] <= sdk <= p["maxApi"] and p["baselineProfiles"]:
        print(p["baselineProfiles"][0])
        break
PY
)"
if [[ -n "$DM" ]]; then
    "$ADB" install-multiple -r "$APK_DIR/app-release.apk" "$APK_DIR/$DM"
else
    "$ADB" install -r "$APK_DIR/app-release.apk"
fi
# Expect "status=speed-profile ... reason=install-dm".
"$ADB" shell dumpsys package dexopt | grep -A2 "\[dev.bullskanr\]" | grep -o "status=[^]]*\] \[reason=[^]]*" || true
