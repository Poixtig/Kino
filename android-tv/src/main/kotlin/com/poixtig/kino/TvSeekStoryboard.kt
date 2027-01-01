// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import okhttp3.Call
import okhttp3.Request
import okhttp3.Response

/**
 * Same-origin WebVTT thumbnail storyboard index and sprite-sheet downloader for
 * TV seek-bar scrubbing previews. Retains only compressed sprite bytes in memory.
 */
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

    private var parsedCues: List<Cue>? = null
    private var cachedSheetUri: URI? = null
    private var cachedSheetBytes: ByteArray? = null

    fun ready(): Boolean = parsedCues != null

    fun install(result: List<Cue>?) {
        parsedCues = result
    }

    @Throws(IOException::class)
    fun load(budget: TvPreviewRangeFile.Budget): List<Cue> =
        parse(index, String(download(index, MAX_INDEX, budget), StandardCharsets.UTF_8))

    fun find(timeMs: Int): Int {
        val cues = parsedCues ?: return -1
        var low = 0
        var high = cues.size - 1
        while (low <= high) {
            val mid = (low + high) ushr 1
            val entry = cues[mid]
            when {
                timeMs < entry.start -> high = mid - 1
                timeMs >= entry.end -> low = mid + 1
                else -> return mid
            }
        }
        return -1
    }

    fun cue(index: Int): Cue = checkNotNull(parsedCues) { "Storyboard cues not loaded" }[index]

    @Throws(IOException::class)
    fun sheet(cue: Cue, budget: TvPreviewRangeFile.Budget): ByteArray {
        val cached = cachedSheetBytes
        if (cue.image == cachedSheetUri && cached != null) {
            return cached
        }
        val fetched = download(cue.image, MAX_SHEET, budget)
        cachedSheetUri = cue.image
        cachedSheetBytes = fetched
        return fetched
    }

    companion object {
        const val MAX_INDEX: Int = 512 * 1024
        const val MAX_SHEET: Int = 1536 * 1024

        private const val MAX_CUES = 8_192
        private const val MAX_SPRITE_DIM = 8_192
        private const val MAX_REDIRECTS = 4

        private val TIMESTAMP_SPLIT = Pattern.compile("[:.]")
        private val VTT_HEADER = Pattern.compile("(?s)^WEBVTT(?:[ \\t][^\\n]*)?\\n.*")
        private val VTT_BLOCK_DELIM = Pattern.compile("\\n[ \\t]*\\n+")
        private val CUE_TIMING = Pattern.compile(
            "((?:[0-9]{2,8}:)?[0-5][0-9]:[0-5][0-9]\\.[0-9]{3})\\s+-->\\s+((?:[0-9]{2,8}:)?[0-5][0-9]:[0-5][0-9]\\.[0-9]{3})(?:\\s+.*)?",
        )
        private val XYWH_FRAGMENT =
            Pattern.compile("xywh=(?:pixel:)?([0-9]{1,5}),([0-9]{1,5}),([0-9]{1,5}),([0-9]{1,5})")
        private val CONTENT_RANGE_PREFIX =
            Pattern.compile("bytes 0-([0-9]{1,18})/([0-9]{1,18})")

        private val FORWARDED_HEADERS = setOf(
            "user-agent", "referer", "origin", "authorization", "cookie", "accept",
        )

        @JvmStatic
        fun from(mediaUrl: String?, declared: String?): TvSeekStoryboard? {
            if (mediaUrl == null || declared.isNullOrBlank()) return null
            return try {
                val baseUri = URI.create(mediaUrl)
                val targetUri = resolve(baseUri, declared.trim())
                if (targetUri == null || targetUri.fragment != null) null else TvSeekStoryboard(targetUri)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        @JvmStatic
        fun resolve(base: URI, value: String): URI? {
            val resolved = base.resolve(value)
            val scheme = resolved.scheme ?: return null
            val isHttp = "http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)
            if (!isHttp ||
                !scheme.equals(base.scheme, ignoreCase = true) ||
                resolved.host == null ||
                base.host == null ||
                !resolved.host.equals(base.host, ignoreCase = true) ||
                effectivePort(resolved) != effectivePort(base) ||
                base.userInfo != null ||
                resolved.userInfo != null ||
                resolved.rawQuery != null
            ) {
                return null
            }
            return resolved
        }

        @JvmStatic
        @Throws(IOException::class)
        fun parse(index: URI, doc: String): List<Cue> {
            var normalized = doc.replace("\r\n", "\n").replace('\r', '\n')
            if (normalized.startsWith("\uFEFF")) {
                normalized = normalized.substring(1)
            }
            if (normalized.length > MAX_INDEX || !VTT_HEADER.matcher(normalized).matches()) {
                throw IOException("Invalid image track")
            }

            val cues = ArrayList<Cue>()
            for (rawBlock in VTT_BLOCK_DELIM.split(normalized)) {
                val lines = rawBlock.trim().split('\n')
                if (lines.size < 2 || lines[0].startsWith("NOTE") || lines[0].startsWith("WEBVTT")) {
                    continue
                }
                val timingRow = if (lines[0].contains("-->")) 0 else 1
                if (lines.size != timingRow + 2) continue

                val matcher = CUE_TIMING.matcher(lines[timingRow].trim())
                if (!matcher.matches()) continue

                try {
                    val startMs = parseTimestampMs(matcher.group(1) ?: continue)
                    val endMs = parseTimestampMs(matcher.group(2) ?: continue)
                    var imageUri = resolve(index, lines[timingRow + 1].trim()) ?: continue
                    if (endMs <= startMs) continue

                    var cropX = 0
                    var cropY = 0
                    var cropW = 0
                    var cropH = 0
                    val rawFrag = imageUri.rawFragment
                    if (rawFrag != null) {
                        val crop = XYWH_FRAGMENT.matcher(rawFrag)
                        if (!crop.matches()) continue
                        cropX = (crop.group(1) ?: continue).toInt()
                        cropY = (crop.group(2) ?: continue).toInt()
                        cropW = (crop.group(3) ?: continue).toInt()
                        cropH = (crop.group(4) ?: continue).toInt()
                        if (cropW == 0 || cropH == 0 || cropX + cropW > MAX_SPRITE_DIM || cropY + cropH > MAX_SPRITE_DIM) {
                            continue
                        }
                        imageUri = URI.create(imageUri.toASCIIString().substringBefore('#'))
                    }

                    val lowerPath = imageUri.path.orEmpty().lowercase(Locale.ROOT)
                    if (!isSupportedImageExt(lowerPath)) continue

                    if (cues.size >= MAX_CUES || (cues.isNotEmpty() && startMs < cues.last().end)) {
                        throw IOException("Ambiguous image track")
                    }
                    cues.add(Cue(startMs, endMs, imageUri, cropX, cropY, cropW, cropH))
                } catch (_: IllegalArgumentException) {
                    // Skip malformed cue entries.
                }
            }
            if (cues.isEmpty()) throw IOException("Empty image track")
            return cues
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

            val deadlineNs = System.nanoTime() + if (budget.seekHls) 3_750_000_000L else 3_000_000_000L
            val timeoutMs = if (budget.seekHls) 2_500 else 1_800
            val httpClient = KinoHttpClient.withTimeouts(timeoutMs, timeoutMs, 0, false)

            var currentUrl = uri.toURL()
            var inFlightCall: Call? = null
            try {
                var finalResponse: Response? = null
                var statusCode = -1

                for (hop in 0 until MAX_REDIRECTS) {
                    val call = buildRequestCall(httpClient, currentUrl, maxBytes, budget, prefix)
                    inFlightCall = call
                    budget.attach(call)
                    val stepResponse = call.execute()
                    statusCode = stepResponse.code
                    if (statusCode in intArrayOf(301, 302, 303, 307, 308)) {
                        val location = stepResponse.header("Location")
                        stepResponse.close()
                        budget.detach(call)
                        inFlightCall = null
                        if (location == null) break
                        currentUrl = URL(currentUrl, location)
                        continue
                    }
                    finalResponse = stepResponse
                    break
                }

                val response = finalResponse ?: throw HttpFailure(statusCode)
                response.use { res ->
                    if (statusCode != 200 && !(prefix && statusCode == 206)) {
                        throw HttpFailure(statusCode)
                    }
                    val body = res.body ?: throw IOException("Incomplete preview")
                    var expectedLen = body.contentLength().let { if (it in 0..Int.MAX_VALUE) it.toInt() else -1 }

                    if (statusCode == 206) {
                        val rangeHeader = res.header("Content-Range").orEmpty()
                        val m = CONTENT_RANGE_PREFIX.matcher(rangeHeader)
                        if (!m.matches()) throw IOException("Invalid preview range")
                        val lastByte = (m.group(1) ?: throw IOException("Invalid preview range")).toLong()
                        val totalBytes = (m.group(2) ?: throw IOException("Invalid preview range")).toLong()
                        if (lastByte >= totalBytes ||
                            lastByte >= maxBytes ||
                            (expectedLen >= 0 && expectedLen.toLong() != lastByte + 1L)
                        ) {
                            throw IOException("Invalid preview range")
                        }
                        expectedLen = lastByte.toInt() + 1
                    }

                    val contentEncoding = res.header("Content-Encoding")
                    if ((!prefix && expectedLen > maxBytes) ||
                        (contentEncoding != null && !"identity".equals(contentEncoding, ignoreCase = true))
                    ) {
                        throw IOException("Preview too large")
                    }

                    val initialCap = minOf(maxBytes, if (expectedLen > 0) expectedLen else 8_192)
                    val out = ByteArrayOutputStream(initialCap)
                    val buf = ByteArray(8_192)
                    body.byteStream().use { stream ->
                        while (!prefix || out.size() < maxBytes) {
                            val want = if (prefix) minOf(buf.size, maxBytes - out.size()) else buf.size
                            val read = stream.read(buf, 0, want)
                            if (read <= 0) break
                            budget.charge(read)
                            if (System.nanoTime() > deadlineNs) throw IOException("Preview deadline")
                            if (read > maxBytes - out.size()) throw IOException("Preview limit")
                            out.write(buf, 0, read)
                        }
                    }

                    val requiredSize = if (prefix) minOf(maxBytes, expectedLen) else expectedLen
                    if (expectedLen >= 0 && requiredSize != out.size()) {
                        throw IOException("Incomplete preview")
                    }
                    return out.toByteArray()
                }
            } finally {
                inFlightCall?.let { budget.detach(it) }
            }
        }

        private fun buildRequestCall(
            client: okhttp3.OkHttpClient,
            targetUrl: URL,
            maxBytes: Int,
            budget: TvPreviewRangeFile.Budget,
            prefix: Boolean,
        ): Call {
            val req = Request.Builder().url(targetUrl.toString()).get()
            for ((name, value) in budget.headers) {
                if (FORWARDED_HEADERS.contains(name.lowercase(Locale.ROOT))) {
                    req.header(name, value)
                }
            }
            req.header("Accept-Encoding", "identity")
            req.header("Cache-Control", "no-cache")
            if (prefix) req.header("Range", "bytes=0-${maxBytes - 1}")
            budget.userAgent?.let { req.header("User-Agent", it) }
            return client.newCall(req.build())
        }

        private fun effectivePort(uri: URI): Int = when {
            uri.port >= 0 -> uri.port
            "https".equals(uri.scheme, ignoreCase = true) -> 443
            else -> 80
        }

        private fun isSupportedImageExt(lowerPath: String): Boolean =
            lowerPath.endsWith(".jpg") ||
                lowerPath.endsWith(".jpeg") ||
                lowerPath.endsWith(".png") ||
                lowerPath.endsWith(".webp")

        private fun parseTimestampMs(ts: String): Int {
            val segments = TIMESTAMP_SPLIT.split(ts)
            var total = 0L
            for (i in 0 until segments.size - 1) {
                total = total * 60L + segments[i].toLong()
            }
            total = total * 1000L + segments.last().toLong()
            if (total > Int.MAX_VALUE) throw NumberFormatException()
            return total.toInt()
        }
    }
}
