// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import com.poixtig.kino.core.KinoExecutors
import java.util.concurrent.atomic.AtomicBoolean

/** The first codec-list lookup on Android 9 builds a process-wide platform table. */
internal object TvPlatformCodecList {
    private val started = AtomicBoolean()

    @JvmStatic
    fun onPlatformListUsed() {
        started.set(true)
    }

    @JvmStatic
    fun onForegroundVodSelected(context: Context) {
        if (Build.VERSION.SDK_INT != 28 || !started.compareAndSet(false, true)) return
        try {
            val application = context.applicationContext
            KinoExecutors.executeIo(Runnable { readPlatformList(application) })
        } catch (_: RuntimeException) {
            // A saturated process can continue preparing playback on its existing threads.
        } catch (_: OutOfMemoryError) {
            // Skip opportunistic warmup under memory pressure.
        }
    }

    private fun readPlatformList(application: Context) {
        try {
            val am = application.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return
            if (am.isLowRamDevice || am.memoryClass <= 128) return
            val memory = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memory)
            val heap = Runtime.getRuntime()
            val freeHeap = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
            if (!hasMemoryHeadroom(memory.lowMemory, memory.availMem, memory.threshold, freeHeap)) {
                return
            }
            val before = SystemClock.elapsedRealtime()
            // Android 9 initializes its regular and all-codec arrays under the same framework lock.
            val count = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.size
            AppLog.i(
                "TvCodecList",
                "Platform codec table ready in ${SystemClock.elapsedRealtime() - before} ms ($count entries)",
            )
        } catch (_: RuntimeException) {
            // Media3 can perform its usual lookup on demand.
        } catch (_: LinkageError) {
        } catch (_: OutOfMemoryError) {
        }
    }

    @JvmStatic
    fun hasMemoryHeadroom(
        lowMemory: Boolean,
        available: Long,
        threshold: Long,
        freeHeap: Long,
    ): Boolean = !lowMemory && available > threshold && freeHeap >= 32L * 1024L * 1024L
}
