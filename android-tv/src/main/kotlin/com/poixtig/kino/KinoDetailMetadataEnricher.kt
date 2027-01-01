// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.View
import java.util.Collections

/**
 * Asynchronous detail metadata enrichment (TMDB artwork & season rating resolution,
 * MDBList multi-source ratings, community cloud-skip badge probe, and visible TMDB
 * episode title prefetching) extracted from [TvDetailScreen].
 */
internal object KinoDetailMetadataEnricher {

    private val DIGITS_REGEX = Regex("\\d+")
    private val YEAR_4_REGEX = Regex("\\d{4}")

    @JvmStatic
    fun fetchMdbListRatings(
        screen: TvDetailScreen,
        explicitOv: SeriesScrapeStore.OverrideRecord?,
        anchorDetails: ImmersivePoster.SubjectDetails?
    ) {
        val host = screen.host
        val videoSnap = screen.video
        if (host == null || videoSnap == null || videoSnap.title.isNullOrBlank()) {
            return
        }
        val hasMdbKey = TvMdbListClient.hasApiKey(host)
        val hasTmdbKey = TvTmdbArtworkClient.hasValidApiKey(host)
        if (!hasMdbKey && !hasTmdbKey) return
        val mdbTicket = host.generation
        val enrichKey = (mdbTicket shl 16) xor screen.scrapeRevision
        if (explicitOv == null && screen.mdbEnrichInFlight && screen.mdbEnrichTicket == enrichKey) {
            if (anchorDetails != null) {
                screen.pendingMdbAnchorDetails = anchorDetails
            }
            return
        }
        screen.mdbEnrichInFlight = true
        screen.mdbEnrichTicket = enrichKey
        if (anchorDetails != null) {
            screen.pendingMdbAnchorDetails = null
        }
        val mdbTitle = videoSnap.title
        val mdbYear = videoSnap.year
        val siteK = screen.site?.key ?: ""
        val vidId = videoSnap.id ?: ""
        val mdbIsTv = ImmersivePoster.likelySeries(videoSnap)
        val targetSeason = TvSeriesScraper.inferVideoSeasonNumber(videoSnap)
        val anchor: TvMdbListClient.AnchorMeta? =
            if (anchorDetails != null) {
                TvMdbListClient.AnchorMeta(
                    anchorDetails.originalTitle,
                    anchorDetails.year,
                    anchorDetails.countries,
                    anchorDetails.genres,
                    anchorDetails.episodesCount
                )
            } else if (!videoSnap.area.isNullOrBlank() || !videoSnap.genre.isNullOrBlank()) {
                TvMdbListClient.AnchorMeta(
                    "",
                    mdbYear,
                    videoSnap.area,
                    videoSnap.genre,
                    0
                )
            } else {
                null
            }
        host.worker.execute {
            try {
                val ov = explicitOv ?: SeriesScrapeStore.load(host, siteK, vidId, mdbTitle, mdbYear)
                var effectiveOv = ov
                val hasExplicitTmdb =
                    effectiveOv != null &&
                        "tmdb".equals(effectiveOv.metadataSource, ignoreCase = true) &&
                        !effectiveOv.subjectId.isNullOrBlank() &&
                        DIGITS_REGEX.matches(effectiveOv.subjectId.trim())
                var seasonYearSnap = ""
                var seasonTmdbScoreSnap = 0.0
                val ovYear = effectiveOv?.year?.trim()
                if (!ovYear.isNullOrEmpty() && YEAR_4_REGEX.matches(ovYear)) {
                    seasonYearSnap = ovYear
                }
                if (hasTmdbKey && !hasExplicitTmdb) {
                    val cleanT = ImmersivePoster.normalizeTitleForBackdrop(mdbTitle)
                    val cleanY = ImmersivePoster.extractFourDigitYear(mdbYear)
                    val alts =
                        if (anchor != null && !anchor.originalTitle.isNullOrEmpty()) {
                            Collections.singletonList(anchor.originalTitle)
                        } else {
                            null
                        }
                    val existingArt = if (explicitOv == null) screen.resolvedTmdbArtwork else null
                    val art =
                        if (existingArt != null && !existingArt.tmdbId.isNullOrBlank()) {
                            existingArt
                        } else {
                            TvTmdbArtworkClient.resolveArtwork(
                                host,
                                videoSnap,
                                cleanT,
                                cleanY,
                                mdbIsTv,
                                alts
                            )
                        }
                    if (art != null) {
                        screen.resolvedTmdbArtwork = art
                        if ((targetSeason > 0 || art.seasonNumber > 0) &&
                            !art.seasonYear.isNullOrEmpty()
                        ) {
                            seasonYearSnap = art.seasonYear
                        }
                        if ((targetSeason > 0 || art.seasonNumber > 0) &&
                            art.seasonVoteAverage >= 1.0
                        ) {
                            seasonTmdbScoreSnap = art.seasonVoteAverage
                        }
                        val artTmdbId = art.tmdbId?.trim()
                        if (!hasExplicitTmdb &&
                            !artTmdbId.isNullOrEmpty() &&
                            DIGITS_REGEX.matches(artTmdbId)
                        ) {
                            val locked = effectiveOv?.copy() ?: SeriesScrapeStore.OverrideRecord()
                            locked.metadataSource = "tmdb"
                            locked.subjectId = artTmdbId
                            if (art.originalLanguage.isNotEmpty()) locked.originalLanguage = art.originalLanguage
                            if (art.contentRating.isNotEmpty()) locked.contentRating = art.contentRating
                            val bestTitle = art.localizedWebLogoTitle.trim().ifEmpty { cleanT }
                            if (locked.matchedTitle.isEmpty() && bestTitle.isNotEmpty()) {
                                locked.matchedTitle = bestTitle
                            }
                            if (locked.year.isEmpty()) {
                                locked.year = if (seasonYearSnap.isNotEmpty()) seasonYearSnap else cleanY
                            }
                            val bestPoster = art.seasonPosterUrl.trim()
                            if (locked.posterUrl.isEmpty() && bestPoster.isNotEmpty()) {
                                locked.posterUrl = bestPoster
                            }
                            val bestBackdrop = art.backdropUrl.trim()
                            if (locked.backdropUrl.isEmpty() && bestBackdrop.isNotEmpty()) {
                                locked.backdropUrl = bestBackdrop
                            }
                            val bestLogo = art.logoUrl.trim()
                            if (locked.logoUrl.isEmpty() && bestLogo.isNotEmpty()) {
                                locked.logoUrl = bestLogo
                            }
                            val bestOverview = art.overview.trim()
                            if (locked.synopsis.isEmpty() && bestOverview.isNotEmpty()) {
                                locked.synopsis = bestOverview
                            }
                            effectiveOv = locked
                            // Auto-bind resolved TMDB artwork (poster, backdrop, ClearLogo) so both
                            // detail re-entry and playback HUD immediately reuse the bound metadata.
                            SeriesScrapeStore.save(host, siteK, vidId, mdbTitle, locked)
                        }
                    }
                } else if (hasTmdbKey && hasExplicitTmdb && effectiveOv != null &&
                    (effectiveOv.contentRating.isEmpty() || effectiveOv.originalLanguage.isEmpty())
                ) {
                    val primaryType = if (mdbIsTv) "tv" else "movie"
                    val fallbackType = if (mdbIsTv) "movie" else "tv"
                    val backfilled =
                        TvTmdbArtworkClient.fetchArtworkByTmdbId(
                            host,
                            primaryType,
                            effectiveOv.subjectId,
                            mdbTitle,
                            targetSeason
                        ) ?: TvTmdbArtworkClient.fetchArtworkByTmdbId(
                            host,
                            fallbackType,
                            effectiveOv.subjectId,
                            mdbTitle,
                            targetSeason
                        )
                    if (backfilled != null) {
                        screen.resolvedTmdbArtwork = backfilled
                        var mutated = false
                        val updated = effectiveOv.copy()
                        if (updated.contentRating.isEmpty() && backfilled.contentRating.isNotEmpty()) {
                            updated.contentRating = backfilled.contentRating
                            mutated = true
                        }
                        if (updated.originalLanguage.isEmpty() && backfilled.originalLanguage.isNotEmpty()) {
                            updated.originalLanguage = backfilled.originalLanguage
                            mutated = true
                        }
                        if (mutated) {
                            effectiveOv = updated
                            SeriesScrapeStore.save(host, siteK, vidId, mdbTitle, updated)
                        }
                    }
                }
                val mdb = if (hasMdbKey) {
                    TvMdbListClient.fetchRatings(
                        host,
                        mdbTitle,
                        if (seasonYearSnap.isNotEmpty()) seasonYearSnap else mdbYear,
                        mdbIsTv,
                        effectiveOv,
                        anchor
                    )
                } else {
                    null
                }
                val finalSeasonYear = seasonYearSnap
                val finalSeasonTmdb = seasonTmdbScoreSnap
                val hasSeasonUpdates = finalSeasonYear.isNotEmpty() || finalSeasonTmdb >= 1.0
                val hasArtworkSync = screen.resolvedTmdbArtwork != null
                val hasContentRating =
                    (mdb != null && mdb.certification.isNotEmpty()) ||
                        !effectiveOv?.contentRating.isNullOrEmpty()
                val hasAnyUpdate =
                    (mdb != null && mdb.hasAnyScore()) || hasSeasonUpdates || hasArtworkSync || hasContentRating
                host.ui.post {
                    if (screen.mdbEnrichTicket == enrichKey) {
                        screen.mdbEnrichInFlight = false
                    }
                    if (host.isFinishing || host.isDestroyed || host.generation != mdbTicket) return@post
                    if (!hasAnyUpdate) {
                        val queuedAnchor = screen.pendingMdbAnchorDetails
                        screen.pendingMdbAnchorDetails = null
                        if (queuedAnchor != null &&
                            screen.resolvedImdb < 1.0 &&
                            screen.resolvedTmdb < 1.0 &&
                            screen.resolvedMetacritic <= 0
                        ) {
                            fetchMdbListRatings(screen, null, queuedAnchor)
                        }
                        return@post
                    }
                    if (finalSeasonYear.isNotEmpty() && finalSeasonYear != screen.resolvedSeasonYear) {
                        screen.resolvedSeasonYear = finalSeasonYear
                        if (screen.video != null) screen.video.year = finalSeasonYear
                        screen.headerYearText = finalSeasonYear
                        screen.applyHeaderTitleToCustomView()
                    }
                    if (mdb != null) {
                        if (mdb.imdb >= 1.0) screen.resolvedImdb = mdb.imdb
                        if (mdb.tmdb >= 1.0 && finalSeasonTmdb < 1.0) screen.resolvedTmdb = mdb.tmdb
                        if (mdb.rtTomato in 1..100) screen.resolvedRt = mdb.rtTomato
                        if (mdb.rtPopcorn in 1..100) screen.resolvedPopcorn = mdb.rtPopcorn
                        if (mdb.metacritic in 1..100) screen.resolvedMetacritic = mdb.metacritic
                        if (screen.resolvedContentRating.isEmpty() && mdb.certification.isNotEmpty()) {
                            screen.resolvedContentRating = mdb.certification
                        }
                    }
                    val artCert = screen.resolvedTmdbArtwork?.contentRating?.trim().orEmpty()
                    if (artCert.isNotEmpty()) {
                        screen.resolvedContentRating = artCert
                    } else if (screen.resolvedContentRating.isEmpty()) {
                        val ovCert = effectiveOv?.contentRating?.trim().orEmpty()
                        if (ovCert.isNotEmpty()) screen.resolvedContentRating = ovCert
                    }
                    if (finalSeasonTmdb >= 1.0) {
                        screen.resolvedTmdb = finalSeasonTmdb
                    }
                    val syncedArt = screen.resolvedTmdbArtwork
                    if (syncedArt != null && !syncedArt.tmdbId.isNullOrBlank()) {
                        // Single-source atomic sync for Detail Screen: ClearLogo, HD backdrop,
                        // Chinese overview, and episode lookups all lock to this exact TMDB ID.
                        val authoritativeLogo = syncedArt.logoUrl.trim()
                        if (screen.headerLogoUrl != authoritativeLogo) {
                            screen.setTitleLogoUrl(authoritativeLogo)
                        }
                        val authoritativeBackdrop =
                            syncedArt.backdropUrl.trim().ifEmpty { syncedArt.seasonPosterUrl.trim() }
                        if (authoritativeBackdrop.isNotEmpty() && screen.video != null) {
                            screen.video.backdrop = authoritativeBackdrop
                        }
                        val authoritativeOverview = syncedArt.overview.trim()
                        if (authoritativeOverview.isNotEmpty()) {
                            if (screen.video != null) {
                                screen.video.description = authoritativeOverview
                            }
                            screen.updateSynopsisText(authoritativeOverview)
                        }
                        if (screen.cover != null &&
                            screen.cover.visibility == View.VISIBLE &&
                            authoritativeBackdrop.isNotEmpty()
                        ) {
                            screen.cover.syncAuthoritativeTmdbArtwork(
                                syncedArt.tmdbId,
                                syncedArt.backdropUrl,
                                syncedArt.seasonPosterUrl,
                                syncedArt.logoUrl
                            )
                        }
                    }
                    screen.rebuildNameplateBadges()
                    screen.composeBridge.sync()
                    prefetchVisibleTmdbEpisodeTitles(screen)
                    probeCloudSkipSupportBadge(screen)
                    val queuedAnchor = screen.pendingMdbAnchorDetails
                    screen.pendingMdbAnchorDetails = null
                    if (queuedAnchor != null &&
                        screen.resolvedImdb < 1.0 &&
                        screen.resolvedTmdb < 1.0 &&
                        screen.resolvedMetacritic <= 0
                    ) {
                        fetchMdbListRatings(screen, null, queuedAnchor)
                    }
                }
            } catch (_: Throwable) {
                host.ui.post {
                    if (screen.mdbEnrichTicket == enrichKey) {
                        screen.mdbEnrichInFlight = false
                    }
                }
            }
        }
    }

    @JvmStatic
    fun probeCloudSkipSupportBadge(screen: TvDetailScreen) {
        val host = screen.host
        val videoSnap = screen.video
        val art = screen.resolvedTmdbArtwork
        if (host == null ||
            videoSnap == null ||
            art == null ||
            "tv" != art.mediaType ||
            !TvCommunitySkipClient.isEnabled(host)
        ) {
            return
        }
        val ticket = host.generation
        val siteK = screen.site?.key ?: ""
        val titleSnap = videoSnap.title ?: ""
        val yearSnap =
            if (!screen.resolvedSeasonYear.isNullOrEmpty()) {
                screen.resolvedSeasonYear
            } else {
                videoSnap.year ?: ""
            }
        val seasonSnap =
            if (art.seasonNumber > 0) {
                art.seasonNumber
            } else {
                Math.max(1, TvSeriesScraper.inferVideoSeasonNumber(videoSnap))
            }
        host.worker.execute {
            try {
                val win = TvCommunitySkipClient.peekOrProbeSeriesSupport(
                    host,
                    siteK,
                    videoSnap,
                    titleSnap,
                    yearSnap,
                    seasonSnap,
                    1
                )
                if (win == null || !win.valid()) return@execute
                val src = win.source ?: ""
                host.ui.post {
                    if (host.isFinishing || host.isDestroyed || host.generation != ticket) return@post
                    if (src != screen.cloudSkipBadgeSource) {
                        screen.cloudSkipBadgeSource = src
                        screen.rebuildNameplateBadges()
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun prefetchVisibleTmdbEpisodeTitles(screen: TvDetailScreen) {
        val host = screen.host
        val video = screen.video
        val art = screen.resolvedTmdbArtwork
        val artTmdbId = art?.tmdbId?.trim()
        if (host == null ||
            video == null ||
            art == null ||
            artTmdbId.isNullOrEmpty() ||
            !DIGITS_REGEX.matches(artTmdbId) ||
            "tv" != art.mediaType ||
            video.lines == null ||
            video.lines.isEmpty()
        ) {
            return
        }
        val lineIdx = Math.max(0, Math.min(screen.activeInlineLineIdx, video.lines.size - 1))
        val line = video.lines[lineIdx]
        if (line == null || line.episodes == null || line.episodes.size <= 1) return
        val siteKey = screen.site?.key ?: ""
        val videoId = video.id ?: ""
        val rawTitle = video.title ?: ""
        val stored = SeriesScrapeStore.load(host, siteKey, videoId, rawTitle, video.year)
        if (stored != null &&
            stored.officialEpisodeTitles != null &&
            stored.officialEpisodeTitles.isNotEmpty()
        ) {
            return
        }

        val totalEps = line.episodes.size
        val inferredS = TvSeriesScraper.inferVideoSeasonNumber(video)
        val targetSeason = if (inferredS > 0) inferredS else art.seasonNumber
        val safePage = EpisodeSelection.boundPage(screen.activeInlinePage, totalEps)
        val epPageSize = EpisodeSelection.pageSizeFor(totalEps)
        val pageStartEp = safePage * epPageSize + 1
        val pageEndEp = Math.min(totalEps, pageStartEp + epPageSize - 1)
        val mergedPlan =
            if (targetSeason >= 2) {
                TvTmdbArtworkClient.resolveMergedSeasonSplit(
                    art.seasonSpans,
                    targetSeason,
                    totalEps,
                    video.year
                )
            } else {
                null
            }
        val seasonSpans = art.seasonSpans
        val crossSeasonMode =
            targetSeason <= 0 &&
                seasonSpans != null &&
                seasonSpans.size >= 2 &&
                totalEps > seasonSpans[0].episodeCount

        val neededSeasons = LinkedHashSet<Int>()
        if (mergedPlan != null) {
            neededSeasons.add(mergedPlan.tmdbSeason)
        } else if (crossSeasonMode && seasonSpans != null) {
            for (ep in pageStartEp..pageEndEp) {
                val mapped = TvTmdbArtworkClient.mapAbsoluteEpisodeToSeason(seasonSpans, ep)
                if (mapped != null && mapped.isNotEmpty()) {
                    neededSeasons.add(mapped[0])
                }
            }
        } else {
            neededSeasons.add(if (targetSeason > 0) targetSeason else 1)
        }

        val toFetch = ArrayList<Int>()
        for (sNum in neededSeasons) {
            if (sNum <= 0) continue
            val k = "${art.tmdbId}#s$sNum"
            if (screen.fetchedTmdbSeasonKeys.add(k)) {
                toFetch.add(sNum)
            }
        }
        if (toFetch.isEmpty()) return
        val ticket = host.generation
        host.worker.execute {
            try {
                var addedAny = false
                for (sNum in toFetch) {
                    val titles = TvTmdbArtworkClient.fetchTmdbSeasonEpisodeTitlesCached(
                        host,
                        artTmdbId,
                        sNum
                    )
                    if (titles == null || titles.isEmpty()) continue
                    if (mergedPlan != null) {
                        for ((kEp, vTitle) in titles) {
                            if (kEp == null || vTitle == null) continue
                            val srcEp = kEp - mergedPlan.episodeOffset
                            if (srcEp in 1..totalEps) {
                                screen.autoTmdbEpisodeTitles[srcEp] = vTitle
                                addedAny = true
                            }
                        }
                    } else if (crossSeasonMode && seasonSpans != null) {
                        var seasonBaseOffset = 0
                        for (sp in seasonSpans) {
                            if (sp == null) continue
                            if (sp.seasonNumber == sNum) break
                            if (sp.seasonNumber > 0) seasonBaseOffset += sp.episodeCount
                        }
                        for ((kEp, vTitle) in titles) {
                            if (kEp == null || vTitle == null) continue
                            // Support both per-season numbering (1..61) and absolute numbering
                            val absEp =
                                if (seasonBaseOffset > 0 && kEp <= seasonBaseOffset) {
                                    seasonBaseOffset + kEp
                                } else {
                                    kEp
                                }
                            if (absEp in 1..totalEps) {
                                screen.autoTmdbEpisodeTitles[absEp] = vTitle
                                addedAny = true
                            }
                        }
                    } else {
                        for ((kEp, vTitle) in titles) {
                            if (kEp != null && vTitle != null && kEp >= 1) {
                                screen.autoTmdbEpisodeTitles[kEp] = vTitle
                                addedAny = true
                            }
                        }
                    }
                }
                if (!addedAny) return@execute
                // Persist auto-scraped official episode titles onto the bound SeriesScrapeStore
                // record so PlayerChrome HUD and Episode Sheet immediately show current episode titles.
                try {
                    val curStored = SeriesScrapeStore.load(host, siteKey, videoId, rawTitle, video.year)
                        ?.copy() ?: SeriesScrapeStore.OverrideRecord().apply {
                        metadataSource = "tmdb"
                        subjectId = artTmdbId
                        matchedTitle = art.localizedWebLogoTitle.trim()
                            .ifEmpty { rawTitle.trim() }
                        year = screen.resolvedSeasonYear.ifEmpty {
                            TvTitleNormalizer.extractYearFallback(video.year, rawTitle)
                        }
                        if (art.seasonPosterUrl.isNotEmpty()) posterUrl = art.seasonPosterUrl
                        if (art.backdropUrl.isNotEmpty()) backdropUrl = art.backdropUrl
                        if (art.logoUrl.isNotEmpty()) logoUrl = art.logoUrl
                    }
                    var merged = false
                    for ((epK, epTitle) in screen.autoTmdbEpisodeTitles) {
                        if (epK > 0 && !epTitle.isNullOrBlank() && curStored.officialEpisodeTitles[epK].isNullOrBlank()) {
                            curStored.officialEpisodeTitles[epK] = epTitle.trim()
                            merged = true
                        }
                    }
                    if (merged) {
                        SeriesScrapeStore.save(host, siteKey, videoId, rawTitle, curStored)
                    }
                } catch (_: Throwable) {
                }
                host.ui.post {
                    if (host.isFinishing || host.isDestroyed || host.generation != ticket) return@post
                    screen.renderTier3Episodes(null)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
