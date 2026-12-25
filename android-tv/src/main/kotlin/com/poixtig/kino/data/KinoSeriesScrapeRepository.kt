// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.SeriesScrapeStore
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * SQLite-backed repository for per-series metadata/artwork scraping overrides
 * (`SeriesScrapeStore.OverrideRecord`), replacing full-blob SharedPreferences rewrites
 * with incremental row-level WAL upserts and deletes.
 */
internal object KinoSeriesScrapeRepository {
    private const val LEGACY_PREF_FILE = "series_scrape_overrides"
    private const val LEGACY_PREF_KEY = "records_v1"
    private const val META_MIGRATED = "migrated_series_scrape_v1"
    private const val MAX_ENTRIES = 300

    private val migrated = AtomicBoolean(false)
    private val lastPersistedJson = HashMap<String, String>()

    @JvmStatic
    fun ensureMigrated(context: Context) {
        if (migrated.get()) return
        synchronized(this) {
            if (migrated.get()) return
            val dbHelper = KinoDatabase.getInstance(context)
            if (dbHelper.isMetaFlagSet(META_MIGRATED)) {
                migrated.set(true)
                return
            }
            val legacyRaw = try {
                context.applicationContext
                    .getSharedPreferences(LEGACY_PREF_FILE, Context.MODE_PRIVATE)
                    .getString(LEGACY_PREF_KEY, "")
            } catch (_: Throwable) {
                ""
            }
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    if (!legacyRaw.isNullOrBlank()) {
                        val parsed = SeriesScrapeStore.parseMapJson(legacyRaw)
                        val baseNow = System.currentTimeMillis()
                        var idx = 0
                        for ((k, rec) in parsed) {
                            if (k.isBlank()) continue
                            val ts = if (rec.updatedAt > 0L) rec.updatedAt else baseNow + idx
                            idx++
                            try {
                                upsertRow(db, k, rec.toJson().toString(), ts)
                            } catch (_: Throwable) {
                            }
                        }
                        pruneRows(db, MAX_ENTRIES)
                    }
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            migrated.set(true)
        }
    }

    @JvmStatic
    fun loadAll(context: Context): LinkedHashMap<String, SeriesScrapeStore.OverrideRecord> {
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        val out = LinkedHashMap<String, SeriesScrapeStore.OverrideRecord>()
        val snapshot = HashMap<String, String>()
        db.query(
            KinoDatabase.TABLE_SERIES_SCRAPE_OVERRIDES,
            arrayOf("record_key", "payload_json", "updated_at"),
            null,
            null,
            null,
            null,
            "updated_at ASC",
            MAX_ENTRIES.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0) ?: continue
                val payload = c.getString(1) ?: continue
                if (key.isEmpty() || payload.isEmpty()) continue
                try {
                    val rec = SeriesScrapeStore.OverrideRecord.fromJson(key, JSONObject(payload))
                    if (rec != null) {
                        val ts = c.getLong(2)
                        if (rec.updatedAt <= 0L && ts > 0L) rec.updatedAt = ts
                        out[key] = rec
                        snapshot[key] = payload
                    }
                } catch (_: Throwable) {
                }
            }
        }
        synchronized(this) {
            lastPersistedJson.clear()
            lastPersistedJson.putAll(snapshot)
        }
        return out
    }

    @JvmStatic
    fun persistDiff(context: Context, map: Map<String, SeriesScrapeStore.OverrideRecord>) {
        ensureMigrated(context)
        val serialized = LinkedHashMap<String, Pair<String, Long>>(map.size)
        val now = System.currentTimeMillis()
        for ((k, rec) in map) {
            if (k.isBlank()) continue
            try {
                val json = rec.toJson().toString()
                val ts = if (rec.updatedAt > 0L) rec.updatedAt else now
                serialized[k] = Pair(json, ts)
            } catch (_: Throwable) {
            }
        }
        synchronized(this) {
            val toDelete = ArrayList<String>()
            for (oldKey in lastPersistedJson.keys) {
                if (!serialized.containsKey(oldKey)) {
                    toDelete.add(oldKey)
                }
            }
            val toUpsert = ArrayList<Triple<String, String, Long>>()
            for ((k, pair) in serialized) {
                if (lastPersistedJson[k] != pair.first) {
                    toUpsert.add(Triple(k, pair.first, pair.second))
                }
            }
            if (toDelete.isEmpty() && toUpsert.isEmpty()) return
            KinoDatabase.getInstance(context).inTransaction { db ->
                for (delKey in toDelete) {
                    db.delete(
                        KinoDatabase.TABLE_SERIES_SCRAPE_OVERRIDES,
                        "record_key = ?",
                        arrayOf(delKey),
                    )
                }
                for ((k, payload, ts) in toUpsert) {
                    upsertRow(db, k, payload, ts)
                }
                if (toUpsert.isNotEmpty()) {
                    pruneRows(db, MAX_ENTRIES)
                }
            }
            for (delKey in toDelete) {
                lastPersistedJson.remove(delKey)
            }
            for ((k, payload, _) in toUpsert) {
                lastPersistedJson[k] = payload
            }
        }
    }

    private fun upsertRow(db: SQLiteDatabase, key: String, payloadJson: String, updatedAt: Long) {
        val cv = ContentValues(3).apply {
            put("record_key", key)
            put("payload_json", payloadJson)
            put("updated_at", updatedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_SERIES_SCRAPE_OVERRIDES,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneRows(db: SQLiteDatabase, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_SERIES_SCRAPE_OVERRIDES}
            WHERE rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_SERIES_SCRAPE_OVERRIDES}
                ORDER BY updated_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf<Any>(limit),
        )
    }
}
