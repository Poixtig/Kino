package com.poixtig.kino.media

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Structured Kotlin Coroutines coordinator for TV playback sessions.
 * Serializes hardware-sensitive player initialization under a coroutine Mutex,
 * scopes delayed retry/clock callbacks to the active session ID, and cancels
 * stale session work immediately when switching episodes or releasing the player.
 */
object KinoPlaybackSession {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val initMutex = Mutex()
    private val activeSessionId = AtomicInteger(0)
    private val sessionJobs = ConcurrentHashMap<Int, CopyOnWriteArrayList<Job>>()

    @JvmStatic
    fun beginSession(sessionId: Int) {
        val previous = activeSessionId.getAndSet(sessionId)
        if (previous != sessionId) {
            cancelSession(previous)
        }
        cancelStaleSessions(sessionId)
    }

    @JvmStatic
    fun endSession(sessionId: Int) {
        activeSessionId.compareAndSet(sessionId, sessionId + 1)
        cancelSession(sessionId)
        KinoStallRecoveryPolicy.clearSession(sessionId)
    }

    @JvmStatic
    fun isSessionActive(sessionId: Int): Boolean {
        return activeSessionId.get() == sessionId
    }

    @JvmStatic
    fun launchInit(sessionId: Int, action: Runnable?): Job? {
        if (action == null) return null
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = sessionJobs.putIfAbsent(sessionId, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                try {
                    initMutex.withLock {
                        if (activeSessionId.get() != sessionId) return@withLock
                        action.run()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        sessionJobs.remove(sessionId, bucket)
                    }
                }
            }
        bucket.add(job)
        return job
    }

    @JvmStatic
    fun scheduleOnMain(sessionId: Int, delayMs: Long, action: Runnable?): Job? {
        if (action == null) return null
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = sessionJobs.putIfAbsent(sessionId, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                try {
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    if (activeSessionId.get() != sessionId) return@launch
                    mainHandler.post {
                        if (activeSessionId.get() == sessionId) {
                            try {
                                action.run()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        sessionJobs.remove(sessionId, bucket)
                    }
                }
            }
        bucket.add(job)
        return job
    }

    @JvmStatic
    fun cancelSession(sessionId: Int) {
        val jobs = sessionJobs.remove(sessionId) ?: return
        for (job in jobs) {
            job.cancel()
        }
    }

    @JvmStatic
    fun clearAll() {
        val keys = sessionJobs.keys.toList()
        for (key in keys) {
            cancelSession(key)
        }
        KinoStallRecoveryPolicy.clearAll()
    }

    private fun cancelStaleSessions(currentSessionId: Int) {
        for (id in sessionJobs.keys) {
            if (id < currentSessionId) {
                cancelSession(id)
            }
        }
    }
}
