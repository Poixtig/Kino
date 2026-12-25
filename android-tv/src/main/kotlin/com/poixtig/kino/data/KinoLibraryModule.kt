// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.poixtig.kino.core.KinoExecutors

/**
 * General-purpose TTL-aware SQLite key-value cache and unified data-layer module bootstrap.
 */
internal object KinoKvCacheRepository {
    @JvmStatic
    fun get(context: Context, namespace: String, key: String, nowMs: Long = System.currentTimeMillis()): String? {
        if (namespace.isBlank() || key.isBlank()) return null
        val db = KinoDatabase.getInstance(context).readableDatabase
        db.query(
            KinoDatabase.TABLE_KV_CACHE,
            arrayOf("payload", "expires_at"),
            "namespace = ? AND cache_key = ?",
            arrayOf(namespace, key),
            null,
            null,
            null,
            "1",
        ).use { c ->
            if (!c.moveToFirst()) return null
            val expiresAt = c.getLong(1)
            if (expiresAt > 0L && expiresAt < nowMs) return null
            return c.getString(0)
        }
    }

    @JvmStatic
    fun put(
        context: Context,
        namespace: String,
        key: String,
        payload: String,
        ttlMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (namespace.isBlank() || key.isBlank()) return
        val expiresAt = if (ttlMs > 0L) nowMs + ttlMs else 0L
        KinoDatabase.getInstance(context).inTransaction { db ->
            val cv = ContentValues(5).apply {
                put("namespace", namespace)
                put("cache_key", key)
                put("payload", payload)
                put("updated_at", nowMs)
                put("expires_at", expiresAt)
            }
            db.insertWithOnConflict(
                KinoDatabase.TABLE_KV_CACHE,
                null,
                cv,
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    @JvmStatic
    fun pruneExpired(context: Context, nowMs: Long = System.currentTimeMillis()) {
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_KV_CACHE,
                "expires_at > 0 AND expires_at < ?",
                arrayOf(nowMs.toString()),
            )
        }
    }

    @JvmStatic
    fun clearNamespace(context: Context, namespace: String) {
        if (namespace.isBlank()) return
        KinoDatabase.getInstance(context).inTransaction { db ->
            db.delete(
                KinoDatabase.TABLE_KV_CACHE,
                "namespace = ?",
                arrayOf(namespace),
            )
        }
    }
}

/**
 * Modular data-layer entry point. Pre-warms SQLite WAL and runs idempotent one-time
 * SharedPreferences -> SQLite migrations off the main thread on startup.
 */
internal object KinoLibraryModule {
    @JvmStatic
    fun initAsync(context: Context) {
        val appCtx = context.applicationContext
        KinoExecutors.executeIo {
            try {
                KinoDatabase.getInstance(appCtx).writableDatabase
                KinoWatchHistoryRepository.ensureMigrated(appCtx)
                KinoFavoritesRepository.ensureMigrated(appCtx)
                KinoVideoSkipRepository.ensureMigrated(appCtx)
                KinoSearchHistoryRepository.ensureMigrated(appCtx)
                KinoSeriesScrapeRepository.ensureMigrated(appCtx)
                KinoTrackPreferenceRepository.ensureMigrated(appCtx)
                KinoKvCacheRepository.pruneExpired(appCtx)
            } catch (_: Throwable) {
            }
        }
    }
}
