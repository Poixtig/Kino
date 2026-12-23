// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.poixtig.kino.core.KinoExecutors
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.HashSet
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Anchored floating QR-login popover bubble extending directly from the clicked netdisk button on
 * [AccountPanel]. Keeps the Netdisk config dialog open, captures & mirrors third-party spider QR
 * windows without layout overflow, monitors login completion via spider text / credential diff /
 * `RefreshEvent.config()` / auto-dismissal, and smoothly collapses back into the anchor button
 * with a "扫码成功" notification upon success.
 */
internal object NetdiskQrBubble {
    private val RX_WHITESPACE = Pattern.compile("\\s+")

    const val EDGE_LEFT = 0
    const val EDGE_RIGHT = 1
    const val EDGE_TOP = 2
    const val EDGE_BOTTOM = 3

    private const val ARM_TTL_MS = 30000L
    private const val SAVE_GRACE_MS = 3200L

    internal class BubblePlacement(
        @JvmField val x: Int,
        @JvmField val y: Int,
        @JvmField val pointerEdge: Int,
        @JvmField val pointerOffsetPx: Int,
        @JvmField val pivotX: Float,
        @JvmField val pivotY: Float
    )

    private object MainHolder {
        val INSTANCE = Handler(Looper.getMainLooper())
    }

    private fun mainHandler(): Handler = MainHolder.INSTANCE

    private class ActiveSession(
        a: MainActivity,
        anchor: View,
        driveKey: String?,
        driveLabel: String?,
        val baseline: MutableSet<String>,
        val onLoginSuccess: Runnable?
    ) {
        val activityRef = WeakReference(a)
        val anchorRef = WeakReference(anchor)
        val driveKey: String = driveKey ?: ""
        val driveLabel: String =
            if (driveLabel == null || driveLabel.trim().isEmpty()) "网盘扫码" else driveLabel.trim()
        val config: Cms.Config? = a.config
        val panelCenter: Cms.Site? = AccountPanel.findConfigCenterSite(a)
        var verifiedPanStore = false
        var panEngine: SourceEngine? = null
        var exclusivePanStore = false
        var pluginWindowClosed = false
        var source: Cms.Site? = null
        var confirmationAt = 0L
        var lastCheckAt = 0L
        var checking = false
        val armedAtMs = SystemClock.uptimeMillis()
        var capturedAtMs = 0L
        var popup: PopupWindow? = null
        var composeHandle: com.poixtig.kino.compose.ComposeQrModalHandle? = null
        var card: LinearLayout? = null

        fun isWindowShowing(): Boolean =
            composeHandle?.dialog?.isShowing == true || popup?.isShowing == true

        fun updateStatus(text: String) {
            composeHandle?.updateStatus(text)
            statusView?.text = text
        }

        fun updateQrBitmap(bmp: Bitmap) {
            composeHandle?.updateBitmap(bmp)
            qrView?.setImageBitmap(bmp)
        }
        var qrView: ImageView? = null
        var titleView: TextView? = null
        var statusView: TextView? = null
        var refreshBtn: Button? = null
        var closeBtn: Button? = null
        var placement: BubblePlacement? = null
        var capturedDecorRef: WeakReference<ViewGroup>? = null
        var capturedContentRef: WeakReference<ViewGroup>? = null
        var sourceQrRef: WeakReference<ImageView>? = null
        var sourceRefreshRef: WeakReference<Button>? = null
        var lastCapturedStatus = ""
        var suppressDismissCallback = false
        var userCancelled = false
        var completed = false
        var closing = false
        var pollTask: Runnable? = null
        var lanInputServer: RemoteInputServer? = null
        var companionRouteToken = ""
    }

    @Volatile
    private var active: ActiveSession? = null

    /**
     * Pure-JVM placement solver: chooses the cleanest side extending from the clicked button
     * (preferring Right -> Left -> Bottom -> Top) and clamps strictly inside the viewport bounds so
     * no edge or button can ever overflow.
     */
    @JvmStatic
    fun computePlacement(
        screenW: Int,
        screenH: Int,
        anchorLeft: Int,
        anchorTop: Int,
        anchorRight: Int,
        anchorBottom: Int,
        bubbleW: Int,
        bubbleH: Int,
        marginPx: Int,
        gapPx: Int
    ): BubblePlacement {
        val safeW = max(240, screenW)
        val safeH = max(240, screenH)
        val m = max(8, marginPx)
        val g = max(4, gapPx)
        val bw = min(max(120, bubbleW), safeW - m * 2)
        val bh = min(max(120, bubbleH), safeH - m * 2)

        val anchorCx = (anchorLeft + anchorRight) / 2
        val anchorCy = (anchorTop + anchorBottom) / 2

        val spaceRight = safeW - m - (anchorRight + g)
        val spaceLeft = (anchorLeft - g) - m
        val spaceBottom = safeH - m - (anchorBottom + g)
        val spaceTop = (anchorTop - g) - m

        val x: Int
        val y: Int
        val edge: Int
        when {
            spaceRight >= bw -> {
                edge = EDGE_LEFT
                x = anchorRight + g
                y = clamp(anchorCy - bh / 2, m, safeH - m - bh)
            }
            spaceLeft >= bw -> {
                edge = EDGE_RIGHT
                x = anchorLeft - g - bw
                y = clamp(anchorCy - bh / 2, m, safeH - m - bh)
            }
            spaceBottom >= bh -> {
                edge = EDGE_TOP
                x = clamp(anchorCx - bw / 2, m, safeW - m - bw)
                y = anchorBottom + g
            }
            spaceTop >= bh -> {
                edge = EDGE_BOTTOM
                x = clamp(anchorCx - bw / 2, m, safeW - m - bw)
                y = anchorTop - g - bh
            }
            else -> {
                if (spaceRight >= spaceLeft) {
                    edge = EDGE_LEFT
                    x = clamp(anchorRight + g, m, safeW - m - bw)
                } else {
                    edge = EDGE_RIGHT
                    x = clamp(anchorLeft - g - bw, m, safeW - m - bw)
                }
                y = clamp(anchorCy - bh / 2, m, safeH - m - bh)
            }
        }

        val pointerOffset: Int
        val pivotX: Float
        val pivotY: Float
        when (edge) {
            EDGE_LEFT -> {
                pointerOffset = clamp(anchorCy - y, min(28, bh / 3), max(28, bh - 28))
                pivotX = 0f
                pivotY = pointerOffset.toFloat()
            }
            EDGE_RIGHT -> {
                pointerOffset = clamp(anchorCy - y, min(28, bh / 3), max(28, bh - 28))
                pivotX = bw.toFloat()
                pivotY = pointerOffset.toFloat()
            }
            EDGE_TOP -> {
                pointerOffset = clamp(anchorCx - x, min(28, bw / 3), max(28, bw - 28))
                pivotX = pointerOffset.toFloat()
                pivotY = 0f
            }
            else -> {
                pointerOffset = clamp(anchorCx - x, min(28, bw / 3), max(28, bw - 28))
                pivotX = pointerOffset.toFloat()
                pivotY = bh.toFloat()
            }
        }
        return BubblePlacement(x, y, edge, pointerOffset, pivotX, pivotY)
    }

    @JvmStatic
    fun isSuccessStatusText(text: String?): Boolean {
        if (text == null || text.trim().isEmpty()) return false
        val t = text.trim()
        if (t.contains("失败") ||
            t.contains("错误") ||
            t.contains("过期") ||
            t.contains("超时") ||
            t.contains("未登录") ||
            t.contains("待确认") ||
            t.contains("请确认") ||
            t.contains("等待") ||
            t.contains("请在手机")
        ) {
            return false
        }
        return t.contains("登录成功") ||
            t.contains("扫码成功") ||
            t.contains("授权成功") ||
            t.contains("绑定成功") ||
            t.contains("保存成功") ||
            t.contains("已登录")
    }

    @JvmStatic
    fun isFailureStatusText(text: String?): Boolean {
        if (text == null || text.trim().isEmpty()) return false
        val t = text.trim()
        return t.contains("失败") ||
            t.contains("过期") ||
            t.contains("超时") ||
            t.contains("取消") ||
            t.contains("异常")
    }

    private fun clamp(value: Int, minVal: Int, maxVal: Int): Int {
        if (maxVal < minVal) return minVal
        return max(minVal, min(maxVal, value))
    }

    @JvmStatic
    fun isArmedOrShowing(): Boolean {
        val s = active ?: return false
        if (s.closing || s.completed) return false
        if (s.popup?.isShowing == true) return true
        return (SystemClock.uptimeMillis() - s.armedAtMs) <= ARM_TTL_MS
    }

    @JvmStatic
    fun isBubblePopupShowing(): Boolean {
        val s = active ?: return false
        return !s.closing && !s.completed && s.popup?.isShowing == true
    }

    @JvmStatic
    fun hasActiveCapturedWindow(): Boolean {
        val s = active ?: return false
        if (s.closing || s.completed) return false
        val decor = s.capturedDecorRef?.get()
        return decor != null && decor.isAttachedToWindow
    }

    @JvmStatic
    fun arm(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        onLoginSuccess: Runnable?
    ) {
        arm(a, anchor, driveKey, driveLabel, null, onLoginSuccess)
    }

    @JvmStatic
    fun arm(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        source: Cms.Site?,
        onLoginSuccess: Runnable?
    ) {
        if (a == null || anchor == null || !anchor.isAttachedToWindow) return
        dismissActive(false)
        val baseline = HashSet<String>()
        val session = ActiveSession(a, anchor, driveKey, driveLabel, baseline, onLoginSuccess)
        active = session
        bindSource(a, source)
        if (session.driveKey.isNotEmpty()) {
            a.toast("正在获取 ${session.driveLabel} 二维码…")
        }
        startPolling(session)
    }

    @JvmStatic
    fun bindSource(a: MainActivity, source: Cms.Site?) {
        val session = active ?: return
        if (session.activityRef.get() !== a) return
        if (!hasCurrentCenter(a, session) || (session.capturedAtMs > 0L && session.source !== source)) {
            dismissActive(false)
            return
        }
        if (session.source !== source) {
            session.verifiedPanStore = false
            session.panEngine = null
            session.baseline.clear()
        }
        session.source = source
        if (source == null) return
        synchronized(a) {
            val engine = a.engines[source.key]
            if (session.verifiedPanStore) {
                if (engine !== session.panEngine) {
                    dismissActive(false)
                    return
                }
                if (session.exclusivePanStore) {
                    session.exclusivePanStore = solePanEngine(a, engine)
                }
                return
            }
            if (!AccountPanel.isVerifiedPanEngine(engine)) return
            session.panEngine = engine
            session.exclusivePanStore = solePanEngine(a, engine)
        }
        session.baseline.addAll(NetdiskCookieSync.qrLoginRecords(a, session.driveKey, true).keys)
        session.verifiedPanStore = true
    }

    private fun hasCurrentCenter(a: MainActivity, session: ActiveSession): Boolean {
        return a.config === session.config &&
            AccountPanel.findConfigCenterSite(a) === session.panelCenter
    }

    private fun solePanEngine(a: MainActivity, owner: SourceEngine?): Boolean {
        for (engine in a.engines.values) {
            if (engine !== owner && AccountPanel.isVerifiedPanEngine(engine)) return false
        }
        return true
    }

    private fun mayUsePanReceipt(session: ActiveSession): Boolean {
        return session.verifiedPanStore &&
            session.exclusivePanStore &&
            !session.userCancelled &&
            !isFailureStatusText(session.lastCapturedStatus) &&
            (isSuccessStatusText(session.lastCapturedStatus) || session.pluginWindowClosed)
    }

    @JvmStatic
    fun tryCapturePluginQrWindow(a: MainActivity, decor: ViewGroup, content: ViewGroup): Boolean {
        val session = active ?: return false
        if (session.closing || session.completed) return false
        if ((SystemClock.uptimeMillis() - session.armedAtMs) > ARM_TTL_MS && session.capturedAtMs == 0L) {
            return false
        }
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) {
            dismissActive(false)
            return false
        }
        bindSource(a, session.source)
        if (active !== session) return false
        val prevDecor = session.capturedDecorRef?.get()
        if (prevDecor != null && prevDecor !== decor) return false
        if (prevDecor === decor && session.isWindowShowing()) {
            syncCapturedWindow(a, decor)
            return true
        }
        if (!session.isWindowShowing()) {
            showBubbleWindow(a, anchor, session, "请使用手机扫码确认")
        }
        session.capturedDecorRef = WeakReference(decor)
        session.capturedContentRef = WeakReference(content)
        session.capturedAtMs = SystemClock.uptimeMillis()

        // Hide the raw overflowing spider window cleanly without destroying its polling thread
        suppressSpiderWindow(a, decor)

        syncCapturedWindow(a, decor)
        AccountPanel.setTvOverlaySuspended(a, false, decor)
        startPolling(session)
        return true
    }

    @JvmStatic
    fun tryShowForStructuredAction(
        a: MainActivity,
        source: Cms.Site?,
        title: String?,
        msg: String?,
        imageUrl: String?,
        qrText: String?
    ): Boolean {
        val session = active ?: return false
        if (session.closing || session.completed) return false
        // A late action from an earlier source must not open a second unbound QR dialog.
        if (session.source !== source) return true
        bindSource(a, session.source)
        if (active !== session) return false
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) return false
        if (!session.isWindowShowing()) {
            showBubbleWindow(a, anchor, session, if (msg.isNullOrEmpty()) "请使用手机扫码" else msg)
        }
        if (session.titleView != null && !title.isNullOrEmpty()) {
            session.titleView?.text = title
        }
        if (!msg.isNullOrEmpty()) {
            session.updateStatus(msg)
        }
        if (!msg.isNullOrEmpty()) {
            session.lastCapturedStatus = msg
            if (isSuccessStatusText(msg) && session.confirmationAt == 0L) {
                session.confirmationAt = SystemClock.uptimeMillis()
            }
        }
        val qrIv = session.qrView
        val sz = a.dp(188f)
        if (!qrText.isNullOrEmpty()) {
            try {
                val bmp = TvQrInputHelper.renderQrBitmap(qrText, sz)
                if (bmp != null) session.updateQrBitmap(bmp)
            } catch (_: Exception) {
            }
        } else if (!imageUrl.isNullOrEmpty() && qrIv != null) {
            a.poster(imageUrl, qrIv)
        }
        session.capturedAtMs = SystemClock.uptimeMillis()
        startPolling(session)
        return true
    }

    @JvmStatic
    fun showNativeDirectQrBubble(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        onLoginSuccess: Runnable?
    ): Boolean {
        if (a == null || anchor == null || !anchor.isAttachedToWindow) return false
        if (!TvNetdiskDirectQr.supports(driveKey)) return false
        dismissActive(false)
        val session = ActiveSession(a, anchor, driveKey, driveLabel, HashSet(), onLoginSuccess)
        active = session
        val hint = TvNetdiskDirectQr.scanPromptHint(driveKey)
        showBubbleWindow(a, anchor, session, "正在获取官方二维码…")
        KinoExecutors.executeIo {
            val qr = TvNetdiskDirectQr()
            var qrSession: TvNetdiskDirectQr.QrSession? = null
            try {
                qrSession = qr.startSession(driveKey)
                val qrUrl = qrSession.qrUrl
                if (qrUrl.isNullOrEmpty()) {
                    throw IOException("未获取到有效二维码地址")
                }
                val bmp = TvQrInputHelper.renderQrBitmap(qrUrl, a.dp(188f))
                a.ui.post {
                    if (active !== session) return@post
                    if (bmp != null) session.updateQrBitmap(bmp)
                    session.updateStatus(hint)
                }
                val deadline = System.currentTimeMillis() + 180_000L
                while (active === session && !a.isFinishing && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(2_000L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                    if (active !== session) break
                    val res = qr.pollSession(qrSession)
                    if (res.state == TvNetdiskDirectQr.PollState.SCANNED) {
                        a.ui.post {
                            if (active !== session) return@post
                            session.updateStatus("已扫码 · 请在手机上确认登录")
                        }
                    } else if (res.state == TvNetdiskDirectQr.PollState.CONFIRMED) {
                        val saved = NetdiskCookieSync.writeVaultCredential(a, driveKey, res.credential)
                        if ("quark".equals(driveKey, ignoreCase = true) && !res.quarkMobileTicket.isNullOrEmpty()) {
                            try {
                                a.applicationContext
                                    .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                                    .edit()
                                    .putString("quark_st_val", res.quarkMobileTicket)
                                    .apply()
                            } catch (_: Throwable) {
                            }
                        }
                        a.ui.post {
                            if (active !== session) return@post
                            dismissActive(true)
                            a.toast(
                                if (saved) "$driveLabel 已官方直连入库 · 可点击「同步到全部源」"
                                else "$driveLabel 凭据保存失败，请重试"
                            )
                            if (saved) onLoginSuccess?.run()
                        }
                        return@executeIo
                    } else if (res.state == TvNetdiskDirectQr.PollState.EXPIRED ||
                        res.state == TvNetdiskDirectQr.PollState.ERROR
                    ) {
                        val msg = if (!res.message.isNullOrEmpty()) res.message else "二维码已过期，请重新打开"
                        a.ui.post {
                            if (active !== session) return@post
                            session.updateStatus(msg)
                        }
                        return@executeIo
                    }
                }
            } catch (err: Throwable) {
                val msg = if (!err.message.isNullOrEmpty()) err.message else "获取官方二维码失败"
                a.ui.post {
                    if (active !== session) return@post
                    session.updateStatus(msg)
                }
            } finally {
                qrSession?.abort()
            }
        }
        return true
    }

    @JvmStatic
    fun showNativeUcTvQrBubble(
        a: MainActivity?,
        anchor: View?,
        onLoginSuccess: Runnable?
    ): Boolean {
        if (a == null || a.isFinishing || anchor == null || !anchor.isAttachedToWindow) {
            return false
        }
        dismissActive(false)
        val session = ActiveSession(a, anchor, "uc_tv", "UC TV 双端加速", HashSet(), onLoginSuccess)
        active = session
        val hint = "请使用手机 UC 浏览器扫码②授权 TV 原画加速"
        showBubbleWindow(a, anchor, session, "正在向 UC 电视端申请二维码…")
        KinoExecutors.executeIo {
            try {
                val existing = NetdiskCookieSync.readVaultMap(a)["uc_tv"]
                val parsed = TvUcTvOpenApi.parseTokenBundle(existing)
                val existingDeviceId = parsed?.deviceId ?: ""
                val qrSession = TvUcTvOpenApi.startQrSession(existingDeviceId)
                val b64 = qrSession?.qrPngBase64 ?: ""
                if (b64.isEmpty()) {
                    throw IOException("未获取到 UC TV 二维码图像")
                }
                val pngBytes = Base64.decode(b64, Base64.DEFAULT)
                val bmp = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size)
                a.ui.post {
                    if (active !== session) return@post
                    if (bmp != null) session.updateQrBitmap(bmp)
                    session.updateStatus(hint)
                }
                val deadline = System.currentTimeMillis() + 180_000L
                while (active === session && !a.isFinishing && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(2_000L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                    if (active !== session) break
                    val res = TvUcTvOpenApi.pollQrSession(qrSession)
                    if (res.state == TvUcTvOpenApi.PollState.CONFIRMED) {
                        val payload = res.credentialJson ?: ""
                        val saved = payload.isNotEmpty() &&
                            NetdiskCookieSync.writeVaultCredential(a, "uc_tv", payload)
                        a.ui.post {
                            if (active !== session) return@post
                            dismissActive(true)
                            a.toast(
                                if (saved) "UC TV 双端加速已入库 · 可点击「同步到全部源」"
                                else "UC TV 凭据保存失败，请重试"
                            )
                            if (saved) onLoginSuccess?.run()
                        }
                        return@executeIo
                    } else if (res.state == TvUcTvOpenApi.PollState.EXPIRED ||
                        res.state == TvUcTvOpenApi.PollState.ERROR
                    ) {
                        val msg = if (!res.message.isNullOrEmpty()) res.message else "UC TV 二维码已过期，请重新打开"
                        a.ui.post {
                            if (active !== session) return@post
                            session.updateStatus(msg)
                        }
                        return@executeIo
                    }
                }
            } catch (err: Throwable) {
                val msg = if (!err.message.isNullOrEmpty()) err.message else "获取 UC TV 二维码失败"
                a.ui.post {
                    if (active !== session) return@post
                    session.updateStatus(msg)
                }
            }
        }
        return true
    }

    @JvmStatic
    fun showLanCookieBubble(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        onLoginSuccess: Runnable?
    ): Boolean {
        if (a == null || anchor == null || !anchor.isAttachedToWindow || a.isFinishing) {
            return false
        }
        dismissActive(false)
        val session = ActiveSession(a, anchor, driveKey, driveLabel, HashSet(), onLoginSuccess)
        active = session
        return attachLanCookieServerToSession(a, anchor, session)
    }

    @JvmStatic
    fun fallbackActiveToLanCookieBubble(a: MainActivity?): Boolean {
        val session = active ?: return false
        if (session.closing || session.completed) return false
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) {
            dismissActive(false)
            return false
        }
        return attachLanCookieServerToSession(a, anchor, session)
    }

    private fun attachLanCookieServerToSession(
        a: MainActivity?,
        anchor: View?,
        session: ActiveSession?
    ): Boolean {
        if (a == null || anchor == null || session == null || a.isFinishing) return false
        session.lanInputServer?.let { oldServer ->
            try {
                oldServer.close()
            } catch (_: Throwable) {
            }
            session.lanInputServer = null
        }
        return try {
            val ip = PhoneConfigDialog.lanAddress()
            val spec = RemoteInputServer.FieldSpec(
                "${session.driveLabel} 凭据配置",
                "粘贴 ${session.driveLabel} Cookie 或 Token。提交后仅保存，可在网盘账号页手动同步。",
                "",
                true,
                false,
                false,
                RemoteInputServer.DEFAULT_MAX_CHARS
            )
            val server = RemoteInputServer(spec) { text, clear ->
                a.ui.post {
                    if (a.isFinishing || active !== session || !hasCurrentCenter(a, session)) return@post
                    if (clear || text == null || text.trim().isEmpty()) {
                        a.toast("未提交有效凭据")
                        return@post
                    }
                    val saved = NetdiskCookieSync.saveDirectDriveCredential(a, session.driveKey, text.trim())
                    if (!saved) {
                        a.toast("凭据格式无效（请粘贴完整 Cookie 或 Token）")
                        return@post
                    }
                    completeWithSuccess(session, true)
                }
            }
            session.lanInputServer = server
            session.companionRouteToken = KinoCompanionServer.registerActiveRoute(
                "netdisk",
                "${session.driveLabel} 扫码登录",
                server.port()
            )
            val companionUrl = if (KinoCompanionServer.isRunning()) {
                KinoCompanionServer.currentRouteUrl("netdisk")
            } else {
                ""
            }
            val url = if (companionUrl.isNotEmpty()) companionUrl else server.address(ip)
            val hint = "${session.driveLabel} · 手机扫码填凭据"
            if (!session.isWindowShowing()) {
                showBubbleWindow(a, anchor, session, hint)
            } else {
                session.updateStatus(hint)
            }
            val bmp = TvQrInputHelper.renderQrBitmap(url, a.dp(188f))
            if (bmp != null) session.updateQrBitmap(bmp)
            session.capturedAtMs = SystemClock.uptimeMillis()
            startPolling(session)
            true
        } catch (_: Throwable) {
            dismissActive(false)
            a.toast("未检测到局域网连接，请确认电视已连网")
            false
        }
    }

    @JvmStatic
    fun syncCapturedWindow(a: MainActivity, decor: ViewGroup) {
        val session = active ?: return
        if (session.closing || session.completed) return
        val expected = session.capturedDecorRef?.get()
        if (expected !== decor) return
        suppressSpiderWindow(a, decor)

        val content = session.capturedContentRef?.get() ?: return

        // 1. Live-mirror QR ImageView
        val srcImg = PluginDialogStyler.findFirstContentImageView(content, 0)
        if (srcImg != null) {
            session.sourceQrRef = WeakReference(srcImg)
            val d = srcImg.drawable
            val qrIv = session.qrView
            if (d != null) {
                val copy = extractBitmapSafe(d)
                if (copy != null) {
                    session.updateQrBitmap(copy)
                } else if (qrIv != null) {
                    qrIv.setImageDrawable(d.constantState?.newDrawable() ?: d)
                }
            }
        }

        // 2. Live-mirror concise status text & check for explicit success message
        val status = extractBestStatusText(content, session.driveLabel)
        if (status.isNotEmpty()) {
            session.lastCapturedStatus = status
            session.composeHandle?.updateStatus(status)
            val statusTv = session.statusView
            if (statusTv != null && !status.contentEquals(statusTv.text)) {
                statusTv.text = status
            }
            if (isSuccessStatusText(status) && session.confirmationAt == 0L) {
                session.confirmationAt = SystemClock.uptimeMillis()
            }
        }

        // 3. Mirror a refresh button if the spider offers one
        val srcRefresh = findRefreshButton(content, 0)
        val refreshBtn = session.refreshBtn
        if (srcRefresh != null && refreshBtn != null) {
            session.sourceRefreshRef = WeakReference(srcRefresh)
            if (refreshBtn.visibility != View.VISIBLE) {
                refreshBtn.visibility = View.VISIBLE
            }
        }
    }

    /** A general configuration refresh can precede the account write or be unrelated to login. */
    @JvmStatic
    fun onPluginConfigRefreshed() {
        val session = active ?: return
        if (session.closing || session.completed || session.capturedAtMs <= 0L) return
        mainHandler().post {
            if (active === session && !session.closing && !session.completed && session.capturedAtMs > 0L) {
                session.lastCheckAt = 0L
            }
        }
    }

    /**
     * Collapses any uncaptured placeholder popup if a non-QR spider dialog (form/menu) appears,
     * while strictly keeping the armed session alive so picking "扫码登录" inside that submenu still
     * captures into our anchored bubble!
     */
    @JvmStatic
    fun hideLoadingPlaceholderIfNotCaptured() {
        val session = active ?: return
        if (session.closing || session.completed) return
        if (session.capturedDecorRef == null && session.capturedAtMs == 0L) {
            val pop = session.popup
            if (pop != null && pop.isShowing) {
                session.suppressDismissCallback = true
                try {
                    pop.dismiss()
                } catch (_: Throwable) {
                } finally {
                    session.suppressDismissCallback = false
                }
            }
            session.popup = null
        }
    }

    @JvmStatic
    fun dismissActive(animate: Boolean) {
        val session = active
        active = null
        if (session == null) return
        session.closing = true
        session.pollTask?.let {
            mainHandler().removeCallbacks(it)
            session.pollTask = null
        }
        session.lanInputServer?.let {
            try {
                it.close()
            } catch (_: Throwable) {
            }
            session.lanInputServer = null
        }
        val capturedDecor = session.capturedDecorRef?.get()
        val capturedContent = session.capturedContentRef?.get()
        if (capturedDecor != null) {
            PluginDialogStyler.releaseCapturedDecor(capturedDecor, capturedContent, true)
        }
        session.composeHandle?.let { h ->
            session.composeHandle = null
            h.dismiss()
        }
        val pop = session.popup ?: return
        val card = session.card
        val anchor = session.anchorRef.get()
        if (animate && card != null && pop.isShowing) {
            session.placement?.let { place ->
                card.pivotX = place.pivotX
                card.pivotY = place.pivotY
            }
            card.animate()
                .scaleX(0.2f)
                .scaleY(0.2f)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(AccelerateInterpolator())
                .withEndAction {
                    try {
                        if (pop.isShowing) pop.dismiss()
                    } catch (_: Throwable) {
                    }
                    if (anchor != null && anchor.isAttachedToWindow) {
                        anchor.requestFocus()
                    }
                }
                .start()
        } else {
            try {
                if (pop.isShowing) pop.dismiss()
            } catch (_: Throwable) {
            }
            if (anchor != null && anchor.isAttachedToWindow) {
                anchor.requestFocus()
            }
        }
    }

    private fun completeWithSuccess(session: ActiveSession?, directEntry: Boolean) {
        if (session == null || session.completed || session.closing) return
        session.completed = true
        session.pollTask?.let {
            mainHandler().removeCallbacks(it)
            session.pollTask = null
        }
        session.lanInputServer?.let {
            try {
                it.close()
            } catch (_: Throwable) {
            }
            session.lanInputServer = null
        }
        val a = session.activityRef.get()
        if (a != null && !a.isFinishing) {
            session.statusView?.let { tv ->
                tv.text = "✓ 扫码成功"
                tv.setTextColor(0xFFF2F4F8.toInt())
            }
            session.onLoginSuccess?.run()
            a.toast(
                if (directEntry) "${session.driveLabel} 凭据已保存，可手动同步到全部源"
                else "${session.driveLabel} 扫码成功"
            )
        }
        mainHandler().postDelayed(
            {
                if (active === session) {
                    dismissActive(true)
                } else {
                    val pop = session.popup
                    if (pop != null && pop.isShowing) {
                        try {
                            pop.dismiss()
                        } catch (_: Throwable) {
                        }
                    }
                }
            },
            320L
        )
    }

    private fun checkPersistedLogin(a: MainActivity, session: ActiveSession) {
        val now = SystemClock.uptimeMillis()
        if (session.confirmationAt == 0L || session.checking || now - session.lastCheckAt < 650L) return
        if (!mayUsePanReceipt(session)) {
            if (now - session.confirmationAt >= SAVE_GRACE_MS) finishWithoutCredential(a, session)
            return
        }
        val baseline = HashSet(session.baseline)
        session.checking = true
        session.lastCheckAt = now
        a.worker.execute {
            val changed = NetdiskCookieSync.newQrLogin(
                baseline,
                NetdiskCookieSync.qrLoginRecords(a, session.driveKey, true)
            )
            a.ui.post {
                session.checking = false
                if (active !== session ||
                    session.completed ||
                    session.closing ||
                    a.isFinishing ||
                    !hasCurrentCenter(a, session)
                ) return@post
                bindSource(a, session.source)
                if (active !== session || !mayUsePanReceipt(session)) return@post
                if (changed.isNotEmpty() &&
                    NetdiskCookieSync.saveDirectDriveCredential(a, session.driveKey, changed)
                ) {
                    completeWithSuccess(session, false)
                } else if (session.confirmationAt > 0L &&
                    SystemClock.uptimeMillis() - session.confirmationAt >= SAVE_GRACE_MS
                ) {
                    finishWithoutCredential(a, session)
                }
            }
        }
    }

    private fun finishWithoutCredential(a: MainActivity, session: ActiveSession) {
        val confirmed = isSuccessStatusText(session.lastCapturedStatus)
        a.toast(
            if (confirmed) "片源已确认登录。如需共享已保存的凭据，可手动同步到全部源"
            else "扫码窗口已关闭，尚未确认网盘登录"
        )
        if (confirmed) session.onLoginSuccess?.run()
        dismissActive(true)
    }

    private fun startPolling(session: ActiveSession) {
        session.pollTask?.let { mainHandler().removeCallbacks(it) }
        val task = object : Runnable {
            override fun run() {
                if (active !== session || session.closing || session.completed) return
                val a = session.activityRef.get()
                val anchor = session.anchorRef.get()
                if (a == null ||
                    a.isFinishing ||
                    !hasCurrentCenter(a, session) ||
                    anchor == null ||
                    !anchor.isAttachedToWindow
                ) {
                    dismissActive(false)
                    return
                }

                val decor = session.capturedDecorRef?.get()
                if (decor != null && decor.isAttachedToWindow) {
                    syncCapturedWindow(a, decor)
                } else if (session.capturedDecorRef != null) {
                    if (session.userCancelled || isFailureStatusText(session.lastCapturedStatus)) {
                        dismissActive(true)
                        return
                    }
                    // Some plugins persist after closing their QR window.
                    session.pluginWindowClosed = true
                    if (session.confirmationAt == 0L) {
                        session.confirmationAt = SystemClock.uptimeMillis()
                    }
                } else if (session.capturedAtMs == 0L &&
                    SystemClock.uptimeMillis() - session.armedAtMs > ARM_TTL_MS
                ) {
                    dismissActive(false)
                    return
                }
                if (session.capturedAtMs > 0L && session.lanInputServer == null) {
                    bindSource(a, session.source)
                    if (active !== session) return
                    checkPersistedLogin(a, session)
                }

                mainHandler().postDelayed(this, 240L)
            }
        }
        session.pollTask = task
        mainHandler().postDelayed(task, 200L)
    }

    private fun suppressSpiderWindow(a: MainActivity, decor: ViewGroup?) {
        if (decor == null) return
        try {
            decor.alpha = 0f
            val raw = decor.layoutParams
            if (raw is WindowManager.LayoutParams) {
                val desiredFlags =
                    (raw.flags or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) and
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                if (raw.flags != desiredFlags ||
                    raw.width != 1 ||
                    raw.height != 1 ||
                    raw.x != -10000 ||
                    raw.y != -10000 ||
                    raw.alpha != 0f
                ) {
                    raw.flags = desiredFlags
                    raw.gravity = Gravity.TOP or Gravity.START
                    raw.x = -10000
                    raw.y = -10000
                    raw.width = 1
                    raw.height = 1
                    raw.alpha = 0f
                    raw.dimAmount = 0f
                    val wm = a.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    wm?.updateViewLayout(decor, raw)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun showBubbleWindow(
        a: MainActivity,
        anchor: View,
        session: ActiveSession,
        initialStatus: String?
    ) {
        val hint = if (!initialStatus.isNullOrBlank()) initialStatus.trim() else "${session.driveLabel} · 扫码登录"
        if (a.isTvDevice()) {
            session.composeHandle?.dismiss()
            session.composeHandle = com.poixtig.kino.compose.KinoComposeQrModal.show(
                a = a,
                initialState = com.poixtig.kino.compose.ComposeQrModalState(
                    title = "${session.driveLabel} · 扫码登录",
                    subtitle = "请使用对应网盘手机客户端扫码并在手机端确认授权",
                    statusText = hint,
                ),
                onDismissed = {
                    if (!session.suppressDismissCallback && active === session && !session.closing) {
                        session.userCancelled = true
                        dismissActive(false)
                    }
                },
            )
            return
        }
        val bubbleSide = a.dp(204f)
        val pad = a.dp(8f)
        val statusTv = a.text(hint, 10.5f, MainActivity.WHITE)
        statusTv.gravity = Gravity.CENTER
        statusTv.isSingleLine = true
        statusTv.includeFontPadding = false
        statusTv.ellipsize = TextUtils.TruncateAt.END
        val font = statusTv.paint.fontMetrics
        val captionHeight = ceil((font.descent - font.ascent).toDouble()).toInt() + a.dp(4f)
        val captionGap = a.dp(4f)
        val margin = a.dp(14f)
        val bubbleW = min(
            bubbleSide,
            min(
                a.windowWidth() - 2 * margin,
                a.windowHeight() - 2 * margin - captionHeight - captionGap
            )
        )
        val qrSize = bubbleW - pad * 2
        val bubbleH = bubbleW + captionHeight + captionGap

        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)
        val anchorW = max(a.dp(80f), anchor.width)
        val anchorH = max(a.dp(40f), anchor.height)

        val place = computePlacement(
            a.windowWidth(),
            a.windowHeight(),
            loc[0],
            loc[1],
            loc[0] + anchorW,
            loc[1] + anchorH,
            bubbleW,
            bubbleH,
            a.dp(14f),
            a.dp(6f)
        )
        session.placement = place

        val card = a.vertical()
        card.tag = "netdisk-qr-bubble"
        card.gravity = Gravity.CENTER
        card.clipChildren = true
        card.clipToPadding = true
        card.setPadding(pad, pad, pad, pad)
        val cardBg = GradientDrawable()
        cardBg.setColor(0xf516161c.toInt())
        cardBg.cornerRadius = a.dp(16f).toFloat()
        cardBg.setStroke(max(1, a.dp(1f)), 0x46ffffff)
        card.background = if (a.isTvDevice()) {
            TvGlassTier.createLiquidPanel(a, a.dp(16f).toFloat(), TvGlassTier.currentTier(a))
        } else {
            cardBg
        }
        card.isFocusable = true
        card.isFocusableInTouchMode = true
        UiCompat.setDefaultFocusHighlightEnabled(card, false)
        FocusMotion.applyZeroShadowOutline(card)

        val titleTv = a.text("${session.driveLabel} · 扫码", 12f, MainActivity.WHITE)
        titleTv.visibility = View.GONE
        card.addView(titleTv, LinearLayout.LayoutParams(0, 0))

        val qrIv = ImageView(a)
        qrIv.scaleType = ImageView.ScaleType.FIT_CENTER
        val qrFrame = GradientDrawable()
        qrFrame.setColor(0xffffffff.toInt())
        qrFrame.cornerRadius = a.dp(11f).toFloat()
        qrIv.background = qrFrame
        val qrInnerPad = a.dp(5f)
        qrIv.setPadding(qrInnerPad, qrInnerPad, qrInnerPad, qrInnerPad)
        card.addView(qrIv, LinearLayout.LayoutParams(qrSize, qrSize))
        val captionLp = LinearLayout.LayoutParams(qrSize, captionHeight)
        captionLp.topMargin = captionGap
        card.addView(statusTv, captionLp)

        val refreshBtn = a.button("刷新", "qr-bubble-refresh") {
            val src = session.sourceRefreshRef?.get()
            if (src != null && src.isAttachedToWindow) {
                src.performClick()
                statusTv.text = "正在刷新二维码…"
            }
        }
        refreshBtn.visibility = View.GONE
        refreshBtn.isFocusable = false
        card.addView(refreshBtn, LinearLayout.LayoutParams(0, 0))

        val closeBtn = a.button("关闭", "qr-bubble-close") {
            session.userCancelled = true
            dismissActive(true)
        }
        closeBtn.visibility = View.GONE
        closeBtn.isFocusable = false
        card.addView(closeBtn, LinearLayout.LayoutParams(0, 0))

        val keyListener = View.OnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_UP) return@OnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                session.userCancelled = true
                dismissActive(true)
                return@OnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                keyCode == KeyEvent.KEYCODE_ENTER ||
                keyCode == KeyEvent.KEYCODE_MENU
            ) {
                val src = session.sourceRefreshRef?.get()
                if (src != null && src.isAttachedToWindow) {
                    src.performClick()
                    statusTv.text = "正在刷新二维码…"
                } else {
                    session.userCancelled = true
                    dismissActive(true)
                }
                return@OnKeyListener true
            }
            false
        }
        card.setOnKeyListener(keyListener)

        val wrapper = FrameLayout(a)
        wrapper.tag = "netdisk-qr-bubble"
        wrapper.setOnKeyListener(keyListener)
        wrapper.addView(card, FrameLayout.LayoutParams(bubbleW, bubbleH))

        val pop = PopupWindow(wrapper, bubbleW, bubbleH, true)
        pop.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        pop.isOutsideTouchable = !a.isTvDevice()
        pop.isTouchable = true
        pop.setOnDismissListener {
            if (!session.suppressDismissCallback && active === session && !session.closing) {
                session.userCancelled = true
                dismissActive(false)
            }
        }

        session.popup = pop
        session.card = card
        session.qrView = qrIv
        session.titleView = titleTv
        session.statusView = statusTv
        session.refreshBtn = refreshBtn
        session.closeBtn = closeBtn

        card.pivotX = place.pivotX
        card.pivotY = place.pivotY
        card.scaleX = 0.22f
        card.scaleY = 0.22f
        card.alpha = 0f

        try {
            pop.showAtLocation(anchor.rootView, Gravity.NO_GRAVITY, place.x, place.y)
            card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            card.post { card.requestFocus() }
        } catch (_: Throwable) {
            active = null
        }
    }

    private fun extractBitmapSafe(d: Drawable): Bitmap? {
        return try {
            if (d is BitmapDrawable) {
                val b = d.bitmap
                if (b != null && !b.isRecycled) return b
            }
            val w = d.intrinsicWidth
            val h = d.intrinsicHeight
            if (w <= 0 || h <= 0 || w > 1200 || h > 1200) return null
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            d.setBounds(0, 0, w, h)
            d.draw(c)
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractBestStatusText(root: View, fallbackTitle: String): String {
        val best = StringBuilder()
        collectStatusCandidate(root, best, 0)
        val s = best.toString().trim()
        if (s.isEmpty() || s == fallbackTitle) return "请使用手机扫码并在手机端确认"
        return if (s.length > 42) s.substring(0, 41) + "…" else s
    }

    private fun collectStatusCandidate(v: View?, out: StringBuilder, depth: Int) {
        if (v == null || depth > 12) return
        if (v is TextView && v !is Button && v.visibility == View.VISIBLE) {
            val cs = v.text
            if (cs != null) {
                val t = RX_WHITESPACE.matcher(cs.toString()).replaceAll(" ").trim()
                if (t.isNotEmpty() && !t.startsWith("http")) {
                    if (isSuccessStatusText(t) || isFailureStatusText(t)) {
                        out.setLength(0)
                        out.append(t)
                        return
                    }
                    if (out.isEmpty() && t.length >= 3) {
                        out.append(t)
                    }
                }
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                collectStatusCandidate(v.getChildAt(i), out, depth + 1)
            }
        }
    }

    private fun findRefreshButton(v: View?, depth: Int): Button? {
        if (v == null || depth > 12) return null
        if (v is Button && v.visibility == View.VISIBLE) {
            val t = v.text?.toString()?.trim() ?: ""
            if (t.contains("刷新") || t.contains("重新") || t.contains("换一")) {
                return v
            }
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                val b = findRefreshButton(v.getChildAt(i), depth + 1)
                if (b != null) return b
            }
        }
        return null
    }
}
