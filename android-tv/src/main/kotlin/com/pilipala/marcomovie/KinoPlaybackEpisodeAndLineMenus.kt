// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Collections

/**
 * Episode picker (cards, flat list, paged group list) and live/fallback line & quality
 * selector bubble extracted from [PlaybackControls].
 */
private val CHECK_PREFIX_REGEX = Regex("^✓\\s*")

object KinoPlaybackEpisodeAndLineMenus {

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
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(controls.site, video, line, line.episodes[i], 0)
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
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        controls.a.changeEpisode(
                            controls.site,
                            controls.video,
                            line,
                            episodes[target],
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
        val videoTracks: List<String> =
            if (a.player != null && a.prepared) {
                a.player.trackLabels(2) ?: Collections.emptyList()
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
        val canEpg = isLiveMode && a.liveSession != null && a.liveSession.index >= 0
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
                    if (a.player != null && a.prepared) {
                        a.player.selectTrack(2, if (vtChoice == 0) -1 else vtChoice - 1)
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
                            a.resumeAt =
                                if (!isLiveMode && a.prepared && a.player != null) {
                                    a.player.getCurrentPosition()
                                } else {
                                    0
                                }
                            PlaybackControls.markSleepTimerInPlaceSwitch()
                            if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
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
                        val resumePos =
                            if (!isLiveMode && a.prepared && a.player != null) {
                                a.player.getCurrentPosition()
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
