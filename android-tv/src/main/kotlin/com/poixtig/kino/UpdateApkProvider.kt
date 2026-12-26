// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Single-file read-only ContentProvider exposing only the verified cached APK to the package installer.
 */
class UpdateApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        resolveVerifiedApk(uri)
        return APK_MIME_TYPE
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw FileNotFoundException("Read only")
        }
        return ParcelFileDescriptor.open(resolveVerifiedApk(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        args: Array<String>?,
        sort: String?,
    ): Cursor {
        val apkFile = resolveVerifiedApk(uri)
        val cols = projection ?: DEFAULT_COLUMNS
        val row = Array<Any?>(cols.size) { index ->
            when (cols[index]) {
                OpenableColumns.DISPLAY_NAME -> EXPORT_DISPLAY_NAME
                OpenableColumns.SIZE -> apkFile.length()
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("UpdateApkProvider is read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int =
        throw UnsupportedOperationException("UpdateApkProvider is read-only")

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<String>?,
    ): Int = throw UnsupportedOperationException("UpdateApkProvider is read-only")

    private fun resolveVerifiedApk(uri: Uri): File {
        if (uri != URI) {
            throw IllegalArgumentException("Unknown update URI")
        }
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        return File(ctx.cacheDir, CACHE_RELATIVE_PATH)
    }

    companion object {
        internal const val AUTHORITY = "com.poixtig.kino.updates"
        private const val CACHE_RELATIVE_PATH = "updates/release.apk"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val EXPORT_DISPLAY_NAME = "Kino-update.apk"
        private val DEFAULT_COLUMNS = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)

        @JvmField
        internal val URI: Uri = Uri.parse("content://$AUTHORITY/release.apk")
    }
}
