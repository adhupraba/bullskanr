#!/usr/bin/env bash
# Builds the dev app for the USB-connected phone's ABI and installs it, keeping its data (install -r).
#
# The dev app (build type "dev": id dev.bullskanr.dev, "BullSkanr Dev", debug key) is optimised like release but is a
# separate app from prod (dev.bullskanr, release key, GitHub Releases): both install side by side, each with its own
# data, and this script never touches prod.
# Installs for the phone's current user only: plain "adb install" installs for every user on the phone, and a copy left
# in another user keeps the package and its signing key registered after the app is uninstalled from the launcher.
# Installs the matching dex metadata (.dm) alongside the split APK so ART compiles the Baseline Profile at install time.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
ADB="${ADB:-$HOME/Android/Sdk/platform-tools/adb}"
PKG=dev.bullskanr.dev
APK_DIR="$ROOT/app/build/outputs/apk/dev"
"${GRADLE[@]}" -q :app:assembleDev

SDK="$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')"
ABI="$("$ADB" shell getprop ro.product.cpu.abi | tr -d '\r')"
read -r APK DM <<<"$(python3 - "$APK_DIR/output-metadata.json" "$SDK" "$ABI" <<'PY'
import json, pathlib, sys
meta = json.load(open(sys.argv[1]))
sdk, abi = int(sys.argv[2]), sys.argv[3]
elements = meta.get("elements", [])
apk = next(
    (e["outputFile"] for e in elements if any(f.get("filterType") == "ABI" and f.get("value") == abi for f in e.get("filters", []))),
    None,
) or next((e["outputFile"] for e in elements if e.get("type") == "UNIVERSAL"), elements[0]["outputFile"])
stem = pathlib.Path(apk).stem
dm = ""
for p in meta.get("baselineProfiles", []):
    if p["minApi"] <= sdk <= p["maxApi"]:
        profiles = p.get("baselineProfiles", [])
        dm = next((x for x in profiles if pathlib.Path(x).stem == stem), profiles[0] if profiles else "")
        break
print(apk, dm)
PY
)"
if [[ -n "$DM" ]]; then
    "$ADB" install-multiple -r --user current "$APK_DIR/$APK" "$APK_DIR/$DM"
else
    "$ADB" install -r --user current "$APK_DIR/$APK"
fi
# Expect "status=speed-profile ... reason=install-dm".
"$ADB" shell dumpsys package dexopt | grep -A2 "\[$PKG\]" | grep -o "status=[^]]*\] \[reason=[^]]*" || true
