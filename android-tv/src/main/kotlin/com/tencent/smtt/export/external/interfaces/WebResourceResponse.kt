// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.export.external.interfaces

import java.io.InputStream

open class WebResourceResponse {
    private val delegate: android.webkit.WebResourceResponse

    constructor(mimeType: String?, encoding: String?, data: InputStream?) {
        delegate = android.webkit.WebResourceResponse(mimeType, encoding, data)
    }

    constructor(
        mimeType: String?,
        encoding: String?,
        statusCode: Int,
        reasonPhrase: String?,
        responseHeaders: Map<String, String>?,
        data: InputStream?,
    ) {
        delegate =
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                android.webkit.WebResourceResponse(
                    mimeType,
                    encoding,
                    statusCode,
                    reasonPhrase ?: "OK",
                    responseHeaders,
                    data,
                )
            } else {
                android.webkit.WebResourceResponse(mimeType, encoding, data)
            }
    }

    open fun toNative(): android.webkit.WebResourceResponse = delegate
}
