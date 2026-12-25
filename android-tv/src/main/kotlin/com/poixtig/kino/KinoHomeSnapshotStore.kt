// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoJsonCodec
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Pure disk snapshot persistence, zero-allocation snapshot content diffing, and TTL policy
 * extracted from HomeScreen.java. Uses atomic temp-file rename to avoid corrupt cache JSON
 * on abrupt TV power-loss or concurrent worker writes.
 */
internal object KinoHomeSnapshotStore {

    private const val CACHE_DIR_NAME = "home_snap_v1"
    private const val MAX_SNAPSHOT_BYTES = 512 * 1024
    private const val DISK_SNAPSHOT_TTL_MS = 3L * 24L * 3600L * 1000L
    private const val MAX_PERSISTED_VIDEOS = 40
    private const val TV_REFRESH_TTL_MS = 1_800_000L
    private const val MOBILE_REFRESH_TTL_MS = 300_000L

    @JvmStatic
    fun snapshotCacheFile(a: com.poixtig.kino.core.KinoAppHost?, siteKey: String?): File? {
        if (a == null) return null
        return try {
            val dir = File(a.appContext.cacheDir, CACHE_DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest((siteKey ?: "").toByteArray(StandardCharsets.UTF_8))
            val hex = StringBuilder(32)
            val n = minOf(16, digest.size)
            for (i in 0 until n) {
                hex.append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xff))
            }
            File(dir, "$hex.json")
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun writeDiskSnapshot(a: com.poixtig.kino.core.KinoAppHost?, siteKey: String?, snap: HomeScreen.Snapshot?) {
        if (a == null || snap == null || (snap.videos.isEmpty() && snap.categories.isEmpty())) {
            return
        }
        val target = snapshotCacheFile(a, siteKey) ?: return
        var tmpFile: File? = null
        try {
            val root = JSONObject()
            root.put("skip", snap.skip ?: "")
            root.put("pages", snap.pages)
            root.put("filterSchema", snap.filterSchema ?: "{}")

            root.put("categories", KinoJsonCodec.encodeCategoryList(snap.categories))
            root.put("videos", KinoJsonCodec.encodeVideoSummaryList(snap.videos, MAX_PERSISTED_VIDEOS))

            val bytes = root.toString().toByteArray(StandardCharsets.UTF_8)
            val tmp = File(target.parentFile, "${target.name}.tmp.${Thread.currentThread().id}")
            tmpFile = tmp
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
            }
            if (!tmp.renameTo(target)) {
                // Fallback for filesystems where renameTo cannot overwrite existing target
                FileOutputStream(target).use { out ->
                    out.write(bytes)
                    out.flush()
                }
                tmp.delete()
            }
            tmpFile = null
        } catch (_: Throwable) {
            try {
                tmpFile?.delete()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun readDiskSnapshot(a: com.poixtig.kino.core.KinoAppHost?, siteKey: String?): HomeScreen.Snapshot? {
        val file = snapshotCacheFile(a, siteKey) ?: return null
        if (!file.exists() || file.length() <= 0L || file.length() > MAX_SNAPSHOT_BYTES) {
            return null
        }
        if (System.currentTimeMillis() - file.lastModified() > DISK_SNAPSHOT_TTL_MS) {
            return null
        }
        return try {
            FileInputStream(file).use { input ->
                val root = JSONObject(Cms.read(input, MAX_SNAPSHOT_BYTES))
                val skip = root.optString("skip", "")
                val pages = maxOf(1, root.optInt("pages", 1))
                val categories = KinoJsonCodec.decodeCategoryList(root.optJSONArray("categories"))
                val videos = KinoJsonCodec.decodeVideoSummaryList(root.optJSONArray("videos"))
                if (videos.isEmpty()) return null
                val snap = HomeScreen.Snapshot(videos, categories, skip, pages)
                snap.time = file.lastModified()
                snap.filterSchema = root.optString("filterSchema", "{}")
                snap
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun needsLibraryRefresh(cached: HomeScreen.Snapshot?, tv: Boolean): Boolean {
        if (cached == null) return true
        val ttlMs = if (tv) TV_REFRESH_TTL_MS else MOBILE_REFRESH_TTL_MS
        if (System.currentTimeMillis() - cached.time >= ttlMs) return true
        val schema = cached.filterSchema
        return (schema == null || schema.trim().length <= 2) && cached.categories.isNotEmpty()
    }

    @JvmStatic
    fun sameSnapshotContent(old: HomeScreen.Snapshot?, fresh: HomeScreen.Snapshot?): Boolean {
        if (old === fresh) return true
        if (old == null || fresh == null) return false
        if (old.pages != fresh.pages ||
            old.skip != fresh.skip ||
            old.filterSchema != fresh.filterSchema ||
            old.recommendationsPending != fresh.recommendationsPending ||
            old.categories.size != fresh.categories.size ||
            old.videos.size != fresh.videos.size
        ) {
            return false
        }
        for (i in 0 until old.categories.size) {
            val left = old.categories[i]
            val right = fresh.categories[i]
            if (left.id != right.id || left.name != right.name) return false
        }
        for (i in 0 until old.videos.size) {
            val left = old.videos[i]
            val right = fresh.videos[i]
            if (left.id != right.id ||
                left.title != right.title ||
                left.poster != right.poster ||
                left.remarks != right.remarks ||
                left.year != right.year ||
                left.area != right.area ||
                left.genre != right.genre ||
                left.actor != right.actor ||
                left.director != right.director ||
                left.description != right.description ||
                left.action != right.action ||
                left.tag != right.tag ||
                left.doubanScore != right.doubanScore ||
                left.lines.size != right.lines.size
            ) {
                return false
            }
            for (l in 0 until left.lines.size) {
                val a = left.lines[l]
                val b = right.lines[l]
                if (a.name != b.name || a.episodes.size != b.episodes.size) return false
                for (e in 0 until a.episodes.size) {
                    val x = a.episodes[e]
                    val y = b.episodes[e]
                    if (x.name != y.name ||
                        x.url != y.url ||
                        x.headers != y.headers ||
                        x.media.toString() != y.media.toString()
                    ) {
                        return false
                    }
                }
            }
        }
        return true
    }
}
