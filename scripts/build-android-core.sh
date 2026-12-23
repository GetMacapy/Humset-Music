#!/bin/bash
# Build the Rust core for Android phones (arm64) and regenerate the Kotlin bindings.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="$(ls -d "$SDK"/ndk/* | sort -V | tail -1)"
BIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
API=26
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android$API-clang"
export CC_aarch64_linux_android="$BIN/aarch64-linux-android$API-clang"
export AR_aarch64_linux_android="$BIN/llvm-ar"
cd "$ROOT/core"
cargo build --release --lib --target aarch64-linux-android
SO="$ROOT/core/target/aarch64-linux-android/release/libhumset_core.so"
APP="$ROOT/android/app/src/main"
mkdir -p "$APP/jniLibs/arm64-v8a" "$APP/java" "$APP/python"
"$BIN/llvm-strip" --strip-unneeded -o "$APP/jniLibs/arm64-v8a/libhumset_core.so" "$SO"
cargo run -q --features bindgen-cli --bin uniffi-bindgen -- \
  generate --library "$SO" --language kotlin --out-dir "$APP/java" >/dev/null
# The same yt-dlp worker the Mac runs, imported by the app's embedded Python.
cp -f "$ROOT/core/src/ytdlp_worker.py" "$APP/python/ytdlp_worker.py"
echo "android core built; bindings in android/app/src/main/java/uniffi"
