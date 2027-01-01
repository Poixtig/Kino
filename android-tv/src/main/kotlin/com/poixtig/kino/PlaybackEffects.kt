// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.media.audiofx.AudioEffect
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.view.View
import java.io.Closeable

/** Effects apply only to this player's audio session and rendering view. */
internal class PlaybackEffects : Closeable {
    @JvmField var equalizer: Equalizer? = null
    @JvmField var bass: BassBoost? = null
    @JvmField var loudness: LoudnessEnhancer? = null

    private fun releaseQuietly(effect: AudioEffect?) {
        if (effect == null) return
        try {
            effect.release()
        } catch (_: Exception) {
        }
    }

    fun applyLoudness(session: Int, boostDb: Int) {
        releaseQuietly(loudness)
        loudness = null
        val clamped = boostDb.coerceIn(0, 15)
        if (clamped <= 0 || session <= 0 || Build.VERSION.SDK_INT < 19) return
        var created: LoudnessEnhancer? = null
        try {
            val enh = LoudnessEnhancer(session)
            created = enh
            enh.setTargetGain(clamped * 100)
            enh.enabled = true
            loudness = enh
        } catch (_: Exception) {
            releaseQuietly(created ?: loudness)
            loudness = null
        }
    }

    @Throws(Exception::class)
    fun audio(session: Int, preset: Int) {
        close()
        if (preset == 0) return
        if (session <= 0) throw IllegalStateException("视频音轨尚未就绪")
        try {
            val eq = Equalizer(0, session)
            equalizer = eq
            val range = eq.bandLevelRange
            val bands = eq.numberOfBands
            for (band in 0 until bands) {
                val b = band.toShort()
                val frequency = eq.getCenterFreq(b) / 1000
                val gain = when (preset) {
                    1 -> if (frequency < 250) 300 else if (frequency > 4000) 120 else 0
                    2 -> if (frequency in 500..4000) 350 else -100
                    else -> if (frequency < 200) -500 else if (frequency > 4000) -100 else 200
                }
                eq.setBandLevel(b, gain.coerceIn(range[0].toInt(), range[1].toInt()).toShort())
            }
            eq.enabled = true
            if (preset == 1) {
                val bb = BassBoost(0, session)
                bass = bb
                if (bb.strengthSupported) bb.setStrength(350.toShort())
                bb.enabled = true
            }
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    override fun close() {
        releaseQuietly(loudness)
        loudness = null
        releaseQuietly(bass)
        bass = null
        releaseQuietly(equalizer)
        equalizer = null
    }

    companion object {
        /**
         * Platform `android.media.audiofx` session effects conflict with certain Android TV platform
         * post-processing HALs (`Hpeq`/`Avl`/`MS12 DAP`). Only fall back to platform
         * session effects when the active player backend has no in-app PCM/audio-filter pipeline.
         */
        @JvmStatic
        fun shouldUsePlatformAudioFx(supportsInAppAudioEffects: Boolean, isMpv: Boolean): Boolean =
            !supportsInAppAudioEffects && !isMpv

        @JvmStatic
        fun picture(view: View?, preset: Int) {
            if (view is VideoOutput) {
                view.picture(preset)
                return
            }
            if (preset == 0) {
                UiCompat.setLayerPaint(view, null)
                return
            }
            val color = ColorMatrix()
            color.setSaturation(if (preset == 1) 1.08f else if (preset == 2) 1.16f else 0.82f)
            val contrast = if (preset == 1) 1.02f else if (preset == 2) 1.10f else 0.94f
            val brightness = if (preset == 1) 7f else if (preset == 2) -3f else 4f
            val exposure = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, brightness,
                    0f, contrast, 0f, 0f, brightness,
                    0f, 0f, contrast, 0f, brightness,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            color.postConcat(exposure)
            val paint = Paint()
            paint.colorFilter = ColorMatrixColorFilter(color)
            UiCompat.setLayerPaint(view, paint)
        }
    }
}
