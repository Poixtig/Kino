// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.pilipala.marcomovie.MediaBadgeView
import com.pilipala.marcomovie.SeriesScrapeStore
import com.pilipala.marcomovie.SourceDisplayName
import com.pilipala.marcomovie.TvClearLogoResolver
import com.pilipala.marcomovie.TvDetailHost
import com.pilipala.marcomovie.TvSeriesScraper
import com.pilipala.marcomovie.TvV17DetailScreen
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bridges [TvV17DetailScreen] metadata, official ClearLogo, official ratings (Douban/IMDb/TMDB/RT/Popcorn/MC),
 * official 73-badge media specs, cast strip, source candidates, playback lines, and scraped episodes
 * to [KinoComposeDetailScreen] on Android TV.
 */
internal class KinoComposeDetailBridge(
    private val host: TvV17DetailScreen,
    private val actions: TvV17DetailScreen.Actions,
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
    private val uiState: MutableState<KinoComposeDetailUiState> = mutableStateOf(KinoComposeDetailUiState())
    private var composeView: ComposeView? = null
    private var serial: Int = 0

    fun mountIfTv() {
        val a = host.host
        if (!a.isTvDevice()) return
        if (composeView != null && composeView?.parent === host.view) {
            sync()
            return
        }
        val composeActions = KinoComposeDetailActions(
            onBack = { actions.back() },
            onPlay = { actions.play() },
            onEpisodes = { actions.episodes() },
            onFavorite = {
                actions.favorite()
                sync()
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
            onSelectLine = { lineIdx ->
                onSelectLine(lineIdx)
                sync()
            },
            onPlayEpisode = { line, episode, _ ->
                a.resumeAt = 0
                a.resolvePlayer(host.site, host.video, line, episode)
            },
            onToggleSort = {
                onToggleSort()
                sync()
            },
        )
        val cv = KinoComposeHostBridge.createComposeView(a) {
            KinoComposeDetailScreen(
                activity = a,
                state = uiState.value,
                actions = composeActions,
            )
        }
        cv.tag = "tv-v17-detail-compose"
        host.view.addView(cv, FrameLayout.LayoutParams(-1, -1))
        host.scroll.visibility = View.GONE
        composeView = cv
        sync()
        cv.post { cv.requestFocus() }
    }

    fun sync() {
        val a = host.host
        if (!a.isTvDevice() || composeView == null) return
        val v = host.video
        val density = max(0.5f, a.resources.displayMetrics.density)
        val topDp = max(36, (getTopInsetPx() / density).roundToInt())

        val siteKey = host.site.key ?: ""
        val videoId = v.id ?: ""
        val rawTitle = v.title ?: ""
        val storedOverride = try {
            SeriesScrapeStore.load(a, siteKey, videoId, rawTitle, v.year)
        } catch (_: Throwable) {
            null
        }

        val tmdbBackdrop = host.resolvedTmdbArtwork?.backdropUrl?.trim().orEmpty()
        val backdrop = storedOverride?.backdropUrl?.trim().orEmpty()
            .ifEmpty { tmdbBackdrop }
            .ifEmpty { getFallbackBackdrop().trim() }
            .ifEmpty { v.backdrop.trim() }
            .ifEmpty { v.poster.trim() }

        val title = storedOverride?.matchedTitle?.trim().orEmpty()
            .ifEmpty { getHeaderTitle().trim() }
            .ifEmpty { v.title.orEmpty() }
        val year = storedOverride?.year?.trim().orEmpty()
            .ifEmpty { getHeaderYear().trim() }
            .ifEmpty { v.year.orEmpty() }
        val logoUrl = storedOverride?.logoUrl?.trim().orEmpty()
            .ifEmpty { host.headerLogoUrl.trim() }
            .ifEmpty { host.resolvedTmdbArtwork?.logoUrl?.trim().orEmpty() }
            .ifEmpty { TvClearLogoResolver.peekCachedLogoUrl(a, title, year).orEmpty() }

        // Build official rating brand badges (Douban, IMDb, TMDB, Rotten Tomatoes, Popcornmeter, Metacritic)
        val ratings = ArrayList<ComposeRatingItem>(6)
        val overrideScore = storedOverride?.doubanScore
            ?.takeIf { it in 1.0..10.0 }
            ?.let { String.format(Locale.US, "%.1f", it) }
            .orEmpty()
        val doubanVal = when {
            host.resolvedDouban in 2.0..9.9 -> String.format(Locale.US, "%.1f", host.resolvedDouban)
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

        // Typographic fact line (year · area · genre · season count)
        val factParts = ArrayList<String>(4)
        if (year.isNotBlank()) factParts.add(year)
        if (v.area.isNotBlank()) factParts.add(v.area.trim())
        if (v.genre.isNotBlank()) factParts.add(v.genre.trim())
        if (host.detectedSeasonCount > 1) factParts.add("共 ${host.detectedSeasonCount} 季")
        val factLine = factParts.joinToString(" · ")

        val activeLineIdx = host.activeInlineLineIdx.coerceIn(0, max(0, v.lines.size - 1))
        val activeLine = v.lines.getOrNull(activeLineIdx)
        val bm = host.currentBookmark
        val activeEp = activeLine?.episodes?.firstOrNull { ep ->
            bm != null && bm.line == activeLine.name && bm.episode == ep.name
        } ?: activeLine?.episodes?.firstOrNull()

        // Extract official media-spec badge tokens (prefer clean label like "5.1" over raw "ch_5_1")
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
            ComposeDetailSourceItem(
                index = idx,
                label = name,
                badge = badge,
                selected = c.site.key == host.site.key,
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

        // Scrape episode numbers, titles, and smart order using native TvSeriesScraper
        val epItems = if (activeLine != null && activeLine.episodes.isNotEmpty()) {
            val safeLineName = activeLine.name ?: ""
            val scrapeOverride: SeriesScrapeStore.OverrideRecord? =
                if (host.autoTmdbEpisodeTitles.isNotEmpty() &&
                    (storedOverride == null || storedOverride.officialEpisodeTitles.isEmpty())
                ) {
                    val merged = storedOverride?.copy() ?: SeriesScrapeStore.OverrideRecord()
                    merged.officialEpisodeTitles.putAll(host.autoTmdbEpisodeTitles)
                    merged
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
                val epNum = scrapedEp?.episodeNumber ?: (pos + 1)
                val episodeBadge = when {
                    scrapedEp?.isSpecial == true -> scrapedEp.specialLabel.ifBlank { "SP" }
                    scrapedEp?.isVarietyPeriod == true && scrapedEp.dateLabel.isNotBlank() -> scrapedEp.dateLabel
                    epNum > 0 -> String.format(Locale.US, "第 %02d 集", epNum)
                    else -> String.format(Locale.US, "%02d", pos + 1)
                }
                val overrideEpTitle = if (epNum > 0) storedOverride?.officialEpisodeTitles?.get(epNum)?.takeIf { it.isNotBlank() } else null
                val tmdbTitle = if (epNum > 0) host.autoTmdbEpisodeTitles[epNum]?.takeIf { it.isNotBlank() } else null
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

        uiState.value = KinoComposeDetailUiState(
            site = host.site,
            video = v,
            title = title,
            logoUrl = logoUrl,
            eyebrow = siteEyebrow,
            backdropUrl = backdrop,
            factLine = factLine,
            ratings = ratings,
            specBadgeTokens = specBadges,
            synopsis = pickPreferredChineseSynopsis(
                storedOverride?.synopsis,
                host.officialDetails?.intro,
                v.description,
            ),
            historyCaption = host.historyView.text?.toString().orEmpty(),
            statusCaption = host.statusView.text?.toString().orEmpty(),
            playLabel = getPlayLabel(),
            playEnabled = isPlayEnabled(),
            isFavorite = isFavoriteState(),
            showSeasonsBtn = host.detectedSeasonCount > 1,
            showScrapeBtn = true,
            showAllSourceBtn = true,
            sources = srcItems,
            lines = lineItems,
            activeLineIndex = activeLineIdx,
            episodes = epItems,
            cast = castMembers,
            descending = host.workbenchState.descending,
            topInsetDp = topDp,
            scrapeRevision = host.scrapeRevision,
            refreshSerial = ++serial,
        )
    }

    private fun pickPreferredChineseSynopsis(vararg candidates: String?): String {
        val cleaned = candidates.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
        if (cleaned.isEmpty()) return ""
        val zh = cleaned.firstOrNull { s -> s.any { ch -> ch in '一'..'鿿' } }
        return zh ?: cleaned.first()
    }
}
