// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.Uri
import com.poixtig.kino.media.KinoIsoEngine
import java.io.IOException

/** Thin package bridge wiring [LocalProxy] and [MoviePlayer] to Kotlin [KinoIsoEngine]. */
internal object BlurayIsoProxy {
    @JvmStatic
    fun installRouteHandler() {
        KinoIsoEngine.setLogSink { tag, msg -> AppLog.w(tag, msg, null) }
        LocalProxy.isoRouteHandler =
            LocalProxy.IsoRouteHandler { path, method, _, headers, out ->
                KinoIsoEngine.handleRoute(path, method, headers, out)
            }
    }

    @JvmStatic
    fun isIsoSource(
        uri: Uri?,
        episodeName: String?,
        fileName: String?,
        declaredMime: String?,
    ): Boolean = KinoIsoEngine.isIsoSource(uri, episodeName, fileName, declaredMime)

    @JvmStatic
    fun prewarm(uri: Uri?, requestHeaders: Map<String, String>?) {
        if (uri == null || ProxyAddress.port <= 0) return
        installRouteHandler()
        KinoIsoEngine.prewarm(uri, requestHeaders, ProxyAddress.port, ProxyAddress.token)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun mount(uri: Uri, requestHeaders: Map<String, String>?): String {
        installRouteHandler()
        return try {
            val url = KinoIsoEngine.mount(uri, requestHeaders, ProxyAddress.port, ProxyAddress.token)
            AppLog.i("BlurayIsoProxy", "Mounted ISO -> ${KinoIsoEngine.describeSession(url)}")
            url
        } catch (err: IOException) {
            AppLog.w("BlurayIsoProxy", "ISO mount error: ${err.message}", null)
            throw err
        }
    }

    /**
     * Probes an extensionless URL for UDF AVDP (sector 256) or ISO-9660 PVD (sector 16) magic
     * bytes, and if matched, mounts it immediately as a loopback stream. Returns `null` when
     * the resource is not an ISO image.
     */
    @JvmStatic
    fun probeAndMount(uri: Uri?, requestHeaders: Map<String, String>?): String? {
        if (uri == null) return null
        return try {
            if (!KinoIsoEngine.probeIsIsoMagic(uri, requestHeaders)) {
                return null
            }
            AppLog.i("BlurayIsoProxy", "Detected extensionless ISO via magic probe; mounting...")
            mount(uri, requestHeaders)
        } catch (err: Exception) {
            AppLog.w("BlurayIsoProxy", "ISO magic probe/mount failed: ${err.message}", null)
            null
        }
    }

    @JvmStatic
    fun diagnose(err: Throwable?): String = KinoIsoEngine.diagnoseFailureReason(err)

    @JvmStatic
    fun consumeDiagnostic(): String? = KinoIsoEngine.consumeLastDiagnosticMessage()

    @JvmStatic
    fun prefersMpvForUrl(mountedUrl: String?): Boolean = KinoIsoEngine.prefersMpvForUrl(mountedUrl)

    @JvmStatic
    fun videoCodecSummary(mountedUrl: String?): String = KinoIsoEngine.videoCodecSummary(mountedUrl)

    @JvmStatic
    fun abort(mountedUrl: String?) {
        if (mountedUrl.isNullOrEmpty()) return
        try {
            KinoIsoEngine.abortSession(mountedUrl)
        } catch (_: Exception) {
        }
    }
}
