// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

/** Per-instance serialization with interruptible waits, foreground preference, and wedged-call recovery. */
internal class SourceGate {
    private var occupied: Boolean = false
    private var foreground: Int = 0
    private var holder: Thread? = null

    @Volatile
    private var wedged: Boolean = false

    val isWedged: Boolean
        get() = wedged

    @Synchronized
    fun tripWedged(expectedHolder: Thread?) {
        if (occupied && (expectedHolder == null || holder === expectedHolder)) {
            wedged = true
            (this as Object).notifyAll()
        }
    }

    @Throws(Exception::class)
    fun <T> call(urgent: Boolean, task: Callable<T>): T {
        val queued = System.nanoTime()
        val current = Thread.currentThread()
        val lock = this as Object
        synchronized(lock) {
            if (urgent) foreground++
            try {
                while (occupied || (!urgent && foreground > 0)) {
                    if (wedged) {
                        lock.wait(200L)
                        if (occupied && wedged) {
                            throw IOException("来源请求尚未结束，请稍后重试或重新加载订阅")
                        }
                        if (!occupied && (urgent || foreground == 0)) {
                            wedged = false
                            break
                        }
                    }
                    lock.wait()
                }
                if (current.isInterrupted) throw InterruptedException()
                if (!urgent && wedged) {
                    throw IOException("来源后台请求超时未释放，已暂时限流")
                }
                occupied = true
                wedged = false
                holder = current
            } finally {
                if (urgent) foreground--
                lock.notifyAll()
            }
        }
        ACTIVE_GATES[current] = this
        val entered = System.nanoTime()
        val timing = TIMING.get()
        if (timing != null) timing[0] += entered - queued
        return try {
            task.call()
        } finally {
            ACTIVE_GATES.remove(current, this)
            if (timing != null) timing[1] += System.nanoTime() - entered
            synchronized(lock) {
                if (holder === current) {
                    occupied = false
                    wedged = false
                    holder = null
                }
                lock.notifyAll()
            }
        }
    }

    companion object {
        private val TIMING = ThreadLocal<LongArray>()
        private val ACTIVE_GATES = ConcurrentHashMap<Thread, SourceGate>()

        @JvmStatic
        @Throws(Exception::class)
        fun <T> measured(result: LongArray?, work: Callable<T>): T {
            val previous = TIMING.get()
            TIMING.set(result)
            return try {
                work.call()
            } finally {
                if (previous == null) TIMING.remove()
                else TIMING.set(previous)
            }
        }

        @JvmStatic
        fun markWedged(thread: Thread?) {
            if (thread == null) return
            ACTIVE_GATES[thread]?.tripWedged(thread)
        }
    }
}
