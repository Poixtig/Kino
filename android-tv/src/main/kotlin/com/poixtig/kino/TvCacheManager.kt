// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import com.poixtig.kino.core.KinoAppHost
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.max
import org.json.JSONObject

/**
 * Android TV disk & memory cache manager with scheduled auto-cleanup, configurable LRU disk cap,
 * and category-level manual eviction.
 */
object TvCacheManager {
    const val PREF_FILE: String = "tv_cache_policy"
    const val KEY_AUTO_MODE: String = "auto_clean_mode"
    const val KEY_LIMIT_MB: String = "cache_limit_mb"
    const val KEY_LAST_CLEAN_MS: String = "last_auto_clean_ms"
    const val KEY_LAST_CLEAN_FREED: String = "last_auto_clean_freed"

    const val AUTO_OFF: Int = 0
    const val AUTO_ON_LIMIT: Int = 1
    const val AUTO_ON_START: Int = 2
    const val AUTO_EVERY_3_DAYS: Int = 3
    const val AUTO_EVERY_7_DAYS: Int = 4

    const val DEFAULT_AUTO_MODE: Int = AUTO_ON_LIMIT
    const val DEFAULT_LIMIT_MB: Int = 256

    @JvmField
    val AUTO_MODE_VALUES: IntArray =
        intArrayOf(AUTO_OFF, AUTO_ON_LIMIT, AUTO_ON_START, AUTO_EVERY_3_DAYS, AUTO_EVERY_7_DAYS)

    @JvmField
    val AUTO_MODE_LABELS: Array<String> =
        arrayOf("关闭自动清理", "超限时自动清理（推荐）", "每次启动自动清理", "每 3 天自动清理", "每 7 天自动清理")

    @JvmField
    val LIMIT_MB_VALUES: IntArray = intArrayOf(64, 128, 256, 512, 1024, 0)

    @JvmField
    val LIMIT_MB_LABELS: Array<String> =
        arrayOf("64 MB", "128 MB", "256 MB（默认）", "512 MB", "1024 MB", "不限容量")

    const val CATEGORY_ALL: String = "all"
    const val CATEGORY_IMAGES: String = "images"
    const val CATEGORY_SNAPSHOTS: String = "snapshots"
    const val CATEGORY_MEDIA_TEMP: String = "media"

    private const val LRU_TRIM_RATIO = 0.75
    private val startupGuard = AtomicBoolean(false)

    private class BucketStats(var bytes: Long = 0L, var files: Long = 0L) {
        fun addFile(file: File) {
            bytes += max(0L, file.length())
            files += 1L
        }
    }

    class CacheReport(
        totalBytes: Long,
        fileCount: Int,
        posterBytes: Long,
        artworkBytes: Long,
        snapshotBytes: Long,
        mediaTempBytes: Long,
    ) {
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val fileCount: Int = max(0, fileCount)
        @JvmField val posterBytes: Long = max(0L, posterBytes)
        @JvmField val artworkBytes: Long = max(0L, artworkBytes)
        @JvmField val snapshotBytes: Long = max(0L, snapshotBytes)
        @JvmField val mediaTempBytes: Long = max(0L, mediaTempBytes)

        fun toJson(): JSONObject = JSONObject().apply {
            try {
                put("totalBytes", totalBytes)
                put("totalLabel", formatBytes(totalBytes))
                put("fileCount", fileCount)
                put("posterBytes", posterBytes)
                put("posterLabel", formatBytes(posterBytes))
                put("artworkBytes", artworkBytes)
                put("artworkLabel", formatBytes(artworkBytes))
                put("snapshotBytes", snapshotBytes)
                put("snapshotLabel", formatBytes(snapshotBytes))
                put("mediaTempBytes", mediaTempBytes)
                put("mediaTempLabel", formatBytes(mediaTempBytes))
            } catch (_: Exception) {
            }
        }
    }

    class CleanOutcome(
        deletedFiles: Int,
        freedBytes: Long,
        remainingBytes: Long,
        message: String?,
    ) {
        @JvmField val deletedFiles: Int = max(0, deletedFiles)
        @JvmField val freedBytes: Long = max(0L, freedBytes)
        @JvmField val remainingBytes: Long = max(0L, remainingBytes)
        @JvmField val message: String = message ?: ""
    }

    @JvmStatic
    fun prefs(ctx: Context): SharedPreferences =
        ctx.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)

    @JvmStatic
    fun normalizeAutoMode(mode: Int): Int = KinoTvCachePolicySupport.normalizeAutoMode(mode)

    @JvmStatic
    fun normalizeLimitMb(mb: Int): Int = KinoTvCachePolicySupport.normalizeLimitMb(mb)

    @JvmStatic
    fun getAutoMode(ctx: Context?): Int =
        if (ctx == null) DEFAULT_AUTO_MODE
        else try {
            normalizeAutoMode(prefs(ctx).getInt(KEY_AUTO_MODE, DEFAULT_AUTO_MODE))
        } catch (_: Throwable) {
            DEFAULT_AUTO_MODE
        }

    @JvmStatic
    fun setAutoMode(ctx: Context?, mode: Int) {
        if (ctx == null) return
        try {
            prefs(ctx).edit().putInt(KEY_AUTO_MODE, normalizeAutoMode(mode)).apply()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getCacheLimitMb(ctx: Context?): Int =
        if (ctx == null) DEFAULT_LIMIT_MB
        else try {
            normalizeLimitMb(prefs(ctx).getInt(KEY_LIMIT_MB, DEFAULT_LIMIT_MB))
        } catch (_: Throwable) {
            DEFAULT_LIMIT_MB
        }

    @JvmStatic
    fun setCacheLimitMb(ctx: Context?, limitMb: Int) {
        if (ctx == null) return
        try {
            prefs(ctx).edit().putInt(KEY_LIMIT_MB, normalizeLimitMb(limitMb)).apply()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getLastAutoCleanMs(ctx: Context?): Long =
        if (ctx == null) 0L
        else try {
            prefs(ctx).getLong(KEY_LAST_CLEAN_MS, 0L)
        } catch (_: Throwable) {
            0L
        }

    @JvmStatic
    fun getLastAutoCleanFreed(ctx: Context?): Long =
        if (ctx == null) 0L
        else try {
            prefs(ctx).getLong(KEY_LAST_CLEAN_FREED, 0L)
        } catch (_: Throwable) {
            0L
        }

    @JvmStatic
    fun recordAutoClean(ctx: Context?, nowMs: Long, freedBytes: Long) {
        if (ctx == null) return
        try {
            prefs(ctx).edit()
                .putLong(KEY_LAST_CLEAN_MS, nowMs)
                .putLong(KEY_LAST_CLEAN_FREED, max(0L, freedBytes))
                .apply()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun autoModeLabel(mode: Int): String = KinoTvCachePolicySupport.autoModeLabel(mode)

    @JvmStatic
    fun limitLabel(limitMb: Int): String = KinoTvCachePolicySupport.limitLabel(limitMb)

    @JvmStatic
    fun formatBytes(bytes: Long): String = KinoTvCachePolicySupport.formatBytes(bytes)

    @JvmStatic
    fun summaryText(ctx: Context?): String {
        if (ctx == null) return "设置自动清理、缓存空间上限与手动清理"
        val report = measure(ctx)
        return KinoTvCachePolicySupport.formatSummaryText(
            report.totalBytes,
            getAutoMode(ctx),
            getCacheLimitMb(ctx),
        )
    }

    @JvmStatic
    fun policyToJson(ctx: Context?): JSONObject = JSONObject().apply {
        try {
            val mode = getAutoMode(ctx)
            val limit = getCacheLimitMb(ctx)
            put("autoMode", mode)
            put("autoModeLabel", autoModeLabel(mode))
            put("limitMb", limit)
            put("limitLabel", limitLabel(limit))
            put("lastAutoCleanMs", getLastAutoCleanMs(ctx))
            put("lastAutoCleanFreed", getLastAutoCleanFreed(ctx))
            put("summary", summaryText(ctx))
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun isProtectedCacheEntryName(name: String?): Boolean =
        KinoTvCachePolicySupport.isProtectedCacheEntryName(name)

    @JvmStatic
    fun shouldRunScheduledAutoClean(mode: Int, lastCleanMs: Long, nowMs: Long): Boolean =
        KinoTvCachePolicySupport.shouldRunScheduledAutoClean(mode, lastCleanMs, nowMs)

    private fun cacheRoots(ctx: Context): Pair<File?, File?> {
        val internal = try {
            ctx.cacheDir
        } catch (_: Throwable) {
            null
        }
        val external = try {
            ctx.externalCacheDir?.takeIf { internal == null || it != internal }
        } catch (_: Throwable) {
            null
        }
        return internal to external
    }

    @JvmStatic
    fun measure(ctx: Context?): CacheReport {
        if (ctx == null) return CacheReport(0L, 0, 0L, 0L, 0L, 0L)
        val (internal, external) = cacheRoots(ctx)
        return measureCacheDirectories(internal, external)
    }

    @JvmStatic
    fun measureCacheDirectories(internalCacheDir: File?, externalCacheDir: File?): CacheReport {
        val posters = BucketStats()
        val artwork = BucketStats()
        val snapshots = BucketStats()
        val mediaTemp = BucketStats()
        tallyCacheRoot(internalCacheDir, posters, artwork, snapshots, mediaTemp)
        tallyCacheRoot(externalCacheDir, posters, artwork, snapshots, mediaTemp)
        val totalBytes = posters.bytes + artwork.bytes + snapshots.bytes + mediaTemp.bytes
        val totalFiles = (posters.files + artwork.files + snapshots.files + mediaTemp.files).toInt()
        return CacheReport(totalBytes, totalFiles, posters.bytes, artwork.bytes, snapshots.bytes, mediaTemp.bytes)
    }

    private fun tallyCacheRoot(
        root: File?,
        posters: BucketStats,
        artwork: BucketStats,
        snapshots: BucketStats,
        mediaTemp: BucketStats,
    ) {
        if (root == null || !root.isDirectory) return
        val entries = root.listFiles() ?: return
        for (entry in entries) {
            if (entry == null || isProtectedCacheEntryName(entry.name)) continue
            if (entry.isDirectory) {
                val target = when (entry.name) {
                    "posters_v2" -> posters
                    "home_snap_v1", "detail_v1" -> snapshots
                    else -> mediaTemp
                }
                tallyDirRecursive(entry, target)
            } else if (entry.isFile) {
                val target = when {
                    entry.name.startsWith("tv_wide_") || entry.name.startsWith("tv_clearlogo_") -> artwork
                    entry.name == "tv_curated_home_v1.json" -> snapshots
                    else -> mediaTemp
                }
                target.addFile(entry)
            }
        }
    }

    private fun tallyDirRecursive(dir: File, target: BucketStats) {
        val entries = dir.listFiles() ?: return
        for (entry in entries) {
            if (entry == null) continue
            if (entry.isDirectory) tallyDirRecursive(entry, target)
            else if (entry.isFile) target.addFile(entry)
        }
    }

    @JvmStatic
    fun trimDirectoriesToLimit(
        internalCacheDir: File?,
        externalCacheDir: File?,
        limitBytes: Long,
    ): CleanOutcome {
        if (limitBytes <= 0L) {
            val report = measureCacheDirectories(internalCacheDir, externalCacheDir)
            return CleanOutcome(0, 0L, report.totalBytes, "当前未设置缓存上限")
        }
        val candidates = ArrayList<File>()
        gatherEvictableFiles(internalCacheDir, CATEGORY_ALL, candidates)
        gatherEvictableFiles(externalCacheDir, CATEGORY_ALL, candidates)
        var total = 0L
        for (file in candidates) total += max(0L, file.length())
        if (total <= limitBytes) {
            return CleanOutcome(0, 0L, total, "当前缓存 ${formatBytes(total)}，未超过上限")
        }

        val targetBytes = floor(limitBytes * LRU_TRIM_RATIO).toLong()
        candidates.sortWith { left, right ->
            val cmp = left.lastModified().compareTo(right.lastModified())
            if (cmp != 0) cmp else left.name.compareTo(right.name)
        }
        var deleted = 0
        var freed = 0L
        var remaining = total
        for (file in candidates) {
            if (remaining <= targetBytes) break
            val size = max(0L, file.length())
            try {
                if (file.delete()) {
                    deleted += 1
                    freed += size
                    remaining = max(0L, remaining - size)
                }
            } catch (_: Throwable) {
            }
        }
        val msg = "缓存已自动裁剪至 ${formatBytes(remaining)}（释放 ${formatBytes(freed)}，$deleted 个旧文件）"
        return CleanOutcome(deleted, freed, remaining, msg)
    }

    @JvmStatic
    fun enforceLimitNow(ctx: Context?): CleanOutcome {
        if (ctx == null) return CleanOutcome(0, 0L, 0L, "")
        val limitMb = getCacheLimitMb(ctx)
        if (limitMb <= 0) {
            return CleanOutcome(0, 0L, measure(ctx).totalBytes, "缓存上限已设为不限")
        }
        val (internal, external) = cacheRoots(ctx)
        val outcome = trimDirectoriesToLimit(internal, external, limitMb * 1024L * 1024L)
        if (outcome.freedBytes > 0L) {
            recordAutoClean(ctx, System.currentTimeMillis(), outcome.freedBytes)
        }
        return outcome
    }

    @JvmStatic
    fun runStartupAutoCleanAsync(a: KinoAppHost?) {
        if (a == null || !a.isHostAlive()) return
        if (!startupGuard.compareAndSet(false, true)) return
        a.workerExecutor.execute {
            try {
                val activity = a.asActivity()
                val mode = getAutoMode(activity)
                if (mode == AUTO_OFF) return@execute
                val now = System.currentTimeMillis()
                if (shouldRunScheduledAutoClean(mode, getLastAutoCleanMs(activity), now)) {
                    val outcome = cleanManual(a, CATEGORY_ALL)
                    recordAutoClean(activity, now, outcome.freedBytes)
                    return@execute
                }
                if (getCacheLimitMb(activity) > 0) {
                    enforceLimitNow(activity)
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun cleanManual(a: KinoAppHost?, category: String?): CleanOutcome {
        if (a == null) return CleanOutcome(0, 0L, 0L, "清理失败")
        val scope = category?.trim().takeIf { !it.isNullOrEmpty() } ?: CATEGORY_ALL
        if (scope == CATEGORY_ALL || scope == CATEGORY_IMAGES) {
            runCatching { a.bitmapCache.evictAll() }
            runCatching {
                ImmersivePoster.clearArtworkCaches()
                ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
            }
            runCatching { TvClearLogoResolver.clearCache() }
            runCatching { TvTmdbArtworkClient.clearCache() }
        }
        if (scope == CATEGORY_ALL || scope == CATEGORY_SNAPSHOTS) {
            runCatching { a.clearHomeDataCache() }
        }

        val (internal, external) = cacheRoots(a.asActivity())
        val targets = ArrayList<File>()
        gatherEvictableFiles(internal, scope, targets)
        gatherEvictableFiles(external, scope, targets)
        var deleted = 0
        var freed = 0L
        for (file in targets) {
            val size = max(0L, file.length())
            try {
                if (file.delete()) {
                    deleted += 1
                    freed += size
                }
            } catch (_: Throwable) {
            }
        }
        removeEmptySubdirs(internal)
        removeEmptySubdirs(external)
        val remaining = measureCacheDirectories(internal, external).totalBytes
        val scopeName = when (scope) {
            CATEGORY_IMAGES -> "封面与高清剧照缓存"
            CATEGORY_SNAPSHOTS -> "首页与详情片单缓存"
            CATEGORY_MEDIA_TEMP -> "播放与临时缓存"
            else -> "全部缓存"
        }
        val msg = "已清理$scopeName ${formatBytes(freed)}（共 $deleted 个文件，内存缓存已释放）"
        return CleanOutcome(deleted, freed, remaining, msg)
    }

    private fun gatherEvictableFiles(root: File?, category: String, out: MutableList<File>) {
        if (root == null || !root.isDirectory) return
        val entries = root.listFiles() ?: return
        val matchAll = category == CATEGORY_ALL
        val matchImages = matchAll || category == CATEGORY_IMAGES
        val matchSnaps = matchAll || category == CATEGORY_SNAPSHOTS
        val matchMedia = matchAll || category == CATEGORY_MEDIA_TEMP

        for (entry in entries) {
            if (entry == null || isProtectedCacheEntryName(entry.name)) continue
            if (entry.isDirectory) {
                val include = when (entry.name) {
                    "posters_v2" -> matchImages
                    "home_snap_v1", "detail_v1" -> matchSnaps
                    else -> matchMedia
                }
                if (include) collectFilesRecursive(entry, out)
            } else if (entry.isFile) {
                val include = when {
                    entry.name.startsWith("tv_wide_") || entry.name.startsWith("tv_clearlogo_") -> matchImages
                    entry.name == "tv_curated_home_v1.json" -> matchSnaps
                    else -> matchMedia
                }
                if (include) out.add(entry)
            }
        }
    }

    private fun collectFilesRecursive(dir: File, out: MutableList<File>) {
        val entries = dir.listFiles() ?: return
        for (entry in entries) {
            if (entry == null) continue
            if (entry.isDirectory) collectFilesRecursive(entry, out)
            else if (entry.isFile) out.add(entry)
        }
    }

    private fun removeEmptySubdirs(root: File?) {
        if (root == null || !root.isDirectory) return
        val entries = root.listFiles() ?: return
        for (entry in entries) {
            if (entry == null || !entry.isDirectory) continue
            val name = entry.name
            if (isProtectedCacheEntryName(name)) continue
            if (name == "posters_v2" || name == "home_snap_v1" || name == "detail_v1") continue
            pruneDirIfEmpty(entry)
        }
    }

    private fun pruneDirIfEmpty(dir: File) {
        dir.listFiles()?.forEach { child ->
            if (child != null && child.isDirectory) pruneDirIfEmpty(child)
        }
        if (dir.listFiles().isNullOrEmpty()) {
            runCatching { dir.delete() }
        }
    }

    // ---- Interactive TV Cache Manager Dialog ----

    @JvmStatic
    fun showDialog(a: KinoAppHost?, onChanged: Runnable?) {
        if (a == null || !a.isHostAlive()) return
        com.poixtig.kino.compose.KinoComposeOpsToolModals.showCacheManagerModal(a, onChanged)
    }
}
