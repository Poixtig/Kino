// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.ByteArrayOutputStream
import java.io.IOException
import com.poixtig.kino.core.KinoHttpClient
import okhttp3.Call
import okhttp3.Request
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern

/** The media source explicitly names this public, same-origin WebVTT image track. */
internal class TvSeekStoryboard private constructor(@JvmField val index: URI) {
    internal class Cue(
        @JvmField val start: Int,
        @JvmField val end: Int,
        @JvmField val image: URI,
        @JvmField val x: Int,
        @JvmField val y: Int,
        @JvmField val w: Int,
        @JvmField val h: Int,
    )

    internal class HttpFailure(@JvmField val status: Int) : IOException("Preview unavailable")

    private var cues: List<Cue>? = null

    // Single worker only. Cache compressed bytes instead of retaining a full-size sprite bitmap.
    private var sheetUri: URI? = null
    private var lastSheet: ByteArray? = null

    fun ready(): Boolean = cues != null

    fun install(result: List<Cue>?) {
        cues = result
    }

    @Throws(IOException::class)
    fun load(budget: TvPreviewRangeFile.Budget): List<Cue> =
        parse(index, String(download(index, MAX_INDEX, budget), StandardCharsets.UTF_8))

    fun find(timeMs: Int): Int {
        val list = cues ?: return -1
        var lo = 0
        var hi = list.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val cue = list[mid]
            when {
                timeMs < cue.start -> hi = mid - 1
                timeMs >= cue.end -> lo = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    fun cue(index: Int): Cue = cues!![index]

    @Throws(IOException::class)
    fun sheet(cue: Cue, budget: TvPreviewRangeFile.Budget): ByteArray {
        val cached = lastSheet
        if (cue.image != sheetUri || cached == null) {
            val bytes = download(cue.image, MAX_SHEET, budget)
            lastSheet = bytes
            sheetUri = cue.image
            return bytes
        }
        return cached
    }

    companion object {
        private val RX_TIME_SEP: Pattern = Pattern.compile("[:.]")
        private val WEBVTT_HEADER_PAT: Pattern =
            Pattern.compile("(?s)^WEBVTT(?:[ \\t][^\\n]*)?\\n.*")
        private val VTT_BLOCK_SPLIT_PAT: Pattern = Pattern.compile("\\n[ \\t]*\\n+")
        private val TIMING: Pattern =
            Pattern.compile(
                "((?:[0-9]{2,8}:)?[0-5][0-9]:[0-5][0-9]\\.[0-9]{3})\\s+-->\\s+((?:[0-9]{2,8}:)?[0-5][0-9]:[0-5][0-9]\\.[0-9]{3})(?:\\s+.*)?",
            )
        private val CROP: Pattern =
            Pattern.compile("xywh=(?:pixel:)?([0-9]{1,5}),([0-9]{1,5}),([0-9]{1,5}),([0-9]{1,5})")
        private val PREFIX_RANGE: Pattern =
            Pattern.compile("bytes 0-([0-9]{1,18})/([0-9]{1,18})")

        const val MAX_INDEX: Int = 512 * 1024
        const val MAX_SHEET: Int = 1536 * 1024

        @JvmStatic
        fun from(mediaUrl: String?, declared: String?): TvSeekStoryboard? {
            if (mediaUrl == null || declared == null || declared.trim().isEmpty()) return null
            return try {
                val base = URI.create(mediaUrl)
                val url = resolve(base, declared.trim())
                if (url == null || url.fragment != null) null else TvSeekStoryboard(url)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        @JvmStatic
        fun resolve(base: URI, value: String): URI? {
            val url = base.resolve(value)
            val scheme = url.scheme
            if (!(scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)) ||
                !scheme.equals(base.scheme, ignoreCase = true) ||
                url.host == null ||
                base.host == null ||
                !url.host.equals(base.host, ignoreCase = true) ||
                port(url) != port(base) ||
                base.userInfo != null ||
                url.userInfo != null ||
                url.rawQuery != null
            ) {
                return null
            }
            return url
        }

        private fun port(uri: URI): Int =
            if (uri.port >= 0) {
                uri.port
            } else if ("https".equals(uri.scheme, ignoreCase = true)) {
                443
            } else {
                80
            }

        @JvmStatic
        @Throws(IOException::class)
        fun parse(index: URI, doc: String): List<Cue> {
            var text = doc.replace("\r\n", "\n").replace('\r', '\n')
            if (text.startsWith("\uFEFF")) text = text.substring(1)
            if (text.length > MAX_INDEX || !WEBVTT_HEADER_PAT.matcher(text).matches()) {
                throw IOException("Invalid image track")
            }
            val cues = ArrayList<Cue>()
            for (block in VTT_BLOCK_SPLIT_PAT.split(text)) {
                val lines = block.trim().split('\n')
                if (lines.size < 2 || lines[0].startsWith("NOTE") || lines[0].startsWith("WEBVTT")) {
                    continue
                }
                val row = if (lines[0].contains("-->")) 0 else 1
                if (lines.size != row + 2) continue
                val match = TIMING.matcher(lines[row].trim())
                if (!match.matches()) continue
                try {
                    val startGroup = match.group(1) ?: continue
                    val endGroup = match.group(2) ?: continue
                    val start = timeMs(startGroup)
                    val end = timeMs(endGroup)
                    var uri = resolve(index, lines[row + 1].trim())
                    if (uri == null || end <= start) continue
                    var x = 0
                    var y = 0
                    var w = 0
                    var h = 0
                    val fragment = uri.rawFragment
                    if (fragment != null) {
                        val crop = CROP.matcher(fragment)
                        if (!crop.matches()) continue
                        x = (crop.group(1) ?: continue).toInt()
                        y = (crop.group(2) ?: continue).toInt()
                        w = (crop.group(3) ?: continue).toInt()
                        h = (crop.group(4) ?: continue).toInt()
                        if (w == 0 || h == 0 || x + w > 8192 || y + h > 8192) continue
                        val raw = uri.toASCIIString()
                        uri = URI.create(raw.substring(0, raw.indexOf('#')))
                    }
                    val path = (uri.path ?: "").lowercase(Locale.ROOT)
                    if (!(path.endsWith(".jpg") ||
                            path.endsWith(".jpeg") ||
                            path.endsWith(".png") ||
                            path.endsWith(".webp"))
                    ) {
                        continue
                    }
                    if (cues.size >= 8192 || (cues.isNotEmpty() && start < cues[cues.size - 1].end)) {
                        throw IOException("Ambiguous image track")
                    }
                    cues.add(Cue(start, end, uri, x, y, w, h))
                } catch (_: IllegalArgumentException) {
                    // Ignore malformed cue.
                }
            }
            if (cues.isEmpty()) throw IOException("Empty image track")
            return cues
        }

        private fun timeMs(timestamp: String): Int {
            val parts = RX_TIME_SEP.split(timestamp)
            var result = 0L
            for (i in 0 until parts.size - 1) {
                result = result * 60L + parts[i].toLong()
            }
            result = result * 1000L + parts[parts.size - 1].toLong()
            if (result > Int.MAX_VALUE) throw NumberFormatException()
            return result.toInt()
        }

        @JvmStatic
        @JvmOverloads
        @Throws(IOException::class)
        fun download(
            uri: URI?,
            maxBytes: Int,
            budget: TvPreviewRangeFile.Budget,
            prefix: Boolean = false,
        ): ByteArray {
            if (uri == null) throw IOException("Preview unavailable")
            if (!budget.active()) throw IOException("Preview cancelled")
            val deadline = System.nanoTime() + if (budget.seekHls) 3_750_000_000L else 3_000_000_000L
            val timeout = if (budget.seekHls) 2500 else 1800
            val client = KinoHttpClient.withTimeouts(timeout, timeout, 0, false)
            fun openDownloadCall(target: java.net.URL): Call {
                val rb = Request.Builder().url(target.toString()).get()
                for ((name, value) in budget.headers) {
                    if (name.equals("User-Agent", ignoreCase = true) ||
                        name.equals("Referer", ignoreCase = true) ||
                        name.equals("Origin", ignoreCase = true) ||
                        name.equals("Authorization", ignoreCase = true) ||
                        name.equals("Cookie", ignoreCase = true) ||
                        name.equals("Accept", ignoreCase = true)
                    ) {
                        rb.header(name, value)
                    }
                }
                rb.header("Accept-Encoding", "identity")
                rb.header("Cache-Control", "no-cache")
                if (prefix) rb.header("Range", "bytes=0-${maxBytes - 1}")
                if (budget.userAgent != null) {
                    rb.header("User-Agent", budget.userAgent)
                }
                return client.newCall(rb.build())
            }
            var currentUrl = uri.toURL()
            var activeCall: Call? = null
            try {
                var resp: okhttp3.Response? = null
                var hops = 0
                var status = -1
                while (hops < 4) {
                    val call = openDownloadCall(currentUrl)
                    activeCall = call
                    budget.attach(call)
                    val step = call.execute()
                    status = step.code
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        val loc = step.header("Location")
                        step.close()
                        budget.detach(call)
                        activeCall = null
                        if (loc == null) break
                        currentUrl = java.net.URL(currentUrl, loc)
                        hops++
                        continue
                    }
                    resp = step
                    break
                }
                val finalResp = resp ?: throw HttpFailure(status)
                finalResp.use { r ->
                    if (status != 200 && !(prefix && status == 206)) throw HttpFailure(status)
                    val body = r.body ?: throw IOException("Incomplete preview")
                    var length = body.contentLength().let { if (it in 0..Int.MAX_VALUE) it.toInt() else -1 }
                    if (status == 206) {
                        val range = r.header("Content-Range") ?: ""
                        val m = PREFIX_RANGE.matcher(range)
                        if (!m.matches()) throw IOException("Invalid preview range")
                        val last = (m.group(1) ?: throw IOException("Invalid preview range")).toLong()
                        val total = (m.group(2) ?: throw IOException("Invalid preview range")).toLong()
                        if (last >= total || last >= maxBytes || (length >= 0 && length.toLong() != last + 1L)) {
                            throw IOException("Invalid preview range")
                        }
                        length = last.toInt() + 1
                    }
                    val coding = r.header("Content-Encoding")
                    if ((!prefix && length > maxBytes) ||
                        (coding != null && !"identity".equals(coding, ignoreCase = true))
                    ) {
                        throw IOException("Preview too large")
                    }
                    val bytes = ByteArrayOutputStream(minOf(maxBytes, if (length > 0) length else 8192))
                    val buf = ByteArray(8192)
                    body.byteStream().use { input ->
                        while (!prefix || bytes.size() < maxBytes) {
                            val toRead =
                                if (prefix) minOf(buf.size, maxBytes - bytes.size()) else buf.size
                            val n = input.read(buf, 0, toRead)
                            if (n <= 0) break
                            budget.charge(n)
                            if (System.nanoTime() > deadline) throw IOException("Preview deadline")
                            if (n > maxBytes - bytes.size()) throw IOException("Preview limit")
                            bytes.write(buf, 0, n)
                        }
                    }
                    val expected = if (prefix) minOf(maxBytes, length) else length
                    if (length >= 0 && expected != bytes.size()) {
                        throw IOException("Incomplete preview")
                    }
                    return bytes.toByteArray()
                }
            } finally {
                activeCall?.let { budget.detach(it) }
            }
        }
    }
}
