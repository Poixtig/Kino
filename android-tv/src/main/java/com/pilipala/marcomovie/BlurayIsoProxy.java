// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.net.Uri;
import com.poixtig.kino.media.KinoIsoEngine;
import java.io.IOException;
import java.util.Map;

/** Thin package bridge wiring {@link LocalProxy} and {@link MoviePlayer} to Kotlin {@link KinoIsoEngine}. */
final class BlurayIsoProxy {
    static void installRouteHandler() {
        KinoIsoEngine.setLogSink((tag, msg) -> AppLog.w(tag, msg, null));
        LocalProxy.isoRouteHandler =
                (path, method, queryParams, headers, out) ->
                        KinoIsoEngine.handleRoute(path, method, headers, out);
    }

    static boolean isIsoSource(
            Uri uri, String episodeName, String fileName, String declaredMime) {
        return KinoIsoEngine.isIsoSource(uri, episodeName, fileName, declaredMime);
    }

    static void prewarm(Uri uri, Map<String, String> requestHeaders) {
        if (uri == null || ProxyAddress.port <= 0) return;
        installRouteHandler();
        KinoIsoEngine.prewarm(uri, requestHeaders, ProxyAddress.port, ProxyAddress.token);
    }

    static String mount(Uri uri, Map<String, String> requestHeaders) throws IOException {
        installRouteHandler();
        try {
            String url =
                    KinoIsoEngine.mount(
                            uri, requestHeaders, ProxyAddress.port, ProxyAddress.token);
            AppLog.i("BlurayIsoProxy", "Mounted ISO -> " + KinoIsoEngine.describeSession(url));
            return url;
        } catch (IOException err) {
            AppLog.w("BlurayIsoProxy", "ISO mount error: " + err.getMessage(), null);
            throw err;
        }
    }

    /**
     * Probes an extensionless URL for UDF AVDP (sector 256) or ISO-9660 PVD (sector 16) magic
     * bytes, and if matched, mounts it immediately as a loopback stream. Returns {@code null} when
     * the resource is not an ISO image.
     */
    static String probeAndMount(Uri uri, Map<String, String> requestHeaders) {
        if (uri == null) return null;
        try {
            if (!KinoIsoEngine.probeIsIsoMagic(uri, requestHeaders)) {
                return null;
            }
            AppLog.i("BlurayIsoProxy", "Detected extensionless ISO via magic probe; mounting...");
            return mount(uri, requestHeaders);
        } catch (Throwable err) {
            AppLog.w("BlurayIsoProxy", "ISO magic probe/mount failed: " + err.getMessage(), null);
            return null;
        }
    }

    static String diagnose(Throwable err) {
        return KinoIsoEngine.diagnoseFailureReason(err);
    }

    static String consumeDiagnostic() {
        return KinoIsoEngine.consumeLastDiagnosticMessage();
    }

    static boolean prefersMpvForUrl(String mountedUrl) {
        return KinoIsoEngine.prefersMpvForUrl(mountedUrl);
    }

    static String videoCodecSummary(String mountedUrl) {
        return KinoIsoEngine.videoCodecSummary(mountedUrl);
    }

    static void abort(String mountedUrl) {
        if (mountedUrl == null || mountedUrl.isEmpty()) return;
        try {
            KinoIsoEngine.abortSession(mountedUrl);
        } catch (Throwable ignored) {
        }
    }
}
