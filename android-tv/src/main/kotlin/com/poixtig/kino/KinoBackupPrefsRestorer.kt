// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import org.json.JSONObject
import java.io.IOException

/**
 * Restorable preferences snapshot builder and transactional preference/watch-history applier
 * extracted from [SettingsBackupEngine].
 */
internal object KinoBackupPrefsRestorer {

    private data class PrefChangeExpectation(val key: String, val expectedValue: Any)

    @JvmStatic
    fun hasAnyRestorablePrefKey(settings: JSONObject?): Boolean {
        if (settings == null) return false
        for (key in SettingsBackupEngine.KEYS) {
            if (settings.has(key) && !settings.isNull(key)) return true
        }
        for (dataKey in SettingsBackupEngine.RESTORE_DATA_KEYS) {
            if (settings.has(dataKey) && !settings.isNull(dataKey)) return true
        }
        return settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)
    }

    @JvmStatic
    fun buildRestorablePrefsJson(settings: JSONObject?): JSONObject? {
        if (settings == null || !hasAnyRestorablePrefKey(settings)) return null
        val out = JSONObject()
        try {
            for (key in SettingsBackupEngine.KEYS) {
                if (settings.has(key) && !settings.isNull(key)) {
                    val clean = Prefs.sanitizeSetting(key, settings.opt(key))
                    if (clean != null) out.put(key, clean)
                }
            }
            for (dataKey in SettingsBackupEngine.RESTORE_DATA_KEYS) {
                if (settings.has(dataKey) && !settings.isNull(dataKey)) {
                    val cleanData = Prefs.sanitizeUserData(dataKey, settings.opt(dataKey))
                    if (cleanData != null) out.put(dataKey, cleanData)
                }
            }
            if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
                val validatedHistory = WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY))
                if (validatedHistory != null) {
                    out.put(Prefs.WATCH_HISTORY, validatedHistory)
                }
            }
        } catch (_: Throwable) {
        }
        return if (out.length() > 0) out else null
    }

    private fun prefCurrentlyMatches(
        prefs: SharedPreferences,
        key: String,
        expectedValue: Any,
    ): Boolean {
        return try {
            when (expectedValue) {
                is Boolean -> prefs.getBoolean(key, !expectedValue) == expectedValue
                is Int -> {
                    val sentinel = if (expectedValue == Int.MIN_VALUE) 0 else Int.MIN_VALUE
                    prefs.getInt(key, sentinel) == expectedValue
                }
                is Float -> {
                    val sentinel = if (expectedValue == -999999f) -888888f else -999999f
                    java.lang.Float.compare(prefs.getFloat(key, sentinel), expectedValue) == 0
                }
                is String -> {
                    val sentinel = if (expectedValue.isEmpty()) "\u0000__kino_absent__" else ""
                    expectedValue == prefs.getString(key, sentinel)
                }
                else -> false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun recordPrefChangeIfDifferent(
        changed: MutableList<PrefChangeExpectation>?,
        prefs: SharedPreferences?,
        key: String?,
        newValue: Any?,
    ) {
        if (changed == null || prefs == null || key == null || newValue == null) return
        if (!prefCurrentlyMatches(prefs, key, newValue)) {
            changed.add(PrefChangeExpectation(key, newValue))
        }
    }

    private fun anyPrefChangeVisible(
        prefs: SharedPreferences?,
        changed: List<PrefChangeExpectation>?,
    ): Boolean {
        if (prefs == null || changed.isNullOrEmpty()) return false
        for (item in changed) {
            if (prefCurrentlyMatches(prefs, item.key, item.expectedValue)) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    @Throws(IOException::class)
    fun applyRestorablePrefsSnapshot(
        prefs: SharedPreferences?,
        settings: JSONObject?,
        syncCommit: Boolean,
        tx: ConfigLibrary.RestoreTransaction?,
    ) {
        if (settings == null || prefs == null) return
        val edit = try {
            prefs.edit()
        } catch (npe: NullPointerException) {
            if (!hasAnyRestorablePrefKey(settings)) return
            throw npe
        } ?: return

        val changed = if (tx != null) ArrayList<PrefChangeExpectation>() else null
        for (key in SettingsBackupEngine.KEYS) {
            val clean = Prefs.sanitizeSetting(key, settings.opt(key))
            when (clean) {
                is Boolean -> {
                    edit.putBoolean(key, clean)
                    recordPrefChangeIfDifferent(changed, prefs, key, clean)
                }
                is Float -> {
                    edit.putFloat(key, clean)
                    recordPrefChangeIfDifferent(changed, prefs, key, clean)
                }
                is Int -> {
                    edit.putInt(key, clean)
                    recordPrefChangeIfDifferent(changed, prefs, key, clean)
                }
            }
        }
        for (dataKey in SettingsBackupEngine.RESTORE_DATA_KEYS) {
            if (settings.has(dataKey)) {
                val cleanData = Prefs.sanitizeUserData(dataKey, settings.opt(dataKey))
                if (cleanData != null) {
                    edit.putString(dataKey, cleanData)
                    recordPrefChangeIfDifferent(changed, prefs, dataKey, cleanData)
                }
            }
        }
        var validatedHistory: String? = null
        if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
            validatedHistory = WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY))
            if (validatedHistory == null) {
                AppLog.w("WatchHistory", "Rejected malformed watch_history during backup restore", null)
            }
        }
        synchronized(WatchHistory.PERSISTENCE_LOCK) {
            if (validatedHistory != null || settings.has(Prefs.FAVORITES)) {
                WatchHistory.bumpRestoreEpoch()
            }
            if (validatedHistory != null) {
                WatchHistory.setCorrupted(false)
                edit.putString(Prefs.WATCH_HISTORY, validatedHistory)
                edit.putBoolean(WatchHistory.CORRUPTED_PREF, false)
                recordPrefChangeIfDifferent(changed, prefs, Prefs.WATCH_HISTORY, validatedHistory)
            }
            val commitTxId =
                if (tx != null && !tx.txId.isNullOrEmpty()) {
                    tx.txId
                } else {
                    settings.optString(ConfigLibrary.RESTORE_TX_META_KEY, "")
                }
            if (!commitTxId.isNullOrEmpty()) {
                edit.putString(ConfigLibrary.RESTORE_TX_APPLIED_ID_PREF, commitTxId)
            }
            if (tx != null && !changed.isNullOrEmpty()) {
                val snapshot = ArrayList(changed)
                tx.setPrefsVisibilityProbe { anyPrefChangeVisible(prefs, snapshot) }
            }
            var persisted = false
            try {
                if (syncCommit) {
                    if (!edit.commit()) {
                        throw IOException("写入偏好与观看历史失败，已回滚原数据")
                    }
                } else {
                    edit.apply()
                }
                persisted = true
            } finally {
                if (!persisted && tx != null) {
                    tx.setPrefsVisibilityProbe(null)
                    tx.setPrefsVisible(false)
                }
            }
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun restoreSettingsPreferencesOnly(
        a: com.poixtig.kino.core.KinoAppHost?,
        settings: JSONObject?,
        tx: ConfigLibrary.RestoreTransaction?,
    ) {
        val prefs = a?.hostPrefs ?: return
        if (settings == null) return
        applyRestorablePrefsSnapshot(prefs, settings, a.uiHandler != null, tx)
        val ctx = a as? android.content.Context
        if (ctx != null) {
            try {
                if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
                    val vh = WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY))
                    if (vh != null) {
                        com.poixtig.kino.data.KinoWatchHistoryRepository.importFromJson(ctx, vh)
                    }
                }
                if (settings.has(Prefs.FAVORITES) && !settings.isNull(Prefs.FAVORITES)) {
                    val cleanFav = Prefs.sanitizeSetting(Prefs.FAVORITES, settings.opt(Prefs.FAVORITES)) as? String
                    if (cleanFav != null) {
                        com.poixtig.kino.data.KinoFavoritesRepository.importFromJson(ctx, cleanFav)
                    }
                }
                if (settings.has(Prefs.GLOBAL_SEARCH_HISTORY) && !settings.isNull(Prefs.GLOBAL_SEARCH_HISTORY)) {
                    val cleanSearch = Prefs.sanitizeSetting(Prefs.GLOBAL_SEARCH_HISTORY, settings.opt(Prefs.GLOBAL_SEARCH_HISTORY)) as? String
                    if (cleanSearch != null) {
                        com.poixtig.kino.data.KinoSearchHistoryRepository.importFromJson(ctx, cleanSearch)
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }
}
