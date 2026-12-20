// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect

/** Decode only the declared image cue with the same size limits in the timeline and episode cards. */
internal object TvStoryboardImage {
    @JvmStatic
    fun decode(
        storyboard: TvSeekStoryboard,
        cue: TvSeekStoryboard.Cue,
        currentBudget: TvPreviewRangeFile.Budget,
    ): Bitmap? {
        var decoder: BitmapRegionDecoder? = null
        return try {
            val bytes = storyboard.sheet(cue, currentBudget)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0 || w > 8192 || h > 8192 || w.toLong() * h.toLong() > 8_388_608L) {
                return null
            }
            val right = if (cue.w == 0) w else cue.x + cue.w
            val bottom = if (cue.h == 0) h else cue.y + cue.h
            if (right > w || bottom > h) return null
            val crop = Rect(cue.x, cue.y, right, bottom)
            val sample = BitmapFactory.Options().apply { inSampleSize = 1 }
            while (crop.width() / sample.inSampleSize > 512 ||
                crop.height() / sample.inSampleSize > 288
            ) {
                sample.inSampleSize *= 2
            }
            decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            decoder?.decodeRegion(crop, sample)
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } finally {
            decoder?.recycle()
        }
    }
}
