// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoAppHost

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import com.poixtig.kino.glass.GlassworkSurface
import com.poixtig.kino.core.KinoBitmapPool
import com.poixtig.kino.core.KinoImageBudget
import com.poixtig.kino.core.KinoPosterPipeline
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.net.URI
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Bounded asynchronous poster/artwork loader, memory cache trimming, and background atmosphere
 * rendering extracted from host activity.
 */
internal object ImageLoader {
    private const val TAG_BIND_TOKEN = 0x5f494d42 // "IMB"
    private const val TAG_SCOPE_TOKEN = 0x5f494d53 // "IMS"
    private const val TAG_INFLIGHT_KEY = 0x5f494d4b // "IMK"

    private val NEXT_BIND_TOKEN = AtomicInteger(1)
    private val NEXT_SCOPE_TOKEN = AtomicInteger(1)
    private val CANCELLED_SCOPES: MutableSet<Int> =
        Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())

    private class Waiter {
        val viewRef: WeakReference<ImageView>?
        val ownerToken: Any?
        val callback: BitmapCallback?
        val bindToken: Int
        val scopeToken: Int
        val ticket: Int

        constructor(view: ImageView, bindToken: Int, scopeToken: Int) {
            this.viewRef = WeakReference(view)
            this.ownerToken = null
            this.callback = null
            this.bindToken = bindToken
            this.scopeToken = scopeToken
            this.ticket = 0
        }

        constructor(
            ownerToken: Any?,
            callback: BitmapCallback?,
            bindToken: Int,
            scopeToken: Int,
            ticket: Int,
        ) {
            this.viewRef = null
            this.ownerToken = ownerToken
            this.callback = callback
            this.bindToken = bindToken
            this.scopeToken = scopeToken
            this.ticket = ticket
        }

        fun isDead(): Boolean = callback == null && (viewRef == null || viewRef.get() == null)
    }

    private class InFlightEntry {
        val waiters: MutableList<Waiter> = ArrayList(2)
        @Volatile var future: Future<*>? = null
    }

    private val IN_FLIGHT: MutableMap<String, InFlightEntry> = HashMap()
    private val OWNER_BIND_TOKENS: WeakHashMap<Any, Int> = WeakHashMap()
    private val LAST_CACHE_KEY_BY_URL = LruCache<String, String>(512)
    private val POSTER_DISK_INDEX = ConcurrentHashMap<String, Long>()
    @Volatile private var posterDiskIndexReady = false
    private val posterDiskIndexScheduled = AtomicBoolean(false)
    private val NEGATIVE_HOST_UNTIL_MS = ConcurrentHashMap<String, Long>()
    private val NEGATIVE_HOST_STRIKES = ConcurrentHashMap<String, Int>()
    private val NEGATIVE_URL_UNTIL_MS = ConcurrentHashMap<String, Long>()
    private const val DISK_FRESH_MS = 7L * 24 * 3600 * 1000L
    internal const val NEGATIVE_HOST_TTL_MS = 45_000L
    internal const val NEGATIVE_URL_TTL_MS = 60_000L
    private val DISK_DECODE_POOL: ExecutorService = createDiskDecodePool()

    private fun createDiskDecodePool(): ExecutorService =
        KinoExecutors.newThreadPool(
            namePrefix = "artwork-disk",
            coreThreads = 4,
            maxThreads = 4,
            keepAliveSeconds = 20L,
            numbered = false,
        )

    @JvmStatic
    fun ensureArtworkPoolCapacity(pool: ExecutorService?) {
        val tpe = pool as? ThreadPoolExecutor ?: return
        try {
            if (tpe.maximumPoolSize < 14) {
                tpe.maximumPoolSize = 14
            }
            if (tpe.corePoolSize < 10) {
                tpe.corePoolSize = 10
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun prewarmDiskIndexAsync(context: Context?) {
        ensurePosterDiskIndexAsync(context)
    }

    private fun ensurePosterDiskIndexAsync(context: Context?) {
        if (context == null || posterDiskIndexReady) return
        if (!posterDiskIndexScheduled.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        try {
            KinoPosterPipeline.launchDiskIndexPrewarm {
                try {
                    val dir = File(appCtx.cacheDir, "posters_v2")
                    val files = dir.listFiles()
                    if (files != null) {
                        val now = System.currentTimeMillis()
                        for (f in files) {
                            if (!f.isFile) continue
                            val len = f.length()
                            val mod = f.lastModified()
                            if (len > 128 && len <= 8 * 1024 * 1024 && (now - mod) <= DISK_FRESH_MS) {
                                POSTER_DISK_INDEX[f.name] = mod
                            }
                        }
                    }
                    posterDiskIndexReady = true
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun isNegativeHost(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val key = host.lowercase(Locale.ROOT)
        val until = NEGATIVE_HOST_UNTIL_MS[key] ?: return false
        if (until > System.currentTimeMillis()) return true
        NEGATIVE_HOST_UNTIL_MS.remove(key, until)
        return false
    }

    @JvmStatic
    fun recordNegativeHost(host: String?, ttlMs: Long) {
        if (host.isNullOrEmpty()) return
        val key = host.lowercase(Locale.ROOT)
        if (NEGATIVE_HOST_STRIKES.size >= 256) NEGATIVE_HOST_STRIKES.clear()
        val strikes = (NEGATIVE_HOST_STRIKES[key] ?: 0) + 1
        NEGATIVE_HOST_STRIKES[key] = strikes
        if (strikes < 3) return
        NEGATIVE_HOST_STRIKES.remove(key)
        if (NEGATIVE_HOST_UNTIL_MS.size >= 256) NEGATIVE_HOST_UNTIL_MS.clear()
        NEGATIVE_HOST_UNTIL_MS[key] = System.currentTimeMillis() + ttlMs
    }

    @JvmStatic
    fun clearNegativeHostStrikes(host: String?) {
        if (host.isNullOrEmpty()) return
        NEGATIVE_HOST_STRIKES.remove(host.lowercase(Locale.ROOT))
    }

    @JvmStatic
    fun isNegativeUrl(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val until = NEGATIVE_URL_UNTIL_MS[url] ?: return false
        if (until > System.currentTimeMillis()) return true
        NEGATIVE_URL_UNTIL_MS.remove(url, until)
        return false
    }

    @JvmStatic
    fun recordNegativeUrl(url: String?, ttlMs: Long) {
        if (url.isNullOrEmpty()) return
        if (NEGATIVE_URL_UNTIL_MS.size >= 256) NEGATIVE_URL_UNTIL_MS.clear()
        NEGATIVE_URL_UNTIL_MS[url] = System.currentTimeMillis() + ttlMs
    }

    private fun putCachedBitmap(a: KinoAppHost?, normalizedUrl: String?, key: String?, bitmap: Bitmap?) {
        if (a == null) return
        putCachedBitmap(a.bitmapCache, normalizedUrl, key, bitmap)
    }

    @JvmStatic
    fun putCachedBitmap(
        images: LruCache<String, Bitmap>?,
        normalizedUrl: String?,
        key: String?,
        bitmap: Bitmap?,
    ) {
        if (images == null || key == null || bitmap == null) return
        images.put(key, bitmap)
        if (!normalizedUrl.isNullOrEmpty()) {
            LAST_CACHE_KEY_BY_URL.put(normalizedUrl, key)
        }
    }

    @JvmStatic
    fun newScope(): Int {
        var token = NEXT_SCOPE_TOKEN.incrementAndGet()
        if (token <= 0) {
            NEXT_SCOPE_TOKEN.set(1)
            token = NEXT_SCOPE_TOKEN.incrementAndGet()
        }
        return token
    }

    @JvmStatic
    fun isScopeCancelled(scopeToken: Int): Boolean =
        scopeToken != 0 && CANCELLED_SCOPES.contains(scopeToken)

    @JvmStatic
    fun inFlightCount(): Int = synchronized(IN_FLIGHT) { IN_FLIGHT.size }

    @JvmStatic
    fun unbind(image: ImageView?) {
        if (image == null) return
        val keyObj = image.getTag(TAG_INFLIGHT_KEY)
        image.tag = null
        image.setTag(TAG_BIND_TOKEN, null)
        image.setTag(TAG_SCOPE_TOKEN, null)
        image.setTag(TAG_INFLIGHT_KEY, null)
        try {
            image.setImageDrawable(null)
        } catch (_: Throwable) {
        }
        if (keyObj is String) {
            var cancelFuture: Future<*>? = null
            synchronized(IN_FLIGHT) {
                val entry = IN_FLIGHT[keyObj]
                if (entry != null) {
                    val it = entry.waiters.iterator()
                    while (it.hasNext()) {
                        val w = it.next()
                        if (w.isDead() || (w.viewRef != null && w.viewRef.get() === image)) {
                            it.remove()
                        }
                    }
                    if (entry.waiters.isEmpty()) {
                        IN_FLIGHT.remove(keyObj)
                        cancelFuture = entry.future
                    }
                }
            }
            cancelFuture?.cancel(true)
        }
    }

    /**
     * Unsubscribes a reusable Canvas/callback target (such as a recycled search poster card) from
     * any queued or in-flight [loadPosterBitmap] request, cancelling the underlying task if it was
     * the last active subscriber.
     */
    @JvmStatic
    fun unbindBitmapTarget(ownerToken: Any?) {
        unbindBitmapTarget(null, ownerToken)
    }

    @JvmStatic
    fun unbindBitmapTarget(a: KinoAppHost?, ownerToken: Any?) {
        if (ownerToken == null) return
        val toCancel = ArrayList<Future<*>>()
        synchronized(IN_FLIGHT) {
            OWNER_BIND_TOKENS.remove(ownerToken)
            val it = IN_FLIGHT.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next().value
                val wit = entry.waiters.iterator()
                while (wit.hasNext()) {
                    val w = wit.next()
                    if (w.isDead() || w.ownerToken === ownerToken) {
                        wit.remove()
                    }
                }
                if (entry.waiters.isEmpty()) {
                    entry.future?.let { toCancel.add(it) }
                    it.remove()
                }
            }
        }
        for (f in toCancel) f.cancel(true)
        if (a != null && toCancel.isNotEmpty()) {
            pruneFinishedArtworkRequests(a)
        }
    }

    private fun pruneFinishedArtworkRequests(a: KinoAppHost) {
        val it = a.artworkRequestList.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.isDone || f.isCancelled) it.remove()
        }
        (a.artworkExecutor as? ThreadPoolExecutor)?.purge()
    }

    private fun hasActiveWaiters(key: String, owned: InFlightEntry, currentGeneration: Int): Boolean {
        synchronized(IN_FLIGHT) {
            if (IN_FLIGHT[key] !== owned) return false
            val it = owned.waiters.iterator()
            while (it.hasNext()) {
                val w = it.next()
                if (w.isDead() ||
                    isScopeCancelled(w.scopeToken) ||
                    (w.ticket != 0 && w.ticket != currentGeneration)
                ) {
                    it.remove()
                    continue
                }
                if (w.callback != null && w.ownerToken != null) {
                    val curBind = OWNER_BIND_TOKENS[w.ownerToken]
                    if (curBind == null || curBind != w.bindToken) {
                        it.remove()
                    }
                }
            }
            if (owned.waiters.isEmpty()) {
                IN_FLIGHT.remove(key)
                return false
            }
            return true
        }
    }

    private fun isBitmapWaiterStillValid(waiter: Waiter?, currentGeneration: Int): Boolean {
        if (waiter == null || waiter.callback == null) return false
        if (isScopeCancelled(waiter.scopeToken)) return false
        if (waiter.ticket != 0 && waiter.ticket != currentGeneration) return false
        if (waiter.ownerToken != null) {
            synchronized(IN_FLIGHT) {
                val curBind = OWNER_BIND_TOKENS[waiter.ownerToken]
                if (curBind == null || curBind != waiter.bindToken) return false
            }
        }
        return true
    }

    @JvmStatic
    fun cancelScope(a: KinoAppHost?, scopeToken: Int) {
        if (scopeToken == 0) return
        KinoPosterPipeline.cancelScope(scopeToken)
        if (CANCELLED_SCOPES.size > 128) CANCELLED_SCOPES.clear()
        CANCELLED_SCOPES.add(scopeToken)
        val toCancel = ArrayList<Future<*>>()
        synchronized(IN_FLIGHT) {
            val it = IN_FLIGHT.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next().value
                val wit = entry.waiters.iterator()
                while (wit.hasNext()) {
                    val w = wit.next()
                    if (w.isDead() || w.scopeToken == scopeToken) {
                        if (w.ownerToken != null) {
                            val curBind = OWNER_BIND_TOKENS[w.ownerToken]
                            if (curBind != null && curBind == w.bindToken) {
                                OWNER_BIND_TOKENS.remove(w.ownerToken)
                            }
                        }
                        wit.remove()
                    }
                }
                if (entry.waiters.isEmpty()) {
                    entry.future?.let { toCancel.add(it) }
                    it.remove()
                }
            }
        }
        for (f in toCancel) f.cancel(true)
        if (a != null) {
            pruneFinishedArtworkRequests(a)
        }
    }

    @JvmStatic
    fun cancel(a: KinoAppHost) {
        KinoPosterPipeline.cancelAll()
        synchronized(IN_FLIGHT) {
            IN_FLIGHT.clear()
            OWNER_BIND_TOKENS.clear()
        }
        for (request in a.artworkRequestList) request.cancel(true)
        a.artworkRequestList.clear()
        (a.artworkExecutor as? ThreadPoolExecutor)?.purge()
    }

    @JvmStatic
    fun clampTvDecodeWidth(requestedWidth: Int, highRes: Boolean): Int {
        val maxW = if (highRes) {
            if (Runtime.getRuntime().maxMemory() <= 256L * 1024L * 1024L) 1280 else 1920
        } else {
            720
        }
        return if (requestedWidth <= 0) maxW else min(requestedWidth, maxW)
    }

    @JvmStatic
    fun clampTvDecodeHeight(requestedHeight: Int, highRes: Boolean): Int {
        val maxH = if (highRes) {
            if (Runtime.getRuntime().maxMemory() <= 256L * 1024L * 1024L) 720 else 1080
        } else {
            1080
        }
        return if (requestedHeight <= 0) maxH else min(requestedHeight, maxH)
    }

    @JvmStatic
    fun trimMemory(a: KinoAppHost, level: Int) {
        val images = a.bitmapCache ?: return
        val target = KinoImageBudget.trimTargetBytes(images.maxSize(), level)
        if (target == 0) {
            images.evictAll()
            LAST_CACHE_KEY_BY_URL.evictAll()
            KinoBitmapPool.clear()
            clearWallpaperCache()
        } else if (target > 0) {
            UiCompat.trimCache(images, target)
            KinoBitmapPool.clear()
        }
    }

    @JvmStatic
    fun isLocalArtworkAddress(address: String?): Boolean {
        if (address == null) return false
        val lower = address.trim().lowercase(Locale.ROOT)
        return lower.startsWith("file:/") || lower.startsWith("content://")
    }

    private fun isPreLayoutCardCacheKey(cacheKey: String?): Boolean {
        if (cacheKey == null || cacheKey.endsWith("|detail")) return false
        val defW = ImageDecodePolicy.targetWidth(0, false)
        val defH = ImageDecodePolicy.targetHeight(0, false)
        return cacheKey.contains("|${defW}x${defH}|")
    }

    private fun isReasonablePosterReuse(
        a: KinoAppHost?,
        bmp: Bitmap?,
        targetW: Int,
        targetH: Int,
        sourceKey: String? = null,
    ): Boolean = isReasonablePosterReuse(a != null && a.isTvMode(), bmp, targetW, targetH, sourceKey)

    @JvmStatic
    fun isReasonablePosterReuse(
        isTvDevice: Boolean,
        bmp: Bitmap?,
        targetW: Int,
        targetH: Int,
        sourceKey: String?,
    ): Boolean {
        if (bmp == null || bmp.isRecycled) return false
        if (targetW <= 0 || targetH <= 0) return true
        val bw = bmp.width
        val bh = bmp.height
        if (bw <= 0 || bh <= 0) return false
        // Reject tiny thumbnails (e.g. 100x150) for larger targets (e.g. 600x900 or 240x350)
        if (bw.toLong() * 10L < targetW.toLong() * 6L || bh.toLong() * 10L < targetH.toLong() * 6L) {
            return false
        }
        val preLayoutCard = isPreLayoutCardCacheKey(sourceKey)
        val maxNum = if (preLayoutCard) 315L else 260L
        if (bw.toLong() * 100L > targetW.toLong() * maxNum ||
            bh.toLong() * 100L > targetH.toLong() * maxNum
        ) {
            return false
        }
        if (isTvDevice &&
            bmp.config == Bitmap.Config.ARGB_8888 &&
            bw.toLong() * bh.toLong() * 4L > targetW.toLong() * targetH.toLong() * 3L
        ) {
            return false
        }
        return true
    }

    private fun downscaleTvCardPosterIfOversized(
        a: KinoAppHost?,
        decoded: Bitmap?,
        targetW: Int,
        targetH: Int,
    ): Bitmap? {
        if (a == null) return decoded
        return downscaleTvCardPosterIfOversized(true, decoded, targetW, targetH)
    }

    @JvmStatic
    fun downscaleTvCardPosterIfOversized(
        tvDevice: Boolean,
        decoded: Bitmap?,
        targetW: Int,
        targetH: Int,
    ): Bitmap? {
        if (!tvDevice || decoded == null || decoded.isRecycled) return decoded
        if (targetW <= 0 || targetH <= 0) return decoded
        val bw = decoded.width
        val bh = decoded.height
        if (bw <= (targetW * 1.15f).roundToInt() && bh <= (targetH * 1.15f).roundToInt()) {
            return decoded
        }
        val scale = max(targetW.toFloat() / bw, targetH.toFloat() / bh)
        if (scale >= 0.95f || scale <= 0f) return decoded
        val outW = max(1, (bw * scale).roundToInt())
        val outH = max(1, (bh * scale).roundToInt())
        return try {
            val scaled = Bitmap.createBitmap(outW, outH, Bitmap.Config.RGB_565)
            val c = Canvas(scaled)
            val p = Paint(Paint.FILTER_BITMAP_FLAG)
            c.drawBitmap(decoded, null, RectF(0f, 0f, outW.toFloat(), outH.toFloat()), p)
            KinoBitmapPool.recycleOrPool(decoded)
            scaled
        } catch (_: Throwable) {
            decoded
        }
    }

    @JvmStatic
    fun cachedPosterBitmap(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (a == null || a.bitmapCache == null) return null
        return cachedPosterBitmapFromCache(
            a.bitmapCache,
            a.isTvMode(),
            address,
            targetWidth,
            targetHeight,
        )
    }

    @JvmStatic
    fun cachedPosterBitmapFromCache(
        images: LruCache<String, Bitmap>?,
        isTvDevice: Boolean,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
    ): Bitmap? {
        if (images == null || address.isNullOrEmpty()) return null
        val normalized = normalizeArtworkAddress(address)
        if (!Cms.isHttp(normalized) && !isLocalArtworkAddress(normalized)) {
            return null
        }
        val w = ImageDecodePolicy.targetWidth(targetWidth, false)
        val h = ImageDecodePolicy.targetHeight(targetHeight, false)
        val key = ImageDecodePolicy.cacheKey(normalized, w, h, true, false)
        val bmp = images.get(key)
        if (bmp != null && !bmp.isRecycled) return bmp
        val fallback = images.get(normalized)
        if (isReasonablePosterReuse(isTvDevice, fallback, w, h, normalized)) return fallback
        val defW = ImageDecodePolicy.targetWidth(0, false)
        val defH = ImageDecodePolicy.targetHeight(0, false)
        if (defW != w || defH != h) {
            val defKey = ImageDecodePolicy.cacheKey(normalized, defW, defH, true, false)
            val defBmp = images.get(defKey)
            if (isReasonablePosterReuse(isTvDevice, defBmp, w, h, defKey)) return defBmp
        }
        val lastKey = LAST_CACHE_KEY_BY_URL.get(normalized)
        if (lastKey != null && lastKey != key) {
            val reuse = images.get(lastKey)
            if (isReasonablePosterReuse(isTvDevice, reuse, w, h, lastKey)) return reuse
        }
        return null
    }

    /**
     * Decodes an already disk-cached or local poster into the in-memory [LruCache] on the
     * background artwork pool without initiating any network I/O, so opening History after
     * idle/cold start hits RAM immediately with zero layout or network wait.
     */
    @JvmStatic
    fun preloadDiskCachedPoster(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
    ) {
        if (a == null || a.bitmapCache == null || a.artworkExecutor == null || address == null) return
        ensureArtworkPoolCapacity(a.artworkExecutor)
        ensurePosterDiskIndexAsync(a.asActivity())
        val normalized = normalizeArtworkAddress(address)
        val isLocal = isLocalArtworkAddress(normalized)
        if (!Cms.isHttp(normalized) && !isLocal) return
        if (cachedPosterBitmap(a, normalized, targetWidth, targetHeight) != null) return
        val width = ImageDecodePolicy.targetWidth(targetWidth, false)
        val height = ImageDecodePolicy.targetHeight(targetHeight, false)
        val key = ImageDecodePolicy.cacheKey(normalized, width, height, true, false)
        val expectedGen = a.hostGeneration
        try {
            val req =
                RequestScope.submit(a.artworkExecutor) {
                    if (!a.isHostAlive() || a.bitmapCache == null || a.hostGeneration != expectedGen) {
                        return@submit
                    }
                    if (a.bitmapCache.get(key) != null) return@submit
                    try {
                        val bytes: ByteArray? =
                            if (isLocal) {
                                readLocalArtworkBytes(a.asActivity(), normalized)
                            } else {
                                val source = Cms.imageRequest(normalized)
                                val resolvedUrl = Cms.normalizeHttp(source.url)
                                val targetUrl = upgradePosterUrl(resolvedUrl, false)
                                readDiskCachedPoster(a, targetUrl)
                                    ?: if (resolvedUrl != targetUrl) {
                                        readDiskCachedPoster(a, resolvedUrl)
                                    } else {
                                        null
                                    }
                            }
                        if (bytes == null || bytes.isEmpty() || a.hostGeneration != expectedGen) {
                            return@submit
                        }
                        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                        if (options.outWidth <= 0 || options.outHeight <= 0) return@submit
                        options.inSampleSize =
                            ImageDecodePolicy.sample(
                                options.outWidth,
                                options.outHeight,
                                width,
                                height,
                                true,
                                false,
                            )
                        if (a.isTvMode()) {
                            options.inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        options.inJustDecodeBounds = false
                        RequestScope.current()?.check()
                        var bitmap = KinoBitmapPool.decodeReusable(bytes, options)
                        bitmap = downscaleTvCardPosterIfOversized(a, bitmap, width, height)
                        if (bitmap != null) {
                            if (a.hostGeneration != expectedGen || Thread.currentThread().isInterrupted) {
                                KinoBitmapPool.recycleOrPool(bitmap)
                                return@submit
                            }
                            putCachedBitmap(a, normalized, key, bitmap)
                        }
                    } catch (_: Throwable) {
                    }
                }
            a.artworkRequestList.add(req)
        } catch (_: Throwable) {
        }
    }

    internal fun interface BitmapCallback {
        fun onBitmap(bitmap: Bitmap?)
    }

    internal fun interface FocusSizedPoster {
        fun reservesFocusPixels(): Boolean
    }

    private fun reservesFocusPixels(target: Any?): Boolean =
        target is FocusSizedPoster && target.reservesFocusPixels()

    internal interface BitmapFallbackCallback : BitmapCallback {
        fun onUnavailable()
    }

    /**
     * Lightweight off-thread poster loader for custom Canvas views (such as
     * `CatalogScreen.TvHistoryCardView` and `GlobalSearchScreen.TvSearchPosterArtView`) using
     * exact pixel target dimensions, shared `IN_FLIGHT` same-URL/same-spec coalescing, and
     * search-scope + target-owner cancellation.
     */
    @JvmStatic
    fun loadPosterBitmap(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
        ticket: Int,
        callback: BitmapCallback?,
    ) {
        loadPosterBitmap(a, address, targetWidth, targetHeight, ticket, 0, null, callback)
    }

    @JvmStatic
    fun loadPosterBitmap(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
        ticket: Int,
        scopeToken: Int,
        callback: BitmapCallback?,
    ) {
        loadPosterBitmap(a, address, targetWidth, targetHeight, ticket, scopeToken, null, callback)
    }

    @JvmStatic
    fun loadBackdropBitmap(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
        ticket: Int,
        scopeToken: Int,
        ownerToken: Any?,
        callback: BitmapCallback?,
    ) {
        loadPosterBitmapInternal(a, address, targetWidth, targetHeight, ticket, scopeToken, ownerToken, callback, true)
    }

    @JvmStatic
    fun loadPosterBitmap(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
        ticket: Int,
        scopeToken: Int,
        ownerToken: Any?,
        callback: BitmapCallback?,
    ) {
        loadPosterBitmapInternal(a, address, targetWidth, targetHeight, ticket, scopeToken, ownerToken, callback, false)
    }

    private fun loadPosterBitmapInternal(
        a: KinoAppHost?,
        address: String?,
        targetWidth: Int,
        targetHeight: Int,
        ticket: Int,
        scopeToken: Int,
        ownerToken: Any?,
        callback: BitmapCallback?,
        detail: Boolean,
    ) {
        if (ownerToken != null) {
            unbindBitmapTarget(a, ownerToken)
        }
        if (a == null || callback == null || address.isNullOrEmpty()) return
        ensureArtworkPoolCapacity(a.artworkExecutor)
        ensurePosterDiskIndexAsync(a.asActivity())
        if (isScopeCancelled(scopeToken) || (ticket != 0 && ticket != a.hostGeneration)) return
        val normalized = normalizeArtworkAddress(address)
        val baseAddr = Cms.imageRequest(normalized).url
        if (!Cms.isHttp(baseAddr) && !isLocalArtworkAddress(normalized)) {
            return
        }
        val focusSized = reservesFocusPixels(ownerToken)
        var reqW = targetWidth
        var reqH = targetHeight
        if (focusSized) {
            reqW = TvPosterCard.focusedArtPixels(reqW)
            reqH = TvPosterCard.focusedArtPixels(reqH)
        }
        val width = ImageDecodePolicy.targetWidth(reqW, detail)
        val height = ImageDecodePolicy.targetHeight(reqH, detail)
        val immediate = if (!detail) cachedPosterBitmap(a, normalized, width, height) else null
        if (immediate != null &&
            (!focusSized || (immediate.width >= width && immediate.height >= height))
        ) {
            callback.onBitmap(immediate)
            return
        }
        val key = ImageDecodePolicy.cacheKey(normalized, width, height, true, detail)
        if (detail) {
            val cachedHd = a.bitmapCache.get(key)
            if (cachedHd != null && !cachedHd.isRecycled) {
                callback.onBitmap(cachedHd)
                return
            }
        }
        val bindToken = NEXT_BIND_TOKEN.incrementAndGet()
        val selfWaiter = Waiter(ownerToken, callback, bindToken, scopeToken, ticket)
        val owned = InFlightEntry()
        synchronized(IN_FLIGHT) {
            if (isScopeCancelled(scopeToken)) return
            if (ownerToken != null) {
                OWNER_BIND_TOKENS[ownerToken] = bindToken
            }
            val existing = IN_FLIGHT[key]
            if (existing != null) {
                val it = existing.waiters.iterator()
                while (it.hasNext()) {
                    val w = it.next()
                    if (w.isDead() ||
                        isScopeCancelled(w.scopeToken) ||
                        (ownerToken != null && w.ownerToken === ownerToken)
                    ) {
                        it.remove()
                    }
                }
                if (existing.waiters.isNotEmpty()) {
                    existing.waiters.add(selfWaiter)
                    return
                }
                existing.future?.cancel(true)
                IN_FLIGHT.remove(key)
            }
            owned.waiters.add(selfWaiter)
            IN_FLIGHT[key] = owned
        }
        val preferDiskPool =
            isLocalArtworkAddress(normalized) || hasFreshDiskCachedPoster(a, normalized, false)
        val targetPool: ExecutorService = if (preferDiskPool) DISK_DECODE_POOL else a.artworkExecutor
        val request =
            RequestScope.submit(targetPool) {
                if (!hasActiveWaiters(key, owned, a.hostGeneration)) return@submit
                try {
                    val bytes: ByteArray? =
                        if (isLocalArtworkAddress(normalized)) {
                            readLocalArtworkBytes(a.asActivity(), normalized)
                        } else {
                            val source = Cms.imageRequest(normalized)
                            val resolvedUrl = Cms.normalizeHttp(source.url)
                            val targetUrl = upgradePosterUrl(resolvedUrl, detail)
                            fetchPosterBytesWithFallback(a, source, resolvedUrl, targetUrl, detail)
                        }
                    if (bytes == null || bytes.isEmpty()) return@submit
                    if (!hasActiveWaiters(key, owned, a.hostGeneration)) return@submit
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) return@submit
                    options.inSampleSize =
                        ImageDecodePolicy.sample(
                            options.outWidth,
                            options.outHeight,
                            width,
                            height,
                            true,
                            detail,
                        )
                    if (a.isTvMode() && !detail) {
                        options.inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    options.inJustDecodeBounds = false
                    RequestScope.current()?.check()
                    val decoded = KinoBitmapPool.decodeReusable(bytes, options)
                    val bitmap = if (detail) {
                        decoded ?: return@submit
                    } else {
                        downscaleTvCardPosterIfOversized(a, decoded, width, height) ?: return@submit
                    }
                    if (Thread.currentThread().isInterrupted || !hasActiveWaiters(key, owned, a.hostGeneration)) {
                        KinoBitmapPool.recycleOrPool(bitmap)
                        return@submit
                    }
                    putCachedBitmap(a, normalized, key, bitmap)
                    val targets: List<Waiter> =
                        synchronized(IN_FLIGHT) {
                            val removed = if (IN_FLIGHT[key] === owned) IN_FLIGHT.remove(key) else null
                            if (removed == null) emptyList() else ArrayList(removed.waiters)
                        }
                    if (targets.isEmpty()) return@submit
                    a.uiHandler.post {
                        if (!a.isHostAlive() || bitmap.isRecycled) return@post
                        val tv = a.isTvMode()
                        for (waiter in targets) {
                            if (waiter.callback != null) {
                                if (isBitmapWaiterStillValid(waiter, a.hostGeneration)) {
                                    waiter.callback.onBitmap(bitmap)
                                }
                            } else if (waiter.viewRef != null) {
                                val target = waiter.viewRef.get()
                                if (isTargetStillBound(target, normalized, waiter) && target != null) {
                                    applyLoadedBitmapToImageView(a, target, bitmap, tv)
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    finishFailedArtwork(a, key, owned)
                }
            }
        var cancelImmediately = false
        synchronized(IN_FLIGHT) {
            owned.future = request
            if (IN_FLIGHT[key] !== owned || owned.waiters.isEmpty()) {
                cancelImmediately = true
            }
        }
        if (cancelImmediately) {
            request.cancel(true)
            return
        }
        val it = a.artworkRequestList.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.isDone || f.isCancelled) it.remove()
        }
        a.artworkRequestList.add(request)
    }

    private fun applyLoadedBitmapToImageView(
        a: KinoAppHost,
        target: ImageView,
        bitmap: Bitmap,
        tv: Boolean,
    ) {
        target.setImageBitmap(bitmap)
        if (tv && !a.isReducedMotion && target.isAttachedToWindow && !FocusMotion.isRapidKeyRepeatActive()) {
            target.animate().cancel()
            target.alpha = 0f
            target.animate().alpha(1f).setDuration(160L).start()
        } else if (target.alpha != 1f) {
            target.animate().cancel()
            target.alpha = 1f
        }
        if (!tv) {
            GlassworkSurface.invalidateBackdrop(target)
        }
    }

    // Successful decodes already removed this entry. Report a failure only to still-bound
    // callers that explicitly requested a fallback, including those sharing the same download.
    private fun finishFailedArtwork(a: KinoAppHost, key: String, owned: InFlightEntry) {
        synchronized(IN_FLIGHT) {
            if (IN_FLIGHT[key] !== owned) return
            IN_FLIGHT.remove(key)
        }
        // After removal, new binds and cancellation can no longer mutate this entry's waiters.
        for (waiter in owned.waiters) {
            val cb = waiter.callback as? BitmapFallbackCallback ?: continue
            a.uiHandler.post {
                if (a.isHostAlive() && isBitmapWaiterStillValid(waiter, a.hostGeneration)) {
                    cb.onUnavailable()
                }
            }
        }
    }

    @JvmStatic
    @JvmOverloads
    fun poster(
        a: KinoAppHost?,
        address: String?,
        image: ImageView?,
        detail: Boolean,
        scopeToken: Int = 0,
    ) {
        if (a == null || image == null) return
        val normalized = normalizeArtworkAddress(address)
        val bindToken = NEXT_BIND_TOKEN.incrementAndGet()
        image.tag = normalized
        image.setTag(TAG_BIND_TOKEN, bindToken)
        image.setTag(TAG_SCOPE_TOKEN, scopeToken)
        image.setTag(TAG_INFLIGHT_KEY, null)
        if (isScopeCancelled(scopeToken)) return
        val baseAddr = Cms.imageRequest(normalized).url
        if (!Cms.isHttp(baseAddr) && !isLocalArtworkAddress(normalized)) {
            image.setImageDrawable(null)
            return
        }
        val cleanAddress = normalized
        ensureArtworkPoolCapacity(a.artworkExecutor)
        ensurePosterDiskIndexAsync(a.asActivity())
        val ticket = a.hostGeneration
        var rawViewW = image.width
        var rawViewH = image.height
        if (rawViewW <= 64 || rawViewH <= 64) {
            val lp = image.layoutParams
            if (lp != null) {
                if (rawViewW <= 64 && lp.width > 64) rawViewW = lp.width
                if (rawViewH <= 64 && lp.height > 64) rawViewH = lp.height
            }
        }
        val focusSized = !detail && reservesFocusPixels(image)
        if (focusSized) {
            rawViewW = TvPosterCard.focusedArtPixels(rawViewW)
            rawViewH = TvPosterCard.focusedArtPixels(rawViewH)
        }
        val initialW = ImageDecodePolicy.targetWidth(rawViewW, detail)
        val initialH = ImageDecodePolicy.targetHeight(rawViewH, detail)
        val initialCrop = image.scaleType == ImageView.ScaleType.CENTER_CROP
        val initialKey = ImageDecodePolicy.cacheKey(cleanAddress, initialW, initialH, initialCrop, detail)
        val immediate = a.bitmapCache.get(initialKey)
        if (immediate != null && !immediate.isRecycled) {
            image.animate().cancel()
            if (image.alpha != 1f) image.alpha = 1f
            image.setImageBitmap(immediate)
            return
        }
        var preview = a.bitmapCache.get(cleanAddress)
        if (preview != null && !isReasonablePosterReuse(a, preview, initialW, initialH, cleanAddress)) {
            preview = null
        }
        if ((preview == null || preview.isRecycled) && detail) {
            val gridKey =
                ImageDecodePolicy.cacheKey(
                    cleanAddress,
                    ImageDecodePolicy.targetWidth(0, false),
                    ImageDecodePolicy.targetHeight(0, false),
                    true,
                    false,
                )
            preview = a.bitmapCache.get(gridKey)
        }
        if (preview == null || preview.isRecycled) {
            val lastKey = LAST_CACHE_KEY_BY_URL.get(cleanAddress)
            if (lastKey != null && lastKey != initialKey) {
                val reuse = a.bitmapCache.get(lastKey)
                if (isReasonablePosterReuse(a, reuse, initialW, initialH, lastKey)) {
                    preview = reuse
                }
            }
        }
        if (preview != null && !preview.isRecycled) {
            image.animate().cancel()
            if (image.alpha != 1f) image.alpha = 1f
            image.setImageBitmap(preview)
            if ((!detail && !focusSized) ||
                (preview.width >= initialW && preview.height >= initialH)
            ) {
                return
            }
        }
        startPosterLoad(
            a,
            cleanAddress,
            image,
            detail,
            ticket,
            bindToken,
            scopeToken,
            initialW,
            initialH,
        )
    }

    /**
     * Loads a transparent artwork bitmap (such as an official PNG ClearLogo) strictly with
     * [Bitmap.Config.ARGB_8888], preserving alpha channel without RGB_565 downscaling, supporting
     * TMDB DoH, Emby `/Images/Primary` token headers, `posters_v2` disk/memory cache, and
     * scope/owner/ticket cancellation.
     */
    @JvmStatic
    fun loadTransparentArtworkBitmap(
        a: KinoAppHost?,
        address: String?,
        maxWidth: Int,
        maxHeight: Int,
        ticket: Int,
        scopeToken: Int,
        ownerToken: Any?,
        callback: BitmapCallback?,
    ) {
        if (ownerToken != null) {
            unbindBitmapTarget(a, ownerToken)
        }
        if (a == null || callback == null || address == null || address.trim().isEmpty()) return
        if (isScopeCancelled(scopeToken) || (ticket != 0 && ticket != a.hostGeneration)) return
        ensureArtworkPoolCapacity(a.artworkExecutor)
        ensurePosterDiskIndexAsync(a.asActivity())

        val normalized = TvTmdbArtworkClient.rewriteImageUrl(a.asActivity(), normalizeArtworkAddress(address))
        val baseAddr = Cms.imageRequest(normalized).url
        if (!Cms.isHttp(baseAddr) && !isLocalArtworkAddress(normalized)) {
            return
        }
        val boundW = max(120, min(1280, if (maxWidth > 0) maxWidth else 800))
        val boundH = max(48, min(480, if (maxHeight > 0) maxHeight else 260))
        val key = ImageDecodePolicy.cacheKey(normalized, boundW, boundH, false, true) + "|alpha"

        val cachedLogo = TvClearLogoResolver.peekCachedLogoBitmap(normalized)
        if (cachedLogo != null && !cachedLogo.isRecycled) {
            callback.onBitmap(cachedLogo)
            return
        }
        if (a.bitmapCache != null) {
            val cached = a.bitmapCache.get(key)
            if (cached != null && !cached.isRecycled) {
                callback.onBitmap(cached)
                return
            }
        }

        val bindToken = NEXT_BIND_TOKEN.incrementAndGet()
        val selfWaiter = Waiter(ownerToken, callback, bindToken, scopeToken, ticket)
        val owned = InFlightEntry()
        synchronized(IN_FLIGHT) {
            if (isScopeCancelled(scopeToken)) return
            if (ownerToken != null) {
                OWNER_BIND_TOKENS[ownerToken] = bindToken
            }
            val existing = IN_FLIGHT[key]
            if (existing != null) {
                val it = existing.waiters.iterator()
                while (it.hasNext()) {
                    val w = it.next()
                    if (w.isDead() ||
                        isScopeCancelled(w.scopeToken) ||
                        (ownerToken != null && w.ownerToken === ownerToken)
                    ) {
                        it.remove()
                    }
                }
                if (existing.waiters.isNotEmpty()) {
                    existing.waiters.add(selfWaiter)
                    return
                }
                existing.future?.cancel(true)
                IN_FLIGHT.remove(key)
            }
            owned.waiters.add(selfWaiter)
            IN_FLIGHT[key] = owned
        }

        val preferDiskPool =
            isLocalArtworkAddress(normalized) || hasFreshDiskCachedPoster(a, normalized, true)
        val targetPool: ExecutorService = if (preferDiskPool) DISK_DECODE_POOL else a.artworkExecutor
        val request =
            RequestScope.submit(targetPool) {
                if (!hasActiveWaiters(key, owned, a.hostGeneration)) return@submit
                try {
                    val bytes: ByteArray? =
                        if (isLocalArtworkAddress(normalized)) {
                            readLocalArtworkBytes(a.asActivity(), normalized)
                        } else {
                            val source = Cms.imageRequest(normalized)
                            val resolvedUrl = Cms.normalizeHttp(source.url)
                            fetchPosterBytesWithFallback(a, source, resolvedUrl, resolvedUrl, true)
                        }
                    if (bytes == null || bytes.isEmpty()) return@submit
                    if (!hasActiveWaiters(key, owned, a.hostGeneration)) return@submit
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) return@submit
                    options.inSampleSize =
                        ImageDecodePolicy.sampleTransparent(
                            options.outWidth,
                            options.outHeight,
                            boundW,
                            boundH,
                        )
                    options.inPreferredConfig = Bitmap.Config.ARGB_8888
                    options.inJustDecodeBounds = false
                    RequestScope.current()?.check()
                    var decoded = KinoBitmapPool.decodeReusable(bytes, options) ?: return@submit
                    if (!normalized.contains("tv_clearlogo_v3_") &&
                        !normalized.contains("tv_clearlogo_v4_")
                    ) {
                        val trimmed = TvClearLogoResolver.trimTransparentMarginsIfNeeded(decoded)
                        if (trimmed != null && trimmed !== decoded) {
                            KinoBitmapPool.recycleOrPool(decoded)
                            decoded = trimmed
                        }
                    }
                    val bitmap = decoded
                    if (Thread.currentThread().isInterrupted || !hasActiveWaiters(key, owned, a.hostGeneration)) {
                        KinoBitmapPool.recycleOrPool(bitmap)
                        return@submit
                    }
                    // Pre-compute dark-ink status off the main thread so ClearLogoView
                    // setBitmap() hits O(1) cache with zero UI-thread getPixels().
                    TvClearLogoResolver.isDarkInkBitmap(bitmap)
                    putCachedBitmap(a, normalized, key, bitmap)
                    val targets: List<Waiter> =
                        synchronized(IN_FLIGHT) {
                            val removed = if (IN_FLIGHT[key] === owned) IN_FLIGHT.remove(key) else null
                            if (removed == null) emptyList() else ArrayList(removed.waiters)
                        }
                    if (targets.isEmpty()) return@submit
                    a.uiHandler.post {
                        if (!a.isHostAlive() || bitmap.isRecycled) return@post
                        for (waiter in targets) {
                            if (waiter.callback != null && isBitmapWaiterStillValid(waiter, a.hostGeneration)) {
                                waiter.callback.onBitmap(bitmap)
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    finishFailedArtwork(a, key, owned)
                }
            }
        var cancelImmediately = false
        synchronized(IN_FLIGHT) {
            owned.future = request
            if (IN_FLIGHT[key] !== owned || owned.waiters.isEmpty()) {
                cancelImmediately = true
            }
        }
        if (cancelImmediately) {
            request.cancel(true)
            return
        }
        val it = a.artworkRequestList.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.isDone || f.isCancelled) it.remove()
        }
        a.artworkRequestList.add(request)
    }

    private fun readLocalArtworkBytes(context: Context?, uriStr: String?): ByteArray? {
        if (context == null || uriStr.isNullOrEmpty()) return null
        var input: InputStream? = null
        return try {
            val uri = Uri.parse(uriStr)
            if ("file".equals(uri.scheme, ignoreCase = true)) {
                var f: File? = uri.path?.takeIf { it.isNotEmpty() }?.let { File(it) }
                if (f == null || !f.exists()) {
                    try {
                        f = File(URI(uriStr))
                    } catch (_: Throwable) {
                    }
                }
                if (f == null || !f.exists() || !f.canRead() || f.length() > 16 * 1024 * 1024) {
                    return null
                }
                input = FileInputStream(f)
            } else {
                input = context.contentResolver.openInputStream(uri)
            }
            val stream = input ?: return null
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n <= 0) break
                total += n
                if (total > 16 * 1024 * 1024) return null
                bos.write(buf, 0, n)
            }
            bos.toByteArray()
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        } finally {
            if (input != null) {
                try {
                    input.close()
                } catch (_: IOException) {
                }
            }
        }
    }

    private fun isTargetStillBound(target: ImageView?, address: String, waiter: Waiter?): Boolean {
        if (target == null || waiter == null) return false
        if (isScopeCancelled(waiter.scopeToken)) return false
        if (address != target.tag) return false
        if (waiter.bindToken != target.getTag(TAG_BIND_TOKEN)) return false
        return target.isAttachedToWindow || target.parent != null
    }

    private fun startPosterLoad(
        a: KinoAppHost,
        address: String,
        image: ImageView,
        detail: Boolean,
        ticket: Int,
        bindToken: Int,
        scopeToken: Int,
        width: Int,
        height: Int,
    ) {
        if (ticket != a.hostGeneration ||
            isScopeCancelled(scopeToken) ||
            address != image.tag ||
            bindToken != image.getTag(TAG_BIND_TOKEN)
        ) {
            return
        }
        val crop = image.scaleType == ImageView.ScaleType.CENTER_CROP
        val key = ImageDecodePolicy.cacheKey(address, width, height, crop, detail)
        val cached = a.bitmapCache.get(key)
        if (cached != null && !cached.isRecycled) {
            image.animate().cancel()
            if (image.alpha != 1f) image.alpha = 1f
            image.setImageBitmap(cached)
            return
        }
        image.setTag(TAG_INFLIGHT_KEY, key)
        val selfWaiter = Waiter(image, bindToken, scopeToken)
        val owned = InFlightEntry()
        synchronized(IN_FLIGHT) {
            val existing = IN_FLIGHT[key]
            if (existing != null) {
                val it = existing.waiters.iterator()
                while (it.hasNext()) {
                    val w = it.next()
                    if (w.isDead() ||
                        isScopeCancelled(w.scopeToken) ||
                        (w.viewRef != null && w.viewRef.get() === image)
                    ) {
                        it.remove()
                    }
                }
                if (existing.waiters.isNotEmpty()) {
                    existing.waiters.add(selfWaiter)
                    return
                }
                existing.future?.cancel(true)
                IN_FLIGHT.remove(key)
            }
            owned.waiters.add(selfWaiter)
            IN_FLIGHT[key] = owned
        }
        val preferDiskPool = isLocalArtworkAddress(address) || hasFreshDiskCachedPoster(a, address, detail)
        val targetPool: ExecutorService = if (preferDiskPool) DISK_DECODE_POOL else a.artworkExecutor
        val request =
            RequestScope.submit(targetPool) {
                if (ticket != a.hostGeneration || !hasActiveWaiters(key, owned, a.hostGeneration)) {
                    synchronized(IN_FLIGHT) {
                        if (IN_FLIGHT[key] === owned) IN_FLIGHT.remove(key)
                    }
                    return@submit
                }
                try {
                    val bytes: ByteArray? =
                        if (isLocalArtworkAddress(address)) {
                            readLocalArtworkBytes(a.asActivity(), address)
                        } else {
                            val source = Cms.imageRequest(address)
                            val resolvedUrl = Cms.normalizeHttp(source.url)
                            val targetUrl = upgradePosterUrl(resolvedUrl, detail)
                            fetchPosterBytesWithFallback(a, source, resolvedUrl, targetUrl, detail)
                        }
                    if (bytes == null || bytes.isEmpty()) return@submit
                    if (ticket != a.hostGeneration || !hasActiveWaiters(key, owned, a.hostGeneration)) {
                        return@submit
                    }
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (options.outWidth <= 0 || options.outHeight <= 0) return@submit
                    options.inSampleSize =
                        ImageDecodePolicy.sample(
                            options.outWidth,
                            options.outHeight,
                            width,
                            height,
                            crop,
                            detail,
                        )
                    options.inPreferredConfig =
                        KinoImageBudget.preferredBitmapConfig(detail, a.isTvMode())
                    options.inJustDecodeBounds = false
                    RequestScope.current()?.check()
                    val decoded = KinoBitmapPool.decodeReusable(bytes, options)
                    val bitmap =
                        if (!detail) {
                            downscaleTvCardPosterIfOversized(a, decoded, width, height)
                        } else {
                            decoded
                        }
                    if (bitmap != null) {
                        if (ticket != a.hostGeneration ||
                            Thread.currentThread().isInterrupted ||
                            !hasActiveWaiters(key, owned, a.hostGeneration)
                        ) {
                            KinoBitmapPool.recycleOrPool(bitmap)
                            return@submit
                        }
                        putCachedBitmap(a, address, key, bitmap)
                        val targets: List<Waiter> =
                            synchronized(IN_FLIGHT) {
                                val removed = if (IN_FLIGHT[key] === owned) IN_FLIGHT.remove(key) else null
                                if (removed == null) {
                                    listOf(selfWaiter)
                                } else {
                                    ArrayList(removed.waiters)
                                }
                            }
                        if (targets.isEmpty()) return@submit
                        a.uiHandler.post {
                            if (ticket != a.hostGeneration || !a.isHostAlive()) return@post
                            if (bitmap.isRecycled) return@post
                            val tv = a.isTvMode()
                            for (waiter in targets) {
                                if (waiter.callback != null) {
                                    if (isBitmapWaiterStillValid(waiter, a.hostGeneration)) {
                                        waiter.callback.onBitmap(bitmap)
                                    }
                                } else if (waiter.viewRef != null) {
                                    val target = waiter.viewRef.get()
                                    if (isTargetStillBound(target, address, waiter) && target != null) {
                                        applyLoadedBitmapToImageView(a, target, bitmap, tv)
                                    }
                                }
                            }
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    finishFailedArtwork(a, key, owned)
                }
            }
        var cancelImmediately = false
        synchronized(IN_FLIGHT) {
            owned.future = request
            if (IN_FLIGHT[key] !== owned || owned.waiters.isEmpty()) {
                cancelImmediately = true
            }
        }
        if (cancelImmediately) {
            request.cancel(true)
            return
        }
        val it = a.artworkRequestList.iterator()
        while (it.hasNext()) {
            val f = it.next()
            if (f.isDone || f.isCancelled) it.remove()
        }
        a.artworkRequestList.add(request)
    }

    private fun diskCacheKeyName(url: String): String? =
        try {
            val md = MessageDigest.getInstance("SHA-256")
            val d = md.digest(url.toByteArray(Charsets.UTF_8))
            val sb = StringBuilder(36)
            for (i in 0 until 16) {
                sb.append(String.format(Locale.ROOT, "%02x", d[i].toInt() and 255))
            }
            sb.append(".img")
            sb.toString()
        } catch (_: Exception) {
            null
        }

    private fun diskCacheFile(a: KinoAppHost, url: String): File? =
        try {
            val name = diskCacheKeyName(url) ?: return null
            val dir = File(a.asActivity().cacheDir, "posters_v2")
            if (!dir.exists()) dir.mkdirs()
            File(dir, name)
        } catch (_: Exception) {
            null
        }

    @JvmStatic
    fun hasFreshDiskCachedPoster(a: KinoAppHost?, address: String?, detail: Boolean): Boolean {
        if (a == null || address.isNullOrEmpty()) return false
        try {
            ensurePosterDiskIndexAsync(a.asActivity())
            val source = Cms.imageRequest(address)
            val resolvedUrl = Cms.normalizeHttp(source.url)
            if (resolvedUrl.isNullOrEmpty()) {
                return false
            }
            val targetUrl = upgradePosterUrl(resolvedUrl, detail)
            if (isUrlDiskFresh(a, targetUrl)) return true
            if (targetUrl != resolvedUrl && isUrlDiskFresh(a, resolvedUrl)) {
                return true
            }
            if (detail) {
                val nonDetail = upgradePosterUrl(resolvedUrl, false)
                if (nonDetail != targetUrl &&
                    nonDetail != resolvedUrl &&
                    isUrlDiskFresh(a, nonDetail)
                ) {
                    return true
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun isUrlDiskFresh(a: KinoAppHost, url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        if (posterDiskIndexReady) {
            val keyName = diskCacheKeyName(url) ?: return false
            val mod = POSTER_DISK_INDEX[keyName] ?: return false
            if (System.currentTimeMillis() - mod <= DISK_FRESH_MS) {
                return true
            }
            POSTER_DISK_INDEX.remove(keyName, mod)
            return false
        }
        return isDiskFileFresh(diskCacheFile(a, url))
    }

    private fun isDiskFileFresh(f: File?): Boolean {
        if (f == null || !f.isFile) return false
        val len = f.length()
        if (len <= 128 || len > 8 * 1024 * 1024) return false
        return System.currentTimeMillis() - f.lastModified() <= DISK_FRESH_MS
    }

    @JvmStatic
    fun readDiskCachedPoster(a: KinoAppHost?, url: String?): ByteArray? =
        try {
            if (a == null || url.isNullOrEmpty()) {
                null
            } else if (posterDiskIndexReady && !isUrlDiskFresh(a, url)) {
                null
            } else {
                val f = diskCacheFile(a, url)
                if (f == null || !isDiskFileFresh(f)) {
                    null
                } else {
                    val buf = ByteArray(f.length().toInt())
                    FileInputStream(f).use { input ->
                        var off = 0
                        while (off < buf.size) {
                            val r = input.read(buf, off, buf.size - off)
                            if (r < 0) break
                            off += r
                        }
                        if (off != buf.size) return null
                    }
                    buf
                }
            }
        } catch (_: Exception) {
            null
        }

    @JvmStatic
    fun writeDiskCachedPoster(a: KinoAppHost, url: String, bytes: ByteArray) {
        try {
            val f = diskCacheFile(a, url) ?: return
            FileOutputStream(f).use { out -> out.write(bytes) }
            POSTER_DISK_INDEX[f.name] = System.currentTimeMillis()
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun normalizeArtworkAddress(raw: String?): String {
        if (raw == null) return ""
        var trimmed = raw.trim()
        if (trimmed.startsWith("//")) trimmed = "https:$trimmed"
        if (trimmed.startsWith("proxy://") ||
            trimmed.startsWith("http://127.0.0.1:") ||
            trimmed.startsWith("http://localhost:")
        ) {
            val req = Cms.imageRequest(trimmed)
            val rewritten = LocalProxy.rewrite(req.url)
            if (rewritten != req.url && req.url.length < trimmed.length) {
                return rewritten + trimmed.substring(req.url.length)
            }
            return rewritten
        }
        if (!isLocalArtworkAddress(trimmed) && trimmed.contains("img9.doubanio.com")) {
            trimmed = trimmed.replace("img9.doubanio.com", "img3.doubanio.com")
        }
        return trimmed
    }

    @JvmStatic
    fun headerValueIgnoreCase(headers: Map<String, String>?, target: String?): String? {
        if (headers == null || target == null) return null
        for ((k, v) in headers) {
            if (target.equals(k, ignoreCase = true)) {
                return v
            }
        }
        return null
    }

    @JvmStatic
    fun hasHeaderIgnoreCase(headers: Map<String, String>?, target: String?): Boolean {
        val value = headerValueIgnoreCase(headers, target)
        return value != null && value.trim().isNotEmpty()
    }

    @JvmStatic
    fun isDecodablePosterBytes(bytes: ByteArray?): Boolean {
        if (bytes == null || bytes.size <= 128) return false
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return opts.outWidth > 0 && opts.outHeight > 0
    }

    @JvmStatic
    fun deleteDiskCachedPosterQuietly(a: KinoAppHost, url: String) {
        try {
            val f = diskCacheFile(a, url)
            if (f != null) {
                POSTER_DISK_INDEX.remove(f.name)
                if (f.exists()) f.delete()
            }
        } catch (_: RuntimeException) {
        }
    }

    @JvmStatic
    fun resolveEmbyImageHeaders(context: Context?, urlStr: String?): Map<String, String> =
        ImageLoaderArtworkHttpSupport.resolveEmbyImageHeaders(context, urlStr)

    @JvmStatic
    fun toEmbyPrimaryProbeUrl(urlStr: String?): String? =
        ImageLoaderArtworkHttpSupport.toEmbyPrimaryProbeUrl(urlStr)

    @Throws(Exception::class)
    private fun fetchPosterBytesWithFallback(
        a: KinoAppHost,
        source: Cms.ImageRequest,
        resolvedUrl: String,
        targetUrl: String,
        detail: Boolean,
    ): ByteArray? =
        ImageLoaderArtworkHttpSupport.fetchPosterBytesWithFallback(
            a,
            source,
            resolvedUrl,
            targetUrl,
            detail,
        )

    @JvmStatic
    @JvmOverloads
    fun upgradePosterUrl(rawUrl: String?, detail: Boolean, landscape: Boolean = false): String =
        ImageLoaderArtworkHttpSupport.upgradePosterUrl(rawUrl, detail, landscape)

    @JvmStatic
    fun defaultArtworkReferer(url: String?): String =
        ImageLoaderArtworkHttpSupport.defaultArtworkReferer(url) ?: ""

    @JvmStatic
    fun applyArtworkHeaders(
        headers: MutableMap<String, String>,
        url: String?,
        existing: Map<String, String>?,
    ) {
        ImageLoaderArtworkHttpSupport.applyArtworkHeaders(headers, url, existing)
    }

    @JvmStatic
    fun createAtmosphere(a: KinoAppHost): View = ImageLoaderArtworkHttpSupport.createAtmosphere(a)

    @JvmStatic
    fun clearWallpaperCache() {
        ImageLoaderArtworkHttpSupport.clearWallpaperCache()
    }
}
