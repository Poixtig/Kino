// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.poixtig.kino.ui.KinoPosterShimmerDrawable
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/** Presentation only: callers own image loading, identity, actions and focus restoration. */
internal object TvPosterCard {
    const val FOCUS_SCALE = TvDesignTokens.MEDIA_CARD_SCALE
    private const val IDLE_TITLE_COLOR = TvTheme.MUTED
    private const val FOCUSED_TITLE_COLOR = TvTheme.TEXT
    private const val TAG_POSTER_VIEW = 0x5f505354 // "PST"
    private const val TAG_DOUBAN_BADGE = 0x5f444242 // "DBB"
    private const val TAG_RIM_DRAWABLE = 0x5f52494d // "RIM"
    private const val TAG_OUTLINE_INSTALLED = 0x5f4f5554 // "OUT"
    private const val TAG_LIFT_CTRL = 0x5f4c4654 // "LFT"

    @JvmStatic
    fun focusInsetPx(artSize: Int, minimum: Int): Int =
        maxOf(minimum, ceil((artSize * (FOCUS_SCALE - 1f) * 0.5f).toDouble()).toInt() + 1)

    @JvmStatic
    fun focusedArtPixels(restingPixels: Int): Int =
        ceil(restingPixels * FOCUS_SCALE.toDouble()).toInt()

    /** Keep the lifted bitmap inside the card's own compositing bounds while pressed. */
    @JvmStatic
    fun padHomePoster(a: KinoAppHost, card: View, artWidth: Int, artHeight: Int) {
        val minimum = a.dpPx(4f)
        val horizontal = focusInsetPx(artWidth, minimum)
        card.setPadding(horizontal, focusInsetPx(artHeight, minimum), horizontal, minimum)
    }

    @JvmStatic
    fun resolveArtworkSurface(card: View?): View? {
        if (card == null) return null
        if (card is ViewGroup && card.childCount > 0) {
            return card.getChildAt(0)
        }
        return card
    }

    /** Tight 1:1 edge highlight that blooms cleanly with lift progress without detached boxes. */
    private class PosterRimDrawable(
        private val radiusPx: Float,
        idleStrokePx: Float,
        focusStrokePx: Float
    ) : Drawable() {
        private val idlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val contrastPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ambientHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val idleRect = RectF()
        private val focusRect = RectF()
        private val idleStrokePx: Float = maxOf(1f, idleStrokePx)
        private val focusStrokePx: Float = maxOf(2f, focusStrokePx)
        private var focusProgress = 0f

        init {
            idlePaint.style = Paint.Style.STROKE
            idlePaint.strokeWidth = this.idleStrokePx
            idlePaint.color = 0x12ffffff

            focusPaint.style = Paint.Style.STROKE
            focusPaint.strokeWidth = this.focusStrokePx
            focusPaint.color = TvTheme.FOCUS

            contrastPaint.style = Paint.Style.STROKE
            contrastPaint.strokeWidth = this.focusStrokePx * 1.85f
            contrastPaint.color = TvDesignTokens.BG_CANVAS

            ambientHaloPaint.style = Paint.Style.STROKE
            ambientHaloPaint.strokeWidth = this.focusStrokePx * 2.1f
            ambientHaloPaint.color = TvTheme.FOCUS_HALO
        }

        fun setFocusProgress(p: Float) {
            val clamped = p.coerceIn(0f, 1f)
            if (abs(clamped - focusProgress) < 0.002f) return
            focusProgress = clamped
            invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            val hIdle = idleStrokePx * 0.5f
            idleRect.set(
                bounds.left + hIdle,
                bounds.top + hIdle,
                bounds.right - hIdle,
                bounds.bottom - hIdle
            )
            val hFocus = focusStrokePx * 0.5f
            focusRect.set(
                bounds.left + hFocus,
                bounds.top + hFocus,
                bounds.right - hFocus,
                bounds.bottom - hFocus
            )
        }

        override fun draw(canvas: Canvas) {
            val maxR = minOf(idleRect.width(), idleRect.height()) * 0.5f
            val idleR = maxOf(0f, minOf(radiusPx - idleStrokePx * 0.5f, maxR))
            if (focusProgress < 0.995f) {
                idlePaint.alpha = (0x12 * (1f - focusProgress * 0.7f)).roundToInt()
                canvas.drawRoundRect(idleRect, idleR, idleR, idlePaint)
            }
            if (focusProgress > 0.005f) {
                val focusR = maxOf(0f, minOf(radiusPx - focusStrokePx * 0.5f, maxR))
                ambientHaloPaint.alpha = (44f * focusProgress).roundToInt()
                canvas.drawRoundRect(focusRect, focusR, focusR, ambientHaloPaint)
                contrastPaint.alpha = (196f * focusProgress).roundToInt()
                canvas.drawRoundRect(focusRect, focusR, focusR, contrastPaint)
                focusPaint.alpha = (255f * focusProgress).roundToInt()
                canvas.drawRoundRect(focusRect, focusR, focusR, focusPaint)
            }
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class PosterLiftController(
        val card: View,
        val artSurface: View,
        val title: TextView?,
        val badge: TextView?,
        val rim: PosterRimDrawable?
    ) {
        val progress = MotionSpring(0f, TvDesignTokens.TV_SPRING_FREQ, TvDesignTokens.TV_SPRING_THRESH)
        var reducedMotion = false
        var maxTyPx = 0f
        var liftedTzPx = 0f
        var step: MotionLoop.Step? = null

        fun update(
            focused: Boolean,
            reduced: Boolean,
            immediate: Boolean,
            maxTy: Float,
            liftedTz: Float
        ) {
            maxTyPx = maxTy
            liftedTzPx = liftedTz
            reducedMotion = reduced
            if (title != null && (immediate || reduced)) {
                val targetTitleColor = if (focused) FOCUSED_TITLE_COLOR else IDLE_TITLE_COLOR
                if (title.currentTextColor != targetTitleColor) {
                    title.setTextColor(targetTitleColor)
                }
            }
            val targetP = if (focused) 1f else 0f
            if (immediate ||
                reduced ||
                FocusMotion.isRapidKeyRepeatActive() ||
                !artSurface.isAttachedToWindow
            ) {
                stop()
                progress.snap(targetP)
                apply(targetP)
                return
            }
            progress.target(targetP)
            if (!progress.step(0f)) {
                stop()
                apply(progress.value)
                return
            }
            apply(progress.value)
            if (step == null) {
                val loopStep = MotionLoop.Step { dt ->
                    if (!card.isAttachedToWindow || !artSurface.isAttachedToWindow) {
                        step = null
                        return@Step false
                    }
                    val moving = progress.step(dt)
                    apply(progress.value)
                    if (!moving) step = null
                    moving
                }
                step = loopStep
                MotionLoop.add(loopStep)
            }
        }

        fun apply(p: Float) {
            val clamped = p.coerceIn(0f, 1f)
            val lift = if (reducedMotion) 0f else clamped
            val scale = 1f + (FOCUS_SCALE - 1f) * lift
            artSurface.scaleX = scale
            artSurface.scaleY = scale
            if (Build.VERSION.SDK_INT >= 21) {
                if (artSurface.translationZ != 0f) {
                    artSurface.translationZ = 0f
                }
                if (card !== artSurface && card.translationZ != 0f) {
                    card.translationZ = 0f
                }
            }
            rim?.setFocusProgress(clamped)
            if (title != null) {
                val titleColor = FocusMotion.lerpColor(IDLE_TITLE_COLOR, FOCUSED_TITLE_COLOR, clamped)
                if (title.currentTextColor != titleColor) {
                    title.setTextColor(titleColor)
                }
            }
            if (badge != null) {
                badge.alpha = 0.82f + 0.18f * clamped
            }
            if (card is ViewGroup) {
                val ty = maxTyPx * lift
                for (i in 1 until card.childCount) {
                    card.getChildAt(i)?.translationY = ty
                }
            }
        }

        fun stop() {
            step?.let { MotionLoop.remove(it) }
            step = null
        }
    }

    @JvmStatic
    fun artwork(a: KinoAppHost, art: ImageView) {
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        art.background = KinoPosterShimmerDrawable(
            art, TvTheme.CARD_PLACEHOLDER, a.dpPx(12f).toFloat(), a.isReducedMotion
        )
        art.clipToOutline = true
    }

    /** Creates a consistent, sleek top-right Douban rating badge pill over poster artwork. */
    @JvmStatic
    fun createDoubanBadge(a: KinoAppHost): TextView {
        val badge = posterText(a, "", 11.5f, 0xfff2c55c.toInt())
        badge.tag = "card-douban-score"
        badge.setTypeface(null, Typeface.BOLD)
        badge.isSingleLine = true
        badge.includeFontPadding = false
        val padH = a.dpPx(6.5f)
        val padV = a.dpPx(2.5f)
        badge.setPadding(padH, padV, padH, padV)
        val bg = GradientDrawable()
        bg.setColor(0xd8121216.toInt())
        bg.cornerRadius = a.dpPx(6f).toFloat()
        bg.setStroke(maxOf(1, a.dpPx(0.8f)), 0x38f2c55c)
        badge.background = bg
        badge.visibility = View.GONE
        return badge
    }

    @JvmStatic
    fun attachDoubanBadge(a: KinoAppHost?, container: FrameLayout?, video: Cms.Video?) {
        attachDoubanBadge(a, container, video, 0)
    }

    @JvmStatic
    fun attachDoubanBadge(
        a: KinoAppHost?,
        container: FrameLayout?,
        video: Cms.Video?,
        scopeToken: Int
    ) {
        if (a == null || container == null || video == null) return
        val badge = createDoubanBadge(a)
        val lp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
        val margin = a.dpPx(6f)
        lp.topMargin = margin
        lp.rightMargin = margin
        container.addView(badge, lp)
        container.setTag(TAG_DOUBAN_BADGE, badge)
        DoubanScoreRepository.bindBadge(a, badge, video, scopeToken)
    }

    @JvmStatic
    fun wrapArtworkWithDoubanBadge(
        a: KinoAppHost,
        art: ImageView,
        video: Cms.Video?,
        showBadge: Boolean
    ): FrameLayout = wrapArtworkWithDoubanBadge(a, art, video, showBadge, 0)

    @JvmStatic
    fun wrapArtworkWithDoubanBadge(
        a: KinoAppHost,
        art: ImageView,
        video: Cms.Video?,
        showBadge: Boolean,
        scopeToken: Int
    ): FrameLayout {
        val wrap = FrameLayout(a.asActivity())
        wrap.clipChildren = true
        wrap.addView(art, FrameLayout.LayoutParams(-1, -1))
        wrap.setTag(TAG_POSTER_VIEW, art)
        if (showBadge && video != null) {
            attachDoubanBadge(a, wrap, video, scopeToken)
        }
        return wrap
    }

    /** Finds the underlying poster ImageView even when wrapped inside a badge FrameLayout. */
    @JvmStatic
    fun findPosterView(root: View?): ImageView? {
        if (root == null) return null
        if (root is ImageView) return root
        val tagged = root.getTag(TAG_POSTER_VIEW)
        if (tagged is ImageView) return tagged
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findPosterView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    /** Finds the Douban rating badge TextView attached to a poster card, if present. */
    @JvmStatic
    fun findDoubanBadge(root: View?): TextView? {
        if (root == null) return null
        if (root is TextView && "card-douban-score" == root.tag) {
            return root
        }
        val tagged = root.getTag(TAG_DOUBAN_BADGE)
        if (tagged is TextView) return tagged
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findDoubanBadge(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Unbinds both the nested poster [ImageView] and any Douban rating badge inside a card so
     * late image or rating callbacks cannot backfill offscreen cards or leak views. Preserves
     * `card.getTag()` focus identity and the badge's `"card-douban-score"` tag.
     */
    @JvmStatic
    fun unbindCard(card: View?) {
        if (card == null) return
        card.animate().cancel()
        val ctrl = card.getTag(TAG_LIFT_CTRL)
        if (ctrl is PosterLiftController) {
            ctrl.stop()
        }
        findPosterView(card)?.let { ImageLoader.unbind(it) }
        findDoubanBadge(card)?.let { DoubanScoreRepository.unbindBadge(it) }
    }

    @JvmStatic
    fun focus(a: KinoAppHost?, card: View?, title: TextView?, focused: Boolean) {
        focus(a, card, title, focused, 12)
    }

    @JvmStatic
    fun focus(a: KinoAppHost?, card: View?, title: TextView?, focused: Boolean, cornerDp: Int) {
        if (card == null || a == null) return
        card.animate().cancel()
        if (card.scaleX != 1f) card.scaleX = 1f
        if (card.scaleY != 1f) card.scaleY = 1f
        if (card.background != null) card.background = null
        if (card is ViewGroup) {
            card.clipChildren = false
            card.clipToPadding = false
        }
        val parent = card.parent
        if (parent is ViewGroup) {
            val cls = parent.javaClass.name
            if (!cls.contains("RecyclerView")) {
                parent.clipChildren = false
                parent.clipToPadding = false
            }
        }

        val artSurface = resolveArtworkSurface(card) ?: return

        val radiusPx = maxOf(1, a.dpPx(cornerDp.toFloat()))
        val fmState = FocusMotion.state(card)
        fmState.gain = FOCUS_SCALE
        fmState.radiusPx = radiusPx

        if (Build.VERSION.SDK_INT >= 21) {
            if (card !== artSurface && card.outlineProvider != null) {
                card.outlineProvider = null
            }
            if (artSurface.getTag(TAG_OUTLINE_INSTALLED) == null) {
                artSurface.setTag(TAG_OUTLINE_INSTALLED, java.lang.Boolean.TRUE)
                artSurface.clipToOutline = true
                artSurface.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        val w = maxOf(1, view.width)
                        val h = maxOf(1, view.height)
                        outline.setRoundRect(0, 0, w, h, radiusPx.toFloat())
                        outline.alpha = 0f
                    }
                }
                if (Build.VERSION.SDK_INT >= 28) {
                    artSurface.outlineAmbientShadowColor = Color.TRANSPARENT
                    artSurface.outlineSpotShadowColor = Color.TRANSPARENT
                }
            }
        }

        var rim: PosterRimDrawable? = null
        if (Build.VERSION.SDK_INT >= 23) {
            val existingRim = artSurface.getTag(TAG_RIM_DRAWABLE)
            if (existingRim is PosterRimDrawable) {
                rim = existingRim
            } else {
                rim = PosterRimDrawable(
                    radiusPx.toFloat(), a.dpPx(0.8f).toFloat(), a.dpPx(1.9f).toFloat()
                )
                artSurface.setTag(TAG_RIM_DRAWABLE, rim)
                artSurface.foreground = rim
            }
        }

        val reduced = FocusMotion.isReducedMotion(a)
        val badge = findDoubanBadge(card)
        val existingCtrl = card.getTag(TAG_LIFT_CTRL)
        val ctrl = if (existingCtrl is PosterLiftController &&
            existingCtrl.artSurface === artSurface &&
            existingCtrl.rim === rim
        ) {
            existingCtrl
        } else {
            PosterLiftController(card, artSurface, title, badge, rim)
        }
        if (ctrl !== existingCtrl) {
            if (existingCtrl is PosterLiftController) {
                existingCtrl.stop()
            }
            card.setTag(TAG_LIFT_CTRL, ctrl)
        }
        // Pure GPU matrix scaleX/scaleY + rim alpha is lightweight even during shelf scrolling;
        // only fast-snap on sustained D-pad key-repeat hold so normal movie browsing always keeps smooth spring lift.
        val immediate = FocusMotion.isRapidKeyRepeatActive()
        ctrl.update(focused, reduced, immediate, a.dpPx(5.5f).toFloat(), a.dpPx(4f).toFloat())
    }

    private fun posterText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
