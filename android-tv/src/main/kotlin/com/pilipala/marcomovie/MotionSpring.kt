// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.abs
import kotlin.math.exp

/** Exact critically damped spring: a new target preserves both position and velocity. */
internal class MotionSpring(
    initial: Float,
    private val frequency: Float,
    private val tolerance: Float,
) {
    @JvmField var value: Float = initial
    @JvmField var velocity: Float = 0f
    @JvmField var target: Float = initial

    fun target(next: Float) {
        target = next
    }

    fun snap(next: Float) {
        value = next
        target = next
        velocity = 0f
    }

    fun step(seconds: Float): Boolean {
        if (seconds <= 0f) return moving()
        val offset = (value - target).toDouble()
        val coupling = velocity + frequency * offset
        val decay = exp((-frequency * seconds).toDouble())
        value = (target + (offset + coupling * seconds) * decay).toFloat()
        velocity = ((velocity - frequency * coupling * seconds) * decay).toFloat()
        if (!moving()) {
            snap(target)
            return false
        }
        return true
    }

    private fun moving(): Boolean =
        abs(value - target) > tolerance || abs(velocity) > tolerance * frequency
}
