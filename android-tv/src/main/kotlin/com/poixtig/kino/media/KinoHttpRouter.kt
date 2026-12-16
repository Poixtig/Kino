// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Unified local loopback HTTP router decoupling streaming route dispatch (HLS, disk cache, ISO)
 * from LocalProxy's raw ServerSocket lifecycle.
 */
object KinoHttpRouter {

    interface RouteDelegate {
        @Throws(IOException::class)
        fun handle(
            path: String,
            method: String,
            queryParams: Map<String, String>,
            headers: Map<String, String>,
            out: OutputStream,
        ): Boolean
    }

    @JvmStatic
    @Throws(IOException::class)
    fun dispatch(
        routeName: String,
        delegate: RouteDelegate?,
        path: String,
        method: String,
        queryParams: Map<String, String>,
        headers: Map<String, String>,
        out: OutputStream,
    ): Boolean {
        if (delegate == null) {
            writeTextResponse(out, 404, "$routeName unavailable")
            return false
        }
        return delegate.handle(path, method, queryParams, headers, out)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun writeTextResponse(out: OutputStream, status: Int, bodyText: String) {
        val reason = when (status) {
            200 -> "OK"
            403 -> "Forbidden"
            404 -> "Not Found"
            else -> "Error"
        }
        val body = bodyText.toByteArray(StandardCharsets.UTF_8)
        val header = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
            append("Content-Type: text/plain; charset=utf-8\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(StandardCharsets.US_ASCII)
        out.write(header)
        out.write(body)
        out.flush()
    }
}
