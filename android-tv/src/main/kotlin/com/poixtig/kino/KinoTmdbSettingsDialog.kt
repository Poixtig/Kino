// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.compose.KinoComposeSystemToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * TMDB API Key & reverse-proxy configuration probe and modal entry point (pure Compose).
 */
internal object KinoTmdbSettingsDialog {

    @JvmStatic
    fun probeConfiguration(apiKey: String?, apiProxy: String?): Boolean {
        val k = apiKey?.trim().orEmpty()
        if (k.isEmpty()) return false
        val ap = TvTmdbArtworkClient.normalizeProxyBase(apiProxy)
        val base = if (ap.isEmpty()) TvTmdbArtworkClient.DEFAULT_API_BASE else ap
        val bearer = TvTmdbArtworkClient.isBearerToken(k)
        val probeUrl =
            base + "/3/configuration" + if (bearer) "" else "?api_key=" + TvTmdbArtworkClient.safeUrlEncode(k)
        val res = TvTmdbArtworkClient.httpGetApiJson(probeUrl, if (bearer) k else "", 2800, 3200)
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url")
    }

    @JvmStatic
    fun showSettingsDialog(a: KinoAppHost?, onSaved: Runnable?) {
        if (a == null || !a.isHostAlive()) return
        KinoComposeSystemToolModals.showTmdbSettings(a, onSaved)
    }
}
