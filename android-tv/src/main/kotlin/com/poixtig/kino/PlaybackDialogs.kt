/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino

import java.util.Locale
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Playback subtitle style/adjuster drawers and per-video intro/outro skip records and dialogs
 * extracted from [PlaybackControls].
 */
internal object PlaybackDialogs {

    @JvmStatic
    fun showSubtitleStyleDrawer(
        a: MainActivity,
        selectedIndex: Int,
        onSelect: PlayerBubble.IntAction?
    ) {
        KinoPlaybackSubtitleStyleDrawer.showSubtitleStyleDrawer(a, selectedIndex, onSelect ?: PlayerBubble.IntAction {})
    }

    @JvmStatic
    fun showSubtitleAdjuster(
        a: MainActivity,
        liveSub: SubtitleOverlayView?,
        onChanged: Runnable?
    ) {
        if (a.isFinishing || a.isDestroyed) return
        val dlg: Dialog = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
        }
        if (liveSub != null) {
            liveSub.visibility = View.INVISIBLE
            if (a.controlsVisible) a.showControls(false)
        }

        val fullRoot = FrameLayout(a)
        fullRoot.setBackgroundColor(if (liveSub == null) TvDesignTokens.BG_CANVAS else 0x28000000)

        val previewCanvas = SubtitleOverlayView(a)
        previewCanvas.setPreviewActive(true)
        previewCanvas.setShowAxisGuides(true)
        fullRoot.addView(previewCanvas, FrameLayout.LayoutParams(-1, -1))

        val sizeBarRef = arrayOfNulls<SeekBar>(1)
        val weightBarRef = arrayOfNulls<SeekBar>(1)
        val sizeValRef = arrayOfNulls<TextView>(1)
        val weightValRef = arrayOfNulls<TextView>(1)
        val posValRef = arrayOfNulls<TextView>(1)
        val styleBtnTextRef = arrayOfNulls<TextView>(1)
        val presetButtons = ArrayList<Button>(SubtitleOverlayView.STYLE_SHORT_NAMES.size)
        val initialTvFocusRef = arrayOfNulls<View>(1)
        val internalSync = booleanArrayOf(false)
        val savedScrollY = a.scroll?.scrollY ?: 0
        val curFocus = a.currentFocus
        val savedFocusTag: String? =
            if (curFocus != null && curFocus.tag is String) {
                curFocus.tag as String
            } else {
                a.current?.focus
            }
        val savedDescendantFocus =
            a.scroll?.descendantFocusability ?: ViewGroup.FOCUS_AFTER_DESCENDANTS
        if (liveSub == null) {
            a.scroll?.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }

        val syncState = Runnable {
            val sz = Prefs.clampSubtitleSize(a.prefs.getInt(Prefs.SUBTITLE_SIZE, SubtitleOverlayView.DEFAULT_SIZE))
            val bt = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP))
            val st = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, SubtitleOverlayView.DEFAULT_STYLE))
            val wt = Prefs.clampSubtitleWeight(a.prefs.getInt(Prefs.SUBTITLE_WEIGHT, SubtitleOverlayView.DEFAULT_WEIGHT))
            val ox = Prefs.clampSubtitleOffsetX(a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0))

            previewCanvas.applyStylePreset(st, wt)
            previewCanvas.setSubtitleSizeValue(sz)
            previewCanvas.setSubtitleBottomDp(bt)
            previewCanvas.setHorizontalOffsetPercent(ox)

            internalSync[0] = true
            sizeBarRef[0]?.progress = sz - 25
            weightBarRef[0]?.progress = wt
            internalSync[0] = false

            sizeValRef[0]?.text = sz.toString()
            weightValRef[0]?.text = wt.toString()
            posValRef[0]?.text =
                "高度 ${bt}dp · " +
                    if (abs(ox) <= 2) "中轴线居中" else "水平 ${if (ox > 0) "+" else ""}$ox"
            styleBtnTextRef[0]?.let { btn ->
                btn.text = "字幕外观与样式  ·  ${SubtitleOverlayView.STYLE_LABELS[st]}  ▸"
                btn.setTextColor(SubtitleOverlayView.STYLE_COLORS[st])
            }
            for (pi in presetButtons.indices) {
                val pb = presetButtons[pi]
                val isCur = pi == st
                val focused = pb.isFocused
                pb.text = SubtitleOverlayView.STYLE_SHORT_NAMES[pi]
                FocusMotion.style(
                    a, pb, focused,
                    if (isCur) 0x34FFFFFF else 0x14FFFFFF,
                    0xFFF5F5F7.toInt(),
                    12,
                    if (pi == 0 && !focused) 0xFFFFCE54.toInt() else SubtitleOverlayView.STYLE_COLORS[pi],
                    0xFF121216.toInt(),
                    false,
                    1.02f,
                )
            }
            if (liveSub != null) onChanged?.run()
        }

        val resetDefaults = Runnable {
            a.prefs
                .edit()
                .putInt(Prefs.SUBTITLE_SIZE, SubtitleOverlayView.DEFAULT_SIZE)
                .putInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP)
                .putInt(Prefs.SUBTITLE_WEIGHT, SubtitleOverlayView.DEFAULT_WEIGHT)
                .putInt(Prefs.SUBTITLE_OFFSET_X, 0)
                .putInt(Prefs.SUBTITLE_STYLE, 0)
                .apply()
            syncState.run()
        }

        run {
            // TV FULL-SCREEN SUBTITLE PREVIEW & ADJUSTER
            val tvPanel = a.vertical()
            tvPanel.setPadding(a.dp(22f), a.dp(16f), a.dp(22f), a.dp(16f))
            tvPanel.background =
                TvGlassTier.createLiquidPanel(a, a.dp(20f).toFloat(), TvGlassTier.currentTier(a))

            val headerRow = a.row()
            headerRow.gravity = Gravity.CENTER_VERTICAL
            val title = a.text("字幕外观与排版", 16.5f, MainActivity.WHITE)
            title.setTypeface(null, Typeface.BOLD)
            headerRow.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            val posStatus = a.text("", 14f, 0xFFE6E8EC.toInt())
            posValRef[0] = posStatus
            headerRow.addView(posStatus)
            tvPanel.addView(headerRow, LinearLayout.LayoutParams(-1, -2))
            a.gap(tvPanel, 10)

            // 1. D-Pad Position Control Row (Interactive 2D D-Pad Mode + Quick Step Buttons)
            val posDpadActive = booleanArrayOf(false)
            val posRow = a.row()
            posRow.gravity = Gravity.CENTER_VERTICAL
            val posDpadBtn = a.button("方向键全向微调位置", "tv-sub-pos-mode") {}
            posDpadBtn.id = View.generateViewId()
            posDpadBtn.nextFocusUpId = posDpadBtn.id
            posDpadBtn.nextFocusLeftId = posDpadBtn.id
            posDpadBtn.textSize = 13f
            posDpadBtn.minHeight = a.dp(40f)
            posDpadBtn.minimumHeight = a.dp(40f)
            initialTvFocusRef[0] = posDpadBtn

            val updatePosModeUi = Runnable {
                val active = posDpadActive[0]
                posDpadBtn.text =
                    if (active) "● 正在用 ▲▼◀▶ 调节位置（按确认键或返回键退出位置模式）"
                    else "方向键全向微调位置"
                val selfId = posDpadBtn.id
                posDpadBtn.nextFocusUpId = selfId
                posDpadBtn.nextFocusLeftId = selfId
                posDpadBtn.nextFocusDownId = if (active) selfId else View.NO_ID
                posDpadBtn.nextFocusRightId = if (active) selfId else View.NO_ID
            }

            posDpadBtn.setOnClickListener {
                posDpadActive[0] = !posDpadActive[0]
                updatePosModeUi.run()
                posDpadBtn.requestFocus()
            }

            val posModeKeyHandler = View.OnKeyListener { _, keyCode, event ->
                if (!posDpadActive[0]) return@OnKeyListener false
                val action = event.action
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (action == KeyEvent.ACTION_DOWN) {
                            val bt =
                                Prefs.clampSubtitleBottom(
                                    a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP) + 4
                                )
                            a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply()
                            syncState.run()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (action == KeyEvent.ACTION_DOWN) {
                            val bt =
                                Prefs.clampSubtitleBottom(
                                    a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP) - 4
                                )
                            a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply()
                            syncState.run()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (action == KeyEvent.ACTION_DOWN) {
                            var ox =
                                Prefs.clampSubtitleOffsetX(
                                    a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0) - 4
                                )
                            if (abs(ox) <= 2) ox = 0
                            a.prefs.edit().putInt(Prefs.SUBTITLE_OFFSET_X, ox).apply()
                            syncState.run()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (action == KeyEvent.ACTION_DOWN) {
                            var ox =
                                Prefs.clampSubtitleOffsetX(
                                    a.prefs.getInt(Prefs.SUBTITLE_OFFSET_X, 0) + 4
                                )
                            if (abs(ox) <= 2) ox = 0
                            a.prefs.edit().putInt(Prefs.SUBTITLE_OFFSET_X, ox).apply()
                            syncState.run()
                        }
                        true
                    }
                    KeyEvent.KEYCODE_BACK,
                    KeyEvent.KEYCODE_ESCAPE,
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (action == KeyEvent.ACTION_UP) {
                            posDpadActive[0] = false
                            updatePosModeUi.run()
                            posDpadBtn.requestFocus()
                        }
                        true
                    }
                    else -> true
                }
            }

            posDpadBtn.setOnKeyListener(posModeKeyHandler)
            dlg.setOnKeyListener { _, keyCode, event ->
                posModeKeyHandler.onKey(posDpadBtn, keyCode, event)
            }
            val posBtnLp = LinearLayout.LayoutParams(0, a.dp(40f), 1f)
            posBtnLp.rightMargin = a.dp(8f)
            posRow.addView(posDpadBtn, posBtnLp)

            val upBtn = a.button("▲ 上移", "tv-sub-up") {
                val bt = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP) + 6)
                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply()
                syncState.run()
            }
            upBtn.id = View.generateViewId()
            upBtn.nextFocusUpId = upBtn.id
            upBtn.textSize = 12.5f
            upBtn.minHeight = a.dp(40f)
            upBtn.minimumHeight = a.dp(40f)
            val upLp = LinearLayout.LayoutParams(-2, a.dp(40f))
            upLp.rightMargin = a.dp(6f)
            posRow.addView(upBtn, upLp)

            val downBtn = a.button("▼ 下移", "tv-sub-down") {
                val bt = Prefs.clampSubtitleBottom(a.prefs.getInt(Prefs.SUBTITLE_BOTTOM, SubtitleOverlayView.DEFAULT_BOTTOM_DP) - 6)
                a.prefs.edit().putInt(Prefs.SUBTITLE_BOTTOM, bt).apply()
                syncState.run()
            }
            downBtn.id = View.generateViewId()
            downBtn.nextFocusUpId = downBtn.id
            downBtn.nextFocusRightId = downBtn.id
            downBtn.textSize = 12.5f
            downBtn.minHeight = a.dp(40f)
            downBtn.minimumHeight = a.dp(40f)
            posRow.addView(downBtn, LinearLayout.LayoutParams(-2, a.dp(40f)))
            tvPanel.addView(posRow, LinearLayout.LayoutParams(-1, -2))

            a.gap(tvPanel, 8)

            // 2. Dedicated SeekBar Slider for Subtitle Size (字幕大小)
            val sizeRow = a.row()
            sizeRow.gravity = Gravity.CENTER_VERTICAL
            sizeRow.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
            fun sliderRowBg(focused: Boolean): GradientDrawable = GradientDrawable().apply {
                setColor(if (focused) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW)
                cornerRadius = a.dp(12f).toFloat()
                setStroke(
                    if (focused) max(2, a.dp(2f)) else max(1, a.dp(1f)),
                    if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE
                )
            }
            sizeRow.background = sliderRowBg(false)
            sizeRow.elevation = 0f
            val sizeLbl = a.text("字号（◀ ▶ 微调）", 13.5f, TvDesignTokens.TEXT_PRIMARY)
            sizeRow.addView(sizeLbl, LinearLayout.LayoutParams(a.dp(150f), -2))
            val tvSizeBar = SeekBar(a)
            tvSizeBar.max = 40
            tvSizeBar.keyProgressIncrement = 2
            UiCompat.setDefaultFocusHighlightEnabled(tvSizeBar, false)
            tvSizeBar.isFocusable = true
            UiCompat.tintSeekBar(tvSizeBar, TvDesignTokens.FOCUS_FILL_PEARL, TvDesignTokens.FOCUS_FILL_PEARL)
            tvSizeBar.setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    sizeRow,
                    f,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    TvDesignTokens.SURFACE_GLASS_HIGH,
                    12,
                    TvDesignTokens.TEXT_PRIMARY,
                    TvDesignTokens.TEXT_PRIMARY,
                    false,
                    1.015f
                )
                sizeRow.background = sliderRowBg(f)
                sizeRow.elevation = 0f
            }
            sizeBarRef[0] = tvSizeBar
            sizeRow.addView(tvSizeBar, LinearLayout.LayoutParams(0, -2, 1f))
            val tvSizeVal = a.text("45", 14f, TvDesignTokens.TEXT_PRIMARY)
            tvSizeVal.fontFeatureSettings = "tnum"
            tvSizeVal.gravity = Gravity.RIGHT
            sizeValRef[0] = tvSizeVal
            sizeRow.addView(tvSizeVal, LinearLayout.LayoutParams(a.dp(40f), -2))
            tvPanel.addView(sizeRow, LinearLayout.LayoutParams(-1, -2))

            a.gap(tvPanel, 8)

            // 3. Dedicated SeekBar Slider for Subtitle Weight / Thickness (字体粗细)
            val weightRow = a.row()
            weightRow.gravity = Gravity.CENTER_VERTICAL
            weightRow.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
            weightRow.background = sliderRowBg(false)
            weightRow.elevation = 0f
            val weightLbl = a.text("描边与粗细", 13.5f, TvDesignTokens.TEXT_PRIMARY)
            weightRow.addView(weightLbl, LinearLayout.LayoutParams(a.dp(150f), -2))
            val tvWeightBar = SeekBar(a)
            tvWeightBar.max = 100
            tvWeightBar.keyProgressIncrement = 5
            UiCompat.setDefaultFocusHighlightEnabled(tvWeightBar, false)
            tvWeightBar.isFocusable = true
            UiCompat.tintSeekBar(tvWeightBar, TvDesignTokens.FOCUS_FILL_PEARL, TvDesignTokens.FOCUS_FILL_PEARL)
            tvWeightBar.setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    weightRow,
                    f,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    TvDesignTokens.SURFACE_GLASS_HIGH,
                    12,
                    TvDesignTokens.TEXT_PRIMARY,
                    TvDesignTokens.TEXT_PRIMARY,
                    false,
                    1.015f
                )
                weightRow.background = sliderRowBg(f)
                weightRow.elevation = 0f
            }
            weightBarRef[0] = tvWeightBar
            weightRow.addView(tvWeightBar, LinearLayout.LayoutParams(0, -2, 1f))
            val tvWeightVal = a.text("50", 14f, TvDesignTokens.TEXT_PRIMARY)
            tvWeightVal.fontFeatureSettings = "tnum"
            tvWeightVal.gravity = Gravity.RIGHT
            weightValRef[0] = tvWeightVal
            weightRow.addView(tvWeightVal, LinearLayout.LayoutParams(a.dp(40f), -2))
            tvPanel.addView(weightRow, LinearLayout.LayoutParams(-1, -2))

            tvSizeBar.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                        if (internalSync[0]) return
                        a.prefs.edit().putInt(Prefs.SUBTITLE_SIZE, 25 + p).apply()
                        syncState.run()
                    }

                    override fun onStartTrackingTouch(b: SeekBar) {}

                    override fun onStopTrackingTouch(b: SeekBar) {}
                }
            )
            tvWeightBar.setOnSeekBarChangeListener(
                object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                        if (internalSync[0]) return
                        a.prefs.edit().putInt(Prefs.SUBTITLE_WEIGHT, p).apply()
                        syncState.run()
                    }

                    override fun onStartTrackingTouch(b: SeekBar) {}

                    override fun onStopTrackingTouch(b: SeekBar) {}
                }
            )

            a.gap(tvPanel, 8)

            // 4. Inline 5 Cinema Style Presets Row (no secondary drawer jump needed)
            val shortPresetLabels = SubtitleOverlayView.STYLE_SHORT_NAMES
            val presetRow = a.row()
            presetRow.gravity = Gravity.CENTER_VERTICAL
            for (pi in shortPresetLabels.indices) {
                val pIdx = pi
                val pb = a.button(shortPresetLabels[pi], "tv-sub-preset-$pi") {
                    a.prefs.edit().putInt(Prefs.SUBTITLE_STYLE, pIdx).apply()
                    syncState.run()
                }
                pb.id = View.generateViewId()
                pb.textSize = 12.5f
                pb.minHeight = a.dp(36f)
                pb.minimumHeight = a.dp(36f)
                pb.setSingleLine(true)
                pb.setPadding(a.dp(6f), 0, a.dp(6f), 0)
                pb.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        a.prefs.edit().putInt(Prefs.SUBTITLE_STYLE, pIdx).apply()
                    }
                    syncState.run()
                }
                presetButtons.add(pb)
                val pLp = LinearLayout.LayoutParams(0, a.dp(36f), 1f)
                if (pi < shortPresetLabels.lastIndex) pLp.rightMargin = a.dp(6f)
                presetRow.addView(pb, pLp)
            }
            tvPanel.addView(presetRow, LinearLayout.LayoutParams(-1, -2))
            a.gap(tvPanel, 8)

            // 5. Compact Bottom Actions Row (Center Reset + Cinema Default + Done)
            val bottomRow = a.row()
            bottomRow.gravity = Gravity.CENTER_VERTICAL
            val centerBtn = a.button("水平归中", "tv-sub-center") {
                a.prefs.edit().putInt(Prefs.SUBTITLE_OFFSET_X, 0).apply()
                syncState.run()
            }
            centerBtn.id = View.generateViewId()
            centerBtn.nextFocusDownId = centerBtn.id
            centerBtn.nextFocusLeftId = centerBtn.id
            centerBtn.textSize = 13f
            centerBtn.minHeight = a.dp(40f)
            centerBtn.minimumHeight = a.dp(40f)
            val centerLp = LinearLayout.LayoutParams(0, a.dp(40f), 1f)
            centerLp.rightMargin = a.dp(8f)
            bottomRow.addView(centerBtn, centerLp)

            val resetBtn = a.button("恢复默认", "tv-sub-reset", resetDefaults)
            resetBtn.id = View.generateViewId()
            resetBtn.nextFocusDownId = resetBtn.id
            resetBtn.textSize = 13f
            resetBtn.minHeight = a.dp(42f)
            resetBtn.minimumHeight = a.dp(42f)
            val resetLp = LinearLayout.LayoutParams(-2, a.dp(42f))
            resetLp.rightMargin = a.dp(8f)
            bottomRow.addView(resetBtn, resetLp)

            val doneBtn = a.button("完成", "tv-sub-done") { TvDialogFocusCoordinator.safeDismiss(dlg) }
            doneBtn.id = View.generateViewId()
            doneBtn.nextFocusDownId = doneBtn.id
            doneBtn.nextFocusRightId = doneBtn.id
            doneBtn.textSize = 13f
            doneBtn.minHeight = a.dp(42f)
            doneBtn.minimumHeight = a.dp(42f)
            bottomRow.addView(doneBtn, LinearLayout.LayoutParams(-2, a.dp(42f)))
            tvPanel.addView(bottomRow, LinearLayout.LayoutParams(-1, -2))

            val panelLp =
                FrameLayout.LayoutParams(
                    min(a.windowWidth() - a.dp(48f), a.dp(660f)),
                    -2,
                    Gravity.TOP or Gravity.CENTER_HORIZONTAL
                )
            panelLp.topMargin = a.dp(24f)
            fullRoot.addView(tvPanel, panelLp)
        }

        syncState.run()

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, savedFocusTag)
        dlg.setOnDismissListener {
            if (liveSub == null) {
                a.scroll?.let { scroller ->
                    scroller.descendantFocusability = savedDescendantFocus
                    scroller.scrollTo(0, savedScrollY)
                }
                a.current?.let { cur ->
                    if (savedFocusTag != null) cur.focus = savedFocusTag
                    cur.scroll = savedScrollY
                }
            }
            if (liveSub != null) {
                liveSub.setPreviewActive(false)
                liveSub.visibility = View.VISIBLE
            }
            onChanged?.run()
            TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, liveSub != null)
        }
        dlg.setContentView(fullRoot, ViewGroup.LayoutParams(a.windowWidth(), a.windowHeight()))
        TvDialogFocusCoordinator.safeShow(dlg)
        dlg.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
        initialTvFocusRef[0]?.let { target ->
            target.requestFocus()
            target.post { target.requestFocus() }
        }
    }

    @JvmStatic
    fun getVideoIntro(a: MainActivity?, site: Cms.Site?, video: Cms.Video?): Int {
        if (a == null) return 0
        val siteKey = site?.key ?: ""
        val videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode)
        if (a.privateMode) {
            return VideoSkipStore.getPrivateSkip(siteKey, videoId, true)
        }
        return com.poixtig.kino.data.KinoVideoSkipRepository.getIntro(a, siteKey, videoId)
    }

    @JvmStatic
    fun getVideoOutro(a: MainActivity?, site: Cms.Site?, video: Cms.Video?): Int {
        if (a == null) return 0
        val siteKey = site?.key ?: ""
        val videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode)
        if (a.privateMode) {
            return VideoSkipStore.getPrivateSkip(siteKey, videoId, false)
        }
        return com.poixtig.kino.data.KinoVideoSkipRepository.getOutro(a, siteKey, videoId)
    }

    @JvmStatic
    fun setVideoSkip(
        a: MainActivity?,
        site: Cms.Site?,
        video: Cms.Video?,
        intro: Boolean,
        seconds: Int
    ) {
        if (a == null) return
        if (a.isTvDevice() && !a.privateMode && VideoMarkerRepository.clearing()) {
            a.toast("正在保存清除结果，请稍候")
            return
        }
        val siteKey = site?.key ?: ""
        val videoId = VideoSkipStore.videoKeyFrom(video, a.activeEpisode)
        if (a.privateMode) {
            VideoSkipStore.setPrivateSkip(siteKey, videoId, intro, seconds)
            return
        }
        com.poixtig.kino.data.KinoVideoSkipRepository.setSkip(a, siteKey, videoId, intro, seconds)
    }

    @JvmStatic
    fun countVideoSkipRecords(a: MainActivity?): Int {
        if (a == null) return 0
        if (a.privateMode) return VideoSkipStore.countPrivateRecords()
        return com.poixtig.kino.data.KinoVideoSkipRepository.count(a)
    }

    @JvmStatic
    fun clearVideoSkipRecords(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.switchingPrivacy || a.isDestroyed) return

        if (VideoMarkerRepository.clearing()) {
            a.toast("正在保存清除结果，请稍候")
            return
        }
        a.markerHost?.abort()
        a.playbackControls?.resetMarkers()
        if (a.privateMode) {
            VideoMarkerRepository.clearPrivate()
            VideoSkipStore.clearPrivateRecords()
            a.toast("已清除当前空间的片头片尾记录")
            onChanged?.run()
            return
        }
        val capturedPrefs = a.prefs ?: return
        val generation = a.generation
        val context = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        com.poixtig.kino.data.KinoVideoSkipRepository.clearAll(a)
        val clear = VideoMarkerRepository.preparePublicClear(a.filesDir) ?: return
        a.toast("正在清除当前空间的记录")
        try {
            MarkerClearTask.submit(
                clear,
                { MarkerLegacyCommit.clear(capturedPrefs) }
            ) { newer, failure ->
                // Release even if the old Activity is destroyed and its UI queue is discarded.
                VideoMarkerRepository.finishClear()
                a.ui.post {
                    if (a.isFinishing ||
                        a.isDestroyed ||
                        a.switchingPrivacy ||
                        a.generation != generation ||
                        a.prefs !== capturedPrefs ||
                        !context.matches(a.config, a.privateMode, a.engineEpoch)
                    ) {
                        return@post
                    }
                    a.playbackControls?.resetMarkers()
                    if (failure != null) {
                        a.notice(
                            if (newer) "新标记已清空，旧记录写盘未确认，请重新检查"
                            else "新标记清除未确认，旧记录保留：${failure.message}"
                        )
                        return@post
                    }
                    a.toast("已清除当前空间的片头片尾记录")
                    onChanged?.run()
                }
            }
        } catch (_: RuntimeException) {
            VideoMarkerRepository.finishClear()
            a.notice("清除任务未启动，原记录保留")
        }
    }

    @JvmStatic
    fun showSkipAdjuster(
        a: MainActivity?,
        intro: Boolean,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int,
        onChanged: Runnable?
    ) {
        showVideoSkipRecordsDialog(a, onChanged)
    }

    @JvmStatic
    fun showVideoSkipRecordsDialog(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val count = countVideoSkipRecords(a)
        val v2Count = if (a.isTvDevice()) VideoMarkerRepository.count(a) else 0
        val b =
            AppDialog.Builder(a)
                .setTitle("片头片尾独立记录")
                .setMessage(
                    if (a.isTvDevice()) {
                        "旧记录为片头持续秒数/片尾剩余秒数；新标记为本集本线路绝对毫秒节点，互不改写。\n旧记录：" +
                            count +
                            "，新标记：" +
                            (if (v2Count < 0) "读取失败，原文件保留" else v2Count.toString()) +
                            "。\n清空将删除本空间两代记录及当前会话标记；不影响另一空间或远端。"
                    } else {
                        "每部影片在播放页面点击「片头」或「片尾」按钮时，会优先默认记录当前播放时间，并支持按秒微调。\n\n" +
                            "记录仅对当前影片独立生效，不会全局同步影响其他影视。\n" +
                            "当前本机已保存：" +
                            count +
                            " 部影片记录。"
                    }
                )
                .setNegativeButton("关闭", null)
        if (count > 0 || a.isTvDevice()) {
            b.setPositiveButton("清空全部记录") { _, _ -> clearVideoSkipRecords(a, onChanged) }
        }
        b.show()
    }

    @JvmStatic
    fun showSkipAdjuster(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video?,
        intro: Boolean,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int,
        onChanged: Runnable?
    ) {
        if (a.isFinishing || a.isDestroyed) return
        if (site == null || video == null) {
            showVideoSkipRecordsDialog(a, onChanged)
            return
        }
        var currentSec = a.getVideoSkipSeconds(site, video, intro).coerceIn(0, 600)
        val capturedSec = PlaybackControls.captureSkipSecondsFromPlayback(intro, currentPlayerPosMs, currentPlayerDurMs)
        val titleText = if (intro) "跳过片头设置" else "跳过片尾设置"
        val unitDesc = if (intro) "片头跳过时长（仅当前影片生效）" else "片尾提前跳过时长（仅当前影片生效）"

        fun formatSec(sec: Int): String {
            if (sec <= 0) return "已关闭（0 秒）"
            val m = sec / 60
            val s = sec % 60
            return if (m > 0) "${m}分${String.format(Locale.ROOT, "%02d", s)}秒（${sec}秒）" else "${sec}秒"
        }

        TvNativeDialogKit.showRightDrawer(
            a = a,
            diagName = if (intro) "skip-intro-adjuster" else "skip-outro-adjuster",
            title = titleText,
            subtitle = unitDesc,
            widthDp = 440f,
            contentBuilder = { dlg, container ->
                val statusView = TextView(a).apply {
                    text = "当前设置：${formatSec(currentSec)}"
                    textSize = 16f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, Typeface.BOLD)
                }
                container.addView(
                    statusView,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = a.dpPx(12f)
                    },
                )

                fun applySec(nextSec: Int) {
                    currentSec = nextSec.coerceIn(0, 600)
                    a.setVideoSkipSeconds(site, video, intro, currentSec)
                    statusView.text = "当前设置：${formatSec(currentSec)}"
                    onChanged?.run()
                }

                val captureBtn = TvNativeDialogKit.createRowButton(
                    a = a,
                    label = if (capturedSec > 0) "设为当前播放位置（${formatSec(capturedSec)}）" else "按当前播放位置记录",
                    selected = capturedSec > 0 && capturedSec == currentSec,
                ) {
                    if (capturedSec > 0) {
                        applySec(capturedSec)
                    } else {
                        a.toast("当前位置暂不可用")
                    }
                }
                container.addView(
                    captureBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = a.dpPx(10f)
                    },
                )

                val stepRow = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                val steps = intArrayOf(-30, -5, 5, 30)
                val stepLabels = arrayOf("-30秒", "-5秒", "+5秒", "+30秒")
                for (i in steps.indices) {
                    val delta = steps[i]
                    val sb = TvNativeDialogKit.createPillButton(a, stepLabels[i], textSizeSp = 13.5f) {
                        applySec(currentSec + delta)
                    }
                    stepRow.addView(
                        sb,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (i > 0) leftMargin = a.dpPx(8f)
                        },
                    )
                }
                container.addView(
                    stepRow,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = a.dpPx(10f)
                    },
                )

                val presetRow = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                val presets = intArrayOf(60, 90, 120, 150)
                for (i in presets.indices) {
                    val sec = presets[i]
                    val pb = TvNativeDialogKit.createPillButton(a, "${sec}秒", selected = currentSec == sec, textSizeSp = 13.5f) {
                        applySec(sec)
                    }
                    presetRow.addView(
                        pb,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (i > 0) leftMargin = a.dpPx(8f)
                        },
                    )
                }
                container.addView(
                    presetRow,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = a.dpPx(10f)
                    },
                )

                val clearBtn = TvNativeDialogKit.createRowButton(a, "清除跳过设置（设为 0 秒）", selected = currentSec == 0) {
                    applySec(0)
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                }
                container.addView(
                    clearBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )

                captureBtn
            },
        )
    }
}
