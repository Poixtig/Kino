// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Share in-progress initialization without holding a global lock during plugin work. */
internal class SingleFlight<T> {
    private class Pending<T>(val task: FutureTask<T>) {
        val createdAtNanos: Long = System.nanoTime()
    }

    private val pending = ConcurrentHashMap<String, Pending<T>>()

    @Throws(Exception::class)
    fun get(key: String, factory: Callable<T>): T {
        val existing = pending[key]
        if (existing != null &&
            !existing.task.isDone &&
            System.nanoTime() - existing.createdAtNanos >= STALE_PENDING_NANOS
        ) {
            pending.remove(key, existing)
        }
        val candidate = Pending(FutureTask(factory))
        var entry = pending.putIfAbsent(key, candidate)
        if (entry == null) {
            entry = candidate
            entry.task.run()
        }
        return try {
            entry.task.get()
        } catch (failure: ExecutionException) {
            val cause = failure.cause
            if (cause is Exception) throw cause
            if (cause != null) {
                throw IOException("运行环境或扩展异常：${cause.javaClass.simpleName}", cause)
            }
            throw IllegalStateException(failure)
        } finally {
            // A cancelled waiter must not remove an initialization still used by others.
            if (entry.task.isDone) pending.remove(key, entry)
        }
    }

    companion object {
        private val STALE_PENDING_NANOS = TimeUnit.SECONDS.toNanos(30)
    }
}
