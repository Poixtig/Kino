// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.whl.quickjs.wrapper.QuickJSContext
import java.io.IOException

/** Native instruction-loop cancellation for the build-pinned wrapper 3.2.3. */
internal class QuickJsDeadline @Throws(IOException::class) constructor(context: QuickJSContext) {
    private val owner: Long = Thread.currentThread().id
    private var handle: Long = 0L
    private var generation: Long = 0L

    init {
        load()
        try {
            handle = attach0(context)
            if (handle == 0L) throw IllegalStateException("Empty native deadline handle")
        } catch (failure: LinkageError) {
            throw IOException("脚本引擎与超时保护组件不匹配，请更新完整安装包", failure)
        } catch (failure: RuntimeException) {
            throw IOException("脚本引擎与超时保护组件不匹配，请更新完整安装包", failure)
        }
    }

    internal class Operation(
        private val handle: Long,
        private val generation: Long,
    ) {
        fun cancel() {
            cancel0(handle, generation)
        }

        fun finish(): Int = finish0(handle, generation)
    }

    private fun checkOwner() {
        if (owner != Thread.currentThread().id) {
            throw IllegalStateException("QuickJS deadline must be managed on its owner thread")
        }
    }

    fun begin(timeoutMillis: Long): Operation {
        checkOwner()
        if (handle == 0L || generation == Long.MAX_VALUE) {
            throw IllegalStateException("QuickJS deadline is closed")
        }
        val ticket = ++generation
        arm0(handle, ticket, timeoutMillis.coerceIn(1L, 45_000L))
        return Operation(handle, ticket)
    }

    fun close() {
        checkOwner()
        if (handle == 0L) return
        detach0(handle)
        handle = 0L
    }

    companion object {
        private var loaded = false

        @Synchronized
        @Throws(IOException::class)
        private fun load() {
            if (loaded) return
            try {
                System.loadLibrary("movie-quickjs-deadline")
                loaded = true
            } catch (failure: LinkageError) {
                throw IOException("缺少匹配的脚本超时保护组件，请重新安装完整安装包", failure)
            }
        }

        @JvmStatic
        private external fun attach0(context: QuickJSContext): Long

        @JvmStatic
        private external fun arm0(handle: Long, generation: Long, timeoutMillis: Long)

        @JvmStatic
        private external fun cancel0(handle: Long, generation: Long)

        @JvmStatic
        private external fun finish0(handle: Long, generation: Long): Int

        @JvmStatic
        private external fun detach0(handle: Long)
    }
}
