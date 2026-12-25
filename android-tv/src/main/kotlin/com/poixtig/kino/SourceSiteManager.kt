// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceSiteOverrideSupport

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.SourcePicker.DEFAULT_GROUP
import com.poixtig.kino.SourcePicker.invalidatePickerCache
import com.poixtig.kino.SourcePicker.refreshVisibleShellInPlace
import com.poixtig.kino.SourcePicker.show
import com.poixtig.kino.core.KinoLanServerRuntime
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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
        if (a.config != null) ensureValidSelectedSite(a, a.config!!)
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

    /**
     * Opens the line management dialog while preserving scroll & focus on [focusSiteKey]
     * (so moving, editing, or changing groups never jumps back to index 0).
     */
    @JvmStatic
    @JvmOverloads
    fun manage(a: MainActivity, focusSiteKey: String? = null, filterGroup: String? = null) {
        val config = a.config
        if (config == null) {
            a.notice("暂无可管理的线路")
            return
        }
        val removedCount = mergedRemovedMap(a, config).size
        if (config.sites.isEmpty() && removedCount == 0) {
            a.notice("暂无可管理的线路")
            return
        }
        val activeGroup =
            if (filterGroup == null || filterGroup.trim().isEmpty() || "全部" == filterGroup.trim()) {
                null
            } else {
                filterGroup.trim()
            }

        var dialogRef: AppDialog? = null
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = true }
        val listBox = a.vertical()
        listBox.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(12f))
        scroll.addView(listBox, FrameLayout.LayoutParams(-1, -2))

        if (config.sites.size >= 2) {
            addManageRow(
                a,
                listBox,
                "▸ 遥控器连续调序模式（↑ / ↓ 移动，← 置顶 / → 置底）",
                true,
            ) {
                dialogRef?.dismiss()
                showReorderModeDialog(a, config, focusSiteKey)
            }
        }
        if (config.sites.isNotEmpty()) {
            addManageRow(a, listBox, "▸ 批量移动线路到分组…", true) {
                dialogRef?.dismiss()
                showBatchGroupDialog(a, config)
            }
            addManageRow(a, listBox, "▸ 批量删除多条线路…", true) {
                dialogRef?.dismiss()
                showBatchDeleteDialog(a, config)
            }
        }
        if (removedCount > 0) {
            addManageRow(a, listBox, "↺ 恢复已删除的线路（$removedCount 条）", true) {
                dialogRef?.dismiss()
                showRestoreRemovedDialog(a, config)
            }
        }

        var targetFocusRow: View? = null
        for (i in 0 until config.sites.size) {
            val site = config.sites[i]
            if (activeGroup != null && activeGroup != siteGroup(site)) continue
            val rowLabel = "${i + 1}. [${siteGroup(site)}] ${SourceDisplayName.format(a, site.name)}"
            val row =
                addManageRow(a, listBox, rowLabel, false) {
                    dialogRef?.dismiss()
                    showSiteActionMenu(a, config, site, null)
                }
            row.tag = "manage-site:${site.key}"
            if (!focusSiteKey.isNullOrEmpty() &&
                (focusSiteKey == site.key || focusSiteKey == site.siteId())
            ) {
                targetFocusRow = row
            }
        }

        val manageWrap = a.vertical()
        val groups = collectGroups(config, false)
        if (groups.size >= 2) {
            val groupBarScroll =
                HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
            val groupRow =
                LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(a.dp(12f), a.dp(4f), a.dp(12f), a.dp(6f))
                }
            val tabs = ArrayList<String>(groups.size + 1)
            tabs.add("全部")
            tabs.addAll(groups)
            for (g in tabs) {
                val sel = ("全部" == g && activeGroup == null) || (activeGroup != null && activeGroup == g)
                val pill =
                    Button(a).apply {
                        isAllCaps = false
                        textSize = 12.5f
                        isSingleLine = true
                        text = g
                        setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(6f))
                        minimumHeight = 0
                        minHeight = 0
                        isFocusable = true
                        isFocusableInTouchMode = false
                    }
                styleManageRow(a, pill, false, sel, false)
                pill.setOnFocusChangeListener { _, f -> styleManageRow(a, pill, f, sel, false) }
                pill.setOnClickListener {
                    dialogRef?.dismiss()
                    manage(a, null, if ("全部" == g) null else g)
                }
                val plp = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = a.dp(8f) }
                groupRow.addView(pill, plp)
            }
            groupBarScroll.addView(groupRow, FrameLayout.LayoutParams(-2, -2))
            manageWrap.addView(groupBarScroll, LinearLayout.LayoutParams(-1, -2))
        }
        val maxListH = min(a.dp(420f), max(a.dp(240f), (a.windowHeight() * 0.58f).roundToInt()))
        manageWrap.addView(scroll, LinearLayout.LayoutParams(-1, maxListH))

        val dialog =
            AppDialog.Builder(a)
                .setTitle("管理线路（共 ${config.sites.size} 条）")
                .setView(manageWrap)
                .setNegativeButton("返回") { _, _ ->
                    if (!refreshVisibleShellInPlace(a)) show(a)
                }
                .create()
        dialogRef = dialog
        dialog.show()

        val focusTarget =
            targetFocusRow ?: if (listBox.childCount > 0) listBox.getChildAt(0) else null
        if (focusTarget != null) {
            scroll.post {
                try {
                    val y = max(0, focusTarget.top - a.dp(96f))
                    scroll.scrollTo(0, y)
                    focusTarget.requestFocus()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun addManageRow(
        a: MainActivity,
        parent: LinearLayout,
        text: String,
        isAction: Boolean,
        onClick: (() -> Unit)?,
    ): Button {
        val b =
            Button(a).apply {
                isAllCaps = false
                this.text = text
                textSize = if (isAction) 14f else 14.5f
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
                setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
                isFocusable = true
                isFocusableInTouchMode = false
            }
        styleManageRow(a, b, false, isAction, false)
        b.setOnFocusChangeListener { _, hasFocus -> styleManageRow(a, b, hasFocus, isAction, false) }
        b.setOnClickListener { onClick?.invoke() }
        val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(6f) }
        parent.addView(b, lp)
        return b
    }

    private fun styleManageRow(
        a: MainActivity,
        b: Button,
        focused: Boolean,
        isAction: Boolean,
        grabbed: Boolean,
    ) {
        if (grabbed) {
            TvSurface.applyRounded(b, 0x52ffffff, a.dp(10f).toFloat(), Color.WHITE, max(2, a.dp(2f)))
            b.setTextColor(Color.WHITE)
            b.setTypeface(null, Typeface.BOLD)
        } else if (focused) {
            TvSurface.applyRounded(b, Color.WHITE, a.dp(10f).toFloat(), Color.WHITE, max(1, a.dp(1f)))
            b.setTextColor(0xff0b0f14.toInt())
            b.setTypeface(null, Typeface.BOLD)
        } else {
            TvSurface.applyRounded(
                b,
                if (isAction) 0x28ffffff else 0x16ffffff,
                a.dp(10f).toFloat(),
                if (isAction) 0x44ffffff else 0x22ffffff,
                max(1, a.dp(1f)),
            )
            b.setTextColor(if (isAction) 0xfff8fafc.toInt() else 0xffe2e8f0.toInt())
            b.setTypeface(null, Typeface.NORMAL)
        }
    }

    /**
     * Continuous D-Pad reorder mode: press OK to grab a site, press UP/DOWN to move it in place
     * without closing the dialog or jumping to index 0, then press OK to drop.
     */
    @JvmStatic
    fun showReorderModeDialog(a: MainActivity?, config: Cms.Config?, initialSiteKey: String?) {
        if (a == null || config == null || config.sites.isEmpty()) return
        if (config.sites.size < 2) {
            a.toast("当前仅 1 条线路，无需调序")
            return
        }
        val working = ArrayList<Cms.Site>(config.sites)
        var grabbed = -1
        var dirty = false
        var lastFocusedKey = initialSiteKey ?: ""

        val container = a.vertical()
        container.setPadding(a.dp(12f), a.dp(6f), a.dp(12f), a.dp(8f))

        val hint =
            a.text(
                "按「确认键」抓取线路，↑ / ↓ 连续移动，← 置顶 / → 置底，再按「确认键」放下。",
                12.5f,
                0xffcfcfd6.toInt(),
            )
        hint.setPadding(a.dp(6f), a.dp(2f), a.dp(6f), a.dp(10f))
        container.addView(hint, LinearLayout.LayoutParams(-1, -2))

        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = true }
        val listBox = a.vertical()
        scroll.addView(listBox, FrameLayout.LayoutParams(-1, -2))
        container.addView(scroll, LinearLayout.LayoutParams(-1, a.dp(360f)))

        val rows = ArrayList<Button>(working.size)
        val refreshRowTexts = {
            for (i in 0 until working.size) {
                val s = working[i]
                val isGrab = grabbed == i
                val prefix = if (isGrab) "⇅ 移动中 · " else "${i + 1}. "
                rows[i].text = "$prefix[${siteGroup(s)}] ${s.name}"
                styleManageRow(a, rows[i], rows[i].hasFocus(), false, isGrab)
            }
            if (grabbed in 0 until working.size) {
                hint.text = "正在移动「${working[grabbed].name}」：↑ / ↓ 移动 · ← 置顶 / → 置底 · 确认键放下"
            } else {
                hint.text = "按「确认键」抓取线路，↑ / ↓ 连续移动，← 置顶 / → 置底，再按「确认键」放下。"
            }
        }

        var initialIdx = 0
        for (i in 0 until working.size) {
            val idx = i
            val s = working[i]
            if (!initialSiteKey.isNullOrEmpty() &&
                (initialSiteKey == s.key || initialSiteKey == s.siteId())
            ) {
                initialIdx = i
            }
            val row =
                Button(a).apply {
                    isAllCaps = false
                    textSize = 14.5f
                    isSingleLine = true
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
                    setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
                    isFocusable = true
                    isFocusableInTouchMode = false
                }
            row.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus && idx < working.size) {
                    lastFocusedKey = working[idx].key
                }
                styleManageRow(a, row, hasFocus, false, grabbed == idx)
            }
            row.setOnClickListener {
                if (grabbed == idx) {
                    grabbed = -1
                    if (dirty) {
                        persistWorkingOrder(a, config, working)
                        dirty = false
                    }
                } else {
                    grabbed = idx
                }
                refreshRowTexts()
            }
            row.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if (grabbed != idx) return@setOnKeyListener false
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (idx > 0) {
                            Collections.swap(working, idx, idx - 1)
                            grabbed = idx - 1
                            dirty = true
                            refreshRowTexts()
                            rows[idx - 1].requestFocus()
                            val y = max(0, rows[idx - 1].top - a.dp(96f))
                            scroll.smoothScrollTo(0, y)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (idx < working.size - 1) {
                            Collections.swap(working, idx, idx + 1)
                            grabbed = idx + 1
                            dirty = true
                            refreshRowTexts()
                            rows[idx + 1].requestFocus()
                            val y = max(0, rows[idx + 1].top - a.dp(96f))
                            scroll.smoothScrollTo(0, y)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (idx > 0) {
                            val moved = working.removeAt(idx)
                            working.add(0, moved)
                            grabbed = 0
                            dirty = true
                            refreshRowTexts()
                            rows[0].requestFocus()
                            scroll.smoothScrollTo(0, 0)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        val last = working.size - 1
                        if (idx < last) {
                            val moved = working.removeAt(idx)
                            working.add(moved)
                            grabbed = last
                            dirty = true
                            refreshRowTexts()
                            rows[last].requestFocus()
                            val y = max(0, rows[last].top - a.dp(96f))
                            scroll.smoothScrollTo(0, y)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        grabbed = -1
                        if (dirty) {
                            persistWorkingOrder(a, config, working)
                            dirty = false
                        }
                        refreshRowTexts()
                        true
                    }
                    else -> false
                }
            }
            rows.add(row)
            val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(6f) }
            listBox.addView(row, lp)
        }
        refreshRowTexts()

        val focusStart = initialIdx
        AppDialog.Builder(a)
            .setTitle("连续调序模式")
            .setView(container)
            .setPositiveButton("完成并返回") { _, _ ->
                if (dirty) {
                    persistWorkingOrder(a, config, working)
                }
                manage(a, lastFocusedKey)
            }
            .setNegativeButton("取消") { _, _ -> manage(a, lastFocusedKey) }
            .setOnCancelListener {
                if (dirty) {
                    persistWorkingOrder(a, config, working)
                }
                manage(a, lastFocusedKey)
            }
            .show()

        scroll.post {
            try {
                val y = max(0, rows[focusStart].top - a.dp(96f))
                scroll.scrollTo(0, y)
                rows[focusStart].requestFocus()
            } catch (_: Throwable) {
            }
        }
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
        if (a == null || a.config == null || orderedKeys.isNullOrEmpty()) {
            return false
        }
        val reordered = reorderSiteList(a.config!!.sites, orderedKeys)
        if (reordered.isEmpty()) return false
        persistWorkingOrder(a, a.config!!, reordered)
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

    @JvmStatic
    fun showSiteActionMenu(
        a: MainActivity,
        config: Cms.Config,
        site: Cms.Site,
        returnGroup: String?,
    ) {
        if (a.config !== config) return
        val index = config.sites.indexOf(site)
        val avail = a.available(site)
        val isPref = avail && SourcePreferences.isPreferred(a, site)
        val overridden = hasSiteOverride(a, config, site)
        val items = ArrayList<String>()
        val codes = ArrayList<String>()
        items.add("修改分组（当前：${siteGroup(site)}）")
        codes.add("group")
        items.add("编辑线路信息")
        codes.add("edit")
        if (avail) {
            items.add(if (isPref) "取消默认偏好源" else "设为默认偏好源")
            codes.add("pref")
        }
        if (overridden) {
            items.add("恢复原始配置")
            codes.add("reset")
        }
        if (index >= 0) {
            items.add("连续调序（↑ / ↓ 实时移动）")
            codes.add("reorder")
            items.add("移到首位")
            codes.add("top")
            items.add("上移")
            codes.add("up")
            items.add("下移")
            codes.add("down")
        }
        items.add("删除这条线路")
        codes.add("delete")

        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle(SourceDisplayName.format(a, site.name))
            .setItems(items.toTypedArray()) { _, choice ->
                when (codes[choice]) {
                    "group" -> showGroupPickerDialog(a, config, listOf(site), returnGroup)
                    "edit" -> showEditSiteDialog(a, config, site, returnGroup)
                    "pref" -> {
                        a.prefs
                            .edit()
                            .putString(
                                Prefs.PREFERRED_SITE,
                                if (isPref) "" else SourcePreferences.identity(site),
                            )
                            .apply()
                        a.toast(if (isPref) "已取消默认偏好源" else "已设为默认偏好源")
                        if (returnGroup != null) show(a, returnGroup) else manage(a, site.key)
                    }
                    "reset" -> clearSiteOverride(a, config, site, returnGroup)
                    "reorder" -> showReorderModeDialog(a, config, site.key)
                    "top" -> edit(a, config, site, 0, returnGroup)
                    "up" -> edit(a, config, site, max(0, index - 1), returnGroup)
                    "down" -> edit(a, config, site, min(config.sites.size - 1, index + 1), returnGroup)
                    "delete" -> {
                        AppDialog.Builder(a)
                            .wrapChoices()
                            .setTitle("删除「${SourceDisplayName.format(a, site.name)}」？")
                            .setMessage("删除后该线路不会在刷新订阅时重现；可在「管理线路 → 恢复已删除的线路」中找回。")
                            .setNegativeButton("取消") { _, _ ->
                                if (returnGroup != null) {
                                    if (!refreshVisibleShellInPlace(a)) show(a, returnGroup)
                                } else {
                                    manage(a)
                                }
                            }
                            .setPositiveButton("删除") { _, _ ->
                                edit(a, config, site, -1, returnGroup)
                            }
                            .show()
                    }
                }
            }
            .setNegativeButton("返回") { _, _ ->
                if (returnGroup != null) {
                    if (!refreshVisibleShellInPlace(a)) show(a, returnGroup)
                } else {
                    manage(a, site.key)
                }
            }
            .show()
    }

    private fun showGroupPickerDialog(
        a: MainActivity,
        config: Cms.Config,
        targetSites: List<Cms.Site>?,
        returnGroup: String?,
    ) {
        if (targetSites.isNullOrEmpty()) return
        val groups = collectGroups(config, true)
        val labels = Array(groups.size + 1) { i ->
            if (i < groups.size) groups[i] else "+ 新建自定义分组…"
        }
        val title =
            if (targetSites.size == 1) {
                "修改分组 · ${targetSites[0].name}"
            } else {
                "批量移动 ${targetSites.size} 条线路到分组"
            }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle(title)
            .setItems(labels) { _, idx ->
                if (idx < groups.size) {
                    saveBatchGroupOverride(a, config, targetSites, groups[idx], returnGroup)
                } else {
                    showCustomGroupInputDialog(a, config, targetSites, returnGroup)
                }
            }
            .setNegativeButton("取消") { _, _ ->
                if (returnGroup != null) {
                    if (!refreshVisibleShellInPlace(a)) show(a, returnGroup)
                } else {
                    manage(a)
                }
            }
            .show()
    }

    private fun showCustomGroupInputDialog(
        a: MainActivity,
        config: Cms.Config,
        targetSites: List<Cms.Site>,
        returnGroup: String?,
    ) {
        val box = a.vertical()
        box.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(6f))
        val input =
            EditText(a).apply {
                isSingleLine = true
                hint = "输入新分组名称（如：主力秒播）"
                setTextColor(Color.WHITE)
                setHintTextColor(0xff8e8e93.toInt())
                background = a.bg(0x33ffffff, 10f)
                setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
            }
        box.addView(TvQrInputHelper.wrap(a, input, "新分组名称"), LinearLayout.LayoutParams(-1, -2))
        AppDialog.Builder(a)
            .setTitle("新建分组")
            .setView(box)
            .setNegativeButton("取消") { _, _ ->
                showGroupPickerDialog(a, config, targetSites, returnGroup)
            }
            .setPositiveButton("确定") { _, _ ->
                val g = input.text.toString().trim()
                if (g.isEmpty()) {
                    a.notice("分组名称不能为空")
                    return@setPositiveButton
                }
                saveBatchGroupOverride(a, config, targetSites, g, returnGroup)
            }
            .show()
    }

    private fun saveBatchGroupOverride(
        a: MainActivity,
        config: Cms.Config,
        targetSites: List<Cms.Site>,
        newGroup: String?,
        returnGroup: String?,
    ) {
        if (a.config !== config) return
        val clean = newGroup?.trim() ?: ""
        if (clean.isEmpty()) return
        try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val overrides = saved.optJSONObject("overrides") ?: JSONObject()
            for (s in targetSites) {
                val id = s.siteId()
                val ov = overrides.optJSONObject(id) ?: JSONObject()
                ov.put("group", clean)
                overrides.put(id, ov)
                s.group = clean
            }
            saved.put("overrides", overrides)
            a.prefs.edit().putString(key, saved.toString()).apply()
            a.toast("已移至分组：$clean")
            if (returnGroup != null) {
                if (!refreshVisibleShellInPlace(a)) show(a, clean)
            } else {
                manage(a)
            }
        } catch (_: JSONException) {
            a.notice("分组未能保存")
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
        val scroll: ScrollView = TvScrollView(a)
        val form = a.vertical()
        form.setPadding(a.dp(18f), a.dp(8f), a.dp(18f), a.dp(8f))
        scroll.addView(form)

        val nameInput = addLabeledInput(a, form, "线路名称", site.name, "输入线路显示名称")
        val groupInput = addLabeledInput(a, form, "所属分组", siteGroup(site), DEFAULT_GROUP)
        val grpScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val grpRow = a.row()
        grpScroll.addView(grpRow)
        for (g in collectGroups(config, true)) {
            val chip =
                a.button(g, null) {
                    groupInput.setText(g)
                    groupInput.setSelection(g.length)
                }
            chip.textSize = 11.5f
            chip.setPadding(a.dp(10f), a.dp(2f), a.dp(10f), a.dp(2f))
            chip.minHeight = a.dp(28f)
            chip.minimumHeight = a.dp(28f)
            val clp =
                LinearLayout.LayoutParams(-2, a.dp(28f)).apply {
                    setMargins(0, a.dp(4f), a.dp(6f), a.dp(4f))
                }
            grpRow.addView(chip, clp)
        }
        form.addView(grpScroll, LinearLayout.LayoutParams(-1, -2))

        val apiInput = addLabeledInput(a, form, "接口地址 / Spider API", site.api, "https://… 或 csp_…")
        val playUrlInput =
            addLabeledInput(
                a,
                form,
                "解析地址 PlayUrl（可选）",
                site.playUrl ?: "",
                "留空使用直连或全局解析",
            )
        val extInitial = site.ext?.toString() ?: ""
        val extInput =
            addLabeledInput(a, form, "扩展参数 Ext（可选）", extInitial, "自定义扩展参数或规则地址", true)

        val searchableCheck =
            CheckBox(a).apply {
                text = "允许参与全站聚合搜索"
                setTextColor(Color.WHITE)
                isChecked = site.searchable
            }
        val chkLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(8f) }
        form.addView(searchableCheck, chkLp)

        val builder =
            AppDialog.Builder(a)
                .setTitle("编辑线路 · ${SourceDisplayName.format(a, site.name)}")
                .setView(scroll)
                .setOnCancelListener {
                    if (returnGroup != null) show(a, returnGroup) else manage(a)
                }
                .setNegativeButton("取消") { _, _ ->
                    if (returnGroup != null) show(a, returnGroup) else manage(a)
                }
                .setPositiveButton("保存修改") { _, _ ->
                    val newName = nameInput.text.toString().trim()
                    var newGroup = groupInput.text.toString().trim()
                    if (newGroup.isEmpty()) newGroup = DEFAULT_GROUP
                    val newApi = apiInput.text.toString().trim()
                    val newPlayUrl = playUrlInput.text.toString().trim()
                    val newExt = extInput.text.toString()
                    val newSearchable = searchableCheck.isChecked
                    if (newName.isEmpty() || newApi.isEmpty()) {
                        a.notice("线路名称与接口地址不能为空")
                        return@setPositiveButton
                    }
                    try {
                        val key = activeProfileKey(a, config)
                        val saved = loadSavedProfile(a, config)
                        val overrides = saved.optJSONObject("overrides") ?: JSONObject()
                        val ov =
                            JSONObject().apply {
                                put("name", newName)
                                put("group", newGroup)
                                put("api", newApi)
                                put("playUrl", newPlayUrl)
                                put("ext", newExt)
                                put("searchable", newSearchable)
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
                        a.toast("已保存线路修改")
                        reloadAndReopen(a, config, returnGroup)
                        if (returnGroup == null) manage(a)
                    } catch (_: JSONException) {
                        a.notice("无法保存线路修改")
                    }
                }
        if (hasSiteOverride(a, config, site)) {
            builder.setNeutralButton("恢复原始") { _, _ ->
                clearSiteOverride(a, config, site, returnGroup)
            }
        }
        builder.show()
    }

    private fun addLabeledInput(
        a: MainActivity,
        parent: LinearLayout,
        label: String,
        value: String?,
        hint: String,
        multiline: Boolean = false,
    ): EditText {
        val tv: TextView = a.text(label, 12f, MainActivity.MUTED)
        tv.setPadding(0, a.dp(8f), 0, a.dp(4f))
        parent.addView(tv)
        val input =
            EditText(a).apply {
                if (multiline) {
                    isSingleLine = false
                    maxLines = 3
                } else {
                    isSingleLine = true
                }
                setText(value ?: "")
                this.hint = hint
                setTextColor(Color.WHITE)
                setHintTextColor(0xff8e8e93.toInt())
                textSize = 13.5f
                background = a.bg(0x2effffff, 10f)
                setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            }
        parent.addView(
            TvQrInputHelper.wrap(a, input, label, multiline, false, false, null),
            LinearLayout.LayoutParams(-1, -2),
        )
        return input
    }

    @JvmStatic
    fun buildMultiSelectListView(
        a: MainActivity,
        labels: Array<String>,
        checked: BooleanArray,
    ): View {
        val listBox = a.vertical()
        val rowButtons = arrayOfNulls<Button>(labels.size)
        val quickOps = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        val selectAll =
            a.button("全选", "batch-select-all") {
                for (i in checked.indices) {
                    checked[i] = true
                    rowButtons[i]?.text = "[✓]  ${labels[i]}"
                }
            }
        val clearAll =
            a.button("清空", "batch-clear-all") {
                for (i in checked.indices) {
                    checked[i] = false
                    rowButtons[i]?.text = "[ ]  ${labels[i]}"
                }
            }
        val qlp1 = LinearLayout.LayoutParams(0, a.dp(38f), 1f).apply { rightMargin = a.dp(8f) }
        quickOps.addView(selectAll, qlp1)
        quickOps.addView(clearAll, LinearLayout.LayoutParams(0, a.dp(38f), 1f))
        listBox.addView(quickOps, LinearLayout.LayoutParams(-1, -2))
        a.gap(listBox, 8)
        for (i in labels.indices) {
            val idx = i
            val itemBtn =
                a.button(
                    (if (checked[idx]) "[✓]  " else "[ ]  ") + labels[idx],
                    "batch-option:$idx",
                    null,
                )
            itemBtn.setOnClickListener {
                checked[idx] = !checked[idx]
                itemBtn.text = (if (checked[idx]) "[✓]  " else "[ ]  ") + labels[idx]
            }
            itemBtn.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            itemBtn.setPadding(a.dp(14f), a.dp(8f), a.dp(14f), a.dp(8f))
            itemBtn.textSize = 14f
            val lp = LinearLayout.LayoutParams(-1, a.dp(44f)).apply { bottomMargin = a.dp(6f) }
            rowButtons[idx] = itemBtn
            listBox.addView(itemBtn, lp)
        }
        return listBox
    }

    @JvmStatic
    @JvmOverloads
    fun showBatchGroupDialog(
        a: MainActivity,
        config: Cms.Config,
        returnGroup: String? = null,
    ) {
        if (config.sites.isEmpty()) return
        val labels = Array(config.sites.size) { i ->
            val s = config.sites[i]
            "[${siteGroup(s)}] ${s.name}"
        }
        val checked = BooleanArray(config.sites.size)
        AppDialog.Builder(a)
            .setTitle("勾选要分组的线路")
            .setView(buildMultiSelectListView(a, labels, checked))
            .setNegativeButton("取消") { _, _ ->
                if (returnGroup != null) {
                    if (!refreshVisibleShellInPlace(a)) show(a, returnGroup)
                } else {
                    manage(a)
                }
            }
            .setPositiveButton("选择分组") { _, _ ->
                val chosen = ArrayList<Cms.Site>()
                for (i in checked.indices) {
                    if (checked[i]) chosen.add(config.sites[i])
                }
                if (chosen.isEmpty()) {
                    a.notice("请至少勾选一条线路")
                    return@setPositiveButton
                }
                showGroupPickerDialog(a, config, chosen, returnGroup)
            }
            .show()
    }

    private fun showBatchDeleteDialog(a: MainActivity, config: Cms.Config) {
        if (config.sites.isEmpty()) return
        val labels = Array(config.sites.size) { i ->
            val s = config.sites[i]
            "[${siteGroup(s)}] ${s.name}"
        }
        val checked = BooleanArray(config.sites.size)
        AppDialog.Builder(a)
            .setTitle("勾选要删除的线路")
            .setView(buildMultiSelectListView(a, labels, checked))
            .setNegativeButton("取消") { _, _ -> manage(a) }
            .setPositiveButton("删除所选") { _, _ ->
                val chosen = ArrayList<Cms.Site>()
                for (i in checked.indices) {
                    if (checked[i]) chosen.add(config.sites[i])
                }
                if (chosen.isEmpty()) {
                    a.notice("请至少勾选一条线路")
                    return@setPositiveButton
                }
                removeSitesBatch(a, config, chosen)
            }
            .show()
    }

    private fun removeSitesBatch(
        a: MainActivity,
        config: Cms.Config,
        toRemove: List<Cms.Site>,
    ) {
        if (a.config !== config || toRemove.isEmpty()) return
        try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val hidden = saved.optJSONArray("removed") ?: JSONArray()
            val hiddenSet = LinkedHashSet<String>()
            for (i in 0 until hidden.length()) hiddenSet.add(hidden.optString(i))
            GlobalSearchScreen.invalidateContext(a)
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
            ensureValidSelectedSite(a, config!!)
            a.back.clear()
            a.open(MainActivity.Screen { a.home() }, false)
            if (config.sites.isEmpty()) {
                a.toast("已删除全部线路，可在「恢复已删」找回或导入新源")
            } else {
                a.toast("已删除 ${toRemove.size} 条线路")
            }
            manage(a)
        } catch (_: JSONException) {
            a.notice("无法保存删除操作")
        }
    }

    @JvmStatic
    fun showRestoreRemovedDialog(a: MainActivity, config: Cms.Config) {
        val removedMap = mergedRemovedMap(a, config)
        if (removedMap.isEmpty()) {
            a.notice("没有已删除的线路")
            return
        }
        val ids = ArrayList<String>(removedMap.keys)
        val labels = Array(ids.size + 1) { i ->
            if (i == 0) {
                "↺ 全部恢复（共 ${ids.size} 条）"
            } else {
                val id = ids[i - 1]
                val title = removedMap[id]
                "恢复 · " + if (!title.isNullOrEmpty()) title else id
            }
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("恢复已删除的线路")
            .setItems(labels) { _, idx ->
                clearRemovedSite(a, config, if (idx == 0) null else ids[idx - 1])
                a.toast("已恢复线路")
                reloadAndReopen(a, config, "全部")
            }
            .setNegativeButton("返回") { _, _ -> manage(a) }
            .show()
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
            if (reopenGroup != null) show(a, reopenGroup) else manage(a, if (target >= 0) site.key else null)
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
        if (a.current != null && a.current!!.home && a.current!!.retainedHome != null) {
            val sy = a.scroll?.scrollY ?: 0
            a.current!!.retainedHome!!.switchSiteInPlace(site, 0, sy)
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
        if (a == null || a.config == null || a.prefs == null) return false
        val config = a.config
        val site = findSiteByKeyOrId(config, siteKey) ?: return false
        val index = config!!.sites.indexOf(site)
        if (index < 0) return false
        val target =
            when (direction) {
                "top" -> 0
                "up" -> max(0, index - 1)
                "down" -> min(config!!.sites.size - 1, index + 1)
                else -> index
            }
        if (target == index) return true
        return try {
            val key = activeProfileKey(a, config)
            val saved = loadSavedProfile(a, config)
            val sites = ArrayList<Cms.Site>(config!!.sites)
            sites.remove(site)
            sites.add(target, site)
            val order = JSONArray()
            for (s in sites) order.put(s.siteId())
            saved.put("order", order)
            a.prefs.edit().putString(key, saved.toString()).apply()
            config!!.sites.clear()
            config!!.sites.addAll(sites)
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
        if (a == null || a.config == null || a.prefs == null || siteKeys.isNullOrEmpty()) {
            return 0
        }
        val config = a.config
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
                config!!.sites.remove(s)
            }
            val nextHidden = JSONArray()
            for (id in hiddenSet) nextHidden.put(id)
            saved.put("removed", nextHidden)
            val order = JSONArray()
            for (s in config!!.sites) order.put(s.siteId())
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
        if (a == null || a.config == null || a.prefs == null) return 0
        val config = a.config
        val restoredCount = clearRemovedSite(a, config, siteIdOrNullForAll)
        if (restoredCount <= 0) return 0
        val origin = if (config!!.origin.isNotEmpty()) config!!.origin else a.configOrigin
        if (!config!!.raw.isNullOrEmpty()) {
            try {
                val fresh = Cms.parseConfig(config!!.raw, origin)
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
