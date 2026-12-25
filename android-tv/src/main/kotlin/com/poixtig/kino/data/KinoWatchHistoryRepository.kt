// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.Prefs
import com.poixtig.kino.WatchHistory
import com.poixtig.kino.core.KinoJsonCodec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SQLite-backed repository for device-local watch history.
 *
 * Performs automatic one-time lossless migration from legacy SharedPreferences JSON on first access
 * and maintains an in-memory snapshot cache for zero-jank UI reads.
 */
internal object KinoWatchHistoryRepository {
    private const val META_MIGRATED = "migrated_watch_history_v1"
    private val migrated = AtomicBoolean(false)
    private val cacheLock = Any()

    @Volatile
    private var cachedEntries: List<WatchHistory.Entry>? = null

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
            val legacyRaw = com.poixtig.kino.core.KinoSettingsRepository.readLegacyString(context, Prefs.WATCH_HISTORY)
            val legacyEntries = if (!legacyRaw.isNullOrBlank() && !WatchHistory.isMalformed(legacyRaw)) {
                WatchHistory.read(legacyRaw, null)
            } else {
                emptyList()
            }
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    for (entry in legacyEntries) {
                        if (WatchHistory.isValidEntry(entry)) {
                            insertEntry(db, entry)
                        }
                    }
                    pruneToLimit(db, WatchHistory.LIMIT)
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            invalidateCache()
            migrated.set(true)
        }
    }

    @JvmStatic
    fun invalidateCache() {
        synchronized(cacheLock) {
            cachedEntries = null
        }
    }

    @JvmStatic
    fun getAll(context: Context): List<WatchHistory.Entry> {
        ensureMigrated(context)
        synchronized(cacheLock) {
            val hit = cachedEntries
            if (hit != null) return hit
        }
        val db = KinoDatabase.getInstance(context).readableDatabase
        val out = ArrayList<WatchHistory.Entry>(WatchHistory.LIMIT)
        db.query(
            KinoDatabase.TABLE_WATCH_HISTORY,
            COLUMNS,
            null,
            null,
            null,
            null,
            "updated_at DESC",
            WatchHistory.LIMIT.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                val e = WatchHistory.Entry().apply {
                    site = c.getString(0)
                    id = c.getString(1)
                    title = c.getString(2)
                    poster = c.getString(3)
                    line = c.getString(4)
                    episode = c.getString(5)
                    shareUrl = c.getString(6)
                    index = c.getInt(7)
                    position = c.getInt(8)
                    duration = c.getInt(9)
                    updated = c.getLong(10)
                }
                out.add(e)
            }
        }
        synchronized(cacheLock) {
            cachedEntries = out
        }
        return out
    }

    @JvmStatic
    fun find(context: Context, site: String?, videoId: String?): WatchHistory.Entry? {
        if (site.isNullOrBlank() || videoId.isNullOrBlank()) return null
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_WATCH_HISTORY,
            COLUMNS,
            "site = ? AND video_id = ?",
            arrayOf(site, videoId),
            null,
            null,
            null,
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            return WatchHistory.Entry().apply {
                this.site = c.getString(0)
                this.id = c.getString(1)
                this.title = c.getString(2)
                this.poster = c.getString(3)
                this.line = c.getString(4)
                this.episode = c.getString(5)
                this.shareUrl = c.getString(6)
                this.index = c.getInt(7)
                this.position = c.getInt(8)
                this.duration = c.getInt(9)
                this.updated = c.getLong(10)
            }
        }
    }

    @JvmStatic
    fun upsert(context: Context, entry: WatchHistory.Entry) {
        if (!WatchHistory.isValidEntry(entry)) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            insertEntry(db, entry)
            pruneToLimit(db, WatchHistory.LIMIT)
        }
        invalidateCache()
    }

    @JvmStatic
    fun delete(context: Context, site: String?, videoId: String?) {
        if (site.isNullOrBlank() || videoId.isNullOrBlank()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_WATCH_HISTORY,
                "site = ? AND video_id = ?",
                arrayOf(site, videoId),
            )
        }
        invalidateCache()
    }

    @JvmStatic
    fun clear(context: Context) {
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_WATCH_HISTORY, null, null)
        }
        invalidateCache()
    }

    @JvmStatic
    fun replaceAll(context: Context, entries: List<WatchHistory.Entry>) {
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_WATCH_HISTORY, null, null)
            for (entry in entries) {
                if (WatchHistory.isValidEntry(entry)) {
                    insertEntry(db, entry)
                }
            }
            pruneToLimit(db, WatchHistory.LIMIT)
        }
        invalidateCache()
    }

    @JvmStatic
    fun exportJson(context: Context): String {
        val entries = getAll(context)
        return KinoJsonCodec.encodeWatchHistoryList(entries, WatchHistory.LIMIT)
    }

    @JvmStatic
    fun importFromJson(context: Context, rawJson: String?) {
        if (rawJson.isNullOrBlank()) {
            clear(context)
            return
        }
        if (WatchHistory.isMalformed(rawJson)) return
        val parsed = WatchHistory.read(rawJson, null)
        replaceAll(context, parsed)
    }

    private fun insertEntry(db: SQLiteDatabase, entry: WatchHistory.Entry) {
        val cv = ContentValues(11).apply {
            put("site", entry.site ?: "")
            put("video_id", entry.id ?: "")
            put("title", entry.title ?: "")
            put("poster", entry.poster ?: "")
            put("line", entry.line ?: "")
            put("episode", entry.episode ?: "")
            put("share_url", entry.shareUrl ?: "")
            put("ep_index", entry.index)
            put("position_ms", entry.position)
            put("duration_ms", entry.duration)
            put("updated_at", entry.updated)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_WATCH_HISTORY,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneToLimit(db: SQLiteDatabase, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_WATCH_HISTORY}
            WHERE rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_WATCH_HISTORY}
                ORDER BY updated_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(limit),
        )
    }

    private val COLUMNS = arrayOf(
        "site",
        "video_id",
        "title",
        "poster",
        "line",
        "episode",
        "share_url",
        "ep_index",
        "position_ms",
        "duration_ms",
        "updated_at",
    )
}
