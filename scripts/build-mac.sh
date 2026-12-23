#!/bin/bash
# Builds the Mac app and its installer: dist/Humset-Music-<version>.dmg
# Needs Xcode, Rust, XcodeGen and Python 3.10 or later.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$HOME/.cargo/bin:$PATH"
VERSION=$(sed -n 's/.*CFBundleShortVersionString: "\(.*\)"/\1/p' mac/project.yml)
scripts/fetch-mac.sh
scripts/build-core.sh
xcodegen generate -q --spec mac/project.yml
xcodebuild -quiet -project mac/HumsetMusic.xcodeproj -scheme HumsetMusic -configuration Release \
  -destination 'generic/platform=macOS' -derivedDataPath build/dd build
APP="build/dd/Build/Products/Release/Humset Music.app"
codesign --verify --deep --strict "$APP"
if [ ! -x build/dmg-tools/bin/dmgbuild ]; then
  python3 -m venv build/dmg-tools
  build/dmg-tools/bin/pip install -q --disable-pip-version-check dmgbuild==2.0.0
fi
mkdir -p dist
DMG="dist/Humset-Music-$VERSION.dmg"
build/dmg-tools/bin/dmgbuild -s mac/installer/dmg.py -D app="$APP" -D here="$PWD/mac/installer" "Humset Music" "$DMG" >/dev/null
echo "$DMG ($(du -h "$DMG" | cut -f1 | tr -d ' '))"
