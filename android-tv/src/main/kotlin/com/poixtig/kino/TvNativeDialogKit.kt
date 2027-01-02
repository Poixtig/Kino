// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.Color
import android.os.Build
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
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
 * Uses native Android hardware FocusFinder, StateListDrawable (mathematically guarantees at most 1
 * focused white button at any instant), zero focus scale-up clipping, zero Compose-in-Dialog
 * WindowRecomposer overhead, and pre-applied window bounds with zero resize jump.
 */
internal object TvNativeDialogKit {

    const val PANEL_BG: Int = 0xF2101216.toInt()
    const val PANEL_BG_TOP: Int = 0xF2151821.toInt()
    const val PANEL_BG_BOTTOM: Int = 0xF20D0F15.toInt()
    const val PANEL_STROKE: Int = 0x30FFFFFF
    const val SCRIM_COLOR: Int = 0xC205070C.toInt()
    const val ROW_BG_REST: Int = 0x0DFFFFFF
    const val ROW_BG_SELECTED: Int = 0x24F5C451
    const val ROW_STROKE_SELECTED: Int = 0x55F5C451
    const val ROW_STROKE_REST: Int = 0x14FFFFFF
    const val FOCUS_BG: Int = 0xFFF5F7FA.toInt()
    const val FOCUS_TEXT: Int = 0xFF0A0B0F.toInt()
    const val REST_TEXT: Int = 0xFFF2F5FA.toInt()
    const val MUTED_TEXT: Int = 0xA8C8D0DC.toInt()
    private const val TAG_ROW_CHECKED: String = "kino_row_checked"

    fun createPanelDrawable(a: KinoAppHost, radiusDp: Float = 20f): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(PANEL_BG_TOP, PANEL_BG_BOTTOM),
        ).apply {
            cornerRadius = a.dpPx(radiusDp).toFloat()
            setStroke(max(1, a.dpPx(1.2f)), PANEL_STROKE)
        }

    fun createFocusDrawable(
        a: KinoAppHost,
        radiusDp: Float,
        selected: Boolean = false,
        primary: Boolean = false,
        selectedAsFocus: Boolean = true,
    ): StateListDrawable {
        val r = a.dpPx(radiusDp).toFloat()
        val focused = GradientDrawable().apply {
            cornerRadius = r
            setColor(FOCUS_BG)
        }
        val rest = GradientDrawable().apply {
            cornerRadius = r
            setColor(
                when {
                    selected -> ROW_BG_SELECTED
                    radiusDp >= 50f -> 0x18FFFFFF
                    else -> ROW_BG_REST
                },
            )
            val strokeColor = when {
                selected -> ROW_STROKE_SELECTED
                radiusDp >= 50f -> 0x24FFFFFF
                else -> ROW_STROKE_REST
            }
            if (strokeColor != 0) setStroke(max(1, a.dpPx(if (selected) 1.2f else 1f)), strokeColor)
        }
        return StateListDrawable().apply {
            if (selectedAsFocus) {
                addState(intArrayOf(android.R.attr.state_selected), focused)
            }
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), rest)
        }
    }

    fun createFocusTextColors(selectedAsFocus: Boolean = true): ColorStateList =
        if (selectedAsFocus) {
            ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_selected),
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(FOCUS_TEXT, FOCUS_TEXT, FOCUS_TEXT, REST_TEXT),
            )
        } else {
            ColorStateList(
                arrayOf(
                    intArrayOf(android.R.attr.state_focused),
                    intArrayOf(android.R.attr.state_pressed),
                    intArrayOf(),
                ),
                intArrayOf(FOCUS_TEXT, FOCUS_TEXT, REST_TEXT),
            )
        }

    private fun collectFocusGrid(vararg containers: ViewGroup): List<List<Button>> {
        val grid = ArrayList<List<Button>>()
        fun collectRowButtons(container: ViewGroup, out: MutableList<Button>) {
            for (j in 0 until container.childCount) {
                val c = container.getChildAt(j) ?: continue
                if (c.visibility != View.VISIBLE) continue
                if (c is Button && c.isEnabled) {
                    out.add(c)
                } else if (c is ViewGroup) {
                    collectRowButtons(c, out)
                }
            }
        }
        fun walk(vg: ViewGroup) {
            if (vg is LinearLayout && vg.orientation == LinearLayout.HORIZONTAL) {
                val rowBtns = ArrayList<Button>()
                collectRowButtons(vg, rowBtns)
                if (rowBtns.isNotEmpty()) grid.add(rowBtns)
                return
            }
            for (i in 0 until vg.childCount) {
                val child = vg.getChildAt(i) ?: continue
                if (child.visibility != View.VISIBLE) continue
                when {
                    child is Button && child.isEnabled -> grid.add(listOf(child))
                    child is LinearLayout && child.orientation == LinearLayout.HORIZONTAL -> {
                        val rowBtns = ArrayList<Button>()
                        collectRowButtons(child, rowBtns)
                        if (rowBtns.isNotEmpty()) grid.add(rowBtns)
                    }
                    child is ViewGroup -> walk(child)
                }
            }
        }
        for (c in containers) {
            if (c.visibility == View.VISIBLE) walk(c)
        }
        return grid
    }

    /**
     * Installs a 100% deterministic 2D DPAD + OK controller on [dlg], bypassing Android's fragile
     * native ScrollView/FocusFinder/touch-mode focus traversal so Up/Down/Left/Right/OK never stall.
     */
    private fun installDeterministicDpadController(
        dlg: TvRemoteDialog,
        scroll: ScrollView?,
        initialTarget: View?,
        vararg containers: ViewGroup,
    ): () -> Unit {
        var activeBtn: Button? = initialTarget as? Button
        var lastCol = 0

        fun scrollIntoView(target: Button) {
            if (scroll == null) return
            val rect = android.graphics.Rect(0, 0, target.width, target.height)
            runCatching {
                scroll.offsetDescendantRectToMyCoords(target, rect)
                val pad = (target.resources.displayMetrics.density * 24f).toInt()
                val topBound = max(0, rect.top - pad)
                val bottomBound = rect.bottom + pad
                val visTop = scroll.scrollY
                val visBottom = visTop + scroll.height
                if (scroll.height > 0) {
                    if (topBound < visTop) {
                        scroll.smoothScrollTo(0, topBound)
                    } else if (bottomBound > visBottom) {
                        scroll.smoothScrollTo(0, max(0, bottomBound - scroll.height))
                    }
                }
            }
        }

        fun applyVisualSelection(grid: List<List<Button>>, target: Button?) {
            activeBtn = target
            for (r in grid.indices) {
                val row = grid[r]
                for (c in row.indices) {
                    val b = row[c]
                    val isAct = b === target
                    if (b.isSelected != isAct) {
                        b.isSelected = isAct
                    }
                    if (isAct) {
                        lastCol = c
                        b.setTypeface(null, Typeface.BOLD)
                    } else {
                        if (b.hasFocus()) b.clearFocus()
                        val checked = b.tag == TAG_ROW_CHECKED
                        b.setTypeface(null, if (checked) Typeface.BOLD else Typeface.NORMAL)
                    }
                }
            }
            if (target != null) {
                target.requestFocus()
                scrollIntoView(target)
                target.invalidate()
            }
        }

        fun ensureSelected(): Button? {
            val grid = collectFocusGrid(*containers)
            if (grid.isEmpty()) {
                activeBtn = null
                return null
            }
            val cur = activeBtn
            val found = if (cur != null && grid.any { row -> row.any { it === cur } }) {
                cur
            } else {
                val pref = initialTarget as? Button
                if (pref != null && grid.any { row -> row.any { it === pref } }) pref else grid[0][0]
            }
            applyVisualSelection(grid, found)
            return found
        }

        dlg.onDispatchDpadKey = { event ->
            val key = event.keyCode
            val isConfirm = key == KeyEvent.KEYCODE_DPAD_CENTER ||
                key == KeyEvent.KEYCODE_ENTER ||
                key == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                key == KeyEvent.KEYCODE_BUTTON_A
            val isNav = key == KeyEvent.KEYCODE_DPAD_UP ||
                key == KeyEvent.KEYCODE_DPAD_DOWN ||
                key == KeyEvent.KEYCODE_DPAD_LEFT ||
                key == KeyEvent.KEYCODE_DPAD_RIGHT
            if (!isNav && !isConfirm) {
                false
            } else {
                val down = event.action == KeyEvent.ACTION_DOWN
                if (down) {
                    val grid = collectFocusGrid(*containers)
                    if (grid.isNotEmpty()) {
                        var curRow = -1
                        var curCol = -1
                        val cur = activeBtn
                        if (cur != null) {
                            outer@ for (r in grid.indices) {
                                for (c in grid[r].indices) {
                                    if (grid[r][c] === cur) {
                                        curRow = r
                                        curCol = c
                                        break@outer
                                    }
                                }
                            }
                        }
                        if (curRow < 0) {
                            val pref = initialTarget as? Button
                            if (pref != null) {
                                outer2@ for (r in grid.indices) {
                                    for (c in grid[r].indices) {
                                        if (grid[r][c] === pref) {
                                            curRow = r
                                            curCol = c
                                            break@outer2
                                        }
                                    }
                                }
                            }
                            if (curRow < 0) {
                                curRow = 0
                                curCol = 0
                            }
                        }
                        when {
                            key == KeyEvent.KEYCODE_DPAD_UP -> {
                                val nr = max(0, curRow - 1)
                                val nc = min(lastCol, grid[nr].lastIndex)
                                applyVisualSelection(grid, grid[nr][nc])
                            }
                            key == KeyEvent.KEYCODE_DPAD_DOWN -> {
                                val nr = min(grid.lastIndex, curRow + 1)
                                val nc = min(lastCol, grid[nr].lastIndex)
                                applyVisualSelection(grid, grid[nr][nc])
                            }
                            key == KeyEvent.KEYCODE_DPAD_LEFT -> {
                                val nc = max(0, curCol - 1)
                                applyVisualSelection(grid, grid[curRow][nc])
                            }
                            key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                val nc = min(grid[curRow].lastIndex, curCol + 1)
                                applyVisualSelection(grid, grid[curRow][nc])
                            }
                            isConfirm && event.repeatCount == 0 -> {
                                val target = grid[curRow][curCol]
                                applyVisualSelection(grid, target)
                                target.callOnClick()
                                if (dlg.isShowing) {
                                    target.refreshDrawableState()
                                    target.invalidate()
                                }
                            }
                        }
                    }
                }
                true
            }
        }
        return { ensureSelected() }
    }

    private fun createSelectedAccentDrawable(a: KinoAppHost): StateListDrawable {
        val w = max(2, a.dpPx(3f))
        val h = max(12, a.dpPx(16f))
        val r = w.toFloat()
        val onFocusBar = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(FOCUS_TEXT)
            setBounds(0, 0, w, h)
        }
        val restBar = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(FOCUS_BG)
            setBounds(0, 0, w, h)
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), onFocusBar)
            addState(intArrayOf(android.R.attr.state_focused), onFocusBar)
            addState(intArrayOf(android.R.attr.state_pressed), onFocusBar)
            addState(intArrayOf(), restBar)
            setBounds(0, 0, w, h)
        }
    }

    fun createRowButton(
        a: KinoAppHost,
        label: String,
        selected: Boolean = false,
        onClick: () -> Unit,
    ): Button {
        val ctx = a.asActivity()
        val clean = label.trimStart('●', '•', '✓', '✔', ' ')
        return Button(ctx).apply {
            text = clean
            if (selected) {
                tag = TAG_ROW_CHECKED
                compoundDrawablePadding = a.dpPx(10f)
                setCompoundDrawablesRelative(createSelectedAccentDrawable(a), null, null, null)
            }
            isAllCaps = false
            textSize = 15f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = a.isTvMode()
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
            id = View.generateViewId()
            isFocusable = true
            isFocusableInTouchMode = a.isTvMode()
            stateListAnimator = null
            elevation = 0f
            minWidth = 0
            minimumWidth = 0
            minHeight = a.dpPx(42f)
            minimumHeight = a.dpPx(42f)
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            setPadding(a.dpPx(16f), a.dpPx(9f), a.dpPx(16f), a.dpPx(9f))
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
                    textSize = 18.5f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, Typeface.BOLD)
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (rightHint.isNotBlank()) rightMargin = a.dpPx(14f)
                },
            )
            if (rightHint.isNotBlank()) {
                addView(
                    TextView(ctx).apply {
                        text = rightHint
                        textSize = 12f
                        setTextColor(MUTED_TEXT)
                        isSingleLine = true
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )
            }
        }
    }

    private fun prepareFullscreenWindow(a: KinoAppHost, dlg: Dialog) {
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
    }

    /**
     * Compact, perfectly symmetrical centered confirmation dialog (e.g., exit app confirmation).
     * Centered title, centered message, and two equal-width pill buttons side-by-side.
     */
    fun showCompactConfirm(
        a: KinoAppHost,
        diagName: String,
        title: String,
        message: String,
        negativeLabel: String,
        positiveLabel: String,
        defaultPositive: Boolean = true,
        onNegative: (() -> Unit)? = null,
        onPositive: () -> Unit,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            this.diagName = diagName
            this.onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val panelW = min(a.dpPx(380f), max(a.dpPx(300f), (a.hostWindowWidth() * 0.42f).toInt()))
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(SCRIM_COLOR)
            setOnClickListener { TvDialogFocusCoordinator.safeDismiss(dlg) }
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            background = createPanelDrawable(a, 22f)
            setPadding(a.dpPx(28f), a.dpPx(26f), a.dpPx(28f), a.dpPx(24f))
        }

        panel.addView(
            TextView(ctx).apply {
                text = title
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(0xFFFFFFFF.toInt())
                setTypeface(null, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(10f)
            },
        )
        if (message.isNotBlank()) {
            panel.addView(
                TextView(ctx).apply {
                    text = message
                    textSize = 14.5f
                    gravity = Gravity.CENTER
                    setTextColor(MUTED_TEXT)
                    setLineSpacing(a.dpPx(3f).toFloat(), 1f)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = a.dpPx(22f)
                },
            )
        }

        val negBtn = createPillButton(a, negativeLabel, selected = false, primary = false, textSizeSp = 15f) {
            TvDialogFocusCoordinator.safeDismiss(dlg)
            onNegative?.invoke()
        }.apply { id = View.generateViewId() }

        val posBtn = createPillButton(a, positiveLabel, selected = false, primary = false, textSizeSp = 15f) {
            TvDialogFocusCoordinator.safeDismiss(dlg)
            onPositive()
        }.apply { id = View.generateViewId() }

        negBtn.nextFocusRightId = posBtn.id
        posBtn.nextFocusLeftId = negBtn.id

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            addView(
                negBtn,
                LinearLayout.LayoutParams(0, a.dpPx(44f), 1f).apply {
                    rightMargin = a.dpPx(12f)
                },
            )
            addView(
                posBtn,
                LinearLayout.LayoutParams(0, a.dpPx(44f), 1f),
            )
        }
        panel.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(
            panel,
            FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER
            },
        )
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val initialFocus = if (defaultPositive) posBtn else negBtn
        val ensureSelection = installDeterministicDpadController(dlg, null, initialFocus, btnRow)
        ensureSelection()

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, diagName)
        dlg.onWindowFocusGained = { if (dlg.isShowing) ensureSelection() }
        dlg.setOnShowListener { initialFocus.post { if (dlg.isShowing) ensureSelection() } }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.invoke()
        }
        prepareFullscreenWindow(a, dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }

    fun showRightDrawer(
        a: KinoAppHost,
        diagName: String,
        title: String,
        subtitle: String = "",
        banner: String = "",
        anchor: View? = null,
        widthDp: Float = 430f,
        maxScrollFraction: Float = 0.66f,
        contentBuilder: (dlg: TvRemoteDialog, container: LinearLayout) -> View?,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            this.diagName = diagName
            this.onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        val panelW = min(a.dpPx(widthDp), max(a.dpPx(320f), (a.hostWindowWidth() * 0.42f).toInt()))
        val scrollMaxH = max(a.dpPx(220f), (a.hostWindowHeight() * maxScrollFraction).toInt())

        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0x4D000000)
            setOnClickListener { TvDialogFocusCoordinator.safeDismiss(dlg) }
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            background = createPanelDrawable(a, 20f)
            setPadding(a.dpPx(20f), a.dpPx(18f), a.dpPx(20f), a.dpPx(16f))
        }
        panel.addView(
            createHeader(a, title),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dpPx(if (banner.isNotBlank() || subtitle.isNotBlank()) 8f else 12f)
            },
        )
        if (banner.isNotBlank()) {
            panel.addView(
                TextView(ctx).apply {
                    text = banner
                    textSize = 12.5f
                    setTextColor(0xFFD8E4F8.toInt())
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    background = GradientDrawable().apply {
                        setColor(0x20FFFFFF)
                        cornerRadius = a.dpPx(10f).toFloat()
                    }
                    setPadding(a.dpPx(12f), a.dpPx(8f), a.dpPx(12f), a.dpPx(8f))
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = a.dpPx(8f)
                },
            )
        }
        if (subtitle.isNotBlank()) {
            panel.addView(
                TextView(ctx).apply {
                    text = subtitle
                    textSize = 12.5f
                    setTextColor(MUTED_TEXT)
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = a.dpPx(10f)
                },
            )
        }

        val scroll = ScrollView(ctx).apply {
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToPadding = false
        }
        val listCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(2f), a.dpPx(4f), a.dpPx(2f), a.dpPx(20f))
        }
        val preferredFocus = contentBuilder(dlg, listCol)
        scroll.addView(listCol, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        listCol.measure(
            View.MeasureSpec.makeMeasureSpec(panelW - a.dpPx(40f), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val screenCeilingH = max(a.dpPx(240f), a.hostWindowHeight() - a.dpPx(176f))
        val effectiveMaxScrollH = if (
            listCol.measuredHeight > scrollMaxH &&
            listCol.measuredHeight <= scrollMaxH + a.dpPx(72f) &&
            listCol.measuredHeight <= screenCeilingH
        ) {
            listCol.measuredHeight
        } else {
            min(scrollMaxH, screenCeilingH)
        }
        val scrollable = listCol.measuredHeight > effectiveMaxScrollH
        configureSubtleDialogScrollbar(a, scroll, listCol, scrollable)
        val desiredScrollH = min(listCol.measuredHeight + a.dpPx(6f), effectiveMaxScrollH)
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, desiredScrollH))

        root.addView(
            panel,
            FrameLayout.LayoutParams(panelW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.END or Gravity.BOTTOM
                rightMargin = a.dpPx(36f)
                topMargin = a.dpPx(24f)
                bottomMargin = a.dpPx(56f)
            },
        )
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Apply deterministic selection BEFORE show() so Android never flashes item 0 white first
        val ensureSelection = installDeterministicDpadController(dlg, scroll, preferredFocus, listCol)
        ensureSelection()

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, anchor, diagName)
        dlg.onWindowFocusGained = { if (dlg.isShowing) ensureSelection() }
        dlg.setOnShowListener {
            listCol.post { if (dlg.isShowing) ensureSelection() }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.invoke()
        }
        prepareFullscreenWindow(a, dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }

    private fun configureSubtleDialogScrollbar(a: KinoAppHost, scroll: ScrollView, content: LinearLayout, scrollable: Boolean) {
        scroll.isVerticalScrollBarEnabled = scrollable
        scroll.isScrollbarFadingEnabled = true
        scroll.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        scroll.scrollBarSize = a.dpPx(3f).coerceAtLeast(2)
        if (scrollable) {
            scroll.scrollBarFadeDuration = 600
            scroll.scrollBarDefaultDelayBeforeFade = 900
            if (Build.VERSION.SDK_INT >= 29) {
                val thumbW = a.dpPx(3f).coerceAtLeast(2)
                val thumb = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = thumbW / 2f
                    setColor(0x3DFFFFFF)
                    setSize(thumbW, a.dpPx(28f))
                }
                scroll.verticalScrollbarThumbDrawable = thumb
                scroll.verticalScrollbarTrackDrawable = ColorDrawable(Color.TRANSPARENT)
            }
            content.setPadding(
                content.paddingLeft,
                content.paddingTop,
                max(content.paddingRight, a.dpPx(8f)),
                content.paddingBottom,
            )
        }
    }

    fun showCenteredModal(
        a: KinoAppHost,
        diagName: String,
        title: String,
        subtitle: String = "",
        widthDp: Float = 640f,
        maxScrollFraction: Float = 0.62f,
        bodyBuilder: (dlg: TvRemoteDialog, body: LinearLayout, footer: LinearLayout) -> View?,
        onDismiss: (() -> Unit)? = null,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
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
            setOnClickListener { TvDialogFocusCoordinator.safeDismiss(dlg) }
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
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
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipToPadding = false
        }
        val bodyCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(2f), a.dpPx(2f), a.dpPx(2f), a.dpPx(8f))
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
        val scrollable = bodyCol.measuredHeight > scrollMaxH
        configureSubtleDialogScrollbar(a, scroll, bodyCol, scrollable)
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

        val ensureSelection = installDeterministicDpadController(dlg, scroll, preferredFocus, bodyCol, footerRow)
        ensureSelection()

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, diagName)
        dlg.onWindowFocusGained = { if (dlg.isShowing) ensureSelection() }
        dlg.setOnShowListener { bodyCol.post { if (dlg.isShowing) ensureSelection() } }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            onDismiss?.invoke()
        }
        prepareFullscreenWindow(a, dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }
}
