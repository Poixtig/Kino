// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** One request owns the paging busy state; stale completion cannot release its successor. */
internal class TvSearchPageSlot {
    private var owner: SearchCoordinator? = null

    fun get(): SearchCoordinator? = owner

    fun bind(request: SearchCoordinator?) {
        if (owner != null) throw IllegalStateException("page request already active")
        owner = request
    }

    fun finish(request: SearchCoordinator?): Boolean {
        if (request == null || owner !== request) return false
        cancel()
        return true
    }

    fun cancel() {
        val old = owner
        owner = null
        old?.close()
    }
}
