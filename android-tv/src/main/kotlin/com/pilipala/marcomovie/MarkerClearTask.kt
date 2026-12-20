// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** One storage worker; completion is emitted only after both durable stages. */
internal object MarkerClearTask {

    fun interface Write {
        @Throws(Exception::class)
        fun run()
    }

    fun interface Complete {
        fun run(newerCleared: Boolean, failure: Exception?)
    }

    @Volatile
    private var storageThread: Thread? = null

    private val WORK: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "marker-clear-storage").apply {
            isDaemon = true
            storageThread = this
        }
    }

    @JvmStatic
    fun requireWorker() {
        if (Thread.currentThread() !== storageThread) {
            throw IllegalStateException("Marker clear requires its storage worker")
        }
    }

    @JvmStatic
    fun submit(newer: Write, legacy: Write, complete: Complete) {
        WORK.execute {
            var done = false
            var failure: Exception? = null
            try {
                requireWorker()
                newer.run()
                done = true
                legacy.run()
            } catch (e: Exception) {
                failure = e
            }
            complete.run(done, failure)
        }
    }
}
