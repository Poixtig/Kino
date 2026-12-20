// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlin.math.min

/**
 * Fault-tolerant JNI bridge to the Rust ISO/M2TS hot-path primitives in `libkino_stream_core.so`
 * (`native/kino-stream-core/src/iso_ts.rs`).
 *
 * Safety invariants:
 * - Lazy `System.loadLibrary("kino_stream_core")` wrapped in `try/catch (Throwable)`; when running
 *   on a host JVM (unit tests) or if the native library is unavailable, every entry point falls
 *   back transparently to the identical pure-Kotlin implementation.
 * - Every Rust JNI export is guarded by `catch_unwind` and bounds-checked before reading/writing
 *   Java byte arrays.
 */
object KinoIsoNativeBridge {
    private const val LIB_NAME = "kino_stream_core"
    private const val M2TS_PACKET_SIZE = 192
    private const val TS_PACKET_SIZE = 188
    private const val TS_DV_EL_PID = 0x1015

    @Volatile private var loadAttempted = false
    @Volatile private var nativeLoaded = false

    @JvmStatic
    private external fun nativeStripBdav192To188(
        rawBuf: ByteArray,
        rawLen: Int,
        outBuf: ByteArray,
        shift90k: Long,
    ): Int

    @JvmStatic
    private external fun nativeFindBdav192SyncOffset(
        buf: ByteArray,
        len: Int,
        maxScanBytes: Int,
    ): Int

    @JvmStatic
    private external fun nativeScanTsPatPmtAndCodec(
        buf: ByteArray,
        len: Int,
        isBdav192: Boolean,
        syncOffset: Int,
    ): String?

    @JvmStatic
    private external fun nativeParseMplsJson(buf: ByteArray): String?

    @JvmStatic
    private external fun nativeParseClpiProgramInfoJson(buf: ByteArray): String?

    @JvmStatic
    private external fun nativeParseClpiEpMap(buf: ByteArray): LongArray?

    @JvmStatic
    private external fun nativeParseUdfFidDirJson(buf: ByteArray): String?

    @JvmStatic
    private external fun nativeParseUdfFileEntryJson(
        sec: ByteArray,
        partStart: Long,
        metaPartIdx: Int,
        isDir: Boolean,
        usePhysical: Boolean,
    ): String?

    @JvmStatic
    private external fun nativeParseUdfAdContJson(
        sec: ByteArray,
        adType: Int,
        partStart: Long,
        metaPartIdx: Int,
        isDir: Boolean,
        usePhysical: Boolean,
    ): String?

    @JvmStatic
    private external fun nativeParseIso9660DirJson(buf: ByteArray, len: Int): String?

    @Synchronized
    private fun ensureNativeLoaded(): Boolean {
        if (nativeLoaded) return true
        if (loadAttempted) return false
        loadAttempted = true
        nativeLoaded = try {
            System.loadLibrary(LIB_NAME)
            true
        } catch (_: Throwable) {
            false
        }
        return nativeLoaded
    }

    @JvmStatic
    fun isNativeAvailable(): Boolean = ensureNativeLoaded()

    @JvmStatic
    fun parseMplsJson(buf: ByteArray): String? {
        if (buf.size < 58 || !ensureNativeLoaded()) return null
        return try {
            nativeParseMplsJson(buf)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseClpiProgramInfoJson(buf: ByteArray): String? {
        if (buf.size < 40 || !ensureNativeLoaded()) return null
        return try {
            nativeParseClpiProgramInfoJson(buf)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseClpiEpMapFlat(buf: ByteArray): LongArray? {
        if (buf.size < 40 || !ensureNativeLoaded()) return null
        return try {
            nativeParseClpiEpMap(buf)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseUdfFidDirJson(buf: ByteArray): String? {
        if (buf.size < 38 || !ensureNativeLoaded()) return null
        return try {
            nativeParseUdfFidDirJson(buf)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseUdfFileEntryJson(
        sec: ByteArray,
        partStart: Long,
        metaPartIdx: Int,
        isDir: Boolean,
        usePhysical: Boolean,
    ): String? {
        if (sec.size < 176 || partStart < 0L || !ensureNativeLoaded()) return null
        return try {
            nativeParseUdfFileEntryJson(sec, partStart, metaPartIdx, isDir, usePhysical)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseUdfAdContJson(
        sec: ByteArray,
        adType: Int,
        partStart: Long,
        metaPartIdx: Int,
        isDir: Boolean,
        usePhysical: Boolean,
    ): String? {
        if (sec.size < 24 || partStart < 0L || !ensureNativeLoaded()) return null
        return try {
            nativeParseUdfAdContJson(sec, adType, partStart, metaPartIdx, isDir, usePhysical)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun parseIso9660DirJson(buf: ByteArray, len: Int): String? {
        val clamped = min(len, buf.size)
        if (clamped < 34 || !ensureNativeLoaded()) return null
        return try {
            nativeParseIso9660DirJson(buf, clamped)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun crc32Mpeg2(data: ByteArray, offset: Int, length: Int): Int {
        var crc = -1 // 0xFFFFFFFF
        val end = min(data.size, offset + length)
        for (i in offset until end) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 24)
            for (bit in 0 until 8) {
                crc = if ((crc and Int.MIN_VALUE) != 0) {
                    (crc shl 1) xor 0x04C11DB7
                } else {
                    crc shl 1
                }
            }
        }
        return crc
    }

    @JvmStatic
    fun repairPsiCrc32IfNeeded(buf: ByteArray, pktOff: Int): Boolean {
        if (pktOff < 0 || pktOff + TS_PACKET_SIZE > buf.size) return false
        if ((buf[pktOff].toInt() and 0xFF) != 0x47) return false
        if ((buf[pktOff + 1].toInt() and 0x40) == 0) return false
        val pid = ((buf[pktOff + 1].toInt() and 0x1F) shl 8) or (buf[pktOff + 2].toInt() and 0xFF)
        val expectedTableId = when (pid) {
            0x0000 -> 0x00
            0x0100 -> 0x02
            else -> return false
        }
        if (((buf[pktOff + 3].toInt() ushr 6) and 0x03) != 0) return false
        val afc = (buf[pktOff + 3].toInt() ushr 4) and 0x03
        if ((afc and 0x01) == 0) return false
        var off = pktOff + 4
        if ((afc and 0x02) != 0) {
            if (off >= pktOff + TS_PACKET_SIZE) return false
            val afLen = buf[off].toInt() and 0xFF
            off += 1 + afLen
        }
        if (off >= pktOff + TS_PACKET_SIZE) return false
        val ptr = buf[off].toInt() and 0xFF
        off += 1 + ptr
        if (off + 12 > pktOff + TS_PACKET_SIZE || (buf[off].toInt() and 0xFF) != expectedTableId) {
            return false
        }
        if ((buf[off + 1].toInt() and 0x80) == 0) return false
        val secLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
        val totalLen = 3 + secLen
        if (secLen < 9 || off + totalLen > pktOff + TS_PACKET_SIZE) return false
        if (crc32Mpeg2(buf, off, totalLen) == 0) return false
        val crc = crc32Mpeg2(buf, off, totalLen - 4)
        val crcOff = off + totalLen - 4
        buf[crcOff] = ((crc ushr 24) and 0xFF).toByte()
        buf[crcOff + 1] = ((crc ushr 16) and 0xFF).toByte()
        buf[crcOff + 2] = ((crc ushr 8) and 0xFF).toByte()
        buf[crcOff + 3] = (crc and 0xFF).toByte()
        return true
    }

    @JvmStatic
    fun buildSynthesizedPatPacket(pmtPid: Int = 0x0100): ByteArray {
        val pkt = ByteArray(TS_PACKET_SIZE) { 0xFF.toByte() }
        pkt[0] = 0x47
        pkt[1] = 0x40 // PUSI=1, PID=0x0000
        pkt[2] = 0x00
        pkt[3] = 0x10 // payload only, cc=0
        pkt[4] = 0x00 // pointer_field=0
        // PAT section: table_id=0x00, sec_len=13 (5 hdr + 4 prog entry + 4 CRC)
        pkt[5] = 0x00
        pkt[6] = 0xB0.toByte()
        pkt[7] = 13
        pkt[8] = 0x00
        pkt[9] = 0x01 // transport_stream_id=1
        pkt[10] = 0xC1.toByte() // version=0, current_next=1
        pkt[11] = 0x00 // section_number=0
        pkt[12] = 0x00 // last_section_number=0
        pkt[13] = 0x00
        pkt[14] = 0x01 // program_number=1
        pkt[15] = (0xE0 or ((pmtPid ushr 8) and 0x1F)).toByte()
        pkt[16] = (pmtPid and 0xFF).toByte()
        val crc = crc32Mpeg2(pkt, 5, 12)
        pkt[17] = ((crc ushr 24) and 0xFF).toByte()
        pkt[18] = ((crc ushr 16) and 0xFF).toByte()
        pkt[19] = ((crc ushr 8) and 0xFF).toByte()
        pkt[20] = (crc and 0xFF).toByte()
        return pkt
    }

    /**
     * Strips 4-byte BDAV arrival timestamps from full 192-byte M2TS packets in [rawBuf] (up to
     * [rawLen] bytes) into [outBuf], nullifying UHD Blu-ray Dolby Vision Enhancement Layer packets
     * (PID 0x1015) to MPEG-TS Null Packets (PID 0x1FFF) and optionally rebasing 90 kHz PCR/PTS/DTS
     * timestamps by [shift90k]. Returns the number of full 192-byte packets processed.
     */
    @JvmStatic
    fun stripBdav192To188(
        rawBuf: ByteArray,
        rawLen: Int,
        outBuf: ByteArray,
        shift90k: Long,
    ): Int {
        val clampedRaw = min(rawLen, rawBuf.size)
        val fullPkts = min(clampedRaw / M2TS_PACKET_SIZE, outBuf.size / TS_PACKET_SIZE)
        if (fullPkts <= 0) return 0
        if (ensureNativeLoaded()) {
            val done = try {
                nativeStripBdav192To188(rawBuf, clampedRaw, outBuf, shift90k)
            } catch (_: Throwable) {
                -1
            }
            if (done >= 0) return done
        }
        for (i in 0 until fullPkts) {
            val srcOff = i * M2TS_PACKET_SIZE + 4
            val dstOff = i * TS_PACKET_SIZE
            System.arraycopy(rawBuf, srcOff, outBuf, dstOff, TS_PACKET_SIZE)
            if ((outBuf[dstOff].toInt() and 0xFF) == 0x47) {
                val pid =
                    ((outBuf[dstOff + 1].toInt() and 0x1F) shl 8) or
                        (outBuf[dstOff + 2].toInt() and 0xFF)
                if (pid == TS_DV_EL_PID) {
                    outBuf[dstOff + 1] = 0x1F.toByte()
                    outBuf[dstOff + 2] = 0xFF.toByte()
                    outBuf[dstOff + 3] = 0x10.toByte()
                } else {
                    if (pid == 0x0000 || pid == 0x0100) {
                        repairPsiCrc32IfNeeded(outBuf, dstOff)
                    }
                    if (shift90k != 0L) {
                        KinoBlurayMetadataParser.shiftTsPacket(outBuf, dstOff, shift90k)
                    }
                }
            }
        }
        return fullPkts
    }

    /**
     * Scans [buf] (up to [len] bytes, capped by [maxScanBytes]) for 3 consecutive 192-byte BDAV
     * packets with 0x47 sync bytes at `off + 4`, `off + 4 + 192`, `off + 4 + 384`.
     * Returns the byte offset (`>= 0`) on match or `-1` if not found.
     */
    @JvmStatic
    fun findBdav192SyncOffset(buf: ByteArray, len: Int, maxScanBytes: Int): Int {
        val clampedLen = min(len, buf.size)
        if (clampedLen < M2TS_PACKET_SIZE * 2 + 5 || maxScanBytes < 0) return -1
        if (ensureNativeLoaded()) {
            val off = try {
                nativeFindBdav192SyncOffset(buf, clampedLen, maxScanBytes)
            } catch (_: Throwable) {
                -2
            }
            if (off >= -1) return off
        }
        val limit = min(maxScanBytes, clampedLen - M2TS_PACKET_SIZE * 2 - 5)
        if (limit < 0) return -1
        for (off in 0..limit) {
            if ((buf[off + 4].toInt() and 0xFF) == 0x47 &&
                (buf[off + 4 + M2TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
                (buf[off + 4 + M2TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
            ) {
                return off
            }
        }
        return -1
    }

    /**
     * Scans an initial M2TS/TS buffer for PAT (PID 0x0000) -> PMT -> video elementary stream types,
     * plus BDAV AACS (`copy_permission_indicator != 0`) and TS scrambling diagnostics.
     */
    @JvmStatic
    fun scanTsPatPmtAndCodec(
        buf: ByteArray,
        len: Int,
        isBdav192: Boolean,
        syncOffset: Int,
        onEncryptionDetected: ((aacsPackets: Int, scrambledPackets: Int, pmtPid: Int) -> Unit)? = null,
    ): KinoIsoEngine.TsCodecScan {
        val clampedLen = min(len, buf.size)
        val stride = if (isBdav192) M2TS_PACKET_SIZE else TS_PACKET_SIZE
        if (syncOffset < 0 || clampedLen < syncOffset + stride) {
            return KinoIsoEngine.TsCodecScan("NO_PMT", false, -1)
        }
        if (ensureNativeLoaded()) {
            val wire = try {
                nativeScanTsPatPmtAndCodec(buf, clampedLen, isBdav192, syncOffset)
            } catch (_: Throwable) {
                null
            }
            if (wire != null) {
                val parts = wire.split('|')
                if (parts.size >= 5) {
                    val summary = parts[0]
                    val preferMpv = parts[1] == "1"
                    val pmtPid = parts[2].toIntOrNull() ?: -1
                    val aacsCount = parts[3].toIntOrNull() ?: 0
                    val scrambledCount = parts[4].toIntOrNull() ?: 0
                    if (aacsCount >= 4 || scrambledCount >= 4) {
                        onEncryptionDetected?.invoke(aacsCount, scrambledCount, pmtPid)
                    }
                    return KinoIsoEngine.TsCodecScan(summary, preferMpv, pmtPid)
                }
            }
        }
        return scanTsPatPmtAndCodecKotlin(buf, clampedLen, isBdav192, syncOffset, onEncryptionDetected)
    }

    private fun scanTsPatPmtAndCodecKotlin(
        buf: ByteArray,
        len: Int,
        isBdav192: Boolean,
        syncOffset: Int,
        onEncryptionDetected: ((aacsPackets: Int, scrambledPackets: Int, pmtPid: Int) -> Unit)?,
    ): KinoIsoEngine.TsCodecScan {
        val stride = if (isBdav192) M2TS_PACKET_SIZE else TS_PACKET_SIZE
        val tsLead = if (isBdav192) 4 else 0
        val pmtPids = LinkedHashSet<Int>()
        var aacsFlaggedPackets = 0
        var scrambledPackets = 0
        var pos = syncOffset
        while (pos + stride <= len) {
            val pkt = pos + tsLead
            if ((buf[pkt].toInt() and 0xFF) == 0x47) {
                val pusi = (buf[pkt + 1].toInt() and 0x40) != 0
                val pid = ((buf[pkt + 1].toInt() and 0x1F) shl 8) or (buf[pkt + 2].toInt() and 0xFF)
                if (pid != 0x1FFF) {
                    if (isBdav192 && ((buf[pos].toInt() ushr 6) and 0x03) != 0) {
                        aacsFlaggedPackets++
                    }
                    if (((buf[pkt + 3].toInt() ushr 6) and 0x03) != 0) {
                        scrambledPackets++
                    }
                }
                if (pid == 0x0000 && pusi) {
                    val afc = (buf[pkt + 3].toInt() ushr 4) and 0x03
                    if ((afc and 0x01) != 0) {
                        var off = pkt + 4
                        if ((afc and 0x02) != 0 && off < pkt + TS_PACKET_SIZE) {
                            val afLen = buf[off].toInt() and 0xFF
                            off += 1 + afLen
                        }
                        if (off < pkt + TS_PACKET_SIZE) {
                            val ptr = buf[off].toInt() and 0xFF
                            off += 1 + ptr
                            if (off + 8 <= pkt + TS_PACKET_SIZE && (buf[off].toInt() and 0xFF) == 0x00) {
                                val secLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
                                val secEnd = min(pkt + TS_PACKET_SIZE, off + 3 + secLen - 4)
                                var entry = off + 8
                                while (entry + 4 <= secEnd) {
                                    val progNum = ((buf[entry].toInt() and 0xFF) shl 8) or (buf[entry + 1].toInt() and 0xFF)
                                    val pmtPid = ((buf[entry + 2].toInt() and 0x1F) shl 8) or (buf[entry + 3].toInt() and 0xFF)
                                    if (progNum != 0 && pmtPid != 0) {
                                        pmtPids.add(pmtPid)
                                    }
                                    entry += 4
                                }
                            }
                        }
                    }
                }
            }
            pos += stride
        }
        if (pmtPids.isEmpty()) {
            pmtPids.add(0x0100)
        }
        val videoCodecs = LinkedHashSet<String>()
        var foundPmtPid = -1
        pos = syncOffset
        while (pos + stride <= len) {
            val pkt = pos + tsLead
            if ((buf[pkt].toInt() and 0xFF) == 0x47) {
                val pusi = (buf[pkt + 1].toInt() and 0x40) != 0
                val pid = ((buf[pkt + 1].toInt() and 0x1F) shl 8) or (buf[pkt + 2].toInt() and 0xFF)
                if (pid in pmtPids && pusi) {
                    val afc = (buf[pkt + 3].toInt() ushr 4) and 0x03
                    if ((afc and 0x01) != 0) {
                        var off = pkt + 4
                        if ((afc and 0x02) != 0 && off < pkt + TS_PACKET_SIZE) {
                            val afLen = buf[off].toInt() and 0xFF
                            off += 1 + afLen
                        }
                        if (off < pkt + TS_PACKET_SIZE) {
                            val ptr = buf[off].toInt() and 0xFF
                            off += 1 + ptr
                            if (off + 12 <= pkt + TS_PACKET_SIZE && (buf[off].toInt() and 0xFF) == 0x02) {
                                foundPmtPid = pid
                                val secLen = ((buf[off + 1].toInt() and 0x0F) shl 8) or (buf[off + 2].toInt() and 0xFF)
                                val progInfoLen = ((buf[off + 10].toInt() and 0x0F) shl 8) or (buf[off + 11].toInt() and 0xFF)
                                val secEnd = min(pkt + TS_PACKET_SIZE, off + 3 + secLen - 4)
                                var es = off + 12 + progInfoLen
                                while (es + 5 <= secEnd) {
                                    val streamType = buf[es].toInt() and 0xFF
                                    val esInfoLen = ((buf[es + 3].toInt() and 0x0F) shl 8) or (buf[es + 4].toInt() and 0xFF)
                                    when (streamType) {
                                        0x1B -> videoCodecs.add("H264")
                                        0x24 -> videoCodecs.add("HEVC")
                                        0xEA -> videoCodecs.add("VC1")
                                        0x02 -> videoCodecs.add("MPEG2")
                                        0x01 -> videoCodecs.add("MPEG1")
                                        0x20 -> videoCodecs.add("MVC")
                                    }
                                    es += 5 + esInfoLen
                                }
                                if (videoCodecs.isNotEmpty()) break
                            }
                        }
                    }
                }
            }
            pos += stride
        }
        val encSuffix = when {
            aacsFlaggedPackets >= 4 -> "/AACS"
            scrambledPackets >= 4 -> "/ENC"
            else -> ""
        }
        if (encSuffix.isNotEmpty()) {
            onEncryptionDetected?.invoke(aacsFlaggedPackets, scrambledPackets, foundPmtPid)
        }
        if (foundPmtPid < 0) {
            return KinoIsoEngine.TsCodecScan("NO_PMT$encSuffix", false, -1)
        }
        if (videoCodecs.isEmpty()) {
            return KinoIsoEngine.TsCodecScan("NO_VIDEO$encSuffix", false, foundPmtPid)
        }
        val summary = videoCodecs.joinToString("+") + encSuffix
        val hasExoSupported = ("H264" in videoCodecs) || ("HEVC" in videoCodecs) || ("MPEG2" in videoCodecs)
        val preferMpv = !hasExoSupported && ("VC1" in videoCodecs || "MVC" in videoCodecs)
        return KinoIsoEngine.TsCodecScan(summary, preferMpv, foundPmtPid)
    }
}
