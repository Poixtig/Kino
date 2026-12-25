// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Immutable Unidirectional Data Flow (UDF) snapshot of the active playback session.
 * Decouples player engine callbacks from Compose HUD, timeline, and overlay rendering.
 */
data class PlaybackUiState(
    val active: Boolean = false,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val isLive: Boolean = false,
    val title: String = "",
    val episodeLabel: String = "",
    val sourceLabel: String = "",
    val engineLabel: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val bufferedMs: Long = 0L,
    val speed: Float = 1.0f,
    val aspectMode: Int = 0,
    val bitrateMbps: Float = 0f,
    val resolutionLabel: String = "",
    val fpsLabel: String = "",
    val bufferLabel: String = "",
    val errorMessage: String = "",
)

/**
 * Process-wide reactive [StateFlow] store for the active playback session.
 * Bridges legacy player engine callbacks into structured Compose UDF observers.
 */
object KinoPlaybackStateStore {
    private val _state = MutableStateFlow(PlaybackUiState())

    @JvmStatic
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    @JvmStatic
    fun current(): PlaybackUiState = _state.value

    fun update(transform: (PlaybackUiState) -> PlaybackUiState) {
        _state.update(transform)
    }

    @JvmStatic
    fun onSessionStart(
        title: String,
        episodeLabel: String = "",
        sourceLabel: String = "",
        engineLabel: String = "",
        isLive: Boolean = false,
    ) {
        _state.value = PlaybackUiState(
            active = true,
            isBuffering = true,
            isLive = isLive,
            title = title,
            episodeLabel = episodeLabel,
            sourceLabel = sourceLabel,
            engineLabel = engineLabel,
        )
    }

    @JvmStatic
    fun onProgress(positionMs: Long, durationMs: Long, bufferedMs: Long) {
        _state.update { cur ->
            cur.copy(
                active = true,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                bufferedMs = bufferedMs.coerceAtLeast(0L),
            )
        }
    }

    @JvmStatic
    fun onPlaybackStatus(isPlaying: Boolean, isBuffering: Boolean) {
        _state.update { cur ->
            cur.copy(
                active = true,
                isPlaying = isPlaying,
                isBuffering = isBuffering,
                errorMessage = if (isPlaying) "" else cur.errorMessage,
            )
        }
    }

    @JvmStatic
    fun onTelemetry(
        bitrateMbps: Float,
        resolutionLabel: String,
        fpsLabel: String,
        bufferLabel: String,
    ) {
        _state.update { cur ->
            cur.copy(
                bitrateMbps = bitrateMbps.coerceAtLeast(0f),
                resolutionLabel = resolutionLabel,
                fpsLabel = fpsLabel,
                bufferLabel = bufferLabel,
            )
        }
    }

    @JvmStatic
    fun onSpeedAndAspect(speed: Float, aspectMode: Int) {
        _state.update { cur ->
            cur.copy(
                speed = speed.coerceIn(0.25f, 4.0f),
                aspectMode = aspectMode,
            )
        }
    }

    @JvmStatic
    fun onError(message: String) {
        _state.update { cur ->
            cur.copy(
                isPlaying = false,
                isBuffering = false,
                errorMessage = message,
            )
        }
    }

    @JvmStatic
    fun reset() {
        _state.value = PlaybackUiState()
    }
}
