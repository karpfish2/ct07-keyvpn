#!/bin/bash
# Сборка ядра Xray в ../lib/armeabi-v7a/libxray.so (Android 6 / API 23, ARMv7) и строки версии для UI.
# Обновить ядро: XRAY=v26.12.1 ./build.sh   (тег XTLS/Xray-core; без аргумента — текущий из go.mod)
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_HOME:=$HOME/Library/Android/sdk}"
NDK="$ANDROID_HOME/ndk/$(ls "$ANDROID_HOME/ndk" | sort -V | tail -1)"
CC="$NDK/toolchains/llvm/prebuilt/darwin-x86_64/bin/armv7a-linux-androideabi23-clang"

if [ -n "${XRAY:-}" ]; then
    # путь модуля без /v26, поэтому берём коммит тега (go сделает псевдоверсию)
    SHA=$(gh api "repos/XTLS/Xray-core/git/ref/tags/$XRAY" --jq .object.sha)
    go get "github.com/xtls/xray-core@$SHA"
    go mod tidy
    echo "$XRAY" > xray-tag.txt
fi

OUT=../lib/armeabi-v7a/libxray.so
echo "• go build ($(go version | cut -d' ' -f3), Xray $(cat xray-tag.txt))"
GOOS=android GOARCH=arm GOARM=7 CGO_ENABLED=1 CC="$CC" \
    go build -buildmode=c-shared -trimpath -ldflags "-s -w -buildid= -checklinkname=0" -o "$OUT" .
rm -f ../lib/armeabi-v7a/libxray.h

cat > ../res/values/core.xml <<EOF
<?xml version="1.0" encoding="utf-8"?>
<!-- Пишется core/build.sh -->
<resources>
    <string name="core_version" translatable="false">Xray $(cat xray-tag.txt | sed 's/^v//') · $(go version | cut -d' ' -f3)</string>
</resources>
EOF
echo "готово: $OUT ($(stat -f %z "$OUT") байт)"
