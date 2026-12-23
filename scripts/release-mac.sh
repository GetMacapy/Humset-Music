#!/bin/bash
# Builds the Mac installer and publishes it: a GitHub release, then mac/appcast.xml, which the app reads for updates.
#   scripts/release-mac.sh "What changed"
# Raise CFBundleShortVersionString and CFBundleVersion in mac/project.yml first, then commit and push.
# Needs gh signed in, and the update key in this Mac's keychain (Sparkle's generate_keys --account humset-music).
# Lose that key and installed copies can't be updated any more, so keep a backup of it.
set -euo pipefail
cd "$(dirname "$0")/.."
REPO=GetMacapy/humset-music
VERSION=$(sed -n 's/.*CFBundleShortVersionString: "\(.*\)"/\1/p' mac/project.yml)
BUILD=$(sed -n 's/.*CFBundleVersion: "\(.*\)"/\1/p' mac/project.yml)
KEY=$(sed -n 's/.*SUPublicEDKey: *//p' mac/project.yml)
TAG="mac-v$VERSION"
NOTES=${1:-"Humset Music $VERSION for Mac"}
git fetch -q origin main
if [ "$(git branch --show-current)" != main ] || [ -n "$(git status --porcelain)" ] || [ "$(git rev-parse HEAD)" != "$(git rev-parse origin/main)" ]; then
  echo "Commit and push your changes on main first." >&2
  exit 1
fi
if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then
  echo "Version $VERSION is already published. Raise the version in mac/project.yml first." >&2
  exit 1
fi
LAST=$(sed -n 's/.*<sparkle:version>\(.*\)<.*/\1/p' mac/appcast.xml 2>/dev/null | head -1 || true)
if [ "$BUILD" -le "${LAST:-0}" ]; then
  echo "CFBundleVersion must be higher than $LAST." >&2
  exit 1
fi
scripts/fetch-mac.sh
if [ "$(build/sparkle/bin/generate_keys --account humset-music -p)" != "$KEY" ]; then
  echo "The update key in this Mac's keychain isn't the one the app expects." >&2
  exit 1
fi
scripts/build-mac.sh
DMG="dist/Humset-Music-$VERSION.dmg"
# Prints sparkle:edSignature="…" length="…". macOS may ask to let sign_update use the key.
SIGNED=$(build/sparkle/bin/sign_update --account humset-music "$DMG")
HTML=$(printf '%s' "$NOTES" | sed 's/&/\&amp;/g; s/</\&lt;/g; s/>/\&gt;/g; s/$/<br>/')
# Not marked as latest: that is where the Android app looks for its own updates.
gh release create "$TAG" "$DMG" --repo "$REPO" --title "Humset Music $VERSION for Mac" --latest=false --notes "$NOTES"
cat > mac/appcast.xml <<XML
<?xml version="1.0" encoding="utf-8"?>
<rss version="2.0" xmlns:sparkle="http://www.andymatuschak.org/xml-namespaces/sparkle">
  <channel>
    <title>Humset Music for Mac</title>
    <item>
      <title>$VERSION</title>
      <pubDate>$(LC_ALL=C date -u '+%a, %d %b %Y %H:%M:%S +0000')</pubDate>
      <sparkle:version>$BUILD</sparkle:version>
      <sparkle:shortVersionString>$VERSION</sparkle:shortVersionString>
      <sparkle:minimumSystemVersion>26.0</sparkle:minimumSystemVersion>
      <description><![CDATA[$HTML]]></description>
      <enclosure url="https://github.com/$REPO/releases/download/$TAG/Humset-Music-$VERSION.dmg" type="application/octet-stream" $SIGNED />
    </item>
  </channel>
</rss>
XML
xmllint --noout mac/appcast.xml
sed -i '' -E "s#mac-v[0-9.]+/Humset-Music-[0-9.]+\.dmg#$TAG/Humset-Music-$VERSION.dmg#g" README.md
git add mac/appcast.xml README.md
git commit -q -m "Offer Humset Music $VERSION for Mac"
git push -q origin main
echo "Published Humset Music $VERSION for Mac"
