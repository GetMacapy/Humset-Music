#!/bin/bash
# Build the Rust core for every kind of Android device and regenerate the Kotlin bindings.
# The list must match abiFilters in android/app/build.gradle.kts.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="$(ls -d "$SDK"/ndk/* | sort -V | tail -1)"
case "$(uname -s)" in
  Darwin) HOST=darwin-x86_64 ;;  # also the folder's name on Apple silicon
  *) HOST=linux-x86_64 ;;
esac
BIN="$NDK/toolchains/llvm/prebuilt/$HOST/bin"
API=26
APP="$ROOT/android/app/src/main"
mkdir -p "$APP/java" "$APP/python"
cd "$ROOT/core"

# build <Android ABI> <Rust target> <NDK compiler prefix>
build() {
  local abi=$1 target=$2 clang="$BIN/$3$API-clang"
  local lower=${target//-/_}
  local upper
  upper=$(echo "$lower" | tr '[:lower:]' '[:upper:]')
  export "CARGO_TARGET_${upper}_LINKER=$clang" "CC_$lower=$clang" "CXX_$lower=$clang++" "AR_$lower=$BIN/llvm-ar"
  rustup target add "$target" >/dev/null 2>&1 || true  # cargo says so below if it is missing
  cargo build --release --lib --target "$target"
  mkdir -p "$APP/jniLibs/$abi"
  "$BIN/llvm-strip" --strip-unneeded -o "$APP/jniLibs/$abi/libhumset_core.so" \
    "$ROOT/core/target/$target/release/libhumset_core.so"
}
build arm64-v8a aarch64-linux-android aarch64-linux-android      # nearly all phones
build armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi  # 32-bit phones
build x86_64 x86_64-linux-android x86_64-linux-android          # emulators and Chromebooks

# The bindings are the same for every device.
cargo run -q --features bindgen-cli --bin uniffi-bindgen -- \
  generate --library "$ROOT/core/target/aarch64-linux-android/release/libhumset_core.so" \
  --language kotlin --out-dir "$APP/java" >/dev/null
# The same yt-dlp worker the Mac runs, imported by the app's embedded Python.
cp -f "$ROOT/core/src/ytdlp_worker.py" "$APP/python/ytdlp_worker.py"
echo "android core built; bindings in android/app/src/main/java/uniffi"
