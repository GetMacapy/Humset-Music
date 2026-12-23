#!/bin/bash
# Build the Rust core and regenerate the Swift bindings.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PROFILE="${1:-release}"
export PATH="$HOME/.cargo/bin:$PATH"
cd "$ROOT/core"
if [ "$PROFILE" = "release" ]; then
  cargo build --release --lib
else
  cargo build --lib
fi
LIB="$ROOT/core/target/$PROFILE"
OUT="$ROOT/mac/bridge/Generated"
mkdir -p "$OUT"
cargo run -q --features bindgen-cli --bin uniffi-bindgen -- \
  generate --library "$LIB/libhumset_core.dylib" --language swift --out-dir "$OUT" >/dev/null
mv -f "$OUT/humset_coreFFI.modulemap" "$OUT/module.modulemap"
mkdir -p "$ROOT/build/lib"
cp -f "$LIB/libhumset_core.a" "$ROOT/build/lib/libhumset_core.a"
echo "core built ($PROFILE); bindings in mac/bridge/Generated"
