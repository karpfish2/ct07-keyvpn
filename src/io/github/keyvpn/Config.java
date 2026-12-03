package io.github.keyvpn;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Полный конфиг Xray для выбранного сервера: вход TUN (fd от VpnService), всё через выход proxy,
 * кроме частных сетей (без geo-файлов: экономия ОЗУ); DNS из туннеля отвечает само ядро.
 */
final class Config {
    /** Адреса внутри туннеля (их же задаёт XrayService.Builder). */
    static final String TUN_ADDR = "10.10.14.1", TUN_DNS = "10.10.14.2";
    static final String TUN_ADDR6 = "fd00:10:14::1";

    private static final String[] PRIVATE = {
            "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10",
            "127.0.0.0/8", "224.0.0.0/4", "255.255.255.255/32", "fc00::/7", "fe80::/10", "ff00::/8",
    };

    private Config() {}

    static String build(Links.Server s, String logPath) throws Exception {
        JSONObject c;
        if (s.isJson()) {
            c = new JSONObject(s.link);
            JSONArray outs = c.getJSONArray("outbounds");
            ensureProxyTag(c, outs);
            ensureOut(outs, "direct", "freedom");
            ensureOut(outs, "block", "blackhole");
            ensureOut(outs, "dns-out", "dns");
            JSONObject routing = c.optJSONObject("routing");
            if (routing == null) c.put("routing", routing = new JSONObject());
            JSONArray rules = routing.optJSONArray("rules");
            JSONArray nr = new JSONArray();
            nr.put(dnsRule());
            nr.put(privateRule());
            if (rules != null) for (int i = 0; i < rules.length(); i++) nr.put(rules.get(i));
            routing.put("rules", nr);
            if (!c.has("dns")) c.put("dns", dns());
        } else {
            c = new JSONObject();
            JSONArray outs = new JSONArray();
            outs.put(Links.outbound(s.link)); // первый выход — по умолчанию
            outs.put(new JSONObject().put("tag", "direct").put("protocol", "freedom"));
            outs.put(new JSONObject().put("tag", "block").put("protocol", "blackhole"));
            outs.put(new JSONObject().put("tag", "dns-out").put("protocol", "dns"));
            c.put("outbounds", outs);
            c.put("routing", new JSONObject().put("domainStrategy", "AsIs")
                    .put("rules", new JSONArray().put(dnsRule()).put(privateRule())));
            c.put("dns", dns());
        }
        c.put("log", new JSONObject().put("loglevel", "warning").put("error", logPath).put("access", "none"));
        c.put("inbounds", new JSONArray().put(new JSONObject()
                .put("tag", "tun").put("protocol", "tun")
                .put("settings", new JSONObject().put("name", "xray0").put("mtu", 1500))
                .put("sniffing", new JSONObject().put("enabled", true)
                        .put("destOverride", new JSONArray().put("http").put("tls").put("quic"))
                        .put("routeOnly", true))));
        c.put("stats", new JSONObject());
        JSONObject policy = c.optJSONObject("policy");
        if (policy == null) c.put("policy", policy = new JSONObject());
        JSONObject levels = policy.optJSONObject("levels");
        if (levels == null) policy.put("levels", levels = new JSONObject());
        JSONObject l0 = levels.optJSONObject("0");
        if (l0 == null) levels.put("0", l0 = new JSONObject());
        if (!l0.has("bufferSize")) l0.put("bufferSize", 4); // КБ на соединение: 512 МБ ОЗУ
        policy.put("system", new JSONObject().put("statsOutboundUplink", true).put("statsOutboundDownlink", true));
        c.remove("api");
        c.remove("observatory");
        c.remove("burstObservatory");
        return c.toString();
    }

    private static JSONObject dns() throws JSONException {
        // запросы ядра к этим серверам идут через proxy; AAAA не отвечаем — у CT07 нет IPv6-выхода
        return new JSONObject().put("servers", new JSONArray().put("1.1.1.1").put("8.8.8.8"))
                .put("queryStrategy", "UseIPv4");
    }

    private static JSONObject dnsRule() throws JSONException {
        return new JSONObject().put("inboundTag", new JSONArray().put("tun")).put("port", "53")
                .put("outboundTag", "dns-out");
    }

    private static JSONObject privateRule() throws JSONException {
        JSONArray ip = new JSONArray();
        for (String p : PRIVATE) ip.put(p);
        return new JSONObject().put("ip", ip).put("outboundTag", "direct");
    }

    private static void ensureOut(JSONArray outs, String tag, String proto) throws JSONException {
        for (int i = 0; i < outs.length(); i++) {
            if (tag.equals(outs.getJSONObject(i).optString("tag"))) return;
        }
        outs.put(new JSONObject().put("tag", tag).put("protocol", proto));
    }

    /** Счётчики трафика смотрят выход "proxy": если такого тега нет, им становится первый выход. */
    private static void ensureProxyTag(JSONObject c, JSONArray outs) throws JSONException {
        for (int i = 0; i < outs.length(); i++) {
            if ("proxy".equals(outs.getJSONObject(i).optString("tag"))) return;
        }
        if (outs.length() == 0) throw new IllegalArgumentException("в конфиге нет outbounds");
        JSONObject first = outs.getJSONObject(0);
        String old = first.optString("tag");
        first.put("tag", "proxy");
        JSONObject routing = c.optJSONObject("routing");
        JSONArray rules = routing != null ? routing.optJSONArray("rules") : null;
        if (old.isEmpty() || rules == null) return;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r != null && old.equals(r.optString("outboundTag"))) r.put("outboundTag", "proxy");
        }
    }
}
