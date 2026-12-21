// Copyright (C) 2016 The Android Open Source Project
// SPDX-License-Identifier: GPL-3.0-only
package androidx.media3.decoder.ffmpeg

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Assertions.checkNotNull
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer

/** FFmpeg audio decoder. */
@UnstableApi
class FfmpegAudioDecoder @Throws(FfmpegDecoderException::class) constructor(
    format: Format,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    initialInputBufferSize: Int,
    outputFloat: Boolean,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FfmpegDecoderException>(
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(numInputBuffers) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<SimpleDecoderOutputBuffer>(numOutputBuffers) as Array<SimpleDecoderOutputBuffer>),
) {
    private val codecName: String
    private val extraData: ByteArray?
    private val encoding: Int
    private var outputBufferSize: Int

    private var nativeContext: Long
    private var hasOutputFormat: Boolean = false
    @Volatile
    private var channelCount: Int = 0
    @Volatile
    private var sampleRate: Int = 0

    init {
        if (!FfmpegLibrary.isAvailable()) {
            throw FfmpegDecoderException("Failed to load decoder native libraries.")
        }
        val mime = checkNotNull(format.sampleMimeType)
        codecName = checkNotNull(FfmpegLibrary.getCodecName(mime))
        extraData = getExtraData(mime, format.initializationData)
        encoding = if (outputFloat) C.ENCODING_PCM_FLOAT else C.ENCODING_PCM_16BIT
        outputBufferSize =
            if (outputFloat) INITIAL_OUTPUT_BUFFER_SIZE_32BIT else INITIAL_OUTPUT_BUFFER_SIZE_16BIT
        nativeContext =
            ffmpegInitialize(codecName, extraData, outputFloat, format.sampleRate, format.channelCount)
        if (nativeContext == 0L) {
            throw FfmpegDecoderException("Initialization failed.")
        }
        setInitialInputBufferSize(initialInputBufferSize)
    }

    override fun getName(): String = "ffmpeg${FfmpegLibrary.getVersion()}-$codecName"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(
            DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT,
            FfmpegLibrary.getInputBufferPaddingSize(),
        )

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer { outputBuffer -> releaseOutputBuffer(outputBuffer) }

    override fun createUnexpectedDecodeException(error: Throwable): FfmpegDecoderException =
        FfmpegDecoderException("Unexpected decode error", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): FfmpegDecoderException? {
        if (reset) {
            nativeContext = ffmpegReset(nativeContext, extraData)
            if (nativeContext == 0L) {
                return FfmpegDecoderException("Error resetting (see logcat).")
            }
        }
        val inputData = Util.castNonNull(inputBuffer.data)
        val inputSize = inputData.limit()
        var outputData = outputBuffer.init(inputBuffer.timeUs, outputBufferSize)
        val result =
            ffmpegDecode(
                nativeContext,
                inputData,
                inputSize,
                outputBuffer,
                outputData,
                outputBufferSize,
            )
        if (result == AUDIO_DECODER_ERROR_OTHER) {
            return FfmpegDecoderException("Error decoding (see logcat).")
        } else if (result == AUDIO_DECODER_ERROR_INVALID_DATA || result == 0) {
            outputBuffer.shouldBeSkipped = true
            return null
        }
        if (!hasOutputFormat) {
            channelCount = ffmpegGetChannelCount(nativeContext)
            sampleRate = ffmpegGetSampleRate(nativeContext)
            if (sampleRate == 0 && codecName == "alac") {
                val ed = checkNotNull(extraData)
                val parsableExtraData = ParsableByteArray(ed)
                parsableExtraData.position = ed.size - 4
                sampleRate = parsableExtraData.readUnsignedIntToInt()
            }
            hasOutputFormat = true
        }
        outputData = checkNotNull(outputBuffer.data)
        outputData.position(0)
        outputData.limit(result)
        return null
    }

    // Called from native code
    @Suppress("unused")
    private fun growOutputBuffer(
        outputBuffer: SimpleDecoderOutputBuffer,
        requiredSize: Int,
    ): ByteBuffer {
        outputBufferSize = requiredSize
        return outputBuffer.grow(requiredSize)
    }

    override fun release() {
        super.release()
        ffmpegRelease(nativeContext)
        nativeContext = 0L
    }

    fun getChannelCount(): Int = channelCount

    fun getSampleRate(): Int = sampleRate

    fun getEncoding(): Int = encoding

    private external fun ffmpegInitialize(
        codecName: String,
        extraData: ByteArray?,
        outputFloat: Boolean,
        rawSampleRate: Int,
        rawChannelCount: Int,
    ): Long

    private external fun ffmpegDecode(
        context: Long,
        inputData: ByteBuffer,
        inputSize: Int,
        decoderOutputBuffer: SimpleDecoderOutputBuffer,
        outputData: ByteBuffer,
        outputSize: Int,
    ): Int

    private external fun ffmpegGetChannelCount(context: Long): Int

    private external fun ffmpegGetSampleRate(context: Long): Int

    private external fun ffmpegReset(context: Long, extraData: ByteArray?): Long

    private external fun ffmpegRelease(context: Long)

    companion object {
        private const val INITIAL_OUTPUT_BUFFER_SIZE_16BIT = 65535
        private const val INITIAL_OUTPUT_BUFFER_SIZE_32BIT = INITIAL_OUTPUT_BUFFER_SIZE_16BIT * 2
        private const val AUDIO_DECODER_ERROR_INVALID_DATA = -1
        private const val AUDIO_DECODER_ERROR_OTHER = -2

        private fun getExtraData(mimeType: String, initializationData: List<ByteArray>?): ByteArray? {
            if (initializationData.isNullOrEmpty()) return null
            return when (mimeType) {
                MimeTypes.AUDIO_AAC,
                MimeTypes.AUDIO_OPUS -> initializationData[0]
                MimeTypes.AUDIO_ALAC -> getAlacExtraData(initializationData)
                MimeTypes.AUDIO_VORBIS ->
                    if (initializationData.size >= 2) getVorbisExtraData(initializationData) else null
                else -> null
            }
        }

        private fun getAlacExtraData(initializationData: List<ByteArray>): ByteArray {
            val magicCookie = initializationData[0]
            val alacAtomLength = 12 + magicCookie.size
            val alacAtom = ByteBuffer.allocate(alacAtomLength)
            alacAtom.putInt(alacAtomLength)
            alacAtom.putInt(0x616c6163)
            alacAtom.putInt(0)
            alacAtom.put(magicCookie, 0, magicCookie.size)
            return alacAtom.array()
        }

        private fun getVorbisExtraData(initializationData: List<ByteArray>): ByteArray {
            val header0 = initializationData[0]
            val header1 = initializationData[1]
            val extraData = ByteArray(header0.size + header1.size + 6)
            extraData[0] = (header0.size shr 8).toByte()
            extraData[1] = (header0.size and 0xFF).toByte()
            System.arraycopy(header0, 0, extraData, 2, header0.size)
            extraData[header0.size + 2] = 0
            extraData[header0.size + 3] = 0
            extraData[header0.size + 4] = (header1.size shr 8).toByte()
            extraData[header0.size + 5] = (header1.size and 0xFF).toByte()
            System.arraycopy(header1, 0, extraData, header0.size + 6, header1.size)
            return extraData
        }
    }
}
