// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.KinoSubtitleTrackAndBindingSupport
import com.poixtig.kino.Prefs
import com.poixtig.kino.SubtitlePreferenceStore
import com.poixtig.kino.core.KinoSettingsRepository
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * SQLite-backed repository for per-series subtitle track preferences, audio track preferences,
 * and external subtitle bindings with automatic one-time lossless migration from SharedPreferences.
 */
internal object KinoTrackPreferenceRepository {
    private const val KIND_SUBTITLE = "subtitle"
    private const val KIND_AUDIO = "audio"
    private const val META_MIGRATED = "migrated_track_prefs_v1"
    private const val MAX_TRACK_ENTRIES = SubtitlePreferenceStore.MAX_ENTRIES
    private const val MAX_EXTERNAL_ENTRIES = SubtitlePreferenceStore.MAX_EXTERNAL_BINDINGS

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
            val legacySub = KinoSettingsRepository.readLegacyString(context, Prefs.VIDEO_SUBTITLE_RECORDS)
            val legacyAudio = KinoSettingsRepository.readLegacyString(context, Prefs.VIDEO_AUDIO_RECORDS)
            val legacyExt = KinoSettingsRepository.readLegacyString(context, Prefs.VIDEO_EXTERNAL_SUBTITLES)
            dbHelper.inTransaction { db ->
                if (!dbHelper.isMetaFlagSet(META_MIGRATED)) {
                    migrateTrackJson(db, KIND_SUBTITLE, legacySub)
                    migrateTrackJson(db, KIND_AUDIO, legacyAudio)
                    migrateExternalJson(db, legacyExt)
                    dbHelper.setMetaFlag(db, META_MIGRATED)
                }
            }
            migrated.set(true)
        }
    }

    @JvmStatic
    fun getSubtitle(context: Context, siteKey: String?, videoKey: String?): SubtitlePreferenceStore.Selection? =
        getTrack(context, KIND_SUBTITLE, siteKey, videoKey)

    @JvmStatic
    fun putSubtitle(
        context: Context,
        siteKey: String?,
        videoKey: String?,
        selection: SubtitlePreferenceStore.Selection?,
    ) {
        putTrack(context, KIND_SUBTITLE, siteKey, videoKey, selection)
    }

    @JvmStatic
    fun getAudio(context: Context, siteKey: String?, videoKey: String?): SubtitlePreferenceStore.Selection? =
        getTrack(context, KIND_AUDIO, siteKey, videoKey)

    @JvmStatic
    fun putAudio(
        context: Context,
        siteKey: String?,
        videoKey: String?,
        selection: SubtitlePreferenceStore.Selection?,
    ) {
        putTrack(context, KIND_AUDIO, siteKey, videoKey, selection)
    }

    @JvmStatic
    fun removeAudio(context: Context, siteKey: String?, videoKey: String?) {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_TRACK_PREFERENCES,
                "kind = ? AND record_key = ?",
                arrayOf(KIND_AUDIO, key),
            )
        }
    }

    @JvmStatic
    fun getExternalBinding(
        context: Context,
        siteKey: String?,
        videoKey: String?,
    ): SubtitlePreferenceStore.ExternalBinding? {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty()) return null
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS,
            arrayOf("title", "provider", "url", "format", "lang_label", "local_path", "delay_ms", "updated_at"),
            "record_key = ?",
            arrayOf(key),
            null,
            null,
            null,
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            val url = c.getString(2).orEmpty()
            val localPath = c.getString(5).orEmpty()
            if (url.isEmpty() && localPath.isEmpty()) return null
            return SubtitlePreferenceStore.ExternalBinding(
                c.getString(0),
                c.getString(1),
                url,
                c.getString(3),
                c.getString(4),
                localPath,
                c.getLong(6),
                c.getLong(7),
            )
        }
    }

    @JvmStatic
    fun putExternalBinding(
        context: Context,
        siteKey: String?,
        videoKey: String?,
        binding: SubtitlePreferenceStore.ExternalBinding?,
    ) {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty()) return
        ensureMigrated(context)
        if (binding == null) {
            removeExternalBinding(context, siteKey, videoKey)
            return
        }
        KinoDatabase.getInstance(context).inTransaction { db ->
            upsertExternalRow(db, key, binding)
            pruneExternalRows(db, MAX_EXTERNAL_ENTRIES)
        }
    }

    @JvmStatic
    fun removeExternalBinding(context: Context, siteKey: String?, videoKey: String?) {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty()) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS,
                "record_key = ?",
                arrayOf(key),
            )
        }
    }

    @JvmStatic
    fun exportExternalBindingsJson(context: Context): String {
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        val arr = JSONArray()
        db.query(
            KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS,
            arrayOf("record_key", "title", "provider", "url", "format", "lang_label", "local_path", "delay_ms", "updated_at"),
            null,
            null,
            null,
            null,
            "updated_at ASC",
            MAX_EXTERNAL_ENTRIES.toString(),
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0).orEmpty()
                if (key.isEmpty()) continue
                val b = SubtitlePreferenceStore.ExternalBinding(
                    c.getString(1),
                    c.getString(2),
                    c.getString(3),
                    c.getString(4),
                    c.getString(5),
                    c.getString(6),
                    c.getLong(7),
                    c.getLong(8),
                )
                try {
                    arr.put(b.toJson(key, true))
                } catch (_: Throwable) {
                }
            }
        }
        return arr.toString()
    }

    @JvmStatic
    fun importExternalBindingsJson(context: Context, rawJson: String?) {
        ensureMigrated(context)
        val map = KinoSubtitleTrackAndBindingSupport.parseExternalMap(rawJson)
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS, null, null)
            for ((k, b) in map) {
                if (k.isNotEmpty()) {
                    upsertExternalRow(db, k, b)
                }
            }
            pruneExternalRows(db, MAX_EXTERNAL_ENTRIES)
        }
    }

    private fun getTrack(
        context: Context,
        kind: String,
        siteKey: String?,
        videoKey: String?,
    ): SubtitlePreferenceStore.Selection? {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty()) return null
        ensureMigrated(context)
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_TRACK_PREFERENCES,
            arrayOf("disabled", "track_index", "label", "template", "lang_bucket"),
            "kind = ? AND record_key = ?",
            arrayOf(kind, key),
            null,
            null,
            null,
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            return SubtitlePreferenceStore.Selection(
                c.getInt(0) != 0,
                c.getInt(1),
                c.getString(2),
                c.getString(3),
                c.getString(4),
            )
        }
    }

    private fun putTrack(
        context: Context,
        kind: String,
        siteKey: String?,
        videoKey: String?,
        selection: SubtitlePreferenceStore.Selection?,
    ) {
        val key = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (key.isEmpty() || selection == null) return
        ensureMigrated(context)
        KinoDatabase.getInstance(context).inTransaction { db ->
            upsertTrackRow(db, kind, key, selection, System.currentTimeMillis())
            pruneTrackRows(db, kind, MAX_TRACK_ENTRIES)
        }
    }

    private fun migrateTrackJson(db: SQLiteDatabase, kind: String, rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        try {
            val arr = JSONArray(rawJson)
            val baseNow = System.currentTimeMillis()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("k", "")
                if (key.isEmpty()) continue
                val sel = SubtitlePreferenceStore.Selection.fromJson(obj) ?: continue
                upsertTrackRow(db, kind, key, sel, baseNow + i)
            }
            pruneTrackRows(db, kind, MAX_TRACK_ENTRIES)
        } catch (_: Throwable) {
        }
    }

    private fun migrateExternalJson(db: SQLiteDatabase, rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        val map = KinoSubtitleTrackAndBindingSupport.parseExternalMap(rawJson)
        for ((k, b) in map) {
            if (k.isNotEmpty()) {
                upsertExternalRow(db, k, b)
            }
        }
        pruneExternalRows(db, MAX_EXTERNAL_ENTRIES)
    }

    private fun upsertTrackRow(
        db: SQLiteDatabase,
        kind: String,
        key: String,
        sel: SubtitlePreferenceStore.Selection,
        updatedAt: Long,
    ) {
        val cv = ContentValues(8).apply {
            put("kind", kind)
            put("record_key", key)
            put("disabled", if (sel.disabled) 1 else 0)
            put("track_index", sel.trackIndex)
            put("label", sel.label)
            put("template", sel.template)
            put("lang_bucket", sel.langBucket)
            put("updated_at", updatedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_TRACK_PREFERENCES,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneTrackRows(db: SQLiteDatabase, kind: String, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_TRACK_PREFERENCES}
            WHERE kind = ? AND rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_TRACK_PREFERENCES}
                WHERE kind = ?
                ORDER BY updated_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf<Any>(kind, kind, limit),
        )
    }

    private fun upsertExternalRow(
        db: SQLiteDatabase,
        key: String,
        b: SubtitlePreferenceStore.ExternalBinding,
    ) {
        val cv = ContentValues(9).apply {
            put("record_key", key)
            put("title", b.title)
            put("provider", b.provider)
            put("url", b.url)
            put("format", b.format)
            put("lang_label", b.langLabel)
            put("local_path", b.localPath)
            put("delay_ms", b.delayMs)
            put("updated_at", b.updatedAt)
        }
        db.insertWithOnConflict(
            KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS,
            null,
            cv,
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    private fun pruneExternalRows(db: SQLiteDatabase, limit: Int) {
        db.execSQL(
            """
            DELETE FROM ${KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS}
            WHERE rowid NOT IN (
                SELECT rowid FROM ${KinoDatabase.TABLE_EXTERNAL_SUBTITLE_BINDINGS}
                ORDER BY updated_at DESC
                LIMIT ?
            )
            """.trimIndent(),
            arrayOf<Any>(limit),
        )
    }
}
