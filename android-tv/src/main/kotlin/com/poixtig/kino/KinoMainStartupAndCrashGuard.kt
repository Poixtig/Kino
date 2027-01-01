// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONArray

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.os.Looper
import android.view.View
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import dalvik.system.BaseDexClassLoader
import dalvik.system.DexClassLoader
import java.util.Locale

/**
 * Plugin uncaught-exception guard, curated detail routing helpers, process-death resume prompt,
 * and background search/codec startup prewarmers extracted from [MainActivity].
 */
object KinoMainStartupAndCrashGuard {

    @Volatile
    private var crashGuardInstalled = false

    private val DOUBAN_NUMERIC_ID_REGEX = Regex("\\d{6,10}")

    @JvmStatic
    fun installPluginCrashGuard() {
        ProxyAddress.ensureLoopbackDirectProxySelector()
        if (crashGuardInstalled) return
        crashGuardInstalled = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        val main = Looper.getMainLooper().thread
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            val pluginTrace =
                ListingRoute.hasPluginFrame(error) || hasDexClassLoaderFrame(error)
            val bgPlugin =
                MainActivity.isPluginBackgroundCrash(thread, error, main) ||
                    (thread != null &&
                        thread !== main &&
                        (pluginTrace || thread.contextClassLoader is DexClassLoader))
            if (bgPlugin) {
                AppLog.w(
                    "PluginGuard",
                    "extension thread failed: ${thread?.name ?: "?"}",
                    error
                )
                val activity = MainActivity.activeActivity
                activity?.ui?.post {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        activity.toast("来源扩展出错，已拦截，应用继续运行")
                    }
                }
                return@setDefaultUncaughtExceptionHandler
            }
            if (thread === main && pluginTrace) {
                AppLog.w("PluginGuard", "extension main-thread callback failed", error)
                val activity = MainActivity.activeActivity
                if (activity != null && activity.prefs != null) {
                    activity.prefs.edit().putString(Prefs.LOADING_SITE, "").apply()
                    activity.ui?.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            activity.toast("扩展操作未能完成，请重试")
                        }
                    }
                }
                var consecutiveErrors = 1
                var windowStartMs = System.currentTimeMillis()
                while (true) {
                    try {
                        Looper.loop()
                        return@setDefaultUncaughtExceptionHandler
                    } catch (nextError: Throwable) {
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - windowStartMs > 5_000L) {
                            windowStartMs = nowMs
                            consecutiveErrors = 1
                        } else {
                            consecutiveErrors++
                        }
                        val pluginLoopExceeded = consecutiveErrors > 8
                        if (pluginLoopExceeded || (!ListingRoute.hasPluginFrame(nextError) &&
                            !hasDexClassLoaderFrame(nextError))
                        ) {
                            CrashReportStore.recordUncaughtCrash(
                                MainActivity.activeActivity,
                                thread,
                                nextError
                            )
                            previous?.uncaughtException(thread, nextError)
                            return@setDefaultUncaughtExceptionHandler
                        }
                        AppLog.w(
                            "PluginGuard",
                            "extension main-thread follow-up error ($consecutiveErrors/8)",
                            nextError
                        )
                    }
                }
            }
            AppLog.w(
                "FatalCrash",
                "uncaught on ${thread?.name ?: "?"}",
                error
            )
            val activity = MainActivity.activeActivity
            CrashReportStore.recordUncaughtCrash(activity, thread, error)
            if (activity != null && activity.prefs != null) {
                val currentSite = activity.prefs.getString(Prefs.SELECTED_SITE, "")
                if (!currentSite.isNullOrEmpty()) {
                    activity.prefs
                        .edit()
                        .putString(Prefs.LOADING_SITE, currentSite)
                        .commit()
                }
            }
            previous?.uncaughtException(thread, error)
        }
    }

    @JvmStatic
    fun hasDexClassLoaderFrame(error: Throwable?): Boolean {
        if (error == null) return false
        val loaders = LinkedHashSet<ClassLoader>(CspEngine.LOADERS.values)
        synchronized(CspEngine.ALL_PLUGIN_LOADERS) {
            loaders.addAll(CspEngine.ALL_PLUGIN_LOADERS)
        }
        if (loaders.isEmpty()) return false
        var depth = 0
        var t: Throwable? = error
        while (t != null && depth < 12) {
            val frames = t.stackTrace
            if (frames != null) {
                for (e in frames) {
                    val cls = e?.className ?: continue
                    if (cls.startsWith("android.") ||
                        cls.startsWith("java.") ||
                        cls.startsWith("javax.") ||
                        cls.startsWith("dalvik.") ||
                        cls.startsWith("com.android.") ||
                        cls.startsWith("com.poixtig.kino.")
                    ) {
                        continue
                    }
                    for (loader in loaders) {
                        try {
                            val loaded = Class.forName(cls, false, loader)
                            val loadedCl = loaded.classLoader
                            if (loadedCl === loader ||
                                (loadedCl is BaseDexClassLoader &&
                                    loadedCl !== MainActivity::class.java.classLoader)
                            ) {
                                return true
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
            val cause = t.cause
            if (cause === t) break
            t = cause
            depth++
        }
        return false
    }

    @JvmStatic
    fun shouldOpenAsTvCuratedDetail(tvMode: Boolean, site: Cms.Site?, v: Cms.Video?): Boolean {
        if (!tvMode || v == null) return false
        val id = v.id?.trim() ?: ""
        val action = v.action?.trim() ?: ""
        if (id.startsWith("msearch:") ||
            id.equals("msearch", ignoreCase = true) ||
            action.startsWith("msearch:")
        ) {
            return true
        }
        if (site != null &&
            !"folder".equals(v.tag, ignoreCase = true) &&
            !SourceController.isConfigOrNetdiskActionCard(site, v)
        ) {
            val api = site.api?.lowercase(Locale.ROOT) ?: ""
            if (!site.searchable &&
                (api.contains("douban") || api.contains("rexxar") || api.contains("tmdblist"))
            ) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun toCuratedDetailVideo(v: Cms.Video?): Cms.Video {
        val out = Cms.Video()
        if (v == null) return out
        val cleanTitle = Cms.searchTitle(v)
        out.title =
            if (!cleanTitle.isNullOrBlank()) {
                cleanTitle.trim()
            } else {
                v.title?.trim() ?: ""
            }
        out.poster = v.poster ?: ""
        out.year = v.year ?: ""
        out.area = v.area ?: ""
        out.genre = v.genre ?: ""
        out.actor = v.actor ?: ""
        out.director = v.director ?: ""
        out.description = v.description ?: ""
        out.tag = v.tag ?: ""
        out.remarks = v.remarks ?: ""
        out.doubanScore = v.doubanScore ?: ""
        var dId = v.doubanId?.trim() ?: ""
        if (dId.isEmpty() && v.id != null) {
            val rawId = v.id.trim()
            if (rawId.startsWith("msearch:")) {
                var rest = rawId.substring("msearch:".length).trim()
                val split = rest.indexOf("###")
                if (split >= 0) rest = rest.substring(0, split).trim()
                if (DOUBAN_NUMERIC_ID_REGEX.matches(rest)) dId = rest
            } else if (DOUBAN_NUMERIC_ID_REGEX.matches(rawId)) {
                dId = rawId
            }
        }
        out.doubanId = dId
        out.id = dId
        return out
    }

    @JvmStatic
    fun offerProcessDeathResumeIfNeeded(a: MainActivity) {
        val key = a.pendingRestoreHistoryKey
        val title = a.pendingRestoreTitle
        val ep = a.pendingRestoreEpisode
        a.pendingRestoreHistoryKey = ""
        a.pendingRestoreTitle = ""
        a.pendingRestoreEpisode = ""
        if (key.isNullOrEmpty() ||
            a.isFinishing ||
            a.isDestroyed ||
            a.current?.home != true ||
            a.isOwnModalDialogShowing()
        ) {
            return
        }
        val history = a.watchHistory() ?: return
        var matched: WatchHistory.Entry? = null
        for (entry in history) {
            if (entry != null && key == entry.key()) {
                matched = entry
                break
            }
        }
        val target = matched ?: return
        val displayTitle = if (!title.isNullOrEmpty()) title else (target.title ?: "")
        val displayEp = if (!ep.isNullOrEmpty()) ep else (target.episode ?: "")
        val epPart = if (displayEp.isNotEmpty()) " · $displayEp" else ""
        AppDialog.Builder(a)
            .setTitle("恢复上次播放")
            .setMessage("系统刚才回收了后台进程，是否继续观看《$displayTitle》$epPart？")
            .setPositiveButton("继续播放") { _, _ -> a.resumeHistory(target) }
            .setNegativeButton("留在首页", null)
            .show()
    }

    @JvmStatic
    fun prewarmSearchSourcesOnStartup(a: MainActivity) {
        val snap = a.config
        if (snap == null || snap.sites == null || snap.sites.isEmpty()) return
        GlobalSearchScreen.prewarmDictionaryAsync(a)
        prewarmPlayerRuntimeAsync(a)
        val candidates = ArrayList<Cms.Site>()
        val selectedKey = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        for (s in snap.sites) {
            if (s == null || !s.searchable || !a.available(s)) continue
            if (!MainActivity.shouldPrewarmSiteOnStartup(s)) continue
            if (selectedKey.isNotEmpty() && selectedKey == s.key) continue
            candidates.add(s)
        }
        if (candidates.isEmpty()) return
        val ordered =
            if (a.isTvDevice() && a.prefs != null) {
                a.tvSourceCheck.included(snap, candidates, TvSourceCheck.skipped(a.prefs))
            } else {
                candidates
            }
        if (ordered == null || ordered.isEmpty()) return
        val maxPrewarm =
            if (Runtime.getRuntime().maxMemory() <= 200L * 1024L * 1024L) 6 else 12
        com.poixtig.kino.core.KinoCoroutines.launchIo {
            var warmed = 0
            for (s in ordered) {
                if (warmed >= maxPrewarm || a.isFinishing || a.isDestroyed) break
                if (a.config !== snap) break
                try {
                    a.engine(s)
                    warmed++
                } catch (_: Throwable) {
                }
            }
            if (warmed > 0) {
                AppLog.i("StartupPrewarm", "应用启动后台预热片源引擎完成 count=$warmed")
            }
        }
    }

    @JvmStatic
    fun prewarmPlayerRuntimeAsync(a: MainActivity) {
        if (a.prefs != null && !a.prefs.getBoolean(Prefs.PLAYER_PREWARM, true)) return
        com.poixtig.kino.core.KinoCoroutines.launchIo {
            try {
                MpvPlayer.isAvailable()
            } catch (_: Throwable) {
            }
            try {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            } catch (_: Throwable) {
            }
            try {
                ProxyAddress.ensureLoopbackDirectProxySelector()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun schedulePlaybackCodecWarmup(a: MainActivity, decor: View?) {
        if (MainActivity.codecWarmupSubmitted || decor == null) return
        a.codecWarmupAllowed = true
        // The pre-draw observer has found the real home content. Leave the entire next second
        // to rendering and remote input, then only dispatch from an idle main queue.
        decor.postDelayed(
            {
                if (a.isFinishing || a.isDestroyed) return@postDelayed
                Looper.myQueue().addIdleHandler {
                    if (MainActivity.codecWarmupSubmitted ||
                        !a.codecWarmupAllowed ||
                        !a.startupResumed ||
                        a.isFinishing ||
                        a.isDestroyed ||
                        !a.hasWindowFocus() ||
                        a.isOwnModalDialogShowing() ||
                        a.current?.home != true ||
                        a.playbackLoading != null ||
                        a.isRecentlyInteracting(1000L)
                    ) {
                        return@addIdleHandler false
                    }
                    val prefs = a.prefs ?: return@addIdleHandler false
                    val engine = prefs.getInt(Prefs.PLAYER_ENGINE, 0)
                    if ((engine != 0 && engine != 2) ||
                        (engine == 0 && prefs.getBoolean(Prefs.TUNNELED_PLAYBACK, false))
                    ) {
                        return@addIdleHandler false
                    }
                    MainActivity.codecWarmupSubmitted = true
                    a.worker.execute { warmPlaybackCodecs(a) }
                    false
                }
            },
            1000L
        )
    }

    @JvmStatic
    fun warmPlaybackCodecs(a: MainActivity) {
        try {
            val am = a.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (!a.codecWarmupAllowed ||
                am == null ||
                am.isLowRamDevice ||
                am.memoryClass <= 128
            ) {
                return
            }
            val memory = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memory)
            val heap = Runtime.getRuntime()
            if (memory.lowMemory ||
                memory.availMem <= memory.threshold ||
                heap.maxMemory() - (heap.totalMemory() - heap.freeMemory()) < 32L * 1024L * 1024L
            ) {
                return
            }
            // Media3 serializes codec queries. Do not put a second query in front of playback
            // if a user navigates, presses a key or backgrounds the app during the first query.
            for (mime in arrayOf("video/avc", "video/hevc", "audio/mp4a-latm")) {
                if (!a.codecWarmupAllowed || a.isRecentlyInteracting(1000L)) return
                MediaCodecUtil.getDecoderInfos(mime, false, false)
                TvPlatformCodecList.onPlatformListUsed()
            }
        } catch (_: MediaCodecUtil.DecoderQueryException) {
            // The playback renderer will perform its usual decoder selection on demand.
        } catch (_: RuntimeException) {
        } catch (_: LinkageError) {
        }
    }

    @Volatile
    private var sharedPhoneticDictionary: PhoneticSearchIndex? = null

    @JvmStatic
    fun initializePhonetic(a: MainActivity) {
        val publicSpace = !a.privateMode
        val target = a.prefs
        a.phoneticWork.execute {
            try {
                if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                    PinyinKeyboardModel.warmSharedDictionary(a.assets.open("search/pinyin-characters.tsv"))
                }
                PinyinKeyboardModel.warmSharedPhrases(
                    a.assets.open("search/pinyin-phrases.dict.yaml"),
                    a.assets.open("search/title-phrases.txt"),
                )
            } catch (_: Exception) {
            }
            try {
                val dictionary: PhoneticSearchIndex
                synchronized(KinoMainStartupAndCrashGuard::class.java) {
                    val existingDict = sharedPhoneticDictionary
                    dictionary =
                        if (existingDict != null) {
                            existingDict
                        } else {
                            PhoneticSearchIndex(
                                a.assets.open("search/pinyin-characters.tsv"),
                                a.assets.open("search/pinyin-phrases.dict.yaml"),
                                a.assets.open("search/title-phrases.txt"),
                            ).also { sharedPhoneticDictionary = it }
                        }
                }
                val index = dictionary.newSession(publicSpace)
                if (publicSpace && target != null) {
                    try {
                        val saved = JSONArray(target.getString(Prefs.PHONETIC_PUBLIC_TITLES_V2, "[]"))
                        for (i in 0 until saved.length()) index.learn(saved.optString(i))
                    } catch (_: Exception) {
                    }
                }
                a.ui.post {
                    try {
                        if (!a.isDestroyed &&
                            !a.isFinishing &&
                            !a.switchingPrivacy &&
                            publicSpace == !a.privateMode &&
                            a.prefs === target
                        ) {
                            a.phonetic = index
                        }
                    } finally {
                        a.phoneticReady.countDown()
                    }
                }
            } catch (_: Exception) {
                a.phoneticReady.countDown()
            }
        }
    }
}
