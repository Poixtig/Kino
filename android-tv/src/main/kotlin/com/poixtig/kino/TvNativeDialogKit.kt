// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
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
import com.poixtig.kino.core.KinoAppHost
import kotlin.math.max
import kotlin.math.min

/**
 * Unified 100% Native Android View TV Dialog Kit (Obsidian Glass + Zero-Allocation StateListDrawable).
 *
 * Uses native Android hardware FocusFinder, zero focus scale-up clipping, zero Compose-in-Dialog
 * WindowRecomposer overhead, and pre-applied window bounds with zero resize jump.
 */
internal object TvNativeDialogKit {

    const val PANEL_BG: Int = 0xF20D1118.toInt()
    const val PANEL_STROKE: Int = 0x30FFFFFF
    const val SCRIM_COLOR: Int = 0x5A000000
    const val ROW_BG_REST: Int = 0x18FFFFFF
    const val ROW_BG_SELECTED: Int = 0x28FFFFFF
    const val ROW_STROKE_REST: Int = 0x26FFFFFF
    const val FOCUS_BG: Int = 0xFFFFFFFF.toInt()
    const val FOCUS_TEXT: Int = 0xFF0A0B0F.toInt()
    const val REST_TEXT: Int = 0xFFF2F5FA.toInt()
    const val MUTED_TEXT: Int = 0x99CBD5E1.toInt()

    fun createPanelDrawable(a: KinoAppHost, radiusDp: Float = 20f): GradientDrawable =
        GradientDrawable().apply {
            setColor(PANEL_BG)
            cornerRadius = a.dpPx(radiusDp).toFloat()
            setStroke(max(1, a.dpPx(1.2f)), PANEL_STROKE)
        }

    fun createFocusDrawable(
        a: KinoAppHost,
        radiusDp: Float,
        selected: Boolean = false,
        primary: Boolean = false,
    ): StateListDrawable {
        val r = a.dpPx(radiusDp).toFloat()
        val focused = GradientDrawable().apply {
            cornerRadius = r
            setColor(FOCUS_BG)
            setStroke(max(2, a.dpPx(2f)), FOCUS_BG)
        }
        val rest = GradientDrawable().apply {
            cornerRadius = r
            setColor(
                when {
                    selected -> ROW_BG_SELECTED
                    primary -> 0x2CFFFFFF
                    else -> ROW_BG_REST
                },
            )
            setStroke(max(1, a.dpPx(1f)), if (primary) 0x48FFFFFF else ROW_STROKE_REST)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), rest)
        }
    }

    fun createFocusTextColors(): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf(android.R.attr.state_pressed),
            intArrayOf(),
        ),
        intArrayOf(FOCUS_TEXT, FOCUS_TEXT, REST_TEXT),
    )

    fun createRowButton(
        a: KinoAppHost,
        label: String,
        selected: Boolean = false,
        onClick: () -> Unit,
    ): Button {
        val ctx = a.asActivity()
        val clean = label.trimStart('●', '•', '✓', ' ')
        return Button(ctx).apply {
            text = if (selected) "●  $clean" else clean
            isAllCaps = false
            textSize = 15f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = true
            isFocusableInTouchMode = false
            stateListAnimator = null
            elevation = 0f
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            setPadding(a.dpPx(16f), a.dpPx(11f), a.dpPx(16f), a.dpPx(11f))
            background = createFocusDrawable(a, radiusDp = 14f, selected = selected)
            setTextColor(createFocusTextColors())
            setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
            setOnFocusChangeListener { _, hasFocus ->
                setTypeface(null, if (hasFocus || selected) Typeface.BOLD else Typeface.NORMAL)
            }
            setOnClickListener {
                TvFocusSound.onConfirmKey(a)
                onClick()
            }
        }
    }

    fun createPillButton(
        a: KinoAppHost,
        label: String,
        selected: Boolean = false,
        primary: Boolean = false,
        textSizeSp: Float = 14f,
        onClick: () -> Unit,
    ): Button {
        val ctx = a.asActivity()
        return Button(ctx).apply {
            text = label
            isAllCaps = false
            textSize = textSizeSp
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = true
            isFocusableInTouchMode = false
            stateListAnimator = null
            elevation = 0f
            minWidth = 0
            minimumWidth = 0
            minHeight = a.dpPx(40f)
            minimumHeight = a.dpPx(40f)
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            setPadding(a.dpPx(16f), a.dpPx(8f), a.dpPx(16f), a.dpPx(8f))
            background = createFocusDrawable(a, radiusDp = 99f, selected = selected, primary = primary)
            setTextColor(createFocusTextColors())
            setTypeface(null, if (selected || primary) Typeface.BOLD else Typeface.NORMAL)
            setOnFocusChangeListener { _, hasFocus ->
                setTypeface(null, if (hasFocus || selected || primary) Typeface.BOLD else Typeface.NORMAL)
            }
            setOnClickListener {
                TvFocusSound.onConfirmKey(a)
                onClick()
            }
        }
    }

    fun createHeader(
        a: KinoAppHost,
        title: String,
        rightHint: String = "返回关闭",
    ): LinearLayout {
        val ctx = a.asActivity()
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                TextView(ctx).apply {
                    text = title
                    textSize = 19f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, Typeface.BOLD)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (rightHint.isNotBlank()) {
                addView(
                    TextView(ctx).apply {
                        text = rightHint
                        textSize = 12f
                        setTextColor(MUTED_TEXT)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
        }
    }

    fun showRightDrawer(
        a: KinoAppHost,
        diagName: String,
        title: String,
        subtitle: String = "",
        widthDp: Float = 430f,
        maxScrollFraction: Float = 0.56f,
        contentBuilder: (dlg: TvRemoteDialog, container: LinearLayout) -> View?,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx).apply {
            this.diagName = diagName
            this.onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val panelW = min(a.dpPx(widthDp), max(a.dpPx(320f), (a.hostWindowWidth() * 0.42f).toInt()))
        val scrollMaxH = max(a.dpPx(200f), (a.hostWindowHeight() * maxScrollFraction).toInt())

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0x4D000000)
            setOnClickListener { if (dlg.isShowing) dlg.dismiss() }
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = createPanelDrawable(a, 20f)
            setPadding(a.dpPx(20f), a.dpPx(18f), a.dpPx(20f), a.dpPx(16f))
        }
        panel.addView(
            createHeader(a, title),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(if (subtitle.isNotBlank()) 6f else 12f)
            },
        )
        if (subtitle.isNotBlank()) {
            panel.addView(
                TextView(ctx).apply {
                    text = subtitle
                    textSize = 12.5f
                    setTextColor(MUTED_TEXT)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = a.dpPx(10f)
                },
            )
        }

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
        }
        val listCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(2f), a.dpPx(4f), a.dpPx(2f), a.dpPx(6f))
        }
        val preferredFocus = contentBuilder(dlg, listCol)
        scroll.addView(listCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        listCol.measure(
            View.MeasureSpec.makeMeasureSpec(panelW - a.dpPx(40f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val desiredScrollH = min(listCol.measuredHeight + a.dpPx(6f), scrollMaxH)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredScrollH))

        root.addView(
            panel,
            FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                rightMargin = a.dpPx(36f)
                topMargin = a.dpPx(24f)
                bottomMargin = a.dpPx(96f)
            },
        )
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, diagName)
        dlg.onWindowFocusGained = {
            preferredFocus?.let { target ->
                if (!target.hasFocus() && dlg.currentFocus == null) target.requestFocus()
            }
        }
        dlg.setOnShowListener {
            preferredFocus?.let { target ->
                target.post {
                    target.requestFocus()
                    scroll.requestChildFocus(target, target)
                }
            }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.invoke()
        }
        dlg.window?.let { w ->
            w.setWindowAnimations(0)
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(0x00000000))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = 5894
            }
        }
        dlg.show()
        return dlg
    }

    fun showCenteredModal(
        a: KinoAppHost,
        diagName: String,
        title: String,
        subtitle: String = "",
        widthDp: Float = 640f,
        maxScrollFraction: Float = 0.58f,
        bodyBuilder: (dlg: TvRemoteDialog, body: LinearLayout, footer: LinearLayout) -> View?,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx).apply {
            this.diagName = diagName
            this.onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val panelW = min(a.dpPx(widthDp), max(a.dpPx(360f), (a.hostWindowWidth() * 0.84f).toInt()))
        val scrollMaxH = max(a.dpPx(180f), (a.hostWindowHeight() * maxScrollFraction).toInt())

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(SCRIM_COLOR)
            setOnClickListener { if (dlg.isShowing) dlg.dismiss() }
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = createPanelDrawable(a, 20f)
            setPadding(a.dpPx(24f), a.dpPx(20f), a.dpPx(24f), a.dpPx(20f))
        }
        panel.addView(
            createHeader(a, title),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(if (subtitle.isNotBlank()) 6f else 14f)
            },
        )
        if (subtitle.isNotBlank()) {
            panel.addView(
                TextView(ctx).apply {
                    text = subtitle
                    textSize = 13f
                    setTextColor(MUTED_TEXT)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = a.dpPx(12f)
                },
            )
        }

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
        }
        val bodyCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(2f), a.dpPx(2f), a.dpPx(2f), a.dpPx(6f))
        }
        val footerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        val preferredFocus = bodyBuilder(dlg, bodyCol, footerRow)
        scroll.addView(bodyCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        bodyCol.measure(
            View.MeasureSpec.makeMeasureSpec(panelW - a.dpPx(48f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val desiredScrollH = min(bodyCol.measuredHeight + a.dpPx(6f), scrollMaxH)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredScrollH))

        if (footerRow.childCount > 0) {
            panel.addView(
                footerRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = a.dpPx(14f)
                },
            )
        }

        root.addView(
            panel,
            FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
            },
        )
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, diagName)
        dlg.onWindowFocusGained = {
            preferredFocus?.let { target ->
                if (!target.hasFocus() && dlg.currentFocus == null) target.requestFocus()
            }
        }
        dlg.setOnShowListener {
            preferredFocus?.let { target ->
                target.post { target.requestFocus() }
            }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.invoke()
        }
        dlg.window?.let { w ->
            w.setWindowAnimations(0)
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(0x00000000))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = 5894
            }
        }
        dlg.show()
        return dlg
    }
}
