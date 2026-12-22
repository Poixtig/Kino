// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import com.pilipala.marcomovie.DanmakuData.Comment
import com.pilipala.marcomovie.DanmuProvider.BlockFilter
import com.pilipala.marcomovie.DanmuProvider.DanmuItem
import com.pilipala.marcomovie.DanmuSegmentCache.FramePacingMonitor
import com.pilipala.marcomovie.DanmuSegmentCache.LayoutEngine
import com.pilipala.marcomovie.DanmuSegmentCache.SmoothClock
import com.pilipala.marcomovie.DanmuSegmentCache.TextWidthMeasurer
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * Bounded danmu overlay supporting both legacy full-episode [DanmakuData] loading and segmented
 * [DanmuSegmentCache] playback with collision-free linear kinematics lane allocation and Android TV
 * P90 adaptive row degradation. Zero allocations on [onDraw].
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
        private val DANMAKU_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        private const val MIN_BOTTOM_SAFE_INSET_DP: Float = 44f

        private fun createLoaderExecutor(): ExecutorService {
            val pool =
                ThreadPoolExecutor(
                    1,
                    1,
                    15L,
                    TimeUnit.SECONDS,
                    LinkedBlockingQueue<Runnable>()
                ) { r ->
                    Thread(r, "danmaku-loader").apply { isDaemon = true }
                }
            pool.allowCoreThreadTimeOut(true)
            return pool
        }

        @JvmStatic
        @Throws(IOException::class)
        fun decodeResponseStream(rawStream: InputStream?, encoding: String?): String =
            LocalProxy.decodeDanmakuResponseStream(rawStream, encoding)

        @JvmStatic
        fun sanitizeDanmakuHeaders(
            danmakuUrl: String?,
            videoUrl: String?,
            videoHeaders: Map<String, String>?
        ): Map<String, String> =
            KinoDanmakuNetAndHeaderSupport.sanitizeDanmakuHeaders(
                danmakuUrl,
                videoUrl,
                videoHeaders
            )

        @JvmStatic
        fun encodeDanmakuUrl(raw: String?): String = LocalProxy.encodeDanmakuUrl(raw)

        private fun describeUrlForLog(url: String?): String =
            KinoDanmakuNetAndHeaderSupport.describeUrlForLog(url)

        private fun localDanmakuRoots(context: Context): List<File> {
            val roots = ArrayList<File>(6)
            for (base in listOfNotNull(context.cacheDir, context.filesDir, context.externalCacheDir)) {
                roots.add(File(base, "danmaku"))
                roots.add(File(base, "danmu"))
            }
            return roots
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
            allowedRoots: Collection<File>
        ): String {
            var input = candidate?.trim() ?: ""
            if (input.startsWith("[") || input.startsWith("{")) {
                try {
                    val wrapper = JSONObject().put("danmaku", input)
                    input = MediaOptions.extractDanmakuUrl(wrapper)
                } catch (_: Exception) {
                }
            }
            // Support local XML/JSON danmaku files strictly under app-owned danmaku directories.
            if (input.startsWith("file://") || input.startsWith("/")) {
                if (allowedRoots.isEmpty()) {
                    throw IOException("本地弹幕路径未授权")
                }
                val filePath =
                    if (input.startsWith("file://")) {
                        URLDecoder.decode(input.substring(7), "UTF-8")
                    } else {
                        input
                    }
                if (filePath.indexOf('\u0000') >= 0) {
                    throw IOException("非法本地弹幕路径")
                }
                val file = File(filePath).canonicalFile
                val allowed = allowedRoots.any { root ->
                    val prefix = root.canonicalFile.path.trimEnd(File.separatorChar) + File.separator
                    file.path.startsWith(prefix)
                }
                if (!allowed) {
                    throw IOException("本地弹幕路径超出允许目录")
                }
                if (!file.isFile || !file.canRead()) {
                    throw IOException("本地弹幕文件不可读: ${file.name}")
                }
                FileInputStream(file).use { fis ->
                    return decodeResponseStream(fis, "")
                }
            }
            val address = LocalProxy.rewrite(input)
            if (!Cms.isHttp(address)) {
                throw IOException("来源没有提供有效弹幕地址")
            }
            val encodedAddress = encodeDanmakuUrl(address)
            var body = fetchDanmakuOnce(encodedAddress, headers, true)
            if (body.isNullOrBlank()) {
                // Retry once cleanly with identity encoding and empty headers after brief wait
                // (handles async plugin cache warm-up and servers sensitive to gzip/extra headers).
                try {
                    Thread.sleep(650)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                body = fetchDanmakuOnce(encodedAddress, Collections.emptyMap(), false)
            }
            return body ?: ""
        }

        @Throws(Exception::class)
        private fun fetchDanmakuOnce(
            address: String,
            headers: Map<String, String>?,
            allowCompressed: Boolean
        ): String? {
            var reqHeaders =
                ProxyAddress.requestHeaders(address, headers ?: Collections.emptyMap())
            var currentUrl = URL(Cms.normalizeHttp(address))
            var connection: HttpURLConnection? = null
            val redirectCookies = LinkedHashMap<String, Cms.RedirectCookie>()

            try {
                for (redirect in 0 until 5) {
                    connection?.disconnect()
                    val isLoopback = LocalProxy.loopbackHost(currentUrl.host)
                    val conn = ProxyAddress.openHttpConnection(currentUrl)
                    connection = conn
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 12000
                    conn.readTimeout = 25000
                    conn.setRequestProperty("User-Agent", Cms.USER_AGENT)
                    conn.setRequestProperty("Accept", "*/*")
                    conn.setRequestProperty(
                        "Accept-Encoding",
                        if (allowCompressed) "gzip, deflate" else "identity"
                    )
                    for ((k, v) in reqHeaders) {
                        if (k == null) continue
                        if (isLoopback &&
                            ("Origin".equals(k, ignoreCase = true) ||
                                "Host".equals(k, ignoreCase = true))
                        ) {
                            continue
                        }
                        conn.setRequestProperty(k, v)
                    }
                    val status = conn.responseCode

                    // Track Set-Cookie headers
                    var setCookies = conn.headerFields["Set-Cookie"]
                    if (setCookies == null) {
                        for ((hk, hv) in conn.headerFields) {
                            if ("set-cookie".equals(hk, ignoreCase = true)) {
                                setCookies = hv
                                break
                            }
                        }
                    }
                    val newCookies = Cms.parseSetCookies(setCookies, currentUrl)
                    for (cookie in newCookies) {
                        redirectCookies[
                            "${cookie.domain}|${cookie.hostOnly}|${cookie.path}|${cookie.name}"
                        ] = cookie
                    }

                    if (status == 301 ||
                        status == 302 ||
                        status == 303 ||
                        status == 307 ||
                        status == 308
                    ) {
                        val loc = conn.getHeaderField("Location")
                        if (loc.isNullOrBlank()) {
                            throw IOException("弹幕重定向缺少地址")
                        }
                        val targetUrl = URL(currentUrl, encodeDanmakuUrl(loc.trim()))
                        if (!Cms.isHttp(targetUrl.toString())) {
                            throw IOException("不支持此弹幕重定向协议: ${targetUrl.protocol}")
                        }
                        if (targetUrl.userInfo != null) {
                            throw IOException("弹幕重定向不能注入登录凭据")
                        }
                        reqHeaders =
                            Cms.inheritedHeaders(
                                currentUrl.toString(),
                                targetUrl.toString(),
                                reqHeaders
                            )
                        Cms.mergeRedirectCookies(reqHeaders, redirectCookies.values, targetUrl)
                        currentUrl = targetUrl
                        continue
                    }

                    if (status == 429) {
                        val retryAfterMs =
                            DandanplayProvider.parseRetryAfterMs(
                                conn.getHeaderField("Retry-After")
                            )
                        throw DanmuProvider.HttpStatusException(
                            429,
                            "弹幕请求被限流 (HTTP 429)",
                            retryAfterMs
                        )
                    }
                    if (status !in 200..299) {
                        throw DanmuProvider.HttpStatusException(status, "弹幕服务器返回 HTTP $status")
                    }

                    val encoding = conn.contentEncoding
                    val contentType = conn.contentType
                    conn.inputStream.use { input ->
                        val text = decodeResponseStream(input, encoding)
                        if (text.isNullOrBlank()) {
                            AppLog.w(
                                "DanmakuView",
                                "Empty danmaku body from ${describeUrlForLog(currentUrl.toString())} status=$status ct=$contentType enc=$encoding",
                                null
                            )
                        }
                        return text
                    }
                }
                throw IOException("弹幕重定向次数过多")
            } finally {
                connection?.disconnect()
            }
        }

        private fun convertLegacyComments(values: List<Comment>?): List<DanmuItem> =
            KinoDanmakuNetAndHeaderSupport.convertLegacyComments(values)
    }

    @JvmField val paint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    @JvmField val strokePaint: Paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    @JvmField val loader: ExecutorService = createLoaderExecutor()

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

    private var lastDrawNanos: Long = 0L

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val cinemaTf = KinoSubtitleTypeface.get(context)
        paint.typeface = cinemaTf
        paint.setShadowLayer(2.4f * resources.displayMetrics.density, 0f, 1.0f * resources.displayMetrics.density, 0x88000000.toInt())
        paint.style = Paint.Style.FILL
        strokePaint.typeface = cinemaTf
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = 0xd8000000.toInt()
    }

    fun enabled(value: Boolean) {
        enabled = value
        visibility = if (value) VISIBLE else GONE
        if (!value) {
            lastDrawNanos = 0L
        } else {
            invalidate()
        }
    }

    fun setTvMode(isTv: Boolean) {
        tvMode = isTv
        if (isTv) {
            configuredMaxRows = max(2, min(8, configuredMaxRows))
            tvPacingMonitor.setCeilingRows(configuredMaxRows)
        }
        layoutEngine.reset()
        invalidate()
    }

    fun setPlaySpeed(speed: Float) {
        playSpeed = max(0.5f, min(2.0f, speed))
        smoothClock.setPlaySpeed(
            playSpeed,
            clock.position(),
            clock.playing(),
            SystemClock.elapsedRealtime()
        )
    }

    fun setTimeOffsetMs(offsetMs: Long) {
        timeOffsetMs = max(-30000L, min(30000L, offsetMs))
        segmentCache?.let {
            it.setTimeOffsetMs(timeOffsetMs)
            it.onPlaybackTick(clock.position().toLong(), clock.playing())
        }
        layoutEngine.reset()
        invalidate()
    }

    fun setSubtitleBottomClearanceDp(clearanceDp: Float) {
        subtitleBottomClearanceDp = max(MIN_BOTTOM_SAFE_INSET_DP, clearanceDp)
        layoutEngine.reset()
        invalidate()
    }

    private fun rebuildFilteredLegacyItems() {
        filteredLegacyItems = DanmuSegmentCache.filterItems(legacyItems, blockFilter)
    }

    fun setLegacyItems(items: List<DanmuItem>?) {
        legacyItems = items ?: Collections.emptyList()
        rebuildFilteredLegacyItems()
        layoutEngine.reset()
    }

    fun getFrameItemsForTest(): List<DanmuItem> = frameItems

    fun setBlockFilter(filter: BlockFilter?) {
        val next = filter ?: BlockFilter.EMPTY
        val changed = !blockFilter.sameRules(next)
        blockFilter = next
        segmentCache?.setBlockFilter(blockFilter)
        if (changed) {
            rebuildFilteredLegacyItems()
            layoutEngine.onBlockFilterChanged(blockFilter)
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
        if (tvMode) {
            tvPacingMonitor.setCeilingRows(configuredMaxRows)
        }
        val nextFilter = config.createBlockFilter()
        val filterChanged = !blockFilter.sameRules(nextFilter)
        blockFilter = nextFilter
        segmentCache?.let {
            it.setTimeOffsetMs(timeOffsetMs)
            it.setBlockFilter(blockFilter)
            if (offsetChanged) {
                it.onPlaybackTick(clock.position().toLong(), clock.playing())
            }
        }
        if (filterChanged) {
            rebuildFilteredLegacyItems()
        }
        if (offsetChanged) {
            layoutEngine.reset()
        } else if (filterChanged) {
            layoutEngine.onBlockFilterChanged(blockFilter)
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
                        val fi = DanmuProvider.FailureInfo.classify(err)
                        val stage =
                            if (cache.getCurrentSession() == null) "open_session" else "fetch_window"
                        AppLog.w(
                            "DanmakuView",
                            DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                stage,
                                fi.httpStatus,
                                "seg",
                                0
                            ),
                            null
                        )
                        hostListener?.onError(stage, err, message)
                    }
                }
            )
            invalidate()
        }
    }

    fun detachSegmentCache() {
        segmentCache?.let {
            it.setListener(null)
            segmentCache = null
        }
        layoutEngine.reset()
    }

    /** Immediately invalidates in-flight loads and wipes all displayed danmu text. */
    fun clearAll() {
        request++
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

    fun getEffectiveMaxRows(): Int = configuredMaxRows

    fun load(url: String?, headers: Map<String, String>?, listener: Listener) {
        if (closed || loader.isShutdown) return
        val ticket = ++request
        try {
            loader.execute {
                try {
                    val body = fetchDanmaku(url, headers, localDanmakuRoots(context))
                    val values = DanmakuData.parse(body)
                    val filterSnap = blockFilter
                    val converted = convertLegacyComments(values)
                    val prefiltered = DanmuSegmentCache.filterItems(converted, filterSnap)
                    post {
                        if (!closed && ticket == request) {
                            detachSegmentCache()
                            comments = values
                            legacyItems = converted
                            filteredLegacyItems =
                                if (blockFilter.sameRules(filterSnap)) {
                                    prefiltered
                                } else {
                                    DanmuSegmentCache.filterItems(converted, blockFilter)
                                }
                            layoutEngine.reset()
                            listener.loaded(values.size)
                            invalidate()
                        }
                    }
                } catch (error: Exception) {
                    val fi = DanmuProvider.FailureInfo.classify(error)
                    AppLog.w(
                        "DanmakuView",
                        DanmuProvider.FailureInfo.sanitizedDiagnostic(
                            "direct_load",
                            fi.httpStatus,
                            "t$ticket",
                            0
                        ),
                        null
                    )
                    val errMsg =
                        if (fi.httpStatus > 0) fi.shortReason else "弹幕暂时不可用，可导入本地 XML / JSON 文件。"
                    post {
                        if (!closed && ticket == request) {
                            listener.error(errMsg)
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // View was closed concurrently during teardown.
        }
    }

    fun loadText(text: String?, listener: Listener) {
        if (closed || loader.isShutdown) return
        val ticket = ++request
        try {
            loader.execute {
                try {
                    val values = DanmakuData.parse(text)
                    val filterSnap = blockFilter
                    val converted = convertLegacyComments(values)
                    val prefiltered = DanmuSegmentCache.filterItems(converted, filterSnap)
                    post {
                        if (!closed && ticket == request) {
                            detachSegmentCache()
                            comments = values
                            legacyItems = converted
                            filteredLegacyItems =
                                if (blockFilter.sameRules(filterSnap)) {
                                    prefiltered
                                } else {
                                    DanmuSegmentCache.filterItems(converted, blockFilter)
                                }
                            layoutEngine.reset()
                            listener.loaded(values.size)
                            invalidate()
                        }
                    }
                } catch (_: Exception) {
                    post {
                        if (!closed && ticket == request) listener.error("无法识别弹幕文件。")
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // View was closed concurrently during teardown.
        }
    }

    private fun smoothNow(): Long =
        smoothClock.sample(
            clock.position(),
            clock.playing(),
            SystemClock.elapsedRealtime()
        )

    fun populateLegacyFrameItems(effectiveMs: Long) {
        frameItems.clear()
        if (effectiveMs < 0L || filteredLegacyItems.isEmpty()) return
        val minTimeMs = effectiveMs - DanmuSegmentCache.MAX_COMMENT_LIFETIME_MS
        var lo = 0
        var hi = filteredLegacyItems.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (filteredLegacyItems[mid].timeMs < minTimeMs) lo = mid + 1 else hi = mid
        }
        for (i in lo until filteredLegacyItems.size) {
            val item = filteredLegacyItems[i]
            if (item.timeMs > effectiveMs) break
            if (item.timeMs < minTimeMs) continue
            frameItems.add(item)
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!enabled || closed) return

        val playing = clock.playing()
        if (tvMode && playing) {
            val nowNanos = SystemClock.elapsedRealtimeNanos()
            if (lastDrawNanos > 0L) {
                val dtMs = (nowNanos - lastDrawNanos) / 1_000_000.0
                tvPacingMonitor.recordFrameIntervalMs(dtMs)
            }
            lastDrawNanos = nowNanos
        } else {
            lastDrawNanos = 0L
        }

        val rawNow = smoothNow()
        val cache = segmentCache
        if (cache != null) {
            cache.onPlaybackTick(rawNow, playing)
            cache.fillVisibleWindowSnapshot(rawNow, frameItems)
        } else {
            if (legacyItems.isEmpty()) return
            populateLegacyFrameItems(DanmuSegmentCache.computeEffectiveMs(rawNow, timeOffsetMs))
        }

        val effectiveMs =
            if (cache != null) {
                DanmuSegmentCache.computeEffectiveMs(rawNow, cache.getTimeOffsetMs())
            } else {
                DanmuSegmentCache.computeEffectiveMs(rawNow, timeOffsetMs)
            }
        if (effectiveMs < 0L) {
            if (playing) postInvalidateOnAnimation()
            return
        }

        val viewW = width
        val viewH = height
        if (viewW <= 0 || viewH <= 0) return

        val dm = resources.displayMetrics
        val density = dm.density
        val scaledDensity = dm.scaledDensity
        val pxSize = textSize * if (scaledDensity > 0f) scaledDensity else density
        paint.textSize = pxSize
        strokePaint.textSize = pxSize
        strokePaint.strokeWidth = max(1.1f, 1.05f * density)

        val alpha = max(0, min(255, (opacity * 255f).roundToInt()))
        strokePaint.alpha = min(255, (alpha * 0.72f).roundToInt())

        val rowCap = configuredMaxRows
        val itemCap = if (tvMode) tvPacingMonitor.getEffectiveMaxItems() else 120
        val scrollDurationMs = LayoutEngine.computeScrollDurationMs(tvMode, speedMultiplier)
        val bottomSafeInsetPx = max(MIN_BOTTOM_SAFE_INSET_DP, subtitleBottomClearanceDp) * density

        layoutEngine.step(
            effectiveMs,
            frameItems,
            viewW,
            viewH,
            pxSize,
            paddingTop.toFloat(),
            bottomSafeInsetPx,
            area,
            rowCap,
            itemCap,
            scrollDurationMs,
            showScroll,
            showTop,
            showBottom,
            widthMeasurer
        )

        val slots = layoutEngine.getSlots()
        for (i in slots.indices) {
            val slot = slots[i]
            val slotText = slot.text
            if (!slot.active || slotText == null) continue
            canvas.drawText(slotText, slot.x, slot.y, strokePaint)
            val rawRgb = slot.rgbColor and 0xffffff
            paint.color = if (rawRgb == 0xffffff) 0xfff2f2f5.toInt() else (0xff000000.toInt() or rawRgb)
            paint.alpha = alpha
            canvas.drawText(slotText, slot.x, slot.y, paint)
        }

        if (playing) postInvalidateOnAnimation()
    }

    override fun onDetachedFromWindow() {
        lastDrawNanos = 0L
        smoothClock.reset()
        super.onDetachedFromWindow()
    }

    override fun close() {
        closed = true
        request++
        lastDrawNanos = 0L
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
