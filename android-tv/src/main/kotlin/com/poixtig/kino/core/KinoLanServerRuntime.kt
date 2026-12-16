// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared auto-expiring Kotlin Coroutines runtime and HTTP codec helpers for Kino's local LAN
 * HTTP servers, spider gateway, DLNA cast HTTP listener, magnet local proxy, and serial download
 * metadata persistence.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object KinoLanServerRuntime {

    private val workerSeq = AtomicInteger(1)

    private val backingPool: ThreadPoolExecutor =
        ThreadPoolExecutor(
            10,
            16,
            20L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue<Runnable>(),
        ) { runnable ->
            Thread(runnable, "kino-lan-worker-${workerSeq.getAndIncrement()}").apply {
                isDaemon = true
            }
        }.apply {
            allowCoreThreadTimeOut(true)
        }

    private val sharedDispatcher: CoroutineDispatcher = backingPool.asCoroutineDispatcher()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ -> }

    @JvmStatic
    fun openSession(name: String, maxConcurrency: Int, maxPending: Int): Session {
        val safeConcurrency = maxOf(1, minOf(10, maxConcurrency))
        val safePending = maxOf(0, maxPending)
        return Session(name, safeConcurrency, safePending)
    }

    @JvmStatic
    fun statusText(code: Int): String =
        when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            409 -> "Conflict"
            410 -> "Gone"
            413 -> "Payload Too Large"
            415 -> "Unsupported Media Type"
            else -> "Error"
        }

    @JvmStatic
    @Throws(IOException::class)
    fun writeResponse(
        out: OutputStream,
        code: Int,
        contentType: String,
        body: String,
        extraHeaders: String?,
    ) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        val fullType =
            if (contentType.contains("charset=", ignoreCase = true)) contentType
            else "$contentType; charset=utf-8"
        val head = StringBuilder(256)
            .append("HTTP/1.1 ")
            .append(code)
            .append(' ')
            .append(statusText(code))
            .append("\r\nContent-Type: ")
            .append(fullType)
            .append("\r\nContent-Length: ")
            .append(bytes.size)
            .append("\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n")
        if (!extraHeaders.isNullOrEmpty()) {
            head.append(extraHeaders)
            if (!extraHeaders.endsWith("\r\n")) head.append("\r\n")
        }
        head.append("Connection: close\r\n\r\n")
        out.write(head.toString().toByteArray(StandardCharsets.ISO_8859_1))
        out.write(bytes)
        out.flush()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readLine(input: InputStream, maxLen: Int): String {
        val sb = StringBuilder()
        var prev = -1
        for (i in 0 until maxLen) {
            val c = input.read()
            if (c < 0) break
            if (c == '\n'.code) {
                if (prev == '\r'.code && sb.isNotEmpty()) sb.setLength(sb.length - 1)
                break
            }
            sb.append(c.toChar())
            prev = c
        }
        return sb.toString()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readExactUtf8(input: InputStream, length: Int): String {
        if (length <= 0) return ""
        val out = ByteArrayOutputStream(length)
        val buf = ByteArray(minOf(4096, length))
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size, remaining))
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun escapeHtml(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val out = StringBuilder(text.length + 16)
        for (i in 0 until text.length) {
            when (val c = text[i]) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&#39;")
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    @JvmStatic
    fun closeQuietly(socket: ServerSocket?, session: Session?) {
        if (socket != null) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        session?.close()
    }

    class Session internal constructor(
        private val name: String,
        maxConcurrency: Int,
        maxPending: Int,
    ) : Closeable, Executor {
        private val closed = AtomicBoolean(false)
        private val inFlight = AtomicInteger(0)
        private val maxTotal = maxConcurrency + maxPending
        private val supervisor = SupervisorJob()
        private val lane = sharedDispatcher.limitedParallelism(maxConcurrency)
        private val scope = CoroutineScope(supervisor + lane + exceptionHandler)
        private val pendingTasks: MutableSet<Runnable> =
            Collections.newSetFromMap(ConcurrentHashMap<Runnable, Boolean>())

        override fun execute(task: Runnable) {
            if (closed.get()) {
                throw RejectedExecutionException("$name session is closed")
            }
            val current = inFlight.incrementAndGet()
            if (current > maxTotal) {
                inFlight.decrementAndGet()
                throw RejectedExecutionException("$name concurrency cap reached ($maxTotal)")
            }
            pendingTasks.add(task)
            try {
                scope.launch {
                    try {
                        if (pendingTasks.remove(task) && !closed.get()) {
                            task.run()
                        }
                    } finally {
                        pendingTasks.remove(task)
                        inFlight.decrementAndGet()
                    }
                }
            } catch (t: Throwable) {
                pendingTasks.remove(task)
                inFlight.decrementAndGet()
                throw t
            }
        }

        fun isClosed(): Boolean = closed.get()

        fun closeAndDrain(): List<Runnable> {
            closed.set(true)
            supervisor.cancel()
            val drained = ArrayList<Runnable>()
            val it = pendingTasks.iterator()
            while (it.hasNext()) {
                val r = it.next()
                it.remove()
                drained.add(r)
            }
            return drained
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                supervisor.cancel()
                pendingTasks.clear()
            }
        }
    }
}
