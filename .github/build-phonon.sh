#!/usr/bin/env bash
# Builds app/src/main/jniLibs/arm64-v8a/libnoir_phonon.so: the voice engine Phonon (Gradium, MIT OR Apache-2.0)
# with NOIR's own connection to it, native/phonon/noir_phonon.c. The file is in the repository, so this is only
# needed to update or to check it.
#
# Needs Rust and the Android NDK (ANDROID_NDK_HOME). PHONON_SRC can name an existing checkout.
set -euo pipefail

PHONON_COMMIT="b1826d1aeb181fc85f134d3e78409ae0fd1b9e1e" # 0.10.2
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${PHONON_WORK:-$ROOT/.build-phonon}"
SRC="${PHONON_SRC:-$WORK/xn-ptts}"
TARGET=aarch64-linux-android
BIN="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/$(uname -s | tr '[:upper:]' '[:lower:]')-x86_64/bin"
CC="$BIN/${TARGET}26-clang"
mkdir -p "$WORK"

if [ ! -d "$SRC/.git" ]; then
  git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/gradium-ai/xn-ptts "$PHONON_COMMIT"
  git -C "$SRC" checkout -q FETCH_HEAD
fi
[ "$(git -C "$SRC" rev-parse HEAD)" = "$PHONON_COMMIT" ] || { echo "ERROR: $SRC is not at $PHONON_COMMIT" >&2; exit 1; }

# The fast paths are chosen while building. PhononLibrary.kt only offers the voice to phones that have these two.
unset RUSTFLAGS CARGO_ENCODED_RUSTFLAGS
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C target-cpu=generic -C target-feature=+dotprod,+fp16 --remap-path-prefix=$SRC=phonon --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=cargo"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$CC"
export CC_aarch64_linux_android="$CC" CXX_aarch64_linux_android="${CC}++" AR_aarch64_linux_android="$BIN/llvm-ar"
rustup target add "$TARGET" >/dev/null 2>&1
export CARGO_TARGET_DIR="$WORK/target"
(cd "$SRC" && cargo rustc --release --locked -p ptts-ffi --target "$TARGET" --crate-type staticlib)

OUT="$ROOT/app/src/main/jniLibs/arm64-v8a/libnoir_phonon.so"
"$CC" -shared -fPIC -O2 -fvisibility=hidden -Wall -Wno-unused-parameter -I"$SRC/ptts-ffi/include" \
  "$ROOT/native/phonon/noir_phonon.c" "$WORK/target/$TARGET/release/libptts_ffi.a" -o "$OUT" \
  -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-s -Wl,-z,max-page-size=16384 -Wl,-z,defs -Wl,--build-id=none \
  -Wl,-soname,libnoir_phonon.so -ldl -lm -llog
sha256sum "$OUT"
ls -l "$OUT"
