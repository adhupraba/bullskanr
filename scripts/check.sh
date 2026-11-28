#!/usr/bin/env bash
# Everything that must pass before a change is done: formatting, unit tests (core, tools, app), release build.
#   scripts/check.sh          # verify
#   scripts/check.sh --fix    # format first, then verify
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
if [[ "${1:-}" == "--fix" ]]; then "${GRADLE[@]}" -q --no-configuration-cache spotlessApply; fi
python3 -m unittest discover -s "$ROOT/scripts" -p "test_*.py"
"${GRADLE[@]}" -q --no-configuration-cache spotlessCheck
"${GRADLE[@]}" -q :core:test :tools:test :app:testDebugUnitTest :app:assembleRelease
echo "OK: formatted, tests pass, release APKs in app/build/outputs/apk/release/"
