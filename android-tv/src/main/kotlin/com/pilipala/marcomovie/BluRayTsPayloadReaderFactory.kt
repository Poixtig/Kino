// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.util.SparseArray
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader
import com.poixtig.kino.media.KinoIsoEngine
import java.util.Arrays
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Extends Media3's [DefaultTsPayloadReaderFactory] with Blu-ray HDMV PMT stream types that
 * Media3 otherwise drops (0x80 LPCM, 0x83 TrueHD AC-3 core, 0x84/0xA1 E-AC-3, 0x85/0x86/0xA2
 * DTS-HD, 0x90 PGS).
 */
internal class BluRayTsPayloadReaderFactory(
    @DefaultTsPayloadReaderFactory.Flags flags: Int,
    private val bluRayIsoMode: Boolean,
    audioFallbackLevel: Int,
) : TsPayloadReader.Factory {

    private val delegate = DefaultTsPayloadReaderFactory(flags)
    private val audioFallbackLevel: Int = max(0, audioFallbackLevel)
    private var primaryHevcCreated: Boolean = false
    private var primaryAvcCreated: Boolean = false
    private var createdAudioTracks: Int = 0
    private var createdPgsTracks: Int = 0
    private val pmtTypesLog = StringBuilder()
    private var pmtLogged: Boolean = false

    constructor(@DefaultTsPayloadReaderFactory.Flags flags: Int) : this(flags, false, 0)

    constructor(
        @DefaultTsPayloadReaderFactory.Flags flags: Int,
        bluRayIsoMode: Boolean,
    ) : this(flags, bluRayIsoMode, 0)

    constructor(
        @DefaultTsPayloadReaderFactory.Flags flags: Int,
        bluRayIsoMode: Boolean,
        safeAudioMode: Boolean,
    ) : this(flags, bluRayIsoMode, if (safeAudioMode) 1 else 0)

    private fun recordPmtMapping(streamType: Int, mapped: String) {
        if (!bluRayIsoMode) return
        if (pmtTypesLog.length < 320) {
            if (pmtTypesLog.isNotEmpty()) pmtTypesLog.append(',')
            pmtTypesLog
                .append("0x")
                .append(Integer.toHexString(streamType).uppercase(Locale.US))
                .append("->")
                .append(mapped)
            lastPmtSummary = "lvl=$audioFallbackLevel [$pmtTypesLog]"
        }
        if (!pmtLogged && (streamType == STREAM_TYPE_HDMV_PGS || pmtTypesLog.length >= 96)) {
            pmtLogged = true
            AppLog.i("IsoPmt", "types=[$pmtTypesLog] lvl=$audioFallbackLevel")
            KinoIsoEngine.onIsoPmtParsed()
        }
    }

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> =
        delegate.createInitialPayloadReaders()

    override fun createPayloadReader(
        streamType: Int,
        esInfo: TsPayloadReader.EsInfo,
    ): TsPayloadReader? {
        if (bluRayIsoMode && streamType == TsExtractor.TS_STREAM_TYPE_H265) {
            if (primaryHevcCreated) {
                recordPmtMapping(streamType, "SKIP(el_hevc)")
                return null
            }
            primaryHevcCreated = true
        }
        if (bluRayIsoMode && streamType == TsExtractor.TS_STREAM_TYPE_H264) {
            if (primaryAvcCreated) {
                recordPmtMapping(streamType, "SKIP(sec_avc)")
                return null
            }
            primaryAvcCreated = true
        }
        if (bluRayIsoMode && isBluRayHdmvStreamType(streamType)) {
            return createHdmvPayloadReader(streamType, esInfo)
        }
        val isStandardAudio =
            streamType == TsExtractor.TS_STREAM_TYPE_AC3 ||
                streamType == TsExtractor.TS_STREAM_TYPE_E_AC3 ||
                streamType == TsExtractor.TS_STREAM_TYPE_DTS ||
                streamType == TsExtractor.TS_STREAM_TYPE_AAC_ADTS ||
                streamType == TsExtractor.TS_STREAM_TYPE_AAC_LATM ||
                streamType == TsExtractor.TS_STREAM_TYPE_MPA ||
                streamType == TsExtractor.TS_STREAM_TYPE_MPA_LSF
        if (isStandardAudio) {
            val maxAudio =
                if (audioFallbackLevel >= 3) 1 else if (audioFallbackLevel >= 2) 2 else Int.MAX_VALUE
            if (createdAudioTracks >= maxAudio) {
                recordPmtMapping(streamType, "SKIP(cap=$maxAudio)")
                return null
            }
            val baseAudio = delegate.createPayloadReader(streamType, esInfo)
            if (baseAudio != null) {
                createdAudioTracks++
            }
            recordPmtMapping(streamType, if (baseAudio != null) "StdAudio" else "null")
            return baseAudio
        }
        val base = delegate.createPayloadReader(streamType, esInfo)
        if (base != null) {
            val lbl =
                when (streamType) {
                    TsExtractor.TS_STREAM_TYPE_H264 -> "H264"
                    TsExtractor.TS_STREAM_TYPE_H265 -> "H265"
                    TsExtractor.TS_STREAM_TYPE_H262 -> "H262"
                    else -> readerLabel(base)
                }
            recordPmtMapping(streamType, lbl)
            return base
        }
        return createHdmvPayloadReader(streamType, esInfo)
    }

    private fun createHdmvPayloadReader(
        streamType: Int,
        esInfo: TsPayloadReader.EsInfo?,
    ): TsPayloadReader? {
        val maxHdmvAudio =
            if (audioFallbackLevel >= 3) 1 else if (audioFallbackLevel >= 2) 2 else Int.MAX_VALUE
        return when (streamType) {
            STREAM_TYPE_HDMV_LPCM -> {
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(lpcm_lvl=$audioFallbackLevel)")
                    return null
                }
                createdAudioTracks++
                recordPmtMapping(streamType, "BluRayLpcm")
                PesReader(
                    BluRayLpcmElementaryStreamReader(
                        esInfo?.language,
                        esInfo?.getRoleFlags() ?: 0,
                    ),
                )
            }
            STREAM_TYPE_HDMV_TRUEHD -> {
                if (audioFallbackLevel >= 1 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(thd_lvl=$audioFallbackLevel)")
                    return null
                }
                val thdReader =
                    wrapTrueHdAc3Core(
                        if (esInfo != null) {
                            delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_AC3, esInfo)
                        } else {
                            null
                        },
                    )
                if (thdReader != null) createdAudioTracks++
                recordPmtMapping(streamType, if (thdReader != null) "TrueHdAc3Core" else "null")
                thdReader
            }
            STREAM_TYPE_HDMV_EAC3 -> {
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(eac3_lvl=$audioFallbackLevel)")
                    return null
                }
                val eac3Reader =
                    wrapSafe(
                        if (esInfo != null) {
                            delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, esInfo)
                        } else {
                            null
                        },
                    )
                if (eac3Reader != null) createdAudioTracks++
                recordPmtMapping(streamType, if (eac3Reader != null) "HdmvEac3" else "null")
                eac3Reader
            }
            STREAM_TYPE_HDMV_SECONDARY_EAC3 -> {
                if (bluRayIsoMode || audioFallbackLevel >= 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(sec_eac3)")
                    return null
                }
                val secEac3 =
                    wrapSafe(
                        if (esInfo != null) {
                            delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, esInfo)
                        } else {
                            null
                        },
                    )
                if (secEac3 != null) createdAudioTracks++
                recordPmtMapping(streamType, if (secEac3 != null) "SecEac3" else "null")
                secEac3
            }
            STREAM_TYPE_HDMV_DTS_HD_HR,
            STREAM_TYPE_HDMV_DTS_HD_MA,
            -> {
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(dtshd_lvl=$audioFallbackLevel)")
                    return null
                }
                val dtsReader =
                    wrapSafe(
                        if (esInfo != null) {
                            delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, esInfo)
                        } else {
                            null
                        },
                    )
                if (dtsReader != null) createdAudioTracks++
                recordPmtMapping(streamType, if (dtsReader != null) "DtsHd" else "null")
                dtsReader
            }
            STREAM_TYPE_HDMV_SECONDARY_DTS -> {
                if (bluRayIsoMode || audioFallbackLevel >= 2) {
                    recordPmtMapping(streamType, "SKIP(sec_dts)")
                    return null
                }
                val secDts =
                    wrapSafe(
                        if (esInfo != null) {
                            delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, esInfo)
                        } else {
                            null
                        },
                    )
                recordPmtMapping(streamType, if (secDts != null) "SecDts" else "null")
                secDts
            }
            STREAM_TYPE_HDMV_PGS -> {
                if (audioFallbackLevel >= 3 && createdPgsTracks >= 2) {
                    recordPmtMapping(streamType, "SKIP(pgs_cap)")
                    return null
                }
                createdPgsTracks++
                recordPmtMapping(streamType, "BluRayPgs#$createdPgsTracks")
                PesReader(
                    BluRayPgsElementaryStreamReader(
                        esInfo?.language,
                        esInfo?.getRoleFlags() ?: 0,
                    ),
                )
            }
            else -> {
                recordPmtMapping(streamType, "SKIP(unknown)")
                null
            }
        }
    }

    internal class BluRayPgsElementaryStreamReader(
        private val language: String?,
        private val roleFlags: Int,
    ) : ElementaryStreamReader {

        private var formatId: String? = null
        private var output: TrackOutput? = null
        private var pendingBuf = ByteArray(INITIAL_BUFFER_BYTES)
        private var pendingLength = 0
        private var pendingTimeUs = C.TIME_UNSET
        private var sniffedDisplaySets = 0
        private var detectedFeatureFlags = 0
        private var lastVideoHeight = 1080
        private val sampleScratch = ParsableByteArray()

        override fun seek() {
            pendingLength = 0
            pendingTimeUs = C.TIME_UNSET
        }

        override fun createTracks(
            extractorOutput: ExtractorOutput,
            idGenerator: TsPayloadReader.TrackIdGenerator,
        ) {
            idGenerator.generateNewId()
            formatId = idGenerator.formatId
            val trackOut = extractorOutput.track(idGenerator.trackId, C.TRACK_TYPE_TEXT)
            output = trackOut
            trackOut.format(
                Format.Builder()
                    .setId(formatId)
                    .setSampleMimeType(MimeTypes.APPLICATION_PGS)
                    .setLanguage(language)
                    .setRoleFlags(roleFlags)
                    .build(),
            )
        }

        override fun packetStarted(pesTimeUs: Long, @TsPayloadReader.Flags flags: Int) {
            if (pesTimeUs != C.TIME_UNSET && (pendingLength == 0 || pendingTimeUs == C.TIME_UNSET)) {
                pendingTimeUs = pesTimeUs
            }
        }

        override fun consume(data: ParsableByteArray) {
            val bytesAvailable = data.bytesLeft()
            if (bytesAvailable <= 0) return
            if (pendingLength + bytesAvailable > MAX_DISPLAY_SET_BYTES) {
                pendingLength = 0
                if (bytesAvailable > MAX_DISPLAY_SET_BYTES) {
                    data.skipBytes(bytesAvailable)
                    return
                }
            }
            ensureCapacity(pendingLength + bytesAvailable)
            data.readBytes(pendingBuf, pendingLength, bytesAvailable)
            pendingLength += bytesAvailable
            flushCompleteDisplaySets()
        }

        override fun packetFinished() {
            flushCompleteDisplaySets()
        }

        override fun endOfInputReached() {
            flushCompleteDisplaySets()
        }

        private fun sniffPgsSegmentHeader(segType: Int, off: Int, len: Int) {
            val fid = formatId ?: return
            var found = 0
            if (segType == 0x16 && len >= 11) {
                val vh = ((pendingBuf[off + 2].toInt() and 0xFF) shl 8) or (pendingBuf[off + 3].toInt() and 0xFF)
                if (vh in 480..2160) lastVideoHeight = vh
                val numObj = pendingBuf[off + 10].toInt() and 0xFF
                var p = off + 11
                val end = off + len
                var i = 0
                while (i < numObj && p + 8 <= end) {
                    val flags = pendingBuf[p + 3].toInt() and 0xFF
                    val cropped = (flags and 0x80) != 0
                    if ((flags and 0x40) != 0) {
                        found = found or PGS_FLAG_FORCED
                    }
                    p += if (cropped) 16 else 8
                    i++
                }
            }
            if (found != 0) {
                val merged = detectedFeatureFlags or found
                if (merged != detectedFeatureFlags) {
                    detectedFeatureFlags = merged
                    PGS_FEATURE_HINTS[fid] = merged
                }
            }
        }

        private fun ensureCapacity(required: Int) {
            if (pendingBuf.size >= required) return
            var nextSize = max(pendingBuf.size * 2, required)
            if (nextSize > MAX_DISPLAY_SET_BYTES) {
                nextSize = MAX_DISPLAY_SET_BYTES
            }
            pendingBuf = Arrays.copyOf(pendingBuf, nextSize)
        }

        private fun flushCompleteDisplaySets() {
            var pos = 0
            while (pos + 3 <= pendingLength) {
                val segType = pendingBuf[pos].toInt() and 0xFF
                val segLen =
                    ((pendingBuf[pos + 1].toInt() and 0xFF) shl 8) or
                        (pendingBuf[pos + 2].toInt() and 0xFF)
                val nextPos = pos + 3 + segLen
                if (nextPos > pendingLength) break
                if (sniffedDisplaySets < 16 && segLen > 0) {
                    sniffPgsSegmentHeader(segType, pos + 3, segLen)
                }
                pos = nextPos
                if (segType == SEGMENT_TYPE_END) {
                    if (sniffedDisplaySets < 16 && pos > 3) {
                        sniffedDisplaySets++
                    }
                    val trackOut = output
                    if (trackOut != null && pendingTimeUs != C.TIME_UNSET) {
                        sampleScratch.reset(pendingBuf, pos)
                        trackOut.sampleData(sampleScratch, pos)
                        trackOut.sampleMetadata(
                            pendingTimeUs,
                            C.BUFFER_FLAG_KEY_FRAME,
                            pos,
                            0,
                            null,
                        )
                    }
                    val remaining = pendingLength - pos
                    if (remaining > 0) {
                        System.arraycopy(pendingBuf, pos, pendingBuf, 0, remaining)
                    }
                    pendingLength = remaining
                    pendingTimeUs = C.TIME_UNSET
                    pos = 0
                }
            }
        }

        companion object {
            private const val SEGMENT_TYPE_END = 0x80
            private const val INITIAL_BUFFER_BYTES = 16 * 1024
            private const val MAX_DISPLAY_SET_BYTES = 512 * 1024
        }
    }

    internal class BluRayLpcmElementaryStreamReader(
        private val language: String?,
        private val roleFlags: Int,
    ) : ElementaryStreamReader {

        private var formatId: String? = null
        private var output: TrackOutput? = null
        private var formatSent = false
        private var headerParsed = false
        private val headerBuf = ByteArray(4)
        private var headerPos = 0
        private var packetTimeUs = C.TIME_UNSET
        private var packetSampleBytes = 0
        private var channelCount = 2
        private var sampleRate = 48000
        private var pcmEncoding = C.ENCODING_PCM_16BIT_BIG_ENDIAN

        override fun seek() {
            headerParsed = false
            headerPos = 0
            packetTimeUs = C.TIME_UNSET
            packetSampleBytes = 0
        }

        override fun createTracks(
            extractorOutput: ExtractorOutput,
            idGenerator: TsPayloadReader.TrackIdGenerator,
        ) {
            idGenerator.generateNewId()
            formatId = idGenerator.formatId
            val trackOut = extractorOutput.track(idGenerator.trackId, C.TRACK_TYPE_AUDIO)
            output = trackOut
            trackOut.format(
                Format.Builder()
                    .setId(formatId)
                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                    .setChannelCount(channelCount)
                    .setSampleRate(sampleRate)
                    .setPcmEncoding(pcmEncoding)
                    .setLanguage(language)
                    .setRoleFlags(roleFlags)
                    .build(),
            )
        }

        override fun packetStarted(pesTimeUs: Long, @TsPayloadReader.Flags flags: Int) {
            if (packetSampleBytes > 0) {
                packetFinished()
            }
            headerParsed = false
            headerPos = 0
            packetSampleBytes = 0
            if (pesTimeUs != C.TIME_UNSET) {
                packetTimeUs = pesTimeUs
            }
        }

        override fun consume(data: ParsableByteArray) {
            val trackOut = output
            if (trackOut == null) {
                data.position = data.limit()
                return
            }
            if (!headerParsed) {
                val need = 4 - headerPos
                val avail = min(need, data.bytesLeft())
                if (avail <= 0) return
                data.readBytes(headerBuf, headerPos, avail)
                headerPos += avail
                if (headerPos < 4) return
                headerParsed = true
                val chCode = (headerBuf[2].toInt() and 0xF0) ushr 4
                val srCode = headerBuf[2].toInt() and 0x0F
                val bpsCode = (headerBuf[3].toInt() and 0xC0) ushr 6
                var parsedCh = mapLpcmChannels(chCode)
                if ((parsedCh and 1) == 1) {
                    parsedCh += 1
                }
                val parsedSr =
                    when (srCode) {
                        4 -> 96000
                        5 -> 192000
                        else -> 48000
                    }
                val parsedEnc =
                    if (bpsCode == 2 || bpsCode == 3) {
                        C.ENCODING_PCM_24BIT_BIG_ENDIAN
                    } else {
                        C.ENCODING_PCM_16BIT_BIG_ENDIAN
                    }
                if (!formatSent ||
                    parsedCh != channelCount ||
                    parsedSr != sampleRate ||
                    parsedEnc != pcmEncoding
                ) {
                    channelCount = parsedCh
                    sampleRate = parsedSr
                    pcmEncoding = parsedEnc
                    formatSent = true
                    trackOut.format(
                        Format.Builder()
                            .setId(formatId)
                            .setSampleMimeType(MimeTypes.AUDIO_RAW)
                            .setChannelCount(channelCount)
                            .setSampleRate(sampleRate)
                            .setPcmEncoding(pcmEncoding)
                            .setLanguage(language)
                            .setRoleFlags(roleFlags)
                            .build(),
                    )
                }
            }
            val remaining = data.bytesLeft()
            if (remaining > 0) {
                trackOut.sampleData(data, remaining)
                packetSampleBytes += remaining
            }
        }

        override fun packetFinished() {
            val trackOut = output
            if (trackOut != null && packetSampleBytes > 0 && packetTimeUs != C.TIME_UNSET) {
                trackOut.sampleMetadata(
                    packetTimeUs,
                    C.BUFFER_FLAG_KEY_FRAME,
                    packetSampleBytes,
                    0,
                    null,
                )
                packetSampleBytes = 0
            }
        }

        override fun endOfInputReached() {
            packetFinished()
        }

        companion object {
            private fun mapLpcmChannels(code: Int): Int =
                when (code) {
                    1 -> 1
                    3 -> 2
                    4, 5 -> 3
                    6, 7 -> 4
                    8 -> 5
                    9 -> 6
                    10 -> 7
                    11 -> 8
                    else -> 2
                }
        }
    }

    companion object {
        const val STREAM_TYPE_HDMV_LPCM: Int = 0x80
        const val STREAM_TYPE_HDMV_TRUEHD: Int = 0x83
        const val STREAM_TYPE_HDMV_EAC3: Int = 0x84
        const val STREAM_TYPE_HDMV_DTS_HD_HR: Int = 0x85
        const val STREAM_TYPE_HDMV_DTS_HD_MA: Int = 0x86
        const val STREAM_TYPE_HDMV_PGS: Int = 0x90
        const val STREAM_TYPE_HDMV_SECONDARY_EAC3: Int = 0xA1
        const val STREAM_TYPE_HDMV_SECONDARY_DTS: Int = 0xA2

        const val PGS_FLAG_FORCED: Int = 1
        const val PGS_FLAG_EFFECTS: Int = 2
        const val PGS_FLAG_BILINGUAL_MULTILINE: Int = 4

        private val PGS_FEATURE_HINTS = ConcurrentHashMap<String, Int>()
        @Volatile private var lastPmtSummary: String = ""

        @JvmStatic
        fun clearPgsFeatureHints() {
            PGS_FEATURE_HINTS.clear()
        }

        @JvmStatic
        fun getPgsFeatureFlags(formatId: String?): Int {
            if (formatId.isNullOrEmpty()) return 0
            return PGS_FEATURE_HINTS[formatId] ?: 0
        }

        @JvmStatic
        fun describePgsFeatures(formatId: String?): String {
            val flags = getPgsFeatureFlags(formatId)
            if (flags == 0) return ""
            val sb = StringBuilder()
            if ((flags and PGS_FLAG_EFFECTS) != 0) sb.append("特效")
            if ((flags and PGS_FLAG_BILINGUAL_MULTILINE) != 0) {
                if (sb.isNotEmpty()) sb.append("·")
                sb.append("多行/双语")
            }
            return sb.toString()
        }

        @JvmStatic
        fun getLastPmtSummary(): String = lastPmtSummary

        @JvmStatic
        fun clearLastPmtSummary() {
            lastPmtSummary = ""
        }

        private fun readerLabel(reader: TsPayloadReader?): String {
            if (reader == null) return "null"
            val name = reader.javaClass.simpleName
            return if (name.isEmpty()) "Wrapped" else name
        }

        private fun isBluRayHdmvStreamType(streamType: Int): Boolean =
            when (streamType) {
                STREAM_TYPE_HDMV_LPCM,
                STREAM_TYPE_HDMV_TRUEHD,
                STREAM_TYPE_HDMV_EAC3,
                STREAM_TYPE_HDMV_DTS_HD_HR,
                STREAM_TYPE_HDMV_DTS_HD_MA,
                STREAM_TYPE_HDMV_PGS,
                STREAM_TYPE_HDMV_SECONDARY_EAC3,
                STREAM_TYPE_HDMV_SECONDARY_DTS,
                -> true
                else -> false
            }

        private fun wrapTrueHdAc3Core(delegate: TsPayloadReader?): TsPayloadReader? {
            if (delegate == null) return null
            return object : TsPayloadReader {
                private var passCurrentPes = false

                override fun init(
                    timestampAdjuster: TimestampAdjuster,
                    extractorOutput: ExtractorOutput,
                    idGenerator: TsPayloadReader.TrackIdGenerator,
                ) {
                    delegate.init(timestampAdjuster, extractorOutput, idGenerator)
                }

                override fun seek() {
                    passCurrentPes = false
                    delegate.seek()
                }

                @Throws(ParserException::class)
                override fun consume(data: ParsableByteArray, @TsPayloadReader.Flags flags: Int) {
                    if ((flags and TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR) != 0) {
                        passCurrentPes = (parseHdmvSubStreamId(data) == 0x76)
                    }
                    if (!passCurrentPes) {
                        data.position = data.limit()
                        return
                    }
                    try {
                        delegate.consume(data, flags)
                    } catch (_: IndexOutOfBoundsException) {
                        data.position = data.limit()
                    }
                }
            }
        }

        private fun parseHdmvSubStreamId(data: ParsableByteArray): Int {
            val start = data.position
            val limit = data.limit()
            if (limit - start < 9) return -1
            val b = data.data
            if ((b[start].toInt() and 0xFF) != 0x00 ||
                (b[start + 1].toInt() and 0xFF) != 0x00 ||
                (b[start + 2].toInt() and 0xFF) != 0x01
            ) {
                return -1
            }
            val streamId = b[start + 3].toInt() and 0xFF
            if (streamId == 0xBD) return 0x76
            if (streamId != 0xFD) return -1
            val flags2 = b[start + 7].toInt() and 0xFF
            val headerLen = b[start + 8].toInt() and 0xFF
            val headerEnd = start + 9 + headerLen
            if ((flags2 and 0x01) == 0 || headerEnd > limit) return -1
            var p = start + 9
            val ptsDts = (flags2 shr 6) and 0x03
            if (ptsDts == 2) p += 5
            else if (ptsDts == 3) p += 10
            if ((flags2 and 0x20) != 0) p += 6
            if ((flags2 and 0x10) != 0) p += 3
            if ((flags2 and 0x08) != 0) p += 1
            if ((flags2 and 0x04) != 0) p += 1
            if ((flags2 and 0x02) != 0) p += 2
            if (p >= headerEnd) return -1
            val extFlags = b[p++].toInt() and 0xFF
            if ((extFlags and 0x80) != 0) p += 16
            if ((extFlags and 0x40) != 0) {
                if (p >= headerEnd) return -1
                val packLen = b[p++].toInt() and 0xFF
                p += packLen
            }
            if ((extFlags and 0x20) != 0) p += 2
            if ((extFlags and 0x10) != 0) p += 2
            if ((extFlags and 0x01) == 0 || p + 2 > headerEnd) return -1
            val extFieldLen = b[p++].toInt() and 0x7F
            if (extFieldLen < 1 || p >= headerEnd) return -1
            return b[p].toInt() and 0x7F
        }

        private fun wrapSafe(delegate: TsPayloadReader?): TsPayloadReader? {
            if (delegate == null) return null
            return object : TsPayloadReader {
                override fun init(
                    timestampAdjuster: TimestampAdjuster,
                    extractorOutput: ExtractorOutput,
                    idGenerator: TsPayloadReader.TrackIdGenerator,
                ) {
                    delegate.init(timestampAdjuster, extractorOutput, idGenerator)
                }

                override fun seek() {
                    delegate.seek()
                }

                @Throws(ParserException::class)
                override fun consume(data: ParsableByteArray, @TsPayloadReader.Flags flags: Int) {
                    try {
                        delegate.consume(data, flags)
                    } catch (_: IndexOutOfBoundsException) {
                        data.position = data.limit()
                    }
                }
            }
        }
    }
}
