// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.Looper

/**
 * Async backup-restore worker dispatch and post-commit UI publication extracted from
 * [SettingsBackupEngine]. Guarantees [SettingsBackupEngine.BACKUP_RESTORE_IN_FLIGHT] is
 * always released even if executor dispatch throws or `a.ui.post(...)` returns false.
 */
internal object KinoBackupRestoreCoordinator {

    @JvmStatic
    fun startAsyncBackupRestore(
        a: MainActivity?,
        plan: SettingsBackupEngine.BackupRestorePlan?,
        preflightMs: Long,
        entrySource: String?,
        failureNotice: String?,
        observer: SettingsBackupEngine.BackupRestoreObserver?
    ): Boolean {
        if (a == null || plan == null) return false
        if (!SettingsBackupEngine.BACKUP_RESTORE_IN_FLIGHT.compareAndSet(false, true)) {
            plan.cleanupTempFiles()
            a.ui?.post { a.toast("正在后台还原备份，请稍候…") }
            return false
        }
        val oldScale = a.prefs?.getInt(Prefs.UI_SCALE_PERCENT, 100) ?: 100
        a.ui?.post {
            if (!a.isFinishing && !a.isDestroyed) {
                a.toast("正在后台还原备份，请稍候…")
            }
        }
        try {
            SettingsBackupEngine.BACKUP_RESTORE_EXECUTOR.execute {
                val commitThread = Thread.currentThread().name
                val commitStartNs = System.nanoTime()
                var commitRes: SettingsBackupEngine.BackupRestoreCommitResult? = null
                var commitErr: Throwable? = null
                try {
                    commitRes = SettingsBackupEngine.commitBackupRestoreOnWorker(a, plan)
                } catch (err: Throwable) {
                    commitErr = err
                    AppLog.w(
                        "Settings",
                        "async backup restore ($entrySource) failed",
                        err
                    )
                } finally {
                    plan.cleanupTempFiles()
                }
                val commitMs = maxOf(0L, (System.nanoTime() - commitStartNs) / 1_000_000L)
                val finalRes = commitRes
                val finalErr = commitErr
                val publishOnUi = Runnable {
                    val uiThread = Thread.currentThread().name
                    val uiStartNs = System.nanoTime()
                    var uiErr: Throwable? = null
                    val onMainThread = Looper.myLooper() == Looper.getMainLooper()
                    try {
                        if (finalErr != null) {
                            if (onMainThread && a.ui != null && !a.isFinishing && !a.isDestroyed) {
                                try {
                                    val safeFailureNotice =
                                        if (!failureNotice.isNullOrBlank()) failureNotice
                                        else "备份还原失败，已保留原数据。"
                                    a.notice(safeFailureNotice)
                                } catch (noticeErr: Throwable) {
                                    uiErr = noticeErr
                                }
                            }
                        } else if (finalRes != null) {
                            if (onMainThread || a.ui == null) {
                                uiErr = publishBackupRestoreUi(a, finalRes, oldScale)
                            }
                        }
                    } finally {
                        SettingsBackupEngine.BACKUP_RESTORE_IN_FLIGHT.set(false)
                    }
                    val uiMs = maxOf(0L, (System.nanoTime() - uiStartNs) / 1_000_000L)
                    val metrics = SettingsBackupEngine.BackupRestoreMetrics(
                        entrySource,
                        preflightMs,
                        commitMs,
                        commitThread,
                        uiMs,
                        uiThread,
                        finalRes != null && finalRes.committed,
                        finalErr?.toString() ?: "",
                        uiErr?.toString() ?: ""
                    )
                    observer?.onComplete(metrics)
                    SettingsBackupEngine.lastRestoreObserverForTest?.onComplete(metrics)
                }
                val ui = a.ui
                if (ui != null) {
                    if (!ui.post(publishOnUi)) {
                        publishOnUi.run()
                    }
                } else {
                    publishOnUi.run()
                }
            }
            return true
        } catch (rejected: Throwable) {
            plan.cleanupTempFiles()
            SettingsBackupEngine.BACKUP_RESTORE_IN_FLIGHT.set(false)
            AppLog.w("Settings", "async backup restore dispatch failed", rejected)
            return false
        }
    }

    @JvmStatic
    fun publishBackupRestoreUi(
        a: MainActivity?,
        result: SettingsBackupEngine.BackupRestoreCommitResult?,
        oldScale: Int
    ): Throwable? {
        if (a == null || result == null || !result.committed) return null
        return try {
            if (result.useMulti) {
                if (result.built != null) {
                    a.config = result.built.config
                    a.configOrigin = result.built.effectiveOrigin
                }
            } else if (result.legacyConfig != null) {
                a.config = result.legacyConfig
                a.configOrigin = result.origin ?: ""
            }
            a.invalidateWatchHistoryCache()
            CatalogScreen.invalidateTvHistoryHost(a)
            if (a.prefs != null) {
                try {
                    a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false)
                } catch (_: Throwable) {
                }
            }

            SettingsBackupEngine.restoreUiRefreshHookForTest?.run()

            if (result.settings != null &&
                result.settings.has(Prefs.WATCH_HISTORY) &&
                !result.settings.isNull(Prefs.WATCH_HISTORY) &&
                WatchHistory.validateBackupJson(result.settings.opt(Prefs.WATCH_HISTORY)) == null &&
                a.ui != null &&
                !a.isFinishing &&
                !a.isDestroyed
            ) {
                a.notice("备份中的观看历史格式错误，未能恢复观看历史。")
            }

            if (a.ui != null && !a.isFinishing && !a.isDestroyed) {
                if (result.useMulti) {
                    a.applyMultiSourceEffectiveBuild(result.built, false, 0, 0, "备份已还原")
                } else {
                    a.closeEngines()
                    a.refresh()
                    a.toast("备份已还原")
                }
                if (oldScale >= 0 &&
                    a.prefs != null &&
                    oldScale != a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)
                ) {
                    a.recreate()
                }
            }
            null
        } catch (uiErr: Throwable) {
            result.uiRefreshError = uiErr
            AppLog.w("Settings", "post-commit backup UI refresh failed", uiErr)
            if (a.ui != null && !a.isFinishing && !a.isDestroyed) {
                try {
                    a.notice("备份数据已成功还原，但界面刷新遇到异常，重新进入或重启后即可生效。")
                } catch (_: Throwable) {
                }
            }
            uiErr
        }
    }
}
