// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.app

import android.app.ActivityManager
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import com.poixtig.kino.*
import com.poixtig.kino.core.KinoImageBudget
import java.util.concurrent.ThreadPoolExecutor

/**
 * Coordinates cold-start completion, crash-recovery checks, deferred background warmups,
 * and first-drawn startup telemetry on behalf of [MainActivity].
 */
internal object KinoMainStartupCoordinator {

    fun finishStartup(a: MainActivity, priorBootCrashes: Int) {
        val sp = a.prefs ?: return
        if (!sp.getBoolean("tv_top_nav_default_v1", false)) {
            val migration = sp.edit()
            if (!sp.contains(Prefs.TV_NAVIGATION_MODE)) {
                migration.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1)
            }
            migration.putBoolean("tv_top_nav_default_v1", true).apply()
        }
        WatchHistory.historyCorrupted = sp.getBoolean(WatchHistory.CORRUPTED_PREF, false)
        if (WatchHistory.historyCorrupted) {
            a.ui.post {
                if (!a.isFinishing && !a.isDestroyed) {
                    a.toast("检测到观看历史数据损坏，已自动备份至本地。为保护数据，已暂停历史更新与云端覆盖。")
                }
            }
        }
        a.reduced = sp.getBoolean(Prefs.REDUCED, false)
        try {
            val am = a.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val memClass = am.memoryClass
                a.images.resize(ImageDecodePolicy.cacheBytes(memClass))
                KinoImageBudget.registerTrimHandler { level -> ImageLoader.trimMemory(a, level) }
                ImmersivePoster.applyMemoryBudget(memClass)
                val artPool = a.artwork as? ThreadPoolExecutor
                if (artPool != null) {
                    val lowRam =
                        GlobalSearchScreen.isLowRamMemoryClass(
                            am.isLowRamDevice,
                            memClass,
                            Runtime.getRuntime().maxMemory()
                        )
                    MainActivity.resizeStartupArtworkPool(artPool, if (lowRam) 8 else 12)
                }
            }
            if (a.isTvDevice()) {
                ImageLoader.prewarmDiskIndexAsync(a)
                ImmersivePoster.prewarmDiskIndexAsync(a)
            }
        } catch (_: Exception) {
        }
        val crashedSite = sp.getString(Prefs.LOADING_SITE, "")
        val recoveredFromCrash = !crashedSite.isNullOrEmpty()
        if (recoveredFromCrash || priorBootCrashes >= 2) {
            val selected = sp.getString(Prefs.SELECTED_SITE, "")
            if (HomeScreen.canRestoreDeferredLibrary(
                    a.isTvDevice() && !a.privateMode,
                    a.config,
                    selected,
                    crashedSite
                )
            ) {
                // The public home can show this source without executing the failed operation.
                sp.edit().putString(Prefs.LOADING_SITE, "").apply()
            } else {
                MainActivity.clearRecoveredCrashSite(sp)
            }
        }
        val activeConfig = a.config
        if (!a.reduced && !recoveredFromCrash && priorBootCrashes == 0 && activeConfig != null) {
            val savedKey = sp.getString(Prefs.SELECTED_SITE, "")
            if (!savedKey.isNullOrEmpty()) {
                for (s in activeConfig.sites) {
                    if (s != null &&
                        savedKey == s.key &&
                        a.available(s) &&
                        MainActivity.shouldPrewarmSiteOnStartup(s)
                    ) {
                        a.worker.execute {
                            try {
                                a.engine(s)
                            } catch (_: Throwable) {
                            }
                        }
                        break
                    }
                }
            }
        }
        val buildStart = SystemClock.elapsedRealtime()
        a.open(MainActivity.Screen { a.home() }, false)
        a.startupBuildMs = SystemClock.elapsedRealtime() - buildStart
        a.startupHomeCache = null
        a.layoutReady = true
        a.ui.postDelayed({ MainActivity.clearStartupBootGuard(a.cacheDir) }, 3500)
        a.ui.postDelayed(
            {
                if (a.isFinishing || a.isDestroyed) return@postDelayed
                if (!a.reduced && !recoveredFromCrash && priorBootCrashes < 2) {
                    KinoMainStartupAndCrashGuard.prewarmSearchSourcesOnStartup(a)
                }
            },
            1400L
        )
        a.ui.postDelayed(
            {
                if (a.isFinishing || a.isDestroyed) return@postDelayed
                a.worker.execute { MagnetStream.cleanStaleSessions(a) }
                TvCacheManager.runStartupAutoCleanAsync(a)
                if (!a.privateMode) {
                    CatalogScreen.prewarmTvHistoryThemeAsync(a)
                    CloudSyncDialog.pullOnStartup(a)
                    CrashReportDialog.maybePromptOnStartup(a)
                    if (priorBootCrashes < 2) {
                        SourceController.runDailyAutoUpdateIfNeeded(a, false)
                    }
                }
            },
            4200L
        )
        if (recoveredFromCrash) {
            a.toast("上次加载该片源时异常退出，已自动重置片源选择")
        } else if (priorBootCrashes >= 2) {
            a.toast("检测到连续异常退出，已清理临时缓存并重置片源")
        } else if (priorBootCrashes == 1) {
            a.toast("检测到上次异常退出，已自动清理临时缓存")
        }
    }

    fun observeStartupDraw(a: MainActivity) {
        val decor = a.window.decorView
        val visible = Rect()
        decor.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (a.startupFirstFrameAt == 0L) {
                        a.startupFirstFrameAt = SystemClock.elapsedRealtime()
                    }
                    val dialog = a.appDialog
                    val modal = dialog != null && dialog.isShowing
                    val focus = if (modal) dialog?.currentFocus else a.currentFocus
                    val cur = a.current
                    if (!a.layoutReady ||
                        !a.foreground ||
                        cur == null ||
                        focus == null ||
                        !focus.isShown ||
                        !focus.isFocusable
                    ) {
                        return true
                    }
                    if (a.startupNavigationAt == 0L) {
                        a.startupNavigationAt = SystemClock.elapsedRealtime()
                    }
                    if (!cur.home && !modal) return true
                    val homeState = cur.homeState
                    if (homeState != null && !modal) {
                        val home = cur.retainedHome
                        val libAction = home?.libraryAction
                        val libraryOnDemand =
                            home != null &&
                                libAction != null &&
                                libAction.isShown &&
                                libAction.isEnabled
                        if (!MainActivity.startupHomeReady(
                                homeState.ready,
                                libraryOnDemand,
                                !homeState.ready &&
                                    libraryOnDemand &&
                                    home != null &&
                                    visibleStartupRecommendation(home, visible)
                            )
                        ) {
                            return true
                        }
                    }
                    a.startupContentAt = SystemClock.elapsedRealtime()
                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                    if (Log.isLoggable("KinoStartupPerf", Log.DEBUG)) {
                        Log.i(
                            "KinoStartupPerf",
                            "first_frame_ms=${a.startupFirstFrameAt - a.startupCreatedAt}" +
                                " nav_ms=${a.startupNavigationAt - a.startupCreatedAt}" +
                                " home_ms=${a.startupContentAt - a.startupCreatedAt}" +
                                " source_read_ms=${a.startupReadMs}" +
                                " cache_wait_ms=${a.startupCacheWaitMs}" +
                                " home_build_ms=${a.startupBuildMs}" +
                                " source_start_ms=${a.startupSourceStartMs}" +
                                " curated_build_ms=${a.startupCuratedBuildMs}" +
                                " first_shelf_cards=${a.startupDramaCards}"
                        )
                    }
                    a.reportFullyDrawn()
                    if (cur.home && !modal) {
                        KinoMainStartupAndCrashGuard.schedulePlaybackCodecWarmup(a, decor)
                    }
                    return true
                }
            }
        )
    }

    private fun visibleStartupAction(action: View?, visible: Rect): Boolean =
        action != null &&
            action.isClickable &&
            action.isFocusable &&
            action.isEnabled &&
            action.isShown &&
            action.getGlobalVisibleRect(visible)

    private fun visibleStartupRecommendation(home: HomeScreen, visible: Rect): Boolean {
        if (visibleStartupAction(home.curatedHeroBtn, visible)) return true
        for (poster in home.curatedDramaCards) {
            if (visibleStartupAction(poster, visible)) return true
        }
        for (poster in home.curatedMovieCards) {
            if (visibleStartupAction(poster, visible)) return true
        }
        return false
    }
}
