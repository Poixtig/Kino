// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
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
import kotlin.math.max
import kotlin.math.min

/** Native Android View right-docked playback menu drawer with instant TV DPAD focus. */
internal object PlayerBubble {
    private val TV_MEDIUM_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val TV_REGULAR_TYPEFACE: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    fun interface IntAction {
        fun accept(index: Int)
    }

    class Row private constructor(
        label: String?,
        @JvmField val header: Boolean,
        @JvmField val checked: Boolean,
        @JvmField val actionIndex: Int
    ) {
        @JvmField
        val label: String = label ?: ""

        companion object {
            @JvmStatic
            fun header(title: String?): Row = Row(title, true, false, -1)

            @JvmStatic
            fun item(actionIndex: Int, label: String?, checked: Boolean): Row =
                Row(label, false, checked, actionIndex)
        }
    }

    private fun rowBackground(a: com.poixtig.kino.core.KinoAppHost, focused: Boolean, checked: Boolean): GradientDrawable {
        val radius = a.dpPx(14f).toFloat()
        return GradientDrawable().apply {
            cornerRadius = radius
            setColor(
                when {
                    focused -> 0xFFFFFFFF.toInt()
                    checked -> 0x28FFFFFF
                    else -> 0x18FFFFFF
                }
            )
            setStroke(
                max(1, a.dpPx(if (focused) 2f else 1f)),
                if (focused) 0xFFFFFFFF.toInt() else 0x26FFFFFF
            )
        }
    }

    private fun styleOptionButton(
        a: com.poixtig.kino.core.KinoAppHost,
        btn: Button,
        checked: Boolean,
        focused: Boolean,
    ) {
        btn.background = rowBackground(a, focused, checked)
        btn.setTextColor(if (focused) 0xFF0A0B0F.toInt() else 0xFFF2F5FA.toInt())
        btn.setTypeface(null, if (focused || checked) Typeface.BOLD else Typeface.NORMAL)
        btn.elevation = 0f
    }

    @JvmStatic
    @JvmOverloads
    fun show(
        a: com.poixtig.kino.core.KinoAppHost,
        anchor: View?,
        title: String?,
        labels: Array<String>?,
        selected: Int,
        action: IntAction?,
        closed: Runnable?,
        message: String? = "",
        onCancelBack: Runnable? = null
    ): Dialog {
        val safeLabels = labels ?: emptyArray()
        val rows = ArrayList<Row>(safeLabels.size)
        for (i in safeLabels.indices) {
            val raw = safeLabels[i]
            val checked = (i == selected) || raw.startsWith("✓") || raw.startsWith("●")
            rows.add(Row.item(i, raw, checked))
        }
        return showStructured(
            a, anchor, title, "", rows, selected, action, closed, message, false, onCancelBack
        )
    }

    @JvmStatic
    fun showStructured(
        a: com.poixtig.kino.core.KinoAppHost,
        anchor: View?,
        title: String?,
        statusBanner: String?,
        rows: List<Row>?,
        initialFocusActionIndex: Int,
        action: IntAction?,
        closed: Runnable?,
        message: String?,
        forceShowHeading: Boolean,
        onCancelBack: Runnable?
    ): Dialog {
        val safeRows = rows ?: emptyList()
        val ctx = a.asActivity()
        val resolvedTitle = title?.trim().orEmpty().ifEmpty { "播放菜单" }
        val dlg = TvRemoteDialog(ctx).apply {
            diagName = "player-bubble:$resolvedTitle"
            onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var actionInvoked = false
        var focusToken: TvDialogFocusCoordinator.Token? = null

        val panelW = min(a.dpPx(430f), max(a.dpPx(320f), (a.hostWindowWidth() * 0.40f).toInt()))
        val scrollMaxH = max(a.dpPx(200f), (a.hostWindowHeight() * 0.56f).toInt())

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0x4D000000)
            setOnClickListener {
                if (dlg.isShowing) dlg.dismiss()
            }
        }

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = GradientDrawable().apply {
                setColor(0xF20D1118.toInt())
                cornerRadius = a.dpPx(20f).toFloat()
                setStroke(max(1, a.dpPx(1.2f)), 0x30FFFFFF)
            }
            setPadding(a.dpPx(20f), a.dpPx(18f), a.dpPx(20f), a.dpPx(16f))
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(ctx).apply {
            text = resolvedTitle
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            typeface = TV_MEDIUM_TYPEFACE
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        val hintTv = TextView(ctx).apply {
            text = "返回关闭"
            textSize = 12f
            setTextColor(0x99CBD5E1.toInt())
        }
        headerRow.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(hintTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = a.dpPx(10f)
        })

        val cleanBanner = statusBanner?.trim().orEmpty()
        if (cleanBanner.isNotEmpty()) {
            val bannerTv = TextView(ctx).apply {
                text = cleanBanner
                textSize = 12.5f
                setTextColor(0xFFD8E4F8.toInt())
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                background = GradientDrawable().apply {
                    setColor(0x20FFFFFF)
                    cornerRadius = a.dpPx(10f).toFloat()
                }
                setPadding(a.dpPx(12f), a.dpPx(8f), a.dpPx(12f), a.dpPx(8f))
            }
            panel.addView(bannerTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(10f)
            })
        }

        val cleanMsg = message?.trim().orEmpty()
        if (cleanMsg.isNotEmpty()) {
            val msgTv = TextView(ctx).apply {
                text = cleanMsg
                textSize = 12.5f
                setTextColor(0xB8CBD5E1.toInt())
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
            }
            panel.addView(msgTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(10f)
            })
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

        var preferredFocusBtn: Button? = null
        var firstCheckedBtn: Button? = null
        var firstBtn: Button? = null

        for (i in safeRows.indices) {
            val row = safeRows[i]
            if (row.header) {
                val hTv = TextView(ctx).apply {
                    text = row.label
                    textSize = 12f
                    setTextColor(0x99CBD5E1.toInt())
                    typeface = TV_MEDIUM_TYPEFACE
                    setPadding(a.dpPx(4f), if (i == 0) a.dpPx(2f) else a.dpPx(10f), a.dpPx(4f), a.dpPx(4f))
                }
                listCol.addView(hTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            } else {
                val cleanLabel = row.label.trimStart('✓', '●', '•', ' ')
                val displayLabel = if (row.checked) "●  $cleanLabel" else cleanLabel
                val btn = Button(ctx).apply {
                    text = displayLabel
                    isAllCaps = false
                    textSize = 15f
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    isFocusable = true
                    isFocusableInTouchMode = false
                    stateListAnimator = null
                    UiCompat.setDefaultFocusHighlightEnabled(this, false)
                    setPadding(a.dpPx(16f), a.dpPx(12f), a.dpPx(16f), a.dpPx(12f))
                    styleOptionButton(a, this, row.checked, false)
                    setOnFocusChangeListener { _, hasFocus ->
                        styleOptionButton(a, this, row.checked, hasFocus)
                    }
                    setOnClickListener {
                        TvFocusSound.onConfirmKey(a)
                        actionInvoked = true
                        if (dlg.isShowing) dlg.dismiss()
                        action?.accept(row.actionIndex)
                    }
                }
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = a.dpPx(8f)
                }
                listCol.addView(btn, lp)
                if (firstBtn == null) firstBtn = btn
                if (row.checked && firstCheckedBtn == null) firstCheckedBtn = btn
                if (row.actionIndex == initialFocusActionIndex && preferredFocusBtn == null) {
                    preferredFocusBtn = btn
                }
            }
        }

        scroll.addView(listCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        listCol.measure(
            View.MeasureSpec.makeMeasureSpec(panelW - a.dpPx(40f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val desiredScrollH = min(listCol.measuredHeight + a.dpPx(6f), scrollMaxH)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredScrollH))

        val panelLp = FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END or Gravity.BOTTOM
            rightMargin = a.dpPx(36f)
            topMargin = a.dpPx(24f)
            bottomMargin = a.dpPx(96f)
        }
        root.addView(panel, panelLp)
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val targetFocus = preferredFocusBtn ?: firstCheckedBtn ?: firstBtn
        dlg.onWindowFocusGained = {
            targetFocus?.let { target ->
                if (!target.hasFocus() && dlg.currentFocus == null) {
                    target.requestFocus()
                }
            }
        }
        dlg.setOnShowListener {
            targetFocus?.let { target ->
                target.post {
                    target.requestFocus()
                    scroll.requestChildFocus(target, target)
                }
            }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            closed?.run()
            if (!actionInvoked) {
                onCancelBack?.run()
            }
        }

        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, anchor, "player-bubble")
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
