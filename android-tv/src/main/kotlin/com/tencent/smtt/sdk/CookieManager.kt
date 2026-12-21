// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.sdk

/** Thin CookieManager shim backed by android.webkit.CookieManager. */
open class CookieManager {
    private val delegate: android.webkit.CookieManager = android.webkit.CookieManager.getInstance()

    open fun setAcceptCookie(accept: Boolean) {
        delegate.setAcceptCookie(accept)
    }

    open fun acceptCookie(): Boolean = delegate.acceptCookie()

    open fun setAcceptThirdPartyCookies(webview: WebView?, accept: Boolean) {
        if (webview != null && android.os.Build.VERSION.SDK_INT >= 21) {
            delegate.setAcceptThirdPartyCookies(webview, accept)
        }
    }

    open fun setCookie(url: String?, value: String?) {
        delegate.setCookie(url, value)
    }

    open fun getCookie(url: String?): String? = delegate.getCookie(url)

    @Suppress("DEPRECATION")
    open fun removeAllCookie() {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            delegate.removeAllCookies(null)
        } else {
            delegate.removeAllCookie()
        }
    }

    @Suppress("DEPRECATION")
    open fun removeAllCookies(callback: android.webkit.ValueCallback<Boolean>?) {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            delegate.removeAllCookies(callback)
        } else if (callback != null) {
            delegate.removeAllCookie()
            callback.onReceiveValue(true)
        }
    }

    open fun flush() {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            delegate.flush()
        }
    }

    companion object {
        private val INSTANCE = CookieManager()

        @JvmStatic
        fun getInstance(): CookieManager = INSTANCE
    }
}
