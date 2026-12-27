// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Pure-JVM in-app PCM audio processor providing EQ presets, 5.1/7.1 center-channel dialogue
 * enhancement, RMS-envelope Night-Mode DRC (dynamic range compression), and soft-limited loudness
 * boost inside Media3's `DefaultAudioSink`.
 *
 * Running EQ/DRC/Loudness in-app avoids attaching vendor `android.media.audiofx` session chains
 * that can disrupt TV hardware post-processing pipelines, while automatically bypassing non-PCM
 * hardware bitstream passthrough (AC-3 / E-AC-3 / TrueHD / DTS).
 */
internal class TvAudioEffectProcessor @JvmOverloads constructor(
    initialPreset: Int = PRESET_ORIGINAL,
    initialBoostDb: Int = 0,
) : BaseAudioProcessor() {
    @Volatile private var requestedPreset: Int = PRESET_ORIGINAL
    @Volatile private var requestedBoostDb: Int = 0

    private var activePreset: Int = -1
    private var configuredSampleRate: Int = 0
    private var configuredChannels: Int = 0
    private var stageCount: Int = 0

    // Per-channel linear gain multipliers (used for 5.1/7.1 center-channel dialogue boost & LFE trim).
    private val channelGain = DoubleArray(MAX_CHANNELS) { 1.0 }

    // RMS-envelope feed-forward Night-Mode DRC state (zero-allocation per-frame).
    private var drcEnabled: Boolean = false
    private var drcAttackCoeff: Double = 0.0
    private var drcReleaseCoeff: Double = 0.0
    private var drcEnvSq: Double = 0.0

    // Up to 3 cascaded biquad stages per audio channel (Direct Form II Transposed).
    private val b0 = DoubleArray(3)
    private val b1 = DoubleArray(3)
    private val b2 = DoubleArray(3)
    private val a1 = DoubleArray(3)
    private val a2 = DoubleArray(3)
    private val z1 = Array(3) { DoubleArray(MAX_CHANNELS) }
    private val z2 = Array(3) { DoubleArray(MAX_CHANNELS) }

    init {
        setAudioEffect(initialPreset)
        setLoudnessBoostDb(initialBoostDb)
    }

    fun setAudioEffect(preset: Int) {
        requestedPreset = clampPreset(preset)
    }

    fun setLoudnessBoostDb(boostDb: Int) {
        requestedBoostDb = clampBoostDb(boostDb)
    }

    fun getAudioEffect(): Int = requestedPreset

    fun getLoudnessBoostDb(): Int = requestedBoostDb

    @Throws(UnhandledAudioFormatException::class)
    override fun onConfigure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.sampleRate <= 0 ||
            inputAudioFormat.channelCount <= 0 ||
            inputAudioFormat.channelCount > MAX_CHANNELS
        ) {
            return AudioFormat.NOT_SET
        }
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioFormat.NOT_SET
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return

        val preset = requestedPreset
        val boostDb = requestedBoostDb
        val channels = inputAudioFormat.channelCount
        val sampleRate = inputAudioFormat.sampleRate
        val encoding = inputAudioFormat.encoding

        val out = replaceOutputBuffer(remaining)
        if (preset == PRESET_ORIGINAL && boostDb == 0) {
            if (activePreset != PRESET_ORIGINAL) {
                activePreset = PRESET_ORIGINAL
                stageCount = 0
                drcEnabled = false
                resetFilterStates()
            }
            out.put(inputBuffer)
            out.flip()
            return
        }

        ensureFilterDesign(preset, sampleRate, channels)
        val masterGain = boostDbToLinearGain(boostDb).toDouble()
        val stages = stageCount
        val useDrc = drcEnabled
        val frameSamples = DoubleArray(channels)

        if (encoding == C.ENCODING_PCM_16BIT) {
            val frameBytes = channels * 2
            val frames = remaining / frameBytes
            for (f in 0 until frames) {
                var frameSqSum = 0.0
                for (c in 0 until channels) {
                    var sample = (inputBuffer.short / 32768.0) * channelGain[c]
                    for (s in 0 until stages) {
                        val y = b0[s] * sample + z1[s][c]
                        z1[s][c] = b1[s] * sample - a1[s] * y + z2[s][c]
                        z2[s][c] = b2[s] * sample - a2[s] * y
                        sample = y
                    }
                    frameSamples[c] = sample
                    if (useDrc) frameSqSum += sample * sample
                }
                val dynGain = if (useDrc) computeNightDrcGain(frameSqSum / channels) else 1.0
                val totalGain = masterGain * dynGain
                for (c in 0 until channels) {
                    val scaled = softLimit((frameSamples[c] * totalGain).toFloat())
                    val pcm = (scaled * 32767.0f).roundToInt().coerceIn(-32768, 32767)
                    out.putShort(pcm.toShort())
                }
            }
            while (inputBuffer.hasRemaining()) {
                out.put(inputBuffer.get())
            }
        } else {
            val frameBytes = channels * 4
            val frames = remaining / frameBytes
            for (f in 0 until frames) {
                var frameSqSum = 0.0
                for (c in 0 until channels) {
                    val raw = inputBuffer.float
                    var sample =
                        (if (!raw.isNaN() && !raw.isInfinite()) raw.toDouble() else 0.0) * channelGain[c]
                    for (s in 0 until stages) {
                        val y = b0[s] * sample + z1[s][c]
                        z1[s][c] = b1[s] * sample - a1[s] * y + z2[s][c]
                        z2[s][c] = b2[s] * sample - a2[s] * y
                        sample = y
                    }
                    frameSamples[c] = sample
                    if (useDrc) frameSqSum += sample * sample
                }
                val dynGain = if (useDrc) computeNightDrcGain(frameSqSum / channels) else 1.0
                val totalGain = masterGain * dynGain
                for (c in 0 until channels) {
                    out.putFloat(softLimit((frameSamples[c] * totalGain).toFloat()))
                }
            }
            while (inputBuffer.hasRemaining()) {
                out.put(inputBuffer.get())
            }
        }
        out.flip()
    }

    /**
     * Smooth RMS-envelope feed-forward Night-Mode DRC compressor:
     * - Lifts quiet dialogue by +4.5 dB makeup gain.
     * - Compresses loud transients above -18 dBFS at 3.5:1 (8ms attack / 180ms release).
     */
    private fun computeNightDrcGain(meanSquare: Double): Double {
        val coeff = if (meanSquare > drcEnvSq) drcAttackCoeff else drcReleaseCoeff
        drcEnvSq = coeff * drcEnvSq + (1.0 - coeff) * meanSquare
        val rms = sqrt(drcEnvSq)
        val compressionGain =
            if (rms > NIGHT_DRC_THRESHOLD) {
                (rms / NIGHT_DRC_THRESHOLD).pow(NIGHT_DRC_SLOPE)
            } else {
                1.0
            }
        return compressionGain * NIGHT_DRC_MAKEUP_GAIN
    }

    override fun onFlush() {
        resetFilterStates()
    }

    override fun onReset() {
        activePreset = -1
        configuredSampleRate = 0
        configuredChannels = 0
        stageCount = 0
        drcEnabled = false
        resetFilterStates()
    }

    private fun resetFilterStates() {
        for (s in 0 until 3) {
            z1[s].fill(0.0)
            z2[s].fill(0.0)
        }
        drcEnvSq = 0.0
    }

    private fun ensureFilterDesign(preset: Int, sampleRate: Int, channels: Int) {
        if (preset == activePreset &&
            sampleRate == configuredSampleRate &&
            channels == configuredChannels
        ) {
            return
        }
        activePreset = preset
        configuredSampleRate = sampleRate
        configuredChannels = channels
        resetFilterStates()
        channelGain.fill(1.0)
        drcEnabled = false
        drcAttackCoeff = exp(-1.0 / (sampleRate * 0.008))
        drcReleaseCoeff = exp(-1.0 / (sampleRate * 0.180))

        when (preset) {
            PRESET_CINEMA -> {
                // Cinema: warm low-end punch + crisp high-frequency clarity.
                setLowShelf(0, sampleRate, 160.0, 0.75, 4.5)
                setHighShelf(1, sampleRate, 4500.0, 0.75, 1.5)
                stageCount = 2
            }
            PRESET_VOCAL -> {
                // Clear vocals: lift dialogue presence band, trim low rumble & harsh sibilance.
                // On 5.1/7.1 cinema mixes (FL, FR, FC, LFE, BL, BR, ...), boost Center (c=2) +3.5 dB
                // and gently attenuate LFE (c=3) & surrounds (c>=4) so dialogue cuts through cleanly.
                setLowShelf(0, sampleRate, 150.0, 0.75, -1.5)
                setPeaking(1, sampleRate, 1600.0, 0.85, 3.5)
                setHighShelf(2, sampleRate, 6000.0, 0.75, -1.0)
                stageCount = 3
                if (channels >= 6) {
                    channelGain[2] = 1.50 // FC +3.5 dB
                    channelGain[3] = 0.71 // LFE -3.0 dB
                    for (c in 4 until channels) {
                        channelGain[c] = 0.84 // Surrounds -1.5 dB
                    }
                }
            }
            PRESET_SOFT_BASS -> {
                // Night Mode (DRC + soft bass): attenuate sub/low rumble, lift vocal clarity,
                // enable RMS-envelope DRC compressor, and on 5.1/7.1 lift Center +3.0 dB while
                // trimming LFE -8.0 dB so sudden explosions stay gentle at night.
                setLowShelf(0, sampleRate, 180.0, 0.75, -5.0)
                setPeaking(1, sampleRate, 1200.0, 0.85, 2.0)
                stageCount = 2
                drcEnabled = true
                if (channels >= 6) {
                    channelGain[2] = 1.41 // FC +3.0 dB
                    channelGain[3] = 0.40 // LFE -8.0 dB
                    for (c in 4 until channels) {
                        channelGain[c] = 0.79 // Surrounds -2.0 dB
                    }
                }
            }
            else -> stageCount = 0
        }
    }

    private fun setPeaking(stage: Int, sr: Int, freqHz: Double, q: Double, gainDb: Double) {
        val clampedFreq = freqHz.coerceIn(20.0, sr * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * clampedFreq / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val norm = 1.0 + alpha / a
        b0[stage] = (1.0 + alpha * a) / norm
        b1[stage] = (-2.0 * cosW0) / norm
        b2[stage] = (1.0 - alpha * a) / norm
        a1[stage] = (-2.0 * cosW0) / norm
        a2[stage] = (1.0 - alpha / a) / norm
    }

    private fun setLowShelf(stage: Int, sr: Int, freqHz: Double, slope: Double, gainDb: Double) {
        val clampedFreq = freqHz.coerceIn(20.0, sr * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * clampedFreq / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 / 2.0) * sqrt(maxOf(0.01, (a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0))
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val norm = (a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha
        b0[stage] = (a * ((a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha)) / norm
        b1[stage] = (2.0 * a * ((a - 1.0) - (a + 1.0) * cosW0)) / norm
        b2[stage] = (a * ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha)) / norm
        a1[stage] = (-2.0 * ((a - 1.0) + (a + 1.0) * cosW0)) / norm
        a2[stage] = ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha) / norm
    }

    private fun setHighShelf(stage: Int, sr: Int, freqHz: Double, slope: Double, gainDb: Double) {
        val clampedFreq = freqHz.coerceIn(20.0, sr * 0.45)
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * clampedFreq / sr
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val alpha = (sinW0 / 2.0) * sqrt(maxOf(0.01, (a + 1.0 / a) * (1.0 / slope - 1.0) + 2.0))
        val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
        val norm = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
        b0[stage] = (a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)) / norm
        b1[stage] = (-2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)) / norm
        b2[stage] = (a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)) / norm
        a1[stage] = (2.0 * ((a - 1.0) - (a + 1.0) * cosW0)) / norm
        a2[stage] = ((a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha) / norm
    }

    companion object {
        const val PRESET_ORIGINAL: Int = 0
        const val PRESET_CINEMA: Int = 1
        const val PRESET_VOCAL: Int = 2
        const val PRESET_SOFT_BASS: Int = 3

        private const val MAX_CHANNELS: Int = 8
        private const val LIMITER_KNEE: Float = 0.85f
        private const val LIMITER_HEADROOM: Float = 1.0f - LIMITER_KNEE

        // Night-Mode DRC constants: -18 dBFS threshold, 3.5:1 ratio, +4.5 dB makeup gain
        private const val NIGHT_DRC_THRESHOLD: Double = 0.12589254 // 10^(-18/20)
        private const val NIGHT_DRC_SLOPE: Double = (1.0 / 3.5) - 1.0 // -0.7143
        private const val NIGHT_DRC_MAKEUP_GAIN: Double = 1.678804 // 10^(4.5/20)

        @JvmStatic
        fun clampPreset(preset: Int): Int = preset.coerceIn(PRESET_ORIGINAL, PRESET_SOFT_BASS)

        @JvmStatic
        fun clampBoostDb(boostDb: Int): Int = boostDb.coerceIn(0, 15)

        @JvmStatic
        fun boostDbToLinearGain(boostDb: Int): Float {
            val clamped = clampBoostDb(boostDb)
            if (clamped <= 0) return 1.0f
            return 10.0.pow(clamped / 20.0).toFloat()
        }

        /** Smooth soft-knee limiter keeping boosted PCM clean and strictly within [-1, 1]. */
        @JvmStatic
        fun softLimit(x: Float): Float {
            if (x.isNaN() || x.isInfinite()) return 0.0f
            val mag = abs(x)
            if (mag <= LIMITER_KNEE) return x
            val excess = (mag - LIMITER_KNEE) / LIMITER_HEADROOM
            val compressed = LIMITER_KNEE + LIMITER_HEADROOM * tanh(excess.toDouble()).toFloat()
            return if (x >= 0.0f) compressed else -compressed
        }
    }
}
