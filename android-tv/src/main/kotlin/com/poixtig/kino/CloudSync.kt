// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import com.poixtig.kino.core.KinoHttpClient
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Cross-device cloud (WebDAV) and LAN peer-to-peer synchronization engine (`kino-sync` v2).
 *
 * Syncs public watch-history bookmarks, favorites, deletion tombstones, and optionally user public
 * subscription configurations across Android TV, Android Mobile/Tablet, Android Lite, iOS, iPadOS,
 * macOS, and Windows. Never exports or mutates Private Space data, cloud drive tokens, or Emby
 * credentials.
 */
internal object CloudSync {
    private val RX_SHA256_HEX: Pattern = Pattern.compile("[0-9a-f]{64}")

    const val SCHEMA: String = "kino-sync"
    const val VERSION: Int = 2
    const val DEFAULT_FILE: String = "kino-sync.json"
    const val MAX_TOMBSTONES: Int = 300
    const val MAX_SYNC_BYTES: Int = 8 * 1024 * 1024

    private const val MAX_NO_CONDITIONAL_HOSTS: Int = 128

    private val MKCOL_CLIENT: OkHttpClient by lazy {
        com.poixtig.kino.core.KinoHttpClient.withTimeouts(
            connectMs = 10_000,
            readMs = 10_000,
            followRedirects = false,
        )
    }

    private val NO_CONDITIONAL_CREATE_HOSTS: MutableSet<String> =
        Collections.synchronizedSet(HashSet())

    private val ACTIVE_SERIAL_EXECUTOR: ThreadLocal<ExecutorService?> = ThreadLocal()

    fun interface MergeCallback {
        @Throws(Exception::class)
        fun merge(remotePayloadJson: String?): MergeResult
    }

    interface LanPeerCallback {
        @Throws(Exception::class)
        fun exportLocalPayload(): String

        @Throws(Exception::class)
        fun applyMergedPayload(remoteMergedPayloadJson: String?): MergeResult
    }

    interface LocalStore {
        fun readHistoryJson(): String?

        fun readFavoritesJson(): String?

        fun readTombstonesJson(): String?

        fun writeMerged(
            historyJson: String,
            favoritesJson: String,
            tombstonesJson: String,
            result: MergeResult,
        )
    }

    interface DelayScheduler {
        fun postDelayed(task: Runnable, delayMs: Long)

        fun removeCallbacks(task: Runnable)
    }

    fun interface CredentialLoader {
        @Throws(Exception::class)
        fun loadPassword(): String?
    }

    /** Tracks auto-push attempt timestamps and exponential failure backoff (1, 2, 4, 8 -> 15m). */
    internal class AutoPushTracker {
        companion object {
            const val NORMAL_MIN_INTERVAL_MS: Long = 5 * 60 * 1000L
            const val IMMEDIATE_DEBOUNCE_MS: Long = 2500L
            const val READY_DEBOUNCE_MS: Long = 3000L
            const val BASE_BACKOFF_MS: Long = 60 * 1000L
            const val MAX_BACKOFF_MS: Long = 15 * 60 * 1000L

            @JvmStatic
            fun backoffMsForFailures(failures: Int): Long =
                KinoCloudSyncUrlAndCodecSupport.backoffMsForFailures(
                    failures,
                    BASE_BACKOFF_MS,
                    MAX_BACKOFF_MS,
                )
        }

        private var lastAutoPushMs: Long = 0L
        private var consecutiveFailures: Int = 0

        @Synchronized
        fun onAttemptStart(nowMs: Long) {
            lastAutoPushMs = nowMs
        }

        @Synchronized
        fun onSuccess(nowMs: Long) {
            lastAutoPushMs = nowMs
            consecutiveFailures = 0
        }

        @Synchronized
        fun onFailure(nowMs: Long) {
            if (lastAutoPushMs <= 0L || nowMs > lastAutoPushMs) {
                lastAutoPushMs = nowMs
            }
            consecutiveFailures++
        }

        @Synchronized
        fun resetBackoff() {
            consecutiveFailures = 0
        }

        @Synchronized
        fun resetAllForTest() {
            lastAutoPushMs = 0L
            consecutiveFailures = 0
        }

        @Synchronized
        fun lastAutoPushMs(): Long = lastAutoPushMs

        @Synchronized
        fun consecutiveFailures(): Int = consecutiveFailures

        @Synchronized
        fun computeDelayMs(nowMs: Long, immediate: Boolean): Long {
            if (consecutiveFailures > 0) {
                val backoff = backoffMsForFailures(consecutiveFailures)
                val elapsed = if (lastAutoPushMs > 0L) max(0L, nowMs - lastAutoPushMs) else backoff
                if (elapsed < backoff) {
                    return backoff - elapsed
                }
                return if (immediate) IMMEDIATE_DEBOUNCE_MS else READY_DEBOUNCE_MS
            }
            if (immediate) {
                return IMMEDIATE_DEBOUNCE_MS
            }
            if (lastAutoPushMs > 0L) {
                val elapsed = max(0L, nowMs - lastAutoPushMs)
                if (elapsed < NORMAL_MIN_INTERVAL_MS) {
                    return NORMAL_MIN_INTERVAL_MS - elapsed
                }
            }
            return READY_DEBOUNCE_MS
        }
    }

    /**
     * Coordinates single-threaded background sync execution, owner-scoped UI auto-push
     * cancellation, and un-cancellable exit pushes.
     */
    internal class SyncRuntime {
        @JvmField
        val syncExec: ExecutorService =
            com.poixtig.kino.core.KinoStorageRuntime.createSerialExecutor("kino-cloud-sync")

        @JvmField
        val tracker: AutoPushTracker = AutoPushTracker()

        private var pendingScheduler: DelayScheduler? = null
        private var pendingCallback: Runnable? = null
        private var pendingOwnerRef: WeakReference<Any>? = null

        @Synchronized
        fun scheduleOwned(
            owner: Any?,
            scheduler: DelayScheduler,
            delayMs: Long,
            action: Runnable,
        ) {
            val prevCb = pendingCallback
            val prevSched = pendingScheduler
            if (prevCb != null && prevSched != null) {
                prevSched.removeCallbacks(prevCb)
            }
            pendingOwnerRef = owner?.let { WeakReference(it) }
            pendingScheduler = scheduler
            val wrapper =
                object : Runnable {
                    override fun run() {
                        synchronized(this@SyncRuntime) {
                            if (pendingCallback === this) {
                                pendingCallback = null
                                pendingOwnerRef = null
                                pendingScheduler = null
                            }
                        }
                        action.run()
                    }
                }
            pendingCallback = wrapper
            scheduler.postDelayed(wrapper, delayMs)
        }

        @Synchronized
        fun cancelOwned(owner: Any?): Boolean {
            val cb = pendingCallback ?: return false
            val currentOwner = pendingOwnerRef?.get()
            if (owner != null && currentOwner != null && currentOwner !== owner) {
                return false
            }
            pendingScheduler?.removeCallbacks(cb)
            pendingCallback = null
            pendingOwnerRef = null
            pendingScheduler = null
            return true
        }

        fun submitExitPush(
            rawUrl: String?,
            username: String?,
            passwordLoader: CredentialLoader?,
            merger: MergeCallback,
        ): Future<MergeResult> =
            syncExec.submit(
                Callable {
                    tracker.onAttemptStart(System.currentTimeMillis())
                    try {
                        val pass = passwordLoader?.loadPassword() ?: ""
                        val res = syncWebdav(rawUrl, username, pass, merger)
                        tracker.onSuccess(System.currentTimeMillis())
                        res
                    } catch (e: Exception) {
                        tracker.onFailure(System.currentTimeMillis())
                        throw e
                    }
                },
            )
    }

    @JvmStatic
    @Throws(Exception::class)
    fun mergeSerial(
        serialExecutor: ExecutorService?,
        store: LocalStore,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        remotePayloadJson: String?,
        now: Long,
    ): MergeResult =
        mergeSerial(
            serialExecutor,
            store,
            localSubscriptions,
            syncSubscriptions,
            true,
            remotePayloadJson,
            now,
        )

    @JvmStatic
    @Throws(Exception::class)
    fun mergeSerial(
        serialExecutor: ExecutorService?,
        store: LocalStore,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        syncHistory: Boolean,
        remotePayloadJson: String?,
        now: Long,
    ): MergeResult {
        val task =
            Callable {
                val prev = ACTIVE_SERIAL_EXECUTOR.get()
                ACTIVE_SERIAL_EXECUTOR.set(serialExecutor)
                try {
                    val maxEpochRetries = 4
                    for (attempt in 0..maxEpochRetries) {
                        val epochBeforeRead = WatchHistory.restoreEpoch()
                        val localHist = store.readHistoryJson()
                        val localFav = store.readFavoritesJson()
                        val localTomb = store.readTombstonesJson()
                        if (epochBeforeRead != WatchHistory.restoreEpoch()) {
                            if (attempt < maxEpochRetries) {
                                continue
                            }
                            throw IOException("本地数据刚被备份还原更新，已取消过期云同步合并")
                        }
                        val res =
                            merge(
                                localHist,
                                localFav,
                                localTomb,
                                localSubscriptions,
                                syncSubscriptions,
                                syncHistory,
                                remotePayloadJson,
                                now,
                            )
                        synchronized(WatchHistory.PERSISTENCE_LOCK) {
                            if (epochBeforeRead != WatchHistory.restoreEpoch()) {
                                // A manual backup restore committed while this merge was
                                // reading or computing; discard the stale merge result so it is
                                // neither written locally nor uploaded remotely, and recompute
                                // from the post-restore local state.
                                if (attempt < maxEpochRetries) {
                                    return@synchronized
                                }
                                throw IOException("本地数据刚被备份还原更新，已取消过期云同步合并")
                            }
                            store.writeMerged(
                                res.historyJson,
                                res.favoritesJson,
                                res.tombstonesJson,
                                res,
                            )
                            return@Callable res
                        }
                    }
                    throw IOException("本地数据刚被备份还原更新，已取消过期云同步合并")
                } finally {
                    ACTIVE_SERIAL_EXECUTOR.set(prev)
                }
            }
        if (serialExecutor == null || ACTIVE_SERIAL_EXECUTOR.get() === serialExecutor) {
            return task.call()
        }
        try {
            return serialExecutor.submit(task).get(15, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is Exception) throw cause
            throw IOException("串行合并写入失败", cause)
        } catch (e: TimeoutException) {
            throw IOException("串行合并写入超时 (15s)", e)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("串行合并写入中断", e)
        }
    }

    /** Public subscription item synchronized across devices in `kino-sync` v2. */
    internal class SubscriptionItem {
        @JvmField var key: String = ""
        @JvmField var name: String = ""
        @JvmField var url: String = ""
        @JvmField var rawContent: String = ""
        @JvmField var enabled: Boolean = true
        @JvmField var selectedSiteKey: String = ""
        @JvmField var groupTag: String = ""
        @JvmField var updatedAt: Long = 1L

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            val safeKey = key
            val o =
                JSONObject()
                    .put("id", safeKey)
                    .put("syncKey", safeKey)
                    .put("key", safeKey)
                    .put("name", if (name.isEmpty()) "我的订阅" else name)
                    .put("url", url)
                    .put("rawContent", rawContent)
                    .put("isPrivate", false)
                    .put("enabled", enabled)
                    .put("selectedSiteKey", selectedSiteKey)
                    .put("updatedAt", max(1L, updatedAt))
            if (groupTag.isNotEmpty()) {
                o.put("group", groupTag)
                o.put("groupTag", groupTag)
            }
            return o
        }

        companion object {
            @JvmStatic
            @Throws(Exception::class)
            fun create(
                name: String?,
                originUrl: String?,
                rawConfig: String?,
                enabled: Boolean,
                selectedSiteKey: String?,
                updatedAt: Long,
            ): SubscriptionItem? {
                var cleanUrl = originUrl?.trim() ?: ""
                if (cleanUrl.lowercase(Locale.ROOT).startsWith("file:")) {
                    cleanUrl = ""
                }
                if (cleanUrl.isNotEmpty() && !Cms.isHttp(cleanUrl)) {
                    cleanUrl = ""
                }
                val publicRaw = sanitizePublicRawConfig(rawConfig)
                if (cleanUrl.isEmpty() && publicRaw.isEmpty()) return null
                val item = SubscriptionItem()
                item.url = cleanUrl
                item.rawContent = publicRaw
                item.key = ConfigLibrary.identity(cleanUrl, publicRaw)
                item.name = if (name.isNullOrBlank()) "我的订阅" else name.trim()
                item.enabled = enabled
                item.selectedSiteKey = selectedSiteKey?.trim() ?: ""
                item.updatedAt = max(1L, updatedAt)
                return item
            }

            @JvmStatic
            fun fromRemoteJson(o: JSONObject?): SubscriptionItem? {
                if (o == null) return null
                val grp = o.optString("group", o.optString("groupTag", "")).trim()
                if (isTruthyPrivateFlag(o.opt("isPrivate")) ||
                    isTruthyPrivateFlag(o.opt("hidden")) ||
                    grp.contains("隐私") ||
                    grp.contains("私密")
                ) {
                    return null
                }
                val whUrl = o.optString("warehouseUrl", "").trim()
                val rawUrl =
                    if (whUrl.isEmpty()) {
                        o.optString("url", o.optString("origin", "")).trim()
                    } else {
                        whUrl
                    }
                if (rawUrl.lowercase(Locale.ROOT).startsWith("file:")) {
                    return null
                }
                val cleanUrl = if (Cms.isHttp(rawUrl)) rawUrl else ""
                val rawCfg =
                    sanitizePublicRawConfig(o.optString("rawContent", o.optString("raw", "")))
                if (cleanUrl.isEmpty() && rawCfg.isEmpty()) {
                    return null
                }
                return try {
                    val providedKey =
                        o.optString("syncKey", o.optString("key", o.optString("id", "")))
                            .trim()
                            .lowercase(Locale.ROOT)
                    val canonicalKey =
                        if (cleanUrl.isNotEmpty() || rawCfg.isNotEmpty()) {
                            ConfigLibrary.identity(cleanUrl, rawCfg)
                        } else if (RX_SHA256_HEX.matcher(providedKey).matches()) {
                            providedKey
                        } else {
                            return null
                        }
                    val item = SubscriptionItem()
                    item.key = canonicalKey
                    val parsedName = o.optString("name", "").trim()
                    item.name = if (parsedName.isEmpty()) "我的订阅" else parsedName
                    item.url = cleanUrl
                    item.rawContent = rawCfg
                    item.enabled = o.optBoolean("enabled", true)
                    item.selectedSiteKey =
                        o.optString("selectedSiteKey", o.optString("selected", "")).trim()
                    item.groupTag = grp
                    item.updatedAt = max(1L, o.optLong("updatedAt", o.optLong("updated", 1L)))
                    item
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    @JvmStatic
    fun isTruthyPrivateFlag(flag: Any?): Boolean =
        KinoCloudSyncUrlAndCodecSupport.isTruthyPrivateFlag(flag)

    private fun isPrivateJsonEntry(entry: Any?): Boolean {
        if (entry !is JSONObject) return false
        if (isTruthyPrivateFlag(entry.opt("isPrivate")) ||
            isTruthyPrivateFlag(entry.opt("private")) ||
            isTruthyPrivateFlag(entry.opt("hidden")) ||
            "private".equals(entry.optString("space", "").trim(), ignoreCase = true)
        ) {
            return true
        }
        val group = entry.optString("group", "")
        return group.contains("隐私") || group.contains("私密")
    }

    /**
     * Strips any private site or live source from raw subscription JSON so Private Space entries
     * never leave the device.
     */
    @JvmStatic
    fun sanitizePublicRawConfig(raw: String?): String {
        if (raw == null) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val unpacked = Cms.withoutComments(trimmed)
            val obj = JSONObject(unpacked)
            if (obj.has("api") && isPrivateJsonEntry(obj)) {
                return ""
            }
            var modified = false
            var hadFilteredArray = false
            var remainingPublicItems = 0
            val keys = arrayOf("sites", "lives")
            for (k in keys) {
                val field = obj.opt(k)
                if (field is JSONArray) {
                    hadFilteredArray = true
                    val clean = JSONArray()
                    for (i in 0 until field.length()) {
                        val item = field.opt(i)
                        if (isPrivateJsonEntry(item)) {
                            modified = true
                        } else {
                            clean.put(item)
                            remainingPublicItems++
                        }
                    }
                    if (modified) obj.put(k, clean)
                } else if (field is JSONObject && isPrivateJsonEntry(field)) {
                    hadFilteredArray = true
                    modified = true
                    obj.put(k, JSONArray())
                }
            }
            if (!modified) return raw
            val depots = obj.optJSONArray("urls") ?: obj.optJSONArray("depots")
            if (hadFilteredArray &&
                remainingPublicItems == 0 &&
                (depots == null || depots.length() == 0)
            ) {
                return ""
            }
            obj.toString()
        } catch (_: Exception) {
            raw
        }
    }

    internal class MergeResult(
        @JvmField val historyJson: String,
        @JvmField val favoritesJson: String,
        @JvmField val tombstonesJson: String,
        @JvmField val subscriptions: List<SubscriptionItem>?,
        @JvmField val payloadJson: String,
        @JvmField val historyCount: Int,
        @JvmField val favoriteCount: Int,
        @JvmField val subscriptionCount: Int,
        @JvmField val changed: Boolean,
        @JvmField val subscriptionsChanged: Boolean,
    )

    /**
     * Tracks deletion and favorite-addition timestamps so deleted items do not resurrect across
     * devices.
     *
     * - `hist:<site>\n<id>` -> epoch millis when watch-history bookmark was deleted
     * - `fav:<site>\n<id>` -> epoch millis when favorite was removed
     * - `add:<site>\n<id>` -> epoch millis when favorite was added locally
     * - `sub:<sha256-hex>` -> epoch millis when subscription was deleted locally
     */
    internal class Tombstones {
        @JvmField val stamps: MutableMap<String, Long> = LinkedHashMap()

        fun json(): String = toJsonObject().toString()

        fun toJsonObject(): JSONObject {
            val list = ArrayList(stamps.entries)
            list.sortWith { a, b -> b.value.compareTo(a.value) }
            val out = JSONObject()
            for (i in 0 until min(MAX_TOMBSTONES, list.size)) {
                val e = list[i]
                if (e.value > 0L) {
                    try {
                        out.put(e.key, e.value)
                    } catch (ex: JSONException) {
                        AppLog.w("CloudSync", "Failed to serialize tombstone key", ex)
                    }
                }
            }
            return out
        }

        fun putMax(key: String?, ts: Long) {
            if (key.isNullOrEmpty() || ts <= 0L) return
            val prev = stamps[key]
            if (prev == null || ts > prev) stamps[key] = ts
        }

        fun get(key: String?): Long {
            if (key == null) return 0L
            return stamps[key] ?: 0L
        }

        fun merge(other: Tombstones?) {
            if (other == null) return
            for ((k, v) in other.stamps) {
                putMax(k, v)
            }
        }

        companion object {
            @JvmStatic
            fun owns(key: String?): Boolean =
                key != null &&
                    (key.startsWith("hist:") ||
                        key.startsWith("fav:") ||
                        key.startsWith("add:") ||
                        key.startsWith("sub:"))

            @JvmStatic
            fun read(raw: String?): Tombstones {
                val t = Tombstones()
                if (raw.isNullOrEmpty()) return t
                try {
                    val obj = JSONObject(raw)
                    val keys = obj.keys()
                    val names = ArrayList<String>()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (owns(key)) names.add(key)
                    }
                    names.sortWith { a, b -> obj.optLong(b).compareTo(obj.optLong(a)) }
                    for (i in 0 until min(MAX_TOMBSTONES, names.size)) {
                        val k = names[i]
                        val ts = obj.optLong(k, 0L)
                        if (k.isNotEmpty() && ts > 0L) t.stamps[k] = ts
                    }
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "Failed to parse tombstones JSON", e)
                }
                return t
            }

            @JvmStatic
            fun recordHistoryDelete(raw: String?, itemKey: String?, now: Long): String {
                val t = read(raw)
                if (!itemKey.isNullOrEmpty()) {
                    t.putMax("hist:$itemKey", now)
                }
                return t.json()
            }

            @JvmStatic
            fun recordHistoryClear(
                raw: String?,
                currentEntries: List<WatchHistory.Entry>?,
                now: Long,
            ): String {
                val t = read(raw)
                if (currentEntries != null) {
                    for (e in currentEntries) {
                        if (e != null && e.site != null && e.id != null) {
                            t.putMax("hist:" + e.key(), now)
                        }
                    }
                }
                return t.json()
            }

            @JvmStatic
            fun recordFavoriteToggle(
                raw: String?,
                itemKey: String?,
                nowFavorited: Boolean,
                now: Long,
            ): String {
                val t = read(raw)
                if (!itemKey.isNullOrEmpty()) {
                    if (nowFavorited) {
                        t.stamps["add:$itemKey"] = now
                        t.stamps.remove("fav:$itemKey")
                    } else {
                        t.stamps["fav:$itemKey"] = now
                        t.stamps.remove("add:$itemKey")
                    }
                }
                return t.json()
            }

            @JvmStatic
            fun recordSubscriptionUpsert(raw: String?, subKey: String?): String {
                val t = read(raw)
                if (!subKey.isNullOrEmpty()) {
                    t.stamps.remove("sub:$subKey")
                }
                return t.json()
            }

            @JvmStatic
            fun recordSubscriptionDelete(raw: String?, subKey: String?, now: Long): String {
                val t = read(raw)
                if (!subKey.isNullOrEmpty()) {
                    t.putMax("sub:$subKey", now)
                }
                return t.json()
            }
        }
    }

    @JvmStatic
    fun exportPayload(
        historyJson: String?,
        favoritesJson: String?,
        tombstonesJson: String?,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        now: Long,
    ): String =
        exportPayload(
            historyJson,
            favoritesJson,
            tombstonesJson,
            localSubscriptions,
            syncSubscriptions,
            null,
            now,
        )

    @JvmStatic
    fun exportPayload(
        historyJson: String?,
        favoritesJson: String?,
        tombstonesJson: String?,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        preservedRemoteSubscriptions: JSONArray?,
        now: Long,
    ): String {
        val history = WatchHistory.read(historyJson)
        val favs = Favorites.read(favoritesJson)
        val tombs = Tombstones.read(tombstonesJson)
        val histArr = JSONArray()
        for (e in history) {
            try {
                histArr.put(e.json())
            } catch (ex: JSONException) {
                AppLog.w("CloudSync", "Failed to serialize history entry", ex)
            }
        }
        val favArr = JSONArray()
        for (f in favs) {
            try {
                val favTs = max(1L, tombs.get("add:" + f.key()))
                favArr.put(f.json().put("updated", favTs).put("addedAt", favTs))
            } catch (ex: JSONException) {
                AppLog.w("CloudSync", "Failed to serialize favorite entry", ex)
            }
        }
        return try {
            val out =
                JSONObject()
                    .put("schema", SCHEMA)
                    .put("version", VERSION)
                    .put("updated", now)
                    .put("updatedAt", now)
                    .put("watch_history", histArr)
                    .put("favorites", favArr)
                    .put("tombstones", tombs.toJsonObject())
            if (syncSubscriptions) {
                val subsArr = JSONArray()
                if (localSubscriptions != null) {
                    for (sub in localSubscriptions) {
                        if (sub == null || sub.key.isEmpty()) continue
                        if (tombs.get("sub:" + sub.key) >= sub.updatedAt) continue
                        subsArr.put(sub.toJson())
                    }
                }
                out.put("subscriptions", subsArr)
            } else if (preservedRemoteSubscriptions != null) {
                out.put("subscriptions", preservedRemoteSubscriptions)
            }
            out.toString()
        } catch (_: JSONException) {
            "{}"
        }
    }

    @JvmStatic
    fun merge(
        localHistoryJson: String?,
        localFavoritesJson: String?,
        localTombstonesJson: String?,
        remotePayloadJson: String?,
        now: Long,
    ): MergeResult =
        merge(
            localHistoryJson,
            localFavoritesJson,
            localTombstonesJson,
            null,
            false,
            remotePayloadJson,
            now,
        )

    @JvmStatic
    fun merge(
        localHistoryJson: String?,
        localFavoritesJson: String?,
        localTombstonesJson: String?,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        remotePayloadJson: String?,
        now: Long,
    ): MergeResult =
        merge(
            localHistoryJson,
            localFavoritesJson,
            localTombstonesJson,
            localSubscriptions,
            syncSubscriptions,
            true,
            remotePayloadJson,
            now,
        )

    @JvmStatic
    fun merge(
        localHistoryJson: String?,
        localFavoritesJson: String?,
        localTombstonesJson: String?,
        localSubscriptions: List<SubscriptionItem>?,
        syncSubscriptions: Boolean,
        syncHistory: Boolean,
        remotePayloadJson: String?,
        now: Long,
    ): MergeResult {
        val localHist = WatchHistory.read(localHistoryJson)
        val localFavs = Favorites.read(localFavoritesJson)
        val tombs = Tombstones.read(localTombstonesJson)

        var remoteHist: List<WatchHistory.Entry> = ArrayList()
        val remoteFavs = ArrayList<Favorites.Entry>()
        val remoteFavAdded = LinkedHashMap<String, Long>()
        val remoteSubs = ArrayList<SubscriptionItem>()
        var rawRemoteSubsArray: JSONArray? = null
        var rawRemoteHistArray: JSONArray? = null
        var rawRemoteFavsArray: JSONArray? = null
        var rawRemoteTombsObj: JSONObject? = null

        if (!remotePayloadJson.isNullOrBlank()) {
            try {
                val root = JSONObject(remotePayloadJson)
                val schema = root.optString("schema", root.optString("format", ""))
                if (schema.isNotEmpty() &&
                    SCHEMA != schema &&
                    "kino-backup" != schema &&
                    "Kino-1" != schema
                ) {
                    throw IllegalArgumentException("不支持的同步文件格式: $schema")
                }
                if (SCHEMA == schema && root.optInt("version", 1) > VERSION) {
                    throw IllegalArgumentException("同步文件版本较新，请升级电视端后再同步")
                }
                val remoteTombObj = root.optJSONObject("tombstones")
                rawRemoteTombsObj = remoteTombObj
                if (remoteTombObj != null) {
                    if (syncHistory) {
                        tombs.merge(Tombstones.read(remoteTombObj.toString()))
                    } else {
                        val tKeys = remoteTombObj.keys()
                        val subOnlyTombs = JSONObject()
                        while (tKeys.hasNext()) {
                            val tk = tKeys.next()
                            if (tk != null && tk.startsWith("sub:")) {
                                subOnlyTombs.put(tk, remoteTombObj.optLong(tk))
                            }
                        }
                        tombs.merge(Tombstones.read(subOnlyTombs.toString()))
                    }
                }
                var hArr =
                    root.optJSONArray("watch_history")
                        ?: root.optJSONArray("history")
                        ?: root.optJSONArray("watchHistory")
                val prefsBag = root.optJSONObject("prefs") ?: root.optJSONObject("settings")
                if (hArr == null && prefsBag != null) {
                    val rawH = prefsBag.opt("watch_history")
                    if (rawH is JSONArray) {
                        hArr = rawH
                    } else if (rawH is String && rawH.isNotEmpty()) {
                        hArr = JSONArray(rawH)
                    }
                }
                rawRemoteHistArray = hArr
                if (syncHistory && hArr != null) {
                    remoteHist = parseRemoteHistory(hArr)
                }
                var fArr = root.optJSONArray("favorites")
                if (fArr == null && prefsBag != null) {
                    val rawF = prefsBag.opt("favorites")
                    if (rawF is JSONArray) {
                        fArr = rawF
                    } else if (rawF is String && rawF.isNotEmpty()) {
                        fArr = JSONArray(rawF)
                    }
                }
                rawRemoteFavsArray = fArr
                if (syncHistory && fArr != null) {
                    parseRemoteFavorites(fArr, remoteFavs, remoteFavAdded)
                }
                val subsNode = root.optJSONArray("subscriptions")
                if (root.has("subscriptions") && subsNode != null) {
                    rawRemoteSubsArray = subsNode
                    for (i in 0 until subsNode.length()) {
                        val sub = SubscriptionItem.fromRemoteJson(subsNode.optJSONObject(i))
                        if (sub != null) remoteSubs.add(sub)
                    }
                } else if (prefsBag != null && prefsBag.optJSONArray("saved_subscriptions") != null) {
                    val savedSubs = prefsBag.optJSONArray("saved_subscriptions")
                    if (savedSubs != null) {
                        for (i in 0 until savedSubs.length()) {
                            val sub = SubscriptionItem.fromRemoteJson(savedSubs.optJSONObject(i))
                            if (sub != null) remoteSubs.add(sub)
                        }
                    }
                } else if ("Kino-1" == schema || "kino-backup" == schema) {
                    val origin = root.optString("origin", "").trim()
                    val cfgRaw = root.optString("rawConfig", root.optString("config", ""))
                    val legacy = SubscriptionItem.create("备份订阅", origin, cfgRaw, true, "", 1L)
                    if (legacy != null) remoteSubs.add(legacy)
                }
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("远端同步数据解析失败", e)
            }
        }

        // 1. Merge WatchHistory (Last-Write-Wins on `updated`, respecting `hist:` tombstones)
        val histMap = LinkedHashMap<String, WatchHistory.Entry>()
        for (e in localHist) {
            val delAt = tombs.get("hist:" + e.key())
            if (delAt > 0L && delAt >= e.updated) continue
            histMap[e.key()] = e
        }
        for (r in remoteHist) {
            val key = r.key()
            val delAt = tombs.get("hist:$key")
            if (delAt > 0L && delAt >= r.updated) continue
            val cur = histMap[key]
            if (cur == null) {
                histMap[key] = r
            } else {
                val sameEpisode =
                    r.index == cur.index &&
                        (r.episode.orEmpty() == cur.episode.orEmpty())
                val nearTimeMs = kotlin.math.abs(r.updated - cur.updated)
                val remoteWins =
                    when {
                        // Guard against cross-device clock skew letting a <30s accidental open
                        // overwrite deep playback progress on the same episode.
                        sameEpisode &&
                            nearTimeMs <= 60_000L &&
                            cur.position >= 60_000 &&
                            r.position in 0 until 30_000 -> false
                        sameEpisode &&
                            nearTimeMs <= 60_000L &&
                            r.position >= 60_000 &&
                            cur.position in 0 until 30_000 -> true
                        r.updated > cur.updated -> true
                        r.updated == cur.updated && r.position > cur.position -> true
                        else -> false
                    }
                if (remoteWins) {
                    if (r.poster.isNullOrEmpty() && !cur.poster.isNullOrEmpty()) r.poster = cur.poster
                    if (r.title.isNullOrEmpty() && !cur.title.isNullOrEmpty()) r.title = cur.title
                    histMap[key] = r
                } else {
                    if (cur.poster.isNullOrEmpty() && !r.poster.isNullOrEmpty()) cur.poster = r.poster
                    if (cur.title.isNullOrEmpty() && !r.title.isNullOrEmpty()) cur.title = r.title
                }
            }
        }
        var mergedHist: MutableList<WatchHistory.Entry> = ArrayList(histMap.values)
        mergedHist.sortWith { a, b -> b.updated.compareTo(a.updated) }
        if (mergedHist.size > WatchHistory.LIMIT) {
            mergedHist = ArrayList(mergedHist.subList(0, WatchHistory.LIMIT))
        }

        // 2. Merge Favorites (respecting `fav:` removal vs `add:` addition timestamps)
        val favMap = LinkedHashMap<String, Favorites.Entry>()
        for (f in localFavs) {
            val key = f.key()
            val addedAt = max(1L, tombs.get("add:$key"))
            val delAt = tombs.get("fav:$key")
            if (delAt > addedAt) continue
            tombs.putMax("add:$key", addedAt)
            favMap[key] = f
        }
        for (rf in remoteFavs) {
            val key = rf.key()
            val remoteAdded = max(1L, remoteFavAdded[key] ?: 1L)
            val localAdded = tombs.get("add:$key")
            val effectiveAdded = max(remoteAdded, localAdded)
            val delAt = tombs.get("fav:$key")
            if (delAt > effectiveAdded) continue
            tombs.putMax("add:$key", effectiveAdded)
            val existing = favMap[key]
            if (existing == null) {
                favMap[key] = rf
            } else if (existing.poster.isNullOrEmpty() && !rf.poster.isNullOrEmpty()) {
                existing.poster = rf.poster
            }
        }
        var mergedFavs: MutableList<Favorites.Entry> = ArrayList(favMap.values)
        if (mergedFavs.size > Favorites.LIMIT) {
            mergedFavs = ArrayList(mergedFavs.subList(0, Favorites.LIMIT))
        }

        // 3. Merge Public Subscriptions (when opted in)
        var mergedSubs: MutableList<SubscriptionItem>? = null
        var subsChanged = false
        if (syncSubscriptions) {
            val subMap = LinkedHashMap<String, SubscriptionItem>()
            val beforeDigest = ArrayList<String>()
            if (localSubscriptions != null) {
                for (s in localSubscriptions) {
                    if (s == null || s.key.isEmpty()) continue
                    beforeDigest.add(subscriptionStateKey(s))
                    val delAt = tombs.get("sub:" + s.key)
                    if (delAt > 0L && delAt >= s.updatedAt) continue
                    subMap[s.key] = s
                }
            }
            for (rs in remoteSubs) {
                if (rs.key.isEmpty()) continue
                val delAt = tombs.get("sub:" + rs.key)
                if (delAt > 0L && delAt >= rs.updatedAt) continue
                val cur = subMap[rs.key]
                if (cur == null) {
                    subMap[rs.key] = rs
                } else {
                    val remoteNewer =
                        rs.updatedAt > cur.updatedAt ||
                            (rs.updatedAt == cur.updatedAt &&
                                cur.rawContent.isEmpty() &&
                                rs.rawContent.isNotEmpty())
                    if (remoteNewer) {
                        if (rs.rawContent.isEmpty() && cur.rawContent.isNotEmpty()) {
                            rs.rawContent = cur.rawContent
                        }
                        if (rs.groupTag.isEmpty() && cur.groupTag.isNotEmpty()) {
                            rs.groupTag = cur.groupTag
                        }
                        subMap[rs.key] = rs
                    } else if (cur.rawContent.isEmpty() && rs.rawContent.isNotEmpty()) {
                        cur.rawContent = rs.rawContent
                    }
                }
            }
            mergedSubs = ArrayList(subMap.values)
            val afterDigest = ArrayList<String>(mergedSubs.size)
            for (s in mergedSubs) {
                afterDigest.add(subscriptionStateKey(s))
            }
            subsChanged = beforeDigest != afterDigest
        }

        if (!syncHistory) {
            val nextTombJson = tombs.json()
            val cloudTombs = JSONObject()
            if (rawRemoteTombsObj != null) {
                val rk = rawRemoteTombsObj.keys()
                while (rk.hasNext()) {
                    val k = rk.next()
                    if (!Tombstones.owns(k)) continue
                    try {
                        cloudTombs.put(k, rawRemoteTombsObj.optLong(k))
                    } catch (_: JSONException) {
                    }
                }
            }
            val localTombObj = tombs.toJsonObject()
            val lk = localTombObj.keys()
            while (lk.hasNext()) {
                val k = lk.next()
                if (k != null && k.startsWith("sub:")) {
                    val lv = localTombObj.optLong(k)
                    if (lv > cloudTombs.optLong(k)) {
                        try {
                            cloudTombs.put(k, lv)
                        } catch (_: JSONException) {
                        }
                    }
                }
            }
            val payload =
                try {
                    val out =
                        JSONObject()
                            .put("schema", SCHEMA)
                            .put("version", VERSION)
                            .put("updated", now)
                            .put("updatedAt", now)
                            .put("watch_history", rawRemoteHistArray ?: JSONArray())
                            .put("favorites", rawRemoteFavsArray ?: JSONArray())
                            .put("tombstones", cloudTombs)
                    if (syncSubscriptions) {
                        val subsArr = JSONArray()
                        if (mergedSubs != null) {
                            for (sub in mergedSubs) {
                                if (sub.key.isEmpty()) continue
                                if (tombs.get("sub:" + sub.key) >= sub.updatedAt) continue
                                subsArr.put(sub.toJson())
                            }
                        }
                        out.put("subscriptions", subsArr)
                    } else if (rawRemoteSubsArray != null) {
                        out.put("subscriptions", rawRemoteSubsArray)
                    }
                    out.toString()
                } catch (_: JSONException) {
                    "{}"
                }
            val subCount =
                if (syncSubscriptions) {
                    mergedSubs?.size ?: 0
                } else {
                    localSubscriptions?.size ?: 0
                }
            return MergeResult(
                localHistoryJson ?: "[]",
                localFavoritesJson ?: "[]",
                nextTombJson,
                mergedSubs,
                payload,
                0,
                0,
                subCount,
                subsChanged,
                subsChanged,
            )
        }

        val outHistArr = JSONArray()
        for (e in mergedHist) {
            try {
                outHistArr.put(e.json())
            } catch (ex: JSONException) {
                AppLog.w("CloudSync", "Failed to serialize merged history entry", ex)
            }
        }
        val outFavArr = JSONArray()
        for (f in mergedFavs) {
            try {
                outFavArr.put(f.json())
            } catch (ex: JSONException) {
                AppLog.w("CloudSync", "Failed to serialize merged favorite entry", ex)
            }
        }

        val nextHistJson = outHistArr.toString()
        val nextFavJson = outFavArr.toString()
        val nextTombJson = tombs.json()
        val changed =
            !sameHistory(localHist, mergedHist) || !sameFavorites(localFavs, mergedFavs) || subsChanged
        val payload =
            exportPayload(
                nextHistJson,
                nextFavJson,
                nextTombJson,
                mergedSubs,
                syncSubscriptions,
                rawRemoteSubsArray,
                now,
            )
        val subCount =
            if (syncSubscriptions) {
                mergedSubs?.size ?: 0
            } else {
                localSubscriptions?.size ?: 0
            }
        return MergeResult(
            nextHistJson,
            nextFavJson,
            nextTombJson,
            mergedSubs,
            payload,
            mergedHist.size,
            mergedFavs.size,
            subCount,
            changed,
            subsChanged,
        )
    }

    private fun subscriptionStateKey(s: SubscriptionItem): String =
        "${s.key}|${s.name}|${s.url}|${s.enabled}|${s.selectedSiteKey}|${s.rawContent.hashCode()}"

    private fun parseRemoteHistory(arr: JSONArray): List<WatchHistory.Entry> =
        com.poixtig.kino.core.KinoJsonCodec.decodeArray(arr) { o ->
            val site = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o, "site", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "siteKey"),
            ).trim()
            val id = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o, "id", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "vodId"),
            ).trim()
            if (site.isEmpty() || id.isEmpty() || "live" == site) return@decodeArray null
            val e = WatchHistory.Entry()
            e.site = site
            e.id = id
            e.title = com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "title").trim()
            e.poster = com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "poster")
            e.line = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o, "line", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "routeName"),
            )
            e.episode = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o,
                "episode",
                com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                    o, "episodeName", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "episodeTitle"),
                ),
            )
            e.index = max(0, o.optInt("index", o.optInt("episodeIndex", 0)))
            val pos = if (o.has("position")) o.optLong("position", 0L) else o.optLong("positionMs", 0L)
            val dur = if (o.has("duration")) o.optLong("duration", 0L) else o.optLong("durationMs", 0L)
            e.position = max(0L, min(Int.MAX_VALUE.toLong(), pos)).toInt()
            e.duration = max(0L, min(Int.MAX_VALUE.toLong(), dur)).toInt()
            e.updated = max(1L, o.optLong("updated", o.optLong("updatedAt", 1L)))
            e
        }

    private fun parseRemoteFavorites(
        arr: JSONArray,
        out: MutableList<Favorites.Entry>,
        addedAtMap: MutableMap<String, Long>,
    ) {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val site = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o, "site", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "siteKey"),
            ).trim()
            val id = com.poixtig.kino.core.KinoJsonCodec.optSafeString(
                o, "id", com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "vodId"),
            ).trim()
            if (site.isEmpty() || id.isEmpty()) continue
            val f = Favorites.Entry()
            f.site = site
            f.id = id
            f.title = com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "title").trim()
            f.poster = com.poixtig.kino.core.KinoJsonCodec.optSafeString(o, "poster")
            out.add(f)
            addedAtMap[f.key()] = max(1L, o.optLong("updated", o.optLong("addedAt", 1L)))
        }
    }

    private fun sameHistory(a: List<WatchHistory.Entry>, b: List<WatchHistory.Entry>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x.key() != y.key() ||
                x.position != y.position ||
                x.duration != y.duration ||
                x.updated != y.updated ||
                x.episode.toString() != y.episode.toString() ||
                x.line.toString() != y.line.toString()
            ) {
                return false
            }
        }
        return true
    }

    private fun sameFavorites(a: List<Favorites.Entry>, b: List<Favorites.Entry>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (a[i].key() != b[i].key()) return false
        }
        return true
    }

    /** Normalizes a WebDAV folder or file URL to the exact JSON sync file endpoint. */
    @JvmStatic
    fun resolveWebdavFileUrl(rawUrl: String?): String =
        KinoCloudSyncUrlAndCodecSupport.resolveWebdavFileUrl(rawUrl, DEFAULT_FILE)

    @JvmStatic
    fun isJianguoyunHost(host: String?): Boolean =
        KinoCloudSyncUrlAndCodecSupport.isJianguoyunHost(host)

    @JvmStatic
    fun isWeakEtag(etag: String?): Boolean = KinoCloudSyncUrlAndCodecSupport.isWeakEtag(etag)

    @JvmStatic
    fun extractHostKey(rawOrFileUrl: String?): String =
        KinoCloudSyncUrlAndCodecSupport.extractHostKey(rawOrFileUrl)

    @JvmStatic
    fun isHostMarkedNoConditionalWrite(rawOrFileUrl: String?): Boolean {
        val key = extractHostKey(rawOrFileUrl)
        return key.isNotEmpty() && NO_CONDITIONAL_CREATE_HOSTS.contains(key)
    }

    @JvmStatic
    fun clearNoConditionalWriteHostsForTest() {
        NO_CONDITIONAL_CREATE_HOSTS.clear()
    }

    private fun isIfNoneMatchRejectedStatus(code: Int): Boolean =
        code == 400 ||
            code == 405 ||
            code == 406 ||
            code == 417 ||
            code == 428 ||
            code == 500 ||
            code == 501

    /** Normalizes a LAN QR pairing URL or sync URL to the `/sync` JSON endpoint. */
    @JvmStatic
    fun resolveLanSyncEndpoint(rawInput: String?): String =
        KinoCloudSyncUrlAndCodecSupport.resolveLanSyncEndpoint(rawInput)

    @JvmStatic
    fun base64EncodeUtf8(value: String?): String =
        KinoCloudSyncUrlAndCodecSupport.base64EncodeUtf8(value ?: "")

    private fun basicAuthHeader(user: String?, pass: String?): String? {
        val u = user ?: ""
        val p = pass ?: ""
        if (u.isEmpty() && p.isEmpty()) return null
        return "Basic " + base64EncodeUtf8("$u:$p")
    }

    /**
     * Round-trip sections owned by other clients only to the document they came from. They never
     * enter local preferences, LAN exports or the payload for a new WebDAV file.
     */
    @JvmStatic
    fun webdavWritePayload(remote: String?, merged: String): String =
        KinoCloudSyncUrlAndCodecSupport.webdavWritePayload(remote, merged, SCHEMA)

    /** Executes a bidirectional WebDAV GET -> merge -> PUT sync cycle. */
    @JvmStatic
    @Throws(Exception::class)
    fun syncWebdav(
        rawUrl: String?,
        username: String?,
        password: String?,
        merger: MergeCallback,
    ): MergeResult {
        val fileUrl = resolveWebdavFileUrl(rawUrl)
        val hostKey = extractHostKey(fileUrl)
        val auth = basicAuthHeader(username, password)

        val maxRetries = 3
        var attempt = 0
        var retryPlainCreate = false
        var retryPlainUnmodified = false
        val rand = Random()

        while (true) {
            var remoteJson: String? = null
            var etag: String? = null
            var lastModified: String? = null
            var fileAbsent = false

            var ensuredParentsBeforeGet = false
            for (getPass in 0 until 2) {
                // Some DAV servers add a compression suffix to ETags for negotiated gzip.
                val getHeaders = syncHeaders(auth, mapOf("Accept-Encoding" to "identity"))
                val resp = KinoHttpClient.get(
                    url = toAsciiRequestUrl(fileUrl),
                    headers = getHeaders,
                    connectMs = 12_000,
                    readMs = 12_000,
                    maxBytes = MAX_SYNC_BYTES,
                    followRedirects = false,
                    includeErrorBody = false,
                    throwOnOverflow = true,
                )
                val code = resp.code
                if (code in 200..299) {
                    remoteJson = resp.bodyString()
                    val h = resp.header("ETag")
                    if (!h.isNullOrBlank()) {
                        val trimmedEtag = h.trim()
                        if (!isWeakEtag(trimmedEtag)) {
                            etag = trimmedEtag
                        }
                    }
                    val lm = resp.header("Last-Modified")
                    if (!lm.isNullOrBlank()) {
                        lastModified = lm.trim()
                    }
                    break
                } else if (code == 401 || code == 403) {
                    throw IOException("WebDAV 认证失败 (HTTP $code)，请检查账号或应用专用密码")
                } else if (code == 404) {
                    fileAbsent = true
                    break
                } else if (code == 409) {
                    if (!ensuredParentsBeforeGet) {
                        ensuredParentsBeforeGet = true
                        ensureParentCollections(rawUrl, fileUrl, auth)
                        continue
                    }
                    fileAbsent = true
                    break
                } else {
                    throw IOException("WebDAV 读取失败 (HTTP $code)")
                }
            }

            val merged = merger.merge(remoteJson)
            val writePayloadJson = webdavWritePayload(remoteJson, merged.payloadJson)
            if (!fileAbsent && isSemanticallyUnchangedWebdavPayload(remoteJson, writePayloadJson)) {
                return merged
            }
            val payloadBytes = writePayloadJson.toByteArray(StandardCharsets.UTF_8)
            if (payloadBytes.size > MAX_SYNC_BYTES) {
                throw IOException("同步数据超出 8 MB 大小限制")
            }

            val skipCreateCondition =
                retryPlainCreate || NO_CONDITIONAL_CREATE_HOSTS.contains(hostKey)
            val condIfNoneMatch = fileAbsent && !skipCreateCondition
            val condIfMatch = if (fileAbsent) null else etag
            val condIfUnmodified =
                if (!fileAbsent && condIfMatch == null && !retryPlainUnmodified) lastModified else null
            var putCode =
                putBytes(fileUrl, auth, payloadBytes, condIfMatch, condIfNoneMatch, condIfUnmodified)
            if (putCode == 404 || putCode == 409) {
                ensureParentCollections(rawUrl, fileUrl, auth)
                putCode =
                    putBytes(fileUrl, auth, payloadBytes, condIfMatch, condIfNoneMatch, condIfUnmodified)
            }

            if (condIfNoneMatch && isIfNoneMatchRejectedStatus(putCode)) {
                // Re-read before trying the server's plain-create fallback: a peer may already
                // have created the file. Existing files must still honor their strong ETag.
                retryPlainCreate = true
                continue
            }
            if (condIfUnmodified != null && isIfNoneMatchRejectedStatus(putCode)) {
                retryPlainUnmodified = true
                continue
            }

            if (putCode == 412) {
                if (attempt < maxRetries) {
                    if (condIfNoneMatch) retryPlainCreate = true
                    attempt++
                    AppLog.w(
                        "CloudSync",
                        "WebDAV 412 Precondition Failed, retrying merge ($attempt/$maxRetries)",
                        null,
                    )
                    val baseDelayMs = 120L shl min(2, attempt - 1)
                    val jitterMs = baseDelayMs + rand.nextInt(100)
                    try {
                        Thread.sleep(jitterMs)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("WebDAV 412 重试等待中断", ie)
                    }
                    continue
                }
                // An existing resource still changed after the retries. Its latest library
                // must not be replaced with an unconditional write of our stale snapshot.
            }

            if (putCode == 401 || putCode == 403) {
                throw IOException("WebDAV 写入被拒绝 (HTTP $putCode)，请检查读写权限")
            }
            if (putCode !in 200..299) {
                throw IOException(formatWebdavWriteError(putCode))
            }
            if (fileAbsent && retryPlainCreate && hostKey.isNotEmpty()) {
                synchronized(NO_CONDITIONAL_CREATE_HOSTS) {
                    if (NO_CONDITIONAL_CREATE_HOSTS.size >= MAX_NO_CONDITIONAL_HOSTS) {
                        NO_CONDITIONAL_CREATE_HOSTS.clear()
                    }
                    NO_CONDITIONAL_CREATE_HOSTS.add(hostKey)
                }
            }
            return merged
        }
    }

    @JvmStatic
    fun formatWebdavWriteError(code: Int): String =
        KinoCloudSyncUrlAndCodecSupport.formatWebdavWriteError(code)

    /**
     * Executes a bidirectional sync against another Kino device's LAN receiver (`POST
     * /configure/<token>/sync`).
     */
    @JvmStatic
    @Throws(Exception::class)
    fun syncLanPeer(peerUrlOrHost: String?, callback: LanPeerCallback): MergeResult {
        val endpoint = resolveLanSyncEndpoint(peerUrlOrHost)
        val localJson = callback.exportLocalPayload()
        val outBytes = localJson.toByteArray(StandardCharsets.UTF_8)
        if (outBytes.size > MAX_SYNC_BYTES) {
            throw IOException("本地同步数据超出 8 MB 大小限制")
        }

        val resp = KinoHttpClient.postJson(
            url = toAsciiRequestUrl(endpoint),
            jsonBody = outBytes,
            headers = syncHeaders(null),
            connectMs = 12_000,
            readMs = 12_000,
            maxBytes = MAX_SYNC_BYTES,
            followRedirects = false,
            includeErrorBody = false,
            throwOnOverflow = true,
        )
        val code = resp.code
        if (code == 410) {
            throw IOException("对方设备的局域网同步会话已过期，请重新打开二维码")
        }
        if (code !in 200..299) {
            throw IOException("局域网同步未成功 (HTTP $code)")
        }
        return callback.applyMergedPayload(resp.bodyString())
    }

    private fun isSemanticallyUnchangedWebdavPayload(
        remoteJson: String?,
        nextJson: String,
    ): Boolean {
        if (remoteJson.isNullOrBlank()) return false
        return try {
            val remoteObj = JSONObject(remoteJson)
            val nextObj = JSONObject(nextJson)
            if (remoteObj.optString("schema") != SCHEMA || remoteObj.optInt("version", 0) != VERSION) {
                return false
            }
            val keys = HashSet<String>()
            val rk = remoteObj.keys()
            while (rk.hasNext()) keys.add(rk.next())
            val nk = nextObj.keys()
            while (nk.hasNext()) keys.add(nk.next())
            keys.remove("updated")
            keys.remove("updatedAt")
            for (k in keys) {
                if (remoteObj.has(k) != nextObj.has(k)) return false
                if (!jsonValuesEqual(remoteObj.opt(k), nextObj.opt(k))) return false
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun jsonValuesEqual(a: Any?, b: Any?): Boolean {
        if (a === b) return true
        if (a == null || b == null) return false
        if (a is JSONObject && b is JSONObject) {
            if (a.length() != b.length()) return false
            val it = a.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (!b.has(k) || !jsonValuesEqual(a.opt(k), b.opt(k))) return false
            }
            return true
        }
        if (a is JSONArray && b is JSONArray) {
            if (a.length() != b.length()) return false
            for (i in 0 until a.length()) {
                if (!jsonValuesEqual(a.opt(i), b.opt(i))) return false
            }
            return true
        }
        return a.toString() == b.toString()
    }

    @Throws(IOException::class)
    private fun putBytes(
        fileUrl: String,
        auth: String?,
        payloadBytes: ByteArray,
        ifMatch: String?,
        ifNoneMatchStar: Boolean,
        ifUnmodifiedSince: String? = null,
    ): Int {
        val extra = LinkedHashMap<String, String>()
        if (ifNoneMatchStar) {
            extra["If-None-Match"] = "*"
        } else if (!ifMatch.isNullOrEmpty()) {
            extra["If-Match"] = ifMatch
        } else if (!ifUnmodifiedSince.isNullOrEmpty()) {
            extra["If-Unmodified-Since"] = ifUnmodifiedSince
        }
        val resp = KinoHttpClient.request(
            method = "PUT",
            url = toAsciiRequestUrl(fileUrl),
            bodyBytes = payloadBytes,
            contentType = "application/json; charset=utf-8",
            headers = syncHeaders(auth, extra),
            connectMs = 15_000,
            readMs = 15_000,
            maxBytes = 64 * 1024,
            followRedirects = false,
            includeErrorBody = false,
        )
        return resp.code
    }

    @JvmStatic
    fun baseCollectionDepth(rawBaseUrl: String?, fileUri: URI?): Int =
        KinoCloudSyncUrlAndCodecSupport.baseCollectionDepth(rawBaseUrl, fileUri)

    private fun extractParentSegments(fileUri: URI): List<String> =
        KinoCloudSyncUrlAndCodecSupport.extractParentSegments(fileUri)

    /**
     * Creates missing ancestor WebDAV collections below the base address sequentially via `MKCOL`
     * using the shared [KinoHttpClient] pool.
     */
    @JvmStatic
    fun ensureParentCollections(rawBaseUrl: String?, fileUrl: String, auth: String?) {
        try {
            val rawUri = URI.create(fileUrl.replace(" ", "%20"))
            val uri = URI.create(rawUri.toASCIIString())
            val parts = extractParentSegments(uri)
            if (parts.isEmpty()) return
            val skipSegments = baseCollectionDepth(rawBaseUrl, uri)
            val current = StringBuilder("/")
            val authority = uri.rawAuthority
            val scheme = uri.scheme ?: "https"
            val base = "$scheme://$authority"

            for (i in parts.indices) {
                if (Thread.currentThread().isInterrupted) return
                val part = parts[i]
                current.append(part).append('/')
                if (i < skipSegments) {
                    continue
                }
                val collUrl = base + current.toString()
                val reqBuilder =
                    Request.Builder()
                        .url(collUrl)
                        .method("MKCOL", null)
                        .header("User-Agent", "Kino-Sync/2.0")
                if (!auth.isNullOrEmpty()) {
                    reqBuilder.header("Authorization", auth)
                }
                try {
                    MKCOL_CLIENT.newCall(reqBuilder.build()).execute().use { resp ->
                        resp.body?.let { drainStreamQuietly(it.byteStream()) }
                        val code = resp.code
                        if (code == 401) {
                            AppLog.w("CloudSync", "WebDAV 认证失败 (HTTP 401) for $collUrl", null)
                            return
                        }
                    }
                } catch (e: Exception) {
                    AppLog.w("CloudSync", "MKCOL 请求失败 for $collUrl", e)
                }
            }
        } catch (e: Exception) {
            AppLog.w("CloudSync", "递归创建 WebDAV 父目录失败: $fileUrl", e)
        }
    }

    private fun drainStreamQuietly(inStream: InputStream?) {
        if (inStream == null) return
        try {
            inStream.use { src ->
                val buf = ByteArray(1024)
                while (src.read(buf) != -1) {
                    // Drain remaining response bytes so pooled connections stay reusable.
                }
            }
        } catch (e: IOException) {
            AppLog.w("CloudSync", "Draining HTTP response stream ended early", e)
        }
    }

    @JvmStatic
    fun toAsciiRequestUrl(targetUrl: String?): String =
        KinoCloudSyncUrlAndCodecSupport.toAsciiRequestUrl(targetUrl)

    private fun syncHeaders(
        auth: String?,
        extra: Map<String, String>? = null,
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        map["User-Agent"] = "Kino-Sync/2.0"
        map["Accept"] = "application/json"
        if (!auth.isNullOrEmpty()) {
            map["Authorization"] = auth
        }
        if (extra != null) {
            map.putAll(extra)
        }
        return map
    }
}
