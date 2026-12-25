// Copyright (C) 2026 Pilipala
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
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import com.poixtig.kino.core.KinoAppHost

/**
 * One-time interactive Apple TV animated playback guide overlay. Highlights real toolbar buttons
 * with a gliding spring spotlight while running the vector remote/HUD demonstration inside a Liquid
 * Glass card. Triggers strictly once on first playback entry unless replayed from Settings.
 */
internal class TvFirstPlayGuideOverlay(
    private val a: KinoAppHost,
    private val store: Store?,
    private val buttonLookup: ButtonLookup?,
    private val onDismissed: Runnable?
) : FrameLayout(a.asActivity()) {
    interface Store {
        fun getBoolean(key: String, fallback: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
    }

    class SharedPrefsStore(ctx: Context) : Store {
        private val sp: SharedPreferences =
            ctx.getSharedPreferences("kino_onboarding", Context.MODE_PRIVATE)

        override fun getBoolean(key: String, fallback: Boolean): Boolean {
            return sp.getBoolean(key, fallback)
        }

        override fun putBoolean(key: String, value: Boolean) {
            sp.edit().putBoolean(key, value).apply()
        }
    }

    fun interface ButtonLookup {
        fun findToolbarButton(actionKey: String?): View?
    }

    private val zh: Boolean
    private val card: LinearLayout
    private val eyebrowView: TextView
    private val titleView: TextView
    private val detailView: TextView
    private val stageView: TvAppleGuideStageView
    private val dotsRow: LinearLayout
    private val prevBtn: TextView
    private val nextBtn: TextView
    private val doneBtn: TextView

    private val spotL = MotionSpring(0f, 22f, 0.5f)
    private val spotT = MotionSpring(0f, 22f, 0.5f)
    private val spotR = MotionSpring(0f, 22f, 0.5f)
    private val spotB = MotionSpring(0f, 22f, 0.5f)
    private var spotPositioned = false
    private var spotAnimator: MotionLoop.Step? = null
    private val selfLoc = IntArray(2)
    private val btnLoc = IntArray(2)
    private val spotDrawRect = RectF()
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var backDownTracked = false
    private var dismissed = false

    init {
        val lang = Locale.getDefault().language
        zh = lang != null && lang.lowercase(Locale.US).startsWith("zh")

        setWillNotDraw(false)
        tag = "tv-first-play-guide"
        isClickable = true
        isFocusable = true
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        clipChildren = false
        clipToPadding = false

        if (Build.VERSION.SDK_INT >= 11) {
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }
        scrimPaint.color = 0x9a05070c.toInt()
        clearPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        haloPaint.style = Paint.Style.STROKE
        haloPaint.color = 0x42f5f5f7
        ringPaint.style = Paint.Style.STROKE
        ringPaint.color = 0xf4ffffff.toInt()

        card = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(24f), a.dpPx(18f), a.dpPx(24f), a.dpPx(18f))
            background = TvGlassTier.createLiquidPanel(a, a.dpPx(24f).toFloat(), TvGlassTier.currentTier(a))
        }
        UiCompat.setElevation(card, 0f)

        val header = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        eyebrowView = hostText(a, "", 12f, TvDesignTokens.TEXT_SECONDARY).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        header.addView(eyebrowView, LinearLayout.LayoutParams(0, -2, 1f))
        val hintPill =
            hostText(a, 
                if (zh) "◀ ▶ 切换 · OK 开始观影" else "◀ ▶ Step · OK Watch",
                11.5f,
                TvDesignTokens.TEXT_TERTIARY
            )
        header.addView(hintPill)
        card.addView(header, LinearLayout.LayoutParams(-1, -2))

        titleView = hostText(a, "", 21f, TvDesignTokens.TEXT_PRIMARY).apply {
            setTypeface(null, Typeface.BOLD)
        }
        val titleLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dpPx(6f) }
        card.addView(titleView, titleLp)

        detailView = hostText(a, "", 13.5f, TvDesignTokens.TEXT_SECONDARY).apply {
            setLineSpacing(a.dpPx(3f).toFloat(), 1f)
        }
        val detailLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dpPx(4f) }
        card.addView(detailView, detailLp)

        stageView = TvAppleGuideStageView(a.asActivity(), zh).apply {
            setMode(TvAppleGuideStageView.MODE_PLAYER_SHOWCASE)
            setReducedMotion(a.isReducedMotion)
            setAutoCycle(true)
            setOnChapterChangedListener { info ->
                syncChapterUi(info)
                updateSpotlightTarget()
            }
        }
        val stageLp = LinearLayout.LayoutParams(-1, a.dpPx(196f)).apply { topMargin = a.dpPx(12f) }
        card.addView(stageView, stageLp)

        val footer = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        prevBtn = KinoFirstPlayGuideUiSupport.makeButton(a, if (zh) "‹ 上一项" else "‹ Prev", false).apply {
            id = UiCompat.generateViewId()
            setOnClickListener {
                stageView.setAutoCycle(false)
                stageView.stepChapter(-1)
            }
        }
        footer.addView(prevBtn)

        dotsRow = LinearLayout(a.asActivity()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        footer.addView(dotsRow, LinearLayout.LayoutParams(0, -2, 1f))

        nextBtn = KinoFirstPlayGuideUiSupport.makeButton(a, if (zh) "下一项 ›" else "Next ›", false).apply {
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
        val nextLp = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = a.dpPx(10f) }
        footer.addView(nextBtn, nextLp)

        doneBtn = KinoFirstPlayGuideUiSupport.makeButton(a, if (zh) "开始观影" else "Start Watching", true).apply {
            id = UiCompat.generateViewId()
            setOnClickListener { dismissAnimated() }
        }
        footer.addView(doneBtn)

        prevBtn.nextFocusRightId = nextBtn.id
        nextBtn.nextFocusLeftId = prevBtn.id
        nextBtn.nextFocusRightId = doneBtn.id
        doneBtn.nextFocusLeftId = nextBtn.id

        val footLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dpPx(14f) }
        card.addView(footer, footLp)

        val cardW = Math.min(a.dpPx(680f), Math.max(a.dpPx(340f), Math.round(a.hostWindowWidth() * 0.68f)))
        val cardLp = FrameLayout.LayoutParams(cardW, -2, Gravity.CENTER).apply {
            bottomMargin = a.dpPx(68f)
        }
        addView(card, cardLp)

        syncChapterUi(TvAppleGuideStageView.getPlayerChapter(0, zh))
        markSeen(store)
    }

    fun showAnimated() {
        if (a.isTvMode()) {
            dismissed = true
            visibility = GONE
            markSeen(store)
            com.poixtig.kino.compose.KinoComposePlaybackToolModals.showFirstPlayGuide(a) {
                onDismissed?.run()
            }
            return
        }
        dismissed = false
        markSeen(store)
        visibility = VISIBLE
        if (a.isReducedMotion) {
            alpha = 1f
            card.scaleX = 1f
            card.scaleY = 1f
        } else {
            alpha = 0f
            card.scaleX = 0.95f
            card.scaleY = 0.95f
            animate().alpha(1f).setDuration(200L).start()
            card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(220L)
                .setInterpolator(FocusMotion.tvSpringCurve())
                .start()
        }
        post {
            if (!dismissed && isAttachedToWindow) {
                updateSpotlightTarget()
                doneBtn.requestFocus()
            }
        }
    }

    fun hideImmediate() {
        dismissed = true
        stopSpotlightAnim()
        animate().cancel()
        card.animate().cancel()
        visibility = GONE
    }

    fun dismissAnimated() {
        if (dismissed) return
        dismissed = true
        markSeen(store)
        stopSpotlightAnim()
        if (a.isReducedMotion || !isAttachedToWindow) {
            visibility = GONE
            onDismissed?.run()
            return
        }
        UiCompat.startWithEndAction(
            animate().alpha(0f).setDuration(180L),
            this,
            180L
        ) {
            visibility = GONE
            onDismissed?.run()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
        if (event == null || dismissed) return super.dispatchKeyEvent(event)
        val key = event.keyCode
        if (key == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) {
                    event.startTracking()
                    backDownTracked = true
                }
                return true
            }
            if (event.action == KeyEvent.ACTION_UP) {
                val wasTracked = backDownTracked
                backDownTracked = false
                if (wasTracked && !event.isCanceled) {
                    dismissAnimated()
                }
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT &&
                !prevBtn.hasFocus() &&
                !nextBtn.hasFocus() &&
                !doneBtn.hasFocus()
            ) {
                stageView.setAutoCycle(false)
                stageView.stepChapter(-1)
                return true
            }
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT &&
                !prevBtn.hasFocus() &&
                !nextBtn.hasFocus() &&
                !doneBtn.hasFocus()
            ) {
                stageView.setAutoCycle(false)
                stageView.stepChapter(1)
                return true
            }
            if ((key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER) &&
                !prevBtn.hasFocus() &&
                !nextBtn.hasFocus()
            ) {
                dismissAnimated()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDetachedFromWindow() {
        stopSpotlightAnim()
        animate().cancel()
        card.animate().cancel()
        super.onDetachedFromWindow()
    }

    private fun syncChapterUi(info: TvAppleGuideStageView.ChapterInfo) {
        KinoFirstPlayGuideUiSupport.syncChapterUi(
            a,
            zh,
            info,
            eyebrowView,
            titleView,
            detailView,
            dotsRow,
            nextBtn
        )
    }

    private fun updateSpotlightTarget() {
        val lookup = buttonLookup ?: return
        if (!isAttachedToWindow) return
        val info = TvAppleGuideStageView.getPlayerChapter(stageView.getChapter(), zh)
        val btn = KinoFirstPlayGuideUiSupport.findSpotlightTarget(lookup, info.buttonKey) ?: return
        getLocationInWindow(selfLoc)
        btn.getLocationInWindow(btnLoc)
        val pad = a.dpPx(5f).toFloat()
        val l = btnLoc[0] - selfLoc[0] - pad
        val t = btnLoc[1] - selfLoc[1] - pad
        val r = l + btn.width + pad * 2f
        val b = t + btn.height + pad * 2f

        if (!spotPositioned || a.isReducedMotion) {
            spotL.snap(l)
            spotT.snap(t)
            spotR.snap(r)
            spotB.snap(b)
            spotPositioned = true
            invalidate()
            return
        }
        spotL.target(l)
        spotT.target(t)
        spotR.target(r)
        spotB.target(b)
        if (spotAnimator == null) {
            val step = MotionLoop.Step { sec ->
                if (dismissed || !isAttachedToWindow) {
                    spotAnimator = null
                    return@Step false
                }
                var moving = spotL.step(sec)
                moving = moving or spotT.step(sec)
                moving = moving or spotR.step(sec)
                moving = moving or spotB.step(sec)
                invalidate()
                if (!moving) spotAnimator = null
                moving
            }
            spotAnimator = step
            MotionLoop.add(step)
        }
    }

    private fun stopSpotlightAnim() {
        val anim = spotAnimator
        if (anim != null) {
            MotionLoop.remove(anim)
            spotAnimator = null
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        if (spotPositioned && spotR.value > spotL.value && spotB.value > spotT.value) {
            spotDrawRect.set(spotL.value, spotT.value, spotR.value, spotB.value)
            val radius = Math.min(spotDrawRect.height() * 0.5f, a.dpPx(16f).toFloat())
            canvas.drawRoundRect(spotDrawRect, radius, radius, clearPaint)
            haloPaint.strokeWidth = a.dpPx(4f).toFloat()
            canvas.drawRoundRect(spotDrawRect, radius, radius, haloPaint)
            ringPaint.strokeWidth = a.dpPx(2f).toFloat()
            canvas.drawRoundRect(spotDrawRect, radius, radius, ringPaint)
        }
        super.onDraw(canvas)
    }

    companion object {
        const val KEY_TV_PLAY_GUIDE_SEEN = "tv_play_guide_seen_v1"

        /** Returns `true` strictly once until Settings replays onboarding. */
        @JvmStatic
        fun shouldShowOnce(store: Store?): Boolean {
            return store != null && !store.getBoolean(KEY_TV_PLAY_GUIDE_SEEN, false)
        }

        @JvmStatic
        fun markSeen(store: Store?) {
            store?.putBoolean(KEY_TV_PLAY_GUIDE_SEEN, true)
        }

        @JvmStatic
        fun reset(store: Store?) {
            store?.putBoolean(KEY_TV_PLAY_GUIDE_SEEN, false)
        }
    }

    private fun hostText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
