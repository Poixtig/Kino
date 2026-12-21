// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.thegrizzlylabs.sardineandroid

import java.util.Date

open class DavResource {
    open fun getName(): String = ""
    open fun getPath(): String = ""
    open fun isDirectory(): Boolean = false
    open fun getContentLength(): Long = 0L
    open fun getModified(): Date = Date(0L)
}
