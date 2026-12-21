// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoStorageRuntime
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Device-local bookmarks. Resolve fresh media URLs; never persist signed playback URLs. */
object WatchHistory {
    const val LIMIT: Int = 60
    const val CORRUPTED_PREF: String = "watch_history_corrupted"

    @JvmField
    @Volatile
    var historyCorrupted: Boolean = false

    @JvmField
    val PERSISTENCE_LOCK: Any = Any()

    private val RESTORE_EPOCH = AtomicLong(0L)

    @Volatile
    private var storageThread: Thread? = null

    @JvmField
    val STORAGE_EXECUTOR: ExecutorService =
        KinoStorageRuntime.createSerialExecutor("watch-history")

    @JvmStatic
    fun restoreEpoch(): Long = RESTORE_EPOCH.get()

    @JvmStatic
    fun bumpRestoreEpoch(): Long = RESTORE_EPOCH.incrementAndGet()

    fun interface CorruptionRecorder {
        fun recordCorruption(key: String, rawCorrupted: String)
    }

    fun interface Store {
        fun writeHistoryState(historyJson: String, corrupted: Boolean)
    }

    interface Persistence {
        fun readRaw(): String?
        fun readCorruptedPref(): Boolean
        fun writeState(historyJson: String, corrupted: Boolean)
    }

    fun interface RestoreCallback {
        fun onResult(restored: Boolean)
    }

    /**
     * Scoped cross-source history migration ticket: binds an old bookmark key strictly to the
     * target `(siteKey, videoId)` so old history can ONLY be removed after that exact target
     * starts playing and persists its new progress.
     */
    class PendingMigration(oldKey: String?, targetSiteKey: String?, targetVideoId: String?) {
        @JvmField val oldKey: String = oldKey ?: ""
        @JvmField val targetSiteKey: String = targetSiteKey ?: ""
        @JvmField val targetVideoId: String = targetVideoId ?: ""

        private var playbackObserved = false
        private var initialObservedPosMs = -1
        private var initialObservedAtMs = -1L
        private var lastValidPosMs = -1
        private var lastValidAtMs = -1L
        private var lastObservedPosMs = -1
        private var pendingSeekTargetMs = -1
        private var preSeekPosMs = -1
        private var settledSeekTargetMs = -1
        private var settledPreSeekPosMs = -1
        private var observedPlayerSeekGen = 0L
        private var seekSettled = false
        private var baselineCameFromSeek = false
        private var pausedSinceLastSample = false
        private var consecutiveValidAdvances = 0
        private var progressConfirmed = false

        fun valid(): Boolean =
            oldKey.isNotEmpty() && targetSiteKey.isNotEmpty() && targetVideoId.isNotEmpty()

        fun targetKey(): String = "$targetSiteKey\n$targetVideoId"

        fun matchesTarget(siteKey: String?, videoId: String?): Boolean =
            valid() &&
                targetSiteKey == siteKey &&
                targetVideoId == videoId &&
                oldKey != targetKey()

        fun matchesSavedBookmark(savedBookmark: Entry?): Boolean =
            savedBookmark != null && matchesTarget(savedBookmark.site, savedBookmark.id)

        fun isProgressConfirmed(): Boolean = progressConfirmed

        @JvmOverloads
        fun resetProgressBaselineForSeek(targetPosMs: Int, currentPosMs: Int = -1) {
            if (progressConfirmed) return
            val effectivePreSeek = if (currentPosMs >= 0) currentPosMs else lastObservedPosMs
            playbackObserved = false
            initialObservedPosMs = -1
            initialObservedAtMs = -1L
            lastValidPosMs = -1
            lastValidAtMs = -1L
            pendingSeekTargetMs = max(0, targetPosMs)
            preSeekPosMs = effectivePreSeek
            settledSeekTargetMs = -1
            settledPreSeekPosMs = -1
            seekSettled = false
            baselineCameFromSeek = false
            pausedSinceLastSample = false
            consecutiveValidAdvances = 0
        }

        fun syncPlayerSeekGeneration(playerSeekGen: Long, targetPosMs: Int, prePosMs: Int) {
            if (progressConfirmed || playerSeekGen <= observedPlayerSeekGen) return
            observedPlayerSeekGen = playerSeekGen
            val clampedTarget = max(0, targetPosMs)
            if (playbackObserved || pendingSeekTargetMs < 0 || pendingSeekTargetMs != clampedTarget) {
                resetProgressBaselineForSeek(clampedTarget, prePosMs)
            }
        }

        fun observePlaybackProgress(
            foreground: Boolean,
            playIntended: Boolean,
            playerIsPlaying: Boolean,
            rawPosMs: Int,
            seekTargetMs: Int
        ): Boolean = observePlaybackProgress(
            foreground,
            playIntended,
            playerIsPlaying,
            rawPosMs,
            seekTargetMs,
            false,
            false,
            1.0f,
            -1L
        )

        fun observePlaybackProgress(
            foreground: Boolean,
            playIntended: Boolean,
            playerIsPlaying: Boolean,
            rawPosMs: Int,
            seekTargetMs: Int,
            seekConfirmationAvailable: Boolean,
            seekInFlight: Boolean,
            nowMs: Long
        ): Boolean = observePlaybackProgress(
            foreground,
            playIntended,
            playerIsPlaying,
            rawPosMs,
            seekTargetMs,
            seekConfirmationAvailable,
            seekInFlight,
            1.0f,
            nowMs
        )

        fun observePlaybackProgress(
            foreground: Boolean,
            playIntended: Boolean,
            playerIsPlaying: Boolean,
            rawPosMs: Int,
            seekTargetMs: Int,
            seekConfirmationAvailable: Boolean,
            seekInFlight: Boolean,
            playbackRate: Float,
            nowMs: Long
        ): Boolean {
            if (progressConfirmed) return true
            if (!foreground || !playIntended || !playerIsPlaying || rawPosMs < 0) {
                consecutiveValidAdvances = 0
                pausedSinceLastSample = true
                return false
            }
            val effectiveRate =
                if (playbackRate.isNaN() || playbackRate.isInfinite()) 1.0f
                else playbackRate.coerceIn(0.25f, 4.0f)

            if (seekConfirmationAvailable && seekInFlight) {
                return false
            }

            val activeSeekTarget =
                if (pendingSeekTargetMs >= 0) pendingSeekTargetMs
                else if (!seekSettled && !playbackObserved && seekTargetMs > 0) seekTargetMs
                else -1
            if (activeSeekTarget >= 0) {
                if (preSeekPosMs >= 0 && activeSeekTarget > preSeekPosMs) {
                    val jump = activeSeekTarget - preSeekPosMs
                    val tol = min(SEEK_LANDING_TOLERANCE_MS, jump / 3)
                    val landingFloor = max(preSeekPosMs + 1, activeSeekTarget - tol)
                    if (rawPosMs < landingFloor) return false
                } else if (preSeekPosMs >= 0 && activeSeekTarget < preSeekPosMs) {
                    val jump = preSeekPosMs - activeSeekTarget
                    val tol = min(SEEK_LANDING_TOLERANCE_MS, jump / 3)
                    val landingCeiling = min(preSeekPosMs - 1, activeSeekTarget + tol)
                    if (rawPosMs > landingCeiling) return false
                } else if (activeSeekTarget > 0) {
                    val landingFloor = max(1, activeSeekTarget - SEEK_LANDING_TOLERANCE_MS)
                    if (rawPosMs < landingFloor) return false
                }
                settledSeekTargetMs = activeSeekTarget
                settledPreSeekPosMs = preSeekPosMs
                pendingSeekTargetMs = -1
                preSeekPosMs = -1
                seekSettled = true
                baselineCameFromSeek = true
                playbackObserved = true
                pausedSinceLastSample = false
                initialObservedPosMs = rawPosMs
                initialObservedAtMs = nowMs
                lastValidPosMs = rawPosMs
                lastValidAtMs = nowMs
                lastObservedPosMs = rawPosMs
                consecutiveValidAdvances = 0
                return false
            }

            if (!playbackObserved) {
                playbackObserved = true
                baselineCameFromSeek = false
                pausedSinceLastSample = false
                initialObservedPosMs = rawPosMs
                initialObservedAtMs = nowMs
                lastValidPosMs = rawPosMs
                lastValidAtMs = nowMs
                lastObservedPosMs = rawPosMs
                consecutiveValidAdvances = 0
                return false
            }

            if (rawPosMs < lastValidPosMs) {
                consecutiveValidAdvances = 0
                return false
            }

            if (rawPosMs == lastValidPosMs) {
                if (nowMs >= 0L && lastValidAtMs >= 0L) {
                    if (pausedSinceLastSample || nowMs - lastValidAtMs >= 500L) {
                        lastValidAtMs = nowMs
                        if (lastValidPosMs == initialObservedPosMs) {
                            initialObservedAtMs = nowMs
                        }
                    }
                }
                pausedSinceLastSample = false
                return false
            }

            if (baselineCameFromSeek &&
                settledPreSeekPosMs >= 0 &&
                settledSeekTargetMs >= 0 &&
                settledPreSeekPosMs > settledSeekTargetMs &&
                consecutiveValidAdvances == 0
            ) {
                val jump = settledPreSeekPosMs - settledSeekTargetMs
                val staleMargin = min(STALE_PRE_SEEK_WINDOW_MS, max(150, jump / 3))
                if (rawPosMs >= settledPreSeekPosMs - staleMargin &&
                    rawPosMs <= settledPreSeekPosMs + staleMargin
                ) {
                    return false
                }
            }

            val stepDeltaMs = rawPosMs - lastValidPosMs
            val totalDeltaMs = rawPosMs - initialObservedPosMs
            var wallClockAllowsConfirm = true
            if (nowMs >= 0L && lastValidAtMs >= 0L && initialObservedAtMs >= 0L) {
                val stepWallMs = max(0L, nowMs - lastValidAtMs)
                val totalWallMs = max(0L, nowMs - initialObservedAtMs)
                val maxStepMediaMs =
                    (stepWallMs * effectiveRate.toDouble() * 1.2).roundToLong() + CLOCK_JITTER_ALLOWANCE_MS
                val maxTotalMediaMs =
                    (totalWallMs * effectiveRate.toDouble() * 1.2).roundToLong() + CLOCK_JITTER_ALLOWANCE_MS
                if (stepDeltaMs > maxStepMediaMs || totalDeltaMs > maxTotalMediaMs) {
                    consecutiveValidAdvances = 0
                    return false
                }
                val minWallForProgressMs =
                    max(100L, ((MIN_PROGRESS_ADVANCE_MS / effectiveRate.toDouble()) * 0.6).roundToLong())
                if (totalWallMs < minWallForProgressMs) {
                    wallClockAllowsConfirm = false
                }
            }

            pausedSinceLastSample = false
            lastValidPosMs = rawPosMs
            lastValidAtMs = nowMs
            lastObservedPosMs = rawPosMs
            consecutiveValidAdvances++

            val requiredAdvances =
                if (baselineCameFromSeek) POST_SEEK_CONSECUTIVE_ADVANCES_REQUIRED else 1
            if (rawPosMs > 0 &&
                totalDeltaMs >= MIN_PROGRESS_ADVANCE_MS &&
                consecutiveValidAdvances >= requiredAdvances &&
                wallClockAllowsConfirm
            ) {
                progressConfirmed = true
            }
            return progressConfirmed
        }

        fun markCompletedInForeground(foreground: Boolean, playIntended: Boolean) {
            if (foreground && playIntended) {
                progressConfirmed = true
            }
        }

        companion object {
            const val MIN_PROGRESS_ADVANCE_MS: Int = 250
            const val SEEK_LANDING_TOLERANCE_MS: Int = 2000
            const val POST_SEEK_CONSECUTIVE_ADVANCES_REQUIRED: Int = 2
            const val CLOCK_JITTER_ALLOWANCE_MS: Int = 250
            const val STALE_PRE_SEEK_WINDOW_MS: Int = 400
        }
    }

    class Entry {
        @JvmField var site: String? = null
        @JvmField var id: String? = null
        @JvmField var title: String? = null
        @JvmField var poster: String? = null
        @JvmField var line: String? = null
        @JvmField var episode: String? = null
        @JvmField var shareUrl: String? = ""
        @JvmField var index: Int = 0
        @JvmField var position: Int = 0
        @JvmField var duration: Int = 0
        @JvmField var updated: Long = 0L

        fun key(): String = "${site ?: ""}\n${id ?: ""}"

        fun complete(): Boolean =
            duration > 0 && position >= duration - min(5000, duration / 20)

        fun resume(): Int = if (complete()) 0 else max(0, position)

        @Throws(JSONException::class)
        fun json(): JSONObject {
            val obj = JSONObject()
                .put("site", site)
                .put("id", id)
                .put("title", title)
                .put("poster", poster)
                .put("line", line)
                .put("episode", episode)
                .put("index", index)
                .put("position", position)
                .put("duration", duration)
                .put("updated", updated)
            val share = shareUrl
            if (!share.isNullOrEmpty()) {
                obj.put("shareUrl", share)
            }
            return obj
        }
    }

    @JvmStatic
    fun isValidEntry(entry: Entry?): Boolean =
        entry != null &&
            !entry.site.isNullOrBlank() &&
            !entry.id.isNullOrBlank()

    @JvmStatic
    fun cloneEntry(src: Entry?): Entry? {
        if (src == null) return null
        return Entry().apply {
            site = src.site
            id = src.id
            title = src.title
            poster = src.poster
            line = src.line
            episode = src.episode
            shareUrl = src.shareUrl
            index = src.index
            position = src.position
            duration = src.duration
            updated = src.updated
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun <T> callOnStorageExecutor(task: Callable<T>): T {
        if (KinoStorageRuntime.isOnLane("watch-history") || Thread.currentThread() === storageThread) {
            return task.call()
        }
        return try {
            STORAGE_EXECUTOR.submit(task).get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is Exception) throw cause
            if (cause is Error) throw cause
            throw RuntimeException(cause)
        }
    }

    private inline fun mutateOnStorage(
        persistence: Persistence?,
        submittedEpoch: Long,
        transform: (String?) -> String?
    ): String? {
        if (persistence == null) return null
        if (submittedEpoch != RESTORE_EPOCH.get()) return null
        val corruptedPref = persistence.readCorruptedPref()
        val current = persistence.readRaw()
        if (submittedEpoch != RESTORE_EPOCH.get()) return null
        if (corruptedPref || historyCorrupted || isMalformed(current)) {
            synchronized(PERSISTENCE_LOCK) {
                if (submittedEpoch != RESTORE_EPOCH.get()) return null
                historyCorrupted = true
            }
            return current
        }
        val updated = transform(current)
        synchronized(PERSISTENCE_LOCK) {
            if (submittedEpoch != RESTORE_EPOCH.get()) return null
            if (updated != null && updated != current) {
                persistence.writeState(updated, historyCorrupted)
            }
            return updated
        }
    }

    @JvmStatic
    fun enqueueUpsert(persistence: Persistence?, entry: Entry?): Future<String?> {
        val snapshot = cloneEntry(entry)
        val submittedEpoch = RESTORE_EPOCH.get()
        return STORAGE_EXECUTOR.submit(Callable {
            if (snapshot == null) return@Callable null
            mutateOnStorage(persistence, submittedEpoch) { current -> upsert(current, snapshot) }
        })
    }

    /**
     * Atomically upserts `entry` and removes `oldKey` on the single storage executor
     * ONLY IF the new entry was saved cleanly and is distinct from `oldKey`.
     */
    @JvmStatic
    fun enqueueUpsertAndMigrate(
        persistence: Persistence?,
        entry: Entry?,
        oldKey: String?
    ): Future<String?> {
        val snapshot = cloneEntry(entry)
        val submittedEpoch = RESTORE_EPOCH.get()
        return STORAGE_EXECUTOR.submit(Callable {
            if (snapshot == null) return@Callable null
            mutateOnStorage(persistence, submittedEpoch) { current ->
                upsertAndMigrate(current, snapshot, oldKey)
            }
        })
    }

    @JvmStatic
    fun enqueueRemove(
        persistence: Persistence?,
        key: String?,
        onComplete: Runnable?
    ): Future<String?> {
        val submittedEpoch = RESTORE_EPOCH.get()
        return STORAGE_EXECUTOR.submit(Callable {
            try {
                if (key.isNullOrEmpty()) return@Callable null
                mutateOnStorage(persistence, submittedEpoch) { current -> remove(current, key) }
            } finally {
                onComplete?.run()
            }
        })
    }

    @JvmStatic
    fun enqueueClear(persistence: Persistence?, onComplete: Runnable?): Future<String?> {
        val submittedEpoch = RESTORE_EPOCH.get()
        return STORAGE_EXECUTOR.submit(Callable {
            try {
                if (persistence == null) return@Callable clear(null)
                synchronized(PERSISTENCE_LOCK) {
                    if (submittedEpoch != RESTORE_EPOCH.get()) return@Callable null
                    clear(Store { historyJson, corrupted -> persistence.writeState(historyJson, corrupted) })
                }
            } finally {
                onComplete?.run()
            }
        })
    }

    @JvmStatic
    fun validateBackupJson(rawCandidate: Any?): String? {
        if (rawCandidate == null) return null
        val text = (rawCandidate as? String)?.trim() ?: rawCandidate.toString().trim()
        if (text == "null") return null
        if (text.isEmpty()) return "[]"
        if (!text.startsWith("[") || !text.endsWith("]")) return null
        return if (isMalformed(text)) null else text
    }

    @JvmStatic
    fun enqueueBackupRestore(
        persistence: Persistence?,
        rawCandidate: Any?,
        callback: RestoreCallback?
    ): Future<Boolean> = STORAGE_EXECUTOR.submit(Callable {
        val validated = validateBackupJson(rawCandidate)
        var ok = false
        if (validated != null) {
            synchronized(PERSISTENCE_LOCK) {
                bumpRestoreEpoch()
                val store = persistence?.let { p ->
                    Store { historyJson, corrupted -> p.writeState(historyJson, corrupted) }
                }
                val written = overwrite(validated, store)
                ok = written != null
            }
        } else {
            AppLog.w("WatchHistory", "Rejected malformed watch_history during backup restore", null)
        }
        callback?.onResult(ok)
        ok
    })

    @JvmStatic
    fun isCorrupted(): Boolean = historyCorrupted

    @JvmStatic
    fun setCorrupted(corrupted: Boolean) {
        historyCorrupted = corrupted
    }

    @JvmStatic
    @JvmOverloads
    fun clear(store: Store? = null): String {
        historyCorrupted = false
        store?.writeHistoryState("[]", false)
        return "[]"
    }

    @JvmStatic
    fun overwrite(validJson: String?, store: Store?): String? {
        val normalized = if (validJson.isNullOrBlank()) "[]" else validJson.trim()
        if (isMalformed(normalized)) {
            AppLog.w("WatchHistory", "Rejected malformed full history overwrite", null)
            return null
        }
        historyCorrupted = false
        store?.writeHistoryState(normalized, false)
        return normalized
    }

    @JvmStatic
    fun isMalformed(text: String?): Boolean {
        if (text == null) return false
        val t = text.trim()
        if (t.isEmpty() || t == "[]") return false
        return try {
            val arr = JSONArray(t)
            for (i in 0 until arr.length()) {
                if (arr.get(i) !is JSONObject) return true
            }
            false
        } catch (_: Exception) {
            true
        }
    }

    @JvmStatic
    @JvmOverloads
    fun read(text: String?, recorder: CorruptionRecorder? = null): MutableList<Entry> {
        val out = ArrayList<Entry>()
        val keys = HashSet<String>()
        if (text == null) return out
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed == "[]") return out
        try {
            val a = JSONArray(trimmed)
            var i = 0
            while (i < a.length() && out.size < LIMIT) {
                val o = a.optJSONObject(i)
                i++
                if (o == null) continue
                val e = Entry().apply {
                    site = Cms.optSafeString(o, "site")
                    id = Cms.optSafeString(o, "id")
                    title = Cms.optSafeString(o, "title")
                    poster = Cms.optSafeString(o, "poster")
                    line = Cms.optSafeString(o, "line")
                    episode = Cms.optSafeString(o, "episode")
                    shareUrl = Cms.optSafeString(o, "shareUrl")
                    index = max(0, o.optInt("index"))
                    position = max(0, o.optInt("position"))
                    duration = max(0, o.optInt("duration"))
                    updated = o.optLong("updated")
                }
                if (!e.site.isNullOrEmpty() && !e.id.isNullOrEmpty() && keys.add(e.key())) {
                    out.add(e)
                }
            }
        } catch (e: Exception) {
            val wasCorrupted = historyCorrupted
            historyCorrupted = true
            if (!wasCorrupted && recorder != null) {
                val ts = System.currentTimeMillis()
                recorder.recordCorruption("watch_history_corrupt_$ts", text)
            }
            AppLog.w("WatchHistory", "History JSON corrupted, parse failed", e)
        }
        return out
    }

    @JvmStatic
    fun upsert(text: String?, entry: Entry): String? {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true
            AppLog.w("WatchHistory", "Skipping upsert because watch history is corrupted", null)
            return text
        }
        val entries = read(text)
        val targetKey = entry.key()
        val it = entries.iterator()
        while (it.hasNext()) {
            if (it.next().key() == targetKey) it.remove()
        }
        entries.add(0, entry)
        val a = JSONArray()
        for (i in 0 until min(LIMIT, entries.size)) {
            try {
                a.put(entries[i].json())
            } catch (_: Exception) {
            }
        }
        return a.toString()
    }

    @JvmStatic
    fun upsertAndMigrate(text: String?, newEntry: Entry?, oldKey: String?): String? {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true
            AppLog.w(
                "WatchHistory",
                "Skipping upsertAndMigrate because watch history is corrupted",
                null
            )
            return text
        }
        if (newEntry == null || !isValidEntry(newEntry)) {
            return text
        }
        val newJson = try {
            newEntry.json()
        } catch (_: Exception) {
            return text
        }
        val newKey = newEntry.key()
        val removeKey = oldKey ?: ""
        val entries = read(text)
        val it = entries.iterator()
        while (it.hasNext()) {
            val existingKey = it.next().key()
            if (newKey == existingKey || (removeKey.isNotEmpty() && removeKey == existingKey)) {
                it.remove()
            }
        }
        entries.add(0, newEntry)
        val a = JSONArray()
        a.put(newJson)
        for (i in 1 until min(LIMIT, entries.size)) {
            try {
                a.put(entries[i].json())
            } catch (_: Exception) {
            }
        }
        return a.toString()
    }

    @JvmStatic
    fun remove(text: String?, key: String?): String? {
        if (historyCorrupted || isMalformed(text)) {
            historyCorrupted = true
            return text
        }
        val a = JSONArray()
        for (e in read(text)) {
            if (e.key() != key) {
                try {
                    a.put(e.json())
                } catch (_: Exception) {
                }
            }
        }
        return a.toString()
    }
}
