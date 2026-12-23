#!/bin/bash
# Downloads the two things the Mac app carries, each a fixed version checked against its checksum:
#   build/sparkle  Sparkle, which installs updates, and its signing tool
#   build/python   a small Python (python-build-standalone), so playing music needs nothing else installed
set -euo pipefail
cd "$(dirname "$0")/.."

SPARKLE=2.11.1
SPARKLE_SUM=d1ab0b72bb04127d1bc3c530a65521a69399149c772d18937e4b5a18a73ade98
if [ "$(cat build/sparkle/.version 2>/dev/null || true)" != "$SPARKLE" ]; then
  mkdir -p build
  GOT=$(mktemp -d build/sparkle-fetch.XXXXXX)
  curl -sSfL --retry 3 -o "$GOT.tar.xz" "https://github.com/sparkle-project/Sparkle/releases/download/$SPARKLE/Sparkle-$SPARKLE.tar.xz"
  echo "$SPARKLE_SUM  $GOT.tar.xz" | shasum -a 256 -c - >/dev/null
  tar xJf "$GOT.tar.xz" -C "$GOT" ./Sparkle.framework ./bin ./LICENSE
  rm "$GOT.tar.xz"
  echo "$SPARKLE" > "$GOT/.version"
  [ -e build/sparkle ] && rm -r build/sparkle
  mv "$GOT" build/sparkle
fi
echo "Sparkle $SPARKLE is ready"

VERSION=3.13.18
BUILD=20261215
SUM=d48c41b0e03bb060c3a87e18b00e4b1947671fb0286fa6c9066e1637f40c82c8
OUT=build/python
[ "$(cat "$OUT/.version" 2>/dev/null || true)" = "$VERSION+$BUILD-1" ] && { echo "Python $VERSION is ready"; exit 0; }
mkdir -p build
WORK=$(mktemp -d build/python-fetch.XXXXXX)
trap 'rm -r "$WORK"' EXIT
curl -sSfL --retry 3 -o "$WORK/python.tgz" \
  "https://github.com/astral-sh/python-build-standalone/releases/download/$BUILD/cpython-$VERSION%2B$BUILD-aarch64-apple-darwin-install_only_stripped.tar.gz"
echo "$SUM  $WORK/python.tgz" | shasum -a 256 -c - >/dev/null
tar xzf "$WORK/python.tgz" -C "$WORK"
P="$WORK/python"
LIB="$P/lib/python3.13"
# Left out: windows (Tk), pip, the editor, headers and manuals.
rm -r "$P/include" "$P/share" "$P"/lib/{itcl*,tcl*,tk*,thread*,libtcl*,pkgconfig,*.in} \
  "$LIB"/{idlelib,tkinter,turtledemo,ensurepip,pydoc_data,site-packages} "$LIB"/lib-dynload/_tkinter*
find "$P/bin" -mindepth 1 ! -name python3 ! -name python3.13 -delete
# Compiled now, because the app must never write inside its own signed bundle.
find "$P" -name __pycache__ -type d -prune -exec rm -r {} +
"$P/bin/python3" -I -m compileall -q --invalidation-mode unchecked-hash "$LIB"
echo "$VERSION+$BUILD-1" > "$P/.version"
[ -e "$OUT" ] && mv "$OUT" "$WORK/old"
mv "$P" "$OUT"
echo "Python $VERSION is ready in $OUT ($(du -sh "$OUT" | cut -f1 | tr -d ' '))"
