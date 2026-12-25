// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.math.max
import kotlin.math.min
import com.poixtig.kino.core.KinoAppHost

/**
 * TV remote input helper: adapts [EditText] controls for D-pad navigation, attaches a crisp
 * inline QR code icon button beside every TV text field, and extends an anchored speech-bubble QR
 * popover directly from that icon button so users can send text from their phone over LAN.
 */
internal object TvQrInputHelper {
    const val TAG_WRAPPED_INPUT = "tv-qr-wrapped-input"
    const val TAG_QR_BUTTON = "tv-qr-input-button"
    const val TAG_QR_BUBBLE = "tv-qr-input-bubble"

    const val EDGE_TOP = 0
    const val EDGE_BOTTOM = 1
    const val EDGE_LEFT = 2

    internal class BubblePlacement @JvmOverloads constructor(
        @JvmField val x: Int,
        @JvmField val y: Int,
        @JvmField val pointerEdge: Int,
        @JvmField val pointerOffsetPx: Int,
        @JvmField val resolvedWidth: Int = 0,
        @JvmField val resolvedHeight: Int = 0,
        @JvmField val needsScroll: Boolean = false
    )

    private var activeBubble: ActiveBubble? = null

    private class ActiveBubble(
        val popup: PopupWindow?,
        val server: RemoteInputServer?,
        val anchor: View?,
        val detachListener: View.OnAttachStateChangeListener?
    ) {
        var companionToken: String? = null
        var companionRouteToken: String? = null
        var dismissed = false

        fun close() {
            if (dismissed) return
            dismissed = true
            if (activeBubble === this) activeBubble = null
            if (anchor != null && detachListener != null) {
                try {
                    anchor.removeOnAttachStateChangeListener(detachListener)
                } catch (_: Throwable) {
                }
            }
            companionToken?.takeIf { it.isNotEmpty() }?.let {
                KinoCompanionServer.clearActivePrompt(it)
                companionToken = null
            }
            companionRouteToken?.takeIf { it.isNotEmpty() }?.let {
                KinoCompanionServer.clearActiveRoute(it)
                companionRouteToken = null
            }
            if (server != null) {
                try {
                    server.close()
                } catch (_: Throwable) {
                }
            }
            if (popup != null && popup.isShowing) {
                try {
                    popup.dismiss()
                } catch (_: Throwable) {
                }
            }
        }
    }

    @JvmStatic
    fun isActive(): Boolean {
        val cur = activeBubble
        return cur != null && !cur.dismissed && cur.popup != null && cur.popup.isShowing
    }

    @JvmStatic
    fun dismissActive() {
        activeBubble?.close()
    }

    @JvmStatic
    fun computeBubblePlacement(
        anchorLeft: Int,
        anchorTop: Int,
        anchorW: Int,
        anchorH: Int,
        bubbleW: Int,
        bubbleH: Int,
        screenW: Int,
        screenH: Int,
        marginPx: Int,
        gapPx: Int,
        cornerGuardPx: Int,
        preferSide: Boolean
    ): BubblePlacement {
        val realW = max(1, screenW)
        val realH = max(1, screenH)
        val effMarginX = if (realW > marginPx * 2) max(0, marginPx) else max(0, min(marginPx, realW / 16))
        val effMarginY = if (realH > marginPx * 2) max(0, marginPx) else max(0, min(marginPx, realH / 16))
        val maxW = max(1, realW - effMarginX * 2)
        val maxH = max(1, realH - effMarginY * 2)
        val effW = max(1, min(max(1, bubbleW), maxW))
        val effH = max(1, min(max(1, bubbleH), maxH))
        val needsScroll = bubbleW > maxW || bubbleH > maxH
        val anchorCx = anchorLeft + max(1, anchorW) / 2
        val anchorCy = anchorTop + max(1, anchorH) / 2

        if (preferSide && anchorLeft + anchorW + gapPx + effW + effMarginX <= realW) {
            val x = clamp(anchorLeft + anchorW + gapPx, effMarginX, realW - effMarginX - effW)
            val y = clamp(anchorCy - effH / 3, effMarginY, realH - effMarginY - effH)
            val guardY = min(cornerGuardPx, max(0, effH / 2))
            val offsetY = clamp(anchorCy - y, guardY, max(guardY, effH - guardY))
            return BubblePlacement(x, y, EDGE_LEFT, offsetY, effW, effH, needsScroll)
        }

        val fitsBelow = anchorTop + anchorH + gapPx + effH + effMarginY <= realH
        val fitsAbove = anchorTop - gapPx - effH >= effMarginY
        val fitsRight = anchorLeft + anchorW + gapPx + effW + effMarginX <= realW
        if (!fitsBelow && !fitsAbove && fitsRight && !needsScroll) {
            val x = clamp(anchorLeft + anchorW + gapPx, effMarginX, realW - effMarginX - effW)
            val y = clamp(anchorCy - effH / 2, effMarginY, realH - effMarginY - effH)
            val guardY = min(cornerGuardPx, max(0, effH / 2))
            val offsetY = clamp(anchorCy - y, guardY, max(guardY, effH - guardY))
            return BubblePlacement(x, y, EDGE_LEFT, offsetY, effW, effH, needsScroll)
        }

        val edge: Int
        val y: Int
        if (fitsBelow || (!fitsAbove && (realH - (anchorTop + anchorH)) >= anchorTop)) {
            edge = EDGE_TOP
            y = clamp(anchorTop + anchorH + gapPx, effMarginY, realH - effMarginY - effH)
        } else {
            edge = EDGE_BOTTOM
            y = clamp(anchorTop - gapPx - effH, effMarginY, realH - effMarginY - effH)
        }
        val desiredX = (anchorLeft + anchorW) - effW + min(cornerGuardPx / 2, anchorW / 2)
        val x = clamp(desiredX, effMarginX, realW - effMarginX - effW)
        val guardX = min(cornerGuardPx, max(0, effW / 2))
        val offsetX = clamp(anchorCx - x, guardX, max(guardX, effW - guardX))
        return BubblePlacement(x, y, edge, offsetX, effW, effH, needsScroll)
    }

    private fun clamp(value: Int, minVal: Int, maxVal: Int): Int {
        if (maxVal < minVal) return minVal
        return max(minVal, min(maxVal, value))
    }

    @JvmStatic
    fun wrap(a: KinoAppHost?, input: EditText?, fieldLabel: String?): View? =
        wrap(a, input, fieldLabel, false, false, false, null)

    @JvmStatic
    fun wrap(
        a: KinoAppHost?,
        input: EditText?,
        fieldLabel: String?,
        multiline: Boolean,
        password: Boolean,
        numericPin: Boolean,
        onSubmitted: Runnable?
    ): View? = wrapInternal(a, input, fieldLabel, multiline, password, numericPin, onSubmitted, "", "", null, null)

    @JvmStatic
    fun wrapWithFileUpload(
        a: KinoAppHost?,
        input: EditText?,
        fieldLabel: String?,
        multiline: Boolean,
        fileAccept: String?,
        fileHint: String?,
        fileListener: RemoteInputServer.FileListener?,
        onFileImported: Runnable?
    ): View? = wrapInternal(a, input, fieldLabel, multiline, false, false, null, fileAccept, fileHint, fileListener, onFileImported)

    private fun wrapInternal(
        a: KinoAppHost?,
        input: EditText?,
        fieldLabel: String?,
        multiline: Boolean,
        password: Boolean,
        numericPin: Boolean,
        onSubmitted: Runnable?,
        fileAccept: String?,
        fileHint: String?,
        fileListener: RemoteInputServer.FileListener?,
        onFileImported: Runnable?
    ): View? {
        if (a == null || input == null) return input
        adaptEditTextForTv(a, input)
        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        row.tag = TAG_WRAPPED_INPUT
        row.gravity = if (multiline) Gravity.TOP else Gravity.CENTER_VERTICAL
        row.clipChildren = false
        row.clipToPadding = false
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val btnSize = a.dpPx(40f)
        val qrBtn = buildQrIconButton(a, TAG_QR_BUTTON, "扫码输入${if (fieldLabel == null) "" else " $fieldLabel"}")
        qrBtn.setOnClickListener {
            showFieldBubble(
                a, qrBtn, input, fieldLabel, multiline, password, numericPin,
                onSubmitted, fileAccept, fileHint, fileListener, onFileImported
            )
        }
        val qrLp = LinearLayout.LayoutParams(btnSize, btnSize)
        qrLp.leftMargin = a.dpPx(8f)
        if (multiline) qrLp.topMargin = a.dpPx(2f)
        row.addView(qrBtn, qrLp)
        return row
    }

    @JvmStatic
    fun attachToExistingPluginEditText(a: KinoAppHost?, input: EditText?) {
        if (a == null || input == null) return
        if (java.lang.Boolean.TRUE == input.getTag(AppDialog.TAG_EDIT_STYLED)) return
        val ll = input.parent as? LinearLayout ?: return
        if (TAG_WRAPPED_INPUT == ll.tag) return
        val idx = ll.indexOfChild(input)
        if (idx < 0) return

        val rawLabel = input.hint?.toString()?.trim().orEmpty().ifEmpty { "输入内容" }
        val label = if (rawLabel.length > 16) "扫码输入内容" else rawLabel
        val multiline = (input.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        val variation = input.inputType and InputType.TYPE_MASK_VARIATION
        val password = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
            variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD

        if (ll.orientation == LinearLayout.HORIZONTAL) {
            if (ll.findViewWithTag<View>(TAG_QR_BUTTON) != null) return
            input.setTag(AppDialog.TAG_EDIT_STYLED, java.lang.Boolean.TRUE)
            adaptEditTextForTv(a, input)
            val hLp = input.layoutParams as? LinearLayout.LayoutParams
            if (hLp != null && (hLp.width == ViewGroup.LayoutParams.MATCH_PARENT || (hLp.width < 0 && hLp.weight <= 0f))) {
                hLp.width = 0
                hLp.weight = 1f
                input.layoutParams = hLp
            }
            val qrBtn = buildQrIconButton(a, TAG_QR_BUTTON, "扫码输入")
            qrBtn.setOnClickListener { showFieldBubble(a, qrBtn, input, label, multiline, password, false, null) }
            val qrLp = LinearLayout.LayoutParams(a.dpPx(40f), a.dpPx(40f))
            qrLp.leftMargin = a.dpPx(6f)
            qrLp.rightMargin = a.dpPx(6f)
            qrLp.gravity = Gravity.CENTER_VERTICAL
            ll.addView(qrBtn, idx + 1, qrLp)
            return
        }
        if (ll.orientation != LinearLayout.VERTICAL) return

        input.setTag(AppDialog.TAG_EDIT_STYLED, java.lang.Boolean.TRUE)
        adaptEditTextForTv(a, input)
        val oldLp = input.layoutParams
        ll.removeViewAt(idx)

        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        row.tag = TAG_WRAPPED_INPUT
        row.gravity = if (multiline) Gravity.TOP else Gravity.CENTER_VERTICAL
        row.clipChildren = false
        row.clipToPadding = false
        row.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val qrBtn = buildQrIconButton(a, TAG_QR_BUTTON, "扫码输入")
        qrBtn.setOnClickListener { showFieldBubble(a, qrBtn, input, label, multiline, password, false, null) }
        val qrLp = LinearLayout.LayoutParams(a.dpPx(40f), a.dpPx(40f))
        qrLp.leftMargin = a.dpPx(8f)
        row.addView(qrBtn, qrLp)

        val wrapLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        if (oldLp is ViewGroup.MarginLayoutParams) {
            wrapLp.setMargins(oldLp.leftMargin, oldLp.topMargin, oldLp.rightMargin, oldLp.bottomMargin)
        }
        ll.addView(row, idx, wrapLp)
    }

    @JvmStatic
    fun showLanConfigQrDialog(a: KinoAppHost?, title: String?, lanUrl: String?) {
        if (a == null || !a.isHostAlive() || lanUrl.isNullOrEmpty()) return
        val box = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        box.gravity = Gravity.CENTER_HORIZONTAL
        val tip = qrText(a, "请确保手机同 Wi-Fi 且关闭 VPN 后扫码打开：\n$lanUrl", 13f, 0xffd0d6e2.toInt())
        tip.gravity = Gravity.CENTER
        tip.setPadding(0, 0, 0, a.dpPx(12f))
        box.addView(tip)

        val sz = a.dpPx(if (a.isTvMode()) 172f else 196f)
        val iv = ImageView(a.asActivity())
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        val frame = GradientDrawable()
        frame.setColor(Color.WHITE)
        frame.cornerRadius = a.dpPx(14f).toFloat()
        iv.background = frame
        val pad = a.dpPx(8f)
        iv.setPadding(pad, pad, pad, pad)
        try {
            iv.setImageBitmap(renderQrBitmap(lanUrl, sz))
        } catch (_: Exception) {
        }
        box.addView(iv, LinearLayout.LayoutParams(sz, sz))

        AppDialog.Builder(a)
            .setTitle(title?.trim().orEmpty().ifEmpty { "手机扫码网页配置" })
            .setView(box)
            .setPositiveButton("关闭", null)
            .show()
    }

    @JvmStatic
    fun adaptEditTextForTv(a: KinoAppHost?, input: EditText?) {
        if (a == null || input == null) return
        UiCompat.setDefaultFocusHighlightEnabled(input, false)
        UiCompat.setShowSoftInputOnFocus(input, false)
        input.isLongClickable = false
        input.setTextIsSelectable(false)
        input.setOnClickListener {
            UiCompat.setShowSoftInputOnFocus(input, true)
            input.requestFocus()
            try {
                val imm = a.asActivity().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Throwable) {
            }
        }
        val prevFocus = input.onFocusChangeListener
        input.onFocusChangeListener = View.OnFocusChangeListener { v, focused ->
            if (!focused) UiCompat.setShowSoftInputOnFocus(input, false)
            if (prevFocus != null) {
                prevFocus.onFocusChange(v, focused)
            } else {
                FocusMotion.style(
                    a, input, focused, TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.SURFACE_GLASS_HIGH,
                    12, 0xfff5f5f7.toInt(), 0xfff5f5f7.toInt(), true, 1.005f
                )
            }
        }
    }

    @JvmStatic
    fun buildQrIconButton(a: KinoAppHost, tag: String?, contentDescription: String?): View {
        val iconBtn = object : View(a.asActivity()) {
            private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val box = RectF()

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width
                val h = height
                if (w <= 0 || h <= 0) return
                val tint = if (hasFocus()) 0xff0b0e14.toInt() else 0xf2f5f5f7.toInt()
                val s = min(w, h) * 0.56f
                val ox = (w - s) * 0.5f
                val oy = (h - s) * 0.5f
                val unit = s / 7f
                val sw = max(1.5f, unit * 0.62f)
                val cr = unit * 0.35f

                strokePaint.style = Paint.Style.STROKE
                strokePaint.strokeWidth = sw
                strokePaint.color = tint
                fillPaint.style = Paint.Style.FILL
                fillPaint.color = tint

                drawFinder(canvas, ox, oy, unit * 3f, cr)
                drawFinder(canvas, ox + unit * 4f, oy, unit * 3f, cr)
                drawFinder(canvas, ox, oy + unit * 4f, unit * 3f, cr)

                drawDot(canvas, ox + unit * 4.0f, oy + unit * 4.0f, unit * 1.1f)
                drawDot(canvas, ox + unit * 5.9f, oy + unit * 4.0f, unit * 1.1f)
                drawDot(canvas, ox + unit * 4.95f, oy + unit * 4.95f, unit * 1.1f)
                drawDot(canvas, ox + unit * 4.0f, oy + unit * 5.9f, unit * 1.1f)
                drawDot(canvas, ox + unit * 5.9f, oy + unit * 5.9f, unit * 1.1f)
            }

            private fun drawFinder(canvas: Canvas, x: Float, y: Float, size: Float, radius: Float) {
                val inset = strokePaint.strokeWidth * 0.5f
                box.set(x + inset, y + inset, x + size - inset, y + size - inset)
                canvas.drawRoundRect(box, radius, radius, strokePaint)
                val pip = size * 0.34f
                val px = x + (size - pip) * 0.5f
                val py = y + (size - pip) * 0.5f
                box.set(px, py, px + pip, py + pip)
                canvas.drawRoundRect(box, radius * 0.5f, radius * 0.5f, fillPaint)
            }

            private fun drawDot(canvas: Canvas, x: Float, y: Float, size: Float) {
                box.set(x, y, x + size, y + size)
                canvas.drawRoundRect(box, size * 0.25f, size * 0.25f, fillPaint)
            }
        }
        iconBtn.tag = tag ?: TAG_QR_BUTTON
        iconBtn.contentDescription = contentDescription ?: "手机扫码输入"
        iconBtn.isFocusable = true
        iconBtn.isFocusableInTouchMode = true
        iconBtn.isClickable = true
        UiCompat.setDefaultFocusHighlightEnabled(iconBtn, false)
        iconBtn.elevation = 0f
        iconBtn.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dpPx(10f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dpPx(1f)))
        a.attachPressFeedback(iconBtn)
        iconBtn.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            FocusMotion.unclipAncestors(iconBtn)
            TvSurface.applyRounded(
                iconBtn,
                if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dpPx(10f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                if (focused) maxOf(2, a.dpPx(2f)) else maxOf(1, a.dpPx(1f))
            )
            UiCompat.setElevation(iconBtn, if (focused) a.dpPx(6f).toFloat() else 0f)
            iconBtn.animate()
                .scaleX(if (focused) 1.07f else 1f)
                .scaleY(if (focused) 1.07f else 1f)
                .setDuration(if (a.isReducedMotion) 0 else 120)
                .start()
            iconBtn.invalidate()
        }
        return iconBtn
    }

    @JvmStatic
    fun showFieldBubble(
        a: KinoAppHost?,
        anchor: View?,
        targetInput: EditText?,
        fieldLabel: String?,
        multiline: Boolean,
        password: Boolean,
        numericPin: Boolean,
        onSubmitted: Runnable?
    ) {
        showFieldBubble(a, anchor, targetInput, fieldLabel, multiline, password, numericPin, onSubmitted, "", "", null, null)
    }

    @JvmStatic
    fun showFieldBubble(
        a: KinoAppHost?,
        anchor: View?,
        targetInput: EditText?,
        fieldLabel: String?,
        multiline: Boolean,
        password: Boolean,
        numericPin: Boolean,
        onSubmitted: Runnable?,
        fileAccept: String?,
        fileHint: String?,
        fileListener: RemoteInputServer.FileListener?,
        onFileImported: Runnable?
    ) {
        if (a == null || anchor == null || targetInput == null || !a.isHostAlive()) return
        val cur = activeBubble
        if (cur != null && cur.anchor === anchor && !cur.dismissed) {
            dismissActive()
            return
        }
        dismissActive()
        try {
            val ip = PhoneConfigDialog.lanAddress()
            val label = if (fieldLabel.isNullOrBlank()) "手机扫码输入" else "扫码 · ${fieldLabel.trim()}"
            val hintStr = targetInput.hint?.toString().orEmpty()
            val curStr = targetInput.text?.toString().orEmpty()
            val spec = RemoteInputServer.FieldSpec(
                label, hintStr, curStr, multiline, password, numericPin,
                if (numericPin) 4 else RemoteInputServer.DEFAULT_MAX_CHARS, fileAccept, fileHint
            )
            val statusHolder = arrayOfNulls<TextView>(1)
            val bubbleRef = arrayOfNulls<ActiveBubble>(1)
            val wrappedFileHandler = fileListener?.let { fl ->
                RemoteInputServer.FileListener { fileName, data ->
                    val resultMsg = fl.onFile(fileName, data)
                    a.uiHandler.post {
                        if (!a.isHostAlive()) return@post
                        statusHolder[0]?.let {
                            it.text = if (!resultMsg.isNullOrEmpty()) "✓ $resultMsg" else "✓ 文件已导入"
                            it.setTextColor(0xFFF2F4F8.toInt())
                        }
                        a.uiHandler.postDelayed({
                            bubbleRef[0]?.close()
                            onFileImported?.run()
                        }, 450L)
                    }
                    resultMsg
                }
            }
            val textDelivery = KinoCompanionServer.PromptHandler { text, clear ->
                a.uiHandler.post {
                    if (!a.isHostAlive()) return@post
                    val next = if (clear || text == null) "" else text
                    targetInput.setText(next)
                    targetInput.setSelection(next.length)
                    statusHolder[0]?.let {
                        it.text = if (clear) "✓ 已清空" else "✓ 已填入输入框"
                        it.setTextColor(0xFFF2F4F8.toInt())
                    }
                    a.showToast(if (clear) "已清空输入内容" else "已接收手机同步输入")
                    onSubmitted?.run()
                    if (!clear) {
                        a.uiHandler.postDelayed({
                            bubbleRef[0]?.close()
                            targetInput.requestFocus()
                        }, 350L)
                    }
                }
            }
            if (!KinoCompanionServer.isRunning()) {
                try {
                    a.ensureCompanionServerStarted()
                } catch (_: Throwable) {
                }
            }
            val companionUrl = if (fileListener == null && KinoCompanionServer.isRunning()) {
                KinoCompanionServer.currentUrl()
            } else ""
            if (companionUrl.isNotEmpty()) {
                val token = KinoCompanionServer.registerActivePrompt(label, spec.hint, spec.initialValue, textDelivery)
                showAnchoredBubble(
                    a, anchor, label, companionUrl, "请确保手机同 Wi-Fi 且关闭 VPN\n$companionUrl",
                    false, null, statusHolder, bubbleRef
                )
                bubbleRef[0]?.companionToken = token
                return
            }
            val server = RemoteInputServer(spec, { text, clear -> textDelivery.onText(text, clear) }, wrappedFileHandler)
            var routeToken = ""
            var url = server.address(ip)
            if (KinoCompanionServer.isRunning() && server.port() > 0) {
                routeToken = KinoCompanionServer.registerActiveRoute("input", label, server.port())
                val cUrl = KinoCompanionServer.currentRouteUrl("input")
                if (!cUrl.isNullOrEmpty()) url = cUrl
            }
            val bubbleHint = if (fileListener != null) "伴侣已同步 · 扫码输入或上传文件" else "手机同 Wi-Fi 扫码发送 · 返回键关闭"
            showAnchoredBubble(a, anchor, label, url, bubbleHint, false, server, statusHolder, bubbleRef)
            if (routeToken.isNotEmpty()) bubbleRef[0]?.companionRouteToken = routeToken
        } catch (_: Exception) {
            a.showToast("未检测到局域网连接，请确认电视已连网")
        }
    }

    @JvmStatic
    fun showSearchBubble(a: KinoAppHost?, anchor: View?, url: String?) {
        if (a == null || anchor == null || url.isNullOrEmpty() || !a.isHostAlive()) return
        val cur = activeBubble
        if (cur != null && cur.anchor === anchor && !cur.dismissed) {
            dismissActive()
            return
        }
        dismissActive()
        try {
            showAnchoredBubble(
                a, anchor, "手机扫码输入搜索词", url, "同 Wi-Fi 扫码输入中文/拼音 · 返回关闭",
                true, null, arrayOfNulls(1), arrayOfNulls(1)
            )
        } catch (_: Exception) {
            a.showToast("无法生成扫码气泡，请稍后重试")
        }
    }

    @Throws(Exception::class)
    private fun showAnchoredBubble(
        a: KinoAppHost,
        anchor: View,
        title: String,
        url: String,
        hintText: String,
        preferSide: Boolean,
        ownedServer: RemoteInputServer?,
        statusHolder: Array<TextView?>,
        bubbleRef: Array<ActiveBubble?>
    ) {
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val anchorW = if (anchor.width > 0) anchor.width else a.dpPx(40f)
        val anchorH = if (anchor.height > 0) anchor.height else a.dpPx(40f)
        val visibleRect = Rect()
        a.asActivity().window?.decorView?.getWindowVisibleDisplayFrame(visibleRect)
        val screenW = if (visibleRect.width() > 0) {
            min(a.hostWindowWidth(), visibleRect.width())
        } else {
            max(a.hostWindowWidth(), a.asActivity().resources.displayMetrics.widthPixels)
        }
        val screenH = if (visibleRect.height() > 0) {
            min(a.hostWindowHeight(), visibleRect.height())
        } else {
            max(a.hostWindowHeight(), a.asActivity().resources.displayMetrics.heightPixels)
        }
        val marginPx = a.dpPx(14f)
        val availW = max(a.dpPx(150f), screenW - marginPx * 2)
        val availH = max(a.dpPx(140f), screenH - marginPx * 2)
        val qrPx = min(a.dpPx(146f), max(a.dpPx(104f), min(availW - a.dpPx(42f), availH - a.dpPx(110f))))
        val qrBoxPx = qrPx + a.dpPx(14f)
        val bubbleContentW = min(a.dpPx(224f), max(qrBoxPx + a.dpPx(24f), availW - a.dpPx(12f)))
        val arrowDepth = a.dpPx(9f)
        val padH = a.dpPx(14f)
        val padV = a.dpPx(12f)
        val estBubbleH = qrBoxPx + a.dpPx(98f) + arrowDepth
        val estBubbleW = bubbleContentW + if (preferSide) arrowDepth else 0

        val placement = computeBubblePlacement(
            loc[0], loc[1], anchorW, anchorH, estBubbleW, estBubbleH,
            screenW, screenH, marginPx, a.dpPx(4f), a.dpPx(24f), preferSide
        )

        val card = BubbleCardView(a.asActivity(), placement.pointerEdge, placement.pointerOffsetPx, arrowDepth, a.dpPx(16f))
        card.tag = TAG_QR_BUBBLE
        card.orientation = LinearLayout.VERTICAL
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.setPadding(
            padH + if (placement.pointerEdge == EDGE_LEFT) arrowDepth else 0,
            padV + if (placement.pointerEdge == EDGE_TOP) arrowDepth else 0,
            padH,
            padV + if (placement.pointerEdge == EDGE_BOTTOM) arrowDepth else 0
        )

        val titleView = qrText(a, title, 13f, 0xfff5f5f7.toInt())
        titleView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        titleView.isSingleLine = true
        titleView.ellipsize = TextUtils.TruncateAt.END
        titleView.gravity = Gravity.CENTER
        titleView.maxWidth = bubbleContentW - padH * 2
        card.addView(titleView, LinearLayout.LayoutParams(-2, -2))

        val qrImg = ImageView(a.asActivity())
        qrImg.tag = "tv-qr-bubble-image"
        qrImg.contentDescription = title
        qrImg.setImageBitmap(renderQrBitmap(url, qrPx))
        val qrPad = a.dpPx(7f)
        qrImg.setPadding(qrPad, qrPad, qrPad, qrPad)
        qrImg.background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = a.dpPx(12f).toFloat() }
        val qrLp = LinearLayout.LayoutParams(qrBoxPx, qrBoxPx)
        qrLp.topMargin = a.dpPx(9f)
        card.addView(qrImg, qrLp)

        val statusView = qrText(a, hintText, 11.0f, TvDesignTokens.TEXT_SECONDARY)
        statusView.gravity = Gravity.CENTER
        statusView.maxLines = 2
        statusView.ellipsize = TextUtils.TruncateAt.END
        statusView.maxWidth = bubbleContentW - padH * 2
        val stLp = LinearLayout.LayoutParams(-2, -2)
        stLp.topMargin = a.dpPx(8f)
        card.addView(statusView, stLp)
        statusHolder[0] = statusView

        val addrView = qrText(a, url, 10f, TvDesignTokens.TEXT_PRIMARY)
        addrView.gravity = Gravity.CENTER
        addrView.isSingleLine = true
        addrView.ellipsize = TextUtils.TruncateAt.MIDDLE
        addrView.maxWidth = bubbleContentW - padH * 2
        val adLp = LinearLayout.LayoutParams(-2, -2)
        adLp.topMargin = a.dpPx(3f)
        card.addView(addrView, adLp)

        val popupW = min(availW, bubbleContentW + if (placement.pointerEdge == EDGE_LEFT) arrowDepth else 0)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(popupW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val actualH = max(qrBoxPx + a.dpPx(72f), card.measuredHeight)
        val finalPlacement = computeBubblePlacement(
            loc[0], loc[1], anchorW, anchorH, popupW, actualH,
            screenW, screenH, marginPx, a.dpPx(4f), a.dpPx(24f), preferSide
        )
        card.updatePointer(finalPlacement.pointerEdge, finalPlacement.pointerOffsetPx)
        card.setPadding(
            padH + if (finalPlacement.pointerEdge == EDGE_LEFT) arrowDepth else 0,
            padV + if (finalPlacement.pointerEdge == EDGE_TOP) arrowDepth else 0,
            padH,
            padV + if (finalPlacement.pointerEdge == EDGE_BOTTOM) arrowDepth else 0
        )

        var popupContent: View = card
        val resolvedPopupW = if (finalPlacement.resolvedWidth > 0) finalPlacement.resolvedWidth else popupW
        val resolvedPopupH = if (finalPlacement.needsScroll && finalPlacement.resolvedHeight > 0) {
            finalPlacement.resolvedHeight
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        if (finalPlacement.needsScroll && finalPlacement.resolvedHeight > 0) {
            val closeBtn = a.makeNavButton("关闭", "tv-qr-bubble-close") { dismissActive() }
            closeBtn.textSize = 12.5f
            val minH = a.dpPx(34f)
            closeBtn.minHeight = minH
            closeBtn.minimumHeight = minH
            val cLp = LinearLayout.LayoutParams(-1, minH)
            cLp.topMargin = a.dpPx(8f)
            card.addView(closeBtn, cLp)
            val sc = TvScrollView(a)
            sc.isVerticalScrollBarEnabled = false
            sc.addView(card, android.widget.FrameLayout.LayoutParams(resolvedPopupW, -2))
            popupContent = sc
        }
        val popup = PopupWindow(popupContent, resolvedPopupW, resolvedPopupH, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.isFocusable = true
        UiCompat.setElevation(card, a.dpPx(16f).toFloat())

        card.isFocusable = true
        card.isFocusableInTouchMode = true
        UiCompat.setDefaultFocusHighlightEnabled(card, false)
        card.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_UP &&
                (keyCode == KeyEvent.KEYCODE_BACK ||
                    keyCode == KeyEvent.KEYCODE_ESCAPE ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                dismissActive()
                anchor.requestFocus()
                true
            } else {
                false
            }
        }

        val detach = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = dismissActive()
        }
        val record = ActiveBubble(popup, ownedServer, anchor, detach)
        activeBubble = record
        bubbleRef[0] = record
        anchor.addOnAttachStateChangeListener(detach)
        popup.setOnDismissListener {
            record.close()
            if (anchor.isAttachedToWindow) anchor.requestFocus()
        }

        if (!a.isReducedMotion) {
            card.alpha = 0f
            card.scaleX = 0.92f
            card.scaleY = 0.92f
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, finalPlacement.x, finalPlacement.y)
        card.requestFocus()
        if (!a.isReducedMotion) {
            card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(140L).start()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun renderQrBitmap(content: String, sizePx: Int): Bitmap {
        val px = max(96, sizePx)
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px)
        val pixels = IntArray(px * px)
        for (y in 0 until px) {
            for (x in 0 until px) {
                pixels[y * px + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888)
    }

    private class BubbleCardView(
        ctx: Context,
        private var pointerEdge: Int,
        private var pointerOffset: Int,
        private val arrowDepth: Int,
        private val cornerRadius: Int
    ) : LinearLayout(ctx) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bubblePath = Path()
        private val bodyRect = RectF()

        init {
            setWillNotDraw(false)
            fillPaint.style = Paint.Style.FILL
            fillPaint.color = 0xf6151924.toInt()
            strokePaint.style = Paint.Style.STROKE
            strokePaint.strokeWidth = max(1.5f, ctx.resources.displayMetrics.density * 1.1f)
            strokePaint.color = 0x4affffff
        }

        fun updatePointer(edge: Int, offset: Int) {
            pointerEdge = edge
            pointerOffset = offset
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            val inset = strokePaint.strokeWidth * 0.5f
            val left = inset + if (pointerEdge == EDGE_LEFT) arrowDepth else 0
            val top = inset + if (pointerEdge == EDGE_TOP) arrowDepth else 0
            val right = w - inset
            val bottom = h - inset - if (pointerEdge == EDGE_BOTTOM) arrowDepth else 0
            val r = min(cornerRadius.toFloat(), min((right - left) * 0.45f, (bottom - top) * 0.45f))
            val halfArrow = arrowDepth * 0.92f

            bubblePath.reset()
            when (pointerEdge) {
                EDGE_TOP -> {
                    val cx = max(left + r + halfArrow, min(right - r - halfArrow, pointerOffset.toFloat()))
                    bubblePath.moveTo(left + r, top)
                    bubblePath.lineTo(cx - halfArrow, top)
                    bubblePath.lineTo(cx, inset)
                    bubblePath.lineTo(cx + halfArrow, top)
                    bubblePath.lineTo(right - r, top)
                    bodyRect.set(right - 2 * r, top, right, top + 2 * r)
                    bubblePath.arcTo(bodyRect, -90f, 90f, false)
                    bubblePath.lineTo(right, bottom - r)
                    bodyRect.set(right - 2 * r, bottom - 2 * r, right, bottom)
                    bubblePath.arcTo(bodyRect, 0f, 90f, false)
                    bubblePath.lineTo(left + r, bottom)
                    bodyRect.set(left, bottom - 2 * r, left + 2 * r, bottom)
                    bubblePath.arcTo(bodyRect, 90f, 90f, false)
                    bubblePath.lineTo(left, top + r)
                    bodyRect.set(left, top, left + 2 * r, top + 2 * r)
                    bubblePath.arcTo(bodyRect, 180f, 90f, false)
                    bubblePath.close()
                }
                EDGE_BOTTOM -> {
                    val cx = max(left + r + halfArrow, min(right - r - halfArrow, pointerOffset.toFloat()))
                    bubblePath.moveTo(left + r, top)
                    bubblePath.lineTo(right - r, top)
                    bodyRect.set(right - 2 * r, top, right, top + 2 * r)
                    bubblePath.arcTo(bodyRect, -90f, 90f, false)
                    bubblePath.lineTo(right, bottom - r)
                    bodyRect.set(right - 2 * r, bottom - 2 * r, right, bottom)
                    bubblePath.arcTo(bodyRect, 0f, 90f, false)
                    bubblePath.lineTo(cx + halfArrow, bottom)
                    bubblePath.lineTo(cx, h - inset)
                    bubblePath.lineTo(cx - halfArrow, bottom)
                    bubblePath.lineTo(left + r, bottom)
                    bodyRect.set(left, bottom - 2 * r, left + 2 * r, bottom)
                    bubblePath.arcTo(bodyRect, 90f, 90f, false)
                    bubblePath.lineTo(left, top + r)
                    bodyRect.set(left, top, left + 2 * r, top + 2 * r)
                    bubblePath.arcTo(bodyRect, 180f, 90f, false)
                    bubblePath.close()
                }
                else -> {
                    val cy = max(top + r + halfArrow, min(bottom - r - halfArrow, pointerOffset.toFloat()))
                    bubblePath.moveTo(left + r, top)
                    bubblePath.lineTo(right - r, top)
                    bodyRect.set(right - 2 * r, top, right, top + 2 * r)
                    bubblePath.arcTo(bodyRect, -90f, 90f, false)
                    bubblePath.lineTo(right, bottom - r)
                    bodyRect.set(right - 2 * r, bottom - 2 * r, right, bottom)
                    bubblePath.arcTo(bodyRect, 0f, 90f, false)
                    bubblePath.lineTo(left + r, bottom)
                    bodyRect.set(left, bottom - 2 * r, left + 2 * r, bottom)
                    bubblePath.arcTo(bodyRect, 90f, 90f, false)
                    bubblePath.lineTo(left, cy + halfArrow)
                    bubblePath.lineTo(inset, cy)
                    bubblePath.lineTo(left, cy - halfArrow)
                    bubblePath.lineTo(left, top + r)
                    bodyRect.set(left, top, left + 2 * r, top + 2 * r)
                    bubblePath.arcTo(bodyRect, 180f, 90f, false)
                    bubblePath.close()
                }
            }
            canvas.drawPath(bubblePath, fillPaint)
            canvas.drawPath(bubblePath, strokePaint)
            super.onDraw(canvas)
        }
    }

    private fun qrText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
