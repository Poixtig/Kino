// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import android.view.View
import com.poixtig.kino.hud.PlayerHudPrefs

/**
 * Playback "More" menu, persistent title-logo submenu, and top-right HUD toggle extracted from
 * [PlaybackControls] with null-safe preference/site/surface guards and array bounds checks.
 */
internal object KinoPlaybackMoreMenu {

    private val ASPECT_LABELS = arrayOf("适应画面", "铺满屏幕", "16:9", "4:3", "裁切填充")
    private val REPEAT_LABELS = arrayOf("关闭", "单集循环", "列表循环")

    private fun safeLabel(labels: Array<String>, index: Int): String {
        if (labels.isEmpty()) return ""
        val clamped = index.coerceIn(0, labels.lastIndex)
        return labels[clamped]
    }

    private fun playbackInfoText(controls: PlaybackControls): String {
        val player = controls.a.player ?: return "播放器尚未准备好。"
        val outName = controls.surface?.outputName().orEmpty()
        return if (outName.isEmpty()) {
            player.playbackInfo()
        } else {
            player.playbackInfo() + "\n" + outName
        }
    }

    @JvmStatic
    fun titleLogoMenu(controls: PlaybackControls, focus: Int, back: Runnable?) {
        val a = controls.a
        val prefs = a.prefs
        val mode = PlayerChrome.resolvePersistentLogoMode(prefs)
        val rawPos = prefs?.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION, 0) ?: 0
        val rawSize = prefs?.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE, 1) ?: 1
        val position = PlayerChrome.logoOption(rawPos, 0)
        val size = PlayerChrome.logoOption(rawSize, 1)
        val modeCount = PlayerChrome.LOGO_MODES.size.coerceAtLeast(1)

        controls.choose(
            "常显片名艺术字",
            arrayOf(
                "显示模式 · " + safeLabel(PlayerChrome.LOGO_MODES, mode),
                "位置 · " + safeLabel(PlayerChrome.LOGO_POSITIONS, position),
                "大小 · " + safeLabel(PlayerChrome.LOGO_SIZES, size),
            ),
            focus,
            PlayerBubble.IntAction { i ->
                if (i == 0) {
                    val nextMode = (mode + 1) % modeCount
                    a.prefs
                        ?.edit()
                        ?.putInt(Prefs.TV_PLAYBACK_TITLE_LOGO_MODE, nextMode)
                        ?.putBoolean(Prefs.TV_PLAYBACK_TITLE_LOGO_ENABLED, nextMode != 0)
                        ?.apply()
                    a.playerChrome?.applyPersistentLogoSettings()
                    titleLogoMenu(controls, 0, back)
                    return@IntAction
                }
                val pickPosition = i == 1
                controls.choose(
                    if (pickPosition) "艺术字位置" else "艺术字大小",
                    if (pickPosition) PlayerChrome.LOGO_POSITIONS else PlayerChrome.LOGO_SIZES,
                    if (pickPosition) position else size,
                    PlayerBubble.IntAction { option ->
                        a.prefs
                            ?.edit()
                            ?.putInt(
                                if (pickPosition) {
                                    Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION
                                } else {
                                    Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE
                                },
                                option,
                            )
                            ?.apply()
                        a.playerChrome?.applyPersistentLogoSettings()
                        titleLogoMenu(controls, i, back)
                    },
                    Runnable { titleLogoMenu(controls, i, back) },
                )
            },
            back,
        )
    }

    @JvmStatic
    fun toggleTopRightHudPref(controls: PlaybackControls, clockKey: String, nextClock: Boolean) {
        val a = controls.a
        a.prefs?.edit()?.putBoolean(clockKey, nextClock)?.apply()
        val chrome = a.playerChrome
        if (chrome != null) {
            val player = a.player
            if (player != null && a.prepared) {
                val rawPos = player.getCurrentPosition()
                chrome.updatePlaybackHud(
                    controls.displayPosition(rawPos),
                    player.getDuration(),
                    a.isLive(),
                )
            }
            chrome.syncClockViews()
        }
        if (a.isTvDevice()) {
            a.toast(if (nextClock) "已开启右上角进度与时间" else "已关闭右上角进度与时间")
            if (nextClock && a.ui != null) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        PlaybackController.showControls(a, false)
                    }
                }
            }
        }
    }

    @JvmStatic
    fun more(controls: PlaybackControls, initialFocusActionIndex: Int) {
        val a = controls.a
        val prefs = a.prefs
        val isTv = a.isTvDevice()

        if (controls.site != null && "live" == controls.site.key) {
            val clockKey =
                if (isTv) Prefs.TV_LIVE_TOP_RIGHT_CLOCK else Prefs.PLAYER_ALWAYS_SHOW_CLOCK
            val alwaysClock = prefs?.getBoolean(clockKey, isTv) ?: isTv
            val sleepSummary =
                PlaybackControls.SESSION_SLEEP_TIMER.summaryLabel(SystemClock.elapsedRealtime())
            val liveList = arrayOf(
                "上一频道",
                "选择频道",
                "播放线路",
                "节目单与回看 (EPG)",
                "播放器与解码（以后播放沿用）",
                "画面色彩（以后播放沿用）",
                "音量增益 · ${controls.volumeBoostSummary()}（以后播放沿用）",
                "定时关闭：$sleepSummary",
                (if (isTv) "右上角进度与时间：" else "播放页常显时间：") +
                    (if (alwaysClock) "开启" else "关闭") +
                    "（以后播放沿用）",
                "播放信息",
                "返回频道列表",
            )
            controls.choose(
                "直播更多",
                liveList,
                initialFocusActionIndex,
                PlayerBubble.IntAction { i ->
                    when (i) {
                        0 -> a.liveStep(-1)
                        1 -> {
                            if (a.controlsVisible) a.showControls(false)
                            a.chooseLiveChannel()
                        }
                        2 -> a.chooseLiveStream()
                        3 -> LiveController.showEpgAndCatchupDialog(a)
                        4 -> controls.decoderMenu(Runnable { more(controls, i) })
                        5 -> controls.pictureEffect(Runnable { more(controls, i) })
                        6 -> controls.volumeBoost(Runnable { more(controls, i) })
                        7 -> controls.sleepTimerMenu(Runnable { more(controls, i) })
                        8 -> toggleTopRightHudPref(controls, clockKey, !alwaysClock)
                        9 -> controls.message(
                            playbackInfoText(controls),
                            Runnable { more(controls, i) },
                        )
                        10 -> {
                            PlaybackControls.clearSleepTimerOnLeave()
                            a.leavePlayback()
                        }
                    }
                },
            )
            return
        }

        val clockKey =
            if (isTv) Prefs.TV_PLAYER_TOP_RIGHT_HUD else Prefs.PLAYER_ALWAYS_SHOW_CLOCK
        val alwaysClock = prefs?.getBoolean(clockKey, isTv) ?: isTv
        val slimProgress = PlayerHudPrefs.isSlimProgressEnabled(a)
        val autoNext = prefs?.getBoolean(Prefs.AUTO_NEXT, true) ?: true
        val sleepSummary =
            PlaybackControls.SESSION_SLEEP_TIMER.summaryLabel(SystemClock.elapsedRealtime())
        val danmuButton = controls.buttons[TvPlayerToolbarOrder.KEY_DANMAKU]
        val danmuOnMainBar =
            danmuButton is KinoModernIconButton && danmuButton.visibility == View.VISIBLE

        val aspectIdx = (prefs?.getInt(Prefs.ASPECT, 0) ?: 0).coerceIn(0, ASPECT_LABELS.lastIndex)
        val repIdx =
            (prefs?.getInt(Prefs.REPEAT_MODE, 0) ?: 0).coerceIn(0, REPEAT_LABELS.lastIndex)
        val engMode = prefs?.getInt(Prefs.PLAYER_ENGINE, 0) ?: 0
        val engLabel = when (engMode) {
            3 -> "MPV"
            2 -> "IJK"
            1 -> "系统"
            else -> "Exo"
        }
        val decMode = prefs?.getInt(Prefs.DECODER_MODE, 0) ?: 0
        val decLabel = when (decMode) {
            1 -> "硬件解码"
            2 -> "软件优先"
            else -> "自动"
        }
        val outMode = prefs?.getInt(Prefs.VIDEO_OUTPUT, 0) ?: 0
        val outLabel = if (outMode == 0) "保真输出" else "兼容输出"

        val rows = ArrayList<PlayerBubble.Row>()
        val actions = ArrayList<Runnable>()
        var idx = 0

        // 1. 剧集与时间
        rows.add(PlayerBubble.Row.header("剧集与时间"))
        val prevEpIdx = idx++
        rows.add(PlayerBubble.Row.item(prevEpIdx, "上一集（本集）", false))
        actions.add(
            Runnable {
                if (!controls.step(-1)) {
                    controls.message("已经是第一集。", Runnable { more(controls, prevEpIdx) })
                }
            },
        )

        val restartIdx = idx++
        rows.add(PlayerBubble.Row.item(restartIdx, "从头重播（本集）", false))
        actions.add(
            Runnable {
                controls.pendingResumeMs = 0
                a.playingBookmark?.position = 0
                val player = a.player
                if (player != null && a.prepared) {
                    controls.recordUserSeek(0)
                    player.seekTo(0)
                    player.start()
                    a.playing = true
                } else {
                    a.resumeAt = -1
                    controls.reload(false)
                }
            },
        )

        val skipIdx = idx++
        rows.add(PlayerBubble.Row.item(skipIdx, "跳过片头片尾 · " + controls.skipMenuSummary(), false))
        actions.add(Runnable { controls.openMergedSkipPanel(Runnable { more(controls, skipIdx) }) })

        val repeatIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                repeatIdx,
                "循环播放 · ${REPEAT_LABELS[repIdx]}（以后播放沿用）",
                false,
            ),
        )
        actions.add(Runnable { controls.repeat(Runnable { more(controls, repeatIdx) }) })

        val autoNextIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                autoNextIdx,
                "自动下一集：" + (if (autoNext) "开启" else "关闭") + "（以后播放沿用）",
                autoNext,
            ),
        )
        actions.add(
            Runnable {
                val nextVal = !autoNext
                a.prefs?.edit()?.putBoolean(Prefs.AUTO_NEXT, nextVal)?.apply()
                a.toast(
                    if (nextVal) "已开启自动播放下一集（以后播放沿用）" else "已关闭自动播放下一集（以后播放沿用）",
                )
            },
        )

        val sleepIdx = idx++
        rows.add(PlayerBubble.Row.item(sleepIdx, "定时关闭 · $sleepSummary", false))
        actions.add(Runnable { controls.sleepTimerMenu(Runnable { more(controls, sleepIdx) }) })

        // 2. 画面与声音
        rows.add(PlayerBubble.Row.header("画面与声音"))
        val aspectRowIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                aspectRowIdx,
                "画面比例 · ${ASPECT_LABELS[aspectIdx]}（以后播放沿用）",
                false,
            ),
        )
        actions.add(Runnable { controls.aspect(Runnable { more(controls, aspectRowIdx) }) })

        val picIdx = idx++
        rows.add(PlayerBubble.Row.item(picIdx, "画面色彩（以后播放沿用）", false))
        actions.add(Runnable { controls.pictureEffect(Runnable { more(controls, picIdx) }) })

        val soundIdx = idx++
        rows.add(PlayerBubble.Row.item(soundIdx, "音效（以后播放沿用）", false))
        actions.add(Runnable { controls.soundEffect(Runnable { more(controls, soundIdx) }) })

        val boostIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                boostIdx,
                "音量增益 · ${controls.volumeBoostSummary()}（以后播放沿用）",
                com.poixtig.kino.core.KinoSettingsRepository.current(a).loudnessBoost > 0,
            ),
        )
        actions.add(Runnable { controls.volumeBoost(Runnable { more(controls, boostIdx) }) })

        // 3. 播放故障
        rows.add(PlayerBubble.Row.header("播放故障"))
        val retryIdx = idx++
        rows.add(PlayerBubble.Row.item(retryIdx, "重试播放（本集）", false))
        actions.add(Runnable { controls.reload(true) })

        val lineIdx = idx++
        rows.add(PlayerBubble.Row.item(lineIdx, "切换线路 / 画质", false))
        actions.add(Runnable { controls.chooseLine(Runnable { more(controls, lineIdx) }) })

        val engIdx = idx++
        rows.add(PlayerBubble.Row.item(engIdx, "播放器内核 · $engLabel（以后播放沿用）", false))
        actions.add(Runnable { controls.engine(Runnable { more(controls, engIdx) }) })

        val decIdx = idx++
        rows.add(PlayerBubble.Row.item(decIdx, "解码方式 · $decLabel（以后播放沿用）", false))
        actions.add(Runnable { controls.decoder(Runnable { more(controls, decIdx) }) })

        val outIdx = idx++
        rows.add(PlayerBubble.Row.item(outIdx, "画面输出 · $outLabel（以后播放沿用）", false))
        actions.add(Runnable { controls.output(Runnable { more(controls, outIdx) }) })

        val infoIdx = idx++
        rows.add(PlayerBubble.Row.item(infoIdx, "播放信息", false))
        actions.add(
            Runnable {
                controls.message(playbackInfoText(controls), Runnable { more(controls, infoIdx) })
            },
        )

        // 4. 界面显示
        rows.add(PlayerBubble.Row.header("界面显示"))
        if (!danmuOnMainBar) {
            val danmuFallbackIdx = idx++
            rows.add(PlayerBubble.Row.item(danmuFallbackIdx, "弹幕（状态 / 重试 / 偏好）", false))
            actions.add(Runnable { controls.danmaku(Runnable { more(controls, danmuFallbackIdx) }) })
        }

        val clockIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                clockIdx,
                (if (isTv) "右上角进度与时间：" else "播放页常显时间：") +
                    (if (alwaysClock) "开启" else "关闭") +
                    "（以后播放沿用）",
                alwaysClock,
            ),
        )
        actions.add(Runnable { toggleTopRightHudPref(controls, clockKey, !alwaysClock) })

        if (isTv) {
            val logoIdx = idx++
            val logoMode = PlayerChrome.resolvePersistentLogoMode(prefs)
            rows.add(
                PlayerBubble.Row.item(
                    logoIdx,
                    "片名艺术字 · " + safeLabel(PlayerChrome.LOGO_MODE_SHORT, logoMode),
                    logoMode != 0,
                ),
            )
            actions.add(Runnable { titleLogoMenu(controls, 0, Runnable { more(controls, logoIdx) }) })
        }

        val slimIdx = idx++
        rows.add(
            PlayerBubble.Row.item(
                slimIdx,
                "底部细进度条：" + (if (slimProgress) "开启" else "关闭") + "（以后播放沿用）",
                slimProgress,
            ),
        )
        actions.add(
            Runnable {
                val nextSlim = !slimProgress
                PlayerHudPrefs.setSlimProgressEnabled(a, nextSlim)
                a.playerChrome?.update()
                a.toast(if (nextSlim) "已开启播放中底部细进度条" else "已关闭播放中底部细进度条")
            },
        )

        if (isTv) {
            val toolbarOrderIdx = idx++
            rows.add(PlayerBubble.Row.item(toolbarOrderIdx, "播放工具栏排列", false))
            actions.add(
                Runnable {
                    SettingsScreen(a).showTvToolbarOrderDialogForPlayer(
                        Runnable { controls.rebuildTvToolbarFromPrefs() },
                        Runnable { more(controls, toolbarOrderIdx) },
                    )
                },
            )
        }

        val backDetailIdx = idx++
        rows.add(PlayerBubble.Row.item(backDetailIdx, "返回详情", false))
        actions.add(
            Runnable {
                PlaybackControls.clearSleepTimerOnLeave()
                a.leavePlayback()
            },
        )

        val safeFocus =
            if (initialFocusActionIndex >= 0 && initialFocusActionIndex < actions.size) {
                initialFocusActionIndex
            } else {
                0
            }
        controls.showStructuredBubble(
            "更多",
            "",
            rows,
            safeFocus,
            PlayerBubble.IntAction { i ->
                if (i >= 0 && i < actions.size) {
                    actions[i].run()
                }
            },
            "",
            true,
            null,
        )
    }
}
