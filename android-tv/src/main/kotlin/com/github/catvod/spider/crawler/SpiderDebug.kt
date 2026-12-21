// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod.spider.crawler

/** Compatibility logging shim for plugin JARs referencing spider.crawler.SpiderDebug. */
object SpiderDebug {
    @JvmStatic
    fun log(message: String?) {
        com.github.catvod.crawler.SpiderDebug.log(message)
    }

    @JvmStatic
    fun log(error: Throwable?) {
        com.github.catvod.crawler.SpiderDebug.log(error)
    }

    @JvmStatic
    fun log(error: Exception?) {
        com.github.catvod.crawler.SpiderDebug.log(error)
    }
}
