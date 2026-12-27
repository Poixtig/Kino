// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import androidx.media3.common.text.Cue
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Bilingual subtitle cue sanitizer and collision coalescer extracted from [SubtitleOverlayView].
 */
internal object KinoSubtitleCueNormalizer {

    private val ASS_DRAWING_BLOCK: Pattern =
        Pattern.compile(
            "\\{\\\\[^}]*\\\\p[1-9]\\d*(?:[^a-zA-Z][^}]*)?\\}.*?(?:\\{\\\\[^}]*\\\\p0(?:[^a-zA-Z0-9][^}]*)?\\}|$)",
            Pattern.DOTALL,
        )
    private val ASS_DRAWING_OPEN_HEAD: Pattern =
        Pattern.compile(
            "\\{\\\\p[1-9]\\d*(?:[^a-zA-Z][^}]*)?\\}.*?(?:\\{\\\\[^}]*\\\\p0(?:[^a-zA-Z0-9][^}]*)?\\}|$)",
            Pattern.DOTALL,
        )
    private val RESIDUAL_ASS_TAG: Pattern = Pattern.compile("\\{\\\\[^}]*\\}")
    private val RESIDUAL_HTML_TAG: Pattern =
        Pattern.compile("</?(?:i|b|u|s|font|c|v|ruby|rt|span)(?:[\\s.>][^>]*)?>", Pattern.CASE_INSENSITIVE)

    private class TextCueSlot(
        val order: Int,
        val text: String,
        val sortLine: Float,
        val hasFracLine: Boolean,
    )

    private val SLOT_COMPARATOR =
        Comparator<TextCueSlot> { a, b ->
            if (a.hasFracLine && b.hasFracLine && abs(a.sortLine - b.sortLine) > 0.005f) {
                a.sortLine.compareTo(b.sortLine)
            } else {
                a.order.compareTo(b.order)
            }
        }

    /**
     * Detects bare ASS vector drawing path payloads (e.g. `m 0 0 l 100 0 100 100 0 100`) that leak
     * when an upstream parser strips `{\p1}`/`{\p0}` override tags without dropping the drawing body.
     */
    @JvmStatic
    fun isBareAssVectorDrawingLine(line: String): Boolean {
        val len = line.length
        if (len < 7) return false
        val first = line[0]
        if ((first != 'm' && first != 'n') || line[1] != ' ') return false
        var numCount = 0
        var opCount = 0
        var i = 0
        while (i < len) {
            while (i < len && line[i] == ' ') i++
            if (i >= len) break
            val start = i
            while (i < len && line[i] != ' ') i++
            val tokLen = i - start
            if (tokLen == 1) {
                val c = line[start]
                if (c == 'm' || c == 'n' || c == 'l' || c == 'b' || c == 's' || c == 'p' || c == 'c') {
                    opCount++
                    continue
                }
            }
            var hasDigit = false
            var j = start
            if (j < i && (line[j] == '-' || line[j] == '+')) j++
            while (j < i) {
                val c = line[j]
                if (c in '0'..'9') {
                    hasDigit = true
                } else if (c != '.') {
                    return false
                }
                j++
            }
            if (!hasDigit) return false
            numCount++
        }
        return opCount >= 1 && numCount >= 4
    }

    @JvmStatic
    fun sanitizeCueText(raw: CharSequence?): String {
        if (raw == null || raw.isEmpty()) return ""
        val rawStr = raw.toString()
        if (rawStr.length >= 128 || rawStr.contains("{\\")) {
            com.poixtig.kino.media.KinoSubtitleNativeBridge.trySanitizeCueText(rawStr)
                ?.let { return it }
        }
        var s = rawStr.replace("\r\n", "\n").replace('\r', '\n')
        s = s.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
        if (s.contains("{\\")) {
            s = ASS_DRAWING_OPEN_HEAD.matcher(s).replaceAll("")
            s = ASS_DRAWING_BLOCK.matcher(s).replaceAll("")
            s = RESIDUAL_ASS_TAG.matcher(s).replaceAll("")
        }
        if (s.contains('<')) {
            s = RESIDUAL_HTML_TAG.matcher(s).replaceAll("")
        }
        val lines = s.split('\n')
        val out = StringBuilder(s.length)
        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || isBareAssVectorDrawingLine(trimmed)) continue
            if (out.isNotEmpty()) out.append('\n')
            out.append(trimmed)
        }
        return out.toString()
    }

    private fun isTopClusterCue(cue: Cue): Boolean {
        if (cue.line == Cue.DIMEN_UNSET) return false
        if (cue.lineType == Cue.LINE_TYPE_FRACTION) {
            return cue.line <= 0.32f
        }
        if (cue.lineType == Cue.LINE_TYPE_NUMBER) {
            return cue.line >= 0f && cue.line <= 2f
        }
        return false
    }

    private fun isBottomClusterCue(cue: Cue): Boolean {
        if (cue.line == Cue.DIMEN_UNSET) return true
        if (cue.lineType == Cue.LINE_TYPE_NUMBER) {
            return cue.line < 0f || cue.line > 2f
        }
        if (cue.lineType == Cue.LINE_TYPE_FRACTION) {
            return cue.line >= 0.45f
        }
        return true
    }

    private fun containsCjk(s: String): Boolean {
        for (i in s.indices) {
            val c = s[i]
            if ((c in '\u4E00'..'\u9FFF') || (c in '\u3400'..'\u4DBF') || (c in '\u3040'..'\u30FF')) {
                return true
            }
        }
        return false
    }

    private fun joinUniqueSlots(slots: List<TextCueSlot>): CharSequence {
        val seenLines = LinkedHashSet<String>()
        val ordered = ArrayList<String>()
        var hasCjkLine = false
        var hasNonCjkLine = false
        for (slot in slots) {
            for (part in slot.text.split('\n')) {
                val trimmed = part.trim()
                if (trimmed.isEmpty() || !seenLines.add(trimmed)) continue
                ordered.add(trimmed)
                if (containsCjk(trimmed)) hasCjkLine = true else hasNonCjkLine = true
            }
        }
        if (ordered.isEmpty()) return ""
        val bilingual = hasCjkLine && hasNonCjkLine
        val ssb = SpannableStringBuilder()
        for (i in ordered.indices) {
            val line = ordered[i]
            if (i > 0) ssb.append('\n')
            val start = ssb.length
            ssb.append(line)
            if (bilingual && !containsCjk(line)) {
                ssb.setSpan(
                    RelativeSizeSpan(0.78f),
                    start,
                    ssb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
        return ssb
    }

    @JvmStatic
    fun normalizeCuesForDisplay(rawCues: List<Cue>?, fractionalTextSize: Float): List<Cue> {
        if (rawCues == null || rawCues.isEmpty()) return emptyList()
        val out = ArrayList<Cue>(rawCues.size)
        val bottomSlots = ArrayList<TextCueSlot>()
        val topSlots = ArrayList<TextCueSlot>()
        val midSlots = ArrayList<TextCueSlot>()

        var idx = 0
        for (cue in rawCues) {
            if (cue == null) continue
            if (cue.bitmap != null) {
                out.add(cue)
                continue
            }
            val text = sanitizeCueText(cue.text)
            if (text.isEmpty()) continue
            val hasFrac = cue.line != Cue.DIMEN_UNSET && cue.lineType == Cue.LINE_TYPE_FRACTION
            val sortLine = if (hasFrac) cue.line else if (isTopClusterCue(cue)) 0.05f else 0.95f
            val slot = TextCueSlot(idx++, text, sortLine, hasFrac)
            when {
                isTopClusterCue(cue) -> topSlots.add(slot)
                isBottomClusterCue(cue) -> bottomSlots.add(slot)
                else -> midSlots.add(slot)
            }
        }

        if (topSlots.isNotEmpty()) {
            topSlots.sortWith(SLOT_COMPARATOR)
            val joined = joinUniqueSlots(topSlots)
            if (joined.isNotEmpty()) {
                out.add(
                    Cue.Builder()
                        .setText(joined)
                        .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setSize(0.92f)
                        .setLine(0.05f, Cue.LINE_TYPE_FRACTION)
                        .setLineAnchor(Cue.ANCHOR_TYPE_START)
                        .build()
                )
            }
        }

        if (midSlots.isNotEmpty()) {
            midSlots.sortWith(SLOT_COMPARATOR)
            val minGap = maxOf(0.08f, maxOf(0.025f, fractionalTextSize) * 1.45f)
            var i = 0
            while (i < midSlots.size) {
                val group = ArrayList<TextCueSlot>()
                val anchor = midSlots[i]
                group.add(anchor)
                var lastLine = anchor.sortLine
                var j = i + 1
                while (j < midSlots.size) {
                    val next = midSlots[j]
                    if (abs(next.sortLine - lastLine) < minGap) {
                        group.add(next)
                        lastLine = next.sortLine
                        j++
                    } else {
                        break
                    }
                }
                val joined = joinUniqueSlots(group)
                if (joined.isNotEmpty()) {
                    val cb =
                        Cue.Builder()
                            .setText(joined)
                            .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                            .setSize(0.92f)
                    if (anchor.hasFracLine) {
                        cb.setLine(anchor.sortLine, Cue.LINE_TYPE_FRACTION)
                            .setLineAnchor(Cue.ANCHOR_TYPE_MIDDLE)
                    }
                    out.add(cb.build())
                }
                i = j
            }
        }

        if (bottomSlots.isNotEmpty()) {
            bottomSlots.sortWith(SLOT_COMPARATOR)
            val joined = joinUniqueSlots(bottomSlots)
            if (joined.isNotEmpty()) {
                out.add(
                    Cue.Builder()
                        .setText(joined)
                        .setTextAlignment(Layout.Alignment.ALIGN_CENTER)
                        .setSize(0.92f)
                        .build()
                )
            }
        }

        return out
    }
}
