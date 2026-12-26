// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.crawler

import android.content.Context
import android.os.Build
import com.poixtig.kino.KinoDohDnsResolver
import com.poixtig.kino.core.KinoHttpClient
import com.poixtig.kino.core.KinoNetworkDns
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Arrays
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionSpec
import okhttp3.Dns
import okhttp3.OkHttpClient

/**
 * Compatibility base class for CatVod / TVBox JAR spiders.
 *
 * Delegates DoH resolution to [KinoDohDnsResolver] (with [KinoNetworkDns] fallback) and derives
 * its shared [OkHttpClient] from [KinoHttpClient.baseClient] so spiders reuse the process-wide
 * connection pool and bounded dispatcher instead of maintaining separate pools.
 */
abstract class Spider {
    @JvmField
    protected var token: String = ""

    @JvmField
    var siteKey: String = ""

    open fun initApi(api: SpiderApi?) {}

    @Throws(Exception::class)
    open fun init(context: Context?) {}

    @Throws(Exception::class)
    open fun init(context: Context?, extend: String?) {
        init(context)
    }

    @Throws(Exception::class)
    open fun homeContent(filter: Boolean): String = "{\"class\":[],\"list\":[]}"

    @Throws(Exception::class)
    open fun homeVideoContent(): String = "{\"list\":[]}"

    @Throws(Exception::class)
    open fun categoryContent(
        tid: String?,
        pg: String?,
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

    private object SharedClientHolder {
        val INSTANCE: OkHttpClient = buildSharedClient()

        private fun buildSharedClient(): OkHttpClient {
            val builder =
                KinoHttpClient.baseClient().newBuilder()
                    .dns(safeDns())
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(30, TimeUnit.SECONDS)
                    .writeTimeout(30, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .connectionSpecs(
                        Arrays.asList(
                            ConnectionSpec.MODERN_TLS,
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
            if (Build.VERSION.SDK_INT in 14..23) {
                val sslPair =
                    com.poixtig.kino.CmsTlsAndCookieSupport.buildCompositeIsrgSslPair()
                if (sslPair != null) {
                    builder.sslSocketFactory(sslPair.first, sslPair.second)
                }
            }
            return builder.build()
        }
    }

    companion object {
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
            KinoDohDnsResolver.setDohEndpointsForTest(*endpoints)
        }

        @JvmStatic
        internal fun clearDnsCacheForTest() {
            KinoDohDnsResolver.clearDohCacheForTest()
        }

        @Throws(UnknownHostException::class)
        private fun resolveSafeDns(hostname: String?): List<InetAddress> {
            val trimmed = hostname?.trim().orEmpty()
            if (trimmed.isEmpty()) {
                throw UnknownHostException("Empty host")
            }
            val doh = KinoDohDnsResolver.resolveViaDoh(trimmed)
            if (doh.isNotEmpty()) {
                return KinoNetworkDns.orderIpv4First(doh)
            }
            return KinoNetworkDns.lookup(trimmed)
        }

        @JvmStatic
        @Throws(IOException::class)
        internal fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw IOException("Response exceeds $maxBytes bytes")
                }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }
    }
}
