// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/**
 * Native official QR login service for Android TV covering Quark, UC Web (扫码①), Baidu, and
 * Aliyun Drive.
 *
 * <p>Stores plaintext credentials directly into {@code marco_netdisk_vault} (plus Quark mobile
 * {@code serviceTicket} for FTY {@code *Guard} sources) so every engine — CatPaw, FTY Guard, Wex,
 * PG, Pan, OK, JS, and Python — receives valid cookies/tokens immediately after user-confirmed
 * cross-source sync. Uses only official public consumer cloud API hosts and renders QR codes
 * locally.
 */
final class TvNetdiskDirectQr {
    private static final java.util.regex.Pattern RX_WHITESPACE = java.util.regex.Pattern.compile("\\s+");
    enum PollState {
        WAITING,
        SCANNED,
        CONFIRMED,
        EXPIRED,
        ERROR
    }

    static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    static final class Endpoints {
        String quarkUopBase = "https://uop.quark.cn";
        String quarkSuBase = "https://su.quark.cn";
        String quarkPanBase = "https://pan.quark.cn";
        String quarkDriveBase = "https://drive-pc.quark.cn";

        String ucOpenBase = "https://api.open.uc.cn";
        String ucSuBase = "https://su.uc.cn";
        String ucDriveBase = "https://drive.uc.cn";
        boolean warmUcPcCookie = true;

        String baiduPassportBase = "https://passport.baidu.com";
        String baiduWappassBase = "https://wappass.baidu.com";
        String baiduPanBase = "https://pan.baidu.com";

        String aliPassportBase = "https://passport.aliyundrive.com";
    }

    static final class QrSession {
        final String driveKey;
        final String qrUrl;
        final String token;
        final String extra;
        final Map<String, String> cookies = new ConcurrentHashMap<>();
        final AtomicReference<String> cachedTicket = new AtomicReference<>("");
        final AtomicBoolean aborted = new AtomicBoolean(false);
        final AtomicReference<HttpURLConnection> activeConn = new AtomicReference<>();

        QrSession(String driveKey, String qrUrl, String token, String extra) {
            this.driveKey = driveKey == null ? "" : driveKey.trim().toLowerCase(Locale.ROOT);
            this.qrUrl = qrUrl == null ? "" : qrUrl.trim();
            this.token = token == null ? "" : token.trim();
            this.extra = extra == null ? "" : extra.trim();
        }

        void abort() {
            aborted.set(true);
            HttpURLConnection conn = activeConn.getAndSet(null);
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static final class PollResult {
        final PollState state;
        final String credential;
        final String quarkMobileTicket;
        final String message;

        PollResult(PollState state, String credential, String quarkMobileTicket, String message) {
            this.state = state;
            this.credential = credential == null ? "" : credential.trim();
            this.quarkMobileTicket = quarkMobileTicket == null ? "" : quarkMobileTicket.trim();
            this.message = message == null ? "" : message;
        }
    }

    static final class HttpResult {
        final int code;
        final String body;

        HttpResult(int code, String body) {
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    private final Endpoints endpoints;

    TvNetdiskDirectQr() {
        this(new Endpoints());
    }

    TvNetdiskDirectQr(Endpoints endpoints) {
        this.endpoints = endpoints == null ? new Endpoints() : endpoints;
    }

    static boolean supports(String driveKey) {
        if (driveKey == null) return false;
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        return "quark".equals(k) || "uc".equals(k) || "baidu".equals(k) || "ali".equals(k);
    }

    static String scanPromptHint(String driveKey) {
        if ("quark".equalsIgnoreCase(driveKey)) return "夸克 App 扫码 · 支持全源同步";
        if ("uc".equalsIgnoreCase(driveKey)) return "UC App 扫码① · 网页分享凭据";
        if ("baidu".equalsIgnoreCase(driveKey)) return "百度网盘 App 扫码 · 支持全源同步";
        if ("ali".equalsIgnoreCase(driveKey)) return "阿里云盘 App 扫码 · 支持全源同步";
        return "请使用手机 App 扫码登录";
    }

    QrSession startSession(String driveKey) throws IOException {
        if (driveKey == null) throw new IOException("网盘类型为空");
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        if ("quark".equals(k)) return startQuark();
        if ("uc".equals(k)) return startUc();
        if ("baidu".equals(k)) return startBaidu();
        if ("ali".equals(k)) return startAli();
        throw new IOException("不支持内置扫码的网盘：" + driveKey);
    }

    PollResult pollSession(QrSession session) {
        if (session == null || session.aborted.get()) {
            return new PollResult(PollState.ERROR, "", "", "扫码会话已取消");
        }
        try {
            if ("quark".equals(session.driveKey)) return pollQuark(session);
            if ("uc".equals(session.driveKey)) return pollUc(session);
            if ("baidu".equals(session.driveKey)) return pollBaidu(session);
            if ("ali".equals(session.driveKey)) return pollAli(session);
            return new PollResult(PollState.ERROR, "", "", "不支持的网盘类型");
        } catch (IOException e) {
            if (session.aborted.get()) {
                return new PollResult(PollState.ERROR, "", "", "扫码已取消");
            }
            return new PollResult(PollState.WAITING, "", "", "网络波动，继续等待确认…");
        } catch (Throwable t) {
            return new PollResult(PollState.ERROR, "", "", t.getClass().getSimpleName());
        }
    }

    // ---- Quark ----

    private QrSession startQuark() throws IOException {
        long now = System.currentTimeMillis();
        String url =
                endpoints.quarkUopBase
                        + "/cas/ajax/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id="
                        + now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Origin", endpoints.quarkPanBase);
        headers.put("Referer", endpoints.quarkPanBase + "/");
        headers.put("Cache-Control", "no-cache");
        HttpResult res = httpGet(url, headers, 12_000, null, null);
        JSONObject json = parseJson(res.body);
        if (json.optInt("status", -1) != 2000000) {
            throw new IOException("获取夸克登录二维码失败（status=" + json.optInt("status", -1) + "）");
        }
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data != null ? data.optJSONObject("members") : null;
        String token = members != null ? members.optString("token", "").trim() : "";
        if (token.isEmpty()) throw new IOException("夸克二维码 token 为空");
        String qrUrl =
                endpoints.quarkSuBase
                        + "/4_eMHBJ?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token="
                        + urlEncode(token)
                        + "&client_id=532&ssb=weblogin&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400";
        return new QrSession("quark", qrUrl, token, "");
    }

    private PollResult pollQuark(QrSession session) throws IOException {
        String st = session.cachedTicket.get();
        if (st == null || st.isEmpty()) {
            long now = System.currentTimeMillis();
            String url =
                    endpoints.quarkUopBase
                            + "/cas/ajax/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token="
                            + urlEncode(session.token)
                            + "&request_id="
                            + now;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", DESKTOP_UA);
            headers.put("Origin", endpoints.quarkPanBase);
            headers.put("Referer", endpoints.quarkPanBase + "/");
            HttpResult res = httpGet(url, headers, 12_000, null, session);
            JSONObject json = parseJson(res.body);
            int status = json.optInt("status", -1);
            if (status == 50004001) {
                return new PollResult(PollState.WAITING, "", "", "夸克 App 扫码 · 支持全源同步");
            }
            if (status == 50004002) {
                return new PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新");
            }
            if (status != 2000000) {
                return new PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…");
            }
            JSONObject data = json.optJSONObject("data");
            JSONObject members = data != null ? data.optJSONObject("members") : null;
            st = members != null ? members.optString("service_ticket", "").trim() : "";
            if (st.isEmpty()) {
                return new PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…");
            }
            session.cachedTicket.set(st);
        }
        String[] exchanged = exchangeQuarkServiceTicket(st, session);
        if (exchanged == null || exchanged.length < 2 || !hasUsableQuarkOrUcCookie(exchanged[0])) {
            return new PollResult(PollState.ERROR, "", "", "夸克未返回有效 Cookie，请刷新重试");
        }
        return new PollResult(PollState.CONFIRMED, exchanged[0], exchanged[1], "夸克网盘登录成功");
    }

    static String[] exchangeQuarkServiceTicket(String st) {
        try {
            return new TvNetdiskDirectQr().exchangeQuarkServiceTicket(st, null);
        } catch (IOException ignored) {
            return null;
        }
    }

    String[] exchangeQuarkServiceTicket(String st, QrSession session) throws IOException {
        if (st == null || st.trim().isEmpty()) return null;
        String ticket = st.trim();
        Map<String, String> jar =
                session != null ? session.cookies : new ConcurrentHashMap<String, String>();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Referer", endpoints.quarkPanBase + "/");
        try {
            httpGet(
                    endpoints.quarkPanBase + "/account/info?st=" + urlEncode(ticket) + "&lw=scan",
                    headers,
                    15_000,
                    jar,
                    session);
        } catch (IOException e) {
            if (session != null && session.aborted.get()) throw e;
        }
        String mobileTicket = "";
        for (String client : new String[] {"h5", "pc"}) {
            try {
                Map<String, String> mHeaders = new LinkedHashMap<>(headers);
                String ck = formatCookieMap(jar);
                if (!ck.isEmpty()) mHeaders.put("Cookie", ck);
                HttpResult mRes =
                        httpGet(
                                endpoints.quarkPanBase
                                        + "/account/mobileinfo?pr=ucpro&fr="
                                        + client
                                        + "&st="
                                        + urlEncode(ticket),
                                mHeaders,
                                8_000,
                                jar,
                                session);
                JSONObject mJson = parseJsonSafe(mRes.body);
                JSONObject mData = mJson != null ? mJson.optJSONObject("data") : null;
                if (mData != null) {
                    String pus = mData.optString("__pus", "").trim();
                    if (!pus.isEmpty()) jar.put("__pus", pus);
                    String tk = mData.optString("serviceTicket", "").trim();
                    if (mobileTicket.isEmpty() && TvFtyQuarkSession.validQuarkServiceTicket(tk)) {
                        mobileTicket = tk;
                    }
                }
                if (!mobileTicket.isEmpty() && hasCookie(jar, "__pus")) break;
            } catch (IOException e) {
                if (session != null && session.aborted.get()) throw e;
            }
        }
        String cookieHeader = formatCookieMap(jar);
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) {
            String[] fallbackUrls = {
                endpoints.quarkPanBase + "/account/info?fr=pc&platform=pc&st=" + urlEncode(ticket),
                endpoints.quarkDriveBase
                        + "/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true&st="
                        + urlEncode(ticket)
            };
            for (String fUrl : fallbackUrls) {
                try {
                    httpGet(fUrl, headers, 10_000, jar, session);
                    cookieHeader = formatCookieMap(jar);
                    if (hasUsableQuarkOrUcCookie(cookieHeader)) break;
                } catch (IOException e) {
                    if (session != null && session.aborted.get()) throw e;
                }
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) {
            return null;
        }
        try {
            Map<String, String> memberHeaders = new LinkedHashMap<>();
            memberHeaders.put("User-Agent", DESKTOP_UA);
            memberHeaders.put("Referer", endpoints.quarkPanBase + "/");
            memberHeaders.put("Cookie", cookieHeader);
            httpGet(
                    endpoints.quarkDriveBase
                            + "/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
                    memberHeaders,
                    10_000,
                    jar,
                    session);
            String warmed = formatCookieMap(jar);
            if (hasUsableQuarkOrUcCookie(warmed)) cookieHeader = warmed;
        } catch (IOException ignored) {
        }
        if (mobileTicket.isEmpty() && TvFtyQuarkSession.validQuarkServiceTicket(ticket)) {
            mobileTicket = ticket;
        }
        return new String[] {cookieHeader, mobileTicket};
    }

    // ---- UC Web (扫码①) ----

    private QrSession startUc() throws IOException {
        long now = System.currentTimeMillis();
        String url =
                endpoints.ucOpenBase
                        + "/cas/ajax/getTokenForQrcodeLogin?client_id=381&v=1.2&request_id="
                        + now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Origin", endpoints.ucDriveBase);
        headers.put("Referer", endpoints.ucDriveBase + "/");
        HttpResult res = httpGet(url, headers, 12_000, null, null);
        JSONObject json = parseJson(res.body);
        if (json.optInt("status", -1) != 2000000) {
            throw new IOException("获取 UC 网盘二维码失败（status=" + json.optInt("status", -1) + "）");
        }
        JSONObject data = json.optJSONObject("data");
        JSONObject members = data != null ? data.optJSONObject("members") : null;
        String token = members != null ? members.optString("token", "").trim() : "";
        if (token.isEmpty()) throw new IOException("UC 二维码 token 为空");
        String qrUrl =
                endpoints.ucSuBase
                        + "/1_n0ZCv?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token="
                        + urlEncode(token)
                        + "&client_id=381&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix";
        return new QrSession("uc", qrUrl, token, "");
    }

    private PollResult pollUc(QrSession session) throws IOException {
        String st = session.cachedTicket.get();
        if (st == null || st.isEmpty()) {
            long now = System.currentTimeMillis();
            String url =
                    endpoints.ucOpenBase
                            + "/cas/ajax/getServiceTicketByQrcodeToken?client_id=381&v=1.2&token="
                            + urlEncode(session.token)
                            + "&request_id="
                            + now;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", DESKTOP_UA);
            headers.put("Origin", endpoints.ucDriveBase);
            headers.put("Referer", endpoints.ucDriveBase + "/");
            HttpResult res = httpGet(url, headers, 12_000, null, session);
            JSONObject json = parseJson(res.body);
            int status = json.optInt("status", -1);
            if (status == 50004001) {
                return new PollResult(PollState.WAITING, "", "", "UC App 扫码① · 网页分享凭据");
            }
            if (status == 50004002) {
                return new PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新");
            }
            if (status != 2000000) {
                return new PollResult(PollState.WAITING, "", "", "等待 UC App 确认…");
            }
            JSONObject data = json.optJSONObject("data");
            JSONObject members = data != null ? data.optJSONObject("members") : null;
            st = members != null ? members.optString("service_ticket", "").trim() : "";
            if (st.isEmpty()) {
                return new PollResult(PollState.WAITING, "", "", "等待 UC App 确认…");
            }
            session.cachedTicket.set(st);
        }
        String cookie = exchangeUcServiceTicket(st, session);
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            return new PollResult(PollState.ERROR, "", "", "UC 登录未返回有效 Cookie，请刷新重试");
        }
        return new PollResult(PollState.CONFIRMED, cookie, "", "UC 网盘登录成功");
    }

    static String exchangeUcServiceTicket(String st) {
        try {
            return new TvNetdiskDirectQr().exchangeUcServiceTicket(st, null);
        } catch (IOException ignored) {
            return "";
        }
    }

    String exchangeUcServiceTicket(String st, QrSession session) throws IOException {
        if (st == null || st.trim().isEmpty()) return "";
        String ticket = st.trim();
        Map<String, String> jar =
                session != null ? session.cookies : new ConcurrentHashMap<String, String>();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Referer", endpoints.ucDriveBase + "/");
        HttpResult res =
                httpGet(
                        endpoints.ucDriveBase
                                + "/account/mobileinfo?pr=UCBrowser&fr=h5&st="
                                + urlEncode(ticket),
                        headers,
                        15_000,
                        jar,
                        session);
        JSONObject json = parseJsonSafe(res.body);
        JSONObject data = json != null ? json.optJSONObject("data") : null;
        String pus = data != null ? data.optString("__pus", "").trim() : "";
        if (!pus.isEmpty()) jar.put("__pus", pus);
        String cookie = formatCookieMap(jar);
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            try {
                httpGet(
                        endpoints.ucDriveBase
                                + "/account/info?st="
                                + urlEncode(ticket)
                                + "&lw=scan",
                        headers,
                        10_000,
                        jar,
                        session);
                cookie = formatCookieMap(jar);
            } catch (IOException ignored) {
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            return "";
        }
        if (endpoints.warmUcPcCookie) {
            try {
                String warmed = refreshedUcCookie(cookie);
                if (hasUsableQuarkOrUcCookie(warmed)) {
                    cookie = warmed;
                }
            } catch (Throwable ignored) {
            }
        }
        return cookie;
    }

    // ---- Baidu ----

    private QrSession startBaidu() throws IOException {
        long now = System.currentTimeMillis();
        String gid = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        String cb = "tangram_guid_" + now;
        String url =
                endpoints.baiduPassportBase
                        + "/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid="
                        + urlEncode(gid)
                        + "&callback="
                        + cb
                        + "&apiver=v3&tt="
                        + now
                        + "&tpl=netdisk&logPage=traceId:pc_loginv5_"
                        + now
                        + ",logPage:loginv5&_="
                        + now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Referer", endpoints.baiduPanBase + "/");
        QrSession temp = new QrSession("baidu", "", "", gid);
        HttpResult res = httpGet(url, headers, 12_000, temp.cookies, null);
        JSONObject json = parseJsonpOrJson(res.body);
        String sign = json.optString("sign", "").trim();
        if (sign.isEmpty()) throw new IOException("获取百度网盘二维码失败");
        long serverSec = json.optLong("time", now / 1000L);
        String qrUrl =
                endpoints.baiduWappassBase
                        + "/wp/?qrlogin&t="
                        + serverSec
                        + "&error=0&sign="
                        + urlEncode(sign)
                        + "&cmd=login&lp=pc&adapter=3&qrloginfrom=pc";
        QrSession ready = new QrSession("baidu", qrUrl, sign, gid);
        ready.cookies.putAll(temp.cookies);
        return ready;
    }

    private PollResult pollBaidu(QrSession session) throws IOException {
        String ticket = session.cachedTicket.get();
        if (ticket == null || ticket.isEmpty()) {
            long now = System.currentTimeMillis();
            String cb = "tangram_guid_" + now;
            String url =
                    endpoints.baiduPassportBase
                            + "/channel/unicast?channel_id="
                            + urlEncode(session.token)
                            + "&gid="
                            + urlEncode(session.extra)
                            + "&tpl=netdisk&_sdkFrom=1&callback="
                            + cb
                            + "&apiver=v3&tt="
                            + now
                            + "&_="
                            + now;
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("User-Agent", DESKTOP_UA);
            headers.put("Referer", endpoints.baiduPanBase + "/");
            if (!session.cookies.isEmpty()) {
                headers.put("Cookie", formatCookieMap(session.cookies));
            }
            HttpResult res = httpGet(url, headers, 38_000, session.cookies, session);
            JSONObject json = parseJsonpOrJson(res.body);
            int errno = json.optInt("errno", -1);
            if (errno == 1) {
                return new PollResult(PollState.WAITING, "", "", "百度网盘 App 扫码 · 支持全源同步");
            }
            if (errno != 0) {
                return new PollResult(PollState.WAITING, "", "", "等待百度网盘确认…");
            }
            String channelVRaw = json.optString("channel_v", "").trim();
            JSONObject channelV =
                    channelVRaw.startsWith("{")
                            ? parseJsonSafe(channelVRaw)
                            : json.optJSONObject("channel_v");
            if (channelV == null) {
                return new PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…");
            }
            int st = channelV.optInt("status", -1);
            if (st == 1) {
                return new PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录");
            }
            if (st == 2) {
                return new PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新");
            }
            if (st != 0) {
                return new PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…");
            }
            ticket = channelV.optString("v", "").trim();
            if (ticket.isEmpty()) {
                return new PollResult(PollState.WAITING, "", "", "等待确认…");
            }
            session.cachedTicket.set(ticket);
        }

        long now = System.currentTimeMillis();
        String exchangeUrl =
                endpoints.baiduPassportBase
                        + "/v3/login/main/qrbdusslogin?v="
                        + now
                        + "&bduss="
                        + urlEncode(ticket)
                        + "&u="
                        + urlEncode(endpoints.baiduPanBase + "/disk/home")
                        + "&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3&tt="
                        + now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Referer", endpoints.baiduPanBase + "/");
        if (!session.cookies.isEmpty()) {
            headers.put("Cookie", formatCookieMap(session.cookies));
        }
        HttpResult exRes = httpGet(exchangeUrl, headers, 15_000, session.cookies, session);
        JSONObject exJson = parseJsonpOrJson(exRes.body);
        JSONObject data = exJson.optJSONObject("data");
        JSONObject sess = data != null ? data.optJSONObject("session") : null;
        if (sess != null) {
            putIfNonEmpty(session.cookies, "BDUSS", sess.optString("bduss", ""));
            putIfNonEmpty(session.cookies, "STOKEN", sess.optString("stoken", ""));
            putIfNonEmpty(session.cookies, "PTOKEN", sess.optString("ptoken", ""));
        }
        try {
            Map<String, String> panHeaders = new LinkedHashMap<>();
            panHeaders.put("User-Agent", DESKTOP_UA);
            panHeaders.put("Referer", endpoints.baiduPanBase + "/");
            panHeaders.put("Cookie", formatCookieMap(session.cookies));
            httpGet(
                    endpoints.baiduPanBase + "/disk/home",
                    panHeaders,
                    10_000,
                    session.cookies,
                    session);
        } catch (IOException ignored) {
        }
        String finalBduss = cookieIgnoreCase(session.cookies, "BDUSS");
        if (finalBduss.isEmpty() || finalBduss.equals(ticket)) {
            return new PollResult(PollState.ERROR, "", "", "百度凭据交换失败，请刷新重试");
        }
        String finalCookie = formatCookieMap(session.cookies);
        return new PollResult(PollState.CONFIRMED, finalCookie, "", "百度网盘登录成功");
    }

    // ---- Ali (Alipan) ----

    private QrSession startAli() throws IOException {
        long now = System.currentTimeMillis();
        String url =
                endpoints.aliPassportBase
                        + "/newlogin/qrcode/generate.do?appName=aliyun_drive&fromSite=52&appEntrance=web&_csrf_token=&isMobile=false&lang=zh_CN&returnUrl=&hsbegin="
                        + now;
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        HttpResult res = httpGet(url, headers, 12_000, null, null);
        JSONObject json = parseJson(res.body);
        JSONObject content = json.optJSONObject("content");
        JSONObject data = content != null ? content.optJSONObject("data") : null;
        if (data == null) throw new IOException("获取阿里云盘二维码失败");
        String codeContent = data.optString("codeContent", "").trim();
        String ck = data.optString("ck", "").trim();
        String t = String.valueOf(data.opt("t"));
        if (codeContent.isEmpty() || ck.isEmpty()) throw new IOException("阿里云盘二维码数据不完整");
        return new QrSession("ali", codeContent, ck, t);
    }

    private PollResult pollAli(QrSession session) throws IOException {
        String url =
                endpoints.aliPassportBase
                        + "/newlogin/qrcode/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3";
        String form =
                "ck="
                        + urlEncode(session.token)
                        + "&t="
                        + urlEncode(session.extra)
                        + "&appName=aliyun_drive&appEntrance=web&fromSite=52&isMobile=false&lang=zh_CN";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        HttpResult res = httpPostForm(url, headers, form, 12_000, session);
        JSONObject json = parseJson(res.body);
        JSONObject content = json.optJSONObject("content");
        JSONObject data = content != null ? content.optJSONObject("data") : null;
        if (data == null) {
            return new PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步");
        }
        String status = data.optString("qrCodeStatus", "").trim().toUpperCase(Locale.ROOT);
        if ("NEW".equals(status) || status.isEmpty()) {
            return new PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步");
        }
        if ("SCANED".equals(status)) {
            return new PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录");
        }
        if ("EXPIRED".equals(status) || "CANCELED".equals(status)) {
            return new PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新");
        }
        if (!"CONFIRMED".equals(status)) {
            return new PollResult(PollState.WAITING, "", "", "等待手机端确认…");
        }
        String rt = parseAliRefreshTokenFromBizExt(data.optString("bizExt", "").trim());
        if (rt.isEmpty()) {
            return new PollResult(PollState.ERROR, "", "", "阿里云盘未返回有效 refreshToken");
        }
        return new PollResult(PollState.CONFIRMED, rt, "", "阿里云盘登录成功");
    }

    static String parseAliRefreshTokenFromBizExt(String base64) {
        if (base64 == null || base64.trim().isEmpty()) return "";
        byte[] raw = decodeBase64(base64.trim());
        if (raw.length == 0) return "";
        for (String csName : new String[] {"GBK", "UTF-8", "ISO-8859-1"}) {
            try {
                if (!Charset.isSupported(csName)) continue;
                JSONObject root = new JSONObject(new String(raw, Charset.forName(csName)));
                JSONObject pds = root.optJSONObject("pds_login_result");
                if (pds == null) pds = root;
                String rt = pds.optString("refreshToken", "").trim();
                if (rt.isEmpty()) rt = pds.optString("refresh_token", "").trim();
                if (!rt.isEmpty()) return rt;
            } catch (Exception ignored) {
            }
        }
        String ascii = new String(raw, StandardCharsets.ISO_8859_1);
        String rt = extractJsonStringField(ascii, "refreshToken");
        if (rt.isEmpty()) rt = extractJsonStringField(ascii, "refresh_token");
        return rt;
    }

    private static String extractJsonStringField(String text, String key) {
        String marker = "\"" + key + "\"";
        int idx = text.indexOf(marker);
        if (idx < 0) return "";
        int colon = text.indexOf(':', idx + marker.length());
        if (colon < 0) return "";
        int q1 = text.indexOf('"', colon + 1);
        if (q1 < 0) return "";
        int q2 = text.indexOf('"', q1 + 1);
        if (q2 <= q1) return "";
        return text.substring(q1 + 1, q2).trim();
    }

    // ---- HTTP & Cookie utilities ----

    private static HttpResult httpGet(
            String urlStr,
            Map<String, String> headers,
            int timeoutMs,
            Map<String, String> cookieJar,
            QrSession session)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        if (session != null) session.activeConn.set(conn);
        try {
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(Math.min(12_000, timeoutMs));
            conn.setReadTimeout(timeoutMs);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = conn.getResponseCode();
            collectSetCookies(conn, cookieJar);
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream != null ? readUtf8(stream, 2 * 1024 * 1024) : "";
            return new HttpResult(code, body);
        } finally {
            if (session != null) session.activeConn.compareAndSet(conn, null);
            conn.disconnect();
        }
    }

    private static HttpResult httpPostForm(
            String urlStr,
            Map<String, String> headers,
            String formBody,
            int timeoutMs,
            QrSession session)
            throws IOException {
        HttpURLConnection conn = ProxyAddress.openHttpConnection(new URL(urlStr));
        if (session != null) session.activeConn.set(conn);
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    conn.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            byte[] payload = formBody.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(payload.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int code = conn.getResponseCode();
            InputStream stream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = stream != null ? readUtf8(stream, 2 * 1024 * 1024) : "";
            return new HttpResult(code, body);
        } finally {
            if (session != null) session.activeConn.compareAndSet(conn, null);
            conn.disconnect();
        }
    }

    private static void collectSetCookies(HttpURLConnection conn, Map<String, String> jar) {
        if (conn == null || jar == null) return;
        Map<String, List<String>> hdrs = conn.getHeaderFields();
        if (hdrs == null) return;
        for (Map.Entry<String, List<String>> e : hdrs.entrySet()) {
            if (e.getKey() != null
                    && "Set-Cookie".equalsIgnoreCase(e.getKey())
                    && e.getValue() != null) {
                for (String raw : e.getValue()) {
                    if (raw == null) continue;
                    int semi = raw.indexOf(';');
                    String pair = semi >= 0 ? raw.substring(0, semi).trim() : raw.trim();
                    int eq = pair.indexOf('=');
                    if (eq > 0) {
                        String k = pair.substring(0, eq).trim();
                        String v = pair.substring(eq + 1).trim();
                        if (!k.isEmpty() && !v.isEmpty()) jar.put(k, v);
                    }
                }
            }
        }
    }

    private static boolean hasCookie(Map<String, String> jar, String key) {
        return !cookieIgnoreCase(jar, key).isEmpty();
    }

    private static String cookieIgnoreCase(Map<String, String> jar, String key) {
        if (jar == null || key == null) return "";
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (key.equalsIgnoreCase(e.getKey())
                    && e.getValue() != null
                    && !e.getValue().isEmpty()) {
                return e.getValue().trim();
            }
        }
        return "";
    }

    private static boolean hasUsableQuarkOrUcCookie(String cookie) {
        if (cookie == null || cookie.trim().length() < 12) return false;
        String lower = cookie.toLowerCase(Locale.ROOT);
        return lower.contains("__pus=") || lower.contains("__puus=");
    }

    private static String formatCookieMap(Map<String, String> jar) {
        if (jar == null || jar.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : jar.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue().isEmpty()) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static void putIfNonEmpty(Map<String, String> map, String key, String val) {
        if (val != null && !val.trim().isEmpty()) map.put(key, val.trim());
    }

    private static String readUtf8(InputStream in, int maxBytes) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = is.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) throw new IOException("响应体超出大小限制");
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static JSONObject parseJson(String body) throws IOException {
        try {
            return new JSONObject(body == null ? "" : body.trim());
        } catch (Exception e) {
            throw new IOException("响应不是有效 JSON");
        }
    }

    private static JSONObject parseJsonSafe(String body) {
        if (body == null || body.trim().isEmpty()) return null;
        try {
            return new JSONObject(body.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    static JSONObject parseJsonpOrJson(String body) throws IOException {
        if (body == null) throw new IOException("空响应");
        String t = body.trim();
        if (t.startsWith("{")) return parseJson(t);
        int open = t.indexOf('(');
        int close = t.lastIndexOf(')');
        if (open >= 0 && close > open) {
            return parseJson(t.substring(open + 1, close));
        }
        throw new IOException("无法解析 JSONP 响应");
    }

    private static String urlEncode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return s == null ? "" : s;
        }
    }

    static byte[] decodeBase64(String input) {
        String clean = RX_WHITESPACE.matcher(input).replaceAll("");
        int len = clean.length();
        if (len == 0) return new byte[0];
        ByteArrayOutputStream out = new ByteArrayOutputStream((len * 3) / 4);
        int buf = 0;
        int bits = 0;
        for (int i = 0; i < len; i++) {
            char c = clean.charAt(i);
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

    /** Refreshes a UC cookie header via official {@code pc-api.uc.cn/1/clouddrive/config}. */
    static String refreshedUcCookie(String grantedCookie) throws IOException {
        if (grantedCookie == null || grantedCookie.trim().isEmpty()) return "";
        Map<String, String> cookies = new LinkedHashMap<>();
        String[] parts = grantedCookie.trim().split(";");
        boolean hasPus = false;
        for (String part : parts) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String k = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (k.isEmpty()) continue;
            if ("__pus".equalsIgnoreCase(k) && !v.isEmpty()) hasPus = true;
            cookies.put(k, v);
        }
        if (hasPus) {
            java.util.Iterator<String> it = cookies.keySet().iterator();
            while (it.hasNext()) {
                if ("__puus".equalsIgnoreCase(it.next())) it.remove();
            }
        }
        String[] urls = {
            "https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc",
            "https://pc-api.uc.cn/1/clouddrive/member?pr=UCBrowser&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
        };
        for (int i = 0; i < urls.length; i++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(urls[i]).openConnection();
            try {
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", DESKTOP_UA);
                conn.setRequestProperty("Referer", "https://drive.uc.cn/");
                conn.setRequestProperty("Origin", "https://drive.uc.cn");
                StringBuilder hdr = new StringBuilder();
                for (Map.Entry<String, String> e : cookies.entrySet()) {
                    if (hdr.length() > 0) hdr.append("; ");
                    hdr.append(e.getKey()).append('=').append(e.getValue());
                }
                if (hdr.length() > 0) conn.setRequestProperty("Cookie", hdr.toString());
                int code = conn.getResponseCode();
                Map<String, List<String>> respHeaders = conn.getHeaderFields();
                if (respHeaders != null) {
                    for (Map.Entry<String, List<String>> he : respHeaders.entrySet()) {
                        if (he.getKey() == null || !"Set-Cookie".equalsIgnoreCase(he.getKey())) continue;
                        if (he.getValue() == null) continue;
                        for (String sc : he.getValue()) {
                            if (sc == null) continue;
                            int semi = sc.indexOf(';');
                            String pair = semi >= 0 ? sc.substring(0, semi) : sc;
                            int eq = pair.indexOf('=');
                            if (eq <= 0) continue;
                            String ck = pair.substring(0, eq).trim();
                            String cv = pair.substring(eq + 1).trim();
                            if (!ck.isEmpty()) cookies.put(ck, cv);
                        }
                    }
                }
                if (i == 0 && code == 401) {
                    throw new IOException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步");
                }
            } finally {
                conn.disconnect();
            }
            boolean hasPuus = false;
            for (Map.Entry<String, String> e : cookies.entrySet()) {
                if ("__puus".equalsIgnoreCase(e.getKey()) && !e.getValue().isEmpty()) {
                    hasPuus = true;
                    break;
                }
            }
            if (hasPuus) break;
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (out.length() > 0) out.append("; ");
            out.append(e.getKey()).append('=').append(e.getValue());
        }
        return out.toString();
    }
}
