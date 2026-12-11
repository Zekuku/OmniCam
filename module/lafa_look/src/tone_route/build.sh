#!/bin/sh
# Build the instrumented X9/X10 BasicTone router shim (aarch64, Android 30).
# Output: build/libBasicTonePhoto.so  (bind-mounted over /odm/lib64/libBasicTonePhoto.so)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
NDK_BIN=${NDK_BIN:-$HOME/tools/android-sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin}
CC=$NDK_BIN/aarch64-linux-android30-clang
OUT=$HERE/build
mkdir -p "$OUT"
"$CC" -shared -fPIC -O2 -fno-omit-frame-pointer -Wall -Wextra \
  -Wno-unused-parameter -Wl,-z,relro,-z,now -Wl,--build-id=sha1 \
  -o "$OUT/libBasicTonePhoto.so" "$HERE/tone_route.c" -llog -ldl
$NDK_BIN/llvm-strip --strip-unneeded "$OUT/libBasicTonePhoto.so" 2>/dev/null || true
$NDK_BIN/llvm-readelf -sW "$OUT/libBasicTonePhoto.so" | grep -E ' getAlgoAPI$'
ls -l "$OUT/libBasicTonePhoto.so"
sha256sum "$OUT/libBasicTonePhoto.so"
