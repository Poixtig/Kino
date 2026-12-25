// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoAppHost

import android.app.Dialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.source.WebdavBindCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import com.poixtig.kino.core.KinoHttpClient
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * UI dialog and background coordinator for multi-device WebDAV cloud sync and LAN peer-to-peer
 * bidirectional sync (`kino-sync` v2: watch history, favorites, and optional public
 * subscriptions).
 */
object CloudSyncDialog {
    @JvmField
    internal val RUNTIME = CloudSync.SyncRuntime()

    private val SYNC_EXEC: ExecutorService = RUNTIME.syncExec
    private val MAIN = Handler(Looper.getMainLooper())
    private val MAIN_SCHEDULER: CloudSync.DelayScheduler = object : CloudSync.DelayScheduler {
        override fun postDelayed(task: Runnable, delayMs: Long) {
            MAIN.postDelayed(task, delayMs)
        }

        override fun removeCallbacks(task: Runnable) {
            MAIN.removeCallbacks(task)
        }
    }
    private val IN_FLIGHT = AtomicBoolean(false)
    private var activeDialogRef: WeakReference<Dialog>? = null
    private var activeDialogOwnerRef: WeakReference<MainActivity>? = null
    private var lastExitPushActivityRef: WeakReference<MainActivity>? = null

    const val PREF_WEBDAV_SYNC_HISTORY = "webdav_sync_history"

    @JvmStatic
    @JvmOverloads
    fun cancel(a: MainActivity? = null) {
        RUNTIME.cancelOwned(a)
        val ref = activeDialogRef
        if (ref != null) {
            val dialogOwner = activeDialogOwnerRef?.get()
            if (a == null || dialogOwner == null || dialogOwner === a) {
                val d = ref.get()
                if (d != null) {
                    try {
                        d.dismiss()
                    } catch (e: Exception) {
                        AppLog.w("CloudSync", "Failed to dismiss active CloudSyncDialog", e)
                    }
                }
                activeDialogRef = null
                activeDialogOwnerRef = null
            }
        }
    }

    @JvmStatic
    fun isConfigured(a: MainActivity?): Boolean {
        return KinoCloudSyncDialogSupport.isConfigured(a)
    }

    @JvmStatic
    fun isAutoEnabled(a: MainActivity?): Boolean {
        return KinoCloudSyncDialogSupport.isAutoEnabled(a)
    }

    @JvmStatic
    fun isSyncSubscriptionsEnabled(a: MainActivity?): Boolean {
        return KinoCloudSyncDialogSupport.isSyncSubscriptionsEnabled(a)
    }

    @JvmStatic
    fun isSyncHistoryEnabled(a: MainActivity?): Boolean {
        return KinoCloudSyncDialogSupport.isSyncHistoryEnabled(a, PREF_WEBDAV_SYNC_HISTORY)
    }

    @JvmStatic
    fun statusSummary(a: KinoAppHost?): String {
        return KinoCloudSyncDialogSupport.statusSummary(a, PREF_WEBDAV_SYNC_HISTORY)
    }

    /** Records a local watch-history deletion tombstone and schedules an auto-push. */
    @JvmStatic
    fun onHistoryDeleted(a: MainActivity?, itemKey: String?) {
        if (a == null || a.privateMode || a.prefs == null || itemKey.isNullOrEmpty()) return
        val prefs = a.prefs
        val deletedAt = System.currentTimeMillis()
        WatchHistory.STORAGE_EXECUTOR.execute {
            try {
                val next = CloudSync.Tombstones.recordHistoryDelete(
                    prefs.getString(Prefs.SYNC_TOMBSTONES, ""),
                    itemKey,
                    deletedAt,
                )
                prefs.edit().putString(Prefs.SYNC_TOMBSTONES, next).apply()
            } catch (e: Exception) {
                AppLog.w("CloudSync", "Failed to persist history deletion tombstone", e)
            }
            MAIN.post { scheduleAutoPush(a, true) }
        }
    }

    /** Records deletion tombstones for all cleared watch-history items and schedules auto-push. */
    @JvmStatic
    fun onHistoryCleared(a: MainActivity?, previousEntries: List<WatchHistory.Entry>?) {
        if (a == null || a.privateMode || a.prefs == null) return
        if (previousEntries.isNullOrEmpty()) return
        val prefs = a.prefs
        val snapshot = ArrayList(previousEntries)
        val clearedAt = System.currentTimeMillis()
        WatchHistory.STORAGE_EXECUTOR.execute {
            try {
                val next = CloudSync.Tombstones.recordHistoryClear(
                    prefs.getString(Prefs.SYNC_TOMBSTONES, ""),
                    snapshot,
                    clearedAt,
                )
                prefs.edit().putString(Prefs.SYNC_TOMBSTONES, next).apply()
            } catch (e: Exception) {
                AppLog.w("CloudSync", "Failed to persist history clear tombstones", e)
            }
            MAIN.post { scheduleAutoPush(a, true) }
        }
    }

    /** Records a local favorite addition/removal timestamp and schedules auto-push. */
    @JvmStatic
    fun onFavoriteToggled(
        a: KinoAppHost?,
        siteKey: String?,
        videoId: String?,
        nowFavorited: Boolean,
    ) {
        if (a == null
            || a.isPrivateMode
            || siteKey.isNullOrEmpty()
            || videoId.isNullOrEmpty()
        ) {
            return
        }
        val prefs = a.hostPrefs
        val itemKey = "$siteKey\n$videoId"
        val now = System.currentTimeMillis()
        WatchHistory.STORAGE_EXECUTOR.execute {
            try {
                val nextTomb = CloudSync.Tombstones.recordFavoriteToggle(
                    prefs.getString(Prefs.SYNC_TOMBSTONES, ""),
                    itemKey,
                    nowFavorited,
                    now,
                )
                prefs.edit().putString(Prefs.SYNC_TOMBSTONES, nextTomb).apply()
            } catch (e: Exception) {
                AppLog.w("CloudSync", "Failed to persist favorite tombstone", e)
            }
        }
        (a as? MainActivity)?.let { scheduleAutoPush(it, true) }
    }

    /** Clears any prior deletion tombstone when a public subscription is imported or updated. */
    @JvmStatic
    fun onSubscriptionSaved(a: MainActivity?, origin: String?, raw: String?) {
        if (a == null || a.privateMode || a.prefs == null) return
        if (ConfigLibrary.isLocalFileOrigin(origin)) return
        try {
            val cleanUrl = if (origin != null && Cms.isHttp(origin.trim())) origin.trim() else ""
            val publicRaw = CloudSync.sanitizePublicRawConfig(raw)
            if (cleanUrl.isEmpty() && publicRaw.isEmpty()) return
            val subId = ConfigLibrary.identity(cleanUrl, publicRaw)
            val prefs = a.prefs
            WatchHistory.STORAGE_EXECUTOR.execute {
                try {
                    val nextTomb = CloudSync.Tombstones.recordSubscriptionUpsert(
                        prefs.getString(Prefs.SYNC_TOMBSTONES, ""),
                        subId,
                    )
                    prefs.edit().putString(Prefs.SYNC_TOMBSTONES, nextTomb).apply()
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "Failed to persist subscription upsert", e)
                }
            }
            if (isSyncSubscriptionsEnabled(a)) {
                scheduleAutoPush(a, true)
            }
        } catch (e: Exception) {
            AppLog.w("CloudSync", "onSubscriptionSaved failed", e)
        }
    }

    /** Records a subscription deletion tombstone so deleted subscriptions do not resurrect. */
    @JvmStatic
    fun onSubscriptionDeleted(a: MainActivity?, subId: String?) {
        if (a == null || a.privateMode || a.prefs == null || subId.isNullOrEmpty()) return
        val prefs = a.prefs
        val now = System.currentTimeMillis()
        WatchHistory.STORAGE_EXECUTOR.execute {
            try {
                val nextTomb = CloudSync.Tombstones.recordSubscriptionDelete(
                    prefs.getString(Prefs.SYNC_TOMBSTONES, ""),
                    subId,
                    now,
                )
                prefs.edit().putString(Prefs.SYNC_TOMBSTONES, nextTomb).apply()
            } catch (e: Exception) {
                AppLog.w("CloudSync", "Failed to persist subscription delete tombstone", e)
            }
        }
        if (isSyncSubscriptionsEnabled(a)) {
            scheduleAutoPush(a, true)
        }
    }

    /** Schedules a background WebDAV sync when automatic cloud sync is enabled. */
    @JvmStatic
    fun scheduleAutoPush(a: MainActivity?, immediate: Boolean) {
        if (a == null || a.isDestroyed || a.isFinishing || a.privateMode || a.prefs == null) return
        if (!isConfigured(a) || !a.prefs.getBoolean(Prefs.WEBDAV_AUTO, true)) return
        val delayMs = RUNTIME.tracker.computeDelayMs(System.currentTimeMillis(), immediate)
        val weakAct = WeakReference(a)
        RUNTIME.scheduleOwned(a, MAIN_SCHEDULER, delayMs) {
            val act = weakAct.get()
            if (act != null && !act.isFinishing && !act.isDestroyed && !act.privateMode) {
                runWebdavSync(act, true, null)
            }
        }
    }

    /**
     * Submits a final un-cancellable WebDAV push using Application Context when exiting an
     * Activity (`isFinishing` / `onDestroy`).
     */
    @JvmStatic
    @Synchronized
    fun pushOnExit(a: MainActivity?) {
        if (a == null || a.privateMode || a.switchingPrivacy || a.prefs == null) return
        if (lastExitPushActivityRef?.get() === a) return
        val appCtx: Context = a.applicationContext ?: a
        val appPrefs = com.poixtig.kino.core.KinoSettingsRepository.bind(appCtx)
        val url = (appPrefs.getString(Prefs.WEBDAV_URL, "") ?: "").trim()
        val auto = appPrefs.getBoolean(Prefs.WEBDAV_AUTO, true)
        if (url.isEmpty() || !auto) return
        lastExitPushActivityRef = WeakReference(a)
        RUNTIME.cancelOwned(a)
        val user = (appPrefs.getString(Prefs.WEBDAV_USER, "") ?: "").trim()
        val syncSubs = appPrefs.getBoolean(Prefs.WEBDAV_SYNC_SUBS, true)
        val syncHist = appPrefs.getBoolean(PREF_WEBDAV_SYNC_HISTORY, true)
        val filesDir = appCtx.filesDir

        SYNC_EXEC.execute(Runnable {
            val pass = SecureStorage.getWebdavPass(appCtx)
            if (SecureStorage.consumeReenterPasswordRequired(appCtx)) {
                RUNTIME.tracker.onFailure(System.currentTimeMillis())
                appPrefs.edit()
                    .putString(
                        Prefs.SYNC_LAST_STATUS,
                        "失败: ${SecureStorage.REENTER_PASSWORD_MESSAGE}",
                    )
                    .apply()
                return@Runnable
            }
            IN_FLIGHT.set(true)
            val startMs = System.currentTimeMillis()
            RUNTIME.tracker.onAttemptStart(startMs)
            try {
                val localSubs = if (syncSubs) {
                    collectPublicSubscriptionsFromDisk(filesDir, appPrefs)
                } else {
                    null
                }
                val merged = CloudSync.syncWebdav(url, user, pass) { remoteJson ->
                    val res = CloudSync.mergeSerial(
                        WatchHistory.STORAGE_EXECUTOR,
                        buildPrefsStore(appCtx, appPrefs),
                        localSubs,
                        syncSubs,
                        syncHist,
                        remoteJson,
                        startMs,
                    )
                    if (syncSubs && res.subscriptions != null && filesDir != null) {
                        persistMergedSubscriptionsToLibrary(
                            filesDir,
                            res.subscriptions,
                            res.tombstonesJson,
                        )
                    }
                    res
                }
                val doneMs = System.currentTimeMillis()
                RUNTIME.tracker.onSuccess(doneMs)
                val okSummary = formatCounts("同步成功", merged, syncSubs)
                appPrefs.edit()
                    .putLong(Prefs.SYNC_LAST_TIME, doneMs)
                    .putString(Prefs.SYNC_LAST_STATUS, okSummary)
                    .apply()
            } catch (e: Exception) {
                RUNTIME.tracker.onFailure(System.currentTimeMillis())
                AppLog.w("CloudSync", "Exit WebDAV sync failed", e)
                val errMsg = e.message ?: e.javaClass.simpleName
                appPrefs.edit().putString(Prefs.SYNC_LAST_STATUS, "失败: $errMsg").apply()
            } finally {
                IN_FLIGHT.set(false)
            }
        })
    }

    /** Silently pulls and merges cloud state shortly after app launch. */
    @JvmStatic
    fun pullOnStartup(a: MainActivity?) {
        if (a == null || a.isDestroyed || a.isFinishing || a.privateMode || a.prefs == null) return
        if (!isConfigured(a) || !a.prefs.getBoolean(Prefs.WEBDAV_AUTO, true)) return
        val weakAct = WeakReference(a)
        MAIN.postDelayed(
            {
                val act = weakAct.get()
                if (act != null && !act.isFinishing && !act.isDestroyed && !act.privateMode) {
                    runWebdavSync(act, true) {
                        if (act.current?.home == true && act.player == null) {
                            act.refresh()
                        }
                    }
                }
            },
            1800L,
        )
    }

    /** Collects non-private subscriptions from [ConfigLibrary] and active config. */
    @JvmStatic
    internal fun collectPublicSubscriptions(a: MainActivity?): List<CloudSync.SubscriptionItem> {
        val out = ArrayList<CloudSync.SubscriptionItem>()
        if (a == null || a.privateMode || a.configStore == null) return out
        try {
            val library = ConfigLibrary(a.configStore.directory)
            val cfg = a.config
            if (cfg != null
                && !cfg.raw.isNullOrEmpty()
                && !ConfigLibrary.isLocalFileOrigin(a.configOrigin)
                && !TvMultiSourceStore.isEffectiveRuntimeConfig(cfg, a.configOrigin)
                && !SubscriptionManager.isMergedOrigin(a.configOrigin)
            ) {
                try {
                    library.rememberIfAbsent(
                        cfg.raw,
                        a.configOrigin,
                        SourceController.configName(cfg),
                        a.prefs.getString(Prefs.SELECTED_SITE, ""),
                    )
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "rememberIfAbsent active config failed", e)
                }
            }
            var activeId = ""
            if (cfg != null && !cfg.raw.isNullOrEmpty()) {
                try {
                    activeId = ConfigLibrary.identity(a.configOrigin, cfg.raw)
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "identity active config failed", e)
                }
            }
            val currentSelectedSite = a.prefs.getString(Prefs.SELECTED_SITE, "") ?: ""
            val switches = a.multiSourceStore.ensureMigrated(
                library,
                cfg?.raw ?: "",
                a.configOrigin,
                currentSelectedSite,
            )
            for (entry in library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(entry.origin)) continue
                try {
                    val raw = library.raw(entry)
                    val sel = if (entry.id == activeId && currentSelectedSite.isNotEmpty()) {
                        currentSelectedSite
                    } else {
                        entry.selected
                    }
                    val item = subscriptionForSync(switches, entry, raw, sel)
                    if (item != null) out.add(item)
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "collectPublicSubscriptions entry failed", e)
                }
            }
        } catch (e: Exception) {
            AppLog.w("CloudSync", "collectPublicSubscriptions failed", e)
        }
        return out
    }

    @Throws(Exception::class)
    private fun subscriptionForSync(
        state: TvMultiSourceStore.State,
        entry: ConfigLibrary.Entry,
        raw: String,
        selected: String?,
    ): CloudSync.SubscriptionItem? {
        var record = state.findByLibraryEntryId(entry.id)
        if (record == null && entry.origin.isNotEmpty()) {
            record = state.findByOrigin(entry.origin)
        }
        return CloudSync.SubscriptionItem.create(
            entry.name,
            entry.origin,
            raw,
            record == null || record.enabled,
            selected,
            if (record == null) entry.updated else maxOf(entry.updated, record.lastUpdated),
        )
    }

    private fun collectPublicSubscriptionsFromDisk(
        filesDir: File?,
        prefs: SharedPreferences?,
    ): List<CloudSync.SubscriptionItem> {
        val out = ArrayList<CloudSync.SubscriptionItem>()
        if (filesDir == null || prefs == null) return out
        try {
            val library = ConfigLibrary(filesDir)
            val switches = TvMultiSourceStore(filesDir).readState()
            val currentSelectedSite = prefs.getString(Prefs.SELECTED_SITE, "") ?: ""
            for (entry in library.entries()) {
                if (ConfigLibrary.isLocalFileOrigin(entry.origin)) continue
                try {
                    val raw = library.raw(entry)
                    val sel = if (entry.selected.isNullOrEmpty()) currentSelectedSite else entry.selected
                    val item = subscriptionForSync(switches, entry, raw, sel)
                    if (item != null) out.add(item)
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "collectPublicSubscriptionsFromDisk entry failed", e)
                }
            }
        } catch (e: Exception) {
            AppLog.w("CloudSync", "collectPublicSubscriptionsFromDisk failed", e)
        }
        return out
    }

    @Throws(Exception::class)
    private fun persistMergedSubscriptionsToLibrary(
        filesDir: File,
        mergedSubs: List<CloudSync.SubscriptionItem>,
        tombstonesJson: String?,
    ) {
        storeMergedSubscriptions(null, filesDir, mergedSubs, tombstonesJson)
    }

    @Throws(Exception::class)
    private fun storeMergedSubscriptions(
        a: MainActivity?,
        filesDir: File,
        mergedSubs: List<CloudSync.SubscriptionItem>,
        tombstonesJson: String?,
    ) {
        val library = ConfigLibrary(filesDir)
        val store = TvMultiSourceStore(filesDir)
        val tombs = CloudSync.Tombstones.read(tombstonesJson)
        val keepIds = HashSet<String>()
        for (sub in mergedSubs) {
            if (sub == null) continue
            try {
                var raw = sub.rawContent
                var origin = sub.url
                if (raw.isEmpty() && a != null && Cms.isHttp(origin)) {
                    raw = SourceController.fetchImport(a, origin)
                    origin = SourceController.importOrigin(origin)
                }
                if (raw.isEmpty()) continue
                val id = ConfigLibrary.identity(origin, raw)
                keepIds.add(id)
                val current = store.readState().findByLibraryEntryId(id)
                if (current != null && current.lastUpdated > sub.updatedAt) continue
                val parsed = Cms.parseConfig(raw, origin)
                val name = if (sub.name.isEmpty() || sub.name == "我的订阅" || sub.name == "备份订阅") {
                    SourceController.configName(parsed)
                } else {
                    sub.name
                }
                val saved = library.remember(raw, origin, name, sub.selectedSiteKey, sub.updatedAt)
                store.applySyncedSubscription(saved, sub.enabled, sub.updatedAt)
            } catch (failure: Exception) {
                AppLog.w("CloudSync", "Could not apply synced subscription", failure)
            }
        }
        for (existing in library.entries()) {
            if (ConfigLibrary.isLocalFileOrigin(existing.origin) || keepIds.contains(existing.id)) {
                continue
            }
            val record = store.readState().findByLibraryEntryId(existing.id)
            val updated = if (record == null) {
                existing.updated
            } else {
                maxOf(record.lastUpdated, existing.updated)
            }
            if (tombs.get("sub:${existing.id}") >= updated) {
                if (record == null) library.remove(existing.id)
                else store.deleteSubscription(library, record.id)
            }
        }
    }

    @Throws(Exception::class)
    private fun applyMergedSubscriptions(
        a: MainActivity?,
        mergedSubs: List<CloudSync.SubscriptionItem>?,
        tombstonesJson: String?,
    ): Boolean {
        if (a == null || a.privateMode || a.configStore == null || mergedSubs == null) return false
        val dir = a.configStore.directory
        val previousRevision = a.multiSourceStore.currentRevision()
        storeMergedSubscriptions(a, dir, mergedSubs, tombstonesJson)
        if (previousRevision == a.multiSourceStore.currentRevision()
            && TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin)
        ) {
            return true
        }
        val built = a.multiSourceStore.buildEffectiveConfig(
            ConfigLibrary(dir),
            a.prefs.getString(Prefs.PREFERRED_SITE, ""),
        ) { cfg, site -> SourceController.available(a, cfg, site) }
        runOnMainSync(a) {
            if (!a.privateMode && !a.isFinishing && !a.isDestroyed) {
                a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "")
            }
        }
        return true
    }

    private fun buildPrefsStore(ctx: Context, prefs: SharedPreferences): CloudSync.LocalStore {
        val appCtx = ctx.applicationContext
        return object : CloudSync.LocalStore {
            override fun readHistoryJson(): String {
                return com.poixtig.kino.data.KinoWatchHistoryRepository.exportJson(appCtx)
            }

            override fun readFavoritesJson(): String {
                return com.poixtig.kino.data.KinoFavoritesRepository.exportJson(appCtx)
            }

            override fun readTombstonesJson(): String {
                return prefs.getString(Prefs.SYNC_TOMBSTONES, "") ?: ""
            }

            override fun writeMerged(
                historyJson: String,
                favoritesJson: String,
                tombstonesJson: String,
                result: CloudSync.MergeResult,
            ) {
                synchronized(WatchHistory.PERSISTENCE_LOCK) {
                    val isHistCorrupt = WatchHistory.isCorrupted()
                        || prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)
                    val ed = prefs.edit()
                    if (!isHistCorrupt) {
                        WatchHistory.overwrite(historyJson) { json, corrupted ->
                            com.poixtig.kino.data.KinoWatchHistoryRepository.importFromJson(appCtx, json)
                            ed.putBoolean(WatchHistory.CORRUPTED_PREF, corrupted)
                        }
                    }
                    com.poixtig.kino.data.KinoFavoritesRepository.importFromJson(appCtx, favoritesJson)
                    ed.putString(Prefs.SYNC_TOMBSTONES, tombstonesJson)
                        .apply()
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun runOnMainSync(a: MainActivity, task: Runnable) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
            return
        }
        val latch = CountDownLatch(1)
        val mainError = AtomicReference<Throwable?>()
        a.ui.post {
            try {
                task.run()
            } catch (t: Throwable) {
                mainError.set(t)
            } finally {
                latch.countDown()
            }
        }
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw IOException("主线程同步超时 (15s)")
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("主线程同步中断", e)
        }
        val err = mainError.get()
        if (err != null) {
            throw IOException("主线程执行失败: ${err.message}", err)
        }
    }

    @Throws(Exception::class)
    private fun mergeAndPersistLocal(
        a: MainActivity,
        remoteJson: String?,
        now: Long,
    ): CloudSync.MergeResult {
        val syncFlags = booleanArrayOf(true, true)
        runOnMainSync(a) {
            syncFlags[0] = isSyncSubscriptionsEnabled(a)
            syncFlags[1] = isSyncHistoryEnabled(a)
        }
        val syncSubs = syncFlags[0]
        val syncHist = syncFlags[1]
        val prefs = a.prefs
        var res: CloudSync.MergeResult? = null
        val maxSubEpochRetries = if (syncSubs) 3 else 0
        for (attempt in 0..maxSubEpochRetries) {
            val epochBeforeCollect = WatchHistory.restoreEpoch()
            val localSubs = if (syncSubs) collectPublicSubscriptions(a) else null
            val candidate = CloudSync.mergeSerial(
                WatchHistory.STORAGE_EXECUTOR,
                buildPrefsStore(a, prefs),
                localSubs,
                syncSubs,
                syncHist,
                remoteJson,
                now,
            )
            if (!syncSubs || WatchHistory.restoreEpoch() == epochBeforeCollect) {
                res = candidate
                break
            }
            if (attempt == maxSubEpochRetries) {
                throw IOException("本地配置刚被备份还原更新，已取消过期云同步合并")
            }
        }
        var finalRes = res ?: throw IOException("云同步合并结果为空")

        if (syncSubs && finalRes.subscriptions != null && !a.isDestroyed && !a.isFinishing) {
            applyMergedSubscriptions(a, finalRes.subscriptions, finalRes.tombstonesJson)
        }
        try {
            var remoteExt: JSONArray? = null
            if (!remoteJson.isNullOrBlank()) {
                val rObj = JSONObject(remoteJson)
                remoteExt = rObj.optJSONArray("externalSubtitles")
            }
            val localExt = com.poixtig.kino.data.KinoTrackPreferenceRepository.exportExternalBindingsJson(a)
            val mergedExt = SubtitlePreferenceStore.mergeExternalBindingsJson(localExt, remoteExt)
            val extChanged = mergedExt != localExt
            if (extChanged) {
                com.poixtig.kino.data.KinoTrackPreferenceRepository.importExternalBindingsJson(a, mergedExt)
            }
            val syncableExt = SubtitlePreferenceStore.exportSyncableExternalBindings(mergedExt)
            if (syncableExt.length() > 0 && !finalRes.payloadJson.isNullOrEmpty()) {
                val pObj = JSONObject(finalRes.payloadJson)
                pObj.put("externalSubtitles", syncableExt)
                val remoteHadDiff = remoteExt == null || syncableExt.toString() != remoteExt.toString()
                finalRes = CloudSync.MergeResult(
                    finalRes.historyJson,
                    finalRes.favoritesJson,
                    finalRes.tombstonesJson,
                    finalRes.subscriptions,
                    pObj.toString(),
                    finalRes.historyCount,
                    finalRes.favoriteCount,
                    finalRes.subscriptionCount,
                    finalRes.changed || extChanged || remoteHadDiff,
                    finalRes.subscriptionsChanged,
                )
            }
        } catch (_: Throwable) {
        }
        return finalRes
    }

    @Throws(Exception::class)
    private fun exportCurrentPayload(a: MainActivity, now: Long): String {
        val syncFlags = booleanArrayOf(true, true)
        runOnMainSync(a) {
            syncFlags[0] = isSyncSubscriptionsEnabled(a)
            syncFlags[1] = isSyncHistoryEnabled(a)
        }
        val syncSubs = syncFlags[0]
        val syncHist = syncFlags[1]
        val localSubs = if (syncSubs) collectPublicSubscriptions(a) else null
        val prefs = a.prefs
        val snap = WatchHistory.callOnStorageExecutor {
            arrayOf(
                if (syncHist) com.poixtig.kino.data.KinoWatchHistoryRepository.exportJson(a) else "[]",
                if (syncHist) com.poixtig.kino.data.KinoFavoritesRepository.exportJson(a) else "[]",
                prefs.getString(Prefs.SYNC_TOMBSTONES, "") ?: "",
            )
        }
        val basePayload = CloudSync.exportPayload(snap[0], snap[1], snap[2], localSubs, syncSubs, now)
        try {
            val syncableExt = SubtitlePreferenceStore.exportSyncableExternalBindings(
                com.poixtig.kino.data.KinoTrackPreferenceRepository.exportExternalBindingsJson(a),
            )
            if (syncableExt.length() > 0) {
                val pObj = JSONObject(basePayload)
                pObj.put("externalSubtitles", syncableExt)
                return pObj.toString()
            }
        } catch (_: Throwable) {
        }
        return basePayload
    }

    /** Sync handler mounted onto [ConfigTransferServer] for LAN peer-to-peer sync. */
    @JvmStatic
    internal fun lanSyncHandler(a: MainActivity): ConfigTransferServer.SyncHandler {
        return ConfigTransferServer.SyncHandler { remotePayloadJson ->
            if (a.privateMode) {
                throw IllegalStateException("隐私空间不允许局域网同步")
            }
            val now = System.currentTimeMillis()
            if (remotePayloadJson == null) {
                return@SyncHandler exportCurrentPayload(a, now)
            }
            val merged = mergeAndPersistLocal(a, remotePayloadJson, now)
            val summary = formatCounts("局域网已合并", merged, isSyncSubscriptionsEnabled(a))
            a.ui.post {
                a.prefs.edit()
                    .putLong(Prefs.SYNC_LAST_TIME, now)
                    .putString(Prefs.SYNC_LAST_STATUS, summary)
                    .apply()
                if (!a.isFinishing) {
                    a.toast(summary)
                    if (a.current?.home == true && a.player == null) {
                        a.refresh()
                    }
                }
            }
            merged.payloadJson
        }
    }

    @JvmStatic
    internal fun lanBindHandler(a: MainActivity?, onBound: Runnable?): ConfigTransferServer.BindHandler {
        return ConfigTransferServer.BindHandler { method, bindKey, requestBody ->
            if (a == null || a.privateMode || a.prefs == null) {
                throw IOException("当前状态不支持 WebDAV 绑定")
            }
            val appCtx: Context = a.applicationContext ?: a
            if ("GET".equals(method, ignoreCase = true)) {
                val url = (a.prefs.getString(Prefs.WEBDAV_URL, "") ?: "").trim()
                val out = JSONObject()
                out.put("v", 1)
                out.put("type", "webdav_bind")
                if (isValidHttpUrl(url)) {
                    val user = (a.prefs.getString(Prefs.WEBDAV_USER, "") ?: "").trim()
                    val passHolder = AtomicReference("")
                    val passLatch = CountDownLatch(1)
                    SYNC_EXEC.execute(Runnable {
                        try {
                            val loaded = SecureStorage.getWebdavPass(appCtx)
                            passHolder.set(loaded ?: "")
                        } finally {
                            passLatch.countDown()
                        }
                    })
                    try {
                        passLatch.await(3, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    val pass = passHolder.get()
                    out.put("mode", "config")
                    out.put("url", url)
                    out.put("username", user)
                    out.put("password", pass)
                    out.put("auto", isAutoEnabled(a))
                    out.put("syncSubs", isSyncSubscriptionsEnabled(a))
                    out.put("syncHistory", isSyncHistoryEnabled(a))
                } else {
                    out.put("mode", "unconfigured")
                }
                return@BindHandler WebdavBindCrypto.sealJson(bindKey, out)
            }
            if ("POST".equals(method, ignoreCase = true)) {
                val req = WebdavBindCrypto.openJson(bindKey, requestBody)
                if ("webdav_bind" != req.optString("type", "")) {
                    throw IOException("不支持的绑定载荷类型")
                }
                val url = req.optString("url", "").trim()
                if (!isValidHttpUrl(url)) {
                    throw IOException("WebDAV 地址仅支持 HTTP/HTTPS")
                }
                val user = req.optString("username", "").trim()
                val pass = req.optString("password", "")
                val auto = req.optBoolean("auto", true)
                val syncSubs = req.optBoolean("syncSubs", true)
                val syncHist = req.optBoolean("syncHistory", true)
                applyBoundWebdavPrefs(a, appCtx, url, user, pass, auto, syncSubs, syncHist)
                a.ui.post {
                    if (a.isDestroyed || a.isFinishing) return@post
                    a.toast("已通过局域网扫码自动绑定 WebDAV")
                    onBound?.run()
                    if (auto) {
                        runWebdavSync(a, true, onBound)
                    }
                }
                val ack = JSONObject()
                ack.put("v", 1)
                ack.put("type", "webdav_bind_ack")
                ack.put("ok", true)
                ack.put("url", url)
                return@BindHandler WebdavBindCrypto.sealJson(bindKey, ack)
            }
            throw IOException("Unsupported bind HTTP method")
        }
    }

    private fun isValidHttpUrl(rawUrl: String?): Boolean {
        return KinoCloudSyncDialogSupport.isValidHttpUrl(rawUrl)
    }

    private fun applyBoundWebdavPrefs(
        a: MainActivity,
        appCtx: Context,
        url: String,
        user: String,
        pass: String?,
        auto: Boolean,
        syncSubs: Boolean,
        syncHist: Boolean,
    ) {
        RUNTIME.tracker.resetBackoff()
        a.prefs.edit()
            .putString(Prefs.WEBDAV_URL, url)
            .putString(Prefs.WEBDAV_USER, user)
            .putBoolean(Prefs.WEBDAV_AUTO, auto)
            .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
            .putBoolean(PREF_WEBDAV_SYNC_HISTORY, syncHist)
            .apply()
        val safePass = pass ?: ""
        SYNC_EXEC.execute(Runnable {
            SecureStorage.setWebdavPass(appCtx, safePass)
            SecureStorage.consumeReenterPasswordRequired(appCtx)
        })
    }

    @Throws(IOException::class)
    private fun exchangeLanBindHttp(url: String, method: String, jsonBody: String?): String {
        val headers = LinkedHashMap<String, String>(2)
        headers["User-Agent"] = "Kino-Sync/2.0"
        headers["Accept"] = "application/json"
        val resp = if ("POST" == method) {
            KinoHttpClient.postJson(
                url = url,
                jsonBody = (jsonBody ?: "").toByteArray(StandardCharsets.UTF_8),
                headers = headers,
                connectMs = 8000,
                readMs = 8000,
                maxBytes = 65536,
                followRedirects = false,
                includeErrorBody = false,
                throwOnOverflow = true,
            )
        } else {
            KinoHttpClient.get(
                url = url,
                headers = headers,
                connectMs = 8000,
                readMs = 8000,
                maxBytes = 65536,
                followRedirects = false,
                includeErrorBody = false,
                throwOnOverflow = true,
            )
        }
        if (resp.code == 410) {
            throw IOException("对方设备的二维码会话已过期，请刷新后重试")
        }
        if (!resp.isSuccessful) {
            throw IOException("WebDAV 绑定请求失败 (HTTP ${resp.code})")
        }
        return resp.bodyString()
    }

    @JvmStatic
    fun runLanWebdavBindAndSync(a: MainActivity?, rawInput: String?, onComplete: Runnable?) {
        val target = WebdavBindCrypto.parseBindQrInput(rawInput)
        if (target == null) {
            runLanPeerSync(a, rawInput, onComplete)
            return
        }
        if (a == null || a.privateMode) {
            if (a != null && a.privateMode) a.toast("隐私空间数据不参与 WebDAV 绑定或局域网同步")
            return
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            a.toast("正在同步中，请稍候…")
            return
        }
        val appCtx: Context = a.applicationContext ?: a
        val syncSubs = isSyncSubscriptionsEnabled(a)
        a.toast("正在通过加密通道绑定 WebDAV 并同步…")
        SYNC_EXEC.execute(Runnable {
            var triggerFollowUpWebdavSync = false
            try {
                val localUrl = (a.prefs.getString(Prefs.WEBDAV_URL, "") ?: "").trim()
                val statusMsg: String
                if (isValidHttpUrl(localUrl)) {
                    val localUser = (a.prefs.getString(Prefs.WEBDAV_USER, "") ?: "").trim()
                    val localPass = SecureStorage.getWebdavPass(appCtx) ?: ""
                    val push = JSONObject()
                    push.put("v", 1)
                    push.put("type", "webdav_bind")
                    push.put("mode", "push")
                    push.put("url", localUrl)
                    push.put("username", localUser)
                    push.put("password", localPass)
                    push.put("auto", isAutoEnabled(a))
                    push.put("syncSubs", isSyncSubscriptionsEnabled(a))
                    push.put("syncHistory", isSyncHistoryEnabled(a))
                    val reqEnv = WebdavBindCrypto.sealJson(target.key, push)
                    val ackEnv = exchangeLanBindHttp(target.bindUrl, "POST", reqEnv)
                    val ack = WebdavBindCrypto.openJson(target.key, ackEnv)
                    if (!ack.optBoolean("ok", false)) {
                        throw IOException("对方拒绝了 WebDAV 绑定")
                    }
                    statusMsg = "已推送 WebDAV 配置到对方设备"
                } else {
                    val getEnv = exchangeLanBindHttp(target.bindUrl, "GET", null)
                    val remote = WebdavBindCrypto.openJson(target.key, getEnv)
                    val mode = remote.optString("mode", "")
                    val remoteUrl = remote.optString("url", "").trim()
                    if ("config" == mode && isValidHttpUrl(remoteUrl)) {
                        val remoteUser = remote.optString("username", "").trim()
                        val remotePass = remote.optString("password", "")
                        val auto = remote.optBoolean("auto", true)
                        val rSubs = remote.optBoolean("syncSubs", true)
                        val rHist = remote.optBoolean("syncHistory", true)
                        applyBoundWebdavPrefs(
                            a,
                            appCtx,
                            remoteUrl,
                            remoteUser,
                            remotePass,
                            auto,
                            rSubs,
                            rHist,
                        )
                        statusMsg = "已从对方设备导入并绑定 WebDAV"
                        triggerFollowUpWebdavSync = auto
                    } else {
                        statusMsg = "对方未配置 WebDAV，已完成局域网同步"
                    }
                }
                val now = System.currentTimeMillis()
                val r = CloudSync.syncLanPeer(
                    target.syncUrl,
                    object : CloudSync.LanPeerCallback {
                        @Throws(Exception::class)
                        override fun exportLocalPayload(): String {
                            return exportCurrentPayload(a, now)
                        }

                        @Throws(Exception::class)
                        override fun applyMergedPayload(remoteMergedPayloadJson: String?): CloudSync.MergeResult {
                            return mergeAndPersistLocal(a, remoteMergedPayloadJson ?: "", now)
                        }
                    },
                )
                val okSummary = formatCounts(statusMsg, r, syncSubs)
                val doWebdavFollowUp = triggerFollowUpWebdavSync
                a.ui.post {
                    a.prefs.edit()
                        .putLong(Prefs.SYNC_LAST_TIME, now)
                        .putString(Prefs.SYNC_LAST_STATUS, okSummary)
                        .apply()
                    if (!a.isFinishing) {
                        a.toast(okSummary)
                        onComplete?.run()
                        if (doWebdavFollowUp) {
                            MAIN.post { runWebdavSync(a, true, onComplete) }
                        }
                    }
                }
            } catch (e: Exception) {
                AppLog.w("CloudSync", "LAN WebDAV bind failed", e)
                val errMsg = e.message ?: e.javaClass.simpleName
                a.ui.post {
                    if (!a.isFinishing) {
                        a.notice("局域网 WebDAV 绑定未完成：$errMsg")
                    }
                }
            } finally {
                IN_FLIGHT.set(false)
            }
        })
    }

    private fun formatCounts(
        prefix: String,
        r: CloudSync.MergeResult?,
        includeSubs: Boolean,
    ): String {
        return if (r == null) prefix else KinoCloudSyncDialogSupport.formatCounts(prefix, r, includeSubs)
    }

    @JvmStatic
    fun runWebdavSync(a: MainActivity?, silent: Boolean, onComplete: Runnable?) {
        if (a == null || a.isDestroyed || a.isFinishing || a.privateMode || a.prefs == null) {
            if (!silent && a != null && !a.isDestroyed && !a.isFinishing && a.privateMode) {
                a.toast("隐私空间数据不参与网络同步")
            }
            return
        }
        val url = (a.prefs.getString(Prefs.WEBDAV_URL, "") ?: "").trim()
        val user = (a.prefs.getString(Prefs.WEBDAV_USER, "") ?: "").trim()
        val syncSubs = isSyncSubscriptionsEnabled(a)
        if (url.isEmpty()) {
            if (!silent) a.toast("请先填写 WebDAV 服务器地址")
            return
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            if (!silent) a.toast("正在同步中，请稍候…")
            return
        }
        if (!silent) a.toast("正在与 WebDAV 云端双向同步…")

        val appCtx: Context = a.applicationContext ?: a
        val weakAct = WeakReference(a)
        SYNC_EXEC.execute(Runnable {
            val act = weakAct.get()
            if (act == null || act.isDestroyed || act.isFinishing) {
                IN_FLIGHT.set(false)
                return@Runnable
            }
            try {
                val pass = SecureStorage.getWebdavPass(appCtx)
                if (SecureStorage.consumeReenterPasswordRequired(appCtx)) {
                    RUNTIME.tracker.onFailure(System.currentTimeMillis())
                    val reauthAct = weakAct.get()
                    if (reauthAct != null && !reauthAct.isDestroyed && !reauthAct.isFinishing) {
                        reauthAct.ui.post {
                            if (reauthAct.isDestroyed || reauthAct.isFinishing) return@post
                            reauthAct.prefs.edit()
                                .putString(
                                    Prefs.SYNC_LAST_STATUS,
                                    "失败: ${SecureStorage.REENTER_PASSWORD_MESSAGE}",
                                )
                                .apply()
                            if (!silent) {
                                reauthAct.notice(SecureStorage.REENTER_PASSWORD_MESSAGE)
                            } else {
                                reauthAct.toast(SecureStorage.REENTER_PASSWORD_MESSAGE)
                            }
                        }
                    }
                    return@Runnable
                }
                val now = System.currentTimeMillis()
                RUNTIME.tracker.onAttemptStart(now)
                val resultRef = AtomicReference<CloudSync.MergeResult?>()
                CloudSync.syncWebdav(url, user, pass) { remoteJson ->
                    val cur = weakAct.get()
                    if (cur == null || cur.isDestroyed || cur.isFinishing) {
                        throw IOException("页面已销毁，终止同步")
                    }
                    val res = mergeAndPersistLocal(cur, remoteJson, now)
                    resultRef.set(res)
                    res
                }
                val doneMs = System.currentTimeMillis()
                RUNTIME.tracker.onSuccess(doneMs)
                val r = resultRef.get()
                val okSummary = formatCounts("同步成功", r, syncSubs)
                val currentAct = weakAct.get()
                if (currentAct != null && !currentAct.isDestroyed && !currentAct.isFinishing) {
                    currentAct.ui.post {
                        if (currentAct.isDestroyed || currentAct.isFinishing) return@post
                        currentAct.prefs.edit()
                            .putLong(Prefs.SYNC_LAST_TIME, doneMs)
                            .putString(Prefs.SYNC_LAST_STATUS, okSummary)
                            .apply()
                        if (!silent && !currentAct.isFinishing) {
                            currentAct.toast("云同步完成（$okSummary）")
                        }
                        if (onComplete != null && ((r != null && r.changed) || !silent)) {
                            onComplete.run()
                        }
                    }
                }
            } catch (e: Exception) {
                RUNTIME.tracker.onFailure(System.currentTimeMillis())
                AppLog.w("CloudSync", "WebDAV sync failed", e)
                val errMsg = e.message ?: e.javaClass.simpleName
                val currentAct = weakAct.get()
                if (currentAct != null && !currentAct.isDestroyed && !currentAct.isFinishing) {
                    currentAct.ui.post {
                        if (currentAct.isDestroyed || currentAct.isFinishing) return@post
                        currentAct.prefs.edit()
                            .putString(Prefs.SYNC_LAST_STATUS, "失败: $errMsg")
                            .apply()
                        if (!silent && !currentAct.isFinishing) {
                            currentAct.notice("云同步未完成：$errMsg")
                        }
                    }
                }
            } finally {
                IN_FLIGHT.set(false)
            }
        })
    }

    @JvmStatic
    fun runLanPeerSync(a: MainActivity?, peerInput: String?, onComplete: Runnable?) {
        if (a == null || a.privateMode) {
            if (a != null && a.privateMode) a.toast("隐私空间数据不参与局域网同步")
            return
        }
        if (!IN_FLIGHT.compareAndSet(false, true)) {
            a.toast("正在同步中，请稍候…")
            return
        }
        val syncSubs = isSyncSubscriptionsEnabled(a)
        a.toast("正在连接局域网设备双向同步…")
        SYNC_EXEC.execute(Runnable {
            try {
                val now = System.currentTimeMillis()
                val r = CloudSync.syncLanPeer(
                    peerInput,
                    object : CloudSync.LanPeerCallback {
                        @Throws(Exception::class)
                        override fun exportLocalPayload(): String {
                            return exportCurrentPayload(a, now)
                        }

                        @Throws(Exception::class)
                        override fun applyMergedPayload(remoteMergedPayloadJson: String?): CloudSync.MergeResult {
                            return mergeAndPersistLocal(a, remoteMergedPayloadJson ?: "", now)
                        }
                    },
                )
                val okSummary = formatCounts("局域网同步成功", r, syncSubs)
                a.ui.post {
                    a.prefs.edit()
                        .putLong(Prefs.SYNC_LAST_TIME, now)
                        .putString(Prefs.SYNC_LAST_STATUS, okSummary)
                        .apply()
                    if (!a.isFinishing) {
                        a.toast(okSummary)
                        onComplete?.run()
                    }
                }
            } catch (e: Exception) {
                AppLog.w("CloudSync", "LAN sync failed", e)
                val errMsg = e.message ?: e.javaClass.simpleName
                a.ui.post {
                    if (!a.isFinishing) {
                        a.notice("局域网同步未完成：$errMsg")
                    }
                }
            } finally {
                IN_FLIGHT.set(false)
            }
        })
    }

    /** Opens the Multi-Device Cloud & LAN Sync configuration dialog. */
    @JvmStatic
    fun show(a: MainActivity, onUpdated: Runnable?) {
        if (a.privateMode) {
            a.notice("隐私空间内的观看记录、收藏与订阅严格仅保存在本机，不会上传到 WebDAV 或通过局域网同步。")
            return
        }
        val dlg = com.poixtig.kino.compose.KinoComposeCloudSyncModal.show(
            a = a,
            onSaveAndSync = { u, usr, pwd, pwdEdited, auto, subs ->
                val proceed = Runnable {
                    saveWebdavValues(a, u, usr, pwd, pwdEdited, false, auto, subs)
                    runWebdavSync(a, false) {
                        if (onUpdated != null) onUpdated.run() else a.refresh()
                    }
                }
                if (isCleartextHttpWithPassword(u, pwd)) {
                    confirmCleartextHttpWarning(a, proceed)
                } else {
                    proceed.run()
                }
            },
            onOpenLanSync = {
                showLanConnectDialog(a, onUpdated)
            },
        )
        activeDialogRef = WeakReference(dlg)
        activeDialogOwnerRef = WeakReference(a)
    }

    @JvmStatic
    fun showLanConnectDialog(a: MainActivity, onUpdated: Runnable?) {
        val panel = a.vertical()
        panel.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(4))

        val tip = a.text(
            if (a.isTvDevice()) {
                "在另一台设备打开「多端网络同步 → 本机局域网接收码」，点击输入框右侧二维码图标即可用手机扫码发送对方地址："
            } else {
                "在另一台设备打开「多端网络同步 → 本机局域网接收码」（或电视「手机扫码配置」），将该设备上显示的局域网地址输入或粘贴到下方："
            },
            13f,
            MainActivity.MUTED,
        )
        tip.setLineSpacing(a.dp(3).toFloat(), 1f)
        panel.addView(tip)
        a.gap(panel, 10)

        val peerInput = styledInput(a, "http://…/configure/…", "", false)
        peerInput.tag = "lan-sync-peer-input"
        panel.addView(
            TvQrInputHelper.wrap(a, peerInput, "对方局域网同步地址"),
            LinearLayout.LayoutParams(-1, -2),
        )

        val lanDialog = AppDialog.Builder(a)
            .setTitle("连接局域网其他设备")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setPositiveButton("立即双向同步") { _, _ ->
                val raw = peerInput.text.toString().trim()
                if (raw.isEmpty()) {
                    a.toast("请输入对方设备的局域网同步地址")
                    return@setPositiveButton
                }
                runLanWebdavBindAndSync(a, raw) {
                    if (onUpdated != null) onUpdated.run() else a.refresh()
                }
            }
            .create()
        activeDialogRef = WeakReference(lanDialog)
        activeDialogOwnerRef = WeakReference(a)
        lanDialog.show()
    }

    @JvmStatic
    fun isCleartextHttpWithPassword(url: String?, password: String?): Boolean {
        return KinoCloudSyncDialogSupport.isCleartextHttpWithPassword(url, password)
    }

    private fun confirmCleartextHttpWarning(a: MainActivity, onConfirm: Runnable) {
        AppDialog.Builder(a)
            .setTitle("明文传输风险提示")
            .setMessage("您配置的 WebDAV 服务使用未加密的 HTTP 协议（http://），账号与应用密码将以明文在网络中传输，可能存在凭据泄露风险。建议使用 HTTPS 协议。\n\n是否确认继续保存？")
            .setPositiveButton("继续保存") { _, _ -> onConfirm.run() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun saveWebdavValues(
        a: MainActivity,
        url: String,
        user: String,
        pass: String,
        shouldPersistPass: Boolean,
        notifyReauth: Boolean,
        autoSync: Boolean,
        syncSubs: Boolean,
    ) {
        RUNTIME.tracker.resetBackoff()
        a.prefs.edit()
            .putString(Prefs.WEBDAV_URL, url.trim())
            .putString(Prefs.WEBDAV_USER, user.trim())
            .putBoolean(Prefs.WEBDAV_AUTO, autoSync)
            .putBoolean(Prefs.WEBDAV_SYNC_SUBS, syncSubs)
            .apply()
        if (shouldPersistPass) {
            val appCtx: Context = a.applicationContext ?: a
            val weakAct = WeakReference(a)
            SYNC_EXEC.execute(Runnable {
                SecureStorage.setWebdavPass(appCtx, pass)
                if (notifyReauth && SecureStorage.consumeReenterPasswordRequired(appCtx)) {
                    val cur = weakAct.get()
                    if (cur != null && !cur.isDestroyed && !cur.isFinishing) {
                        cur.ui.post {
                            if (!cur.isDestroyed && !cur.isFinishing) {
                                cur.notice(SecureStorage.REENTER_PASSWORD_MESSAGE)
                            }
                        }
                    }
                }
            })
        }
    }

    private fun styledInput(
        a: MainActivity,
        hint: String,
        value: String?,
        password: Boolean,
    ): EditText {
        val input = EditText(a)
        input.hint = hint
        input.setHintTextColor(0xff6b7280.toInt())
        input.setTextColor(MainActivity.WHITE)
        input.textSize = 14f
        input.setSingleLine(true)
        if (password) {
            input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10))
        UiCompat.setDefaultFocusHighlightEnabled(input, false)
        val applyInputBg: (Boolean) -> Unit = { focused ->
            TvSurface.applyRounded(
                input,
                if (focused) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dp(10).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                maxOf(1, a.dp(if (focused) 2f else 1f)),
            )
        }
        applyInputBg(false)
        input.setOnFocusChangeListener { _, f -> applyInputBg(f) }
        if (!value.isNullOrEmpty()) {
            input.setText(value)
            input.setSelection(value.length)
        }
        return input
    }

}
