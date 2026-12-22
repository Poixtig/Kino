// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.Build
import java.io.IOException
import java.net.URI
import java.util.regex.Pattern

/** Public update metadata policy for Kino (Poixtig/Kino), with multi-mirror GitHub acceleration. */
internal object UpdatePolicy {
    private val RX_CONTENT_RANGE_BYTES: Pattern =
        Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    private val RX_SEMVER: Pattern =
        Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?")
    private val RX_SHA256: Pattern = Pattern.compile("[a-f0-9]{64}")

    const val MAX_APK: Long = 128L * 1024 * 1024
    const val REPO: String = "Poixtig/Kino"
    const val RELEASE_BASE: String = "https://github.com/$REPO/releases/download/"
    const val LATEST_FEED_DIRECT: String =
        "https://github.com/$REPO/releases/latest/download/android-tv.json"
    const val RAW_FEED_DIRECT: String =
        "https://raw.githubusercontent.com/$REPO/main/dist/android-tv.json"
    const val PREVIEW_FEED_DIRECT: String =
        "https://github.com/$REPO/releases/download/preview-feed/android-tv.json"
    const val RAW_PREVIEW_FEED_DIRECT: String =
        "https://raw.githubusercontent.com/$REPO/main/dist/android-tv-preview.json"

    @JvmField
    val MIRROR_PREFIXES: Array<String> =
        arrayOf(
            "https://gh-proxy.org/",
            "https://ghfast.top/",
            "https://gh-proxy.com/",
            "https://hk.gh-proxy.com/",
            "https://ghproxy.net/",
        )

    /** Legacy primary mirror constant kept for UI/source checks. */
    @JvmField
    val MIRROR: String = MIRROR_PREFIXES[0]

    @JvmStatic
    fun feeds(channel: String?): Array<String> {
        if (channel != "stable" && channel != "preview") {
            throw IllegalArgumentException("channel")
        }
        val primary = if (channel == "preview") PREVIEW_FEED_DIRECT else LATEST_FEED_DIRECT
        val rawFallback = if (channel == "preview") RAW_PREVIEW_FEED_DIRECT else RAW_FEED_DIRECT
        return arrayOf(
            MIRROR_PREFIXES[0] + primary,
            MIRROR_PREFIXES[1] + primary,
            MIRROR_PREFIXES[2] + primary,
            MIRROR_PREFIXES[3] + primary,
            MIRROR_PREFIXES[4] + primary,
            primary,
            rawFallback,
        )
    }

    @JvmStatic
    fun feeds(channel: String?, mobile: Boolean): Array<String> = feeds(channel)

    @JvmStatic
    fun preferredTvAbi(): String {
        try {
            val abis = Build.SUPPORTED_64_BIT_ABIS
            if (abis != null) {
                for (abi in abis) {
                    if (abi == "arm64-v8a") return "arm64-v8a"
                }
            }
        } catch (_: LinkageError) {
        } catch (_: RuntimeException) {
        }
        return "armeabi-v7a"
    }

    @JvmStatic
    fun platform(mobile: Boolean): String = if (mobile) "android-mobile" else "android-tv"

    @JvmStatic
    fun mobileEdition(edition: String?): Boolean =
        when (edition) {
            "mobile" -> true
            "tv" -> false
            else -> throw IllegalArgumentException("Unknown application edition")
        }

    @JvmStatic
    fun stripMirrorPrefix(url: String?): String {
        if (url == null) return ""
        for (prefix in MIRROR_PREFIXES) {
            if (url.startsWith(prefix)) return url.substring(prefix.length)
        }
        if (url.startsWith("https://mirror.ghproxy.com/")) {
            return url.substring("https://mirror.ghproxy.com/".length)
        }
        return url
    }

    @JvmStatic
    fun mirrorLabel(url: String?): String {
        if (url == null) return "未知线路"
        return when {
            url.startsWith("https://gh-proxy.org/") -> "镜像 gh-proxy.org"
            url.startsWith("https://ghfast.top/") -> "镜像 ghfast.top"
            url.startsWith("https://gh-proxy.com/") -> "镜像 gh-proxy.com"
            url.startsWith("https://hk.gh-proxy.com/") -> "镜像 hk.gh-proxy.com"
            url.startsWith("https://ghproxy.net/") -> "镜像 ghproxy.net"
            url.startsWith("https://mirror.ghproxy.com/") -> "镜像 mirror.ghproxy.com"
            url.startsWith("https://raw.githubusercontent.com/") -> "GitHub Raw"
            else -> "GitHub 直连"
        }
    }

    @JvmStatic
    fun editionUrl(url: String?, version: String, mobile: Boolean): Boolean {
        if (!apkUrl(url)) return false
        val canonical = stripMirrorPrefix(url)
        val platform = platform(mobile)
        val files =
            arrayOf(
                "Kino-v$version-armeabi-v7a-tv.apk",
                "Kino-v$version-arm64-v8a-tv.apk",
                "Kino-$version-$platform.apk",
                "Kino-v$version.apk",
            )
        val tags = arrayOf("v$version", "v$version-preview", "$platform-v$version")
        for (file in files) {
            for (tag in tags) {
                if (canonical == "$RELEASE_BASE$tag/$file") return true
            }
        }
        return false
    }

    /** Builds ordered multi-mirror + direct GitHub download candidates for the verified release. */
    @JvmStatic
    fun downloads(
        version: String,
        mobile: Boolean,
        primary: String?,
        github: String?,
    ): Array<String> {
        if (!editionUrl(primary, version, mobile)) {
            throw IllegalArgumentException("APK edition")
        }
        val canonical =
            if (!github.isNullOrEmpty()) stripMirrorPrefix(github) else stripMirrorPrefix(primary)
        if (!canonical.startsWith(RELEASE_BASE) || !editionUrl(canonical, version, mobile)) {
            throw IllegalArgumentException("Invalid release download URL")
        }
        return Array(MIRROR_PREFIXES.size + 1) { i ->
            if (i < MIRROR_PREFIXES.size) MIRROR_PREFIXES[i] + canonical else canonical
        }
    }

    @JvmStatic
    @JvmOverloads
    fun downloads(version: String?, mobile: Boolean = false): Array<String> {
        if (version == null || !RX_SEMVER.matcher(version).matches() || version.length > 48) {
            throw IllegalArgumentException("version")
        }
        val canonical = "${RELEASE_BASE}v$version/Kino-v$version-armeabi-v7a-tv.apk"
        return Array(MIRROR_PREFIXES.size + 1) { i ->
            if (i < MIRROR_PREFIXES.size) MIRROR_PREFIXES[i] + canonical else canonical
        }
    }

    @JvmStatic
    fun apkUrl(value: String?): Boolean {
        return try {
            val canonical = stripMirrorPrefix(value)
            val u = URI(canonical)
            val path = u.path ?: return false
            val rawPath = u.rawPath ?: return false
            u.scheme == "https" &&
                u.userInfo == null &&
                u.port == -1 &&
                u.query == null &&
                u.fragment == null &&
                u.host == "github.com" &&
                path.startsWith("/$REPO/releases/download/") &&
                path.endsWith(".apk") &&
                !path.contains("..") &&
                rawPath == path
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun transferUrl(value: String?): Boolean {
        if (value == null) return false
        return try {
            val u = URI(value)
            val h = u.host?.lowercase(java.util.Locale.ROOT) ?: return false
            u.scheme?.equals("https", ignoreCase = true) == true &&
                u.userInfo == null &&
                u.port == -1 &&
                (h == "gh-proxy.org" ||
                    h == "ghfast.top" ||
                    h == "gh-proxy.com" ||
                    h == "hk.gh-proxy.com" ||
                    h == "ghproxy.net" ||
                    h == "mirror.ghproxy.com" ||
                    h == "raw.githubusercontent.com" ||
                    h == "github.com" ||
                    h == "release-assets.githubusercontent.com" ||
                    h == "objects.githubusercontent.com")
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    @JvmOverloads
    fun validate(
        code: Int,
        version: String?,
        minSdk: Int,
        size: Long,
        sha: String?,
        url: String?,
        preview: Boolean,
        channel: String?,
        mobile: Boolean = false,
    ) {
        if (code <= 0 ||
            version == null ||
            !RX_SEMVER.matcher(version).matches() ||
            version.length > 48 ||
            minSdk < 23 ||
            minSdk > 100 ||
            size < 1L ||
            size > MAX_APK ||
            sha == null ||
            !RX_SHA256.matcher(sha).matches() ||
            !apkUrl(url) ||
            !editionUrl(url, version, mobile) ||
            (channel != "stable" && channel != "preview") ||
            (channel == "stable" && preview)
        ) {
            throw IllegalArgumentException("Invalid update metadata")
        }
    }

    @JvmStatic
    fun newer(offered: Int, installed: Int): Boolean = offered > installed

    @JvmStatic
    @Throws(IOException::class)
    fun resumeOffset(requested: Long, status: Int, range: String?, size: Long): Long {
        if (requested < 0L || requested >= size) throw IOException("invalid offset")
        if (status == 200) return 0L
        if (status == 404) throw IOException("http 404")
        if (status != 206 || requested == 0L || range == null) {
            throw IOException("invalid range response")
        }
        val m = RX_CONTENT_RANGE_BYTES.matcher(range)
        try {
            if (!m.matches() ||
                (m.group(1) ?: return -1L).toLong() != requested ||
                (m.group(2) ?: return -1L).toLong() != size - 1L ||
                (m.group(3) ?: return -1L).toLong() != size
            ) {
                throw IOException("range mismatch")
            }
        } catch (e: NumberFormatException) {
            throw IOException("range number", e)
        }
        return requested
    }
}
