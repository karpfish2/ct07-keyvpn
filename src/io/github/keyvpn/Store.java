package io.github.keyvpn;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Настройки и список серверов (filesDir/servers.json). Только процесс UI пишет сюда. */
final class Store {
    static final float[] FONT = {0.88f, 1f, 1.12f, 1.25f, 1.3f};

    int seed, font;
    boolean dark;
    /** Индекс выбранного сервера в servers. */
    int current;
    final List<Links.Server> servers = new ArrayList<>();
    /** Ссылки подписок. */
    final List<String> subs = new ArrayList<>();

    private final SharedPreferences p;
    private final File file;

    Store(Context c) {
        p = c.getSharedPreferences("settings", Context.MODE_PRIVATE);
        seed = clamp(p.getInt("seed", ThemeColors.defaultSeed(c, 2)), ThemeColors.SEEDS.length);
        dark = p.getBoolean("dark", true);
        font = clamp(p.getInt("font", 1), FONT.length);
        file = new File(c.getFilesDir(), "servers.json");
        load();
    }

    private static int clamp(int v, int n) {
        return Math.max(0, Math.min(n - 1, v));
    }

    void save() {
        p.edit().putInt("seed", seed).putBoolean("dark", dark).putInt("font", font).apply();
    }

    private void load() {
        servers.clear();
        subs.clear();
        try {
            JSONObject o = new JSONObject(read(new FileInputStream(file)));
            JSONArray a = o.getJSONArray("servers");
            for (int i = 0; i < a.length(); i++) servers.add(Links.Server.fromJson(a.getJSONObject(i)));
            JSONArray s = o.optJSONArray("subs");
            if (s != null) for (int i = 0; i < s.length(); i++) subs.add(s.getString(i));
            current = o.optInt("current", 0);
        } catch (Exception ignored) {
            current = 0;
        }
        current = servers.isEmpty() ? 0 : clamp(current, servers.size());
    }

    void saveServers() {
        try {
            JSONArray a = new JSONArray();
            for (Links.Server s : servers) a.put(s.toJson());
            JSONArray su = new JSONArray();
            for (String s : subs) su.put(s);
            JSONObject o = new JSONObject().put("servers", a).put("subs", su).put("current", current);
            File tmp = new File(file.getPath() + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(o.toString().getBytes("UTF-8"));
            out.getFD().sync();
            out.close();
            tmp.renameTo(file);
        } catch (Exception ignored) {
        }
    }

    Links.Server currentServer() {
        return servers.isEmpty() ? null : servers.get(clamp(current, servers.size()));
    }

    /**
     * Добавить серверы (дубликаты по ссылке пропускаются). sub — подписка, из которой они пришли:
     * её старые серверы заменяются новыми. Возвращает число новых. Текущий сервер при импорте
     * не меняется: новый список не должен незаметно переключать туннель.
     */
    int add(List<Links.Server> list, String sub) {
        Links.Server cur = currentServer();
        if (sub != null) {
            if (!subs.contains(sub)) subs.add(sub);
            for (int i = servers.size() - 1; i >= 0; i--) {
                if (sub.equals(servers.get(i).sub)) servers.remove(i);
            }
        }
        int added = 0, first = -1;
        for (Links.Server s : list) {
            if (indexOf(s.link) >= 0) continue;
            if (sub != null) s.sub = sub;
            servers.add(s);
            if (first < 0) first = servers.size() - 1;
            added++;
        }
        int keep = cur != null ? indexOf(cur.link) : -1;
        current = keep >= 0 ? keep : first >= 0 ? first : 0;
        current = servers.isEmpty() ? 0 : clamp(current, servers.size());
        saveServers();
        return added;
    }

    int indexOf(String link) {
        for (int i = 0; i < servers.size(); i++) if (servers.get(i).link.equals(link)) return i;
        return -1;
    }

    void remove(int i) {
        Links.Server s = servers.remove(i);
        if (!s.sub.isEmpty()) {
            boolean left = false;
            for (Links.Server o : servers) if (s.sub.equals(o.sub)) left = true;
            if (!left) subs.remove(s.sub);
        }
        if (current > i || current >= servers.size()) current = Math.max(0, current - 1);
        saveServers();
    }

    static String read(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return out.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    // ---------------- форматирование ----------------

    static String bytes(long b) {
        if (b < 1024) return b + " Б";
        String[] u = {"КБ", "МБ", "ГБ"};
        double v = b / 1024.0;
        int k = 0;
        while (v >= 1024 && k < u.length - 1) { v /= 1024; k++; }
        if (v >= 100 || k == 0) return Math.round(v) + " " + u[k];
        return String.format(Locale.US, "%.1f", v).replace('.', ',') + " " + u[k];
    }

    static String duration(long ms) {
        long s = ms / 1000;
        if (s < 3600) return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
        return String.format(Locale.US, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60);
    }

    static String plural(int n, String one, String few, String many) {
        int m10 = n % 10, m100 = n % 100;
        if (m10 == 1 && m100 != 11) return one;
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few;
        return many;
    }
}
