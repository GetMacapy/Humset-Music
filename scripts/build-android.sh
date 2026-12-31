#!/bin/zsh
# Builds the Android app: the Rust core for every kind of device, then a release APK signed with the local debug key.
# Output: dist/Humset-Music.apk. Install with: adb install -r dist/Humset-Music.apk
# For one kind of device, less than half the size: scripts/build-android.sh arm64-v8a
set -euo pipefail
cd "$(dirname "$0")/.."
scripts/build-android-core.sh
export JAVA_HOME=${JAVA_HOME:-$(/usr/libexec/java_home -v 21)}
(cd android && ./gradlew -q assembleRelease ${1:+-Pabis=$1})
mkdir -p dist
cp android/app/build/outputs/apk/release/app-release.apk dist/Humset-Music.apk
echo "dist/Humset-Music.apk ($(du -h dist/Humset-Music.apk | cut -f1))"
