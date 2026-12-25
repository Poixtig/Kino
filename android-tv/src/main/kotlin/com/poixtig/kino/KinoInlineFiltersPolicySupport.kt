// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Rect
import android.graphics.Typeface
import android.view.View
import android.widget.TextView
import kotlin.math.abs
import android.graphics.drawable.GradientDrawable
import com.poixtig.kino.core.KinoAppHost

/**
 * Schema signature, filter summary formatting, chip styling, and D-pad focus geometry helpers
 * extracted from [InlineFilters].
 */
internal object KinoInlineFiltersPolicySupport {

    @JvmStatic
    fun buildSchemaSignature(
        definitions: List<VideoFilters.Definition>,
        remoteBacked: Boolean,
    ): String {
        val signature = StringBuilder(if (remoteBacked) "R|" else "L|")
        for (def in definitions) {
            signature
                .append(def.dimension)
                .append(':')
                .append(def.key)
                .append(':')
                .append(def.label)
                .append(':')
            for (choice in def.choices) {
                signature
                    .append(choice.value.length)
                    .append(':')
                    .append(choice.value)
                    .append(choice.label.length)
                    .append(':')
                    .append(choice.label)
            }
        }
        return signature.toString()
    }

    @JvmStatic
    fun buildSummaryText(
        definitions: List<VideoFilters.Definition>,
        selectedFilters: Map<String, String>,
    ): String {
        val summary = StringBuilder("已选筛选：")
        var first = true
        for (def in definitions) {
            val value = selectedFilters[def.dimension]
            if (value.isNullOrEmpty()) continue
            if (!first) summary.append(" · ")
            summary.append(def.labelFor(value))
            first = false
        }
        if (first) {
            for (value in selectedFilters.values) {
                if (value.isNullOrEmpty()) continue
                if (!first) summary.append(" · ")
                summary.append(value)
                first = false
            }
        }
        return summary.toString()
    }

    @JvmStatic
    fun styleAction(a: KinoAppHost, button: TextView?) {
        if (button == null) return
        val focused = button.hasFocus()
        button.setTextColor(
            if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY
        )
        val bg = GradientDrawable().apply {
            setColor(if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW)
            cornerRadius = a.dpPx(15f).toFloat()
        }
        if (focused) {
            bg.setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
        } else {
            bg.setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
        }
        button.background = bg
        UiCompat.setElevation(button, 0f)
    }

    @JvmStatic
    fun styleChoice(
        a: KinoAppHost,
        button: TextView,
        value: Array<String>?,
        selectedFilters: Map<String, String>,
    ) {
        if (value == null || value.size < 2) return
        val selected = selectedFilters[value[0]] ?: ""
        val checked = value[1] == selected
        val focused = button.hasFocus()
        button.isSelected = checked
        button.setTypeface(null, if (checked || focused) Typeface.BOLD else Typeface.NORMAL)
        button.setTextColor(
            when {
                focused -> TvDesignTokens.TEXT_ON_FOCUS
                checked -> TvDesignTokens.TEXT_PRIMARY
                else -> TvDesignTokens.TEXT_SECONDARY
            }
        )
        val fill =
            when {
                focused -> TvDesignTokens.FOCUS_FILL_PEARL
                checked -> TvDesignTokens.SURFACE_GLASS_HIGH
                else -> 0x00000000
            }
        val background = GradientDrawable().apply {
            setColor(fill)
            cornerRadius = a.dpPx(16f).toFloat()
        }
        if (focused) {
            background.setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
        } else if (checked) {
            background.setStroke(
                maxOf(1, a.dpPx(1f)),
                if (value[1].isNotEmpty()) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_SPECULAR
            )
        }
        button.background = background
        UiCompat.setElevation(button, 0f)
        button.contentDescription = "${button.text}${if (checked) "，已选择" else ""}"
    }

    @JvmStatic
    fun entryChip(rows: List<List<View>>, rowIndex: Int): View? {
        if (rowIndex < 0 || rowIndex >= rows.size) return null
        val line = rows[rowIndex]
        for (option in line) {
            if (option.isSelected) return option
        }
        return line.firstOrNull()
    }

    @JvmStatic
    fun firstSelectedChip(rows: List<List<View>>): View? {
        for (line in rows) {
            for (i in 1 until line.size) {
                if (line[i].isSelected) return line[i]
            }
        }
        return entryChip(rows, 0)
    }

    @JvmStatic
    fun nearest(line: List<View>, from: View): View? {
        if (line.isEmpty()) return null
        val location = IntArray(2)
        from.getLocationOnScreen(location)
        val center = location[0] + from.width / 2f
        var best = line[0]
        var distance = Float.MAX_VALUE
        val visible = Rect()
        for (option in line) {
            if (!option.getGlobalVisibleRect(visible) || visible.width() < option.width / 2) {
                continue
            }
            val next = abs(visible.exactCenterX() - center)
            if (next < distance) {
                best = option
                distance = next
            }
        }
        return best
    }

    @JvmStatic
    fun computeCenteredScrollTarget(
        viewportWidth: Int,
        contentWidth: Int,
        buttonLeft: Int,
        buttonWidth: Int,
    ): Int {
        if (viewportWidth <= 0) return 0
        val maxScroll = maxOf(0, contentWidth - viewportWidth)
        val desired = buttonLeft - (viewportWidth - buttonWidth) / 2
        return desired.coerceIn(0, maxScroll)
    }
}
