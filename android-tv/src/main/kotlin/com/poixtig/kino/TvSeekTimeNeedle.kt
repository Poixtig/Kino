// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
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
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * S2 Sequential Cinema Filmstrip + Vernier Time Ruler seek HUD (Obsidian Pearl palette):
 * - 5-slot chronological filmstrip (earlier left -> active center highlighted -> later right)
 *   with smooth spring-damped rolling and per-frame timestamps.
 * - Arrowless tabular readout (`current / total` + monochrome pearl-white delta pill).
 * - Vernier time ruler with 5s/10s/30s ticks, timestamp labels, origin-to-target pearl span,
 *   fixed luminous center pin, and integrated full-movie bottom progress hairline.
 * - Pure Canvas vector drawing (zero blur shaders, ARM32/Mali-G52 60fps safe).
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

    private var vernierView: FilmstripVernierOverlayView? = null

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
        this.duration = durationMs
        this.position = clamped
        if (clamped != prevPos) {
            lastDir = if (clamped >= prevPos) 1 else -1
        }
        if (timeline.max != duration) timeline.max = duration
        if (timeline.progress != this.position) timeline.progress = this.position

        ensureView()
        val view = vernierView ?: return
        view.updateTarget(
            targetSec = this.position / 1000f,
            originSec = this.originPosition / 1000f,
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
        fadeOutView(vernierView)
    }

    fun close() {
        ui.removeCallbacks(delayedEndTask)
        active = false
        shown = false
        fadingIn = false
        layer.viewTreeObserver.removeOnPreDrawListener(this)
        vernierView?.let { v ->
            v.animate().cancel()
            v.stopAnimation()
            layer.removeView(v)
        }
        vernierView = null
    }

    override fun onPreDraw(): Boolean {
        if (active) {
            place()
        }
        return true
    }

    private fun ensureView() {
        if (vernierView == null) {
            val view = FilmstripVernierOverlayView(host).apply {
                tag = "tv-seek-filmstrip-vernier"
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
                    host.dp(196f),
                ),
            )
            vernierView = view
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
                v.translationY = host.dp(10f).toFloat()
            }
        }
        if (host.reduced) {
            fadingIn = false
            v.alpha = 1f
            v.translationY = 0f
        } else if (v.alpha < 0.99f || abs(v.translationY) > 0.5f) {
            fadingIn = true
            val remainingMs = ((1f - v.alpha) * 140L).toLong().coerceIn(50L, 140L)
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

    private fun fadeOutView(v: FilmstripVernierOverlayView?) {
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
            .translationY(host.dp(8f).toFloat())
            .setDuration(170L)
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
        val view = vernierView ?: return
        if (!active || duration <= 0 || layer.width <= 0 || layer.height <= 0) return
        safeBounds()
        if (safe.isEmpty) return

        val desiredW = (safe.width() * 0.84f).roundToInt().coerceAtLeast(host.dp(360f))
        val desiredH = host.dp(192f).coerceAtMost((safe.height() * 0.42f).roundToInt().coerceAtLeast(host.dp(156f)))
        val lp = view.layoutParams
        if (lp.width != desiredW || lp.height != desiredH) {
            lp.width = desiredW
            lp.height = desiredH
            view.layoutParams = lp
        }
        val leftX = safe.left + (safe.width() - desiredW) / 2f
        val topY = (safe.bottom - desiredH - host.dp(6f)).toFloat().coerceAtLeast(safe.top.toFloat())
        view.x = leftX
        view.y = topY

        if (!shown || view.visibility != View.VISIBLE || (!fadingIn && view.alpha < 0.99f)) {
            fadeInView(view)
            shown = true
        }
    }

    /**
     * Self-contained 60fps Canvas view rendering the S2 Obsidian Pearl Filmstrip + Vernier Ruler.
     */
    private class FilmstripVernierOverlayView(
        private val activity: MainActivity,
    ) : View(activity as Context) {
        private var targetSec: Float = 0f
        private var displaySec: Float = 0f
        private var originSec: Float = 0f
        private var durationSec: Float = 1f
        private var lastDir: Int = 1
        private var animRunning: Boolean = false
        private var lastFrameMs: Long = 0L

        private val rectTmp = RectF()
        private val frameRect = RectF()
        private val badgeRect = RectF()

        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val boxFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD20E1018.toInt()
            style = Paint.Style.FILL
        }
        private val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x2BFFFFFF
            style = Paint.Style.STROKE
        }
        private val spanPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val tickTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCF5F5F7.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val mainTimePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F5F7.toInt()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.LEFT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val totalTimePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x73F5F5F7
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textAlign = Paint.Align.LEFT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val deltaTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val deltaPillFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x20FFFFFF
            style = Paint.Style.FILL
        }
        private val deltaPillStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x48FFFFFF
            style = Paint.Style.STROKE
        }
        private val frameFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val frameStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val frameTagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xBA07090E.toInt()
            style = Paint.Style.FILL
        }
        private val frameTagTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                fontFeatureSettings = "tnum"
            }
        }
        private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F5F7.toInt()
            style = Paint.Style.FILL
        }
        private val progressTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x22FFFFFF
            style = Paint.Style.FILL
        }
        private val progressFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFF5F5F7.toInt()
            style = Paint.Style.FILL
        }

        private val animTicker: Runnable = object : Runnable {
            override fun run() {
                val now = SystemClock.uptimeMillis()
                val dt = ((now - lastFrameMs).coerceIn(8L, 40L)) / 16f
                lastFrameMs = now
                val diff = targetSec - displaySec
                if (abs(diff) < 0.05f || activity.reduced) {
                    displaySec = targetSec
                    animRunning = false
                    invalidate()
                } else {
                    val factor = (0.28f * dt).coerceIn(0.18f, 0.55f)
                    displaySec += diff * factor
                    invalidate()
                    if (animRunning && isAttachedToWindow) {
                        postOnAnimation(this)
                    }
                }
            }
        }

        fun updateTarget(
            targetSec: Float,
            originSec: Float,
            durationSec: Float,
            dir: Int,
            snap: Boolean,
        ) {
            this.targetSec = targetSec
            this.originSec = originSec
            this.durationSec = max(1f, durationSec)
            this.lastDir = dir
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

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val dp1 = activity.dp(1f).toFloat().coerceAtLeast(1f)
            val vernierH = dp1 * 48f
            val readoutH = dp1 * 28f
            val stripGap = dp1 * 8f
            val vernierTop = h - vernierH
            val readoutCenterY = vernierTop - dp1 * 15f
            val stripBottom = vernierTop - readoutH - dp1 * 6f
            val stripTop = max(dp1 * 4f, stripBottom - dp1 * 96f)
            val stripH = max(dp1 * 62f, stripBottom - stripTop)

            // 1. Sequential 5-slot Cinema Filmstrip (left = earlier, center = active, right = later)
            drawFilmstrip(canvas, w, stripTop, stripH, dp1)

            // 2. Arrowless Time Readout (`00:42:10 / 01:58:00` + `+10s` Pearl Pill)
            drawReadoutRow(canvas, w, readoutCenterY, dp1)

            // 3. Obsidian Pearl Vernier Ruler + Center Pin + Bottom Full-Movie Progress Hairline
            drawVernierRuler(canvas, w, vernierTop, vernierH, dp1)
        }

        private fun drawFilmstrip(
            canvas: Canvas,
            w: Float,
            topY: Float,
            stripH: Float,
            dp1: Float,
        ) {
            val stepSec = 10
            val baseH = min(stripH * 0.84f, dp1 * 76f)
            val baseW = baseH * (16f / 9f)
            val gap = dp1 * 10f
            val pitch = baseW + gap
            val centerX = w * 0.5f

            val minSlot = floor(displaySec / stepSec).toInt() - 3
            val maxSlot = ceil(displaySec / stepSec).toInt() + 3

            // Collect slots sorted outer-to-inner so center active frame paints cleanly on top
            val slots = ArrayList<Int>(8)
            for (slot in minSlot..maxSlot) {
                val sec = slot * stepSec
                if (sec < 0 || sec > durationSec.toInt()) continue
                slots.add(slot)
            }
            slots.sortByDescending { abs((it * stepSec - displaySec) / stepSec) }

            frameTagTextPaint.textSize = dp1 * 9.5f
            val cornerR = dp1 * 7f

            for (slot in slots) {
                val frameSec = slot * stepSec
                val offsetSlots = (frameSec - displaySec) / stepSec
                val cx = centerX + offsetSlots * pitch
                val dist = abs(offsetSlots)
                if (cx + baseW < 0f || cx - baseW > w) continue

                val edgeFade = (1f - (abs(cx - centerX) / (w * 0.52f))).coerceIn(0f, 1f)
                val focus = (1f - dist * 1.15f).coerceIn(0f, 1f)
                val alphaFactor = ((0.38f + 0.62f * focus) * edgeFade).coerceIn(0f, 1f)
                if (alphaFactor <= 0.02f) continue

                val scale = 0.88f + 0.15f * focus
                val fw = baseW * scale
                val fh = baseH * scale
                val fx = cx - fw * 0.5f
                val fy = topY + (stripH - fh) * 0.5f
                frameRect.set(fx, fy, fx + fw, fy + fh)

                // Subtle timeline-synced obsidian cinema frame gradient (distinct per timestamp)
                val prog = (frameSec / durationSec).coerceIn(0f, 1f)
                val wave = (0.5f + 0.5f * sin(prog * 18.0 + frameSec * 0.03).toFloat())
                val cTop = blendArgb(0xFF141824.toInt(), 0xFF1F2636.toInt(), wave)
                val cBot = blendArgb(0xFF0A0C12.toInt(), 0xFF171B26.toInt(), 1f - wave)
                frameFillPaint.shader = LinearGradient(
                    fx, fy, fx + fw, fy + fh,
                    cTop, cBot,
                    Shader.TileMode.CLAMP,
                )
                frameFillPaint.alpha = (255 * alphaFactor).roundToInt()
                canvas.drawRoundRect(frameRect, cornerR, cornerR, frameFillPaint)
                frameFillPaint.shader = null

                // Subtle film sprocket dots along top & bottom inside each frame
                tickPaint.color = 0xFFF5F5F7.toInt()
                tickPaint.alpha = ((28 + 38 * focus) * edgeFade).roundToInt()
                val dotW = dp1 * 4f
                val dotH = dp1 * 1.8f
                var dx = fx + dp1 * 8f
                while (dx < fx + fw - dp1 * 10f) {
                    canvas.drawRect(dx, fy + dp1 * 3f, dx + dotW, fy + dp1 * 3f + dotH, tickPaint)
                    canvas.drawRect(dx, fy + fh - dp1 * 5f, dx + dotW, fy + fh - dp1 * 5f + dotH, tickPaint)
                    dx += dp1 * 14f
                }

                // Per-frame chronological timestamp chip (bottom-right)
                val label = formatShortClock(frameSec)
                val tw = frameTagTextPaint.measureText(label) + dp1 * 9f
                val th = dp1 * 14f
                badgeRect.set(
                    fx + fw - tw - dp1 * 5f,
                    fy + fh - th - dp1 * 6f,
                    fx + fw - dp1 * 5f,
                    fy + fh - dp1 * 6f,
                )
                frameTagBgPaint.alpha = (190 * alphaFactor).roundToInt()
                canvas.drawRoundRect(badgeRect, dp1 * 3.5f, dp1 * 3.5f, frameTagBgPaint)

                frameTagTextPaint.color = 0xFFF5F5F7.toInt()
                frameTagTextPaint.alpha = ((175 + 80 * focus) * edgeFade).roundToInt()
                val fm = frameTagTextPaint.fontMetrics
                val textY = badgeRect.centerY() - (fm.ascent + fm.descent) * 0.5f
                canvas.drawText(label, badgeRect.centerX(), textY, frameTagTextPaint)

                // Crisp obsidian pearl rim on active center frame
                frameStrokePaint.strokeWidth = if (focus > 0.5f) dp1 * 1.8f else dp1 * 1f
                frameStrokePaint.color = 0xFFF5F5F7.toInt()
                frameStrokePaint.alpha = if (focus > 0.5f) {
                    (230 * edgeFade).roundToInt()
                } else {
                    (46 * edgeFade).roundToInt()
                }
                canvas.drawRoundRect(frameRect, cornerR, cornerR, frameStrokePaint)
            }
        }

        private fun drawReadoutRow(
            canvas: Canvas,
            w: Float,
            centerY: Float,
            dp1: Float,
        ) {
            val curText = formatFullClock(targetSec.roundToInt())
            val totalText = "/ ${formatFullClock(durationSec.roundToInt())}"
            val deltaSec = (targetSec - originSec).roundToInt()
            val shownDelta = if (deltaSec == 0) lastDir * 10 else deltaSec
            val deltaText = formatDelta(shownDelta)

            mainTimePaint.textSize = dp1 * 16.5f
            totalTimePaint.textSize = dp1 * 12f
            deltaTextPaint.textSize = dp1 * 11.5f

            val curW = mainTimePaint.measureText(curText)
            val totW = totalTimePaint.measureText(totalText)
            val pillW = deltaTextPaint.measureText(deltaText) + dp1 * 16f
            val pillH = dp1 * 20f
            val gap1 = dp1 * 7f
            val gap2 = dp1 * 10f
            val totalRowW = curW + gap1 + totW + gap2 + pillW
            var x = (w - totalRowW) * 0.5f

            val curFm = mainTimePaint.fontMetrics
            val baseline = centerY - (curFm.ascent + curFm.descent) * 0.5f
            canvas.drawText(curText, x, baseline, mainTimePaint)
            x += curW + gap1

            canvas.drawText(totalText, x, baseline, totalTimePaint)
            x += totW + gap2

            badgeRect.set(x, centerY - pillH * 0.5f, x + pillW, centerY + pillH * 0.5f)
            deltaPillStrokePaint.strokeWidth = dp1 * 1f
            canvas.drawRoundRect(badgeRect, pillH * 0.5f, pillH * 0.5f, deltaPillFillPaint)
            canvas.drawRoundRect(badgeRect, pillH * 0.5f, pillH * 0.5f, deltaPillStrokePaint)

            val dFm = deltaTextPaint.fontMetrics
            val dBaseline = badgeRect.centerY() - (dFm.ascent + dFm.descent) * 0.5f
            canvas.drawText(deltaText, badgeRect.centerX(), dBaseline, deltaTextPaint)
        }

        private fun drawVernierRuler(
            canvas: Canvas,
            w: Float,
            topY: Float,
            boxH: Float,
            dp1: Float,
        ) {
            val radius = dp1 * 11f
            rectTmp.set(0f, topY, w, topY + boxH)
            canvas.drawRoundRect(rectTmp, radius, radius, boxFillPaint)

            val save = canvas.save()
            canvas.clipRect(rectTmp)

            val center = w * 0.5f
            val pxPerSec = dp1 * 4.4f

            // Highlight traveled span from originSec to displaySec in Obsidian Pearl
            val xOrig = center + (originSec - displaySec) * pxPerSec
            val spanL = max(0f, min(xOrig, center))
            val spanR = min(w, max(xOrig, center))
            if (spanR - spanL > 1f) {
                spanPaint.shader = LinearGradient(
                    spanL, topY, spanR, topY,
                    if (lastDir >= 0) 0x0BF5F5F7 else 0x38F5F5F7,
                    if (lastDir >= 0) 0x38F5F5F7 else 0x0BF5F5F7,
                    Shader.TileMode.CLAMP,
                )
                canvas.drawRect(spanL, topY + dp1 * 3f, spanR, topY + boxH - dp1 * 4f, spanPaint)
                spanPaint.shader = null
            }

            // Rolling ticks every 5s / 10s / 30s with timestamps above 30s major ticks
            val minSec = (floor((displaySec - center / pxPerSec) / 5f).toInt() * 5) - 5
            val maxSec = (ceil((displaySec + center / pxPerSec) / 5f).toInt() * 5) + 5
            val maxDurSec = durationSec.toInt()
            tickTextPaint.textSize = dp1 * 9.5f

            var s = minSec
            while (s <= maxSec) {
                if (s in 0..maxDurSec) {
                    val x = center + (s - displaySec) * pxPerSec
                    if (x in -dp1 * 20f..(w + dp1 * 20f)) {
                        val major = s % 30 == 0
                        val mid = s % 10 == 0
                        val tickH = dp1 * (if (major) 15f else if (mid) 10f else 5f)
                        val tickW = dp1 * (if (major) 1.8f else 1f)
                        val near = (1f - abs(x - center) / (w * 0.46f)).coerceIn(0f, 1f)
                        val alphaF = if (major) (0.35f + 0.58f * near) else if (mid) (0.28f * near) else (0.16f * near)
                        tickPaint.color = 0xFFF5F5F7.toInt()
                        tickPaint.alpha = (255 * alphaF).roundToInt()
                        val tickBottom = topY + boxH - dp1 * 6f
                        canvas.drawRect(x - tickW * 0.5f, tickBottom - tickH, x + tickW * 0.5f, tickBottom, tickPaint)

                        if (major && near > 0.08f) {
                            tickTextPaint.alpha = ((95 + 145 * near)).roundToInt()
                            canvas.drawText(formatShortClock(s), x, topY + dp1 * 14f, tickTextPaint)
                        }
                    }
                }
                s += 5
            }

            // Origin anchor dot
            if (xOrig > dp1 * 12f && xOrig < w - dp1 * 12f && abs(xOrig - center) > dp1 * 6f) {
                pinPaint.alpha = 215
                canvas.drawCircle(xOrig, topY + boxH - dp1 * 9f, dp1 * 2.5f, pinPaint)
            }

            // Fixed luminous center pin
            pinPaint.alpha = 255
            val pinW = dp1 * 2f
            canvas.drawRoundRect(
                center - pinW * 0.5f,
                topY + dp1 * 4f,
                center + pinW * 0.5f,
                topY + boxH - dp1 * 6f,
                dp1,
                dp1,
                pinPaint,
            )

            // Bottom integrated full-movie progress hairline
            val railH = dp1 * 2.5f
            val railTop = topY + boxH - railH
            canvas.drawRect(0f, railTop, w, topY + boxH, progressTrackPaint)
            val progressFrac = (displaySec / durationSec).coerceIn(0f, 1f)
            canvas.drawRect(0f, railTop, w * progressFrac, topY + boxH, progressFillPaint)

            canvas.restoreToCount(save)

            // Outer hairline border
            boxStrokePaint.strokeWidth = dp1 * 1f
            canvas.drawRoundRect(rectTmp, radius, radius, boxStrokePaint)
        }

        private fun blendArgb(c1: Int, c2: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            val r = (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * k).roundToInt()
            val g = (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * k).roundToInt()
            val b = (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * k).roundToInt()
            return Color.argb(255, r, g, b)
        }

        private fun formatShortClock(sec: Int): String {
            val s = max(0, sec)
            val h = s / 3600
            val m = (s % 3600) / 60
            val r = s % 60
            return if (h > 0) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, r)
            } else {
                String.format(Locale.US, "%02d:%02d", m, r)
            }
        }

        private fun formatFullClock(sec: Int): String {
            val s = max(0, sec)
            val h = s / 3600
            val m = (s % 3600) / 60
            val r = s % 60
            return if (h > 0) {
                String.format(Locale.US, "%02d:%02d:%02d", h, m, r)
            } else {
                String.format(Locale.US, "%02d:%02d", m, r)
            }
        }

        private fun formatDelta(deltaSec: Int): String {
            val sign = if (deltaSec >= 0) "+" else "-"
            val absSec = abs(deltaSec)
            return if (absSec >= 60) {
                val m = absSec / 60
                val r = absSec % 60
                if (r == 0) "${sign}${m}m" else "${sign}${m}m${r}s"
            } else {
                "${sign}${absSec}s"
            }
        }
    }
}
