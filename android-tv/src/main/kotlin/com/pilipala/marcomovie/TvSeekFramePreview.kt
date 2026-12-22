// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.util.SparseBooleanArray
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoArtworkRuntime
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.URL
import java.util.Collections
import kotlin.math.abs

/** One playback session. Only this passive overlay and its worker read preview frames. */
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
    private val layer: FrameLayout = host.playbackLayer!!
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
    private var readingKey = -1
    private var readingGesture = 0
    private var readingIndex = false
    @Volatile private var transientFailure = false
    private val width: Int = PlayerChrome.vp(host, 192f)
    private val height: Int = PlayerChrome.vp(host, 108f)
    private val cache = LruCache<Int, Bitmap>(12)
    private val dispatch = Runnable { startLatest() }
    private val missing = SparseBooleanArray()
    private var panel: LinearLayout? = null
    private var image: ImageView? = null
    private var caption: TextView? = null
    private var closed = false
    private var busy = false
    private var wanted = -1
    private var shown = -1
    private var lastReady = -1
    private var target = 0
    private var duration = 0
    private var nextRead = 0L
    private var retryAfter = 0L
    // HLS reads include a segment fetch and a cold TS decoder, unlike progressive Range reads.
    private var readMs: Long =
        when {
            hls != null -> 1800L
            network -> 400L
            else -> 100L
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
        if (closed || durationMs <= 0 || budget == null) {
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
        if (transientFailure) retryAfter = 0
        nextRead = now
        ui.removeCallbacks(dispatch)
        anchor.update(positionMs, durationMs)
        perf.report(TvSeekPerf.Event.COMMIT, "remote_release", point, durationMs, 0L, 0, 0)
        ui.postAtTime(expireCommit, commit.expiresAt())
        update(point, durationMs)
        if (shown >= 0) panel?.postInvalidateOnAnimation()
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
            hls,
            network,
            time,
            duration,
        )
    }

    private fun sampleTime(key: Int): Int {
        return if (storyboard == null) key else storyboard.cue(key).start
    }

    private fun near(key: Int, now: Long): Boolean {
        val rg = remoteGesture
        return key >= 0 && rg != null && rg.nearFrame(sampleTime(key), now)
    }

    private fun update(positionMs: Int, durationMs: Int) {
        if (closed || durationMs <= 0) return
        if (commit.expired(SystemClock.uptimeMillis())) {
            endCommit()
            return
        }
        duration = durationMs
        target = maxOf(0, minOf(positionMs, durationMs - 1))
        wanted = keyAt(target)
        if (budget == null) {
            budget = TvPreviewRangeFile.Budget(hls?.userAgent, hls != null)
            ensurePanel()
            val p = panel
            if (p != null) anchor.preparePicture(p)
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
            hide()
            return
        }
        val hit = cache.get(wanted)
        if (hit != null) {
            if (!commit.active() || abs(sampleTime(wanted).toLong() - target) <= SeekGesture.TAP_MS) {
                show(wanted, hit)
            } else {
                hide()
            }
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
            if (nearby != null) show(closest, nearby) else if (shown >= 0) hide()
        }
        if (!busy && !missing.get(wanted) && SystemClock.uptimeMillis() >= retryAfter) {
            // Keep a single pending dispatch. Repeated key pulses replace the target, never queue
            // work.
            ui.removeCallbacks(dispatch)
            val time = SystemClock.uptimeMillis()
            if (nextRead == 0L) nextRead = time + (if (network) 175L else 32L)
            ui.postAtTime(dispatch, maxOf(time, nextRead))
        }
    }

    private fun startLatest() {
        val currentBudget = budget
        if (closed || busy || wanted < 0 || currentBudget == null ||
            SystemClock.uptimeMillis() < retryAfter
        ) {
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
        // Aim half a remote pulse past decoder completion. The sample still has to match the
        // current cursor before display, including if a fast decoder returns a future segment.
        val rg = remoteGesture
        val requested =
            if (rg == null) target
            else rg.frameReadPosition(now, readMs + (if (hls != null) 60L else 0L))
        val predicted = keyAt(minOf(requested, duration - 1))
        val key = if (predicted < 0) wanted else predicted
        if (cache.get(key) != null || missing.get(key)) return
        val index = (storyboard != null && !storyboard.ready()) || (hls != null && !hls.ready())
        if (network && storyboard == null && !index && isPlayerBuffering()) {
            // Yield upstream bandwidth while primary playback is actively buffering.
            ui.removeCallbacks(dispatch)
            ui.postDelayed(dispatch, 180L)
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
                            retryAfter = SystemClock.uptimeMillis() + 15000L
                            return@post
                        }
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
        nextRead = now + (if (network && storyboard == null) 650L else 130L)
        KinoArtworkRuntime.launchSeekPreview {
            val frame = if (token == gesture) extract(key, currentBudget) else null
            ui.post {
                busy = false
                if (!closed && token == gesture) {
                    if (frame != null) {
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
                        if (key != wanted && !near(key, SystemClock.uptimeMillis())) {
                            perf.report(
                                TvSeekPerf.Event.DROPPED,
                                "outside_cursor",
                                sampleTime(key),
                                target,
                                started,
                                0,
                                0,
                            )
                        }
                        readMs = minOf(3000L, SystemClock.uptimeMillis() - started)
                    } else if (network) {
                        // One failure must not trigger a request storm on a server without Range.
                        retryAfter =
                            if (transientFailure && commit.active() && key != wanted) 0L
                            else SystemClock.uptimeMillis() + 15000L
                    } else {
                        missing.put(key, true)
                    }
                } else if (frame != null) {
                    perf.report(
                        TvSeekPerf.Event.DROPPED,
                        "gesture_ended",
                        sampleTime(key),
                        target,
                        started,
                        0,
                        0,
                    )
                }
                if (!closed && wanted >= 0) update(target, duration)
            }
        }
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
            return picture
        }
        var retriever: MediaMetadataRetriever? = null
        var remote: MediaDataSource? = null
        return try {
            if (hls != null) return hls.frame(position.toLong(), currentBudget, perf)
            retriever = MediaMetadataRetriever()
            if (network) {
                val file = TvPreviewRangeFile(URL(address), currentBudget, playbackHeaders)
                remote =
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
            } else {
                val uri = Uri.parse(address)
                when {
                    uri.scheme == null -> retriever.setDataSource(address)
                    "file".equals(uri.scheme, ignoreCase = true) -> retriever.setDataSource(uri.path)
                    else -> retriever.setDataSource(app, uri)
                }
            }
            val result = decodeStill(retriever, position * 1000L)
            if (result == null) {
                perf.report(TvSeekPerf.Event.FAILURE, "decoder_frame", position, 0, started, 0, 0)
            }
            result
        } catch (unreadable: Exception) {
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
        } finally {
            try {
                retriever?.release()
            } catch (_: Exception) {
            }
            try {
                remote?.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun ensurePanel() {
        if (panel != null) return
        val context = layer.context
        val created =
            object : LinearLayout(context) {
                private var lastDrawn = -1

                override fun dispatchDraw(canvas: Canvas) {
                    val now = SystemClock.uptimeMillis()
                    if (commit.expired(now)) return
                    super.dispatchDraw(canvas)
                    if (shown >= 0 && commit.drew(now)) {
                        perf.report(
                            TvSeekPerf.Event.COMMIT_DRAW,
                            "drawn",
                            sampleTime(shown),
                            target,
                            commit.startedAt(),
                            width,
                            height,
                        )
                        ui.removeCallbacks(expireCommit)
                        ui.postAtTime(expireCommit, commit.expiresAt())
                    }
                    if (shown >= 0 && shown != lastDrawn) {
                        lastDrawn = shown
                        perf.report(
                            TvSeekPerf.Event.SHOWN,
                            "drawn",
                            sampleTime(shown),
                            target,
                            0L,
                            width,
                            height,
                        )
                    }
                }
            }
        created.tag = "tv-seek-frame-preview"
        created.orientation = LinearLayout.VERTICAL
        created.gravity = Gravity.CENTER_HORIZONTAL
        created.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val background = GradientDrawable()
        background.setColor(0xEE12151C.toInt())
        background.cornerRadius = maxOf(4, width / 20).toFloat()
        created.background = background
        created.clipToOutline = true

        val iv = ImageView(context)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.setBackgroundColor(0xff0f1115.toInt())
        created.addView(iv, LinearLayout.LayoutParams(-1, height))

        val tv = TextView(context)
        tv.gravity = Gravity.CENTER
        tv.setTextColor(Color.WHITE)
        tv.textSize = 13f
        tv.typeface = Typeface.MONOSPACE
        tv.setSingleLine()
        tv.text = "00:00"
        created.addView(tv, LinearLayout.LayoutParams(-1, -2))

        val lp = FrameLayout.LayoutParams(width, -2, Gravity.TOP or Gravity.LEFT)
        created.visibility = View.INVISIBLE
        layer.addView(created, lp)

        panel = created
        image = iv
        caption = tv
    }

    private fun show(key: Int, frame: Bitmap) {
        val changed = shown != key
        if (changed) {
            image?.setImageBitmap(frame)
            anchor.updatePreviewBitmap(frame)
            caption?.text =
                KinoSeekFramePreviewPolicySupport.formatCaption(
                    storyboard != null,
                    sampleTime(key),
                )
        }
        shown = key
        val p = panel ?: return
        val placement = anchor.showPicture(p)
        if (changed) {
            perf.report(
                TvSeekPerf.Event.BOUND,
                placement,
                sampleTime(key),
                target,
                0L,
                p.width,
                p.height,
            )
            p.postInvalidateOnAnimation()
        }
    }

    private fun hide() {
        anchor.clearPicture()
        val p = panel
        if (p != null) {
            if (budget == null) p.visibility = View.GONE
            image?.setImageDrawable(null)
        }
        shown = -1
    }

    fun cancel() {
        commit.clear()
        transientFailure = false
        ui.removeCallbacks(expireCommit)
        gesture++
        ui.removeCallbacks(dispatch)
        budget?.cancel()
        budget = null
        wanted = -1
        lastReady = -1
        remoteGesture = null
        nextRead = 0L
        hide()
    }

    fun close() {
        if (closed) return
        closed = true
        cancel()
        panel?.let { layer.removeView(it) }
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
