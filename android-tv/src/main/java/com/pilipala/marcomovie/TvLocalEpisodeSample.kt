// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.URI
import java.util.Locale

/** Allow only regular local video files or existing grants from known local storage providers. */
internal object TvLocalEpisodeSample {
    private val ALLOWED_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi",
        "ts", "m2ts", "mts", "mpeg", "mpg", "3gp",
    )

    private val ALLOWED_AUTHORITIES = setOf(
        "media",
        "com.android.externalstorage.documents",
        "com.android.providers.media.documents",
        "com.android.providers.downloads.documents",
    )

    @JvmStatic
    fun candidate(value: String?): String {
        if (value == null) return ""
        val raw = value.trim()
        try {
            val uri =
                if (raw.startsWith("/") && !raw.startsWith("//")) {
                    URI("file", null, raw, null)
                } else {
                    URI(raw)
                }
            val path = uri.path
            if (path == null || !path.startsWith("/") || path.startsWith("//")) return ""
            if ("file".equals(uri.scheme, ignoreCase = true)) {
                if (uri.authority != null || uri.query != null || uri.fragment != null) return ""
                val dot = path.lastIndexOf('.')
                if (dot < 0) return ""
                val ext = path.substring(dot + 1).lowercase(Locale.US)
                return if (ext in ALLOWED_EXTENSIONS) uri.toASCIIString() else ""
            }
            if ("content".equals(uri.scheme, ignoreCase = true) && uri.authority != null) {
                // An arbitrary document provider can fetch cloud media as soon as it is opened.
                return if (uri.authority in ALLOWED_AUTHORITIES) uri.toASCIIString() else ""
            }
        } catch (_: Exception) {
        }
        return ""
    }

    /** MediaMetadataRetriever duplicates the checked file descriptor during setDataSource. */
    @JvmStatic
    @Throws(Exception::class)
    fun setSource(context: Context, address: String, probe: MediaMetadataRetriever) {
        val uri = Uri.parse(address)
        if ("file".equals(uri.scheme, ignoreCase = true)) {
            val path = uri.path ?: throw IOException("Not a readable file")
            val file = File(path)
            if (!file.isFile || !file.canRead()) throw IOException("Not a readable file")
            FileInputStream(file).use { input ->
                if (!OsConstants.S_ISREG(Os.fstat(input.fd).st_mode)) {
                    throw IOException("Not a regular file")
                }
                probe.setDataSource(input.fd)
            }
            return
        }
        context.contentResolver.openAssetFileDescriptor(uri, "r").use { afd ->
            if (afd == null || !OsConstants.S_ISREG(Os.fstat(afd.fileDescriptor).st_mode)) {
                throw IOException("Not a regular local document")
            }
            when {
                afd.declaredLength >= 0 ->
                    probe.setDataSource(afd.fileDescriptor, afd.startOffset, afd.declaredLength)
                afd.startOffset == 0L ->
                    probe.setDataSource(afd.fileDescriptor)
                else ->
                    throw IOException("Unbounded document segment")
            }
        }
    }
}
