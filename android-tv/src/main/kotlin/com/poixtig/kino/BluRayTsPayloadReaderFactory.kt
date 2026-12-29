// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.media.MediaCodecInfo
import android.media.MediaCodecList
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
import com.poixtig.kino.media.KinoRustStreamEngine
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
    flags: Int,
    private val bluRayIsoMode: Boolean,
    audioFallbackLevel: Int,
) : TsPayloadReader.Factory {

    private val delegate = DefaultTsPayloadReaderFactory(flags)
    private val audioFallbackLevel: Int = max(0, audioFallbackLevel)
    private var primaryHevcCreated: Boolean = false
    private var dvElDetected: Boolean = false
    private val dvRpuStore = DvElRpuStore()
    private var primaryAvcCreated: Boolean = false
    private var createdAudioTracks: Int = 0
    private var createdPgsTracks: Int = 0
    private val pmtTypesLog = StringBuilder()
    private var pmtLogged: Boolean = false

    constructor(flags: Int) : this(flags, false, 0)

    constructor(
        flags: Int,
        bluRayIsoMode: Boolean,
    ) : this(flags, bluRayIsoMode, 0)

    constructor(
        flags: Int,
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

    private fun wrapDolbyVisionP81(inner: TsPayloadReader): TsPayloadReader =
        object : TsPayloadReader {
            override fun init(
                timestampAdjuster: TimestampAdjuster,
                extractorOutput: ExtractorOutput,
                idGenerator: TsPayloadReader.TrackIdGenerator,
            ) {
                val wrappedOutput =
                    object : ExtractorOutput by extractorOutput {
                        override fun track(id: Int, type: Int): TrackOutput {
                            val downstream = extractorOutput.track(id, type)
                            if (type != C.TRACK_TYPE_VIDEO) return downstream
                            val rpuScratch = ParsableByteArray()
                            var dvTagged = false
                            return object : TrackOutput by downstream {
                                override fun format(format: Format) {
                                    if (
                                        dvElDetected &&
                                        KinoIsoEngine.isoDualTrackDvEnabled &&
                                        KinoIsoEngine.dvP7ToP81Enabled &&
                                        hasHardwareDolbyVisionDecoder() &&
                                        KinoRustStreamEngine.isAvailable() &&
                                        format.sampleMimeType == MimeTypes.VIDEO_H265
                                    ) {
                                        dvTagged = true
                                        val dvFormat =
                                            format
                                                .buildUpon()
                                                .setSampleMimeType(MimeTypes.VIDEO_DOLBY_VISION)
                                                .setCodecs("dvhe.08.06")
                                                .build()
                                        AppLog.i("IsoDv", "Tagged primary HEVC as Dolby Vision Profile 8.1 (dvhe.08.06, libdovi)")
                                        downstream.format(dvFormat)
                                    } else {
                                        dvTagged = false
                                        downstream.format(format)
                                    }
                                }

                                override fun sampleMetadata(
                                    timeUs: Long,
                                    flags: Int,
                                    size: Int,
                                    offset: Int,
                                    cryptoData: TrackOutput.CryptoData?,
                                ) {
                                    // Only append RPU when offset == 0; H265Reader writes lookahead bytes of the
                                    // next Access Unit into SampleQueue (offset > 0), so appending after them
                                    // would shift frame boundaries and corrupt every subsequent HEVC frame.
                                    if (dvTagged && size > 0 && offset == 0) {
                                        val rpu = dvRpuStore.takeForPts(timeUs)
                                        if (rpu != null && rpu.isNotEmpty()) {
                                            val totalRpu = 4 + rpu.size
                                            val buf = ByteArray(totalRpu)
                                            buf[0] = 0x00
                                            buf[1] = 0x00
                                            buf[2] = 0x00
                                            buf[3] = 0x01
                                            System.arraycopy(rpu, 0, buf, 4, rpu.size)
                                            rpuScratch.reset(buf, totalRpu)
                                            downstream.sampleData(rpuScratch, totalRpu)
                                            downstream.sampleMetadata(timeUs, flags, size + totalRpu, offset, cryptoData)
                                            return
                                        }
                                    }
                                    downstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                                }
                            }
                        }
                    }
                inner.init(timestampAdjuster, wrappedOutput, idGenerator)
            }

            override fun seek() {
                dvRpuStore.clear()
                inner.seek()
            }

            @Throws(ParserException::class)
            override fun consume(data: ParsableByteArray, flags: Int) {
                inner.consume(data, flags)
            }
        }

    /**
     * Bounded PTS-indexed ring store holding converted Profile 8.1 RPU NALUs extracted from
     * Blu-ray PID 0x1015 so the primary HEVC TrackOutput can append each frame's RPU at the
     * exact Access Unit boundary without ever splitting an HEVC slice NALU.
     */
    private class DvElRpuStore {
        private val cap = 32
        private val ptsRing = LongArray(cap) { C.TIME_UNSET }
        private val rpuRing = arrayOfNulls<ByteArray>(cap)
        private var writeIdx = 0
        private var lastRpu: ByteArray? = null

        @Synchronized
        fun put(ptsUs: Long, p81Nalu: ByteArray) {
            if (p81Nalu.isEmpty()) return
            lastRpu = p81Nalu
            if (ptsUs != C.TIME_UNSET) {
                ptsRing[writeIdx] = ptsUs
                rpuRing[writeIdx] = p81Nalu
                writeIdx = (writeIdx + 1) % cap
            }
        }

        @Synchronized
        fun takeForPts(targetPtsUs: Long): ByteArray? {
            if (targetPtsUs != C.TIME_UNSET) {
                var bestIdx = -1
                var bestDiff = Long.MAX_VALUE
                for (i in 0 until cap) {
                    val p = ptsRing[i]
                    val r = rpuRing[i] ?: continue
                    if (p == targetPtsUs) {
                        ptsRing[i] = C.TIME_UNSET
                        rpuRing[i] = null
                        return r
                    }
                    if (p != C.TIME_UNSET) {
                        val diff = kotlin.math.abs(p - targetPtsUs)
                        if (diff <= 45_000L && diff < bestDiff) {
                            bestDiff = diff
                            bestIdx = i
                        }
                    }
                }
                if (bestIdx >= 0) {
                    val r = rpuRing[bestIdx]
                    ptsRing[bestIdx] = C.TIME_UNSET
                    rpuRing[bestIdx] = null
                    return r
                }
            }
            return lastRpu
        }

        @Synchronized
        fun clear() {
            Arrays.fill(ptsRing, C.TIME_UNSET)
            Arrays.fill(rpuRing, null)
            writeIdx = 0
            lastRpu = null
        }
    }

    /**
     * Lightweight no-track ElementaryStreamReader for Blu-ray PID 0x1015 (Dolby Vision EL).
     * Discards 1080p EL video slices with zero allocation, extracts only UNSPEC62 RPU NALUs
     * (0x7C 0x01 0x19 ...), converts them to Profile 8.1 via Rust `dolby_vision`, and stores
     * them in [DvElRpuStore] keyed by PES PTS.
     */
    private class DvElRpuCollectorReader(
        private val store: DvElRpuStore,
    ) : ElementaryStreamReader {
        private var currentPtsUs: Long = C.TIME_UNSET
        private var zeroRun: Int = 0
        private var hdrStage: Int = 0 // 0=idle, 1=saw 00 00 01, 2=saw 7C, 3=saw 01, 4=collecting RPU
        private var rpuBuf = ByteArray(512)
        private var rpuLen: Int = 0

        override fun seek() {
            currentPtsUs = C.TIME_UNSET
            zeroRun = 0
            hdrStage = 0
            rpuLen = 0
            store.clear()
        }

        override fun createTracks(
            extractorOutput: ExtractorOutput,
            idGenerator: TsPayloadReader.TrackIdGenerator,
        ) {
            // Intentionally no-op: PID 0x1015 is never exposed as a second video track.
        }

        override fun packetStarted(pesTimeUs: Long, flags: Int) {
            flushRpu()
            if (pesTimeUs != C.TIME_UNSET) {
                currentPtsUs = pesTimeUs
            }
            zeroRun = 0
            hdrStage = 0
        }

        override fun packetFinished() {
            flushRpu()
        }

        private fun appendRpuByte(b: Byte) {
            if (rpuLen >= 4096) {
                rpuLen = 0
                hdrStage = 0
                return
            }
            if (rpuLen >= rpuBuf.size) {
                rpuBuf = Arrays.copyOf(rpuBuf, min(4096, rpuBuf.size * 2))
            }
            rpuBuf[rpuLen++] = b
        }

        private fun flushRpu() {
            if (hdrStage == 4 && rpuLen >= 16) {
                var validLen = rpuLen
                while (validLen > 3 && rpuBuf[validLen - 1].toInt() == 0) {
                    validLen--
                }
                if (validLen >= 16) {
                    val raw = Arrays.copyOf(rpuBuf, validLen)
                    val p81 = KinoRustStreamEngine.convertDvRpuP7ToP81(raw)
                    if (p81 != null && p81.isNotEmpty()) {
                        store.put(currentPtsUs, p81)
                    }
                }
            }
            rpuLen = 0
            hdrStage = 0
        }

        override fun consume(data: ParsableByteArray) {
            val arr = data.data
            var pos = data.position
            val limit = data.limit()
            while (pos < limit) {
                val b = arr[pos++]
                val bi = b.toInt() and 0xFF
                if (hdrStage == 4) {
                    if (zeroRun >= 2 && bi == 0x01) {
                        val trim = min(zeroRun, rpuLen)
                        rpuLen -= trim
                        flushRpu()
                        zeroRun = 0
                        hdrStage = 1
                        continue
                    }
                    appendRpuByte(b)
                    zeroRun = if (bi == 0x00) min(3, zeroRun + 1) else 0
                    continue
                }
                when (hdrStage) {
                    0 -> {
                        if (bi == 0x00) {
                            zeroRun = min(3, zeroRun + 1)
                        } else if (bi == 0x01 && zeroRun >= 2) {
                            hdrStage = 1
                            zeroRun = 0
                        } else {
                            zeroRun = 0
                        }
                    }
                    1 -> {
                        if (bi == 0x7C) {
                            hdrStage = 2
                        } else {
                            hdrStage = 0
                            zeroRun = if (bi == 0x00) 1 else 0
                        }
                    }
                    2 -> {
                        if (bi == 0x01) {
                            hdrStage = 3
                        } else {
                            hdrStage = 0
                            zeroRun = if (bi == 0x00) 1 else 0
                        }
                    }
                    3 -> {
                        if (bi == 0x19) {
                            rpuLen = 0
                            appendRpuByte(0x7C.toByte())
                            appendRpuByte(0x01.toByte())
                            appendRpuByte(0x19.toByte())
                            hdrStage = 4
                            zeroRun = 0
                        } else {
                            hdrStage = 0
                            zeroRun = if (bi == 0x00) 1 else 0
                        }
                    }
                    else -> {
                        hdrStage = 0
                        zeroRun = 0
                    }
                }
            }
            data.position = limit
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
                dvElDetected = true
                recordPmtMapping(streamType, "SKIP(el_hevc)")
                if (
                    KinoIsoEngine.isoDualTrackDvEnabled &&
                    KinoIsoEngine.dvP7ToP81Enabled &&
                    hasHardwareDolbyVisionDecoder() &&
                    KinoRustStreamEngine.isAvailable()
                ) {
                    return wrapSafe(PesReader(DvElRpuCollectorReader(dvRpuStore)))
                }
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
            // Guard standard AC-3/E-AC-3/DTS readers against Media3 Ac3Util syncframe OOB
            // (androidx/media#3511) on malformed Blu-ray PES packets.
            val baseAudio = wrapSafe(delegate.createPayloadReader(streamType, esInfo))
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
            if (bluRayIsoMode && streamType == TsExtractor.TS_STREAM_TYPE_H265) {
                return wrapDolbyVisionP81(base)
            }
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

        override fun packetStarted(pesTimeUs: Long, flags: Int) {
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

        override fun packetStarted(pesTimeUs: Long, flags: Int) {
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
                override fun consume(data: ParsableByteArray, flags: Int) {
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

        @Volatile
        private var cachedHwDvDecoder: Boolean? = null

        @JvmStatic
        fun hasHardwareDolbyVisionDecoder(): Boolean {
            cachedHwDvDecoder?.let { return it }
            val supported =
                try {
                    val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                    list.codecInfos.any { info ->
                        if (info.isEncoder) return@any false
                        val dvType =
                            info.supportedTypes.firstOrNull { t ->
                                t.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)
                            } ?: return@any false
                        val caps =
                            try {
                                info.getCapabilitiesForType(dvType)
                            } catch (_: Throwable) {
                                null
                            }
                        val profiles = caps?.profileLevels
                        if (profiles == null || profiles.isEmpty()) {
                            true
                        } else {
                            profiles.any { pl ->
                                pl.profile == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheSt ||
                                    pl.profile == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheStn ||
                                    pl.profile == MediaCodecInfo.CodecProfileLevel.DolbyVisionProfileDvheDtb
                            }
                        }
                    }
                } catch (_: Throwable) {
                    false
                }
            cachedHwDvDecoder = supported
            return supported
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
                override fun consume(data: ParsableByteArray, flags: Int) {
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
