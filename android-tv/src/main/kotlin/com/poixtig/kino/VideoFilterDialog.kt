// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost

/**
 * 100% Native Android View multi-dimension video filter modal.
 * Uses [TvNativeDialogKit] for zero-lag hardware DPAD focus and Obsidian Glass visuals.
 */
internal object VideoFilterDialog {
    private const val CHIPS_PER_ROW = 5

    @JvmStatic
    fun show(
        a: KinoAppHost?,
        definitions: List<VideoFilters.Definition>?,
        selections: MutableMap<String, String>?,
        changed: Runnable?,
    ) {
        if (a == null || !a.isHostAlive() || definitions.isNullOrEmpty()) return
        val activeSelections: MutableMap<String, String> = selections ?: LinkedHashMap()
        val ctx = a.asActivity()

        TvNativeDialogKit.showCenteredModal(
            a = a,
            diagName = "video-filter-dialog",
            title = "条件筛选",
            subtitle = "方向键选择筛选条件，按确认立即生效",
            widthDp = 680f,
            maxScrollFraction = 0.62f,
            bodyBuilder = { dlg, body, footer ->
                var initialFocus: View? = null
                val buttonGroups = ArrayList<Pair<VideoFilters.Definition, List<Pair<VideoFilters.Choice, Button>>>>()

                fun refreshAllButtons() {
                    for ((def, items) in buttonGroups) {
                        val curVal = activeSelections[def.key] ?: ""
                        for ((choice, btn) in items) {
                            val selected = choice.value == curVal
                            btn.background = TvNativeDialogKit.createFocusDrawable(a, radiusDp = 99f, selected = selected)
                            btn.setTypeface(null, if (selected || btn.isFocused) Typeface.BOLD else Typeface.NORMAL)
                        }
                    }
                }

                for (def in definitions) {
                    if (def.choices.isEmpty()) continue
                    body.addView(
                        TextView(ctx).apply {
                            text = def.label
                            textSize = 14f
                            setTextColor(TvNativeDialogKit.MUTED_TEXT)
                            setTypeface(null, Typeface.BOLD)
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = if (body.childCount == 0) 0 else a.dpPx(12f)
                            bottomMargin = a.dpPx(8f)
                        },
                    )

                    val groupButtons = ArrayList<Pair<VideoFilters.Choice, Button>>(def.choices.size)
                    val curVal = activeSelections[def.key] ?: ""
                    var row: LinearLayout? = null
                    for ((idx, choice) in def.choices.withIndex()) {
                        if (idx % CHIPS_PER_ROW == 0) {
                            row = LinearLayout(ctx).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                clipChildren = false
                                clipToPadding = false
                            }
                            body.addView(
                                row,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    bottomMargin = a.dpPx(8f)
                                },
                            )
                        }
                        val selected = choice.value == curVal
                        val btn = TvNativeDialogKit.createPillButton(
                            a = a,
                            label = choice.label,
                            selected = selected,
                            textSizeSp = 13.5f,
                        ) {
                            if (choice.value.isEmpty()) {
                                activeSelections.remove(def.key)
                            } else {
                                activeSelections[def.key] = choice.value
                            }
                            refreshAllButtons()
                            changed?.run()
                        }
                        row?.addView(
                            btn,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (idx % CHIPS_PER_ROW != 0) leftMargin = a.dpPx(8f)
                            },
                        )
                        groupButtons.add(choice to btn)
                        if (initialFocus == null && selected) {
                            initialFocus = btn
                        }
                    }
                    // Pad trailing cells in incomplete row so chip widths stay balanced
                    val rem = def.choices.size % CHIPS_PER_ROW
                    if (rem != 0 && row != null) {
                        for (pad in rem until CHIPS_PER_ROW) {
                            row.addView(
                                View(ctx),
                                LinearLayout.LayoutParams(0, 1, 1f).apply {
                                    leftMargin = a.dpPx(8f)
                                },
                            )
                        }
                    }
                    buttonGroups.add(def to groupButtons)
                }

                val resetBtn = TvNativeDialogKit.createPillButton(a, "重置筛选", selected = false, primary = false) {
                    activeSelections.clear()
                    refreshAllButtons()
                    changed?.run()
                }
                val doneBtn = TvNativeDialogKit.createPillButton(a, "完成", selected = false, primary = true) {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                }
                footer.addView(
                    resetBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        rightMargin = a.dpPx(12f)
                    },
                )
                footer.addView(
                    doneBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )

                initialFocus ?: buttonGroups.firstOrNull()?.second?.firstOrNull()?.second ?: doneBtn
            },
        )
    }
}
