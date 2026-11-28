#!/usr/bin/env bash
# Builds the release APK for the USB-connected phone's ABI and installs it, keeping app data (install -r).
#
# Uses release signing when SIGNING_* env vars or keystore.properties are present, else passes -PallowDebugSigning=true
# for local USB development so sideloading keeps existing debug-signed device data intact.
# Installs the matching dex metadata (.dm) alongside the split APK so ART compiles the Baseline Profile at install time.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
ADB="${ADB:-$HOME/Android/Sdk/platform-tools/adb}"
APK_DIR="$ROOT/app/build/outputs/apk/release"

GRADLE_ARGS=(-q :app:assembleRelease)
if [[ -z "${SIGNING_KEYSTORE_PATH:-}" && ! -f "$ROOT/keystore.properties" ]]; then
    GRADLE_ARGS+=("-PallowDebugSigning=true")
fi
"${GRADLE[@]}" "${GRADLE_ARGS[@]}"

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
    "$ADB" install-multiple -r "$APK_DIR/$APK" "$APK_DIR/$DM"
else
    "$ADB" install -r "$APK_DIR/$APK"
fi
# Expect "status=speed-profile ... reason=install-dm".
"$ADB" shell dumpsys package dexopt | grep -A2 "\[dev.bullskanr\]" | grep -o "status=[^]]*\] \[reason=[^]]*" || true
