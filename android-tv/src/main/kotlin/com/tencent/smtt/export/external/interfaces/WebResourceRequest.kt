// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.export.external.interfaces

import android.net.Uri

open class WebResourceRequest(private val delegate: android.webkit.WebResourceRequest?) {
    open fun getUrl(): Uri? = delegate?.url
    open fun isForMainFrame(): Boolean = delegate?.isForMainFrame == true
    open fun getMethod(): String = delegate?.method ?: "GET"
    open fun getRequestHeaders(): Map<String, String> = delegate?.requestHeaders ?: emptyMap()
}
