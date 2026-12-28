// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.View
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.core.KinoLanServerRuntime
import com.poixtig.kino.core.KinoSettingsRepository
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Procedural 4-state acoustic feedback engine for Android TV D-pad navigation:
 * focus move tick, confirm chime, edge-boundary thud, and back/dismiss tone.
 * All PCM WAV synthesis, disk caching, and SoundPool playback run off the main thread.
 */
internal object TvFocusSound {
    const val SAMPLE_RATE_HZ: Int = 44100
    const val MIN_TICK_INTERVAL_MS: Long = 38L
    const val MIN_BOUNDARY_INTERVAL_MS: Long = 180L

    private const val VOL_FOCUS: Float = 0.16f
    private const val VOL_CONFIRM: Float = 0.20f
    private const val VOL_BOUNDARY: Float = 0.15f
    private const val VOL_BACK: Float = 0.14f
    private const val WAV_HEADER_SIZE: Int = 44
    private const val TAIL_FADE_SAMPLES: Int = 24

    private enum class CueFile(val fileName: String, val buildBytes: () -> ByteArray) {
        TICK("tv_focus_tick_v1.wav", { buildTickWavBytes(false) }),
        CONFIRM("tv_focus_confirm_v1.wav", { buildTickWavBytes(true) }),
        BOUNDARY("tv_focus_boundary_v1.wav", { buildBoundaryWavBytes() }),
        BACK("tv_focus_back_v1.wav", { buildBackWavBytes() }),
    }

    @Volatile private var soundPool: SoundPool? = null
    @Volatile private var initializing: Boolean = false
    @Volatile private var loaded: Boolean = false
    @Volatile private var enabledMemo: Boolean? = null

    private var tickId: Int = 0
    private var confirmId: Int = 0
    private var boundaryId: Int = 0
    private var backId: Int = 0
    private var lastTickMs: Long = 0L
    private var lastBoundaryMs: Long = 0L

    private val audioWorker = KinoLanServerRuntime.openSession("kino-focus-sound", 1, 8)

    @JvmStatic
    fun invalidateEnabledCache() {
        enabledMemo = null
    }

    @JvmStatic
    fun isEnabled(ctx: Context?): Boolean {
        if (ctx == null) return false
        enabledMemo?.let { return it }
        val enabled = KinoSettingsRepository.current(ctx).tvFocusSound
        enabledMemo = enabled
        return enabled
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

    /** Generates a 16-bit mono PCM WAV tick (~7.2ms nav focus / ~11.3ms confirm). */
    @JvmStatic
    fun buildTickWavBytes(confirm: Boolean): ByteArray {
        val count = if (confirm) 500 else 320
        val decayTau = if (confirm) 0.0024 else 0.0015
        val peakAmp = if (confirm) 0.44 else 0.36
        return synthesizeMonoWav(count, 0.0008, decayTau, peakAmp) { idx, total, t ->
            if (confirm) {
                0.65 * sin(2.0 * PI * 520.0 * t) + 0.35 * sin(2.0 * PI * 780.0 * t)
            } else {
                val freq = 660.0 - 350.0 * (idx.toDouble() / total)
                sin(2.0 * PI * freq * t)
            }
        }
    }

    /** Generates a muted low woody thud (~9ms) for D-pad edge boundary feedback. */
    @JvmStatic
    fun buildBoundaryWavBytes(): ByteArray =
        synthesizeMonoWav(400, 0.0009, 0.0022, 0.42) { idx, total, t ->
            val freq = 210.0 - 75.0 * (idx.toDouble() / total)
            0.78 * sin(2.0 * PI * freq * t) + 0.22 * sin(2.0 * PI * (freq * 0.5) * t)
        }

    /** Generates a soft downward tone (~8.2ms) for Back/dismiss actions. */
    @JvmStatic
    fun buildBackWavBytes(): ByteArray =
        synthesizeMonoWav(360, 0.0008, 0.0019, 0.34) { idx, total, t ->
            val freq = 520.0 - 180.0 * (idx.toDouble() / total)
            sin(2.0 * PI * freq * t)
        }

    @JvmStatic
    fun prewarm(a: KinoAppHost?) {
        if (a != null && a.isTvMode() && isEnabled(a.appContext)) {
            loadSoundPoolAsync(a.appContext)
        }
    }

    @JvmStatic
    fun onFocusMoved(a: KinoAppHost?, oldFocus: View?, newFocus: View?) {
        if (a == null || oldFocus == null || newFocus == null || oldFocus === newFocus) return
        if (!isEnabled(a.appContext)) return
        val now = SystemClock.uptimeMillis()
        if (!shouldPlayTick(true, true, a.isInHiddenFullscreenPlayback, now, lastTickMs)) return
        lastTickMs = now
        dispatchOrWarm(a.appContext, tickId, VOL_FOCUS)
    }

    @JvmStatic
    fun onComposeFocusMoved(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext)) return
        val now = SystemClock.uptimeMillis()
        if (!shouldPlayTick(true, true, a.isInHiddenFullscreenPlayback, now, lastTickMs)) return
        lastTickMs = now
        dispatchOrWarm(a.appContext, tickId, VOL_FOCUS)
    }

    @JvmStatic
    fun onConfirmKey(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext) || a.isInHiddenFullscreenPlayback) return
        lastTickMs = SystemClock.uptimeMillis()
        dispatchOrWarm(a.appContext, confirmId, VOL_CONFIRM)
    }

    @JvmStatic
    fun onBoundaryHit(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext) || a.isInHiddenFullscreenPlayback) return
        val now = SystemClock.uptimeMillis()
        if (now - lastBoundaryMs < MIN_BOUNDARY_INTERVAL_MS) return
        lastBoundaryMs = now
        dispatchOrWarm(a.appContext, boundaryId, VOL_BOUNDARY)
    }

    @JvmStatic
    fun onBackKey(a: KinoAppHost?) {
        if (a == null || !isEnabled(a.appContext) || a.isInHiddenFullscreenPlayback) return
        lastTickMs = SystemClock.uptimeMillis()
        dispatchOrWarm(a.appContext, backId, VOL_BACK)
    }

    private fun dispatchOrWarm(ctx: Context, soundId: Int, volume: Float) {
        val activePool = soundPool
        if (!loaded || activePool == null || soundId == 0) {
            loadSoundPoolAsync(ctx)
            return
        }
        playAsync(activePool, soundId, volume)
    }

    private fun playAsync(activePool: SoundPool, soundId: Int, volume: Float) {
        try {
            audioWorker.execute {
                try {
                    activePool.play(soundId, volume, volume, 1, 0, 1.0f)
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun loadSoundPoolAsync(ctx: Context?) {
        if (loaded || initializing || ctx == null) return
        val appCtx = ctx.applicationContext ?: return
        initializing = true
        audioWorker.execute {
            try {
                val cacheDir = appCtx.cacheDir ?: return@execute
                val files = CueFile.entries.associateWith { cue ->
                    val target = File(cacheDir, cue.fileName)
                    if (!target.isFile || target.length() <= WAV_HEADER_SIZE.toLong()) {
                        FileOutputStream(target).use { out -> out.write(cue.buildBytes()) }
                    }
                    target
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val createdPool = SoundPool.Builder()
                    .setMaxStreams(3)
                    .setAudioAttributes(attrs)
                    .build()

                val tId = createdPool.load(files.getValue(CueFile.TICK).absolutePath, 1)
                val cId = createdPool.load(files.getValue(CueFile.CONFIRM).absolutePath, 1)
                val bId = createdPool.load(files.getValue(CueFile.BOUNDARY).absolutePath, 1)
                val kId = createdPool.load(files.getValue(CueFile.BACK).absolutePath, 1)

                tickId = tId
                confirmId = cId
                boundaryId = bId
                backId = kId
                soundPool = createdPool
                loaded = tId != 0 && cId != 0
            } catch (_: Throwable) {
            } finally {
                initializing = false
            }
        }
    }

    private inline fun synthesizeMonoWav(
        sampleCount: Int,
        attackSec: Double,
        decayTau: Double,
        peakAmp: Double,
        oscillator: (index: Int, total: Int, timeSec: Double) -> Double,
    ): ByteArray {
        val pcmBytes = sampleCount * 2
        val buffer = ByteArray(WAV_HEADER_SIZE + pcmBytes)
        encodeWavHeader(buffer, pcmBytes)
        for (i in 0 until sampleCount) {
            val t = i.toDouble() / SAMPLE_RATE_HZ
            var env = exp(-t / decayTau)
            if (t < attackSec) {
                env *= 0.5 * (1.0 - cos(PI * (t / attackSec)))
            }
            if (i >= sampleCount - TAIL_FADE_SAMPLES) {
                env *= (sampleCount - 1 - i).toDouble() / TAIL_FADE_SAMPLES
            }
            val value = (oscillator(i, sampleCount, t) * env * peakAmp * 32767.0)
                .roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            putLe16(buffer, WAV_HEADER_SIZE + i * 2, value)
        }
        return buffer
    }

    private fun encodeWavHeader(dst: ByteArray, pcmBytes: Int) {
        putAscii(dst, 0, "RIFF")
        putLe32(dst, 4, 36 + pcmBytes)
        putAscii(dst, 8, "WAVEfmt ")
        putLe32(dst, 16, 16)
        putLe16(dst, 20, 1)
        putLe16(dst, 22, 1)
        putLe32(dst, 24, SAMPLE_RATE_HZ)
        putLe32(dst, 28, SAMPLE_RATE_HZ * 2)
        putLe16(dst, 32, 2)
        putLe16(dst, 34, 16)
        putAscii(dst, 36, "data")
        putLe32(dst, 40, pcmBytes)
    }

    private fun putAscii(dst: ByteArray, offset: Int, text: String) {
        for (i in text.indices) {
            dst[offset + i] = text[i].code.toByte()
        }
    }

    private fun putLe32(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun putLe16(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
