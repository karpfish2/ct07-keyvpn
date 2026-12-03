#!/bin/bash
# Сборка ../lib/armeabi-v7a/libqr.so: quirc (ISC, github.com/dlbeer/quirc, lib/ на f2e4271) + JNI.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
NDK="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)"
BIN="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin"
OUT=../lib/armeabi-v7a/libqr.so
"$BIN/armv7a-linux-androideabi23-clang" -shared -fPIC -O2 -Wall -Wno-unused-function \
    -DQUIRC_MAX_REGIONS=254 -Wl,-s -Wl,--gc-sections -ffunction-sections -fdata-sections \
    -o "$OUT" qrjni.c quirc/quirc.c quirc/decode.c quirc/identify.c quirc/version_db.c -lm
echo "готово: $OUT ($(stat -f %z "$OUT") байт)"
