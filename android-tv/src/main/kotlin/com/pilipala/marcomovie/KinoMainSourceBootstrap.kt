// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future

/**
 * Startup source bootstrap, home entry routing, and multi-source effective build application
 * extracted from [MainActivity] with null-safe prefs/configStore/worker guards.
 */
internal object KinoMainSourceBootstrap {

    @JvmStatic
    fun loadStartupSources(a: MainActivity, priorBootCrashes: Int) {
        val start = SystemClock.elapsedRealtime()
        val prefs = a.prefs
        if (!a.privateMode && prefs != null) {
            ConfigLibrary.recoverInterruptedRestoreIfNeeded(
                a.filesDir,
                { newPrefs -> SettingsScreen.applyRestorablePrefsSnapshot(prefs, newPrefs, true) },
                { txId ->
                    txId != null &&
                        txId == prefs.getString(ConfigLibrary.RESTORE_TX_APPLIED_ID_PREF, "")
                },
            )
        }
        val priorLoadingCrash = !prefs?.getString(Prefs.LOADING_SITE, "").isNullOrEmpty()
        if (priorBootCrashes >= 1 || priorLoadingCrash) {
            MainActivity.purgeVolatileCrashCaches(a.cacheDir)
        }
        val cachedSite = prefs?.getString(Prefs.SELECTED_SITE, "").orEmpty()
        var homeCache: Future<HomeScreen.StartupCache>? = null
        if (!a.privateMode && cachedSite.isNotEmpty()) {
            try {
                homeCache =
                    a.worker.submit<HomeScreen.StartupCache> {
                        a.prewarmWatchHistoryCacheAsync()
                        HomeScreen.readStartupCache(a, cachedSite)
                    }
            } catch (_: Throwable) {
                homeCache = null
            }
        }
        var configOrigin = prefs?.getString("origin", "").orEmpty()
        var config: Cms.Config? = null
        var restoreDefault = false
        try {
            var loadedFromMultiSource = false
            val store = a.multiSourceStore
            val cfgStore = a.configStore
            if (!a.privateMode && store != null && cfgStore != null) {
                val lib = ConfigLibrary(cfgStore.directory)
                val msState = store.readState()
                if (msState.initialized) {
                    loadedFromMultiSource = true
                    val built =
                        store.buildEffectiveConfig(
                            lib,
                            prefs?.getString(Prefs.PREFERRED_SITE, "").orEmpty(),
                            { cfg, site -> SourceController.available(a, cfg, site) },
                            msState,
                        )
                    val resolvedKey = built.resolvedCurrentSiteKey.orEmpty()
                    if (built.totalSubscriptionCount == 0) {
                        config = null
                        configOrigin = ""
                        prefs?.edit()?.putString(Prefs.SELECTED_SITE, "")?.apply()
                    } else if (built.enabledSubscriptionCount == 0) {
                        config = built.config
                        configOrigin = ""
                        prefs?.edit()?.putString(Prefs.SELECTED_SITE, "")?.apply()
                    } else if (built.config != null &&
                        built.config.sites != null &&
                        built.config.sites.isNotEmpty()
                    ) {
                        config = built.config
                        configOrigin = built.effectiveOrigin.orEmpty()
                        SourcePicker.applyEdits(a, config, configOrigin)
                        if (resolvedKey.isNotEmpty() &&
                            priorBootCrashes == 0 &&
                            !priorLoadingCrash
                        ) {
                            prefs?.edit()?.putString(Prefs.SELECTED_SITE, resolvedKey)?.apply()
                        }
                    } else {
                        config = built.config
                        configOrigin = built.effectiveOrigin.orEmpty()
                        prefs?.edit()?.putString(Prefs.SELECTED_SITE, "")?.apply()
                    }
                }
            }
            if (!loadedFromMultiSource) {
                val f = File(a.filesDir, "config.json")
                var storedRaw = ""
                if (f.exists()) {
                    FileInputStream(f).use { input ->
                        storedRaw = Cms.read(input, Cms.MAX_JSON)
                    }
                }
                if (storedRaw.isNotEmpty()) {
                    config = Cms.parseConfig(storedRaw, configOrigin)
                    SourcePicker.applyEdits(a, config, configOrigin)
                    if (priorBootCrashes == 0 && !priorLoadingCrash) {
                        restoreDefault = true
                    }
                }
            }
        } catch (e: Exception) {
            AppLog.w("MainActivity", "load saved config failed", e)
            config = null
        }

        val loaded = config
        val origin = configOrigin
        val applyDefault = restoreDefault
        val readElapsed = SystemClock.elapsedRealtime() - start
        var prepared: HomeScreen.StartupCache? = null
        val waitStart = SystemClock.elapsedRealtime()
        if (homeCache != null && loaded != null && loaded.sites != null && loaded.sites.isNotEmpty()) {
            try {
                prepared = homeCache.get()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return
            } catch (_: ExecutionException) {
            } catch (_: CancellationException) {
            }
        }
        val localCache = prepared
        val waited = SystemClock.elapsedRealtime() - waitStart
        a.ui?.post {
            if (a.isFinishing || a.isDestroyed) return@post
            a.startupSourceStartMs = start - a.startupCreatedAt
            a.startupReadMs = readElapsed
            a.startupCacheWaitMs = waited
            a.startupHomeCache = localCache
            a.pendingStartupHome = Runnable {
                val curScale = a.prefs?.getInt(Prefs.UI_SCALE_PERCENT, 100) ?: 100
                if (!a.privateMode && curScale != a.attachedScalePercent) {
                    a.recreate()
                    return@Runnable
                }
                a.config = loaded
                a.configOrigin = origin
                if (applyDefault) SourcePreferences.restoreDefault(a)
                a.finishStartup(priorBootCrashes)
            }
            a.openStartupHomeIfResumed()
        }
    }

    @JvmStatic
    fun home(a: MainActivity) {
        if (a.current != null) a.current!!.home = true
        PlaybackControls.resetTvSessionSpeed()
        var selected: Cms.Site? = null
        val selectedKey = a.prefs?.getString(Prefs.SELECTED_SITE, "").orEmpty()
        val sites = a.config?.sites
        if (sites != null) {
            for (s in sites) {
                if (s != null && selectedKey == s.key && a.available(s)) {
                    selected = s
                }
            }
        }
        if (selected != null) {
            a.contentHome(selected)
            return
        }
        a.chooseSources()
    }

    @JvmStatic
    fun applyMultiSourceEffectiveBuild(
        a: MainActivity,
        built: TvMultiSourceStore.EffectiveBuild?,
        keepCatalogAnchor: Boolean,
        anchorRelTopPx: Int,
        fallbackScrollY: Int,
        statusToast: String?,
    ) {
        if (built == null || a.isFinishing || a.isDestroyed) return
        val store = a.multiSourceStore
        if (store != null && (built.stale || built.revision != store.currentRevision())) {
            return
        }
        val prevSelected = a.prefs?.getString(Prefs.SELECTED_SITE, "").orEmpty()
        val playingNow = a.player != null || (a.current != null && a.current!!.player)
        a.closeEngines()
        GlobalSearchScreen.invalidateContext(a)
        a.config = built.config
        a.configOrigin = built.effectiveOrigin.orEmpty()
        if (a.config != null) {
            SourcePicker.applyEdits(a, a.config, a.configOrigin)
        }
        val nextSiteKey = built.resolvedCurrentSiteKey.orEmpty()
        a.prefs
            ?.edit()
            ?.putString(Prefs.SELECTED_SITE, nextSiteKey)
            ?.putString(Prefs.ORIGIN, a.configOrigin)
            ?.apply()
        if (!statusToast.isNullOrEmpty()) {
            a.toast(statusToast)
        }
        if (playingNow) {
            return
        }
        val cur = a.current
        if (cur != null && cur.home) {
            if (built.enabledSubscriptionCount == 0 || nextSiteKey.isEmpty()) {
                a.open(MainActivity.Screen { a.home() }, false)
                return
            }
            var nextSite: Cms.Site? = null
            val sites = a.config?.sites
            if (sites != null) {
                for (s in sites) {
                    if (s != null && nextSiteKey == s.key && a.available(s)) {
                        nextSite = s
                        break
                    }
                }
            }
            val retained = cur.retainedHome
            if (nextSite != null && retained != null) {
                val snapVideos = retained.snapshot?.videos
                val sameSiteStuck =
                    nextSiteKey == prevSelected && (snapVideos == null || snapVideos.isEmpty())
                if (nextSiteKey != prevSelected || !keepCatalogAnchor || sameSiteStuck) {
                    retained.switchSiteInPlace(nextSite, anchorRelTopPx, fallbackScrollY)
                }
            } else if (nextSite != null && retained == null) {
                a.open(MainActivity.Screen { a.home() }, false)
            }
        }
    }
}
