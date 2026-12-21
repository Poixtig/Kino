// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View
import com.poixtig.kino.ui.KinoColorProvider
import com.poixtig.kino.ui.KinoTvQrGlyphView
import java.util.Collections
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray

/**
 * Search-group scope filtering, search history persistence, and TV QR input button wiring
 * extracted from [GlobalSearchScreen].
 */
internal object KinoSearchGroupAndHistory {

    @JvmStatic
    fun collectAvailableSearchSites(a: MainActivity?): MutableList<Cms.Site> {
        val sources = ArrayList<Cms.Site>()
        if (a == null) return sources
        val config = a.config
        if (config != null) {
            for (site in SourcePreferences.prioritized(a, config.sites)) {
                if (TvSourceCheck.eligible(a, site)) {
                    sources.add(site)
                }
            }
        }
        val selected = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        Collections.sort(sources) { x, y ->
            java.lang.Boolean.compare(
                !(SourcePreferences.isPreferred(a, x) || x.key == selected),
                !(SourcePreferences.isPreferred(a, y) || y.key == selected),
            )
        }
        return sources
    }

    @JvmStatic
    fun refreshGroupScopeButton(screen: GlobalSearchScreen, allAvailable: List<Cms.Site>) {
        val btn = screen.groupScopeBtn ?: return
        val groups = GlobalSearchScreen.collectSearchableGroups(allAvailable)
        if (screen.activeSearchGroup.isNotEmpty() && !groups.contains(screen.activeSearchGroup)) {
            screen.activeSearchGroup = ""
        }
        if (groups.size < 2) {
            screen.activeSearchGroup = ""
            btn.visibility = View.GONE
            return
        }
        btn.visibility = View.VISIBLE
        btn.text =
            if (screen.activeSearchGroup.isEmpty()) "全部分组 ▾"
            else "分组：${screen.activeSearchGroup} ▾"
        val spring = screen.groupScopeSpring
        if (spring != null) {
            spring.refresh()
        } else if (!btn.hasFocus() && btn.background is GradientDrawable) {
            val gbg = btn.background as GradientDrawable
            val filteredGroup = screen.activeSearchGroup.isNotEmpty()
            gbg.setColor(
                if (filteredGroup) GlobalSearchScreen.BG_FILTER_SELECTED
                else GlobalSearchScreen.BG_FILTER
            )
            gbg.setStroke(
                if (filteredGroup) max(1, screen.a.dp(1f)) else 0,
                if (filteredGroup) GlobalSearchScreen.BORDER_FILTER_SELECTED
                else Color.TRANSPARENT,
            )
        }
    }

    @JvmStatic
    fun chooseSearchGroup(screen: GlobalSearchScreen) {
        if (!screen.current()) return
        val a = screen.a ?: return
        val allAvailable = collectAvailableSearchSites(a)
        val groups = GlobalSearchScreen.collectSearchableGroups(allAvailable)
        if (groups.size < 2) {
            a.toast("当前只有一个片源分组")
            return
        }
        val labels = arrayOfNulls<String>(groups.size + 1)
        val included =
            if (a.tvSourceCheck != null && a.prefs != null) {
                a.tvSourceCheck.included(a.config!!, allAvailable, TvSourceCheck.skipped(a.prefs))
            } else {
                allAvailable
            }
        val counts = LinkedHashMap<String, Int>()
        for (site in included) {
            val group = SourcePicker.siteGroup(site)
            val n = counts[group]
            counts[group] = if (n == null) 1 else n + 1
        }
        labels[0] =
            (if (screen.activeSearchGroup.isEmpty()) "● " else "") +
                "全部分组（${included.size} 个参与搜索）"
        for (i in groups.indices) {
            val g = groups[i]
            val count = counts[g] ?: 0
            labels[i + 1] =
                (if (g == screen.activeSearchGroup) "● " else "") + "$g（$count）"
        }
        AppDialog.Builder(a)
            .setTitle("选择搜索分组")
            .setItems(labels) { _, which ->
                val nextGroup = if (which <= 0) "" else groups[which - 1]
                if (nextGroup == screen.activeSearchGroup) return@setItems
                screen.activeSearchGroup = nextGroup
                refreshGroupScopeButton(screen, allAvailable)
                if (screen.submitted.isNotEmpty()) {
                    screen.submitInternal(false, "", false)
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun loadHistory(a: MainActivity?, isCurrent: Boolean): MutableList<String> {
        val out = ArrayList<String>()
        if (a == null || !isCurrent || a.privateMode || a.prefs == null) return out
        try {
            val list = JSONArray(a.prefs.getString(Prefs.GLOBAL_SEARCH_HISTORY, "[]"))
            val limit = min(8, list.length())
            for (i in 0 until limit) {
                val text = list.optString(i)
                if (text.isNotEmpty()) out.add(text)
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun saveHistory(a: MainActivity?, isCurrent: Boolean, rawQuery: String?) {
        if (a == null || !isCurrent || a.privateMode || a.prefs == null) return
        if (TvSearchMatcher.isBlankQuery(rawQuery)) return
        val query = rawQuery!!.trim()
        val previous = loadHistory(a, true)
        previous.remove(query)
        previous.add(0, query)
        val list = JSONArray()
        val limit = min(8, previous.size)
        for (i in 0 until limit) list.put(previous[i])
        a.prefs.edit().putString(Prefs.GLOBAL_SEARCH_HISTORY, list.toString()).apply()
    }

    @JvmStatic
    fun buildTvQrIconButton(screen: GlobalSearchScreen): View {
        val a = screen.a
        val qrFocusProgress = floatArrayOf(0f)
        val iconBtn: View =
            KinoTvQrGlyphView(
                a,
                KinoColorProvider {
                    FocusMotion.lerpColor(
                        0xffe6edf7.toInt(),
                        GlobalSearchScreen.TEXT_ON_LIGHT,
                        qrFocusProgress[0],
                    )
                },
            )
        iconBtn.tag = "search-qr-button"
        iconBtn.contentDescription = "手机扫码输入"
        iconBtn.isFocusable = true
        iconBtn.isFocusableInTouchMode = true
        iconBtn.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(iconBtn, false)
        val qrBg = GradientDrawable()
        qrBg.setColor(GlobalSearchScreen.BG_KEY)
        qrBg.cornerRadius = a.dp(8f).toFloat()
        iconBtn.background = qrBg
        iconBtn.setOnClickListener { v ->
            try {
                val address = screen.ensureQrServer(false)
                TvQrInputHelper.showSearchBubble(a, v, address)
            } catch (_: Exception) {
                a.toast("未检测到局域网连接，请确认电视已连接 Wi-Fi 或有线网络")
            }
        }
        val qrSpring =
            FocusMotion.bindCustomSpring(
                a,
                iconBtn,
                1.05f,
                FocusMotion.ProgressCallback { p ->
                    qrFocusProgress[0] = p
                    qrBg.setColor(
                        FocusMotion.lerpColor(GlobalSearchScreen.BG_KEY, TvV17Theme.FOCUS, p)
                    )
                    iconBtn.invalidate()
                },
            )
        iconBtn.setOnFocusChangeListener { _, focused ->
            if (focused) screen.lastLeftFocusTag = "search-qr-button"
            qrSpring.setFocused(focused)
        }
        iconBtn.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
                screen.focusRightFromLeft()
            } else {
                false
            }
        }
        return iconBtn
    }
}
