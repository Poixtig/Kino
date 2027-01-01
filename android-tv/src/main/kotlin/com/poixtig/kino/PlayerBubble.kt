// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 100% Native Android View right-docked playback menu drawer backed by [TvNativeDialogKit].
 * Uses hardware StateListDrawable focus so exactly one item is ever white-focused at any time.
 */
internal object PlayerBubble {

    fun interface IntAction {
        fun accept(index: Int)
    }

    class Row private constructor(
        label: String?,
        @JvmField val header: Boolean,
        @JvmField val checked: Boolean,
        @JvmField val actionIndex: Int,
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
        a: com.poixtig.kino.core.KinoAppHost,
        anchor: View?,
        title: String?,
        labels: Array<String>?,
        selected: Int,
        action: IntAction?,
        closed: Runnable?,
        message: String? = "",
        onCancelBack: Runnable? = null,
    ): Dialog {
        val safeLabels = labels ?: emptyArray()
        val rows = ArrayList<Row>(safeLabels.size)
        for (i in safeLabels.indices) {
            val raw = safeLabels[i]
            val checked = (i == selected) || raw.startsWith("✓") || raw.startsWith("●")
            rows.add(Row.item(i, raw, checked))
        }
        return showStructured(
            a, anchor, title, "", rows, selected, action, closed, message, false, onCancelBack,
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
        onCancelBack: Runnable?,
    ): Dialog {
        val safeRows = rows ?: emptyList()
        val ctx = a.asActivity()
        val resolvedTitle = title?.trim().orEmpty().ifEmpty { "播放菜单" }
        var actionInvoked = false

        return TvNativeDialogKit.showRightDrawer(
            a = a,
            diagName = "player-bubble:$resolvedTitle",
            title = resolvedTitle,
            subtitle = message?.trim().orEmpty(),
            banner = statusBanner?.trim().orEmpty(),
            anchor = anchor,
            widthDp = 430f,
            maxScrollFraction = 0.74f,
            contentBuilder = { dlg, listCol ->
                var preferredFocusBtn: Button? = null
                var firstCheckedBtn: Button? = null
                var firstBtn: Button? = null
                val focusableBtns = ArrayList<Button>(safeRows.size)

                for (i in safeRows.indices) {
                    val row = safeRows[i]
                    if (row.header) {
                        val hTv = TextView(ctx).apply {
                            text = row.label
                            textSize = 12f
                            setTextColor(TvNativeDialogKit.MUTED_TEXT)
                            setTypeface(null, Typeface.BOLD)
                            setPadding(a.dpPx(4f), if (i == 0) a.dpPx(2f) else a.dpPx(10f), a.dpPx(4f), a.dpPx(6f))
                        }
                        listCol.addView(
                            hTv,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                        )
                    } else {
                        val btn = TvNativeDialogKit.createRowButton(
                            a = a,
                            label = row.label,
                            selected = row.checked,
                        ) {
                            actionInvoked = true
                            TvDialogFocusCoordinator.safeDismiss(dlg)
                            action?.accept(row.actionIndex)
                        }
                        listCol.addView(
                            btn,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = a.dpPx(8f)
                            },
                        )
                        focusableBtns.add(btn)
                        if (firstBtn == null) firstBtn = btn
                        if (row.checked && firstCheckedBtn == null) firstCheckedBtn = btn
                        if (initialFocusActionIndex >= 0 && row.actionIndex == initialFocusActionIndex && preferredFocusBtn == null) {
                            preferredFocusBtn = btn
                        }
                    }
                }
                for (bi in focusableBtns.indices) {
                    val b = focusableBtns[bi]
                    b.nextFocusLeftId = b.id
                    b.nextFocusRightId = b.id
                    b.nextFocusUpId = if (bi > 0) focusableBtns[bi - 1].id else b.id
                    b.nextFocusDownId = if (bi < focusableBtns.lastIndex) focusableBtns[bi + 1].id else b.id
                }
                preferredFocusBtn ?: firstCheckedBtn ?: firstBtn
            },
            onDismiss = {
                closed?.run()
                if (!actionInvoked) {
                    onCancelBack?.run()
                }
            },
        )
    }
}
