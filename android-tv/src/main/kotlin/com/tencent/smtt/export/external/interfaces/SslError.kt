// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.export.external.interfaces

open class SslError(private val delegate: android.net.http.SslError?) {
    open fun getUrl(): String = delegate?.url ?: ""
}
