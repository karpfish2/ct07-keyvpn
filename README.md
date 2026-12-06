# KeyVPN — VPN-клиент на Xray для CT07

> Это отдельный репозиторий проекта [Ctyon CT07](https://github.com/karpfish2/ct07): остальные приложения, деблоатер и документация — в главном репозитории.

Ядро **Xray-core v26.11.9** (go1.27.4), встроенный TUN-вход ядра (fd от `VpnService` через `XRAY_TUN_FD`),
без tun2socks. Серверы добавляются по **QR-коду** с задней камеры. Маршрут: всё через VPN, кроме частных сетей
(geo-файлов нет, чтобы сэкономить память).

<img src="docs/screenshot.png" width="240" alt="KeyVPN на CT07">

## Управление

| Где | Кнопка | Действие |
|---|---|---|
| Главный | OK | Включить / выключить |
| Главный | ↑↓←→ | Сменить сервер (если VPN включён, переподключится через ~1 с) |
| Главный | Зелёная | Сканировать QR |
| Главный | Левая софт | Меню: серверы, QR, обновить подписки, проверить связь, журнал ядра, цвет/тема/шрифт, о программе |
| Главный | Правая софт | Выйти (VPN продолжит работать, в шторке уведомление) |
| Серверы | OK / долгое OK | Выбрать / меню сервера (подробности, удалить) |
| Сканер | OK / Левая или `*` / Правая | Фокус / подсветка / отмена |

После подключения приложение само проверяет связь (HTTP через ядро): «Связь есть: N мс» или «Сервер не отвечает».

## Что понимает QR
`vless://` (REALITY, TLS, Vision, tcp/raw, ws, grpc, xhttp, httpupgrade, kcp), `vmess://`, `trojan://`, `ss://`
(SIP002 и старый формат; без плагинов), `hysteria2://`/`hy2://` (без obfs), **URL подписки** `https://…`
(base64 или ссылки по строкам; повторное «Обновить подписки» заменяет её серверы), список ссылок, JSON-конфиг Xray.
Те же ссылки принимает «Поделиться → KeyVPN» и открытие `vless://…` из SMS.

## Сборка и установка
```
./build.sh      # core/build.sh (Go → lib/armeabi-v7a/libxray.so), qr/build.sh (quirc → libqr.so), APK
./install.sh    # + CAMERA и ACTIVATE_VPN без диалогов, «режим мыши»
```
Обновить ядро: `XRAY=v26.12.1 core/build.sh` (тег XTLS/Xray-core), затем `./build.sh`.

## Устройство
- `core/` — Go-обёртка: `Core.start(json, fd, filesDir)`, `stop`, `traffic`, `version`, `delay`; урезанный набор модулей (`distro.go`).
- `qr/` — quirc (ISC, dlbeer/quirc @ f2e4271) + JNI.
- `XrayService` — `VpnService` в процессе `:vpn`: 10.10.14.1/30 + fd00:10:14::1/126, маршруты 0/0 и ::/0, DNS 10.10.14.2
  (отвечает `dns`-выход ядра, upstream 1.1.1.1/8.8.8.8 через прокси, только IPv4). Своё приложение исключено из VPN.
  После «Выкл» процесс завершается, чтобы рантайм Go вернул память.
- Память в работе: `:vpn` ~20 МБ PSS, UI ~8,5 МБ.

## Проверка без своего сервера
```
tools/test-server.json             # VLESS+REALITY :10443 и VLESS+ws :10444 на 127.0.0.1 (тестовые ключи)
xray run -c tools/test-server.json # xray для Mac: go -C core build -ldflags -checklinkname=0 -o /tmp/xray github.com/xtls/xray-core/main
adb reverse tcp:10443 tcp:10443
go -C tools/mkqr run . 'vless://…' /tmp/qr.png ; adb push /tmp/qr.png /data/local/tmp/ ; adb shell chmod 644 /data/local/tmp/qr.png
adb shell am start -n io.github.keyvpn/.VpnActivity --es file /data/local/tmp/qr.png   # распознать картинку
adb shell am start -n io.github.keyvpn/.VpnActivity --es text 'vless://…'              # или сразу текст
```
