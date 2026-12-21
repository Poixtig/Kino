// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.thegrizzlylabs.sardineandroid

import java.io.IOException
import java.io.InputStream

interface Sardine {
    fun setCredentials(username: String?, password: String?)

    @Throws(IOException::class)
    fun list(url: String?): List<DavResource>

    @Throws(IOException::class)
    fun get(url: String?): InputStream

    @Throws(IOException::class)
    fun exists(url: String?): Boolean
}
