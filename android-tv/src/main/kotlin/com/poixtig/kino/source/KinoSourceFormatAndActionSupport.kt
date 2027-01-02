// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import com.poixtig.kino.*

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONObject

/**
 * Source availability messaging, user-facing error formatting, structured action JSON
 * detection, document-picker stub filtering, and group JSON export extracted from [SourceController].
 */
internal object KinoSourceFormatAndActionSupport {

    @JvmStatic
    fun siteSupportSummary(a: com.poixtig.kino.core.KinoAppHost, cfg: Cms.Config?, s: Cms.Site?): String {
        if (s == null) return "该线路当前不可用"
        if (!a.hostPrefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true) &&
            (CspEngine.eligible(s) || NativePythonEngine.eligible(s) || JsEngine.eligible(s))
        ) {
            return "该线路依赖扩展插件支持，请先在设置中开启“启用来源扩展”。"
        }
        if (CspEngine.eligible(s) && s.primaryJar(cfg).isEmpty()) {
            return "该线路缺少独立 JAR 或配置级 spider，暂时无法加载。"
        }
        return "该线路类型暂不支持或缺少运行依赖，可点击“编辑线路”检查配置。"
    }

    @JvmStatic
    fun message(e: Throwable?): String {
        if (e == null) return "连接超时、来源不可达或数据格式不受支持。请检查配置与网络后重试。"
        val s = e.message
        if (e is CspEngine.EngineException) return s ?: "连接超时、来源不可达或数据格式不受支持。请检查配置与网络后重试。"
        if (e is OutOfMemoryError) return "设备运行内存不足，已保护性中止加载。建议切换轻量片源。"
        if (e is LinkageError) return "此片源扩展与当前电视系统版本不兼容，请切换其他片源。"
        if (e is UnknownHostException) return "无法解析来源域名，请检查网络或切换其他来源。"
        if (e is SSLException) return "与来源建立安全连接失败，请检查设备时间或切换其他来源。"
        if (e is SocketTimeoutException) return "来源响应超时，请重试或切换其他来源。"
        if (e is ConnectException) return "无法连接来源服务，请重试或切换其他来源。"
        if (s != null &&
            (s.startsWith("直播列表") ||
                s.startsWith("配置") ||
                s.startsWith("来源返回 HTTP") ||
                s.startsWith("来源没有") ||
                s.startsWith("来源重定向") ||
                s.startsWith("单页超过") ||
                s.startsWith("响应超过") ||
                s.startsWith("剧集返回") ||
                s.startsWith("媒体地址返回") ||
                s.startsWith("此剧集"))
        ) {
            return s
        }
        return "连接超时、来源不可达或数据格式不受支持。请检查配置与网络后重试。"
    }

    @JvmStatic
    fun isReservedJumpActionId(actionId: String?): Boolean {
        val id = actionId?.trim().orEmpty()
        return id == "__refresh__" ||
            id == "__copy__" ||
            id == "__self_search__" ||
            id == "__detail__" ||
            id == "__keep__"
    }

    @JvmStatic
    fun isStructuredActionJson(result: JSONObject?): Boolean {
        if (result == null) return false
        val actionId = result.optString("actionId", "").trim()
        if (isReservedJumpActionId(actionId)) return true
        val type = result.optString("type", "").trim().lowercase(Locale.ROOT)
        if (type == "input" ||
            type == "edit" ||
            type == "multiinput" ||
            type == "multiinputx" ||
            type == "menu" ||
            type == "select" ||
            type == "msg" ||
            type == "msgbox" ||
            type == "help" ||
            type == "toast" ||
            type == "qrcode" ||
            type == "webview" ||
            type == "browser" ||
            type == "url"
        ) {
            return true
        }
        if (result.optString("toast", "").trim().isNotEmpty() ||
            result.optString("htmlMsg", "").trim().isNotEmpty() ||
            result.optString("selectData", "").trim().isNotEmpty()
        ) {
            return true
        }
        val rawUrl = result.optString("url", "").trim()
        if (rawUrl.isNotEmpty() && (rawUrl.contains("/proxy") || rawUrl.startsWith("http://") || rawUrl.startsWith("https://"))) {
            return true
        }
        if (result.optString("qrcode", "").trim().isNotEmpty() ||
            result.optString("imageUrl", "").trim().isNotEmpty() ||
            result.optString("image", "").trim().isNotEmpty()
        ) {
            return true
        }
        return result.has("actionId") &&
            (result.has("option") || result.has("input") || result.has("initValue") || result.has("imageUrl") || result.has("selectData"))
    }

    /**
     * True when a JSON action payload is already a client-side UI prompt schema (as emitted in
     * OK/FongMi/drpy3 catalog cards) rather than a user-submitted callback payload.
     */
    @JvmStatic
    fun isClientPromptActionJson(result: JSONObject?): Boolean {
        if (result == null) return false
        val type = result.optString("type", "").trim().lowercase(Locale.ROOT)
        if (type == "input" ||
            type == "edit" ||
            type == "multiinput" ||
            type == "multiinputx" ||
            type == "menu" ||
            type == "select" ||
            type == "msg" ||
            type == "msgbox" ||
            type == "help" ||
            type == "qrcode" ||
            type == "webview" ||
            type == "browser" ||
            type == "url"
        ) {
            return true
        }
        return result.has("option") ||
            result.has("input") ||
            result.has("selectData") ||
            result.optString("qrcode", "").trim().isNotEmpty() ||
            result.optString("imageUrl", "").trim().isNotEmpty()
    }

    @JvmStatic
    fun parseSelectDataOptions(raw: String?): List<Pair<String, String>> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, String>>()
        val sep = if (text.contains("#") && text.contains("$")) "#" else ","
        val parts = text.split(sep)
        for (part in parts) {
            val item = part.trim()
            if (item.isEmpty()) continue
            val pair = when {
                item.contains(":=") -> {
                    val idx = item.indexOf(":=")
                    item.substring(0, idx).trim() to item.substring(idx + 2).trim()
                }
                item.contains("$") -> {
                    val idx = item.indexOf("$")
                    item.substring(0, idx).trim() to item.substring(idx + 1).trim()
                }
                else -> item to item
            }
            if (pair.first.isNotEmpty() || pair.second.isNotEmpty()) {
                out.add(pair.first.ifEmpty { pair.second } to pair.second.ifEmpty { pair.first })
            }
        }
        return out
    }

    @JvmStatic
    fun isStubDocumentPicker(packageName: String?, className: String?): Boolean {
        if (packageName == null || packageName.trim().isEmpty()) return true
        val pkg = packageName.trim().lowercase(Locale.ROOT)
        val cls = className?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (pkg.contains("frameworkpackagestubs")) return true
        if (cls.contains("documentsstub") || cls.contains("stubactivity")) return true
        return pkg.contains("stub") && cls.contains("stub")
    }

    @JvmStatic
    fun extractGroupRawJson(cfg: Cms.Config?, groupName: String?): String {
        if (cfg == null || cfg.sites == null || cfg.sites.isEmpty()) return ""
        val target = groupName?.trim() ?: ""
        return try {
            val arr = JSONArray()
            for (s in cfg.sites) {
                if (s == null) continue
                val g = SourcePicker.siteGroup(s)
                if (target.isNotEmpty() && target != g) continue
                val obj =
                    JSONObject()
                        .put("key", s.key)
                        .put("name", s.name)
                        .put("group", g)
                        .put("type", s.type)
                        .put("api", s.api)
                        .put("searchable", if (s.searchable) 1 else 0)
                val jar =
                    if (!s.jar.isNullOrEmpty()) s.jar else (cfg.spider ?: "")
                if (jar.isNotEmpty()) obj.put("jar", jar)
                if (!s.playUrl.isNullOrEmpty()) obj.put("playUrl", s.playUrl)
                if (s.ext != null) obj.put("ext", s.ext)
                arr.put(obj)
            }
            if (arr.length() == 0) return ""
            val root = JSONObject().put("sites", arr)
            if (!cfg.spider.isNullOrEmpty()) root.put("spider", cfg.spider)
            root.toString()
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun subscriptionAutoUpdateSummary(a: com.poixtig.kino.core.KinoAppHost?): String {
        if (a == null) return "每天自动检查并更新导入的 HTTP 订阅源"
        val lastStatus = a.hostPrefs.getString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, "") ?: ""
        if (lastStatus.isNotEmpty()) return lastStatus
        val lastTs = a.hostPrefs.getLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, 0L)
        if (lastTs > 0L) {
            return "上次检查：${formatShortTimestamp(lastTs)} · 点击立即刷新全部订阅"
        }
        return "每天自动更新已导入的订阅源 · 点击立即刷新"
    }

    @JvmStatic
    fun formatShortTimestamp(epochMs: Long): String {
        if (epochMs <= 1L) return ""
        return try {
            SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(Date(epochMs))
        } catch (_: Throwable) {
            ""
        }
    }
}
