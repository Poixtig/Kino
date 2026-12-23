// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import com.pilipala.marcomovie.SourceDisplayName
import com.pilipala.marcomovie.TvDetailHost
import com.pilipala.marcomovie.TvV17DetailScreen
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bridges [TvV17DetailScreen] metadata, source candidates, playback lines, and episodes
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
    }

    fun sync() {
        val a = host.host
        if (!a.isTvDevice() || composeView == null) return
        val v = host.video
        val density = max(0.5f, a.resources.displayMetrics.density)
        val topDp = max(36, (getTopInsetPx() / density).roundToInt())

        val tmdbBackdrop = host.resolvedTmdbArtwork?.backdropUrl?.trim().orEmpty()
        val backdrop = tmdbBackdrop
            .ifEmpty { getFallbackBackdrop().trim() }
            .ifEmpty { v.backdrop.trim() }
            .ifEmpty { v.poster.trim() }

        val title = getHeaderTitle().ifBlank { v.title }
        val year = getHeaderYear().ifBlank { v.year }
        val score = when {
            host.resolvedDouban > 0.0 -> "豆瓣 ${String.format("%.1f", host.resolvedDouban)}"
            host.resolvedTmdb > 0.0 -> "TMDB ${String.format("%.1f", host.resolvedTmdb)}"
            host.resolvedImdb > 0.0 -> "IMDb ${String.format("%.1f", host.resolvedImdb)}"
            v.doubanScore.isNotBlank() && v.doubanScore != "0" -> "豆瓣 ${v.doubanScore}"
            else -> ""
        }

        val pills = ArrayList<String>(5)
        if (year.isNotBlank()) pills.add(year)
        if (v.area.isNotBlank()) pills.add(v.area.trim())
        if (v.genre.isNotBlank()) pills.add(v.genre.trim())
        if (v.remarks.isNotBlank()) pills.add(v.remarks.trim())
        if (host.detectedSeasonCount > 1) pills.add("共 ${host.detectedSeasonCount} 季")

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

        val activeLineIdx = host.activeInlineLineIdx.coerceIn(0, max(0, v.lines.size - 1))
        val lineItems = v.lines.mapIndexed { idx, l ->
            ComposeDetailLineItem(
                index = idx,
                name = l.name,
                episodeCount = l.episodes.size,
                selected = idx == activeLineIdx,
            )
        }

        val bm = host.currentBookmark
        val activeLine = v.lines.getOrNull(activeLineIdx)
        val epItems = if (activeLine != null) {
            activeLine.episodes.mapIndexed { idx, ep ->
                val isCurrent = bm != null && bm.line == activeLine.name && bm.episode == ep.name
                val progress = if (isCurrent && bm != null && bm.duration > 0) {
                    (bm.position.toFloat() / bm.duration.toFloat()).coerceIn(0f, 1f)
                } else {
                    -1f
                }
                val watched = isCurrent && bm != null && bm.complete()
                val badge = when {
                    watched -> "已看"
                    isCurrent -> "上次"
                    else -> ""
                }
                ComposeDetailEpisodeItem(
                    originalIndex = idx,
                    lineIndex = activeLineIdx,
                    line = activeLine,
                    episode = ep,
                    displayTitle = ep.name.ifBlank { "第 ${idx + 1} 集" },
                    badge = badge,
                    isCurrent = isCurrent,
                    isWatched = watched,
                    progressFraction = progress,
                )
            }
        } else {
            emptyList()
        }

        val siteEyebrow = SourceDisplayName.format(a, host.site.name)

        uiState.value = KinoComposeDetailUiState(
            title = title,
            eyebrow = siteEyebrow,
            backdropUrl = backdrop,
            metaPills = pills,
            scoreBadge = score,
            synopsis = v.description.trim(),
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
            descending = host.workbenchState.descending,
            topInsetDp = topDp,
            refreshSerial = ++serial,
        )
    }
}
