// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.sdk

/** Thin wrapper delegating X5 WebSettings calls to android.webkit.WebSettings. */
open class WebSettings(private val delegate: android.webkit.WebSettings) {
    open fun setJavaScriptEnabled(flag: Boolean) {
        delegate.javaScriptEnabled = flag
    }

    open fun setDomStorageEnabled(flag: Boolean) {
        delegate.domStorageEnabled = flag
    }

    open fun setUserAgentString(ua: String?) {
        delegate.userAgentString = ua
    }

    open fun getUserAgentString(): String = delegate.userAgentString

    open fun setUseWideViewPort(use: Boolean) {
        delegate.useWideViewPort = use
    }

    open fun setLoadWithOverviewMode(overview: Boolean) {
        delegate.loadWithOverviewMode = overview
    }

    open fun setCacheMode(mode: Int) {
        delegate.cacheMode = mode
    }

    open fun setMixedContentMode(mode: Int) {
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            delegate.mixedContentMode = mode
        }
    }

    open fun setBlockNetworkImage(flag: Boolean) {
        delegate.blockNetworkImage = flag
    }

    open fun setLoadsImagesAutomatically(flag: Boolean) {
        delegate.loadsImagesAutomatically = flag
    }

    companion object {
        const val LOAD_DEFAULT: Int = android.webkit.WebSettings.LOAD_DEFAULT
        const val LOAD_NO_CACHE: Int = android.webkit.WebSettings.LOAD_NO_CACHE
    }
}
