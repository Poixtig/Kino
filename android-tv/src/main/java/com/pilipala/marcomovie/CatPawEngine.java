package com.pilipala.marcomovie;

import android.content.Context;
import com.pilipala.catpaw.CatPawHost;
import java.io.IOException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.Map;
import org.json.JSONObject;

final class CatPawEngine implements SourceEngine {
    static boolean eligible(Cms.Site site) {
        return site != null && site.api != null && site.api.startsWith("catpaw://");
    }

    private final Context appContext;
    private final Cms.Config config;
    private final Cms.Site site;
    private final CatPawHost host;
    private final String api;

    CatPawEngine(MainActivity activity, Cms.Site site) {
        this(activity, activity != null ? activity.config : null, site);
    }

    CatPawEngine(MainActivity activity, Cms.Config config, Cms.Site site) {
        this.appContext = activity != null ? activity.getApplicationContext() : null;
        this.config = config;
        this.site = site;
        this.host = new CatPawHost(activity);
        this.api = site.api;
    }

    private String query(String... pairs) throws Exception {
        StringBuilder address = new StringBuilder(api);
        for (int i = 0; i < pairs.length; i += 2) {
            address.append(address.indexOf("?") < 0 ? '?' : '&');
            address.append(URLEncoder.encode(pairs[i], "UTF-8"))
                    .append('=')
                    .append(URLEncoder.encode(pairs[i + 1], "UTF-8"));
        }
        int timeoutMs =
                0;
        return host.read(
                address.toString(),
                new CatPawHost.ConnectionObserver() {
                    @Override
                    public void opened(java.net.HttpURLConnection connection)
                            throws java.io.IOException {
                        RequestScope.attach(connection);
                    }

                    @Override
                    public void closed(java.net.HttpURLConnection connection) {
                        RequestScope.detach(connection);
                    }
                },
                timeoutMs);
    }

    public String home() throws Exception {
        return query();
    }

    public String homeVideos() throws Exception {
        return query();
    }

    public String category(String id, int page) throws Exception {
        return query("ac", "detail", "t", id, "pg", "" + page);
    }

    public String category(String id, int page, Map<String, String> filters) throws Exception {
        return query(
                "ac",
                "detail",
                "t",
                id,
                "pg",
                "" + page,
                "filter",
                "true",
                "ext",
                new JSONObject(filters).toString());
    }

    public String detail(String id) throws Exception {
        return query("ac", "detail", "ids", id);
    }

    public String search(String word, int page) throws Exception {
        return query("wd", word, "pg", "" + page);
    }

    public String player(String flag, String id) throws Exception {
        try {
            JSONObject result = new JSONObject(query("play", id, "flag", flag));
            resolveLocal(result);
            String url = result.optString("url", "").trim();
            if (!url.isEmpty() || result.opt("url") instanceof org.json.JSONArray) {
                return result.toString();
            }
            String recovered = tryDirectNetdiskFallback(flag, id);
            if (recovered != null && !recovered.isEmpty()) {
                return recovered;
            }
            return result.toString();
        } catch (Exception err) {
            String recovered = tryDirectNetdiskFallback(flag, id);
            if (recovered != null && !recovered.isEmpty()) {
                return recovered;
            }
            String friendly = buildNetdiskPlayFailureMessage(flag, err);
            if (friendly != null) {
                throw new IOException(friendly, err);
            }
            throw err;
        }
    }

    private String tryDirectNetdiskFallback(String flag, String id) {
        if (appContext == null || config == null || site == null) return null;
        String drive = TvCloudShareResolver.detectDriveFromLineName(flag);
        if (!"quark".equals(drive) && !"uc".equals(drive)) return null;
        Map<String, String> approved =
                NetdiskCookieSync.approvedCredentials(appContext, config, site);
        try {
            if ("quark".equals(drive) && approved.containsKey("quark")) {
                TvCloudShareResolver.QuarkShareSpec spec =
                        TvCloudShareResolver.parseQuarkShareSpec(id);
                if (spec != null) {
                    return TvCloudShareResolver.resolveQuarkSharePlayerJson(
                            appContext, config, site, spec, approved.get("quark"), flag);
                }
            } else if ("uc".equals(drive) && approved.containsKey("uc")) {
                return TvCloudShareResolver.resolveUcSharePlayerJson(
                        appContext, config, site, id, approved.get("uc"), approved.get("uc_tv"));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static String driveLabelForMessage(String drive) {
        if ("quark".equals(drive)) return "夸克网盘";
        if ("uc".equals(drive)) return "UC网盘";
        if ("baidu".equals(drive)) return "百度网盘";
        if ("ali".equals(drive)) return "阿里云盘";
        if ("115".equals(drive)) return "115网盘";
        if ("189".equals(drive)) return "天翼云盘";
        if ("139".equals(drive)) return "移动云盘";
        if ("123".equals(drive)) return "123云盘";
        if ("thunder".equals(drive)) return "迅雷云盘";
        if ("pikpak".equals(drive)) return "PikPak";
        return "";
    }

    private String buildNetdiskPlayFailureMessage(String flag, Exception err) {
        String msg = err == null || err.getMessage() == null ? "" : err.getMessage();
        if (!msg.contains("HTTP 500") && !msg.contains("HTTP 401") && !msg.contains("HTTP 403")) {
            return null;
        }
        String drive = TvCloudShareResolver.detectDriveFromLineName(flag);
        if (drive.isEmpty()) return null;
        String label = driveLabelForMessage(drive);
        if (appContext != null) {
            Map<String, String> approved =
                    config != null && site != null
                            ? NetdiskCookieSync.approvedCredentials(appContext, config, site)
                            : Collections.<String, String>emptyMap();
            if (!approved.containsKey(drive)) {
                if (NetdiskCookieSync.hasVaultCredential(appContext, drive)) {
                    return "该网盘（" + label + "）尚未同步到此片源，请在「网盘」页点击「同步到全部源」";
                }
                return "该网盘（" + label + "）未登录到全源凭据库，请在「网盘」页扫码并点击「同步到全部源」";
            }
        }
        return "该网盘（" + label + "）线路解析失败（可能分享链接已失效或凭据已过期），请切换其他线路或重新扫码";
    }

    private Object resolveLocal(Object value) throws Exception {
        if (value instanceof String && ((String) value).startsWith("catpaw://"))
            return host.resolve((String) value);
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                object.put(key, resolveLocal(object.opt(key)));
            }
        } else if (value instanceof org.json.JSONArray) {
            org.json.JSONArray array = (org.json.JSONArray) value;
            for (int i = 0; i < array.length(); i++) array.put(i, resolveLocal(array.opt(i)));
        }
        return value;
    }

    public boolean requiresExternalRuntime() {
        return false;
    }
}
