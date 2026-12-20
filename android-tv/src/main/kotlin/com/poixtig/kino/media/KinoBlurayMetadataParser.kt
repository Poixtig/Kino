// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.media.KinoIsoEngine.IsoSeekIndex
import com.poixtig.kino.media.KinoIsoEngine.IsoStreamMeta

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Blu-ray MPLS playlist, CLPI program/EP_map seek index, and MPEG-TS 90 kHz PCR/PTS/DTS timestamp
 * rebasing parser extracted from [KinoIsoEngine].
 */
internal data class MplsClip(
    val name: String,
    val inTime45k: Long,
    val outTime45k: Long
)

internal data class MplsInfo(
    val clips: List<MplsClip>,
    val durationTicks: Long,
    val audioStreams: List<IsoStreamMeta> = emptyList(),
    val pgsStreams: List<IsoStreamMeta> = emptyList()
)


internal object KinoBlurayMetadataParser {
    internal fun shiftTsPacket(buf: ByteArray, off: Int, shift90k: Long) {
        if ((buf[off].toInt() and 0xFF) != 0x47) return
        val b1 = buf[off + 1].toInt() and 0xFF
        val pusi = (b1 and 0x40) != 0
        val afc = (buf[off + 3].toInt() ushr 4) and 0x03
        var payloadOff = off + 4
        if ((afc and 0x02) != 0) {
            if (payloadOff >= off + 188) return
            val afLen = buf[payloadOff].toInt() and 0xFF
            if (afLen >= 7 && payloadOff + 1 + afLen <= off + 188) {
                val afFlags = buf[payloadOff + 1].toInt() and 0xFF
                if ((afFlags and 0x10) != 0) {
                    val p = payloadOff + 2
                    val pcrBase =
                        ((buf[p].toLong() and 0xFFL) shl 25) or
                            ((buf[p + 1].toLong() and 0xFFL) shl 17) or
                            ((buf[p + 2].toLong() and 0xFFL) shl 9) or
                            ((buf[p + 3].toLong() and 0xFFL) shl 1) or
                            ((buf[p + 4].toLong() ushr 7) and 0x01L)
                    val s = (pcrBase + shift90k) and 0x1FFFFFFFFL
                    buf[p] = ((s ushr 25) and 0xFFL).toByte()
                    buf[p + 1] = ((s ushr 17) and 0xFFL).toByte()
                    buf[p + 2] = ((s ushr 9) and 0xFFL).toByte()
                    buf[p + 3] = ((s ushr 1) and 0xFFL).toByte()
                    buf[p + 4] = ((((s and 0x01L) shl 7).toInt()) or (buf[p + 4].toInt() and 0x7F)).toByte()
                }
            }
            payloadOff += 1 + afLen
        }
        if (!pusi || (afc and 0x01) == 0 || payloadOff + 14 > off + 188) return
        if (buf[payloadOff].toInt() != 0 || buf[payloadOff + 1].toInt() != 0 || buf[payloadOff + 2].toInt() != 1) {
            return
        }
        val streamId = buf[payloadOff + 3].toInt() and 0xFF
        if (streamId == 0xBC || streamId == 0xBE || streamId == 0xBF ||
            streamId == 0xF0 || streamId == 0xF1 || streamId == 0xF2 ||
            streamId == 0xF8 || streamId == 0xFF
        ) {
            return
        }
        if ((buf[payloadOff + 6].toInt() and 0xC0) != 0x80) return
        val ptsDtsFlags = (buf[payloadOff + 7].toInt() ushr 6) and 0x03
        val pesHdrLen = buf[payloadOff + 8].toInt() and 0xFF
        if ((ptsDtsFlags == 2 || ptsDtsFlags == 3) && pesHdrLen >= 5 && payloadOff + 14 <= off + 188) {
            shiftPesTimestamp(buf, payloadOff + 9, shift90k)
        }
        if (ptsDtsFlags == 3 && pesHdrLen >= 10 && payloadOff + 19 <= off + 188) {
            shiftPesTimestamp(buf, payloadOff + 14, shift90k)
        }
    }

    private fun shiftPesTimestamp(buf: ByteArray, p: Int, shift90k: Long) {
        val b0 = buf[p].toInt() and 0xFF
        val b1 = buf[p + 1].toInt() and 0xFF
        val b2 = buf[p + 2].toInt() and 0xFF
        val b3 = buf[p + 3].toInt() and 0xFF
        val b4 = buf[p + 4].toInt() and 0xFF
        val ts =
            (((b0.toLong() ushr 1) and 0x07L) shl 30) or
                ((b1.toLong() and 0xFFL) shl 22) or
                (((b2.toLong() ushr 1) and 0x7FL) shl 15) or
                ((b3.toLong() and 0xFFL) shl 7) or
                ((b4.toLong() ushr 1) and 0x7FL)
        val s = (ts + shift90k) and 0x1FFFFFFFFL
        buf[p] = ((b0 and 0xF1) or (((s ushr 30) and 0x07L).toInt() shl 1)).toByte()
        buf[p + 1] = ((s ushr 22) and 0xFFL).toByte()
        buf[p + 2] = ((b2 and 0x01) or (((s ushr 15) and 0x7FL).toInt() shl 1)).toByte()
        buf[p + 3] = ((s ushr 7) and 0xFFL).toByte()
        buf[p + 4] = ((b4 and 0x01) or ((s and 0x7FL).toInt() shl 1)).toByte()
    }

    private fun decodeStreamMetaArray(arr: JSONArray?): List<IsoStreamMeta> {
        if (arr == null || arr.length() == 0) return emptyList()
        val out = ArrayList<IsoStreamMeta>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                IsoStreamMeta(
                    pid = o.optInt("pid", 0),
                    languageCode = o.optString("lang", ""),
                    codecName = o.optString("codec", ""),
                    channelLayout = o.optString("channels", ""),
                    role = o.optString("role", ""),
                )
            )
        }
        return out
    }

    internal fun parseMpls(data: ByteArray): MplsInfo? {
        if (data.size < 58) return null
        if (data[0] != 'M'.code.toByte() || data[1] != 'P'.code.toByte() ||
            data[2] != 'L'.code.toByte() || data[3] != 'S'.code.toByte()
        ) return null
        KinoIsoNativeBridge.parseMplsJson(data)?.let { jsonStr ->
            runCatching {
                val root = JSONObject(jsonStr)
                val clipsArr = root.optJSONArray("clips")
                val clips = ArrayList<MplsClip>(clipsArr?.length() ?: 0)
                if (clipsArr != null) {
                    for (i in 0 until clipsArr.length()) {
                        val c = clipsArr.optJSONObject(i) ?: continue
                        clips.add(
                            MplsClip(
                                name = c.optString("name", ""),
                                inTime45k = c.optLong("in_time_45k", 0L),
                                outTime45k = c.optLong("out_time_45k", 0L),
                            )
                        )
                    }
                }
                return MplsInfo(
                    clips = clips,
                    durationTicks = root.optLong("duration_ticks", 0L),
                    audioStreams = decodeStreamMetaArray(root.optJSONArray("audio_streams")),
                    pgsStreams = decodeStreamMetaArray(root.optJSONArray("pgs_streams")),
                )
            }
        }
        val playListStartLong = u32beUnsigned(data, 8)
        if (playListStartLong <= 0L || playListStartLong + 10L > data.size.toLong()) return null
        val playListStart = playListStartLong.toInt()
        val numItems = u16be(data, playListStart + 6)
        var off = playListStart + 10
        val clips = mutableListOf<MplsClip>()
        var ticks = 0L
        var audioStreams: List<KinoIsoEngine.IsoStreamMeta> = emptyList()
        var pgsStreams: List<KinoIsoEngine.IsoStreamMeta> = emptyList()
        for (i in 0 until numItems) {
            if (off + 2 > data.size) break
            val itemLen = u16be(data, off)
            off += 2
            if (itemLen < 22 || off + itemLen > data.size) break
            val clipName = String(data, off, 5, StandardCharsets.US_ASCII).uppercase(Locale.ROOT)
            val inTime = u32beUnsigned(data, off + 12)
            val outTime = u32beUnsigned(data, off + 16)
            if (outTime > inTime) ticks += (outTime - inTime)
            clips.add(MplsClip(clipName, inTime, outTime))
            if (i == 0) {
                try {
                    val parsed = parsePlayItemStn(data, off, off + itemLen)
                    audioStreams = parsed.first
                    pgsStreams = parsed.second
                } catch (_: Throwable) {
                }
            }
            off += itemLen
        }
        return MplsInfo(clips, ticks, audioStreams, pgsStreams)
    }

    private fun parsePlayItemStn(
        data: ByteArray,
        itemStart: Int,
        itemEnd: Int
    ): Pair<List<KinoIsoEngine.IsoStreamMeta>, List<KinoIsoEngine.IsoStreamMeta>> {
        if (itemStart + 34 > itemEnd) return Pair(emptyList(), emptyList())
        val isMultiAngle = ((data[itemStart + 10].toInt() and 0x10) != 0)
        var pos = itemStart + 32
        if (isMultiAngle) {
            if (pos + 2 > itemEnd) return Pair(emptyList(), emptyList())
            val numAngles = data[pos].toInt() and 0xFF
            pos += 2
            if (numAngles > 1) {
                pos += (numAngles - 1) * 10
            }
        }
        if (pos + 16 > itemEnd) return Pair(emptyList(), emptyList())
        val stnLen = u16be(data, pos)
        val stnEnd = min(itemEnd, pos + 2 + stnLen)
        val numVideo = data[pos + 4].toInt() and 0xFF
        val numAudio = data[pos + 5].toInt() and 0xFF
        val numPg = data[pos + 6].toInt() and 0xFF
        val numIg = data[pos + 7].toInt() and 0xFF
        val numSecAudio = data[pos + 8].toInt() and 0xFF
        var cur = pos + 16

        fun readStream(): Pair<Int, Pair<Int, ByteArray>>? {
            if (cur >= stnEnd) return null
            val entryLen = data[cur].toInt() and 0xFF
            cur += 1
            if (cur + entryLen > stnEnd) return null
            val streamType = if (entryLen >= 1) (data[cur].toInt() and 0xFF) else 0
            val pid = when (streamType) {
                1 -> if (entryLen >= 3) u16be(data, cur + 1) else 0
                2 -> if (entryLen >= 5) u16be(data, cur + 3) else 0
                3, 4 -> if (entryLen >= 4) u16be(data, cur + 2) else 0
                else -> if (entryLen >= 3) u16be(data, cur + 1) else 0
            }
            cur += entryLen
            if (cur >= stnEnd) return null
            val attrLen = data[cur].toInt() and 0xFF
            cur += 1
            if (cur + attrLen > stnEnd) return null
            val coding = if (attrLen >= 1) (data[cur].toInt() and 0xFF) else 0
            val attrBytes = data.copyOfRange(cur, cur + attrLen)
            cur += attrLen
            return Pair(pid, Pair(coding, attrBytes))
        }

        fun decodeAudioMeta(pid: Int, coding: Int, attr: ByteArray, isSecondary: Boolean): IsoStreamMeta {
            val fmt = if (attr.size >= 2) ((attr[1].toInt() ushr 4) and 0x0F) else 0
            val lang = if (attr.size >= 5) {
                String(attr, 2, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
            } else ""
            val codecName = when (coding) {
                0x80 -> "LPCM 无损"
                0x81 -> "Dolby Digital (AC-3)"
                0x82 -> "DTS"
                0x83 -> "Dolby TrueHD"
                0x84 -> "Dolby Digital Plus (E-AC-3)"
                0x85 -> "DTS-HD HR"
                0x86 -> "DTS-HD MA"
                0xA1 -> "Dolby Digital Plus"
                0xA2 -> "DTS Express"
                else -> ""
            }
            val channels = when (fmt) {
                1 -> "1.0"
                3 -> "2.0"
                6 -> "5.1"
                12 -> "7.1"
                else -> ""
            }
            val role = if (isSecondary || coding == 0xA1 || coding == 0xA2) "评论/副轨" else ""
            return KinoIsoEngine.IsoStreamMeta(pid, lang, codecName, channels, role)
        }

        repeat(numVideo) { readStream() }
        val audios = mutableListOf<IsoStreamMeta>()
        repeat(numAudio) {
            val st = readStream() ?: return@repeat
            audios.add(decodeAudioMeta(st.first, st.second.first, st.second.second, false))
        }
        val pgs = mutableListOf<IsoStreamMeta>()
        repeat(numPg) {
            val st = readStream() ?: return@repeat
            val pid = st.first
            val coding = st.second.first
            val attr = st.second.second
            val lang = if (attr.size >= 4) {
                String(attr, 1, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
            } else ""
            val label = if (coding == 0x92) "TextST 字幕" else "PGS 图形字幕"
            pgs.add(KinoIsoEngine.IsoStreamMeta(pid, lang, label, "", ""))
        }
        repeat(numIg) { readStream() }
        repeat(numSecAudio) {
            val st = readStream() ?: return@repeat
            audios.add(decodeAudioMeta(st.first, st.second.first, st.second.second, true))
        }
        return Pair(audios, pgs)
    }

    internal fun parseClpiProgramInfo(data: ByteArray): Pair<List<KinoIsoEngine.IsoStreamMeta>, List<KinoIsoEngine.IsoStreamMeta>>? {
        if (data.size < 40) return null
        if (data[0] != 'H'.code.toByte() || data[1] != 'D'.code.toByte() ||
            data[2] != 'M'.code.toByte() || data[3] != 'V'.code.toByte()
        ) return null
        KinoIsoNativeBridge.parseClpiProgramInfoJson(data)?.let { jsonStr ->
            runCatching {
                val root = JSONObject(jsonStr)
                return Pair(
                    decodeStreamMetaArray(root.optJSONArray("audio_streams")),
                    decodeStreamMetaArray(root.optJSONArray("pgs_streams")),
                )
            }
        }
        val progStartLong = u32beUnsigned(data, 12)
        if (progStartLong <= 0L || progStartLong + 6L > data.size.toLong()) return null
        val progStart = progStartLong.toInt()
        val progLenLong = u32beUnsigned(data, progStart)
        val progEnd = min(data.size.toLong(), progStartLong + 4L + progLenLong).toInt()
        var off = progStart + 5
        if (off >= progEnd) return null
        val numPrograms = data[off].toInt() and 0xFF
        off += 1
        val audios = mutableListOf<IsoStreamMeta>()
        val pgs = mutableListOf<IsoStreamMeta>()
        for (p in 0 until numPrograms) {
            if (off + 8 > progEnd) break
            off += 6 // spn_program_sequence_start (4) + program_map_pid (2)
            val numStreams = data[off].toInt() and 0xFF
            off += 2 // num_streams_in_ps (1) + num_groups (1)
            for (s in 0 until numStreams) {
                if (off + 3 > progEnd) break
                val pid = u16be(data, off)
                off += 2
                val attrLen = data[off].toInt() and 0xFF
                off += 1
                if (off + attrLen > progEnd) break
                val coding = if (attrLen >= 1) (data[off].toInt() and 0xFF) else 0
                when (coding) {
                    in 0x80..0x86, 0xA1, 0xA2 -> {
                        val fmt = if (attrLen >= 2) ((data[off + 1].toInt() ushr 4) and 0x0F) else 0
                        val lang = if (attrLen >= 5) {
                            String(data, off + 2, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
                        } else ""
                        val codecName = when (coding) {
                            0x80 -> "LPCM 无损"
                            0x81 -> "Dolby Digital (AC-3)"
                            0x82 -> "DTS"
                            0x83 -> "Dolby TrueHD"
                            0x84 -> "Dolby Digital Plus (E-AC-3)"
                            0x85 -> "DTS-HD HR"
                            0x86 -> "DTS-HD MA"
                            0xA1 -> "Dolby Digital Plus"
                            0xA2 -> "DTS Express"
                            else -> ""
                        }
                        val ch = when (fmt) { 1 -> "1.0"; 3 -> "2.0"; 6 -> "5.1"; 12 -> "7.1"; else -> "" }
                        val role = if (coding == 0xA1 || coding == 0xA2) "评论/副轨" else ""
                        audios.add(KinoIsoEngine.IsoStreamMeta(pid, lang, codecName, ch, role))
                    }
                    0x90, 0x91, 0x92 -> {
                        val lang = if (attrLen >= 4) {
                            String(data, off + 1, 3, StandardCharsets.US_ASCII).replace("\u0000", "").trim().lowercase(Locale.ROOT)
                        } else ""
                        val label = if (coding == 0x92) "TextST 字幕" else "PGS 图形字幕"
                        pgs.add(KinoIsoEngine.IsoStreamMeta(pid, lang, label, "", ""))
                    }
                }
                off += attrLen
            }
        }
        return Pair(audios, pgs)
    }


    internal fun buildClpiSeekIndex(
        fs: IsoFs,
        clipMeta: List<Triple<String, Long, Pair<Long, Long>>>,
        totalDuration45k: Long,
        totalLen188: Long
    ): KinoIsoEngine.IsoSeekIndex? {
        if (clipMeta.isEmpty() || clipMeta.size > 16 || totalLen188 <= 0L) return null
        val clpiDir = runCatching { fs.listDir("BDMV/CLIPINF").orEmpty() }.getOrDefault(emptyList())
        if (clpiDir.isEmpty()) return null
        val byName = HashMap<String, FsEntry>()
        for (e in clpiDir) {
            if (!e.isDir && e.size in 40L..(4L * 1024L * 1024L)) {
                byName[e.name.uppercase(Locale.ROOT)] = e
            }
        }
        val times = ArrayList<Long>(512)
        val positions = ArrayList<Long>(512)
        var lastTimeUs = -1L
        var lastPos = -1L
        val parsedCache = HashMap<String, List<Pair<Long, Long>>>()
        for ((clipKey, startPacket, timingPair) in clipMeta) {
            val acc45k = timingPair.first
            val in45k = timingPair.second
            val epList = parsedCache[clipKey] ?: run {
                val entry = byName["$clipKey.CLPI"] ?: return@run emptyList()
                val raw = runCatching { fs.readFile(entry) }.getOrNull() ?: return@run emptyList()
                val parsed = runCatching { parseClpiEpMap(raw) }.getOrDefault(emptyList())
                parsedCache[clipKey] = parsed
                parsed
            }
            if (epList.isEmpty()) continue
            val basePts45k = if (in45k > 0L) in45k else epList.first().first
            for ((pts45k, spn) in epList) {
                val rel45k = pts45k - basePts45k
                if (rel45k < -45_000L) continue
                val virtual45k = acc45k + max(0L, rel45k)
                val timeUs = (virtual45k * 1_000_000L) / 45_000L
                val bytePos = (startPacket + spn) * 188L
                if (bytePos < 0L || bytePos >= totalLen188) continue
                if (timeUs > lastTimeUs && bytePos > lastPos) {
                    times.add(timeUs)
                    positions.add(bytePos)
                    lastTimeUs = timeUs
                    lastPos = bytePos
                }
            }
        }
        if (times.size < 8) return null
        val durUs = if (totalDuration45k > 0L) {
            max((totalDuration45k * 1_000_000L) / 45_000L, lastTimeUs)
        } else {
            lastTimeUs
        }
        if (durUs <= 0L) return null
        val tArr = LongArray(times.size)
        val pArr = LongArray(positions.size)
        for (i in times.indices) {
            tArr[i] = times[i]
            pArr[i] = positions[i]
        }
        return KinoIsoEngine.IsoSeekIndex(tArr, pArr, durUs)
    }

    /**
     * Parses the Blu-ray CLPI CPI/EP_map coarse keyframe table for the primary video stream.
     * Returns monotonically ordered (pts45k, spn) pairs where spn is the 192-byte packet index.
     */
    internal fun parseClpiEpMap(data: ByteArray): List<Pair<Long, Long>> {
        if (data.size < 40) return emptyList()
        if (data[0] != 'H'.code.toByte() || data[1] != 'D'.code.toByte() ||
            data[2] != 'M'.code.toByte() || data[3] != 'V'.code.toByte()
        ) return emptyList()
        KinoIsoNativeBridge.parseClpiEpMapFlat(data)?.let { flat ->
            if (flat.size >= 2) {
                val pairCount = flat.size / 2
                val out = ArrayList<Pair<Long, Long>>(pairCount)
                var i = 0
                while (i + 1 < flat.size) {
                    out.add(Pair(flat[i], flat[i + 1]))
                    i += 2
                }
                return out
            }
        }
        val cpiStartLong = u32beUnsigned(data, 16)
        if (cpiStartLong <= 0L || cpiStartLong + 8L > data.size.toLong()) return emptyList()
        val cpiStart = cpiStartLong.toInt()
        val cpiLenLong = u32beUnsigned(data, cpiStart)
        if (cpiLenLong <= 6L) return emptyList()
        val cpiEnd = min(data.size.toLong(), cpiStartLong + 4L + cpiLenLong).toInt()
        val cpiType = data[cpiStart + 5].toInt() and 0x0F
        if (cpiType != 1) return emptyList()
        val epMapStart = cpiStart + 6
        if (epMapStart + 2 > cpiEnd) return emptyList()
        val numStreams = data[epMapStart + 1].toInt() and 0xFF
        if (numStreams <= 0) return emptyList()
        var chosenCoarse = 0
        var chosenStreamOffset = -1
        var p = epMapStart + 2
        for (i in 0 until numStreams) {
            if (p + 12 > cpiEnd) break
            val pid = u16be(data, p)
            val b3 = data[p + 3].toInt() and 0xFF
            val b4 = data[p + 4].toInt() and 0xFF
            val b5 = data[p + 5].toInt() and 0xFF
            val streamType = (b3 ushr 2) and 0x0F
            val numCoarse = ((b3 and 0x03) shl 14) or (b4 shl 6) or ((b5 ushr 2) and 0x3F)
            val relAddr = u32be(data, p + 8)
            p += 12
            if (numCoarse > 0 && relAddr > 0 && (streamType == 1 || pid == 0x1011 || chosenStreamOffset < 0)) {
                chosenCoarse = numCoarse
                chosenStreamOffset = epMapStart + relAddr
                if (streamType == 1 || pid == 0x1011) break
            }
        }
        if (chosenStreamOffset < 0 || chosenCoarse <= 0 || chosenStreamOffset + 4 > cpiEnd) {
            return emptyList()
        }
        var c = chosenStreamOffset + 4
        val out = ArrayList<Pair<Long, Long>>(min(chosenCoarse, 4096))
        for (i in 0 until chosenCoarse) {
            if (c + 8 > cpiEnd) break
            val hi = u32beUnsigned(data, c)
            val spn = u32beUnsigned(data, c + 4)
            c += 8
            val ptsCoarse14 = hi and 0x3FFFL
            val pts45k = ptsCoarse14 shl 18
            out.add(Pair(pts45k, spn))
        }
        return out
    }

    internal fun mergeStreamMeta(
        primary: List<KinoIsoEngine.IsoStreamMeta>,
        secondary: List<KinoIsoEngine.IsoStreamMeta>
    ): List<KinoIsoEngine.IsoStreamMeta> {
        if (primary.isEmpty()) return secondary
        if (secondary.isEmpty()) return primary
        val byPid = secondary.associateBy { it.pid }
        val merged = primary.map { p ->
            val s = byPid[p.pid]
            if (s == null) p else KinoIsoEngine.IsoStreamMeta(
                pid = p.pid,
                languageCode = p.languageCode.ifEmpty { s.languageCode },
                codecName = p.codecName.ifEmpty { s.codecName },
                channelLayout = p.channelLayout.ifEmpty { s.channelLayout },
                role = p.role.ifEmpty { s.role }
            )
        }.toMutableList()
        val seenPids = merged.map { it.pid }.toHashSet()
        for (s in secondary) {
            if (s.pid !in seenPids) merged.add(s)
        }
        return merged
    }
}
