// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Arrays
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.ln

/**
 * Local Chinese pinyin / initials search index combining a bundled dictionary with bounded
 * session-scoped learned titles and trending titles.
 */
class PhoneticSearchIndex {
    class Entry(
        @JvmField var text: String,
        pinyinWithSpaces: String,
        @JvmField var weight: Int,
    ) {
        @JvmField var full: String = pinyinWithSpaces.replace(" ", "")
        @JvmField var initials: String =
            buildString {
                for (syllable in pinyinWithSpaces.split(' ')) {
                    if (syllable.isNotEmpty()) append(syllable[0])
                }
            }
    }

    class Path(
        @JvmField var text: String,
        @JvmField var score: Double,
    )

    class Token(
        @JvmField val readings: List<String>,
        @JvmField val clauseStart: Boolean,
    )

    class PreparedTitles {
        internal val values: MutableMap<String, List<Entry>> = LinkedHashMap()
        internal val tokens: MutableMap<String, Array<Token>> = HashMap()
    }

    @JvmField val readings: MutableMap<Int, MutableList<String>> = HashMap()
    @JvmField val words: MutableMap<Char, MutableList<Entry>> = HashMap()
    @JvmField val entries: MutableList<Entry> = ArrayList()
    @JvmField val titles: LinkedHashMap<String, List<Entry>> = LinkedHashMap()
    @JvmField val hotTitles: LinkedHashMap<String, List<Entry>> = LinkedHashMap()
    @JvmField val preferred: MutableList<String> = ArrayList()

    private val titleTokens: MutableMap<String, Array<Token>> = HashMap()
    private val dictionaryTitles: LinkedHashMap<String, List<Entry>> = LinkedHashMap()
    private var learningAllowed: Boolean = true

    private constructor()

    @Throws(IOException::class)
    @JvmOverloads
    constructor(
        characters: InputStream,
        phrases: InputStream,
        titlePhrases: InputStream? = null,
    ) {
        loadCharacterReadings(characters)
        loadPhraseDictionary(phrases)
        installPolyphonicOverrides()
        entries.sortWith { a, b -> b.weight.compareTo(a.weight) }
        if (titlePhrases != null) {
            BufferedReader(InputStreamReader(titlePhrases, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine()?.trim() ?: break
                    if (line.isNotEmpty() && !line.startsWith("#")) learn(line)
                }
            }
        }
        dictionaryTitles.putAll(titles)
    }

    @Synchronized
    fun newSession(publicSpace: Boolean): PhoneticSearchIndex {
        val copy = PhoneticSearchIndex()
        copy.readings.putAll(readings)
        copy.words.putAll(words)
        copy.entries.addAll(entries)
        copy.dictionaryTitles.putAll(dictionaryTitles)
        copy.titles.putAll(dictionaryTitles)
        for (titleKey in dictionaryTitles.keys) {
            titleTokens[titleKey]?.let { copy.titleTokens[titleKey] = it }
        }
        copy.learningAllowed = publicSpace
        return copy
    }

    fun prepareTitles(pending: Collection<String>): PreparedTitles {
        val prepared = PreparedTitles()
        if (!learningAllowed) return prepared
        for (title in pending) {
            if (title.isBlank() || title.length > MAX_TITLE_LEN) continue
            prepared.values[title] = buildTitleEntries(title)
            prepared.tokens[title] = tokenize(title)
            if (prepared.values.size >= MAX_BATCH_PREPARE) break
        }
        return prepared
    }

    @Synchronized
    fun learnPrepared(prepared: PreparedTitles) {
        if (!learningAllowed) return
        for ((title, titleEntries) in prepared.values) {
            if (!titles.containsKey(title)) {
                titles[title] = titleEntries
                titleTokens[title] = prepared.tokens[title] ?: tokenize(title)
            }
        }
        trimLearnedTitles()
    }

    @Synchronized
    fun learn(title: String?) {
        if (!learningAllowed ||
            title == null ||
            title.isBlank() ||
            title.length > MAX_TITLE_LEN ||
            titles.containsKey(title)
        ) {
            return
        }
        titles[title] = buildTitleEntries(title)
        titleTokens[title] = tokenize(title)
        trimLearnedTitles()
    }

    @Synchronized
    fun learnHotTitles(incoming: Collection<String>?) {
        if (!learningAllowed || incoming.isNullOrEmpty()) return
        for (raw in incoming) {
            val cleaned = raw.trim()
            if (cleaned.isEmpty() || cleaned.length > MAX_HOT_TITLE_LEN || hotTitles.containsKey(cleaned)) {
                continue
            }
            hotTitles[cleaned] = buildTitleEntries(cleaned)
            titleTokens[cleaned] = tokenize(cleaned)
            if (hotTitles.size >= MAX_HOT_TITLES) break
        }
    }

    @Synchronized
    fun matches(title: String?, query: String?): Boolean {
        if (title == null || query == null) return false
        val normalizedQuery = normalize(query)
        if (normalizedQuery.isEmpty()) return false
        if (title.lowercase(Locale.ROOT).contains(normalizedQuery) ||
            normalize(title).contains(normalizedQuery)
        ) {
            return true
        }
        if (title.length > MAX_TITLE_LEN) return false
        val tokens = titleTokens[title] ?: tokenize(title)
        return scoreMatch(title, tokens, normalizedQuery, normalizedQuery.length >= 3) > 0
    }

    @Synchronized
    fun prefer(title: String?) {
        if (!learningAllowed || title == null || !HAS_CJK_PAT.matcher(title).matches()) return
        learn(title)
        preferred.remove(title)
        preferred.add(0, title)
        while (preferred.size > MAX_PREFERRED) preferred.removeAt(preferred.size - 1)
    }

    @Synchronized
    @JvmOverloads
    fun suggestTitles(query: String?, limit: Int, pinyinInput: Boolean = false): List<String> {
        val q = normalize(query)
        if (q.isEmpty() || limit <= 0) return Collections.emptyList()
        val scores = HashMap<String, Int>()
        collectTitleScores(titles, q, 0, scores, allowInterior = q.length >= 3, minScore = 1)
        if (learningAllowed && hotTitles.isNotEmpty()) {
            collectTitleScores(hotTitles, q, HOT_BONUS, scores, allowInterior = q.length >= 3, minScore = 1)
        }
        val ranked = ArrayList(scores.keys)
        ranked.sortWith { a, b ->
            if (pinyinInput) {
                val cjkA = startsWithCjk(a)
                val cjkB = startsWithCjk(b)
                if (cjkA != cjkB) return@sortWith if (cjkA) -1 else 1
            }
            val diff = (scores[b] ?: 0).compareTo(scores[a] ?: 0)
            if (diff != 0) diff else a.compareTo(b)
        }
        return ArrayList(ranked.subList(0, minOf(ranked.size, minOf(8, limit))))
    }

    @Synchronized
    fun expand(query: String?): List<String> {
        val trimmed = query?.trim() ?: ""
        val q = normalize(trimmed)
        val result = LinkedHashSet<String>()
        if (!QUERY_ALNUM_PAT.matcher(q).matches() || q.length < 2) {
            result.add(trimmed)
            return ArrayList(result)
        }

        val scores = HashMap<String, Int>()
        collectTitleScores(titles, q, 0, scores, allowInterior = false, minScore = 1800, recentBase = 1000)
        if (learningAllowed && hotTitles.isNotEmpty()) {
            collectTitleScores(
                hotTitles,
                q,
                HOT_BONUS,
                scores,
                allowInterior = false,
                minScore = 1800,
                recentBase = 1000,
            )
        }

        val ranked = ArrayList(scores.keys)
        ranked.sortWith { a, b ->
            val diff = (scores[b] ?: 0).compareTo(scores[a] ?: 0)
            if (diff != 0) diff else a.compareTo(b)
        }
        for (title in ranked) {
            result.add(title)
            if (result.size >= 4) break
        }
        if (result.isEmpty()) {
            for (path in decode(q)) {
                result.add(path.text)
                if (result.size >= 2) break
            }
            if (result.isEmpty() && q.length >= 2) {
                for (entry in entries) {
                    if (entry.text.length > 1 && entry.initials == q) {
                        result.add(entry.text)
                        if (result.size >= 2) break
                    }
                }
            }
        }
        result.add(trimmed)
        return ArrayList(result)
    }

    @Synchronized
    fun searchTerms(query: String?): List<String> {
        val literal = query?.trim() ?: ""
        val terms = LinkedHashSet<String>()
        for (candidate in expand(literal)) {
            if (!candidate.equals(literal, ignoreCase = true)) {
                terms.add(candidate)
                if (terms.size == 2) break
            }
        }
        terms.add(literal)
        return ArrayList(terms)
    }

    fun decode(query: String): List<Path> {
        val lattice = ArrayList<MutableList<Path>>(query.length + 1)
        repeat(query.length + 1) { lattice.add(ArrayList()) }
        lattice[0].add(Path("", 0.0))

        for (start in query.indices) {
            if (lattice[start].isEmpty()) continue
            val candidates = words[query[start]] ?: continue
            for (entry in candidates) {
                if (!query.startsWith(entry.full, start)) continue
                val end = start + entry.full.length
                val dest = lattice[end]
                val delta =
                    ln(maxOf(1, entry.weight).toDouble()) - if (entry.text.length == 1) 12.0 else 0.0
                for (prev in ArrayList(lattice[start])) {
                    dest.add(Path(prev.text + entry.text, prev.score + delta))
                }
                dest.sortWith { a, b -> b.score.compareTo(a.score) }
                while (dest.size > 3) dest.removeAt(dest.size - 1)
            }
        }
        return lattice[query.length]
    }

    @Throws(IOException::class)
    private fun loadCharacterReadings(stream: InputStream) {
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val tab = line.indexOf('\t')
                if (tab < 0 || line.startsWith("#")) continue
                val syllable = line.substring(0, tab)
                val chars = line.substring(tab + 1)
                var pos = 0
                while (pos < chars.length) {
                    val cp = chars.codePointAt(pos)
                    registerReading(cp, syllable)
                    pos += Character.charCount(cp)
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun loadPhraseDictionary(stream: InputStream) {
        BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.startsWith("#")) continue
                val cols = line.split('\t')
                if (cols.size < 3) continue
                val weight = cols[2].toIntOrNull() ?: continue
                val entry = Entry(cols[0], cols[1], weight)
                if (entry.full.isEmpty() || entry.text.length > 12) continue

                val cpCount = entry.text.codePointCount(0, entry.text.length)
                if (cpCount == 1) {
                    registerReading(entry.text.codePointAt(0), entry.full)
                } else if (entry.weight >= 50) {
                    val parts = WHITESPACE_PAT.split(cols[1].trim())
                    if (parts.size == cpCount) {
                        var offset = 0
                        for (idx in 0 until cpCount) {
                            val cp = entry.text.codePointAt(offset)
                            offset += Character.charCount(cp)
                            val syl = normalize(parts[idx])
                            if (SYLLABLE_PAT.matcher(syl).matches()) {
                                registerReading(cp, syl)
                            }
                        }
                    }
                }
                entries.add(entry)
                val first = entry.full[0]
                var bucket = words[first]
                if (bucket == null) {
                    bucket = ArrayList()
                    words[first] = bucket
                }
                bucket.add(entry)
            }
        }
    }

    private fun registerReading(cp: Int, syllable: String?) {
        if (syllable.isNullOrEmpty()) return
        var list = readings[cp]
        if (list == null) {
            list = ArrayList()
            readings[cp] = list
        }
        if (!list.contains(syllable)) list.add(syllable)
    }

    private fun installPolyphonicOverrides() {
        for (row in POLYPHONIC_OVERRIDES) {
            if (row.size < 2) continue
            val cp = row[0].codePointAt(0)
            for (i in 1 until row.size) {
                registerReading(cp, row[i])
            }
        }
    }

    private fun trimLearnedTitles() {
        while (titles.size > MAX_LEARNED_TITLES) {
            val oldest = titles.keys.iterator().next()
            titles.remove(oldest)
            if (!hotTitles.containsKey(oldest)) titleTokens.remove(oldest)
        }
    }

    private fun buildTitleEntries(title: String): List<Entry> {
        var variants: MutableList<String> = arrayListOf("")
        val stripped = TITLE_STRIP_PAT.matcher(title).replaceAll("").lowercase(Locale.ROOT)
        var pos = 0
        while (pos < stripped.length) {
            val cp = stripped.codePointAt(pos)
            pos += Character.charCount(cp)
            val options =
                readings[cp] ?: Collections.singletonList(String(Character.toChars(cp)))
            val expanded = ArrayList<String>()
            for (prefix in variants) {
                for (syl in options) {
                    expanded.add(if (prefix.isEmpty()) syl else "$prefix $syl")
                    if (expanded.size >= MAX_TITLE_VARIANTS) break
                }
                if (expanded.size >= MAX_TITLE_VARIANTS) break
            }
            variants = expanded
        }
        return variants.map { Entry(title, it, 1_000_000) }
    }

    private fun tokenize(title: String?): Array<Token> {
        if (title.isNullOrEmpty()) return emptyArray()
        val out = ArrayList<Token>()
        var startsClause = true
        var pos = 0
        while (pos < title.length) {
            val cp = title.codePointAt(pos)
            pos += Character.charCount(cp)
            if (isClauseDelimiter(cp)) {
                startsClause = true
                continue
            }
            var syls: List<String>? = readings[cp]
            if (syls.isNullOrEmpty()) {
                val ch = String(Character.toChars(cp)).lowercase(Locale.ROOT).replace("ü", "v")
                if (ALNUM_CHAR_PAT.matcher(ch).matches()) {
                    syls = Collections.singletonList(ch)
                } else {
                    continue
                }
            }
            out.add(Token(syls, out.isEmpty() || startsClause))
            startsClause = false
        }
        return out.toTypedArray()
    }

    private fun scoreMatch(
        title: String?,
        tokens: Array<Token>?,
        q: String?,
        allowInterior: Boolean,
    ): Int {
        if (title == null || q.isNullOrEmpty()) return 0
        val literal = normalize(title)
        var bestScore =
            when {
                literal == q -> 13_000
                literal.startsWith(q) -> 5_000
                literal.contains(q) -> 900
                else -> 0
            }
        if (tokens.isNullOrEmpty()) return bestScore

        val qLen = q.length
        val tLen = tokens.size
        var dpCur = IntArray(qLen + 1)
        var dpNext = IntArray(qLen + 1)

        for (startIdx in 0 until tLen) {
            val isStart = startIdx == 0
            val isClause = tokens[startIdx].clauseStart
            if (!isStart && !isClause && (!allowInterior || qLen < 3)) continue
            if (tLen - startIdx > qLen * 6 && !isStart && !isClause) continue

            Arrays.fill(dpCur, 0)
            dpCur[0] = MASK_FULL or MASK_INIT

            for (tokIdx in startIdx until tLen) {
                Arrays.fill(dpNext, 0)
                val reads = tokens[tokIdx].readings
                var progressed = false
                for (j in 0 until qLen) {
                    val state = dpCur[j]
                    if (state == 0) continue
                    val targetChar = q[j]
                    val remaining = qLen - j
                    for (rIdx in reads.indices) {
                        val syl = reads[rIdx]
                        if (syl.isEmpty()) continue
                        val sylLen = syl.length
                        if (syl[0] == targetChar) {
                            val nextMask =
                                if ((state and MASK_INIT) != 0 || j == 0) MASK_INIT else MASK_MIXED
                            dpNext[j + 1] = dpNext[j + 1] or nextMask
                            progressed = true
                        }
                        if (sylLen > 1 && remaining >= sylLen && q.startsWith(syl, j)) {
                            val nextMask =
                                if ((state and MASK_FULL) != 0 || j == 0) MASK_FULL else MASK_MIXED
                            dpNext[j + sylLen] = dpNext[j + sylLen] or nextMask
                            progressed = true
                        } else if (remaining in 2 until sylLen && syl.startsWith(q.substring(j))) {
                            val nextMask =
                                if ((state and MASK_FULL) != 0) MASK_FULL else MASK_MIXED
                            dpNext[qLen] = dpNext[qLen] or nextMask
                            progressed = true
                        }
                    }
                }

                if (dpNext[qLen] != 0) {
                    val endMask = dpNext[qLen]
                    val score =
                        if (isStart) {
                            when {
                                tokIdx == tLen - 1 ->
                                    if ((endMask and (MASK_FULL or MASK_INIT)) != 0) 11_500 else 11_000
                                (endMask and MASK_FULL) != 0 -> 3_600
                                (endMask and MASK_MIXED) != 0 -> 3_100
                                else -> 2_400
                            }
                        } else if (isClause) {
                            val completeClause =
                                tokIdx == tLen - 1 || tokens[tokIdx + 1].clauseStart
                            if (completeClause) 9_200 else 1_800
                        } else {
                            650
                        }
                    if (score > bestScore) bestScore = score
                }
                if (!progressed) break
                val swap = dpCur
                dpCur = dpNext
                dpNext = swap
            }
        }
        return bestScore
    }

    private fun collectTitleScores(
        source: Map<String, List<Entry>>,
        q: String,
        bonus: Int,
        outScores: MutableMap<String, Int>,
        allowInterior: Boolean,
        minScore: Int,
        recentBase: Int = 1200,
    ) {
        for (titleKey in source.keys) {
            val tokens = titleTokens[titleKey] ?: tokenize(titleKey)
            val baseScore = scoreMatch(titleKey, tokens, q, allowInterior)
            if (baseScore >= minScore) {
                val recentIdx = preferred.indexOf(titleKey)
                val recentBonus = if (recentIdx >= 0) recentBase - recentIdx else 0
                val total = baseScore + bonus + recentBonus - minOf(40, titleKey.length)
                val prev = outScores[titleKey]
                if (prev == null || total > prev) {
                    outScores[titleKey] = total
                }
            }
        }
    }

    private fun startsWithCjk(text: String): Boolean =
        text.isNotEmpty() &&
            Character.UnicodeBlock.of(text[0]) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS

    companion object {
        private val SYLLABLE_PAT = Pattern.compile("[a-zv]+")
        private val TITLE_STRIP_PAT = Pattern.compile("[\\s\\p{Punct}，。！？·《》【】（）]")
        private val ALNUM_CHAR_PAT = Pattern.compile("[a-z0-9]")
        private val HAS_CJK_PAT = Pattern.compile(".*[\\u3400-\\u9fff].*")
        private val QUERY_ALNUM_PAT = Pattern.compile("[a-zv0-9]+")
        private val QUERY_SEP_PAT = Pattern.compile("[\\s'’-]")
        private val WHITESPACE_PAT = Pattern.compile("\\s+")

        private const val MASK_FULL = 1
        private const val MASK_INIT = 2
        private const val MASK_MIXED = 4

        private const val MAX_TITLE_LEN = 100
        private const val MAX_HOT_TITLE_LEN = 60
        private const val MAX_BATCH_PREPARE = 400
        private const val MAX_LEARNED_TITLES = 2000
        private const val MAX_HOT_TITLES = 400
        private const val MAX_PREFERRED = 20
        private const val MAX_TITLE_VARIANTS = 48
        private const val HOT_BONUS = 650

        private val POLYPHONIC_OVERRIDES = arrayOf(
            arrayOf("长", "chang", "zhang"),
            arrayOf("传", "zhuan", "chuan"),
            arrayOf("重", "chong", "zhong"),
            arrayOf("行", "xing", "hang"),
            arrayOf("乐", "le", "yue"),
            arrayOf("藏", "cang", "zang"),
            arrayOf("调", "tiao", "diao"),
            arrayOf("朝", "chao", "zhao"),
            arrayOf("奇", "qi", "ji"),
            arrayOf("宿", "su", "xiu"),
            arrayOf("弹", "dan", "tan"),
            arrayOf("强", "qiang", "jiang"),
            arrayOf("降", "jiang", "xiang"),
            arrayOf("觉", "jue", "jiao"),
            arrayOf("角", "jiao", "jue"),
            arrayOf("恶", "e", "wu"),
            arrayOf("还", "huan", "hai"),
            arrayOf("都", "dou", "du"),
            arrayOf("系", "xi", "ji"),
            arrayOf("单", "dan", "shan"),
            arrayOf("解", "jie", "xie"),
            arrayOf("曾", "ceng", "zeng"),
            arrayOf("叶", "ye", "xie"),
            arrayOf("率", "lv", "shuai"),
            arrayOf("省", "sheng", "xing"),
            arrayOf("盛", "sheng", "cheng"),
            arrayOf("秘", "mi", "bi"),
            arrayOf("阿", "a", "e"),
            arrayOf("卡", "ka", "qia"),
            arrayOf("壳", "ke", "qiao"),
            arrayOf("血", "xue", "xie"),
            arrayOf("薄", "bo", "bao"),
            arrayOf("露", "lu", "lou"),
            arrayOf("模", "mo", "mu"),
            arrayOf("折", "zhe", "she"),
            arrayOf("番", "fan", "pan"),
            arrayOf("巷", "xiang", "hang"),
            arrayOf("给", "gei", "ji"),
            arrayOf("劲", "jin", "jing"),
            arrayOf("蔓", "man", "wan"),
            arrayOf("弄", "nong", "long"),
            arrayOf("曝", "pu", "bao"),
            arrayOf("圈", "quan", "juan"),
            arrayOf("刹", "sha", "cha"),
            arrayOf("什", "shen", "shi"),
            arrayOf("似", "si", "shi"),
            arrayOf("吓", "xia", "he"),
            arrayOf("削", "xiao", "xue"),
            arrayOf("钥", "yao", "yue"),
            arrayOf("扎", "zha", "za"),
            arrayOf("粘", "zhan", "nian"),
            arrayOf("属", "shu", "zhu"),
        )

        private val CLAUSE_DELIMITERS = setOf(
            '：'.code, ':'.code, '·'.code, '-'.code, '—'.code, '–'.code,
            '《'.code, '》'.code, '【'.code, '】'.code, '('.code, ')'.code,
            '（'.code, '）'.code, '['.code, ']'.code, '「'.code, '」'.code,
            '『'.code, '』'.code, '、'.code, '，'.code, ','.code, '。'.code,
            '.'.code, '！'.code, '!'.code, '？'.code, '?'.code, '/'.code,
            '|'.code, '_'.code, '~'.code,
        )

        private fun isClauseDelimiter(cp: Int): Boolean =
            Character.isWhitespace(cp) || CLAUSE_DELIMITERS.contains(cp)

        @JvmStatic
        fun normalize(query: String?): String {
            if (query.isNullOrEmpty()) return ""
            return QUERY_SEP_PAT.matcher(query.lowercase(Locale.ROOT).replace("ü", "v"))
                .replaceAll("")
        }
    }
}
