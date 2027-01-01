// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import com.poixtig.kino.media.KinoIsoEngine.IsoDiscManifest
import com.poixtig.kino.media.KinoIsoEngine.IsoPlaylistClipInfo
import com.poixtig.kino.media.KinoIsoEngine.IsoPlaylistItem
import com.poixtig.kino.media.KinoIsoEngine.IsoPlaylistRole
import com.poixtig.kino.media.KinoIsoEngine.IsoStreamMeta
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
 * Blu-ray (BDMV) and DVD (VIDEO_TS) ISO manifest scanner and mount-plan builder.
 * Supports full multi-playlist enumeration, deduplication, non-feature filtering,
 * Play-All vs. multi-episode clustering, and per-playlist virtual TS mounting.
 */
internal object KinoIsoPlanBuilder {
    private const val MAX_PLAYLIST_SCAN = 256
    private const val MIN_FEATURE_DURATION_MS = 3L * 60L * 1000L // 3 minutes
    private const val MIN_CLUSTER_EPISODE_MS = 12L * 60L * 1000L // 12 minutes for standard episodes
    private const val MIN_SHORT_EPISODE_MS = 5L * 60L * 1000L // 5 minutes for short-form series
    private const val MIN_FEATURE_BYTES = 16L * 1024L * 1024L // 16 MiB floor for non-tiny discs
    private const val MIN_SPLIT_PLAYALL_TOTAL_MS = 100L * 60L * 1000L // 100 minutes Play-All floor
    private const val MIN_SPLIT_EPISODE_SEG_MS = 20L * 60L * 1000L // 20 minutes per distinct segment
    private const val MOVIE_DOMINANT_MIN_MS = 60L * 60L * 1000L // 60 minutes movie main-feature floor
    private const val MOVIE_EDITION_MIN_RATIO_PCT = 75L // Same-movie editions stay >= 75% of primary duration
    private const val LONG_EXTRA_DOC_MIN_MS = 20L * 60L * 1000L // >= 20 min extras labeled as documentary/featurette
    private const val VIRTUAL_SEG_MARKER = "__SEG_"

    /**
     * Checks whether a candidate cluster of >= 2 playlists actually represents multiple seamless-branching
     * editions / language title-card variants of the same feature film rather than distinct TV episodes.
     */
    internal fun isSameMovieEditionsCluster(
        clusterMedianDurMs: Long,
        clipSets: List<Set<String>>,
    ): Boolean {
        if (clusterMedianDurMs < MOVIE_DOMINANT_MIN_MS || clipSets.size < 2) return false
        val base = clipSets[0]
        if (base.isEmpty()) return false
        var sharedCount = 0
        for (i in 1 until clipSets.size) {
            val other = clipSets[i]
            if (other.isEmpty()) continue
            val inter = base.count { it in other }
            val denom = max(1, min(base.size, other.size))
            if (inter * 100 >= denom * 50) sharedCount++
        }
        return sharedCount == clipSets.size - 1
    }

    /**
     * Checks whether virtual segment durations inside a single long playlist resemble uniform TV episodes
     * rather than a seamless-branching feature film with uneven clip lengths or short transition clips.
     */
    internal fun isUniformEpisodeSplit(
        totalClipCount: Int,
        longSegDursMs: List<Long>,
    ): Boolean {
        if (longSegDursMs.size < 2) return false
        val sorted = longSegDursMs.sorted()
        val median = sorted[sorted.size / 2]
        if (median < MIN_SPLIT_EPISODE_SEG_MS || median > 75L * 60L * 1000L) return false
        val low = (median * 65L) / 100L
        val high = (median * 135L) / 100L
        if (!sorted.all { it in low..high }) return false
        if (longSegDursMs.size >= 3) return true
        // For 2-segment split, require typical 35..75m episode length and clean clip structure
        return median >= 35L * 60L * 1000L && totalClipCount <= longSegDursMs.size + 1
    }

    /**
     * Detects looping interactive menu/background playlists that repeat the same 1..4 short clips
     * dozens or hundreds of times (e.g. 30x 1m walking loops or 502x 30s MPEG-2 menu loops).
     * Seamless-branching features use mostly distinct .m2ts clips and are never flagged.
     */
    internal fun isLoopingMenuPlaylist(clips: List<MplsClip>, uniqueClipCount: Int): Boolean {
        val total = clips.size
        if (total < 6 || uniqueClipCount <= 0) return false
        return (uniqueClipCount * 3 <= total) || (total >= 20 && uniqueClipCount <= 4)
    }

    private data class RawPlaylistCandidate(
        val mplsName: String,
        val mplsNumber: Int,
        val info: MplsInfo,
        val durationMs: Long,
        val totalBytes: Long,
        val signature: String,
        val firstClipNumber: Int,
        val clipNamesSet: Set<String>,
        val clipDurTicks: Map<String, Long>,
        val dominantClipName: String,
        val dominantClipSharePct: Long,
    ) {
        /** libbluray-style stream richness score: audio*2 + subtitles. */
        val streamRichnessScore: Int
            get() = info.audioStreams.size * 2 + info.pgsStreams.size
    }

    /**
     * Computes duration-weighted overlap percentage [0..100] between two playlists' clip maps.
     * Seamless-branching / regional title-card variants of the same movie share the bulk of their
     * runtime (>50%-98%), whereas distinct TV episodes on the same disc share 0%.
     */
    private fun weightedClipOverlapPct(
        a: RawPlaylistCandidate,
        b: RawPlaylistCandidate,
    ): Long {
        if (a.clipDurTicks.isEmpty() || b.clipDurTicks.isEmpty()) return 0L
        var totalA = 0L
        for (v in a.clipDurTicks.values) totalA += v
        var totalB = 0L
        for (v in b.clipDurTicks.values) totalB += v
        val denom = min(totalA, totalB)
        if (denom <= 0L) return 0L
        var shared = 0L
        for ((clip, durA) in a.clipDurTicks) {
            val durB = b.clipDurTicks[clip] ?: continue
            shared += min(durA, durB)
        }
        return (shared * 100L) / denom
    }

    private fun isSameMovieVariant(
        anchor: RawPlaylistCandidate,
        other: RawPlaylistCandidate,
    ): Boolean {
        if (anchor.durationMs < MOVIE_DOMINANT_MIN_MS || other.durationMs < MOVIE_DOMINANT_MIN_MS) {
            return false
        }
        val minDur = min(anchor.durationMs, other.durationMs)
        val maxDur = max(anchor.durationMs, other.durationMs)
        if (minDur <= 0L || (maxDur - minDur) * 100L > maxDur * 15L) {
            return false
        }
        if (anchor.dominantClipName.isNotEmpty() &&
            anchor.dominantClipName == other.dominantClipName &&
            min(anchor.dominantClipSharePct, other.dominantClipSharePct) >= 25L
        ) {
            return true
        }
        if (weightedClipOverlapPct(anchor, other) >= 50L) return true
        val inter = anchor.clipNamesSet.count { it in other.clipNamesSet }
        val denom = max(1, min(anchor.clipNamesSet.size, other.clipNamesSet.size))
        return inter * 100 >= denom * 50
    }

    private fun isSameMovieEditionsWeighted(
        clusterMedianDurMs: Long,
        cluster: List<RawPlaylistCandidate>,
    ): Boolean {
        if (clusterMedianDurMs < MOVIE_DOMINANT_MIN_MS || cluster.size < 2) return false
        val anchor = cluster.maxWithOrNull(
            compareBy<RawPlaylistCandidate> { it.streamRichnessScore }
                .thenBy { it.totalBytes }
                .thenBy { -it.mplsNumber }
        ) ?: return false
        val matched = cluster.count { it.mplsName != anchor.mplsName && isSameMovieVariant(anchor, it) }
        val peers = cluster.size - 1
        if (matched * 100 >= peers * 60) return true
        // Screen Pass / multi-region obfuscation: >= 4 near-identical duration playlists sharing
        // at least one substantive clip (>= 5 min) across the cluster.
        if (cluster.size >= 4) {
            val durs = cluster.map { it.durationMs }
            val minD = durs.minOrNull() ?: 0L
            val maxD = durs.maxOrNull() ?: 0L
            if (minD > 0L && (maxD - minD) * 100L <= maxD * 3L) {
                val clipFreq = HashMap<String, Int>()
                for (c in cluster) {
                    for ((clip, ticks) in c.clipDurTicks) {
                        if (ticks >= 5L * 60L * 45_000L) {
                            clipFreq[clip] = (clipFreq[clip] ?: 0) + 1
                        }
                    }
                }
                if (clipFreq.values.any { it >= 2 }) return true
            }
        }
        return false
    }

    internal fun parseIso(reader: IsoReader, requestedPlaylistId: String? = null): MountPlan? {
        val fs = tryMountUdf(reader) ?: tryMountIso9660(reader) ?: return null
        return buildBdmvPlan(reader, fs, requestedPlaylistId) ?: buildDvdPlan(fs)
    }

    internal fun scanManifest(reader: IsoReader, avdpSig: String): IsoDiscManifest? {
        val fs = tryMountUdf(reader) ?: tryMountIso9660(reader) ?: return null
        return scanBdmvManifest(fs, avdpSig)
    }

    internal fun scanBdmvManifest(fs: IsoFs, avdpSig: String): IsoDiscManifest? {
        val streams = fs.listDir("BDMV/STREAM") ?: return null
        val streamMap = linkedMapOf<String, FsEntry>()
        for (e in streams) {
            if (!e.isDir && e.size > 0L) streamMap[e.name.uppercase(Locale.ROOT)] = e
        }
        if (streamMap.isEmpty()) return null

        val allMplsEntries = runCatching { fs.listDir("BDMV/PLAYLIST").orEmpty() }
            .getOrDefault(emptyList())
            .filter {
                !it.isDir &&
                    it.name.uppercase(Locale.ROOT).endsWith(".MPLS") &&
                    it.size in 58L..(4L * 1024L * 1024L)
            }
            .sortedBy { it.name.uppercase(Locale.ROOT) }
        if (allMplsEntries.isEmpty()) return null

        val toScan = if (allMplsEntries.size <= MAX_PLAYLIST_SCAN) {
            allMplsEntries
        } else {
            // Safeguard for ScreenPass-obfuscated discs with 900+ fake playlists on 32-bit TVs
            allMplsEntries
                .sortedWith(compareByDescending<FsEntry> { it.size >= 128L }.thenBy { it.name.uppercase(Locale.ROOT) })
                .take(MAX_PLAYLIST_SCAN)
                .sortedBy { it.name.uppercase(Locale.ROOT) }
        }

        // 4-wide parallel fetch; raw bytes are discarded immediately after parseMpls to bound heap.
        val parsedPairs = runBlocking(Dispatchers.IO) {
            toScan.chunked(4).flatMap { group ->
                group.map { entry ->
                    async {
                        val parsed = runCatching {
                            val bytes = fs.readFile(entry)
                            KinoBlurayMetadataParser.parseMpls(bytes)
                        }.getOrNull()
                        entry to parsed
                    }
                }.awaitAll()
            }
        }

        val rawCandidates = ArrayList<RawPlaylistCandidate>(parsedPairs.size)
        for ((entry, info) in parsedPairs) {
            if (info == null || info.clips.isEmpty()) continue
            if (!info.clips.all { streamMap.containsKey("${it.name}.M2TS") }) continue
            val durationMs = if (info.durationTicks > 0L) (info.durationTicks * 1000L) / 45_000L else 0L
            val totalBytes = info.clips.map { it.name }.distinct().sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
            if (totalBytes <= 0L) continue
            val mplsName = entry.name.uppercase(Locale.ROOT)
            val sig = info.clips.joinToString("|") { c ->
                "${c.name}:${c.inTime45k / 45_000L}-${c.outTime45k / 45_000L}"
            }
            val clipDurTicks = LinkedHashMap<String, Long>(info.clips.size)
            var totalTicks = 0L
            for (c in info.clips) {
                val d = max(0L, c.outTime45k - c.inTime45k)
                clipDurTicks[c.name] = (clipDurTicks[c.name] ?: 0L) + d
                totalTicks += d
            }
            var domName = ""
            var domTicks = 0L
            for ((cn, ct) in clipDurTicks) {
                if (ct > domTicks) {
                    domTicks = ct
                    domName = cn
                }
            }
            val domSharePct = if (totalTicks > 0L) (domTicks * 100L) / totalTicks else 0L
            rawCandidates.add(
                RawPlaylistCandidate(
                    mplsName = mplsName,
                    mplsNumber = parseLeadingDigits(mplsName),
                    info = info,
                    durationMs = durationMs,
                    totalBytes = totalBytes,
                    signature = sig,
                    firstClipNumber = parseLeadingDigits(info.clips.first().name),
                    clipNamesSet = info.clips.map { it.name }.toHashSet(),
                    clipDurTicks = clipDurTicks,
                    dominantClipName = domName,
                    dominantClipSharePct = domSharePct,
                )
            )
        }
        if (rawCandidates.isEmpty()) return null

        val largestStreamBytes = streamMap.values
            .filter { it.name.uppercase(Locale.ROOT).endsWith(".M2TS") }
            .maxOfOrNull { it.size } ?: 0L

        // 1. Deduplicate identical clip-sequence + in/out playlists
        val bySignature = LinkedHashMap<String, MutableList<RawPlaylistCandidate>>()
        for (c in rawCandidates) {
            bySignature.getOrPut(c.signature) { ArrayList(2) }.add(c)
        }
        val uniqueCandidates = ArrayList<RawPlaylistCandidate>(bySignature.size)
        val duplicateCandidates = ArrayList<RawPlaylistCandidate>()
        for (group in bySignature.values) {
            group.sortWith(
                compareByDescending<RawPlaylistCandidate> { it.streamRichnessScore }
                    .thenBy { it.info.clips.size }
                    .thenBy { it.mplsNumber }
                    .thenBy { it.mplsName }
            )
            uniqueCandidates.add(group.first())
            for (i in 1 until group.size) {
                duplicateCandidates.add(group[i])
            }
        }

        // 2. Separate looping menus and obvious short/menu clips from substantive candidates
        val minBytesFloor = if (largestStreamBytes >= 128L * 1024L * 1024L) MIN_FEATURE_BYTES else 0L
        val substantive = ArrayList<RawPlaylistCandidate>()
        val extras = ArrayList<RawPlaylistCandidate>()
        val loopingMenus = ArrayList<RawPlaylistCandidate>()
        for (c in uniqueCandidates) {
            if (isLoopingMenuPlaylist(c.info.clips, c.clipNamesSet.size)) {
                loopingMenus.add(c)
            } else if (c.durationMs >= MIN_FEATURE_DURATION_MS && c.totalBytes >= minBytesFloor) {
                substantive.add(c)
            } else {
                extras.add(c)
            }
        }
        if (substantive.isEmpty()) {
            // Fallback: disc only has short clips, promote the longest non-looping clip first
            val longest = extras.maxByOrNull { it.durationMs } ?: loopingMenus.maxByOrNull { it.durationMs }
            if (longest != null) {
                extras.remove(longest)
                loopingMenus.remove(longest)
                substantive.add(longest)
            }
        }

        // 3. Detect Play-All playlists (superset of >= 2 episode-grade substantive playlists).
        // Ignore tiny scene-selection snippets so a seamless-branching feature film is never demoted to Play-All.
        val maxSubstantiveDurMs = substantive.maxOfOrNull { it.durationMs } ?: 0L
        val playAllChildFloorMs = if (maxSubstantiveDurMs >= MOVIE_DOMINANT_MIN_MS) {
            MIN_CLUSTER_EPISODE_MS
        } else {
            MIN_SHORT_EPISODE_MS
        }
        val playAllSet = HashSet<String>()
        for (p in substantive) {
            if (p.info.clips.size < 2) continue
            val contained = substantive.filter { other ->
                other.mplsName != p.mplsName &&
                    other.durationMs >= playAllChildFloorMs &&
                    other.clipNamesSet.isNotEmpty() &&
                    other.clipNamesSet.size < p.clipNamesSet.size &&
                    p.clipNamesSet.containsAll(other.clipNamesSet)
            }
            if (contained.size >= 2) {
                val sortedDur = contained.map { it.durationMs }.sorted()
                val medianDur = sortedDur[sortedDur.size / 2]
                val coveredClips = HashSet<String>()
                var sumDistinctDur = 0L
                for (c in contained) {
                    if (c.clipNamesSet.any { it !in coveredClips }) {
                        coveredClips.addAll(c.clipNamesSet)
                        sumDistinctDur += c.durationMs
                    }
                }
                val coversMajority = p.durationMs > 0L && (sumDistinctDur * 100L) >= (p.durationMs * 50L)
                if (medianDur > 0L && p.durationMs >= (medianDur * 17L) / 10L && coversMajority) {
                    playAllSet.add(p.mplsName)
                }
            }
        }

        val nonPlayAll = substantive.filter { it.mplsName !in playAllSet }

        // 4. Cluster similar-duration episodes on the same disc
        val clusterPool = nonPlayAll.filter { it.durationMs >= MIN_CLUSTER_EPISODE_MS }
            .ifEmpty { nonPlayAll.filter { it.durationMs >= MIN_SHORT_EPISODE_MS } }
        var bestCluster: List<RawPlaylistCandidate> = emptyList()
        if (clusterPool.size >= 2) {
            var bestScore = -1L
            for (anchor in clusterPool) {
                val low = (anchor.durationMs * 65L) / 100L
                val high = (anchor.durationMs * 135L) / 100L
                val members = clusterPool.filter { it.durationMs in low..high }
                if (members.size >= 2) {
                    val totalDur = members.sumOf { it.durationMs }
                    // Favor larger episode count first, then longer total duration
                    val score = members.size.toLong() * 1_000_000_000L + (totalDur / 1000L)
                    if (score > bestScore) {
                        bestScore = score
                        bestCluster = members
                    }
                }
            }
        }

        // 4b. Movie-First Dominance Gate (libbluray / Kodi style):
        // Prevent similar-length movie extras (e.g. 3x 18-min making-of featurettes) from hijacking
        // Episode 1..N while demoting the actual >= 60-min main movie into Extras.
        // Also prevent multi-edition / multi-language title-card variants of the same movie from becoming Episodes.
        if (bestCluster.size >= 2) {
            val clusterNames = bestCluster.map { it.mplsName }.toHashSet()
            val clusterDurs = bestCluster.map { it.durationMs }.sorted()
            val clusterMedianDur = clusterDurs[clusterDurs.size / 2]
            val clusterBytes = bestCluster.map { it.totalBytes }.sorted()
            val clusterMedianBytes = clusterBytes[clusterBytes.size / 2]
            val clusterMaxTracks = bestCluster.maxOf { it.info.audioStreams.size + it.info.pgsStreams.size }
            val hasDominantMovieOutside = nonPlayAll.any { cand ->
                cand.mplsName !in clusterNames &&
                    cand.durationMs >= MOVIE_DOMINANT_MIN_MS &&
                    cand.durationMs >= (clusterMedianDur * 165L) / 100L &&
                    (cand.totalBytes >= (clusterMedianBytes * 150L) / 100L ||
                        (cand.info.audioStreams.size + cand.info.pgsStreams.size) > clusterMaxTracks)
            }
            val isSameMovieEditions = isSameMovieEditionsCluster(
                clusterMedianDur,
                bestCluster.map { it.clipNamesSet },
            ) || isSameMovieEditionsWeighted(clusterMedianDur, bestCluster)
            if (hasDominantMovieOutside || isSameMovieEditions) {
                bestCluster = emptyList()
            }
        }

        val items = ArrayList<IsoPlaylistItem>(rawCandidates.size)
        val episodeNames = bestCluster.map { it.mplsName }.toHashSet()
        var featureCount = 0
        var hasMultipleEpisodes = false

        if (bestCluster.size >= 2) {
            hasMultipleEpisodes = true
            val orderedEpisodes = bestCluster.sortedWith(
                compareBy<RawPlaylistCandidate> { it.firstClipNumber }
                    .thenBy { it.mplsNumber }
                    .thenBy { it.mplsName }
            )
            orderedEpisodes.forEachIndexed { idx, c ->
                items.add(toPlaylistItem(c, "第 ${idx + 1} 集", IsoPlaylistRole.EPISODE))
            }
            featureCount = orderedEpisodes.size

            // Play-All playlists go right after episodes as an explicit option
            val orderedPlayAll = substantive
                .filter { it.mplsName in playAllSet }
                .sortedWith(compareByDescending<RawPlaylistCandidate> { it.durationMs }.thenBy { it.mplsNumber })
            for (p in orderedPlayAll) {
                items.add(toPlaylistItem(p, "全碟连播 (Play All)", IsoPlaylistRole.PLAY_ALL))
            }

            // Remaining substantive items outside episode cluster become extras
            val remaining = nonPlayAll
                .filter { it.mplsName !in episodeNames }
                .sortedByDescending { it.durationMs }
            for (r in remaining) {
                val label = if (r.durationMs >= LONG_EXTRA_DOC_MIN_MS) "花絮 · 纪录片" else "花絮 · 短片"
                items.add(toPlaylistItem(r, label, IsoPlaylistRole.EXTRA))
            }
        } else {
            // Movie disc (single main feature or multi-edition cut) or non-clustered multi-title disc.
            // Rank primary movie by >=60m dominance, then duration + bytes + audio/subtitle track richness.
            val orderedFeatures = nonPlayAll.sortedWith(
                compareByDescending<RawPlaylistCandidate> { it.durationMs >= MOVIE_DOMINANT_MIN_MS }
                    .thenByDescending { it.durationMs / 60_000L } // 1-minute buckets so track/byte richness breaks ties
                    .thenByDescending { it.streamRichnessScore }
                    .thenByDescending { it.totalBytes }
                    .thenBy { it.info.clips.size }
                    .thenByDescending { it.durationMs }
                    .thenBy { it.mplsNumber }
            )
            val primaryDur = orderedFeatures.firstOrNull()?.durationMs ?: 0L
            val isMovieDisc = primaryDur >= MOVIE_DOMINANT_MIN_MS
            val rawSubstantialFeatures = if (isMovieDisc) {
                // On a movie disc, only peer editions (>= 75% of primary movie duration) belong in Main Feature;
                // 20..55m documentaries and making-of clips are strictly classified into Extras.
                orderedFeatures.filter {
                    it.durationMs >= (primaryDur * MOVIE_EDITION_MIN_RATIO_PCT) / 100L
                }.ifEmpty { orderedFeatures.take(1) }
            } else {
                orderedFeatures.filter {
                    it.durationMs >= LONG_EXTRA_DOC_MIN_MS ||
                        (primaryDur > 0L && it.durationMs >= (primaryDur * 60L) / 100L)
                }.ifEmpty { orderedFeatures.take(1) }
            }

            // Collapse duplicate seamless-branching / Screen-Pass variants of the same movie into
            // the single highest-scoring primary feature, tucking redundant clones into Extras.
            val collapsedMovieBranches = ArrayList<RawPlaylistCandidate>()
            val substantialFeatures = if (isMovieDisc && rawSubstantialFeatures.size >= 2) {
                val kept = ArrayList<RawPlaylistCandidate>(rawSubstantialFeatures.size)
                for (cand in rawSubstantialFeatures) {
                    val isNearClone = kept.any { anchor ->
                        val durDiffMs = kotlin.math.abs(anchor.durationMs - cand.durationMs)
                        val sameApproxLength = durDiffMs <= 30_000L ||
                            (anchor.durationMs > 0L && durDiffMs * 100L <= anchor.durationMs * 2L)
                        isSameMovieVariant(anchor, cand) && sameApproxLength
                    }
                    if (isNearClone) {
                        collapsedMovieBranches.add(cand)
                    } else {
                        kept.add(cand)
                    }
                }
                kept.ifEmpty { rawSubstantialFeatures.take(1) }
            } else {
                rawSubstantialFeatures
            }

            val featureIds = substantialFeatures.map { it.mplsName }.toHashSet()
            val collapsedBranchIds = collapsedMovieBranches.map { it.mplsName }.toHashSet()
            hasMultipleEpisodes = substantialFeatures.size >= 2
            featureCount = substantialFeatures.size
            if (substantialFeatures.size == 1) {
                val single = substantialFeatures[0]
                val longSegments =
                    if (single.durationMs >= MIN_SPLIT_PLAYALL_TOTAL_MS && single.info.clips.size >= 2) {
                        val seenSegClips = HashSet<String>()
                        single.info.clips.mapIndexedNotNull { idx, clip ->
                            val segDurMs =
                                if (clip.outTime45k > clip.inTime45k) {
                                    ((clip.outTime45k - clip.inTime45k) * 1000L) / 45_000L
                                } else {
                                    0L
                                }
                            if (segDurMs >= MIN_SPLIT_EPISODE_SEG_MS && seenSegClips.add(clip.name)) {
                                Triple(idx, clip, segDurMs)
                            } else {
                                null
                            }
                        }
                    } else {
                        emptyList()
                    }
                if (isUniformEpisodeSplit(single.info.clips.size, longSegments.map { it.third })) {
                    hasMultipleEpisodes = true
                    featureCount = longSegments.size
                    longSegments.forEachIndexed { epIdx, (segIdx, clip, segDurMs) ->
                        val segBytes = streamMap["${clip.name}.M2TS"]?.size ?: 0L
                        items.add(
                            IsoPlaylistItem(
                                mplsName = "${single.mplsName}$VIRTUAL_SEG_MARKER$segIdx",
                                displayLabel = "第 ${epIdx + 1} 集",
                                role = IsoPlaylistRole.EPISODE,
                                durationMs = segDurMs,
                                totalBytes = segBytes,
                                clips = listOf(
                                    IsoPlaylistClipInfo(
                                        name = clip.name,
                                        inTimeMs = (clip.inTime45k * 1000L) / 45_000L,
                                        outTimeMs = (clip.outTime45k * 1000L) / 45_000L,
                                    )
                                ),
                                audioCount = single.info.audioStreams.size,
                                subtitleCount = single.info.pgsStreams.size,
                                videoSummary = single.info.videoSummary,
                                isMultiAngle = single.info.isMultiAngle,
                                numAngles = single.info.numAngles,
                                audioSummary = summarizeStreamLangs(single.info.audioStreams),
                                subtitleSummary = summarizeStreamLangs(single.info.pgsStreams),
                            )
                        )
                    }
                    items.add(toPlaylistItem(single, "全碟连播 (Play All)", IsoPlaylistRole.PLAY_ALL))
                } else {
                    items.add(toPlaylistItem(single, "主正片", IsoPlaylistRole.FEATURE))
                }
            } else if (isMovieDisc) {
                substantialFeatures.forEachIndexed { idx, c ->
                    val label = if (idx == 0) "主正片" else "主正片 · 版本 ${idx + 1}"
                    items.add(toPlaylistItem(c, label, IsoPlaylistRole.FEATURE))
                }
            } else {
                val displayOrdered = substantialFeatures.sortedWith(
                    compareBy<RawPlaylistCandidate> { it.firstClipNumber }.thenBy { it.mplsNumber }
                )
                displayOrdered.forEachIndexed { idx, c ->
                    items.add(toPlaylistItem(c, "Title ${idx + 1}", IsoPlaylistRole.FEATURE))
                }
            }
            for (p in substantive.filter { it.mplsName in playAllSet }.sortedByDescending { it.durationMs }) {
                items.add(toPlaylistItem(p, "全碟连播 (Play All)", IsoPlaylistRole.PLAY_ALL))
            }
            for (b in collapsedMovieBranches) {
                items.add(toPlaylistItem(b, "其他版本 · 同片分支", IsoPlaylistRole.EXTRA))
            }
            for (r in orderedFeatures.filter { it.mplsName !in featureIds && it.mplsName !in collapsedBranchIds }) {
                val extraLabel = if (r.durationMs >= LONG_EXTRA_DOC_MIN_MS) "花絮 · 纪录片" else "花絮 · 短片"
                items.add(toPlaylistItem(r, extraLabel, IsoPlaylistRole.EXTRA))
            }
        }

        for (e in extras.sortedByDescending { it.durationMs }) {
            items.add(toPlaylistItem(e, "短片 / 菜单", IsoPlaylistRole.EXTRA))
        }
        for (m in loopingMenus.sortedBy { it.mplsNumber }) {
            items.add(toPlaylistItem(m, "菜单循环 / 背景", IsoPlaylistRole.EXTRA))
        }
        for (d in duplicateCandidates.sortedBy { it.mplsNumber }) {
            items.add(toPlaylistItem(d, "重复列表", IsoPlaylistRole.DUPLICATE))
        }

        val defaultId = items.firstOrNull { it.role == IsoPlaylistRole.EPISODE }?.mplsName
            ?: items.firstOrNull { it.role == IsoPlaylistRole.FEATURE }?.mplsName
            ?: items.firstOrNull { it.role == IsoPlaylistRole.PLAY_ALL }?.mplsName
            ?: items.firstOrNull()?.mplsName
            ?: ""

        return IsoDiscManifest(
            kind = "BDMV",
            avdpSig = avdpSig,
            defaultPlaylistId = defaultId,
            playlists = items,
            featureCount = featureCount,
            hasMultipleEpisodes = hasMultipleEpisodes,
        )
    }

    private fun toPlaylistItem(
        c: RawPlaylistCandidate,
        label: String,
        role: IsoPlaylistRole
    ): IsoPlaylistItem {
        val clipInfos = c.info.clips.map { clip ->
            IsoPlaylistClipInfo(
                name = clip.name,
                inTimeMs = (clip.inTime45k * 1000L) / 45_000L,
                outTimeMs = (clip.outTime45k * 1000L) / 45_000L,
            )
        }
        return IsoPlaylistItem(
            mplsName = c.mplsName,
            displayLabel = label,
            role = role,
            durationMs = c.durationMs,
            totalBytes = c.totalBytes,
            clips = clipInfos,
            audioCount = c.info.audioStreams.size,
            subtitleCount = c.info.pgsStreams.size,
            videoSummary = c.info.videoSummary,
            isMultiAngle = c.info.isMultiAngle,
            numAngles = c.info.numAngles,
            audioSummary = summarizeStreamLangs(c.info.audioStreams),
            subtitleSummary = summarizeStreamLangs(c.info.pgsStreams),
        )
    }

    private fun summarizeStreamLangs(streams: List<IsoStreamMeta>): String {
        if (streams.isEmpty()) return ""
        return streams.mapNotNull { it.languageCode.trim().takeIf { l -> l.isNotEmpty() } }
            .distinct()
            .take(4)
            .joinToString("/")
    }

    private fun parseLeadingDigits(name: String): Int {
        var acc = 0
        var any = false
        for (ch in name) {
            if (ch in '0'..'9') {
                acc = acc * 10 + (ch - '0')
                any = true
            } else if (any) {
                break
            }
        }
        return if (any) acc else Int.MAX_VALUE
    }

    private fun buildBdmvPlan(
        reader: IsoReader,
        fs: IsoFs,
        requestedPlaylistId: String?
    ): MountPlan? {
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

        var bestClips: List<MplsClip>? = null
        var bestMplsName = ""
        var bestAudioStreams: List<IsoStreamMeta> = emptyList()
        var bestPgsStreams: List<IsoStreamMeta> = emptyList()
        var bestBytes = -1L
        var bestTicks = -1L

        val playlistDir = runCatching { fs.listDir("BDMV/PLAYLIST").orEmpty() }
            .getOrDefault(emptyList())
            .filter { !it.isDir && it.name.uppercase(Locale.ROOT).endsWith(".MPLS") && it.size in 58L..(4L * 1024L * 1024L) }

        val normalizedReq = requestedPlaylistId?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (normalizedReq.isNotEmpty()) {
            val segPos = normalizedReq.indexOf(VIRTUAL_SEG_MARKER)
            val baseReq = if (segPos > 0) normalizedReq.substring(0, segPos) else normalizedReq
            val requestedSegIdx = if (segPos > 0) normalizedReq.substring(segPos + VIRTUAL_SEG_MARKER.length).toIntOrNull() else null
            val targetName = if (baseReq.endsWith(".MPLS")) baseReq else "$baseReq.MPLS"
            val targetEntry = playlistDir.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
            if (targetEntry != null) {
                val info = runCatching { KinoBlurayMetadataParser.parseMpls(fs.readFile(targetEntry)) }.getOrNull()
                if (info != null && info.clips.isNotEmpty()) {
                    if (requestedSegIdx != null && requestedSegIdx in info.clips.indices) {
                        val segClip = info.clips[requestedSegIdx]
                        if (streamMap.containsKey("${segClip.name}.M2TS")) {
                            bestClips = listOf(segClip)
                            bestMplsName = "${targetEntry.name.uppercase(Locale.ROOT)}$VIRTUAL_SEG_MARKER$requestedSegIdx"
                            bestAudioStreams = info.audioStreams
                            bestPgsStreams = info.pgsStreams
                            bestTicks = max(0L, segClip.outTime45k - segClip.inTime45k)
                            bestBytes = streamMap["${segClip.name}.M2TS"]?.size ?: 0L
                        }
                    } else if (info.clips.all { streamMap.containsKey("${it.name}.M2TS") }) {
                        bestClips = info.clips
                        bestMplsName = targetEntry.name.uppercase(Locale.ROOT)
                        bestAudioStreams = info.audioStreams
                        bestPgsStreams = info.pgsStreams
                        bestTicks = info.durationTicks
                        bestBytes = info.clips.map { it.name }.distinct().sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
                    }
                }
            }
        }

        if (bestClips == null) {
            val minFeatureTicks = 300L * 45_000L // 5 minutes at 45 kHz
            val fastFeatureTicks = 2400L * 45_000L // 40 minutes at 45 kHz
            val playlists = playlistDir
                .sortedWith(compareByDescending<FsEntry> {
                    val upper = it.name.uppercase(Locale.ROOT)
                    upper == "00800.MPLS" || upper == "00000.MPLS" || upper == "00001.MPLS"
                }.thenByDescending { it.size })
                .take(24)

            fun considerPlaylist(p: FsEntry, info: MplsInfo) {
                if (info.clips.isEmpty() || !info.clips.all { streamMap.containsKey("${it.name}.M2TS") }) return
                val distinctClipNames = info.clips.map { it.name }.distinct()
                if (isLoopingMenuPlaylist(info.clips, distinctClipNames.size)) return
                val totalBytes = distinctClipNames.sumOf { streamMap["$it.M2TS"]?.size ?: 0L }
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
        }

        val durationMinutes = if (bestTicks > 0L) (bestTicks / (45_000L * 60L)).toInt() else 0

        val chosen = mutableListOf<FsEntry>()
        val chosenTimings = mutableListOf<MplsClip?>()
        val allowAnySize = normalizedReq.isNotEmpty()
        val clips = bestClips
        if (clips != null && (allowAnySize || bestBytes >= halfLargestBytes)) {
            for (clip in clips) {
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

        val clpiByName = HashMap<String, FsEntry>()
        val clpiDir = runCatching { fs.listDir("BDMV/CLIPINF").orEmpty() }.getOrDefault(emptyList())
        for (e in clpiDir) {
            if (!e.isDir && e.size in 40L..(4L * 1024L * 1024L)) {
                clpiByName[e.name.uppercase(Locale.ROOT)] = e
            }
        }

        // Preload CLPI EP_maps (and ProgramInfo for clip 0 when needed) once to avoid duplicate HTTP reads.
        val distinctClipKeys = chosen.map { it.name.uppercase(Locale.ROOT).removeSuffix(".M2TS") }.distinct()
        val preloadedEpMaps = HashMap<String, List<Pair<Long, Long>>>(distinctClipKeys.size)
        val needClpiProgram = bestAudioStreams.isEmpty() || bestPgsStreams.isEmpty()
        val firstClipKey = distinctClipKeys.firstOrNull().orEmpty()
        if (distinctClipKeys.size <= 64 && clpiByName.isNotEmpty()) {
            val clpiLoaded = runBlocking(Dispatchers.IO) {
                distinctClipKeys.chunked(4).flatMap { group ->
                    group.map { key ->
                        async {
                            val entry = clpiByName["$key.CLPI"] ?: return@async Triple(key, emptyList<Pair<Long, Long>>(), null)
                            val raw = runCatching { fs.readFile(entry) }.getOrNull() ?: return@async Triple(key, emptyList<Pair<Long, Long>>(), null)
                            val ep = runCatching { KinoBlurayMetadataParser.parseClpiEpMap(raw) }.getOrDefault(emptyList())
                            val prog = if (needClpiProgram && key == firstClipKey) {
                                runCatching { KinoBlurayMetadataParser.parseClpiProgramInfo(raw) }.getOrNull()
                            } else {
                                null
                            }
                            Triple(key, ep, prog)
                        }
                    }.awaitAll()
                }
            }
            for ((key, ep, prog) in clpiLoaded) {
                if (ep.isNotEmpty()) preloadedEpMaps[key] = ep
                if (prog != null) {
                    bestAudioStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestAudioStreams, prog.first)
                    bestPgsStreams = KinoBlurayMetadataParser.mergeStreamMeta(bestPgsStreams, prog.second)
                }
            }
        }

        if (chosen.isEmpty()) return null
        val virtualBase = if (bestMplsName.isNotEmpty()) bestMplsName.replace(".MPLS", "").lowercase(Locale.ROOT) else "main"
        val rawPlan = buildPlan("BDMV", "$virtualBase.m2ts", "video/mp2t", chosen).copy(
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
        val clipMetaForEp = mutableListOf<ClipSeekMeta>()
        val m2tsPacketSize = KinoIsoEngine.M2TS_PACKET_SIZE
        val syncScanPackets = KinoIsoEngine.SYNC_SCAN_PACKETS
        for ((idx, entry) in chosen.withIndex()) {
            val timing = chosenTimings.getOrNull(idx)
            val clipKey = entry.name.uppercase(Locale.ROOT).removeSuffix(".M2TS")
            val clipStartPacket = cursor / m2tsPacketSize.toLong()
            val clipStartAcc45k = accDuration45k
            val clipIn45k = timing?.inTime45k ?: 0L
            val clipOut45k = timing?.outTime45k ?: 0L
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
            val fullAlignedBytes = KinoIsoEngine.align192(max(0L, entry.size - clipShift))
            val totalPackets = fullAlignedBytes / m2tsPacketSize.toLong()
            val trimRange = if (timing != null && timing.outTime45k > timing.inTime45k) {
                KinoBlurayMetadataParser.resolveTrimmedSpnRange(
                    epList = preloadedEpMaps[clipKey].orEmpty(),
                    inTime45k = timing.inTime45k,
                    outTime45k = timing.outTime45k,
                    totalPackets = totalPackets,
                )
            } else {
                null
            }
            val trimStartSpn = trimRange?.first ?: 0L
            val trimEndSpn = trimRange?.second ?: totalPackets
            clipMetaForEp.add(
                ClipSeekMeta(
                    clipKey = clipKey,
                    startPacket = clipStartPacket,
                    acc45k = clipStartAcc45k,
                    in45k = clipIn45k,
                    out45k = clipOut45k,
                    trimStartSpn = trimStartSpn,
                    trimEndSpn = trimEndSpn,
                )
            )
            var skip = clipShift + trimStartSpn * m2tsPacketSize.toLong()
            var left = (trimEndSpn - trimStartSpn) * m2tsPacketSize.toLong()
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
            KinoBlurayMetadataParser.buildClpiSeekIndex(
                fs = fs,
                clipMeta = clipMetaForEp,
                totalDuration45k = accDuration45k,
                totalLen188 = totalLen188,
                preloadedEpMaps = preloadedEpMaps,
            )
        }.getOrNull()
        return MountPlan(
            kind = "BDMV-TS",
            virtualName = "$virtualBase.ts",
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
