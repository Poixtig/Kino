// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.IDN
import java.net.InetAddress
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Arrays
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CompletionService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/**
 * DNS-over-HTTPS (DoH) resolver with multi-endpoint racing, bounded TTL caching,
 * RFC 8484 wire-format encoding/decoding, and JSON fallback parsing.
 */
internal object KinoDohDnsResolver {

    private val DEFAULT_DOH_ENDPOINTS = arrayOf(
        "https://1.12.12.12/resolve",
        "https://223.5.5.5/resolve",
        "https://223.5.5.5/dns-query"
    )

    @Volatile
    private var dohEndpoints: Array<String> = DEFAULT_DOH_ENDPOINTS

    private const val MAX_DOH_CACHE_ENTRIES = 256
    private const val MIN_DOH_TTL_MS = 60_000L
    private const val MAX_DOH_TTL_MS = 600_000L
    private const val BASE64_URL_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val IPV4_REGEX = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")
    private val IPV6_CHARS_REGEX = Regex("^[0-9a-fA-F:.]+$")

    private val DOH_CACHE = ConcurrentHashMap<String, DohCacheEntry>()

    private val DOH_EXECUTOR: ExecutorService = Executors.newFixedThreadPool(4) { r ->
        Thread(r, "cms-doh").apply { isDaemon = true }
    }

    private class DohCacheEntry(
        val addresses: List<InetAddress>,
        val expireAtMs: Long
    )

    private class IndexedDohQueryResult(
        val endpointIndex: Int,
        val result: DohQueryResult?
    )

    private class DohQueryResult(
        val addresses: List<InetAddress>,
        val ttlSeconds: Long
    )

    @JvmStatic
    fun setDohEndpointsForTest(vararg endpoints: String?) {
        val cleaned = endpoints.filterNotNull().filter { it.isNotBlank() }.toTypedArray()
        dohEndpoints = if (cleaned.isEmpty()) DEFAULT_DOH_ENDPOINTS else cleaned
        DOH_CACHE.clear()
    }

    @JvmStatic
    fun clearDohCacheForTest() {
        DOH_CACHE.clear()
    }

    @JvmStatic
    fun resolveViaDoh(hostname: String?): List<InetAddress> {
        if (hostname == null) return Collections.emptyList()
        val trimmed = hostname.trim()
        if (trimmed.isEmpty() || shouldBypassDoh(trimmed)) return Collections.emptyList()
        val asciiHost = try {
            IDN.toASCII(trimmed).lowercase(Locale.ROOT)
        } catch (_: IllegalArgumentException) {
            return Collections.emptyList()
        }
        val now = System.currentTimeMillis()
        val cached = DOH_CACHE[asciiHost]
        if (cached != null && cached.expireAtMs > now) {
            return cached.addresses
        }
        val endpoints = dohEndpoints
        if (endpoints.isEmpty()) return Collections.emptyList()
        val race: CompletionService<IndexedDohQueryResult> =
            ExecutorCompletionService(DOH_EXECUTOR)
        val futures = ArrayList<Future<IndexedDohQueryResult>>(endpoints.size)
        for (idx in endpoints.indices) {
            val endpoint = endpoints[idx]
            try {
                futures.add(
                    race.submit {
                        IndexedDohQueryResult(idx, queryDohEndpoint(endpoint, asciiHost))
                    }
                )
            } catch (_: RejectedExecutionException) {
                // Pool saturated/shutting down; continue with already-submitted endpoints.
            }
        }
        if (futures.isEmpty()) return Collections.emptyList()
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(4000)
        val collected = arrayOfNulls<IndexedDohQueryResult>(endpoints.size)
        var hasAnyAnswer = false
        var mergeDeadlineNs = 0L
        try {
            for (i in 0 until futures.size) {
                val nowNs = System.nanoTime()
                val waitNs = if (hasAnyAnswer) {
                    minOf(deadlineNs - nowNs, mergeDeadlineNs - nowNs)
                } else {
                    deadlineNs - nowNs
                }
                if (waitNs <= 0L) break
                val done = race.poll(waitNs, TimeUnit.NANOSECONDS) ?: break
                try {
                    val res = done.get()
                    if (res != null && res.result != null && res.result.addresses.isNotEmpty()) {
                        collected[res.endpointIndex] = res
                        if (!hasAnyAnswer) {
                            hasAnyAnswer = true
                            // Wait briefly for remaining resolvers so multi-endpoint answers merge
                            // cleanly and a single poisoned resolver cannot shadow clean IPs.
                            mergeDeadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(380)
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            for (f in futures) f.cancel(true)
        }
        if (hasAnyAnswer) {
            val merged = LinkedHashSet<InetAddress>()
            var minTtlSec = Long.MAX_VALUE
            for (item in collected) {
                val r = item?.result ?: continue
                merged.addAll(r.addresses)
                if (r.ttlSeconds > 0L && r.ttlSeconds < minTtlSec) {
                    minTtlSec = r.ttlSeconds
                }
            }
            if (merged.isNotEmpty()) {
                val ttlSec = if (minTtlSec == Long.MAX_VALUE) 120L else minTtlSec
                val ttlMs = maxOf(MIN_DOH_TTL_MS, minOf(MAX_DOH_TTL_MS, ttlSec * 1000L))
                if (DOH_CACHE.size >= MAX_DOH_CACHE_ENTRIES) {
                    evictDohCache(System.currentTimeMillis())
                }
                val immutable = Collections.unmodifiableList(ArrayList(merged))
                DOH_CACHE[asciiHost] = DohCacheEntry(immutable, System.currentTimeMillis() + ttlMs)
                return immutable
            }
        }
        return Collections.emptyList()
    }

    private fun evictDohCache(now: Long) {
        val it = DOH_CACHE.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.expireAtMs <= now) {
                it.remove()
            }
        }
        if (DOH_CACHE.size >= MAX_DOH_CACHE_ENTRIES) {
            val keys = DOH_CACHE.keys.iterator()
            while (DOH_CACHE.size >= MAX_DOH_CACHE_ENTRIES && keys.hasNext()) {
                DOH_CACHE.remove(keys.next())
            }
        }
    }

    private fun shouldBypassDoh(host: String): Boolean {
        val lower = host.lowercase(Locale.ROOT)
        if ("localhost" == lower ||
            lower.endsWith(".localhost") ||
            lower.endsWith(".local") ||
            lower.contains(":")
        ) {
            return true
        }
        if (dohEndpoints === DEFAULT_DOH_ENDPOINTS &&
            (lower.endsWith(".test") ||
                lower.endsWith(".example") ||
                lower.endsWith(".invalid"))
        ) {
            return true
        }
        return IPV4_REGEX.matches(lower)
    }

    private fun isLoopbackEndpoint(endpoint: String): Boolean {
        return try {
            val h = URL(endpoint).host?.lowercase(Locale.ROOT) ?: return false
            h == "127.0.0.1" ||
                h.startsWith("127.") ||
                h == "localhost" ||
                h == "[::1]" ||
                h == "::1"
        } catch (_: Exception) {
            false
        }
    }

    private fun isPoisonedAddress(addr: InetAddress?, allowLoopback: Boolean): Boolean {
        if (addr == null || addr.isAnyLocalAddress || addr.isMulticastAddress) return true
        if (addr.isLoopbackAddress && !allowLoopback) return true
        val raw = addr.address
        return raw.size == 4 &&
            (raw[0].toInt() and 0xff) == 255 &&
            (raw[1].toInt() and 0xff) == 255 &&
            (raw[2].toInt() and 0xff) == 255 &&
            (raw[3].toInt() and 0xff) == 255
    }

    @Throws(Exception::class)
    private fun queryDohEndpoint(endpoint: String, asciiHost: String): DohQueryResult? {
        val jsonResolve = endpoint.endsWith("/resolve") || endpoint.contains("/resolve?")
        val urlStr = if (jsonResolve) {
            endpoint +
                (if (endpoint.contains("?")) "&" else "?") +
                "name=" +
                URLEncoder.encode(asciiHost, "UTF-8") +
                "&type=A"
        } else {
            val wireQuery = buildDnsWireQuery(asciiHost, 1)
            val encoded = encodeBase64UrlNoPad(wireQuery)
            endpoint + (if (endpoint.contains("?")) "&dns=" else "?dns=") + encoded
        }
        val allowLoopback = isLoopbackEndpoint(endpoint)
        val conn: HttpURLConnection = Cms.openHttpConnection(URL(urlStr), allowLoopback)
        conn.connectTimeout = 3500
        conn.readTimeout = 3500
        conn.instanceFollowRedirects = true
        conn.setRequestProperty(
            "Accept",
            if (jsonResolve) {
                "application/dns-json, application/json"
            } else {
                "application/dns-message, application/dns-json;q=0.8"
            }
        )
        conn.setRequestProperty("User-Agent", Cms.USER_AGENT)
        return try {
            if (conn.responseCode != 200) return null
            val payload: ByteArray
            conn.inputStream.use { input ->
                ByteArrayOutputStream().use { bos ->
                    val buf = ByteArray(2048)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        if (bos.size() + n > 65536) return null
                        bos.write(buf, 0, n)
                    }
                    payload = bos.toByteArray()
                }
            }
            if (payload.isEmpty()) return null
            val contentType = conn.contentType
            if ((contentType != null && contentType.lowercase(Locale.ROOT).contains("json")) ||
                payload[0] == '{'.code.toByte()
            ) {
                parseDohJsonResponse(String(payload, Charsets.UTF_8), asciiHost, allowLoopback)
            } else {
                parseDnsWireResponse(payload, asciiHost, allowLoopback)
            }
        } finally {
            conn.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun buildDnsWireQuery(asciiHost: String, qtype: Int): ByteArray {
        val out = ByteArrayOutputStream(64)
        // Header: ID=0 (RFC 8484 §4.1), Flags=0x0100 (RD=1), QDCOUNT=1, AN/NS/AR=0
        out.write(0)
        out.write(0)
        out.write(0x01)
        out.write(0x00)
        out.write(0)
        out.write(1)
        repeat(6) { out.write(0) }
        var wireLen = 1
        for (label in asciiHost.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(Charsets.US_ASCII)
            if (bytes.size > 63) throw IOException("DNS label too long")
            wireLen += 1 + bytes.size
            if (wireLen > 255) throw IOException("DNS name too long")
            out.write(bytes.size)
            out.write(bytes)
        }
        out.write(0)
        out.write((qtype shr 8) and 0xff)
        out.write(qtype and 0xff)
        out.write(0)
        out.write(1) // QCLASS IN
        return out.toByteArray()
    }

    private fun encodeBase64UrlNoPad(input: ByteArray): String {
        val sb = StringBuilder((input.size * 4 + 2) / 3)
        var i = 0
        while (i < input.size) {
            val a = input[i].toInt() and 0xff
            val b = if (i + 1 < input.size) input[i + 1].toInt() and 0xff else 0
            val c = if (i + 2 < input.size) input[i + 2].toInt() and 0xff else 0
            sb.append(BASE64_URL_ALPHABET[a shr 2])
            sb.append(BASE64_URL_ALPHABET[((a and 0x03) shl 4) or (b shr 4)])
            if (i + 1 < input.size) sb.append(BASE64_URL_ALPHABET[((b and 0x0f) shl 2) or (c shr 6)])
            if (i + 2 < input.size) sb.append(BASE64_URL_ALPHABET[c and 0x3f])
            i += 3
        }
        return sb.toString()
    }

    private fun skipDnsName(msg: ByteArray, offset: Int): Int {
        var pos = offset
        var jumps = 0
        while (pos < msg.size) {
            val len = msg[pos].toInt() and 0xff
            if (len == 0) return pos + 1
            if ((len and 0xc0) == 0xc0) {
                return if (pos + 2 <= msg.size) pos + 2 else -1
            }
            if ((len and 0xc0) != 0) return -1
            pos += 1 + len
            if (++jumps > 128) return -1
        }
        return -1
    }

    private fun parseDnsWireResponse(
        msg: ByteArray?,
        asciiHost: String,
        allowLoopback: Boolean
    ): DohQueryResult? {
        if (msg == null || msg.size < 12) return null
        val flags = ((msg[2].toInt() and 0xff) shl 8) or (msg[3].toInt() and 0xff)
        if ((flags and 0x8000) == 0 || (flags and 0x7800) != 0 || (flags and 0x0200) != 0 || (flags and 0x000f) != 0) return null
        val qdCount = ((msg[4].toInt() and 0xff) shl 8) or (msg[5].toInt() and 0xff)
        val anCount = ((msg[6].toInt() and 0xff) shl 8) or (msg[7].toInt() and 0xff)
        if (anCount <= 0) return null
        var pos = 12
        for (i in 0 until qdCount) {
            pos = skipDnsName(msg, pos)
            if (pos < 0 || pos + 4 > msg.size) return null
            pos += 4
        }
        val out = ArrayList<InetAddress>()
        var minTtl = 300L
        var i = 0
        while (i < anCount && pos < msg.size) {
            pos = skipDnsName(msg, pos)
            if (pos < 0 || pos + 10 > msg.size) break
            val type = ((msg[pos].toInt() and 0xff) shl 8) or (msg[pos + 1].toInt() and 0xff)
            // RFC 1035 §4.1.3: CLASS occupies bytes [pos + 2 .. pos + 3] (not msg[pos]).
            val cls = ((msg[pos + 2].toInt() and 0xff) shl 8) or (msg[pos + 3].toInt() and 0xff)
            val ttl = ((msg[pos + 4].toLong() and 0xffL) shl 24) or
                ((msg[pos + 5].toLong() and 0xffL) shl 16) or
                ((msg[pos + 6].toLong() and 0xffL) shl 8) or
                (msg[pos + 7].toLong() and 0xffL)
            val rdLength = ((msg[pos + 8].toInt() and 0xff) shl 8) or (msg[pos + 9].toInt() and 0xff)
            pos += 10
            if (pos + rdLength > msg.size) break
            if (cls == 1 && ((type == 1 && rdLength == 4) || (type == 28 && rdLength == 16))) {
                val rawIp = Arrays.copyOfRange(msg, pos, pos + rdLength)
                try {
                    val addr = InetAddress.getByAddress(asciiHost, rawIp)
                    if (!isPoisonedAddress(addr, allowLoopback)) {
                        out.add(addr)
                        if (ttl > 0L && ttl < minTtl) minTtl = ttl
                    }
                } catch (_: UnknownHostException) {
                }
            }
            pos += rdLength
            i++
        }
        return if (out.isEmpty()) null else DohQueryResult(out, minTtl)
    }

    private fun parseDohJsonResponse(
        jsonText: String,
        asciiHost: String,
        allowLoopback: Boolean
    ): DohQueryResult? {
        return try {
            val obj = JSONObject(jsonText)
            if (obj.optInt("Status", 0) != 0) return null
            val answers = obj.optJSONArray("Answer")
            if (answers == null || answers.length() == 0) return null
            val out = ArrayList<InetAddress>()
            var minTtl = 300L
            for (i in 0 until answers.length()) {
                val ans = answers.optJSONObject(i) ?: continue
                val type = ans.optInt("type", 0)
                val data = Cms.optSafeString(ans, "data", "").trim()
                val ttl = ans.optLong("TTL", 300L)
                if ((type == 1 && IPV4_REGEX.matches(data)) ||
                    (type == 28 && data.contains(":") && IPV6_CHARS_REGEX.matches(data))
                ) {
                    try {
                        val parsed = InetAddress.getByName(data)
                        val expectedLen = if (type == 1) 4 else 16
                        if (parsed.address.size == expectedLen) {
                            val bound = InetAddress.getByAddress(asciiHost, parsed.address)
                            if (!isPoisonedAddress(bound, allowLoopback)) {
                                out.add(bound)
                                if (ttl > 0L && ttl < minTtl) minTtl = ttl
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            if (out.isEmpty()) null else DohQueryResult(out, minTtl)
        } catch (_: Exception) {
            null
        }
    }
}
