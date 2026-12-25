// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.Prefs
import com.poixtig.kino.VideoSkipStore
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray

/**
 * SQLite-backed repository for per-video intro/outro skip markers (`(site, video_id)`).
 * Replaces full 500-item JSONArray scans in SharedPreferences with O(1) indexed SQLite lookups.
 */
internal object KinoVideoSkipRepository {
    private const val META_MIGRATED = "migrated_video_skip_v1"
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
            val legacyRaw = com.poixtig.kino.core.KinoSettingsRepository.readLegacyString(context, Prefs.VIDEO_SKIP_RECORDS)
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    if (!legacyRaw.isNullOrBlank()) {
                        try {
                            val arr = JSONArray(legacyRaw)
                            val now = System.currentTimeMillis()
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                val site = o.optString("site").trim()
                                val vid = o.optString("id").trim()
                                if (site.isEmpty() || vid.isEmpty() || site == "live") continue
                                val intro = VideoSkipStore.clampSkipSeconds(o.optInt("intro", 0))
                                val outro = VideoSkipStore.clampSkipSeconds(o.optInt("outro", 0))
                                val upd = o.optLong("updated", now - i)
                                if (intro > 0 || outro > 0) {
                                    upsertRow(db, site, vid, intro, outro, upd)
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    pruneToLimit(db, VideoSkipStore.MAX_ENTRIES)
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            migrated.set(true)
        }
    }

    @JvmStatic
    fun getIntro(context: Context, siteKey: String?, videoId: String?): Int =
        readColumn(context, siteKey, videoId, "intro_sec")

    @JvmStatic
    fun getOutro(context: Context, siteKey: String?, videoId: String?): Int =
        readColumn(context, siteKey, videoId, "outro_sec")

    @JvmStatic
    fun setSkip(
        context: Context,
        siteKey: String?,
        videoId: String?,
        intro: Boolean,
        seconds: Int,
        updatedMs: Long = System.currentTimeMillis(),
    ) {
        val s = siteKey?.trim().orEmpty()
        val v = videoId?.trim().orEmpty()
        if (s.isEmpty() || v.isEmpty() || s == "live") return
        ensureMigrated(context)
        val clamped = VideoSkipStore.clampSkipSeconds(seconds)
        KinoDatabase.getInstance(context).inTransaction { db ->
            var curIntro = 0
            var curOutro = 0
            db.query(
                KinoDatabase.TABLE_VIDEO_SKIP_MARKERS,
                arrayOf("intro_sec", "outro_sec"),
                "site = ? AND video_id = ?",
                arrayOf(s, v),
                null,
                null,
                null,
                "1",
            ).use { c ->
                if (c.moveToFirst()) {
                    curIntro = VideoSkipStore.clampSkipSeconds(c.getInt(0))
                    curOutro = VideoSkipStore.clampSkipSeconds(c.getInt(1))
                }
            }
            val nextIntro = if (intro) clamped else curIntro
            val nextOutro = if (intro) curOutro else clamped
            if (nextIntro <= 0 && nextOutro <= 0) {
                db.delete(
                    KinoDatabase.TABLE_VIDEO_SKIP_MARKERS,
                    "site = ? AND video_id = ?",
                    arrayOf(s, v),
                )
            } else {
                upsertRow(db, s, v, nextIntro, nextOutro, updatedMs)
                pruneToLimit(db, VideoSkipStore.MAX_ENTRIES)
            }
        }
    }

    @JvmStatic
    fun count(context: Context): Int {
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.rawQuery(
            "SELECT COUNT(*) FROM ${KinoDatabase.TABLE_VIDEO_SKIP_MARKERS} WHERE intro_sec > 0 OR outro_sec > 0",
            null,
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    @JvmStatic
    fun clearAll(context: Context) {
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_VIDEO_SKIP_MARKERS, null, null)
        }
    }

    private fun readColumn(context: Context, siteKey: String?, videoId: String?, column: String): Int {
        val s = siteKey?.trim().orEmpty()
        val v = videoId?.trim().orEmpty()
        if (s.isEmpty() || v.isEmpty() || s == "live") return 0
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_VIDEO_SKIP_MARKERS,
            arrayOf(column),
            "site = ? AND video_id = ?",
            arrayOf(s, v),
            null,
            null,
            null,
            "1",
        ).use { c ->
            return if (c.moveToFirst()) VideoSkipStore.clampSkipSeconds(c.getInt(0)) else 0
        }
    }

    private fun upsertRow(
        db: SQLiteDatabase,
        site: String,
        videoId: String,
        introSec: Int,
        outroSec: Int,
        updatedAt: Long,
    ) {
        val cv = ContentValues(5).apply {
            put("site", site)
            put("video_id", videoId)
            put("intro_sec", introSec)
            put("outro_sec", outroSec)
            put("updated_at", updatedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_VIDEO_SKIP_MARKERS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneToLimit(db: SQLiteDatabase, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_VIDEO_SKIP_MARKERS}
            WHERE rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_VIDEO_SKIP_MARKERS}
                ORDER BY updated_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf(limit),
        )
    }
}
