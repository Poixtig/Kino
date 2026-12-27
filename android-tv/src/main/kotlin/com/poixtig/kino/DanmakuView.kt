// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.poixtig.kino.DanmakuData.Comment
import com.poixtig.kino.DanmuProvider.BlockFilter
import com.poixtig.kino.DanmuProvider.DanmuItem
import com.poixtig.kino.DanmuSegmentCache.FramePacingMonitor
import com.poixtig.kino.DanmuSegmentCache.LayoutEngine
import com.poixtig.kino.DanmuSegmentCache.SmoothClock
import com.poixtig.kino.DanmuSegmentCache.TextWidthMeasurer
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoHttpClient
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.URL
import java.net.URLDecoder
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Android TV danmaku overlay supporting both full-episode payloads and segmented [DanmuSegmentCache]
 * playback with collision-free lane scheduling, adaptive frame pacing, and zero allocations in [onDraw].
 */
internal class DanmakuView(context: Context, @JvmField val clock: Clock) :
    View(context), AutoCloseable {

    interface Clock {
        fun position(): Int
        fun playing(): Boolean
    }

    interface Listener {
        fun loaded(count: Int)
        fun error(message: String)
    }

    interface SegmentEventListener {
        fun onSessionReady(segmented: Boolean, knownTotalCount: Int)
        fun onWindowReady(windowIndex: Int, count: Int)
        fun onError(stage: String, error: Throwable?, fallbackMessage: String?)
    }

    companion object {
        private const val MIN_BOTTOM_SAFE_INSET_DP = 44f
        private const val MAX_REDIRECT_HOPS = 5
        private const val MAX_PAYLOAD_BYTES = 16 * 1024 * 1024
        private val FALLBACK_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        private fun newLoaderPool(): ExecutorService =
            KinoExecutors.newBoundedPool("danmaku-loader", 1, 15L)

        @JvmStatic
        @Throws(IOException::class)
        fun decodeResponseStream(rawStream: InputStream?, encoding: String?): String =
            LocalProxy.decodeDanmakuResponseStream(rawStream, encoding)

        @JvmStatic
        fun sanitizeDanmakuHeaders(
            danmakuUrl: String?,
            videoUrl: String?,
            videoHeaders: Map<String, String>?,
        ): Map<String, String> =
            KinoDanmakuNetAndHeaderSupport.sanitizeDanmakuHeaders(danmakuUrl, videoUrl, videoHeaders)

        @JvmStatic
        fun encodeDanmakuUrl(raw: String?): String = LocalProxy.encodeDanmakuUrl(raw)

        private fun allowedLocalRoots(context: Context): List<File> {
            val out = ArrayList<File>(6)
            for (dir in listOfNotNull(context.cacheDir, context.filesDir, context.externalCacheDir)) {
                out.add(File(dir, "danmaku"))
                out.add(File(dir, "danmu"))
            }
            return out
        }

        @JvmStatic
        @Throws(Exception::class)
        fun fetchDanmaku(candidate: String?, headers: Map<String, String>?): String =
            fetchDanmaku(candidate, headers, emptyList())

        @JvmStatic
        @Throws(Exception::class)
        fun fetchDanmaku(
            candidate: String?,
            headers: Map<String, String>?,
            allowedRoots: Collection<File>,
        ): String {
            var target = candidate?.trim() ?: ""
            if (target.startsWith("[") || target.startsWith("{")) {
                try {
                    target = MediaOptions.extractDanmakuUrl(JSONObject().put("danmaku", target))
                } catch (_: Exception) {
                }
            }
            if (target.startsWith("file://") || target.startsWith("/")) {
                return readAuthorizedLocalFile(target, allowedRoots)
            }
            val rewritten = LocalProxy.rewrite(target)
            if (!Cms.isHttp(rewritten)) {
                throw IOException("来源没有提供有效弹幕地址")
            }
            val encoded = encodeDanmakuUrl(rewritten)
            var payload = downloadHttpDanmaku(encoded, headers, allowCompressed = true)
            if (payload.isNullOrBlank()) {
                try {
                    Thread.sleep(650L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("弹幕加载已取消")
                }
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("弹幕加载已取消")
                }
                payload = downloadHttpDanmaku(encoded, Collections.emptyMap(), allowCompressed = false)
            }
            return payload ?: ""
        }

        @Throws(IOException::class)
        private fun readAuthorizedLocalFile(rawPath: String, allowedRoots: Collection<File>): String {
            if (allowedRoots.isEmpty()) throw IOException("本地弹幕路径未授权")
            val decodedPath = if (rawPath.startsWith("file://")) {
                URLDecoder.decode(rawPath.substring(7), "UTF-8")
            } else {
                rawPath
            }
            if (decodedPath.indexOf('\u0000') >= 0) throw IOException("非法本地弹幕路径")
            val canonicalTarget = File(decodedPath).canonicalFile
            val withinRoot = allowedRoots.any { root ->
                val prefix = root.canonicalFile.path.trimEnd(File.separatorChar) + File.separator
                canonicalTarget.path.startsWith(prefix)
            }
            if (!withinRoot) throw IOException("本地弹幕路径超出允许目录")
            if (!canonicalTarget.isFile || !canonicalTarget.canRead()) {
                throw IOException("本地弹幕文件不可读: ${canonicalTarget.name}")
            }
            return FileInputStream(canonicalTarget).use { decodeResponseStream(it, "") }
        }

        @Throws(Exception::class)
        private fun downloadHttpDanmaku(
            address: String,
            headers: Map<String, String>?,
            allowCompressed: Boolean,
        ): String? {
            var activeHeaders = ProxyAddress.requestHeaders(address, headers ?: Collections.emptyMap())
            var currentUrl = URL(Cms.normalizeHttp(address))
            val cookieJar = LinkedHashMap<String, Cms.RedirectCookie>()

            for (hop in 0 until MAX_REDIRECT_HOPS) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("弹幕加载已取消")
                }
                val loopback = LocalProxy.loopbackHost(currentUrl.host)
                val reqHeaders = LinkedHashMap<String, String>()
                reqHeaders["User-Agent"] = Cms.USER_AGENT
                reqHeaders["Accept"] = "*/*"
                reqHeaders["Accept-Encoding"] = if (allowCompressed) "gzip, deflate" else "identity"
                for ((key, value) in activeHeaders) {
                    if (key == null) continue
                    if (loopback && (key.equals("Origin", true) || key.equals("Host", true))) continue
                    reqHeaders[key] = value
                }

                val resp = KinoHttpClient.get(
                    url = currentUrl.toString(),
                    headers = reqHeaders,
                    connectMs = 12_000,
                    readMs = 25_000,
                    maxBytes = MAX_PAYLOAD_BYTES,
                    followRedirects = false,
                    includeErrorBody = false,
                )

                val parsedCookies = Cms.parseSetCookies(resp.headers("Set-Cookie").ifEmpty { null }, currentUrl)
                for (cookie in parsedCookies) {
                    cookieJar["${cookie.domain}|${cookie.hostOnly}|${cookie.path}|${cookie.name}"] = cookie
                }

                val code = resp.code
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val location = resp.location.trim()
                    if (location.isEmpty()) throw IOException("弹幕重定向缺少地址")
                    val nextUrl = URL(currentUrl, encodeDanmakuUrl(location))
                    if (!Cms.isHttp(nextUrl.toString())) {
                        throw IOException("不支持此弹幕重定向协议: ${nextUrl.protocol}")
                    }
                    if (nextUrl.userInfo != null) {
                        throw IOException("弹幕重定向不能注入登录凭据")
                    }
                    activeHeaders = Cms.inheritedHeaders(currentUrl.toString(), nextUrl.toString(), activeHeaders)
                    Cms.mergeRedirectCookies(activeHeaders, cookieJar.values, nextUrl)
                    currentUrl = nextUrl
                    continue
                }

                if (code == 429) {
                    val retryAfterMs = DandanplayProvider.parseRetryAfterMs(resp.header("Retry-After"))
                    throw DanmuProvider.HttpStatusException(429, "弹幕请求被限流 (HTTP 429)", retryAfterMs)
                }
                if (code !in 200..299) {
                    throw DanmuProvider.HttpStatusException(code, "弹幕服务器返回 HTTP $code")
                }

                val encoding = resp.header("Content-Encoding")
                val contentType = resp.header("Content-Type")
                return ByteArrayInputStream(resp.body).use { stream ->
                    val decoded = decodeResponseStream(stream, encoding)
                    if (decoded.isBlank()) {
                        val safeUrl = KinoDanmakuNetAndHeaderSupport.describeUrlForLog(currentUrl.toString())
                        AppLog.w("DanmakuView", "Empty danmaku body from $safeUrl status=$code ct=$contentType enc=$encoding", null)
                    }
                    decoded
                }
            }
            throw IOException("弹幕重定向次数过多")
        }

        private fun convertLegacy(values: List<Comment>?): List<DanmuItem> =
            KinoDanmakuNetAndHeaderSupport.convertLegacyComments(values)
    }

    @JvmField val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    @JvmField val strokePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    @JvmField val loader: ExecutorService = newLoaderPool()

    @JvmField val layoutEngine: LayoutEngine = LayoutEngine()
    @JvmField val tvPacingMonitor: FramePacingMonitor = FramePacingMonitor()
    @JvmField val smoothClock: SmoothClock = SmoothClock()

    private val frameItems = ArrayList<DanmuItem>(128)
    private val widthMeasurer = TextWidthMeasurer { text ->
        if (text == null) 0f else paint.measureText(text)
    }

    @JvmField var comments: List<Comment> = Collections.emptyList()
    @JvmField var legacyItems: List<DanmuItem> = Collections.emptyList()
    @JvmField var filteredLegacyItems: List<DanmuItem> = Collections.emptyList()
    private var segmentCache: DanmuSegmentCache? = null
    @Volatile private var blockFilter: BlockFilter = BlockFilter.EMPTY

    @JvmField var closed: Boolean = false
    @JvmField var enabled: Boolean = false
    @JvmField var tvMode: Boolean = false
    @JvmField var showScroll: Boolean = true
    @JvmField var showTop: Boolean = true
    @JvmField var showBottom: Boolean = true
    @JvmField var request: Int = 0
    @JvmField var textSize: Float = 20f
    @JvmField var opacity: Float = 0.85f
    @JvmField var area: Float = 0.50f
    @JvmField var speedMultiplier: Float = 1.0f
    @JvmField var playSpeed: Float = 1.0f
    @JvmField var timeOffsetMs: Long = 0L
    @JvmField var configuredMaxRows: Int = 14
    @JvmField var subtitleBottomClearanceDp: Float = MIN_BOTTOM_SAFE_INSET_DP

    private var lastFrameNanos: Long = 0L

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val tf = KinoSubtitleTypeface.get(context) ?: FALLBACK_TYPEFACE
        paint.typeface = tf
        paint.style = Paint.Style.FILL
        // Avoid per-frame HWUI software Gaussian blur from setShadowLayer; strokePaint provides
        // crisp hardware-accelerated outline contrast without TV GPU/CPU stalls.

        strokePaint.typeface = tf
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = 0xd8000000.toInt()
    }

    fun enabled(value: Boolean) {
        enabled = value
        visibility = if (value) VISIBLE else GONE
        if (value) {
            invalidate()
        } else {
            lastFrameNanos = 0L
        }
    }

    fun setTvMode(isTv: Boolean) {
        tvMode = isTv
        if (isTv) {
            configuredMaxRows = configuredMaxRows.coerceIn(2, 8)
            tvPacingMonitor.setCeilingRows(configuredMaxRows)
        }
        layoutEngine.reset()
        invalidate()
    }

    fun setPlaySpeed(speed: Float) {
        playSpeed = speed.coerceIn(0.5f, 2.0f)
        smoothClock.setPlaySpeed(playSpeed, clock.position(), clock.playing(), SystemClock.elapsedRealtime())
    }

    fun setTimeOffsetMs(offsetMs: Long) {
        timeOffsetMs = offsetMs.coerceIn(-30_000L, 30_000L)
        segmentCache?.let { cache ->
            cache.setTimeOffsetMs(timeOffsetMs)
            cache.onPlaybackTick(clock.position().toLong(), clock.playing())
        }
        layoutEngine.reset()
        invalidate()
    }

    fun setSubtitleBottomClearanceDp(clearanceDp: Float) {
        subtitleBottomClearanceDp = max(MIN_BOTTOM_SAFE_INSET_DP, clearanceDp)
        layoutEngine.reset()
        invalidate()
    }

    private fun refreshFilteredLegacy() {
        filteredLegacyItems = DanmuSegmentCache.filterItems(legacyItems, blockFilter)
    }

    fun setLegacyItems(items: List<DanmuItem>?) {
        legacyItems = items ?: Collections.emptyList()
        refreshFilteredLegacy()
        layoutEngine.reset()
    }

    fun getFrameItemsForTest(): List<DanmuItem> = frameItems

    fun setBlockFilter(filter: BlockFilter?) {
        val next = filter ?: BlockFilter.EMPTY
        val changed = !blockFilter.sameRules(next)
        blockFilter = next
        segmentCache?.setBlockFilter(next)
        if (changed) {
            refreshFilteredLegacy()
            layoutEngine.onBlockFilterChanged(next)
        }
        invalidate()
    }

    fun applyConfig(config: DanmuSettingsPanel.DanmuConfig?) {
        if (config == null) return
        val offsetChanged = timeOffsetMs != config.timeOffsetMs
        tvMode = config.tvProfile
        opacity = config.opacity
        area = config.displayArea
        textSize = config.fontSizeSp
        speedMultiplier = config.speedMultiplier
        timeOffsetMs = config.timeOffsetMs
        showScroll = config.showScroll
        showTop = config.showTop
        showBottom = config.showBottom
        configuredMaxRows = config.maxRows
        if (tvMode) tvPacingMonitor.setCeilingRows(configuredMaxRows)

        val nextFilter = config.createBlockFilter()
        val filterChanged = !blockFilter.sameRules(nextFilter)
        blockFilter = nextFilter
        segmentCache?.let { cache ->
            cache.setTimeOffsetMs(timeOffsetMs)
            cache.setBlockFilter(nextFilter)
            if (offsetChanged) cache.onPlaybackTick(clock.position().toLong(), clock.playing())
        }
        if (filterChanged) refreshFilteredLegacy()
        when {
            offsetChanged -> layoutEngine.reset()
            filterChanged -> layoutEngine.onBlockFilterChanged(nextFilter)
        }
        enabled(config.enabled)
    }

    fun attachSegmentCache(cache: DanmuSegmentCache?) {
        attachSegmentCache(cache, null)
    }

    fun attachSegmentCache(cache: DanmuSegmentCache?, hostListener: SegmentEventListener?) {
        if (segmentCache != null && segmentCache !== cache) {
            segmentCache?.setListener(null)
        }
        segmentCache = cache
        comments = Collections.emptyList()
        legacyItems = Collections.emptyList()
        filteredLegacyItems = Collections.emptyList()
        frameItems.clear()
        layoutEngine.reset()

        if (cache != null) {
            cache.setTimeOffsetMs(timeOffsetMs)
            cache.setBlockFilter(blockFilter)
            cache.setListener(
                object : DanmuSegmentCache.Listener {
                    override fun onWindowReady(windowIndex: Int, count: Int) {
                        if (closed || segmentCache !== cache) return
                        postInvalidate()
                        hostListener?.onWindowReady(windowIndex, count)
                    }

                    override fun onSessionReady(segmented: Boolean) {
                        if (closed || segmentCache !== cache) return
                        postInvalidate()
                        hostListener?.onSessionReady(segmented, cache.getKnownTotalCommentCount())
                    }

                    override fun onError(message: String?) {
                        if (closed || segmentCache !== cache) return
                        val err = cache.getLastError()
                        val failure = DanmuProvider.FailureInfo.classify(err)
                        val stage = if (cache.getCurrentSession() == null) "open_session" else "fetch_window"
                        AppLog.w(
                            "DanmakuView",
                            DanmuProvider.FailureInfo.sanitizedDiagnostic(stage, failure.httpStatus, "seg", 0),
                            null,
                        )
                        hostListener?.onError(stage, err, message)
                    }
                },
            )
            invalidate()
        }
    }

    fun detachSegmentCache() {
        segmentCache?.setListener(null)
        segmentCache = null
        layoutEngine.reset()
    }

    fun clearAll() {
        request += 1
        detachSegmentCache()
        comments = Collections.emptyList()
        legacyItems = Collections.emptyList()
        filteredLegacyItems = Collections.emptyList()
        frameItems.clear()
        layoutEngine.reset()
        postInvalidate()
    }

    fun onSeekInitiated() {
        layoutEngine.reset()
        segmentCache?.onSeekInitiated()
    }

    fun onSeekSettled(targetRawPositionMs: Long) {
        layoutEngine.reset()
        segmentCache?.onSeekSettled(targetRawPositionMs)
        invalidate()
    }

    fun hasSegmentCache(): Boolean = segmentCache != null

    fun getEffectiveMaxRows(): Int = if (tvMode) tvPacingMonitor.getEffectiveMaxRows() else configuredMaxRows

    fun load(url: String?, headers: Map<String, String>?, listener: Listener) {
        if (closed || loader.isShutdown) return
        val ticket = ++request
        try {
            loader.execute {
                try {
                    val rawBody = fetchDanmaku(url, headers, allowedLocalRoots(context))
                    dispatchParsedComments(ticket, rawBody, listener)
                } catch (err: Exception) {
                    val failure = DanmuProvider.FailureInfo.classify(err)
                    AppLog.w(
                        "DanmakuView",
                        DanmuProvider.FailureInfo.sanitizedDiagnostic("direct_load", failure.httpStatus, "t$ticket", 0),
                        null,
                    )
                    val userMessage = if (failure.httpStatus > 0) failure.shortReason else "弹幕暂时不可用，可导入本地 XML / JSON 文件。"
                    post {
                        if (!closed && ticket == request) listener.error(userMessage)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    fun loadText(text: String?, listener: Listener) {
        if (closed || loader.isShutdown) return
        val ticket = ++request
        try {
            loader.execute {
                try {
                    dispatchParsedComments(ticket, text, listener)
                } catch (_: Exception) {
                    post {
                        if (!closed && ticket == request) listener.error("无法识别弹幕文件。")
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    private fun dispatchParsedComments(ticket: Int, rawText: String?, listener: Listener) {
        val parsed = DanmakuData.parse(rawText)
        val filterSnapshot = blockFilter
        val converted = convertLegacy(parsed)
        val prefiltered = DanmuSegmentCache.filterItems(converted, filterSnapshot)
        post {
            if (closed || ticket != request) return@post
            detachSegmentCache()
            comments = parsed
            legacyItems = converted
            filteredLegacyItems = if (blockFilter.sameRules(filterSnapshot)) {
                prefiltered
            } else {
                DanmuSegmentCache.filterItems(converted, blockFilter)
            }
            layoutEngine.reset()
            listener.loaded(parsed.size)
            invalidate()
        }
    }

    private fun sampleNowMs(): Long =
        smoothClock.sample(clock.position(), clock.playing(), SystemClock.elapsedRealtime())

    fun populateLegacyFrameItems(effectiveMs: Long) {
        frameItems.clear()
        val source = filteredLegacyItems
        if (effectiveMs < 0L || source.isEmpty()) return
        val windowStartMs = effectiveMs - DanmuSegmentCache.MAX_COMMENT_LIFETIME_MS
        var lo = 0
        var hi = source.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (source[mid].timeMs < windowStartMs) lo = mid + 1 else hi = mid
        }
        for (i in lo until source.size) {
            val item = source[i]
            if (item.timeMs > effectiveMs) break
            if (item.timeMs >= windowStartMs) frameItems.add(item)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!enabled || closed) return

        val playing = clock.playing()
        if (tvMode && playing) {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            if (lastFrameNanos > 0L) {
                tvPacingMonitor.recordFrameIntervalMs((nowNanos - lastFrameNanos) / 1_000_000.0)
            }
            lastFrameNanos = nowNanos
        } else {
            lastFrameNanos = 0L
        }

        val rawNow = sampleNowMs()
        val activeCache = segmentCache
        val effectiveMs: Long
        if (activeCache != null) {
            activeCache.onPlaybackTick(rawNow, playing)
            activeCache.fillVisibleWindowSnapshot(rawNow, frameItems)
            effectiveMs = DanmuSegmentCache.computeEffectiveMs(rawNow, activeCache.getTimeOffsetMs())
        } else {
            if (legacyItems.isEmpty()) return
            effectiveMs = DanmuSegmentCache.computeEffectiveMs(rawNow, timeOffsetMs)
            populateLegacyFrameItems(effectiveMs)
        }

        if (effectiveMs < 0L) {
            if (playing) postInvalidateOnAnimation()
            return
        }

        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val metrics = resources.displayMetrics
        val density = metrics.density
        val fontScale = if (metrics.scaledDensity > 0f) metrics.scaledDensity else density
        val textPx = textSize * fontScale
        paint.textSize = textPx
        strokePaint.textSize = textPx
        strokePaint.strokeWidth = max(1.4f, 1.35f * density)

        val alpha = (opacity * 255f).roundToInt().coerceIn(0, 255)
        strokePaint.alpha = min(255, (alpha * 0.80f).roundToInt())

        val effectiveRowCap = if (tvMode) tvPacingMonitor.getEffectiveMaxRows() else configuredMaxRows
        val maxItems = if (tvMode) tvPacingMonitor.getEffectiveMaxItems() else 120
        val scrollMs = LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier)
        val bottomInsetPx = max(MIN_BOTTOM_SAFE_INSET_DP, subtitleBottomClearanceDp) * density

        layoutEngine.step(
            effectiveMs,
            frameItems,
            w,
            h,
            textPx,
            paddingTop.toFloat(),
            bottomInsetPx,
            area,
            effectiveRowCap,
            maxItems,
            scrollMs,
            showScroll,
            showTop,
            showBottom,
            widthMeasurer,
        )

        val slots = layoutEngine.getSlots()
        for (i in slots.indices) {
            val slot = slots[i]
            val text = slot.text
            if (!slot.active || text == null) continue
            canvas.drawText(text, slot.x, slot.y, strokePaint)
            val rgb = slot.rgbColor and 0xffffff
            paint.color = if (rgb == 0xffffff) 0xfff2f2f5.toInt() else (0xff000000.toInt() or rgb)
            paint.alpha = alpha
            canvas.drawText(text, slot.x, slot.y, paint)
        }

        if (playing) postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        lastFrameNanos = 0L
        smoothClock.reset()
        super.onDetachedFromWindow()
    }

    override fun close() {
        closed = true
        request += 1
        lastFrameNanos = 0L
        smoothClock.reset()
        detachSegmentCache()
        loader.shutdownNow()
        comments = Collections.emptyList()
        legacyItems = Collections.emptyList()
        filteredLegacyItems = Collections.emptyList()
        frameItems.clear()
        layoutEngine.reset()
    }
}
