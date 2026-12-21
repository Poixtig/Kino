// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.LinkedHashSet
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

/** Imports each selected document independently, then rebuilds the public TV catalog once. */
internal class TvLocalSourceImporter(private val activity: MainActivity) {
    private val scope: ConfigStore? = activity.configStore
    private val filesDir: File = activity.filesDir
    private val store: TvMultiSourceStore? =
        if (activity.isTvDevice() && !activity.privateMode) activity.multiSourceStore else null
    private val library: ConfigLibrary? =
        if (store == null || scope == null) null else ConfigLibrary(scope.directory)
    private val initialConfig: Cms.Config? = activity.config
    private val initialOrigin: String? = activity.configOrigin
    private var addedSubscription: Boolean = false

    private fun displayName(uri: Uri): String {
        try {
            activity.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val name = c.getString(0)
                        if (name != null && name.trim().isNotEmpty()) return name.trim()
                    }
                }
        } catch (_: RuntimeException) {
        }
        val fallback = uri.lastPathSegment
        return if (fallback.isNullOrEmpty()) "imported" else File(fallback).name
    }

    internal fun active(): Boolean =
        !activity.isFinishing &&
            !activity.isDestroyed &&
            !activity.switchingPrivacy &&
            scope === activity.configStore

    @Throws(IOException::class)
    private fun checkActive() {
        if (!active()) throw IOException("导入已关闭")
    }

    @Throws(Exception::class)
    internal fun add(name: String, bytes: ByteArray, origin: String, preferLive: Boolean) {
        checkActive()
        val source =
            LocalSourcePackage.fromDocument(
                activity,
                filesDir,
                name,
                bytes,
                origin,
                preferLive,
                LocalSourcePackage.CancelCheck { checkActive() },
            )
        checkActive()
        val targetStore = store
        val targetLibrary = library
        if (source.liveChannels > 0) {
            onUi {
                SourceController.upsertCustomLiveSource(
                    activity,
                    "$name (${source.liveChannels}台)",
                    source.origin,
                )
            }
        } else if (targetStore != null && targetLibrary != null) {
            if (!targetStore.readState().initialized) {
                val selectedSite = activity.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
                targetStore.ensureMigrated(
                    targetLibrary,
                    initialConfig?.raw ?: "",
                    initialOrigin,
                    selectedSite,
                )
            }
            targetStore.importSubscriptionAtomic(
                targetLibrary,
                source.config.raw,
                source.origin,
                name,
                true,
                false,
                System.currentTimeMillis(),
            )
            addedSubscription = true
        } else {
            onUi {
                SourceController.mergeOrSaveConfig(activity, source.config, source.origin, true)
            }
        }
    }

    @Throws(Exception::class)
    internal fun refresh() {
        val targetStore = store
        val targetLibrary = library
        if (addedSubscription && targetStore != null && targetLibrary != null) {
            val preferredSite = activity.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
            val built =
                targetStore.buildEffectiveConfig(
                    targetLibrary,
                    preferredSite,
                ) { cfg, site -> SourceController.available(activity, cfg, site) }
            onUi { activity.applyMultiSourceEffectiveBuild(built, false, 0, 0, null) }
        } else {
            onUi { activity.refresh() }
        }
    }

    @Throws(Exception::class)
    private fun onUi(action: () -> Unit) {
        val applied =
            FutureTask<Void> {
                if (!active()) throw IOException("导入已关闭")
                action()
                null
            }
        if (!activity.ui.post(applied)) throw IOException("导入已关闭")
        try {
            applied.get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("导入已取消", e)
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is Exception) throw cause
            throw e
        }
    }

    companion object {
        @JvmStatic
        fun importSelection(a: MainActivity, intent: Intent?, preferLive: Boolean) {
            if (intent == null) return
            val documents = LinkedHashSet<Uri>()
            val selected = intent.clipData
            if (selected != null) {
                for (i in 0 until selected.itemCount) {
                    val uri = selected.getItemAt(i)?.uri
                    if (uri != null) documents.add(uri)
                }
            }
            intent.data?.let { documents.add(it) }
            importUris(a, documents, preferLive)
        }

        @JvmStatic
        fun importUris(a: MainActivity, documents: Collection<Uri>?, preferLive: Boolean) {
            if (documents.isNullOrEmpty()) return
            val batch = TvLocalSourceImporter(a)
            a.toast("正在导入 ${documents.size} 个本地文件…")
            a.worker.execute {
                var accepted = 0
                val errors = StringBuilder()
                for (uri in documents) {
                    if (!batch.active()) return@execute
                    val name = batch.displayName(uri)
                    try {
                        val bytes =
                            a.contentResolver.openInputStream(uri).use { input ->
                                readDocument(input)
                            }
                        batch.add(
                            name,
                            bytes,
                            Cms.localImportOrigin(uri.scheme, uri.toString()),
                            preferLive,
                        )
                        accepted++
                    } catch (e: Exception) {
                        errors.append('\n').append(name).append('：').append(a.message(e))
                    }
                }
                try {
                    batch.refresh()
                } catch (e: Exception) {
                    errors.append("\n片源列表刷新失败：").append(a.message(e))
                }
                val summary = "已导入 $accepted/${documents.size} 个本地文件"
                a.ui.post {
                    if (!batch.active()) return@post
                    if (errors.isNotEmpty()) a.notice(summary + errors) else a.toast(summary)
                }
            }
        }

        @Throws(IOException::class)
        private fun readDocument(input: InputStream?): ByteArray {
            if (input == null) throw IOException("文件无法打开")
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val n = input.read(buffer)
                if (n == -1) break
                if (out.size() + n > LocalSourcePackage.MAX_DOCUMENT_BYTES) {
                    throw IOException("文件超过 28 MB")
                }
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }
    }
}
