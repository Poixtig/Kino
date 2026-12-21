// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import java.util.concurrent.RejectedExecutionException

/**
 * Separable box-blur softening and ambient color extraction for [ImmersivePoster].
 * Recycles discarded blurred bitmaps when a newer poster revision supersedes an in-flight blur.
 */
internal object KinoImmersiveBlurHelper {

    @JvmStatic
    fun soften(poster: ImmersivePoster, bitmap: Bitmap?) {
        val a = poster.a
        val token = ++poster.revision
        val generation = a.generation
        if (bitmap == null || bitmap.isRecycled) {
            poster.backdrop.rawBitmap = null
            poster.backdrop.bitmap = null
            poster.backdrop.invalidate()
            return
        }
        poster.backdrop.rawBitmap = bitmap
        poster.backdrop.invalidate()
        try {
            ImmersivePoster.HD_POOL.execute {
                var blurred: Bitmap? = null
                try {
                    if (token != poster.revision ||
                        generation != a.generation ||
                        a.isFinishing ||
                        a.isDestroyed ||
                        bitmap.isRecycled
                    ) {
                        return@execute
                    }
                    val extractedAmbient =
                        MobileDetailScreen.extractAmbientColor(bitmap, 0xff090c14.toInt())
                    blurred = createSoftenedBitmap(bitmap, 72, 108, 3, 3)
                    val ui = a.ui
                    if (ui == null) {
                        recycleQuietly(blurred)
                        return@execute
                    }
                    val readyBlurred = blurred
                    blurred = null
                    ui.post {
                        if (token != poster.revision ||
                            generation != a.generation ||
                            a.isFinishing ||
                            a.isDestroyed ||
                            bitmap.isRecycled
                        ) {
                            recycleQuietly(readyBlurred)
                            return@post
                        }
                        poster.backdrop.rawBitmap = bitmap
                        poster.backdrop.bitmap = readyBlurred
                        if (poster.backdrop.wideBitmap == null) {
                            poster.backdrop.ambientColor = extractedAmbient
                            poster.onAmbientChanged?.onAmbientChanged(extractedAmbient)
                        }
                        poster.backdrop.invalidate()
                    }
                } catch (_: Throwable) {
                    recycleQuietly(blurred)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Pool shutting down during teardown; raw bitmap is already displayed.
        }
    }

    @JvmStatic
    fun createSoftenedBitmap(
        source: Bitmap?,
        targetW: Int,
        targetH: Int,
        passes: Int,
        radius: Int
    ): Bitmap? {
        if (source == null || source.isRecycled || targetW <= 0 || targetH <= 0) return null
        val safePasses = maxOf(0, passes)
        val safeRadius = maxOf(0, radius)
        // Never alter or recycle the shared image-cache bitmap.
        val small = Bitmap.createScaledBitmap(source, targetW, targetH, true)
        val src = IntArray(targetW * targetH)
        small.getPixels(src, 0, targetW, 0, 0, targetW, targetH)
        if (small !== source) small.recycle()
        com.poixtig.kino.media.KinoPixelNativeBridge
            .tryBoxBlurArgb(src, targetW, targetH, safePasses, safeRadius)
            ?.let { nativeBlurred ->
                return Bitmap.createBitmap(nativeBlurred, targetW, targetH, Bitmap.Config.ARGB_8888)
            }
        val tmp = IntArray(src.size)
        val window = safeRadius * 2 + 1
        for (pass in 0 until safePasses) {
            // Fast separable 1D horizontal blur
            for (y in 0 until targetH) {
                val row = y * targetW
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (dx in -safeRadius..safeRadius) {
                    val c = src[row + dx.coerceIn(0, targetW - 1)]
                    rSum += (c ushr 16) and 0xff
                    gSum += (c ushr 8) and 0xff
                    bSum += c and 0xff
                }
                for (x in 0 until targetW) {
                    tmp[row + x] =
                        (0xff000000.toInt()) or
                            ((rSum / window) shl 16) or
                            ((gSum / window) shl 8) or
                            (bSum / window)
                    val addX = minOf(targetW - 1, x + safeRadius + 1)
                    val subX = maxOf(0, x - safeRadius)
                    val addC = src[row + addX]
                    val subC = src[row + subX]
                    rSum += ((addC ushr 16) and 0xff) - ((subC ushr 16) and 0xff)
                    gSum += ((addC ushr 8) and 0xff) - ((subC ushr 8) and 0xff)
                    bSum += (addC and 0xff) - (subC and 0xff)
                }
            }
            // Fast separable 1D vertical blur
            for (x in 0 until targetW) {
                var rSum = 0
                var gSum = 0
                var bSum = 0
                for (dy in -safeRadius..safeRadius) {
                    val c = tmp[dy.coerceIn(0, targetH - 1) * targetW + x]
                    rSum += (c ushr 16) and 0xff
                    gSum += (c ushr 8) and 0xff
                    bSum += c and 0xff
                }
                for (y in 0 until targetH) {
                    src[y * targetW + x] =
                        (0xff000000.toInt()) or
                            ((rSum / window) shl 16) or
                            ((gSum / window) shl 8) or
                            (bSum / window)
                    val addY = minOf(targetH - 1, y + safeRadius + 1)
                    val subY = maxOf(0, y - safeRadius)
                    val addC = tmp[addY * targetW + x]
                    val subC = tmp[subY * targetW + x]
                    rSum += ((addC ushr 16) and 0xff) - ((subC ushr 16) and 0xff)
                    gSum += ((addC ushr 8) and 0xff) - ((subC ushr 8) and 0xff)
                    bSum += (addC and 0xff) - (subC and 0xff)
                }
            }
        }
        return Bitmap.createBitmap(src, targetW, targetH, Bitmap.Config.ARGB_8888)
    }

    private fun recycleQuietly(bmp: Bitmap?) {
        if (bmp != null && !bmp.isRecycled) {
            try {
                bmp.recycle()
            } catch (_: Throwable) {
            }
        }
    }
}
