// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.AdapterView
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** Shared app-owned dialog chrome for lists, confirmations, text and forms. */
internal class AppDialog(b: Builder) : TvRemoteDialog(b.a) {
    private var securityDialog = false

    @JvmField val a: KinoAppHost = b.a
    @JvmField val actions: MutableMap<Int, Button> = HashMap()
    @JvmField val anchor: View? = a.asActivity().currentFocus
    @JvmField val spec: Builder = b
    @JvmField var focusToken: TvDialogFocusCoordinator.Token? = null

    private var readingWheelActive = false
    private var exitReadingWheel: Runnable? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
    }

    fun markSecurityDialog(value: Boolean): AppDialog {
        securityDialog = value
        if (value && activeNonSecurityDialogRef === this) {
            activeNonSecurityDialogRef = null
        }
        return this
    }

    fun getButton(which: Int): Button? = actions[which]

    private fun useLiquidGlassButtons(): Boolean =
        !a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

    private fun liquidButtonBg(focused: Boolean, selected: Boolean): GradientDrawable {
        if (!focused && selected) {
            return TvSurface.selectedUnfocusedPill(a.dpPx((TvTheme.RADIUS_PILL_DP).toFloat()).toFloat())
        }
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (focused) {
                intArrayOf(TvDesignTokens.FOCUS_GRADIENT_TOP, TvDesignTokens.FOCUS_GRADIENT_BOTTOM)
            } else {
                intArrayOf(0xCC161922.toInt(), TvDesignTokens.SURFACE_GLASS_LOW)
            }
        ).apply {
            cornerRadius = a.dpPx((TvTheme.RADIUS_PILL_DP).toFloat()).toFloat()
            setStroke(
                max(1, a.dpPx(if (focused) 2f else 1f)),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE
            )
        }
    }

    private fun applyLiquidButtonState(button: Button, focused: Boolean) {
        val selected = button.isSelected
        button.elevation = 0f
        button.background = liquidButtonBg(focused, selected)
        button.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
        val targetScale = if (focused) (if (a.isReducedMotion) 1.0f else 1.045f) else 1.0f
        button.animate().cancel()
        if (a.isReducedMotion || !button.isAttachedToWindow) {
            button.scaleX = targetScale
            button.scaleY = targetScale
        } else {
            button.animate().scaleX(targetScale).scaleY(targetScale).setDuration(120).start()
        }
    }

    fun style(button: Button) {
        button.elevation = 0f
        if (useLiquidGlassButtons()) {
            UiCompat.setDefaultFocusHighlightEnabled(button, false)
            applyLiquidButtonState(button, button.isFocused)
            button.setOnFocusChangeListener { _, focused -> applyLiquidButtonState(button, focused) }
            return
        }
        val restColor = if (button.isSelected) 0xFF1E222E.toInt() else TvDesignTokens.BG_ELEVATED
        button.background = TvSurface.rounded(
            restColor,
            a.dpPx((TvTheme.RADIUS_PILL_DP).toFloat()).toFloat(),
            if (button.isSelected) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE,
            max(1, a.dpPx(1f)),
        )
        button.setOnFocusChangeListener { _, focused ->
            val baseColor = if (button.isSelected) 0xFF1E222E.toInt() else TvDesignTokens.BG_ELEVATED
            FocusMotion.style(
                a,
                button,
                focused,
                baseColor,
                TvDesignTokens.TEXT_PRIMARY,
                TvTheme.RADIUS_PILL_DP,
                TvDesignTokens.FOCUS_FILL_PEARL,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.02f
            )
        }
    }

    private fun styleCompoundButton(cb: CompoundButton) {
        UiCompat.setDefaultFocusHighlightEnabled(cb, false)
        cb.isFocusable = true
        cb.isFocusableInTouchMode = false
        if (java.lang.Boolean.TRUE == cb.getTag(TAG_COMPOUND_STYLED)) {
            return
        }
        cb.setTag(TAG_COMPOUND_STYLED, java.lang.Boolean.TRUE)
        val prev = cb.onFocusChangeListener
        applyCompoundFocusBg(cb, cb.isFocused)
        cb.setOnFocusChangeListener { v, focused ->
            applyCompoundFocusBg(cb, focused)
            prev?.onFocusChange(v, focused)
        }
    }

    private fun applyCompoundFocusBg(cb: CompoundButton, focused: Boolean) {
        cb.elevation = 0f
        TvSurface.applyRounded(
            cb,
            if (focused) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
            a.dpPx(12f).toFloat(),
            if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
            max(1, a.dpPx(if (focused) 2f else 1f))
        )
    }

    private fun styleEditTextForTv(edit: EditText) {
        if (java.lang.Boolean.TRUE == edit.getTag(TAG_EDIT_STYLED)) return
        val parentView = edit.parent as? View
        val alreadyWrapped =
            parentView != null && TvQrInputHelper.TAG_WRAPPED_INPUT == parentView.tag
        edit.setTag(TAG_EDIT_STYLED, java.lang.Boolean.TRUE)
        if (!alreadyWrapped) {
            TvQrInputHelper.adaptEditTextForTv(a, edit)
        }
    }

    fun styleContentSubtree(view: View?) {
        if (view == null) return
        if (view is CompoundButton) {
            styleCompoundButton(view)
            return
        }
        if (view is EditText) {
            styleEditTextForTv(view)
            return
        }
        if (view is Button) {
            if (java.lang.Boolean.TRUE != view.getTag(TAG_BUTTON_OPT_OUT)) {
                style(view)
            }
            return
        }
        if (view is ViewGroup) {
            if (view !is ScrollView &&
                view !is HorizontalScrollView &&
                view !is AdapterView<*>
            ) {
                view.clipChildren = false
                view.clipToPadding = false
            }
            for (i in 0 until view.childCount) {
                styleContentSubtree(view.getChildAt(i))
            }
        }
    }

    class DialogWindowBounds(
        @JvmField val width: Int,
        @JvmField val maxHeight: Int,
        @JvmField val innerWidth: Int,
        @JvmField val padH: Int,
        @JvmField val outerMarginY: Int
    )

    @Suppress("DEPRECATION")
    override fun show() {
        if (a.isTvMode() && spec.view == null) {
            setOnCancelListener(spec.cancel)
            if (!NetdiskQrBubble.isBubblePopupShowing()) {
                AccountPanel.setTvOverlaySuspended(a, true)
            }
            focusToken = TvDialogFocusCoordinator.captureAndRegister(a, this, null, null)
            com.poixtig.kino.compose.KinoComposeSystemToolModals.attachStandardAppDialog(this)
            super.show()
            a.setActiveAppDialog(this)
            if (!securityDialog) activeNonSecurityDialogRef = this
            window?.let { w ->
                w.setBackgroundDrawableResource(android.R.color.transparent)
                w.setLayout(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                )
                w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                w.decorView.systemUiVisibility = 5894
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
            return
        }
        val panel = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        panel.tag = "app-dialog"
        panel.minimumWidth = 0
        var padH = a.dpPx(if (a.isTvMode()) 22f else 20f)
        val padTop = a.dpPx(20f)
        val padBottom = a.dpPx(16f)
        panel.setPadding(padH, padTop, padH, padBottom)
        val glassTier = TvGlassTier.currentTier(a)
        panel.background = TvGlassTier.createLiquidPanel(a, a.dpPx(TvTheme.RADIUS_MODAL_DP.toFloat()).toFloat(), glassTier)

        var titleView: TextView? = null
        if (spec.title != null) {
            titleView = dialogText(a, 
                spec.title,
                if (a.isTvMode()) TvTheme.TEXT_TITLE_SP.toFloat() else 20f,
                TvTheme.TEXT
            ).apply {
                setTypeface(null, Typeface.BOLD)
                setPadding(a.dpPx(6f), 0, a.dpPx(6f), 0)
            }
            panel.addView(titleView)
            dialogGap(a, panel, 12)
        }

        val content = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }.apply {
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(6f), a.dpPx(4f), a.dpPx(6f), a.dpPx(4f))
        }
        var messageView: TextView? = null
        if (spec.message != null) {
            messageView = dialogText(a, spec.message, 15f, TvTheme.TEXT_SECONDARY).apply {
                setLineSpacing(a.dpPx(4f).toFloat(), 1f)
                isFocusable = false
            }
            content.addView(messageView)
            dialogGap(a, content, 10)
        }
        spec.view?.let { customView ->
            val vlp = customView.layoutParams
            if (vlp != null && vlp.width > 0) {
                vlp.width = ViewGroup.LayoutParams.MATCH_PARENT
                customView.layoutParams = vlp
            }
            content.addView(customView)
        }

        var selected: View? = null
        val labels = spec.labels
        if (labels != null) {
            for (i in labels.indices) {
                val index = i
                val checked = i == spec.selected
                val item = a.makeHostButton(
                    (if (checked) "✓  " else "") + labels[i].orEmpty(),
                    "dialog-option:$i"
                ) {
                    dismiss()
                    spec.pick?.onClick(this, index)
                }
                item.isSelected = checked
                if (checked) item.setTypeface(null, Typeface.BOLD)
                item.textSize = 15f
                item.isSingleLine = !spec.wrapChoices
                item.ellipsize = if (spec.wrapChoices) null else TextUtils.TruncateAt.END
                if (spec.wrapChoices) item.maxLines = Int.MAX_VALUE
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    if (spec.wrapChoices) ViewGroup.LayoutParams.WRAP_CONTENT else a.dpPx(50f)
                )
                lp.bottomMargin = a.dpPx(8f)
                content.addView(item, lp)
                if (checked || selected == null) selected = item
            }
        }

        val visibleRect = Rect()
        a.asActivity().window?.decorView?.getWindowVisibleDisplayFrame(visibleRect)
        val visibleW =
            if (visibleRect.width() > 0) min(a.hostWindowWidth(), visibleRect.width()) else a.hostWindowWidth()
        val visibleH =
            if (visibleRect.height() > 0) min(a.hostWindowHeight(), visibleRect.height()) else a.hostWindowHeight()
        val marginH =
            if (a.isTvMode()) a.dpPx(min(72, max(24, visibleW / 14)).toFloat()) else a.dpPx(32f)
        val defaultOuterMarginY = a.dpPx(if (a.isTvMode()) 72f else 80f)
        val maxWidthPx =
            if (spec.maxWidthDp > 0) a.dpPx((spec.maxWidthDp).toFloat())
            else a.dpPx((if (spec.wide) 840 else if (spec.view == null) 520 else 660).toFloat())
        val bounds = computeDialogWindowBounds(
            visibleW,
            visibleH,
            maxWidthPx,
            marginH,
            defaultOuterMarginY,
            padH
        )
        val width = bounds.width
        val innerWidth = bounds.innerWidth
        if (bounds.padH != padH) {
            padH = bounds.padH
            panel.setPadding(padH, padTop, padH, padBottom)
        }

        val orderedActions = ArrayList<Button>()
        var maxActionNeedPx = 0
        for (code in intArrayOf(-3, -2, -1)) {
            if (spec.buttons.containsKey(code)) {
                val lblText = spec.buttons[code]
                val button = a.makeHostButton(lblText, "dialog-action:$code") {
                    dismiss()
                    spec.callbacks[code]?.onClick(this, code)
                }
                if (button.id == View.NO_ID) button.id = View.generateViewId()
                button.minWidth = 0
                button.minimumWidth = 0
                button.textSize = if (spec.buttons.size >= 3) 13.5f else 14f
                button.setPadding(a.dpPx(12f), a.dpPx(6f), a.dpPx(12f), a.dpPx(6f))
                val measuredNeed =
                    button.paint.measureText(lblText ?: "").roundToInt() + a.dpPx(28f)
                if (measuredNeed > maxActionNeedPx) maxActionNeedPx = measuredNeed
                actions[code] = button
                orderedActions.add(button)
            }
        }
        val footerInnerWidth = max(1, innerWidth - a.dpPx(12f))
        val footerCols =
            if (orderedActions.isEmpty()) 1
            else computeFooterColumns(footerInnerWidth, maxActionNeedPx, a.dpPx(8f), orderedActions.size)
        val footer = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }.apply {
            setPadding(a.dpPx(6f), 0, a.dpPx(6f), 0)
            clipChildren = false
            clipToPadding = false
        }
        val wrapFooterLabels = footerCols == 1 && maxActionNeedPx > footerInnerWidth
        if (orderedActions.isNotEmpty()) {
            var fRow: LinearLayout? = null
            val compactRightAligned =
                footerCols >= orderedActions.size &&
                    orderedActions.size <= 2 &&
                    a.isTvMode() &&
                    maxActionNeedPx * orderedActions.size + a.dpPx(16f) <= footerInnerWidth
            for (i in orderedActions.indices) {
                val button = orderedActions[i]
                button.isSingleLine = !wrapFooterLabels
                button.maxLines = if (wrapFooterLabels) 2 else 1
                button.ellipsize = if (wrapFooterLabels) TextUtils.TruncateAt.END else null
                val col = i % footerCols
                val lastInRow = col == footerCols - 1 || i == orderedActions.size - 1
                if (col == 0) {
                    fRow = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }.apply {
                        gravity =
                            if (footerCols >= orderedActions.size && orderedActions.size <= 2) {
                                Gravity.RIGHT or Gravity.CENTER_VERTICAL
                            } else {
                                Gravity.CENTER_VERTICAL
                            }
                        clipChildren = false
                        clipToPadding = false
                    }
                    footer.addView(
                        fRow,
                        LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    )
                }
                if (compactRightAligned) {
                    val minBtnW = if (orderedActions.size == 1) a.dpPx(120f) else a.dpPx(92f)
                    val lp = LinearLayout.LayoutParams(
                        max(minBtnW, maxActionNeedPx),
                        if (wrapFooterLabels) ViewGroup.LayoutParams.WRAP_CONTENT else a.dpPx(42f)
                    )
                    lp.setMargins(if (col == 0) 0 else a.dpPx(8f), a.dpPx(4f), 0, a.dpPx(4f))
                    fRow?.addView(button, lp)
                } else {
                    val lp = LinearLayout.LayoutParams(
                        0,
                        if (wrapFooterLabels) ViewGroup.LayoutParams.WRAP_CONTENT else a.dpPx(42f),
                        1f
                    )
                    lp.setMargins(
                        if (col == 0) 0 else a.dpPx(4f),
                        a.dpPx(4f),
                        if (lastInRow) 0 else a.dpPx(4f),
                        a.dpPx(4f)
                    )
                    fRow?.addView(button, lp)
                }
            }
        }

        var chromeHeight = padTop + padBottom
        if (titleView != null) {
            titleView.measure(
                View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            chromeHeight += titleView.measuredHeight + a.dpPx(12f)
        }
        if (footer.childCount > 0) {
            footer.measure(
                View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            chromeHeight += footer.measuredHeight + a.dpPx(14f)
        }
        val outerMarginY = bounds.outerMarginY
        val dialogMaxH = bounds.maxHeight
        val maxHeight = computeMaxContentHeight(
            visibleH,
            chromeHeight,
            outerMarginY,
            min(a.dpPx(96f), dialogMaxH / 2)
        )
        val needOuterScroll =
            !spec.disableContentScroll &&
                maxHeight < min(a.dpPx(80f), max(1, dialogMaxH / 2))
        val bodyCapH =
            if (needOuterScroll) max(1, min(dialogMaxH, max(a.dpPx(48f), dialogMaxH / 2)))
            else maxHeight

        styleContentSubtree(content)

        content.measure(
            View.MeasureSpec.makeMeasureSpec(innerWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val contentScrollable = content.measuredHeight > bodyCapH
        val useWheelReader =
            !spec.disableContentScroll &&
                contentScrollable &&
                spec.labels == null &&
                (spec.view == null || spec.readingContent)
        if (messageView != null && !useWheelReader && (contentScrollable || orderedActions.isEmpty())) {
            messageView.isFocusable = true
            messageView.isFocusableInTouchMode = a.isTvMode()
        }
        if (spec.disableContentScroll) {
            panel.clipChildren = false
            panel.clipToPadding = false
            val safeBodyCapH = max(a.dpPx(96f), bodyCapH - a.dpPx(16f))
            panel.addView(
                content,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    min(safeBodyCapH, max(a.dpPx(24f), content.measuredHeight))
                )
            )
            content.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
                val measured = max(a.dpPx(24f), b - t)
                val desired = min(safeBodyCapH, measured)
                val clp = content.layoutParams
                if (clp != null && clp.height != desired) {
                    clp.height = desired
                    content.layoutParams = clp
                }
            }
        } else {
            val scroller = TvScrollView(a).apply {
                isVerticalScrollBarEnabled = useWheelReader
                addView(
                    content,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            val clip = object : FrameLayout(a.asActivity()) {
                override fun dispatchDraw(c: Canvas) {
                    val save = c.save()
                    c.clipRect(0, 0, width, height)
                    super.dispatchDraw(c)
                    c.restoreToCount(save)
                }
            }.apply {
                tag = "scroll-viewport-clip"
                clipChildren = true
                clipToPadding = true
                addView(
                    scroller,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
            if (useWheelReader) {
                messageView?.apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                }
                val wheelHint =
                    dialogText(a, "按 OK 进入滚轮浏览  ·  按 ↓ 跳至底部操作", 11.5f, 0x99d4d4dc.toInt()).apply {
                        gravity = Gravity.CENTER
                        setPadding(a.dpPx(8f), a.dpPx(4f), a.dpPx(8f), a.dpPx(2f))
                    }
                val syncWheelStyle = Runnable {
                    val focused = clip.isFocused
                    val strokeColor =
                        if (readingWheelActive) 0xfff5f5f7.toInt()
                        else if (focused) 0xd8ffffff.toInt()
                        else 0x26ffffff
                    val fillColor =
                        if (readingWheelActive) 0x22ffffff
                        else if (focused) 0x16ffffff
                        else 0x0a000000
                    clip.background = TvSurface.rounded(
                        fillColor,
                        a.dpPx(12f).toFloat(),
                        strokeColor,
                        max(1, a.dpPx(if (readingWheelActive || focused) 1.5f else 1f))
                    )
                    when {
                        readingWheelActive -> {
                            wheelHint.text = "↑↓ 滚轮浏览中  ·  按返回键退出回到框选"
                            wheelHint.setTextColor(0xffe6e8ec.toInt())
                        }
                        focused -> {
                            wheelHint.text = "按 OK 进入滚轮浏览  ·  按 ↓ 跳至底部操作"
                            wheelHint.setTextColor(0xffefeff2.toInt())
                        }
                        else -> {
                            wheelHint.text = "按 OK 进入滚轮浏览  ·  按 ↑ 回到浏览框"
                            wheelHint.setTextColor(0x88a5a5ae.toInt())
                        }
                    }
                }
                exitReadingWheel = Runnable {
                    if (!readingWheelActive) return@Runnable
                    readingWheelActive = false
                    syncWheelStyle.run()
                    clip.requestFocus()
                }
                clip.id = View.generateViewId()
                clip.isFocusable = true
                clip.isFocusableInTouchMode = a.isTvMode()
                clip.isClickable = true
                clip.setPadding(a.dpPx(8f), a.dpPx(6f), a.dpPx(8f), a.dpPx(6f))
                if (orderedActions.isNotEmpty()) {
                    val footerTarget =
                        actions[DialogInterface.BUTTON_POSITIVE] ?: orderedActions[0]
                    clip.nextFocusDownId = footerTarget.id
                    for (btn in orderedActions) {
                        btn.nextFocusUpId = clip.id
                    }
                }
                clip.setOnFocusChangeListener { _, hasFocus ->
                    if (!hasFocus && readingWheelActive) {
                        readingWheelActive = false
                    }
                    syncWheelStyle.run()
                }
                clip.setOnClickListener {
                    readingWheelActive = !readingWheelActive
                    syncWheelStyle.run()
                }
                clip.setOnKeyListener { _, keyCode, event ->
                    if (event == null) return@setOnKeyListener false
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyCode == KeyEvent.KEYCODE_ENTER ||
                        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                    ) {
                        if (event.action == KeyEvent.ACTION_UP) {
                            readingWheelActive = !readingWheelActive
                            syncWheelStyle.run()
                        }
                        return@setOnKeyListener true
                    }
                    if (readingWheelActive) {
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            if (event.action == KeyEvent.ACTION_UP) {
                                readingWheelActive = false
                                syncWheelStyle.run()
                            }
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        ) {
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                val step = max(a.dpPx(72f), clip.height / 3)
                                scroller.smoothScrollBy(
                                    0,
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) -step else step
                                )
                            }
                            return@setOnKeyListener true
                        }
                    }
                    false
                }
                syncWheelStyle.run()
                val wheelMaxH = max(a.dpPx(48f), bodyCapH - a.dpPx(26f))
                panel.addView(
                    clip,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        min(wheelMaxH, max(a.dpPx(24f), content.measuredHeight + a.dpPx(12f)))
                    )
                )
                panel.addView(
                    wheelHint,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
                content.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
                    val desired = min(wheelMaxH, max(a.dpPx(24f), (b - t) + a.dpPx(12f)))
                    val clp = clip.layoutParams
                    if (clp != null && clp.height != desired) {
                        clp.height = desired
                        clip.layoutParams = clp
                    }
                }
            } else {
                panel.addView(
                    clip,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        min(bodyCapH, max(a.dpPx(24f), content.measuredHeight))
                    )
                )
                content.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
                    val desired = min(bodyCapH, max(a.dpPx(24f), b - t))
                    val clp = clip.layoutParams
                    if (clp != null && clp.height != desired) {
                        clp.height = desired
                        clip.layoutParams = clp
                    }
                }
            }
        }

        if (footer.childCount > 0) {
            dialogGap(a, panel, 12)
            panel.addView(
                footer,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        for (button in actions.values) style(button)
        if (needOuterScroll) {
            val outer = TvScrollView(a).apply {
                isVerticalScrollBarEnabled = false
                addView(panel, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            setContentView(outer, ViewGroup.LayoutParams(width, dialogMaxH))
        } else {
            setContentView(panel)
        }
        setOnCancelListener(spec.cancel)
        if (!NetdiskQrBubble.isBubblePopupShowing()) {
            AccountPanel.setTvOverlaySuspended(a, true)
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, this, null, null)
        super.show()
        a.setActiveAppDialog(this)
        if (!securityDialog) activeNonSecurityDialogRef = this
        window?.let { w ->
            w.setBackgroundDrawableResource(android.R.color.transparent)
            w.decorView.minimumWidth = 0
            w.setLayout(
                width,
                if (needOuterScroll) dialogMaxH else ViewGroup.LayoutParams.WRAP_CONTENT
            )
            w.setGravity(Gravity.CENTER)
            TvGlassTier.frostWindow(a, w)
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val attrs = w.attributes
            attrs.dimAmount = if (a.isTvMode()) 0.5f else 0.62f
            w.attributes = attrs
            w.decorView.systemUiVisibility = 5894
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        }

        val focusableContent = ArrayList<View>()
        content.addFocusables(focusableContent, View.FOCUS_FORWARD)
        val hasFocusableContent = focusableContent.isNotEmpty()
        if (orderedActions.isNotEmpty()) {
            for (i in orderedActions.indices) {
                val cur = orderedActions[i]
                val col = i % footerCols
                val left = if (col > 0) orderedActions[i - 1] else cur
                val right =
                    if (col + 1 < footerCols && i + 1 < orderedActions.size) orderedActions[i + 1]
                    else cur
                cur.nextFocusLeftId = left.id
                cur.nextFocusRightId = right.id
                cur.nextFocusDownId =
                    if (i + footerCols < orderedActions.size) orderedActions[i + footerCols].id
                    else cur.id
                if (i >= footerCols) {
                    cur.nextFocusUpId = orderedActions[i - footerCols].id
                } else if (!hasFocusableContent && !useWheelReader) {
                    cur.nextFocusUpId = cur.id
                }
            }
        }

        val actionCode = resolveInitialFocusActionCode(
            spec.defaultFocusButton,
            selected != null,
            hasFocusableContent,
            actions.containsKey(DialogInterface.BUTTON_POSITIVE),
            actions.containsKey(DialogInterface.BUTTON_NEGATIVE),
            actions.containsKey(DialogInterface.BUTTON_NEUTRAL)
        )
        var first: View? = if (actionCode != 0) actions[actionCode] else null
        if (first == null) first = selected
        if (first == null && hasFocusableContent) first = focusableContent[0]
        if (first == null) first = actions[DialogInterface.BUTTON_POSITIVE]
        if (first == null && orderedActions.isNotEmpty()) first = orderedActions[0]
        if (first != null) {
            first.requestFocus()
            if (first is Button && useLiquidGlassButtons()) {
                applyLiquidButtonState(first, true)
            }
            val initialTarget = first
            TvDialogFocusCoordinator.ensureDialogInitialFocus(this, initialTarget)
            initialTarget.post {
                if (isShowing && currentFocus == null) {
                    initialTarget.requestFocus()
                    if (initialTarget is Button && useLiquidGlassButtons()) {
                        applyLiquidButtonState(initialTarget, true)
                    }
                }
            }
        } else {
            TvDialogFocusCoordinator.ensureDialogInitialFocus(this, null)
        }

        if (!a.isReducedMotion) {
            val startScale = if (a.isTvMode()) 0.985f else 0.97f
            panel.alpha = 0f
            panel.scaleX = startScale
            panel.scaleY = startScale
            panel.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180L)
                .setInterpolator(
                    if (a.isTvMode()) FocusMotion.tvSpringCurve() else DecelerateInterpolator()
                )
                .start()
        }
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        val exitWheel = exitReadingWheel
        if (readingWheelActive && exitWheel != null) {
            exitWheel.run()
            return
        }
        super.onBackPressed()
    }

    override fun dismiss() {
        super.dismiss()
        a.clearActiveAppDialog(this)
        if (activeNonSecurityDialogRef === this) activeNonSecurityDialogRef = null
        if (a.isTvMode()) {
            AccountPanel.setTvOverlaySuspended(a, false)
        }
        TvDialogFocusCoordinator.onDismiss(a, this, focusToken, false)
    }

    class Builder(activity: KinoAppHost) {
        @JvmField val a: KinoAppHost = activity
        @JvmField var wrapChoices: Boolean = false
        @JvmField var wide: Boolean = false
        @JvmField var maxWidthDp: Int = 0
        @JvmField var disableContentScroll: Boolean = false
        @JvmField var readingContent: Boolean = false
        @JvmField var title: String? = null
        @JvmField var message: String? = null
        @JvmField var labels: Array<out String?>? = null
        @JvmField var selected: Int = -1
        @JvmField var defaultFocusButton: Int = 0
        @JvmField var view: View? = null
        @JvmField var pick: DialogInterface.OnClickListener? = null
        @JvmField var cancel: DialogInterface.OnCancelListener? = null
        @JvmField val buttons: MutableMap<Int, String?> = HashMap()
        @JvmField val callbacks: MutableMap<Int, DialogInterface.OnClickListener?> = HashMap()

        fun setTitle(value: String?): Builder = apply { title = value }
        fun setMessage(value: String?): Builder = apply { message = value }
        fun setView(value: View?): Builder = apply {
            view = value
            readingContent = false
        }
        fun setReadingView(value: TextView?): Builder = apply {
            view = value
            readingContent = true
        }
        fun wrapChoices(): Builder = apply { wrapChoices = true }
        fun setWide(value: Boolean): Builder = apply { wide = value }
        fun setMaxWidthDp(dp: Int): Builder = apply { maxWidthDp = max(0, dp) }
        fun setDisableContentScroll(value: Boolean): Builder = apply { disableContentScroll = value }
        fun setItems(values: Array<out String?>?, action: DialogInterface.OnClickListener?): Builder = apply {
            labels = values
            pick = action
        }
        fun setSingleChoiceItems(
            values: Array<out String?>?,
            checked: Int,
            action: DialogInterface.OnClickListener?
        ): Builder = apply {
            selected = checked
            setItems(values, action)
        }
        fun button(code: Int, value: String?, action: DialogInterface.OnClickListener?): Builder = apply {
            buttons[code] = value
            callbacks[code] = action
        }
        fun setPositiveButton(value: String?, action: DialogInterface.OnClickListener?): Builder =
            button(-1, value, action)
        fun setNegativeButton(value: String?, action: DialogInterface.OnClickListener?): Builder =
            button(-2, value, action)
        fun setNeutralButton(value: String?, action: DialogInterface.OnClickListener?): Builder =
            button(-3, value, action)
        fun setDefaultFocusButton(which: Int): Builder = apply { defaultFocusButton = which }
        fun setOnCancelListener(action: DialogInterface.OnCancelListener?): Builder = apply { cancel = action }

        fun create(): AppDialog = AppDialog(this)
        fun show(): AppDialog = create().also { it.show() }
    }

    companion object {
        @Volatile
        private var activeNonSecurityDialogRef: AppDialog? = null

        const val TAG_BUTTON_OPT_OUT: Int = 0x7f0e9001
        const val TAG_COMPOUND_STYLED: Int = 0x7f0e9002
        const val TAG_EDIT_STYLED: Int = 0x7f0e9003

        @JvmStatic
        fun activeNonSecurityDialog(): AppDialog? {
            val d = activeNonSecurityDialogRef
            return if (d != null && d.isShowing) d else null
        }

        @JvmStatic
        fun resolveInitialFocusActionCode(
            requestedButton: Int,
            hasSelectedChoice: Boolean,
            hasFocusableContent: Boolean,
            hasPositive: Boolean,
            hasNegative: Boolean,
            hasNeutral: Boolean
        ): Int {
            if (requestedButton == DialogInterface.BUTTON_POSITIVE && hasPositive) {
                return DialogInterface.BUTTON_POSITIVE
            }
            if (requestedButton == DialogInterface.BUTTON_NEGATIVE && hasNegative) {
                return DialogInterface.BUTTON_NEGATIVE
            }
            if (requestedButton == DialogInterface.BUTTON_NEUTRAL && hasNeutral) {
                return DialogInterface.BUTTON_NEUTRAL
            }
            if (hasSelectedChoice || hasFocusableContent) return 0
            if (hasPositive) return DialogInterface.BUTTON_POSITIVE
            if (hasNegative) return DialogInterface.BUTTON_NEGATIVE
            if (hasNeutral) return DialogInterface.BUTTON_NEUTRAL
            return 0
        }

        @JvmStatic
        fun computeMaxContentHeight(winH: Int, chromeH: Int, outerMarginY: Int, minH: Int): Int =
            KinoAppDialogLayoutMathSupport.computeMaxContentHeight(winH, chromeH, outerMarginY, minH)

        @JvmStatic
        fun computeDialogWindowBounds(
            visibleW: Int,
            visibleH: Int,
            preferredMaxW: Int,
            defaultMarginH: Int,
            defaultOuterMarginY: Int,
            defaultPadH: Int
        ): DialogWindowBounds = KinoAppDialogLayoutMathSupport.computeDialogWindowBounds(
            visibleW,
            visibleH,
            preferredMaxW,
            defaultMarginH,
            defaultOuterMarginY,
            defaultPadH
        )

        @JvmStatic
        fun computeFooterColumns(
            innerWidthPx: Int,
            maxButtonNeededPx: Int,
            gapPx: Int,
            buttonCount: Int
        ): Int = KinoAppDialogLayoutMathSupport.computeFooterColumns(
            innerWidthPx,
            maxButtonNeededPx,
            gapPx,
            buttonCount
        )
    }

    private fun dialogText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }

    private fun dialogGap(host: KinoAppHost, parent: LinearLayout, dp: Int) {
        parent.addView(View(host.asActivity()), LinearLayout.LayoutParams(1, host.dpPx(dp.toFloat())))
    }
}
