// Copyright (C) 2016 The Android Open Source Project
// SPDX-License-Identifier: GPL-3.0-only
package androidx.media3.decoder.ffmpeg

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException

/** Thrown when an FFmpeg decoder error occurs. */
@UnstableApi
class FfmpegDecoderException : DecoderException {
    internal constructor(message: String) : super(message)

    internal constructor(message: String, cause: Throwable?) : super(message, cause)
}
