// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
        val ctx = a.asActivity()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val pad = a.dpPx(4f)
            setPadding(pad, pad, pad, pad)
        }

        val meterCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(a.dpPx(14f), a.dpPx(12f), a.dpPx(14f), a.dpPx(12f))
            background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_LOW,
                a.dpPx(12f).toFloat(),
                TvDesignTokens.STROKE_HAIRLINE,
                maxOf(1, a.dpPx(1f)),
            )
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            gravity = Gravity.CENTER_VERTICAL
        }
        val usageTitle = label(a, "正在统计缓存占用…", 15f, 0xfff5f5f7.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
        }
        val capBadge = label(a, "", 12.5f, TvDesignTokens.TEXT_SECONDARY).apply {
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        headerRow.addView(usageTitle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        headerRow.addView(capBadge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        meterCard.addView(headerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val barTrack = FrameLayout(ctx).apply {
            background = pillDrawable(a, TvDesignTokens.PROGRESS_TRACK, 5f)
        }
        val barFillBg = pillDrawable(a, TvDesignTokens.FOCUS_FILL_PEARL, 5f)
        val barFill = View(ctx).apply { background = barFillBg }
        barTrack.addView(barFill, FrameLayout.LayoutParams(a.dpPx(6f), a.dpPx(8f)))
        meterCard.addView(
            barTrack,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dpPx(8f)).apply {
                topMargin = a.dpPx(8f)
                bottomMargin = a.dpPx(8f)
            },
        )

        val breakdownText = label(a, "", 12f, TvDesignTokens.TEXT_SECONDARY).apply {
            setLineSpacing(a.dpPx(2f).toFloat(), 1.08f)
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        meterCard.addView(breakdownText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(meterCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(View(ctx), LinearLayout.LayoutParams(1, a.dpPx(12f)))

        val autoValue = label(a, "", 12.5f, 0xffd1d5db.toInt())
        val limitValue = label(a, "", 12.5f, 0xffd1d5db.toInt())
        val refreshSlot = arrayOfNulls<Runnable>(1)

        root.addView(
            policyOptionRow(a, "自动清理策略", autoValue, "cache-auto-mode") {
                openAutoModeDialog(a) {
                    refreshSlot[0]?.run()
                    onChanged?.run()
                }
            },
            rowMarginLp(a, 8),
        )
        root.addView(
            policyOptionRow(a, "缓存空间上限", limitValue, "cache-limit-mb") {
                openLimitDialog(a) {
                    refreshSlot[0]?.run()
                    onChanged?.run()
                }
            },
            rowMarginLp(a, 12),
        )

        root.addView(
            label(a, "手动精准清理（保留收藏、观看历史、来源配置与登录状态）", 12f, TvDesignTokens.TEXT_SECONDARY),
            rowMarginLp(a, 8),
        )

        val actionBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            clipChildren = false
            clipToPadding = false
        }
        val btnAll = a.makeHostButton("一键清理全部缓存", "cache-clean-all") {
            triggerManualClean(a, CATEGORY_ALL, refreshSlot, onChanged)
        }
        val btnImages = a.makeHostButton("仅清海报剧照", "cache-clean-images") {
            triggerManualClean(a, CATEGORY_IMAGES, refreshSlot, onChanged)
        }
        val btnSnaps = a.makeHostButton("仅清片单快照", "cache-clean-snaps") {
            triggerManualClean(a, CATEGORY_SNAPSHOTS, refreshSlot, onChanged)
        }
        val btnMedia = a.makeHostButton("仅清播放临时", "cache-clean-media") {
            triggerManualClean(a, CATEGORY_MEDIA_TEMP, refreshSlot, onChanged)
        }
        val btnHeight = a.dpPx(42f)
        val gap = a.dpPx(8f)
        actionBar.addView(btnAll, LinearLayout.LayoutParams(0, btnHeight, 1.35f).apply { rightMargin = gap })
        actionBar.addView(btnImages, LinearLayout.LayoutParams(0, btnHeight, 1f).apply { rightMargin = gap })
        actionBar.addView(btnSnaps, LinearLayout.LayoutParams(0, btnHeight, 1f).apply { rightMargin = gap })
        actionBar.addView(btnMedia, LinearLayout.LayoutParams(0, btnHeight, 1f))
        root.addView(actionBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        refreshSlot[0] = Runnable {
            a.workerExecutor.execute {
                val report = measure(ctx)
                val mode = getAutoMode(ctx)
                val limitMb = getCacheLimitMb(ctx)
                val lastFreed = getLastAutoCleanFreed(ctx)
                a.uiHandler.post {
                    if (!a.isHostAlive()) return@post
                    usageTitle.text = "当前已用 ${formatBytes(report.totalBytes)}（${report.fileCount} 个文件）"
                    val ratio = if (limitMb > 0) {
                        min(1f, report.totalBytes / max(1L, limitMb * 1024L * 1024L).toFloat())
                    } else {
                        0f
                    }
                    capBadge.text = if (limitMb > 0) "上限 $limitMb MB · ${(ratio * 100f).roundToInt()}%" else "不限容量"
                    barFillBg.setColor(
                        when {
                            ratio >= 0.92f -> 0xffffffff.toInt()
                            ratio >= 0.72f -> 0xd8e5e7eb.toInt()
                            else -> 0xa8d1d5db.toInt()
                        },
                    )
                    barTrack.post {
                        val width = barTrack.width
                        if (width > 0) {
                            val lp = barFill.layoutParams as FrameLayout.LayoutParams
                            lp.width = max(if (report.totalBytes > 0L) a.dpPx(8f) else 0, (width * ratio).roundToInt())
                            barFill.layoutParams = lp
                        }
                    }
                    breakdownText.text = buildString {
                        append("海报封面 ").append(formatBytes(report.posterBytes))
                        append("  ·  高清剧照与艺术字 ").append(formatBytes(report.artworkBytes))
                        append("  ·  片单快照 ").append(formatBytes(report.snapshotBytes))
                        append("  ·  播放与临时 ").append(formatBytes(report.mediaTempBytes))
                        if (lastFreed > 0L) append("\n最近一次自动清理已释放 ").append(formatBytes(lastFreed))
                    }
                    autoValue.text = autoModeLabel(mode)
                    limitValue.text = if (limitMb > 0) {
                        "$limitMb MB（超出上限时按最久未使用自动裁剪至 75%）"
                    } else {
                        "不限容量（仅按周期或手动清理）"
                    }
                }
            }
        }

        AppDialog.Builder(a)
            .setTitle("内置缓存管理")
            .setWide(true)
            .setView(root)
            .setPositiveButton("关闭", null)
            .show()
        refreshSlot[0]?.run()
    }

    private fun rowMarginLp(a: KinoAppHost, bottomDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = a.dpPx(bottomDp.toFloat())
        }

    private fun policyOptionRow(
        a: KinoAppHost,
        title: String,
        valueView: TextView,
        tag: String,
        onClick: Runnable,
    ): View {
        val ctx = a.asActivity()
        val focusedBg = pillDrawable(a, 0xe61a1e29.toInt(), 10f).apply {
            setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
        }
        val restBg = pillDrawable(a, TvDesignTokens.SURFACE_GLASS_LOW, 10f).apply {
            setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
        }
        val stateBg = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focusedBg)
            addState(intArrayOf(android.R.attr.state_pressed), focusedBg)
            addState(IntArray(0), restBg)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            isBaselineAligned = false
            this.tag = tag
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dpPx(14f), a.dpPx(11f), a.dpPx(14f), a.dpPx(11f))
            background = stateBg
        }
        UiCompat.setElevation(row, 0f)

        val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        column.addView(label(a, title, 14f, 0xfff5f5f7.toInt()).apply { setTypeface(null, Typeface.BOLD) })
        valueView.setPadding(0, a.dpPx(2f), 0, 0)
        column.addView(valueView)
        row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(
            label(a, "修改 ›", 13f, TvDesignTokens.TEXT_SECONDARY),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        row.setOnClickListener { onClick.run() }
        return row
    }

    private fun openAutoModeDialog(a: KinoAppHost, onUpdated: Runnable?) {
        val ctx = a.asActivity()
        val current = getAutoMode(ctx)
        val checked = AUTO_MODE_VALUES.indexOf(current).let { if (it >= 0) it else 1 }
        AppDialog.Builder(a)
            .setTitle("选择自动清理策略")
            .setSingleChoiceItems(AUTO_MODE_LABELS, checked) { dialog, idx ->
                dialog.dismiss()
                val nextMode = AUTO_MODE_VALUES[idx]
                setAutoMode(ctx, nextMode)
                a.showToast("已设置自动清理：${autoModeLabel(nextMode)}")
                if (nextMode == AUTO_ON_LIMIT && getCacheLimitMb(ctx) > 0) {
                    a.workerExecutor.execute {
                        val trim = enforceLimitNow(ctx)
                        a.uiHandler.post {
                            if (trim.freedBytes > 0L) a.showToast(trim.message)
                            onUpdated?.run()
                        }
                    }
                } else {
                    onUpdated?.run()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun openLimitDialog(a: KinoAppHost, onUpdated: Runnable?) {
        val ctx = a.asActivity()
        val current = getCacheLimitMb(ctx)
        val checked = LIMIT_MB_VALUES.indexOf(current).let { if (it >= 0) it else 2 }
        AppDialog.Builder(a)
            .setTitle("选择缓存空间上限")
            .setSingleChoiceItems(LIMIT_MB_LABELS, checked) { dialog, idx ->
                dialog.dismiss()
                val nextMb = LIMIT_MB_VALUES[idx]
                setCacheLimitMb(ctx, nextMb)
                a.showToast("缓存上限已设为：${limitLabel(nextMb)}")
                if (nextMb > 0) {
                    a.workerExecutor.execute {
                        val trim = enforceLimitNow(ctx)
                        a.uiHandler.post {
                            if (trim.freedBytes > 0L) a.showToast(trim.message)
                            onUpdated?.run()
                        }
                    }
                } else {
                    onUpdated?.run()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun triggerManualClean(
        a: KinoAppHost,
        category: String,
        refreshSlot: Array<Runnable?>?,
        onChanged: Runnable?,
    ) {
        a.workerExecutor.execute {
            val outcome = cleanManual(a, category)
            a.uiHandler.post {
                if (!a.isHostAlive()) return@post
                a.showToast(outcome.message)
                refreshSlot?.get(0)?.run()
                onChanged?.run()
            }
        }
    }

    private fun pillDrawable(host: KinoAppHost, color: Int, radiusDp: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radiusDp).toFloat()
        }

    private fun label(host: KinoAppHost, text: String?, sizeSp: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            this.text = text
            setTextColor(color)
            textSize = sizeSp
            fontFeatureSettings = "kern"
        }
}
