// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Testable pause/preview/resume transaction. The host supplies immutable player/session guards. */
internal class TvMarkerTransaction(
    private val player: Player,
    private val valid: Valid,
) {
    interface Player {
        fun position(): Long
        fun duration(): Long
        fun playing(): Boolean
        fun pause()
        fun seek(position: Long)
        fun start()
    }

    fun interface Valid {
        fun get(): Boolean
    }

    fun interface Save {
        @Throws(Exception::class)
        fun write(intro: Boolean, position: Long, duration: Long)
    }

    @JvmField val entry: Long
    @JvmField val duration: Long
    @JvmField val wasPlaying: Boolean
    @JvmField var closed: Boolean = false

    init {
        if (!valid.get()) throw IllegalStateException("stale playback")
        entry = maxOf(0L, player.position())
        duration = maxOf(0L, player.duration())
        wasPlaying = player.playing()
        player.pause()
    }

    fun preview(position: Long) {
        if (closed || !valid.get()) {
            abort()
            return
        }
        player.pause()
        player.seek(position)
    }

    @Throws(Exception::class)
    fun confirm(intro: Boolean, position: Long, save: Save) {
        if (closed || !valid.get()) throw IllegalStateException("播放已更改，请重新打开标记")
        player.pause()
        save.write(intro, position, duration)
        finish()
    }

    fun cancel() {
        if (!closed) finish()
    }

    private fun finish() {
        val resume = wasPlaying && valid.get()
        closed = true
        if (resume) player.start()
    }

    /** Lifecycle, focus loss and identity change never resume. */
    fun abort() {
        closed = true
    }
}
