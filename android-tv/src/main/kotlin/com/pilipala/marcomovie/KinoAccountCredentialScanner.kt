// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.min

/**
 * Small text file reader and netdisk credential value validation/scanner extracted from
 * [AccountPanel].
 */
internal object KinoAccountCredentialScanner {

    @JvmStatic
    fun readSmallTextFile(file: File, maxBytes: Int): String {
        return try {
            FileInputStream(file).use { input ->
                val cap = min(file.length(), maxBytes.toLong()).toInt()
                if (cap <= 0) return ""
                val buf = ByteArray(cap)
                val read = input.read(buf)
                if (read <= 0) "" else String(buf, 0, read, StandardCharsets.UTF_8)
            }
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    fun isPlausibleCredentialString(raw: String?): Boolean {
        if (raw == null) return false
        val value = raw.trim()
        if (value.length < 8) return false
        val lower = value.lowercase(Locale.ROOT)
        if (lower == "null" ||
            lower == "undefined" ||
            value == "{}" ||
            value == "[]" ||
            lower == "none" ||
            lower == "<none>"
        ) {
            return false
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) return false
        if (lower.contains("<html") ||
            lower.contains("<!doctype") ||
            lower.contains("404 not found") ||
            lower.contains("502 bad gateway") ||
            lower.contains("nginx/") ||
            lower.startsWith("basic <html")
        ) {
            return false
        }
        if (value.startsWith("./") || value.startsWith("/")) return false
        if (value.contains("未登录") || value.contains("未绑定") || value.contains("请扫码")) {
            return false
        }
        return true
    }

    @JvmStatic
    fun textHasDriveCredentialValue(raw: String?, keywords: Array<String>?): Boolean {
        if (raw.isNullOrEmpty() || keywords == null) return false
        val lower = raw.lowercase(Locale.ROOT)
        for (kw in keywords) {
            if (kw.isNullOrEmpty()) continue
            val kwLower = kw.lowercase(Locale.ROOT)
            var idx = lower.indexOf(kwLower)
            while (idx >= 0) {
                val prev = if (idx > 0) raw[idx - 1] else '{'
                val boundaryOk =
                    idx == 0 ||
                        kwLower[0] == '"' ||
                        prev == '"' ||
                        prev == '\'' ||
                        prev == '_' ||
                        prev == ',' ||
                        prev == '{' ||
                        Character.isWhitespace(prev)
                val colon = if (boundaryOk) raw.indexOf(':', idx) else -1
                if (boundaryOk && colon > idx && colon - idx < 36) {
                    var cleanKeySpan = true
                    var closingQuotes = 0
                    for (p in (idx + kwLower.length) until colon) {
                        val c = raw[p]
                        if (c == '"') {
                            closingQuotes++
                            if (closingQuotes > 1) {
                                cleanKeySpan = false
                                break
                            }
                        } else if (c == ',' ||
                            c == '{' ||
                            c == '}' ||
                            c == '[' ||
                            c == ']' ||
                            c == ';' ||
                            c == '=' ||
                            c == ':'
                        ) {
                            cleanKeySpan = false
                            break
                        }
                    }
                    if (cleanKeySpan) {
                        val q1 = raw.indexOf('"', colon + 1)
                        val nextComma = raw.indexOf(',', colon + 1)
                        val nextBrace = raw.indexOf('}', colon + 1)
                        if (q1 > colon &&
                            (nextComma < 0 || q1 < nextComma) &&
                            (nextBrace < 0 || q1 < nextBrace)
                        ) {
                            val q2 = raw.indexOf('"', q1 + 1)
                            if (q2 > q1) {
                                val value = raw.substring(q1 + 1, q2).trim()
                                if (isPlausibleCredentialString(value)) {
                                    return true
                                }
                            }
                        }
                    }
                }
                idx = lower.indexOf(kwLower, idx + kwLower.length)
            }
        }
        return false
    }
}
