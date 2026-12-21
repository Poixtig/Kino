// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern

/** Explicit defaults remain separate from a one-time manual source switch. */
internal object SourcePreferences {
    private val RX_TRAILING_NUM: Pattern = Pattern.compile("[#\\-_\\s]*\\d+$")
    private val RX_BRACKETS_SPACE: Pattern = Pattern.compile("[\\[\\]【】()（）\\s]")

    @JvmStatic
    fun identity(site: Cms.Site): String {
        val baseApi =
            if (!site.originalApi.isNullOrEmpty()) site.originalApi else site.api
        return "${site.key}\n$baseApi"
    }

    @JvmStatic
    fun isPreferred(a: MainActivity?, site: Cms.Site?): Boolean {
        val prefs = a?.prefs ?: return false
        if (site == null) return false
        val pref = prefs.getString(Prefs.PREFERRED_SITE, "") ?: ""
        if (pref.isEmpty()) return false
        return pref == identity(site) || pref == "${site.key}\n${site.api}"
    }

    @JvmStatic
    fun restoreDefault(a: MainActivity?) {
        val cfg = a?.config ?: return
        val prefs = a.prefs ?: return
        for (site in cfg.sites) {
            if (isPreferred(a, site) && a.available(site)) {
                prefs.edit().putString(Prefs.SELECTED_SITE, site.key).apply()
                return
            }
        }
    }

    @JvmStatic
    fun choose(a: MainActivity?) {
        val cfg = a?.config ?: return
        val prefs = a.prefs ?: return
        if (a.isFinishing || a.isDestroyed) return
        val sites = ArrayList<Cms.Site>()
        for (site in cfg.sites) {
            if (a.available(site)) sites.add(site)
        }
        val names = Array(sites.size + 1) { "" }
        names[0] = "跟随上次选择"
        for (i in sites.indices) {
            names[i + 1] = (if (isPreferred(a, sites[i])) "★ " else "") + sites[i].name
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("默认偏好源")
            .setItems(names) { _, index ->
                val ed = prefs.edit()
                ed.putString(
                    Prefs.PREFERRED_SITE,
                    if (index == 0) "" else identity(sites[index - 1]),
                )
                if (index > 0) {
                    ed.putString(Prefs.SELECTED_SITE, sites[index - 1].key)
                }
                ed.apply()
                a.toast(if (index == 0) "已取消默认偏好源" else "已保存并切换默认偏好源")
                if (!SourcePicker.refreshVisibleShellInPlace(a)) {
                    SourcePicker.show(a)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun normalizeLineFamilyKey(name: String?): String {
        if (name == null) return ""
        var trimmed = name.trim().lowercase(Locale.ROOT)
        trimmed = RX_TRAILING_NUM.matcher(trimmed).replaceAll("")
        trimmed = RX_BRACKETS_SPACE.matcher(trimmed).replaceAll("")
        return trimmed
    }

    @JvmStatic
    fun detectLineProviderToken(name: String?): String {
        if (name == null) return ""
        val lower = name.lowercase(Locale.ROOT)
        if (lower.contains("夸克") || lower.contains("夸父") || lower.contains("quark")) return "quark"
        if (lower.contains("阿里") ||
            lower.contains("阿狸") ||
            lower.contains("alipan") ||
            lower.contains("aliyun")
        ) return "ali"
        if (lower.contains("百度") || lower.contains("嘟嘟") || lower.contains("baidu")) return "baidu"
        if (lower.contains("天翼") || lower.contains("189")) return "189"
        if (lower.contains("移动") || lower.contains("139") || lower.contains("和彩云")) return "139"
        if (lower.contains("迅雷") || lower.contains("xunlei") || lower.contains("thunder")) return "thunder"
        if (lower.contains("光鸭") || lower.contains("光雅") || lower.contains("pikpak")) return "pikpak"
        if (lower.contains("115")) return "115"
        if (lower.contains("123")) return "123"
        if (lower.contains("uc") || lower.contains("优汐") || lower.contains("优视")) return "uc"
        return ""
    }

    @JvmStatic
    fun matchPreferredLineIndex(lines: List<Cms.Line>?, preferred: String?): Int {
        if (lines.isNullOrEmpty() || preferred == null || preferred.trim().isEmpty()) {
            return -1
        }
        val prefTrim = preferred.trim()
        for (i in lines.indices) {
            val cand = lines[i]
            if (cand != null &&
                cand.name != null &&
                cand.episodes != null &&
                cand.episodes.isNotEmpty() &&
                prefTrim == cand.name.trim()
            ) {
                return i
            }
        }
        val prefNorm = normalizeLineFamilyKey(prefTrim)
        if (prefNorm.isNotEmpty()) {
            for (i in lines.indices) {
                val cand = lines[i]
                if (cand == null || cand.episodes == null || cand.episodes.isEmpty()) continue
                if (prefNorm == normalizeLineFamilyKey(cand.name)) {
                    return i
                }
            }
        }
        val prefProvider = detectLineProviderToken(prefTrim)
        if (prefProvider.isNotEmpty()) {
            val want4k = prefTrim.lowercase(Locale.ROOT).contains("4k") || prefTrim.contains("原画")
            var firstProviderIdx = -1
            for (i in lines.indices) {
                val cand = lines[i]
                if (cand == null ||
                    cand.name == null ||
                    cand.episodes == null ||
                    cand.episodes.isEmpty()
                ) continue
                if (prefProvider != detectLineProviderToken(cand.name)) continue
                if (firstProviderIdx < 0) firstProviderIdx = i
                val candLower = cand.name.lowercase(Locale.ROOT)
                if (!want4k || candLower.contains("4k") || cand.name.contains("原画")) {
                    return i
                }
            }
            if (firstProviderIdx >= 0) return firstProviderIdx
        }
        return -1
    }

    @JvmStatic
    fun pickDefaultLineIndex(
        lines: List<Cms.Line>?,
        preferred: String?,
        loggedInDrives: Set<String>?,
    ): Int {
        if (lines.isNullOrEmpty()) return 0
        val matched = matchPreferredLineIndex(lines, preferred)
        if (matched >= 0) return matched
        var firstPlayable = -1
        for (i in lines.indices) {
            val line = lines[i]
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue
            if (firstPlayable < 0) firstPlayable = i
            if (line.name != null && line.name.contains("待补链")) continue
            val provider = detectLineProviderToken(line.name)
            if (provider.isEmpty()) {
                return i
            }
            if (loggedInDrives != null &&
                (loggedInDrives.contains(provider) ||
                    (provider == "uc" && loggedInDrives.contains("uc_tv")))
            ) {
                return i
            }
        }
        return if (firstPlayable >= 0) firstPlayable else 0
    }

    @JvmStatic
    fun lineIndex(a: MainActivity?, video: Cms.Video?): Int {
        if (video == null || video.lines == null || video.lines.isEmpty()) return 0
        val preferred = a?.prefs?.getString(Prefs.PREFERRED_LINE, "") ?: ""
        val loggedIn = HashSet<String>()
        if (a != null) {
            try {
                loggedIn.addAll(NetdiskCookieSync.readVaultMap(a).keys)
            } catch (_: Throwable) {
            }
        }
        return pickDefaultLineIndex(video.lines, preferred, loggedIn)
    }

    @JvmStatic
    fun prioritized(a: MainActivity?, sites: List<Cms.Site>): List<Cms.Site> {
        val ordered = ArrayList<Cms.Site>(sites.size)
        for (site in sites) if (isPreferred(a, site)) ordered.add(site)
        for (site in sites) if (!isPreferred(a, site)) ordered.add(site)
        return ordered
    }

    @JvmStatic
    fun chooseLine(a: MainActivity?, video: Cms.Video?) {
        chooseLine(a, video, null)
    }

    @JvmStatic
    fun chooseLine(a: MainActivity?, video: Cms.Video?, onChanged: Runnable?) {
        val prefs = a?.prefs ?: return
        val lines = video?.lines ?: return
        if (a.isFinishing || a.isDestroyed) return
        val names = Array(lines.size + 1) { "" }
        names[0] = "自动选择"
        val preferred = prefs.getString(Prefs.PREFERRED_LINE, "") ?: ""
        for (i in lines.indices) {
            val name = lines[i]?.name ?: ""
            names[i + 1] = (if (name == preferred) "★ " else "") + name
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("默认播放线路")
            .setItems(names) { _, index ->
                val chosenName = if (index == 0) "" else (lines[index - 1]?.name ?: "")
                prefs.edit().putString(Prefs.PREFERRED_LINE, chosenName).apply()
                if (a.current != null && a.current!!.selection != null) {
                    a.current!!.selection.selected = false
                    a.current!!.selection.line = ""
                }
                a.toast(
                    if (onChanged != null) {
                        "已切换并设为默认播放线路；观看记录仍优先续播"
                    } else {
                        "已保存，下次打开影片时优先选择；观看记录仍优先续播"
                    }
                )
                onChanged?.run()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
