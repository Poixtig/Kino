// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.Cms
import com.poixtig.kino.Favorites
import com.poixtig.kino.Prefs
import com.poixtig.kino.core.KinoJsonCodec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * SQLite-backed repository for local favorites with O(1) indexed primary-key membership lookup
 * and automatic one-time lossless migration from SharedPreferences JSON.
 */
internal object KinoFavoritesRepository {
    private const val META_MIGRATED = "migrated_favorites_v1"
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
            val legacyRaw = com.poixtig.kino.core.KinoSettingsRepository.readLegacyString(context, Prefs.FAVORITES)
            val legacyEntries = if (!legacyRaw.isNullOrBlank()) {
                Favorites.read(legacyRaw)
            } else {
                emptyList()
            }
            val baseTs = System.currentTimeMillis()
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    legacyEntries.forEachIndexed { idx, entry ->
                        if (entry.site.isNotBlank() && entry.id.isNotBlank()) {
                            insertEntry(db, entry, baseTs - idx)
                        }
                    }
                    pruneToLimit(db, Favorites.LIMIT)
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            migrated.set(true)
        }
    }

    @JvmStatic
    fun getAll(context: Context): MutableList<Favorites.Entry> {
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        val out = ArrayList<Favorites.Entry>()
        db.query(
            KinoDatabase.TABLE_FAVORITES,
            arrayOf("site", "video_id", "title", "poster"),
            null,
            null,
            null,
            null,
            "added_at DESC",
            Favorites.LIMIT.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                val e = Favorites.Entry().apply {
                    site = c.getString(0) ?: ""
                    id = c.getString(1) ?: ""
                    title = c.getString(2) ?: ""
                    poster = c.getString(3) ?: ""
                }
                out.add(e)
            }
        }
        return out
    }

    @JvmStatic
    fun contains(context: Context, site: String?, videoId: String?): Boolean {
        if (site.isNullOrBlank() || videoId.isNullOrBlank()) return false
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_FAVORITES,
            arrayOf("1"),
            "site = ? AND video_id = ?",
            arrayOf(site, videoId),
            null,
            null,
            null,
            "1",
        ).use { c ->
            return c.moveToFirst()
        }
    }

    /**
     * Toggles favorite membership atomically. Returns `true` if now favorited, `false` if removed.
     */
    @JvmStatic
    fun toggle(context: Context, site: String?, video: Cms.Video?): Boolean {
        if (site.isNullOrBlank() || video == null) return false
        val targetId = video.id?.trim().orEmpty()
        if (targetId.isEmpty()) return false
        ensureMigrated(context)
        return KinoDatabase.getInstance(context).inTransaction { db ->
            val deleted = db.delete(
                KinoDatabase.TABLE_FAVORITES,
                "site = ? AND video_id = ?",
                arrayOf(site, targetId),
            )
            if (deleted > 0) {
                false
            } else {
                val e = Favorites.Entry().apply {
                    this.site = site
                    this.id = targetId
                    this.title = video.title ?: ""
                    this.poster = video.poster ?: ""
                }
                insertEntry(db, e, System.currentTimeMillis())
                pruneToLimit(db, Favorites.LIMIT)
                true
            }
        }
    }

    @JvmStatic
    fun remove(context: Context, site: String?, videoId: String?) {
        if (site.isNullOrBlank() || videoId.isNullOrBlank()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_FAVORITES,
                "site = ? AND video_id = ?",
                arrayOf(site, videoId),
            )
        }
    }

    @JvmStatic
    fun clear(context: Context) {
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_FAVORITES, null, null)
        }
    }

    @JvmStatic
    fun exportJson(context: Context): String {
        val entries = getAll(context)
        return KinoJsonCodec.encodeFavoritesList(entries, Favorites.LIMIT)
    }

    @JvmStatic
    fun importFromJson(context: Context, rawJson: String?) {
        ensureMigrated(context)
        val parsed = if (rawJson.isNullOrBlank()) emptyList() else Favorites.read(rawJson)
        val baseTs = System.currentTimeMillis()
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_FAVORITES, null, null)
            parsed.forEachIndexed { idx, entry ->
                if (entry.site.isNotBlank() && entry.id.isNotBlank()) {
                    insertEntry(db, entry, baseTs - idx)
                }
            }
            pruneToLimit(db, Favorites.LIMIT)
        }
    }

    private fun insertEntry(db: SQLiteDatabase, entry: Favorites.Entry, addedAt: Long) {
        val cv = ContentValues(5).apply {
            put("site", entry.site)
            put("video_id", entry.id)
            put("title", entry.title)
            put("poster", entry.poster)
            put("added_at", addedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_FAVORITES,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneToLimit(db: SQLiteDatabase, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_FAVORITES}
            WHERE rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_FAVORITES}
                ORDER BY added_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(limit),
        )
    }
}
