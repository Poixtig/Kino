// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.sdk

import android.content.Context
import android.util.AttributeSet

/** Thin WebView shim extending android.webkit.WebView for X5-referencing spider JARs. */
open class WebView : android.webkit.WebView {
    private var settingsWrapper: WebSettings? = null

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    open fun getX5Settings(): WebSettings {
        var wrapper = settingsWrapper
        if (wrapper == null) {
            wrapper = WebSettings(super.getSettings())
            settingsWrapper = wrapper
        }
        return wrapper
    }

    open fun setWebViewClient(client: WebViewClient?) {
        if (client == null) {
            super.setWebViewClient(android.webkit.WebViewClient())
            return
        }
        super.setWebViewClient(
            object : android.webkit.WebViewClient() {
                @Deprecated("Deprecated in Java")
                override fun shouldOverrideUrlLoading(
                    view: android.webkit.WebView?,
                    url: String?,
                ): Boolean = client.shouldOverrideUrlLoading(this@WebView, url)

                override fun onPageFinished(view: android.webkit.WebView?, url: String?) {
                    client.onPageFinished(this@WebView, url)
                }

                override fun onReceivedSslError(
                    view: android.webkit.WebView?,
                    handler: android.webkit.SslErrorHandler?,
                    error: android.net.http.SslError?,
                ) {
                    client.onReceivedSslError(
                        this@WebView,
                        com.tencent.smtt.export.external.interfaces.SslErrorHandler(handler),
                        com.tencent.smtt.export.external.interfaces.SslError(error),
                    )
                }

                @Deprecated("Deprecated in Java")
                override fun shouldInterceptRequest(
                    view: android.webkit.WebView?,
                    url: String?,
                ): android.webkit.WebResourceResponse? {
                    val r = client.shouldInterceptRequest(this@WebView, url)
                    return r?.toNative()
                }

                override fun shouldInterceptRequest(
                    view: android.webkit.WebView?,
                    request: android.webkit.WebResourceRequest?,
                ): android.webkit.WebResourceResponse? {
                    val r =
                        client.shouldInterceptRequest(
                            this@WebView,
                            com.tencent.smtt.export.external.interfaces.WebResourceRequest(request),
                        )
                    return r?.toNative() ?: super.shouldInterceptRequest(view, request)
                }
            },
        )
    }

    open fun setWebChromeClient(client: WebChromeClient?) {
        if (client == null) {
            super.setWebChromeClient(null)
            return
        }
        super.setWebChromeClient(
            object : android.webkit.WebChromeClient() {
                override fun onProgressChanged(view: android.webkit.WebView?, newProgress: Int) {
                    client.onProgressChanged(this@WebView, newProgress)
                }
            },
        )
    }

    open fun evaluateJavascript(script: String, callback: ValueCallback<String>?) {
        if (android.os.Build.VERSION.SDK_INT >= 19) {
            super.evaluateJavascript(
                script,
                if (callback == null) null else android.webkit.ValueCallback { value -> callback.onReceiveValue(value) },
            )
        }
    }
}
