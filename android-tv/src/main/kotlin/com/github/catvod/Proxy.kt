// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.github.catvod

/** Host Proxy ABI expected by ProGuarded CatVod spider reflection. */
object Proxy {
    @Volatile
    private var port: Int = 9978

    @JvmStatic
    fun set(p: Int) {
        if (p > 0) port = p
    }

    @JvmStatic
    fun getPort(): Int = port

    @JvmStatic
    fun getUrl(): String = "http://127.0.0.1:$port/proxy"

    @JvmStatic
    fun getHostUrl(): String = "http://127.0.0.1:$port"
}
