// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.regex.Pattern

/**
 * Lightweight, customizable built-in Pinyin input engine powered by:
 * - rime/rime-pinyin-simp (derived from AOSP PinyinIME, Apache-2.0) for multi-syllable phrase &
 *   initial-letter (简拼) candidates.
 * - Unicode Unihan 17.0.0 (Unicode License V3) for single-character fallback.
 */
class PinyinKeyboardModel {
    enum class Mode {
        PINYIN,
        LETTERS,
        NUMBERS,
    }

    class Candidate(
        @JvmField val text: String,
        @JvmField val syllable: String,
    )

    class Snapshot internal constructor(
        @JvmField val committed: String,
        @JvmField val composition: String,
        @JvmField val mode: Mode,
    )

    internal class PhraseEntry(
        val text: String,
        val weight: Int,
    )

    @JvmField
    internal val dictionary: Map<String, String>

    private val fullPhrases: Map<String, List<String>>
    private val abbrPhrases: Map<String, List<String>>

    @JvmField
    internal var committed: String = ""

    @JvmField
    internal var composition: String = ""

    @JvmField
    internal var mode: Mode = Mode.PINYIN

    private var selectedT9Syllable: String = ""

    @Throws(IOException::class)
    constructor(input: InputStream) {
        this.dictionary = loadDictionary(input)
        this.fullPhrases = Collections.emptyMap()
        this.abbrPhrases = Collections.emptyMap()
    }

    private constructor(
        sharedChars: Map<String, String>,
        sharedFull: Map<String, List<String>>,
        sharedAbbr: Map<String, List<String>>,
    ) {
        this.dictionary = sharedChars
        this.fullPhrases = sharedFull
        this.abbrPhrases = sharedAbbr
    }

    fun mode(): Mode = mode

    fun mode(next: Mode) {
        if (composition.isNotEmpty()) {
            committed += composition
            composition = ""
        }
        selectedT9Syllable = ""
        mode = next
    }

    fun committed(): String = committed

    fun composition(): String = composition

    fun query(): String = (committed + composition).trim()

    fun snapshot(): Snapshot = Snapshot(committed, composition, mode)

    fun restore(value: Snapshot?) {
        if (value == null) return
        committed = value.committed
        composition = value.composition
        mode = value.mode
        selectedT9Syllable = ""
    }

    fun set(value: String?) {
        committed = value ?: ""
        composition = ""
        selectedT9Syllable = ""
    }

    fun clear() {
        committed = ""
        composition = ""
        selectedT9Syllable = ""
    }

    fun input(value: String?) {
        if (value.isNullOrEmpty()) return
        if (query().length + value.length > 80) return
        if (mode == Mode.PINYIN && value.startsWith("t9:") && value.length == 4 && value[3] in '2'..'9') {
            if (composition.isNotEmpty() && !RX_T9_DIGITS.matcher(composition).matches()) {
                committed += composition
                composition = ""
            }
            composition += value[3]
            selectedT9Syllable = ""
            return
        }
        selectedT9Syllable = ""
        if (mode == Mode.PINYIN && RX_LOWER_ALPHA.matcher(value).matches()) {
            if (composition.isNotEmpty() && RX_T9_DIGITS.matcher(composition).matches()) {
                committed += composition
                composition = ""
            }
            composition += value
        } else {
            if (composition.isNotEmpty()) {
                committed += composition
                composition = ""
            }
            committed += value
        }
    }

    fun backspace() {
        selectedT9Syllable = ""
        if (composition.isNotEmpty()) {
            composition = composition.substring(0, composition.length - 1)
        } else if (committed.isNotEmpty()) {
            committed = committed.substring(0, committed.offsetByCodePoints(committed.length, -1))
        }
    }

    fun candidates(): List<Candidate> {
        val out = ArrayList<Candidate>(24)
        if (composition.isEmpty() || mode != Mode.PINYIN) return out
        if (RX_T9_DIGITS.matcher(composition).matches()) {
            return t9Candidates(composition)
        }
        val seen = HashSet<String>(32)

        // 1. Exact full-pinyin multi-syllable phrase matches (e.g. "santi" -> "三体")
        val exactPhrases = fullPhrases[composition]
        if (exactPhrases != null) {
            for (phrase in exactPhrases) {
                if (seen.add(phrase)) {
                    out.add(Candidate(phrase, composition))
                    if (out.size >= 10) break
                }
            }
        }

        // 2. Initial-letter abbreviation (简拼) matches for 2..6 initials (e.g. "qyn" -> "庆余年")
        if (composition.length in 2..6) {
            val abbrList = abbrPhrases[composition]
            if (abbrList != null) {
                var added = 0
                for (phrase in abbrList) {
                    if (seen.add(phrase)) {
                        out.add(Candidate(phrase, composition))
                        added++
                        if (added >= 6 || out.size >= 14) break
                    }
                }
            }
        }

        // 3. Longest prefix phrase match (if user typed extra letters after a known phrase)
        if (composition.length >= 4 && out.size < 8) {
            var prefixLen = composition.length - 1
            while (prefixLen >= 3 && out.size < 10) {
                val prefix = composition.substring(0, prefixLen)
                val pList = fullPhrases[prefix]
                if (pList != null) {
                    for (phrase in pList) {
                        if (seen.add(phrase)) {
                            out.add(Candidate(phrase, prefix))
                            if (out.size >= 10) break
                        }
                    }
                    break
                }
                prefixLen--
            }
        }

        // 4. Unihan single-character syllable candidates (longest matching leading syllable)
        var key = composition
        while (key.isNotEmpty() && !dictionary.containsKey(key)) {
            key = key.substring(0, key.length - 1)
        }
        if (key.isNotEmpty()) {
            val chars = dictionary[key]
            if (chars != null) {
                var at = 0
                while (at < chars.length && out.size < 36) {
                    val cp = chars.codePointAt(at)
                    val ch = String(Character.toChars(cp))
                    if (seen.add(ch)) {
                        out.add(Candidate(ch, key))
                    }
                    at += Character.charCount(cp)
                }
            }
        }
        return out
    }

    private fun t9Candidates(digits: String): List<Candidate> {
        val idx = getOrBuildT9Index(dictionary, fullPhrases, abbrPhrases)
        val out = ArrayList<Candidate>(24)
        val seen = HashSet<String>(32)

        // 0. If user picked a specific T9 syllable filter (e.g. "san" for "726"), prioritize it
        val activeSyl = selectedT9Syllable
        if (activeSyl.isNotEmpty()) {
            val sylCode = wordToT9(activeSyl)
            if (sylCode.isNotEmpty() && digits.startsWith(sylCode)) {
                val chars = dictionary[activeSyl]
                if (chars != null) {
                    var at = 0
                    var taken = 0
                    while (at < chars.length && taken < 20 && out.size < 28) {
                        val cp = chars.codePointAt(at)
                        val ch = String(Character.toChars(cp))
                        if (seen.add(ch)) {
                            out.add(Candidate(ch, sylCode))
                            taken++
                        }
                        at += Character.charCount(cp)
                    }
                }
                return out
            }
        }

        // 1. Exact full-pinyin T9 phrase matches (e.g. 72684 -> 三体)
        idx.fullPhrases[digits]?.forEach { phrase ->
            if (seen.add(phrase)) {
                out.add(Candidate(phrase, digits))
                if (out.size >= 10) return@forEach
            }
        }

        // 2. Initial-letter (简拼) T9 matches for 2..6 digits (e.g. 796 -> 庆余年)
        if (digits.length in 2..6) {
            var added = 0
            idx.abbrPhrases[digits]?.forEach { phrase ->
                if (added < 6 && out.size < 16 && seen.add(phrase)) {
                    out.add(Candidate(phrase, digits))
                    added++
                }
            }
        }

        // 3. Longest T9 prefix phrase match
        if (digits.length >= 4 && out.size < 10) {
            var prefixLen = digits.length - 1
            while (prefixLen >= 3 && out.size < 12) {
                val prefix = digits.substring(0, prefixLen)
                val pList = idx.fullPhrases[prefix]
                if (pList != null) {
                    for (phrase in pList) {
                        if (seen.add(phrase)) {
                            out.add(Candidate(phrase, prefix))
                            if (out.size >= 12) break
                        }
                    }
                    break
                }
                prefixLen--
            }
        }

        // 4. Longest matching T9 single-character syllables (Unihan)
        var key = digits
        while (key.isNotEmpty() && !idx.syllables.containsKey(key)) {
            key = key.substring(0, key.length - 1)
        }
        if (key.isNotEmpty()) {
            val syllables = idx.syllables[key]
            if (syllables != null) {
                for (syl in syllables) {
                    val chars = dictionary[syl] ?: continue
                    var at = 0
                    var taken = 0
                    while (at < chars.length && taken < 8 && out.size < 36) {
                        val cp = chars.codePointAt(at)
                        val ch = String(Character.toChars(cp))
                        if (seen.add(ch)) {
                            out.add(Candidate(ch, key))
                            taken++
                        }
                        at += Character.charCount(cp)
                    }
                    if (out.size >= 36) break
                }
            }
        }
        return out
    }

    fun select(candidate: Candidate?) {
        if (candidate != null && composition.startsWith(candidate.syllable)) {
            committed += candidate.text
            composition = composition.substring(candidate.syllable.length)
            selectedT9Syllable = ""
        }
    }

    fun space() {
        val list = candidates()
        if (list.isNotEmpty()) select(list[0])
        else input(" ")
    }

    fun isT9Composing(): Boolean =
        mode == Mode.PINYIN && composition.isNotEmpty() && RX_T9_DIGITS.matcher(composition).matches()

    fun selectedT9Syllable(): String = selectedT9Syllable

    fun selectT9Syllable(syllable: String?) {
        val next = syllable?.trim().orEmpty()
        selectedT9Syllable = if (next == selectedT9Syllable) "" else next
    }

    fun t9Syllables(): List<String> {
        if (!isT9Composing()) return emptyList()
        val idx = getOrBuildT9Index(dictionary, fullPhrases, abbrPhrases)
        var key = composition
        while (key.isNotEmpty() && !idx.syllables.containsKey(key)) {
            key = key.substring(0, key.length - 1)
        }
        if (key.isEmpty()) return emptyList()
        val list = idx.syllables[key] ?: return emptyList()
        if (list.size <= 1) return list
        return list
            .sortedByDescending { dictionary[it]?.length ?: 0 }
            .take(8)
    }

    /**
     * Best query string for live online title autocomplete (Douban / iQIYI / TMDB).
     * Never sends raw T9 digit sequences (e.g. "796") directly to remote suggestion APIs;
     * instead resolves the top T9/Pinyin candidate (e.g. "庆余年") when composing.
     */
    fun effectiveSuggestQuery(): String {
        if (composition.isEmpty()) return committed.trim()
        if (mode != Mode.PINYIN) return (committed + composition).trim()
        val top = candidates().firstOrNull()?.text
        if (!top.isNullOrEmpty()) return (committed + top).trim()
        if (isT9Composing()) return committed.trim()
        return (committed + composition).trim()
    }

    /**
     * Auto-commits the top candidate when submitting a search while Pinyin/T9 composition is active,
     * so the input field reflects the resolved Chinese title instead of raw T9 digits.
     */
    fun commitTopCandidateIfComposing(): Boolean {
        if (composition.isEmpty() || mode != Mode.PINYIN) return false
        val top = candidates().firstOrNull() ?: return false
        select(top)
        if (composition.isNotEmpty() && isT9Composing()) {
            // Drain any remaining T9 composition cleanly if user pressed Submit directly.
            val next = candidates().firstOrNull()
            if (next != null) select(next)
            if (isT9Composing()) {
                composition = ""
                selectedT9Syllable = ""
            }
        }
        return true
    }

    private class T9Index(
        val fullPhrases: Map<String, List<String>>,
        val abbrPhrases: Map<String, List<String>>,
        val syllables: Map<String, List<String>>,
    )

    companion object {
        private val RX_LOWER_ALPHA: Pattern = Pattern.compile("[a-z]+")
        private val RX_T9_DIGITS: Pattern = Pattern.compile("[2-9]+")

        @Volatile
        private var cachedT9Index: T9Index? = null

        @Volatile
        private var cachedT9SourceSize: Int = -1

        private fun letterToT9(ch: Char): Char = when (ch) {
            'a', 'b', 'c' -> '2'
            'd', 'e', 'f' -> '3'
            'g', 'h', 'i' -> '4'
            'j', 'k', 'l' -> '5'
            'm', 'n', 'o' -> '6'
            'p', 'q', 'r', 's' -> '7'
            't', 'u', 'v' -> '8'
            'w', 'x', 'y', 'z' -> '9'
            else -> '0'
        }

        private fun wordToT9(word: String): String {
            val sb = StringBuilder(word.length)
            for (i in 0 until word.length) {
                val d = letterToT9(word[i])
                if (d == '0') return ""
                sb.append(d)
            }
            return sb.toString()
        }

        private fun getOrBuildT9Index(
            dict: Map<String, String>,
            full: Map<String, List<String>>,
            abbr: Map<String, List<String>>,
        ): T9Index {
            val sig = dict.size * 31 + full.size * 7 + abbr.size
            val existing = cachedT9Index
            if (existing != null && cachedT9SourceSize == sig) return existing

            val t9Full = HashMap<String, ArrayList<String>>(full.size)
            for ((py, list) in full) {
                val code = wordToT9(py)
                if (code.isEmpty()) continue
                var bucket = t9Full[code]
                if (bucket == null) {
                    bucket = ArrayList(8)
                    t9Full[code] = bucket
                }
                for (item in list) {
                    if (bucket.size >= 14) break
                    if (!bucket.contains(item)) bucket.add(item)
                }
            }

            val t9Abbr = HashMap<String, ArrayList<String>>(abbr.size)
            for ((py, list) in abbr) {
                val code = wordToT9(py)
                if (code.isEmpty()) continue
                var bucket = t9Abbr[code]
                if (bucket == null) {
                    bucket = ArrayList(8)
                    t9Abbr[code] = bucket
                }
                for (item in list) {
                    if (bucket.size >= 10) break
                    if (!bucket.contains(item)) bucket.add(item)
                }
            }

            val t9Syl = HashMap<String, ArrayList<String>>(256)
            for (syl in dict.keys) {
                val code = wordToT9(syl)
                if (code.isEmpty()) continue
                var bucket = t9Syl[code]
                if (bucket == null) {
                    bucket = ArrayList(4)
                    t9Syl[code] = bucket
                }
                bucket.add(syl)
            }

            val built = T9Index(t9Full, t9Abbr, t9Syl)
            cachedT9Index = built
            cachedT9SourceSize = sig
            return built
        }
        private const val MAX_PHRASES_PER_KEY = 10
        private const val MAX_ABBR_PER_KEY = 8

        @Volatile
        private var sharedDictionary: Map<String, String>? = null

        @Volatile
        private var sharedFullPhrases: Map<String, List<String>> = Collections.emptyMap()

        @Volatile
        private var sharedAbbrPhrases: Map<String, List<String>> = Collections.emptyMap()

        @Volatile
        private var sharedPhrasesLoaded: Boolean = false

        @JvmStatic
        @Throws(IOException::class)
        fun loadDictionary(input: InputStream): Map<String, String> {
            val map = HashMap<String, String>(512)
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.startsWith("#")) continue
                    val at = line.indexOf('\t')
                    if (at > 0) map[line.substring(0, at)] = line.substring(at + 1)
                }
            }
            return Collections.unmodifiableMap(map)
        }

        @JvmStatic
        fun hasWarmSharedDictionary(): Boolean = sharedDictionary != null

        @JvmStatic
        @Throws(IOException::class)
        fun warmSharedDictionary(input: InputStream?) {
            if (sharedDictionary != null) {
                if (input != null) {
                    try {
                        input.close()
                    } catch (_: IOException) {
                    }
                }
                return
            }
            if (input == null) return
            val loaded = loadDictionary(input)
            if (sharedDictionary == null) {
                sharedDictionary = loaded
            }
        }

        /**
         * Warms the shared Apache-2.0 rime-pinyin-simp phrase lexicon + curated media title phrases
         * so [PinyinKeyboardModel] supports full-pinyin multi-syllable phrases and 简拼 abbreviations.
         */
        @JvmStatic
        fun warmSharedPhrases(rimeYamlInput: InputStream?, titlePhrasesInput: InputStream?) {
            if (sharedPhrasesLoaded) {
                try { rimeYamlInput?.close() } catch (_: IOException) {}
                try { titlePhrasesInput?.close() } catch (_: IOException) {}
                return
            }
            val fullBuckets = HashMap<String, ArrayList<PhraseEntry>>(16384)
            val abbrBuckets = HashMap<String, ArrayList<PhraseEntry>>(4096)

            fun addPhrase(word: String, rawPinyin: String, weight: Int) {
                if (word.length < 2 || word.length > 8) return
                val parts = rawPinyin.trim().split(' ')
                if (parts.size < 2) return
                val fullSb = StringBuilder(rawPinyin.length)
                val abbrSb = StringBuilder(parts.size)
                for (part in parts) {
                    if (part.isEmpty()) continue
                    val clean = part.lowercase()
                    fullSb.append(clean)
                    val first = clean[0]
                    if (first in 'a'..'z') abbrSb.append(first)
                }
                val fullKey = fullSb.toString()
                if (fullKey.length < 2) return
                var list = fullBuckets[fullKey]
                if (list == null) {
                    list = ArrayList(4)
                    fullBuckets[fullKey] = list
                }
                list.add(PhraseEntry(word, weight))

                val abbrKey = abbrSb.toString()
                if (abbrKey.length in 2..6 && weight >= 120) {
                    var aList = abbrBuckets[abbrKey]
                    if (aList == null) {
                        aList = ArrayList(4)
                        abbrBuckets[abbrKey] = aList
                    }
                    aList.add(PhraseEntry(word, weight))
                }
            }

            if (rimeYamlInput != null) {
                try {
                    BufferedReader(InputStreamReader(rimeYamlInput, StandardCharsets.UTF_8)).use { reader ->
                        var inBody = false
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!inBody) {
                                if (line.trim() == "...") inBody = true
                                continue
                            }
                            if (line.isEmpty() || line[0] == '#') continue
                            val tab1 = line.indexOf('\t')
                            if (tab1 <= 0) continue
                            val word = line.substring(0, tab1).trim()
                            if (word.length < 2) continue
                            val tab2 = line.indexOf('\t', tab1 + 1)
                            val pinyin = if (tab2 > tab1) line.substring(tab1 + 1, tab2) else line.substring(tab1 + 1)
                            val weight = if (tab2 > tab1) {
                                line.substring(tab2 + 1).trim().toIntOrNull() ?: 1
                            } else {
                                1
                            }
                            if (weight >= 2) {
                                addPhrase(word, pinyin, weight)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            // Curated film/TV title phrases get priority boost
            if (titlePhrasesInput != null) {
                try {
                    BufferedReader(InputStreamReader(titlePhrasesInput, StandardCharsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                            val tab1 = trimmed.indexOf('\t')
                            if (tab1 <= 0) continue
                            val word = trimmed.substring(0, tab1).trim()
                            val rest = trimmed.substring(tab1 + 1).trim()
                            val tab2 = rest.indexOf('\t')
                            val pinyin = if (tab2 > 0) rest.substring(0, tab2).trim() else rest
                            if (word.length >= 2 && pinyin.isNotEmpty()) {
                                addPhrase(word, pinyin, 500000)
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
            }

            fun finalizeBuckets(
                src: HashMap<String, ArrayList<PhraseEntry>>,
                cap: Int,
            ): Map<String, List<String>> {
                val out = HashMap<String, List<String>>(src.size)
                for ((k, entries) in src) {
                    if (entries.size > 1) {
                        entries.sortWith { a, b -> b.weight.compareTo(a.weight) }
                    }
                    val words = ArrayList<String>(minOf(cap, entries.size))
                    val dedup = HashSet<String>(minOf(cap, entries.size))
                    for (e in entries) {
                        if (dedup.add(e.text)) {
                            words.add(e.text)
                            if (words.size >= cap) break
                        }
                    }
                    out[k] = words
                }
                return Collections.unmodifiableMap(out)
            }

            sharedFullPhrases = finalizeBuckets(fullBuckets, MAX_PHRASES_PER_KEY)
            sharedAbbrPhrases = finalizeBuckets(abbrBuckets, MAX_ABBR_PER_KEY)
            sharedPhrasesLoaded = true
        }

        @JvmStatic
        fun fromWarmSharedDictionary(): PinyinKeyboardModel {
            val dict = sharedDictionary ?: throw IllegalStateException("Pinyin dictionary not warmed")
            return PinyinKeyboardModel(dict, sharedFullPhrases, sharedAbbrPhrases)
        }
    }
}
