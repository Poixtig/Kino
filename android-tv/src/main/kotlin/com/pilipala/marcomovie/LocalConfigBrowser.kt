// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import java.io.File
import java.io.IOException
import java.util.Locale

/** Read-only fallback for TV firmware without a document picker. */
internal object LocalConfigBrowser {
    const val REQUEST_READ: Int = 1452

    @Volatile
    private var pendingLiveOnly: Boolean = false

    @JvmStatic
    @JvmOverloads
    fun open(a: MainActivity, liveOnly: Boolean = false) {
        pendingLiveOnly = liveOnly
        if (Build.VERSION.SDK_INT >= 23 &&
            a.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            a.requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE),
                REQUEST_READ,
            )
            return
        }
        val roots = ArrayList<File>()
        val labels = ArrayList<String>()
        @Suppress("DEPRECATION")
        val downloads =
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (downloads != null) {
            roots.add(downloads)
            labels.add("下载目录")
        }
        @Suppress("DEPRECATION")
        val extStorage = Environment.getExternalStorageDirectory()
        if (extStorage != null && !roots.contains(extStorage)) {
            roots.add(extStorage)
            labels.add("内部存储")
        }
        val dirs = a.getExternalFilesDirs(null)
        if (dirs != null) {
            for (dir in dirs) {
                if (dir == null) continue
                val full = dir.absolutePath
                val cut = full.indexOf("/Android/data/")
                if (cut > 0) {
                    val volume = File(full.substring(0, cut))
                    if (!roots.contains(volume)) {
                        roots.add(volume)
                        labels.add("外部存储 / U盘 · ${volume.name}")
                    }
                }
                if (!roots.contains(dir)) {
                    roots.add(dir)
                    labels.add("应用专属目录 · ${dir.name}")
                }
            }
        }
        val dialogTitle = if (liveOnly) "选择本地直播源文件的位置" else "选择配置文件的位置"
        val altLabel = if (liveOnly) "扫码 / 网址导入" else "手机扫码"
        AppDialog.Builder(a)
            .setTitle(dialogTitle)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which in roots.indices) {
                    val picked = roots[which]
                    folder(a, picked, picked, liveOnly)
                }
            }
            .setNegativeButton(altLabel) { _, _ ->
                if (liveOnly) SourceController.showLiveImportDialog(a) else a.importDialog()
            }
            .show()
    }

    @JvmStatic
    fun resumeAfterPermission(a: MainActivity, granted: Boolean) {
        val liveOnly = pendingLiveOnly
        when {
            granted -> open(a, liveOnly)
            liveOnly -> {
                a.toast("未获得存储读取权限，可改用手机扫码或输入网址导入直播源")
                SourceController.showLiveImportDialog(a)
            }
            else -> a.importDialog()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun supported(name: String?, liveOnly: Boolean = false): Boolean {
        if (name == null) return false
        val s = name.lowercase(Locale.ROOT)
        if (liveOnly) {
            return s.endsWith(".m3u") ||
                s.endsWith(".m3u8") ||
                s.endsWith(".txt") ||
                s.endsWith(".json")
        }
        return s.endsWith(".json") ||
            s.endsWith(".txt") ||
            s.endsWith(".zip") ||
            s.endsWith(".m3u") ||
            s.endsWith(".m3u8") ||
            s.endsWith(".py") ||
            s.endsWith(".js") ||
            s.endsWith(".mjs")
    }

    private fun folder(a: MainActivity, root: File, current: File, liveOnly: Boolean) {
        val generation = a.generation
        a.worker.execute {
            val entries = ArrayList<File>()
            try {
                val list = current.listFiles()
                val prefix = root.canonicalPath + File.separator
                if (list != null) {
                    for (f in list) {
                        if (!f.isHidden &&
                            (f.isDirectory || (f.isFile && supported(f.name, liveOnly))) &&
                            f.canonicalPath.startsWith(prefix)
                        ) {
                            entries.add(f)
                        }
                    }
                }
                entries.sortWith { x, y ->
                    if (x.isDirectory == y.isDirectory) {
                        x.name.compareTo(y.name, ignoreCase = true)
                    } else if (x.isDirectory) {
                        -1
                    } else {
                        1
                    }
                }
            } catch (_: IOException) {
                entries.clear()
            } catch (_: SecurityException) {
                entries.clear()
            }
            a.ui.post {
                if (a.isFinishing || generation != a.generation) return@post
                page(a, root, current, entries, 0, liveOnly)
            }
        }
    }

    private fun page(
        a: MainActivity,
        root: File,
        current: File,
        entries: List<File>,
        start: Int,
        liveOnly: Boolean,
    ) {
        val end = minOf(start + 32, entries.size)
        val labels = ArrayList<String>(end - start + 3)
        labels.add(if (current == root) "返回存储位置" else "上一级目录")
        for (i in start until end) {
            val f = entries[i]
            labels.add(f.name + if (f.isDirectory) "/" else "")
        }
        val prev = if (start > 0) labels.size else -1
        if (prev >= 0) labels.add("上一页")
        val next = if (end < entries.size) labels.size else -1
        if (next >= 0) labels.add("下一页")
        val emptyTitle =
            if (liveOnly) "此目录没有可读取的直播源文件 (M3U/TXT/JSON)" else "此目录没有可读取的配置文件"
        val title = if (entries.isEmpty()) emptyTitle else current.name
        val altLabel = if (liveOnly) "扫码 / 网址导入" else "手机扫码"
        val picker =
            AppDialog.Builder(a)
                .setTitle(title)
                .setItems(labels.toTypedArray()) { _, w ->
                    when (w) {
                        0 -> {
                            val parent = current.parentFile
                            if (current == root || parent == null) {
                                open(a, liveOnly)
                            } else {
                                folder(a, root, parent, liveOnly)
                            }
                        }
                        prev -> page(a, root, current, entries, maxOf(0, start - 32), liveOnly)
                        next -> page(a, root, current, entries, end, liveOnly)
                        else -> {
                            val idx = start + w - 1
                            if (idx !in entries.indices) return@setItems
                            val selected = entries[idx]
                            if (selected.isDirectory) {
                                folder(a, root, selected, liveOnly)
                            } else {
                                TvLocalSourceImporter.importUris(
                                    a,
                                    listOf(Uri.fromFile(selected)),
                                    liveOnly,
                                )
                            }
                        }
                    }
                }
                .setNegativeButton(altLabel) { _, _ ->
                    if (liveOnly) SourceController.showLiveImportDialog(a) else a.importDialog()
                }
        if (!liveOnly) {
            val files = entries.filter { it.isFile }
            if (files.isNotEmpty()) {
                picker.setNeutralButton("批量选择") { _, _ -> chooseFiles(a, files) }
            }
        }
        picker.show()
    }

    private fun chooseFiles(a: MainActivity, files: List<File>) {
        val names = files.map { it.name }
        val list = ListView(a)
        list.layoutParams =
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                minOf(a.dp(240f), maxOf(a.dp(80f), a.windowHeight() / 3)),
            )
        list.choiceMode = ListView.CHOICE_MODE_MULTIPLE
        list.adapter =
            ArrayAdapter(a, android.R.layout.simple_list_item_multiple_choice, names)
        AppDialog.Builder(a)
            .setTitle("选择要添加的本地文件")
            .setView(list)
            .setNegativeButton("取消", null)
            .setPositiveButton("添加所选") { _, _ ->
                val uris = ArrayList<Uri>()
                for (i in files.indices) {
                    if (list.isItemChecked(i)) uris.add(Uri.fromFile(files[i]))
                }
                if (uris.isEmpty()) {
                    a.toast("未选择文件")
                } else {
                    TvLocalSourceImporter.importUris(a, uris, false)
                }
            }
            .show()
    }
}
