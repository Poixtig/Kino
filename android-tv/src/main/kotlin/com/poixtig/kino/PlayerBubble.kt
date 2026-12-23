// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Layout
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Custom anchored controls; no platform alert/list chrome. */
internal object PlayerBubble {
    private val RX_CHECKMARK_PREFIX: Pattern = Pattern.compile("^✓\\s*")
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

    @JvmStatic
    @JvmOverloads
    fun show(
        a: MainActivity,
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
            val checked = (i == selected) || raw.startsWith("✓")
            rows.add(Row.item(i, raw, checked))
        }
        return showStructured(
            a, anchor, title, "", rows, selected, action, closed, message, false, onCancelBack
        )
    }

    @JvmStatic
    fun showStructured(
        a: MainActivity,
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
        val modernTv = a.isTvDevice()
        if (modernTv) {
            return com.poixtig.kino.compose.KinoComposePlayerBubble.showStructured(
                a = a,
                title = title,
                statusBanner = statusBanner,
                rows = safeRows,
                initialFocusActionIndex = initialFocusActionIndex,
                action = action,
                closed = closed,
                message = message,
                onCancelBack = onCancelBack,
            )
        }
        val reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        var anchorTag = (anchor?.tag as? String) ?: ""
        if (modernTv && title != null) {
            when {
                title.startsWith("字幕") || title.contains("字幕") -> anchorTag = "subtitles"
                title.startsWith("音轨") -> anchorTag = "audio-tracks"
                title.startsWith("弹幕") -> anchorTag = "danmaku"
                title.startsWith("线路") || title.contains("换源") -> anchorTag = "lines"
                title.startsWith("倍速") || title.contains("倍速") -> anchorTag = "speed"
                title.startsWith("选集") || title.contains("剧集") -> anchorTag = "episodes"
                title.contains("片头") -> anchorTag = "skip-intro-tool"
                title.contains("片尾") -> anchorTag = "skip-outro-tool"
            }
        }
        val iconContext = anchorTag
        val safeBanner = statusBanner?.trim() ?: ""
        val safeMessage = message ?: ""
        var actionRowCount = 0
        var headerCount = 0
        var hasLongLabel = safeBanner.isNotEmpty()
        for (r in safeRows) {
            if (r.header) {
                headerCount++
            } else {
                actionRowCount++
                if (r.label.length > 14) hasLongLabel = true
            }
        }

        val dialog: Dialog = TvRemoteDialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val shell = a.vertical()
        shell.tag = "player-bubble"
        shell.clipChildren = false
        shell.clipToPadding = false
        val u = if (modernTv) PlayerChrome.modernUnit(a) else 1f
        val panel = a.vertical()
        if (modernTv) {
            val pPad = PlayerChrome.vp(a, 8f)
            panel.setPadding(pPad, pPad, pPad, pPad)
        } else {
            panel.setPadding(a.dp(16f), a.dp(16f), a.dp(16f), a.dp(12f))
        }
        val glass = GradientDrawable().apply {
            setColor(
                if (modernTv) {
                    if (reducedTrans) 0xff141418.toInt() else 0xf4141418.toInt()
                } else {
                    0xfa29292e.toInt()
                }
            )
            cornerRadius = if (modernTv) u * 18f else a.dp(26f).toFloat()
            setStroke(
                if (modernTv) max(1, (u * 0.75f).roundToInt()) else a.dp(1f),
                if (modernTv) 0x28ffffff else 0x38ffffff
            )
        }
        panel.background = if (modernTv) {
            TvGlassTier.createLiquidPanel(a, u * 18f, TvGlassTier.currentTier(a))
        } else {
            glass
        }
        // Avoid expensive GPU ambient/spot shadow pass on Android 9 TV Dialog panels.
        if (!modernTv) {
            UiCompat.setElevation(panel, a.dp(8f).toFloat())
        }
        panel.clipChildren = false
        panel.clipToPadding = false

        val showHeading = forceShowHeading
            || !modernTv
            || actionRowCount <= 1
            || safeMessage.isNotEmpty()
            || safeBanner.isNotEmpty()
            || headerCount > 0
        val showHint = a.isTvDevice() && (!modernTv || hasLongLabel)
        if (showHeading && !title.isNullOrEmpty()) {
            val heading = a.text(title, if (modernTv) 14f else 18f, MainActivity.WHITE)
            heading.tag = "player-bubble-title"
            if (modernTv) {
                heading.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 13.5f)
                heading.setPadding(
                    PlayerChrome.vp(a, 10f),
                    PlayerChrome.vp(a, 3f),
                    PlayerChrome.vp(a, 10f),
                    PlayerChrome.vp(a, if (safeBanner.isEmpty()) 7f else 4f)
                )
            } else {
                heading.setPadding(
                    a.dp(10f),
                    0,
                    a.dp(10f),
                    a.dp(if (safeBanner.isEmpty()) 10f else 6f)
                )
            }
            heading.setTypeface(null, Typeface.BOLD)
            panel.addView(heading)
        }

        if (safeBanner.isNotEmpty()) {
            val bannerView = a.text(safeBanner, if (modernTv) 12f else 13f, 0xffeaeaf0.toInt())
            bannerView.tag = "player-bubble-status"
            bannerView.isFocusable = false
            bannerView.isClickable = false
            bannerView.maxLines = 2
            bannerView.ellipsize = TextUtils.TruncateAt.END
            if (modernTv) {
                bannerView.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.4f)
                bannerView.setPadding(
                    PlayerChrome.vp(a, 10f),
                    PlayerChrome.vp(a, 6f),
                    PlayerChrome.vp(a, 10f),
                    PlayerChrome.vp(a, 6f)
                )
            } else {
                bannerView.setPadding(a.dp(10f), a.dp(6f), a.dp(10f), a.dp(6f))
            }
            val bannerBg = GradientDrawable().apply {
                setColor(0x1effffff)
                cornerRadius = if (modernTv) u * 10f else a.dp(12f).toFloat()
            }
            bannerView.background = bannerBg
            val bLp = LinearLayout.LayoutParams(-1, -2)
            val bm = if (modernTv) PlayerChrome.vp(a, 4f) else a.dp(6f)
            bLp.setMargins(bm, 0, bm, if (modernTv) PlayerChrome.vp(a, 6f) else a.dp(8f))
            panel.addView(bannerView, bLp)
        }

        val scroll: ScrollView = TvScrollView(a)
        scroll.isVerticalScrollBarEnabled = false
        scroll.clipChildren = false
        scroll.clipToPadding = false
        val items = a.vertical()
        items.clipChildren = false
        items.clipToPadding = false
        items.setPadding(
            if (modernTv) PlayerChrome.vp(a, 2f) else a.dp(6f),
            if (modernTv) PlayerChrome.vp(a, 1f) else a.dp(4f),
            if (modernTv) PlayerChrome.vp(a, 2f) else a.dp(6f),
            if (modernTv) PlayerChrome.vp(a, 1f) else a.dp(4f)
        )
        scroll.addView(items)

        val origin = IntArray(2)
        if (anchor != null) {
            anchor.getLocationInWindow(origin)
        } else {
            origin[0] = a.root!!.width / 2
            origin[1] = a.root!!.height - a.dp(90f)
        }
        var anchorTop = origin[1]
        if (modernTv && a.playerChrome != null && a.playerChrome!!.dock != null) {
            val dockLoc = IntArray(2)
            a.playerChrome!!.dock.getLocationInWindow(dockLoc)
            if (dockLoc[1] > PlayerChrome.vp(a, 120f)) {
                anchorTop = min(origin[1], dockLoc[1])
            }
        }
        val maxHeight = if (modernTv) {
            val overhead = PlayerChrome.vp(a, 16f) +
                (if (showHeading) PlayerChrome.vp(a, 30f) else 0) +
                (if (safeBanner.isNotEmpty()) PlayerChrome.vp(a, 44f) else 0) +
                (if (showHint) PlayerChrome.vp(a, 24f) else 0)
            val byAnchor = anchorTop - PlayerChrome.vp(a, 22f) - overhead
            val byScreen = (a.root!!.height * 0.66f).toInt() - overhead
            max(
                PlayerChrome.vp(a, 76f),
                min(PlayerChrome.vp(a, 344f), min(byScreen, byAnchor))
            )
        } else if (a.isTvDevice()) {
            min(a.dp(256f), max(a.dp(100f), origin[1] - a.dp(140f)))
        } else {
            min(a.dp(260f), max(a.dp(120f), origin[1] - a.dp(88f)))
        }
        val viewport = object : FrameLayout(a) {
            override fun dispatchDraw(canvas: Canvas) {
                val save = canvas.save()
                canvas.clipRect(0, 0, width, height)
                super.dispatchDraw(canvas)
                canvas.restoreToCount(save)
            }
        }
        viewport.tag = "scroll-viewport-clip"
        viewport.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        val rowStride = if (modernTv) PlayerChrome.vp(a, 36f) else a.dp(44f)
        val headerStride = if (modernTv) PlayerChrome.vp(a, 24f) else a.dp(30f)
        val desiredListHeight = actionRowCount * rowStride +
            headerCount * headerStride +
            (if (safeMessage.isEmpty()) 0 else 6 * rowStride) +
            if (modernTv) PlayerChrome.vp(a, 6f) else a.dp(6f)
        panel.addView(
            viewport,
            LinearLayout.LayoutParams(-1, min(desiredListHeight, maxHeight))
        )
        if (safeMessage.isNotEmpty()) {
            val description = a.text(safeMessage, 13f, 0xffdddddf.toInt())
            if (modernTv) {
                description.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.5f)
            }
            description.setPadding(a.dp(10f), a.dp(4f), a.dp(10f), a.dp(14f))
            description.setLineSpacing(a.dp(4f).toFloat(), 1f)
            description.isFocusable = true
            items.addView(description)
        }
        val defaultHint = "上下选择 · 返回关闭"
        val hint = a.text(defaultHint, 11f, MainActivity.MUTED)
        hint.setSingleLine(false)
        hint.maxLines = 2
        hint.ellipsize = TextUtils.TruncateAt.END
        val useModernRows = modernTv && actionRowCount > 1
        val rowH = if (modernTv) PlayerChrome.vp(a, 34f) else a.dp(40f)
        val modernCornerDp = max(
            12,
            ((rowH * 0.5f) / a.resources.displayMetrics.density).roundToInt()
        )
        var pickedOption = false
        var firstFocusableView: View? = null
        var targetInitialFocusView: View? = null
        for (i in safeRows.indices) {
            val r = safeRows[i]
            if (r.header) {
                val sectionHead = a.text(r.label, if (modernTv) 11f else 12f, 0x99a5a5ae.toInt())
                sectionHead.tag = "player-section-header:${r.label}"
                sectionHead.isFocusable = false
                sectionHead.isClickable = false
                sectionHead.setSingleLine(true)
                sectionHead.ellipsize = TextUtils.TruncateAt.END
                sectionHead.setTypeface(null, Typeface.BOLD)
                if (modernTv) {
                    sectionHead.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 10.4f)
                    sectionHead.setPadding(
                        PlayerChrome.vp(a, 10f),
                        PlayerChrome.vp(a, if (i == 0) 3f else 7f),
                        PlayerChrome.vp(a, 10f),
                        PlayerChrome.vp(a, 3f)
                    )
                } else {
                    sectionHead.setPadding(
                        a.dp(12f),
                        a.dp(if (i == 0) 4f else 8f),
                        a.dp(12f),
                        a.dp(4f)
                    )
                }
                items.addView(sectionHead, LinearLayout.LayoutParams(-1, -2))
                continue
            }
            val index = r.actionIndex
            val rawLabel = r.label
            val isChecked = r.checked || (useModernRows && rawLabel.startsWith("✓"))
            val displayLabel = if (useModernRows) {
                RX_CHECKMARK_PREFIX.matcher(rawLabel).replaceFirst("")
            } else {
                (if (isChecked && !rawLabel.startsWith("✓")) "✓  " else "") + rawLabel
            }
            val item: Button = a.button(displayLabel, "player-option:$index") {
                pickedOption = true
                dialog.dismiss()
                action?.accept(index)
            }
            if (modernTv) {
                item.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.0f)
            } else {
                item.textSize = 14f
            }
            item.setSingleLine()
            item.ellipsize = TextUtils.TruncateAt.END
            item.minHeight = 0
            item.minimumHeight = 0
            val rowIcon = if (useModernRows) {
                KinoPlayerBubbleIconDrawable(a, iconContext, isChecked, displayLabel)
            } else {
                null
            }
            val padL = if (modernTv) PlayerChrome.vp(a, 10f) else a.dp(12f)
            val padR = if (modernTv) PlayerChrome.vp(a, 12f) else a.dp(12f)
            if (rowIcon != null) {
                val iconSize = PlayerChrome.vp(a, 16f)
                rowIcon.setBounds(0, 0, iconSize, iconSize)
                item.setCompoundDrawables(rowIcon, null, null, null)
                item.compoundDrawablePadding = PlayerChrome.vp(a, 9f)
                item.setPadding(padL, 0, padR, 0)
                item.gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
                item.typeface = if (isChecked) TV_MEDIUM_TYPEFACE else TV_REGULAR_TYPEFACE
            } else {
                item.setPadding(padL, 0, padR, 0)
                item.gravity = Gravity.CENTER
            }
            if (Build.VERSION.SDK_INT >= 23) {
                item.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
                item.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            }
            val idleBg = if (isChecked) {
                if (modernTv) 0x18ffffff else 0x2cffffff
            } else {
                0x00ffffff
            }
            val cornerDp = if (modernTv) modernCornerDp else 16
            val itemBg = a.bg(idleBg, cornerDp.toFloat())
            item.background = itemBg
            item.setOnFocusChangeListener { _, f ->
                item.isSelected = f
                item.ellipsize = if (f) TextUtils.TruncateAt.MARQUEE else TextUtils.TruncateAt.END
                if (showHint) {
                    if (f && displayLabel.length > 14) {
                        hint.text = displayLabel
                        hint.setTextColor(0xffdddddf.toInt())
                    } else if (f) {
                        hint.text = defaultHint
                        hint.setTextColor(MainActivity.MUTED)
                    }
                }
                rowIcon?.setFocusedState(f)
                if (modernTv) {
                    itemBg.setColor(if (f) MainActivity.WHITE else idleBg)
                    item.setTextColor(if (f) 0xff14161b.toInt() else MainActivity.WHITE)
                } else {
                    FocusMotion.style(
                        a,
                        item,
                        f,
                        idleBg,
                        MainActivity.WHITE,
                        cornerDp,
                        MainActivity.WHITE,
                        MainActivity.DARK,
                        false,
                        1.015f
                    )
                }
                if (useModernRows) {
                    item.setPadding(padL, 0, padR, 0)
                }
            }
            val lp = LinearLayout.LayoutParams(-1, rowH)
            val mH = if (modernTv) PlayerChrome.vp(a, 1.5f) else a.dp(2f)
            val mV = if (modernTv) PlayerChrome.vp(a, 1f) else a.dp(2f)
            lp.setMargins(mH, mV, mH, mV)
            items.addView(item, lp)
            if (firstFocusableView == null) firstFocusableView = item
            if (index == initialFocusActionIndex) targetInitialFocusView = item
        }
        if (showHint) {
            hint.gravity = Gravity.CENTER
            hint.setPadding(a.dp(8f), a.dp(10f), a.dp(8f), 0)
            panel.addView(hint)
        }
        shell.addView(panel)
        val baseTvWidth = if (hasLongLabel || headerCount > 0) 318f else 236f
        val maxBubbleW = max(a.dp(200f), a.root!!.width - a.dp(32f))
        val width = min(if (modernTv) PlayerChrome.vp(a, baseTvWidth) else a.dp(320f), maxBubbleW)
        val anchorWidth = anchor?.width ?: 0
        val x = max(
            a.dp(16f),
            min(
                a.root!!.width - width - a.dp(16f),
                origin[0] + anchorWidth / 2 - width / 2
            )
        )
        val tip = origin[0] + anchorWidth / 2f - x
        if (!modernTv) {
            val arrow = object : View(a) {
                val p = Paint(3).apply { color = 0xfa29292e.toInt() }
                val path = Path().apply {
                    moveTo(tip - a.dp(10f), 0f)
                    lineTo(tip + a.dp(10f), 0f)
                    lineTo(tip, a.dp(9f).toFloat())
                    close()
                }

                override fun onDraw(c: Canvas) {
                    c.drawPath(path, p)
                }
            }
            shell.addView(arrow, LinearLayout.LayoutParams(-1, a.dp(9f)))
        }
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dialog, anchor, null)
        dialog.setContentView(shell)
        dialog.setOnDismissListener {
            closed?.run()
            if (!pickedOption && onCancelBack != null) {
                TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, true)
                onCancelBack.run()
                return@setOnDismissListener
            }
            val deferToSubDialog = pickedOption
                && a.playbackControls != null
                && a.playbackControls!!.dialogOpen
            TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, deferToSubDialog)
        }
        val window = dialog.window
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.setGravity(Gravity.TOP or Gravity.LEFT)
            if (a.isTvDevice()) {
                window.setWindowAnimations(0)
                TvGlassTier.frostWindow(a, window)
            }
            shell.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(a.root!!.height, View.MeasureSpec.AT_MOST)
            )
            val measuredH = max(1, shell.measuredHeight)
            window.setLayout(width, measuredH)
            val attrs = window.attributes
            attrs.x = x
            attrs.y = max(a.dp(16f), anchorTop - measuredH - a.dp(if (modernTv) 10f else 8f))
            if (a.isTvDevice()) {
                // Use window flags directly instead of setSystemUiVisibility on the Dialog decor
                // view so opening the bubble never triggers a full system-bar insets relayout on
                // the underlying player Activity window.
                attrs.flags = attrs.flags or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            } else if (!a.isPortrait()) {
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = 5894
            }
            window.attributes = attrs
        }
        val focusTarget = targetInitialFocusView ?: firstFocusableView
        dialog.show()
        if (a.isTvDevice() && focusTarget != null) {
            focusTarget.requestFocus()
        }
        return dialog
    }
}
