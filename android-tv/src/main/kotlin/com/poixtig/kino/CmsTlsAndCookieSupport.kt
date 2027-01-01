// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * API-23 ISRG Root X1 TLS compatibility, SNI override socket factory, redirect cookie merging,
 * and JSON-with-comments stripping extracted from [Cms].
 */
object CmsTlsAndCookieSupport {
    private const val ISRG_ROOT_X1_PEM =
        "-----BEGIN CERTIFICATE-----\n" +
            "MIIFazCCA1OgAwIBAgIRAIIQz7DSQONZRGPgu2OCiwAwDQYJKoZIhvcNAQELBQAw\n" +
            "TzELMAkGA1UEBhMCVVMxKTAnBgNVBAoTIEludGVybmV0IFNlY3VyaXR5IFJlc2Vh\n" +
            "cmNoIEdyb3VwMRUwEwYDVQQDEwxJU1JHIFJvb3QgWDEwHhcNMTUwNjA0MTEwNDM4\n" +
            "WhcNMzUwNjA0MTEwNDM4WjBPMQswCQYDVQQGEwJVUzEpMCcGA1UEChMgSW50ZXJu\n" +
            "ZXQgU2VjdXJpdHkgUmVzZWFyY2ggR3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBY\n" +
            "MTCCAiIwDQYJKoZIhvcNAQEBBQADggIPADCCAgoCggIBAK3oJHP0FDfzm54rVygc\n" +
            "h77ct984kIxuPOZXoHj3dcKi/vVqbvYATyjb3miGbESTtrFj/RQSa78f0uoxmyF+\n" +
            "0TM8ukj13Xnfs7j/EvEhmkvBioZxaUpmZmyPfjxwv60pIgbz5MDmgK7iS4+3mX6U\n" +
            "A5/TR5d8mUgjU+g4rk8Kb4Mu0UlXjIB0ttov0DiNewNwIRt18jA8+o+u3dpjq+sW\n" +
            "T8KOEUt+zwvo/7V3LvSye0rgTBIlDHCNAymg4VMk7BPZ7hm/ELNKjD+Jo2FR3qyH\n" +
            "B5T0Y3HsLuJvW5iB4YlcNHlsdu87kGJ55tukmi8mxdAQ4Q7e2RCOFvu396j3x+UC\n" +
            "B5iPNgiV5+I3lg02dZ77DnKxHZu8A/lJBdiB3QW0KtZB6awBdpUKD9jf1b0SHzUv\n" +
            "KBds0pjBqAlkd25HN7rOrFleaJ1/ctaJxQZBKT5ZPt0m9STJEadao0xAH0ahmbWn\n" +
            "OlFuhjuefXKnEgV4We0+UXgVCwOPjdAvBbI+e0ocS3MFEvzG6uBQE3xDk3SzynTn\n" +
            "jh8BCNAw1FtxNrQHusEwMFxIt4I7mKZ9YIqioymCzLq9gwQbooMDQaHWBfEbwrbw\n" +
            "qHyGO0aoSCqI3Haadr8faqU9GY/rOPNk3sgrDQoo//fb4hVC1CLQJ13hef4Y53CI\n" +
            "rU7m2Ys6xt0nUW7/vGT1M0NPAgMBAAGjQjBAMA4GA1UdDwEB/wQEAwIBBjAPBgNV\n" +
            "HRMBAf8EBTADAQH/MB0GA1UdDgQWBBR5tFnme7bl5AFzgAiIyBpY9umbbjANBgkq\n" +
            "hkiG9w0BAQsFAAOCAgEAVR9YqbyyqFDQDLHYGmkgJykIrGF1XIpu+ILlaS/V9lZL\n" +
            "ubhzEFnTIZd+50xx+7LSYK05qAvqFyFWhfFQDlnrzuBZ6brJFe+GnY+EgPbk6ZGQ\n" +
            "3BebYhtF8GaV0nxvwuo77x/Py9auJ/GpsMiu/X1+mvoiBOv/2X/qkSsisRcOj/KK\n" +
            "NFtY2PwByVS5uCbMiogziUwthDyC3+6WVwW6LLv3xLfHTjuCvjHIInNzktHCgKQ5\n" +
            "ORAzI4JMPJ+GslWYHb4phowim57iaztXOoJwTdwJx4nLCgdNbOhdjsnvzqvHu7Ur\n" +
            "TkXWStAmzOVyyghqpZXjFaH3pO3JLF+l+/+sKAIuvtd7u+Nxe5AW0wdeRlN8NwdC\n" +
            "jNPElpzVmbUq4JUagEiuTDkHzsxHpFKVK7q4+63SM1N95R1NbdWhscdCb+ZAJzVc\n" +
            "oyi3B43njTOQ5yOf+1CceWxG1bQVs5ZufpsMljq4Ui0/1lvh+wjChP4kqKOJ2qxq\n" +
            "4RgqsahDYVvTH9w7jXbyLeiNdd8XM2w9U/t7y0Ff/9yi0GE44Za4rF2LN9d11TPA\n" +
            "mRGunUHBcnWEvgJBQl9nJEiU0Zsnvgc/ubhPgXRR4Xq37Z0j4r7g1SgEEzwxA57d\n" +
            "emyPxgcYxn/eR44/KJ4EBs+lVDR3veyJm+kXQ99b21/+jh5Xos1AnX5iItreGCc=\n" +
            "-----END CERTIFICATE-----"

    @Volatile
    private var api23TrustInstalled = false

    private fun needsCommentOrTrailingCommaStrip(source: String): Boolean {
        val len = source.length
        var quoted = false
        var escaped = false
        for (i in 0 until len) {
            val ch = source[i]
            if (quoted) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> quoted = false
                    ch.code < 0x20 -> return true
                }
                continue
            }
            if (ch == '"') {
                quoted = true
                continue
            }
            if (ch == '/' && i + 1 < len) {
                val next = source[i + 1]
                if (next == '/' || next == '*') return true
            }
            if (ch == '#') {
                var k = i - 1
                while (k >= 0 && (source[k] == ' ' || source[k] == '\t' || source[k] == '\r')) k--
                if (k < 0 || source[k] == '\n') return true
            }
            if (ch == ',') {
                var j = i + 1
                while (j < len && Character.isWhitespace(source[j])) j++
                if (j < len && (source[j] == '}' || source[j] == ']')) {
                    return true
                }
            }
        }
        return false
    }

    @JvmStatic
    @Throws(IOException::class)
    fun withoutComments(rawSource: String?): String {
        if (rawSource == null) return ""
        val source = if (rawSource.startsWith("\uFEFF")) rawSource.substring(1) else rawSource
        if (!needsCommentOrTrailingCommaStrip(source)) {
            return source
        }
        val len = source.length
        val clean = StringBuilder(len)
        var quoted = false
        var escaped = false
        var i = 0
        while (i < len) {
            val ch = source[i]
            if (quoted) {
                when {
                    escaped -> {
                        escaped = false
                        clean.append(ch)
                    }
                    ch == '\\' -> {
                        escaped = true
                        clean.append(ch)
                    }
                    ch == '"' -> {
                        quoted = false
                        clean.append(ch)
                    }
                    ch == '\n' -> clean.append("\\n")
                    ch == '\r' -> clean.append("\\r")
                    ch == '\t' -> clean.append("\\t")
                    ch.code < 0x20 -> clean.append(String.format(Locale.ROOT, "\\u%04x", ch.code))
                    else -> clean.append(ch)
                }
                i++
                continue
            }
            if (ch == '"') {
                quoted = true
                clean.append(ch)
                i++
                continue
            }
            if (ch == '/' && i + 1 < len && source[i + 1] == '/') {
                while (i < len && source[i] != '\n') i++
                clean.append('\n')
                i++
                continue
            }
            if (ch == '#') {
                var k = i - 1
                while (k >= 0 && (source[k] == ' ' || source[k] == '\t' || source[k] == '\r')) k--
                if (k < 0 || source[k] == '\n') {
                    while (i < len && source[i] != '\n') i++
                    clean.append('\n')
                    i++
                    continue
                }
            }
            if (ch == '/' && i + 1 < len && source[i + 1] == '*') {
                i += 2
                while (i + 1 < len && !(source[i] == '*' && source[i + 1] == '/')) i++
                if (i + 1 >= len) throw IOException("配置注释没有结束")
                i += 2
                clean.append(' ')
                continue
            }
            clean.append(ch)
            i++
        }
        // Strip trailing commas before '}' or ']' outside string literals in-place
        val cLen = clean.length
        var write = 0
        quoted = false
        escaped = false
        for (idx in 0 until cLen) {
            val ch = clean[idx]
            if (quoted) {
                clean.setCharAt(write++, ch)
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> quoted = false
                }
                continue
            }
            if (ch == '"') {
                quoted = true
                clean.setCharAt(write++, ch)
                continue
            }
            if (ch == ',') {
                var j = idx + 1
                while (j < cLen && Character.isWhitespace(clean[j])) j++
                if (j < cLen && (clean[j] == '}' || clean[j] == ']')) {
                    continue
                }
            }
            clean.setCharAt(write++, ch)
        }
        clean.setLength(write)
        return clean.toString()
    }

    /**
     * Android 6.0 (API 23) ignores `res/xml/network_security_config.xml`, so Let's Encrypt
     * (`ISRG Root X1`) HTTPS sites fail certificate validation while HTTP works.
     * Installs a composite [system + ISRG Root X1] default SSLSocketFactory on API 14..23 devices.
     */
    @JvmStatic
    fun ensureApi23RootTrust() {
        if (api23TrustInstalled) return
        val sdk = try {
            Class.forName("android.os.Build\$VERSION").getField("SDK_INT").getInt(null)
        } catch (_: Exception) {
            0
        }
        if (sdk < 14 || sdk >= 24) {
            api23TrustInstalled = true
            return
        }
        synchronized(CmsTlsAndCookieSupport::class.java) {
            if (api23TrustInstalled) return
            api23TrustInstalled = true
            try {
                val compat = buildCompositeIsrgSocketFactory()
                if (compat != null) {
                    HttpsURLConnection.setDefaultSSLSocketFactory(compat)
                }
            } catch (_: Exception) {
            }
        }
    }

    @JvmStatic
    fun buildCompositeIsrgSocketFactory(): SSLSocketFactory? =
        buildCompositeIsrgSslPair()?.first

    @JvmStatic
    fun buildCompositeIsrgSslPair(): Pair<SSLSocketFactory, X509TrustManager>? {
        return try {
            var systemTm: X509TrustManager? = null
            val sysTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            sysTmf.init(null as KeyStore?)
            for (tm in sysTmf.trustManagers) {
                if (tm is X509TrustManager) {
                    systemTm = tm
                    break
                }
            }
            val cf = CertificateFactory.getInstance("X.509")
            val isrgCert = cf.generateCertificate(
                ByteArrayInputStream(ISRG_ROOT_X1_PEM.toByteArray(StandardCharsets.UTF_8))
            ) as X509Certificate
            val ks = KeyStore.getInstance(KeyStore.getDefaultType())
            ks.load(null, null)
            ks.setCertificateEntry("isrg_root_x1", isrgCert)
            val isrgTmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            isrgTmf.init(ks)
            var isrgTm: X509TrustManager? = null
            for (tm in isrgTmf.trustManagers) {
                if (tm is X509TrustManager) {
                    isrgTm = tm
                    break
                }
            }
            val finalSys = systemTm
            val finalIsrg = isrgTm
            val composite = object : X509TrustManager {
                @Throws(CertificateException::class)
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
                    finalSys?.checkClientTrusted(chain, authType)
                }

                @Throws(CertificateException::class)
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    try {
                        if (finalSys != null) {
                            finalSys.checkServerTrusted(chain, authType)
                            return
                        }
                    } catch (_: CertificateException) {
                    }
                    if (finalIsrg != null) {
                        finalIsrg.checkServerTrusted(chain, authType)
                    } else {
                        throw CertificateException("No trust manager available")
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> {
                    val out = ArrayList<X509Certificate>()
                    finalSys?.acceptedIssuers?.let { out.addAll(it) }
                    finalIsrg?.acceptedIssuers?.let { out.addAll(it) }
                    return out.toTypedArray()
                }
            }
            val ctx = SSLContext.getInstance("TLS")
            ctx.init(null, arrayOf<TrustManager>(composite), null)
            Pair(SniOverrideSocketFactory(ctx.socketFactory, null), composite)
        } catch (_: Exception) {
            null
        }
    }

    open class SniOverrideSocketFactory(
        private val delegate: SSLSocketFactory,
        private val sniHost: String?
    ) : SSLSocketFactory() {

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        @Throws(IOException::class)
        override fun createSocket(): Socket = configureSocket(delegate.createSocket(), sniHost)

        @Throws(IOException::class)
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            val targetHost = if (!sniHost.isNullOrEmpty()) sniHost else host
            return configureSocket(delegate.createSocket(s, targetHost, port, autoClose), targetHost)
        }

        @Throws(IOException::class)
        override fun createSocket(host: String, port: Int): Socket =
            configureSocket(
                delegate.createSocket(host, port),
                if (!sniHost.isNullOrEmpty()) sniHost else host
            )

        @Throws(IOException::class)
        override fun createSocket(
            host: String,
            port: Int,
            localHost: InetAddress,
            localPort: Int
        ): Socket =
            configureSocket(
                delegate.createSocket(host, port, localHost, localPort),
                if (!sniHost.isNullOrEmpty()) sniHost else host
            )

        @Throws(IOException::class)
        override fun createSocket(host: InetAddress, port: Int): Socket =
            configureSocket(delegate.createSocket(host, port), sniHost)

        @Throws(IOException::class)
        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int
        ): Socket =
            configureSocket(delegate.createSocket(address, port, localAddress, localPort), sniHost)

        companion object {
            private fun configureSocket(socket: Socket, hostname: String?): Socket {
                if (socket is SSLSocket) {
                    val supported = socket.supportedProtocols
                    if (supported != null) {
                        val enabled = ArrayList<String>(2)
                        for (p in supported) {
                            if (p == "TLSv1.3" || p == "TLSv1.2") enabled.add(p)
                        }
                        if (enabled.isNotEmpty()) {
                            socket.enabledProtocols = enabled.toTypedArray()
                        }
                    }
                    if (!hostname.isNullOrEmpty() &&
                        !hostname.startsWith("[") &&
                        !Cms.isIpv4Literal(hostname)
                    ) {
                        try {
                            socket.javaClass.getMethod("setHostname", String::class.java)
                                .invoke(socket, hostname)
                        } catch (_: Exception) {
                        }
                    }
                }
                return socket
            }
        }
    }

    @JvmStatic
    fun parseSetCookies(headerValues: List<String>?, requestUrl: URL?): List<Cms.RedirectCookie> {
        val result = ArrayList<Cms.RedirectCookie>()
        if (headerValues.isNullOrEmpty()) return result
        val reqHost = requestUrl?.host?.lowercase(Locale.ROOT) ?: return result
        for (raw in headerValues) {
            if (raw.isNullOrBlank()) continue
            val parts = raw.split(';')
            if (parts.isEmpty()) continue
            val first = parts[0].trim()
            val eq = first.indexOf('=')
            if (eq <= 0) continue
            val name = first.substring(0, eq).trim()
            val value = first.substring(eq + 1).trim()
            if (name.isEmpty()) continue

            var domain = reqHost
            var hostOnly = true
            var path = "/"
            var secure = false
            var expired = value.isEmpty()

            for (i in 1 until parts.size) {
                val attr = parts[i].trim()
                if (attr.isEmpty()) continue
                val aEq = attr.indexOf('=')
                val aKey = (if (aEq < 0) attr else attr.substring(0, aEq)).trim().lowercase(Locale.ROOT)
                val aVal = if (aEq < 0) "" else attr.substring(aEq + 1).trim()
                when {
                    aKey == "domain" && aVal.isNotEmpty() -> {
                        val clean = Cms.stripLeadingDots(aVal).lowercase(Locale.ROOT)
                        if (clean.contains(".") &&
                            (reqHost == clean || reqHost.endsWith(".$clean"))
                        ) {
                            domain = clean
                            hostOnly = false
                        }
                    }
                    aKey == "path" && aVal.startsWith("/") -> path = aVal
                    aKey == "secure" -> secure = true
                    aKey == "max-age" -> {
                        try {
                            if (aVal.toLong() <= 0L) expired = true
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            if (!expired) {
                result.add(Cms.RedirectCookie(name, value, domain, hostOnly, path, secure))
            }
        }
        return result
    }

    @JvmStatic
    fun mergeRedirectCookies(
        headers: MutableMap<String, String>,
        cookies: Collection<Cms.RedirectCookie>,
        target: URL
    ) {
        val map = LinkedHashMap<String, String>()
        var existing: String? = null
        for ((k, v) in headers) {
            if (k.equals("cookie", ignoreCase = true)) {
                existing = v
                break
            }
        }
        if (!existing.isNullOrBlank()) {
            for (pair in existing.split(';')) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    map[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
                }
            }
        }
        for (rc in cookies) {
            if (rc.matches(target)) {
                map[rc.name] = rc.value
            }
        }
        if (map.isNotEmpty()) {
            val sb = StringBuilder()
            for ((k, v) in map) {
                if (sb.isNotEmpty()) sb.append("; ")
                sb.append(k).append('=').append(v)
            }
            val it = headers.keys.iterator()
            while (it.hasNext()) {
                if (it.next().equals("cookie", ignoreCase = true)) it.remove()
            }
            headers["Cookie"] = sb.toString()
        }
    }
}
