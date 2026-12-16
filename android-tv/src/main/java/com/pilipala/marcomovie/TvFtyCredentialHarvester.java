// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

/**
 * Extracts already-signed-in netdisk credentials from an FTY {@code *Guard} config center engine
 * (such as {@code csp_MyDriveGuard}) ONLY during an explicit user-confirmed cross-source sync.
 *
 * <p>FTY Guard spiders store credentials in spider-private encrypted files ({@code
 * files/mybd_cookie}), encrypted {@code SharedPreferences} ({@code spUtils}), and in-memory {@code
 * Cloud_*} singletons rather than plaintext {@code /sdcard/TV/*.txt}. Harvesting them on explicit
 * confirmation allows CatPaw, Wex, PG, Pan, JS, and other sources to reuse the user's existing
 * logins without forcing redundant QR scans. Never logs credential values or hashes.
 */
final class TvFtyCredentialHarvester {
    static final class HarvestResult {
        final Map<String, String> credentials = new LinkedHashMap<>();
        String quarkMobileTicket = "";
        String ucMobileTicket = "";
    }

    private static final int MAX_OBJECT_WALK = 64;

    private TvFtyCredentialHarvester() {}

    /** Invoked reflectively by {@link NetdiskCookieSync} only after explicit user confirmation. */
    static Map<String, String> harvestFromCenterEngine(Context ctx, SourceEngine engine) {
        HarvestResult res = harvestDetailed(ctx, engine);
        return res.credentials;
    }

    static HarvestResult harvestDetailed(Context ctx, SourceEngine engine) {
        HarvestResult out = new HarvestResult();
        if (ctx == null || engine == null) return out;
        Context app = ctx.getApplicationContext();
        if (app == null) app = ctx;

        SourceEngine unwrapped =
                engine instanceof QueuedSourceEngine
                        ? ((QueuedSourceEngine) engine).delegate
                        : engine;
        if (!(unwrapped instanceof CspEngine)) return out;
        CspEngine csp = (CspEngine) unwrapped;
        if (csp.spider == null) return out;

        Set<ClassLoader> loaders =
                CspEngine.collectPluginLoaders(csp.spider.getClass().getClassLoader(), csp.spider);
        Method dexDecrypt = findDexNativeDecrypt(loaders);

        // 1. Live Quark singleton (web cookie + mobile serviceTicket)
        try {
            String[] quarkPair =
                    TvFtyQuarkSession.readLiveAccount(app, csp.spider, csp.pluginArtifact, loaders);
            if (quarkPair != null && quarkPair.length >= 2) {
                String qWeb = sanitizeCookieCandidate("quark", quarkPair[0]);
                if (!qWeb.isEmpty()) {
                    out.credentials.put("quark", qWeb);
                }
                if (TvFtyQuarkSession.validQuarkServiceTicket(quarkPair[1])) {
                    out.quarkMobileTicket = quarkPair[1].trim();
                }
            }
        } catch (Throwable ignored) {
        }

        // 2. Encrypted FTY files in app filesDir (files/mybd_cookie, files/ali_info, etc.)
        try {
            harvestEncryptedFilesDir(app, dexDecrypt, out);
        } catch (Throwable ignored) {
        }

        // 3. Spider-private encrypted SharedPreferences (spUtils, ff_sp, and plugin pref XMLs)
        try {
            harvestEncryptedSpiderPrefs(app, dexDecrypt, out);
        } catch (Throwable ignored) {
        }

        // 4. Live Cloud_quark / Cloud_uc / Cloud_baidu / Cloud_ali singletons & Pan fields
        try {
            harvestLiveCloudSingletons(csp.spider, loaders, dexDecrypt, out.credentials);
        } catch (Throwable ignored) {
        }

        // 5. If FTY stored only a mobile serviceTicket (e.g., spUtils.quarkSt or spUtils.ucSt)
        // without persisting a web cookie, exchange it via official Quark/UC endpoints so
        // CatPaw, Wex, PG, Pan, and native playback all get full web cookies.
        exchangeHarvestedTicketsIfNeeded(out, new TvNetdiskDirectQr());

        // 6. FTY's spUtils.uc_ck often stores only __pus without __puus. Warm it via official UC
        // PC config/member endpoints so CatPaw/Wex/PG/Pan all receive a complete __pus + __puus
        // cookie.
        if (out.credentials.containsKey("uc")) {
            String warmedUc = warmUcCookieIfMissingPuus(out.credentials.get("uc"));
            if (!warmedUc.isEmpty()) {
                out.credentials.put("uc", warmedUc);
            }
        }

        if (!out.credentials.isEmpty()) {
            AppLog.i(
                    "NetdiskCookieSync",
                    "FTY center harvest recovered drives=" + out.credentials.keySet());
        }
        return out;
    }

    /**
     * Ensures a harvested or already-vaulted UC web cookie containing {@code __pus=} also carries
     * {@code __puus=} by calling {@link TvNetdiskDirectQr#refreshedUcCookie(String)}. Returns
     * the upgraded cookie (or empty string if unchanged/unavailable). Invoked reflectively by
     * {@link NetdiskCookieSync} on explicit user-confirmed sync.
     */
    static String warmUcCookieIfMissingPuus(String rawUc) {
        if (rawUc == null || rawUc.trim().isEmpty()) return "";
        String clean = rawUc.trim();
        String lower = clean.toLowerCase(Locale.ROOT);
        if (!lower.contains("__pus=") || lower.contains("__puus=")) {
            return clean;
        }
        try {
            String refreshed = TvNetdiskDirectQr.refreshedUcCookie(clean);
            String sanitized = sanitizeCookieCandidate("uc", refreshed);
            if (!sanitized.isEmpty() && sanitized.toLowerCase(Locale.ROOT).contains("__puus=")) {
                return sanitized;
            }
        } catch (Throwable ignored) {
        }
        return clean;
    }

    static void exchangeHarvestedTicketsIfNeeded(HarvestResult out, TvNetdiskDirectQr qr) {
        if (out == null || qr == null) return;
        if (!out.credentials.containsKey("quark")
                && TvFtyQuarkSession.validQuarkServiceTicket(out.quarkMobileTicket)) {
            try {
                String[] exchanged = qr.exchangeQuarkServiceTicket(out.quarkMobileTicket, null);
                if (exchanged != null && exchanged.length >= 2) {
                    String qWeb = sanitizeCookieCandidate("quark", exchanged[0]);
                    if (!qWeb.isEmpty()) {
                        out.credentials.put("quark", qWeb);
                        if (TvFtyQuarkSession.validQuarkServiceTicket(exchanged[1])) {
                            out.quarkMobileTicket = exchanged[1].trim();
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (!out.credentials.containsKey("uc")
                && TvFtyQuarkSession.validQuarkServiceTicket(out.ucMobileTicket)) {
            try {
                String ucWeb = qr.exchangeUcServiceTicket(out.ucMobileTicket, null);
                String cleanUc = sanitizeCookieCandidate("uc", ucWeb);
                if (!cleanUc.isEmpty()) {
                    out.credentials.put("uc", cleanUc);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static void persistHarvestedQuarkTicket(Context ctx, String webCookie, String mobileTicket) {
        if (ctx == null
                || webCookie == null
                || webCookie.trim().isEmpty()
                || !TvFtyQuarkSession.validQuarkServiceTicket(mobileTicket)) {
            return;
        }
        TvFtyQuarkSession.saveQuarkServiceTicket(ctx, webCookie.trim(), mobileTicket.trim());
    }

    private static Method findDexNativeDecrypt(Set<ClassLoader> loaders) {
        if (loaders == null) return null;
        for (ClassLoader cl : loaders) {
            if (cl == null || cl == TvFtyCredentialHarvester.class.getClassLoader()) continue;
            try {
                Class<?> codec = Class.forName("com.github.catvod.spider.DexNative", false, cl);
                if (codec.getClassLoader() != cl) continue;
                Method dec = codec.getMethod("decrypt", String.class);
                if (Modifier.isStatic(dec.getModifiers()) && dec.getReturnType() == String.class) {
                    return dec;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String tryDexDecrypt(Method dexDecrypt, String raw) {
        if (dexDecrypt == null || raw == null || raw.trim().isEmpty()) return "";
        try {
            Object res = dexDecrypt.invoke(null, raw.trim());
            return res instanceof String ? ((String) res).trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String readFtyBaiduFile(Context app, Method dexDecrypt) {
        if (app == null || app.getFilesDir() == null) return "";
        File file = new File(app.getFilesDir(), "mybd_cookie");
        if (!file.isFile() || file.length() <= 0 || file.length() > 65536) return "";
        String raw = readSmallFile(file, 65536).trim();
        if (raw.isEmpty()) return "";
        String fromRaw = parseBaiduJsonOrCookie(raw);
        if (!fromRaw.isEmpty()) return fromRaw;
        String dec = tryDexDecrypt(dexDecrypt, raw);
        if (!dec.isEmpty()) {
            return parseBaiduJsonOrCookie(dec);
        }
        return "";
    }

    static String parseBaiduJsonOrCookie(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if (s.startsWith("{") && s.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(s);
                JSONObject inner = obj.optJSONObject("user");
                if (inner != null) obj = inner;
                String cookie = obj.optString("cookie", "").trim();
                String cleanCookie = sanitizeCookieCandidate("baidu", cookie);
                if (!cleanCookie.isEmpty()) return cleanCookie;
                String bduss = firstNonEmpty(obj, "bduss", "BDUSS");
                String stoken = firstNonEmpty(obj, "stoken", "STOKEN");
                String ptoken = firstNonEmpty(obj, "ptoken", "PTOKEN");
                String baiduid = firstNonEmpty(obj, "baiduid", "BAIDUID");
                JSONObject cookiesObj = obj.optJSONObject("cookies");
                if (cookiesObj != null) {
                    if (bduss.isEmpty()) bduss = firstNonEmpty(cookiesObj, "BDUSS", "bduss");
                    if (stoken.isEmpty()) stoken = firstNonEmpty(cookiesObj, "STOKEN", "stoken");
                    if (ptoken.isEmpty()) ptoken = firstNonEmpty(cookiesObj, "PTOKEN", "ptoken");
                    if (baiduid.isEmpty())
                        baiduid = firstNonEmpty(cookiesObj, "BAIDUID", "baiduid");
                }
                if (bduss.isEmpty()) return "";
                StringBuilder sb = new StringBuilder();
                sb.append("BDUSS=").append(bduss);
                if (!stoken.isEmpty()) sb.append("; STOKEN=").append(stoken);
                if (!ptoken.isEmpty()) sb.append("; PTOKEN=").append(ptoken);
                if (!baiduid.isEmpty()) sb.append("; BAIDUID=").append(baiduid);
                return sanitizeCookieCandidate("baidu", sb.toString());
            } catch (Throwable ignored) {
                return "";
            }
        }
        return sanitizeCookieCandidate("baidu", s);
    }

    private static void harvestEncryptedFilesDir(
            Context app, Method dexDecrypt, HarvestResult out) {
        if (app == null || app.getFilesDir() == null) return;
        String baiduCookie = readFtyBaiduFile(app, dexDecrypt);
        if (!baiduCookie.isEmpty()) {
            out.credentials.put("baidu", baiduCookie);
        }
        File[] files = app.getFilesDir().listFiles();
        if (files == null || files.length == 0) return;
        List<File> candidates = new ArrayList<>();
        for (File f : files) {
            if (f == null) continue;
            if (f.isFile()) {
                candidates.add(f);
            } else if (f.isDirectory()) {
                String dn = f.getName().toLowerCase(Locale.ROOT);
                if (dn.equals("csp")
                        || dn.equals("catpaw")
                        || dn.equals("py-cache")
                        || dn.startsWith("python")
                        || dn.equals("js-host")
                        || dn.equals("tv")
                        || dn.equals("configs")
                        || dn.equals("crash_reports")
                        || dn.equals("thumbs")) {
                    continue;
                }
                File[] children = f.listFiles();
                if (children != null) {
                    for (File ch : children) {
                        if (ch != null && ch.isFile()) candidates.add(ch);
                    }
                }
            }
        }
        for (File f : candidates) {
            if (f == null || !f.isFile() || f.length() < 8 || f.length() > 65536) continue;
            String name = f.getName();
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".jar")
                    || lower.endsWith(".dex")
                    || lower.endsWith(".so")
                    || lower.endsWith(".apk")
                    || lower.endsWith(".png")
                    || lower.endsWith(".jpg")
                    || lower.endsWith(".webp")
                    || lower.endsWith(".db")
                    || lower.endsWith(".db-journal")
                    || lower.endsWith(".tmp")
                    || lower.startsWith("csp-")
                    || lower.startsWith("crash")
                    || lower.startsWith("history")
                    || lower.startsWith("config")
                    || lower.equals("ready.json")) {
                continue;
            }
            String raw = readSmallFile(f, 65536).trim();
            if (raw.isEmpty()) continue;
            String driveHint = detectPrefDrive(name);
            if (driveHint != null && !out.credentials.containsKey(driveHint)) {
                String val = extractCredentialCandidate(driveHint, raw, dexDecrypt);
                if (!val.isEmpty()) {
                    out.credentials.put(driveHint, val);
                    if ("quark".equals(driveHint) && out.quarkMobileTicket.isEmpty()) {
                        out.quarkMobileTicket = extractQuarkTicketCandidate(raw, dexDecrypt);
                    }
                    continue;
                }
            }
            // Content-based detection after DexNative decryption for opaque FTY filenames
            String dec = tryDexDecrypt(dexDecrypt, raw);
            String[] variants = dec.isEmpty() ? new String[] {raw} : new String[] {dec, raw};
            for (String v : variants) {
                if (v == null || v.trim().isEmpty()) continue;
                String inferred = inferDriveFromContent(name, v);
                if (inferred != null && !out.credentials.containsKey(inferred)) {
                    String norm = normalizeExtractedValue(inferred, v);
                    if (!norm.isEmpty()) {
                        out.credentials.put(inferred, norm);
                        if ("quark".equals(inferred) && out.quarkMobileTicket.isEmpty()) {
                            out.quarkMobileTicket = extractQuarkTicketFromPlain(v);
                        }
                        break;
                    }
                }
            }
        }
    }

    private static void harvestEncryptedSpiderPrefs(
            Context app, Method dexDecrypt, HarvestResult out) {
        Set<String> prefNames = new LinkedHashSet<>();
        prefNames.add("spUtils");
        prefNames.add("ff_sp");
        prefNames.add("mydrive_usestate");
        prefNames.addAll(NetdiskCookieSync.observedPluginPrefNames());
        try {
            File dataDir = app.getFilesDir() != null ? app.getFilesDir().getParentFile() : null;
            File spDir = dataDir != null ? new File(dataDir, "shared_prefs") : null;
            File[] xmls = spDir != null && spDir.isDirectory() ? spDir.listFiles() : null;
            if (xmls != null) {
                for (File xf : xmls) {
                    if (xf == null || !xf.isFile() || !xf.getName().endsWith(".xml")) continue;
                    String pname = xf.getName().substring(0, xf.getName().length() - 4);
                    if (isAppOwnedNonPluginPref(pname)) continue;
                    prefNames.add(pname);
                }
            }
        } catch (Throwable ignored) {
        }
        for (String prefName : prefNames) {
            if (prefName == null || prefName.trim().isEmpty()) continue;
            try {
                SharedPreferences sp = app.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp != null ? sp.getAll() : null;
                if (all == null || all.isEmpty()) continue;
                for (Map.Entry<String, ?> kv : all.entrySet()) {
                    if (!(kv.getValue() instanceof String)) continue;
                    String key = kv.getKey();
                    String raw = ((String) kv.getValue()).trim();
                    if (key == null || raw.length() < 8) continue;
                    String combinedHint = prefName + "." + key;
                    if (isQuarkTicketKey(key)) {
                        if (!out.credentials.containsKey("quark")) {
                            String directCk = extractCredentialCandidate("quark", raw, dexDecrypt);
                            if (!directCk.isEmpty()) {
                                out.credentials.put("quark", directCk);
                            }
                        }
                        if (out.quarkMobileTicket.isEmpty()) {
                            String tk = extractQuarkTicketCandidate(raw, dexDecrypt);
                            if (!tk.isEmpty()) out.quarkMobileTicket = tk;
                        }
                        continue;
                    }
                    if (isUcTicketKey(key)) {
                        if (!out.credentials.containsKey("uc")) {
                            String directUc = extractCredentialCandidate("uc", raw, dexDecrypt);
                            if (!directUc.isEmpty()) {
                                out.credentials.put("uc", directUc);
                            } else if (out.ucMobileTicket.isEmpty()) {
                                String tk = extractQuarkTicketCandidate(raw, dexDecrypt);
                                if (!tk.isEmpty()) out.ucMobileTicket = tk;
                            }
                        }
                        continue;
                    }
                    String drive = detectPrefDrive(key);
                    if (drive == null) drive = detectPrefDrive(prefName);
                    if (drive != null && !out.credentials.containsKey(drive)) {
                        String extracted = extractCredentialCandidate(drive, raw, dexDecrypt);
                        if (!extracted.isEmpty()) {
                            out.credentials.put(drive, extracted);
                            if ("quark".equals(drive) && out.quarkMobileTicket.isEmpty()) {
                                out.quarkMobileTicket =
                                        extractQuarkTicketCandidate(raw, dexDecrypt);
                            }
                            continue;
                        }
                    }
                    // Fallback: decrypt and infer drive from content (handles ali/quark
                    // non-standard key names)
                    String dec = tryDexDecrypt(dexDecrypt, raw);
                    String[] variants =
                            dec.isEmpty() ? new String[] {raw} : new String[] {dec, raw};
                    for (String v : variants) {
                        String inferred = inferDriveFromContent(combinedHint, v);
                        if (inferred != null && !out.credentials.containsKey(inferred)) {
                            String norm = normalizeExtractedValue(inferred, v);
                            if (!norm.isEmpty()) {
                                out.credentials.put(inferred, norm);
                                if ("quark".equals(inferred) && out.quarkMobileTicket.isEmpty()) {
                                    out.quarkMobileTicket = extractQuarkTicketFromPlain(v);
                                }
                                break;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isAppOwnedNonPluginPref(String name) {
        if (name == null || name.isEmpty()) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        return (lower.contains("marcomovie") && !lower.endsWith("_preferences"))
                || lower.contains("marco_netdisk_vault")
                || lower.contains("marco_remote")
                || lower.contains("marco_onboarding")
                || lower.contains("tv_nav_custom")
                || lower.contains("series_scrape")
                || lower.contains("marco_player_hud")
                || lower.equals("newwexfnw_preferences")
                || lower.equals("aiwex")
                || lower.equals("aiwex_preferences")
                || lower.equals("updates")
                || lower.equals("load_time")
                || lower.equals("sp_maiduidui")
                || lower.equals("movie")
                || lower.equals("movie-private")
                || lower.equals("emby.accounts")
                || lower.equals("alist_mounts")
                || lower.startsWith("js-source-")
                || lower.startsWith("wvjs-source-")
                || lower.startsWith("webview")
                || lower.startsWith("chromium")
                || lower.startsWith("com.google.");
    }

    static boolean isQuarkTicketKey(String rawKey) {
        if (rawKey == null) return false;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        return (k.contains("quark") || k.contains("qk") || k.contains("kf"))
                && (k.contains("ticket")
                        || k.contains("mobile")
                        || k.endsWith("_st")
                        || k.endsWith("st")
                        || k.equals("st"));
    }

    static boolean isUcTicketKey(String rawKey) {
        if (rawKey == null) return false;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        return k.equals("ucst")
                || k.equals("uc_st")
                || k.equals("ucticket")
                || k.equals("uc_ticket");
    }

    private static String extractQuarkTicketCandidate(String raw, Method dexDecrypt) {
        String plain = extractQuarkTicketFromPlain(raw);
        if (!plain.isEmpty()) return plain;
        String dec = tryDexDecrypt(dexDecrypt, raw);
        return dec.isEmpty() ? "" : extractQuarkTicketFromPlain(dec);
    }

    private static String extractQuarkTicketFromPlain(String text) {
        if (text == null) return "";
        String s = text.trim();
        if (s.startsWith("{") && s.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(s);
                String tk =
                        firstNonEmpty(
                                obj, "serviceTicket", "service_ticket", "ticket", "mobile", "st");
                if (TvFtyQuarkSession.validQuarkServiceTicket(tk)) return tk;
            } catch (Throwable ignored) {
            }
            return "";
        }
        return TvFtyQuarkSession.validQuarkServiceTicket(s) ? s : "";
    }

    private static String inferDriveFromContent(String keyOrNameHint, String content) {
        if (content == null) return null;
        String s = content.trim();
        if (s.length() < 12) return null;
        String lower = s.toLowerCase(Locale.ROOT);
        String hint = keyOrNameHint == null ? "" : keyOrNameHint.toLowerCase(Locale.ROOT);
        if (lower.contains("bduss=") || (s.startsWith("{") && lower.contains("\"bduss\""))) {
            return "baidu";
        }
        if (lower.contains("__pus=") || lower.contains("__puus=")) {
            if (hint.contains("uc") || hint.contains("优汐")) return "uc";
            if (hint.contains("quark")
                    || hint.contains("qk")
                    || hint.contains("kf")
                    || hint.contains("夸")) {
                return "quark";
            }
            return "quark";
        }
        if (s.startsWith("{")
                && (lower.contains("\"pds_login_result\"")
                        || lower.contains("\"refresh_token\"")
                        || lower.contains("\"refreshtoken\""))) {
            if (hint.contains("uc_tv")
                    || hint.contains("uctv")
                    || lower.contains("\"device_id\"")) {
                return "uc_tv";
            }
            return "ali";
        }
        if (hint.contains("ali")
                || hint.contains("alipan")
                || hint.contains("阿狸")
                || hint.contains("阿里")) {
            if (isStrictAliRefreshToken(s)) return "ali";
        }
        return null;
    }

    static String detectPrefDrive(String rawKey) {
        if (rawKey == null) return null;
        String k = rawKey.trim().toLowerCase(Locale.ROOT);
        if (k.isEmpty()) return null;
        if (k.contains("url") || k.contains("proxy") || k.contains("danmu") || k.contains("site")) {
            return null;
        }
        if (k.contains("quark")
                || k.contains("kuake")
                || k.contains("kuafu")
                || k.startsWith("qk_")
                || k.equals("qk")
                || k.contains("qkck")
                || k.startsWith("kf_")
                || k.contains("夸克")
                || k.contains("夸父")) {
            if (isQuarkTicketKey(k)) {
                return null;
            }
            return "quark";
        }
        if (isUcTicketKey(k)) {
            return null;
        }
        if (k.contains("uc_tv")
                || k.contains("uctv")
                || k.contains("uc_token")
                || k.contains("uctoken")) {
            return "uc_tv";
        }
        if (k.equals("uc")
                || k.startsWith("uc_")
                || k.contains("ucck")
                || k.contains("uc_ck")
                || k.contains("uccookie")
                || k.contains("ucpan")
                || k.contains("优汐")) {
            return "uc";
        }
        if (k.contains("baidu")
                || k.contains("bd_ck")
                || k.contains("bdck")
                || k.contains("bd_cookie")
                || k.contains("bd_oauth")
                || k.contains("bduss")
                || k.contains("百度")
                || k.contains("嘟嘟")) {
            return "baidu";
        }
        if (k.contains("ali_info")
                || k.contains("ali_tk")
                || k.contains("alitk")
                || k.contains("ali_token")
                || k.contains("alitoken")
                || k.contains("alipan")
                || k.contains("aliyun")
                || k.startsWith("ali_")
                || k.equals("ali")
                || k.contains("refresh_token")
                || k.contains("阿里")
                || k.contains("阿狸")) {
            return "ali";
        }
        if (k.contains("115") && (k.contains("ck") || k.contains("cookie") || k.contains("pan"))) {
            return "115";
        }
        return null;
    }

    static String extractCredentialCandidate(String drive, String raw, Method dexDecrypt) {
        if (drive == null || raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        List<String> variants = new ArrayList<>(3);
        variants.add(trimmed);
        String dec = tryDexDecrypt(dexDecrypt, trimmed);
        if (!dec.isEmpty() && !dec.equals(trimmed)) {
            variants.add(dec);
        }
        for (String candidate : variants) {
            String normalized = normalizeExtractedValue(drive, candidate);
            if (!normalized.isEmpty()) return normalized;
        }
        return "";
    }

    static String normalizeExtractedValue(String drive, String candidate) {
        if (drive == null || candidate == null) return "";
        String s = candidate.trim();
        if (s.length() < 8) return "";
        if ("baidu".equals(drive)) {
            return parseBaiduJsonOrCookie(s);
        }
        if ("quark".equals(drive) || "uc".equals(drive)) {
            if (s.startsWith("{") && s.endsWith("}")) {
                try {
                    JSONObject obj = new JSONObject(s);
                    JSONObject inner = obj.optJSONObject("user");
                    if (inner != null) obj = inner;
                    String ck =
                            firstNonEmpty(
                                    obj,
                                    "cookie",
                                    "cookies",
                                    "ck",
                                    drive + "_cookie",
                                    "web",
                                    "webCookie");
                    String clean = sanitizeCookieCandidate(drive, ck);
                    if (!clean.isEmpty()) return clean;
                    String pus = firstNonEmpty(obj, "__pus", "pus");
                    String puus = firstNonEmpty(obj, "__puus", "puus");
                    if (!pus.isEmpty() || !puus.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        if (!pus.isEmpty()) sb.append("__pus=").append(pus);
                        if (!puus.isEmpty()) {
                            if (sb.length() > 0) sb.append("; ");
                            sb.append("__puus=").append(puus);
                        }
                        return sanitizeCookieCandidate(drive, sb.toString());
                    }
                    return "";
                } catch (Throwable ignored) {
                    return "";
                }
            }
            return sanitizeCookieCandidate(drive, s);
        }
        if ("ali".equals(drive)) {
            JSONObject obj = tryParseJsonOrBase64Json(s);
            if (obj != null) {
                String rt = extractAliRefreshTokenRecursive(obj, 0, true);
                if (!rt.isEmpty()) return rt;
                rt = extractAliRefreshTokenRecursive(obj, 0, false);
                if (!rt.isEmpty()) return rt;
                return "";
            }
            return isStrictAliRefreshToken(s) ? s : "";
        }
        if ("115".equals(drive)) {
            if (s.startsWith("{") && s.endsWith("}")) {
                try {
                    JSONObject obj = new JSONObject(s);
                    String ck = firstNonEmpty(obj, "cookie", "cookies", "115_cookie");
                    return sanitizeCookieCandidate("115", ck);
                } catch (Throwable ignored) {
                    return "";
                }
            }
            return sanitizeCookieCandidate("115", s);
        }
        return NetdiskCookieSync.isValidCredentialForDrive(drive, s) ? s : "";
    }

    static String sanitizeCookieCandidate(String drive, String raw) {
        if (drive == null || raw == null) return "";
        String s = raw.trim();
        if (s.length() < 12) return "";
        if (!NetdiskCookieSync.isValidCredentialForDrive(drive, s)) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if ("quark".equals(drive) || "uc".equals(drive)) {
            if (lower.contains("__pus=") || lower.contains("__puus=")) {
                return s;
            }
            return "";
        }
        if ("baidu".equals(drive)) {
            if (lower.contains("bduss=")) {
                return s;
            }
            return "";
        }
        if ("115".equals(drive)) {
            if (lower.contains("uid=") && lower.contains("cid=")) {
                return s;
            }
            return "";
        }
        return s;
    }

    private static JSONObject tryParseJsonOrBase64Json(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (s.startsWith("{") && s.endsWith("}")) {
            try {
                return new JSONObject(s);
            } catch (Throwable ignored) {
                return null;
            }
        }
        if (s.startsWith("eyJ") && s.indexOf('.') < 0 && s.length() >= 16) {
            try {
                byte[] decoded = TvNetdiskDirectQr.decodeBase64(s);
                if (decoded.length >= 2 && decoded[0] == '{') {
                    return new JSONObject(new String(decoded, StandardCharsets.UTF_8));
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String extractAliRefreshTokenRecursive(
            JSONObject obj, int depth, boolean preferExplicitRefresh) {
        if (obj == null || depth > 5) return "";
        String[] keys =
                preferExplicitRefresh
                        ? new String[] {
                            "refresh_token", "refreshToken", "ali_token", "aliToken", "refresh"
                        }
                        : new String[] {"token"};
        for (String want : keys) {
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (!want.equalsIgnoreCase(k)) continue;
                Object val = obj.opt(k);
                if (val instanceof String) {
                    String cand = ((String) val).trim();
                    if (preferExplicitRefresh
                            ? isKeyedAliRefreshToken(cand)
                            : isStrictAliRefreshToken(cand)) {
                        return cand;
                    }
                }
            }
        }
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object val = obj.opt(k);
            if (val instanceof JSONObject) {
                String nested =
                        extractAliRefreshTokenRecursive(
                                (JSONObject) val, depth + 1, preferExplicitRefresh);
                if (!nested.isEmpty()) return nested;
            } else if (val instanceof String) {
                String sv = ((String) val).trim();
                if (sv.startsWith("{") && sv.endsWith("}")) {
                    JSONObject parsed = tryParseJsonOrBase64Json(sv);
                    if (parsed != null) {
                        String nested =
                                extractAliRefreshTokenRecursive(
                                        parsed, depth + 1, preferExplicitRefresh);
                        if (!nested.isEmpty()) return nested;
                    }
                }
            }
        }
        return "";
    }

    static boolean isKeyedAliRefreshToken(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (isStrictAliRefreshToken(s)) return true;
        if (s.length() < 24 || s.length() > 1024) return false;
        if (!NetdiskCookieSync.isValidCredentialForDrive("ali", s)) return false;
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("bearer ")
                || s.indexOf(';') >= 0) {
            return false;
        }
        return s.matches("[A-Za-z0-9._+/=-]{24,1024}");
    }

    static boolean isStrictAliRefreshToken(String raw) {
        if (raw == null) return false;
        String s = raw.trim();
        if (s.length() < 32 || s.length() > 1024) return false;
        if (!NetdiskCookieSync.isValidCredentialForDrive("ali", s)) return false;
        // Standard Aliyun Drive refresh tokens are 32-char hex strings or 3-segment JWTs (eyJ...).
        if (s.matches("[0-9a-fA-F]{32,64}")) return true;
        if (s.startsWith("eyJ")
                && s.indexOf('.') > 10
                && s.lastIndexOf('.') > s.indexOf('.') + 10) {
            return true;
        }
        return false;
    }

    private static void harvestLiveCloudSingletons(
            Object spider, Set<ClassLoader> loaders, Method dexDecrypt, Map<String, String> out) {
        String[][] cloudClasses = {
            {"quark", "com.github.catvod.spider.Cloud_quark"},
            {"uc", "com.github.catvod.spider.Cloud_uc"},
            {"baidu", "com.github.catvod.spider.Cloud_baidu"},
            {"ali", "com.github.catvod.spider.Cloud_ali"},
            {"ali", "com.github.catvod.spider.Ali"},
            {"ali", "com.github.catvod.spider.AliYun"}
        };
        for (String[] entry : cloudClasses) {
            String drive = entry[0];
            if (out.containsKey(drive)) continue;
            for (ClassLoader cl : loaders) {
                if (cl == null || cl == TvFtyCredentialHarvester.class.getClassLoader()) continue;
                try {
                    Class<?> cls = Class.forName(entry[1], false, cl);
                    if (cls.getClassLoader() != cl) continue;
                    String found = inspectCloudClass(drive, cls, dexDecrypt);
                    if (!found.isEmpty()) {
                        out.put(drive, found);
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        // Also inspect Pan delegate fields on the spider itself if any drive is still missing
        try {
            Class<?> pan = TvFtyQuarkSession.findPanClass(spider);
            if (pan != null) {
                for (Field f : pan.getDeclaredFields()) {
                    String typeName = f.getType().getName().toLowerCase(Locale.ROOT);
                    String drive = null;
                    if (typeName.contains("quark")) drive = "quark";
                    else if (typeName.contains("cloud_uc") || typeName.endsWith(".uc"))
                        drive = "uc";
                    else if (typeName.contains("baidu")) drive = "baidu";
                    else if (typeName.contains("ali")) drive = "ali";
                    if (drive == null || out.containsKey(drive)) continue;
                    String found = inspectCloudClass(drive, f.getType(), dexDecrypt);
                    if (!found.isEmpty()) {
                        out.put(drive, found);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String inspectCloudClass(String drive, Class<?> cls, Method dexDecrypt) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        int[] budget = new int[] {MAX_OBJECT_WALK};
        String fromStatics = scanClassStatics(drive, cls, dexDecrypt, visited, budget);
        if (!fromStatics.isEmpty()) return fromStatics;
        // Look for static singleton factory methods (zero-arg returning same or merge.* type)
        for (Method m : cls.getDeclaredMethods()) {
            try {
                if (!Modifier.isStatic(m.getModifiers()) || m.getParameterTypes().length != 0) {
                    continue;
                }
                Class<?> ret = m.getReturnType();
                if (ret == void.class || ret.isPrimitive() || ret == String.class) continue;
                String retName = ret.getName();
                if (!retName.startsWith("com.github.catvod.spider.")) continue;
                m.setAccessible(true);
                Object inst = m.invoke(null);
                if (inst != null) {
                    String found = scanObject(drive, inst, dexDecrypt, visited, budget, 0);
                    if (!found.isEmpty()) return found;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static String scanClassStatics(
            String drive, Class<?> cls, Method dexDecrypt, Set<Object> visited, int[] budget) {
        if (cls == null || budget[0] <= 0) return "";
        for (Field f : cls.getDeclaredFields()) {
            if (budget[0] <= 0) return "";
            if (!Modifier.isStatic(f.getModifiers())) continue;
            try {
                f.setAccessible(true);
                Object val = f.get(null);
                if (val == null) continue;
                if (val instanceof String) {
                    String extracted = extractCredentialCandidate(drive, (String) val, dexDecrypt);
                    if (!extracted.isEmpty()) return extracted;
                } else if (val.getClass().getName().startsWith("com.github.catvod.spider.")) {
                    String nested = scanObject(drive, val, dexDecrypt, visited, budget, 1);
                    if (!nested.isEmpty()) return nested;
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    private static String scanObject(
            String drive,
            Object obj,
            Method dexDecrypt,
            Set<Object> visited,
            int[] budget,
            int depth) {
        if (obj == null || depth > 2 || budget[0] <= 0 || !visited.add(obj)) return "";
        budget[0]--;
        for (Class<?> c = obj.getClass();
                c != null
                        && c != Object.class
                        && c.getName().startsWith("com.github.catvod.spider.");
                c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (budget[0] <= 0) return "";
                try {
                    f.setAccessible(true);
                    Object val = Modifier.isStatic(f.getModifiers()) ? f.get(null) : f.get(obj);
                    if (val == null) continue;
                    if (val instanceof String) {
                        String extracted =
                                extractCredentialCandidate(drive, (String) val, dexDecrypt);
                        if (!extracted.isEmpty()) return extracted;
                    } else if (depth < 2
                            && val.getClass().getName().startsWith("com.github.catvod.spider.")) {
                        String nested =
                                scanObject(drive, val, dexDecrypt, visited, budget, depth + 1);
                        if (!nested.isEmpty()) return nested;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return "";
    }

    private static String firstNonEmpty(JSONObject obj, String... keys) {
        if (obj == null) return "";
        for (String k : keys) {
            String v = obj.optString(k, "").trim();
            if (!v.isEmpty() && !"null".equalsIgnoreCase(v)) return v;
        }
        return "";
    }

    private static String readSmallFile(File f, int maxBytes) {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n, total = 0;
            while ((n = fis.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) break;
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
