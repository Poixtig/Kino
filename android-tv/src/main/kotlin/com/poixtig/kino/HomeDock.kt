// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.compose.ComposeTopNavItem
import com.poixtig.kino.compose.KinoComposeTopNavHost
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Home navigation bar. TV defaults to a scroll-shrinking immersive top bar with permanent logo. */
internal class HomeDock(host: MainActivity) {

    internal class AdaptiveTopMetrics(
        @JvmField val fitScale: Float,
        @JvmField val sideMarginDp: Int,
        @JvmField val topMarginDp: Int,
        @JvmField val crossDp: Int,
        @JvmField val cellDp: Int,
        @JvmField val topSafeInsetDp: Int
    )

    /** A distinct press may wrap. A held key traverses the remaining items at a readable pace. */
    internal class HorizontalPress {
        private var started = -1L
        private var lastMove = 0L
        private var direction = 0

        fun target(index: Int, count: Int, left: Boolean, repeat: Int, downTime: Long, now: Long): Int {
            val step = if (left) -1 else 1
            if (repeat == 0) {
                started = downTime
                lastMove = now
                direction = step
                return wrapHorizontalIndex(index, count, left)
            }
            if (downTime != started || step != direction || now - lastMove < REPEAT_INTERVAL_MS) {
                return index
            }
            lastMove = now
            val next = index + step
            return if (next in 0 until count) next else index
        }

        companion object {
            private const val REPEAT_INTERVAL_MS = 200L
        }
    }

    @JvmField val a: MainActivity = host
    @JvmField val ownerRoot: FrameLayout? = host.root
    @JvmField val rail: LinearLayout
    internal var composeTopNavHost: KinoComposeTopNavHost? = null
    @JvmField var brandText: View? = null
    @JvmField var brandMark: ImageView? = null
    @JvmField var warehouseStatusView: TextView? = null
    @JvmField var edgeShade: View? = null
    @JvmField var edgeShadeCollapsed: Drawable? = null
    @JvmField var edgeShadeExpanded: Drawable? = null
    @JvmField var topScrim: View? = null
    @JvmField val items: Array<View>
    @JvmField val selection: GlassSelection?
    private val tvLens: DockLens?
    @JvmField val labels: Array<String>
    @JvmField val keys: Array<String>
    @JvmField val iconKinds: IntArray
    @JvmField val homeIndex: Int

    @JvmField val bottomMode: Boolean
    @JvmField val topMode: Boolean
    @JvmField val horizontal: Boolean
    @JvmField val tvLeft: Boolean
    @JvmField val tvTopLabeled: Boolean
    @JvmField val navigation = TvNavigation()
    @JvmField val horizontalPress = HorizontalPress()
    @JvmField var expanded = false
    private var lastScrollY = 0
    private var topFocused = false
    private var topCompactTarget = false
    private var topIdleHidden = true
    private var displayedTopProgress = 0f
    private val topIdleHideRunnable = Runnable {
        if (tvTopLabeled && !topFocused && !a.isFinishing && !a.isDestroyed) {
            topIdleHidden = true
            updateTopTargetState(lastScrollY, true)
        }
    }
    private var animatingTopTarget = -1f
    private var topTransitionAnimator: ValueAnimator? = null
    private var leftExpandAnimator: ValueAnimator? = null
    private var menuReturnRef: WeakReference<View>? = null
    @JvmField val navScale: Float
    @JvmField val fitScale: Float
    @JvmField val crossDp: Int
    @JvmField val mainDp: Int
    @JvmField val cellDp: Int
    @JvmField val sideMarginDp: Int
    @JvmField val topMarginDp: Int
    @JvmField val topSafeInsetDp: Int
    private var runtimeOverflowScale = 1f
    private var topTransitionStartCount = 0

    init {
        tvLeft = a.useLeftDock()
        bottomMode = !tvLeft && a.useBottomDock()
        topMode = !tvLeft && a.useTopDock()
        horizontal = bottomMode || topMode
        tvTopLabeled = topMode && a.isTvDevice()
        val tvNav = tvLeft || tvTopLabeled
        if (tvNav) {
            val custom = TvNavConfig.visibleModules(TvNavConfig.load(a))
            labels = Array(custom.size) { custom[it].label }
            keys = Array(custom.size) { custom[it].key }
            iconKinds = IntArray(custom.size) { custom[it].iconKind }
            var resolvedHome = 0
            for (i in custom.indices) {
                if ("nav-home" == custom[i].key) {
                    resolvedHome = i
                    break
                }
            }
            homeIndex = resolvedHome
        } else {
            labels = arrayOf("首页", "搜索", "直播", "收藏", "网盘", "设置")
            keys = arrayOf(
                "nav-home",
                "nav-search",
                "nav-live",
                "nav-favorites",
                "nav-accounts",
                "nav-settings"
            )
            iconKinds = intArrayOf(
                ICON_HOME,
                ICON_SEARCH,
                ICON_LIVE,
                ICON_FAVORITE,
                ICON_ACCOUNT,
                ICON_SETTINGS
            )
            homeIndex = 0
        }
        val itemViews = arrayOfNulls<View>(labels.size)
        navScale = Prefs.clampNavScale(a.prefs.getInt(Prefs.NAV_SCALE_PERCENT, 100)) / 100f
        val rawMainBase = if (tvTopLabeled) {
            630
        } else if (a.isTvDevice()) {
            if (horizontal) 374 else 368
        } else {
            if (horizontal) 342 else 338
        }
        val dm = a.resources.displayMetrics
        val density = max(0.5f, dm.density)
        val fontScale = a.resources.configuration?.fontScale ?: 1f
        if (tvTopLabeled) {
            val m = computeAdaptiveTopMetrics(
                a.windowWidth(),
                a.windowHeight(),
                density,
                fontScale,
                navScale,
                itemViews.size
            )
            fitScale = m.fitScale
            sideMarginDp = m.sideMarginDp
            topMarginDp = m.topMarginDp
            crossDp = m.crossDp
            cellDp = m.cellDp
            topSafeInsetDp = m.topSafeInsetDp
            mainDp = (rawMainBase * fitScale).roundToInt()
        } else {
            val windowMainDp = max(
                260,
                ((if (horizontal) a.windowWidth() else a.windowHeight()) / density).roundToInt() - 32
            )
            fitScale = if (tvLeft) {
                TvRailMetrics.fit(
                    navScale,
                    max(1, a.windowHeight() - a.dp(32f)),
                    density,
                    itemViews.size
                )
            } else if ((rawMainBase * navScale).roundToInt() > windowMainDp) {
                min(navScale, windowMainDp / rawMainBase.toFloat())
            } else {
                navScale
            }
            sideMarginDp = if (a.isTvDevice()) 44 else 18
            topMarginDp = 16
            cellDp = ((if (tvLeft) 36 else if (a.isTvDevice()) 42 else 38) * fitScale).roundToInt()
            crossDp = ((if (tvLeft) 46 else if (a.isTvDevice()) 56 else 50) * fitScale).roundToInt()
            topSafeInsetDp = if (topMode) crossDp + 34 else 24
            mainDp = (rawMainBase * fitScale).roundToInt()
        }
        rail = object : LinearLayout(a) {
            override fun dispatchDraw(canvas: Canvas) {
                if (tvLens != null) tvLens.draw(canvas)
                else selection?.draw(canvas)
                super.dispatchDraw(canvas)
            }

            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                if (tvTopLabeled) {
                    pivotX = width.toFloat()
                    pivotY = 0f
                    reconcileTopOverflow()
                }
                if (tvLens != null) tvLens.refresh()
                else selection?.refresh()
            }
        }
        rail.orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        if (tvLeft || tvTopLabeled) {
            selection = null
            tvLens = DockLens(a, rail, (if (tvTopLabeled) 999f else 11f) * fitScale)
        } else {
            selection = GlassSelection(a, rail, 10.5f * fitScale, true, false)
            tvLens = null
        }
        rail.tag = "home-dock"
        rail.gravity = Gravity.CENTER
        rail.clipChildren = false
        rail.clipToPadding = false
        val padH = a.dp(((if (tvTopLabeled) 4 else if (horizontal) 10 else 5) * fitScale).roundToInt().toFloat())
        val padV = a.dp(((if (tvTopLabeled) 4 else if (horizontal) 6 else 8) * fitScale).roundToInt().toFloat())
        rail.setPadding(padH, padV, padH, padV)
        if (tvTopLabeled) {
            val scrim = object : View(a) {
                override fun hasOverlappingRendering(): Boolean = false
            }
            scrim.tag = "home-top-scrim"
            scrim.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val scrimBg = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    0xE808090D.toInt(),
                    0xB808090D.toInt(),
                    0x7408090D,
                    0x2C08090D,
                    0x0008090D
                )
            )
            scrim.background = scrimBg
            scrim.alpha = computeTopScrimAlpha(0f)
            topScrim = scrim
            a.root?.addView(
                scrim,
                FrameLayout.LayoutParams(-1, a.dp(max(108, topSafeInsetDp + 52).toFloat()), Gravity.TOP)
            )

            // Apple tvOS centered floating obsidian-glass capsule around top nav items.
            rail.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(999f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
            rail.setPadding(a.dp(8f), a.dp(2f), a.dp(8f), a.dp(2f))
        } else if (tvLeft) {
            val theme = TvTheme(
                navScale,
                1f,
                a.reduced,
                a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
            )
            edgeShadeCollapsed = TvSurface.navigationEdge(theme, false)
            edgeShadeExpanded = TvSurface.navigationEdge(theme, true)
            val shade = View(a)
            shade.tag = "home-navigation-edge"
            shade.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            shade.background = edgeShadeCollapsed
            edgeShade = shade
            a.root?.addView(
                shade,
                FrameLayout.LayoutParams(a.dp((crossDp + 24).toFloat()), -1, Gravity.LEFT or Gravity.TOP)
            )
            rail.background = null
        } else if (a.isTvDevice()) {
            rail.background = TvGlassTier.createLiquidCapsule(
                a,
                a.dp((25f * fitScale).roundToInt().toFloat()).toFloat(),
                TvGlassTier.currentTier(a),
                true
            )
        } else {
            a.glass(rail, (25f * fitScale).roundToInt().toFloat())
        }
        rail.elevation = if (a.isTvDevice()) 0f else a.dp(6f).toFloat()
        val size = when {
            tvTopLabeled -> FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                a.dp(crossDp.toFloat()),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
            horizontal -> FrameLayout.LayoutParams(
                a.dp(mainDp.toFloat()),
                a.dp(crossDp.toFloat()),
                (if (topMode) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
            )
            else -> FrameLayout.LayoutParams(
                a.dp(crossDp.toFloat()),
                a.windowHeight() - a.dp(32f),
                Gravity.LEFT or Gravity.TOP
            )
        }
        when {
            bottomMode -> size.bottomMargin = a.dp(14f)
            tvTopLabeled -> size.topMargin = a.dp(topMarginDp.toFloat())
            topMode -> size.topMargin = a.dp(topMarginDp.toFloat())
            else -> {
                size.leftMargin = a.dp(if (tvLeft) 8f else 12f)
                size.topMargin = a.dp(topMarginDp.toFloat())
            }
        }
        a.root?.addView(rail, size)
        if (topMode && !tvTopLabeled) {
            val scroller = a.scroll
            val viewport = scroller?.layoutParams as? FrameLayout.LayoutParams
            if (viewport != null) {
                viewport.topMargin = a.dp((crossDp + 34).toFloat())
                scroller.layoutParams = viewport
            }
        }
        if (tvLeft) {
            rail.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))
        }
        val homeAction = Runnable {
            if (a.scroll != null) a.smoothHomeScroll(0)
            val rootView = a.root ?: return@Runnable
            var target: View? = rootView.findViewWithTag("home-curated-hero-play")
            if (target == null || !target.isShown) target = rootView.findViewWithTag("home-history:0")
            if (target == null || !target.isShown) target = rootView.findViewWithTag("home-tab:0")
            if (target == null || !target.isShown) target = rootView.findViewWithTag("source-switcher")
            if (target == null || !target.isShown) target = rootView.findViewWithTag("primary")
            target?.requestFocus()
        }
        val searchAction = Runnable { a.globalSearchDialog() }
        val sourcesAction = Runnable { handleSourceNav() }
        val historyAction = Runnable { a.open(MainActivity.Screen { a.historyPage() }, true) }
        val liveAction = Runnable { a.open(MainActivity.Screen { a.liveSources() }, true) }
        val favoriteAction = Runnable {
            a.open(
                MainActivity.Screen(
                    if (tvNav) Runnable { a.minePage() } else Runnable { FavoritesScreen(a).show() }
                ),
                true
            )
        }
        var resolvedAccountIdx = -1
        for (i in keys.indices) {
            if ("nav-accounts" == keys[i]) {
                resolvedAccountIdx = i
                break
            }
        }
        val accountIndex = resolvedAccountIdx
        val settingsAction = Runnable { a.open(MainActivity.Screen { a.settings() }, true) }

        val actions = Array(keys.size) { i ->
            when (keys[i]) {
                "nav-home" -> homeAction
                "nav-sources" -> sourcesAction
                "nav-search" -> searchAction
                "nav-history" -> historyAction
                "nav-live" -> liveAction
                "nav-favorites" -> favoriteAction
                "nav-accounts" -> Runnable {
                    AccountPanel.show(
                        a,
                        if (accountIndex in items.indices) items[accountIndex] else null
                    )
                }
                "nav-settings" -> settingsAction
                else -> homeAction
            }
        }
        for (i in itemViews.indices) {
            val isHomeSlot = (i == homeIndex)
            if (tvTopLabeled) {
                val pillItem = a.row()
                pillItem.tag = keys[i]
                pillItem.id = View.generateViewId()
                pillItem.contentDescription = labels[i]
                pillItem.gravity = Gravity.CENTER
                UiCompat.setDefaultFocusHighlightEnabled(pillItem, false)
                pillItem.isFocusable = true
                pillItem.isFocusableInTouchMode = true
                pillItem.isClickable = true
                pillItem.isSelected = isHomeSlot
                pillItem.setPadding(
                    a.dp((11f * fitScale).roundToInt().toFloat()),
                    0,
                    a.dp((11.5f * fitScale).roundToInt().toFloat()),
                    0
                )
                a.pressFeedback(pillItem)

                val glyph = Icon(i, iconKinds[i])
                glyph.isFocusable = false
                glyph.isClickable = false
                val glyphSide = a.dp((15f * fitScale).roundToInt().toFloat())
                val gLp = LinearLayout.LayoutParams(glyphSide, glyphSide)
                gLp.rightMargin = a.dp((4f * fitScale).roundToInt().toFloat())
                glyph.alpha = if (isHomeSlot) 1f else 0.72f
                pillItem.addView(glyph, gLp)

                val lbl = a.text(
                    labels[i],
                    12.8f * fitScale,
                    if (isHomeSlot) MainActivity.WHITE else 0xbcececef.toInt()
                )
                lbl.setTextSize(TypedValue.COMPLEX_UNIT_PX, a.dp(12.8f * fitScale).toFloat())
                lbl.setTypeface(null, Typeface.BOLD)
                lbl.isSingleLine = true
                lbl.includeFontPadding = false
                pillItem.addView(lbl)

                itemViews[i] = pillItem
                val cell = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    a.dp(cellDp.toFloat())
                )
                val cellGap = a.dp(max(1, (2f * fitScale).roundToInt()).toFloat())
                cell.leftMargin = cellGap
                cell.rightMargin = cellGap
                rail.addView(pillItem, cell)
                pillItem.setOnClickListener { actions[i].run() }
                val pillSpring = FocusMotion.bindCustomSpring(a, pillItem, 1.05f) { p ->
                    val base = if (pillItem.isSelected) MainActivity.WHITE else 0xbcececef.toInt()
                    val next = FocusMotion.lerpColor(base, MainActivity.WHITE, p)
                    if (lbl.currentTextColor != next) lbl.setTextColor(next)
                    glyph.alpha = if (pillItem.isSelected) 1f else (0.72f + 0.28f * p)
                    glyph.invalidate()
                }
                pillItem.setOnFocusChangeListener { _, focused ->
                    pillSpring.setFocused(focused)
                    if (focused) selectLens(pillItem)
                    updateTopFocusBoost(contains(a.currentFocus))
                }
                continue
            }
            val icon = Icon(i, iconKinds[i])
            itemViews[i] = icon
            icon.tag = keys[i]
            icon.id = View.generateViewId()
            icon.contentDescription = labels[i]
            UiCompat.setDefaultFocusHighlightEnabled(icon, false)
            icon.isFocusable = true
            icon.isFocusableInTouchMode = true
            icon.isClickable = true
            icon.isSelected = isHomeSlot
            a.pressFeedback(icon)
            val cellGap = a.dp(max(3, (4f * fitScale).roundToInt()).toFloat())
            val cell = LinearLayout.LayoutParams(a.dp(cellDp.toFloat()), a.dp(cellDp.toFloat()))
            if (horizontal) {
                cell.leftMargin = cellGap
                cell.rightMargin = cellGap
            } else {
                cell.topMargin = cellGap
                cell.bottomMargin = cellGap
            }
            rail.addView(icon, cell)
            icon.setOnClickListener { actions[i].run() }
            val iconSpring = if (a.isTvDevice()) {
                null
            } else {
                FocusMotion.bindCustomSpring(a, icon, 1.05f) { _ -> icon.invalidate() }
            }
            icon.setOnFocusChangeListener { _, focused ->
                iconSpring?.setFocused(focused)
                if (focused) selectLens(icon)
            }
        }
        items = itemViews.filterNotNull().toTypedArray()
        if (tvLeft) {
            rail.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))
            addLeftWarehouseStatus()
        }
        for (i in items.indices) {
            if (horizontal) {
                items[i].nextFocusLeftId = items[wrapHorizontalIndex(i, items.size, true)].id
                items[i].nextFocusRightId = items[wrapHorizontalIndex(i, items.size, false)].id
            } else {
                items[i].nextFocusUpId = items[max(0, i - 1)].id
                items[i].nextFocusDownId = items[min(items.size - 1, i + 1)].id
                if (tvLeft) items[i].nextFocusLeftId = items[i].id
                else items[i].nextFocusRightId = items[i].id
            }
        }
        val dockFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { oldFocus, newFocus ->
            // Ignore focus moves while Home is occluded behind a retained TV stage page
            if (a.homeDock !== this@HomeDock) return@OnGlobalFocusChangeListener
            if (newFocus != null && !isDescendantOfOwnerRoot(newFocus)) return@OnGlobalFocusChangeListener
            val inDock = contains(newFocus)
            val currentScreen = a.current
            val oldTag = oldFocus?.tag as? String
            if (inDock &&
                oldFocus != null &&
                !contains(oldFocus) &&
                oldTag != null &&
                currentScreen != null
            ) {
                currentScreen.homeReturnFocus = oldTag
                navigation.remember(oldFocus)
            }
            if (tvLeft) setExpanded(inDock)
            if (tvTopLabeled && contains(oldFocus) != inDock) {
                updateTopFocusBoost(inDock)
            }
            if (newFocus != null &&
                !inDock &&
                contains(oldFocus) &&
                isDescendantOfOwnerRoot(newFocus)
            ) {
                selectLens(items[homeIndex])
            }
        }
        rail.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                val hostView: View = ownerRoot ?: v
                val vto = hostView.viewTreeObserver
                if (vto != null && vto.isAlive) {
                    vto.removeOnGlobalFocusChangeListener(dockFocusListener)
                    vto.addOnGlobalFocusChangeListener(dockFocusListener)
                }
            }

            override fun onViewDetachedFromWindow(v: View) {
                cancelTopTransition()
                a.ui.removeCallbacks(topIdleHideRunnable)
                composeTopNavHost?.detach()
                leftExpandAnimator?.cancel()
                leftExpandAnimator = null
                rail.animate().cancel()
                edgeShade?.animate()?.cancel()
                brandText?.animate()?.cancel()
                val hostView: View = ownerRoot ?: v
                val vto = hostView.viewTreeObserver
                if (vto != null && vto.isAlive) {
                    vto.removeOnGlobalFocusChangeListener(dockFocusListener)
                }
            }
        })
        if (rail.isAttachedToWindow && ownerRoot != null) {
            try {
                val initVto = ownerRoot.viewTreeObserver
                if (initVto != null && initVto.isAlive) {
                    initVto.removeOnGlobalFocusChangeListener(dockFocusListener)
                    initVto.addOnGlobalFocusChangeListener(dockFocusListener)
                }
            } catch (_: Throwable) {
            }
        }
        selectLens(items[homeIndex])
        if (tvTopLabeled) {
            val rootHost = a.root
            if (rootHost != null) {
                val navItems = ArrayList<ComposeTopNavItem>(keys.size)
                for (i in keys.indices) {
                    val act = actions[i]
                    navItems.add(
                        ComposeTopNavItem(
                            key = keys[i],
                            label = labels[i],
                            iconKind = iconKinds[i],
                            onClick = { act.run() },
                        ),
                    )
                }
                val hostBar = KinoComposeTopNavHost(
                    activity = a,
                    root = rootHost,
                    items = navItems,
                    homeIndex = homeIndex,
                    fitScale = fitScale,
                    topMarginDp = topMarginDp,
                    topSafeInsetDp = topSafeInsetDp,
                    onReturnToContent = { returnToContent() },
                )
                if (hostBar.mount() != null) {
                    composeTopNavHost = hostBar
                    rail.visibility = View.GONE
                    rail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    topScrim?.visibility = View.GONE
                } else {
                    scheduleTopIdleHide()
                }
            } else {
                scheduleTopIdleHide()
            }
        }
    }

    private fun isComposeTopNavMounted(): Boolean =
        composeTopNavHost?.isMounted() == true

    private fun scheduleTopIdleHide() {
        if (!tvTopLabeled) return
        if (isComposeTopNavMounted()) {
            rail.visibility = View.GONE
            topScrim?.visibility = View.GONE
            return
        }
        a.ui.removeCallbacks(topIdleHideRunnable)
        if (!topFocused) {
            a.ui.postDelayed(topIdleHideRunnable, 3500L)
        }
    }

    private fun revealTopBarNow() {
        if (!tvTopLabeled) return
        rail.visibility = View.GONE
        rail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        topScrim?.visibility = View.GONE
        composeTopNavHost?.revealAndFocus(homeIndex)
    }

    fun topSafeInsetPx(): Int {
        if (tvTopLabeled) return a.dp(topSafeInsetDp.toFloat())
        if (topMode) return a.dp((crossDp + 34).toFloat())
        return a.dp(24f)
    }

    fun topOverlayInsetDp(): Int = topSafeInsetDp

    fun leftSafeInsetPx(): Int {
        if (tvLeft) return a.dp(max(64, crossDp + 18).toFloat())
        return a.dp(sideMarginDp.toFloat())
    }

    fun contentLeftInsetPx(): Int = leftSafeInsetPx()

    fun rightSafeInsetPx(): Int = a.dp(sideMarginDp.toFloat())

    fun handleSourceNav() {
        a.chooseOrImport()
    }

    fun revealTopBarFromUp() {
        if (!tvTopLabeled) return
        val composeBar = composeTopNavHost
        if (composeBar != null && composeBar.isMounted()) {
            composeBar.revealAndFocus(homeIndex)
            return
        }
        if (items.isEmpty()) return
        revealTopBarNow()
        val targetIdx = max(0, min(homeIndex, items.size - 1))
        items[targetIdx].requestFocus()
        updateTopFocusBoost(true)
    }

    private fun selectLens(v: View) {
        if (tvLens != null) tvLens.select(v)
        else selection?.select(v)
    }

    private fun snapLens() {
        if (tvLens != null) tvLens.snapToTarget()
        else selection?.snapToTarget()
    }

    private fun isDescendantOfOwnerRoot(view: View?): Boolean {
        if (view == null || ownerRoot == null) return false
        if (view === ownerRoot) return true
        var p: ViewParent? = view.parent
        while (p != null) {
            if (p === ownerRoot) return true
            p = p.parent
        }
        return false
    }

    private fun reconcileTopOverflow() {
        // Centered floating top rail uses no separate left brand pill.
    }

    private fun updateTopFocusBoost(focused: Boolean) {
        if (!tvTopLabeled || topFocused == focused) return
        topFocused = focused
        if (focused) {
            revealTopBarNow()
        } else {
            scheduleTopIdleHide()
        }
        rail.background = null
        applyTopGeometry(displayedTopProgress)
        rail.invalidate()
        updateTopTargetState(lastScrollY, true)
    }

    fun onScrollY(scrollY: Int) {
        if (!tvTopLabeled) return
        lastScrollY = max(0, scrollY)
        val composeBar = composeTopNavHost
        if (composeBar != null && composeBar.isMounted()) {
            val compact = resolveTopCompactTarget(
                topCompactTarget,
                lastScrollY,
                a.dp(TOP_COLLAPSE_THRESHOLD_DP.toFloat()),
                a.dp(TOP_EXPAND_THRESHOLD_DP.toFloat()),
                false,
            )
            topCompactTarget = compact
            composeBar.onScrollCompact(compact)
            return
        }
        updateTopTargetState(lastScrollY, true)
    }

    fun syncScrollYImmediate(scrollY: Int) {
        syncScrollYImmediate(scrollY, true)
    }

    fun resetScrollYImmediate(scrollY: Int) {
        syncScrollYImmediate(scrollY, false)
    }

    fun syncScrollYImmediate(scrollY: Int, preservePreviousTarget: Boolean) {
        if (!tvTopLabeled) return
        lastScrollY = max(0, scrollY)
        topCompactTarget = resolveTopCompactTarget(
            preservePreviousTarget && topCompactTarget,
            lastScrollY,
            a.dp(TOP_COLLAPSE_THRESHOLD_DP.toFloat()),
            a.dp(TOP_EXPAND_THRESHOLD_DP.toFloat()),
            topFocused
        )
        val composeBar = composeTopNavHost
        if (composeBar != null && composeBar.isMounted()) {
            displayedTopProgress = if (topCompactTarget) 1f else 0f
            composeBar.onScrollCompact(topCompactTarget)
            return
        }
        cancelTopTransition()
        displayedTopProgress = if (topCompactTarget) 1f else 0f
        applyTopGeometry(displayedTopProgress)
    }

    fun currentTopProgress(): Float = displayedTopProgress

    fun isTopCompactTarget(): Boolean = topCompactTarget

    fun topAnimatorStartCount(): Int = topTransitionStartCount

    private fun cancelTopTransition() {
        val old = topTransitionAnimator
        topTransitionAnimator = null
        animatingTopTarget = -1f
        old?.cancel()
    }

    private fun isSystemAnimationDisabled(): Boolean {
        if (a.reduced) return true
        return try {
            val scale = Settings.Global.getFloat(
                a.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
            scale <= 0f
        } catch (_: Throwable) {
            false
        }
    }

    private fun updateTopTargetState(scrollY: Int, allowAnimate: Boolean) {
        if (isComposeTopNavMounted()) {
            rail.visibility = View.GONE
            rail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            topScrim?.visibility = View.GONE
            return
        }
        val scrollCompact = resolveTopCompactTarget(
            topCompactTarget,
            scrollY,
            a.dp(TOP_COLLAPSE_THRESHOLD_DP.toFloat()),
            a.dp(TOP_EXPAND_THRESHOLD_DP.toFloat()),
            topFocused
        )
        val nextCompact = if (topFocused) false else (scrollCompact || topIdleHidden)
        topCompactTarget = nextCompact
        val target = if (nextCompact) 1f else 0f
        if (abs(displayedTopProgress - target) < 0.001f) {
            cancelTopTransition()
            displayedTopProgress = target
            applyTopGeometry(displayedTopProgress)
            return
        }
        val runningAnim = topTransitionAnimator
        if (runningAnim != null && runningAnim.isRunning && abs(animatingTopTarget - target) < 0.001f) {
            return
        }
        cancelTopTransition()
        val instant = !allowAnimate || isSystemAnimationDisabled()
        val durationMs = computeLinearTransitionDurationMs(
            displayedTopProgress,
            target,
            TOP_TRANSITION_DURATION_MS,
            instant
        )
        if (durationMs <= 0L) {
            displayedTopProgress = target
            applyTopGeometry(displayedTopProgress)
            return
        }
        animatingTopTarget = target
        val anim = ValueAnimator.ofFloat(displayedTopProgress, target)
        anim.duration = durationMs
        anim.interpolator = topLinear()
        anim.addUpdateListener { animation ->
            if (topTransitionAnimator !== anim) return@addUpdateListener
            displayedTopProgress = animation.animatedValue as Float
            applyTopGeometry(displayedTopProgress)
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (topTransitionAnimator === anim) {
                    topTransitionAnimator = null
                    animatingTopTarget = -1f
                    displayedTopProgress = target
                    applyTopGeometry(displayedTopProgress)
                }
            }
        })
        topTransitionAnimator = anim
        topTransitionStartCount++
        anim.start()
    }

    private fun applyTopGeometry(progress: Float) {
        val p = max(0f, min(1f, progress))
        val targetScale = computeTopScale(p, runtimeOverflowScale)
        val targetTy = -a.dp(16f) * p
        val fade = if (topFocused) 1f else max(0f, 1f - p)
        val railAlpha = fade
        val scrimAlpha = if (topFocused) {
            max(0.46f, computeTopScrimAlpha(0f))
        } else {
            computeTopScrimAlpha(p) * fade
        }

        if (isComposeTopNavMounted()) {
            rail.visibility = View.GONE
            rail.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            topScrim?.visibility = View.GONE
            return
        }

        val scrim = topScrim
        if (scrim != null && abs(scrim.alpha - scrimAlpha) > 0.001f) {
            scrim.alpha = scrimAlpha
        }
        if (abs(rail.scaleX - targetScale) > 0.001f) rail.scaleX = targetScale
        if (abs(rail.scaleY - targetScale) > 0.001f) rail.scaleY = targetScale
        if (abs(rail.translationY - targetTy) > 0.01f) rail.translationY = targetTy
        if (abs(rail.alpha - railAlpha) > 0.001f) rail.alpha = railAlpha
        if (tvTopLabeled) {
            val hidden = !topFocused && railAlpha <= 0.02f
            val desiredDesc = if (hidden) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
            if (rail.descendantFocusability != desiredDesc) {
                rail.descendantFocusability = desiredDesc
            }
            val desiredVis = if (hidden) View.INVISIBLE else View.VISIBLE
            if (rail.visibility != desiredVis) {
                rail.visibility = desiredVis
            }
            if (scrim != null && scrim.visibility != desiredVis) {
                scrim.visibility = desiredVis
            }
        }
    }

    fun focusFromMenuKey() {
        if (!topMode) return
        val composeBar = composeTopNavHost
        if (composeBar != null && composeBar.isMounted()) {
            if (contains(a.currentFocus)) {
                returnToContent()
            } else {
                composeBar.revealAndFocus(homeIndex)
            }
            return
        }
        if (items.isEmpty()) return
        val current = a.currentFocus
        if (contains(current)) {
            returnToContent()
            return
        }
        if (current != null && !contains(current)) {
            menuReturnRef = WeakReference(current)
            navigation.remember(current)
            val currentTag = current.tag as? String
            if (currentTag != null) {
                a.current?.homeReturnFocus = currentTag
            }
        }
        revealTopBarNow()
        items[homeIndex].requestFocus()
        updateTopFocusBoost(true)
    }

    fun setExpanded(value: Boolean) {
        if (!tvLeft || expanded == value) return
        expanded = value
        leftExpandAnimator?.cancel()
        leftExpandAnimator = null
        val railLp = rail.layoutParams as FrameLayout.LayoutParams
        val targetRailW = a.dp((if (value) (176f * fitScale).roundToInt() else crossDp).toFloat())
        val shade = edgeShade
        val shadeLp = shade?.layoutParams as? FrameLayout.LayoutParams
        val startShadeW = shadeLp?.width ?: 0
        val targetShadeW = a.dp((if (value) (252f * fitScale).roundToInt() else crossDp + 24).toFloat())
        if (shade != null) {
            shade.background = if (value) edgeShadeExpanded else edgeShadeCollapsed
        }
        brandText?.let {
            it.visibility = if (value) View.VISIBLE else View.INVISIBLE
            it.alpha = if (value) 0f else 1f
        }
        brandMark?.let {
            it.visibility = if (value) View.INVISIBLE else View.VISIBLE
            it.alpha = if (value) 0f else 1f
        }
        warehouseStatusView?.visibility = View.GONE
        val itemW = if (value) ViewGroup.LayoutParams.MATCH_PARENT else a.dp(cellDp.toFloat())
        for (item in items) {
            val lp = item.layoutParams as LinearLayout.LayoutParams
            if (lp.width != itemW) {
                lp.width = itemW
                item.layoutParams = lp
            }
            item.invalidate()
        }
        rail.animate().cancel()
        shade?.animate()?.cancel()
        brandText?.animate()?.cancel()

        if (railLp.width != targetRailW) {
            railLp.width = targetRailW
            rail.layoutParams = railLp
        }
        if (shade != null && shadeLp != null && shadeLp.width != targetShadeW) {
            shadeLp.width = targetShadeW
            shade.layoutParams = shadeLp
        }
        if (isSystemAnimationDisabled() || a.reduced || FocusMotion.isRapidKeyRepeatActive()) {
            rail.translationX = 0f
            if (shade != null) {
                shade.scaleX = 1f
                shade.alpha = 1f
            }
            brandText?.alpha = if (value) 1f else 0f
            snapLens()
            return
        }
        val curve = FocusMotion.tvSpringCurve()
        rail.translationX = if (value) -a.dp(8f).toFloat() else a.dp(6f).toFloat()
        rail.animate().translationX(0f).setDuration(140L).setInterpolator(curve).start()
        if (shade != null) {
            val startRatio = if (targetShadeW > 0) {
                max(0.25f, min(2.5f, startShadeW.toFloat() / targetShadeW))
            } else {
                1f
            }
            shade.pivotX = 0f
            shade.scaleX = startRatio
            shade.alpha = if (value) 0.72f else 1f
            shade.animate().scaleX(1f).alpha(1f).setDuration(140L).setInterpolator(curve).start()
        }
        if (value) {
            brandText?.animate()?.alpha(1f)?.setDuration(130L)?.setInterpolator(curve)?.start()
        }
        snapLens()
    }

    private fun buildLeftWarehouseStatus(): String {
        if (a.privateMode) return "当前 · 隐私空间"
        val cfg = a.config
        if (cfg?.warehouse != null && cfg.warehouse.trim().isNotEmpty()) {
            return "当前仓 · ${cfg.warehouse.trim()}"
        }
        if (cfg?.sites != null && cfg.sites.isNotEmpty()) {
            return "默认线路 · ${cfg.sites[0].name}"
        }
        return "待配置片源"
    }

    private fun addLeftWarehouseStatus() {
        val status = a.text(buildLeftWarehouseStatus(), 11.5f * fitScale, 0xa8e3e3e6.toInt())
        status.tag = "home-dock-warehouse"
        status.isFocusable = false
        status.isClickable = false
        status.isSingleLine = true
        status.ellipsize = TextUtils.TruncateAt.END
        status.setPadding(
            a.dp((8f * fitScale).roundToInt().toFloat()),
            a.dp((6f * fitScale).roundToInt().toFloat()),
            a.dp((8f * fitScale).roundToInt().toFloat()),
            a.dp((4f * fitScale).roundToInt().toFloat())
        )
        status.visibility = View.GONE
        warehouseStatusView = status
        rail.addView(status, LinearLayout.LayoutParams(-1, -2))
    }

    fun hasFocus(): Boolean = contains(a.currentFocus)

    fun contains(view: View?): Boolean {
        if (composeTopNavHost?.contains(view) == true) return true
        for (item in items) if (item === view) return true
        return false
    }

    fun leftEdge(view: View?, library: Boolean) {
        if (view != null && tvLeft) view.nextFocusLeftId = items[0].id
    }

    fun key(event: KeyEvent?): Boolean {
        if (event == null) return false
        // When Jetpack Compose top nav bar is mounted, let Compose's onPreviewKeyEvent handle
        // horizontal/down/back/confirm keys directly instead of routing to the hidden legacy rail.
        if (isComposeTopNavMounted()) return false
        val focused = a.currentFocus
        if (!contains(focused)) return false
        val key = event.keyCode
        if ((tvLeft || topMode) && key == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) returnToContent()
            return true
        }
        if (horizontal && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                var index = 0
                while (index < items.size - 1 && items[index] !== focused) index++
                val next = horizontalPress.target(
                    index,
                    items.size,
                    key == KeyEvent.KEYCODE_DPAD_LEFT,
                    event.repeatCount,
                    event.downTime,
                    SystemClock.uptimeMillis()
                )
                if (next != index) items[next].requestFocus()
            }
            return true
        }
        val exit = when {
            topMode -> KeyEvent.KEYCODE_DPAD_DOWN
            bottomMode -> KeyEvent.KEYCODE_DPAD_UP
            tvLeft -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> KeyEvent.KEYCODE_DPAD_LEFT
        }
        if (key == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                returnToContent()
            }
            return true
        }
        if (key != exit) {
            return horizontal && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            returnToContent()
        }
        return true
    }

    fun returnToContent() {
        composeTopNavHost?.onLeftDock()
        val retainedHome = a.current?.retainedHome
        if (retainedHome != null && retainedHome.composeBridge.isMounted()) {
            menuReturnRef = null
            retainedHome.composeBridge.requestFocusOnResume()
            if (composeTopNavHost == null) scheduleTopIdleHide()
            return
        }
        var target: View? = menuReturnRef?.get()
        menuReturnRef = null
        val rootView = a.root
        if (target == null ||
            !target.isAttachedToWindow ||
            !target.isShown ||
            !target.isFocusable ||
            !target.isEnabled
        ) {
            val retTag = a.current?.homeReturnFocus
            target = if (retTag == null) null else rootView?.findViewWithTag(retTag)
        }
        if (target == null ||
            !target.isAttachedToWindow ||
            !target.isShown ||
            !target.isFocusable ||
            !target.isEnabled
        ) {
            var fallback: View? = rootView?.findViewWithTag("home-curated-hero-play")
            if (fallback == null || !fallback.isShown) fallback = rootView?.findViewWithTag("home-history:0")
            if (fallback == null || !fallback.isShown) fallback = rootView?.findViewWithTag("home-tab:0")
            if (fallback == null || !fallback.isShown) fallback = rootView?.findViewWithTag("source-switcher")
            target = navigation.restore(rootView, fallback)
        }
        if (target == null) target = rootView?.findViewWithTag("primary")
        if (target != null && target.isShown && target.isFocusable) {
            val scroller = a.scroll
            if (topMode && scroller is TvScrollView && isInViewport(scroller, target)) {
                scroller.suppressNextReveal = true
            }
            target.requestFocus()
        }
    }

    internal inner class Icon(
        @JvmField val itemIndex: Int,
        @JvmField val kind: Int
    ) : View(a) {
        @JvmField val p = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val path = Path()
        @JvmField val box = RectF()
        @JvmField val labelTypeface: Typeface = Typeface.DEFAULT
        private val rowsYBuf = FloatArray(3)
        private val knobsXBuf = FloatArray(3)

        fun snap(value: Float, strokePx: Int): Float {
            return if ((strokePx and 1) == 0) value.roundToInt().toFloat() else floor(value.toDouble()).toFloat() + 0.5f
        }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val size = if (tvTopLabeled) {
                min(w, h) * 0.86f
            } else {
                a.dp((if (a.isTvDevice()) 25f else 22f) * fitScale).toFloat()
            }
            val r = size * 0.5f
            val cx = if (tvLeft && expanded) {
                a.dp(cellDp / 2f).toFloat()
            } else {
                w * 0.5f + (if (!horizontal && isSelected) a.dp(1f).toFloat() else 0f)
            }
            val cy = h * 0.5f - (if (!tvTopLabeled && horizontal && isSelected) a.dp(1.2f).toFloat() else 0f)
            val strokePx = max(
                2,
                a.dp((if (tvTopLabeled) 1.65f else if (a.isTvDevice()) 2.0f else 1.75f) * fitScale)
            )
            val fg = if (hasFocus()) MainActivity.WHITE else 0xfff2f2f5.toInt()
            p.reset()
            p.isAntiAlias = true
            p.color = fg
            p.style = Paint.Style.STROKE
            p.strokeWidth = strokePx.toFloat()
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND

            when (kind) {
                0 -> {
                    path.reset()
                    val roofY = snap(cy - r * 0.06f, strokePx)
                    val peakY = snap(cy - r * 0.84f, strokePx)
                    path.moveTo(cx - r * 0.88f, roofY)
                    path.lineTo(cx, peakY)
                    path.lineTo(cx + r * 0.88f, roofY)
                    c.drawPath(path, p)

                    path.reset()
                    val leftX = snap(cx - r * 0.58f, strokePx)
                    val rightX = snap(cx + r * 0.58f, strokePx)
                    val wallTop = snap(cy - r * 0.12f, strokePx)
                    val bottomY = snap(cy + r * 0.80f, strokePx)
                    val doorLeft = snap(cx - r * 0.18f, strokePx)
                    val doorRight = snap(cx + r * 0.18f, strokePx)
                    val doorTop = snap(cy + r * 0.26f, strokePx)
                    path.moveTo(leftX, wallTop)
                    path.lineTo(leftX, bottomY)
                    path.lineTo(doorLeft, bottomY)
                    path.lineTo(doorLeft, doorTop)
                    path.lineTo(doorRight, doorTop)
                    path.lineTo(doorRight, bottomY)
                    path.lineTo(rightX, bottomY)
                    path.lineTo(rightX, wallTop)
                    c.drawPath(path, p)
                }
                1 -> {
                    val lx = cx - r * 0.14f
                    val ly = cy - r * 0.14f
                    val lensR = r * 0.55f
                    c.drawCircle(lx, ly, lensR, p)
                    val start = lensR * 0.72f
                    c.drawLine(lx + start, ly + start, cx + r * 0.80f, cy + r * 0.80f, p)
                }
                2 -> {
                    val left = snap(cx - r * 0.84f, strokePx)
                    val top = snap(cy - r * 0.72f, strokePx)
                    val right = snap(cx + r * 0.84f, strokePx)
                    val bottom = snap(cy + r * 0.42f, strokePx)
                    box.set(left, top, right, bottom)
                    val corner = r * 0.22f
                    c.drawRoundRect(box, corner, corner, p)
                    val stemX = snap(cx, strokePx)
                    val standY = snap(cy + r * 0.80f, strokePx)
                    c.drawLine(stemX, bottom, stemX, standY, p)
                    c.drawLine(snap(cx - r * 0.42f, strokePx), standY, snap(cx + r * 0.42f, strokePx), standY, p)
                    p.style = Paint.Style.FILL
                    path.reset()
                    val midY = (top + bottom) * 0.5f
                    path.moveTo(cx - r * 0.15f, midY - r * 0.25f)
                    path.lineTo(cx + r * 0.25f, midY)
                    path.lineTo(cx - r * 0.15f, midY + r * 0.25f)
                    path.close()
                    c.drawPath(path, p)
                }
                3 -> {
                    path.reset()
                    val topDipY = cy - r * 0.36f
                    val bottomTipY = cy + r * 0.78f
                    val lobePeakY = cy - r * 0.84f
                    val sideX = r * 0.86f
                    val sideY = cy - r * 0.16f
                    path.moveTo(cx, bottomTipY)
                    path.cubicTo(cx - r * 0.38f, cy + r * 0.48f, cx - sideX, cy + r * 0.18f, cx - sideX, sideY)
                    path.cubicTo(cx - sideX, lobePeakY, cx - r * 0.24f, lobePeakY, cx, topDipY)
                    path.cubicTo(cx + r * 0.24f, lobePeakY, cx + sideX, lobePeakY, cx + sideX, sideY)
                    path.cubicTo(cx + sideX, cy + r * 0.18f, cx + r * 0.38f, cy + r * 0.48f, cx, bottomTipY)
                    path.close()
                    c.drawPath(path, p)
                }
                4 -> {
                    path.reset()
                    val baseY = snap(cy + r * 0.54f, strokePx)
                    val leftTop = snap(cy - r * 0.08f, strokePx)
                    val rightTop = snap(cy - r * 0.02f, strokePx)
                    path.moveTo(cx - r * 0.52f, baseY)
                    path.cubicTo(cx - r * 0.94f, baseY, cx - r * 0.94f, leftTop, cx - r * 0.50f, leftTop)
                    path.cubicTo(cx - r * 0.44f, cy - r * 0.78f, cx + r * 0.36f, cy - r * 0.82f, cx + r * 0.52f, rightTop)
                    path.cubicTo(cx + r * 0.92f, rightTop, cx + r * 0.92f, baseY, cx + r * 0.52f, baseY)
                    path.close()
                    c.drawPath(path, p)
                }
                5 -> {
                    val left = snap(cx - r * 0.84f, strokePx)
                    val top = snap(cy - r * 0.68f, strokePx)
                    val right = snap(cx + r * 0.84f, strokePx)
                    val bottom = snap(cy + r * 0.68f, strokePx)
                    val cr = r * 0.22f
                    path.reset()
                    path.moveTo(left, cy - r * 0.14f)
                    path.lineTo(left, top + cr)
                    box.set(left, top, left + cr * 2f, top + cr * 2f)
                    path.arcTo(box, 180f, 90f, false)
                    path.lineTo(right - cr, top)
                    box.set(right - cr * 2f, top, right, top + cr * 2f)
                    path.arcTo(box, 270f, 90f, false)
                    path.lineTo(right, bottom - cr)
                    box.set(right - cr * 2f, bottom - cr * 2f, right, bottom)
                    path.arcTo(box, 0f, 90f, false)
                    path.lineTo(cx + r * 0.08f, bottom)
                    c.drawPath(path, p)

                    val r1 = r * 0.42f
                    box.set(left - r1, bottom - r1, left + r1, bottom + r1)
                    c.drawArc(box, 270f, 90f, false, p)
                    val r2 = r * 0.78f
                    box.set(left - r2, bottom - r2, left + r2, bottom + r2)
                    c.drawArc(box, 270f, 90f, false, p)

                    p.style = Paint.Style.FILL
                    c.drawCircle(left + r * 0.05f, bottom - r * 0.05f, max(1.5f, strokePx * 0.75f), p)
                }
                7 -> {
                    box.set(cx - r * 0.78f, cy - r * 0.72f, cx + r * 0.68f, cy + r * 0.8f)
                    c.drawRoundRect(box, r * 0.16f, r * 0.16f, p)
                    path.reset()
                    path.moveTo(cx - r * 0.18f, cy - r * 0.35f)
                    path.lineTo(cx + r * 0.38f, cy)
                    path.lineTo(cx - r * 0.18f, cy + r * 0.35f)
                    path.close()
                    c.drawPath(path, p)
                }
                6 -> {
                    val xLeft = snap(cx - r * 0.82f, strokePx)
                    val xRight = snap(cx + r * 0.82f, strokePx)
                    val knobR = r * 0.20f
                    val clearance = knobR + strokePx * 0.65f
                    rowsYBuf[0] = snap(cy - r * 0.58f, strokePx)
                    rowsYBuf[1] = snap(cy, strokePx)
                    rowsYBuf[2] = snap(cy + r * 0.58f, strokePx)
                    knobsXBuf[0] = cx - r * 0.24f
                    knobsXBuf[1] = cx + r * 0.26f
                    knobsXBuf[2] = cx - r * 0.24f
                    for (i in 0 until 3) {
                        val y = rowsYBuf[i]
                        val kx = knobsXBuf[i]
                        if (kx - clearance > xLeft) {
                            c.drawLine(xLeft, y, kx - clearance, y, p)
                        }
                        if (xRight > kx + clearance) {
                            c.drawLine(kx + clearance, y, xRight, y, p)
                        }
                        c.drawCircle(kx, y, knobR, p)
                    }
                }
                ICON_HISTORY -> {
                    val clockR = r * 0.74f
                    box.set(cx - clockR, cy - clockR, cx + clockR, cy + clockR)
                    c.drawArc(box, -155f, 295f, false, p)
                    val ax = cx - clockR * 0.86f
                    val ay = cy - clockR * 0.42f
                    path.reset()
                    path.moveTo(ax - r * 0.08f, ay - r * 0.34f)
                    path.lineTo(ax, ay + r * 0.04f)
                    path.lineTo(ax + r * 0.36f, ay - r * 0.08f)
                    c.drawPath(path, p)
                    c.drawLine(
                        snap(cx, strokePx),
                        snap(cy - clockR * 0.48f, strokePx),
                        snap(cx, strokePx),
                        snap(cy, strokePx),
                        p
                    )
                    c.drawLine(
                        snap(cx, strokePx),
                        snap(cy, strokePx),
                        cx + clockR * 0.38f,
                        cy + clockR * 0.24f,
                        p
                    )
                }
                ICON_SOURCES -> {
                    val dx = r * 0.78f
                    path.reset()
                    path.moveTo(cx, cy - r * 0.78f)
                    path.lineTo(cx + dx, cy - r * 0.36f)
                    path.lineTo(cx, cy + r * 0.06f)
                    path.lineTo(cx - dx, cy - r * 0.36f)
                    path.close()
                    c.drawPath(path, p)

                    path.reset()
                    path.moveTo(cx - dx, cy + r * 0.04f)
                    path.lineTo(cx, cy + r * 0.44f)
                    path.lineTo(cx + dx, cy + r * 0.04f)
                    c.drawPath(path, p)

                    path.reset()
                    path.moveTo(cx - dx, cy + r * 0.42f)
                    path.lineTo(cx, cy + r * 0.80f)
                    path.lineTo(cx + dx, cy + r * 0.42f)
                    c.drawPath(path, p)
                }
            }
            if (tvLeft && expanded) {
                p.style = Paint.Style.FILL
                p.color = if (hasFocus()) MainActivity.WHITE else 0xffceced1.toInt()
                p.textSize = a.dp(15f * fitScale).toFloat()
                p.typeface = labelTypeface
                c.drawText(
                    labels[itemIndex],
                    a.dp(42f * fitScale).toFloat(),
                    cy - (p.ascent() + p.descent()) / 2f,
                    p
                )
            }
            if (isSelected && !tvTopLabeled) {
                p.style = Paint.Style.FILL
                p.color = MainActivity.WHITE
                val dotRadius = max(1.5f, a.dp(1.6f * fitScale).toFloat())
                if (horizontal) {
                    c.drawCircle(w * 0.5f, h - a.dp(3.5f * fitScale).toFloat(), dotRadius, p)
                } else {
                    c.drawCircle(a.dp(3.5f * fitScale).toFloat(), h * 0.5f, dotRadius, p)
                }
            }
        }

        override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
    }

    /**
     * Frameless sliding selection capsule for TV Top and Left navigation modes.
     */
    private class DockLens(
        val a: MainActivity,
        val owner: ViewGroup,
        val cornerDp: Float
    ) {
        val left = MotionSpring(0f, 19.5f, 0.25f)
        val top = MotionSpring(0f, 19.5f, 0.25f)
        val right = MotionSpring(0f, 19.5f, 0.25f)
        val bottom = MotionSpring(0f, 19.5f, 0.25f)
        val drawing = RectF()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var target: View? = null
        var animator: MotionLoop.Step? = null
        var positioned = false

        init {
            owner.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    refresh()
                }

                override fun onViewDetachedFromWindow(view: View) {
                    stop()
                }
            })
        }

        fun select(view: View?) {
            target = view
            refresh()
        }

        fun snapToTarget() {
            positioned = false
            refresh()
        }

        fun stop() {
            animator?.let { MotionLoop.remove(it) }
            animator = null
        }

        fun refresh() {
            val tView = target
            if (tView == null || tView.parent !== owner || tView.width == 0) return
            val inset = a.dp(1f).toFloat()
            val l = tView.left + inset
            val t = tView.top + inset
            val r = tView.right - inset
            val b = tView.bottom - inset
            if (!positioned || a.reduced || !owner.isAttachedToWindow) {
                stop()
                left.snap(l)
                top.snap(t)
                right.snap(r)
                bottom.snap(b)
                positioned = true
            } else {
                left.target(l)
                top.target(t)
                right.target(r)
                bottom.target(b)
                if (animator == null &&
                    (left.step(0f) || top.step(0f) || right.step(0f) || bottom.step(0f))
                ) {
                    val step = MotionLoop.Step { seconds ->
                        if (!owner.isAttachedToWindow) {
                            animator = null
                            return@Step false
                        }
                        var moving = left.step(seconds)
                        moving = moving or top.step(seconds)
                        moving = moving or right.step(seconds)
                        moving = moving or bottom.step(seconds)
                        owner.invalidate()
                        if (!moving) animator = null
                        moving
                    }
                    animator = step
                    MotionLoop.add(step)
                }
            }
            owner.invalidate()
        }

        fun draw(canvas: Canvas) {
            val tView = target
            if (!positioned || tView == null || tView.parent !== owner) return
            drawing.set(left.value, top.value, right.value, bottom.value)
            val stretchX = min(a.dp(2.5f).toFloat(), abs(left.velocity + right.velocity) * 0.00028f)
            val stretchY = min(a.dp(2.0f).toFloat(), abs(top.velocity + bottom.velocity) * 0.00028f)
            drawing.inset(-stretchX, -stretchY)
            val maxRadius = min(drawing.width(), drawing.height()) * 0.5f
            val radius = if (cornerDp > 0f) min(a.dp(cornerDp).toFloat(), maxRadius) else maxRadius
            val activeFocus = owner.hasFocus()
            val reducedTrans = a.reduced || a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
            paint.shader = null
            paint.style = Paint.Style.FILL
            if (reducedTrans) {
                paint.color = if (activeFocus) 0xFF222630.toInt() else TvDesignTokens.BG_ELEVATED
                canvas.drawRoundRect(drawing, radius, radius, paint)
                if (activeFocus) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = max(1f, a.dp(1.4f).toFloat())
                    paint.color = TvTheme.FOCUS
                    canvas.drawRoundRect(drawing, radius, radius, paint)
                }
                return
            }
            paint.color = if (activeFocus) 0x42f5f5f7 else 0x1effffff
            canvas.drawRoundRect(drawing, radius, radius, paint)
            if (activeFocus) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = max(1f, a.dp(1.3f).toFloat())
                paint.color = 0xb8f5f5f7.toInt()
                canvas.drawRoundRect(drawing, radius, radius, paint)
            }
        }
    }

    companion object {
        const val ICON_HOME = 0
        const val ICON_SEARCH = 1
        const val ICON_LIVE = 2
        const val ICON_FAVORITE = 3
        const val ICON_ACCOUNT = 4
        const val ICON_SETTINGS = 6
        const val ICON_HISTORY = 8
        const val ICON_SOURCES = 9

        const val TOP_COLLAPSE_THRESHOLD_DP = 72
        const val TOP_EXPAND_THRESHOLD_DP = 36
        const val TOP_TRANSITION_DURATION_MS = 180L
        const val TOP_COMPACT_SCALE_RATIO = 0.88f
        const val TOP_COMPACT_SCALE_DELTA = 1f - TOP_COMPACT_SCALE_RATIO

        private var topLinearCache: LinearInterpolator? = null

        private fun topLinear(): LinearInterpolator {
            return topLinearCache ?: LinearInterpolator().also { topLinearCache = it }
        }

        @JvmStatic
        fun computeAdaptiveTopMetrics(
            windowWidthPx: Int,
            windowHeightPx: Int,
            density: Float,
            fontScale: Float,
            requestedNavScale: Float,
            itemCount: Int
        ): AdaptiveTopMetrics {
            return KinoHomeDockMetricsSupport.computeAdaptiveTopMetrics(
                windowWidthPx,
                windowHeightPx,
                density,
                fontScale,
                requestedNavScale,
                itemCount
            )
        }

        @JvmStatic
        fun tvNavLabels(): Array<String> = KinoHomeDockMetricsSupport.tvNavLabels()

        @JvmStatic
        fun tvNavKeys(): Array<String> = KinoHomeDockMetricsSupport.tvNavKeys()

        @JvmStatic
        fun computeTopShrinkProgress(scrollY: Int, rangePx: Int): Float =
            KinoHomeDockMetricsSupport.computeTopShrinkProgress(scrollY, rangePx)

        @JvmStatic
        fun computeTopScrimAlpha(progress: Float): Float =
            KinoHomeDockMetricsSupport.computeTopScrimAlpha(progress)

        @JvmStatic
        fun resolveTopCompactTarget(
            currentlyCompact: Boolean,
            scrollY: Int,
            collapseThresholdPx: Int,
            expandThresholdPx: Int,
            topFocused: Boolean
        ): Boolean = KinoHomeDockMetricsSupport.resolveTopCompactTarget(
            currentlyCompact,
            scrollY,
            collapseThresholdPx,
            expandThresholdPx,
            topFocused
        )

        @JvmStatic
        fun computeTopScale(progress: Float, overflowScale: Float): Float =
            KinoHomeDockMetricsSupport.computeTopScale(progress, overflowScale, TOP_COMPACT_SCALE_DELTA)

        @JvmStatic
        fun computeLinearTransitionDurationMs(
            fromProgress: Float,
            toProgress: Float,
            fullDurationMs: Long,
            reduced: Boolean
        ): Long = KinoHomeDockMetricsSupport.computeLinearTransitionDurationMs(
            fromProgress,
            toProgress,
            fullDurationMs,
            reduced
        )

        @JvmStatic
        fun wrapHorizontalIndex(current: Int, count: Int, left: Boolean): Int =
            KinoHomeDockMetricsSupport.wrapHorizontalIndex(current, count, left)

        private fun isInViewport(scroller: ScrollView?, target: View?): Boolean {
            if (scroller == null || target == null || scroller.height <= 0) return false
            var p: ViewParent? = target.parent
            while (p != null && p !== scroller) p = p.parent
            if (p !== scroller) return false
            val rect = Rect(0, 0, target.width, target.height)
            scroller.offsetDescendantRectToMyCoords(target, rect)
            val sy = scroller.scrollY
            return rect.bottom > sy && rect.top < sy + scroller.height
        }
    }
}
