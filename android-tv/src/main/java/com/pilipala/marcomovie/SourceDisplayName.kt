// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context

/**
 * Display-layer sanitizer for source/site/subscription/group names.
 *
 * Strips decorative emojis, dingbats, variation selectors, box-drawing vertical/dashed lines,
 * and orphaned decorative brackets while preserving the real source name and technical/type
 * qualifiers (e.g. 4K, HDR, 网盘, 夸克, 直连, 原盘) without mutating stored subscription JSON or
 * site keys.
 */
internal object SourceDisplayName {
    @Volatile
    private var cachedEnabled: Boolean = true

    @JvmStatic
    fun isEnabled(context: Context?): Boolean {
        if (context == null) return cachedEnabled
        return try {
            val prefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE)
            val enabled = prefs == null || prefs.getBoolean(Prefs.CLEAN_SOURCE_NAMES, true)
            cachedEnabled = enabled
            enabled
        } catch (_: Exception) {
            cachedEnabled
        }
    }

    @JvmStatic
    fun refreshFromPrefs(context: Context?) {
        isEnabled(context)
    }

    @JvmStatic
    fun format(raw: String?): String {
        if (raw == null) return ""
        return if (!cachedEnabled) raw.trim() else clean(raw)
    }

    @JvmStatic
    fun format(context: Context?, raw: String?): String {
        if (raw == null) return ""
        return if (!isEnabled(context)) raw.trim() else clean(raw)
    }

    @JvmStatic
    fun clean(raw: String?): String {
        if (raw == null) return ""
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""

        val sb = StringBuilder(trimmed.length)
        val len = trimmed.length
        var i = 0
        while (i < len) {
            val cp = trimmed.codePointAt(i)
            i += Character.charCount(cp)
            if (isDecorativeCodePoint(cp)) {
                if (sb.isNotEmpty() && sb[sb.length - 1] != ' ') {
                    sb.append(' ')
                }
                continue
            }
            sb.appendCodePoint(cp)
        }

        var out = collapseSpaces(sb.toString())
        // Clean empty decorative brackets left behind after stripping emojis
        out = out.replace("【】", "")
            .replace("「」", "")
            .replace("『』", "")
            .replace("()", "")
            .replace("（）", "")
            .replace("[]", "")
            .replace("<>", "")
        out = collapseSpaces(out)
        out = trimLeadingTrailingPunct(out)
        return out.ifEmpty { trimmed }
    }

    private fun isDecorativeCodePoint(cp: Int): Boolean {
        // Zero-width joiners, variation selectors, keycap combining mark, skin tone modifiers
        if (cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3) return true
        if (cp in 0x1F3FB..0x1F3FF) return true
        // Supplementary Plane emojis, symbols, pictographs, transport, flags, tags
        if (cp in 0x1F000..0x1FAFF) return true
        // Miscellaneous Symbols & Dingbats (stars, hearts, checkmarks, lightning, etc.)
        if (cp in 0x2600..0x27BF) return true
        // Misc Technical symbols used as emojis (watch, hourglass, play icons, etc.)
        if (cp in 0x2300..0x23FF) return true
        // Box Drawing vertical/dashed/horizontal lines (e.g. ┃ │ ┆ ┇ ┊ ┋ ─ ┄ ┅)
        if (cp in 0x2500..0x257F) return true
        // Block elements & geometric decorative shapes/arrows
        if (cp in 0x2580..0x25FF) return true
        if (cp in 0x2B00..0x2BFF) return true
        // ASCII / full-width vertical bar & broken bar separators
        if (cp == '|'.code || cp == 0xFF5C || cp == 0x00A6 || cp == 0x2016) return true
        // Enclosed alphanumerics / CJK pictograph boxes
        if (cp in 0x1F100..0x1F2FF) return true
        return cp == 0x00A9 || cp == 0x00AE || cp == 0x2122 || cp == 0x3030 ||
            cp == 0x303D || cp == 0x3297 || cp == 0x3299
    }

    private fun collapseSpaces(s: String): String {
        val sb = StringBuilder(s.length)
        var lastSpace = false
        for (c in s) {
            if (Character.isWhitespace(c) || c == '\u3000') {
                if (!lastSpace && sb.isNotEmpty()) {
                    sb.append(' ')
                    lastSpace = true
                }
            } else {
                sb.append(c)
                lastSpace = false
            }
        }
        var end = sb.length
        while (end > 0 && sb[end - 1] == ' ') end--
        return sb.substring(0, end)
    }

    private fun trimLeadingTrailingPunct(s: String): String {
        var start = 0
        var end = s.length
        while (start < end && isOrphanSeparator(s[start])) start++
        while (end > start && isOrphanSeparator(s[end - 1])) end--
        return s.substring(start, end).trim()
    }

    private fun isOrphanSeparator(c: Char): Boolean =
        c == '|' || c == '｜' || c == '/' || c == '-' || c == '—' ||
            c == '·' || c == '•' || c == ':' || c == '：' || c == ',' || c == '，'
}
