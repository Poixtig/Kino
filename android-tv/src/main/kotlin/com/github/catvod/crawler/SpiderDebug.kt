// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.crawler

/** Host logging ABI. Avoid recording remote URLs, tokens or response bodies. */
object SpiderDebug {
    @JvmStatic
    fun log(message: String?) {}

    @JvmStatic
    fun log(error: Throwable?) {
        if (error != null) {
            android.util.Log.w("SourceExtension", error.javaClass.name)
        }
    }

    @JvmStatic
    fun log(error: Exception?) {
        log(error as Throwable?)
    }
}
