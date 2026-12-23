// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.ref.WeakReference
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * In-player translucent 3-column Live TV channel drawer invoked via `OK` / `DPAD_LEFT`
 * (or playback toolbar channel button) without interrupting live playback. Supports instant one-key
 * favorites, live DPAD `UP/DOWN` channel reordering, inline EPG progress bars, and LAN phone
 * QR channel drag-and-drop ordering via [LiveOrderServer].
 */
class TvLiveChannelDrawer private constructor(private val a: MainActivity) {
    private var dialog: Dialog? = null
    private lateinit var shell: LinearLayout
    private var headerStatusView: TextView? = null
    private var keyHintsView: TextView? = null
    private lateinit var groupRail: LinearLayout
    private var channelScroll: TvScrollView? = null
    private lateinit var channelList: LinearLayout
    private lateinit var epgMonoView: TextView
    private lateinit var epgLogoView: ImageView
    private var epgChannelTitleView: TextView? = null
    private lateinit var epgFavBadgeView: TextView
    private lateinit var epgNowLabelView: TextView
    private lateinit var epgNowTitleView: TextView
    private lateinit var epgProgressTrack: View
    private lateinit var epgProgressFill: View
    private lateinit var epgNextLabelView: TextView
    private lateinit var epgNextTitleView: TextView
    private lateinit var epgStreamsMetaView: TextView
    private var favActionBtn: LinearLayout? = null
    private var favActionLabel: TextView? = null
    private lateinit var reorderActionBtn: LinearLayout
    private var reorderActionLabel: TextView? = null
    private lateinit var qrOrderActionBtn: LinearLayout
    private lateinit var streamActionBtn: LinearLayout

    private var groups: List<LiveCatalog.Group> = ArrayList()
    private val globalChannelNumbers: MutableMap<LiveCatalog.Channel, Int> = IdentityHashMap()
    private var activeGroupName: String = ""
    private var activeGroupIdx: Int = 0
    private var pendingFocusChannelKey: String = ""
    private var reorderMode: Boolean = false
    private var reorderChannelKey: String = ""
    private var inspectedChannel: LiveCatalog.Channel? = null
    private var inspectedChannelOrderKey: String = ""
    private var activeGroupButton: View? = null
    private var firstChannelFocusView: View? = null
    private var lastFocusedChannelView: View? = null
    private var renderBatchSerial: Int = 0

    private fun open() {
        if (a.controlsVisible) {
            PlaybackController.showControls(a, false)
        }
        if (a.playbackControls != null) {
            a.playbackControls!!.dialogOpen = true
            a.playbackControls!!.hideButtonTooltip(true)
        }

        val session = a.liveSession ?: return
        LivePreferences.refreshSession(a, session)
        val currentPlaying = currentPlayingChannel()
        if (currentPlaying != null) {
            val initialGroups = session.groups
            for (g in initialGroups) {
                if (g.channels.contains(currentPlaying)) {
                    activeGroupName = g.name ?: ""
                    break
                }
            }
            for (g in initialGroups) {
                if (activeGroupName == g.name) {
                    val idx = g.channels.indexOf(currentPlaying)
                    if (idx >= 0) {
                        pendingFocusChannelKey = LivePreferences.channelOrderKeyAt(g.channels, idx)
                    }
                    break
                }
            }
        }

        val dlg =
            object : Dialog(a) {
                override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                    if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                        if (reorderMode) {
                            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                                reorderMode = false
                                reorderChannelKey = ""
                                pendingFocusChannelKey = inspectedChannelOrderKey
                                rebuildAndRender()
                            }
                            return true
                        }
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                            dismiss()
                        }
                        return true
                    }
                    return super.dispatchKeyEvent(event)
                }
            }
        dialog = dlg
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val drawerW = minOf(a.dp(668f), (a.windowWidth() * 0.70f).roundToInt())

        val outer = FrameLayout(a)
        outer.clipChildren = false
        outer.clipToPadding = false

        val container = a.row()
        container.tag = "tv-live-channel-drawer"
        if (reducedTrans) {
            container.background =
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        0xE208090D.toInt(),
                        0xC808090D.toInt(),
                        0x9408090D.toInt(),
                        0x0008090D,
                    ),
                )
        } else {
            // Pure frameless Obsidian translucent fade: dissolves smoothly into unobstructed live video
            container.background =
                GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(
                        0xA408090D.toInt(),
                        0x8208090D.toInt(),
                        0x5608090D,
                        0x2808090D,
                        0x0008090D,
                    ),
                )
        }
        container.clipChildren = false
        container.clipToPadding = false

        shell = a.vertical()
        shell.setPadding(a.dp(20f), a.dp(18f), a.dp(44f), a.dp(14f))
        shell.clipChildren = false
        shell.clipToPadding = false
        buildDrawerHeader()
        a.gap(shell, 12)
        buildThreeColumns()
        a.gap(shell, 10)
        buildKeyHintsFooter()

        container.addView(shell, LinearLayout.LayoutParams(0, -1, 1f))

        outer.addView(container, FrameLayout.LayoutParams(drawerW, -1, Gravity.START))
        dlg.setContentView(outer)

        val w = dlg.window
        if (w != null) {
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setGravity(Gravity.TOP or Gravity.START)
            val lp = w.attributes
            lp.width = drawerW
            lp.height = WindowManager.LayoutParams.MATCH_PARENT
            lp.flags =
                lp.flags or
                    WindowManager.LayoutParams.FLAG_FULLSCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            w.attributes = lp
        }

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, null)
        dlg.setOnDismissListener {
            activeDrawerRef = null
            if (a.playbackControls != null) {
                val otherOpen =
                    a.playbackControls!!.activeDialog != null &&
                        a.playbackControls!!.activeDialog!!.isShowing
                a.playbackControls!!.dialogOpen = otherOpen
            }
            TvDialogFocusCoordinator.onDismiss(a, dlg, focusToken, false)
        }

        rebuildAndRender()
        if (a.liveSession != null && a.liveSession!!.epgGuide == null) {
            LiveController.ensureEpgGuideAsync(a, a.liveSession) {
                if (dlg.isShowing) {
                    pendingFocusChannelKey = inspectedChannelOrderKey
                    rebuildAndRender()
                }
            }
        }

        if (!a.reduced) {
            container.translationX = -drawerW.toFloat()
            container
                .animate()
                .translationX(0f)
                .setDuration(160L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }
        dlg.show()
        val initialFocus = lastFocusedChannelView ?: firstChannelFocusView
        if (initialFocus != null) {
            a.ui.postDelayed(
                {
                    if (dlg.isShowing && initialFocus.isAttachedToWindow) {
                        val scroll = channelScroll
                        if (scroll != null && initialFocus !== firstChannelFocusView) {
                            val viewH = scroll.height
                            val scrollY =
                                maxOf(0, initialFocus.top - maxOf(a.dp(72f), viewH / 3))
                            scroll.scrollTo(0, scrollY)
                        }
                        initialFocus.requestFocus()
                    }
                },
                40L,
            )
        }
    }

    private fun currentPlayingChannel(): LiveCatalog.Channel? {
        val sess = a.liveSession ?: return null
        val idx = sess.index
        return if (idx in 0 until sess.channels.size) sess.channels[idx] else null
    }

    private fun buildDrawerHeader() {
        val header = a.row()
        header.gravity = Gravity.CENTER_VERTICAL
        val srcName = a.liveSession?.source?.name ?: "电视直播"
        val title = a.text("频道列表 · $srcName", 17f, Color.WHITE)
        title.setTypeface(null, Typeface.BOLD)
        title.isSingleLine = true
        title.ellipsize = TextUtils.TruncateAt.END
        applyDrawerShadow(title, a.dp(3f).toFloat(), 0f, a.dp(1f).toFloat(), 0xb8000000.toInt())
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))

        val statusTv = a.text("", 11.5f, 0xd8e7e7ea.toInt())
        statusTv.isSingleLine = true
        statusTv.setPadding(a.dp(6f), a.dp(2f), a.dp(4f), a.dp(2f))
        applyDrawerShadow(statusTv, a.dp(2f).toFloat(), 0f, a.dp(1f).toFloat(), 0xaa000000.toInt())
        headerStatusView = statusTv
        header.addView(statusTv, LinearLayout.LayoutParams(-2, -2))
        shell.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildSoftVerticalHairline(): View {
        val line = View(a)
        line.background =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00ffffff, 0x22ffffff, 0x1affffff, 0x00ffffff),
            )
        return line
    }

    private fun auroraFocusRibbon(radiusDp: Float, accentArgb: Int): GradientDrawable {
        val leftGlow = (accentArgb and 0x00ffffff) or 0x4c000000
        val midGlow = (accentArgb and 0x00ffffff) or 0x26000000
        val tailGlow = (accentArgb and 0x00ffffff) or 0x0a000000
        // Pure borderless directional aurora light-beam (zero 4-sided rectangle box)
        val d =
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(leftGlow, midGlow, tailGlow, 0x00000000),
            )
        d.cornerRadius = a.dp(radiusDp).toFloat()
        return d
    }

    private fun playingIdleWash(radiusDp: Float): GradientDrawable {
        val d =
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x22FFFFFF, 0x0CFFFFFF, 0x00FFFFFF),
            )
        d.cornerRadius = a.dp(radiusDp).toFloat()
        return d
    }

    private fun buildThreeColumns() {
        val cols = a.row()
        cols.gravity = Gravity.TOP
        cols.clipChildren = false
        cols.clipToPadding = false

        // Col 1: Frameless Group Rail
        val groupScroll = TvScrollView(a)
        groupScroll.isVerticalScrollBarEnabled = false
        groupScroll.clipChildren = false
        groupScroll.clipToPadding = false
        groupRail = a.vertical()
        groupRail.tag = "drawer-group-rail"
        groupRail.clipChildren = false
        groupRail.clipToPadding = false
        groupRail.setPadding(a.dp(2f), a.dp(2f), a.dp(4f), a.dp(8f))
        groupScroll.addView(groupRail, FrameLayout.LayoutParams(-1, -2))
        val col1Lp = LinearLayout.LayoutParams(a.dp(132f), -1)
        col1Lp.rightMargin = a.dp(6f)
        cols.addView(groupScroll, col1Lp)

        val h1Lp = LinearLayout.LayoutParams(maxOf(1, a.dp(1f)), -1)
        h1Lp.rightMargin = a.dp(8f)
        cols.addView(buildSoftVerticalHairline(), h1Lp)

        // Col 2: Frameless Channel List
        val cScroll = TvScrollView(a)
        cScroll.isVerticalScrollBarEnabled = false
        cScroll.clipChildren = false
        cScroll.clipToPadding = false
        channelScroll = cScroll
        channelList = a.vertical()
        channelList.tag = "drawer-channel-list"
        channelList.clipChildren = false
        channelList.clipToPadding = false
        channelList.setPadding(a.dp(2f), a.dp(2f), a.dp(6f), a.dp(8f))
        cScroll.addView(channelList, FrameLayout.LayoutParams(-1, -2))
        val col2Lp = LinearLayout.LayoutParams(0, -1, 1f)
        col2Lp.rightMargin = a.dp(8f)
        cols.addView(cScroll, col2Lp)

        val h2Lp = LinearLayout.LayoutParams(maxOf(1, a.dp(1f)), -1)
        h2Lp.rightMargin = a.dp(10f)
        cols.addView(buildSoftVerticalHairline(), h2Lp)

        // Col 3: Frameless Live EPG + Quick Actions
        val infoCol = buildEpgAndActionsPanel()
        cols.addView(infoCol, LinearLayout.LayoutParams(a.dp(166f), -1))

        shell.addView(cols, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private fun buildEpgAndActionsPanel(): LinearLayout {
        val panel = a.vertical()
        panel.tag = "drawer-epg-panel"
        panel.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))
        panel.background = null
        panel.clipChildren = false
        panel.clipToPadding = false

        val epgScroll = TvScrollView(a)
        epgScroll.tag = "drawer-epg-scroll"
        epgScroll.isFocusable = false
        epgScroll.isFocusableInTouchMode = false
        epgScroll.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        epgScroll.isVerticalScrollBarEnabled = false
        val epgBody = a.vertical()

        val top = a.row()
        top.gravity = Gravity.CENTER_VERTICAL
        val logoBox = FrameLayout(a)
        logoBox.background = TvSurface.rounded(0x22ffffff, a.dp(10f).toFloat(), 0, 0)
        epgMonoView = a.text("TV", 13f, 0xffe5e5e8.toInt())
        epgMonoView.setTypeface(null, Typeface.BOLD)
        epgMonoView.gravity = Gravity.CENTER
        logoBox.addView(epgMonoView, FrameLayout.LayoutParams(-1, -1))
        epgLogoView = ImageView(a)
        epgLogoView.scaleType = ImageView.ScaleType.FIT_CENTER
        epgLogoView.setPadding(a.dp(3f), a.dp(3f), a.dp(3f), a.dp(3f))
        logoBox.addView(epgLogoView, FrameLayout.LayoutParams(-1, -1))
        val lLp = LinearLayout.LayoutParams(a.dp(36f), a.dp(36f))
        lLp.rightMargin = a.dp(8f)
        top.addView(logoBox, lLp)

        val titleCol = a.vertical()
        epgFavBadgeView = a.text("★ 已收藏", 10f, 0xfffbbf24.toInt())
        epgFavBadgeView.setTypeface(null, Typeface.BOLD)
        epgFavBadgeView.visibility = View.GONE
        titleCol.addView(epgFavBadgeView)
        val chTitleTv = a.text("选择频道", 14f, Color.WHITE)
        chTitleTv.setTypeface(null, Typeface.BOLD)
        chTitleTv.maxLines = 2
        chTitleTv.ellipsize = TextUtils.TruncateAt.END
        applyDrawerShadow(
            chTitleTv,
            a.dp(2.5f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xb8000000.toInt(),
        )
        epgChannelTitleView = chTitleTv
        titleCol.addView(chTitleTv)
        top.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        epgBody.addView(top, LinearLayout.LayoutParams(-1, -2))

        a.gap(epgBody, 8)
        epgNowLabelView = a.text("正在播出", 11f, 0xfff5f5f7.toInt())
        epgNowLabelView.setTypeface(null, Typeface.BOLD)
        applyDrawerShadow(
            epgNowLabelView,
            a.dp(2f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xaa000000.toInt(),
        )
        epgBody.addView(epgNowLabelView)

        epgNowTitleView = a.text("暂无实时节目单", 12.5f, 0xf0ffffff.toInt())
        epgNowTitleView.maxLines = 2
        epgNowTitleView.ellipsize = TextUtils.TruncateAt.END
        epgNowTitleView.setPadding(0, a.dp(2f), 0, a.dp(5f))
        applyDrawerShadow(
            epgNowTitleView,
            a.dp(2f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xb0000000.toInt(),
        )
        epgBody.addView(epgNowTitleView)

        val track = FrameLayout(a)
        epgProgressTrack = track
        track.background = TvSurface.rounded(0x28ffffff, a.dp(999f).toFloat(), 0, 0)
        epgProgressFill = View(a)
        epgProgressFill.background = TvSurface.rounded(0xfff5f5f7.toInt(), a.dp(999f).toFloat(), 0, 0)
        track.addView(epgProgressFill, FrameLayout.LayoutParams(0, -1))
        track.visibility = View.GONE
        val trLp = LinearLayout.LayoutParams(-1, a.dp(3.5f))
        trLp.bottomMargin = a.dp(6f)
        epgBody.addView(track, trLp)

        epgNextLabelView = a.text("即将播出", 10.5f, TvTheme.MUTED)
        epgNextLabelView.visibility = View.GONE
        epgBody.addView(epgNextLabelView)

        epgNextTitleView = a.text("", 11.5f, 0xd4eeeef1.toInt())
        epgNextTitleView.maxLines = 2
        epgNextTitleView.ellipsize = TextUtils.TruncateAt.END
        epgNextTitleView.setPadding(0, a.dp(2f), 0, a.dp(5f))
        epgNextTitleView.visibility = View.GONE
        epgBody.addView(epgNextTitleView)

        epgStreamsMetaView = a.text("", 11f, 0xfff5f5f7.toInt())
        epgStreamsMetaView.isSingleLine = true
        epgStreamsMetaView.ellipsize = TextUtils.TruncateAt.END
        epgBody.addView(epgStreamsMetaView)

        epgScroll.addView(epgBody, FrameLayout.LayoutParams(-1, -2))
        val epgScrollLp = LinearLayout.LayoutParams(-1, 0, 1f)
        epgScrollLp.bottomMargin = a.dp(4f)
        panel.addView(epgScroll, epgScrollLp)

        val favBtn =
            buildPanelActionButton("☆ 收藏频道", "drawer-action-fav") {
                val ch = inspectedChannel ?: return@buildPanelActionButton
                val nowFav = LivePreferences.toggleFavorite(a, ch)
                a.toast(if (nowFav) "★ 已收藏：${ch.name}" else "已取消收藏：${ch.name}")
                pendingFocusChannelKey = inspectedChannelOrderKey
                rebuildAndRender()
            }
        favActionBtn = favBtn
        favActionLabel = favBtn.getChildAt(1) as TextView
        addPanelButton(panel, favBtn)

        reorderActionBtn =
            buildPanelActionButton("↕ 上下键排台", "drawer-action-reorder") {
                if (groups.isEmpty() || activeGroupIdx !in groups.indices) return@buildPanelActionButton
                reorderMode = !reorderMode
                reorderChannelKey = if (reorderMode) inspectedChannelOrderKey else ""
                pendingFocusChannelKey = inspectedChannelOrderKey
                rebuildAndRender()
            }
        reorderActionLabel = reorderActionBtn.getChildAt(1) as TextView
        addPanelButton(panel, reorderActionBtn)

        qrOrderActionBtn =
            buildPanelActionButton("扫码拖动排台", "drawer-action-qr-order") {
                if (groups.isEmpty() || activeGroupIdx !in groups.indices) return@buildPanelActionButton
                val g = groups[activeGroupIdx]
                showOrderQrDialog(
                    a,
                    g.name,
                    g.channels,
                    defaultGroupChannels(a, a.liveSession?.catalog, g.name, true),
                ) {
                    pendingFocusChannelKey = inspectedChannelOrderKey
                    rebuildAndRender()
                }
            }
        addPanelButton(panel, qrOrderActionBtn)

        streamActionBtn =
            buildPanelActionButton("切换线路", "drawer-action-stream") {
                dialog?.let { if (it.isShowing) it.dismiss() }
                LiveController.chooseLiveStream(a)
            }
        streamActionBtn.visibility = View.GONE
        addPanelButton(panel, streamActionBtn)
        return panel
    }

    private fun addPanelButton(panel: LinearLayout, btn: View) {
        val lp = LinearLayout.LayoutParams(-1, a.dp(30f))
        lp.topMargin = a.dp(6f)
        panel.addView(btn, lp)
    }

    private fun buildPanelActionButton(
        label: String,
        tag: String,
        onClick: Runnable,
    ): LinearLayout {
        val btn = a.row()
        btn.tag = tag
        btn.id = View.generateViewId()
        btn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        btn.isFocusable = true
        btn.isFocusableInTouchMode = true
        btn.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        btn.setPadding(a.dp(6f), 0, a.dp(10f), 0)
        btn.background = null

        val bar = View(a)
        bar.background = TvSurface.rounded(0xfff5f5f7.toInt(), a.dp(999f).toFloat(), 0, 0)
        bar.alpha = 0f
        val barLp = LinearLayout.LayoutParams(a.dp(3f), a.dp(16f))
        barLp.rightMargin = a.dp(8f)
        btn.addView(bar, barLp)

        val tv = a.text(label, 11.5f, 0xdcf5f5f8.toInt())
        tv.setTypeface(null, Typeface.BOLD)
        tv.isSingleLine = true
        tv.includeFontPadding = false
        applyDrawerShadow(
            tv,
            a.dp(2.5f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xb8000000.toInt(),
        )
        btn.addView(tv, LinearLayout.LayoutParams(-2, -2))

        a.pressFeedback(btn)
        btn.setOnClickListener { onClick.run() }
        btn.setOnFocusChangeListener { _, focused ->
            btn.background = if (focused) auroraFocusRibbon(9f, 0xfff5f5f7.toInt()) else null
            bar.alpha = if (focused) 1f else 0f
            tv.setTextColor(if (focused) Color.WHITE else 0xdcf5f5f8.toInt())
            btn.animate()
                .translationX(if (focused) a.dp(4f).toFloat() else 0f)
                .setDuration(if (a.reduced) 0L else 100L)
                .start()
        }
        btn.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) {
                val target = lastFocusedChannelView ?: firstChannelFocusView
                if (target != null && target.isShown) {
                    target.requestFocus()
                    return@setOnKeyListener true
                }
            }
            false
        }
        return btn
    }

    private fun buildKeyHintsFooter() {
        val hints = a.text("", 11f, TvTheme.MUTED)
        hints.isSingleLine = true
        hints.ellipsize = TextUtils.TruncateAt.END
        hints.gravity = Gravity.CENTER_VERTICAL
        hints.setPadding(a.dp(4f), a.dp(2f), a.dp(4f), 0)
        keyHintsView = hints
        shell.addView(hints, LinearLayout.LayoutParams(-1, -2))
    }

    private fun syncReorderUi() {
        val total = a.liveSession?.channels?.size ?: 0
        headerStatusView?.text = if (reorderMode) "↕ 排台模式中" else "共 $total 台"
        keyHintsView?.text =
            if (reorderMode) {
                "↕ 排台：上/下键 移动  ·  确认 完成  ·  菜单 置顶/置底/重置  ·  返回 退出排台"
            } else {
                "确认 换台  ·  左/右 切栏  ·  菜单 收藏/排台/置顶  ·  返回 关闭"
            }
        reorderActionLabel?.text = if (reorderMode) "完成排台 ✓" else "↕ 上下键排台"
    }

    private fun rebuildAndRender() {
        val sess = a.liveSession ?: return
        LivePreferences.refreshSession(a, sess)
        groups = sess.groups
        globalChannelNumbers.clear()
        for (i in sess.channels.indices) {
            globalChannelNumbers[sess.channels[i]] = i + 1
        }

        val prevGroupName = activeGroupName
        activeGroupIdx =
            TvLiveScreen.resolveActiveGroupIndex(groups, activeGroupName, activeGroupIdx)
        activeGroupName = if (groups.isEmpty()) "" else (groups[activeGroupIdx].name ?: "")

        if (reorderMode) {
            val validReorder =
                groups.isNotEmpty() &&
                    activeGroupName != LivePreferences.SEARCH_GROUP_NAME &&
                    (prevGroupName.isEmpty() || prevGroupName == activeGroupName) &&
                    reorderChannelKey.isNotEmpty() &&
                    LivePreferences.assignGroupChannelKeys(groups[activeGroupIdx].channels)
                        .contains(reorderChannelKey)
            if (!validReorder) {
                reorderMode = false
                reorderChannelKey = ""
            }
        }

        syncReorderUi()
        renderGroupRail()
        renderChannelList(true)
    }

    private fun renderGroupRail() {
        groupRail.removeAllViews()
        activeGroupButton = null
        if (groups.isEmpty()) {
            groupRail.addView(a.text("暂无分组", 12.5f, TvTheme.MUTED))
            return
        }
        for (i in groups.indices) {
            val gIdx = i
            val g = groups[i]
            val isFavGroup = g.name == LivePreferences.FAVORITES_GROUP_NAME
            val pill = a.row()
            pill.tag = "drawer-group:$i"
            pill.id = View.generateViewId()
            pill.gravity = Gravity.CENTER_VERTICAL
            pill.isFocusable = true
            pill.isFocusableInTouchMode = true
            pill.isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(pill, false)
            pill.setPadding(a.dp(6f), a.dp(8f), a.dp(10f), a.dp(8f))

            val accentBar = View(a)
            val barLp = LinearLayout.LayoutParams(a.dp(3f), a.dp(18f))
            barLp.rightMargin = a.dp(8f)
            pill.addView(accentBar, barLp)

            val name = a.text(g.name, 13f, Color.WHITE)
            name.setTypeface(null, Typeface.BOLD)
            name.isSingleLine = true
            name.ellipsize = TextUtils.TruncateAt.END
            applyDrawerShadow(
                name,
                a.dp(2.5f).toFloat(),
                0f,
                a.dp(1f).toFloat(),
                0xaa000000.toInt(),
            )
            pill.addView(name, LinearLayout.LayoutParams(0, -2, 1f))

            val cnt = a.text(g.channels.size.toString(), 10.5f, 0x9ee9e9ec.toInt())
            cnt.setPadding(a.dp(4f), 0, 0, 0)
            applyDrawerShadow(
                cnt,
                a.dp(2f).toFloat(),
                0f,
                a.dp(1f).toFloat(),
                0x99000000.toInt(),
            )
            pill.addView(cnt, LinearLayout.LayoutParams(-2, -2))

            val selected = gIdx == activeGroupIdx
            if (selected) activeGroupButton = pill
            styleDrawerGroupPill(pill, accentBar, name, cnt, selected, false, isFavGroup)

            pill.setOnClickListener {
                if (activeGroupIdx != gIdx) {
                    activeGroupIdx = gIdx
                    activeGroupName = g.name ?: ""
                    reorderMode = false
                    reorderChannelKey = ""
                    syncReorderUi()
                    refreshDrawerGroupHighlights()
                    renderChannelList(true)
                } else {
                    firstChannelFocusView?.requestFocus()
                }
            }
            pill.setOnFocusChangeListener { _, focused ->
                if (focused && activeGroupIdx != gIdx) {
                    activeGroupIdx = gIdx
                    activeGroupName = g.name ?: ""
                    reorderMode = false
                    reorderChannelKey = ""
                    activeGroupButton = pill
                    syncReorderUi()
                    refreshDrawerGroupHighlights()
                    renderChannelList(false)
                } else {
                    styleDrawerGroupPill(
                        pill,
                        accentBar,
                        name,
                        cnt,
                        gIdx == activeGroupIdx,
                        focused,
                        isFavGroup,
                    )
                }
            }
            pill.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && firstChannelFocusView != null) {
                    firstChannelFocusView?.requestFocus()
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    dialog?.let { if (it.isShowing) it.dismiss() }
                    return@setOnKeyListener true
                }
                false
            }
            val lp = LinearLayout.LayoutParams(-1, a.dp(38f))
            lp.bottomMargin = a.dp(3f)
            groupRail.addView(pill, lp)
        }
    }

    private fun refreshDrawerGroupHighlights() {
        val count = minOf(groupRail.childCount, groups.size)
        for (i in 0 until count) {
            val child = groupRail.getChildAt(i)
            if (child !is LinearLayout || child.childCount < 3) continue
            val accentBar = child.getChildAt(0)
            val name = child.getChildAt(1) as TextView
            val cnt = child.getChildAt(2) as TextView
            val isFav = groups[i].name == LivePreferences.FAVORITES_GROUP_NAME
            val selected = i == activeGroupIdx
            if (selected) activeGroupButton = child
            styleDrawerGroupPill(child, accentBar, name, cnt, selected, child.hasFocus(), isFav)
        }
    }

    private fun styleDrawerGroupPill(
        pill: LinearLayout,
        accentBar: View,
        name: TextView,
        cnt: TextView,
        selected: Boolean,
        focused: Boolean,
        isFavGroup: Boolean,
    ) {
        val accent = if (isFavGroup) 0xfffbbf24.toInt() else 0xfff5f5f7.toInt()
        when {
            focused -> {
                pill.background = auroraFocusRibbon(10f, accent)
                accentBar.background = TvSurface.rounded(Color.WHITE, a.dp(999f).toFloat(), 0, 0)
                accentBar.alpha = 1f
                name.setTextColor(Color.WHITE)
                cnt.setTextColor(if (isFavGroup) 0xfffef08a.toInt() else 0xfff0f0f3.toInt())
            }
            selected -> {
                val subtle =
                    GradientDrawable(
                        GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(
                            (accent and 0x00ffffff) or 0x20000000,
                            (accent and 0x00ffffff) or 0x06000000,
                        ),
                    )
                subtle.cornerRadius = a.dp(10f).toFloat()
                pill.background = subtle
                accentBar.background = TvSurface.rounded(accent, a.dp(999f).toFloat(), 0, 0)
                accentBar.alpha = 0.95f
                name.setTextColor(if (isFavGroup) 0xfffde68a.toInt() else Color.WHITE)
                cnt.setTextColor(0xd0e8e8eb.toInt())
            }
            else -> {
                pill.background = null
                accentBar.background = null
                accentBar.alpha = 0f
                name.setTextColor(if (isFavGroup) 0xd8fbbf24.toInt() else 0xbce9e9ec.toInt())
                cnt.setTextColor(0x78d5d5d8)
            }
        }
        pill.animate()
            .translationX(if (focused) a.dp(3f).toFloat() else 0f)
            .setDuration(if (a.reduced) 0L else 100L)
            .start()
    }

    private fun renderChannelList(moveFocus: Boolean = true) {
        val batchSerial = ++renderBatchSerial
        channelList.removeAllViews()
        firstChannelFocusView = null
        lastFocusedChannelView = null
        channelScroll?.scrollTo(0, 0)
        if (groups.isEmpty()) {
            channelList.addView(a.text("暂无可播放频道", 13f, TvTheme.MUTED))
            updateEpgPanel(null, "")
            return
        }
        val group = groups[activeGroupIdx]
        val orderKeys = LivePreferences.assignGroupChannelKeys(group.channels)
        val playing = currentPlayingChannel()
        val favs = LivePreferences.loadFavorites(a)
        var targetIndex = 0
        for (i in group.channels.indices) {
            val k = if (i < orderKeys.size) orderKeys[i] else ""
            if (pendingFocusChannelKey.isNotEmpty() && pendingFocusChannelKey == k) {
                targetIndex = i
                break
            }
            if (group.channels[i] === playing) {
                targetIndex = i
            }
        }
        val syncLimit = minOf(group.channels.size, maxOf(64, targetIndex + 24))
        var pendingFocus: View? = null
        var pendingCh: LiveCatalog.Channel? = null
        var pendingKey = ""

        for (i in 0 until syncLimit) {
            val ch = group.channels[i]
            val orderKey = if (i < orderKeys.size) orderKeys[i] else ""
            val isPlaying = ch === playing
            val isFav = LivePreferences.isFavorite(favs, ch)
            val row = buildChannelRow(group, ch, i, orderKey, isPlaying, isFav)
            if (firstChannelFocusView == null) firstChannelFocusView = row
            if (pendingFocusChannelKey.isNotEmpty() && pendingFocusChannelKey == orderKey) {
                pendingFocus = row
                pendingCh = ch
                pendingKey = orderKey
            } else if (pendingFocus == null && isPlaying) {
                pendingFocus = row
                pendingCh = ch
                pendingKey = orderKey
            }
            val lp = LinearLayout.LayoutParams(-1, a.dp(52f))
            lp.bottomMargin = a.dp(2f)
            channelList.addView(row, lp)
        }

        if (syncLimit < group.channels.size) {
            scheduleChannelBatchAppend(batchSerial, group, orderKeys, playing, favs, syncLimit)
        }

        if (pendingCh == null && group.channels.isNotEmpty()) {
            pendingCh = group.channels[0]
            pendingKey = if (orderKeys.isEmpty()) "" else orderKeys[0]
        }
        updateEpgPanel(pendingCh, pendingKey)
        val rightTargetId = firstChannelFocusView?.id ?: View.NO_ID
        for (i in 0 until groupRail.childCount) {
            val child = groupRail.getChildAt(i)
            if (child != null && child.isFocusable) {
                child.nextFocusRightId = rightTargetId
            }
        }
        val focusTarget = pendingFocus ?: firstChannelFocusView
        pendingFocusChannelKey = ""
        if (focusTarget != null) {
            lastFocusedChannelView = focusTarget
            if (moveFocus) {
                focusTarget.post {
                    if (focusTarget.isAttachedToWindow) {
                        val scroll = channelScroll
                        if (scroll != null && focusTarget !== firstChannelFocusView) {
                            val viewH = scroll.height
                            val scrollY =
                                maxOf(0, focusTarget.top - maxOf(a.dp(72f), viewH / 3))
                            scroll.scrollTo(0, scrollY)
                        }
                        focusTarget.requestFocus()
                    }
                }
            }
        }
    }

    private fun scheduleChannelBatchAppend(
        batchSerial: Int,
        group: LiveCatalog.Group,
        orderKeys: List<String>,
        playing: LiveCatalog.Channel?,
        favs: Set<String>,
        startIndex: Int,
    ) {
        if (a.ui == null) return
        a.ui.postDelayed(
            {
                val dlg = dialog
                if (batchSerial != renderBatchSerial ||
                    dlg == null ||
                    !dlg.isShowing ||
                    a.isFinishing ||
                    a.isDestroyed
                ) {
                    return@postDelayed
                }
                val end = minOf(group.channels.size, startIndex + 60)
                for (i in startIndex until end) {
                    val ch = group.channels[i]
                    val orderKey = if (i < orderKeys.size) orderKeys[i] else ""
                    val isPlaying = ch === playing
                    val isFav = LivePreferences.isFavorite(favs, ch)
                    val row = buildChannelRow(group, ch, i, orderKey, isPlaying, isFav)
                    val lp = LinearLayout.LayoutParams(-1, a.dp(52f))
                    lp.bottomMargin = a.dp(2f)
                    channelList.addView(row, lp)
                }
                if (end < group.channels.size) {
                    scheduleChannelBatchAppend(batchSerial, group, orderKeys, playing, favs, end)
                }
            },
            24L,
        )
    }

    private fun buildChannelRow(
        group: LiveCatalog.Group,
        channel: LiveCatalog.Channel,
        index: Int,
        orderKey: String,
        isPlaying: Boolean,
        isFav: Boolean,
    ): LinearLayout {
        val isGrabbed = reorderMode && orderKey.isNotEmpty() && orderKey == reorderChannelKey
        val row = a.row()
        row.tag = "drawer-channel:$index"
        row.id = View.generateViewId()
        row.gravity = Gravity.CENTER_VERTICAL
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        row.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(row, false)
        row.setPadding(a.dp(6f), a.dp(6f), a.dp(10f), a.dp(6f))
        row.background =
            when {
                isGrabbed ->
                    TvSurface.rounded(
                        0x42FFFFFF,
                        a.dp(12f).toFloat(),
                        0xfff4f4f7.toInt(),
                        a.dp(2f),
                    )
                isPlaying -> playingIdleWash(11f)
                else -> null
            }

        // Glowing left vertical focus accent bar (visible on focus / playing)
        val focusBar = View(a)
        focusBar.background =
            if (isPlaying) TvSurface.rounded(0xfff4f4f7.toInt(), a.dp(999f).toFloat(), 0, 0) else null
        focusBar.alpha = if (isPlaying) 0.9f else 0f
        val fbLp = LinearLayout.LayoutParams(a.dp(3.5f), a.dp(26f))
        fbLp.rightMargin = a.dp(6f)
        row.addView(focusBar, fbLp)

        val numObj = globalChannelNumbers[channel]
        val numLabel = if (isPlaying) "▶" else (numObj?.toString() ?: "")
        val numTv =
            a.text(numLabel, 11f, if (isPlaying) 0xfff4f4f7.toInt() else 0x99d5d5d8.toInt())
        numTv.setTypeface(null, Typeface.BOLD)
        numTv.gravity = Gravity.CENTER
        applyDrawerShadow(
            numTv,
            a.dp(2f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xaa000000.toInt(),
        )
        row.addView(numTv, LinearLayout.LayoutParams(a.dp(24f), -2))

        val logoBox = FrameLayout(a)
        val hasRealLogo = channel.logo != null && channel.logo.trim().isNotEmpty()
        logoBox.background =
            if (hasRealLogo) {
                null
            } else {
                TvSurface.rounded(channelMonogramBgColor(channel.name), a.dp(9f).toFloat(), 0, 0)
            }
        val mono = a.text(LivePreferences.channelMonogram(channel.name), 11f, 0xfff5f5f8.toInt())
        mono.setTypeface(null, Typeface.BOLD)
        mono.gravity = Gravity.CENTER
        applyDrawerShadow(
            mono,
            a.dp(2f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0x88000000.toInt(),
        )
        logoBox.addView(mono, FrameLayout.LayoutParams(-1, -1))
        if (hasRealLogo) {
            val logo = ImageView(a)
            logo.scaleType = ImageView.ScaleType.FIT_CENTER
            logo.setPadding(a.dp(2f), a.dp(2f), a.dp(2f), a.dp(2f))
            logoBox.addView(logo, FrameLayout.LayoutParams(-1, -1))
            bindChannelLogo(a, logo, mono, channel.logo.trim())
        }
        val lLp = LinearLayout.LayoutParams(a.dp(34f), a.dp(34f))
        lLp.rightMargin = a.dp(10f)
        row.addView(logoBox, lLp)

        val info = a.vertical()
        val nameTv =
            a.text(
                (if (isFav) "★ " else "") + channel.name,
                13.5f,
                if (isPlaying) 0xffe5e5e8.toInt() else 0xeeffffff.toInt(),
            )
        nameTv.setTypeface(null, Typeface.BOLD)
        nameTv.isSingleLine = true
        nameTv.ellipsize = TextUtils.TruncateAt.END
        applyDrawerShadow(
            nameTv,
            a.dp(2.5f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xb8000000.toInt(),
        )
        info.addView(nameTv)

        val liveProg = findLiveProgram(channel)
        val nextProg = if (liveProg == null) findUpcomingProgram(channel) else null
        val recentSlotEpg =
            formatRecentTimeSlotEpg(
                liveProg,
                nextProg,
                channel.options["epg"],
                channel.options["epg-next"],
            )
        val epgText =
            when {
                isGrabbed -> "↕ 移动中 · 上下键调序"
                recentSlotEpg.isNotEmpty() -> recentSlotEpg
                channel.streams.size > 1 -> "${channel.streams.size} 条线路"
                else -> "实时直播"
            }
        val unfocusedSubColor =
            if (recentSlotEpg.isNotEmpty()) 0xd0e9e9ec.toInt() else 0x90d5d5d8.toInt()
        val subTv =
            a.text(epgText, 10.5f, if (isGrabbed) 0xfff5f5f7.toInt() else unfocusedSubColor)
        subTv.isSingleLine = true
        subTv.ellipsize = TextUtils.TruncateAt.END
        applyDrawerShadow(
            subTv,
            a.dp(2f).toFloat(),
            0f,
            a.dp(1f).toFloat(),
            0xaa000000.toInt(),
        )
        info.addView(subTv)

        val epgPct =
            if (liveProg != null) {
                LivePreferences.computeEpgProgress(
                    liveProg.startMs,
                    liveProg.stopMs,
                    System.currentTimeMillis(),
                )
            } else {
                -1f
            }
        var progFill: View? = null
        if (epgPct >= 0f && !isGrabbed) {
            val bar = a.row()
            bar.weightSum = 1f
            bar.background = TvSurface.rounded(0x28ffffff, a.dp(999f).toFloat(), 0, 0)
            progFill = View(a)
            progFill.background = TvSurface.rounded(0xaaf5f5f7.toInt(), a.dp(999f).toFloat(), 0, 0)
            val fillWeight = epgPct.coerceIn(0.03f, 1f)
            bar.addView(
                progFill,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, fillWeight),
            )
            val remainWeight = maxOf(0f, 1f - fillWeight)
            if (remainWeight > 0f) {
                bar.addView(
                    View(a),
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, remainWeight),
                )
            }
            val bLp = LinearLayout.LayoutParams(-1, a.dp(2.5f))
            bLp.topMargin = a.dp(3f)
            info.addView(bar, bLp)
        }
        row.addView(info, LinearLayout.LayoutParams(0, -2, 1f))

        val progFillRef = progFill
        a.pressFeedback(row)
        row.setOnClickListener {
            if (isGrabbed) {
                reorderMode = false
                reorderChannelKey = ""
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
                return@setOnClickListener
            }
            dialog?.let { if (it.isShowing) it.dismiss() }
            val src = a.liveSession?.source
            if (src != null && channel.streams.isNotEmpty()) {
                LiveController.playLive(a, src, channel, channel.streams[0])
            }
        }
        val menuAction = Runnable { showDrawerContextMenu(group, channel, index, orderKey) }
        val menuRelease = TvMenuAction.Release()
        row.setOnLongClickListener {
            menuAction.run()
            true
        }
        row.setOnFocusChangeListener { _, focused ->
            if (!focused) menuRelease.reset()
            if (isGrabbed) {
                TvSurface.applyRounded(
                    row,
                    if (focused) 0xfff4f4f7.toInt() else 0x42FFFFFF,
                    a.dp(12f).toFloat(),
                    if (focused) 0xffffffff.toInt() else 0xfff4f4f7.toInt(),
                    a.dp(2f),
                )
                nameTv.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
                subTv.setTextColor(if (focused) 0xff064e3b.toInt() else TvDesignTokens.TEXT_PRIMARY)
                numTv.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            } else {
                val focusAccent = if (isPlaying) 0xfff4f4f7.toInt() else 0xfff5f5f7.toInt()
                row.background =
                    when {
                        focused -> auroraFocusRibbon(12f, focusAccent)
                        isPlaying -> playingIdleWash(11f)
                        else -> null
                    }
                if (focused) {
                    val glowBar =
                        GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(Color.WHITE, focusAccent),
                        )
                    glowBar.cornerRadius = a.dp(999f).toFloat()
                    focusBar.background = glowBar
                    focusBar.alpha = 1f
                } else if (isPlaying) {
                    focusBar.background =
                        TvSurface.rounded(0xfff4f4f7.toInt(), a.dp(999f).toFloat(), 0, 0)
                    focusBar.alpha = 0.9f
                } else {
                    focusBar.background = null
                    focusBar.alpha = 0f
                }
                nameTv.setTextColor(
                    when {
                        focused -> Color.WHITE
                        isPlaying -> 0xffe5e5e8.toInt()
                        else -> 0xeeffffff.toInt()
                    },
                )
                subTv.setTextColor(
                    if (focused) {
                        if (isPlaying) 0xfff5f5f7.toInt() else 0xfff0f0f3.toInt()
                    } else {
                        unfocusedSubColor
                    },
                )
                numTv.setTextColor(
                    if (focused) {
                        if (isPlaying) 0xffececef.toInt() else Color.WHITE
                    } else {
                        if (isPlaying) 0xfff4f4f7.toInt() else 0x99d5d5d8.toInt()
                    },
                )
                mono.setTextColor(if (focused) Color.WHITE else 0xfff5f5f8.toInt())
                if (progFillRef != null) {
                    progFillRef.background =
                        TvSurface.rounded(
                            if (focused) Color.WHITE else 0xaaf5f5f7.toInt(),
                            a.dp(999f).toFloat(),
                            0,
                            0,
                        )
                }
                row.animate()
                    .translationX(if (focused) a.dp(4f).toFloat() else 0f)
                    .scaleX(if (focused) 1.015f else 1f)
                    .scaleY(if (focused) 1.015f else 1f)
                    .setDuration(if (a.reduced) 0L else 105L)
                    .start()
            }
            if (focused) {
                lastFocusedChannelView = row
                updateEpgPanel(channel, orderKey)
            }
        }
        row.setOnKeyListener { v, keyCode, event ->
            if (isGrabbed) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                        LivePreferences.reorderChannel(
                            a,
                            group.name,
                            group.channels,
                            index,
                            LivePreferences.ORDER_UP,
                        )
                        pendingFocusChannelKey = orderKey
                        rebuildAndRender()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        LivePreferences.reorderChannel(
                            a,
                            group.name,
                            group.channels,
                            index,
                            LivePreferences.ORDER_DOWN,
                        )
                        pendingFocusChannelKey = orderKey
                        rebuildAndRender()
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    ) {
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                        keyCode == KeyEvent.KEYCODE_ENTER
                    ) {
                        reorderMode = false
                        reorderChannelKey = ""
                        pendingFocusChannelKey = orderKey
                        rebuildAndRender()
                        return@setOnKeyListener true
                    }
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    if (!v.hasFocus() || !v.isShown) {
                        menuRelease.reset()
                        return@setOnKeyListener true
                    }
                    if (menuRelease.key(
                            event.action,
                            event.repeatCount,
                            event.downTime,
                            event.isCanceled,
                        )
                    ) {
                        menuAction.run()
                    }
                    return@setOnKeyListener true
                }
                menuRelease.reset()
                return@setOnKeyListener false
            }
            if ((keyCode == KeyEvent.KEYCODE_BOOKMARK ||
                    keyCode == KeyEvent.KEYCODE_PROG_YELLOW ||
                    keyCode == KeyEvent.KEYCODE_STAR) &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0
            ) {
                val nowFav = LivePreferences.toggleFavorite(a, channel)
                a.toast(if (nowFav) "★ 已收藏：${channel.name}" else "已取消收藏：${channel.name}")
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                event.action == KeyEvent.ACTION_DOWN &&
                activeGroupButton != null
            ) {
                menuRelease.reset()
                activeGroupButton?.requestFocus()
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                event.action == KeyEvent.ACTION_DOWN &&
                favActionBtn != null
            ) {
                menuRelease.reset()
                favActionBtn?.requestFocus()
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (!v.hasFocus() || !v.isShown) {
                    menuRelease.reset()
                    return@setOnKeyListener true
                }
                if (menuRelease.key(
                        event.action,
                        event.repeatCount,
                        event.downTime,
                        event.isCanceled,
                    )
                ) {
                    menuAction.run()
                }
                return@setOnKeyListener true
            }
            menuRelease.reset()
            false
        }
        return row
    }

    private fun findLiveProgram(channel: LiveCatalog.Channel?): LiveEpgService.Program? {
        val guide = a.liveSession?.epgGuide ?: return null
        if (channel == null) return null
        return guide.currentProgram(
            channel.id,
            channel.options["tvg-name"],
            channel.name,
            System.currentTimeMillis(),
        )
    }

    private fun findUpcomingProgram(channel: LiveCatalog.Channel?): LiveEpgService.Program? {
        val guide = a.liveSession?.epgGuide ?: return null
        if (channel == null) return null
        val list =
            guide.upcomingPrograms(
                channel.id,
                channel.options["tvg-name"],
                channel.name,
                System.currentTimeMillis(),
                1,
            )
        return if (list.isEmpty()) null else list[0]
    }

    private fun updateEpgPanel(channel: LiveCatalog.Channel?, orderKey: String?) {
        inspectedChannel = channel
        inspectedChannelOrderKey = orderKey ?: ""
        val titleView = epgChannelTitleView ?: return
        if (channel == null) {
            epgMonoView.text = "TV"
            epgMonoView.visibility = View.VISIBLE
            epgLogoView.setImageDrawable(null)
            epgLogoView.visibility = View.GONE
            epgFavBadgeView.visibility = View.GONE
            titleView.text = "选择频道"
            epgNowLabelView.text = "正在播出"
            epgNowTitleView.text = "暂无频道"
            epgProgressTrack.visibility = View.GONE
            epgNextLabelView.visibility = View.GONE
            epgNextTitleView.visibility = View.GONE
            epgStreamsMetaView.text = ""
            streamActionBtn.visibility = View.GONE
            return
        }
        epgMonoView.text = LivePreferences.channelMonogram(channel.name)
        bindChannelLogo(a, epgLogoView, epgMonoView, channel.logo)
        val fav = LivePreferences.isFavorite(LivePreferences.loadFavorites(a), channel)
        epgFavBadgeView.visibility = if (fav) View.VISIBLE else View.GONE
        favActionLabel?.text = if (fav) "★ 取消收藏" else "☆ 收藏频道"
        titleView.text = LivePreferences.stripChannelSpecTags(channel.name)

        val prog = findLiveProgram(channel)
        val inlineEpg = channel.options["epg"]
        when {
            prog != null && prog.title.isNotEmpty() -> {
                epgNowLabelView.text = "正在播出 · ${prog.timeRangeLabel()}"
                epgNowTitleView.text = prog.title
                val pct =
                    LivePreferences.computeEpgProgress(
                        prog.startMs,
                        prog.stopMs,
                        System.currentTimeMillis(),
                    )
                if (pct >= 0f) {
                    epgProgressTrack.visibility = View.VISIBLE
                    val trackW = a.dp(150f)
                    val flp = epgProgressFill.layoutParams
                    flp.width = maxOf(a.dp(4f), (trackW * pct).roundToInt())
                    epgProgressFill.layoutParams = flp
                } else {
                    epgProgressTrack.visibility = View.GONE
                }
            }
            !inlineEpg.isNullOrBlank() -> {
                epgNowLabelView.text = "正在播出"
                epgNowTitleView.text = inlineEpg.trim()
                epgProgressTrack.visibility = View.GONE
            }
            else -> {
                epgNowLabelView.text = "当前状态"
                epgNowTitleView.text = "实时直播中"
                epgProgressTrack.visibility = View.GONE
            }
        }

        val upcoming = findUpcomingProgram(channel)
        val nextEpg = channel.options["epg-next"]
        when {
            upcoming != null && upcoming.title.isNotEmpty() -> {
                epgNextLabelView.visibility = View.VISIBLE
                epgNextTitleView.visibility = View.VISIBLE
                val range = upcoming.timeRangeLabel()
                epgNextTitleView.text = if (range.isEmpty()) upcoming.title else "$range ${upcoming.title}"
            }
            !nextEpg.isNullOrBlank() -> {
                epgNextLabelView.visibility = View.VISIBLE
                epgNextTitleView.visibility = View.VISIBLE
                epgNextTitleView.text = nextEpg.trim()
            }
            else -> {
                epgNextLabelView.visibility = View.GONE
                epgNextTitleView.visibility = View.GONE
            }
        }

        epgStreamsMetaView.text =
            if (channel.streams.size > 1) "共 ${channel.streams.size} 条备选线路" else "单路直连"
        val showSwitchStream = channel === currentPlayingChannel() && channel.streams.size > 1
        streamActionBtn.visibility = if (showSwitchStream) View.VISIBLE else View.GONE
    }

    private fun showDrawerContextMenu(
        group: LiveCatalog.Group?,
        channel: LiveCatalog.Channel?,
        channelIdx: Int,
        orderKey: String,
    ) {
        if (channel == null || group == null) return
        val fav = LivePreferences.isFavorite(LivePreferences.loadFavorites(a), channel)
        val items = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        items.add(if (fav) "取消收藏此频道" else "★ 收藏到「收藏频道」")
        actions.add(
            Runnable {
                val nowFav = LivePreferences.toggleFavorite(a, channel)
                a.toast(if (nowFav) "★ 已收藏：${channel.name}" else "已取消收藏：${channel.name}")
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
            },
        )
        items.add(if (reorderMode) "完成频道排台" else "↕ 上下键调整频道顺序")
        actions.add(
            Runnable {
                reorderMode = !reorderMode
                reorderChannelKey = if (reorderMode) orderKey else ""
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
            },
        )
        items.add("⬆ 置顶此频道")
        actions.add(
            Runnable {
                LivePreferences.reorderChannel(
                    a,
                    group.name,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_TOP,
                )
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
            },
        )
        items.add("⬇ 置底此频道")
        actions.add(
            Runnable {
                LivePreferences.reorderChannel(
                    a,
                    group.name,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_BOTTOM,
                )
                pendingFocusChannelKey = orderKey
                rebuildAndRender()
            },
        )
        items.add("手机扫码拖动排台")
        actions.add(
            Runnable {
                showOrderQrDialog(
                    a,
                    group.name,
                    group.channels,
                    defaultGroupChannels(a, a.liveSession?.catalog, group.name, true),
                ) {
                    pendingFocusChannelKey = orderKey
                    rebuildAndRender()
                }
            },
        )
        items.add("↺ 恢复本组默认排序")
        actions.add(
            Runnable {
                LivePreferences.reorderChannel(
                    a,
                    group.name,
                    group.channels,
                    channelIdx,
                    LivePreferences.ORDER_RESET,
                )
                reorderMode = false
                reorderChannelKey = ""
                pendingFocusChannelKey = orderKey
                a.toast("已恢复「${group.name}」默认排序")
                rebuildAndRender()
            },
        )
        AppDialog.Builder(a)
            .setTitle(channel.name)
            .setItems(items.toTypedArray()) { _, which ->
                if (which in actions.indices) {
                    actions[which].run()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * Ephemeral LAN HTTP server for phone-based drag-and-drop channel ordering within a single
     * group. Enforces 128-bit hex token, 10-min TTL, LAN-peer restriction, Host/Origin validation,
     * and strict CSP headers.
     */
    class LiveOrderServer @Throws(IOException::class) constructor(
        lanHost: String?,
        groupName: String?,
        channels: List<LiveCatalog.Channel>?,
        defaultChannels: List<LiveCatalog.Channel>?,
        private val listener: Listener?,
    ) : Closeable {
        interface Listener {
            fun onOrderSaved(orderedKeys: List<String>)

            fun onOrderReset()
        }

        private val socket: ServerSocket
        private val host: String = if (lanHost.isNullOrBlank()) "127.0.0.1" else lanHost.trim()
        private val port: Int
        private val token: String
        private val expiresAtNanos: Long
        private val groupName: String = groupName ?: ""
        private val defaultKeys: MutableList<String>
        private val defaultNames: MutableList<String>
        private val currentKeys: MutableList<String>
        private val currentNames: MutableList<String>
        private val workers: KinoLanServerRuntime.Session

        @Volatile
        private var closed: Boolean = false

        @Throws(IOException::class)
        constructor(
            lanHost: String?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            listener: Listener?,
        ) : this(lanHost, groupName, channels, channels, listener)

        init {
            this.currentKeys = ArrayList(LivePreferences.assignGroupChannelKeys(channels))
            this.currentNames = ArrayList(channels?.size ?: 0)
            if (channels != null) {
                for (ch in channels) {
                    this.currentNames.add(ch?.name ?: "")
                }
            }
            val defSrc = if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels
            this.defaultKeys = ArrayList(LivePreferences.assignGroupChannelKeys(defSrc))
            this.defaultNames = ArrayList(defSrc?.size ?: 0)
            if (defSrc != null) {
                for (ch in defSrc) {
                    this.defaultNames.add(ch?.name ?: "")
                }
            }
            val rawToken = ByteArray(16)
            SecureRandom().nextBytes(rawToken)
            val tok = StringBuilder(32)
            for (b in rawToken) {
                val u = b.toInt() and 0xff
                tok.append(HEX_CHARS[u ushr 4])
                tok.append(HEX_CHARS[u and 0x0f])
            }
            this.token = tok.toString()
            this.expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)
            this.socket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
            this.port = this.socket.localPort
            this.workers = KinoLanServerRuntime.openSession("kino-live-order-http", 3, 0)
            val accept =
                Thread(
                    {
                        while (!closed) {
                            try {
                                val client = socket.accept()
                                try {
                                    workers.execute { handle(client) }
                                } catch (_: RejectedExecutionException) {
                                    try {
                                        client.close()
                                    } catch (_: IOException) {
                                    }
                                }
                            } catch (_: IOException) {
                                break
                            }
                        }
                    },
                    "live-order-accept",
                )
            accept.isDaemon = true
            accept.start()
        }

        fun url(): String = "http://$host:$port/live-order/$token"

        fun port(): Int = port

        private fun handle(client: Socket) {
            try {
                client.use { s ->
                    s.soTimeout = 8000
                    if (!ConfigTransferServer.isAllowedLanPeer(s.inetAddress)) {
                        writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}")
                        return
                    }
                    val input = s.getInputStream()
                    val out = s.getOutputStream()
                    val reqLine = ConfigTransferServer.line(input, 2048)
                    if (reqLine.isNullOrEmpty()) return
                    val parts = reqLine.split(' ')
                    if (parts.size < 2) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}")
                        return
                    }
                    val method = parts[0].trim()
                    var path = parts[1].trim()
                    val q = path.indexOf('?')
                    if (q >= 0) path = path.substring(0, q)

                    val headers = HashMap<String, String>()
                    for (i in 0 until 48) {
                        val h = ConfigTransferServer.line(input, 4096)
                        if (h.isNullOrEmpty()) break
                        val colon = h.indexOf(':')
                        if (colon > 0) {
                            headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                                h.substring(colon + 1).trim()
                        }
                    }
                    if (System.nanoTime() > expiresAtNanos) {
                        writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}")
                        return
                    }
                    val expectedHost = "$host:$port"
                    val reqHost = headers["host"]
                    if (reqHost != null &&
                        !reqHost.equals(expectedHost, ignoreCase = true) &&
                        !reqHost.equals("127.0.0.1:$port", ignoreCase = true) &&
                        !reqHost.equals("localhost:$port", ignoreCase = true)
                    ) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}")
                        return
                    }

                    val base = "/live-order/$token"
                    if (method == "GET" && path == base) {
                        writeHtml(out, 200, buildEditorHtml(base))
                        return
                    }
                    if (method == "POST" && (path == "$base/save" || path == "$base/reset")) {
                        val secFetch = headers["sec-fetch-site"]
                        if (secFetch != null &&
                            !secFetch.equals("same-origin", ignoreCase = true) &&
                            !secFetch.equals("none", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}")
                            return
                        }
                        val origin = headers["origin"]
                        if (origin != null &&
                            !origin.equals("http://$expectedHost", ignoreCase = true) &&
                            !origin.equals("http://127.0.0.1:$port", ignoreCase = true) &&
                            !origin.equals("http://localhost:$port", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}")
                            return
                        }
                        val len =
                            try {
                                headers["content-length"]?.trim()?.toInt() ?: 0
                            } catch (_: NumberFormatException) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}")
                                return
                            }
                        if (len < 0 || len > MAX_BODY) {
                            writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}")
                            return
                        }
                        val body = readExact(input, len)
                        if (path == "$base/reset") {
                            val resetItems: JSONArray
                            synchronized(this) {
                                currentKeys.clear()
                                currentKeys.addAll(defaultKeys)
                                currentNames.clear()
                                currentNames.addAll(defaultNames)
                                resetItems = buildItemsArray(currentKeys, currentNames)
                                listener?.onOrderReset()
                            }
                            val resp = JSONObject()
                            try {
                                resp.put("ok", true)
                                resp.put("items", resetItems)
                            } catch (_: Exception) {
                            }
                            writeJson(out, 200, resp.toString())
                            return
                        }
                        try {
                            val obj = JSONObject(body)
                            val arr = obj.optJSONArray("keys")
                            val keys = ArrayList<String>()
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val k = arr.optString(i, "").trim()
                                    if (k.isNotEmpty()) keys.add(k)
                                }
                            }
                            if (keys.isEmpty()) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"empty keys\"}")
                                return
                            }
                            var saved = false
                            synchronized(this) {
                                val remaining = LinkedHashMap<String, String>()
                                for (i in currentKeys.indices) {
                                    remaining[currentKeys[i]] =
                                        if (i < currentNames.size) currentNames[i] else ""
                                }
                                val nextKeys = ArrayList<String>()
                                val nextNames = ArrayList<String>()
                                var matchedAny = false
                                for (k in keys) {
                                    val nm = remaining.remove(k)
                                    if (nm != null) {
                                        matchedAny = true
                                        nextKeys.add(k)
                                        nextNames.add(nm)
                                    }
                                }
                                if (matchedAny) {
                                    for ((rk, rv) in remaining) {
                                        nextKeys.add(rk)
                                        nextNames.add(rv)
                                    }
                                    if (nextKeys.isNotEmpty()) {
                                        currentKeys.clear()
                                        currentKeys.addAll(nextKeys)
                                        currentNames.clear()
                                        currentNames.addAll(nextNames)
                                        listener?.onOrderSaved(ArrayList(nextKeys))
                                        saved = true
                                    }
                                }
                            }
                            if (!saved) {
                                writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_keys\"}")
                                return
                            }
                            writeJson(out, 200, "{\"ok\":true}")
                        } catch (_: Exception) {
                            writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_json\"}")
                        }
                        return
                    }
                    writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}")
                }
            } catch (_: IOException) {
            }
        }

        private fun buildEditorHtml(basePath: String): String {
            val items: JSONArray =
                synchronized(this) { buildItemsArray(currentKeys, currentNames) }
            val safeJson = items.toString().replace("</", "<\\/")
            val safeGroup =
                groupName.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>" +
                "<title>频道排台 · " + safeGroup + "</title><style>" +
                "*{box-sizing:border-box}body{margin:0;padding:16px 14px 88px;font-family:-apple-system,sans-serif;background:#0d0f14;color:#f5f5f7}" +
                ".hdr{font-size:18px;font-weight:700;margin:0 0 6px}.sub{font-size:12px;color:#98a6bd;margin:0 0 14px}" +
                ".row{display:flex;align-items:center;gap:8px;padding:10px 12px;margin-bottom:8px;border-radius:12px;background:#161c26}" +
                ".idx{width:24px;font-size:12px;color:#98a6bd;font-weight:700}.nm{flex:1;font-size:14px;font-weight:600;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}" +
                ".btn{padding:6px 10px;border-radius:8px;border:0;background:rgba(255,255,255,.12);color:#f5f5f7;font-size:13px;font-weight:700}" +
                ".bar{position:fixed;left:0;right:0;bottom:0;padding:12px 14px;background:rgba(13,15,20,.95);display:flex;gap:10px}" +
                ".pri{flex:1;height:42px;border-radius:10px;border:0;background:#f5f5f7;color:#0d0f14;font-size:15px;font-weight:700}" +
                ".sec{flex:0 0 104px;height:42px;border-radius:10px;border:0;background:rgba(255,255,255,.14);color:#f5f5f7;font-size:14px;font-weight:700}" +
                "</style></head><body><div class='hdr'>频道排台 · " + safeGroup +
                "</div><p class='sub'>点击 ↑ / ↓ / 置顶调整顺序，保存后实时同步到电视。</p>" +
                "<div id='list'></div>" +
                "<div class='bar'><button class='sec' id='resetBtn'>恢复默认</button>" +
                "<button class='pri' id='saveBtn'>保存到电视</button></div>" +
                "<script>const BASE='" + basePath + "';let items=" + safeJson +
                ";const el=document.getElementById('list');" +
                "function mv(i,j){if(j<0||j>=items.length||i===j)return;const [x]=items.splice(i,1);items.splice(j,0,x);render();sync();}" +
                "function render(){el.innerHTML='';items.forEach((it,i)=>{const r=document.createElement('div');r.className='row';" +
                "const n=document.createElement('div');n.className='idx';n.textContent=i+1;" +
                "const t=document.createElement('div');t.className='nm';t.textContent=it.name;" +
                "const top=document.createElement('button');top.className='btn';top.textContent='置顶';top.onclick=()=>mv(i,0);" +
                "const up=document.createElement('button');up.className='btn';up.textContent='↑';up.onclick=()=>mv(i,i-1);" +
                "const dn=document.createElement('button');dn.className='btn';dn.textContent='↓';dn.onclick=()=>mv(i,i+1);" +
                "r.append(n,t,top,up,dn);el.appendChild(r);});}" +
                "async function sync(){await fetch(BASE+'/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({keys:items.map(x=>x.key)})});}" +
                "document.getElementById('saveBtn').onclick=sync;" +
                "document.getElementById('resetBtn').onclick=async()=>{const res=await fetch(BASE+'/reset',{method:'POST'});if(res.ok){const data=await res.json();if(data&&Array.isArray(data.items)){items=data.items;render();}}};" +
                "render();</script></body></html>"
        }

        override fun close() {
            closed = true
            try {
                socket.close()
            } catch (_: IOException) {
            }
            workers.close()
        }

        companion object {
            const val TTL_MS: Long = 10 * 60 * 1000L
            private const val MAX_BODY: Int = 64 * 1024
            private const val CSP: String =
                "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                    "connect-src 'self'; frame-ancestors 'none'"
            private val HEX_CHARS = "0123456789abcdef".toCharArray()

            private fun buildItemsArray(keys: List<String>, names: List<String>): JSONArray {
                val items = JSONArray()
                for (i in keys.indices) {
                    try {
                        val o = JSONObject()
                        o.put("key", keys[i])
                        o.put("name", if (i < names.size) names[i] else "")
                        items.put(o)
                    } catch (_: Exception) {
                    }
                }
                return items
            }

            @Throws(IOException::class)
            private fun readExact(input: InputStream, length: Int): String {
                if (length <= 0) return ""
                val out = ByteArrayOutputStream(length)
                val buf = ByteArray(minOf(4096, length))
                var remaining = length
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, remaining))
                    if (n < 0) break
                    out.write(buf, 0, n)
                    remaining -= n
                }
                return String(out.toByteArray(), StandardCharsets.UTF_8)
            }

            @Throws(IOException::class)
            private fun writeHtml(out: OutputStream, code: Int, html: String) {
                val data = html.toByteArray(StandardCharsets.UTF_8)
                val head =
                    "HTTP/1.1 $code OK\r\n" +
                        "Content-Type: text/html; charset=utf-8\r\n" +
                        "Content-Length: ${data.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.US_ASCII))
                out.write(data)
                out.flush()
            }

            @Throws(IOException::class)
            private fun writeJson(out: OutputStream, code: Int, json: String) {
                val data = json.toByteArray(StandardCharsets.UTF_8)
                val status =
                    when (code) {
                        200 -> "OK"
                        403 -> "Forbidden"
                        else -> "Error"
                    }
                val head =
                    "HTTP/1.1 $code $status\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${data.size}\r\n" +
                        "Cache-Control: no-store\r\n" +
                        "Content-Security-Policy: $CSP\r\n" +
                        "Connection: close\r\n\r\n"
                out.write(head.toByteArray(StandardCharsets.US_ASCII))
                out.write(data)
                out.flush()
            }
        }
    }

    companion object {
        private var activeDrawerRef: WeakReference<TvLiveChannelDrawer>? = null

        @JvmStatic
        fun isShowing(): Boolean {
            if (com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.isShowing()) return true
            val active = activeDrawerRef?.get()
            return active != null && active.dialog != null && active.dialog!!.isShowing
        }

        @JvmStatic
        fun dismissIfShowing() {
            com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.dismissIfShowing()
            val active = activeDrawerRef?.get()
            if (active != null && active.dialog != null && active.dialog!!.isShowing) {
                active.dialog?.dismiss()
            }
        }

        @JvmStatic
        fun show(a: MainActivity?) {
            if (a == null || a.isFinishing || a.liveSession == null) return
            dismissIfShowing()
            if (a.isTvDevice()) {
                com.poixtig.kino.compose.KinoComposeLiveChannelDrawer.show(a)
                return
            }
            val drawer = TvLiveChannelDrawer(a)
            activeDrawerRef = WeakReference(drawer)
            drawer.open()
        }

        @JvmStatic
        fun channelMonogramBgColor(channelName: String?): Int =
            KinoLiveDrawerChannelUiSupport.channelMonogramBgColor(channelName)

        @JvmStatic
        fun bindChannelLogo(
            a: MainActivity?,
            logoView: ImageView?,
            monoView: TextView?,
            logoUrl: String?,
        ) {
            KinoLiveDrawerChannelUiSupport.bindChannelLogo(a, logoView, monoView, logoUrl)
        }

        @JvmStatic
        fun formatRecentTimeSlotEpg(
            nowProg: LiveEpgService.Program?,
            nextProg: LiveEpgService.Program?,
            inlineEpg: String?,
            inlineNextEpg: String?,
        ): String =
            KinoLiveDrawerChannelUiSupport.formatRecentTimeSlotEpg(
                nowProg,
                nextProg,
                inlineEpg,
                inlineNextEpg,
            )

        @JvmStatic
        fun defaultGroupChannels(
            a: MainActivity?,
            rawCatalog: LiveCatalog.Catalog?,
            groupName: String?,
        ): List<LiveCatalog.Channel> = defaultGroupChannels(a, rawCatalog, groupName, false)

        @JvmStatic
        fun defaultGroupChannels(
            a: MainActivity?,
            rawCatalog: LiveCatalog.Catalog?,
            groupName: String?,
            playableOnly: Boolean,
        ): List<LiveCatalog.Channel> =
            if (a == null) {
                emptyList()
            } else {
                KinoLiveDrawerChannelUiSupport.defaultGroupChannels(
                    a,
                    rawCatalog,
                    groupName,
                    playableOnly,
                ) ?: emptyList()
            }

        /** Shared LAN QR channel ordering dialog used by both [TvLiveScreen] and drawer. */
        @JvmStatic
        fun showOrderQrDialog(
            a: MainActivity?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            onChanged: Runnable?,
        ) {
            showOrderQrDialog(
                a,
                groupName,
                channels,
                defaultGroupChannels(a, a?.liveSession?.catalog, groupName),
                onChanged,
            )
        }

        @JvmStatic
        fun showOrderQrDialog(
            a: MainActivity?,
            groupName: String?,
            channels: List<LiveCatalog.Channel>?,
            defaultChannels: List<LiveCatalog.Channel>?,
            onChanged: Runnable?,
        ) {
            if (a == null || a.isFinishing || channels.isNullOrEmpty()) return
            val safeGroupName = groupName ?: ""
            val root = a.vertical()
            root.gravity = Gravity.CENTER_HORIZONTAL
            root.setPadding(a.dp(8f), a.dp(6f), a.dp(8f), a.dp(6f))

            val sub =
                a.text(
                    "手机与电视连接同一 Wi-Fi 后扫码，即可在手机网页拖动排序「$safeGroupName」并实时同步到电视。",
                    12.5f,
                    TvTheme.MUTED,
                )
            sub.gravity = Gravity.CENTER
            root.addView(sub, LinearLayout.LayoutParams(-1, -2))
            a.gap(root, 12)

            val qrImg = ImageView(a)
            val qrPx = a.dp(172f)
            val qrFrame = GradientDrawable()
            qrFrame.setColor(Color.WHITE)
            qrFrame.cornerRadius = a.dp(12f).toFloat()
            qrImg.background = qrFrame
            qrImg.setPadding(a.dp(8f), a.dp(8f), a.dp(8f), a.dp(8f))
            root.addView(qrImg, LinearLayout.LayoutParams(qrPx, qrPx))

            val urlTv = a.text("", 11f, 0xfff5f5f7.toInt())
            urlTv.gravity = Gravity.CENTER
            urlTv.setPadding(0, a.dp(8f), 0, a.dp(4f))
            root.addView(urlTv, LinearLayout.LayoutParams(-1, -2))

            val statusTv = a.text("等待手机连接…", 12f, 0xfff4f4f7.toInt())
            statusTv.gravity = Gravity.CENTER
            root.addView(statusTv, LinearLayout.LayoutParams(-1, -2))

            val serverRef = arrayOfNulls<LiveOrderServer>(1)
            try {
                val ip = PhoneConfigDialog.lanAddress()
                if (!ip.isNullOrEmpty()) {
                    val srv =
                        LiveOrderServer(
                            ip,
                            safeGroupName,
                            channels,
                            if (!defaultChannels.isNullOrEmpty()) defaultChannels else channels,
                            object : LiveOrderServer.Listener {
                                override fun onOrderSaved(orderedKeys: List<String>) {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.setGroupCustomOrderKeys(
                                            a,
                                            safeGroupName,
                                            orderedKeys,
                                        )
                                        statusTv.text = "已同步手机排台 ✓"
                                        onChanged?.run()
                                    }
                                }

                                override fun onOrderReset() {
                                    a.ui.post {
                                        if (a.isFinishing || a.isDestroyed) return@post
                                        LivePreferences.reorderChannel(
                                            a,
                                            safeGroupName,
                                            channels,
                                            0,
                                            LivePreferences.ORDER_RESET,
                                        )
                                        statusTv.text = "已恢复本组默认排序 ✓"
                                        onChanged?.run()
                                    }
                                }
                            },
                        )
                    serverRef[0] = srv
                    val companionToken =
                        KinoCompanionServer.registerActiveRoute("live", "直播频道管理", srv.port())
                    val companionUrl =
                        if (KinoCompanionServer.isRunning()) {
                            KinoCompanionServer.currentRouteUrl("live")
                        } else {
                            ""
                        }
                    val url = companionUrl.ifEmpty { srv.url() }
                    qrImg.tag = companionToken
                    val qr = TvQrInputHelper.renderQrBitmap(url, qrPx)
                    if (qr != null) qrImg.setImageBitmap(qr)
                    urlTv.text = url
                } else {
                    qrImg.visibility = View.GONE
                    urlTv.text = "未检测到局域网连接"
                    statusTv.text = "请先连接 Wi-Fi 或网线"
                    statusTv.setTextColor(TvTheme.MUTED)
                }
            } catch (_: Exception) {
                qrImg.visibility = View.GONE
                urlTv.text = "扫码服务启动失败"
                statusTv.text = "请使用遥控器上下键排台"
                statusTv.setTextColor(TvTheme.MUTED)
            }

            val qrDlg =
                AppDialog.Builder(a)
                    .setTitle("手机扫码排台 · $safeGroupName")
                    .setView(root)
                    .setPositiveButton("完成", null)
                    .create()
            qrDlg.setOnDismissListener {
                val tagToken = qrImg.tag
                if (tagToken is String) {
                    KinoCompanionServer.clearActiveRoute(tagToken)
                }
                serverRef[0]?.close()
                serverRef[0] = null
            }
            qrDlg.show()
        }
    }

    private fun applyDrawerShadow(
        view: TextView?,
        radius: Float,
        dx: Float,
        dy: Float,
        color: Int,
    ) {
        if (view != null && !TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(view, radius, dx, dy, color)
        }
    }
}

