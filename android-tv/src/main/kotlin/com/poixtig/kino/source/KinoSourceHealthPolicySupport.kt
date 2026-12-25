// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import com.poixtig.kino.*

import java.util.Locale

internal object KinoSourceHealthPolicySupport {
    @JvmStatic
    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        if (bytes < 1024L * 1024L) {
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        }
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }

    @JvmStatic
    fun collectCleanableSiteKeys(
        a: MainActivity?,
        snap: TvSourceHealthTools.VerifySnapshot,
        includeEmpty: Boolean,
        includeUnsupported: Boolean,
    ): List<String> {
        val keys = ArrayList<String>()
        if (a == null || a.config == null || a.config!!.sites == null) return keys
        val hasVerifyData = snap.items.isNotEmpty() && snap.checked > 0
        val selected = LinkedHashSet<String>()
        if (hasVerifyData) {
            val byKey = LinkedHashMap<String, TvSourceHealthTools.VerifyItem>()
            for (it in snap.items) byKey[it.key] = it
            for (s in a.config!!.sites) {
                if (s == null) continue
                val vi = byKey[s.key] ?: continue
                if (TvSourceHealthTools.STATUS_FAIL == vi.status ||
                    (includeEmpty && TvSourceHealthTools.STATUS_EMPTY == vi.status) ||
                    (includeUnsupported && TvSourceHealthTools.STATUS_UNSUPPORTED == vi.status)
                ) {
                    selected.add(s.key)
                }
            }
        } else {
            for (s in a.config!!.sites) {
                if (s == null) continue
                if (!SourceController.available(a, a.config, s)) {
                    selected.add(s.key)
                }
            }
        }
        keys.addAll(selected)
        return keys
    }
}
