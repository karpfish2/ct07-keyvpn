#!/bin/bash
# Сборка KeyVPN: ядро Xray (Go → libxray.so) и QR (C → libqr.so) пересобираются, только если исходники новее,
# затем APK скриптом скилла ctyon-ct07. Результат: build/app.apk
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
LIB="$D/lib/armeabi-v7a"
if [ ! -f "$LIB/libxray.so" ] || [ -n "$(find "$D/core" -newer "$LIB/libxray.so" -name '*.go' -o -newer "$LIB/libxray.so" -name 'go.*')" ]; then
    "$D/core/build.sh"
fi
if [ ! -f "$LIB/libqr.so" ] || [ -n "$(find "$D/qr" -newer "$LIB/libqr.so" -name '*.[ch]')" ]; then
    "$D/qr/build.sh"
fi
exec "$D/scripts/build.sh" "$D" "$@"
