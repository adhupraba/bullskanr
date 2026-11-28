#!/usr/bin/env bash
# Claude Code PostToolUse hook: formats the Kotlin file an agent just wrote or edited,
# so agent-written code always matches `./gradlew spotlessApply`. Reads the hook JSON on stdin.
set -euo pipefail
file="$(jq -r '.tool_response.filePath // .tool_input.file_path // empty')"
case "$file" in
    *.kt | *.kts) ;;
    *) exit 0 ;;
esac
[[ -f "$file" ]] || exit 0
exec "$(dirname "${BASH_SOURCE[0]}")/ktlint.sh" --format "$file"
