// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoAppHost

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.View
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Subtle matte Apple TV-style acoustic tick on D-pad navigation and confirm actions. Synthesized in
 * memory (~7ms PCM WAV) and cached in [Context.getCacheDir], costing zero bundled APK assets and
 * zero main-thread I/O.
 */
internal object TvFocusSound {
    const val SAMPLE_RATE_HZ: Int = 44100
    const val MIN_TICK_INTERVAL_MS: Long = 38L
    const val MIN_BOUNDARY_INTERVAL_MS: Long = 180L

    private const val FOCUS_VOLUME: Float = 0.16f
    private const val CONFIRM_VOLUME: Float = 0.20f
    private const val BOUNDARY_VOLUME: Float = 0.15f
    private const val BACK_VOLUME: Float = 0.14f

    @Volatile
    private var pool: SoundPool? = null
    private var tickSoundId: Int = 0
    private var confirmSoundId: Int = 0
    private var boundarySoundId: Int = 0
    private var backSoundId: Int = 0

    @Volatile
    private var loading: Boolean = false

    @Volatile
    private var ready: Boolean = false

    @Volatile
    private var cachedEnabled: Boolean? = null

    private var lastTickUptimeMs: Long = 0L
    private var lastBoundaryUptimeMs: Long = 0L

    private val INIT_POOL =
        com.poixtig.kino.core.KinoLanServerRuntime.openSession("kino-focus-sound", 1, 8)

    @JvmStatic
    fun invalidateEnabledCache() {
        cachedEnabled = null
    }

    @JvmStatic
    fun isEnabled(ctx: Context?): Boolean {
        if (ctx == null) return false
        val cached = cachedEnabled
        if (cached != null) return cached
        val value = com.poixtig.kino.core.KinoSettingsRepository.current(ctx).tvFocusSound
        cachedEnabled = value
        return value
    }

    private fun playAsync(soundId: Int, volume: Float) {
        val activePool = pool
        if (activePool == null || soundId == 0) return
        try {
            INIT_POOL.execute {
                try {
                    activePool.play(soundId, volume, volume, 1, 0, 1.0f)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun shouldPlayTick(
        soundEnabled: Boolean,
        isTv: Boolean,
        inHiddenFullscreenPlayer: Boolean,
        nowUptimeMs: Long,
        lastPlayedUptimeMs: Long,
    ): Boolean {
        if (!soundEnabled || !isTv || inHiddenFullscreenPlayer) return false
        return nowUptimeMs - lastPlayedUptimeMs >= MIN_TICK_INTERVAL_MS
    }

    /** Synthesizes a click-free 16-bit mono PCM WAV tick (~7.2ms nav tick / ~11.3ms confirm). */
    @JvmStatic
    fun buildTickWavBytes(confirm: Boolean): ByteArray {
        val sampleCount = if (confirm) 500 else 320
        val dataBytes = sampleCount * 2
        val wav = ByteArray(44 + dataBytes)
        writeWavHeader(wav, dataBytes)

        val attackSec = 0.0008
        val decayTau = if (confirm) 0.0024 else 0.0015
        val peakAmp = if (confirm) 0.44 else 0.36
        for (i in 0 until sampleCount) {
            val t = i / SAMPLE_RATE_HZ.toDouble()
            var env = exp(-t / decayTau)
            if (t < attackSec) {
                env *= 0.5 * (1.0 - cos(PI * (t / attackSec)))
            }
            if (i >= sampleCount - 24) {
                env *= (sampleCount - 1 - i) / 24.0
            }
            val wave =
                if (confirm) {
                    0.65 * sin(2.0 * PI * 520.0 * t) + 0.35 * sin(2.0 * PI * 780.0 * t)
                } else {
                    val freq = 660.0 - 350.0 * (i / sampleCount.toDouble())
                    sin(2.0 * PI * freq * t)
                }
            val sample = (wave * env * peakAmp * 32767.0).roundToInt().toShort().toInt()
            writeShortLe(wav, 44 + i * 2, sample)
        }
        return wav
    }

    /** Synthesizes a muted low woody thud (~9ms) for D-pad edge boundary hits. */
    @JvmStatic
    fun buildBoundaryWavBytes(): ByteArray {
        val sampleCount = 400
        val dataBytes = sampleCount * 2
        val wav = ByteArray(44 + dataBytes)
        writeWavHeader(wav, dataBytes)
        val attackSec = 0.0009
        val decayTau = 0.0022
        val peakAmp = 0.42
        for (i in 0 until sampleCount) {
            val t = i / SAMPLE_RATE_HZ.toDouble()
            var env = exp(-t / decayTau)
            if (t < attackSec) env *= 0.5 * (1.0 - cos(PI * (t / attackSec)))
            if (i >= sampleCount - 24) env *= (sampleCount - 1 - i) / 24.0
            val freq = 210.0 - 75.0 * (i / sampleCount.toDouble())
            val wave =
                0.78 * sin(2.0 * PI * freq * t) + 0.22 * sin(2.0 * PI * (freq * 0.5) * t)
            val sample = (wave * env * peakAmp * 32767.0).roundToInt().toShort().toInt()
            writeShortLe(wav, 44 + i * 2, sample)
        }
        return wav
    }

    /** Synthesizes a soft downward tone (~8.2ms) for Back/dismiss actions. */
    @JvmStatic
    fun buildBackWavBytes(): ByteArray {
        val sampleCount = 360
        val dataBytes = sampleCount * 2
        val wav = ByteArray(44 + dataBytes)
        writeWavHeader(wav, dataBytes)
        val attackSec = 0.0008
        val decayTau = 0.0019
        val peakAmp = 0.34
        for (i in 0 until sampleCount) {
            val t = i / SAMPLE_RATE_HZ.toDouble()
            var env = exp(-t / decayTau)
            if (t < attackSec) env *= 0.5 * (1.0 - cos(PI * (t / attackSec)))
            if (i >= sampleCount - 24) env *= (sampleCount - 1 - i) / 24.0
            val freq = 520.0 - 180.0 * (i / sampleCount.toDouble())
            val wave = sin(2.0 * PI * freq * t)
            val sample = (wave * env * peakAmp * 32767.0).roundToInt().toShort().toInt()
            writeShortLe(wav, 44 + i * 2, sample)
        }
        return wav
    }

    private fun writeWavHeader(wav: ByteArray, dataBytes: Int) {
        wav[0] = 'R'.code.toByte()
        wav[1] = 'I'.code.toByte()
        wav[2] = 'F'.code.toByte()
        wav[3] = 'F'.code.toByte()
        writeIntLe(wav, 4, 36 + dataBytes)
        wav[8] = 'W'.code.toByte()
        wav[9] = 'A'.code.toByte()
        wav[10] = 'V'.code.toByte()
        wav[11] = 'E'.code.toByte()
        wav[12] = 'f'.code.toByte()
        wav[13] = 'm'.code.toByte()
        wav[14] = 't'.code.toByte()
        wav[15] = ' '.code.toByte()
        writeIntLe(wav, 16, 16)
        writeShortLe(wav, 20, 1)
        writeShortLe(wav, 22, 1)
        writeIntLe(wav, 24, SAMPLE_RATE_HZ)
        writeIntLe(wav, 28, SAMPLE_RATE_HZ * 2)
        writeShortLe(wav, 32, 2)
        writeShortLe(wav, 34, 16)
        wav[36] = 'd'.code.toByte()
        wav[37] = 'a'.code.toByte()
        wav[38] = 't'.code.toByte()
        wav[39] = 'a'.code.toByte()
        writeIntLe(wav, 40, dataBytes)
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun ensureLoadedAsync(ctx: Context?) {
        if (ready || loading || ctx == null) return
        val app = ctx.applicationContext ?: return
        loading = true
        INIT_POOL.execute {
            try {
                val cacheDir = app.cacheDir ?: return@execute
                val tickFile = File(cacheDir, "tv_focus_tick_v1.wav")
                val confirmFile = File(cacheDir, "tv_focus_confirm_v1.wav")
                val boundaryFile = File(cacheDir, "tv_focus_boundary_v1.wav")
                val backFile = File(cacheDir, "tv_focus_back_v1.wav")
                if (!tickFile.isFile || tickFile.length() <= 44L) {
                    writeFileBytes(tickFile, buildTickWavBytes(false))
                }
                if (!confirmFile.isFile || confirmFile.length() <= 44L) {
                    writeFileBytes(confirmFile, buildTickWavBytes(true))
                }
                if (!boundaryFile.isFile || boundaryFile.length() <= 44L) {
                    writeFileBytes(boundaryFile, buildBoundaryWavBytes())
                }
                if (!backFile.isFile || backFile.length() <= 44L) {
                    writeFileBytes(backFile, buildBackWavBytes())
                }
                val attrs =
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                val nextPool =
                    SoundPool.Builder()
                        .setMaxStreams(3)
                        .setAudioAttributes(attrs)
                        .build()
                val tId = nextPool.load(tickFile.absolutePath, 1)
                val cId = nextPool.load(confirmFile.absolutePath, 1)
                val bId = nextPool.load(boundaryFile.absolutePath, 1)
                val kId = nextPool.load(backFile.absolutePath, 1)
                tickSoundId = tId
                confirmSoundId = cId
                boundarySoundId = bId
                backSoundId = kId
                pool = nextPool
                ready = tId != 0 && cId != 0
            } catch (_: Throwable) {
            } finally {
                loading = false
            }
        }
    }

    @Throws(Exception::class)
    private fun writeFileBytes(file: File, bytes: ByteArray) {
        FileOutputStream(file).use { out -> out.write(bytes) }
    }

    private fun isInHiddenFullscreenPlayback(a: KinoAppHost?): Boolean =
        a != null && a.isInHiddenFullscreenPlayback

    @JvmStatic
    fun prewarm(a: KinoAppHost?) {
        if (a != null && a.isTvMode() && isEnabled(a.appContext)) {
            ensureLoadedAsync(a.appContext)
        }
    }

    @JvmStatic
    fun onFocusMoved(a: KinoAppHost?, oldFocus: View?, newFocus: View?) {
        if (a == null || oldFocus == null || newFocus == null || oldFocus === newFocus) return
        if (!isEnabled(a.appContext)) return
        val now = SystemClock.uptimeMillis()
        if (!shouldPlayTick(true, true, isInHiddenFullscreenPlayback(a), now, lastTickUptimeMs)) {
            return
        }
        lastTickUptimeMs = now
        if (!ready || pool == null || tickSoundId == 0) {
            ensureLoadedAsync(a.appContext)
            return
        }
        playAsync(tickSoundId, FOCUS_VOLUME)
    }

    @JvmStatic
    fun onConfirmKey(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext)) return
        if (isInHiddenFullscreenPlayback(a)) return
        if (!ready || pool == null || confirmSoundId == 0) {
            ensureLoadedAsync(a.appContext)
            return
        }
        lastTickUptimeMs = SystemClock.uptimeMillis()
        playAsync(confirmSoundId, CONFIRM_VOLUME)
    }

    @JvmStatic
    fun onBoundaryHit(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext)) return
        if (isInHiddenFullscreenPlayback(a)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastBoundaryUptimeMs < MIN_BOUNDARY_INTERVAL_MS) return
        lastBoundaryUptimeMs = now
        if (!ready || pool == null || boundarySoundId == 0) {
            ensureLoadedAsync(a.appContext)
            return
        }
        playAsync(boundarySoundId, BOUNDARY_VOLUME)
    }

    @JvmStatic
    fun onBackKey(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext)) return
        if (isInHiddenFullscreenPlayback(a)) return
        if (!ready || pool == null || backSoundId == 0) {
            ensureLoadedAsync(a.appContext)
            return
        }
        lastTickUptimeMs = SystemClock.uptimeMillis()
        playAsync(backSoundId, BACK_VOLUME)
    }
}
