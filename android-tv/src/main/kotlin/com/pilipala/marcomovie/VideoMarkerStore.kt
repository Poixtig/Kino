// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.Collections
import java.util.LinkedHashMap

private val RX_SHA256_HEX = Regex("[a-f0-9]{64}")
private val VALID_SCOPES = setOf("public", "private", "session")

/** Schema 2 is a sidecar. Legacy intro/outro seconds are never rewritten by this class. */
internal object VideoMarkerStore {
    const val MAX_RECORDS: Int = 500
    const val INHERIT: Int = 0
    const val NODE: Int = 1
    const val DISABLED: Int = 2

    internal class Identity(
        @JvmField val scope: String,
        @JvmField val config: String,
        @JvmField val site: String,
        @JvmField val video: String,
        @JvmField val episode: String,
        @JvmField val line: String
    ) {
        init {
            if (scope !in VALID_SCOPES) {
                throw IllegalArgumentException("scope")
            }
            for (s in arrayOf(config, site, video, episode, line)) {
                if (!RX_SHA256_HEX.matches(s)) {
                    throw IllegalArgumentException("identity")
                }
            }
        }

        fun key(): String = scope + config + site + video + episode + line
    }

    internal class Field(
        @JvmField val mode: Int,
        @JvmField val position: Long,
        @JvmField val duration: Long
    ) {
        init {
            if (mode < INHERIT ||
                mode > DISABLED ||
                position < 0L ||
                duration < 0L ||
                (mode == NODE && (position == 0L || (duration > 0L && position >= duration))) ||
                (mode != NODE && (position != 0L || duration != 0L))
            ) {
                throw IllegalArgumentException("marker range")
            }
        }

        /** Unknown/changed media duration never silently enables an absolute automatic jump. */
        fun automaticPosition(currentDuration: Long): Long {
            if (mode != NODE || duration <= 0L || currentDuration <= position) return 0L
            val delta = if (currentDuration >= duration) {
                currentDuration - duration
            } else {
                duration - currentDuration
            }
            return if (delta <= maxOf(2000L, duration / 100L)) position else 0L
        }

        companion object {
            @JvmStatic
            fun inherit(): Field = Field(INHERIT, 0L, 0L)
        }
    }

    internal class Record(
        @JvmField val identity: Identity,
        @JvmField val intro: Field,
        @JvmField val outro: Field
    ) {
        fun field(head: Boolean): Field = if (head) intro else outro
    }

    internal class Document(
        @JvmField val revision: Long,
        records: Map<String, Record>
    ) {
        @JvmField
        val records: Map<String, Record> = Collections.unmodifiableMap(records)

        fun field(id: Identity, intro: Boolean): Field {
            val r = records[id.key()]
            return r?.field(intro) ?: Field.inherit()
        }
    }

    @Throws(Exception::class)
    private fun number(o: JSONObject, key: String): Long {
        val value = o.get(key)
        if (value !is Int && value !is Long) {
            throw IOException("integer required")
        }
        val n = (value as Number).toLong()
        if (n < 0L) throw IOException("negative value")
        return n
    }

    @Throws(Exception::class)
    private fun field(o: JSONObject, name: String): Field {
        val f = o.getJSONObject(name)
        val mode = number(f, "mode")
        if (mode > DISABLED.toLong()) throw IOException("unknown mode")
        return Field(mode.toInt(), number(f, "positionMs"), number(f, "durationMs"))
    }

    @JvmStatic
    @Throws(IOException::class)
    fun read(raw: String?): Document {
        if (raw.isNullOrEmpty()) return Document(0L, LinkedHashMap())
        try {
            val o = JSONObject(raw)
            if (number(o, "schema") != 2L) throw IOException("unsupported schema")
            val revision = number(o, "revision")
            val array = o.getJSONArray("records")
            if (array.length() > MAX_RECORDS) throw IOException("record limit")
            val records = LinkedHashMap<String, Record>()
            for (i in 0 until array.length()) {
                val r = array.getJSONObject(i)
                val id = Identity(
                    r.getString("scope"),
                    r.getString("configId"),
                    r.getString("siteId"),
                    r.getString("videoId"),
                    r.getString("episodeId"),
                    r.getString("lineId")
                )
                val record = Record(id, field(r, "intro"), field(r, "outro"))
                if (records.put(id.key(), record) != null) {
                    throw IOException("duplicate identity")
                }
            }
            return Document(revision, records)
        } catch (invalid: Exception) {
            throw IOException("标记记录无法读取，原数据已保留", invalid)
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun update(
        raw: String?,
        expectedRevision: Long,
        id: Identity,
        intro: Boolean,
        value: Field
    ): String {
        val old = read(raw)
        if (old.revision != expectedRevision) throw IOException("标记已更改，请重新打开后再保存")
        if (old.revision == Long.MAX_VALUE) throw IOException("标记版本已达上限")
        val records = LinkedHashMap(old.records)
        val before = records[id.key()]
        if (before == null && records.size >= MAX_RECORDS) {
            throw IOException("标记已满500条；未淘汰旧记录或禁用状态")
        }
        records[id.key()] = Record(
            id,
            if (intro) value else before?.intro ?: Field.inherit(),
            if (intro) before?.outro ?: Field.inherit() else value
        )
        return try {
            val list = JSONArray()
            for (record in records.values) {
                val k = record.identity
                list.put(
                    JSONObject()
                        .put("scope", k.scope)
                        .put("configId", k.config)
                        .put("siteId", k.site)
                        .put("videoId", k.video)
                        .put("episodeId", k.episode)
                        .put("lineId", k.line)
                        .put("intro", json(record.intro))
                        .put("outro", json(record.outro))
                )
            }
            JSONObject()
                .put("schema", 2)
                .put("revision", old.revision + 1L)
                .put("records", list)
                .toString()
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    @Throws(JSONException::class)
    private fun json(field: Field): JSONObject =
        JSONObject()
            .put("mode", field.mode)
            .put("positionMs", field.position)
            .put("durationMs", field.duration)

    /** -1 means legacy semantics; zero means explicitly disabled or not yet confirmed. */
    @JvmStatic
    fun effective(field: Field, duration: Long): Long =
        if (field.mode == INHERIT) -1L else field.automaticPosition(duration)
}
