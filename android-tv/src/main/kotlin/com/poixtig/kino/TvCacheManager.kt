// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Build
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * Built-in Android TV cache manager supporting automatic scheduled/cap cleanup, configurable disk
 * cache cap with LRU eviction, and one-click / category-level manual cleanup.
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

    private const val LRU_TRIM_TARGET_RATIO = 0.75
    private val STARTUP_CLEAN_RAN = AtomicBoolean(false)

    class CacheReport(
        totalBytes: Long,
        fileCount: Int,
        posterBytes: Long,
        artworkBytes: Long,
        snapshotBytes: Long,
        mediaTempBytes: Long
    ) {
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val fileCount: Int = max(0, fileCount)
        @JvmField val posterBytes: Long = max(0L, posterBytes)
        @JvmField val artworkBytes: Long = max(0L, artworkBytes)
        @JvmField val snapshotBytes: Long = max(0L, snapshotBytes)
        @JvmField val mediaTempBytes: Long = max(0L, mediaTempBytes)

        fun toJson(): JSONObject {
            val o = JSONObject()
            try {
                o.put("totalBytes", totalBytes)
                o.put("totalLabel", formatBytes(totalBytes))
                o.put("fileCount", fileCount)
                o.put("posterBytes", posterBytes)
                o.put("posterLabel", formatBytes(posterBytes))
                o.put("artworkBytes", artworkBytes)
                o.put("artworkLabel", formatBytes(artworkBytes))
                o.put("snapshotBytes", snapshotBytes)
                o.put("snapshotLabel", formatBytes(snapshotBytes))
                o.put("mediaTempBytes", mediaTempBytes)
                o.put("mediaTempLabel", formatBytes(mediaTempBytes))
            } catch (_: Exception) {
            }
            return o
        }
    }

    class CleanOutcome(
        deletedFiles: Int,
        freedBytes: Long,
        remainingBytes: Long,
        message: String?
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
    fun getAutoMode(ctx: Context?): Int {
        if (ctx == null) return DEFAULT_AUTO_MODE
        return try {
            normalizeAutoMode(prefs(ctx).getInt(KEY_AUTO_MODE, DEFAULT_AUTO_MODE))
        } catch (_: Throwable) {
            DEFAULT_AUTO_MODE
        }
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
    fun getCacheLimitMb(ctx: Context?): Int {
        if (ctx == null) return DEFAULT_LIMIT_MB
        return try {
            normalizeLimitMb(prefs(ctx).getInt(KEY_LIMIT_MB, DEFAULT_LIMIT_MB))
        } catch (_: Throwable) {
            DEFAULT_LIMIT_MB
        }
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
    fun getLastAutoCleanMs(ctx: Context?): Long {
        if (ctx == null) return 0L
        return try {
            prefs(ctx).getLong(KEY_LAST_CLEAN_MS, 0L)
        } catch (_: Throwable) {
            0L
        }
    }

    @JvmStatic
    fun getLastAutoCleanFreed(ctx: Context?): Long {
        if (ctx == null) return 0L
        return try {
            prefs(ctx).getLong(KEY_LAST_CLEAN_FREED, 0L)
        } catch (_: Throwable) {
            0L
        }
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
        val r = measure(ctx)
        return KinoTvCachePolicySupport.formatSummaryText(
            r.totalBytes,
            getAutoMode(ctx),
            getCacheLimitMb(ctx)
        )
    }

    @JvmStatic
    fun policyToJson(ctx: Context?): JSONObject {
        val o = JSONObject()
        try {
            val mode = getAutoMode(ctx)
            val limitMb = getCacheLimitMb(ctx)
            o.put("autoMode", mode)
            o.put("autoModeLabel", autoModeLabel(mode))
            o.put("limitMb", limitMb)
            o.put("limitLabel", limitLabel(limitMb))
            o.put("lastAutoCleanMs", getLastAutoCleanMs(ctx))
            o.put("lastAutoCleanFreed", getLastAutoCleanFreed(ctx))
            o.put("summary", summaryText(ctx))
        } catch (_: Exception) {
        }
        return o
    }

    @JvmStatic
    fun isProtectedCacheEntryName(name: String?): Boolean =
        KinoTvCachePolicySupport.isProtectedCacheEntryName(name)

    @JvmStatic
    fun shouldRunScheduledAutoClean(mode: Int, lastCleanMs: Long, nowMs: Long): Boolean =
        KinoTvCachePolicySupport.shouldRunScheduledAutoClean(mode, lastCleanMs, nowMs)

    private fun resolveCacheDirs(ctx: Context): Pair<File?, File?> {
        var internal: File? = null
        var external: File? = null
        try {
            internal = ctx.cacheDir
        } catch (_: Throwable) {
        }
        try {
            external = ctx.externalCacheDir
            if (external != null && internal != null && external == internal) {
                external = null
            }
        } catch (_: Throwable) {
        }
        return Pair(internal, external)
    }

    @JvmStatic
    fun measure(ctx: Context?): CacheReport {
        if (ctx == null) return CacheReport(0L, 0, 0L, 0L, 0L, 0L)
        val (internal, external) = resolveCacheDirs(ctx)
        return measureCacheDirectories(internal, external)
    }

    @JvmStatic
    fun measureCacheDirectories(internalCacheDir: File?, externalCacheDir: File?): CacheReport {
        val poster = longArrayOf(0L, 0L)
        val artwork = longArrayOf(0L, 0L)
        val snap = longArrayOf(0L, 0L)
        val mediaTemp = longArrayOf(0L, 0L)
        scanCacheRoot(internalCacheDir, poster, artwork, snap, mediaTemp)
        scanCacheRoot(externalCacheDir, poster, artwork, snap, mediaTemp)
        val total = poster[0] + artwork[0] + snap[0] + mediaTemp[0]
        val files = (poster[1] + artwork[1] + snap[1] + mediaTemp[1]).toInt()
        return CacheReport(total, files, poster[0], artwork[0], snap[0], mediaTemp[0])
    }

    private fun scanCacheRoot(
        root: File?,
        poster: LongArray,
        artwork: LongArray,
        snap: LongArray,
        mediaTemp: LongArray
    ) {
        if (root == null || !root.isDirectory) return
        val children = root.listFiles() ?: return
        for (child in children) {
            if (child == null) continue
            val name = child.name
            if (isProtectedCacheEntryName(name)) continue
            if (child.isDirectory) {
                when (name) {
                    "posters_v2" -> accumulateDir(child, poster)
                    "home_snap_v1", "detail_v1" -> accumulateDir(child, snap)
                    else -> accumulateDir(child, mediaTemp)
                }
            } else if (child.isFile) {
                val len = max(0L, child.length())
                when {
                    name.startsWith("tv_wide_") || name.startsWith("tv_clearlogo_") -> {
                        artwork[0] += len
                        artwork[1]++
                    }
                    name == "tv_curated_home_v1.json" -> {
                        snap[0] += len
                        snap[1]++
                    }
                    else -> {
                        mediaTemp[0] += len
                        mediaTemp[1]++
                    }
                }
            }
        }
    }

    private fun accumulateDir(dir: File?, acc: LongArray) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f == null) continue
            if (f.isDirectory) {
                accumulateDir(f, acc)
            } else if (f.isFile) {
                acc[0] += max(0L, f.length())
                acc[1]++
            }
        }
    }

    @JvmStatic
    fun trimDirectoriesToLimit(
        internalCacheDir: File?,
        externalCacheDir: File?,
        limitBytes: Long
    ): CleanOutcome {
        if (limitBytes <= 0L) {
            val cur = measureCacheDirectories(internalCacheDir, externalCacheDir)
            return CleanOutcome(0, 0L, cur.totalBytes, "当前未设置缓存上限")
        }
        val files = ArrayList<File>()
        collectDeletableFiles(internalCacheDir, CATEGORY_ALL, files)
        collectDeletableFiles(externalCacheDir, CATEGORY_ALL, files)
        var total = 0L
        for (f in files) total += max(0L, f.length())
        if (total <= limitBytes) {
            return CleanOutcome(0, 0L, total, "当前缓存 ${formatBytes(total)}，未超过上限")
        }
        val targetBytes = floor(limitBytes * LRU_TRIM_TARGET_RATIO).toLong()
        files.sortWith { a, b ->
            val c = a.lastModified().compareTo(b.lastModified())
            if (c != 0) c else a.name.compareTo(b.name)
        }
        var deleted = 0
        var freed = 0L
        var remaining = total
        for (f in files) {
            if (remaining <= targetBytes) break
            val len = max(0L, f.length())
            try {
                if (f.delete()) {
                    deleted++
                    freed += len
                    remaining = max(0L, remaining - len)
                }
            } catch (_: Throwable) {
            }
        }
        val msg =
            "缓存已自动裁剪至 ${formatBytes(remaining)}（释放 ${formatBytes(freed)}，$deleted 个旧文件）"
        return CleanOutcome(deleted, freed, remaining, msg)
    }

    @JvmStatic
    fun enforceLimitNow(ctx: Context?): CleanOutcome {
        if (ctx == null) return CleanOutcome(0, 0L, 0L, "")
        val limitMb = getCacheLimitMb(ctx)
        if (limitMb <= 0) {
            val r = measure(ctx)
            return CleanOutcome(0, 0L, r.totalBytes, "缓存上限已设为不限")
        }
        val (internal, external) = resolveCacheDirs(ctx)
        val limitBytes = limitMb * 1024L * 1024L
        val out = trimDirectoriesToLimit(internal, external, limitBytes)
        if (out.freedBytes > 0L) {
            recordAutoClean(ctx, System.currentTimeMillis(), out.freedBytes)
        }
        return out
    }

    @JvmStatic
    fun runStartupAutoCleanAsync(a: KinoAppHost?) {
        if (a == null || !a.isHostAlive()) return
        if (!STARTUP_CLEAN_RAN.compareAndSet(false, true)) return
        val worker = a.workerExecutor
        worker.execute {
            try {
                val mode = getAutoMode(a.asActivity())
                val limitMb = getCacheLimitMb(a.asActivity())
                val now = System.currentTimeMillis()
                val last = getLastAutoCleanMs(a.asActivity())
                if (mode == AUTO_OFF) return@execute
                if (shouldRunScheduledAutoClean(mode, last, now)) {
                    val res = cleanManual(a, CATEGORY_ALL)
                    recordAutoClean(a.asActivity(), now, res.freedBytes)
                    return@execute
                }
                if (limitMb > 0) {
                    enforceLimitNow(a.asActivity())
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun cleanManual(a: KinoAppHost?, category: String?): CleanOutcome {
        if (a == null) return CleanOutcome(0, 0L, 0L, "清理失败")
        val cat = if (category.isNullOrBlank()) CATEGORY_ALL else category.trim()
        if (cat == CATEGORY_ALL || cat == CATEGORY_IMAGES) {
            try {
                a.bitmapCache.evictAll()
            } catch (_: Throwable) {
            }
            try {
                ImmersivePoster.clearArtworkCaches()
                ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
            } catch (_: Throwable) {
            }
            try {
                TvClearLogoResolver.clearCache()
            } catch (_: Throwable) {
            }
            try {
                TvTmdbArtworkClient.clearCache()
            } catch (_: Throwable) {
            }
        }
        if (cat == CATEGORY_ALL || cat == CATEGORY_SNAPSHOTS) {
            try {
                a.clearHomeDataCache()
            } catch (_: Throwable) {
            }
        }
        val (internal, external) = resolveCacheDirs(a.asActivity())
        val targets = ArrayList<File>()
        collectDeletableFiles(internal, cat, targets)
        collectDeletableFiles(external, cat, targets)
        var deleted = 0
        var freed = 0L
        for (f in targets) {
            val len = max(0L, f.length())
            try {
                if (f.delete()) {
                    deleted++
                    freed += len
                }
            } catch (_: Throwable) {
            }
        }
        pruneEmptyCacheSubdirs(internal)
        pruneEmptyCacheSubdirs(external)
        val after = measureCacheDirectories(internal, external)
        val scopeLabel = when (cat) {
            CATEGORY_IMAGES -> "封面与高清剧照缓存"
            CATEGORY_SNAPSHOTS -> "首页与详情片单缓存"
            CATEGORY_MEDIA_TEMP -> "播放与临时缓存"
            else -> "全部缓存"
        }
        val msg = "已清理$scopeLabel ${formatBytes(freed)}（共 $deleted 个文件，内存缓存已释放）"
        return CleanOutcome(deleted, freed, after.totalBytes, msg)
    }

    private fun collectDeletableFiles(root: File?, category: String, out: MutableList<File>) {
        if (root == null || !root.isDirectory) return
        val children = root.listFiles() ?: return
        val all = category == CATEGORY_ALL
        val images = all || category == CATEGORY_IMAGES
        val snaps = all || category == CATEGORY_SNAPSHOTS
        val media = all || category == CATEGORY_MEDIA_TEMP

        for (child in children) {
            if (child == null) continue
            val name = child.name
            if (isProtectedCacheEntryName(name)) continue
            if (child.isDirectory) {
                when (name) {
                    "posters_v2" -> if (images) collectAllFilesRecursive(child, out)
                    "home_snap_v1", "detail_v1" -> if (snaps) collectAllFilesRecursive(child, out)
                    else -> if (media) collectAllFilesRecursive(child, out)
                }
            } else if (child.isFile) {
                when {
                    name.startsWith("tv_wide_") || name.startsWith("tv_clearlogo_") ->
                        if (images) out.add(child)
                    name == "tv_curated_home_v1.json" ->
                        if (snaps) out.add(child)
                    else ->
                        if (media) out.add(child)
                }
            }
        }
    }

    private fun collectAllFilesRecursive(dir: File?, out: MutableList<File>) {
        if (dir == null || !dir.isDirectory) return
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f == null) continue
            if (f.isDirectory) collectAllFilesRecursive(f, out)
            else if (f.isFile) out.add(f)
        }
    }

    private fun pruneEmptyCacheSubdirs(root: File?) {
        if (root == null || !root.isDirectory) return
        val children = root.listFiles() ?: return
        for (child in children) {
            if (child == null || !child.isDirectory) continue
            val name = child.name
            if (isProtectedCacheEntryName(name)) continue
            if (name == "posters_v2" || name == "home_snap_v1" || name == "detail_v1") continue
            pruneEmptyRecursive(child)
        }
    }

    private fun pruneEmptyRecursive(dir: File) {
        val files = dir.listFiles()
        if (files != null) {
            for (f in files) {
                if (f != null && f.isDirectory) pruneEmptyRecursive(f)
            }
        }
        val after = dir.listFiles()
        if (after == null || after.isEmpty()) {
            try {
                dir.delete()
            } catch (_: Throwable) {
            }
        }
    }

    // -------------------------------------------------------------------------
    // TV-Native Interactive Cache Manager Dialog
    // -------------------------------------------------------------------------

    @JvmStatic
    fun showDialog(a: KinoAppHost?, onChanged: Runnable?) {
        if (a == null || !a.isHostAlive()) return

        val body = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }.apply {
            clipChildren = false
            clipToPadding = false
            setPadding(a.dpPx(4f), a.dpPx(4f), a.dpPx(4f), a.dpPx(4f))
        }

        // 1. Live Storage Usage Card
        val meterCard = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }.apply {
            setPadding(a.dpPx(14f), a.dpPx(12f), a.dpPx(14f), a.dpPx(12f))
            background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_LOW,
                a.dpPx(12f).toFloat(),
                TvDesignTokens.STROKE_HAIRLINE,
                maxOf(1, a.dpPx(1f)),
            )
        }

        val meterTop = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }.apply { gravity = Gravity.CENTER_VERTICAL }
        val usedTitleTv = cacheText(a, "正在统计缓存占用…", 15f, 0xfff5f5f7.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
        }
        meterTop.addView(usedTitleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val capBadgeTv = cacheText(a, "", 12.5f, TvDesignTokens.TEXT_SECONDARY).apply {
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        meterTop.addView(capBadgeTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        meterCard.addView(meterTop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Usage progress track
        val barTrack = FrameLayout(a.asActivity()).apply { background = cacheBg(a, TvDesignTokens.PROGRESS_TRACK, 5f) }
        val barFillBg = GradientDrawable().apply {
            setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            cornerRadius = a.dpPx(5f).toFloat()
        }
        val barFill = View(a.asActivity()).apply { background = barFillBg }
        barTrack.addView(barFill, FrameLayout.LayoutParams(a.dpPx(6f), a.dpPx(8f)))
        val barLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, a.dpPx(8f)).apply {
            topMargin = a.dpPx(8f)
            bottomMargin = a.dpPx(8f)
        }
        meterCard.addView(barTrack, barLp)

        val breakdownTv = cacheText(a, "", 12f, TvDesignTokens.TEXT_SECONDARY).apply {
            setLineSpacing(a.dpPx(2f).toFloat(), 1.08f)
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        meterCard.addView(breakdownTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        body.addView(meterCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        cacheGap(a, body, 12)

        // 2. Policy Settings (Auto Clean Mode + Cache Limit)
        val autoSubTv = cacheText(a, "", 12.5f, 0xffd1d5db.toInt())
        val limitSubTv = cacheText(a, "", 12.5f, 0xffd1d5db.toInt())
        val refreshHolder = arrayOfNulls<Runnable>(1)

        body.addView(
            buildPolicyRow(a, "自动清理策略", autoSubTv, "cache-auto-mode") {
                showAutoModePicker(a) {
                    refreshHolder[0]?.run()
                    onChanged?.run()
                }
            },
            rowLp(a, 8)
        )

        body.addView(
            buildPolicyRow(a, "缓存空间上限", limitSubTv, "cache-limit-mb") {
                showLimitPicker(a) {
                    refreshHolder[0]?.run()
                    onChanged?.run()
                }
            },
            rowLp(a, 12)
        )

        // 3. Granular Manual Cleanup Buttons
        val manualHdr = cacheText(a, "手动精准清理（保留收藏、观看历史、来源配置与登录状态）", 12f, TvDesignTokens.TEXT_SECONDARY)
        body.addView(manualHdr, rowLp(a, 8))

        val quickRow = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }.apply {
            clipChildren = false
            clipToPadding = false
        }
        val btnAll = a.makeHostButton("一键清理全部缓存", "cache-clean-all") {
            runManualCleanWithRefresh(a, CATEGORY_ALL, refreshHolder, onChanged)
        }
        val btnImg = a.makeHostButton("仅清海报剧照", "cache-clean-images") {
            runManualCleanWithRefresh(a, CATEGORY_IMAGES, refreshHolder, onChanged)
        }
        val btnSnap = a.makeHostButton("仅清片单快照", "cache-clean-snaps") {
            runManualCleanWithRefresh(a, CATEGORY_SNAPSHOTS, refreshHolder, onChanged)
        }
        val btnTemp = a.makeHostButton("仅清播放临时", "cache-clean-media") {
            runManualCleanWithRefresh(a, CATEGORY_MEDIA_TEMP, refreshHolder, onChanged)
        }

        val b1 = LinearLayout.LayoutParams(0, a.dpPx(42f), 1.35f).apply { rightMargin = a.dpPx(8f) }
        quickRow.addView(btnAll, b1)
        val b2 = LinearLayout.LayoutParams(0, a.dpPx(42f), 1f).apply { rightMargin = a.dpPx(8f) }
        quickRow.addView(btnImg, b2)
        val b3 = LinearLayout.LayoutParams(0, a.dpPx(42f), 1f).apply { rightMargin = a.dpPx(8f) }
        quickRow.addView(btnSnap, b3)
        quickRow.addView(btnTemp, LinearLayout.LayoutParams(0, a.dpPx(42f), 1f))
        body.addView(quickRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        refreshHolder[0] = Runnable {
            a.workerExecutor.execute {
                val r = measure(a.asActivity())
                val mode = getAutoMode(a.asActivity())
                val limitMb = getCacheLimitMb(a.asActivity())
                val lastFreed = getLastAutoCleanFreed(a.asActivity())
                a.uiHandler.post {
                    if (!a.isHostAlive()) return@post
                    usedTitleTv.text = "当前已用 ${formatBytes(r.totalBytes)}（${r.fileCount} 个文件）"
                    var ratio = 0f
                    val capText =
                        if (limitMb > 0) {
                            val limBytes = limitMb * 1024L * 1024L
                            ratio = min(1f, r.totalBytes / max(1L, limBytes).toFloat())
                            "上限 $limitMb MB · ${(ratio * 100f).roundToInt()}%"
                        } else {
                            "不限容量"
                        }
                    capBadgeTv.text = capText
                    barFillBg.setColor(
                        when {
                            ratio >= 0.92f -> 0xffffffff.toInt()
                            ratio >= 0.72f -> 0xd8e5e7eb.toInt()
                            else -> 0xa8d1d5db.toInt()
                        }
                    )
                    val finalRatio = ratio
                    barTrack.post {
                        val trackW = barTrack.width
                        if (trackW > 0) {
                            val fillW = max(
                                if (r.totalBytes > 0L) a.dpPx(8f) else 0,
                                (trackW * finalRatio).roundToInt()
                            )
                            val flp = barFill.layoutParams as FrameLayout.LayoutParams
                            flp.width = fillW
                            barFill.layoutParams = flp
                        }
                    }
                    val bd = StringBuilder()
                        .append("海报封面 ").append(formatBytes(r.posterBytes))
                        .append("  ·  高清剧照与艺术字 ").append(formatBytes(r.artworkBytes))
                        .append("  ·  片单快照 ").append(formatBytes(r.snapshotBytes))
                        .append("  ·  播放与临时 ").append(formatBytes(r.mediaTempBytes))
                    if (lastFreed > 0L) {
                        bd.append("\n最近一次自动清理已释放 ").append(formatBytes(lastFreed))
                    }
                    breakdownTv.text = bd.toString()
                    autoSubTv.text = autoModeLabel(mode)
                    limitSubTv.text =
                        if (limitMb > 0) "$limitMb MB（超出上限时按最久未使用自动裁剪至 75%）"
                        else "不限容量（仅按周期或手动清理）"
                }
            }
        }

        AppDialog.Builder(a)
            .setTitle("内置缓存管理")
            .setWide(true)
            .setView(body)
            .setPositiveButton("关闭", null)
            .show()
        refreshHolder[0]?.run()
    }

    private fun rowLp(a: KinoAppHost, bottomDp: Int): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = a.dpPx((bottomDp).toFloat())
        }

    private fun buildPolicyRow(
        a: KinoAppHost,
        title: String,
        valueTv: TextView,
        tag: String,
        onClick: Runnable
    ): View {
        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }.apply {
            this.tag = tag
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dpPx(14f), a.dpPx(11f), a.dpPx(14f), a.dpPx(11f))
        }
        val sld = StateListDrawable()
        val focused = cacheBg(a, 0xe61a1e29.toInt(), 10f).apply { setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE) }
        val normal = cacheBg(a, TvDesignTokens.SURFACE_GLASS_LOW, 10f).apply { setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE) }
        sld.addState(intArrayOf(android.R.attr.state_focused), focused)
        sld.addState(intArrayOf(android.R.attr.state_pressed), focused)
        sld.addState(IntArray(0), normal)
        row.background = sld
        UiCompat.setElevation(row, 0f)

        val col = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        val t = cacheText(a, title, 14f, 0xfff5f5f7.toInt()).apply { setTypeface(null, Typeface.BOLD) }
        col.addView(t)
        valueTv.setPadding(0, a.dpPx(2f), 0, 0)
        col.addView(valueTv)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val arrow = cacheText(a, "修改 ›", 13f, TvDesignTokens.TEXT_SECONDARY)
        row.addView(arrow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        row.setOnClickListener { onClick.run() }
        return row
    }

    private fun showAutoModePicker(a: KinoAppHost, onUpdated: Runnable?) {
        val cur = getAutoMode(a.asActivity())
        var checked = 1
        for (i in AUTO_MODE_VALUES.indices) {
            if (AUTO_MODE_VALUES[i] == cur) {
                checked = i
                break
            }
        }
        AppDialog.Builder(a)
            .setTitle("选择自动清理策略")
            .setSingleChoiceItems(AUTO_MODE_LABELS, checked) { d, which ->
                d.dismiss()
                val next = AUTO_MODE_VALUES[which]
                setAutoMode(a.asActivity(), next)
                a.showToast("已设置自动清理：${autoModeLabel(next)}")
                if (next == AUTO_ON_LIMIT && getCacheLimitMb(a.asActivity()) > 0) {
                    a.workerExecutor.execute {
                        val trim = enforceLimitNow(a.asActivity())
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

    private fun showLimitPicker(a: KinoAppHost, onUpdated: Runnable?) {
        val cur = getCacheLimitMb(a.asActivity())
        var checked = 2
        for (i in LIMIT_MB_VALUES.indices) {
            if (LIMIT_MB_VALUES[i] == cur) {
                checked = i
                break
            }
        }
        AppDialog.Builder(a)
            .setTitle("选择缓存空间上限")
            .setSingleChoiceItems(LIMIT_MB_LABELS, checked) { d, which ->
                d.dismiss()
                val nextMb = LIMIT_MB_VALUES[which]
                setCacheLimitMb(a.asActivity(), nextMb)
                a.showToast("缓存上限已设为：${limitLabel(nextMb)}")
                if (nextMb > 0) {
                    a.workerExecutor.execute {
                        val trim = enforceLimitNow(a.asActivity())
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

    private fun runManualCleanWithRefresh(
        a: KinoAppHost,
        category: String,
        refreshHolder: Array<Runnable?>?,
        onChanged: Runnable?
    ) {
        a.workerExecutor.execute {
            val res = cleanManual(a, category)
            a.uiHandler.post {
                if (!a.isHostAlive()) return@post
                a.showToast(res.message)
                refreshHolder?.get(0)?.run()
                onChanged?.run()
            }
        }
    }

    private fun cacheBg(host: KinoAppHost, color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radius).toFloat()
        }

    private fun cacheText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }

    private fun cacheGap(host: KinoAppHost, parent: LinearLayout, dp: Int) {
        parent.addView(View(host.asActivity()), LinearLayout.LayoutParams(1, host.dpPx(dp.toFloat())))
    }
}
