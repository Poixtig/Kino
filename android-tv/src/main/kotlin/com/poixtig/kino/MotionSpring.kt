// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import kotlin.math.abs
import kotlin.math.exp

/**
 * Analytical critically damped harmonic spring (zeta = 1) preserving velocity across retargeting.
 */
internal class MotionSpring(
    initial: Float,
    private val omega: Float,
    private val epsilon: Float,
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
        if (seconds <= 0f) return isActive()
        val dt = seconds.toDouble()
        val w = omega.toDouble()
        val dx = (value - target).toDouble()
        val v0 = velocity.toDouble()
        val c2 = v0 + w * dx
        val envelope = exp(-w * dt)
        val nextDx = (dx + c2 * dt) * envelope
        val nextV = (v0 - w * c2 * dt) * envelope
        value = (target + nextDx).toFloat()
        velocity = nextV.toFloat()
        if (!isActive()) {
            snap(target)
            return false
        }
        return true
    }

    private fun isActive(): Boolean =
        abs(value - target) > epsilon || abs(velocity) > epsilon * omega
}
