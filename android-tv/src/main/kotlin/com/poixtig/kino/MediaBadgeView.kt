// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import com.poixtig.kino.core.KinoAppHost

/**
 * Plain-text typography capsule pills for media specification badges on Android TV, phone, and
 * tablet.
 */
internal object MediaBadgeView {
    const val LINE_PICKER_MAX_BADGES = 3
    const val HERO_MAX_BADGES = 5

    @Volatile
    private var assetAttempted = false

    @JvmStatic
    fun ensureAssetsLoaded(context: Context?) {
        if (assetAttempted || context == null) return
        synchronized(MediaBadgeView::class.java) {
            if (assetAttempted) return
            assetAttempted = true
            try {
                context.assets.open("ui-spec/badge-rules.json").use { stream ->
                    MediaBadges.loadDefaultFromStream(stream)
                }
            } catch (_: Exception) {
                // Built-in rules in MediaBadges match shared/ui-spec/badge-rules.json 1:1.
            }
        }
    }

    /**
     * Extracts per-line badges strictly from line name + representative episode (never polluted by
     * series-level `video.remarks`).
     */
    @JvmStatic
    fun extractForLineOnly(
        context: Context?,
        line: Cms.Line?,
        episode: Cms.Episode?
    ): List<MediaBadges.Badge> {
        ensureAssetsLoaded(context)
        val lineName = line?.name
        val target = episode
            ?: if (line?.episodes != null && line.episodes.isNotEmpty()) line.episodes[0] else null
        return MediaBadges.extractBadgesFromSources(lineName, target?.name, target?.url)
    }

    /**
     * Extracts hero badges for the active line/episode, falling back to series `remarks` only
     * when the active line and episode yield no spec tags.
     */
    @JvmStatic
    fun extractForHero(
        context: Context?,
        remarks: String?,
        line: Cms.Line?,
        episode: Cms.Episode?
    ): List<MediaBadges.Badge> {
        val lineBadges = extractForLineOnly(context, line, episode)
        if (lineBadges.isNotEmpty()) return lineBadges
        ensureAssetsLoaded(context)
        return MediaBadges.extractBadges(remarks)
    }

    /** Wrapping zero-dependency flow container so badges wrap cleanly at 100/110/120% scale. */
    internal class BadgeFlowLayout(
        context: Context,
        gapPx: Int,
        private var centered: Boolean
    ) : ViewGroup(context) {
        private var horizontalGapPx = gapPx
        private var verticalGapPx = gapPx

        init {
            clipChildren = false
            clipToPadding = false
        }

        fun setGapPx(gapPx: Int) {
            horizontalGapPx = gapPx
            verticalGapPx = gapPx
        }

        fun setCentered(centered: Boolean) {
            this.centered = centered
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val widthMode = MeasureSpec.getMode(widthMeasureSpec)
            val maxWidth =
                if (widthMode == MeasureSpec.UNSPECIFIED) {
                    Int.MAX_VALUE
                } else {
                    max(0, MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
                }
            var rowW = 0
            var rowH = 0
            var totalW = 0
            var totalH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val lp = child.layoutParams
                val childWSpec =
                    when {
                        lp != null && lp.width > 0 ->
                            MeasureSpec.makeMeasureSpec(min(maxWidth, lp.width), MeasureSpec.EXACTLY)
                        widthMode == MeasureSpec.UNSPECIFIED ->
                            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                        else ->
                            MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST)
                    }
                val childHSpec =
                    if (lp != null && lp.height > 0) {
                        MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                    } else {
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                    }
                child.measure(childWSpec, childHSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (rowW > 0 && rowW + horizontalGapPx + cw > maxWidth) {
                    totalW = max(totalW, rowW)
                    totalH += rowH + verticalGapPx
                    rowW = cw
                    rowH = ch
                } else {
                    if (rowW > 0) rowW += horizontalGapPx
                    rowW += cw
                    rowH = max(rowH, ch)
                }
            }
            if (rowW > 0) {
                totalW = max(totalW, rowW)
                totalH += rowH
            }
            val measuredW =
                if (widthMode == MeasureSpec.EXACTLY) {
                    MeasureSpec.getSize(widthMeasureSpec)
                } else {
                    min(maxWidth, totalW + paddingLeft + paddingRight)
                }
            val measuredH = totalH + paddingTop + paddingBottom
            setMeasuredDimension(
                resolveSize(measuredW, widthMeasureSpec),
                resolveSize(measuredH, heightMeasureSpec)
            )
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = max(0, (r - l) - paddingLeft - paddingRight)
            var y = paddingTop
            var i = 0
            while (i < childCount) {
                val rowStart = i
                var rowW = 0
                var rowH = 0
                while (i < childCount) {
                    val child = getChildAt(i)
                    if (child.visibility == GONE) {
                        i++
                        continue
                    }
                    val cw = child.measuredWidth
                    val ch = child.measuredHeight
                    if (rowW > 0 && rowW + horizontalGapPx + cw > availW) break
                    if (rowW > 0) rowW += horizontalGapPx
                    rowW += cw
                    rowH = max(rowH, ch)
                    i++
                }
                var x = paddingLeft + if (centered) max(0, (availW - rowW) / 2) else 0
                for (j in rowStart until i) {
                    val child = getChildAt(j)
                    if (child.visibility == GONE) continue
                    val cw = child.measuredWidth
                    val ch = child.measuredHeight
                    val cy = y + (rowH - ch) / 2
                    child.layout(x, cy, x + cw, cy + ch)
                    x += cw + horizontalGapPx
                }
                if (rowH > 0) {
                    y += rowH + verticalGapPx
                }
            }
        }
    }

    @JvmStatic
    fun createRow(a: KinoAppHost, tag: String?, centered: Boolean): BadgeFlowLayout =
        BadgeFlowLayout(a.asActivity(), a.dpPx(6f), centered).apply {
            this.tag = tag
            visibility = View.GONE
        }

    @JvmStatic
    fun populateRow(
        a: KinoAppHost,
        container: ViewGroup?,
        badges: List<MediaBadges.Badge>?,
        maxBadges: Int,
        compact: Boolean,
        tvStyle: Boolean
    ) {
        if (container == null) return
        container.removeAllViews()
        if (badges.isNullOrEmpty() || maxBadges == 0) {
            container.visibility = View.GONE
            return
        }
        val gapDp = if (compact) 4 else if (tvStyle) 8 else 6
        if (container is BadgeFlowLayout) {
            container.setGapPx(a.dpPx(gapDp.toFloat()))
        }
        val limit = if (maxBadges > 0) min(maxBadges, badges.size) else badges.size
        for (i in 0 until limit) {
            container.addView(createPill(a, badges[i], compact, tvStyle), ViewGroup.LayoutParams(-2, -2))
        }
        container.visibility = View.VISIBLE
    }

    @JvmStatic
    fun createPill(
        a: KinoAppHost,
        badge: MediaBadges.Badge,
        compact: Boolean,
        tvStyle: Boolean
    ): TextView {
        val palette = colorsForStyle(badge.style)
        val reduceTransparency =
            a.hostPrefs != null && a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val textColor = palette[0]
        val fillColor = if (reduceTransparency) palette[3] else palette[1]
        val strokeColor = if (reduceTransparency) ensureMinAlpha(palette[2], 0x73) else palette[2]

        val textSp = if (compact) 10.5f else if (tvStyle) 13f else 11.5f
        val padHDp = if (compact) 6.5f else if (tvStyle) 9.5f else 8f
        val padVDp = if (compact) 2.5f else if (tvStyle) 4f else 3f
        val radiusDp = if (compact) 5.5f else if (tvStyle) 6.5f else 6f
        val strokeDp = 1.0f
        val letterSpacing = if (compact) 0.02f else 0.03f

        val tv = badgeText(a, formatBadgeDisplayLabel(badge), textSp, textColor)
        tv.tag = "media-badge:${badge.id}"
        tv.isSingleLine = true
        tv.ellipsize = TextUtils.TruncateAt.END
        tv.includeFontPadding = false
        tv.setTypeface(null, Typeface.BOLD)
        tv.gravity = Gravity.CENTER
        tv.letterSpacing = letterSpacing
        val padH = a.dpPx(padHDp)
        val padV = a.dpPx(padVDp)
        tv.setPadding(padH, padV, padH, padV)
        val icon = createVectorGlyphForBadge(a, badge, textColor, compact, tvStyle)
        if (icon != null) {
            tv.setCompoundDrawables(icon, null, null, null)
            tv.compoundDrawablePadding = a.dpPx(if (compact) 4f else 5f)
        }
        UiCompat.setBackground(tv, pillDrawable(a, fillColor, strokeColor, radiusDp, strokeDp))
        return tv
    }

    private fun formatBadgeDisplayLabel(badge: MediaBadges.Badge): String =
        KinoMediaBadgeLayoutSupport.formatBadgeDisplayLabel(badge)

    private fun createVectorGlyphForBadge(
        a: KinoAppHost,
        badge: MediaBadges.Badge,
        tintColor: Int,
        compact: Boolean,
        tvStyle: Boolean
    ): Drawable? =
        KinoMediaBadgeLayoutSupport.createVectorGlyphForBadge(a, badge, tintColor, compact, tvStyle)

    private fun pillDrawable(
        a: KinoAppHost,
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
        strokeDp: Float
    ): GradientDrawable =
        KinoMediaBadgeLayoutSupport.pillDrawable(a, fillColor, strokeColor, radiusDp, strokeDp)

    private fun ensureMinAlpha(argb: Int, minAlpha: Int): Int =
        KinoMediaBadgeLayoutSupport.ensureMinAlpha(argb, minAlpha)

    @JvmStatic
    fun colorsForStyle(style: String?): IntArray =
        KinoMediaBadgeLayoutSupport.colorsForStyle(style)

    private fun badgeText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
