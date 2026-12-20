// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.Choreographer

/** One UI-thread frame clock for emphasis, press and focus scrolling. */
internal object MotionLoop {
    fun interface Step {
        fun advance(seconds: Float): Boolean
    }

    private val active = ArrayList<Step>()
    private val frame = ArrayList<Step>()
    private val frameCallback = Choreographer.FrameCallback { time -> tick(time) }
    private var scheduled = false
    private var last = 0L

    private fun scheduleNextFrame() {
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun cancelNextFrame() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
    }

    @JvmStatic
    fun add(step: Step) {
        if (!active.contains(step)) active.add(step)
        if (!scheduled) {
            scheduled = true
            last = 0L
            scheduleNextFrame()
        }
    }

    @JvmStatic
    fun remove(step: Step) {
        active.remove(step)
        if (active.isEmpty()) {
            cancelNextFrame()
            scheduled = false
            last = 0L
        }
    }

    private fun tick(time: Long) {
        val dt = if (last == 0L) 1f / 60f else minOf(0.05f, (time - last) / 1_000_000_000f)
        last = time
        frame.clear()
        frame.addAll(active)
        for (step in frame) {
            if (active.contains(step) && !step.advance(dt)) active.remove(step)
        }
        frame.clear()
        if (active.isEmpty()) {
            scheduled = false
            last = 0L
        } else {
            scheduleNextFrame()
        }
    }
}
