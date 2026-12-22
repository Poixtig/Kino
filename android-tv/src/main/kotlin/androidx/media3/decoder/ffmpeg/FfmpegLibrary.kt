// Copyright (C) 2016 The Android Open Source Project
// SPDX-License-Identifier: GPL-3.0-only
package androidx.media3.decoder.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.LibraryLoader
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi

/** Configures and queries the underlying native library. */
@UnstableApi
object FfmpegLibrary {
    private const val TAG = "FfmpegLibrary"

    private val LOADER: LibraryLoader = object : LibraryLoader("ffmpegJNI") {
        override fun loadLibrary(name: String) {
            System.loadLibrary(name)
        }
    }

    private var version: String? = null
    private var inputBufferPaddingSize: Int = C.LENGTH_UNSET

    init {
        MediaLibraryInfo.registerModule("media3.decoder.ffmpeg")
    }

    @JvmStatic
    fun setLibraries(vararg libraries: String) {
        LOADER.setLibraries(*libraries)
    }

    @JvmStatic
    fun isAvailable(): Boolean = LOADER.isAvailable()

    @JvmStatic
    fun getVersion(): String? {
        if (!isAvailable()) return null
        if (version == null) {
            version = ffmpegGetVersion()
        }
        return version
    }

    @JvmStatic
    fun getInputBufferPaddingSize(): Int {
        if (!isAvailable()) return C.LENGTH_UNSET
        if (inputBufferPaddingSize == C.LENGTH_UNSET) {
            inputBufferPaddingSize = ffmpegGetInputBufferPaddingSize()
        }
        return inputBufferPaddingSize
    }

    @JvmStatic
    fun supportsFormat(mimeType: String?): Boolean {
        if (mimeType == null || !isAvailable()) return false
        val codecName = getCodecName(mimeType) ?: return false
        if (!ffmpegHasDecoder(codecName)) {
            Log.w(TAG, "No $codecName decoder available. Check the FFmpeg build configuration.")
            return false
        }
        return true
    }

    @JvmStatic
    internal fun getCodecName(mimeType: String): String? = when (mimeType) {
        MimeTypes.AUDIO_AAC -> "aac"
        MimeTypes.AUDIO_MPEG,
        MimeTypes.AUDIO_MPEG_L1 -> "mp3"
        MimeTypes.AUDIO_MPEG_L2,
        "audio/mp2" -> "mp2"
        MimeTypes.AUDIO_AC3 -> "ac3"
        MimeTypes.AUDIO_E_AC3,
        MimeTypes.AUDIO_E_AC3_JOC -> "eac3"
        MimeTypes.AUDIO_AC4,
        "audio/ac4" -> "ac4"
        MimeTypes.AUDIO_TRUEHD -> "truehd"
        "audio/mlp" -> "mlp"
        "audio/x-ms-wma" -> "wmav2"
        MimeTypes.AUDIO_DTS,
        MimeTypes.AUDIO_DTS_HD,
        MimeTypes.AUDIO_DTS_EXPRESS,
        MimeTypes.AUDIO_DTS_X -> "dca"
        MimeTypes.AUDIO_VORBIS -> "vorbis"
        MimeTypes.AUDIO_OPUS -> "opus"
        MimeTypes.AUDIO_AMR_NB -> "amrnb"
        MimeTypes.AUDIO_AMR_WB -> "amrwb"
        MimeTypes.AUDIO_FLAC -> "flac"
        MimeTypes.AUDIO_ALAC -> "alac"
        MimeTypes.AUDIO_MLAW -> "pcm_mulaw"
        MimeTypes.AUDIO_ALAW -> "pcm_alaw"
        MimeTypes.VIDEO_H264 -> "h264"
        MimeTypes.VIDEO_H265 -> "hevc"
        else -> null
    }

    @JvmStatic
    private external fun ffmpegGetVersion(): String?

    @JvmStatic
    private external fun ffmpegGetInputBufferPaddingSize(): Int

    @JvmStatic
    private external fun ffmpegHasDecoder(codecName: String): Boolean
}
