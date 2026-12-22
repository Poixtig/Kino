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
 * All 15 icons are redrawn in unified neutral monochrome Liquid Glass geometry with
 * distinct silhouettes (Episodes list vs. More, framed Subtitles vs. frameless Danmaku,
 * bidirectional Lines switch, arching Skip Intro/Outro, closed crescent Sleep Timer).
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
        val fg = if (focused) 0xff16161a.toInt() else 0xfff5f5f7.toInt()

        p.reset()
        p.isAntiAlias = true
        p.color = fg
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        val sw = max(1.85f, r * 0.092f)
        when (kind) {
            PlaybackControls.ICON_PLAY_PAUSE -> {
                if (host.a.playing) {
                    p.style = Paint.Style.FILL
                    val bw = r * 0.125f
                    val bh = r * 0.305f
                    val gap = r * 0.10f
                    val cr = bw * 0.5f
                    box.set(cx - gap - bw, cy - bh, cx - gap, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                    box.set(cx + gap, cy - bh, cx + gap + bw, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                } else {
                    path.reset()
                    path.moveTo(cx - r * 0.16f, cy - r * 0.28f)
                    path.lineTo(cx + r * 0.29f, cy)
                    path.lineTo(cx - r * 0.16f, cy + r * 0.28f)
                    path.close()
                    p.style = Paint.Style.FILL_AND_STROKE
                    p.strokeWidth = max(2.0f, r * 0.092f)
                    c.drawPath(path, p)
                }
            }
            PlaybackControls.ICON_NEXT -> {
                // Play triangle + breathing-room vertical end-stop bar
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = max(1.6f, r * 0.072f)
                path.reset()
                path.moveTo(cx - r * 0.28f, cy - r * 0.23f)
                path.lineTo(cx + r * 0.06f, cy)
                path.lineTo(cx - r * 0.28f, cy + r * 0.23f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                val bw = r * 0.11f
                box.set(cx + r * 0.20f, cy - r * 0.26f, cx + r * 0.20f + bw, cy + r * 0.26f)
                c.drawRoundRect(box, bw * 0.5f, bw * 0.5f, p)
            }
            PlaybackControls.ICON_EPISODES -> {
                // Redrawn: left play indicator + 3 horizontal episode list rows
                p.style = Paint.Style.FILL
                path.reset()
                path.moveTo(cx - r * 0.36f, cy - r * 0.29f)
                path.lineTo(cx - r * 0.14f, cy - r * 0.16f)
                path.lineTo(cx - r * 0.36f, cy - r * 0.03f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                c.drawLine(cx - r * 0.03f, cy - r * 0.16f, cx + r * 0.36f, cy - r * 0.16f, p)
                c.drawLine(cx - r * 0.34f, cy + r * 0.05f, cx + r * 0.36f, cy + r * 0.05f, p)
                c.drawLine(cx - r * 0.34f, cy + r * 0.25f, cx + r * 0.16f, cy + r * 0.25f, p)
            }
            PlaybackControls.ICON_SUBTITLES -> {
                // Redrawn: 16:9 cinema frame + 2 rows of solid filled caption pills
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.40f, cy - r * 0.28f, cx + r * 0.40f, cy + r * 0.28f)
                c.drawRoundRect(box, r * 0.12f, r * 0.12f, p)
                p.style = Paint.Style.FILL
                val pillH = max(2.0f, r * 0.088f)
                val pillR = pillH * 0.5f
                box.set(cx - r * 0.26f, cy - r * 0.02f, cx + r * 0.04f, cy - r * 0.02f + pillH)
                c.drawRoundRect(box, pillR, pillR, p)
                box.set(cx + r * 0.13f, cy - r * 0.02f, cx + r * 0.26f, cy - r * 0.02f + pillH)
                c.drawRoundRect(box, pillR, pillR, p)
                box.set(cx - r * 0.26f, cy + r * 0.12f, cx - r * 0.08f, cy + r * 0.12f + pillH)
                c.drawRoundRect(box, pillR, pillR, p)
                box.set(cx + r * 0.01f, cy + r * 0.12f, cx + r * 0.26f, cy + r * 0.12f + pillH)
                c.drawRoundRect(box, pillR, pillR, p)
            }
            PlaybackControls.ICON_AUDIO -> {
                // Solid-body acoustic speaker cone + twin symmetric wave arcs
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = max(1.4f, r * 0.065f)
                path.reset()
                path.moveTo(cx - r * 0.35f, cy - r * 0.11f)
                path.lineTo(cx - r * 0.19f, cy - r * 0.11f)
                path.lineTo(cx + r * 0.01f, cy - r * 0.27f)
                path.lineTo(cx + r * 0.01f, cy + r * 0.27f)
                path.lineTo(cx - r * 0.19f, cy + r * 0.11f)
                path.lineTo(cx - r * 0.35f, cy + r * 0.11f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.03f, cy - r * 0.16f, cx + r * 0.23f, cy + r * 0.16f)
                c.drawArc(box, -48f, 96f, false, p)
                box.set(cx + r * 0.04f, cy - r * 0.28f, cx + r * 0.38f, cy + r * 0.28f)
                c.drawArc(box, -50f, 100f, false, p)
            }
            PlaybackControls.ICON_LINES -> {
                // Redrawn: crisp bidirectional horizontal switch arrows (top -> right, bottom <- left)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val lx = cx - r * 0.33f
                val rx = cx + r * 0.33f
                val ty = cy - r * 0.17f
                val by = cy + r * 0.17f
                val ah = r * 0.14f
                c.drawLine(lx, ty, rx, ty, p)
                path.reset()
                path.moveTo(rx - ah, ty - ah)
                path.lineTo(rx, ty)
                path.lineTo(rx - ah, ty + ah)
                c.drawPath(path, p)
                c.drawLine(rx, by, lx, by, p)
                path.reset()
                path.moveTo(lx + ah, by - ah)
                path.lineTo(lx, by)
                path.lineTo(lx + ah, by + ah)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_SPEED -> {
                // Precision semicircular speedometer dial + ticks + needle + center hub
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.36f, cy - r * 0.26f, cx + r * 0.36f, cy + r * 0.46f)
                c.drawArc(box, 185f, 170f, false, p)
                c.drawLine(cx, cy - r * 0.25f, cx, cy - r * 0.14f, p)
                c.drawLine(cx - r * 0.24f, cy - r * 0.11f, cx - r * 0.17f, cy - r * 0.04f, p)
                c.drawLine(cx, cy + r * 0.12f, cx + r * 0.23f, cy - r * 0.11f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy + r * 0.12f, r * 0.085f, p)
            }
            PlaybackControls.ICON_SKIP_INTRO -> {
                // Redrawn: left intro vertical bar + baseline + arching skip-over arrow
                val active = PlaybackControls.getVideoIntro(host.a, host.site, host.video) > 0
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) fg else 0xffffffff.toInt()) else fg
                val leftX = cx - r * 0.34f
                val rightX = cx + r * 0.34f
                val baseY = cy + r * 0.24f
                c.drawLine(leftX, cy - r * 0.24f, leftX, baseY, p)
                c.drawLine(leftX, baseY, rightX, baseY, p)
                box.set(cx - r * 0.26f, cy - r * 0.25f, cx + r * 0.32f, cy + r * 0.33f)
                c.drawArc(box, 195f, 145f, false, p)
                path.reset()
                path.moveTo(cx + r * 0.18f, cy - r * 0.12f)
                path.lineTo(cx + r * 0.31f, cy + r * 0.01f)
                path.lineTo(cx + r * 0.19f, cy + r * 0.14f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_SKIP_OUTRO -> {
                // Redrawn: right outro vertical bar + baseline + arching skip-to-end arrow
                val active = PlaybackControls.getVideoOutro(host.a, host.site, host.video) > 0
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) fg else 0xffffffff.toInt()) else fg
                val leftX = cx - r * 0.34f
                val rightX = cx + r * 0.34f
                val baseY = cy + r * 0.24f
                c.drawLine(rightX, cy - r * 0.24f, rightX, baseY, p)
                c.drawLine(leftX, baseY, rightX, baseY, p)
                box.set(cx - r * 0.32f, cy - r * 0.25f, cx + r * 0.24f, cy + r * 0.33f)
                c.drawArc(box, 195f, 145f, false, p)
                path.reset()
                path.moveTo(cx + r * 0.11f, cy - r * 0.12f)
                path.lineTo(cx + r * 0.24f, cy + r * 0.01f)
                path.lineTo(cx + r * 0.12f, cy + r * 0.14f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_DECODER -> {
                // Bold silicon IC chip with filled inner die & 8 symmetrical pins
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(1.7f, r * 0.088f)
                val core = r * 0.25f
                box.set(cx - core, cy - core, cx + core, cy + core)
                c.drawRoundRect(box, r * 0.095f, r * 0.095f, p)
                val pinOut = r * 0.39f
                val pinOff = r * 0.11f
                drawChipPins(c, cx, cy, core, pinOut, -pinOff)
                drawChipPins(c, cx, cy, core, pinOut, pinOff)
                p.style = Paint.Style.FILL
                val inner = r * 0.10f
                box.set(cx - inner, cy - inner, cx + inner, cy + inner)
                c.drawRoundRect(box, r * 0.035f, r * 0.035f, p)
            }
            PlaybackControls.ICON_DANMAKU -> {
                // Redrawn: frameless 3 staggered flowing danmaku streaks with leading dots
                val dotR = max(1.6f, r * 0.064f)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - r * 0.33f, cy - r * 0.20f, dotR, p)
                c.drawCircle(cx - r * 0.17f, cy, dotR, p)
                c.drawCircle(cx - r * 0.33f, cy + r * 0.20f, dotR, p)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                c.drawLine(cx - r * 0.19f, cy - r * 0.20f, cx + r * 0.21f, cy - r * 0.20f, p)
                c.drawLine(cx - r * 0.03f, cy, cx + r * 0.36f, cy, p)
                c.drawLine(cx - r * 0.19f, cy + r * 0.20f, cx + r * 0.12f, cy + r * 0.20f, p)
                if (host.danmuStatus.isFailure()) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) 0x990e0e11.toInt() else 0x99ffffff.toInt()
                    c.drawCircle(cx + r * 0.34f, cy - r * 0.27f, r * 0.095f, p)
                } else if (host.danmaku != null && host.danmaku.enabled && host.danmakuLoaded) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) fg else 0xffffffff.toInt()
                    c.drawCircle(cx + r * 0.34f, cy - r * 0.27f, r * 0.09f, p)
                }
            }
            PlaybackControls.ICON_EPG -> {
                // TV program guide card with header bar + left channel column divider + 2 rows
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.38f, cy - r * 0.30f, cx + r * 0.38f, cy + r * 0.30f)
                c.drawRoundRect(box, r * 0.11f, r * 0.11f, p)
                c.drawLine(cx - r * 0.38f, cy - r * 0.10f, cx + r * 0.38f, cy - r * 0.10f, p)
                c.drawLine(cx - r * 0.11f, cy - r * 0.10f, cx - r * 0.11f, cy + r * 0.30f, p)
                c.drawLine(cx + r * 0.02f, cy + r * 0.04f, cx + r * 0.25f, cy + r * 0.04f, p)
                c.drawLine(cx + r * 0.02f, cy + r * 0.18f, cx + r * 0.19f, cy + r * 0.18f, p)
            }
            PlaybackControls.ICON_SLEEP_TIMER -> {
                // Redrawn: smooth closed crescent moon + sparkle star dot
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                path.reset()
                box.set(cx - r * 0.32f, cy - r * 0.32f, cx + r * 0.32f, cy + r * 0.32f)
                path.arcTo(box, 38f, 250f, true)
                path.cubicTo(
                    cx - r * 0.06f, cy - r * 0.14f,
                    cx + r * 0.04f, cy + r * 0.18f,
                    cx + r * 0.25f, cy + r * 0.19f,
                )
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx + r * 0.27f, cy - r * 0.21f, max(1.8f, r * 0.072f), p)
                if (PlaybackControls.SESSION_SLEEP_TIMER.isActive()) {
                    p.color = if (focused) fg else 0xffffffff.toInt()
                    c.drawCircle(cx + r * 0.32f, cy - r * 0.30f, r * 0.088f, p)
                }
            }
            PlaybackControls.ICON_ASPECT -> {
                // Cinema frame with diagonal opposing expand arrows
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val hw = r * 0.39f
                val hh = r * 0.28f
                box.set(cx - hw, cy - hh, cx + hw, cy + hh)
                c.drawRoundRect(box, r * 0.10f, r * 0.10f, p)
                val pad = r * 0.11f
                val tk = r * 0.12f
                val x1 = cx - hw + pad
                val y1 = cy - hh + pad
                c.drawLine(x1, y1, x1 + tk, y1, p)
                c.drawLine(x1, y1, x1, y1 + tk, p)
                c.drawLine(x1 + r * 0.02f, y1 + r * 0.02f, x1 + r * 0.16f, y1 + r * 0.12f, p)
                val x2 = cx + hw - pad
                val y2 = cy + hh - pad
                c.drawLine(x2, y2, x2 - tk, y2, p)
                c.drawLine(x2, y2, x2, y2 - tk, p)
                c.drawLine(x2 - r * 0.02f, y2 - r * 0.02f, x2 - r * 0.16f, y2 - r * 0.12f, p)
            }
            else -> {
                p.style = Paint.Style.FILL
                val dr = max(1.8f, r * 0.084f)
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
