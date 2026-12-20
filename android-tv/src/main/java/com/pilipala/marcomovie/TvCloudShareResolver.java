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

    static final ConcurrentHashMap<String, StreamLease> LEASES = new ConcurrentHashMap<>();
    static final ThreadPoolExecutor PREFETCH_POOL = createPrefetchPool();
    static final ExecutorService DISCONNECT_POOL =
            com.poixtig.kino.core.KinoExecutors.newBoundedPool("tv-cloud-disconnect", 2, 30L);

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
        return KinoCmsUrlRules.detectDriveFromLineName(flag);
    }

    static boolean isFtyLocalProxyUrl(String address) {
        return KinoCmsUrlRules.isFtyLocalProxyUrl(address);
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
        return KinoCloudShareSpecParser.parseQuarkShareSpec(rawId);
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

    /** Parses simple HTTP byte range headers: returns {start, endOrMinus1} or null if unsupported. */
    static long[] parseClientRange(String rangeHeader) {
        return KinoCmsUrlRules.parseClientRange(rangeHeader);
    }

    /** Parses Content-Range: bytes start-end/total -> {start, end, total} or null. */
    static long[] parseContentRange(String header) {
        return KinoCmsUrlRules.parseContentRange(header);
    }

    static Object[] resolveLease(String leaseId, Map<String, String> requestHeaders)
            throws IOException {
        return TvCloudLeaseStream.resolveLease(leaseId, requestHeaders);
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
        return KinoCmsUrlRules.shouldPreferOriginalOverTranscoded4k(topTranscoded, hwSupportsAvc4k60);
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

    static void copyHeaderIfPresent(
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
        return KinoCloudShareSpecParser.isUcNonVipNagClipUrl(targetUrl, headers, expectedSize);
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
        return KinoCloudShareCookieAndUrlSupport.parseCookieMap(cookie);
    }

    static String formatCookieMap(Map<String, String> cookies) {
        return KinoCloudShareCookieAndUrlSupport.formatCookieMap(cookies);
    }

    private static String cookieValueIgnoreCase(Map<String, String> cookies, String name) {
        return KinoCloudShareCookieAndUrlSupport.cookieValueIgnoreCase(cookies, name);
    }

    private static JSONObject parseJsonSafe(String raw) {
        return KinoCloudShareCookieAndUrlSupport.parseJsonSafe(raw);
    }

    private static String normalizeHttpsUrl(String address) {
        return KinoCloudShareCookieAndUrlSupport.normalizeHttpsUrl(address);
    }

    private static int quarkResolutionRank(String res) {
        return KinoCloudShareCookieAndUrlSupport.quarkResolutionRank(res);
    }

    private static String formatQuarkResLabel(String res) {
        return KinoCloudShareCookieAndUrlSupport.formatQuarkResLabel(res);
    }

    private static String urlEncode(String s) {
        return KinoCloudShareCookieAndUrlSupport.urlEncode(s);
    }

    private static String optNonNullString(JSONObject obj, String... keys) {
        return KinoCloudShareSpecParser.optNonNullString(obj, keys);
    }

    private static String decodeUrlTokenIfEncoded(String raw) {
        return KinoCloudShareSpecParser.decodeUrlTokenIfEncoded(raw);
    }
}
