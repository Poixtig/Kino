// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale

/**
 * Distills raw Markdown release notes into deduplicated, categorized Chinese summaries
 * suitable for TV update dialogs, stripping build-artifact and verification noise.
 */
object ReleaseNotesFormatter {
    class Section internal constructor(
        @JvmField val title: String,
        @JvmField val items: List<String>,
    )

    class Summary internal constructor(
        @JvmField val overview: String,
        @JvmField val sections: List<Section>,
        @JvmField val totalItems: Int,
    )

    private enum class Category(val title: String) {
        PLAYBACK("片源与播放"),
        UI("界面与交互"),
        FEATURE("功能与同步"),
        FIX("问题修复与优化"),
        NOTE("注意事项"),
    }

    private val DEDUP_STRIP = Regex("[\\s·•:：,，.。!！?？;；()（）\\[\\]【】「」]")
    private val VERSION_HEADING = Regex("^v?\\d+\\.\\d+\\.\\d+.*")
    private val WHITESPACE_RUN = Regex("\\s+")
    private val MARKDOWN_HEADING = Regex("^#{1,6}\\s+(.+)$")
    private val NUMBERED_BOLD_TOPIC = Regex("^\\d+[.)、]\\s*\\*\\*(.+?)\\*\\*\\s*$")
    private val LIST_ITEM = Regex("^(?:[-*•]|\\d+[.)、])\\s+(.+)$")
    private val MARKDOWN_LINK = Regex("\\[([^\\]\\n]+)\\]\\(([^)\\s]+)\\)")
    private val TECHNICAL_PAREN =
        Regex("[（(][^）)]*(?:`[^`]+`|[A-Za-z_][A-Za-z0-9_./:-]{3,}|SHA-256|MKCOL)[^）)]*[）)]")
    private val META_PREFIX =
        Regex("^(?:发布日期|应用版本|版本代码|构建号|最低系统要求)[：:][^。\\n]*[。.]?\\s*")

    private val FIX_KEYWORDS =
        listOf("报错", "异常", "崩溃", "闪退", "观看历史", "观影记录", "桌面快捷方式", "桌面图标")
    private val PLAYBACK_KEYWORDS =
        listOf(
            "片源", "线路", "网盘", "玩偶", "夸克", "百度", "阿里", "UC",
            "播放", "片头", "片尾", "常显时间", "解码", "直播", "弹幕", "字幕", "插件", "嗅探",
        )
    private val UI_KEYWORDS =
        listOf(
            "界面", "海报", "首页", "筛选", "分类", "窗口", "标题栏", "沉浸式",
            "中文", "安装程序", "安装向导", "闪烁", "加载更多", "导航", "遥控", "设置页",
        )
    private val FEATURE_KEYWORDS =
        listOf("同步", "WebDAV", "局域网", "收藏", "新增", "支持", "引入", "升级")

    @JvmStatic
    fun summarize(rawNotes: String?): Summary {
        if (rawNotes.isNullOrBlank()) return Summary("", ArrayList(), 0)

        val buckets = Category.entries.associateWith { ArrayList<String>() }
        val seenKeys = LinkedHashSet<String>()
        var overview = ""
        var skipping = false
        var inVerification = false
        var pendingTopic = ""

        val lines = rawNotes.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            val headingMatch = MARKDOWN_HEADING.matchEntire(trimmed)
            if (headingMatch != null) {
                val heading = sanitizeInline(headingMatch.groupValues[1])
                pendingTopic = ""
                when {
                    isTopVersionHeading(heading) -> {
                        skipping = false
                        inVerification = false
                    }
                    isBuildArtifactHeading(heading) -> {
                        skipping = true
                        inVerification = false
                    }
                    isVerificationHeading(heading) -> {
                        skipping = true
                        inVerification = true
                    }
                    else -> {
                        skipping = false
                        inVerification = false
                    }
                }
                continue
            }

            val topicMatch = NUMBERED_BOLD_TOPIC.matchEntire(trimmed)
            if (topicMatch != null) {
                if (!skipping) pendingTopic = sanitizeInline(topicMatch.groupValues[1])
                continue
            }

            val bulletMatch = LIST_ITEM.matchEntire(trimmed)
            val body = bulletMatch?.groupValues?.get(1)?.trim() ?: trimmed

            if (isLimitationLine(body)) {
                appendUnique(buckets, seenKeys, Category.NOTE, shortenItem(sanitizeInline(body), 88))
                continue
            }

            if (skipping) {
                if (inVerification && body.contains("已知限制")) {
                    appendUnique(buckets, seenKeys, Category.NOTE, shortenItem(sanitizeInline(body), 88))
                }
                continue
            }

            if (isMetadataNoise(body)) {
                if (overview.isEmpty()) {
                    val extracted = stripLeadingMetaSentences(body)
                    if (extracted.isNotEmpty()) overview = extracted
                }
                continue
            }

            if (bulletMatch == null &&
                overview.isEmpty() &&
                buckets.values.all { it.isEmpty() } &&
                body.startsWith("本次更新")
            ) {
                overview = shortenItem(sanitizeInline(body), 86)
                continue
            }

            var cleaned = sanitizeInline(body)
            if (cleaned.isEmpty() || isMetadataNoise(cleaned)) continue

            if (pendingTopic.isNotEmpty() && !cleaned.startsWith(pendingTopic)) {
                if (!cleaned.contains('：') && !cleaned.contains(':')) {
                    cleaned = "$pendingTopic：$cleaned"
                }
                pendingTopic = ""
            }

            val compact = shortenItem(cleaned, 84)
            if (compact.isEmpty()) continue
            appendUnique(buckets, seenKeys, categorize(compact), compact)
        }

        val sections = ArrayList<Section>()
        var total = 0
        for ((category, items) in buckets) {
            if (items.isNotEmpty()) {
                sections.add(Section(category.title, items))
                total += items.size
            }
        }
        return Summary(overview, sections, total)
    }

    @JvmStatic
    fun formatPlainText(rawNotes: String?): String {
        val summary = summarize(rawNotes)
        if (summary.sections.isEmpty()) {
            return summary.overview.ifEmpty { rawNotes.orEmpty().trim() }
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

        val showHeaders = summary.sections.size > 1 || summary.totalItems >= 3
        summary.sections.forEachIndexed { idx, section ->
            if (showHeaders) {
                sb.append('【').append(section.title).append("】\n")
            }
            for (item in section.items) {
                sb.append("• ").append(item).append('\n')
            }
            if (idx < summary.sections.lastIndex) sb.append('\n')
        }
        return sb.toString().trim()
    }

    private fun appendUnique(
        buckets: Map<Category, MutableList<String>>,
        seen: MutableSet<String>,
        category: Category,
        item: String,
    ) {
        val key = item.lowercase(Locale.ROOT).replace(DEDUP_STRIP, "")
        if (key.isNotEmpty() && seen.add(key)) {
            buckets[category]?.add(item)
        }
    }

    private fun isTopVersionHeading(heading: String): Boolean {
        val lower = heading.lowercase(Locale.ROOT)
        return lower.startsWith("kino") ||
            VERSION_HEADING.matches(lower) ||
            heading == "更新内容" ||
            heading == "核心修复与优化" ||
            lower == "changes"
    }

    private fun isBuildArtifactHeading(heading: String): Boolean {
        val lower = heading.lowercase(Locale.ROOT)
        return heading.contains("包信息") ||
            heading.contains("构建记录") ||
            heading.contains("文件校验") ||
            heading.contains("安装包校验") ||
            lower.contains("checksum") ||
            lower.contains("artifact")
    }

    private fun isVerificationHeading(heading: String): Boolean =
        heading.contains("验证范围") || heading.contains("测试记录") || heading.contains("自动化验证")

    private fun isLimitationLine(line: String): Boolean =
        line.startsWith("已知限制：") || line.startsWith("已知限制:") || line.startsWith("注意事项：")

    private fun isMetadataNoise(line: String): Boolean {
        val lower = line.lowercase(Locale.ROOT)
        return line.startsWith("发布日期：") ||
            line.startsWith("发布日期:") ||
            lower.startsWith("platform:") ||
            lower.startsWith("- platform:") ||
            lower.startsWith("commit:") ||
            lower.startsWith("- commit:") ||
            lower.contains("sha-256") ||
            lower.contains("sha256:") ||
            line.contains("构建提交") ||
            line.contains("对应源码包") ||
            line.startsWith("通过公共内容守卫检查") ||
            (line.startsWith("自动化与") && line.contains("实机验收")) ||
            (line.startsWith("未签名 IPA 支持巨魔") && line.contains("长期可用性承诺"))
    }

    private fun stripLeadingMetaSentences(line: String): String {
        var remaining = line
        while (true) {
            val match = META_PREFIX.find(remaining) ?: break
            remaining = remaining.substring(match.range.last + 1).trim()
        }
        return if (remaining.isEmpty()) "" else shortenItem(sanitizeInline(remaining), 86)
    }

    private fun sanitizeInline(raw: String?): String {
        if (raw == null) return ""
        return raw
            .replace(TECHNICAL_PAREN, "")
            .replace(MARKDOWN_LINK, "$1")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(WHITESPACE_RUN, " ")
            .trim()
    }

    private fun shortenItem(text: String, maxLen: Int): String {
        var result = text.trim()
        if (result.isEmpty()) return ""
        if (result.length <= maxLen) return trimTrailingPunctuation(result)

        val semiIdx = result.indexOf('；')
        if (semiIdx in 14..(maxLen + 8)) result = result.substring(0, semiIdx)

        val periodIdx = result.indexOf('。')
        if (periodIdx in 14..(maxLen + 8)) result = result.substring(0, periodIdx)

        if (result.length > maxLen) {
            val commaIdx = result.lastIndexOf('，', maxLen)
            result =
                if (commaIdx >= maxLen / 2) {
                    result.substring(0, commaIdx)
                } else {
                    result.substring(0, maxLen - 1) + "…"
                }
        }
        return trimTrailingPunctuation(result)
    }

    private fun trimTrailingPunctuation(text: String): String =
        text.trimEnd('。', '；', ';', '，', ',').trim()

    private fun categorize(item: String): Category =
        when {
            isLimitationLine(item) -> Category.NOTE
            item.startsWith("修复") || FIX_KEYWORDS.any { item.contains(it) } -> Category.FIX
            PLAYBACK_KEYWORDS.any { item.contains(it) } -> Category.PLAYBACK
            UI_KEYWORDS.any { item.contains(it) } -> Category.UI
            FEATURE_KEYWORDS.any { item.contains(it) } -> Category.FEATURE
            else -> Category.FIX
        }
}
