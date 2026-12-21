// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import com.pilipala.marcomovie.hud.PlayerHudPrefs
import java.util.LinkedHashMap
import kotlin.math.abs

/**
 * Community skip resolution, seek-based intro learning, intro-skip undo banner, and merged skip
 * control panel extracted from [PlaybackControls].
 */
internal object PlaybackSkipCoordinator {
    @JvmField val MAX_INTRO_LEARN_CANDIDATES: Int = 64

    private val INTRO_LEARN_CANDIDATES: MutableMap<String, IntArray> =
        object : LinkedHashMap<String, IntArray>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>): Boolean {
                return size > MAX_INTRO_LEARN_CANDIDATES
            }
        }

    @JvmStatic
    fun resolveCommunitySkipIfNeeded(c: PlaybackControls, durationMs: Int) {
        val a = c.a ?: return
        val site = c.site
        val video = c.video ?: return
        if (a.isLive() || a.isCast()) return
        if (!TvCommunitySkipClient.isEnabled(a)) return
        if (PlaybackControls.getVideoIntro(a, site, video) > 0 &&
            PlaybackControls.getVideoOutro(a, site, video) > 0
        ) {
            return
        }
        val epIdx = c.episodeIndex()
        var parsedEp =
            if (a.activeEpisode != null && a.activeEpisode!!.name != null) {
                TvSeriesScraper.extractEpisodeNumber(a.activeEpisode!!.name)
            } else {
                0
            }
        if (parsedEp <= 0) parsedEp = if (epIdx >= 0) epIdx + 1 else 1
        // Note: TvCommunitySkipClient.resolve() applies SeriesScrapeStore.episodeOffset once.
        val epNumber = parsedEp
        val seq = ++c.communitySkipSerial
        val owner = a.player
        val title = video.title ?: ""
        val year = video.year ?: ""
        val durSec = if (durationMs > 0) durationMs / 1000 else 0
        val siteKey = site?.key ?: ""
        val activeEpSnap = a.activeEpisode
        val chapterWin =
            if (owner != null) TvCommunitySkipClient.resolveFromChapters(owner.getChapters(), durSec)
            else null
        c.communitySkipQuerying = true
        c.communitySkipResolvedDurSec = durSec
        a.worker.execute {
            val seasonNum =
                PlaybackControls.resolveEffectiveSeasonForPlayback(video, activeEpSnap, title)
            val win =
                TvCommunitySkipClient.resolve(
                    a,
                    siteKey,
                    video,
                    title,
                    year,
                    seasonNum,
                    epNumber,
                    durSec,
                    chapterWin,
                )
            a.ui.post {
                if (a.isFinishing ||
                    a.playbackControls !== c ||
                    a.player !== owner ||
                    !a.prepared ||
                    seq != c.communitySkipSerial
                ) {
                    return@post
                }
                c.communitySkipQuerying = false
                c.communitySkipQueryCompleted = true
                if (win != null && !win.checkedSources.isNullOrEmpty()) {
                    c.communitySkipCheckedSources = win.checkedSources
                }
                if (win == null || !win.valid()) {
                    c.communitySkipDurationRejected = win != null && win.durationRejected
                    return@post
                }
                val firstMatchToast = c.communitySkipSource.isNullOrEmpty()
                c.communitySkipDurationRejected = false
                c.communitySkipSource = win.source ?: ""
                c.communitySkipConfidence = win.confidence
                c.communitySkipManualOnly = win.isManualPromptOnly()
                if (win.introEndSec > 5 && win.introEndSec > win.introStartSec + 3) {
                    c.communityIntroStartSec = maxOf(0, win.introStartSec)
                    c.communityIntroSec = win.introEndSec
                }
                if (firstMatchToast && !a.miniMode) {
                    val toastMsg = StringBuilder("云端跳过已就绪 · ").append(c.communitySkipSource)
                    if (c.communityIntroSec > 5) {
                        toastMsg
                            .append(" · 片头 ")
                            .append(
                                TvCommunitySkipClient.formatRange(
                                    c.communityIntroStartSec,
                                    c.communityIntroSec,
                                ),
                            )
                    }
                    if (c.communitySkipManualOnly) {
                        toastMsg.append("（轻度偏差，仅手动提示）")
                    }
                    a.toast(toastMsg.toString())
                }
                val player = a.player
                if (player != null &&
                    PlayerHudPrefs.isSkipIntroEnabled(a) &&
                    !c.introAutoSkipCancelledForEpisode &&
                    !c.communityIntroTriggeredForEpisode &&
                    PlaybackControls.getVideoIntro(a, site, video) <= 0 &&
                    c.communityIntroSec > 5 &&
                    c.communityIntroSec > c.communityIntroStartSec + 3
                ) {
                    val curPos = player.getCurrentPosition()
                    val startMs = c.communityIntroStartSec * 1000
                    val targetMs = c.communityIntroSec * 1000
                    // Trigger whenever playback is inside the intro window with >=5s left
                    val inSkipWindowNow =
                        if (c.communityIntroStartSec <= 3) {
                            curPos >= 0 && curPos < targetMs - 5000
                        } else {
                            curPos >= startMs && curPos < targetMs - 2000
                        }
                    if (inSkipWindowNow && (durationMs <= 0 || targetMs < durationMs - 5000)) {
                        c.communityIntroTriggeredForEpisode = true
                        c.introSkipUndoReturnMs = if (c.communityIntroStartSec > 3) startMs else 0
                        val useCountdown =
                            c.communitySkipManualOnly || PlayerHudPrefs.isSkipCountdownEnabled(a)
                        val pill = c.skipCountdownPill
                        if (!a.miniMode && pill != null && useCountdown && c.canRunSkipCountdown()) {
                            c.pendingIntroSkipMs = targetMs
                            val hasModalDialog =
                                c.activeDialog != null && c.activeDialog!!.isShowing
                            pill.start(true, targetMs, !a.controlsVisible, hasModalDialog)
                        } else if (!c.communitySkipManualOnly) {
                            c.recordUserSeek(targetMs)
                            player.seekTo(targetMs)
                            showIntroSkipUndoBanner(c)
                        }
                    }
                }
                if (PlaybackControls.getVideoOutro(a, site, video) <= 0 && win.outroLeadSec > 5) {
                    c.communityOutroSec = win.outroLeadSec
                    c.refreshMarkerPlaybackMode()
                }
            }
        }
    }

    @JvmStatic
    fun maybeLearnSeriesIntroFromSeek(c: PlaybackControls, fromMs: Int, toMs: Int) {
        val a = c.a ?: return
        val site = c.site ?: return
        val video = c.video ?: return
        if (a.isLive() || a.isCast()) return
        val episodes = a.activeLine?.episodes
        if (episodes == null || episodes.size < 2) return
        if (PlaybackControls.getVideoIntro(a, site, video) > 0) return
        val deltaMs = toMs - fromMs
        val startIntro = fromMs in 0..35_000 && toMs in 45_000..240_000
        val coldOpenIntro = fromMs in 35_001..600_000 && deltaMs in 50_000..180_000
        if (!startIntro && !coldOpenIntro) return
        val epIdx = if (a.activeEpisode != null) episodes.indexOf(a.activeEpisode) else -1
        if (epIdx < 0) return
        val targetSec = toMs / 1000
        val key = "${site.key ?: ""}|${video.id ?: ""}"
        var learnedSec = -1
        synchronized(INTRO_LEARN_CANDIDATES) {
            val prev = INTRO_LEARN_CANDIDATES[key]
            if (prev != null && prev.size == 2 && prev[0] != epIdx) {
                val diff = abs(prev[1] - targetSec)
                if (diff <= 15) {
                    learnedSec = VideoSkipStore.clampSkipSeconds((prev[1] + targetSec) / 2)
                    INTRO_LEARN_CANDIDATES.remove(key)
                }
            }
            if (learnedSec < 0) {
                INTRO_LEARN_CANDIDATES[key] = intArrayOf(epIdx, targetSec)
            }
        }
        if (learnedSec >= 0) {
            PlaybackControls.setVideoSkip(a, site, video, true, learnedSec)
            c.refreshMarkerPlaybackMode()
            c.updateLabels()
            a.toast(
                "已智能记忆本剧片头 ${PlaybackController.formatTime(learnedSec * 1000)}，后续剧集将自动跳过",
            )
        }
    }

    @JvmStatic
    fun showIntroSkipUndoBanner(c: PlaybackControls) {
        val a = c.a ?: return
        val undoPill = c.introSkipUndoPill ?: return
        val undoLabel = c.introSkipUndoLabel ?: return
        if (a.miniMode) return
        a.ui?.removeCallbacks(c.hideIntroSkipUndoRunnable)
        val returnToColdOpenEnd = c.introSkipUndoReturnMs > 0
        val rangeSuffix =
            if (c.communityIntroSec > c.communityIntroStartSec + 3 &&
                PlaybackControls.getVideoIntro(a, c.site, c.video) <= 0
            ) {
                " ${TvCommunitySkipClient.formatRange(c.communityIntroStartSec, c.communityIntroSec)}"
            } else {
                ""
            }
        undoLabel.text =
            if (a.isTvDevice()) {
                if (returnToColdOpenEnd) "已跳过片头$rangeSuffix · 3 秒内按 OK 返回"
                else "已跳过片头$rangeSuffix · 3 秒内按 OK 从头看"
            } else {
                if (returnToColdOpenEnd) "已跳过片头$rangeSuffix · 点此返回"
                else "已跳过片头$rangeSuffix · 点此从头看"
            }
        undoPill.visibility = View.VISIBLE
        undoPill.bringToFront()
        c.introSkipUndoUntilUptimeMs =
            SystemClock.uptimeMillis() + PlaybackControls.INTRO_SKIP_UNDO_WINDOW_MS
        a.ui?.postDelayed(c.hideIntroSkipUndoRunnable, PlaybackControls.INTRO_SKIP_UNDO_WINDOW_MS)
    }

    @JvmStatic
    fun hideIntroSkipUndoBanner(c: PlaybackControls) {
        c.introSkipUndoUntilUptimeMs = 0L
        c.a?.ui?.removeCallbacks(c.hideIntroSkipUndoRunnable)
        c.introSkipUndoPill?.visibility = View.GONE
    }

    @JvmStatic
    fun isIntroSkipUndoActive(c: PlaybackControls): Boolean {
        val pill = c.introSkipUndoPill
        val a = c.a
        return pill != null &&
            pill.visibility == View.VISIBLE &&
            c.introSkipUndoUntilUptimeMs > 0L &&
            SystemClock.uptimeMillis() <= c.introSkipUndoUntilUptimeMs &&
            a != null &&
            a.prepared &&
            a.player != null
    }

    @JvmStatic
    fun tryUndoAutoIntroSkipOnOk(c: PlaybackControls): Boolean {
        if (!isIntroSkipUndoActive(c)) return false
        undoAutoIntroSkipToStart(c)
        return true
    }

    @JvmStatic
    fun undoAutoIntroSkipToStart(c: PlaybackControls) {
        hideIntroSkipUndoBanner(c)
        c.introAutoSkipCancelledForEpisode = true
        c.pendingIntroSkipMs = 0
        val a = c.a ?: return
        val player = a.player ?: return
        if (!a.prepared) return
        val returnMs = maxOf(0, c.introSkipUndoReturnMs)
        c.introSkipUndoReturnMs = 0
        c.recordUserSeek(returnMs)
        player.seekTo(returnMs)
        if (!player.isPlaying()) {
            player.start()
            a.playing = true
        }
        a.toast(if (returnMs > 0) "已返回片头起点" else "已从头播放片头")
    }

    @JvmStatic
    fun skip(c: PlaybackControls, intro: Boolean) {
        val a = c.a ?: return
        if (!a.isLive() && !a.isCast()) {
            val now = SystemClock.uptimeMillis()
            val decision =
                PlaybackControls.decideSkipTap(
                    c.pendingSkipTapActive,
                    c.pendingSkipTapIntro,
                    c.pendingSkipTapAtMs,
                    intro,
                    now,
                )
            if (decision == PlaybackControls.SKIP_TAP_TRIGGER_DOUBLE) {
                c.cancelPendingSkipTap()
                openSkipEditDialog(c, intro)
                return
            }
            if (decision == PlaybackControls.SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE) {
                val prevIntro = c.pendingSkipTapIntro
                c.cancelPendingSkipTap()
                applyDirectSkipCurrentTime(c, prevIntro)
            } else {
                c.cancelPendingSkipTap()
            }
            c.pendingSkipTapActive = true
            c.pendingSkipTapIntro = intro
            c.pendingSkipTapAtMs = now
            val targetIntro = intro
            c.pendingSkipTapRunnable = Runnable {
                c.pendingSkipTapRunnable = null
                c.pendingSkipTapActive = false
                if (a.isFinishing || a.playbackControls !== c) return@Runnable
                applyDirectSkipCurrentTime(c, targetIntro)
            }
            a.ui.postDelayed(c.pendingSkipTapRunnable!!, PlaybackControls.SKIP_DOUBLE_CLICK_MS)
            return
        }
        openSkipEditDialog(c, intro)
    }

    @JvmStatic
    fun applyDirectSkipCurrentTime(c: PlaybackControls, intro: Boolean) {
        val a = c.a ?: return
        val player = a.player
        if (c.site == null || c.video == null || player == null || !a.prepared) {
            a.toast("播放尚未就绪，双击${if (intro) "片头" else "片尾"}可手动编辑")
            return
        }
        val curPos = player.getCurrentPosition()
        val curDur = player.getDuration()
        if (curPos <= 0) {
            a.toast("当前播放时间无效，双击${if (intro) "片头" else "片尾"}可手动编辑")
            return
        }
        val sec = PlaybackControls.captureSkipSecondsFromPlayback(intro, curPos, curDur)
        if (sec < 0) {
            a.toast("当前距片尾超过 20 分钟，请临近片尾再单击，或双击手动编辑")
            return
        }
        PlaybackControls.setVideoSkip(a, c.site, c.video, intro, sec)
        if (!a.isLive() && !a.isCast()) {
            c.markers().inheritLegacy(intro)
        }
        c.refreshMarkerPlaybackMode()
        c.updateLabels()
        if (intro) {
            a.toast(
                "已设本剧片头为 ${PlaybackController.formatTime(sec * 1000)}（后续剧集自动延续，双击可编辑）",
            )
        } else {
            a.toast(
                "已设本剧片尾为结束前 ${PlaybackController.formatTime(sec * 1000)}（后续剧集自动延续，双击可编辑）",
            )
        }
    }

    @JvmStatic
    fun openSkipEditDialog(c: PlaybackControls, intro: Boolean) {
        val a = c.a ?: return
        val player = a.player
        val curPos = if (player != null && a.prepared) player.getCurrentPosition() else 0
        val curDur = if (player != null && a.prepared) player.getDuration() else 0
        PlaybackControls.showSkipAdjuster(a, c.site, c.video, intro, curPos, curDur) {
            if (!a.isLive() && !a.isCast()) {
                c.markers().inheritLegacy(intro)
            }
            c.refreshMarkerPlaybackMode()
            c.updateLabels()
        }
    }

    @JvmStatic
    fun skipMenuSummary(c: PlaybackControls): String {
        val cloudOn = TvCommunitySkipClient.isEnabled(c.a)
        val countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(c.a)
        if (!cloudOn) return "云端自动跳过已关闭"
        return if (countdownOn) "云端开启 · 3 秒倒计时" else "云端开启 · 静默跳过"
    }

    @JvmStatic
    fun buildCloudRecognitionHeader(c: PlaybackControls): String {
        if (!TvCommunitySkipClient.isEnabled(c.a)) {
            return "云端跳过已关闭（可在下方开启）"
        }
        val hasIntro = c.communityIntroSec > 5 && c.communityIntroSec > c.communityIntroStartSec + 3
        val hasOutro = c.communityOutroSec > 5
        if (hasIntro || hasOutro) {
            val sb = StringBuilder("云端已命中")
            if (!c.communitySkipSource.isNullOrEmpty()) {
                sb.append("（").append(c.communitySkipSource)
                if (c.communitySkipManualOnly) {
                    sb.append(" · 轻度时长偏差，仅手动提示")
                } else {
                    sb.append(" · 时长校验通过")
                }
                sb.append("）")
            }
            if (hasIntro) {
                sb.append(" · 片头 ")
                    .append(
                        TvCommunitySkipClient.formatRange(
                            c.communityIntroStartSec,
                            c.communityIntroSec,
                        ),
                    )
            }
            if (hasOutro) {
                sb.append(" · 片尾结束前 ")
                    .append(TvCommunitySkipClient.formatSec(c.communityOutroSec))
            }
            return sb.toString()
        }
        if (c.communitySkipQuerying) {
            return "云端跳过 · 正在并发查询 SkipDB / IntroDB / TheIntroDB..."
        }
        if (c.communitySkipDurationRejected) {
            return "云端版本时长不匹配，已自动拦截（防误跳）"
        }
        if (c.communitySkipQueryCompleted) {
            val checked =
                if (!c.communitySkipCheckedSources.isNullOrEmpty()) {
                    c.communitySkipCheckedSources
                } else {
                    "SkipDB · IntroDB · TheIntroDB"
                }
            return "云端暂未收录（已查 $checked）· 可下方手动打点"
        }
        return "云端跳过已开启 · 等待本集片源信息就绪"
    }

    @JvmStatic
    fun openMergedSkipPanel(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val rows = ArrayList<PlayerBubble.Row>()
        var idx = 0
        val introOn = PlayerHudPrefs.isSkipIntroEnabled(a)
        val outroOn = PlayerHudPrefs.isSkipOutroEnabled(a)
        val cloudOn = TvCommunitySkipClient.isEnabled(a)
        val cloudHeader = buildCloudRecognitionHeader(c)
        if (cloudHeader.isNotEmpty()) {
            rows.add(PlayerBubble.Row.header(cloudHeader))
        }
        rows.add(PlayerBubble.Row.header("跳过开关（静默跳过 · 3 秒内按 OK 返回）"))
        val introToggleIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                introToggleIdx,
                "跳过片头 · ${if (introOn) "已开启" else "已关闭"}",
                introOn,
            ),
        )
        val outroToggleIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                outroToggleIdx,
                "跳过片尾 · ${if (outroOn) "已开启" else "已关闭"}",
                outroOn,
            ),
        )
        val cloudIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                cloudIdx,
                "云端跳过 · ${if (cloudOn) "已开启" else "已关闭"}",
                cloudOn,
            ),
        )
        rows.add(PlayerBubble.Row.header("手动时间编辑（按剧记忆，各集自动延续）"))
        val introIdx = idx++
        val introSec = PlaybackControls.getVideoIntro(a, c.site, c.video)
        rows.add(
            PlayerBubble.Row.item(
                introIdx,
                "编辑片头时间 · ${c.skipLabel(introSec)}",
                introSec > 0,
            ),
        )
        val outroIdx = idx++
        val outroSec = PlaybackControls.getVideoOutro(a, c.site, c.video)
        rows.add(
            PlayerBubble.Row.item(
                outroIdx,
                "编辑片尾时间 · ${c.skipLabel(outroSec)}",
                outroSec > 0,
            ),
        )
        val markerIdx: Int =
            if (!a.isLive() && !a.isCast()) {
                rows.add(PlayerBubble.Row.header("本集本线路精准打点"))
                val m = idx++
                rows.add(PlayerBubble.Row.item(m, "打开本集精准片头 / 片尾打点", false))
                m
            } else {
                -1
            }
        c.showStructuredBubble(
            "跳过片头",
            "",
            rows,
            0,
            { i ->
                when {
                    i == introToggleIdx -> {
                        PlayerHudPrefs.setSkipIntroEnabled(a, !introOn)
                        c.refreshMarkerPlaybackMode()
                        c.updateLabels()
                        openMergedSkipPanel(c, onCancelBack)
                    }
                    i == outroToggleIdx -> {
                        PlayerHudPrefs.setSkipOutroEnabled(a, !outroOn)
                        c.refreshMarkerPlaybackMode()
                        c.updateLabels()
                        openMergedSkipPanel(c, onCancelBack)
                    }
                    i == cloudIdx -> {
                        val next = !cloudOn
                        TvCommunitySkipClient.setEnabled(a, next)
                        val player = a.player
                        if (next && a.prepared && player != null) {
                            resolveCommunitySkipIfNeeded(c, player.getDuration())
                        }
                        openMergedSkipPanel(c, onCancelBack)
                    }
                    i == introIdx -> openSkipEditDialog(c, true)
                    i == outroIdx -> openSkipEditDialog(c, false)
                    markerIdx >= 0 && i == markerIdx -> {
                        if (!a.prepared || a.player == null) {
                            a.toast("请等待视频开始播放后再打点")
                            return@showStructuredBubble
                        }
                        a.showControls(false)
                        a.ui.post {
                            if (a.isFinishing || a.playbackControls !== c) return@post
                            val now = SystemClock.uptimeMillis()
                            val syntheticDown =
                                KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, 0)
                            if (!c.markers().open(syntheticDown)) {
                                a.toast("当前暂无法打开精准打点")
                            }
                        }
                    }
                }
            },
            "",
            true,
            onCancelBack,
        )
    }

    @JvmStatic
    fun executeSkipAction(c: PlaybackControls, intro: Boolean, targetPositionMs: Int) {
        val a = c.a ?: return
        val player = a.player ?: return
        if (!a.prepared || c.transitioning || !c.canRunSkipCountdown()) return
        if (intro) {
            val duration = player.getDuration()
            if (duration > 0 && targetPositionMs > 0 && targetPositionMs < duration - 1000) {
                c.recordUserSeek(targetPositionMs)
                player.seekTo(targetPositionMs)
                a.toast("已跳过片头")
            }
            return
        }
        if (PlaybackControls.SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
            c.triggerSleepExpiry()
            return
        }
        val duration = player.getDuration()
        val tailNode = c.outroPosition(duration)
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 1) {
            var target = c.introPosition(duration)
            if (tailNode > 0 && target >= tailNode) {
                target = 0
            }
            c.recordUserSeek(target)
            player.seekTo(target)
        } else if (!c.step(1, true)) {
            c.transitioning = true
            player.pause()
            a.playing = false
            a.playStatus!!.text = "已跳过片尾"
            a.showControls(true)
        }
    }
}
