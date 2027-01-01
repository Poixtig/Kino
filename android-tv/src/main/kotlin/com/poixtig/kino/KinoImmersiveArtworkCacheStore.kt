// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Artwork bundle persistence, cache eviction, logo merging, and memory-budget management extracted
 * from [ImmersivePoster] with null-safe deserialization and executor-rejection recovery.
 */
internal object KinoImmersiveArtworkCacheStore {

    private const val PERSIST_TRIM_THRESHOLD = 140
    private const val PERSIST_MAX_ENTRIES = 128
    private const val MAX_PERSISTED_BUNDLE_BYTES = 512L * 1024L
    private const val PERSIST_DEBOUNCE_MS = 350L

    @JvmStatic
    fun putArtworkBundle(
        key: String?,
        bundle: ImmersivePoster.ArtworkBundle?,
        ctx: Context?,
        persist: Boolean,
    ) {
        if (key.isNullOrEmpty() || bundle == null) return
        ImmersivePoster.ARTWORK_BUNDLE_CACHE.put(key, bundle)
        val persistMap = ImmersivePoster.ARTWORK_BUNDLE_PERSIST_MAP
        if (persistMap.size > PERSIST_TRIM_THRESHOLD) {
            val nowMs = System.currentTimeMillis()
            for (entry in persistMap.entries) {
                val b = entry.value
                if (b == null || nowMs - b.resolvedAtMs > ImmersivePoster.ARTWORK_BUNDLE_TTL_MS) {
                    persistMap.remove(entry.key, b)
                }
            }
            while (persistMap.size > PERSIST_MAX_ENTRIES) {
                var oldestKey: String? = null
                var oldestTs = Long.MAX_VALUE
                for (entry in persistMap.entries) {
                    val b = entry.value
                    val ts = b?.resolvedAtMs ?: 0L
                    if (ts < oldestTs) {
                        oldestTs = ts
                        oldestKey = entry.key
                    }
                }
                if (oldestKey == null) break
                persistMap.remove(oldestKey)
            }
        }
        persistMap[key] = bundle
        if (persist) {
            schedulePersistBundles(ctx)
        }
    }

    @JvmStatic
    fun deletePersistedBundleFile(dir: File?) {
        if (dir == null) return
        try {
            val f = File(dir, ImmersivePoster.ARTWORK_BUNDLE_FILE)
            if (f.isFile) f.delete()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun loadPersistedBundles(cacheDir: File?) {
        if (cacheDir == null) return
        ImmersivePoster.bundlePersistDir = cacheDir
        try {
            val f = File(cacheDir, ImmersivePoster.ARTWORK_BUNDLE_FILE)
            val len = f.length()
            if (!f.isFile || len <= 2L || len > MAX_PERSISTED_BUNDLE_BYTES) return
            val data = ImmersivePoster.readFileBytes(f)
            if (data == null || data.isEmpty()) return
            val loaded =
                ImmersivePoster.parseArtworkBundlesJson(
                    String(data, Charsets.UTF_8),
                    System.currentTimeMillis(),
                ) ?: return
            for (entry in loaded.entries) {
                val entryKey = entry.key
                val entryVal = entry.value
                if (entryKey.isNullOrEmpty() || entryVal == null) continue
                if (ImmersivePoster.ARTWORK_BUNDLE_CACHE.get(entryKey) == null) {
                    putArtworkBundle(entryKey, entryVal, null, false)
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun schedulePersistBundles(ctx: Context?) {
        var dir = ImmersivePoster.bundlePersistDir
        if (dir == null && ctx != null) {
            try {
                dir = ctx.cacheDir
                ImmersivePoster.bundlePersistDir = dir
            } catch (_: Throwable) {
            }
        }
        val targetDir = dir ?: return
        if (!ImmersivePoster.bundlePersistScheduled.compareAndSet(false, true)) return
        try {
            ImmersivePoster.PREWARM_POOL.execute {
                try {
                    Thread.sleep(PERSIST_DEBOUNCE_MS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                } finally {
                    ImmersivePoster.bundlePersistScheduled.set(false)
                }
                try {
                    val snap = LinkedHashMap(ImmersivePoster.ARTWORK_BUNDLE_PERSIST_MAP)
                    val json = ImmersivePoster.encodeArtworkBundlesJson(snap) ?: return@execute
                    ImmersivePoster.writeFileBytesAtomically(
                        File(targetDir, ImmersivePoster.ARTWORK_BUNDLE_FILE),
                        json.toByteArray(Charsets.UTF_8),
                    )
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
            ImmersivePoster.bundlePersistScheduled.set(false)
        }
    }

    private fun clearBundleState() {
        ImmersivePoster.ARTWORK_BUNDLE_CACHE.evictAll()
        ImmersivePoster.ARTWORK_BUNDLE_PERSIST_MAP.clear()
        deletePersistedBundleFile(ImmersivePoster.bundlePersistDir)
        TvClearLogoResolver.clearCache()
    }

    @JvmStatic
    fun clearBundleCache() {
        clearBundleState()
    }

    @JvmStatic
    fun clearArtworkCaches() {
        ImmersivePoster.WIDE_MEM_CACHE.evictAll()
        ImmersivePoster.PORTRAIT_HD_MEM_CACHE.evictAll()
        clearBundleState()
    }

    @JvmStatic
    fun mergeResolvedLogoIntoBundle(cleanTitle: String?, cleanYear: String?, logoUrl: String?) {
        val trimmedTitle = cleanTitle?.trim()
        val trimmedLogo = logoUrl?.trim()
        if (trimmedTitle.isNullOrEmpty() || trimmedLogo.isNullOrEmpty()) return
        val key =
            ImmersivePoster.wideCacheKey(
                trimmedTitle,
                ImmersivePoster.extractFourDigitYear(cleanYear),
            )
        val existing = ImmersivePoster.ARTWORK_BUNDLE_CACHE.get(key)
        if (existing != null) {
            if (trimmedLogo != existing.logoUrl) {
                putArtworkBundle(
                    key,
                    ImmersivePoster.ArtworkBundle(
                        existing.backdropUrl,
                        trimmedLogo,
                        existing.leftColor,
                        existing.rightColor,
                        System.currentTimeMillis(),
                    ),
                    null,
                    true,
                )
            }
        } else {
            val def = com.poixtig.kino.ui.KinoAmbientExtractor.defaultAmbientForTitle(trimmedTitle)
            putArtworkBundle(
                key,
                ImmersivePoster.ArtworkBundle("", trimmedLogo, def, def, System.currentTimeMillis()),
                null,
                true,
            )
        }
    }

    @JvmStatic
    fun evictWideArtworkCache(
        context: Context?,
        title: String?,
        year: String?,
        matchedTitle: String?,
    ) {
        ImmersivePoster.ARTWORK_BUNDLE_CACHE.evictAll()
        ImmersivePoster.ARTWORK_BUNDLE_PERSIST_MAP.clear()
        ImmersivePoster.WIDE_MEM_CACHE.evictAll()
        TvClearLogoResolver.evictClearLogoCache(context, title, year, matchedTitle)
        if (context == null) return
        val cacheDir =
            try {
                context.cacheDir
            } catch (_: Throwable) {
                null
            } ?: return
        deletePersistedBundleFile(cacheDir)
        val cleanYear = ImmersivePoster.extractFourDigitYear(year)
        val titles = arrayOf(title, matchedTitle)
        for (raw in titles) {
            if (raw.isNullOrBlank()) continue
            val clean = ImmersivePoster.normalizeTitleForBackdrop(raw)
            if (clean.isNullOrEmpty()) continue
            val keys =
                if (cleanYear.isEmpty()) {
                    arrayOf(ImmersivePoster.wideCacheKey(clean, ""))
                } else {
                    arrayOf(
                        ImmersivePoster.wideCacheKey(clean, cleanYear),
                        ImmersivePoster.wideCacheKey(clean, ""),
                    )
                }
            for (key in keys) {
                val fileName = ImmersivePoster.wideDiskFileName(key)
                ImmersivePoster.WIDE_DISK_INDEX.remove(fileName)
                try {
                    val diskFile = File(cacheDir, fileName)
                    if (diskFile.isFile) diskFile.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    @JvmStatic
    fun applyMemoryBudget(memoryClassMb: Int) {
        ImmersivePoster.lowRamDecodeBudget = ImmersivePoster.isLowRamArtworkBudget(memoryClassMb)
        if (memoryClassMb <= 0 || memoryClassMb > 192) return
        ImmersivePoster.lowRamBudget = true
        if (Build.VERSION.SDK_INT >= 21) {
            try {
                if (memoryClassMb <= 128) {
                    ImmersivePoster.WIDE_MEM_CACHE.resize(3 * 1024 * 1024)
                    ImmersivePoster.PORTRAIT_HD_MEM_CACHE.resize(2 * 1024 * 1024)
                } else {
                    ImmersivePoster.WIDE_MEM_CACHE.resize(5 * 1024 * 1024)
                    ImmersivePoster.PORTRAIT_HD_MEM_CACHE.resize(4 * 1024 * 1024)
                }
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        // ComponentCallbacks2 numeric order:
        // RUNNING_MODERATE(5) < RUNNING_LOW(10) < RUNNING_CRITICAL(15)
        // < UI_HIDDEN(20) < BACKGROUND(40) < MODERATE(60) < COMPLETE(80).
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            ImmersivePoster.WIDE_MEM_CACHE.evictAll()
            ImmersivePoster.PORTRAIT_HD_MEM_CACHE.evictAll()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        ) {
            ImmersivePoster.WIDE_MEM_CACHE.trimToSize(ImmersivePoster.WIDE_MEM_CACHE.maxSize() / 2)
            ImmersivePoster.PORTRAIT_HD_MEM_CACHE.trimToSize(
                ImmersivePoster.PORTRAIT_HD_MEM_CACHE.maxSize() / 2,
            )
        }
        TvClearLogoResolver.trimMemory(level)
        ImmersiveMetadataScraper.trimMemory(level)
        TvTmdbArtworkClient.trimMemory(level)
        TvDetailHost.trimMemory(level)
        LiveEpgService.trimMemory(level)
        LiveController.trimMemory(level)
    }
}
