// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.sdk

import com.tencent.smtt.export.external.interfaces.SslError
import com.tencent.smtt.export.external.interfaces.SslErrorHandler
import com.tencent.smtt.export.external.interfaces.WebResourceRequest
import com.tencent.smtt.export.external.interfaces.WebResourceResponse

/** X5 WebViewClient compatibility base class for spider JAR subclasses. */
open class WebViewClient {
    open fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = false

    open fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean =
        shouldOverrideUrlLoading(view, request?.getUrl()?.toString() ?: "")

    open fun onPageFinished(view: WebView?, url: String?) {}

    open fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
        handler?.cancel()
    }

    open fun shouldInterceptRequest(view: WebView?, url: String?): WebResourceResponse? = null

    open fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse? =
        shouldInterceptRequest(view, request?.getUrl()?.toString() ?: "")
}
