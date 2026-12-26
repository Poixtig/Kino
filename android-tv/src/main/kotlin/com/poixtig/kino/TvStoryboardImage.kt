// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect

/**
 * Bounded sprite-sheet cue region decoder for seek storyboard previews and episode thumbnails.
 */
internal object TvStoryboardImage {

    private const val MAX_SHEET_EDGE = 8192
    private const val MAX_SHEET_PIXELS = 8_388_608L
    private const val MAX_DECODED_WIDTH = 512
    private const val MAX_DECODED_HEIGHT = 288

    @JvmStatic
    fun decode(
        storyboard: TvSeekStoryboard,
        cue: TvSeekStoryboard.Cue,
        currentBudget: TvPreviewRangeFile.Budget,
    ): Bitmap? {
        var regionDecoder: BitmapRegionDecoder? = null
        return try {
            val payload = storyboard.sheet(cue, currentBudget)
            val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(payload, 0, payload.size, probe)
            val sheetW = probe.outWidth
            val sheetH = probe.outHeight
            if (!isSafeSheetSize(sheetW, sheetH)) return null

            val cropRight = if (cue.w == 0) sheetW else cue.x + cue.w
            val cropBottom = if (cue.h == 0) sheetH else cue.y + cue.h
            if (cue.x < 0 || cue.y < 0 || cropRight > sheetW || cropBottom > sheetH) return null

            val region = Rect(cue.x, cue.y, cropRight, cropBottom)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(region.width(), region.height())
            }
            regionDecoder = BitmapRegionDecoder.newInstance(payload, 0, payload.size, false)
            regionDecoder?.decodeRegion(region, decodeOpts)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            regionDecoder?.recycle()
        }
    }

    private fun isSafeSheetSize(width: Int, height: Int): Boolean =
        width in 1..MAX_SHEET_EDGE &&
            height in 1..MAX_SHEET_EDGE &&
            width.toLong() * height.toLong() <= MAX_SHEET_PIXELS

    private fun computeSampleSize(width: Int, height: Int): Int {
        var sample = 1
        while (width / sample > MAX_DECODED_WIDTH || height / sample > MAX_DECODED_HEIGHT) {
            sample = sample shl 1
        }
        return sample
    }
}
