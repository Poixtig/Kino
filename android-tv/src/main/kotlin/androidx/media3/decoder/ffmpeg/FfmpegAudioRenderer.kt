// Copyright (C) 2016 The Android Open Source Project
// SPDX-License-Identifier: GPL-3.0-only
package androidx.media3.decoder.ffmpeg

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Assertions
import androidx.media3.common.util.TraceUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.audio.DefaultAudioSink

/** Decodes and renders audio using FFmpeg. */
@UnstableApi
class FfmpegAudioRenderer : DecoderAudioRenderer<FfmpegAudioDecoder> {
    constructor() : this(null, null)

    constructor(
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        vararg audioProcessors: AudioProcessor,
    ) : this(
        eventHandler,
        eventListener,
        DefaultAudioSink.Builder().setAudioProcessors(audioProcessors).build(),
    )

    constructor(
        eventHandler: Handler?,
        eventListener: AudioRendererEventListener?,
        audioSink: AudioSink,
    ) : super(eventHandler, eventListener, audioSink)

    override fun getName(): String = TAG

    @C.FormatSupport
    override fun supportsFormatInternal(format: Format): Int {
        val mimeType = Assertions.checkNotNull(format.sampleMimeType)
        return when {
            !FfmpegLibrary.isAvailable() || !MimeTypes.isAudio(mimeType) -> C.FORMAT_UNSUPPORTED_TYPE
            !FfmpegLibrary.supportsFormat(mimeType) ||
                (!sinkSupportsFormat(format, C.ENCODING_PCM_16BIT) &&
                    !sinkSupportsFormat(format, C.ENCODING_PCM_FLOAT)) -> C.FORMAT_UNSUPPORTED_SUBTYPE
            format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
            else -> C.FORMAT_HANDLED
        }
    }

    @AdaptiveSupport
    override fun supportsMixedMimeTypeAdaptation(): Int = ADAPTIVE_NOT_SEAMLESS

    @Throws(FfmpegDecoderException::class)
    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): FfmpegAudioDecoder {
        TraceUtil.beginSection("createFfmpegAudioDecoder")
        val initialInputBufferSize =
            if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else DEFAULT_INPUT_BUFFER_SIZE
        val decoder =
            FfmpegAudioDecoder(
                format,
                NUM_BUFFERS,
                NUM_BUFFERS,
                initialInputBufferSize,
                shouldOutputFloat(format),
            )
        TraceUtil.endSection()
        return decoder
    }

    override fun getOutputFormat(decoder: FfmpegAudioDecoder): Format {
        Assertions.checkNotNull(decoder)
        return Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_RAW)
            .setChannelCount(decoder.getChannelCount())
            .setSampleRate(decoder.getSampleRate())
            .setPcmEncoding(decoder.getEncoding())
            .build()
    }

    private fun sinkSupportsFormat(inputFormat: Format, @C.PcmEncoding pcmEncoding: Int): Boolean =
        sinkSupportsFormat(Util.getPcmFormat(pcmEncoding, inputFormat.channelCount, inputFormat.sampleRate))

    private fun shouldOutputFloat(inputFormat: Format): Boolean {
        if (!sinkSupportsFormat(inputFormat, C.ENCODING_PCM_16BIT)) {
            return true
        }
        val formatSupport =
            getSinkFormatSupport(
                Util.getPcmFormat(C.ENCODING_PCM_FLOAT, inputFormat.channelCount, inputFormat.sampleRate),
            )
        return when (formatSupport) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY -> MimeTypes.AUDIO_AC3 != inputFormat.sampleMimeType
            else -> false
        }
    }

    companion object {
        private const val TAG = "FfmpegAudioRenderer"
        private const val NUM_BUFFERS = 16
        private const val DEFAULT_INPUT_BUFFER_SIZE = 960 * 6
    }
}
