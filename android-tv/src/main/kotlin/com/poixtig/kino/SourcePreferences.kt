// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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

    private fun parsePrimaryIdentities(raw: String?): MutableList<String> {
        val out = ArrayList<String>()
        if (raw.isNullOrBlank()) return out
        val seen = HashSet<String>()
        for (entry in raw.split("\u001E")) {
            val trimmed = entry.trim()
            if (trimmed.isNotEmpty() && seen.add(trimmed)) {
                out.add(trimmed)
            }
        }
        return out
    }

    @JvmStatic
    fun getPrimaryIdentities(a: MainActivity?): List<String> {
        val prefs = a?.prefs ?: return emptyList()
        val list = parsePrimaryIdentities(prefs.getString(Prefs.PRIMARY_SOURCES, ""))
        val legacy = prefs.getString(Prefs.PREFERRED_SITE, "")?.trim().orEmpty()
        if (legacy.isNotEmpty() && !list.contains(legacy)) {
            list.add(0, legacy)
        }
        return list
    }

    @JvmStatic
    fun isPrimary(a: MainActivity?, site: Cms.Site?): Boolean {
        if (a == null || site == null) return false
        val id = identity(site)
        val alt = "${site.key}\n${site.api}"
        for (entry in getPrimaryIdentities(a)) {
            if (entry == id || entry == alt) return true
        }
        return false
    }

    @JvmStatic
    fun primaryRank(a: MainActivity?, site: Cms.Site?): Int {
        if (a == null || site == null) return Int.MAX_VALUE
        val id = identity(site)
        val alt = "${site.key}\n${site.api}"
        val primaries = getPrimaryIdentities(a)
        for (i in primaries.indices) {
            if (primaries[i] == id || primaries[i] == alt) return i
        }
        return Int.MAX_VALUE
    }

    @JvmStatic
    fun togglePrimary(a: MainActivity?, site: Cms.Site?): Boolean {
        val prefs = a?.prefs ?: return false
        if (site == null) return false
        val id = identity(site)
        val alt = "${site.key}\n${site.api}"
        val list = ArrayList(getPrimaryIdentities(a))
        var removed = false
        val it = list.iterator()
        while (it.hasNext()) {
            val cur = it.next()
            if (cur == id || cur == alt) {
                it.remove()
                removed = true
            }
        }
        val nowPrimary = !removed
        if (nowPrimary) {
            list.add(0, id)
        }
        val ed = prefs.edit()
        ed.putString(Prefs.PRIMARY_SOURCES, list.joinToString("\u001E"))
        ed.putString(Prefs.PREFERRED_SITE, list.firstOrNull().orEmpty())
        if (nowPrimary && !site.key.isNullOrBlank()) {
            ed.putString(Prefs.SELECTED_SITE, site.key)
        }
        ed.apply()
        return nowPrimary
    }

    @JvmStatic
    fun addPrimarySources(a: MainActivity?, sites: List<Cms.Site>): Int {
        val prefs = a?.prefs ?: return 0
        if (sites.isEmpty()) return 0
        val list = ArrayList(getPrimaryIdentities(a))
        var addedOrMoved = 0
        // Iterate in reverse so the first selected site lands at index 0 (★ 主源1).
        for (i in sites.size - 1 downTo 0) {
            val site = sites[i]
            val id = identity(site)
            if (id.isBlank()) continue
            val alt = "${site.key}\n${site.api}"
            val it = list.iterator()
            while (it.hasNext()) {
                val cur = it.next()
                if (cur == id || cur == alt) it.remove()
            }
            list.add(0, id)
            addedOrMoved++
        }
        if (addedOrMoved == 0) return 0
        val ed = prefs.edit()
        ed.putString(Prefs.PRIMARY_SOURCES, list.joinToString("\u001E"))
        ed.putString(Prefs.PREFERRED_SITE, list.firstOrNull().orEmpty())
        ed.apply()
        return addedOrMoved
    }

    @JvmStatic
    fun clearPrimarySources(a: MainActivity?): Int {
        val prefs = a?.prefs ?: return 0
        val count = getPrimaryIdentities(a).size
        prefs.edit()
            .putString(Prefs.PRIMARY_SOURCES, "")
            .putString(Prefs.PREFERRED_SITE, "")
            .apply()
        return count
    }

    @JvmStatic
    fun isPreferred(a: MainActivity?, site: Cms.Site?): Boolean = isPrimary(a, site)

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
        names[0] = "清空全部主源（跟随上次选择）"
        for (i in sites.indices) {
            val rank = primaryRank(a, sites[i])
            val prefix = if (rank != Int.MAX_VALUE) "★ 主源${rank + 1} · " else "☆ "
            names[i + 1] = prefix + SourceDisplayName.format(a, sites[i].name)
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("设置优先主源（支持多选，点击切换 ★）")
            .setItems(names) { _, index ->
                if (index == 0) {
                    prefs.edit()
                        .putString(Prefs.PRIMARY_SOURCES, "")
                        .putString(Prefs.PREFERRED_SITE, "")
                        .apply()
                    a.toast("已清空全部优先主源")
                } else {
                    val chosen = sites[index - 1]
                    val added = togglePrimary(a, chosen)
                    val label = SourceDisplayName.format(a, chosen.name)
                    a.toast(
                        if (added) {
                            "已将「$label」设为优先主源（热门与搜源将最先匹配）"
                        } else {
                            "已取消「$label」的优先主源"
                        },
                    )
                }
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
        val primary = ArrayList<Cms.Site>()
        val rest = ArrayList<Cms.Site>(sites.size)
        for (site in sites) {
            if (isPrimary(a, site)) primary.add(site) else rest.add(site)
        }
        primary.sortWith { x, y -> primaryRank(a, x).compareTo(primaryRank(a, y)) }
        val ordered = ArrayList<Cms.Site>(sites.size)
        ordered.addAll(primary)
        ordered.addAll(rest)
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
                a.current?.selection?.let { sel ->
                    sel.selected = false
                    sel.line = ""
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
