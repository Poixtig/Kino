// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Apple TV+ / Infuse 8 style minimalist vector row icon drawable for all playback secondary menus:
 * - Track & speed selection rows (audio tracks, subtitle tracks, playback speeds): render ONLY a
 *   crisp 2.0dp optical checkmark when active and clean negative space when unselected, preserving
 *   strict vertical column alignment across all rows.
 * - Action rows (preferences, subtitle style/size/search/sync/import, danmaku, lines, episodes,
 *   skip intro/outro, and more-menu tools): render unified 1.85dp rounded monochrome vector icons.
 *
 * Zero allocations during [draw].
 */
class KinoPlayerBubbleIconDrawable @JvmOverloads constructor(
    @Suppress("UNUSED_PARAMETER") a: com.poixtig.kino.core.KinoAppHost,
    context: String?,
    private val checked: Boolean,
    private val rowLabel: String? = null,
) : Drawable() {

    private val contextTag: String = context ?: ""
    private val lowerLabel: String = (rowLabel ?: "").lowercase(Locale.ROOT)
    private val semanticKind: Int = resolveSemanticKind(contextTag, lowerLabel)

    private var focused = false
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val path = Path()

    fun setFocusedState(value: Boolean) {
        if (focused != value) {
            focused = value
            invalidateSelf()
        }
    }

    override fun draw(c: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val s = min(b.width().toFloat(), b.height().toFloat())
        val fg = if (focused) 0xFF14161B.toInt() else 0xF2F5F5F7.toInt()
        val sw = max(1.45f, s * 0.105f)

        p.reset()
        p.isAntiAlias = true
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = fg
        p.style = Paint.Style.STROKE

        // Apple TV+ / Infuse 8 pure optical checkmark for any checked row (track, speed, or option)
        if (checked) {
            p.strokeWidth = max(1.75f, s * 0.125f)
            drawOpticalCheckmark(c, cx, cy, s)
            return
        }

        // Unselected track / speed rows keep clean negative space for effortless vertical scanning
        if (semanticKind == KIND_TRACK_SLOT) {
            return
        }

        p.strokeWidth = sw
        when (semanticKind) {
            KIND_SUB_OFF -> drawSubtitlesFrame(c, cx, cy, s, fg, sw, slashed = true)
            KIND_SUB_ON -> drawSubtitlesFrame(c, cx, cy, s, fg, sw, slashed = false)
            KIND_DANMU_OFF -> drawDanmakuStream(c, cx, cy, s, sw, slashed = true)
            KIND_DANMU_ON -> drawDanmakuStream(c, cx, cy, s, sw, slashed = false)
            KIND_AUDIO_WAVE -> drawAudioWave(c, cx, cy, s, sw)
            KIND_SLIDERS -> drawSliders(c, cx, cy, s, sw)
            KIND_RESIZE -> drawResizeFrame(c, cx, cy, s, sw)
            KIND_PALETTE -> drawPalette(c, cx, cy, s, sw)
            KIND_SEARCH -> drawSearch(c, cx, cy, s, sw)
            KIND_CLOCK -> drawClock(c, cx, cy, s, sw)
            KIND_FOLDER -> drawFolder(c, cx, cy, s, sw)
            KIND_REFRESH -> drawRefresh(c, cx, cy, s, sw)
            KIND_SHIELD -> drawShield(c, cx, cy, s, sw)
            KIND_LINES -> drawLinesSwitch(c, cx, cy, s, sw)
            KIND_EPISODES -> drawEpisodes(c, cx, cy, s, sw)
            KIND_SKIP_INTRO -> drawSkip(c, cx, cy, s, sw, forward = true)
            KIND_SKIP_OUTRO -> drawSkip(c, cx, cy, s, sw, forward = false)
            KIND_DECODER -> drawChip(c, cx, cy, s, sw)
            KIND_ASPECT -> drawAspect(c, cx, cy, s, sw)
            KIND_SLEEP -> drawMoon(c, cx, cy, s, sw)
            KIND_DIAG -> drawPulse(c, cx, cy, s, sw)
            KIND_LOCK -> drawPadlock(c, cx, cy, s, sw)
            else -> drawOpticalGrid(c, cx, cy, s, sw)
        }
    }

    private fun drawOpticalCheckmark(c: Canvas, cx: Float, cy: Float, s: Float) {
        path.reset()
        path.moveTo(cx - s * 0.28f, cy + s * 0.02f)
        path.lineTo(cx - s * 0.07f, cy + s * 0.24f)
        path.lineTo(cx + s * 0.30f, cy - s * 0.22f)
        c.drawPath(path, p)
    }

    private fun drawSubtitlesFrame(
        c: Canvas,
        cx: Float,
        cy: Float,
        s: Float,
        fg: Int,
        sw: Float,
        slashed: Boolean,
    ) {
        val bw = s * 0.42f
        val bh = s * 0.30f
        box.set(cx - bw, cy - bh, cx + bw, cy + bh)
        p.style = Paint.Style.STROKE
        p.strokeWidth = sw
        p.color = fg
        c.drawRoundRect(box, s * 0.11f, s * 0.11f, p)
        c.drawLine(cx - s * 0.24f, cy + s * 0.03f, cx + s * 0.12f, cy + s * 0.03f, p)
        c.drawLine(cx - s * 0.24f, cy + s * 0.15f, cx + s * 0.24f, cy + s * 0.15f, p)
        if (slashed) {
            c.drawLine(cx - s * 0.36f, cy - s * 0.34f, cx + s * 0.36f, cy + s * 0.34f, p)
        }
    }

    private fun drawDanmakuStream(
        c: Canvas,
        cx: Float,
        cy: Float,
        s: Float,
        sw: Float,
        slashed: Boolean,
    ) {
        c.drawLine(cx - s * 0.34f, cy - s * 0.22f, cx + s * 0.20f, cy - s * 0.22f, p)
        c.drawLine(cx - s * 0.18f, cy, cx + s * 0.36f, cy, p)
        c.drawLine(cx - s * 0.34f, cy + s * 0.22f, cx + s * 0.08f, cy + s * 0.22f, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx + s * 0.34f, cy - s * 0.22f, sw * 0.55f, p)
        c.drawCircle(cx - s * 0.32f, cy, sw * 0.55f, p)
        if (slashed) {
            p.style = Paint.Style.STROKE
            c.drawLine(cx - s * 0.36f, cy - s * 0.34f, cx + s * 0.36f, cy + s * 0.34f, p)
        }
    }

    private fun drawAudioWave(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        p.strokeWidth = sw
        c.drawLine(cx - s * 0.30f, cy - s * 0.12f, cx - s * 0.30f, cy + s * 0.12f, p)
        c.drawLine(cx - s * 0.10f, cy - s * 0.28f, cx - s * 0.10f, cy + s * 0.28f, p)
        c.drawLine(cx + s * 0.10f, cy - s * 0.18f, cx + s * 0.10f, cy + s * 0.18f, p)
        c.drawLine(cx + s * 0.30f, cy - s * 0.30f, cx + s * 0.30f, cy + s * 0.30f, p)
    }

    private fun drawSliders(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val y1 = cy - s * 0.17f
        val y2 = cy + s * 0.17f
        c.drawLine(cx - s * 0.36f, y1, cx + s * 0.36f, y1, p)
        c.drawLine(cx - s * 0.36f, y2, cx + s * 0.36f, y2, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx - s * 0.12f, y1, s * 0.10f, p)
        c.drawCircle(cx + s * 0.14f, y2, s * 0.10f, p)
    }

    private fun drawResizeFrame(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val d = s * 0.34f
        val arm = s * 0.16f
        path.reset()
        path.moveTo(cx - d, cy - d + arm)
        path.lineTo(cx - d, cy - d)
        path.lineTo(cx - d + arm, cy - d)
        path.moveTo(cx + d - arm, cy + d)
        path.lineTo(cx + d, cy + d)
        path.lineTo(cx + d, cy + d - arm)
        c.drawPath(path, p)
        c.drawLine(cx - s * 0.18f, cy + s * 0.08f, cx + s * 0.18f, cy + s * 0.08f, p)
    }

    private fun drawPalette(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        c.drawCircle(cx, cy, s * 0.34f, p)
        p.style = Paint.Style.FILL
        c.drawCircle(cx - s * 0.13f, cy - s * 0.08f, sw * 0.60f, p)
        c.drawCircle(cx + s * 0.05f, cy - s * 0.14f, sw * 0.60f, p)
        c.drawCircle(cx + s * 0.14f, cy + s * 0.04f, sw * 0.60f, p)
    }

    private fun drawSearch(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val r = s * 0.24f
        val ox = cx - s * 0.06f
        val oy = cy - s * 0.06f
        c.drawCircle(ox, oy, r, p)
        c.drawLine(ox + r * 0.72f, oy + r * 0.72f, cx + s * 0.34f, cy + s * 0.34f, p)
    }

    private fun drawClock(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        c.drawCircle(cx, cy, s * 0.34f, p)
        c.drawLine(cx, cy, cx, cy - s * 0.18f, p)
        c.drawLine(cx, cy, cx + s * 0.15f, cy + s * 0.08f, p)
    }

    private fun drawFolder(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        path.reset()
        path.moveTo(cx - s * 0.36f, cy - s * 0.24f)
        path.lineTo(cx - s * 0.08f, cy - s * 0.24f)
        path.lineTo(cx + s * 0.02f, cy - s * 0.12f)
        path.lineTo(cx + s * 0.36f, cy - s * 0.12f)
        path.lineTo(cx + s * 0.36f, cy + s * 0.26f)
        path.lineTo(cx - s * 0.36f, cy + s * 0.26f)
        path.close()
        c.drawPath(path, p)
    }

    private fun drawRefresh(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val r = s * 0.30f
        box.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(box, -60f, 270f, false, p)
        path.reset()
        path.moveTo(cx + s * 0.04f, cy - s * 0.36f)
        path.lineTo(cx + s * 0.22f, cy - s * 0.24f)
        path.lineTo(cx + s * 0.06f, cy - s * 0.12f)
        c.drawPath(path, p)
    }

    private fun drawShield(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        path.reset()
        path.moveTo(cx, cy - s * 0.36f)
        path.lineTo(cx + s * 0.30f, cy - s * 0.22f)
        path.lineTo(cx + s * 0.26f, cy + s * 0.10f)
        path.quadTo(cx + s * 0.14f, cy + s * 0.28f, cx, cy + s * 0.36f)
        path.quadTo(cx - s * 0.14f, cy + s * 0.28f, cx - s * 0.26f, cy + s * 0.10f)
        path.lineTo(cx - s * 0.30f, cy - s * 0.22f)
        path.close()
        c.drawPath(path, p)
    }

    private fun drawLinesSwitch(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val y1 = cy - s * 0.14f
        val y2 = cy + s * 0.14f
        c.drawLine(cx - s * 0.30f, y1, cx + s * 0.30f, y1, p)
        path.reset()
        path.moveTo(cx + s * 0.16f, y1 - s * 0.13f)
        path.lineTo(cx + s * 0.30f, y1)
        path.lineTo(cx + s * 0.16f, y1 + s * 0.13f)
        c.drawPath(path, p)

        c.drawLine(cx + s * 0.30f, y2, cx - s * 0.30f, y2, p)
        path.reset()
        path.moveTo(cx - s * 0.16f, y2 - s * 0.13f)
        path.lineTo(cx - s * 0.30f, y2)
        path.lineTo(cx - s * 0.16f, y2 + s * 0.13f)
        c.drawPath(path, p)
    }

    private fun drawEpisodes(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        p.style = Paint.Style.FILL
        path.reset()
        path.moveTo(cx - s * 0.34f, cy - s * 0.26f)
        path.lineTo(cx - s * 0.14f, cy - s * 0.14f)
        path.lineTo(cx - s * 0.34f, cy - s * 0.02f)
        path.close()
        c.drawPath(path, p)
        p.style = Paint.Style.STROKE
        c.drawLine(cx - s * 0.02f, cy - s * 0.14f, cx + s * 0.34f, cy - s * 0.14f, p)
        c.drawLine(cx - s * 0.32f, cy + s * 0.06f, cx + s * 0.34f, cy + s * 0.06f, p)
        c.drawLine(cx - s * 0.32f, cy + s * 0.24f, cx + s * 0.16f, cy + s * 0.24f, p)
    }

    private fun drawSkip(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float, forward: Boolean) {
        val dir = if (forward) 1f else -1f
        val barX = cx + dir * s * 0.30f
        c.drawLine(barX, cy - s * 0.26f, barX, cy + s * 0.26f, p)
        path.reset()
        path.moveTo(cx - dir * s * 0.30f, cy + s * 0.14f)
        path.quadTo(cx, cy - s * 0.34f, cx + dir * s * 0.18f, cy - s * 0.04f)
        c.drawPath(path, p)
        path.reset()
        path.moveTo(cx + dir * s * 0.05f, cy - s * 0.14f)
        path.lineTo(cx + dir * s * 0.19f, cy - s * 0.02f)
        path.lineTo(cx + dir * s * 0.05f, cy + s * 0.08f)
        c.drawPath(path, p)
    }

    private fun drawChip(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val d = s * 0.24f
        box.set(cx - d, cy - d, cx + d, cy + d)
        c.drawRoundRect(box, s * 0.07f, s * 0.07f, p)
        c.drawLine(cx - s * 0.10f, cy - d, cx - s * 0.10f, cy - s * 0.36f, p)
        c.drawLine(cx + s * 0.10f, cy - d, cx + s * 0.10f, cy - s * 0.36f, p)
        c.drawLine(cx - s * 0.10f, cy + d, cx - s * 0.10f, cy + s * 0.36f, p)
        c.drawLine(cx + s * 0.10f, cy + d, cx + s * 0.10f, cy + s * 0.36f, p)
    }

    private fun drawAspect(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val bw = s * 0.38f
        val bh = s * 0.26f
        box.set(cx - bw, cy - bh, cx + bw, cy + bh)
        c.drawRoundRect(box, s * 0.09f, s * 0.09f, p)
        c.drawLine(cx - s * 0.18f, cy, cx + s * 0.18f, cy, p)
    }

    private fun drawMoon(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val r = s * 0.30f
        box.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(box, 35f, 250f, false, p)
    }

    private fun drawPulse(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        path.reset()
        path.moveTo(cx - s * 0.36f, cy)
        path.lineTo(cx - s * 0.16f, cy)
        path.lineTo(cx - s * 0.06f, cy - s * 0.24f)
        path.lineTo(cx + s * 0.08f, cy + s * 0.22f)
        path.lineTo(cx + s * 0.18f, cy)
        path.lineTo(cx + s * 0.36f, cy)
        c.drawPath(path, p)
    }

    private fun drawPadlock(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        box.set(cx - s * 0.26f, cy - s * 0.02f, cx + s * 0.26f, cy + s * 0.32f)
        c.drawRoundRect(box, s * 0.08f, s * 0.08f, p)
        box.set(cx - s * 0.16f, cy - s * 0.30f, cx + s * 0.16f, cy + s * 0.02f)
        c.drawArc(box, 180f, 180f, false, p)
    }

    private fun drawOpticalGrid(c: Canvas, cx: Float, cy: Float, s: Float, sw: Float) {
        val g = s * 0.18f
        val r = s * 0.11f
        box.set(cx - g - r, cy - g - r, cx - g + r, cy - g + r)
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, p)
        box.set(cx + g - r, cy - g - r, cx + g + r, cy - g + r)
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, p)
        box.set(cx - g - r, cy + g - r, cx - g + r, cy + g + r)
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, p)
        box.set(cx + g - r, cy + g - r, cx + g + r, cy + g + r)
        c.drawRoundRect(box, s * 0.05f, s * 0.05f, p)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private const val KIND_GRID = 0
        private const val KIND_TRACK_SLOT = 1
        private const val KIND_SUB_OFF = 2
        private const val KIND_SUB_ON = 3
        private const val KIND_DANMU_OFF = 4
        private const val KIND_DANMU_ON = 5
        private const val KIND_AUDIO_WAVE = 6
        private const val KIND_SLIDERS = 7
        private const val KIND_RESIZE = 8
        private const val KIND_PALETTE = 9
        private const val KIND_SEARCH = 10
        private const val KIND_CLOCK = 11
        private const val KIND_FOLDER = 12
        private const val KIND_REFRESH = 13
        private const val KIND_SHIELD = 14
        private const val KIND_LINES = 15
        private const val KIND_EPISODES = 16
        private const val KIND_SKIP_INTRO = 17
        private const val KIND_SKIP_OUTRO = 18
        private const val KIND_DECODER = 19
        private const val KIND_ASPECT = 20
        private const val KIND_SLEEP = 21
        private const val KIND_DIAG = 22
        private const val KIND_LOCK = 23

        private fun resolveSemanticKind(contextTag: String, lower: String): Int {
            // Speed picker: Apple TV+ / Infuse clean checkmark-only selection column
            if (contextTag == "speed") {
                return KIND_TRACK_SLOT
            }

            // Subtitle menu: crisp action icons for tools, clean checkmark slot for subtitle tracks
            if (contextTag == "subtitles" || contextTag == "tracks") {
                return when {
                    lower.contains("关闭") -> KIND_SUB_OFF
                    lower.contains("外观") || lower.contains("排版") -> KIND_SLIDERS
                    lower.contains("大小") || lower.contains("位置") -> KIND_RESIZE
                    lower.contains("颜色") || lower.contains("样式") -> KIND_PALETTE
                    lower.contains("搜索") || lower.contains("扫码") -> KIND_SEARCH
                    lower.contains("时间轴") || lower.contains("延迟") -> KIND_CLOCK
                    lower.contains("导入") || lower.contains("本地") -> KIND_FOLDER
                    lower.contains("设置") || lower.contains("偏好") -> KIND_SLIDERS
                    else -> KIND_TRACK_SLOT
                }
            }

            // Audio track menu: crisp action icons for preferences/sync, clean checkmark slot for tracks
            if (contextTag == "audio-tracks") {
                return when {
                    lower.contains("策略") || lower.contains("偏好") || lower.contains("设置") -> KIND_SLIDERS
                    lower.contains("解码") || lower.contains("兼容") -> KIND_DECODER
                    lower.contains("同步") || lower.contains("延迟") -> KIND_CLOCK
                    lower.contains("直通") || lower.contains("声道") -> KIND_AUDIO_WAVE
                    else -> KIND_TRACK_SLOT
                }
            }

            // Danmaku actions
            if (contextTag == "danmaku") {
                return when {
                    lower.contains("关闭") || lower.contains("隐藏") -> KIND_DANMU_OFF
                    lower.contains("设置") || lower.contains("样式") || lower.contains("密度") -> KIND_SLIDERS
                    lower.contains("搜索") || lower.contains("绑定") || lower.contains("匹配") -> KIND_SEARCH
                    lower.contains("刷新") || lower.contains("重载") -> KIND_REFRESH
                    lower.contains("屏蔽") || lower.contains("过滤") -> KIND_SHIELD
                    lower.contains("时间") || lower.contains("偏移") -> KIND_CLOCK
                    else -> KIND_DANMU_ON
                }
            }

            // Known contexts
            when (contextTag) {
                "lines" -> return KIND_LINES
                "episodes" -> return KIND_EPISODES
                "skip-intro-tool" -> return KIND_SKIP_INTRO
                "skip-outro-tool" -> return KIND_SKIP_OUTRO
            }

            // Semantic matching for More menu & generic menus
            return when {
                lower.contains("片头") -> KIND_SKIP_INTRO
                lower.contains("片尾") -> KIND_SKIP_OUTRO
                lower.contains("字幕") -> if (lower.contains("关")) KIND_SUB_OFF else KIND_SUB_ON
                lower.contains("弹幕") -> if (lower.contains("关")) KIND_DANMU_OFF else KIND_DANMU_ON
                lower.contains("音轨") || lower.contains("音频") || lower.contains("直通") || lower.contains("声道") -> KIND_AUDIO_WAVE
                lower.contains("解码") || lower.contains("内核") || lower.contains("硬解") || lower.contains("软解") || lower.contains("mpv") || lower.contains("media3") -> KIND_DECODER
                lower.contains("比例") || lower.contains("画面") || lower.contains("铺满") || lower.contains("缩放") -> KIND_ASPECT
                lower.contains("定时") || lower.contains("睡眠") -> KIND_SLEEP
                lower.contains("诊断") || lower.contains("统计") || lower.contains("信息") || lower.contains("帧率") -> KIND_DIAG
                lower.contains("同步") || lower.contains("延迟") || lower.contains("时间") -> KIND_CLOCK
                lower.contains("锁定") || lower.contains("锁屏") -> KIND_LOCK
                lower.contains("线路") || lower.contains("换源") || lower.contains("切换") -> KIND_LINES
                lower.contains("选集") || lower.contains("剧集") -> KIND_EPISODES
                lower.contains("搜索") -> KIND_SEARCH
                lower.contains("刷新") -> KIND_REFRESH
                else -> KIND_GRID
            }
        }
    }
}
