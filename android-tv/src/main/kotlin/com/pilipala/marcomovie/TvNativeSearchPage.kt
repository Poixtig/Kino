// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

/** A single full listing through an anonymous pipe; the Binder message contains no results. */
internal object TvNativeSearchPage {
    private val RX_MD5_DELIM: Pattern = Pattern.compile("(?i);md5;")

    @JvmStatic
    fun affected(type: Int, api: String?): Boolean = type == 3 && "csp_Bili" == api

    // The Android 9 crash stacks identified several entries from the same downloaded JAR.
    // A site label, warehouse display name or another csp_ class name is not a package identity.
    internal class Family(cfg: Cms.Config) {
        fun interface Cache {
            fun contentId(declaration: String): String?
        }

        private val anchors = HashSet<String>()
        private val normalized = HashSet<String>()
        private val digests = HashSet<String>()
        private val recentSelections = HashMap<String, String?>()
        private var retryAfter: Long = 0L

        init {
            for (s in cfg.sites) {
                if (!affected(s.type, s.api)) continue
                val primary = s.primaryJar(cfg)
                if (primary.isNotEmpty() && anchors.add(primary)) {
                    normalized.add(normalize(primary))
                }
            }
        }

        @Synchronized
        fun contains(declaration: String?, cache: Cache, now: Long): Boolean {
            if (declaration.isNullOrEmpty() || anchors.isEmpty()) return false
            if (anchors.contains(declaration) || normalized.contains(normalize(declaration))) {
                return true
            }
            if (now >= retryAfter) {
                retryAfter = now + 5000L
                recentSelections.clear()
                digests.clear()
                for (anchor in anchors) {
                    val id = cache.contentId(anchor)
                    if (id != null) digests.add(id)
                }
            }
            if (digests.isEmpty()) return false
            if (!recentSelections.containsKey(declaration)) {
                recentSelections[declaration] = cache.contentId(declaration)
            }
            return digests.contains(recentSelections[declaration])
        }

        private fun normalize(declaration: String): String {
            val parts = RX_MD5_DELIM.split(declaration.trim(), 2)
            var address = parts[0]
            try {
                val uri = URI.create(address).normalize()
                // Scheme and authority host are case-insensitive. Preserve path, credentials and query.
                val host = uri.host
                val scheme = uri.scheme
                address =
                    if (host != null && scheme != null) {
                        val key = StringBuilder(scheme.lowercase(Locale.ROOT)).append("://")
                        if (uri.rawUserInfo != null) key.append(uri.rawUserInfo).append('@')
                        key.append(host.lowercase(Locale.ROOT))
                        val port = uri.port
                        if (port >= 0 &&
                            !(port == 80 && "http".equals(scheme, ignoreCase = true)) &&
                            !(port == 443 && "https".equals(scheme, ignoreCase = true))
                        ) {
                            key.append(':').append(port)
                        }
                        key.append(uri.rawPath)
                        if (uri.rawQuery != null) key.append('?').append(uri.rawQuery)
                        key.toString()
                    } else {
                        uri.toString()
                    }
            } catch (_: IllegalArgumentException) {
            }
            return if (parts.size == 1) {
                address
            } else {
                "$address;md5;${parts[1].lowercase(Locale.ROOT)}"
            }
        }
    }

    @JvmStatic
    fun canRun(deadline: Long, now: Long): Boolean =
        !Thread.currentThread().isInterrupted && now < deadline

    @JvmStatic
    @Throws(IOException::class)
    fun write(raw: String?, out: OutputStream) {
        if (raw.isNullOrEmpty() || raw.length > Cms.MAX_JSON) {
            throw IOException("来源返回的搜索页为空或超过大小限制")
        }
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size > Cms.MAX_JSON) throw IOException("搜索页超过大小限制")
        val data = DataOutputStream(out)
        data.writeInt(bytes.size)
        data.write(bytes)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun read(`in`: InputStream): String {
        val data = DataInputStream(`in`)
        val length = data.readInt()
        if (length <= 0 || length > Cms.MAX_JSON) throw IOException("来源未返回有效的搜索页")
        val bytes = ByteArray(length)
        data.readFully(bytes)
        return String(bytes, StandardCharsets.UTF_8)
    }
}
