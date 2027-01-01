// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCrypto
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.Util
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.text.TextRenderer
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

/** Keep audio extensions available even when hardware-only video is requested. */
internal class DecoderRenderersFactory @JvmOverloads constructor(
    context: Context,
    private val mode: Int,
    private val audioEffectProcessor: TvAudioEffectProcessor? = null
) : DefaultRenderersFactory(context) {

    private val appContext: Context = context.applicationContext
    private val displaySupportsDolbyVision: Boolean

    @JvmField
    @Volatile
    var dvProfile5GlFallbackActive: Boolean = false

    @JvmField
    @Volatile
    var forceHevcFallbackForDv: Boolean = false

    @JvmField
    @Volatile
    var dvProfile8RelaxedMode: Boolean = false

    init {
        DecoderSupport.configure()
        displaySupportsDolbyVision = hasDisplayDolbyVisionSupport(appContext)
        setEnableDecoderFallback(true)
        if (Build.VERSION.SDK_INT >= 31) {
            forceEnableMediaCodecAsynchronousQueueing()
        }
        setExtensionRendererMode(
            if (mode == 2 ||
                mode == 3 ||
                com.poixtig.kino.core.KinoSettingsRepository.current(context).softwareAudio
            ) {
                EXTENSION_RENDERER_MODE_PREFER
            } else {
                EXTENSION_RENDERER_MODE_ON
            }
        )
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink? {
        val diag = diagnosticAudioProcessor
        if (audioEffectProcessor == null && diag == null) {
            return super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
        }
        val processors = when {
            audioEffectProcessor != null && diag != null -> arrayOf<AudioProcessor>(audioEffectProcessor, diag)
            audioEffectProcessor != null -> arrayOf<AudioProcessor>(audioEffectProcessor)
            diag != null -> arrayOf<AudioProcessor>(diag)
            else -> emptyArray()
        }
        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessors(processors)
            .build()
    }

    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>
    ) {
        super.buildAudioRenderers(
            context,
            extensionRendererMode,
            mediaCodecSelector,
            enableDecoderFallback,
            audioSink,
            eventHandler,
            eventListener,
            out
        )
        val ffmpegExtensionEnabled = extensionRendererMode != EXTENSION_RENDERER_MODE_OFF
        val drmAwareAudioRenderer = object : MediaCodecAudioRenderer(
            context,
            codecAdapterFactory,
            mediaCodecSelector,
            enableDecoderFallback,
            eventHandler,
            eventListener,
            audioSink
        ) {
            private fun wrapForFormat(delegate: MediaCodecSelector, format: Format?): MediaCodecSelector =
                MediaCodecSelector { mime, secure, tunneling ->
                    val raw = delegate.getDecoderInfos(mime, secure, tunneling)
                    if (!ffmpegExtensionEnabled ||
                        secure ||
                        tunneling ||
                        format == null ||
                        format.drmInitData != null ||
                        format.cryptoType != C.CRYPTO_TYPE_NONE ||
                        raw.isEmpty()
                    ) {
                        return@MediaCodecSelector raw
                    }
                    val hasVendorFallback =
                        raw.any { isSilentOrUnreliableVendorAudioCodec(it.name, mime) }
                    if (!hasVendorFallback) return@MediaCodecSelector raw
                    val sinkSupportsPcm =
                        audioSink.supportsFormat(
                            Util.getPcmFormat(C.ENCODING_PCM_16BIT, format.channelCount, format.sampleRate)
                        ) || audioSink.supportsFormat(
                            Util.getPcmFormat(C.ENCODING_PCM_FLOAT, format.channelCount, format.sampleRate)
                        )
                    val ffmpegAvail = sinkSupportsPcm && FfmpegLibrary.isAvailable()
                    val checkMime =
                        format.sampleMimeType?.takeIf { it.isNotEmpty() } ?: mime
                    val ffmpegSupports =
                        ffmpegAvail &&
                            FfmpegLibrary.supportsFormat(checkMime) &&
                            (checkMime == mime || FfmpegLibrary.supportsFormat(mime))
                    filterAudioDecodersForFormat(
                        format,
                        mime,
                        raw,
                        secure,
                        tunneling,
                        ffmpegAvail,
                        ffmpegSupports,
                        sinkSupportsPcm
                    )
                }

            @Throws(MediaCodecUtil.DecoderQueryException::class)
            override fun supportsFormat(selector: MediaCodecSelector, format: Format): Int =
                super.supportsFormat(wrapForFormat(selector, format), format)

            @Throws(MediaCodecUtil.DecoderQueryException::class)
            override fun getDecoderInfos(
                selector: MediaCodecSelector,
                format: Format,
                requiresSecureDecoder: Boolean
            ): MutableList<MediaCodecInfo> =
                super.getDecoderInfos(wrapForFormat(selector, format), format, requiresSecureDecoder)
        }
        for (i in out.indices) {
            if (out[i] is MediaCodecAudioRenderer) {
                out[i] = drmAwareAudioRenderer
                break
            }
        }
    }

    private fun hasNativeDolbyVisionDecoder(format: Format?): Boolean {
        try {
            val dvFormat = format?.let { ensureDolbyVisionMime(it) }
            val dvProfile = if (dvFormat != null) extractDolbyVisionProfile(dvFormat) else -1
            val requireProfile5 = dvProfile == 5
            val requireProfile8 = dvProfile == 8
            for (info in MediaCodecUtil.getDecoderInfos(MimeTypes.VIDEO_DOLBY_VISION, false, false)) {
                if (!info.hardwareAccelerated || isSoftwareCodec(info)) continue
                if (!requireProfile5 && !requireProfile8) return true
                try {
                    if (dvFormat != null && info.isFormatSupported(appContext, dvFormat)) return true
                } catch (_: Throwable) {
                }
                val levels = info.profileLevels
                if (levels == null || levels.isEmpty()) return true
                val expectedProfile = if (requireProfile5) 0x20 else 0x100
                for (pl in levels) {
                    if (pl != null && pl.profile == expectedProfile) return true
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun fallbackVideoFormat(format: Format?): Format? {
        if (format == null) return null
        if (isDolbyVisionProfile5(format)) return ensureDolbyVisionMime(format)
        if (MimeTypes.VIDEO_DOLBY_VISION != format.sampleMimeType) return format
        if (hasNativeDolbyVisionDecoder(format)) return format
        return toBaseLayerFormat(format)
    }

    private fun videoAdapterFactory(): MediaCodecAdapter.Factory {
        val delegate = codecAdapterFactory
        return object : MediaCodecAdapter.Factory {
            private var retriedAllocation = false

            @Throws(IOException::class)
            override fun createAdapter(config: MediaCodecAdapter.Configuration): MediaCodecAdapter {
                return try {
                    delegate.createAdapter(config)
                } catch (error: MediaCodec.CodecException) {
                    val surface = config.surface
                    if (retriedAllocation ||
                        surface == null ||
                        !surface.isValid ||
                        !retryUhdAllocation(
                            error.errorCode,
                            config.codecInfo.hardwareAccelerated,
                            config.codecInfo.mimeType,
                            config.format.width,
                            config.format.height
                        )
                    ) {
                        throw error
                    }
                    retriedAllocation = true
                    try {
                        Thread.sleep(650)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw error
                    }
                    if (!surface.isValid) throw error
                    delegate.createAdapter(config)
                }
            }
        }
    }

    override fun buildVideoRenderers(
        context: Context,
        extensionMode: Int,
        selector: MediaCodecSelector,
        fallback: Boolean,
        handler: Handler,
        listener: VideoRendererEventListener,
        joiningMs: Long,
        out: ArrayList<Renderer>
    ) {
        val effectiveMode =
            when (mode) {
                1 -> EXTENSION_RENDERER_MODE_OFF
                2 -> EXTENSION_RENDERER_MODE_PREFER
                else -> EXTENSION_RENDERER_MODE_ON
            }
        super.buildVideoRenderers(
            context,
            effectiveMode,
            selector,
            fallback,
            handler,
            listener,
            joiningMs,
            out
        )
        val doviFallbackRenderer = object : MediaCodecVideoRenderer(
            context,
            videoAdapterFactory(),
            selector,
            joiningMs,
            fallback,
            handler,
            listener,
            MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY
        ) {
            @Throws(MediaCodecUtil.DecoderQueryException::class)
            override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int {
                if (isDolbyVisionProfile5(format)) {
                    val dvFormat = ensureDolbyVisionMime(format) ?: format
                    if (mode == 2) return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
                    if (!displaySupportsDolbyVision || !hasNativeDolbyVisionDecoder(dvFormat)) {
                        val hevcCap = super.supportsFormat(
                            mediaCodecSelector,
                            toBaseLayerFormat(format) ?: format
                        )
                        if ((hevcCap and 7) >= C.FORMAT_HANDLED) {
                            dvProfile5GlFallbackActive = true
                            return hevcCap
                        }
                        return RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
                    }
                    dvProfile5GlFallbackActive = false
                    return super.supportsFormat(mediaCodecSelector, dvFormat)
                }
                if (MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) {
                    val baseFormat = toBaseLayerFormat(format) ?: format
                    if (mode == 2 || forceHevcFallbackForDv || !displaySupportsDolbyVision || !hasNativeDolbyVisionDecoder(format)) {
                        return super.supportsFormat(mediaCodecSelector, baseFormat)
                    }
                    val dvSupport = super.supportsFormat(mediaCodecSelector, format)
                    if ((dvSupport and 7) >= C.FORMAT_HANDLED) return dvSupport
                    val baseSupport = super.supportsFormat(mediaCodecSelector, baseFormat)
                    return if ((baseSupport and 7) > (dvSupport and 7)) baseSupport else dvSupport
                }
                return super.supportsFormat(mediaCodecSelector, format)
            }

            @Throws(MediaCodecUtil.DecoderQueryException::class)
            override fun getDecoderInfos(
                mediaCodecSelector: MediaCodecSelector,
                format: Format,
                requiresSecureDecoder: Boolean
            ): MutableList<MediaCodecInfo> {
                if (isDolbyVisionProfile5(format)) {
                    val dvFormat = ensureDolbyVisionMime(format) ?: format
                    if (mode == 2) return Collections.emptyList()
                    if (!displaySupportsDolbyVision || !hasNativeDolbyVisionDecoder(dvFormat)) {
                        dvProfile5GlFallbackActive = true
                        val hevcHw = ArrayList<MediaCodecInfo>()
                        for (info in super.getDecoderInfos(
                            mediaCodecSelector,
                            toBaseLayerFormat(format) ?: format,
                            requiresSecureDecoder
                        )) {
                            if (!isSoftwareCodec(info)) hevcHw.add(info)
                        }
                        return hevcHw
                    }
                    dvProfile5GlFallbackActive = false
                    val dvOnly = ArrayList<MediaCodecInfo>()
                    for (info in super.getDecoderInfos(
                        mediaCodecSelector,
                        dvFormat,
                        requiresSecureDecoder
                    )) {
                        if (MimeTypes.VIDEO_DOLBY_VISION == info.mimeType && !isSoftwareCodec(info)) {
                            dvOnly.add(info)
                        }
                    }
                    return dvOnly
                }
                if (MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) {
                    val combined = ArrayList<MediaCodecInfo>()
                    if (mode != 2 && !forceHevcFallbackForDv && displaySupportsDolbyVision && hasNativeDolbyVisionDecoder(format)) {
                        try {
                            for (info in super.getDecoderInfos(
                                mediaCodecSelector,
                                format,
                                requiresSecureDecoder
                            )) {
                                if (MimeTypes.VIDEO_DOLBY_VISION == info.mimeType) {
                                    combined.add(info)
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    try {
                        appendUnique(
                            combined,
                            super.getDecoderInfos(
                                mediaCodecSelector,
                                toBaseLayerFormat(format) ?: format,
                                requiresSecureDecoder
                            )
                        )
                    } catch (_: Throwable) {
                    }
                    if (combined.isNotEmpty()) {
                        return if (mode == 2) combined else prioritizeHardwareDecoders(combined).toMutableList()
                    }
                }
                val resolvedFormat = fallbackVideoFormat(format) ?: format
                val decoders = ArrayList(
                    super.getDecoderInfos(mediaCodecSelector, resolvedFormat, requiresSecureDecoder)
                )
                if (mode != 2 &&
                    resolvedFormat.codecs != null &&
                    (MimeTypes.VIDEO_H265 == resolvedFormat.sampleMimeType ||
                        MimeTypes.VIDEO_H264 == resolvedFormat.sampleMimeType)
                ) {
                    try {
                        val relaxed = resolvedFormat.buildUpon().setCodecs(null).build()
                        appendUnique(
                            decoders,
                            super.getDecoderInfos(mediaCodecSelector, relaxed, requiresSecureDecoder)
                        )
                    } catch (_: Throwable) {
                    }
                }
                return if (mode == 2) decoders else prioritizeHardwareDecoders(decoders).toMutableList()
            }

            override fun canReuseCodec(
                codecInfo: MediaCodecInfo,
                oldFormat: Format,
                newFormat: Format,
                codecOperatingRateChanged: Boolean
            ): DecoderReuseEvaluation {
                val eval = super.canReuseCodec(codecInfo, oldFormat, newFormat, codecOperatingRateChanged)
                val oldColor = oldFormat.colorInfo
                val newColor = newFormat.colorInfo
                if (eval.result == DecoderReuseEvaluation.REUSE_RESULT_NO &&
                    (eval.discardReasons and DecoderReuseEvaluation.DISCARD_REASON_VIDEO_COLOR_INFO_CHANGED.inv()) == 0 &&
                    oldColor != null &&
                    newColor != null &&
                    ColorInfo.isTransferHdr(newColor) &&
                    oldColor.colorSpace == newColor.colorSpace &&
                    oldColor.colorTransfer == newColor.colorTransfer
                ) {
                    return DecoderReuseEvaluation(
                        eval.decoderName,
                        oldFormat,
                        newFormat,
                        DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION,
                        0
                    )
                }
                return eval
            }

            @Suppress("DEPRECATION")
            override fun getMediaCodecConfiguration(
                codecInfo: MediaCodecInfo,
                format: Format,
                crypto: MediaCrypto?,
                codecOperatingRate: Float
            ): MediaCodecAdapter.Configuration {
                val resolved =
                    if (MimeTypes.VIDEO_DOLBY_VISION != codecInfo.mimeType) {
                        toBaseLayerFormat(format) ?: format
                    } else {
                        format
                    }
                val config = super.getMediaCodecConfiguration(codecInfo, resolved, crypto, codecOperatingRate)
                val mf = config.mediaFormat
                if (MimeTypes.VIDEO_DOLBY_VISION == codecInfo.mimeType && !isSoftwareCodec(codecInfo)) {
                    val dvProfile = extractDolbyVisionProfile(resolved)
                    if (dvProfile == 8) {
                        val compatId = extractDolbyVisionCompatibilityId(resolved)
                        val normalized = normalizeBaseLayerColorInfo(resolved.colorInfo, dvProfile, compatId)
                        if (Build.VERSION.SDK_INT >= 24) {
                            if (!mf.containsKey(MediaFormat.KEY_COLOR_STANDARD) && normalized.colorSpace != Format.NO_VALUE) {
                                mf.setInteger(MediaFormat.KEY_COLOR_STANDARD, normalized.colorSpace)
                            }
                            if (!mf.containsKey(MediaFormat.KEY_COLOR_TRANSFER) && normalized.colorTransfer != Format.NO_VALUE) {
                                mf.setInteger(MediaFormat.KEY_COLOR_TRANSFER, normalized.colorTransfer)
                            }
                            if (!mf.containsKey(MediaFormat.KEY_COLOR_RANGE) && normalized.colorRange != Format.NO_VALUE) {
                                mf.setInteger(MediaFormat.KEY_COLOR_RANGE, normalized.colorRange)
                            }
                        }
                        // Align UHD wide-aspect crop bounds (e.g. 3840x1740 / 3832x1600) to avoid vendor DV alloc/reconfig failures
                        if (resolved.width >= 3000 || resolved.height >= 1600) {
                            val curMaxW = try { if (mf.containsKey(MediaFormat.KEY_MAX_WIDTH)) mf.getInteger(MediaFormat.KEY_MAX_WIDTH) else 0 } catch (_: Throwable) { 0 }
                            val curMaxH = try { if (mf.containsKey(MediaFormat.KEY_MAX_HEIGHT)) mf.getInteger(MediaFormat.KEY_MAX_HEIGHT) else 0 } catch (_: Throwable) { 0 }
                            if (curMaxW < 3840) mf.setInteger(MediaFormat.KEY_MAX_WIDTH, 3840)
                            if (curMaxH < 2160) mf.setInteger(MediaFormat.KEY_MAX_HEIGHT, 2160)
                        }
                        // Stage 1 compatibility pass: drop conflicting static HDR/profile overrides on retry
                        if (dvProfile8RelaxedMode) {
                            try { mf.removeKey(MediaFormat.KEY_HDR_STATIC_INFO) } catch (_: Throwable) {}
                            try { mf.removeKey(MediaFormat.KEY_PROFILE) } catch (_: Throwable) {}
                            try { mf.removeKey(MediaFormat.KEY_LEVEL) } catch (_: Throwable) {}
                            try { mf.removeKey(MediaFormat.KEY_MAX_INPUT_SIZE) } catch (_: Throwable) {}
                            if (Build.VERSION.SDK_INT >= 31) {
                                try { mf.removeKey("color-transfer-request") } catch (_: Throwable) {}
                            }
                        }
                    }
                }
                if (Build.VERSION.SDK_INT >= 24) {
                    val isHdr = ColorInfo.isTransferHdr(resolved.colorInfo)
                    if (!isHdr && MimeTypes.VIDEO_H265 == resolved.sampleMimeType) {
                        if (!mf.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                            val hd = resolved.width >= 1280 || resolved.height >= 720
                            mf.setInteger(
                                MediaFormat.KEY_COLOR_STANDARD,
                                if (hd) MediaFormat.COLOR_STANDARD_BT709 else MediaFormat.COLOR_STANDARD_BT601_PAL
                            )
                        }
                        if (!mf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                            mf.setInteger(
                                MediaFormat.KEY_COLOR_TRANSFER,
                                MediaFormat.COLOR_TRANSFER_SDR_VIDEO
                            )
                        }
                        if (!mf.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
                            mf.setInteger(
                                MediaFormat.KEY_COLOR_RANGE,
                                MediaFormat.COLOR_RANGE_LIMITED
                            )
                        }
                    }
                    if (isSoftwareCodec(codecInfo)) {
                        mf.setInteger(
                            MediaFormat.KEY_COLOR_FORMAT,
                            CodecCapabilities.COLOR_FormatYUV420Flexible
                        )
                        if (isHdr && Build.VERSION.SDK_INT >= 31) {
                            mf.setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                        }
                    } else if (isHdr &&
                        Build.VERSION.SDK_INT >= 31 &&
                        !VideoOutput.displaySupportsHdr(appContext)
                    ) {
                        mf.setInteger("color-transfer-request", MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    }
                }
                return config
            }

            override fun getCodecOperatingRateV23(
                targetPlaybackSpeed: Float,
                format: Format,
                streamFormats: Array<Format>
            ): Float {
                val base = super.getCodecOperatingRateV23(targetPlaybackSpeed, format, streamFormats)
                return resolveTvCodecOperatingRate(targetPlaybackSpeed, base)
            }

            @Throws(ExoPlaybackException::class)
            override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
                val fmt = formatHolder.format
                if (fmt != null) {
                    if (isDolbyVisionProfile5(fmt)) {
                        formatHolder.format = ensureDolbyVisionMime(fmt)
                    } else if (MimeTypes.VIDEO_DOLBY_VISION == fmt.sampleMimeType &&
                        (mode == 2 || forceHevcFallbackForDv || !displaySupportsDolbyVision || !hasNativeDolbyVisionDecoder(fmt))
                    ) {
                        formatHolder.format = toBaseLayerFormat(fmt)
                    }
                }
                return super.onInputFormatChanged(formatHolder)
            }
        }
        for (i in out.indices) {
            if (out[i] is MediaCodecVideoRenderer) {
                out[i] = doviFallbackRenderer
                break
            }
        }
    }

    override fun buildTextRenderers(
        context: Context,
        output: TextOutput,
        outputLooper: Looper,
        extensionRendererMode: Int,
        out: ArrayList<Renderer>
    ) {
        val r = TextRenderer(output, outputLooper, KinoMultiObjectPgsParser.createDecoderFactory())
        r.experimentalSetLegacyDecodingEnabled(true)
        out.add(r)
    }

    companion object {
        private val DV_CODEC_PROFILE_PATTERN: Pattern =
            Pattern.compile("(?:dvhe|dvh1|dvav|dva1|dav1)\\.0?(\\d+)", Pattern.CASE_INSENSITIVE)

        @JvmField
        @Volatile
        var diagnosticAudioProcessor: AudioProcessor? = null

        @JvmStatic
        fun isSoftwareCodec(info: MediaCodecInfo?): Boolean {
            if (info == null) return false
            if (info.softwareOnly) return true
            val lower = info.name.lowercase(Locale.ROOT)
            return lower.startsWith("omx.google.") ||
                lower.startsWith("c2.android.") ||
                lower.contains("ffmpeg") ||
                lower.contains("libvpx") ||
                lower.contains("dav1d")
        }

        @JvmStatic
        fun isCinemaAudioMime(mime: String?): Boolean {
            if (mime.isNullOrEmpty()) return false
            return MimeTypes.AUDIO_AC3 == mime ||
                MimeTypes.AUDIO_E_AC3 == mime ||
                MimeTypes.AUDIO_E_AC3_JOC == mime ||
                MimeTypes.AUDIO_DTS == mime ||
                MimeTypes.AUDIO_DTS_HD == mime ||
                MimeTypes.AUDIO_DTS_EXPRESS == mime ||
                MimeTypes.AUDIO_DTS_X == mime ||
                MimeTypes.AUDIO_TRUEHD == mime ||
                MimeTypes.AUDIO_AC4 == mime ||
                "audio/ac4" == mime ||
                "audio/mlp" == mime
        }

        @JvmStatic
        fun isSilentOrUnreliableVendorAudioCodec(codecName: String?, mime: String?): Boolean {
            if (codecName.isNullOrEmpty()) return false
            val lower = codecName.lowercase(Locale.ROOT)
            if (lower.startsWith("omx.amlogic.audio.") || lower.startsWith("c2.amlogic.audio.")) {
                return true
            }
            return isCinemaAudioMime(mime) &&
                !lower.startsWith("omx.google.") &&
                !lower.startsWith("c2.android.")
        }

        @JvmStatic
        fun canFfmpegHandleAudioFormat(
            format: Format?,
            queriedMime: String?,
            requiresSecureDecoder: Boolean,
            tunneling: Boolean,
            ffmpegAvailable: Boolean,
            ffmpegSupportsMime: Boolean,
            sinkSupportsPcm: Boolean
        ): Boolean {
            if (format == null ||
                requiresSecureDecoder ||
                tunneling ||
                !ffmpegAvailable ||
                !ffmpegSupportsMime ||
                !sinkSupportsPcm
            ) {
                return false
            }
            if (format.cryptoType != C.CRYPTO_TYPE_NONE || format.drmInitData != null) {
                return false
            }
            val effectiveMime =
                if (!queriedMime.isNullOrEmpty()) queriedMime else format.sampleMimeType
            return effectiveMime != null && effectiveMime.startsWith("audio/")
        }

        @JvmStatic
        fun filterAudioDecodersForFormat(
            format: Format?,
            queriedMime: String?,
            raw: List<MediaCodecInfo>,
            requiresSecureDecoder: Boolean,
            tunneling: Boolean,
            ffmpegAvailable: Boolean,
            ffmpegSupportsMime: Boolean,
            sinkSupportsPcm: Boolean
        ): List<MediaCodecInfo> {
            if (!canFfmpegHandleAudioFormat(
                    format,
                    queriedMime,
                    requiresSecureDecoder,
                    tunneling,
                    ffmpegAvailable,
                    ffmpegSupportsMime,
                    sinkSupportsPcm
                )
            ) {
                return raw
            }
            val effectiveMime =
                if (!queriedMime.isNullOrEmpty()) queriedMime else format?.sampleMimeType
            return filterAudioDecodersForFfmpegFallback(effectiveMime, raw, tunneling, true)
        }

        @JvmStatic
        fun filterAudioDecodersForFfmpegFallback(
            mime: String?,
            raw: List<MediaCodecInfo>?,
            tunneling: Boolean,
            ffmpegSupportsMime: Boolean
        ): List<MediaCodecInfo> {
            if (tunneling ||
                !ffmpegSupportsMime ||
                mime == null ||
                !mime.startsWith("audio/") ||
                raw.isNullOrEmpty()
            ) {
                return raw ?: Collections.emptyList()
            }
            val filtered = ArrayList<MediaCodecInfo>(raw.size)
            for (codec in raw) {
                if (!isSilentOrUnreliableVendorAudioCodec(codec.name, mime)) {
                    filtered.add(codec)
                }
            }
            return filtered
        }

        private fun isDolbyVisionConfigRecord(buf: ByteArray?): Boolean =
            buf != null && buf.size in 4..64 && buf[0] == 1.toByte() && buf[1] == 0.toByte()

        @JvmStatic
        fun extractDolbyVisionProfile(format: Format?): Int {
            if (format == null) return -1
            val codecs = format.codecs
            if (!codecs.isNullOrEmpty()) {
                val m = DV_CODEC_PROFILE_PATTERN.matcher(codecs)
                if (m.find()) {
                    try {
                        val g = m.group(1)
                        if (g != null) return g.toInt()
                    } catch (_: NumberFormatException) {
                    }
                }
            }
            val initData = format.initializationData
            if (initData != null) {
                for (buf in initData) {
                    if (isDolbyVisionConfigRecord(buf)) {
                        return (buf[2].toInt() and 0xFE) shr 1
                    }
                }
            }
            return if (MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) 0 else -1
        }

        @JvmStatic
        fun extractDolbyVisionCompatibilityId(format: Format?): Int {
            val initData = format?.initializationData ?: return -1
            for (buf in initData) {
                if (isDolbyVisionConfigRecord(buf) && buf.size >= 5) {
                    return (buf[4].toInt() and 0xF0) shr 4
                }
            }
            return -1
        }

        @JvmStatic
        fun isDolbyVisionProfile5(format: Format?): Boolean =
            extractDolbyVisionProfile(format) == 5

        private fun ensureDolbyVisionMime(format: Format?): Format? {
            if (format == null || MimeTypes.VIDEO_DOLBY_VISION == format.sampleMimeType) {
                return format
            }
            return format.buildUpon().setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION).build()
        }

        @JvmStatic
        @Suppress("DEPRECATION")
        fun hasDisplayDolbyVisionSupport(context: Context?): Boolean {
            if (context == null || Build.VERSION.SDK_INT < 24) return false
            return try {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
                val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
                val types = display.hdrCapabilities?.supportedHdrTypes ?: return false
                types.any { it == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION }
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        @Suppress("DEPRECATION")
        fun hasDisplayHdrSupport(context: Context?): Boolean {
            if (context == null || Build.VERSION.SDK_INT < 24) return false
            return try {
                val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
                val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
                val types = display.hdrCapabilities?.supportedHdrTypes
                types != null && types.isNotEmpty()
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun normalizeBaseLayerColorInfo(
            existing: ColorInfo?,
            dvProfile: Int,
            compatibilityId: Int
        ): ColorInfo {
            var defaultSpace = C.COLOR_SPACE_BT2020
            var defaultTransfer = C.COLOR_TRANSFER_ST2084
            if (dvProfile == 4 || compatibilityId == 2) {
                defaultSpace = C.COLOR_SPACE_BT709
                defaultTransfer = C.COLOR_TRANSFER_SDR
            } else if (compatibilityId == 4) {
                defaultSpace = C.COLOR_SPACE_BT2020
                defaultTransfer = C.COLOR_TRANSFER_HLG
            }
            if (existing == null) {
                return ColorInfo.Builder()
                    .setColorSpace(defaultSpace)
                    .setColorRange(C.COLOR_RANGE_LIMITED)
                    .setColorTransfer(defaultTransfer)
                    .build()
            }
            val missingSpace = existing.colorSpace == Format.NO_VALUE
            val missingTransfer = existing.colorTransfer == Format.NO_VALUE
            val missingRange = existing.colorRange == Format.NO_VALUE
            if (!missingSpace && !missingTransfer && !missingRange) return existing
            return existing.buildUpon()
                .setColorSpace(if (missingSpace) defaultSpace else existing.colorSpace)
                .setColorRange(if (missingRange) C.COLOR_RANGE_LIMITED else existing.colorRange)
                .setColorTransfer(if (missingTransfer) defaultTransfer else existing.colorTransfer)
                .build()
        }

        @JvmStatic
        fun toBaseLayerFormat(format: Format?): Format? {
            if (format == null) return null
            if (isDolbyVisionProfile5(format)) return ensureDolbyVisionMime(format)
            if (MimeTypes.VIDEO_DOLBY_VISION != format.sampleMimeType) return format
            val codecsLower = format.codecs?.lowercase(Locale.ROOT) ?: ""
            val altMime = when {
                codecsLower.startsWith("dav1") -> MimeTypes.VIDEO_AV1
                codecsLower.startsWith("dvav") || codecsLower.startsWith("dva1") || codecsLower.startsWith("avc") ->
                    MimeTypes.VIDEO_H264
                else -> MimeTypes.VIDEO_H265
            }
            var initData = format.initializationData
            if (initData != null && initData.isNotEmpty()) {
                val filtered = ArrayList<ByteArray>(initData.size)
                for (buf in initData) {
                    if (!isDolbyVisionConfigRecord(buf)) filtered.add(buf)
                }
                if (filtered.isNotEmpty()) {
                    initData = filtered
                } else if (initData.size > 1 && MimeTypes.VIDEO_H265 == altMime) {
                    initData = Collections.singletonList(initData[0])
                }
            }
            val dvProfile = extractDolbyVisionProfile(format)
            val compatId = extractDolbyVisionCompatibilityId(format)
            val normalizedColor = normalizeBaseLayerColorInfo(format.colorInfo, dvProfile, compatId)
            return format.buildUpon()
                .setSampleMimeType(altMime)
                .setCodecs(null)
                .setColorInfo(normalizedColor)
                .setInitializationData(initData ?: Collections.emptyList())
                .build()
        }

        @JvmStatic
        fun prioritizeHardwareDecoders(decoders: List<MediaCodecInfo>?): List<MediaCodecInfo> {
            if (decoders == null || decoders.size <= 1) return decoders ?: Collections.emptyList()
            val hw = ArrayList<MediaCodecInfo>(decoders.size)
            val sw = ArrayList<MediaCodecInfo>()
            for (info in decoders) {
                if (isSoftwareCodec(info)) sw.add(info) else hw.add(info)
            }
            if (hw.isEmpty() || sw.isEmpty()) return decoders
            hw.addAll(sw)
            return hw
        }

        @JvmStatic
        fun resolveTvCodecOperatingRate(
            targetPlaybackSpeed: Float,
            defaultOperatingRate: Float
        ): Float = if (abs(targetPlaybackSpeed - 1.0f) > 0.01f) -1.0f else defaultOperatingRate

        private fun appendUnique(target: MutableList<MediaCodecInfo>, additions: List<MediaCodecInfo>?) {
            if (additions == null) return
            for (info in additions) {
                if (target.none { it.name == info.name }) {
                    target.add(info)
                }
            }
        }

        @JvmStatic
        fun retryUhdAllocation(
            errorCode: Int,
            hardware: Boolean,
            mime: String?,
            width: Int,
            height: Int
        ): Boolean =
            (errorCode == MediaCodec.CodecException.ERROR_INSUFFICIENT_RESOURCE || errorCode == -12) &&
                hardware &&
                MimeTypes.VIDEO_H265 == mime &&
                (width >= 3840 || height >= 2160)
    }
}
