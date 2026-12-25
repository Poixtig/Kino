// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure Android TV build: mobile shell navigation & pages stripped; shared Liquid Glass UI
 * components (bindCardTouchFeedback, IosSwitchView, SettingIconView)
 * remain intact for TV Settings/Update screens.
 */
internal object MobileShell {
    @JvmStatic
    fun bindCardTouchFeedback(
        a: com.poixtig.kino.core.KinoAppHost,
        card: View?,
        normalBg: Drawable?,
        pressedBg: Drawable?
    ) {
        if (card == null) return
        card.setOnTouchListener { v, ev ->
            val act = ev.actionMasked
            if (act == MotionEvent.ACTION_DOWN) {
                if (pressedBg != null) v.background = pressedBg
                if (!a.isReducedMotion) {
                    v.animate().cancel()
                    v.animate().scaleX(0.986f).scaleY(0.986f).setDuration(80L).start()
                }
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                if (normalBg != null) v.background = normalBg
                if (!a.isReducedMotion) {
                    v.animate().cancel()
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }
            }
            false
        }
    }

    /** iOS-style capsule toggle switch (`50dp × 30dp`, emerald/iOS-green track + sliding white thumb). */
    internal class IosSwitchView(
        private val a: com.poixtig.kino.core.KinoAppHost,
        initialChecked: Boolean
    ) : View(a.asActivity()) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var checked = initialChecked
        private var progress = if (initialChecked) 1f else 0f
        private var animator: ValueAnimator? = null
        private val trackRect = RectF()
        private val strokeRect = RectF()

        init {
            isClickable = false
            isFocusable = false
        }

        private fun dp(v: Float): Float = a.dpPx(v).toFloat()

        fun isChecked(): Boolean = checked

        fun setChecked(next: Boolean, animate: Boolean) {
            checked = next
            val target = if (next) 1f else 0f
            animator?.cancel()
            animator = null
            if (!animate || abs(progress - target) < 0.01f) {
                progress = target
                invalidate()
                return
            }
            val anim = ValueAnimator.ofFloat(progress, target).apply {
                duration = 160L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    progress = it.animatedValue as Float
                    invalidate()
                }
            }
            animator = anim
            anim.start()
        }

        override fun onDetachedFromWindow() {
            animator?.cancel()
            animator = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val radius = h / 2f
            val trackColor = blendColor(0x44585862, 0x7AFFFFFF, progress)
            paint.style = Paint.Style.FILL
            paint.color = trackColor
            trackRect.set(0f, 0f, w, h)
            c.drawRoundRect(trackRect, radius, radius, paint)

            if (progress < 0.95f) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = max(1f, dp(0.8f))
                paint.color = blendColor(0x2effffff, 0x00ffffff, progress)
                val inset = paint.strokeWidth / 2f
                strokeRect.set(inset, inset, w - inset, h - inset)
                c.drawRoundRect(strokeRect, radius, radius, paint)
            }

            val pad = dp(2f)
            val thumbRadius = (h - pad * 2f) / 2f
            val minCx = pad + thumbRadius
            val maxCx = w - pad - thumbRadius
            val cx = minCx + (maxCx - minCx) * progress
            val cy = h / 2f

            paint.style = Paint.Style.FILL
            paint.color = 0x33000000
            c.drawCircle(cx, cy + dp(0.8f), thumbRadius, paint)

            paint.color = Color.WHITE
            c.drawCircle(cx, cy, thumbRadius, paint)
        }

        companion object {
            private fun blendColor(c1: Int, c2: Int, ratio: Float): Int {
                val r = max(0f, min(1f, ratio))
                val a1 = (c1 ushr 24) and 0xff
                val r1 = (c1 shr 16) and 0xff
                val g1 = (c1 shr 8) and 0xff
                val b1 = c1 and 0xff
                val a2 = (c2 ushr 24) and 0xff
                val r2 = (c2 shr 16) and 0xff
                val g2 = (c2 shr 8) and 0xff
                val b2 = c2 and 0xff
                val oa = (a1 + (a2 - a1) * r).roundToInt()
                val or = (r1 + (r2 - r1) * r).roundToInt()
                val og = (g1 + (g2 - g1) * r).roundToInt()
                val ob = (b1 + (b2 - b1) * r).roundToInt()
                return (oa shl 24) or (or shl 16) or (og shl 8) or ob
            }
        }
    }

    /**
     * Semantic vector icon badge for Settings cards (`38dp × 38dp` rounded-square tinted badge +
     * bespoke vector glyph per setting item).
     */
    internal class SettingIconView(
        private val a: com.poixtig.kino.core.KinoAppHost,
        private val kind: Int
    ) : View(a.asActivity()) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var focusProgress = 0f
        private val tmpRect = RectF()
        private val tmpPath = Path()
        private val tmpPath2 = Path()

        private fun dp(v: Float): Float = a.dpPx(v).toFloat()

        fun setFocusProgress(p: Float) {
            val clamped = max(0f, min(1f, p))
            if (abs(clamped - focusProgress) > 0.004f) {
                focusProgress = clamped
                invalidate()
            }
        }

        fun iconKind(): Int = kind

        private fun rect(left: Float, top: Float, right: Float, bottom: Float): RectF {
            tmpRect.set(left, top, right, bottom)
            return tmpRect
        }

        private fun path1(): Path {
            tmpPath.rewind()
            return tmpPath
        }

        private fun path2(): Path {
            tmpPath2.rewind()
            return tmpPath2
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w / 2f
            val cy = h / 2f
            // Unified Apple tvOS frost-white monochrome glass squircle (adapts cleanly to focused white pill)
            val badgeBg = FocusMotion.lerpColor(0x1affffff, 0x14101013, focusProgress)
            val badgeBorder = FocusMotion.lerpColor(0x28ffffff, 0x24101013, focusProgress)
            val strokeColor = FocusMotion.lerpColor(0xfff5f5f7.toInt(), 0xff101013.toInt(), focusProgress)
            paint.style = Paint.Style.FILL
            paint.color = badgeBg
            val r10 = dp(10f)
            c.drawRoundRect(rect(0.5f, 0.5f, w - 0.5f, h - 0.5f), r10, r10, paint)
            paint.style = Paint.Style.STROKE
            paint.color = badgeBorder
            paint.strokeWidth = max(1f, dp(1f))
            c.drawRoundRect(rect(0.5f, 0.5f, w - 0.5f, h - 0.5f), r10, r10, paint)

            paint.style = Paint.Style.STROKE
            paint.color = strokeColor
            paint.strokeWidth = dp(1.75f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND

            when (kind) {
                ICON_SOURCES -> {
                    val top = path1()
                    top.moveTo(cx, cy - dp(8f))
                    top.lineTo(cx + dp(8f), cy - dp(3.2f))
                    top.lineTo(cx, cy + dp(1.6f))
                    top.lineTo(cx - dp(8f), cy - dp(3.2f))
                    top.close()
                    c.drawPath(top, paint)
                    c.drawLine(cx - dp(8f), cy + dp(0.8f), cx, cy + dp(5.2f), paint)
                    c.drawLine(cx + dp(8f), cy + dp(0.8f), cx, cy + dp(5.2f), paint)
                    c.drawLine(cx - dp(8f), cy + dp(4.4f), cx, cy + dp(8.8f), paint)
                    c.drawLine(cx + dp(8f), cy + dp(4.4f), cx, cy + dp(8.8f), paint)
                }
                ICON_NETDISK -> {
                    val base = rect(cx - dp(8.2f), cy - dp(1.5f), cx + dp(8.2f), cy + dp(6.8f))
                    c.drawRoundRect(base, dp(4.2f), dp(4.2f), paint)
                    c.drawArc(
                        rect(cx - dp(5.2f), cy - dp(7.5f), cx + dp(5.2f), cy + dp(2.5f)),
                        185f,
                        170f,
                        false,
                        paint
                    )
                    c.drawLine(cx, cy + dp(4.2f), cx, cy - dp(1.2f), paint)
                    c.drawLine(cx - dp(2.3f), cy + dp(1f), cx, cy - dp(1.4f), paint)
                    c.drawLine(cx + dp(2.3f), cy + dp(1f), cx, cy - dp(1.4f), paint)
                }
                ICON_PLAYBACK -> {
                    val scr = rect(cx - dp(8.5f), cy - dp(6.5f), cx + dp(8.5f), cy + dp(6.5f))
                    c.drawRoundRect(scr, dp(2.8f), dp(2.8f), paint)
                    paint.style = Paint.Style.FILL
                    val tri = path1()
                    tri.moveTo(cx - dp(2.2f), cy - dp(3.2f))
                    tri.lineTo(cx + dp(3.4f), cy)
                    tri.lineTo(cx - dp(2.2f), cy + dp(3.2f))
                    tri.close()
                    c.drawPath(tri, paint)
                }
                ICON_APPEARANCE -> {
                    val x1 = cx - dp(8f)
                    val x2 = cx + dp(8f)
                    c.drawLine(x1, cy - dp(4.5f), x2, cy - dp(4.5f), paint)
                    c.drawLine(x1, cy + dp(4.5f), x2, cy + dp(4.5f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx - dp(2.8f), cy - dp(4.5f), dp(2.4f), paint)
                    c.drawCircle(cx + dp(2.8f), cy + dp(4.5f), dp(2.4f), paint)
                }
                ICON_CLIPBOARD -> {
                    val board = rect(cx - dp(6.8f), cy - dp(6.2f), cx + dp(6.8f), cy + dp(8.2f))
                    c.drawRoundRect(board, dp(2.2f), dp(2.2f), paint)
                    val clip = rect(cx - dp(3.2f), cy - dp(8.4f), cx + dp(3.2f), cy - dp(4.8f))
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(clip, dp(1.4f), dp(1.4f), paint)
                    paint.style = Paint.Style.STROKE
                    c.drawLine(cx - dp(3.6f), cy - dp(0.8f), cx + dp(3.6f), cy - dp(0.8f), paint)
                    c.drawLine(cx - dp(3.6f), cy + dp(3.4f), cx + dp(2.2f), cy + dp(3.4f), paint)
                }
                ICON_LINK_CODE -> {
                    c.drawLine(cx - dp(3.8f), cy - dp(4.5f), cx - dp(8.2f), cy, paint)
                    c.drawLine(cx - dp(8.2f), cy, cx - dp(3.8f), cy + dp(4.5f), paint)
                    c.drawLine(cx + dp(3.8f), cy - dp(4.5f), cx + dp(8.2f), cy, paint)
                    c.drawLine(cx + dp(8.2f), cy, cx + dp(3.8f), cy + dp(4.5f), paint)
                    c.drawLine(cx + dp(1.8f), cy - dp(6.2f), cx - dp(1.8f), cy + dp(6.2f), paint)
                }
                ICON_FOLDER_FILE -> {
                    val folder = path1()
                    folder.moveTo(cx - dp(8.2f), cy - dp(6.6f))
                    folder.lineTo(cx - dp(2.2f), cy - dp(6.6f))
                    folder.lineTo(cx + dp(0.2f), cy - dp(4.2f))
                    folder.lineTo(cx + dp(8.2f), cy - dp(4.2f))
                    folder.lineTo(cx + dp(8.2f), cy + dp(7f))
                    folder.lineTo(cx - dp(8.2f), cy + dp(7f))
                    folder.close()
                    c.drawPath(folder, paint)
                    c.drawCircle(cx, cy + dp(1.4f), dp(1.9f), paint)
                }
                ICON_LIVE_TV -> {
                    val tv = rect(cx - dp(8f), cy - dp(3.8f), cx + dp(8f), cy + dp(7.5f))
                    c.drawRoundRect(tv, dp(2.4f), dp(2.4f), paint)
                    c.drawLine(cx - dp(4.5f), cy - dp(8.5f), cx, cy - dp(3.8f), paint)
                    c.drawLine(cx + dp(4.5f), cy - dp(8.5f), cx, cy - dp(3.8f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy + dp(1.8f), dp(2f), paint)
                }
                ICON_SWITCH_SOURCE -> {
                    val lx = cx - dp(7.5f)
                    val rx = cx + dp(7.5f)
                    val ty = cy - dp(3.5f)
                    val by = cy + dp(3.5f)
                    c.drawLine(lx, ty, rx, ty, paint)
                    c.drawLine(rx - dp(3f), ty - dp(2.6f), rx, ty, paint)
                    c.drawLine(rx - dp(3f), ty + dp(2.6f), rx, ty, paint)
                    c.drawLine(rx, by, lx, by, paint)
                    c.drawLine(lx + dp(3f), by - dp(2.6f), lx, by, paint)
                    c.drawLine(lx + dp(3f), by + dp(2.6f), lx, by, paint)
                }
                ICON_PLUGIN_EXT -> {
                    // Jigsaw puzzle piece (top & right tabs)
                    c.drawRoundRect(rect(cx - dp(6.8f), cy - dp(3.8f), cx + dp(3.8f), cy + dp(6.8f)), dp(2.2f), dp(2.2f), paint)
                    c.drawArc(rect(cx - dp(3.8f), cy - dp(8.2f), cx + dp(0.8f), cy - dp(3.6f)), 180f, 180f, false, paint)
                    c.drawArc(rect(cx + dp(3.6f), cy - dp(0.8f), cx + dp(8.2f), cy + dp(3.8f)), -90f, 180f, false, paint)
                }
                ICON_ENGINE_CORE -> {
                    c.drawCircle(cx, cy, dp(8.5f), paint)
                    paint.style = Paint.Style.FILL
                    val tri = path1()
                    tri.moveTo(cx - dp(2.2f), cy - dp(3.4f))
                    tri.lineTo(cx + dp(3.6f), cy)
                    tri.lineTo(cx - dp(2.2f), cy + dp(3.4f))
                    tri.close()
                    c.drawPath(tri, paint)
                }
                ICON_DECODER_CHIP -> {
                    val chip = rect(cx - dp(5.5f), cy - dp(5.5f), cx + dp(5.5f), cy + dp(5.5f))
                    c.drawRoundRect(chip, dp(1.8f), dp(1.8f), paint)
                    val p = dp(2.4f)
                    val inner = dp(5.5f)
                    val outer = dp(8.5f)
                    c.drawLine(cx - p, cy - outer, cx - p, cy - inner, paint)
                    c.drawLine(cx + p, cy - outer, cx + p, cy - inner, paint)
                    c.drawLine(cx - p, cy + inner, cx - p, cy + outer, paint)
                    c.drawLine(cx + p, cy + inner, cx + p, cy + outer, paint)
                    c.drawLine(cx - outer, cy - p, cx - inner, cy - p, paint)
                    c.drawLine(cx - outer, cy + p, cx - inner, cy + p, paint)
                    c.drawLine(cx + inner, cy - p, cx + outer, cy - p, paint)
                    c.drawLine(cx + inner, cy + p, cx + outer, cy + p, paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(
                        rect(cx - dp(2.2f), cy - dp(2.2f), cx + dp(2.2f), cy + dp(2.2f)),
                        dp(0.8f),
                        dp(0.8f),
                        paint
                    )
                }
                ICON_HDR_TUNNEL -> {
                    // Double concentric tunnel arches
                    c.drawArc(rect(cx - dp(7.2f), cy - dp(7.6f), cx + dp(7.2f), cy + dp(6.8f)), 180f, 180f, false, paint)
                    c.drawLine(cx - dp(7.2f), cy - dp(0.4f), cx - dp(7.2f), cy + dp(7.2f), paint)
                    c.drawLine(cx + dp(7.2f), cy - dp(0.4f), cx + dp(7.2f), cy + dp(7.2f), paint)
                    c.drawArc(rect(cx - dp(3.6f), cy - dp(3.4f), cx + dp(3.6f), cy + dp(3.8f)), 180f, 180f, false, paint)
                    c.drawLine(cx - dp(3.6f), cy + dp(0.2f), cx - dp(3.6f), cy + dp(7.2f), paint)
                    c.drawLine(cx + dp(3.6f), cy + dp(0.2f), cx + dp(3.6f), cy + dp(7.2f), paint)
                }
                ICON_AUTO_NEXT -> {
                    paint.style = Paint.Style.FILL
                    val t1 = path1()
                    t1.moveTo(cx - dp(7.5f), cy - dp(4.5f))
                    t1.lineTo(cx - dp(1.2f), cy)
                    t1.lineTo(cx - dp(7.5f), cy + dp(4.5f))
                    t1.close()
                    c.drawPath(t1, paint)
                    val t2 = path2()
                    t2.moveTo(cx - dp(1.2f), cy - dp(4.5f))
                    t2.lineTo(cx + dp(5.2f), cy)
                    t2.lineTo(cx - dp(1.2f), cy + dp(4.5f))
                    t2.close()
                    c.drawPath(t2, paint)
                    paint.style = Paint.Style.STROKE
                    c.drawLine(cx + dp(6.8f), cy - dp(4.5f), cx + dp(6.8f), cy + dp(4.5f), paint)
                }
                ICON_SKIP_TIMELINE -> {
                    // Left start marker + baseline + arcing skip arrow
                    c.drawLine(cx - dp(7.5f), cy - dp(5.8f), cx - dp(7.5f), cy + dp(5.8f), paint)
                    c.drawLine(cx - dp(7.5f), cy + dp(5.8f), cx + dp(7.5f), cy + dp(5.8f), paint)
                    c.drawArc(rect(cx - dp(5.6f), cy - dp(6.2f), cx + dp(7f), cy + dp(5.2f)), 200f, 145f, false, paint)
                    c.drawLine(cx + dp(4.2f), cy - dp(3f), cx + dp(7f), cy - dp(0.2f), paint)
                    c.drawLine(cx + dp(4.5f), cy + dp(2.6f), cx + dp(7f), cy - dp(0.2f), paint)
                }
                ICON_SUBTITLE -> {
                    val box = rect(cx - dp(8.5f), cy - dp(6.5f), cx + dp(8.5f), cy + dp(6.5f))
                    c.drawRoundRect(box, dp(2.6f), dp(2.6f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(rect(cx - dp(5.5f), cy - dp(0.6f), cx + dp(1.5f), cy + dp(1.3f)), dp(0.9f), dp(0.9f), paint)
                    c.drawRoundRect(rect(cx + dp(3f), cy - dp(0.6f), cx + dp(5.5f), cy + dp(1.3f)), dp(0.9f), dp(0.9f), paint)
                    c.drawRoundRect(rect(cx - dp(5.5f), cy + dp(2.5f), cx - dp(1.5f), cy + dp(4.4f)), dp(0.9f), dp(0.9f), paint)
                    c.drawRoundRect(rect(cx + dp(0.2f), cy + dp(2.5f), cx + dp(5.5f), cy + dp(4.4f)), dp(0.9f), dp(0.9f), paint)
                }
                ICON_HERO_CARD -> {
                    val card = rect(cx - dp(8.5f), cy - dp(6.5f), cx + dp(8.5f), cy + dp(6.5f))
                    c.drawRoundRect(card, dp(2.4f), dp(2.4f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(
                        rect(cx - dp(6f), cy - dp(4f), cx - dp(1.2f), cy + dp(4f)),
                        dp(1.2f),
                        dp(1.2f),
                        paint
                    )
                    paint.style = Paint.Style.STROKE
                    c.drawLine(cx + dp(1.2f), cy - dp(2.2f), cx + dp(5.8f), cy - dp(2.2f), paint)
                    c.drawLine(cx + dp(1.2f), cy + dp(1.8f), cx + dp(4.4f), cy + dp(1.8f), paint)
                }
                ICON_UI_SCALE -> {
                    val d = dp(7.5f)
                    val s = dp(3.4f)
                    c.drawLine(cx - d, cy - d, cx - d + s, cy - d, paint)
                    c.drawLine(cx - d, cy - d, cx - d, cy - d + s, paint)
                    c.drawLine(cx + d, cy - d, cx + d - s, cy - d, paint)
                    c.drawLine(cx + d, cy - d, cx + d, cy - d + s, paint)
                    c.drawLine(cx - d, cy + d, cx - d + s, cy + d, paint)
                    c.drawLine(cx - d, cy + d, cx - d, cy + d - s, paint)
                    c.drawLine(cx + d, cy + d, cx + d - s, cy + d, paint)
                    c.drawLine(cx + d, cy + d, cx + d, cy + d - s, paint)
                    c.drawLine(cx - dp(3f), cy - dp(3f), cx - d + dp(0.6f), cy - d + dp(0.6f), paint)
                    c.drawLine(cx + dp(3f), cy + dp(3f), cx + d - dp(0.6f), cy + d - dp(0.6f), paint)
                }
                ICON_NAV_FONT -> {
                    c.drawRoundRect(rect(cx - dp(8.2f), cy - dp(6f), cx + dp(8.2f), cy - dp(1f)), dp(2.5f), dp(2.5f), paint)
                    c.drawLine(cx - dp(5.5f), cy + dp(3f), cx + dp(5.5f), cy + dp(3f), paint)
                    c.drawLine(cx - dp(3f), cy + dp(6.4f), cx + dp(3f), cy + dp(6.4f), paint)
                }
                ICON_GLASS_BLUR -> {
                    c.drawCircle(cx - dp(2.6f), cy - dp(2.2f), dp(5.4f), paint)
                    paint.alpha = 110
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx + dp(2.8f), cy + dp(2.4f), dp(5.4f), paint)
                    paint.alpha = 255
                    paint.style = Paint.Style.STROKE
                    c.drawCircle(cx + dp(2.8f), cy + dp(2.4f), dp(5.4f), paint)
                }
                ICON_MOTION_SPARK -> {
                    // 3 motion trail lines + circle
                    c.drawLine(cx - dp(8f), cy - dp(3.5f), cx - dp(2f), cy - dp(3.5f), paint)
                    c.drawLine(cx - dp(6.2f), cy, cx - dp(1f), cy, paint)
                    c.drawLine(cx - dp(8f), cy + dp(3.5f), cx - dp(2.5f), cy + dp(3.5f), paint)
                    c.drawCircle(cx + dp(3.8f), cy, dp(3.8f), paint)
                }
                ICON_TRASH_CLEAR -> {
                    c.drawLine(cx - dp(7.2f), cy - dp(5.2f), cx + dp(7.2f), cy - dp(5.2f), paint)
                    c.drawLine(cx - dp(2.4f), cy - dp(7.5f), cx + dp(2.4f), cy - dp(7.5f), paint)
                    val bin = rect(cx - dp(5.2f), cy - dp(5.2f), cx + dp(5.2f), cy + dp(7.8f))
                    c.drawRoundRect(bin, dp(1.8f), dp(1.8f), paint)
                    c.drawLine(cx - dp(1.8f), cy - dp(1.8f), cx - dp(1.8f), cy + dp(4.5f), paint)
                    c.drawLine(cx + dp(1.8f), cy - dp(1.8f), cx + dp(1.8f), cy + dp(4.5f), paint)
                }
                ICON_DIAGNOSTIC_LOG -> {
                    val box = rect(cx - dp(8.5f), cy - dp(6.8f), cx + dp(8.5f), cy + dp(6.8f))
                    c.drawRoundRect(box, dp(2.4f), dp(2.4f), paint)
                    val pulse = path1()
                    pulse.moveTo(cx - dp(5.8f), cy + dp(0.5f))
                    pulse.lineTo(cx - dp(2.6f), cy + dp(0.5f))
                    pulse.lineTo(cx - dp(1f), cy - dp(3.8f))
                    pulse.lineTo(cx + dp(1.2f), cy + dp(3.8f))
                    pulse.lineTo(cx + dp(2.8f), cy + dp(0.5f))
                    pulse.lineTo(cx + dp(5.8f), cy + dp(0.5f))
                    c.drawPath(pulse, paint)
                }
                ICON_BACKUP_SAFE -> {
                    val lid = rect(cx - dp(8.2f), cy - dp(6.5f), cx + dp(8.2f), cy - dp(2.2f))
                    c.drawRoundRect(lid, dp(1.5f), dp(1.5f), paint)
                    val body = rect(cx - dp(7f), cy - dp(2.2f), cx + dp(7f), cy + dp(7.5f))
                    c.drawRoundRect(body, dp(2f), dp(2f), paint)
                    c.drawLine(cx - dp(2.4f), cy + dp(1.8f), cx + dp(2.4f), cy + dp(1.8f), paint)
                }
                ICON_WALLPAPER -> {
                    val frame = rect(cx - dp(8.5f), cy - dp(6.5f), cx + dp(8.5f), cy + dp(6.5f))
                    c.drawRoundRect(frame, dp(2.4f), dp(2.4f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx - dp(3.8f), cy - dp(2.2f), dp(1.6f), paint)
                    paint.style = Paint.Style.STROKE
                    val mtn = path1()
                    mtn.moveTo(cx - dp(6.5f), cy + dp(5.2f))
                    mtn.lineTo(cx - dp(1.5f), cy + dp(0.2f))
                    mtn.lineTo(cx + dp(1.8f), cy + dp(3.2f))
                    mtn.lineTo(cx + dp(4.2f), cy + dp(1f))
                    mtn.lineTo(cx + dp(6.8f), cy + dp(5.2f))
                    c.drawPath(mtn, paint)
                }
                ICON_GRID_COLS -> {
                    val s = dp(5.8f)
                    val g = dp(1.4f)
                    val r = dp(1.4f)
                    c.drawRoundRect(rect(cx - g - s, cy - g - s, cx - g, cy - g), r, r, paint)
                    c.drawRoundRect(rect(cx + g, cy - g - s, cx + g + s, cy - g), r, r, paint)
                    c.drawRoundRect(rect(cx - g - s, cy + g, cx - g, cy + g + s), r, r, paint)
                    c.drawRoundRect(rect(cx + g, cy + g, cx + g + s, cy + g + s), r, r, paint)
                }
                ICON_AUDIO_WAVE -> {
                    c.drawLine(cx - dp(6.8f), cy - dp(3f), cx - dp(6.8f), cy + dp(3f), paint)
                    c.drawLine(cx - dp(3.4f), cy - dp(7f), cx - dp(3.4f), cy + dp(7f), paint)
                    c.drawLine(cx, cy - dp(4.5f), cx, cy + dp(4.5f), paint)
                    c.drawLine(cx + dp(3.4f), cy - dp(8f), cx + dp(3.4f), cy + dp(8f), paint)
                    c.drawLine(cx + dp(6.8f), cy - dp(3.5f), cx + dp(6.8f), cy + dp(3.5f), paint)
                }
                ICON_ASPECT_RATIO -> {
                    val frame = rect(cx - dp(8.8f), cy - dp(6f), cx + dp(8.8f), cy + dp(6f))
                    c.drawRoundRect(frame, dp(2.2f), dp(2.2f), paint)
                    c.drawLine(cx - dp(5.8f), cy - dp(3.2f), cx - dp(2.8f), cy - dp(3.2f), paint)
                    c.drawLine(cx - dp(5.8f), cy - dp(3.2f), cx - dp(5.8f), cy - dp(0.4f), paint)
                    c.drawLine(cx + dp(5.8f), cy + dp(3.2f), cx + dp(2.8f), cy + dp(3.2f), paint)
                    c.drawLine(cx + dp(5.8f), cy + dp(3.2f), cx + dp(5.8f), cy + dp(0.4f), paint)
                }
                ICON_SPEED_GAUGE -> {
                    c.drawArc(
                        rect(cx - dp(8f), cy - dp(6.5f), cx + dp(8f), cy + dp(9.5f)),
                        155f,
                        230f,
                        false,
                        paint
                    )
                    c.drawLine(cx, cy + dp(2f), cx + dp(4.2f), cy - dp(3.2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy + dp(2f), dp(1.6f), paint)
                }
                ICON_REPEAT_LOOP -> {
                    c.drawArc(
                        rect(cx - dp(7.5f), cy - dp(7.5f), cx + dp(7.5f), cy + dp(7.5f)),
                        -45f,
                        290f,
                        false,
                        paint
                    )
                    c.drawLine(cx + dp(2.5f), cy - dp(7.5f), cx + dp(6f), cy - dp(4.5f), paint)
                    c.drawLine(cx + dp(6.5f), cy - dp(8.2f), cx + dp(6f), cy - dp(4.5f), paint)
                    c.drawLine(cx, cy - dp(3.5f), cx, cy + dp(0.5f), paint)
                    c.drawLine(cx, cy + dp(0.5f), cx + dp(2.8f), cy + dp(2.2f), paint)
                }
                ICON_CLOUD_SYNC -> {
                    c.drawArc(rect(cx - dp(7.5f), cy - dp(6.5f), cx + dp(2.5f), cy + dp(2.5f)), 170f, 175f, false, paint)
                    c.drawArc(rect(cx - dp(1.5f), cy - dp(4.5f), cx + dp(7.8f), cy + dp(4.8f)), -80f, 175f, false, paint)
                    c.drawLine(cx - dp(6.2f), cy + dp(4.8f), cx + dp(5.5f), cy + dp(4.8f), paint)
                    c.drawLine(cx - dp(3.2f), cy + dp(1.2f), cx + dp(3.2f), cy + dp(1.2f), paint)
                    c.drawLine(cx + dp(1.2f), cy - dp(0.8f), cx + dp(3.2f), cy + dp(1.2f), paint)
                    c.drawLine(cx + dp(1.2f), cy + dp(3.2f), cx + dp(3.2f), cy + dp(1.2f), paint)
                }
                ICON_DANMAKU -> {
                    // Frameless 3 staggered dot+line danmaku streaks (matches player danmaku icon)
                    paint.style = Paint.Style.FILL
                    val dr = dp(1.4f)
                    c.drawCircle(cx - dp(7f), cy - dp(4.2f), dr, paint)
                    c.drawCircle(cx - dp(3.5f), cy, dr, paint)
                    c.drawCircle(cx - dp(7f), cy + dp(4.2f), dr, paint)
                    paint.style = Paint.Style.STROKE
                    c.drawLine(cx - dp(4f), cy - dp(4.2f), cx + dp(4.8f), cy - dp(4.2f), paint)
                    c.drawLine(cx - dp(0.5f), cy, cx + dp(7.6f), cy, paint)
                    c.drawLine(cx - dp(4f), cy + dp(4.2f), cx + dp(2.8f), cy + dp(4.2f), paint)
                }
                ICON_TOOLBAR_ORDER -> {
                    c.drawRoundRect(
                        rect(cx - dp(8.4f), cy - dp(3.2f), cx + dp(8.4f), cy + dp(4f)),
                        dp(3.6f),
                        dp(3.6f),
                        paint
                    )
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx - dp(4f), cy + dp(0.4f), dp(1.4f), paint)
                    c.drawCircle(cx, cy + dp(0.4f), dp(1.4f), paint)
                    c.drawCircle(cx + dp(4f), cy + dp(0.4f), dp(1.4f), paint)
                    paint.style = Paint.Style.STROKE
                    c.drawLine(cx - dp(3f), cy - dp(6.2f), cx, cy - dp(8f), paint)
                    c.drawLine(cx, cy - dp(8f), cx + dp(3f), cy - dp(6.2f), paint)
                }
                ICON_RESTORE_IMPORT -> {
                    c.drawLine(cx - dp(7.5f), cy + dp(2.5f), cx - dp(7.5f), cy + dp(6.8f), paint)
                    c.drawLine(cx - dp(7.5f), cy + dp(6.8f), cx + dp(7.5f), cy + dp(6.8f), paint)
                    c.drawLine(cx + dp(7.5f), cy + dp(6.8f), cx + dp(7.5f), cy + dp(2.5f), paint)
                    c.drawLine(cx, cy - dp(7.5f), cx, cy + dp(2.8f), paint)
                    c.drawLine(cx - dp(3.4f), cy - dp(0.6f), cx, cy + dp(2.8f), paint)
                    c.drawLine(cx + dp(3.4f), cy - dp(0.6f), cx, cy + dp(2.8f), paint)
                }
                ICON_HISTORY_CLOCK -> {
                    c.drawCircle(cx, cy, dp(7.5f), paint)
                    c.drawLine(cx, cy, cx, cy - dp(4.2f), paint)
                    c.drawLine(cx, cy, cx + dp(3.4f), cy + dp(2.2f), paint)
                }
                ICON_CACHE_BROOM -> {
                    val star = path1()
                    star.moveTo(cx - dp(1.2f), cy - dp(7.8f))
                    star.quadTo(cx - dp(1.2f), cy - dp(1.2f), cx + dp(5.4f), cy - dp(1.2f))
                    star.quadTo(cx - dp(1.2f), cy - dp(1.2f), cx - dp(1.2f), cy + dp(5.4f))
                    star.quadTo(cx - dp(1.2f), cy - dp(1.2f), cx - dp(7.8f), cy - dp(1.2f))
                    star.quadTo(cx - dp(1.2f), cy - dp(1.2f), cx - dp(1.2f), cy - dp(7.8f))
                    c.drawPath(star, paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx + dp(5.8f), cy + dp(4.8f), dp(1.5f), paint)
                    c.drawCircle(cx + dp(6.5f), cy - dp(6.2f), dp(1.1f), paint)
                }
                ICON_FACTORY_RESET -> {
                    c.drawArc(
                        rect(cx - dp(7.2f), cy - dp(7.2f), cx + dp(7.2f), cy + dp(7.2f)),
                        -150f,
                        285f,
                        false,
                        paint
                    )
                    c.drawLine(cx - dp(6.8f), cy - dp(3.5f), cx - dp(3.5f), cy - dp(3.5f), paint)
                    c.drawLine(cx - dp(6.8f), cy - dp(3.5f), cx - dp(6.8f), cy - dp(6.8f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy, dp(2f), paint)
                }
                ICON_AMBIENT_GLOW -> {
                    c.drawCircle(cx, cy, dp(3.6f), paint)
                    val r1 = dp(5.8f)
                    val r2 = dp(8.2f)
                    var deg = 0
                    while (deg < 360) {
                        val rad = Math.toRadians(deg.toDouble())
                        val cosR = cos(rad).toFloat()
                        val sinR = sin(rad).toFloat()
                        c.drawLine(cx + cosR * r1, cy + sinR * r1, cx + cosR * r2, cy + sinR * r2, paint)
                        deg += 45
                    }
                }
                ICON_PREWARM_BOLT -> {
                    val bolt = path1()
                    bolt.moveTo(cx + dp(1.2f), cy - dp(8.2f))
                    bolt.lineTo(cx - dp(5.2f), cy + dp(0.6f))
                    bolt.lineTo(cx - dp(0.4f), cy + dp(0.6f))
                    bolt.lineTo(cx - dp(1.6f), cy + dp(8.2f))
                    bolt.lineTo(cx + dp(5.2f), cy - dp(0.8f))
                    bolt.lineTo(cx + dp(0.4f), cy - dp(0.8f))
                    bolt.close()
                    c.drawPath(bolt, paint)
                }
                ICON_COLOR_PALETTE -> {
                    c.drawCircle(cx, cy - dp(3f), dp(4.4f), paint)
                    c.drawCircle(cx - dp(3.2f), cy + dp(2.6f), dp(4.4f), paint)
                    c.drawCircle(cx + dp(3.2f), cy + dp(2.6f), dp(4.4f), paint)
                }
                ICON_BUFFER_WAVES -> {
                    val hg = path1()
                    hg.moveTo(cx - dp(5.5f), cy - dp(7.5f))
                    hg.lineTo(cx + dp(5.5f), cy - dp(7.5f))
                    hg.lineTo(cx - dp(5.5f), cy + dp(7.5f))
                    hg.lineTo(cx + dp(5.5f), cy + dp(7.5f))
                    hg.close()
                    c.drawPath(hg, paint)
                }
                ICON_THREADS_CPU -> {
                    val dyStep = dp(4.6f)
                    for (idx in -1..1) {
                        val dy = idx * dyStep
                        c.drawLine(cx - dp(7.2f), cy + dy, cx + dp(6.5f), cy + dy, paint)
                        c.drawLine(cx + dp(4.2f), cy + dy - dp(2f), cx + dp(6.5f), cy + dy, paint)
                        c.drawLine(cx + dp(4.2f), cy + dy + dp(2f), cx + dp(6.5f), cy + dy, paint)
                    }
                }
                ICON_TIMEOUT_TIMER -> {
                    c.drawCircle(cx, cy + dp(1.2f), dp(6.6f), paint)
                    c.drawLine(cx - dp(2.4f), cy - dp(7.8f), cx + dp(2.4f), cy - dp(7.8f), paint)
                    c.drawLine(cx, cy - dp(7.8f), cx, cy - dp(5.4f), paint)
                    c.drawLine(cx, cy + dp(1.2f), cx + dp(2.8f), cy - dp(2f), paint)
                }
                ICON_AD_SCISSORS -> {
                    val sh = path1()
                    sh.moveTo(cx, cy - dp(8f))
                    sh.lineTo(cx + dp(6.8f), cy - dp(4.8f))
                    sh.lineTo(cx + dp(6.8f), cy + dp(1.2f))
                    sh.quadTo(cx + dp(6.8f), cy + dp(6.2f), cx, cy + dp(8.4f))
                    sh.quadTo(cx - dp(6.8f), cy + dp(6.2f), cx - dp(6.8f), cy + dp(1.2f))
                    sh.lineTo(cx - dp(6.8f), cy - dp(4.8f))
                    sh.close()
                    c.drawPath(sh, paint)
                    c.drawLine(cx - dp(3.4f), cy + dp(3.4f), cx + dp(3.4f), cy - dp(3.4f), paint)
                }
                ICON_AUTO_PLAY -> {
                    c.drawCircle(cx, cy, dp(7.6f), paint)
                    paint.style = Paint.Style.FILL
                    val pl = path1()
                    pl.moveTo(cx - dp(2.2f), cy - dp(3.6f))
                    pl.lineTo(cx + dp(4.2f), cy)
                    pl.lineTo(cx - dp(2.2f), cy + dp(3.6f))
                    pl.close()
                    c.drawPath(pl, paint)
                }
                ICON_AUDIO_BOOST -> {
                    c.drawLine(cx - dp(5.8f), cy + dp(5.5f), cx - dp(5.8f), cy - dp(1.5f), paint)
                    c.drawLine(cx - dp(2f), cy + dp(5.5f), cx - dp(2f), cy - dp(6.8f), paint)
                    c.drawLine(cx + dp(2f), cy + dp(5.5f), cx + dp(2f), cy - dp(3.8f), paint)
                    c.drawLine(cx + dp(5.8f), cy + dp(5.5f), cx + dp(5.8f), cy - dp(5.5f), paint)
                }
                ICON_TMDB_KEY -> {
                    // Cinema film frame with center star (TMDB artwork)
                    c.drawRoundRect(rect(cx - dp(8.2f), cy - dp(6.6f), cx + dp(8.2f), cy + dp(6.6f)), dp(2.2f), dp(2.2f), paint)
                    c.drawLine(cx - dp(4.6f), cy - dp(6.6f), cx - dp(4.6f), cy + dp(6.6f), paint)
                    c.drawLine(cx + dp(4.6f), cy - dp(6.6f), cx + dp(4.6f), cy + dp(6.6f), paint)
                    paint.style = Paint.Style.FILL
                    val st = path1()
                    st.moveTo(cx, cy - dp(3.2f))
                    st.lineTo(cx + dp(1.1f), cy - dp(1f))
                    st.lineTo(cx + dp(3.4f), cy - dp(0.7f))
                    st.lineTo(cx + dp(1.7f), cy + dp(0.9f))
                    st.lineTo(cx + dp(2.1f), cy + dp(3.2f))
                    st.lineTo(cx, cy + dp(2f))
                    st.lineTo(cx - dp(2.1f), cy + dp(3.2f))
                    st.lineTo(cx - dp(1.7f), cy + dp(0.9f))
                    st.lineTo(cx - dp(3.4f), cy - dp(0.7f))
                    st.lineTo(cx - dp(1.1f), cy - dp(1f))
                    st.close()
                    c.drawPath(st, paint)
                }
                ICON_REMOTE_KEY -> {
                    c.drawRoundRect(
                        rect(cx - dp(4.6f), cy - dp(8.2f), cx + dp(4.6f), cy + dp(8.2f)),
                        dp(3.2f),
                        dp(3.2f),
                        paint
                    )
                    c.drawCircle(cx, cy - dp(3f), dp(2.2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx - dp(1.6f), cy + dp(3.2f), dp(1f), paint)
                    c.drawCircle(cx + dp(1.6f), cy + dp(3.2f), dp(1f), paint)
                }
                ICON_IMPORT_SUB -> {
                    // Download tray + down arrow
                    c.drawArc(rect(cx - dp(7.5f), cy + dp(1f), cx + dp(7.5f), cy + dp(8f)), 0f, 180f, false, paint)
                    c.drawLine(cx - dp(7.5f), cy + dp(2.2f), cx - dp(7.5f), cy + dp(4.5f), paint)
                    c.drawLine(cx + dp(7.5f), cy + dp(2.2f), cx + dp(7.5f), cy + dp(4.5f), paint)
                    c.drawLine(cx, cy - dp(7.5f), cx, cy + dp(2.2f), paint)
                    c.drawLine(cx - dp(3.2f), cy - dp(1f), cx, cy + dp(2.2f), paint)
                    c.drawLine(cx + dp(3.2f), cy - dp(1f), cx, cy + dp(2.2f), paint)
                }
                ICON_MANAGE_SUB -> {
                    // Bookmark ribbon
                    val bm = path1()
                    bm.moveTo(cx - dp(6f), cy - dp(7.5f))
                    bm.lineTo(cx + dp(6f), cy - dp(7.5f))
                    bm.lineTo(cx + dp(6f), cy + dp(8f))
                    bm.lineTo(cx, cy + dp(4f))
                    bm.lineTo(cx - dp(6f), cy + dp(8f))
                    bm.close()
                    c.drawPath(bm, paint)
                }
                ICON_SOURCE_CHECK -> {
                    // Shield with checkmark
                    val sh = path1()
                    sh.moveTo(cx, cy - dp(8.2f))
                    sh.lineTo(cx + dp(7f), cy - dp(5.2f))
                    sh.lineTo(cx + dp(7f), cy + dp(0.5f))
                    sh.cubicTo(cx + dp(7f), cy + dp(5f), cx + dp(3.5f), cy + dp(7.5f), cx, cy + dp(8.5f))
                    sh.cubicTo(cx - dp(3.5f), cy + dp(7.5f), cx - dp(7f), cy + dp(5f), cx - dp(7f), cy + dp(0.5f))
                    sh.lineTo(cx - dp(7f), cy - dp(5.2f))
                    sh.close()
                    c.drawPath(sh, paint)
                    c.drawLine(cx - dp(2.8f), cy + dp(0.2f), cx - dp(0.6f), cy + dp(2.4f), paint)
                    c.drawLine(cx - dp(0.6f), cy + dp(2.4f), cx + dp(3.4f), cy - dp(2f), paint)
                }
                ICON_QR_COMPANION -> {
                    // 3 QR finder squares + 4 bottom-right matrix dots
                    c.drawRoundRect(rect(cx - dp(7.5f), cy - dp(7.5f), cx - dp(2f), cy - dp(2f)), dp(1.2f), dp(1.2f), paint)
                    c.drawRoundRect(rect(cx + dp(2f), cy - dp(7.5f), cx + dp(7.5f), cy - dp(2f)), dp(1.2f), dp(1.2f), paint)
                    c.drawRoundRect(rect(cx - dp(7.5f), cy + dp(2f), cx - dp(2f), cy + dp(7.5f)), dp(1.2f), dp(1.2f), paint)
                    paint.style = Paint.Style.FILL
                    val dr = dp(1.25f)
                    c.drawCircle(cx + dp(3.2f), cy + dp(3.2f), dr, paint)
                    c.drawCircle(cx + dp(6.8f), cy + dp(3.2f), dr, paint)
                    c.drawCircle(cx + dp(3.2f), cy + dp(6.8f), dr, paint)
                    c.drawCircle(cx + dp(6.8f), cy + dp(6.8f), dr, paint)
                }
                ICON_COMPANION_BOOT -> {
                    // Power symbol
                    c.drawLine(cx, cy - dp(7.8f), cx, cy - dp(1.5f), paint)
                    c.drawArc(rect(cx - dp(6.8f), cy - dp(6.2f), cx + dp(6.8f), cy + dp(7.4f)), -55f, 290f, false, paint)
                }
                ICON_REFRESH_SUBS -> {
                    // Dual circular refresh arrows
                    c.drawArc(rect(cx - dp(7.2f), cy - dp(7.2f), cx + dp(7.2f), cy + dp(7.2f)), 200f, 140f, false, paint)
                    c.drawArc(rect(cx - dp(7.2f), cy - dp(7.2f), cx + dp(7.2f), cy + dp(7.2f)), 20f, 140f, false, paint)
                    c.drawLine(cx - dp(5.5f), cy - dp(7.4f), cx - dp(5.5f), cy - dp(4f), paint)
                    c.drawLine(cx - dp(5.5f), cy - dp(4f), cx - dp(2.2f), cy - dp(4f), paint)
                    c.drawLine(cx + dp(5.5f), cy + dp(7.4f), cx + dp(5.5f), cy + dp(4f), paint)
                    c.drawLine(cx + dp(5.5f), cy + dp(4f), cx + dp(2.2f), cy + dp(4f), paint)
                }
                ICON_DAILY_AUTO -> {
                    // Calendar with active dot
                    c.drawRoundRect(rect(cx - dp(7.2f), cy - dp(5.8f), cx + dp(7.2f), cy + dp(7.5f)), dp(2f), dp(2f), paint)
                    c.drawLine(cx - dp(7.2f), cy - dp(1.6f), cx + dp(7.2f), cy - dp(1.6f), paint)
                    c.drawLine(cx - dp(3.5f), cy - dp(8f), cx - dp(3.5f), cy - dp(4.5f), paint)
                    c.drawLine(cx + dp(3.5f), cy - dp(8f), cx + dp(3.5f), cy - dp(4.5f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy + dp(3f), dp(1.8f), paint)
                }
                ICON_LIVE_EPG -> {
                    // Program guide table with channel divider
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6.4f), cx + dp(8f), cy + dp(6.4f)), dp(2f), dp(2f), paint)
                    c.drawLine(cx - dp(8f), cy - dp(2.2f), cx + dp(8f), cy - dp(2.2f), paint)
                    c.drawLine(cx - dp(2.4f), cy - dp(2.2f), cx - dp(2.4f), cy + dp(6.4f), paint)
                    c.drawLine(cx + dp(0.6f), cy + dp(0.8f), cx + dp(5.2f), cy + dp(0.8f), paint)
                    c.drawLine(cx + dp(0.6f), cy + dp(3.8f), cx + dp(3.8f), cy + dp(3.8f), paint)
                }
                ICON_ALIST_SERVER -> {
                    // Dual stacked server blades
                    c.drawRoundRect(rect(cx - dp(7.6f), cy - dp(6.8f), cx + dp(7.6f), cy - dp(1.2f)), dp(1.8f), dp(1.8f), paint)
                    c.drawRoundRect(rect(cx - dp(7.6f), cy + dp(1.2f), cx + dp(7.6f), cy + dp(6.8f)), dp(1.8f), dp(1.8f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx - dp(4.2f), cy - dp(4f), dp(1.1f), paint)
                    c.drawCircle(cx - dp(4.2f), cy + dp(4f), dp(1.1f), paint)
                }
                ICON_MDBLIST_STAR -> {
                    // Crisp 5-point rating star
                    val st = path1()
                    st.moveTo(cx, cy - dp(7.6f))
                    st.lineTo(cx + dp(2.3f), cy - dp(2.5f))
                    st.lineTo(cx + dp(7.8f), cy - dp(1.8f))
                    st.lineTo(cx + dp(3.8f), cy + dp(2f))
                    st.lineTo(cx + dp(4.8f), cy + dp(7.4f))
                    st.lineTo(cx, cy + dp(4.6f))
                    st.lineTo(cx - dp(4.8f), cy + dp(7.4f))
                    st.lineTo(cx - dp(3.8f), cy + dp(2f))
                    st.lineTo(cx - dp(7.8f), cy - dp(1.8f))
                    st.lineTo(cx - dp(2.3f), cy - dp(2.5f))
                    st.close()
                    c.drawPath(st, paint)
                }
                ICON_HTTPS_LOCK -> {
                    // Security padlock
                    c.drawRoundRect(rect(cx - dp(6.2f), cy - dp(1.2f), cx + dp(6.2f), cy + dp(7.6f)), dp(2f), dp(2f), paint)
                    c.drawArc(rect(cx - dp(3.6f), cy - dp(7.6f), cx + dp(3.6f), cy - dp(0.4f)), 180f, 180f, false, paint)
                    c.drawLine(cx - dp(3.6f), cy - dp(4f), cx - dp(3.6f), cy - dp(1.2f), paint)
                    c.drawLine(cx + dp(3.6f), cy - dp(4f), cx + dp(3.6f), cy - dp(1.2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy + dp(3.2f), dp(1.3f), paint)
                }
                ICON_UDPXY_GW -> {
                    // Multicast gateway split nodes
                    c.drawCircle(cx - dp(5.2f), cy, dp(2.2f), paint)
                    c.drawCircle(cx + dp(5.2f), cy - dp(4.6f), dp(2f), paint)
                    c.drawCircle(cx + dp(5.2f), cy + dp(4.6f), dp(2f), paint)
                    c.drawLine(cx - dp(3f), cy - dp(1f), cx + dp(3.2f), cy - dp(3.6f), paint)
                    c.drawLine(cx - dp(3f), cy + dp(1f), cx + dp(3.2f), cy + dp(3.6f), paint)
                }
                ICON_LIVE_SIGNAL -> {
                    // Broadcast signal concentric arcs
                    c.drawArc(rect(cx - dp(4.6f), cy - dp(4.6f), cx + dp(4.6f), cy + dp(4.6f)), 135f, 90f, false, paint)
                    c.drawArc(rect(cx - dp(4.6f), cy - dp(4.6f), cx + dp(4.6f), cy + dp(4.6f)), -45f, 90f, false, paint)
                    c.drawArc(rect(cx - dp(8.2f), cy - dp(8.2f), cx + dp(8.2f), cy + dp(8.2f)), 135f, 90f, false, paint)
                    c.drawArc(rect(cx - dp(8.2f), cy - dp(8.2f), cx + dp(8.2f), cy + dp(8.2f)), -45f, 90f, false, paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy, dp(2f), paint)
                }
                ICON_LIVE_MERGE -> {
                    // Two streams merging into one arrow
                    c.drawLine(cx - dp(7.2f), cy - dp(4.8f), cx - dp(0.5f), cy, paint)
                    c.drawLine(cx - dp(7.2f), cy + dp(4.8f), cx - dp(0.5f), cy, paint)
                    c.drawLine(cx - dp(0.5f), cy, cx + dp(7.2f), cy, paint)
                    c.drawLine(cx + dp(4.2f), cy - dp(2.8f), cx + dp(7.2f), cy, paint)
                    c.drawLine(cx + dp(4.2f), cy + dp(2.8f), cx + dp(7.2f), cy, paint)
                }
                ICON_LIVE_DEINT -> {
                    // Interlace scanlines + dots inside screen
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    c.drawLine(cx - dp(5f), cy - dp(2.6f), cx, cy - dp(2.6f), paint)
                    c.drawLine(cx - dp(5f), cy, cx + dp(5f), cy, paint)
                    c.drawLine(cx - dp(5f), cy + dp(2.6f), cx, cy + dp(2.6f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx + dp(3.8f), cy - dp(2.6f), dp(1.1f), paint)
                    c.drawCircle(cx + dp(3.8f), cy + dp(2.6f), dp(1.1f), paint)
                }
                ICON_LIVE_CLOCK -> {
                    // Screen with top-right clock badge
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(rect(cx + dp(1.2f), cy - dp(3.8f), cx + dp(5.8f), cy - dp(1.2f)), dp(1f), dp(1f), paint)
                }
                ICON_HDMI_PASS -> {
                    // HDMI connector trapezoid + dual pins
                    val hd = path1()
                    hd.moveTo(cx - dp(6f), cy - dp(5.2f))
                    hd.lineTo(cx + dp(6f), cy - dp(5.2f))
                    hd.lineTo(cx + dp(6f), cy - dp(0.4f))
                    hd.lineTo(cx + dp(3.5f), cy + dp(2f))
                    hd.lineTo(cx - dp(3.5f), cy + dp(2f))
                    hd.lineTo(cx - dp(6f), cy - dp(0.4f))
                    hd.close()
                    c.drawPath(hd, paint)
                    c.drawLine(cx - dp(2.4f), cy + dp(2f), cx - dp(2.4f), cy + dp(6.4f), paint)
                    c.drawLine(cx + dp(2.4f), cy + dp(2f), cx + dp(2.4f), cy + dp(6.4f), paint)
                }
                ICON_PURE_NAME -> {
                    // Clean text lines + checkmark
                    c.drawLine(cx - dp(6.8f), cy - dp(4.8f), cx + dp(6.8f), cy - dp(4.8f), paint)
                    c.drawLine(cx - dp(6.8f), cy, cx + dp(2f), cy, paint)
                    c.drawLine(cx - dp(6.8f), cy + dp(4.8f), cx - dp(1f), cy + dp(4.8f), paint)
                    c.drawLine(cx + dp(2.4f), cy + dp(3.2f), cx + dp(4.4f), cy + dp(5.2f), paint)
                    c.drawLine(cx + dp(4.4f), cy + dp(5.2f), cx + dp(7.8f), cy + dp(1.2f), paint)
                }
                ICON_SCREENSAVER -> {
                    // TV frame + crescent moon inside
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    c.drawArc(rect(cx - dp(3.2f), cy - dp(3.2f), cx + dp(3.2f), cy + dp(3.2f)), 35f, 250f, false, paint)
                }
                ICON_HDR_TONEMAP -> {
                    // Half-filled contrast circle
                    c.drawCircle(cx, cy, dp(7f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawArc(rect(cx - dp(7f), cy - dp(7f), cx + dp(7f), cy + dp(7f)), -90f, 180f, true, paint)
                }
                ICON_ANIME4K -> {
                    // 4-point upscaling sparkle star
                    val sp = path1()
                    sp.moveTo(cx, cy - dp(7.8f))
                    sp.lineTo(cx + dp(2.4f), cy - dp(2.4f))
                    sp.lineTo(cx + dp(7.8f), cy)
                    sp.lineTo(cx + dp(2.4f), cy + dp(2.4f))
                    sp.lineTo(cx, cy + dp(7.8f))
                    sp.lineTo(cx - dp(2.4f), cy + dp(2.4f))
                    sp.lineTo(cx - dp(7.8f), cy)
                    sp.lineTo(cx - dp(2.4f), cy - dp(2.4f))
                    sp.close()
                    c.drawPath(sp, paint)
                }
                ICON_HLS_PROXY -> {
                    // Diagonal chain link
                    c.drawRoundRect(rect(cx - dp(7.2f), cy + dp(0.5f), cx - dp(0.5f), cy + dp(6.8f)), dp(3f), dp(3f), paint)
                    c.drawRoundRect(rect(cx + dp(0.5f), cy - dp(6.8f), cx + dp(7.2f), cy - dp(0.5f)), dp(3f), dp(3f), paint)
                    c.drawLine(cx - dp(2.6f), cy + dp(2.6f), cx + dp(2.6f), cy - dp(2.6f), paint)
                }
                ICON_RUST_ENGINE -> {
                    // Precision hexagonal core
                    val hx = path1()
                    hx.moveTo(cx, cy - dp(7.6f))
                    hx.lineTo(cx + dp(6.6f), cy - dp(3.8f))
                    hx.lineTo(cx + dp(6.6f), cy + dp(3.8f))
                    hx.lineTo(cx, cy + dp(7.6f))
                    hx.lineTo(cx - dp(6.6f), cy + dp(3.8f))
                    hx.lineTo(cx - dp(6.6f), cy - dp(3.8f))
                    hx.close()
                    c.drawPath(hx, paint)
                    c.drawCircle(cx, cy, dp(2.5f), paint)
                }
                ICON_AAC_TRACK -> {
                    // Headphones
                    c.drawArc(rect(cx - dp(6.8f), cy - dp(6.6f), cx + dp(6.8f), cy + dp(7f)), 180f, 180f, false, paint)
                    c.drawRoundRect(rect(cx - dp(7.8f), cy + dp(0.5f), cx - dp(4.4f), cy + dp(6.4f)), dp(1.4f), dp(1.4f), paint)
                    c.drawRoundRect(rect(cx + dp(4.4f), cy + dp(0.5f), cx + dp(7.8f), cy + dp(6.4f)), dp(1.4f), dp(1.4f), paint)
                }
                ICON_DANMAKU_SRV -> {
                    // Globe server
                    c.drawCircle(cx, cy, dp(7.2f), paint)
                    c.drawLine(cx - dp(7.2f), cy, cx + dp(7.2f), cy, paint)
                    c.drawOval(rect(cx - dp(3.2f), cy - dp(7.2f), cx + dp(3.2f), cy + dp(7.2f)), paint)
                }
                ICON_DANMU_FILTER -> {
                    // Filter funnel
                    val fn = path1()
                    fn.moveTo(cx - dp(7.2f), cy - dp(6.2f))
                    fn.lineTo(cx + dp(7.2f), cy - dp(6.2f))
                    fn.lineTo(cx + dp(2f), cy + dp(0.4f))
                    fn.lineTo(cx + dp(2f), cy + dp(6.6f))
                    fn.lineTo(cx - dp(2f), cy + dp(4.8f))
                    fn.lineTo(cx - dp(2f), cy + dp(0.4f))
                    fn.close()
                    c.drawPath(fn, paint)
                }
                ICON_DANMU_STYLE -> {
                    // Typography A + underline
                    c.drawLine(cx, cy - dp(6.4f), cx - dp(4.4f), cy + dp(2.8f), paint)
                    c.drawLine(cx, cy - dp(6.4f), cx + dp(4.4f), cy + dp(2.8f), paint)
                    c.drawLine(cx - dp(2.6f), cy - dp(0.4f), cx + dp(2.6f), cy - dp(0.4f), paint)
                    c.drawLine(cx - dp(6.8f), cy + dp(6f), cx + dp(6.8f), cy + dp(6f), paint)
                }
                ICON_DANMU_AREA -> {
                    // Screen with shaded top danmaku zone
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(rect(cx - dp(5.8f), cy - dp(4f), cx + dp(5.8f), cy - dp(0.2f)), dp(1f), dp(1f), paint)
                }
                ICON_EP_CARDS -> {
                    // Stacked episode cards
                    c.drawRoundRect(rect(cx - dp(7.5f), cy - dp(6.6f), cx + dp(3.4f), cy + dp(3f)), dp(1.8f), dp(1.8f), paint)
                    c.drawLine(cx - dp(3.2f), cy + dp(6f), cx + dp(7.2f), cy + dp(6f), paint)
                    c.drawLine(cx + dp(7.2f), cy + dp(6f), cx + dp(7.2f), cy - dp(2.4f), paint)
                }
                ICON_SEEK_THUMB -> {
                    // Seek thumbnail preview card above timeline
                    c.drawRoundRect(rect(cx - dp(5.2f), cy - dp(7.2f), cx + dp(5.2f), cy + dp(0.2f)), dp(1.8f), dp(1.8f), paint)
                    c.drawLine(cx - dp(7.6f), cy + dp(5f), cx + dp(7.6f), cy + dp(5f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy + dp(5f), dp(1.9f), paint)
                }
                ICON_EP_META -> {
                    // Episode metadata document
                    val doc = path1()
                    doc.moveTo(cx - dp(6.2f), cy - dp(7.4f))
                    doc.lineTo(cx + dp(2.2f), cy - dp(7.4f))
                    doc.lineTo(cx + dp(6.2f), cy - dp(3.4f))
                    doc.lineTo(cx + dp(6.2f), cy + dp(7.4f))
                    doc.lineTo(cx - dp(6.2f), cy + dp(7.4f))
                    doc.close()
                    c.drawPath(doc, paint)
                    c.drawLine(cx - dp(3.2f), cy + dp(0.2f), cx + dp(3.2f), cy + dp(0.2f), paint)
                    c.drawLine(cx - dp(3.2f), cy + dp(3.6f), cx + dp(1.2f), cy + dp(3.6f), paint)
                }
                ICON_EP_SOURCE -> {
                    // Database cylinder
                    c.drawOval(rect(cx - dp(6.5f), cy - dp(7.4f), cx + dp(6.5f), cy - dp(2.4f)), paint)
                    c.drawLine(cx - dp(6.5f), cy - dp(4.9f), cx - dp(6.5f), cy + dp(4.9f), paint)
                    c.drawLine(cx + dp(6.5f), cy - dp(4.9f), cx + dp(6.5f), cy + dp(4.9f), paint)
                    c.drawArc(rect(cx - dp(6.5f), cy - dp(2.5f), cx + dp(6.5f), cy + dp(2.5f)), 0f, 180f, false, paint)
                    c.drawArc(rect(cx - dp(6.5f), cy + dp(2.4f), cx + dp(6.5f), cy + dp(7.4f)), 0f, 180f, false, paint)
                }
                ICON_FOCUS_SOUND -> {
                    // Speaker + acoustic waves
                    val spk = path1()
                    spk.moveTo(cx - dp(7.2f), cy - dp(2.2f))
                    spk.lineTo(cx - dp(4.4f), cy - dp(2.2f))
                    spk.lineTo(cx - dp(1f), cy - dp(5.4f))
                    spk.lineTo(cx - dp(1f), cy + dp(5.4f))
                    spk.lineTo(cx - dp(4.4f), cy + dp(2.2f))
                    spk.lineTo(cx - dp(7.2f), cy + dp(2.2f))
                    spk.close()
                    c.drawPath(spk, paint)
                    c.drawArc(rect(cx - dp(0.2f), cy - dp(3.2f), cx + dp(4f), cy + dp(3.2f)), -50f, 100f, false, paint)
                    c.drawArc(rect(cx + dp(1.2f), cy - dp(5.5f), cx + dp(7.2f), cy + dp(5.5f)), -50f, 100f, false, paint)
                }
                ICON_HUD_CLOCK -> {
                    // Clock + top-right live indicator dot
                    c.drawCircle(cx, cy, dp(6.8f), paint)
                    c.drawLine(cx, cy, cx, cy - dp(3.6f), paint)
                    c.drawLine(cx, cy, cx + dp(3f), cy + dp(1.8f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx + dp(6.4f), cy - dp(6.2f), dp(1.4f), paint)
                }
                ICON_SLIM_BAR -> {
                    // Screen + slim bottom progress bar
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    c.drawLine(cx - dp(5.2f), cy + dp(3f), cx + dp(5.2f), cy + dp(3f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx + dp(1f), cy + dp(3f), dp(1.4f), paint)
                }
                ICON_START_SPEC -> {
                    // Screen + top-left spec pill
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    c.drawLine(cx + dp(2.4f), cy - dp(2.6f), cx + dp(5.6f), cy - dp(2.6f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(rect(cx - dp(5.6f), cy - dp(3.8f), cx + dp(0.6f), cy - dp(1.4f)), dp(1f), dp(1f), paint)
                }
                ICON_DOCK_POS -> {
                    // Screen + side dock bar
                    c.drawRoundRect(rect(cx - dp(8f), cy - dp(6f), cx + dp(8f), cy + dp(6f)), dp(2f), dp(2f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawRoundRect(rect(cx - dp(5.8f), cy - dp(3.8f), cx - dp(2.8f), cy + dp(3.8f)), dp(1.1f), dp(1.1f), paint)
                }
                ICON_GLASS_TIER -> {
                    // Nested Liquid Glass diamond
                    val d1 = path1()
                    d1.moveTo(cx, cy - dp(7.6f))
                    d1.lineTo(cx + dp(7.6f), cy)
                    d1.lineTo(cx, cy + dp(7.6f))
                    d1.lineTo(cx - dp(7.6f), cy)
                    d1.close()
                    c.drawPath(d1, paint)
                    paint.style = Paint.Style.FILL
                    val d2 = path2()
                    d2.moveTo(cx, cy - dp(3.6f))
                    d2.lineTo(cx + dp(3.6f), cy)
                    d2.lineTo(cx, cy + dp(3.6f))
                    d2.lineTo(cx - dp(3.6f), cy)
                    d2.close()
                    c.drawPath(d2, paint)
                }
                ICON_CRASH_MAIL -> {
                    // Feedback envelope
                    c.drawRoundRect(rect(cx - dp(7.2f), cy - dp(5.2f), cx + dp(7.2f), cy + dp(5.2f)), dp(1.8f), dp(1.8f), paint)
                    c.drawLine(cx - dp(6.2f), cy - dp(4.2f), cx, cy + dp(0.8f), paint)
                    c.drawLine(cx + dp(6.2f), cy - dp(4.2f), cx, cy + dp(0.8f), paint)
                }
                ICON_UPDATE_CENTER -> {
                    // Launch rocket
                    val rk = path1()
                    rk.moveTo(cx, cy - dp(7.8f))
                    rk.cubicTo(cx + dp(3.6f), cy - dp(5.4f), cx + dp(5f), cy - dp(2f), cx + dp(5f), cy + dp(1.2f))
                    rk.lineTo(cx, cy + dp(4.2f))
                    rk.lineTo(cx - dp(5f), cy + dp(1.2f))
                    rk.cubicTo(cx - dp(5f), cy - dp(2f), cx - dp(3.6f), cy - dp(5.4f), cx, cy - dp(7.8f))
                    rk.close()
                    c.drawPath(rk, paint)
                    c.drawLine(cx - dp(2.2f), cy + dp(7f), cx + dp(2.2f), cy + dp(7f), paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(cx, cy - dp(1.4f), dp(1.5f), paint)
                }
                else -> {
                    c.drawArc(
                        rect(cx - dp(7.4f), cy - dp(7.4f), cx + dp(7.4f), cy + dp(7.4f)),
                        -30f,
                        300f,
                        false,
                        paint
                    )
                    c.drawLine(cx, cy - dp(3.6f), cx, cy + dp(3.6f), paint)
                    c.drawLine(cx - dp(2.8f), cy + dp(0.8f), cx, cy + dp(3.6f), paint)
                    c.drawLine(cx + dp(2.8f), cy + dp(0.8f), cx, cy + dp(3.6f), paint)
                }
            }
        }

        companion object {
            // Level-1 Primary Categories
            const val ICON_SOURCES = 1
            const val ICON_NETDISK = 2
            const val ICON_PLAYBACK = 3
            const val ICON_APPEARANCE = 4
            const val ICON_SYSTEM = 5

            // Subpage 1: 片源与直播配置
            const val ICON_CLIPBOARD = 11
            const val ICON_LINK_CODE = 12
            const val ICON_FOLDER_FILE = 13
            const val ICON_LIVE_TV = 14
            const val ICON_SWITCH_SOURCE = 15
            const val ICON_PLUGIN_EXT = 16

            // Subpage 2: 播放、解码与字幕
            const val ICON_ENGINE_CORE = 21
            const val ICON_DECODER_CHIP = 22
            const val ICON_HDR_TUNNEL = 23
            const val ICON_AUTO_NEXT = 24
            const val ICON_SKIP_TIMELINE = 25
            const val ICON_SUBTITLE = 26

            // Subpage 3: 界面外观与偏好
            const val ICON_UI_SCALE = 31
            const val ICON_NAV_FONT = 32
            const val ICON_GLASS_BLUR = 33
            const val ICON_MOTION_SPARK = 34
            const val ICON_TRASH_CLEAR = 35
            const val ICON_HERO_CARD = 36

            // Subpage 4: 备份、更新与诊断
            const val ICON_UPDATE_CLOUD = 41
            const val ICON_DIAGNOSTIC_LOG = 42
            const val ICON_BACKUP_SAFE = 43

            // Additional TV / Advanced Settings Icons
            const val ICON_WALLPAPER = 51
            const val ICON_GRID_COLS = 52
            const val ICON_AUDIO_WAVE = 53
            const val ICON_ASPECT_RATIO = 54
            const val ICON_SPEED_GAUGE = 55
            const val ICON_REPEAT_LOOP = 56

            // Distinct 1-to-1 Semantic Icons (v0.1.0 zero-duplication redraw)
            const val ICON_CLOUD_SYNC = 61
            const val ICON_DANMAKU = 62
            const val ICON_TOOLBAR_ORDER = 63
            const val ICON_RESTORE_IMPORT = 64
            const val ICON_HISTORY_CLOCK = 65
            const val ICON_CACHE_BROOM = 66
            const val ICON_FACTORY_RESET = 67
            const val ICON_AMBIENT_GLOW = 68
            const val ICON_PREWARM_BOLT = 69
            const val ICON_COLOR_PALETTE = 70
            const val ICON_BUFFER_WAVES = 71
            const val ICON_THREADS_CPU = 72
            const val ICON_TIMEOUT_TIMER = 73
            const val ICON_AD_SCISSORS = 74
            const val ICON_AUTO_PLAY = 75
            const val ICON_AUDIO_BOOST = 76
            const val ICON_TMDB_KEY = 77
            const val ICON_REMOTE_KEY = 78

            // Zero-duplication 1-to-1 Semantic Settings Icons (v0.1.78)
            const val ICON_IMPORT_SUB = 81
            const val ICON_MANAGE_SUB = 82
            const val ICON_SOURCE_CHECK = 83
            const val ICON_QR_COMPANION = 84
            const val ICON_COMPANION_BOOT = 85
            const val ICON_REFRESH_SUBS = 86
            const val ICON_DAILY_AUTO = 87
            const val ICON_LIVE_EPG = 88
            const val ICON_ALIST_SERVER = 89
            const val ICON_MDBLIST_STAR = 90
            const val ICON_HTTPS_LOCK = 91
            const val ICON_UDPXY_GW = 92
            const val ICON_LIVE_SIGNAL = 93
            const val ICON_LIVE_MERGE = 94
            const val ICON_LIVE_DEINT = 95
            const val ICON_LIVE_CLOCK = 96
            const val ICON_HDMI_PASS = 97
            const val ICON_PURE_NAME = 98
            const val ICON_SCREENSAVER = 99
            const val ICON_HDR_TONEMAP = 100
            const val ICON_ANIME4K = 101
            const val ICON_HLS_PROXY = 102
            const val ICON_RUST_ENGINE = 103
            const val ICON_AAC_TRACK = 104
            const val ICON_DANMAKU_SRV = 105
            const val ICON_DANMU_FILTER = 106
            const val ICON_DANMU_STYLE = 107
            const val ICON_DANMU_AREA = 108
            const val ICON_EP_CARDS = 109
            const val ICON_SEEK_THUMB = 110
            const val ICON_EP_META = 111
            const val ICON_EP_SOURCE = 112
            const val ICON_FOCUS_SOUND = 113
            const val ICON_HUD_CLOCK = 114
            const val ICON_SLIM_BAR = 115
            const val ICON_START_SPEC = 116
            const val ICON_DOCK_POS = 117
            const val ICON_GLASS_TIER = 118
            const val ICON_CRASH_MAIL = 119
            const val ICON_UPDATE_CENTER = 120

            @JvmStatic
            fun kindForSetting(key: String?, title: String?): Int {
                val k = key ?: ""
                val t = title ?: ""

                // 1. Sidebar primary categories (exact key match)
                if (k == "settings-sources" || k == "settings-data") return ICON_SOURCES
                if (k == "settings-playback") return ICON_PLAYBACK
                if (k == "settings-subtitle-danmu") return ICON_SUBTITLE
                if (k == "settings-appearance") return ICON_APPEARANCE
                if (k == "settings-data-sync") return ICON_BACKUP_SAFE
                if (k == "settings-updates") return ICON_UPDATE_CLOUD

                // 2. Exact Prefs.* & settings-* / setting-* tag bindings (100% deterministic, zero collisions)
                when (k) {
                    "settings-import" -> return ICON_IMPORT_SUB
                    "settings-source-manager" -> return ICON_MANAGE_SUB
                    "settings-library-view" -> return ICON_GRID_COLS
                    "settings-source-check" -> return ICON_SOURCE_CHECK
                    "settings-qr-remote-console" -> return ICON_QR_COMPANION
                    Prefs.COMPANION_AUTO_START -> return ICON_COMPANION_BOOT
                    Prefs.SUBSCRIPTION_AUTO_UPDATE -> return ICON_DAILY_AUTO
                    "settings-live-import" -> return ICON_LIVE_TV
                    "settings-accounts" -> return ICON_NETDISK
                    Prefs.WEBVIEW_JS_FALLBACK -> return ICON_LINK_CODE
                    Prefs.EXPERIMENTAL_CSP -> return ICON_PLUGIN_EXT
                    Prefs.ONLY_ALLOW_HTTPS_PLUGINS -> return ICON_HTTPS_LOCK
                    Prefs.LIVE_HIGH_QUALITY -> return ICON_LIVE_SIGNAL
                    Prefs.LIVE_MERGE_SOURCES -> return ICON_LIVE_MERGE
                    Prefs.LIVE_DEINTERLACE_1080I -> return ICON_LIVE_DEINT
                    Prefs.TV_LIVE_TOP_RIGHT_CLOCK -> return ICON_LIVE_CLOCK
                    Prefs.TV_MPV_PASSTHROUGH -> return ICON_HDMI_PASS
                    Prefs.PLAYER_PREWARM -> return ICON_PREWARM_BOLT
                    Prefs.AUTO_PLAY_DETAIL -> return ICON_AUTO_PLAY
                    Prefs.AUTO_NEXT -> return ICON_AUTO_NEXT
                    Prefs.CLEAN_SOURCE_NAMES -> return ICON_PURE_NAME
                    Prefs.TV_PAUSE_SCREENSAVER -> return ICON_SCREENSAVER
                    Prefs.TUNNELED_PLAYBACK -> return ICON_HDR_TUNNEL
                    Prefs.ANIME4K_ENABLED -> return ICON_ANIME4K
                    Prefs.HLS_PROXY_ENABLED -> return ICON_HLS_PROXY
                    Prefs.HLS_AD_STRIP -> return ICON_AD_SCISSORS
                    Prefs.RUST_STREAM_ENGINE -> return ICON_RUST_ENGINE
                    Prefs.SOFTWARE_AUDIO -> return ICON_AUDIO_WAVE
                    Prefs.PREFER_AAC -> return ICON_AAC_TRACK
                    "settings-decoders" -> return ICON_DECODER_CHIP
                    Prefs.DANMAKU_DEFAULT -> return ICON_DANMAKU
                    "setting-danmu-panel" -> return ICON_DANMAKU_SRV
                    Prefs.TV_EPISODE_CARDS -> return ICON_EP_CARDS
                    Prefs.TV_EPISODE_METADATA -> return ICON_EP_META
                    "setting-episode-credits" -> return ICON_EP_SOURCE
                    Prefs.TV_DETAIL_ARTWORK, "settings-wallpaper" -> return ICON_WALLPAPER
                    Prefs.TV_FOCUS_SOUND -> return ICON_FOCUS_SOUND
                    Prefs.REDUCED_TRANSPARENCY -> return ICON_GLASS_BLUR
                    Prefs.REDUCED -> return ICON_MOTION_SPARK
                    Prefs.TV_PLAYER_TOP_RIGHT_HUD -> return ICON_HUD_CLOCK
                    "setting-ui_scale_percent", Prefs.UI_SCALE_PERCENT -> return ICON_UI_SCALE
                    "settings-history" -> return ICON_HISTORY_CLOCK
                    "settings-cloud-sync" -> return ICON_CLOUD_SYNC
                    "settings-backup" -> return ICON_BACKUP_SAFE
                    "settings-restore", "settings-restore-safe-copy" -> return ICON_RESTORE_IMPORT
                    "settings-cache-manager", "settings-clear-images" -> return ICON_CACHE_BROOM
                    "settings-clear-history", "settings-reset-history" -> return ICON_TRASH_CLEAR
                    "settings-reset" -> return ICON_FACTORY_RESET
                    "settings-logs" -> return ICON_DIAGNOSTIC_LOG
                    "settings-crash-feedback" -> return ICON_CRASH_MAIL
                    "settings-update-full" -> return ICON_UPDATE_CENTER
                }

                // Prefix/contains key checks for dynamic setting-* tags
                if (k.contains(Prefs.TV_GLASS_TIER)) return ICON_GLASS_TIER
                if (k.contains(Prefs.TV_DOCK_POSITION)) return ICON_DOCK_POS
                if (k.contains(Prefs.TV_PLAYER_TOOLBAR_ORDER)) return ICON_TOOLBAR_ORDER
                if (k.contains(Prefs.SUBTITLE_SIZE) || k.contains(Prefs.SUBTITLE_STYLE)) return ICON_SUBTITLE
                if (k.contains("settings-appearance")) return ICON_APPEARANCE
                if (k.contains("settings-subtitle-danmu")) return ICON_SUBTITLE
                if (k.contains("settings-playback")) return ICON_PLAYBACK
                if (k.contains("settings-data-sync")) return ICON_BACKUP_SAFE
                if (k.contains("settings-updates")) return ICON_UPDATE_CLOUD

                // 3. Semantic Chinese title fallbacks (Cat 1-6)
                if (t.contains("导入订阅") || t.contains("导入或更新配置源")) return ICON_IMPORT_SUB
                if (t.contains("管理订阅") || t.contains("已添加源")) return ICON_MANAGE_SUB
                if (t.contains("片库视图")) return ICON_GRID_COLS
                if (t.contains("搜索源核验") || t.contains("连通性")) return ICON_SOURCE_CHECK
                if ((t.contains("开机自启") || t.contains("开机自动")) && t.contains("伴侣")) return ICON_COMPANION_BOOT
                if (t.contains("手机伴侣") || t.contains("扫码")) return ICON_QR_COMPANION
                if (t.contains("立即刷新")) return ICON_REFRESH_SUBS
                if (t.contains("每天自动更新")) return ICON_DAILY_AUTO
                if (t.contains("节目单") || t.contains("EPG")) return ICON_LIVE_EPG
                if (t.contains("AList") || t.contains("alist")) return ICON_ALIST_SERVER
                if (t.contains("存储权限") || t.contains("Cookie")) return ICON_FOLDER_FILE
                if (t.contains("TMDB") || t.contains("刮削")) return ICON_TMDB_KEY
                if (t.contains("MDBList") || t.contains("评分")) return ICON_MDBLIST_STAR
                if (t.contains("WebView") || t.contains("JS 源")) return ICON_LINK_CODE
                if (t.contains("HTTPS")) return ICON_HTTPS_LOCK
                if (t.contains("udpxy") || t.contains("组播")) return ICON_UDPXY_GW
                if (t.contains("IPv6") || t.contains("最高画质")) return ICON_LIVE_SIGNAL
                if (t.contains("聚合") || t.contains("合并")) return ICON_LIVE_MERGE
                if (t.contains("1080i") || t.contains("抗撕裂")) return ICON_LIVE_DEINT
                if (t.contains("常显时间") || (t.contains("直播") && t.contains("时间"))) return ICON_LIVE_CLOCK

                if (t.contains("HDMI") || t.contains("直通")) return ICON_HDMI_PASS
                if (t.contains("纯净片源") || t.contains("纯净名称")) return ICON_PURE_NAME
                if (t.contains("屏保")) return ICON_SCREENSAVER
                if (t.contains("色调映射") || t.contains("libplacebo")) return ICON_HDR_TONEMAP
                if (t.contains("Anime4K") || t.contains("超分")) return ICON_ANIME4K
                if (t.contains("HLS") || t.contains("分片代理") || t.contains("伪装分片")) return ICON_HLS_PROXY
                if (t.contains("Rust")) return ICON_RUST_ENGINE
                if (t.contains("AAC")) return ICON_AAC_TRACK

                if (t.contains("弹幕服务") || t.contains("弹幕设置")) return ICON_DANMAKU_SRV
                if (t.contains("屏蔽") || t.contains("过滤")) return ICON_DANMU_FILTER
                if (t.contains("弹幕字号") || (t.contains("弹幕") && t.contains("样式"))) return ICON_DANMU_STYLE
                if (t.contains("显示区域") || t.contains("弹幕区域")) return ICON_DANMU_AREA
                if (t.contains("弹幕")) return ICON_DANMAKU

                if (t.contains("选集详情卡")) return ICON_EP_CARDS
                if (t.contains("快进预览")) return ICON_SEEK_THUMB
                if (t.contains("补充分集")) return ICON_EP_META
                if (t.contains("分集资料来源")) return ICON_EP_SOURCE
                if (t.contains("轻触音效") || t.contains("焦点音效")) return ICON_FOCUS_SOUND
                if (t.contains("右上角") && t.contains("时间")) return ICON_HUD_CLOCK
                if (t.contains("细进度条") || t.contains("常驻")) return ICON_SLIM_BAR
                if (t.contains("规格提示") || t.contains("画质规格")) return ICON_START_SPEC
                if (t.contains("导航栏位置")) return ICON_DOCK_POS
                if (t.contains("毛玻璃质感") || t.contains("质感等级")) return ICON_GLASS_TIER

                if (t.contains("崩溃") || t.contains("反馈")) return ICON_CRASH_MAIL
                if (t.contains("更新中心")) return ICON_UPDATE_CENTER
                if (t.contains("自动更新策略") || t.contains("更新")) return ICON_UPDATE_CLOUD

                if (t.contains("同步") || t.contains("WebDAV")) return ICON_CLOUD_SYNC
                if (t.contains("网盘")) return ICON_NETDISK
                if (t.contains("直播")) return ICON_LIVE_TV
                if (t.contains("工具条") || t.contains("按钮顺序")) return ICON_TOOLBAR_ORDER
                if (t.contains("线路") || t.contains("切换")) return ICON_SWITCH_SOURCE
                if (t.contains("扩展")) return ICON_PLUGIN_EXT
                if (t.contains("还原") || t.contains("导入")) return ICON_RESTORE_IMPORT
                if (t.contains("备份") || t.contains("导出")) return ICON_BACKUP_SAFE
                if (t.contains("日志") || t.contains("诊断")) return ICON_DIAGNOSTIC_LOG
                if (t.contains("缓存")) return ICON_CACHE_BROOM
                if (t.contains("清除") || t.contains("清空") || t.contains("重置观看历史")) return ICON_TRASH_CLEAR
                if (t.contains("恢复") || t.contains("重置")) return ICON_FACTORY_RESET
                if (t.contains("历史")) return ICON_HISTORY_CLOCK
                if (k.contains(Prefs.REPEAT_MODE) || t.contains("循环")) return ICON_REPEAT_LOOP
                if (k.contains(Prefs.SHOW_HERO_BANNER) || t.contains("推荐卡片") || t.contains("首推") || t.contains("巨幕")) return ICON_HERO_CARD
                if (k.contains(Prefs.UI_SCALE_PERCENT) || t.contains("界面大小") || t.contains("缩放")) return ICON_UI_SCALE
                if (k.contains(Prefs.NAV_SCALE_PERCENT) || t.contains("导航栏")) return ICON_NAV_FONT
                if (k.contains(Prefs.HOME_COLUMNS) || t.contains("每行海报")) return ICON_GRID_COLS
                if (k.contains(Prefs.HOME_AMBIENT) || t.contains("柔光") || t.contains("压暗")) return ICON_AMBIENT_GLOW
                if (k.contains("wallpaper") || t.contains("壁纸") || t.contains("海报背景")) return ICON_WALLPAPER
                if (k.contains(Prefs.REDUCED_TRANSPARENCY) || t.contains("透明") || t.contains("玻璃")) return ICON_GLASS_BLUR
                if (k.contains(Prefs.REDUCED) || k.contains(Prefs.STARTUP_ANIMATION) || t.contains("动画") || t.contains("动态")) return ICON_MOTION_SPARK
                if (k.contains(Prefs.VIDEO_OUTPUT) || k.contains(Prefs.TUNNELED_PLAYBACK) || t.contains("HDR") || t.contains("画面输出")) return ICON_HDR_TUNNEL
                if (k.contains(Prefs.PLAYER_PREWARM) || t.contains("预热") || t.contains("加速")) return ICON_PREWARM_BOLT
                if (k.contains(Prefs.PLAYER_ENGINE) || t.contains("播放器")) return ICON_ENGINE_CORE
                if (k.contains(Prefs.DECODER_MODE) || k.contains("decoders") || t.contains("解码")) return ICON_DECODER_CHIP
                if (k.contains(Prefs.AUDIO_EFFECT) || k.contains(Prefs.LOUDNESS_BOOST) || t.contains("音效") || t.contains("响度")) return ICON_AUDIO_BOOST
                if (k.contains(Prefs.SOFTWARE_AUDIO) || t.contains("音轨") || t.contains("音频")) return ICON_AUDIO_WAVE
                if (k.contains(Prefs.PICTURE_EFFECT) || t.contains("色彩") || t.contains("画质")) return ICON_COLOR_PALETTE
                if (k.contains(Prefs.ASPECT) || t.contains("画面比例")) return ICON_ASPECT_RATIO
                if (k.contains(Prefs.BUFFER_SECONDS) || t.contains("缓冲")) return ICON_BUFFER_WAVES
                if (k.contains(Prefs.SEARCH_THREADS) || t.contains("线程") || t.contains("并发")) return ICON_THREADS_CPU
                if (k.contains(Prefs.SEARCH_TIMEOUT) || t.contains("超时")) return ICON_TIMEOUT_TIMER
                if (k.contains(Prefs.PLAY_SPEED) || t.contains("倍速") || t.contains("速度")) return ICON_SPEED_GAUGE
                if (k.contains(Prefs.AUTO_PLAY_DETAIL) || t.contains("自动播放")) return ICON_AUTO_PLAY
                if (k.contains(Prefs.AUTO_NEXT) || t.contains("下一集") || t.contains("连播")) return ICON_AUTO_NEXT
                if (k.contains(Prefs.HLS_AD_STRIP) || t.contains("m3u8") || t.contains("广告")) return ICON_AD_SCISSORS
                if (k.contains(Prefs.SKIP_INTRO) || k.contains(Prefs.SKIP_OUTRO) || t.contains("跳过片")) return ICON_SKIP_TIMELINE
                if (t.contains("字幕")) return ICON_SUBTITLE
                if (t.contains("遥控") || t.contains("按键") || t.contains("快捷")) return ICON_REMOTE_KEY
                return ICON_SOURCES
            }
        }
    }
}
