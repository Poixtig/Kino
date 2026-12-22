// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.util.SparseBooleanArray
import com.poixtig.kino.core.KinoArtworkRuntime
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URL
import java.util.Collections
import kotlin.math.abs

/**
 * Session-persistent seek frame preview engine:
 * - Reuses a single [MediaMetadataRetriever] + [TvPreviewRangeFile] across the entire playback
 *   session so container indexes (`moov`/`Cues`) are parsed once instead of cold-booting per tap.
 * - 32-slot RGB_565 LRU cache (~2 MiB max) with smart exponential backoff (no 15s lockout).
 * - Progressive adjacent-bucket warm-up for local/storyboard sources.
 * - Drives [TvSeekPreviewAnchor] directly with zero legacy duplicate views.
 */
internal class TvSeekFramePreview private constructor(
    host: MainActivity,
    private val address: String,
    private val network: Boolean,
    private val storyboard: TvSeekStoryboard?,
    private val hls: TvHlsFramePreview?,
    private val playbackHeaders: Map<String, String>,
    private val anchor: TvSeekPreviewAnchor,
) {
    private val app: Context = host.applicationContext
    private val hostRef = WeakReference(host)
    private val ui = Handler(Looper.getMainLooper())
    private val perf: TvSeekPerf =
        TvSeekPerf(
            when {
                storyboard != null -> "vtt"
                hls != null -> "hls"
                network -> "mp4"
                else -> "local"
            },
        )
    private val commit = TvSeekCommitWindow()
    private val expireCommit = Runnable { endCommit() }
    private val width: Int = PlayerChrome.vp(host, 240f)
    private val height: Int = PlayerChrome.vp(host, 135f)
    private val cache = LruCache<Int, Bitmap>(32)
    private val dispatch = Runnable { startLatest() }
    private val missing = SparseBooleanArray()

    // Session-persistent decoder & Range reader (guarded by retrieverLock on worker thread)
    private val retrieverLock = Any()
    private var persistentRetriever: MediaMetadataRetriever? = null
    private var persistentRemote: MediaDataSource? = null
    private var persistentBudget: TvPreviewRangeFile.Budget? = null
    @Volatile private var useDirectRetrieverFallback: Boolean = false

    private var readingKey = -1
    private var readingGesture = 0
    private var readingIndex = false
    @Volatile private var transientFailure = false
    private var consecutiveFailures = 0
    private var closed = false
    private var busy = false
    private var wanted = -1
    private var shown = -1
    private var lastReady = -1
    private var target = 0
    private var duration = 0
    private var nextRead = 0L
    private var retryAfter = 0L
    private var readMs: Long =
        when {
            hls != null -> 1400L
            network -> 280L
            else -> 80L
        }
    private var remoteGesture: SeekGesture? = null
    @Volatile private var gesture = 0
    private var budget: TvPreviewRangeFile.Budget? = null

    init {
        perf.report(TvSeekPerf.Event.CREATED, "eligible", 0, 0, 0L, width, height)
    }

    fun request(positionMs: Int, durationMs: Int) {
        endCommit()
        remoteGesture = null
        update(positionMs, durationMs)
    }

    fun requestRemote(remote: SeekGesture) {
        endCommit()
        remoteGesture = remote
        update(remote.target, remote.duration)
    }

    fun settle(positionMs: Int, durationMs: Int) {
        if (closed || durationMs <= 0) {
            cancel()
            return
        }
        val now = SystemClock.uptimeMillis()
        remoteGesture = null
        duration = durationMs
        val point = maxOf(0, minOf(positionMs, durationMs - 1))
        val sameRead = busy && readingGesture == gesture
        commit.open(
            now,
            sameRead && readingIndex,
            sameRead && !readingIndex && readingKey == keyAt(point),
        )
        // Reset failure backoff on settle so the final landed timestamp gets a fresh attempt
        consecutiveFailures = 0
        retryAfter = 0L
        nextRead = now
        ui.removeCallbacks(dispatch)
        anchor.update(positionMs, durationMs)
        perf.report(TvSeekPerf.Event.COMMIT, "remote_release", point, durationMs, 0L, 0, 0)
        ui.postAtTime(expireCommit, commit.expiresAt())
        update(point, durationMs)
    }

    fun holdingCommit(): Boolean = commit.active()

    fun endCommit() {
        if (!commit.active()) return
        val host = hostRef.get()
        if (host == null || !host.seekGesture.active) {
            anchor.end()
        }
        cancel()
    }

    private fun isPlayerBuffering(): Boolean {
        val host = hostRef.get() ?: return false
        if (host.playbackOutputState != null && host.playbackOutputState!!.isBuffering()) {
            return true
        }
        return host.player != null && host.player!!.isBuffering()
    }

    private fun keyAt(time: Int): Int {
        return KinoSeekFramePreviewPolicySupport.computeKeyAt(
            storyboard,
            if (useDirectRetrieverFallback) null else hls,
            network,
            time,
            duration,
        )
    }

    private fun sampleTime(key: Int): Int {
        return if (storyboard == null) key else storyboard.cue(key).start
    }

    private fun near(key: Int, now: Long): Boolean {
        if (key < 0) return false
        val rg = remoteGesture
        if (rg != null && rg.nearFrame(sampleTime(key), now)) return true
        return abs(sampleTime(key).toLong() - target) <= 20_000L
    }

    private fun ensureSessionBudget(): TvPreviewRangeFile.Budget {
        val existing = budget
        if (existing != null && existing.active()) return existing
        val created = TvPreviewRangeFile.Budget(hls?.userAgent, hls != null, playbackHeaders)
        // Preserve shared range pages across seeks so container header/Cues stay warm in RAM
        existing?.sharedPages?.let { created.sharedPages = it }
        budget = created
        return created
    }

    private fun update(positionMs: Int, durationMs: Int) {
        if (closed || durationMs <= 0) return
        if (commit.expired(SystemClock.uptimeMillis())) {
            endCommit()
            return
        }
        duration = durationMs
        target = maxOf(0, minOf(positionMs, durationMs - 1))
        val prevWanted = wanted
        wanted = keyAt(target)
        if (wanted != prevWanted && consecutiveFailures < 3) {
            // Allow immediate retry when user moves to a different keyframe bucket
            retryAfter = minOf(retryAfter, SystemClock.uptimeMillis() + 300L)
        }
        if (budget == null) {
            ensureSessionBudget()
            perf.report(
                TvSeekPerf.Event.REQUEST,
                if (remoteGesture == null) "touch" else "remote",
                target,
                duration,
                0L,
                0,
                0,
            )
        }
        if (wanted < 0) {
            if (hls != null && hls.ready()) {
                val mismatch = !hls.matchesDuration(duration)
                perf.report(
                    TvSeekPerf.Event.FAILURE,
                    if (mismatch) "duration_mismatch" else "segment_gap",
                    target,
                    if (mismatch) hls.durationMs() else duration,
                    0L,
                    0,
                    0,
                )
            } else if (storyboard != null) {
                perf.report(TvSeekPerf.Event.FAILURE, "cue_gap", target, duration, 0L, 0, 0)
            }
            return
        }
        val hit = cache.get(wanted)
        if (hit != null && !hit.isRecycled) {
            show(wanted, hit)
            val rg = remoteGesture
            if (rg == null || !rg.accelerated(SystemClock.uptimeMillis())) return
        } else {
            val now = SystemClock.uptimeMillis()
            var closest = if (near(shown, now)) shown else -1
            if (near(lastReady, now) &&
                (closest < 0 ||
                    abs(sampleTime(lastReady).toLong() - target) <
                    abs(sampleTime(closest).toLong() - target))
            ) {
                closest = lastReady
            }
            val nearby = if (closest < 0) null else cache.get(closest)
            if (nearby != null && !nearby.isRecycled) {
                show(closest, nearby)
            } else if (shown < 0) {
                anchor.setFrameLoading(true)
            }
        }
        if (!busy && !missing.get(wanted) && SystemClock.uptimeMillis() >= retryAfter) {
            ui.removeCallbacks(dispatch)
            val time = SystemClock.uptimeMillis()
            if (nextRead == 0L) nextRead = time + (if (network) 90L else 16L)
            ui.postAtTime(dispatch, maxOf(time, nextRead))
        }
    }

    private fun startLatest() {
        val currentBudget = ensureSessionBudget()
        if (closed || busy || wanted < 0 || SystemClock.uptimeMillis() < retryAfter) {
            return
        }
        if (!currentBudget.active()) {
            perf.report(
                TvSeekPerf.Event.FAILURE,
                if (currentBudget.cancelled()) "cancelled" else "byte_budget",
                target,
                duration,
                0L,
                0,
                0,
            )
            return
        }
        val token = gesture
        val now = SystemClock.uptimeMillis()
        val rg = remoteGesture
        val requested =
            if (rg == null) target
            else rg.frameReadPosition(now, readMs + (if (hls != null) 60L else 0L))
        val predicted = keyAt(minOf(requested, duration - 1))
        val key = if (predicted < 0) wanted else predicted
        val cached = cache.get(key)
        if ((cached != null && !cached.isRecycled) || missing.get(key)) return
        val index = (storyboard != null && !storyboard.ready()) ||
            (hls != null && !hls.ready() && !useDirectRetrieverFallback)
        if (network && storyboard == null && !index && !commit.active() && isPlayerBuffering()) {
            ui.removeCallbacks(dispatch)
            ui.postDelayed(dispatch, 160L)
            return
        }
        if (!commit.reserve(index, now)) return
        readingKey = key
        readingGesture = gesture
        readingIndex = index
        transientFailure = false
        busy = true
        if (index) {
            KinoArtworkRuntime.launchSeekPreview {
                var parsed: List<TvSeekStoryboard.Cue>? = null
                try {
                    if (token == gesture) {
                        if (hls != null) hls.prepare(currentBudget)
                        else parsed = storyboard?.load(currentBudget)
                    }
                } catch (unavailable: Exception) {
                    if (token == gesture) {
                        transientFailure = TvSeekPerf.isTransient(unavailable)
                    }
                    perf.report(
                        TvSeekPerf.Event.FAILURE,
                        TvSeekPerf.failure(unavailable),
                        key,
                        0,
                        now,
                        0,
                        0,
                    )
                }
                val cues = parsed
                ui.post {
                    busy = false
                    if (closed || wanted < 0) return@post
                    if (token == gesture) {
                        if (cues == null && !(hls != null && hls.ready())) {
                            if (hls != null && !useDirectRetrieverFallback) {
                                // Encrypted or non-standard HLS playlist: fall back to native MediaMetadataRetriever HTTP/HLS
                                useDirectRetrieverFallback = true
                                consecutiveFailures = 0
                                retryAfter = 0L
                                wanted = -1
                                update(target, duration)
                                return@post
                            }
                            consecutiveFailures++
                            retryAfter = SystemClock.uptimeMillis() + backoffDelayMs()
                            return@post
                        }
                        consecutiveFailures = 0
                        if (cues != null) storyboard?.install(cues)
                        perf.report(
                            TvSeekPerf.Event.INDEX,
                            "ready",
                            hls?.durationMs() ?: 0,
                            duration,
                            now,
                            0,
                            0,
                        )
                        wanted = -1
                    }
                    update(target, duration)
                }
            }
            return
        }
        val started = now
        nextRead = now + (if (network && storyboard == null) 260L else 80L)
        KinoArtworkRuntime.launchSeekPreview {
            val frame = if (token == gesture) extract(key, currentBudget) else null
            ui.post {
                busy = false
                if (!closed && token == gesture) {
                    if (frame != null && !frame.isRecycled) {
                        consecutiveFailures = 0
                        cache.put(key, frame)
                        lastReady = key
                        perf.report(
                            TvSeekPerf.Event.DECODED,
                            "ready",
                            sampleTime(key),
                            target,
                            started,
                            frame.width,
                            frame.height,
                        )
                        readMs = minOf(2000L, maxOf(40L, SystemClock.uptimeMillis() - started))
                        show(key, frame)
                        // Progressive warm-up of adjacent bucket for local/storyboard sources
                        if (!network || storyboard != null) {
                            warmAdjacentBucket(key)
                        }
                    } else if (network) {
                        consecutiveFailures++
                        retryAfter =
                            if (transientFailure && commit.active() && key != wanted) 0L
                            else SystemClock.uptimeMillis() + backoffDelayMs()
                    } else {
                        missing.put(key, true)
                    }
                }
                if (!closed && wanted >= 0 && wanted != key && cache.get(wanted) == null) {
                    update(target, duration)
                }
            }
        }
    }

    private fun backoffDelayMs(): Long =
        when (consecutiveFailures) {
            1 -> 1200L
            2 -> 2500L
            else -> 5000L
        }

    private fun warmAdjacentBucket(centerKey: Int) {
        if (closed || busy || duration <= 0) return
        val nextPos = minOf(duration - 1, sampleTime(centerKey) + 30_000)
        val nextKey = keyAt(nextPos)
        if (nextKey < 0 || nextKey == centerKey || cache.get(nextKey) != null || missing.get(nextKey)) {
            return
        }
        val b = ensureSessionBudget()
        if (!b.active()) return
        KinoArtworkRuntime.launchSeekPreview {
            if (closed) return@launchSeekPreview
            val frame = extract(nextKey, b)
            if (frame != null && !frame.isRecycled) {
                ui.post {
                    if (!closed) cache.put(nextKey, frame)
                }
            }
        }
    }

    private fun safeNetworkHeaders(): HashMap<String, String> {
        val map = HashMap<String, String>()
        for ((name, value) in playbackHeaders) {
            if (name.equals("User-Agent", ignoreCase = true) ||
                name.equals("Referer", ignoreCase = true) ||
                name.equals("Origin", ignoreCase = true) ||
                name.equals("Authorization", ignoreCase = true) ||
                name.equals("Cookie", ignoreCase = true) ||
                name.equals("Accept", ignoreCase = true)
            ) {
                map[name] = value
            }
        }
        return map
    }

    private fun ensurePersistentRetrieverLocked(currentBudget: TvPreviewRangeFile.Budget): MediaMetadataRetriever {
        val existing = persistentRetriever
        if (existing != null && (!network || useDirectRetrieverFallback || persistentBudget === currentBudget)) {
            return existing
        }
        releasePersistentRetrieverLocked()
        val retriever = MediaMetadataRetriever()
        if (network) {
            if (useDirectRetrieverFallback) {
                retriever.setDataSource(address, safeNetworkHeaders())
                persistentBudget = currentBudget
            } else {
                try {
                    val file = TvPreviewRangeFile(URL(address), currentBudget, playbackHeaders)
                    val remote =
                        object : MediaDataSource() {
                            @Synchronized
                            @Throws(IOException::class)
                            override fun readAt(p: Long, b: ByteArray, off: Int, n: Int): Int {
                                return file.read(p, b, off, n)
                            }

                            @Synchronized
                            @Throws(IOException::class)
                            override fun getSize(): Long {
                                return file.size()
                            }

                            @Synchronized
                            override fun close() {
                                file.close()
                            }
                        }
                    retriever.setDataSource(remote)
                    persistentRemote = remote
                    persistentBudget = currentBudget
                } catch (_: Exception) {
                    // Range MediaDataSource failed (non-206 server, chunked stream, or HLS): fall back to fresh native HTTP retriever
                    try { retriever.release() } catch (_: Exception) {}
                    useDirectRetrieverFallback = true
                    val fallback = MediaMetadataRetriever()
                    fallback.setDataSource(address, safeNetworkHeaders())
                    persistentBudget = currentBudget
                    persistentRetriever = fallback
                    return fallback
                }
            }
        } else {
            val uri = Uri.parse(address)
            when {
                uri.scheme == null -> retriever.setDataSource(address)
                "file".equals(uri.scheme, ignoreCase = true) -> retriever.setDataSource(uri.path)
                else -> retriever.setDataSource(app, uri)
            }
        }
        persistentRetriever = retriever
        return retriever
    }

    private fun releasePersistentRetrieverLocked() {
        try {
            persistentRetriever?.release()
        } catch (_: Exception) {
        }
        persistentRetriever = null
        try {
            persistentRemote?.close()
        } catch (_: IOException) {
        }
        persistentRemote = null
        persistentBudget = null
    }

    private fun extract(position: Int, currentBudget: TvPreviewRangeFile.Budget): Bitmap? {
        val started = SystemClock.uptimeMillis()
        if (storyboard != null) {
            val picture =
                TvStoryboardImage.decode(storyboard, storyboard.cue(position), currentBudget)
            if (picture == null) {
                perf.report(
                    TvSeekPerf.Event.FAILURE,
                    "cue_image",
                    sampleTime(position),
                    0,
                    started,
                    0,
                    0,
                )
            }
            return KinoSeekFramePreviewPolicySupport.toCompactRgb565(picture)
        }
        if (hls != null && !useDirectRetrieverFallback) {
            try {
                val hlsFrame = hls.frame(position.toLong(), currentBudget, perf)
                if (hlsFrame != null) {
                    return KinoSeekFramePreviewPolicySupport.toCompactRgb565(hlsFrame)
                }
            } catch (_: Exception) {
                // Segment download or TS decode failed: fall back to native MediaMetadataRetriever HTTP/HLS
                useDirectRetrieverFallback = true
            }
        }
        return synchronized(retrieverLock) {
            if (closed) return@synchronized null
            try {
                val retriever = ensurePersistentRetrieverLocked(currentBudget)
                val result = decodeStill(retriever, position * 1000L)
                if (result == null) {
                    perf.report(TvSeekPerf.Event.FAILURE, "decoder_frame", position, 0, started, 0, 0)
                }
                result
            } catch (unreadable: Exception) {
                releasePersistentRetrieverLocked()
                if (!currentBudget.cancelled()) transientFailure = TvSeekPerf.isTransient(unreadable)
                perf.report(
                    TvSeekPerf.Event.FAILURE,
                    TvSeekPerf.failure(unreadable),
                    position,
                    0,
                    started,
                    0,
                    0,
                )
                null
            } catch (unreadable: OutOfMemoryError) {
                releasePersistentRetrieverLocked()
                if (!currentBudget.cancelled()) transientFailure = TvSeekPerf.isTransient(unreadable)
                perf.report(
                    TvSeekPerf.Event.FAILURE,
                    TvSeekPerf.failure(unreadable),
                    position,
                    0,
                    started,
                    0,
                    0,
                )
                null
            }
        }
    }

    private fun show(key: Int, frame: Bitmap) {
        val changed = shown != key
        if (changed) {
            anchor.updatePreviewBitmap(frame)
            perf.report(
                TvSeekPerf.Event.BOUND,
                "unified",
                sampleTime(key),
                target,
                0L,
                width,
                height,
            )
        }
        shown = key
    }

    fun cancel() {
        commit.clear()
        transientFailure = false
        ui.removeCallbacks(expireCommit)
        gesture++
        ui.removeCallbacks(dispatch)
        // Keep persistent retriever & shared range pages alive across gestures in the same video;
        // only reset per-gesture transient state.
        wanted = -1
        shown = -1
        remoteGesture = null
        nextRead = 0L
        anchor.clearPicture()
    }

    fun close() {
        if (closed) return
        closed = true
        cancel()
        budget?.cancel()
        budget = null
        KinoArtworkRuntime.launchSeekPreview {
            synchronized(retrieverLock) {
                releasePersistentRetrieverLocked()
            }
        }
        cache.evictAll()
    }

    companion object {
        @JvmStatic
        fun create(
            host: MainActivity?,
            site: Cms.Site?,
            episode: Cms.Episode?,
            anchor: TvSeekPreviewAnchor,
        ): TvSeekFramePreview? {
            if (host == null ||
                host.playbackLayer == null ||
                host.switchingPrivacy ||
                episode == null ||
                episode.media == null ||
                site == null
            ) {
                TvSeekPerf.rejected("no_session")
                return null
            }
            if (KinoSeekFramePreviewPolicySupport.isProtectedOrLive(site.key, episode.media)) {
                TvSeekPerf.rejected("live_or_protected")
                return null
            }
            val address = episode.url
            if (address.isNullOrEmpty()) {
                TvSeekPerf.rejected("no_media")
                return null
            }
            val local = KinoSeekFramePreviewPolicySupport.isLocalAddress(address)
            if (host.privateMode && !local) {
                TvSeekPerf.rejected("private_network")
                return null
            }
            val vtt =
                KinoSeekFramePreviewPolicySupport.resolvePreviewVtt(
                    address,
                    episode,
                    host.activeEpisode,
                )
            val track = TvSeekStoryboard.from(address, vtt)
            var hls: TvHlsFramePreview? = null
            var headers: Map<String, String> = Collections.emptyMap()
            if (!local && track == null) {
                val inherited = Cms.inheritedHeaders(site.api, address, site.headers)
                Cms.mergeHeaders(inherited, episode.headers)
                headers = inherited
                hls = TvHlsFramePreview.from(address, headers)
                if (hls == null && !TvPreviewRangeFile.isPlaybackFile(address)) {
                    TvSeekPerf.rejected("media_policy")
                    return null
                }
            }
            return TvSeekFramePreview(host, address, !local, track, hls, headers, anchor)
        }

        @JvmStatic
        fun decodeStill(retriever: MediaMetadataRetriever, micros: Long): Bitmap? {
            return KinoSeekFramePreviewPolicySupport.decodeStill(retriever, micros)
        }
    }
}
