// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.widget.Button
import kotlin.math.max
import kotlin.math.min

/**
 * Zero-allocation vector icon button for the TV playback toolbar.
 * Extracted from [KinoPlaybackToolbarController] in Stage 4 for focused modularity.
 */
class KinoModernIconButton(
    private val host: PlaybackControls,
    @JvmField val kind: Int,
) : Button(host.a) {
    @JvmField var iconPadLeft: Int = 0
    @JvmField var iconDrawDiam: Int = 0

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()

    init {
        includeFontPadding = false
        isAllCaps = false
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val modernTv = host.modernTv
        if (!modernTv) {
            super.onDraw(c)
        }
        val cx =
            if (modernTv) {
                scrollX + w * 0.5f
            } else {
                scrollX + iconPadLeft + iconDrawDiam * 0.5f
            }
        val cy = scrollY + h * 0.5f
        val r = if (modernTv) min(w, h) * 0.5f else min(w, h) * 0.46f
        val focused = hasFocus()
        val fg = if (focused) 0xff14161b.toInt() else 0xfff3f6fb.toInt()

        p.reset()
        p.isAntiAlias = true
        p.color = fg
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        val sw = max(1.85f, r * 0.095f)
        when (kind) {
            PlaybackControls.ICON_PLAY_PAUSE -> {
                if (host.a.playing) {
                    p.style = Paint.Style.FILL
                    val bw = r * 0.145f
                    val bh = r * 0.31f
                    val gap = r * 0.10f
                    val cr = bw * 0.5f
                    box.set(cx - gap - bw, cy - bh, cx - gap, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                    box.set(cx + gap, cy - bh, cx + gap + bw, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                } else {
                    // Optically centered cinema play triangle with soft rounded vertices
                    path.reset()
                    path.moveTo(cx - r * 0.16f, cy - r * 0.29f)
                    path.lineTo(cx + r * 0.30f, cy)
                    path.lineTo(cx - r * 0.16f, cy + r * 0.29f)
                    path.close()
                    p.style = Paint.Style.FILL_AND_STROKE
                    p.strokeWidth = max(2.0f, r * 0.095f)
                    c.drawPath(path, p)
                }
            }
            PlaybackControls.ICON_NEXT -> {
                // Sleek play triangle + pill end-stop bar
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = max(1.6f, r * 0.075f)
                path.reset()
                path.moveTo(cx - r * 0.28f, cy - r * 0.24f)
                path.lineTo(cx + r * 0.08f, cy)
                path.lineTo(cx - r * 0.28f, cy + r * 0.24f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                val bw = r * 0.115f
                box.set(cx + r * 0.18f, cy - r * 0.27f, cx + r * 0.18f + bw, cy + r * 0.27f)
                c.drawRoundRect(box, bw * 0.5f, bw * 0.5f, p)
            }
            PlaybackControls.ICON_EPISODES -> {
                // Crisp 2x2 rounded media tile grid (Apple TV Episodes style)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val g = r * 0.07f
                val s = r * 0.27f
                val cr = r * 0.07f
                box.set(cx - g - s, cy - g - s, cx - g, cy - g)
                c.drawRoundRect(box, cr, cr, p)
                box.set(cx + g, cy - g - s, cx + g + s, cy - g)
                c.drawRoundRect(box, cr, cr, p)
                box.set(cx - g - s, cy + g, cx - g, cy + g + s)
                c.drawRoundRect(box, cr, cr, p)
                // Active/current episode tile filled for unmistakable visual rhythm
                p.style = Paint.Style.FILL
                box.set(cx + g, cy + g, cx + g + s, cy + g + s)
                c.drawRoundRect(box, cr, cr, p)
            }
            PlaybackControls.ICON_SUBTITLES -> {
                // Sleek 16:9 cinema frame with balanced caption bars
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.39f, cy - r * 0.27f, cx + r * 0.39f, cy + r * 0.27f)
                c.drawRoundRect(box, r * 0.11f, r * 0.11f, p)
                c.drawLine(cx - r * 0.23f, cy - r * 0.01f, cx + r * 0.08f, cy - r * 0.01f, p)
                c.drawLine(cx + r * 0.18f, cy - r * 0.01f, cx + r * 0.25f, cy - r * 0.01f, p)
                c.drawLine(cx - r * 0.23f, cy + r * 0.13f, cx - r * 0.06f, cy + r * 0.13f, p)
                c.drawLine(cx + r * 0.04f, cy + r * 0.13f, cx + r * 0.25f, cy + r * 0.13f, p)
            }
            PlaybackControls.ICON_AUDIO -> {
                // Solid-body acoustic speaker cone + twin concentric wave arcs
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = max(1.4f, r * 0.065f)
                path.reset()
                path.moveTo(cx - r * 0.35f, cy - r * 0.10f)
                path.lineTo(cx - r * 0.19f, cy - r * 0.10f)
                path.lineTo(cx + r * 0.01f, cy - r * 0.26f)
                path.lineTo(cx + r * 0.01f, cy + r * 0.26f)
                path.lineTo(cx - r * 0.19f, cy + r * 0.10f)
                path.lineTo(cx - r * 0.35f, cy + r * 0.10f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.04f, cy - r * 0.16f, cx + r * 0.22f, cy + r * 0.16f)
                c.drawArc(box, -48f, 96f, false, p)
                box.set(cx + r * 0.03f, cy - r * 0.28f, cx + r * 0.38f, cy + r * 0.28f)
                c.drawArc(box, -50f, 100f, false, p)
            }
            PlaybackControls.ICON_LINES -> {
                // Layered cinema streams / source quality stack (3 sleek isometric planes)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                path.reset()
                path.moveTo(cx, cy - r * 0.34f)
                path.lineTo(cx + r * 0.36f, cy - r * 0.14f)
                path.lineTo(cx, cy + r * 0.05f)
                path.lineTo(cx - r * 0.36f, cy - r * 0.14f)
                path.close()
                c.drawPath(path, p)
                path.reset()
                path.moveTo(cx - r * 0.34f, cy + r * 0.03f)
                path.lineTo(cx, cy + r * 0.21f)
                path.lineTo(cx + r * 0.34f, cy + r * 0.03f)
                c.drawPath(path, p)
                path.reset()
                path.moveTo(cx - r * 0.34f, cy + r * 0.18f)
                path.lineTo(cx, cy + r * 0.36f)
                path.lineTo(cx + r * 0.34f, cy + r * 0.18f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_SPEED -> {
                // Precision speedometer dial with tick accents + tapered needle
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.36f, cy - r * 0.28f, cx + r * 0.36f, cy + r * 0.44f)
                c.drawArc(box, 185f, 170f, false, p)
                c.drawLine(cx, cy - r * 0.27f, cx, cy - r * 0.17f, p)
                c.drawLine(cx - r * 0.25f, cy - r * 0.14f, cx - r * 0.18f, cy - r * 0.08f, p)
                c.drawLine(cx, cy + r * 0.10f, cx + r * 0.22f, cy - r * 0.12f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy + r * 0.10f, r * 0.09f, p)
            }
            PlaybackControls.ICON_SKIP_INTRO -> {
                // Clean Apple TV double-chevron skip-forward >>|
                val active = PlaybackControls.getVideoIntro(host.a, host.site, host.video) > 0
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) fg else 0xffffffff.toInt()) else fg
                path.reset()
                path.moveTo(cx - r * 0.34f, cy - r * 0.21f)
                path.lineTo(cx - r * 0.13f, cy)
                path.lineTo(cx - r * 0.34f, cy + r * 0.21f)
                c.drawPath(path, p)
                path.reset()
                path.moveTo(cx - r * 0.08f, cy - r * 0.21f)
                path.lineTo(cx + r * 0.13f, cy)
                path.lineTo(cx - r * 0.08f, cy + r * 0.21f)
                c.drawPath(path, p)
                c.drawLine(cx + r * 0.30f, cy - r * 0.24f, cx + r * 0.30f, cy + r * 0.24f, p)
            }
            PlaybackControls.ICON_SKIP_OUTRO -> {
                // Clean end-bar skip-outro |>>
                val active = PlaybackControls.getVideoOutro(host.a, host.site, host.video) > 0
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) fg else 0xffffffff.toInt()) else fg
                c.drawLine(cx - r * 0.30f, cy - r * 0.24f, cx - r * 0.30f, cy + r * 0.24f, p)
                path.reset()
                path.moveTo(cx - r * 0.11f, cy - r * 0.21f)
                path.lineTo(cx + r * 0.10f, cy)
                path.lineTo(cx - r * 0.11f, cy + r * 0.21f)
                c.drawPath(path, p)
                path.reset()
                path.moveTo(cx + r * 0.13f, cy - r * 0.21f)
                path.lineTo(cx + r * 0.34f, cy)
                path.lineTo(cx + r * 0.13f, cy + r * 0.21f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_DECODER -> {
                // Sleek silicon IC chip with inner die & symmetrical pins
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(1.65f, r * 0.086f)
                val core = r * 0.25f
                box.set(cx - core, cy - core, cx + core, cy + core)
                c.drawRoundRect(box, r * 0.09f, r * 0.09f, p)
                val inner = r * 0.11f
                box.set(cx - inner, cy - inner, cx + inner, cy + inner)
                c.drawRoundRect(box, r * 0.04f, r * 0.04f, p)
                val pinOut = r * 0.39f
                val pinOff = r * 0.11f
                drawChipPins(c, cx, cy, core, pinOut, -pinOff)
                drawChipPins(c, cx, cy, core, pinOut, pinOff)
            }
            PlaybackControls.ICON_DANMAKU -> {
                // Sleek cinema screen with 3 staggered flowing danmaku streaks
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.39f, cy - r * 0.27f, cx + r * 0.39f, cy + r * 0.27f)
                c.drawRoundRect(box, r * 0.12f, r * 0.12f, p)
                c.drawLine(cx - r * 0.24f, cy - r * 0.12f, cx + r * 0.09f, cy - r * 0.12f, p)
                c.drawLine(cx - r * 0.06f, cy, cx + r * 0.25f, cy, p)
                c.drawLine(cx - r * 0.22f, cy + r * 0.12f, cx + r * 0.03f, cy + r * 0.12f, p)
                if (host.danmuStatus.isFailure()) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) 0x990b0f14.toInt() else 0x99ffffff.toInt()
                    c.drawCircle(cx + r * 0.33f, cy - r * 0.26f, r * 0.105f, p)
                } else if (host.danmaku != null && host.danmaku.enabled && host.danmakuLoaded) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) fg else 0xffffffff.toInt()
                    c.drawCircle(cx + r * 0.33f, cy - r * 0.26f, r * 0.095f, p)
                }
            }
            PlaybackControls.ICON_EPG -> {
                // Refined TV program guide card with header bar & 2 schedule rows
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.36f, cy - r * 0.30f, cx + r * 0.36f, cy + r * 0.30f)
                c.drawRoundRect(box, r * 0.11f, r * 0.11f, p)
                c.drawLine(cx - r * 0.36f, cy - r * 0.10f, cx + r * 0.36f, cy - r * 0.10f, p)
                c.drawLine(cx - r * 0.20f, cy + r * 0.05f, cx + r * 0.21f, cy + r * 0.05f, p)
                c.drawLine(cx - r * 0.20f, cy + r * 0.18f, cx + r * 0.08f, cy + r * 0.18f, p)
            }
            PlaybackControls.ICON_SLEEP_TIMER -> {
                // Sleep crescent moon + delicate timer accent
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.32f, cy - r * 0.32f, cx + r * 0.32f, cy + r * 0.32f)
                c.drawArc(box, 35f, 255f, false, p)
                box.set(cx - r * 0.12f, cy - r * 0.36f, cx + r * 0.38f, cy + r * 0.14f)
                c.drawArc(box, 105f, 155f, false, p)
                if (PlaybackControls.SESSION_SLEEP_TIMER.isActive()) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) fg else 0xffffffff.toInt()
                    c.drawCircle(cx + r * 0.30f, cy - r * 0.28f, r * 0.095f, p)
                }
            }
            PlaybackControls.ICON_ASPECT -> {
                // Clean cinema frame with crisp corner expand brackets
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val hw = r * 0.38f
                val hh = r * 0.27f
                box.set(cx - hw, cy - hh, cx + hw, cy + hh)
                c.drawRoundRect(box, r * 0.09f, r * 0.09f, p)
                val tk = r * 0.13f
                val pad = r * 0.10f
                c.drawLine(cx - hw + pad, cy - hh + pad, cx - hw + pad + tk, cy - hh + pad, p)
                c.drawLine(cx - hw + pad, cy - hh + pad, cx - hw + pad, cy - hh + pad + tk, p)
                c.drawLine(cx + hw - pad, cy + hh - pad, cx + hw - pad - tk, cy + hh - pad, p)
                c.drawLine(cx + hw - pad, cy + hh - pad, cx + hw - pad, cy + hh - pad - tk, p)
            }
            else -> {
                p.style = Paint.Style.FILL
                val dr = max(1.7f, r * 0.082f)
                c.drawCircle(cx - r * 0.25f, cy, dr, p)
                c.drawCircle(cx, cy, dr, p)
                c.drawCircle(cx + r * 0.25f, cy, dr, p)
            }
        }
    }

    private fun drawChipPins(c: Canvas, cx: Float, cy: Float, core: Float, pinOut: Float, off: Float) {
        c.drawLine(cx + off, cy - core, cx + off, cy - pinOut, p)
        c.drawLine(cx + off, cy + core, cx + off, cy + pinOut, p)
        c.drawLine(cx - core, cy + off, cx - pinOut, cy + off, p)
        c.drawLine(cx + core, cy + off, cx + pinOut, cy + off, p)
    }
}
