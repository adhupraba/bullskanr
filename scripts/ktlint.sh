#!/usr/bin/env bash
# Same ktlint + Compose rules as Spotless (versions from gradle/libs.versions.toml), without Gradle,
# so a single file formats in about a second. Jars are downloaded once into .tools/ and checksum-verified.
#
#   scripts/ktlint.sh --format app/src/main/java/dev/bullskanr/ui/StocksScreen.kt   # fix one file
#   scripts/ktlint.sh                                                               # check everything
set -euo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/env.sh"

version() { grep -E "^$1 = " "$ROOT/gradle/libs.versions.toml" | cut -d'"' -f2; }
KTLINT="$(version ktlint)"
RULES="$(version composeRules)"
TOOLS="$ROOT/.tools"
mkdir -p "$TOOLS"

fetch() { # url target: download once, verify against Maven Central's SHA-1
    local url="$1" out="$2"
    [[ -s "$out" ]] && return
    curl -fsSL --max-time 300 -o "$out.tmp" "$url"
    local want got
    want="$(curl -fsSL --max-time 60 "$url.sha1" | cut -c1-40)"
    got="$(sha1sum "$out.tmp" | cut -c1-40)"
    [[ "$want" == "$got" ]] || { rm -f "$out.tmp"; echo "checksum mismatch for $url" >&2; exit 1; }
    mv "$out.tmp" "$out"
}
MAVEN=https://repo1.maven.org/maven2
CLI="$TOOLS/ktlint-cli-$KTLINT-all.jar"
COMPOSE="$TOOLS/compose-rules-$RULES-all.jar"
fetch "$MAVEN/com/pinterest/ktlint/ktlint-cli/$KTLINT/ktlint-cli-$KTLINT-all.jar" "$CLI"
if [[ ! -s "$COMPOSE" ]]; then
    # ktlint loads one jar per rule set, so merge the rules with their shared core classes.
    fetch "$MAVEN/io/nlopez/compose/rules/ktlint/$RULES/ktlint-$RULES.jar" "$TOOLS/compose-rules-$RULES.jar"
    fetch "$MAVEN/io/nlopez/compose/rules/common-ktlint/$RULES/common-ktlint-$RULES.jar" "$TOOLS/compose-common-$RULES.jar"
    python3 - "$COMPOSE" "$TOOLS/compose-rules-$RULES.jar" "$TOOLS/compose-common-$RULES.jar" <<'PY'
import sys, zipfile
out, *jars = sys.argv[1:]
seen = set()
with zipfile.ZipFile(out + ".tmp", "w", zipfile.ZIP_DEFLATED) as z:
    for jar in jars:
        with zipfile.ZipFile(jar) as src:
            for item in src.infolist():
                if item.filename not in seen:
                    seen.add(item.filename)
                    z.writestr(item, src.read(item.filename))
PY
    mv "$COMPOSE.tmp" "$COMPOSE"
fi

args=(--relative --editorconfig="$ROOT/.editorconfig" -R "$COMPOSE")
files=()
for a in "$@"; do
    case "$a" in
        --format | -F) args+=(--format) ;;
        *) files+=("$a") ;;
    esac
done
if [[ ${#files[@]} -eq 0 ]]; then
    files=("**/src/**/*.kt" "**/*.gradle.kts" "!**/build/**")
fi
jvm=(--enable-native-access=ALL-UNNAMED)
# JDK 23+ warns about the Unsafe use inside ktlint's embedded compiler; silence it where the flag exists.
major="$("$JAVA" -version 2>&1 | head -1 | grep -oE '"[0-9]+' | tr -d '"')"
if [[ "${major:-0}" -ge 23 ]]; then jvm+=(--sun-misc-unsafe-memory-access=allow); fi
cd "$ROOT"
exec "$JAVA" "${jvm[@]}" -jar "$CLI" "${args[@]}" "${files[@]}"
