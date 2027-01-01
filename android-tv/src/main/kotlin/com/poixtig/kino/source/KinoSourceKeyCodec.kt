// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import com.poixtig.kino.*

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Pure multi-source key codec, site/netdisk classification, and source-picker layout/subtitle
 * formatting extracted from [TvMultiSourceStore], [SourceController], and [SourcePicker].
 */
object KinoSourceKeyCodec {

    private const val KEY_SEPARATOR = "::"
    private val NETDISK_SIZE_REMARK_PATTERN: Pattern =
        Pattern.compile("\\b\\d+(?:\\.\\d+)?\\s*(?:GB|MB|KB|TB)\\b")

    // -------------------------------------------------------------------------
    // TvMultiSourceStore stable key codec
    // -------------------------------------------------------------------------

    @JvmStatic
    fun eightLowerHex(value: String?, start: Int): Boolean {
        if (value == null || start < 0 || start + 8 > value.length) return false
        for (i in start until start + 8) {
            val c = value[i]
            if ((c < '0' || c > '9') && (c < 'a' || c > 'f')) return false
        }
        return true
    }

    @JvmStatic
    fun stableShortId(subscriptionId: String?): String {
        val clean = subscriptionId?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.length >= 8 && eightLowerHex(clean, 0)) {
            return clean.substring(0, 8)
        }
        return try {
            ConfigLibrary.hash("sub:$clean").substring(0, 8)
        } catch (_: Exception) {
            String.format(Locale.ROOT, "%08x", clean.hashCode())
        }
    }

    @JvmStatic
    fun stableSiteKey(subscriptionId: String?, rawSiteKey: String?): String {
        var raw = rawSiteKey?.trim().orEmpty()
        if (raw.isEmpty()) raw = "site"
        val suffix = KEY_SEPARATOR + stableShortId(subscriptionId)
        return if (raw.endsWith(suffix)) raw else raw + suffix
    }

    @JvmStatic
    fun isStableScopedKey(key: String?): Boolean {
        if (key == null) return false
        val idx = key.lastIndexOf(KEY_SEPARATOR)
        if (idx <= 0 || idx + KEY_SEPARATOR.length + 8 != key.length) return false
        return eightLowerHex(key, idx + KEY_SEPARATOR.length)
    }

    @JvmStatic
    fun extractRawKeyFromStable(key: String?): String {
        if (key == null || !isStableScopedKey(key)) return key.orEmpty()
        return key.substring(0, key.lastIndexOf(KEY_SEPARATOR))
    }

    @JvmStatic
    fun extractShortSubIdFromStable(key: String?): String {
        if (key == null || !isStableScopedKey(key)) return ""
        return key.substring(key.lastIndexOf(KEY_SEPARATOR) + KEY_SEPARATOR.length)
    }

    @JvmStatic
    fun stripOwnStableSuffix(subscriptionId: String?, key: String?): String {
        var clean = key?.trim().orEmpty()
        if (clean.isEmpty() || subscriptionId.isNullOrEmpty()) return clean
        val suffix = KEY_SEPARATOR + stableShortId(subscriptionId)
        while (clean.endsWith(suffix) && clean.length > suffix.length) {
            clean = clean.substring(0, clean.length - suffix.length)
        }
        return clean
    }

    @JvmStatic
    fun hasDerivedRuntimeSiteKeys(cfg: Cms.Config?): Boolean {
        val sites = cfg?.sites ?: return false
        for (s in sites) {
            if (s != null && isStableScopedKey(s.key)) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // SourceController site & netdisk classification
    // -------------------------------------------------------------------------

    @JvmStatic
    fun isDedicatedConfigSite(site: Cms.Site?): Boolean {
        if (site == null) return false
        val api = site.api?.lowercase(Locale.ROOT).orEmpty()
        val key = site.key?.lowercase(Locale.ROOT).orEmpty()
        val name = site.name.orEmpty()
        return api.contains("mydrive") ||
            api.contains("config") ||
            api.contains("panconfig") ||
            api.contains("wexconfig") ||
            api.contains("wexokconfig") ||
            api.contains("pconfig") ||
            api.contains("localconfig") ||
            api.contains("csp_token") ||
            key.contains("mydrive") ||
            key.contains("config") ||
            key.contains("panconfig") ||
            key.contains("wexconfig") ||
            key.contains("pconfig") ||
            name.contains("配置中心") ||
            name.contains("配置┃中心") ||
            name.contains("配置丨中心") ||
            name.contains("配置|中心") ||
            (name.contains("配置") && name.contains("中心")) ||
            name.contains("设置中心") ||
            name.contains("账号配置") ||
            name.contains("玩偶配置") ||
            (name.contains("云盘") && (name.contains("配置") || name.contains("设置"))) ||
            (name.contains("网盘") && (name.contains("配置") || name.contains("设置")))
    }

    @JvmStatic
    fun isConfigOrNetdiskSite(site: Cms.Site?): Boolean {
        if (site == null) return false
        if (isDedicatedConfigSite(site)) return true
        val api = site.api?.lowercase(Locale.ROOT).orEmpty()
        val key = site.key?.lowercase(Locale.ROOT).orEmpty()
        val name = site.name.orEmpty()
        return api.contains("mypan") ||
            api.contains("csp_panquark") ||
            api.contains("csp_panuc") ||
            api.contains("csp_panbaidu") ||
            api.contains("csp_pan123") ||
            api.contains("csp_panali") ||
            key.contains("mypan") ||
            name.contains("我的云盘") ||
            name.contains("我的网盘") ||
            name.contains("我的┃网盘") ||
            name.contains("我的┃云盘") ||
            name.contains("我的夸克") ||
            name.contains("我的UC") ||
            name.contains("我的阿里") ||
            name.contains("我的百度")
    }

    @JvmStatic
    fun looksLikePersonalNetdiskMediaFile(title: String?, remarks: String?, id: String?): Boolean {
        val tLower = title?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (tLower.endsWith(".mp4") ||
            tLower.endsWith(".mkv") ||
            tLower.endsWith(".avi") ||
            tLower.endsWith(".mov") ||
            tLower.endsWith(".ts") ||
            tLower.endsWith(".m2ts") ||
            tLower.endsWith(".flv") ||
            tLower.endsWith(".rmvb") ||
            tLower.endsWith(".wmv") ||
            tLower.endsWith(".webm") ||
            tLower.endsWith(".m4v") ||
            tLower.endsWith(".iso")
        ) {
            return true
        }
        val remUpper = remarks?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (remUpper.isNotEmpty() && NETDISK_SIZE_REMARK_PATTERN.matcher(remUpper).find()) {
            return true
        }
        val trimId = id?.trim().orEmpty()
        if (trimId.startsWith("{")) {
            val low = trimId.lowercase(Locale.ROOT)
            val hasActionCue = low.contains("\"actionid\"") ||
                low.contains("\"cookie\"") ||
                low.contains("\"login\"") ||
                low.contains("\"qrcode\"")
            val hasFileCue = low.contains("\"fid\"") ||
                low.contains("\"file_id\"") ||
                low.contains("\"fs_id\"") ||
                low.contains("\"pick_code\"") ||
                low.contains("\"pwd_id\"") ||
                low.contains("\"share_id\"") ||
                low.contains("\"path\"") ||
                low.contains("\"vod_id\"")
            if (hasFileCue && !hasActionCue) return true
        }
        return false
    }

    @JvmStatic
    fun isConfigOrNetdiskActionCard(site: Cms.Site?, v: Cms.Video?): Boolean {
        if (!isConfigOrNetdiskSite(site) || v == null) return false
        if ("folder".equals(v.tag, ignoreCase = true)) return false
        if (v.lines != null && v.lines.isNotEmpty()) return false
        val id = v.id?.trim().orEmpty()
        if (id.isEmpty() || id.startsWith("msearch:")) return false
        val api = site?.api?.lowercase(Locale.ROOT).orEmpty()
        val key = site?.key?.lowercase(Locale.ROOT).orEmpty()
        if ((api.contains("mydrive") || key.contains("mydrive")) && id.startsWith("{")) {
            return false
        }
        val title = v.title?.trim().orEmpty()
        val remarks = v.remarks?.trim().orEmpty()
        if (looksLikePersonalNetdiskMediaFile(title, remarks, id)) return false
        if (isDedicatedConfigSite(site) &&
            !id.contains("/") &&
            !id.startsWith("http://") &&
            !id.startsWith("https://")
        ) {
            return true
        }
        if (title.contains("登入") ||
            title.contains("登录") ||
            title.contains("清除") ||
            title.contains("配置") ||
            title.contains("顺序") ||
            title.contains("设置") ||
            title.contains("扫码") ||
            title.contains("Cookie") ||
            title.contains("token") ||
            title.contains("Token") ||
            title.contains("刷新") ||
            title.contains("注册") ||
            title.contains("输入") ||
            title.contains("代理") ||
            title.contains("加速") ||
            title.contains("适配") ||
            title.contains("DNS") ||
            title.contains("弹幕") ||
            title.contains("日志") ||
            title.contains("备份") ||
            title.contains("还原") ||
            title.contains("突破")
        ) {
            return true
        }
        val lowerId = id.lowercase(Locale.ROOT)
        return id.startsWith("{") ||
            lowerId.startsWith("action") ||
            lowerId.contains("cookie") ||
            lowerId.contains("token") ||
            lowerId.contains("login") ||
            lowerId.contains("clear") ||
            lowerId.contains("manual") ||
            lowerId.contains("register")
    }

    // -------------------------------------------------------------------------
    // SourcePicker layout & subtitle formatting
    // -------------------------------------------------------------------------

    @JvmStatic
    fun computePickerColumns(
        innerWidthPx: Int,
        density: Float,
        fontScale: Float,
        tv: Boolean
    ): Int {
        val safeD = max(0.5f, density)
        val safeF = max(1.0f, fontScale)
        val innerDp = innerWidthPx / safeD
        if (tv) {
            return if (innerDp >= 560f * safeF) 2 else 1
        }
        return if (innerDp >= 360f * safeF && safeF <= 1.25f) 2 else 1
    }

    @JvmStatic
    fun adaptiveTvSiteColumns(
        width: Int,
        gap: Int,
        minimumCardWidth: Int,
        needed: Float,
        count: Int
    ): Int {
        var columns = min(4, count)
        while (columns > 2) {
            if (columns * needed + (columns - 1) * gap <= width) return columns
            columns--
        }
        return if (width >= 2 * minimumCardWidth + gap && count > 1) 2 else 1
    }

    @JvmStatic
    fun computeFooterColumns(
        innerWidthPx: Int,
        maxButtonNeededPx: Int,
        gapPx: Int,
        buttonCount: Int
    ): Int {
        val count = max(1, buttonCount)
        val need = max(1, maxButtonNeededPx)
        val gap = max(0, gapPx)
        if (count <= 1) return 1
        if (count * need + (count - 1) * gap <= innerWidthPx) return count
        if (count >= 2 && (2 * need + gap) <= innerWidthPx) return 2
        return 1
    }

    @JvmStatic
    fun formatSiteSubtitle(
        group: String?,
        defaultGroup: String,
        multiGroupAllView: Boolean,
        current: Boolean,
        preferred: Boolean,
        available: Boolean
    ): String {
        val sb = StringBuilder()
        val trimmedGroup = group?.trim().orEmpty()
        if (multiGroupAllView && trimmedGroup.isNotEmpty() && defaultGroup != trimmedGroup) {
            sb.append(trimmedGroup)
        }
        if (current) {
            if (sb.isNotEmpty()) sb.append("  ·  ")
            sb.append("当前")
        }
        if (preferred) {
            if (sb.isNotEmpty()) sb.append("  ·  ")
            sb.append("★ 常用")
        }
        if (!available) {
            if (sb.isNotEmpty()) sb.append("  ·  ")
            sb.append("不可用")
        }
        return sb.toString()
    }
}
