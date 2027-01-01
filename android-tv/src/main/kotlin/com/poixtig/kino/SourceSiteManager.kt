// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceSiteOverrideSupport

import com.poixtig.kino.SourcePicker.DEFAULT_GROUP
import com.poixtig.kino.SourcePicker.invalidatePickerCache
import com.poixtig.kino.SourcePicker.show
import com.poixtig.kino.core.KinoLanServerRuntime
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Modular site override, grouping, batch edit/delete/restore, and programmatic CRUD manager
 * extracted from [SourcePicker] (Phase G3).
 */
internal object SourceSiteManager {

    private const val GLOBAL_REMOVED_KEY = "source-picker:global-removed"

    private fun profile(origin: String?): String = KinoSourceSiteOverrideSupport.profileKey(origin)

    @JvmStatic
    fun loadGlobalRemoved(a: MainActivity?): LinkedHashMap<String, String> =
        KinoSourceSiteOverrideSupport.loadGlobalRemoved(a, GLOBAL_REMOVED_KEY)

    private fun saveGlobalRemoved(a: MainActivity?, map: Map<String, String>) {
        KinoSourceSiteOverrideSupport.saveGlobalRemoved(a, GLOBAL_REMOVED_KEY, map)
    }

    private fun recordRemovedSites(a: MainActivity?, sites: Collection<Cms.Site>?) {
        if (a == null || a.prefs == null || sites.isNullOrEmpty()) return
        val global = loadGlobalRemoved(a)
        var changed = false
        for (s in sites) {
            val id = s.siteId()
            if (id.isNullOrBlank()) continue
            val title = s.name?.trim()?.takeIf { it.isNotEmpty() } ?: id
            val prev = global.put(id.trim(), title)
            if (title != prev) changed = true
        }
        if (changed) saveGlobalRemoved(a, global)
    }

    private fun mergedRemovedMap(a: MainActivity?, config: Cms.Config?): LinkedHashMap<String, String> {
        val merged = loadGlobalRemoved(a)
        val nameById = LinkedHashMap<String, String>()
        if (config != null && !config.raw.isNullOrEmpty()) {
            try {
                val origin = if (config.origin.isNotEmpty()) config.origin else (a?.configOrigin ?: "")
                val rawParsed = Cms.parseConfig(config.raw, origin)
                for (s in rawParsed.sites) {
                    if (s != null && !s.name.isNullOrBlank()) {
                        nameById[s.siteId()] = s.name.trim()
                    }
                }
            } catch (_: Exception) {
            }
        }
        if (a != null && config != null) {
            val saved = loadSavedProfile(a, config)
            val arr = saved.optJSONArray("removed")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id.isEmpty()) continue
                    if (!merged.containsKey(id)) {
                        merged[id] = nameById[id] ?: id
                    }
                }
            }
        }
        for (entry in merged.entries) {
            val id = entry.key
            val knownName = nameById[id]
            if ((entry.value.isEmpty() || entry.value == id) && knownName != null) {
                entry.setValue(knownName)
            }
        }
        return merged
    }

    private fun clearRemovedSite(
        a: MainActivity?,
        config: Cms.Config?,
        siteIdOrNullForAll: String?,
    ): Int {
        if (a == null || a.prefs == null) return 0
        val global = loadGlobalRemoved(a)
        val saved = if (config != null) loadSavedProfile(a, config) else JSONObject()
        val profileRemoved = saved.optJSONArray("removed")
        var restored = 0
        if (siteIdOrNullForAll.isNullOrBlank()) {
            val allIds = LinkedHashSet<String>(global.keys)
            if (profileRemoved != null) {
                for (i in 0 until profileRemoved.length()) {
                    val id = profileRemoved.optString(i, "").trim()
                    if (id.isNotEmpty()) allIds.add(id)
                }
            }
            restored = allIds.size
            global.clear()
            saveGlobalRemoved(a, global)
            if (config != null) {
                saved.remove("removed")
                a.prefs.edit().putString(activeProfileKey(a, config), saved.toString()).apply()
            }
            return restored
        }
        val target = siteIdOrNullForAll.trim()
        if (global.remove(target) != null) {
            restored++
            saveGlobalRemoved(a, global)
        }
        if (config != null && profileRemoved != null) {
            val next = JSONArray()
            var profileMatched = false
            for (i in 0 until profileRemoved.length()) {
                val id = profileRemoved.optString(i, "").trim()
                if (id.isEmpty()) continue
                if (id == target) profileMatched = true else next.put(id)
            }
            if (profileMatched) {
                if (restored == 0) restored = 1
                try {
                    saved.put("removed", next)
                    a.prefs.edit().putString(activeProfileKey(a, config), saved.toString()).apply()
                } catch (_: JSONException) {
                }
            }
        }
        return restored
    }

    @JvmStatic
    fun siteGroup(site: Cms.Site?): String =
        KinoSourceSiteOverrideSupport.siteGroup(site, DEFAULT_GROUP)

    @JvmStatic
    fun applySiteOverride(site: Cms.Site?, ov: JSONObject?) {
        KinoSourceSiteOverrideSupport.applySiteOverride(site, ov)
    }

    @JvmStatic
    @JvmOverloads
    fun applyEditsToConfig(
        config: Cms.Config?,
        saved: JSONObject?,
        globalRemovedIds: Set<String>? = null,
    ) {
        KinoSourceSiteOverrideSupport.applyEditsToConfig(config, saved, globalRemovedIds)
    }

    @JvmStatic
    fun applyEdits(a: MainActivity, config: Cms.Config, origin: String?) {
        var effectiveOrigin = origin
        val legacyProfile = profile(effectiveOrigin)
        if (config.origin.isNotEmpty()) effectiveOrigin = config.origin
        val currentProfile = profile(effectiveOrigin)
        if (currentProfile != legacyProfile &&
            !a.prefs.contains(currentProfile) &&
            a.prefs.contains(legacyProfile)
        ) {
            val old = a.prefs.getString(legacyProfile, "{}")
            a.prefs.edit().putString(currentProfile, old).remove(legacyProfile).apply()
        }
        val saved =
            try {
                JSONObject(a.prefs.getString(currentProfile, "{}"))
            } catch (_: JSONException) {
                JSONObject()
            }
        val globalRemoved = loadGlobalRemoved(a)
        val profileRemoved = saved.optJSONArray("removed")
        if (profileRemoved != null && profileRemoved.length() > 0) {
            var migrated = false
            val nameById = LinkedHashMap<String, String>()
            for (s in config.sites) {
                if (s != null && !s.name.isNullOrBlank()) {
                    nameById[s.siteId()] = s.name.trim()
                }
            }
            for (i in 0 until profileRemoved.length()) {
                val id = profileRemoved.optString(i, "").trim()
                if (id.isNotEmpty() && !globalRemoved.containsKey(id)) {
                    globalRemoved[id] = nameById[id] ?: id
                    migrated = true
                }
            }
            if (migrated) saveGlobalRemoved(a, globalRemoved)
        }
        applyEditsToConfig(config, saved, globalRemoved.keys)
    }

    private fun activeProfileKey(a: MainActivity, config: Cms.Config?): String {
        val origin = if (config != null && config.origin.isNotEmpty()) config.origin else a.configOrigin
        return profile(origin)
    }

    private fun loadSavedProfile(a: MainActivity, config: Cms.Config?): JSONObject =
        try {
            JSONObject(a.prefs.getString(activeProfileKey(a, config), "{}"))
        } catch (_: JSONException) {
            JSONObject()
        }

    private fun hasSiteOverride(a: MainActivity, config: Cms.Config?, site: Cms.Site): Boolean {
        val overrides = loadSavedProfile(a, config).optJSONObject("overrides")
        return overrides != null && (overrides.has(site.siteId()) || overrides.has(site.key))
    }

    private fun collectGroups(config: Cms.Config?, includePresets: Boolean): List<String> =
        KinoSourceSiteOverrideSupport.collectGroups(config, includePresets, DEFAULT_GROUP)

    private fun reloadAndReopen(a: MainActivity, config: Cms.Config?, reopenGroup: String?) {
        val origin = if (config != null && config.origin.isNotEmpty()) config.origin else a.configOrigin
        if (config != null && !config.raw.isNullOrEmpty()) {
            try {
                val fresh = Cms.parseConfig(config.raw, origin)
                applyEdits(a, fresh, origin)
                a.closeEngines()
                a.config = fresh
                ensureValidSelectedSite(a, fresh)
                a.back.clear()
                a.open(MainActivity.Screen { a.home() }, false)
                if (reopenGroup != null) show(a, reopenGroup)
                return
            } catch (_: Exception) {
            }
        }
        a.closeEngines()
        a.config?.let { ensureValidSelectedSite(a, it) }
        a.back.clear()
        a.open(MainActivity.Screen { a.home() }, false)
        if (reopenGroup != null) show(a, reopenGroup)
    }

    private fun ensureValidSelectedSite(a: MainActivity, cfg: Cms.Config) {
        val sel = a.prefs.getString(Prefs.SELECTED_SITE, "")
        for (s in cfg.sites) {
            if (s.key == sel && a.available(s)) return
        }
        val ed = a.prefs.edit().remove(Prefs.SELECTED_SITE)
        for (s in cfg.sites) {
            if (a.available(s)) {
                ed.putString(Prefs.SELECTED_SITE, s.key)
                break
            }
        }
        ed.apply()
    }

    @JvmStatic
    fun showReorderModeDialog(a: MainActivity?, config: Cms.Config?, initialSiteKey: String?) {
        if (a == null || config == null || config.sites.isEmpty()) return
        if (config.sites.size < 2) {
            a.toast("当前仅 1 条线路，无需调序")
            return
        }
        val items = config.sites.map { s ->
            com.poixtig.kino.compose.KinoComposeSourceToolsModal.ReorderSiteItem(
                key = s.key,
                displayName = SourceDisplayName.format(a, s.name),
                group = siteGroup(s),
                badge = if (s.key == a.prefs.getString(Prefs.SELECTED_SITE, "")) "当前" else "",
            )
        }
        com.poixtig.kino.compose.KinoComposeSourceToolsModal.showReorderModal(
            a = a,
            items = items,
            initialSiteKey = initialSiteKey,
            onSave = { orderedKeys ->
                val byKey = LinkedHashMap<String, Cms.Site>(config.sites.size)
                for (s in config.sites) byKey[s.key] = s
                val working = ArrayList<Cms.Site>(orderedKeys.size)
                for (k in orderedKeys) byKey.remove(k)?.let { working.add(it) }
                working.addAll(byKey.values)
                persistWorkingOrder(a, config, working)
                show(a)
            },
            onCancel = { show(a) },
        )
    }

    private fun persistWorkingOrder(
        a: MainActivity?,
        config: Cms.Config,
        working: List<Cms.Site>?,
    ) {
        if (a == null || a.config !== config || working == null) return
        try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val order = JSONArray()
            for (s in working) order.put(s.siteId())
            saved.put("order", order)
            a.prefs.edit().putString(key, saved.toString()).apply()
            GlobalSearchScreen.invalidateContext(a)
            invalidatePickerCache()
            config.sites.clear()
            config.sites.addAll(working)
            a.toast("已保存线路顺序")
        } catch (_: JSONException) {
            a.notice("无法保存线路顺序")
        }
    }

    /** Programmatic reorder by ordered site keys (used by phone companion drag-and-drop). */
    @JvmStatic
    fun reorderSitesProgrammatic(a: MainActivity?, orderedKeys: List<String>?): Boolean {
        val config = a?.config ?: return false
        if (orderedKeys.isNullOrEmpty()) {
            return false
        }
        val reordered = reorderSiteList(config.sites, orderedKeys)
        if (reordered.isEmpty()) return false
        persistWorkingOrder(a, config, reordered)
        return true
    }

    /** Pure helper for deterministic site reordering & unit testing. */
    @JvmStatic
    fun reorderSiteList(
        current: List<Cms.Site>?,
        orderedKeys: List<String>?,
    ): List<Cms.Site> {
        val out = ArrayList<Cms.Site>()
        if (current.isNullOrEmpty()) return out
        val byKey = LinkedHashMap<String, Cms.Site>()
        val byId = LinkedHashMap<String, Cms.Site>()
        for (s in current) {
            if (s == null) continue
            if (s.key != null) byKey[s.key] = s
            byId[s.siteId()] = s
        }
        val placed = LinkedHashSet<Cms.Site>()
        if (orderedKeys != null) {
            for (k in orderedKeys) {
                if (k.isNullOrBlank()) continue
                val clean = k.trim()
                val match = byKey[clean] ?: byId[clean]
                if (match != null && placed.add(match)) {
                    out.add(match)
                }
            }
        }
        for (s in current) {
            if (s != null && placed.add(s)) {
                out.add(s)
            }
        }
        return out
    }

    /** Programmatic batch group update (used by phone companion multi-select). */
    @JvmStatic
    fun batchGroupSitesProgrammatic(
        a: MainActivity?,
        keys: List<String>?,
        targetGroup: String?,
    ): Int {
        if (a == null ||
            a.config == null ||
            keys.isNullOrEmpty() ||
            targetGroup.isNullOrBlank()
        ) {
            return 0
        }
        val cleanGroup = targetGroup.trim()
        val targets = ArrayList<Cms.Site>()
        for (k in keys) {
            val s = findSiteByKeyOrId(a.config, k)
            if (s != null && !targets.contains(s)) targets.add(s)
        }
        if (targets.isEmpty()) return 0
        return try {
            val profileKey = activeProfileKey(a, a.config)
            val saved = loadSavedProfile(a, a.config)
            val overrides = saved.optJSONObject("overrides") ?: JSONObject()
            for (s in targets) {
                val ov = overrides.optJSONObject(s.siteId()) ?: JSONObject()
                ov.put("group", cleanGroup)
                overrides.put(s.siteId(), ov)
                s.group = cleanGroup
            }
            saved.put("overrides", overrides)
            a.prefs.edit().putString(profileKey, saved.toString()).apply()
            invalidatePickerCache()
            targets.size
        } catch (_: JSONException) {
            0
        }
    }

    private fun clearSiteOverride(
        a: MainActivity,
        config: Cms.Config,
        site: Cms.Site,
        returnGroup: String?,
    ) {
        if (a.config !== config) return
        val key = activeProfileKey(a, config)
        val saved = loadSavedProfile(a, config)
        val overrides = saved.optJSONObject("overrides")
        if (overrides != null) {
            overrides.remove(site.siteId())
            overrides.remove(site.key)
        }
        a.prefs.edit().putString(key, saved.toString()).apply()
        a.toast("已恢复原始线路配置")
        reloadAndReopen(a, config, returnGroup ?: "全部")
    }

    @JvmStatic
    fun showEditSiteDialog(
        a: MainActivity,
        config: Cms.Config,
        site: Cms.Site,
        returnGroup: String?,
    ) {
        if (a.config !== config) return
        val extInitial = site.ext?.toString().orEmpty()
        val initialDraft = com.poixtig.kino.compose.KinoComposeSourceToolsModal.EditSiteDraft(
            name = site.name,
            group = siteGroup(site),
            api = site.api,
            playUrl = site.playUrl,
            ext = extInitial,
            searchable = site.searchable,
        )
        val hasOverride = hasSiteOverride(a, config, site)
        com.poixtig.kino.compose.KinoComposeSourceToolsModal.showEditSiteModal(
            a = a,
            title = "编辑线路 · ${SourceDisplayName.format(a, site.name)}",
            initial = initialDraft,
            presetGroups = collectGroups(config, true),
            hasOverride = hasOverride,
            onSave = { draft ->
                val ok = editSiteProgrammatic(
                    a = a,
                    siteKey = site.key,
                    newName = draft.name,
                    newGroup = draft.group.ifEmpty { DEFAULT_GROUP },
                    newApi = draft.api,
                    newPlayUrl = draft.playUrl,
                    newExt = draft.ext,
                    searchable = draft.searchable,
                )
                if (ok) {
                    a.toast("已保存线路修改")
                    reloadAndReopen(a, config, returnGroup ?: "全部")
                } else {
                    a.notice("无法保存线路修改")
                }
            },
            onResetOverride = if (hasOverride) {
                { clearSiteOverride(a, config, site, returnGroup) }
            } else {
                null
            },
            onCancel = { show(a, returnGroup ?: "全部") },
        )
    }

    @JvmStatic
    fun edit(
        a: MainActivity,
        config: Cms.Config,
        site: Cms.Site,
        target: Int,
        reopenGroup: String?,
    ) {
        if (a.config !== config) return
        try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val sites = ArrayList<Cms.Site>(config.sites)
            sites.remove(site)
            if (target >= 0) {
                sites.add(target, site)
            } else {
                recordRemovedSites(a, listOf(site))
                val hidden = saved.optJSONArray("removed") ?: JSONArray()
                saved.put("removed", hidden.put(site.siteId()))
            }
            val order = JSONArray()
            for (s in sites) order.put(s.siteId())
            saved.put("order", order)
            val editor = a.prefs.edit().putString(key, saved.toString())
            if (target < 0 && site.key == a.prefs.getString(Prefs.SELECTED_SITE, "")) {
                editor.remove(Prefs.SELECTED_SITE)
                for (s in sites) {
                    if (a.available(s)) {
                        editor.putString(Prefs.SELECTED_SITE, s.key)
                        break
                    }
                }
            }
            editor.apply()
            GlobalSearchScreen.invalidateContext(a)
            config.sites.clear()
            config.sites.addAll(sites)
            a.back.clear()
            a.open(MainActivity.Screen { a.home() }, false)
            if (target < 0 && config.sites.isEmpty()) {
                a.toast("已删除全部线路，可在「恢复已删」找回或导入新源")
            }
            show(a, reopenGroup ?: "全部")
        } catch (_: JSONException) {
            a.notice("无法保存线路顺序")
        }
    }

    @JvmStatic
    fun isSiteOverridden(a: MainActivity?, config: Cms.Config?, site: Cms.Site?): Boolean =
        a != null && config != null && site != null && hasSiteOverride(a, config, site)

    @JvmStatic
    fun overriddenSiteIds(a: MainActivity?, config: Cms.Config?): Set<String> {
        val out = HashSet<String>()
        if (a == null || config == null) return out
        try {
            val overrides = loadSavedProfile(a, config).optJSONObject("overrides")
            if (overrides != null) {
                val keys = overrides.keys()
                while (keys.hasNext()) {
                    out.add(keys.next())
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun collectGroupsForAdmin(config: Cms.Config?): List<String> = collectGroups(config, true)

    private fun findSiteByKeyOrId(config: Cms.Config?, keyOrId: String?): Cms.Site? {
        if (config == null || config.sites == null || keyOrId.isNullOrBlank()) {
            return null
        }
        val clean = keyOrId.trim()
        for (s in config.sites) {
            if (s != null && (clean == s.key || clean == s.siteId())) {
                return s
            }
        }
        return null
    }

    @JvmStatic
    fun selectSiteProgrammatic(a: MainActivity?, siteKey: String?): Boolean {
        if (a == null || a.config == null) return false
        val site = findSiteByKeyOrId(a.config, siteKey)
        if (site == null || !a.available(site)) return false
        invalidatePickerCache()
        saveSelectedSiteOnly(a, site.key)
        val cur = a.current
        val retainedHome = cur?.retainedHome
        if (cur != null && cur.home && retainedHome != null) {
            val sy = a.scroll?.scrollY ?: 0
            retainedHome.switchSiteInPlace(site, 0, sy)
        }
        return true
    }

    @JvmStatic
    fun togglePreferredSiteProgrammatic(a: MainActivity?, siteKey: String?): Boolean {
        if (a == null || a.config == null || a.prefs == null) return false
        val site = findSiteByKeyOrId(a.config, siteKey)
        if (site == null || !a.available(site)) return false
        val wasPref = SourcePreferences.isPreferred(a, site)
        a.prefs
            .edit()
            .putString(Prefs.PREFERRED_SITE, if (wasPref) "" else SourcePreferences.identity(site))
            .apply()
        invalidatePickerCache()
        return !wasPref
    }

    @JvmStatic
    fun moveSiteProgrammatic(a: MainActivity?, siteKey: String?, direction: String?): Boolean {
        if (a == null || a.prefs == null) return false
        val config = a.config ?: return false
        val site = findSiteByKeyOrId(config, siteKey) ?: return false
        val index = config.sites.indexOf(site)
        if (index < 0) return false
        val target =
            when (direction) {
                "top" -> 0
                "up" -> max(0, index - 1)
                "down" -> min(config.sites.size - 1, index + 1)
                else -> index
            }
        if (target == index) return true
        return try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val sites = ArrayList<Cms.Site>(config.sites)
            sites.remove(site)
            sites.add(target, site)
            val order = JSONArray()
            for (s in sites) order.put(s.siteId())
            saved.put("order", order)
            a.prefs.edit().putString(key, saved.toString()).apply()
            config.sites.clear()
            config.sites.addAll(sites)
            invalidatePickerCache()
            GlobalSearchScreen.invalidateContext(a)
            true
        } catch (_: JSONException) {
            false
        }
    }

    @JvmStatic
    fun setSiteGroupProgrammatic(
        a: MainActivity?,
        siteKeys: List<String>?,
        newGroup: String?,
    ): Int {
        if (a == null || a.config == null || a.prefs == null || siteKeys == null) return 0
        val clean = newGroup?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_GROUP
        val config = a.config
        return try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val overrides = saved.optJSONObject("overrides") ?: JSONObject()
            var updated = 0
            for (sk in siteKeys) {
                val s = findSiteByKeyOrId(config, sk) ?: continue
                val id = s.siteId()
                val ov = overrides.optJSONObject(id) ?: JSONObject()
                ov.put("group", clean)
                overrides.put(id, ov)
                s.group = clean
                updated++
            }
            if (updated > 0) {
                saved.put("overrides", overrides)
                a.prefs.edit().putString(key, saved.toString()).apply()
                invalidatePickerCache()
            }
            updated
        } catch (_: JSONException) {
            0
        }
    }

    @JvmStatic
    fun editSiteProgrammatic(
        a: MainActivity?,
        siteKey: String?,
        newName: String?,
        newGroup: String?,
        newApi: String?,
        newPlayUrl: String?,
        newExt: String?,
        searchable: Boolean,
    ): Boolean {
        if (a == null || a.config == null || a.prefs == null) return false
        val config = a.config
        val site = findSiteByKeyOrId(config, siteKey) ?: return false
        val cleanName = newName?.trim() ?: ""
        val cleanApi = newApi?.trim() ?: ""
        val cleanGroup = newGroup?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_GROUP
        if (cleanName.isEmpty() || cleanApi.isEmpty()) return false
        return try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val overrides = saved.optJSONObject("overrides") ?: JSONObject()
            val ov =
                JSONObject().apply {
                    put("name", cleanName)
                    put("group", cleanGroup)
                    put("api", cleanApi)
                    put("playUrl", newPlayUrl?.trim() ?: "")
                    put("ext", newExt ?: "")
                    put("searchable", searchable)
                }
            overrides.put(site.siteId(), ov)
            saved.put("overrides", overrides)
            a.prefs.edit().putString(key, saved.toString()).apply()
            applySiteOverride(site, ov)
            synchronized(a) {
                val old = a.engines.remove(site.key)
                if (old != null) {
                    a.worker.execute {
                        try {
                            old.close()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            invalidatePickerCache()
            GlobalSearchScreen.invalidateContext(a)
            true
        } catch (_: JSONException) {
            false
        }
    }

    @JvmStatic
    fun removeSitesProgrammatic(a: MainActivity?, siteKeys: List<String>?): Int {
        if (a == null || a.prefs == null || siteKeys.isNullOrEmpty()) {
            return 0
        }
        val config = a.config ?: return 0
        val toRemove = ArrayList<Cms.Site>()
        for (sk in siteKeys) {
            val s = findSiteByKeyOrId(config, sk)
            if (s != null && !toRemove.contains(s)) toRemove.add(s)
        }
        if (toRemove.isEmpty()) return 0
        return try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val hidden = saved.optJSONArray("removed") ?: JSONArray()
            val hiddenSet = LinkedHashSet<String>()
            for (i in 0 until hidden.length()) {
                val v = hidden.optString(i)
                if (v.isNotEmpty()) hiddenSet.add(v)
            }
            recordRemovedSites(a, toRemove)
            for (s in toRemove) {
                hiddenSet.add(s.siteId())
                config.sites.remove(s)
            }
            val nextHidden = JSONArray()
            for (id in hiddenSet) nextHidden.put(id)
            saved.put("removed", nextHidden)
            val order = JSONArray()
            for (s in config.sites) order.put(s.siteId())
            saved.put("order", order)
            a.prefs.edit().putString(key, saved.toString()).apply()
            ensureValidSelectedSite(a, config)
            invalidatePickerCache()
            GlobalSearchScreen.invalidateContext(a)
            toRemove.size
        } catch (_: JSONException) {
            0
        }
    }

    @JvmStatic
    fun listRemovedSitesProgrammatic(a: MainActivity?): List<Array<String>> {
        val out = ArrayList<Array<String>>()
        if (a == null || a.config == null || a.prefs == null) return out
        val removedMap = mergedRemovedMap(a, a.config)
        for ((k, v) in removedMap) {
            out.add(arrayOf(k, v))
        }
        return out
    }

    @JvmStatic
    fun restoreSitesProgrammatic(a: MainActivity?, siteIdOrNullForAll: String?): Int {
        if (a == null || a.prefs == null) return 0
        val config = a.config ?: return 0
        val restoredCount = clearRemovedSite(a, config, siteIdOrNullForAll)
        if (restoredCount <= 0) return 0
        val origin = if (config.origin.isNotEmpty()) config.origin else a.configOrigin
        if (!config.raw.isNullOrEmpty()) {
            try {
                val fresh = Cms.parseConfig(config.raw, origin)
                applyEdits(a, fresh, origin)
                a.closeEngines()
                a.config = fresh
                ensureValidSelectedSite(a, fresh)
            } catch (_: Exception) {
            }
        }
        invalidatePickerCache()
        GlobalSearchScreen.invalidateContext(a)
        return restoredCount
    }

    @JvmStatic
    fun commitSelectedSiteForCrashGuard(a: MainActivity?, siteKey: String?) {
        if (a == null || a.prefs == null) return
        a.prefs
            .edit()
            .putString(Prefs.SELECTED_SITE, siteKey)
            .putString(Prefs.LOADING_SITE, siteKey)
            .apply()
    }

    @JvmField
    val SITE_PERSIST_EXECUTOR: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("kino-site-persist", 1, 64)

    @JvmField
    val SITE_PERSIST_SEQ: AtomicLong = AtomicLong(0L)

    @JvmStatic
    fun saveSelectedSiteOnly(a: MainActivity?, siteKey: String?) {
        if (a == null || a.prefs == null) return
        val clean = siteKey ?: ""
        a.prefs.edit().putString(Prefs.SELECTED_SITE, clean).apply()
        if (a.multiSourceStore != null && a.multiSourceStore.readState().initialized) {
            val store = a.multiSourceStore
            SITE_PERSIST_EXECUTOR.execute {
                try {
                    val raw = TvMultiSourceStore.extractRawKeyFromStable(clean)
                    val shortId = TvMultiSourceStore.extractShortSubIdFromStable(clean)
                    var subId = ""
                    for (r in store.readState().subscriptions) {
                        if (TvMultiSourceStore.stableShortId(r.id) == shortId) {
                            subId = r.id
                            break
                        }
                    }
                    store.setCurrentSite(clean, subId, raw)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
