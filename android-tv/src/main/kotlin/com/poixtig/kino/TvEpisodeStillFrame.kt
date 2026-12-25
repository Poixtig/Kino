// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import com.poixtig.kino.core.KinoArtworkRuntime
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** A one-shot, read-only decoder for metadata explicitly attached to the current episode. */
internal class TvEpisodeStillFrame(
    private val app: Context,
    private val source: Source,
) {
    // Single-slot non-queueing decode gate delegated to KinoArtworkRuntime.
    private val budget = TvPreviewRangeFile.Budget(Cms.USER_AGENT)
    private val work: FutureTask<Bitmap?> = FutureTask { load() }

    class Source(
        @JvmField val address: String,
        @JvmField val local: Boolean,
        @JvmField val track: TvSeekStoryboard?,
        @JvmField val hls: TvHlsFramePreview?,
        @JvmField val fallback: Source?,
    ) {
        constructor(
            address: String,
            local: Boolean,
            track: TvSeekStoryboard?,
            fallback: Source?,
        ) : this(address, local, track, null, fallback)
    }

    /**
     * Call once off the UI thread; even a stalled platform retriever cannot hold the card worker.
     */
    fun read(): Bitmap? {
        if (work.isCancelled || Thread.currentThread().isInterrupted) return null
        try {
            KinoArtworkRuntime.tryExecuteStillDecode(work)
            return work.get(4, TimeUnit.SECONDS)
        } catch (interrupted: InterruptedException) {
            cancel()
            Thread.currentThread().interrupt()
        } catch (ignored: TimeoutException) {
            cancel()
        } catch (ignored: RejectedExecutionException) {
            cancel()
        } catch (ignored: ExecutionException) {
            cancel()
        } catch (ignored: CancellationException) {
            cancel()
        }
        return null
    }

    fun cancel() {
        budget.cancel()
        work.cancel(true)
    }

    private fun load(): Bitmap? {
        var item: Source? = source
        while (item != null && budget.active()) {
            try {
                val frame = decode(item)
                if (frame != null) return compact(frame)
            } catch (_: Exception) {
                // The declared source was unusable. Any fallback shares this request's
                // budget/deadline.
            } catch (_: LinkageError) {
                // Same fallback handling when platform codecs/classes are unavailable.
            }
            item = item.fallback
        }
        return null
    }

    @Throws(Exception::class)
    private fun decode(source: Source): Bitmap? {
        val track = source.track
        if (track != null) {
            val cues = track.load(budget)
            if (cues.isEmpty() || !budget.active()) return null
            track.install(cues)
            val cue = track.find(sampleMs(cues[cues.size - 1].end.toLong()).toInt())
            return TvStoryboardImage.decode(track, cues[maxOf(0, cue)], budget)
        }
        val hls = source.hls
        if (hls != null) return hls.frame(-1, budget)
        val retriever = MediaMetadataRetriever()
        var data: MediaDataSource? = null
        try {
            if (source.local) {
                TvLocalEpisodeSample.setSource(app, source.address, retriever)
            } else {
                val file = TvPreviewRangeFile(URL(source.address), budget)
                data =
                    object : MediaDataSource() {
                        @Synchronized
                        @Throws(IOException::class)
                        override fun readAt(p: Long, b: ByteArray, off: Int, n: Int): Int =
                            file.read(p, b, off, n)

                        @Synchronized
                        @Throws(IOException::class)
                        override fun getSize(): Long = file.size()

                        @Synchronized
                        override fun close() {
                            file.close()
                        }
                    }
                retriever.setDataSource(data)
            }
            if (!budget.active() ||
                !"yes".equals(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO),
                    ignoreCase = true,
                )
            ) {
                return null
            }
            val w =
                parseMetadataInt(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                )
            val h =
                parseMetadataInt(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                )
            val durationMs =
                parseMetadataLong(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION),
                )
            val ms = if (durationMs > 0L) sampleMs(durationMs) else -1L
            if (ms < 0 || w <= 0 || h <= 0) return null
            return if (Build.VERSION.SDK_INT >= 27) {
                retriever.getScaledFrameAtTime(
                    ms * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    320,
                    180,
                )
            } else {
                if (w.toLong() * h > 1920L * 1080L) return null
                retriever.getFrameAtTime(ms * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            try {
                retriever.release()
            } finally {
                data?.close()
            }
        }
    }

    private fun compact(frame: Bitmap): Bitmap? {
        if (work.isCancelled) {
            frame.recycle()
            return null
        }
        val fw = frame.width
        val fh = frame.height
        if (fw <= 0 || fh <= 0) {
            frame.recycle()
            return null
        }
        val scale = minOf(1f, minOf(320f / fw, 180f / fh))
        if (scale >= 1f) return frame
        val compact =
            Bitmap.createScaledBitmap(
                frame,
                maxOf(1, (fw * scale).roundToInt()),
                maxOf(1, (fh * scale).roundToInt()),
                true,
            )
        if (compact != frame) frame.recycle()
        return compact
    }

    companion object {
        @JvmStatic
        fun forEpisode(
            host: KinoAppHost?,
            site: Cms.Site?,
            ep: Cms.Episode?,
            clipUrl: String?,
        ): TvEpisodeStillFrame? {
            if (host == null || host.isSwitchingPrivacy) return null
            val source = sourceFor(site, ep, clipUrl, host.isPrivateMode) ?: return null
            return TvEpisodeStillFrame(host.appContext, source)
        }

        @JvmStatic
        fun sourceFor(
            site: Cms.Site?,
            ep: Cms.Episode?,
            clipUrl: String?,
            privateMode: Boolean,
        ): Source? {
            if (site == null ||
                ep == null ||
                ep.url == null ||
                "live" == site.key ||
                restricted(ep.media) ||
                restricted(ep.details)
            ) {
                return null
            }
            val local = TvLocalEpisodeSample.candidate(ep.url)
            if (local.isNotEmpty()) return Source(local, true, null, null)
            // Never resolve a player/plugin or synthesize/forward private media headers for a card.
            if (privateMode ||
                site.requiresParser ||
                site.isNetdiskSite() ||
                "mydrive" == site.key ||
                (site.api != null &&
                    (site.api.startsWith(com.poixtig.kino.emby.EmbyLibrary.PREFIX) ||
                        site.api.startsWith(AlistEngine.PREFIX))) ||
                hasCustomHeaders(site.headers) ||
                hasCustomHeaders(ep.headers)
            ) {
                return null
            }
            var fallback: Source? = null
            val epDetails = ep.details
            if (epDetails != null &&
                clipUrl != null &&
                clipUrl != ep.url &&
                clipUrl == epDetails.optString("preview_clip_url") &&
                TvPreviewRangeFile.isPublicFile(clipUrl, null)
            ) {
                fallback = Source(clipUrl, false, null, null)
            }
            if (TvPreviewRangeFile.isPublicFile(ep.url, null)) {
                fallback = Source(ep.url, false, null, fallback)
            } else {
                val hls =
                    TvHlsFramePreview.from(
                        ep.url,
                        mapOf("User-Agent" to Cms.USER_AGENT),
                    )
                if (hls != null) fallback = Source(ep.url, false, null, hls, fallback)
            }
            val vtt = ep.details?.optString("previewVtt") ?: ""
            if (vtt.isNotEmpty()) {
                try {
                    val media = URI.create(ep.url)
                    if (media.rawQuery == null && media.rawFragment == null) {
                        val track = TvSeekStoryboard.from(ep.url, vtt)
                        if (track != null) return Source(ep.url, false, track, fallback)
                    }
                } catch (_: IllegalArgumentException) {
                    /* Not a public media URL. */
                }
            }
            return fallback
        }

        private fun restricted(obj: JSONObject?): Boolean {
            if (obj == null) return false
            val nested = obj.optJSONObject("media")
            return restrictedFields(obj) || (nested != null && restrictedFields(nested))
        }

        private fun restrictedFields(obj: JSONObject): Boolean =
            obj.optBoolean("live") ||
                obj.optInt("live") != 0 ||
                obj.optBoolean("is_live") ||
                obj.optInt("is_live") != 0 ||
                obj.optInt("parse") != 0 ||
                obj.optBoolean("parse") ||
                obj.optInt("jx") != 0 ||
                obj.optBoolean("jx") ||
                obj.has("drm") ||
                obj.optString("drmScheme").isNotEmpty() ||
                obj.optString("drmLicenseUrl").isNotEmpty() ||
                obj.optString("licenseUrl").isNotEmpty() ||
                hasHeaders(obj, "header") ||
                hasHeaders(obj, "headers")

        private fun hasHeaders(obj: JSONObject, key: String): Boolean {
            var headers: Any? = obj.opt(key)
            if (headers == null || headers === JSONObject.NULL) return false
            if (headers is String) {
                val raw = headers.trim()
                if (raw.isEmpty()) return false
                try {
                    val tokens = JSONTokener(raw)
                    headers = tokens.nextValue()
                    if (tokens.nextClean().code != 0) return true
                } catch (_: JSONException) {
                    return true
                }
            }
            if (headers !is JSONObject) return true
            val keys = headers.keys()
            while (keys.hasNext()) {
                val name = keys.next()
                if (!defaultUserAgent(name, headers.opt(name))) return true
            }
            return false
        }

        private fun hasCustomHeaders(headers: Map<String, String>?): Boolean {
            if (headers == null) return false
            for ((key, value) in headers) {
                if (!defaultUserAgent(key, value)) return true
            }
            return false
        }

        private fun defaultUserAgent(name: String?, value: Any?): Boolean =
            "User-Agent".equals(name, ignoreCase = true) && Cms.USER_AGENT == value

        @JvmStatic
        fun sampleMs(duration: Long): Long =
            if (duration <= 0L) -1L else minOf(45_000L, duration / 12L)

        private fun parseMetadataInt(raw: String?): Int =
            raw?.trim()?.toIntOrNull() ?: 0

        private fun parseMetadataLong(raw: String?): Long =
            raw?.trim()?.toLongOrNull() ?: 0L
    }
}
