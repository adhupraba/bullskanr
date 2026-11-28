# Shared by the scripts in this folder: picks a JDK that can run Gradle and ktlint.
# ~/.gradle/gradle.properties on this machine may point at a removed Android Studio JBR,
# so prefer the current snap JBR when it exists and pass it to Gradle explicitly.
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [[ -z "${JAVA_HOME:-}" && -x /snap/android-studio/current/jbr/bin/java ]]; then
    JAVA_HOME=/snap/android-studio/current/jbr
fi
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
GRADLE=("$ROOT/gradlew" -p "$ROOT")
if [[ -n "${JAVA_HOME:-}" ]]; then GRADLE+=("-Dorg.gradle.java.home=$JAVA_HOME"); fi
