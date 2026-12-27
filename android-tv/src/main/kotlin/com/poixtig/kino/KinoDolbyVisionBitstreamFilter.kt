// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput
import com.poixtig.kino.media.KinoIsoEngine
import com.poixtig.kino.media.KinoRustStreamEngine
import java.io.EOFException
import java.io.IOException
import java.util.Arrays
import java.util.Locale

/**
 * Real-time Dolby Vision bitstream filter for MKV / MP4 / fMP4 containers in Media3.
 *
 * Inspired by quietvoid/dovi_tool, ExoplayerDoviConvert, and Just+ Player:
 * - For Dolby Vision Profile 7 (`dvhe.07.*` / `dvh1.07.*`) on devices with a hardware DV decoder
 *   and Rust `dolby_vision` engine available:
 *     1. Rewrites the declared codec string to Profile 8.1 (`dvhe.08.<level>`).
 *     2. Drops HEVC UNSPEC63 (type 63) Enhancement Layer NALUs.
 *     3. Converts HEVC UNSPEC62 (type 62) RPU NALUs via Rust `dolby_vision` (`ConversionMode::To81`,
 *        removing FEL luma/chroma mapping and NLQ while preserving MEL mapping).
 *     4. Strips conflicting HDR10+ (SMPTE ST 2094-40) ITU-T T.35 SEI NALUs that trigger black
 *        screens or flicker on dual-metadata (DV + HDR10+) TV decoders.
 * - For Profile 8 (`dvhe.08.*` / `dvh1.08.*`) tracks:
 *     - Strips only conflicting HDR10+ SEI NALUs when present (zero-copy fast path otherwise).
 * - For all non-Dolby-Vision tracks (SDR, HDR10, H.264, AV1, audio, subtitles):
 *     - Direct passthrough with zero buffering and zero allocations.
 */
internal object KinoDolbyVisionBitstreamFilter {

    private const val MODE_PASSTHROUGH = 0
    private const val MODE_STRIP_HDR10PLUS_ONLY = 1
    private const val MODE_P7_TO_P81_AND_STRIP_HDR10PLUS = 2

    private const val NAL_PREFIX_SEI = 39
    private const val NAL_DV_RPU = 62
    private const val NAL_DV_EL = 63

    private const val MAX_SCRATCH_RETAIN_BYTES = 4 * 1024 * 1024

    @JvmStatic
    fun wrapExtractors(extractors: Array<Extractor>): Array<Extractor> {
        if (extractors.isEmpty()) return extractors
        var changed = false
        val out =
            Array(extractors.size) { idx ->
                val ex = extractors[idx]
                if (shouldWrapExtractor(ex)) {
                    changed = true
                    wrapSingleExtractor(ex)
                } else {
                    ex
                }
            }
        return if (changed) out else extractors
    }

    private fun shouldWrapExtractor(extractor: Extractor): Boolean {
        val name = extractor.underlyingImplementation.javaClass.name
        return name.endsWith(".MatroskaExtractor") ||
            name.endsWith(".Mp4Extractor") ||
            name.endsWith(".FragmentedMp4Extractor")
    }

    private fun wrapSingleExtractor(inner: Extractor): Extractor {
        val activeTracks = ArrayList<DvFilteringTrackOutput>(2)
        return object : Extractor by inner {
            override fun init(output: ExtractorOutput) {
                activeTracks.clear()
                val wrappedOutput =
                    object : ExtractorOutput by output {
                        override fun track(id: Int, type: Int): TrackOutput {
                            val downstream = output.track(id, type)
                            if (type != C.TRACK_TYPE_VIDEO) return downstream
                            val filtered = DvFilteringTrackOutput(downstream)
                            activeTracks.add(filtered)
                            return filtered
                        }
                    }
                inner.init(wrappedOutput)
            }

            override fun seek(position: Long, timeUs: Long) {
                for (i in 0 until activeTracks.size) {
                    activeTracks[i].resetBuffer()
                }
                inner.seek(position, timeUs)
            }
        }
    }

    internal fun rewriteP7CodecToP81(codecs: String?): String {
        val raw = codecs?.trim().orEmpty()
        if (raw.isEmpty()) return "dvhe.08.06"
        val lower = raw.lowercase(Locale.US)
        val dotParts = lower.split('.')
        val level = if (dotParts.size >= 3 && dotParts[2].isNotEmpty()) dotParts[2] else "06"
        val prefix = if (lower.startsWith("dvh1.")) "dvh1" else "dvhe"
        return "$prefix.08.$level"
    }

    internal fun isProfile7Codec(codecs: String?): Boolean {
        val lower = codecs?.trim()?.lowercase(Locale.US) ?: return false
        return lower.startsWith("dvhe.07") || lower.startsWith("dvh1.07")
    }

    internal fun isProfile8Codec(codecs: String?): Boolean {
        val lower = codecs?.trim()?.lowercase(Locale.US) ?: return false
        return lower.startsWith("dvhe.08") || lower.startsWith("dvh1.08")
    }

    /**
     * Returns true if the given HEVC NALU (starting at the 2-byte NAL header, without start code)
     * is an HDR10+ (SMPTE ST 2094-40) ITU-T T.35 Prefix SEI message (`0xB5 0x00 0x3C 0x00 0x01 0x04`).
     */
    internal fun isHdr10PlusSeiNalu(buf: ByteArray, offset: Int, length: Int): Boolean {
        if (length < 10) return false
        val nalType = (buf[offset].toInt() and 0x7E) ushr 1
        if (nalType != NAL_PREFIX_SEI) return false
        // Skip 2-byte HEVC NAL header; check SEI payloadType == 4 (user_data_registered_itu_t_t35)
        var p = offset + 2
        val end = offset + length
        if (p >= end || (buf[p].toInt() and 0xFF) != 4) return false
        p++
        // Skip variable-length payloadSize (0xFF bytes followed by final byte)
        var payloadSize = 0
        while (p < end) {
            val v = buf[p++].toInt() and 0xFF
            payloadSize += v
            if (v != 0xFF) break
        }
        if (payloadSize < 6 || p + 6 > end) return false
        // Country code 0xB5, provider 0x00 0x3C, provider_oriented 0x00 0x01, app_id 0x04
        return (buf[p].toInt() and 0xFF) == 0xB5 &&
            (buf[p + 1].toInt() and 0xFF) == 0x00 &&
            (buf[p + 2].toInt() and 0xFF) == 0x3C &&
            (buf[p + 3].toInt() and 0xFF) == 0x00 &&
            (buf[p + 4].toInt() and 0xFF) == 0x01 &&
            (buf[p + 5].toInt() and 0xFF) == 0x04
    }

    private class DvFilteringTrackOutput(
        private val downstream: TrackOutput,
    ) : TrackOutput by downstream {

        private var filterMode: Int = MODE_PASSTHROUGH
        private var sampleBuf = ByteArray(0)
        private var bufPos: Int = 0
        private var outBuf = ByteArray(0)
        private val scratch = ParsableByteArray()

        fun resetBuffer() {
            bufPos = 0
            if (sampleBuf.size > MAX_SCRATCH_RETAIN_BYTES) {
                sampleBuf = ByteArray(0)
            }
            if (outBuf.size > MAX_SCRATCH_RETAIN_BYTES) {
                outBuf = ByteArray(0)
            }
        }

        private fun ensureSampleCapacity(extra: Int) {
            val needed = bufPos + extra
            if (needed <= sampleBuf.size) return
            val newCap = maxOf(needed, maxOf(65536, sampleBuf.size * 2))
            sampleBuf = Arrays.copyOf(sampleBuf, newCap)
        }

        private fun ensureOutCapacity(needed: Int) {
            if (needed <= outBuf.size) return
            val newCap = maxOf(needed, maxOf(65536, outBuf.size * 2))
            outBuf = Arrays.copyOf(outBuf, newCap)
        }

        override fun format(format: Format) {
            resetBuffer()
            if (
                KinoIsoEngine.dvP7ToP81Enabled &&
                format.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
            ) {
                if (
                    isProfile7Codec(format.codecs) &&
                    BluRayTsPayloadReaderFactory.hasHardwareDolbyVisionDecoder() &&
                    KinoRustStreamEngine.isAvailable()
                ) {
                    val newCodecs = rewriteP7CodecToP81(format.codecs)
                    filterMode = MODE_P7_TO_P81_AND_STRIP_HDR10PLUS
                    AppLog.i("MkvDv", "Rewriting DV Profile 7 (${format.codecs}) -> Profile 8.1 ($newCodecs, libdovi)")
                    downstream.format(
                        format
                            .buildUpon()
                            .setCodecs(newCodecs)
                            .build(),
                    )
                    return
                }
                if (isProfile8Codec(format.codecs)) {
                    filterMode = MODE_STRIP_HDR10PLUS_ONLY
                    downstream.format(format)
                    return
                }
            }
            filterMode = MODE_PASSTHROUGH
            downstream.format(format)
        }

        @Throws(IOException::class)
        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
        ): Int = sampleData(input, length, allowEndOfInput, TrackOutput.SAMPLE_DATA_PART_MAIN)

        @Throws(IOException::class)
        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int,
        ): Int {
            if (filterMode == MODE_PASSTHROUGH || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                return downstream.sampleData(input, length, allowEndOfInput, sampleDataPart)
            }
            if (length <= 0) return 0
            ensureSampleCapacity(length)
            val read = input.read(sampleBuf, bufPos, length)
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException()
            }
            if (read > 0) {
                bufPos += read
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int) {
            sampleData(data, length, TrackOutput.SAMPLE_DATA_PART_MAIN)
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            if (filterMode == MODE_PASSTHROUGH || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                downstream.sampleData(data, length, sampleDataPart)
                return
            }
            if (length <= 0) return
            ensureSampleCapacity(length)
            data.readBytes(sampleBuf, bufPos, length)
            bufPos += length
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?,
        ) {
            if (filterMode == MODE_PASSTHROUGH || size <= 0 || bufPos == 0) {
                downstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                return
            }
            val sampleEnd = (bufPos - offset).coerceIn(0, bufPos)
            val sampleStart = (sampleEnd - size).coerceIn(0, sampleEnd)
            val sampleLen = sampleEnd - sampleStart
            if (sampleLen <= 0) {
                bufPos = 0
                downstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                return
            }

            val filteredLen = filterSample(sampleBuf, sampleStart, sampleLen, filterMode)
            if (filteredLen < 0) {
                // Fast path: unchanged sample, forward slice directly without extra copy
                scratch.reset(sampleBuf, sampleEnd)
                scratch.position = sampleStart
                downstream.sampleData(scratch, sampleLen)
                downstream.sampleMetadata(timeUs, flags, sampleLen, 0, cryptoData)
            } else {
                scratch.reset(outBuf, filteredLen)
                downstream.sampleData(scratch, filteredLen)
                downstream.sampleMetadata(timeUs, flags, filteredLen, 0, cryptoData)
            }

            // Preserve any trailing bytes belonging to the next sample (when offset > 0)
            if (offset > 0 && sampleEnd < bufPos) {
                val rem = bufPos - sampleEnd
                System.arraycopy(sampleBuf, sampleEnd, sampleBuf, 0, rem)
                bufPos = rem
            } else {
                bufPos = 0
            }
        }

        /**
         * Filters one HEVC Access Unit (auto-detecting Annex-B vs 4-byte length-prefixed framing).
         * Returns `-1` when no bytes were modified (zero-copy passthrough fast path), or the
         * written byte length in [outBuf].
         */
        private fun filterSample(
            src: ByteArray,
            start: Int,
            len: Int,
            mode: Int,
        ): Int {
            if (len < 6) return -1
            val isAnnexB =
                (src[start].toInt() == 0 && src[start + 1].toInt() == 0 && src[start + 2].toInt() == 0 && src[start + 3].toInt() == 1) ||
                    (src[start].toInt() == 0 && src[start + 1].toInt() == 0 && src[start + 2].toInt() == 1)
            return if (isAnnexB) {
                filterAnnexB(src, start, len, mode)
            } else {
                filterLengthPrefixed(src, start, len, mode)
            }
        }

        private fun filterAnnexB(src: ByteArray, start: Int, len: Int, mode: Int): Int {
            val end = start + len
            val convertP7 = mode == MODE_P7_TO_P81_AND_STRIP_HDR10PLUS
            var modified = false
            var outPos = 0
            var pos = start

            while (pos < end) {
                val scLen = startCodeLenAt(src, pos, end)
                if (scLen == 0) {
                    // Unexpected leading bytes before first start code; abort filter cleanly
                    return -1
                }
                val nalStart = pos + scLen
                val nextSc = findNextStartCode(src, nalStart, end)
                val nalLen = nextSc - nalStart
                if (nalLen >= 2) {
                    val nalType = (src[nalStart].toInt() and 0x7E) ushr 1
                    val dropEl = convertP7 && nalType == NAL_DV_EL
                    val dropHdr10Plus = nalType == NAL_PREFIX_SEI && isHdr10PlusSeiNalu(src, nalStart, nalLen)
                    val convertRpu = convertP7 && nalType == NAL_DV_RPU

                    if (dropEl || dropHdr10Plus || convertRpu) {
                        if (!modified) {
                            modified = true
                            val prefixLen = pos - start
                            ensureOutCapacity(len + 64)
                            if (prefixLen > 0) {
                                System.arraycopy(src, start, outBuf, 0, prefixLen)
                            }
                            outPos = prefixLen
                        }
                        if (convertRpu) {
                            val rawRpu = Arrays.copyOfRange(src, nalStart, nextSc)
                            val converted = KinoRustStreamEngine.convertDvRpuP7ToP81(rawRpu)
                            val emit = converted ?: rawRpu
                            ensureOutCapacity(outPos + 4 + emit.size)
                            outBuf[outPos++] = 0x00
                            outBuf[outPos++] = 0x00
                            outBuf[outPos++] = 0x00
                            outBuf[outPos++] = 0x01
                            System.arraycopy(emit, 0, outBuf, outPos, emit.size)
                            outPos += emit.size
                        }
                        pos = nextSc
                        continue
                    }
                }
                if (modified) {
                    val unitLen = nextSc - pos
                    ensureOutCapacity(outPos + unitLen)
                    System.arraycopy(src, pos, outBuf, outPos, unitLen)
                    outPos += unitLen
                }
                pos = nextSc
            }
            return if (modified) outPos else -1
        }

        private fun filterLengthPrefixed(src: ByteArray, start: Int, len: Int, mode: Int): Int {
            val end = start + len
            // Validate 4-byte length-prefixed framing first so we never corrupt malformed samples
            var probe = start
            while (probe < end) {
                if (probe + 4 > end) return -1
                val nalLen =
                    ((src[probe].toInt() and 0xFF) shl 24) or
                        ((src[probe + 1].toInt() and 0xFF) shl 16) or
                        ((src[probe + 2].toInt() and 0xFF) shl 8) or
                        (src[probe + 3].toInt() and 0xFF)
                if (nalLen <= 0 || probe + 4 + nalLen > end) return -1
                probe += 4 + nalLen
            }

            val convertP7 = mode == MODE_P7_TO_P81_AND_STRIP_HDR10PLUS
            var modified = false
            var outPos = 0
            var pos = start

            while (pos < end) {
                val nalLen =
                    ((src[pos].toInt() and 0xFF) shl 24) or
                        ((src[pos + 1].toInt() and 0xFF) shl 16) or
                        ((src[pos + 2].toInt() and 0xFF) shl 8) or
                        (src[pos + 3].toInt() and 0xFF)
                val nalStart = pos + 4
                val nalEnd = nalStart + nalLen
                if (nalLen >= 2) {
                    val nalType = (src[nalStart].toInt() and 0x7E) ushr 1
                    val dropEl = convertP7 && nalType == NAL_DV_EL
                    val dropHdr10Plus = nalType == NAL_PREFIX_SEI && isHdr10PlusSeiNalu(src, nalStart, nalLen)
                    val convertRpu = convertP7 && nalType == NAL_DV_RPU

                    if (dropEl || dropHdr10Plus || convertRpu) {
                        if (!modified) {
                            modified = true
                            val prefixLen = pos - start
                            ensureOutCapacity(len + 64)
                            if (prefixLen > 0) {
                                System.arraycopy(src, start, outBuf, 0, prefixLen)
                            }
                            outPos = prefixLen
                        }
                        if (convertRpu) {
                            val rawRpu = Arrays.copyOfRange(src, nalStart, nalEnd)
                            val converted = KinoRustStreamEngine.convertDvRpuP7ToP81(rawRpu)
                            val emit = converted ?: rawRpu
                            val emitLen = emit.size
                            ensureOutCapacity(outPos + 4 + emitLen)
                            outBuf[outPos++] = ((emitLen ushr 24) and 0xFF).toByte()
                            outBuf[outPos++] = ((emitLen ushr 16) and 0xFF).toByte()
                            outBuf[outPos++] = ((emitLen ushr 8) and 0xFF).toByte()
                            outBuf[outPos++] = (emitLen and 0xFF).toByte()
                            System.arraycopy(emit, 0, outBuf, outPos, emitLen)
                            outPos += emitLen
                        }
                        pos = nalEnd
                        continue
                    }
                }
                if (modified) {
                    val unitLen = 4 + nalLen
                    ensureOutCapacity(outPos + unitLen)
                    System.arraycopy(src, pos, outBuf, outPos, unitLen)
                    outPos += unitLen
                }
                pos = nalEnd
            }
            return if (modified) outPos else -1
        }

        private fun startCodeLenAt(src: ByteArray, pos: Int, end: Int): Int {
            if (pos + 4 <= end &&
                src[pos].toInt() == 0 &&
                src[pos + 1].toInt() == 0 &&
                src[pos + 2].toInt() == 0 &&
                src[pos + 3].toInt() == 1
            ) {
                return 4
            }
            if (pos + 3 <= end &&
                src[pos].toInt() == 0 &&
                src[pos + 1].toInt() == 0 &&
                src[pos + 2].toInt() == 1
            ) {
                return 3
            }
            return 0
        }

        private fun findNextStartCode(src: ByteArray, from: Int, end: Int): Int {
            var i = from
            val limit = end - 3
            while (i <= limit) {
                if (src[i].toInt() == 0 && src[i + 1].toInt() == 0) {
                    if (src[i + 2].toInt() == 1) return i
                    if (i + 3 < end && src[i + 2].toInt() == 0 && src[i + 3].toInt() == 1) return i
                }
                i++
            }
            return end
        }
    }
}
