// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoAppHost

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.LruCache
import android.widget.ImageView
import com.poixtig.kino.core.KinoArtworkRuntime
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Wide/portrait bitmap decoding, atomic disk cache I/O, hero photo quality review, and HD portrait
 * poster resolution extracted from [ImmersivePoster].
 */
internal object KinoImmersiveImageCodec {

    private val HERO_PHOTO_REVIEW_MS = LruCache<String, Long>(64)

    @JvmStatic
    fun decodeWideBytes(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.size < 8192 || bytes.size > ImmersivePoster.MAX_DISK_IMAGE_BYTES) {
            return null
        }
        return try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 800 ||
                bounds.outHeight < 450 ||
                (bounds.outWidth.toFloat() / bounds.outHeight) < 1.45f
            ) {
                return null
            }
            val opts = BitmapFactory.Options()
            val low = ImmersivePoster.lowRamDecodeBudget
            val desiredW = wideDecodeWidth(bounds.outWidth, bounds.outHeight, low)
            var sample = 1
            val maxIntermediate = if (low) 1920L * 1080L else 2560L * 1440L
            while (bounds.outWidth / (2 * sample) >= desiredW ||
                (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > maxIntermediate
            ) {
                sample *= 2
            }
            opts.inSampleSize = sample
            val sampledW = 1 + (bounds.outWidth - 1) / sample
            if (sampledW > desiredW) {
                opts.inScaled = true
                opts.inDensity = sampledW
                opts.inTargetDensity = desiredW
            }
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            decoded?.density = Bitmap.DENSITY_NONE
            decoded
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun wideDecodeWidth(w: Int, h: Int, low: Boolean): Int {
        if (w <= 0 || h <= 0) return 1
        val maxPixels = if (low) 768L * 1024L else 1920L * 1080L * 5L / 4L
        val scale = min(1.0, sqrt(maxPixels / (w.toDouble() * h.toDouble())))
        return max(1, min(if (low) 1152 else 1920, (w * scale).toInt()))
    }

    @JvmStatic
    fun heroFitScore(w: Int, h: Int, frameW: Int, frameH: Int): Double {
        if (w <= 0 || h <= 0 || frameW <= 0 || frameH <= 0) return 0.0
        val fit = min(w / frameW.toDouble(), h / frameH.toDouble())
        val fill = max(w / frameW.toDouble(), h / frameH.toDouble())
        return (fit / fill) * min(1.0, fit)
    }

    @JvmStatic
    fun recentlyReviewedHeroPhoto(subjectId: String?, now: Long): Boolean {
        if (subjectId == null) return false
        val finishedAt = HERO_PHOTO_REVIEW_MS.get(subjectId)
        return finishedAt != null && now - finishedAt < 5L * 60_000L
    }

    @JvmStatic
    fun finishHeroPhotoReview(subjectId: String?, now: Long, stillCurrent: Boolean) {
        if (stillCurrent && subjectId != null) {
            HERO_PHOTO_REVIEW_MS.put(subjectId, now)
        }
    }

    @JvmStatic
    fun improveCuratedHeroAfterDisplay(
        a: KinoAppHost?,
        item: Cms.Video?,
        target: ImageView?,
        seq: IntArray?,
        token: Int,
        generation: Int,
        frameW: Int,
        frameH: Int,
        displayed: Bitmap?,
        cacheKey: String?,
        colors: ImmersivePoster.HeroColorsCallback?,
    ) {
        if (a == null ||
            item == null ||
            target == null ||
            seq == null ||
            seq.isEmpty() ||
            displayed == null ||
            displayed.isRecycled ||
            cacheKey == null ||
            frameW <= 0 ||
            frameH <= 0 ||
            a.isPrivateMode ||
            !a.isHostAlive() ||
            item.id == null ||
            !item.id.startsWith("curated:")
        ) {
            return
        }
        val targetW = min(frameW, if (ImmersivePoster.lowRamDecodeBudget) 1152 else 1920)
        val targetH = max(1, (frameH.toFloat() * targetW / frameW).roundToInt())
        val originalFit = heroFitScore(displayed.width, displayed.height, targetW, targetH)
        if (originalFit >= 0.86) return
        val subjectId = ImmersivePoster.extractDirectDoubanId(item)
        if (subjectId.isEmpty()) return

        a.uiHandler.postDelayed(
            {
                if (!a.isHostAlive() ||
                    seq[0] != token ||
                    generation != a.hostGeneration ||
                    a.isPrivateMode ||
                    !target.isShown ||
                    !target.isAttachedToWindow
                ) {
                    return@postDelayed
                }
                if (recentlyReviewedHeroPhoto(subjectId, SystemClock.elapsedRealtime())) return@postDelayed
                KinoArtworkRuntime.submitLatestHeroPhotoReview {
                    if (!a.isHostAlive() || seq[0] != token || generation != a.hostGeneration || a.isPrivateMode) {
                        return@submitLatestHeroPhotoReview
                    }
                    if (recentlyReviewedHeroPhoto(subjectId, SystemClock.elapsedRealtime())) {
                        return@submitLatestHeroPhotoReview
                    }
                    var overrideRec = SeriesScrapeStore.load(a.asActivity(), "", item.id, item.title, item.year)
                    if (overrideRec != null && !overrideRec.backdropUrl.isNullOrEmpty()) {
                        return@submitLatestHeroPhotoReview
                    }
                    val referer = "https://m.douban.com/movie/subject/$subjectId/"
                    val typeSeg = if ("电影" == item.tag) "movie/" else "tv/"
                    val url = "https://m.douban.com/rexxar/api/v2/$typeSeg$subjectId/photos?type=W&count=30"
                    val ranked = ImmersivePoster.extractBestDoubanLandscapeUrls(
                        ImmersiveMetadataScraper.httpGetText(url, referer, true, 1600),
                        "W",
                    )
                    val limit = min(2, ranked.size)
                    for (i in 0 until limit) {
                        if (!a.isHostAlive() || seq[0] != token || generation != a.hostGeneration || a.isPrivateMode) {
                            return@submitLatestHeroPhotoReview
                        }
                        val candidate = ranked[i]
                        if (candidate == TvCuratedHome.normalizeDoubanImageUrl(item.backdrop, true)) continue
                        val bytes = ImmersiveMetadataScraper.downloadImageBytes(a.asActivity(), candidate, 1800)
                        val wide = decodeWideBytes(bytes) ?: continue
                        if (heroFitScore(wide.width, wide.height, targetW, targetH) < originalFit + 0.07) {
                            wide.recycle()
                            continue
                        }
                        if (!a.isHostAlive() || seq[0] != token || generation != a.hostGeneration || a.isPrivateMode) {
                            wide.recycle()
                            return@submitLatestHeroPhotoReview
                        }
                        overrideRec = SeriesScrapeStore.load(a.asActivity(), "", item.id, item.title, item.year)
                        if (overrideRec != null && !overrideRec.backdropUrl.isNullOrEmpty()) {
                            wide.recycle()
                            return@submitLatestHeroPhotoReview
                        }
                        val c0 = HomeAmbient.sample(wide, 0)
                        val c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(wide, 1))
                        val fileName = ImmersivePoster.wideDiskFileName(cacheKey)
                        val cacheDir = a.asActivity().cacheDir
                        if (cacheDir != null) {
                            writeFileBytesAtomically(File(cacheDir, fileName), bytes)
                            ImmersivePoster.WIDE_DISK_INDEX[fileName] = true
                        }
                        ImmersivePoster.WIDE_MEM_CACHE.put(cacheKey, wide)
                        val old = ImmersivePoster.ARTWORK_BUNDLE_CACHE.get(cacheKey)
                        ImmersivePoster.ARTWORK_BUNDLE_CACHE.put(
                            cacheKey,
                            ImmersivePoster.ArtworkBundle(
                                candidate,
                                old?.logoUrl.orEmpty(),
                                c0,
                                c1,
                                System.currentTimeMillis(),
                            ),
                        )
                        a.uiHandler.post {
                            if (!a.isHostAlive() ||
                                seq[0] != token ||
                                generation != a.hostGeneration ||
                                a.isPrivateMode ||
                                !target.isShown ||
                                !target.isAttachedToWindow
                            ) {
                                return@post
                            }
                            target.setImageBitmap(wide)
                            colors?.onHeroColors(c0, c1)
                        }
                        break
                    }
                    finishHeroPhotoReview(
                        subjectId,
                        SystemClock.elapsedRealtime(),
                        a.isHostAlive() && seq[0] == token && generation == a.hostGeneration && !a.isPrivateMode,
                    )
                }
            },
            500L,
        )
    }

    @JvmStatic
    fun readFileBytes(f: File?): ByteArray? {
        if (f == null || !f.isFile) return null
        val len = f.length()
        if (len <= 0L || len > ImmersivePoster.MAX_DISK_IMAGE_BYTES) {
            if (len > ImmersivePoster.MAX_DISK_IMAGE_BYTES) {
                try {
                    f.delete()
                } catch (_: Throwable) {
                }
            }
            return null
        }
        return try {
            FileInputStream(f).use { input ->
                val out = ByteArrayOutputStream(len.toInt())
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    total += n
                    if (total > ImmersivePoster.MAX_DISK_IMAGE_BYTES) return null
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun writeFileBytesAtomically(target: File?, data: ByteArray?) {
        if (target == null ||
            data == null ||
            data.isEmpty() ||
            data.size > ImmersivePoster.MAX_DISK_IMAGE_BYTES
        ) {
            return
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, target.name + ".tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(data)
                fos.flush()
            }
        } catch (_: Throwable) {
            tmp.delete()
            return
        }
        if (!tmp.renameTo(target)) {
            tmp.delete()
        }
    }

    @JvmStatic
    fun resolveHdPortraitPoster(
        a: KinoAppHost?,
        rawTitle: String?,
        rawYear: String?,
        rawActor: String?,
        rawDirector: String?,
        rawPosterUrl: String?,
        allowThirdPartyLookup: Boolean,
        onResolved: ((Bitmap) -> Unit)?,
    ) {
        if (a == null || onResolved == null || !a.isHostAlive()) return
        if (rawPosterUrl != null && rawPosterUrl.contains("fixture.test")) return
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(rawTitle)
        if ("选集响应样本" == cleanTitle || "独立调度" == cleanTitle) return
        val cleanYear = ImmersivePoster.extractFourDigitYear(rawYear)
        val hasSourcePoster = Cms.isHttp(rawPosterUrl)
        val upgradedDirect = if (!hasSourcePoster) "" else ImageLoader.upgradePosterUrl(rawPosterUrl, true)
        val hasDirectUpgrade =
            hasSourcePoster && upgradedDirect.isNotEmpty() && upgradedDirect != rawPosterUrl
        if (!allowThirdPartyLookup && !hasDirectUpgrade) return
        if (cleanTitle.isEmpty() && !hasDirectUpgrade) return

        val cacheKey =
            "portrait_v4|" +
                ImmersivePoster.normalizeForStrictCompare(cleanTitle) +
                "|" +
                cleanYear +
                "|" +
                if (allowThirdPartyLookup) "hd:$upgradedDirect" else upgradedDirect
        val mem = ImmersivePoster.PORTRAIT_HD_MEM_CACHE.get(cacheKey)
        if (mem != null && !mem.isRecycled) {
            try {
                onResolved.invoke(mem)
            } catch (_: Exception) {
            }
            return
        }

        val generation = a.hostGeneration
        ImmersivePoster.HD_POOL.execute {
            if (generation != a.hostGeneration || !a.isHostAlive()) return@execute
            try {
                val cacheDir = a.asActivity().cacheDir ?: return@execute
                val diskFile = File(
                    cacheDir,
                    "mob_hd_poster_v4_${Integer.toHexString(cacheKey.hashCode())}.img",
                )
                if (diskFile.exists() && diskFile.length() > 12288L) {
                    val diskBmp = decodePortraitHdBytes(readFileBytes(diskFile))
                    if (diskBmp != null) {
                        ImmersivePoster.PORTRAIT_HD_MEM_CACHE.put(cacheKey, diskBmp)
                        a.uiHandler.post {
                            if (generation == a.hostGeneration && a.isHostAlive()) {
                                try {
                                    onResolved.invoke(diskBmp)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        return@execute
                    }
                    diskFile.delete()
                }

                val candidates = LinkedHashSet<String>()
                if (hasDirectUpgrade) {
                    candidates.add(upgradedDirect)
                }
                if (allowThirdPartyLookup && cleanTitle.isNotEmpty()) {
                    ImmersiveMetadataScraper.collectVerifiedDoubanPosters(
                        cleanTitle,
                        cleanYear,
                        rawActor,
                        rawDirector,
                        candidates,
                    )
                    ImmersiveMetadataScraper.collectVerifiedBilibiliVerticalCovers(
                        cleanTitle,
                        cleanYear,
                        candidates,
                    )
                }

                for (candidate in candidates) {
                    if (generation != a.hostGeneration || !a.isHostAlive()) return@execute
                    val data = ImmersiveMetadataScraper.downloadImageBytes(a.asActivity(), candidate, 5500)
                    if (data == null || data.size < 12288) continue
                    val hdBmp = decodePortraitHdBytes(data)
                    if (hdBmp != null) {
                        writeFileBytesAtomically(diskFile, data)
                        ImmersivePoster.PORTRAIT_HD_MEM_CACHE.put(cacheKey, hdBmp)
                        a.uiHandler.post {
                            if (generation == a.hostGeneration && a.isHostAlive()) {
                                try {
                                    onResolved.invoke(hdBmp)
                                } catch (_: Exception) {
                                }
                            }
                        }
                        return@execute
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun decodePortraitHdBytes(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.size < 12288 || bytes.size > ImmersivePoster.MAX_DISK_IMAGE_BYTES) {
            return null
        }
        return try {
            val bounds = BitmapFactory.Options()
            bounds.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 460 || bounds.outHeight < 620) {
                return null
            }
            val opts = BitmapFactory.Options()
            var sample = 1
            while ((bounds.outWidth / (sample * 2)) >= 720 &&
                (bounds.outHeight / (sample * 2)) >= 1080
            ) {
                sample *= 2
            }
            opts.inSampleSize = sample
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }
}
