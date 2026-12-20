// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale

internal object KinoLocalDrivePathAndMountSupport {
    private val RX_WHITESPACE = Regex("\\s+")
    private val VIDEO_EXTENSIONS = hashSetOf(
        "mp4", "mkv", "avi", "mov", "ts", "m2ts", "flv", "rmvb", "rm", "wmv",
        "webm", "m4v", "mpg", "mpeg", "vob", "3gp", "f4v", "strm", "iso",
    )
    private val SUBTITLE_EXTENSIONS = hashSetOf("srt", "ass", "ssa", "vtt", "sup")
    private val IGNORED_DIRS = hashSetOf(
        "android",
        "\$recycle.bin",
        "system volume information",
        "lost.dir",
        "@eadir",
        "#recycle",
        ".trash",
        ".trashes",
        ".thumbnails",
        ".spotlight-v100",
        ".fseventsd",
        "recycled",
        "auxdata",
        "clipinf",
        "backup",
        "meta",
    )
    private val USB_FS_TYPES = hashSetOf(
        "vfat", "exfat", "ntfs", "ntfs3", "fuseblk", "ext4", "ext3", "ext2",
        "sdfat", "texfat", "ufsd", "fuse", "sdcardfs", "f2fs",
    )

    @JvmStatic
    fun isVideoFileName(name: String?): Boolean {
        val ext = extensionOf(name)
        return ext.isNotEmpty() && VIDEO_EXTENSIONS.contains(ext)
    }

    @JvmStatic
    fun isSubtitleFileName(name: String?): Boolean {
        val ext = extensionOf(name)
        return ext.isNotEmpty() && SUBTITLE_EXTENSIONS.contains(ext)
    }

    @JvmStatic
    fun isIgnoredDirectoryName(name: String?): Boolean {
        if (name == null || name.trim().isEmpty()) return true
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.startsWith(".")) return true
        return IGNORED_DIRS.contains(lower)
    }

    @JvmStatic
    fun extensionOf(name: String?): String {
        if (name == null) return ""
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot >= name.length - 1) return ""
        return name.substring(dot + 1).trim().lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun stripExtension(name: String?): String {
        if (name == null) return ""
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) name.trim() else name.substring(0, dot).trim()
    }

    @JvmStatic
    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        if (gb < 1024.0) return String.format(Locale.US, "%.1f GB", gb)
        return String.format(Locale.US, "%.2f TB", gb / 1024.0)
    }

    @JvmStatic
    fun parseProcMounts(mountsContent: String?): List<String> {
        if (mountsContent == null || mountsContent.trim().isEmpty()) {
            return emptyList()
        }
        val roots = LinkedHashSet<String>()
        for (line in mountsContent.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(RX_WHITESPACE)
            if (parts.size < 3) continue
            val mountPoint = parts[1].replace("\\040", " ").trim()
            val fsType = parts[2].trim().lowercase(Locale.ROOT)
            if (!USB_FS_TYPES.contains(fsType)) continue
            if (!isCandidateExternalMountPath(mountPoint)) continue
            roots.add(mountPoint)
        }
        return ArrayList(roots)
    }

    @JvmStatic
    fun isCandidateExternalMountPath(rawPath: String?): Boolean {
        if (rawPath == null || rawPath.trim().isEmpty()) return false
        val lower = rawPath.trim().lowercase(Locale.ROOT)
        if (lower == "/storage" ||
            lower == "/mnt" ||
            lower.startsWith("/storage/emulated") ||
            lower.startsWith("/storage/self") ||
            lower.startsWith("/mnt/runtime") ||
            lower.startsWith("/mnt/pass_through") ||
            lower.startsWith("/mnt/user") ||
            lower.startsWith("/mnt/installer") ||
            lower.startsWith("/mnt/androidwritable") ||
            lower.startsWith("/mnt/obb") ||
            lower.startsWith("/mnt/asec") ||
            lower.startsWith("/mnt/vendor") ||
            lower.startsWith("/mnt/product") ||
            lower.startsWith("/mnt/shell")
        ) {
            return false
        }
        return lower.startsWith("/storage/") ||
            lower.startsWith("/mnt/usb") ||
            lower.startsWith("/mnt/media_rw/") ||
            lower.startsWith("/mnt/sda") ||
            lower.startsWith("/mnt/sdb") ||
            lower.startsWith("/mnt/sdc") ||
            lower.startsWith("/mnt/external") ||
            lower.startsWith("/mnt/udisk") ||
            lower.startsWith("/udisk")
    }
}
