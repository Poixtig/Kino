// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Two-tier (in-memory + atomic on-disk JSON) cache for parsed Blu-ray/DVD ISO
 * [KinoIsoEngine.MountPlan] and [KinoIsoEngine.IsoDiscManifest] objects, keyed by normalized
 * source URI + AVDP/PVD signature (+ playlist ID for mount plans) so repeated opens and episode
 * switches skip remote UDF/ISO-9660 directory traversal and full MPLS scans.
 */
internal object KinoIsoPlanCache {
    private const val SECTOR_SIZE = 2048
    private const val MEMORY_TTL_MS = 60L * 60L * 1000L
    private const val MEMORY_MAX_ENTRIES = 32
    private const val MANIFEST_MEMORY_MAX = 12
    private const val DISK_TTL_MS = 24L * 60L * 60L * 1000L
    private const val DISK_MAX_FILES = 96
    private const val SCHEMA_VERSION = 3

    private data class CachedIsoPlan(
        val plan: KinoIsoEngine.MountPlan,
        val cachedAtMs: Long,
    )

    private data class CachedManifest(
        val manifest: KinoIsoEngine.IsoDiscManifest,
        val cachedAtMs: Long,
    )

    @Volatile
    private var planCacheDir: File? = null

    private val memoryCache = ConcurrentHashMap<String, CachedIsoPlan>()
    private val manifestMemoryCache = ConcurrentHashMap<String, CachedManifest>()

    fun setPlanCacheDir(dir: File?) {
        if (dir != null) {
            runCatching { if (!dir.exists()) dir.mkdirs() }
            planCacheDir = dir
        }
    }

    fun hasPlanCacheDir(): Boolean = planCacheDir != null

    fun peekMemory(cacheKey: String): KinoIsoEngine.MountPlan? {
        val hit = memoryCache[cacheKey] ?: return null
        if (System.currentTimeMillis() - hit.cachedAtMs > MEMORY_TTL_MS) {
            memoryCache.remove(cacheKey, hit)
            return null
        }
        return hit.plan
    }

    fun storeMemory(cacheKey: String, plan: KinoIsoEngine.MountPlan) {
        if (memoryCache.size >= MEMORY_MAX_ENTRIES) {
            var oldestKey: String? = null
            var oldestTime = Long.MAX_VALUE
            for (entry in memoryCache.entries) {
                if (entry.value.cachedAtMs < oldestTime) {
                    oldestTime = entry.value.cachedAtMs
                    oldestKey = entry.key
                }
            }
            if (oldestKey != null) memoryCache.remove(oldestKey)
        }
        memoryCache[cacheKey] = CachedIsoPlan(plan, System.currentTimeMillis())
    }

    fun peekManifestMemory(cacheKey: String): KinoIsoEngine.IsoDiscManifest? {
        val hit = manifestMemoryCache[cacheKey] ?: return null
        if (System.currentTimeMillis() - hit.cachedAtMs > MEMORY_TTL_MS) {
            manifestMemoryCache.remove(cacheKey, hit)
            return null
        }
        return hit.manifest
    }

    fun storeManifestMemory(cacheKey: String, manifest: KinoIsoEngine.IsoDiscManifest) {
        if (manifestMemoryCache.size >= MANIFEST_MEMORY_MAX) {
            var oldestKey: String? = null
            var oldestTime = Long.MAX_VALUE
            for (entry in manifestMemoryCache.entries) {
                if (entry.value.cachedAtMs < oldestTime) {
                    oldestTime = entry.value.cachedAtMs
                    oldestKey = entry.key
                }
            }
            if (oldestKey != null) manifestMemoryCache.remove(oldestKey)
        }
        manifestMemoryCache[cacheKey] = CachedManifest(manifest, System.currentTimeMillis())
    }

    fun clearMemory() {
        memoryCache.clear()
        manifestMemoryCache.clear()
    }

    fun readIsoSignature(reader: IsoReader): String {
        return runCatching {
            val buf = ByteArray(16)
            val n = reader.readAt(256L * SECTOR_SIZE, buf, 0, 16)
            if (n >= 6) {
                KinoIsoEngine.formatHex32(buf, n)
            } else {
                val n2 = reader.readAt(16L * SECTOR_SIZE, buf, 0, 16)
                if (n2 >= 6) KinoIsoEngine.formatHex32(buf, n2) else ""
            }
        }.getOrDefault("")
    }

    private fun hashUriKey(uri: Uri, suffix: String): String? {
        val path = uri.path.orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (path.isEmpty()) return null
        val raw = "$host|$path|$suffix"
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val d = md.digest(raw.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(d.size * 2)
            for (b in d) sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
            sb.toString()
        } catch (_: Throwable) {
            Integer.toHexString(raw.hashCode())
        }
    }

    private fun diskPlanFile(uri: Uri, playlistId: String?): File? {
        val dir = planCacheDir ?: return null
        val normPl = playlistId?.trim()?.uppercase(Locale.ROOT).orEmpty().ifEmpty { "DEFAULT" }
        val hash = hashUriKey(uri, "plan:$normPl") ?: return null
        return File(dir, "$hash.json")
    }

    private fun diskManifestFile(uri: Uri): File? {
        val dir = planCacheDir ?: return null
        val hash = hashUriKey(uri, "manifest") ?: return null
        return File(dir, "${hash}_manifest.json")
    }

    fun loadDiskManifest(uri: Uri, expectedSig: String): KinoIsoEngine.IsoDiscManifest? {
        if (expectedSig.isEmpty()) return null
        val file = diskManifestFile(uri) ?: return null
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > DISK_TTL_MS) {
            runCatching { file.delete() }
            return null
        }
        return runCatching {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            if (obj.optString("avdpSig", "") != expectedSig) return@runCatching null
            if (obj.optInt("schemaVersion", 1) < SCHEMA_VERSION) return@runCatching null
            val arr = obj.optJSONArray("playlists") ?: return@runCatching null
            val playlists = ArrayList<KinoIsoEngine.IsoPlaylistItem>(arr.length())
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                val role = runCatching {
                    KinoIsoEngine.IsoPlaylistRole.valueOf(p.optString("role", "FEATURE"))
                }.getOrDefault(KinoIsoEngine.IsoPlaylistRole.FEATURE)
                val clipsArr = p.optJSONArray("clips")
                val clips = ArrayList<KinoIsoEngine.IsoPlaylistClipInfo>(clipsArr?.length() ?: 0)
                if (clipsArr != null) {
                    for (ci in 0 until clipsArr.length()) {
                        val c = clipsArr.getJSONObject(ci)
                        clips.add(
                            KinoIsoEngine.IsoPlaylistClipInfo(
                                name = c.optString("n", ""),
                                inTimeMs = c.optLong("in", 0L),
                                outTimeMs = c.optLong("out", 0L),
                            )
                        )
                    }
                }
                playlists.add(
                    KinoIsoEngine.IsoPlaylistItem(
                        mplsName = p.optString("mpls", ""),
                        displayLabel = p.optString("label", ""),
                        role = role,
                        durationMs = p.optLong("durMs", 0L),
                        totalBytes = p.optLong("bytes", 0L),
                        clips = clips,
                        audioCount = p.optInt("ac", 0),
                        subtitleCount = p.optInt("sc", 0),
                        videoSummary = p.optString("vs", ""),
                        isMultiAngle = p.optBoolean("ma", false),
                        numAngles = p.optInt("na", 1),
                        audioSummary = p.optString("as", ""),
                        subtitleSummary = p.optString("ss", ""),
                    )
                )
            }
            if (playlists.isEmpty()) return@runCatching null
            KinoIsoEngine.IsoDiscManifest(
                kind = obj.optString("kind", "BDMV"),
                avdpSig = expectedSig,
                defaultPlaylistId = obj.optString("defaultPlaylistId", ""),
                playlists = playlists,
                featureCount = obj.optInt("featureCount", 0),
                hasMultipleEpisodes = obj.optBoolean("hasMultipleEpisodes", false),
            )
        }.getOrNull()
    }

    fun saveDiskManifest(uri: Uri, avdpSig: String, manifest: KinoIsoEngine.IsoDiscManifest) {
        if (avdpSig.isEmpty()) return
        val file = diskManifestFile(uri) ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val arr = JSONArray()
            for (item in manifest.playlists) {
                val clipsArr = JSONArray()
                for (c in item.clips) {
                    clipsArr.put(
                        JSONObject()
                            .put("n", c.name)
                            .put("in", c.inTimeMs)
                            .put("out", c.outTimeMs)
                    )
                }
                arr.put(
                    JSONObject()
                        .put("mpls", item.mplsName)
                        .put("label", item.displayLabel)
                        .put("role", item.role.name)
                        .put("durMs", item.durationMs)
                        .put("bytes", item.totalBytes)
                        .put("clips", clipsArr)
                        .put("ac", item.audioCount)
                        .put("sc", item.subtitleCount)
                        .put("vs", item.videoSummary)
                        .put("ma", item.isMultiAngle)
                        .put("na", item.numAngles)
                        .put("as", item.audioSummary)
                        .put("ss", item.subtitleSummary)
                )
            }
            val obj = JSONObject()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("avdpSig", avdpSig)
                .put("kind", manifest.kind)
                .put("defaultPlaylistId", manifest.defaultPlaylistId)
                .put("featureCount", manifest.featureCount)
                .put("hasMultipleEpisodes", manifest.hasMultipleEpisodes)
                .put("playlists", arr)
            writeAtomically(file, obj.toString())
            pruneDiskCache(parent)
        }
    }

    fun loadDiskPlan(uri: Uri, expectedSig: String, playlistId: String? = null): KinoIsoEngine.MountPlan? {
        if (expectedSig.isEmpty()) return null
        val file = diskPlanFile(uri, playlistId) ?: return null
        if (!file.isFile) return null
        if (System.currentTimeMillis() - file.lastModified() > DISK_TTL_MS) {
            runCatching { file.delete() }
            return null
        }
        return runCatching {
            val obj = JSONObject(file.readText(StandardCharsets.UTF_8))
            if (obj.optString("avdpSig", "") != expectedSig) return@runCatching null
            if (obj.optInt("schemaVersion", 1) < SCHEMA_VERSION) return@runCatching null
            val segArr = obj.optJSONArray("segments") ?: return@runCatching null
            val segs = ArrayList<KinoIsoEngine.Segment>(segArr.length())
            for (i in 0 until segArr.length()) {
                val s = segArr.getJSONObject(i)
                segs.add(
                    KinoIsoEngine.Segment(
                        virtualStart = s.getLong("vs"),
                        virtualEnd = s.getLong("ve"),
                        isoOffset = s.getLong("off"),
                        length = s.getLong("len"),
                        shift90k = s.optLong("sh", 0L),
                    )
                )
            }
            if (segs.isEmpty()) return@runCatching null
            val audios = ArrayList<KinoIsoEngine.IsoStreamMeta>()
            val aArr = obj.optJSONArray("audioStreams")
            if (aArr != null) {
                for (i in 0 until aArr.length()) {
                    val a = aArr.getJSONObject(i)
                    audios.add(
                        KinoIsoEngine.IsoStreamMeta(
                            a.optInt("pid"),
                            a.optString("lang"),
                            a.optString("codec"),
                            a.optString("ch"),
                            a.optString("role"),
                        )
                    )
                }
            }
            val pgs = ArrayList<KinoIsoEngine.IsoStreamMeta>()
            val pArr = obj.optJSONArray("pgsStreams")
            if (pArr != null) {
                for (i in 0 until pArr.length()) {
                    val g = pArr.getJSONObject(i)
                    pgs.add(
                        KinoIsoEngine.IsoStreamMeta(
                            g.optInt("pid"),
                            g.optString("lang"),
                            g.optString("codec"),
                            g.optString("ch"),
                            g.optString("role"),
                        )
                    )
                }
            }
            val epT = obj.optJSONArray("epT")
            val epP = obj.optJSONArray("epP")
            val epDur = obj.optLong("epDur", 0L)
            val restoredSeek =
                if (epT != null && epP != null && epT.length() >= 8 && epT.length() == epP.length() && epDur > 0L) {
                    val tArr = LongArray(epT.length()) { idx -> epT.optLong(idx, 0L) }
                    val posArr = LongArray(epP.length()) { idx -> epP.optLong(idx, 0L) }
                    KinoIsoEngine.IsoSeekIndex(tArr, posArr, epDur)
                } else {
                    null
                }
            val totalLength = obj.getLong("totalLength")
            KinoIsoEngine.MountPlan(
                kind = obj.optString("kind", "BDMV"),
                virtualName = obj.optString("virtualName", "main.m2ts"),
                mimeType = obj.optString("mimeType", "video/mp2t"),
                segments = segs,
                totalLength = totalLength,
                bdav192 = obj.optBoolean("bdav192", false),
                rawTotalLength = obj.optLong("rawTotalLength", totalLength),
                mplsName = obj.optString("mplsName", ""),
                durationMinutes = obj.optInt("durationMinutes", 0),
                audioStreams = audios,
                pgsStreams = pgs,
                seekIndex = restoredSeek,
                videoCodecSummary = obj.optString("videoCodecSummary", ""),
                preferMpv = obj.optBoolean("preferMpv", false),
            )
        }.getOrNull()
    }

    fun saveDiskPlan(uri: Uri, avdpSig: String, plan: KinoIsoEngine.MountPlan, playlistId: String? = null) {
        if (avdpSig.isEmpty()) return
        val file = diskPlanFile(uri, playlistId) ?: return
        runCatching {
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val segArr = JSONArray()
            for (s in plan.segments) {
                segArr.put(
                    JSONObject()
                        .put("vs", s.virtualStart)
                        .put("ve", s.virtualEnd)
                        .put("off", s.isoOffset)
                        .put("len", s.length)
                        .put("sh", s.shift90k)
                )
            }
            val aArr = JSONArray()
            for (a in plan.audioStreams) {
                aArr.put(
                    JSONObject()
                        .put("pid", a.pid)
                        .put("lang", a.languageCode)
                        .put("codec", a.codecName)
                        .put("ch", a.channelLayout)
                        .put("role", a.role)
                )
            }
            val pArr = JSONArray()
            for (g in plan.pgsStreams) {
                pArr.put(
                    JSONObject()
                        .put("pid", g.pid)
                        .put("lang", g.languageCode)
                        .put("codec", g.codecName)
                        .put("ch", g.channelLayout)
                        .put("role", g.role)
                )
            }
            val obj =
                JSONObject()
                    .put("schemaVersion", SCHEMA_VERSION)
                    .put("avdpSig", avdpSig)
                    .put("kind", plan.kind)
                    .put("virtualName", plan.virtualName)
                    .put("mimeType", plan.mimeType)
                    .put("totalLength", plan.totalLength)
                    .put("bdav192", plan.bdav192)
                    .put("rawTotalLength", plan.rawTotalLength)
                    .put("mplsName", plan.mplsName)
                    .put("durationMinutes", plan.durationMinutes)
                    .put("videoCodecSummary", plan.videoCodecSummary)
                    .put("preferMpv", plan.preferMpv)
                    .put("segments", segArr)
                    .put("audioStreams", aArr)
                    .put("pgsStreams", pArr)
            val si = plan.seekIndex
            if (si != null && si.timesUs.size >= 8 && si.timesUs.size == si.positions.size && si.durationUs > 0L) {
                val epT = JSONArray()
                val epP = JSONArray()
                val step = max(1, si.timesUs.size / 4096)
                var i = 0
                while (i < si.timesUs.size) {
                    epT.put(si.timesUs[i])
                    epP.put(si.positions[i])
                    i += step
                }
                obj.put("epT", epT).put("epP", epP).put("epDur", si.durationUs)
            }
            writeAtomically(file, obj.toString())
            pruneDiskCache(parent)
        }
    }

    private fun writeAtomically(file: File, payload: String) {
        val tmp = File(file.parentFile, "${file.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp")
        try {
            tmp.writeText(payload, StandardCharsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, StandardCharsets.UTF_8)
                runCatching { tmp.delete() }
            }
        } catch (t: Throwable) {
            runCatching { tmp.delete() }
            throw t
        }
    }

    private fun pruneDiskCache(dir: File?) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") } ?: return
        if (files.size <= DISK_MAX_FILES) return
        files.sortBy { it.lastModified() }
        val toRemove = files.size - DISK_MAX_FILES
        for (i in 0 until toRemove) {
            runCatching { files[i].delete() }
        }
    }
}
