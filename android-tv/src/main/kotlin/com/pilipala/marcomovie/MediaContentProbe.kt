// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.min

/** Optional, bounded format hint. The real loader keeps ownership of transport and errors. */
internal object MediaContentProbe {
    private val RX_LEADING_WS: Pattern = Pattern.compile("^\\s+")
    private val RX_HLS_HEADER: Pattern =
        Pattern.compile("(?s)^#EXTM3U[\\t ]*(?:\\r\\n|\\n|\\r).*")
    private val RX_DASH_MPD: Pattern =
        Pattern.compile("(?s)^(?:<\\?xml[^>]*\\?>\\s*)?(?:<!--.*?-->\\s*)*<MPD(?:\\s|>).*")
    private val RX_CONTENT_RANGE_0: Pattern =
        Pattern.compile("(?i)bytes 0-[0-9]+/(?:[0-9]+|\\*)")
    private val RX_REQ_RANGE_0: Pattern = Pattern.compile("(?i)bytes=0-[0-9]*")

    const val HLS = "application/x-mpegURL"
    const val DASH = "application/dash+xml"
    const val BINARY = "application/octet-stream"
    const val MAX_BYTES = 512
    const val BUDGET_MS = 3000

    @JvmStatic
    fun disguisedPath(path: String?): Boolean {
        if (path == null) return false
        val lower = path.trim().lowercase(Locale.ROOT)
        return lower.endsWith(".iso") || lower.endsWith(".mp3")
    }

    @JvmStatic
    fun needsSignature(path: String?, episode: String?, fileName: String?, mime: String?): Boolean =
        disguisedPath(path) ||
            disguisedPath(episode) ||
            disguisedPath(fileName) ||
            (mime != null && mime.lowercase(Locale.ROOT).contains("iso9660"))

    /** Only used for file-backed descriptors. The caller skips non-seekable provider streams. */
    @JvmStatic
    @Throws(IOException::class)
    fun probeFile(stream: InputStream): String? {
        val prefix = ByteArray(MAX_BYTES)
        var count = 0
        while (count < prefix.size) {
            RequestScope.checkCurrent()
            val read = stream.read(prefix, count, prefix.size - count)
            if (read <= 0) break
            count += read
            val mime = classify(prefix, count, null)
            if (mime != null) return mime
        }
        return null
    }

    @JvmStatic
    fun starts(b: ByteArray, n: Int, vararg magic: Int): Boolean {
        if (n < magic.size) return false
        for (i in magic.indices) {
            if ((b[i].toInt() and 255) != magic[i]) return false
        }
        return true
    }

    @JvmStatic
    fun at(b: ByteArray, n: Int, offset: Int, value: String): Boolean {
        if (offset + value.length > n) return false
        for (i in value.indices) {
            if ((b[offset + i].toInt() and 255) != value[i].code) return false
        }
        return true
    }

    @JvmStatic
    fun classify(b: ByteArray, n: Int, @Suppress("UNUSED_PARAMETER") contentType: String?): String? {
        // Strong container signatures precede even an incorrect audio or playlist MIME.
        if (n >= 12 && (at(b, n, 4, "ftyp") || at(b, n, 4, "styp"))) return "video/mp4"
        if (starts(b, n, 0x1a, 0x45, 0xdf, 0xa3)) return "video/x-matroska"
        if (at(b, n, 0, "FLV") && n >= 9 && b[3].toInt() == 1) return "video/x-flv"
        if (at(b, n, 0, "RIFF") && at(b, n, 8, "AVI ")) return "video/x-msvideo"
        if (at(b, n, 0, "RIFF") && at(b, n, 8, "WAVE")) return "audio/wav"
        if (at(b, n, 0, "fLaC")) return "audio/flac"
        if (at(b, n, 0, "OggS")) return BINARY // Ogg may contain audio or video.
        if (at(b, n, 0, "ID3")) return BINARY // ID3 is also legal before other media, not proof of MP3.
        if (n >= 377 &&
            b[0].toInt() == 0x47 &&
            b[188].toInt() == 0x47 &&
            b[376].toInt() == 0x47
        ) {
            return "video/mp2t"
        }
        var text = RX_LEADING_WS.matcher(String(b, 0, n, StandardCharsets.UTF_8)).replaceFirst("")
        if (text.startsWith("\ufeff")) {
            text = RX_LEADING_WS.matcher(text.substring(1)).replaceFirst("")
        }
        // The prefix can end midway through the first line. Wait for its delimiter so
        // '#EXTM3U' followed by 'X' in a later network read cannot be accepted early.
        if (RX_HLS_HEADER.matcher(text).matches()) return HLS
        if (RX_DASH_MPD.matcher(text).matches()) return DASH
        // contentType is deliberately insufficient on its own. Proxies may label a login/error
        // body, a single '#' chunk or real audio as mpegurl. Keep the original loader in charge.
        return null
    }

    /** Positive response span, or -1 for a nonzero, impossible or unrepresentable byte range. */
    @JvmStatic
    fun initialRangeLength(value: String?): Long {
        if (value == null || !RX_CONTENT_RANGE_0.matcher(value).matches()) return -1L
        return try {
            val slash = value.indexOf('/')
            val end = value.substring(8, slash).toLong()
            if (end == Long.MAX_VALUE) return -1L
            val size = value.substring(slash + 1)
            if (size != "*" && end >= size.toLong()) return -1L
            end + 1L
        } catch (_: NumberFormatException) {
            -1L
        }
    }

    @JvmStatic
    fun sameOrigin(a: URL, b: URL): Boolean {
        val portA = if (a.port < 0) a.defaultPort else a.port
        val portB = if (b.port < 0) b.defaultPort else b.port
        return a.protocol.equals(b.protocol, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            portA == portB
    }

    @JvmStatic
    fun probe(
        address: URL,
        headers: Map<String, String>?,
        userAgent: String?,
        scope: RequestScope?,
    ): String? {
        if (!address.protocol.equals("http", ignoreCase = true) &&
            !address.protocol.equals("https", ignoreCase = true)
        ) {
            return null
        }
        var requestedRange: String? = null
        if (headers != null) {
            for ((k, v) in headers) {
                if (k.equals("Range", ignoreCase = true)) requestedRange = v
            }
        }
        // Do not alter a signed range or sniff a non-zero byte offset as a container header.
        if (requestedRange != null && !RX_REQ_RANGE_0.matcher(requestedRange).matches()) {
            return null
        }
        Cms.ensureApi23RootTrust()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BUDGET_MS.toLong())
        var target = address
        for (redirect in 0..3) {
            var c: HttpURLConnection? = null
            try {
                scope?.check()
                var remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).toInt()
                if (remaining <= 0) return null
                c = ProxyAddress.openHttpConnection(target)
                RequestScope.attach(c)
                c.connectTimeout = min(850, remaining)
                c.readTimeout = min(850, remaining)
                c.instanceFollowRedirects = false
                if (userAgent != null) c.setRequestProperty("User-Agent", userAgent)
                if (headers != null) {
                    for ((k, v) in headers) {
                        c.setRequestProperty(k, v)
                    }
                }
                if (requestedRange == null) {
                    c.setRequestProperty("Range", "bytes=0-${MAX_BYTES - 1}")
                }
                val status = c.responseCode
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    val location = c.getHeaderField("Location") ?: return null
                    val next = URL(target, location)
                    // Leave cross-origin/authentication/downgrade handling to the real player.
                    if (!sameOrigin(address, next)) return null
                    target = next
                    continue
                }
                if (status != 200 && status != 206) return null
                val responseSpan = if (status == 206) {
                    initialRangeLength(c.getHeaderField("Content-Range"))
                } else {
                    MAX_BYTES.toLong()
                }
                if (responseSpan <= 0L) return null
                val prefix = ByteArray(min(MAX_BYTES.toLong(), responseSpan).toInt())
                var count = 0
                c.inputStream.use { stream ->
                    while (count < prefix.size) {
                        scope?.check()
                        remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()).toInt()
                        if (remaining <= 0) break
                        c.readTimeout = min(850, remaining)
                        val read = stream.read(prefix, count, prefix.size - count)
                        if (read < 0) break
                        count += read
                        val result = classify(prefix, count, c.contentType)
                        if (result != null) return result
                    }
                }
                return classify(prefix, count, c.contentType)
            } catch (_: Exception) {
                return null // No extra retry, no mutation of the actual playback headers or URL.
            } finally {
                c?.let {
                    RequestScope.detach(it)
                    it.disconnect()
                }
            }
        }
        return null
    }
}
