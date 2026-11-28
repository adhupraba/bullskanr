#!/usr/bin/env bash
# Everything that must pass before a change is done: formatting, unit tests (core + app), tools compile, release build.
#   scripts/check.sh          # verify
#   scripts/check.sh --fix    # format first, then verify
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"
if [[ "${1:-}" == "--fix" ]]; then "${GRADLE[@]}" -q spotlessApply; fi
"${GRADLE[@]}" -q spotlessCheck :core:test :tools:compileKotlin :app:testDebugUnitTest :app:assembleRelease
echo "OK: formatted, tests pass, release APK at app/build/outputs/apk/release/app-release.apk"
