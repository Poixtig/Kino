package com.poixtig.kino.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular Kotlin TV search layout metrics and poster art theme extracted from GlobalSearchScreen.java.
 */
class KinoTvLeftKeyboardMetrics(
    @JvmField val outerHPadDp: Int,
    @JvmField val contentWidthDp: Float,
    @JvmField val leftWidthDp: Int,
    @JvmField val splitGapDp: Int,
    @JvmField val leftPadHDp: Int,
    @JvmField val leftPadVDp: Int,
    @JvmField val inputRowHDp: Int,
    @JvmField val inputGapDp: Int,
    @JvmField val suggestSlotHDp: Int,
    @JvmField val reservedInnerGapDp: Int,
    @JvmField val pinyinSlotHDp: Int,
    @JvmField val reservedZoneGapDp: Int,
    @JvmField val kbdModeRowHDp: Int,
    @JvmField val kbdModeGapDp: Int,
    @JvmField val keyRows: Int,
    @JvmField val keyHeightDp: Int,
    @JvmField val keyMarginHDp: Int,
    @JvmField val keyMarginVDp: Int,
    @JvmField val cmdTopGapDp: Int,
    @JvmField val cmdBtnHDp: Int,
    @JvmField val cmdGapHDp: Int,
) {
    @JvmField
    val reservedSuggestZoneHDp: Int = suggestSlotHDp + reservedInnerGapDp + pinyinSlotHDp

    fun keyboardTopOffsetDp(): Int {
        return leftPadVDp + inputRowHDp + inputGapDp + reservedSuggestZoneHDp + reservedZoneGapDp
    }

    fun totalHeightDp(): Int {
        return keyboardTopOffsetDp() +
            kbdModeRowHDp +
            kbdModeGapDp +
            keyRows * (keyHeightDp + keyMarginVDp * 2) +
            cmdTopGapDp +
            cmdBtnHDp +
            leftPadVDp
    }
}

class KinoTvSearchArtTheme(
    artWidth: Int,
    artHeight: Int,
    density: Float,
    scaledDensity: Float,
    bgPageColor: Int,
) {
    @JvmField val artW: Int = max(1, artWidth)
    @JvmField val artH: Int = max(1, artHeight)
    @JvmField val cornerSizePx: Int
    @JvmField val strokePx: Float
    @JvmField val cornerSrcTl = Rect()
    @JvmField val cornerSrcTr = Rect()
    @JvmField val cornerSrcBl = Rect()
    @JvmField val cornerSrcBr = Rect()
    @JvmField val placeholderPaint = Paint()
    @JvmField val idleRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val focusRimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val badgeBgPaint = Paint()
    @JvmField val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    @JvmField val badgePadH: Float
    @JvmField val badgePadV: Float
    @JvmField val badgeMargin: Float
    @JvmField val badgeBoxH: Float
    @JvmField val badgeBaseline: Float
    @JvmField val artCornerRadiusPx: Float
    @JvmField val normalCornerAtlas: Bitmap

    init {
        val safeDensity = max(0.5f, density)
        val dp10 = (10f * safeDensity).roundToInt()
        val radius = max(4, min(dp10, min(artW, artH) / 3))
        cornerSizePx = radius
        artCornerRadiusPx = radius.toFloat()
        strokePx = max(2f, 1.9f * safeDensity)

        cornerSrcTl.set(0, 0, radius, radius)
        cornerSrcTr.set(radius, 0, radius * 2, radius)
        cornerSrcBl.set(0, radius, radius, radius * 2)
        cornerSrcBr.set(radius, radius, radius * 2, radius * 2)

        placeholderPaint.style = Paint.Style.FILL
        placeholderPaint.color = 0xff252c35.toInt()

        idleRimPaint.style = Paint.Style.STROKE
        idleRimPaint.strokeWidth = max(1f, 0.8f * safeDensity)
        idleRimPaint.color = 0x1cffffff

        focusRimPaint.style = Paint.Style.STROKE
        focusRimPaint.strokeWidth = strokePx
        focusRimPaint.color = 0xfff5f5f7.toInt()

        badgeBgPaint.style = Paint.Style.FILL
        badgeBgPaint.color = 0xd010141c.toInt()

        badgeTextPaint.color = 0xfffbbf24.toInt()
        badgeTextPaint.typeface = Typeface.DEFAULT_BOLD
        badgeTextPaint.textSize = 10.5f * scaledDensity
        val fm = badgeTextPaint.fontMetrics
        badgePadH = 6f * safeDensity
        badgePadV = 2.5f * safeDensity
        badgeMargin = 6f * safeDensity
        badgeBaseline = -fm.ascent
        badgeBoxH = (fm.descent - fm.ascent) + badgePadV * 2f

        normalCornerAtlas = buildCornerAtlas(radius, bgPageColor)
    }

    private fun buildCornerAtlas(r: Int, bgPageColor: Int): Bitmap {
        val full = r * 2
        val bmp = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgPageColor)
        val clearPaint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            }
        c.drawRoundRect(RectF(0f, 0f, full.toFloat(), full.toFloat()), r.toFloat(), r.toFloat(), clearPaint)
        return bmp
    }
}
