// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.widget.Button
import kotlin.math.max
import com.poixtig.kino.core.KinoAppHost

/** Original text-only TV selection controls, shared by the detail page and player picker. */
internal class TvCompactEpisodeGrid private constructor(
    longest: Int,
    hasSpecs: Boolean,
    longTitle: Boolean
) {
    @JvmField
    val columns: Int = when {
        longest >= 24 -> 3
        longest >= 13 -> 4
        longest >= 7 -> 5
        else -> 6
    }

    @JvmField
    val gravity: Int =
        if (columns <= 4 || hasSpecs || longTitle) {
            Gravity.START or Gravity.CENTER_VERTICAL
        } else {
            Gravity.CENTER
        }

    @JvmField
    val minHeightDp: Int = if (hasSpecs) 62 else 52

    fun button(
        host: KinoAppHost,
        tag: String?,
        name: String?,
        parts: Array<String>?,
        bookmarked: Boolean,
        action: Runnable
    ): Button {
        val safeTitle = if (parts != null && parts.isNotEmpty()) parts[0] else ""
        val button = host.makeHostButton(safeTitle, tag, action)
        button.contentDescription = name
        button.isSingleLine = false
        button.maxLines = 6
        button.ellipsize = null
        button.includeFontPadding = false
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (columns <= 3) 13.5f else 14f)
        button.setLineSpacing(host.dpPx(2.5f).toFloat(), 1.06f)
        button.gravity = gravity
        button.minHeight = host.dpPx(minHeightDp.toFloat())
        button.minimumHeight = host.dpPx(minHeightDp.toFloat())
        style(host, button, parts, false, bookmarked)
        return button
    }

    companion object {
        @JvmStatic
        fun forPage(
            host: KinoAppHost?,
            line: TvSeriesScraper.ScrapedLine?,
            order: List<Int>?,
            start: Int,
            end: Int,
            scrapedOrder: Boolean
        ): TvCompactEpisodeGrid? {
            if (host == null || line == null || order == null) return null
            if (host.hostPrefs.getBoolean(Prefs.TV_EPISODE_CARDS, true)) return null
            var longest = 0
            var hasSpecs = false
            var longTitle = false
            val safeStart = max(0, start)
            val safeEnd = minOf(end, order.size)
            for (i in safeStart until safeEnd) {
                val episode = line.atSourceIndex(order[i])
                val label = TvSeriesScraper.formatGridEpisodeLabel(episode, false, scrapedOrder)
                val parts = TvSeriesScraper.formatGridEpisodeCardParts(episode, false, scrapedOrder)
                if (label != null) longest = max(longest, label.length)
                if (parts != null && parts.size > 1) {
                    if (parts[1].isNotEmpty()) hasSpecs = true
                }
                if (parts != null && parts.isNotEmpty()) {
                    if (parts[0].length > 12) longTitle = true
                }
            }
            return TvCompactEpisodeGrid(longest, hasSpecs, longTitle)
        }

        @JvmStatic
        fun style(
            host: KinoAppHost,
            button: Button,
            parts: Array<String>?,
            focus: Boolean,
            bookmarked: Boolean
        ) {
            styleAppleEpisodeCard(host, button, focus, bookmarked)
            val titlePart = if (parts != null && parts.isNotEmpty()) parts[0] else ""
            val specPart = if (parts != null && parts.size > 1) parts[1] else ""
            bindEpisodeCardText(button, titlePart, specPart, focus)
        }

        @JvmStatic
        fun bindEpisodeCardText(
            b: Button,
            titlePart: String?,
            specPart: String?,
            focused: Boolean
        ) {
            val safeTitle = titlePart ?: ""
            val safeSpec = specPart?.trim() ?: ""
            if (safeSpec.isEmpty()) {
                b.text = safeTitle
                return
            }
            val ssb = SpannableStringBuilder()
            ssb.append(safeTitle)
            val titleEnd = ssb.length
            ssb.append('\n')
            val specStart = ssb.length
            ssb.append(safeSpec)
            val specEnd = ssb.length
            val titleColor = if (focused) 0xff0e0e11.toInt() else 0xfff5f5f7.toInt()
            val specColor = if (focused) 0xcc1e1e22.toInt() else 0xccd1d1d4.toInt()
            ssb.setSpan(
                ForegroundColorSpan(titleColor),
                0,
                titleEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                ForegroundColorSpan(specColor),
                specStart,
                specEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            ssb.setSpan(
                RelativeSizeSpan(0.84f),
                specStart,
                specEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            b.text = ssb
        }

        @JvmStatic
        fun styleAppleEpisodeCard(
            a: KinoAppHost,
            b: Button,
            focused: Boolean,
            activeBookmark: Boolean
        ) {
            FocusMotion.unclipAncestors(b)
            val d = GradientDrawable()
            d.shape = GradientDrawable.RECTANGLE
            d.cornerRadius = a.dpPx(13f).toFloat()
            val duration = if (a.isReducedMotion) 0L else 130L
            when {
                focused -> {
                    d.setColor(0xfff5f5f7.toInt())
                    d.setStroke(max(1, a.dpPx(1f)), 0xffffffff.toInt())
                    b.setTextColor(0xff0e0e11.toInt())
                    b.setTypeface(null, Typeface.BOLD)
                    val scale = if (a.isReducedMotion) 1f else 1.03f
                    b.animate().scaleX(scale).scaleY(scale).setDuration(duration).start()
                }
                activeBookmark -> {
                    d.setColor(0x2effffff)
                    d.setStroke(max(1, a.dpPx(1f)), 0x88f5f5f7.toInt())
                    b.setTextColor(0xfff5f5f7.toInt())
                    b.setTypeface(null, Typeface.BOLD)
                    b.animate().scaleX(1f).scaleY(1f).setDuration(duration).start()
                }
                else -> {
                    d.setColor(0x1effffff)
                    d.setStroke(max(1, a.dpPx(1f)), 0x20ffffff)
                    b.setTextColor(0xedf5f5f7.toInt())
                    b.setTypeface(null, Typeface.NORMAL)
                    b.animate().scaleX(1f).scaleY(1f).setDuration(duration).start()
                }
            }
            b.background = d
            b.setPadding(a.dpPx(13f), a.dpPx(10f), a.dpPx(13f), a.dpPx(10f))
        }
    }
}
