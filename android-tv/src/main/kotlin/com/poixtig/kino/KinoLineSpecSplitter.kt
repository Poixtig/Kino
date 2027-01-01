// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.ln

/**
 * Losslessly splits mixed-spec or multi-version playback lines into separate selectable line
 * windows (highest spec first, overflow variants into `(版本2)` / `(版本3)` instead of dropping
 * any episode) and canonically sorts multi-season / out-of-order episodes from Season 1 Episode 1
 * to the latest season & episode whenever explicit season/episode labels exist.
 */
internal object KinoLineSpecSplitter {

    private val RX_4K = Pattern.compile("(?<![a-z0-9])(?:4k|2160p|uhd|3840x2160)(?![a-z0-9])")
    private val RX_2K = Pattern.compile("(?<![a-z0-9])(?:2k|1440p|2560x1440)(?![a-z0-9])")
    private val RX_1080 = Pattern.compile("(?<![a-z0-9])(?:1080p|1080i|fhd|1920x1080)(?![a-z0-9])")
    private val RX_720 = Pattern.compile("(?<![a-z0-9])(?:720p|1280x720)(?![a-z0-9])")
    private val RX_REMUX = Pattern.compile("(?<![a-z0-9])(?:remux|bdmv)(?![a-z0-9])|原盘|\\.iso(?:$|[^a-z0-9])")
    private val RX_DV = Pattern.compile("(?<![a-z0-9])(?:dv|dovi|dolby\\s*vision)(?![a-z0-9])|杜比视界")
    private val RX_HDR = Pattern.compile("(?<![a-z0-9])(?:hdr10\\+?|hdr)(?![a-z0-9])|臻彩")
    private val RX_60FPS = Pattern.compile("(?<![a-z0-9])(?:60fps|60hz|120fps)(?![a-z0-9])|高帧|60帧")
    private val RX_ATMOS_HD_AUDIO = Pattern.compile("(?<![a-z0-9])(?:atmos|truehd|dts[-.]?hd)(?![a-z0-9])|杜比全景声")
    private val RX_HEVC = Pattern.compile("(?<![a-z0-9])(?:hevc|h\\.?265|x265|10bit)(?![a-z0-9])")
    private val RX_SIZE = Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*(gb|g|mb|m)(?![a-z0-9])")

    private val RX_SPECIAL = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])(?:s00e\\d+|sp\\d*|ova\\d*|oad\\d*|special|extra|ncop|nced|pv\\d*|cm\\d*)(?![a-z0-9])|番外|特别篇|彩蛋|花絮|预告|先导|特辑",
    )
    private val RX_SXXEXX = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])(?:s|season\\s*)0*(\\d{1,2})[\\s._-]*(?:episode|ep|e)\\.?\\s*0*(\\d{1,4})(?![0-9])",
    )
    private val RX_NXNN = Pattern.compile("(?<![0-9a-zA-Z])0*(\\d{1,2})[xX]0*(\\d{1,4})(?![0-9pPkK])")
    private val RX_SEASON_NUM = Pattern.compile(
        "(?i)第\\s*0*(\\d{1,2})\\s*[季部]|(?:^|[^a-z0-9])(?:season|part)\\s*0*(\\d{1,2})(?![0-9])|(?:^|[^a-z0-9])s0*(\\d{1,2})(?![0-9a-z])",
    )
    private val RX_SEASON_ZH = Pattern.compile("第\\s*([一二三四五六七八九十两兩]{1,3})\\s*[季部]")
    private val RX_EP_NUM_ZH = Pattern.compile("第\\s*0*(\\d{1,4})\\s*[集话話期]")
    private val RX_EP_CHAR_ZH = Pattern.compile("第\\s*([一二三四五六七八九十百零两兩]{1,5})\\s*[集话話期]")
    private val RX_EP_EN = Pattern.compile("(?i)(?:^|[^a-z0-9])(?:episode|ep|e)\\.?\\s*0*(\\d{1,4})(?![0-9])")
    private val RX_STRIP_TECH = Pattern.compile(
        "(?i)(?:4k|2k|2160p|1440p|1080p|1080i|720p|480p|3840x2160|2560x1440|1920x1080|1280x720|60fps|120fps|60hz|h\\.?265|h\\.?264|x265|x264|10bit|8bit|hdr10\\+?|\\d+(?:\\.\\d+)?\\s*(?:gb|mb|g|m))(?![a-z0-9])",
    )
    private val RX_YEAR = Pattern.compile("(?<![0-9])(?:19\\d{2}|20\\d{2})(?![0-9])")
    private val RX_BARE_START = Pattern.compile("^\\s*0*(\\d{1,4})(?:$|\\s|[^0-9pPkKxX.]|\\.(?![0-9]))")
    private val RX_SEP_NUM = Pattern.compile("(?:[\\s._\\-/\\[【(第]|^)\\s*0*(\\d{1,4})(?:\\s*(?:\\.[a-z0-9]{2,4}|[\\]\\)）】\\s._\\-]|$))")

    private data class SpecInfo(
        val bucket: String,
        val bucketRank: Int,
        val intraScore: Int,
    )

    private data class OrderInfo(
        val season: Int, // -1 if unspecified
        val episode: Int, // -1 if unspecified
        val subPart: Int, // 0 default, 1 上, 2 中, 3 下
        val isSpecial: Boolean,
        val epKey: String,
        val isNumbered: Boolean,
    )

    private data class ClassifiedEpisode(
        val originalIndex: Int,
        val episode: Cms.Episode,
        val order: OrderInfo,
        val spec: SpecInfo,
    )

    private fun parseChineseInt(raw: String?): Int {
        if (raw.isNullOrEmpty()) return -1
        var total = 0
        var current = 0
        var seenAny = false
        for (i in raw.indices) {
            val ch = raw[i]
            val digit = when (ch) {
                '零' -> 0
                '一' -> 1
                '二', '两', '兩' -> 2
                '三' -> 3
                '四' -> 4
                '五' -> 5
                '六' -> 6
                '七' -> 7
                '八' -> 8
                '九' -> 9
                else -> -1
            }
            if (digit >= 0) {
                current = digit
                seenAny = true
            } else if (ch == '十') {
                total += (if (current == 0) 1 else current) * 10
                current = 0
                seenAny = true
            } else if (ch == '百') {
                total += (if (current == 0) 1 else current) * 100
                current = 0
                seenAny = true
            } else {
                return -1
            }
        }
        if (!seenAny) return -1
        val result = total + current
        return if (result > 0) result else -1
    }

    private fun classifySpec(ep: Cms.Episode): SpecInfo {
        val raw = ep.name.trim()
        val lower = raw.lowercase(Locale.ROOT)
        val has4k = RX_4K.matcher(lower).find()
        val has2k = !has4k && RX_2K.matcher(lower).find()
        val has1080 = !has4k && !has2k && (RX_1080.matcher(lower).find() || lower.contains("蓝光") || lower.contains("bluray") || lower.contains("bdrip"))
        val has720 = !has4k && !has2k && !has1080 && RX_720.matcher(lower).find()
        val hasRemux = RX_REMUX.matcher(lower).find()
        val hasDv = RX_DV.matcher(lower).find()
        val hasHdr = RX_HDR.matcher(lower).find()
        val has60fps = RX_60FPS.matcher(lower).find()

        val bucket: String
        val bucketRank: Int
        when {
            has4k && hasRemux -> {
                bucket = "4K原盘"
                bucketRank = 550
            }
            has4k && hasDv -> {
                bucket = "4K杜比视界"
                bucketRank = 500
            }
            has4k && hasHdr -> {
                bucket = "4K HDR"
                bucketRank = 460
            }
            has4k && has60fps -> {
                bucket = "4K高帧"
                bucketRank = 430
            }
            has4k -> {
                bucket = "4K"
                bucketRank = 400
            }
            !has2k && !has1080 && !has720 && hasRemux -> {
                bucket = "原盘"
                bucketRank = 480
            }
            !has2k && !has1080 && !has720 && hasDv -> {
                bucket = "杜比视界"
                bucketRank = 440
            }
            !has2k && !has1080 && !has720 && hasHdr -> {
                bucket = "HDR"
                bucketRank = 350
            }
            has2k -> {
                bucket = "2K"
                bucketRank = 300
            }
            has1080 && has60fps -> {
                bucket = "1080P高帧"
                bucketRank = 230
            }
            has1080 -> {
                bucket = "1080P"
                bucketRank = 200
            }
            has720 -> {
                bucket = "720P"
                bucketRank = 100
            }
            else -> {
                bucket = ""
                bucketRank = 0
            }
        }

        var intra = 0
        if (hasRemux) intra += 40
        if (hasDv) intra += 25
        if (hasHdr) intra += 20
        if (has60fps) intra += 15
        if (RX_ATMOS_HD_AUDIO.matcher(lower).find()) intra += 12
        if (RX_HEVC.matcher(lower).find()) intra += 10
        val sizeM = RX_SIZE.matcher(lower)
        if (sizeM.find()) {
            val num = sizeM.group(1)?.toDoubleOrNull() ?: 0.0
            val unit = sizeM.group(2).orEmpty()
            val mb = if (unit.startsWith("g")) num * 1024.0 else num
            if (mb > 10.0) {
                intra += (ln(mb) * 2.0).toInt().coerceIn(1, 20)
            }
        }
        return SpecInfo(bucket, bucketRank, intra)
    }

    private fun extractSubPart(raw: String): Int {
        if (raw.contains("上集") || raw.endsWith("上") || raw.contains("集上")) return 1
        if (raw.contains("中集") || raw.endsWith("中") || raw.contains("集中")) return 2
        if (raw.contains("下集") || raw.endsWith("下") || raw.contains("集下")) return 3
        return 0
    }

    private fun extractOrderInfo(ep: Cms.Episode, originalIndex: Int): OrderInfo {
        val raw = ep.name.trim()
        if (raw.isEmpty()) {
            return OrderInfo(-1, -1, 0, false, "", false)
        }
        val isSpecial = RX_SPECIAL.matcher(raw).find()
        val subPart = extractSubPart(raw)

        // 1. Explicit SxxExx / Season X Episode Y
        val mSxE = RX_SXXEXX.matcher(raw)
        if (mSxE.find()) {
            val s = mSxE.group(1)?.toIntOrNull() ?: -1
            val e = mSxE.group(2)?.toIntOrNull() ?: -1
            if (s > 0 && e > 0) {
                val key = if (isSpecial) "SP:$originalIndex" else "S${s}E$e"
                return OrderInfo(s, e, subPart, isSpecial, key, !isSpecial)
            }
            if (s == 0 && e > 0) {
                return OrderInfo(0, e, subPart, true, "SP:$originalIndex", false)
            }
        }

        // 2. Explicit 1x02 / 02x15
        val mNxN = RX_NXNN.matcher(raw)
        if (mNxN.find()) {
            val s = mNxN.group(1)?.toIntOrNull() ?: -1
            val e = mNxN.group(2)?.toIntOrNull() ?: -1
            if (s in 1..99 && e in 1..1999) {
                val key = if (isSpecial) "SP:$originalIndex" else "S${s}E$e"
                return OrderInfo(s, e, subPart, isSpecial, key, !isSpecial)
            }
        }

        // 3. Separate season tag (Arabic or Chinese)
        var season = -1
        var afterSeason = raw
        val mSNum = RX_SEASON_NUM.matcher(raw)
        if (mSNum.find()) {
            val sVal = (mSNum.group(1) ?: mSNum.group(2) ?: mSNum.group(3))?.toIntOrNull() ?: -1
            if (sVal in 1..99) {
                season = sVal
                afterSeason = raw.substring(mSNum.end())
            }
        } else {
            val mSZh = RX_SEASON_ZH.matcher(raw)
            if (mSZh.find()) {
                val sVal = parseChineseInt(mSZh.group(1))
                if (sVal in 1..99) {
                    season = sVal
                    afterSeason = raw.substring(mSZh.end())
                }
            }
        }

        // 4. Episode number (Arabic Chinese, Chinese numerals, EN EP/E, or cleaned fallback)
        var episode = -1
        val mEpZh = RX_EP_NUM_ZH.matcher(raw)
        if (mEpZh.find()) {
            val eVal = mEpZh.group(1)?.toIntOrNull() ?: -1
            if (eVal in 1..1999) episode = eVal
        }
        if (episode < 0) {
            val mEpCharZh = RX_EP_CHAR_ZH.matcher(raw)
            if (mEpCharZh.find()) {
                val eVal = parseChineseInt(mEpCharZh.group(1))
                if (eVal in 1..1999) episode = eVal
            }
        }
        if (episode < 0) {
            val mEpEn = RX_EP_EN.matcher(raw)
            if (mEpEn.find()) {
                val eVal = mEpEn.group(1)?.toIntOrNull() ?: -1
                if (eVal in 1..1999) episode = eVal
            }
        }
        if (episode < 0) {
            val cleanedForBare = RX_YEAR.matcher(RX_STRIP_TECH.matcher(afterSeason).replaceAll(" ")).replaceAll(" ")
            if (season > 0) {
                val mSep = RX_SEP_NUM.matcher(cleanedForBare)
                if (mSep.find()) {
                    val eVal = mSep.group(1)?.toIntOrNull() ?: -1
                    if (eVal in 1..1999) episode = eVal
                }
            } else {
                val mBare = RX_BARE_START.matcher(cleanedForBare)
                if (mBare.find()) {
                    val eVal = mBare.group(1)?.toIntOrNull() ?: -1
                    if (eVal in 1..1900) episode = eVal
                }
            }
        }

        if (isSpecial) {
            return OrderInfo(season, episode, subPart, true, "SP:$originalIndex", false)
        }
        if (episode > 0) {
            val key = if (season > 0) "S${season}E$episode" else "E$episode"
            return OrderInfo(season, episode, subPart, false, key, true)
        }
        return OrderInfo(season, -1, subPart, false, "MOVIE", false)
    }

    @JvmStatic
    fun splitMixedSpecLines(video: Cms.Video?) {
        if (video == null || video.lines.isEmpty()) return
        val rebuilt = ArrayList<Cms.Line>(video.lines.size)
        var changed = false
        for (line in video.lines) {
            val split = splitSingleLine(line)
            if (split.size != 1 || split[0] !== line) {
                changed = true
            }
            rebuilt.addAll(split)
        }
        if (changed) {
            video.lines.clear()
            video.lines.addAll(rebuilt)
        }
    }

    @JvmStatic
    fun splitSingleLine(line: Cms.Line?): List<Cms.Line> {
        if (line == null || line.episodes.size < 2) {
            return if (line == null) emptyList() else listOf(line)
        }
        val classified = ArrayList<ClassifiedEpisode>(line.episodes.size)
        val buckets = LinkedHashMap<String, MutableList<ClassifiedEpisode>>()
        val bucketRanks = HashMap<String, Int>()
        val epKeyToBuckets = HashMap<String, HashSet<String>>()
        val numberedKeyCounts = HashMap<String, Int>()

        for (i in line.episodes.indices) {
            val ep = line.episodes[i]
            val spec = classifySpec(ep)
            val order = extractOrderInfo(ep, i)
            val item = ClassifiedEpisode(i, ep, order, spec)
            classified.add(item)

            if (order.isNumbered && order.epKey.isNotEmpty()) {
                numberedKeyCounts[order.epKey] = (numberedKeyCounts[order.epKey] ?: 0) + 1
            }

            if (spec.bucket.isNotEmpty()) {
                var list = buckets[spec.bucket]
                if (list == null) {
                    list = ArrayList()
                    buckets[spec.bucket] = list
                }
                list.add(item)
                bucketRanks[spec.bucket] = spec.bucketRank
                if (order.epKey.isNotEmpty() && !order.isSpecial) {
                    var set = epKeyToBuckets[order.epKey]
                    if (set == null) {
                        set = HashSet()
                        epKeyToBuckets[order.epKey] = set
                    }
                    set.add(spec.bucket)
                }
            }
        }

        // Condition 1: >= 2 distinct spec buckets with at least one overlapping non-special episode
        var hasMultiSpecOverlap = false
        if (buckets.size >= 2) {
            for (set in epKeyToBuckets.values) {
                if (set.size >= 2) {
                    hasMultiSpecOverlap = true
                    break
                }
            }
        }

        // Condition 2: Single-spec / untagged line with >= 2 distinct numbered episodes duplicated
        var duplicateNumberedKeys = 0
        for (cnt in numberedKeyCounts.values) {
            if (cnt >= 2) duplicateNumberedKeys++
        }
        val hasSameSpecMultiVersion = !hasMultiSpecOverlap && duplicateNumberedKeys >= 2

        val baseName = line.name.trim().ifEmpty { "默认线路" }

        if (!hasMultiSpecOverlap && !hasSameSpecMultiVersion) {
            val sorted = sortClassifiedItems(classified)
            if (isSameOrder(classified, sorted)) {
                return listOf(line)
            }
            val reordered = Cms.Line()
            reordered.name = line.name
            for (item in sorted) {
                reordered.episodes.add(item.episode)
            }
            return listOf(reordered)
        }

        val out = ArrayList<Cms.Line>()

        if (hasMultiSpecOverlap) {
            val sortedBuckets = ArrayList(buckets.keys)
            sortedBuckets.sortWith { a, b ->
                val ra = bucketRanks[a] ?: 0
                val rb = bucketRanks[b] ?: 0
                rb.compareTo(ra)
            }
            for (bucket in sortedBuckets) {
                val items = buckets[bucket] ?: continue
                appendLosslessTierLines(
                    out = out,
                    windowBaseName = formatSpecLineName(baseName, bucket),
                    items = items,
                )
            }
            // Losslessly preserve ALL untagged episodes in their own window(s) — never drop any
            val untagged = ArrayList<ClassifiedEpisode>()
            for (item in classified) {
                if (item.spec.bucket.isEmpty()) {
                    untagged.add(item)
                }
            }
            if (untagged.isNotEmpty()) {
                appendLosslessTierLines(
                    out = out,
                    windowBaseName = "$baseName · 其他",
                    items = untagged,
                )
            }
        } else {
            // Same-spec multi-version split (e.g., two 1080P releases of EP01..EP20 in one share)
            appendLosslessTierLines(
                out = out,
                windowBaseName = baseName,
                items = classified,
            )
        }

        return if (out.isEmpty()) listOf(line) else out
    }

    /**
     * Splits [items] into 1 or more lossless windows so every episode is preserved.
     * Window 1 holds the highest `intraScore` variant of each episode key; Window 2 (`版本2`)
     * holds the 2nd-highest variant, and so on. Each window is chronologically sorted.
     */
    private fun appendLosslessTierLines(
        out: MutableList<Cms.Line>,
        windowBaseName: String,
        items: List<ClassifiedEpisode>,
    ) {
        if (items.isEmpty()) return
        val groupedByKey = LinkedHashMap<String, MutableList<ClassifiedEpisode>>()
        val ungrouped = ArrayList<ClassifiedEpisode>()
        var maxTierCount = 1

        for (item in items) {
            val key = item.order.epKey
            if (key.isEmpty() || item.order.isSpecial) {
                ungrouped.add(item)
            } else {
                var list = groupedByKey[key]
                if (list == null) {
                    list = ArrayList()
                    groupedByKey[key] = list
                }
                list.add(item)
                if (list.size > maxTierCount) {
                    maxTierCount = list.size
                }
            }
        }

        // Rank variants per key by intraScore DESC (stable on originalIndex ASC)
        for (variants in groupedByKey.values) {
            if (variants.size > 1) {
                variants.sortWith { a, b ->
                    val cmp = b.spec.intraScore.compareTo(a.spec.intraScore)
                    if (cmp != 0) cmp else a.originalIndex.compareTo(b.originalIndex)
                }
            }
        }

        val tiers = ArrayList<MutableList<ClassifiedEpisode>>(maxTierCount)
        for (t in 0 until maxTierCount) {
            tiers.add(ArrayList())
        }
        for (variants in groupedByKey.values) {
            for (idx in variants.indices) {
                tiers[idx].add(variants[idx])
            }
        }
        // Keep ungrouped/special items in Window 1 so they are never orphaned
        tiers[0].addAll(ungrouped)

        for (t in tiers.indices) {
            val bucketItems = tiers[t]
            if (bucketItems.isEmpty()) continue
            val sorted = sortClassifiedItems(bucketItems)
            val subLine = Cms.Line()
            subLine.name = if (t == 0) windowBaseName else "$windowBaseName (版本${t + 1})"
            for (item in sorted) {
                subLine.episodes.add(item.episode)
            }
            out.add(subLine)
        }
    }

    /**
     * Sorts episodes chronologically from Season 1 Episode 1 to the latest season & episode
     * whenever at least 2 episodes (and >= 50% of the line) carry explicit episode numbers.
     * Specials and unnumbered items are placed after regular episodes in their original order.
     */
    private fun sortClassifiedItems(items: List<ClassifiedEpisode>): List<ClassifiedEpisode> {
        if (items.size < 2) return items
        var numberedCount = 0
        var minExplicitSeason = Int.MAX_VALUE
        val distinctSeasons = HashSet<Int>()

        for (item in items) {
            if (item.order.isNumbered) {
                numberedCount++
                if (item.order.season > 0) {
                    distinctSeasons.add(item.order.season)
                    if (item.order.season < minExplicitSeason) {
                        minExplicitSeason = item.order.season
                    }
                }
            }
        }

        if (numberedCount < 2 || numberedCount * 2 < items.size) {
            val byOrig = ArrayList(items)
            byOrig.sortWith { a, b -> a.originalIndex.compareTo(b.originalIndex) }
            return byOrig
        }

        val hasMultiSeason = distinctSeasons.size >= 2 || (distinctSeasons.size == 1 && minExplicitSeason >= 2)
        val inferUntaggedAsSeasonOne = hasMultiSeason && minExplicitSeason >= 2

        val sorted = ArrayList(items)
        sorted.sortWith { a, b ->
            val aReg = a.order.isNumbered
            val bReg = b.order.isNumbered
            if (aReg != bReg) {
                return@sortWith if (aReg) -1 else 1
            }
            if (!aReg) {
                return@sortWith a.originalIndex.compareTo(b.originalIndex)
            }
            if (hasMultiSeason) {
                val sa = effectiveSeason(a.order.season, inferUntaggedAsSeasonOne)
                val sb = effectiveSeason(b.order.season, inferUntaggedAsSeasonOne)
                if (sa != sb) return@sortWith sa.compareTo(sb)
            }
            val epCmp = a.order.episode.compareTo(b.order.episode)
            if (epCmp != 0) return@sortWith epCmp
            val subCmp = a.order.subPart.compareTo(b.order.subPart)
            if (subCmp != 0) return@sortWith subCmp
            a.originalIndex.compareTo(b.originalIndex)
        }
        return sorted
    }

    private fun effectiveSeason(season: Int, inferUntaggedAsSeasonOne: Boolean): Int {
        if (season > 0) return season
        return if (inferUntaggedAsSeasonOne) 1 else Int.MAX_VALUE - 1
    }

    private fun isSameOrder(
        original: List<ClassifiedEpisode>,
        sorted: List<ClassifiedEpisode>,
    ): Boolean {
        if (original.size != sorted.size) return false
        for (i in original.indices) {
            if (original[i].originalIndex != sorted[i].originalIndex) return false
        }
        return true
    }

    private fun formatSpecLineName(baseName: String, bucket: String): String {
        val baseLower = baseName.lowercase(Locale.ROOT)
        val bucketLower = bucket.lowercase(Locale.ROOT)
        return if (baseLower.contains(bucketLower)) baseName else "$baseName · $bucket"
    }
}
