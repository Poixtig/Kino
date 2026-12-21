// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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

/** Local phonetic matching over real learned titles plus a licensed phrase dictionary. */
class PhoneticSearchIndex {
    class Entry(
        @JvmField var text: String,
        p: String,
        @JvmField var weight: Int,
    ) {
        @JvmField var full: String = p.replace(" ", "")
        @JvmField var initials: String

        init {
            val sb = StringBuilder()
            for (s in p.split(' ')) {
                if (s.isNotEmpty()) sb.append(s[0])
            }
            initials = sb.toString()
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
    private val titleTokens: MutableMap<String, Array<Token>> = HashMap()
    private val dictionaryTitles: LinkedHashMap<String, List<Entry>> = LinkedHashMap()
    @JvmField val preferred: MutableList<String> = ArrayList()
    private var learningAllowed = true

    private constructor()

    @Throws(IOException::class)
    @JvmOverloads
    constructor(
        characters: InputStream,
        phrases: InputStream,
        titlePhrases: InputStream? = null,
    ) {
        BufferedReader(InputStreamReader(characters, StandardCharsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val split = line.indexOf('\t')
                if (split < 0 || line.startsWith("#")) continue
                val py = line.substring(0, split)
                val chars = line.substring(split + 1)
                var i = 0
                while (i < chars.length) {
                    val cp = chars.codePointAt(i)
                    addReading(cp, py)
                    i += Character.charCount(cp)
                }
            }
        }
        BufferedReader(InputStreamReader(phrases, StandardCharsets.UTF_8)).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size < 3) continue
                try {
                    val e = Entry(parts[0], parts[1], parts[2].toInt())
                    if (e.full.isEmpty() || e.text.length > 12) continue
                    val cpCount = e.text.codePointCount(0, e.text.length)
                    if (cpCount == 1) {
                        addReading(e.text.codePointAt(0), e.full)
                    } else if (e.weight >= 50) {
                        val syllables = RX_WHITESPACE.split(parts[1].trim())
                        if (syllables.size == cpCount) {
                            var offset = 0
                            for (si in 0 until cpCount) {
                                val cp = e.text.codePointAt(offset)
                                offset += Character.charCount(cp)
                                val sy = normalize(syllables[si])
                                if (RX_SYLLABLE.matcher(sy).matches()) {
                                    addReading(cp, sy)
                                }
                            }
                        }
                    }
                    entries.add(e)
                    val firstChar = e.full[0]
                    var wList = words[firstChar]
                    if (wList == null) {
                        wList = ArrayList()
                        words[firstChar] = wList
                    }
                    wList.add(e)
                } catch (_: NumberFormatException) {
                }
            }
        }
        applyPolyphonicOverrides()
        entries.sortWith { a, b -> b.weight.compareTo(a.weight) }
        if (titlePhrases != null) {
            BufferedReader(InputStreamReader(titlePhrases, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = raw.trim()
                    if (line.isNotEmpty() && !line.startsWith("#")) learn(line)
                }
            }
        }
        dictionaryTitles.putAll(titles)
    }

    /** Copy an assets-only dictionary; learned titles never cross Activity/space sessions. */
    @Synchronized
    fun newSession(publicSpace: Boolean): PhoneticSearchIndex {
        val session = PhoneticSearchIndex()
        session.readings.putAll(readings)
        session.words.putAll(words)
        session.entries.addAll(entries)
        session.dictionaryTitles.putAll(dictionaryTitles)
        session.titles.putAll(dictionaryTitles)
        for (key in dictionaryTitles.keys) {
            val toks = titleTokens[key]
            if (toks != null) session.titleTokens[key] = toks
        }
        session.learningAllowed = publicSpace
        return session
    }

    /** Compute pronunciations on the worker without changing any visible/session state. */
    fun prepareTitles(pending: Collection<String>): PreparedTitles {
        val result = PreparedTitles()
        if (!learningAllowed) return result
        for (title in pending) {
            if (title.trim().isEmpty() || title.length > 100) continue
            result.values[title] = titleEntries(title)
            result.tokens[title] = tokenizeTitle(title)
            if (result.values.size >= 400) break
        }
        return result
    }

    /** Caller validates its space on the UI thread; only bounded map updates happen here. */
    @Synchronized
    fun learnPrepared(prepared: PreparedTitles) {
        if (!learningAllowed) return
        for ((key, value) in prepared.values) {
            if (!titles.containsKey(key)) {
                titles[key] = value
                val toks = prepared.tokens[key]
                titleTokens[key] = toks ?: tokenizeTitle(key)
            }
        }
        while (titles.size > 2000) {
            val oldest = titles.keys.iterator().next()
            titles.remove(oldest)
            if (!hotTitles.containsKey(oldest)) titleTokens.remove(oldest)
        }
    }

    private fun addReading(cp: Int, py: String?) {
        if (py.isNullOrEmpty()) return
        var p = readings[cp]
        if (p == null) {
            p = ArrayList()
            readings[cp] = p
        }
        if (!p.contains(py)) p.add(py)
    }

    private fun applyPolyphonicOverrides() {
        for (row in POLYPHONIC_OVERRIDES) {
            if (row.size < 2) continue
            val cp = row[0].codePointAt(0)
            for (i in 1 until row.size) {
                addReading(cp, row[i])
            }
        }
    }

    @Synchronized
    fun learn(title: String?) {
        if (!learningAllowed ||
            title == null ||
            title.trim().isEmpty() ||
            title.length > 100 ||
            titles.containsKey(title)
        ) {
            return
        }
        titles[title] = titleEntries(title)
        titleTokens[title] = tokenizeTitle(title)
        while (titles.size > 2000) {
            val oldest = titles.keys.iterator().next()
            titles.remove(oldest)
            if (!hotTitles.containsKey(oldest)) titleTokens.remove(oldest)
        }
    }

    /** Registers live trending hot titles for initials/pinyin suggestions (public mode only). */
    @Synchronized
    fun learnHotTitles(incoming: Collection<String>?) {
        if (!learningAllowed || incoming.isNullOrEmpty()) return
        for (raw in incoming) {
            val title = raw.trim()
            if (title.isEmpty() || title.length > 60 || hotTitles.containsKey(title)) continue
            hotTitles[title] = titleEntries(title)
            titleTokens[title] = tokenizeTitle(title)
            if (hotTitles.size >= 400) break
        }
    }

    private fun titleEntries(title: String): List<Entry> {
        var variants: MutableList<String> = ArrayList()
        variants.add("")
        val text = RX_TITLE_STRIP.matcher(title).replaceAll("").lowercase(Locale.ROOT)
        var at = 0
        while (at < text.length) {
            val cp = text.codePointAt(at)
            at += Character.charCount(cp)
            val syllables =
                readings[cp] ?: Collections.singletonList(String(Character.toChars(cp)))
            val next = ArrayList<String>()
            for (before in variants) {
                for (py in syllables) {
                    next.add(if (before.isEmpty()) py else "$before $py")
                    if (next.size >= 48) break
                }
                if (next.size >= 48) break
            }
            variants = next
        }
        val values = ArrayList<Entry>(variants.size)
        for (variant in variants) values.add(Entry(title, variant, 1000000))
        return values
    }

    private fun tokenizeTitle(title: String?): Array<Token> {
        if (title.isNullOrEmpty()) return emptyArray()
        val tokens = ArrayList<Token>()
        var nextClauseStart = true
        var at = 0
        while (at < title.length) {
            val cp = title.codePointAt(at)
            at += Character.charCount(cp)
            if (isClauseDelimiter(cp)) {
                nextClauseStart = true
                continue
            }
            var sy: List<String>? = readings[cp]
            if (sy.isNullOrEmpty()) {
                val ch = String(Character.toChars(cp)).lowercase(Locale.ROOT).replace("ü", "v")
                if (RX_ALNUM_CHAR.matcher(ch).matches()) {
                    sy = Collections.singletonList(ch)
                } else {
                    continue
                }
            }
            tokens.add(Token(sy, tokens.isEmpty() || nextClauseStart))
            nextClauseStart = false
        }
        return tokens.toTypedArray()
    }

    private fun scoreTitleMatch(
        title: String?,
        tokens: Array<Token>?,
        q: String?,
        allowInterior: Boolean,
    ): Int {
        if (title == null || q.isNullOrEmpty()) return 0
        val literal = normalize(title)
        var best =
            when {
                literal == q -> 13000
                literal.startsWith(q) -> 5000
                literal.contains(q) -> 900
                else -> 0
            }
        if (tokens == null || tokens.isEmpty()) return best
        val m = q.length
        val n = tokens.size
        var cur = IntArray(m + 1)
        var next = IntArray(m + 1)
        for (s in 0 until n) {
            val atStart = s == 0
            val atClause = tokens[s].clauseStart
            if (!atStart && !atClause && (!allowInterior || m < 3)) continue
            if (n - s > m * 6 && !atStart && !atClause) continue
            Arrays.fill(cur, 0)
            cur[0] = BIT_FULL or BIT_INIT
            for (t in s until n) {
                Arrays.fill(next, 0)
                val reads = tokens[t].readings
                var anyNext = false
                for (j in 0 until m) {
                    val state = cur[j]
                    if (state == 0) continue
                    val qch = q[j]
                    val remLen = m - j
                    for (ri in reads.indices) {
                        val py = reads[ri]
                        if (py.isEmpty()) continue
                        val pyLen = py.length
                        if (py[0] == qch) {
                            val stepMask =
                                if ((state and BIT_INIT) != 0) BIT_INIT
                                else if (j == 0) BIT_INIT else BIT_MIXED
                            next[j + 1] = next[j + 1] or stepMask
                            anyNext = true
                        }
                        if (pyLen > 1 && remLen >= pyLen && q.startsWith(py, j)) {
                            val stepMask =
                                if ((state and BIT_FULL) != 0) BIT_FULL
                                else if (j == 0) BIT_FULL else BIT_MIXED
                            next[j + pyLen] = next[j + pyLen] or stepMask
                            anyNext = true
                        } else if (remLen >= 2 && remLen < pyLen && py.startsWith(q.substring(j))) {
                            val stepMask = if ((state and BIT_FULL) != 0) BIT_FULL else BIT_MIXED
                            next[m] = next[m] or stepMask
                            anyNext = true
                        }
                    }
                }
                if (next[m] != 0) {
                    val endMask = next[m]
                    val tierScore =
                        if (atStart) {
                            when {
                                t == n - 1 ->
                                    if ((endMask and (BIT_FULL or BIT_INIT)) != 0) 11500 else 11000
                                (endMask and BIT_FULL) != 0 -> 3600
                                (endMask and BIT_MIXED) != 0 -> 3100
                                else -> 2400
                            }
                        } else if (atClause) {
                            val wholeClause = (t == n - 1) || tokens[t + 1].clauseStart
                            if (wholeClause) 9200 else 1800
                        } else {
                            650
                        }
                    if (tierScore > best) best = tierScore
                }
                if (!anyNext) break
                val tmp = cur
                cur = next
                next = tmp
            }
        }
        return best
    }

    @Synchronized
    fun matches(title: String?, query: String?): Boolean {
        if (title == null || query == null) return false
        val q = normalize(query)
        if (q.isEmpty()) return false
        if (title.lowercase(Locale.ROOT).contains(q) || normalize(title).contains(q)) return true
        if (title.length > 100) return false
        // Matching private results must not populate suggestions or future request expansion.
        val tokens = titleTokens[title] ?: tokenizeTitle(title)
        return scoreTitleMatch(title, tokens, q, q.length >= 3) > 0
    }

    @Synchronized
    fun prefer(title: String?) {
        if (!learningAllowed || title == null || !RX_HAS_CJK.matcher(title).matches()) return
        learn(title)
        preferred.remove(title)
        preferred.add(0, title)
        while (preferred.size > 20) preferred.removeAt(preferred.size - 1)
    }

    /** Actual indexed & trending titles only: never present arbitrary pinyin decoding as a movie. */
    @Synchronized
    @JvmOverloads
    fun suggestTitles(query: String?, limit: Int, pinyinInput: Boolean = false): List<String> {
        val q = normalize(query)
        if (q.isEmpty() || limit <= 0) return Collections.emptyList()
        val ranks = HashMap<String, Int>()
        scoreTitleMap(titles, q, 0, ranks)
        if (learningAllowed && hotTitles.isNotEmpty()) {
            scoreTitleMap(hotTitles, q, 650, ranks)
        }
        val out = ArrayList(ranks.keys)
        out.sortWith { x, y ->
            if (pinyinInput) {
                val chineseX =
                    x.isNotEmpty() &&
                        Character.UnicodeBlock.of(x[0]) ==
                        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                val chineseY =
                    y.isNotEmpty() &&
                        Character.UnicodeBlock.of(y[0]) ==
                        Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                if (chineseX != chineseY) return@sortWith if (chineseX) -1 else 1
            }
            val rank = (ranks[y] ?: 0).compareTo(ranks[x] ?: 0)
            if (rank != 0) rank else x.compareTo(y)
        }
        return ArrayList(out.subList(0, minOf(out.size, minOf(8, limit))))
    }

    private fun scoreTitleMap(
        source: Map<String, List<Entry>>,
        q: String,
        bonus: Int,
        ranks: MutableMap<String, Int>,
    ) {
        val allowInterior = q.length >= 3
        for (titleKey in source.keys) {
            val tokens = titleTokens[titleKey] ?: tokenizeTitle(titleKey)
            val rank = scoreTitleMatch(titleKey, tokens, q, allowInterior)
            if (rank > 0) {
                val recent = preferred.indexOf(titleKey)
                val recentBonus = if (recent >= 0) 1200 - recent else 0
                val finalScore = rank + bonus + recentBonus - minOf(40, titleKey.length)
                val prev = ranks[titleKey]
                if (prev == null || finalScore > prev) {
                    ranks[titleKey] = finalScore
                }
            }
        }
    }

    @Synchronized
    fun expand(query: String?): List<String> {
        val trimmed = query?.trim() ?: ""
        val q = normalize(trimmed)
        val out = LinkedHashSet<String>()
        if (!RX_QUERY_ALNUM.matcher(q).matches() || q.length < 2) {
            out.add(trimmed)
            return ArrayList(out)
        }
        val ranks = HashMap<String, Int>()
        collectExpandRanks(titles, q, 0, ranks)
        if (learningAllowed && hotTitles.isNotEmpty()) {
            collectExpandRanks(hotTitles, q, 650, ranks)
        }
        val ranked = ArrayList(ranks.keys)
        ranked.sortWith { a, b ->
            val rank = (ranks[b] ?: 0).compareTo(ranks[a] ?: 0)
            if (rank != 0) rank else a.compareTo(b)
        }
        for (title in ranked) {
            out.add(title)
            if (out.size >= 4) break
        }
        if (out.isEmpty()) {
            val decoded = decode(q)
            for (path in decoded) {
                out.add(path.text)
                if (out.size >= 2) break
            }
            if (out.isEmpty() && q.length >= 2) {
                for (e in entries) {
                    if (e.text.length > 1 && e.initials == q) {
                        out.add(e.text)
                        if (out.size >= 2) break
                    }
                }
            }
        }
        out.add(trimmed)
        return ArrayList(out)
    }

    private fun collectExpandRanks(
        source: Map<String, List<Entry>>,
        q: String,
        bonus: Int,
        ranks: MutableMap<String, Int>,
    ) {
        for (titleKey in source.keys) {
            val tokens = titleTokens[titleKey] ?: tokenizeTitle(titleKey)
            val rank = scoreTitleMatch(titleKey, tokens, q, false)
            if (rank >= 1800) {
                val recent = preferred.indexOf(titleKey)
                val finalScore =
                    rank + bonus + (if (recent >= 0) 1000 - recent else 0) - minOf(40, titleKey.length)
                val prevRank = ranks[titleKey]
                if (prevRank == null || finalScore > prevRank) {
                    ranks[titleKey] = finalScore
                }
            }
        }
    }

    /** Bound expanded requests while always preserving literal English/number/acronym searches. */
    @Synchronized
    fun searchTerms(query: String?): List<String> {
        val literal = query?.trim() ?: ""
        val variants = expand(literal)
        val terms = LinkedHashSet<String>()
        for (candidate in variants) {
            if (!candidate.equals(literal, ignoreCase = true)) {
                terms.add(candidate)
                if (terms.size == 2) break
            }
        }
        terms.add(literal)
        return ArrayList(terms)
    }

    fun decode(query: String): List<Path> {
        val best = ArrayList<MutableList<Path>>(query.length + 1)
        for (i in 0..query.length) best.add(ArrayList())
        best[0].add(Path("", 0.0))
        for (start in query.indices) {
            if (best[start].isEmpty()) continue
            val bucket = words[query[start]] ?: continue
            for (e in bucket) {
                if (!query.startsWith(e.full, start)) continue
                val end = start + e.full.length
                val target = best[end]
                for (previous in ArrayList(best[start])) {
                    target.add(
                        Path(
                            previous.text + e.text,
                            previous.score +
                                ln(maxOf(1, e.weight).toDouble()) -
                                (if (e.text.length == 1) 12.0 else 0.0),
                        ),
                    )
                }
                target.sortWith { a, b -> b.score.compareTo(a.score) }
                while (target.size > 3) target.removeAt(target.size - 1)
            }
        }
        return best[query.length]
    }

    companion object {
        private val RX_SYLLABLE = Pattern.compile("[a-zv]+")
        private val RX_TITLE_STRIP = Pattern.compile("[\\s\\p{Punct}，。！？·《》【】（）]")
        private val RX_ALNUM_CHAR = Pattern.compile("[a-z0-9]")
        private val RX_HAS_CJK = Pattern.compile(".*[\\u3400-\\u9fff].*")
        private val RX_QUERY_ALNUM = Pattern.compile("[a-zv0-9]+")
        private val RX_QUERY_SEP = Pattern.compile("[\\s'’-]")
        private val RX_WHITESPACE = Pattern.compile("\\s+")

        private const val BIT_FULL = 1
        private const val BIT_INIT = 2
        private const val BIT_MIXED = 4

        private val POLYPHONIC_OVERRIDES =
            arrayOf(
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

        private fun isClauseDelimiter(cp: Int): Boolean {
            if (Character.isWhitespace(cp)) return true
            return cp == '：'.code ||
                cp == ':'.code ||
                cp == '·'.code ||
                cp == '-'.code ||
                cp == '—'.code ||
                cp == '–'.code ||
                cp == '《'.code ||
                cp == '》'.code ||
                cp == '【'.code ||
                cp == '】'.code ||
                cp == '('.code ||
                cp == ')'.code ||
                cp == '（'.code ||
                cp == '）'.code ||
                cp == '['.code ||
                cp == ']'.code ||
                cp == '「'.code ||
                cp == '」'.code ||
                cp == '『'.code ||
                cp == '』'.code ||
                cp == '、'.code ||
                cp == '，'.code ||
                cp == ','.code ||
                cp == '。'.code ||
                cp == '.'.code ||
                cp == '！'.code ||
                cp == '!'.code ||
                cp == '？'.code ||
                cp == '?'.code ||
                cp == '/'.code ||
                cp == '|'.code ||
                cp == '_'.code ||
                cp == '~'.code
        }

        @JvmStatic
        fun normalize(query: String?): String {
            if (query.isNullOrEmpty()) return ""
            return RX_QUERY_SEP.matcher(query.lowercase(Locale.ROOT).replace("ü", "v"))
                .replaceAll("")
        }
    }
}
