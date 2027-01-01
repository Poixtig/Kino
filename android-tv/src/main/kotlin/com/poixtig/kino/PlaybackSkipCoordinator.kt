// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import com.poixtig.kino.hud.PlayerHudPrefs
import java.util.LinkedHashMap
import kotlin.math.abs

/**
 * Coordinates cloud intro/outro skip resolution, cross-episode seek-based intro learning,
 * the intro-skip undo pill, and the merged TV skip control menu.
 */
internal object PlaybackSkipCoordinator {
    @JvmField val MAX_INTRO_LEARN_CANDIDATES: Int = 64

    private val INTRO_LEARN_CANDIDATES: MutableMap<String, IntArray> =
        object : LinkedHashMap<String, IntArray>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IntArray>): Boolean =
                size > MAX_INTRO_LEARN_CANDIDATES
        }

    @JvmStatic
    fun resolveCommunitySkipIfNeeded(c: PlaybackControls, durationMs: Int) {
        val a = c.a ?: return
        val site = c.site
        val video = c.video ?: return
        if (a.isLive() || a.isCast() || !TvCommunitySkipClient.isEnabled(a)) return
        if (PlaybackControls.getVideoIntro(a, site, video) > 0 &&
            PlaybackControls.getVideoOutro(a, site, video) > 0
        ) {
            return
        }
        val epIdx = c.episodeIndex()
        val parsed = a.activeEpisode?.name?.let { TvSeriesScraper.extractEpisodeNumber(it) } ?: 0
        val epNumber = if (parsed > 0) parsed else if (epIdx >= 0) epIdx + 1 else 1
        val seq = ++c.communitySkipSerial
        val owner = a.player
        val title = video.title.orEmpty()
        val year = video.year.orEmpty()
        val durSec = if (durationMs > 0) durationMs / 1000 else 0
        val siteKey = site?.key.orEmpty()
        val activeEpSnap = a.activeEpisode
        val chapterWin = owner?.let { TvCommunitySkipClient.resolveFromChapters(it.getChapters(), durSec) }

        c.communitySkipQuerying = true
        c.communitySkipResolvedDurSec = durSec
        a.worker.execute {
            val seasonNum = PlaybackControls.resolveEffectiveSeasonForPlayback(video, activeEpSnap, title)
            val win = TvCommunitySkipClient.resolve(a, siteKey, video, title, year, seasonNum, epNumber, durSec, chapterWin)
            a.ui.post {
                if (a.isFinishing || a.isDestroyed || a.playbackControls !== c || a.player !== owner || !a.prepared || seq != c.communitySkipSerial) {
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
                val isFirstMatch = c.communitySkipSource.isNullOrEmpty()
                c.communitySkipDurationRejected = false
                c.communitySkipSource = win.source.orEmpty()
                c.communitySkipConfidence = win.confidence
                c.communitySkipManualOnly = win.isManualPromptOnly()
                if (win.introEndSec > 5 && win.introEndSec > win.introStartSec + 3) {
                    c.communityIntroStartSec = maxOf(0, win.introStartSec)
                    c.communityIntroSec = win.introEndSec
                }
                if (isFirstMatch && !a.miniMode) {
                    val notice = buildString {
                        append("云端跳过已就绪 · ").append(c.communitySkipSource)
                        if (c.communityIntroSec > 5) {
                            append(" · 片头 ").append(TvCommunitySkipClient.formatRange(c.communityIntroStartSec, c.communityIntroSec))
                        }
                        if (c.communitySkipManualOnly) append("（手动确认）")
                    }
                    c.showCloudSkipNoticePill(notice)
                }
                maybeTriggerCommunityIntro(c, a, site, video, durationMs)
                if (PlaybackControls.getVideoOutro(a, site, video) <= 0 && win.outroLeadSec > 5) {
                    c.communityOutroSec = win.outroLeadSec
                    c.refreshMarkerPlaybackMode()
                }
            }
        }
    }

    private fun maybeTriggerCommunityIntro(
        c: PlaybackControls,
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        durationMs: Int,
    ) {
        val player = a.player ?: return
        if (!PlayerHudPrefs.isSkipIntroEnabled(a) ||
            c.introAutoSkipCancelledForEpisode ||
            c.communityIntroTriggeredForEpisode ||
            PlaybackControls.getVideoIntro(a, site, video) > 0 ||
            c.communityIntroSec <= 5 ||
            c.communityIntroSec <= c.communityIntroStartSec + 3
        ) {
            return
        }
        val curPos = player.getCurrentPosition()
        val startMs = c.communityIntroStartSec * 1000
        val targetMs = c.communityIntroSec * 1000
        val inWindow = if (c.communityIntroStartSec <= 3) {
            curPos in 0 until (targetMs - 5000)
        } else {
            curPos in startMs until (targetMs - 2000)
        }
        if (!inWindow || (durationMs > 0 && targetMs >= durationMs - 5000)) return

        c.communityIntroTriggeredForEpisode = true
        c.introSkipUndoReturnMs = if (c.communityIntroStartSec > 3) startMs else 0
        val useCountdown = c.communitySkipManualOnly || PlayerHudPrefs.isSkipCountdownEnabled(a)
        val pill = c.skipCountdownPill
        if (!a.miniMode && pill != null && useCountdown && c.canRunSkipCountdown()) {
            c.hideCloudSkipNoticePill()
            c.syncTopRightSkipOverlayMargins()
            c.pendingIntroSkipMs = targetMs
            val modalOpen = c.activeDialog?.isShowing == true
            pill.start(true, targetMs, !a.controlsVisible, modalOpen)
        } else if (!c.communitySkipManualOnly) {
            c.recordUserSeek(targetMs)
            player.seekTo(targetMs)
            showIntroSkipUndoBanner(c)
        }
    }

    @JvmStatic
    fun maybeLearnSeriesIntroFromSeek(c: PlaybackControls, fromMs: Int, toMs: Int) {
        val a = c.a ?: return
        val site = c.site ?: return
        val video = c.video ?: return
        if (a.isLive() || a.isCast()) return
        val episodes = a.activeLine?.episodes ?: return
        if (episodes.size < 2 || PlaybackControls.getVideoIntro(a, site, video) > 0) return

        val deltaMs = toMs - fromMs
        val isStartIntro = fromMs in 0..35_000 && toMs in 45_000..240_000
        val isColdOpen = fromMs in 35_001..600_000 && deltaMs in 50_000..180_000
        if (!isStartIntro && !isColdOpen) return

        val epIdx = a.activeEpisode?.let { episodes.indexOf(it) } ?: -1
        if (epIdx < 0) return
        val targetSec = toMs / 1000
        val key = "${site.key.orEmpty()}|${video.id.orEmpty()}"
        var learned = -1
        synchronized(INTRO_LEARN_CANDIDATES) {
            val prev = INTRO_LEARN_CANDIDATES[key]
            if (prev != null && prev.size == 2 && prev[0] != epIdx && abs(prev[1] - targetSec) <= 15) {
                learned = VideoSkipStore.clampSkipSeconds((prev[1] + targetSec) / 2)
                INTRO_LEARN_CANDIDATES.remove(key)
            } else {
                INTRO_LEARN_CANDIDATES[key] = intArrayOf(epIdx, targetSec)
            }
        }
        if (learned >= 0) {
            PlaybackControls.setVideoSkip(a, site, video, true, learned)
            c.refreshMarkerPlaybackMode()
            c.updateLabels()
            a.toast("已智能记忆本剧片头 ${PlaybackController.formatTime(learned * 1000)}，后续剧集将自动跳过")
        }
    }

    @JvmStatic
    fun showIntroSkipUndoBanner(c: PlaybackControls) {
        val a = c.a ?: return
        val pill = c.introSkipUndoPill ?: return
        val label = c.introSkipUndoLabel ?: return
        if (a.miniMode) return
        c.hideCloudSkipNoticePill()
        c.syncTopRightSkipOverlayMargins()
        a.ui?.removeCallbacks(c.hideIntroSkipUndoRunnable)
        val returnToColdOpen = c.introSkipUndoReturnMs > 0
        val suffix = if (c.communityIntroSec > c.communityIntroStartSec + 3 &&
            PlaybackControls.getVideoIntro(a, c.site, c.video) <= 0
        ) {
            " ${TvCommunitySkipClient.formatRange(c.communityIntroStartSec, c.communityIntroSec)}"
        } else {
            ""
        }
        label.text = if (a.isTvDevice()) {
            if (returnToColdOpen) "已跳过片头$suffix · 3 秒内按 OK 返回" else "已跳过片头$suffix · 3 秒内按 OK 从头看"
        } else {
            if (returnToColdOpen) "已跳过片头$suffix · 点此返回" else "已跳过片头$suffix · 点此从头看"
        }
        pill.visibility = View.VISIBLE
        c.introSkipUndoUntilUptimeMs = SystemClock.uptimeMillis() + PlaybackControls.INTRO_SKIP_UNDO_WINDOW_MS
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
        val pill = c.introSkipUndoPill ?: return false
        val a = c.a ?: return false
        return pill.visibility == View.VISIBLE &&
            c.introSkipUndoUntilUptimeMs > 0L &&
            SystemClock.uptimeMillis() <= c.introSkipUndoUntilUptimeMs &&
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
        if (a.isLive() || a.isCast()) {
            openSkipEditDialog(c, intro)
            return
        }
        val now = SystemClock.uptimeMillis()
        when (PlaybackControls.decideSkipTap(c.pendingSkipTapActive, c.pendingSkipTapIntro, c.pendingSkipTapAtMs, intro, now)) {
            PlaybackControls.SKIP_TAP_TRIGGER_DOUBLE -> {
                c.cancelPendingSkipTap()
                openSkipEditDialog(c, intro)
                return
            }
            PlaybackControls.SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE -> {
                val prev = c.pendingSkipTapIntro
                c.cancelPendingSkipTap()
                applyDirectSkipCurrentTime(c, prev)
            }
            else -> c.cancelPendingSkipTap()
        }
        c.pendingSkipTapActive = true
        c.pendingSkipTapIntro = intro
        c.pendingSkipTapAtMs = now
        val task = Runnable {
            c.pendingSkipTapRunnable = null
            c.pendingSkipTapActive = false
            if (a.isFinishing || a.isDestroyed || a.playbackControls !== c) return@Runnable
            applyDirectSkipCurrentTime(c, intro)
        }
        c.pendingSkipTapRunnable = task
        a.ui.postDelayed(task, PlaybackControls.SKIP_DOUBLE_CLICK_MS)
    }

    @JvmStatic
    fun applyDirectSkipCurrentTime(c: PlaybackControls, intro: Boolean) {
        val a = c.a ?: return
        val player = a.player
        val tag = if (intro) "片头" else "片尾"
        if (c.site == null || c.video == null || player == null || !a.prepared) {
            a.toast("播放尚未就绪，双击${tag}可手动编辑")
            return
        }
        val pos = player.getCurrentPosition()
        val dur = player.getDuration()
        if (pos <= 0) {
            a.toast("当前播放时间无效，双击${tag}可手动编辑")
            return
        }
        val sec = PlaybackControls.captureSkipSecondsFromPlayback(intro, pos, dur)
        if (sec < 0) {
            a.toast("当前距片尾超过 20 分钟，请临近片尾再单击，或双击手动编辑")
            return
        }
        PlaybackControls.setVideoSkip(a, c.site, c.video, intro, sec)
        if (!a.isLive() && !a.isCast()) c.markers().inheritLegacy(intro)
        c.refreshMarkerPlaybackMode()
        c.updateLabels()
        val formatted = PlaybackController.formatTime(sec * 1000)
        a.toast(
            if (intro) "已设本剧片头为 $formatted（后续剧集自动延续，双击可编辑）"
            else "已设本剧片尾为结束前 $formatted（后续剧集自动延续，双击可编辑）",
        )
    }

    @JvmStatic
    fun openSkipEditDialog(c: PlaybackControls, intro: Boolean) {
        val a = c.a ?: return
        val player = a.player
        val pos = if (player != null && a.prepared) player.getCurrentPosition() else 0
        val dur = if (player != null && a.prepared) player.getDuration() else 0
        PlaybackControls.showSkipAdjuster(a, c.site, c.video, intro, pos, dur) {
            if (!a.isLive() && !a.isCast()) c.markers().inheritLegacy(intro)
            c.refreshMarkerPlaybackMode()
            c.updateLabels()
        }
    }

    @JvmStatic
    fun skipMenuSummary(c: PlaybackControls): String {
        if (!TvCommunitySkipClient.isEnabled(c.a)) return "云端自动跳过已关闭"
        return if (PlayerHudPrefs.isSkipCountdownEnabled(c.a)) "云端开启 · 3 秒倒计时" else "云端开启 · 静默跳过"
    }

    @JvmStatic
    fun buildCloudRecognitionHeader(c: PlaybackControls): String {
        if (!TvCommunitySkipClient.isEnabled(c.a)) return "云端跳过已关闭（可在下方开启）"
        val hasIntro = c.communityIntroSec > 5 && c.communityIntroSec > c.communityIntroStartSec + 3
        val hasOutro = c.communityOutroSec > 5
        if (hasIntro || hasOutro) {
            return buildString {
                append("云端已命中")
                if (!c.communitySkipSource.isNullOrEmpty()) {
                    append("（").append(c.communitySkipSource)
                    append(if (c.communitySkipManualOnly) " · 轻度时长偏差，仅手动提示" else " · 时长校验通过")
                    append("）")
                }
                if (hasIntro) {
                    append(" · 片头 ").append(TvCommunitySkipClient.formatRange(c.communityIntroStartSec, c.communityIntroSec))
                }
                if (hasOutro) {
                    append(" · 片尾结束前 ").append(TvCommunitySkipClient.formatSec(c.communityOutroSec))
                }
            }
        }
        return when {
            c.communitySkipQuerying -> "云端跳过 · 正在并发查询 SkipDB / IntroDB / TheIntroDB..."
            c.communitySkipDurationRejected -> "云端版本时长不匹配，已自动拦截（防误跳）"
            c.communitySkipQueryCompleted -> {
                val checked = c.communitySkipCheckedSources?.takeIf { it.isNotEmpty() }
                    ?: "SkipDB · IntroDB · TheIntroDB"
                "云端暂未收录（已查 $checked）· 可下方手动打点"
            }
            else -> "云端跳过已开启 · 等待本集片源信息就绪"
        }
    }

    @JvmStatic
    fun openMergedSkipPanel(c: PlaybackControls, onCancelBack: Runnable?) {
        val a = c.a ?: return
        val rows = ArrayList<PlayerBubble.Row>()
        var idx = 0
        val introOn = PlayerHudPrefs.isSkipIntroEnabled(a)
        val outroOn = PlayerHudPrefs.isSkipOutroEnabled(a)
        val cloudOn = TvCommunitySkipClient.isEnabled(a)
        val header = buildCloudRecognitionHeader(c)
        if (header.isNotEmpty()) rows.add(PlayerBubble.Row.header(header))

        rows.add(PlayerBubble.Row.header("跳过开关（静默跳过 · 3 秒内按 OK 返回）"))
        val introToggleIdx = idx++
        rows.add(PlayerBubble.Row.item(introToggleIdx, "跳过片头 · ${if (introOn) "已开启" else "已关闭"}", introOn))
        val outroToggleIdx = idx++
        rows.add(PlayerBubble.Row.item(outroToggleIdx, "跳过片尾 · ${if (outroOn) "已开启" else "已关闭"}", outroOn))
        val cloudIdx = idx++
        rows.add(PlayerBubble.Row.item(cloudIdx, "云端跳过 · ${if (cloudOn) "已开启" else "已关闭"}", cloudOn))

        rows.add(PlayerBubble.Row.header("手动时间编辑（按剧记忆，各集自动延续）"))
        val introIdx = idx++
        val introSec = PlaybackControls.getVideoIntro(a, c.site, c.video)
        rows.add(PlayerBubble.Row.item(introIdx, "编辑片头时间 · ${c.skipLabel(introSec)}", introSec > 0))
        val outroIdx = idx++
        val outroSec = PlaybackControls.getVideoOutro(a, c.site, c.video)
        rows.add(PlayerBubble.Row.item(outroIdx, "编辑片尾时间 · ${c.skipLabel(outroSec)}", outroSec > 0))

        val markerIdx = if (!a.isLive() && !a.isCast()) {
            rows.add(PlayerBubble.Row.header("本集本线路精准打点"))
            val m = idx++
            rows.add(PlayerBubble.Row.item(m, "打开本集精准片头 / 片尾打点", false))
            m
        } else {
            -1
        }

        c.showStructuredBubble("跳过片头", "", rows, 0, { selected ->
            when (selected) {
                introToggleIdx -> {
                    PlayerHudPrefs.setSkipIntroEnabled(a, !introOn)
                    c.refreshMarkerPlaybackMode()
                    c.updateLabels()
                    openMergedSkipPanel(c, onCancelBack)
                }
                outroToggleIdx -> {
                    PlayerHudPrefs.setSkipOutroEnabled(a, !outroOn)
                    c.refreshMarkerPlaybackMode()
                    c.updateLabels()
                    openMergedSkipPanel(c, onCancelBack)
                }
                cloudIdx -> {
                    val next = !cloudOn
                    TvCommunitySkipClient.setEnabled(a, next)
                    val player = a.player
                    if (next && a.prepared && player != null) {
                        resolveCommunitySkipIfNeeded(c, player.getDuration())
                    }
                    openMergedSkipPanel(c, onCancelBack)
                }
                introIdx -> openSkipEditDialog(c, true)
                outroIdx -> openSkipEditDialog(c, false)
                markerIdx -> if (markerIdx >= 0) {
                    if (!a.prepared || a.player == null) {
                        a.toast("请等待视频开始播放后再打点")
                        return@showStructuredBubble
                    }
                    a.showControls(false)
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed || a.playbackControls !== c) return@post
                        val now = SystemClock.uptimeMillis()
                        val synthetic = KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, 0)
                        if (!c.markers().open(synthetic)) a.toast("当前暂无法打开精准打点")
                    }
                }
            }
        }, "", true, onCancelBack)
    }

    @JvmStatic
    fun executeSkipAction(c: PlaybackControls, intro: Boolean, targetPositionMs: Int) {
        val a = c.a ?: return
        val player = a.player ?: return
        if (!a.prepared || c.transitioning || !c.canRunSkipCountdown()) return
        if (intro) {
            val dur = player.getDuration()
            if (dur > 0 && targetPositionMs > 0 && targetPositionMs < dur - 1000) {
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
        val dur = player.getDuration()
        val outroNode = c.outroPosition(dur)
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 1) {
            var target = c.introPosition(dur)
            if (outroNode > 0 && target >= outroNode) target = 0
            c.recordUserSeek(target)
            player.seekTo(target)
        } else if (!c.step(1, true)) {
            c.transitioning = true
            player.pause()
            a.playing = false
            a.playStatus?.text = "已跳过片尾"
            a.showControls(true)
        }
    }
}
