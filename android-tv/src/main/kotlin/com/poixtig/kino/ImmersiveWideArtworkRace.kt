// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context

import android.graphics.Bitmap
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max

/**
 * Multi-source parallel wide-backdrop racing, Emby/override prioritization, and TMDB/Douban/Bing
 * artwork download pipeline extracted from [ImmersivePoster].
 */
internal object ImmersiveWideArtworkRace {

    @JvmStatic
    fun mergeArtworkAltTitles(item: Cms.Video?, explicitAlts: List<String>?): List<String> {
        val out = LinkedHashSet<String>()
        if (explicitAlts != null) {
            for (s in explicitAlts) {
                val trimmed = s?.trim()
                if (!trimmed.isNullOrEmpty()) out.add(trimmed)
            }
        }
        val fromItem = ImmersivePoster.collectArtworkAltTitles(item, null)
        if (fromItem.isNotEmpty()) out.addAll(fromItem)
        return if (out.isEmpty()) emptyList() else ArrayList(out)
    }

    @JvmStatic
    fun resolveWideUncached(
        a: Context,
        item: Cms.Video?,
        cleanTitle: String,
        cleanYear: String,
        likelyTvSeries: Boolean,
        cacheKey: String,
        fileName: String,
        diskFile: File,
        embyUrls: Array<String>?,
        overrideBackdrop: String?,
        overrideLogo: String?,
        earlyLogoListener: ImmersivePoster.LogoListener?,
        altTitles: List<String>?,
    ): ImmersivePoster.ResolvedWideResult? {
        var resolvedLogo = overrideLogo ?: ""
        var resolvedBackdrop = overrideBackdrop ?: ""

        val recheckBundle = ImmersivePoster.ARTWORK_BUNDLE_CACHE[cacheKey]
        val recheckAllowed =
            resolvedBackdrop.isEmpty() ||
                (recheckBundle != null && resolvedBackdrop == recheckBundle.backdropUrl)
        val memRecheck = if (recheckAllowed) ImmersivePoster.WIDE_MEM_CACHE[cacheKey] else null
        if (memRecheck != null && !memRecheck.isRecycled) {
            if (recheckBundle != null) {
                val effLogo = when {
                    resolvedLogo.isNotEmpty() -> resolvedLogo
                    recheckBundle.logoUrl.isNotEmpty() -> recheckBundle.logoUrl
                    else -> TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear)
                }
                return ImmersivePoster.ResolvedWideResult(
                    memRecheck,
                    recheckBundle.backdropUrl,
                    effLogo,
                    recheckBundle.leftColor,
                    recheckBundle.rightColor,
                )
            }
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear)
            }
            val c0 = HomeAmbient.sample(memRecheck, 0)
            val c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(memRecheck, 1))
            return ImmersivePoster.ResolvedWideResult(
                memRecheck,
                resolvedBackdrop,
                resolvedLogo,
                c0,
                c1,
            )
        }

        // Keep an explicit binding's backdrop ahead of the media server's backdrop.
        val directHit = ImmersivePoster.resolveOverrideOrEmby<Bitmap>(
            resolvedBackdrop,
            resolvedLogo,
            embyUrls,
            { url -> ImmersiveMetadataScraper.downloadImageBytes(a, url, 2400) },
            { url -> TvTmdbArtworkClient.fetchImageBytes(a, url, 2000, 2400) },
            ImmersivePoster::decodeWideBytes,
        )
        if (directHit != null && directHit.wide != null && !directHit.wide.isRecycled) {
            ImmersivePoster.writeFileBytesAtomically(diskFile, directHit.bytes)
            ImmersivePoster.WIDE_DISK_INDEX[fileName] = true
            ImmersivePoster.WIDE_MEM_CACHE.put(cacheKey, directHit.wide)
            resolvedBackdrop = directHit.backdropUrl
            resolvedLogo = directHit.logoUrl
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear)
            }
            if (resolvedLogo.isEmpty() && TvTmdbArtworkClient.hasValidApiKey(a)) {
                val tmdb = TvTmdbArtworkClient.resolveArtwork(
                    a,
                    item,
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    altTitles,
                )
                if (tmdb != null && tmdb.hasLogo()) {
                    resolvedLogo = tmdb.logoUrl
                    TvClearLogoResolver.rememberExternalLogoUrl(cleanTitle, cleanYear, resolvedLogo)
                }
            }
            val c0 = HomeAmbient.sample(directHit.wide, 0)
            val c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(directHit.wide, 1))
            ImmersivePoster.putArtworkBundle(
                cacheKey,
                ImmersivePoster.ArtworkBundle(
                    resolvedBackdrop,
                    resolvedLogo,
                    c0,
                    c1,
                    System.currentTimeMillis(),
                ),
                a,
                true,
            )
            return ImmersivePoster.ResolvedWideResult(
                directHit.wide,
                resolvedBackdrop,
                resolvedLogo,
                c0,
                c1,
            )
        }

        // Tier 1 + Tier 3 Concurrent Race:
        // Race item.backdrop IN PARALLEL with TMDB (when key configured) + Douban (W/R) + Bilibili
        // PGC so a slow or portrait-rejected item.backdrop never stalls Douban/Bilibili!
        val hasTmdbKey = TvTmdbArtworkClient.hasValidApiKey(a)
        val itemBackdrop = if (item?.backdrop != null) {
            TvCuratedHome.normalizeDoubanImageUrl(item.backdrop, true)
        } else {
            ""
        }
        val validItemBackdrop =
            itemBackdrop.isNotEmpty() &&
                Cms.isHttp(itemBackdrop) &&
                !TvClearLogoResolver.isPersonOrAvatarImageUrl(itemBackdrop)

        val directDoubanId = ImmersivePoster.extractDirectDoubanId(item)
        val race = ExecutorCompletionService<CandidateWideHit?>(ImmersivePoster.RACE_POOL)
        val futures = ArrayList<Future<CandidateWideHit?>>(5)

        val earlyTmdbLogo = AtomicReference("")
        var tmdbFuture: Future<CandidateWideHit?>? = null
        if (hasTmdbKey) {
            try {
                tmdbFuture = race.submit(
                    Callable {
                        val tmdb = TvTmdbArtworkClient.resolveArtwork(
                            a,
                            item,
                            cleanTitle,
                            cleanYear,
                            likelyTvSeries,
                            altTitles,
                        ) ?: return@Callable null
                        if (tmdb.hasLogo()) {
                            earlyTmdbLogo.compareAndSet("", tmdb.logoUrl)
                            TvClearLogoResolver.rememberExternalLogoUrl(
                                cleanTitle,
                                cleanYear,
                                tmdb.logoUrl,
                            )
                            TvClearLogoResolver.cacheExternalLogoAsync(
                                a,
                                cleanTitle,
                                cleanYear,
                                tmdb.logoUrl,
                            )
                            earlyLogoListener?.onLogoResolved(tmdb.logoUrl)
                        }
                        val tmdbTag = if (!tmdb.tmdbId.isNullOrEmpty()) {
                            "tmdb:${tmdb.tmdbId}"
                        } else {
                            "tmdb"
                        }
                        val tmdbImgUrl =
                            if (tmdb.hasBackdrop()) tmdb.backdropUrl else tmdb.seasonPosterUrl
                        if (tmdbImgUrl.isNotEmpty()) {
                            var data = TvTmdbArtworkClient.fetchImageBytes(a, tmdbImgUrl, 2400, 3000)
                            var bmp = ImmersivePoster.decodeWideBytes(data)
                            if (bmp == null && !Thread.currentThread().isInterrupted) {
                                // One tolerant retry on the verified TMDB image (and original URL
                                // if different) so TMDB backdrop stays paired with TMDB ClearLogo.
                                val retryUrl =
                                    if (tmdb.backdropOriginalUrl.isNotEmpty() &&
                                        tmdb.backdropOriginalUrl != tmdbImgUrl
                                    ) {
                                        tmdb.backdropOriginalUrl
                                    } else {
                                        tmdbImgUrl
                                    }
                                data = TvTmdbArtworkClient.fetchImageBytes(a, retryUrl, 3200, 4500)
                                bmp = ImmersivePoster.decodeWideBytes(data)
                            }
                            if (bmp != null) {
                                return@Callable CandidateWideHit(
                                    1,
                                    tmdbImgUrl,
                                    tmdb.logoUrl,
                                    data,
                                    bmp,
                                    tmdbTag,
                                )
                            }
                        }
                        if (tmdb.hasLogo()) {
                            return@Callable CandidateWideHit(1, "", tmdb.logoUrl, null, null, tmdbTag)
                        }
                        null
                    },
                )
                futures.add(tmdbFuture)
            } catch (_: RejectedExecutionException) {
                tmdbFuture = null
            }
        }

        // Direct TMDB binding: when TMDB key is available, resolve TMDB synchronously first
        // so Douban/item.backdrop never flash first and jump to TMDB afterward.
        var bestWideHit: CandidateWideHit? = null
        if (hasTmdbKey && tmdbFuture != null) {
            try {
                val tmdbHit = tmdbFuture.get(5500L, TimeUnit.MILLISECONDS)
                if (tmdbHit != null) {
                    if (tmdbHit.logoUrl.isNotEmpty() && resolvedLogo.isEmpty()) {
                        resolvedLogo = tmdbHit.logoUrl
                    }
                    if (tmdbHit.wide != null && !tmdbHit.wide.isRecycled) {
                        bestWideHit = tmdbHit
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: Exception) {
            }
        }

        if (bestWideHit == null && validItemBackdrop) {
            val directBdUrl = itemBackdrop
            val directPrio = if (hasTmdbKey) 2 else 1
            try {
                futures.add(
                    race.submit(
                        Callable {
                            val data = ImmersiveMetadataScraper.downloadImageBytes(a, directBdUrl, 1900)
                            val bmp = ImmersivePoster.decodeWideBytes(data)
                            if (bmp != null) {
                                CandidateWideHit(directPrio, directBdUrl, "", data, bmp)
                            } else {
                                null
                            }
                        },
                    ),
                )
            } catch (_: RejectedExecutionException) {
            }
        }

        if (bestWideHit == null) {
            // Way A: Douban official W/R (direct ID skips subject_suggest; W/R probed in parallel!)
            try {
                futures.add(
                    race.submit(
                        Callable {
                            val cands = LinkedHashSet<String>()
                            if (directDoubanId.isNotEmpty()) {
                                ImmersiveMetadataScraper.collectDoubanOfficialPhotosById(
                                    directDoubanId,
                                    likelyTvSeries,
                                    cands,
                                )
                            } else {
                                ImmersiveMetadataScraper.collectVerifiedDoubanOfficialLandscape(
                                    cleanTitle,
                                    cleanYear,
                                    item?.actor ?: "",
                                    item?.director ?: "",
                                    likelyTvSeries,
                                    cands,
                                )
                            }
                            downloadFirstValidWideParallel(a, cands, 2, 1600, 3)
                        },
                    ),
                )
            } catch (_: RejectedExecutionException) {
            }

            // Way B: Bilibili PGC horizontal_cover
            try {
                futures.add(
                    race.submit(
                        Callable {
                            val cands = LinkedHashSet<String>()
                            ImmersiveMetadataScraper.collectVerifiedBilibiliHorizontalCovers(
                                cleanTitle,
                                cleanYear,
                                cands,
                            )
                            downloadFirstValidWideParallel(a, cands, 3, 1600, 2)
                        },
                    ),
                )
            } catch (_: RejectedExecutionException) {
            }
        }

        val raceBudgetMs = if (hasTmdbKey) 1800L else 2100L
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(raceBudgetMs)
        try {
            for (i in 0 until futures.size) {
                val remNs = deadlineNs - System.nanoTime()
                if (remNs <= 0L) break
                val done = race.poll(remNs, TimeUnit.NANOSECONDS) ?: break
                try {
                    val hit = done.get()
                    if (hit != null) {
                        if (hit.logoUrl.isNotEmpty() && resolvedLogo.isEmpty()) {
                            resolvedLogo = hit.logoUrl
                        }
                        if (hit.wide != null && !hit.wide.isRecycled) {
                            val curBest = bestWideHit
                            if (curBest == null) {
                                bestWideHit = hit
                            } else if (hit.priority < curBest.priority) {
                                if (curBest.wide != null &&
                                    !curBest.wide.isRecycled &&
                                    curBest.wide != hit.wide
                                ) {
                                    curBest.wide.recycle()
                                }
                                bestWideHit = hit
                            } else if (hit.wide != curBest.wide) {
                                hit.wide.recycle()
                            }
                        }
                    }
                    if (resolvedLogo.isEmpty()) {
                        val earlyLogo = earlyTmdbLogo.get()
                        if (!earlyLogo.isNullOrEmpty()) {
                            resolvedLogo = earlyLogo
                        }
                    }
                    val curBest = bestWideHit
                    if (curBest != null &&
                        (!hasTmdbKey ||
                            curBest.priority == 1 ||
                            (tmdbFuture != null && tmdbFuture.isDone))
                    ) {
                        break
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            for (f in futures) {
                f.cancel(f != tmdbFuture)
            }
        }
        if (resolvedLogo.isEmpty()) {
            val earlyLogo = earlyTmdbLogo.get()
            if (!earlyLogo.isNullOrEmpty()) {
                resolvedLogo = earlyLogo
            }
        }

        // 1-hop Douban->TMDB cross-title bridge: when Chinese title alone missed TMDB backdrop or
        // ClearLogo, reuse Douban's verified foreign/original subTitle to query TMDB once.
        if (hasTmdbKey &&
            (bestWideHit == null || resolvedLogo.isEmpty()) &&
            !Thread.currentThread().isInterrupted
        ) {
            val doubanAlts = ArrayList<String>()
            val alreadyTried = LinkedHashSet<String>()
            if (altTitles != null) alreadyTried.addAll(altTitles)
            val dbCands = ImmersiveMetadataScraper.findVerifiedDoubanSubjects(cleanTitle, cleanYear)
            for (cand in dbCands) {
                if (cand != null && cand.subTitle.isNotEmpty() && alreadyTried.add(cand.subTitle)) {
                    doubanAlts.add(cand.subTitle)
                    if (doubanAlts.size >= 2) break
                }
            }
            if (doubanAlts.isNotEmpty()) {
                val tmdbAlt = TvTmdbArtworkClient.resolveArtwork(
                    a,
                    item,
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    doubanAlts,
                )
                if (tmdbAlt != null) {
                    if (resolvedLogo.isEmpty() && tmdbAlt.hasLogo()) {
                        resolvedLogo = tmdbAlt.logoUrl
                        TvClearLogoResolver.rememberExternalLogoUrl(cleanTitle, cleanYear, resolvedLogo)
                        TvClearLogoResolver.cacheExternalLogoAsync(
                            a,
                            cleanTitle,
                            cleanYear,
                            resolvedLogo,
                        )
                        earlyLogoListener?.onLogoResolved(resolvedLogo)
                    }
                    if ((bestWideHit == null || bestWideHit.priority > 1) && tmdbAlt.hasBackdrop()) {
                        val data = TvTmdbArtworkClient.fetchImageBytes(
                            a,
                            tmdbAlt.backdropUrl,
                            2400,
                            3000,
                        )
                        val bmp = ImmersivePoster.decodeWideBytes(data)
                        if (bmp != null) {
                            val prev = bestWideHit
                            if (prev != null && prev.wide != null && !prev.wide.isRecycled) {
                                prev.wide.recycle()
                            }
                            val altTag = if (!tmdbAlt.tmdbId.isNullOrEmpty()) {
                                "tmdb:${tmdbAlt.tmdbId}"
                            } else {
                                "tmdb"
                            }
                            bestWideHit = CandidateWideHit(
                                1,
                                tmdbAlt.backdropUrl,
                                resolvedLogo,
                                data,
                                bmp,
                                altTag,
                            )
                        }
                    }
                }
            }
        }

        // Secondary fallback (Tier 3a): Douban clean 16:9 stills (type=S) ONLY if W/R & Bilibili
        // yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted) {
            val stillCands = LinkedHashSet<String>()
            if (directDoubanId.isNotEmpty()) {
                ImmersiveMetadataScraper.collectDoubanStillsById(
                    directDoubanId,
                    likelyTvSeries,
                    stillCands,
                )
            } else {
                ImmersiveMetadataScraper.collectVerifiedDoubanStillsFallback(
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    stillCands,
                )
            }
            for (u in stillCands) {
                if (Thread.currentThread().isInterrupted) break
                val data = ImmersiveMetadataScraper.downloadImageBytes(a, u, 2000)
                val bmp = ImmersivePoster.decodeWideBytes(data)
                if (bmp != null) {
                    bestWideHit = CandidateWideHit(4, u, resolvedLogo, data, bmp)
                    break
                }
            }
        }

        // Tier 3b fallback: Parallel Bing China key-free HD landscape stills ONLY after official
        // Douban & Bilibili yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted) {
            val bingCands = LinkedHashSet<String>()
            ImmersiveMetadataScraper.collectBingLandscapeFallback(cleanTitle, cleanYear, bingCands)
            val bingHit = downloadFirstValidWideParallel(a, bingCands, 5, 1800, 3)
            if (bingHit != null && bingHit.wide != null && !bingHit.wide.isRecycled) {
                bestWideHit = CandidateWideHit(
                    5,
                    bingHit.backdropUrl,
                    resolvedLogo,
                    bingHit.bytes,
                    bingHit.wide,
                )
            }
        }

        if (resolvedLogo.isEmpty()) {
            resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear)
        }

        val finalHit = bestWideHit
        if (finalHit != null && finalHit.wide != null && !finalHit.wide.isRecycled) {
            ImmersivePoster.writeFileBytesAtomically(diskFile, finalHit.bytes)
            ImmersivePoster.WIDE_DISK_INDEX[fileName] = true
            ImmersivePoster.WIDE_MEM_CACHE.put(cacheKey, finalHit.wide)
            resolvedBackdrop = finalHit.backdropUrl
            val c0 = HomeAmbient.sample(finalHit.wide, 0)
            val c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(finalHit.wide, 1))
            val hitSourceTag = finalHit.sourceTag.ifEmpty { "fallback" }
            ImmersivePoster.putArtworkBundle(
                cacheKey,
                ImmersivePoster.ArtworkBundle(
                    resolvedBackdrop,
                    resolvedLogo,
                    c0,
                    c1,
                    System.currentTimeMillis(),
                    hitSourceTag,
                ),
                a,
                true,
            )
            return ImmersivePoster.ResolvedWideResult(
                finalHit.wide,
                resolvedBackdrop,
                resolvedLogo,
                c0,
                c1,
                hitSourceTag,
            )
        }

        if (resolvedLogo.isNotEmpty()) {
            val def = com.poixtig.kino.ui.KinoAmbientExtractor.defaultAmbientForTitle(item?.title ?: cleanTitle)
            ImmersivePoster.putArtworkBundle(
                cacheKey,
                ImmersivePoster.ArtworkBundle("", resolvedLogo, def, def, System.currentTimeMillis()),
                a,
                true,
            )
            return ImmersivePoster.ResolvedWideResult(null, "", resolvedLogo, def, def)
        }
        return null
    }

    private fun downloadFirstValidWideParallel(
        a: Context,
        candidates: Set<String>?,
        priority: Int,
        perReqTimeoutMs: Int,
        maxConcurrent: Int,
    ): CandidateWideHit? {
        if (candidates.isNullOrEmpty() || Thread.currentThread().isInterrupted) {
            return null
        }
        val cap = max(1, maxConcurrent)
        val urls = ArrayList<String>(cap)
        for (u in candidates) {
            val trimmed = u.trim()
            if (trimmed.isNotEmpty()) {
                urls.add(trimmed)
                if (urls.size >= cap) break
            }
        }
        if (urls.isEmpty()) return null
        if (urls.size == 1) {
            val u = urls[0]
            val data = ImmersiveMetadataScraper.downloadImageBytes(a, u, perReqTimeoutMs)
            val bmp = ImmersivePoster.decodeWideBytes(data)
            return if (bmp != null) CandidateWideHit(priority, u, "", data, bmp) else null
        }
        val cs = ExecutorCompletionService<CandidateWideHit?>(ImmersivePoster.SUB_PROBE_POOL)
        val futs = ArrayList<Future<CandidateWideHit?>>(urls.size)
        for (u in urls) {
            try {
                futs.add(
                    cs.submit(
                        Callable {
                            if (Thread.currentThread().isInterrupted) return@Callable null
                            val data = ImmersiveMetadataScraper.downloadImageBytes(
                                a,
                                u,
                                perReqTimeoutMs,
                            )
                            val bmp = ImmersivePoster.decodeWideBytes(data)
                            if (bmp != null) CandidateWideHit(priority, u, "", data, bmp) else null
                        },
                    ),
                )
            } catch (_: RejectedExecutionException) {
            }
        }
        var winner: CandidateWideHit? = null
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(perReqTimeoutMs + 400L)
        try {
            for (i in 0 until futs.size) {
                val remNs = deadlineNs - System.nanoTime()
                if (remNs <= 0L) break
                val done = cs.poll(remNs, TimeUnit.NANOSECONDS) ?: break
                try {
                    val hit = done.get()
                    if (hit != null && hit.wide != null && !hit.wide.isRecycled) {
                        if (winner == null) {
                            winner = hit
                            break
                        } else {
                            hit.wide.recycle()
                        }
                    }
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Exception) {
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
                            extra.wide != null &&
                            !extra.wide.isRecycled &&
                            extra.wide != winner.wide
                        ) {
                            extra.wide.recycle()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return winner
    }

    private class CandidateWideHit(
        val priority: Int,
        backdropUrl: String?,
        logoUrl: String?,
        val bytes: ByteArray?,
        val wide: Bitmap?,
        sourceTag: String? = "",
    ) {
        val backdropUrl: String = backdropUrl ?: ""
        val logoUrl: String = logoUrl ?: ""
        val sourceTag: String = sourceTag?.trim() ?: ""
    }
}
