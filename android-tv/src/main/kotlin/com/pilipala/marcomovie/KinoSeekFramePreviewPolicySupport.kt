// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import kotlin.math.roundToInt

internal object KinoSeekFramePreviewPolicySupport {
    @JvmStatic
    fun isProtectedOrLive(siteKey: String?, media: JSONObject?): Boolean {
        if (media == null) return true
        return "live" == siteKey ||
            media.optBoolean("live") ||
            media.has("drm") ||
            media.optString("drmLicenseUrl").isNotEmpty() ||
            media.optString("drmScheme").isNotEmpty()
    }

    @JvmStatic
    fun isLocalAddress(address: String?): Boolean {
        if (address.isNullOrEmpty()) return false
        val uri = Uri.parse(address)
        val scheme = uri.scheme
        return "file".equals(scheme, ignoreCase = true) ||
            "content".equals(scheme, ignoreCase = true) ||
            (scheme == null && address.startsWith("/"))
    }

    @JvmStatic
    fun resolvePreviewVtt(
        address: String,
        episode: Cms.Episode,
        selected: Cms.Episode?,
    ): String {
        var vtt = ""
        val media = episode.media
        if (media != null) {
            val qualities = media.optJSONArray("qualities")
            if (qualities == null || qualities.length() <= 1) {
                vtt = media.optString("previewVtt", "")
                val nested = media.optJSONObject("media")
                if (vtt.isEmpty() && nested != null) {
                    vtt = nested.optString("previewVtt", "")
                }
            } else {
                val q = qualities.optJSONObject(media.optInt("_qualityIdx", 0))
                if (q != null && address == q.optString("url")) {
                    vtt = q.optString("previewVtt", "")
                }
            }
        }
        val epDetails = episode.details
        if (vtt.isEmpty() && epDetails != null && address == epDetails.optString("url", "")) {
            vtt = epDetails.optString("previewVtt", "")
        }
        if (vtt.isEmpty() && selected != null && address == selected.url) {
            val selDetails = selected.details
            if (selDetails != null) {
                vtt = selDetails.optString("previewVtt", "")
            }
        }
        return vtt
    }

    @JvmStatic
    fun computeKeyAt(
        storyboard: TvSeekStoryboard?,
        hls: TvHlsFramePreview?,
        network: Boolean,
        time: Int,
        duration: Int,
    ): Int {
        if (storyboard != null) return if (storyboard.ready()) storyboard.find(time) else time
        if (hls != null) return if (hls.ready()) hls.startAt(time.toLong(), duration) else time
        val bucketMs = if (network) 5000 else 2000
        return (time / bucketMs) * bucketMs
    }

    @JvmStatic
    fun toCompactRgb565(src: Bitmap?): Bitmap? {
        if (src == null || src.isRecycled) return null
        if (src.config == Bitmap.Config.RGB_565) return src
        return try {
            val compact = src.copy(Bitmap.Config.RGB_565, false)
            if (compact != null) {
                src.recycle()
                compact
            } else {
                src
            }
        } catch (_: OutOfMemoryError) {
            src
        } catch (_: RuntimeException) {
            src
        }
    }

    @JvmStatic
    fun decodeStill(retriever: MediaMetadataRetriever, micros: Long): Bitmap? {
        if (Build.VERSION.SDK_INT >= 27) {
            val raw =
                retriever.getScaledFrameAtTime(
                    micros,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    256,
                    144,
                )
            return toCompactRgb565(raw)
        }
        val wStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: return null
        val hStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: return null
        val w = wStr.toInt()
        val h = hStr.toInt()
        if (w <= 0 || h <= 0 || w.toLong() * h > 1920L * 1080L) return null
        val full = retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val scale = minOf(1f, minOf(256f / full.width, 144f / full.height))
        val small =
            Bitmap.createScaledBitmap(
                full,
                maxOf(1, (full.width * scale).roundToInt()),
                maxOf(1, (full.height * scale).roundToInt()),
                true,
            )
        if (small != full) full.recycle()
        return toCompactRgb565(small)
    }

    @JvmStatic
    fun formatCaption(hasStoryboard: Boolean, sampleTimeMs: Int): String {
        val prefix = if (hasStoryboard) "" else "约 "
        return prefix + PlaybackController.formatTime(sampleTimeMs)
    }
}
