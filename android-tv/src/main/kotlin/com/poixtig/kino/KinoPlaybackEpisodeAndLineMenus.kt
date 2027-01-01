// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.media.KinoIsoEngine
import java.util.Collections
import java.util.Locale

/**
 * Episode picker (cards, flat list, paged group list), Blu-ray ISO multi-playlist picker,
 * and live/fallback line & quality selector bubble extracted from [PlaybackControls].
 */
private val CHECK_PREFIX_REGEX = Regex("^✓\\s*")

object KinoPlaybackEpisodeAndLineMenus {

    private sealed class IsoPickerAction {
        data class SelectPlaylist(val item: KinoIsoEngine.IsoPlaylistItem) : IsoPickerAction()
        data object ToggleShowAll : IsoPickerAction()
        data object OpenOuterEpisodes : IsoPickerAction()
    }

    private fun formatIsoDuration(durationMs: Long): String {
        val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L -> String.format(Locale.US, "%d小时%02d分", hours, mins)
            mins > 0L && secs > 0L -> String.format(Locale.US, "%d分%02d秒", mins, secs)
            mins > 0L -> "${mins}分"
            else -> "${secs}秒"
        }
    }

    private fun formatIsoPlaylistRow(
        item: KinoIsoEngine.IsoPlaylistItem,
        isCurrent: Boolean
    ): String {
        val parts = ArrayList<String>(6)
        parts.add("${item.displayLabel} · ${formatIsoDuration(item.durationMs)}")
        if (item.mplsName.isNotEmpty()) {
            parts.add(item.mplsName)
        }
        if (item.videoSummary.isNotEmpty()) {
            parts.add(item.videoSummary)
        }
        if (item.clips.size > 1) {
            parts.add("${item.clips.size}段")
        }
        if (item.audioCount > 0 || item.subtitleCount > 0) {
            parts.add("${item.audioCount}音/${item.subtitleCount}字")
        }
        if (item.isMultiAngle && item.numAngles > 1) {
            parts.add("${item.numAngles}角度")
        }
        val base = parts.joinToString(" · ")
        return if (isCurrent) "$base（当前）" else base
    }

    @JvmStatic
    fun showIsoPlaylistPicker(
        controls: PlaybackControls,
        manifest: KinoIsoEngine.IsoDiscManifest,
        activePlaylistId: String?,
        showAll: Boolean,
        exitOnCancel: Boolean
    ) {
        val a = controls.a
        val resolved = controls.resolved
        val video = controls.video
        val lineIdx = controls.lineIndex()
        val outerLine =
            if (lineIdx >= 0 && video?.lines != null && lineIdx < video.lines.size) {
                video.lines[lineIdx]
            } else {
                null
            }
        val outerCount = outerLine?.episodes?.size ?: 0
        val currentId = activePlaylistId?.trim()?.uppercase(Locale.ROOT).orEmpty()

        val primaryItems = ArrayList<KinoIsoEngine.IsoPlaylistItem>()
        val playAllItems = ArrayList<KinoIsoEngine.IsoPlaylistItem>()
        val hiddenItems = ArrayList<KinoIsoEngine.IsoPlaylistItem>()
        for (p in manifest.playlists) {
            when (p.role) {
                KinoIsoEngine.IsoPlaylistRole.EPISODE,
                KinoIsoEngine.IsoPlaylistRole.FEATURE -> primaryItems.add(p)
                KinoIsoEngine.IsoPlaylistRole.PLAY_ALL -> playAllItems.add(p)
                KinoIsoEngine.IsoPlaylistRole.EXTRA,
                KinoIsoEngine.IsoPlaylistRole.DUPLICATE -> hiddenItems.add(p)
            }
        }

        val rows = ArrayList<PlayerBubble.Row>()
        val actions = ArrayList<IsoPickerAction>()
        var initialFocus = 0
        var foundCurrent = false

        if (primaryItems.isNotEmpty()) {
            val header = if (manifest.hasMultipleEpisodes) "蓝光剧集 / 正片" else "主正片"
            rows.add(PlayerBubble.Row.header(header))
            for (item in primaryItems) {
                val active = currentId.isNotEmpty() && item.mplsName.equals(currentId, ignoreCase = true)
                val actionIdx = actions.size
                if (active && !foundCurrent) {
                    initialFocus = actionIdx
                    foundCurrent = true
                }
                actions.add(IsoPickerAction.SelectPlaylist(item))
                rows.add(PlayerBubble.Row.item(actionIdx, formatIsoPlaylistRow(item, active), active))
            }
        }

        if (playAllItems.isNotEmpty()) {
            rows.add(PlayerBubble.Row.header("连播列表"))
            for (item in playAllItems) {
                val active = currentId.isNotEmpty() && item.mplsName.equals(currentId, ignoreCase = true)
                val actionIdx = actions.size
                if (active && !foundCurrent) {
                    initialFocus = actionIdx
                    foundCurrent = true
                }
                actions.add(IsoPickerAction.SelectPlaylist(item))
                rows.add(PlayerBubble.Row.item(actionIdx, formatIsoPlaylistRow(item, active), active))
            }
        }

        if (showAll && hiddenItems.isNotEmpty()) {
            rows.add(PlayerBubble.Row.header("花絮 / 短片 / 重复列表"))
            for (item in hiddenItems) {
                val active = currentId.isNotEmpty() && item.mplsName.equals(currentId, ignoreCase = true)
                val actionIdx = actions.size
                if (active && !foundCurrent) {
                    initialFocus = actionIdx
                    foundCurrent = true
                }
                actions.add(IsoPickerAction.SelectPlaylist(item))
                rows.add(PlayerBubble.Row.item(actionIdx, formatIsoPlaylistRow(item, active), active))
            }
        }

        if (hiddenItems.isNotEmpty() || outerCount > 1) {
            rows.add(PlayerBubble.Row.header("更多操作"))
        }
        if (hiddenItems.isNotEmpty()) {
            val toggleIdx = actions.size
            actions.add(IsoPickerAction.ToggleShowAll)
            val toggleLabel = if (showAll) {
                "仅显示正片与剧集（隐藏 ${hiddenItems.size} 个短片/重复）"
            } else {
                "显示全部播放列表（含 ${hiddenItems.size} 个花絮/短片/重复）"
            }
            rows.add(PlayerBubble.Row.item(toggleIdx, toggleLabel, false))
        }
        if (outerCount > 1) {
            val outerIdx = actions.size
            actions.add(IsoPickerAction.OpenOuterEpisodes)
            rows.add(PlayerBubble.Row.item(outerIdx, "切换其他碟片 / 外层选集（共 $outerCount 项）", false))
        }

        val banner = if (manifest.hasMultipleEpisodes) {
            "识别到 ${manifest.featureCount} 个正片播放列表（碟内共 ${manifest.playlists.size} 个）"
        } else {
            "碟内共 ${manifest.playlists.size} 个播放列表"
        }
        val title = if (manifest.hasMultipleEpisodes) "蓝光原盘 · 选集" else "蓝光原盘 · 播放列表"
        val onCancel: Runnable? = if (exitOnCancel) {
            Runnable {
                PlaybackControls.clearSleepTimerOnLeave()
                a.leavePlayback()
            }
        } else {
            null
        }

        controls.showStructuredBubble(
            title,
            banner,
            rows,
            initialFocus,
            PlayerBubble.IntAction { idx ->
                val act = actions.getOrNull(idx) ?: return@IntAction
                when (act) {
                    is IsoPickerAction.ToggleShowAll -> {
                        showIsoPlaylistPicker(controls, manifest, activePlaylistId, !showAll, exitOnCancel)
                    }
                    is IsoPickerAction.OpenOuterEpisodes -> {
                        chooseOuterEpisodes(controls)
                    }
                    is IsoPickerAction.SelectPlaylist -> {
                        val target = act.item
                        if (resolved != null) {
                            try {
                                resolved.media?.put("_isoPlaylistId", target.mplsName)
                                resolved.media?.put("_isoPlaylistLabel", target.displayLabel)
                            } catch (_: Exception) {
                            }
                            a.resumeAt = 0
                            PlaybackControls.markSleepTimerInPlaceSwitch()
                            a.toast("正在加载 ${target.displayLabel} (${target.mplsName})")
                            a.playerPage(controls.site, controls.video, resolved)
                        }
                    }
                }
            },
            "",
            true,
            onCancel
        )
    }

    @JvmStatic
    fun buildEpisodePickerLabels(
        controls: PlaybackControls,
        line: Cms.Line?,
        start: Int,
        count: Int
    ): Array<String> {
        if (count <= 0) return emptyArray()
        val episodes = line?.episodes
        if (episodes == null) return Array(count) { "" }
        val a = controls.a
        val site = controls.site
        val video = controls.video
        var scraped: TvSeriesScraper.ScrapedLine? = null
        var hasOverrideOrScrambled = false
        if (a != null && a.isTvDevice()) {
            val ov = SeriesScrapeStore.load(
                a,
                site?.key ?: "",
                video?.id ?: "",
                video?.title ?: ""
            )
            scraped = TvSeriesScraper.scrapeLine(
                video?.title ?: "",
                line.name ?: "",
                episodes,
                ov
            )
            hasOverrideOrScrambled = ov != null || scraped?.sourceOrderScrambled == true
        }
        return Array(count) { i ->
            val epIdx = start + i
            if (epIdx < 0 || epIdx >= episodes.size) {
                ""
            } else {
                val ep = episodes[epIdx]
                val item = scraped?.atSourceIndex(epIdx)
                if (item != null) {
                    TvSeriesScraper.formatGridEpisodeLabel(item, false, hasOverrideOrScrambled)
                } else {
                    ep?.name ?: ""
                }
            }
        }
    }

    @JvmStatic
    fun chooseEpisodes(controls: PlaybackControls) {
        val mountedUrl = controls.a.player?.getActiveIsoMountedUrl()
        if (!mountedUrl.isNullOrEmpty()) {
            val manifest = BlurayIsoProxy.getManifestForMountedUrl(mountedUrl)
            if (manifest != null && manifest.playlists.size > 1) {
                val activeId = BlurayIsoProxy.getActivePlaylistId(mountedUrl)
                showIsoPlaylistPicker(
                    controls = controls,
                    manifest = manifest,
                    activePlaylistId = activeId,
                    showAll = false,
                    exitOnCancel = false,
                )
                return
            }
        }
        chooseOuterEpisodes(controls)
    }

    private fun chooseOuterEpisodes(controls: PlaybackControls) {
        val a = controls.a
        val video = controls.video
        val l = controls.lineIndex()
        if (l < 0 || video == null || video.lines == null || l >= video.lines.size) {
            controls.message("此内容没有可切换的剧集。")
            return
        }
        val line = video.lines[l]
        if (line == null || line.episodes == null) {
            controls.message("此内容没有可切换的剧集。")
            return
        }
        val total = line.episodes.size
        val current = controls.episodeIndex()
        if (a.isTvDevice() && total > 0) {
            val useEpisodeCards = a.prefs?.getBoolean(Prefs.TV_EPISODE_CARDS, true) ?: true
            val ov = SeriesScrapeStore.load(
                a,
                controls.site?.key ?: "",
                video.id ?: "",
                video.title ?: "",
            )
            val scrapedLine = TvSeriesScraper.scrapeLine(
                video.title ?: "",
                line.name ?: "",
                line.episodes,
                ov,
            )
            val hasOverrideOrScrambled = ov != null || scrapedLine?.sourceOrderScrambled == true
            val drawerEpisodes = ArrayList<com.poixtig.kino.compose.PlaybackDrawerEpisodeItem>(total)
            for (i in 0 until total) {
                val ep = line.episodes[i]
                val scrapedEp = scrapedLine?.atSourceIndex(i)
                val label = if (scrapedEp != null) {
                    TvSeriesScraper.formatGridEpisodeLabel(scrapedEp, false, hasOverrideOrScrambled)
                } else {
                    ep?.name ?: "第 ${i + 1} 集"
                }
                val epBadge = when {
                    scrapedEp != null && scrapedEp.episodeNumber > 0 ->
                        String.format(java.util.Locale.ROOT, "%02d", scrapedEp.episodeNumber)
                    scrapedEp != null && scrapedEp.isSpecial -> "SP"
                    else -> String.format(java.util.Locale.ROOT, "%02d", i + 1)
                }
                val sourceMeta = TvEpisodeMetadata.fromSource(ep)
                val durationLabel = KinoEpisodeFocusCardTextSupport.extractDurationLabel(ep, sourceMeta)
                val sizeLabel = KinoEpisodeFocusCardTextSupport.extractFileSizeLabel(ep)
                val metaParts = ArrayList<String>(2)
                if (durationLabel.isNotBlank()) metaParts.add(durationLabel)
                if (sizeLabel.isNotBlank()) metaParts.add(sizeLabel)
                drawerEpisodes.add(
                    com.poixtig.kino.compose.PlaybackDrawerEpisodeItem(
                        index = i,
                        label = label,
                        isCurrent = (i == current),
                        episodeBadge = epBadge,
                        episode = ep,
                        scrapedEpisode = scrapedEp,
                        initialStillUrl = sourceMeta.stillUrl,
                        initialTitle = sourceMeta.title,
                        initialOverview = sourceMeta.overview,
                        metaLabel = metaParts.joinToString(" · "),
                    ),
                )
            }
            val drawerLines = ArrayList<com.poixtig.kino.compose.PlaybackDrawerLineItem>(video.lines.size)
            for (li in video.lines.indices) {
                val ln = video.lines[li] ?: continue
                drawerLines.add(
                    com.poixtig.kino.compose.PlaybackDrawerLineItem(
                        index = li,
                        name = ln.name ?: "线路 ${li + 1}",
                        episodeCount = ln.episodes?.size ?: 0,
                        isCurrent = (li == l),
                    ),
                )
            }
            controls.dialogOpen = true
            val shown = com.poixtig.kino.compose.KinoComposePlaybackDrawer.show(
                host = a,
                title = video.title ?: "快捷选集与换线",
                activeLineName = line.name ?: "默认",
                episodes = drawerEpisodes,
                lines = drawerLines,
                initialTab = 0,
                site = controls.site,
                video = video,
                showRichCards = useEpisodeCards,
                onSelectEpisode = { epIdx ->
                    if (epIdx in 0 until line.episodes.size) {
                        val nextEp = line.episodes[epIdx]
                        try {
                            nextEp?.media?.remove("_isoPlaylistId")
                            nextEp?.media?.remove("_isoPlaylistLabel")
                        } catch (_: Exception) {
                        }
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(controls.site, video, line, nextEp, 0)
                    }
                },
                onSelectLine = { lineIdx ->
                    if (lineIdx in 0 until video.lines.size && lineIdx != l) {
                        val targetLine = video.lines[lineIdx]
                        val targetEps = targetLine?.episodes
                        if (targetLine != null && !targetEps.isNullOrEmpty()) {
                            val safeIdx = current.coerceIn(0, targetEps.lastIndex)
                            val matched = targetEps[safeIdx]
                            val activePlayer = a.player
                            val resumePos =
                                if (a.prepared && activePlayer != null) {
                                    activePlayer.getCurrentPosition()
                                } else {
                                    0
                                }
                            a.toast("已切至 ${targetLine.name ?: "新线路"}")
                            PlaybackControls.markSleepTimerInPlaceSwitch()
                            a.changeEpisode(controls.site, video, targetLine, matched, resumePos)
                        }
                    }
                },
                onDismiss = {
                    controls.dialogOpen = false
                    if (a.playbackControls === controls) {
                        controls.restoreToolbarFocusAfterSubmenu()
                        a.scheduleHide()
                    }
                },
            )
            if (shown != null) return
            controls.dialogOpen = false
        }
        val useEpisodeCards = a.prefs?.getBoolean(Prefs.TV_EPISODE_CARDS, true) ?: true
        if (total > 0 && useEpisodeCards) {
            val desc = a.prefs?.getBoolean(Prefs.EPISODES_DESCENDING, false) ?: false
            val page = EpisodeSelection.pageFor(Math.max(0, current), total, desc)
            controls.dialogOpen = true
            TvDetailHost.showEpisodesDialog(
                a,
                controls.site,
                video,
                l,
                page,
                Runnable {
                    controls.dialogOpen = false
                    if (a.playbackControls === controls) {
                        controls.restoreToolbarFocusAfterSubmenu()
                        a.scheduleHide()
                    }
                }
            )
            return
        }
        if (total <= PlaybackControls.EPISODE_GROUP_SIZE) {
            val labels = buildEpisodePickerLabels(controls, line, 0, total)
            controls.choose(
                "${line.name ?: ""} · 选集",
                labels,
                current,
                PlayerBubble.IntAction { i ->
                    if (i >= 0 && i < line.episodes.size) {
                        val nextEp = line.episodes[i]
                        try {
                            nextEp?.media?.remove("_isoPlaylistId")
                            nextEp?.media?.remove("_isoPlaylistLabel")
                        } catch (_: Exception) {
                        }
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(controls.site, video, line, nextEp, 0)
                    }
                }
            )
            return
        }
        val page = EpisodeSelection.pageFor(Math.max(0, current), total, false)
        chooseEpisodePage(controls, line, page)
    }

    @JvmStatic
    fun chooseEpisodePage(controls: PlaybackControls, line: Cms.Line?, page: Int) {
        val episodes = line?.episodes
        if (line == null || episodes == null || episodes.isEmpty()) return
        val total = episodes.size
        val groupSize = PlaybackControls.EPISODE_GROUP_SIZE
        val groups = Math.max(1, (total + groupSize - 1) / groupSize)
        val safePage = Math.max(0, Math.min(page, groups - 1))
        val start = safePage * groupSize
        val end = Math.min(total, start + groupSize)
        val count = end - start
        val epLabels = buildEpisodePickerLabels(controls, line, start, count)
        val labels = Array(count + 1) { "" }
        labels[0] = "切换选集分组（当前 ${start + 1}-$end / 共 $total 集）"
        val current = controls.episodeIndex()
        var selected = 0
        for (i in 0 until count) {
            val epIndex = start + i
            labels[i + 1] = epLabels[i]
            if (epIndex == current) selected = i + 1
        }
        controls.choose(
            "${line.name ?: ""} · 选集 (${start + 1}-$end)",
            labels,
            selected,
            PlayerBubble.IntAction { i ->
                if (i == 0) {
                    chooseEpisodeGroupList(controls, line, safePage)
                } else {
                    val target = start + (i - 1)
                    if (target in 0 until total) {
                        val nextEp = episodes[target]
                        try {
                            nextEp?.media?.remove("_isoPlaylistId")
                            nextEp?.media?.remove("_isoPlaylistLabel")
                        } catch (_: Exception) {
                        }
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        controls.a.changeEpisode(
                            controls.site,
                            controls.video,
                            line,
                            nextEp,
                            0
                        )
                    }
                }
            }
        )
    }

    @JvmStatic
    fun chooseEpisodeGroupList(controls: PlaybackControls, line: Cms.Line?, currentGroup: Int) {
        val episodes = line?.episodes
        if (line == null || episodes == null || episodes.isEmpty()) return
        val total = episodes.size
        val groupSize = PlaybackControls.EPISODE_GROUP_SIZE
        val groups = Math.max(1, (total + groupSize - 1) / groupSize)
        val groupLabels = Array(groups) { g ->
            val gStart = g * groupSize + 1
            val gEnd = Math.min(total, (g + 1) * groupSize)
            "第 $gStart - $gEnd 集"
        }
        controls.choose(
            "${line.name ?: ""} · 选择分组",
            groupLabels,
            currentGroup,
            PlayerBubble.IntAction { g -> chooseEpisodePage(controls, line, g) }
        )
    }

    @JvmStatic
    fun chooseLineBubble(controls: PlaybackControls, onCancelBack: Runnable?) {
        val a = controls.a
        val site = controls.site
        val video = controls.video
        val resolved = controls.resolved
        val qualities = resolved?.media?.optJSONArray("qualities")
        val qCount = if (qualities != null && qualities.length() > 1) qualities.length() else 0
        val activePlayer = a.player
        val videoTracks: List<String> =
            if (activePlayer != null && a.prepared) {
                activePlayer.trackLabels(2) ?: Collections.emptyList()
            } else {
                Collections.emptyList()
            }
        val vTrackMenuCount = if (videoTracks.size > 1) videoTracks.size + 1 else 0
        val isLiveMode = site != null && "live" == site.key
        val canCrossSearch =
            video != null &&
                video.title != null &&
                video.title.trim().isNotEmpty() &&
                !isLiveMode
        val canEpg = isLiveMode && (a.liveSession?.index ?: -1) >= 0
        val lineCount = if (video != null && video.lines != null) video.lines.size else 0
        if (lineCount == 0 && qCount == 0 && vTrackMenuCount == 0 && !canCrossSearch && !canEpg) {
            controls.message("此内容只有当前地址。", onCancelBack)
            return
        }
        val groupCount =
            (if (lineCount > 0) 1 else 0) +
                (if (qCount > 0 || vTrackMenuCount > 0) 1 else 0) +
                (if (canEpg) 1 else 0) +
                (if (canCrossSearch) 1 else 0)
        val useHeaders = groupCount > 1
        val rows = ArrayList<PlayerBubble.Row>()
        var nextActionIdx = 0

        // 1. 本片可选线路 first (active line marked and focused on open)
        val curLineIdx = controls.lineIndex()
        val lineStart = nextActionIdx
        if (lineCount > 0 && video?.lines != null) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本片线路"))
            for (i in 0 until lineCount) {
                val active = i == curLineIdx
                val name = video.lines[i]?.name ?: ""
                rows.add(
                    PlayerBubble.Row.item(
                        nextActionIdx++,
                        if (active) "$name（当前）" else name,
                        active
                    )
                )
            }
        }

        // 2. 清晰度与视频轨 second
        val qStart = nextActionIdx
        val currentQualityIdx = resolved?.media?.optInt("_qualityIdx", 0) ?: 0
        if (qCount > 0 || vTrackMenuCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"))
        }
        val qPrefix = if (isLiveMode) "直播源 · " else "画质 · "
        if (qualities != null) {
            for (q in 0 until qCount) {
                val qObj = qualities.optJSONObject(q)
                val qName = qObj?.optString("name", "线路 ${q + 1}") ?: "线路 ${q + 1}"
                val activeQ = q == currentQualityIdx
                rows.add(
                    PlayerBubble.Row.item(
                        nextActionIdx++,
                        qPrefix + qName + if (activeQ) "（当前）" else "",
                        activeQ
                    )
                )
            }
        }
        val vTrackStart = nextActionIdx
        if (vTrackMenuCount > 0) {
            var anyChecked = false
            for (vt in videoTracks) {
                if (vt != null && vt.startsWith("✓")) {
                    anyChecked = true
                    break
                }
            }
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · 自动优选画质", !anyChecked))
            val checkPrefix = CHECK_PREFIX_REGEX
            for (vt in videoTracks) {
                val checked = vt != null && vt.startsWith("✓")
                val clean = vt?.replaceFirst(checkPrefix, "") ?: ""
                rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · $clean", checked))
            }
        }

        val epgIndex = if (canEpg) nextActionIdx else -1
        if (canEpg) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("直播节目单"))
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "节目单与回看 (EPG)", false))
        }

        // 3. 搜索同名其他片源 at bottom
        val crossSearchIndex = if (canCrossSearch) nextActionIdx else -1
        if (canCrossSearch && video != null) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("其他片源"))
            rows.add(
                PlayerBubble.Row.item(
                    nextActionIdx++,
                    "搜索同名其他片源 · ${video.title}",
                    false
                )
            )
        }

        val initialFocus =
            if (lineCount > 0) {
                lineStart + Math.max(0, Math.min(lineCount - 1, curLineIdx))
            } else if (qCount > 0) {
                qStart + Math.max(0, Math.min(qCount - 1, currentQualityIdx))
            } else if (vTrackMenuCount > 0) {
                vTrackStart
            } else {
                0
            }

        val panelTitle =
            if (lineCount > 0 && (qCount > 0 || vTrackMenuCount > 0)) {
                "线路 / 画质"
            } else if (lineCount > 0) {
                "线路"
            } else if (qCount > 0 || vTrackMenuCount > 0) {
                "清晰度 / 画质"
            } else {
                "片源"
            }

        controls.showStructuredBubble(
            panelTitle,
            "",
            rows,
            initialFocus,
            PlayerBubble.IntAction { i ->
                if (epgIndex >= 0 && i == epgIndex) {
                    LiveController.showEpgAndCatchupDialog(a)
                    return@IntAction
                }
                if (crossSearchIndex >= 0 && i == crossSearchIndex && video != null) {
                    PlaybackControls.clearSleepTimerOnLeave()
                    a.leavePlayback()
                    a.crossSearch(Cms.searchTitle(video))
                    return@IntAction
                }
                if (vTrackMenuCount > 0 && i >= vTrackStart && i < vTrackStart + vTrackMenuCount) {
                    val vtChoice = i - vTrackStart
                    val curPlayer = a.player
                    if (curPlayer != null && a.prepared) {
                        curPlayer.selectTrack(2, if (vtChoice == 0) -1 else vtChoice - 1)
                        a.toast(
                            if (vtChoice == 0) "已切换为自动优选画质" else "已锁定所选视频画质轨道"
                        )
                    }
                    return@IntAction
                }
                val qChoice = i - qStart
                if (qChoice in 0 until qCount && qualities != null && resolved != null) {
                    val qObj = qualities.optJSONObject(qChoice)
                    if (qObj != null) {
                        val nextUrl = qObj.optString("url", "")
                        if (nextUrl.isNotEmpty()) {
                            try {
                                resolved.media?.put("_qualityIdx", qChoice)
                            } catch (_: Exception) {
                            }
                            PlaybackController.applyCandidateHeaders(site, resolved, qObj)
                            val curPlayer = a.player
                            a.resumeAt =
                                if (!isLiveMode && a.prepared && curPlayer != null) {
                                    curPlayer.getCurrentPosition()
                                } else {
                                    0
                                }
                            PlaybackControls.markSleepTimerInPlaceSwitch()
                            if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl) && video != null) {
                                LiveController.playEmbyLiveAsync(a, site, video, resolved, nextUrl)
                            } else {
                                resolved.url = LocalProxy.rewrite(nextUrl)
                                a.playerPage(site, video, resolved)
                            }
                        }
                    }
                    return@IntAction
                }
                val lineIdx = i - lineStart
                if (lineIdx in 0 until lineCount && video?.lines != null) {
                    val line = video.lines[lineIdx]
                    if (line != null && line.episodes != null && line.episodes.isNotEmpty()) {
                        val prevEp = a.activeEpisode ?: resolved
                        val ov = SeriesScrapeStore.load(
                            a,
                            site?.key ?: "",
                            video.id ?: "",
                            video.title ?: ""
                        )
                        var matched = TvSeriesScraper.findMatchingEpisodeAcrossLines(
                            video.title ?: "",
                            line,
                            a.activeLine,
                            prevEp,
                            ov
                        )
                        if (matched == null) {
                            val n = Math.min(
                                Math.max(0, controls.episodeIndex()),
                                line.episodes.size - 1
                            )
                            matched = line.episodes[n]
                        }
                        val prevName = prevEp?.name?.trim() ?: ""
                        val nextName = matched?.name?.trim() ?: ""
                        if (nextName.isNotEmpty() && !nextName.equals(prevName, ignoreCase = true)) {
                            a.toast("已切至 ${line.name} · $nextName")
                        }
                        val curPlayer = a.player
                        val resumePos =
                            if (!isLiveMode && a.prepared && curPlayer != null) {
                                curPlayer.getCurrentPosition()
                            } else {
                                0
                            }
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(site, video, line, matched, resumePos)
                    }
                }
            },
            "",
            true,
            onCancelBack
        )
    }
}
