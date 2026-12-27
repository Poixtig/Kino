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
import java.io.EOFException
import java.io.IOException
import java.util.Arrays
import kotlin.math.abs

/**
 * Seamless-branching TrueHD Atmos `input_timing` discontinuity repair filter (`androidx/media#3535`).
 *
 * On multi-segment seamless-branching UHD Blu-ray Remuxes (MKV / MP4), joining `.m2ts` segments
 * leaves backward or large jumps in the 16-bit TrueHD Access Unit `input_timing` clock (bytes 2..3)
 * even though the container PTS timeline is continuous. Android's Dolby MAT / IEC-61937 passthrough
 * packer faults at these seams, causing brief AVR audio dropouts or A/V drift.
 *
 * This filter intercepts `audio/true-hd` tracks, detects non-seek `input_timing` jumps at branch
 * seams, rebases `input_timing` onto a monotonic clock, and updates the 4-bit MLP/TrueHD header
 * parity nibble (high nibble of byte 0) via exact XOR delta so the parity invariant is preserved.
 */
internal object KinoTrueHdSeamRepairFilter {

    private const val MAX_SCRATCH_RETAIN_BYTES = 256 * 1024
    private const val SEAM_DISCONTINUITY_TICKS = 80 // ~1.67ms at 48 kHz
    private const val MAX_CONTINUOUS_PTS_GAP_US = 100_000L // 100ms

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
        val activeTracks = ArrayList<TrueHdTrackOutput>(2)
        return object : Extractor by inner {
            override fun init(output: ExtractorOutput) {
                activeTracks.clear()
                val wrappedOutput =
                    object : ExtractorOutput by output {
                        override fun track(id: Int, type: Int): TrackOutput {
                            val downstream = output.track(id, type)
                            if (type != C.TRACK_TYPE_AUDIO) return downstream
                            val wrapped = TrueHdTrackOutput(downstream)
                            activeTracks.add(wrapped)
                            return wrapped
                        }
                    }
                inner.init(wrappedOutput)
            }

            override fun seek(position: Long, timeUs: Long) {
                for (i in 0 until activeTracks.size) {
                    activeTracks[i].resetState()
                }
                inner.seek(position, timeUs)
            }
        }
    }

    /**
     * Patches the 16-bit big-endian `input_timing` at `buf[offset + 2 .. offset + 3]` and adjusts
     * the 4-bit MLP/TrueHD header parity nibble in the high 4 bits of `buf[offset]`.
     */
    internal fun patchInputTimingInPlace(buf: ByteArray, offset: Int, newTiming: Int) {
        val oldB0 = buf[offset].toInt() and 0xFF
        val oldB2 = buf[offset + 2].toInt() and 0xFF
        val oldB3 = buf[offset + 3].toInt() and 0xFF
        val newB2 = (newTiming ushr 8) and 0xFF
        val newB3 = newTiming and 0xFF
        if (oldB2 == newB2 && oldB3 == newB3) return

        val xorDelta = (oldB2 xor newB2) xor (oldB3 xor newB3)
        val nibbleDelta = ((xorDelta ushr 4) xor xorDelta) and 0x0F
        val newHighNibble = ((oldB0 ushr 4) xor nibbleDelta) and 0x0F
        buf[offset] = ((newHighNibble shl 4) or (oldB0 and 0x0F)).toByte()
        buf[offset + 2] = newB2.toByte()
        buf[offset + 3] = newB3.toByte()
    }

    private class TrueHdTrackOutput(
        private val downstream: TrackOutput,
    ) : TrackOutput by downstream {

        private var active: Boolean = false
        private var sampleBuf = ByteArray(0)
        private var bufPos: Int = 0
        private val scratch = ParsableByteArray()

        private var clockInitialized: Boolean = false
        private var expectedTiming: Int = 0
        private var timingOffset: Int = 0
        private var samplesPerAu: Int = 40 // 48 kHz default (40 samples = 0.833ms)
        private var lastPtsUs: Long = C.TIME_UNSET
        private var seamCount: Int = 0

        fun resetState() {
            bufPos = 0
            clockInitialized = false
            expectedTiming = 0
            timingOffset = 0
            lastPtsUs = C.TIME_UNSET
            if (sampleBuf.size > MAX_SCRATCH_RETAIN_BYTES) {
                sampleBuf = ByteArray(0)
            }
        }

        private fun ensureCapacity(extra: Int) {
            val needed = bufPos + extra
            if (needed <= sampleBuf.size) return
            val newCap = maxOf(needed, maxOf(8192, sampleBuf.size * 2))
            sampleBuf = Arrays.copyOf(sampleBuf, newCap)
        }

        override fun format(format: Format) {
            resetState()
            active = format.sampleMimeType == MimeTypes.AUDIO_TRUEHD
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
            if (!active || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                return downstream.sampleData(input, length, allowEndOfInput, sampleDataPart)
            }
            if (length <= 0) return 0
            ensureCapacity(length)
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
            if (!active || sampleDataPart != TrackOutput.SAMPLE_DATA_PART_MAIN) {
                downstream.sampleData(data, length, sampleDataPart)
                return
            }
            if (length <= 0) return
            ensureCapacity(length)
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
            if (!active || size <= 0 || bufPos == 0) {
                downstream.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                return
            }
            val sampleEnd = (bufPos - offset).coerceIn(0, bufPos)
            val sampleStart = (sampleEnd - size).coerceIn(0, sampleEnd)
            val sampleLen = sampleEnd - sampleStart

            if (sampleLen >= 4) {
                repairTrueHdAccessUnit(sampleBuf, sampleStart, sampleLen, timeUs)
            }

            scratch.reset(sampleBuf, sampleEnd)
            scratch.position = sampleStart
            downstream.sampleData(scratch, sampleLen)
            downstream.sampleMetadata(timeUs, flags, sampleLen, 0, cryptoData)

            if (offset > 0 && sampleEnd < bufPos) {
                val rem = bufPos - sampleEnd
                System.arraycopy(sampleBuf, sampleEnd, sampleBuf, 0, rem)
                bufPos = rem
            } else {
                bufPos = 0
            }
        }

        private fun repairTrueHdAccessUnit(buf: ByteArray, start: Int, len: Int, ptsUs: Long) {
            // Detect TrueHD Major Sync (0xF8 0x72 0x6F 0xBA) to read exact sample-rate tick stride
            if (len >= 9 &&
                (buf[start + 4].toInt() and 0xFF) == 0xF8 &&
                (buf[start + 5].toInt() and 0xFF) == 0x72 &&
                (buf[start + 6].toInt() and 0xFF) == 0x6F &&
                (buf[start + 7].toInt() and 0xFF) == 0xBA
            ) {
                val rateNibble = (buf[start + 8].toInt() ushr 4) and 0x0F
                samplesPerAu =
                    when (rateNibble and 0x03) {
                        0 -> 40 // 48 / 44.1 kHz
                        1 -> 80 // 96 / 88.2 kHz
                        2 -> 160 // 192 / 176.4 kHz
                        else -> 40
                    }
            }

            val rawTiming =
                ((buf[start + 2].toInt() and 0xFF) shl 8) or (buf[start + 3].toInt() and 0xFF)

            if (!clockInitialized) {
                clockInitialized = true
                timingOffset = 0
                expectedTiming = (rawTiming + samplesPerAu) and 0xFFFF
                lastPtsUs = ptsUs
                return
            }

            val ptsContinuous =
                ptsUs == C.TIME_UNSET ||
                    lastPtsUs == C.TIME_UNSET ||
                    abs(ptsUs - lastPtsUs) <= MAX_CONTINUOUS_PTS_GAP_US

            if (!ptsContinuous) {
                // Genuine timeline jump (e.g. chapter skip / discontinuity): re-anchor cleanly
                timingOffset = 0
                expectedTiming = (rawTiming + samplesPerAu) and 0xFFFF
                lastPtsUs = ptsUs
                return
            }

            val adjusted = (rawTiming + timingOffset) and 0xFFFF
            val signedDiff = ((adjusted - expectedTiming).toShort()).toInt()
            if (abs(signedDiff) > SEAM_DISCONTINUITY_TICKS) {
                timingOffset = (expectedTiming - rawTiming) and 0xFFFF
                seamCount++
                if (seamCount <= 8) {
                    AppLog.i(
                        "TrueHdSeam",
                        "Repaired TrueHD branch seam #$seamCount at pts=${ptsUs / 1000}ms (drift=${signedDiff} ticks)",
                    )
                }
            }

            val finalTiming = (rawTiming + timingOffset) and 0xFFFF
            if (timingOffset != 0) {
                patchInputTimingInPlace(buf, start, finalTiming)
            }
            expectedTiming = (finalTiming + samplesPerAu) and 0xFFFF
            lastPtsUs = ptsUs
        }
    }
}
