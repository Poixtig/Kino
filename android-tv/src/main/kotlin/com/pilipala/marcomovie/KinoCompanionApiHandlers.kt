// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.KeyEvent
import android.widget.EditText
import android.widget.Toast
import com.poixtig.kino.core.KinoLanServerRuntime
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/**
 * Companion HTTP API action handlers, TV state/log builders, and export HTML formatting
 * extracted from [KinoCompanionServer].
 */
internal object KinoCompanionApiHandlers {

    private val uploadingFiles = AtomicBoolean(false)

    @Volatile
    private var cachedExportTemplate: String? = null

    internal fun sanitizeDownloadFilename(raw: String?): String {
        val cleaned = buildString {
            for (ch in raw.orEmpty().trim()) {
                if (ch != '\r' && ch != '\n' && ch != '"' && ch != '\\' && ch != '/' && ch.code >= 0x20) {
                    append(ch)
                }
            }
        }
        return cleaned.ifEmpty { "kino-export.txt" }
    }

    private fun loadExportHtmlTemplate(act: MainActivity?): String {
        cachedExportTemplate?.let { return it }
        if (act != null) {
            try {
                act.assets.open("companion/export.html").use { ins ->
                    val tpl = String(ins.readBytes(), StandardCharsets.UTF_8)
                    if (tpl.isNotEmpty()) {
                        cachedExportTemplate = tpl
                        return tpl
                    }
                }
            } catch (e: Exception) {
                AppLog.w("KinoCompanion", "Failed to load assets/companion/export.html: ${e.message}")
            }
        }
        return "<!doctype html><html lang='zh-CN'><meta charset='utf-8'><body><h3>{{TITLE}}</h3><p>{{SUBTITLE}}</p><a href='{{DOWNLOAD_HREF}}'>下载 .txt 文件</a><pre>{{BODY}}</pre></body></html>"
    }

    internal fun buildExportHtml(
        act: MainActivity?,
        heading: String,
        subtitle: String,
        bodyText: String,
        downloadHref: String,
        githubUrl: String,
    ): String {
        val escH = KinoLanServerRuntime.escapeHtml(heading)
        val escSub = KinoLanServerRuntime.escapeHtml(subtitle)
        val previewLimit = 200_000
        val previewText = if (bodyText.length > previewLimit) {
            bodyText.substring(bodyText.length - previewLimit) +
                "\n\n[网页预览已截取最新 200KB，点击上方「下载 .txt 文件」获取完整日志]"
        } else {
            bodyText
        }
        val escBody = KinoLanServerRuntime.escapeHtml(previewText)
        val escGh = KinoLanServerRuntime.escapeHtml(githubUrl)
        val ghBtn = if (githubUrl.isEmpty()) "" else
            "<a class=\"btn primary\" id=\"ghBtn\" href=\"$escGh\" target=\"_blank\" rel=\"noopener\">一键前往 GitHub 提交 Issue</a>"
        return loadExportHtmlTemplate(act)
            .replace("{{TITLE}}", escH)
            .replace("{{SUBTITLE}}", escSub)
            .replace("{{GH_BTN}}", ghBtn)
            .replace("{{DOWNLOAD_HREF}}", downloadHref)
            .replace("{{BODY}}", escBody)
    }

    internal fun buildStateJson(
        a: MainActivity?,
        port: Int,
        prompt: KinoCompanionServer.ActivePrompt?,
        activeTabToken: String,
        activeTabName: String,
        route: KinoCompanionServer.ActiveRoute?,
    ): JSONObject {
        val obj = JSONObject()
        if (a == null || a.isFinishing) {
            return obj.put("ok", false).put("screen", "offline")
        }
        val screenName = when {
            a.player != null -> "播放器"
            a.searchScreen != null -> "全局搜索"
            else -> "浏览 / 首页"
        }
        val focusedInput = try {
            a.currentFocus is EditText
        } catch (_: RuntimeException) {
            false
        }
        val vodOrigin = try {
            a.configOrigin ?: ""
        } catch (_: RuntimeException) {
            ""
        }
        val liveUrl = try {
            a.prefs?.getString(Prefs.LIVE_URL, "") ?: ""
        } catch (_: RuntimeException) {
            ""
        }
        val playingTitle = try {
            a.playbackControls?.video?.title ?: ""
        } catch (_: RuntimeException) {
            ""
        }
        obj.put("ok", true)
        obj.put("version", UpdateManager.installedVersion(a))
        obj.put("screen", screenName)
        obj.put("focusedInput", focusedInput)
        obj.put("playingTitle", playingTitle)
        obj.put("vodConfigured", vodOrigin.isNotBlank())
        obj.put("liveConfigured", liveUrl.isNotBlank())
        obj.put("port", port)
        if (prompt != null) {
            val pObj = JSONObject()
            pObj.put("token", prompt.token)
            pObj.put("title", prompt.title)
            pObj.put("hint", prompt.hint)
            pObj.put("value", prompt.initialValue)
            obj.put("activePrompt", pObj)
        }
        if (activeTabToken.isNotEmpty() && activeTabName.isNotEmpty()) {
            obj.put("activeTab", JSONObject().put("token", activeTabToken).put("tab", activeTabName))
        }
        if (route != null && (route.targetPort > 0 || route.directSubUrl.isNotEmpty())) {
            val rObj = JSONObject()
            rObj.put("token", route.token)
            rObj.put("route", route.route)
            rObj.put("title", route.title)
            rObj.put("subUrl", route.directSubUrl.ifEmpty { "/sub/${route.route}/" })
            obj.put("activeRoute", rObj)
        }
        return obj
    }

    internal fun buildFullLogText(
        a: MainActivity?,
        raw: Boolean = false,
        includeDeviceInfo: Boolean = true,
    ): String {
        val sb = StringBuilder()
        try {
            val rawDump = AppLog.dump(includeDeviceInfo)
            val runtime = if (raw) rawDump else CrashReportStore.sanitize(rawDump)
            sb.append(if (raw) "【运行日志（无损完整版，含原始资源地址）】\n" else "【运行日志（已脱敏）】\n")
            sb.append(if (runtime.isNullOrEmpty()) "当前运行正常，暂无异常或告警记录。" else runtime)
        } catch (e: Exception) {
            sb.append("读取运行日志失败：").append(e.message)
        }
        if (a != null) {
            try {
                var reports = CrashReportStore.loadUnsubmittedReports(a.filesDir)
                if (reports == null || reports.isEmpty()) {
                    reports = CrashReportStore.loadReports(a.filesDir)
                }
                if (reports != null && reports.isNotEmpty()) {
                    sb.append(if (raw) "\n\n【崩溃日志】\n" else "\n\n【崩溃日志（已脱敏）】\n")
                    sb.append(CrashReportStore.formatIssueMarkdown(reports))
                }
            } catch (_: Exception) {
            }
        }
        return sb.toString()
    }

    internal fun buildCrashJson(
        a: MainActivity?,
        raw: Boolean = false,
        includeDeviceInfo: Boolean = true,
    ): JSONObject {
        return JSONObject()
            .put("ok", true)
            .put("raw", raw)
            .put("device", includeDeviceInfo)
            .put("report", buildFullLogText(a, raw, includeDeviceInfo))
    }

    internal fun handleSearchPost(a: MainActivity?, body: String): JSONObject {
        if (a == null) return JSONObject().put("ok", false).put("error", "tv_offline")
        val kw = try {
            SearchInputServer.sanitizeKeyword(JSONObject(body).optString("query", ""))
        } catch (_: Exception) {
            ""
        }
        if (kw.isEmpty()) return JSONObject().put("ok", false).put("error", "empty_query")
        a.runOnUiThread {
            if (!a.isFinishing) {
                a.openSearch(kw)
                Toast.makeText(a, "手机推送搜索：$kw", Toast.LENGTH_SHORT).show()
            }
        }
        return JSONObject().put("ok", true).put("message", "已推送到电视搜索：$kw")
    }

    internal fun handleTextPost(
        a: MainActivity?,
        prompt: KinoCompanionServer.ActivePrompt?,
        body: String,
    ): JSONObject {
        if (a == null) return JSONObject().put("ok", false).put("error", "tv_offline")
        val req = try {
            JSONObject(body)
        } catch (_: Exception) {
            JSONObject()
        }
        val clear = req.optBoolean("clear", false)
        val text = if (clear) "" else req.optString("text", "").trim()
        if (!clear && text.isEmpty()) return JSONObject().put("ok", false).put("error", "empty_text")
        if (prompt != null) {
            a.runOnUiThread {
                if (!a.isFinishing) {
                    prompt.handler.onText(text, clear)
                }
            }
            return JSONObject().put("ok", true).put("message", if (clear) "已清空电视输入框" else "已同步填入：${prompt.title}")
        }
        if (clear) return JSONObject().put("ok", false).put("error", "no_active_prompt")
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            val focused = a.currentFocus
            if (focused is EditText) {
                focused.setText(text)
                focused.setSelection(text.length)
                Toast.makeText(a, "已同步填入电视输入框", Toast.LENGTH_SHORT).show()
            } else {
                a.openSearch(text)
                Toast.makeText(a, "当前无焦点输入框，已转为搜索：$text", Toast.LENGTH_SHORT).show()
            }
        }
        return JSONObject().put("ok", true).put("message", "已同步发送至电视")
    }

    internal fun handleKeyPost(a: MainActivity?, body: String): JSONObject {
        if (a == null) return JSONObject().put("ok", false).put("error", "tv_offline")
        val action = try {
            JSONObject(body).optString("key", "").lowercase(Locale.ROOT)
        } catch (_: Exception) {
            ""
        }
        val keyCode = when (action) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP
            "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "ok", "center" -> KeyEvent.KEYCODE_DPAD_CENTER
            "back" -> KeyEvent.KEYCODE_BACK
            "menu" -> KeyEvent.KEYCODE_MENU
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            else -> 0
        }
        if (keyCode == 0) return JSONObject().put("ok", false).put("error", "unknown_key")
        a.runOnUiThread {
            if (!a.isFinishing) {
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            }
        }
        return JSONObject().put("ok", true)
    }

    internal fun handleConfigPost(a: MainActivity?, body: String): JSONObject {
        if (a == null) return JSONObject().put("ok", false).put("error", "tv_offline")
        val url = try {
            JSONObject(body).optString("url", "").trim()
        } catch (_: Exception) {
            ""
        }
        if (url.isEmpty() || (!url.startsWith("http://") && !url.startsWith("https://"))) {
            return JSONObject().put("ok", false).put("error", "请输入有效的 http/https 影视配置源地址")
        }
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            Toast.makeText(a, "正在加载手机推送的影视源…", Toast.LENGTH_SHORT).show()
            a.load(
                "连接手机推送的影视配置源…",
                {
                    val raw = SourceController.fetchImport(a, url)
                    Cms.parseConfig(raw, SourceController.importOrigin(url))
                },
                { cfg ->
                    a.saveConfig(cfg, SourceController.importOrigin(url))
                    Toast.makeText(a, "影视源已更新并生效", Toast.LENGTH_SHORT).show()
                },
            )
        }
        return JSONObject().put("ok", true).put("message", "已推送影视源到电视，正在加载生效")
    }

    internal fun handleLivePost(a: MainActivity?, body: String): JSONObject {
        if (a == null) return JSONObject().put("ok", false).put("error", "tv_offline")
        val raw = try {
            JSONObject(body).optString("url", "").trim()
        } catch (_: Exception) {
            ""
        }
        if (raw.isEmpty()) {
            return JSONObject().put("ok", false).put("error", "请输入直播订阅链接或频道内容")
        }
        a.runOnUiThread {
            if (!a.isFinishing) {
                Toast.makeText(a, "正在导入手机推送的直播源…", Toast.LENGTH_SHORT).show()
                SourceController.importLiveTextOrUrl(a, raw)
            }
        }
        return JSONObject().put("ok", true).put("message", "已推送直播源到电视，正在解析导入")
    }

    internal fun handleFilesUpload(
        a: MainActivity,
        contentType: String,
        bodyBytes: ByteArray,
    ): Pair<Int, String> {
        if (!contentType.startsWith("application/octet-stream", ignoreCase = true)) {
            return 415 to "请使用手机传源页面选择文件上传"
        }
        if (bodyBytes.isEmpty()) {
            return 400 to "请选择要导入的文件"
        }
        if (!uploadingFiles.compareAndSet(false, true)) {
            return 409 to "电视正在导入文件，请稍候重试"
        }
        return try {
            val importerLatch = CountDownLatch(1)
            val importerRef = AtomicReference<TvLocalSourceImporter?>()
            a.runOnUiThread {
                try {
                    if (!a.isFinishing && !a.isDestroyed && !a.privateMode) {
                        importerRef.set(TvLocalSourceImporter(a))
                    }
                } catch (e: Exception) {
                    AppLog.w("KinoCompanion", "Init TvLocalSourceImporter failed: ${e.message}")
                } finally {
                    importerLatch.countDown()
                }
            }
            if (!importerLatch.await(5, TimeUnit.SECONDS)) {
                return 500 to "电视端响应超时，请重试"
            }
            val files = importerRef.get() ?: return 409 to "电视端当前不可导入"
            val result = ConfigTransferServer.importFramedDocuments(
                bodyBytes,
                object : ConfigTransferServer.DocumentImporter {
                    override fun add(name: String, bytes: ByteArray) {
                        files.add(name, bytes, "", false)
                    }

                    override fun finish() {
                        files.refresh()
                        a.runOnUiThread {
                            if (!a.isFinishing && !a.isDestroyed) {
                                Toast.makeText(a, "手机本地源文件已导入并刷新", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                },
            )
            (if (result.imported == 0) 400 else 200) to result.message
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            503 to "导入已中断，请重试"
        } catch (_: OutOfMemoryError) {
            413 to "上传文件过大，超出电视可用内存"
        } catch (e: Exception) {
            AppLog.w("KinoCompanion", "handleFilesUpload failed: ${e.message}")
            500 to "导入失败：${e.message ?: "请检查文件格式后重试"}"
        } finally {
            uploadingFiles.set(false)
        }
    }
}
