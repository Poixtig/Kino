/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Extracted subscription config merge, atomic save, rollback, and ConfigLibrary persistence. */
internal object SourceControllerConfigPersistence {
    @JvmStatic
    @Throws(Exception::class)
    fun mergeOrSaveConfig(
        a: MainActivity,
        incoming: Cms.Config,
        origin: String?,
        merge: Boolean,
    ) {
        var resolvedOrigin = origin?.trim().orEmpty()
        if (resolvedOrigin.isEmpty() && incoming.origin != null) {
            resolvedOrigin = incoming.origin.trim()
        }
        if (resolvedOrigin.isEmpty() &&
            incoming.sites.isNotEmpty() &&
            incoming.sites[0] != null &&
            incoming.sites[0].api != null
        ) {
            resolvedOrigin = incoming.sites[0].api.trim()
        }
        val configStore = a.configStore
        val multiStore = a.multiSourceStore
        if (!a.privateMode && multiStore != null && configStore != null) {
            val library = ConfigLibrary(configStore.directory)
            val currentCfg = a.config
            if (!multiStore.readState().initialized &&
                currentCfg != null &&
                !currentCfg.raw.isNullOrBlank()
            ) {
                multiStore.ensureMigrated(
                    library,
                    currentCfg.raw,
                    a.configOrigin,
                    a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: "",
                )
            }
            if (multiStore.readState().initialized) {
                saveConfig(a, incoming, resolvedOrigin, merge)
                return
            }
        }
        val existingConfig = a.config
        if (!merge || existingConfig == null || existingConfig.sites.isEmpty()) {
            saveConfig(a, incoming, resolvedOrigin, merge)
            return
        }
        val baseJson =
            try {
                JSONObject(Cms.withoutComments(existingConfig.raw))
            } catch (_: Exception) {
                saveConfig(a, incoming, resolvedOrigin, merge)
                return
            }
        var sitesArr = baseJson.optJSONArray("sites")
        if (sitesArr == null) {
            sitesArr = JSONArray()
            baseJson.put("sites", sitesArr)
        }
        for (ns in incoming.sites) {
            if (ns == null) continue
            for (i in sitesArr.length() - 1 downTo 0) {
                val existing = sitesArr.optJSONObject(i)
                if (existing != null &&
                    (ns.key == existing.optString("key") || ns.api == existing.optString("api"))
                ) {
                    sitesArr.remove(i)
                }
            }
            val sObj =
                JSONObject()
                    .put("key", ns.key)
                    .put("name", ns.name)
                    .put("type", ns.type)
                    .put("api", ns.api)
                    .put("searchable", if (ns.searchable) 1 else 0)
            if (!ns.jar.isNullOrEmpty()) sObj.put("jar", ns.jar)
            if (ns.ext != null) sObj.put("ext", ns.ext)
            sitesArr.put(sObj)
        }
        val mergedRaw = baseJson.toString(2)
        val merged = Cms.parseConfig(mergedRaw, a.configOrigin)
        if (incoming.sites.isNotEmpty() && incoming.sites[0] != null) {
            a.prefs?.edit()?.putString(Prefs.SELECTED_SITE, incoming.sites[0].key)?.apply()
        }
        saveConfig(a, merged, a.configOrigin, false)
    }

    @JvmStatic
    fun pointerStoreFor(a: MainActivity): ConfigStore.PointerStore {
        return object : ConfigStore.PointerStore {
            override fun readCurrentPointers(): ConfigStore.PointerSnapshot {
                val prefs = a.prefs
                val curOrigin =
                    if (prefs != null && prefs.contains(Prefs.ORIGIN)) {
                        prefs.getString(Prefs.ORIGIN, null)
                    } else {
                        null
                    }
                val curSelected =
                    if (prefs != null && prefs.contains(Prefs.SELECTED_SITE)) {
                        prefs.getString(Prefs.SELECTED_SITE, null)
                    } else {
                        null
                    }
                return ConfigStore.PointerSnapshot(
                    curOrigin,
                    curSelected,
                    SourceController.SavedState(a.config, a.configOrigin),
                )
            }

            override fun applyPointers(snapshot: ConfigStore.PointerSnapshot) {
                val prefs = a.prefs ?: return
                val editor = prefs.edit()
                if (snapshot.origin != null) {
                    editor.putString(Prefs.ORIGIN, snapshot.origin)
                } else {
                    editor.remove(Prefs.ORIGIN)
                }
                if (snapshot.selectedSite != null) {
                    editor.putString(Prefs.SELECTED_SITE, snapshot.selectedSite)
                } else {
                    editor.remove(Prefs.SELECTED_SITE)
                }
                editor.apply()
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun saveConfig(a: MainActivity, c: Cms.Config, origin: String?) {
        saveConfig(a, c, origin, true)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun saveConfig(
        a: MainActivity,
        initialConfig: Cms.Config,
        initialOrigin: String?,
        appendToExisting: Boolean,
    ) {
        var c = initialConfig
        var origin =
            when {
                c.warehouse.isNotEmpty() -> c.warehouse
                c.origin.isNotEmpty() -> c.origin
                else -> initialOrigin.orEmpty()
            }
        val store = a.configStore
        val library = if (store != null) ConfigLibrary(store.directory) else null
        var selected = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        val isLocalFile = ConfigLibrary.isLocalFileOrigin(origin)
        var incomingIsEffectiveRuntime =
            TvMultiSourceStore.isEffectiveRuntimeConfig(c, origin) ||
                SubscriptionManager.isMergedOrigin(origin)
        if (library != null && (a.isTvDevice() || !isLocalFile)) {
            try {
                val multiStore = a.multiSourceStore
                if (!a.privateMode &&
                    multiStore != null &&
                    !incomingIsEffectiveRuntime &&
                    !multiStore.readState().initialized
                ) {
                    val prevRaw = a.config?.raw.orEmpty()
                    val prevOrigin = a.configOrigin.orEmpty()
                    multiStore.ensureMigrated(library, prevRaw, prevOrigin, selected)
                }
                rememberConfig(a, library)
                if (!incomingIsEffectiveRuntime) {
                    if (c.raw == null ||
                        Cms.utf8ByteLength(c.raw) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES
                    ) {
                        throw IOException("订阅正文超过 16 MB 限制，原片库已保留")
                    }
                    val id = ConfigLibrary.identity(origin, c.raw)
                    val prevConfig = a.config
                    val previousId =
                        if (prevConfig == null) "" else ConfigLibrary.identity(a.configOrigin, prevConfig.raw)
                    if (id != previousId) {
                        selected = ""
                        for (entry in library.entries()) {
                            if (id == entry.id) selected = entry.selected
                        }
                    }
                    if (!a.privateMode && multiStore != null && multiStore.readState().initialized) {
                        // Validate byte limit, stage candidate content, read back & verify BEFORE
                        // committing index or disabling previous subscriptions on replace.
                        multiStore.importSubscriptionAtomic(
                            library,
                            c.raw,
                            origin,
                            configName(c),
                            appendToExisting,
                            !appendToExisting || isLocalFile,
                            System.currentTimeMillis(),
                        )
                        val rebuilt =
                            multiStore.buildEffectiveConfig(
                                library,
                                a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: "",
                            ) { cfg, st -> SourceController.available(a, cfg, st) }
                        if (rebuilt != null && !rebuilt.stale && rebuilt.config != null) {
                            c = rebuilt.config
                            origin = rebuilt.effectiveOrigin
                            if (rebuilt.resolvedCurrentSiteKey.isNotEmpty()) {
                                selected = rebuilt.resolvedCurrentSiteKey
                            }
                            incomingIsEffectiveRuntime = true
                        }
                    } else {
                        library.remember(c.raw, origin, configName(c), selected)
                    }
                }
            } catch (e: Exception) {
                if (a.isTvDevice()) throw e
            }
        }
        val rawConfig = c.raw
        val targetOrigin = origin
        SourcePicker.applyEdits(a, c, targetOrigin)
        val currentKey = selected
        var hasSelected = false
        var firstAvailable: Cms.Site? = null
        for (s in c.sites) {
            if (SourceController.available(a, c, s)) {
                if (firstAvailable == null) firstAvailable = s
                if (s.key == currentKey) hasSelected = true
            }
        }
        val nextSelectedSite =
            if (!hasSelected && firstAvailable != null) {
                firstAvailable.key
            } else if (hasSelected) {
                currentKey
            } else {
                null
            }
        val pointerStore = pointerStoreFor(a)
        val nextPointers =
            ConfigStore.PointerSnapshot(
                targetOrigin,
                nextSelectedSite,
                SourceController.SavedState(c, targetOrigin),
            )
        if (store != null) {
            store.saveAsync(rawConfig, nextPointers, pointerStore) { seq, error, rolledBackTo ->
                a.ui.post {
                    if (store.latestWriteSeq() != seq || a.isFinishing || a.isDestroyed) {
                        return@post
                    }
                    val stateTag = rolledBackTo?.stateTag
                    if (stateTag is SourceController.SavedState) {
                        a.closeEngines()
                        a.config = stateTag.config
                        a.configOrigin = stateTag.configOrigin.orEmpty()
                        if (a.current != null && a.player == null) {
                            a.refresh()
                        }
                    }
                    a.notice("配置保存失败，已回滚至原配置：${a.message(error)}")
                }
            }
        } else {
            pointerStore.applyPointers(nextPointers)
        }
        a.closeEngines()
        a.config = c
        a.configOrigin = targetOrigin
        if (!isLocalFile && !incomingIsEffectiveRuntime) {
            CloudSyncDialog.onSubscriptionSaved(a, targetOrigin, c.raw)
        }
        a.back.clear()
        val homeScreen = MainActivity.Screen { a.home() }
        a.current = homeScreen
        homeScreen.render?.run()
        a.restore(homeScreen)
        a.toast("已导入 ${c.sites.size} 个来源")
    }

    @JvmStatic
    fun configName(config: Cms.Config?): String {
        if (config == null || config.sites.isEmpty()) return "我的订阅"
        val multi = SubscriptionManager.readMultiSourceMeta(config.raw)
        if (multi.size >= 2) {
            val names = ArrayList<String>(multi.size)
            for (m in multi) {
                if (m.name.isNotEmpty()) names.add(m.name)
            }
            return "${SubscriptionManager.mergedSubscriptionName(names)} · ${config.sites.size} 个片源"
        }
        return config.sites[0].name +
            if (config.sites.size > 1) " · ${config.sites.size} 个片源" else ""
    }

    @JvmStatic
    @Throws(Exception::class)
    fun rememberConfig(a: MainActivity?, library: ConfigLibrary?) {
        val cfg = a?.config
        if (a == null || cfg == null || cfg.raw.isNullOrEmpty() || library == null) {
            return
        }
        // Never write a filtered/merged TV runtime effective config back into ConfigLibrary:
        // raw subscription content is owned per subscription and only updated on import/refresh.
        if (TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin) ||
            SubscriptionManager.isMergedOrigin(a.configOrigin)
        ) {
            return
        }
        library.remember(
            cfg.raw,
            a.configOrigin,
            configName(cfg),
            a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: "",
        )
    }
}
