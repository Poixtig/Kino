// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * UDF 2.50/2.60 and ISO-9660 virtual filesystem parsers, extent readers, and binary little/big
 * endian helpers extracted from [KinoIsoEngine].
 *
 * Stateless binary descriptor parsing delegates to Rust (`KinoIsoNativeBridge`) when available and
 * falls back transparently to identical pure-Kotlin implementations.
 */
internal const val ISO_SECTOR_SIZE = 2048

internal interface IsoFs {
    @Throws(IOException::class)
    fun listDir(path: String): List<FsEntry>?

    @Throws(IOException::class)
    fun readFile(entry: FsEntry): ByteArray
}

internal data class Extent(val isoOffset: Long, val length: Long, val inMetaPartition: Boolean = false)

internal class FsEntry(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val extents: List<Extent>,
    val inlineData: ByteArray?,
    val udfIcbBlock: Int
)

internal fun u16le(b: ByteArray, o: Int): Int =
    (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

internal fun u32le(b: ByteArray, o: Int): Long =
    (b[o].toLong() and 0xFFL) or
        ((b[o + 1].toLong() and 0xFFL) shl 8) or
        ((b[o + 2].toLong() and 0xFFL) shl 16) or
        ((b[o + 3].toLong() and 0xFFL) shl 24)

internal fun u64le(b: ByteArray, o: Int): Long = u32le(b, o) or (u32le(b, o + 4) shl 32)

internal fun u16be(b: ByteArray, o: Int): Int =
    ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

internal fun u32be(b: ByteArray, o: Int): Int =
    ((b[o].toInt() and 0xFF) shl 24) or
        ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or
        (b[o + 3].toInt() and 0xFF)

internal fun u32beUnsigned(b: ByteArray, o: Int): Long = u32be(b, o).toLong() and 0xFFFFFFFFL

internal fun tryMountUdf(reader: IsoReader): IsoFs? {
    return try {
        val avdp = reader.readSector(256) ?: return null
        if (u16le(avdp, 0) != 2) return null
        val mvdsLen = u32le(avdp, 16)
        val mvdsLoc = u32le(avdp, 20)
        val sectors = min(64L, max(1L, mvdsLen / ISO_SECTOR_SIZE)).toInt()
        var partStart = -1L
        var fsdBlock = -1L
        var fsdPartRef = 0
        var metaFileLoc = -1L
        var metaMirrorLoc = -1L
        var metaPartIndex = -1

        for (i in 0 until sectors) {
            val sec = reader.readSector(mvdsLoc + i.toLong()) ?: break
            when (u16le(sec, 0)) {
                8 -> break
                5 -> partStart = u32le(sec, 188)
                6 -> {
                    fsdBlock = u32le(sec, 252)
                    fsdPartRef = u16le(sec, 256)
                    val mtLen = min(u32le(sec, 264), max(0, sec.size - 440).toLong()).toInt()
                    val nPm = min(u32le(sec, 268), 64L).toInt()
                    var off = 440
                    var pmIdx = 0
                    while (pmIdx < nPm && off + 2 <= min(sec.size, 440 + mtLen)) {
                        val mapType = sec[off].toInt() and 0xFF
                        val mapLen = sec[off + 1].toInt() and 0xFF
                        if (mapLen <= 0 || off + mapLen > sec.size) break
                        if (mapType == 2 && mapLen >= 64) {
                            val id = String(sec, off + 5, 22, StandardCharsets.US_ASCII)
                            if (id.contains("UDF Metadata")) {
                                metaPartIndex = pmIdx
                                metaFileLoc = u32le(sec, off + 40)
                                metaMirrorLoc = u32le(sec, off + 44)
                            }
                        }
                        off += mapLen
                        pmIdx++
                    }
                }
            }
        }
        if (partStart < 0L || fsdBlock < 0L) return null

        var metaReader: IsoReader? = null
        if (metaPartIndex >= 0 && (fsdPartRef == metaPartIndex || metaFileLoc in 0L until 0xFFFFFFFFL)) {
            val candidateLocs = ArrayList<Long>(2)
            if (metaFileLoc in 0L until 0xFFFFFFFFL) candidateLocs.add(metaFileLoc)
            if (metaMirrorLoc in 0L until 0xFFFFFFFFL && metaMirrorLoc != metaFileLoc) candidateLocs.add(metaMirrorLoc)
            for (loc in candidateLocs) {
                val metaEntry = parseUdfFileEntry(reader, partStart, -1, "meta", false, loc.toInt(), usePhysicalOffset = true)
                if (metaEntry != null && metaEntry.extents.isNotEmpty()) {
                    metaReader = ExtentIsoReader(reader, metaEntry.extents)
                    break
                }
            }
        }

        val activeMetaReader = metaReader ?: reader
        val fsdSectorIdx = if (metaReader != null && fsdPartRef == metaPartIndex) fsdBlock else (partStart + fsdBlock)
        var fsd = activeMetaReader.readSector(fsdSectorIdx)
        if ((fsd == null || u16le(fsd, 0) != 256) && metaReader != null) {
            // Fallback to physical partition if FSD wasn't in metadata partition
            fsd = reader.readSector(partStart + fsdBlock)
            if (fsd != null && u16le(fsd, 0) == 256) {
                metaReader = null
            }
        }
        if (fsd == null || u16le(fsd, 0) != 256) {
            android.util.Log.w("KinoIsoEngine", "UDF FSD tag mismatch (partStart=$partStart, fsdBlock=$fsdBlock, meta=${metaReader != null})")
            return null
        }
        val rootIcb = u32le(fsd, 404).toInt()
        UdfFs(reader, metaReader, partStart, metaPartIndex, rootIcb)
    } catch (t: Throwable) {
        android.util.Log.w("KinoIsoEngine", "tryMountUdf error: ${t.message}")
        null
    }
}

private fun appendExtentsFromJson(arr: JSONArray?, out: MutableList<Extent>) {
    if (arr == null) return
    for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        val isoOffset = item.optLong("isoOffset", -1L)
        val length = item.optLong("length", 0L)
        val inMeta = item.optBoolean("inMeta", false)
        if (isoOffset >= 0L && length > 0L) {
            out.add(Extent(isoOffset, length, inMeta))
        }
    }
}

private fun parseUdfFileEntryNative(
    secReader: IsoReader,
    sec: ByteArray,
    partStart: Long,
    metaPartIndex: Int,
    name: String,
    isDir: Boolean,
    icbBlock: Int,
    usePhysicalOffset: Boolean
): FsEntry? {
    val json = KinoIsoNativeBridge.parseUdfFileEntryJson(sec, partStart, metaPartIndex, isDir, usePhysicalOffset)
        ?: return null
    return try {
        val obj = JSONObject(json)
        val adType = obj.getInt("adType")
        val infoLen = obj.getLong("infoLen")
        if (adType == 3) {
            val inlineOff = obj.getInt("inlineOff")
            val inlineLen = obj.getInt("inlineLen")
            if (inlineOff < 0 || inlineLen < 0 || inlineOff + inlineLen > sec.size) return null
            val inline = sec.copyOfRange(inlineOff, inlineOff + inlineLen)
            return FsEntry(name, isDir, inline.size.toLong(), emptyList(), inline, icbBlock)
        }
        val extents = mutableListOf<Extent>()
        appendExtentsFromJson(obj.optJSONArray("extents"), extents)
        var contLoc: Long? = if (obj.isNull("contLoc")) null else obj.getLong("contLoc")
        var chainDepth = 0
        while (contLoc != null && chainDepth < 64) {
            val nextSecNum = if (usePhysicalOffset) partStart + contLoc else contLoc
            val nextSec = secReader.readSector(nextSecNum) ?: break
            val contJson = KinoIsoNativeBridge.parseUdfAdContJson(
                nextSec,
                adType,
                partStart,
                metaPartIndex,
                isDir,
                usePhysicalOffset
            ) ?: break
            val contObj = JSONObject(contJson)
            appendExtentsFromJson(contObj.optJSONArray("extents"), extents)
            contLoc = if (contObj.isNull("contLoc")) null else contObj.getLong("contLoc")
            chainDepth++
        }
        FsEntry(name, isDir, infoLen, extents, null, icbBlock)
    } catch (_: Throwable) {
        null
    }
}

private fun parseUdfFileEntry(
    secReader: IsoReader,
    partStart: Long,
    metaPartIndex: Int,
    name: String,
    isDir: Boolean,
    icbBlock: Int,
    usePhysicalOffset: Boolean
): FsEntry? {
    val unsignedIcb = icbBlock.toLong() and 0xFFFFFFFFL
    val sectorNum = if (usePhysicalOffset) partStart + unsignedIcb else unsignedIcb
    val sec = secReader.readSector(sectorNum) ?: return null
    parseUdfFileEntryNative(secReader, sec, partStart, metaPartIndex, name, isDir, icbBlock, usePhysicalOffset)
        ?.let { return it }
    val extended = when (u16le(sec, 0)) {
        261 -> false
        266 -> true
        else -> return null
    }
    val adType = u16le(sec, 34) and 0x07
    val infoLen = u64le(sec, 56)
    val lEaLong = u32le(sec, if (extended) 208 else 168)
    val lAdLong = u32le(sec, if (extended) 212 else 172)
    val baseAdOff = if (extended) 216L else 176L
    if (lEaLong < 0L || lAdLong < 0L || baseAdOff + lEaLong > sec.size.toLong()) return null
    val adOff = (baseAdOff + lEaLong).toInt()
    val lAd = min(lAdLong, (sec.size - adOff).toLong()).toInt()

    if (adType == 3) {
        val inlineLen = infoLen.coerceIn(0L, lAd.toLong()).toInt()
        val inline = sec.copyOfRange(adOff, adOff + inlineLen)
        return FsEntry(name, isDir, inline.size.toLong(), emptyList(), inline, icbBlock)
    }
    val extents = mutableListOf<Extent>()
    val step = if (adType == 0) 8 else if (adType == 1) 16 else 0
    if (step > 0) {
        var curBuf = sec
        var curOff = adOff
        var curLen = lAd
        var chainDepth = 0
        while (chainDepth < 64) {
            var continued = false
            var p = curOff
            while (p + step <= curOff + curLen) {
                val rawLen = u32le(curBuf, p)
                val extType = (rawLen ushr 30).toInt() and 0x03
                val len = rawLen and 0x3FFFFFFFL
                val loc = u32le(curBuf, p + 4)
                val inMeta = when {
                    usePhysicalOffset || metaPartIndex < 0 -> false
                    adType == 1 -> u16le(curBuf, p + 8) == metaPartIndex
                    else -> isDir
                }
                val baseOffset = if (inMeta) 0L else partStart
                if (extType == 3 && len > 0L) {
                    val nextSecNum = if (usePhysicalOffset) partStart + loc else loc
                    val nextSec = secReader.readSector(nextSecNum)
                    if (nextSec != null && u16le(nextSec, 0) == 258) {
                        val contAdLen = min(u32le(nextSec, 20), max(0, nextSec.size - 24).toLong()).toInt()
                        curBuf = nextSec
                        curOff = 24
                        curLen = contAdLen
                        chainDepth++
                        continued = true
                    }
                    break
                }
                if (len > 0L && extType == 0) {
                    extents.add(Extent((baseOffset + loc) * ISO_SECTOR_SIZE, len, inMeta))
                }
                p += step
            }
            if (!continued) break
        }
    }
    return FsEntry(name, isDir, infoLen, extents, null, icbBlock)
}

private class ExtentIsoReader(
    private val backing: IsoReader,
    private val extents: List<Extent>
) : IsoReader {
    override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int {
        var cursor = 0L
        for (ext in extents) {
            if (offset < cursor + ext.length) {
                val inExt = offset - cursor
                val toRead = min(len.toLong(), ext.length - inExt).toInt()
                return backing.readAt(ext.isoOffset + inExt, dst, dstOff, toRead)
            }
            cursor += ext.length
        }
        return -1
    }

    override fun close() {}
}

private class UdfFs(
    private val physicalReader: IsoReader,
    private val metaReader: IsoReader?,
    private val partStart: Long,
    private val metaPartIndex: Int,
    private val rootIcb: Int
) : IsoFs {
    private val icbReader: IsoReader = metaReader ?: physicalReader

    override fun readFile(entry: FsEntry): ByteArray =
        KinoIsoEngine.readEntryBytesInternal(physicalReader, metaReader, entry)

    override fun listDir(path: String): List<FsEntry>? {
        var icb = rootIcb
        for (part in path.split('/')) {
            if (part.isEmpty()) continue
            val match = readDir(icb).firstOrNull { it.isDir && it.name.equals(part, true) }
                ?: return null
            icb = match.udfIcbBlock
        }
        return readDir(icb)
    }

    private fun readDir(dirIcb: Int): List<FsEntry> {
        val dirEntry = parseUdfFileEntry(icbReader, partStart, metaPartIndex, "dir", true, dirIcb, usePhysicalOffset = metaReader == null)
            ?: return emptyList()
        val dirBytes = KinoIsoEngine.readEntryBytesInternal(physicalReader, metaReader, dirEntry)
        val nativeJson = KinoIsoNativeBridge.parseUdfFidDirJson(dirBytes)
        if (nativeJson != null) {
            val parsed = try {
                val arr = JSONArray(nativeJson)
                val out = ArrayList<FsEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    if (name.isEmpty()) continue
                    val isDir = item.optBoolean("isDir", false)
                    val childIcb = item.optLong("icb", -1L)
                    if (childIcb < 0L) continue
                    parseUdfFileEntry(
                        icbReader,
                        partStart,
                        metaPartIndex,
                        name,
                        isDir,
                        childIcb.toInt(),
                        usePhysicalOffset = metaReader == null
                    )?.let { out.add(it) }
                }
                out
            } catch (_: Throwable) {
                null
            }
            if (parsed != null) return parsed
        }
        val out = mutableListOf<FsEntry>()
        var off = 0
        while (off + 38 <= dirBytes.size) {
            if (u16le(dirBytes, off) != 257) break
            val chars = dirBytes[off + 18].toInt() and 0xFF
            val lFi = dirBytes[off + 19].toInt() and 0xFF
            val childIcb = u32le(dirBytes, off + 24).toInt()
            val lIu = u16le(dirBytes, off + 36)
            val nameOff = off + 38 + lIu
            if (nameOff + lFi > dirBytes.size) break
            val isParent = (chars and 0x08) != 0
            val isDeleted = (chars and 0x04) != 0
            val isDir = (chars and 0x02) != 0
            if (!isParent && !isDeleted && lFi > 0) {
                val name = decodeOstaCs0(dirBytes, nameOff, lFi)
                if (name.isNotEmpty()) {
                    parseUdfFileEntry(icbReader, partStart, metaPartIndex, name, isDir, childIcb, usePhysicalOffset = metaReader == null)
                        ?.let { out.add(it) }
                }
            }
            val recLen = ((38 + lIu + lFi) + 3) and 3.inv()
            if (recLen <= 0) break
            off += recLen
        }
        return out
    }

    private fun decodeOstaCs0(data: ByteArray, off: Int, len: Int): String {
        if (len <= 1) return ""
        return when (data[off].toInt() and 0xFF) {
            8 -> String(data, off + 1, len - 1, StandardCharsets.ISO_8859_1)
            16 -> String(data, off + 1, len - 1, StandardCharsets.UTF_16BE)
            else -> String(data, off, len, StandardCharsets.ISO_8859_1)
        }
    }
}

internal fun tryMountIso9660(reader: IsoReader): IsoFs? {
    return try {
        val pvd = reader.readSector(16) ?: return null
        if (pvd.size < 170) return null
        if (pvd[0] != 1.toByte() || pvd[1] != 'C'.code.toByte() || pvd[2] != 'D'.code.toByte() ||
            pvd[3] != '0'.code.toByte() || pvd[4] != '0'.code.toByte() || pvd[5] != '1'.code.toByte()
        ) return null
        Iso9660Fs(reader, u32le(pvd, 158), u32le(pvd, 166))
    } catch (_: IOException) {
        null
    }
}

private class Iso9660Fs(
    private val reader: IsoReader,
    private val rootLba: Long,
    private val rootSize: Long
) : IsoFs {
    override fun readFile(entry: FsEntry): ByteArray = KinoIsoEngine.readEntryBytesInternal(reader, null, entry)
    override fun listDir(path: String): List<FsEntry>? {
        var lba = rootLba
        var size = rootSize
        for (part in path.split('/')) {
            if (part.isEmpty()) continue
            val match = readDir(lba, size).firstOrNull { it.isDir && it.name.equals(part, true) }
                ?: return null
            val firstExt = match.extents.firstOrNull() ?: return null
            lba = firstExt.isoOffset / ISO_SECTOR_SIZE
            size = match.size
        }
        return readDir(lba, size)
    }

    private fun readDir(lba: Long, size: Long): List<FsEntry> {
        if (size <= 0L) return emptyList()
        val len = min(size, 2L * 1024L * 1024L).toInt()
        val data = ByteArray(len)
        var got = 0
        while (got < len) {
            val n = reader.readAt(lba * ISO_SECTOR_SIZE + got, data, got, len - got)
            if (n <= 0) break
            got += n
        }
        val nativeJson = KinoIsoNativeBridge.parseIso9660DirJson(data, got)
        if (nativeJson != null) {
            val parsed = try {
                val arr = JSONArray(nativeJson)
                val out = ArrayList<FsEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val name = item.optString("name", "")
                    if (name.isEmpty()) continue
                    val isDir = item.optBoolean("isDir", false)
                    val isoOffset = item.optLong("isoOffset", -1L)
                    val extSize = item.optLong("size", 0L)
                    if (isoOffset < 0L) continue
                    out.add(
                        FsEntry(
                            name,
                            isDir,
                            extSize,
                            listOf(Extent(isoOffset, extSize)),
                            null,
                            0
                        )
                    )
                }
                out
            } catch (_: Throwable) {
                null
            }
            if (parsed != null) return parsed
        }
        val out = mutableListOf<FsEntry>()
        var off = 0
        while (off < got) {
            val recLen = data[off].toInt() and 0xFF
            if (recLen == 0) {
                off = ((off / ISO_SECTOR_SIZE) + 1) * ISO_SECTOR_SIZE
                continue
            }
            if (off + recLen > got || recLen < 34) break
            val extLba = u32le(data, off + 2)
            val extSize = u32le(data, off + 10)
            val flags = data[off + 25].toInt() and 0xFF
            val idLen = data[off + 32].toInt() and 0xFF
            if (idLen > 0 && off + 33 + idLen <= got) {
                if (!(idLen == 1 && (data[off + 33] == 0.toByte() || data[off + 33] == 1.toByte()))) {
                    var raw = String(data, off + 33, idLen, StandardCharsets.ISO_8859_1)
                    val semi = raw.indexOf(';')
                    if (semi >= 0) raw = raw.substring(0, semi)
                    if (raw.endsWith('.')) raw = raw.dropLast(1)
                    out.add(
                        FsEntry(
                            raw,
                            (flags and 2) != 0,
                            extSize,
                            listOf(Extent(extLba * ISO_SECTOR_SIZE, extSize)),
                            null,
                            0
                        )
                    )
                }
            }
            off += recLen
        }
        return out
    }
}

internal interface IsoReader : Closeable {
    fun enableStreamingMode() {}
    fun warmStart(firstIsoOffset: Long) {}
    fun abortActiveCalls() {}
    fun upstreamHostHint(): String? = null
    fun setBitrateHintBps(bps: Long) {}
    fun lastTtfbMs(): Long = 0L
    fun lastSliceBytes(): Int = 0
    fun totalRetries(): Int = 0
    fun liveLanes(): Int = 0

    @Throws(IOException::class)
    fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int

    @Throws(IOException::class)
    fun openStream(offset: Long, length: Long, tierSizeHint: Long = length): InputStream =
        object : InputStream() {
            private var pos = offset
            private var rem = length
            private val one = ByteArray(1)
            override fun read(): Int {
                val n = read(one, 0, 1)
                return if (n <= 0) -1 else (one[0].toInt() and 0xFF)
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (rem <= 0L) return -1
                val want = min(len.toLong(), rem).toInt()
                val n = readAt(pos, b, off, want)
                if (n <= 0) return -1
                pos += n
                rem -= n
                return n
            }
        }

    @Throws(IOException::class)
    fun readSector(lba: Long): ByteArray? {
        val sec = ByteArray(ISO_SECTOR_SIZE)
        var got = 0
        while (got < ISO_SECTOR_SIZE) {
            val n = readAt(lba * ISO_SECTOR_SIZE + got, sec, got, ISO_SECTOR_SIZE - got)
            if (n <= 0) return null
            got += n
        }
        return sec
    }
}

internal class LocalFileIsoReader(private val file: File) : IsoReader {
    private val raf = RandomAccessFile(file, "r")

    @Synchronized
    override fun readAt(offset: Long, dst: ByteArray, dstOff: Int, len: Int): Int {
        raf.seek(offset)
        return raf.read(dst, dstOff, len)
    }

    override fun openStream(offset: Long, length: Long, tierSizeHint: Long): InputStream {
        val fis = FileInputStream(file)
        try {
            if (offset > 0L) {
                fis.channel.position(offset)
            }
        } catch (t: Throwable) {
            runCatching { fis.close() }
            throw t
        }
        val bis = BufferedInputStream(fis, 256 * 1024)
        return object : InputStream() {
            private var rem = length
            override fun read(): Int {
                if (rem <= 0L) return -1
                val v = bis.read()
                if (v >= 0) rem--
                return v
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (rem <= 0L) return -1
                val n = bis.read(b, off, min(len.toLong(), rem).toInt())
                if (n > 0) rem -= n
                return n
            }
            override fun close() = bis.close()
        }
    }

    override fun close() = raf.close()
}
