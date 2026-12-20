package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Native UC TV OpenAPI client for Android TV dual-scan acceleration ("UC 双端加速 / TV 原画 Token").
 *
 * <p>Implements the UC TV OAuth QR authorization flow ({@code /oauth/authorize} -> {@code
 * /oauth/code} -> {@code /ucdrive/token}), automatic refresh-token rotation, and high-speed TV
 * channel file resolution ({@code /file?method=download} &amp; {@code /file?method=streaming})
 * paired with UC Web Cookie share-saving.
 */
final class TvUcTvOpenApi {
    static final String OPEN_API_BASE = "https://open-api-drive.uc.cn";
    static final String TOKEN_EXCHANGE_URL = "http://api.extscreen.com/ucdrive/token";
    static final String CLIENT_ID = "5acf882d27b74502b7040b0c65519aa7";
    static final String SIGN_KEY = "l3srvtd7p42l0d0x1u8d7yc8ye9kki4d";
    static final String APP_VER = "1.6.8";
    static final String CHANNEL = "UCTVOFFICIALWEB";
    static final String UC_NON_VIP_NAG_MD5 = "ffc6341c056de41cf4ab95343d9c22fe";
    static final String TV_UA =
            "Mozilla/5.0 (Linux; U; Android 13; zh-cn; M2004J7AC Build/UKQ1.231108.001) "
                    + "AppleWebKit/533.1 (KHTML, like Gecko) Mobile Safari/533.1";

    private static final int MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    private static final ConcurrentHashMap<String, TokenBundle> REFRESHED_CACHE =
            new ConcurrentHashMap<>();

    static final class SignedHeaders {
        final Map<String, String> headers;
        final String reqId;
        final String timestamp;

        SignedHeaders(Map<String, String> headers, String reqId, String timestamp) {
            this.headers = headers;
            this.reqId = reqId;
            this.timestamp = timestamp;
        }
    }

    static final class QrSession {
        final String queryToken;
        final String deviceId;
        final String qrPngBase64;

        QrSession(String queryToken, String deviceId, String qrPngBase64) {
            this.queryToken = queryToken == null ? "" : queryToken.trim();
            this.deviceId = deviceId == null ? "" : deviceId.trim();
            this.qrPngBase64 = qrPngBase64 == null ? "" : qrPngBase64.trim();
        }
    }

    enum PollState {
        WAITING,
        CONFIRMED,
        EXPIRED,
        ERROR
    }

    static final class PollResult {
        final PollState state;
        final String message;
        final String credentialJson;

        PollResult(PollState state, String message, String credentialJson) {
            this.state = state;
            this.message = message == null ? "" : message;
            this.credentialJson = credentialJson == null ? "" : credentialJson;
        }
    }

    static final class TokenBundle {
        final String accessToken;
        final String refreshToken;
        final String deviceId;
        final long expiresAtMs;

        TokenBundle(String accessToken, String refreshToken, String deviceId, long expiresAtMs) {
            this.accessToken = accessToken == null ? "" : accessToken.trim();
            this.refreshToken = refreshToken == null ? "" : refreshToken.trim();
            this.deviceId = deviceId == null ? "" : deviceId.trim();
            this.expiresAtMs = Math.max(0L, expiresAtMs);
        }

        boolean hasUsableToken() {
            return !accessToken.isEmpty() || !refreshToken.isEmpty();
        }

        String toCanonicalJson() {
            try {
                JSONObject obj = new JSONObject();
                if (!accessToken.isEmpty()) obj.put("access_token", accessToken);
                if (!refreshToken.isEmpty()) obj.put("refresh_token", refreshToken);
                if (!deviceId.isEmpty()) obj.put("device_id", deviceId);
                if (expiresAtMs > 0L) obj.put("expires_at_ms", expiresAtMs);
                return obj.toString();
            } catch (JSONException ignored) {
                return "";
            }
        }
    }

    static final class StreamVariant {
        final String url;
        final String label;
        final int rank;
        final int height;
        final long size;
        final int durationSec;

        StreamVariant(String url, String label, int rank, int height, long size) {
            this(url, label, rank, height, size, 0);
        }

        StreamVariant(String url, String label, int rank, int height, long size, int durationSec) {
            this.url = url;
            this.label = label;
            this.rank = rank;
            this.height = height;
            this.size = size;
            this.durationSec = Math.max(0, durationSec);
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

    private TvUcTvOpenApi() {}

    static String generateDeviceId() {
        String seed = System.currentTimeMillis() + "-" + UUID.randomUUID().toString();
        return hexDigest("MD5", seed);
    }

    static SignedHeaders buildSignedHeaders(
            String method, String pathname, String deviceId, long timestampMs) {
        return KinoUcTvOpenApiCodecSupport.buildSignedHeaders(
                method, pathname, deviceId, timestampMs);
    }

    static JSONObject buildTokenRequestBody(
            String deviceId, String code, String refreshToken, long timestampMs)
            throws JSONException {
        return KinoUcTvOpenApiCodecSupport.buildTokenRequestBody(
                deviceId, code, refreshToken, timestampMs);
    }

    static TokenBundle parseTokenExchangeResponse(
            String rawBody, String deviceId, String fallbackRefreshToken, long nowMs)
            throws IOException {
        return KinoUcTvOpenApiCodecSupport.parseTokenExchangeResponse(
                rawBody, deviceId, fallbackRefreshToken, nowMs);
    }

    /**
     * Parses a stored {@code uc_tv} credential (either canonical JSON with {@code access_token} /
     * {@code refresh_token} / {@code device_id} or a raw opaque refresh token string). Rejects UC
     * web cookies ({@code __pus=} / {@code __puus=}) so PC cookie and TV token never mix.
     */
    static TokenBundle parseTokenBundle(String raw) {
        return KinoUcTvOpenApiCodecSupport.parseTokenBundle(raw);
    }

    static QrSession startQrSession(String existingDeviceId) throws IOException {
        String deviceId =
                existingDeviceId != null && !existingDeviceId.trim().isEmpty()
                        ? existingDeviceId.trim()
                        : generateDeviceId();
        String pathname = "/oauth/authorize";
        SignedHeaders signed =
                buildSignedHeaders("GET", pathname, deviceId, System.currentTimeMillis());
        Map<String, String> query = baseDeviceQuery(signed.reqId, "", deviceId);
        query.put("auth_type", "code");
        query.put("client_id", CLIENT_ID);
        query.put("scope", "netdisk");
        query.put("qrcode", "1");
        query.put("qr_width", "460");
        query.put("qr_height", "460");
        String url = buildOpenApiUrl(pathname, query);
        HttpRes res = httpRequest("GET", url, signed.headers, null);
        if (res.code < 200 || res.code >= 300) {
            throw new IOException("获取 UC TV 二维码失败（HTTP " + res.code + "）");
        }
        JSONObject root = parseJsonSafe(res.body);
        if (root == null) {
            throw new IOException("UC TV 二维码响应解析失败");
        }
        int status = root.optInt("status", -1);
        String rawQr = root.optString("qr_data", "").replace("\r", "").replace("\n", "").trim();
        if (rawQr.toLowerCase(Locale.ROOT).startsWith("data:image/")) {
            int comma = rawQr.indexOf(',');
            if (comma >= 0) rawQr = rawQr.substring(comma + 1).trim();
        }
        String queryToken = root.optString("query_token", "").trim();
        if (status != 0 || rawQr.isEmpty() || queryToken.isEmpty()) {
            String errMsg = optCleanString(root, "error_info", "message", "msg");
            throw new IOException(errMsg.isEmpty() ? "获取 UC TV 扫码二维码失败" : errMsg);
        }
        return new QrSession(queryToken, deviceId, rawQr);
    }

    static PollResult pollQrSession(QrSession session) throws IOException {
        if (session == null || session.queryToken.isEmpty()) {
            return new PollResult(PollState.ERROR, "UC TV 扫码会话无效", "");
        }
        String deviceId = session.deviceId.isEmpty() ? generateDeviceId() : session.deviceId;
        String pathname = "/oauth/code";
        SignedHeaders signed =
                buildSignedHeaders("GET", pathname, deviceId, System.currentTimeMillis());
        Map<String, String> query = baseDeviceQuery(signed.reqId, "", deviceId);
        query.put("client_id", CLIENT_ID);
        query.put("scope", "netdisk");
        query.put("query_token", session.queryToken);
        String url = buildOpenApiUrl(pathname, query);
        HttpRes res = httpRequest("GET", url, signed.headers, null);
        return interpretPollCodeResponse(res.code, res.body, deviceId, true);
    }

    static PollResult interpretPollCodeResponse(
            int httpCode, String rawBody, String deviceId, boolean exchangeOnCode)
            throws IOException {
        JSONObject root = parseJsonSafe(rawBody);
        if (root == null) {
            if (httpCode < 200 || httpCode >= 300) {
                return new PollResult(PollState.ERROR, "UC TV 扫码状态查询失败（HTTP " + httpCode + "）", "");
            }
            return new PollResult(PollState.ERROR, "UC TV 扫码响应异常", "");
        }
        int status = root.optInt("status", -1);
        int errno = root.optInt("errno", -1);
        String errorInfo = optCleanString(root, "error_info", "message", "msg");
        String code = root.optString("code", "").trim();
        if (code.isEmpty()) {
            JSONObject dataObj = root.optJSONObject("data");
            if (dataObj != null) code = dataObj.optString("code", "").trim();
        }
        if (httpCode >= 200 && httpCode < 300 && status == 0 && !code.isEmpty()) {
            if (!exchangeOnCode) {
                return new PollResult(PollState.CONFIRMED, "UC TV 授权码已获取", code);
            }
            TokenBundle exchanged = exchangeCodeForToken(deviceId, code);
            return new PollResult(
                    PollState.CONFIRMED, "UC TV 原画极速令牌已授权", exchanged.toCanonicalJson());
        }
        // UC OpenAPI returns HTTP 400 with errno=11003 ("用户未确认授权") while awaiting QR scan.
        if (errno == 11003
                || errorInfo.contains("未确认")
                || errorInfo.contains("未扫码")
                || errorInfo.contains("等待")) {
            return new PollResult(PollState.WAITING, "UC 浏览器扫码 · 等待手机确认…", "");
        }
        if (errorInfo.contains("过期") || errorInfo.contains("失效")) {
            return new PollResult(PollState.EXPIRED, "UC TV 二维码已过期 · 按确定键刷新", "");
        }
        if (httpCode < 200 || httpCode >= 300) {
            return new PollResult(
                    PollState.ERROR,
                    errorInfo.isEmpty() ? ("UC TV 扫码状态查询失败（HTTP " + httpCode + "）") : errorInfo,
                    "");
        }
        return new PollResult(
                PollState.ERROR, errorInfo.isEmpty() ? "UC TV 扫码授权失败" : errorInfo, "");
    }

    static TokenBundle exchangeCodeForToken(String deviceId, String code) throws IOException {
        try {
            long now = System.currentTimeMillis();
            JSONObject body = buildTokenRequestBody(deviceId, code, null, now);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Accept", "application/json, text/plain, */*");
            headers.put("Content-Type", "application/json; charset=utf-8");
            headers.put("User-Agent", TV_UA);
            HttpRes res = httpRequest("POST", TOKEN_EXCHANGE_URL, headers, body.toString());
            if (res.code < 200 || res.code >= 300) {
                throw new IOException("UC TV 令牌换取失败（HTTP " + res.code + "）");
            }
            return parseTokenExchangeResponse(res.body, deviceId, "", now);
        } catch (JSONException e) {
            throw new IOException("构造 UC TV 令牌请求失败", e);
        }
    }

    static TokenBundle refreshToken(String refreshToken, String deviceId) throws IOException {
        String cleanRefresh = refreshToken == null ? "" : refreshToken.trim();
        if (cleanRefresh.isEmpty()) {
            throw new IOException("缺少 UC TV 刷新令牌");
        }
        String effectiveDeviceId =
                deviceId != null && !deviceId.trim().isEmpty()
                        ? deviceId.trim()
                        : generateDeviceId();
        try {
            long now = System.currentTimeMillis();
            JSONObject body = buildTokenRequestBody(effectiveDeviceId, null, cleanRefresh, now);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Accept", "application/json, text/plain, */*");
            headers.put("Content-Type", "application/json; charset=utf-8");
            headers.put("User-Agent", TV_UA);
            HttpRes res = httpRequest("POST", TOKEN_EXCHANGE_URL, headers, body.toString());
            if (res.code < 200 || res.code >= 300) {
                throw new IOException("UC TV 令牌刷新失败（HTTP " + res.code + "）");
            }
            return parseTokenExchangeResponse(res.body, effectiveDeviceId, cleanRefresh, now);
        } catch (JSONException e) {
            throw new IOException("构造 UC TV 刷新请求失败", e);
        }
    }

    /**
     * Resolves a saved UC file via UC TV OpenAPI ({@code /file?method=download} or {@code
     * method=streaming}) using a cached/auto-refreshed TV access token keyed by the raw vaulted
     * credential so {@link NetdiskCookieSync} grant fingerprints remain untouched.
     */
    static JSONObject requestTvFile(String method, String fid, String rawGrantedUcTv)
            throws IOException {
        if (fid == null || fid.trim().isEmpty() || rawGrantedUcTv == null) return null;
        String cacheKey = hexDigest("SHA-256", rawGrantedUcTv.trim());
        TokenBundle current = REFRESHED_CACHE.get(cacheKey);
        if (current == null) {
            current = parseTokenBundle(rawGrantedUcTv);
        }
        if (current == null || !current.hasUsableToken()) return null;
        if (current.deviceId.isEmpty()) {
            current =
                    new TokenBundle(
                            current.accessToken,
                            current.refreshToken,
                            generateDeviceId(),
                            current.expiresAtMs);
            REFRESHED_CACHE.put(cacheKey, current);
        }
        long now = System.currentTimeMillis();
        boolean didRefresh = false;
        if (current.accessToken.isEmpty()
                || (current.expiresAtMs > 0L && current.expiresAtMs <= now + 60_000L)) {
            if (!current.refreshToken.isEmpty()) {
                try {
                    current = refreshToken(current.refreshToken, current.deviceId);
                    REFRESHED_CACHE.put(cacheKey, current);
                    didRefresh = true;
                } catch (IOException refreshErr) {
                    AppLog.w(
                            "CloudPlayback",
                            "UC TV token initial refresh failed: " + refreshErr.getMessage());
                }
            }
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            if (current.accessToken.isEmpty()) return null;
            SignedHeaders signed =
                    buildSignedHeaders(
                            "GET", "/file", current.deviceId, System.currentTimeMillis());
            Map<String, String> query = new LinkedHashMap<>();
            query.put("method", method);
            query.put("group_by", "source");
            query.put("fid", fid.trim());
            query.put("resolution", "low,normal,high,super,2k,4k");
            query.put("support", "dolby_vision");
            query.putAll(baseDeviceQuery(signed.reqId, current.accessToken, current.deviceId));
            String url = buildOpenApiUrl("/file", query);
            HttpRes res = httpRequest("GET", url, signed.headers, null);
            JSONObject parsed = parseJsonSafe(res.body);
            int status = parsed != null ? parsed.optInt("status", 0) : -1;
            int errno = parsed != null ? parsed.optInt("errno", parsed.optInt("code", 0)) : -1;
            String errInfo =
                    parsed != null ? optCleanString(parsed, "error_info", "message", "msg") : "";
            String lowerErr = errInfo.toLowerCase(Locale.ROOT);
            boolean expired =
                    res.code == 401
                            || errno == 10001
                            || lowerErr.contains("access_token")
                            || lowerErr.contains("invalid token")
                            || errInfo.contains("过期");
            if (expired && attempt == 0 && !didRefresh && !current.refreshToken.isEmpty()) {
                didRefresh = true;
                current = refreshToken(current.refreshToken, current.deviceId);
                REFRESHED_CACHE.put(cacheKey, current);
                continue;
            }
            if (res.code < 200 || res.code >= 300 || parsed == null) {
                AppLog.w("CloudPlayback", "UC TV /file(" + method + ") failed http=" + res.code);
                return null;
            }
            if (status != 0 && status != 200) {
                AppLog.w(
                        "CloudPlayback",
                        "UC TV /file("
                                + method
                                + ") rejected status="
                                + status
                                + " errno="
                                + errno);
                return null;
            }
            return parsed;
        }
        return null;
    }

    static String extractDownloadUrl(JSONObject payload) {
        return extractDownloadUrl(payload, 0L);
    }

    static String extractDownloadUrl(JSONObject payload, long expectedSize) {
        return KinoUcTvOpenApiCodecSupport.extractDownloadUrl(payload, expectedSize);
    }

    static List<StreamVariant> extractStreamingVariants(JSONObject payload) {
        return KinoUcTvOpenApiCodecSupport.extractStreamingVariants(payload);
    }

    static void clearRefreshedCache() {
        REFRESHED_CACHE.clear();
    }

    private static Map<String, String> baseDeviceQuery(
            String reqId, String accessToken, String deviceId) {
        return KinoUcTvOpenApiCodecSupport.baseDeviceQuery(reqId, accessToken, deviceId);
    }

    static String buildOpenApiUrl(String pathname, Map<String, String> query) {
        return KinoUcTvOpenApiCodecSupport.buildOpenApiUrl(pathname, query);
    }

    private static HttpRes httpRequest(
            String method, String urlStr, Map<String, String> headers, String jsonBody)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(15_000);
            conn.setInstanceFollowRedirects(false);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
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
            InputStream is =
                    code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return new HttpRes(code, "");
            try (InputStream in = is) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                int total = 0;
                while ((n = in.read(buf)) != -1 && total < MAX_RESPONSE_BYTES) {
                    baos.write(buf, 0, n);
                    total += n;
                }
                return new HttpRes(code, new String(baos.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String optCleanString(JSONObject obj, String... keys) {
        return KinoUcTvOpenApiCodecSupport.optCleanString(obj, keys);
    }

    private static JSONObject parseJsonSafe(String raw) {
        return KinoUcTvOpenApiCodecSupport.parseJsonSafe(raw);
    }

    private static String hexDigest(String algorithm, String text) {
        return KinoUcTvOpenApiCodecSupport.hexDigest(algorithm, text);
    }
}
