// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import android.util.TypedValue
import android.widget.Button
import android.widget.TextView
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.regex.Pattern

/**
 * In-player line, quality, video-track, and same-title source switcher.
 * Switches sources in place via [MainActivity.changeEpisode] while keeping playback position.
 */
internal object TvInPlayerSourceSwitcher {
    private val LEADING_CHECK_PATTERN: Pattern = Pattern.compile("^✓\\s*")

    class TargetResolution(
        @JvmField val line: Cms.Line,
        @JvmField val episode: Cms.Episode,
        resumePosMs: Int,
    ) {
        @JvmField val resumePosMs: Int = resumePosMs.coerceAtLeast(0)
    }

    fun interface WarmListener {
        fun accept(found: Boolean)
    }

    private val dialogEpoch = AtomicInteger(0)
    private val switchSequence = AtomicInteger(0)

    private class MenuPlan(
        val rows: List<PlayerBubble.Row>,
        val lineStart: Int,
        val lineCount: Int,
        val qualityStart: Int,
        val qualityCount: Int,
        val videoTrackStart: Int,
        val videoTrackCount: Int,
        val epgAction: Int,
        val altStart: Int,
        val altSources: List<TvDetailHost.SourceCandidate>,
        val scanMoreAction: Int,
        val globalSearchAction: Int,
        val initialFocus: Int,
        val title: String,
        val statusBanner: String,
    )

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
        val lines = targetVideo?.lines
        if (lines.isNullOrEmpty()) return null
        val preferredIdx = SourcePreferences.matchPreferredLineIndex(lines, preferredLine)
        val startIdx = TvDetailHost.readyLineIndex(lines, preferredIdx)
        val total = lines.size
        for (step in 0 until total) {
            val candidateLine = lines[(startIdx + step) % total]
            val episode = findPlayableEpisode(seriesTitle, candidateLine, targetOv, fromLine, fromEpisode, fromOv)
            if (episode != null) {
                return TargetResolution(candidateLine, episode, currentPosMs.coerceAtLeast(0))
            }
        }
        return null
    }

    private fun findPlayableEpisode(
        seriesTitle: String?,
        line: Cms.Line?,
        targetOv: SeriesScrapeStore.OverrideRecord?,
        fromLine: Cms.Line?,
        fromEpisode: Cms.Episode?,
        fromOv: SeriesScrapeStore.OverrideRecord?,
    ): Cms.Episode? {
        if (line == null || Cms.pendingLine(line) || line.episodes.isEmpty()) return null
        val matched = TvSeriesScraper.findMatchingEpisodeAcrossSources(
            seriesTitle,
            line,
            targetOv,
            fromLine,
            fromEpisode,
            fromOv,
        )
        val expectedEpisode = if (fromEpisode == null) -1 else TvSeriesScraper.extractEpisodeNumber(fromEpisode.name)
        val expectedSeason = if (fromEpisode == null) -1 else TvSeriesScraper.extractSeasonNumber(fromEpisode.name)
        if (isPlayableMatch(matched, expectedEpisode, expectedSeason)) return matched
        return line.episodes.firstOrNull { isPlayableMatch(it, expectedEpisode, expectedSeason) }
    }

    private fun isPlayableMatch(ep: Cms.Episode?, expectedEpisode: Int, expectedSeason: Int): Boolean {
        if (ep == null || Cms.pendingLinkNotice(ep.name) || !Cms.hasEpisodeTarget(ep.url)) return false
        if (expectedEpisode > 0 && TvSeriesScraper.extractEpisodeNumber(ep.name) != expectedEpisode) return false
        val epSeason = TvSeriesScraper.extractSeasonNumber(ep.name)
        return expectedSeason <= 0 || epSeason <= 0 || epSeason == expectedSeason
    }

    @JvmStatic
    fun buildMiniSwitchButton(a: MainActivity, controls: PlaybackControls): Button {
        val button = DetailScreen.glassNavButton(a, "换源 / 线路", "mini-switch-source", false) {
            chooseLineOrSource(a, controls, null)
        }
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        button.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(10f))
        return button
    }

    @JvmStatic
    fun chooseLineOrSource(a: MainActivity?, controls: PlaybackControls?, onCancelBack: Runnable?) {
        openSwitcherBubble(a, controls, onCancelBack, explicitScan = false, restoreLabel = "")
    }

    private fun openSwitcherBubble(
        a: MainActivity?,
        controls: PlaybackControls?,
        onCancelBack: Runnable?,
        explicitScan: Boolean,
        restoreLabel: String,
    ) {
        if (a == null || controls == null) return
        val generation = dialogEpoch.incrementAndGet()
        val site = controls.site
        val video = controls.video
        val resolved = controls.resolved
        val isLiveMode = site != null && site.key == "live"
        val canCrossSource = video != null && !video.title.isNullOrBlank() && !isLiveMode

        val plan = buildMenuPlan(a, controls, isLiveMode, canCrossSource, explicitScan, restoreLabel)
        if (plan == null) {
            controls.message("此内容只有当前地址。", onCancelBack)
            return
        }

        val qualities = resolved?.media?.optJSONArray("qualities")
        controls.showStructuredBubble(
            plan.title,
            plan.statusBanner,
            plan.rows,
            plan.initialFocus,
            { actionIdx ->
                dispatchMenuSelection(
                    a = a,
                    controls = controls,
                    plan = plan,
                    actionIdx = actionIdx,
                    isLiveMode = isLiveMode,
                    qualities = qualities,
                    onCancelBack = onCancelBack,
                )
            },
            "",
            true,
            onCancelBack,
        )

        if (canCrossSource && (plan.altSources.isEmpty() || explicitScan || controls.sourceWarmCoordinator != null)) {
            val activeMenu = controls.activeDialog
            warmSourcesInBackground(a, controls) { foundNew ->
                if (a.playbackControls !== controls ||
                    controls.activeDialog !== activeMenu ||
                    activeMenu == null ||
                    !activeMenu.isShowing ||
                    dialogEpoch.get() != generation
                ) {
                    return@warmSourcesInBackground
                }
                if (!foundNew) {
                    val statusView = activeMenu.window?.decorView?.findViewWithTag<android.view.View>("player-bubble-status")
                    if (statusView is TextView) statusView.text = "本轮匹配结束"
                    return@warmSourcesInBackground
                }
                val focusedView = activeMenu.currentFocus
                val focusedText = if (focusedView is TextView) {
                    LEADING_CHECK_PATTERN.matcher(focusedView.text.toString()).replaceFirst("")
                } else {
                    ""
                }
                openSwitcherBubble(a, controls, onCancelBack, explicitScan = false, restoreLabel = focusedText)
            }
        }
    }

    private fun buildMenuPlan(
        a: MainActivity,
        controls: PlaybackControls,
        isLiveMode: Boolean,
        canCrossSource: Boolean,
        explicitScan: Boolean,
        restoreLabel: String,
    ): MenuPlan? {
        val site = controls.site
        val video = controls.video
        val resolved = controls.resolved
        val qualities = resolved?.media?.optJSONArray("qualities")
        val qualityCount = if (qualities != null && qualities.length() > 1) qualities.length() else 0
        val activePlayer = a.player
        val videoTracks = if (activePlayer != null && a.prepared) activePlayer.trackLabels(2) else Collections.emptyList()
        val videoTrackCount = if (videoTracks.size > 1) videoTracks.size + 1 else 0
        val canEpg = isLiveMode && (a.liveSession?.index ?: -1) >= 0
        val lineCount = video?.lines?.size ?: 0

        val altSources = collectAlternativeSources(a, site, video, canCrossSource)
        if (lineCount == 0 && qualityCount == 0 && videoTrackCount == 0 && !canCrossSource && !canEpg) {
            return null
        }

        val sectionCount =
            (if (lineCount > 0) 1 else 0) +
                (if (qualityCount > 0 || videoTrackCount > 0) 1 else 0) +
                (if (canEpg) 1 else 0) +
                (if (canCrossSource) 1 else 0)
        val showHeaders = sectionCount > 1
        val rows = ArrayList<PlayerBubble.Row>()
        var nextIdx = 0

        // Section 1: Lines of current video
        val currentLineIdx = controls.lineIndex()
        val lineStart = nextIdx
        if (lineCount > 0 && video != null) {
            if (showHeaders) rows.add(PlayerBubble.Row.header("本片线路"))
            for (i in 0 until lineCount) {
                val active = i == currentLineIdx
                val line = video.lines[i]
                val cleanName = if (line != null) TvSeriesScraper.cleanLineDisplayName(line.name) else ""
                val displayName = if (cleanName.isNotEmpty()) cleanName else "线路 ${i + 1}"
                val qualityTag = TvSeriesScraper.extractLineAndSourceQualityTag("", "", line)
                val episodeCount = line?.episodes?.size ?: 0
                val label = buildString {
                    append(displayName)
                    if (qualityTag.isNotEmpty()) append(" · ").append(qualityTag)
                    if (episodeCount > 1) append(" · ").append(episodeCount).append("集")
                    if (active) append("（当前）")
                }
                rows.add(PlayerBubble.Row.item(nextIdx++, label, active))
            }
        }

        // Section 2: Quality options & video tracks
        val qualityStart = nextIdx
        val currentQualityIdx = resolved?.media?.optInt("_qualityIdx", 0) ?: 0
        if ((qualityCount > 0 || videoTrackCount > 0) && showHeaders) {
            rows.add(PlayerBubble.Row.header("清晰度 / 视频轨"))
        }
        val qualityPrefix = if (isLiveMode) "直播源 · " else "画质 · "
        for (q in 0 until qualityCount) {
            val qName = qualities?.optJSONObject(q)?.optString("name", "线路 ${q + 1}") ?: "线路 ${q + 1}"
            val active = q == currentQualityIdx
            val suffix = if (active) "（当前）" else ""
            rows.add(PlayerBubble.Row.item(nextIdx++, "$qualityPrefix$qName$suffix", active))
        }
        val videoTrackStart = nextIdx
        if (videoTrackCount > 0) {
            val hasSelected = videoTracks.any { it.startsWith("✓") }
            rows.add(PlayerBubble.Row.item(nextIdx++, "视频轨 · 自动优选画质", !hasSelected))
            for (track in videoTracks) {
                val selected = track.startsWith("✓")
                val cleaned = LEADING_CHECK_PATTERN.matcher(track).replaceFirst("")
                rows.add(PlayerBubble.Row.item(nextIdx++, "视频轨 · $cleaned", selected))
            }
        }

        // Section 3: Live EPG
        val epgAction = if (canEpg) nextIdx else -1
        if (canEpg) {
            if (showHeaders) rows.add(PlayerBubble.Row.header("直播节目单"))
            rows.add(PlayerBubble.Row.item(nextIdx++, "节目单与回看 (EPG)", false))
        }

        // Section 4: Aggregated alternative sources
        val altStart = nextIdx
        var scanMoreAction = -1
        var globalSearchAction = -1
        if (canCrossSource && video != null) {
            if (showHeaders) rows.add(PlayerBubble.Row.header("同名其他片源（保持进度原地切换）"))
            for (cand in altSources) {
                rows.add(PlayerBubble.Row.item(nextIdx++, formatAlternativeLabel(cand), false))
            }
            scanMoreAction = nextIdx++
            val scanLabel = if (altSources.isEmpty()) "↻ 后台并发搜索同名片源" else "↻ 刷新 / 扫描更多同名片源"
            rows.add(PlayerBubble.Row.item(scanMoreAction, scanLabel, false))
            globalSearchAction = nextIdx++
            rows.add(PlayerBubble.Row.item(globalSearchAction, "离开播放去全局搜索 · ${video.title}", false))
        }

        var initialFocus = when {
            lineCount > 0 -> lineStart + currentLineIdx.coerceIn(0, lineCount - 1)
            qualityCount > 0 -> qualityStart + currentQualityIdx.coerceIn(0, qualityCount - 1)
            videoTrackCount > 0 -> videoTrackStart
            altSources.isNotEmpty() -> altStart
            else -> 0
        }
        if (restoreLabel.isNotEmpty()) {
            val matchedRow = rows.firstOrNull { it.actionIndex >= 0 && it.label == restoreLabel }
            if (matchedRow != null) initialFocus = matchedRow.actionIndex
        }

        val banner = when {
            explicitScan -> "正在并发扫描更多同名片源，匹配到新片源后将自动刷新"
            canCrossSource && altSources.isEmpty() -> "正在后台匹配同名片源，匹配后可直接原地切源续播"
            else -> ""
        }
        val title = when {
            altSources.isNotEmpty() -> "换源 / 线路 / 画质"
            lineCount > 0 && (qualityCount > 0 || videoTrackCount > 0) -> "线路 / 画质"
            lineCount > 0 -> "线路与换源"
            else -> "清晰度 / 片源"
        }

        return MenuPlan(
            rows = rows,
            lineStart = lineStart,
            lineCount = lineCount,
            qualityStart = qualityStart,
            qualityCount = qualityCount,
            videoTrackStart = videoTrackStart,
            videoTrackCount = videoTrackCount,
            epgAction = epgAction,
            altStart = altStart,
            altSources = altSources,
            scanMoreAction = scanMoreAction,
            globalSearchAction = globalSearchAction,
            initialFocus = initialFocus,
            title = title,
            statusBanner = banner,
        )
    }

    private fun collectAlternativeSources(
        a: MainActivity,
        currentSite: Cms.Site?,
        video: Cms.Video?,
        enabled: Boolean,
    ): List<TvDetailHost.SourceCandidate> {
        if (!enabled || video == null) return emptyList()
        val seenKeys = HashSet<String>()
        val curKey = currentSite?.key ?: ""
        val out = ArrayList<TvDetailHost.SourceCandidate>()
        for (cand in TvDetailHost.getCachedAggregatedSources(a, video)) {
            val siteKey = cand?.site?.key ?: continue
            if (siteKey != curKey && seenKeys.add(siteKey)) {
                out.add(cand)
            }
        }
        return out
    }

    private fun dispatchMenuSelection(
        a: MainActivity,
        controls: PlaybackControls,
        plan: MenuPlan,
        actionIdx: Int,
        isLiveMode: Boolean,
        qualities: org.json.JSONArray?,
        onCancelBack: Runnable?,
    ) {
        val selectionToken = switchSequence.incrementAndGet()
        val video = controls.video
        val site = controls.site
        val resolved = controls.resolved

        if (plan.epgAction >= 0 && actionIdx == plan.epgAction) {
            LiveController.showEpgAndCatchupDialog(a)
            return
        }
        if (plan.scanMoreAction >= 0 && actionIdx == plan.scanMoreAction && video != null) {
            a.toast("正在并发匹配《${video.title}》同名片源…")
            openSwitcherBubble(a, controls, onCancelBack, explicitScan = true, restoreLabel = "")
            return
        }
        if (plan.globalSearchAction >= 0 && actionIdx == plan.globalSearchAction && video != null) {
            PlaybackControls.clearSleepTimerOnLeave()
            a.leavePlayback()
            a.crossSearch(Cms.searchTitle(video))
            return
        }
        if (plan.altSources.isNotEmpty() && actionIdx in plan.altStart until (plan.altStart + plan.altSources.size)) {
            switchToAlternativeSource(a, controls, plan.altSources[actionIdx - plan.altStart], selectionToken)
            return
        }
        if (plan.videoTrackCount > 0 && actionIdx in plan.videoTrackStart until (plan.videoTrackStart + plan.videoTrackCount)) {
            val trackChoice = actionIdx - plan.videoTrackStart
            val player = a.player
            if (player != null && a.prepared) {
                player.selectTrack(2, if (trackChoice == 0) -1 else trackChoice - 1)
                a.toast(if (trackChoice == 0) "已切换为自动优选画质" else "已锁定所选视频画质轨道")
            }
            return
        }
        val qualityIdx = actionIdx - plan.qualityStart
        if (qualityIdx in 0 until plan.qualityCount && qualities != null && resolved != null) {
            applyQualityChoice(a, site, video, resolved, qualities.optJSONObject(qualityIdx), qualityIdx, isLiveMode)
            return
        }
        val lineIdx = actionIdx - plan.lineStart
        if (lineIdx in 0 until plan.lineCount && video != null) {
            applyLineChoice(a, site, video, resolved, lineIdx, isLiveMode)
        }
    }

    private fun applyQualityChoice(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video?,
        resolved: Cms.Episode,
        qualityObj: org.json.JSONObject?,
        qualityIdx: Int,
        isLiveMode: Boolean,
    ) {
        val nextUrl = qualityObj?.optString("url", "") ?: ""
        if (nextUrl.isEmpty()) return
        try {
            resolved.media?.put("_qualityIdx", qualityIdx)
        } catch (_: Exception) {
        }
        PlaybackController.applyCandidateHeaders(site, resolved, qualityObj)
        val player = a.player
        a.resumeAt = if (!isLiveMode && a.prepared && player != null) player.getCurrentPosition() else 0
        PlaybackControls.markSleepTimerInPlaceSwitch()
        if (LiveQualityPolicy.isEmbyLiveUrl(nextUrl) && site != null && video != null) {
            LiveController.playEmbyLiveAsync(a, site, video, resolved, nextUrl)
        } else {
            resolved.url = LocalProxy.rewrite(nextUrl)
            a.playerPage(site, video, resolved)
        }
    }

    private fun applyLineChoice(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        resolved: Cms.Episode?,
        lineIdx: Int,
        isLiveMode: Boolean,
    ) {
        val targetLine = video.lines.getOrNull(lineIdx) ?: return
        if (targetLine.episodes.isNullOrEmpty()) return
        val currentEp = a.activeEpisode ?: resolved
        val override = SeriesScrapeStore.load(a, site?.key ?: "", video.id, video.title)
        val targetEp = findPlayableEpisode(video.title, targetLine, override, a.activeLine, currentEp, override)
        if (targetEp == null) {
            a.toast("这条线路没有当前可播剧集，已保持当前播放")
            return
        }
        val prevName = currentEp?.name?.trim() ?: ""
        val nextName = targetEp.name?.trim() ?: ""
        if (nextName.isNotEmpty() && !nextName.equals(prevName, ignoreCase = true)) {
            a.toast("已切至 ${targetLine.name} · $nextName")
        }
        val resumeMs = resolveResumePosition(a, isLiveMode, 0)
        PlaybackControls.markSleepTimerInPlaceSwitch()
        a.changeEpisode(site, video, targetLine, targetEp, resumeMs)
    }

    private fun formatAlternativeLabel(candidate: TvDetailHost.SourceCandidate?): String {
        if (candidate == null || candidate.site == null) return ""
        return buildString {
            append(SourceDisplayName.format(candidate.site.name))
            if (!candidate.qualityTag.isNullOrEmpty()) append(" · ").append(candidate.qualityTag)
            if (!candidate.deliveryTag.isNullOrEmpty()) append(" · ").append(candidate.deliveryTag)
            val eps = candidate.episodeCount()
            val eff = candidate.effectiveVideo()
            when {
                eps > 0 -> append(" · ").append(eps).append("集")
                eff != null && !eff.remarks.isNullOrBlank() -> append(" · ").append(eff.remarks.trim())
            }
            if (candidate.latencyMs > 0) append(" · ").append(candidate.latencyMs).append("ms")
        }
    }

    private fun resolveResumePosition(a: MainActivity?, isLiveMode: Boolean, fallbackMs: Int): Int {
        if (isLiveMode || a == null) return 0
        val player = a.player
        if (a.prepared && player != null) {
            val pos = player.getCurrentPosition()
            if (pos > 0) return pos
        }
        return fallbackMs.coerceAtLeast(0)
    }

    private fun switchToAlternativeSource(
        a: MainActivity,
        controls: PlaybackControls,
        picked: TvDetailHost.SourceCandidate,
        selectionToken: Int,
    ) {
        val fromVideo = controls.video ?: return
        val site = picked.site ?: return

        val queue = ArrayList<TvDetailHost.SourceCandidate>(TvDetailHost.MAX_MATCHES_PER_SITE)
        queue.add(picked)
        val siblings = TvDetailHost.getCachedAggregatedSources(a, fromVideo)
            .filter { it.site.key == site.key && it.key() != picked.key() }
            .sortedBy { !Cms.hasReadyLines(it.effectiveVideo()) }
        for (sibling in siblings) {
            if (queue.size >= TvDetailHost.MAX_MATCHES_PER_SITE) break
            queue.add(sibling)
        }

        if (!Cms.hasReadyLines(picked.effectiveVideo())) {
            a.toast("正在读取所选片源，当前播放继续")
        }

        val genTicket = a.generation
        val playbackSession = a.playbackSessionId
        val epoch = a.engineEpoch
        val searchCtx = TvSearchContext(a.config, a.privateMode, epoch)
        val fromLine = a.activeLine
        val fromEpisode = a.activeEpisode ?: controls.resolved
        val fromSite = controls.site
        val seriesTitle = fromVideo.title
        val fromOverride = if (fromSite == null) null else SeriesScrapeStore.load(a, fromSite.key, fromVideo.id, seriesTitle)
        val preferredLine = a.prefs?.getString(Prefs.PREFERRED_LINE, "") ?: ""
        val baselinePos = resolveResumePosition(a, isLiveMode = false, fallbackMs = a.resumeAt)

        var cursor = 0
        fun isStillActive(): Boolean =
            selectionToken == switchSequence.get() &&
                genTicket == a.generation &&
                playbackSession == a.playbackSessionId &&
                searchCtx.matches(a.config, a.privateMode, a.engineEpoch) &&
                !a.isFinishing && !a.isDestroyed &&
                a.current?.player == true

        lateinit var tryNext: () -> Unit
        fun handleDetail(cand: TvDetailHost.SourceCandidate, detail: Cms.Video?) {
            if (!isStillActive()) return
            if (detail == null ||
                !TvDetailHost.detailMatchesCandidate(cand, detail, queue) ||
                !TvDetailHost.sameEdition(fromVideo, detail) ||
                !Cms.hasReadyLines(detail)
            ) {
                tryNext()
                return
            }
            TvDetailHost.mergeListingFallback(detail, cand.listing)
            val targetOv = SeriesScrapeStore.load(a, cand.site.key, detail.id, detail.title)
            if (targetOv != null) TvSeriesScrapeDialog.applyOverrideToVideo(detail, targetOv)
            val livePos = resolveResumePosition(a, isLiveMode = false, fallbackMs = baselinePos)
            val resolvedTarget = resolveInPlaceSourceTarget(
                seriesTitle = seriesTitle,
                targetVideo = detail,
                preferredLine = preferredLine,
                fromLine = fromLine,
                fromEpisode = fromEpisode,
                targetOv = targetOv,
                fromOv = fromOverride,
                currentPosMs = livePos,
            )
            if (resolvedTarget == null) {
                tryNext()
                return
            }
            TvDetailHost.publishAggregatedSource(epoch, seriesTitle, fromVideo, cand.withResolvedDetail(detail, 0L))
            PlaybackControls.markSleepTimerInPlaceSwitch()
            a.toast("正在切至「${SourceDisplayName.format(a, cand.site.name)}」· ${resolvedTarget.episode.name}")
            a.changeEpisode(cand.site, detail, resolvedTarget.line, resolvedTarget.episode, resolvedTarget.resumePosMs)
        }

        tryNext = {
            if (isStillActive()) {
                if (cursor >= queue.size) {
                    a.toast("「${SourceDisplayName.format(a, site.name)}」没有当前可播剧集，已保持当前播放")
                } else {
                    val nextCand = queue[cursor++]
                    val readyVideo = nextCand.effectiveVideo()
                    if (Cms.hasReadyLines(readyVideo)) {
                        handleDetail(nextCand, readyVideo)
                    } else {
                        a.loadDetail(nextCand.site, nextCand.listing.id, { d -> handleDetail(nextCand, d) }, { tryNext() })
                    }
                }
            }
        }
        tryNext()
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
        val searchCtx = TvSearchContext(a.config, a.privateMode, epoch)
        val alreadyKnown = HashSet<String>()
        for (c in TvDetailHost.getCachedAggregatedSources(a, video)) {
            c?.site?.key?.let { alreadyKnown.add(it) }
        }
        val unseenSites = TvDetailHost.collectUserSearchableSites(a).filter { site ->
            !alreadyKnown.contains(site.key) && !controls.scannedSwitchSites.contains(site.key)
        }
        val cfg = a.config ?: return
        val prioritized = a.tvSourceCheck.prioritizeSearch(
            cfg,
            a.privateMode,
            epoch,
            unseenSites,
            a.prefs.getString(Prefs.SELECTED_SITE, ""),
            SystemClock.elapsedRealtime(),
        )
        val targets = TvDetailHost.selectPreSearchSources(
            prioritized,
            "",
            excludeKey,
            TvDetailHost.INLINE_PRE_SEARCH_MAX_SOURCES,
        )
        if (targets.isEmpty()) {
            controls.sourceWarmListener = null
            onResults.accept(false)
            return
        }

        var remaining = targets.size
        var detailPrefetched = false
        var refreshPending = false
        var activeCoordinator: SearchCoordinator? = null
        val timings = ConcurrentHashMap<String, Long>()

        val coordinator = SearchCoordinator(
            { site, keyword ->
                val startMs = SystemClock.elapsedRealtime()
                try {
                    val page = TvNativeCheckClient.fetchPage(a, searchCtx, site, keyword, 1)
                    TvDetailHost.rankedSiteMatches(site, video, page.videos)
                } finally {
                    timings[site.key] = 1L + SystemClock.elapsedRealtime() - startMs
                }
            },
            { site, matches, outcome ->
                a.ui.post {
                    val owner = activeCoordinator
                    if (a.playbackControls !== controls ||
                        controls.sourceWarmCoordinator !== owner ||
                        !searchCtx.matches(a.config, a.privateMode, a.engineEpoch) ||
                        a.isFinishing || a.isDestroyed
                    ) {
                        owner?.close()
                        if (controls.sourceWarmCoordinator === owner) {
                            controls.sourceWarmCoordinator = null
                            controls.sourceWarmListener = null
                        }
                        return@post
                    }
                    val elapsedMs = timings.remove(site.key) ?: 0L
                    a.tvSourceCheck.recordSearchTiming(site, outcome, elapsedMs, SystemClock.elapsedRealtime())
                    if (outcome != SearchCoordinator.Outcome.BUSY) {
                        controls.scannedSwitchSites.add(site.key)
                    }
                    if (outcome == SearchCoordinator.Outcome.RESULT) {
                        for (match in matches) {
                            val cand = TvDetailHost.SourceCandidate(
                                site,
                                match,
                                if (Cms.hasReadyLines(match)) match else null,
                                TvCuratedHome.scoreSourceMatch(video, match).coerceAtLeast(40),
                                elapsedMs,
                            )
                            TvDetailHost.publishAggregatedSource(epoch, query, video, cand)
                            if (!detailPrefetched && !Cms.hasReadyLines(match) && !site.isNetdiskSite()) {
                                detailPrefetched = true
                                prefetchCandidateDetail(a, controls, searchCtx, epoch, query, cand)
                            }
                        }
                        if (!refreshPending) {
                            refreshPending = true
                            a.ui.postDelayed(
                                {
                                    if (controls.sourceWarmCoordinator !== owner) return@postDelayed
                                    refreshPending = false
                                    controls.sourceWarmListener?.accept(true)
                                },
                                90L,
                            )
                        }
                    }
                    remaining -= 1
                    if (remaining == 0) {
                        owner?.close()
                        controls.sourceWarmCoordinator = null
                        val listener = controls.sourceWarmListener
                        controls.sourceWarmListener = null
                        listener?.accept(refreshPending)
                    }
                }
            },
            TvDetailHost.INLINE_PRE_SEARCH_SITE_TIMEOUT_MS.toLong(),
            TvDetailHost.INLINE_PRE_SEARCH_SESSION_TIMEOUT_MS.toLong(),
            8,
            TvDetailHost.INLINE_PRE_SEARCH_CONCURRENCY,
        )
        activeCoordinator = coordinator
        controls.sourceWarmCoordinator = coordinator
        coordinator.start(targets, query)
    }

    private fun prefetchCandidateDetail(
        a: MainActivity,
        controls: PlaybackControls,
        searchCtx: TvSearchContext,
        epoch: Int,
        query: String,
        candidate: TvDetailHost.SourceCandidate,
    ) {
        a.loadDetail(
            candidate.site,
            candidate.listing.id,
            { detail ->
                if (a.playbackControls !== controls ||
                    !searchCtx.matches(a.config, a.privateMode, a.engineEpoch) ||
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
