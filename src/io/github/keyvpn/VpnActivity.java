package io.github.keyvpn;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.net.VpnService;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/** Главный экран KeyVPN. Все клавиши приходят сюда: View нефокусируемый. */
public final class VpnActivity extends Activity {
    private static final int REQ_VPN = 1, REQ_SCAN = 2;

    private static final int SHEET_MENU = 1, SHEET_SERVERS = 2, SHEET_CTX = 3, SHEET_CONFIRM = 4, SHEET_INFO = 5,
            SHEET_IMPORT = 6;

    private static final int M_SERVERS = 1, M_SCAN = 2, M_UPDATE = 3, M_TEST = 4, M_LOG = 5, M_COLOR = 6,
            M_THEME = 7, M_FONT = 8, M_ABOUT = 9, M_EXIT = 10;
    private static final int C_CONNECT = 101, C_INFO = 102, C_DELETE = 103, C_IMPORT_ADD = 104, C_IMPORT_CANCEL = 105;

    private Store st;
    private MainView view;
    private final Handler h = new Handler();
    private Handler wh;
    private HandlerThread worker;

    private int downCode = -1;
    private boolean okMain;
    /** Сервер, для которого открыто контекстное меню. */
    private int ctxIndex = -1;
    private boolean busy; // идёт загрузка подписки

    // Импорт извне ждёт явного подтверждения. pending — серверы, pendingFetch — URL подписки.
    private List<Links.Server> pending;
    private String pendingFetch, pendingSub, pendingSource;

    private final ContentObserver mouseObserver = new ContentObserver(new Handler()) {
        @Override
        public void onChange(boolean self) {
            MouseMode.removeSelf(VpnActivity.this);
        }
    };

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int s = i.getIntExtra("state", XrayService.OFF);
            view.state = s;
            view.error = shortError(i.getStringExtra("error"));
            view.since = i.getLongExtra("since", 0);
            view.up = i.getLongExtra("up", 0);
            view.down = i.getLongExtra("down", 0);
            long d = i.getLongExtra("delay", Long.MIN_VALUE);
            view.delayBad = d < 0 && d != Long.MIN_VALUE && d != Long.MIN_VALUE + 1;
            view.delay = d == Long.MIN_VALUE ? null : d == Long.MIN_VALUE + 1 ? "Проверка связи…"
                    : d < 0 ? "Сервер не отвечает" : "Связь есть: " + d + " мс";
            refresh();
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (view.state == XrayService.ON) {
                send(XrayService.ACTION_QUERY);
                view.invalidate();
            }
            h.postDelayed(this, 1000);
        }
    };

    private final Runnable restart = new Runnable() {
        @Override
        public void run() {
            if (view.state != XrayService.OFF) startVpn();
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        MouseMode.removeSelf(this);
        super.onCreate(b);
        st = new Store(this);
        view = new MainView(this);
        view.setFocusable(false);
        view.setFontScale(Store.FONT[st.font]);
        setContentView(view);
        worker = new HandlerThread("ui-worker");
        worker.start();
        wh = new Handler(worker.getLooper());
        applyTheme();
        refresh();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handleIntent(i);
    }

    /**
     * Внешний импорт: только ACTION_VIEW со ссылкой поддерживаемой схемы. Extras text/file и SEND
     * не принимаются, а данные из них сразу вычищаются из Intent. Всё остальное — отказ.
     * Сам импорт выполняется только после подтверждения пользователем (SHEET_IMPORT).
     */
    private void handleIntent(Intent i) {
        if (i == null) return;
        final String action = i.getAction();
        final Uri data = i.getData();
        final boolean extras = i.hasExtra("file") || i.hasExtra("text") || i.hasExtra(Intent.EXTRA_TEXT);
        i.removeExtra("file");
        i.removeExtra("text");
        i.removeExtra(Intent.EXTRA_TEXT);
        i.setData(null);

        if (Intent.ACTION_MAIN.equals(action)) return;
        if (!Intent.ACTION_VIEW.equals(action)) {
            if (extras || Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)) {
                view.showSnack("Импорт из других приложений отключён");
            }
            return;
        }
        String scheme = data == null ? null : data.getScheme();
        if (!supportedScheme(scheme)) {
            view.showSnack("Ссылка не поддерживается");
            return;
        }
        if (view.sheet != null && view.sheet.kind == SHEET_IMPORT) {
            view.showSnack("Сначала подтвердите или отмените импорт");
            return;
        }
        String caller = null;
        try {
            caller = getCallingPackage(); // может быть null для неявного VIEW из браузера/SMS
        } catch (Exception ignored) {
        }
        importText(data.toString(), caller == null ? "внешняя ссылка" : caller);
    }

    /** Белый список схем для ACTION_VIEW. hy2 снаружи не принимается: только hysteria2. */
    private static boolean supportedScheme(String s) {
        return s != null && (s.equalsIgnoreCase("vless") || s.equalsIgnoreCase("vmess")
                || s.equalsIgnoreCase("trojan") || s.equalsIgnoreCase("ss")
                || s.equalsIgnoreCase("hysteria2"));
    }

    @Override
    protected void onResume() {
        super.onResume();
        MouseMode.removeSelf(this);
        getContentResolver().registerContentObserver(MouseMode.URI, false, mouseObserver);
        registerReceiver(stateReceiver, new IntentFilter(XrayService.ACTION_STATE));
        if (vpnProcessAlive()) send(XrayService.ACTION_QUERY);
        else view.state = XrayService.OFF;
        h.post(tick);
        refresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        getContentResolver().unregisterContentObserver(mouseObserver);
        unregisterReceiver(stateReceiver);
        h.removeCallbacks(tick);
    }

    @Override
    protected void onDestroy() {
        worker.quitSafely();
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
    }

    private boolean vpnProcessAlive() {
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> l = am.getRunningAppProcesses();
        if (l == null) return false;
        String me = getPackageName() + ":vpn";
        for (ActivityManager.RunningAppProcessInfo p : l) if (me.equals(p.processName)) return true;
        return false;
    }

    private void send(String action) {
        startService(new Intent(this, XrayService.class).setAction(action));
    }

    /** Ошибки ядра — цепочка «a: … > b: … > c: суть»: на экран 240×320 — только последнее звено. */
    private static String shortError(String e) {
        if (e == null) return null;
        int gt = e.lastIndexOf(" > ");
        if (gt < 0) return e;
        String last = e.substring(gt + 3);
        int colon = last.indexOf(": ");
        if (colon > 0 && last.substring(0, colon).contains("/")) last = last.substring(colon + 2); // «infra/conf: »
        return "Ошибка конфига: " + last;
    }

    private void applyTheme() {
        ThemeColors t = ThemeColors.from(ThemeColors.SEEDS[st.seed], st.dark);
        view.t = t;
        Window w = getWindow();
        w.setStatusBarColor(t.surface);
        w.setNavigationBarColor(t.surface);
        w.getDecorView().setSystemUiVisibility(st.dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        view.invalidate();
    }

    private void refresh() {
        Links.Server s = st.currentServer();
        view.count = st.servers.size();
        view.index = st.current;
        view.server = s != null ? s.name : null;
        view.summary = s != null ? s.summary() : null;
        if (view.sheet != null) {
            view.softLeft = view.softCenter = view.softRight = "";
        } else {
            view.softLeft = "Меню";
            view.softCenter = view.count == 0 ? "" : view.state == XrayService.OFF ? "Включить" : "Выключить";
            view.softRight = "Выход";
        }
        view.invalidate();
    }

    // ---------------- VPN ----------------

    private void toggle() {
        if (view.state != XrayService.OFF) {
            h.removeCallbacks(restart);
            send(XrayService.ACTION_STOP);
            return;
        }
        if (st.currentServer() == null) {
            view.showSnack("Сначала добавьте сервер");
            return;
        }
        Intent p = VpnService.prepare(this);
        if (p != null) {
            try {
                startActivityForResult(p, REQ_VPN);
            } catch (Exception e) {
                view.showSnack("Нет системного диалога VPN");
            }
        } else {
            startVpn();
        }
    }

    private void startVpn() {
        Links.Server s = st.currentServer();
        if (s == null) return;
        String cfg;
        try {
            cfg = Config.build(s, new File(getFilesDir(), "xray.log").getPath());
        } catch (Exception e) {
            view.error = "Конфиг: " + e.getMessage();
            refresh();
            return;
        }
        view.state = XrayService.CONNECTING;
        view.error = null;
        view.delay = null;
        startService(new Intent(this, XrayService.class).setAction(XrayService.ACTION_START)
                .putExtra("config", cfg).putExtra("name", s.name));
        refresh();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_VPN) {
            if (res == RESULT_OK) startVpn();
            else view.showSnack("VPN не разрешён");
        } else if (req == REQ_SCAN && res == RESULT_OK && data != null) {
            String t = data.getStringExtra("text");
            if (t != null) importText(t, "QR-код");
        }
    }

    /** Сменить сервер ↑/↓; если VPN включён — переподключиться, когда нажатия закончатся. */
    private void step(int dir) {
        int n = st.servers.size();
        if (n < 2) return;
        st.current = (st.current + dir + n) % n;
        st.saveServers();
        if (view.state != XrayService.OFF) {
            h.removeCallbacks(restart);
            h.postDelayed(restart, 900);
        }
    }

    private void select(int i) {
        if (i < 0 || i >= st.servers.size()) return;
        boolean changed = i != st.current;
        st.current = i;
        st.saveServers();
        if (changed && view.state != XrayService.OFF) startVpn();
    }

    // ---------------- импорт ----------------

    /** Разобрать текст и показать подтверждение. Ничего не добавляет и не переключает до OK. */
    private void importText(String text, String source) {
        text = text.trim();
        if (text.isEmpty()) return;
        if (busy) {
            view.showSnack("Дождитесь загрузки подписки");
            return;
        }
        pending = null;
        pendingFetch = null;
        pendingSub = null;
        pendingSource = source;
        if (Links.isSubscription(text)) {
            pendingFetch = text;
            showImportSheet();
            return;
        }
        List<Links.Server> l = Links.parseList(text);
        if (l.isEmpty()) {
            pendingSource = null;
            view.showSnack(text.toLowerCase().startsWith("ss://") || text.contains("://")
                    ? "Ссылка не разобрана" : "Это не ссылка сервера");
            return;
        }
        pending = l;
        showImportSheet();
    }

    /** Экран подтверждения: протокол, адрес и security; «Добавить» — только по явному OK. */
    private void showImportSheet() {
        BaseView.Sheet s = new BaseView.Sheet();
        s.kind = SHEET_IMPORT;
        List<String> main = new ArrayList<>(), value = new ArrayList<>();
        if (pendingFetch != null) {
            s.title = "Загрузить подписку?";
            String host = Uri.parse(pendingFetch).getHost();
            main.add("Протокол"); value.add("Подписка");
            main.add("Адрес"); value.add(host == null || host.isEmpty() ? pendingFetch : host);
            main.add("Security"); value.add(pendingFetch.toLowerCase().startsWith("https://") ? "https" : "http — небезопасно");
        } else if (pending != null && pending.size() == 1) {
            String[] d = pending.get(0).details();
            s.title = "Добавить сервер?";
            main.add("Протокол"); value.add(d[0]);
            main.add("Адрес"); value.add(d[1].isEmpty() ? "—" : d[1]);
            main.add("Security"); value.add(d[2]);
        } else if (pending != null) {
            s.title = "Добавить серверы: " + pending.size();
            for (Links.Server x : pending) {
                String[] d = x.details();
                main.add(d[0] + " · " + d[1]);
                value.add(d[2]);
            }
        } else {
            return;
        }
        if (pendingSource != null && !pendingSource.isEmpty()) {
            main.add("Источник"); value.add(pendingSource);
        }
        main.add(pendingFetch != null ? "Загрузить" : "Добавить"); value.add(null);
        main.add("Отмена"); value.add(null);
        s.main = main.toArray(new String[0]);
        s.value = value.toArray(new String[0]);
        s.ids = new int[s.main.length];
        s.ids[s.main.length - 2] = C_IMPORT_ADD;
        s.ids[s.main.length - 1] = C_IMPORT_CANCEL;
        s.sel = s.main.length - 1; // по умолчанию «Отмена»
        view.sheet = s;
    }

    private void cancelImport() {
        pending = null;
        pendingFetch = null;
        pendingSub = null;
        pendingSource = null;
        view.sheet = null;
        refresh();
    }

    private void importOk() {
        if (pendingFetch != null) {
            if (busy) {
                view.showSnack("Дождитесь загрузки подписки");
                return;
            }
            String url = pendingFetch;
            pendingFetch = null;
            view.sheet = null;
            fetchSubs(java.util.Collections.singletonList(url), true);
            return;
        }
        if (pending == null || pending.isEmpty()) {
            cancelImport();
            return;
        }
        List<Links.Server> list = pending;
        String sub = pendingSub;
        pending = null;
        pendingSub = null;
        pendingSource = null;
        view.sheet = null;
        int added = st.add(list, sub);
        if (sub != null) view.showSnack("Серверов в подписке: " + list.size());
        else view.showSnack(added == 0 ? "Уже есть в списке" : added == 1 ? "Добавлен: " + list.get(0).name
                : "Добавлено серверов: " + added);
        refresh(); // current не менялся и туннель не переподключается
    }

    private void fetchSubs(final List<String> urls, final boolean confirm) {
        if (busy) return;
        busy = true;
        view.showSnack(urls.size() == 1 ? "Загрузка подписки…" : "Обновление подписок…");
        wh.post(new Runnable() {
            @Override
            public void run() {
                final List<List<Links.Server>> got = new ArrayList<>();
                final List<String> ok = new ArrayList<>();
                String err = null;
                for (String u : urls) {
                    try {
                        got.add(Sub.fetch(VpnActivity.this, u));
                        ok.add(u);
                    } catch (Exception e) {
                        err = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                final String fe = err;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (ok.isEmpty()) {
                            view.showSnack("Подписка: " + fe);
                            return;
                        }
                        if (confirm) { // показать полученные серверы до добавления
                            pending = got.get(0);
                            pendingSub = ok.get(0);
                            pendingFetch = null;
                            showImportSheet();
                            return;
                        }
                        int total = 0;
                        for (int k = 0; k < ok.size(); k++) {
                            st.add(got.get(k), ok.get(k));
                            total += got.get(k).size();
                        }
                        view.showSnack("Серверов в подписке: " + total);
                        refresh(); // без автоматического переподключения
                    }
                });
            }
        });
    }

    // ---------------- клавиши ----------------

    private static boolean isOk(int code) {
        return code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER;
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        boolean first = e.getRepeatCount() == 0;
        if (first) { downCode = code; okMain = false; }
        boolean handled = view.sheet != null ? sheetKeyDown(code, e) : mainKeyDown(code, e);
        if (handled) refresh();
        return handled || super.onKeyDown(code, e);
    }

    private boolean commonDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
            case KeyEvent.KEYCODE_CALL:
                if (e.getRepeatCount() == 0) e.startTracking();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (e.getRepeatCount() == 0) { okMain = true; e.startTracking(); }
                return true;
        }
        return false;
    }

    private boolean mainKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_LEFT:
                step(-1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                step(1);
                return true;
        }
        return commonDown(code, e);
    }

    private boolean sheetKeyDown(int code, KeyEvent e) {
        BaseView.Sheet s = view.sheet;
        int n = s.size();
        boolean first = e.getRepeatCount() == 0;
        if (s.info) {
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    s.top = Math.max(0, s.top - 1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    s.top++; // BaseView ограничит
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                    if (first) view.sheet = null;
                    return true;
            }
            return commonDown(code, e) || true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (n > 0) s.sel = (s.sel + (code == KeyEvent.KEYCODE_DPAD_UP ? n - 1 : 1)) % n;
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (s.kind == SHEET_MENU && first) adjust(s.ids[s.sel], code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (first && n > 0) {
                    if (s.kind == SHEET_SERVERS) { okMain = true; e.startTracking(); } // долгое OK — меню сервера
                    else sheetSelect(s);
                }
                return true;
        }
        if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_9 && first && s.kind != SHEET_SERVERS
                && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1;
            sheetSelect(s);
            return true;
        }
        return commonDown(code, e) || true;
    }

    @Override
    public boolean onKeyLongPress(int code, KeyEvent e) {
        if (okMain && isOk(code) && view.sheet != null && view.sheet.kind == SHEET_SERVERS) {
            okMain = false;
            openCtx(view.sheet.sel);
            refresh();
        }
        return true;
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        boolean mine = code == downCode;
        if (mine) downCode = -1;
        boolean longPress = e.isCanceled() || (e.getFlags() & KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0;
        boolean act = mine && !longPress;
        switch (code) {
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_SOFT_RIGHT:
                if (act) {
                    if (view.sheet != null) back();
                    else finish(); // VPN продолжает работать
                }
                break;
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SOFT_LEFT:
                if (act) {
                    if (view.sheet != null) view.sheet = null;
                    else openMenu(-1);
                }
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
                if (act && okMain) {
                    if (view.sheet == null) toggle();
                    else if (view.sheet.kind == SHEET_SERVERS) sheetSelect(view.sheet);
                }
                okMain = false;
                break;
            case KeyEvent.KEYCODE_CALL:
                if (act && view.sheet == null) scan();
                break; // иначе PhoneWindow откроет звонилку
            default:
                return super.onKeyUp(code, e);
        }
        refresh();
        return true;
    }

    private void back() {
        BaseView.Sheet s = view.sheet;
        if (s.kind == SHEET_IMPORT) {
            cancelImport();
            return;
        }
        if (s.kind == SHEET_CTX || s.kind == SHEET_CONFIRM || (s.kind == SHEET_INFO && ctxIndex >= 0)) {
            openServers(ctxIndex);
            return;
        }
        view.sheet = null;
    }

    private void scan() {
        startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN);
    }

    // ---------------- панели ----------------

    private BaseView.Sheet sheet(int kind, String title, List<Integer> ids, int selId) {
        BaseView.Sheet s = new BaseView.Sheet();
        s.kind = kind;
        s.title = title;
        int n = ids.size();
        s.ids = new int[n];
        s.main = new String[n];
        s.value = new String[n];
        s.adjust = new boolean[n];
        for (int k = 0; k < n; k++) {
            int id = ids.get(k);
            s.ids[k] = id;
            if (id == selId) s.sel = k;
            s.adjust[k] = id == M_COLOR || id == M_THEME || id == M_FONT;
            switch (id) {
                case M_SERVERS: s.main[k] = "Серверы"; s.value[k] = String.valueOf(st.servers.size()); break;
                case M_SCAN: s.main[k] = "Сканировать QR"; break;
                case M_UPDATE: s.main[k] = "Обновить подписки"; s.value[k] = String.valueOf(st.subs.size()); break;
                case M_TEST: s.main[k] = "Проверить связь"; break;
                case M_LOG: s.main[k] = "Журнал ядра"; break;
                case M_COLOR: s.main[k] = "Цвет"; s.value[k] = ThemeColors.SEED_NAMES[st.seed]; break;
                case M_THEME: s.main[k] = "Тема"; s.value[k] = st.dark ? "Тёмная" : "Светлая"; break;
                case M_FONT: s.main[k] = "Шрифт"; s.value[k] = Math.round(Store.FONT[st.font] * 100) + " %"; break;
                case M_ABOUT: s.main[k] = "О программе"; break;
                case M_EXIT: s.main[k] = "Выход"; break;
                case C_CONNECT: s.main[k] = view.state == XrayService.OFF ? "Выбрать" : "Подключиться"; break;
                case C_INFO: s.main[k] = "Подробности"; break;
                case C_DELETE: s.main[k] = "Удалить"; break;
            }
        }
        return s;
    }

    private void openMenu(int selId) {
        ctxIndex = -1;
        List<Integer> ids = new ArrayList<>();
        if (!st.servers.isEmpty()) ids.add(M_SERVERS);
        ids.add(M_SCAN);
        if (!st.subs.isEmpty()) ids.add(M_UPDATE);
        if (view.state == XrayService.ON) ids.add(M_TEST);
        ids.add(M_LOG);
        ids.add(M_COLOR);
        ids.add(M_THEME);
        ids.add(M_FONT);
        ids.add(M_ABOUT);
        ids.add(M_EXIT);
        view.sheet = sheet(SHEET_MENU, "Меню", ids, selId);
    }

    private void openServers(int sel) {
        ctxIndex = -1;
        BaseView.Sheet s = new BaseView.Sheet();
        s.kind = SHEET_SERVERS;
        s.title = "Серверы";
        int n = st.servers.size();
        s.main = new String[n];
        s.value = new String[n];
        for (int k = 0; k < n; k++) {
            Links.Server x = st.servers.get(k);
            s.main[k] = (k == st.current ? "● " : "") + x.name;
            String sum = x.summary();
            int dot = sum.indexOf(' ');
            s.value[k] = dot > 0 ? sum.substring(0, dot) : sum;
        }
        s.sel = Math.max(0, Math.min(n - 1, sel < 0 ? st.current : sel));
        view.sheet = n == 0 ? null : s;
    }

    private void openCtx(int i) {
        if (i < 0 || i >= st.servers.size()) return;
        ctxIndex = i;
        List<Integer> ids = new ArrayList<>();
        ids.add(C_CONNECT);
        ids.add(C_INFO);
        ids.add(C_DELETE);
        view.sheet = sheet(SHEET_CTX, st.servers.get(i).name, ids, -1);
        ctxIndex = i;
    }

    private void openInfo(String title, String[] main, String[] value) {
        BaseView.Sheet s = new BaseView.Sheet();
        s.kind = SHEET_INFO;
        s.info = true;
        s.title = title;
        s.main = main;
        s.value = value;
        view.sheet = s;
    }

    private void openServerInfo(int i) {
        Links.Server x = st.servers.get(i);
        String sub = x.sub.isEmpty() ? "нет" : Uri.parse(x.sub).getHost();
        openInfo(x.name, new String[]{"Протокол", "Адрес", "Подписка"},
                new String[]{x.summary(), x.address().isEmpty() ? "—" : x.address(), sub});
    }

    private void openLog() {
        List<String> lines = new ArrayList<>();
        File f = new File(getFilesDir(), "xray.log");
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            long from = Math.max(0, len - 6000);
            raf.seek(from);
            byte[] b = new byte[(int) (len - from)];
            raf.readFully(b);
            raf.close();
            String[] all = new String(b, "UTF-8").split("\n");
            for (int k = all.length - 1; k >= (from > 0 ? 1 : 0) && lines.size() < 60; k--) {
                String l = all[k].trim();
                if (l.isEmpty()) continue;
                // «2026/12/03 23:59:01.123456 [Warning] …» → «23:59:01 W …»
                if (l.length() > 27 && l.charAt(4) == '/' && l.charAt(10) == ' ') {
                    String time = l.substring(11, 19);
                    String rest = l.substring(l.indexOf(' ', 11) + 1);
                    rest = rest.replace("[Warning] ", "W ").replace("[Error] ", "E ").replace("[Info] ", "I ");
                    l = time + " " + rest;
                }
                wrap(l, 30, lines);
            }
        } catch (Exception e) {
            lines.add("Журнал пуст");
        }
        if (lines.isEmpty()) lines.add("Журнал пуст");
        openInfo("Журнал (новое сверху)", lines.toArray(new String[0]), null);
    }

    private static void wrap(String l, int width, List<String> out) {
        while (l.length() > width) {
            int cut = l.lastIndexOf(' ', width);
            if (cut < width / 2) cut = width;
            out.add(l.substring(0, cut));
            l = "  " + l.substring(cut).trim();
        }
        out.add(l);
    }

    private void openAbout() {
        String ver = "?";
        try {
            PackageInfo p = getPackageManager().getPackageInfo(getPackageName(), 0);
            ver = p.versionName + " (" + p.versionCode + ")";
        } catch (Exception ignored) {
        }
        String core = getString(R.string.core_version);
        int dot = core.indexOf(" · ");
        openInfo("KeyVPN", new String[]{"Ядро", "Go", "Приложение"},
                new String[]{dot > 0 ? core.substring(0, dot) : core, dot > 0 ? core.substring(dot + 3) : "", ver});
    }

    private void openConfirm(int i) {
        BaseView.Sheet s = new BaseView.Sheet();
        s.kind = SHEET_CONFIRM;
        s.title = "Удалить «" + st.servers.get(i).name + "»?";
        s.main = new String[]{"Удалить", "Отмена"};
        s.sel = 1;
        view.sheet = s;
    }

    private void sheetSelect(BaseView.Sheet s) {
        if (s.kind == SHEET_SERVERS) {
            view.sheet = null;
            select(s.sel);
            return;
        }
        if (s.kind == SHEET_CONFIRM) {
            int i = ctxIndex;
            if (s.sel == 0 && i >= 0 && i < st.servers.size()) {
                boolean wasCurrent = i == st.current;
                st.remove(i);
                if (wasCurrent && view.state != XrayService.OFF) {
                    if (st.servers.isEmpty()) send(XrayService.ACTION_STOP);
                    else startVpn();
                }
                if (st.servers.isEmpty()) { view.sheet = null; ctxIndex = -1; }
                else openServers(Math.min(i, st.servers.size() - 1));
            } else {
                openServers(i);
            }
            return;
        }
        if (s.kind == SHEET_IMPORT) {
            int id = s.ids != null && s.sel >= 0 && s.sel < s.ids.length ? s.ids[s.sel] : 0;
            if (id == C_IMPORT_ADD) importOk();
            else if (id == C_IMPORT_CANCEL) cancelImport();
            return;
        }
        int id = s.ids[s.sel];
        switch (id) {
            case M_SERVERS: openServers(-1); break;
            case M_SCAN: view.sheet = null; scan(); break;
            case M_UPDATE: view.sheet = null; fetchSubs(new ArrayList<>(st.subs), false); break;
            case M_TEST: view.sheet = null; send(XrayService.ACTION_TEST); break;
            case M_LOG: openLog(); break;
            case M_ABOUT: openAbout(); break;
            case M_EXIT: view.sheet = null; finish(); break;
            case C_CONNECT: {
                int i = ctxIndex;
                view.sheet = null;
                ctxIndex = -1;
                select(i);
                break;
            }
            case C_INFO: openServerInfo(ctxIndex); break;
            case C_DELETE: openConfirm(ctxIndex); break;
            default: adjust(id, 1);
        }
    }

    private void adjust(int id, int dir) {
        switch (id) {
            case M_COLOR:
                st.seed = (st.seed + dir + ThemeColors.SEEDS.length) % ThemeColors.SEEDS.length;
                applyTheme();
                break;
            case M_THEME:
                st.dark = !st.dark;
                applyTheme();
                break;
            case M_FONT:
                st.font = Math.max(0, Math.min(Store.FONT.length - 1, st.font + dir));
                view.setFontScale(Store.FONT[st.font]);
                break;
            default:
                return;
        }
        st.save();
        openMenu(id);
    }
}
