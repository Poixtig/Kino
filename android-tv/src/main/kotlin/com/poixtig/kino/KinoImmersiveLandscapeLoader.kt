// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoAppHost

import android.graphics.Bitmap
import android.widget.ImageView

/**
 * Extracted from [ImmersivePoster] (Phase Z):
 * Official landscape artwork prewarming, asynchronous ClearLogo backfill,
 * and hero/detail wide-bitmap loading with lifecycle, recycled-bitmap,
 * and executor-rejection guards.
 */
object KinoImmersiveLandscapeLoader {

    private fun isStillValid(
        a: KinoAppHost,
        generation: Int,
        requestSeq: IntArray?,
        token: Int,
        detailOwner: ImmersivePoster? = null,
    ): Boolean {
        if (generation != a.hostGeneration || !a.isHostAlive()) return false
        if (requestSeq != null && requestSeq.isNotEmpty() && token != requestSeq[0]) return false
        if (detailOwner != null && token != detailOwner.hdRevision) return false
        return true
    }

    @JvmStatic
    fun prewarmArtworkAndLogo(
        a: KinoAppHost?,
        item: Cms.Video?,
        viewWidthPx: Int,
        viewHeightPx: Int,
    ) {
        if (a == null || item == null) return
        val rawTitle = item.title?.trim().orEmpty()
        if (rawTitle.isEmpty()) return
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(item.title)
        val cleanYear = ImmersivePoster.extractFourDigitYear(item.year)
        val likelyTvSeries = "电影" != item.tag
        if (ImmersivePoster.hasWideBackdropInCache(item)) {
            val b = ImmersivePoster.peekResolvedArtwork(a.asActivity(), item)
            if (b != null && !b.logoUrl.isNullOrEmpty()) {
                ImageLoader.loadTransparentArtworkBitmap(
                    a,
                    b.logoUrl,
                    a.dpPx(480f),
                    a.dpPx(96f),
                    a.hostGeneration,
                    0,
                    null,
                ) { bmp -> TvClearLogoResolver.rememberCachedLogoBitmap(b.logoUrl, bmp) }
            } else if (!cleanTitle.isNullOrEmpty()) {
                TvClearLogoResolver.prewarmClearLogoAsync(
                    a, "", item, cleanTitle, cleanYear, likelyTvSeries
                )
            }
            return
        }
        if (!cleanTitle.isNullOrEmpty()) {
            TvClearLogoResolver.prewarmClearLogoAsync(
                a, "", item, cleanTitle, cleanYear, likelyTvSeries
            )
        }
        loadOfficialLandscapeInto(a, item, null, null, viewWidthPx, viewHeightPx, null)
    }

    @JvmStatic
    fun launchAsyncClearLogoBackfill(
        a: KinoAppHost?,
        item: Cms.Video?,
        siteKey: String?,
        cleanTitle: String?,
        cleanYear: String?,
        likelyTvSeries: Boolean,
        generation: Int,
        requestSeq: IntArray?,
        token: Int,
        heroCallback: ImmersivePoster.HeroArtworkCallback?,
        directLogoListener: ImmersivePoster.LogoListener?,
        detailOwner: ImmersivePoster?,
        altTitles: List<String>? = null,
    ) {
        if (a == null || cleanTitle.isNullOrEmpty()) return
        if (item?.poster?.contains("fixture.test") == true) return
        val safeSiteKey = siteKey.orEmpty()
        val safeYear = cleanYear.orEmpty()
        if (heroCallback == null && directLogoListener == null) {
            TvClearLogoResolver.prewarmClearLogoAsync(
                a, safeSiteKey, item, cleanTitle, safeYear, likelyTvSeries, altTitles
            )
            return
        }
        try {
            TvClearLogoResolver.LOGO_POOL.execute {
                if (!isStillValid(a, generation, requestSeq, token, detailOwner)) return@execute
                val logoUri = TvClearLogoResolver.resolveClearLogoSync(
                    a.asActivity(),
                    safeSiteKey,
                    item,
                    cleanTitle,
                    safeYear,
                    likelyTvSeries,
                    altTitles,
                )
                if (logoUri.isNullOrEmpty()) return@execute
                if (TvClearLogoResolver.isCurrentSelection(cleanTitle, safeYear, logoUri)) {
                    ImmersivePoster.mergeResolvedLogoIntoBundle(cleanTitle, safeYear, logoUri)
                }
                a.uiHandler.post {
                    if (!isStillValid(a, generation, requestSeq, token, detailOwner)) return@post
                    heroCallback?.onHeroLogo(logoUri)
                    directLogoListener?.onLogoResolved(logoUri)
                }
            }
        } catch (_: Throwable) {
            // Pool shutting down or saturated during teardown; safe to drop optional logo backfill.
        }
    }

    @JvmStatic
    fun loadOfficialLandscapeInto(
        a: KinoAppHost?,
        item: Cms.Video?,
        target: ImageView?,
        requestSeq: IntArray?,
        viewWidthPx: Int,
        viewHeightPx: Int,
        colorsCallback: ImmersivePoster.HeroColorsCallback?,
    ) {
        val preAssigned = if (requestSeq != null && requestSeq.isNotEmpty()) ++requestSeq[0] else 0
        loadOfficialLandscapeInto(
            a,
            item,
            target,
            requestSeq,
            preAssigned,
            viewWidthPx,
            viewHeightPx,
            colorsCallback,
        )
    }

    @JvmStatic
    fun loadOfficialLandscapeInto(
        a: KinoAppHost?,
        item: Cms.Video?,
        target: ImageView?,
        requestSeq: IntArray?,
        preAssignedToken: Int,
        viewWidthPx: Int,
        viewHeightPx: Int,
        colorsCallback: ImmersivePoster.HeroColorsCallback?,
    ) {
        if (a == null || item == null) return
        val token = preAssignedToken
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(item.title)
        if (cleanTitle.isNullOrEmpty()) return
        if (item.poster?.contains("fixture.test") == true) return
        ImmersivePoster.prewarmDiskIndexAsync(a.asActivity())

        val cleanYear = ImmersivePoster.extractFourDigitYear(item.year).orEmpty()
        val cacheKey = ImmersivePoster.wideCacheKey(cleanTitle, cleanYear)
        val artCb = colorsCallback as? ImmersivePoster.HeroArtworkCallback

        val generation = a.hostGeneration
        val likelyTvSeries = "电影" != item.tag

        var memWide: Bitmap? = ImmersivePoster.WIDE_MEM_CACHE.get(cacheKey)
        if ((memWide == null || memWide.isRecycled) && cleanYear.isNotEmpty()) {
            memWide = ImmersivePoster.WIDE_MEM_CACHE.get(ImmersivePoster.wideCacheKey(cleanTitle, ""))
        }
        val memBundle = ImmersivePoster.peekResolvedArtwork(a.asActivity(), item)
        if (target != null && memWide != null && !memWide.isRecycled) {
            ImmersivePoster.activeHeroFuture?.cancel(false)
            ImmersivePoster.activeHeroFuture = null
            target.tag = null
            target.setImageBitmap(memWide)
            ImmersivePoster.improveCuratedHeroAfterDisplay(
                a,
                item,
                target,
                requestSeq,
                token,
                generation,
                viewWidthPx,
                viewHeightPx,
                memWide,
                cacheKey,
                colorsCallback,
            )
            if (colorsCallback != null) {
                val c0 = if (memBundle != null && memBundle.leftColor != 0) {
                    memBundle.leftColor
                } else {
                    HomeAmbient.sample(memWide, 0)
                }
                val c1 = if (memBundle != null && memBundle.rightColor != 0) {
                    memBundle.rightColor
                } else {
                    HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(memWide, 1))
                }
                colorsCallback.onHeroColors(c0, c1)
            }
            var memLogo = memBundle?.logoUrl.orEmpty()
            if (memLogo.isEmpty()) {
                memLogo = TvClearLogoResolver.peekCachedLogoUrl(a.asActivity(), cleanTitle, cleanYear).orEmpty()
            }
            if (memLogo.isNotEmpty()) {
                artCb?.onHeroLogo(memLogo)
            } else {
                // Never lock out empty logoUrl on WIDE_MEM_CACHE hit: backfill independently
                launchAsyncClearLogoBackfill(
                    a,
                    item,
                    "",
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    generation,
                    requestSeq,
                    token,
                    artCb,
                    null,
                    null,
                )
            }
            return
        }

        val interactiveHero = target != null && requestSeq != null
        if (interactiveHero) {
            ImmersivePoster.activeHeroFuture?.cancel(false)
        }
        // Fast-path: deliver disk/RAM cached ClearLogo immediately before backdrop network race!
        val preCachedLogo = if (artCb != null) {
            val bundleLogo = memBundle?.logoUrl.orEmpty()
            if (bundleLogo.isNotEmpty()) {
                bundleLogo
            } else {
                TvClearLogoResolver.peekCachedLogoUrl(a.asActivity(), cleanTitle, cleanYear).orEmpty()
            }
        } else {
            ""
        }
        if (preCachedLogo.isNotEmpty() && artCb != null) {
            artCb.onHeroLogo(preCachedLogo)
        } else if (artCb != null && !TvTmdbArtworkClient.hasValidApiKey(a.asActivity())) {
            // Without TMDB key, start ClearLogo search in parallel instead of waiting for backdrop race
            launchAsyncClearLogoBackfill(
                a,
                item,
                "",
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                generation,
                requestSeq,
                token,
                artCb,
                null,
                null,
            )
        }

        val earlyHeroLogoCb: ImmersivePoster.LogoListener? = if (artCb == null) {
            null
        } else {
            ImmersivePoster.LogoListener { earlyUrl ->
                if (earlyUrl.isNullOrEmpty()) return@LogoListener
                a.uiHandler.post {
                    if (isStillValid(a, generation, requestSeq, token)) {
                        artCb.onHeroLogo(earlyUrl)
                    }
                }
            }
        }

        val task = Runnable {
            if (!isStillValid(a, generation, requestSeq, token) || Thread.currentThread().isInterrupted) {
                return@Runnable
            }
            try {
                val res = ImmersivePoster.resolveWideBitmapAndBundle(
                    a,
                    item,
                    "",
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    earlyHeroLogoCb,
                )
                if (res == null || res.wide == null || res.wide.isRecycled) {
                    val logoOnly = res?.logoUrl.orEmpty()
                    if (artCb != null && logoOnly.isNotEmpty()) {
                        a.uiHandler.post {
                            if (isStillValid(a, generation, requestSeq, token)) {
                                artCb.onHeroLogo(logoOnly)
                            }
                        }
                    } else if (target != null && artCb != null) {
                        launchAsyncClearLogoBackfill(
                            a,
                            item,
                            "",
                            cleanTitle,
                            cleanYear,
                            likelyTvSeries,
                            generation,
                            requestSeq,
                            token,
                            artCb,
                            null,
                            null,
                        )
                    }
                    return@Runnable
                }
                if (target == null) {
                    val resLogo = res.logoUrl.orEmpty()
                    if (resLogo.isNotEmpty()) {
                        ImageLoader.loadTransparentArtworkBitmap(
                            a,
                            resLogo,
                            a.dpPx(480f),
                            a.dpPx(96f),
                            generation,
                            0,
                            null,
                        ) { bmp -> TvClearLogoResolver.rememberCachedLogoBitmap(resLogo, bmp) }
                    } else {
                        TvClearLogoResolver.prewarmClearLogoAsync(
                            a, "", item, cleanTitle, cleanYear, likelyTvSeries
                        )
                    }
                    return@Runnable
                }
                if (!isStillValid(a, generation, requestSeq, token) || Thread.currentThread().isInterrupted) {
                    return@Runnable
                }
                val wideBmp = res.wide
                val c0 = res.leftColor
                val c1 = res.rightColor
                val resolvedLogo = res.logoUrl.orEmpty()
                a.uiHandler.post {
                    if (!isStillValid(a, generation, requestSeq, token) || wideBmp.isRecycled) {
                        return@post
                    }
                    target.tag = null
                    target.setImageBitmap(wideBmp)
                    ImmersivePoster.improveCuratedHeroAfterDisplay(
                        a,
                        item,
                        target,
                        requestSeq,
                        token,
                        generation,
                        viewWidthPx,
                        viewHeightPx,
                        wideBmp,
                        cacheKey,
                        colorsCallback,
                    )
                    colorsCallback?.onHeroColors(c0, c1)
                    if (artCb != null && resolvedLogo.isNotEmpty()) {
                        artCb.onHeroLogo(resolvedLogo)
                    }
                }
                if (resolvedLogo.isEmpty() && artCb != null) {
                    launchAsyncClearLogoBackfill(
                        a,
                        item,
                        "",
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        generation,
                        requestSeq,
                        token,
                        artCb,
                        null,
                        null,
                    )
                }
            } catch (_: Throwable) {
                // Best-effort landscape artwork load; UI stays on fallback poster.
            }
        }

        try {
            when {
                interactiveHero -> ImmersivePoster.activeHeroFuture = ImmersivePoster.HERO_POOL.submit(task)
                target == null -> ImmersivePoster.PREWARM_POOL.execute(task)
                else -> ImmersivePoster.HD_POOL.execute(task)
            }
        } catch (_: Throwable) {
            // Executor rejected during teardown; safe to ignore.
        }
    }
}
