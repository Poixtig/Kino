package com.pilipala.marcomovie;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Direct Quark & UC share playback resolver and loopback lease proxy for Android TV.
 *
 * <p>Allows FTY {@code *Guard} sources (such as {@code csp_WoGGGuard}) to play user-approved Quark
 * and UC web-cookie shares cleanly without triggering spurious spider QR login popups or failing on
 * dead plugin-internal loopback ports ({@code 127.0.0.1:6677}).
 */
final class TvCloudShareResolver {
    static final String ACTION = "mm_cloud_share";

    private static final String QUARK_DRIVE_BASE = "https://drive-pc.quark.cn";
    private static final String QUARK_REFERER = "https://pan.quark.cn/";
    private static final String QUARK_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 "
                    + "Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch";

    private static final String UC_API_BASE = "https://pc-api.uc.cn";
    private static final String UC_ORIGIN = "https://drive.uc.cn";
    private static final String UC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) uc-cloud-drive/2.5.20 Chrome/100.0.4896.160 Safari/537.36";

    private static final String TEMP_FOLDER_NAME = "marco_temp";
    private static final long LEASE_TTL_MS = 6L * 3600L * 1000L;
    private static final long RESOLVED_URL_TTL_MS = 3L * 60L * 1000L;
    private static final int MAX_LEASES = 48;
    static final int PARALLEL_LANES = 6;
    static final int PARALLEL_SLICE_BYTES = 512 * 1024;
    static volatile long parallelMinFileBytes = 16L * 1024L * 1024L;
    static volatile long parallelMinSpanBytes = 2L * 1024L * 1024L;

    private static final ConcurrentHashMap<String, StreamLease> LEASES = new ConcurrentHashMap<>();
    private static final ThreadPoolExecutor PREFETCH_POOL = createPrefetchPool();
    private static final ExecutorService DISCONNECT_POOL =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "tv-cloud-disconnect");
                        t.setDaemon(true);
                        return t;
                    });

    private static ThreadPoolExecutor createPrefetchPool() {
        ThreadPoolExecutor pool =
                new ThreadPoolExecutor(
                        12,
                        12,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(64),
                        r -> {
                            Thread t = new Thread(r, "tv-cloud-range");
                            t.setDaemon(true);
                            return t;
                        });
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    interface AccessGuard {
        boolean isCurrent();
    }

    static final class CloudAuthExpiredException extends IOException {
        CloudAuthExpiredException(String message) {
            super(message);
        }
    }

    static final class StreamLease {
        final String id = UUID.randomUUID().toString().replace("-", "");
        final String upstreamUrl;
        final Map<String, String> headers;
        final String cookieDomainSuffix;
        final AccessGuard guard;
        final long expiresAtMs;
        volatile String resolvedUrl;
        volatile long resolvedAtMs;

        StreamLease(
                String upstreamUrl,
                Map<String, String> headers,
                String cookieDomainSuffix,
                AccessGuard guard) {
            this.upstreamUrl = upstreamUrl;
            this.headers =
                    headers == null
                            ? Collections.<String, String>emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.cookieDomainSuffix =
                    cookieDomainSuffix == null ? "" : cookieDomainSuffix.toLowerCase(Locale.ROOT);
            this.guard = guard;
            this.expiresAtMs = System.currentTimeMillis() + LEASE_TTL_MS;
        }

        String cachedResolvedUrl() {
            String u = resolvedUrl;
            if (u == null || u.isEmpty()) return null;
            if (System.currentTimeMillis() - resolvedAtMs > RESOLVED_URL_TTL_MS) {
                resolvedUrl = null;
                return null;
            }
            return u;
        }

        void cacheResolvedUrl(String finalUrl) {
            if (finalUrl != null && !finalUrl.isEmpty()) {
                resolvedUrl = finalUrl;
                resolvedAtMs = System.currentTimeMillis();
            }
        }

        void invalidateResolvedUrl() {
            resolvedUrl = null;
            resolvedAtMs = 0L;
        }
    }

    static final class QuarkShareSpec {
        final String shareId;
        final String fid;
        final String shareToken;
        final String fileToken;
        final String pdirFid;
        final String passcode;
        final long expectedSize;
        final boolean allowTokenSwap;

        QuarkShareSpec(
                String shareId,
                String fid,
                String shareToken,
                String fileToken,
                String pdirFid,
                String passcode,
                long expectedSize,
                boolean allowTokenSwap) {
            this.shareId = shareId == null ? "" : shareId.trim();
            this.fid = fid == null ? "" : fid.trim();
            this.shareToken = shareToken == null ? "" : shareToken.trim();
            this.fileToken = fileToken == null ? "" : fileToken.trim();
            this.pdirFid = (pdirFid == null || pdirFid.trim().isEmpty()) ? "0" : pdirFid.trim();
            this.passcode = passcode == null ? "" : passcode.trim();
            this.expectedSize = Math.max(0L, expectedSize);
            this.allowTokenSwap = allowTokenSwap;
        }
    }

    private static final class HttpRes {
        final int code;
        final String body;

        HttpRes(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private static final class ResolvedShareFile {
        final String fid;
        final String stoken;
        final String fileToken;
        final String parentFid;

        ResolvedShareFile(String fid, String stoken, String fileToken, String parentFid) {
            this.fid = fid;
            this.stoken = stoken;
            this.fileToken = fileToken;
            this.parentFid = parentFid;
        }
    }

    private TvCloudShareResolver() {}

    static String detectDriveFromLineName(String flag) {
        if (flag == null || flag.trim().isEmpty()) return "";
        String lower = flag.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("夸父")
                || lower.contains("夸克")
                || lower.contains("quark")
                || lower.contains("kuake")) {
            return "quark";
        }
        if (lower.contains("优汐")
                || lower.contains("优视")
                || lower.contains("ucpan")
                || lower.contains("uc4k")
                || lower.contains("ucgo")
                || lower.startsWith("uc")
                || lower.contains(" uc")
                || lower.contains("_uc")
                || lower.contains("-uc")) {
            return "uc";
        }
        if (lower.contains("嘟嘟") || lower.contains("百度") || lower.contains("baidu")) {
            return "baidu";
        }
        if (lower.contains("阿狸")
                || lower.contains("阿里")
                || lower.contains("aliyun")
                || lower.contains("alipan")) {
            return "ali";
        }
        if (lower.contains("115")) return "115";
        if (lower.contains("天翼") || lower.contains("189") || lower.contains("tianyi")) return "189";
        if (lower.contains("移动")
                || lower.contains("139")
                || lower.contains("和彩云")
                || lower.contains("ydyun")) {
            return "139";
        }
        if (lower.contains("123")) return "123";
        if (lower.contains("迅雷") || lower.contains("thunder") || lower.contains("xunlei"))
            return "thunder";
        if (lower.contains("光鸭") || lower.contains("pikpak") || lower.contains("guangya"))
            return "pikpak";
        return "";
    }

    static boolean isFtyLocalProxyUrl(String address) {
        if (address == null || address.trim().isEmpty()) return false;
        try {
            String normalized = Cms.normalizeHttp(address.trim());
            URI uri = URI.create(normalized);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo() == null
                    && uri.getPort() >= 6677
                    && uri.getPort() < 7000;
        } catch (Exception invalid) {
            return false;
        }
    }

    static boolean deliversLocalProxyBytes(String url, Map<String, String> headers) {
        if (url == null || url.trim().isEmpty()) return false;
        HttpURLConnection conn = null;
        try {
            conn = ProxyAddress.openHttpConnection(new URL(url));
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(3000);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            conn.setRequestProperty("Range", "bytes=0-15");
            int status = conn.getResponseCode();
            if (status != 200 && status != 206) return false;
            try (InputStream input = conn.getInputStream()) {
                return input.read() >= 0;
            }
        } catch (IOException unavailable) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static QuarkShareSpec parseQuarkShareSpec(String rawId) {
        if (rawId == null) return null;
        String trimmed = rawId.trim();
        if (trimmed.isEmpty()) return null;

        if ((trimmed.startsWith("%7B") || trimmed.startsWith("%7b")) && trimmed.length() <= 8192) {
            try {
                String decoded = URLDecoder.decode(trimmed, "UTF-8").trim();
                if (decoded.startsWith("{")) trimmed = decoded;
            } catch (Exception ignored) {
            }
        } else if (trimmed.startsWith("eyJ")
                && trimmed.indexOf('.') < 0
                && trimmed.length() >= 16) {
            try {
                byte[] decoded = decodeBase64Loose(trimmed);
                if (decoded.length >= 2 && decoded[0] == '{') {
                    trimmed = new String(decoded, StandardCharsets.UTF_8).trim();
                }
            } catch (Exception ignored) {
            }
        }

        if (trimmed.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                String fid = optNonNullString(obj, "fid", "file_id", "fileId");
                if (fid.isEmpty()) {
                    String candId = optNonNullString(obj, "id");
                    if (isHex32(candId)) fid = candId;
                }
                String shareId =
                        optNonNullString(
                                obj,
                                "sId",
                                "sid",
                                "pwd_id",
                                "pwdId",
                                "share_id",
                                "shareId",
                                "share");
                if (shareId.isEmpty()) {
                    shareId =
                            extractQuarkShareIdFromUrl(
                                    optNonNullString(obj, "url", "share_url", "shareUrl"));
                }
                String shareToken =
                        decodeUrlTokenIfEncoded(
                                optNonNullString(
                                        obj, "sToken", "stoken", "share_token", "shareToken"));
                String fileToken =
                        optNonNullString(
                                obj,
                                "share_fid_token",
                                "fid_token",
                                "fidToken",
                                "fileToken",
                                "file_token");
                String pdirFid =
                        optNonNullString(
                                obj, "pdir_fid", "pdirFid", "parent", "parent_fid", "pdir");
                String passcode = optNonNullString(obj, "passcode", "pwd", "share_pwd", "code");
                long size = obj.optLong("size", 0L);
                if (!shareId.isEmpty() && !fid.isEmpty()) {
                    return new QuarkShareSpec(
                            shareId, fid, shareToken, fileToken, pdirFid, passcode, size, false);
                }
            } catch (Exception ignored) {
                return null;
            }
            return null;
        }

        if (trimmed.regionMatches(true, 0, "mmquark://", 0, 10)) {
            try {
                URI u = URI.create(trimmed);
                String q = u.getRawQuery();
                if (q == null || q.isEmpty()) return null;
                Map<String, String> map = new LinkedHashMap<>();
                for (String pair : q.split("&")) {
                    if (pair.isEmpty()) continue;
                    String[] kv = pair.split("=", 2);
                    map.put(
                            URLDecoder.decode(kv[0], "UTF-8"),
                            kv.length == 2 ? URLDecoder.decode(kv[1], "UTF-8") : "");
                }
                String shareId = map.containsKey("pwd_id") ? map.get("pwd_id") : map.get("sId");
                String fid = map.get("fid");
                if (shareId != null && !shareId.isEmpty() && fid != null && !fid.isEmpty()) {
                    return new QuarkShareSpec(
                            shareId,
                            fid,
                            map.get("stoken"),
                            map.get("share_fid_token"),
                            map.get("pdir_fid"),
                            map.get("passcode"),
                            0L,
                            false);
                }
            } catch (Exception ignored) {
                return null;
            }
            return null;
        }

        String[] delimiterRegexes = {"\\+\\+", "\\*\\*\\*", "\\*", "\\|", "&&"};
        for (String delimiterRegex : delimiterRegexes) {
            if ("\\|".equals(delimiterRegex)
                    && (trimmed.regionMatches(true, 0, "http://", 0, 7)
                            || trimmed.regionMatches(true, 0, "https://", 0, 8))) {
                continue;
            }
            String[] rawParts = trimmed.split(delimiterRegex, -1);
            if (rawParts.length < 3) continue;
            String[] parts = new String[rawParts.length];
            for (int i = 0; i < rawParts.length; i++) {
                parts[i] = rawParts[i] == null ? "" : rawParts[i].trim();
            }
            for (int i = 0; i + 2 < parts.length; i++) {
                if (isHex32(parts[i]) && isQuarkFileToken(parts[i + 1])) {
                    String sid =
                            isQuarkShareIdToken(parts[i + 2])
                                    ? parts[i + 2]
                                    : extractQuarkShareIdFromUrl(parts[i + 2]);
                    if (!sid.isEmpty()) {
                        String st =
                                i + 3 < parts.length ? decodeUrlTokenIfEncoded(parts[i + 3]) : "";
                        return new QuarkShareSpec(
                                sid,
                                parts[i],
                                st,
                                parts[i + 1],
                                "0",
                                "",
                                0L,
                                isHex32(parts[i + 1]));
                    }
                }
            }
            for (int i = 0; i + 3 < parts.length; i++) {
                String sid =
                        isQuarkShareIdToken(parts[i])
                                ? parts[i]
                                : extractQuarkShareIdFromUrl(parts[i]);
                if (!sid.isEmpty() && isHex32(parts[i + 2]) && isQuarkFileToken(parts[i + 3])) {
                    String middle = decodeUrlTokenIfEncoded(parts[i + 1]);
                    String pass = middle.matches("[A-Za-z0-9]{4}") ? middle : "";
                    String st = pass.isEmpty() ? middle : "";
                    return new QuarkShareSpec(
                            sid,
                            parts[i + 2],
                            st,
                            parts[i + 3],
                            "0",
                            pass,
                            0L,
                            isHex32(parts[i + 3]));
                }
            }
            for (int i = 0; i + 2 < parts.length; i++) {
                String sid =
                        isQuarkShareIdToken(parts[i])
                                ? parts[i]
                                : extractQuarkShareIdFromUrl(parts[i]);
                if (!sid.isEmpty() && isHex32(parts[i + 1]) && isQuarkFileToken(parts[i + 2])) {
                    String st = i + 3 < parts.length ? decodeUrlTokenIfEncoded(parts[i + 3]) : "";
                    return new QuarkShareSpec(
                            sid,
                            parts[i + 1],
                            st,
                            parts[i + 2],
                            "0",
                            "",
                            0L,
                            isHex32(parts[i + 2]));
                }
            }
            // Also support CatPaw/Wex ordered share tuples:
            // [..., shareId/url, fid(hex32), ...] or [..., fid(hex32), ..., shareId/url, ...]
            String foundSid = "";
            String foundFid = "";
            String foundFt = "";
            String foundSt = "";
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i];
                if (p.isEmpty()) continue;
                String urlSid = extractQuarkShareIdFromUrl(p);
                if (foundSid.isEmpty() && !urlSid.isEmpty()) {
                    foundSid = urlSid;
                    continue;
                }
                if (foundFid.isEmpty() && isHex32(p)) {
                    foundFid = p;
                    continue;
                }
                if (foundSid.isEmpty() && isQuarkShareIdToken(p) && p.length() >= 10) {
                    foundSid = p;
                    continue;
                }
                if (!foundFid.isEmpty() && foundFt.isEmpty() && isQuarkFileToken(p)) {
                    foundFt = p;
                    continue;
                }
                if (foundSt.isEmpty() && p.length() >= 16 && p.length() <= 256 && p.contains("=")) {
                    foundSt = decodeUrlTokenIfEncoded(p);
                }
            }
            if (!foundSid.isEmpty() && !foundFid.isEmpty()) {
                return new QuarkShareSpec(
                        foundSid, foundFid, foundSt, foundFt, "0", "", 0L, isHex32(foundFt));
            }
        }
        return null;
    }

    /**
     * Resolves a Quark share episode using the site-authorized Quark web cookie via official {@code
     * drive-pc.quark.cn} APIs and returns a CatVod player JSON with loopback proxy lease URLs.
     */
    static String resolveQuarkSharePlayerJson(
            Context context,
            Cms.Config config,
            Cms.Site site,
            QuarkShareSpec spec,
            String grantedCookie,
            String flag)
            throws IOException, JSONException {
        if (context == null
                || spec == null
                || spec.shareId.isEmpty()
                || spec.fid.isEmpty()
                || grantedCookie == null
                || grantedCookie.trim().isEmpty()
                || ProxyAddress.port <= 0) {
            return null;
        }
        final Context app = context.getApplicationContext();
        final String granted = grantedCookie.trim();
        final AccessGuard guard =
                () ->
                        granted.equals(
                                NetdiskCookieSync.approvedCredentials(app, config, site)
                                        .get("quark"));
        if (!guard.isCurrent()) return null;

        Map<String, String> cookies = new LinkedHashMap<>(parseCookieMap(granted));
        String tempDirFid = ensureQuarkTempFolder(cookies, guard);
        if (tempDirFid.isEmpty() || !guard.isCurrent()) return null;
        trimQuarkTempFolderBestEffort(tempDirFid, cookies, guard);

        String ownedFid = "";
        if (!spec.shareToken.isEmpty() && !spec.fileToken.isEmpty()) {
            ownedFid =
                    saveQuarkShareFile(
                            spec.shareId,
                            spec.fid,
                            spec.shareToken,
                            spec.fileToken,
                            spec.pdirFid,
                            tempDirFid,
                            spec.expectedSize,
                            cookies,
                            guard);
        }
        if (ownedFid.isEmpty() && guard.isCurrent()) {
            ResolvedShareFile refreshed = refreshQuarkShareFile(spec, cookies, guard);
            if (refreshed != null && guard.isCurrent()) {
                ownedFid =
                        saveQuarkShareFile(
                                spec.shareId,
                                refreshed.fid,
                                refreshed.stoken,
                                refreshed.fileToken,
                                refreshed.parentFid,
                                tempDirFid,
                                spec.expectedSize,
                                cookies,
                                guard);
            }
        }
        if (ownedFid.isEmpty() || !guard.isCurrent()) return null;

        List<String> qualityPairs = new ArrayList<>();
        boolean preferTranscoded =
                flag != null && (flag.contains("智") || flag.contains("普画") || flag.contains("流畅"));

        // 1. Original download URL (原画 / 4K HDR)
        String originalProxyUrl = null;
        String dlUrl = QUARK_DRIVE_BASE + "/1/clouddrive/file/download?pr=ucpro&fr=pc";
        JSONObject dlBody = new JSONObject().put("fids", new JSONArray().put(ownedFid));
        HttpRes dlRes = null;
        JSONObject dlJson = null;
        int dlCode = -1;
        for (int attempt = 0; attempt < 2 && guard.isCurrent(); attempt++) {
            dlRes =
                    httpRequest(
                            "POST",
                            dlUrl,
                            quarkCookieHeaders(cookies, true),
                            dlBody.toString(),
                            cookies);
            checkQuarkAuthFailure(dlRes);
            dlJson = parseJsonSafe(dlRes.body);
            dlCode = dlJson == null ? -1 : dlJson.optInt("code", 0);
            if (dlRes.code == 200
                    && dlJson != null
                    && dlJson.optInt("status", 200) == 200
                    && dlCode == 0) {
                break;
            }
            if (attempt == 0 && (dlRes.code == 404 || dlCode == 21001)) {
                try {
                    Thread.sleep(350L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                continue;
            }
            break;
        }
        if (dlRes != null
                && dlRes.code == 200
                && dlJson != null
                && dlJson.optInt("status", 200) == 200
                && dlCode == 0) {
            JSONArray rows = dlJson.optJSONArray("data");
            JSONObject row = rows != null && rows.length() > 0 ? rows.optJSONObject(0) : null;
            if (row != null) {
                long actualSize = row.optLong("size", 0L);
                if (spec.expectedSize <= 0L
                        || actualSize <= 0L
                        || actualSize == spec.expectedSize) {
                    String address = normalizeHttpsUrl(row.optString("download_url", ""));
                    if (address != null) {
                        Map<String, String> mediaHeaders = buildQuarkMediaHeaders(address, cookies);
                        originalProxyUrl = registerLease(address, mediaHeaders, ".quark.cn", guard);
                    }
                }
            }
        }

        // 2. Transcoded fMP4 variants (4K / 2K / 超清 / 高清 / 流畅)
        List<String> transcodedPairs = new ArrayList<>();
        JSONObject topTranscodedVariant = null;
        try {
            String playApi = QUARK_DRIVE_BASE + "/1/clouddrive/file/v2/play?pr=ucpro&fr=pc";
            JSONObject playBody =
                    new JSONObject()
                            .put("fid", ownedFid)
                            .put("resolutions", "4k,2k,super,high,normal,low")
                            .put("supports", "fmp4");
            HttpRes pRes =
                    httpRequest(
                            "POST",
                            playApi,
                            quarkCookieHeaders(cookies, true),
                            playBody.toString(),
                            cookies);
            checkQuarkAuthFailure(pRes);
            JSONObject pJson = parseJsonSafe(pRes.body);
            JSONObject pData = pJson != null ? pJson.optJSONObject("data") : null;
            JSONArray vList = pData != null ? pData.optJSONArray("video_list") : null;
            if (vList != null) {
                List<JSONObject> sorted = new ArrayList<>();
                for (int i = 0; i < vList.length(); i++) {
                    JSONObject v = vList.optJSONObject(i);
                    if (v != null) sorted.add(v);
                }
                Collections.sort(
                        sorted,
                        (a, b) ->
                                Integer.compare(
                                        quarkResolutionRank(b.optString("resolution", "")),
                                        quarkResolutionRank(a.optString("resolution", ""))));
                for (JSONObject v : sorted) {
                    JSONObject vi = v.optJSONObject("video_info");
                    String u = normalizeHttpsUrl(vi != null ? vi.optString("url", "") : "");
                    if (u == null) continue;
                    if (topTranscodedVariant == null) topTranscodedVariant = v;
                    String label = formatQuarkResLabel(v.optString("resolution", ""));
                    Map<String, String> playHeaders = buildQuarkMediaHeaders(u, cookies);
                    String proxyUrl = registerLease(u, playHeaders, ".quark.cn", guard);
                    transcodedPairs.add(label);
                    transcodedPairs.add(proxyUrl);
                }
            }
        } catch (CloudAuthExpiredException authErr) {
            throw authErr;
        } catch (Exception ignored) {
        }

        boolean promoteOriginalForHwDecode =
                preferTranscoded
                        && originalProxyUrl != null
                        && shouldPreferOriginalOverTranscoded4k(
                                topTranscodedVariant, deviceSupportsHardwareAvc4k60());
        if (preferTranscoded && !transcodedPairs.isEmpty() && !promoteOriginalForHwDecode) {
            qualityPairs.addAll(transcodedPairs);
            if (originalProxyUrl != null) {
                qualityPairs.add("原画");
                qualityPairs.add(originalProxyUrl);
            }
        } else {
            if (originalProxyUrl != null) {
                qualityPairs.add("原画");
                qualityPairs.add(originalProxyUrl);
            }
            qualityPairs.addAll(transcodedPairs);
        }

        if (qualityPairs.isEmpty() || !guard.isCurrent()) return null;

        JSONObject result = new JSONObject();
        result.put("parse", 0);
        if (qualityPairs.size() == 2) {
            result.put("url", qualityPairs.get(1));
        } else {
            JSONArray arr = new JSONArray();
            for (String s : qualityPairs) arr.put(s);
            result.put("url", arr);
        }
        AppLog.i(
                "CloudPlayback",
                "TV Quark share resolved directly (" + (qualityPairs.size() / 2) + " variants)");
        return result.toString();
    }

    /** Refreshes a UC cookie header via official {@code pc-api.uc.cn/1/clouddrive/config}. */
    static String refreshedUcCookie(String grantedCookie) throws IOException {
        if (grantedCookie == null || grantedCookie.trim().isEmpty()) return "";
        Map<String, String> parsed = parseCookieMap(grantedCookie.trim());
        Map<String, String> cookies = new LinkedHashMap<>();
        boolean hasPus = !cookieValueIgnoreCase(parsed, "__pus").isEmpty();
        for (Map.Entry<String, String> e : parsed.entrySet()) {
            if (hasPus && "__puus".equalsIgnoreCase(e.getKey())) continue;
            cookies.put(e.getKey(), e.getValue());
        }
        String url = UC_API_BASE + "/1/clouddrive/config?pr=UCBrowser&fr=pc";
        HttpRes res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies);
        JSONObject json = parseJsonSafe(res.body);
        if (res.code == 401
                || (json != null
                        && (json.optInt("status", 200) == 401
                                || json.optInt("code", 0) == 31001))) {
            throw new CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步");
        }
        if (cookieValueIgnoreCase(cookies, "__puus").isEmpty()) {
            try {
                String memberUrl =
                        UC_API_BASE
                                + "/1/clouddrive/member?pr=UCBrowser&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true";
                httpRequest("GET", memberUrl, ucHeaders(cookies, false), null, cookies);
            } catch (IOException ignored) {
            }
        }
        return formatCookieMap(cookies);
    }

    static String resolveUcSharePlayerJson(
            Context context, Cms.Config config, Cms.Site site, String rawId, String grantedCookie)
            throws IOException, JSONException {
        return resolveUcSharePlayerJson(context, config, site, rawId, grantedCookie, null);
    }

    /**
     * Resolves a UC share episode JSON ({@code {"fid","sId","sToken","share_fid_token",...}}) via
     * dual-mode UC TV OpenAPI acceleration (when {@code grantedUcTvToken} is also approved) with
     * graceful fallback to direct {@code pc-api.uc.cn} share download.
     */
    static String resolveUcSharePlayerJson(
            Context context,
            Cms.Config config,
            Cms.Site site,
            String rawId,
            String grantedCookie,
            String grantedUcTvToken)
            throws IOException, JSONException {
        if (context == null
                || rawId == null
                || rawId.trim().isEmpty()
                || grantedCookie == null
                || grantedCookie.trim().isEmpty()
                || ProxyAddress.port <= 0) {
            return null;
        }
        final Context app = context.getApplicationContext();
        final String granted = grantedCookie.trim();
        final String grantedTv = grantedUcTvToken == null ? "" : grantedUcTvToken.trim();
        final AccessGuard guard =
                () ->
                        granted.equals(
                                NetdiskCookieSync.approvedCredentials(app, config, site).get("uc"));
        final AccessGuard tvGuard =
                () -> {
                    Map<String, String> approvedNow =
                            NetdiskCookieSync.approvedCredentials(app, config, site);
                    return granted.equals(approvedNow.get("uc"))
                            && grantedTv.equals(approvedNow.get("uc_tv"));
                };
        if (!guard.isCurrent()) return null;

        String fid = "";
        String shareId = "";
        String shareToken = "";
        String fileToken = "";
        String pdirFid = "";
        String passcode = "";
        long expectedSize = 0L;
        String trimmedId = rawId.trim();
        if (trimmedId.startsWith("{")) {
            JSONObject item = new JSONObject(trimmedId);
            fid = optNonNullString(item, "fid", "file_id", "fileId");
            shareId =
                    optNonNullString(item, "sId", "sid", "pwd_id", "pwdId", "share_id", "shareId");
            shareToken =
                    decodeUrlTokenIfEncoded(
                            optNonNullString(
                                    item, "sToken", "stoken", "share_token", "shareToken"));
            fileToken =
                    optNonNullString(item, "share_fid_token", "fid_token", "fidToken", "fileToken");
            pdirFid = optNonNullString(item, "pdir_fid", "pdirFid", "parent", "parent_fid");
            passcode = optNonNullString(item, "passcode", "pwd", "share_pwd", "code");
            expectedSize = item.optLong("size", 0L);
        } else {
            QuarkShareSpec parsedSpec = parseQuarkShareSpec(trimmedId);
            if (parsedSpec != null) {
                fid = parsedSpec.fid;
                shareId = parsedSpec.shareId;
                shareToken = parsedSpec.shareToken;
                fileToken = parsedSpec.fileToken;
                pdirFid = parsedSpec.pdirFid;
                passcode = parsedSpec.passcode;
                expectedSize = parsedSpec.expectedSize;
            }
        }
        if (fid.isEmpty() || shareId.isEmpty()) {
            AppLog.w(
                    "CloudPlayback",
                    "TV UC share spec unparsed: isJson="
                            + trimmedId.startsWith("{")
                            + " len="
                            + trimmedId.length()
                            + " hasStar="
                            + trimmedId.contains("*")
                            + " hasPipe="
                            + trimmedId.contains("|")
                            + " hasPlus2="
                            + trimmedId.contains("++")
                            + " hasSlash="
                            + trimmedId.contains("/")
                            + " hasPct="
                            + trimmedId.contains("%")
                            + " hasColon="
                            + trimmedId.contains(":"));
            return null;
        }

        String freshCookie = refreshedUcCookie(granted);
        if (freshCookie.isEmpty() || !guard.isCurrent()) return null;
        Map<String, String> cookies = new LinkedHashMap<>(parseCookieMap(freshCookie));

        // 0. UC Dual-Mode TV OpenAPI acceleration (save with PC Cookie① + stream via UC TV Token②)
        if (!grantedTv.isEmpty()
                && TvUcTvOpenApi.parseTokenBundle(grantedTv) != null
                && tvGuard.isCurrent()) {
            try {
                String tvResolved =
                        tryResolveUcDualTvOpenApiJson(
                                fid,
                                shareId,
                                shareToken,
                                fileToken,
                                pdirFid,
                                passcode,
                                expectedSize,
                                cookies,
                                grantedTv,
                                tvGuard);
                if (tvResolved != null && !tvResolved.isEmpty()) {
                    return tvResolved;
                }
            } catch (CloudAuthExpiredException authErr) {
                throw authErr;
            } catch (Exception tvErr) {
                AppLog.w(
                        "CloudPlayback",
                        "TV UC dual-mode OpenAPI fallback to PC cookie: "
                                + tvErr.getClass().getSimpleName()
                                + " "
                                + tvErr.getMessage());
                // Fall back seamlessly to PC Cookie direct download below.
            }
        }

        String dlUrl = null;
        if (!shareToken.isEmpty() && !fileToken.isEmpty()) {
            dlUrl =
                    fetchUcShareDownloadUrl(
                            fid, shareId, shareToken, fileToken, expectedSize, cookies);
        }
        if ((dlUrl == null || dlUrl.isEmpty()) && guard.isCurrent()) {
            ResolvedShareFile refreshed =
                    refreshUcShareFile(shareId, fid, pdirFid, passcode, cookies, guard);
            if (refreshed != null && guard.isCurrent()) {
                dlUrl =
                        fetchUcShareDownloadUrl(
                                refreshed.fid,
                                shareId,
                                refreshed.stoken,
                                refreshed.fileToken,
                                expectedSize,
                                cookies);
            }
        }
        String normalized = normalizeHttpsUrl(dlUrl);
        if (normalized == null || !guard.isCurrent()) return null;

        Map<String, String> mediaHeaders = new LinkedHashMap<>();
        mediaHeaders.put("User-Agent", UC_UA);
        mediaHeaders.put("Referer", UC_ORIGIN + "/");
        String effectiveCookie = formatCookieMap(cookies);
        if (!effectiveCookie.isEmpty()) mediaHeaders.put("Cookie", effectiveCookie);
        String proxyUrl = registerLease(normalized, mediaHeaders, ".uc.cn", guard);
        AppLog.i("CloudPlayback", "TV UC share resolved directly");
        return new JSONObject().put("url", proxyUrl).put("parse", 0).toString();
    }

    private static final class OpenedConn {
        final HttpURLConnection conn;
        final int code;
        final String finalUrl;

        OpenedConn(HttpURLConnection conn, int code, String finalUrl) {
            this.conn = conn;
            this.code = code;
            this.finalUrl = finalUrl;
        }
    }

    private static OpenedConn openLeaseConnection(
            StreamLease lease, String rangeHeader, Set<HttpURLConnection> activeSet)
            throws IOException {
        String cached = lease.cachedResolvedUrl();
        if (cached != null) {
            try {
                OpenedConn direct = openSingleUrl(lease, cached, rangeHeader, activeSet);
                if (direct != null) {
                    if (direct.code == 401
                            || direct.code == 403
                            || direct.code == 404
                            || direct.code == 410) {
                        lease.invalidateResolvedUrl();
                        closeQuietlyDisconnect(direct.conn, activeSet);
                    } else if (direct.code >= 300 && direct.code < 400) {
                        lease.invalidateResolvedUrl();
                        closeQuietlyDisconnect(direct.conn, activeSet);
                    } else {
                        return direct;
                    }
                }
            } catch (IOException ignored) {
                lease.invalidateResolvedUrl();
            }
        }
        String current = lease.upstreamUrl;
        for (int hop = 0; hop < 6; hop++) {
            OpenedConn step = openSingleUrl(lease, current, rangeHeader, activeSet);
            if (step == null) return null;
            int code = step.code;
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = step.conn.getHeaderField("Location");
                closeQuietlyDisconnect(step.conn, activeSet);
                if (loc == null || loc.trim().isEmpty()) return null;
                current = new URL(new URL(current), loc.trim()).toString();
                continue;
            }
            if (code >= 200 && code < 300) {
                lease.cacheResolvedUrl(current);
            }
            return step;
        }
        return null;
    }

    private static OpenedConn openSingleUrl(
            StreamLease lease,
            String targetUrl,
            String rangeHeader,
            Set<HttpURLConnection> activeSet)
            throws IOException {
        URL url = new URL(targetUrl);
        HttpURLConnection conn = ProxyAddress.openHttpConnection(url);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(25_000);
        conn.setRequestMethod("GET");
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        boolean allowCookie =
                !lease.cookieDomainSuffix.isEmpty() && host.endsWith(lease.cookieDomainSuffix);
        for (Map.Entry<String, String> h : lease.headers.entrySet()) {
            if ("cookie".equalsIgnoreCase(h.getKey()) && !allowCookie) continue;
            conn.setRequestProperty(h.getKey(), h.getValue());
        }
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
            conn.setRequestProperty("Range", rangeHeader.trim());
        }
        if (activeSet != null) {
            synchronized (activeSet) {
                activeSet.add(conn);
            }
        }
        try {
            int code = conn.getResponseCode();
            return new OpenedConn(conn, code, targetUrl);
        } catch (IOException err) {
            closeQuietlyDisconnect(conn, activeSet);
            throw err;
        }
    }

    private static void closeQuietlyDisconnect(
            HttpURLConnection conn, Set<HttpURLConnection> activeSet) {
        if (conn == null) return;
        if (activeSet != null) {
            synchronized (activeSet) {
                activeSet.remove(conn);
            }
        }
        try {
            InputStream err = conn.getErrorStream();
            if (err != null) err.close();
        } catch (Throwable ignored) {
        }
        try {
            conn.disconnect();
        } catch (Throwable ignored) {
        }
    }

    /** Parses simple HTTP byte range headers: returns {start, endOrMinus1} or null if unsupported. */
    static long[] parseClientRange(String rangeHeader) {
        if (rangeHeader == null) return null;
        String s = rangeHeader.trim();
        if (!s.regionMatches(true, 0, "bytes=", 0, 6)) return null;
        String spec = s.substring(6).trim();
        if (spec.isEmpty() || spec.indexOf(',') >= 0) return null;
        int dash = spec.indexOf('-');
        if (dash <= 0) return null; // skip suffix ranges like bytes=-500
        try {
            long start = Long.parseLong(spec.substring(0, dash).trim());
            String endStr = spec.substring(dash + 1).trim();
            long end = endStr.isEmpty() ? -1L : Long.parseLong(endStr);
            if (start < 0 || (end >= 0 && end < start)) return null;
            return new long[] {start, end};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** Parses Content-Range: bytes start-end/total -> {start, end, total} or null. */
    static long[] parseContentRange(String header) {
        if (header == null) return null;
        String s = header.trim();
        if (!s.regionMatches(true, 0, "bytes ", 0, 6)) return null;
        String body = s.substring(6).trim();
        int slash = body.indexOf('/');
        if (slash <= 0 || slash + 1 >= body.length()) return null;
        String totalStr = body.substring(slash + 1).trim();
        if ("*".equals(totalStr)) return null;
        String span = body.substring(0, slash).trim();
        int dash = span.indexOf('-');
        if (dash <= 0 || dash + 1 >= span.length()) return null;
        try {
            long start = Long.parseLong(span.substring(0, dash).trim());
            long end = Long.parseLong(span.substring(dash + 1).trim());
            long total = Long.parseLong(totalStr);
            if (start < 0 || end < start || total <= end) return null;
            return new long[] {start, end, total};
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static Object[] resolveLease(String leaseId, Map<String, String> requestHeaders)
            throws IOException {
        if (leaseId == null || leaseId.isEmpty()) return null;
        StreamLease lease = LEASES.get(leaseId);
        if (lease == null) return null;
        if (System.currentTimeMillis() > lease.expiresAtMs
                || (lease.guard != null && !lease.guard.isCurrent())) {
            LEASES.remove(leaseId);
            return null;
        }
        String rawRange = null;
        if (requestHeaders != null) {
            rawRange = requestHeaders.get("range");
            if (rawRange == null) rawRange = requestHeaders.get("Range");
        }
        boolean hasRange = rawRange != null && !rawRange.trim().isEmpty();
        long[] clientRange = hasRange ? parseClientRange(rawRange) : null;
        long reqStart = clientRange != null ? clientRange[0] : 0L;
        long reqEnd = clientRange != null ? clientRange[1] : -1L;
        boolean eligibleParallelProbe =
                (!hasRange || clientRange != null)
                        && (reqEnd < 0 || (reqEnd - reqStart + 1L) >= parallelMinSpanBytes);

        String upstreamRange =
                eligibleParallelProbe
                        ? ("bytes=" + reqStart + "-" + (reqStart + PARALLEL_SLICE_BYTES - 1L))
                        : (hasRange ? rawRange.trim() : null);

        OpenedConn opened = openLeaseConnection(lease, upstreamRange, null);
        if (opened == null) return null;
        HttpURLConnection conn = opened.conn;
        int code = opened.code;
        InputStream rawStream =
                code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        if (rawStream == null) {
            closeQuietlyDisconnect(conn, null);
            return new Object[] {code, "application/octet-stream", new byte[0]};
        }
        String mime = conn.getContentType();
        if (mime == null || mime.trim().isEmpty()) mime = "application/octet-stream";

        if (eligibleParallelProbe && code == 206) {
            long[] cr = parseContentRange(conn.getHeaderField("Content-Range"));
            if (cr != null && cr[0] == reqStart && cr[2] > 0) {
                long total = cr[2];
                long firstEnd = cr[1];
                long clientEnd = reqEnd >= 0 ? Math.min(reqEnd, total - 1L) : total - 1L;
                if (reqStart > clientEnd) {
                    closeQuietlyDisconnect(conn, null);
                    Map<String, String> errHeaders = new LinkedHashMap<>();
                    errHeaders.put("Content-Range", "bytes */" + total);
                    return new Object[] {416, "application/octet-stream", new byte[0], errHeaders};
                }
                long clientLen = clientEnd - reqStart + 1L;
                int responseCode = hasRange ? 206 : 200;
                Map<String, String> respHeaders = new LinkedHashMap<>();
                respHeaders.put("Content-Length", Long.toString(clientLen));
                respHeaders.put("Accept-Ranges", "bytes");
                if (hasRange) {
                    respHeaders.put(
                            "Content-Range", "bytes " + reqStart + "-" + clientEnd + "/" + total);
                }
                copyHeaderIfPresent(conn, respHeaders, "ETag");

                if (firstEnd >= clientEnd) {
                    // First bounded slice already satisfies the entire client request.
                    InputStream bounded = new KeepAliveStream(rawStream, conn, clientLen);
                    return new Object[] {responseCode, mime, bounded, respHeaders};
                }
                int lanes =
                        (total >= parallelMinFileBytes && clientLen >= parallelMinSpanBytes)
                                ? PARALLEL_LANES
                                : 1;
                InputStream parallel =
                        new ParallelRangeInputStream(
                                lease, conn, rawStream, reqStart, firstEnd, clientEnd, total,
                                lanes);
                return new Object[] {responseCode, mime, parallel, respHeaders};
            }
        }

        Map<String, String> respHeaders = new LinkedHashMap<>();
        copyHeaderIfPresent(conn, respHeaders, "Content-Length");
        copyHeaderIfPresent(conn, respHeaders, "Content-Range");
        copyHeaderIfPresent(conn, respHeaders, "Accept-Ranges");
        copyHeaderIfPresent(conn, respHeaders, "ETag");
        long declaredLen = -1L;
        String cl = respHeaders.get("Content-Length");
        if (cl != null) {
            try {
                declaredLen = Long.parseLong(cl);
            } catch (NumberFormatException ignored) {
            }
        }
        return new Object[] {
            code, mime, new KeepAliveStream(rawStream, conn, declaredLen), respHeaders
        };
    }

    /**
     * Preserves Android's HTTP/1.1 keep-alive connection pool when a stream is read completely to
     * EOF, and disconnects promptly if the consumer closes early (e.g. player seek/exit).
     */
    private static final class KeepAliveStream extends FilterInputStream {
        private final HttpURLConnection conn;
        private final long expectedBytes;
        private long readBytes;
        private boolean reachedEof;
        private boolean closed;

        KeepAliveStream(InputStream in, HttpURLConnection conn, long expectedBytes) {
            super(in);
            this.conn = conn;
            this.expectedBytes = expectedBytes;
        }

        @Override
        public int read() throws IOException {
            if (expectedBytes >= 0 && readBytes >= expectedBytes) {
                reachedEof = true;
                return -1;
            }
            int b = super.read();
            if (b < 0) reachedEof = true;
            else {
                readBytes++;
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (expectedBytes >= 0) {
                long rem = expectedBytes - readBytes;
                if (rem <= 0) {
                    reachedEof = true;
                    return -1;
                }
                if (len > rem) len = (int) rem;
            }
            int n = super.read(b, off, len);
            if (n < 0) reachedEof = true;
            else {
                readBytes += n;
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            try {
                super.close();
            } finally {
                if (!reachedEof) {
                    DISCONNECT_POOL.execute(
                            () -> {
                                try {
                                    conn.disconnect();
                                } catch (Throwable ignored) {
                                }
                            });
                }
            }
        }
    }

    /**
     * Bounded multi-lane HTTP/1.1 parallel range prefetcher for cloud-drive streams (Quark/UC).
     *
     * <p>Streams the already-opened initial slice immediately while prefetching up to {@code lanes}
     * concurrent 512 KiB slices ahead (bounded to 3 MiB in-flight RAM at 6 lanes). Cancels all
     * active sockets promptly on {@link #close()}.
     */
    private static final class ParallelRangeInputStream extends InputStream {
        private final StreamLease lease;
        private final long finalEnd;
        private final long totalLength;
        private final int lanes;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Set<HttpURLConnection> activeConns = new HashSet<>();
        private final ArrayDeque<Future<byte[]>> queue = new ArrayDeque<>();

        private HttpURLConnection firstConn;
        private InputStream firstStream;
        private long firstRemaining;
        private long nextPrefetchStart;

        private byte[] currentBuf;
        private int currentPos;
        private long cursor;

        ParallelRangeInputStream(
                StreamLease lease,
                HttpURLConnection firstConn,
                InputStream firstStream,
                long firstStart,
                long firstEnd,
                long finalEnd,
                long totalLength,
                int lanes) {
            this.lease = lease;
            this.firstConn = firstConn;
            this.firstStream = firstStream;
            this.firstRemaining = (firstEnd - firstStart) + 1L;
            this.finalEnd = finalEnd;
            this.totalLength = totalLength;
            this.lanes = Math.max(1, Math.min(PARALLEL_LANES, lanes));
            this.cursor = firstStart;
            this.nextPrefetchStart = firstEnd + 1L;
            synchronized (activeConns) {
                activeConns.add(firstConn);
            }
            fillPrefetchWindow();
        }

        private void fillPrefetchWindow() {
            while (!closed.get() && queue.size() < lanes && nextPrefetchStart <= finalEnd) {
                final long sliceStart = nextPrefetchStart;
                final long sliceEnd = Math.min(finalEnd, sliceStart + PARALLEL_SLICE_BYTES - 1L);
                nextPrefetchStart = sliceEnd + 1L;
                try {
                    queue.addLast(PREFETCH_POOL.submit(() -> fetchSlice(sliceStart, sliceEnd)));
                } catch (Throwable rejected) {
                    nextPrefetchStart = sliceStart;
                    break;
                }
            }
        }

        private byte[] fetchSlice(long sliceStart, long sliceEnd) throws IOException {
            int expected = (int) (sliceEnd - sliceStart + 1L);
            byte[] buf = new byte[expected];
            int filled = 0;
            int retries = 0;
            while (filled < expected) {
                if (closed.get() || Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Cloud range prefetch cancelled");
                }
                if (lease.guard != null && !lease.guard.isCurrent()) {
                    throw new IOException("Cloud lease invalidated");
                }
                long reqFrom = sliceStart + filled;
                String rangeHeader = "bytes=" + reqFrom + "-" + sliceEnd;
                OpenedConn opened = null;
                boolean reachedChunkEof = false;
                try {
                    opened = openLeaseConnection(lease, rangeHeader, activeConns);
                    if (opened == null) throw new IOException("Cloud range open failed");
                    int code = opened.code;
                    if (code != 206 && !(code == 200 && reqFrom == 0)) {
                        throw new IOException("Cloud range HTTP " + code);
                    }
                    long[] cr =
                            code == 206
                                    ? parseContentRange(opened.conn.getHeaderField("Content-Range"))
                                    : null;
                    int chunkLen = expected - filled;
                    if (cr != null) {
                        if (cr[0] != reqFrom || cr[2] != totalLength) {
                            throw new IOException("Cloud range mismatch");
                        }
                        chunkLen = (int) Math.min(chunkLen, cr[1] - cr[0] + 1L);
                    }
                    int got = 0;
                    try (InputStream in = opened.conn.getInputStream()) {
                        while (got < chunkLen) {
                            if (closed.get() || Thread.currentThread().isInterrupted()) {
                                throw new InterruptedIOException("Cloud range cancelled");
                            }
                            int n = in.read(buf, filled + got, chunkLen - got);
                            if (n < 0) break;
                            got += n;
                        }
                        if (got == chunkLen) {
                            // Full bounded 206 read complete -> keep HTTP/1.1 socket reusable!
                            reachedChunkEof = true;
                        }
                    }
                    if (got <= 0) {
                        throw new IOException("Empty cloud range response");
                    }
                    filled += got;
                    synchronized (activeConns) {
                        activeConns.remove(opened.conn);
                    }
                    if (!reachedChunkEof) {
                        closeQuietlyDisconnect(opened.conn, activeConns);
                    }
                } catch (IOException err) {
                    if (opened != null) {
                        closeQuietlyDisconnect(opened.conn, activeConns);
                    }
                    if (closed.get() || Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("Cloud range cancelled");
                    }
                    if (++retries <= 2) {
                        lease.invalidateResolvedUrl();
                        continue;
                    }
                    throw err;
                }
            }
            return buf;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (closed.get()) return -1;
            if (cursor > finalEnd) return -1;

            if (firstStream != null) {
                if (firstRemaining > 0) {
                    int want = (int) Math.min(len, firstRemaining);
                    int n = firstStream.read(b, off, want);
                    if (n > 0) {
                        firstRemaining -= n;
                        cursor += n;
                        if (firstRemaining <= 0) finishFirstStream(true);
                        return n;
                    }
                    if (n < 0) {
                        // Upstream ended first slice early; resume seamlessly from cursor.
                        long missingStart = cursor;
                        finishFirstStream(false);
                        if (missingStart < nextPrefetchStart) {
                            // Rare early EOF on first slice: fetch the exact gap synchronously.
                            byte[] gap = fetchSlice(missingStart, nextPrefetchStart - 1L);
                            currentBuf = gap;
                            currentPos = 0;
                        }
                    }
                } else {
                    finishFirstStream(true);
                }
            }

            while (currentBuf == null || currentPos >= currentBuf.length) {
                if (cursor > finalEnd || closed.get()) return -1;
                fillPrefetchWindow();
                Future<byte[]> next = queue.pollFirst();
                if (next == null) return -1;
                fillPrefetchWindow();
                try {
                    currentBuf = next.get();
                    currentPos = 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Cloud range interrupted");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException) throw (IOException) cause;
                    throw new IOException("Cloud range prefetch failed", cause);
                }
            }

            int avail = currentBuf.length - currentPos;
            int copy = (int) Math.min(Math.min(len, avail), (finalEnd - cursor) + 1L);
            System.arraycopy(currentBuf, currentPos, b, off, copy);
            currentPos += copy;
            cursor += copy;
            if (currentPos >= currentBuf.length) {
                currentBuf = null;
                currentPos = 0;
            }
            return copy;
        }

        private void finishFirstStream(boolean normalEof) {
            InputStream s = firstStream;
            HttpURLConnection c = firstConn;
            firstStream = null;
            firstConn = null;
            if (c != null) {
                synchronized (activeConns) {
                    activeConns.remove(c);
                }
            }
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            if (!normalEof && c != null) {
                DISCONNECT_POOL.execute(
                        () -> {
                            try {
                                c.disconnect();
                            } catch (Throwable ignored) {
                            }
                        });
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            for (Future<byte[]> f : queue) {
                f.cancel(true);
            }
            queue.clear();
            currentBuf = null;
            finishFirstStream(firstRemaining <= 0);
            final List<HttpURLConnection> toClose;
            synchronized (activeConns) {
                toClose = new ArrayList<>(activeConns);
                activeConns.clear();
            }
            if (!toClose.isEmpty()) {
                DISCONNECT_POOL.execute(
                        () -> {
                            for (HttpURLConnection c : toClose) {
                                try {
                                    c.disconnect();
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            }
        }
    }

    static void clearAllLeases() {
        LEASES.clear();
    }

    private static volatile Boolean cachedHardwareAvc4k60;

    /**
     * Checks whether this device advertises a hardware H.264/AVC decoder capable of 4K@60fps
     * (Level 5.2). Many Android TV SoCs (e.g. Amlogic T962X/S905X) support 4K@60fps in HEVC/H.265
     * hardware but cap H.264/AVC hardware at 4K@30fps, causing severe frame drops on Quark's
     * H.264-transcoded 4K@60fps "智能" streams.
     */
    static boolean deviceSupportsHardwareAvc4k60() {
        Boolean cached = cachedHardwareAvc4k60;
        if (cached != null) return cached.booleanValue();
        boolean supported = true;
        try {
            android.media.MediaCodecList list =
                    new android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS);
            android.media.MediaCodecInfo[] infos = list.getCodecInfos();
            if (infos != null && infos.length > 0) {
                boolean foundHwAvc = false;
                boolean hwSupports4k60 = false;
                for (android.media.MediaCodecInfo info : infos) {
                    if (info == null || info.isEncoder()) continue;
                    String name =
                            info.getName() == null ? "" : info.getName().toLowerCase(Locale.ROOT);
                    if (name.startsWith("omx.google.") || name.startsWith("c2.android.")) continue;
                    for (String type : info.getSupportedTypes()) {
                        if (!"video/avc".equalsIgnoreCase(type)) continue;
                        foundHwAvc = true;
                        android.media.MediaCodecInfo.CodecCapabilities caps =
                                info.getCapabilitiesForType(type);
                        android.media.MediaCodecInfo.VideoCapabilities vc =
                                caps == null ? null : caps.getVideoCapabilities();
                        if (vc != null && vc.areSizeAndRateSupported(3840, 1616, 60.0)) {
                            hwSupports4k60 = true;
                            break;
                        }
                    }
                    if (hwSupports4k60) break;
                }
                if (foundHwAvc) {
                    supported = hwSupports4k60;
                }
            }
        } catch (Throwable ignored) {
            supported = true;
        }
        cachedHardwareAvc4k60 = supported;
        return supported;
    }

    static boolean shouldPreferOriginalOverTranscoded4k(
            JSONObject topTranscoded, boolean hwSupportsAvc4k60) {
        if (hwSupportsAvc4k60 || topTranscoded == null) return false;
        String res = topTranscoded.optString("resolution", "").trim().toLowerCase(Locale.ROOT);
        JSONObject vi = topTranscoded.optJSONObject("video_info");
        int width = vi == null ? 0 : vi.optInt("width", 0);
        double fps = vi == null ? 0.0 : vi.optDouble("fps", 0.0);
        String codec = "";
        if (vi != null) {
            codec =
                    vi.optString("video_codec", vi.optString("codec", vi.optString("vcodec", "")))
                            .trim()
                            .toLowerCase(Locale.ROOT);
        }
        boolean is4k = "4k".equals(res) || width >= 3000;
        if (!is4k) return false;
        boolean isHevc =
                codec.contains("265")
                        || codec.contains("hevc")
                        || codec.contains("hev1")
                        || codec.contains("hvc1");
        if (isHevc) return false;
        return fps <= 0.0 || fps > 32.0;
    }

    static String registerLease(
            String upstreamUrl,
            Map<String, String> mediaHeaders,
            String cookieDomainSuffix,
            AccessGuard guard) {
        if (LEASES.size() >= MAX_LEASES) {
            long now = System.currentTimeMillis();
            Iterator<Map.Entry<String, StreamLease>> it = LEASES.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, StreamLease> e = it.next();
                if (now > e.getValue().expiresAtMs
                        || (e.getValue().guard != null && !e.getValue().guard.isCurrent())) {
                    it.remove();
                }
            }
            while (LEASES.size() >= MAX_LEASES) {
                String oldestKey = null;
                long oldestExp = Long.MAX_VALUE;
                for (Map.Entry<String, StreamLease> e : LEASES.entrySet()) {
                    if (e.getValue().expiresAtMs < oldestExp) {
                        oldestExp = e.getValue().expiresAtMs;
                        oldestKey = e.getKey();
                    }
                }
                if (oldestKey == null) break;
                LEASES.remove(oldestKey);
            }
        }
        StreamLease lease = new StreamLease(upstreamUrl, mediaHeaders, cookieDomainSuffix, guard);
        LEASES.put(lease.id, lease);
        return LocalProxy.rewrite(
                "http://127.0.0.1:9978/proxy?do=" + ACTION + "&lease=" + lease.id);
    }

    private static void copyHeaderIfPresent(
            HttpURLConnection conn, Map<String, String> out, String name) {
        String val = conn.getHeaderField(name);
        if (val != null && !val.trim().isEmpty()) {
            out.put(name, val.trim());
        }
    }

    // ---- Quark API helpers ----

    private static JSONObject quarkOkData(HttpRes response) {
        JSONObject json = parseJsonSafe(response.body);
        return response.code == 200
                        && json != null
                        && json.optInt("status", 200) == 200
                        && json.optInt("code", 0) == 0
                ? json.optJSONObject("data")
                : null;
    }

    private static void checkQuarkAuthFailure(HttpRes response) throws CloudAuthExpiredException {
        JSONObject json = parseJsonSafe(response.body);
        int status = json != null ? json.optInt("status", 200) : 200;
        int code = json != null ? json.optInt("code", 0) : 0;
        if (response.code == 401 || status == 401 || code == 31001) {
            throw new CloudAuthExpiredException("夸克网盘授权已失效，请在「网盘登录」重新扫码并同步");
        }
    }

    private static String extractSavedQuarkFid(JSONObject data) {
        if (data == null) return "";
        JSONObject saveAs = data.optJSONObject("save_as");
        if (saveAs != null) {
            JSONArray fids = saveAs.optJSONArray("save_as_top_fids");
            if (fids != null && fids.length() > 0) {
                String f = fids.optString(0, "").trim();
                if (!f.isEmpty()) return f;
            }
        }
        JSONObject taskResp = data.optJSONObject("task_resp");
        if (taskResp != null) {
            return extractSavedQuarkFid(taskResp.optJSONObject("data"));
        }
        return "";
    }

    private static String ensureQuarkTempFolder(Map<String, String> cookies, AccessGuard guard)
            throws IOException, JSONException {
        for (int page = 1; page <= 10 && guard.isCurrent(); page++) {
            String url =
                    QUARK_DRIVE_BASE
                            + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=0&_page="
                            + page
                            + "&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res =
                    httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
            checkQuarkAuthFailure(res);
            JSONObject data = quarkOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null) break;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir && TEMP_FOLDER_NAME.equals(row.optString("file_name", ""))) {
                    String fid = row.optString("fid", "").trim();
                    if (!fid.isEmpty()) return fid;
                }
            }
            if (rows.length() < 100) break;
        }
        if (!guard.isCurrent()) return "";
        String createUrl = QUARK_DRIVE_BASE + "/1/clouddrive/file?pr=ucpro&fr=pc";
        JSONObject createBody =
                new JSONObject()
                        .put("pdir_fid", "0")
                        .put("file_name", TEMP_FOLDER_NAME)
                        .put("dir_path", "")
                        .put("dir_init_lock", false);
        HttpRes created =
                httpRequest(
                        "POST",
                        createUrl,
                        quarkCookieHeaders(cookies, true),
                        createBody.toString(),
                        cookies);
        checkQuarkAuthFailure(created);
        JSONObject data = quarkOkData(created);
        return data == null ? "" : data.optString("fid", "").trim();
    }

    private static void trimQuarkTempFolderBestEffort(
            String tempDirFid, Map<String, String> cookies, AccessGuard guard) {
        if (tempDirFid == null || tempDirFid.isEmpty() || !guard.isCurrent()) return;
        try {
            String url =
                    QUARK_DRIVE_BASE
                            + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid="
                            + urlEncode(tempDirFid)
                            + "&_page=1&_size=50&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res =
                    httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
            JSONObject data = quarkOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null || rows.length() == 0) return;
            long totalSize = 0L;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null) totalSize += Math.max(0L, row.optLong("size", 0L));
            }
            // Free UC accounts have a 10 GB quota and 4K episodes are 2-5 GB each; keep at most
            // 1 small file or clear older temp saves so new 4K episodes never hit storage-full.
            int keepCount = totalSize > 1_500_000_000L ? 0 : 1;
            if (rows.length() <= keepCount) return;
            JSONArray toDelete = new JSONArray();
            for (int i = keepCount; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String f = row.optString("fid", "").trim();
                if (!f.isEmpty()) toDelete.put(f);
            }
            if (toDelete.length() == 0) return;
            String delUrl = QUARK_DRIVE_BASE + "/1/clouddrive/file/delete?pr=ucpro&fr=pc";
            JSONObject delBody =
                    new JSONObject()
                            .put("action_type", 2)
                            .put("filelist", toDelete)
                            .put("exclude_fids", new JSONArray());
            httpRequest(
                    "POST", delUrl, quarkCookieHeaders(cookies, true), delBody.toString(), cookies);
        } catch (Exception ignored) {
        }
    }

    private static String findSavedFileInTempFolder(
            String tempDirFid,
            long expectedSize,
            long savedAfterMs,
            Map<String, String> cookies,
            AccessGuard guard) {
        if (tempDirFid == null || tempDirFid.isEmpty() || !guard.isCurrent()) return "";
        try {
            String url =
                    QUARK_DRIVE_BASE
                            + "/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid="
                            + urlEncode(tempDirFid)
                            + "&_page=1&_size=20&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res =
                    httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
            JSONObject data = quarkOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null) return "";
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir) continue;
                String rowFid = row.optString("fid", "").trim();
                if (rowFid.isEmpty()) continue;
                long actualSize = row.optLong("size", 0L);
                long updatedAt = row.optLong("updated_at", row.optLong("created_at", 0L));
                if (expectedSize > 0L) {
                    if (actualSize == expectedSize) return rowFid;
                } else if (updatedAt >= savedAfterMs - 5000L) {
                    return rowFid;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String saveQuarkShareFile(
            String shareId,
            String fid,
            String stoken,
            String fileToken,
            String parentFid,
            String tempDirFid,
            long expectedSize,
            Map<String, String> cookies,
            AccessGuard guard)
            throws IOException, JSONException {
        if (!guard.isCurrent()) return "";
        long saveStartedMs = System.currentTimeMillis();
        String saveUrl = QUARK_DRIVE_BASE + "/1/clouddrive/share/sharepage/save?pr=ucpro&fr=pc";
        JSONObject body =
                new JSONObject()
                        .put("fid_list", new JSONArray().put(fid))
                        .put("fid_token_list", new JSONArray().put(fileToken))
                        .put("to_pdir_fid", tempDirFid)
                        .put("pwd_id", shareId)
                        .put("stoken", stoken)
                        .put("pdir_fid", parentFid == null || parentFid.isEmpty() ? "0" : parentFid)
                        .put("scene", "link");
        HttpRes res =
                httpRequest(
                        "POST",
                        saveUrl,
                        quarkCookieHeaders(cookies, true),
                        body.toString(),
                        cookies);
        checkQuarkAuthFailure(res);
        JSONObject data = quarkOkData(res);
        if (data == null) return "";
        String taskId = data.optString("task_id", "").trim();
        boolean finishedImmediately = data.optBoolean("finish", false) || taskId.isEmpty();
        String owned = finishedImmediately ? extractSavedQuarkFid(data) : "";
        if (owned.isEmpty() && !taskId.isEmpty()) {
            for (int i = 0; i < 15 && guard.isCurrent(); i++) {
                String taskUrl =
                        QUARK_DRIVE_BASE
                                + "/1/clouddrive/task?pr=ucpro&fr=pc&task_id="
                                + urlEncode(taskId)
                                + "&retry_index="
                                + i;
                HttpRes taskRes =
                        httpRequest(
                                "GET", taskUrl, quarkCookieHeaders(cookies, false), null, cookies);
                checkQuarkAuthFailure(taskRes);
                JSONObject taskData = quarkOkData(taskRes);
                int status = taskData == null ? -1 : taskData.optInt("status", -1);
                if (status == 2) {
                    owned = extractSavedQuarkFid(taskData);
                    if (owned.isEmpty()) {
                        owned =
                                findSavedFileInTempFolder(
                                        tempDirFid, expectedSize, saveStartedMs, cookies, guard);
                    }
                    break;
                }
                if (status != 0 && status != 1) break;
                if (i < 14) {
                    try {
                        Thread.sleep(350L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return "";
                    }
                }
            }
        }
        return owned;
    }

    private static ResolvedShareFile refreshQuarkShareFile(
            QuarkShareSpec spec, Map<String, String> cookies, AccessGuard guard)
            throws IOException, JSONException {
        if (!guard.isCurrent()) return null;
        String tokenUrl =
                QUARK_DRIVE_BASE
                        + "/1/clouddrive/share/sharepage/token?pr=ucpro&fr=pc&uc_param_str=";
        JSONObject tokenBody =
                new JSONObject()
                        .put("pwd_id", spec.shareId)
                        .put("passcode", spec.passcode == null ? "" : spec.passcode);
        HttpRes tokenRes =
                httpRequest(
                        "POST",
                        tokenUrl,
                        quarkCookieHeaders(cookies, true),
                        tokenBody.toString(),
                        cookies);
        checkQuarkAuthFailure(tokenRes);
        JSONObject tokenData = quarkOkData(tokenRes);
        String stoken = tokenData == null ? "" : tokenData.optString("stoken", "").trim();
        if (stoken.isEmpty()) return null;

        ArrayDeque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        String initialParent = spec.pdirFid.isEmpty() ? "0" : spec.pdirFid;
        queue.add(initialParent);
        visited.add(initialParent);
        if (!"0".equals(initialParent)) {
            queue.add("0");
            visited.add("0");
        }

        int foldersChecked = 0;
        while (!queue.isEmpty() && foldersChecked < 16 && guard.isCurrent()) {
            String dirFid = queue.poll();
            foldersChecked++;
            for (int page = 1; page <= 3 && guard.isCurrent(); page++) {
                String url =
                        QUARK_DRIVE_BASE
                                + "/1/clouddrive/share/sharepage/detail?pr=ucpro&fr=pc&uc_param_str="
                                + "&pwd_id="
                                + urlEncode(spec.shareId)
                                + "&stoken="
                                + urlEncode(stoken)
                                + "&pdir_fid="
                                + urlEncode(dirFid)
                                + "&_page="
                                + page
                                + "&_size=100&_fetch_banner=0&_fetch_share=0&_fetch_total=1";
                HttpRes res =
                        httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies);
                checkQuarkAuthFailure(res);
                JSONObject data = quarkOkData(res);
                JSONArray list = data == null ? null : data.optJSONArray("list");
                if (list == null || list.length() == 0) break;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject row = list.optJSONObject(i);
                    if (row == null) continue;
                    String rowFid = row.optString("fid", "").trim();
                    if (rowFid.isEmpty()) continue;
                    boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                    if (isDir) {
                        if (visited.size() < 24 && visited.add(rowFid)) {
                            queue.add(rowFid);
                        }
                        continue;
                    }
                    boolean matched =
                            spec.fid.equals(rowFid)
                                    || (spec.allowTokenSwap
                                            && !spec.fileToken.isEmpty()
                                            && spec.fileToken.equals(rowFid));
                    if (!matched) continue;
                    long actualSize = row.optLong("size", 0L);
                    if (spec.expectedSize > 0L
                            && actualSize > 0L
                            && actualSize != spec.expectedSize) {
                        return null;
                    }
                    String token = row.optString("share_fid_token", "").trim();
                    if (token.isEmpty()) return null;
                    return new ResolvedShareFile(rowFid, stoken, token, dirFid);
                }
                if (list.length() < 100) break;
            }
        }
        return null;
    }

    // ---- UC API helpers ----

    private static JSONObject ucOkData(HttpRes response) {
        JSONObject json = parseJsonSafe(response.body);
        return response.code == 200
                        && json != null
                        && json.optInt("status", 200) == 200
                        && json.optInt("code", 0) == 0
                ? json.optJSONObject("data")
                : null;
    }

    private static void checkUcAuthFailure(HttpRes response) throws CloudAuthExpiredException {
        JSONObject json = parseJsonSafe(response.body);
        int status = json != null ? json.optInt("status", 200) : 200;
        int code = json != null ? json.optInt("code", 0) : 0;
        if (response.code == 401 || status == 401 || code == 31001) {
            throw new CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步");
        }
    }

    private static String ensureUcTempFolder(Map<String, String> cookies, AccessGuard guard)
            throws IOException, JSONException {
        for (int page = 1; page <= 10 && guard.isCurrent(); page++) {
            String url =
                    UC_API_BASE
                            + "/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid=0&_page="
                            + page
                            + "&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies);
            checkUcAuthFailure(res);
            JSONObject data = ucOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null) break;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir && TEMP_FOLDER_NAME.equals(row.optString("file_name", ""))) {
                    String fid = row.optString("fid", "").trim();
                    if (!fid.isEmpty()) return fid;
                }
            }
            if (rows.length() < 100) break;
        }
        if (!guard.isCurrent()) return "";
        String createUrl = UC_API_BASE + "/1/clouddrive/file?pr=UCBrowser&fr=pc";
        JSONObject createBody =
                new JSONObject()
                        .put("pdir_fid", "0")
                        .put("file_name", TEMP_FOLDER_NAME)
                        .put("dir_path", "")
                        .put("dir_init_lock", false);
        HttpRes created =
                httpRequest(
                        "POST",
                        createUrl,
                        ucHeaders(cookies, true),
                        createBody.toString(),
                        cookies);
        checkUcAuthFailure(created);
        JSONObject data = ucOkData(created);
        return data == null ? "" : data.optString("fid", "").trim();
    }

    private static void trimUcTempFolderBestEffort(
            String tempDirFid, Map<String, String> cookies, AccessGuard guard) {
        if (tempDirFid == null || tempDirFid.isEmpty() || !guard.isCurrent()) return;
        try {
            String url =
                    UC_API_BASE
                            + "/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid="
                            + urlEncode(tempDirFid)
                            + "&_page=1&_size=50&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies);
            JSONObject data = ucOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null || rows.length() == 0) return;
            long totalSize = 0L;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null) totalSize += Math.max(0L, row.optLong("size", 0L));
            }
            // Free UC accounts have a 10 GB quota and 4K episodes are 2-5 GB each; keep at most
            // 1 small file or clear older temp saves so new 4K episodes never hit storage-full.
            int keepCount = totalSize > 1_500_000_000L ? 0 : 1;
            if (rows.length() <= keepCount) return;
            JSONArray toDelete = new JSONArray();
            for (int i = keepCount; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String f = row.optString("fid", "").trim();
                if (!f.isEmpty()) toDelete.put(f);
            }
            if (toDelete.length() == 0) return;
            String delUrl = UC_API_BASE + "/1/clouddrive/file/delete?pr=UCBrowser&fr=pc";
            JSONObject delBody =
                    new JSONObject()
                            .put("action_type", 2)
                            .put("filelist", toDelete)
                            .put("exclude_fids", new JSONArray());
            httpRequest("POST", delUrl, ucHeaders(cookies, true), delBody.toString(), cookies);
        } catch (Exception ignored) {
        }
    }

    private static String findSavedUcFileInTempFolder(
            String tempDirFid,
            long expectedSize,
            long savedAfterMs,
            Map<String, String> cookies,
            AccessGuard guard) {
        if (tempDirFid == null || tempDirFid.isEmpty() || !guard.isCurrent()) return "";
        try {
            String url =
                    UC_API_BASE
                            + "/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid="
                            + urlEncode(tempDirFid)
                            + "&_page=1&_size=20&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc";
            HttpRes res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies);
            JSONObject data = ucOkData(res);
            JSONArray rows = data == null ? null : data.optJSONArray("list");
            if (rows == null) return "";
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                if (isDir) continue;
                String rowFid = row.optString("fid", "").trim();
                if (rowFid.isEmpty()) continue;
                long actualSize = row.optLong("size", 0L);
                long updatedAt = row.optLong("updated_at", row.optLong("created_at", 0L));
                if (expectedSize > 0L) {
                    if (actualSize == expectedSize) return rowFid;
                } else if (updatedAt >= savedAfterMs - 5000L) {
                    return rowFid;
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String saveUcShareFile(
            String shareId,
            String fid,
            String stoken,
            String fileToken,
            String parentFid,
            String tempDirFid,
            long expectedSize,
            Map<String, String> cookies,
            AccessGuard guard)
            throws IOException, JSONException {
        if (!guard.isCurrent()) return "";
        long saveStartedMs = System.currentTimeMillis();
        String saveUrl = UC_API_BASE + "/1/clouddrive/share/sharepage/save?pr=UCBrowser&fr=pc";
        JSONObject body =
                new JSONObject()
                        .put("fid_list", new JSONArray().put(fid))
                        .put("fid_token_list", new JSONArray().put(fileToken))
                        .put("to_pdir_fid", tempDirFid)
                        .put("pwd_id", shareId)
                        .put("stoken", stoken)
                        .put("pdir_fid", parentFid == null || parentFid.isEmpty() ? "0" : parentFid)
                        .put("scene", "link");
        HttpRes res =
                httpRequest("POST", saveUrl, ucHeaders(cookies, true), body.toString(), cookies);
        checkUcAuthFailure(res);
        JSONObject data = ucOkData(res);
        if (data == null) {
            JSONObject errJson = parseJsonSafe(res.body);
            AppLog.w(
                    "CloudPlayback",
                    "UC share save failed: http="
                            + res.code
                            + " status="
                            + (errJson != null ? errJson.optInt("status", -1) : -1)
                            + " code="
                            + (errJson != null ? errJson.optInt("code", -1) : -1));
            return "";
        }
        String taskId = data.optString("task_id", "").trim();
        boolean finishedImmediately = data.optBoolean("finish", false) || taskId.isEmpty();
        String owned = finishedImmediately ? extractSavedQuarkFid(data) : "";
        if (owned.isEmpty() && !taskId.isEmpty()) {
            for (int i = 0; i < 15 && guard.isCurrent(); i++) {
                String taskUrl =
                        UC_API_BASE
                                + "/1/clouddrive/task?pr=UCBrowser&fr=pc&task_id="
                                + urlEncode(taskId)
                                + "&retry_index="
                                + i;
                HttpRes taskRes =
                        httpRequest("GET", taskUrl, ucHeaders(cookies, false), null, cookies);
                checkUcAuthFailure(taskRes);
                JSONObject taskData = ucOkData(taskRes);
                int status = taskData == null ? -1 : taskData.optInt("status", -1);
                if (status == 2) {
                    owned = extractSavedQuarkFid(taskData);
                    if (owned.isEmpty()) {
                        owned =
                                findSavedUcFileInTempFolder(
                                        tempDirFid, expectedSize, saveStartedMs, cookies, guard);
                    }
                    break;
                }
                if (status != 0 && status != 1) break;
                if (i < 14) {
                    try {
                        Thread.sleep(350L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return "";
                    }
                }
            }
        }
        return owned;
    }

    private static String tryResolveUcDualTvOpenApiJson(
            String fid,
            String shareId,
            String shareToken,
            String fileToken,
            String pdirFid,
            String passcode,
            long expectedSize,
            Map<String, String> cookies,
            String grantedUcTvToken,
            AccessGuard tvGuard)
            throws IOException, JSONException {
        String tempDirFid = ensureUcTempFolder(cookies, tvGuard);
        if (tempDirFid.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w("CloudPlayback", "UC dual-mode aborted: tempDirFid empty");
            return null;
        }
        trimUcTempFolderBestEffort(tempDirFid, cookies, tvGuard);

        String ownedFid = "";
        if (!shareToken.isEmpty() && !fileToken.isEmpty()) {
            ownedFid =
                    saveUcShareFile(
                            shareId,
                            fid,
                            shareToken,
                            fileToken,
                            pdirFid,
                            tempDirFid,
                            expectedSize,
                            cookies,
                            tvGuard);
        }
        if (ownedFid.isEmpty() && tvGuard.isCurrent()) {
            ResolvedShareFile refreshed =
                    refreshUcShareFile(shareId, fid, pdirFid, passcode, cookies, tvGuard);
            if (refreshed != null && tvGuard.isCurrent()) {
                ownedFid =
                        saveUcShareFile(
                                shareId,
                                refreshed.fid,
                                refreshed.stoken,
                                refreshed.fileToken,
                                refreshed.parentFid,
                                tempDirFid,
                                expectedSize,
                                cookies,
                                tvGuard);
            }
        }
        if (ownedFid.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w("CloudPlayback", "UC dual-mode aborted: ownedFid empty");
            return null;
        }

        Map<String, String> tvMediaHeaders = new LinkedHashMap<>();
        tvMediaHeaders.put("User-Agent", TvUcTvOpenApi.TV_UA);
        List<String> pairs = new ArrayList<>();

        JSONObject dlPayload = TvUcTvOpenApi.requestTvFile("download", ownedFid, grantedUcTvToken);
        String dlUrl = normalizeHttpsUrl(TvUcTvOpenApi.extractDownloadUrl(dlPayload, expectedSize));

        JSONObject streamPayload =
                TvUcTvOpenApi.requestTvFile("streaming", ownedFid, grantedUcTvToken);
        List<TvUcTvOpenApi.StreamVariant> variants =
                TvUcTvOpenApi.extractStreamingVariants(streamPayload);

        boolean skipNagDownload =
                dlUrl != null
                        && !dlUrl.isEmpty()
                        && !variants.isEmpty()
                        && isUcNonVipNagClipUrl(dlUrl, tvMediaHeaders, expectedSize);
        if (skipNagDownload) {
            AppLog.i(
                    "CloudPlayback",
                    "Skipped UC TV non-VIP nag clip on download; promoting streaming variant");
            dlUrl = null;
        }
        if (dlUrl != null && !dlUrl.isEmpty() && tvGuard.isCurrent()) {
            pairs.add("UC TV 原画");
            pairs.add(registerLease(dlUrl, tvMediaHeaders, "", tvGuard));
        }
        boolean anyDirectHls = false;
        for (TvUcTvOpenApi.StreamVariant v : variants) {
            String u = normalizeHttpsUrl(v.url);
            if (u == null || !tvGuard.isCurrent()) continue;
            pairs.add(v.label);
            if (isHlsStreamUrl(u)) {
                // UC TV OpenAPI HLS (.m3u8) playlists use relative segment URIs and require only
                // TV_UA (no cookies), so pass the HTTPS playlist URL directly to Media3's
                // HlsMediaSource instead of the binary byte-range loopback proxy.
                pairs.add(u);
                anyDirectHls = true;
            } else {
                pairs.add(registerLease(u, tvMediaHeaders, "", tvGuard));
            }
        }
        if (pairs.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w(
                    "CloudPlayback",
                    "UC dual-mode aborted: TV OpenAPI returned 0 playable streams");
            return null;
        }

        JSONObject result = new JSONObject();
        result.put("parse", 0);
        if (anyDirectHls) {
            result.put("header", new JSONObject().put("User-Agent", TvUcTvOpenApi.TV_UA));
        }
        if (pairs.size() == 2) {
            result.put("url", pairs.get(1));
        } else {
            JSONArray arr = new JSONArray();
            for (String s : pairs) arr.put(s);
            result.put("url", arr);
        }
        AppLog.i(
                "CloudPlayback",
                "TV UC dual-mode OpenAPI resolved directly ("
                        + (pairs.size() / 2)
                        + " variants, first="
                        + pairs.get(0)
                        + (anyDirectHls ? ", hls" : "")
                        + ")");
        return result.toString();
    }

    static boolean isHlsStreamUrl(String url) {
        if (url == null || url.isEmpty()) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        String path = q >= 0 ? lower.substring(0, q) : lower;
        return path.endsWith(".m3u8")
                || path.contains(".m3u8/")
                || lower.contains("format=m3u8")
                || lower.contains("type=m3u8");
    }

    static boolean isUcNonVipNagClipUrl(
            String targetUrl, Map<String, String> headers, long expectedSize) {
        if (targetUrl == null || targetUrl.trim().isEmpty()) return false;
        if (targetUrl.toLowerCase(Locale.ROOT).contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5)) {
            return true;
        }
        HttpURLConnection conn = null;
        try {
            String current = targetUrl.trim();
            for (int hop = 0; hop < 4; hop++) {
                conn = ProxyAddress.openHttpConnection(new URL(current));
                conn.setRequestMethod("GET");
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(2500);
                conn.setReadTimeout(3000);
                if (headers != null) {
                    for (Map.Entry<String, String> h : headers.entrySet()) {
                        if (h.getKey() != null && h.getValue() != null && !h.getValue().isEmpty()) {
                            conn.setRequestProperty(h.getKey(), h.getValue());
                        }
                    }
                }
                conn.setRequestProperty("Range", "bytes=0-0");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    conn.disconnect();
                    conn = null;
                    if (loc == null || loc.trim().isEmpty()) return false;
                    current = new URL(new URL(current), loc.trim()).toString();
                    if (current.toLowerCase(Locale.ROOT)
                            .contains(TvUcTvOpenApi.UC_NON_VIP_NAG_MD5)) {
                        return true;
                    }
                    continue;
                }
                String etag = conn.getHeaderField("ETag");
                if (etag != null) {
                    String cleanEtag =
                            etag.replace("W/", "")
                                    .replace("\"", "")
                                    .trim()
                                    .toLowerCase(Locale.ROOT);
                    if (TvUcTvOpenApi.UC_NON_VIP_NAG_MD5.equals(cleanEtag)) {
                        return true;
                    }
                }
                long totalSize = parseTotalBytesFromHeaders(conn);
                if (totalSize > 0L) {
                    if (expectedSize >= 50_000_000L && totalSize < expectedSize / 4L) {
                        return true;
                    }
                    if (totalSize < 12_000_000L) {
                        return true;
                    }
                }
                return false;
            }
        } catch (Throwable ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return false;
    }

    private static long parseTotalBytesFromHeaders(HttpURLConnection conn) {
        if (conn == null) return -1L;
        String cr = conn.getHeaderField("Content-Range");
        if (cr != null) {
            int slash = cr.lastIndexOf('/');
            if (slash > 0 && slash + 1 < cr.length()) {
                try {
                    long total = Long.parseLong(cr.substring(slash + 1).trim());
                    if (total > 0L) return total;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        String cl = conn.getHeaderField("Content-Length");
        if (cl != null) {
            try {
                long len = Long.parseLong(cl.trim());
                if (len > 1L) return len;
            } catch (NumberFormatException ignored) {
            }
        }
        return -1L;
    }

    private static String fetchUcShareDownloadUrl(
            String fid,
            String shareId,
            String shareToken,
            String fileToken,
            long expectedSize,
            Map<String, String> cookies)
            throws IOException, JSONException {
        String url = UC_API_BASE + "/1/clouddrive/file/download?entry=ft&fr=pc&pr=UCBrowser";
        JSONObject body =
                new JSONObject()
                        .put("fids", new JSONArray().put(fid))
                        .put("pwd_id", shareId)
                        .put("stoken", shareToken)
                        .put("fids_token", new JSONArray().put(fileToken));
        HttpRes res = httpRequest("POST", url, ucHeaders(cookies, true), body.toString(), cookies);
        JSONObject json = parseJsonSafe(res.body);
        if (res.code == 401
                || (json != null
                        && (json.optInt("status", 200) == 401
                                || json.optInt("code", 0) == 31001))) {
            throw new CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步");
        }
        if (res.code != 200
                || json == null
                || json.optInt("code", 0) != 0
                || json.optInt("status", 200) != 200) {
            return "";
        }
        JSONArray data = json.optJSONArray("data");
        JSONObject first = data != null && data.length() == 1 ? data.optJSONObject(0) : null;
        if (first == null) return "";
        if ("ffc6341c056de41cf4ab95343d9c22fe".equalsIgnoreCase(first.optString("md5", ""))) {
            return "";
        }
        String returnedFid = first.isNull("fid") ? "" : first.optString("fid", "").trim();
        if (!returnedFid.isEmpty() && !fid.equals(returnedFid)) return "";
        long actualSize = first.optLong("size", 0L);
        if (actualSize > 0L && expectedSize > 0L && actualSize != expectedSize) return "";
        return first.optString("download_url", "").trim();
    }

    private static ResolvedShareFile refreshUcShareFile(
            String shareId,
            String fid,
            String pdirFid,
            String passcode,
            Map<String, String> cookies,
            AccessGuard guard)
            throws IOException, JSONException {
        String base = UC_API_BASE + "/1/clouddrive/share/sharepage/";
        String query = "?pr=UCBrowser&fr=pc";
        JSONObject body =
                new JSONObject()
                        .put("pwd_id", shareId)
                        .put("passcode", passcode == null ? "" : passcode);
        HttpRes tokenRes =
                httpRequest(
                        "POST",
                        base + "token" + query,
                        ucHeaders(cookies, true),
                        body.toString(),
                        cookies);
        JSONObject tokenJson = parseJsonSafe(tokenRes.body);
        JSONObject tokenData =
                tokenRes.code == 200 && tokenJson != null && tokenJson.optInt("code", 0) == 0
                        ? tokenJson.optJSONObject("data")
                        : null;
        String stoken = tokenData == null ? "" : tokenData.optString("stoken", "").trim();
        if (stoken.isEmpty()) return null;
        ArrayDeque<String> queue = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        String initialParent = pdirFid == null || pdirFid.isEmpty() ? "0" : pdirFid;
        queue.add(initialParent);
        visited.add(initialParent);
        if (!"0".equals(initialParent)) {
            queue.add("0");
            visited.add("0");
        }
        int foldersChecked = 0;
        while (!queue.isEmpty() && foldersChecked < 16 && guard.isCurrent()) {
            String dirFid = queue.poll();
            foldersChecked++;
            for (int page = 1; page <= 3 && guard.isCurrent(); page++) {
                String url =
                        base
                                + "detail"
                                + query
                                + "&pwd_id="
                                + urlEncode(shareId)
                                + "&stoken="
                                + urlEncode(stoken)
                                + "&pdir_fid="
                                + urlEncode(dirFid)
                                + "&_page="
                                + page
                                + "&_size=100&_fetch_banner=0&_fetch_share=0&_fetch_total=1";
                HttpRes res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies);
                JSONObject json = parseJsonSafe(res.body);
                JSONObject data =
                        res.code == 200 && json != null && json.optInt("code", 0) == 0
                                ? json.optJSONObject("data")
                                : null;
                JSONArray list = data == null ? null : data.optJSONArray("list");
                if (list == null || list.length() == 0) break;
                for (int i = 0; i < list.length(); i++) {
                    JSONObject row = list.optJSONObject(i);
                    if (row == null) continue;
                    String rowFid = row.optString("fid", "").trim();
                    if (rowFid.isEmpty()) continue;
                    boolean isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0;
                    if (isDir) {
                        if (visited.size() < 24 && visited.add(rowFid)) {
                            queue.add(rowFid);
                        }
                        continue;
                    }
                    if (fid.equals(rowFid)) {
                        String ft = row.optString("share_fid_token", "").trim();
                        if (!ft.isEmpty()) return new ResolvedShareFile(fid, stoken, ft, dirFid);
                    }
                }
                if (list.length() < 100) break;
            }
        }
        return null;
    }

    // ---- Shared HTTP / cookie / string utilities ----

    private static Map<String, String> quarkCookieHeaders(
            Map<String, String> cookies, boolean jsonContentType) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", formatCookieMap(cookies));
        h.put("User-Agent", QUARK_UA);
        h.put("Referer", QUARK_REFERER);
        h.put("Accept", "application/json");
        if (jsonContentType) h.put("Content-Type", "application/json; charset=UTF-8");
        return h;
    }

    private static Map<String, String> ucHeaders(
            Map<String, String> cookies, boolean jsonContentType) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Cookie", formatCookieMap(cookies));
        h.put("User-Agent", UC_UA);
        h.put("Referer", UC_ORIGIN + "/");
        h.put("Origin", UC_ORIGIN);
        h.put("Accept", "application/json");
        if (jsonContentType) h.put("Content-Type", "application/json; charset=UTF-8");
        return h;
    }

    private static Map<String, String> buildQuarkMediaHeaders(
            String address, Map<String, String> cookies) {
        Map<String, String> media = new LinkedHashMap<>();
        media.put("User-Agent", QUARK_UA);
        media.put("Referer", QUARK_REFERER);
        try {
            URI uri = URI.create(address);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (host.endsWith(".quark.cn")) {
                String effectiveCookie = formatCookieMap(cookies);
                if (!effectiveCookie.isEmpty()) media.put("Cookie", effectiveCookie);
            }
        } catch (IllegalArgumentException ignored) {
        }
        return media;
    }

    private static HttpRes httpRequest(
            String method,
            String urlStr,
            Map<String, String> headers,
            String jsonBody,
            Map<String, String> cookieJar)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setInstanceFollowRedirects(true);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null && !e.getValue().isEmpty()) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (jsonBody != null) {
                conn.setDoOutput(true);
                byte[] payload = jsonBody.getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(payload);
                }
            }
            int code = conn.getResponseCode();
            if (cookieJar != null) {
                Map<String, List<String>> respHeaders = conn.getHeaderFields();
                if (respHeaders != null) {
                    for (Map.Entry<String, List<String>> entry : respHeaders.entrySet()) {
                        if (!"Set-Cookie".equalsIgnoreCase(entry.getKey())
                                || entry.getValue() == null) {
                            continue;
                        }
                        for (String sc : entry.getValue()) {
                            if (sc == null || sc.isEmpty()) continue;
                            String firstPart = sc.split(";", 2)[0].trim();
                            int eq = firstPart.indexOf('=');
                            if (eq > 0) {
                                String k = firstPart.substring(0, eq).trim();
                                String v = firstPart.substring(eq + 1).trim();
                                if (!k.isEmpty() && !v.isEmpty()) cookieJar.put(k, v);
                            }
                        }
                    }
                }
            }
            InputStream is =
                    code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return new HttpRes(code, "");
            try (InputStream in = is) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = in.read(buf)) != -1 && total < 2 * 1024 * 1024) {
                    baos.write(buf, 0, n);
                    total += n;
                }
                return new HttpRes(code, new String(baos.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            conn.disconnect();
        }
    }

    static Map<String, String> parseCookieMap(String cookie) {
        Map<String, String> out = new LinkedHashMap<>();
        if (cookie == null || cookie.trim().isEmpty()) return out;
        for (String part : cookie.split(";")) {
            String t = part.trim();
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).trim();
            String v = t.substring(eq + 1).trim();
            if (!k.isEmpty()) out.put(k, v);
        }
        return out;
    }

    static String formatCookieMap(Map<String, String> cookies) {
        if (cookies == null || cookies.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue() == null ? "" : e.getValue());
        }
        return sb.toString();
    }

    private static String cookieValueIgnoreCase(Map<String, String> cookies, String name) {
        if (cookies == null || name == null) return "";
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (name.equalsIgnoreCase(e.getKey())) {
                return e.getValue() == null ? "" : e.getValue().trim();
            }
        }
        return "";
    }

    private static JSONObject parseJsonSafe(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (!t.startsWith("{")) return null;
        try {
            return new JSONObject(t);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizeHttpsUrl(String address) {
        if (address == null || address.trim().isEmpty()) return null;
        String clean = address.trim();
        try {
            URI uri = URI.create(clean);
            if (uri.getHost() == null || uri.getUserInfo() != null) return null;
            if (uri.getPort() != -1 && uri.getPort() != 443 && uri.getPort() != 80) return null;
            if ("http".equalsIgnoreCase(uri.getScheme())) {
                return "https" + clean.substring(clean.indexOf(':'));
            }
            if (!"https".equalsIgnoreCase(uri.getScheme())) return null;
            return clean;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static int quarkResolutionRank(String res) {
        String r = res == null ? "" : res.trim().toLowerCase(Locale.ROOT);
        if ("4k".equals(r)) return 6;
        if ("2k".equals(r)) return 5;
        if ("super".equals(r)) return 4;
        if ("high".equals(r)) return 3;
        if ("normal".equals(r)) return 2;
        return 1;
    }

    private static String formatQuarkResLabel(String res) {
        if ("4k".equalsIgnoreCase(res)) return "4K";
        if ("2k".equalsIgnoreCase(res)) return "2K";
        if ("super".equalsIgnoreCase(res)) return "超清 1080P";
        if ("high".equalsIgnoreCase(res)) return "高清 720P";
        if ("low".equalsIgnoreCase(res)) return "标清";
        return res == null || res.isEmpty() ? "流畅" : res.toUpperCase(Locale.ROOT);
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean isHex32(String s) {
        return s != null && s.matches("[0-9a-fA-F]{32}");
    }

    private static boolean isQuarkFileToken(String s) {
        return s != null
                && s.matches("[A-Za-z0-9_+/=%-]{12,256}")
                && !s.regionMatches(true, 0, "http", 0, 4);
    }

    private static boolean isQuarkShareIdToken(String s) {
        return s != null && s.matches("[A-Za-z0-9]{8,24}") && !isHex32(s);
    }

    private static String extractQuarkShareIdFromUrl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile(
                                "(?i)(?:pan\\.quark\\.cn|drive\\.uc\\.cn)/s/([A-Za-z0-9]{8,24})")
                        .matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    private static String optNonNullString(JSONObject obj, String... keys) {
        if (obj == null || keys == null) return "";
        for (String key : keys) {
            if (key == null || !obj.has(key) || obj.isNull(key)) continue;
            Object val = obj.opt(key);
            if (val instanceof String) {
                String s = ((String) val).trim();
                if (!s.isEmpty() && !"null".equalsIgnoreCase(s)) return s;
            }
        }
        return "";
    }

    private static byte[] decodeBase64Loose(String input) {
        if (input == null || input.isEmpty()) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream((input.length() * 3) / 4);
        int buf = 0, bits = 0;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == '=') break;
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+' || c == '-') v = 62;
            else if (c == '/' || c == '_') v = 63;
            else continue;
            buf = (buf << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buf >> bits) & 0xff);
            }
        }
        return out.toByteArray();
    }

    private static String decodeUrlTokenIfEncoded(String raw) {
        if (raw == null || raw.isEmpty() || raw.indexOf('%') < 0) return raw == null ? "" : raw;
        try {
            return URLDecoder.decode(raw, "UTF-8");
        } catch (Exception ignored) {
            return raw;
        }
    }
}
