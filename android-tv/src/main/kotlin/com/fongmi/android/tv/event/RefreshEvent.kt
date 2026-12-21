// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.fongmi.android.tv.event

import com.pilipala.marcomovie.CspEngine

/** Host callback ABI expected by third-party CatVod / FongMi JAR spiders. */
class RefreshEvent {
    companion object {
        @JvmStatic
        fun danmaku(path: String?) {
            CspEngine.onPluginDanmaku(path)
        }

        @JvmStatic
        fun subtitle(path: String?) {
            CspEngine.onPluginSubtitle(path)
        }

        @JvmStatic
        fun video() {}

        @JvmStatic
        fun detail() {}

        @JvmStatic
        fun player() {}

        @JvmStatic
        fun history() {}

        @JvmStatic
        fun config() {
            CspEngine.onPluginConfigRefreshed()
        }
    }
}
