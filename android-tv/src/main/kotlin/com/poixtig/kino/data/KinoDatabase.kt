// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Single-source-of-truth SQLite database for Kino Android TV.
 *
 * Uses Write-Ahead Logging (WAL) with `PRAGMA synchronous = NORMAL` for ACID crash safety on
 * sudden TV power-off and lock-free concurrent reads during 4K HDR / ISO playback.
 * Zero external ORM dependencies; 100% native Android SDK API 23+.
 */
internal class KinoDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    init {
        try {
            setWriteAheadLoggingEnabled(true)
        } catch (_: Throwable) {
        }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        try {
            db.enableWriteAheadLogging()
        } catch (_: Throwable) {
        }
        execPragma(db, "PRAGMA synchronous = NORMAL")
        execPragma(db, "PRAGMA temp_store = MEMORY")
        execPragma(db, "PRAGMA foreign_keys = ON")
        execPragma(db, "PRAGMA busy_timeout = 3000")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_DB_META (
                meta_key TEXT PRIMARY KEY NOT NULL,
                meta_value TEXT NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_WATCH_HISTORY (
                site TEXT NOT NULL,
                video_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                poster TEXT NOT NULL DEFAULT '',
                line TEXT NOT NULL DEFAULT '',
                episode TEXT NOT NULL DEFAULT '',
                share_url TEXT NOT NULL DEFAULT '',
                ep_index INTEGER NOT NULL DEFAULT 0,
                position_ms INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (site, video_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_watch_history_updated ON $TABLE_WATCH_HISTORY(updated_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_FAVORITES (
                site TEXT NOT NULL,
                video_id TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                poster TEXT NOT NULL DEFAULT '',
                added_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (site, video_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_favorites_added ON $TABLE_FAVORITES(added_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_VIDEO_SKIP_MARKERS (
                site TEXT NOT NULL,
                video_id TEXT NOT NULL,
                intro_sec INTEGER NOT NULL DEFAULT 0,
                outro_sec INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (site, video_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_video_skip_updated ON $TABLE_VIDEO_SKIP_MARKERS(updated_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SEARCH_HISTORY (
                scope TEXT NOT NULL,
                query TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (scope, query)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_search_history_scope_updated ON $TABLE_SEARCH_HISTORY(scope, updated_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_KV_CACHE (
                namespace TEXT NOT NULL,
                cache_key TEXT NOT NULL,
                payload TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0,
                expires_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (namespace, cache_key)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_kv_cache_expires ON $TABLE_KV_CACHE(expires_at)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SERIES_SCRAPE_OVERRIDES (
                record_key TEXT PRIMARY KEY NOT NULL,
                payload_json TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_series_scrape_updated ON $TABLE_SERIES_SCRAPE_OVERRIDES(updated_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRACK_PREFERENCES (
                kind TEXT NOT NULL,
                record_key TEXT NOT NULL,
                disabled INTEGER NOT NULL DEFAULT 0,
                track_index INTEGER NOT NULL DEFAULT 0,
                label TEXT NOT NULL DEFAULT '',
                template TEXT NOT NULL DEFAULT '',
                lang_bucket TEXT NOT NULL DEFAULT '',
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (kind, record_key)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_track_prefs_kind_updated ON $TABLE_TRACK_PREFERENCES(kind, updated_at DESC)",
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_EXTERNAL_SUBTITLE_BINDINGS (
                record_key TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                provider TEXT NOT NULL DEFAULT '',
                url TEXT NOT NULL DEFAULT '',
                format TEXT NOT NULL DEFAULT 'srt',
                lang_label TEXT NOT NULL DEFAULT '',
                local_path TEXT NOT NULL DEFAULT '',
                delay_ms INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_ext_sub_updated ON $TABLE_EXTERNAL_SUBTITLE_BINDINGS(updated_at DESC)",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun isMetaFlagSet(key: String): Boolean {
        val db = readableDatabase
        db.query(
            TABLE_DB_META,
            arrayOf("meta_value"),
            "meta_key = ?",
            arrayOf(key),
            null,
            null,
            null,
            "1",
        ).use { cursor ->
            return cursor.moveToFirst() && cursor.getString(0) == "1"
        }
    }

    fun setMetaFlag(db: SQLiteDatabase, key: String, value: String = "1") {
        val cv = ContentValues(2).apply {
            put("meta_key", key)
            put("meta_value", value)
        }
        db.insertWithOnConflict(TABLE_DB_META, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    inline fun <T> inTransaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    private fun execPragma(db: SQLiteDatabase, sql: String) {
        try {
            db.rawQuery(sql, null).use { }
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val DB_NAME = "kino_app.db"
        const val DB_VERSION = 2

        const val TABLE_DB_META = "db_meta"
        const val TABLE_WATCH_HISTORY = "watch_history"
        const val TABLE_FAVORITES = "favorites"
        const val TABLE_VIDEO_SKIP_MARKERS = "video_skip_markers"
        const val TABLE_SEARCH_HISTORY = "search_history"
                const val TABLE_KV_CACHE = "kv_cache"
        const val TABLE_SERIES_SCRAPE_OVERRIDES = "series_scrape_overrides"
        const val TABLE_TRACK_PREFERENCES = "track_preferences"
        const val TABLE_EXTERNAL_SUBTITLE_BINDINGS = "external_subtitle_bindings"

        @Volatile
        private var instance: KinoDatabase? = null

        @JvmStatic
        fun getInstance(context: Context): KinoDatabase {
            val existing = instance
            if (existing != null) return existing
            return synchronized(this) {
                instance ?: KinoDatabase(context.applicationContext).also { instance = it }
            }
        }
    }
}
