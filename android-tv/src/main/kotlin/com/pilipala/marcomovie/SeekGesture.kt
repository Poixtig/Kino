// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Remote-key timeline preview and touch-drag gesture math for seek, brightness, and volume
 * controls.
 */
internal class SeekGesture {
    @JvmField
    var active: Boolean = false

    @JvmField
    var direction: Int = 0

    @JvmField
    var target: Int = 0

    @JvmField
    var duration: Int = 0

    @JvmField
    var initialTarget: Int = 0

    @JvmField
    var started: Long = 0L

    @JvmField
    var updated: Long = 0L

    fun begin(direction: Int, position: Int, duration: Int, now: Long) {
        this.direction = if (direction < 0) -1 else 1
        this.duration = max(0, duration)
        val clamped = bound(position.toLong() + this.direction * TAP_MS)
        initialTarget = clamped
        target = clamped
        started = now
        updated = now
        active = duration > 0
    }

    fun advance(now: Long) {
        if (!active || now <= updated) return
        target = positionAt(now)
        updated = now
    }

    private fun positionAt(now: Long): Int {
        val elapsed = max(0L, now - started - HOLD_DELAY_MS)
        val ramp = min(elapsed, RAMP_MS.toLong()).toDouble()
        // Integrate a linear speed ramp from the initial preview position. Absolute
        // elapsed time avoids dependence on remote repeat rate or callback jitter.
        val distance =
            BASE_SPEED * ramp +
                ACCELERATION * ramp * ramp / 2000.0 +
                MAX_SPEED * max(0L, elapsed - RAMP_MS).toDouble()
        val delta = min(duration.toLong(), distance.roundToLong())
        return bound(initialTarget.toLong() + direction * delta)
    }

    /** Sample where the remote cursor will be when a read of the measured duration completes. */
    fun frameReadPosition(now: Long, readMs: Long): Int {
        if (!accelerated(now)) return target
        return positionAt(now + max(0L, min(3000L, readMs)))
    }

    /** Only a moving remote cursor may briefly use a nearby, individually timestamped sample. */
    fun nearFrame(sampleMs: Int, now: Long): Boolean =
        accelerated(now) && abs(target.toLong() - sampleMs) <= TAP_MS

    fun accelerated(now: Long): Boolean = active && now - started > HOLD_DELAY_MS

    fun speed(now: Long): Int {
        if (!active || now - started <= HOLD_DELAY_MS) return 0
        val ramp = min(RAMP_MS.toLong(), max(0L, now - started - HOLD_DELAY_MS))
        return BASE_SPEED + (ACCELERATION * ramp / 1000L).toInt()
    }

    fun bound(value: Long): Int = max(0L, min(duration.toLong(), value)).toInt()

    fun cancel() {
        active = false
    }

    companion object {
        const val TAP_MS = 15000
        const val HOLD_DELAY_MS = 380
        const val BASE_SPEED = 45
        const val ACCELERATION = 55
        const val MAX_SPEED = 360
        const val RAMP_MS = (MAX_SPEED - BASE_SPEED) * 1000 / ACCELERATION
        const val MODE_NONE = 0
        const val MODE_SEEK = 1
        const val MODE_BRIGHTNESS = 2
        const val MODE_VOLUME = 3

        @JvmStatic
        fun classifyDrag(dx: Float, dy: Float, startX: Float, width: Float, touchSlop: Float): Int {
            if (abs(dx) < touchSlop && abs(dy) < touchSlop) return MODE_NONE
            if (abs(dx) >= abs(dy) * 1.15f) return MODE_SEEK
            if (abs(dy) > abs(dx)) {
                return if (startX < width * 0.5f) MODE_BRIGHTNESS else MODE_VOLUME
            }
            return MODE_NONE
        }

        @JvmStatic
        fun dragSeekTarget(startPositionMs: Int, durationMs: Int, dx: Float, width: Float): Int {
            if (durationMs <= 0 || width <= 0f) return 0
            val span = max(60000, min(300000, durationMs / 5))
            val delta = ((dx / width) * span).roundToLong()
            return max(0L, min(durationMs.toLong(), startPositionMs.toLong() + delta)).toInt()
        }

        /**
         * Computes a linear seek speed multiplier from horizontal swipe speed (pixels per second
         * normalized by screen width). Slow drags scrub finely (~0.75x) while faster swipes scale
         * linearly up to 4.5x.
         */
        @JvmStatic
        fun linearSeekSpeedMultiplier(velocityPxPerSec: Float, width: Float): Float {
            if (width <= 0f) return 1f
            val screensPerSec = abs(velocityPxPerSec) / width
            return max(0.75f, min(4.5f, 0.75f + 1.5f * screensPerSec))
        }

        @JvmStatic
        fun stepLinearSeekTarget(
            currentTargetMs: Int,
            durationMs: Int,
            stepDx: Float,
            velocityPxPerSec: Float,
            width: Float,
        ): Int {
            if (durationMs <= 0 || width <= 0f) return 0
            val baseSpan = max(60000, min(300000, durationMs / 5))
            val speedMul = linearSeekSpeedMultiplier(velocityPxPerSec, width)
            val delta = ((stepDx / width) * baseSpan * speedMul).roundToLong()
            return max(0L, min(durationMs.toLong(), currentTargetMs.toLong() + delta)).toInt()
        }

        @JvmStatic
        fun dragVerticalLevel(startLevel: Float, dy: Float, height: Float): Float {
            val clampedStart = max(0f, min(1f, startLevel))
            if (height <= 0f) return clampedStart
            return max(0f, min(1f, clampedStart - dy / (height * 0.65f)))
        }
    }
}
