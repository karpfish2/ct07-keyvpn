#!/bin/bash
# Установка на CT07: WRITE_SECURE_SETTINGS и «режим мыши» (ct07-install.sh), камера без системного диалога,
# разрешение VPN без диалога подтверждения (appops ACTIVATE_VPN), перезапуск с уже выданными правами.
set -e
PKG=io.github.keyvpn
"$(dirname "$0")/scripts/ct07-install.sh" "$(dirname "$0")/build/app.apk" .VpnActivity
S=$(adb devices | awk 'NR>1 && $2=="device" && $1 !~ /^emulator-/ {print $1; exit}')
adb -s "$S" shell pm grant $PKG android.permission.CAMERA
adb -s "$S" shell appops set $PKG ACTIVATE_VPN allow
adb -s "$S" shell am force-stop $PKG
adb -s "$S" shell am start -n $PKG/.VpnActivity
