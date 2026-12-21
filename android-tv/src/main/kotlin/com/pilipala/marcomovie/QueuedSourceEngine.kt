// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Keeps extension state serialized; user-selected details/playback precede queued browsing. */
internal class QueuedSourceEngine(@JvmField val delegate: SourceEngine) : SourceEngine {
    @JvmField val gate = SourceGate()

    fun isWedged(): Boolean = gate.isWedged || delegate.isClosed()

    @Throws(Exception::class)
    override fun home(): String = gate.call(false) { delegate.home() }

    @Throws(Exception::class)
    override fun homeVideos(): String = gate.call(false) { delegate.homeVideos() }

    @Throws(Exception::class)
    override fun liveContent(url: String?): String = gate.call(true) { delegate.liveContent(url) }

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String =
        gate.call(false) { delegate.category(id, page) }

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String {
        val values = if (filters == null) LinkedHashMap() else LinkedHashMap(filters)
        return gate.call(false) { delegate.category(id, page, values) }
    }

    @Throws(Exception::class)
    override fun search(query: String?, page: Int): String =
        gate.call(false) { delegate.search(query, page) }

    @Throws(Exception::class)
    override fun detail(id: String?): String =
        if (!delegate.requiresExternalRuntime()) delegate.detail(id)
        else gate.call(true) { delegate.detail(id) }

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        if (!delegate.requiresExternalRuntime()) delegate.player(flag, id)
        else gate.call(true) { delegate.player(flag, id) }

    @Throws(Exception::class)
    override fun action(value: String?): String =
        if (!delegate.requiresExternalRuntime()) delegate.action(value)
        else gate.call(true) { delegate.action(value) }

    override fun supportsCustomAction(): Boolean = delegate.supportsCustomAction()

    @Throws(Exception::class)
    override fun detailAction(id: String?): String =
        if (!delegate.requiresExternalRuntime()) delegate.detailAction(id)
        else gate.call(true) { delegate.detailAction(id) }

    override fun requiresExternalRuntime(): Boolean = delegate.requiresExternalRuntime()

    override fun close() {
        try {
            gate.call<Any?>(true) {
                delegate.close()
                null
            }
        } catch (err: Exception) {
            if (err is InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
}
