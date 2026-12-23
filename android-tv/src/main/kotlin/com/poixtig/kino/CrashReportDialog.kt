// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * TV & Mobile crash-log review, selective submission, and hybrid GitHub Issue + QR fallback UI.
 *
 * On cold launch (outside Privacy Space), if unsubmitted crash logs exist, shows a concise D-pad
 * friendly review dialog. Submitting attempts automatic HTTPS upload to the GitHub Issue relay
 * first, and seamlessly falls back to a 5-minute LAN QR share page (or direct GitHub Issue QR when
 * offline) on failure.
 */
internal object CrashReportDialog {
    private var promptedThisSession = false
    private var activeShareServer: CrashReportShareServer? = null
    private var activeShareCompanionToken = ""
    private var activeShareDialog: android.app.Dialog? = null

    @JvmStatic
    fun closeActiveShareSession() {
        if (activeShareCompanionToken.isNotEmpty()) {
            KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
            activeShareCompanionToken = ""
        }
        val srv = activeShareServer
        activeShareServer = null
        srv?.close()
        val dlg = activeShareDialog
        activeShareDialog = null
        if (dlg != null && dlg.isShowing) {
            try {
                dlg.dismiss()
            } catch (_: Throwable) {
            }
        }
    }

    /** Schedules a non-blocking crash-review prompt once per cold launch outside Privacy Space. */
    @JvmStatic
    fun maybePromptOnStartup(a: MainActivity?) {
        if (a == null || a.privateMode || promptedThisSession) return
        a.worker.execute {
            CrashReportStore.collectHistoricalExitReasons(a)
            val pending = CrashReportStore.loadUnsubmittedReports(a.filesDir)
            if (pending.isEmpty()) return@execute
            a.ui.postDelayed(
                {
                    if (a.isFinishing || a.isDestroyed || a.privateMode || promptedThisSession) {
                        return@postDelayed
                    }
                    if (a.appDialog != null && a.appDialog!!.isShowing) return@postDelayed
                    if (a.current != null && a.current!!.player) return@postDelayed
                    promptedThisSession = true
                    show(a, false)
                },
                1500L,
            )
        }
    }

    @JvmStatic
    fun show(a: MainActivity?, manual: Boolean) {
        if (a == null || a.isFinishing) return
        if (a.privateMode) {
            a.toast("隐私空间内不采集也不上报任何崩溃日志")
            return
        }
        a.worker.execute {
            CrashReportStore.collectHistoricalExitReasons(a)
            val reports = CrashReportStore.loadReports(a.filesDir)
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                renderReviewDialog(a, reports, manual)
            }
        }
    }

    private fun renderReviewDialog(
        a: MainActivity,
        reports: List<CrashReportStore.CrashReport>,
        manual: Boolean,
    ) {
        if (reports.isEmpty()) {
            if (!manual) return
            AppDialog.Builder(a)
                .setTitle("崩溃日志与问题反馈")
                .setMessage(
                    "本机暂未记录到未处理的应用闪退。\n\n如遇到画面异常、播放卡顿或解析问题，可直接手机扫码导出脱敏运行诊断日志，或一键提交至 GitHub Issue。",
                )
                .setPositiveButton("扫码导出诊断") { _, _ -> showRuntimeLogQrDialog(a) }
                .setNeutralButton("提交 GitHub") { _, _ ->
                    val single = arrayListOf(CrashReportStore.buildManualDiagnostic(a))
                    startHybridSubmit(a, single, false)
                }
                .setNegativeButton("关闭", null)
                .show()
            return
        }

        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeUtilityModals.showCrashReportReview(
                a = a,
                reports = reports,
                manual = manual,
                onQrExport = { chosen -> showQrFallbackDialog(a, chosen, "") },
                onSubmitGithub = { chosen -> startHybridSubmit(a, chosen, true) },
                onClearAll = {
                    CrashReportStore.clearAll(a.filesDir)
                    a.toast("已清空本地崩溃日志")
                },
            )
            return
        }
        val selected = BooleanArray(reports.size)
        var defaultSelected = 0
        for (i in reports.indices) {
            val pick = !reports[i].submitted || (manual && i == 0)
            selected[i] = pick
            if (pick) defaultSelected++
        }
        if (defaultSelected == 0) {
            selected[0] = true
        }

        val panel = a.vertical()
        val hint =
            a.text(
                if (manual) {
                    "勾选要提交的脱敏日志（已自动隐藏来源地址、网盘凭证与隐私信息）。优先自动创建 GitHub Issue，失败时自动切换手机扫码。"
                } else {
                    "检测到上次异常退出，已记录脱敏崩溃日志（不含来源链接与账号信息）。勾选后可一键提交给我们排查，失败时自动切换扫码导出。"
                },
                12.5f,
                0xbce2e8f0.toInt(),
            )
        hint.setLineSpacing(a.dp(2.5f).toFloat(), 1f)
        panel.addView(hint, LinearLayout.LayoutParams(-1, -2))
        a.gap(panel, 10)

        val scroll = ScrollView(a)
        scroll.isVerticalScrollBarEnabled = true
        val listBox = a.vertical()
        val rowViews = ArrayList<View>(reports.size)
        for (i in reports.indices) {
            val idx = i
            val r = reports[i]
            val row = a.row()
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(a.dp(12f), a.dp(9f), a.dp(10f), a.dp(9f))

            val checkView = a.text(if (selected[idx]) "[✓]" else "[ ]", 16f, 0xFFF2F4F8.toInt())
            checkView.setTypeface(null, Typeface.BOLD)
            row.addView(checkView, LinearLayout.LayoutParams(a.dp(26f), -2))

            val copy = a.vertical()
            val statusTag =
                if (r.submitted) {
                    if (r.submittedIssueNumber > 0) " [已提交 #${r.submittedIssueNumber}]"
                    else " [已提交]"
                } else {
                    ""
                }
            val titleTv = a.text("${r.displayTime()} · ${r.summary}$statusTag", 13f, MainActivity.WHITE)
            titleTv.setTypeface(null, Typeface.BOLD)
            titleTv.isSingleLine = true
            titleTv.ellipsize = TextUtils.TruncateAt.END
            copy.addView(titleTv)

            val metaTv =
                a.text(
                    "${r.kindLabel()} · ${r.deviceModel} · Android ${r.androidRelease} (API ${r.sdkInt})",
                    11.5f,
                    MainActivity.MUTED,
                )
            metaTv.isSingleLine = true
            metaTv.ellipsize = TextUtils.TruncateAt.END
            metaTv.setPadding(0, a.dp(2f), 0, 0)
            copy.addView(metaTv)

            val copyLp = LinearLayout.LayoutParams(0, -2, 1f)
            copyLp.rightMargin = a.dp(8f)
            row.addView(copy, copyLp)

            val toggleBox = a.row()
            toggleBox.isFocusable = true
            toggleBox.isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(toggleBox, false)
            toggleBox.gravity = Gravity.CENTER_VERTICAL
            toggleBox.addView(row, LinearLayout.LayoutParams(-1, -2))

            val restyleRow = {
                val focused = toggleBox.hasFocus()
                val checked = selected[idx]
                checkView.text = if (checked) "[✓]" else "[ ]"
                checkView.setTextColor(if (checked) 0xFFF2F4F8.toInt() else 0x88cfcfd6.toInt())
                val bg = a.bg(
                    when {
                        focused -> TvDesignTokens.SURFACE_GLASS_HIGH
                        checked -> TvDesignTokens.SURFACE_GLASS_MID
                        else -> TvDesignTokens.SURFACE_GLASS_LOW
                    },
                    12f,
                )
                bg.setStroke(
                    maxOf(1, a.dp(if (focused) 2f else 1f)),
                    when {
                        focused -> TvDesignTokens.FOCUS_RIM_WHITE
                        checked -> TvDesignTokens.STROKE_SPECULAR
                        else -> TvDesignTokens.STROKE_HAIRLINE
                    },
                )
                toggleBox.background = bg
            }
            restyleRow()
            toggleBox.setOnFocusChangeListener { _, _ -> restyleRow() }
            toggleBox.setOnClickListener {
                selected[idx] = !selected[idx]
                restyleRow()
            }

            val previewBtn = a.text("预览", 14f, 0xffe6e8ec.toInt())
            previewBtn.isFocusable = true
            previewBtn.isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(previewBtn, false)
            previewBtn.gravity = Gravity.CENTER
            previewBtn.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            val restylePreview = {
                val f = previewBtn.hasFocus()
                val bg = a.bg(
                    if (f) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW,
                    10f,
                )
                bg.setStroke(
                    maxOf(1, a.dp(if (f) 2f else 1f)),
                    if (f) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                )
                previewBtn.elevation = 0f
                previewBtn.background = bg
                previewBtn.setTextColor(if (f) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            }
            restylePreview()
            previewBtn.setOnFocusChangeListener { _, _ -> restylePreview() }
            previewBtn.setOnClickListener {
                AppDialog.Builder(a)
                    .setTitle("脱敏日志预览")
                    .setMessage(CrashReportStore.formatIssueMarkdown(listOf(r)))
                    .setPositiveButton("返回", null)
                    .show()
            }

            val outerRow = a.row()
            outerRow.gravity = Gravity.CENTER_VERTICAL
            val tLp = LinearLayout.LayoutParams(0, -2, 1f)
            tLp.rightMargin = a.dp(8f)
            outerRow.addView(toggleBox, tLp)
            outerRow.addView(previewBtn, LinearLayout.LayoutParams(-2, -2))

            val rowLp = LinearLayout.LayoutParams(-1, -2)
            if (i + 1 < reports.size) rowLp.bottomMargin = a.dp(8f)
            listBox.addView(outerRow, rowLp)
            rowViews.add(toggleBox)
        }
        scroll.addView(listBox, LinearLayout.LayoutParams(-1, -2))
        val maxListH =
            minOf(a.dp(230f), maxOf(a.dp(130f), (a.windowHeight() * 0.38f).roundToInt()))
        panel.addView(
            scroll,
            LinearLayout.LayoutParams(-1, minOf(maxListH, a.dp((reports.size * 64).toFloat()))),
        )

        val dialog =
            AppDialog.Builder(a)
                .setTitle(if (manual) "崩溃日志与问题反馈" else "上次异常退出 · 提交崩溃日志")
                .setView(panel)
                .setPositiveButton("扫码导出所选") { _, _ ->
                    val chosen = reports.filterIndexed { idx, _ -> selected[idx] }
                    if (chosen.isEmpty()) {
                        a.toast("请至少勾选一条日志")
                        return@setPositiveButton
                    }
                    showQrFallbackDialog(a, chosen, "")
                }
                .setNeutralButton("提交 GitHub") { _, _ ->
                    val chosen = reports.filterIndexed { idx, _ -> selected[idx] }
                    if (chosen.isEmpty()) {
                        a.toast("请至少勾选一条日志")
                        return@setNeutralButton
                    }
                    startHybridSubmit(a, chosen, true)
                }
                .setNegativeButton("清空记录") { _, _ ->
                    CrashReportStore.clearAll(a.filesDir)
                    a.toast("已清空本地崩溃日志")
                }
                .create()
        dialog.show()
        val positiveBtn = dialog.getButton(-1)
        if (positiveBtn != null) {
            positiveBtn.requestFocus()
        } else if (rowViews.isNotEmpty()) {
            rowViews[0].requestFocus()
        }
    }

    private fun startHybridSubmit(
        a: MainActivity,
        chosen: List<CrashReportStore.CrashReport>,
        persistSubmittedFlag: Boolean,
    ) {
        a.toast("正在自动提交崩溃日志至 GitHub Issue…")
        a.worker.execute {
            val res = CrashReportUploader.submit(chosen)
            if (res.ok && persistSubmittedFlag) {
                CrashReportStore.markSubmitted(a.filesDir, chosen, res.issueNumber, res.issueUrl)
            }
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                if (res.ok) {
                    val tag = if (res.issueNumber > 0) "#${res.issueNumber}" else "成功"
                    val urlSuffix = if (res.issueUrl.isEmpty()) "" else "\n\n地址：${res.issueUrl}"
                    AppDialog.Builder(a)
                        .setTitle("崩溃日志提交成功")
                        .setMessage(
                            "已自动提交脱敏日志至 GitHub Issue $tag。\n\n感谢你的反馈，我们会尽快跟进修复。$urlSuffix",
                        )
                        .setPositiveButton("知道了", null)
                        .show()
                } else {
                    showQrFallbackDialog(a, chosen, res.errorMessage)
                }
            }
        }
    }

    @JvmStatic
    fun showRuntimeLogQrDialog(a: MainActivity?) {
        if (a == null || a.isFinishing) return
        closeActiveShareSession()
        val rawDump = AppLog.dump()
        val sanitizedLogs =
            CrashReportStore.sanitize(rawDump).ifEmpty { "当前运行正常，暂无异常或告警记录。" }
        val version = UpdateManager.installedVersion(a)
        AppLog.setAppVersion(version)
        val body =
            "# Kino 运行日志（已脱敏）\n" +
                "- Version: $version\n" +
                "- Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
                sanitizedLogs
        if (!KinoCompanionServer.isRunning()) {
            KinoCompanionServer.start(a)
        }
        if (KinoCompanionServer.isRunning() && KinoCompanionServer.listeningPort() > 0) {
            KinoCompanionServer.showQrDialog(a, "tools")
            return
        }
        var server: CrashReportShareServer? = null
        var qrTargetUrl = ""
        var lanMode = false
        try {
            val ip = PhoneConfigDialog.lanAddress()
            if (!ip.isNullOrEmpty() && "127.0.0.1" != ip) {
                server =
                    CrashReportShareServer(
                        "运行日志（已脱敏）",
                        "版本 $version · 完整运行日志",
                        body,
                        "Kino-runtime-log.txt",
                        "",
                    )
                qrTargetUrl = server.address(ip)
                lanMode = true
                activeShareServer = server
            }
        } catch (_: Exception) {
            server?.close()
        }
        if (!lanMode) {
            a.toast("未检测到局域网 IP，请确认电视已连接 Wi-Fi 或网线")
            return
        }
        val panel = a.vertical()
        panel.gravity = Gravity.CENTER_HORIZONTAL
        val note =
            a.text(
                "请用手机连接同一局域网并扫码，打开后可一键复制或下载完整脱敏运行日志（.txt）：",
                13f,
                0xbce2e8f0.toInt(),
            )
        note.setLineSpacing(a.dp(2.5f).toFloat(), 1f)
        panel.addView(note, LinearLayout.LayoutParams(-1, -2))
        a.gap(panel, 10)

        val qrSize = minOf(a.dp(172f), maxOf(a.dp(132f), (a.windowHeight() * 0.28f).roundToInt()))
        val qrBmp = renderQrBitmap(qrTargetUrl, qrSize)
        if (a.isTvDevice()) {
            val expiry = Runnable { closeActiveShareSession() }
            var composeDlg: android.app.Dialog? = null
            composeDlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                a = a,
                title = "扫码导出运行日志",
                subtitle = "请确保手机与电视处于同一局域网，使用手机扫码即可查看或下载脱敏运行诊断日志。",
                qrBitmap = qrBmp,
                urlDisplay = qrTargetUrl,
                footerTip = "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务",
                negativeLabel = "完成",
                onDismiss = {
                    a.ui.removeCallbacks(expiry)
                    if (activeShareDialog === composeDlg) activeShareDialog = null
                    if (activeShareCompanionToken.isNotEmpty()) {
                        KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
                        activeShareCompanionToken = ""
                    }
                    KinoCompanionServer.clearExportRoute("runtime")
                    val s = activeShareServer
                    activeShareServer = null
                    s?.close()
                },
            )
            activeShareDialog = composeDlg
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
            return
        }
        if (qrBmp != null) {
            val qr = ImageView(a)
            qr.tag = "runtime-log-qr"
            qr.contentDescription = "运行日志扫码导出二维码"
            qr.setImageBitmap(qrBmp)
            panel.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize))
        }

        val urlTv = a.text(qrTargetUrl, 13f, 0xFFE8ECF2.toInt())
        urlTv.typeface = Typeface.MONOSPACE
        urlTv.gravity = Gravity.CENTER
        urlTv.isSingleLine = false
        urlTv.maxLines = 3
        urlTv.setPadding(0, a.dp(8f), 0, 0)
        panel.addView(urlTv, LinearLayout.LayoutParams(-1, -2))

        val expireTv = a.text("局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务", 11.5f, MainActivity.MUTED)
        expireTv.gravity = Gravity.CENTER
        expireTv.setPadding(0, a.dp(4f), 0, 0)
        panel.addView(expireTv, LinearLayout.LayoutParams(-1, -2))

        val expiry = Runnable { closeActiveShareSession() }
        val dlg =
            AppDialog.Builder(a)
                .setTitle("扫码导出运行日志")
                .setView(panel)
                .setPositiveButton("完成", null)
                .create()
        activeShareDialog = dlg
        dlg.setOnDismissListener {
            a.ui.removeCallbacks(expiry)
            if (activeShareDialog === dlg) activeShareDialog = null
            if (activeShareCompanionToken.isNotEmpty()) {
                KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
                activeShareCompanionToken = ""
            }
            KinoCompanionServer.clearExportRoute("runtime")
            val s = activeShareServer
            activeShareServer = null
            s?.close()
        }
        dlg.show()
        dlg.getButton(-1)?.requestFocus()
        a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
    }

    private fun showQrFallbackDialog(
        a: MainActivity,
        chosen: List<CrashReportStore.CrashReport>,
        failureReason: String?,
    ) {
        closeActiveShareSession()
        if (!KinoCompanionServer.isRunning()) {
            KinoCompanionServer.start(a)
        }
        if (KinoCompanionServer.isRunning() && KinoCompanionServer.listeningPort() > 0) {
            KinoCompanionServer.showQrDialog(a, "tools")
            return
        }
        var qrTargetUrl: String
        var lanMode = false
        var server: CrashReportShareServer? = null
        try {
            val ip = PhoneConfigDialog.lanAddress()
            if (!ip.isNullOrEmpty() && "127.0.0.1" != ip) {
                server = CrashReportShareServer(chosen)
                qrTargetUrl = server.address(ip)
                lanMode = true
                activeShareServer = server
            } else {
                qrTargetUrl = CrashReportStore.buildGithubNewIssueUrl(chosen)
            }
        } catch (_: Exception) {
            server?.close()
            qrTargetUrl = CrashReportStore.buildGithubNewIssueUrl(chosen)
        }

        val panel = a.vertical()
        panel.gravity = Gravity.CENTER_HORIZONTAL
        val prefix = if (!failureReason.isNullOrEmpty()) "自动提交 GitHub 失败（$failureReason）。\n" else ""
        val note =
            a.text(
                if (lanMode) {
                    "${prefix}请用手机连接同一局域网并扫码，打开后可一键复制、下载 .txt 完整脱敏日志或前往 GitHub 提交 Issue："
                } else {
                    "${prefix}未检测到局域网地址，请直接用手机扫码打开预填好的 GitHub Issue 提交页："
                },
                13f,
                0xbce2e8f0.toInt(),
            )
        note.setLineSpacing(a.dp(2.5f).toFloat(), 1f)
        panel.addView(note, LinearLayout.LayoutParams(-1, -2))
        a.gap(panel, 10)

        val qrSize = minOf(a.dp(172f), maxOf(a.dp(132f), (a.windowHeight() * 0.28f).roundToInt()))
        val qrBmp = renderQrBitmap(qrTargetUrl, qrSize)
        if (qrBmp != null) {
            val qr = ImageView(a)
            qr.tag = "crash-fallback-qr"
            qr.contentDescription = "崩溃日志扫码反馈二维码"
            qr.setImageBitmap(qrBmp)
            panel.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize))
        }

        val urlTv =
            a.text(
                if (lanMode) qrTargetUrl else CrashReportStore.GITHUB_ISSUES_NEW_URL,
                13f,
                0xFFE8ECF2.toInt(),
            )
        urlTv.typeface = Typeface.MONOSPACE
        urlTv.gravity = Gravity.CENTER
        urlTv.isSingleLine = false
        urlTv.maxLines = 3
        urlTv.setPadding(0, a.dp(8f), 0, 0)
        panel.addView(urlTv, LinearLayout.LayoutParams(-1, -2))

        val expireTv =
            a.text(
                if (lanMode) "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务"
                else "扫码将携带脱敏摘要直达 GitHub Issue",
                11.5f,
                MainActivity.MUTED,
            )
        expireTv.gravity = Gravity.CENTER
        expireTv.setPadding(0, a.dp(4f), 0, 0)
        panel.addView(expireTv, LinearLayout.LayoutParams(-1, -2))

        val expiry = Runnable { closeActiveShareSession() }
        if (a.isTvDevice()) {
            var composeDlg: android.app.Dialog? = null
            composeDlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                a = a,
                title = "扫码提交崩溃日志",
                subtitle = if (!failureReason.isNullOrBlank()) {
                    "自动提交失败（$failureReason），请使用手机扫码导出脱敏日志或直达 GitHub Issue。"
                } else {
                    "请使用手机扫码查看并导出脱敏崩溃日志。"
                },
                qrBitmap = qrBmp,
                urlDisplay = qrTargetUrl,
                footerTip = if (lanMode) "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务" else "扫码将携带脱敏摘要直达 GitHub Issue",
                neutralLabel = "重试自动提交",
                onNeutral = {
                    closeActiveShareSession()
                    startHybridSubmit(a, chosen, true)
                },
                negativeLabel = "完成",
                onDismiss = {
                    a.ui.removeCallbacks(expiry)
                    if (activeShareDialog === composeDlg) activeShareDialog = null
                    if (activeShareCompanionToken.isNotEmpty()) {
                        KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
                        activeShareCompanionToken = ""
                    }
                    KinoCompanionServer.clearExportRoute("crash")
                    val s = activeShareServer
                    activeShareServer = null
                    s?.close()
                },
            )
            activeShareDialog = composeDlg
            if (lanMode) {
                a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
            }
            return
        }
        val dlg =
            AppDialog.Builder(a)
                .setTitle("扫码提交崩溃日志")
                .setView(panel)
                .setNeutralButton("重试自动提交") { _, _ ->
                    closeActiveShareSession()
                    startHybridSubmit(a, chosen, true)
                }
                .setPositiveButton("完成", null)
                .create()
        activeShareDialog = dlg
        dlg.setOnDismissListener {
            a.ui.removeCallbacks(expiry)
            if (activeShareDialog === dlg) activeShareDialog = null
            if (activeShareCompanionToken.isNotEmpty()) {
                KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
                activeShareCompanionToken = ""
            }
            KinoCompanionServer.clearExportRoute("crash")
            val s = activeShareServer
            activeShareServer = null
            s?.close()
        }
        dlg.show()
        dlg.getButton(-1)?.requestFocus()
        if (lanMode) {
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
        }
    }

    @JvmStatic
    fun renderQrBitmap(content: String?, sizePx: Int): Bitmap? {
        if (content.isNullOrEmpty() || sizePx <= 0) return null
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val rowOff = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[rowOff + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            null
        }
    }
}
