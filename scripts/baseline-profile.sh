#!/usr/bin/env bash
# Records the app's Baseline Profile on the USB phone into app/src/main/baseline-prof.txt, then reinstalls the dev app.
#   scripts/baseline-profile.sh [rounds]     default 3 rounds of scripts/device/journeys.py
#
# Why: without a profile, the app's own code runs interpreted/JIT after every install until the phone's idle-time
# compile (often a day later), so first scrolls on each screen drop frames.
# How: the mechanism Jetpack Macrobenchmark's BaselineProfileRule uses (ART records the code that runs, and
# "pm dump-profiles" writes it as text), driven over adb. Gradle's connected-test runner is deliberately not used:
# it uninstalls the app after a run, which would wipe the phone's data and Keystore keys. This only uses install -r.
# Records on the dev app (dev.bullskanr.dev); the profile is class/method rules, so it applies to prod as well.
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
ADB="${ADB:-$HOME/Android/Sdk/platform-tools/adb}"
PKG=dev.bullskanr.dev
OUT="$ROOT/app/src/main/baseline-prof.txt"

# Dev build without R8 (build type "profiling"), so the recorded names are readable; R8 maps them at build time.
"${GRADLE[@]}" -q :app:assembleProfiling
PROF_DIR="$ROOT/app/build/outputs/apk/profiling"
ABI="$("$ADB" shell getprop ro.product.cpu.abi | tr -d '\r')"
PROF_APK="$(python3 - "$PROF_DIR/output-metadata.json" "$ABI" <<'PY'
import json, sys
elements = json.load(open(sys.argv[1])).get("elements", [])
abi = sys.argv[2]
print(
    next(
        (e["outputFile"] for e in elements if any(f.get("filterType") == "ABI" and f.get("value") == abi for f in e.get("filters", []))),
        None,
    ) or next((e["outputFile"] for e in elements if e.get("type") == "UNIVERSAL"), elements[0]["outputFile"]),
)
PY
)"
"$ADB" install -r --user current "$PROF_DIR/$PROF_APK"
# Start from an empty profile with nothing precompiled, so everything the journeys run gets recorded.
"$ADB" shell cmd package compile --reset "$PKG" >/dev/null
python3 "$ROOT/scripts/device/journeys.py" "${1:-3}"

# Flush the in-memory profile to disk (profileinstaller's receiver), then dump it as text.
"$ADB" shell am broadcast -a androidx.profileinstaller.action.SAVE_PROFILE "$PKG/androidx.profileinstaller.ProfileInstallReceiver" >/dev/null
sleep 2
"$ADB" shell pm dump-profiles --dump-classes-and-methods "$PKG"
TMP="$(mktemp)"
"$ADB" shell cat "/data/misc/profman/$PKG-primary.prof.txt" | tr -d '\r' | grep -E '^[HSP]*L' | sort -u > "$TMP"
if [[ $(grep -c "^[HSP]*Ldev/bullskanr/" "$TMP") -lt 100 ]]; then
    echo "Profile looks empty ($(wc -l < "$TMP") lines); keeping the old $OUT" >&2
    exit 1
fi
mv "$TMP" "$OUT"
echo "Wrote $OUT: $(wc -l < "$OUT") rules, $(grep -c "^[HSP]*Ldev/bullskanr/" "$OUT") for app code"

# Put the optimised dev build back (with the new profile compiled at install).
"$ROOT/scripts/install.sh"
