// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.Prefs
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray

/**
 * SQLite-backed repository for scoped search history (`global`, `live`, etc.) with automatic
 * one-time lossless migration from SharedPreferences.
 */
internal object KinoSearchHistoryRepository {
    const val SCOPE_GLOBAL = "global"
    private const val META_MIGRATED = "migrated_search_history_v1"
    private val migrated = AtomicBoolean(false)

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
            val legacyRaw = com.poixtig.kino.core.KinoSettingsRepository.readLegacyString(context, Prefs.GLOBAL_SEARCH_HISTORY)
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    if (!legacyRaw.isNullOrBlank()) {
                        try {
                            val arr = JSONArray(legacyRaw)
                            val now = System.currentTimeMillis()
                            for (i in 0 until arr.length()) {
                                val q = arr.optString(i).trim()
                                if (q.isNotEmpty()) {
                                    upsert(db, SCOPE_GLOBAL, q, now - i)
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            migrated.set(true)
        }
    }

    @JvmStatic
    fun load(context: Context, scope: String = SCOPE_GLOBAL, limit: Int = 8): MutableList<String> {
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        val out = ArrayList<String>(limit.coerceAtLeast(1))
        db.query(
            KinoDatabase.TABLE_SEARCH_HISTORY,
            arrayOf("query"),
            "scope = ?",
            arrayOf(scope),
            null,
            null,
            "updated_at DESC",
            limit.coerceAtLeast(1).toString(),
        ).use { c ->
            while (c.moveToNext()) {
                val q = c.getString(0)?.trim().orEmpty()
                if (q.isNotEmpty()) out.add(q)
            }
        }
        return out
    }

    @JvmStatic
    fun record(
        context: Context,
        rawQuery: String?,
        scope: String = SCOPE_GLOBAL,
        limit: Int = 8,
    ) {
        val q = rawQuery?.trim().orEmpty()
        if (q.isEmpty()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            upsert(db, scope, q, System.currentTimeMillis())
            db.execSQL(
                """
                DELETE FROM ${KinoDatabase.TABLE_SEARCH_HISTORY}
                WHERE scope = ? AND rowid NOT IN (
                    SELECT rowid FROM ${KinoDatabase.TABLE_SEARCH_HISTORY}
                    WHERE scope = ?
                    ORDER BY updated_at DESC
                    LIMIT ?
                )
                """.trimIndent(),
                arrayOf<Any>(scope, scope, limit.coerceAtLeast(1)),
            )
        }
    }

    @JvmStatic
    fun remove(context: Context, query: String, scope: String = SCOPE_GLOBAL) {
        val q = query.trim()
        if (q.isEmpty()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_SEARCH_HISTORY,
                "scope = ? AND query = ?",
                arrayOf(scope, q),
            )
        }
    }

    @JvmStatic
    fun clear(context: Context, scope: String = SCOPE_GLOBAL) {
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_SEARCH_HISTORY,
                "scope = ?",
                arrayOf(scope),
            )
        }
    }

    @JvmStatic
    fun exportJson(context: Context, scope: String = SCOPE_GLOBAL, limit: Int = 8): String {
        val list = load(context, scope, limit)
        val arr = JSONArray()
        for (q in list) arr.put(q)
        return arr.toString()
    }

    @JvmStatic
    fun importFromJson(context: Context, rawJson: String?, scope: String = SCOPE_GLOBAL, limit: Int = 8) {
        ensureMigrated(context)
        val items = ArrayList<String>()
        if (!rawJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(rawJson)
                val seen = LinkedHashSet<String>()
                for (i in 0 until arr.length()) {
                    val q = arr.optString(i).trim()
                    if (q.isNotEmpty() && seen.add(q)) {
                        items.add(q)
                        if (items.size >= limit.coerceAtLeast(1)) break
                    }
                }
            } catch (_: Throwable) {
            }
        }
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_SEARCH_HISTORY, "scope = ?", arrayOf(scope))
            val now = System.currentTimeMillis()
            for (i in items.indices) {
                upsert(db, scope, items[i], now - i)
            }
        }
    }

    private fun upsert(db: SQLiteDatabase, scope: String, query: String, updatedAt: Long) {
        val cv = ContentValues(3).apply {
            put("scope", scope)
            put("query", query)
            put("updated_at", updatedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_SEARCH_HISTORY,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }
}
