// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.poixtig.kino.compose.KinoComposeUtilityModals
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Coordinates TV crash-report review, automatic GitHub Issue submission, and
 * 5-minute ephemeral LAN QR fallback / runtime diagnostic log export.
 */
internal object CrashReportDialog {
    private const val STARTUP_PROMPT_DELAY_MS: Long = 1_500L
    private const val SHARE_TTL_MINUTES: Long = 5L

    private var promptedThisSession: Boolean = false
    private var activeShareServer: CrashReportShareServer? = null
    private var activeShareCompanionToken: String = ""
    private var activeShareDialog: Dialog? = null

    @JvmStatic
    fun closeActiveShareSession() {
        if (activeShareCompanionToken.isNotEmpty()) {
            KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
            activeShareCompanionToken = ""
        }
        activeShareServer?.close()
        activeShareServer = null

        val dialog = activeShareDialog
        activeShareDialog = null
        if (dialog != null && dialog.isShowing) {
            try {
                dialog.dismiss()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun maybePromptOnStartup(a: MainActivity?) {
        if (a == null || a.privateMode || promptedThisSession) return
        a.worker.execute {
            CrashReportStore.collectHistoricalExitReasons(a)
            val pending = CrashReportStore.loadUnsubmittedReports(a.filesDir)
            if (pending.isEmpty()) return@execute
            a.ui.postDelayed(
                {
                    if (a.isFinishing || a.isDestroyed || a.privateMode || promptedThisSession) return@postDelayed
                    if (a.appDialog?.isShowing == true) return@postDelayed
                    if (a.current?.player == true) return@postDelayed
                    promptedThisSession = true
                    show(a, false)
                },
                STARTUP_PROMPT_DELAY_MS,
            )
        }
    }

    @JvmStatic
    fun show(a: MainActivity?, manual: Boolean) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        if (a.privateMode) {
            a.toast("隐私空间内不采集也不上报任何崩溃日志")
            return
        }
        a.worker.execute {
            CrashReportStore.collectHistoricalExitReasons(a)
            val reports = CrashReportStore.loadReports(a.filesDir)
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                presentReviewModal(a, reports, manual)
            }
        }
    }

    @JvmStatic
    fun showRuntimeLogQrDialog(a: MainActivity?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        closeActiveShareSession()

        val sanitized = CrashReportStore.sanitize(AppLog.dump())
            .ifEmpty { "当前运行正常，暂无异常或告警记录。" }
        val version = UpdateManager.installedVersion(a)
        AppLog.setAppVersion(version)
        val payload = buildString {
            append("# Kino 运行日志（已脱敏）\n")
            append("- Version: ").append(version).append('\n')
            append("- Android: ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n\n")
            append(sanitized)
        }

        if (openCompanionToolsIfAvailable(a)) return

        val lanIp = PhoneConfigDialog.lanAddress()?.takeIf { it.isNotEmpty() && it != "127.0.0.1" }
        var server: CrashReportShareServer? = null
        val targetUrl =
            if (lanIp != null) {
                try {
                    server = CrashReportShareServer(
                        "运行日志（已脱敏）",
                        "版本 $version · 完整运行日志",
                        payload,
                        "Kino-runtime-log.txt",
                        "",
                    )
                    activeShareServer = server
                    server.address(lanIp)
                } catch (_: Exception) {
                    server?.close()
                    activeShareServer = null
                    null
                }
            } else {
                null
            }

        if (targetUrl == null) {
            a.toast("未检测到局域网 IP，请确认电视已连接 Wi-Fi 或网线")
            return
        }

        if (!a.isTvDevice()) return
        val qrBitmap = renderQrBitmap(targetUrl, computeQrSizePx(a))
        val expiryTask = Runnable { closeActiveShareSession() }
        var shownDialog: Dialog? = null
        shownDialog = KinoComposeUtilityModals.showQrCard(
            a = a,
            title = "扫码导出运行日志",
            subtitle = "请确保手机与电视处于同一局域网，使用手机扫码即可查看或下载脱敏运行诊断日志。",
            qrBitmap = qrBitmap,
            urlDisplay = targetUrl,
            footerTip = "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务",
            negativeLabel = "完成",
            onDismiss = { cleanupShareResources(a, expiryTask, shownDialog, "runtime") },
        )
        activeShareDialog = shownDialog
        a.ui.postDelayed(expiryTask, TimeUnit.MINUTES.toMillis(SHARE_TTL_MINUTES))
    }

    @JvmStatic
    fun renderQrBitmap(content: String?, sizePx: Int): Bitmap? {
        if (content.isNullOrEmpty() || sizePx <= 0) return null
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val pixels = IntArray(sizePx * sizePx)
            for (y in 0 until sizePx) {
                val offset = y * sizePx
                for (x in 0 until sizePx) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            null
        }
    }

    private fun presentReviewModal(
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
                    submitReports(a, arrayListOf(CrashReportStore.buildManualDiagnostic(a)), persistFlag = false)
                }
                .setNegativeButton("关闭", null)
                .show()
            return
        }

        if (!a.isTvDevice()) return
        KinoComposeUtilityModals.showCrashReportReview(
            a = a,
            reports = reports,
            manual = manual,
            onQrExport = { chosen -> showQrFallback(a, chosen, "") },
            onSubmitGithub = { chosen -> submitReports(a, chosen, persistFlag = true) },
            onClearAll = {
                CrashReportStore.clearAll(a.filesDir)
                a.toast("已清空本地崩溃日志")
            },
        )
    }

    private fun submitReports(
        a: MainActivity,
        chosen: List<CrashReportStore.CrashReport>,
        persistFlag: Boolean,
    ) {
        a.toast("正在自动提交崩溃日志至 GitHub Issue…")
        a.worker.execute {
            val result = CrashReportUploader.submit(chosen)
            if (result.ok && persistFlag) {
                CrashReportStore.markSubmitted(a.filesDir, chosen, result.issueNumber, result.issueUrl)
            }
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                if (result.ok) {
                    val issueTag = if (result.issueNumber > 0) "#${result.issueNumber}" else "成功"
                    val urlBlock = if (result.issueUrl.isEmpty()) "" else "\n\n地址：${result.issueUrl}"
                    AppDialog.Builder(a)
                        .setTitle("崩溃日志提交成功")
                        .setMessage("已自动提交脱敏日志至 GitHub Issue $issueTag。\n\n感谢你的反馈，我们会尽快跟进修复。$urlBlock")
                        .setPositiveButton("知道了", null)
                        .show()
                } else {
                    showQrFallback(a, chosen, result.errorMessage)
                }
            }
        }
    }

    private fun showQrFallback(
        a: MainActivity,
        chosen: List<CrashReportStore.CrashReport>,
        failureReason: String?,
    ) {
        closeActiveShareSession()
        if (openCompanionToolsIfAvailable(a)) return

        var server: CrashReportShareServer? = null
        var lanActive = false
        val targetUrl: String = try {
            val lanIp = PhoneConfigDialog.lanAddress()
            if (!lanIp.isNullOrEmpty() && lanIp != "127.0.0.1") {
                server = CrashReportShareServer(chosen)
                activeShareServer = server
                lanActive = true
                server.address(lanIp)
            } else {
                CrashReportStore.buildGithubNewIssueUrl(chosen)
            }
        } catch (_: Exception) {
            server?.close()
            activeShareServer = null
            CrashReportStore.buildGithubNewIssueUrl(chosen)
        }

        if (!a.isTvDevice()) return
        val qrBitmap = renderQrBitmap(targetUrl, computeQrSizePx(a))
        val expiryTask = Runnable { closeActiveShareSession() }
        val subtitle =
            if (!failureReason.isNullOrBlank()) {
                "自动提交失败（$failureReason），请使用手机扫码导出脱敏日志或直达 GitHub Issue。"
            } else {
                "请使用手机扫码查看并导出脱敏崩溃日志。"
            }
        val footer =
            if (lanActive) "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务"
            else "扫码将携带脱敏摘要直达 GitHub Issue"

        var shownDialog: Dialog? = null
        shownDialog = KinoComposeUtilityModals.showQrCard(
            a = a,
            title = "扫码提交崩溃日志",
            subtitle = subtitle,
            qrBitmap = qrBitmap,
            urlDisplay = targetUrl,
            footerTip = footer,
            neutralLabel = "重试自动提交",
            onNeutral = {
                closeActiveShareSession()
                submitReports(a, chosen, persistFlag = true)
            },
            negativeLabel = "完成",
            onDismiss = { cleanupShareResources(a, expiryTask, shownDialog, "crash") },
        )
        activeShareDialog = shownDialog
        if (lanActive) {
            a.ui.postDelayed(expiryTask, TimeUnit.MINUTES.toMillis(SHARE_TTL_MINUTES))
        }
    }

    private fun openCompanionToolsIfAvailable(a: MainActivity): Boolean {
        if (!KinoCompanionServer.isRunning()) {
            KinoCompanionServer.start(a)
        }
        if (KinoCompanionServer.isRunning() && KinoCompanionServer.listeningPort() > 0) {
            KinoCompanionServer.showQrDialog(a, "tools")
            return true
        }
        return false
    }

    private fun computeQrSizePx(a: MainActivity): Int =
        minOf(a.dp(172f), maxOf(a.dp(132f), (a.windowHeight() * 0.28f).roundToInt()))

    private fun cleanupShareResources(
        a: MainActivity,
        expiryTask: Runnable,
        dialog: Dialog?,
        exportRoute: String,
    ) {
        a.ui.removeCallbacks(expiryTask)
        if (activeShareDialog === dialog) activeShareDialog = null
        if (activeShareCompanionToken.isNotEmpty()) {
            KinoCompanionServer.clearActiveRoute(activeShareCompanionToken)
            activeShareCompanionToken = ""
        }
        KinoCompanionServer.clearExportRoute(exportRoute)
        activeShareServer?.close()
        activeShareServer = null
    }
}
