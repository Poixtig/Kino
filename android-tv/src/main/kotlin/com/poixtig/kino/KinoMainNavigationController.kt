// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import com.poixtig.kino.core.KinoMemoryGuardian
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Modular Kotlin controller for MainActivity navigation stack, Detail-to-Player portal transitions,
 * onboarding overlay coordination, TV focus restoration, remote D-Pad key routing, startup crash
 * guard, watch history cache coordination, and memory pressure handling.
 * Extracted from MainActivity.java in Phase K2.
 */
object KinoMainNavigationController {
    private const val PLAYER_BACK_EXIT_WINDOW_MS = 2000L
    @Volatile private var lastPlayerBackExitMs = 0L
    @Volatile private var activeSettingsRef: java.lang.ref.WeakReference<SettingsScreen>? = null

    internal fun bindActiveSettingsScreen(screen: SettingsScreen) {
        activeSettingsRef = java.lang.ref.WeakReference(screen)
    }

    internal fun unbindActiveSettingsScreen(screen: SettingsScreen) {
        if (activeSettingsRef?.get() === screen) {
            activeSettingsRef = null
        }
    }

    private const val TV_DPAD_REPEAT_THROTTLE_MS = 85L
    internal const val TV_DPAD_RAPID_TAP_WINDOW_MS = 95L
    private var lastDpadRepeatAtMs: Long = 0L
    private var lastDpadTapAtMs: Long = 0L

    @JvmStatic
    fun isRapidDpadTap(nowMs: Long, prevTapMs: Long): Boolean {
        if (prevTapMs <= 0L) return false
        val delta = nowMs - prevTapMs
        return delta in 0L until TV_DPAD_RAPID_TAP_WINDOW_MS
    }

    private fun isIndependentPosterCardCandidate(view: View?): Boolean {
        if (view == null || view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) {
            return false
        }
        if (view is MobileDetailScreen.PortraitBackdropView ||
            view is MobileDetailScreen.PosterHookImageView ||
            view is ImmersivePoster.Backdrop
        ) {
            return false
        }
        if (view is ImmersivePoster && view.immersiveMode) {
            return false
        }
        return true
    }

    @JvmStatic
    fun resolveDetailPortalSelection(detailLayer: View?): MainActivity.DetailPortalSelection {
        if (detailLayer == null) {
            return MainActivity.DetailPortalSelection(null, null, RectF(0f, 0f, 0f, 0f), null)
        }
        val explicitCard = detailLayer.findViewWithTag<View>("detail-poster-card")
        val coverView = detailLayer.findViewWithTag<View>("detail-cover")
        val backdropView = detailLayer.findViewWithTag<View>("detail-backdrop")

        val ambientPosterView: View? =
            when {
                isIndependentPosterCardCandidate(explicitCard) -> explicitCard
                backdropView != null &&
                    backdropView.visibility == View.VISIBLE &&
                    backdropView.width > 0 &&
                    backdropView.height > 0 -> backdropView
                isIndependentPosterCardCandidate(coverView) -> coverView
                else -> null
            }

        var portalCard: View? =
            when {
                isIndependentPosterCardCandidate(explicitCard) -> explicitCard
                isIndependentPosterCardCandidate(coverView) -> coverView
                else -> null
            }

        var originPx = RectF(0f, 0f, 0f, 0f)
        var posterBitmap: Bitmap? = null
        if (portalCard != null) {
            val cardRect = Rect()
            PlayerTransitionHelper.resolveDescendantRectInRoot(detailLayer, portalCard, cardRect)
            val candidateRect = RectF(cardRect)
            if (PlayerTransitionHelper.isBoundedPosterCardRect(
                    candidateRect,
                    detailLayer.width.toFloat(),
                    detailLayer.height.toFloat(),
                )
            ) {
                val extracted = extractDetailPosterBitmap(portalCard)
                if (extracted != null && !extracted.isRecycled) {
                    originPx = candidateRect
                    posterBitmap = extracted
                }
            } else {
                portalCard = null
            }
        }
        return MainActivity.DetailPortalSelection(
            ambientPosterView,
            portalCard,
            originPx,
            posterBitmap,
        )
    }

    @JvmStatic
    fun extractDetailPosterBitmap(posterView: View?): Bitmap? {
        if (posterView is MobileDetailScreen.PortraitBackdropView) {
            val bmp = posterView.posterBitmap
            return if (bmp != null && !bmp.isRecycled) bmp else null
        }
        if (posterView is ImmersivePoster.Backdrop) {
            val wb = posterView.wideBitmap
            if (wb != null && !wb.isRecycled) {
                return wb
            }
            val rb = posterView.rawBitmap
            if (rb != null && !rb.isRecycled) {
                return rb
            }
        }
        if (posterView is ImmersivePoster) {
            val fromImage = extractImageViewBitmap(posterView.image)
            if (fromImage != null) return fromImage
            val bdrb = posterView.backdrop?.rawBitmap
            if (bdrb != null && !bdrb.isRecycled) {
                return bdrb
            }
            return null
        }
        if (posterView is ImageView) {
            return extractImageViewBitmap(posterView)
        }
        return null
    }

    private fun extractImageViewBitmap(imageView: ImageView?): Bitmap? {
        val d = imageView?.drawable ?: return null
        if (d is BitmapDrawable) {
            val bmp = d.bitmap
            return if (bmp != null && !bmp.isRecycled) bmp else null
        }
        return null
    }

    @JvmStatic
    fun openScreenNow(host: MainActivity, s: MainActivity.Screen, history: Boolean) {
        if (host.layoutReady && history && host.current != null && host.current!!.home) {
            clearStartupBootGuard(host.cacheDir)
        }
        capture(host)
        if (history && host.current != null) host.back.push(host.current)
        host.current = s
        s.render!!.run()
        restore(host, s)
    }

    @JvmStatic
    fun open(host: MainActivity, s: MainActivity.Screen?, history: Boolean) {
        host.codecWarmupAllowed = false
        host.cancelActiveTransition()
        val detailToPlayer =
            s != null &&
                s.player &&
                host.current != null &&
                !host.current!!.player &&
                !host.miniMode &&
                host.layoutReady &&
                host.root != null &&
                host.root!!.width > 0 &&
                host.root!!.height > 0
        if (!detailToPlayer || (host.isTvDevice() && (host.reduced || TvGlassTier.isWeakTvGpu()))) {
            if (s != null) openScreenNow(host, s, history)
            return
        }

        val targetScreen = s!!
        val detailLayer: View = host.root!!
        val portal = resolveDetailPortalSelection(detailLayer)
        val posterOriginPx = portal.posterOriginPx
        val posterRadiusPx = if (portal.posterBitmap != null) host.dp(16f).toFloat() else 0f
        val safeInsetsPx = Rect(0, host.statusBarHeight(), 0, host.navigationBarHeight())

        val serial = ++host.transitionSerial
        host.pendingPlayerTransition = true
        val handle =
            PlayerTransitionHelper.startDetailToPlayerTransition(
                null,
                detailLayer,
                portal.ambientPosterView,
                null,
                false,
                null,
                posterOriginPx,
                posterRadiusPx,
                safeInsetsPx,
                host.isTvDevice(),
                host.reduced,
                host.glassFreezeController,
                Runnable {
                    host.pendingPlayerTransition = false
                    if (serial != host.transitionSerial ||
                        host.isFinishing ||
                        host.isDestroyed
                    ) {
                        return@Runnable
                    }
                    host.activeTransition = null
                    openScreenNow(host, targetScreen, history)
                },
            )
        if (serial == host.transitionSerial && host.pendingPlayerTransition) {
            host.activeTransition = handle
        }
    }

    @JvmStatic
    fun capture(host: MainActivity) {
        val cur = host.current ?: return
        val f = host.currentFocus
        if (f != null && f.tag is String) {
            cur.focus = f.tag as String
        }
        if (host.scroll != null) {
            cur.scroll = host.scroll!!.scrollY
        }
    }

    @JvmStatic
    fun restore(host: MainActivity, s: MainActivity.Screen) {
        host.ui.post {
            if (host.isFinishing || host.isDestroyed || host.current !== s) return@post
            val rootView = host.root ?: return@post
            if (s.home && s.retainedHome?.composeBridge?.isMounted() == true) {
                s.retainedHome!!.composeBridge.requestFocusOnResume()
                return@post
            }
            val composeDetail = rootView.findViewWithTag<View>("tv-v17-detail-compose")
            if (composeDetail != null && composeDetail.visibility == View.VISIBLE) {
                composeDetail.requestFocus()
                host.autoFocus = composeDetail
                return@post
            }
            if (host.scroll != null && host.scroll!!.scrollY != s.scroll) {
                host.scroll!!.scrollTo(0, s.scroll)
                if (host.homeDock != null && s.home) {
                    host.homeDock!!.syncScrollYImmediate(s.scroll)
                }
            }
            var target: View? =
                if (s.focus == null) null else host.root!!.findViewWithTag(s.focus)
            if (target != null &&
                (!target.isShown ||
                    !target.isFocusable ||
                    !target.isEnabled ||
                    isInsideBlockedDescendant(target))
            ) {
                target = findVisibleFocusableByTag(host.root, s.focus)
            }
            if (target != null) {
                if (!target.hasFocus()) target.requestFocus()
                host.autoFocus = target
            } else {
                var first = host.tvInitialFocus
                if (first != null &&
                    (!first.isAttachedToWindow ||
                        !first.isShown ||
                        !first.isFocusable ||
                        !first.isEnabled)
                ) {
                    first = null
                }
                if (first == null) first = host.root!!.findViewWithTag("primary")
                if (first == null) first = host.root!!.findViewWithTag("detail-play")
                if (first == null && s.home) {
                    first = s.retainedHome?.topTarget()
                    if (first == null) first = host.root!!.findViewWithTag("home-tab:0")
                    if (first == null) first = host.root!!.findViewWithTag("source-switcher")
                }
                if (first != null && (!first.isShown || !first.isFocusable || !first.isEnabled)) {
                    first = null
                }
                if (first == null) first = host.root!!.findViewWithTag("nav-home")
                if (first == null) {
                    val bodyView = host.body
                    if (bodyView != null) {
                        val available = ArrayList<View>()
                        bodyView.addFocusables(available, View.FOCUS_FORWARD)
                        if (available.isNotEmpty()) first = available[0]
                    }
                }
                first?.requestFocus()
                host.autoFocus = first
            }
        }
    }

    private fun isInsideBlockedDescendant(view: View?): Boolean {
        var p = view?.parent
        while (p is ViewGroup) {
            if (p.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                return true
            }
            p = p.parent
        }
        return false
    }

    @JvmStatic
    fun findVisibleFocusableByTag(node: View?, tag: Any?): View? {
        if (node == null || tag == null) return null
        if (node.visibility != View.VISIBLE || !node.isShown) return null
        if (tag == node.tag && node.isFocusable && node.isEnabled) {
            return node
        }
        if (node is ViewGroup) {
            if (node.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                return null
            }
            for (i in 0 until node.childCount) {
                val found = findVisibleFocusableByTag(node.getChildAt(i), tag)
                if (found != null) return found
            }
        }
        return null
    }

    @JvmStatic
    fun renderReturn(host: MainActivity, screen: MainActivity.Screen?) {
        if (host.isTvDevice() &&
            (screen == null ||
                screen.home ||
                screen.retainedHome != null ||
                screen.retainedSearch != null)
        ) {
            PlaybackControls.resetTvSessionSpeed()
        }
        if (screen == null) return
        if (host.isTvDevice() && screen.retainedHome != null && screen.retainedHome!!.resume()) {
            return
        }
        val retainedDetail = if (host.isTvDevice()) screen.retainedDetailRoot else null
        if (retainedDetail != null) {
            val prevFocus = screen.retainedDetailFocus
            screen.retainedDetailRoot = null
            screen.retainedDetailFocus = null
            host.root = retainedDetail
            host.presentRoot(retainedDetail, true)
            host.ui.post {
                if (prevFocus != null && UiCompat.isAttached(prevFocus)) {
                    prevFocus.requestFocus()
                } else {
                    retainedDetail.requestFocus()
                }
            }
            return
        }
        screen.render!!.run()
    }

    /**
     * Handles Activity back navigation. Returns `true` if handled, or `false` if the caller
     * should invoke `super.onBackPressed()`.
     */
    @JvmStatic
    fun handleBackPressed(host: MainActivity): Boolean {
        if (!host.layoutReady && host.current == null) {
            return false
        }
        if (host.searchScreen != null && host.searchScreen!!.handleBackPressed()) {
            return true
        }
        val activeSettings = activeSettingsRef?.get()
        if (activeSettings != null && activeSettings.handleTvBackToCategoryRail()) {
            return true
        }
        if (host.pendingPlayerTransition) {
            host.cancelActiveTransition()
            return true
        }
        host.cancelActiveTransition()
        if (host.markerHost != null) {
            host.markerHost!!.cancel()
            return true
        }
        if (host.current != null && host.current!!.player && !host.miniMode && host.playerLocked) {
            PlaybackController.revealLockedHint(host)
            return true
        }
        if (host.playbackLoading != null) {
            host.changingMiniEpisode = false
            host.pendingHistoryMigration = null
            host.clearPlaybackLoading()
            host.cancelPageRequests()
            host.stopWeb()
            if (host.current != null && host.current!!.player && !host.prepared) {
                host.playerChrome?.setLoading(false)
                host.playStatus?.text = "已取消加载"
                host.showControls(true)
            }
            return true
        }
        if (host.current != null && host.current!!.player) {
            if (!host.miniMode && host.playbackControls != null) {
                if (host.playerChrome != null && host.playerChrome!!.terminalError) {
                    host.leavePlayback()
                    return true
                }
                if (host.controlsVisible) {
                    lastPlayerBackExitMs = 0L
                    host.showControls(false)
                } else if (host.isLive() || host.isCast()) {
                    lastPlayerBackExitMs = 0L
                    host.leavePlayback()
                } else if (host.isTvDevice()) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (lastPlayerBackExitMs > 0L && now - lastPlayerBackExitMs <= PLAYER_BACK_EXIT_WINDOW_MS) {
                        lastPlayerBackExitMs = 0L
                        host.leavePlayback()
                    } else {
                        lastPlayerBackExitMs = now
                        host.toast("再按一次返回退出播放")
                    }
                } else {
                    host.minimizePlayback()
                }
                return true
            }
            if (host.miniMode) {
                host.releasePlayer()
                host.pendingHistoryMigration = null
                if (!host.back.isEmpty() &&
                    !host.back.peek().home &&
                    host.back.peek().retainedSearch == null
                ) {
                    host.back.pop()
                }
                if (!host.back.isEmpty()) {
                    host.current = host.back.pop()
                    renderReturn(host, host.current)
                    restore(host, host.current!!)
                } else {
                    host.current = MainActivity.Screen(Runnable { host.home() })
                    renderReturn(host, host.current)
                }
                return true
            }
        }
        if (host.current != null && host.current!!.home) {
            if (host.isTvDevice() && host.current!!.retainedHome != null) {
                if (host.current!!.retainedHome!!.returnLibraryToCategories()) {
                    return true
                }
                if (host.current!!.retainedHome!!.returnCuratedToTop()) {
                    return true
                }
            }
            if (host.isTvDevice()) {
                host.confirmExitApp()
                return true
            }
            host.releasePlayer()
            host.exitApp()
            return true
        }
        if (!host.back.isEmpty()) {
            capture(host)
            host.current = host.back.pop()
            renderReturn(host, host.current)
            restore(host, host.current!!)
        } else if (host.isTvDevice()) {
            host.confirmExitApp()
        } else {
            host.releasePlayer()
            host.exitApp()
        }
        return true
    }

    @JvmStatic
    fun recordStartupBootGuard(cacheDir: File?): Int {
        if (cacheDir == null) return 0
        val guard = File(cacheDir, MainActivity.STARTUP_BOOT_GUARD_FILE)
        var prior = 0
        if (guard.isFile) {
            try {
                FileInputStream(guard).use { input ->
                    val b = input.read()
                    prior = if (b in '1'.code..'9'.code) b - '0'.code else 1
                }
            } catch (_: Throwable) {
                prior = 1
            }
        }
        val next = minOf(9, prior + 1)
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            FileOutputStream(guard).use { out ->
                out.write('0'.code + next)
                out.flush()
            }
        } catch (_: Throwable) {
        }
        return prior
    }

    @JvmStatic
    fun clearStartupBootGuard(cacheDir: File?) {
        if (cacheDir == null) return
        try {
            val guard = File(cacheDir, MainActivity.STARTUP_BOOT_GUARD_FILE)
            if (guard.exists()) guard.delete()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun purgeVolatileCrashCaches(cacheDir: File?) {
        if (cacheDir == null || !cacheDir.isDirectory) return
        try {
            val entries = cacheDir.listFiles() ?: return
            for (f in entries) {
                val name = f.name
                if ("home_snap_v1" == name ||
                    "detail_v1" == name ||
                    "posters_v2" == name ||
                    "tv_curated_home_v1.json" == name ||
                    name.startsWith("tv_wide_v5_") ||
                    name.startsWith("mob_hd_poster_v4_")
                ) {
                    deleteRecursivelyQuiet(f)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun deleteRecursivelyQuiet(target: File?) {
        if (target == null || !target.exists()) return
        if (target.isDirectory) {
            val children = target.listFiles()
            if (children != null) {
                for (child in children) deleteRecursivelyQuiet(child)
            }
        }
        try {
            target.delete()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun clearRecoveredCrashSite(prefs: SharedPreferences?) {
        if (prefs == null) return
        val crashed = prefs.getString(Prefs.LOADING_SITE, "")
        val selected = prefs.getString(Prefs.SELECTED_SITE, "")
        val preferred = prefs.getString(Prefs.PREFERRED_SITE, "")
        val editor = prefs.edit().putString(Prefs.LOADING_SITE, "").putString(Prefs.SELECTED_SITE, "")
        if (!preferred.isNullOrEmpty()) {
            val badKey = if (!crashed.isNullOrEmpty()) crashed else selected
            if (!badKey.isNullOrEmpty() &&
                (preferred == badKey || preferred.startsWith("$badKey\n"))
            ) {
                editor.putString(Prefs.PREFERRED_SITE, "")
            }
        }
        editor.apply()
    }

    @JvmStatic
    fun historyPersistence(host: MainActivity): WatchHistory.Persistence {
        val targetPrefs = host.prefs
        return object : WatchHistory.Persistence {
            override fun readRaw(): String {
                return targetPrefs?.getString(Prefs.WATCH_HISTORY, "[]") ?: "[]"
            }

            override fun readCorruptedPref(): Boolean {
                return targetPrefs != null &&
                    targetPrefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)
            }

            override fun writeState(historyJson: String, corrupted: Boolean) {
                if (targetPrefs == null) return
                targetPrefs
                    .edit()
                    .putString(Prefs.WATCH_HISTORY, historyJson)
                    .putBoolean(WatchHistory.CORRUPTED_PREF, corrupted)
                    .apply()
            }
        }
    }

    @JvmStatic
    fun invalidateWatchHistoryCache(host: MainActivity) {
        synchronized(MainActivity.WATCH_HISTORY_CACHE_LOCK) {
            host.cachedWatchHistoryRaw = null
            host.cachedWatchHistoryEntries = null
        }
    }

    @JvmStatic
    fun prewarmWatchHistoryCacheAsync(host: MainActivity) {
        if (host.privateMode || host.prefs == null) return
        try {
            if (host.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)) return
            val raw = host.prefs.getString(Prefs.WATCH_HISTORY, "[]") ?: "[]"
            synchronized(MainActivity.WATCH_HISTORY_CACHE_LOCK) {
                if (host.cachedWatchHistoryEntries != null && raw == host.cachedWatchHistoryRaw) {
                    return
                }
            }
            if (WatchHistory.isMalformed(raw)) return
            val parsed = WatchHistory.read(raw, null)
            synchronized(MainActivity.WATCH_HISTORY_CACHE_LOCK) {
                if (!WatchHistory.isCorrupted()) {
                    host.cachedWatchHistoryRaw = raw
                    host.cachedWatchHistoryEntries = parsed
                }
            }
            if (parsed.isNotEmpty()) {
                host.ui.post {
                    if (!host.isFinishing && !host.isDestroyed) {
                        host.current?.retainedHome?.composeBridge?.sync()
                    }
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun watchHistory(host: MainActivity): List<WatchHistory.Entry> {
        if (host.privateMode) return emptyList()
        if (host.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)) {
            WatchHistory.setCorrupted(true)
        }
        val raw = host.prefs.getString(Prefs.WATCH_HISTORY, "[]") ?: "[]"
        synchronized(MainActivity.WATCH_HISTORY_CACHE_LOCK) {
            val cached = host.cachedWatchHistoryEntries
            if (cached != null && !WatchHistory.isCorrupted() && raw == host.cachedWatchHistoryRaw) {
                return cached
            }
        }
        val parsed =
            WatchHistory.read(raw) { key, corruptedRaw ->
                if (!host.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)) {
                    host.prefs
                        .edit()
                        .putString(key, corruptedRaw)
                        .putBoolean(WatchHistory.CORRUPTED_PREF, true)
                        .apply()
                }
            }
        if (WatchHistory.isCorrupted()) {
            invalidateWatchHistoryCache(host)
        } else {
            synchronized(MainActivity.WATCH_HISTORY_CACHE_LOCK) {
                host.cachedWatchHistoryRaw = raw
                host.cachedWatchHistoryEntries = parsed
            }
        }
        return parsed
    }

    @JvmStatic
    fun clearWatchHistory(host: MainActivity, onUiComplete: Runnable?) {
        invalidateWatchHistoryCache(host)
        WatchHistory.setCorrupted(false)
        WatchHistory.enqueueClear(
            historyPersistence(host),
            if (onUiComplete == null) {
                null
            } else {
                Runnable {
                    host.ui.post {
                        if (!host.isFinishing && !host.isDestroyed) {
                            onUiComplete.run()
                        }
                    }
                }
            },
        )
    }

    @JvmStatic
    fun removeWatchHistory(host: MainActivity, key: String, onUiComplete: Runnable?) {
        invalidateWatchHistoryCache(host)
        WatchHistory.enqueueRemove(
            historyPersistence(host),
            key,
            if (onUiComplete == null) {
                null
            } else {
                Runnable {
                    host.ui.post {
                        if (!host.isFinishing && !host.isDestroyed) {
                            onUiComplete.run()
                        }
                    }
                }
            },
        )
    }

    @JvmStatic
    fun overwriteWatchHistory(host: MainActivity, validJson: String?): Boolean {
        val validated = WatchHistory.validateBackupJson(validJson) ?: return false
        invalidateWatchHistoryCache(host)
        WatchHistory.enqueueBackupRestore(historyPersistence(host), validated) {
            host.ui.post {
                if (!host.isFinishing && !host.isDestroyed) {
                    host.current?.retainedHome?.composeBridge?.sync()
                }
            }
        }
        return true
    }

    @JvmStatic
    fun jumpHomeTop(host: MainActivity) {
        if (host.current == null || !host.current!!.home || host.scroll == null || host.root == null) return
        var target: View? = host.current!!.retainedHome?.topTarget()
        if (target == null) target = host.root!!.findViewWithTag("home-history:0")
        if (target == null) target = host.root!!.findViewWithTag("home-tab:0")
        if (target == null) target = host.root!!.findViewWithTag("source-switcher")
        if (target == null) target = host.root!!.findViewWithTag("primary")
        if (target != null && target.isShown && target.isFocusable && target.isEnabled) {
            target.requestFocus()
            host.current!!.focus = target.tag.toString()
        }
        host.current!!.scroll = 0
        host.smoothHomeScroll(0)
    }

    @JvmStatic
    fun isMenuShortPress(action: Int, canceled: Boolean, flags: Int): Boolean {
        if (action != KeyEvent.ACTION_UP) return false
        // Certain Android TV firmwares re-inject short-press KEYCODE_MENU with internal flag
        // 0x7531 (30001), whose bits overlap KeyEvent.FLAG_CANCELED (0x20) despite a valid tap.
        val syntheticMenuTap = (flags and 0x7531) == 0x7531
        return !canceled || syntheticMenuTap
    }

    /**
     * Routes Activity key events before falling back to `super.dispatchKeyEvent(event)`.
     * Returns `true` if consumed, or `false` if caller should forward to `super.dispatchKeyEvent`.
     */
    @JvmStatic
    fun dispatchKeyEventBeforeSuper(host: MainActivity, event: KeyEvent?): Boolean {
        if (event != null &&
            host.isTvDevice() &&
            event.action == KeyEvent.ACTION_DOWN
        ) {
            val k = event.keyCode
            val isDpad =
                k == KeyEvent.KEYCODE_DPAD_UP ||
                    k == KeyEvent.KEYCODE_DPAD_DOWN ||
                    k == KeyEvent.KEYCODE_DPAD_LEFT ||
                    k == KeyEvent.KEYCODE_DPAD_RIGHT
            val isPlayerSeek =
                host.current != null &&
                    host.current!!.player &&
                    !host.miniMode &&
                    (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_DPAD_RIGHT)
            if (isDpad && !isPlayerSeek) {
                val now = android.os.SystemClock.uptimeMillis()
                if (event.repeatCount > 0) {
                    FocusMotion.noteRapidKeyRepeat()
                    if (now - lastDpadRepeatAtMs < TV_DPAD_REPEAT_THROTTLE_MS) {
                        return true
                    }
                    lastDpadRepeatAtMs = now
                } else {
                    if (isRapidDpadTap(now, lastDpadTapAtMs)) {
                        FocusMotion.noteRapidKeyRepeat()
                    }
                    lastDpadTapAtMs = now
                }
            }
        }
        if (event != null && event.action == KeyEvent.ACTION_DOWN && host.playbackControls != null) {
            host.playbackControls!!.cancelCommittedSeekPreview()
        }
        if (host.handleQuickExit(event)) return true
        if (event != null && event.action == KeyEvent.ACTION_DOWN) {
            host.markUserInteraction()
        }
        if (host.current != null && host.current!!.player && !host.miniMode && host.playerLocked) {
            if (event != null && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                PlaybackController.revealLockedHint(host)
            }
            return true
        }

        if (host.markerHost != null && host.markerHost!!.key(event)) return true

        if (host.shortcutScreen !== host.current) {
            host.homeKeys.reset()
            host.shortcutScreen = host.current
        }
        if (event != null &&
            host.searchScreen != null &&
            host.searchScreen!!.current() &&
            !host.isOwnModalDialogShowing() &&
            event.keyCode == KeyEvent.KEYCODE_MENU
        ) {
            host.homeKeys.reset()
            return host.searchScreen!!.handleMenuKey(event)
        }
        if (event != null && host.current != null && host.current!!.home) {
            val key = event.keyCode
            if (key == KeyEvent.KEYCODE_MENU) {
                host.homeKeys.reset()
                if (isMenuShortPress(event.action, event.isCanceled, event.flags)) {
                    if (host.isTvDevice() && host.homeDock != null && host.homeDock!!.topMode) {
                        host.homeDock!!.focusFromMenuKey()
                    } else {
                        host.chooseSources()
                    }
                }
                return true
            }
            if (host.isTvDevice() && event.action == KeyEvent.ACTION_DOWN) {
                val home = host.current!!.retainedHome
                if (home != null && home.composeBridge.isMounted()) {
                    host.homeKeys.reset()
                } else if (key == KeyEvent.KEYCODE_DPAD_UP && home != null) {
                    if (host.homeKeys.up(event.eventTime, event.repeatCount)) {
                        if (home.canReturnToCategoriesOnUp() && home.returnLibraryToCategories()) {
                            return true
                        }
                        if (home.isFocusAboveLibrary()) {
                            jumpHomeTop(host)
                            return true
                        }
                        if (home.returnHomeToLibraryTop()) {
                            return true
                        }
                    }
                } else if (key == KeyEvent.KEYCODE_DPAD_DOWN && home != null) {
                    if (host.homeKeys.down(event.eventTime, event.repeatCount)) {
                        if (home.jumpToLibraryFromAbove()) {
                            return true
                        }
                    }
                } else {
                    host.homeKeys.reset()
                }
            }
        }
        if (host.liveKey(event)) return true
        val feedbackFocus = host.currentFocus
        if (feedbackFocus != null && event != null) {
            val clsName = feedbackFocus.javaClass.name
            val parentName = (feedbackFocus.parent as? View)?.javaClass?.name.orEmpty()
            val isComposeHost =
                clsName.contains("ComposeView", ignoreCase = true) ||
                    parentName.contains("ComposeView", ignoreCase = true)
            if (!isComposeHost) {
                FocusMotion.key(host, feedbackFocus, event.keyCode, event)
            }
        }
        if (event != null &&
            host.isTvDevice() &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            TvFocusSound.onConfirmKey(host)
        } else if (event != null &&
            host.isTvDevice() &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            event.keyCode == KeyEvent.KEYCODE_BACK
        ) {
            TvFocusSound.onBackKey(host)
        }
        if (host.current != null && host.current!!.home && host.homeDock != null && host.homeDock!!.key(event)) {
            return true
        }
        if (host.current != null && host.current!!.home && HomeScreen.navigationKey(host, event)) {
            return true
        }
        if (host.current != null &&
            host.current!!.player &&
            !host.miniMode &&
            PlaybackController.dispatchPlaybackKey(host, event)
        ) {
            return true
        }
        if (event != null &&
            host.isTvDevice() &&
            event.action == KeyEvent.ACTION_DOWN &&
            !host.isOwnModalDialogShowing() &&
            host.current != null &&
            (!host.current!!.player || host.miniMode)
        ) {
            val k = event.keyCode
            val isNavKey =
                k == KeyEvent.KEYCODE_DPAD_UP ||
                    k == KeyEvent.KEYCODE_DPAD_DOWN ||
                    k == KeyEvent.KEYCODE_DPAD_LEFT ||
                    k == KeyEvent.KEYCODE_DPAD_RIGHT
            val curFocus = host.currentFocus
            if (isNavKey && (curFocus == null || !curFocus.isShown || !curFocus.isFocusable)) {
                restore(host, host.current!!)
                if (host.currentFocus != null) {
                    return true
                }
            }
        }
        return false
    }

    @JvmStatic
    fun onTrimMemory(host: MainActivity, level: Int) {
        ImageLoader.trimMemory(host, level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            if (host.retainedHistoryRoot !== host.root) host.detachRetainedHistoryRoot()
            ImageLoader.clearWallpaperCache()
        }
        ImmersivePoster.trimMemory(level)
        GlobalSearchScreen.trimMemory(level)
        KinoMemoryGuardian.onTrimMemory(level)
    }

    @JvmStatic
    fun onLowMemory(host: MainActivity) {
        host.images.evictAll()
        host.detachRetainedHistoryRoot()
        ImageLoader.clearWallpaperCache()
        ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        GlobalSearchScreen.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        KinoMemoryGuardian.onLowMemory()
    }
}
