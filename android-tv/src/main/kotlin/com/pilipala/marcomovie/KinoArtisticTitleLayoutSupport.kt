// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.text.TextPaint
import android.text.TextUtils
import java.util.regex.Pattern
import kotlin.math.roundToInt

internal object KinoArtisticTitleLayoutSupport {
    private val RX_FOUR_DIGIT_YEAR: Pattern = Pattern.compile("((?:19|20)\\d{2})")
    private val RX_TECH_TOKEN: Pattern =
        Pattern.compile("(?i)\\b(2160p|1080p|720p|4k|hdr|dv|h264|h265|hevc|mp4|mkv)\\b")
    private val RX_DIGITS_DASH: Pattern = Pattern.compile("^[0-9\\s\\-]+$")
    private val ENGLISH_SUBTITLE_PATTERN: Pattern =
        Pattern.compile("([A-Za-z][A-Za-z0-9'\":&\\-\\s]{2,42})")

    @JvmStatic
    fun resolveLogoHeightCapPx(
        explicitPx: Int,
        explicitCap: Boolean,
        compact: Boolean,
        density: Float,
    ): Int {
        if (compact) {
            val compactLogoH = (54f * density).roundToInt()
            return if (!explicitCap || explicitPx <= 0) compactLogoH else minOf(explicitPx, compactLogoH)
        }
        return if (explicitCap && explicitPx > 0) explicitPx else (88f * density).roundToInt()
    }

    @JvmStatic
    fun resolveTextHeightCapPx(
        explicitPx: Int,
        explicitCap: Boolean,
        compact: Boolean,
        density: Float,
    ): Int {
        if (compact) {
            val compactTextH = (64f * density).roundToInt()
            return if (!explicitCap || explicitPx <= 0) compactTextH else minOf(explicitPx, compactTextH)
        }
        return if (explicitCap && explicitPx > 0) explicitPx else 0
    }

    @JvmStatic
    fun estimateMaxTitleHeightDp(
        maxLogoHeightDp: Int,
        maxTextHeightDp: Int,
        compactMode: Boolean,
    ): Int {
        val logoCap = if (maxLogoHeightDp > 0) maxLogoHeightDp else if (compactMode) 56 else 88
        val textCap = if (maxTextHeightDp > 0) maxTextHeightDp else if (compactMode) 64 else 96
        return maxOf(logoCap, textCap)
    }

    @JvmStatic
    fun extractEnglishSubtitle(item: Cms.Video?): String {
        if (item == null) return ""
        for (alias in item.aliases) {
            val candidate = pickEnglishCandidate(alias)
            if (candidate.isNotEmpty()) return candidate
        }
        val fromTitle = pickEnglishCandidate(item.title)
        return if (fromTitle.isNotEmpty()) fromTitle else ""
    }

    private fun pickEnglishCandidate(raw: String?): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        val cleaned = RX_TECH_TOKEN.matcher(raw).replaceAll("").trim()
        val m = ENGLISH_SUBTITLE_PATTERN.matcher(cleaned)
        while (m.find()) {
            val grp = m.group(1)?.trim() ?: continue
            if (grp.length >= 3 && !RX_DIGITS_DASH.matcher(grp).matches()) {
                return if (grp.length > 26) grp.substring(0, 26).trim() else grp
            }
        }
        return ""
    }

    @JvmStatic
    fun extractFourDigitYear(raw: String?): String {
        if (raw == null) return ""
        val m = RX_FOUR_DIGIT_YEAR.matcher(raw)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    @JvmStatic
    fun wrapCalligraphyLines(
        text: String?,
        paint: TextPaint,
        maxWidthPx: Float,
        maxLines: Int,
    ): Array<String> {
        if (text == null || text.trim().isEmpty()) return emptyArray()
        val s = text.trim()
        if (maxWidthPx <= 0f || paint.measureText(s) <= maxWidthPx) {
            return arrayOf(s)
        }
        val lines = ArrayList<String>(maxLines)
        var start = 0
        val len = s.length
        while (start < len && lines.size < maxLines) {
            if (lines.size == maxLines - 1) {
                val ell =
                    TextUtils.ellipsize(
                        s.substring(start),
                        paint,
                        maxWidthPx,
                        TextUtils.TruncateAt.END,
                    )
                lines.add(ell.toString())
                break
            }
            var count = paint.breakText(s, start, len, true, maxWidthPx, null)
            if (count <= 0) count = 1
            var end = start + count
            if (end < len) {
                val space = s.lastIndexOf(' ', end)
                if (space > start + 2) {
                    end = space
                }
            }
            lines.add(s.substring(start, end).trim())
            start = end
            while (start < len && s[start] == ' ') start++
        }
        return lines.toTypedArray()
    }
}
