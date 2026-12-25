// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.graphics.Canvas
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * TV Watch History page subsystem: custom single-view Canvas cards, theme/atlas prewarming,
 * host/pool reuse, progressive row hydration, and history entry management dialogs.
 */
internal object TvHistoryPage {

    private fun confirmClearHistory(a: MainActivity) {
        KinoHistoryDialogAndEllipsizeSupport.confirmClearHistory(a, DialogInterface.BUTTON_NEGATIVE)
    }

    private fun manageHistoryEntry(a: MainActivity, e: WatchHistory.Entry) {
        KinoHistoryDialogAndEllipsizeSupport.manageHistoryEntry(a, e)
    }

    @JvmStatic
    fun formatRemainingShort(remainingMs: Int): String =
        KinoHistoryTextAndFormatSupport.formatRemainingShort(remainingMs)

    @JvmStatic
    fun historyProgressBadge(e: WatchHistory.Entry?): String =
        if (e == null) "" else KinoHistoryTextAndFormatSupport.historyProgressBadge(e)

    @JvmStatic
    fun historyTimeSummary(e: WatchHistory.Entry?): String =
        if (e == null) "" else KinoHistoryTextAndFormatSupport.historyTimeSummary(e)

    @JvmStatic
    fun historyEntriesFingerprint(entries: List<WatchHistory.Entry>?): String =
        KinoHistoryTextAndFormatSupport.historyEntriesFingerprint(entries)

    internal class HistoryOpenProfile(@JvmField val enterNs: Long) {
        @JvmField var entriesReadNs = 0L
        @JvmField var headerDoneNs = 0L
        @JvmField var gridAttachNs = 0L
        @JvmField var firstPreDrawNs = 0L
        @JvmField var firstFramePostedNs = 0L
        @JvmField var firstCardFocusedNs = 0L
        @JvmField var firstCardFocusedMonoNs = 0L
        @JvmField var firstCardWindowIdentity = ""
        @JvmField var createHoldersTotalNs = 0L
        @JvmField var bindHoldersTotalNs = 0L
        @JvmField var textMeasureTotalNs = 0L
        @JvmField var shaderApplyTotalNs = 0L
        @JvmField var posterCacheHitTotalNs = 0L
        @JvmField var entryCount = 0
        @JvmField var holdersCreated = 0
        @JvmField var holdersBound = 0
        @JvmField var posterCacheHits = 0
        @JvmField var posterDeferredCount = 0
        @JvmField var reusedPool = false
        @JvmField var reusedHost = false
        @JvmField var firstCardTag = ""
    }

    @JvmField
    @Volatile
    var lastHistoryOpenProfile: HistoryOpenProfile? = null

    internal class PreparedHistoryText(
        @JvmField val titleText: String,
        @JvmField val subText: String,
        @JvmField val epText: String,
        @JvmField val badgeTextW: Float,
        @JvmField val progText: String,
        @JvmField val contentDesc: String,
    )

    private val PREPARED_TEXT_CACHE = LruCache<String, PreparedHistoryText>(160)
    private val THEME_LOCK = Any()
    private val PREWARM_IN_FLIGHT = AtomicBoolean(false)

    internal class TvHistoryHeaderView(
        a: MainActivity,
        private val t: TvHistoryGridSupport.TvHistoryCardTheme,
    ) : View(a) {
        private var summaryText = ""

        fun setSummaryText(text: String?) {
            val next = text ?: ""
            if (next != summaryText) {
                summaryText = next
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawText("观看历史", 0f, t.headerTitleBaseline, t.headerTitlePaint)
            if (summaryText.isNotEmpty()) {
                canvas.drawText(summaryText, t.headerSummaryLeft, t.headerSummaryBaseline, t.headerSummaryPaint)
            }
        }
    }

    internal class TvHistoryPageHost(
        @JvmField val root: FrameLayout,
        @JvmField val body: LinearLayout,
        private val headerView: TvHistoryHeaderView?,
        private val attachHeaderActions: Runnable?,
        @JvmField val grid: RecyclerView,
        @JvmField val lm: GridLayoutManager,
        @JvmField val adapter: TvHistoryGridSupport.TvHistoryGridAdapter,
        @JvmField val pool: RecyclerView.RecycledViewPool,
        @JvmField val theme: TvHistoryGridSupport.TvHistoryCardTheme,
        @JvmField val columns: Int,
    ) {
        @JvmField var headerActionsAttached = false
        @JvmField var layoutWatcherAttached = false
        @JvmField var lastFingerprint = ""

        fun ensureHeaderActionsDeferred(a: MainActivity) {
            if (headerActionsAttached || attachHeaderActions == null) return
            headerActionsAttached = true
            root.postDelayed(
                {
                    if (!a.isFinishing && !a.isDestroyed) {
                        attachHeaderActions.run()
                    }
                },
                240L,
            )
        }

        fun setSummaryText(text: String?) {
            headerView?.setSummaryText(text)
        }

        fun firstVisibleCard(): TvHistoryGridSupport.TvHistoryCardView? {
            val child = lm.findViewByPosition(0)
            if (child is TvHistoryGridSupport.TvHistoryCardView && grid.getChildAdapterPosition(child) == 0) {
                return child
            }
            if (grid.childCount > 0 && grid.getChildAt(0) is TvHistoryGridSupport.TvHistoryCardView) {
                return grid.getChildAt(0) as TvHistoryGridSupport.TvHistoryCardView
            }
            return null
        }

        fun findExactCardAtPosition(
            targetPosition: Int,
            expectedTag: String?,
        ): TvHistoryGridSupport.TvHistoryCardView? {
            val child = lm.findViewByPosition(targetPosition)
            if (child !is TvHistoryGridSupport.TvHistoryCardView) return null
            if (grid.getChildAdapterPosition(child) != targetPosition) return null
            if (expectedTag != null && expectedTag != child.tag) return null
            return child
        }
    }

    private var tvHistoryPoolRef: WeakReference<RecyclerView.RecycledViewPool>? = null
    private var tvHistoryPoolActivityId = 0
    private var tvHistoryPoolKey = 0

    @Volatile private var tvHistoryThemeRef: WeakReference<TvHistoryGridSupport.TvHistoryCardTheme>? = null
    @Volatile private var tvHistoryThemeActivityId = 0
    @Volatile private var tvHistoryThemeKey = 0

    @JvmField var tvHistoryHostRef: WeakReference<TvHistoryPageHost>? = null
    private var tvHistoryHostActivityId = 0
    private var tvHistoryHostKey = 0

    @JvmStatic
    fun invalidateTvHistoryHost(a: MainActivity?) {
        (a?.tvHistoryHostCache as? TvHistoryPageHost)?.lastFingerprint = ""
        tvHistoryHostRef?.get()?.lastFingerprint = ""
        PREPARED_TEXT_CACHE.evictAll()
    }

    private fun obtainTvHistoryTheme(
        a: MainActivity,
        cardW: Int,
        artW: Int,
        artH: Int,
    ): TvHistoryGridSupport.TvHistoryCardTheme {
        val actId = System.identityHashCode(a)
        val sdBits = java.lang.Float.floatToIntBits(a.resources.displayMetrics.scaledDensity)
        val key = (((cardW * 31 + artW) * 31 + artH) * 31) + sdBits
        val existing = tvHistoryThemeRef?.get()
        if (existing != null && tvHistoryThemeActivityId == actId && tvHistoryThemeKey == key) {
            return existing
        }
        val created = TvHistoryGridSupport.TvHistoryCardTheme(a, cardW, artW, artH)
        synchronized(THEME_LOCK) {
            val raced = tvHistoryThemeRef?.get()
            if (raced != null && tvHistoryThemeActivityId == actId && tvHistoryThemeKey == key) {
                return raced
            }
            tvHistoryThemeRef = WeakReference(created)
            tvHistoryThemeActivityId = actId
            tvHistoryThemeKey = key
            PREPARED_TEXT_CACHE.evictAll()
            return created
        }
    }

    private fun historyColumns(a: MainActivity): Int {
        val available = max(1, a.windowWidth() - a.dp(92f))
        val preferred = a.prefs.getInt(Prefs.HOME_COLUMNS, 5)
        return max(1, min(min(8, max(4, preferred)), available / max(1, a.dp(132f))))
    }

    @JvmStatic
    fun prewarmTvHistoryThemeAsync(activity: MainActivity?) {
        if (activity == null || activity.privateMode || activity.isFinishing) return
        if (!PREWARM_IN_FLIGHT.compareAndSet(false, true)) return
        val activityRef = WeakReference(activity)
        try {
            com.poixtig.kino.core.KinoCoroutines.launchDefault {
                        try {
                            val a = activityRef.get()
                            if (a == null || a.isFinishing || a.isDestroyed || a.privateMode) return@launchDefault
                            Class.forName(RecyclerView::class.java.name)
                            Class.forName(GridLayoutManager::class.java.name)
                            Class.forName(TvHistoryPageHost::class.java.name)
                            Class.forName(TvHistoryHeaderView::class.java.name)
                            Class.forName(TvHistoryGridSupport.TvHistoryCardTheme::class.java.name)
                            Class.forName(TvHistoryGridSupport.TvHistoryCardView::class.java.name)
                            Class.forName(TvHistoryGridSupport.TvHistoryCardHolder::class.java.name)
                            Class.forName(TvHistoryGridSupport.TvHistoryGridAdapter::class.java.name)
                            val columns = historyColumns(a)
                            val availPx = max(1, a.windowWidth() - a.dp(92f))
                            val cellPx = max(a.dp(116f), availPx / columns)
                            val sideMargin = a.dp(4f)
                            val padH = a.dp(5f)
                            val cardW = max(a.dp(108f), cellPx - sideMargin * 2)
                            val artWPx = max(a.dp(100f), cardW - padH * 2)
                            val artHPx = (artWPx * 1.5f).roundToInt()
                            val gridH = max(a.dp(360f), a.resources.displayMetrics.heightPixels - a.dp(112f))
                            val theme = obtainTvHistoryTheme(a, cardW, artWPx, artHPx)
                            theme.ensureFocusCardCornerAtlas()
                            theme.ensureScrimBitmap()
                            theme.ensureCornerAtlas(false)
                            theme.ensureCornerAtlas(true)
                            theme.progTextPaint.measureText("剩 99 分钟 即将看完 已看 99% 已看完 刚刚观看")
                            theme.headerTitlePaint.measureText("观看历史")
                            theme.headerSummaryPaint.measureText("31 部观看记录 · 确认继续观看，长按确认或按菜单键管理")
                            theme.subTextWarmup()
                            val entries = a.watchHistory()
                            val cap = min(entries.size, columns * 2)
                            for (i in 0 until cap) {
                                prewarmPreparedText(theme, entries[i])
                            }
                            if (a.ui != null) {
                                val tries = intArrayOf(0)
                                val warmShell =
                                    object : Runnable {
                                        override fun run() {
                                            if (a.isFinishing || a.isDestroyed || a.privateMode || a.tvHistoryHostCache != null) {
                                                return
                                            }
                                            if (a.tvStage == null || a.tvStage!!.width <= 0) {
                                                if (tries[0]++ < 6) {
                                                    a.ui.postDelayed(this, 50L)
                                                }
                                                return
                                            }
                                            try {
                                                val shell = obtainOrCreateTvHistoryHost(a, columns, theme, gridH, null)
                                                a.attachPrewarmedHistoryRoot(shell.root)
                                                a.layoutPrewarmedHistoryRoot(shell.root)
                                                val poolTarget = min(6, columns)
                                                val fillPool =
                                                    object : Runnable {
                                                        override fun run() {
                                                            if (a.isFinishing
                                                                || (Build.VERSION.SDK_INT >= 17 && a.isDestroyed)
                                                                || a.privateMode
                                                            ) {
                                                                return
                                                            }
                                                            if (shell.grid.childCount > 0) return
                                                            val cur = shell.pool.getRecycledViewCount(0)
                                                            val add = min(3, max(0, poolTarget - cur))
                                                            for (k in 0 until add) {
                                                                shell.pool.putRecycledView(
                                                                    shell.adapter.createViewHolder(shell.grid, 0)
                                                                )
                                                            }
                                                            if (shell.pool.getRecycledViewCount(0) < poolTarget) {
                                                                a.ui.postDelayed(this, 24L)
                                                            }
                                                        }
                                                    }
                                                a.ui.postDelayed(fillPool, 20L)
                                            } catch (_: Throwable) {
                                            }
                                        }
                                    }
                                a.ui.postDelayed(warmShell, 50L)
                            }
                        } catch (_: Throwable) {
                        } finally {
                            PREWARM_IN_FLIGHT.set(false)
                        }
            }
        } catch (_: Throwable) {
            PREWARM_IN_FLIGHT.set(false)
        }
    }

    private fun obtainTvHistoryPool(
        a: MainActivity,
        columns: Int,
        cardW: Int,
        cardH: Int,
        profile: HistoryOpenProfile?,
    ): RecyclerView.RecycledViewPool {
        val actId = System.identityHashCode(a)
        val key = (columns * 31 + cardW) * 31 + cardH
        val existing = tvHistoryPoolRef?.get()
        if (existing != null && tvHistoryPoolActivityId == actId && tvHistoryPoolKey == key) {
            profile?.reusedPool = true
            return existing
        }
        val pool = RecyclerView.RecycledViewPool()
        pool.setMaxRecycledViews(0, max(18, columns * 3))
        tvHistoryPoolRef = WeakReference(pool)
        tvHistoryPoolActivityId = actId
        tvHistoryPoolKey = key
        return pool
    }

    private fun obtainOrCreateTvHistoryHost(
        a: MainActivity,
        columns: Int,
        theme: TvHistoryGridSupport.TvHistoryCardTheme,
        gridH: Int,
        profile: HistoryOpenProfile?,
    ): TvHistoryPageHost {
        val actId = System.identityHashCode(a)
        val sdBits = java.lang.Float.floatToIntBits(a.resources.displayMetrics.scaledDensity)
        val key =
            ((((((columns * 31 + theme.cardW) * 31 + theme.cardH) * 31 + gridH) * 31 +
                (if (a.privateMode) 1 else 0)) * 31) + sdBits)
        val existing = (a.tvHistoryHostCache as? TvHistoryPageHost) ?: tvHistoryHostRef?.get()
        if (existing != null && tvHistoryHostActivityId == actId && tvHistoryHostKey == key) {
            if (profile != null) {
                profile.reusedHost = true
                profile.reusedPool = true
            }
            return existing
        }
        if (existing != null && existing.root.parent is ViewGroup && existing.root !== a.root) {
            (existing.root.parent as ViewGroup).removeView(existing.root)
        }

        val hostRoot = FrameLayout(a)
        hostRoot.clipChildren = false
        hostRoot.clipToPadding = false
        TvPageSurface.applyBackdrop(a, hostRoot, HomeAmbient.effectiveBgMode(a))

        val hostBody = a.vertical()
        hostBody.clipChildren = false
        hostBody.clipToPadding = false
        hostBody.setPadding(a.dp(34f), a.dp(24f), a.dp(34f), a.dp(18f))
        hostRoot.addView(hostBody, FrameLayout.LayoutParams(-1, -1))

        val headerBox = FrameLayout(a)
        headerBox.clipChildren = false
        headerBox.clipToPadding = false
        headerBox.setPadding(a.dp(12f), 0, a.dp(12f), 0)
        val headerView = TvHistoryHeaderView(a, theme)
        headerBox.addView(headerView, FrameLayout.LayoutParams(-1, -1))

        val actionsRow = a.row()
        actionsRow.clipChildren = false
        actionsRow.clipToPadding = false
        actionsRow.gravity = Gravity.CENTER_VERTICAL
        val actLp = FrameLayout.LayoutParams(-2, a.dp(40f), Gravity.END or Gravity.BOTTOM)
        actLp.bottomMargin = a.dp(6f)
        headerBox.addView(actionsRow, actLp)

        val attachHeaderActions = Runnable {
            if (actionsRow.childCount > 0) return@Runnable
            if (!a.privateMode) {
                val syncBtn = a.navButton("多端云同步", "history-cloud-sync") { CloudSyncDialog.show(a) { a.refresh() } }
                val syncLp = LinearLayout.LayoutParams(-2, a.dp(36f))
                syncLp.rightMargin = a.dp(8f)
                actionsRow.addView(syncBtn, syncLp)
            }
            val clearBtn = a.navButton("清空观看历史", "history-clear") { confirmClearHistory(a) }
            actionsRow.addView(clearBtn, LinearLayout.LayoutParams(-2, a.dp(36f)))
        }

        val hbLp = LinearLayout.LayoutParams(-1, theme.headerTotalH)
        hbLp.bottomMargin = a.dp(2f)
        hostBody.addView(headerBox, hbLp)

        val gridViewport = FrameLayout(a)
        gridViewport.tag = "history-tv-grid-viewport"
        gridViewport.clipChildren = true
        gridViewport.clipToPadding = true

        val grid = RecyclerView(a)
        grid.tag = "history-tv-grid"
        grid.clipChildren = false
        grid.clipToPadding = false
        grid.setPadding(a.dp(12f), a.dp(12f), a.dp(12f), a.dp(24f))
        grid.setHasFixedSize(true)
        grid.itemAnimator = null
        grid.isFocusable = true
        grid.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        val adapter =
            TvHistoryGridSupport.TvHistoryGridAdapter(
                a,
                Collections.emptyList(),
                theme,
                columns,
                a.generation,
                profile,
            )
        val lm =
            object : GridLayoutManager(a, columns) {
                override fun onLayoutCompleted(state: RecyclerView.State) {
                    super.onLayoutCompleted(state)
                    adapter.onGridLayoutCompleted(this)
                }
            }
        lm.isItemPrefetchEnabled = false
        lm.initialPrefetchItemCount = 0
        lm.recycleChildrenOnDetach = false
        grid.layoutManager = lm
        val pool = obtainTvHistoryPool(a, columns, theme.cardW, theme.cardH, profile)
        grid.setRecycledViewPool(pool)
        grid.adapter = adapter
        gridViewport.addView(grid, FrameLayout.LayoutParams(-1, -1))
        hostBody.addView(gridViewport, LinearLayout.LayoutParams(-1, 0, 1f))

        val host =
            TvHistoryPageHost(
                hostRoot,
                hostBody,
                headerView,
                attachHeaderActions,
                grid,
                lm,
                adapter,
                pool,
                theme,
                columns,
            )
        a.tvHistoryHostCache = host
        if (!a.privateMode) {
            a.retainedHistoryRoot = hostRoot
        }
        tvHistoryHostRef = WeakReference(host)
        tvHistoryHostActivityId = actId
        tvHistoryHostKey = key
        return host
    }

    @JvmStatic
    fun createTvHistoryCardHolder(
        a: MainActivity,
        theme: TvHistoryGridSupport.TvHistoryCardTheme,
    ): TvHistoryGridSupport.TvHistoryCardHolder {
        val card = TvHistoryGridSupport.TvHistoryCardView(a, theme)
        val holder = TvHistoryGridSupport.TvHistoryCardHolder(card)
        card.setOnClickListener {
            holder.bound?.let { CatalogScreen.resumeHistory(a, it) }
        }
        card.setOnLongClickListener {
            holder.bound?.let { manageHistoryEntry(a, it) }
            true
        }
        card.setOnKeyListener { v, key, event ->
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN && v.parent is RecyclerView) {
                val ad = (v.parent as RecyclerView).adapter
                if (ad is TvHistoryGridSupport.TvHistoryGridAdapter) {
                    ad.finishStagingImmediately()
                }
            }
            if (key == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_UP) {
                    holder.bound?.let { manageHistoryEntry(a, it) }
                }
                return@setOnKeyListener true
            }
            false
        }
        val lp = RecyclerView.LayoutParams(theme.cardW, theme.cardH)
        lp.setMargins(theme.marginH, theme.marginTop, theme.marginH, theme.marginBottom)
        card.layoutParams = lp
        return holder
    }

    @JvmStatic
    fun prewarmTvHistoryOnIdle(a: MainActivity?) {
        if (a == null || a.privateMode || a.ui == null) return
        try {
            a.worker.execute {
                try {
                    Class.forName(RecyclerView::class.java.name)
                    Class.forName(GridLayoutManager::class.java.name)
                    Class.forName(TvHistoryGridSupport.TvHistoryCardTheme::class.java.name)
                    Class.forName(TvHistoryGridSupport.TvHistoryCardView::class.java.name)
                    Class.forName(TvHistoryGridSupport.TvHistoryGridAdapter::class.java.name)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        val homeGen = a.generation
        val readyAfterSplash = booleanArrayOf(false)
        val kickoff =
            object : Runnable {
                override fun run() {
                    if (a.isFinishing
                        || a.isDestroyed
                        || a.generation != homeGen
                        || a.player != null
                        || a.sourceDialog != null
                        || a.current == null
                        || !a.current!!.home
                    ) {
                        return
                    }
                    if (!readyAfterSplash[0]) {
                        readyAfterSplash[0] = true
                        a.ui.postDelayed(this, 3600L)
                        return
                    }
                    if (a.current!!.retainedHome != null && a.current!!.retainedHome!!.busy) {
                        a.ui.postDelayed(this, 900L)
                        return
                    }
                    try {
                        val columns = historyColumns(a)
                        val availPx = max(1, a.windowWidth() - a.dp(92f))
                        val cellPx = max(a.dp(116f), availPx / columns)
                        val sideMargin = a.dp(4f)
                        val padH = a.dp(5f)
                        val cardW = max(a.dp(108f), cellPx - sideMargin * 2)
                        val artWPx = max(a.dp(100f), cardW - padH * 2)
                        val artHPx = (artWPx * 1.5f).roundToInt()
                        val gridH = max(a.dp(360f), a.resources.displayMetrics.heightPixels - a.dp(112f))
                        val theme = obtainTvHistoryTheme(a, cardW, artWPx, artHPx)
                        theme.prepareBitmapsAsync(a)
                        val host = obtainOrCreateTvHistoryHost(a, columns, theme, gridH, null)
                        a.attachPrewarmedHistoryRoot(host.root)
                        val pool = host.pool
                        val entries = a.watchHistory()
                        val visibleCap = min(entries.size, columns * 2)
                        theme.progTextPaint.measureText("剩 99 分钟 即将看完 已看 99% 已看完 刚刚观看")
                        theme.subTextWarmup()
                        val target = min(12, max(columns, visibleCap))
                        val slice = intArrayOf(0)
                        val textCursor = intArrayOf(0)
                        val step =
                            object : Runnable {
                                override fun run() {
                                    if (a.isFinishing || a.isDestroyed || a.player != null || a.sourceDialog != null || a.current == null || !a.current!!.home) {
                                        return
                                    }
                                    val now = pool.getRecycledViewCount(0)
                                    val add = min(3, max(0, target - now))
                                    for (k in 0 until add) {
                                        pool.putRecycledView(host.adapter.createViewHolder(host.grid, 0))
                                    }
                                    val textEnd = min(visibleCap, textCursor[0] + 3)
                                    for (idx in textCursor[0] until textEnd) {
                                        prewarmPreparedText(theme, entries[idx])
                                    }
                                    textCursor[0] = textEnd
                                    slice[0]++
                                    if ((pool.getRecycledViewCount(0) < target || textCursor[0] < visibleCap) && slice[0] < 6) {
                                        a.ui.postDelayed(this, 24L)
                                        return
                                    }
                                    a.ui.postDelayed(
                                        {
                                            if (a.isFinishing || a.isDestroyed || a.player != null || a.sourceDialog != null || a.current == null || !a.current!!.home) {
                                                return@postDelayed
                                            }
                                            try {
                                                val curEntries = a.watchHistory()
                                                if (curEntries.isEmpty()) return@postDelayed
                                                val fp = historyEntriesFingerprint(curEntries)
                                                if (fp != host.lastFingerprint || host.grid.childCount == 0) {
                                                    host.setSummaryText("${curEntries.size} 部观看记录 · 确认继续观看，长按确认或按菜单键管理")
                                                    host.lastFingerprint = fp
                                                    host.adapter.replaceEntriesForPrewarm(curEntries, a.generation)
                                                    host.grid.stopScroll()
                                                    host.lm.scrollToPositionWithOffset(0, 0)
                                                    a.layoutPrewarmedHistoryRoot(host.root)
                                                }
                                                val preloadCap = min(curEntries.size, 3)
                                                for (i in 0 until preloadCap) {
                                                    val e = curEntries[i]
                                                    if (e != null && !e.poster.isNullOrEmpty()) {
                                                        a.ui.postDelayed(
                                                            {
                                                                if (!a.isFinishing && a.generation == homeGen && a.current != null && a.current!!.home) {
                                                                    ImageLoader.preloadDiskCachedPoster(a, e.poster, artWPx, artHPx)
                                                                }
                                                            },
                                                            i * 45L,
                                                        )
                                                    }
                                                }
                                            } catch (_: Throwable) {
                                            }
                                        },
                                        32L,
                                    )
                                }
                            }
                        step.run()
                    } catch (_: Throwable) {
                    }
                }
            }
        a.ui.postDelayed(kickoff, 100L)
    }

    @JvmStatic
    fun historyPage(a: MainActivity) {
        val enterNs = SystemClock.elapsedRealtimeNanos()
        val profile = HistoryOpenProfile(enterNs)
        lastHistoryOpenProfile = profile
        a.pendingHistoryMigration = null
        val entries = a.watchHistory()
        profile.entriesReadNs = SystemClock.elapsedRealtimeNanos()
        profile.entryCount = entries.size
        com.poixtig.kino.compose.KinoComposeHistoryScreen.show(
            a = a,
            entries = entries,
            onOpenEntry = { entry -> CatalogScreen.resumeHistory(a, entry) },
            onManageEntry = { entry -> manageHistoryEntry(a, entry) },
            onClearAll = { confirmClearHistory(a) },
        )
    }

    @JvmStatic
    fun fastEllipsize(
        text: String?,
        paint: TextPaint,
        textSizePx: Float,
        maxWidthPx: Float,
        ellipsisWidthPx: Float,
    ): String = KinoHistoryDialogAndEllipsizeSupport.fastEllipsize(text, paint, maxWidthPx, ellipsisWidthPx)

    @JvmStatic
    fun historyCardTextCacheKey(
        e: WatchHistory.Entry,
        t: TvHistoryGridSupport.TvHistoryCardTheme,
        titleText: String?,
        ep: String?,
        subSummary: String?,
        progBadge: String?,
    ): String =
        "${e.key()}\u0000${e.updated}\u0000${e.line ?: ""}\u0000${e.index}\u0000${t.artW}\u0000" +
            "${java.lang.Float.floatToIntBits(t.titleTextSize)}\u0000$titleText\u0000$ep\u0000$subSummary\u0000$progBadge"

    private fun fastEllipsizeBounded(
        text: String?,
        paint: TextPaint,
        textSizePx: Float,
        maxWidthPx: Float,
        ellipsisWidthPx: Float,
        safeUpperCharW: Float,
    ): String =
        KinoHistoryDialogAndEllipsizeSupport.fastEllipsizeBounded(text, paint, maxWidthPx, ellipsisWidthPx, safeUpperCharW)

    @JvmStatic
    fun obtainPreparedText(
        t: TvHistoryGridSupport.TvHistoryCardTheme,
        cacheKey: String?,
        title: String?,
        sub: String?,
        ep: String?,
        prog: String?,
    ): PreparedHistoryText {
        val cached = cacheKey?.let { PREPARED_TEXT_CACHE.get(it) }
        if (cached != null) return cached
        val tText = fastEllipsizeBounded(title ?: "", t.titlePaint, t.titleTextSize, (t.artW - 4).toFloat(), t.ellipsisTitleW, t.safeUpperTitleCharW)
        val sText = fastEllipsizeBounded(sub ?: "", t.subPaint, t.subTextSize, (t.artW - 4).toFloat(), t.ellipsisSubW, t.safeUpperSubCharW)
        val pText = fastEllipsizeBounded(prog ?: "", t.progTextPaint, t.progTextSize, t.barInnerW.toFloat(), t.ellipsisProgW, t.safeUpperProgCharW)
        var eText = ""
        var bW = 0f
        if (!ep.isNullOrEmpty()) {
            val maxBadgeTextW = max(t.barInnerW * 0.4f, (t.artW - t.badgeMargin * 2 - t.badgePadH * 2).toFloat())
            val measured = FloatArray(1)
            eText = fastEllipsizeWithWidth(ep, t.badgeTextPaint, maxBadgeTextW, t.ellipsisBadgeW, measured)
            bW = measured[0]
        }
        val cd = if (!ep.isNullOrEmpty()) "$title · $ep · $sub" else "$title · $sub"
        val prep = PreparedHistoryText(tText, sText, eText, bW, pText, cd)
        if (cacheKey != null) {
            PREPARED_TEXT_CACHE.put(cacheKey, prep)
        }
        return prep
    }

    private fun prewarmPreparedText(t: TvHistoryGridSupport.TvHistoryCardTheme?, e: WatchHistory.Entry?) {
        if (t == null || e == null) return
        val titleText = if (e.title.isNullOrEmpty()) "未命名影片" else e.title
        val ep = e.episode?.trim() ?: ""
        val subSummary = historyTimeSummary(e)
        val progBadge = historyProgressBadge(e)
        val cacheKey = historyCardTextCacheKey(e, t, titleText, ep, subSummary, progBadge)
        obtainPreparedText(t, cacheKey, titleText, subSummary, ep, progBadge)
    }

    private fun fastEllipsizeWithWidth(
        text: String?,
        paint: TextPaint,
        maxWidthPx: Float,
        ellipsisWidthPx: Float,
        outWidth: FloatArray,
    ): String {
        if (text.isNullOrEmpty() || maxWidthPx <= 0f) {
            outWidth[0] = 0f
            return ""
        }
        val len = text.length
        val fit = paint.breakText(text, 0, len, true, maxWidthPx, outWidth)
        if (fit >= len) return text
        if (fit <= 1) {
            outWidth[0] = ellipsisWidthPx
            return "…"
        }
        val avail = maxWidthPx - ellipsisWidthPx
        if (avail <= 1f) {
            outWidth[0] = ellipsisWidthPx
            return "…"
        }
        val trim = paint.breakText(text, 0, fit, true, avail, outWidth)
        if (trim <= 0) {
            outWidth[0] = ellipsisWidthPx
            return "…"
        }
        outWidth[0] += ellipsisWidthPx
        return text.substring(0, trim) + "…"
    }
}
