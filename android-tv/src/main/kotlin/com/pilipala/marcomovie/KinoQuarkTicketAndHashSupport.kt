// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal object KinoQuarkTicketAndHashSupport {
    @JvmStatic
    fun validQuarkServiceTicket(raw: String?): Boolean {
        if (raw == null) return false
        val s = raw.trim()
        if (s.length < 8 || s.length > 512) return false
        if (s.indexOf('=') >= 0 || s.indexOf(';') >= 0) return false
        for (i in s.indices) {
            val c = s[i]
            if (c.code <= 0x20 || c.code > 0x7e) return false
        }
        return true
    }

    @JvmStatic
    fun sha256Hex(value: String?): String {
        if (value == null) return ""
        return try {
            val bytes = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xff))
            }
            sb.toString()
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }
}
