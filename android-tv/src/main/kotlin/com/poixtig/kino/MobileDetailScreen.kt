// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.ImageView
import com.poixtig.kino.ui.KinoAmbientExtractor
import kotlin.math.max

/**
 * Portrait & tablet immersive video detail helpers (ambient extraction, season parsing, touch
 * feedback, and frosted glass pill drawables).
 */
internal object MobileDetailScreen {

    @JvmStatic
    fun bindTouchFeedback(v: View) {
        v.isFocusable = false
        v.isFocusableInTouchMode = false
        v.setOnTouchListener { view, event ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_DOWN) {
                view.alpha = 0.72f
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                view.alpha = 1.0f
            }
            false
        }
    }

    @JvmStatic
    fun glassBg(
        a: com.poixtig.kino.core.KinoAppHost,
        fillColor: Int,
        strokeColor: Int,
        radiusDp: Float,
    ): GradientDrawable {
        val gd = GradientDrawable()
        gd.setColor(fillColor)
        gd.cornerRadius = a.dpPx(radiusDp).toFloat()
        gd.setStroke(max(1, a.dpPx(0.8f)), strokeColor)
        return gd
    }

    @JvmStatic
    fun defaultAmbientForTitle(title: String?): Int =
        KinoAmbientExtractor.defaultAmbientForTitle(title)

    @JvmStatic
    fun extractAmbientColor(bmp: Bitmap?, fallback: Int): Int =
        KinoAmbientExtractor.extractAmbientColor(bmp, fallback)

    class EpisodeDisplay(
        @JvmField val cleanTitle: String,
        @JvmField val specBadge: String,
    )

    class PortraitBackdropView(context: Context) : View(context) {
        val posterBitmap: Bitmap?
            get() = null
    }

    class PosterHookImageView(context: Context) : ImageView(context)

    class SeasonMeta(
        @JvmField val baseTitle: String,
        @JvmField val seasonNumber: Int,
        @JvmField val seasonLabel: String,
        @JvmField val explicit: Boolean,
    )

    @JvmStatic
    fun parseChineseNumber(raw: String?): Int = KinoAmbientExtractor.parseChineseNumber(raw)

    @JvmStatic
    fun parseSeasonMeta(rawTitle: String?): SeasonMeta {
        val info = KinoAmbientExtractor.parseSeasonMeta(rawTitle)
        return SeasonMeta(
            info.baseTitle,
            info.seasonNumber,
            info.seasonLabel,
            info.explicitSeason,
        )
    }
}
