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
    }

    fun set(value: String?) {
        committed = value ?: ""
        composition = ""
    }

    fun clear() {
        committed = ""
        composition = ""
    }

    fun input(value: String?) {
        if (value.isNullOrEmpty()) return
        if (query().length + value.length > 80) return
        if (mode == Mode.PINYIN && RX_LOWER_ALPHA.matcher(value).matches()) {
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
        if (composition.isNotEmpty()) {
            composition = composition.substring(0, composition.length - 1)
        } else if (committed.isNotEmpty()) {
            committed = committed.substring(0, committed.offsetByCodePoints(committed.length, -1))
        }
    }

    fun candidates(): List<Candidate> {
        val out = ArrayList<Candidate>(24)
        if (composition.isEmpty() || mode != Mode.PINYIN) return out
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

    fun select(candidate: Candidate?) {
        if (candidate != null && composition.startsWith(candidate.syllable)) {
            committed += candidate.text
            composition = composition.substring(candidate.syllable.length)
        }
    }

    fun space() {
        val list = candidates()
        if (list.isNotEmpty()) select(list[0])
        else input(" ")
    }

    companion object {
        private val RX_LOWER_ALPHA: Pattern = Pattern.compile("[a-z]+")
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
