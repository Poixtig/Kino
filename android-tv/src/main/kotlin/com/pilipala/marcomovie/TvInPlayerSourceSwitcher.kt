// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import android.util.TypedValue
import android.widget.Button
import android.widget.TextView
import java.util.Collections
import java.util.Objects
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/**
 * In-player line, quality, and aggregated same-title source switcher for TV playback and
 * [MiniDetails], preserving the active playback timestamp via [MainActivity.changeEpisode] without
 * exiting playback to global search.
 */
internal object TvInPlayerSourceSwitcher {
    private val RX_CHECKMARK_PREFIX = Pattern.compile("^✓\\s*")

    class TargetResolution(
        @JvmField val line: Cms.Line,
        @JvmField val episode: Cms.Episode,
        resumePosMs: Int,
    ) {
        @JvmField val resumePosMs: Int = maxOf(0, resumePosMs)
    }

    private val DIALOG_GENERATION = AtomicInteger(0)
    private val SOURCE_SELECTION = AtomicInteger()

    fun interface WarmListener {
        fun accept(found: Boolean)
    }

    @JvmStatic
    fun resolveInPlaceSourceTarget(
        seriesTitle: String?,
        targetVideo: Cms.Video?,
        preferredLine: String?,
        fromLine: Cms.Line?,
        fromEpisode: Cms.Episode?,
        targetOv: SeriesScrapeStore.OverrideRecord?,
        fromOv: SeriesScrapeStore.OverrideRecord?,
        currentPosMs: Int,
    ): TargetResolution? {
        if (targetVideo == null || targetVideo.lines.isNullOrEmpty()) return null
        val lineIdx =
            TvDetailHost.readyLineIndex(
                targetVideo.lines,
                SourcePreferences.matchPreferredLineIndex(targetVideo.lines, preferredLine),
            )
        val count = targetVideo.lines.size
        for (offset in 0 until count) {
            val line = targetVideo.lines[(lineIdx + offset) % count]
            val ep =
                matchingReadyEpisode(
                    seriesTitle,
                    line,
                    targetOv,
                    fromLine,
                    fromEpisode,
                    fromOv,
                )
            if (ep != null) return TargetResolution(line, ep, maxOf(0, currentPosMs))
        }
        return null
    }

    private fun matchingReadyEpisode(
        title: String?,
        line: Cms.Line?,
        targetOv: SeriesScrapeStore.OverrideRecord?,
        fromLine: Cms.Line?,
        from: Cms.Episode?,
        fromOv: SeriesScrapeStore.OverrideRecord?,
    ): Cms.Episode? {
        if (line == null || Cms.pendingLine(line) || line.episodes.isEmpty()) return null
        val preferred =
            TvSeriesScraper.findMatchingEpisodeAcrossSources(
                title,
                line,
                targetOv,
                fromLine,
                from,
                fromOv,
            )
        val expected = if (from == null) -1 else TvSeriesScraper.extractEpisodeNumber(from.name)
        val season = if (from == null) -1 else TvSeriesScraper.extractSeasonNumber(from.name)
        if (eligibleEpisode(preferred, expected, season)) return preferred
        for (e in line.episodes) {
            if (eligibleEpisode(e, expected, season)) return e
        }
        return null
    }

    private fun eligibleEpisode(ep: Cms.Episode?, expected: Int, season: Int): Boolean {
        if (ep == null || Cms.pendingLinkNotice(ep.name) || !Cms.hasEpisodeTarget(ep.url)) {
            return false
        }
        if (expected > 0 && TvSeriesScraper.extractEpisodeNumber(ep.name) != expected) return false
        val targetSeason = TvSeriesScraper.extractSeasonNumber(ep.name)
        return season <= 0 || targetSeason <= 0 || targetSeason == season
    }

    @JvmStatic
    fun buildMiniSwitchButton(a: MainActivity, controls: PlaybackControls): Button {
        val btn =
            DetailScreen.glassNavButton(a, "换源 / 线路", "mini-switch-source", false) {
                chooseLineOrSource(a, controls, null)
            }
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        btn.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(10f))
        return btn
    }

    @JvmStatic
    fun chooseLineOrSource(a: MainActivity?, controls: PlaybackControls?, onCancelBack: Runnable?) {
        chooseLineOrSourceInternal(a, controls, onCancelBack, false, "")
    }

    private fun chooseLineOrSourceInternal(
        a: MainActivity?,
        controls: PlaybackControls?,
        onCancelBack: Runnable?,
        explicitScanning: Boolean,
        focusedLabel: String,
    ) {
        if (a == null || controls == null) return
        val openGen = DIALOG_GENERATION.incrementAndGet()
        val site = controls.site
        val video = controls.video
        val resolved = controls.resolved

        val qualities = resolved?.media?.optJSONArray("qualities")
        val qCount = if (qualities != null && qualities.length() > 1) qualities.length() else 0
        val videoTracks: List<String> =
            if (a.player != null && a.prepared) a.player!!.trackLabels(2)
            else Collections.emptyList()
        val vTrackMenuCount = if (videoTracks.size > 1) videoTracks.size + 1 else 0
        val isLiveMode = site != null && "live" == site.key
        val canCrossSource = video != null && !video.title.isNullOrBlank() && !isLiveMode
        val canEpg = isLiveMode && a.liveSession != null && a.liveSession!!.index >= 0
        val lineCount = video?.lines?.size ?: 0

        val altSources = ArrayList<TvDetailHost.SourceCandidate>()
        if (canCrossSource && video != null) {
            val listedSites = HashSet<String>()
            val curSiteKey = site?.key ?: ""
            for (c in TvDetailHost.getCachedAggregatedSources(a, video)) {
                if (c != null &&
                    c.site != null &&
                    !Objects.equals(curSiteKey, c.site.key) &&
                    listedSites.add(c.site.key)
                ) {
                    altSources.add(c)
                }
            }
        }

        if (lineCount == 0 && qCount == 0 && vTrackMenuCount == 0 && !canCrossSource && !canEpg) {
            controls.message("此内容只有当前地址。", onCancelBack)
            return
        }

        val groupCount =
            (if (lineCount > 0) 1 else 0) +
                (if (qCount > 0 || vTrackMenuCount > 0) 1 else 0) +
                (if (canEpg) 1 else 0) +
                (if (canCrossSource) 1 else 0)
        val useHeaders = groupCount > 1
        val rows = ArrayList<PlayerBubble.Row>()
        var nextActionIdx = 0

        // 1. 本片线路
        val curLineIdx = controls.lineIndex()
        val lineStart = nextActionIdx
        if (lineCount > 0 && video != null) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("本片线路"))
            for (i in 0 until lineCount) {
                val active = i == curLineIdx
                val l = video.lines[i]
                var name =
                    if (l != null) TvSeriesScraper.cleanLineDisplayName(l.name)
                    else "线路 ${i + 1}"
                if (name.isEmpty()) name = "线路 ${i + 1}"
                val quality = TvSeriesScraper.extractLineAndSourceQualityTag("", "", l)
                val epCnt = l?.episodes?.size ?: 0
                val label = StringBuilder(name)
                if (quality.isNotEmpty()) label.append(" · ").append(quality)
                if (epCnt > 1) label.append(" · ").append(epCnt).append("集")
                if (active) label.append("（当前）")
                rows.add(PlayerBubble.Row.item(nextActionIdx++, label.toString(), active))
            }
        }

        // 2. 清晰度 / 视频轨
        val qStart = nextActionIdx
        val currentQualityIdx = resolved?.media?.optInt("_qualityIdx", 0) ?: 0
        if (qCount > 0 || vTrackMenuCount > 0) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"))
        }
        val qPrefix = if (isLiveMode) "直播源 · " else "画质 · "
        for (q in 0 until qCount) {
            val qObj = qualities?.optJSONObject(q)
            val qName = qObj?.optString("name", "线路 ${q + 1}") ?: "线路 ${q + 1}"
            val activeQ = q == currentQualityIdx
            rows.add(
                PlayerBubble.Row.item(
                    nextActionIdx++,
                    "$qPrefix$qName${if (activeQ) "（当前）" else ""}",
                    activeQ,
                ),
            )
        }
        val vTrackStart = nextActionIdx
        if (vTrackMenuCount > 0) {
            val anyChecked = videoTracks.any { it.startsWith("✓") }
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · 自动优选画质", !anyChecked))
            for (vt in videoTracks) {
                val checked = vt.startsWith("✓")
                val clean = RX_CHECKMARK_PREFIX.matcher(vt).replaceFirst("")
                rows.add(PlayerBubble.Row.item(nextActionIdx++, "视频轨 · $clean", checked))
            }
        }

        val epgIndex = if (canEpg) nextActionIdx else -1
        if (canEpg) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("直播节目单"))
            rows.add(PlayerBubble.Row.item(nextActionIdx++, "节目单与回看 (EPG)", false))
        }

        // 3. 同名其他片源 (原地无缝切换并续接当前进度)
        val altStart = nextActionIdx
        val altCount = altSources.size
        var scanMoreIdx = -1
        var crossSearchIdx = -1
        if (canCrossSource && video != null) {
            if (useHeaders) rows.add(PlayerBubble.Row.header("同名其他片源（保持进度原地切换）"))
            for (i in 0 until altCount) {
                rows.add(
                    PlayerBubble.Row.item(nextActionIdx++, formatAltSourceRow(altSources[i]), false),
                )
            }
            scanMoreIdx = nextActionIdx++
            rows.add(
                PlayerBubble.Row.item(
                    scanMoreIdx,
                    if (altCount == 0) "↻ 后台并发搜索同名片源" else "↻ 刷新 / 扫描更多同名片源",
                    false,
                ),
            )
            crossSearchIdx = nextActionIdx++
            rows.add(PlayerBubble.Row.item(crossSearchIdx, "离开播放去全局搜索 · ${video.title}", false))
        }

        var initialFocus =
            when {
                lineCount > 0 -> lineStart + maxOf(0, minOf(lineCount - 1, curLineIdx))
                qCount > 0 -> qStart + maxOf(0, minOf(qCount - 1, currentQualityIdx))
                vTrackMenuCount > 0 -> vTrackStart
                altCount > 0 -> altStart
                else -> 0
            }

        if (focusedLabel.isNotEmpty()) {
            for (row in rows) {
                if (row.actionIndex >= 0 && focusedLabel == row.label) {
                    initialFocus = row.actionIndex
                    break
                }
            }
        }

        val statusBanner =
            when {
                explicitScanning -> "正在并发扫描更多同名片源，匹配到新片源后将自动刷新"
                canCrossSource && altCount == 0 -> "正在后台匹配同名片源，匹配后可直接原地切源续播"
                else -> ""
            }

        val panelTitle =
            when {
                altCount > 0 -> "换源 / 线路 / 画质"
                lineCount > 0 && (qCount > 0 || vTrackMenuCount > 0) -> "线路 / 画质"
                lineCount > 0 -> "线路与换源"
                else -> "清晰度 / 片源"
            }

        controls.showStructuredBubble(
            panelTitle,
            statusBanner,
            rows,
            initialFocus,
            { i ->
                val selection = SOURCE_SELECTION.incrementAndGet()
                if (epgIndex >= 0 && i == epgIndex) {
                    LiveController.showEpgAndCatchupDialog(a)
                    return@showStructuredBubble
                }
                if (scanMoreIdx >= 0 && i == scanMoreIdx && video != null) {
                    a.toast("正在并发匹配《${video.title}》同名片源…")
                    chooseLineOrSourceInternal(a, controls, onCancelBack, true, "")
                    return@showStructuredBubble
                }
                if (crossSearchIdx >= 0 && i == crossSearchIdx && video != null) {
                    PlaybackControls.clearSleepTimerOnLeave()
                    a.leavePlayback()
                    a.crossSearch(Cms.searchTitle(video))
                    return@showStructuredBubble
                }
                if (altCount > 0 && i >= altStart && i < altStart + altCount) {
                    switchToSourceInPlace(a, controls, altSources[i - altStart], selection)
                    return@showStructuredBubble
                }
                if (vTrackMenuCount > 0 && i >= vTrackStart && i < vTrackStart + vTrackMenuCount) {
                    val vtChoice = i - vTrackStart
                    val player = a.player
                    if (player != null && a.prepared) {
                        player.selectTrack(2, if (vtChoice == 0) -1 else vtChoice - 1)
                        a.toast(if (vtChoice == 0) "已切换为自动优选画质" else "已锁定所选视频画质轨道")
                    }
                    return@showStructuredBubble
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
                            val player = a.player
                            a.resumeAt =
                                if (!isLiveMode && a.prepared && player != null) {
                                    player.getCurrentPosition()
                                } else {
                                    0
                                }
                            PlaybackControls.markSleepTimerInPlaceSwitch()
                            if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl)) {
                                LiveController.playEmbyLiveAsync(a, site, video!!, resolved, nextUrl)
                            } else {
                                resolved.url = LocalProxy.rewrite(nextUrl)
                                a.playerPage(site, video, resolved)
                            }
                        }
                    }
                    return@showStructuredBubble
                }
                val lineIdx = i - lineStart
                if (lineIdx in 0 until lineCount && video != null) {
                    val line = video.lines[lineIdx]
                    if (line != null && !line.episodes.isNullOrEmpty()) {
                        val prevEp = a.activeEpisode ?: resolved
                        val ov = SeriesScrapeStore.load(a, site?.key ?: "", video.id, video.title)
                        val matched =
                            matchingReadyEpisode(video.title, line, ov, a.activeLine, prevEp, ov)
                        if (matched == null) {
                            a.toast("这条线路没有当前可播剧集，已保持当前播放")
                            return@showStructuredBubble
                        }
                        val prevName = prevEp?.name?.trim() ?: ""
                        val nextName = matched.name?.trim() ?: ""
                        if (nextName.isNotEmpty() && !nextName.equals(prevName, ignoreCase = true)) {
                            a.toast("已切至 ${line.name} · $nextName")
                        }
                        val resumePos = currentResumePos(a, isLiveMode, 0)
                        PlaybackControls.markSleepTimerInPlaceSwitch()
                        a.changeEpisode(site, video, line, matched, resumePos)
                    }
                }
            },
            "",
            true,
            onCancelBack,
        )

        if (canCrossSource &&
            (altCount == 0 || explicitScanning || controls.sourceWarmCoordinator != null)
        ) {
            val menu = controls.activeDialog
            warmSourcesInBackground(a, controls) { found ->
                if (a.playbackControls !== controls ||
                    controls.activeDialog !== menu ||
                    menu == null ||
                    !menu.isShowing ||
                    DIALOG_GENERATION.get() != openGen
                ) {
                    return@warmSourcesInBackground
                }
                if (!found) {
                    val status =
                        menu.window?.decorView?.findViewWithTag<android.view.View>(
                            "player-bubble-status",
                        )
                    if (status is TextView) status.text = "本轮匹配结束"
                    return@warmSourcesInBackground
                }
                val focused = menu.currentFocus
                val label =
                    if (focused is TextView) {
                        RX_CHECKMARK_PREFIX.matcher(focused.text.toString()).replaceFirst("")
                    } else {
                        ""
                    }
                chooseLineOrSourceInternal(a, controls, onCancelBack, false, label)
            }
        }
    }

    private fun formatAltSourceRow(cand: TvDetailHost.SourceCandidate?): String {
        if (cand == null || cand.site == null) return ""
        val sb = StringBuilder()
        sb.append(SourceDisplayName.format(cand.site.name))
        if (!cand.qualityTag.isNullOrEmpty()) {
            sb.append(" · ").append(cand.qualityTag)
        }
        if (!cand.deliveryTag.isNullOrEmpty()) {
            sb.append(" · ").append(cand.deliveryTag)
        }
        val eps = cand.episodeCount()
        val effVideo = cand.effectiveVideo()
        if (eps > 0) {
            sb.append(" · ").append(eps).append("集")
        } else if (effVideo != null && !effVideo.remarks.isNullOrBlank()) {
            sb.append(" · ").append(effVideo.remarks.trim())
        }
        if (cand.latencyMs > 0) {
            sb.append(" · ").append(cand.latencyMs).append("ms")
        }
        return sb.toString()
    }

    private fun currentResumePos(a: MainActivity?, isLiveMode: Boolean, fallbackMs: Int): Int {
        if (isLiveMode || a == null) return 0
        val player = a.player
        if (a.prepared && player != null) {
            val pos = player.getCurrentPosition()
            if (pos > 0) return pos
        }
        return maxOf(0, fallbackMs)
    }

    private fun switchToSourceInPlace(
        a: MainActivity?,
        controls: PlaybackControls?,
        picked: TvDetailHost.SourceCandidate?,
        selection: Int,
    ) {
        if (a == null || controls == null || picked == null || picked.site == null) return
        val fromVideo = controls.video ?: return
        val attempts = ArrayList<TvDetailHost.SourceCandidate>()
        attempts.add(picked)
        val otherMatches = ArrayList<TvDetailHost.SourceCandidate>()
        for (other in TvDetailHost.getCachedAggregatedSources(a, fromVideo)) {
            if (other.site.key == picked.site.key && other.key() != picked.key()) {
                otherMatches.add(other)
            }
        }
        otherMatches.sortWith { left, right ->
            (!Cms.hasReadyLines(left.effectiveVideo())).compareTo(
                !Cms.hasReadyLines(right.effectiveVideo()),
            )
        }
        for (other in otherMatches) {
            if (attempts.size >= TvDetailHost.MAX_MATCHES_PER_SITE) break
            attempts.add(other)
        }
        if (!Cms.hasReadyLines(picked.effectiveVideo())) {
            a.toast("正在读取所选片源，当前播放继续")
        }
        val ticket = a.generation
        val session = a.playbackSessionId
        val epoch = a.engineEpoch
        val context = TvSearchContext(a.config, a.privateMode, epoch)
        val fromLine = a.activeLine
        val fromEpisode = a.activeEpisode ?: controls.resolved
        val fromSite = controls.site
        val title = fromVideo.title
        val fromOv =
            if (fromSite == null) null
            else SeriesScrapeStore.load(a, fromSite.key, fromVideo.id, title)
        val preferred = a.prefs?.getString(Prefs.PREFERRED_LINE, "") ?: ""
        val position = currentResumePos(a, false, a.resumeAt)

        val switcher =
            object {
                var index = 0

                fun current(): Boolean {
                    return selection == SOURCE_SELECTION.get() &&
                        ticket == a.generation &&
                        session == a.playbackSessionId &&
                        context.matches(a.config, a.privateMode, a.engineEpoch) &&
                        !a.isFinishing &&
                        a.current != null &&
                        a.current!!.player
                }

                fun next() {
                    if (!current()) return
                    if (index == attempts.size) {
                        a.toast("「${SourceDisplayName.format(a, picked.site.name)}」没有当前可播剧集，已保持当前播放")
                        return
                    }
                    val c = attempts[index++]
                    if (Cms.hasReadyLines(c.effectiveVideo())) {
                        accept(c, c.effectiveVideo())
                    } else {
                        a.loadDetail(c.site, c.listing.id, { detail -> accept(c, detail) }, { next() })
                    }
                }

                fun accept(c: TvDetailHost.SourceCandidate, detail: Cms.Video?) {
                    if (!current()) return
                    if (detail == null ||
                        !TvDetailHost.detailMatchesCandidate(c, detail, attempts) ||
                        !TvDetailHost.sameEdition(fromVideo, detail) ||
                        !Cms.hasReadyLines(detail)
                    ) {
                        next()
                        return
                    }
                    TvDetailHost.mergeListingFallback(detail, c.listing)
                    val ov = SeriesScrapeStore.load(a, c.site.key, detail.id, detail.title)
                    if (ov != null) TvSeriesScrapeDialog.applyOverrideToVideo(detail, ov)
                    val pos = currentResumePos(a, false, position)
                    val res =
                        resolveInPlaceSourceTarget(
                            title,
                            detail,
                            preferred,
                            fromLine,
                            fromEpisode,
                            ov,
                            fromOv,
                            pos,
                        )
                    if (res == null) {
                        next()
                        return
                    }
                    TvDetailHost.publishAggregatedSource(
                        epoch,
                        title,
                        fromVideo,
                        c.withResolvedDetail(detail, 0L),
                    )
                    PlaybackControls.markSleepTimerInPlaceSwitch()
                    a.toast("正在切至「${SourceDisplayName.format(a, c.site.name)}」· ${res.episode.name}")
                    a.changeEpisode(c.site, detail, res.line, res.episode, res.resumePosMs)
                }
            }
        switcher.next()
    }

    private fun warmSourcesInBackground(
        a: MainActivity,
        controls: PlaybackControls,
        onResults: WarmListener,
    ) {
        controls.sourceWarmListener = onResults
        if (controls.sourceWarmCoordinator != null) return
        val video = controls.video ?: return
        val query = video.title?.trim() ?: ""
        if (query.isEmpty()) {
            controls.sourceWarmListener = null
            onResults.accept(false)
            return
        }
        val excludeKey = controls.site?.key ?: ""
        val epoch = a.engineEpoch
        val context = TvSearchContext(a.config, a.privateMode, epoch)
        val known = HashSet<String>()
        for (c in TvDetailHost.getCachedAggregatedSources(a, video)) {
            if (c?.site?.key != null) known.add(c.site.key)
        }
        val remaining = ArrayList<Cms.Site>()
        for (site in TvDetailHost.collectUserSearchableSites(a)) {
            if (!known.contains(site.key) && !controls.scannedSwitchSites.contains(site.key)) {
                remaining.add(site)
            }
        }
        val ordered =
            a.tvSourceCheck.prioritizeSearch(
                a.config!!,
                a.privateMode,
                epoch,
                remaining,
                a.prefs.getString(Prefs.SELECTED_SITE, ""),
                SystemClock.elapsedRealtime(),
            )
        val sites =
            TvDetailHost.selectPreSearchSources(
                ordered,
                "",
                excludeKey,
                TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES,
            )
        if (sites.isEmpty()) {
            controls.sourceWarmListener = null
            onResults.accept(false)
            return
        }
        var pending = sites.size
        var prefetched = false
        var refreshScheduled = false
        var owner: SearchCoordinator? = null
        val latency = ConcurrentHashMap<String, Long>()
        val coordinator =
            SearchCoordinator(
                { site, keyword ->
                    val started = SystemClock.elapsedRealtime()
                    try {
                        TvDetailHost.rankedSiteMatches(
                            site,
                            video,
                            TvNativeCheckClient.fetchPage(a, context, site, keyword, 1).videos,
                        )
                    } finally {
                        latency[site.key] = 1L + SystemClock.elapsedRealtime() - started
                    }
                },
                { site, videos, outcome ->
                    a.ui.post {
                        val curOwner = owner
                        if (a.playbackControls !== controls ||
                            controls.sourceWarmCoordinator !== curOwner ||
                            !context.matches(a.config, a.privateMode, a.engineEpoch) ||
                            a.isFinishing
                        ) {
                            curOwner?.close()
                            if (controls.sourceWarmCoordinator === curOwner) {
                                controls.sourceWarmCoordinator = null
                                controls.sourceWarmListener = null
                            }
                            return@post
                        }
                        val ms = latency.remove(site.key) ?: 0L
                        a.tvSourceCheck.recordSearchTiming(
                            site,
                            outcome,
                            ms,
                            SystemClock.elapsedRealtime(),
                        )
                        // A queued site can time out before it runs. Keep it eligible for the next scan.
                        if (outcome != SearchCoordinator.Outcome.BUSY) {
                            controls.scannedSwitchSites.add(site.key)
                        }
                        if (outcome == SearchCoordinator.Outcome.RESULT) {
                            for (match in videos) {
                                val candidate =
                                    TvDetailHost.SourceCandidate(
                                        site,
                                        match,
                                        if (Cms.hasReadyLines(match)) match else null,
                                        maxOf(40, TvCuratedHome.scoreSourceMatch(video, match)),
                                        ms,
                                    )
                                TvDetailHost.publishAggregatedSource(epoch, query, video, candidate)
                                if (!prefetched && !Cms.hasReadyLines(match) && !site.isNetdiskSite()) {
                                    prefetched = true
                                    prefetchSwitchDetail(a, controls, context, epoch, query, candidate)
                                }
                            }
                            if (!refreshScheduled) {
                                refreshScheduled = true
                                a.ui.postDelayed(
                                    {
                                        if (controls.sourceWarmCoordinator !== curOwner) return@postDelayed
                                        refreshScheduled = false
                                        controls.sourceWarmListener?.accept(true)
                                    },
                                    90L,
                                )
                            }
                        }
                        if (--pending == 0) {
                            curOwner?.close()
                            controls.sourceWarmCoordinator = null
                            val listener = controls.sourceWarmListener
                            controls.sourceWarmListener = null
                            listener?.accept(refreshScheduled)
                        }
                    }
                },
                TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS.toLong(),
                TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS.toLong(),
                8,
                TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY,
            )
        owner = coordinator
        controls.sourceWarmCoordinator = coordinator
        coordinator.start(sites, query)
    }

    private fun prefetchSwitchDetail(
        a: MainActivity,
        controls: PlaybackControls,
        context: TvSearchContext,
        epoch: Int,
        query: String,
        candidate: TvDetailHost.SourceCandidate,
    ) {
        a.loadDetail(
            candidate.site,
            candidate.listing.id,
            { detail ->
                if (a.playbackControls !== controls ||
                    !context.matches(a.config, a.privateMode, a.engineEpoch) ||
                    !Cms.hasReadyLines(detail) ||
                    !TvDetailHost.sameEdition(controls.video, detail) ||
                    !TvDetailHost.detailMatchesCandidate(
                        candidate,
                        detail,
                        TvDetailHost.getCachedAggregatedSources(a, controls.video),
                    )
                ) {
                    return@loadDetail
                }
                TvDetailHost.publishAggregatedSource(
                    epoch,
                    query,
                    controls.video,
                    candidate.withResolvedDetail(detail, 0L),
                )
            },
            {},
        )
    }
}
