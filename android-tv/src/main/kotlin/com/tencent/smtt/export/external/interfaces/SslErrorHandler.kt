// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.tencent.smtt.export.external.interfaces

open class SslErrorHandler(private val delegate: android.webkit.SslErrorHandler?) {
    open fun proceed() {
        delegate?.proceed()
    }

    open fun cancel() {
        delegate?.cancel()
    }
}
