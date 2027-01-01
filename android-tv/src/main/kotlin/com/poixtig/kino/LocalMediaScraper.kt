/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.os.Build
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.poixtig.kino.core.KinoExecutors
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Automatic three-tier poster & metadata scraper for local USB hard drive libraries:
 * 1. Local poster.jpg / cover.jpg / folder.jpg and .nfo (instant, zero network)
 * 2. Zero-config online lookup via Douban Rexxar + Bangumi (HD poster, score, year, synopsis)
 * 3. Offline local video frame extraction via [MediaMetadataRetriever] cached to disk
 */
internal object LocalMediaScraper {
    private val SCRAPE_POOL = KinoExecutors.newBoundedPool("local-media-scraper", 2, 30L)

    interface ProgressCallback {
        fun onItemScraped(item: LocalMediaLibrary.LocalVideoItem, completed: Int, total: Int)

        fun onAllComplete(items: List<LocalMediaLibrary.LocalVideoItem>?)
    }

    @JvmStatic
    fun scrapeMissingAsync(
        context: Context?,
        items: List<LocalMediaLibrary.LocalVideoItem>?,
        generationToken: Int,
        a: com.poixtig.kino.core.KinoAppHost?,
        callback: ProgressCallback?,
    ) {
        if (context == null || items.isNullOrEmpty()) {
            if (callback != null && a != null) {
                a.uiHandler.post { callback.onAllComplete(items) }
            }
            return
        }
        val total = items.size
        val done = AtomicInteger(0)
        for (item in items) {
            SCRAPE_POOL.execute {
                if (a != null && (a.asActivity().isFinishing || a.asActivity().isDestroyed || a.hostGeneration != generationToken)) {
                    return@execute
                }
                var updated = false
                try {
                    updated = scrapeSingleItem(context, item)
                } catch (_: Exception) {
                }
                val completed = done.incrementAndGet()
                if (updated && callback != null && a != null) {
                    a.uiHandler.post {
                        if (!a.asActivity().isFinishing && !a.asActivity().isDestroyed && a.hostGeneration == generationToken) {
                            callback.onItemScraped(item, completed, total)
                        }
                    }
                }
                if (completed >= total) {
                    LocalMediaLibrary.saveCache(context, items)
                    pruneThumbCache(File(context.cacheDir, "local-thumbs"), 300)
                    if (callback != null && a != null) {
                        a.uiHandler.post {
                            if (!a.asActivity().isFinishing && !a.asActivity().isDestroyed && a.hostGeneration == generationToken) {
                                callback.onAllComplete(items)
                            }
                        }
                    }
                } else if (updated && completed % 15 == 0) {
                    LocalMediaLibrary.saveCache(context, items)
                }
            }
        }
    }

    private fun scrapeSingleItem(
        context: Context,
        item: LocalMediaLibrary.LocalVideoItem?,
    ): Boolean {
        if (item == null) return false
        var changed = false

        // 1. Honor any manual per-series override stored by user
        val ov =
            SeriesScrapeStore.load(
                context,
                LocalMediaLibrary.LOCAL_SITE_KEY,
                item.id,
                item.title,
            )
        if (ov != null) {
            if (ov.matchedTitle.isNotEmpty()) item.title = ov.matchedTitle
            if (ov.posterUrl.isNotEmpty()) item.posterUrl = ov.posterUrl
            if (ov.synopsis.isNotEmpty()) item.synopsis = ov.synopsis
            if (ov.year.isNotEmpty()) item.year = ov.year
            if (ov.doubanScore > 0.1) item.doubanScore = ov.doubanScore
            item.scrapedOnline = true
            return true
        }

        // 2. Zero-config online Douban + Bangumi metadata & HD poster lookup
        if (!item.scrapedOnline && !item.title.isNullOrBlank()) {
            try {
                val candidates = TvSeriesScrapeDialog.searchDoubanAndBangumi(item.title)
                val best = pickBestCandidate(item, candidates)
                if (best != null) {
                    if (item.posterUrl.isEmpty() && best.posterUrl.isNotEmpty()) {
                        item.posterUrl = best.posterUrl
                        changed = true
                    }
                    if (item.year.isEmpty() && best.year.isNotEmpty()) {
                        item.year = best.year
                        changed = true
                    }
                    if (item.doubanScore <= 0.1 && best.score > 0.1) {
                        item.doubanScore = best.score
                        changed = true
                    }
                    if (item.synopsis.isEmpty() && best.synopsis.isNotEmpty()) {
                        item.synopsis = best.synopsis
                        changed = true
                    }
                    if (best.source == "douban" &&
                        (item.synopsis.isEmpty() || item.posterUrl.isEmpty())
                    ) {
                        val detail =
                            TvSeriesScrapeDialog.fetchDoubanDetail(best.kind, best.subjectId)
                        if (detail != null) {
                            val intro = detail.optString("intro", "").trim()
                            if (intro.isNotEmpty() && item.synopsis.isEmpty()) {
                                item.synopsis = intro
                                changed = true
                            }
                            val pic = detail.optJSONObject("pic")
                            if (pic != null && item.posterUrl.isEmpty()) {
                                val large = pic.optString("large", "").trim()
                                if (large.isNotEmpty()) {
                                    item.posterUrl = large
                                    changed = true
                                }
                            }
                        }
                    }
                }
                if (best != null || !candidates.isNullOrEmpty()) {
                    item.scrapedOnline = true
                }
            } catch (_: Exception) {
            }
        }

        // 3. Offline / home-video fallback: extract frame thumbnail to local cache JPEG
        if (item.posterUrl.isEmpty() && !item.episodes.isNullOrEmpty()) {
            val thumbUri = extractAndCacheFrame(context, item.id, item.episodes[0].uri)
            if (thumbUri.isNotEmpty()) {
                item.posterUrl = thumbUri
                changed = true
            }
        }
        return changed
    }

    @JvmStatic
    fun pickBestCandidate(
        item: LocalMediaLibrary.LocalVideoItem?,
        candidates: List<TvSeriesScrapeDialog.MediaCandidate>?,
    ): TvSeriesScrapeDialog.MediaCandidate? {
        if (item == null || candidates.isNullOrEmpty()) return null
        val epCount = item.episodes?.size ?: 0
        var best: TvSeriesScrapeDialog.MediaCandidate? = null
        var bestScore = -1000
        for (c in candidates) {
            if (c == null || c.title.isNullOrBlank()) continue
            val score =
                TvSeriesScraper.scoreMetadataCandidate(
                    item.title,
                    item.year,
                    item.isSeries,
                    epCount,
                    c.title,
                    c.year,
                    c.kind,
                    c.totalEpisodes,
                    c.posterUrl,
                    c.score,
                )
            if (score > bestScore) {
                bestScore = score
                best = c
            }
        }
        return if (bestScore >= 50) best else null
    }

    private fun extractAndCacheFrame(
        context: Context?,
        itemId: String,
        mediaUri: String?,
    ): String {
        if (context == null || mediaUri.isNullOrEmpty()) return ""
        val dir = File(context.cacheDir, "local-thumbs")
        if (!dir.exists()) dir.mkdirs()
        val outFile = File(dir, "$itemId.jpg")
        if (outFile.exists() && outFile.length() > 1024L) {
            return Uri.fromFile(outFile).toString()
        }
        val tmpFile = File(dir, "$itemId.jpg.tmp")
        val retriever = MediaMetadataRetriever()
        return try {
            val uri = Uri.parse(mediaUri)
            val path = uri.path
            if ("file".equals(uri.scheme, ignoreCase = true) && path != null) {
                retriever.setDataSource(path)
            } else {
                retriever.setDataSource(context, uri)
            }
            val durationMs =
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.trim()
                    ?.toLongOrNull() ?: 0L
            val timeUs =
                if (durationMs > 30000L) minOf(180_000_000L, durationMs * 150L) else 5_000_000L
            val maxDim = 480
            val frame =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        maxDim,
                        maxDim,
                    ) ?: retriever.getScaledFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        maxDim,
                        maxDim,
                    )
                } else {
                    val srcW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.trim()?.toIntOrNull() ?: 0
                    val srcH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.trim()?.toIntOrNull() ?: 0
                    if (srcW.toLong() * srcH > 1920L * 1080L) return ""
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(0L)
                } ?: return ""
            val w = frame.width
            val h = frame.height
            var scaled = frame
            try {
                if (maxOf(w, h) > maxDim) {
                    val ratio = maxDim.toFloat() / maxOf(w, h)
                    scaled =
                        Bitmap.createScaledBitmap(
                            frame,
                            maxOf(1, (w * ratio).roundToInt()),
                            maxOf(1, (h * ratio).roundToInt()),
                            true,
                        )
                    if (scaled !== frame) frame.recycle()
                }
                FileOutputStream(tmpFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 82, fos)
                    fos.flush()
                }
            } finally {
                if (!scaled.isRecycled) scaled.recycle()
                if (scaled !== frame && !frame.isRecycled) frame.recycle()
            }
            if (!tmpFile.renameTo(outFile)) {
                tmpFile.delete()
                return ""
            }
            Uri.fromFile(outFile).toString()
        } catch (_: Exception) {
            tmpFile.delete()
            ""
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun pruneThumbCache(dir: File, maxFiles: Int) {
        try {
            if (!dir.exists() || !dir.isDirectory) return
            val files = dir.listFiles()?.filter { it != null && it.isFile } ?: return
            if (files.size <= maxFiles) return
            val sorted = files.sortedBy { it.lastModified() }
            val toDelete = files.size - maxFiles
            for (i in 0 until toDelete) {
                sorted[i].delete()
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun formatDriveStats(driveCount: Int, mediaCount: Int): String {
        if (driveCount <= 0 && mediaCount <= 0) return "接入 U 盘 / 硬盘"
        if (mediaCount > 0) return "$driveCount 盘 · $mediaCount 部"
        return String.format(Locale.US, "已挂载 %d 个硬盘", driveCount)
    }
}
