/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import com.poixtig.kino.core.KinoAppHost

/** One continuous glass lens follows selection; buttons never cross-fade their backgrounds. */
internal class GlassSelection(
    @JvmField val a: KinoAppHost,
    @JvmField val owner: ViewGroup,
    @JvmField val cornerDp: Float,
    @JvmField val subtle: Boolean,
    @JvmField val navigationLens: Boolean,
) {
    @JvmField val left: MotionSpring
    @JvmField val top: MotionSpring
    @JvmField val right: MotionSpring
    @JvmField val bottom: MotionSpring
    @JvmField val bounds = RectF()
    @JvmField val drawing = RectF()
    @JvmField val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val shaderMatrix = Matrix()
    @JvmField val fillShader: LinearGradient
    @JvmField val strokeShader: LinearGradient
    @JvmField var target: View? = null
    @JvmField var animator: MotionLoop.Step? = null
    @JvmField var positioned = false

    constructor(activity: KinoAppHost, parent: ViewGroup) : this(activity, parent, -1f, false, false)

    constructor(
        activity: KinoAppHost,
        parent: ViewGroup,
        cornerDp: Float,
        subtle: Boolean,
    ) : this(activity, parent, cornerDp, subtle, false)

    init {
        val speed = if (a.isTvMode()) 19.5f else 38f
        val settle = 0.25f
        left = MotionSpring(0f, speed, settle)
        top = MotionSpring(0f, speed, settle)
        right = MotionSpring(0f, speed, settle)
        bottom = MotionSpring(0f, speed, settle)
        fillShader =
            if (subtle) {
                LinearGradient(
                    0f,
                    0f,
                    1f,
                    1f,
                    if (navigationLens) {
                        intArrayOf(0x52ffffff, 0x2ef5f5f7, 0x42ffffff)
                    } else {
                        intArrayOf(0x2affffff, 0x16ffffff, 0x1effffff)
                    },
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            } else {
                LinearGradient(
                    0f,
                    0f,
                    1f,
                    1f,
                    intArrayOf(0x58ffffff, 0x24f0f0f3, 0x36e6e6eb),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
        strokeShader =
            if (subtle) {
                LinearGradient(
                    0f,
                    0f,
                    1f,
                    1f,
                    if (navigationLens) {
                        intArrayOf(0xb8f5f5f7.toInt(), 0x44dcdce2, 0x72c8c8d0)
                    } else {
                        intArrayOf(0x54ffffff, 0x1effffff, 0x32ffffff)
                    },
                    null,
                    Shader.TileMode.CLAMP,
                )
            } else {
                LinearGradient(
                    0f,
                    0f,
                    1f,
                    1f,
                    intArrayOf(0xeeffffff.toInt(), 0x38e2e2e8, 0x96f0f0f5.toInt()),
                    null,
                    Shader.TileMode.CLAMP,
                )
            }
        owner.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    refresh()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    stop()
                }
            },
        )
    }

    fun select(view: View?) {
        target = view
        refresh()
    }

    fun snapToTarget() {
        positioned = false
        refresh()
    }

    fun stop() {
        val current = animator
        if (current != null) MotionLoop.remove(current)
        animator = null
    }

    fun refresh() {
        val tView = target ?: return
        if (tView.parent !== owner || tView.width == 0) return
        val inset = a.dpPx(1f).toFloat()
        val l = tView.left + inset
        val t = tView.top + inset
        val r = tView.right - inset
        val b = tView.bottom - inset
        if (!positioned || a.isReducedMotion || !owner.isAttachedToWindow) {
            stop()
            left.snap(l)
            top.snap(t)
            right.snap(r)
            bottom.snap(b)
            positioned = true
        } else {
            left.target(l)
            top.target(t)
            right.target(r)
            bottom.target(b)
            if (animator == null &&
                (left.step(0f) || top.step(0f) || right.step(0f) || bottom.step(0f))
            ) {
                val step =
                    MotionLoop.Step { seconds ->
                        if (!owner.isAttachedToWindow) {
                            animator = null
                            return@Step false
                        }
                        var moving = left.step(seconds)
                        moving = moving or top.step(seconds)
                        moving = moving or right.step(seconds)
                        moving = moving or bottom.step(seconds)
                        owner.invalidate()
                        if (!moving) animator = null
                        moving
                    }
                animator = step
                MotionLoop.add(step)
            }
        }
        owner.invalidate()
    }

    fun draw(canvas: Canvas) {
        val tView = target
        if (!positioned || tView == null || tView.parent !== owner) return
        bounds.set(left.value, top.value, right.value, bottom.value)
        drawing.set(bounds)
        if (!subtle) {
            // A small stretch preserves the impression of one deforming lens on fast reversals.
            val stretchX = minOf(a.dpPx(7f).toFloat(), abs(left.velocity + right.velocity) * 0.00065f)
            val stretchY = minOf(a.dpPx(4f).toFloat(), abs(top.velocity + bottom.velocity) * 0.00065f)
            drawing.inset(-stretchX, -stretchY)
        } else if (a.isTvMode()) {
            // Subtle kinetic stretch keeps horizontal/vertical TV nav glides crisp and responsive.
            val stretchX =
                minOf(a.dpPx(2.5f).toFloat(), abs(left.velocity + right.velocity) * 0.00028f)
            val stretchY =
                minOf(a.dpPx(2.0f).toFloat(), abs(top.velocity + bottom.velocity) * 0.00028f)
            drawing.inset(-stretchX, -stretchY)
        }
        val maxRadius = minOf(drawing.width(), drawing.height()) * 0.5f
        val radius = if (cornerDp > 0f) minOf(a.dpPx(cornerDp).toFloat(), maxRadius) else maxRadius
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false) == true
        if (navigationLens && (a.isReducedMotion || reducedTransparency)) {
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color = 0xff2a2a30.toInt()
            canvas.drawRoundRect(drawing, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(1, a.dpPx(1.25f)).toFloat()
            paint.color = 0xfff0f0f3.toInt()
            canvas.drawRoundRect(drawing, radius, radius, paint)
            return
        }
        // On Android TV, render a single crisp translucent glass plate without per-frame
        // LinearGradient matrix shader uploads so nav bar & tab glides stay locked at 60fps.
        if (a.isTvMode()) {
            val activeFocus = owner.hasFocus()
            paint.shader = null
            paint.style = Paint.Style.FILL
            paint.color =
                if (navigationLens) {
                    if (activeFocus) 0x48f5f5f7 else 0x20ffffff
                } else {
                    if (activeFocus) 0x38ffffff else 0x24ffffff
                }
            canvas.drawRoundRect(drawing, radius, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth =
                maxOf(1, a.dpPx(if (navigationLens) (if (activeFocus) 1.6f else 1.0f) else 1.0f))
                    .toFloat()
            paint.color =
                if (navigationLens) {
                    if (activeFocus) 0xe6f5f5f7.toInt() else 0x4cffffff
                } else {
                    if (activeFocus) 0xa0ffffff.toInt() else 0x54ffffff
                }
            canvas.drawRoundRect(drawing, radius, radius, paint)
            if (!reducedTransparency) {
                paint.strokeWidth = maxOf(1, a.dpPx(0.85f)).toFloat()
                paint.color = if (activeFocus) 0x36ffffff else 0x1affffff
                val lineInset =
                    minOf(drawing.width() * 0.25f, maxOf(a.dpPx(6f).toFloat(), radius * 0.6f))
                val topY = drawing.top + maxOf(1, a.dpPx(1.5f)).toFloat()
                canvas.drawLine(
                    drawing.left + lineInset,
                    topY,
                    drawing.right - lineInset,
                    topY,
                    paint,
                )
            }
            return
        }
        val w = maxOf(1f, drawing.width())
        val h = maxOf(1f, drawing.height())
        shaderMatrix.setScale(w, h)
        shaderMatrix.postTranslate(drawing.left, drawing.top)
        fillShader.setLocalMatrix(shaderMatrix)
        strokeShader.setLocalMatrix(shaderMatrix)
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.shader = fillShader
        canvas.drawRoundRect(drawing, radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = maxOf(1, a.dpPx(if (subtle) 1f else 1.1f)).toFloat()
        paint.shader = strokeShader
        canvas.drawRoundRect(drawing, radius, radius, paint)
        paint.shader = null
        if (!subtle || navigationLens) {
            paint.strokeWidth = maxOf(1, a.dpPx(0.65f)).toFloat()
            paint.color = 0x25ffffff
            val inset = a.dpPx(2f).toFloat()
            drawing.inset(inset, inset)
            canvas.drawRoundRect(drawing, radius, radius, paint)
        }
    }
}
