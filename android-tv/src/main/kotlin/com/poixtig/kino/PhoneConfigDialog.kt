// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/** App-owned QR pairing panel; no external QR service or persistent LAN listener. */
internal class PhoneConfigDialog(host: MainActivity) {
    @JvmField val a: MainActivity = host
    @JvmField var server: ConfigTransferServer? = null
    private var companionRouteToken: String = ""
    @JvmField var dialog: android.app.Dialog? = null
    @JvmField var finished = false
    @JvmField val expiry: Runnable = Runnable { expire() }

    fun expire() {
        val dlg = dialog
        if (dlg != null && dlg.isShowing) {
            dlg.dismiss()
            a.toast("二维码已过期，请重新打开手机配置")
        }
    }

    private fun acquireKeepScreenOn() {
        try {
            dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            a.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {
        }
    }

    private fun releaseKeepScreenOn() {
        try {
            dialog?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (a.player == null) {
                a.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (_: Throwable) {
        }
    }

    @Throws(Exception::class)
    private fun importPhoneFile(text: String) {
        var json = text.trim()
        if (json.startsWith("\ufeff")) json = json.substring(1).trim()
        if (!json.startsWith("{")) throw IOException("请选择 JSON 配置文件")
        val config = Cms.parseConfig(json, "")
        if (config.sites.isEmpty() && config.depots.length() == 0) {
            throw IOException("配置为空")
        }
        val applied = CountDownLatch(1)
        val failure = AtomicReference<Exception?>()
        if (a.isFinishing || a.isDestroyed) {
            throw IOException("Session closed")
        }
        a.ui.post {
            try {
                val srv = server
                if (srv == null || srv.expired() || a.isFinishing || a.isDestroyed || a.phoneConfig !== this) {
                    throw IOException("Session closed")
                }
                a.saveConfig(config, "")
                finished = true
                dialog?.dismiss()
            } catch (e: Exception) {
                failure.set(e)
            } finally {
                applied.countDown()
            }
        }
        if (!applied.await(12, TimeUnit.SECONDS)) {
            throw IOException("电视响应超时")
        }
        failure.get()?.let { throw it }
    }

    fun show() {
        try {
            val ip = lanAddress()
            val files = TvLocalSourceImporter(a)
            val srv = ConfigTransferServer.withBatchImporter(
                { address, appendMerge ->
                    val specs = SubscriptionManager.parseImportSpecsStrict(address)
                    val useTvMultiSource =
                        a.isTvDevice() &&
                            !a.privateMode &&
                            a.multiSourceStore != null &&
                            a.multiSourceStore.readState().initialized
                    if (specs.size == 1 && !appendMerge && !useTvMultiSource) {
                        val onlyUrl = specs[0].url
                        val config = Cms.parseConfig(
                            SourceController.fetchImport(a, onlyUrl),
                            SourceController.importOrigin(onlyUrl)
                        )
                        val applied = CountDownLatch(1)
                        val failure = AtomicReference<Exception?>()
                        a.ui.post {
                            try {
                                val curSrv = server
                                if (curSrv == null || curSrv.closed || a.isFinishing || a.phoneConfig !== this) {
                                    throw IOException("Session closed")
                                }
                                a.saveConfig(config, SourceController.importOrigin(onlyUrl))
                                finished = true
                                dialog?.dismiss()
                            } catch (e: Exception) {
                                failure.set(e)
                            } finally {
                                applied.countDown()
                            }
                        }
                        if (!applied.await(20, TimeUnit.SECONDS)) throw IOException("Apply timeout")
                        failure.get()?.let { throw it }
                        return@withBatchImporter
                    }
                    val merged = SourceController.fetchAndMergeImportSpecs(a, specs, appendMerge)
                    val applied = CountDownLatch(1)
                    val failure = AtomicReference<Exception?>()
                    a.ui.post {
                        try {
                            val curSrv = server
                            if (curSrv == null || curSrv.closed || a.isFinishing || a.phoneConfig !== this) {
                                throw IOException("Session closed")
                            }
                            a.saveConfig(merged.config, merged.origin)
                            a.toast(
                                KinoPhoneConfigLanAndQrSupport.formatMergeToast(
                                    appendMerge, merged.sourceCount, merged.config.sites.size
                                )
                            )
                            finished = true
                            dialog?.dismiss()
                        } catch (e: Exception) {
                            failure.set(e)
                        } finally {
                            applied.countDown()
                        }
                    }
                    if (!applied.await(20, TimeUnit.SECONDS)) throw IOException("Apply timeout")
                    failure.get()?.let { throw it }
                },
                null
            )
                .withFileImporter { text -> importPhoneFile(text) }
                .withDocuments(object : ConfigTransferServer.DocumentImporter {
                    @Throws(Exception::class)
                    override fun add(name: String, bytes: ByteArray) {
                        val curSrv = server
                        if (curSrv == null || curSrv.expired() || a.phoneConfig !== this@PhoneConfigDialog) {
                            throw IOException("扫码导入已关闭")
                        }
                        files.add(name, bytes, "", false)
                    }

                    @Throws(Exception::class)
                    override fun finish() {
                        files.refresh()
                        a.ui.post {
                            if (a.phoneConfig === this@PhoneConfigDialog) {
                                finished = true
                                dialog?.dismiss()
                            }
                        }
                    }
                })
            server = srv
            companionRouteToken =
                KinoCompanionServer.registerActiveRoute("config", "手机传源 / 导入配置", srv.port())
            val companionUrl =
                if (KinoCompanionServer.isRunning()) KinoCompanionServer.currentRouteUrl("config") else ""
            val address = if (companionUrl.isNotEmpty()) companionUrl else srv.address(ip)
            val qrPayload = if (companionUrl.isNotEmpty()) companionUrl else srv.bindQrAddress(ip)
            val qrSize = minOf(a.dp(156f), maxOf(a.dp(118f), (a.windowHeight() * 0.27f).roundToInt()))
            val qrBitmap = KinoPhoneConfigLanAndQrSupport.renderQrBitmap(qrPayload, qrSize)
            if (a.isTvDevice()) {
                val dlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                    a = a,
                    title = "手机扫码配置",
                    subtitle = "手机与电视连接同一 Wi-Fi，扫码可批量选择 ZIP 包、PY 脚本或 JSON 配置，也可粘贴配置地址（每行一个）。",
                    qrBitmap = qrBitmap,
                    urlDisplay = address,
                    footerTip = "有效 5 分钟 · 关闭即停止",
                    quickActions = listOf(
                        "电视本地文件" to { a.pickConfig() },
                        "连接 Emby" to { EmbyEngine.connect(a) },
                        "挂载 AList" to { AlistAccounts.openManager(a) },
                        "手机全能网页控制台（导航 / 多仓 / 源核验 / 全部设置）" to { TvRemoteConfigDialog.show(a, a::refresh) },
                    ),
                    neutralLabel = "遥控输入",
                    onNeutral = { a.addressImportDialog() },
                    positiveLabel = "刷新二维码",
                    onPositive = { a.importDialog() },
                    negativeLabel = "完成",
                    focusPositive = false,
                    keepScreenOn = true,
                    onDismiss = {
                        a.ui.removeCallbacks(expiry)
                        if (finished) a.ui.postDelayed({ close() }, 2000L) else close()
                    },
                )
                dialog = dlg
                acquireKeepScreenOn()
                a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
                return
            }
            val qr = ImageView(a)
            qr.tag = "config-qr"
            qr.contentDescription = "手机扫码配置二维码"
            qr.setImageBitmap(qrBitmap)

            val panel = a.row()
            panel.clipChildren = false
            panel.clipToPadding = false
            panel.gravity = Gravity.CENTER_VERTICAL
            val pad4 = a.dp(4f)
            panel.setPadding(pad4, pad4, pad4, pad4)

            val leftCol = a.vertical()
            leftCol.gravity = Gravity.CENTER_HORIZONTAL
            leftCol.addView(wrapQrQuietZone(a, qr, qrSize), LinearLayout.LayoutParams(-2, -2))
            val expiryCap = a.text("有效 5 分钟 · 关闭即停止", 11.5f, MainActivity.MUTED)
            expiryCap.gravity = Gravity.CENTER
            expiryCap.setPadding(0, a.dp(6f), 0, 0)
            leftCol.addView(expiryCap)
            val leftLp = LinearLayout.LayoutParams(-2, -2)
            leftLp.rightMargin = a.dp(18f)
            panel.addView(leftCol, leftLp)

            val rightCol = a.vertical()
            rightCol.clipChildren = false
            rightCol.clipToPadding = false
            val note = a.text(
                "手机与电视连接同一 Wi-Fi，扫码可批量选择 ZIP 包、PY 脚本或 JSON 配置，也可粘贴配置地址（每行一个）。",
                13.5f,
                0xffe4e4e7.toInt()
            )
            note.setLineSpacing(a.dp(3f).toFloat(), 1f)
            rightCol.addView(note)
            a.gap(rightCol, 10)

            val url = a.text(address, 12.5f, 0xfff5f5f7.toInt())
            url.tag = "config-phone-address"
            url.isSingleLine = true
            url.ellipsize = TextUtils.TruncateAt.MIDDLE
            url.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            url.background = TvSurface.rounded(0x28000000, a.dp(10f).toFloat(), 0x2cffffff, 1)
            rightCol.addView(url, LinearLayout.LayoutParams(-1, -2))
            a.gap(rightCol, 12)

            val mountRow = a.row()
            mountRow.clipChildren = false
            mountRow.clipToPadding = false
            mountRow.gravity = Gravity.CENTER_VERTICAL
            val btnH = a.dp(40f)
            val localFile = a.button("电视本地文件", "config-file") {
                dialog?.dismiss()
                a.pickConfig()
            }
            localFile.textSize = 13f
            val localLp = LinearLayout.LayoutParams(0, btnH, 1f)
            localLp.rightMargin = a.dp(10f)
            mountRow.addView(localFile, localLp)

            val emby = a.button("连接 Emby", "config-emby") {
                dialog?.dismiss()
                EmbyEngine.connect(a)
            }
            emby.textSize = 13f
            val embyLp = LinearLayout.LayoutParams(0, btnH, 1f)
            embyLp.rightMargin = a.dp(10f)
            mountRow.addView(emby, embyLp)

            val alist = a.button("挂载 AList", "config-alist") {
                dialog?.dismiss()
                AlistAccounts.openManager(a)
            }
            alist.textSize = 13f
            mountRow.addView(alist, LinearLayout.LayoutParams(0, btnH, 1f))
            rightCol.addView(mountRow, LinearLayout.LayoutParams(-1, -2))

            a.gap(rightCol, 8)
            val fullConsole = a.button(
                "手机全能网页控制台（导航 / 多仓 / 源核验 / 全部设置）",
                "config-full-remote-console"
            ) {
                dialog?.dismiss()
                TvRemoteConfigDialog.show(a, a::refresh)
            }
            fullConsole.textSize = 12.5f
            rightCol.addView(fullConsole, LinearLayout.LayoutParams(-1, btnH))

            panel.addView(rightCol, LinearLayout.LayoutParams(0, -2, 1f))

            val dlg = AppDialog.Builder(a)
                .setTitle("手机扫码配置")
                .setWide(true)
                .setView(panel)
                .setNeutralButton("遥控输入") { _, _ -> a.addressImportDialog() }
                .setPositiveButton("刷新二维码") { _, _ -> a.importDialog() }
                .setNegativeButton("完成", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                .create()
            dialog = dlg
            dlg.setOnDismissListener {
                a.ui.removeCallbacks(expiry)
                if (finished) a.ui.postDelayed({ close() }, 2000L) else close()
            }
            dlg.show()
            acquireKeepScreenOn()
            dlg.getButton(-2)?.requestFocus()
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
        } catch (_: Exception) {
            close()
            a.toast("未能打开局域网配置，可先使用遥控输入或本地文件")
            a.addressImportDialog()
        }
    }

    fun showLanSyncReceiver(onUpdated: Runnable?) {
        if (a.privateMode) {
            a.toast("隐私空间内容严格本机隔离，不参与网络同步")
            return
        }
        try {
            val ip = lanAddress()
            val srv = ConfigTransferServer(
                null
            ) { remoteJson ->
                val merged = CloudSyncDialog.lanSyncHandler(a).sync(remoteJson)
                if (remoteJson != null && onUpdated != null) {
                    a.ui.post {
                        if (!a.isFinishing) onUpdated.run()
                    }
                }
                merged
            }.withBindHandler(CloudSyncDialog.lanBindHandler(a, onUpdated))
            server = srv
            companionRouteToken =
                KinoCompanionServer.registerActiveRoute("sync", "局域网配置同步", srv.port())
            val companionUrl =
                if (KinoCompanionServer.isRunning()) KinoCompanionServer.currentRouteUrl("sync") else ""
            val address = if (companionUrl.isNotEmpty()) companionUrl else srv.address(ip)
            val qrPayload = if (companionUrl.isNotEmpty()) companionUrl else srv.bindQrAddress(ip)
            val qrSize = if (a.isTvDevice()) {
                minOf(a.dp(156f), maxOf(a.dp(118f), (a.windowHeight() * 0.27f).roundToInt()))
            } else {
                minOf(a.dp(172f), maxOf(a.dp(132f), (a.windowHeight() * 0.29f).roundToInt()))
            }
            val qrBitmap = KinoPhoneConfigLanAndQrSupport.renderQrBitmap(qrPayload, qrSize)
            if (a.isTvDevice()) {
                val dlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                    a = a,
                    title = "本机局域网接收码",
                    subtitle = "保持此窗口打开（5 分钟内有效）。在同局域网的另一台设备打开「多端网络同步 → 连接局域网其他设备」，输入下方地址或扫码获取地址即可双向合并：",
                    qrBitmap = qrBitmap,
                    urlDisplay = address,
                    footerTip = "接收码 5 分钟有效",
                    positiveLabel = "刷新接收码",
                    onPositive = {
                        a.phoneConfig?.close()
                        a.phoneConfig = PhoneConfigDialog(a)
                        a.phoneConfig!!.showLanSyncReceiver(onUpdated)
                    },
                    negativeLabel = "完成并关闭",
                    focusPositive = false,
                    keepScreenOn = true,
                    onDismiss = {
                        a.ui.removeCallbacks(expiry)
                        close()
                    },
                )
                dialog = dlg
                acquireKeepScreenOn()
                a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
                return
            }
            val qr = ImageView(a)
            qr.tag = "lan-sync-qr"
            qr.contentDescription = "本机局域网同步接收二维码"
            qr.setImageBitmap(qrBitmap)

            val panel: LinearLayout
            if (a.isTvDevice()) {
                panel = a.row()
                panel.clipChildren = false
                panel.clipToPadding = false
                panel.gravity = Gravity.CENTER_VERTICAL
                val pad4 = a.dp(4f)
                panel.setPadding(pad4, pad4, pad4, pad4)

                val leftCol = a.vertical()
                leftCol.gravity = Gravity.CENTER_HORIZONTAL
                leftCol.addView(wrapQrQuietZone(a, qr, qrSize), LinearLayout.LayoutParams(-2, -2))
                val expiryCap = a.text("接收码 5 分钟有效", 11.5f, MainActivity.MUTED)
                expiryCap.gravity = Gravity.CENTER
                expiryCap.setPadding(0, a.dp(6f), 0, 0)
                leftCol.addView(expiryCap)
                val leftLp = LinearLayout.LayoutParams(-2, -2)
                leftLp.rightMargin = a.dp(18f)
                panel.addView(leftCol, leftLp)

                val rightCol = a.vertical()
                val note = a.text(
                    "保持此窗口打开（5 分钟内有效）。在同局域网的另一台设备打开「多端网络同步 → 连接局域网其他设备」，输入下方地址或扫码获取地址即可双向合并：",
                    13.5f,
                    0xffe4e4e7.toInt()
                )
                note.setLineSpacing(a.dp(3f).toFloat(), 1f)
                rightCol.addView(note)
                a.gap(rightCol, 10)

                val url = a.text(address, 12.5f, 0xfff5f5f7.toInt())
                url.tag = "lan-sync-address"
                url.isSingleLine = true
                url.ellipsize = TextUtils.TruncateAt.MIDDLE
                url.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
                url.background = TvSurface.rounded(0x28000000, a.dp(10f).toFloat(), 0x2cffffff, 1)
                rightCol.addView(url, LinearLayout.LayoutParams(-1, -2))
                panel.addView(rightCol, LinearLayout.LayoutParams(0, -2, 1f))
            } else {
                panel = a.vertical()
                panel.gravity = Gravity.CENTER_HORIZONTAL
                val note = a.text(
                    "保持此窗口打开（5 分钟内有效）。在同局域网的另一台设备打开「多端网络同步 → 连接局域网其他设备」，输入下方地址或扫码获取地址即可双向合并：",
                    13.5f,
                    MainActivity.MUTED
                )
                note.setLineSpacing(a.dp(3f).toFloat(), 1f)
                panel.addView(note)
                a.gap(panel, 12)
                panel.addView(wrapQrQuietZone(a, qr, qrSize), LinearLayout.LayoutParams(-2, -2))
                val url = a.text(address, 12.5f, 0xfff5f5f7.toInt())
                url.tag = "lan-sync-address"
                url.gravity = Gravity.CENTER
                url.setPadding(0, a.dp(10f), 0, a.dp(4f))
                panel.addView(url)
                val copyBtn = a.navButton("复制同步地址", "lan-sync-copy") {
                    val cm = a.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("Kino 局域网同步", address))
                        a.toast("已复制局域网同步地址")
                    }
                }
                val cpLp = LinearLayout.LayoutParams(-2, a.dp(36f))
                cpLp.topMargin = a.dp(6f)
                panel.addView(copyBtn, cpLp)
                a.gap(panel, 6)
                panel.addView(a.text("接收码有效 5 分钟 · 关闭窗口即停止监听", 12f, MainActivity.MUTED))
            }
            val dlg = AppDialog.Builder(a)
                .setTitle("本机局域网接收码")
                .setWide(a.isTvDevice())
                .setView(panel)
                .setPositiveButton("刷新接收码") { _, _ ->
                    a.phoneConfig?.close()
                    a.phoneConfig = PhoneConfigDialog(a)
                    a.phoneConfig!!.showLanSyncReceiver(onUpdated)
                }
                .setNegativeButton("完成并关闭", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                .create()
            dialog = dlg
            dlg.setOnDismissListener {
                a.ui.removeCallbacks(expiry)
                close()
            }
            dlg.show()
            acquireKeepScreenOn()
            if (a.isTvDevice()) {
                dlg.getButton(-2)?.requestFocus()
            }
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
        } catch (_: Exception) {
            close()
            a.toast("无法获取本机局域网地址，请确认已连接 Wi-Fi 或有线局域网")
        }
    }

    fun close() {
        a.ui.removeCallbacks(expiry)
        releaseKeepScreenOn()
        server?.close()
        server = null
        if (a.phoneConfig === this) a.phoneConfig = null
    }

    companion object {
        @JvmStatic
        @Throws(Exception::class)
        fun lanAddress(): String = KinoPhoneConfigLanAndQrSupport.lanAddress()

        private fun wrapQrQuietZone(a: MainActivity, qr: ImageView, qrSize: Int): View =
            KinoPhoneConfigLanAndQrSupport.wrapQrQuietZone(a, qr, qrSize)
    }
}
