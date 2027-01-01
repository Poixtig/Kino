// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/**
 * Resilience helpers for VOD JSON config sources and GitHub-proxied live TV feeds:
 * 1. Transparent GitHub proxy mirror failover (never mutates user-saved source URLs).
 * 2. Local disk warm-cache fallback (7-day TTL) when upstream CDNs or proxies transiently fail.
 */
object KinoSourceResilience {

    private val PROXY_PREFIXES = arrayOf(
        "https://gh-proxy.org/",
        "https://ghfast.top/",
        "https://gh-proxy.com/",
        "https://hk.gh-proxy.com/",
        "https://ghproxy.net/",
        "https://mirror.ghproxy.com/",
    )

    private const val CACHE_DIR_NAME = "kino_source_cache"
    private const val CACHE_TTL_MS = 7L * 24L * 3600L * 1000L
    private const val MAX_CACHE_ENTRIES = 32

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    @JvmStatic
    fun init(context: Context?) {
        if (context != null) {
            appContext = context.applicationContext ?: context
        }
    }

    /**
     * Expands GitHub / GitHub-proxy URLs into an ordered list of failover candidates,
     * keeping the user's configured URL first and appending alternate mirrors + direct URL.
     */
    @JvmStatic
    fun expandGithubProxyCandidates(rawUrl: String?): List<String> {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) return emptyList()
        val canonical = extractGithubCanonical(url) ?: return listOf(url)
        val out = LinkedHashSet<String>()
        out.add(url)
        val healthyMirrors = ArrayList<String>(PROXY_PREFIXES.size)
        val degradedMirrors = ArrayList<String>()
        for (prefix in PROXY_PREFIXES) {
            val host = runCatching { java.net.URI(prefix).host }.getOrNull()
            if (KinoSiteHealthTracker.isDegraded(host)) {
                degradedMirrors.add(prefix + canonical)
            } else {
                healthyMirrors.add(prefix + canonical)
            }
        }
        out.addAll(healthyMirrors)
        out.add(canonical)
        out.addAll(degradedMirrors)
        return ArrayList(out)
    }

    private fun extractGithubCanonical(url: String): String? {
        val lower = url.lowercase(Locale.ROOT)
        for (prefix in PROXY_PREFIXES) {
            if (lower.startsWith(prefix)) {
                val inner = url.substring(prefix.length)
                if (isGithubRawOrRepoUrl(inner)) {
                    return inner
                }
            }
        }
        // Generic http(s)://<proxy-host>/https://raw.githubusercontent.com/... or github.com/...
        val rawMarker = "https://raw.githubusercontent.com/"
        val ghMarker = "https://github.com/"
        val gistMarker = "https://gist.githubusercontent.com/"
        val rawIdx = url.indexOf(rawMarker, startIndex = 7)
        if (rawIdx > 0) return url.substring(rawIdx)
        val ghIdx = url.indexOf(ghMarker, startIndex = 7)
        if (ghIdx > 0) return url.substring(ghIdx)
        val gistIdx = url.indexOf(gistMarker, startIndex = 7)
        if (gistIdx > 0) return url.substring(gistIdx)
        val gitmirrorPrefix = "https://raw.gitmirror.com/"
        if (lower.startsWith(gitmirrorPrefix)) {
            return "https://raw.githubusercontent.com/" + url.substring(gitmirrorPrefix.length)
        }
        return if (isGithubRawOrRepoUrl(url)) url else null
    }

    private fun isGithubRawOrRepoUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.startsWith("https://raw.githubusercontent.com/") ||
            lower.startsWith("https://github.com/") ||
            lower.startsWith("https://gist.githubusercontent.com/")
    }

    @JvmStatic
    fun saveSourceCache(url: String?, payload: String?) {
        val ctx = appContext ?: return
        val keyUrl = url?.trim().orEmpty()
        if (keyUrl.isEmpty() || payload.isNullOrBlank()) return
        ioScope.launch {
            try {
                val dir = File(ctx.cacheDir, CACHE_DIR_NAME)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, sha256(keyUrl) + ".cache")
                val tmp = File(dir, sha256(keyUrl) + ".cache.tmp")
                tmp.writeText(payload, StandardCharsets.UTF_8)
                if (!tmp.renameTo(file)) {
                    file.writeText(payload, StandardCharsets.UTF_8)
                    tmp.delete()
                }
                pruneCacheDir(dir)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun readSourceCache(url: String?): String? {
        val ctx = appContext ?: return null
        val keyUrl = url?.trim().orEmpty()
        if (keyUrl.isEmpty()) return null
        return try {
            val file = File(File(ctx.cacheDir, CACHE_DIR_NAME), sha256(keyUrl) + ".cache")
            if (!file.exists() || !file.isFile) return null
            val age = System.currentTimeMillis() - file.lastModified()
            if (age > CACHE_TTL_MS) {
                file.delete()
                return null
            }
            val text = file.readText(StandardCharsets.UTF_8)
            if (text.isBlank()) null else text
        } catch (_: Throwable) {
            null
        }
    }

    private fun pruneCacheDir(dir: File) {
        val files = dir.listFiles() ?: return
        if (files.size <= MAX_CACHE_ENTRIES) return
        files.sortBy { it.lastModified() }
        val dropCount = files.size - MAX_CACHE_ENTRIES
        for (i in 0 until dropCount) {
            files[i].delete()
        }
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            if (v < 16) sb.append('0')
            sb.append(Integer.toHexString(v))
        }
        return sb.toString()
    }
}
