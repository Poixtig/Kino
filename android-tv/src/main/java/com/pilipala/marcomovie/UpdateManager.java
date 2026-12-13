// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import com.poixtig.kino.core.KinoUpdateAccelerator;

import android.content.*;
import android.content.pm.*;
import android.os.*;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Separate network queue; installs only an official same-signed newer APK after explicit user action. */
final class UpdateManager {
    private static final String MIRROR_LOG_TAG = "UpdateMirror";
    static final int CHECK_CONNECT_TIMEOUT_MS = 6000;
    static final int CHECK_READ_TIMEOUT_MS = 8000;
    static final long CHECK_TOTAL_DEADLINE_MS = 28000L;

    static final class Release extends UpdateRelease {
        Release(JSONObject o, String channel, boolean mobile) throws Exception {
            super(o, channel, mobile);
        }
    }

    private static UpdateManager instance;

    static synchronized UpdateManager get(Context c) {
        if (instance == null) instance = new UpdateManager(c.getApplicationContext());
        return instance;
    }

    final Context context;
    final SharedPreferences prefs;
    final java.util.concurrent.Executor worker =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("kino-updater", 1, 16);
    final Handler main = new Handler(Looper.getMainLooper());
    volatile Release available;
    volatile String message = "尚未检查更新";
    volatile boolean busy;
    volatile boolean lastCheckFailed;
    volatile int percent = -1;
    private volatile boolean cancel;
    private volatile HttpURLConnection activeConnection;
    private Runnable listener;
    private long noticedCode;

    boolean cancelled() {
        return cancel;
    }

    void resetCancellation() {
        cancel = false;
    }

    interface Connector {
        HttpURLConnection open(String address, long offset) throws Exception;
    }

    final Connector connector;

    private UpdateManager(Context c) {
        this(c, c.getSharedPreferences("updates", 0), UpdateManager::open);
    }

    UpdateManager(Context c, SharedPreferences preferences, Connector connection) {
        context = c;
        prefs = preferences;
        connector = connection;
        int code = installedCode(c), old = prefs.getInt("installed_code", code);
        if (code > old) {
            prefs.edit()
                    .putString("result", "已升级至 " + installedVersion(context) + "。" + bridgeNote())
                    .remove("download_sha")
                    .remove("pending_code")
                    .apply();
            apk().delete();
        } else if (prefs.contains("pending_code"))
            prefs.edit()
                    .putString("result", "上次安装未完成，当前版本仍可使用。可重新选择安装。")
                    .remove("pending_code")
                    .apply();
        prefs.edit().putInt("installed_code", code).apply();
        try {
            available =
                    new Release(
                            new JSONObject(prefs.getString("metadata", "")),
                            channel(),
                            mobileEdition());
        } catch (Exception ignored) {
        }
        if (available != null
                && (available.code <= code || available.minSdk > Build.VERSION.SDK_INT))
            available = null;
        message = prefs.getString("result", "尚未检查更新");
    }

    static int installedCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    private boolean mobileEdition() {
        return mobileEdition(context);
    }

    private static boolean mobileEdition(Context context) {
        try {
            android.content.pm.ApplicationInfo info =
                    context.getPackageManager()
                            .getApplicationInfo(
                                    context.getPackageName(), PackageManager.GET_META_DATA);
            return UpdatePolicy.mobileEdition(
                    info.metaData == null
                            ? null
                            : info.metaData.getString("com.pilipala.marcomovie.EDITION"));
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException("无法识别安装版本", e);
        }
    }

    String channel() {
        return prefs.getString("channel", "preview");
    }

    String mode() {
        return prefs.getString("mode", "notify");
    }

    static String installedVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "未知";
        }
    }

    String bridgeNote() {
        return "配置、收藏与观看记录保留在本机。";
    }

    synchronized void listen(Runnable callback) {
        listener = callback;
    }

    private void changed() {
        main.post(
                () -> {
                    Runnable callback;
                    synchronized (this) {
                        callback = listener;
                    }
                    if (callback != null) callback.run();
                });
    }

    File folder() {
        File f = new File(context.getCacheDir(), "updates");
        f.mkdirs();
        return f;
    }

    File apk() {
        return new File(folder(), "release.apk");
    }

    boolean ready() {
        Release r = available;
        return r != null
                && r.code > installedCode(context)
                && apk().isFile()
                && apk().length() == r.size
                && r.sha.equals(prefs.getString("download_sha", ""));
    }

    boolean consumeNotice() {
        Release r = available;
        if (r == null
                || r.code <= installedCode(context)
                || noticedCode == r.code
                || "off".equals(mode())) return false;
        noticedCode = r.code;
        return true;
    }

    void setMode(String value) {
        if (!Arrays.asList("notify", "download", "off").contains(value)) return;
        prefs.edit().putString("mode", value).apply();
        if ("off".equals(value)) cancel = true;
        changed();
    }

    void automatic() {
        if (!"off".equals(mode())
                && System.currentTimeMillis() - prefs.getLong("last_attempt", 0)
                        >= 6 * 60 * 60 * 1000L) check(false);
    }

    synchronized void check(boolean manual) {
        if (busy) return;
        busy = true;
        lastCheckFailed = false;
        cancel = false;
        message = "正在检查更新…";
        percent = -1;
        changed();
        final String channel = channel();
        prefs.edit().putLong("last_attempt", System.currentTimeMillis()).apply();
        AppLog.i(
                MIRROR_LOG_TAG,
                "开始检查更新 repo="
                        + UpdatePolicy.REPO
                        + " channel="
                        + channel
                        + " local="
                        + installedVersion(context)
                        + "("
                        + installedCode(context)
                        + ") manual="
                        + manual);
        final Runnable checkWatchdog =
                () -> {
                    if (busy && percent < 0) {
                        AppLog.w(MIRROR_LOG_TAG, "检查更新超过总时限，主动断开当前连接");
                        HttpURLConnection active = activeConnection;
                        if (active != null) workerCancel(active);
                    }
                };
        main.postDelayed(checkWatchdog, CHECK_TOTAL_DEADLINE_MS);
        worker.execute(
                () -> {
                    try {
                        JSONObject data = readRelease(channel);
                        Release r = new Release(data, channel, mobileEdition());
                        if (cancel) throw new InterruptedIOException();
                        lastCheckFailed = false;
                        if (!UpdatePolicy.newer(r.code, installedCode(context))) {
                            clearOffer();
                            message = "当前渠道暂无更高版本（本机 " + installedVersion(context) + "）";
                            AppLog.i(
                                    MIRROR_LOG_TAG,
                                    "当前已是最新 remote=" + r.version + "(" + r.code + ")");
                        } else if (r.minSdk > Build.VERSION.SDK_INT) {
                            clearOffer();
                            message = "发现新版，但其系统版本要求不适合本机，已停止下载";
                            AppLog.w(
                                    MIRROR_LOG_TAG,
                                    "新版不兼容本机 minSdk=" + r.minSdk + " sdk=" + Build.VERSION.SDK_INT);
                        } else {
                            available = r;
                            message = "发现新版 " + r.version;
                            prefs.edit().putString("metadata", data.toString()).apply();
                            AppLog.i(
                                    MIRROR_LOG_TAG,
                                    "发现新版 remote="
                                            + r.version
                                            + "("
                                            + r.code
                                            + ") size="
                                            + r.size
                                            + " mirrors="
                                            + r.downloads.length);
                            if ("download".equals(mode()) && !ready()) downloadFile(r);
                        }
                    } catch (InterruptedIOException e) {
                        lastCheckFailed = !cancel;
                        message =
                                cancel
                                        ? "已取消，当前版本不受影响"
                                        : ("检查更新超时（" + summarizeFailure(e) + "），请点击重试");
                        AppLog.w(MIRROR_LOG_TAG, "检查更新中断 cancel=" + cancel, e);
                    } catch (Throwable e) {
                        lastCheckFailed = true;
                        message = "检查更新失败（" + summarizeFailure(e) + "），请点击重试；现有版本仍可使用";
                        AppLog.w(MIRROR_LOG_TAG, "检查更新失败", e);
                    } finally {
                        main.removeCallbacks(checkWatchdog);
                        busy = false;
                        percent = -1;
                        changed();
                    }
                });
    }

    static String summarizeFailure(Throwable e) {
        if (e == null) return "所有镜像与 GitHub 线路均不可达";
        if (e instanceof java.net.SocketTimeoutException) return "连接或读取超时";
        if (e instanceof java.net.UnknownHostException) return "DNS 解析失败，请检查网络";
        if (e instanceof java.net.ConnectException) return "无法连接到更新服务器";
        if (e instanceof javax.net.ssl.SSLException) return "TLS/SSL 握手失败";
        if (e instanceof org.json.JSONException) return "更新元数据解析异常";
        String msg = e.getMessage();
        if (msg != null && !msg.trim().isEmpty()) {
            String clean = msg.trim();
            if (clean.length() > 48) clean = clean.substring(0, 48) + "…";
            return clean;
        }
        return e.getClass().getSimpleName();
    }

    synchronized void download() {
        if (busy || available == null) return;
        Release r = available;
        if (r.minSdk > Build.VERSION.SDK_INT || r.code <= installedCode(context)) return;
        busy = true;
        cancel = false;
        worker.execute(
                () -> {
                    try {
                        downloadFile(r);
                    } catch (InterruptedIOException e) {
                        message = cancel ? "下载已取消" : "下载超时，已保留进度，可再次下载继续";
                        AppLog.w(MIRROR_LOG_TAG, "下载中断 cancel=" + cancel, e);
                    } catch (Exception e) {
                        message = "下载或校验失败，未安装。请重试或从官方发布页下载";
                        AppLog.w(MIRROR_LOG_TAG, "所有线路下载失败", e);
                    } finally {
                        busy = false;
                        percent = -1;
                        changed();
                    }
                });
    }

    private void clearOffer() {
        available = null;
        prefs.edit().remove("metadata").remove("download_sha").apply();
        apk().delete();
    }

    void cancel() {
        cancel = true;
        HttpURLConnection active = activeConnection;
        if (active != null) workerCancel(active);
        message = "正在取消…";
        changed();
    }

    private void workerCancel(HttpURLConnection active) {
        com.poixtig.kino.core.KinoExecutors.executeCleanup(active::disconnect);
    }

    private void downloadFile(Release r) throws Exception {
        if (folder().getUsableSpace() < r.size + 16 * 1024 * 1024L) throw new IOException("space");
        File part = new File(folder(), "release.part");
        if (!r.sha.equals(prefs.getString("partial_sha", "")) || part.length() > r.size) {
            part.delete();
            prefs.edit().putString("partial_sha", r.sha).apply();
        }
        percent = (int) (part.length() * 100 / r.size);
        boolean verified = false;
        try {
            Exception failure = null;
            boolean valid = false;
            message = "正在并发测速优选最快镜像…";
            changed();
            String[] sources = KinoUpdateAccelerator.rankMirrorsBySpeed(r.downloads);
            for (int source = 0; source < sources.length && !valid; source++) {
                String label = UpdatePolicy.mirrorLabel(sources[source]);
                for (int attempt = 0; attempt < 2 && part.length() < r.size; attempt++) {
                    if (cancel) throw new InterruptedIOException();
                    long beforeLen = part.length();
                    long t0 = SystemClock.elapsedRealtime();
                    message = "正在通过 " + label + " 下载 " + r.version;
                    changed();
                    AppLog.i(
                            MIRROR_LOG_TAG,
                            "下载线路 ["
                                    + (source + 1)
                                    + "/"
                                    + sources.length
                                    + "] "
                                    + label
                                    + " 尝试#"
                                    + (attempt + 1)
                                    + " offset="
                                    + beforeLen
                                    + "/"
                                    + r.size);
                    try {
                        transfer(r, part, sources[source], label);
                        long elapsed = Math.max(1L, SystemClock.elapsedRealtime() - t0);
                        long delta = Math.max(0L, part.length() - beforeLen);
                        long kbps = (delta * 1000L / 1024L) / elapsed;
                        AppLog.i(
                                MIRROR_LOG_TAG,
                                "下载完成 "
                                        + label
                                        + " bytes="
                                        + delta
                                        + " 耗时="
                                        + elapsed
                                        + "ms 均速="
                                        + kbps
                                        + "KB/s");
                        failure = null;
                    } catch (IOException e) {
                        failure = e;
                        long elapsed = Math.max(1L, SystemClock.elapsedRealtime() - t0);
                        long delta = Math.max(0L, part.length() - beforeLen);
                        AppLog.w(
                                MIRROR_LOG_TAG,
                                "下载失败 "
                                        + label
                                        + " 尝试#"
                                        + (attempt + 1)
                                        + " 耗时="
                                        + elapsed
                                        + "ms 已增="
                                        + delta
                                        + "B -> 准备切换下一线路",
                                e);
                        if (cancel) throw new InterruptedIOException();
                        if (e.getMessage() != null && e.getMessage().contains("404")) break;
                        if (sources.length > 1 && attempt == 0 && part.length() == beforeLen) {
                            break;
                        }
                    }
                }
                if (part.length() == r.size) {
                    try {
                        verifyApk(context, part, r);
                        valid = true;
                        AppLog.i(MIRROR_LOG_TAG, "APK SHA-256 与签名校验通过 version=" + r.version);
                    } catch (Exception e) {
                        failure = e;
                        AppLog.w(MIRROR_LOG_TAG, "APK 校验失败，已丢弃文件准备重试其他镜像", e);
                        if (!part.delete()) throw new IOException("discard invalid APK", e);
                    }
                }
            }
            if (!valid) {
                if (failure != null) throw failure;
                throw new IOException("short download");
            }
            if (cancel) throw new InterruptedIOException();
            if (apk().exists() && !apk().delete()) throw new IOException("replace");
            if (!part.renameTo(apk())) throw new IOException("rename");
            prefs.edit().putString("download_sha", r.sha).remove("partial_sha").apply();
            message = "新版已下载并校验，选择“安装已下载版本”继续";
            verified = true;
        } finally {
            if (cancel) {
                part.delete();
                prefs.edit().remove("partial_sha").apply();
            }
            if (!verified && !cancel && part.exists()) message = "下载中断，已保留进度，可再次下载继续";
        }
    }

    private void transfer(Release r, File part, String address, String label) throws Exception {
        long offset = part.length();
        HttpURLConnection conn = connector.open(address, offset);
        activeConnection = conn;
        try {
            int code = conn.getResponseCode();
            long start =
                    UpdatePolicy.resumeOffset(
                            offset,
                            code,
                            conn.getHeaderField("Content-Range"),
                            r.size);
            AppLog.i(
                    MIRROR_LOG_TAG,
                    "连接成功 " + label + " HTTP=" + code + " start=" + start + "/" + r.size);
            long declared = conn.getContentLength();
            if (declared > 0 && declared != r.size - start) throw new IOException("size");
            try (InputStream in = new BufferedInputStream(conn.getInputStream(), 128 * 1024);
                    OutputStream out =
                            new BufferedOutputStream(
                                    new FileOutputStream(part, start > 0), 128 * 1024)) {
                byte[] bytes = new byte[128 * 1024];
                KinoUpdateAccelerator.SlowMirrorGuard speedGuard =
                        new KinoUpdateAccelerator.SlowMirrorGuard();
                long total = start;
                int n, last = -1;
                while ((n = in.read(bytes)) != -1) {
                    if (cancel) throw new InterruptedIOException();
                    total += n;
                    if (total > r.size) throw new IOException("limit");
                    out.write(bytes, 0, n);
                    if (speedGuard.recordBytes(n)) {
                        out.flush();
                        throw new IOException("slow mirror (" + speedGuard.lastMeasuredKbps + " KB/s)");
                    }
                    int now = (int) (total * 100 / r.size);
                    if (now != last) {
                        last = now;
                        percent = now;
                        if (speedGuard.lastMeasuredKbps > 0) {
                            String rateStr = speedGuard.lastMeasuredKbps >= 1024
                                    ? String.format(java.util.Locale.US, "%.1f MB/s", speedGuard.lastMeasuredKbps / 1024.0)
                                    : (speedGuard.lastMeasuredKbps + " KB/s");
                            message = "正在通过 " + label + " 下载 " + r.version + "（" + rateStr + "）";
                        }
                        changed();
                    }
                }
                out.flush();
                if (total != r.size) throw new IOException("short download");
            }
        } finally {
            activeConnection = null;
            conn.disconnect();
        }
    }

    static void verifyApk(Context c, File file, Release r) throws Exception {
        if (file.length() != r.size || !sha(file).equals(r.sha)) throw new IOException("digest");
        PackageManager pm = c.getPackageManager();
        int flags =
                Build.VERSION.SDK_INT >= 28
                        ? PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES
                        : PackageManager.GET_SIGNATURES;
        PackageInfo next =
                pm.getPackageArchiveInfo(
                        file.getAbsolutePath(), flags | PackageManager.GET_META_DATA);
        PackageInfo current = pm.getPackageInfo(c.getPackageName(), flags);
        if (next == null
                || !c.getPackageName().equals(next.packageName)
                || next.versionCode != r.code
                || next.versionCode <= current.versionCode
                || !r.version.equals(next.versionName)
                || next.applicationInfo == null
                || (Build.VERSION.SDK_INT >= 24
                        && (next.applicationInfo.minSdkVersion != r.minSdk
                                || next.applicationInfo.minSdkVersion > Build.VERSION.SDK_INT)))
            throw new IOException("package identity or compatibility");
        boolean nextMobile =
                UpdatePolicy.mobileEdition(
                        next.applicationInfo.metaData == null
                                ? null
                                : next.applicationInfo.metaData.getString(
                                        "com.pilipala.marcomovie.EDITION"));
        if (nextMobile != mobileEdition(c)) throw new IOException("安装包类型不匹配");
        Set<String> a = packageSignatures(current), b = packageSignatures(next);
        if (a.isEmpty() || !a.equals(b)) throw new IOException("signer");
    }

    @SuppressWarnings("deprecation")
    private static Set<String> packageSignatures(PackageInfo info) {
        if (info == null) return Collections.emptySet();
        if (Build.VERSION.SDK_INT >= 28 && info.signingInfo != null) {
            android.content.pm.Signature[] certs =
                    info.signingInfo.hasMultipleSigners()
                            ? info.signingInfo.getApkContentsSigners()
                            : info.signingInfo.getSigningCertificateHistory();
            Set<String> modern = signatures(certs);
            if (!modern.isEmpty()) return modern;
        }
        return signatures(info.signatures);
    }

    private static Set<String> signatures(android.content.pm.Signature[] signatures) {
        Set<String> result = new HashSet<>();
        if (signatures != null)
            for (android.content.pm.Signature s : signatures) result.add(s.toCharsString());
        return result;
    }

    static String sha(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] b = new byte[32768];
            int n;
            while ((n = in.read(b)) != -1) digest.update(b, 0, n);
        }
        StringBuilder out = new StringBuilder();
        for (byte b : digest.digest()) out.append(String.format(Locale.ROOT, "%02x", b & 255));
        return out.toString();
    }

    static HttpURLConnection open(String address) throws Exception {
        return open(address, 0);
    }

    private static HttpURLConnection open(String address, long offset) throws Exception {
        int readTimeoutMs = offset == 0 ? CHECK_READ_TIMEOUT_MS : 12000;
        for (int hops = 0; hops < 6; hops++) {
            if (!UpdatePolicy.transferUrl(address)) throw new IOException("untrusted host");
            HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(CHECK_CONNECT_TIMEOUT_MS);
            c.setReadTimeout(readTimeoutMs);
            if (offset > 0) c.setRequestProperty("Range", "bytes=" + offset + "-");
            c.setRequestProperty("User-Agent", "Kino-Updater/1.0");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setUseCaches(false);
            int status;
            try {
                status = c.getResponseCode();
            } catch (Exception e) {
                c.disconnect();
                throw e;
            }
            if (status == 200 || (offset > 0 && status == 206)) return c;
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String next = c.getHeaderField("Location");
                c.disconnect();
                if (next == null) throw new IOException("redirect");
                address = new URI(address).resolve(next).toString();
            } else {
                c.disconnect();
                throw new IOException("HTTP " + status);
            }
        }
        throw new IOException("redirect limit");
    }

    private JSONObject readRelease(String channel) throws Exception {
        Exception failure = null;
        String[] feeds = UpdatePolicy.feeds(channel, mobileEdition());
        long checkDeadline = SystemClock.elapsedRealtime() + CHECK_TOTAL_DEADLINE_MS;
        for (int i = 0; i < feeds.length; i++) {
            String address = feeds[i];
            if (cancel) throw new InterruptedIOException();
            if (i > 0 && SystemClock.elapsedRealtime() >= checkDeadline) {
                throw failure != null ? failure : new java.net.SocketTimeoutException("检查更新总耗时超时");
            }
            String label = UpdatePolicy.mirrorLabel(address);
            long t0 = SystemClock.elapsedRealtime();
            AppLog.i(
                    MIRROR_LOG_TAG,
                    "探测元数据 [" + (i + 1) + "/" + feeds.length + "] " + label);
            try {
                JSONObject data = new JSONObject(new String(readFeed(address), "UTF-8"));
                Release parsed = new Release(data, channel, mobileEdition());
                long elapsed = Math.max(1L, SystemClock.elapsedRealtime() - t0);
                AppLog.i(
                        MIRROR_LOG_TAG,
                        "元数据命中 "
                                + label
                                + " 耗时="
                                + elapsed
                                + "ms version="
                                + parsed.version
                                + "("
                                + parsed.code
                                + ")");
                return data;
            } catch (Exception e) {
                failure = e;
                long elapsed = Math.max(1L, SystemClock.elapsedRealtime() - t0);
                AppLog.w(
                        MIRROR_LOG_TAG,
                        "元数据失败 " + label + " 耗时=" + elapsed + "ms -> 切换下一线路",
                        e);
                if (cancel) throw new InterruptedIOException();
            }
        }
        throw failure == null ? new IOException("no update source") : failure;
    }

    private byte[] readFeed(String address) throws Exception {
        HttpURLConnection c = connector.open(address, 0);
        activeConnection = c;
        try (InputStream in = c.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] bytes = new byte[4096];
            int n;
            while ((n = in.read(bytes)) != -1) {
                if (cancel) throw new InterruptedIOException();
                if (out.size() + n > 32768) throw new IOException("feed limit");
                out.write(bytes, 0, n);
            }
            return out.toByteArray();
        } finally {
            activeConnection = null;
            c.disconnect();
        }
    }
}
