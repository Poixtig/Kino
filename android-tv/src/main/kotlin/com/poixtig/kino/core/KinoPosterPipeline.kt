// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Structured Kotlin Coroutines pipeline for poster disk-index prewarming
 * and scope-bound asynchronous artwork tasks.
 */
object KinoPosterPipeline {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scopeJobs = ConcurrentHashMap<Int, CopyOnWriteArrayList<Job>>()

    @JvmStatic
    fun launchDiskIndexPrewarm(action: Runnable?): Job? {
        if (action == null) return null
        return scope.launch {
            try {
                action.run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun launchScoped(scopeToken: Int, action: Runnable?): Job? {
        if (action == null) return null
        val fresh = CopyOnWriteArrayList<Job>()
        val bucket = scopeJobs.putIfAbsent(scopeToken, fresh) ?: fresh
        lateinit var job: Job
        job =
            scope.launch {
                try {
                    action.run()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                } finally {
                    bucket.remove(job)
                    if (bucket.isEmpty()) {
                        scopeJobs.remove(scopeToken, bucket)
                    }
                }
            }
        bucket.add(job)
        return job
    }

    @JvmStatic
    fun cancelScope(scopeToken: Int) {
        if (scopeToken == 0) return
        val jobs = scopeJobs.remove(scopeToken) ?: return
        for (job in jobs) {
            job.cancel()
        }
    }

    @JvmStatic
    fun cancelAll() {
        val keys = scopeJobs.keys.toList()
        for (key in keys) {
            cancelScope(key)
        }
    }
}
