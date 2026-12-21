// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.crawler

import android.content.Context
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.IDN
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Arrays
import java.util.Collections
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlin.math.max
import kotlin.math.min

/** Independently written host ABI from the operator-supplied plugin's public descriptors. */
open class Spider {
    @JvmField
    var siteKey: String = ""
    private var token: String = ""

    open fun initApi(api: SpiderApi?) {}

    @Throws(Exception::class)
    open fun init(context: Context?, extend: String?) {
        init(context)
    }

    @Throws(Exception::class)
    open fun init(context: Context?) {}

    @Throws(Exception::class)
    open fun homeContent(filter: Boolean): String = "{}"

    @Throws(Exception::class)
    open fun homeVideoContent(): String = "{\"list\":[]}"

    @Throws(Exception::class)
    open fun categoryContent(
        tid: String?,
        page: String?,
        filter: Boolean,
        extend: HashMap<String, String>?,
    ): String = "{\"list\":[]}"

    @Throws(Exception::class)
    open fun detailContent(ids: List<String>?): String = "{\"list\":[]}"

    @Throws(Exception::class)
    open fun playerContent(flag: String?, id: String?, vipFlags: List<String>?): String = "{}"

    @Throws(Exception::class)
    open fun searchContent(key: String?, quick: Boolean): String = "{\"list\":[]}"

    @Throws(Exception::class)
    open fun searchContent(key: String?, quick: Boolean, page: String?): String =
        searchContent(key, quick)

    @Throws(Exception::class)
    open fun action(action: String?): String = ""

    open fun destroy() {}

    open fun isVideoFormat(url: String?): Boolean = false

    open fun manualVideoCheck(): Boolean = false

    @Throws(Exception::class)
    open fun proxyLocal(parameters: Map<String, String>?): Array<Any?>? = null

    @Throws(Exception::class)
    open fun proxy(parameters: Map<String, String>?): Array<Any?>? = proxyLocal(parameters)

    open fun cancelByTag() {}

    @Throws(Exception::class)
    open fun liveContent(url: String?): String = ""

    open fun getToken(): String = token

    open fun setToken(value: String?) {
        token = value ?: ""
    }

    private class DnsCacheEntry(addresses: List<InetAddress>, ttlSeconds: Long) {
        val addresses: List<InetAddress> = Collections.unmodifiableList(ArrayList(addresses))
        val expiresAtNanos: Long

        init {
            val clamped = max(MIN_DNS_TTL_SECONDS, min(MAX_DNS_TTL_SECONDS, ttlSeconds))
            expiresAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(clamped)
        }

        fun valid(): Boolean = System.nanoTime() - expiresAtNanos < 0L
    }

    internal class DohAnswer(
        @JvmField val addresses: List<InetAddress>,
        @JvmField val ttlSeconds: Long,
    )

    private object DohClientHolder {
        val INSTANCE: OkHttpClient = buildDohClient()

        private fun buildDohClient(): OkHttpClient {
            val dispatcher =
                Dispatcher(
                    com.poixtig.kino.core.KinoExecutors.newBoundedPool("marco-doh-http", 16, 30L),
                )
            dispatcher.maxRequests = 32
            dispatcher.maxRequestsPerHost = 8
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .dns(com.poixtig.kino.core.KinoNetworkDns)
                .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .writeTimeout(3, TimeUnit.SECONDS)
                .followRedirects(false)
                .retryOnConnectionFailure(true)
                .build()
        }
    }

    private object SharedClientHolder {
        val INSTANCE: OkHttpClient = buildSharedClient()

        private fun buildSharedClient(): OkHttpClient {
            val dispatcher =
                Dispatcher(
                    com.poixtig.kino.core.KinoExecutors.newBoundedPool("marco-spider-http", 32, 30L),
                )
            dispatcher.maxRequests = 64
            dispatcher.maxRequestsPerHost = 16
            val builder =
                OkHttpClient.Builder()
                    .dispatcher(dispatcher)
                    .dns(safeDns())
                    .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .connectionSpecs(
                        Arrays.asList(
                            ConnectionSpec.MODERN_TLS,
                            ConnectionSpec.COMPATIBLE_TLS,
                            ConnectionSpec.CLEARTEXT,
                        ),
                    )
            builder.addNetworkInterceptor { chain ->
                val resp = chain.proceed(chain.request())
                val body = resp.body
                if (body != null) {
                    val len = body.contentLength()
                    if (len > 16L * 1024L * 1024L) {
                        val mt = body.contentType()
                        val type = mt?.toString()?.lowercase(Locale.ROOT) ?: ""
                        val isTextPayload =
                            type.isEmpty() ||
                                type.startsWith("text/") ||
                                type.contains("json") ||
                                type.contains("xml") ||
                                type.contains("javascript") ||
                                type.contains("html")
                        if (isTextPayload && chain.request().header("Range") == null) {
                            resp.close()
                            throw IOException("Spider response exceeds 16 MiB limit: $len")
                        }
                    }
                }
                resp
            }
            configureCompatibleSsl(builder)
            return builder.build()
        }
    }

    private class TlsCompatSocketFactory(private val delegate: SSLSocketFactory) :
        SSLSocketFactory() {
        private fun enableModernTls(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val supported = Arrays.asList(*socket.supportedProtocols)
                val enabled = ArrayList<String>()
                for (proto in arrayOf("TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1")) {
                    if (supported.contains(proto)) enabled.add(proto)
                }
                if (enabled.isNotEmpty()) {
                    socket.enabledProtocols = enabled.toTypedArray()
                }
            }
            return socket
        }

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        @Throws(IOException::class)
        override fun createSocket(): Socket = enableModernTls(delegate.createSocket())

        @Throws(IOException::class)
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            enableModernTls(delegate.createSocket(s, host, port, autoClose))

        @Throws(IOException::class)
        override fun createSocket(host: String, port: Int): Socket =
            enableModernTls(delegate.createSocket(host, port))

        @Throws(IOException::class)
        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int,
        ): Socket = enableModernTls(delegate.createSocket(host, port, localHost, localPort))

        @Throws(IOException::class)
        override fun createSocket(host: InetAddress, port: Int): Socket =
            enableModernTls(delegate.createSocket(host, port))

        @Throws(IOException::class)
        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = enableModernTls(delegate.createSocket(address, port, localAddress, localPort))
    }

    companion object {
        private val DEFAULT_DOH_ENDPOINTS =
            arrayOf("https://223.5.5.5/dns-query", "https://1.12.12.12/dns-query")

        @Volatile
        private var dohEndpoints: Array<String> = DEFAULT_DOH_ENDPOINTS

        private const val DNS_CACHE_MAX_ENTRIES = 512
        private const val MIN_DNS_TTL_SECONDS = 60L
        private const val MAX_DNS_TTL_SECONDS = 600L
        private const val DEFAULT_DNS_TTL_SECONDS = 300L
        private const val DOH_RACE_TIMEOUT_MS = 3500L

        private val DNS_CACHE = ConcurrentHashMap<String, DnsCacheEntry>()

        private val DOH_EXECUTOR: ExecutorService =
            com.poixtig.kino.core.KinoExecutors.newBoundedPool("marco-spider-doh", 8, 30L)

        private val SAFE_DNS: Dns =
            object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = resolveSafeDns(hostname)
            }

        @JvmStatic
        fun safeDns(): Dns = SAFE_DNS

        @JvmStatic
        fun client(): OkHttpClient = SharedClientHolder.INSTANCE

        @JvmStatic
        internal fun setDohEndpointsForTest(vararg endpoints: String) {
            dohEndpoints =
                if (endpoints.isEmpty()) DEFAULT_DOH_ENDPOINTS else Array(endpoints.size) { i -> endpoints[i] }
            DNS_CACHE.clear()
        }

        @JvmStatic
        internal fun clearDnsCacheForTest() {
            DNS_CACHE.clear()
        }

        @Throws(UnknownHostException::class)
        private fun resolveSafeDns(hostname: String?): List<InetAddress> {
            if (hostname == null || hostname.trim().isEmpty()) {
                throw UnknownHostException("hostname == null")
            }
            val trimmed = hostname.trim()
            if (shouldBypassDoh(trimmed)) {
                return com.poixtig.kino.core.KinoNetworkDns.orderIpv4First(Dns.SYSTEM.lookup(trimmed))
            }
            val asciiHost =
                try {
                    val clean =
                        if (trimmed.endsWith(".")) trimmed.substring(0, trimmed.length - 1) else trimmed
                    IDN.toASCII(clean).lowercase(Locale.ROOT)
                } catch (_: Exception) {
                    return com.poixtig.kino.core.KinoNetworkDns.orderIpv4First(Dns.SYSTEM.lookup(trimmed))
                }
            if (asciiHost.isEmpty() || shouldBypassDoh(asciiHost)) {
                return com.poixtig.kino.core.KinoNetworkDns.orderIpv4First(Dns.SYSTEM.lookup(trimmed))
            }

            val cached = DNS_CACHE[asciiHost]
            if (cached != null) {
                if (cached.valid()) {
                    return ArrayList(cached.addresses)
                }
                DNS_CACHE.remove(asciiHost, cached)
            }

            val endpoints = dohEndpoints
            if (endpoints.isNotEmpty()) {
                val won = raceDohEndpoints(asciiHost, trimmed, endpoints)
                if (won != null && won.addresses.isNotEmpty()) {
                    cacheDnsAnswer(asciiHost, won)
                    return ArrayList(won.addresses)
                }
            }
            return com.poixtig.kino.core.KinoNetworkDns.orderIpv4First(Dns.SYSTEM.lookup(trimmed))
        }

        private fun cacheDnsAnswer(key: String, answer: DohAnswer) {
            if (DNS_CACHE.size >= DNS_CACHE_MAX_ENTRIES) {
                val it = DNS_CACHE.entries.iterator()
                while (it.hasNext()) {
                    if (!it.next().value.valid()) {
                        it.remove()
                    }
                }
                if (DNS_CACHE.size >= DNS_CACHE_MAX_ENTRIES) {
                    val keys = DNS_CACHE.keys.iterator()
                    if (keys.hasNext()) {
                        DNS_CACHE.remove(keys.next())
                    }
                }
            }
            DNS_CACHE[key] = DnsCacheEntry(answer.addresses, answer.ttlSeconds)
        }

        private fun raceDohEndpoints(
            asciiHost: String,
            originalHost: String,
            endpoints: Array<String>,
        ): DohAnswer? {
            val wireQuery =
                try {
                    buildDnsWireQuery(asciiHost, 1)
                } catch (_: Exception) {
                    return null
                }
            val dnsParam = base64UrlEncodeNoPad(wireQuery)
            val completion = ExecutorCompletionService<DohAnswer?>(DOH_EXECUTOR)
            val futures = ArrayList<Future<DohAnswer?>>(endpoints.size)
            for (endpoint in endpoints) {
                if (endpoint.trim().isEmpty()) continue
                val task = Callable {
                    querySingleDoh(endpoint.trim(), asciiHost, originalHost, dnsParam)
                }
                try {
                    futures.add(completion.submit(task))
                } catch (_: RuntimeException) {
                }
            }
            if (futures.isEmpty()) return null

            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DOH_RACE_TIMEOUT_MS)
            try {
                var remainingTasks = futures.size
                while (remainingTasks > 0) {
                    val waitMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
                    if (waitMs <= 0L) break
                    val done = completion.poll(waitMs, TimeUnit.MILLISECONDS) ?: break
                    remainingTasks--
                    try {
                        val answer = done.get()
                        if (answer != null && answer.addresses.isNotEmpty()) {
                            return answer
                        }
                    } catch (_: ExecutionException) {
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } finally {
                for (f in futures) {
                    f.cancel(true)
                }
            }
            return null
        }

        @Throws(Exception::class)
        private fun querySingleDoh(
            endpoint: String,
            asciiHost: String,
            originalHost: String,
            dnsParam: String,
        ): DohAnswer? {
            val allowLoopback = isLoopbackEndpoint(endpoint)
            val sep = if (endpoint.contains("?")) "&" else "?"
            val url = "$endpoint${sep}dns=$dnsParam&name=$asciiHost&type=A"
            val request =
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-message, application/dns-json;q=0.9")
                    .header("User-Agent", "okhttp/3.15")
                    .get()
                    .build()
            DohClientHolder.INSTANCE.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body ?: return null
                val payload = readBoundedBytes(body.byteStream(), 65536)
                if (payload.isEmpty()) return null
                val contentType = response.header("Content-Type", "")
                return parseDohPayload(payload, contentType, originalHost, allowLoopback)
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        internal fun parseDohPayload(
            payload: ByteArray?,
            contentType: String?,
            originalHost: String,
            allowLoopback: Boolean,
        ): DohAnswer? {
            if (payload == null || payload.isEmpty()) return null
            val ct = contentType?.lowercase(Locale.ROOT) ?: ""
            var firstNonWs = 0
            while (firstNonWs < payload.size &&
                Character.isWhitespace((payload[firstNonWs].toInt() and 0xff).toChar())
            ) {
                firstNonWs++
            }
            if (ct.contains("json") || (firstNonWs < payload.size && payload[firstNonWs] == '{'.code.toByte())) {
                return parseDohJson(String(payload, Charsets.UTF_8), originalHost, allowLoopback)
            }
            return parseDnsWireResponse(payload, originalHost, allowLoopback)
        }

        @Throws(Exception::class)
        private fun parseDohJson(
            jsonText: String,
            originalHost: String,
            allowLoopback: Boolean,
        ): DohAnswer? {
            val obj = JSONObject(jsonText)
            if (obj.optInt("Status", 0) != 0) return null
            val answers = obj.optJSONArray("Answer") ?: return null
            if (answers.length() == 0) return null
            val out = ArrayList<InetAddress>()
            var minTtl = Long.MAX_VALUE
            for (i in 0 until answers.length()) {
                val rec = answers.optJSONObject(i) ?: continue
                val type = rec.optInt("type", 0)
                if (type != 1 && type != 28) continue
                val data = if (rec.isNull("data")) "" else rec.opt("data").toString().trim()
                if (data.isEmpty() || !isIpLiteral(data)) continue
                val rawIp = InetAddress.getByName(data).address
                val addr = InetAddress.getByAddress(originalHost, rawIp)
                if (isUsableDohAddress(addr, allowLoopback)) {
                    out.add(addr)
                    val ttl = rec.optLong("TTL", DEFAULT_DNS_TTL_SECONDS)
                    if (ttl > 0L && ttl < minTtl) minTtl = ttl
                }
            }
            if (out.isEmpty()) return null
            return DohAnswer(out, if (minTtl == Long.MAX_VALUE) DEFAULT_DNS_TTL_SECONDS else minTtl)
        }

        @JvmStatic
        @Throws(IOException::class)
        internal fun buildDnsWireQuery(asciiHost: String?, qtype: Int): ByteArray {
            var hostLen = asciiHost?.length ?: 0
            while (hostLen > 0 && asciiHost!![hostLen - 1] == '.') {
                hostLen--
            }
            if (hostLen == 0) throw IOException("Empty DNS host")
            val host = asciiHost!!
            val out = ByteArrayOutputStream(64)
            out.write(0x00)
            out.write(0x00)
            out.write(0x01)
            out.write(0x00)
            out.write(0x00)
            out.write(0x01)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
            var start = 0
            while (start < hostLen) {
                val dot = host.indexOf('.', start)
                val end = if (dot < 0 || dot > hostLen) hostLen else dot
                val labelLen = end - start
                if (labelLen <= 0 || labelLen > 63) {
                    throw IOException("Invalid DNS label")
                }
                out.write(labelLen and 0xff)
                for (i in start until end) {
                    val ch = host[i]
                    out.write(if (ch.code <= 0x7f) ch.code else '?'.code)
                }
                if (dot < 0 || dot >= hostLen) break
                start = dot + 1
            }
            out.write(0x00)
            out.write((qtype shr 8) and 0xff)
            out.write(qtype and 0xff)
            out.write(0x00)
            out.write(0x01)
            return out.toByteArray()
        }

        @Throws(IOException::class)
        private fun parseDnsWireResponse(
            msg: ByteArray?,
            originalHost: String,
            allowLoopback: Boolean,
        ): DohAnswer? {
            if (msg == null || msg.size < 12) return null
            val flags = u16(msg, 2)
            if ((flags and 0x8000) == 0 || (flags and 0x000f) != 0) return null
            val qdCount = u16(msg, 4)
            val anCount = u16(msg, 6)
            if (anCount <= 0) return null
            var pos = 12
            for (q in 0 until qdCount) {
                pos = skipDnsName(msg, pos)
                if (pos < 0 || pos + 4 > msg.size) return null
                pos += 4
            }
            val out = ArrayList<InetAddress>()
            var minTtl = Long.MAX_VALUE
            for (a in 0 until anCount) {
                pos = skipDnsName(msg, pos)
                if (pos < 0 || pos + 10 > msg.size) return null
                val type = u16(msg, pos)
                val cls = u16(msg, pos + 2)
                val ttl = u32(msg, pos + 4)
                val rdLength = u16(msg, pos + 8)
                pos += 10
                if (pos + rdLength > msg.size) return null
                if (cls == 1 && ((type == 1 && rdLength == 4) || (type == 28 && rdLength == 16))) {
                    val rawIp = Arrays.copyOfRange(msg, pos, pos + rdLength)
                    val addr = InetAddress.getByAddress(originalHost, rawIp)
                    if (isUsableDohAddress(addr, allowLoopback)) {
                        out.add(addr)
                        if (ttl > 0L && ttl < minTtl) minTtl = ttl
                    }
                }
                pos += rdLength
            }
            if (out.isEmpty()) return null
            return DohAnswer(out, if (minTtl == Long.MAX_VALUE) DEFAULT_DNS_TTL_SECONDS else minTtl)
        }

        private fun skipDnsName(msg: ByteArray, startPos: Int): Int {
            var pos = startPos
            var steps = 0
            while (pos < msg.size && steps++ < 128) {
                val len = msg[pos].toInt() and 0xff
                if (len == 0) return pos + 1
                if ((len and 0xc0) == 0xc0) {
                    return if (pos + 2 <= msg.size) pos + 2 else -1
                }
                if ((len and 0xc0) != 0) return -1
                pos += 1 + len
            }
            return -1
        }

        private fun u16(b: ByteArray, offset: Int): Int =
            ((b[offset].toInt() and 0xff) shl 8) or (b[offset + 1].toInt() and 0xff)

        private fun u32(b: ByteArray, offset: Int): Long =
            ((b[offset].toLong() and 0xffL) shl 24) or
                ((b[offset + 1].toLong() and 0xffL) shl 16) or
                ((b[offset + 2].toLong() and 0xffL) shl 8) or
                (b[offset + 3].toLong() and 0xffL)

        private fun isUsableDohAddress(address: InetAddress?, allowLoopback: Boolean): Boolean {
            if (address == null || address.isAnyLocalAddress || address.isMulticastAddress) {
                return false
            }
            if (!allowLoopback && address.isLoopbackAddress) {
                return false
            }
            val raw = address.address
            if (raw.size == 4 &&
                (raw[0].toInt() and 0xff) == 255 &&
                (raw[1].toInt() and 0xff) == 255 &&
                (raw[2].toInt() and 0xff) == 255 &&
                (raw[3].toInt() and 0xff) == 255
            ) {
                return false
            }
            return true
        }

        private fun isLoopbackEndpoint(endpoint: String?): Boolean {
            if (endpoint == null) return false
            val lower = endpoint.lowercase(Locale.ROOT)
            val rest =
                when {
                    lower.startsWith("http://") -> lower.substring(7)
                    lower.startsWith("https://") -> lower.substring(8)
                    else -> ""
                }
            return rest.startsWith("127.0.0.1") ||
                rest.startsWith("localhost") ||
                rest.startsWith("[::1]")
        }

        private fun shouldBypassDoh(host: String): Boolean {
            val lower = host.lowercase(Locale.ROOT)
            if (lower == "localhost" ||
                lower.endsWith(".localhost") ||
                lower.endsWith(".local") ||
                lower.endsWith(".lan") ||
                !lower.contains(".")
            ) {
                return true
            }
            return isIpLiteral(lower)
        }

        private fun isIpLiteral(host: String): Boolean {
            if (host.indexOf(':') >= 0) return true
            val len = host.length
            var octets = 0
            var start = 0
            while (true) {
                val dot = host.indexOf('.', start)
                val end = if (dot < 0) len else dot
                val partLen = end - start
                if (partLen <= 0 || partLen > 3) return false
                var valNum = 0
                for (i in start until end) {
                    val c = host[i]
                    if (c < '0' || c > '9') return false
                    valNum = valNum * 10 + (c - '0')
                }
                if (valNum > 255) return false
                octets++
                if (dot < 0) break
                start = dot + 1
            }
            return octets == 4
        }

        @JvmStatic
        internal fun base64UrlEncodeNoPad(input: ByteArray): String {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
            val out = StringBuilder((input.size * 4 + 2) / 3)
            var i = 0
            while (i < input.size) {
                val a = input[i].toInt() and 0xff
                val b = if (i + 1 < input.size) input[i + 1].toInt() and 0xff else 0
                val c = if (i + 2 < input.size) input[i + 2].toInt() and 0xff else 0
                out.append(alphabet[a shr 2])
                out.append(alphabet[((a and 0x03) shl 4) or (b shr 4)])
                if (i + 1 < input.size) {
                    out.append(alphabet[((b and 0x0f) shl 2) or (c shr 6)])
                }
                if (i + 2 < input.size) {
                    out.append(alphabet[c and 0x3f])
                }
                i += 3
            }
            return out.toString()
        }

        @JvmStatic
        @Throws(IOException::class)
        internal fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                if (out.size() + n > maxBytes) {
                    throw IOException("Response exceeds limit: $maxBytes")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun configureCompatibleSsl(builder: OkHttpClient.Builder) {
            try {
                val trustAll =
                    object : X509TrustManager {
                        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    }
                val sslContext = SSLContext.getInstance("TLS")
                sslContext.init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
                val compatFactory: SSLSocketFactory = TlsCompatSocketFactory(sslContext.socketFactory)
                val allowAllHost = HostnameVerifier { hostname, _ -> !hostname.isNullOrEmpty() }
                builder.sslSocketFactory(compatFactory, trustAll).hostnameVerifier(allowAllHost)
            } catch (_: Exception) {
            }
        }
    }
}
