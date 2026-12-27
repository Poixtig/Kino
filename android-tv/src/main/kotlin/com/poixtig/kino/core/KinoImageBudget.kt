// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import java.lang.ref.WeakReference
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Dynamic Dalvik heap budget and adaptive downsampling policy for Android TV poster decoding.
 * Tightens pixel budgets automatically under heap pressure and coordinates LruCache trimming
 * with KinoMemoryGuardian to prevent OOM spikes during rapid poster grid browsing.
 */
object KinoImageBudget {

    fun interface CacheTrimHandler {
        fun onTrim(level: Int)
    }

    private const val PRESSURE_RATIO = 0.72
    private const val CRITICAL_RATIO = 0.85
    private const val MAX_SAMPLE = 16_384

    @Volatile
    private var trimHandlerRef: WeakReference<CacheTrimHandler>? = null

    @JvmStatic
    fun registerTrimHandler(handler: CacheTrimHandler?) {
        trimHandlerRef = if (handler != null) WeakReference(handler) else null
    }

    @JvmStatic
    fun dispatchTrim(level: Int) {
        val handler = trimHandlerRef?.get() ?: return
        try {
            handler.onTrim(level)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun heapUsageRatio(): Double {
        val runtime = Runtime.getRuntime()
        val maxMem = runtime.maxMemory()
        if (maxMem <= 0L) return 0.0
        val used = runtime.totalMemory() - runtime.freeMemory()
        return used.toDouble() / maxMem.toDouble()
    }

    @JvmStatic
    fun isUnderMemoryPressure(): Boolean = heapUsageRatio() >= PRESSURE_RATIO

    @JvmStatic
    fun isCriticalMemoryPressure(): Boolean = heapUsageRatio() >= CRITICAL_RATIO

    @JvmStatic
    fun computeSampleSize(
        width: Int,
        height: Int,
        boxWidth: Int,
        boxHeight: Int,
        crop: Boolean,
        detail: Boolean,
    ): Int {
        if (width <= 0 || height <= 0) return 1
        val rawScale =
            if (crop) {
                max(boxWidth.toDouble() / width.toDouble(), boxHeight.toDouble() / height.toDouble())
            } else {
                min(boxWidth.toDouble() / width.toDouble(), boxHeight.toDouble() / height.toDouble())
            }
        val scale = min(1.0, max(0.0, rawScale))
        val desiredWidth = max(1, ceil(width * scale).toInt())
        val desiredHeight = max(1, ceil(height * scale).toInt())
        var sample = 1
        while (
            sample <= MAX_SAMPLE &&
            width / (sample * 2) >= desiredWidth &&
            height / (sample * 2) >= desiredHeight
        ) {
            sample *= 2
        }

        val ratio = heapUsageRatio()
        val baseMaxPixels = if (detail) 2L * 1024L * 1024L else 800L * 1024L
        val maxPixels =
            when {
                ratio >= CRITICAL_RATIO -> baseMaxPixels / 3L
                ratio >= PRESSURE_RATIO -> baseMaxPixels / 2L
                else -> baseMaxPixels
            }
        while (
            sample <= MAX_SAMPLE &&
            max(1, width / sample).toLong() * max(1, height / sample).toLong() > maxPixels
        ) {
            sample *= 2
        }
        return sample
    }

    @JvmStatic
    fun preferredBitmapConfig(detail: Boolean, tvDevice: Boolean): Bitmap.Config {
        if (isCriticalMemoryPressure()) return Bitmap.Config.RGB_565
        if (!detail && tvDevice) return Bitmap.Config.RGB_565
        return Bitmap.Config.ARGB_8888
    }

    @JvmStatic
    fun computeCacheBytes(memoryClassMb: Int): Int {
        val mb = max(10, min(64, memoryClassMb / 8))
        return mb * 1024 * 1024
    }

    /**
     * Returns 0 to evict all, >0 for target size in bytes, or -1 if no trim is needed.
     */
    @JvmStatic
    fun trimTargetBytes(maxSize: Int, level: Int): Int {
        if (maxSize <= 0) return -1
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            return 0
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        ) {
            return maxSize / 2
        }
        return -1
    }
}
