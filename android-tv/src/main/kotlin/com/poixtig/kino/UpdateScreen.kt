// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.poixtig.kino.compose.KinoComposeHostBridge
import com.poixtig.kino.compose.KinoComposeUpdateScreen
import com.poixtig.kino.compose.KinoComposeUpdateUiState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayList
import java.util.Locale

/**
 * iOS Software Update (`通用 -> 软件更新`) inspired update center for Android Mobile and Android TV.
 * Prioritizes the mirror station for both metadata feeds and APK packages with automatic GitHub
 * fallback and SHA-256 + signature verification before installation.
 */
internal class UpdateScreen(
    @JvmField val a: MainActivity,
) {
    @JvmField val updates: UpdateManager = UpdateManager.get(a)
    @JvmField var status: TextView? = null
    private var heroVersionTitle: TextView? = null
    private var heroMetaSubtitle: TextView? = null
    private var notesHeading: TextView? = null
    private var notesCountBadge: TextView? = null
    private var notesBody: TextView? = null
    private var viewAllNotesBtn: Button? = null
    private var progressWrap: View? = null
    private var progressFill: View? = null
    private var progressPercentView: TextView? = null
    private var primaryBtn: Button? = null
    private var secondaryActionBtn: Button? = null
    private var modeValueView: TextView? = null
    private var channelValueView: TextView? = null
    private var currentRawNotes: String = ""
    private var composeUiState: MutableState<KinoComposeUpdateUiState>? = null
    private var composeHostView: View? = null

    internal class PreviewNotes(
        overview: String?,
        @JvmField val previewItems: List<String>,
        @JvmField val totalItems: Int,
        @JvmField val hiddenItems: Int,
    ) {
        @JvmField val overview: String = overview ?: ""
    }

    private fun cardSurface(
        topColor: Int,
        bottomColor: Int,
        radiusDp: Float,
        stroke: Int,
    ): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(topColor, bottomColor),
        ).apply {
            cornerRadius = a.dp(radiusDp).toFloat()
            if (stroke != 0) {
                setStroke(Math.max(1, a.dp(0.8f)), stroke)
            }
        }
    }

    fun show() {
        a.renderPage("", "")
        a.updateScreen = this
        val stateHolder = mutableStateOf(buildComposeUiState())
        composeUiState = stateHolder
        a.scroll?.visibility = View.GONE
        val composeView =
            KinoComposeHostBridge.createComposeView(a.asActivity()) {
                KinoComposeUpdateScreen(
                    state = stateHolder.value,
                    onPrimaryClick = {
                        when {
                            updates.busy -> updates.cancel()
                            updates.ready() -> install()
                            updates.available != null -> updates.download()
                            else -> updates.check(true)
                        }
                    },
                    onSecondaryClick = {
                        if (updates.busy) updates.cancel() else updates.check(true)
                    },
                    onViewAllNotesClick = { showFullReleaseNotesDialog() },
                    onModeClick = { mode() },
                    onInstallClick = { install() },
                    onChannelClick = { channelDialog() },
                )
            }
        composeHostView = composeView
        a.root?.addView(composeView, FrameLayout.LayoutParams(-1, -1))
        a.tvInitialFocus = composeView
        refresh()
    }

    private fun buildComposeUiState(): KinoComposeUpdateUiState {
        val installedVer = UpdateManager.installedVersion(a)
        val tv = a.isTvDevice()
        val platformLabel = if (tv) "Android TV 端" else "Android 手机端"
        val rel = updates.available
        val chShort = KinoUpdateScreenPolicySupport.channelShortName(updates.channel())
        val chFull = KinoUpdateScreenPolicySupport.channelName(updates.channel())

        val heroVer = if (rel != null) "版本 ${rel.version}" else "版本 $installedVer"
        val heroMeta =
            if (rel != null && rel.size > 0) {
                val sizeMb = String.format(Locale.US, "%.1f MB", rel.size / (1024f * 1024f))
                val relTag = if (rel.preview) "测试版可用" else "新版本可用"
                "$platformLabel · $relTag · $sizeMb"
            } else {
                "$platformLabel · $chFull · 已安装 $installedVer"
            }

        val statusStr =
            "当前版本 $installedVer · $chShort\n" +
                updates.message +
                (if (updates.percent >= 0) " · ${updates.percent}%" else "") +
                "\n" +
                modeName(updates.mode())

        val relVer = rel?.version
        val primaryLabel =
            if (!updates.busy && rel == null && updates.lastCheckFailed) {
                "重试检查更新"
            } else {
                resolvePrimaryButtonLabel(updates.busy, updates.downloading, updates.ready(), relVer, tv)
            }
        val showSecondary = !updates.busy && rel != null

        currentRawNotes = rel?.notes ?: ""
        val notesHead: String
        val notesBadge: String
        val notesList: List<String>
        val viewAllLabel: String
        if (rel != null && !rel.notes.isNullOrBlank()) {
            val preview = buildPreviewData(rel.notes, TV_PREVIEW_MAX_ITEMS)
            notesHead = "版本 ${rel.version} 更新亮点"
            notesBadge = if (preview.totalItems > 0) "共 ${preview.totalItems} 项" else ""
            val items = ArrayList<String>()
            if (preview.overview.isNotBlank()) items.add(preview.overview)
            for (p in preview.previewItems) items.add("• $p")
            notesList = items
            viewAllLabel =
                if (preview.hiddenItems > 0) {
                    "查看全部更新内容（共 ${preview.totalItems} 项） ›"
                } else {
                    "查看完整更新日志  ›"
                }
        } else {
            notesHead = "版本特性与安全保障"
            notesBadge = ""
            notesList =
                listOf(
                    "• 镜像站优先加速：检查更新与下载 APK 均优先拉取镜像站资源，异常时自动切换 GitHub",
                    "• 平台独立演进：手机端与电视端按各自平台节奏独立发布版本号",
                    "• 完整性与签名保护：安装前严格校验 SHA-256 与应用签名，覆盖升级保留全部来源配置与历史记录",
                )
            viewAllLabel = "查看更新说明详情  ›"
        }

        return KinoComposeUpdateUiState(
            heroVersionTitle = heroVer,
            heroMetaSubtitle = heroMeta,
            statusText = statusStr,
            showProgress = updates.busy && updates.percent >= 0,
            progressPercent = Math.max(0, Math.min(100, updates.percent)),
            primaryButtonLabel = primaryLabel,
            showSecondaryButton = showSecondary,
            secondaryButtonLabel = "重新检查",
            notesHeading = notesHead,
            notesCountBadge = notesBadge,
            notesItems = notesList,
            viewAllNotesLabel = viewAllLabel,
            modeLabel = "${modeName(updates.mode())}  ›",
            channelLabel = "$chShort  ›",
        )
    }

    private fun showTvLayout() {
        notesCountBadge = null
        viewAllNotesBtn = null

        // Compact Top Title Bar
        val titleRow = a.row()
        titleRow.gravity = Gravity.CENTER_VERTICAL
        val heading = a.text("软件更新", 28f, MainActivity.WHITE)
        heading.setTypeface(null, Typeface.BOLD)
        titleRow.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))

        val mirrorBadge = a.text("镜像站优先 · 自动校验签名", 12f, 0xfff4f4f7.toInt())
        mirrorBadge.setTypeface(null, Typeface.BOLD)
        mirrorBadge.setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
        mirrorBadge.background = cardSurface(TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.SURFACE_GLASS_LOW, 999f, TvDesignTokens.STROKE_SPECULAR)
        titleRow.addView(mirrorBadge, LinearLayout.LayoutParams(-2, -2))
        a.body!!.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
        a.gap(a.body!!, 16)

        // Two-Column Living-Room Dashboard: Left = Version & Actions, Right = Compact Changelog
        val splitRow = a.row()
        splitRow.gravity = Gravity.TOP
        splitRow.clipChildren = false
        splitRow.clipToPadding = false

        // LEFT COLUMN: Hero Version + Status + Download Progress + Primary CTA
        val leftCard = a.vertical()
        leftCard.tag = "update-tv-hero"
        leftCard.setPadding(a.dp(22f), a.dp(20f), a.dp(22f), a.dp(20f))
        leftCard.background = cardSurface(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM, 22f, TvDesignTokens.STROKE_HAIRLINE)

        val headerRow = a.row()
        headerRow.gravity = Gravity.CENTER_VERTICAL
        val titleCol = a.vertical()
        val hv = a.text("当前版本 ${UpdateManager.installedVersion(a)}", 19f, TvDesignTokens.TEXT_PRIMARY)
        hv.setTypeface(null, Typeface.BOLD)
        hv.isSingleLine = true
        hv.ellipsize = TextUtils.TruncateAt.END
        TvDesignTokens.applyTabularNums(hv)
        titleCol.addView(hv)
        heroVersionTitle = hv

        val hm = a.text("Android TV 端 · ${KinoUpdateScreenPolicySupport.channelName(updates.channel())}", 12.5f, 0xffa4a4a7.toInt())
        hm.setPadding(0, a.dp(3f), 0, 0)
        hm.isSingleLine = true
        hm.ellipsize = TextUtils.TruncateAt.END
        titleCol.addView(hm)
        heroMetaSubtitle = hm
        headerRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))
        leftCard.addView(headerRow, LinearLayout.LayoutParams(-1, -2))

        val st = a.text("", 12.5f, 0xfff4f4f7.toInt())
        st.tag = "update-status"
        st.setPadding(0, a.dp(12f), 0, 0)
        st.setLineSpacing(a.dp(3f).toFloat(), 1f)
        leftCard.addView(st, LinearLayout.LayoutParams(-1, -2))
        status = st

        // Download progress bar (shown when busy && percent >= 0)
        val progContainer = a.vertical()
        progContainer.setPadding(0, a.dp(14f), 0, 0)
        val progLabelRow = a.row()
        progLabelRow.gravity = Gravity.CENTER_VERTICAL
        val progTitle = a.text("正在传输安装包…", 12f, MainActivity.MUTED)
        progLabelRow.addView(progTitle, LinearLayout.LayoutParams(0, -2, 1f))
        val pctView = a.text("0%", 12f, TvDesignTokens.TEXT_PRIMARY)
        pctView.setTypeface(null, Typeface.BOLD)
        TvDesignTokens.applyTabularNums(pctView)
        progLabelRow.addView(pctView, LinearLayout.LayoutParams(-2, -2))
        progressPercentView = pctView
        progContainer.addView(progLabelRow, LinearLayout.LayoutParams(-1, -2))
        a.gap(progContainer, 6)
        val track = FrameLayout(a)
        track.background = a.bg(0x33ffffff, 999f)
        val fill = View(a)
        fill.background = a.bg(0xfff5f5f7.toInt(), 999f)
        track.addView(fill, FrameLayout.LayoutParams(0, a.dp(6f), Gravity.LEFT))
        progressFill = fill
        progContainer.addView(track, LinearLayout.LayoutParams(-1, a.dp(6f)))
        progContainer.visibility = View.GONE
        progressWrap = progContainer
        leftCard.addView(progContainer, LinearLayout.LayoutParams(-1, -2))

        a.gap(leftCard, 14)
        leftCard.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))

        val leftActionRow = a.row()
        leftActionRow.tag = "update-left-action-row"
        leftActionRow.gravity = Gravity.CENTER_VERTICAL
        leftActionRow.clipChildren = false
        leftActionRow.clipToPadding = false

        val pBtn =
            a.button("检查软件更新", "update-check") {
                when {
                    updates.busy -> updates.cancel()
                    updates.ready() -> install()
                    updates.available != null -> updates.download()
                    else -> updates.check(true)
                }
            }
        pBtn.id = View.generateViewId()
        pBtn.isFocusable = true
        pBtn.isFocusableInTouchMode = true
        pBtn.textSize = 15f
        pBtn.setTypeface(null, Typeface.BOLD)
        pBtn.setTextColor(MainActivity.WHITE)
        pBtn.minHeight = a.dp(46f)
        pBtn.minimumHeight = a.dp(46f)
        pBtn.background = cardSurface(TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.SURFACE_GLASS_MID, 14f, TvDesignTokens.STROKE_SPECULAR)
        pBtn.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                pBtn,
                f,
                TvDesignTokens.SURFACE_GLASS_MID,
                TvDesignTokens.FOCUS_FILL_PEARL,
                14,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.025f,
            )
            val gd = pBtn.background as? GradientDrawable
            gd?.setStroke(Math.max(1, a.dp(if (f) 2f else 1f)), if (f) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_SPECULAR)
        }
        leftActionRow.addView(pBtn, LinearLayout.LayoutParams(0, a.dp(46f), 1.35f))
        primaryBtn = pBtn

        val sBtn =
            a.button("重新检查", "update-secondary") {
                if (updates.busy) updates.cancel() else updates.check(true)
            }
        sBtn.id = View.generateViewId()
        sBtn.isFocusable = true
        sBtn.isFocusableInTouchMode = true
        sBtn.textSize = 13.5f
        sBtn.setTextColor(0xffe7e7ea.toInt())
        sBtn.minHeight = a.dp(46f)
        sBtn.minimumHeight = a.dp(46f)
        sBtn.background = cardSurface(TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.SURFACE_GLASS_LOW, 14f, TvDesignTokens.STROKE_HAIRLINE)
        sBtn.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                sBtn,
                f,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                14,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.02f,
            )
            val gd = sBtn.background as? GradientDrawable
            gd?.setStroke(Math.max(1, a.dp(if (f) 2f else 1f)), if (f) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE)
        }
        val secLp = LinearLayout.LayoutParams(0, a.dp(46f), 1f)
        secLp.leftMargin = a.dp(10f)
        leftActionRow.addView(sBtn, secLp)
        secondaryActionBtn = sBtn
        leftCard.addView(leftActionRow, LinearLayout.LayoutParams(-1, a.dp(46f)))

        val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.45f)
        leftLp.rightMargin = a.dp(18f)
        splitRow.addView(leftCard, leftLp)

        // RIGHT COLUMN: Condensed Changelog Preview + "查看全部更新内容" Button
        val rightCard = a.vertical()
        rightCard.tag = "update-tv-notes-card"
        rightCard.setPadding(a.dp(22f), a.dp(20f), a.dp(22f), a.dp(20f))
        rightCard.background = cardSurface(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM, 22f, TvDesignTokens.STROKE_HAIRLINE)

        val notesHeader = a.row()
        notesHeader.gravity = Gravity.CENTER_VERTICAL
        val nh = a.text("更新亮点", 15.5f, MainActivity.WHITE)
        nh.setTypeface(null, Typeface.BOLD)
        notesHeader.addView(nh, LinearLayout.LayoutParams(0, -2, 1f))
        notesHeading = nh

        val ncb = a.text("", 11.5f, 0xfff5f5f7.toInt())
        ncb.setTypeface(null, Typeface.BOLD)
        ncb.setPadding(a.dp(10f), a.dp(3f), a.dp(10f), a.dp(3f))
        ncb.background = cardSurface(TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.SURFACE_GLASS_LOW, 999f, TvDesignTokens.STROKE_SPECULAR)
        ncb.visibility = View.GONE
        notesHeader.addView(ncb, LinearLayout.LayoutParams(-2, -2))
        notesCountBadge = ncb
        rightCard.addView(notesHeader, LinearLayout.LayoutParams(-1, -2))

        a.gap(rightCard, 12)
        val rightDiv = View(a)
        rightDiv.setBackgroundColor(0x1cffffff)
        rightCard.addView(rightDiv, LinearLayout.LayoutParams(-1, Math.max(1, a.dp(0.7f))))
        a.gap(rightCard, 12)

        val nb = a.text("", 13.5f, 0xffd5d5d8.toInt())
        nb.tag = "update-notes"
        nb.isFocusable = false
        nb.isFocusableInTouchMode = false
        nb.setLineSpacing(a.dp(5f).toFloat(), 1f)
        nb.maxLines = 8
        nb.ellipsize = TextUtils.TruncateAt.END
        rightCard.addView(nb, LinearLayout.LayoutParams(-1, -2))
        notesBody = nb

        a.gap(rightCard, 14)
        rightCard.addView(View(a), LinearLayout.LayoutParams(1, 0, 1f))

        val vAll = a.button("查看全部更新内容  ›", "update-view-all-notes") { showFullReleaseNotesDialog() }
        vAll.id = View.generateViewId()
        vAll.isFocusable = true
        vAll.isFocusableInTouchMode = true
        vAll.textSize = 13.5f
        vAll.setTypeface(null, Typeface.BOLD)
        vAll.setTextColor(0xffe7e7ea.toInt())
        vAll.minHeight = a.dp(46f)
        vAll.minimumHeight = a.dp(46f)
        vAll.background = cardSurface(TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.SURFACE_GLASS_LOW, 14f, TvDesignTokens.STROKE_HAIRLINE)
        vAll.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                vAll,
                f,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                14,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.02f,
            )
            val gd = vAll.background as? GradientDrawable
            gd?.setStroke(Math.max(1, a.dp(if (f) 2f else 1f)), if (f) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE)
        }
        rightCard.addView(vAll, LinearLayout.LayoutParams(-1, a.dp(46f)))
        viewAllNotesBtn = vAll

        splitRow.addView(
            rightCard,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.55f),
        )
        a.body!!.addView(splitRow, LinearLayout.LayoutParams(-1, -2))

        a.gap(a.body!!, 16)

        // Compact Bottom Settings Strip (fits comfortably on 1080p/720p single screen)
        val bottomStrip = a.row()
        bottomStrip.gravity = Gravity.CENTER_VERTICAL
        bottomStrip.setPadding(a.dp(10f), a.dp(10f), a.dp(10f), a.dp(10f))
        bottomStrip.background = cardSurface(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM, 18f, TvDesignTokens.STROKE_HAIRLINE)

        fun styleBottomStripItem(row: LinearLayout, title: TextView, value: TextView, focused: Boolean) {
            FocusMotion.style(
                a,
                row,
                focused,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                12,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.015f,
            )
            val gd = row.background as? GradientDrawable
            gd?.setStroke(
                Math.max(1, a.dp(if (focused) 2f else 1f)),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
            )
            title.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            value.setTextColor(if (focused) 0xff2e323c.toInt() else TvDesignTokens.TEXT_SECONDARY)
        }

        val modeRow = a.row()
        modeRow.id = View.generateViewId()
        modeRow.tag = "update-mode"
        modeRow.gravity = Gravity.CENTER_VERTICAL
        modeRow.setPadding(a.dp(14f), a.dp(12f), a.dp(14f), a.dp(12f))
        modeRow.isClickable = true
        modeRow.isFocusable = true
        modeRow.isFocusableInTouchMode = true
        val modeTitle = a.text("自动更新策略", 13.5f, TvDesignTokens.TEXT_PRIMARY)
        modeTitle.setTypeface(null, Typeface.BOLD)
        modeRow.addView(modeTitle, LinearLayout.LayoutParams(0, -2, 1f))
        val mv = a.text("${modeName(updates.mode())}  ›", 12.5f, TvDesignTokens.TEXT_SECONDARY)
        modeRow.addView(mv, LinearLayout.LayoutParams(-2, -2))
        modeValueView = mv
        styleBottomStripItem(modeRow, modeTitle, mv, false)
        modeRow.setOnFocusChangeListener { _, f -> styleBottomStripItem(modeRow, modeTitle, mv, f) }
        modeRow.setOnClickListener { mode() }
        val modeLp = LinearLayout.LayoutParams(0, -2, 1f)
        modeLp.rightMargin = a.dp(8f)
        bottomStrip.addView(modeRow, modeLp)

        val installRow = a.row()
        installRow.id = View.generateViewId()
        installRow.tag = "update-install"
        installRow.gravity = Gravity.CENTER_VERTICAL
        installRow.setPadding(a.dp(14f), a.dp(12f), a.dp(14f), a.dp(12f))
        installRow.isClickable = true
        installRow.isFocusable = true
        installRow.isFocusableInTouchMode = true
        val installTitle = a.text("安装已下载更新包", 13.5f, TvDesignTokens.TEXT_PRIMARY)
        installTitle.setTypeface(null, Typeface.BOLD)
        installRow.addView(installTitle, LinearLayout.LayoutParams(0, -2, 1f))
        val installHint = a.text("覆盖保留数据  ›", 12.5f, TvDesignTokens.TEXT_SECONDARY)
        installRow.addView(installHint, LinearLayout.LayoutParams(-2, -2))
        styleBottomStripItem(installRow, installTitle, installHint, false)
        installRow.setOnFocusChangeListener { _, f -> styleBottomStripItem(installRow, installTitle, installHint, f) }
        installRow.setOnClickListener { install() }
        val instLp = LinearLayout.LayoutParams(0, -2, 1f)
        instLp.rightMargin = a.dp(8f)
        bottomStrip.addView(installRow, instLp)

        val channelRow = a.row()
        channelRow.id = View.generateViewId()
        channelRow.tag = "update-channel"
        channelRow.gravity = Gravity.CENTER_VERTICAL
        channelRow.setPadding(a.dp(14f), a.dp(12f), a.dp(14f), a.dp(12f))
        channelRow.isClickable = true
        channelRow.isFocusable = true
        channelRow.isFocusableInTouchMode = true
        val chTitle = a.text("更新通道", 13.5f, TvDesignTokens.TEXT_PRIMARY)
        chTitle.setTypeface(null, Typeface.BOLD)
        channelRow.addView(chTitle, LinearLayout.LayoutParams(0, -2, 1f))
        val cv = a.text("${KinoUpdateScreenPolicySupport.channelShortName(updates.channel())}  ›", 12.5f, TvDesignTokens.TEXT_SECONDARY)
        channelRow.addView(cv, LinearLayout.LayoutParams(-2, -2))
        styleBottomStripItem(channelRow, chTitle, cv, false)
        channelRow.setOnFocusChangeListener { _, f -> styleBottomStripItem(channelRow, chTitle, cv, f) }
        channelValueView = cv
        channelRow.setOnClickListener { channelDialog() }
        bottomStrip.addView(channelRow, LinearLayout.LayoutParams(0, -2, 0.9f))

        a.body!!.addView(bottomStrip, LinearLayout.LayoutParams(-1, -2))

        // Explicit D-pad focus choreography & guaranteed initial focus on primary CTA
        pBtn.nextFocusDownId = modeRow.id
        sBtn.nextFocusLeftId = pBtn.id
        sBtn.nextFocusRightId = vAll.id
        sBtn.nextFocusDownId = modeRow.id
        vAll.nextFocusDownId = channelRow.id
        modeRow.nextFocusUpId = pBtn.id
        modeRow.nextFocusRightId = installRow.id
        installRow.nextFocusLeftId = modeRow.id
        installRow.nextFocusRightId = channelRow.id
        installRow.nextFocusUpId = pBtn.id
        channelRow.nextFocusLeftId = installRow.id
        channelRow.nextFocusUpId = vAll.id

        a.tvInitialFocus = pBtn
        refresh()
        if (a.current == null || a.current!!.focus.isNullOrEmpty()) {
            pBtn.requestFocus()
        }
    }

    private fun showFullReleaseNotesDialog() {
        val rel = updates.available
        val versionTitle =
            if (rel != null && !rel.version.isNullOrBlank()) {
                "版本 ${rel.version} 完整更新内容"
            } else {
                "版本特性与安全保障"
            }
        val fullNotes: CharSequence =
            if (currentRawNotes.trim().isNotEmpty()) {
                buildStyledNotes(currentRawNotes)
            } else {
                "• 镜像站优先加速：检查更新与下载 APK 均优先拉取镜像站资源，异常时自动切换 GitHub\n" +
                    "• 平台独立演进：手机端与电视端按各自平台节奏独立发布版本号\n" +
                    "• 完整性与签名保护：安装前严格校验 SHA-256 与应用签名，覆盖升级保留全部片源配置与历史记录"
            }
        val body = a.text("", 14f, 0xffe7e7ea.toInt())
        body.tag = "update-full-notes"
        body.text = fullNotes
        body.setLineSpacing(a.dp(5f).toFloat(), 1f)
        body.isFocusable = a.isTvDevice()
        body.isFocusableInTouchMode = a.isTvDevice()
        body.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(8f))
        AppDialog.Builder(a)
            .setTitle(versionTitle)
            .setWide(true)
            .setReadingView(body)
            .setPositiveButton("关闭", null)
            .show()
    }

    fun refresh() {
        composeUiState?.let {
            it.value = buildComposeUiState()
            return
        }
        val installedVer = UpdateManager.installedVersion(a)
        val tv = a.isTvDevice()
        val platformLabel = if (tv) "Android TV 端" else "Android 手机端"
        val rel = updates.available

        val chShort = KinoUpdateScreenPolicySupport.channelShortName(updates.channel())
        val chFull = KinoUpdateScreenPolicySupport.channelName(updates.channel())
        status?.let { st ->
            st.text =
                "当前版本 $installedVer · $chShort\n" +
                    updates.message +
                    (if (updates.percent >= 0) " · ${updates.percent}%" else "") +
                    "\n" +
                    modeName(updates.mode())
            when {
                updates.lastCheckFailed && !updates.busy && rel == null -> st.setTextColor(0xfff59e0b.toInt())
                updates.ready() || (rel == null && !updates.busy) -> st.setTextColor(0xfff4f4f7.toInt())
                updates.busy -> st.setTextColor(0xfff5f5f7.toInt())
                else -> st.setTextColor(0xfffbbf24.toInt())
            }
        }

        heroVersionTitle?.text = if (rel != null) "版本 ${rel.version}" else "版本 $installedVer"

        heroMetaSubtitle?.text =
            if (rel != null && rel.size > 0) {
                val sizeMb = String.format(Locale.US, "%.1f MB", rel.size / (1024f * 1024f))
                val relTag = if (rel.preview) "测试版可用" else "新版本可用"
                "$platformLabel · $relTag · $sizeMb"
            } else {
                "$platformLabel · $chFull · 已安装 $installedVer"
            }

        val pw = progressWrap
        val pf = progressFill
        val pp = progressPercentView
        if (pw != null && pf != null && pp != null) {
            if (updates.busy && updates.percent >= 0) {
                pw.visibility = View.VISIBLE
                val pct = Math.max(0, Math.min(100, updates.percent))
                pp.text = "$pct%"
                val parent = pf.parent as? View
                val totalW =
                    if (parent != null && parent.width > 0) {
                        parent.width
                    } else {
                        a.windowWidth() - a.dp(80f)
                    }
                val lp = pf.layoutParams as FrameLayout.LayoutParams
                lp.width = Math.max(a.dp(8f), Math.round(totalW * (pct / 100f)))
                pf.layoutParams = lp
            } else {
                pw.visibility = View.GONE
            }
        }

        currentRawNotes = rel?.notes ?: ""
        val nh = notesHeading
        val nb = notesBody
        if (nh != null && nb != null) {
            if (rel != null && !rel.notes.isNullOrBlank()) {
                if (tv) {
                    val preview = buildPreviewData(rel.notes, TV_PREVIEW_MAX_ITEMS)
                    nh.text = "版本 ${rel.version} 更新亮点"
                    notesCountBadge?.let { badge ->
                        badge.text = "共 ${preview.totalItems} 项"
                        badge.visibility = if (preview.totalItems > 0) View.VISIBLE else View.GONE
                    }
                    nb.text = buildStyledPreviewNotes(preview)
                    viewAllNotesBtn?.let { btn ->
                        btn.text =
                            if (preview.hiddenItems > 0) {
                                "查看全部更新内容（共 ${preview.totalItems} 项） ›"
                            } else {
                                "查看完整更新日志  ›"
                            }
                        btn.visibility = View.VISIBLE
                    }
                } else {
                    nh.text = "版本 ${rel.version} 更新摘要"
                    nb.text = buildStyledNotes(rel.notes)
                }
            } else {
                nh.text = "版本特性与安全保障"
                notesCountBadge?.visibility = View.GONE
                nb.text =
                    "• 镜像站优先加速：检查更新与下载 APK 均优先拉取镜像站资源，异常时自动切换 GitHub\n" +
                        "• 平台独立演进：手机端与电视端按各自平台节奏独立发布版本号\n" +
                        "• 完整性与签名保护：安装前严格校验 SHA-256 与应用签名，覆盖升级保留全部片源配置与历史记录"
                viewAllNotesBtn?.let { btn ->
                    btn.text = "查看更新说明详情  ›"
                    btn.visibility = View.VISIBLE
                }
            }
        }

        val pBtn = primaryBtn
        val sBtn = secondaryActionBtn
        if (pBtn != null && sBtn != null) {
            val relVer = rel?.version
            val primaryLabel =
                if (!updates.busy && rel == null && updates.lastCheckFailed) {
                    "重试检查更新"
                } else {
                    resolvePrimaryButtonLabel(updates.busy, updates.downloading, updates.ready(), relVer, tv)
                }
            pBtn.text = primaryLabel
            val showSecondary = !updates.busy && rel != null
            if (showSecondary) {
                sBtn.text = "重新检查"
                sBtn.visibility = View.VISIBLE
            } else {
                val restorePrimaryFocus = sBtn.hasFocus()
                sBtn.visibility = View.GONE
                if (restorePrimaryFocus) pBtn.requestFocus()
            }
            viewAllNotesBtn?.let { vAll ->
                pBtn.nextFocusRightId = if (showSecondary) sBtn.id else vAll.id
                vAll.nextFocusLeftId = if (showSecondary) sBtn.id else pBtn.id
            }
        }

        modeValueView?.text = "${modeName(updates.mode())}  ›"
        channelValueView?.text = "$chShort  ›"
    }

    fun channelDialog() {
        val channels = arrayOf("stable", "preview")
        AppDialog.Builder(a)
            .setTitle("更新通道")
            .setMessage("正式版仅推送稳定发布；测试版可抢先体验新界面与实验功能，随时可切回正式版。")
            .setSingleChoiceItems(
                arrayOf<String?>("正式版（稳定发布）", "测试版（抢先体验）"),
                channels.indexOf(updates.channel()),
            ) { _, n ->
                updates.setChannel(channels[n])
                refresh()
            }
            .setNegativeButton("返回", null)
            .show()
    }

    fun mode() {
        val modes = arrayOf("notify", "download", "off")
        AppDialog.Builder(a)
            .setTitle("更新方式")
            .setMessage("自动检查至少间隔六小时，仅在应用首页运行时发起。播放过程中不弹出更新窗口；安装始终由你确认。")
            .setSingleChoiceItems(
                arrayOf<String?>("自动检查并提醒", "自动下载后提醒", "仅手动检查"),
                modes.indexOf(updates.mode()),
            ) { _, n ->
                updates.setMode(modes[n])
                refresh()
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun openUnknownSourcesSettings(): Boolean {
        val candidates = unknownSourcesSettingsFallbacks(a.packageName, a.isTvDevice())
        for (intent in candidates) {
            try {
                if (a.packageManager.resolveActivity(intent, 0) == null) continue
                a.startActivity(intent)
                return true
            } catch (_: RuntimeException) {
            }
        }
        for (intent in candidates) {
            try {
                a.startActivity(intent)
                return true
            } catch (_: RuntimeException) {
            }
        }
        return false
    }

    fun install() {
        if (updates.busy) {
            a.toast("请等待当前任务完成")
            return
        }
        if (!updates.ready()) {
            a.toast("请先下载并校验新版")
            return
        }
        if (!canRequestPackageInstallsCompat(a)) {
            val hasPerAppSettings = hasUnknownSourcesSettingsActivity(a.packageManager, a.packageName)
            val dlg =
                AppDialog.Builder(a)
                    .setTitle("需要安装权限")
                    .setMessage(
                        if (hasPerAppSettings) {
                            "尚未开启允许安装未知应用的权限。请先前往系统授权页面开启，返回后再点击安装。"
                        } else {
                            "尚未开启未知来源安装权限。请前往「设置 → 账号与安全 → 安装未知来源的应用」开启允许，返回后再点击安装。"
                        },
                    )
                    .setPositiveButton(if (hasPerAppSettings) "打开授权页面" else "打开安全设置") { _, _ ->
                        if (!openUnknownSourcesSettings()) {
                            a.notice("请前往系统「设置 → 账号与安全 → 安装未知来源的应用」开启允许。")
                        }
                    }
                    .setNegativeButton("取消", null)
                    .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                    .show()
            dlg.getButton(DialogInterface.BUTTON_POSITIVE)?.requestFocus()
            return
        }
        val confirmDlg =
            AppDialog.Builder(a)
                .setTitle("安装 ${updates.available?.version ?: ""}？")
                .setMessage("覆盖升级将保留所有配置、收藏与观看记录。")
                .setPositiveButton("确定") { _, _ -> prepareInstall() }
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show()
        confirmDlg.getButton(DialogInterface.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun grantInstallerUriPermissions(intent: Intent) {
        try {
            val resolved = a.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            for (info in resolved) {
                val pkg = info.activityInfo?.packageName
                if (!pkg.isNullOrBlank()) {
                    try {
                        a.grantUriPermission(
                            pkg,
                            UpdateApkProvider.URI,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                    } catch (_: RuntimeException) {
                    }
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    private fun launchSystemInstaller(): Boolean {
        val order = installActionOrder(Build.VERSION.SDK_INT)
        for (action in order) {
            val intent = if (Intent.ACTION_VIEW == action) viewInstallIntent() else installIntent()
            grantInstallerUriPermissions(intent)
            try {
                @Suppress("DEPRECATION")
                a.startActivityForResult(intent, INSTALL)
                return true
            } catch (_: RuntimeException) {
            }
        }
        return try {
            val detached = viewInstallIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            grantInstallerUriPermissions(detached)
            a.startActivity(detached)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun showInstallBlockedDialog() {
        AppDialog.Builder(a)
            .setTitle("电视系统限制了应用内直接安装")
            .setMessage(
                "当前电视系统拒绝直接拉起安装器。请确认已在「设置 → 账号与安全」开启「安装未知来源的应用」；也可将已校验的新版安装包保存到本机 Download 目录，直接在电视自带的「媒体中心 / 高清播放器 / 电视管家」中点击安装（无需 U 盘或电脑）。",
            )
            .setPositiveButton("保存到本机下载") { _, _ -> exportVerifiedApkToDownloads() }
            .setNeutralButton("打开安全设置") { _, _ ->
                if (!openUnknownSourcesSettings()) {
                    a.notice("请前往电视「设置 → 账号与安全 → 安装未知来源的应用」开启允许。")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun exportVerifiedApkToDownloads() {
        val release = updates.available ?: return
        if (updates.busy) return
        val epoch = a.generation
        updates.busy = true
        updates.resetCancellation()
        updates.message = "正在校验并保存到本机下载目录…"
        refresh()
        updates.worker.execute {
            try {
                val apkFile = updates.apk()
                UpdateManager.verifyApk(a, apkFile, release)
                val fileName = exportApkFileName(release.version, a.isTvDevice())
                val savedPath = saveApkToPublicDownloads(a, apkFile, fileName)
                a.ui.post {
                    updates.busy = false
                    updates.message = "安装包已保存到 $savedPath"
                    refresh()
                    if (!a.isFinishing && epoch == a.generation) {
                        AppDialog.Builder(a)
                            .setTitle("已保存到本机下载目录")
                            .setMessage(
                                "保存位置：$savedPath\n\n请打开电视自带的「媒体中心 / 高清播放器 / 文件管理 / 电视管家」，在「下载 (Download)」文件夹中点击该安装包即可覆盖升级（无需 U 盘或电脑，配置与观看记录全部保留）。",
                            )
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            } catch (error: Exception) {
                a.ui.post {
                    updates.busy = false
                    updates.message = "保存安装包失败，请检查存储权限或使用 U 盘 / 局域网安装"
                    refresh()
                    a.notice("保存到本机下载目录失败：${a.message(error)}")
                }
            }
        }
    }

    fun prepareInstall() {
        val release = updates.available ?: return
        if (updates.busy) return
        val epoch = a.generation
        updates.busy = true
        updates.resetCancellation()
        updates.message = "正在核对安装包…"
        refresh()
        updates.worker.execute {
            try {
                UpdateManager.verifyApk(a, updates.apk(), release)
                a.ui.post {
                    updates.busy = false
                    val st = status
                    val hostAttached =
                        (composeHostView?.isAttachedToWindow == true) ||
                            (st != null && st.isAttachedToWindow)
                    if (!a.foreground ||
                        a.isFinishing ||
                        a.isDestroyed ||
                        epoch != a.generation ||
                        updates.cancelled() ||
                        !hostAttached
                    ) {
                        updates.message = "校验完成，回到软件更新页后可继续安装"
                        return@post
                    }
                    updates.prefs.edit().putInt("pending_code", release.code).apply()
                    if (launchSystemInstaller()) {
                        updates.message = "请在系统安装页面确认或返回"
                    } else {
                        updates.prefs.edit().remove("pending_code").apply()
                        updates.message = "电视系统拦截了直接安装，可保存到本机下载目录安装"
                        showInstallBlockedDialog()
                    }
                    refresh()
                }
            } catch (_: Exception) {
                a.ui.post {
                    updates.busy = false
                    updates.message = "安装包校验失败，请重新下载"
                    refresh()
                }
            }
        }
    }

    companion object {
        const val INSTALL: Int = 1401
        const val TV_PREVIEW_MAX_ITEMS: Int = 4
        const val XIAOMI_TV_SECURITY_ACTION: String = "com.xiaomi.mitv.settings.SECURITY_SETTINGS"

        @JvmStatic
        fun buildPreviewData(rawNotes: String?, maxItems: Int): PreviewNotes {
            val cap = Math.max(1, maxItems)
            val summary = ReleaseNotesFormatter.summarize(rawNotes)
            val all = ArrayList<String>()
            for (sec in summary.sections) {
                for (item in sec.items) {
                    if (!item.isNullOrBlank()) {
                        all.add(item.trim())
                    }
                }
            }
            if (all.isEmpty()) {
                val fallback =
                    if (summary.overview.isNotEmpty()) {
                        summary.overview
                    } else {
                        rawNotes?.trim() ?: ""
                    }
                if (fallback.isNotEmpty()) {
                    all.add(fallback)
                }
            }
            val total = all.size
            val shown = Math.min(cap, total)
            val preview = ArrayList(all.subList(0, shown))
            return PreviewNotes(summary.overview, preview, total, Math.max(0, total - shown))
        }

        @JvmStatic
        @JvmOverloads
        fun resolvePrimaryButtonLabel(
            busy: Boolean,
            downloading: Boolean = true,
            ready: Boolean,
            releaseVersion: String?,
            tvDevice: Boolean,
        ): String {
            return KinoUpdateScreenPolicySupport.resolvePrimaryButtonLabel(
                busy,
                downloading,
                ready,
                releaseVersion,
                tvDevice,
            )
        }

        @JvmStatic
        fun buildStyledPreviewNotes(preview: PreviewNotes?): CharSequence {
            if (preview == null || preview.previewItems.isEmpty()) {
                return preview?.overview ?: ""
            }
            val sb = SpannableStringBuilder()
            for (i in preview.previewItems.indices) {
                val item = preview.previewItems[i]
                sb.append("• ")
                val colon = item.indexOf('：')
                if (colon in 1..24) {
                    val bStart = sb.length
                    sb.append(item.substring(0, colon + 1))
                    sb.setSpan(StyleSpan(Typeface.BOLD), bStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(
                        ForegroundColorSpan(MainActivity.WHITE),
                        bStart,
                        sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    sb.append(item.substring(colon + 1))
                } else {
                    sb.append(item)
                }
                if (i + 1 < preview.previewItems.size) {
                    sb.append("\n")
                }
            }
            if (preview.hiddenItems > 0) {
                sb.append("\n\n")
                val hStart = sb.length
                sb.append("已收纳其余 ")
                    .append(preview.hiddenItems.toString())
                    .append(" 项更新内容，点击下方按钮查看完整日志")
                sb.setSpan(
                    ForegroundColorSpan(0xffa4a4a7.toInt()),
                    hStart,
                    sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
            return sb
        }

        @JvmStatic
        fun buildStyledNotes(rawNotes: String?): CharSequence {
            val summary = ReleaseNotesFormatter.summarize(rawNotes)
            if (summary.sections.isEmpty()) {
                return if (summary.overview.isEmpty()) (rawNotes?.trim() ?: "") else summary.overview
            }
            val sb = SpannableStringBuilder()
            if (summary.overview.isNotEmpty()) {
                val start = sb.length
                sb.append(summary.overview)
                sb.setSpan(
                    ForegroundColorSpan(0xffe7e7ea.toInt()),
                    start,
                    sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                sb.append("\n\n")
            } else if (summary.totalItems >= 2) {
                val start = sb.length
                sb.append("共整理 ").append(summary.totalItems.toString()).append(" 项重点升级改进")
                sb.setSpan(
                    ForegroundColorSpan(0xffa4a4a7.toInt()),
                    start,
                    sb.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                sb.append("\n\n")
            }
            val showHeaders = summary.sections.size > 1 || summary.totalItems >= 3
            for (i in summary.sections.indices) {
                val sec = summary.sections[i]
                if (showHeaders) {
                    val hStart = sb.length
                    sb.append("▎ ").append(sec.title)
                    sb.setSpan(StyleSpan(Typeface.BOLD), hStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(
                        ForegroundColorSpan(0xfff5f5f7.toInt()),
                        hStart,
                        sb.length,
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                    sb.append("\n")
                }
                for (item in sec.items) {
                    sb.append("• ")
                    val colon = item.indexOf('：')
                    if (colon in 1..24) {
                        val bStart = sb.length
                        sb.append(item.substring(0, colon + 1))
                        sb.setSpan(StyleSpan(Typeface.BOLD), bStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(
                            ForegroundColorSpan(MainActivity.WHITE),
                            bStart,
                            sb.length,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                        )
                        sb.append(item.substring(colon + 1))
                    } else {
                        sb.append(item)
                    }
                    sb.append("\n")
                }
                if (i + 1 < summary.sections.size) {
                    sb.append("\n")
                }
            }
            while (sb.isNotEmpty() && sb[sb.length - 1] == '\n') {
                sb.delete(sb.length - 1, sb.length)
            }
            return sb
        }

        @JvmStatic
        fun modeName(mode: String?): String = KinoUpdateScreenPolicySupport.modeName(mode)

        @Suppress("DEPRECATION")
        @JvmStatic
        fun hasGlobalUnknownSourcesEnabled(c: Context?): Boolean {
            if (c?.contentResolver == null) return false
            try {
                if (Settings.Secure.getInt(c.contentResolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1) {
                    return true
                }
            } catch (_: Throwable) {
            }
            try {
                if (Settings.Global.getInt(c.contentResolver, Settings.Global.INSTALL_NON_MARKET_APPS, 0) == 1) {
                    return true
                }
            } catch (_: Throwable) {
            }
            return false
        }

        @JvmStatic
        fun canRequestPackageInstallsCompat(c: Context?): Boolean {
            if (Build.VERSION.SDK_INT < 26) return true
            if (c?.packageManager == null) return false
            try {
                if (c.packageManager.canRequestPackageInstalls()) return true
            } catch (_: RuntimeException) {
            }
            return hasGlobalUnknownSourcesEnabled(c)
        }

        @JvmStatic
        fun unknownSourcesSettingsActionOrder(tvDevice: Boolean): List<String> {
            return KinoUpdateScreenPolicySupport.unknownSourcesSettingsActionOrder(
                tvDevice,
                XIAOMI_TV_SECURITY_ACTION,
            )
        }

        @JvmStatic
        fun unknownSourcesSettingsFallbacks(packageName: String?, tvDevice: Boolean): List<Intent> {
            val pkg = packageName?.trim() ?: ""
            val pkgUri = if (pkg.isEmpty()) null else Uri.parse("package:$pkg")
            val out = ArrayList<Intent>()
            if (pkgUri != null) {
                out.add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
            }
            out.add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            if (tvDevice) {
                out.add(Intent(XIAOMI_TV_SECURITY_ACTION))
            }
            out.add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            if (pkgUri != null) {
                out.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            }
            out.add(Intent(Settings.ACTION_SETTINGS))
            return out
        }

        @JvmStatic
        fun hasUnknownSourcesSettingsActivity(pm: PackageManager?, packageName: String?): Boolean {
            if (pm == null) return false
            val pkg = packageName?.trim() ?: ""
            if (pkg.isNotEmpty()) {
                val withPkg =
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg"))
                if (pm.resolveActivity(withPkg, 0) != null) return true
            }
            val generic = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
            return pm.resolveActivity(generic, 0) != null
        }

        @JvmStatic
        fun installActionOrder(sdkInt: Int): List<String> =
            KinoUpdateScreenPolicySupport.installActionOrder(sdkInt)

        @JvmStatic
        fun exportApkFileName(version: String?, tvDevice: Boolean): String =
            KinoUpdateScreenPolicySupport.exportApkFileName(version, tvDevice)

        @JvmStatic
        fun shouldPreferDirectInstallOnTv(
            tvDevice: Boolean,
            canRequestPackageInstalls: Boolean,
        ): Boolean =
            KinoUpdateScreenPolicySupport.shouldPreferDirectInstallOnTv(
                tvDevice,
                canRequestPackageInstalls,
            )

        @JvmStatic
        fun installIntent(): Intent {
            return Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(UpdateApkProvider.URI, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .apply { clipData = ClipData.newRawUri("Kino update", UpdateApkProvider.URI) }
        }

        @JvmStatic
        fun viewInstallIntent(): Intent {
            return Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateApkProvider.URI, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri("Kino update", UpdateApkProvider.URI) }
        }

        @Throws(IOException::class)
        private fun saveApkToPublicDownloads(ctx: Context, srcApk: File, fileName: String): String {
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    val cv =
                        ContentValues().apply {
                            put(OpenableColumns.DISPLAY_NAME, fileName)
                            put("mime_type", "application/vnd.android.package-archive")
                            put("relative_path", "${Environment.DIRECTORY_DOWNLOADS}/Kino")
                        }
                    val target =
                        ctx.contentResolver.insert(Uri.parse("content://media/external/downloads"), cv)
                    if (target != null) {
                        try {
                            FileInputStream(srcApk).use { input ->
                                val out =
                                    ctx.contentResolver.openOutputStream(target)
                                        ?: throw IOException("无法写入系统下载目录")
                                out.use { copyStream(input, it) }
                            }
                            return "Download/Kino/$fileName"
                        } catch (e: IOException) {
                            try {
                                ctx.contentResolver.delete(target, null, null)
                            } catch (_: RuntimeException) {
                            }
                            throw e
                        } catch (e: RuntimeException) {
                            try {
                                ctx.contentResolver.delete(target, null, null)
                            } catch (_: RuntimeException) {
                            }
                            throw e
                        }
                    }
                } catch (_: Exception) {
                    // Fall through to legacy Download directory on OEM TVs without MediaStore Downloads
                }
            }
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (downloadsDir != null && (downloadsDir.isDirectory || downloadsDir.mkdirs())) {
                val outFile = File(downloadsDir, fileName)
                try {
                    FileInputStream(srcApk).use { input ->
                        FileOutputStream(outFile).use { out -> copyStream(input, out) }
                    }
                    try {
                        MediaScannerConnection.scanFile(
                            ctx,
                            arrayOf(outFile.absolutePath),
                            arrayOf("application/vnd.android.package-archive"),
                            null,
                        )
                    } catch (_: RuntimeException) {
                    }
                    return "Download/$fileName"
                } catch (_: IOException) {
                    // Fall back to app-scoped external Download directory when legacy storage is denied
                } catch (_: SecurityException) {
                }
            }
            val appExternal = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (appExternal != null && (appExternal.isDirectory || appExternal.mkdirs())) {
                val outFile = File(appExternal, fileName)
                FileInputStream(srcApk).use { input ->
                    FileOutputStream(outFile).use { out -> copyStream(input, out) }
                }
                return outFile.absolutePath
            }
            throw IOException("系统 Download 目录不可写")
        }

        @Throws(IOException::class)
        private fun copyStream(input: InputStream, out: OutputStream) {
            val buf = ByteArray(32768)
            while (true) {
                val n = input.read(buf)
                if (n == -1) break
                out.write(buf, 0, n)
            }
            out.flush()
        }

        @JvmStatic
        fun result(a: MainActivity) {
            val updates = UpdateManager.get(a)
            updates.prefs.edit().remove("pending_code").apply()
            val tvUnverifiedInstall =
                a.isTvDevice() && !canRequestPackageInstallsCompat(a) && updates.ready()
            if (tvUnverifiedInstall) {
                updates.message =
                    "系统未完成安装。可确认「电视设置 → 账号与安全 → 安装未知来源的应用」已开启，或选择「保存到本机下载」后在电视媒体中心安装"
                a.updateScreen?.let {
                    it.refresh()
                    it.showInstallBlockedDialog()
                    return
                }
            } else {
                updates.message = "已返回应用；若取消安装，原版本继续保留"
            }
            a.updateScreen?.refresh()
        }
    }
}
