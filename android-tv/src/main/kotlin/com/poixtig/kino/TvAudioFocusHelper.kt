// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * API-23-safe audio focus helper for TV video players.
 * Uses [AudioFocusRequest] with [AudioAttributes.USAGE_MEDIA] / [AudioAttributes.CONTENT_TYPE_MOVIE]
 * on API 26+ and falls back to the legacy 3-argument API on API 23-25, guarding against
 * OEM AudioService binder/runtime exceptions.
 */
internal class TvAudioFocusHelper(
    private val audioManager: AudioManager?,
    private val listener: AudioManager.OnAudioFocusChangeListener,
) {
    private var focusHeld: Boolean = false
    // Stored as Any? so API 23-25 class verification never resolves AudioFocusRequest in field descriptors.
    private var focusRequestToken: Any? = null

    fun request(): Boolean {
        val mgr = audioManager ?: return false
        if (focusHeld) return true
        val granted = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                focusRequestToken = req
                mgr.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            } else {
                @Suppress("DEPRECATION")
                mgr.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN,
                ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            }
        } catch (_: RuntimeException) {
            focusRequestToken = null
            false
        }
        focusHeld = granted
        if (!granted) {
            focusRequestToken = null
        }
        return granted
    }

    fun abandon() {
        val mgr = audioManager
        if (!focusHeld || mgr == null) {
            focusHeld = false
            focusRequestToken = null
            return
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = focusRequestToken as? AudioFocusRequest
                if (req != null) {
                    mgr.abandonAudioFocusRequest(req)
                } else {
                    @Suppress("DEPRECATION")
                    mgr.abandonAudioFocus(listener)
                }
            } else {
                @Suppress("DEPRECATION")
                mgr.abandonAudioFocus(listener)
            }
        } catch (_: RuntimeException) {
        } finally {
            focusHeld = false
            focusRequestToken = null
        }
    }
}
