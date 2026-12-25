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
            val checked = (i == selected) || raw.startsWith("✓")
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
}
