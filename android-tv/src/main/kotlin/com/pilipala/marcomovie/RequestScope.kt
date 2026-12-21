// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoExecutors
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException

/**
 * Cancellation reaches host-managed sockets, including requests made on the JS thread.
 * Third-party native networking is outside this scope and retains its own timeouts.
 */
internal class RequestScope {
    @JvmField
    val connections: MutableSet<HttpURLConnection> =
        Collections.newSetFromMap(ConcurrentHashMap())

    @JvmField
    val cancelListeners: MutableSet<Runnable> =
        Collections.newSetFromMap(ConcurrentHashMap())

    @JvmField
    @Volatile
    var cancelled: Boolean = false

    @Throws(Exception::class)
    fun <T> call(work: Callable<T>): T {
        val previous = CURRENT.get()
        if (previous == null) {
            Thread.interrupted()
        }
        CURRENT.set(this)
        return try {
            check()
            work.call()
        } finally {
            if (previous == null) {
                CURRENT.remove()
                Thread.interrupted()
            } else {
                CURRENT.set(previous)
            }
        }
    }

    @Throws(InterruptedIOException::class)
    fun check() {
        if (cancelled || Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Request cancelled")
        }
    }

    fun cancel() {
        cancelled = true
        for (connection in connections) {
            if (connections.remove(connection)) {
                disconnectAsync(connection)
            }
        }
        for (listener in cancelListeners) {
            if (cancelListeners.remove(listener)) {
                try {
                    listener.run()
                } catch (_: Exception) {
                }
            }
        }
    }

    companion object {
        private val CURRENT = ThreadLocal<RequestScope>()
        private val CLOSER: ExecutorService =
            KinoExecutors.newBoundedPool("movie-request-close", 2, 30L)

        private fun disconnectAsync(connection: HttpURLConnection) {
            try {
                CLOSER.execute {
                    try {
                        connection.disconnect()
                    } catch (_: Exception) {
                    }
                }
            } catch (_: RejectedExecutionException) {
                try {
                    connection.disconnect()
                } catch (_: Exception) {
                }
            }
        }

        @JvmStatic
        fun current(): RequestScope? = CURRENT.get()

        @JvmStatic
        @Throws(InterruptedIOException::class)
        fun checkCurrent() {
            val scope = CURRENT.get()
            if (scope != null) {
                scope.check()
            } else if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Request cancelled")
            }
        }

        @JvmStatic
        fun onCancel(listener: Runnable?) {
            val scope = CURRENT.get()
            if (scope != null && listener != null) {
                scope.cancelListeners.add(listener)
                if (scope.cancelled && scope.cancelListeners.remove(listener)) {
                    listener.run()
                }
            }
        }

        @JvmStatic
        fun offCancel(listener: Runnable?) {
            val scope = CURRENT.get()
            if (scope != null && listener != null) {
                scope.cancelListeners.remove(listener)
            }
        }

        @JvmStatic
        @Throws(InterruptedIOException::class)
        fun attach(connection: HttpURLConnection?) {
            if (connection == null) return
            val scope = CURRENT.get() ?: return
            scope.check()
            scope.connections.add(connection)
            if (scope.cancelled) {
                scope.connections.remove(connection)
                disconnectAsync(connection)
                throw InterruptedIOException("Request cancelled")
            }
        }

        @JvmStatic
        fun detach(connection: HttpURLConnection?) {
            if (connection == null) return
            CURRENT.get()?.connections?.remove(connection)
        }

        @JvmStatic
        fun submit(executor: ExecutorService, work: Runnable): Future<*> {
            val scope = RequestScope()
            val task = object : FutureTask<Void>(
                Callable {
                    scope.call(
                        Callable {
                            work.run()
                            null
                        },
                    )
                },
            ) {
                override fun cancel(interrupt: Boolean): Boolean {
                    if (isDone) return false
                    // Publish cancellation before interrupting a delegate: catching
                    // InterruptedException clears its thread flag and may otherwise let it
                    // start a fallback request before FutureTask.cancel returns.
                    scope.cancelled = true
                    val result = super.cancel(interrupt)
                    if (result) scope.cancel()
                    return result
                }
            }
            executor.execute(task)
            return task
        }
    }
}
