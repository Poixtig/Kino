// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.pilipala.emby.EmbyAccounts
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern
import javax.net.ssl.SSLException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Extracted artwork HTTP/Emby fetchers, URL upgraders, and Atmosphere wallpaper view. */
internal object ImageLoaderArtworkHttpSupport {
    private val RX_EMBY_IMAGE_KIND: Pattern =
        Pattern.compile("(?i)(/Items/[a-zA-Z0-9_-]+/Images/)(Backdrop|Logo|Thumb|Banner)(?=[?#]|$)")
    private val RX_DOUBAN_IMG_HOST: Pattern =
        Pattern.compile("https?://img[4-8]\\.doubanio\\.com/")

    private const val BROWSER_IMAGE_UA: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    /**
     * Resolves `X-Emby-Token` headers for any Emby artwork URL (`/Images/Primary`,
     * `/Images/Backdrop`, `/Images/Logo`, etc.) by probing a sibling `/Images/Primary` path on
     * `EmbyLibrary.imageHeaders(...)`.
     */
    @JvmStatic
    fun resolveEmbyImageHeaders(context: Context?, urlStr: String?): Map<String, String> {
        if (context == null || urlStr.isNullOrEmpty()) {
            return Collections.emptyMap()
        }
        return try {
            val parsed = URL(urlStr)
            val fragment = parsed.ref
            if (fragment == null || !fragment.startsWith("mm-emby=")) {
                return Collections.emptyMap()
            }
            val accountId = fragment.substring(8).trim()
            if (accountId.isEmpty()) return Collections.emptyMap()
            val library = EmbyAccounts.open(context, "emby://account/$accountId")
            val probeUrl = toEmbyPrimaryProbeUrl(urlStr)
            library.imageHeaders(probeUrl) ?: Collections.emptyMap()
        } catch (_: Exception) {
            Collections.emptyMap()
        }
    }

    @JvmStatic
    fun toEmbyPrimaryProbeUrl(urlStr: String?): String {
        if (urlStr.isNullOrEmpty()) return ""
        return RX_EMBY_IMAGE_KIND.matcher(urlStr).replaceFirst("$1Primary")
    }

    @JvmStatic
    @Throws(Exception::class)
    fun fetchPosterBytesWithFallback(
        a: MainActivity,
        source: Cms.ImageRequest,
        resolvedUrl: String,
        targetUrl: String,
        detail: Boolean
    ): ByteArray? {
        val candidates =
            if (detail && targetUrl != resolvedUrl) {
                arrayOf(targetUrl, upgradePosterUrl(resolvedUrl, false), resolvedUrl)
            } else {
                arrayOf(targetUrl, resolvedUrl)
            }
        var lastError: Exception? = null
        val tried = HashSet<String>()
        val customUa = ImageLoader.headerValueIgnoreCase(source.headers, "User-Agent")
        val hasCustomUa = !customUa.isNullOrBlank()
        val hasExplicitReferer = ImageLoader.hasHeaderIgnoreCase(source.headers, "Referer")
        val primaryUa = if (hasCustomUa) customUa else BROWSER_IMAGE_UA
        val connectTimeoutMs = 2500
        val readTimeoutMs = if (detail) 7500 else 6000
        val maxPosterBytes = (if (detail) 8 else 3) * 1024 * 1024

        for (candidate in candidates) {
            if (candidate.isEmpty() || !tried.add(candidate)) continue
            if (ImageLoader.isNegativeUrl(candidate)) continue
            val cached = ImageLoader.readDiskCachedPoster(a, candidate)
            if (cached != null) {
                if (ImageLoader.isDecodablePosterBytes(cached)) return cached
                ImageLoader.deleteDiskCachedPosterQuietly(a, candidate)
            }
            var candHost = ""
            try {
                candHost = URL(candidate).host ?: ""
            } catch (_: Exception) {
            }
            if (ImageLoader.isNegativeHost(candHost)) continue
            if (candHost.isNotEmpty() && TvTmdbArtworkClient.shouldUseDohForHost(candHost)) {
                val tmdbBytes =
                    TvTmdbArtworkClient.fetchImageBytes(
                        a,
                        candidate,
                        connectTimeoutMs,
                        readTimeoutMs
                    )
                if (tmdbBytes != null && ImageLoader.isDecodablePosterBytes(tmdbBytes)) {
                    ImageLoader.writeDiskCachedPoster(a, candidate, tmdbBytes)
                    return tmdbBytes
                }
                continue
            }

            // Fast HTTP/2 pooled path for standard external CDNs (Douban, Bilibili, Bing, etc.)
            if (TvArtworkHttp.canUsePooledClient(candidate)) {
                val embyFast = resolveEmbyImageHeaders(a, candidate)
                if (embyFast.isEmpty()) {
                    val fastHeaders =
                        LinkedHashMap<String, String>(
                            ProxyAddress.requestHeaders(candidate, source.headers)
                        )
                    fastHeaders["Accept"] = "image/webp,image/png,image/jpeg,*/*;q=0.8"
                    if (!hasExplicitReferer) {
                        val ref = defaultArtworkReferer(candidate)
                        if (ref.isNotEmpty()) {
                            fastHeaders["Referer"] = ref
                        }
                    }
                    if (!hasCustomUa && primaryUa != null) {
                        fastHeaders["User-Agent"] = primaryUa
                    }
                    val fastRes =
                        TvArtworkHttp.getBytesWithStatus(
                            candidate,
                            fastHeaders,
                            connectTimeoutMs,
                            readTimeoutMs,
                            maxPosterBytes
                        )
                    if (fastRes != null &&
                        fastRes.code in 200..299 &&
                        fastRes.bytes != null &&
                        ImageLoader.isDecodablePosterBytes(fastRes.bytes)
                    ) {
                        ImageLoader.clearNegativeHostStrikes(candHost)
                        ImageLoader.writeDiskCachedPoster(a, candidate, fastRes.bytes)
                        return fastRes.bytes
                    }
                    if (fastRes != null && fastRes.code == 403 && !hasExplicitReferer) {
                        try {
                            val cu = URL(candidate)
                            val retryHeaders = LinkedHashMap<String, String>(fastHeaders)
                            retryHeaders["Referer"] = "${cu.protocol}://${cu.host}/"
                            if (!hasCustomUa) {
                                retryHeaders["User-Agent"] = Cms.USER_AGENT
                            }
                            val retryRes =
                                TvArtworkHttp.getBytesWithStatus(
                                    candidate,
                                    retryHeaders,
                                    connectTimeoutMs,
                                    readTimeoutMs,
                                    maxPosterBytes
                                )
                            if (retryRes != null &&
                                retryRes.code in 200..299 &&
                                retryRes.bytes != null &&
                                ImageLoader.isDecodablePosterBytes(retryRes.bytes)
                            ) {
                                ImageLoader.clearNegativeHostStrikes(candHost)
                                ImageLoader.writeDiskCachedPoster(a, candidate, retryRes.bytes)
                                return retryRes.bytes
                            }
                            if (retryRes != null && (retryRes.code == 404 || retryRes.code == 410)) {
                                ImageLoader.recordNegativeUrl(
                                    candidate,
                                    ImageLoader.NEGATIVE_URL_TTL_MS
                                )
                                lastError = Cms.HttpStatusException(retryRes.code)
                                continue
                            }
                        } catch (_: Exception) {
                        }
                    }
                    if (fastRes != null && (fastRes.code == 404 || fastRes.code == 410)) {
                        ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS)
                        lastError = Cms.HttpStatusException(fastRes.code)
                        continue
                    }
                }
            }

            for (attempt in 0 until 2) {
                val retryAfter403 = attempt == 1
                var connection: HttpURLConnection? = null
                try {
                    var currentUrl = candidate
                    var lastCode = 0
                    for (hop in 0 until 4) {
                        if (connection != null) {
                            RequestScope.detach(connection)
                            connection.disconnect()
                        }
                        val u = URL(currentUrl)
                        val useDoh = TvTmdbArtworkClient.shouldUseDohForHost(u.host)
                        val conn =
                            if (useDoh) {
                                TvTmdbArtworkClient.openDohConnection(
                                    u,
                                    true,
                                    connectTimeoutMs,
                                    readTimeoutMs
                                )
                            } else {
                                ProxyAddress.openHttpConnection(u)
                            }
                        connection = conn
                        conn.instanceFollowRedirects = false
                        conn.connectTimeout = connectTimeoutMs
                        conn.readTimeout = readTimeoutMs
                        val mergedHeaders =
                            ProxyAddress.requestHeaders(currentUrl, source.headers)
                        for ((k, v) in mergedHeaders) {
                            conn.setRequestProperty(k, v)
                        }
                        conn.setRequestProperty(
                            "Accept",
                            "image/webp,image/png,image/jpeg,*/*;q=0.8"
                        )
                        val embyHeaders = resolveEmbyImageHeaders(a, currentUrl)
                        for ((k, v) in embyHeaders) {
                            conn.setRequestProperty(k, v)
                        }
                        if (!retryAfter403) {
                            applyArtworkHeaders(conn, currentUrl, mergedHeaders)
                        } else if (!hasExplicitReferer) {
                            conn.setRequestProperty("Referer", "${u.protocol}://${u.host}/")
                        }
                        val ua = if (retryAfter403 && !hasCustomUa) Cms.USER_AGENT else primaryUa
                        if (!hasCustomUa && ua != null) {
                            conn.setRequestProperty("User-Agent", ua)
                        }
                        RequestScope.attach(conn)
                        lastCode = conn.responseCode
                        if (lastCode in 300..399 && lastCode != 304) {
                            val loc = conn.getHeaderField("Location")
                            if (loc.isNullOrBlank()) break
                            currentUrl = Cms.normalizeHttp(URL(u, loc.trim()).toString())
                            continue
                        }
                        break
                    }
                    val activeConn = connection ?: break
                    if (lastCode == 403 && !retryAfter403 && !hasExplicitReferer) {
                        continue // single 403 fallback with origin Referer + Cms.USER_AGENT
                    }
                    if (lastCode == 404 || lastCode == 410) {
                        ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS)
                        lastError = Cms.HttpStatusException(lastCode)
                        break
                    }
                    if (lastCode !in 200..299) {
                        lastError = Cms.HttpStatusException(lastCode)
                        break
                    }
                    activeConn.inputStream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        while (true) {
                            val n = input.read(buffer)
                            if (n == -1) break
                            RequestScope.current()?.check()
                            if (out.size() + n > maxPosterBytes) {
                                throw IOException("Poster too large")
                            }
                            out.write(buffer, 0, n)
                        }
                        val bytes = out.toByteArray()
                        if (ImageLoader.isDecodablePosterBytes(bytes)) {
                            ImageLoader.writeDiskCachedPoster(a, candidate, bytes)
                            return bytes
                        }
                    }
                    break
                } catch (e: Exception) {
                    val isNetErr =
                        e is UnknownHostException ||
                            e is ConnectException ||
                            e is SocketTimeoutException ||
                            e is SSLException
                    lastError = e
                    if (isNetErr) {
                        if (candHost.isNotEmpty() &&
                            TvTmdbArtworkClient.shouldUseDohForHost(candHost)
                        ) {
                            TvTmdbArtworkClient.markLastHostIpFailed(candHost)
                            if (attempt == 0) {
                                continue
                            }
                        } else if (candHost.isNotEmpty() && e !is SocketTimeoutException) {
                            ImageLoader.recordNegativeHost(
                                candHost,
                                ImageLoader.NEGATIVE_HOST_TTL_MS
                            )
                        }
                    }
                    break
                } finally {
                    if (connection != null) {
                        RequestScope.detach(connection)
                        connection.disconnect()
                    }
                }
            }
        }
        if (lastError != null) throw lastError
        return null
    }

    @JvmStatic
    fun upgradePosterUrl(rawUrl: String?, detail: Boolean): String {
        return upgradePosterUrl(rawUrl, detail, false)
    }

    @JvmStatic
    fun upgradePosterUrl(rawUrl: String?, detail: Boolean, landscape: Boolean): String {
        if (rawUrl.isNullOrEmpty()) return ""
        var url = rawUrl
        if (url.contains("doubanio.com")) {
            val signedDouban = url.contains("qnmob") && url.contains("-sign.doubanio.com")
            if (!signedDouban) {
                url = url.replace("img9.doubanio.com", "img3.doubanio.com")
                url = RX_DOUBAN_IMG_HOST.matcher(url).replaceAll("https://img1.doubanio.com/")
                val qIdx = url.indexOf('?')
                if (qIdx > 0 && url.substring(0, qIdx).endsWith(".jpg")) {
                    url = url.substring(0, qIdx)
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
                        .replace("/view/photo/large/", "/view/photo/l/")
                if (!signedDouban && url.endsWith(".webp")) {
                    url = url.substring(0, url.length - 5) + ".jpg"
                }
            } else {
                url =
                    url.replace("/s_ratio_poster/", "/m_ratio_poster/")
                        .replace("/view/photo/spic/", "/view/photo/mpic/")
            }
        }
        if (url.contains("/t/p/")) {
            if (landscape) {
                val targetSize = if (detail) "/t/p/original/" else "/t/p/w1280/"
                url =
                    url.replace("/t/p/w185/", targetSize)
                        .replace("/t/p/w300/", targetSize)
                        .replace("/t/p/w342/", targetSize)
                        .replace("/t/p/w500/", targetSize)
                        .replace("/t/p/w780/", targetSize)
            } else {
                url =
                    url.replace("/t/p/w185/", "/t/p/w780/")
                        .replace("/t/p/w300/", "/t/p/w780/")
                        .replace("/t/p/w342/", "/t/p/w780/")
                        .replace("/t/p/w500/", "/t/p/w780/")
            }
        }
        if (detail || landscape) {
            if (url.contains("lain.bgm.tv") || url.contains("bgm.tv/pic/cover/")) {
                url =
                    url.replace("/pic/cover/c/", "/pic/cover/l/")
                        .replace("/pic/cover/m/", "/pic/cover/l/")
                        .replace("/pic/cover/s/", "/pic/cover/l/")
                        .replace("/r/400/", "/r/800/")
            }
            if (url.contains("hdslb.com") || url.contains("biliimg.com")) {
                val at = url.indexOf('@')
                if (at > 0) url = url.substring(0, at)
            }
            if (url.contains("bcebos.com")) {
                val q = url.indexOf('?')
                if (q > 0) url = url.substring(0, q)
            }
        }
        return url
    }

    @JvmStatic
    fun defaultArtworkReferer(url: String?): String {
        if (url.isNullOrEmpty()) return ""
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.contains("doubanio.com") || lower.contains("douban.com") ->
                "https://movie.douban.com/"
            lower.contains("hdslb.com") ||
                lower.contains("biliimg.com") ||
                lower.contains("bilibili.com") ->
                "https://www.bilibili.com/"
            lower.contains("bcebos.com") || lower.contains("baidu.com") ->
                "https://baike.baidu.com/"
            lower.contains("bgm.tv") || lower.contains("bangumi.tv") ->
                "https://bgm.tv/"
            lower.contains("bing.net") || lower.contains("bing.com") ->
                "https://cn.bing.com/"
            lower.contains("qpic.cn") || lower.contains("gtimg.cn") ->
                "https://v.qq.com/"
            lower.contains("ykimg.com") ||
                lower.contains("alicdn.com") ||
                lower.contains("iqiyipic.com") ||
                lower.contains("qiyipic.com") ||
                lower.contains("mgtv.com") ||
                lower.contains("hitv.com") -> {
                try {
                    val urlHost = URL(url).host
                    if (!urlHost.isNullOrBlank()) "https://$urlHost/" else ""
                } catch (_: Exception) {
                    ""
                }
            }
            lower.contains("sinaimg.cn") -> "https://weibo.com/"
            else -> ""
        }
    }

    @JvmStatic
    fun applyArtworkHeaders(
        connection: HttpURLConnection,
        url: String?,
        existing: Map<String, String>?
    ) {
        if (ImageLoader.hasHeaderIgnoreCase(existing, "Referer")) return
        val ref = defaultArtworkReferer(url)
        if (ref.isNotEmpty()) {
            connection.setRequestProperty("Referer", ref)
        }
    }

    @JvmStatic
    fun createAtmosphere(a: MainActivity): View = Atmosphere(a)

    @JvmStatic
    fun clearWallpaperCache() {
        Atmosphere.clearCache()
    }

    internal class Atmosphere(c: Context) : View(c) {
        companion object {
            private val WALLPAPER_LOCK = Any()
            private var cachedWallpaperKey: String = ""
            private var cachedWallpaperBitmap: Bitmap? = null

            @JvmStatic
            fun clearCache() {
                synchronized(WALLPAPER_LOCK) {
                    cachedWallpaperKey = ""
                    cachedWallpaperBitmap = null
                }
            }

            private fun lookupCachedWallpaper(key: String): Bitmap? {
                synchronized(WALLPAPER_LOCK) {
                    val bmp = cachedWallpaperBitmap
                    if (key == cachedWallpaperKey && bmp != null && !bmp.isRecycled) {
                        return bmp
                    }
                    return null
                }
            }

            private fun storeCachedWallpaper(key: String, bmp: Bitmap) {
                synchronized(WALLPAPER_LOCK) {
                    cachedWallpaperKey = key
                    cachedWallpaperBitmap = bmp
                }
            }
        }

        @JvmField val a: MainActivity = c as MainActivity
        @JvmField val paint: Paint = Paint(3)
        @JvmField var wallpaper: Bitmap? = null
        @JvmField var decodeSerial: Int = 0
        @JvmField var detached: Boolean = false
        private val wallpaperDst: RectF = RectF()

        init {
            reloadWallpaper()
        }

        fun reloadWallpaper() {
            val serial = ++decodeSerial
            val showWallpaper =
                if (a.isTvDevice()) {
                    HomeAmbient.effectiveBgMode(a) == Prefs.BG_MODE_WALLPAPER
                } else {
                    a.prefs.getBoolean(Prefs.WALLPAPER_ENABLED, false)
                }
            if (!showWallpaper) {
                wallpaper = null
                invalidate()
                return
            }
            val f = File(a.filesDir, "wallpaper.jpg")
            if (!f.exists()) {
                wallpaper = null
                clearCache()
                invalidate()
                return
            }
            val targetW = max(640, min(1920, a.windowWidth()))
            val targetH = max(360, min(1080, a.windowHeight()))
            val revKey =
                "${f.absolutePath}|${f.lastModified()}|${f.length()}|${targetW}x${targetH}"
            val cached = lookupCachedWallpaper(revKey)
            if (cached != null) {
                wallpaper = cached
                invalidate()
                return
            }
            wallpaper = null
            invalidate()
            a.worker.execute {
                var decoded: Bitmap? = null
                try {
                    val bounds = BitmapFactory.Options()
                    bounds.inJustDecodeBounds = true
                    BitmapFactory.decodeFile(f.absolutePath, bounds)
                    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        val opts = BitmapFactory.Options()
                        var sample = 1
                        while ((bounds.outWidth / (sample * 2)) >= targetW &&
                            (bounds.outHeight / (sample * 2)) >= targetH
                        ) {
                            sample *= 2
                        }
                        opts.inSampleSize = sample
                        opts.inPreferredConfig = Bitmap.Config.RGB_565
                        decoded = BitmapFactory.decodeFile(f.absolutePath, opts)
                    }
                } catch (_: Throwable) {
                    decoded = null
                }
                if (decoded != null && !decoded.isRecycled) {
                    storeCachedWallpaper(revKey, decoded)
                }
                val ready = decoded
                a.ui.post {
                    if (detached ||
                        serial != decodeSerial ||
                        a.isFinishing ||
                        a.isDestroyed ||
                        (ready != null && ready.isRecycled)
                    ) {
                        return@post
                    }
                    wallpaper = ready
                    invalidate()
                }
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(MainActivity.DARK)
            val bmp = wallpaper
            if (bmp != null && !bmp.isRecycled) {
                val scale =
                    max(
                        width.toFloat() / bmp.width,
                        height.toFloat() / bmp.height
                    )
                val w = bmp.width * scale
                val h = bmp.height * scale
                wallpaperDst.set(
                    (width - w) / 2f,
                    (height - h) / 2f,
                    (width + w) / 2f,
                    (height + h) / 2f
                )
                canvas.drawBitmap(bmp, null, wallpaperDst, paint)
                val dim = Prefs.clampWallpaperDim(a.prefs.getInt(Prefs.WALLPAPER_DIM, 60))
                canvas.drawColor(Color.argb((255 * dim / 100f).roundToInt(), 0, 0, 0))
            }
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            detached = true
            decodeSerial++
            wallpaper = null
        }
    }
}
