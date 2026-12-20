// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.media.KinoIsoEngine.MountPlan
import com.poixtig.kino.media.KinoIsoEngine.Segment
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

/**
 * Blu-ray (BDMV) and DVD (VIDEO_TS) ISO mount-plan builder extracted from [KinoIsoEngine]
 * in Stage 7.
 */
internal object KinoIsoPlanBuilder {

    internal fun parseIso(reader: IsoReader): MountPlan? {
        val fs = tryMountUdf(reader) ?: tryMountIso9660(reader) ?: return null
        return buildBdmvPlan(reader, fs) ?: buildDvdPlan(fs)
    }

    private fun buildBdmvPlan(reader: IsoReader, fs: IsoFs): MountPlan? {
        val streams = fs.listDir("BDMV/STREAM") ?: return null
        val streamMap = linkedMapOf<String, FsEntry>()
        for (e in streams) {
            if (!e.isDir && e.size > 0L) streamMap[e.name.uppercase(Locale.ROOT)] = e
        }
        if (streamMap.isEmpty()) return null

        val largestStream = streamMap.values
            .filter { it.name.uppercase(Locale.ROOT).endsWith(".M2TS") }
            .maxByOrNull { it.size }
        val largestStreamBytes = largestStream?.size ?: 0L
        val halfLargestBytes = largestStreamBytes / 2L
        val minFeatureTicks = 300L * 45_000L // 5 minutes at 45 kHz
        val fastFeatureTicks = 2400L * 45_000L // 40 minutes at 45 kHz — instant early-exit threshold
        val playlists = runCatching { fs.listDir("BDMV/PLAYLIST").orEmpty() }
            .getOrDefault(emptyList())
            .filter { !it.isDir && it.name.uppercase(Locale.ROOT).endsWith(".MPLS") && it.size in 58L..(4L * 1024L * 1024L) }
            .sortedWith(compareByDescending<FsEntry> {
                val upper = it.name.uppercase(Locale.ROOT)
                upper == "00800.MPLS" || upper == "00000.MPLS" || upper == "00001.MPLS"
            }.thenByDescending { it.size })
            .take(24)
        var bestClips: List<MplsClip>? = null
        var bestMplsName = ""
        var bestAudioStreams: List<KinoIsoEngine.IsoStreamMeta> = emptyList()
        var bestPgsStreams: List<KinoIsoEngine.IsoStreamMeta> = emptyList()
        var bestBytes = -1L
        var bestTicks = -1L

        fun considerPlaylist(p: FsEntry, info: MplsInfo) {
            if (info.clips.isEmpty() || !info.clips.all { streamMap.containsKey("${it.name}.M2TS") }) return
            val totalBytes = info.clips.map { it.name }.distinct().sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
            if (totalBytes <= 0L) return
            if (info.durationTicks < minFeatureTicks && totalBytes < halfLargestBytes) return
            if (largestStreamBytes >= 256L * 1024L * 1024L && totalBytes < halfLargestBytes) return
            val better = when {
                bestClips == null -> true
                totalBytes != bestBytes -> totalBytes > bestBytes
                else -> info.durationTicks > bestTicks
            }
            if (better) {
                bestBytes = totalBytes
                bestTicks = info.durationTicks
                bestClips = info.clips
                bestMplsName = p.name.uppercase(Locale.ROOT)
                bestAudioStreams = info.audioStreams
                bestPgsStreams = info.pgsStreams
            }
        }

        // Fast-path: probe canonical main-feature playlists first; exit immediately on a verified hit!
        var fastHit = false
        val remaining = mutableListOf<FsEntry>()
        for (p in playlists) {
            val up = p.name.uppercase(Locale.ROOT)
            if (!fastHit && (up == "00800.MPLS" || up == "00000.MPLS" || up == "00001.MPLS")) {
                val info = runCatching { KinoBlurayMetadataParser.parseMpls(fs.readFile(p)) }.getOrNull()
                if (info != null) {
                    considerPlaylist(p, info)
                    if (bestClips != null && bestBytes >= largestStreamBytes && bestTicks >= fastFeatureTicks) {
                        fastHit = true
                        break
                    }
                }
            } else {
                remaining.add(p)
            }
        }
        // Fallback: probe remaining top playlists in parallel (4-wide batches) instead of 256 serial HTTP calls.
        if (!fastHit && remaining.isNotEmpty()) {
            val parsedBatch = runBlocking(Dispatchers.IO) {
                remaining.chunked(4).flatMap { group ->
                    group.map { p ->
                        async {
                            p to runCatching { KinoBlurayMetadataParser.parseMpls(fs.readFile(p)) }.getOrNull()
                        }
                    }.awaitAll()
                }
            }
            for ((p, info) in parsedBatch) {
                if (info != null) considerPlaylist(p, info)
            }
        }
        val durationMinutes = if (bestTicks > 0L) (bestTicks / (45_000L * 60L)).toInt() else 0

        val chosen = mutableListOf<FsEntry>()
        val chosenTimings = mutableListOf<MplsClip?>()
        if (bestClips != null && bestBytes >= halfLargestBytes) {
            for (clip in bestClips!!) {
                streamMap["${clip.name}.M2TS"]?.let {
                    chosen.add(it)
                    chosenTimings.add(clip)
                }
            }
        }
        if (chosen.isEmpty() && largestStream != null) {
            bestMplsName = ""
            bestAudioStreams = emptyList()
            bestPgsStreams = emptyList()
            chosen.add(largestStream)
            chosenTimings.add(null)
        }
        // Only fetch CLIPINF when MPLS STN_table did not already provide audio/PGS metadata (saves HTTP round-trips).
        if (bestAudioStreams.isEmpty() || bestPgsStreams.isEmpty()) {
            val firstClipKey = chosen.firstOrNull()?.name?.uppercase(Locale.ROOT)?.removeSuffix(".M2TS").orEmpty()
            if (firstClipKey.isNotEmpty()) {
                val clpiEntry = runCatching { fs.listDir("BDMV/CLIPINF").orEmpty() }
                    .getOrDefault(emptyList())
                    .firstOrNull { !it.isDir && it.name.equals("$firstClipKey.CLPI", ignoreCase = true) && it.size in 40L..(4L * 1024L * 1024L) }
                if (clpiEntry != null) {
                    val clpiParsed = runCatching { KinoBlurayMetadataParser.parseClpiProgramInfo(fs.readFile(clpiEntry)) }.getOrNull()
                    if (clpiParsed != null) {
                        bestAudioStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestAudioStreams, clpiParsed.first)
                        bestPgsStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestPgsStreams, clpiParsed.second)
                    }
                }
            }
        }
        if (chosen.isEmpty()) return null
        val rawPlan = buildPlan("BDMV", "main.m2ts", "video/mp2t", chosen).copy(
            mplsName = bestMplsName,
            durationMinutes = durationMinutes,
            audioStreams = bestAudioStreams,
            pgsStreams = bestPgsStreams,
        )
        if (rawPlan.segments.isEmpty() || rawPlan.totalLength <= 0L) return null
        val syncProbe = KinoIsoEngine.probeM2tsSync(reader, rawPlan.segments)
        if (!syncProbe.isBdav192 && !syncProbe.isTs188) {
            throw IOException("疑似 AACS 加密原盘或扇区偏移异常 (first32=${syncProbe.first32Hex})")
        }
        if (!syncProbe.isBdav192) {
            return rawPlan.copy(
                videoCodecSummary = syncProbe.codecScan.videoCodecSummary,
                preferMpv = syncProbe.codecScan.preferMpv,
            )
        }
        val alignedSegments = mutableListOf<Segment>()
        val firstInTime45k = chosenTimings.firstOrNull()?.inTime45k ?: 0L
        var accDuration45k = 0L
        var cursor = 0L
        val clipMetaForEp = mutableListOf<Triple<String, Long, Pair<Long, Long>>>()
        val m2tsPacketSize = KinoIsoEngine.M2TS_PACKET_SIZE
        val syncScanPackets = KinoIsoEngine.SYNC_SCAN_PACKETS
        for ((idx, entry) in chosen.withIndex()) {
            val timing = chosenTimings.getOrNull(idx)
            val clipStartPacket = cursor / m2tsPacketSize.toLong()
            val clipStartAcc45k = accDuration45k
            val clipIn45k = timing?.inTime45k ?: 0L
            clipMetaForEp.add(
                Triple(
                    entry.name.uppercase(Locale.ROOT).removeSuffix(".M2TS"),
                    clipStartPacket,
                    Pair(clipStartAcc45k, clipIn45k)
                )
            )
            val shift90k = if (timing != null && chosen.size > 1 && timing.inTime45k > 0L) {
                ((accDuration45k + firstInTime45k) - timing.inTime45k) * 2L
            } else {
                0L
            }
            if (timing != null && timing.outTime45k > timing.inTime45k) {
                accDuration45k += (timing.outTime45k - timing.inTime45k)
            }
            val clipShift = if (idx == 0) {
                syncProbe.syncOffset.toLong()
            } else if (syncProbe.syncOffset == 0) {
                // Standard BDAV 192-byte clips all align at byte 0; skip redundant HTTP probes on seamless-branching discs!
                0L
            } else {
                val clipSegs = buildPlan("BDMV", entry.name, "video/mp2t", listOf(entry)).segments
                val clipBuf = ByteArray(m2tsPacketSize * syncScanPackets + m2tsPacketSize * 3)
                val clipGot = KinoIsoEngine.readRawSegments(reader, clipSegs, 0L, clipBuf, clipBuf.size)
                val found = if (clipGot >= 5 && (clipBuf[4].toInt() and 0xFF) == 0x47) {
                    0
                } else {
                    max(0, KinoIsoEngine.findBdav192SyncOffset(clipBuf, clipGot, m2tsPacketSize * syncScanPackets))
                }
                found.toLong()
            }
            var skip = clipShift
            var left = KinoIsoEngine.align192(max(0L, entry.size - clipShift))
            for (ext in entry.extents) {
                if (left <= 0L) break
                if (skip >= ext.length) {
                    skip -= ext.length
                    continue
                }
                val extStart = ext.isoOffset + skip
                val extAvail = ext.length - skip
                skip = 0L
                val take = min(left, extAvail)
                if (take <= 0L) continue
                val prev = alignedSegments.lastOrNull()
                if (prev != null &&
                    prev.shift90k == shift90k &&
                    prev.isoOffset + prev.length == extStart &&
                    prev.virtualEnd == cursor
                ) {
                    alignedSegments[alignedSegments.lastIndex] = prev.copy(
                        virtualEnd = cursor + take,
                        length = prev.length + take
                    )
                } else {
                    alignedSegments.add(Segment(cursor, cursor + take, extStart, take, shift90k))
                }
                cursor += take
                left -= take
            }
        }
        val packetCount = cursor / m2tsPacketSize.toLong()
        if (packetCount <= 0L) return rawPlan
        val totalLen188 = packetCount * 188L
        val seekIndex = runCatching {
            KinoBlurayMetadataParser.buildClpiSeekIndex(fs, clipMetaForEp, accDuration45k, totalLen188)
        }.getOrNull()
        return MountPlan(
            kind = "BDMV-TS",
            virtualName = "main.ts",
            mimeType = "video/mp2t",
            segments = alignedSegments,
            totalLength = totalLen188,
            bdav192 = true,
            rawTotalLength = packetCount * 192L,
            mplsName = bestMplsName,
            durationMinutes = durationMinutes,
            audioStreams = bestAudioStreams,
            pgsStreams = bestPgsStreams,
            seekIndex = seekIndex,
            videoCodecSummary = syncProbe.codecScan.videoCodecSummary,
            preferMpv = syncProbe.codecScan.preferMpv,
        )
    }

    private fun buildDvdPlan(fs: IsoFs): MountPlan? {
        val vobs = fs.listDir("VIDEO_TS") ?: return null
        val groups = linkedMapOf<String, MutableList<FsEntry>>()
        for (e in vobs) {
            if (e.isDir || e.size <= 0L) continue
            val up = e.name.uppercase(Locale.ROOT)
            if (up.startsWith("VTS_") && up.endsWith(".VOB") && up.length == 12 && !up.endsWith("_0.VOB")) {
                groups.getOrPut(up.substring(4, 6)) { mutableListOf() }.add(e)
            }
        }
        val best = groups.values.maxByOrNull { g -> g.sumOf { it.size } } ?: return null
        if (best.isEmpty()) return null
        best.sortBy { it.name.uppercase(Locale.ROOT) }
        return buildPlan("DVD", "main.vob", "video/mpeg", best)
    }

    private fun buildPlan(
        kind: String,
        virtualName: String,
        mime: String,
        entries: List<FsEntry>
    ): MountPlan {
        val segments = mutableListOf<Segment>()
        var cursor = 0L
        for (entry in entries) {
            var left = entry.size
            for (ext in entry.extents) {
                if (left <= 0L) break
                val take = min(left, ext.length)
                if (take <= 0L) continue
                segments.add(Segment(cursor, cursor + take, ext.isoOffset, take))
                cursor += take
                left -= take
            }
        }
        return MountPlan(kind, virtualName, mime, segments, cursor)
    }
}
