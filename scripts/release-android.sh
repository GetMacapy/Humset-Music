#!/bin/sh
# Builds the Android app and publishes it as a GitHub release that Humset Music's in-app updater finds.
# Raise versionCode and versionName in android/app/build.gradle.kts first, then commit and push.
# Needs gh signed in with access to the repository (GetMacapy/humset-music unless HUMSET_RELEASES_REPO is set).
set -eu
cd "$(dirname "$0")/.."
HUMSET_RELEASES_REPO=${HUMSET_RELEASES_REPO:-GetMacapy/humset-music}
export HUMSET_RELEASES_REPO
VERSION=$(sed -n 's/.*versionName = "\(.*\)"/\1/p' android/app/build.gradle.kts)
# A release should match the code on GitHub.
git fetch -q origin main
if [ -n "$(git status --porcelain)" ] || [ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]; then
  echo "Commit and push your changes first." >&2
  exit 1
fi
if gh release view "v$VERSION" --repo "$HUMSET_RELEASES_REPO" >/dev/null 2>&1; then
  echo "Version $VERSION is already published. Raise versionCode and versionName first." >&2
  exit 1
fi
NOTES=${1:-"Humset Music $VERSION"}
ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk} scripts/build-android-core.sh
(cd android && JAVA_HOME=$(/usr/libexec/java_home -v 21) ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk} ./gradlew -q assembleRelease)
mkdir -p dist
cp android/app/build/outputs/apk/release/app-release.apk "dist/Humset-Music-$VERSION.apk"
gh release create "v$VERSION" "dist/Humset-Music-$VERSION.apk" --repo "$HUMSET_RELEASES_REPO" --title "Humset Music $VERSION" --latest --notes "$NOTES"
echo "Published Humset Music $VERSION to $HUMSET_RELEASES_REPO"
