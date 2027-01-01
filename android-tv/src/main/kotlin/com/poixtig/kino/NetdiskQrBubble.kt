// Copyright (C) 2026 Poixtig / Kino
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
import com.poixtig.kino.compose.ComposeQrModalHandle
import com.poixtig.kino.compose.ComposeQrModalState
import com.poixtig.kino.compose.KinoComposeQrModal
import com.poixtig.kino.core.KinoExecutors
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.HashSet
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Anchored QR login popover & TV modal coordinator for cloud drive authentication.
 * Supports direct official QR login via [TvNetdiskDirectQr], UC TV dual-mode QR via
 * [TvUcTvOpenApi], LAN companion cookie entry, and live mirroring of spider QR dialogs.
 */
internal object NetdiskQrBubble {
    const val EDGE_LEFT = 0
    const val EDGE_RIGHT = 1
    const val EDGE_TOP = 2
    const val EDGE_BOTTOM = 3

    private const val ARM_TIMEOUT_MS = 30_000L
    private const val PERSIST_GRACE_MS = 3_200L
    private const val POLL_INTERVAL_MS = 240L
    private const val INITIAL_POLL_DELAY_MS = 200L
    private const val RECEIPT_CHECK_THROTTLE_MS = 650L
    private const val QR_SESSION_TTL_MS = 180_000L
    private const val QR_POLL_SLEEP_MS = 2_000L
    private const val MAX_TRAVERSAL_DEPTH = 12
    private const val MAX_BITMAP_SIDE = 1200

    private val SPACE_PATTERN = Pattern.compile("\\s+")

    private val SUCCESS_REJECT_TOKENS = arrayOf(
        "失败", "错误", "过期", "超时", "未登录", "待确认", "请确认", "等待", "请在手机"
    )
    private val SUCCESS_MATCH_TOKENS = arrayOf(
        "登录成功", "扫码成功", "授权成功", "绑定成功", "保存成功", "已登录"
    )
    private val FAILURE_TOKENS = arrayOf(
        "失败", "过期", "超时", "取消", "异常"
    )

    internal class BubblePlacement(
        @JvmField val x: Int,
        @JvmField val y: Int,
        @JvmField val pointerEdge: Int,
        @JvmField val pointerOffsetPx: Int,
        @JvmField val pivotX: Float,
        @JvmField val pivotY: Float,
    )

    private object MainLooperHolder {
        val handler = Handler(Looper.getMainLooper())
    }

    private fun uiHandler(): Handler = MainLooperHolder.handler

    private class QrSessionState(
        activity: MainActivity,
        anchor: View,
        rawDriveKey: String?,
        rawDriveLabel: String?,
        val baselineRecords: MutableSet<String>,
        val successCallback: Runnable?,
    ) {
        val activityRef = WeakReference(activity)
        val anchorRef = WeakReference(anchor)
        val driveKey: String = rawDriveKey.orEmpty()
        val driveLabel: String = rawDriveLabel?.trim()?.takeIf { it.isNotEmpty() } ?: "网盘扫码"
        val boundConfig: Cms.Config? = activity.config
        val boundCenterSite: Cms.Site? = AccountPanel.findConfigCenterSite(activity)
        val armedAtMs: Long = SystemClock.uptimeMillis()

        var verifiedPanStore = false
        var exclusivePanStore = false
        var panEngine: SourceEngine? = null
        var sourceSite: Cms.Site? = null
        var pluginWindowClosed = false
        var confirmedAtMs = 0L
        var lastReceiptCheckMs = 0L
        var receiptChecking = false
        var capturedAtMs = 0L

        var popupWindow: PopupWindow? = null
        var composeModal: ComposeQrModalHandle? = null
        var cardContainer: LinearLayout? = null
        var qrImageView: ImageView? = null
        var titleTextView: TextView? = null
        var statusTextView: TextView? = null
        var refreshButton: Button? = null
        var closeButton: Button? = null
        var placement: BubblePlacement? = null

        var capturedDecorRef: WeakReference<ViewGroup>? = null
        var capturedContentRef: WeakReference<ViewGroup>? = null
        var sourceQrRef: WeakReference<ImageView>? = null
        var sourceRefreshRef: WeakReference<Button>? = null

        var lastCapturedStatus = ""
        var suppressDismissHook = false
        var userCancelled = false
        var completed = false
        var closing = false
        var pollRunnable: Runnable? = null
        var lanServer: RemoteInputServer? = null
        var companionToken = ""

        fun isSurfaceShowing(): Boolean =
            composeModal?.dialog?.isShowing == true || popupWindow?.isShowing == true

        fun renderStatus(message: String) {
            composeModal?.updateStatus(message)
            statusTextView?.text = message
        }

        fun renderBitmap(bitmap: Bitmap) {
            composeModal?.updateBitmap(bitmap)
            qrImageView?.setImageBitmap(bitmap)
        }
    }

    @Volatile
    private var currentSession: QrSessionState? = null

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
        gapPx: Int,
    ): BubblePlacement {
        val viewW = max(240, screenW)
        val viewH = max(240, screenH)
        val pad = max(8, marginPx)
        val gap = max(4, gapPx)
        val boxW = min(max(120, bubbleW), viewW - pad * 2)
        val boxH = min(max(120, bubbleH), viewH - pad * 2)

        val centerX = (anchorLeft + anchorRight) / 2
        val centerY = (anchorTop + anchorBottom) / 2

        val availRight = viewW - pad - (anchorRight + gap)
        val availLeft = (anchorLeft - gap) - pad
        val availBottom = viewH - pad - (anchorBottom + gap)
        val availTop = (anchorTop - gap) - pad

        val posX: Int
        val posY: Int
        val edge: Int
        when {
            availRight >= boxW -> {
                edge = EDGE_LEFT
                posX = anchorRight + gap
                posY = clampInt(centerY - boxH / 2, pad, viewH - pad - boxH)
            }
            availLeft >= boxW -> {
                edge = EDGE_RIGHT
                posX = anchorLeft - gap - boxW
                posY = clampInt(centerY - boxH / 2, pad, viewH - pad - boxH)
            }
            availBottom >= boxH -> {
                edge = EDGE_TOP
                posX = clampInt(centerX - boxW / 2, pad, viewW - pad - boxW)
                posY = anchorBottom + gap
            }
            availTop >= boxH -> {
                edge = EDGE_BOTTOM
                posX = clampInt(centerX - boxW / 2, pad, viewW - pad - boxW)
                posY = anchorTop - gap - boxH
            }
            else -> {
                if (availRight >= availLeft) {
                    edge = EDGE_LEFT
                    posX = clampInt(anchorRight + gap, pad, viewW - pad - boxW)
                } else {
                    edge = EDGE_RIGHT
                    posX = clampInt(anchorLeft - gap - boxW, pad, viewW - pad - boxW)
                }
                posY = clampInt(centerY - boxH / 2, pad, viewH - pad - boxH)
            }
        }

        val pointerOffset: Int
        val pivotX: Float
        val pivotY: Float
        when (edge) {
            EDGE_LEFT -> {
                pointerOffset = clampInt(centerY - posY, min(28, boxH / 3), max(28, boxH - 28))
                pivotX = 0f
                pivotY = pointerOffset.toFloat()
            }
            EDGE_RIGHT -> {
                pointerOffset = clampInt(centerY - posY, min(28, boxH / 3), max(28, boxH - 28))
                pivotX = boxW.toFloat()
                pivotY = pointerOffset.toFloat()
            }
            EDGE_TOP -> {
                pointerOffset = clampInt(centerX - posX, min(28, boxW / 3), max(28, boxW - 28))
                pivotX = pointerOffset.toFloat()
                pivotY = 0f
            }
            else -> {
                pointerOffset = clampInt(centerX - posX, min(28, boxW / 3), max(28, boxW - 28))
                pivotX = pointerOffset.toFloat()
                pivotY = boxH.toFloat()
            }
        }
        return BubblePlacement(posX, posY, edge, pointerOffset, pivotX, pivotY)
    }

    @JvmStatic
    fun isSuccessStatusText(text: String?): Boolean {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        for (reject in SUCCESS_REJECT_TOKENS) {
            if (trimmed.contains(reject)) return false
        }
        for (match in SUCCESS_MATCH_TOKENS) {
            if (trimmed.contains(match)) return true
        }
        return false
    }

    @JvmStatic
    fun isFailureStatusText(text: String?): Boolean {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        for (token in FAILURE_TOKENS) {
            if (trimmed.contains(token)) return true
        }
        return false
    }

    @JvmStatic
    fun isArmedOrShowing(): Boolean {
        val session = currentSession ?: return false
        if (session.closing || session.completed) return false
        if (session.popupWindow?.isShowing == true) return true
        return (SystemClock.uptimeMillis() - session.armedAtMs) <= ARM_TIMEOUT_MS
    }

    @JvmStatic
    fun isBubblePopupShowing(): Boolean {
        val session = currentSession ?: return false
        return !session.closing && !session.completed && session.popupWindow?.isShowing == true
    }

    @JvmStatic
    fun hasActiveCapturedWindow(): Boolean {
        val session = currentSession ?: return false
        if (session.closing || session.completed) return false
        val decor = session.capturedDecorRef?.get()
        return decor != null && decor.isAttachedToWindow
    }

    @JvmStatic
    fun arm(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        onLoginSuccess: Runnable?,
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
        onLoginSuccess: Runnable?,
    ) {
        if (a == null || anchor == null || !anchor.isAttachedToWindow) return
        dismissActive(false)
        val session = QrSessionState(a, anchor, driveKey, driveLabel, HashSet(), onLoginSuccess)
        currentSession = session
        bindSource(a, source)
        if (session.driveKey.isNotEmpty()) {
            a.toast("正在获取 ${session.driveLabel} 二维码…")
        }
        scheduleMonitorLoop(session)
    }

    @JvmStatic
    fun bindSource(a: MainActivity, source: Cms.Site?) {
        val session = currentSession ?: return
        if (session.activityRef.get() !== a) return
        if (!matchesCurrentConfigCenter(a, session) ||
            (session.capturedAtMs > 0L && session.sourceSite !== source)
        ) {
            dismissActive(false)
            return
        }
        if (session.sourceSite !== source) {
            session.verifiedPanStore = false
            session.panEngine = null
            session.baselineRecords.clear()
        }
        session.sourceSite = source
        if (source == null) return
        synchronized(a) {
            val engine = a.engines[source.key]
            if (session.verifiedPanStore) {
                if (engine !== session.panEngine) {
                    dismissActive(false)
                    return
                }
                if (session.exclusivePanStore) {
                    session.exclusivePanStore = isSoleVerifiedPanEngine(a, engine)
                }
                return
            }
            if (!AccountPanel.isVerifiedPanEngine(engine)) return
            session.panEngine = engine
            session.exclusivePanStore = isSoleVerifiedPanEngine(a, engine)
        }
        session.baselineRecords.addAll(NetdiskCookieSync.qrLoginRecords(a, session.driveKey, true).keys)
        session.verifiedPanStore = true
    }

    @JvmStatic
    fun tryCapturePluginQrWindow(a: MainActivity, decor: ViewGroup, content: ViewGroup): Boolean {
        val session = currentSession ?: return false
        if (session.closing || session.completed) return false
        if ((SystemClock.uptimeMillis() - session.armedAtMs) > ARM_TIMEOUT_MS && session.capturedAtMs == 0L) {
            return false
        }
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) {
            dismissActive(false)
            return false
        }
        bindSource(a, session.sourceSite)
        if (currentSession !== session) return false

        val existingDecor = session.capturedDecorRef?.get()
        if (existingDecor != null && existingDecor !== decor) return false
        if (existingDecor === decor && session.isSurfaceShowing()) {
            syncCapturedWindow(a, decor)
            return true
        }
        if (!session.isSurfaceShowing()) {
            presentQrSurface(a, anchor, session, "请使用手机扫码确认")
        }
        session.capturedDecorRef = WeakReference(decor)
        session.capturedContentRef = WeakReference(content)
        session.capturedAtMs = SystemClock.uptimeMillis()

        parkSpiderWindowOffscreen(a, decor)
        syncCapturedWindow(a, decor)
        AccountPanel.setTvOverlaySuspended(a, false, decor)
        scheduleMonitorLoop(session)
        return true
    }

    @JvmStatic
    fun tryShowForStructuredAction(
        a: MainActivity,
        source: Cms.Site?,
        title: String?,
        msg: String?,
        imageUrl: String?,
        qrText: String?,
    ): Boolean {
        val session = currentSession ?: return false
        if (session.closing || session.completed) return false
        if (session.sourceSite !== source) return true
        bindSource(a, session.sourceSite)
        if (currentSession !== session) return false
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) return false

        if (!session.isSurfaceShowing()) {
            presentQrSurface(a, anchor, session, if (msg.isNullOrEmpty()) "请使用手机扫码" else msg)
        }
        if (!title.isNullOrEmpty()) {
            session.titleTextView?.text = title
        }
        if (!msg.isNullOrEmpty()) {
            session.renderStatus(msg)
            session.lastCapturedStatus = msg
            if (isSuccessStatusText(msg) && session.confirmedAtMs == 0L) {
                session.confirmedAtMs = SystemClock.uptimeMillis()
            }
        }
        val qrSidePx = a.dp(188f)
        if (!qrText.isNullOrEmpty()) {
            try {
                TvQrInputHelper.renderQrBitmap(qrText, qrSidePx)?.let { session.renderBitmap(it) }
            } catch (_: Exception) {
            }
        } else if (!imageUrl.isNullOrEmpty()) {
            session.qrImageView?.let { a.poster(imageUrl, it) }
        }
        session.capturedAtMs = SystemClock.uptimeMillis()
        scheduleMonitorLoop(session)
        return true
    }

    @JvmStatic
    fun showNativeDirectQrBubble(
        a: MainActivity?,
        anchor: View?,
        driveKey: String?,
        driveLabel: String?,
        onLoginSuccess: Runnable?,
    ): Boolean {
        if (a == null || anchor == null || !anchor.isAttachedToWindow) return false
        if (!TvNetdiskDirectQr.supports(driveKey)) return false
        dismissActive(false)

        val session = QrSessionState(a, anchor, driveKey, driveLabel, HashSet(), onLoginSuccess)
        currentSession = session
        val promptHint = TvNetdiskDirectQr.scanPromptHint(driveKey)
        presentQrSurface(a, anchor, session, "正在获取官方二维码…")

        KinoExecutors.executeIo {
            val directQr = TvNetdiskDirectQr()
            var qrSession: TvNetdiskDirectQr.QrSession? = null
            try {
                qrSession = directQr.startSession(driveKey)
                val qrUrl = qrSession.qrUrl
                if (qrUrl.isNullOrEmpty()) throw IOException("未获取到有效二维码地址")
                val qrBmp = TvQrInputHelper.renderQrBitmap(qrUrl, a.dp(188f))
                a.ui.post {
                    if (currentSession !== session) return@post
                    if (qrBmp != null) session.renderBitmap(qrBmp)
                    session.renderStatus(promptHint)
                }
                val deadlineMs = System.currentTimeMillis() + QR_SESSION_TTL_MS
                while (currentSession === session && !a.isFinishing && !a.isDestroyed && System.currentTimeMillis() < deadlineMs) {
                    if (!sleepSafely(QR_POLL_SLEEP_MS)) break
                    if (currentSession !== session) break
                    val poll = directQr.pollSession(qrSession)
                    when (poll.state) {
                        TvNetdiskDirectQr.PollState.SCANNED -> {
                            a.ui.post {
                                if (currentSession !== session) return@post
                                session.renderStatus("已扫码 · 请在手机上确认登录")
                            }
                        }
                        TvNetdiskDirectQr.PollState.CONFIRMED -> {
                            val saved = NetdiskCookieSync.writeVaultCredential(a, driveKey, poll.credential)
                            if ("quark".equals(driveKey, ignoreCase = true) &&
                                !poll.quarkMobileTicket.isNullOrEmpty()
                            ) {
                                persistQuarkMobileTicket(a, poll.quarkMobileTicket)
                            }
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed || currentSession !== session) return@post
                                dismissActive(true)
                                a.toast(
                                    if (saved) "$driveLabel 已官方直连入库 · 可点击「同步到全部源」"
                                    else "$driveLabel 凭据保存失败，请重试"
                                )
                                if (saved) onLoginSuccess?.run()
                            }
                            return@executeIo
                        }
                        TvNetdiskDirectQr.PollState.EXPIRED,
                        TvNetdiskDirectQr.PollState.ERROR -> {
                            val errMsg = poll.message?.takeIf { it.isNotEmpty() } ?: "二维码已过期，请重新打开"
                            a.ui.post {
                                if (currentSession !== session) return@post
                                session.renderStatus(errMsg)
                            }
                            return@executeIo
                        }
                        else -> Unit
                    }
                }
            } catch (err: Throwable) {
                val errMsg = err.message?.takeIf { it.isNotEmpty() } ?: "获取官方二维码失败"
                a.ui.post {
                    if (currentSession !== session) return@post
                    session.renderStatus(errMsg)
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
        onLoginSuccess: Runnable?,
    ): Boolean {
        if (a == null || a.isFinishing || a.isDestroyed || anchor == null || !anchor.isAttachedToWindow) return false
        dismissActive(false)

        val session = QrSessionState(a, anchor, "uc_tv", "UC TV 双端加速", HashSet(), onLoginSuccess)
        currentSession = session
        val promptHint = "请使用手机 UC 浏览器扫码②授权 TV 原画加速"
        presentQrSurface(a, anchor, session, "正在向 UC 电视端申请二维码…")

        KinoExecutors.executeIo {
            try {
                val existingJson = NetdiskCookieSync.readVaultMap(a)["uc_tv"]
                val deviceId = TvUcTvOpenApi.parseTokenBundle(existingJson)?.deviceId.orEmpty()
                val qrSession = TvUcTvOpenApi.startQrSession(deviceId)
                val qrBase64 = qrSession?.qrPngBase64.orEmpty()
                if (qrBase64.isEmpty()) throw IOException("未获取到 UC TV 二维码图像")

                val pngData = Base64.decode(qrBase64, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(pngData, 0, pngData.size, bounds)
                var sample = 1
                val maxEdge = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxEdge > 0 && (maxEdge / (sample * 2)) >= 512) {
                    sample *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val qrBmp = BitmapFactory.decodeByteArray(pngData, 0, pngData.size, decodeOpts)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || currentSession !== session) {
                        if (qrBmp != null && !qrBmp.isRecycled) qrBmp.recycle()
                        return@post
                    }
                    if (qrBmp != null) session.renderBitmap(qrBmp)
                    session.renderStatus(promptHint)
                }
                val deadlineMs = System.currentTimeMillis() + QR_SESSION_TTL_MS
                while (currentSession === session && !a.isFinishing && !a.isDestroyed && System.currentTimeMillis() < deadlineMs) {
                    if (!sleepSafely(QR_POLL_SLEEP_MS)) break
                    if (currentSession !== session) break
                    val poll = TvUcTvOpenApi.pollQrSession(qrSession)
                    when (poll.state) {
                        TvUcTvOpenApi.PollState.CONFIRMED -> {
                            val payload = poll.credentialJson.orEmpty()
                            val saved = payload.isNotEmpty() &&
                                NetdiskCookieSync.writeVaultCredential(a, "uc_tv", payload)
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed || currentSession !== session) return@post
                                dismissActive(true)
                                a.toast(
                                    if (saved) "UC TV 双端加速已入库 · 可点击「同步到全部源」"
                                    else "UC TV 凭据保存失败，请重试"
                                )
                                if (saved) onLoginSuccess?.run()
                            }
                            return@executeIo
                        }
                        TvUcTvOpenApi.PollState.EXPIRED,
                        TvUcTvOpenApi.PollState.ERROR -> {
                            val errMsg = poll.message?.takeIf { it.isNotEmpty() } ?: "UC TV 二维码已过期，请重新打开"
                            a.ui.post {
                                if (currentSession !== session) return@post
                                session.renderStatus(errMsg)
                            }
                            return@executeIo
                        }
                        else -> Unit
                    }
                }
            } catch (err: Throwable) {
                val errMsg = err.message?.takeIf { it.isNotEmpty() } ?: "获取 UC TV 二维码失败"
                a.ui.post {
                    if (currentSession !== session) return@post
                    session.renderStatus(errMsg)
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
        onLoginSuccess: Runnable?,
    ): Boolean {
        if (a == null || anchor == null || !anchor.isAttachedToWindow || a.isFinishing || a.isDestroyed) return false
        dismissActive(false)
        val session = QrSessionState(a, anchor, driveKey, driveLabel, HashSet(), onLoginSuccess)
        currentSession = session
        return bindLanInputServer(a, anchor, session)
    }

    @JvmStatic
    fun fallbackActiveToLanCookieBubble(a: MainActivity?): Boolean {
        val session = currentSession ?: return false
        if (session.closing || session.completed) return false
        val anchor = session.anchorRef.get()
        if (anchor == null || !anchor.isAttachedToWindow) {
            dismissActive(false)
            return false
        }
        return bindLanInputServer(a, anchor, session)
    }

    @JvmStatic
    fun syncCapturedWindow(a: MainActivity, decor: ViewGroup) {
        val session = currentSession ?: return
        if (session.closing || session.completed) return
        if (session.capturedDecorRef?.get() !== decor) return
        parkSpiderWindowOffscreen(a, decor)

        val content = session.capturedContentRef?.get() ?: return

        val srcImg = PluginDialogStyler.findFirstContentImageView(content, 0)
        if (srcImg != null) {
            session.sourceQrRef = WeakReference(srcImg)
            val drawable = srcImg.drawable
            if (drawable != null) {
                val bitmap = drawableToBitmapSafe(drawable)
                if (bitmap != null) {
                    session.renderBitmap(bitmap)
                } else {
                    session.qrImageView?.setImageDrawable(drawable.constantState?.newDrawable() ?: drawable)
                }
            }
        }

        val status = resolveStatusText(content, session.driveLabel)
        if (status.isNotEmpty()) {
            session.lastCapturedStatus = status
            session.composeModal?.updateStatus(status)
            val tv = session.statusTextView
            if (tv != null && !status.contentEquals(tv.text)) {
                tv.text = status
            }
            if (isSuccessStatusText(status) && session.confirmedAtMs == 0L) {
                session.confirmedAtMs = SystemClock.uptimeMillis()
            }
        }

        val srcRefresh = locateRefreshButton(content, 0)
        val refreshBtn = session.refreshButton
        if (srcRefresh != null && refreshBtn != null) {
            session.sourceRefreshRef = WeakReference(srcRefresh)
            if (refreshBtn.visibility != View.VISIBLE) {
                refreshBtn.visibility = View.VISIBLE
            }
        }
    }

    @JvmStatic
    fun onPluginConfigRefreshed() {
        val session = currentSession ?: return
        if (session.closing || session.completed || session.capturedAtMs <= 0L) return
        uiHandler().post {
            if (currentSession === session && !session.closing && !session.completed && session.capturedAtMs > 0L) {
                session.lastReceiptCheckMs = 0L
            }
        }
    }

    @JvmStatic
    fun hideLoadingPlaceholderIfNotCaptured() {
        val session = currentSession ?: return
        if (session.closing || session.completed) return
        if (session.capturedDecorRef == null && session.capturedAtMs == 0L) {
            val popup = session.popupWindow
            if (popup != null && popup.isShowing) {
                session.suppressDismissHook = true
                try {
                    popup.dismiss()
                } catch (_: Throwable) {
                } finally {
                    session.suppressDismissHook = false
                }
            }
            session.popupWindow = null
        }
    }

    @JvmStatic
    fun dismissActive(animate: Boolean) {
        val session = currentSession
        currentSession = null
        if (session == null) return
        session.closing = true
        session.pollRunnable?.let {
            uiHandler().removeCallbacks(it)
            session.pollRunnable = null
        }
        closeLanServer(session)

        val capturedDecor = session.capturedDecorRef?.get()
        val capturedContent = session.capturedContentRef?.get()
        if (capturedDecor != null) {
            PluginDialogStyler.releaseCapturedDecor(capturedDecor, capturedContent, true)
        }

        session.composeModal?.let { modal ->
            session.composeModal = null
            try { modal.dismiss() } catch (_: Throwable) {}
        }

        val popup = session.popupWindow ?: return
        val card = session.cardContainer
        val anchor = session.anchorRef.get()
        if (animate && card != null && popup.isShowing) {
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
                    dismissPopupQuietly(popup)
                    restoreAnchorFocus(anchor)
                }
                .start()
        } else {
            dismissPopupQuietly(popup)
            restoreAnchorFocus(anchor)
        }
    }

    private fun bindLanInputServer(
        a: MainActivity?,
        anchor: View?,
        session: QrSessionState?,
    ): Boolean {
        if (a == null || anchor == null || session == null || a.isFinishing || a.isDestroyed) return false
        closeLanServer(session)
        return try {
            val lanIp = PhoneConfigDialog.lanAddress()
            val fieldSpec = RemoteInputServer.FieldSpec(
                "${session.driveLabel} 凭据配置",
                "粘贴 ${session.driveLabel} Cookie 或 Token。提交后仅保存，可在网盘账号页手动同步。",
                "",
                true,
                false,
                false,
                RemoteInputServer.DEFAULT_MAX_CHARS,
            )
            val server = RemoteInputServer(fieldSpec) { rawText, clear ->
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || currentSession !== session || !matchesCurrentConfigCenter(a, session)) {
                        return@post
                    }
                    val trimmed = rawText?.trim().orEmpty()
                    if (clear || trimmed.isEmpty()) {
                        a.toast("未提交有效凭据")
                        return@post
                    }
                    val saved = NetdiskCookieSync.saveDirectDriveCredential(a, session.driveKey, trimmed)
                    if (!saved) {
                        a.toast("凭据格式无效（请粘贴完整 Cookie 或 Token）")
                        return@post
                    }
                    finalizeSuccess(session, directEntry = true)
                }
            }
            session.lanServer = server
            session.companionToken = KinoCompanionServer.registerActiveRoute(
                "netdisk",
                "${session.driveLabel} 扫码登录",
                server.port(),
            )
            val companionUrl = if (KinoCompanionServer.isRunning()) {
                KinoCompanionServer.currentRouteUrl("netdisk")
            } else {
                ""
            }
            val targetUrl = companionUrl.ifEmpty { server.address(lanIp) }
            val hint = "${session.driveLabel} · 手机扫码填凭据"
            if (!session.isSurfaceShowing()) {
                presentQrSurface(a, anchor, session, hint)
            } else {
                session.renderStatus(hint)
            }
            TvQrInputHelper.renderQrBitmap(targetUrl, a.dp(188f))?.let { session.renderBitmap(it) }
            session.capturedAtMs = SystemClock.uptimeMillis()
            scheduleMonitorLoop(session)
            true
        } catch (_: Throwable) {
            dismissActive(false)
            a.toast("未检测到局域网连接，请确认电视已连网")
            false
        }
    }

    private fun finalizeSuccess(session: QrSessionState?, directEntry: Boolean) {
        if (session == null || session.completed || session.closing) return
        session.completed = true
        session.pollRunnable?.let {
            uiHandler().removeCallbacks(it)
            session.pollRunnable = null
        }
        closeLanServer(session)

        val activity = session.activityRef.get()
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            session.statusTextView?.let { tv ->
                tv.text = "扫码成功"
                tv.setTextColor(0xFFF2F4F8.toInt())
            }
            session.successCallback?.run()
            activity.toast(
                if (directEntry) "${session.driveLabel} 凭据已保存，可手动同步到全部源"
                else "${session.driveLabel} 扫码成功"
            )
        }
        uiHandler().postDelayed(
            {
                if (currentSession === session) {
                    dismissActive(true)
                } else {
                    dismissPopupQuietly(session.popupWindow)
                }
            },
            320L,
        )
    }

    private fun checkPersistedCredential(a: MainActivity, session: QrSessionState) {
        val now = SystemClock.uptimeMillis()
        if (session.confirmedAtMs == 0L || session.receiptChecking || now - session.lastReceiptCheckMs < RECEIPT_CHECK_THROTTLE_MS) {
            return
        }
        if (!canAcceptPanReceipt(session)) {
            if (now - session.confirmedAtMs >= PERSIST_GRACE_MS) {
                finalizeWithoutCredential(a, session)
            }
            return
        }
        val baselineSnapshot = HashSet(session.baselineRecords)
        session.receiptChecking = true
        session.lastReceiptCheckMs = now
        a.worker.execute {
            val delta = NetdiskCookieSync.newQrLogin(
                baselineSnapshot,
                NetdiskCookieSync.qrLoginRecords(a, session.driveKey, true),
            )
            a.ui.post {
                session.receiptChecking = false
                if (currentSession !== session ||
                    session.completed ||
                    session.closing ||
                    a.isFinishing || a.isDestroyed ||
                    !matchesCurrentConfigCenter(a, session)
                ) {
                    return@post
                }
                bindSource(a, session.sourceSite)
                if (currentSession !== session || !canAcceptPanReceipt(session)) return@post
                if (delta.isNotEmpty() &&
                    NetdiskCookieSync.saveDirectDriveCredential(a, session.driveKey, delta)
                ) {
                    finalizeSuccess(session, directEntry = false)
                } else if (session.confirmedAtMs > 0L &&
                    SystemClock.uptimeMillis() - session.confirmedAtMs >= PERSIST_GRACE_MS
                ) {
                    finalizeWithoutCredential(a, session)
                }
            }
        }
    }

    private fun finalizeWithoutCredential(a: MainActivity, session: QrSessionState) {
        val confirmed = isSuccessStatusText(session.lastCapturedStatus)
        a.toast(
            if (confirmed) "片源已确认登录。如需共享已保存的凭据，可手动同步到全部源"
            else "扫码窗口已关闭，尚未确认网盘登录"
        )
        if (confirmed) session.successCallback?.run()
        dismissActive(true)
    }

    private fun scheduleMonitorLoop(session: QrSessionState) {
        session.pollRunnable?.let { uiHandler().removeCallbacks(it) }
        val loop = object : Runnable {
            override fun run() {
                if (currentSession !== session || session.closing || session.completed) return
                val activity = session.activityRef.get()
                val anchor = session.anchorRef.get()
                if (activity == null ||
                    activity.isFinishing || activity.isDestroyed ||
                    !matchesCurrentConfigCenter(activity, session) ||
                    anchor == null ||
                    !anchor.isAttachedToWindow
                ) {
                    dismissActive(false)
                    return
                }

                val decor = session.capturedDecorRef?.get()
                if (decor != null && decor.isAttachedToWindow) {
                    syncCapturedWindow(activity, decor)
                } else if (session.capturedDecorRef != null) {
                    if (session.userCancelled || isFailureStatusText(session.lastCapturedStatus)) {
                        dismissActive(true)
                        return
                    }
                    session.pluginWindowClosed = true
                    if (session.confirmedAtMs == 0L) {
                        session.confirmedAtMs = SystemClock.uptimeMillis()
                    }
                } else if (session.capturedAtMs == 0L &&
                    SystemClock.uptimeMillis() - session.armedAtMs > ARM_TIMEOUT_MS
                ) {
                    dismissActive(false)
                    return
                }

                if (session.capturedAtMs > 0L && session.lanServer == null) {
                    bindSource(activity, session.sourceSite)
                    if (currentSession !== session) return
                    checkPersistedCredential(activity, session)
                }
                uiHandler().postDelayed(this, POLL_INTERVAL_MS)
            }
        }
        session.pollRunnable = loop
        uiHandler().postDelayed(loop, INITIAL_POLL_DELAY_MS)
    }

    private fun parkSpiderWindowOffscreen(a: MainActivity, decor: ViewGroup?) {
        if (decor == null) return
        try {
            decor.alpha = 0f
            val lp = decor.layoutParams as? WindowManager.LayoutParams ?: return
            val targetFlags = (lp.flags or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) and
                WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
            if (lp.flags != targetFlags ||
                lp.width != 1 ||
                lp.height != 1 ||
                lp.x != -10000 ||
                lp.y != -10000 ||
                lp.alpha != 0f
            ) {
                lp.flags = targetFlags
                lp.gravity = Gravity.TOP or Gravity.START
                lp.x = -10000
                lp.y = -10000
                lp.width = 1
                lp.height = 1
                lp.alpha = 0f
                lp.dimAmount = 0f
                val wm = a.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.updateViewLayout(decor, lp)
            }
        } catch (_: Throwable) {
        }
    }

    private fun presentQrSurface(
        a: MainActivity,
        anchor: View,
        session: QrSessionState,
        initialStatus: String?,
    ) {
        val statusHint = initialStatus?.trim()?.takeIf { it.isNotEmpty() } ?: "${session.driveLabel} · 扫码登录"
        if (a.isTvDevice()) {
            try { session.composeModal?.dismiss() } catch (_: Throwable) {}
            session.composeModal = KinoComposeQrModal.show(
                a = a,
                initialState = ComposeQrModalState(
                    title = "${session.driveLabel} · 扫码登录",
                    subtitle = "请使用对应网盘手机客户端扫码并在手机端确认授权",
                    statusText = statusHint,
                ),
                onDismissed = {
                    if (!session.suppressDismissHook && currentSession === session && !session.closing) {
                        session.userCancelled = true
                        dismissActive(false)
                    }
                },
            )
            return
        }

        val bubbleSide = a.dp(204f)
        val pad = a.dp(8f)
        val statusTv = a.text(statusHint, 10.5f, MainActivity.WHITE).apply {
            gravity = Gravity.CENTER
            isSingleLine = true
            includeFontPadding = false
            ellipsize = TextUtils.TruncateAt.END
        }
        val fm = statusTv.paint.fontMetrics
        val captionH = ceil((fm.descent - fm.ascent).toDouble()).toInt() + a.dp(4f)
        val captionGap = a.dp(4f)
        val edgeMargin = a.dp(14f)
        val bubbleW = min(
            bubbleSide,
            min(
                a.windowWidth() - 2 * edgeMargin,
                a.windowHeight() - 2 * edgeMargin - captionH - captionGap,
            ),
        )
        val qrSize = bubbleW - pad * 2
        val bubbleH = bubbleW + captionH + captionGap

        val anchorLoc = IntArray(2)
        anchor.getLocationInWindow(anchorLoc)
        val anchorW = max(a.dp(80f), anchor.width)
        val anchorH = max(a.dp(40f), anchor.height)

        val place = computePlacement(
            a.windowWidth(),
            a.windowHeight(),
            anchorLoc[0],
            anchorLoc[1],
            anchorLoc[0] + anchorW,
            anchorLoc[1] + anchorH,
            bubbleW,
            bubbleH,
            edgeMargin,
            a.dp(6f),
        )
        session.placement = place

        val card = a.vertical().apply {
            tag = "netdisk-qr-bubble"
            gravity = Gravity.CENTER
            clipChildren = true
            clipToPadding = true
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(0xF516161C.toInt())
                cornerRadius = a.dp(16f).toFloat()
                setStroke(max(1, a.dp(1f)), 0x46FFFFFF)
            }
            isFocusable = true
            isFocusableInTouchMode = true
        }
        UiCompat.setDefaultFocusHighlightEnabled(card, false)
        FocusMotion.applyZeroShadowOutline(card)

        val titleTv = a.text("${session.driveLabel} · 扫码", 12f, MainActivity.WHITE).apply {
            visibility = View.GONE
        }
        card.addView(titleTv, LinearLayout.LayoutParams(0, 0))

        val qrIv = ImageView(a).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = a.dp(11f).toFloat()
            }
            val innerPad = a.dp(5f)
            setPadding(innerPad, innerPad, innerPad, innerPad)
        }
        card.addView(qrIv, LinearLayout.LayoutParams(qrSize, qrSize))

        val captionLp = LinearLayout.LayoutParams(qrSize, captionH).apply {
            topMargin = captionGap
        }
        card.addView(statusTv, captionLp)

        val refreshBtn = a.button("刷新", "qr-bubble-refresh") {
            val src = session.sourceRefreshRef?.get()
            if (src != null && src.isAttachedToWindow) {
                src.performClick()
                statusTv.text = "正在刷新二维码…"
            }
        }.apply {
            visibility = View.GONE
            isFocusable = false
        }
        card.addView(refreshBtn, LinearLayout.LayoutParams(0, 0))

        val closeBtn = a.button("关闭", "qr-bubble-close") {
            session.userCancelled = true
            dismissActive(true)
        }.apply {
            visibility = View.GONE
            isFocusable = false
        }
        card.addView(closeBtn, LinearLayout.LayoutParams(0, 0))

        val keyHandler = View.OnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_UP) return@OnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    session.userCancelled = true
                    dismissActive(true)
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> {
                    val src = session.sourceRefreshRef?.get()
                    if (src != null && src.isAttachedToWindow) {
                        src.performClick()
                        statusTv.text = "正在刷新二维码…"
                    } else {
                        session.userCancelled = true
                        dismissActive(true)
                    }
                    true
                }
                else -> false
            }
        }
        card.setOnKeyListener(keyHandler)

        val wrapper = FrameLayout(a).apply {
            tag = "netdisk-qr-bubble"
            setOnKeyListener(keyHandler)
            addView(card, FrameLayout.LayoutParams(bubbleW, bubbleH))
        }

        val popup = PopupWindow(wrapper, bubbleW, bubbleH, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = !a.isTvDevice()
            isTouchable = true
            setOnDismissListener {
                if (!session.suppressDismissHook && currentSession === session && !session.closing) {
                    session.userCancelled = true
                    dismissActive(false)
                }
            }
        }

        session.popupWindow = popup
        session.cardContainer = card
        session.qrImageView = qrIv
        session.titleTextView = titleTv
        session.statusTextView = statusTv
        session.refreshButton = refreshBtn
        session.closeButton = closeBtn

        card.pivotX = place.pivotX
        card.pivotY = place.pivotY
        card.scaleX = 0.22f
        card.scaleY = 0.22f
        card.alpha = 0f

        try {
            popup.showAtLocation(anchor.rootView, Gravity.NO_GRAVITY, place.x, place.y)
            card.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(200L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            card.post { card.requestFocus() }
        } catch (_: Throwable) {
            currentSession = null
        }
    }

    private fun matchesCurrentConfigCenter(a: MainActivity, session: QrSessionState): Boolean =
        a.config === session.boundConfig &&
            AccountPanel.findConfigCenterSite(a) === session.boundCenterSite

    private fun isSoleVerifiedPanEngine(a: MainActivity, owner: SourceEngine?): Boolean {
        for (engine in a.engines.values) {
            if (engine !== owner && AccountPanel.isVerifiedPanEngine(engine)) return false
        }
        return true
    }

    private fun canAcceptPanReceipt(session: QrSessionState): Boolean =
        session.verifiedPanStore &&
            session.exclusivePanStore &&
            !session.userCancelled &&
            !isFailureStatusText(session.lastCapturedStatus) &&
            (isSuccessStatusText(session.lastCapturedStatus) || session.pluginWindowClosed)

    private fun persistQuarkMobileTicket(a: MainActivity, ticket: String) {
        try {
            a.applicationContext
                .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("quark_st_val", ticket)
                .apply()
        } catch (_: Throwable) {
        }
    }

    private fun closeLanServer(session: QrSessionState) {
        val server = session.lanServer ?: return
        session.lanServer = null
        try {
            server.close()
        } catch (_: Throwable) {
        }
    }

    private fun dismissPopupQuietly(popup: PopupWindow?) {
        if (popup == null) return
        try {
            if (popup.isShowing) popup.dismiss()
        } catch (_: Throwable) {
        }
    }

    private fun restoreAnchorFocus(anchor: View?) {
        if (anchor != null && anchor.isAttachedToWindow) {
            anchor.requestFocus()
        }
    }

    private fun sleepSafely(ms: Long): Boolean {
        return try {
            Thread.sleep(ms)
            true
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private fun clampInt(value: Int, lo: Int, hi: Int): Int {
        if (hi < lo) return lo
        return max(lo, min(hi, value))
    }

    private fun drawableToBitmapSafe(drawable: Drawable): Bitmap? {
        return try {
            if (drawable is BitmapDrawable) {
                val bmp = drawable.bitmap
                if (bmp != null && !bmp.isRecycled) return bmp
            }
            val w = drawable.intrinsicWidth
            val h = drawable.intrinsicHeight
            if (w <= 0 || h <= 0 || w > MAX_BITMAP_SIDE || h > MAX_BITMAP_SIDE) return null
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            out
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveStatusText(root: View, fallbackTitle: String): String {
        val candidate = StringBuilder()
        scanStatusViews(root, candidate, 0)
        val text = candidate.toString().trim()
        if (text.isEmpty() || text == fallbackTitle) return "请使用手机扫码并在手机端确认"
        return if (text.length > 42) text.substring(0, 41) + "…" else text
    }

    private fun scanStatusViews(view: View?, out: StringBuilder, depth: Int) {
        if (view == null || depth > MAX_TRAVERSAL_DEPTH) return
        if (view is TextView && view !is Button && view.visibility == View.VISIBLE) {
            val raw = view.text?.toString()
            if (raw != null) {
                val clean = SPACE_PATTERN.matcher(raw).replaceAll(" ").trim()
                if (clean.isNotEmpty() && !clean.startsWith("http")) {
                    if (isSuccessStatusText(clean) || isFailureStatusText(clean)) {
                        out.setLength(0)
                        out.append(clean)
                        return
                    }
                    if (out.isEmpty() && clean.length >= 3) {
                        out.append(clean)
                    }
                }
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                scanStatusViews(view.getChildAt(i), out, depth + 1)
            }
        }
    }

    private fun locateRefreshButton(view: View?, depth: Int): Button? {
        if (view == null || depth > MAX_TRAVERSAL_DEPTH) return null
        if (view is Button && view.visibility == View.VISIBLE) {
            val label = view.text?.toString()?.trim().orEmpty()
            if (label.contains("刷新") || label.contains("重新") || label.contains("换一")) {
                return view
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = locateRefreshButton(view.getChildAt(i), depth + 1)
                if (found != null) return found
            }
        }
        return null
    }
}
