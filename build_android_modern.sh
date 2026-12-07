#!/usr/bin/env bash
# Builds the modernised Android APK (Gradle + CMake, current NDK).
#
# Needs: JDK 17+, Android SDK with platform 36 (ANDROID_HOME or
# handheld/project/android_modern/local.properties -> sdk.dir=...).
# The NDK (r29) and CMake are downloaded by Gradle automatically if missing.
#
# usage: ./build_android_modern.sh [debug|release]
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
PROJ="$ROOT/handheld/project/android_modern"
MODE="${1:-debug}"

case "$MODE" in
  debug)   TASK=assembleDebug ;;
  release) TASK=assembleRelease ;;
  *) echo "usage: $0 {debug|release}"; exit 1 ;;
esac

cd "$PROJ"
chmod +x ./gradlew
./gradlew --no-daemon "$TASK"

echo
echo "APK(s):"
find "$PROJ/app/build/outputs/apk/$MODE" -name '*.apk' -print
