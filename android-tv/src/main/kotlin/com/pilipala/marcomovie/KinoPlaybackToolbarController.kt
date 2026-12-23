// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import com.pilipala.marcomovie.hud.SleepTimerSheet
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular Kotlin controller for the TV playback toolbar, timeline styling, dock relayout,
 * capability-driven action visibility, and D-Pad focus restoration.
 * Vector icon rendering lives in [KinoModernIconButton] and tooltip management in
 * [KinoToolbarTooltipController].
 */
object KinoPlaybackToolbarController {

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())
    private fun vp(a: MainActivity, v: Float): Int = PlayerChrome.vp(a, v)

    @JvmStatic
    fun populateTvToolbarButtons(
        host: PlaybackControls,
        row: LinearLayout,
        savedToolbarOrder: String?,
        live: Boolean,
    ) {
        host.renderedTvToolbarOrder = savedToolbarOrder
        val keys = TvPlayerToolbarOrder.resolveOrder(savedToolbarOrder, host.modernTv, live)
        for (actionKey in keys) {
            addTvToolbarAction(host, row, actionKey, live)
        }
        if (!host.buttons.containsKey(TvPlayerToolbarOrder.KEY_DECODER)) {
            registerHiddenAction(host, TvPlayerToolbarOrder.KEY_DECODER, Runnable { host.decoderMenu() })
        }
        if (!host.buttons.containsKey("aspect")) {
            registerHiddenAction(host, "aspect", Runnable { host.aspect() })
        }
        if (!host.buttons.containsKey(TvPlayerToolbarOrder.KEY_SUBTITLES)) {
            registerHiddenAction(host, TvPlayerToolbarOrder.KEY_SUBTITLES, Runnable { host.subtitleQuickMenu() })
        }
    }

    @JvmStatic
    fun rebuildTvToolbarFromPrefs(host: PlaybackControls) {
        val a = host.a
        if (host.dockOverlay == null) return
        val live = "live" == host.site.key
        val savedToolbarOrder = if (a.prefs != null) TvPlayerToolbarOrder.saved(a.prefs, live) else ""
        hideButtonTooltip(host, true)
        host.buttons.clear()
        host.lastFocusedModernButton = null
        val stagingRow = a.row()
        populateTvToolbarButtons(host, stagingRow, savedToolbarOrder, live)
        for (b in host.buttons.values) {
            b.id = UiCompat.generateViewId()
        }
        rebuildToolDock(host, host.currentMobileLandscape)
        updateLabels(host)
        val moreBtn = host.buttons[TvPlayerToolbarOrder.KEY_MORE]
        if (moreBtn != null && moreBtn.visibility == View.VISIBLE) {
            moreBtn.requestFocus()
        } else {
            focusPrimaryAction(host)
        }
    }

    private fun addTvToolbarAction(
        host: PlaybackControls,
        row: LinearLayout,
        key: String,
        live: Boolean,
    ) {
        val a = host.a
        when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> addModernIcon(
                host,
                row,
                "播放 / 暂停",
                TvPlayerToolbarOrder.KEY_PLAY_PAUSE,
                PlaybackControls.ICON_PLAY_PAUSE,
                Runnable {
                    if (!a.prepared && a.playerChrome != null && a.playerChrome!!.terminalError) {
                        host.reload(false)
                        return@Runnable
                    }
                    val wasVisible = a.controlsVisible
                    a.togglePlayback()
                    if (PlaybackController.shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                        a.showControls(true)
                    } else if (wasVisible && !a.playing) {
                        a.showControls(false)
                    } else if (a.playerChrome != null) {
                        a.playerChrome!!.update()
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> addModernIcon(
                host,
                row,
                if (live) "下台" else "下一集",
                TvPlayerToolbarOrder.KEY_NEXT_EPISODE,
                PlaybackControls.ICON_NEXT,
                Runnable {
                    if (live) {
                        a.liveStep(1)
                    } else if (!host.step(1)) {
                        host.showBubble("无下集", arrayOf("知道了"), -1, PlayerBubble.IntAction { _ -> }, "")
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_EPISODES -> addModernIcon(
                host,
                row,
                if (live) "频道" else "选集",
                TvPlayerToolbarOrder.KEY_EPISODES,
                PlaybackControls.ICON_EPISODES,
                Runnable {
                    if (live) {
                        if (a.controlsVisible) a.showControls(false)
                        a.chooseLiveChannel()
                    } else {
                        host.chooseEpisodes()
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_LINES -> addModernIcon(
                host,
                row,
                if (live) "线路" else "线路 / 画质",
                TvPlayerToolbarOrder.KEY_LINES,
                PlaybackControls.ICON_LINES,
                Runnable {
                    if (live) a.chooseLiveStream() else host.chooseLine()
                },
            )
            TvPlayerToolbarOrder.KEY_DANMAKU -> addModernIcon(
                host, row, "弹幕", TvPlayerToolbarOrder.KEY_DANMAKU, PlaybackControls.ICON_DANMAKU, Runnable { host.danmaku() },
            )
            TvPlayerToolbarOrder.KEY_SPEED -> addModernIcon(
                host, row, "倍速", TvPlayerToolbarOrder.KEY_SPEED, PlaybackControls.ICON_SPEED, Runnable { host.speed() },
            )
            TvPlayerToolbarOrder.KEY_ASPECT -> addModernIcon(
                host, row, "画面比例", TvPlayerToolbarOrder.KEY_ASPECT, PlaybackControls.ICON_ASPECT, Runnable { host.aspect() },
            )
            TvPlayerToolbarOrder.KEY_EPG -> addModernIcon(
                host, row, "节目单", TvPlayerToolbarOrder.KEY_EPG, PlaybackControls.ICON_EPG, Runnable { LiveController.showEpgAndCatchupDialog(a) },
            )
            TvPlayerToolbarOrder.KEY_SUBTITLES -> addModernIcon(
                host, row, "字幕", TvPlayerToolbarOrder.KEY_SUBTITLES, PlaybackControls.ICON_SUBTITLES, Runnable { host.subtitleQuickMenu() },
            )
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> addModernIcon(
                host, row, "音轨", TvPlayerToolbarOrder.KEY_AUDIO_TRACKS, PlaybackControls.ICON_AUDIO, Runnable { host.tracks(1) },
            )
            TvPlayerToolbarOrder.KEY_DECODER -> addModernIcon(
                host, row, "解码", TvPlayerToolbarOrder.KEY_DECODER, PlaybackControls.ICON_DECODER, Runnable { host.decoderMenu() },
            )
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> addModernIcon(
                host, row, "定时关闭", TvPlayerToolbarOrder.KEY_SLEEP_TIMER, PlaybackControls.ICON_SLEEP_TIMER, Runnable { host.sleepTimerMenu() },
            )
            TvPlayerToolbarOrder.KEY_SKIP_INTRO -> addModernIcon(
                host, row, "跳过片头", TvPlayerToolbarOrder.KEY_SKIP_INTRO, PlaybackControls.ICON_SKIP_INTRO, Runnable { host.openMergedSkipPanel() },
            )
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> addModernIcon(
                host, row, "跳过片头", TvPlayerToolbarOrder.KEY_SKIP_OUTRO, PlaybackControls.ICON_SKIP_INTRO, Runnable { host.openMergedSkipPanel() },
            )
            TvPlayerToolbarOrder.KEY_MORE -> addModernIcon(
                host, row, "更多", TvPlayerToolbarOrder.KEY_MORE, PlaybackControls.ICON_MORE, Runnable { host.more() },
            )
        }
    }

    @JvmStatic
    fun initButtonTooltip(host: PlaybackControls) =
        KinoToolbarTooltipController.initButtonTooltip(host)

    @JvmStatic
    fun showButtonTooltip(host: PlaybackControls, anchor: Button?, key: String) =
        KinoToolbarTooltipController.showButtonTooltip(host, anchor, key)

    @JvmStatic
    fun repositionActiveTooltipIfVisible(host: PlaybackControls) =
        KinoToolbarTooltipController.repositionActiveTooltipIfVisible(host)

    @JvmStatic
    fun scheduleHideButtonTooltip(host: PlaybackControls) =
        KinoToolbarTooltipController.scheduleHideButtonTooltip(host)

    @JvmStatic
    fun hideButtonTooltip(host: PlaybackControls, immediate: Boolean) =
        KinoToolbarTooltipController.hideButtonTooltip(host, immediate)

    @JvmStatic
    fun refreshTooltipForCurrentFocus(host: PlaybackControls) =
        KinoToolbarTooltipController.refreshTooltipForCurrentFocus(host)

    @JvmStatic
    fun styleTvTimeline(a: MainActivity, timeline: SeekBar, focused: Boolean) {
        val u = PlayerChrome.modernUnit(a)
        val barH = max(2, (u * (if (focused) 4.2f else 2.4f)).roundToInt())
        val trackBg = GradientDrawable().apply {
            setColor(if (focused) 0x48ffffff else 0x2cffffff)
            cornerRadius = barH * 0.5f
        }
        val secBg = GradientDrawable().apply {
            setColor(0x52ffffff)
            cornerRadius = barH * 0.5f
        }
        val progBg = GradientDrawable().apply {
            setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            cornerRadius = barH * 0.5f
        }
        val layers = arrayOf<Drawable>(
            trackBg,
            ClipDrawable(secBg, Gravity.LEFT, ClipDrawable.HORIZONTAL),
            ClipDrawable(progBg, Gravity.LEFT, ClipDrawable.HORIZONTAL),
        )
        val ld = object : LayerDrawable(layers) {
            override fun onBoundsChange(bounds: Rect) {
                val cy = bounds.centerY()
                val top = cy - barH / 2
                val bottom = top + barH
                for (i in 0 until numberOfLayers) {
                    getDrawable(i).setBounds(bounds.left, top, bounds.right, bottom)
                }
            }
        }
        ld.setId(0, android.R.id.background)
        ld.setId(1, android.R.id.secondaryProgress)
        ld.setId(2, android.R.id.progress)
        val curProg = timeline.progress
        val curMax = timeline.max
        timeline.progressDrawable = ld
        if (curMax > 0) timeline.max = curMax
        timeline.progress = curProg

        val thumbSize = max(6, (u * (if (focused) 11.0f else 7.5f)).roundToInt())
        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(thumbSize, thumbSize)
            setColor(Color.WHITE)
            if (focused) {
                setStroke(max(1, (u * 1.6f).roundToInt()), 0x55ffffff)
            }
        }
        timeline.thumb = thumb
        timeline.thumbOffset = 0
        if (Build.VERSION.SDK_INT >= 21) {
            timeline.splitTrack = false
        }
        val padH = max(4, (u * 5.5f).roundToInt())
        timeline.setPadding(padH, 0, padH, 0)
    }

    @JvmStatic
    fun refreshPlayPauseGlyph(host: PlaybackControls) {
        val a = host.a
        val pp = host.buttons["play-pause"] ?: return
        pp.contentDescription = if (a.playing) "暂停" else "播放"
        if (a.isTvDevice() && !host.modernTv && pp is KinoModernIconButton) {
            val nextText = style1PillLabel(host, TvPlayerToolbarOrder.KEY_PLAY_PAUSE)
            if (!nextText.contentEquals(pp.text)) {
                pp.text = nextText
            }
        }
        pp.invalidate()
        if (host.modernTv && host.activeTooltipButton === pp && pp.hasFocus()) {
            showButtonTooltip(host, pp, TvPlayerToolbarOrder.KEY_PLAY_PAUSE)
        }
    }

    @JvmStatic
    fun focusPrimaryAction(host: PlaybackControls) {
        if (host.a.isTvDevice()) {
            val last = host.lastFocusedModernButton
            if (last != null && last.visibility == View.VISIBLE) {
                last.requestFocus()
                return
            }
            for (b in host.buttons.values) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    b.requestFocus()
                    return
                }
            }
        }
        for (b in host.buttons.values) {
            if (b.visibility == View.VISIBLE) {
                b.requestFocus()
                return
            }
        }
    }

    private fun hasLinesCapability(host: PlaybackControls, live: Boolean): Boolean {
        if (live) return true
        val a = host.a
        val lineCount = host.video?.lines?.size ?: 0
        var qCount = 0
        val activeEp = a.activeEpisode
        if (activeEp != null && activeEp.media != null) {
            val qs = activeEp.media.optJSONArray("qualities")
            if (qs != null) qCount = qs.length()
        }
        val localFile = "local" == (host.site?.key ?: "") ||
            (activeEp != null && NetworkSpeedMonitor.isLocalMediaUrl(activeEp.url))
        val hasCrossSource = a.config != null && a.config!!.sites != null && a.config!!.sites.isNotEmpty()
        return TvPlayerToolbarOrder.shouldShowLinesAction(live, lineCount, qCount, localFile, hasCrossSource)
    }

    private fun hasLiveEpgCapability(host: PlaybackControls, live: Boolean): Boolean {
        val a = host.a
        val session = a.liveSession
        if (!live || session == null || session.index < 0) return false
        if (session.epgGuide != null) return true
        if (a.prefs != null && (a.prefs.getString(Prefs.LIVE_EPG_URL, "") ?: "").trim().isNotEmpty()) {
            return true
        }
        val catOpts = session.catalog?.options
        if (catOpts != null) {
            if (!catOpts["epg"].isNullOrBlank() ||
                !catOpts["url-tvg"].isNullOrBlank() ||
                !catOpts["x-tvg-url"].isNullOrBlank()
            ) {
                return true
            }
        }
        val srcOpts = session.source?.options
        if (srcOpts != null && !srcOpts["epg"].isNullOrBlank()) return true
        val ch = if (session.index >= 0 && session.index < session.channels.size) {
            session.channels[session.index]
        } else {
            null
        }
        val chOpts = ch?.options
        if (chOpts != null) {
            if (!chOpts["epg"].isNullOrBlank() ||
                !chOpts["catchup"].isNullOrBlank() ||
                !chOpts["catchup-source"].isNullOrBlank()
            ) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun restoreToolbarFocusAfterSubmenu(host: PlaybackControls) {
        val a = host.a
        if (!a.controlsVisible) return
        val anchor = host.menuAnchor
        if (anchor is Button &&
            anchor.isAttachedToWindow &&
            anchor.visibility == View.VISIBLE &&
            anchor.isFocusable
        ) {
            anchor.requestFocus()
            return
        }
        val lastBtn = host.lastFocusedModernButton
        if (lastBtn != null && lastBtn.isAttachedToWindow && lastBtn.visibility == View.VISIBLE) {
            lastBtn.requestFocus()
            return
        }
        val lastKey = host.lastFocusedActionKey
        if (!lastKey.isNullOrEmpty()) {
            val byKey = host.buttons[lastKey]
            if (byKey != null && byKey.isAttachedToWindow && byKey.visibility == View.VISIBLE) {
                byKey.requestFocus()
                return
            }
        }
        val allIconBtns = ArrayList<Button>()
        var prevIdx = -1
        var idx = 0
        for ((k, b) in host.buttons) {
            if (b !is KinoModernIconButton) continue
            if (b === lastBtn || k == lastKey) {
                prevIdx = idx
            }
            allIconBtns.add(b)
            idx++
        }
        if (prevIdx >= 0) {
            for (delta in 1 until allIconBtns.size) {
                val right = prevIdx + delta
                if (right < allIconBtns.size && allIconBtns[right].visibility == View.VISIBLE) {
                    allIconBtns[right].requestFocus()
                    return
                }
                val left = prevIdx - delta
                if (left >= 0 && allIconBtns[left].visibility == View.VISIBLE) {
                    allIconBtns[left].requestFocus()
                    return
                }
            }
        }
        for (b in allIconBtns) {
            if (b.visibility == View.VISIBLE) {
                b.requestFocus()
                return
            }
        }
        if (host.timeline != null && host.timeline.visibility == View.VISIBLE) {
            host.timeline.requestFocus()
        }
    }

    @JvmStatic
    fun syncModernActionVisibility(host: PlaybackControls) {
        val a = host.a
        val live = "live" == host.site.key
        val multiOrLive = live || (a.activeLine != null && a.activeLine!!.episodes != null && a.activeLine!!.episodes.size > 1)
        val prevFocused = a.currentFocus

        fun setVis(key: String, visible: Boolean) {
            val btn = host.buttons[key]
            if (btn is KinoModernIconButton) {
                btn.visibility = if (visible) View.VISIBLE else View.GONE
            }
        }

        setVis(TvPlayerToolbarOrder.KEY_NEXT_EPISODE, multiOrLive)
        setVis(TvPlayerToolbarOrder.KEY_EPISODES, multiOrLive)
        setVis(TvPlayerToolbarOrder.KEY_LINES, hasLinesCapability(host, live))
        setVis(TvPlayerToolbarOrder.KEY_SKIP_INTRO, !live)
        setVis(TvPlayerToolbarOrder.KEY_SKIP_OUTRO, !live)
        setVis(TvPlayerToolbarOrder.KEY_SPEED, !live)
        setVis(
            TvPlayerToolbarOrder.KEY_DANMAKU,
            !live && (host.modernTv || host.danmuController.playbackDanmuConfig().enabled),
        )
        setVis(TvPlayerToolbarOrder.KEY_SUBTITLES, !live)
        setVis(TvPlayerToolbarOrder.KEY_AUDIO_TRACKS, !live)
        setVis(TvPlayerToolbarOrder.KEY_EPG, hasLiveEpgCapability(host, live))

        if (!host.modernTv && host.classicGroupDividers.isNotEmpty()) {
            val visKeys = ArrayList<String>()
            for ((k, b) in host.buttons) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    visKeys.add(k)
                }
            }
            for (dIdx in host.classicGroupDividers.indices) {
                val div = host.classicGroupDividers[dIdx]
                val beforeK = host.classicDividerBeforeKey[dIdx]
                val afterK = host.classicDividerAfterKey[dIdx]
                val idxBefore = visKeys.indexOf(beforeK)
                val idxAfter = visKeys.indexOf(afterK)
                var showDiv = false
                if (idxBefore >= 0 && idxBefore + 1 < visKeys.size) {
                    val nextVisKey = visKeys[idxBefore + 1]
                    if (nextVisKey == afterK ||
                        (idxAfter < 0 &&
                            TvPlayerToolbarOrder.groupBucket(beforeK, live) !=
                            TvPlayerToolbarOrder.groupBucket(nextVisKey, live))
                    ) {
                        var earlierDividerAlreadyShown = false
                        for (prev in 0 until dIdx) {
                            if (host.classicGroupDividers[prev].visibility == View.VISIBLE &&
                                visKeys.indexOf(host.classicDividerBeforeKey[prev]) == idxBefore
                            ) {
                                earlierDividerAlreadyShown = true
                                break
                            }
                        }
                        showDiv = !earlierDividerAlreadyShown &&
                            TvPlayerToolbarOrder.groupBucket(beforeK, live) !=
                            TvPlayerToolbarOrder.groupBucket(nextVisKey, live)
                    }
                }
                div.visibility = if (showDiv) View.VISIBLE else View.GONE
            }
        }

        val vis = ArrayList<Button>()
        for (b in host.buttons.values) {
            if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                vis.add(b)
            }
        }
        if (vis.isEmpty()) return

        val sleepVisible = host.sleepWarningPill != null && host.sleepWarningPill.isShowing()
        val sleepExtendId = if (host.sleepWarningPill != null) host.sleepWarningPill.getExtendButtonId() else View.NO_ID
        val progressVisible = a.playerChrome == null ||
            a.playerChrome!!.progress == null ||
            a.playerChrome!!.progress.visibility == View.VISIBLE
        val hasSeekbar = PlaybackControls.isSeekTimelineFocusable(
            live,
            host.timeline != null && host.timeline.visibility == View.VISIBLE,
            progressVisible,
        )
        for (i in vis.indices) {
            val cur = vis[i]
            val prev = vis[(i - 1 + vis.size) % vis.size]
            val nxt = vis[(i + 1) % vis.size]
            cur.nextFocusLeftId = prev.id
            cur.nextFocusRightId = nxt.id
            cur.nextFocusUpId = if (hasSeekbar) {
                host.timeline.id
            } else {
                SleepTimerSheet.resolveActionUpFocusId(sleepVisible, sleepExtendId, cur.id)
            }
            cur.nextFocusDownId = cur.id
            val isFirst = i == 0
            val isLast = i == vis.size - 1
            cur.setOnKeyListener { _, keyCode, event ->
                if (isFirst && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (event.action == KeyEvent.ACTION_DOWN) prev.requestFocus()
                    return@setOnKeyListener true
                }
                if (isLast && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (event.action == KeyEvent.ACTION_DOWN) nxt.requestFocus()
                    return@setOnKeyListener true
                }
                false
            }
        }
        if (host.lastFocusedModernButton == null || host.lastFocusedModernButton!!.visibility != View.VISIBLE) {
            host.lastFocusedModernButton = vis[0]
        }
        if (prevFocused is KinoModernIconButton && prevFocused.visibility != View.VISIBLE) {
            restoreToolbarFocusAfterSubmenu(host)
        }
        host.timeline.nextFocusUpId = SleepTimerSheet.resolveActionUpFocusId(
            sleepVisible,
            sleepExtendId,
            host.timeline.id,
        )
        host.timeline.nextFocusDownId = host.lastFocusedModernButton!!.id
        refreshTooltipForCurrentFocus(host)
    }

    @JvmStatic
    fun relayout(host: PlaybackControls, mobileLandscape: Boolean) {
        if (mobileLandscape != host.currentMobileLandscape || host.dockOverlay!!.childCount == 0) {
            host.currentMobileLandscape = mobileLandscape
            rebuildToolDock(host, mobileLandscape)
        }
        val fsTool = host.buttons["fullscreen-tool"]
        if (fsTool != null) {
            fsTool.text = if (mobileLandscape) "竖屏" else "全屏"
        }
        if (host.a.isTvDevice()) {
            repositionActiveTooltipIfVisible(host)
        }
    }

    @JvmStatic
    fun rebuildToolDock(host: PlaybackControls, mobileLandscape: Boolean) {
        val a = host.a
        host.dockOverlay!!.removeAllViews()
        val tv = a.isTvDevice()
        val fsTool = host.buttons["fullscreen-tool"]
        if (fsTool != null) {
            fsTool.text = if (mobileLandscape) "竖屏" else "全屏"
        }
        if (!tv) {
            val col = a.vertical()
            col.isMotionEventSplittingEnabled = false
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.clipChildren = false
            col.clipToPadding = false
            col.setPadding(dp(a, 1), dp(a, 2), dp(a, 1), dp(a, 2))
            for (b in host.buttons.values) {
                if (b.visibility == View.GONE) continue
                (b.parent as? ViewGroup)?.removeView(b)
                b.setSingleLine(true)
                b.textSize = 11f
                b.minHeight = 0
                b.minimumHeight = 0
                val padH = dp(a, 2)
                b.setPadding(padH, 0, padH, 0)
                val w = dp(a, if (mobileLandscape) 40 else 44)
                val h = dp(a, if (mobileLandscape) 30 else 33)
                val size = LinearLayout.LayoutParams(w, h)
                size.setMargins(dp(a, 1), dp(a, 2), dp(a, 1), dp(a, 2))
                col.addView(b, size)
            }
            val vScroller = object : ScrollView(a) {
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.onInterceptTouchEvent(ev)
                }

                override fun onTouchEvent(ev: MotionEvent): Boolean {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.onTouchEvent(ev)
                }
            }
            vScroller.isVerticalScrollBarEnabled = false
            vScroller.isFillViewport = true
            vScroller.clipChildren = true
            vScroller.clipToPadding = true
            vScroller.addView(col, FrameLayout.LayoutParams(-1, -2))
            host.dockOverlay!!.addView(vScroller, LinearLayout.LayoutParams(-1, -1))
            return
        }

        val modernTv = host.modernTv
        host.classicGroupDividers.clear()
        host.classicDividerBeforeKey.clear()
        host.classicDividerAfterKey.clear()
        host.classicDockScroller = null
        val live = "live" == host.site.key
        val row = a.row()
        row.gravity = if (modernTv) (Gravity.START or Gravity.CENTER_VERTICAL) else Gravity.CENTER
        row.clipChildren = false
        row.clipToPadding = false
        val d = vp(a, 34f)
        val mH = vp(a, 4.5f)
        val mV = vp(a, if (modernTv) 3.0f else 2.0f)
        var prevKey: String? = null
        var firstModern = true
        for ((k, b) in host.buttons) {
            if (b !is KinoModernIconButton) continue
            (b.parent as? ViewGroup)?.removeView(b)
            if (!modernTv &&
                prevKey != null &&
                TvPlayerToolbarOrder.groupBucket(prevKey, live) != TvPlayerToolbarOrder.groupBucket(k, live)
            ) {
                val divider = View(a)
                divider.tag = "toolbar-group-gap"
                divider.isFocusable = false
                divider.isClickable = false
                divider.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                divider.setBackgroundColor(0x2effffff)
                val divLp = LinearLayout.LayoutParams(max(1, dp(a, 1)), vp(a, 18f))
                divLp.gravity = Gravity.CENTER_VERTICAL
                divLp.setMargins(vp(a, 6f), 0, vp(a, 6f), 0)
                row.addView(divider, divLp)
                host.classicGroupDividers.add(divider)
                host.classicDividerBeforeKey.add(prevKey)
                host.classicDividerAfterKey.add(k)
            }
            val size = if (modernTv) LinearLayout.LayoutParams(d, d) else LinearLayout.LayoutParams(-2, d)
            val leftM = if (modernTv && firstModern) 0 else mH
            size.setMargins(leftM, mV, mH, mV)
            row.addView(b, size)
            firstModern = false
            prevKey = k
        }
        if (!modernTv) {
            val hsv = HorizontalScrollView(a)
            hsv.tag = "classic-dock-scroller"
            hsv.isHorizontalScrollBarEnabled = false
            hsv.isSmoothScrollingEnabled = true
            hsv.overScrollMode = View.OVER_SCROLL_NEVER
            hsv.clipChildren = false
            hsv.clipToPadding = false
            hsv.isFocusable = false
            row.setPadding(vp(a, 6f), vp(a, 5f), vp(a, 6f), vp(a, 5f))
            hsv.addView(row, FrameLayout.LayoutParams(-2, -2))
            host.classicDockScroller = hsv
            host.dockOverlay!!.addView(hsv, LinearLayout.LayoutParams(-2, -2))
        } else {
            val rowLp = LinearLayout.LayoutParams(-2, -2)
            rowLp.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            host.dockOverlay!!.addView(row, rowLp)
        }
        syncModernActionVisibility(host)
    }

    @JvmStatic
    fun registerHiddenAction(host: PlaybackControls, key: String, action: Runnable) {
        val b = host.a.button(
            key,
            key,
            Runnable {
                host.menuAnchor = host.buttons["more"]
                action.run()
            },
        )
        b.visibility = View.GONE
        host.buttons[key] = b
    }

    @JvmStatic
    fun style1PillLabel(host: PlaybackControls, key: String): String {
        val live = host.site != null && "live" == host.site.key
        val eng = if (host.a.prefs != null) host.a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) else 0
        return TvPlayerToolbarOrder.classicPillLabel(key, live, host.effectivePlaybackSpeed(), host.a.playing, eng)
    }

    @JvmStatic
    fun addModernIcon(
        host: PlaybackControls,
        row: LinearLayout,
        label: String,
        key: String,
        iconKind: Int,
        action: Runnable,
    ): Button {
        val a = host.a
        val modernTv = host.modernTv
        val b = KinoModernIconButton(host, iconKind)
        b.tag = key
        b.contentDescription = label
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.isClickable = true
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        val d = vp(a, 34f)
        val radiusDp = max(12, ((d * 0.5f) / a.resources.displayMetrics.density).roundToInt())
        val iconPadLeft = vp(a, 10f)
        val iconDrawDiam = vp(a, 18f)
        val pillPadLeft = iconPadLeft + iconDrawDiam + vp(a, 5f)
        val pillPadRight = vp(a, 12f)
        if (modernTv) {
            b.text = label
            b.setHorizontallyScrolling(false)
            b.gravity = Gravity.LEFT or Gravity.TOP
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0f)
            b.setTextColor(Color.TRANSPARENT)
            b.setPadding(0, 0, 0, 0)
        } else {
            val u = PlayerChrome.modernUnit(a)
            b.iconPadLeft = iconPadLeft
            b.iconDrawDiam = iconDrawDiam
            b.text = style1PillLabel(host, key)
            b.setSingleLine(true)
            b.setHorizontallyScrolling(false)
            b.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.2f)
            b.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            b.setTextColor(0xfff5f7fb.toInt())
            b.setPadding(pillPadLeft, 0, pillPadRight, 0)
        }
        val idleCircle = GradientDrawable()
        idleCircle.setColor(if (modernTv) Color.TRANSPARENT else TvDesignTokens.SURFACE_GLASS_LOW)
        idleCircle.cornerRadius = d * 0.5f
        if (!modernTv) {
            idleCircle.setStroke(max(1, dp(a, 1)), TvDesignTokens.STROKE_HAIRLINE)
        }
        b.background = idleCircle
        b.elevation = 0f
        a.pressFeedback(b)
        b.setOnClickListener {
            host.menuAnchor = host.buttons[key]
            action.run()
        }
        b.setOnFocusChangeListener { _, focused ->
            if (focused) {
                host.lastFocusedModernButton = b
                host.lastFocusedActionKey = key
                host.timeline.nextFocusDownId = b.id
                if (modernTv) {
                    showButtonTooltip(host, b, key)
                } else {
                    val scroller = host.classicDockScroller
                    if (scroller != null) {
                        val targetX = max(0, b.left - (scroller.width - b.width) / 2)
                        if (a.reduced) scroller.scrollTo(targetX, 0) else scroller.smoothScrollTo(targetX, 0)
                    }
                }
            } else if (modernTv) {
                scheduleHideButtonTooltip(host)
            }
            if (modernTv) {
                FocusMotion.style(
                    a,
                    b,
                    focused,
                    Color.TRANSPARENT,
                    MainActivity.WHITE,
                    radiusDp,
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    false,
                    1.12f,
                )
                b.setPadding(0, 0, 0, 0)
            } else {
                FocusMotion.style(
                    a,
                    b,
                    focused,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    TvDesignTokens.FOCUS_FILL_PEARL,
                    radiusDp,
                    TvDesignTokens.TEXT_PRIMARY,
                    TvDesignTokens.TEXT_ON_FOCUS,
                    false,
                    1.06f,
                )
                val pillBg = GradientDrawable().apply {
                    setColor(if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW)
                    cornerRadius = d * 0.5f
                    setStroke(
                        if (focused) max(2, dp(a, 2)) else max(1, dp(a, 1)),
                        if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE
                    )
                }
                b.background = pillBg
                b.elevation = 0f
                b.setPadding(pillPadLeft, 0, pillPadRight, 0)
            }
            b.invalidate()
        }
        val mH = vp(a, if (modernTv) 5.5f else 4.5f)
        val mV = vp(a, if (modernTv) 3.0f else 2.0f)
        val size = if (modernTv) LinearLayout.LayoutParams(d, d) else LinearLayout.LayoutParams(-2, d)
        size.setMargins(mH, mV, mH, mV)
        row.addView(b, size)
        host.buttons[key] = b
        return b
    }

    @JvmStatic
    fun addClassicButton(
        host: PlaybackControls,
        row: LinearLayout,
        title: String,
        key: String,
        action: Runnable,
    ): Button {
        val a = host.a
        val b = a.button(
            title,
            key,
            Runnable {
                host.menuAnchor = host.buttons[key]
                action.run()
            },
        )
        b.setSingleLine(true)
        b.ellipsize = TextUtils.TruncateAt.END
        b.textSize = 12.5f
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = dp(a, 42)
        b.minimumHeight = dp(a, 42)
        fun makeClassicPill(focused: Boolean): GradientDrawable = GradientDrawable().apply {
            setColor(if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW)
            cornerRadius = dp(a, 19).toFloat()
            setStroke(
                if (focused) max(2, dp(a, 2)) else max(1, dp(a, 1)),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE
            )
        }
        b.background = makeClassicPill(false)
        b.elevation = 0f
        val padH = dp(a, 4)
        b.setPadding(padH, 0, padH, 0)
        b.setOnFocusChangeListener { _, focused ->
            if (focused) showButtonTooltip(host, b, key) else scheduleHideButtonTooltip(host)
            FocusMotion.style(
                a,
                b,
                focused,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                19,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.03f,
            )
            b.background = makeClassicPill(focused)
            b.elevation = 0f
            b.setPadding(padH, 0, padH, 0)
        }
        val btnWidth = dp(a, 58)
        val marginH = dp(a, 3)
        val size = LinearLayout.LayoutParams(btnWidth, dp(a, 42))
        size.setMargins(marginH, dp(a, 4), marginH, dp(a, 4))
        row.addView(b, size)
        host.buttons[key] = b
        return b
    }

    @JvmStatic
    fun updateLabels(host: PlaybackControls) {
        val a = host.a
        var classicPillTextChanged = false
        val rate = host.effectivePlaybackSpeed()
        val speedBtn = host.buttons["speed"]
        if (speedBtn != null) {
            if (speedBtn is KinoModernIconButton) {
                speedBtn.contentDescription = if (abs(rate - 1f) < 0.01f) "倍速" else "倍速 ${rate}×"
                if (!host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SPEED)
                    if (!nextLabel.contentEquals(speedBtn.text)) {
                        speedBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
            } else {
                speedBtn.text = if (abs(rate - 1f) < 0.01f) "倍速" else "${rate}×"
            }
        }
        val introBtn = host.buttons["skip-intro-tool"]
        if (introBtn != null) {
            val s = PlaybackControls.getVideoIntro(a, host.site, host.video)
            val fmt = if (s > 0) PlaybackController.formatTime(s * 1000) else ""
            introBtn.contentDescription = if (s > 0) {
                "片头 $fmt · 单击设当前 / 双击编辑"
            } else {
                "片头 · 单击设当前 / 双击编辑"
            }
            if (introBtn !is KinoModernIconButton) {
                introBtn.text = if (s > 0) "片头 $fmt" else "片头"
            } else if (!host.modernTv) {
                val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SKIP_INTRO)
                if (!nextLabel.contentEquals(introBtn.text)) {
                    introBtn.text = nextLabel
                    classicPillTextChanged = true
                }
            }
            introBtn.invalidate()
        }
        val outroBtn = host.buttons["skip-outro-tool"]
        if (outroBtn != null) {
            val s = PlaybackControls.getVideoOutro(a, host.site, host.video)
            val fmt = if (s > 0) PlaybackController.formatTime(s * 1000) else ""
            outroBtn.contentDescription = if (s > 0) {
                "片尾 结束前 $fmt · 单击设当前 / 双击编辑"
            } else {
                "片尾 · 单击设当前 / 双击编辑"
            }
            if (outroBtn !is KinoModernIconButton) {
                outroBtn.text = if (s > 0) "片尾 $fmt" else "片尾"
            } else if (!host.modernTv) {
                val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SKIP_OUTRO)
                if (!nextLabel.contentEquals(outroBtn.text)) {
                    outroBtn.text = nextLabel
                    classicPillTextChanged = true
                }
            }
            outroBtn.invalidate()
        }
        val decBtn = host.buttons["decoder"]
        if (decBtn != null) {
            val eng = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0)
            val engLabel = when (eng) {
                3 -> "MPV"
                2 -> "IJK"
                1 -> "系统"
                else -> "Exo"
            }
            if (decBtn is KinoModernIconButton) {
                decBtn.contentDescription = "解码 · $engLabel"
                if (a.isTvDevice() && !host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_DECODER)
                    if (!nextLabel.contentEquals(decBtn.text)) {
                        decBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
                decBtn.invalidate()
            } else {
                decBtn.text = engLabel
            }
        }
        refreshPlayPauseGlyph(host)
        if (classicPillTextChanged && a.isTvDevice() && !host.modernTv && a.playerChrome != null) {
            a.playerChrome!!.scheduleLayout()
        }
        val activeTip = host.activeTooltipButton
        if (host.modernTv && a.isTvDevice() && activeTip != null && activeTip.hasFocus()) {
            refreshTooltipForCurrentFocus(host)
        }
        host.danmuController.refreshDanmuBadgeIcon()
    }
}
