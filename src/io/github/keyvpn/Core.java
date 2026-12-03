package io.github.keyvpn;

/** Ядро Xray (libxray.so, core/main.go). Загружается только в процессе :vpn. */
final class Core {
    static {
        System.loadLibrary("xray");
    }

    private Core() {}

    /** Запуск с JSON-конфигом; fd — TUN от VpnService; dir — filesDir. Возвращает ошибку или null. */
    static native String start(String config, int fd, String dir);

    static native void stop();

    /** [отправлено, получено] байт через proxy. */
    static native long[] traffic();

    static native String version();

    /** HTTP-запрос через ядро, мс; меньше 0 — не прошёл. Не из главного потока. */
    static native long delay(String url);
}
