// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoHttpClient
import com.poixtig.kino.emby.EmbyAccounts
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Collections
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.net.ssl.SSLException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Artwork HTTP/Emby transport helper, CDN resolution upgrader, and asynchronous TV wallpaper view.
 */
internal object ImageLoaderArtworkHttpSupport {
    private val EMBY_IMAGE_KIND_RX: Pattern =
        Pattern.compile("(?i)(/Items/[a-zA-Z0-9_-]+/Images/)(Backdrop|Logo|Thumb|Banner)(?=[?#]|$)")
    private val DOUBAN_IMG_HOST_RX: Pattern =
        Pattern.compile("https?://img[4-8]\\.doubanio\\.com/")

    private const val BROWSER_IMAGE_UA: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    @JvmStatic
    fun resolveEmbyImageHeaders(context: Context?, urlStr: String?): Map<String, String> {
        if (context == null || urlStr.isNullOrEmpty()) return Collections.emptyMap()
        return try {
            val fragment = URL(urlStr).ref
            if (fragment == null || !fragment.startsWith("mm-emby=")) return Collections.emptyMap()
            val accountId = fragment.substring(8).trim()
            if (accountId.isEmpty()) return Collections.emptyMap()
            val library = EmbyAccounts.open(context, "emby://account/$accountId")
            library.imageHeaders(toEmbyPrimaryProbeUrl(urlStr)) ?: Collections.emptyMap()
        } catch (_: Exception) {
            Collections.emptyMap()
        }
    }

    @JvmStatic
    fun toEmbyPrimaryProbeUrl(urlStr: String?): String {
        if (urlStr.isNullOrEmpty()) return ""
        return EMBY_IMAGE_KIND_RX.matcher(urlStr).replaceFirst("$1Primary")
    }

    @JvmStatic
    @Throws(Exception::class)
    fun fetchPosterBytesWithFallback(
        a: KinoAppHost,
        source: Cms.ImageRequest,
        resolvedUrl: String,
        targetUrl: String,
        detail: Boolean,
    ): ByteArray? {
        val candidates = if (detail && targetUrl != resolvedUrl) {
            arrayOf(targetUrl, upgradePosterUrl(resolvedUrl, false), resolvedUrl)
        } else {
            arrayOf(targetUrl, resolvedUrl)
        }
        val tried = HashSet<String>()
        val customUa = ImageLoader.headerValueIgnoreCase(source.headers, "User-Agent")
        val hasCustomUa = !customUa.isNullOrBlank()
        val hasExplicitReferer = ImageLoader.hasHeaderIgnoreCase(source.headers, "Referer")
        val primaryUa = if (hasCustomUa) customUa else BROWSER_IMAGE_UA
        val connectMs = 2500
        val readMs = if (detail) 7500 else 6000
        val maxBytes = (if (detail) 8 else 3) * 1024 * 1024
        var lastError: Exception? = null

        for (candidate in candidates) {
            if (candidate.isEmpty() || !tried.add(candidate) || ImageLoader.isNegativeUrl(candidate)) continue
            val cached = ImageLoader.readDiskCachedPoster(a, candidate)
            if (cached != null) {
                if (ImageLoader.isDecodablePosterBytes(cached)) return cached
                ImageLoader.deleteDiskCachedPosterQuietly(a, candidate)
            }
            val host = try { URL(candidate).host.orEmpty() } catch (_: Exception) { "" }
            if (ImageLoader.isNegativeHost(host)) continue

            if (host.isNotEmpty() && TvTmdbArtworkClient.shouldUseDohForHost(host)) {
                val tmdbBytes = TvTmdbArtworkClient.fetchImageBytes(a.asActivity(), candidate, connectMs, readMs)
                if (tmdbBytes != null && ImageLoader.isDecodablePosterBytes(tmdbBytes)) {
                    ImageLoader.writeDiskCachedPoster(a, candidate, tmdbBytes)
                    return tmdbBytes
                }
                continue
            }

            if (TvArtworkHttp.canUsePooledClient(candidate) && resolveEmbyImageHeaders(a.asActivity(), candidate).isEmpty()) {
                val pooled = tryPooledFetch(
                    a = a,
                    candidate = candidate,
                    candHost = host,
                    sourceHeaders = source.headers,
                    hasExplicitReferer = hasExplicitReferer,
                    hasCustomUa = hasCustomUa,
                    primaryUa = primaryUa,
                    connectMs = connectMs,
                    readMs = readMs,
                    maxBytes = maxBytes,
                )
                if (pooled.bytes != null) return pooled.bytes
                if (pooled.terminalError != null) {
                    lastError = pooled.terminalError
                    continue
                }
            }

            for (attempt in 0 until 2) {
                val retry403 = attempt == 1
                try {
                    var currentUrl = candidate
                    var statusCode = 0
                    var bodyBytes: ByteArray? = null
                    for (hop in 0 until 4) {
                        val u = URL(currentUrl)
                        val base = if (TvTmdbArtworkClient.shouldUseDohForHost(u.host)) {
                            TvTmdbArtworkClient.getTmdbOkHttpClient()
                        } else {
                            KinoHttpClient.baseClient()
                        }
                        val client = base.newBuilder()
                            .connectTimeout(maxOf(400, connectMs).toLong(), TimeUnit.MILLISECONDS)
                            .readTimeout(maxOf(500, readMs).toLong(), TimeUnit.MILLISECONDS)
                            .followRedirects(false)
                            .followSslRedirects(false)
                            .build()
                        val merged = ProxyAddress.requestHeaders(currentUrl, source.headers)
                        val headers = LinkedHashMap<String, String>(merged)
                        headers["Accept"] = "image/webp,image/png,image/jpeg,*/*;q=0.8"
                        headers.putAll(resolveEmbyImageHeaders(a.asActivity(), currentUrl))
                        if (!retry403) {
                            applyArtworkHeaders(headers, currentUrl, merged)
                        } else if (!hasExplicitReferer) {
                            headers["Referer"] = "${u.protocol}://${u.host}/"
                        }
                        val ua = if (retry403 && !hasCustomUa) Cms.USER_AGENT else primaryUa
                        if (!hasCustomUa && ua != null) headers["User-Agent"] = ua

                        val resp = KinoHttpClient.getWithClient(
                            client = client,
                            url = currentUrl,
                            headers = headers,
                            maxBytes = maxBytes,
                            includeErrorBody = false,
                            throwOnOverflow = true,
                            useCanonicalCacheUrl = true,
                        )
                        statusCode = resp.code
                        if (statusCode in 300..399 && statusCode != 304) {
                            val loc = resp.location.trim()
                            if (loc.isEmpty()) break
                            currentUrl = Cms.normalizeHttp(URL(u, loc).toString())
                            continue
                        }
                        if (statusCode in 200..299) bodyBytes = resp.body
                        break
                    }
                    if (statusCode == 403 && !retry403 && !hasExplicitReferer) continue
                    if (statusCode == 404 || statusCode == 410) {
                        ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS)
                        lastError = Cms.HttpStatusException(statusCode)
                        break
                    }
                    if (statusCode !in 200..299) {
                        lastError = Cms.HttpStatusException(statusCode)
                        break
                    }
                    if (bodyBytes != null && ImageLoader.isDecodablePosterBytes(bodyBytes)) {
                        ImageLoader.writeDiskCachedPoster(a, candidate, bodyBytes)
                        return bodyBytes
                    }
                    break
                } catch (e: Exception) {
                    lastError = e
                    val isNetErr = e is UnknownHostException ||
                        e is ConnectException ||
                        e is SocketTimeoutException ||
                        e is SSLException
                    if (isNetErr && host.isNotEmpty()) {
                        if (TvTmdbArtworkClient.shouldUseDohForHost(host)) {
                            TvTmdbArtworkClient.markLastHostIpFailed(host)
                            if (attempt == 0) continue
                        } else if (e !is SocketTimeoutException) {
                            ImageLoader.recordNegativeHost(host, ImageLoader.NEGATIVE_HOST_TTL_MS)
                        }
                    }
                    break
                }
            }
        }
        if (lastError != null) throw lastError
        return null
    }

    private class PooledAttempt(val bytes: ByteArray?, val terminalError: Exception?)

    private fun tryPooledFetch(
        a: KinoAppHost,
        candidate: String,
        candHost: String,
        sourceHeaders: Map<String, String>?,
        hasExplicitReferer: Boolean,
        hasCustomUa: Boolean,
        primaryUa: String?,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int,
    ): PooledAttempt {
        val headers = LinkedHashMap<String, String>(ProxyAddress.requestHeaders(candidate, sourceHeaders ?: emptyMap()))
        headers["Accept"] = "image/webp,image/png,image/jpeg,*/*;q=0.8"
        if (!hasExplicitReferer) {
            val ref = defaultArtworkReferer(candidate)
            if (ref.isNotEmpty()) headers["Referer"] = ref
        }
        if (!hasCustomUa && primaryUa != null) headers["User-Agent"] = primaryUa

        val first = TvArtworkHttp.getBytesWithStatus(candidate, headers, connectMs, readMs, maxBytes)
        if (first != null && first.code in 200..299 && first.bytes != null && ImageLoader.isDecodablePosterBytes(first.bytes)) {
            ImageLoader.clearNegativeHostStrikes(candHost)
            ImageLoader.writeDiskCachedPoster(a, candidate, first.bytes)
            return PooledAttempt(first.bytes, null)
        }
        if (first != null && first.code == 403 && !hasExplicitReferer) {
            try {
                val u = URL(candidate)
                val retryHeaders = LinkedHashMap(headers)
                retryHeaders["Referer"] = "${u.protocol}://${u.host}/"
                if (!hasCustomUa) retryHeaders["User-Agent"] = Cms.USER_AGENT
                val retry = TvArtworkHttp.getBytesWithStatus(candidate, retryHeaders, connectMs, readMs, maxBytes)
                if (retry != null && retry.code in 200..299 && retry.bytes != null && ImageLoader.isDecodablePosterBytes(retry.bytes)) {
                    ImageLoader.clearNegativeHostStrikes(candHost)
                    ImageLoader.writeDiskCachedPoster(a, candidate, retry.bytes)
                    return PooledAttempt(retry.bytes, null)
                }
                if (retry != null && (retry.code == 404 || retry.code == 410)) {
                    ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS)
                    return PooledAttempt(null, Cms.HttpStatusException(retry.code))
                }
            } catch (_: Exception) {
            }
        }
        if (first != null && (first.code == 404 || first.code == 410)) {
            ImageLoader.recordNegativeUrl(candidate, ImageLoader.NEGATIVE_URL_TTL_MS)
            return PooledAttempt(null, Cms.HttpStatusException(first.code))
        }
        return PooledAttempt(null, null)
    }

    @JvmStatic
    fun upgradePosterUrl(rawUrl: String?, detail: Boolean): String = upgradePosterUrl(rawUrl, detail, false)

    @JvmStatic
    fun upgradePosterUrl(rawUrl: String?, detail: Boolean, landscape: Boolean): String {
        if (rawUrl.isNullOrEmpty()) return ""
        var url = rawUrl
        if (url.contains("doubanio.com")) {
            val signed = url.contains("qnmob") && url.contains("-sign.doubanio.com")
            if (!signed) {
                url = url.replace("img9.doubanio.com", "img3.doubanio.com")
                url = DOUBAN_IMG_HOST_RX.matcher(url).replaceAll("https://img1.doubanio.com/")
                val qIdx = url.indexOf('?')
                if (qIdx > 0 && url.substring(0, qIdx).endsWith(".jpg")) url = url.substring(0, qIdx)
            }
            if (detail || landscape) {
                url = url
                    .replace("/s_ratio_poster/", "/l_ratio_poster/")
                    .replace("/m_ratio_poster/", "/l_ratio_poster/")
                    .replace("/view/photo/spic/", "/view/photo/lpic/")
                    .replace("/view/photo/mpic/", "/view/photo/lpic/")
                    .replace("/view/photo/sqxs/", "/view/photo/l/")
                    .replace("/view/photo/raw/", "/view/photo/l/")
                    .replace("/view/photo/s/", "/view/photo/l/")
                    .replace("/view/photo/m/", "/view/photo/l/")
                    .replace("/view/photo/large/", "/view/photo/l/")
                if (!signed && url.endsWith(".webp")) url = "${url.substring(0, url.length - 5)}.jpg"
            } else {
                url = url
                    .replace("/s_ratio_poster/", "/m_ratio_poster/")
                    .replace("/view/photo/spic/", "/view/photo/mpic/")
            }
        }
        if (url.contains("/t/p/")) {
            val target = when {
                landscape && detail -> "/t/p/original/"
                landscape -> "/t/p/w1280/"
                else -> "/t/p/w780/"
            }
            url = url
                .replace("/t/p/w185/", target)
                .replace("/t/p/w300/", target)
                .replace("/t/p/w342/", target)
                .replace("/t/p/w500/", target)
            if (landscape) url = url.replace("/t/p/w780/", target)
        }
        if (detail || landscape) {
            if (url.contains("lain.bgm.tv") || url.contains("bgm.tv/pic/cover/")) {
                url = url
                    .replace("/pic/cover/c/", "/pic/cover/l/")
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
            lower.contains("doubanio.com") || lower.contains("douban.com") -> "https://movie.douban.com/"
            lower.contains("hdslb.com") || lower.contains("biliimg.com") || lower.contains("bilibili.com") -> "https://www.bilibili.com/"
            lower.contains("bcebos.com") || lower.contains("baidu.com") -> "https://baike.baidu.com/"
            lower.contains("bgm.tv") || lower.contains("bangumi.tv") -> "https://bgm.tv/"
            lower.contains("bing.net") || lower.contains("bing.com") -> "https://cn.bing.com/"
            lower.contains("qpic.cn") || lower.contains("gtimg.cn") -> "https://v.qq.com/"
            lower.contains("ykimg.com") || lower.contains("alicdn.com") ||
                lower.contains("iqiyipic.com") || lower.contains("qiyipic.com") ||
                lower.contains("mgtv.com") || lower.contains("hitv.com") -> {
                try {
                    val h = URL(url).host
                    if (!h.isNullOrBlank()) "https://$h/" else ""
                } catch (_: Exception) {
                    ""
                }
            }
            lower.contains("sinaimg.cn") -> "https://weibo.com/"
            else -> ""
        }
    }

    @JvmStatic
    fun applyArtworkHeaders(headers: MutableMap<String, String>, url: String?, existing: Map<String, String>?) {
        if (ImageLoader.hasHeaderIgnoreCase(existing, "Referer")) return
        val ref = defaultArtworkReferer(url)
        if (ref.isNotEmpty()) headers["Referer"] = ref
    }

    @JvmStatic
    fun createAtmosphere(a: KinoAppHost): View = Atmosphere(a)

    @JvmStatic
    fun clearWallpaperCache() {
        Atmosphere.clearCache()
    }

    internal class Atmosphere(private val host: KinoAppHost) : View(host.asActivity()) {
        companion object {
            private val WALLPAPER_LOCK = Any()
            private var cachedKey = ""
            private var cachedBitmap: Bitmap? = null

            @JvmStatic
            fun clearCache() {
                synchronized(WALLPAPER_LOCK) {
                    cachedKey = ""
                    cachedBitmap = null
                }
            }

            private fun getCached(key: String): Bitmap? = synchronized(WALLPAPER_LOCK) {
                val bmp = cachedBitmap
                if (key == cachedKey && bmp != null && !bmp.isRecycled) bmp else null
            }

            private fun putCached(key: String, bmp: Bitmap) {
                synchronized(WALLPAPER_LOCK) {
                    cachedKey = key
                    cachedBitmap = bmp
                }
            }
        }

        @JvmField val a: KinoAppHost = host
        @JvmField val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        @JvmField var wallpaper: Bitmap? = null
        @JvmField var decodeSerial: Int = 0
        @JvmField var detached: Boolean = false
        private val dstRect = RectF()

        init {
            reloadWallpaper()
        }

        fun reloadWallpaper() {
            val serial = ++decodeSerial
            val enabled = if (a.isTvMode()) {
                HomeAmbient.effectiveBgMode(a) == Prefs.BG_MODE_WALLPAPER
            } else {
                a.hostPrefs.getBoolean(Prefs.WALLPAPER_ENABLED, false)
            }
            if (!enabled) {
                wallpaper = null
                invalidate()
                return
            }
            val file = File(a.asActivity().filesDir, "wallpaper.jpg")
            if (!file.exists()) {
                wallpaper = null
                clearCache()
                invalidate()
                return
            }
            val targetW = max(640, min(1920, a.hostWindowWidth()))
            val targetH = max(360, min(1080, a.hostWindowHeight()))
            val revKey = "${file.absolutePath}|${file.lastModified()}|${file.length()}|${targetW}x${targetH}"
            getCached(revKey)?.let {
                wallpaper = it
                invalidate()
                return
            }
            wallpaper = null
            invalidate()
            a.workerExecutor.execute {
                val decoded = decodeSampledWallpaper(file, targetW, targetH)
                if (decoded != null && !decoded.isRecycled) putCached(revKey, decoded)
                a.uiHandler.post {
                    if (detached || serial != decodeSerial || !a.isHostAlive() ||
                        (decoded != null && decoded.isRecycled)
                    ) {
                        return@post
                    }
                    wallpaper = decoded
                    invalidate()
                }
            }
        }

        private fun decodeSampledWallpaper(file: File, targetW: Int, targetH: Int): Bitmap? = try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var sample = 1
                while ((bounds.outWidth / (sample * 2)) >= targetW && (bounds.outHeight / (sample * 2)) >= targetH) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    },
                )
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(0xFF0E0E11.toInt())
            val bmp = wallpaper ?: return
            if (bmp.isRecycled) return
            val scale = max(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            dstRect.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
            canvas.drawBitmap(bmp, null, dstRect, paint)
            val dim = Prefs.clampWallpaperDim(a.hostPrefs.getInt(Prefs.WALLPAPER_DIM, 60))
            canvas.drawColor(Color.argb((255 * dim / 100f).roundToInt(), 0, 0, 0))
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            detached = true
            decodeSerial++
            wallpaper = null
        }
    }
}
