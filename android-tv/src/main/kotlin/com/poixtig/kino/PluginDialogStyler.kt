// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Button
import android.widget.Checkable
import android.widget.CheckedTextView
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupWindow
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TableLayout
import android.widget.TextView
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import com.poixtig.kino.core.KinoAppHost

/**
 * Runtime iOS Liquid Glass theme and zero-overflow layout normalizer for third-party spider /
 * ConfigCenter dialogs (e.g. Pan.java LoginShow, QR scan dialogs, Cookie prompts, and netdisk
 * priority pickers). Styles Android host views without modifying or unwrapping any plugin binary,
 * and never mutates view tags.
 */
object PluginDialogStyler {
    private object MainHolder {
        val INSTANCE = Handler(Looper.getMainLooper())
    }

    private fun mainHandler(): Handler = MainHolder.INSTANCE

    private val STYLED_DECORS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())
    private val STYLED_CARD_ROOTS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    @JvmField
    val STYLED_DRIVE_ROWS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    @JvmField
    val STYLED_BUTTON_ROWS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    @JvmField
    val STYLED_LIST_VIEWS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    @JvmField
    val STYLED_LIST_ITEMS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    private val AUTO_FORWARDED_DECORS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())
    private val AUTO_FORWARDED_AT_MS = WeakHashMap<View, Long>()
    private val CAPTURED_QR_DECORS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())
    private val COMPACTED_QR_DECORS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())
    private val SCROLL_WRAPPED_CARDS: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    private val WATCH_DELAYS_MS = intArrayOf(
        0, 40, 100, 180, 300, 480, 750, 1100, 1600, 2200, 3000, 4200, 5600, 7500, 10000
    )
    private const val DIRECT_DRIVE_FORWARD_TTL_MS = 10000L
    private const val FORWARD_DISMISS_GRACE_MS = 2800L

    @Volatile
    private var continuousMonitorScheduled = false

    private var pendingForwardDriveKey: String? = null
    private var pendingForwardToggleEnable = false
    private var pendingForwardExpiresAtMs = 0L
    private var dispatchingDismissBack = false

    @JvmStatic
    fun armDirectDriveForward(a: MainActivity?, driveKey: String?, toggleEnableOnly: Boolean) {
        if (driveKey == null || driveKey.trim().isEmpty()) {
            clearDirectDriveForward()
            return
        }
        pendingForwardDriveKey = driveKey.trim().lowercase(Locale.ROOT)
        pendingForwardToggleEnable = toggleEnableOnly
        pendingForwardExpiresAtMs = SystemClock.uptimeMillis() + DIRECT_DRIVE_FORWARD_TTL_MS
        watch(a)
    }

    @JvmStatic
    fun clearDirectDriveForward() {
        pendingForwardDriveKey = null
        pendingForwardToggleEnable = false
        pendingForwardExpiresAtMs = 0L
    }

    @JvmStatic
    fun shouldExpandToMatchParent(inHScroll: Boolean, inHorizontalLinearLayout: Boolean): Boolean =
        KinoSettingsSupport.shouldExpandToMatchParent(inHScroll, inHorizontalLinearLayout)

    @JvmStatic
    fun detectDriveKeyFromLabel(text: String?): String? =
        KinoSettingsSupport.detectDriveKeyFromLabel(text)

    @JvmStatic
    fun isPluginToggleClassName(className: String?): Boolean =
        KinoSettingsSupport.isPluginToggleClassName(className)

    @JvmStatic
    fun isGenericToggleLabel(text: String?): Boolean =
        KinoSettingsSupport.isGenericToggleLabel(text)

    @JvmStatic
    fun isPluginToggleWidget(v: View?): Boolean {
        if (v == null) return false
        return v is CompoundButton ||
            v is CheckedTextView ||
            v is Checkable ||
            isPluginToggleClassName(v.javaClass.name)
    }

    @JvmStatic
    fun isDriveStatusToggleLabel(text: String?): Boolean =
        KinoSettingsSupport.isDriveStatusToggleLabel(text)

    @JvmStatic
    fun isDriveLoginBadgeLabel(text: String?): Boolean =
        KinoSettingsSupport.isDriveLoginBadgeLabel(text)

    @JvmStatic
    fun isDirectDriveLoginTarget(targetDriveKey: String?, buttonText: String?): Boolean =
        KinoSettingsSupport.isDirectDriveLoginTarget(targetDriveKey, buttonText)

    @JvmStatic
    fun watch(a: MainActivity?) {
        if (a == null) return
        for (delay in WATCH_DELAYS_MS) {
            mainHandler().postDelayed(
                {
                    if (!a.isFinishing && !a.isDestroyed) {
                        scanAndStyleWindows(a)
                    }
                },
                delay.toLong()
            )
        }
        scheduleContinuousMonitor(a)
    }

    private fun scheduleContinuousMonitor(a: MainActivity?) {
        if (a == null || continuousMonitorScheduled) return
        continuousMonitorScheduled = true
        val deadline = SystemClock.uptimeMillis() + 65000L
        val ticker =
            object : Runnable {
                override fun run() {
                    if (a.isFinishing || a.isDestroyed || SystemClock.uptimeMillis() > deadline) {
                        continuousMonitorScheduled = false
                        return
                    }
                    val anyPlugin = scanAndStyleWindows(a)
                    val searchScreen = a.searchScreen
                    val activeSearch =
                        searchScreen != null &&
                            (searchScreen.coordinator != null ||
                                searchScreen.retryCoordinator != null)
                    when {
                        NetdiskQrBubble.isArmedOrShowing() -> mainHandler().postDelayed(this, 180L)
                        activeSearch -> mainHandler().postDelayed(this, 300L)
                        anyPlugin -> mainHandler().postDelayed(this, 420L)
                        else -> continuousMonitorScheduled = false
                    }
                }
            }
        mainHandler().postDelayed(ticker, 500L)
    }

    @JvmStatic
    fun shouldSuppressUnsolicitedSearchPluginDialog(
        searchScreenOpen: Boolean,
        accountDialogShowing: Boolean,
        qrBubbleActive: Boolean,
        qrInputActive: Boolean
    ): Boolean =
        KinoSettingsSupport.shouldSuppressUnsolicitedSearchPluginDialog(
            searchScreenOpen,
            accountDialogShowing,
            qrBubbleActive,
            qrInputActive
        )

    @JvmStatic
    fun scanAndStyleWindows(a: MainActivity?): Boolean {
        if (a == null || a.isFinishing || a.isDestroyed) return false
        return try {
            if (pendingForwardDriveKey != null &&
                SystemClock.uptimeMillis() > pendingForwardExpiresAtMs
            ) {
                clearDirectDriveForward()
            }
            val activityDecor = a.window?.decorView
            val views = getGlobalWindowViews()
            val pluginDecors = ArrayList<ViewGroup>()
            val pluginContents = ArrayList<ViewGroup>()
            for (root in views) {
                if (root == null || root === activityDecor || root !is ViewGroup) continue
                if (CAPTURED_QR_DECORS.contains(root)) {
                    NetdiskQrBubble.syncCapturedWindow(a, root)
                    continue
                }
                if (isAppOwnedWindow(root)) continue
                if (!belongsToApp(root.context, a)) continue
                val rawLp = root.layoutParams
                if (rawLp is WindowManager.LayoutParams) {
                    @Suppress("DEPRECATION")
                    if (rawLp.type == WindowManager.LayoutParams.TYPE_TOAST) continue
                    if ((rawLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
                        continue
                    }
                }
                var content: View? = root.findViewById(android.R.id.content)
                if (content !is ViewGroup || content.childCount == 0) {
                    if (rawLp is WindowManager.LayoutParams) {
                        val type = rawLp.type
                        val isSubPanel =
                            type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL ||
                                type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL ||
                                type == WindowManager.LayoutParams.TYPE_APPLICATION_ATTACHED_DIALOG ||
                                type == WindowManager.LayoutParams.TYPE_APPLICATION
                        if (isSubPanel &&
                            (containsQrImageView(a, root) ||
                                looksLikeQrDialog(root) ||
                                hasInteractiveOrTextPluginContent(root))
                        ) {
                            content = unwrapPopupContentRoot(root)
                        } else {
                            continue
                        }
                    } else {
                        continue
                    }
                }
                pluginDecors.add(root)
                pluginContents.add(content as ViewGroup)
            }

            var hasNonForwardedPluginDialog = NetdiskQrBubble.hasActiveCapturedWindow()
            for (decor in pluginDecors) {
                if (!AUTO_FORWARDED_DECORS.contains(decor)) {
                    hasNonForwardedPluginDialog = true
                    break
                }
            }

            val suppressForSearch =
                shouldSuppressUnsolicitedSearchPluginDialog(
                    a.searchScreen != null,
                    a.accountDialog?.isShowing == true,
                    NetdiskQrBubble.isArmedOrShowing(),
                    TvQrInputHelper.isActive()
                )

            val now = SystemClock.uptimeMillis()
            for (i in pluginDecors.indices) {
                val decor = pluginDecors[i]
                val content = pluginContents[i]
                if (suppressForSearch) {
                    clearDirectDriveForward()
                    decor.alpha = 0f
                    if (decor.isAttachedToWindow) {
                        dismissPluginDecor(decor, content)
                    }
                    continue
                }
                if (AUTO_FORWARDED_DECORS.contains(decor)) {
                    decor.alpha = 0f
                    val forwardedAt = AUTO_FORWARDED_AT_MS[decor]
                    val graceExpired =
                        forwardedAt == null || (now - forwardedAt) >= FORWARD_DISMISS_GRACE_MS
                    if (!hasNonForwardedPluginDialog && graceExpired && decor.isAttachedToWindow) {
                        dismissPluginDecor(decor, content)
                    }
                    continue
                }
                if (containsQrImageView(a, content) || looksLikeQrDialog(content)) {
                    clearDirectDriveForward()
                    if (NetdiskQrBubble.tryCapturePluginQrWindow(a, decor, content)) {
                        CAPTURED_QR_DECORS.add(decor)
                        AccountPanel.setTvOverlaySuspended(a, false, decor)
                        continue
                    }
                    decor.alpha = 1f
                    stylePluginDecor(a, decor, content)
                    continue
                }
                if (tryAutoForwardDriveDialog(a, decor, content)) {
                    continue
                }
                NetdiskQrBubble.hideLoadingPlaceholderIfNotCaptured()
                decor.alpha = 1f
                stylePluginDecor(a, decor, content)
            }
            pluginDecors.isNotEmpty() || NetdiskQrBubble.hasActiveCapturedWindow()
        } catch (t: Throwable) {
            AppLog.w("PluginDialogStyler", "scanAndStyleWindows skipped", t)
            false
        }
    }

    @JvmStatic
    fun releaseCapturedDecor(decor: ViewGroup?, content: ViewGroup?, dismiss: Boolean) {
        if (decor == null) return
        CAPTURED_QR_DECORS.remove(decor)
        if (dismiss) {
            dismissPluginDecor(decor, content)
        }
    }

    @JvmStatic
    @JvmOverloads
    fun hasVisibleNonQrPluginDialog(a: KinoAppHost?, excludingDecor: View? = null): Boolean {
        if (a == null || !a.isHostAlive()) return false
        try {
            val activityDecor = a.asActivity().window?.decorView
            for (root in getGlobalWindowViews()) {
                if (root == null ||
                    root === activityDecor ||
                    root === excludingDecor ||
                    root !is ViewGroup
                ) {
                    continue
                }
                if (!root.isAttachedToWindow) continue
                if (root.visibility != View.VISIBLE || root.alpha <= 0.05f) continue
                if (CAPTURED_QR_DECORS.contains(root) || AUTO_FORWARDED_DECORS.contains(root)) {
                    continue
                }
                if (isAppOwnedWindow(root)) continue
                if (!belongsToApp(root.context, a)) continue
                val rawLp = root.layoutParams
                if (rawLp is WindowManager.LayoutParams) {
                    @Suppress("DEPRECATION")
                    if (rawLp.type == WindowManager.LayoutParams.TYPE_TOAST) continue
                    if ((rawLp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) {
                        continue
                    }
                }
                return true
            }
        } catch (_: Throwable) {
        }
        return false
    }

    @JvmStatic
    fun isLikelyQrDimensions(
        viewW: Int,
        viewH: Int,
        intrinsicW: Int,
        intrinsicH: Int,
        minViewPx: Int
    ): Boolean =
        KinoSettingsSupport.isLikelyQrDimensions(viewW, viewH, intrinsicW, intrinsicH, minViewPx)

    private fun containsListOrInput(v: View?, depth: Int): Boolean {
        if (v == null || depth > 10) return false
        if (v is ListView || v is EditText) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsListOrInput(v.getChildAt(i), depth + 1)) return true
            }
        }
        return false
    }

    private fun looksLikeQrDialog(v: View?): Boolean {
        if (v == null) return false
        val firstImg = findFirstContentImageView(v, 0) ?: return false
        val sb = StringBuilder()
        collectTexts(v, sb, 0)
        val text = sb.toString()
        val hasQrHint =
            text.contains("扫码") ||
                text.contains("二维码") ||
                text.contains("扫一扫") ||
                text.contains("微信扫") ||
                text.contains("APP扫") ||
                text.contains("App扫") ||
                text.contains("手机扫")
        if (hasQrHint) return true
        val d = firstImg.drawable
        return d != null &&
            d.intrinsicWidth >= 100 &&
            d.intrinsicHeight >= 100 &&
            !containsListOrInput(v, 0)
    }

    private fun collectTexts(v: View?, sb: StringBuilder, depth: Int) {
        if (v == null || depth > 12 || sb.length > 600) return
        if (v is TextView) {
            val t = textOf(v)
            if (t.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(t)
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectTexts(v.getChildAt(i), sb, depth + 1)
            }
        }
    }

    @JvmStatic
    fun findFirstContentImageView(v: View?, depth: Int): ImageView? {
        if (v == null || depth > 14) return null
        if (v is ImageView) {
            val resName = resourceEntryName(v)
            if ("icon" != resName && v.id != android.R.id.icon) {
                return v
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findFirstContentImageView(v.getChildAt(i), depth + 1)
                if (found != null) return found
            }
        }
        return null
    }

    private fun containsQrImageView(a: MainActivity, v: View?): Boolean {
        if (v == null) return false
        if (v is ImageView) {
            val resName = resourceEntryName(v)
            if ("icon" != resName && v.id != android.R.id.icon) {
                val lp = v.layoutParams
                val w = if (lp != null && lp.width > 0) lp.width else v.measuredWidth
                val h = if (lp != null && lp.height > 0) lp.height else v.measuredHeight
                val d = v.drawable
                val iw = d?.intrinsicWidth ?: 0
                val ih = d?.intrinsicHeight ?: 0
                if (isLikelyQrDimensions(w, h, iw, ih, a.dp(100f))) return true
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsQrImageView(a, v.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun tryAutoForwardDriveDialog(
        a: MainActivity,
        decor: ViewGroup,
        content: ViewGroup
    ): Boolean {
        val driveRows = ArrayList<LinearLayout>()
        collectSpiderDriveRows(content, driveRows, 0)
        if (driveRows.size < 2) {
            return false
        }
        // Always harvest live login & enabled statuses for Level-1 AccountPanel.
        for (row in driveRows) {
            harvestDriveRowStatus(a, row)
        }
        val targetKey = pendingForwardDriveKey
        if (targetKey == null) {
            // Retire raw spider multi-drive LoginShow panel everywhere in favor of unified cards.
            decor.alpha = 0f
            if (decor.isAttachedToWindow) {
                dismissPluginDecor(decor, content)
            }
            if (a.accountDialog?.isShowing != true) {
                mainHandler().post { AccountPanel.show(a, null) }
            }
            return true
        }
        val toggleOnly = pendingForwardToggleEnable
        val targetBtn = findDriveActionView(driveRows, targetKey, toggleOnly)
        clearDirectDriveForward()
        if (targetBtn == null) {
            decor.alpha = 0f
            if (decor.isAttachedToWindow) {
                dismissPluginDecor(decor, content)
            }
            if (!toggleOnly) {
                mainHandler().post { NetdiskQrBubble.fallbackActiveToLanCookieBubble(a) }
            } else {
                a.toast("当前配置源暂无需单独切换该网盘开关，登录即自动全局生效")
            }
            return true
        }
        AUTO_FORWARDED_DECORS.add(decor)
        AUTO_FORWARDED_AT_MS[decor] = SystemClock.uptimeMillis()
        decor.alpha = 0f
        if (Build.VERSION.SDK_INT >= 18) {
            decor.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                if (hasFocus && AUTO_FORWARDED_DECORS.contains(decor)) {
                    decor.alpha = 0f
                    mainHandler().post { dismissPluginDecor(decor, content) }
                }
            }
        }
        mainHandler().post {
            try {
                if (!decor.isAttachedToWindow) return@post
                targetBtn.performClick()
                if (toggleOnly) {
                    mainHandler().postDelayed(
                        {
                            try {
                                val refreshed = ArrayList<LinearLayout>()
                                collectSpiderDriveRows(content, refreshed, 0)
                                for (row in refreshed) {
                                    harvestDriveRowStatus(a, row)
                                }
                                a.toast("已切换网盘启用状态")
                                dismissPluginDecor(decor, content)
                            } catch (_: Throwable) {
                            }
                        },
                        260L
                    )
                } else {
                    watch(a)
                }
            } catch (_: Throwable) {
                AUTO_FORWARDED_DECORS.remove(decor)
                AUTO_FORWARDED_AT_MS.remove(decor)
                decor.alpha = 1f
                stylePluginDecor(a, decor, content)
            }
        }
        return true
    }

    private fun collectSpiderDriveRows(v: View?, out: MutableList<LinearLayout>, depth: Int) {
        if (v == null || depth > 14) return
        if (v is LinearLayout && isSpiderDriveRow(v)) {
            out.add(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectSpiderDriveRows(v.getChildAt(i), out, depth + 1)
            }
        }
    }

    private fun harvestDriveRowStatus(a: MainActivity, row: LinearLayout) {
        var accountView: TextView? = null
        var statusView: TextView? = null
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i) as? TextView ?: continue
            val label = textOf(child)
            if (isDriveStatusToggleLabel(label)) {
                if (statusView == null) statusView = child
            } else if (detectDriveKeyFromLabel(label) != null || accountView == null) {
                accountView = child
            }
        }
        if (accountView != null) {
            AccountPanel.recordObservedSpiderRow(
                a,
                textOf(accountView),
                if (statusView == null) "" else textOf(statusView)
            )
        }
    }

    private fun findDriveActionView(
        driveRows: List<LinearLayout>,
        targetDriveKey: String,
        toggleOnly: Boolean
    ): View? {
        for (row in driveRows) {
            var accountBtn: View? = null
            var statusBtn: View? = null
            var rowMatchesDrive = false
            for (i in 0 until row.childCount) {
                val child = row.getChildAt(i) as? TextView ?: continue
                val label = textOf(child)
                if (isDirectDriveLoginTarget(targetDriveKey, label)) {
                    rowMatchesDrive = true
                    accountBtn = child
                } else if (isDriveStatusToggleLabel(label)) {
                    statusBtn = child
                }
            }
            if (rowMatchesDrive) {
                return if (toggleOnly) statusBtn ?: accountBtn else accountBtn
            }
        }
        return null
    }

    private fun hasInteractiveOrTextPluginContent(v: View?): Boolean {
        if (v == null) return false
        val sb = StringBuilder()
        collectTexts(v, sb, 0)
        if (sb.isNotEmpty()) return true
        return containsClickableOrList(v, 0)
    }

    private fun containsClickableOrList(v: View?, depth: Int): Boolean {
        if (v == null || depth > 10) return false
        if (v is Button || v is ListView || v is EditText) return true
        if (v.hasOnClickListeners()) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsClickableOrList(v.getChildAt(i), depth + 1)) return true
            }
        }
        return false
    }

    private fun unwrapPopupContentRoot(root: ViewGroup): ViewGroup {
        var cur = root
        for (i in 0 until 4) {
            if (cur.childCount != 1) break
            val only = cur.getChildAt(0) as? ViewGroup ?: break
            if (only.javaClass.name.contains("PopupWindow$")) {
                cur = only
            } else {
                break
            }
        }
        return cur
    }

    private fun dismissPluginDecor(decor: ViewGroup?, content: ViewGroup?) {
        if (decor == null || !decor.isAttachedToWindow) return
        try {
            val cancel = findDismissButton(content, 0)
            if (cancel != null && cancel.isClickable) {
                cancel.performClick()
                return
            }
            if (tryDismissEnclosingPopupWindow(decor)) {
                return
            }
            val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
            val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)
            if (dispatchingDismissBack) return
            dispatchingDismissBack = true
            try {
                decor.dispatchKeyEvent(down)
                decor.dispatchKeyEvent(up)
            } finally {
                dispatchingDismissBack = false
            }
        } catch (_: Throwable) {
        }
    }

    private fun tryDismissEnclosingPopupWindow(decor: ViewGroup?): Boolean {
        if (decor == null || !decor.javaClass.name.contains("PopupWindow$")) {
            return false
        }
        return try {
            val outerField = decor.javaClass.getDeclaredField("this$0")
            outerField.isAccessible = true
            val popup = outerField.get(decor)
            if (popup is PopupWindow) {
                popup.dismiss()
                true
            } else {
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun findDismissButton(v: View?, depth: Int): View? {
        if (v == null || depth > 12) return null
        if (v is Button && v.isEnabled) {
            val id = v.id
            val label = textOf(v)
            if (id == android.R.id.button2 || isCancelLabel(label)) {
                return v
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findDismissButton(v.getChildAt(i), depth + 1)
                if (found != null) return found
            }
        }
        return null
    }

    private fun belongsToApp(ctx: Context?, a: KinoAppHost?): Boolean {
        if (ctx == null || a == null) return false
        return try {
            a.asActivity().packageName == ctx.packageName
        } catch (_: Throwable) {
            true
        }
    }

    private fun isAppOwnedWindow(decor: View): Boolean {
        if (isAppOwnedTagValue(decor.tag)) {
            return true
        }
        return containsAppOwnedMarker(decor, 0)
    }

    private fun isAppOwnedTagValue(tag: Any?): Boolean =
        KinoPluginDialogWindowHelpers.isAppOwnedTagValue(tag)

    @JvmStatic
    fun isInjectedHelperClass(className: String?, tag: Any?): Boolean =
        KinoPluginDialogWindowHelpers.isInjectedHelperClass(className, tag)

    private fun containsAppOwnedMarker(v: View?, depth: Int): Boolean =
        KinoPluginDialogWindowHelpers.containsAppOwnedMarker(v, depth)

    private fun getGlobalWindowViews(): List<View> =
        KinoPluginDialogWindowHelpers.getGlobalWindowViews()

    @JvmStatic
    fun resolveDialogWidthPx(winW: Int, marginH: Int, maxCap: Int): Int =
        KinoPluginDialogWindowHelpers.resolveDialogWidthPx(winW, marginH, maxCap)

    @JvmStatic
    fun resolveMaxDialogHeightPx(winH: Int, tv: Boolean): Int =
        KinoPluginDialogWindowHelpers.resolveMaxDialogHeightPx(winH, tv)

    @JvmStatic
    fun resolveMaxQrSizePx(winH: Int, dpMin: Int, dpMax: Int, tv: Boolean): Int =
        KinoPluginDialogWindowHelpers.resolveMaxQrSizePx(winH, dpMin, dpMax, tv)

    @JvmStatic
    fun applyHorizontalMargins(
        mlp: ViewGroup.MarginLayoutParams,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        KinoPluginDialogWindowHelpers.applyHorizontalMargins(mlp, left, top, right, bottom)
    }

    private fun stylePluginDecor(a: MainActivity, decor: ViewGroup, content: ViewGroup) {
        try {
            if (KinoPluginDialogWindowHelpers.containsAppOwnedMarker(decor, 0)) return
            val firstPass = STYLED_DECORS.add(decor)
            val dm = a.resources.displayMetrics
            val winW = if (a.windowWidth() > 0) a.windowWidth() else dm.widthPixels
            val winH = if (a.windowHeight() > 0) a.windowHeight() else dm.heightPixels
            val tv = a.isTvDevice()
            val isQrDialog = containsQrImageView(a, content) || looksLikeQrDialog(content)
            val maxDialogWidth =
                if (isQrDialog) {
                    if (tv) resolveDialogWidthPx(winW, a.dp(120f), a.dp(380f))
                    else resolveDialogWidthPx(winW, a.dp(36f), a.dp(340f))
                } else {
                    if (tv) resolveDialogWidthPx(winW, a.dp(88f), a.dp(660f))
                    else resolveDialogWidthPx(winW, a.dp(24f), a.dp(408f))
                }
            val maxDialogHeight = resolveMaxDialogHeightPx(winH, tv)

            decor.background = ColorDrawable(Color.TRANSPARENT)
            decor.setPadding(0, 0, 0, 0)
            decor.minimumWidth = 0
            decor.minimumHeight = 0
            adjustWindowLayoutParams(a, decor, maxDialogWidth, maxDialogHeight, false)

            if (firstPass) {
                decor.addOnAttachStateChangeListener(
                    object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {}

                        override fun onViewDetachedFromWindow(v: View) {
                            AccountPanel.setTvOverlaySuspended(a, false, v)
                            mainHandler().post { AccountPanel.setTvOverlaySuspended(a, false) }
                        }
                    }
                )
                if (Build.VERSION.SDK_INT >= 18) {
                    decor.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                        try {
                            if (!hasFocus) {
                                watch(a)
                            } else if (COMPACTED_QR_DECORS.contains(decor)) {
                                compactStandaloneQrDialogToSquare(a, decor, content)
                            } else {
                                styleHierarchyPass(a, decor, content, maxDialogWidth, winH)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                }
                decor.viewTreeObserver.addOnPreDrawListener(
                    object : ViewTreeObserver.OnPreDrawListener {
                        private var lastMeasuredH = -1
                        private var lastPassUptimeMs = 0L

                        override fun onPreDraw(): Boolean {
                            try {
                                if (!decor.isAttachedToWindow) {
                                    decor.viewTreeObserver.removeOnPreDrawListener(this)
                                    return true
                                }
                                if (decor.paddingLeft != 0 || decor.paddingRight != 0) {
                                    decor.setPadding(0, 0, 0, 0)
                                }
                                val now = SystemClock.uptimeMillis()
                                if (lastPassUptimeMs == 0L || now - lastPassUptimeMs >= 240L) {
                                    lastPassUptimeMs = now
                                    if (!COMPACTED_QR_DECORS.contains(decor)) {
                                        refreshSpiderButtonStates(a, content)
                                        recheckAsyncQrImages(a, content, winH)
                                        if (containsQrImageView(a, content) ||
                                            looksLikeQrDialog(content)
                                        ) {
                                            if (NetdiskQrBubble.tryCapturePluginQrWindow(
                                                    a,
                                                    decor,
                                                    content
                                                )
                                            ) {
                                                CAPTURED_QR_DECORS.add(decor)
                                                AccountPanel.setTvOverlaySuspended(a, false, decor)
                                                return true
                                            }
                                            if (tv) {
                                                compactStandaloneQrDialogToSquare(
                                                    a,
                                                    decor,
                                                    content
                                                )
                                                return true
                                            }
                                        }
                                    }
                                }
                                if (COMPACTED_QR_DECORS.contains(decor)) {
                                    return true
                                }
                                val first = content.getChildAt(0)
                                val curH = first?.height ?: 0
                                if (curH > maxDialogHeight ||
                                    (curH > 0 &&
                                        curH != lastMeasuredH &&
                                        curH > maxDialogHeight - a.dp(12f))
                                ) {
                                    lastMeasuredH = curH
                                    enforceVerticalBounds(
                                        a,
                                        decor,
                                        content,
                                        maxDialogWidth,
                                        maxDialogHeight
                                    )
                                }
                            } catch (_: Throwable) {
                            }
                            return true
                        }
                    }
                )
            }

            if (tv && isQrDialog) {
                compactStandaloneQrDialogToSquare(a, decor, content)
            } else {
                styleHierarchyPass(a, decor, content, maxDialogWidth, winH)
                enforceVerticalBounds(a, decor, content, maxDialogWidth, maxDialogHeight)
            }
            if (tv &&
                !CAPTURED_QR_DECORS.contains(decor) &&
                !AUTO_FORWARDED_DECORS.contains(decor) &&
                !NetdiskQrBubble.isBubblePopupShowing()
            ) {
                AccountPanel.setTvOverlaySuspended(a, true)
            }
            if (tv) {
                if (firstPass) {
                    val isPopupDecor =
                        decor.findViewById<View>(android.R.id.content) == null ||
                            decor.javaClass.name.contains("PopupWindow$")
                    if (isPopupDecor) {
                        decor.isFocusableInTouchMode = true
                        decor.setOnKeyListener { _, keyCode, event ->
                            if (!dispatchingDismissBack &&
                                keyCode == KeyEvent.KEYCODE_BACK &&
                                event.action == KeyEvent.ACTION_UP
                            ) {
                                dismissPluginDecor(decor, content)
                                return@setOnKeyListener true
                            }
                            false
                        }
                    }
                }
                decor.post {
                    try {
                        if (decor.isAttachedToWindow && decor.findFocus() == null) {
                            ensureInitialTvFocus(content)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (t: Throwable) {
            AppLog.w("PluginDialogStyler", "stylePluginDecor skipped", t)
        }
    }

    private fun ensureInitialTvFocus(v: View?): Boolean {
        if (v == null || v.visibility != View.VISIBLE) return false
        if (v.isFocusable && v.isEnabled && v !is ScrollView && v !is ListView) {
            if (v.requestFocus()) return true
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (ensureInitialTvFocus(v.getChildAt(i))) return true
            }
        }
        return false
    }

    // Clears FLAG_NOT_FOCUSABLE on TV windows and clamps dialog bounds via Kotlin helper.
    private fun adjustWindowLayoutParams(
        a: MainActivity,
        decor: ViewGroup,
        targetWidth: Int,
        maxHeight: Int,
        forceClampHeight: Boolean
    ) {
        KinoPluginWindowAndCapsuleStyler.adjustWindowLayoutParams(
            a,
            decor,
            targetWidth,
            maxHeight,
            forceClampHeight
        )
    }

    private fun isAncestorOrSelf(ancestor: View?, target: View?): Boolean {
        if (ancestor == null || target == null) return false
        var cur: View? = target
        while (cur != null) {
            if (cur === ancestor) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun pruneNonQrSiblingsAndCenter(node: ViewGroup?, qrIv: ImageView?, depth: Int) {
        if (node == null || qrIv == null || depth > 14) return
        node.background = ColorDrawable(Color.TRANSPARENT)
        node.setPadding(0, 0, 0, 0)
        node.minimumWidth = 0
        node.minimumHeight = 0
        if (node is LinearLayout) {
            node.gravity = Gravity.CENTER
        }
        for (i in 0 until node.childCount) {
            val child = node.getChildAt(i)
            if (!isAncestorOrSelf(child, qrIv)) {
                child.visibility = View.GONE
                continue
            }
            if (child === qrIv) continue
            val clp = child.layoutParams
            if (clp != null) {
                clp.width = ViewGroup.LayoutParams.MATCH_PARENT
                clp.height = ViewGroup.LayoutParams.MATCH_PARENT
                if (clp is ViewGroup.MarginLayoutParams) {
                    applyHorizontalMargins(clp, 0, 0, 0, 0)
                }
                if (clp is LinearLayout.LayoutParams) {
                    clp.weight = 0f
                    clp.gravity = Gravity.CENTER
                } else if (clp is FrameLayout.LayoutParams) {
                    clp.gravity = Gravity.CENTER
                }
                child.layoutParams = clp
            }
            if (child is ViewGroup) {
                pruneNonQrSiblingsAndCenter(child, qrIv, depth + 1)
            }
        }
    }

    private fun compactStandaloneQrDialogToSquare(
        a: MainActivity?,
        decor: ViewGroup?,
        content: ViewGroup?
    ) {
        if (a == null || decor == null || content == null) return
        val qrIv = findFirstContentImageView(content, 0) ?: return
        COMPACTED_QR_DECORS.add(decor)

        val squareSide = a.dp(212f)
        val pad = a.dp(8f)
        val qrBox = squareSide - pad * 2

        clearAncestorsUpToDecor(content, decor)
        adjustWindowLayoutParams(a, decor, squareSide, squareSide, true)

        val firstChild = content.getChildAt(0)
        val cardRoot = firstChild as? ViewGroup ?: content
        pruneNonQrSiblingsAndCenter(cardRoot, qrIv, 0)

        val cardLp = cardRoot.layoutParams
        if (cardLp != null) {
            cardLp.width = squareSide
            cardLp.height = squareSide
            if (cardLp is ViewGroup.MarginLayoutParams) {
                applyHorizontalMargins(cardLp, 0, 0, 0, 0)
            }
            if (cardLp is FrameLayout.LayoutParams) {
                cardLp.gravity = Gravity.CENTER
            }
            cardRoot.layoutParams = cardLp
        }

        cardRoot.background =
            TvGlassTier.createLiquidPanel(a, a.dp(16f).toFloat(), TvGlassTier.currentTier(a))
        cardRoot.setPadding(pad, pad, pad, pad)
        cardRoot.minimumWidth = 0
        cardRoot.minimumHeight = 0
        cardRoot.clipToPadding = true
        cardRoot.clipChildren = true
        cardRoot.clipToOutline = true
        cardRoot.tag = "plugin-dialog-card"

        qrIv.translationX = 0f
        qrIv.translationY = 0f
        val qlp = qrIv.layoutParams ?: FrameLayout.LayoutParams(qrBox, qrBox)
        qlp.width = qrBox
        qlp.height = qrBox
        if (qlp is ViewGroup.MarginLayoutParams) {
            applyHorizontalMargins(qlp, 0, 0, 0, 0)
        }
        if (qlp is LinearLayout.LayoutParams) {
            qlp.weight = 0f
            qlp.gravity = Gravity.CENTER
        } else if (qlp is FrameLayout.LayoutParams) {
            qlp.gravity = Gravity.CENTER
        }
        qrIv.layoutParams = qlp

        val qrPad = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = a.dp(11f).toFloat()
            setColor(Color.WHITE)
        }
        qrIv.background = qrPad
        val innerPad = a.dp(5f)
        qrIv.setPadding(innerPad, innerPad, innerPad, innerPad)
        qrIv.scaleType = ImageView.ScaleType.FIT_CENTER

        cardRoot.isFocusable = true
        cardRoot.isFocusableInTouchMode = true
        cardRoot.setOnKeyListener { _, keyCode, event ->
            if (!dispatchingDismissBack &&
                (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) &&
                event.action == KeyEvent.ACTION_UP
            ) {
                dismissPluginDecor(decor, content)
                return@setOnKeyListener true
            }
            false
        }
        cardRoot.post { cardRoot.requestFocus() }
        cardRoot.requestLayout()
    }

    private fun enforceVerticalBounds(
        a: MainActivity,
        decor: ViewGroup,
        content: ViewGroup,
        maxWidth: Int,
        maxHeight: Int
    ) {
        val cardRoot = content.getChildAt(0) as? ViewGroup ?: return
        cardRoot.measure(
            View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val desiredH = maxOf(cardRoot.measuredHeight, cardRoot.height)
        if (desiredH <= maxHeight) return

        // Clamp window height and ensure the body region scrolls cleanly inside cardRoot!
        adjustWindowLayoutParams(a, decor, maxWidth, maxHeight, true)
        if (!SCROLL_WRAPPED_CARDS.add(cardRoot)) return

        val customPanel = findChildByResName(cardRoot, "customPanel", 0)
        if (customPanel is ViewGroup && !containsScrollable(customPanel)) {
            wrapChildrenInScrollView(a, customPanel)
            val clp = customPanel.layoutParams
            if (clp is LinearLayout.LayoutParams) {
                clp.height = 0
                clp.weight = 1f
                customPanel.layoutParams = clp
            }
            return
        }
        if (!containsScrollable(cardRoot)) {
            wrapChildrenInScrollView(a, cardRoot)
        }
    }

    private fun containsScrollable(v: View?): Boolean {
        if (v == null) return false
        if (v is ScrollView || v is ListView) return true
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                if (containsScrollable(v.getChildAt(i))) return true
            }
        }
        return false
    }

    private fun findChildByResName(v: View?, name: String, depth: Int): View? {
        if (v == null || depth > 8) return null
        if (name == resourceEntryName(v)) return v
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val found = findChildByResName(v.getChildAt(i), name, depth + 1)
                if (found != null) return found
            }
        }
        return null
    }

    private fun wrapChildrenInScrollView(a: MainActivity, container: ViewGroup?) {
        if (container == null || container.childCount == 0) return
        val sv = ScrollView(a)
        sv.isVerticalScrollBarEnabled = false
        sv.isFillViewport = false
        val inner = LinearLayout(a)
        inner.orientation = LinearLayout.VERTICAL
        val moved = ArrayList<View>(container.childCount)
        for (i in 0 until container.childCount) {
            moved.add(container.getChildAt(i))
        }
        container.removeAllViews()
        for (child in moved) {
            val oldLp = child.layoutParams
            val newLp =
                if (oldLp is LinearLayout.LayoutParams) {
                    oldLp
                } else {
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
            inner.addView(child, newLp)
        }
        sv.addView(
            inner,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        container.addView(
            sv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
    }

    private fun recheckAsyncQrImages(a: MainActivity, v: View?, winH: Int) {
        if (v == null) return
        if (v is ImageView) {
            val d = v.drawable
            if (d != null && d.intrinsicWidth >= 120) {
                val lp = v.layoutParams
                val tv = a.isTvDevice()
                val maxQr =
                    resolveMaxQrSizePx(
                        winH,
                        a.dp(if (tv) 132f else 148f),
                        a.dp(if (tv) 168f else 196f),
                        tv
                    )
                if (lp != null && (lp.width <= 0 || lp.width > maxQr || lp.height > maxQr)) {
                    styleQrOrIconImageView(a, v, resourceEntryName(v), winH)
                }
            }
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                recheckAsyncQrImages(a, v.getChildAt(i), winH)
            }
        }
    }

    private fun styleHierarchyPass(
        a: MainActivity,
        decor: ViewGroup,
        content: ViewGroup,
        maxDialogWidth: Int,
        winH: Int
    ) {
        // Strip OEM 9-patch backgrounds, inset paddings, and margins from content up to DecorView
        clearAncestorsUpToDecor(content, decor)

        val cardRoot = content.getChildAt(0) as? ViewGroup ?: return

        val cardLp = cardRoot.layoutParams
        if (cardLp != null) {
            var lpDirty = false
            if (cardLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cardLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                lpDirty = true
            }
            if (cardLp is ViewGroup.MarginLayoutParams) {
                if (cardLp.leftMargin != 0 ||
                    cardLp.rightMargin != 0 ||
                    cardLp.topMargin != 0 ||
                    cardLp.bottomMargin != 0
                ) {
                    cardLp.setMargins(0, 0, 0, 0)
                    zeroRelativeMargins(cardLp)
                    lpDirty = true
                }
            }
            if (lpDirty) cardRoot.layoutParams = cardLp
        }

        if (STYLED_CARD_ROOTS.add(cardRoot)) {
            // Match iOS AppleGlassSurface obsidian-slate palette (#242429 -> #16161B)
            val tv = a.isTvDevice()
            cardRoot.background =
                if (tv) {
                    TvGlassTier.createLiquidPanel(
                        a,
                        a.dp(TvDesignTokens.RADIUS_MODAL_DP.toFloat()).toFloat(),
                        TvGlassTier.currentTier(a)
                    )
                } else {
                    GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(TvDesignTokens.GLASS_PANEL_BALANCED_TOP, TvDesignTokens.GLASS_PANEL_BALANCED_BOTTOM)
                    ).apply {
                        cornerRadius = a.dp(TvDesignTokens.RADIUS_MODAL_DP.toFloat()).toFloat()
                        setStroke(maxOf(1, a.dp(0.9f)), TvDesignTokens.STROKE_SPECULAR)
                    }
                }
            val padH = a.dp(if (tv) 20f else 16f)
            cardRoot.setPadding(padH, a.dp(16f), padH, a.dp(14f))
            cardRoot.minimumWidth = 0
            cardRoot.clipToPadding = true
            cardRoot.clipChildren = true
            cardRoot.clipToOutline = true
            if (cardRoot.tag == null) {
                cardRoot.tag = "plugin-dialog-card"
            }
        }

        val maxInnerW =
            maxOf(
                a.dp(200f),
                maxDialogWidth - cardRoot.paddingLeft - cardRoot.paddingRight
            )
        styleSubtree(a, cardRoot, cardRoot, maxInnerW, winH, 0)
        styleAlertButtonBar(a, cardRoot)
        cardRoot.requestLayout()
    }

    private fun clearAncestorsUpToDecor(start: View?, stop: View?) {
        var cur = start
        while (cur != null) {
            cur.background = ColorDrawable(Color.TRANSPARENT)
            if (cur.paddingLeft != 0 ||
                cur.paddingTop != 0 ||
                cur.paddingRight != 0 ||
                cur.paddingBottom != 0
            ) {
                cur.setPadding(0, 0, 0, 0)
            }
            val lp = cur.layoutParams
            if (cur !== stop && lp != null) {
                var changed = false
                if (lp.width > 0) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    changed = true
                }
                if (lp is ViewGroup.MarginLayoutParams) {
                    if (lp.leftMargin != 0 ||
                        lp.rightMargin != 0 ||
                        lp.topMargin != 0 ||
                        lp.bottomMargin != 0
                    ) {
                        lp.setMargins(0, 0, 0, 0)
                        zeroRelativeMargins(lp)
                        changed = true
                    }
                }
                if (changed) cur.layoutParams = lp
            }
            if (cur === stop) break
            cur = cur.parent as? View
        }
    }

    private fun zeroRelativeMargins(mlp: ViewGroup.MarginLayoutParams) {
        mlp.marginStart = 0
        mlp.marginEnd = 0
    }

    private fun styleSubtree(
        a: MainActivity,
        v: View?,
        cardRoot: ViewGroup,
        maxInnerW: Int,
        winH: Int,
        depth: Int
    ) {
        if (v == null || depth > 16) return

        val resName = resourceEntryName(v)
        if ("titleDividerNoCustom" == resName ||
            "titleDivider" == resName ||
            "scrollIndicatorUp" == resName ||
            "scrollIndicatorDown" == resName ||
            "textSpacerNoButtons" == resName ||
            "textSpacerNoTitle" == resName
        ) {
            v.visibility = View.GONE
            return
        }

        if (v !== cardRoot && TvQrInputHelper.TAG_WRAPPED_INPUT == v.tag) {
            // Preserve our own wrapped QR input row intact
            return
        }

        val parent = v.parent
        val inHScroll = parent is HorizontalScrollView
        val inHorizontalRow =
            parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL
        val inRelativeRow = parent is RelativeLayout

        // Clamp oversized fixed widths/heights & excessive horizontal margins on ANY view
        if (v !== cardRoot && !inHScroll) {
            suppressDecorativeOvalIfNeeded(a, v)
            if (v.visibility == View.GONE) {
                return
            }
            clampOversizedBounds(a, v, maxInnerW, winH, inHorizontalRow || inRelativeRow)
        }

        // Detect Pan.java LoginShow row: Horizontal LinearLayout containing account + status toggle
        if (v is LinearLayout && isSpiderDriveRow(v)) {
            styleSpiderDriveRow(a, v)
            return
        }

        // Detect generic horizontal button row inside spider custom layouts (including cardRoot)
        if (v is LinearLayout &&
            "buttonPanel" != resName &&
            isPluginHorizontalButtonBar(v)
        ) {
            stylePluginHorizontalButtonBar(a, v, maxInnerW)
            return
        }

        // Detect any other horizontal LinearLayout and constrain child widths so nothing overflows
        if (v is LinearLayout &&
            "buttonPanel" != resName &&
            v.orientation == LinearLayout.HORIZONTAL &&
            v.childCount >= 1 &&
            !inHScroll
        ) {
            normalizeHorizontalOverflowRow(a, v, maxInnerW)
        }

        if (v is TableLayout) {
            v.isShrinkAllColumns = true
            v.isStretchAllColumns = true
        }

        // Normalize all intermediate ViewGroups so hardcoded widths (e.g. 500dp) or OEM AlertDialog
        // 24dp panel paddings never push child buttons past cardRoot's right edge
        if (v !== cardRoot &&
            v is ViewGroup &&
            shouldExpandToMatchParent(inHScroll, inHorizontalRow || inRelativeRow)
        ) {
            val lp = v.layoutParams
            if (lp != null) {
                var changed = false
                val shouldFillWidth =
                    lp.width > 0 ||
                        v is ScrollView ||
                        v is FrameLayout ||
                        v is ListView ||
                        v is TableLayout ||
                        (v is LinearLayout && v.orientation == LinearLayout.VERTICAL) ||
                        PluginDialogRowLayoutSupport.isFrameworkPanelName(resName)
                if (shouldFillWidth && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    changed = true
                }
                if (lp is ViewGroup.MarginLayoutParams) {
                    if (lp.leftMargin != 0 || lp.rightMargin != 0) {
                        lp.leftMargin = 0
                        lp.rightMargin = 0
                        zeroRelativeMargins(lp)
                        changed = true
                    }
                }
                if (changed) v.layoutParams = lp
            }
            v.minimumWidth = 0
            if (PluginDialogRowLayoutSupport.isFrameworkPanelName(resName)) {
                v.minimumHeight = 0
            }
            if (v !is ListView) {
                if (v.background != null) {
                    v.setBackgroundColor(Color.TRANSPARENT)
                }
                if (v.paddingLeft != 0 || v.paddingRight != 0) {
                    val topP = minOf(v.paddingTop, a.dp(4f))
                    val botP = minOf(v.paddingBottom, a.dp(4f))
                    v.setPadding(0, topP, 0, botP)
                }
                if (v is ScrollView) {
                    v.isVerticalScrollBarEnabled = false
                }
            }
        }

        if (v is ListView) {
            styleListView(a, v, maxInnerW)
            return
        }

        if (v is ImageView) {
            styleQrOrIconImageView(a, v, resName, winH)
            return
        }

        if (v is EditText) {
            styleEditText(a, v, inHScroll, inHorizontalRow || inRelativeRow)
            return
        }

        if (isPluginToggleWidget(v)) {
            styleCompoundToggle(a, v)
            return
        }

        if (v is Button) {
            styleGenericPluginButton(a, v, inHScroll, inHorizontalRow || inRelativeRow)
            v.maxWidth = maxInnerW
            return
        }

        if (v is TextView) {
            stylePluginTextView(a, v, resName, inHScroll, inHorizontalRow || inRelativeRow)
            v.maxWidth = maxInnerW
            return
        }

        if (v is ViewGroup) {
            if (v is RelativeLayout && v.childCount >= 2) {
                normalizeRelativeOverflowRow(a, v, maxInnerW)
            }
            for (i in 0 until v.childCount) {
                styleSubtree(a, v.getChildAt(i), cardRoot, maxInnerW, winH, depth + 1)
            }
            if (a.isTvDevice() &&
                v !== cardRoot &&
                v !is ScrollView &&
                (v.hasOnClickListeners() || (v.isClickable && !hasFocusableDescendant(v))) &&
                !hasFocusableDescendant(v)
            ) {
                v.isFocusable = true
                v.isFocusableInTouchMode = false
                val bg = v.background
                if (bg !is StyledSpiderStateBg && bg !is StyledSpiderButtonBg) {
                    v.background =
                        buildStatefulPill(
                            a,
                            "vg:${System.identityHashCode(v)}",
                            a.dp(12f),
                            0x14ffffff,
                            0x20ffffff,
                            0.7f,
                            0x36ffffff,
                            0xffffffff.toInt()
                        )
                }
            }
        }
    }

    private fun hasFocusableDescendant(vg: ViewGroup?): Boolean {
        if (vg == null) return false
        for (i in 0 until vg.childCount) {
            val c = vg.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            if (c.isFocusable && c.isClickable) return true
            if (c is ViewGroup && hasFocusableDescendant(c)) return true
        }
        return false
    }

    @JvmStatic
    fun normalizeRelativeOverflowRow(
        a: KinoAppHost,
        row: RelativeLayout,
        maxContentWidth: Int
    ) {
        PluginDialogRowLayoutSupport.normalizeRelativeOverflowRow(a, row, maxContentWidth)
    }

    @JvmStatic
    fun clampOversizedBounds(
        a: KinoAppHost,
        v: View,
        maxInnerW: Int,
        winH: Int,
        inHorizontalRow: Boolean
    ) {
        PluginDialogRowLayoutSupport.clampOversizedBounds(a, v, maxInnerW, winH, inHorizontalRow)
    }

    @JvmStatic
    fun isSpiderDriveRow(row: LinearLayout): Boolean =
        PluginDialogRowLayoutSupport.isSpiderDriveRow(row)

    @JvmStatic
    fun shouldPreserveFixedRowChildWidth(
        isImageView: Boolean,
        isButtonOrInput: Boolean,
        isTextView: Boolean,
        isViewGroup: Boolean,
        lpWidthPx: Int,
        maxFixedBadgePx: Int
    ): Boolean =
        PluginDialogRowLayoutSupport.shouldPreserveFixedRowChildWidth(
            isImageView,
            isButtonOrInput,
            isTextView,
            isViewGroup,
            lpWidthPx,
            maxFixedBadgePx
        )

    @JvmStatic
    fun shouldPreserveRowWidgetWidth(c: View?, lpWidthPx: Int, maxFixedBadgePx: Int): Boolean =
        PluginDialogRowLayoutSupport.shouldPreserveRowWidgetWidth(c, lpWidthPx, maxFixedBadgePx)

    @JvmStatic
    fun normalizeHorizontalOverflowRow(
        a: KinoAppHost,
        row: LinearLayout,
        maxContentWidth: Int
    ) {
        PluginDialogRowLayoutSupport.normalizeHorizontalOverflowRow(a, row, maxContentWidth)
    }

    private fun isPluginHorizontalButtonBar(row: LinearLayout): Boolean =
        PluginDialogRowLayoutSupport.isPluginHorizontalButtonBar(row)

    private fun stylePluginHorizontalButtonBar(
        a: KinoAppHost,
        row: LinearLayout,
        maxContentWidth: Int
    ) {
        PluginDialogRowLayoutSupport.stylePluginHorizontalButtonBar(a, row, maxContentWidth)
    }

    @JvmStatic
    fun isCancelLabel(text: String?): Boolean =
        PluginDialogRowLayoutSupport.isCancelLabel(text)

    @JvmStatic
    fun styleSpiderDriveRow(a: KinoAppHost, row: LinearLayout) {
        PluginDialogRowLayoutSupport.styleSpiderDriveRow(a, row)
    }

    private fun refreshSpiderButtonStates(a: KinoAppHost, root: ViewGroup?) {
        if (root == null) return
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            when {
                child is LinearLayout && isSpiderDriveRow(child) ->
                    styleSpiderDriveRow(a, child)
                child is LinearLayout && STYLED_BUTTON_ROWS.contains(child) -> {
                    val maxW = if (child.width > a.dpPx(160f)) child.width else a.dpPx(620f)
                    stylePluginHorizontalButtonBar(a, child, maxW)
                }
                child is ListView -> {
                    val maxW = if (child.width > a.dpPx(160f)) child.width else a.dpPx(620f)
                    for (j in 0 until child.childCount) {
                        styleListItem(a, child.getChildAt(j), maxW)
                    }
                }
                isPluginToggleWidget(child) -> styleCompoundToggle(a, child)
                child is Button -> {
                    val id = child.id
                    if (id != android.R.id.button1 &&
                        id != android.R.id.button2 &&
                        id != android.R.id.button3
                    ) {
                        applyIosActionCapsuleStyle(a, child, false)
                    }
                }
                child is ViewGroup -> refreshSpiderButtonStates(a, child)
            }
        }
    }

    class TvToggleCapsuleDrawable(
        private val activity: KinoAppHost?,
        owner: View?,
        private val hasTextLabel: Boolean
    ) : Drawable() {
        private val ownerRef = WeakReference(owner)
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val rect = RectF()
        private val trackRect = RectF()

        private fun dpPx(dp: Float): Float =
            if (activity != null) maxOf(1f, activity.dpPx(dp).toFloat()) else maxOf(1f, dp)

        override fun isStateful(): Boolean = true

        override fun onStateChange(state: IntArray): Boolean {
            invalidateSelf()
            return true
        }

        fun isStateChecked(): Boolean {
            val st = state
            for (s in st) {
                if (s == android.R.attr.state_checked) return true
            }
            val v = ownerRef.get()
            if (v is Checkable) {
                return v.isChecked
            }
            if (v is TextView) {
                val t = textOf(v)
                if ("开启" == t ||
                    "已开启" == t ||
                    "启用" == t ||
                    "启用中" == t ||
                    "已启用" == t ||
                    "ON".equals(t, ignoreCase = true) ||
                    "开" == t
                ) {
                    return true
                }
            }
            return false
        }

        fun isStateFocused(): Boolean {
            val st = state
            for (s in st) {
                if (s == android.R.attr.state_focused || s == android.R.attr.state_pressed) {
                    return true
                }
            }
            val v = ownerRef.get()
            return v != null && (v.isFocused || v.isPressed)
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            if (b.width() <= 0 || b.height() <= 0) return
            val checked = isStateChecked()
            val focused = isStateFocused()
            val strokeW = dpPx(if (focused) 2f else 0.8f)

            if (hasTextLabel) {
                val outerR = dpPx(12f)
                rect.set(
                    b.left + strokeW * 0.5f,
                    b.top + strokeW * 0.5f,
                    b.right - strokeW * 0.5f,
                    b.bottom - strokeW * 0.5f
                )
                fillPaint.color = if (focused) 0x36ffffff else 0x18ffffff
                canvas.drawRoundRect(rect, outerR, outerR, fillPaint)
                strokePaint.strokeWidth = strokeW
                strokePaint.color = if (focused) 0xffffffff.toInt() else 0x28ffffff
                canvas.drawRoundRect(rect, outerR, outerR, strokePaint)

                val pillW = minOf(dpPx(74f), maxOf(dpPx(54f), b.width() * 0.28f))
                val pillH = minOf(dpPx(28f), maxOf(dpPx(20f), b.height() - dpPx(12f)))
                val px = b.right - dpPx(10f) - pillW
                val py = b.top + (b.height() - pillH) * 0.5f
                trackRect.set(px, py, px + pillW, py + pillH)
                drawPillTrack(canvas, trackRect, checked, false)
            } else {
                rect.set(
                    b.left + strokeW * 0.5f,
                    b.top + strokeW * 0.5f,
                    b.right - strokeW * 0.5f,
                    b.bottom - strokeW * 0.5f
                )
                drawPillTrack(canvas, rect, checked, focused)
            }
        }

        private fun drawPillTrack(
            canvas: Canvas,
            box: RectF,
            checked: Boolean,
            drawFocusStroke: Boolean
        ) {
            val w = box.width()
            val h = box.height()
            val r = h * 0.5f
            val bg: Int
            val strokeCol: Int
            if (checked) {
                bg = if (drawFocusStroke) 0x3CFFFFFF else 0x2CFFFFFF
                strokeCol = if (drawFocusStroke) 0xffffffff.toInt() else 0x88E2E8F0.toInt()
            } else {
                bg = if (drawFocusStroke) 0xd04f5564.toInt() else 0xa63a3a42.toInt()
                strokeCol = if (drawFocusStroke) 0xffffffff.toInt() else 0x38ffffff
            }
            fillPaint.color = bg
            canvas.drawRoundRect(box, r, r, fillPaint)

            strokePaint.strokeWidth = dpPx(if (drawFocusStroke) 2f else 0.8f)
            strokePaint.color = strokeCol
            canvas.drawRoundRect(box, r, r, strokePaint)

            val thumbR = maxOf(dpPx(6f), h * 0.34f)
            val pad = maxOf(dpPx(4f), (h - thumbR * 2f) * 0.5f)
            val cx = if (checked) (box.right - pad - thumbR) else (box.left + pad + thumbR)
            val cy = box.centerY()
            thumbPaint.color = 0xffffffff.toInt()
            canvas.drawCircle(cx, cy, thumbR, thumbPaint)

            textPaint.textSize = maxOf(dpPx(10f), minOf(dpPx(12.5f), h * 0.40f))
            textPaint.color = if (checked) 0xffffffff.toInt() else 0xffcbd5e1.toInt()
            val label = if (checked) "开启" else "关闭"
            val textCenterX =
                if (checked) {
                    (box.left + (cx - thumbR)) * 0.5f
                } else {
                    ((cx + thumbR) + box.right) * 0.5f
                }
            val fm = textPaint.fontMetrics
            val textY = cy - (fm.ascent + fm.descent) * 0.5f
            if (w >= dpPx(44f)) {
                canvas.drawText(label, textCenterX, textY, textPaint)
            }
        }

        override fun setAlpha(alpha: Int) {}

        override fun setColorFilter(colorFilter: ColorFilter?) {}

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    @JvmStatic
    fun styleCompoundToggle(a: KinoAppHost, v: View?) {
        KinoPluginToggleAndOvalStyler.styleCompoundToggle(a, v)
    }

    @JvmStatic
    fun isOvalDrawable(d: Drawable?): Boolean =
        KinoPluginToggleAndOvalStyler.isOvalDrawable(d)

    @JvmStatic
    fun suppressDecorativeOvalIfNeeded(a: KinoAppHost, v: View?) {
        KinoPluginToggleAndOvalStyler.suppressDecorativeOvalIfNeeded(a, v)
    }

    class StyledSpiderButtonBg : GradientDrawable {
        @JvmField val appliedKey: String

        constructor(appliedKey: String) : super() {
            this.appliedKey = appliedKey
        }

        constructor(appliedKey: String, orientation: Orientation, colors: IntArray) : super(
            orientation,
            colors
        ) {
            this.appliedKey = appliedKey
        }
    }

    private class StyledSpiderStateBg(
        val appliedKey: String,
        normal: Drawable,
        focused: Drawable
    ) : StateListDrawable() {
        init {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }

    @JvmStatic
    fun buildStatefulPill(
        a: KinoAppHost,
        stateKey: String,
        radiusPx: Int,
        normalFill: Int,
        normalStroke: Int,
        normalStrokeDp: Float,
        focusFill: Int,
        focusStroke: Int
    ): Drawable {
        val normal = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(normalFill)
            if (normalStroke != 0) setStroke(maxOf(1, a.dpPx(normalStrokeDp)), normalStroke)
        }

        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx.toFloat()
            setColor(focusFill)
            setStroke(maxOf(2, a.dpPx(2f)), focusStroke)
        }

        return StyledSpiderStateBg(stateKey, normal, focused)
    }

    @JvmStatic
    fun hasAppliedKey(existing: Drawable?, stateKey: String): Boolean {
        if (existing is StyledSpiderStateBg) {
            return stateKey == existing.appliedKey
        }
        return existing is StyledSpiderButtonBg && stateKey == existing.appliedKey
    }

    @JvmStatic
    fun applySpiderDriveAccountButton(a: KinoAppHost, btn: TextView, statefulBg: Boolean) {
        val label = textOf(btn)
        val stateKey = (if (statefulBg) "acct:" else "acct-plain:") + label
        if (hasAppliedKey(btn.background, stateKey)) {
            return
        }
        val loggedIn =
            label.contains("已登录") || label.contains("已绑定") || label.contains("已配置")

        btn.isAllCaps = false
        btn.includeFontPadding = false
        btn.setSingleLine(true)
        btn.ellipsize = TextUtils.TruncateAt.END
        btn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        btn.setTypeface(null, Typeface.BOLD)
        btn.textSize = 13.5f
        btn.setTextColor(if (loggedIn) 0xffffffff.toInt() else 0xe6f5f5f7.toInt())
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        btn.stateListAnimator = null
        btn.elevation = 0f
        if (statefulBg) {
            val bg =
                buildStatefulPill(
                    a,
                    stateKey,
                    a.dpPx(11f),
                    if (loggedIn) 0x1CFFFFFF else 0x10ffffff,
                    if (loggedIn) 0x42FFFFFF else 0x16ffffff,
                    0.6f,
                    if (loggedIn) 0x42FFFFFF else 0x36ffffff,
                    0xffffffff.toInt()
                )
            btn.background = bg
        } else {
            val plainBg = StyledSpiderButtonBg(stateKey)
            plainBg.setColor(Color.TRANSPARENT)
            btn.background = plainBg
        }
    }

    @JvmStatic
    fun applySpiderDriveStatusPill(a: KinoAppHost, btn: TextView) {
        val label = textOf(btn)
        val stateKey = "pill:$label"
        if (hasAppliedKey(btn.background, stateKey)) {
            return
        }
        val enabled =
            label.contains("启用中") ||
                label.contains("已启用") ||
                label.contains("已登录") ||
                label.contains("已绑定") ||
                label.contains("已配置")

        val bg =
            buildStatefulPill(
                a,
                stateKey,
                a.dpPx(999f),
                if (enabled) 0x36FFFFFF else 0x18FFFFFF,
                if (enabled) 0x88E2E8F0.toInt() else 0x24ffffff,
                0.6f,
                if (enabled) 0x44FFFFFF else 0x24FFFFFF,
                0xffffffff.toInt()
            )

        btn.isAllCaps = false
        btn.includeFontPadding = false
        btn.setSingleLine(true)
        btn.ellipsize = TextUtils.TruncateAt.END
        btn.gravity = Gravity.CENTER
        btn.setTypeface(null, Typeface.BOLD)
        btn.textSize = if (a.isTvMode()) 12.5f else 11.8f
        btn.setTextColor(if (enabled) 0xffffffff.toInt() else 0xd9f5f5f7.toInt())
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        btn.stateListAnimator = null
        btn.elevation = 0f
        btn.background = bg
    }

    @JvmStatic
    fun applyIosActionCapsuleStyle(a: KinoAppHost, btn: TextView, highlightPrimary: Boolean) {
        KinoPluginWindowAndCapsuleStyler.applyIosActionCapsuleStyle(a, btn, highlightPrimary)
    }

    @JvmStatic
    fun styleGenericPluginButton(
        a: KinoAppHost,
        btn: Button,
        inHScroll: Boolean,
        inHorizontalRow: Boolean
    ) {
        KinoPluginWindowAndCapsuleStyler.styleGenericPluginButton(
            a,
            btn,
            inHScroll,
            inHorizontalRow
        )
    }

    private fun styleAlertButtonBar(a: KinoAppHost, cardRoot: ViewGroup) {
        KinoPluginDialogWidgetStyler.styleAlertButtonBar(a, cardRoot)
    }

    private fun stylePluginTextView(
        a: KinoAppHost,
        tv: TextView,
        resName: String,
        inHScroll: Boolean,
        inHorizontalRow: Boolean
    ) {
        KinoPluginDialogWidgetStyler.stylePluginTextView(a, tv, resName, inHScroll, inHorizontalRow)
    }

    private fun styleEditText(
        a: KinoAppHost,
        input: EditText,
        inHScroll: Boolean,
        inHorizontalRow: Boolean
    ) {
        KinoPluginDialogWidgetStyler.styleEditText(a, input, inHScroll, inHorizontalRow)
    }

    private fun styleQrOrIconImageView(a: KinoAppHost, iv: ImageView, resName: String, winH: Int) {
        KinoPluginDialogWidgetStyler.styleQrOrIconImageView(a, iv, resName, winH)
    }

    private fun styleListView(a: KinoAppHost, lv: ListView, maxInnerW: Int) {
        KinoPluginDialogWidgetStyler.styleListView(a, lv, maxInnerW)
    }

    private fun styleListItem(a: KinoAppHost, child: View, maxInnerW: Int) {
        KinoPluginDialogWidgetStyler.styleListItem(a, child, maxInnerW)
    }

    @JvmStatic
    fun textOf(tv: TextView?): String = tv?.text?.toString()?.trim() ?: ""

    private fun resourceEntryName(v: View): String {
        val id = v.id
        if (id == View.NO_ID) return ""
        return try {
            v.resources.getResourceEntryName(id)
        } catch (_: Throwable) {
            ""
        }
    }
}
