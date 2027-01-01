// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.util.ArrayList

/**
 * Thread-safe bounded `inBitmap` reuse pool for transient and cancelled poster decodes.
 *
 * Only accepts mutable bitmaps that are guaranteed unreferenced by any live ImageView or LruCache
 * (e.g., pre-downscale decode buffers and cancelled/stale decode outputs), preventing any
 * use-after-reuse visual corruption while cutting native pixel allocation churn during rapid
 * D-pad scrolling.
 */
object KinoBitmapPool {
    private const val MAX_POOL_BYTES = 8 * 1024 * 1024 // 8 MiB cap
    private const val MAX_SINGLE_BITMAP_BYTES = 2 * 1024 * 1024 // 2 MiB per slot
    private const val MAX_ENTRIES = 24

    private val lock = Any()
    private val pool = ArrayList<Bitmap>(MAX_ENTRIES)
    private var currentBytes = 0

    @JvmStatic
    fun decodeReusable(bytes: ByteArray, options: BitmapFactory.Options): Bitmap? {
        val sample = if (options.inSampleSize > 1) options.inSampleSize else 1
        val outW = options.outWidth
        val outH = options.outHeight
        options.inMutable = true

        var candidate: Bitmap? = null
        if (outW > 0 && outH > 0) {
            val targetW = (outW + sample - 1) / sample
            val targetH = (outH + sample - 1) / sample
            val config = options.inPreferredConfig ?: Bitmap.Config.ARGB_8888
            val bpp = bytesPerPixel(config)
            val needed = targetW.toLong() * targetH.toLong() * bpp.toLong()
            if (needed in 1L..MAX_SINGLE_BITMAP_BYTES.toLong()) {
                candidate = acquire(needed.toInt(), config)
            }
        }

        if (candidate != null) {
            options.inBitmap = candidate
            try {
                return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            } catch (_: IllegalArgumentException) {
                // Format/config rejected by Skia for inBitmap reuse; return candidate and decode fresh.
                options.inBitmap = null
                recycleOrPool(candidate)
            } catch (_: OutOfMemoryError) {
                options.inBitmap = null
                if (!candidate.isRecycled) candidate.recycle()
                clear()
                return null
            }
        }
        options.inBitmap = null
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: OutOfMemoryError) {
            clear()
            null
        }
    }

    @JvmStatic
    fun recycleOrPool(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled) return
        if (!bitmap.isMutable) {
            bitmap.recycle()
            return
        }
        val size = bitmap.allocationByteCount
        if (size <= 0 || size > MAX_SINGLE_BITMAP_BYTES) {
            bitmap.recycle()
            return
        }
        var evicted: ArrayList<Bitmap>? = null
        synchronized(lock) {
            if (bitmap.isRecycled) return
            pool.add(bitmap)
            currentBytes += size
            while (pool.size > MAX_ENTRIES || currentBytes > MAX_POOL_BYTES) {
                val oldest = pool.removeAt(0)
                currentBytes -= oldest.allocationByteCount
                val list = evicted ?: ArrayList<Bitmap>(2).also { evicted = it }
                list.add(oldest)
            }
        }
        evicted?.let { list ->
            for (b in list) {
                if (!b.isRecycled) b.recycle()
            }
        }
    }

    @JvmStatic
    fun clear() {
        val toRecycle: ArrayList<Bitmap>
        synchronized(lock) {
            if (pool.isEmpty()) return
            toRecycle = ArrayList(pool)
            pool.clear()
            currentBytes = 0
        }
        for (b in toRecycle) {
            if (!b.isRecycled) b.recycle()
        }
    }

    private fun acquire(minBytes: Int, preferredConfig: Bitmap.Config): Bitmap? {
        val maxAcceptable = minBytes * 2
        synchronized(lock) {
            var bestIdx = -1
            var bestBytes = Int.MAX_VALUE
            var i = pool.size - 1
            while (i >= 0) {
                val b = pool[i]
                if (b.isRecycled || !b.isMutable) {
                    pool.removeAt(i)
                    i--
                    continue
                }
                val alloc = b.allocationByteCount
                if (alloc >= minBytes && alloc <= maxAcceptable && b.config == preferredConfig && alloc < bestBytes) {
                    bestBytes = alloc
                    bestIdx = i
                }
                i--
            }
            if (bestIdx >= 0) {
                val chosen = pool.removeAt(bestIdx)
                currentBytes -= chosen.allocationByteCount
                if (currentBytes < 0) currentBytes = 0
                return chosen
            }
            return null
        }
    }

    private fun bytesPerPixel(config: Bitmap.Config): Int =
        when (config) {
            Bitmap.Config.RGB_565, Bitmap.Config.ARGB_4444 -> 2
            Bitmap.Config.ALPHA_8 -> 1
            else -> 4
        }
}
