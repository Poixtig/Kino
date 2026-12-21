// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.thegrizzlylabs.sardineandroid.impl

import com.thegrizzlylabs.sardineandroid.DavResource
import com.thegrizzlylabs.sardineandroid.Sardine
import java.io.IOException
import java.io.InputStream

/** Minimal Sardine stub preventing LinkageError/NoClassDefFoundError in spider JARs. */
open class OkHttpSardine : Sardine {
    override fun setCredentials(username: String?, password: String?) {}

    @Throws(IOException::class)
    override fun list(url: String?): List<DavResource> {
        throw IOException("WebDAV 插件扩展暂不可用")
    }

    @Throws(IOException::class)
    override fun get(url: String?): InputStream {
        throw IOException("WebDAV 插件扩展暂不可用")
    }

    @Throws(IOException::class)
    override fun exists(url: String?): Boolean = false
}
