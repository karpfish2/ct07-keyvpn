package io.github.keyvpn;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * VPN в отдельном процессе :vpn. Ядро Xray (Go) живёт здесь же и читает TUN по дескриптору
 * из XRAY_TUN_FD; после остановки процесс завершается, чтобы рантайм Go вернул память системе.
 * Своё приложение исключено из VPN — сокеты ядра идут мимо туннеля без protect().
 */
public final class XrayService extends VpnService {
    static final String ACTION_START = "io.github.keyvpn.START";
    static final String ACTION_STOP = "io.github.keyvpn.STOP";
    static final String ACTION_QUERY = "io.github.keyvpn.QUERY";
    static final String ACTION_TEST = "io.github.keyvpn.TEST";
    /** Ответ сервиса (broadcast только своему пакету). */
    static final String ACTION_STATE = "io.github.keyvpn.STATE";

    static final int OFF = 0, CONNECTING = 1, ON = 2;

    private Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private ParcelFileDescriptor tun;
    private volatile int state = OFF;
    private volatile String name = "", error;
    private volatile long since;
    private volatile long delayMs = Long.MIN_VALUE;
    private boolean coreLoaded;

    @Override
    public void onCreate() {
        super.onCreate();
        HandlerThread t = new HandlerThread("xray");
        t.start();
        worker = new Handler(t.getLooper());
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String a = i != null ? i.getAction() : null;
        if (ACTION_START.equals(a)) {
            final String cfg = i.getStringExtra("config");
            final String n = i.getStringExtra("name");
            worker.post(new Runnable() {
                @Override
                public void run() {
                    connect(cfg, n);
                }
            });
        } else if (ACTION_STOP.equals(a)) {
            worker.post(new Runnable() {
                @Override
                public void run() {
                    disconnect(null);
                }
            });
        } else if (ACTION_TEST.equals(a)) {
            test();
        } else { // QUERY или перезапуск системой без команды
            broadcast();
            if (state == OFF) stopSelfSoon();
        }
        return START_NOT_STICKY;
    }

    private void connect(String cfg, String n) {
        error = null;
        delayMs = Long.MIN_VALUE;
        name = n == null ? "" : n;
        boolean restart = state == ON && tun != null;
        state = CONNECTING;
        broadcast();
        startForeground(1, notification("Подключение…"));
        try {
            if (!coreLoaded) {
                prepareFiles();
                Core.version(); // загрузка libxray.so
                coreLoaded = true;
            }
            if (tun == null) {
                Builder b = new Builder()
                        .setSession(name.isEmpty() ? "KeyVPN" : name)
                        .setMtu(1500)
                        .addAddress(Config.TUN_ADDR, 30)
                        .addRoute("0.0.0.0", 0)
                        .addDnsServer(Config.TUN_DNS)
                        .addAddress(Config.TUN_ADDR6, 126)
                        .addRoute("::", 0) // IPv6 тоже в туннель: иначе он уходит мимо VPN
                        .setConfigureIntent(PendingIntent.getActivity(this, 0,
                                new Intent(this, VpnActivity.class), PendingIntent.FLAG_UPDATE_CURRENT));
                b.addDisallowedApplication(getPackageName());
                tun = b.establish();
                if (tun == null) throw new Exception("нет разрешения на VPN");
            }
            File log = new File(getFilesDir(), "xray.log");
            if (!restart && log.length() > 256 * 1024) log.delete();
            String err = Core.start(cfg, tun.getFd(), getFilesDir().getPath());
            if (err != null) throw new Exception(err);
            if (!restart) since = SystemClock.elapsedRealtime();
            state = ON;
            startForeground(1, notification(name));
            broadcast();
            test(); // ядро запускается и с недоступным сервером — сразу показать, идёт ли трафик
        } catch (Throwable e) {
            disconnect(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /** HTTP-запрос через ядро; результат (мс или «нет ответа») уходит в UI. */
    private void test() {
        if (state != ON) return;
        delayMs = Long.MIN_VALUE + 1; // «идёт проверка»
        broadcast();
        new Thread(new Runnable() {
            @Override
            public void run() {
                long d = Core.delay("http://www.gstatic.com/generate_204");
                if (state == ON) {
                    delayMs = d;
                    broadcast();
                }
            }
        }, "delay").start();
    }

    /** err != null — остановка из-за ошибки (её покажет UI). */
    private void disconnect(String err) {
        if (coreLoaded) Core.stop();
        if (tun != null) {
            try {
                tun.close();
            } catch (Exception ignored) {
            }
            tun = null;
        }
        state = OFF;
        error = err;
        if (err != null) appendLog(err);
        stopForeground(true);
        broadcast();
        stopSelfSoon();
    }

    /** Рантайм Go не отдаёт память обратно, поэтому процесс :vpn завершаем целиком. */
    private void stopSelfSoon() {
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (state != OFF) return;
                stopSelf();
                if (coreLoaded) Process.killProcess(Process.myPid());
            }
        }, 400);
    }

    @Override
    public void onRevoke() { // VPN отозвали в настройках или включили другой
        worker.post(new Runnable() {
            @Override
            public void run() {
                disconnect(null);
            }
        });
    }

    @Override
    public void onDestroy() {
        if (state != OFF && coreLoaded) Core.stop();
        super.onDestroy();
    }

    private void broadcast() {
        Intent i = new Intent(ACTION_STATE).setPackage(getPackageName())
                .putExtra("state", state).putExtra("name", name).putExtra("error", error)
                .putExtra("since", since).putExtra("delay", delayMs);
        if (state == ON && coreLoaded) {
            long[] t = Core.traffic();
            if (t != null) i.putExtra("up", t[0]).putExtra("down", t[1]);
        }
        sendBroadcast(i);
    }

    private Notification notification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, VpnActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("KeyVPN")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    /** Полный текст ошибки запуска — в журнал ядра (на экране только суть). Формат как у Xray. */
    private void appendLog(String err) {
        try {
            String ts = new java.text.SimpleDateFormat("yyyy/MM/dd HH:mm:ss.SSSSSS", java.util.Locale.US)
                    .format(new java.util.Date());
            FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "xray.log"), true);
            out.write((ts + " [Error] " + err.replace('\n', ' ') + "\n").getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {
        }
    }

    /** roots.pem для Go (SSL_CERT_FILE): в хранилище прошивки нет новых корней. */
    private void prepareFiles() {
        File f = new File(getFilesDir(), "roots.pem");
        if (f.exists()) return;
        try {
            InputStream in = getResources().openRawResource(R.raw.roots);
            FileOutputStream out = new FileOutputStream(f);
            byte[] b = new byte[16384];
            int r;
            while ((r = in.read(b)) > 0) out.write(b, 0, r);
            out.close();
            in.close();
        } catch (Exception ignored) {
        }
    }
}
