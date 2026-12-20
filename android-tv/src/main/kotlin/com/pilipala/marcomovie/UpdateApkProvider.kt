// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/** Grants the system installer read access to exactly one verified cache file, never arbitrary paths. */
class UpdateApkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    private fun file(uri: Uri): File {
        if (URI != uri) throw IllegalArgumentException("Unknown update URI")
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        return File(ctx.cacheDir, "updates/release.apk")
    }

    override fun getType(uri: Uri): String {
        file(uri)
        return "application/vnd.android.package-archive"
    }

    @Throws(FileNotFoundException::class)
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<String>?,
        selection: String?,
        args: Array<String>?,
        sort: String?,
    ): Cursor {
        val target = file(uri)
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns)
        val values = Array<Any?>(columns.size) { i ->
            when (columns[i]) {
                OpenableColumns.DISPLAY_NAME -> "Kino-update.apk"
                OpenableColumns.SIZE -> target.length()
                else -> null
            }
        }
        cursor.addRow(values)
        return cursor
    }

    override fun insert(uri: Uri, v: ContentValues?): Uri? {
        throw UnsupportedOperationException()
    }

    override fun delete(uri: Uri, s: String?, a: Array<String>?): Int {
        throw UnsupportedOperationException()
    }

    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?): Int {
        throw UnsupportedOperationException()
    }

    companion object {
        internal const val AUTHORITY = "com.poixtig.kino.updates"
        @JvmField
        internal val URI: Uri = Uri.parse("content://$AUTHORITY/release.apk")
    }
}
