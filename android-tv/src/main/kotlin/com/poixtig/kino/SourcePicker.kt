// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceKeyCodec

import android.app.Dialog

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.LinkedHashMap
import com.poixtig.kino.core.KinoAppHost

/** The source chooser stays above the current screen and never creates a second navigation page. */
object SourcePicker {
    const val DEFAULT_GROUP: String = "默认分组"
    const val TAB_LINES: Int = 0
    const val TAB_SUBSCRIPTIONS: Int = 1

    @JvmField @Volatile var lastOpenProfile: OpenProfile = OpenProfile()

    // --- Site override, management & programmatic CRUD delegates (SourceSiteManager) ---

    @JvmStatic
    fun siteGroup(site: Cms.Site?): String = SourceSiteManager.siteGroup(site)

    @JvmStatic
    fun applySiteOverride(site: Cms.Site?, ov: JSONObject?) {
        SourceSiteManager.applySiteOverride(site, ov)
    }

    @JvmStatic
    fun applyEditsToConfig(config: Cms.Config?, saved: JSONObject?) {
        SourceSiteManager.applyEditsToConfig(config, saved)
    }

    @JvmStatic
    fun applyEdits(a: MainActivity, config: Cms.Config?, origin: String?) {
        if (config == null) return
        SourceSiteManager.applyEdits(a, config, origin)
    }

    @JvmStatic
    fun manage(a: MainActivity) {
        if (a.isTvDevice()) {
            show(a)
            return
        }
        SourceSiteManager.manage(a)
    }

    @JvmStatic
    fun isSiteOverridden(a: MainActivity, config: Cms.Config?, site: Cms.Site?): Boolean =
        SourceSiteManager.isSiteOverridden(a, config, site)

    @JvmStatic
    fun overriddenSiteIds(a: MainActivity, config: Cms.Config?): Set<String> =
        SourceSiteManager.overriddenSiteIds(a, config)

    @JvmStatic
    fun collectGroupsForAdmin(config: Cms.Config?): List<String> =
        SourceSiteManager.collectGroupsForAdmin(config)

    @JvmStatic
    fun selectSiteProgrammatic(a: MainActivity, siteKey: String?): Boolean =
        SourceSiteManager.selectSiteProgrammatic(a, siteKey)

    @JvmStatic
    fun togglePreferredSiteProgrammatic(a: MainActivity, siteKey: String?): Boolean =
        SourceSiteManager.togglePreferredSiteProgrammatic(a, siteKey)

    @JvmStatic
    fun moveSiteProgrammatic(a: MainActivity, siteKey: String?, direction: String?): Boolean =
        SourceSiteManager.moveSiteProgrammatic(a, siteKey, direction)

    @JvmStatic
    fun setSiteGroupProgrammatic(
        a: MainActivity,
        siteKeys: List<String>?,
        newGroup: String?
    ): Int = SourceSiteManager.setSiteGroupProgrammatic(a, siteKeys, newGroup)

    @JvmStatic
    fun editSiteProgrammatic(
        a: MainActivity,
        siteKey: String?,
        newName: String?,
        newGroup: String?,
        newApi: String?,
        newPlayUrl: String?,
        newExt: String?,
        searchable: Boolean
    ): Boolean = SourceSiteManager.editSiteProgrammatic(
        a, siteKey, newName, newGroup, newApi, newPlayUrl, newExt, searchable
    )

    @JvmStatic
    fun removeSitesProgrammatic(a: MainActivity, siteKeys: List<String>?): Int =
        SourceSiteManager.removeSitesProgrammatic(a, siteKeys)

    @JvmStatic
    fun listRemovedSitesProgrammatic(a: MainActivity): List<Array<String>> =
        SourceSiteManager.listRemovedSitesProgrammatic(a)

    @JvmStatic
    fun restoreSitesProgrammatic(a: MainActivity, siteIdOrNullForAll: String?): Int =
        SourceSiteManager.restoreSitesProgrammatic(a, siteIdOrNullForAll)

    @JvmStatic
    fun show(a: MainActivity) {
        show(a, "全部")
    }

    @JvmStatic
    fun show(a: MainActivity, requestedGroup: String?) {
        a.markUserInteraction()
        if (a.hasZeroEnabledSubscriptions()) {
            showUnified(a, requestedGroup, TAB_SUBSCRIPTIONS, captureFreshOrigin(a))
            return
        }
        if (a.config == null) {
            if (a.isTvDevice() && a.configStore != null && !a.privateMode) {
                showWelcomeOnboarding(a)
                return
            }
            a.importDialog()
            return
        }
        showUnified(a, requestedGroup, TAB_LINES, captureFreshOrigin(a))
    }

    @JvmStatic
    fun showManageSubscriptions(a: MainActivity?) {
        if (a == null) return
        showUnified(a, "全部", TAB_SUBSCRIPTIONS, captureFreshOrigin(a))
    }

    /**
     * First-launch / empty-source guided onboarding dialog.
     * Gives new users a clear, spacious dark frosted-glass welcome with direct CTAs instead of
     * dropping straight into the dense subscription management list.
     */
    @JvmStatic
    fun showWelcomeOnboarding(a: MainActivity) {
        KinoSourcePickerOnboarding.showWelcomeOnboarding(a)
    }

    /** Pure-code monochrome shield-check vector icon for 一键核验 (zero emoji). */
    @JvmStatic
    fun createVerifyVectorIcon(ctx: Context, color: Int): Drawable =
        KinoSourcePickerOnboarding.createVerifyVectorIcon(ctx, color)

    /** Pure-code monochrome broom/sweep vector icon for 一键清理 (zero emoji). */
    @JvmStatic
    fun createCleanupVectorIcon(ctx: Context, color: Int): Drawable =
        KinoSourcePickerOnboarding.createCleanupVectorIcon(ctx, color)

    @JvmStatic
    fun attachTopToolVectorIcon(
        a: MainActivity,
        button: Button,
        isVerify: Boolean,
        focused: Boolean
    ) {
        KinoSourcePickerOnboarding.attachTopToolVectorIcon(a, button, isVerify, focused)
    }

    @JvmStatic
    fun showSavedConfigs(a: MainActivity?) {
        if (a == null) return
        if (a.isTvDevice() && a.configStore != null && !a.privateMode) {
            showUnified(a, "全部", TAB_SUBSCRIPTIONS, captureFreshOrigin(a))
            return
        }
        showLegacySavedConfigs(a)
    }

    class Origin(
        @JvmField val screen: MainActivity.Screen?,
        @JvmField val homeGeneration: Int,
        @JvmField val fromRetainedHome: Boolean,
        @JvmField val returnFocusTag: String?,
        triggerView: View?,
        @JvmField val sourceRelTopPx: Int,
        scrollY: Int
    ) {
        @JvmField val triggerViewRef: WeakReference<View>? =
            if (triggerView == null) null else WeakReference(triggerView)
        @JvmField val scrollY: Int = maxOf(0, scrollY)

        fun matches(a: MainActivity?): Boolean =
            a != null && a.current == screen && a.generation == homeGeneration

        fun restoreFocus(a: MainActivity?) {
            if (a == null || a.isFinishing) return
            val target = triggerViewRef?.get()
            if (target != null && target.isAttachedToWindow && target.isShown && target.isFocusable) {
                target.requestFocus()
                return
            }
            if (returnFocusTag != null && a.root != null) {
                val byTag = MainActivity.findVisibleFocusableByTag(a.root, returnFocusTag)
                if (byTag != null) {
                    byTag.requestFocus()
                    return
                }
            }
            if (fromRetainedHome && a.root != null) {
                val sw = MainActivity.findVisibleFocusableByTag(a.root, "source-switcher")
                sw?.requestFocus()
            }
        }
    }

    /** Always captures a fresh top-level entry origin so later opens never reuse stale scroll Y. */
    @JvmStatic
    fun captureFreshOrigin(a: MainActivity): Origin =
        KinoSourcePickerOriginAndCardSupport.captureFreshOrigin(a)

    @JvmStatic
    fun computePickerColumns(
        innerWidthPx: Int,
        density: Float,
        fontScale: Float,
        tv: Boolean
    ): Int = KinoSourceKeyCodec.computePickerColumns(innerWidthPx, density, fontScale, tv)

    @JvmStatic
    fun tvSiteColumns(
        width: Int,
        gap: Int,
        horizontalPadding: Int,
        minimumCardWidth: Int,
        paint: TextPaint?,
        rows: List<SiteRow>?
    ): Int = KinoSourcePickerOriginAndCardSupport.tvSiteColumns(
        width, gap, horizontalPadding, minimumCardWidth, paint ?: TextPaint(), rows ?: emptyList()
    )

    @JvmStatic
    fun adaptiveTvSiteColumns(
        width: Int,
        gap: Int,
        minimumCardWidth: Int,
        needed: Float,
        count: Int
    ): Int = KinoSourceKeyCodec.adaptiveTvSiteColumns(width, gap, minimumCardWidth, needed, count)

    @JvmStatic
    fun computeFooterColumns(
        innerWidthPx: Int,
        maxButtonNeededPx: Int,
        gapPx: Int,
        buttonCount: Int
    ): Int = KinoSourceKeyCodec.computeFooterColumns(
        innerWidthPx, maxButtonNeededPx, gapPx, buttonCount
    )

    @JvmStatic
    fun formatSiteSubtitle(
        group: String?,
        multiGroupAllView: Boolean,
        current: Boolean,
        preferred: Boolean,
        available: Boolean
    ): String = KinoSourceKeyCodec.formatSiteSubtitle(
        group, DEFAULT_GROUP, multiGroupAllView, current, preferred, available
    )

    /** Immutable precomputed snapshot of sites, groups, availability, and preferences. */
    class SiteRow(
        @JvmField val site: Cms.Site,
        displayName: String?,
        @JvmField val group: String,
        @JvmField val available: Boolean,
        @JvmField val current: Boolean,
        @JvmField val preferred: Boolean,
        showGroupSuffix: Boolean
    ) {
        @JvmField val key: String = site.key ?: ""
        @JvmField val name: String = displayName ?: ""
        @JvmField val subtitleMultiGroup: String
        @JvmField val subtitleSingleGroup: String
        @JvmField val previewLine: String
        @JvmField val stableId: Long

        init {
            val displayGroup = SourceDisplayName.format(group)
            subtitleMultiGroup =
                formatSiteSubtitle(displayGroup, showGroupSuffix, current, preferred, available)
            subtitleSingleGroup =
                formatSiteSubtitle(displayGroup, false, current, preferred, available)
            val prev = StringBuilder(name)
            if (displayGroup.isNotEmpty() && DEFAULT_GROUP != displayGroup) {
                prev.append("  ·  ").append(displayGroup)
            }
            if (current) prev.append("  ·  当前")
            if (preferred) prev.append("  ·  常用")
            if (!available) prev.append("  ·  不可用")
            previewLine = prev.toString()
            var h = 1125899906842597L
            for (i in 0 until key.length) {
                h = 31L * h + key[i].code
            }
            stableId = h
        }
    }

    class PickerSnapshot(
        a: MainActivity,
        cfg: Cms.Config?,
        rev: Long,
        selectedKey: String?,
        preferredRaw: String?,
        @JvmField val cleanNames: Boolean
    ) {
        @JvmField val configHash: Int = System.identityHashCode(cfg)
        @JvmField val siteCount: Int = cfg?.sites?.size ?: 0
        @JvmField val multiSourceRev: Long = rev
        @JvmField val selectedKey: String = selectedKey ?: ""
        @JvmField val preferredRaw: String = preferredRaw ?: ""
        @JvmField val supportedCount: Int
        @JvmField val multiGroupAllView: Boolean
        @JvmField val anyLongSiteName: Boolean
        @JvmField val filterGroups: List<String>
        @JvmField val groupCounts: Map<String, Int>
        @JvmField val allRows: List<SiteRow>
        @JvmField val rowsByGroup: Map<String, List<SiteRow>>

        init {
            val groups = ArrayList<String>()
            val counts = LinkedHashMap<String, Int>()
            val byGrp = LinkedHashMap<String, MutableList<SiteRow>>()
            groups.add("全部")
            counts["全部"] = siteCount
            if (cfg?.sites != null) {
                for (s in cfg.sites) {
                    if (s == null) continue
                    val g = siteGroup(s)
                    val prev = counts[g]
                    if (prev == null) {
                        groups.add(g)
                        counts[g] = 1
                    } else {
                        counts[g] = prev + 1
                    }
                }
            }
            val showGroupSuffix = groups.size > 2
            multiGroupAllView = showGroupSuffix
            val all = ArrayList<SiteRow>(siteCount)
            var sup = 0
            var hasLong = false
            val preferredSet = KinoSourcePickerSnapshotCache.parsePreferredSet(this.preferredRaw)
            if (cfg?.sites != null) {
                for (s in cfg.sites) {
                    if (s == null) continue
                    val g = siteGroup(s)
                    val avail = a.available(s)
                    if (avail) sup++
                    val cur = this.selectedKey == s.key
                    val pref = preferredSet.contains(s.key)
                    val displayName =
                        if (cleanNames) SourceDisplayName.clean(s.name)
                        else s.name?.trim() ?: ""
                    if (displayName.length > 16) hasLong = true
                    val row = SiteRow(s, displayName, g, avail, cur, pref, showGroupSuffix)
                    all.add(row)
                    var list = byGrp[g]
                    if (list == null) {
                        list = ArrayList()
                        byGrp[g] = list
                    }
                    list.add(row)
                }
            }
            byGrp["全部"] = all
            supportedCount = sup
            anyLongSiteName = hasLong
            filterGroups = Collections.unmodifiableList(groups)
            groupCounts = Collections.unmodifiableMap(counts)
            allRows = Collections.unmodifiableList(all)
            rowsByGroup = Collections.unmodifiableMap(byGrp)
        }

        fun matches(
            cfg: Cms.Config?,
            rev: Long,
            sel: String?,
            pref: String?,
            clean: Boolean
        ): Boolean =
            System.identityHashCode(cfg) == configHash &&
                (cfg?.sites?.size ?: 0) == siteCount &&
                rev == multiSourceRev &&
                clean == cleanNames &&
                (sel ?: "") == selectedKey &&
                (pref ?: "") == preferredRaw

        fun rowsForGroup(group: String?): List<SiteRow> = rowsByGroup[group] ?: allRows
    }

    @JvmStatic
    fun invalidatePickerCache() {
        KinoSourcePickerSnapshotCache.invalidatePickerCache()
    }

    @JvmStatic
    fun warmSnapshotAsync(a: MainActivity) {
        KinoSourcePickerSnapshotCache.warmSnapshotAsync(a)
    }

    @JvmStatic
    fun prewarmForHomeIdle(a: MainActivity) {
        KinoSourcePickerSnapshotCache.prewarmForHomeIdle(a)
    }

    @JvmStatic
    fun applyFastTextProps(tv: TextView?) {
        if (tv == null) return
        if (Build.VERSION.SDK_INT >= 23) {
            tv.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            tv.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
    }

    private fun obtainSnapshot(a: MainActivity): PickerSnapshot =
        KinoSourcePickerSnapshotCache.obtainSnapshot(a)

    @JvmStatic
    fun makeCardDrawable(
        a: KinoAppHost,
        fill: Int,
        stroke: Int,
        strokeDp: Int,
        radiusDp: Int
    ): GradientDrawable =
        KinoSourcePickerOriginAndCardSupport.makeCardDrawable(a, fill, stroke, strokeDp, radiusDp)

    /** Lightweight 4-phase timing snapshot for the most recent SourcePicker open. */
    class OpenProfile {
        @JvmField @Volatile var shellReused: Boolean = false
        @JvmField @Volatile var enterNs: Long = 0L
        @JvmField @Volatile var dialogAndViewsMs: Double = 0.0
        @JvmField @Volatile var snapshotMs: Double = 0.0
        @JvmField @Volatile var groupPillsMs: Double = 0.0
        @JvmField @Volatile var bindLinesMs: Double = 0.0
        @JvmField @Volatile var preScrollMs: Double = 0.0
        @JvmField @Volatile var dialogShowMs: Double = 0.0
        @JvmField @Volatile var firstDrawMs: Double = -1.0
        @JvmField @Volatile var selectedFocusedMs: Double = -1.0
        @JvmField @Volatile var targetPos: Int = -1
        @JvmField @Volatile var focusedTag: String = ""
    }

    @JvmStatic
    fun shouldDefaultFocusQrConsole(tv: Boolean): Boolean = tv

    @JvmStatic
    fun refreshVisibleShellInPlace(a: MainActivity): Boolean = false

    @JvmStatic
    fun clearCachedShell(a: MainActivity?) {
        // No-op: SourcePicker is single-track Jetpack Compose.
    }

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    @JvmStatic
    fun createLightweightPillButton(
        a: MainActivity,
        label: String,
        tag: String,
        textSp: Float,
        bold: Boolean,
        padHDp: Int,
        padVDp: Int,
        minHeightDp: Int
    ): Button = KinoSourcePickerShellController.createLightweightPillButton(
        a, label, tag, textSp, bold, padHDp, padVDp, minHeightDp
    )

    private fun showUnified(
        a: MainActivity,
        requestedGroup: String?,
        initialTab: Int,
        origin: Origin
    ) {
        KinoSourcePickerShellController.showUnified(a, requestedGroup, initialTab, origin)
    }

    private fun handleSiteCardSelected(
        a: MainActivity,
        dialog: Dialog,
        origin: Origin?,
        markHandingOff: Runnable,
        row: SiteRow,
        activeGroup: String
    ) {
        KinoSourcePickerSubscriptionActions.handleSiteCardSelected(
            a, dialog, origin, markHandingOff, row, activeGroup
        )
    }

    private fun showSubscriptionActionPanel(
        a: MainActivity,
        parentDialog: Dialog,
        origin: Origin?,
        rec: TvMultiSourceStore.SubscriptionRecord,
        onStateChanged: Runnable
    ) {
        KinoSourcePickerSubscriptionActions.showSubscriptionActionPanel(
            a, parentDialog, origin, rec, onStateChanged
        )
    }

    private fun applySubscriptionMutationAsync(
        a: MainActivity,
        store: TvMultiSourceStore,
        lib: ConfigLibrary,
        origin: Origin?,
        mutation: KinoSourcePickerSubscriptionActions.ThrowingTask,
        baseToast: String,
        onStateChanged: Runnable
    ) {
        KinoSourcePickerSubscriptionActions.applySubscriptionMutationAsync(
            a, store, lib, origin, mutation, baseToast, onStateChanged
        )
    }

    @JvmStatic
    fun dismissActivePickerForHandoff(a: MainActivity?) {
        if (a?.sourceDialog != null && a.sourceDialog!!.isShowing) {
            try {
                a.sourceDialog!!.dismiss()
            } catch (_: Throwable) {
            }
        }
    }

    private fun showLegacySavedConfigs(a: MainActivity) {
        KinoSourcePickerDepotDialogs.showLegacySavedConfigs(a)
    }

    @JvmStatic
    fun showWarehouses(a: MainActivity) {
        KinoSourcePickerDepotDialogs.showWarehouses(a)
    }
}
