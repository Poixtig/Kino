// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import java.net.URL
import java.util.Locale

/** Credentials belong to one scheme/host/port, including redirects and HLS children. */
object MediaRequestHeaders {
    @JvmStatic
    fun forTarget(
        headers: Map<String, String>?,
        origin: String?,
        target: String?,
    ): MutableMap<String, String> {
        var same = false
        try {
            val a = URL(origin)
            val b = URL(target)
            same = a.protocol.equals(b.protocol, ignoreCase = true) &&
                a.host.equals(b.host, ignoreCase = true) &&
                port(a) == port(b)
        } catch (_: Exception) {
        }
        val result = LinkedHashMap<String, String>()
        if (headers != null) {
            for ((rawKey, value) in headers) {
                val key = rawKey.lowercase(Locale.US)
                val sensitive = key == "authorization" ||
                    key == "proxy-authorization" ||
                    key == "cookie" ||
                    key == "cookie2" ||
                    key == "x-api-key" ||
                    key == "x-emby-token" ||
                    key == "x-plex-token"
                if (same || !sensitive) {
                    result[rawKey] = value
                }
            }
        }
        return result
    }

    private fun port(value: URL): Int = if (value.port >= 0) value.port else value.defaultPort
}
