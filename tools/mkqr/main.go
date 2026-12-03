// mkqr: QR-код в PNG для проверки KeyVPN без камеры.
// go -C tools/mkqr run . 'vless://…' /путь/qr.png  →  adb push … /sdcard/  →  am start … --es file /sdcard/qr.png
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
