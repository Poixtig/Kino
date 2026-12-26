// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import java.net.URL
import java.util.Locale

/**
 * Origin-scoped HTTP header filter that strips credential headers on cross-origin redirects or
 * child media segment fetches.
 */
object MediaRequestHeaders {

    private val CREDENTIAL_HEADER_NAMES: Set<String> = hashSetOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "cookie2",
        "x-api-key",
        "x-emby-token",
        "x-plex-token",
    )

    @JvmStatic
    fun forTarget(
        headers: Map<String, String>?,
        origin: String?,
        target: String?,
    ): MutableMap<String, String> {
        val out = LinkedHashMap<String, String>()
        if (headers.isNullOrEmpty()) return out
        val sameOrigin = isSameOrigin(origin, target)
        for ((name, value) in headers) {
            val normalized = name.lowercase(Locale.US)
            if (sameOrigin || normalized !in CREDENTIAL_HEADER_NAMES) {
                out[name] = value
            }
        }
        return out
    }

    private fun isSameOrigin(origin: String?, target: String?): Boolean {
        if (origin.isNullOrBlank() || target.isNullOrBlank()) return false
        return try {
            val left = URL(origin)
            val right = URL(target)
            left.protocol.equals(right.protocol, ignoreCase = true) &&
                left.host.equals(right.host, ignoreCase = true) &&
                effectivePort(left) == effectivePort(right)
        } catch (_: Exception) {
            false
        }
    }

    private fun effectivePort(url: URL): Int =
        if (url.port >= 0) url.port else url.defaultPort
}
