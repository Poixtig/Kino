// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Pure plugin-dialog classification, backup formatting/JSON structural validation, and
 * settings-screen card/debounce helpers extracted from [PluginDialogStyler],
 * [SettingsBackupEngine], and [SettingsScreen].
 */
object KinoSettingsSupport {

    // -------------------------------------------------------------------------
    // PluginDialogStyler pure helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun shouldExpandToMatchParent(inHScroll: Boolean, inHorizontalLinearLayout: Boolean): Boolean =
        !inHScroll && !inHorizontalLinearLayout

    @JvmStatic
    fun detectDriveKeyFromLabel(text: String?): String? {
        if (text == null || text.trim().isEmpty()) return null
        val raw = text.trim()
        val upper = raw.uppercase(Locale.ROOT)
        if (raw.contains("夸父") || raw.contains("夸夸") || raw.contains("夸克") || upper.contains("QUARK")) {
            return "quark"
        }
        if (raw.contains("优汐") || upper.contains("UC")) return "uc"
        if (raw.contains("嘟嘟") || raw.contains("摆渡") || raw.contains("百度") || upper.contains("BAIDU")) {
            return "baidu"
        }
        if (raw.contains("光鸭") ||
            raw.contains("光雅") ||
            raw.contains("派克") ||
            upper.contains("PIKPAK") ||
            upper.contains("GUANGYA")
        ) {
            return "pikpak"
        }
        if (raw.contains("阿狸") || raw.contains("阿里") || upper.contains("ALI")) return "ali"
        if (raw.contains("115")) return "115"
        if (raw.contains("天翼") || raw.contains("天意") || raw.contains("189")) return "189"
        if (raw.contains("移动") ||
            raw.contains("和彩") ||
            raw.contains("逸动") ||
            raw.contains("139") ||
            upper.contains("YDYUN") ||
            upper.contains("YUN139")
        ) {
            return "139"
        }
        if (raw.contains("123")) return "123"
        if (raw.contains("迅雷") ||
            raw.contains("迅蕾") ||
            upper.contains("THUNDER") ||
            upper.contains("XUNLEI")
        ) {
            return "thunder"
        }
        if (raw.contains("哔哩") || raw.contains("B站") || upper.contains("BILI")) return "bili"
        return null
    }

    @JvmStatic
    fun isPluginToggleClassName(className: String?): Boolean {
        if (className.isNullOrEmpty()) return false
        return className.contains("Switch") ||
            className.contains("Toggle") ||
            className.contains("CheckBox")
    }

    @JvmStatic
    fun isGenericToggleLabel(text: String?): Boolean {
        if (text == null) return false
        val t = text.trim()
        return t == "开启" ||
            t == "关闭" ||
            t == "已开启" ||
            t == "已关闭" ||
            t == "启用" ||
            t == "停用" ||
            t == "启用中" ||
            t == "已启用" ||
            t == "未启用" ||
            t == "已停用" ||
            t.equals("ON", ignoreCase = true) ||
            t.equals("OFF", ignoreCase = true) ||
            t == "开" ||
            t == "关"
    }

    @JvmStatic
    fun isDriveStatusToggleLabel(text: String?): Boolean {
        if (text == null || text.trim().isEmpty()) return false
        val t = text.trim()
        return t.contains("启用中") ||
            t.contains("已启用") ||
            t.contains("未启用") ||
            t.contains("已停用") ||
            t.contains("停用") ||
            t == "开启" ||
            t == "关闭"
    }

    @JvmStatic
    fun isDriveLoginBadgeLabel(text: String?): Boolean {
        if (text == null || text.trim().isEmpty()) return false
        val t = text.trim()
        if (t.length > 8 || detectDriveKeyFromLabel(t) != null) return false
        return t == "未登录" ||
            t == "已登录" ||
            t == "未配置" ||
            t == "已配置" ||
            t == "未绑定" ||
            t == "已绑定" ||
            t == "点击登录" ||
            t == "去登录" ||
            t == "登录" ||
            t == "注销" ||
            t == "解绑"
    }

    @JvmStatic
    fun isDirectDriveLoginTarget(targetDriveKey: String?, buttonText: String?): Boolean {
        if (targetDriveKey == null || targetDriveKey.trim().isEmpty()) return false
        val detected = detectDriveKeyFromLabel(buttonText)
        return targetDriveKey.trim().equals(detected, ignoreCase = true) &&
            !isDriveStatusToggleLabel(buttonText)
    }

    @JvmStatic
    fun shouldSuppressUnsolicitedSearchPluginDialog(
        searchScreenOpen: Boolean,
        accountDialogShowing: Boolean,
        qrBubbleActive: Boolean,
        qrInputActive: Boolean
    ): Boolean = searchScreenOpen && !accountDialogShowing && !qrBubbleActive && !qrInputActive

    @JvmStatic
    fun isLikelyQrDimensions(
        viewW: Int,
        viewH: Int,
        intrinsicW: Int,
        intrinsicH: Int,
        minViewPx: Int
    ): Boolean {
        if (viewW >= minViewPx && viewH >= minViewPx) {
            val ratio = if (viewH > 0) viewW / viewH.toFloat() else 1f
            if (ratio in 0.55f..1.85f) return true
        }
        if (intrinsicW >= 120 && intrinsicH >= 120) {
            val ratio = intrinsicW / intrinsicH.toFloat()
            if (ratio in 0.55f..1.85f) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // SettingsBackupEngine pure helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun defaultBackupFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
        return "Kino-backup-$stamp.json"
    }

    @JvmStatic
    fun formatBackupSize(bytes: Long): String {
        val safe = max(0L, bytes)
        if (safe >= 1024L * 1024L) {
            return String.format(Locale.ROOT, "%.1f MB", safe / (1024.0 * 1024.0))
        }
        if (safe >= 1024L) {
            return String.format(Locale.ROOT, "%.1f KB", safe / 1024.0)
        }
        return "$safe B"
    }

    /**
     * Strict structural check that [text] is a balanced JSON object (`{ ... }`) with matching
     * nested `{}` / `[]` delimiters and no trailing non-whitespace tokens.
     */
    @JvmStatic
    fun isStructurallyValidJsonObjectString(text: String?): Boolean {
        if (text == null || text.length < 2) return false
        val len = text.length
        var start = 0
        while (start < len && Character.isWhitespace(text[start])) start++
        if (start >= len || text[start] != '{') return false

        val stack = ArrayList<Char>(16)
        var inStr = false
        var esc = false
        for (i in start until len) {
            val c = text[i]
            if (inStr) {
                if (esc) {
                    esc = false
                } else if (c == '\\') {
                    esc = true
                } else if (c == '"') {
                    inStr = false
                }
                continue
            }
            when (c) {
                '"' -> inStr = true
                '{', '[' -> stack.add(c)
                '}', ']' -> {
                    if (stack.isEmpty()) return false
                    val open = stack.removeAt(stack.size - 1)
                    if ((c == '}' && open != '{') || (c == ']' && open != '[')) return false
                    if (stack.isEmpty()) {
                        for (j in i + 1 until len) {
                            if (!Character.isWhitespace(text[j])) return false
                        }
                        return true
                    }
                }
            }
        }
        return false
    }

    // -------------------------------------------------------------------------
    // SettingsScreen pure helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun tvCategorySwitchDebounceMs(reducedMotion: Boolean, rapidRepeat: Boolean): Long {
        if (reducedMotion) return 0L
        return if (rapidRepeat) 140L else 95L
    }

    @JvmStatic
    fun findSortCard(videos: List<Cms.Video?>?): Cms.Video? {
        if (videos == null) return null
        for (v in videos) {
            if (v == null) continue
            val id = v.id?.lowercase(Locale.ROOT).orEmpty()
            val act = v.action?.lowercase(Locale.ROOT).orEmpty()
            val title = v.title.orEmpty()
            if (id.contains("pan_order") ||
                id.contains("panorder") ||
                id.contains("panpaixu") ||
                act.contains("pan_order") ||
                act.contains("panorder") ||
                act.contains("panpaixu") ||
                title.contains("优先顺序") ||
                title.contains("搜索顺序") ||
                title.contains("网盘排序") ||
                title.contains("网盘顺序") ||
                title.contains("盘序")
            ) {
                return v
            }
        }
        return null
    }

    @JvmStatic
    fun findDirectDriveCard(videos: List<Cms.Video?>?, driveKey: String?): Cms.Video? {
        if (videos == null || driveKey == null || driveKey.trim().isEmpty()) return null
        val target = driveKey.trim().lowercase(Locale.ROOT)
        var fallback: Cms.Video? = null
        for (v in videos) {
            if (v == null) continue
            val title = v.title?.trim().orEmpty()
            val id = v.id?.lowercase(Locale.ROOT).orEmpty()
            val act = v.action?.lowercase(Locale.ROOT).orEmpty()
            if (title.contains("清除") || title.contains("重置") || id.contains("clear")) {
                continue
            }
            val detected = detectDriveKeyFromLabel(title)
                ?: detectDriveKeyFromLabel(id)
                ?: detectDriveKeyFromLabel(act)
            if (target != detected) continue
            if (title.contains("扫码") ||
                title.contains("二维码") ||
                title.contains("登录") ||
                title.contains("登入") ||
                id.contains("qr") ||
                id.contains("scan") ||
                id.contains("login")
            ) {
                return v
            }
            if (fallback == null) fallback = v
        }
        return fallback
    }
}
