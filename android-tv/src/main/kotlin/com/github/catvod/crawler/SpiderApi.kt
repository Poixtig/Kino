// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.crawler

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.InputStream
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min

/** Host callback ABI expected by Spider.initApi(SpiderApi) in third-party JAR extensions. */
open class SpiderApi {
    open fun log(message: String?) {}

    open fun getAddress(local: Boolean): String =
        "http://127.0.0.1:${com.pilipala.marcomovie.CspEngine.proxyPort()}/"

    open fun getPort(): String = com.pilipala.marcomovie.CspEngine.proxyPort().toString()

    open fun multiReq(requests: JsonArray?): String {
        if (requests == null || requests.size() == 0) {
            return "[]"
        }
        val count = min(requests.size(), MAX_BATCH_SIZE)
        val futures = ArrayList<Future<JsonObject>>(count)
        for (i in 0 until count) {
            val spec = requests.get(i)
            val task = Callable { executeSingleRequest(spec) }
            futures.add(MULTI_REQ_EXECUTOR.submit(task))
        }

        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BATCH_TIMEOUT_MS)
        val results = JsonArray()
        for (i in 0 until count) {
            val future = futures[i]
            val remainingMs =
                max(1L, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))
            try {
                results.add(future.get(remainingMs, TimeUnit.MILLISECONDS))
            } catch (_: TimeoutException) {
                future.cancel(true)
                results.add(
                    failureResult(
                        extractUrl(requests.get(i)),
                        "TimeoutException: request timed out",
                    ),
                )
            } catch (_: InterruptedException) {
                for (j in i until count) futures[j].cancel(true)
                Thread.currentThread().interrupt()
                results.add(failureResult(extractUrl(requests.get(i)), "InterruptedException"))
            } catch (ex: Exception) {
                val cause = ex.cause ?: ex
                results.add(
                    failureResult(
                        extractUrl(requests.get(i)),
                        cause.javaClass.simpleName +
                            if (cause.message != null) ": ${cause.message}" else "",
                    ),
                )
            }
        }
        return results.toString()
    }

    open fun webParse(url: String?, extra: String?): String = ""

    companion object {
        private const val MAX_CONCURRENCY = 16
        private const val MAX_BATCH_SIZE = 128
        private const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        private const val BATCH_TIMEOUT_MS = 45_000L
        private val CHARSET_PATTERN: Pattern =
            Pattern.compile("charset\\s*=\\s*[\"']?([^;\"'\\s]+)", Pattern.CASE_INSENSITIVE)

        private val MULTI_REQ_EXECUTOR: ExecutorService =
            com.poixtig.kino.core.KinoExecutors.newBoundedPool(
                "marco-spider-multireq",
                MAX_CONCURRENCY,
                30L,
            )

        private fun extractUrl(element: JsonElement?): String {
            if (element == null || element.isJsonNull) return ""
            if (element.isJsonPrimitive) return element.asString
            if (element.isJsonObject) {
                val obj = element.asJsonObject
                var url = optString(obj, "url", "")
                if (url.isEmpty()) url = optString(obj, "address", "")
                return url
            }
            return ""
        }

        private fun executeSingleRequest(element: JsonElement?): JsonObject {
            val rawUrl = extractUrl(element).trim()
            if (rawUrl.isEmpty() ||
                !(rawUrl.regionMatches(0, "http://", 0, 7, ignoreCase = true) ||
                    rawUrl.regionMatches(0, "https://", 0, 8, ignoreCase = true))
            ) {
                return failureResult(rawUrl, "Invalid HTTP(S) URL")
            }
            val root =
                if (element != null && element.isJsonObject) element.asJsonObject else JsonObject()
            val opts =
                if (root.has("options") && root.get("options").isJsonObject) {
                    root.getAsJsonObject("options")
                } else {
                    root
                }

            return try {
                val targetUrl = appendQueryParams(rawUrl, getObject(opts, root, "params"))
                var method =
                    optString(opts, "method", optString(root, "method", "GET"))
                        .trim()
                        .uppercase(Locale.ROOT)
                if (method.isEmpty()) method = "GET"
                if (method == "HEADER") method = "HEAD"

                val hdrObj = getObject(opts, root, "headers") ?: getObject(opts, root, "header")

                val reqBuilder = Request.Builder().url(targetUrl)
                var hasUa = false
                var contentTypeHeader: String? = null
                if (hdrObj != null) {
                    for ((k, vEl) in hdrObj.entrySet()) {
                        if (k == null || vEl == null || vEl.isJsonNull || !vEl.isJsonPrimitive) {
                            continue
                        }
                        val v = vEl.asString
                        if (k.indexOf('\r') >= 0 ||
                            k.indexOf('\n') >= 0 ||
                            v.indexOf('\r') >= 0 ||
                            v.indexOf('\n') >= 0
                        ) {
                            continue
                        }
                        if ("User-Agent".equals(k, ignoreCase = true)) hasUa = true
                        if ("Content-Type".equals(k, ignoreCase = true)) contentTypeHeader = v
                        reqBuilder.header(k, v)
                    }
                }
                if (!hasUa) {
                    reqBuilder.header("User-Agent", "okhttp/3.15")
                }

                val requestBody = buildRequestBody(method, opts, root, contentTypeHeader)
                reqBuilder.method(method, requestBody)

                val baseClient = Spider.client()
                val followRedirects = parseRedirectFlag(opts, root)
                val timeoutMs = optInt(opts, root, "timeout", -1)

                val callClient =
                    if (!followRedirects || timeoutMs > 0) {
                        val cb = baseClient.newBuilder()
                        if (!followRedirects) {
                            cb.followRedirects(false).followSslRedirects(false)
                        }
                        if (timeoutMs > 0) {
                            val bounded = max(500, min(timeoutMs, 30_000)).toLong()
                            cb.connectTimeout(bounded, TimeUnit.MILLISECONDS)
                                .readTimeout(bounded, TimeUnit.MILLISECONDS)
                                .writeTimeout(bounded, TimeUnit.MILLISECONDS)
                        }
                        cb.build()
                    } else {
                        baseClient
                    }

                val bufferMode = optInt(opts, root, "buffer", 0)
                val requestedCharset = optString(opts, "encoding", optString(opts, "charset", ""))

                callClient.newCall(reqBuilder.build()).execute().use { response ->
                    val code = response.code
                    val resHeaders = response.headers
                    val headersJson = JsonObject()
                    for (name in resHeaders.names()) {
                        val values = resHeaders.values(name)
                        if (values.isNotEmpty()) {
                            val joined = StringBuilder()
                            for (i in values.indices) {
                                if (i > 0) joined.append(", ")
                                joined.append(values[i])
                            }
                            headersJson.addProperty(name.lowercase(Locale.ROOT), joined.toString())
                        }
                    }

                    var bytes = ByteArray(0)
                    val body = response.body
                    if (body != null && method != "HEAD") {
                        var stream: InputStream = body.byteStream()
                        if ("gzip".equals(response.header("Content-Encoding"), ignoreCase = true)) {
                            stream = GZIPInputStream(stream)
                        }
                        stream.use { input ->
                            bytes = Spider.readBoundedBytes(input, MAX_RESPONSE_BYTES)
                        }
                    }

                    val out = JsonObject()
                    out.addProperty("code", code)
                    out.add("headers", headersJson)
                    out.addProperty("url", response.request.url.toString())
                    when (bufferMode) {
                        2 -> out.addProperty("content", base64Encode(bytes))
                        1 -> {
                            val arr = JsonArray()
                            for (b in bytes) arr.add(b.toInt() and 0xff)
                            out.add("content", arr)
                        }
                        else -> {
                            val cs = resolveCharset(requestedCharset, response.header("Content-Type"))
                            out.addProperty("content", String(bytes, cs))
                        }
                    }
                    if (root.has("id") && root.get("id").isJsonPrimitive) {
                        out.add("id", root.get("id"))
                    }
                    out
                }
            } catch (e: Exception) {
                val err =
                    failureResult(
                        rawUrl,
                        e.javaClass.simpleName + if (e.message != null) ": ${e.message}" else "",
                    )
                if (root.has("id") && root.get("id").isJsonPrimitive) {
                    err.add("id", root.get("id"))
                }
                err
            }
        }

        @Throws(Exception::class)
        private fun buildRequestBody(
            method: String,
            opts: JsonObject,
            root: JsonObject,
            contentTypeHeader: String?,
        ): RequestBody? {
            if (method == "GET" || method == "HEAD") return null
            val bodyEl = if (opts.has("body")) opts.get("body") else root.get("body")
            val dataEl = if (opts.has("data")) opts.get("data") else root.get("data")
            val postType =
                optString(opts, "postType", optString(root, "postType", "")).lowercase(Locale.ROOT)

            if (bodyEl != null && !bodyEl.isJsonNull) {
                val media = contentTypeHeader ?: "text/plain; charset=utf-8"
                if (bodyEl.isJsonPrimitive) {
                    return bodyEl.asString.toByteArray(Charsets.UTF_8)
                        .toRequestBody(media.toMediaTypeOrNull())
                }
                return bodyEl.toString().toByteArray(Charsets.UTF_8)
                    .toRequestBody((contentTypeHeader ?: "application/json; charset=utf-8").toMediaTypeOrNull())
            }

            if (dataEl != null && !dataEl.isJsonNull) {
                val form =
                    postType == "form" ||
                        (contentTypeHeader != null &&
                            contentTypeHeader.lowercase(Locale.ROOT)
                                .contains("application/x-www-form-urlencoded"))
                if (form && dataEl.isJsonObject) {
                    val sb = StringBuilder()
                    for ((k, v) in dataEl.asJsonObject.entrySet()) {
                        if (v == null || v.isJsonNull) continue
                        if (sb.isNotEmpty()) sb.append('&')
                        sb.append(URLEncoder.encode(k, "UTF-8"))
                            .append('=')
                            .append(
                                URLEncoder.encode(
                                    if (v.isJsonPrimitive) v.asString else v.toString(),
                                    "UTF-8",
                                ),
                            )
                    }
                    return sb.toString().toByteArray(Charsets.UTF_8)
                        .toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaTypeOrNull())
                }
                if (dataEl.isJsonPrimitive) {
                    val media =
                        contentTypeHeader
                            ?: if (postType == "form") {
                                "application/x-www-form-urlencoded; charset=UTF-8"
                            } else {
                                "text/plain; charset=utf-8"
                            }
                    return dataEl.asString.toByteArray(Charsets.UTF_8)
                        .toRequestBody(media.toMediaTypeOrNull())
                }
                return dataEl.toString().toByteArray(Charsets.UTF_8)
                    .toRequestBody((contentTypeHeader ?: "application/json; charset=utf-8").toMediaTypeOrNull())
            }

            if (method == "POST" || method == "PUT" || method == "PATCH") {
                return ByteArray(0).toRequestBody(null)
            }
            return null
        }

        @Throws(Exception::class)
        private fun appendQueryParams(url: String, params: JsonObject?): String {
            if (params == null || params.entrySet().isEmpty()) return url
            val hashIdx = url.indexOf('#')
            val base = if (hashIdx >= 0) url.substring(0, hashIdx) else url
            val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
            val sb = StringBuilder()
            for ((k, valEl) in params.entrySet()) {
                if (valEl == null || valEl.isJsonNull) continue
                if (valEl.isJsonArray) {
                    for (item in valEl.asJsonArray) {
                        if (item == null || item.isJsonNull || !item.isJsonPrimitive) continue
                        if (sb.isNotEmpty()) sb.append('&')
                        sb.append(URLEncoder.encode(k, "UTF-8"))
                            .append('=')
                            .append(URLEncoder.encode(item.asString, "UTF-8"))
                    }
                } else if (valEl.isJsonPrimitive) {
                    if (sb.isNotEmpty()) sb.append('&')
                    sb.append(URLEncoder.encode(k, "UTF-8"))
                        .append('=')
                        .append(URLEncoder.encode(valEl.asString, "UTF-8"))
                }
            }
            if (sb.isEmpty()) return url
            return base + (if (base.contains("?")) "&" else "?") + sb + fragment
        }

        private fun resolveCharset(requested: String?, contentType: String?): Charset {
            var candidate = requested?.trim() ?: ""
            if (candidate.isEmpty() && contentType != null) {
                val m = CHARSET_PATTERN.matcher(contentType)
                if (m.find()) candidate = m.group(1)?.trim() ?: ""
            }
            if (candidate.isNotEmpty()) {
                try {
                    if (Charset.isSupported(candidate)) return Charset.forName(candidate)
                } catch (_: Exception) {
                }
            }
            return Charsets.UTF_8
        }

        private fun failureResult(url: String?, error: String?): JsonObject {
            val out = JsonObject()
            out.addProperty("code", 0)
            out.addProperty("content", "")
            out.add("headers", JsonObject())
            out.addProperty("url", url ?: "")
            out.addProperty("error", error ?: "Request failed")
            return out
        }

        private fun getObject(primary: JsonObject?, secondary: JsonObject?, key: String): JsonObject? {
            if (primary != null && primary.has(key) && primary.get(key).isJsonObject) {
                return primary.getAsJsonObject(key)
            }
            if (secondary != null && secondary.has(key) && secondary.get(key).isJsonObject) {
                return secondary.getAsJsonObject(key)
            }
            return null
        }

        private fun optString(obj: JsonObject?, key: String, fallback: String): String {
            if (obj == null || !obj.has(key)) return fallback
            val el = obj.get(key)
            if (el == null || el.isJsonNull || !el.isJsonPrimitive) return fallback
            return el.asString
        }

        private fun optInt(primary: JsonObject?, secondary: JsonObject?, key: String, fallback: Int): Int {
            for (src in arrayOf(primary, secondary)) {
                if (src != null && src.has(key)) {
                    val el = src.get(key)
                    if (el != null && el.isJsonPrimitive) {
                        try {
                            return el.asInt
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            return fallback
        }

        private fun parseRedirectFlag(primary: JsonObject?, secondary: JsonObject?): Boolean {
            for (src in arrayOf(primary, secondary)) {
                if (src != null && src.has("redirect")) {
                    val el = src.get("redirect")
                    if (el != null && el.isJsonPrimitive) {
                        if (el.asJsonPrimitive.isBoolean) return el.asBoolean
                        try {
                            return el.asInt != 0
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            return true
        }

        private fun base64Encode(input: ByteArray): String {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = StringBuilder(((input.size + 2) / 3) * 4)
            var i = 0
            while (i < input.size) {
                val a = input[i].toInt() and 0xff
                val b = if (i + 1 < input.size) input[i + 1].toInt() and 0xff else 0
                val c = if (i + 2 < input.size) input[i + 2].toInt() and 0xff else 0
                out.append(alphabet[a shr 2])
                out.append(alphabet[((a and 0x03) shl 4) or (b shr 4)])
                out.append(if (i + 1 < input.size) alphabet[((b and 0x0f) shl 2) or (c shr 6)] else '=')
                out.append(if (i + 2 < input.size) alphabet[c and 0x3f] else '=')
                i += 3
            }
            return out.toString()
        }
    }
}
