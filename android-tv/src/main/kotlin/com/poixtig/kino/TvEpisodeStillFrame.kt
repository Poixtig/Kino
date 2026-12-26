// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoArtworkRuntime
import com.poixtig.kino.emby.EmbyLibrary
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

/**
 * Bounded, one-shot frame extractor for episode card thumbnails.
 * Runs off the UI thread behind [KinoArtworkRuntime]'s single-slot decode gate and falls back
 * across storyboard VTT, HLS preview segments, and direct progressive byte-range reads.
 */
internal class TvEpisodeStillFrame(
    private val app: Context,
    private val source: Source,
) {
    private val budget = TvPreviewRangeFile.Budget(Cms.USER_AGENT)
    private val decodeTask: FutureTask<Bitmap?> = FutureTask { decodeChain() }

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

    fun read(): Bitmap? {
        if (decodeTask.isCancelled || Thread.currentThread().isInterrupted) return null
        return try {
            KinoArtworkRuntime.tryExecuteStillDecode(decodeTask)
            decodeTask.get(DECODE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            cancel()
            Thread.currentThread().interrupt()
            null
        } catch (_: TimeoutException) {
            cancel()
            null
        } catch (_: RejectedExecutionException) {
            cancel()
            null
        } catch (_: ExecutionException) {
            cancel()
            null
        } catch (_: CancellationException) {
            cancel()
            null
        }
    }

    fun cancel() {
        budget.cancel()
        decodeTask.cancel(true)
    }

    private fun decodeChain(): Bitmap? {
        var current: Source? = source
        while (current != null && budget.active()) {
            try {
                val rawBitmap = decodeSingle(current)
                if (rawBitmap != null) return downscaleIfNeeded(rawBitmap)
            } catch (_: Exception) {
                // Current candidate failed; continue to fallback under the shared budget.
            } catch (_: LinkageError) {
                // Platform codec/class unavailable; continue to fallback.
            }
            current = current.fallback
        }
        return null
    }

    @Throws(Exception::class)
    private fun decodeSingle(candidate: Source): Bitmap? {
        candidate.track?.let { storyboard ->
            val cues = storyboard.load(budget)
            if (cues.isEmpty() || !budget.active()) return null
            storyboard.install(cues)
            val targetMs = sampleMs(cues.last().end.toLong()).toInt()
            val cueIdx = maxOf(0, storyboard.find(targetMs))
            return TvStoryboardImage.decode(storyboard, cues[cueIdx], budget)
        }
        candidate.hls?.let { hlsPreview ->
            return hlsPreview.frame(-1, budget)
        }
        return decodeViaRetriever(candidate)
    }

    @Throws(Exception::class)
    private fun decodeViaRetriever(candidate: Source): Bitmap? {
        val retriever = MediaMetadataRetriever()
        var rangeSource: MediaDataSource? = null
        try {
            if (candidate.local) {
                TvLocalEpisodeSample.setSource(app, candidate.address, retriever)
            } else {
                val rangeFile = TvPreviewRangeFile(URL(candidate.address), budget)
                rangeSource = SynchronizedRangeDataSource(rangeFile)
                retriever.setDataSource(rangeSource)
            }
            if (!budget.active()) return null
            val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO)
            if (!"yes".equals(hasVideo, ignoreCase = true)) return null

            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.trim()?.toIntOrNull() ?: 0
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.trim()?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.trim()?.toLongOrNull() ?: 0L
            val targetMs = if (durationMs > 0L) sampleMs(durationMs) else -1L
            if (targetMs < 0L || width <= 0 || height <= 0) return null

            val targetUs = targetMs * 1000L
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    targetUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_WIDTH,
                    TARGET_HEIGHT,
                )
            } else {
                if (width.toLong() * height > MAX_LEGACY_PIXELS) return null
                retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            try {
                retriever.release()
            } finally {
                rangeSource?.close()
            }
        }
    }

    private fun downscaleIfNeeded(bitmap: Bitmap): Bitmap? {
        if (decodeTask.isCancelled) {
            bitmap.recycle()
            return null
        }
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 0 || bh <= 0) {
            bitmap.recycle()
            return null
        }
        val ratio = minOf(1f, minOf(TARGET_WIDTH.toFloat() / bw, TARGET_HEIGHT.toFloat() / bh))
        if (ratio >= 1f) return bitmap
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            maxOf(1, (bw * ratio).roundToInt()),
            maxOf(1, (bh * ratio).roundToInt()),
            true,
        )
        if (scaled != bitmap) bitmap.recycle()
        return scaled
    }

    private class SynchronizedRangeDataSource(
        private val file: TvPreviewRangeFile,
    ) : MediaDataSource() {
        @Synchronized
        @Throws(IOException::class)
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
            file.read(position, buffer, offset, size)

        @Synchronized
        @Throws(IOException::class)
        override fun getSize(): Long = file.size()

        @Synchronized
        override fun close() {
            file.close()
        }
    }

    companion object {
        private const val DECODE_TIMEOUT_SECONDS: Long = 4L
        private const val TARGET_WIDTH: Int = 320
        private const val TARGET_HEIGHT: Int = 180
        private const val MAX_LEGACY_PIXELS: Long = 1920L * 1080L
        private const val MAX_SAMPLE_MS: Long = 45_000L

        @JvmStatic
        fun forEpisode(
            host: KinoAppHost?,
            site: Cms.Site?,
            ep: Cms.Episode?,
            clipUrl: String?,
        ): TvEpisodeStillFrame? {
            if (host == null || host.isSwitchingPrivacy) return null
            val resolved = sourceFor(site, ep, clipUrl, host.isPrivateMode) ?: return null
            return TvEpisodeStillFrame(host.appContext, resolved)
        }

        @JvmStatic
        fun sourceFor(
            site: Cms.Site?,
            ep: Cms.Episode?,
            clipUrl: String?,
            privateMode: Boolean,
        ): Source? {
            if (site == null || ep == null || ep.url == null) return null
            if (site.key == "live" || isRestrictedMetadata(ep.media) || isRestrictedMetadata(ep.details)) {
                return null
            }

            val localCandidate = TvLocalEpisodeSample.candidate(ep.url)
            if (localCandidate.isNotEmpty()) {
                return Source(localCandidate, true, null, null)
            }

            if (isDisallowedRemoteSite(site, ep, privateMode)) return null

            var chain: Source? = null
            val details = ep.details
            if (details != null &&
                clipUrl != null &&
                clipUrl != ep.url &&
                clipUrl == details.optString("preview_clip_url") &&
                TvPreviewRangeFile.isPublicFile(clipUrl, null)
            ) {
                chain = Source(clipUrl, false, null, null)
            }

            chain =
                if (TvPreviewRangeFile.isPublicFile(ep.url, null)) {
                    Source(ep.url, false, null, chain)
                } else {
                    val hls = TvHlsFramePreview.from(ep.url, mapOf("User-Agent" to Cms.USER_AGENT))
                    if (hls != null) Source(ep.url, false, null, hls, chain) else chain
                }

            val vttUrl = details?.optString("previewVtt").orEmpty()
            if (vttUrl.isNotEmpty()) {
                try {
                    val uri = URI.create(ep.url)
                    if (uri.rawQuery == null && uri.rawFragment == null) {
                        val storyboard = TvSeekStoryboard.from(ep.url, vttUrl)
                        if (storyboard != null) {
                            return Source(ep.url, false, storyboard, chain)
                        }
                    }
                } catch (_: IllegalArgumentException) {
                    // Ignore malformed media URI.
                }
            }
            return chain
        }

        @JvmStatic
        fun sampleMs(duration: Long): Long =
            if (duration <= 0L) -1L else minOf(MAX_SAMPLE_MS, duration / 12L)

        private fun isDisallowedRemoteSite(
            site: Cms.Site,
            ep: Cms.Episode,
            privateMode: Boolean,
        ): Boolean {
            if (privateMode || site.requiresParser || site.isNetdiskSite() || site.key == "mydrive") {
                return true
            }
            val api = site.api
            if (api != null && (api.startsWith(EmbyLibrary.PREFIX) || api.startsWith(AlistEngine.PREFIX))) {
                return true
            }
            return hasNonDefaultHeaders(site.headers) || hasNonDefaultHeaders(ep.headers)
        }

        private fun isRestrictedMetadata(json: JSONObject?): Boolean {
            if (json == null) return false
            val nestedMedia = json.optJSONObject("media")
            return hasRestrictedFlags(json) || (nestedMedia != null && hasRestrictedFlags(nestedMedia))
        }

        private fun hasRestrictedFlags(obj: JSONObject): Boolean =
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
                hasCustomJsonHeaders(obj, "header") ||
                hasCustomJsonHeaders(obj, "headers")

        private fun hasCustomJsonHeaders(obj: JSONObject, field: String): Boolean {
            var raw: Any? = obj.opt(field)
            if (raw == null || raw === JSONObject.NULL) return false
            if (raw is String) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) return false
                raw =
                    try {
                        val tokener = JSONTokener(trimmed)
                        val parsed = tokener.nextValue()
                        if (tokener.nextClean().code != 0) return true
                        parsed
                    } catch (_: JSONException) {
                        return true
                    }
            }
            if (raw !is JSONObject) return true
            val keys = raw.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!isDefaultUserAgent(key, raw.opt(key))) return true
            }
            return false
        }

        private fun hasNonDefaultHeaders(headers: Map<String, String>?): Boolean =
            headers != null && headers.any { (k, v) -> !isDefaultUserAgent(k, v) }

        private fun isDefaultUserAgent(name: String?, value: Any?): Boolean =
            "User-Agent".equals(name, ignoreCase = true) && value == Cms.USER_AGENT
    }
}
