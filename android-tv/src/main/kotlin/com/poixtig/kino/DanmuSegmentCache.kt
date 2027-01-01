// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.DanmuProvider.BlockFilter
import com.poixtig.kino.DanmuProvider.CancellationToken
import com.poixtig.kino.DanmuProvider.DanmuItem
import com.poixtig.kino.DanmuProvider.EpisodeSession
import com.poixtig.kino.DanmuProvider.HttpStatusException
import com.poixtig.kino.media.KinoDanmuRuntime
import java.io.IOException
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Windowed 30-second danmu cache with signed effective-clock snapshots, 3-window LRU pinning
 * (`{w-1, w, w+1}`), 60% prefetch, HTTP 410 singleflight epoch refresh, and 180ms seek-storm
 * debounce/cancellation. Also hosts the pure-JVM collision-free [LayoutEngine] and TV
 * [FramePacingMonitor] shared with [DanmakuView].
 */
class DanmuSegmentCache @JvmOverloads constructor(
    provider: DanmuProvider?,
    seekDebounceMs: Long = SEEK_DEBOUNCE_MS
) : AutoCloseable {

    interface Listener {
        fun onWindowReady(windowIndex: Int, count: Int)
        fun onSessionReady(segmented: Boolean)
        fun onError(message: String?)
    }

    private class RefreshFlight(val fromEpoch: Int) {
        val latch = CountDownLatch(1)
        @Volatile var newSession: EpisodeSession? = null
        @Volatile var succeeded: Boolean = false
    }

    private class WindowEntry(
        val rawItems: List<DanmuItem>,
        var filteredItems: List<DanmuItem>
    )

    private val provider: DanmuProvider
    private val seekDebounceMs: Long
    private val runtime: KinoDanmuRuntime
    private val trimHook = Runnable { trimNonPinnedWindows() }
    private val lock = Any()
    private val idleMonitor = Object()

    // Access-order LRU map of windowIndex -> raw + pre-filtered DanmuItem lists
    private val windowCache = LinkedHashMap<Int, WindowEntry>(32, 0.75f, true)
    private val inFlightWindows = HashMap<Int, CancellationToken>()
    private val retried410Windows = HashSet<Int>()
    private val activeTasks = AtomicInteger(0)

    private var boundEpisodeId = ""
    private var activeSession: EpisodeSession? = null
    private var openSessionToken: CancellationToken? = null
    private var openSessionInFlight = false
    private var pendingWindowAfterOpen = -1
    private var activePrefetchWindow = -1
    private var bindGeneration = 0
    private var sessionEpoch = 0
    private var session410RefreshCount = 0
    private var activeRefreshFlight: RefreshFlight? = null

    private var timeOffsetMs = 0L
    private var currentPinnedWindow = 0
    private var totalCachedItems = 0
    private var seeking = false
    private var seekSequence = 0L
    private var pendingSeekFuture: KinoDanmuRuntime.SeekHandle? = null
    private var blockFilter: BlockFilter = BlockFilter.EMPTY
    private var filterGeneration = 0
    private var fastWindowIndex = -1
    private var fastPrevFiltered: List<DanmuItem>? = null
    private var fastCurrFiltered: List<DanmuItem>? = null
    private var fastCurrCached = false
    private var fastNextCached = false
    private var listener: Listener? = null
    @Volatile private var lastError: Throwable? = null
    private var closed = false

    init {
        if (provider == null) throw IllegalArgumentException("provider required")
        this.provider = provider
        this.seekDebounceMs = max(0L, seekDebounceMs)
        this.runtime = KinoDanmuRuntime()
        KinoDanmuRuntime.registerTrimHook(this.trimHook)
    }

    fun getLastError(): Throwable? = lastError

    fun getKnownTotalCommentCount(): Int {
        synchronized(lock) {
            val session = activeSession
            if (session == null || session.segmented) {
                return -1
            }
            return session.preloadComments.size
        }
    }

    fun setListener(listener: Listener?) {
        synchronized(lock) {
            this.listener = listener
        }
    }

    private fun invalidateFastWindowLocked() {
        fastWindowIndex = -1
        fastPrevFiltered = null
        fastCurrFiltered = null
        fastCurrCached = false
        fastNextCached = false
    }

    fun setBlockFilter(filter: BlockFilter?) {
        val next = filter ?: BlockFilter.EMPTY
        synchronized(lock) {
            if (blockFilter.sameRules(next)) {
                return
            }
            blockFilter = next
            filterGeneration++
            for (entry in windowCache.values) {
                entry.filteredItems = filterItems(entry.rawItems, next)
            }
            invalidateFastWindowLocked()
        }
    }

    fun setTimeOffsetMs(offsetMs: Long) {
        val clamped = max(-30000L, min(30000L, offsetMs))
        synchronized(lock) {
            timeOffsetMs = clamped
        }
    }

    fun getTimeOffsetMs(): Long {
        synchronized(lock) {
            return timeOffsetMs
        }
    }

    fun bindSession(boundEpisodeId: String?) {
        val gen: Int
        val token: CancellationToken
        val trimmedId = boundEpisodeId?.trim() ?: ""
        synchronized(lock) {
            if (closed) return
            cancelInFlightLocked(true)
            bindGeneration++
            gen = bindGeneration
            this.boundEpisodeId = trimmedId
            activeSession = null
            lastError = null
            sessionEpoch = 0
            session410RefreshCount = 0
            activeRefreshFlight = null
            retried410Windows.clear()
            windowCache.clear()
            invalidateFastWindowLocked()
            totalCachedItems = 0
            currentPinnedWindow = 0
            pendingWindowAfterOpen = -1
            seeking = false
            if (trimmedId.isEmpty()) {
                openSessionInFlight = false
                return
            }
            token = CancellationToken()
            openSessionToken = token
            openSessionInFlight = true
        }
        activeTasks.incrementAndGet()
        runtime.launchSegmentWork {
            try {
                val session = provider.openSession(trimmedId, token)
                var l: Listener?
                synchronized(lock) {
                    if (closed || gen != bindGeneration) return@launchSegmentWork
                    activeSession = session
                    openSessionInFlight = false
                    openSessionToken = null
                    l = listener
                    val pendingW = pendingWindowAfterOpen
                    pendingWindowAfterOpen = -1
                    if (!seeking && pendingW >= 0) {
                        startWindowFetchLocked(pendingW, false, gen)
                    }
                }
                l?.onSessionReady(session.segmented)
            } catch (e: Exception) {
                val l: Listener?
                synchronized(lock) {
                    if (gen == bindGeneration) {
                        openSessionInFlight = false
                        openSessionToken = null
                    }
                    l = if (closed) null else listener
                }
                if (l != null && !token.isCancelled()) {
                    lastError = e
                    l.onError(e.message ?: "弹幕会话初始化失败")
                }
            } finally {
                finishTask()
            }
        }
    }

    fun onPlaybackTick(rawPositionMs: Long, playing: Boolean) {
        synchronized(lock) {
            if (closed || boundEpisodeId.isEmpty()) return
            val effectiveMs = computeEffectiveMs(rawPositionMs, timeOffsetMs)
            val w = computeFetchWindowIndex(effectiveMs)
            if (w == currentPinnedWindow &&
                w == fastWindowIndex &&
                fastCurrCached &&
                activeSession != null &&
                !seeking
            ) {
                val windowStartMs = w.toLong() * WINDOW_DURATION_MS
                if (!playing ||
                    effectiveMs < windowStartMs + PREFETCH_OFFSET_MS ||
                    fastNextCached ||
                    activePrefetchWindow == w + 1
                ) {
                    return
                }
            }
            currentPinnedWindow = w
            evictIfNeededLocked()
            if (seeking) return

            if (activeSession == null) {
                pendingWindowAfterOpen = w
                return
            }
            if (!windowCache.containsKey(w) && !inFlightWindows.containsKey(w)) {
                startWindowFetchLocked(w, false, bindGeneration)
            }
            val windowStartMs = w.toLong() * WINDOW_DURATION_MS
            if (playing && effectiveMs >= windowStartMs + PREFETCH_OFFSET_MS) {
                val nextW = w + 1
                if (activePrefetchWindow == -1 &&
                    !windowCache.containsKey(nextW) &&
                    !inFlightWindows.containsKey(nextW)
                ) {
                    startWindowFetchLocked(nextW, true, bindGeneration)
                }
            }
        }
    }

    fun onSeekInitiated() {
        synchronized(lock) {
            if (closed) return
            seeking = true
            seekSequence++
            cancelInFlightLocked(false)
        }
    }

    fun onSeekSettled(targetRawPositionMs: Long) {
        val seq: Long
        val gen: Int
        synchronized(lock) {
            if (closed) return
            seeking = true
            seekSequence++
            seq = seekSequence
            gen = bindGeneration
            cancelInFlightLocked(false)
            val settleTask = Runnable {
                synchronized(lock) {
                    if (closed || seq != seekSequence || gen != bindGeneration) return@Runnable
                    seeking = false
                    pendingSeekFuture = null
                    val effectiveMs = computeEffectiveMs(targetRawPositionMs, timeOffsetMs)
                    val targetW = computeFetchWindowIndex(effectiveMs)
                    currentPinnedWindow = targetW
                    evictIfNeededLocked()
                    if (activeSession == null) {
                        pendingWindowAfterOpen = targetW
                        return@Runnable
                    }
                    if (!windowCache.containsKey(targetW) && !inFlightWindows.containsKey(targetW)) {
                        startWindowFetchLocked(targetW, false, gen)
                    }
                }
            }
            if (seekDebounceMs == 0L) {
                settleTask.run()
            } else {
                pendingSeekFuture = runtime.scheduleSeekDebounce(seekDebounceMs, settleTask)
            }
        }
    }

    fun visibleWindowSnapshot(rawPositionMs: Long): List<DanmuItem> {
        val out = ArrayList<DanmuItem>()
        fillVisibleWindowSnapshot(rawPositionMs, out)
        return if (out.isEmpty()) Collections.emptyList() else out
    }

    /**
     * Zero-allocation snapshot helper for [DanmakuView.onDraw]: clears [reusableOut]
     * and populates pre-filtered active items from `w - 1` and `w` in chronological
     * order without per-frame regex/string matching.
     */
    fun fillVisibleWindowSnapshot(rawPositionMs: Long, reusableOut: MutableList<DanmuItem>) {
        reusableOut.clear()
        val effectiveMs: Long
        val prevItems: List<DanmuItem>?
        val currItems: List<DanmuItem>?
        synchronized(lock) {
            effectiveMs = computeEffectiveMs(rawPositionMs, timeOffsetMs)
            if (effectiveMs < 0L) {
                return
            }
            val w = (effectiveMs / WINDOW_DURATION_MS).toInt()
            if (w == fastWindowIndex) {
                prevItems = fastPrevFiltered
                currItems = fastCurrFiltered
            } else {
                val prevEntry = if (w > 0) windowCache[w - 1] else null
                val currEntry = windowCache[w]
                prevItems = prevEntry?.filteredItems
                currItems = currEntry?.filteredItems
                fastWindowIndex = w
                fastPrevFiltered = prevItems
                fastCurrFiltered = currItems
                fastCurrCached = currEntry != null
                fastNextCached = windowCache.containsKey(w + 1)
            }
        }
        if ((prevItems == null || prevItems.isEmpty()) &&
            (currItems == null || currItems.isEmpty())
        ) {
            return
        }
        val minTimeMs = effectiveMs - MAX_COMMENT_LIFETIME_MS
        appendVisibleNoAlloc(prevItems, minTimeMs, effectiveMs, reusableOut, 0)
        val prevAdded = reusableOut.size
        appendVisibleNoAlloc(currItems, minTimeMs, effectiveMs, reusableOut, prevAdded)
    }

    private fun startWindowFetchLocked(windowIndex: Int, isPrefetch: Boolean, gen: Int) {
        val sessionSnapshot = activeSession ?: return
        if (windowIndex < 0) return
        if (windowCache.containsKey(windowIndex) || inFlightWindows.containsKey(windowIndex)) return
        val epochSnapshot = sessionEpoch
        val token = CancellationToken()
        inFlightWindows[windowIndex] = token
        if (isPrefetch) {
            activePrefetchWindow = windowIndex
        }
        activeTasks.incrementAndGet()
        runtime.launchSegmentWork {
            try {
                val items = fetchWith410Handling(sessionSnapshot, epochSnapshot, windowIndex, gen, token)
                    ?: return@launchSegmentWork
                val filterSnap: BlockFilter
                val filterGenSnap: Int
                synchronized(lock) {
                    filterSnap = blockFilter
                    filterGenSnap = filterGeneration
                }
                val bounded = boundWindowItems(items)
                val prefiltered = filterItems(bounded, filterSnap)
                var l: Listener? = null
                synchronized(lock) {
                    if (!closed && gen == bindGeneration && !token.isCancelled()) {
                        val finalFiltered = if (filterGenSnap == filterGeneration) {
                            prefiltered
                        } else {
                            filterItems(bounded, blockFilter)
                        }
                        putWindowLocked(windowIndex, bounded, finalFiltered)
                        l = listener
                    }
                }
                l?.onWindowReady(windowIndex, items.size)
            } catch (e: Exception) {
                val l: Listener?
                synchronized(lock) {
                    l = if (closed || token.isCancelled()) null else listener
                }
                if (l != null) {
                    lastError = e
                    l.onError(e.message ?: "分片弹幕拉取失败")
                }
            } finally {
                synchronized(lock) {
                    if (inFlightWindows[windowIndex] === token) {
                        inFlightWindows.remove(windowIndex)
                    }
                    if (isPrefetch && activePrefetchWindow == windowIndex) {
                        activePrefetchWindow = -1
                    }
                }
                finishTask()
            }
        }
    }

    @Throws(IOException::class)
    private fun fetchWith410Handling(
        sessionSnapshot: EpisodeSession,
        usedEpoch: Int,
        windowIndex: Int,
        gen: Int,
        token: CancellationToken
    ): List<DanmuItem>? {
        return try {
            provider.fetchWindow(sessionSnapshot, windowIndex, token)
        } catch (ex: HttpStatusException) {
            if (ex.statusCode != 410) {
                throw ex
            }
            val retrySession = resolveSingleflight410Refresh(usedEpoch, windowIndex, gen, token)
                ?: return Collections.emptyList()
            try {
                provider.fetchWindow(retrySession, windowIndex, token)
            } catch (retryErr: HttpStatusException) {
                if (retryErr.statusCode == 410) {
                    // Already retried once for this window; mark empty to stop loops.
                    Collections.emptyList()
                } else {
                    throw retryErr
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun resolveSingleflight410Refresh(
        usedEpoch: Int,
        windowIndex: Int,
        gen: Int,
        token: CancellationToken
    ): EpisodeSession? {
        var toLead: RefreshFlight? = null
        var toAwait: RefreshFlight? = null
        val currentBoundId: String
        synchronized(lock) {
            if (closed || gen != bindGeneration || token.isCancelled()) return null
            if (retried410Windows.contains(windowIndex)) {
                return null
            }
            retried410Windows.add(windowIndex)

            // Already refreshed to a newer epoch by a concurrent caller: reuse without openSession!
            if (sessionEpoch > usedEpoch && activeSession != null) {
                return activeSession
            }
            val currentFlight = activeRefreshFlight
            if (currentFlight != null && currentFlight.fromEpoch == usedEpoch) {
                toAwait = currentFlight
                currentBoundId = boundEpisodeId
            } else {
                if (session410RefreshCount >= MAX_SESSION_410_REFRESHES) {
                    return null
                }
                session410RefreshCount++
                val lead = RefreshFlight(usedEpoch)
                toLead = lead
                activeRefreshFlight = lead
                currentBoundId = boundEpisodeId
            }
        }

        if (toLead != null) {
            try {
                val refreshed = provider.openSession(currentBoundId, token)
                synchronized(lock) {
                    if (!closed && gen == bindGeneration && refreshed != null) {
                        activeSession = refreshed
                        sessionEpoch++
                        toLead.newSession = refreshed
                        toLead.succeeded = true
                    }
                    if (activeRefreshFlight === toLead) {
                        activeRefreshFlight = null
                    }
                }
                return if (toLead.succeeded) toLead.newSession else null
            } catch (err: IOException) {
                synchronized(lock) {
                    if (activeRefreshFlight === toLead) {
                        activeRefreshFlight = null
                    }
                }
                return null
            } finally {
                toLead.latch.countDown()
            }
        }

        if (toAwait != null) {
            try {
                while (!toAwait.latch.await(25L, TimeUnit.MILLISECONDS)) {
                    if (token.isCancelled()) {
                        token.throwIfCancelled()
                    }
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DanmuProvider.CancelledException("410 singleflight wait interrupted")
            }
            return if (toAwait.succeeded) toAwait.newSession else null
        }
        return null
    }

    private fun putWindowLocked(
        windowIndex: Int,
        boundedRaw: List<DanmuItem>,
        filtered: List<DanmuItem>
    ) {
        val entry = WindowEntry(boundedRaw, filtered)
        val prev = windowCache.put(windowIndex, entry)
        if (prev != null) {
            totalCachedItems -= prev.rawItems.size
        }
        totalCachedItems += boundedRaw.size
        invalidateFastWindowLocked()
        evictIfNeededLocked()
    }

    private fun isPinnedLocked(windowIndex: Int): Boolean {
        val prev = max(0, currentPinnedWindow - 1)
        return windowIndex == prev ||
            windowIndex == currentPinnedWindow ||
            windowIndex == currentPinnedWindow + 1
    }

    fun trimNonPinnedWindows() {
        synchronized(lock) {
            if (closed) return
            val it = windowCache.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (!isPinnedLocked(entry.key)) {
                    totalCachedItems -= entry.value.rawItems.size
                    it.remove()
                    invalidateFastWindowLocked()
                }
            }
        }
    }

    private fun evictIfNeededLocked() {
        while (windowCache.size > MAX_CACHED_WINDOWS || totalCachedItems > MAX_TOTAL_ITEMS) {
            var evicted = false
            val it = windowCache.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (!isPinnedLocked(entry.key)) {
                    totalCachedItems -= entry.value.rawItems.size
                    it.remove()
                    invalidateFastWindowLocked()
                    evicted = true
                    break
                }
            }
            if (!evicted) break
        }
    }

    private fun cancelInFlightLocked(cancelOpenSession: Boolean) {
        pendingSeekFuture?.cancel()
        pendingSeekFuture = null
        for (token in inFlightWindows.values) {
            token.cancel()
        }
        inFlightWindows.clear()
        activePrefetchWindow = -1
        if (cancelOpenSession) {
            openSessionToken?.cancel()
            openSessionToken = null
            openSessionInFlight = false
        }
    }

    private fun finishTask() {
        if (activeTasks.decrementAndGet() <= 0) {
            synchronized(idleMonitor) {
                idleMonitor.notifyAll()
            }
        }
    }

    @Throws(InterruptedException::class)
    fun awaitIdle(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + max(0L, timeoutMs)
        synchronized(idleMonitor) {
            while (activeTasks.get() > 0 || hasPendingSeek()) {
                val rem = deadline - System.currentTimeMillis()
                if (rem <= 0L) return false
                idleMonitor.wait(min(rem, 20L))
            }
            return true
        }
    }

    private fun hasPendingSeek(): Boolean {
        synchronized(lock) {
            val f = pendingSeekFuture
            return f != null && !f.isDone()
        }
    }

    fun getSessionEpoch(): Int {
        synchronized(lock) {
            return sessionEpoch
        }
    }

    fun getSession410RefreshCount(): Int {
        synchronized(lock) {
            return session410RefreshCount
        }
    }

    fun getCachedWindowCount(): Int {
        synchronized(lock) {
            return windowCache.size
        }
    }

    fun getTotalCachedItemCount(): Int {
        synchronized(lock) {
            return totalCachedItems
        }
    }

    fun isWindowCached(windowIndex: Int): Boolean {
        synchronized(lock) {
            return windowCache.containsKey(windowIndex)
        }
    }

    fun getCurrentSession(): EpisodeSession? {
        synchronized(lock) {
            return activeSession
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            cancelInFlightLocked(true)
            windowCache.clear()
            retried410Windows.clear()
            invalidateFastWindowLocked()
            totalCachedItems = 0
            activeSession = null
            activeRefreshFlight = null
            listener = null
        }
        KinoDanmuRuntime.unregisterTrimHook(trimHook)
        runtime.close()
    }

    // -------------------------------------------------------------------------
    // Pure-JVM Collision-Free Lane Allocator (Linear Kinematics Tail Clearance)
    // -------------------------------------------------------------------------

    fun interface TextWidthMeasurer {
        fun measureWidth(text: String?): Float
    }

    class ActiveSlot {
        @JvmField var active: Boolean = false
        @JvmField var id: String? = null
        @JvmField var text: String? = null
        @JvmField var mode: Int = 0
        @JvmField var rgbColor: Int = 0
        @JvmField var lane: Int = 0
        @JvmField var startMs: Long = 0L
        @JvmField var durationMs: Long = 0L
        @JvmField var widthPx: Float = 0f
        @JvmField var velocityPxPerMs: Double = 0.0
        @JvmField var x: Float = 0f
        @JvmField var y: Float = 0f
    }

    /**
     * Zero-allocation-per-frame collision-free danmu layout engine enforcing >= 24px clearance at
     * both right entry (`x = W_view`) and left tail exit (`x = 0`).
     */
    class LayoutEngine {
        private val entryClearTimeMs = DoubleArray(MAX_SUPPORTED_LANES)
        private val tailExitTimeMs = DoubleArray(MAX_SUPPORTED_LANES)
        private val prevVelocity = DoubleArray(MAX_SUPPORTED_LANES)
        private val topPinnedUntilMs = LongArray(MAX_SUPPORTED_LANES)
        private val bottomPinnedUntilMs = LongArray(MAX_SUPPORTED_LANES)
        private val slots = Array(MAX_ACTIVE_SLOTS) { ActiveSlot() }
        private val activeIdSet = HashSet<String>(MAX_ACTIVE_SLOTS * 2)
        private val droppedIds = arrayOfNulls<String>(DROPPED_RING_SIZE)
        private val droppedIdSet = HashSet<String>(DROPPED_RING_SIZE * 2)
        private val recentTextHashes = IntArray(RECENT_DEDUP_RING_SIZE)
        private val recentTextTimesMs = LongArray(RECENT_DEDUP_RING_SIZE)

        private var droppedCursor = 0
        private var recentDedupCursor = 0
        private var activeCount = 0
        private var lastEffectiveMs = Long.MIN_VALUE
        private var lastViewW = -1
        private var lastViewH = -1
        private var lastFontSizePx = -1f
        private var lastTopInsetPx = -1f
        private var lastBottomSafeInsetPx = -1f

        init {
            reset()
        }

        fun reset() {
            for (i in 0 until MAX_SUPPORTED_LANES) {
                entryClearTimeMs[i] = Double.NEGATIVE_INFINITY
                tailExitTimeMs[i] = Double.NEGATIVE_INFINITY
                prevVelocity[i] = 0.0
                topPinnedUntilMs[i] = Long.MIN_VALUE
                bottomPinnedUntilMs[i] = Long.MIN_VALUE
            }
            for (i in 0 until MAX_ACTIVE_SLOTS) {
                slots[i].active = false
                slots[i].id = null
                slots[i].text = null
            }
            activeIdSet.clear()
            for (i in 0 until DROPPED_RING_SIZE) {
                droppedIds[i] = null
            }
            droppedIdSet.clear()
            for (i in 0 until RECENT_DEDUP_RING_SIZE) {
                recentTextHashes[i] = 0
                recentTextTimesMs[i] = Long.MIN_VALUE
            }
            droppedCursor = 0
            recentDedupCursor = 0
            activeCount = 0
            lastEffectiveMs = Long.MIN_VALUE
        }

        fun allocateScrollLane(
            startMs: Long,
            viewWidthPx: Float,
            textWidthPx: Float,
            durationMs: Long,
            maxRows: Int
        ): Int {
            val rows = max(MIN_ROWS, min(MAX_SUPPORTED_LANES, maxRows))
            val vCurr = (viewWidthPx + textWidthPx) / durationMs.toDouble()
            val arriveLeftMs = startMs + (viewWidthPx / vCurr)
            for (r in 0 until rows) {
                if (startMs.toDouble() < entryClearTimeMs[r]) continue
                if (vCurr > prevVelocity[r] && arriveLeftMs < tailExitTimeMs[r]) continue
                entryClearTimeMs[r] = startMs + (textWidthPx + CLEARANCE_PX) / vCurr
                tailExitTimeMs[r] = startMs + durationMs + (CLEARANCE_PX / vCurr)
                prevVelocity[r] = vCurr
                return r
            }
            return -1
        }

        fun allocateTopLane(startMs: Long, maxRows: Int): Int {
            val rows = max(MIN_ROWS, min(MAX_SUPPORTED_LANES, maxRows))
            for (r in 0 until rows) {
                if (startMs >= topPinnedUntilMs[r]) {
                    topPinnedUntilMs[r] = startMs + PINNED_DURATION_MS
                    return r
                }
            }
            return -1
        }

        fun allocateBottomLane(startMs: Long, maxRows: Int): Int {
            val rows = max(MIN_ROWS, min(MAX_SUPPORTED_LANES, maxRows))
            for (r in 0 until rows) {
                if (startMs >= bottomPinnedUntilMs[r]) {
                    bottomPinnedUntilMs[r] = startMs + PINNED_DURATION_MS
                    return r
                }
            }
            return -1
        }

        /**
         * Updates active slots for the current frame with zero object allocations. If an optional
         * [entryBlockFilter] is supplied (for unfiltered candidate feeds), each newly arriving
         * danmu is evaluated AT MOST ONCE on entry and recorded in `droppedIds`.
         *
         * @return number of active visible slots stored in [getSlots]
         */
        @JvmOverloads
        fun step(
            effectiveMs: Long,
            candidates: List<DanmuItem>?,
            viewW: Int,
            viewH: Int,
            fontSizePx: Float,
            topInsetPx: Float,
            bottomSafeInsetPx: Float,
            area: Float,
            platformRowCap: Int,
            maxOnScreenItems: Int,
            scrollDurationMs: Long,
            showScroll: Boolean,
            showTop: Boolean,
            showBottom: Boolean,
            measurer: TextWidthMeasurer,
            entryBlockFilter: BlockFilter? = null
        ): Int {
            if (viewW <= 0 || viewH <= 0 || effectiveMs < 0L) {
                reset()
                return 0
            }
            val maxRows = computeMaxRows(
                viewH,
                topInsetPx,
                bottomSafeInsetPx,
                area,
                fontSizePx,
                platformRowCap
            )
            // Do NOT include maxRows/area here: adaptive TV row steps (6->4->2 / +1 recovery)
            // must only constrain NEW admissions so already in-flight danmu never reset or
            // teleport.
            val geometryChanged = viewW != lastViewW ||
                viewH != lastViewH ||
                abs(fontSizePx - lastFontSizePx) > 0.25f ||
                abs(topInsetPx - lastTopInsetPx) > 0.5f ||
                abs(bottomSafeInsetPx - lastBottomSafeInsetPx) > 0.5f
            val timeJumped = lastEffectiveMs != Long.MIN_VALUE &&
                (effectiveMs < lastEffectiveMs - 100L || effectiveMs > lastEffectiveMs + 3000L)
            if (geometryChanged || timeJumped) {
                reset()
                lastViewW = viewW
                lastViewH = viewH
                lastFontSizePx = fontSizePx
                lastTopInsetPx = topInsetPx
                lastBottomSafeInsetPx = bottomSafeInsetPx
            }
            lastEffectiveMs = effectiveMs

            // 1. Expire finished or mode-disabled slots in place
            var count = 0
            for (i in 0 until MAX_ACTIVE_SLOTS) {
                val slot = slots[i]
                if (!slot.active) continue
                val age = effectiveMs - slot.startMs
                val modeDisabled = (slot.mode == 1 && !showScroll) ||
                    (slot.mode == 5 && !showTop) ||
                    (slot.mode == 4 && !showBottom)
                if (modeDisabled || age < 0L || age > slot.durationMs) {
                    slot.id?.let { activeIdSet.remove(it) }
                    slot.active = false
                    slot.id = null
                    slot.text = null
                } else {
                    count++
                }
            }
            activeCount = count

            // 2. Admit newly arrived candidates
            val itemCap = max(1, min(MAX_ACTIVE_SLOTS, maxOnScreenItems))
            val hasEntryFilter = entryBlockFilter != null && !entryBlockFilter.isEmpty()
            if (candidates != null) {
                val n = candidates.size
                for (i in 0 until n) {
                    val item = candidates[i]
                    val age = effectiveMs - item.timeMs
                    if (age < 0L) break
                    val mode = item.mode
                    if (mode == 1 && !showScroll) continue
                    if (mode == 5 && !showTop) continue
                    if (mode == 4 && !showBottom) continue
                    val duration = if (mode == 4 || mode == 5) PINNED_DURATION_MS else scrollDurationMs
                    if (age > duration) continue
                    if (isTrackedOrDropped(item.id)) continue
                    if (hasEntryFilter && entryBlockFilter?.isBlocked(item.text) == true) {
                        recordDropped(item.id)
                        continue
                    }

                    if (activeCount >= itemCap) {
                        recordDropped(item.id)
                        continue
                    }
                    if (activeCount >= DUPLICATE_SUPPRESS_MIN_ACTIVE &&
                        isDuplicateFlood(item.text, item.timeMs)
                    ) {
                        recordDropped(item.id)
                        continue
                    }
                    val widthPx = measurer.measureWidth(item.text)
                    val bottomRows = max(MIN_ROWS, min(maxRows, (maxRows + 1) / 2))
                    val lane = when (mode) {
                        5 -> allocateTopLane(item.timeMs, maxRows)
                        4 -> allocateBottomLane(item.timeMs, bottomRows)
                        else -> allocateScrollLane(item.timeMs, viewW.toFloat(), widthPx, duration, maxRows)
                    }
                    if (lane < 0) {
                        recordDropped(item.id)
                        continue
                    }
                    val free = findFreeSlot()
                    if (free == null) {
                        recordDropped(item.id)
                        continue
                    }
                    free.active = true
                    free.id = item.id
                    item.id?.let { activeIdSet.add(it) }
                    recordAdmittedText(item.text, item.timeMs)
                    free.text = item.text
                    free.mode = mode
                    free.rgbColor = item.rgbColor
                    free.lane = lane
                    free.startMs = item.timeMs
                    free.durationMs = duration
                    free.widthPx = widthPx
                    free.velocityPxPerMs = (viewW + widthPx) / duration.toDouble()
                    activeCount++
                }
            }

            // 3. Update draw coordinates for active slots
            val lineHeightPx = fontSizePx * LINE_HEIGHT_FACTOR
            val baselineOffsetPx = fontSizePx * 0.22f
            val safeBottom = max(0f, bottomSafeInsetPx)
            for (i in 0 until MAX_ACTIVE_SLOTS) {
                val slot = slots[i]
                if (!slot.active) continue
                val age = effectiveMs - slot.startMs
                when (slot.mode) {
                    5 -> {
                        slot.x = (viewW - slot.widthPx) * 0.5f
                        slot.y = topInsetPx + (slot.lane + 1) * lineHeightPx - baselineOffsetPx
                    }
                    4 -> {
                        slot.x = (viewW - slot.widthPx) * 0.5f
                        slot.y = viewH - safeBottom - slot.lane * lineHeightPx - baselineOffsetPx
                    }
                    else -> {
                        slot.x = (viewW - slot.velocityPxPerMs * age).toFloat()
                        slot.y = topInsetPx + (slot.lane + 1) * lineHeightPx - baselineOffsetPx
                    }
                }
            }
            return activeCount
        }

        fun getSlots(): Array<ActiveSlot> = slots

        fun getActiveCount(): Int = activeCount

        fun purgeBlocked(filter: BlockFilter?) {
            if (filter == null || filter.isEmpty()) return
            var remaining = 0
            for (i in 0 until MAX_ACTIVE_SLOTS) {
                val s = slots[i]
                if (!s.active) continue
                if (filter.isBlocked(s.text)) {
                    s.id?.let { activeIdSet.remove(it) }
                    s.active = false
                    s.id = null
                    s.text = null
                } else {
                    remaining++
                }
            }
            activeCount = remaining
        }

        fun onBlockFilterChanged(filter: BlockFilter?) {
            purgeBlocked(filter)
            for (i in 0 until DROPPED_RING_SIZE) {
                droppedIds[i] = null
            }
            droppedIdSet.clear()
            droppedCursor = 0
        }

        private fun isTrackedOrDropped(id: String?): Boolean {
            if (id == null) return false
            return activeIdSet.contains(id) || droppedIdSet.contains(id)
        }

        private fun recordDropped(id: String?) {
            if (id == null) return
            val evicted = droppedIds[droppedCursor]
            if (evicted != null && evicted != id) {
                droppedIdSet.remove(evicted)
            }
            droppedIds[droppedCursor] = id
            droppedIdSet.add(id)
            droppedCursor = (droppedCursor + 1) % DROPPED_RING_SIZE
        }

        private fun isDuplicateFlood(text: String?, timeMs: Long): Boolean {
            if (text.isNullOrBlank()) return false
            val h = normalizedTextHash(text)
            for (i in 0 until RECENT_DEDUP_RING_SIZE) {
                if (recentTextHashes[i] == h) {
                    val dt = timeMs - recentTextTimesMs[i]
                    if (dt in 0L..DUPLICATE_FLOOD_WINDOW_MS) {
                        return true
                    }
                }
            }
            return false
        }

        private fun recordAdmittedText(text: String?, timeMs: Long) {
            if (text.isNullOrBlank()) return
            recentTextHashes[recentDedupCursor] = normalizedTextHash(text)
            recentTextTimesMs[recentDedupCursor] = timeMs
            recentDedupCursor = (recentDedupCursor + 1) % RECENT_DEDUP_RING_SIZE
        }

        private fun normalizedTextHash(text: String): Int {
            var h = 1
            for (i in 0 until text.length) {
                val c = text[i]
                if (c <= ' ') continue
                h = 31 * h + c.lowercaseChar().code
            }
            return h
        }

        private fun findFreeSlot(): ActiveSlot? {
            for (i in 0 until MAX_ACTIVE_SLOTS) {
                if (!slots[i].active) return slots[i]
            }
            return null
        }

        companion object {
            const val MIN_ROWS = 2
            const val MAX_SUPPORTED_LANES = 24
            const val MAX_ACTIVE_SLOTS = 384
            const val CLEARANCE_PX = 24.0f
            const val LINE_HEIGHT_FACTOR = 1.42f
            const val PINNED_DURATION_MS = 4000L
            const val MOBILE_BASE_SCROLL_MS = 7600L
            const val TV_BASE_SCROLL_MS = 8200L
            private const val DROPPED_RING_SIZE = 1024
            private const val RECENT_DEDUP_RING_SIZE = 32
            private const val DUPLICATE_FLOOD_WINDOW_MS = 1800L
            private const val DUPLICATE_SUPPRESS_MIN_ACTIVE = 4

            @JvmStatic
            fun computeMaxRows(
                viewHeightPx: Int,
                topInsetPx: Float,
                bottomSafeInsetPx: Float,
                area: Float,
                fontSizePx: Float,
                platformRowCap: Int
            ): Int {
                val cap = max(MIN_ROWS, min(MAX_SUPPORTED_LANES, platformRowCap))
                if (viewHeightPx <= 0 || fontSizePx <= 0f) return MIN_ROWS
                val clampedArea = max(0.25f, min(1.0f, area))
                val bottomReserve = max(0f, bottomSafeInsetPx)
                val usableH = max(0f, viewHeightPx - max(0f, topInsetPx) - bottomReserve)
                val computed = floor(((usableH * clampedArea) / (fontSizePx * LINE_HEIGHT_FACTOR)).toDouble()).toInt()
                return max(MIN_ROWS, min(cap, computed))
            }

            @JvmStatic
            fun computeScrollDurationMs(isTv: Boolean, speedMultiplier: Float): Long {
                val mult = max(0.5f, min(2.0f, speedMultiplier))
                val base = if (isTv) TV_BASE_SCROLL_MS else MOBILE_BASE_SCROLL_MS
                return max(2500L, (base / mult).roundToLong())
            }
        }
    }

    // -------------------------------------------------------------------------
    // TV P90 Frame-Time Adaptive Lane Degradation (Zero Allocations)
    // -------------------------------------------------------------------------

    /**
     * Tracks 30-frame P90 intervals on Android TV to keep low-end ARM32 boxes >= 50fps:
     * 2 consecutive 30-frame windows with `P90 > 20.0ms` drop 2 rows (min 2 rows / 20 items);
     * 180 consecutive frames (6 windows) with `P90 < 15.5ms` recover +1 row up to ceiling.
     */
    class FramePacingMonitor @JvmOverloads constructor(configuredTvRows: Int = TV_DEFAULT_ROWS) {
        private val samples = DoubleArray(WINDOW_FRAMES)
        private val scratch = DoubleArray(WINDOW_FRAMES)
        private var sampleCount = 0
        private var ceilingRows: Int = max(TV_MIN_ROWS, min(TV_MAX_ROWS, configuredTvRows))
        private var effectiveMaxRows: Int = ceilingRows
        private var effectiveMaxItems: Int = computeItemsForRows(effectiveMaxRows)
        private var highLatencyWindowStreak = 0
        private var lowLatencyFrameStreak = 0
        private var lastP90Ms = 0.0

        fun setCeilingRows(configuredTvRows: Int) {
            ceilingRows = max(TV_MIN_ROWS, min(TV_MAX_ROWS, configuredTvRows))
            if (effectiveMaxRows > ceilingRows) {
                effectiveMaxRows = ceilingRows
                effectiveMaxItems = computeItemsForRows(effectiveMaxRows)
            }
        }

        fun reset() {
            sampleCount = 0
            highLatencyWindowStreak = 0
            lowLatencyFrameStreak = 0
            effectiveMaxRows = ceilingRows
            effectiveMaxItems = computeItemsForRows(effectiveMaxRows)
            lastP90Ms = 0.0
        }

        fun recordFrameIntervalMs(dtMs: Double): Boolean {
            if (dtMs <= 0.0 || dtMs > 250.0) return false
            samples[sampleCount++] = dtMs
            if (sampleCount < WINDOW_FRAMES) return false
            sampleCount = 0

            System.arraycopy(samples, 0, scratch, 0, WINDOW_FRAMES)
            // In-place insertion sort (zero allocations)
            for (i in 1 until WINDOW_FRAMES) {
                val key = scratch[i]
                var j = i - 1
                while (j >= 0 && scratch[j] > key) {
                    scratch[j + 1] = scratch[j]
                    j--
                }
                scratch[j + 1] = key
            }
            // Nearest-rank P90 of 30 samples = index 26 (27th smallest)
            val p90 = scratch[26]
            lastP90Ms = p90
            val prevRows = effectiveMaxRows

            if (p90 > DEGRADE_P90_MS) {
                highLatencyWindowStreak++
                lowLatencyFrameStreak = 0
                if (highLatencyWindowStreak >= DEGRADE_STREAK_WINDOWS) {
                    effectiveMaxRows = max(TV_MIN_ROWS, effectiveMaxRows - 2)
                    effectiveMaxItems = computeItemsForRows(effectiveMaxRows)
                    highLatencyWindowStreak = 0
                }
            } else if (p90 < RECOVER_P90_MS) {
                highLatencyWindowStreak = 0
                lowLatencyFrameStreak += WINDOW_FRAMES
                if (lowLatencyFrameStreak >= RECOVER_CONSECUTIVE_FRAMES) {
                    effectiveMaxRows = min(ceilingRows, effectiveMaxRows + 1)
                    effectiveMaxItems = computeItemsForRows(effectiveMaxRows)
                    lowLatencyFrameStreak = 0
                }
            } else {
                highLatencyWindowStreak = 0
                lowLatencyFrameStreak = 0
            }
            return effectiveMaxRows != prevRows
        }

        fun getEffectiveMaxRows(): Int = effectiveMaxRows

        fun getEffectiveMaxItems(): Int = effectiveMaxItems

        fun getLastP90Ms(): Double = lastP90Ms

        companion object {
            const val WINDOW_FRAMES = 30
            const val DEGRADE_P90_MS = 20.0
            const val RECOVER_P90_MS = 15.5
            const val DEGRADE_STREAK_WINDOWS = 2
            const val RECOVER_CONSECUTIVE_FRAMES = 180
            const val TV_MIN_ROWS = 2
            const val TV_DEFAULT_ROWS = 6
            const val TV_MAX_ROWS = 8
            const val TV_MIN_ITEMS = 20
            const val TV_DEFAULT_ITEMS = 48

            private fun computeItemsForRows(rows: Int): Int {
                if (rows <= TV_MIN_ROWS) return TV_MIN_ITEMS
                if (rows >= TV_DEFAULT_ROWS) return TV_DEFAULT_ITEMS
                return max(TV_MIN_ITEMS, (TV_DEFAULT_ITEMS * rows) / TV_DEFAULT_ROWS)
            }
        }
    }

    /**
     * Monotonic sub-tick media clock interpolator that re-anchors smoothly whenever [playSpeed]
     * changes (e.g. M2 long-press 2.0x boost release -> 1.0x), preventing backward jumps that would
     * trigger [LayoutEngine.reset].
     */
    class SmoothClock {
        private var lastRawPos = -1
        private var smoothBasePosMs = -1L
        private var lastSampleWallMs = 0L
        private var playSpeed = 1.0f

        fun reset() {
            lastRawPos = -1
            smoothBasePosMs = -1L
            lastSampleWallMs = 0L
        }

        fun getPlaySpeed(): Float = playSpeed

        fun setPlaySpeed(speed: Float, currentRawPos: Int, playing: Boolean, wallMs: Long) {
            val clamped = max(0.5f, min(2.0f, speed))
            if (playing && lastRawPos >= 0) {
                smoothBasePosMs = sample(currentRawPos, true, wallMs)
                lastSampleWallMs = wallMs
            }
            playSpeed = clamped
        }

        fun sample(raw: Int, playing: Boolean, wallMs: Long): Long {
            if (!playing) {
                lastRawPos = raw
                smoothBasePosMs = raw.toLong()
                lastSampleWallMs = wallMs
                return raw.toLong()
            }
            if (lastRawPos < 0 || abs(raw - lastRawPos) > 1200) {
                lastRawPos = raw
                smoothBasePosMs = raw.toLong()
                lastSampleWallMs = wallMs
                return raw.toLong()
            }
            if (raw != lastRawPos) {
                val prevElapsed = max(0L, min(500L, wallMs - lastSampleWallMs))
                val prevInterp = smoothBasePosMs + (prevElapsed * playSpeed).roundToLong()
                smoothBasePosMs = if (raw >= lastRawPos && raw < prevInterp) {
                    prevInterp
                } else {
                    raw.toLong()
                }
                lastRawPos = raw
                lastSampleWallMs = wallMs
                return smoothBasePosMs
            }
            val elapsed = max(0L, min(500L, wallMs - lastSampleWallMs))
            return smoothBasePosMs + (elapsed * playSpeed).roundToLong()
        }
    }

    companion object {
        const val WINDOW_DURATION_MS = 30000
        const val MAX_COMMENT_LIFETIME_MS = 12000
        const val PREFETCH_OFFSET_MS = 18000 // 60% of 30s
        const val MAX_CACHED_WINDOWS = 24
        const val MAX_WINDOW_ITEMS = 1500
        const val MAX_TOTAL_ITEMS = 18000
        const val MAX_SESSION_410_REFRESHES = 3
        const val SEEK_DEBOUNCE_MS = 180L

        @JvmStatic
        fun computeEffectiveMs(rawPositionMs: Long, offsetMs: Long): Long = rawPositionMs + offsetMs

        @JvmStatic
        fun computeFetchWindowIndex(effectiveMs: Long): Int {
            if (effectiveMs < 0L) return 0
            return (effectiveMs / WINDOW_DURATION_MS).toInt()
        }

        @JvmStatic
        internal fun filterItems(raw: List<DanmuItem>?, filter: BlockFilter?): List<DanmuItem> {
            if (raw == null || raw.isEmpty()) return Collections.emptyList()
            if (filter == null || filter.isEmpty()) return raw
            var kept: ArrayList<DanmuItem>? = null
            val n = raw.size
            for (i in 0 until n) {
                val item = raw[i]
                if (filter.isBlocked(item.text)) {
                    if (kept == null) {
                        kept = ArrayList(max(0, n - 1))
                        for (j in 0 until i) {
                            kept.add(raw[j])
                        }
                    }
                } else if (kept != null) {
                    kept.add(item)
                }
            }
            if (kept == null) return raw
            return if (kept.isEmpty()) {
                Collections.emptyList()
            } else {
                Collections.unmodifiableList(kept)
            }
        }

        private fun appendVisibleNoAlloc(
            source: List<DanmuItem>?,
            minTimeMs: Long,
            maxTimeMs: Long,
            dest: MutableList<DanmuItem>,
            dedupLimit: Int
        ) {
            if (source == null || source.isEmpty()) return
            var lo = 0
            var hi = source.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (source[mid].timeMs < minTimeMs) lo = mid + 1 else hi = mid
            }
            for (i in lo until source.size) {
                val item = source[i]
                if (item.timeMs > maxTimeMs) break
                if (item.timeMs < minTimeMs) continue
                if (dedupLimit > 0 && containsIdInPrefix(dest, dedupLimit, item.id)) continue
                dest.add(item)
            }
        }

        private fun containsIdInPrefix(list: List<DanmuItem>, limit: Int, id: String?): Boolean {
            if (id == null) return false
            for (i in 0 until limit) {
                if (id == list[i].id) return true
            }
            return false
        }

        private fun boundWindowItems(items: List<DanmuItem>?): List<DanmuItem> {
            if (items == null || items.isEmpty()) {
                return Collections.emptyList()
            }
            return if (items.size > MAX_WINDOW_ITEMS) {
                Collections.unmodifiableList(ArrayList(items.subList(0, MAX_WINDOW_ITEMS)))
            } else {
                Collections.unmodifiableList(ArrayList(items))
            }
        }
    }
}
