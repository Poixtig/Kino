/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino
import com.poixtig.kino.playback.KinoPlaybackDanmuPolicySupport
import com.poixtig.kino.danmu.DanmuOwnership

import android.os.Build
import org.json.JSONObject

/**
 * Segmented danmaku session lifecycle, provider matching, manual search/binding, and external
 * danmaku fallback chain extracted from [PlaybackControls].
 */
internal class PlaybackDanmuController(private val host: PlaybackControls) {
    private val a: MainActivity = host.a

    private fun isUiAlive(): Boolean =
        !a.isFinishing && (Build.VERSION.SDK_INT < 17 || !a.isDestroyed) && !host.danmaku.closed

    private fun buildDanmuMatchQuery(): DanmuProvider.MatchQuery {
        val rawTitle = host.video?.title?.trim() ?: ""
        val siteKey = host.site?.key ?: ""
        val videoId = host.video?.id ?: ""
        val ov = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)

        val effectiveTitle =
            if (ov != null && ov.danmuTitleOverride.isNotEmpty()) {
                ov.danmuTitleOverride
            } else if (ov != null && ov.matchedTitle.isNotEmpty()) {
                ov.matchedTitle
            } else {
                TvSeriesScraper.cleanWorkTitle(rawTitle)
            }
        val ep = a.activeEpisode ?: host.resolved
        val epTitle = ep?.name?.trim() ?: ""
        val eps: List<Cms.Episode> = a.activeLine?.episodes ?: emptyList()
        val rawIdx = host.episodeIndex()
        val movie =
            eps.size <= 1 &&
                (if (rawIdx >= 0) {
                    TvSeriesScraper.isSingleMovieLine(effectiveTitle, eps, rawIdx)
                } else {
                    HistoryResumeMatcher.looksLikeMovieEpisode(epTitle) &&
                        TvSeriesScraper.extractEpisodeNumber(epTitle) <= 0
                }) &&
                (ov == null || (ov.episodeOffset == 0 && ov.episodeNumberOverrides.isEmpty()))
        val epNum =
            if (movie) {
                0
            } else if (rawIdx >= 0 && rawIdx < eps.size) {
                TvSeriesScraper.resolveDanmuEpisodeNumber(effectiveTitle, eps, rawIdx, ov)
            } else {
                var parsedEp = DandanplayProvider.extractEpisodeNum(epTitle)
                if (parsedEp <= 0) parsedEp = TvSeriesScraper.extractEpisodeNumber(epTitle)
                val offset = ov?.episodeOffset ?: 0
                if (parsedEp > 0) maxOf(1, parsedEp + offset) else 0
            }
        val seasonNum =
            if (movie) {
                -1
            } else if (rawIdx >= 0 && rawIdx < eps.size) {
                TvSeriesScraper.resolveDanmuSeasonNumber(effectiveTitle, eps, rawIdx, ov)
            } else {
                var parsedSeason = DandanplayProvider.extractSeasonNum(epTitle)
                if (parsedSeason <= 0) {
                    parsedSeason = DandanplayProvider.extractSeasonNum(effectiveTitle)
                }
                parsedSeason
            }
        val boundAnimeId = ov?.danmuAnimeId ?: ""
        val boundOrigin = ov?.danmuOrigin ?: ""
        val durSec =
            if (a.player != null && a.prepared && a.player!!.getDuration() > 0) {
                a.player!!.getDuration() / 1000L
            } else {
                0L
            }
        return DanmuProvider.MatchQuery(
            effectiveTitle,
            epTitle,
            epNum,
            durSec,
            seasonNum,
            movie,
            boundAnimeId,
            boundOrigin
        )
    }

    fun startSegmentedDanmuSession(
        cfg: DanmuSettingsPanel.DanmuConfig?,
        showFeedback: Boolean
    ) {
        host.closeSegmentedDanmuSession()
        if (cfg == null || !cfg.enabled) {
            host.danmaku.enabled(false)
            host.danmuStatus.markDisabled()
            return
        }
        host.danmaku.applyConfig(cfg)
        val provider = cfg.createProvider()
        if (provider.configuredOrigins.isEmpty()) {
            if (showFeedback) {
                a.toast("未配置自定义弹幕服务源，请在弹幕设置中填写服务地址或导入本地文件")
            }
            return
        }
        val serial = ++host.danmuSessionSerial
        val loadSer = ++host.danmuLoadSerial
        val ownerSnap = host.danmuOwner
        val token = DanmuProvider.CancellationToken()
        host.danmuMatchToken = token
        val sig = danmuServerSignature(cfg)
        host.activeDanmuServerSignature = sig
        host.lastObservedDanmuServerSignature = sig
        host.danmuStatus.markLoading(DanmuOwnership.SourceKind.CUSTOM_SERVICE)
        val query = buildDanmuMatchQuery()
        val siteKeySnap = host.site?.key ?: ""
        val videoIdSnap = host.video?.id ?: ""
        val rawTitleSnap = host.video?.title ?: ""
        val rawEpIdxSnap = host.episodeIndex()
        val epDisplaySnap = host.currentEpisodeDisplayLabel()
        a.worker.execute {
            try {
                var manualHit: DanmuProvider.Candidate? = null
                val ov = SeriesScrapeStore.load(a, siteKeySnap, videoIdSnap, rawTitleSnap)
                val manualBoundId =
                    if (ov != null && rawEpIdxSnap >= 0) ov.danmuEpisodeIdOverrides[rawEpIdxSnap] else null
                if (!manualBoundId.isNullOrBlank()) {
                    try {
                        val decoded =
                            DandanplayProvider.decodeBoundEpisodeId(
                                manualBoundId,
                                provider.configuredOrigins
                            )
                        manualHit =
                            DanmuProvider.Candidate(
                                decoded.origin,
                                ov!!.danmuAnimeId,
                                if (ov.danmuTitleOverride.isEmpty()) query.title else ov.danmuTitleOverride,
                                manualBoundId,
                                epDisplaySnap,
                                1.0
                            )
                    } catch (_: Exception) {
                    }
                }
                val candidates =
                    if (manualHit != null) listOf(manualHit) else provider.matchOrSearch(query, token)
                val best = if (!candidates.isNullOrEmpty()) candidates[0] else null
                var rawCid = ""
                if (best != null && !best.boundEpisodeId.isNullOrEmpty()) {
                    try {
                        rawCid =
                            DandanplayProvider.decodeBoundEpisodeId(
                                best.boundEpisodeId,
                                provider.configuredOrigins
                            ).rawEpisodeId
                    } catch (_: Exception) {
                    }
                }
                val resolvedCommentId = rawCid
                AppLog.i(
                    "PlaybackControls",
                    DanmuProvider.FailureInfo.sanitizedDiagnostic(
                        "match",
                        200,
                        ownerSnap?.anonId() ?: "-",
                        candidates?.size ?: 0
                    )
                )
                a.ui.post {
                    if (!isUiAlive() ||
                        token.isCancelled() ||
                        serial != host.danmuSessionSerial ||
                        loadSer != host.danmuLoadSerial ||
                        !host.isDanmuOwnerStillActive(ownerSnap)
                    ) {
                        return@post
                    }
                    host.danmuMatchToken = null
                    val latestCfg = playbackDanmuConfig()
                    if (!shouldApplyAsyncMatchResult(cfg, latestCfg)) {
                        return@post
                    }
                    if (best == null || best.boundEpisodeId.isNullOrEmpty()) {
                        host.danmuStatus.markNoMatch()
                        if (showFeedback) {
                            a.toast("未匹配到本集弹幕，可在弹幕菜单「手动搜索弹幕」")
                        }
                        return@post
                    }
                    val matchLabel =
                        best.animeTitle +
                            if (best.episodeTitle.isEmpty()) "" else " · ${best.episodeTitle}"
                    val cache = DanmuSegmentCache(provider)
                    host.danmuSegmentCache = cache
                    host.danmakuLoaded = false
                    host.activeDanmuCandidate = best
                    host.danmaku.applyConfig(latestCfg)
                    host.danmaku.attachSegmentCache(
                        cache,
                        object : DanmakuView.SegmentEventListener {
                            override fun onSessionReady(segmented: Boolean, knownTotalCount: Int) {
                                a.ui.post {
                                    if (!isUiAlive() ||
                                        serial != host.danmuSessionSerial ||
                                        !host.isDanmuOwnerStillActive(ownerSnap)
                                    ) {
                                        return@post
                                    }
                                    DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap)
                                    if (!segmented && knownTotalCount == 0) {
                                        host.danmuStatus.markNoComments(
                                            DanmuOwnership.SourceKind.CUSTOM_SERVICE,
                                            matchLabel,
                                            resolvedCommentId
                                        )
                                    } else {
                                        host.danmuStatus.markLoaded(
                                            DanmuOwnership.SourceKind.CUSTOM_SERVICE,
                                            if (segmented) -1 else knownTotalCount,
                                            matchLabel,
                                            resolvedCommentId
                                        )
                                    }
                                    AppLog.i(
                                        "PlaybackControls",
                                        DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                            "open_session",
                                            200,
                                            ownerSnap?.anonId() ?: "-",
                                            knownTotalCount
                                        )
                                    )
                                }
                            }

                            override fun onWindowReady(windowIndex: Int, count: Int) {
                                a.ui.post {
                                    if (!isUiAlive() ||
                                        serial != host.danmuSessionSerial ||
                                        !host.isDanmuOwnerStillActive(ownerSnap)
                                    ) {
                                        return@post
                                    }
                                    if (host.danmuStatus.state == DanmuOwnership.State.LOADING) {
                                        DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap)
                                        host.danmuStatus.markLoaded(
                                            DanmuOwnership.SourceKind.CUSTOM_SERVICE,
                                            -1,
                                            matchLabel,
                                            resolvedCommentId
                                        )
                                    }
                                }
                            }

                            override fun onError(
                                stage: String,
                                error: Throwable?,
                                fallbackMessage: String?
                            ) {
                                val fi = DanmuProvider.FailureInfo.classify(error)
                                AppLog.w(
                                    "PlaybackControls",
                                    DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                        stage,
                                        fi.httpStatus,
                                        ownerSnap?.anonId() ?: "-",
                                        0
                                    ),
                                    null
                                )
                                a.ui.post {
                                    if (!isUiAlive() ||
                                        serial != host.danmuSessionSerial ||
                                        !host.isDanmuOwnerStillActive(ownerSnap)
                                    ) {
                                        return@post
                                    }
                                    host.danmuStatus.markFailure(
                                        DanmuOwnership.SourceKind.CUSTOM_SERVICE,
                                        fi
                                    )
                                    refreshDanmuBadgeIcon()
                                    val toastKey = "$stage:${fi.kind}:${fi.httpStatus}"
                                    if (showFeedback || host.danmuStatus.shouldEmitAutoToast(toastKey)) {
                                        a.toast("本集弹幕加载失败：${fi.shortReason}")
                                    }
                                }
                            }
                        }
                    )
                    host.danmaku.enabled(true)
                    cache.bindSession(best.boundEpisodeId)
                    if (a.player != null && a.prepared) {
                        host.danmaku.setPlaySpeed(a.player!!.getSpeed())
                        cache.onPlaybackTick(a.player!!.getCurrentPosition().toLong(), a.player!!.isPlaying())
                    }
                    if (showFeedback) {
                        a.toast("已匹配本集弹幕：$matchLabel")
                    }
                }
            } catch (_: DanmuProvider.CancelledException) {
            } catch (error: Exception) {
                val fi = DanmuProvider.FailureInfo.classify(error)
                AppLog.w(
                    "PlaybackControls",
                    DanmuProvider.FailureInfo.sanitizedDiagnostic(
                        "match",
                        fi.httpStatus,
                        ownerSnap?.anonId() ?: "-",
                        0
                    ),
                    null
                )
                a.ui.post {
                    if (!isUiAlive() ||
                        token.isCancelled() ||
                        serial != host.danmuSessionSerial ||
                        loadSer != host.danmuLoadSerial ||
                        !host.isDanmuOwnerStillActive(ownerSnap)
                    ) {
                        return@post
                    }
                    host.danmuMatchToken = null
                    host.danmuStatus.markFailure(DanmuOwnership.SourceKind.CUSTOM_SERVICE, fi)
                    refreshDanmuBadgeIcon()
                    val toastKey = "match:${fi.kind}:${fi.httpStatus}"
                    if (showFeedback || host.danmuStatus.shouldEmitAutoToast(toastKey)) {
                        a.toast("本集弹幕加载失败：${fi.shortReason}")
                    }
                }
            }
        }
    }

    fun onDanmuConfigUpdated(config: DanmuSettingsPanel.DanmuConfig?) {
        if (config == null || host.danmaku.closed || a.playbackControls !== host) return
        host.danmaku.applyConfig(config)
        host.syncModernActionVisibility()
        if (!host.modernTv && a.playerChrome != null) a.playerChrome!!.scheduleLayout()
        refreshDanmuBadgeIcon()
        val prevSig = host.lastObservedDanmuServerSignature
        val nextSig = danmuServerSignature(config)
        host.lastObservedDanmuServerSignature = nextSig
        if (!config.enabled) {
            ++host.danmuLoadSerial
            host.danmuStatus.markDisabled()
            host.closeSegmentedDanmuSession()
            return
        }
        if (a.isLive() || a.isCast()) return
        if (!host.danmakuLoaded &&
            com.poixtig.kino.core.KinoSettingsRepository.current(a).danmakuDefault &&
            collectResolvedDanmakuUrls().isNotEmpty()
        ) {
            loadDanmakuCandidateChain(collectResolvedDanmakuUrls(), 0, false)
            return
        }
        if (config.serverUrls.isEmpty()) {
            if (host.danmuSegmentCache != null) {
                host.closeSegmentedDanmuSession()
            }
            return
        }
        if (shouldStartSegmentedSessionOnConfigUpdate(
                config.enabled,
                config.serverUrls,
                host.danmuSegmentCache != null || host.danmuMatchToken != null,
                host.danmakuLoaded,
                prevSig,
                nextSig
            )
        ) {
            startSegmentedDanmuSession(config, false)
        }
    }

    private fun danmuSeriesKey(): String =
        VideoSkipStore.recordKey(
            host.site?.key ?: "",
            VideoSkipStore.videoKeyFrom(host.video, null)
        )

    fun playbackDanmuConfig(): DanmuSettingsPanel.DanmuConfig =
        DanmuSettingsPanel.loadConfig(a, a.isTvDevice(), danmuSeriesKey())

    fun openDanmuSettingsPanel() {
        host.activeDialog?.let {
            it.dismiss()
            host.activeDialog = null
        }
        host.skipCountdownPill?.dismissSilently()
        host.lastObservedDanmuServerSignature = danmuServerSignature(playbackDanmuConfig())
        host.dialogOpen = true
        host.hideButtonTooltip(true)
        if (a.hideControls != null) a.ui.removeCallbacks(a.hideControls!!)
        host.activeDialog =
            DanmuSettingsPanel.showAppDialog(
                a,
                a.isTvDevice(),
                danmuSeriesKey(),
                ::onDanmuConfigUpdated
            ) { dialog ->
                if (host.activeDialog !== dialog) return@showAppDialog
                host.activeDialog = null
                host.dialogOpen = false
                if (a.isFinishing || (Build.VERSION.SDK_INT >= 17 && a.isDestroyed)) {
                    return@showAppDialog
                }
                a.scheduleHide()
                if (a.isTvDevice() && a.controlsVisible) {
                    host.restoreToolbarFocusAfterSubmenu()
                }
                a.ui?.post {
                    if (a.playbackControls === host && !host.dialogOpen) {
                        host.refreshTooltipForCurrentFocus()
                    }
                }
            }
    }

    fun refreshDanmuBadgeIcon() {
        host.buttons[TvPlayerToolbarOrder.KEY_DANMAKU]?.invalidate()
    }

    fun openManualDanmuSearchDialog(onCancelBack: Runnable?) {
        val cfg = playbackDanmuConfig()
        val provider = cfg.createProvider()
        val rawTitle = host.video?.title?.trim() ?: ""
        val ep = a.activeEpisode ?: host.resolved
        val epName = ep?.name?.trim() ?: ""
        val eps: List<Cms.Episode> = a.activeLine?.episodes ?: emptyList()
        val rawIdx = host.episodeIndex()
        val epNum =
            if (rawIdx >= 0 && rawIdx < eps.size) {
                TvSeriesScraper.resolveDanmuEpisodeNumber(rawTitle, eps, rawIdx, null)
            } else {
                DandanplayProvider.extractEpisodeNum(epName)
            }
        if (host.activeDialog != null && host.activeDialog!!.isShowing) {
            try {
                host.activeDialog!!.dismiss()
            } catch (_: Exception) {
            }
        }
        val selectedRef = booleanArrayOf(false)
        val dlg =
            TvDanmuSearchDialog.show(a, provider, rawTitle, epName, epNum) { cand ->
                selectedRef[0] = true
                host.dialogOpen = false
                host.activeDialog = null
                bindManualDanmuCandidate(cand)
            } ?: return
        host.activeDialog = dlg
        host.dialogOpen = true
        dlg.setOnDismissListener {
            if (host.activeDialog === dlg) {
                host.activeDialog = null
                host.dialogOpen = false
                TvQrInputHelper.dismissActive()
                if (!a.isFinishing && (Build.VERSION.SDK_INT < 17 || !a.isDestroyed)) {
                    a.scheduleHide()
                    if (a.isTvDevice() && a.controlsVisible) {
                        host.restoreToolbarFocusAfterSubmenu()
                    }
                    if (!selectedRef[0]) {
                        onCancelBack?.run()
                    }
                }
            }
        }
    }

    fun bindManualDanmuCandidate(cand: DanmuProvider.Candidate?) {
        if (cand == null || cand.boundEpisodeId.isNullOrEmpty()) return
        val siteKey = host.site?.key ?: ""
        val videoId = host.video?.id ?: ""
        val rawTitle = host.video?.title?.trim() ?: ""
        val rec =
            SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
                ?: SeriesScrapeStore.OverrideRecord()
        if (cand.animeId.isNotEmpty()) rec.danmuAnimeId = cand.animeId
        if (cand.sourceOrigin.isNotEmpty()) rec.danmuOrigin = cand.sourceOrigin
        if (cand.animeTitle.isNotEmpty()) rec.danmuTitleOverride = cand.animeTitle
        val rawIdx = host.episodeIndex()
        if (rawIdx >= 0) {
            rec.danmuEpisodeIdOverrides[rawIdx] = cand.boundEpisodeId
        }
        SeriesScrapeStore.save(a, siteKey, videoId, rawTitle, rec)

        var refreshed = playbackDanmuConfig()
        if (!refreshed.enabled) {
            DanmuSettingsPanel.setEnabled(a, danmuSeriesKey(), true)
            refreshed = playbackDanmuConfig()
        }
        host.danmaku.applyConfig(refreshed)
        startSegmentedDanmuSession(refreshed, true)
        host.syncModernActionVisibility()
        if (!host.modernTv && a.playerChrome != null) a.playerChrome!!.scheduleLayout()
        host.updateLabels()
        a.toast(
            "已绑定弹幕：" +
                (if (cand.animeTitle.isEmpty()) "所选剧目" else cand.animeTitle) +
                if (cand.episodeTitle.isEmpty()) "" else " · ${cand.episodeTitle}"
        )
    }

    fun danmaku() {
        danmaku(null)
    }

    fun danmaku(onCancelBack: Runnable?) {
        host.danmuStatus.episodeLabel = host.currentEpisodeDisplayLabel()
        val statusHeadline = host.danmuStatus.statusHeadline()
        val dmCur = playbackDanmuConfig()
        val autoLoad = com.poixtig.kino.core.KinoSettingsRepository.current(a).danmakuDefault
        val currentlyShown = dmCur.enabled

        val rows =
            arrayListOf(
                PlayerBubble.Row.item(0, if (currentlyShown) "关闭弹幕…" else "开启弹幕…", currentlyShown),
                PlayerBubble.Row.item(1, "重试本集（本集）", false),
                PlayerBubble.Row.item(2, "手动搜索弹幕（适合网盘加长文件名）", false),
                PlayerBubble.Row.item(3, "校正集数 / 更换匹配（本剧）", false),
                PlayerBubble.Row.item(4, "导入本地弹幕文件（本集）", false),
                PlayerBubble.Row.item(
                    5,
                    "自动加载片源弹幕：${if (autoLoad) "开启" else "关闭"}（以后播放沿用）",
                    autoLoad
                ),
                PlayerBubble.Row.item(
                    6,
                    "弹幕偏好（${DanmuSettingsPanel.formatCompactStatus(dmCur)} · 以后播放沿用）",
                    false
                )
            )

        val rec = host.danmuStatus.recommendedInitialFocusAction()
        val initialFocus = if ("retry" == rec) 1 else if ("correct" == rec) 2 else 0

        host.showStructuredBubble(
            "弹幕",
            statusHeadline,
            rows,
            initialFocus,
            { i ->
                when (i) {
                    0 -> {
                        val series = danmuSeriesKey()
                        val scopes =
                            if (series.isEmpty()) arrayOf("全局") else arrayOf("本剧集", "全局")
                        host.choose(
                            if (currentlyShown) "关闭弹幕" else "开启弹幕",
                            scopes,
                            0,
                            { index ->
                                DanmuSettingsPanel.setEnabled(
                                    a,
                                    if (index == 0) series else "",
                                    !currentlyShown
                                )
                                onDanmuConfigUpdated(playbackDanmuConfig())
                                refreshDanmuBadgeIcon()
                            },
                            { danmaku(onCancelBack) }
                        )
                    }
                    1 -> retryCurrentEpisodeDanmu(true)
                    2 -> openManualDanmuSearchDialog { danmaku(onCancelBack) }
                    3 -> {
                        TvSeriesScrapeDialog.show(a, host.site, host.video, a.activeLine) {
                            val refreshed = playbackDanmuConfig()
                            if (refreshed.enabled && refreshed.serverUrls.isNotEmpty()) {
                                startSegmentedDanmuSession(refreshed, true)
                            }
                            host.updateLabels()
                        }
                    }
                    4 -> a.pickDanmaku()
                    5 -> {
                        val nextAuto = !autoLoad
                        com.poixtig.kino.core.KinoSettingsRepository.setDanmakuDefault(a, nextAuto)
                        a.toast(
                            if (nextAuto) "以后播放将自动加载片源弹幕" else "已关闭以后播放自动加载片源弹幕"
                        )
                    }
                    6 -> openDanmuSettingsPanel()
                }
            },
            "",
            true,
            onCancelBack
        )
    }

    fun applyExternalDanmaku(rawUrl: String?) {
        applyExternalDanmaku(rawUrl, host.danmuOwner)
    }

    fun applyExternalDanmaku(rawUrl: String?, pushOwner: DanmuOwnership.RequestContext?) {
        if (rawUrl.isNullOrBlank()) return
        if (pushOwner == null ||
            !pushOwner.matches(host.danmuOwner) ||
            !host.isDanmuOwnerStillActive(host.danmuOwner)
        ) {
            return
        }
        var candidate = rawUrl.trim()
        if (candidate.startsWith("[") || candidate.startsWith("{")) {
            try {
                val wrapper = JSONObject().put("danmaku", candidate)
                val extracted = MediaOptions.extractDanmakuUrl(wrapper)
                if (extracted.isNotEmpty()) candidate = extracted
            } catch (_: Exception) {
            }
        }
        val rewritten = LocalProxy.rewrite(candidate)
        if (rewritten.isNullOrEmpty()) return
        val resolved = host.resolved ?: return
        val previous = resolved.media?.optString("danmaku") ?: ""
        try {
            resolved.media?.put("danmaku", rewritten)
            resolved.media?.put("_danmakuSource", "plugin")
        } catch (_: Exception) {
        }
        if (playbackDanmuConfig().enabled &&
            com.poixtig.kino.core.KinoSettingsRepository.current(a).danmakuDefault &&
            (!host.danmakuLoaded || rewritten != previous)
        ) {
            val loadSer = ++host.danmuLoadSerial
            val ownerSnap = host.danmuOwner
            host.closeSegmentedDanmuSession()
            host.danmuStatus.markLoading(DanmuOwnership.SourceKind.PLUGIN_PUSH)
            host.danmaku.enabled(true)
            host.danmaku.load(
                rewritten,
                DanmakuView.sanitizeDanmakuHeaders(rewritten, resolved.url, resolved.headers),
                object : DanmakuView.Listener {
                    override fun loaded(count: Int) {
                        if (loadSer != host.danmuLoadSerial ||
                            !host.isDanmuOwnerStillActive(ownerSnap)
                        ) {
                            return
                        }
                        host.danmakuLoaded = count > 0
                        if (count > 0) {
                            DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap)
                            host.danmuStatus.markLoaded(
                                DanmuOwnership.SourceKind.PLUGIN_PUSH,
                                count,
                                "",
                                ""
                            )
                            a.toast("已加载 $count 条弹幕")
                        } else {
                            host.danmuStatus.markNoComments(
                                DanmuOwnership.SourceKind.PLUGIN_PUSH,
                                "",
                                ""
                            )
                        }
                    }

                    override fun error(message: String) {
                        if (loadSer != host.danmuLoadSerial ||
                            !host.isDanmuOwnerStillActive(ownerSnap)
                        ) {
                            return
                        }
                        host.danmakuLoaded = false
                        host.danmuStatus.markFailure(
                            DanmuOwnership.SourceKind.PLUGIN_PUSH,
                            DanmuProvider.FailureInfo(
                                DanmuProvider.FailureKind.NETWORK_ERROR,
                                0,
                                0L,
                                message
                            )
                        )
                        if (!a.isLive() && !a.isCast()) {
                            val dmCfg = playbackDanmuConfig()
                            if (dmCfg.enabled && dmCfg.serverUrls.isNotEmpty()) {
                                startSegmentedDanmuSession(dmCfg, false)
                            }
                        }
                    }
                }
            )
        }
    }

    fun collectResolvedDanmakuUrls(): MutableList<String> =
        KinoPlaybackDanmuPolicySupport.collectResolvedDanmakuUrls(host.resolved?.media)

    private fun resolvedDanmakuSourceKind(): DanmuOwnership.SourceKind =
        KinoPlaybackDanmuPolicySupport.resolvedDanmakuSourceKind(host.resolved?.media)

    fun loadDanmakuCandidateChain(
        candidates: List<String>?,
        index: Int,
        showUserError: Boolean
    ) {
        val loadSer = ++host.danmuLoadSerial
        loadDanmakuCandidateChain(
            candidates,
            index,
            showUserError,
            resolvedDanmakuSourceKind(),
            loadSer,
            host.danmuOwner,
            null
        )
    }

    private fun loadDanmakuCandidateChain(
        candidates: List<String>?,
        index: Int,
        showUserError: Boolean,
        sourceKind: DanmuOwnership.SourceKind,
        loadSer: Int,
        ownerSnap: DanmuOwnership.RequestContext?,
        lastErrorMsg: String?
    ) {
        if (loadSer != host.danmuLoadSerial || !host.isDanmuOwnerStillActive(ownerSnap)) {
            return
        }
        if (candidates == null || index >= candidates.size) {
            host.danmakuLoaded = false
            if (!a.isLive() && !a.isCast()) {
                val dmCfg = playbackDanmuConfig()
                host.danmaku.applyConfig(dmCfg)
                if (dmCfg.enabled && dmCfg.serverUrls.isNotEmpty()) {
                    startSegmentedDanmuSession(dmCfg, showUserError)
                    return
                }
            }
            if (!lastErrorMsg.isNullOrEmpty()) {
                host.danmuStatus.markFailure(
                    sourceKind,
                    DanmuProvider.FailureInfo(
                        DanmuProvider.FailureKind.NETWORK_ERROR,
                        0,
                        0L,
                        lastErrorMsg
                    )
                )
            } else {
                host.danmuStatus.markNoMatch()
            }
            if (showUserError) {
                host.message("该线路暂未返回可用弹幕，可在「弹幕偏好」配置自定义弹幕服务或导入本地 XML / JSON 文件。")
            }
            return
        }
        if (index == 0) {
            host.danmuStatus.markLoading(sourceKind)
        }
        val dmUrl = candidates[index]
        val resolved = host.resolved ?: return
        host.danmaku.enabled(true)
        host.danmaku.load(
            dmUrl,
            DanmakuView.sanitizeDanmakuHeaders(dmUrl, resolved.url, resolved.headers),
            object : DanmakuView.Listener {
                override fun loaded(count: Int) {
                    if (loadSer != host.danmuLoadSerial ||
                        !host.isDanmuOwnerStillActive(ownerSnap)
                    ) {
                        return
                    }
                    if (count > 0) {
                        host.danmakuLoaded = true
                        DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap)
                        host.danmuStatus.markLoaded(sourceKind, count, "", "")
                        refreshDanmuBadgeIcon()
                        AppLog.i(
                            "PlaybackControls",
                            DanmuProvider.FailureInfo.sanitizedDiagnostic(
                                "direct_load",
                                200,
                                ownerSnap?.anonId() ?: "-",
                                count
                            )
                        )
                        a.toast("已加载 $count 条弹幕")
                    } else {
                        loadDanmakuCandidateChain(
                            candidates,
                            index + 1,
                            showUserError,
                            sourceKind,
                            loadSer,
                            ownerSnap,
                            lastErrorMsg
                        )
                    }
                }

                override fun error(message: String) {
                    if (loadSer != host.danmuLoadSerial ||
                        !host.isDanmuOwnerStillActive(ownerSnap)
                    ) {
                        return
                    }
                    loadDanmakuCandidateChain(
                        candidates,
                        index + 1,
                        showUserError,
                        sourceKind,
                        loadSer,
                        ownerSnap,
                        message
                    )
                }
            }
        )
    }

    fun retryCurrentEpisodeDanmu(showFeedback: Boolean) {
        host.danmuStatus.reset(host.currentEpisodeDisplayLabel())
        var dmCandidates: List<String> = collectResolvedDanmakuUrls()
        if (dmCandidates.isEmpty()) {
            val recentDm = CspEngine.consumeRecentPluginDanmaku(host.danmuOwner, 120000L)
            if (recentDm.isNotEmpty()) {
                val rewritten = LocalProxy.rewrite(recentDm)
                try {
                    host.resolved?.media?.put("danmaku", rewritten)
                    host.resolved?.media?.put("_danmakuSource", "plugin")
                } catch (_: Exception) {
                }
                if (!rewritten.isNullOrEmpty()) {
                    dmCandidates = listOf(rewritten)
                }
            }
        }
        if (dmCandidates.isNotEmpty()) {
            host.closeSegmentedDanmuSession()
            loadDanmakuCandidateChain(dmCandidates, 0, showFeedback)
            return
        }
        val cur = playbackDanmuConfig()
        val b = cur.toBuilder()
        b.enabled = true
        val enabledCfg = b.build()
        // A one-off retry must not change another series' preference.
        if (enabledCfg.serverUrls.isNotEmpty()) {
            startSegmentedDanmuSession(enabledCfg, showFeedback)
        } else {
            host.danmuStatus.markNoMatch()
            if (showFeedback) {
                openDanmuSettingsPanel()
                a.toast("请先填写自定义弹幕服务地址，或导入本地 XML / JSON")
            }
        }
    }

    companion object {
        @JvmStatic
        fun danmuServerSignature(cfg: DanmuSettingsPanel.DanmuConfig?): String =
            KinoPlaybackDanmuPolicySupport.danmuServerSignature(cfg)

        @JvmStatic
        fun shouldApplyAsyncMatchResult(
            requestCfg: DanmuSettingsPanel.DanmuConfig?,
            latestCfg: DanmuSettingsPanel.DanmuConfig?
        ): Boolean =
            KinoPlaybackDanmuPolicySupport.shouldApplyAsyncMatchResult(requestCfg, latestCfg)

        @JvmStatic
        fun shouldStartSegmentedSessionOnConfigUpdate(
            enabled: Boolean,
            serverUrls: String?,
            hasActiveSegmentedSession: Boolean,
            hasLegacyLoadedDanmaku: Boolean,
            previousServerSignature: String?,
            nextServerSignature: String?
        ): Boolean =
            KinoPlaybackDanmuPolicySupport.shouldStartSegmentedSessionOnConfigUpdate(
                enabled,
                serverUrls,
                hasActiveSegmentedSession,
                hasLegacyLoadedDanmaku,
                previousServerSignature,
                nextServerSignature
            )
    }
}
