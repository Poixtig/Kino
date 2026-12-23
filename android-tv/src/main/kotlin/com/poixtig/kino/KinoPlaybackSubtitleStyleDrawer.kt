// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Subtitle style drawer and intro/outro skip dialog pill/action UI helpers
 * extracted from [PlaybackDialogs].
 */
internal object KinoPlaybackSubtitleStyleDrawer {

    @JvmStatic
    fun showSubtitleStyleDrawer(
        a: MainActivity,
        selectedIndex: Int,
        onSelect: PlayerBubble.IntAction,
    ) {
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposePlaybackToolModals.showSubtitleStyleDrawer(a, selectedIndex, onSelect)
            return
        }
        val drawer: Dialog = TvRemoteDialog(a)
        drawer.requestWindowFeature(Window.FEATURE_NO_TITLE)
        drawer.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            win.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        val root = FrameLayout(a)
        root.setBackgroundColor(0x7808090D)
        root.setOnClickListener { drawer.dismiss() }

        val sheet = a.vertical()
        sheet.elevation = 0f
        sheet.setPadding(a.dp(22f), a.dp(24f), a.dp(22f), a.dp(24f))
        sheet.background =
            TvGlassTier.createLiquidPanel(a, a.dp(TvDesignTokens.RADIUS_PILL_DP.toFloat()).toFloat(), TvGlassTier.currentTier(a))
        sheet.isClickable = true

        val head = a.text("字幕外观与样式 · 思源黑体", 17.5f, MainActivity.WHITE)
        head.setTypeface(null, Typeface.BOLD)
        sheet.addView(head)
        a.gap(sheet, 4)
        sheet.addView(a.text("上下移动实时预览，按确认键完成选择", 14f, MainActivity.MUTED))
        a.gap(sheet, 14)

        val scroll = ScrollView(a)
        scroll.isVerticalScrollBarEnabled = false
        val list = a.vertical()
        var initialFocus: Button? = null
        val labels = SubtitleOverlayView.STYLE_LABELS
        val colors = SubtitleOverlayView.STYLE_COLORS
        for (i in labels.indices) {
            val idx = i
            val label = (if (i == selectedIndex) "✓  " else "    ") + labels[i]
            val item =
                a.button(label, "sub-style-$i") {
                    onSelect.accept(idx)
                    drawer.dismiss()
                }
            item.gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            item.textSize = 14f
            item.minHeight = a.dp(44f)
            item.minimumHeight = a.dp(44f)
            item.setTextColor(colors[i])
            item.setOnFocusChangeListener { _, focused ->
                item.elevation = 0f
                FocusMotion.style(
                    a,
                    item,
                    focused,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    TvDesignTokens.TEXT_PRIMARY,
                    TvDesignTokens.RADIUS_CARD_DP,
                    colors[idx],
                    TvDesignTokens.TEXT_ON_FOCUS,
                    false,
                    1.025f,
                )
                if (focused) {
                    onSelect.accept(idx)
                }
            }
            val lp = LinearLayout.LayoutParams(-1, a.dp(44f))
            lp.bottomMargin = a.dp(8f)
            list.addView(item, lp)
            if (i == selectedIndex) initialFocus = item
        }
        scroll.addView(list, FrameLayout.LayoutParams(-1, -2))
        sheet.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val sheetLp =
            FrameLayout.LayoutParams(
                a.dp(360f),
                WindowManager.LayoutParams.MATCH_PARENT,
                Gravity.RIGHT or Gravity.CENTER_VERTICAL,
            )
        sheetLp.setMargins(0, a.dp(20f), a.dp(20f), a.dp(20f))
        root.addView(sheet, sheetLp)

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, drawer, null, null)
        drawer.setOnDismissListener {
            TvDialogFocusCoordinator.onDismiss(a, drawer, focusToken, false)
        }
        drawer.setContentView(root, ViewGroup.LayoutParams(a.windowWidth(), a.windowHeight()))
        drawer.show()
        drawer.window?.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
        )
        TvDialogFocusCoordinator.ensureDialogInitialFocus(drawer, initialFocus)
    }

    @JvmStatic
    fun makeSkipDialogAction(
        a: MainActivity,
        label: String,
        tag: String,
        idleBg: Int,
        idleFg: Int,
        onClick: Runnable,
    ): TextView {
        val b = a.text(label, 14f, idleFg)
        b.id = View.generateViewId()
        b.tag = tag
        b.setTypeface(null, Typeface.BOLD)
        b.gravity = Gravity.CENTER
        b.setSingleLine(true)
        b.ellipsize = TextUtils.TruncateAt.END
        b.minWidth = 0
        b.minimumWidth = 0
        b.setPadding(a.dp(6f), 0, a.dp(6f), 0)
        b.isFocusable = true
        b.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        styleSkipDialogPill(a, b, false, idleBg, idleFg)
        b.setOnFocusChangeListener { _, f -> styleSkipDialogPill(a, b, f, idleBg, idleFg) }
        b.setOnClickListener { onClick.run() }
        return b
    }

    @JvmStatic
    fun styleSkipDialogPill(
        a: MainActivity,
        b: TextView,
        focused: Boolean,
        idleBg: Int,
        idleFg: Int,
    ) {
        b.elevation = 0f
        val gd = a.bg(if (focused) TvDesignTokens.FOCUS_FILL_PEARL else idleBg, 12f)
        gd.setStroke(
            maxOf(1, a.dp(if (focused) 2f else 1f)),
            if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
        )
        b.background = gd
        b.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else idleFg)
    }
}
