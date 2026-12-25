// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** Shared frame clock and velocity-preserving focus/press springs. No layout animation. */
internal object FocusMotion {
    const val TV_SPRING_FREQ = TvDesignTokens.TV_SPRING_FREQ
    const val TV_SPRING_THRESH = TvDesignTokens.TV_SPRING_THRESH
    const val RAPID_KEY_REPEAT_WINDOW_MS = 105L
    private const val BOUNDARY_NUDGE_COOLDOWN_MS = 220L

    @Volatile
    private var lastRapidKeyRepeatMs = 0L
    private var lastBoundaryNudgeMs = 0L
    private var lastBoundaryViewHash = 0
    private var tvDecelCache: DecelerateInterpolator? = null
    private var tvSpringCurveCache: Interpolator? = null

    @JvmStatic
    fun noteRapidKeyRepeat() {
        lastRapidKeyRepeatMs = SystemClock.uptimeMillis()
    }

    @JvmStatic
    fun shouldDowngradeForKeyRepeat(nowMs: Long, lastRepeatMs: Long): Boolean {
        if (lastRepeatMs <= 0L) return false
        val delta = nowMs - lastRepeatMs
        return delta in 0L until RAPID_KEY_REPEAT_WINDOW_MS
    }

    @JvmStatic
    fun isRapidKeyRepeatActive(): Boolean =
        shouldDowngradeForKeyRepeat(SystemClock.uptimeMillis(), lastRapidKeyRepeatMs)

    @JvmStatic
    fun isDpadDirectionKey(keyCode: Int): Boolean =
        KinoFocusMotionPolicySupport.isDpadDirectionKey(keyCode)

    @JvmStatic
    fun isBoundaryFeedbackEligible(a: KinoAppHost?, focused: View?): Boolean =
        KinoFocusMotionPolicySupport.isBoundaryFeedbackEligible(a, focused)

    @JvmStatic
    fun findScrollableAncestor(view: View?): View? =
        KinoFocusMotionPolicySupport.findScrollableAncestor(view)

    @JvmStatic
    fun applyZeroShadowOutline(view: View?) {
        KinoFocusMotionPolicySupport.applyZeroShadowOutline(view)
    }

    fun interface ProgressCallback {
        fun apply(progress: Float)
    }

    class SpringHandle(
        @JvmField val a: KinoAppHost?,
        @JvmField val view: View,
        scaleGain: Float,
        @JvmField val callback: ProgressCallback?
    ) {
        @JvmField val spring = MotionSpring(0f, TV_SPRING_FREQ, TV_SPRING_THRESH)
        @JvmField val scaleGain: Float = maxOf(1f, scaleGain)
        @JvmField var animator: MotionLoop.Step? = null
        @JvmField var focused = false

        init {
            UiCompat.setDefaultFocusHighlightEnabled(view, false)
            if (a != null && a.isTvMode()) {
                applyZeroShadowOutline(view)
            }
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    unclipAncestors(v)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    stop()
                    spring.snap(if (focused) 1f else 0f)
                    applyFrame()
                }
            })
            applyFrame()
        }

        fun stop() {
            animator?.let { MotionLoop.remove(it) }
            animator = null
        }

        fun setFocused(nextFocused: Boolean) {
            focused = nextFocused
            spring.target(if (nextFocused) 1f else 0f)
            if (nextFocused) unclipAncestors(view)
            val reduced = isReducedMotion(a)
            if (reduced || isRapidKeyRepeatActive() || !view.isAttachedToWindow) {
                stop()
                spring.snap(spring.target)
                applyFrame()
                return
            }
            if (animator == null && spring.step(0f)) {
                val loopStep = MotionLoop.Step { seconds ->
                    if (!view.isAttachedToWindow) {
                        animator = null
                        return@Step false
                    }
                    if (isReducedMotion(a)) {
                        spring.snap(spring.target)
                        applyFrame()
                        animator = null
                        return@Step false
                    }
                    val moving = spring.step(seconds)
                    applyFrame()
                    if (!moving) animator = null
                    moving
                }
                animator = loopStep
                MotionLoop.add(loopStep)
            } else {
                applyFrame()
            }
        }

        fun refresh() {
            applyFrame()
        }

        private fun applyFrame() {
            val p = spring.value.coerceIn(0f, 1f)
            val reduced = isReducedMotion(a)
            val scale = if (reduced) 1f else (1f + (scaleGain - 1f) * p)
            if (view.scaleX != scale) view.scaleX = scale
            if (view.scaleY != scale) view.scaleY = scale
            if (a != null) {
                val tz = if (!reduced && !a.isTvMode() && scaleGain > 1.001f) p * a.dpPx(2f) else 0f
                if (view.translationZ != tz) view.translationZ = tz
                val ty = if (!reduced && a.isTvMode() && scaleGain > 1.02f) p * a.dpPx(TvDesignTokens.MEDIA_CARD_LIFT_DP) else 0f
                if (view.translationY != ty) view.translationY = ty
            }
            callback?.apply(p)
        }
    }

    @JvmStatic
    fun bindCustomSpring(
        a: KinoAppHost?,
        view: View,
        scaleGain: Float,
        callback: ProgressCallback?
    ): SpringHandle = SpringHandle(a, view, scaleGain, callback)

    private fun tvDecel(): DecelerateInterpolator =
        tvDecelCache ?: DecelerateInterpolator().also { tvDecelCache = it }

    @JvmStatic
    fun tvSpringCurve(): Interpolator =
        tvSpringCurveCache ?: (if (Build.VERSION.SDK_INT >= 21) {
            PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
        } else {
            tvDecel()
        }).also { tvSpringCurveCache = it }

    class State {
        @JvmField val background = GradientDrawable()
        @JvmField val emphasis = MotionSpring(0f, TV_SPRING_FREQ, TV_SPRING_THRESH)
        @JvmField val compression = MotionSpring(0f, 36f, 0.0025f)
        @JvmField var animator: MotionLoop.Step? = null
        @JvmField var targetColor = 0
        @JvmField var color = 0
        @JvmField var stroke = 0
        @JvmField var text = 0
        @JvmField var normal = 0
        @JvmField var active = 0
        @JvmField var idleText = 0
        @JvmField var activeText = 0
        @JvmField var radiusPx = 0
        @JvmField var appliedRadiusPx = -1
        @JvmField var strokeWidthPx = -1
        @JvmField var scale = 1f
        @JvmField var elevation = 0f
        @JvmField var gain = 1f
        @JvmField var ready = false
        @JvmField var pressed = false
        @JvmField var border = false
        @JvmField var unclipped = false
        @JvmField var tvMode = false
    }

    @JvmStatic
    fun lerpColor(start: Int, end: Int, fraction: Float): Int =
        KinoFocusMotionPolicySupport.lerpColor(start, end, fraction)

    @JvmStatic
    fun hasDirectScrollChild(g: ViewGroup?): Boolean =
        g != null && KinoFocusMotionPolicySupport.hasDirectScrollChild(g)

    @JvmStatic
    fun unclipAncestors(view: View?) {
        KinoFocusMotionPolicySupport.unclipAncestors(view)
    }

    @JvmStatic
    fun state(view: View): State {
        UiCompat.setDefaultFocusHighlightEnabled(view, false)
        val existing = view.getTag(R.id.focus_motion) as? State
        if (existing != null) return existing
        val created = State()
        view.setTag(R.id.focus_motion, created)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                unclipAncestors(v)
                created.unclipped = true
            }

            override fun onViewDetachedFromWindow(v: View) {
                cancel(created)
                v.animate().cancel()
                created.pressed = false
                created.unclipped = false
                created.compression.snap(0f)
                v.alpha = 1f
            }
        })
        return created
    }

    @JvmStatic
    fun cancel(state: State) {
        state.animator?.let { MotionLoop.remove(it) }
        state.animator = null
    }

    @JvmStatic
    fun style(
        a: KinoAppHost?,
        view: View,
        focused: Boolean,
        normal: Int,
        active: Int,
        radius: Int,
        idleText: Int,
        activeText: Int,
        border: Boolean,
        gain: Float
    ) {
        val state = state(view)
        if (!state.unclipped) {
            unclipAncestors(view)
            if (view.isAttachedToWindow) state.unclipped = true
        }
        if (state.strokeWidthPx < 0) {
            state.strokeWidthPx =
                maxOf(1, (view.resources.displayMetrics.density * 2f).roundToInt())
        }
        if (!state.ready) {
            state.ready = true
            state.color = normal
            state.text = idleText
            state.stroke = 0x00f5f5f7
            state.background.setColor(normal)
            state.background.setStroke(state.strokeWidthPx, state.stroke)
            view.animate().cancel()
        }
        state.targetColor = if (focused) active else normal
        state.normal = normal
        state.active = active
        state.idleText = idleText
        state.activeText = activeText
        state.border = border
        state.gain = gain
        state.tvMode = a != null && a.isTvMode()
        if (state.tvMode) applyZeroShadowOutline(view)
        state.radiusPx =
            a?.dpPx(radius.toFloat()) ?: (radius * view.resources.displayMetrics.density).roundToInt()
        if (state.appliedRadiusPx != state.radiusPx && view.width == 0) {
            state.appliedRadiusPx = state.radiusPx
            state.background.cornerRadius = state.radiusPx.toFloat()
        }
        if (view.background !== state.background) view.background = state.background
        if (!focused) {
            state.pressed = false
            state.compression.target(0f)
        }
        state.emphasis.target(if (focused) 1f else 0f)
        transition(a, view, state)
    }

    @JvmStatic
    fun isReducedMotion(a: KinoAppHost?): Boolean =
        a != null && (a.isReducedMotion || a.hostPrefs.getBoolean(Prefs.REDUCED, false))

    @JvmStatic
    fun resolveScale(gain: Float, emphasis: Float, compression: Float, reduced: Boolean): Float =
        KinoFocusMotionPolicySupport.resolveScale(gain, emphasis, compression, reduced)

    @JvmStatic
    fun resolveStrokeColor(border: Boolean, emphasis: Float, reduced: Boolean): Int =
        KinoFocusMotionPolicySupport.resolveStrokeColor(border, emphasis, reduced)

    @JvmStatic
    fun transition(a: KinoAppHost?, view: View, state: State) {
        val reduced = isReducedMotion(a)
        if (a != null && a.isTvMode()) {
            state.tvMode = true
            applyZeroShadowOutline(view)
        }
        if (reduced || (!state.pressed && isRapidKeyRepeatActive()) || !view.isAttachedToWindow) {
            cancel(state)
            view.animate().cancel()
            state.emphasis.snap(state.emphasis.target)
            state.compression.snap(state.compression.target)
            paint(a, view, state, reduced)
            return
        }
        if (!state.emphasis.step(0f) && !state.compression.step(0f)) {
            paint(a, view, state, false)
            return
        }
        if (state.animator != null) return
        val loopStep = MotionLoop.Step { seconds ->
            if (!view.isAttachedToWindow) {
                state.animator = null
                return@Step false
            }
            if (isReducedMotion(a)) {
                state.emphasis.snap(state.emphasis.target)
                state.compression.snap(state.compression.target)
                paint(a, view, state, true)
                state.animator = null
                return@Step false
            }
            var moving = state.emphasis.step(seconds)
            moving = moving or state.compression.step(seconds)
            paint(a, view, state, false)
            if (!moving) state.animator = null
            moving
        }
        state.animator = loopStep
        MotionLoop.add(loopStep)
    }

    @JvmStatic
    fun paint(view: View, state: State, reduced: Boolean) {
        paint(null, view, state, reduced)
    }

    @JvmStatic
    fun paint(a: KinoAppHost?, view: View, state: State, reduced: Boolean) {
        val f = state.emphasis.value.coerceIn(0f, 1f)
        val p = state.compression.value.coerceIn(0f, 1f)
        val color = lerpColor(state.normal, state.active, f)
        val outline = resolveStrokeColor(state.border, f, reduced)
        val activeResolved =
            KinoFocusMotionPolicySupport.resolveActiveTextColor(view, state.active, state.activeText)
        val text = if (reduced) {
            if (f < 0.5f) state.idleText else activeResolved
        } else {
            lerpColor(state.idleText, activeResolved, f)
        }
        val effectiveGain =
            KinoFocusMotionPolicySupport.resolveEffectiveGain(a, view, state.gain)
        if (a != null) {
            applyZeroShadowOutline(view)
            val tz = if (!reduced && !state.tvMode && effectiveGain > 1.001f) f * a.dpPx(3f) else 0f
            if (view.translationZ != tz) view.translationZ = tz
            val ty = if (!reduced && state.tvMode && effectiveGain > 1.02f) f * a.dpPx(TvDesignTokens.MEDIA_CARD_LIFT_DP) else 0f
            if (view.translationY != ty) view.translationY = ty
        }
        apply(
            view,
            state,
            color,
            outline,
            text,
            resolveScale(effectiveGain, f, p, reduced),
            0f,
            1f - 0.1f * p
        )
    }

    @JvmStatic
    fun apply(
        view: View,
        state: State,
        color: Int,
        stroke: Int,
        text: Int,
        scale: Float,
        elevation: Float,
        alpha: Float
    ) {
        if (state.color != color) {
            state.background.setColor(color)
            state.color = color
        }
        val maxRadius = if (view.width > 0 && view.height > 0) {
            minOf(view.width, view.height) / 2
        } else {
            state.radiusPx
        }
        val effectiveRadius = minOf(state.radiusPx, maxRadius)
        if (state.stroke != stroke) {
            val newAlpha = Color.alpha(stroke)
            val oldAlpha = Color.alpha(state.stroke)
            val endpoint = newAlpha == 0 ||
                stroke == MotionTokens.TV_FOCUS_STROKE_ARGB ||
                abs(newAlpha - oldAlpha) >= 8
            if (endpoint) {
                val sw = if (state.strokeWidthPx > 0) {
                    state.strokeWidthPx
                } else {
                    maxOf(1, (view.resources.displayMetrics.density * 2f).roundToInt())
                }
                state.background.setStroke(sw, stroke)
                state.stroke = stroke
            }
        }
        if (state.appliedRadiusPx != effectiveRadius) {
            state.background.cornerRadius = effectiveRadius.toFloat()
            state.appliedRadiusPx = effectiveRadius
        }
        if (view is TextView && view.currentTextColor != text) {
            view.setTextColor(text)
        }
        if (view.scaleX != scale) view.scaleX = scale
        if (view.scaleY != scale) view.scaleY = scale
        if (view.elevation != elevation) view.elevation = elevation
        if (view.alpha != alpha) view.alpha = alpha
        state.text = text
        state.scale = scale
        state.elevation = elevation
    }

    @JvmStatic
    fun press(a: KinoAppHost?, view: View, pressed: Boolean) {
        val state = view.getTag(R.id.focus_motion) as? State ?: return
        if (state.pressed == pressed) return
        state.pressed = pressed
        state.compression.target(if (pressed) 1f else 0f)
        transition(a, view, state)
    }

    @JvmStatic
    fun key(a: KinoAppHost?, view: View, key: Int, event: KeyEvent) {
        if (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) {
            press(a, view, event.action == KeyEvent.ACTION_DOWN)
        }
    }

    /**
     * Tactile 5.5dp Apple TV-style damped boundary nudge + muted boundary audio cue when D-pad hits
     * a navigation edge, preventing the "frozen remote" perception.
     */
    @JvmStatic
    fun nudgeBoundary(a: KinoAppHost?, view: View?, keyCode: Int) {
        if (a == null || view == null || !isBoundaryFeedbackEligible(a, view)) return
        TvFocusSound.onBoundaryHit(a)
        if (isReducedMotion(a)) return
        val now = SystemClock.uptimeMillis()
        val hash = System.identityHashCode(view)
        if (hash == lastBoundaryViewHash && now - lastBoundaryNudgeMs < BOUNDARY_NUDGE_COOLDOWN_MS) {
            return
        }
        lastBoundaryViewHash = hash
        lastBoundaryNudgeMs = now
        val d = a.dpPx(5.5f).toFloat()
        var dx = 0f
        var dy = 0f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> dx = -d
            KeyEvent.KEYCODE_DPAD_RIGHT -> dx = d
            KeyEvent.KEYCODE_DPAD_UP -> dy = -d
            KeyEvent.KEYCODE_DPAD_DOWN -> dy = d
            else -> return
        }
        view.animate().cancel()
        view.animate()
            .translationX(dx)
            .translationY(dy)
            .setDuration(65L)
            .setInterpolator(tvDecel())
            .withEndAction {
                if (view.isAttachedToWindow) {
                    view.animate()
                        .translationX(0f)
                        .translationY(0f)
                        .setDuration(135L)
                        .setInterpolator(tvSpringCurve())
                        .start()
                } else {
                    view.translationX = 0f
                    view.translationY = 0f
                }
            }
            .start()
    }
}
