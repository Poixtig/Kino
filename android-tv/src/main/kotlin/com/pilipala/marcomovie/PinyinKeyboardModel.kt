// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.regex.Pattern

/** Local, character-based pinyin input; no OS input method or online candidate service. */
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

    @JvmField
    internal val dictionary: Map<String, String>

    @JvmField
    internal var committed: String = ""

    @JvmField
    internal var composition: String = ""

    @JvmField
    internal var mode: Mode = Mode.PINYIN

    @Throws(IOException::class)
    constructor(input: InputStream) {
        this.dictionary = loadDictionary(input)
    }

    private constructor(shared: Map<String, String>) {
        this.dictionary = shared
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
        val out = ArrayList<Candidate>()
        if (composition.isEmpty() || mode != Mode.PINYIN) return out
        var key = composition
        while (key.isNotEmpty() && !dictionary.containsKey(key)) {
            key = key.substring(0, key.length - 1)
        }
        if (key.isEmpty()) return out
        val chars = dictionary[key] ?: return out
        var at = 0
        while (at < chars.length) {
            val cp = chars.codePointAt(at)
            out.add(Candidate(String(Character.toChars(cp)), key))
            at += Character.charCount(cp)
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

        @Volatile
        private var sharedDictionary: Map<String, String>? = null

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

        @JvmStatic
        fun fromWarmSharedDictionary(): PinyinKeyboardModel {
            val dict = sharedDictionary ?: throw IllegalStateException("Pinyin dictionary not warmed")
            return PinyinKeyboardModel(dict)
        }
    }
}
