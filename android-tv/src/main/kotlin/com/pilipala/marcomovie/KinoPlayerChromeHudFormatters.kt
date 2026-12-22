// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Canvas
import com.pilipala.marcomovie.hud.StartSpecBanner
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure TV HUD progress-time span formatter, heading-bottom geometry resolver, and spec badge
 * list builder extracted from [PlayerChrome].
 */
object KinoPlayerChromeHudFormatters {

    @JvmStatic
    fun formatTvHudProgress(elapsed: String?, total: String?): CharSequence {
        if (elapsed.isNullOrEmpty()) return ""
        if (total.isNullOrEmpty()) return elapsed
        val raw = "$elapsed/$total"
        val slash = elapsed.length
        val sp = SpannableString(raw)
        sp.setSpan(
            ForegroundColorSpan(0xe2eaf6ff.toInt()),
            0,
            slash,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        sp.setSpan(
            object : ReplacementSpan() {
                override fun getSize(
                    paint: Paint,
                    text: CharSequence?,
                    start: Int,
                    end: Int,
                    fm: Paint.FontMetricsInt?,
                ): Int {
                    return (paint.measureText("/") + paint.measureText("0") * 0.62f).roundToInt()
                }

                override fun draw(
                    canvas: Canvas,
                    text: CharSequence?,
                    start: Int,
                    end: Int,
                    x: Float,
                    top: Int,
                    y: Int,
                    bottom: Int,
                    paint: Paint,
                ) {
                    val prevColor = paint.color
                    paint.color = 0x68d4d4dc
                    val totalW = (paint.measureText("/") + paint.measureText("0") * 0.62f).roundToInt().toFloat()
                    val sw = paint.measureText("/")
                    canvas.drawText("/", x + (totalW - sw) * 0.5f, y.toFloat(), paint)
                    paint.color = prevColor
                }
            },
            slash,
            slash + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        sp.setSpan(
            ForegroundColorSpan(0xa8e4e4ec.toInt()),
            slash + 1,
            raw.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
        return sp
    }

    @JvmStatic
    fun resolveHeadingBottomPx(
        laidOutBottom: Int,
        safeTop: Int,
        topMargin: Int,
        measuredHeight: Int,
        headingVisible: Boolean,
    ): Int {
        if (!headingVisible) return max(0, safeTop)
        if (laidOutBottom > 0) return laidOutBottom
        if (measuredHeight > 0) {
            return max(0, safeTop) + max(0, topMargin) + measuredHeight
        }
        return max(0, safeTop)
    }

    @JvmStatic
    fun buildHudBadgeLabels(
        trackBadges: List<String>?,
        videoW: Int,
        videoH: Int,
        lineName: String?,
        epName: String?,
        live: Boolean,
    ): List<String> {
        if (live && trackBadges.isNullOrEmpty() && videoW <= 0 && videoH <= 0) {
            return listOf("直播频道")
        }
        val fused: List<StartSpecBanner.Badge?> =
            StartSpecBanner.fuseSpecBadges(trackBadges, videoW, videoH, lineName, epName)
        val out = ArrayList<String>(6)
        var hasAudioOrCombo = false
        for (i in 0 until fused.size) {
            val b = fused.get(i)
            if (b == null || b.label.isNullOrEmpty()) continue
            var label = b.label
            if ("combo" == b.group) {
                hasAudioOrCombo = true
            } else if ("audio" == b.group) {
                hasAudioOrCombo = true
                val enriched = KinoPlayerChromeSupport.findChannelEnrichedAudio(trackBadges, label)
                if (enriched.isNotEmpty()) label = enriched
            }
            KinoPlayerChromeSupport.addUniqueBadgeLabel(out, label)
        }
        if (trackBadges != null) {
            if (!hasAudioOrCombo) {
                for (raw in trackBadges) {
                    if (KinoPlayerChromeSupport.isExtraAudioBadge(raw)) {
                        KinoPlayerChromeSupport.addUniqueBadgeLabel(out, raw.trim())
                        hasAudioOrCombo = true
                        break
                    }
                }
            }
            for (raw in trackBadges) {
                if (KinoPlayerChromeSupport.isEngineBadge(raw)) {
                    KinoPlayerChromeSupport.addUniqueBadgeLabel(out, raw.trim())
                    break
                }
            }
        }
        if (out.isEmpty()) {
            out.add(if (live) "直播频道" else "准备播放")
        }
        return if (out.size > 6) ArrayList(out.subList(0, 6)) else out
    }
}
