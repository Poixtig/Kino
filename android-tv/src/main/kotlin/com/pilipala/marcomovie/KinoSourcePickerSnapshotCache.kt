// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/**
 * Snapshot cache, async prewarming, and idle prebinding for [SourcePicker].
 * Tracks [SourceDisplayName.isEnabled] alongside config/revision/selection/preferred keys so
 * toggling display-name cleaning immediately invalidates stale cached snapshots.
 */
internal object KinoSourcePickerSnapshotCache {

    private val cacheGen = AtomicLong(0L)

    @Volatile
    private var cachedPickerSnapshot: SourcePicker.PickerSnapshot? = null

    @JvmStatic
    fun invalidatePickerCache() {
        cacheGen.incrementAndGet()
        cachedPickerSnapshot = null
    }

    @JvmStatic
    fun peekCachedSnapshot(): SourcePicker.PickerSnapshot? = cachedPickerSnapshot

    @JvmStatic
    fun parsePreferredSet(raw: String?): Set<String> {
        val out = HashSet<String>()
        if (raw.isNullOrBlank()) return out
        for (line in raw.split('\n')) {
            val t = line.trim()
            if (t.isNotEmpty()) out.add(t)
        }
        return out
    }

    @JvmStatic
    fun obtainSnapshot(a: MainActivity): SourcePicker.PickerSnapshot {
        val rev = a.multiSourceRevision()
        val sel = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        val pref = a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
        val cleanNames = SourceDisplayName.isEnabled(a)
        val existing = cachedPickerSnapshot
        if (existing != null && existing.matches(a.config, rev, sel, pref, cleanNames)) {
            return existing
        }
        val snap = SourcePicker.PickerSnapshot(a, a.config, rev, sel, pref, cleanNames)
        cachedPickerSnapshot = snap
        return snap
    }

    @JvmStatic
    fun warmSnapshotAsync(a: MainActivity?) {
        if (a == null || a.config == null || !a.isTvDevice() || a.worker == null) return
        val cfg = a.config
        val rev = a.multiSourceRevision()
        val sel = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        val pref = a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
        val cleanNames = SourceDisplayName.isEnabled(a)
        val existing = cachedPickerSnapshot
        if (existing != null && existing.matches(cfg, rev, sel, pref, cleanNames)) return
        val gen = cacheGen.get()
        try {
            a.worker.execute {
                try {
                    if (a.isFinishing || a.isDestroyed || a.config !== cfg || cacheGen.get() != gen) return@execute
                    val snap = SourcePicker.PickerSnapshot(a, cfg, rev, sel, pref, cleanNames)
                    if (a.config === cfg && cacheGen.get() == gen && a.multiSourceRevision() == rev) {
                        cachedPickerSnapshot = snap
                    }
                } catch (_: Throwable) {
                }
            }
        } catch (_: RejectedExecutionException) {
            // Worker shutting down during activity teardown; safe to skip prewarm.
        }
    }

    @JvmStatic
    fun prewarmForHomeIdle(a: MainActivity?) {
        if (a == null || !a.isTvDevice() || a.config == null || a.ui == null) return
        val homeGen = a.generation
        a.ui.postDelayed(
            {
                if (a.isFinishing ||
                    a.isDestroyed ||
                    a.generation != homeGen ||
                    a.config == null ||
                    a.player != null ||
                    a.sourceDialog != null ||
                    a.current == null ||
                    !a.current.home
                ) {
                    return@postDelayed
                }
                warmSnapshotAsync(a)
                try {
                    val shell = KinoSourcePickerShellController.ensureCachedShellForActivity(a)
                    shell.schedulePoolPrewarm(8)
                    a.ui.postDelayed(
                        {
                            if (a.isFinishing ||
                                a.isDestroyed ||
                                a.generation != homeGen ||
                                a.config == null ||
                                a.player != null ||
                                a.sourceDialog != null ||
                                a.current == null ||
                                !a.current.home ||
                                SourcePicker.cachedPickerShell !== shell
                            ) {
                                return@postDelayed
                            }
                            try {
                                shell.prebindForIdle(a)
                            } catch (_: Throwable) {
                            }
                        },
                        180L
                    )
                } catch (_: Throwable) {
                }
            },
            4500L
        )
    }
}
