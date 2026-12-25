// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
    @JvmField internal var cachedPickerShell: PickerShell? = null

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

    internal class PickerShell(
        a: MainActivity,
        @JvmField val panelWidth: Int,
        @JvmField val maxDialogH: Int,
        @JvmField val columns: Int,
        @JvmField val fontScale: Float,
        @JvmField val tv: Boolean,
        padH: Int,
        padTop: Int,
        padBottom: Int,
        innerWidth: Int,
        @JvmField val cardGap: Int
    ) {
        @JvmField val activity: MainActivity = a
        @JvmField val dialog: Dialog
        @JvmField val panel: LinearLayout
        @JvmField val tabLines: Button
        @JvmField val tabSubs: Button
        @JvmField val headerSummary: TextView
        @JvmField val focusPreview: TextView
        @JvmField val linesPane: LinearLayout
        @JvmField val grpScroll: HorizontalScrollView
        @JvmField val grpRow: LinearLayout
        @JvmField val linesEmptyView: TextView
        @JvmField val sitesRv: RecyclerView
        @JvmField val sitesLm: GridLayoutManager
        @JvmField val siteAdapter: SourcePickerAdapters.SiteGridAdapter
        @JvmField val subsPane: LinearLayout
        @JvmField var subsZeroBanner: TextView? = null
        @JvmField var btnEnableAllSubs: Button? = null
        @JvmField var subsRv: RecyclerView? = null
        @JvmField var subsLm: GridLayoutManager? = null
        @JvmField var subsAdapter: SourcePickerAdapters.SubscriptionGridAdapter? = null
        @JvmField var subsPaneInitialized: Boolean = false
        @JvmField val dialogHeightPx: Int
        @JvmField var prewarmedHolders: Int = 0
        @JvmField val topQrBtn: Button
        @JvmField val btnManageSubs: Button
        @JvmField val groupPillButtons: MutableList<Button> = ArrayList()
        @JvmField val groupPillSprings: MutableMap<Button, FocusMotion.SpringHandle> = HashMap()
        @JvmField val tabLinesSpring: FocusMotion.SpringHandle
        @JvmField val tabSubsSpring: FocusMotion.SpringHandle
        @JvmField val refreshTabStyles: Runnable
        @JvmField val updateGroupPills: Runnable
        @JvmField val bindLinesTab: Runnable
        lateinit var reloadSubsTab: Runnable
        @JvmField val switchTab: Runnable
        @JvmField var currentTab: Int = TAB_LINES
        @JvmField var activeGroup: String = "全部"
        @JvmField var lastFocusedSiteKey: String = ""
        @JvmField var lastPreview: String = ""
        @JvmField var lastHeaderSummary: String = ""
        @JvmField var lastGroupSig: String = ""
        @JvmField var lastStyledActiveGroup: String = ""
        @JvmField var lastManageBtnText: String = ""
        @JvmField var lastStyledTab: Int = -1
        @JvmField var focusSubIdAfterReload: String = ""
        @JvmField var snap: PickerSnapshot? = null
        @JvmField var origin: Origin? = null
        @JvmField var focusToken: TvDialogFocusCoordinator.Token? = null
        @JvmField var handingOff: Boolean = false
        @JvmField var defaultFocusQrOnShow: Boolean = false
        @JvmField var skipSubsAutoFocusOnce: Boolean = false
        @JvmField var pendingFocusSitePos: Int = -1
        @JvmField var drawRecorded: Boolean = false
        @JvmField var activeProfile: OpenProfile? = null
        @JvmField var pendingPrewarmTask: Runnable? = null
        @JvmField var activeFirstDrawListener: ViewTreeObserver.OnDrawListener? = null
        @JvmField var topToolsScroll: HorizontalScrollView? = null
        @JvmField var topQrSpring: FocusMotion.SpringHandle? = null

        private val tvColumnMeasurePaint: TextPaint? =
            if (tv) {
                a.text("", 16.5f, MainActivity.WHITE).apply {
                    setTypeface(null, Typeface.BOLD)
                }.paint
            } else {
                null
            }

        init {
            dialog = object : TvRemoteDialog(a.asActivity()) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        a.markUserInteraction()
                    }
                    return super.dispatchKeyEvent(event)
                }
            }
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            dialog.setOnDismissListener {
                a.markUserInteraction()
                pendingFocusSitePos = -1
                defaultFocusQrOnShow = false
                skipSubsAutoFocusOnce = false
                cancelPendingPrewarm()
                detachFirstDrawListener()
                if (a.sourceDialog === dialog) a.sourceDialog = null
                TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, handingOff)
                if (!handingOff) {
                    if (a.activePickerOrigin === origin) {
                        a.activePickerOrigin = null
                    }
                    origin?.restoreFocus(a)
                }
            }

            panel = a.vertical()
            panel.tag = "source-picker"
            panel.setPadding(padH, padTop, padH, padBottom)
            panel.clipChildren = false
            panel.clipToPadding = false
            panel.background =
                TvGlassTier.createLiquidPanel(a, a.dp(22f).toFloat(), TvGlassTier.currentTier(a))

            val topBar = a.row()
            topBar.gravity = Gravity.CENTER_VERTICAL
            topBar.clipChildren = false
            topBar.clipToPadding = false

            tabLines = createLightweightPillButton(
                a, "选线路", "source-tab-lines", if (tv) 15f else 13.5f, true, 16, 6, 38
            )
            tabSubs = createLightweightPillButton(
                a, "管理订阅源", "source-tab-subs", if (tv) 15f else 13.5f, true, 16, 6, 38
            )
            tabLines.id = View.generateViewId()
            tabSubs.id = View.generateViewId()
            val tLp1 = LinearLayout.LayoutParams(-2, -2)
            tLp1.rightMargin = a.dp(8f)
            topBar.addView(tabLines, tLp1)
            topBar.addView(tabSubs, LinearLayout.LayoutParams(-2, -2))

            headerSummary = a.text("", 12.5f, 0xffb9c5cd.toInt())
            headerSummary.tag = "source-picker-summary"
            headerSummary.isSingleLine = true
            headerSummary.ellipsize = TextUtils.TruncateAt.END
            headerSummary.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            val hsLp = LinearLayout.LayoutParams(0, -2, 1f)
            hsLp.leftMargin = a.dp(12f)
            topBar.addView(headerSummary, hsLp)

            val prefBtn = a.navButton("默认偏好源", "source-preferred") { SourcePreferences.choose(a) }
            prefBtn.id = View.generateViewId()
            prefBtn.textSize = 14f
            prefBtn.setPadding(a.dp(12f), a.dp(4f), a.dp(12f), a.dp(4f))
            prefBtn.minHeight = a.dp(34f)
            prefBtn.minimumHeight = a.dp(34f)
            val pfLp = LinearLayout.LayoutParams(-2, a.dp(34f))
            pfLp.leftMargin = a.dp(10f)
            topBar.addView(prefBtn, pfLp)
            panel.addView(topBar, LinearLayout.LayoutParams(-1, -2))

            tabLinesSpring = FocusMotion.bindCustomSpring(a, tabLines, 1.035f) { p ->
                val active = currentTab == TAB_LINES
                val baseBg = if (active) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                val baseStroke = if (active) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE
                if (tabLines.background !is GradientDrawable) {
                    tabLines.background = makeCardDrawable(a, baseBg, baseStroke, maxOf(1, a.dp(1f)), 12)
                }
                val gd = tabLines.background as GradientDrawable
                gd.setColor(FocusMotion.lerpColor(baseBg, TvDesignTokens.FOCUS_FILL_PEARL, p))
                gd.setStroke(
                    maxOf(1, a.dp(if (p > 0.35f) 2f else 1f)),
                    FocusMotion.lerpColor(baseStroke, TvDesignTokens.FOCUS_RIM_WHITE, p)
                )
                tabLines.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p)
                )
            }
            tabSubsSpring = FocusMotion.bindCustomSpring(a, tabSubs, 1.035f) { p ->
                val active = currentTab != TAB_LINES
                val baseBg = if (active) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                val baseStroke = if (active) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE
                if (tabSubs.background !is GradientDrawable) {
                    tabSubs.background = makeCardDrawable(a, baseBg, baseStroke, maxOf(1, a.dp(1f)), 12)
                }
                val gd = tabSubs.background as GradientDrawable
                gd.setColor(FocusMotion.lerpColor(baseBg, TvDesignTokens.FOCUS_FILL_PEARL, p))
                gd.setStroke(
                    maxOf(1, a.dp(if (p > 0.35f) 2f else 1f)),
                    FocusMotion.lerpColor(baseStroke, TvDesignTokens.FOCUS_RIM_WHITE, p)
                )
                tabSubs.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p)
                )
            }
            refreshTabStyles = Runnable {
                lastStyledTab = currentTab
                tabLinesSpring.refresh()
                tabSubsSpring.refresh()
            }
            tabLines.setOnFocusChangeListener { _, f -> tabLinesSpring.setFocused(f) }
            tabSubs.setOnFocusChangeListener { _, f -> tabSubsSpring.setFocused(f) }
            tabLines.nextFocusRightId = tabSubs.id
            tabSubs.nextFocusLeftId = tabLines.id
            tabSubs.nextFocusRightId = prefBtn.id
            prefBtn.nextFocusLeftId = tabSubs.id

            // Pinned TV-first quick management bar directly beneath top tabs
            val toolsScroll = HorizontalScrollView(a)
            topToolsScroll = toolsScroll
            toolsScroll.tag = "source-top-toolbar-scroll"
            toolsScroll.isHorizontalScrollBarEnabled = false
            toolsScroll.clipChildren = false
            toolsScroll.clipToPadding = false
            val topToolsRow = a.row()
            topToolsRow.tag = "source-top-toolbar"
            topToolsRow.gravity = Gravity.CENTER_VERTICAL
            topToolsRow.clipChildren = false
            topToolsRow.clipToPadding = false
            topToolsRow.setPadding(a.dp(6f), a.dp(6f), a.dp(6f), a.dp(6f))
            toolsScroll.addView(topToolsRow, FrameLayout.LayoutParams(-2, -2))

            val topToolButtons = ArrayList<Button>()
            val topToolPreviews = ArrayList<String>()
            val btnQrConsole = createLightweightPillButton(
                a, "全局手机伴侣", "source-qr-console", if (tv) 13.5f else 12.5f, true, 15, 6, 36
            )
            topQrBtn = btnQrConsole
            btnQrConsole.setOnClickListener {
                TvRemoteConfigDialog.show(a) {
                    invalidatePickerCache()
                    a.refresh()
                    refreshVisibleShellInPlace(a)
                }
            }
            topToolButtons.add(btnQrConsole)
            topToolPreviews.add("当前聚焦：手机扫码管理  ·  按确认键扫码管理全部片源与设置  ·  ↓ 选择片源线路")

            if (tv && !a.privateMode) {
                val mediaLibraries = createLightweightPillButton(
                    a, "媒体库", "source-media-libraries", 13.5f, true, 15, 6, 36
                )
                mediaLibraries.setOnClickListener {
                    dialog.dismiss()
                    TvMediaLibraryPicker.show(a)
                }
                topToolButtons.add(mediaLibraries)
                topToolPreviews.add("浏览此电视的 Emby、本地硬盘和 AList 网盘")
            }

            val btnQuickVerify = createLightweightPillButton(
                a, "一键核验", "source-quick-verify", if (tv) 13f else 12f, false, 13, 6, 36
            )
            attachTopToolVectorIcon(a, btnQuickVerify, true, false)
            btnQuickVerify.setOnClickListener {
                TvSourceHealthTools.showVerifyDialog(a) {
                    invalidatePickerCache()
                    refreshVisibleShellInPlace(a)
                }
            }
            topToolButtons.add(btnQuickVerify)
            topToolPreviews.add("当前聚焦：一键核验  ·  并发检测全部片源连通性与响应耗时")

            val btnQuickClean = createLightweightPillButton(
                a, "一键清理", "source-quick-clean", if (tv) 13f else 12f, false, 13, 6, 36
            )
            attachTopToolVectorIcon(a, btnQuickClean, false, false)
            btnQuickClean.setOnClickListener {
                TvSourceHealthTools.showCleanDialog(a) {
                    invalidatePickerCache()
                    refreshVisibleShellInPlace(a)
                }
            }
            topToolButtons.add(btnQuickClean)
            topToolPreviews.add("当前聚焦：一键清理  ·  清理失效线路、应用缓存或搜索历史")

            val btnManageTop = createLightweightPillButton(
                a, "管理线路", "source-manage-top", if (tv) 13f else 12f, false, 13, 6, 36
            )
            btnManageTop.setOnClickListener {
                if (a.config == null || a.config!!.sites.isEmpty()) {
                    a.toast("暂无可管理的已启用线路")
                    return@setOnClickListener
                }
                manage(a)
            }
            topToolButtons.add(btnManageTop)
            topToolPreviews.add("当前聚焦：管理线路  ·  批量分组、排序、编辑或恢复已删线路")

            val btnReorderTop = createLightweightPillButton(
                a, "调序模式", "source-reorder-top", if (tv) 13f else 12f, false, 13, 6, 36
            )
            btnReorderTop.setOnClickListener {
                if (a.config == null || a.config!!.sites.isEmpty()) {
                    a.toast("暂无可调序的线路")
                    return@setOnClickListener
                }
                SourceSiteManager.showReorderModeDialog(a, a.config, null)
            }
            topToolButtons.add(btnReorderTop)
            topToolPreviews.add("当前聚焦：调序模式  ·  方向键直接上下调整线路顺序并即时保存")

            val removedSnapshot = SourceSiteManager.listRemovedSitesProgrammatic(a)
            val restoreLabel =
                if (removedSnapshot.isEmpty()) "回收站" else "回收站 (${removedSnapshot.size})"
            val btnRestoreTop = createLightweightPillButton(
                a, restoreLabel, "source-restore-top", if (tv) 13f else 12f, false, 13, 6, 36
            )
            btnRestoreTop.setOnClickListener {
                SourceSiteManager.showRestoreRemovedDialog(a, a.config!!)
            }
            topToolButtons.add(btnRestoreTop)
            topToolPreviews.add("当前聚焦：回收站  ·  查看或一键恢复之前删除屏蔽的线路")

            val btnAddTop = createLightweightPillButton(
                a, "添加新源", "source-add-top", if (tv) 13f else 12f, false, 13, 6, 36
            )
            btnAddTop.setOnClickListener { a.importDialog() }
            topToolButtons.add(btnAddTop)
            topToolPreviews.add("当前聚焦：添加新源  ·  扫码、遥控输入或导入新片源订阅")

            if (a.config?.depots != null && a.config!!.depots.length() > 0) {
                val btnDepotTop = createLightweightPillButton(
                    a,
                    "子仓库 (${a.config!!.depots.length()})",
                    "source-depots-top",
                    if (tv) 13f else 12f,
                    false,
                    13,
                    6,
                    36
                )
                btnDepotTop.setOnClickListener { showWarehouses(a) }
                topToolButtons.add(btnDepotTop)
                topToolPreviews.add("当前聚焦：子仓库  ·  切换或合并多仓订阅中的其他子仓库")
            }

            val qrStrokeRestPx = maxOf(1, a.dp(1.25f))
            val qrStrokeFocusPx = maxOf(2, a.dp(2.5f))
            val toolStrokeFocusPx = maxOf(1, a.dp(1.5f))
            for (ti in topToolButtons.indices) {
                val tb = topToolButtons[ti]
                val previewMsg = topToolPreviews[ti]
                val accent = ti == 0
                val baseBg = if (accent) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                val baseStroke = if (accent) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE
                val focusStroke = TvDesignTokens.FOCUS_RIM_WHITE
                val focusScale = if (accent) 1.085f else 1.06f
                val focusElev = a.dp(if (accent) 10f else 6f).toFloat()
                tb.id = View.generateViewId()
                tb.background = makeCardDrawable(
                    a,
                    baseBg,
                    baseStroke,
                    if (accent) qrStrokeRestPx else 1,
                    if (accent) 12 else 10
                )
                val tbSpring = FocusMotion.bindCustomSpring(a, tb, focusScale) { p ->
                    if (tb.background !is GradientDrawable) {
                        tb.background = makeCardDrawable(
                            a,
                            baseBg,
                            baseStroke,
                            if (accent) qrStrokeRestPx else 1,
                            if (accent) 12 else 10
                        )
                    }
                    val gd = tb.background as GradientDrawable
                    gd.setColor(FocusMotion.lerpColor(baseBg, MainActivity.WHITE, p))
                    val strokeW =
                        if (accent) {
                            Math.round(qrStrokeRestPx + (qrStrokeFocusPx - qrStrokeRestPx) * p)
                        } else if (p > 0.25f) {
                            toolStrokeFocusPx
                        } else {
                            1
                        }
                    gd.setStroke(
                        maxOf(1, strokeW),
                        FocusMotion.lerpColor(baseStroke, focusStroke, p)
                    )
                    tb.setTextColor(
                        FocusMotion.lerpColor(MainActivity.WHITE, 0xff080c14.toInt(), p)
                    )
                    if (Build.VERSION.SDK_INT >= 21) {
                        tb.elevation = 0f
                    }
                }
                if (accent) topQrSpring = tbSpring
                tb.setOnFocusChangeListener { v, f ->
                    tbSpring.setFocused(f)
                    if ("source-quick-verify" == tb.tag) {
                        attachTopToolVectorIcon(a, tb, true, f)
                    } else if ("source-quick-clean" == tb.tag) {
                        attachTopToolVectorIcon(a, tb, false, f)
                    }
                    if (f) {
                        if (previewMsg != lastPreview) {
                            lastPreview = previewMsg
                            focusPreview.text = previewMsg
                        }
                        if (toolsScroll.width > 0) {
                            toolsScroll.smoothScrollTo(
                                maxOf(0, v.left - (toolsScroll.width - v.width) / 2),
                                0
                            )
                        }
                    }
                }
                tb.setOnKeyListener { _, keyCode, ev ->
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && ev.action == KeyEvent.ACTION_DOWN) {
                        focusContentFromTopToolbar()
                    } else {
                        false
                    }
                }
                val tlp = LinearLayout.LayoutParams(-2, a.dp(36f))
                if (ti > 0) tlp.leftMargin = a.dp(9f)
                topToolsRow.addView(tb, tlp)
            }
            for (ti in topToolButtons.indices) {
                val tb = topToolButtons[ti]
                tb.nextFocusLeftId = if (ti > 0) topToolButtons[ti - 1].id else tb.id
                tb.nextFocusRightId =
                    if (ti + 1 < topToolButtons.size) topToolButtons[ti + 1].id else tb.id
                tb.nextFocusUpId = tabLines.id
            }
            tabLines.nextFocusDownId = btnQrConsole.id
            tabSubs.nextFocusDownId = btnQrConsole.id
            prefBtn.nextFocusDownId = btnQrConsole.id
            val ttLp = LinearLayout.LayoutParams(innerWidth, a.dp(48f))
            ttLp.topMargin = a.dp(4f)
            panel.addView(toolsScroll, ttLp)

            focusPreview = a.text("", 12.5f, 0xffe8f0f8.toInt())
            focusPreview.tag = "source-focus-preview"
            focusPreview.isFocusable = false
            focusPreview.maxLines = 2
            focusPreview.ellipsize = TextUtils.TruncateAt.END
            focusPreview.gravity = Gravity.CENTER_VERTICAL
            focusPreview.setLineSpacing(a.dp(1f).toFloat(), 1.06f)
            applyFastTextProps(focusPreview)
            focusPreview.setPadding(a.dp(12f), a.dp(3f), a.dp(12f), a.dp(3f))
            focusPreview.background = a.bg(TvDesignTokens.SURFACE_GLASS_MID, 10f).apply {
                setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
            }
            val fpLp = LinearLayout.LayoutParams(innerWidth, a.dp(if (tv) 42f else 38f))
            fpLp.topMargin = a.dp(6f)
            panel.addView(focusPreview, fpLp)

            linesPane = a.vertical()
            linesPane.tag = "source-lines-pane"
            linesPane.clipChildren = true
            linesPane.clipToPadding = true

            grpScroll = HorizontalScrollView(a)
            grpScroll.tag = "source-group-scroll"
            grpScroll.isHorizontalScrollBarEnabled = false
            grpScroll.clipChildren = true
            grpScroll.clipToPadding = true
            grpRow = a.row()
            grpRow.clipChildren = false
            grpRow.clipToPadding = false
            grpRow.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(6f))
            grpScroll.addView(grpRow, FrameLayout.LayoutParams(-2, -2))
            linesPane.addView(grpScroll, LinearLayout.LayoutParams(-1, -2))

            linesEmptyView = a.text("当前暂无已启用来源，请切换至「管理订阅源」启用或导入订阅。", 14f, TvDesignTokens.TEXT_PRIMARY)
            linesEmptyView.tag = "source-lines-empty"
            linesEmptyView.setPadding(a.dp(14f), a.dp(16f), a.dp(14f), a.dp(16f))
            linesEmptyView.background = a.bg(TvDesignTokens.SURFACE_GLASS_MID, 12f).apply {
                setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_SPECULAR)
            }
            linesEmptyView.visibility = View.GONE
            linesPane.addView(linesEmptyView, LinearLayout.LayoutParams(-1, -2))

            sitesRv = RecyclerView(a)
            sitesRv.tag = "source-sites-recyclerview"
            sitesRv.clipToPadding = true
            sitesRv.clipChildren = true
            sitesRv.itemAnimator = null
            sitesRv.setHasFixedSize(true)
            sitesRv.setItemViewCacheSize(16)
            sitesRv.recycledViewPool.setMaxRecycledViews(0, 24)
            sitesRv.addItemDecoration(SourcePickerAdapters.GapItemDecoration(cardGap))
            sitesRv.setPadding(a.dp(2f), a.dp(2f), a.dp(2f), a.dp(4f))
            val lockSitesLm = SourcePickerAdapters.TvFocusLockGridLayoutManager(a, columns)
            lockSitesLm.attachRecyclerView(sitesRv)
            sitesLm = lockSitesLm
            sitesLm.spanSizeLookup = SourcePickerAdapters.UniformSpanSizeLookup()
            sitesLm.initialPrefetchItemCount = 12
            sitesRv.layoutManager = sitesLm
            sitesRv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS

            subsPane = a.vertical()
            subsPane.tag = "source-subs-pane"
            subsPane.clipChildren = true
            subsPane.clipToPadding = true

            val chromeBudget = a.dp(if (tv) 266f else 244f)
            val listHeightPx = maxOf(a.dp(136f), minOf(a.dp(if (tv) 310f else 284f), maxDialogH - chromeBudget))
            val tabStackHeightPx = minOf(
                maxOf(a.dp(172f), maxDialogH - a.dp(if (tv) 250f else 228f)),
                listHeightPx + a.dp(if (tv) 50f else 44f)
            )
            val sitesRvHeightPx = maxOf(a.dp(116f), tabStackHeightPx - a.dp(if (tv) 46f else 42f))
            linesPane.addView(sitesRv, LinearLayout.LayoutParams(innerWidth, sitesRvHeightPx))

            val tabStack = FrameLayout(a)
            tabStack.clipChildren = true
            tabStack.clipToPadding = true
            tabStack.addView(linesPane, FrameLayout.LayoutParams(-1, -1))
            tabStack.addView(subsPane, FrameLayout.LayoutParams(-1, -1))
            panel.addView(tabStack, LinearLayout.LayoutParams(innerWidth, tabStackHeightPx))

            a.gap(panel, 8)
            btnManageSubs = a.navButton("管理订阅源", "source-library") {}
            val btnManageLines = a.navButton("管理线路", "source-manage") {
                if (a.config == null || a.config!!.sites.isEmpty()) {
                    a.toast("暂无可管理的已启用线路")
                    return@navButton
                }
                manage(a)
            }
            val btnAddSource = a.navButton(if (tv) "添加新源" else "更新配置", "source-update") {
                a.importDialog()
            }
            val btnDone = a.navButton("完成", "source-close") { dialog.dismiss() }
            val footerBtns = ArrayList<Button>()
            footerBtns.add(btnManageSubs)
            footerBtns.add(btnManageLines)
            if (a.config?.depots != null && a.config!!.depots.length() > 0) {
                val btnWarehouses = a.navButton(
                    "切换子仓库 (${a.config!!.depots.length()})",
                    "warehouse-switch"
                ) { showWarehouses(a) }
                footerBtns.add(btnWarehouses)
            }
            footerBtns.add(btnAddSource)
            footerBtns.add(btnDone)
            var maxFootNeed = 0
            for (fb in footerBtns) {
                fb.id = View.generateViewId()
                fb.textSize = if (tv) 14f else 12.5f
                fb.setPadding(a.dp(10f), a.dp(6f), a.dp(10f), a.dp(6f))
                val need = Math.round(fb.paint.measureText(fb.text.toString())) + a.dp(26f)
                if (need > maxFootNeed) maxFootNeed = need
            }
            val footCols = computeFooterColumns(innerWidth, maxFootNeed, a.dp(8f), footerBtns.size)
            val footerGrid = a.vertical()
            footerGrid.clipChildren = false
            footerGrid.clipToPadding = false
            var fRow: LinearLayout? = null
            for (i in footerBtns.indices) {
                val fb = footerBtns[i]
                if (i % footCols == 0) {
                    fRow = a.row()
                    fRow.clipChildren = false
                    fRow.clipToPadding = false
                    footerGrid.addView(fRow, LinearLayout.LayoutParams(-1, -2))
                }
                val col = i % footCols
                val lastInRow = col == footCols - 1 || i == footerBtns.size - 1
                val flp = LinearLayout.LayoutParams(0, a.dp(40f), 1f)
                flp.setMargins(
                    if (col == 0) 0 else a.dp(4f),
                    a.dp(3f),
                    if (lastInRow) 0 else a.dp(4f),
                    a.dp(3f)
                )
                fRow!!.addView(fb, flp)
                fb.nextFocusLeftId = if (col > 0) footerBtns[i - 1].id else fb.id
                fb.nextFocusRightId =
                    if (col + 1 < footCols && i + 1 < footerBtns.size) footerBtns[i + 1].id else fb.id
                fb.nextFocusDownId =
                    if (i + footCols < footerBtns.size) footerBtns[i + footCols].id else fb.id
                if (i >= footCols) {
                    fb.nextFocusUpId = footerBtns[i - footCols].id
                }
            }
            panel.addView(footerGrid, LinearLayout.LayoutParams(-1, -2))

            val footRows = (footerBtns.size + footCols - 1) / footCols
            val footerH = footRows * a.dp(46f)
            val fixedOverhead =
                padTop +
                    padBottom +
                    a.dp(if (tv) 46f else 42f) +
                    a.dp(52f) +
                    a.dp(if (tv) 48f else 44f) +
                    a.dp(8f) +
                    footerH
            dialogHeightPx = minOf(maxDialogH, fixedOverhead + tabStackHeightPx)

            updateGroupPills = Runnable {
                for (p in groupPillButtons) {
                    val sh = groupPillSprings[p]
                    if (sh != null) {
                        sh.refresh()
                    } else {
                        val active = "source-group:$activeGroup" == p.tag
                        applyGroupPillVisual(p, active, p.hasFocus())
                    }
                }
            }

            siteAdapter = SourcePickerAdapters.SiteGridAdapter(
                a,
                tv,
                object : SourcePickerAdapters.SiteRowListener {
                    override fun onFocus(row: SiteRow, position: Int) {
                        lastFocusedSiteKey = row.key
                        val text =
                            "当前聚焦：${row.previewLine}" +
                                if (tv) "  ·  ← 直达顶部管理栏 · 菜单键管此源" else ""
                        if (text != lastPreview) {
                            lastPreview = text
                            focusPreview.text = text
                        }
                    }

                    override fun onClick(row: SiteRow) {
                        handleSiteCardSelected(
                            a, dialog, origin, { handingOff = true }, row, activeGroup
                        )
                    }

                    override fun onMenu(row: SiteRow) {
                        SourceSiteManager.showSiteActionMenu(a, a.config!!, row.site, activeGroup)
                    }

                    override fun onKey(
                        row: SiteRow,
                        position: Int,
                        keyCode: Int,
                        ev: KeyEvent
                    ): Boolean {
                        if (keyCode == KeyEvent.KEYCODE_MENU &&
                            ev.action == KeyEvent.ACTION_DOWN &&
                            ev.repeatCount == 0
                        ) {
                            onMenu(row)
                            return true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                            ev.action == KeyEvent.ACTION_DOWN &&
                            position >= 0 &&
                            (columns <= 1 || position % columns == 0)
                        ) {
                            topQrBtn.requestFocus()
                            return true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && ev.action == KeyEvent.ACTION_DOWN) {
                            val total = siteAdapter.itemCount
                            if (position >= 0 && position + sitesLm.spanCount >= total) {
                                btnManageSubs.requestFocus()
                                return true
                            }
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                            ev.action == KeyEvent.ACTION_DOWN &&
                            position >= 0 &&
                            position < sitesLm.spanCount
                        ) {
                            if (groupPillButtons.isNotEmpty()) {
                                groupPillButtons[0].requestFocus()
                            } else {
                                topQrBtn.requestFocus()
                            }
                            return true
                        }
                        return false
                    }
                }
            )
            sitesRv.adapter = siteAdapter
            sitesRv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                tryFocusPendingSiteCard()
            }

            bindLinesTab = Runnable {
                val prof = activeProfile
                val tSnapStart = SystemClock.elapsedRealtimeNanos()
                val nextSnap = obtainSnapshot(a)
                val tSnapEnd = SystemClock.elapsedRealtimeNanos()
                snap = nextSnap
                if (!nextSnap.filterGroups.contains(activeGroup)) activeGroup = "全部"
                val nextSummary = "可用 ${nextSnap.supportedCount} / 共 ${nextSnap.siteCount} 线路"
                if (nextSummary != lastHeaderSummary) {
                    lastHeaderSummary = nextSummary
                    headerSummary.text = nextSummary
                }

                val tPillsStart = SystemClock.elapsedRealtimeNanos()
                val hasBatch = a.config != null && a.config!!.sites.isNotEmpty()
                if (nextSnap.siteCount > 0) {
                    if (grpScroll.visibility != View.VISIBLE) {
                        grpScroll.visibility = View.VISIBLE
                    }
                    val sig = StringBuilder()
                    for (g in nextSnap.filterGroups) {
                        sig.append(g).append('=').append(nextSnap.groupCounts[g]).append('|')
                    }
                    sig.append(if (hasBatch) "B1" else "B0")
                    val nextSig = sig.toString()
                    val rebuiltPills = nextSig != lastGroupSig
                    if (rebuiltPills) {
                        lastGroupSig = nextSig
                        grpRow.removeAllViews()
                        groupPillButtons.clear()
                        groupPillSprings.clear()
                        for (gi in nextSnap.filterGroups.indices) {
                            val grp = nextSnap.filterGroups[gi]
                            val gCnt = nextSnap.groupCounts[grp] ?: 0
                            var grpLabel =
                                if ("全部" == grp) grp else SourceDisplayName.format(a, grp)
                            if (grpLabel.isEmpty()) grpLabel = grp
                            val pill = createLightweightPillButton(
                                a,
                                "$grpLabel ($gCnt)",
                                "source-group:$grp",
                                12.5f,
                                false,
                                12,
                                5,
                                32
                            )
                            pill.id = View.generateViewId()
                            val pillSpring = FocusMotion.bindCustomSpring(a, pill, 1.038f) { p ->
                                val active = "source-group:$activeGroup" == pill.tag
                                val baseBg = if (active) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                                val baseStroke = if (active) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE
                                if (pill.background !is GradientDrawable) {
                                    pill.background = makeCardDrawable(a, baseBg, baseStroke, maxOf(1, a.dp(1f)), 10)
                                }
                                val gd = pill.background as GradientDrawable
                                gd.setColor(FocusMotion.lerpColor(baseBg, TvDesignTokens.FOCUS_FILL_PEARL, p))
                                gd.setStroke(
                                    maxOf(1, a.dp(if (p > 0.35f) 2f else 1f)),
                                    FocusMotion.lerpColor(baseStroke, TvDesignTokens.FOCUS_RIM_WHITE, p)
                                )
                                pill.setTextColor(
                                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p)
                                )
                            }
                            groupPillSprings[pill] = pillSpring
                            pill.setOnClickListener {
                                if (grp == activeGroup) return@setOnClickListener
                                activeGroup = grp
                                lastStyledActiveGroup = grp
                                updateGroupPills.run()
                                val curSnap = snap ?: nextSnap
                                val grpItems = curSnap.rowsForGroup(grp)
                                siteAdapter.submit(grpItems, "全部" == grp)
                                var targetPos = siteAdapter.indexOfKey(lastFocusedSiteKey)
                                if (targetPos < 0) {
                                    targetPos = siteAdapter.indexOfKey(curSnap.selectedKey)
                                }
                                if (targetPos < 0) targetPos = 0
                                sitesLm.scrollToPositionWithOffset(targetPos, 0)
                            }
                            pill.setOnFocusChangeListener { v, f ->
                                pillSpring.setFocused(f)
                                if (f && grpScroll.width > 0) {
                                    grpScroll.smoothScrollTo(
                                        maxOf(0, v.left - (grpScroll.width - v.width) / 2),
                                        0
                                    )
                                }
                            }
                            val plp = LinearLayout.LayoutParams(-2, -2)
                            if (gi > 0) plp.leftMargin = a.dp(7f)
                            pill.nextFocusUpId = topQrBtn.id
                            grpRow.addView(pill, plp)
                            groupPillButtons.add(pill)
                        }
                        if (hasBatch) {
                            val batchBtn = createLightweightPillButton(
                                a, "批量分组", "source-batch-group", 12.5f, false, 12, 5, 32
                            )
                            batchBtn.id = View.generateViewId()
                            val batchSpring = FocusMotion.bindCustomSpring(a, batchBtn, 1.038f) { p ->
                                if (batchBtn.background !is GradientDrawable) {
                                    batchBtn.background = makeCardDrawable(
                                        a,
                                        TvDesignTokens.SURFACE_GLASS_LOW,
                                        TvDesignTokens.STROKE_HAIRLINE,
                                        maxOf(1, a.dp(1f)),
                                        10
                                    )
                                }
                                val gd = batchBtn.background as GradientDrawable
                                gd.setColor(FocusMotion.lerpColor(TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.FOCUS_FILL_PEARL, p))
                                gd.setStroke(
                                    maxOf(1, a.dp(if (p > 0.35f) 2f else 1f)),
                                    FocusMotion.lerpColor(TvDesignTokens.STROKE_HAIRLINE, TvDesignTokens.FOCUS_RIM_WHITE, p)
                                )
                                batchBtn.setTextColor(
                                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p)
                                )
                            }
                            groupPillSprings[batchBtn] = batchSpring
                            batchBtn.setOnClickListener {
                                SourceSiteManager.showBatchGroupDialog(a, a.config!!, activeGroup)
                            }
                            batchBtn.setOnFocusChangeListener { _, f -> batchSpring.setFocused(f) }
                            val blp = LinearLayout.LayoutParams(-2, -2)
                            blp.leftMargin = a.dp(7f)
                            grpRow.addView(batchBtn, blp)
                            groupPillButtons.add(batchBtn)
                        }
                        for (pi in groupPillButtons.indices) {
                            val pill = groupPillButtons[pi]
                            pill.nextFocusLeftId = groupPillButtons[maxOf(0, pi - 1)].id
                            pill.nextFocusRightId =
                                groupPillButtons[minOf(groupPillButtons.size - 1, pi + 1)].id
                        }
                    }
                    if (rebuiltPills || activeGroup != lastStyledActiveGroup) {
                        lastStyledActiveGroup = activeGroup
                        updateGroupPills.run()
                    }
                } else if (grpScroll.visibility != View.GONE) {
                    grpScroll.visibility = View.GONE
                }
                val tPillsEnd = SystemClock.elapsedRealtimeNanos()

                val curItems = nextSnap.rowsForGroup(activeGroup)
                if (tv && tvColumnMeasurePaint != null) {
                    val span = tvSiteColumns(
                        innerWidth,
                        cardGap * 2,
                        a.dp(32f),
                        a.dp(132f),
                        tvColumnMeasurePaint,
                        curItems
                    )
                    if (sitesLm.spanCount != span) sitesLm.spanCount = span
                }
                siteAdapter.submit(curItems, "全部" == activeGroup)
                val empty = curItems.isEmpty()
                linesEmptyView.visibility = if (empty) View.VISIBLE else View.GONE
                sitesRv.visibility = if (empty) View.GONE else View.VISIBLE
                if (!empty) {
                    var initIdx = siteAdapter.indexOfKey(nextSnap.selectedKey)
                    if (initIdx < 0) initIdx = 0
                    val initPreview = "当前聚焦：${curItems[initIdx].previewLine}"
                    if (initPreview != lastPreview) {
                        lastPreview = initPreview
                        focusPreview.text = initPreview
                    }
                } else if (lastPreview.isNotEmpty()) {
                    lastPreview = ""
                    focusPreview.text = ""
                }
                if (prof != null) {
                    prof.snapshotMs = round3((tSnapEnd - tSnapStart) / 1e6)
                    prof.groupPillsMs = round3((tPillsEnd - tPillsStart) / 1e6)
                }
            }

            reloadSubsTab = Runnable {
                ensureSubsPaneInitialized()
                val zeroBanner = subsZeroBanner ?: return@Runnable
                val enableAllBtn = btnEnableAllSubs ?: return@Runnable
                val sAdapter = subsAdapter ?: return@Runnable
                val sLm = subsLm ?: return@Runnable
                val sRv = subsRv ?: return@Runnable
                if (a.multiSourceStore == null || a.configStore == null) {
                    zeroBanner.text = "暂无已保存的订阅。请点击下方「添加新源」导入。"
                    zeroBanner.visibility = View.VISIBLE
                    sAdapter.submit(Collections.emptyList(), "")
                    return@Runnable
                }
                val store = a.multiSourceStore
                val lib = ConfigLibrary(a.configStore.directory)
                val activeRaw = a.config?.raw ?: ""
                val activeOrigin = a.configOrigin ?: ""
                val activeSel = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
                a.worker.execute {
                    try {
                        val finalSt = store.ensureMigrated(lib, activeRaw, activeOrigin, activeSel)
                        a.ui.post {
                            if (a.isFinishing ||
                                (Build.VERSION.SDK_INT >= 17 && a.isDestroyed) ||
                                !dialog.isShowing
                            ) {
                                return@post
                            }
                            val total = finalSt.subscriptions.size
                            val enabled = finalSt.enabledCount()
                            if (currentTab == TAB_SUBSCRIPTIONS) {
                                headerSummary.text = "已添加 $total 个订阅 · 已启用 $enabled 个"
                            }
                            zeroBanner.visibility =
                                if (total == 0 || enabled == 0) View.VISIBLE else View.GONE
                            enableAllBtn.visibility =
                                if (total > 1 && enabled < total) View.VISIBLE else View.GONE
                            enableAllBtn.setOnClickListener {
                                applySubscriptionMutationAsync(
                                    a,
                                    store,
                                    lib,
                                    origin,
                                    {
                                        for (r in finalSt.subscriptions) {
                                            if (!r.enabled) {
                                                store.setSubscriptionEnabled(r.id, true)
                                            }
                                        }
                                    },
                                    "已全部启用 $total 个订阅"
                                ) {
                                    invalidatePickerCache()
                                    snap = obtainSnapshot(a)
                                    reloadSubsTab.run()
                                }
                            }
                            zeroBanner.text =
                                if (total == 0) {
                                    "尚未添加任何订阅。点击下方「添加新源」即可导入。"
                                } else {
                                    "所有订阅均已停用。选择下方任一卡片即可重新启用，配置、收藏与历史均已保留。"
                                }
                            sAdapter.submit(finalSt.subscriptions, finalSt.currentSubscriptionId)
                            if (currentTab == TAB_SUBSCRIPTIONS && total > 0) {
                                val keepQrFocus = skipSubsAutoFocusOnce
                                skipSubsAutoFocusOnce = false
                                if (keepQrFocus) return@post
                                var idx = sAdapter.indexOfId(focusSubIdAfterReload)
                                if (idx < 0) {
                                    idx = sAdapter.indexOfId(finalSt.currentSubscriptionId)
                                }
                                if (idx < 0) idx = 0
                                val focusPos = idx
                                sLm.scrollToPositionWithOffset(focusPos, 0)
                                sRv.post {
                                    val h = sRv.findViewHolderForAdapterPosition(focusPos)
                                    if (h is SourcePickerAdapters.SubscriptionViewHolder) {
                                        h.card.requestFocus()
                                    }
                                }
                            }
                        }
                    } catch (err: Throwable) {
                        a.ui.post {
                            if (!a.isFinishing && (Build.VERSION.SDK_INT < 17 || !a.isDestroyed)) {
                                a.toast("读取订阅库失败：${a.message(err)}")
                            }
                        }
                    }
                }
            }

            switchTab = Runnable {
                val lines = currentTab == TAB_LINES
                linesPane.visibility = if (lines) View.VISIBLE else View.INVISIBLE
                linesPane.descendantFocusability =
                    if (lines) ViewGroup.FOCUS_AFTER_DESCENDANTS
                    else ViewGroup.FOCUS_BLOCK_DESCENDANTS
                subsPane.visibility = if (lines) View.INVISIBLE else View.VISIBLE
                subsPane.descendantFocusability =
                    if (lines) ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    else ViewGroup.FOCUS_AFTER_DESCENDANTS
                refreshTabStyles.run()
                if (lines) {
                    if (snap == null || snap !== KinoSourcePickerSnapshotCache.peekCachedSnapshot()) {
                        bindLinesTab.run()
                    }
                    var targetIdx = snap?.let { siteAdapter.indexOfKey(it.selectedKey) } ?: -1
                    if (targetIdx < 0) targetIdx = 0
                    if (siteAdapter.itemCount > 0) {
                        pendingFocusSitePos = targetIdx
                        sitesLm.scrollToPositionWithOffset(targetIdx, 0)
                        if (!tryFocusPendingSiteCard()) {
                            sitesRv.post { tryFocusPendingSiteCard() }
                        }
                    } else {
                        tabSubs.requestFocus()
                    }
                } else {
                    reloadSubsTab.run()
                }
            }

            tabLines.setOnClickListener {
                defaultFocusQrOnShow = false
                skipSubsAutoFocusOnce = false
                currentTab = TAB_LINES
                lastManageBtnText = "管理订阅源"
                btnManageSubs.text = lastManageBtnText
                switchTab.run()
            }
            tabSubs.setOnClickListener {
                defaultFocusQrOnShow = false
                skipSubsAutoFocusOnce = false
                currentTab = TAB_SUBSCRIPTIONS
                lastManageBtnText = "返回选线路"
                btnManageSubs.text = lastManageBtnText
                switchTab.run()
            }
            btnManageSubs.setOnClickListener {
                defaultFocusQrOnShow = false
                skipSubsAutoFocusOnce = false
                currentTab = if (currentTab == TAB_SUBSCRIPTIONS) TAB_LINES else TAB_SUBSCRIPTIONS
                lastManageBtnText = if (currentTab == TAB_SUBSCRIPTIONS) "返回选线路" else "管理订阅源"
                btnManageSubs.text = lastManageBtnText
                switchTab.run()
            }

            // Fixed exact pixel height avoids WindowManager.relayoutWindow during DPAD scrolling.
            dialog.setContentView(panel, ViewGroup.LayoutParams(panelWidth, dialogHeightPx))
            dialog.window?.let { window ->
                window.setBackgroundDrawableResource(android.R.color.transparent)
                window.setLayout(panelWidth, dialogHeightPx)
                window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                if (tv) {
                    window.setWindowAnimations(0)
                }
                val params = window.attributes
                params.gravity = Gravity.CENTER
                params.dimAmount = 0.65f
                window.attributes = params
            }
            dialog.setOnShowListener {
                if (defaultFocusQrOnShow) {
                    focusTopQrConsole(true)
                    panel.post {
                        if (dialog.isShowing && defaultFocusQrOnShow && !topQrBtn.hasFocus()) {
                            focusTopQrConsole(false)
                        }
                    }
                    if (currentTab == TAB_SUBSCRIPTIONS) {
                        skipSubsAutoFocusOnce = true
                        reloadSubsTab.run()
                    } else if (siteAdapter.itemCount > 0) {
                        scheduleDeferredPoolTopUp(6, 500L)
                    }
                    return@setOnShowListener
                }
                if (currentTab == TAB_SUBSCRIPTIONS) {
                    reloadSubsTab.run()
                } else if (siteAdapter.itemCount > 0) {
                    if (!tryFocusPendingSiteCard()) {
                        sitesRv.post { tryFocusPendingSiteCard() }
                    }
                    scheduleDeferredPoolTopUp(6, 500L)
                } else {
                    tabSubs.requestFocus()
                }
            }
        }

        private fun ensureSubsPaneInitialized() {
            if (subsPaneInitialized) return
            subsPaneInitialized = true
            val a = activity
            val subsNotice =
                a.text("启用的订阅可参与选线路与跨源搜索。按确定键可停用、启用、管理单条线路或设为当前浏览源。", 12.5f, 0xffcfcfd6.toInt())
            subsNotice.setPadding(a.dp(2f), a.dp(4f), a.dp(2f), a.dp(10f))
            applyFastTextProps(subsNotice)
            val snLp = LinearLayout.LayoutParams(-1, -2)
            snLp.bottomMargin = a.dp(4f)
            subsPane.addView(subsNotice, snLp)

            val zeroBanner =
                a.text("所有订阅均已停用。选择下方任一卡片即可重新启用，配置、收藏与历史均已保留。", 13f, TvDesignTokens.TEXT_PRIMARY)
            zeroBanner.tag = "subs-zero-enabled-banner"
            zeroBanner.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            zeroBanner.background = a.bg(TvDesignTokens.SURFACE_GLASS_MID, 10f).apply {
                setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_SPECULAR)
            }
            zeroBanner.visibility = View.GONE
            applyFastTextProps(zeroBanner)
            val zbLp = LinearLayout.LayoutParams(-1, -2)
            zbLp.bottomMargin = a.dp(6f)
            subsPane.addView(zeroBanner, zbLp)
            subsZeroBanner = zeroBanner

            val enableAll = a.button("全部启用订阅", "source-merge-all-subscriptions") {}
            enableAll.id = View.generateViewId()
            enableAll.textSize = 14f
            enableAll.isSingleLine = true
            enableAll.setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
            enableAll.minHeight = a.dp(32f)
            enableAll.minimumHeight = a.dp(32f)
            enableAll.visibility = View.GONE
            val eaLp = LinearLayout.LayoutParams(-2, -2)
            eaLp.bottomMargin = a.dp(6f)
            subsPane.addView(enableAll, eaLp)
            btnEnableAllSubs = enableAll

            val rv = RecyclerView(a)
            rv.tag = "source-subs-recyclerview"
            rv.clipToPadding = true
            rv.clipChildren = true
            rv.itemAnimator = null
            rv.setHasFixedSize(true)
            rv.setItemViewCacheSize(4)
            rv.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(6f))
            val lockSubsLm = SourcePickerAdapters.TvFocusLockGridLayoutManager(a, columns)
            lockSubsLm.attachRecyclerView(rv)
            lockSubsLm.spanSizeLookup = SourcePickerAdapters.UniformSpanSizeLookup()
            lockSubsLm.initialPrefetchItemCount = 8
            rv.layoutManager = lockSubsLm
            rv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            subsPane.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))
            subsRv = rv
            subsLm = lockSubsLm

            val adapter = SourcePickerAdapters.SubscriptionGridAdapter(
                a,
                tv,
                cardGap,
                object : SourcePickerAdapters.SubscriptionCardListener {
                    override fun onClick(rec: TvMultiSourceStore.SubscriptionRecord) {
                        focusSubIdAfterReload = rec.id
                        showSubscriptionActionPanel(a, dialog, origin, rec) {
                            invalidatePickerCache()
                            reloadSubsTab.run()
                            bindLinesTab.run()
                        }
                    }

                    override fun onFocus(rec: TvMultiSourceStore.SubscriptionRecord, position: Int) {
                        val text =
                            "订阅：${SourceDisplayName.format(a, rec.name)}" +
                                if (rec.origin.isEmpty()) "（本地）" else "  ·  ${rec.origin}"
                        if (text != lastPreview) {
                            lastPreview = text
                            focusPreview.text = text
                        }
                    }

                    override fun onKey(
                        rec: TvMultiSourceStore.SubscriptionRecord,
                        pos: Int,
                        keyCode: Int,
                        ev: KeyEvent
                    ): Boolean {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                            ev.action == KeyEvent.ACTION_DOWN &&
                            pos >= 0 &&
                            (columns <= 1 || pos % columns == 0)
                        ) {
                            topQrBtn.requestFocus()
                            return true
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && ev.action == KeyEvent.ACTION_DOWN) {
                            val total = subsAdapter?.itemCount ?: 0
                            if (pos >= 0 && pos + columns >= total) {
                                btnManageSubs.requestFocus()
                                return true
                            }
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                            ev.action == KeyEvent.ACTION_DOWN &&
                            pos >= 0 &&
                            pos < columns
                        ) {
                            topQrBtn.requestFocus()
                            return true
                        }
                        return false
                    }
                }
            )
            subsAdapter = adapter
            rv.adapter = adapter
        }

        fun cancelPendingPrewarm() {
            val task = pendingPrewarmTask
            pendingPrewarmTask = null
            if (task != null && activity.ui != null) {
                activity.ui.removeCallbacks(task)
            }
        }

        fun detachFirstDrawListener() {
            val l = activeFirstDrawListener
            activeFirstDrawListener = null
            if (l != null) {
                try {
                    val vto = panel.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnDrawListener(l)
                    }
                } catch (_: Throwable) {
                }
            }
        }

        fun armFirstDrawAndFocusProbe(prof: OpenProfile?) {
            detachFirstDrawListener()
            val vto = panel.viewTreeObserver
            if (vto == null || !vto.isAlive) return
            vto.addOnPreDrawListener(
                object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        try {
                            val cur = panel.viewTreeObserver
                            if (cur != null && cur.isAlive) {
                                cur.removeOnPreDrawListener(this)
                            }
                        } catch (_: Throwable) {
                        }
                        if (defaultFocusQrOnShow) {
                            if (!topQrBtn.hasFocus()) {
                                focusTopQrConsole(false)
                            }
                        } else {
                            tryFocusPendingSiteCard()
                        }
                        return true
                    }
                }
            )
            val drawListener = object : ViewTreeObserver.OnDrawListener {
                override fun onDraw() {
                    if (!drawRecorded && prof != null && activeProfile === prof) {
                        drawRecorded = true
                        prof.firstDrawMs =
                            round3((SystemClock.elapsedRealtimeNanos() - prof.enterNs) / 1e6)
                    }
                    val self = this
                    panel.post {
                        if (activeFirstDrawListener === self) {
                            detachFirstDrawListener()
                        }
                    }
                }
            }
            activeFirstDrawListener = drawListener
            vto.addOnDrawListener(drawListener)
        }

        fun scheduleDeferredPoolTopUp(targetCount: Int, delayMs: Long) {
            cancelPendingPrewarm()
            if (prewarmedHolders >= targetCount || activity.isFinishing || activity.ui == null) {
                return
            }
            val r = Runnable {
                pendingPrewarmTask = null
                if (activity.isFinishing || !dialog.isShowing || prewarmedHolders >= targetCount) {
                    return@Runnable
                }
                schedulePoolPrewarm(targetCount)
            }
            pendingPrewarmTask = r
            activity.ui.postDelayed(r, delayMs)
        }

        fun schedulePoolPrewarm(targetCount: Int) {
            if (prewarmedHolders >= targetCount || activity.isFinishing || activity.ui == null) {
                return
            }
            cancelPendingPrewarm()
            val r = Runnable {
                pendingPrewarmTask = null
                if (activity.isFinishing || prewarmedHolders >= targetCount) return@Runnable
                val pool = sitesRv.recycledViewPool
                val batch = minOf(2, targetCount - prewarmedHolders)
                for (i in 0 until batch) {
                    val vh = siteAdapter.createViewHolder(sitesRv, 0)
                    pool.putRecycledView(vh)
                    prewarmedHolders++
                }
                if (prewarmedHolders < targetCount) {
                    schedulePoolPrewarm(targetCount)
                }
            }
            pendingPrewarmTask = r
            activity.ui.post(r)
        }

        fun prebindForIdle(host: MainActivity?) {
            if (host == null || host.config == null || dialog.isShowing) return
            val warm = KinoSourcePickerSnapshotCache.peekCachedSnapshot() ?: return
            activeProfile = null
            activeGroup = "全部"
            currentTab = TAB_LINES
            bindLinesTab.run()
            if (siteAdapter.itemCount > 0) {
                var targetIdx = siteAdapter.indexOfKey(warm.selectedKey)
                if (targetIdx < 0) targetIdx = 0
                sitesLm.scrollToPositionWithOffset(targetIdx, 0)
            }
            if (panelWidth > 0 && dialogHeightPx > 0) {
                val wSpec = View.MeasureSpec.makeMeasureSpec(panelWidth, View.MeasureSpec.EXACTLY)
                val hSpec =
                    View.MeasureSpec.makeMeasureSpec(dialogHeightPx, View.MeasureSpec.EXACTLY)
                panel.measure(wSpec, hSpec)
                panel.layout(0, 0, panelWidth, dialogHeightPx)
            }
        }

        private fun applyGroupPillVisual(p: Button, active: Boolean, focused: Boolean) {
            val bg = when {
                focused -> TvDesignTokens.FOCUS_FILL_PEARL
                active -> TvDesignTokens.SURFACE_GLASS_HIGH
                else -> TvDesignTokens.SURFACE_GLASS_LOW
            }
            val stroke = when {
                focused -> TvDesignTokens.FOCUS_RIM_WHITE
                active -> TvDesignTokens.STROKE_STRONG
                else -> TvDesignTokens.STROKE_HAIRLINE
            }
            val strokePx = maxOf(1, activity.dp(if (focused) 2f else 1f))
            val curBg = p.background
            if (curBg is GradientDrawable) {
                curBg.setColor(bg)
                curBg.setStroke(strokePx, stroke)
            } else {
                p.background = makeCardDrawable(activity, bg, stroke, strokePx, 10)
            }
            p.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
        }

        fun focusTopQrConsole(animateEntrance: Boolean) {
            topToolsScroll?.scrollTo(0, 0)
            topQrBtn.requestFocus()
            topQrSpring?.setFocused(true)
            val preview = "当前聚焦：手机扫码管理  ·  按确认键扫码管理全部片源与设置  ·  ↓ 选择片源线路"
            if (preview != lastPreview) {
                lastPreview = preview
                focusPreview.text = preview
            }
            if (animateEntrance && !activity.reduced) {
                topQrBtn.animate().cancel()
                topQrBtn.scaleX = 0.94f
                topQrBtn.scaleY = 0.94f
                topQrBtn.animate()
                    .scaleX(1.05f)
                    .scaleY(1.05f)
                    .setDuration(210L)
                    .setInterpolator(FocusMotion.tvSpringCurve())
                    .start()
            }
            val prof = activeProfile
            if (prof != null && prof.selectedFocusedMs < 0.0) {
                prof.selectedFocusedMs =
                    round3((SystemClock.elapsedRealtimeNanos() - prof.enterNs) / 1e6)
                prof.focusedTag = "source-qr-console"
            }
        }

        fun focusContentFromTopToolbar(): Boolean {
            defaultFocusQrOnShow = false
            if (currentTab == TAB_LINES) {
                if (grpScroll.visibility == View.VISIBLE && groupPillButtons.isNotEmpty()) {
                    for (pill in groupPillButtons) {
                        if ("source-group:$activeGroup" == pill.tag) {
                            pill.requestFocus()
                            return true
                        }
                    }
                    groupPillButtons[0].requestFocus()
                    return true
                }
                if (siteAdapter.itemCount > 0) {
                    val pos = maxOf(0, sitesLm.findFirstVisibleItemPosition())
                    val vh = sitesRv.findViewHolderForAdapterPosition(pos)
                    if (vh is SourcePickerAdapters.SiteViewHolder) {
                        vh.card.requestFocus()
                        return true
                    }
                }
                btnManageSubs.requestFocus()
                return true
            }
            val enableAll = btnEnableAllSubs
            if (enableAll != null && enableAll.visibility == View.VISIBLE) {
                enableAll.requestFocus()
                return true
            }
            val sRv = subsRv
            val sLm = subsLm
            val sAdapter = subsAdapter
            if (sRv != null && sLm != null && sAdapter != null && sAdapter.itemCount > 0) {
                val pos = maxOf(0, sLm.findFirstVisibleItemPosition())
                val vh = sRv.findViewHolderForAdapterPosition(pos)
                if (vh is SourcePickerAdapters.SubscriptionViewHolder) {
                    vh.card.requestFocus()
                    return true
                }
            }
            btnManageSubs.requestFocus()
            return true
        }

        fun tryFocusPendingSiteCard(): Boolean {
            val pos = pendingFocusSitePos
            if (pos < 0 || currentTab != TAB_LINES) return false
            val h = sitesRv.findViewHolderForAdapterPosition(pos)
            if (h !is SourcePickerAdapters.SiteViewHolder) return false
            val ok = h.card.requestFocus()
            if (ok || h.card.hasFocus()) {
                pendingFocusSitePos = -1
                val prof = activeProfile
                if (prof != null && prof.selectedFocusedMs < 0.0) {
                    prof.selectedFocusedMs =
                        round3((SystemClock.elapsedRealtimeNanos() - prof.enterNs) / 1e6)
                    prof.focusedTag = h.card.tag?.toString() ?: ""
                }
                return true
            }
            return false
        }

        fun matches(
            a: MainActivity,
            pw: Int,
            mh: Int,
            cols: Int,
            fs: Float,
            isTv: Boolean
        ): Boolean =
            activity === a &&
                panelWidth == pw &&
                maxDialogH == mh &&
                columns == cols &&
                Math.abs(fontScale - fs) < 0.01f &&
                tv == isTv
    }

    @JvmStatic
    fun shouldDefaultFocusQrConsole(tv: Boolean): Boolean = tv

    @JvmStatic
    fun refreshVisibleShellInPlace(a: MainActivity): Boolean {
        val s = cachedPickerShell
        if (s == null || s.activity !== a || !s.dialog.isShowing) {
            return false
        }
        invalidatePickerCache()
        s.bindLinesTab.run()
        if (s.currentTab == TAB_SUBSCRIPTIONS) {
            s.reloadSubsTab.run()
        }
        return true
    }

    @JvmStatic
    fun clearCachedShell(a: MainActivity?) {
        val s = cachedPickerShell
        if (s != null && (a == null || s.activity === a)) {
            try {
                if (s.dialog.isShowing) s.dialog.dismiss()
            } catch (_: Throwable) {
            }
            cachedPickerShell = null
        }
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
        if (a == null || a.sourceDialog == null || !a.sourceDialog!!.isShowing) return
        val s = cachedPickerShell
        if (s != null && s.dialog === a.sourceDialog) {
            s.handingOff = true
        }
        a.sourceDialog!!.dismiss()
    }

    private fun showLegacySavedConfigs(a: MainActivity) {
        KinoSourcePickerDepotDialogs.showLegacySavedConfigs(a)
    }

    @JvmStatic
    fun showWarehouses(a: MainActivity) {
        KinoSourcePickerDepotDialogs.showWarehouses(a)
    }
}
