// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Automatic GitHub Issue crash-report submitter for Kino (Poixtig/Kino).
 *
 * No GitHub token is ever bundled inside the APK. When the relay endpoint succeeds, it creates
 * or comments on a GitHub Issue in [CrashReportStore.GITHUB_REPO] and returns the issue
 * number/URL; on any network or relay failure, callers fall back seamlessly to the QR export flow.
 */
internal object CrashReportUploader {
    const val CONNECT_TIMEOUT_MS = 8000
    const val READ_TIMEOUT_MS = 12000
    const val MAX_RESPONSE_BYTES = 16 * 1024

    internal class UploadResult private constructor(
        @JvmField val ok: Boolean,
        @JvmField val issueNumber: Int,
        issueUrl: String?,
        errorMessage: String?,
    ) {
        @JvmField val issueUrl: String = issueUrl ?: ""
        @JvmField val errorMessage: String = errorMessage ?: ""

        companion object {
            @JvmStatic
            fun success(issueNumber: Int, issueUrl: String?): UploadResult =
                UploadResult(true, issueNumber, issueUrl, "")

            @JvmStatic
            fun failure(errorMessage: String?): UploadResult =
                UploadResult(false, 0, "", errorMessage)
        }
    }

    fun interface Transport {
        @Throws(IOException::class)
        fun postJson(endpointUrl: String, jsonBody: ByteArray): Response?
    }

    internal class Response(
        @JvmField val statusCode: Int,
        body: String?,
    ) {
        @JvmField val body: String = body ?: ""
    }

    @JvmStatic
    fun submit(reports: List<CrashReportStore.CrashReport>?): UploadResult =
        submit(CrashReportStore.RELAY_ENDPOINT, reports, Transport { url, body -> httpPostJson(url, body) })

    @JvmStatic
    fun submit(
        endpointUrl: String?,
        reports: List<CrashReportStore.CrashReport>?,
        transport: Transport,
    ): UploadResult {
        if (reports.isNullOrEmpty()) {
            return UploadResult.failure("未选择需要提交的崩溃日志")
        }
        if (endpointUrl == null || !endpointUrl.startsWith("https://")) {
            AppLog.i("CrashReport", "未配置中转网关，切换至 Poixtig/Kino GitHub Issue 扫码提交流程")
            return UploadResult.failure("请扫码直达 Poixtig/Kino 提交 GitHub Issue")
        }
        return try {
            val payload = buildRequestPayload(reports).toString().toByteArray(StandardCharsets.UTF_8)
            val resp = transport.postJson(endpointUrl, payload)
                ?: return UploadResult.failure("未收到服务端响应")
            if (resp.statusCode !in 200..299) {
                return UploadResult.failure(friendlyHttpError(resp.statusCode))
            }
            parseSuccessResponse(resp.body)
        } catch (_: SocketTimeoutException) {
            UploadResult.failure("连接超时")
        } catch (_: IOException) {
            UploadResult.failure("网络连接失败")
        } catch (e: Exception) {
            UploadResult.failure("上报异常：${e.javaClass.simpleName}")
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun buildRequestPayload(reports: List<CrashReportStore.CrashReport>): JSONObject {
        val primary = reports[0]
        val labels = JSONArray()
        for (label in CrashReportStore.buildIssueLabels(primary)) {
            labels.put(label)
        }
        return JSONObject().apply {
            put("repo", CrashReportStore.GITHUB_REPO)
            put("fingerprint", primary.fingerprint)
            put("title", CrashReportStore.formatIssueTitle(reports))
            put("body", CrashReportStore.formatIssueMarkdown(reports))
            put("labels", labels)
            put("app_version", primary.appVersion)
            put("version_code", primary.appVersionCode)
            put("edition", primary.edition)
            put("sdk_int", primary.sdkInt)
            put("device", "${primary.manufacturer} ${primary.deviceModel}".trim())
            put("report_count", reports.size)
        }
    }

    @JvmStatic
    fun parseSuccessResponse(body: String?): UploadResult {
        if (body.isNullOrBlank()) {
            return UploadResult.failure("服务端返回内容为空")
        }
        return try {
            val obj = JSONObject(body)
            if (!obj.optBoolean("ok", false)) {
                val msg = obj.optString("error", obj.optString("message", "服务端拒绝接收"))
                return UploadResult.failure(msg)
            }
            val issueNumber = obj.optInt("issue_number", obj.optInt("number", 0))
            var issueUrl = obj.optString("issue_url", obj.optString("html_url", ""))
            if (issueUrl.isNotEmpty() &&
                !issueUrl.startsWith("https://github.com/${CrashReportStore.GITHUB_REPO}/issues/")
            ) {
                issueUrl = ""
            }
            if (issueNumber <= 0 && issueUrl.isEmpty()) {
                return UploadResult.failure("服务端未返回有效 Issue 编号")
            }
            UploadResult.success(issueNumber, issueUrl)
        } catch (_: Exception) {
            UploadResult.failure("服务端返回格式无法识别")
        }
    }

    @JvmStatic
    fun friendlyHttpError(statusCode: Int): String = when {
        statusCode == 404 || statusCode == 405 -> "自动上报网关未启用（HTTP $statusCode）"
        statusCode == 429 -> "提交过于频繁，请稍后再试（HTTP 429）"
        statusCode >= 500 -> "上报服务暂不可用（HTTP $statusCode）"
        else -> "上报被拒绝（HTTP $statusCode）"
    }

    @Throws(IOException::class)
    private fun httpPostJson(endpointUrl: String, jsonBody: ByteArray): Response {
        var conn: HttpURLConnection? = null
        return try {
            val connection = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                instanceFollowRedirects = false
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "Kino-CrashReporter/1.0")
                setFixedLengthStreamingMode(jsonBody.size)
            }
            conn = connection
            connection.outputStream.use { out ->
                out.write(jsonBody)
                out.flush()
            }
            val code = connection.responseCode
            val input = if (code >= 400) connection.errorStream else connection.inputStream
            val text = if (input != null) {
                input.use { stream ->
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(2048)
                    var total = 0
                    while (true) {
                        val n = stream.read(chunk)
                        if (n == -1) break
                        total += n
                        if (total > MAX_RESPONSE_BYTES) break
                        buf.write(chunk, 0, n)
                    }
                    String(buf.toByteArray(), StandardCharsets.UTF_8)
                }
            } else {
                ""
            }
            Response(code, text)
        } finally {
            conn?.disconnect()
        }
    }
}
