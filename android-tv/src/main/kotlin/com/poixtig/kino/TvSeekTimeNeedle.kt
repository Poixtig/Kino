// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.SeekBar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Apple TV+ Minimal Floating Scrubber (Scheme A — Obsidian Pearl palette):
 * - Clean expanding white progress track (6dp) + buffered track + luminous Pearl thumb (15dp).
 * - Floating Obsidian glass pill anchored directly above the thumb (clamped within bounds),
 *   showing animated direction chevrons (`›››` / `‹‹‹`), tabular target time, and delta badge.
 * - Crisp below-track elapsed & total timestamps with a soft bottom-only legibility scrim.
 * - Strict single-instance layer deduplication so duplicate seek overlays can never stack.
 */
internal class TvSeekTimeNeedle(
    private val host: MainActivity,
    private val timeline: SeekBar,
) : ViewTreeObserver.OnPreDrawListener {
    private val layer: FrameLayout = host.playbackLayer!!
    private val ui = Handler(Looper.getMainLooper())
    private val safe = Rect()
    private val visible = Rect()
    private val origin = IntArray(2)
    private val decorOrigin = IntArray(2)
    private val fadeInterp = DecelerateInterpolator(1.6f)

    private var scrubberView: MinimalFloatingScrubberView? = null

    private var active: Boolean = false
    private var shown: Boolean = false
    private var fadingIn: Boolean = false
    private var position: Int = 0
    private var originPosition: Int = 0
    private var duration: Int = 0
    private var lastDir: Int = 1

    private val delayedEndTask = Runnable { end() }

    fun update(positionMs: Int, durationMs: Int) {
        if (durationMs <= 0) {
            end()
            return
        }
        ui.removeCallbacks(delayedEndTask)
        val clamped = positionMs.coerceIn(0, durationMs)
        if (!active) {
            active = true
            val currentPos = try {
                host.player?.getCurrentPosition()?.coerceIn(0, durationMs) ?: clamped
            } catch (_: Throwable) {
                clamped
            }
            originPosition = currentPos
            layer.viewTreeObserver.addOnPreDrawListener(this)
        }
        val prevPos = this.position
        val wasActive = active && shown
        this.duration = durationMs
        this.position = clamped
        if (!wasActive) {
            if (clamped != originPosition) {
                lastDir = if (clamped >= originPosition) 1 else -1
            }
        } else if (clamped != prevPos) {
            val newDir = if (clamped > prevPos) 1 else -1
            if (newDir != lastDir) {
                originPosition = prevPos
            }
            lastDir = newDir
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position

        val bufferedMs = timeline.secondaryProgress.coerceIn(0, duration)
        ensureView()
        val view = scrubberView ?: return
        view.updateTarget(
            targetSec = this.position / 1000f,
            originSec = this.originPosition / 1000f,
            bufferedSec = bufferedMs / 1000f,
            durationSec = this.duration / 1000f,
            dir = this.lastDir,
            snap = !shown || host.reduced,
        )
        place()
    }

    fun scheduleEnd(delayMs: Long) {
        ui.removeCallbacks(delayedEndTask)
        ui.postDelayed(delayedEndTask, maxOf(150L, delayMs))
    }

    fun end() {
        ui.removeCallbacks(delayedEndTask)
        if (!active && !shown) return
        active = false
        shown = false
        fadingIn = false
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        fadeOutView(scrubberView)
    }

    fun close() {
        ui.removeCallbacks(delayedEndTask)
        active = false
        shown = false
        fadingIn = false
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        scrubberView?.let { v ->
            v.animate().cancel()
            v.stopAnimation()
            layer.removeView(v)
        }
        scrubberView = null
        purgeStaleSeekOverlays()
    }

    override fun onPreDraw(): Boolean {
        if (active) {
            place()
        }
        return true
    }

    private fun purgeStaleSeekOverlays(keep: View? = null) {
        for (i in layer.childCount - 1 downTo 0) {
            val child = layer.getChildAt(i) ?: continue
            if (child === keep) continue
            val t = child.tag as? String ?: continue
            if (t == SEEK_OVERLAY_TAG || t == LEGACY_SEEK_OVERLAY_TAG) {
                child.animate().cancel()
                if (child is MinimalFloatingScrubberView) {
                    child.stopAnimation()
                }
                layer.removeViewAt(i)
            }
        }
    }

    private fun ensureView() {
        if (scrubberView == null || scrubberView?.parent !== layer) {
            purgeStaleSeekOverlays()
            val view = MinimalFloatingScrubberView(host).apply {
                tag = SEEK_OVERLAY_TAG
                visibility = View.INVISIBLE
                alpha = 0f
                isClickable = false
                isFocusable = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    elevation = host.dp(24f).toFloat()
                }
            }
            layer.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    host.dp(116f),
                ),
            )
            scrubberView = view
        } else {
            purgeStaleSeekOverlays(keep = scrubberView)
        }
    }

    private fun fadeInView(v: View) {
        if (fadingIn && v.visibility == View.VISIBLE) return
        v.animate().cancel()
        v.bringToFront()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            v.elevation = host.dp(24f).toFloat()
        }
        val alreadyVisible = v.visibility == View.VISIBLE && v.alpha > 0.02f
        if (v.visibility != View.VISIBLE) {
            v.visibility = View.VISIBLE
            if (!alreadyVisible) {
                v.alpha = 0f
                v.translationY = host.dp(8f).toFloat()
            }
        }
        if (host.reduced) {
            fadingIn = false
            v.alpha = 1f
            v.translationY = 0f
        } else if (v.alpha < 0.99f || abs(v.translationY) > 0.5f) {
            fadingIn = true
            val remainingMs = ((1f - v.alpha) * 130L).toLong().coerceIn(45L, 130L)
            v.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(remainingMs)
                .setInterpolator(fadeInterp)
                .withEndAction { fadingIn = false }
                .start()
        } else {
            fadingIn = false
        }
    }

    private fun fadeOutView(v: MinimalFloatingScrubberView?) {
        if (v == null) return
        v.animate().cancel()
        if (v.visibility != View.VISIBLE || v.alpha <= 0.01f || host.reduced) {
            v.stopAnimation()
            v.visibility = View.INVISIBLE
            v.alpha = 0f
            return
        }
        v.animate()
            .alpha(0f)
            .translationY(host.dp(6f).toFloat())
            .setDuration(160L)
            .setInterpolator(fadeInterp)
            .withEndAction {
                if (!active) {
                    v.stopAnimation()
                    v.visibility = View.INVISIBLE
                    v.translationY = 0f
                }
            }
            .start()
    }

    private fun safeBounds() {
        safe.set(
            layer.paddingLeft,
            layer.paddingTop,
            layer.width - layer.paddingRight,
            layer.height - layer.paddingBottom,
        )
        if (!layer.getLocalVisibleRect(visible) || !safe.intersect(visible)) {
            safe.setEmpty()
            return
        }
        val chrome = host.playerChrome
        val decor = host.window?.decorView
        if (chrome != null && decor != null) {
            val insets = chrome.windowInsets
            layer.getLocationInWindow(origin)
            decor.getLocationInWindow(decorOrigin)
            val x = decorOrigin[0] - origin[0]
            val y = decorOrigin[1] - origin[1]
            if (!safe.intersect(
                    x + insets.left,
                    y + insets.top,
                    x + decor.width - insets.right,
                    y + decor.height - insets.bottom,
                )
            ) {
                safe.setEmpty()
                return
            }
        }
        val margin = PlayerChrome.vp(host, 18f)
        if (safe.width() <= margin * 2 || safe.height() <= margin * 2) {
            safe.setEmpty()
            return
        }
        safe.inset(margin, margin)
    }

    private fun place() {
        val view = scrubberView ?: return
        if (!active || duration <= 0 || layer.width <= 0 || layer.height <= 0) return
        safeBounds()
        if (safe.isEmpty) return

        val desiredW = (safe.width() * 0.90f).roundToInt().coerceAtLeast(host.dp(360f))
        val desiredH = host.dp(116f).coerceAtMost((safe.height() * 0.30f).roundToInt().coerceAtLeast(host.dp(96f)))
        val lp = view.layoutParams
        if (lp.width != desiredW || lp.height != desiredH) {
            lp.width = desiredW
            lp.height = desiredH
            view.layoutParams = lp
        }
        val leftX = safe.left + (safe.width() - desiredW) / 2f
        val topY = (safe.bottom - desiredH - host.dp(10f)).toFloat().coerceAtLeast(safe.top.toFloat())
        view.x = leftX
        view.y = topY

        if (!shown || view.visibility != View.VISIBLE || (!fadingIn && view.alpha < 0.99f)) {
            fadeInView(view)
            shown = true
        }
    }

    /**
     * Self-contained 60fps Canvas view rendering Scheme A: Apple TV+ Minimal Floating Scrubber.
     */
    private class MinimalFloatingScrubberView(
        private val activity: MainActivity,
    ) : View(activity as Context) {
        private var targetSec: Float = 0f
        private var displaySec: Float = 0f
        private var originSec: Float = 0f
        private var bufferedSec: Float = 0f
        private var durationSec: Float = 1f
        private var lastDir: Int = 1
        private var animRunning: Boolean = false
        private var lastFrameMs: Long = 0L
        private var lastPulseMs: Long = 0L

        private val trackRect = RectF()
        private val pillRect = RectF()
        private val deltaRect = RectF()

        private var scrimHeight: Int = -1
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38FFFFFF
            style = Paint.Style.FILL
        }
        private val trackBufPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x52FFFFFF
            style = Paint.Style.FILL
        }
        private val trackFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F7FA.toInt()
            style = Paint.Style.FILL
        }
        private val thumbHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x45FFFFFF
            style = Paint.Style.FILL
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            style = Paint.Style.FILL
        }
        private val pillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD80B0F17.toInt()
            style = Paint.Style.FILL
        }
        private val pillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x38FFFFFF
            style = Paint.Style.STROKE
        }
        private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F7FA.toInt()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
        }
        private val pillTimePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val deltaBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x24FFFFFF
            style = Paint.Style.FILL
        }
        private val deltaTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE6F1F5F9.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val subTimeLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xE8F5F7FA.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val subTimeRightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xA8DCE3F0.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.RIGHT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }

        private val animTicker: Runnable = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val dt = ((now - lastFrameMs).coerceIn(8L, 40L)) / 16f
                lastFrameMs = now
                val diff = targetSec - displaySec
                val pulseActive = (now - lastPulseMs) < 420L && !activity.reduced
                if (abs(diff) < 0.04f || activity.reduced) {
                    displaySec = targetSec
                    if (!pulseActive) {
                        animRunning = false
                        invalidate()
                        return
                    }
                } else {
                    val factor = (0.30f * dt).coerceIn(0.18f, 0.56f)
                    displaySec += diff * factor
                }
                invalidate()
                if (animRunning && isAttachedToWindow) {
                    postOnAnimation(this)
                }
            }
        }

        fun updateTarget(
            targetSec: Float,
            originSec: Float,
            bufferedSec: Float,
            durationSec: Float,
            dir: Int,
            snap: Boolean,
        ) {
            this.targetSec = targetSec
            this.originSec = originSec
            this.bufferedSec = bufferedSec
            this.durationSec = max(1f, durationSec)
            this.lastDir = dir
            this.lastPulseMs = SystemClock.uptimeMillis()
            if (snap) {
                this.displaySec = targetSec
                animRunning = false
                removeCallbacks(animTicker)
                invalidate()
            } else {
                if (!animRunning) {
                    animRunning = true
                    lastFrameMs = SystemClock.uptimeMillis()
                    postOnAnimation(animTicker)
                }
                invalidate()
            }
        }

        fun stopAnimation() {
            animRunning = false
            removeCallbacks(animTicker)
        }

        override fun onDetachedFromWindow() {
            stopAnimation()
            super.onDetachedFromWindow()
        }

        private fun dpF(dp: Float): Float = dp * resources.displayMetrics.density
        private fun spF(sp: Float): Float = sp * resources.displayMetrics.scaledDensity

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Subtle bottom-only gradient scrim for crisp legibility over bright frames
            if (scrimHeight != height) {
                scrimHeight = height
                scrimPaint.shader = LinearGradient(
                    0f, 0f, 0f, h,
                    intArrayOf(0x00000000, 0x3805070B, 0x7805070B),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, w, h, scrimPaint)

            val padX = dpF(16f)
            val trackLeft = padX
            val trackRight = w - padX
            val trackW = max(1f, trackRight - trackLeft)
            val trackH = dpF(6f)
            val trackCenterY = h - dpF(34f)
            val trackTop = trackCenterY - trackH / 2f
            val trackBottom = trackCenterY + trackH / 2f
            val trackRadius = trackH / 2f

            val progFrac = (displaySec / durationSec).coerceIn(0f, 1f)
            val bufFrac = (bufferedSec / durationSec).coerceIn(progFrac, 1f)
            val thumbX = trackLeft + trackW * progFrac

            // 1. Background track
            trackRect.set(trackLeft, trackTop, trackRight, trackBottom)
            canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackBgPaint)

            // 2. Buffered track
            if (bufFrac > progFrac + 0.002f) {
                trackRect.set(trackLeft, trackTop, trackLeft + trackW * bufFrac, trackBottom)
                canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackBufPaint)
            }

            // 3. Filled white progress track
            if (progFrac > 0.001f) {
                trackRect.set(trackLeft, trackTop, thumbX.coerceAtLeast(trackLeft + trackH), trackBottom)
                canvas.drawRoundRect(trackRect, trackRadius, trackRadius, trackFillPaint)
            }

            // 4. Luminous Pearl thumb (15dp diameter + soft halo)
            val thumbRadius = dpF(7.5f)
            canvas.drawCircle(thumbX, trackCenterY, dpF(11.5f), thumbHaloPaint)
            canvas.drawCircle(thumbX, trackCenterY, thumbRadius, thumbPaint)

            // 5. Floating Obsidian Glass Pill anchored above the thumb
            val timeStr = formatTimeSec(targetSec)
            val deltaSec = (targetSec - originSec).roundToInt()
            val deltaStr = formatDeltaSec(deltaSec)

            chevronPaint.textSize = spF(15f)
            pillTimePaint.textSize = spF(16.5f)
            deltaTextPaint.textSize = spF(12f)
            pillStrokePaint.strokeWidth = max(1f, dpF(1f))

            val chevronChar = if (lastDir >= 0) "›" else "‹"
            val singleChevW = chevronPaint.measureText(chevronChar)
            val chevGap = dpF(1.5f)
            val chevBlockW = singleChevW * 3f + chevGap * 2f

            val timeW = pillTimePaint.measureText(timeStr)
            val deltaPadH = dpF(8f)
            val deltaH = dpF(21f)
            val deltaTextW = if (deltaStr.isNotEmpty()) deltaTextPaint.measureText(deltaStr) else 0f
            val deltaBoxW = if (deltaStr.isNotEmpty()) deltaTextW + deltaPadH * 2f else 0f

            val pillPadH = dpF(14f)
            val gapAfterChev = dpF(8f)
            val gapBeforeDelta = if (deltaStr.isNotEmpty()) dpF(10f) else 0f
            val pillW = pillPadH * 2f + chevBlockW + gapAfterChev + timeW + gapBeforeDelta + deltaBoxW
            val pillH = dpF(36f)
            val pillBottom = trackTop - dpF(14f)
            val pillTop = (pillBottom - pillH).coerceAtLeast(dpF(4f))
            val pillLeft = (thumbX - pillW / 2f).coerceIn(trackLeft, max(trackLeft, trackRight - pillW))
            val pillRight = pillLeft + pillW
            val pillRadius = pillH / 2f

            pillRect.set(pillLeft, pillTop, pillRight, pillTop + pillH)
            canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillFillPaint)
            canvas.drawRoundRect(pillRect, pillRadius, pillRadius, pillStrokePaint)

            val pillMidY = pillTop + pillH / 2f

            // Animated direction chevrons (gentle wave along seek direction)
            val nowMs = SystemClock.uptimeMillis()
            val phase = ((nowMs % 660L) / 660f)
            val chevFm = chevronPaint.fontMetrics
            val chevBaseY = pillMidY - (chevFm.ascent + chevFm.descent) / 2f - dpF(0.5f)
            var cursorX = pillLeft + pillPadH
            for (i in 0 until 3) {
                val idx = if (lastDir >= 0) i else (2 - i)
                val dist = abs(((phase * 3f - idx) % 3f + 3f) % 3f)
                val wave = if (activity.reduced) 0.9f else (1f - (dist.coerceAtMost(1.5f) / 1.5f) * 0.65f)
                chevronPaint.alpha = (wave * 255f).roundToInt().coerceIn(85, 255)
                canvas.drawText(chevronChar, cursorX, chevBaseY, chevronPaint)
                cursorX += singleChevW + chevGap
            }

            // Target tabular time
            cursorX = pillLeft + pillPadH + chevBlockW + gapAfterChev
            val timeFm = pillTimePaint.fontMetrics
            val timeBaseY = pillMidY - (timeFm.ascent + timeFm.descent) / 2f
            canvas.drawText(timeStr, cursorX, timeBaseY, pillTimePaint)

            // Delta badge pill
            if (deltaStr.isNotEmpty()) {
                val dLeft = cursorX + timeW + gapBeforeDelta
                val dTop = pillMidY - deltaH / 2f
                deltaRect.set(dLeft, dTop, dLeft + deltaBoxW, dTop + deltaH)
                canvas.drawRoundRect(deltaRect, deltaH / 2f, deltaH / 2f, deltaBgPaint)
                val dFm = deltaTextPaint.fontMetrics
                val dBaseY = pillMidY - (dFm.ascent + dFm.descent) / 2f
                canvas.drawText(deltaStr, dLeft + deltaBoxW / 2f, dBaseY, deltaTextPaint)
            }

            // 6. Below-track elapsed (left) & total (right) tabular timestamps
            subTimeLeftPaint.textSize = spF(13f)
            subTimeRightPaint.textSize = spF(13f)
            val subFm = subTimeLeftPaint.fontMetrics
            val subBaseY = trackBottom + dpF(16f) - subFm.ascent * 0.15f
            canvas.drawText(timeStr, trackLeft, subBaseY, subTimeLeftPaint)
            canvas.drawText(formatTimeSec(durationSec), trackRight, subBaseY, subTimeRightPaint)
        }

        private fun formatTimeSec(secF: Float): String {
            val total = max(0, secF.roundToInt())
            val h = total / 3600
            val m = (total % 3600) / 60
            val s = total % 60
            return if (h > 0) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }

        private fun formatDeltaSec(deltaSec: Int): String {
            if (deltaSec == 0) return ""
            val sign = if (deltaSec > 0) "+" else "-"
            val absSec = abs(deltaSec)
            val m = absSec / 60
            val s = absSec % 60
            return when {
                m > 0 && s > 0 -> "$sign${m}分${s}秒"
                m > 0 -> "$sign${m}分"
                else -> "$sign${s}秒"
            }
        }
    }

    companion object {
        private const val SEEK_OVERLAY_TAG = "tv-seek-minimal-scrubber"
        private const val LEGACY_SEEK_OVERLAY_TAG = "tv-seek-filmstrip-vernier"
    }
}
