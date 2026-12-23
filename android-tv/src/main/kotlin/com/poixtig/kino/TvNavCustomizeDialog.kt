// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * TV Navigation Bar customizer dialog: compact two-column layout with live top-bar preview, D-pad
 * reordering, iOS capsule visibility switches, vector edit-name icon buttons, and LAN phone QR
 * drag-and-drop editing via [NavCustomizeServer].
 */
internal object TvNavCustomizeDialog {
    @JvmField val DIALOG_MAX_WIDTH_DP: Int = 610

    private const val COL_MOVE = 0
    private const val COL_VIS = 1
    private const val COL_EDIT = 2

    @JvmStatic
    fun show(a: MainActivity?, onDone: Runnable?) {
        if (a == null || a.isFinishing) return
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeSystemToolModals.showNavCustomize(a, onDone)
            return
        }
        var state: List<TvNavConfig.Module> = TvNavConfig.load(a)
        var grabbed = -1

        val root = a.vertical()
        root.tag = "tv-nav-customize-root"
        root.clipChildren = false
        root.clipToPadding = false

        // 1. Compact inline live preview bar of the TV top navigation strip
        val previewBar = a.row()
        previewBar.gravity = Gravity.CENTER_VERTICAL
        previewBar.setPadding(a.dp(10f), a.dp(6f), a.dp(10f), a.dp(6f))
        previewBar.background =
            TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))

        val previewLabel = a.text("实时预览", 11f, TvDesignTokens.TEXT_TERTIARY)
        previewLabel.setTypeface(null, Typeface.BOLD)
        previewLabel.isSingleLine = true
        val plLp = LinearLayout.LayoutParams(-2, -2)
        plLp.rightMargin = a.dp(10f)
        previewBar.addView(previewLabel, plLp)

        val previewScroll = HorizontalScrollView(a)
        previewScroll.isFocusable = false
        previewScroll.isHorizontalScrollBarEnabled = false
        previewScroll.isHorizontalFadingEdgeEnabled = true
        previewScroll.setFadingEdgeLength(a.dp(16f))
        previewScroll.clipToPadding = false
        previewScroll.isFillViewport = true

        val previewStrip = a.row()
        previewStrip.tag = "tv-nav-preview-strip"
        previewStrip.gravity = Gravity.CENTER_VERTICAL
        previewScroll.addView(previewStrip, FrameLayout.LayoutParams(-2, -2))
        previewBar.addView(previewScroll, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(previewBar, LinearLayout.LayoutParams(-1, -2))

        a.gap(root, 6)

        // 2. Balanced compact two-column body: Left = module list; Right = height-matched QR card
        val columns = a.row()
        columns.gravity = Gravity.FILL_VERTICAL
        columns.clipChildren = false
        columns.clipToPadding = false

        val listCol = a.vertical()
        listCol.clipChildren = false
        listCol.clipToPadding = false

        val hintTv = a.text("确认抓取后 ↑↓ 排序 · 胶囊开关显隐 · 图标按钮改名", 10.5f, TvDesignTokens.TEXT_SECONDARY)
        hintTv.isSingleLine = true
        hintTv.ellipsize = TextUtils.TruncateAt.END
        hintTv.setPadding(a.dp(2f), 0, 0, a.dp(4f))
        listCol.addView(hintTv)

        val rowsHost = a.vertical()
        rowsHost.tag = "tv-nav-rows"
        rowsHost.clipChildren = false
        rowsHost.clipToPadding = false
        listCol.addView(rowsHost, LinearLayout.LayoutParams(-1, -2))

        val leftLp = LinearLayout.LayoutParams(0, -2, 1.24f)
        leftLp.rightMargin = a.dp(12f)
        columns.addView(listCol, leftLp)

        // Right column: vertically centered Phone QR card matching the module list height
        val qrCol = a.vertical()
        qrCol.tag = "tv-nav-qr-card"
        qrCol.gravity = Gravity.CENTER
        qrCol.setPadding(a.dp(12f), a.dp(12f), a.dp(12f), a.dp(12f))
        qrCol.background =
            TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(14f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))

        val qrTitle = a.text("手机扫码编辑", 13.5f, MainActivity.WHITE)
        qrTitle.setTypeface(null, Typeface.BOLD)
        qrTitle.gravity = Gravity.CENTER
        qrCol.addView(qrTitle, LinearLayout.LayoutParams(-1, -2))

        val qrSub = a.text("同 Wi-Fi 下扫码拖动排序\n一键切换显隐与改名", 10.5f, MainActivity.MUTED)
        qrSub.gravity = Gravity.CENTER
        qrSub.setLineSpacing(a.dp(2f).toFloat(), 1f)
        qrSub.setPadding(0, a.dp(4f), 0, a.dp(9f))
        qrCol.addView(qrSub, LinearLayout.LayoutParams(-1, -2))

        val qrImg = ImageView(a)
        qrImg.scaleType = ImageView.ScaleType.FIT_CENTER
        val qrPx = a.dp(136f)
        val qrFrame = GradientDrawable()
        qrFrame.setColor(0xffffffff.toInt())
        qrFrame.cornerRadius = a.dp(10f).toFloat()
        qrImg.background = qrFrame
        qrImg.setPadding(a.dp(6f), a.dp(6f), a.dp(6f), a.dp(6f))
        qrCol.addView(qrImg, LinearLayout.LayoutParams(qrPx, qrPx))

        val qrUrlTv = a.text("", 10f, 0xffd1d5db.toInt())
        qrUrlTv.gravity = Gravity.CENTER
        qrUrlTv.isSingleLine = true
        qrUrlTv.ellipsize = TextUtils.TruncateAt.MIDDLE
        qrUrlTv.setPadding(0, a.dp(8f), 0, a.dp(5f))
        qrCol.addView(qrUrlTv, LinearLayout.LayoutParams(-1, -2))

        val qrStatusTv = a.text("等待手机连接…", 10.5f, 0xFFF2F4F8.toInt())
        qrStatusTv.gravity = Gravity.CENTER
        qrStatusTv.setPadding(a.dp(10f), a.dp(3f), a.dp(10f), a.dp(3f))
        qrStatusTv.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(99f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
        qrCol.addView(qrStatusTv, LinearLayout.LayoutParams(-2, -2))

        columns.addView(
            qrCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.94f),
        )
        root.addView(columns, LinearLayout.LayoutParams(-1, -2))

        val renderPreview = {
            val mods = state
            previewStrip.removeAllViews()
            var chipIdx = 0
            for (m in mods) {
                if (!m.visible) continue
                val chip =
                    a.text(
                        m.label,
                        11f,
                        if (chipIdx == 0) 0xff0d121a.toInt() else MainActivity.WHITE,
                    )
                chip.isSingleLine = true
                chip.setTypeface(null, Typeface.BOLD)
                chip.setPadding(a.dp(8f), a.dp(3f), a.dp(8f), a.dp(3f))
                val cb = GradientDrawable()
                cb.setColor(if (chipIdx == 0) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_MID)
                cb.setStroke(maxOf(1, a.dp(1f)), if (chipIdx == 0) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE)
                cb.cornerRadius = a.dp(99f).toFloat()
                chip.background = cb
                val clp = LinearLayout.LayoutParams(-2, -2)
                if (chipIdx > 0) clp.leftMargin = a.dp(5f)
                previewStrip.addView(chip, clp)
                chipIdx++
            }
        }

        var pendingFocusRow = -1
        var pendingFocusCol = COL_MOVE
        lateinit var renderAll: () -> Unit

        renderAll = {
            val mods = state
            renderPreview()

            rowsHost.removeAllViews()
            val rowHeightPx = a.dp(29f)
            val switchColW = a.dp(48f)
            val editBtnSize = a.dp(29f)

            val moveFocusViews = ArrayList<View>(mods.size)
            val visFocusViews = ArrayList<View?>(mods.size)
            val editFocusViews = ArrayList<View>(mods.size)

            for (i in mods.indices) {
                val idx = i
                val m = mods[i]
                val isGrabbed = grabbed == idx

                val row = a.row()
                row.gravity = Gravity.CENTER_VERTICAL
                row.clipChildren = false
                row.clipToPadding = false
                val rlp = LinearLayout.LayoutParams(-1, -2)
                if (i > 0) rlp.topMargin = a.dp(3f)

                val moveBtn = Button(a)
                moveBtn.isAllCaps = false
                moveBtn.id = View.generateViewId()
                moveBtn.tag = "nav-custom-row:${m.key}"
                moveBtn.text = formatRowTitle(idx, m, isGrabbed)
                moveBtn.alpha = if (m.visible) 1f else 0.52f
                moveBtn.textSize = 12f
                moveBtn.isSingleLine = true
                moveBtn.ellipsize = TextUtils.TruncateAt.END
                moveBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                moveBtn.setPadding(a.dp(11f), 0, a.dp(10f), 0)
                moveBtn.minHeight = rowHeightPx
                moveBtn.minimumHeight = rowHeightPx
                moveBtn.isFocusable = true
                moveBtn.isFocusableInTouchMode = true
                styleRowBtn(a, moveBtn, false, isGrabbed)
                moveBtn.setOnFocusChangeListener { _, focused ->
                    styleRowBtn(a, moveBtn, focused, grabbed == idx)
                }
                moveBtn.setOnClickListener {
                    grabbed = if (grabbed == idx) -1 else idx
                    pendingFocusRow = idx
                    pendingFocusCol = COL_MOVE
                    renderAll()
                }
                moveBtn.setOnKeyListener { _, keyCode, event ->
                    if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                    if (grabbed == idx) {
                        if ((keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                                keyCode == KeyEvent.KEYCODE_DPAD_UP) && idx > 0
                        ) {
                            state = TvNavConfig.move(state, idx, idx - 1)
                            TvNavConfig.save(a, state)
                            grabbed = idx - 1
                            pendingFocusRow = idx - 1
                            pendingFocusCol = COL_MOVE
                            renderAll()
                            return@setOnKeyListener true
                        }
                        if ((keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                                keyCode == KeyEvent.KEYCODE_DPAD_DOWN) && idx < state.size - 1
                        ) {
                            state = TvNavConfig.move(state, idx, idx + 1)
                            TvNavConfig.save(a, state)
                            grabbed = idx + 1
                            pendingFocusRow = idx + 1
                            pendingFocusCol = COL_MOVE
                            renderAll()
                            return@setOnKeyListener true
                        }
                        if (keyCode == KeyEvent.KEYCODE_BACK) {
                            grabbed = -1
                            pendingFocusRow = idx
                            pendingFocusCol = COL_MOVE
                            renderAll()
                            return@setOnKeyListener true
                        }
                    }
                    false
                }
                val mbLp = LinearLayout.LayoutParams(0, rowHeightPx, 1f)
                mbLp.rightMargin = a.dp(6f)
                row.addView(moveBtn, mbLp)
                moveFocusViews.add(moveBtn)

                // Column 2: iOS capsule toggle switch (or aligned "常驻" badge for locked items)
                val locked = TvNavConfig.isAlwaysVisible(m.key)
                var visWrap: FrameLayout? = null
                if (!locked) {
                    val wrap = FrameLayout(a)
                    wrap.id = View.generateViewId()
                    wrap.tag = "nav-custom-vis:${m.key}"
                    wrap.contentDescription = m.label + (if (m.visible) " 显示" else " 隐藏")
                    wrap.isFocusable = true
                    wrap.isFocusableInTouchMode = true
                    wrap.isClickable = true
                    UiCompat.setDefaultFocusHighlightEnabled(wrap, false)

                    val iosSwitch = MobileShell.IosSwitchView(a, m.visible)
                    wrap.addView(
                        iosSwitch,
                        FrameLayout.LayoutParams(a.dp(40f), a.dp(23f), Gravity.CENTER),
                    )
                    styleSwitchCapsule(a, wrap, false)
                    wrap.setOnFocusChangeListener { _, focused -> styleSwitchCapsule(a, wrap, focused) }
                    wrap.setOnClickListener {
                        val nextVisible = !iosSwitch.isChecked()
                        iosSwitch.setChecked(nextVisible, !a.reduced)
                        state = TvNavConfig.setVisible(state, m.key, nextVisible)
                        TvNavConfig.save(a, state)
                        val updatedMod = findModuleByKey(state, m.key)
                        if (updatedMod != null) {
                            moveBtn.text = formatRowTitle(idx, updatedMod, grabbed == idx)
                            moveBtn.alpha = if (updatedMod.visible) 1f else 0.52f
                            wrap.contentDescription =
                                updatedMod.label + (if (updatedMod.visible) " 显示" else " 隐藏")
                        }
                        renderPreview()
                    }
                    val vlp = LinearLayout.LayoutParams(switchColW, rowHeightPx)
                    vlp.rightMargin = a.dp(6f)
                    row.addView(wrap, vlp)
                    visFocusViews.add(wrap)
                    visWrap = wrap
                } else {
                    val lockSlot = FrameLayout(a)
                    lockSlot.isFocusable = false
                    lockSlot.isClickable = false
                    val lockBadge = a.text("常驻", 10.5f, TvDesignTokens.TEXT_SECONDARY)
                    lockBadge.gravity = Gravity.CENTER
                    lockBadge.isSingleLine = true
                    lockBadge.setPadding(a.dp(8f), a.dp(2f), a.dp(8f), a.dp(2f))
                    lockBadge.background =
                        TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(99f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
                    lockSlot.addView(lockBadge, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                    val lockLp = LinearLayout.LayoutParams(switchColW, rowHeightPx)
                    lockLp.rightMargin = a.dp(6f)
                    row.addView(lockSlot, lockLp)
                    visFocusViews.add(null)
                }

                // Column 3: Crisp vector pencil edit icon button
                val editBtn = EditIconButton(a)
                editBtn.id = View.generateViewId()
                editBtn.tag = "nav-custom-edit:${m.key}"
                editBtn.contentDescription = "编辑「${m.label}」名称"
                editBtn.setOnClickListener {
                    val currentMod = findModuleByKey(state, m.key)
                    showRenameDialog(a, currentMod ?: m) { newName ->
                        state = TvNavConfig.rename(state, m.key, newName)
                        TvNavConfig.save(a, state)
                        pendingFocusRow = idx
                        pendingFocusCol = COL_EDIT
                        renderAll()
                    }
                }
                row.addView(editBtn, LinearLayout.LayoutParams(editBtnSize, rowHeightPx))
                editFocusViews.add(editBtn)

                if (visWrap != null) {
                    moveBtn.nextFocusRightId = visWrap.id
                    visWrap.nextFocusLeftId = moveBtn.id
                    visWrap.nextFocusRightId = editBtn.id
                    editBtn.nextFocusLeftId = visWrap.id
                } else {
                    moveBtn.nextFocusRightId = editBtn.id
                    editBtn.nextFocusLeftId = moveBtn.id
                }
                rowsHost.addView(row, rlp)
            }

            // Wire vertical 2D D-pad continuity along each column (skipping locked badges in switch rail)
            for (i in mods.indices) {
                val mv = moveFocusViews[i]
                val ed = editFocusViews[i]
                if (i > 0) {
                    mv.nextFocusUpId = moveFocusViews[i - 1].id
                    ed.nextFocusUpId = editFocusViews[i - 1].id
                }
                if (i + 1 < mods.size) {
                    mv.nextFocusDownId = moveFocusViews[i + 1].id
                    ed.nextFocusDownId = editFocusViews[i + 1].id
                }
                val sw = visFocusViews[i]
                if (sw != null) {
                    for (up in i - 1 downTo 0) {
                        val targetUp = visFocusViews[up]
                        if (targetUp != null) {
                            sw.nextFocusUpId = targetUp.id
                            break
                        }
                    }
                    for (dn in i + 1 until mods.size) {
                        val targetDn = visFocusViews[dn]
                        if (targetDn != null) {
                            sw.nextFocusDownId = targetDn.id
                            break
                        }
                    }
                }
            }

            if (pendingFocusRow >= 0 && pendingFocusRow < moveFocusViews.size) {
                val r = pendingFocusRow
                val c = pendingFocusCol
                val target =
                    when {
                        c == COL_VIS && visFocusViews[r] != null -> visFocusViews[r]!!
                        c == COL_EDIT -> editFocusViews[r]
                        else -> moveFocusViews[r]
                    }
                pendingFocusRow = -1
                pendingFocusCol = COL_MOVE
                target.post { target.requestFocus() }
            }
        }

        // Start LAN QR Server
        var server: NavCustomizeServer? = null
        var companionToken = ""
        try {
            val ip = PhoneConfigDialog.lanAddress()
            if (!ip.isNullOrEmpty()) {
                val srv =
                    NavCustomizeServer(
                        ip,
                        object : NavCustomizeServer.Listener {
                            override fun currentModules(): List<TvNavConfig.Module> = state

                            override fun onModulesSaved(updated: List<TvNavConfig.Module>) {
                                a.ui.post {
                                    if (a.isFinishing) return@post
                                    state = updated
                                    TvNavConfig.save(a, updated)
                                    qrStatusTv.text = "已同步手机修改 ✓"
                                    renderAll()
                                }
                            }

                            override fun onModulesReset(defaults: List<TvNavConfig.Module>) {
                                a.ui.post {
                                    if (a.isFinishing) return@post
                                    state = defaults
                                    TvNavConfig.reset(a)
                                    qrStatusTv.text = "已同步恢复默认 ✓"
                                    renderAll()
                                }
                            }
                        },
                    )
                server = srv
                companionToken =
                    KinoCompanionServer.registerActiveRoute("nav", "导航栏自定义排序", srv.port())
                val companionUrl =
                    if (KinoCompanionServer.isRunning()) {
                        KinoCompanionServer.currentRouteUrl("nav")
                    } else {
                        ""
                    }
                val url = if (companionUrl.isNotEmpty()) companionUrl else srv.url()
                val qr = TvQrInputHelper.renderQrBitmap(url, qrPx)
                if (qr != null) qrImg.setImageBitmap(qr)
                qrUrlTv.text = url
            } else {
                qrImg.visibility = View.GONE
                qrUrlTv.text = "未检测到局域网连接"
                qrStatusTv.text = "请连接 Wi-Fi 或网线"
                qrStatusTv.setTextColor(MainActivity.MUTED)
            }
        } catch (_: Exception) {
            qrImg.visibility = View.GONE
            qrUrlTv.text = "手机服务暂不可用"
            qrStatusTv.text = "仍可用遥控器调整"
            qrStatusTv.setTextColor(MainActivity.MUTED)
        }

        renderAll()

        val dlg =
            AppDialog.Builder(a)
                .setTitle("自定义导航栏顺序与名称")
                .setWide(true)
                .setMaxWidthDp(DIALOG_MAX_WIDTH_DP)
                .setView(root)
                .setNeutralButton("恢复默认") { _, _ ->
                    TvNavConfig.reset(a)
                    a.toast("已恢复默认导航栏")
                }
                .setPositiveButton("完成", null)
                .create()
        dlg.setOnDismissListener {
            if (companionToken.isNotEmpty()) {
                KinoCompanionServer.clearActiveRoute(companionToken)
                companionToken = ""
            }
            server?.close()
            server = null
            onDone?.run()
        }
        dlg.show()
    }

    private fun findModuleByKey(mods: List<TvNavConfig.Module>, key: String): TvNavConfig.Module? =
        KinoNavCustomizeDialogUiSupport.findModuleByKey(mods, key)

    private fun formatRowTitle(idx: Int, m: TvNavConfig.Module, isGrabbed: Boolean): String =
        KinoNavCustomizeDialogUiSupport.formatRowTitle(idx, m, isGrabbed)

    private fun showRenameDialog(
        a: MainActivity,
        module: TvNavConfig.Module,
        onConfirm: MainActivity.Done<String>,
    ) {
        KinoNavCustomizeDialogUiSupport.showRenameDialog(a, module, onConfirm)
    }

    private fun styleRowBtn(a: MainActivity, btn: Button, focused: Boolean, grabbed: Boolean) {
        KinoNavCustomizeDialogUiSupport.styleRowBtn(a, btn, focused, grabbed)
    }

    private fun styleSwitchCapsule(a: MainActivity, wrap: View, focused: Boolean) {
        KinoNavCustomizeDialogUiSupport.styleSwitchCapsule(a, wrap, focused)
    }

    /** Compact rounded vector pencil icon button for editing a navigation module's label. */
    internal class EditIconButton(private val a: MainActivity) : View(a) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bounds = RectF()
        private val pencilPath = Path()
        private var focused = false

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            strokePaint.style = Paint.Style.STROKE
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeCap = Paint.Cap.ROUND
            iconPaint.strokeJoin = Paint.Join.ROUND
            setOnFocusChangeListener { _, hasFocus ->
                focused = hasFocus
                scaleX = if (hasFocus) 1.07f else 1f
                scaleY = if (hasFocus) 1.07f else 1f
                invalidate()
            }
        }

        override fun onDraw(c: Canvas) {
            KinoNavCustomizeDialogUiSupport.drawEditIcon(
                a,
                c,
                width.toFloat(),
                height.toFloat(),
                focused,
                bgPaint,
                strokePaint,
                iconPaint,
                bounds,
                pencilPath,
            )
        }
    }
}
