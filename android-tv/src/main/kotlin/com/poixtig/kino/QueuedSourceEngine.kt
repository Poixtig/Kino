// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.SpiderEngineKind
import com.poixtig.kino.core.SpiderOp
import com.poixtig.kino.core.SpiderRuntime

/** Keeps extension state serialized; user-selected details/playback precede queued browsing. */
internal class QueuedSourceEngine @JvmOverloads constructor(
    @JvmField val delegate: SourceEngine,
    @JvmField val siteKey: String = "",
    @JvmField val engineKind: SpiderEngineKind = SpiderEngineKind.UNKNOWN,
) : SourceEngine {
    @JvmField val gate = SourceGate()

    fun isWedged(): Boolean = gate.isWedged || delegate.isClosed()

    private inline fun <T> traced(op: SpiderOp, block: () -> T): T {
        val startMs = SpiderRuntime.nowMs()
        try {
            val result = block()
            SpiderRuntime.recordCall(siteKey, engineKind, op, SpiderRuntime.nowMs() - startMs, true, null)
            return result
        } catch (err: Throwable) {
            SpiderRuntime.recordCall(siteKey, engineKind, op, SpiderRuntime.nowMs() - startMs, false, err)
            throw err
        }
    }

    @Throws(Exception::class)
    override fun home(): String = traced(SpiderOp.HOME) { gate.call(false) { delegate.home() } }

    @Throws(Exception::class)
    override fun homeVideos(): String = traced(SpiderOp.HOME_VIDEOS) { gate.call(false) { delegate.homeVideos() } }

    @Throws(Exception::class)
    override fun liveContent(url: String?): String =
        traced(SpiderOp.LIVE_CONTENT) { gate.call(true) { delegate.liveContent(url) } }

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String =
        traced(SpiderOp.CATEGORY) { gate.call(false) { delegate.category(id, page) } }

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String {
        val values = if (filters == null) LinkedHashMap() else LinkedHashMap(filters)
        return traced(SpiderOp.CATEGORY) { gate.call(false) { delegate.category(id, page, values) } }
    }

    @Throws(Exception::class)
    override fun search(query: String?, page: Int): String =
        traced(SpiderOp.SEARCH) { gate.call(false) { delegate.search(query, page) } }

    @Throws(Exception::class)
    override fun detail(id: String?): String =
        traced(SpiderOp.DETAIL) {
            if (!delegate.requiresExternalRuntime()) delegate.detail(id)
            else gate.call(true) { delegate.detail(id) }
        }

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String =
        traced(SpiderOp.PLAYER) {
            if (!delegate.requiresExternalRuntime()) delegate.player(flag, id)
            else gate.call(true) { delegate.player(flag, id) }
        }

    @Throws(Exception::class)
    override fun action(value: String?): String =
        traced(SpiderOp.ACTION) {
            if (!delegate.requiresExternalRuntime()) delegate.action(value)
            else gate.call(true) { delegate.action(value) }
        }

    override fun supportsCustomAction(): Boolean = delegate.supportsCustomAction()

    @Throws(Exception::class)
    override fun detailAction(id: String?): String =
        traced(SpiderOp.DETAIL_ACTION) {
            if (!delegate.requiresExternalRuntime()) delegate.detailAction(id)
            else gate.call(true) { delegate.detailAction(id) }
        }

    override fun requiresExternalRuntime(): Boolean = delegate.requiresExternalRuntime()

    override fun close() {
        SpiderRuntime.unregisterActiveEngine(siteKey)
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
