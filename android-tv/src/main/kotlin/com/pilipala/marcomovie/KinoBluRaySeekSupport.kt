/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor
import com.poixtig.kino.media.KinoIsoEngine
import java.io.IOException
import java.util.Arrays

/**
 * Blu-ray EP_map seek support, disguised-MP3 extractor ordering, and thread-safe ISO fallback
 * level cache extracted from [MoviePlayer].
 */
object KinoBluRaySeekSupport {
    private const val ISO_FALLBACK_TTL_MS = 300_000L
    private const val ISO_FALLBACK_MAX_ENTRIES = 32

    private val isoUrlFallbackLevels: LinkedHashMap<String, LongArray> =
        object : LinkedHashMap<String, LongArray>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LongArray>?): Boolean {
                return size > ISO_FALLBACK_MAX_ENTRIES
            }
        }

    @JvmStatic
    fun cachedIsoFallbackLevel(key: String?): Int {
        if (key.isNullOrEmpty()) return 0
        synchronized(isoUrlFallbackLevels) {
            return cachedIsoFallbackLevelLocked(key)
        }
    }

    private fun cachedIsoFallbackLevelLocked(key: String): Int {
        val rec = isoUrlFallbackLevels[key] ?: return 0
        if (rec.size < 2) return 0
        val now = SystemClock.elapsedRealtime()
        if (now - rec[1] > ISO_FALLBACK_TTL_MS) {
            isoUrlFallbackLevels.remove(key)
            return 0
        }
        return rec[0].toInt()
    }

    @JvmStatic
    fun rememberIsoFallbackLevel(key: String?, level: Int) {
        if (key.isNullOrEmpty() || level <= 0) return
        synchronized(isoUrlFallbackLevels) {
            val prev = cachedIsoFallbackLevelLocked(key)
            if (level > prev) {
                isoUrlFallbackLevels[key] = longArrayOf(level.toLong(), SystemClock.elapsedRealtime())
            }
        }
    }

    @JvmStatic
    fun lookupIsoFallbackLevel(mountedUrl: String?, sourceUri: Uri?): Int {
        var lvl = cachedIsoFallbackLevel(mountedUrl)
        if (sourceUri != null) {
            val raw = sourceUri.toString()
            lvl = maxOf(lvl, cachedIsoFallbackLevel(raw))
            lvl = maxOf(lvl, cachedIsoFallbackLevel(MediaDiskCache.cacheKeyFor(raw)))
        }
        val sig = KinoIsoEngine.getLastMountedSignature()
        if (!sig.isNullOrEmpty()) {
            lvl = maxOf(lvl, cachedIsoFallbackLevel(sig))
        }
        return lvl
    }

    @JvmStatic
    fun rememberIsoFallbackLevelAll(mountedUrl: String?, sourceUri: Uri?, level: Int) {
        if (level <= 0) return
        rememberIsoFallbackLevel(mountedUrl, level)
        if (sourceUri != null) {
            val raw = sourceUri.toString()
            rememberIsoFallbackLevel(raw, level)
            rememberIsoFallbackLevel(MediaDiskCache.cacheKeyFor(raw), level)
        }
        val sig = KinoIsoEngine.getLastMountedSignature()
        if (!sig.isNullOrEmpty()) {
            rememberIsoFallbackLevel(sig, level)
        }
    }

    @JvmStatic
    fun isStuckPlayerThrowable(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 5) {
            val name = cur.javaClass.simpleName
            if (name != null && name.contains("StuckPlayer")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    @JvmStatic
    fun injectBluRayTsExtractor(
        list: Array<Extractor>?,
        tsFlags: Int,
        preferBluRayTs: Boolean,
        bluRayAudioFallbackLevel: Int,
        multiPmtBluRay: Boolean,
        textTrackTranscodingEnabled: Boolean,
        subtitleParserFactory: SubtitleParser.Factory,
        isoSeekIndex: KinoIsoEngine.IsoSeekIndex?,
    ): Array<Extractor>? {
        if (list == null) return null
        val bluRayTs =
            TsExtractor(
                if (multiPmtBluRay) TsExtractor.MODE_MULTI_PMT else TsExtractor.MODE_SINGLE_PMT,
                if (textTrackTranscodingEnabled) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                subtitleParserFactory,
                TimestampAdjuster(0),
                BluRayTsPayloadReaderFactory(tsFlags, preferBluRayTs, bluRayAudioFallbackLevel),
                if (preferBluRayTs) 2 * 1024 * 1024 else 1024 * 1024,
            )
        val bluRayExtractor: Extractor =
            if (preferBluRayTs
                && isoSeekIndex != null
                && isoSeekIndex.timesUs != null
                && isoSeekIndex.timesUs.size >= 2
            ) {
                BluRaySeekMapExtractor(bluRayTs, isoSeekIndex)
            } else {
                bluRayTs
            }
        val out = ArrayList<Extractor>(list.size + 1)
        if (preferBluRayTs) {
            out.add(bluRayExtractor)
        }
        var replaced = preferBluRayTs
        for (ex in list) {
            if (ex is TsExtractor) {
                if (!replaced) {
                    out.add(bluRayExtractor)
                    replaced = true
                }
            } else {
                out.add(ex)
            }
        }
        if (!replaced) {
            out.add(bluRayExtractor)
        }
        return out.toTypedArray()
    }

    @JvmStatic
    fun reorderDisguisedMp3Extractors(list: Array<Extractor>?): Array<Extractor>? {
        if (list == null || list.size <= 1) return list
        if (!list[0].javaClass.simpleName.contains("Mp3")) return list
        val strictVideo = ArrayList<Extractor>(6)
        val rest = ArrayList<Extractor>(list.size)
        for (ex in list) {
            val name = ex.javaClass.simpleName
            if (name.contains("Mp4")
                || name.contains("Matroska")
                || name.contains("Mkv")
                || name.contains("Flv")
                || name.contains("Avi")
            ) {
                strictVideo.add(ex)
            } else {
                rest.add(ex)
            }
        }
        if (strictVideo.isEmpty()) return list
        val out = ArrayList<Extractor>(list.size)
        out.addAll(strictVideo)
        out.addAll(rest)
        return out.toTypedArray()
    }

    private class BluRayEpSeekMap(
        private val timesUs: LongArray?,
        private val positions: LongArray?,
        private val durationUs: Long,
    ) : SeekMap {
        override fun isSeekable(): Boolean {
            return timesUs != null && positions != null && timesUs.size >= 2 && timesUs.size == positions.size
        }

        override fun getDurationUs(): Long {
            return if (durationUs > 0L) durationUs else C.TIME_UNSET
        }

        override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
            if (timesUs == null || positions == null || timesUs.isEmpty() || timesUs.size != positions.size) {
                return SeekMap.SeekPoints(SeekPoint.START)
            }
            val idx = Arrays.binarySearch(timesUs, timeUs)
            if (idx >= 0) {
                val p = SeekPoint(timesUs[idx], positions[idx])
                return SeekMap.SeekPoints(p)
            }
            val ins = -(idx + 1)
            val left = maxOf(0, minOf(ins - 1, timesUs.size - 1))
            val first = SeekPoint(timesUs[left], positions[left])
            if (left + 1 < timesUs.size && timesUs[left] < timeUs) {
                val second = SeekPoint(timesUs[left + 1], positions[left + 1])
                return SeekMap.SeekPoints(first, second)
            }
            return SeekMap.SeekPoints(first)
        }
    }

    private class BluRaySeekMapExtractor(
        private val delegate: Extractor,
        private val seekIndex: KinoIsoEngine.IsoSeekIndex?,
    ) : Extractor {
        @Throws(IOException::class)
        override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)

        override fun init(output: ExtractorOutput) {
            delegate.init(
                object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)

                    override fun endTracks() = output.endTracks()

                    override fun seekMap(seekMap: SeekMap) {
                        val idx = seekIndex
                        if (idx != null
                            && idx.timesUs != null
                            && idx.positions != null
                            && idx.timesUs.size >= 2
                            && idx.timesUs.size == idx.positions.size
                        ) {
                            val dur = if (idx.durationUs > 0L) idx.durationUs else seekMap.durationUs
                            AppLog.i(
                                "BluRaySeek",
                                "EP_map SeekMap active: entries=${idx.timesUs.size} durMs=${dur / 1000L}",
                            )
                            output.seekMap(BluRayEpSeekMap(idx.timesUs, idx.positions, dur))
                        } else {
                            output.seekMap(seekMap)
                        }
                    }
                },
            )
        }

        @Throws(IOException::class)
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
            delegate.read(input, seekPosition)

        override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)

        override fun release() = delegate.release()
    }
}
