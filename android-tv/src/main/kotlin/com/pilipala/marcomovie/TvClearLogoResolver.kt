// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.poixtig.kino.core.KinoArtworkRuntime
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.CompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * Zero-config transparent PNG ClearLogo resolver & pixel-level QA engine.
 *
 * Resolves genuine transparent title ClearLogos without requiring any third-party API key:
 * - A localized logo saved by [SeriesScrapeStore].
 * - TMDB artwork from the configured API or the public, localized title-logo gallery.
 * - Bing China transparent PNG search (`photo-transparent`) guarded by strict caption/watermark
 *   filtering and pixel-level alpha + checkerboard + aspect-ratio + stroke-density QA + automatic
 *   transparent-margin cropping.
 *
 * Persists validated & trimmed ClearLogos locally as lossless `tv_clearlogo_*.png` files preserving
 * full `ARGB_8888` alpha, backed by dedicated memory caches, a 5-minute negative cache (never
 * poisoned on cancellation/transient errors), and [SingleFlight] deduplication so Home and Detail
 * pages never lock out an empty logo URL.
 */
internal object TvClearLogoResolver {
    const val MIN_LOGO_WIDTH: Int = 140
    const val MIN_LOGO_HEIGHT: Int = 36
    const val MIN_BORDER_TRANSPARENT_RATIO: Float = 0.85f
    const val MIN_TRIMMED_ASPECT_RATIO: Float = 1.30f
    const val MAX_TRIMMED_ASPECT_RATIO: Float = 7.20f
    const val MIN_STROKE_RATIO: Float = 0.05f
    const val MAX_STROKE_RATIO: Float = 0.72f
    const val DARK_INK_LUMA_THRESHOLD: Float = 0.30f
    const val NEGATIVE_TTL_MS: Long = 5L * 60L * 1000L
    private const val MAX_LOGO_BYTES: Int = 4 * 1024 * 1024
    private const val LOGO_BITMAP_CACHE_MAX_BYTES: Int = 4 * 1024 * 1024

    // Computed from the pixels already read by the decoder. Weak keys follow both bitmap caches.
    private val LOGO_DARK_INK: MutableMap<Bitmap, Boolean> =
        Collections.synchronizedMap(WeakHashMap())

    private const val DESKTOP_CHROME_UA: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    internal class ClearLogoInspection(
        @JvmField val valid: Boolean,
        rejectReason: String?,
        @JvmField val borderTransparentRatio: Float,
        @JvmField val checkerboardDetected: Boolean,
        @JvmField val trimLeft: Int,
        @JvmField val trimTop: Int,
        @JvmField val trimRight: Int,
        @JvmField val trimBottom: Int,
        @JvmField val contentWidth: Int,
        @JvmField val contentHeight: Int,
        @JvmField val trimmedAspectRatio: Float,
        @JvmField val strokeRatio: Float,
        @JvmField val avgInkLuma: Float,
        @JvmField val darkInk: Boolean,
    ) {
        @JvmField
        val rejectReason: String = rejectReason ?: ""

        companion object {
            @JvmStatic
            fun rejected(
                reason: String?,
                borderRatio: Float,
                checkerboard: Boolean,
            ): ClearLogoInspection {
                return ClearLogoInspection(
                    false,
                    reason,
                    borderRatio,
                    checkerboard,
                    0,
                    0,
                    -1,
                    -1,
                    0,
                    0,
                    0f,
                    0f,
                    1f,
                    false,
                )
            }
        }
    }

    private val LOGO_URI_CACHE = LruCache<String, String>(192)
    private val LOGO_BITMAP_CACHE =
        object : LruCache<String, Bitmap>(LOGO_BITMAP_CACHE_MAX_BYTES) {
            override fun sizeOf(key: String?, value: Bitmap?): Int {
                if (value == null || value.isRecycled) return 1
                return Math.max(1, value.byteCount)
            }
        }
    private val LOGO_NEGATIVE_UNTIL = ConcurrentHashMap<String, Long>()
    private val LOGO_IN_FLIGHT = SingleFlight<String>()

    @JvmField
    val LOGO_POOL: ExecutorService = KinoArtworkRuntime.logoPool()
    private val LOGO_PREWARM_POOL: Executor = KinoArtworkRuntime.logoPrewarmPool()
    private val LOGO_FETCH_POOL: ExecutorService = KinoArtworkRuntime.logoFetchPool()

    init {
        KinoArtworkRuntime.registerTrimCallback(this::trimMemory)
    }

    @JvmStatic
    fun logoCacheKey(cleanTitle: String?, cleanYear: String?): String {
        val t = cleanTitle?.trim() ?: ""
        val y = cleanYear?.trim() ?: ""
        return "$t#$y".lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun logoDiskFileName(cacheKey: String, tmdbConfigured: Boolean): String {
        // Older PNGs have no title-language evidence, including pictures from default Emby logos.
        val prefix = if (tmdbConfigured) "tv_clearlogo_v7_tmdb_" else "tv_clearlogo_v7_web_"
        return prefix + Integer.toHexString(cacheKey.hashCode()) + ".png"
    }

    private fun previousDiskName(key: String, tmdb: Boolean): String {
        val prefix = if (tmdb) "tv_clearlogo_v6_tmdb_" else "tv_clearlogo_v6_web_"
        return prefix + Integer.toHexString(key.hashCode()) + ".png"
    }

    @JvmStatic
    fun previousDiskLogo(dir: File?, title: String?, year: String?, tmdb: Boolean): String {
        if (dir == null || year.isNullOrEmpty()) return ""
        val old = File(dir, previousDiskName(logoCacheKey(title, year), tmdb))
        return if (old.isFile && old.length() > 256L) toCanonicalFileUri(old) else ""
    }

    @JvmStatic
    fun isCurrentSelection(title: String?, year: String?, uri: String?): Boolean {
        return !uri.isNullOrEmpty() && uri == LOGO_URI_CACHE.get(logoCacheKey(title, year))
    }

    @JvmStatic
    fun clearCache() {
        LOGO_URI_CACHE.evictAll()
        LOGO_BITMAP_CACHE.evictAll()
        LOGO_NEGATIVE_UNTIL.clear()
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
        ) {
            LOGO_BITMAP_CACHE.evictAll()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            LOGO_BITMAP_CACHE.trimToSize(LOGO_BITMAP_CACHE_MAX_BYTES / 2)
        }
    }

    @JvmStatic
    fun evictClearLogoCache(
        context: Context?,
        title: String?,
        year: String?,
        matchedTitle: String?,
    ) {
        LOGO_URI_CACHE.evictAll()
        LOGO_BITMAP_CACHE.evictAll()
        LOGO_NEGATIVE_UNTIL.clear()
        if (context == null) return
        val cacheDir =
            try {
                context.cacheDir
            } catch (_: Throwable) {
                null
            } ?: return
        val cleanYear = extractFourDigitYear(year)
        val titles = arrayOf(title, matchedTitle)
        for (raw in titles) {
            val clean = ImmersivePoster.normalizeTitleForBackdrop(raw)
            if (clean.isEmpty()) continue
            val keys =
                if (cleanYear.isEmpty()) {
                    arrayOf(logoCacheKey(clean, ""))
                } else {
                    arrayOf(logoCacheKey(clean, cleanYear), logoCacheKey(clean, ""))
                }
            for (key in keys) {
                try {
                    for (tmdb in booleanArrayOf(false, true)) {
                        val f = File(cacheDir, logoDiskFileName(key, tmdb))
                        if (f.isFile) f.delete()
                        val old = File(cacheDir, previousDiskName(key, tmdb))
                        if (old.isFile) old.delete()
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun lookupKey(
        title: String?,
        year: String?,
        series: Boolean,
        site: String?,
        item: Cms.Video?,
        aliases: List<String>?,
    ): String {
        return listOf(
                logoCacheKey(title, year),
                series,
                site,
                if (item == null) "" else item.id,
                ImmersivePoster.extractDirectDoubanId(item),
                aliases,
            )
            .toString()
    }

    private fun isNegativeCached(key: String): Boolean {
        val until = LOGO_NEGATIVE_UNTIL[key] ?: return false
        if (until > System.currentTimeMillis()) return true
        LOGO_NEGATIVE_UNTIL.remove(key, until)
        return false
    }

    private fun recordNegative(key: String) {
        if (LOGO_NEGATIVE_UNTIL.size > 256) LOGO_NEGATIVE_UNTIL.clear()
        LOGO_NEGATIVE_UNTIL[key] = System.currentTimeMillis() + NEGATIVE_TTL_MS
    }

    @JvmStatic
    fun rememberExternalLogoUrl(cleanTitle: String?, cleanYear: String?, logoUrl: String?) {
        if (cleanTitle.isNullOrBlank() || logoUrl.isNullOrBlank()) return
        val key = logoCacheKey(cleanTitle, cleanYear)
        LOGO_URI_CACHE.put(key, logoUrl.trim())
    }

    @JvmStatic
    fun rememberCachedLogoBitmap(uriOrKey: String?, bmp: Bitmap?) {
        if (uriOrKey.isNullOrBlank() || bmp == null || bmp.isRecycled) return
        LOGO_BITMAP_CACHE.put(uriOrKey.trim(), bmp)
    }

    /**
     * Persists the URL already selected from TMDB images as a trimmed lossless local PNG so
     * subsequent opens & app restarts render it in <5ms without waiting on network I/O.
     */
    @JvmStatic
    fun cacheExternalLogoAsync(
        ctx: Context?,
        cleanTitle: String?,
        cleanYear: String?,
        logoUrl: String?,
    ) {
        if (ctx == null || cleanTitle.isNullOrBlank() || logoUrl.isNullOrBlank()) return
        val trimmedUrl = logoUrl.trim()
        if (trimmedUrl.startsWith("file:")) return
        val cacheKey = logoCacheKey(cleanTitle, cleanYear)
        val appCtx = ctx.applicationContext ?: ctx
        try {
            val cacheDir = appCtx.cacheDir
            if (cacheDir != null) {
                val existing = File(cacheDir, logoDiskFileName(cacheKey, true))
                if (existing.isFile && existing.length() > 512L) {
                    val fileUri = toCanonicalFileUri(existing)
                    if (fileUri.isNotEmpty()) {
                        LOGO_URI_CACHE.put(cacheKey, fileUri)
                    }
                    return
                }
            }
        } catch (_: Throwable) {
        }
        LOGO_POOL.execute {
            try {
                val trimmed = loadSelectedLogo(appCtx, trimmedUrl) ?: return@execute
                LOGO_BITMAP_CACHE.put(trimmedUrl, trimmed)
                val saved = persistTrimmedLogoPng(appCtx, cacheKey, trimmed, true)
                if (saved.isNotEmpty()) {
                    LOGO_BITMAP_CACHE.put(saved, trimmed)
                    LOGO_URI_CACHE.put(cacheKey, saved)
                    ImmersivePoster.mergeResolvedLogoIntoBundle(cleanTitle, cleanYear, saved)
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun peekCachedLogoBitmap(uriOrKey: String?): Bitmap? {
        if (uriOrKey.isNullOrBlank()) return null
        val bmp = LOGO_BITMAP_CACHE.get(uriOrKey.trim())
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    private fun toCanonicalFileUri(file: File?): String {
        if (file == null) return ""
        var path = file.absolutePath ?: return ""
        if (path.isEmpty()) return ""
        if (!path.startsWith("/")) path = "/$path"
        return "file://$path"
    }

    @JvmStatic
    fun peekCachedLogoUrl(context: Context?, cleanTitle: String?, cleanYear: String?): String {
        val normalizedTitle = ImmersivePoster.normalizeTitleForBackdrop(cleanTitle)
        if (normalizedTitle.isEmpty()) return ""
        val key = logoCacheKey(normalizedTitle, cleanYear)
        val mem = LOGO_URI_CACHE.get(key)
        if (!mem.isNullOrEmpty()) {
            if (!mem.startsWith("file:") || isExistingFileUri(mem)) {
                return mem
            }
            LOGO_URI_CACHE.remove(key)
        }
        if (context == null) return ""
        val cacheDir =
            try {
                context.cacheDir
            } catch (_: Throwable) {
                null
            } ?: return ""
        val disk =
            findDiskLogo(
                cacheDir,
                cleanTitle,
                cleanYear,
                TvTmdbArtworkClient.hasValidApiKey(context),
            )
        if (disk.isNotEmpty()) LOGO_URI_CACHE.put(key, disk)
        return disk
    }

    @JvmStatic
    fun findDiskLogo(
        cacheDir: File?,
        title: String?,
        year: String?,
        tmdbConfigured: Boolean,
    ): String {
        if (cacheDir == null || title.isNullOrEmpty()) return ""
        val disk = File(cacheDir, logoDiskFileName(logoCacheKey(title, year), tmdbConfigured))
        return if (disk.isFile && disk.length() > 256L) toCanonicalFileUri(disk) else ""
    }

    private fun isExistingFileUri(uriStr: String): Boolean {
        return try {
            val f = File(URI(uriStr))
            f.isFile && f.length() > 256L
        } catch (_: Throwable) {
            false
        }
    }

    // -------------------------------------------------------------------------
    // Pure Pixel-Level ClearLogo Inspection, Checkerboard QA, Auto-Trim, Dark-Ink
    // -------------------------------------------------------------------------

    @JvmStatic
    fun inspectClearLogoPixels(pixels: IntArray?, w: Int, h: Int): ClearLogoInspection {
        return KinoClearLogoAnalysisAndMatchSupport.inspectClearLogoPixels(pixels, w, h)
    }

    @JvmStatic
    fun detectCheckerboardPixels(pixels: IntArray?, w: Int, h: Int): Boolean {
        return KinoClearLogoAnalysisAndMatchSupport.detectCheckerboardPixels(pixels, w, h)
    }

    @JvmStatic
    fun isDarkInkPixels(pixels: IntArray?, w: Int, h: Int): Boolean {
        return KinoClearLogoAnalysisAndMatchSupport.isDarkInkPixels(pixels, w, h)
    }

    @JvmStatic
    fun isDarkInkBitmap(bmp: Bitmap?): Boolean {
        return bmp != null && java.lang.Boolean.TRUE == LOGO_DARK_INK[bmp]
    }

    @JvmStatic
    fun validateAndTrimClearLogo(decoded: Bitmap?): Bitmap? {
        if (decoded == null || decoded.isRecycled) return null
        val w = decoded.width
        val h = decoded.height
        if (w < MIN_LOGO_WIDTH || h < MIN_LOGO_HEIGHT) return null
        return try {
            val pixels = IntArray(w * h)
            decoded.getPixels(pixels, 0, w, 0, 0, w, h)
            val qa = inspectClearLogoPixels(pixels, w, h)
            if (!qa.valid) return null
            val result =
                if (qa.contentWidth == w && qa.contentHeight == h) {
                    decoded
                } else {
                    Bitmap.createBitmap(
                        decoded,
                        qa.trimLeft,
                        qa.trimTop,
                        qa.contentWidth,
                        qa.contentHeight,
                    )
                }
            LOGO_DARK_INK[result] = qa.darkInk
            result
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Tightly trims excess transparent margins from an already-trusted transparent logo bitmap
     * (e.g. TMDB or Emby ClearLogo) for flush left-edge alignment, without rejecting valid images.
     */
    @JvmStatic
    fun trimTransparentMarginsIfNeeded(decoded: Bitmap?): Bitmap? {
        if (decoded == null || decoded.isRecycled) return decoded
        val w = decoded.width
        val h = decoded.height
        if (w <= 0 || h <= 0 || w.toLong() * h > 2_000_000L) return decoded
        return try {
            val pixels = IntArray(w * h)
            decoded.getPixels(pixels, 0, w, 0, 0, w, h)
            val darkInk = isDarkInkPixels(pixels, w, h)
            LOGO_DARK_INK[decoded] = darkInk
            if (w < 32 || h < 16) return decoded
            var minX = w
            var minY = h
            var maxX = -1
            var maxY = -1
            for (y in 0 until h) {
                val row = y * w
                for (x in 0 until w) {
                    if (((pixels[row + x] ushr 24) and 0xff) > 24) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) return decoded
            val cw = maxX - minX + 1
            val ch = maxY - minY + 1
            if (cw < 24 || ch < 12) return decoded
            val trimPadX = minX + (w - 1 - maxX)
            val trimPadY = minY + (h - 1 - maxY)
            if (trimPadX <= 4 && trimPadY <= 4) return decoded
            val cropped = Bitmap.createBitmap(decoded, minX, minY, cw, ch)
            if (cropped != null && cropped !== decoded) {
                LOGO_DARK_INK[cropped] = darkInk
                cropped
            } else {
                decoded
            }
        } catch (_: Throwable) {
            decoded
        }
    }

    // -------------------------------------------------------------------------
    // Bing China Transparent PNG Candidate Parser (Pure JVM Testable)
    // -------------------------------------------------------------------------

    @JvmStatic
    fun isAllowedArtworkCdnHost(rawUrl: String?): Boolean {
        return KinoClearLogoAnalysisAndMatchSupport.isAllowedArtworkCdnHost(rawUrl)
    }

    @JvmStatic
    fun isPersonOrAvatarImageUrl(rawUrl: String?): Boolean {
        return KinoClearLogoAnalysisAndMatchSupport.isPersonOrAvatarImageUrl(rawUrl)
    }

    @JvmStatic
    fun normalizeCandidateImageUrl(rawUrl: String?): String {
        return KinoClearLogoAnalysisAndMatchSupport.normalizeCandidateImageUrl(rawUrl)
    }

    @JvmStatic
    @JvmOverloads
    fun parseBingClearLogoCandidates(
        html: String?,
        targetTitle: String?,
        allowEnglish: Boolean = false,
        simplifiedOnly: Boolean = false,
    ): List<String> {
        return KinoClearLogoAnalysisAndMatchSupport.parseBingClearLogoCandidates(
            html,
            targetTitle,
            allowEnglish,
            simplifiedOnly,
        )
    }

    @JvmStatic
    fun matchesClearLogoCaption(
        caption: String?,
        cleanTitle: String?,
        normTarget: String?,
        normBase: String?,
    ): Boolean {
        return KinoClearLogoAnalysisAndMatchSupport.matchesClearLogoCaption(
            caption,
            cleanTitle ?: "",
            normTarget ?: "",
            normBase ?: "",
            false,
        )
    }

    // -------------------------------------------------------------------------
    // Multi-Tier Async & Sync ClearLogo Resolution Engine
    // -------------------------------------------------------------------------

    @JvmStatic
    @JvmOverloads
    fun resolveClearLogoSync(
        ctx: Context?,
        siteKey: String?,
        item: Cms.Video?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>? = item?.aliases,
    ): String {
        if (ctx == null || cleanTitle.isNullOrBlank()) return ""
        if (item?.poster?.contains("fixture.test") == true) return ""

        // Tier 0a: Manual override from SeriesScrapeStore always wins
        if (item != null) {
            val ov =
                SeriesScrapeStore.load(
                    ctx,
                    siteKey ?: "",
                    item.id,
                    item.title,
                    cleanYear,
                )
            if (ov?.logoUrl != null && ov.logoUrl.trim().isNotEmpty()) {
                return ov.logoUrl.trim()
            }
        }

        // Instant memory / disk PNG cache check
        val cached = peekCachedLogoUrl(ctx, cleanTitle, cleanYear)
        if (cached.isNotEmpty()) return cached

        val cacheKey = logoCacheKey(cleanTitle, cleanYear)
        val flightKey = lookupKey(cleanTitle, cleanYear, likelyTvSeries, siteKey, item, altTitles)
        if (Thread.currentThread().isInterrupted) return ""
        if (isNegativeCached(flightKey)) {
            return previousSelection(ctx, siteKey, item, cleanTitle, cleanYear)
        }
        try {
            val resolved =
                LOGO_IN_FLIGHT.get(flightKey) {
                    resolveClearLogoUncached(
                        ctx.applicationContext,
                        item,
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        cacheKey,
                        flightKey,
                        siteKey,
                        altTitles,
                    )
                }
            if (!resolved.isNullOrEmpty()) return resolved
        } catch (_: Exception) {
        }
        return if (Thread.currentThread().isInterrupted) {
            ""
        } else {
            previousSelection(ctx, siteKey, item, cleanTitle, cleanYear)
        }
    }

    private fun previousSelection(
        ctx: Context,
        site: String?,
        item: Cms.Video?,
        title: String,
        year: String?,
    ): String {
        val saved =
            if (item == null) {
                ""
            } else {
                SeriesScrapeStore.previousScreenedLogo(ctx, site, item.id, title, year)
            }
        if (saved.isNotEmpty()) return saved
        return previousDiskLogo(
            ctx.cacheDir,
            title,
            year,
            TvTmdbArtworkClient.hasValidApiKey(ctx),
        )
    }

    @JvmStatic
    @JvmOverloads
    fun prewarmClearLogoAsync(
        a: MainActivity?,
        siteKey: String?,
        item: Cms.Video?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        altTitles: List<String>? = item?.aliases,
    ) {
        if (a == null || item == null || cleanTitle.isNullOrBlank()) return
        if (item.poster?.contains("fixture.test") == true) return
        val cached = peekCachedLogoUrl(a, cleanTitle, cleanYear)
        if (cached.isNotEmpty()) {
            if (peekCachedLogoBitmap(cached) == null) {
                ImageLoader.loadTransparentArtworkBitmap(
                    a,
                    cached,
                    a.dp(480f),
                    a.dp(96f),
                    a.generation,
                    0,
                    null,
                ) { bmp -> rememberCachedLogoBitmap(cached, bmp) }
            }
            return
        }
        if (isNegativeCached(
                lookupKey(cleanTitle, cleanYear, likelyTvSeries, siteKey, item, altTitles),
            )
        ) {
            return
        }
        val gen = a.generation
        LOGO_PREWARM_POOL.execute {
            if (gen != a.generation || a.isFinishing) return@execute
            val uri =
                resolveClearLogoSync(
                    a,
                    siteKey,
                    item,
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    altTitles,
                )
            if (isCurrentSelection(cleanTitle, cleanYear, uri) &&
                gen == a.generation &&
                !a.isFinishing
            ) {
                ImmersivePoster.mergeResolvedLogoIntoBundle(cleanTitle, cleanYear, uri)
            }
        }
    }

    private fun resolveClearLogoUncached(
        ctx: Context,
        item: Cms.Video?,
        cleanTitle: String,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        cacheKey: String,
        flightKey: String,
        siteKey: String?,
        altTitles: List<String>?,
    ): String {
        val recheck = peekCachedLogoUrl(ctx, cleanTitle, cleanYear)
        if (recheck.isNotEmpty()) return recheck
        if (isNegativeCached(flightKey)) return ""
        if (Thread.currentThread().isInterrupted) return ""
        val tmdbConfigured = TvTmdbArtworkClient.hasValidApiKey(ctx)
        var localizedWebTitle: String? = null

        // Tier 2 (Optional when TMDB Key configured): TMDB official images.logos
        if (tmdbConfigured) {
            val tmdb =
                TvTmdbArtworkClient.resolveArtwork(
                    ctx,
                    item,
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    altTitles,
                )
            if (tmdb != null) localizedWebTitle = tmdb.localizedWebLogoTitle
            if (tmdb != null && tmdb.hasLogo()) {
                val selected = loadSelectedLogo(ctx, tmdb.logoUrl)
                if (selected != null) {
                    return rememberSelection(
                        ctx,
                        siteKey,
                        item,
                        cleanTitle,
                        cleanYear,
                        cacheKey,
                        tmdb.logoUrl,
                        selected,
                        true,
                    )
                }
            }
        }

        // Public TMDB galleries carry the territory on the logo itself. Try the exact work before
        // relying on image-search captions. A null result means the gallery can be retried.
        val galleryUrl = findPreferredGalleryLogo(cleanTitle, cleanYear, likelyTvSeries)
        if (!galleryUrl.isNullOrEmpty()) {
            val logo = loadSelectedLogo(ctx, galleryUrl)
            if (logo != null) {
                return rememberSelection(
                    ctx,
                    siteKey,
                    item,
                    cleanTitle,
                    cleanYear,
                    cacheKey,
                    galleryUrl,
                    logo,
                    tmdbConfigured,
                )
            }
            // The official CDN can be temporarily unavailable. Permit another resolver pass.
        }
        if (Thread.currentThread().isInterrupted) return ""

        var queryBase = cleanTitle.trim()
        var allowEnglish = false
        if (!TvTmdbArtworkClient.containsCjk(TvTmdbArtworkClient.stripSeasonQualifier(queryBase))) {
            if (localizedWebTitle == null) {
                localizedWebTitle =
                    ImmersivePoster.localizedTitleForWebLogo(
                        item,
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                    )
            }
            if (localizedWebTitle.isNotEmpty()) {
                queryBase = localizedWebTitle
                allowEnglish = !TvTmdbArtworkClient.containsCjk(localizedWebTitle)
            }
        }
        val strippedSeason = TvTmdbArtworkClient.stripSeasonQualifier(queryBase)
        val primaryQuery =
            if (strippedSeason.isNotEmpty() && strippedSeason != queryBase) {
                strippedSeason
            } else {
                queryBase
            }

        val bingQueries =
            arrayOf(
                arrayOf(
                    "\"$primaryQuery\" 简体中文 片名 艺术字",
                    "+filterui:photo-transparent+filterui:aspect-wide",
                ),
                arrayOf(
                    "\"$primaryQuery" +
                        if (allowEnglish) "\" official title logo png" else "\" 中文片名 logo png",
                    "+filterui:photo-transparent",
                ),
            )

        // Fire both Bing transparent PNG queries concurrently while preserving tier-0 priority
        val queryFutures = ArrayList<Future<String?>>(bingQueries.size)
        for (qSpec in bingQueries) {
            queryFutures.add(
                LOGO_FETCH_POOL.submit<String?> { fetchBingImagesHtml(qSpec[0], qSpec[1], 1500) },
            )
        }
        val queryHtml = arrayOfNulls<String>(bingQueries.size)
        val queryDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1850L)
        for (i in queryFutures.indices) {
            if (Thread.currentThread().isInterrupted) break
            try {
                val remNs = Math.max(50_000_000L, queryDeadlineNs - System.nanoTime())
                queryHtml[i] = queryFutures[i].get(remNs, TimeUnit.NANOSECONDS)
            } catch (_: Throwable) {
                queryFutures[i].cancel(true)
            }
        }
        for (qf in queryFutures) {
            if (!qf.isDone) qf.cancel(true)
        }

        var anyDefinitiveSearchOk = false
        val triedCandidates = LinkedHashSet<String>()

        for (i in bingQueries.indices) {
            if (Thread.currentThread().isInterrupted) return ""
            val html = queryHtml[i] ?: continue
            anyDefinitiveSearchOk =
                anyDefinitiveSearchOk or KinoClearLogoAnalysisAndMatchSupport.hasBingCardAttrs(html)
            val candidates =
                parseBingClearLogoCandidates(html, primaryQuery, allowEnglish && i > 0, i == 0)
            val batch = ArrayList<String>(3)
            for (candUrl in candidates) {
                if (!triedCandidates.add(candUrl)) continue
                batch.add(candUrl)
                if (batch.size >= 3) break
            }
            if (batch.isEmpty()) continue

            val winner = downloadFirstValidWebLogoParallel(batch, 1450)
            if (winner != null && !winner.bitmap.isRecycled) {
                if (galleryUrl == null && i > 0) {
                    // Use a lower-priority result for this view while the official gallery is down.
                    LOGO_BITMAP_CACHE.put(winner.url, winner.bitmap)
                    return winner.url
                }
                return rememberSelection(
                    ctx,
                    siteKey,
                    item,
                    cleanTitle,
                    cleanYear,
                    cacheKey,
                    winner.url,
                    winner.bitmap,
                    false,
                )
            }
        }

        if (galleryUrl != null &&
            galleryUrl.isEmpty() &&
            triedCandidates.isEmpty() &&
            anyDefinitiveSearchOk &&
            !Thread.currentThread().isInterrupted
        ) {
            recordNegative(flightKey)
        }
        return ""
    }

    private class CandidateLogoResult(
        val url: String,
        val bitmap: Bitmap,
    )

    private fun downloadFirstValidWebLogoParallel(
        candidates: List<String>?,
        perReqTimeoutMs: Int,
    ): CandidateLogoResult? {
        if (candidates.isNullOrEmpty() || Thread.currentThread().isInterrupted) return null
        if (candidates.size == 1) {
            val u = candidates[0]
            val bmp = loadWebLogo(u, perReqTimeoutMs)
            return if (bmp != null) CandidateLogoResult(u, bmp) else null
        }
        val cs: CompletionService<CandidateLogoResult?> =
            ExecutorCompletionService(LOGO_FETCH_POOL)
        val futs = ArrayList<Future<CandidateLogoResult?>>(candidates.size)
        for (candUrl in candidates) {
            futs.add(
                cs.submit(
                    java.util.concurrent.Callable<CandidateLogoResult?> {
                        if (Thread.currentThread().isInterrupted) return@Callable null
                        val validated = loadWebLogo(candUrl, perReqTimeoutMs)
                        if (validated != null) CandidateLogoResult(candUrl, validated) else null
                    },
                ),
            )
        }
        var winner: CandidateLogoResult? = null
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(perReqTimeoutMs + 400L)
        try {
            for (i in futs.indices) {
                val remNs = deadlineNs - System.nanoTime()
                if (remNs <= 0L) break
                val done = cs.poll(remNs, TimeUnit.NANOSECONDS) ?: break
                try {
                    val res = done.get()
                    if (res != null && !res.bitmap.isRecycled) {
                        if (winner == null) {
                            winner = res
                            break
                        } else {
                            res.bitmap.recycle()
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            for (f in futs) {
                if (!f.isDone) {
                    f.cancel(true)
                } else if (winner != null) {
                    try {
                        val extra = f.get()
                        if (extra != null &&
                            extra !== winner &&
                            !extra.bitmap.isRecycled &&
                            extra.bitmap !== winner.bitmap
                        ) {
                            extra.bitmap.recycle()
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }
        return winner
    }

    private fun rememberSelection(
        ctx: Context,
        site: String?,
        item: Cms.Video?,
        title: String,
        year: String?,
        cacheKey: String,
        url: String,
        logo: Bitmap,
        tmdb: Boolean,
    ): String {
        if (Thread.currentThread().isInterrupted) return ""
        if (item != null) {
            SeriesScrapeStore.confirmResolvedLogo(ctx, site, item.id, title, year, url)
        }
        val file = persistTrimmedLogoPng(ctx, cacheKey, logo, tmdb)
        val uri = file.ifEmpty { url }
        LOGO_BITMAP_CACHE.put(uri, logo)
        LOGO_URI_CACHE.put(cacheKey, uri)
        return uri
    }

    @JvmStatic
    fun findPreferredGalleryLogo(title: String?, year: String?, series: Boolean): String? {
        val candidate = TvPublicLogoGallery.findCandidate(title, year, series) ?: return null
        if (candidate.url.isEmpty() || candidate.simplified) return candidate.url
        val simplified = probeSimplifiedLogo(title)
        return simplified.ifEmpty { candidate.url }
    }

    @JvmStatic
    fun probeSimplifiedLogo(title: String?): String {
        if (title.isNullOrBlank() || Thread.currentThread().isInterrupted) return ""
        val query = TvTmdbArtworkClient.stripSeasonQualifier(title)
        val html =
            fetchBingImagesHtml(
                "\"$query\" 简体中文片名 logo",
                "+filterui:photo-transparent",
                1200,
            )
        val candidates = parseBingClearLogoCandidates(html, query, false, true)
        for (i in 0 until Math.min(2, candidates.size)) {
            if (Thread.currentThread().isInterrupted) break
            val url = candidates[i]
            val logo = loadWebLogo(url, 1000)
            if (logo != null) {
                rememberCachedLogoBitmap(url, logo)
                return url
            }
        }
        return ""
    }

    private fun loadWebLogo(url: String, timeout: Int): Bitmap? {
        val decoded = decodeArgb8888Bounded(downloadLogoBytes(url, timeout), 960, 360) ?: return null
        val validated = validateAndTrimClearLogo(decoded)
        if (validated !== decoded) decoded.recycle()
        return validated
    }

    private fun loadSelectedLogo(ctx: Context, url: String): Bitmap? {
        peekCachedLogoBitmap(url)?.let { return it }
        val decoded =
            decodeArgb8888Bounded(
                TvTmdbArtworkClient.fetchImageBytes(ctx, url, 2200, 2800),
                1080,
                360,
            ) ?: return null
        val trimmed = trimTransparentMarginsIfNeeded(decoded)
        if (trimmed !== decoded) decoded.recycle()
        return trimmed
    }

    private fun decodeArgb8888Bounded(bytes: ByteArray?, maxW: Int, maxH: Int): Bitmap? {
        if (bytes == null || bytes.size < 128 || bytes.size > MAX_LOGO_BYTES) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while ((bounds.outWidth / (sample * 2)) >= maxW &&
                (bounds.outHeight / (sample * 2)) >= maxH
            ) {
                sample *= 2
            }
            val opts =
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inScaled = false
                }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun persistTrimmedLogoPng(
        ctx: Context?,
        cacheKey: String,
        bmp: Bitmap?,
        tmdbConfigured: Boolean,
    ): String {
        if (ctx == null || bmp == null || bmp.isRecycled) return ""
        val cacheDir =
            try {
                ctx.cacheDir
            } catch (_: Throwable) {
                null
            } ?: return ""
        val target = File(cacheDir, logoDiskFileName(cacheKey, tmdbConfigured))
        val tmp = File(cacheDir, "${target.name}.tmp")
        try {
            FileOutputStream(tmp).use { fos ->
                if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                    tmp.delete()
                    return ""
                }
                fos.flush()
            }
        } catch (_: Throwable) {
            tmp.delete()
            return ""
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.delete()
            return ""
        }
        return toCanonicalFileUri(target)
    }

    private fun fetchBingImagesHtml(query: String, qft: String, timeoutMs: Int): String? {
        if (Thread.currentThread().isInterrupted) return null
        return try {
            val urlStr =
                "https://cn.bing.com/images/async?q=" +
                    URLEncoder.encode(query, "UTF-8") +
                    "&first=1&count=20&qft=" +
                    URLEncoder.encode(qft, "UTF-8")
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = DESKTOP_CHROME_UA
            headers["Referer"] = "https://cn.bing.com/"
            headers["Accept"] = "text/html,application/xhtml+xml,*/*;q=0.8"
            headers["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.8"
            TvArtworkHttp.getText(urlStr, headers, timeoutMs, timeoutMs, 1024 * 1024)
        } catch (_: Throwable) {
            null
        }
    }

    private fun downloadLogoBytes(urlStr: String?, timeoutMs: Int): ByteArray? {
        if (urlStr.isNullOrBlank() || Thread.currentThread().isInterrupted) return null
        var currentUrl = normalizeCandidateImageUrl(urlStr)
        if (TvArtworkHttp.canUsePooledClient(currentUrl)) {
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = DESKTOP_CHROME_UA
            headers["Accept"] = "image/png,image/webp,*/*;q=0.8"
            val ref = ImageLoader.defaultArtworkReferer(currentUrl)
            if (ref.isNotEmpty()) headers["Referer"] = ref
            val pooled =
                TvArtworkHttp.getBytes(currentUrl, headers, timeoutMs, timeoutMs, MAX_LOGO_BYTES)
            if (pooled != null && pooled.size >= 128) return pooled
        }
        for (hop in 0 until 3) {
            var conn: HttpURLConnection? = null
            try {
                val u = URL(currentUrl)
                val useDoh = TvTmdbArtworkClient.shouldUseDohForHost(u.host)
                conn =
                    if (useDoh) {
                        TvTmdbArtworkClient.openDohConnection(u, true, timeoutMs, timeoutMs)
                    } else {
                        ProxyAddress.openHttpConnection(u)
                    }
                RequestScope.attach(conn)
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", DESKTOP_CHROME_UA)
                conn.setRequestProperty("Accept", "image/png,image/webp,*/*;q=0.8")
                ImageLoader.applyArtworkHeaders(conn, currentUrl, emptyMap())
                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val loc = conn.getHeaderField("Location")
                    if (loc.isNullOrBlank()) return null
                    currentUrl = URL(u, loc.trim()).toString()
                    continue
                }
                if (code < 200 || code >= 300) return null
                conn.inputStream.use { input ->
                    ByteArrayOutputStream().use { out ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n == -1) break
                            if (Thread.currentThread().isInterrupted) return null
                            if (out.size() + n > MAX_LOGO_BYTES) return null
                            out.write(buf, 0, n)
                        }
                        return out.toByteArray()
                    }
                }
            } catch (_: Throwable) {
                return null
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn)
                    conn.disconnect()
                }
            }
        }
        return null
    }

    private fun extractFourDigitYear(raw: String?): String {
        return KinoScraperTextNormalizer.extractFourDigitYear(raw)
    }
}
