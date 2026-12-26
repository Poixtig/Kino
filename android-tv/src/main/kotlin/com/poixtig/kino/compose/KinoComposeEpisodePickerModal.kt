// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Cms
import com.poixtig.kino.PlaybackControls
import com.poixtig.kino.SeriesScrapeStore
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvEpisodeMetadata
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.TvSeriesScraper
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoArtworkRuntime
import com.poixtig.kino.core.KinoPlaybackHost
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private object EpisodePickerMetaCache {
    private val map = ConcurrentHashMap<String, TvEpisodeMetadata>()

    fun get(key: String): TvEpisodeMetadata? = map[key]

    fun put(key: String, meta: TvEpisodeMetadata) {
        if (map.size > 240) {
            map.clear()
        }
        map[key] = meta
    }
}

/**
 * Dedicated TV Episode Picker modal using 100% native Jetpack Compose TV focus:
 * 1. Displays per-episode 16:9 HD still, episode badge, official title, and short overview.
 * 2. Pure native Compose focus (no onDispatchDpadKey interception) so every short DPAD tap
 *    moves and repaints immediately on Android TV Dialog windows.
 * 3. Closes cleanly via Back key.
 */
internal object KinoComposeEpisodePickerModal {

    fun show(
        a: KinoPlaybackHost,
        site: Cms.Site?,
        video: Cms.Video,
        line: Cms.Line,
        initialEpisodeIndex: Int,
        onDismiss: Runnable?,
    ): Dialog {
        val episodes = line.episodes ?: emptyList()
        val total = episodes.size
        val columns = when {
            total <= 3 -> total.coerceAtLeast(1)
            total <= 8 -> 3
            else -> 4
        }
        val safeInitial = if (initialEpisodeIndex in episodes.indices) initialEpisodeIndex else 0
        val siteKey = site?.key ?: ""
        val storedOverride = try {
            SeriesScrapeStore.load(a.asActivity(), siteKey, video.id ?: "", video.title ?: "", video.year)
        } catch (_: Throwable) {
            null
        }
        val scrapedLine = TvSeriesScraper.scrapeLine(
            video.title ?: "",
            line.name ?: "",
            episodes,
            storedOverride,
        )
        val fallbackStill = storedOverride?.backdropUrl?.trim().orEmpty()
            .ifEmpty { video.backdrop?.trim().orEmpty() }
            .ifEmpty { storedOverride?.posterUrl?.trim().orEmpty() }
            .ifEmpty { video.poster?.trim().orEmpty() }

        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-episode-picker"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        fun selectEpisode(idx: Int) {
            val target = episodes.getOrNull(idx) ?: return
            dlg.dismiss()
            try {
                target.media?.remove("_isoPlaylistId")
                target.media?.remove("_isoPlaylistLabel")
            } catch (_: Throwable) {
            }
            val targetSite = site ?: return
            if (a.isPlaybackActiveForVideo(video)) {
                PlaybackControls.markSleepTimerInPlaceSwitch()
                a.switchPlaybackEpisode(targetSite, video, line, target)
            } else {
                a.startPlaybackEpisode(targetSite, video, line, target)
            }
        }

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val isPlaybackActive = a.isAnyPlaybackActive()

        val cv = KinoComposeHostBridge.createComposeView(a) {
            EpisodePickerModalContent(
                activity = a,
                site = site,
                video = video,
                line = line,
                title = line.name?.trim().orEmpty().ifEmpty { "选集" },
                episodes = episodes,
                columns = columns,
                scrapedLine = scrapedLine,
                storedOverride = storedOverride,
                fallbackStillUrl = fallbackStill,
                currentIndex = safeInitial,
                isPlaybackActive = isPlaybackActive,
                onSelectEpisode = { idx -> selectEpisode(idx) },
            )
        }
        cv.isFocusable = false
        cv.isFocusableInTouchMode = false
        cv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

        KinoComposeHostBridge.attachToDialog(a.asActivity(), dlg, cv)
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.onWindowFocusGained = {
            cv.post {
                cv.getChildAt(0)?.requestFocus()
            }
        }
        dlg.setOnShowListener {
            cv.post {
                cv.getChildAt(0)?.requestFocus()
            }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.run()
        }
        focusToken = TvDialogFocusCoordinator.acquire(a, dlg)
        dlg.show()
        return dlg
    }
}

@Composable
private fun EpisodePickerModalContent(
    activity: KinoAppHost,
    site: Cms.Site?,
    video: Cms.Video,
    line: Cms.Line,
    title: String,
    episodes: List<Cms.Episode>,
    columns: Int,
    scrapedLine: TvSeriesScraper.ScrapedLine,
    storedOverride: SeriesScrapeStore.OverrideRecord?,
    fallbackStillUrl: String,
    currentIndex: Int,
    isPlaybackActive: Boolean,
    onSelectEpisode: (Int) -> Unit,
) {
    val total = episodes.size
    val safeTarget = if (total > 0) currentIndex.coerceIn(0, total - 1) else -1
    val initialScrollIdx = remember(safeTarget, columns) {
        if (safeTarget >= 0) ((safeTarget / columns) * columns - columns).coerceAtLeast(0) else 0
    }
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initialScrollIdx)
    val initialFocusRequester = remember { FocusRequester() }

    LaunchedEffect(safeTarget, total) {
        if (safeTarget in 0 until total) {
            delay(40)
            runCatching { initialFocusRequester.requestFocus() }
            delay(80)
            runCatching { initialFocusRequester.requestFocus() }
        }
    }

    val screenH = LocalConfiguration.current.screenHeightDp
    val maxPanelH = (screenH * 0.84f).coerceAtLeast(320f).dp
    val isSingleMovieFile = total == 1 && video.tag == "电影"

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 660.dp, max = 940.dp)
                .heightIn(max = maxPanelH)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(22.dp))
                .padding(horizontal = 24.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = "$title · 共 $total 集",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = "按返回键关闭",
                    style = TextStyle(
                        color = KinoComposeTokens.TextMuted,
                        fontSize = 12.sp,
                    ),
                )
            }

            if (total == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "暂无可选剧集",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 15.sp,
                        ),
                    )
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clipToBounds(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    itemsIndexed(episodes, key = { idx, _ -> idx }) { idx, ep ->
                        val scrapedEp = scrapedLine.atSourceIndex(idx)
                        val epNum = if (isSingleMovieFile) 1 else (scrapedEp?.episodeNumber ?: (idx + 1))
                        val episodeBadge = when {
                            isSingleMovieFile -> "正片"
                            scrapedEp?.isSpecial == true -> scrapedEp.specialLabel.ifBlank { "SP" }
                            scrapedEp?.isVarietyPeriod == true && scrapedEp.dateLabel.isNotBlank() -> scrapedEp.dateLabel
                            epNum > 0 -> String.format(Locale.US, "第 %02d 集", epNum)
                            else -> String.format(Locale.US, "%02d", idx + 1)
                        }
                        val overrideEpTitle =
                            if (epNum > 0) storedOverride?.officialEpisodeTitles?.get(epNum)?.takeIf { it.isNotBlank() } else null
                        val fallbackTitle = overrideEpTitle
                            ?: scrapedEp?.episodeTitle?.takeIf { it.isNotBlank() }
                            ?: scrapedEp?.cleanDisplayLabel?.takeIf { it.isNotBlank() }
                            ?: ep.name?.trim().orEmpty().ifBlank { episodeBadge }

                        EpisodePickerStillCard(
                            activity = activity,
                            site = site,
                            video = video,
                            lineName = line.name ?: "",
                            episode = ep,
                            scrapedEpisode = scrapedEp,
                            episodeNumber = epNum,
                            episodeBadge = episodeBadge,
                            fallbackTitle = fallbackTitle,
                            fallbackStillUrl = fallbackStillUrl,
                            isCurrent = idx == safeTarget,
                            isPlaybackActive = isPlaybackActive,
                            focusRequester = if (idx == safeTarget) initialFocusRequester else null,
                            onClick = { onSelectEpisode(idx) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpisodePickerStillCard(
    activity: KinoAppHost,
    site: Cms.Site?,
    video: Cms.Video,
    lineName: String,
    episode: Cms.Episode,
    scrapedEpisode: TvSeriesScraper.ScrapedEpisode?,
    episodeNumber: Int,
    episodeBadge: String,
    fallbackTitle: String,
    fallbackStillUrl: String,
    isCurrent: Boolean,
    isPlaybackActive: Boolean,
    focusRequester: FocusRequester?,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val borderColor = if (focused) Color.White else Color(0x18FFFFFF)
    val cardBg = when {
        focused -> Color.White
        isCurrent -> Color(0x22FFFFFF)
        else -> Color(0x14FFFFFF)
    }
    val cardShape = RoundedCornerShape(12.dp)

    val metaKey = "${site?.key.orEmpty()}|${video.id.orEmpty()}|$lineName|${episode.name}|$episodeNumber"
    var episodeMeta by remember(metaKey) {
        mutableStateOf(EpisodePickerMetaCache.get(metaKey))
    }

    DisposableEffect(activity, metaKey) {
        var cancelled = false
        val existing = EpisodePickerMetaCache.get(metaKey)
        if (existing != null) {
            episodeMeta = existing
        } else if (site != null && !isPlaybackActive) {
            try {
                KinoArtworkRuntime.submitEpisodeLookup {
                    if (cancelled) return@submitEpisodeLookup
                    val resolved = TvEpisodeMetadata.resolve(
                        activity.asActivity(),
                        site,
                        video,
                        episode,
                        scrapedEpisode,
                    )
                    if (!resolved.temporarilyUnavailable &&
                        (resolved.stillUrl.isNotBlank() || resolved.overview.isNotBlank() || resolved.title.isNotBlank())
                    ) {
                        EpisodePickerMetaCache.put(metaKey, resolved)
                    }
                    activity.uiHandler.post {
                        if (!cancelled) {
                            episodeMeta = resolved
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        onDispose {
            cancelled = true
        }
    }

    val resolvedStillUrl = episodeMeta?.stillUrl?.takeIf { it.isNotBlank() } ?: fallbackStillUrl
    val resolvedTitle = episodeMeta?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
    val resolvedOverview = episodeMeta?.overview?.trim().orEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.hasFocus }
            .tvConfirmKey {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .clip(cardShape)
            .background(cardBg, cardShape)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = borderColor,
                shape = cardShape,
            )
            .focusable()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(KinoComposeTokens.BgElevated),
        ) {
            if (resolvedStillUrl.isNotBlank()) {
                KinoPosterImage(
                    activity = activity,
                    url = resolvedStillUrl,
                    targetWidthPx = if (isPlaybackActive) 240 else 360,
                    targetHeightPx = if (isPlaybackActive) 135 else 202,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1.0f to Color(0xB804060A),
                            ),
                        ),
                    ),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(7.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB8080A10))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
            ) {
                BasicText(
                    text = episodeBadge,
                    style = TextStyle(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    ),
                )
            }
            if (isCurrent) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xE0F5C518))
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                ) {
                    BasicText(
                        text = "正在播放",
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color(0xFF0A0A0A),
                        ),
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            BasicText(
                text = resolvedTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = if (focused || isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (focused) Color(0xFF0A0B0F) else Color.White,
                ),
            )
            if (resolvedOverview.isNotBlank()) {
                BasicText(
                    text = resolvedOverview,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = if (focused) Color(0xFF334155) else KinoComposeTokens.TextSecondary,
                    ),
                )
            }
        }
    }
}
