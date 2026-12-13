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

    static void abort(String mountedUrl) {
        if (mountedUrl == null || mountedUrl.isEmpty()) return;
        try {
            KinoIsoEngine.abortSession(mountedUrl);
        } catch (Throwable ignored) {
        }
    }
}
