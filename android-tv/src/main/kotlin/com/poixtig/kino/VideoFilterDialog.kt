// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Shared touch/remote filter chooser using the source's own values. */
internal object VideoFilterDialog {
    @JvmStatic
    fun show(
        a: MainActivity?,
        definitions: List<VideoFilters.Definition>?,
        selections: MutableMap<String, String>?,
        changed: Runnable?,
    ) {
        if (a == null || definitions.isNullOrEmpty()) return
        val activeSelections: MutableMap<String, String> = selections ?: LinkedHashMap()
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposePlaybackToolModals.showVideoFilter(a, definitions, activeSelections, changed)
            return
        }

        // TV single-window multi-dimension linked filter panel
        val panel = a.vertical()
        panel.clipChildren = false
        panel.clipToPadding = false
        val p4 = a.dp(4f)
        panel.setPadding(p4, p4, p4, p4)

        val headerRow = a.row()
        headerRow.clipChildren = false
        headerRow.clipToPadding = false
        headerRow.gravity = Gravity.CENTER_VERTICAL
        val summaryTv = a.text("", 12.5f, 0xffd0d6e2.toInt())
        summaryTv.isSingleLine = true
        summaryTv.ellipsize = TextUtils.TruncateAt.END
        headerRow.addView(summaryTv, LinearLayout.LayoutParams(0, -2, 1f))

        val clearAllBtn = TextView(a)
        clearAllBtn.id = View.generateViewId()
        clearAllBtn.tag = "video-filter-clear-all"
        clearAllBtn.text = "清除全部"
        clearAllBtn.textSize = 12.5f
        clearAllBtn.setTypeface(null, Typeface.BOLD)
        clearAllBtn.gravity = Gravity.CENTER
        clearAllBtn.setPadding(a.dp(14f), a.dp(7f), a.dp(14f), a.dp(7f))
        clearAllBtn.isFocusable = true
        clearAllBtn.isFocusableInTouchMode = false
        clearAllBtn.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(clearAllBtn, false)
        val clrLp = LinearLayout.LayoutParams(-2, -2)
        clrLp.leftMargin = a.dp(10f)
        headerRow.addView(clearAllBtn, clrLp)
        panel.addView(headerRow, LinearLayout.LayoutParams(-1, -2))
        a.gap(panel, 10)

        val rowCount = definitions.size
        val pillGrid = ArrayList<List<TextView>>(rowCount)
        val rowScrolls = ArrayList<HorizontalScrollView>(rowCount)
        val selectedCols = IntArray(rowCount)
        var lastFocusedRow = -1
        var readyForLiveFocus = false
        var dirtyPending = false
        var pendingApply: Runnable? = null
        var refreshUi: (() -> Unit)? = null
        var dialogHolder: AppDialog? = null

        val scheduleDebouncedApply = {
            if (changed != null) {
                dirtyPending = true
                pendingApply?.let { a.ui.removeCallbacks(it) }
                val task = Runnable {
                    pendingApply = null
                    dirtyPending = false
                    changed.run()
                }
                pendingApply = task
                a.ui.postDelayed(task, 260L)
            }
        }

        val applyImmediate = {
            if (changed != null) {
                pendingApply?.let {
                    a.ui.removeCallbacks(it)
                    pendingApply = null
                }
                dirtyPending = false
                changed.run()
            }
        }

        val updateSummary = {
            val sb = StringBuilder("当前筛选：")
            var activeCount = 0
            for (def in definitions) {
                val value = activeSelections[def.dimension]
                if (!value.isNullOrEmpty()) {
                    if (activeCount > 0) sb.append(" · ")
                    sb.append(def.label).append("=").append(def.labelFor(value))
                    activeCount++
                }
            }
            if (activeCount == 0) {
                sb.append("全部（上下键切换维度，左右键实时筛选）")
            }
            summaryTv.text = sb.toString()
        }

        refreshUi = {
            updateSummary()
            styleClearPill(a, clearAllBtn, clearAllBtn.hasFocus(), activeSelections.isNotEmpty())
            for (r in 0 until rowCount) {
                val def = definitions[r]
                val curVal = activeSelections[def.dimension] ?: ""
                val rowPills = pillGrid[r]
                var matched = 0
                for (c in def.choices.indices) {
                    if (def.choices[c].value == curVal) {
                        matched = c
                        break
                    }
                }
                selectedCols[r] = matched
                for (c in rowPills.indices) {
                    val pill = rowPills[c]
                    styleOptionPill(a, pill, pill.hasFocus(), c == matched)
                }
            }
            if (rowCount > 0) {
                val firstPills = pillGrid[0]
                if (firstPills.isNotEmpty()) {
                    val sel0 = selectedCols[0].coerceIn(0, firstPills.size - 1)
                    clearAllBtn.nextFocusDownId = firstPills[sel0].id
                }
                val done = dialogHolder?.getButton(-2)
                if (done != null) {
                    val lastPills = pillGrid[rowCount - 1]
                    if (lastPills.isNotEmpty()) {
                        val selLast = selectedCols[rowCount - 1].coerceIn(0, lastPills.size - 1)
                        done.nextFocusUpId = lastPills[selLast].id
                    }
                }
            }
        }

        styleClearPill(a, clearAllBtn, false, activeSelections.isNotEmpty())
        clearAllBtn.setOnFocusChangeListener { _, f ->
            if (f) lastFocusedRow = -1
            styleClearPill(a, clearAllBtn, f, activeSelections.isNotEmpty())
        }
        clearAllBtn.setOnClickListener {
            activeSelections.clear()
            refreshUi?.invoke()
            applyImmediate()
        }

        for (r in 0 until rowCount) {
            val rowIdx = r
            val def = definitions[r]
            val row = a.row()
            row.clipChildren = false
            row.clipToPadding = false
            row.gravity = Gravity.CENTER_VERTICAL

            val dimLabel = a.text(def.label, 13f, 0xffe5ebf5.toInt())
            dimLabel.setTypeface(null, Typeface.BOLD)
            dimLabel.isSingleLine = true
            dimLabel.ellipsize = TextUtils.TruncateAt.END
            row.addView(dimLabel, LinearLayout.LayoutParams(a.dp(108f), -2))

            val hsv = HorizontalScrollView(a)
            hsv.isHorizontalScrollBarEnabled = false
            hsv.clipChildren = false
            hsv.clipToPadding = false
            hsv.setPadding(p4, p4, p4, p4)

            val track = a.row()
            track.clipChildren = false
            track.clipToPadding = false

            val rowPills = ArrayList<TextView>(def.choices.size)
            val curVal = activeSelections[def.dimension] ?: ""
            var initialCol = 0
            for (c in def.choices.indices) {
                if (def.choices[c].value == curVal) {
                    initialCol = c
                    break
                }
            }
            selectedCols[rowIdx] = initialCol

            for (c in def.choices.indices) {
                val colIdx = c
                val choice = def.choices[c]
                val pill = TextView(a)
                pill.id = View.generateViewId()
                pill.tag = "video-filter-opt:${def.dimension}:$c"
                pill.text = choice.label
                pill.textSize = 12.5f
                pill.isSingleLine = true
                pill.gravity = Gravity.CENTER
                pill.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
                pill.isFocusable = true
                pill.isFocusableInTouchMode = false
                pill.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(pill, false)

                pill.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        val fromSameRow = lastFocusedRow == rowIdx
                        lastFocusedRow = rowIdx
                        scrollPillIntoView(hsv, pill, a.dp(16f))
                        if (readyForLiveFocus && fromSameRow && selectedCols[rowIdx] != colIdx) {
                            val value = choice.value
                            if (value.isNullOrEmpty()) {
                                activeSelections.remove(def.dimension)
                            } else {
                                activeSelections[def.dimension] = value
                            }
                            refreshUi?.invoke()
                            scheduleDebouncedApply()
                            return@setOnFocusChangeListener
                        }
                    }
                    styleOptionPill(a, pill, focused, colIdx == selectedCols[rowIdx])
                }

                pill.setOnClickListener {
                    val value = choice.value
                    if (value.isNullOrEmpty()) {
                        activeSelections.remove(def.dimension)
                    } else {
                        activeSelections[def.dimension] = value
                    }
                    refreshUi?.invoke()
                    applyImmediate()
                }

                pill.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        if (rowIdx > 0) {
                            focusSelectedInRow(pillGrid, rowScrolls, selectedCols, rowIdx - 1, a)
                        } else {
                            lastFocusedRow = -1
                            clearAllBtn.requestFocus()
                        }
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (rowIdx + 1 < rowCount) {
                            focusSelectedInRow(pillGrid, rowScrolls, selectedCols, rowIdx + 1, a)
                            return@setOnKeyListener true
                        }
                        val done = dialogHolder?.getButton(-2)
                        if (done != null) {
                            lastFocusedRow = -1
                            done.requestFocus()
                            return@setOnKeyListener true
                        }
                    }
                    false
                }

                val plp = LinearLayout.LayoutParams(-2, -2)
                if (c + 1 < def.choices.size) plp.rightMargin = a.dp(6f)
                track.addView(pill, plp)
                rowPills.add(pill)
            }

            hsv.addView(track, FrameLayout.LayoutParams(-2, -2))
            row.addView(hsv, LinearLayout.LayoutParams(0, -2, 1f))
            val rlp = LinearLayout.LayoutParams(-1, -2)
            rlp.bottomMargin = a.dp(8f)
            panel.addView(row, rlp)
            pillGrid.add(rowPills)
            rowScrolls.add(hsv)
        }

        clearAllBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN &&
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                rowCount > 0
            ) {
                focusSelectedInRow(pillGrid, rowScrolls, selectedCols, 0, a)
                return@setOnKeyListener true
            }
            false
        }

        refreshUi.invoke()

        val dlg =
            AppDialog.Builder(a)
                .setTitle("影视筛选")
                .setWide(true)
                .setView(panel)
                .setNegativeButton("完成", null)
                .create()
        dialogHolder = dlg
        dlg.setOnDismissListener {
            pendingApply?.let {
                a.ui.removeCallbacks(it)
                pendingApply = null
            }
            if (dirtyPending && changed != null) {
                dirtyPending = false
                changed.run()
            }
        }
        dlg.show()

        val doneBtn = dlg.getButton(-2)
        if (doneBtn != null) {
            val origDoneFocus = doneBtn.onFocusChangeListener
            doneBtn.setOnFocusChangeListener { v, f ->
                origDoneFocus?.onFocusChange(v, f)
                if (f) lastFocusedRow = -1
            }
            doneBtn.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN &&
                    keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                    rowCount > 0
                ) {
                    focusSelectedInRow(pillGrid, rowScrolls, selectedCols, rowCount - 1, a)
                    return@setOnKeyListener true
                }
                false
            }
            refreshUi.invoke()
        }

        a.ui.post {
            focusSelectedInRow(pillGrid, rowScrolls, selectedCols, 0, a)
            readyForLiveFocus = true
        }
    }

    private fun focusSelectedInRow(
        pillGrid: List<List<TextView>>,
        rowScrolls: List<HorizontalScrollView>,
        selectedCols: IntArray,
        rowIdx: Int,
        a: MainActivity,
    ) {
        KinoVideoFilterDialogUiSupport.focusSelectedInRow(
            pillGrid,
            rowScrolls,
            selectedCols,
            rowIdx,
            a,
        )
    }

    private fun scrollPillIntoView(hsv: HorizontalScrollView, pill: View, marginPx: Int) {
        KinoVideoFilterDialogUiSupport.scrollPillIntoView(hsv, pill, marginPx)
    }

    private fun styleClearPill(
        a: MainActivity,
        tv: TextView,
        focused: Boolean,
        hasActive: Boolean,
    ) {
        KinoVideoFilterDialogUiSupport.styleClearPill(a, tv, focused, hasActive)
    }

    private fun styleOptionPill(
        a: MainActivity,
        pill: TextView,
        focused: Boolean,
        selected: Boolean,
    ) {
        KinoVideoFilterDialogUiSupport.styleOptionPill(a, pill, focused, selected)
    }
}
