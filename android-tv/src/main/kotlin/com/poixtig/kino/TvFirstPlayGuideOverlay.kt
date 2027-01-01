// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost
import java.util.Locale
import kotlin.math.roundToInt

/**
 * One-time interactive TV playback onboarding overlay.
 * Highlights live player controls with a spring-animated spotlight cutout while running
 * the vector remote walkthrough inside a neutral liquid-glass card.
 */
internal class TvFirstPlayGuideOverlay(
    private val host: KinoAppHost,
    private val store: Store?,
    private val buttonLookup: ButtonLookup?,
    private val onDismissed: Runnable?,
) : FrameLayout(host.asActivity()) {
    interface Store {
        fun getBoolean(key: String, fallback: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
    }

    class SharedPrefsStore(ctx: Context) : Store {
        private val prefs: SharedPreferences =
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        override fun getBoolean(key: String, fallback: Boolean): Boolean =
            prefs.getBoolean(key, fallback)

        override fun putBoolean(key: String, value: Boolean) {
            prefs.edit().putBoolean(key, value).apply()
        }
    }

    fun interface ButtonLookup {
        fun findToolbarButton(actionKey: String?): View?
    }

    private class SpotlightSprings {
        val left = MotionSpring(0f, 22f, 0.5f)
        val top = MotionSpring(0f, 22f, 0.5f)
        val right = MotionSpring(0f, 22f, 0.5f)
        val bottom = MotionSpring(0f, 22f, 0.5f)

        fun snap(l: Float, t: Float, r: Float, b: Float) {
            left.snap(l)
            top.snap(t)
            right.snap(r)
            bottom.snap(b)
        }

        fun target(l: Float, t: Float, r: Float, b: Float) {
            left.target(l)
            top.target(t)
            right.target(r)
            bottom.target(b)
        }

        fun step(dtSec: Float): Boolean {
            var active = left.step(dtSec)
            active = active or top.step(dtSec)
            active = active or right.step(dtSec)
            active = active or bottom.step(dtSec)
            return active
        }

        fun writeTo(out: RectF): Boolean {
            if (right.value <= left.value || bottom.value <= top.value) return false
            out.set(left.value, top.value, right.value, bottom.value)
            return true
        }
    }

    private val isChinese: Boolean =
        Locale.getDefault().language?.lowercase(Locale.ROOT)?.startsWith("zh") == true

    private val cardContainer: LinearLayout
    private val eyebrowLabel: TextView
    private val titleLabel: TextView
    private val detailLabel: TextView
    private val stageView: TvAppleGuideStageView
    private val indicatorDots: LinearLayout
    private val prevButton: TextView
    private val nextButton: TextView
    private val finishButton: TextView

    private val spotlight = SpotlightSprings()
    private var spotlightReady: Boolean = false
    private var spotlightStep: MotionLoop.Step? = null
    private val overlayCoords = IntArray(2)
    private val targetCoords = IntArray(2)
    private val cutoutRect = RectF()

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SCRIM_COLOR }
    private val punchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = HALO_COLOR
    }
    private val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = RING_COLOR
    }

    private var trackingBackDown: Boolean = false
    private var dismissed: Boolean = false

    init {
        setWillNotDraw(false)
        tag = "tv-first-play-guide"
        isClickable = true
        isFocusable = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        clipChildren = false
        clipToPadding = false
        setLayerType(LAYER_TYPE_HARDWARE, null)

        val act = host.asActivity()
        cardContainer = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(host.dpPx(24f), host.dpPx(18f), host.dpPx(24f), host.dpPx(18f))
            background = TvGlassTier.createLiquidPanel(
                host,
                host.dpPx(24f).toFloat(),
                TvGlassTier.currentTier(host),
            )
        }
        UiCompat.setElevation(cardContainer, 0f)

        val topRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        eyebrowLabel = createLabel("", 12f, TvDesignTokens.TEXT_SECONDARY).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        topRow.addView(eyebrowLabel, LinearLayout.LayoutParams(0, -2, 1f))
        topRow.addView(
            createLabel(
                if (isChinese) "◀ ▶ 切换 · OK 开始观影" else "◀ ▶ Step · OK Watch",
                11.5f,
                TvDesignTokens.TEXT_TERTIARY,
            ),
        )
        cardContainer.addView(topRow, LinearLayout.LayoutParams(-1, -2))

        titleLabel = createLabel("", 21f, TvDesignTokens.TEXT_PRIMARY).apply {
            setTypeface(null, Typeface.BOLD)
        }
        cardContainer.addView(
            titleLabel,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = host.dpPx(6f) },
        )

        detailLabel = createLabel("", 13.5f, TvDesignTokens.TEXT_SECONDARY).apply {
            setLineSpacing(host.dpPx(3f).toFloat(), 1f)
        }
        cardContainer.addView(
            detailLabel,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = host.dpPx(4f) },
        )

        stageView = TvAppleGuideStageView(act, isChinese).apply {
            setMode(TvAppleGuideStageView.MODE_PLAYER_SHOWCASE)
            setReducedMotion(host.isReducedMotion)
            setAutoCycle(true)
            setOnChapterChangedListener { chapter ->
                renderChapter(chapter)
                retargetSpotlight()
            }
        }
        cardContainer.addView(
            stageView,
            LinearLayout.LayoutParams(-1, host.dpPx(196f)).apply { topMargin = host.dpPx(12f) },
        )

        val bottomBar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        prevButton = KinoFirstPlayGuideUiSupport.makeButton(
            host,
            if (isChinese) "‹ 上一项" else "‹ Prev",
            false,
        ).apply {
            id = UiCompat.generateViewId()
            setOnClickListener {
                stageView.setAutoCycle(false)
                stageView.stepChapter(-1)
            }
        }
        bottomBar.addView(prevButton)

        indicatorDots = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        bottomBar.addView(indicatorDots, LinearLayout.LayoutParams(0, -2, 1f))

        nextButton = KinoFirstPlayGuideUiSupport.makeButton(
            host,
            if (isChinese) "下一项 ›" else "Next ›",
            false,
        ).apply {
            id = UiCompat.generateViewId()
            setOnClickListener {
                stageView.setAutoCycle(false)
                if (stageView.getChapter() >= TvAppleGuideStageView.PLAYER_CHAPTER_COUNT - 1) {
                    dismissAnimated()
                } else {
                    stageView.stepChapter(1)
                }
            }
        }
        bottomBar.addView(
            nextButton,
            LinearLayout.LayoutParams(-2, -2).apply { rightMargin = host.dpPx(10f) },
        )

        finishButton = KinoFirstPlayGuideUiSupport.makeButton(
            host,
            if (isChinese) "开始观影" else "Start Watching",
            true,
        ).apply {
            id = UiCompat.generateViewId()
            setOnClickListener { dismissAnimated() }
        }
        bottomBar.addView(finishButton)

        prevButton.nextFocusRightId = nextButton.id
        nextButton.nextFocusLeftId = prevButton.id
        nextButton.nextFocusRightId = finishButton.id
        finishButton.nextFocusLeftId = nextButton.id

        cardContainer.addView(
            bottomBar,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = host.dpPx(14f) },
        )

        val cardWidth =
            (host.hostWindowWidth() * 0.68f).roundToInt()
                .coerceIn(host.dpPx(340f), host.dpPx(680f))
        addView(
            cardContainer,
            LayoutParams(cardWidth, -2, Gravity.CENTER).apply {
                bottomMargin = host.dpPx(68f)
            },
        )

        renderChapter(TvAppleGuideStageView.getPlayerChapter(0, isChinese))
        markSeen(store)
    }

    fun showAnimated() {
        dismissed = false
        markSeen(store)
        visibility = VISIBLE
        if (host.isReducedMotion) {
            alpha = 1f
            cardContainer.scaleX = 1f
            cardContainer.scaleY = 1f
        } else {
            alpha = 0f
            cardContainer.scaleX = 0.95f
            cardContainer.scaleY = 0.95f
            animate().alpha(1f).setDuration(MotionTokens.DURATION_STANDARD_MS.toLong()).start()
            cardContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(MotionTokens.DURATION_STANDARD_MS.toLong())
                .setInterpolator(FocusMotion.tvSpringCurve())
                .start()
        }
        post {
            if (!dismissed && isAttachedToWindow) {
                retargetSpotlight()
                finishButton.requestFocus()
            }
        }
    }

    fun hideImmediate() {
        dismissed = true
        stopSpotlightLoop()
        animate().cancel()
        cardContainer.animate().cancel()
        visibility = GONE
    }

    fun dismissAnimated() {
        if (dismissed) return
        dismissed = true
        markSeen(store)
        stopSpotlightLoop()
        if (host.isReducedMotion || !isAttachedToWindow) {
            visibility = GONE
            onDismissed?.run()
            return
        }
        val exitMs = MotionTokens.DURATION_FAST_MS.toLong()
        UiCompat.startWithEndAction(animate().alpha(0f).setDuration(exitMs), this, exitMs) {
            visibility = GONE
            onDismissed?.run()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event == null || dismissed) return super.dispatchKeyEvent(event)
        val keyCode = event.keyCode
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return handleBackKey(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            val footerFocused =
                prevButton.hasFocus() || nextButton.hasFocus() || finishButton.hasFocus()
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!footerFocused) {
                    stageView.setAutoCycle(false)
                    stageView.stepChapter(-1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!footerFocused) {
                    stageView.setAutoCycle(false)
                    stageView.stepChapter(1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                -> if (!prevButton.hasFocus() && !nextButton.hasFocus()) {
                    dismissAnimated()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDetachedFromWindow() {
        stopSpotlightLoop()
        animate().cancel()
        cardContainer.animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        if (spotlightReady && spotlight.writeTo(cutoutRect)) {
            val radius = minOf(cutoutRect.height() * 0.5f, host.dpPx(16f).toFloat())
            canvas.drawRoundRect(cutoutRect, radius, radius, punchPaint)
            outerGlowPaint.strokeWidth = host.dpPx(4f).toFloat()
            canvas.drawRoundRect(cutoutRect, radius, radius, outerGlowPaint)
            focusRingPaint.strokeWidth = host.dpPx(2f).toFloat()
            canvas.drawRoundRect(cutoutRect, radius, radius, focusRingPaint)
        }
        super.onDraw(canvas)
    }

    private fun handleBackKey(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) {
                event.startTracking()
                trackingBackDown = true
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            val tracked = trackingBackDown
            trackingBackDown = false
            if (tracked && !event.isCanceled) dismissAnimated()
            return true
        }
        return false
    }

    private fun renderChapter(chapter: TvAppleGuideStageView.ChapterInfo) {
        KinoFirstPlayGuideUiSupport.syncChapterUi(
            host,
            isChinese,
            chapter,
            eyebrowLabel,
            titleLabel,
            detailLabel,
            indicatorDots,
            nextButton,
        )
    }

    private fun retargetSpotlight() {
        val lookup = buttonLookup ?: return
        if (!isAttachedToWindow) return
        val chapter = TvAppleGuideStageView.getPlayerChapter(stageView.getChapter(), isChinese)
        val targetView = KinoFirstPlayGuideUiSupport.findSpotlightTarget(lookup, chapter.buttonKey)
            ?: return

        getLocationInWindow(overlayCoords)
        targetView.getLocationInWindow(targetCoords)
        val pad = host.dpPx(5f).toFloat()
        val l = targetCoords[0] - overlayCoords[0] - pad
        val t = targetCoords[1] - overlayCoords[1] - pad
        val r = l + targetView.width + pad * 2f
        val b = t + targetView.height + pad * 2f

        if (!spotlightReady || host.isReducedMotion) {
            spotlight.snap(l, t, r, b)
            spotlightReady = true
            invalidate()
            return
        }
        spotlight.target(l, t, r, b)
        if (spotlightStep == null) {
            val step = MotionLoop.Step { dt ->
                if (dismissed || !isAttachedToWindow) {
                    spotlightStep = null
                    return@Step false
                }
                val stillMoving = spotlight.step(dt)
                invalidate()
                if (!stillMoving) spotlightStep = null
                stillMoving
            }
            spotlightStep = step
            MotionLoop.add(step)
        }
    }

    private fun stopSpotlightLoop() {
        spotlightStep?.let { MotionLoop.remove(it) }
        spotlightStep = null
    }

    private fun createLabel(text: String?, sizeSp: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            this.text = text
            setTextColor(color)
            textSize = sizeSp
            fontFeatureSettings = "kern"
        }

    companion object {
        const val KEY_TV_PLAY_GUIDE_SEEN: String = "tv_play_guide_seen_v1"

        private const val PREFS_NAME: String = "kino_onboarding"
        private const val SCRIM_COLOR: Int = 0x9A05070C.toInt()
        private const val HALO_COLOR: Int = 0x42F5F5F7
        private const val RING_COLOR: Int = 0xF4FFFFFF.toInt()

        @JvmStatic
        fun shouldShowOnce(store: Store?): Boolean =
            store != null && !store.getBoolean(KEY_TV_PLAY_GUIDE_SEEN, false)

        @JvmStatic
        fun markSeen(store: Store?) {
            store?.putBoolean(KEY_TV_PLAY_GUIDE_SEEN, true)
        }

        @JvmStatic
        fun reset(store: Store?) {
            store?.putBoolean(KEY_TV_PLAY_GUIDE_SEEN, false)
        }
    }
}
