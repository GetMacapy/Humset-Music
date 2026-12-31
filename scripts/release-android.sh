#!/bin/sh
# Builds the Android app and publishes it as a GitHub release that Humset Music's in-app updater finds.
# It has a small app for each kind of phone, and one for every device whose name ends in "-all".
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
JAVA_HOME=$(/usr/libexec/java_home -v 21)
ANDROID_HOME=${ANDROID_HOME:-$HOME/Library/Android/sdk}
export JAVA_HOME ANDROID_HOME
mkdir -p dist
NAME="Humset-Music-$VERSION"
# apk <name> <gradle options>
apk() {
  (cd android && ./gradlew -q assembleRelease $2)
  cp android/app/build/outputs/apk/release/app-release.apk "dist/$NAME-$1.apk"
}
apk arm64-v8a -Pabis=arm64-v8a
apk armeabi-v7a -Pabis=armeabi-v7a
apk all ""

# Up to 0.7.0 the updater installs the first app GitHub lists, on every phone. GitHub lists files by name, which puts
# "-all" first; this looks before anyone can see the release.
gh release create "v$VERSION" "dist/$NAME-all.apk" "dist/$NAME-arm64-v8a.apk" "dist/$NAME-armeabi-v7a.apk" \
  --repo "$HUMSET_RELEASES_REPO" --title "Humset Music $VERSION" --draft --notes "$NOTES"
ID=$(gh release view "v$VERSION" --repo "$HUMSET_RELEASES_REPO" --json databaseId --jq .databaseId)
FIRST=$(gh api "repos/$HUMSET_RELEASES_REPO/releases/$ID" --jq '[.assets[].name | select(endswith(".apk"))][0]')
if [ "$FIRST" != "$NAME-all.apk" ]; then
  echo "GitHub lists $FIRST first, which older versions would install on any phone. The release is still a draft." >&2
  exit 1
fi
gh release edit "v$VERSION" --repo "$HUMSET_RELEASES_REPO" --draft=false --latest
echo "Published Humset Music $VERSION to $HUMSET_RELEASES_REPO"
