// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern

/**
 * Automatically condenses, deduplicates, and categorizes raw Markdown release notes into concise,
 * user-friendly Chinese sections without build-record or checksum clutter.
 */
object ReleaseNotesFormatter {
    private val RX_DEDUP_PUNCT = Pattern.compile("[\\s·•:：,，.。!！?？;；()（）\\[\\]【】「」]")
    private val RX_VERSION_HEADING = Pattern.compile("^v?\\d+\\.\\d+\\.\\d+.*")
    private val RX_WS_RUN = Pattern.compile("\\s+")

    class Section internal constructor(
        @JvmField val title: String,
        @JvmField val items: List<String>,
    )

    class Summary internal constructor(
        @JvmField val overview: String,
        @JvmField val sections: List<Section>,
        @JvmField val totalItems: Int,
    )

    private const val CAT_PLAYBACK = "片源与播放"
    private const val CAT_UI = "界面与交互"
    private const val CAT_FEATURE = "功能与同步"
    private const val CAT_FIX = "问题修复与优化"
    private const val CAT_NOTE = "注意事项"

    private val HEADING_RE = Pattern.compile("^#{1,6}\\s+(.+)$")
    private val NUMBERED_BOLD_RE = Pattern.compile("^\\d+[.)、]\\s*\\*\\*(.+?)\\*\\*\\s*$")
    private val BULLET_RE = Pattern.compile("^(?:[-*•]|\\d+[.)、])\\s+(.+)$")
    private val MD_LINK_RE = Pattern.compile("\\[([^\\]\\n]+)\\]\\(([^)\\s]+)\\)")
    private val TECH_PAREN_RE =
        Pattern.compile(
            "[（(][^）)]*(?:`[^`]+`|[A-Za-z_][A-Za-z0-9_./:-]{3,}|SHA-256|MKCOL)[^）)]*[）)]",
        )
    private val META_SENTENCE_RE =
        Pattern.compile("^(?:发布日期|应用版本|版本代码|构建号|最低系统要求)[：:][^。\\n]*[。.]?\\s*")

    @JvmStatic
    fun summarize(rawNotes: String?): Summary {
        if (rawNotes.isNullOrBlank()) {
            return Summary("", ArrayList(), 0)
        }
        val lines = rawNotes.replace("\r\n", "\n").replace('\r', '\n').split("\n")
        var overview = ""
        var skipSection = false
        var inVerificationSection = false
        var pendingTopic = ""

        val buckets = LinkedHashMap<String, MutableList<String>>()
        buckets[CAT_PLAYBACK] = ArrayList()
        buckets[CAT_UI] = ArrayList()
        buckets[CAT_FEATURE] = ArrayList()
        buckets[CAT_FIX] = ArrayList()
        buckets[CAT_NOTE] = ArrayList()
        val seenKeys = LinkedHashSet<String>()

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val hm = HEADING_RE.matcher(trimmed)
            if (hm.matches()) {
                val h = cleanInline(hm.group(1))
                pendingTopic = ""
                if (isTopVersionHeading(h)) {
                    skipSection = false
                    inVerificationSection = false
                    continue
                }
                if (isBuildArtifactHeading(h)) {
                    skipSection = true
                    inVerificationSection = false
                    continue
                }
                if (isVerificationHeading(h)) {
                    skipSection = true
                    inVerificationSection = true
                    continue
                }
                skipSection = false
                inVerificationSection = false
                continue
            }

            val nbm = NUMBERED_BOLD_RE.matcher(trimmed)
            if (nbm.matches()) {
                if (!skipSection) {
                    pendingTopic = cleanInline(nbm.group(1))
                }
                continue
            }

            val bm = BULLET_RE.matcher(trimmed)
            val content = if (bm.matches()) (bm.group(1) ?: "").trim() else trimmed

            if (isKnownLimitationLine(content)) {
                val item = condenseItem(cleanInline(content), 88)
                addUnique(buckets, seenKeys, CAT_NOTE, item)
                continue
            }

            if (skipSection) {
                if (inVerificationSection && content.contains("已知限制")) {
                    addUnique(buckets, seenKeys, CAT_NOTE, condenseItem(cleanInline(content), 88))
                }
                continue
            }

            if (isNoiseMetadataLine(content)) {
                val extracted = extractOverviewFromMetaLine(content)
                if (extracted.isNotEmpty() && overview.isEmpty()) {
                    overview = extracted
                }
                continue
            }

            if (!bm.matches() &&
                overview.isEmpty() &&
                bucketsTotal(buckets) == 0 &&
                content.startsWith("本次更新")
            ) {
                overview = condenseItem(cleanInline(content), 86)
                continue
            }

            var cleaned = cleanInline(content)
            if (cleaned.isEmpty() || isNoiseMetadataLine(cleaned)) continue

            if (pendingTopic.isNotEmpty() && !cleaned.startsWith(pendingTopic)) {
                if (!cleaned.contains("：") && !cleaned.contains(":")) {
                    cleaned = "$pendingTopic：$cleaned"
                }
                pendingTopic = ""
            }

            val condensed = condenseItem(cleaned, 84)
            if (condensed.isEmpty()) continue
            val category = classify(condensed)
            addUnique(buckets, seenKeys, category, condensed)
        }

        val sections = ArrayList<Section>()
        var total = 0
        for ((title, items) in buckets) {
            if (items.isNotEmpty()) {
                sections.add(Section(title, items))
                total += items.size
            }
        }
        return Summary(overview, sections, total)
    }

    @JvmStatic
    fun formatPlainText(rawNotes: String?): String {
        val summary = summarize(rawNotes)
        if (summary.sections.isEmpty()) {
            return if (summary.overview.isEmpty()) (rawNotes ?: "").trim() else summary.overview
        }
        if (summary.totalItems == 1 && summary.overview.isEmpty()) {
            return "• ${summary.sections[0].items[0]}"
        }
        val sb = StringBuilder()
        if (summary.overview.isNotEmpty()) {
            sb.append(summary.overview).append("\n\n")
        } else if (summary.totalItems >= 2) {
            sb.append("本次升级共归纳 ").append(summary.totalItems).append(" 项重点改进：\n\n")
        }
        for (i in summary.sections.indices) {
            val sec = summary.sections[i]
            if (summary.sections.size > 1 || summary.totalItems >= 3) {
                sb.append("【").append(sec.title).append("】\n")
            }
            for (item in sec.items) {
                sb.append("• ").append(item).append("\n")
            }
            if (i + 1 < summary.sections.size) {
                sb.append("\n")
            }
        }
        return sb.toString().trim()
    }

    private fun bucketsTotal(buckets: Map<String, List<String>>): Int {
        var sum = 0
        for (list in buckets.values) sum += list.size
        return sum
    }

    private fun addUnique(
        buckets: Map<String, MutableList<String>>,
        seen: MutableSet<String>,
        cat: String,
        item: String,
    ) {
        val norm = RX_DEDUP_PUNCT.matcher(item.lowercase(Locale.ROOT)).replaceAll("")
        if (norm.isEmpty() || !seen.add(norm)) return
        buckets[cat]?.add(item)
    }

    private fun isTopVersionHeading(h: String): Boolean {
        val lower = h.lowercase(Locale.ROOT)
        return lower.startsWith("marco movie") ||
            lower.startsWith("kino") ||
            RX_VERSION_HEADING.matcher(lower).matches() ||
            h == "更新内容" ||
            h == "核心修复与优化" ||
            lower == "changes"
    }

    private fun isBuildArtifactHeading(h: String): Boolean {
        val lower = h.lowercase(Locale.ROOT)
        return h.contains("包信息") ||
            h.contains("构建记录") ||
            h.contains("文件校验") ||
            h.contains("安装包校验") ||
            lower.contains("checksum") ||
            lower.contains("artifact")
    }

    private fun isVerificationHeading(h: String): Boolean =
        h.contains("验证范围") || h.contains("测试记录") || h.contains("自动化验证")

    private fun isKnownLimitationLine(line: String): Boolean =
        line.startsWith("已知限制：") || line.startsWith("已知限制:") || line.startsWith("注意事项：")

    private fun isNoiseMetadataLine(line: String): Boolean {
        val lower = line.lowercase(Locale.ROOT)
        if (line.startsWith("发布日期：") || line.startsWith("发布日期:")) return true
        if (lower.startsWith("platform:") || lower.startsWith("- platform:")) return true
        if (lower.startsWith("commit:") || lower.startsWith("- commit:")) return true
        if (lower.contains("sha-256") || lower.contains("sha256:")) return true
        if (line.contains("构建提交") || line.contains("对应源码包")) return true
        if (line.startsWith("通过公共内容守卫检查")) return true
        if (line.startsWith("自动化与") && line.contains("实机验收")) return true
        if (line.startsWith("未签名 IPA 支持巨魔") && line.contains("长期可用性承诺")) return true
        return false
    }

    private fun extractOverviewFromMetaLine(line: String): String {
        var rest = line
        while (true) {
            val m = META_SENTENCE_RE.matcher(rest)
            if (m.find()) {
                rest = rest.substring(m.end()).trim()
            } else {
                break
            }
        }
        if (rest.isEmpty()) return ""
        return condenseItem(cleanInline(rest), 86)
    }

    private fun cleanInline(raw: String?): String {
        if (raw == null) return ""
        var s = TECH_PAREN_RE.matcher(raw).replaceAll("")
        s = MD_LINK_RE.matcher(s).replaceAll("$1")
        s = s.replace("**", "").replace("__", "").replace("`", "")
        s = RX_WS_RUN.matcher(s).replaceAll(" ").trim()
        return s
    }

    private fun condenseItem(cleaned: String, maxLen: Int): String {
        var s = cleaned.trim()
        if (s.isEmpty()) return ""
        if (s.length <= maxLen) {
            return stripTrailingPunctuation(s)
        }
        val semi = s.indexOf('；')
        if (semi in 14..(maxLen + 8)) {
            s = s.substring(0, semi)
        }
        val period = s.indexOf('。')
        if (period in 14..(maxLen + 8)) {
            s = s.substring(0, period)
        }
        if (s.length > maxLen) {
            val comma = s.lastIndexOf('，', maxLen)
            s = if (comma >= maxLen / 2) {
                s.substring(0, comma)
            } else {
                s.substring(0, maxLen - 1) + "…"
            }
        }
        return stripTrailingPunctuation(s)
    }

    private fun stripTrailingPunctuation(s: String): String {
        var end = s.length
        while (end > 0) {
            val c = s[end - 1]
            if (c == '。' || c == '；' || c == ';' || c == '，' || c == ',') {
                end--
            } else {
                break
            }
        }
        return s.substring(0, end).trim()
    }

    private fun classify(item: String): String {
        if (isKnownLimitationLine(item)) return CAT_NOTE
        if (item.startsWith("修复") ||
            containsAny(item, "报错", "异常", "崩溃", "闪退", "观看历史", "观影记录", "桌面快捷方式", "桌面图标")
        ) {
            return CAT_FIX
        }
        if (containsAny(
                item,
                "片源",
                "线路",
                "网盘",
                "玩偶",
                "夸克",
                "百度",
                "阿里",
                "UC",
                "播放",
                "片头",
                "片尾",
                "常显时间",
                "解码",
                "直播",
                "弹幕",
                "字幕",
                "插件",
                "嗅探",
            )
        ) {
            return CAT_PLAYBACK
        }
        if (containsAny(
                item,
                "界面",
                "海报",
                "首页",
                "筛选",
                "分类",
                "窗口",
                "标题栏",
                "沉浸式",
                "中文",
                "安装程序",
                "安装向导",
                "闪烁",
                "加载更多",
                "导航",
                "遥控",
                "设置页",
            )
        ) {
            return CAT_UI
        }
        if (containsAny(item, "同步", "WebDAV", "局域网", "收藏", "新增", "支持", "引入", "升级")) {
            return CAT_FEATURE
        }
        return CAT_FIX
    }

    private fun containsAny(text: String, vararg keywords: String): Boolean {
        for (kw in keywords) {
            if (text.contains(kw)) return true
        }
        return false
    }
}
