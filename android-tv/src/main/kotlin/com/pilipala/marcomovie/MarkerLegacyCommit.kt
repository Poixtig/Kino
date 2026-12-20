// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.SharedPreferences
import java.io.IOException

internal object MarkerLegacyCommit {
    @JvmStatic
    @Throws(IOException::class)
    fun clear(capturedPrefs: SharedPreferences) {
        MarkerClearTask.requireWorker()
        if (!capturedPrefs.edit().remove(Prefs.VIDEO_SKIP_RECORDS).commit()) {
            throw IOException("旧记录写盘未确认，请重新检查")
        }
    }
}
