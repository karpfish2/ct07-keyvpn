// mkqr: QR-код в PNG для проверки KeyVPN.
// go -C tools/mkqr run . 'vless://…' /путь/qr.png  →  показать на экране и отсканировать камерой телефона.
// Ссылку без QR можно открыть через ACTION_VIEW: am start -a android.intent.action.VIEW -d 'vless://…' -n io.github.keyvpn/.VpnActivity
package main

import (
	"fmt"
	"os"

	qrcode "github.com/skip2/go-qrcode"
)

func main() {
	if len(os.Args) != 3 {
		fmt.Fprintln(os.Stderr, "использование: mkqr <текст> <out.png>")
		os.Exit(2)
	}
	if err := qrcode.WriteFile(os.Args[1], qrcode.Medium, 480, os.Args[2]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
