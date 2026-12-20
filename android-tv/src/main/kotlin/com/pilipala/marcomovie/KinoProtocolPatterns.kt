// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.regex.Pattern

/**
 * Precompiled protocol/parser regex registry and zero-allocation ASCII token helpers shared by
 * [Cms] and [NetdiskCookieSync]. Eliminates per-call [Pattern.compile], [String.matches],
 * [String.replaceFirst], [String.replaceAll], and [String.split] allocations on hot paths.
 */
object KinoProtocolPatterns {

    @JvmField
    val JSON_HEADERS_SUFFIX: Pattern = Pattern.compile("(?i)@headers?=(\\{[^}]*\\})")

    @JvmField
    val INLINE_HEADER_KEY: Pattern =
        Pattern.compile("(?:@|\\|)(?i:Referer|User-Agent|Cookie|Origin|Authorization)=")

    @JvmField
    val JS_COMMONJS_EXPORT: Pattern =
        Pattern.compile("\\bmodule\\s*\\.\\s*exports\\b|\\bexports\\s*(?:\\.|\\[)")

    @JvmField
    val JS_ESM_SPIDER_EXPORT: Pattern =
        Pattern.compile(
            "\\bexport\\s+(?:(?:async\\s+)?function|const|let|var)\\s+(?:init|home|homeVod|category|search|detail|play)\\b",
        )

    @JvmField
    val JS_ESM_REEXPORT: Pattern = Pattern.compile("\\bexport\\s*(?:\\{|\\*)")

    @JvmField
    val DRPY_JS_EVAL_RETURN: Pattern = Pattern.compile("\\b__jsEvalReturn\\b")

    @JvmField
    val DRPY_MODULE_OR_EXPORT: Pattern =
        Pattern.compile(
            "\\b(?:module\\s*(?:\\.\\s*exports\\b|\\[)|exports\\s*(?:\\.|\\[))|(?:^|[;}\\n])\\s*export\\b",
        )

    @JvmField
    val DRPY_RULE_DECL: Pattern =
        Pattern.compile("(?:^|[;\\n])\\s*(?:var|let|const)\\s+rule\\s*=", Pattern.MULTILINE)

    @JvmField
    val SCRIPT_TITLE_FIELD: Pattern =
        Pattern.compile("(?:title|name)\\s*[:=]\\s*['\"]([^'\"\\r\\n]{1,32})['\"]")

    @JvmField
    val COOKIE_PUS: Pattern = Pattern.compile("(?:^|;\\s*)__pus=[^;\\s]+")

    @JvmField
    val COOKIE_BDUSS: Pattern = Pattern.compile("(?:^|;\\s*)BDUSS=[^;\\s]+")

    @JvmField
    val COOKIE_STOKEN: Pattern = Pattern.compile("(?:^|;\\s*)STOKEN=[^;\\s]+")

    /**
     * Trims surrounding whitespace and strips a single leading UTF-8 BOM (`\uFEFF`) without regex.
     */
    @JvmStatic
    fun stripBom(text: String?): String {
        if (text == null || text.isEmpty()) return ""
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed[0] == '\uFEFF') trimmed.substring(1).trim() else trimmed
    }

    /**
     * Strips query (`?`) and fragment (`#`) suffixes without allocating a `String[]`.
     */
    @JvmStatic
    fun stripQueryOrHash(url: String?): String {
        if (url == null || url.isEmpty()) return ""
        val q = url.indexOf('?')
        val h = url.indexOf('#')
        val cut = when {
            q < 0 -> h
            h < 0 -> q
            else -> if (q < h) q else h
        }
        return if (cut < 0) url else url.substring(0, cut)
    }

    /**
     * Strips all leading `'.'` characters without regex.
     */
    @JvmStatic
    fun stripLeadingDots(value: String?): String {
        if (value == null || value.isEmpty()) return ""
        var i = 0
        val len = value.length
        while (i < len && value[i] == '.') i++
        return if (i == 0) value else value.substring(i)
    }

    /**
     * Validates an HTTP header field name against RFC 7230 `tchar+` (`[!#$%&'*+.^_`|~0-9A-Za-z-]+`).
     */
    @JvmStatic
    fun isHttpTokenName(name: String?): Boolean {
        if (name == null || name.isEmpty()) return false
        for (i in 0 until name.length) {
            val c = name[i]
            val ok = (c in '0'..'9') ||
                (c in 'A'..'Z') ||
                (c in 'a'..'z') ||
                c == '!' || c == '#' || c == '$' || c == '%' || c == '&' ||
                c == '\'' || c == '*' || c == '+' || c == '-' || c == '.' ||
                c == '^' || c == '_' || c == '`' || c == '|' || c == '~'
            if (!ok) return false
        }
        return true
    }

    /**
     * Matches `\d{1,3}(?:\.\d{1,3}){3}` (four dot-separated 1..3-digit ASCII groups) without regex.
     */
    @JvmStatic
    fun isIpv4Literal(host: String?): Boolean {
        if (host == null || host.length < 7 || host.length > 15) return false
        var groups = 0
        var digits = 0
        for (i in 0 until host.length) {
            val c = host[i]
            if (c in '0'..'9') {
                digits++
                if (digits > 3) return false
            } else if (c == '.') {
                if (digits == 0) return false
                groups++
                if (groups > 3) return false
                digits = 0
            } else {
                return false
            }
        }
        return groups == 3 && digits in 1..3
    }

    /**
     * Validates a cookie key against `[A-Za-z0-9_-]+` without regex.
     */
    @JvmStatic
    fun isCookieKeyValid(key: String?): Boolean {
        if (key == null || key.isEmpty()) return false
        for (i in 0 until key.length) {
            val c = key[i]
            val ok = (c in 'A'..'Z') || (c in 'a'..'z') || (c in '0'..'9') || c == '_' || c == '-'
            if (!ok) return false
        }
        return true
    }

    /**
     * Returns true if [value] contains a cookie delimiter (`;`) or CR/LF line break.
     */
    @JvmStatic
    fun containsCookieBreak(value: String?): Boolean {
        if (value == null || value.isEmpty()) return false
        for (i in 0 until value.length) {
            val c = value[i]
            if (c == ';' || c == '\r' || c == '\n') return true
        }
        return false
    }

    /**
     * Returns true if [haystackLower] contains [wordLower] bounded on both sides by non-alphanumeric
     * characters (`(?<![a-z0-9])<word>(?![a-z0-9])`), with zero regex compilation.
     */
    @JvmStatic
    fun containsStandaloneAsciiWord(haystackLower: String?, wordLower: String?): Boolean {
        if (haystackLower == null || wordLower == null || wordLower.isEmpty()) return false
        val hLen = haystackLower.length
        val wLen = wordLower.length
        if (wLen > hLen) return false
        var idx = haystackLower.indexOf(wordLower, 0)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !isAsciiLowerAlnum(haystackLower[idx - 1])
            val end = idx + wLen
            val afterOk = end == hLen || !isAsciiLowerAlnum(haystackLower[end])
            if (beforeOk && afterOk) return true
            idx = haystackLower.indexOf(wordLower, idx + 1)
        }
        return false
    }

    private fun isAsciiLowerAlnum(c: Char): Boolean = (c in 'a'..'z') || (c in '0'..'9')
}
