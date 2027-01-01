// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.poixtig.kino.MediaBadgeView
import com.poixtig.kino.SeriesScrapeStore
import com.poixtig.kino.SourceDisplayName
import com.poixtig.kino.TvClearLogoResolver
import com.poixtig.kino.TvDetailHost
import com.poixtig.kino.TvSeriesScraper
import com.poixtig.kino.TvDetailScreen
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure business-state controller (ViewModel) for Jetpack Compose Detail Screen.
 * Unifies scraped overrides (title, year, ClearLogo, HD backdrop, Chinese synopsis, ratings),
 * official media-spec badges, source candidates, playback lines, and TvSeriesScraper episode
 * ordering—reading strictly from pure Kotlin state with zero legacy Android View dependencies.
 */
internal class KinoDetailStateController(
    private val host: TvDetailScreen,
    private val actions: TvDetailScreen.Actions,
    private val getCandidates: () -> List<TvDetailHost.SourceCandidate>,
    private val onSelectCandidate: (TvDetailHost.SourceCandidate) -> Unit,
    private val onSelectLine: (Int) -> Unit,
    private val onToggleSort: () -> Unit,
    private val onTriggerSeasons: () -> Unit,
    private val onTriggerScrape: () -> Unit,
    private val onTriggerAllSourceSearch: () -> Unit,
    private val onTriggerSwitchSource: () -> Unit,
    private val getTopInsetPx: () -> Int,
    private val getFallbackBackdrop: () -> String,
    private val getHeaderTitle: () -> String,
    private val getHeaderYear: () -> String,
    private val isFavoriteState: () -> Boolean,
    private val getPlayLabel: () -> String,
    private val isPlayEnabled: () -> Boolean,
) {
    private val _uiState = MutableStateFlow(KinoComposeDetailUiState())
    val uiState: StateFlow<KinoComposeDetailUiState> = _uiState.asStateFlow()

    private var serial: Int = 0

    fun createActions(): KinoComposeDetailActions {
        val a = host.host
        return KinoComposeDetailActions(
            onBack = { actions.back() },
            onPlay = { actions.play() },
            onEpisodes = { actions.episodes() },
            onFavorite = {
                actions.favorite()
                refreshState()
            },
            onSynopsis = { actions.synopsis() },
            onSeasons = { onTriggerSeasons() },
            onScrape = { onTriggerScrape() },
            onAllSourceSearch = { onTriggerAllSourceSearch() },
            onSwitchSource = { onTriggerSwitchSource() },
            onSelectSource = { idx ->
                val list = getCandidates()
                list.getOrNull(idx)?.let { onSelectCandidate(it) }
            },
            onTogglePrimarySource = { idx ->
                val list = getCandidates()
                val target = list.getOrNull(idx)
                if (target != null) {
                    val nowPrimary = com.poixtig.kino.SourcePreferences.togglePrimary(host.host, target.site)
                    val label = SourceDisplayName.format(host.host, target.site.name)
                    host.host.toast(
                        if (nowPrimary) {
                            "已将「$label」设为优先主源（热门将最先匹配）"
                        } else {
                            "已取消「$label」的优先主源"
                        },
                    )
                    refreshState()
                }
            },
            onSelectLine = { lineIdx ->
                onSelectLine(lineIdx)
                refreshState()
            },
            onPlayEpisode = { line, episode, _ ->
                a.resumeAt = 0
                a.resolvePlayer(host.site, host.video, line, episode)
            },
            onToggleSort = {
                onToggleSort()
                refreshState()
            },
        )
    }

    fun refreshState() {
        val a = host.host
        val v = host.video
        val density = max(0.5f, a.resources.displayMetrics.density)
        val topDp = max(36, (getTopInsetPx() / density).roundToInt())

        val siteKey = host.site.key ?: ""
        val videoId = v.id ?: ""
        val rawTitle = v.title ?: ""
        val storedOverride = (try {
            SeriesScrapeStore.load(a, siteKey, videoId, rawTitle, v.year)
        } catch (_: Throwable) {
            null
        }) ?: host.lockedScrapeOverride

        val hasManualOverride = storedOverride != null
        val autoTmdb = if (!hasManualOverride) host.resolvedTmdbArtwork else null
        val tmdbBackdrop = (autoTmdb ?: host.resolvedTmdbArtwork)?.let { art ->
            art.backdropUrl.trim().ifEmpty { art.seasonPosterUrl.trim() }
        }.orEmpty()
        val backdrop = if (storedOverride != null) {
            storedOverride.backdropUrl.trim()
                .ifEmpty { tmdbBackdrop }
                .ifEmpty { storedOverride.posterUrl.trim() }
                .ifEmpty { v.backdrop.trim() }
                .ifEmpty { v.poster.trim() }
        } else {
            tmdbBackdrop
                .ifEmpty { getFallbackBackdrop().trim() }
                .ifEmpty { v.backdrop.trim() }
                .ifEmpty { v.poster.trim() }
        }

        val title = storedOverride?.matchedTitle?.trim().orEmpty()
            .ifEmpty { getHeaderTitle().trim() }
            .ifEmpty { v.title.orEmpty() }
        val year = storedOverride?.year?.trim().orEmpty()
            .ifEmpty { getHeaderYear().trim() }
            .ifEmpty { v.year.orEmpty() }
        val logoUrl = if (storedOverride != null) {
            storedOverride.logoUrl.trim()
                .ifEmpty {
                    if (storedOverride.matchedTitle.isNotBlank()) {
                        TvClearLogoResolver.peekCachedLogoUrl(a, storedOverride.matchedTitle.trim(), year).orEmpty()
                    } else {
                        ""
                    }
                }
        } else {
            // Single-source auto-recognition lock: when TMDB has authoritatively resolved this
            // work (non-blank tmdbId), strictly use that entity's ClearLogo (empty -> clean text
            // title) so we never pair a mismatched cached/fallback logo with TMDB's backdrop.
            if (autoTmdb != null && autoTmdb.tmdbId.isNotBlank()) {
                autoTmdb.logoUrl.trim()
            } else {
                host.headerLogoUrl.trim()
                    .ifEmpty { TvClearLogoResolver.peekCachedLogoUrl(a, title, year).orEmpty() }
            }
        }

        val ratings = ArrayList<ComposeRatingItem>(6)
        val overrideScore = storedOverride?.doubanScore
            ?.takeIf { it in 1.0..10.0 }
            ?.let { String.format(Locale.US, "%.1f", it) }
            .orEmpty()
        val officialDouban = host.officialDetails?.doubanScore ?: 0.0
        val doubanVal = when {
            host.resolvedDouban in 2.0..9.9 -> String.format(Locale.US, "%.1f", host.resolvedDouban)
            officialDouban in 2.0..9.9 -> String.format(Locale.US, "%.1f", officialDouban)
            overrideScore.isNotBlank() -> overrideScore
            v.doubanScore.isNotBlank() && v.doubanScore != "0" && v.doubanScore != "0.0" -> v.doubanScore.trim()
            else -> ""
        }
        if (doubanVal.isNotBlank()) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.DOUBAN, doubanVal))
        }
        if (host.resolvedImdb in 1.0..10.0) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.IMDB, String.format(Locale.US, "%.1f", host.resolvedImdb)))
        }
        if (host.resolvedTmdb in 1.0..10.0) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.TMDB, String.format(Locale.US, "%.1f", host.resolvedTmdb)))
        }
        if (host.resolvedRt in 1..100) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.ROTTEN_TOMATOES, "${host.resolvedRt}%"))
        }
        if (host.resolvedPopcorn in 1..100) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.POPCORN, "${host.resolvedPopcorn}%"))
        }
        if (host.resolvedMetacritic in 1..100) {
            ratings.add(ComposeRatingItem(ComposeRatingBrand.METACRITIC, "${host.resolvedMetacritic}"))
        }

        val factParts = ArrayList<String>(4)
        if (year.isNotBlank()) factParts.add(year)
        if (v.area.isNotBlank()) {
            val cleanArea = v.area.split(',', '，', '/', '、', '·')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(2)
                .joinToString(" / ")
            if (cleanArea.isNotBlank()) factParts.add(cleanArea)
        }
        val cleanGenre = formatCleanGenres(v.genre)
        if (cleanGenre.isNotBlank()) factParts.add(cleanGenre)
        if (host.detectedSeasonCount > 1) factParts.add(if (host.detectedIsMovieSeries) "同源 ${host.detectedSeasonCount} 部" else "共 ${host.detectedSeasonCount} 季")
        val factLine = factParts.joinToString(" · ")

        val activeLineIdx = host.activeInlineLineIdx.coerceIn(0, max(0, v.lines.size - 1))
        val activeLine = v.lines.getOrNull(activeLineIdx)
        val bm = host.currentBookmark
        val activeEp = activeLine?.episodes?.firstOrNull { ep ->
            bm != null && bm.line == activeLine.name && bm.episode == ep.name
        } ?: activeLine?.episodes?.firstOrNull()

        val specBadges = try {
            MediaBadgeView.extractForHero(a, v.remarks, activeLine, activeEp)
                .take(5)
                .map { b -> (b.label?.takeIf { it.isNotBlank() } ?: b.id).orEmpty() }
                .filter { it.isNotBlank() }
        } catch (_: Throwable) {
            emptyList()
        }

        val candidates = getCandidates()
        val srcItems = candidates.mapIndexed { idx, c ->
            val name = SourceDisplayName.format(a, c.site.name)
            val badge = c.qualityTag.ifBlank { c.deliveryTag }
            val primary = com.poixtig.kino.SourcePreferences.isPrimary(a, c.site)
            ComposeDetailSourceItem(
                index = idx,
                label = name,
                badge = badge,
                selected = c.site.key == host.site.key,
                isPrimary = primary,
                episodeCount = c.episodeCount(),
                loading = c.detailLoading,
                ready = com.poixtig.kino.Cms.hasReadyLines(c.effectiveVideo()),
            )
        }

        val lineItems = v.lines.mapIndexed { idx, l ->
            ComposeDetailLineItem(
                index = idx,
                name = l.name,
                episodeCount = l.episodes.size,
                selected = idx == activeLineIdx,
            )
        }

        val epItems = if (activeLine != null && activeLine.episodes.isNotEmpty()) {
            val safeLineName = activeLine.name ?: ""
            val scrapeOverride: SeriesScrapeStore.OverrideRecord? =
                if (!hasManualOverride && host.autoTmdbEpisodeTitles.isNotEmpty()) {
                    SeriesScrapeStore.OverrideRecord().also {
                        it.officialEpisodeTitles.putAll(host.autoTmdbEpisodeTitles)
                    }
                } else {
                    storedOverride
                }
            val scrapedLine = TvSeriesScraper.scrapeLine(rawTitle, safeLineName, activeLine.episodes, scrapeOverride)
            val sortByScraped =
                if (scrapeOverride != null && scrapeOverride.sortPreferenceExplicit) {
                    scrapeOverride.sortByScrapedEpisode
                } else {
                    scrapedLine.sourceOrderScrambled
                }
            val hideSpecials = scrapeOverride != null && scrapeOverride.hideSpecials
            val orderedIndices = scrapedLine.orderedIndices(sortByScraped, hideSpecials, false)

            orderedIndices.mapIndexed { pos, origIdx ->
                val ep = activeLine.episodes[origIdx]
                val scrapedEp = scrapedLine.atSourceIndex(origIdx)
                val isCurrent = bm != null && bm.line == activeLine.name && bm.episode == ep.name
                val progress = if (isCurrent && bm != null && bm.duration > 0) {
                    (bm.position.toFloat() / bm.duration.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                val watched = isCurrent && bm != null && bm.complete()
                val statusBadge = when {
                    watched -> "已看"
                    isCurrent -> "上次观看"
                    else -> ""
                }
                val isSingleMovieFile = activeLine.episodes.size == 1 &&
                    (v.tag == "电影" || host.resolvedTmdbArtwork?.mediaType == "movie")
                val epNum = if (isSingleMovieFile) 1 else (scrapedEp?.episodeNumber ?: (pos + 1))
                val episodeBadge = when {
                    isSingleMovieFile -> "正片"
                    scrapedEp?.isSpecial == true -> scrapedEp.specialLabel.ifBlank { "SP" }
                    scrapedEp?.isVarietyPeriod == true && scrapedEp.dateLabel.isNotBlank() -> scrapedEp.dateLabel
                    epNum > 0 -> String.format(Locale.US, "第 %02d 集", epNum)
                    else -> String.format(Locale.US, "%02d", pos + 1)
                }
                val overrideEpTitle = if (epNum > 0) storedOverride?.officialEpisodeTitles?.get(epNum)?.takeIf { it.isNotBlank() } else null
                val tmdbTitle = if (!hasManualOverride && epNum > 0) host.autoTmdbEpisodeTitles[epNum]?.takeIf { it.isNotBlank() } else null
                val epLabel = overrideEpTitle
                    ?: tmdbTitle
                    ?: scrapedEp?.episodeTitle?.takeIf { it.isNotBlank() }
                    ?: scrapedEp?.cleanDisplayLabel?.takeIf { it.isNotBlank() }
                    ?: ep.name.ifBlank { episodeBadge }

                ComposeDetailEpisodeItem(
                    originalIndex = origIdx,
                    displayOrder = pos,
                    episodeNumber = epNum,
                    lineIndex = activeLineIdx,
                    line = activeLine,
                    episode = ep,
                    scrapedEpisode = scrapedEp,
                    episodeBadge = episodeBadge,
                    displayTitle = epLabel,
                    fallbackStillUrl = backdrop,
                    badge = statusBadge,
                    isCurrent = isCurrent,
                    isWatched = watched,
                    progressFraction = progress,
                )
            }
        } else {
            emptyList()
        }

        val castMembers = host.officialDetails?.cast?.take(14)?.map { cm ->
            ComposeDetailCastItem(
                name = cm.name,
                role = cm.role,
                avatarUrl = cm.avatarUrl,
            )
        } ?: emptyList()

        val siteEyebrow = SourceDisplayName.format(a, host.site.name)

        _uiState.value = KinoComposeDetailUiState(
            site = host.site,
            video = v,
            title = title,
            logoUrl = logoUrl,
            eyebrow = siteEyebrow,
            backdropUrl = backdrop,
            factLine = factLine,
            contentRating = host.resolvedContentRating.trim()
                .ifEmpty { autoTmdb?.contentRating?.trim().orEmpty() }
                .ifEmpty { storedOverride?.contentRating?.trim().orEmpty() },
            ratings = ratings,
            specBadgeTokens = specBadges,
            synopsis = pickPreferredChineseSynopsis(
                storedOverride?.synopsis,
                autoTmdb?.overview,
                host.officialDetails?.intro,
                v.description,
            ),
            historyCaption = host.composeHistoryCaption.trim(),
            statusCaption = host.composeStatusCaption.trim(),
            preSearchCaption = host.composePreSearchCaption.trim(),
            playLabel = getPlayLabel(),
            playEnabled = isPlayEnabled(),
            isFavorite = isFavoriteState(),
            showSeasonsBtn = host.detectedSeasonCount > 1,
            seasonsBtnLabel = if (host.detectedIsMovieSeries) "系列合集" else "切换季数",
            showScrapeBtn = true,
            showAllSourceBtn = true,
            sources = srcItems,
            lines = lineItems,
            activeLineIndex = activeLineIdx,
            episodes = epItems,
            cast = castMembers,
            descending = host.workbenchState.descending,
            topInsetDp = topDp,
            resolvedTmdbId = autoTmdb?.tmdbId?.trim().orEmpty(),
            resolvedTmdbMediaType = autoTmdb?.mediaType?.trim().orEmpty(),
            resolvedTmdbSeason = autoTmdb?.seasonNumber ?: 0,
            scrapeRevision = host.scrapeRevision,
            refreshSerial = ++serial,
        )
    }

    private fun formatCleanGenres(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val tokens = raw.split(',', '，', '/', '、', '·', '|', ';', '；', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it.length <= 12 }
            .distinct()
        if (tokens.isEmpty()) return ""
        val noisy = setOf("漫画改", "轻小说改", "小说改", "游戏改", "续作", "原创", "漫改", "轻改", "番剧", "动漫", "动画片")
        val preferred = tokens.filterNot { it in noisy }
        val chosen = (if (preferred.isNotEmpty()) preferred else tokens).take(3)
        return chosen.joinToString(" / ")
    }

    private fun pickPreferredChineseSynopsis(vararg candidates: String?): String {
        val cleaned = candidates.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
        if (cleaned.isEmpty()) return ""
        val zh = cleaned.firstOrNull { s -> s.any { ch -> ch in '\u4e00'..'\u9fff' } }
        return zh ?: cleaned.first()
    }
}
