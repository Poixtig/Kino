// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.danmu

import com.poixtig.kino.*

import com.poixtig.kino.DanmuProvider.BlockFilter
import com.poixtig.kino.DanmuSettingsPanel.DanmuConfig
import java.util.Collections
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure formatting, preset-copy, clamping, and block-rule sanitization logic
 * extracted from [DanmuSettingsPanel].
 */
internal object KinoDanmuSettingsFormattingAndClamps {

    @JvmStatic
    fun rowPresets(isTv: Boolean): IntArray {
        val src = if (isTv) DanmuSettingsPanel.TV_ROW_PRESETS else DanmuSettingsPanel.MOBILE_ROW_PRESETS
        return src.copyOf()
    }

    @JvmStatic
    fun fontSizePresets(isTv: Boolean): FloatArray {
        val src = if (isTv) DanmuSettingsPanel.TV_FONT_PRESETS else DanmuSettingsPanel.MOBILE_FONT_PRESETS
        return src.copyOf()
    }

    @JvmStatic
    fun opacityPresets(): FloatArray = DanmuSettingsPanel.OPACITY_PRESETS.copyOf()

    @JvmStatic
    fun resetDisplayDefaults(current: DanmuConfig?): DanmuConfig {
        if (current == null) return DanmuConfig.defaults(false)
        val def = DanmuConfig.defaults(current.tvProfile)
        val b = current.toBuilder()
        b.opacity = def.opacity
        b.displayArea = def.displayArea
        b.fontSizeSp = def.fontSizeSp
        b.speedMultiplier = def.speedMultiplier
        b.timeOffsetMs = def.timeOffsetMs
        b.showScroll = def.showScroll
        b.showTop = def.showTop
        b.showBottom = def.showBottom
        b.maxRows = def.maxRows
        return b.build()
    }

    @JvmStatic
    fun formatAreaShort(area: Float): String {
        val snapped = snapArea(area)
        val opts = DanmuSettingsPanel.AREA_OPTIONS
        val labels = DanmuSettingsPanel.AREA_PRESET_LABELS
        val limit = minOf(opts.size, labels.size)
        for (i in 0 until limit) {
            if (abs(snapped - opts[i]) < 0.01f) {
                return labels[i]
            }
        }
        return "${(snapped * 100f).roundToInt()}%"
    }

    @JvmStatic
    fun formatSpeedShort(mult: Float): String {
        val snapped = snapSpeed(mult)
        if (abs(snapped - 1.0f) < 0.01f) return "1.0x"
        if (abs(snapped - 1.5f) < 0.01f) return "1.5x"
        return String.format(Locale.US, "%.2fx", snapped)
    }

    @JvmStatic
    fun formatOffsetShort(offsetMs: Long): String {
        if (offsetMs == 0L) return "0.0s"
        return String.format(Locale.US, "%+.1fs", offsetMs / 1000.0)
    }

    @JvmStatic
    fun formatCompactStatus(config: DanmuConfig?): String {
        if (config == null) return ""
        return "${config.maxRows}行 · ${config.fontSizeSp.roundToInt()}sp · ${formatSpeedShort(config.speedMultiplier)} · ${formatAreaShort(config.displayArea)}"
    }

    @JvmStatic
    fun formatConfigSummary(config: DanmuConfig?): String {
        if (config == null) return "已关闭"
        val serverCount = config.createProvider().configuredOrigins.size
        val sb = StringBuilder()
        sb.append(if (config.enabled) "已开启" else "已关闭")
        sb.append(" · ").append(formatCompactStatus(config))
        if (serverCount > 0) {
            sb.append(" · ").append(serverCount).append("个源")
        }
        return sb.toString()
    }

    @JvmStatic
    fun clampOpacity(value: Float): Float {
        val clamped = value.coerceIn(0.20f, 1.00f)
        return (clamped * 20f).roundToInt() / 20f
    }

    @JvmStatic
    fun snapArea(value: Float): Float {
        var best = DanmuSettingsPanel.AREA_OPTIONS[1]
        var bestDiff = Float.MAX_VALUE
        for (opt in DanmuSettingsPanel.AREA_OPTIONS) {
            val diff = abs(opt - value)
            if (diff < bestDiff) {
                bestDiff = diff
                best = opt
            }
        }
        return best
    }

    @JvmStatic
    fun clampFontSize(sp: Float, isTv: Boolean): Float {
        val min = if (isTv) 18f else 14f
        val max = if (isTv) 36f else 32f
        return sp.roundToInt().toFloat().coerceIn(min, max)
    }

    @JvmStatic
    fun snapSpeed(value: Float): Float {
        var best = DanmuSettingsPanel.SPEED_OPTIONS[1]
        var bestDiff = Float.MAX_VALUE
        for (opt in DanmuSettingsPanel.SPEED_OPTIONS) {
            val diff = abs(opt - value)
            if (diff < bestDiff) {
                bestDiff = diff
                best = opt
            }
        }
        return best
    }

    @JvmStatic
    fun clampTimeOffsetMs(offsetMs: Long): Long {
        val clamped = offsetMs.coerceIn(-30000L, 30000L)
        return (clamped / 500.0).roundToLong() * 500L
    }

    @JvmStatic
    fun clampMaxRows(rows: Int, isTv: Boolean): Int {
        val cap = if (isTv) 8 else 14
        return rows.coerceIn(2, cap)
    }

    @JvmStatic
    fun sanitizeBlockRules(rawRules: List<String>?): List<String> {
        if (rawRules == null || rawRules.isEmpty()) return Collections.emptyList()
        val out = ArrayList<String>()
        for (rule in rawRules) {
            if (out.size >= BlockFilter.MAX_RULES) break
            val trimmed = rule.trim()
            if (trimmed.isEmpty()) continue
            if (BlockFilter.validateRule(trimmed).valid && !out.contains(trimmed)) {
                out.add(trimmed)
            }
        }
        return Collections.unmodifiableList(out)
    }

    @JvmStatic
    fun formatRulesSummary(rules: List<String>): String {
        if (rules.isEmpty()) return "暂无屏蔽规则，添加后即时过滤匹配弹幕"
        val sb = StringBuilder("已生效：")
        val shown = minOf(6, rules.size)
        for (i in 0 until shown) {
            if (i > 0) sb.append("、")
            sb.append(rules[i])
        }
        if (rules.size > shown) {
            sb.append(" 等 ").append(rules.size).append(" 条")
        }
        return sb.toString()
    }
}
