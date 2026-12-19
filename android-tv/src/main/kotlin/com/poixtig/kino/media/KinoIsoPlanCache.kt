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
 * Two-tier (in-memory + atomic on-disk JSON) cache for parsed Blu-ray/DVD ISO [KinoIsoEngine.MountPlan]
 * objects, keyed by normalized source URI + AVDP/PVD signature so repeated opens and seeks skip
 * remote UDF/ISO-9660 directory traversal.
 */
internal object KinoIsoPlanCache {
    private const val SECTOR_SIZE = 2048
    private const val MEMORY_TTL_MS = 60L * 60L * 1000L
    private const val MEMORY_MAX_ENTRIES = 24
    private const val DISK_TTL_MS = 24L * 60L * 60L * 1000L
    private const val DISK_MAX_FILES = 64
    private const val SCHEMA_VERSION = 2

    private data class CachedIsoPlan(
        val plan: KinoIsoEngine.MountPlan,
        val cachedAtMs: Long,
    )

    @Volatile
    private var planCacheDir: File? = null

    private val memoryCache = ConcurrentHashMap<String, CachedIsoPlan>()

    fun setPlanCacheDir(dir: File?) {
        if (dir != null) {
            runCatching { if (!dir.exists()) dir.mkdirs() }
            planCacheDir = dir
        }
    }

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

    fun clearMemory() {
        memoryCache.clear()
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

    private fun diskPlanFile(uri: Uri): File? {
        val dir = planCacheDir ?: return null
        val path = uri.path.orEmpty()
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        if (path.isEmpty()) return null
        val raw = "$host|$path"
        val hash =
            try {
                val md = MessageDigest.getInstance("SHA-256")
                val d = md.digest(raw.toByteArray(StandardCharsets.UTF_8))
                val sb = StringBuilder(d.size * 2)
                for (b in d) sb.append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
                sb.toString()
            } catch (_: Throwable) {
                Integer.toHexString(raw.hashCode())
            }
        return File(dir, "$hash.json")
    }

    fun loadDiskPlan(uri: Uri, expectedSig: String): KinoIsoEngine.MountPlan? {
        if (expectedSig.isEmpty()) return null
        val file = diskPlanFile(uri) ?: return null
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

    fun saveDiskPlan(uri: Uri, avdpSig: String, plan: KinoIsoEngine.MountPlan) {
        if (avdpSig.isEmpty()) return
        val file = diskPlanFile(uri) ?: return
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
            val payload = obj.toString()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(payload, StandardCharsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, StandardCharsets.UTF_8)
                runCatching { tmp.delete() }
            }
            pruneDiskCache(parent)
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
