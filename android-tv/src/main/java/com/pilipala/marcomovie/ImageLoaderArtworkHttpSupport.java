package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;

/** Extracted artwork HTTP/Emby fetchers, URL upgraders, and Atmosphere wallpaper view. */
final class ImageLoaderArtworkHttpSupport {
    private static final Pattern RX_EMBY_IMAGE_KIND =
            Pattern.compile("(?i)(/Items/[a-zA-Z0-9_-]+/Images/)(Backdrop|Logo|Thumb|Banner)(?=[?#]|$)");
    private static final Pattern RX_DOUBAN_IMG_HOST =
            Pattern.compile("https?://img[4-8]\\.doubanio\\.com/");

    private ImageLoaderArtworkHttpSupport() {}

    /**
     * Resolves {@code X-Emby-Token} headers for any Emby artwork URL ({@code /Images/Primary},
     * {@code /Images/Backdrop}, {@code /Images/Logo}, etc.) without modifying {@code
     * shared/java/com/pilipala/emby/EmbyLibrary.java}, by probing a sibling {@code /Images/Primary}
     * path on {@code EmbyLibrary.imageHeaders(...)}.
     */
    static Map<String, String> resolveEmbyImageHeaders(Context context, String urlStr) {
        if (context == null || urlStr == null || urlStr.isEmpty()) {
            return java.util.Collections.emptyMap();
        }
        try {
            URL parsed = new URL(urlStr);
            String fragment = parsed.getRef();
            if (fragment == null || !fragment.startsWith("mm-emby=")) {
                return java.util.Collections.emptyMap();
            }
            String accountId = fragment.substring(8).trim();
            if (accountId.isEmpty()) return java.util.Collections.emptyMap();
            com.pilipala.emby.EmbyLibrary library =
                    com.pilipala.emby.EmbyAccounts.open(context, "emby://account/" + accountId);
            String probeUrl = toEmbyPrimaryProbeUrl(urlStr);
            Map<String, String> headers = library.imageHeaders(probeUrl);
            return headers != null ? headers : java.util.Collections.emptyMap();
        } catch (Exception ignored) {
            return java.util.Collections.emptyMap();
        }
    }

    static String toEmbyPrimaryProbeUrl(String urlStr) {
        if (urlStr == null || urlStr.isEmpty()) return "";
        return RX_EMBY_IMAGE_KIND.matcher(urlStr).replaceFirst("$1Primary");
    }

    private static final String BROWSER_IMAGE_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36";

    static byte[] fetchPosterBytesWithFallback(
            MainActivity a,
            Cms.ImageRequest source,
            String resolvedUrl,
            String targetUrl,
            boolean detail)
            throws Exception {
        String[] candidates =
                detail && !targetUrl.equals(resolvedUrl)
                        ? new String[] {
                            targetUrl, upgradePosterUrl(resolvedUrl, false), resolvedUrl
                        }
                        : new String[] {targetUrl, resolvedUrl};
        Exception lastError = null;
        java.util.HashSet<String> tried = new java.util.HashSet<>();
        String customUa = ImageLoader.headerValueIgnoreCase(source.headers, "User-Agent");
        boolean hasCustomUa = customUa != null && !customUa.trim().isEmpty();
        boolean hasExplicitReferer = ImageLoader.hasHeaderIgnoreCase(source.headers, "Referer");
        String primaryUa = hasCustomUa ? customUa : BROWSER_IMAGE_UA;
        int connectTimeoutMs = 2500;
        int readTimeoutMs = detail ? 7500 : 6000;

        for (String candidate : candidates) {
            if (candidate == null || candidate.isEmpty() || !tried.add(candidate)) continue;
            if (ImageLoader.isNegativeUrl(candidate)) continue;
            byte[] cached = ImageLoader.readDiskCachedPoster(a, candidate);
            if (cached != null) {
                if (ImageLoader.isDecodablePosterBytes(cached)) return cached;
                ImageLoader.deleteDiskCachedPosterQuietly(a, candidate);
            }
            String candHost = "";
            try {
                candHost = new URL(candidate).getHost();
            } catch (Exception ignored) {
            }
            if (ImageLoader.isNegativeHost(candHost)) continue;
            if (!candHost.isEmpty() && TvTmdbArtworkClient.shouldUseDohForHost(candHost)) {
                byte[] tmdbBytes =
                        TvTmdbArtworkClient.fetchImageBytes(
                                a, candidate, connectTimeoutMs, readTimeoutMs);
                if (tmdbBytes != null && ImageLoader.isDecodablePosterBytes(tmdbBytes)) {
                    ImageLoader.writeDiskCachedPoster(a, candidate, tmdbBytes);
                    return tmdbBytes;
                }
                continue;
            }

            // Fast HTTP/2 pooled path for standard external CDNs (Douban, Bilibili, Bing, etc.)
            if (TvArtworkHttp.canUsePooledClient(candidate)) {
                Map<String, String> embyFast = resolveEmbyImageHeaders(a, candidate);
                if (embyFast.isEmpty()) {
                    Map<String, String> fastHeaders =
                            new java.util.LinkedHashMap<>(
                                    ProxyAddress.requestHeaders(candidate, source.headers));
                    fastHeaders.put("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8");
                    if (!hasExplicitReferer) {
                        String ref = defaultArtworkReferer(candidate);
                        if (!ref.isEmpty()) {
                            fastHeaders.put("Referer", ref);
                        }
                    }
                    if (!hasCustomUa && primaryUa != null) {
                        fastHeaders.put("User-Agent", primaryUa);
                    }
                    TvArtworkHttp.HttpResult fastRes =
                            TvArtworkHttp.getBytesWithStatus(
                                    candidate,
                                    fastHeaders,
                                    connectTimeoutMs,
                                    readTimeoutMs,
                                    (detail ? 8 : 3) * 1024 * 1024);
                    if (fastRes != null
                            && fastRes.code >= 200
                            && fastRes.code < 300
                            && fastRes.bytes != null
                            && ImageLoader.isDecodablePosterBytes(fastRes.bytes)) {
                        ImageLoader.clearNegativeHostStrikes(candHost);
                        ImageLoader.writeDiskCachedPoster(a, candidate, fastRes.bytes);
                        return fastRes.bytes;
                    }
                    if (fastRes != null && fastRes.code == 403 && !hasExplicitReferer) {
                        try {
                            URL cu = new URL(candidate);
                            Map<String, String> retryHeaders = new java.util.LinkedHashMap<>(fastHeaders);
                            retryHeaders.put("Referer", cu.getProtocol() + "://" + cu.getHost() + "/");
                            if (!hasCustomUa) {
                                retryHeaders.put("User-Agent", Cms.USER_AGENT);
                            }
                            TvArtworkHttp.HttpResult retryRes =
                                    TvArtworkHttp.getBytesWithStatus(
                                            candidate,
                                            retryHeaders,
                                            connectTimeoutMs,
                                            readTimeoutMs,
                                            (detail ? 8 : 3) * 1024 * 1024);
                            if (retryRes != null
                                    && retryRes.code >= 200
                                    && retryRes.code < 300
                                    && retryRes.bytes != null
                                    && ImageLoader.isDecodablePosterBytes(retryRes.bytes)) {
                                ImageLoader.clearNegativeHostStrikes(candHost);
                                ImageLoader.writeDiskCachedPoster(a, candidate, retryRes.bytes);
                                return retryRes.bytes;
                            }
                            if (retryRes != null && (retryRes.code == 404 || retryRes.code == 410)) {
                                ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS);
                                lastError = new Cms.HttpStatusException(retryRes.code);
                                continue;
                            }
                        } catch (Exception ignored) {
                        }
                    }
                    if (fastRes != null && (fastRes.code == 404 || fastRes.code == 410)) {
                        ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS);
                        lastError = new Cms.HttpStatusException(fastRes.code);
                        continue;
                    }
                }
            }

            for (int attempt = 0; attempt < 2; attempt++) {
                boolean retryAfter403 = (attempt == 1);
                boolean forceDoh = false;
                HttpURLConnection connection = null;
                try {
                    String currentUrl = candidate;
                    int lastCode = 0;
                    for (int hop = 0; hop < 4; hop++) {
                        if (connection != null) {
                            RequestScope.detach(connection);
                            connection.disconnect();
                        }
                        URL u = new URL(currentUrl);
                        boolean useDoh =
                                forceDoh || TvTmdbArtworkClient.shouldUseDohForHost(u.getHost());
                        connection =
                                useDoh
                                        ? TvTmdbArtworkClient.openDohConnection(
                                                u, true, connectTimeoutMs, readTimeoutMs)
                                        : ProxyAddress.openHttpConnection(u);
                        connection.setInstanceFollowRedirects(false);
                        connection.setConnectTimeout(connectTimeoutMs);
                        connection.setReadTimeout(readTimeoutMs);
                        Map<String, String> mergedHeaders =
                                ProxyAddress.requestHeaders(currentUrl, source.headers);
                        for (Map.Entry<String, String> header : mergedHeaders.entrySet()) {
                            connection.setRequestProperty(header.getKey(), header.getValue());
                        }
                        connection.setRequestProperty(
                                "Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8");
                        Map<String, String> embyHeaders = resolveEmbyImageHeaders(a, currentUrl);
                        for (Map.Entry<String, String> h : embyHeaders.entrySet()) {
                            connection.setRequestProperty(h.getKey(), h.getValue());
                        }
                        if (!retryAfter403) {
                            applyArtworkHeaders(connection, currentUrl, mergedHeaders);
                        } else if (!hasExplicitReferer) {
                            connection.setRequestProperty(
                                    "Referer", u.getProtocol() + "://" + u.getHost() + "/");
                        }
                        String ua = retryAfter403 && !hasCustomUa ? Cms.USER_AGENT : primaryUa;
                        if (!hasCustomUa && ua != null) {
                            connection.setRequestProperty("User-Agent", ua);
                        }
                        RequestScope.attach(connection);
                        lastCode = connection.getResponseCode();
                        if (lastCode >= 300 && lastCode < 400 && lastCode != 304) {
                            String loc = connection.getHeaderField("Location");
                            if (loc == null || loc.trim().isEmpty()) break;
                            currentUrl = Cms.normalizeHttp(new URL(u, loc.trim()).toString());
                            continue;
                        }
                        break;
                    }
                    if (connection == null) break;
                    if (lastCode == 403 && !retryAfter403 && !hasExplicitReferer) {
                        continue; // single 403 fallback with origin Referer + Cms.USER_AGENT
                    }
                    if (lastCode == 404 || lastCode == 410) {
                        ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS);
                        lastError = new Cms.HttpStatusException(lastCode);
                        break;
                    }
                    if (lastCode < 200 || lastCode >= 300) {
                        lastError = new Cms.HttpStatusException(lastCode);
                        break;
                    }
                    try (InputStream in = connection.getInputStream()) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        byte[] buffer = new byte[8192];
                        int n;
                        while ((n = in.read(buffer)) != -1) {
                            RequestScope.current().check();
                            if (out.size() + n > (detail ? 8 : 3) * 1024 * 1024)
                                throw new IOException("Poster too large");
                            out.write(buffer, 0, n);
                        }
                        byte[] bytes = out.toByteArray();
                        if (ImageLoader.isDecodablePosterBytes(bytes)) {
                            ImageLoader.writeDiskCachedPoster(a, candidate, bytes);
                            return bytes;
                        }
                    }
                    break;
                } catch (UnknownHostException
                        | ConnectException
                        | SocketTimeoutException
                        | SSLException e) {
                    lastError = e;
                    if (!candHost.isEmpty() && TvTmdbArtworkClient.shouldUseDohForHost(candHost)) {
                        TvTmdbArtworkClient.markLastHostIpFailed(candHost);
                        if (attempt == 0) {
                            continue;
                        }
                    } else if (!candHost.isEmpty() && !(e instanceof SocketTimeoutException)) {
                        ImageLoader.recordNegativeHost(candHost, ImageLoader.NEGATIVE_HOST_TTL_MS);
                    }
                    break;
                } catch (Exception e) {
                    lastError = e;
                    break;
                } finally {
                    if (connection != null) {
                        RequestScope.detach(connection);
                        connection.disconnect();
                    }
                }
            }
        }
        if (lastError != null) throw lastError;
        return null;
    }

    static String upgradePosterUrl(String rawUrl, boolean detail) {
        return upgradePosterUrl(rawUrl, detail, false);
    }

    static String upgradePosterUrl(String rawUrl, boolean detail, boolean landscape) {
        if (rawUrl == null || rawUrl.isEmpty()) return "";
        String url = rawUrl;
        if (url.contains("doubanio.com")) {
            boolean signedDouban = url.contains("qnmob") && url.contains("-sign.doubanio.com");
            if (!signedDouban) {
                url = url.replace("img9.doubanio.com", "img3.doubanio.com");
                url = RX_DOUBAN_IMG_HOST.matcher(url).replaceAll("https://img1.doubanio.com/");
                int qIdx = url.indexOf('?');
                if (qIdx > 0 && url.substring(0, qIdx).endsWith(".jpg")) {
                    url = url.substring(0, qIdx);
                }
            }
            if (detail || landscape) {
                url =
                        url.replace("/s_ratio_poster/", "/l_ratio_poster/")
                                .replace("/m_ratio_poster/", "/l_ratio_poster/")
                                .replace("/view/photo/spic/", "/view/photo/lpic/")
                                .replace("/view/photo/mpic/", "/view/photo/lpic/")
                                .replace("/view/photo/sqxs/", "/view/photo/l/")
                                .replace("/view/photo/raw/", "/view/photo/l/")
                                .replace("/view/photo/s/", "/view/photo/l/")
                                .replace("/view/photo/m/", "/view/photo/l/")
                                .replace("/view/photo/large/", "/view/photo/l/");
                if (!signedDouban && url.endsWith(".webp")) {
                    url = url.substring(0, url.length() - 5) + ".jpg";
                }
            } else {
                url =
                        url.replace("/s_ratio_poster/", "/m_ratio_poster/")
                                .replace("/view/photo/spic/", "/view/photo/mpic/");
            }
        }
        if (url.contains("/t/p/")) {
            if (landscape) {
                String targetSize = detail ? "/t/p/original/" : "/t/p/w1280/";
                url =
                        url.replace("/t/p/w185/", targetSize)
                                .replace("/t/p/w300/", targetSize)
                                .replace("/t/p/w342/", targetSize)
                                .replace("/t/p/w500/", targetSize)
                                .replace("/t/p/w780/", targetSize);
            } else {
                url =
                        url.replace("/t/p/w185/", "/t/p/w780/")
                                .replace("/t/p/w300/", "/t/p/w780/")
                                .replace("/t/p/w342/", "/t/p/w780/")
                                .replace("/t/p/w500/", "/t/p/w780/");
            }
        }
        if (detail || landscape) {
            if (url.contains("lain.bgm.tv") || url.contains("bgm.tv/pic/cover/")) {
                url =
                        url.replace("/pic/cover/c/", "/pic/cover/l/")
                                .replace("/pic/cover/m/", "/pic/cover/l/")
                                .replace("/pic/cover/s/", "/pic/cover/l/")
                                .replace("/r/400/", "/r/800/");
            }
            if (url.contains("hdslb.com") || url.contains("biliimg.com")) {
                int at = url.indexOf('@');
                if (at > 0) url = url.substring(0, at);
            }
            if (url.contains("bcebos.com")) {
                int q = url.indexOf('?');
                if (q > 0) url = url.substring(0, q);
            }
        }
        return url;
    }

    static String defaultArtworkReferer(String url) {
        if (url == null || url.isEmpty()) return "";
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("doubanio.com") || lower.contains("douban.com")) {
            return "https://movie.douban.com/";
        } else if (lower.contains("hdslb.com")
                || lower.contains("biliimg.com")
                || lower.contains("bilibili.com")) {
            return "https://www.bilibili.com/";
        } else if (lower.contains("bcebos.com") || lower.contains("baidu.com")) {
            return "https://baike.baidu.com/";
        } else if (lower.contains("bgm.tv") || lower.contains("bangumi.tv")) {
            return "https://bgm.tv/";
        } else if (lower.contains("bing.net") || lower.contains("bing.com")) {
            return "https://cn.bing.com/";
        } else if (lower.contains("qpic.cn") || lower.contains("gtimg.cn")) {
            return "https://v.qq.com/";
        } else if (lower.contains("ykimg.com")
                || lower.contains("alicdn.com")
                || lower.contains("iqiyipic.com")
                || lower.contains("qiyipic.com")
                || lower.contains("mgtv.com")
                || lower.contains("hitv.com")) {
            try {
                String urlHost = new URL(url).getHost();
                if (urlHost != null && !urlHost.trim().isEmpty()) {
                    return "https://" + urlHost + "/";
                }
            } catch (Exception ignored) {
            }
        } else if (lower.contains("sinaimg.cn")) {
            return "https://weibo.com/";
        }
        return "";
    }

    static void applyArtworkHeaders(
            HttpURLConnection connection, String url, Map<String, String> existing) {
        if (ImageLoader.hasHeaderIgnoreCase(existing, "Referer")) return;
        String ref = defaultArtworkReferer(url);
        if (!ref.isEmpty()) {
            connection.setRequestProperty("Referer", ref);
        }
    }

    static View createAtmosphere(MainActivity a) {
        return new Atmosphere(a);
    }

    static void clearWallpaperCache() {
        Atmosphere.clearCache();
    }

    static final class Atmosphere extends View {
        private static final Object WALLPAPER_LOCK = new Object();
        private static String cachedWallpaperKey = "";
        private static Bitmap cachedWallpaperBitmap;

        static void clearCache() {
            synchronized (WALLPAPER_LOCK) {
                cachedWallpaperKey = "";
                cachedWallpaperBitmap = null;
            }
        }

        final MainActivity a;
        final Paint paint = new Paint(3);
        Bitmap wallpaper;
        int decodeSerial;
        boolean detached;

        Atmosphere(Context c) {
            super(c);
            a = (MainActivity) c;
            reloadWallpaper();
        }

        private static Bitmap lookupCachedWallpaper(String key) {
            synchronized (WALLPAPER_LOCK) {
                if (key.equals(cachedWallpaperKey)
                        && cachedWallpaperBitmap != null
                        && !cachedWallpaperBitmap.isRecycled()) {
                    return cachedWallpaperBitmap;
                }
                return null;
            }
        }

        private static void storeCachedWallpaper(String key, Bitmap bmp) {
            synchronized (WALLPAPER_LOCK) {
                cachedWallpaperKey = key;
                cachedWallpaperBitmap = bmp;
            }
        }

        void reloadWallpaper() {
            final int serial = ++decodeSerial;
            boolean showWallpaper =
                    a.isTvDevice()
                            ? HomeAmbient.effectiveBgMode(a) == Prefs.BG_MODE_WALLPAPER
                            : a.prefs.getBoolean(Prefs.WALLPAPER_ENABLED, false);
            if (!showWallpaper) {
                wallpaper = null;
                invalidate();
                return;
            }
            final File f = new File(a.getFilesDir(), "wallpaper.jpg");
            if (!f.exists()) {
                wallpaper = null;
                clearCache();
                invalidate();
                return;
            }
            final int targetW = Math.max(640, Math.min(1920, a.windowWidth()));
            final int targetH = Math.max(360, Math.min(1080, a.windowHeight()));
            final String revKey =
                    f.getAbsolutePath()
                            + "|"
                            + f.lastModified()
                            + "|"
                            + f.length()
                            + "|"
                            + targetW
                            + "x"
                            + targetH;
            Bitmap cached = lookupCachedWallpaper(revKey);
            if (cached != null) {
                wallpaper = cached;
                invalidate();
                return;
            }
            wallpaper = null;
            invalidate();
            a.worker.execute(
                    () -> {
                        Bitmap decoded = null;
                        try {
                            BitmapFactory.Options bounds = new BitmapFactory.Options();
                            bounds.inJustDecodeBounds = true;
                            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
                            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                                BitmapFactory.Options opts = new BitmapFactory.Options();
                                int sample = 1;
                                while ((bounds.outWidth / (sample * 2)) >= targetW
                                        && (bounds.outHeight / (sample * 2)) >= targetH) {
                                    sample *= 2;
                                }
                                opts.inSampleSize = sample;
                                opts.inPreferredConfig = Bitmap.Config.RGB_565;
                                decoded = BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
                            }
                        } catch (OutOfMemoryError | Exception ignored) {
                            decoded = null;
                        }
                        if (decoded != null && !decoded.isRecycled()) {
                            storeCachedWallpaper(revKey, decoded);
                        }
                        final Bitmap ready = decoded;
                        a.ui.post(
                                () -> {
                                    if (detached
                                            || serial != decodeSerial
                                            || a.isFinishing()
                                            || (ready != null && ready.isRecycled())) {
                                        return;
                                    }
                                    wallpaper = ready;
                                    invalidate();
                                });
                    });
        }

        private final RectF wallpaperDst = new RectF();

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawColor(MainActivity.DARK);
            if (wallpaper != null && !wallpaper.isRecycled()) {
                float scale =
                        Math.max(
                                (float) getWidth() / wallpaper.getWidth(),
                                (float) getHeight() / wallpaper.getHeight());
                float w = wallpaper.getWidth() * scale, h = wallpaper.getHeight() * scale;
                wallpaperDst.set(
                        (getWidth() - w) / 2,
                        (getHeight() - h) / 2,
                        (getWidth() + w) / 2,
                        (getHeight() + h) / 2);
                canvas.drawBitmap(wallpaper, null, wallpaperDst, paint);
                int dim = Prefs.clampWallpaperDim(a.prefs.getInt(Prefs.WALLPAPER_DIM, 60));
                canvas.drawColor(Color.argb(Math.round(255 * dim / 100f), 0, 0, 0));
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            detached = true;
            decodeSerial++;
            wallpaper = null;
        }
    }
}
