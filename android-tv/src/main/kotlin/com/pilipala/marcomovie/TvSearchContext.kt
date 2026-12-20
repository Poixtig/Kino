// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.concurrent.atomic.AtomicLong

/** In-memory revocation token. No URLs, queries, credentials or private data are persisted. */
internal class TvSearchContext(
    private val config: Any?,
    private val privateMode: Boolean,
    private val engineEpoch: Int,
) {
    private val epoch: Long = EPOCH.get()

    fun matches(config: Any?, privateMode: Boolean, engineEpoch: Int): Boolean =
        epoch == EPOCH.get() &&
            this.config === config &&
            this.privateMode == privateMode &&
            this.engineEpoch == engineEpoch

    companion object {
        private val EPOCH = AtomicLong()

        @JvmStatic
        fun revokeAll() {
            EPOCH.incrementAndGet()
        }
    }
}
