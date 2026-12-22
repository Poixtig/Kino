// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.poixtig.kino.media.KinoPlaybackStageTracker
import java.util.Locale

/**
 * Error panel classification/focus routing and loading-pill layout/status helpers
 * extracted from [PlayerChrome].
 */
internal object KinoPlayerChromeErrorAndLoadingHelper {

    @JvmStatic
    fun syncErrorPanel(chrome: PlayerChrome) {
        val errorCard = chrome.errorCard ?: return
        val a = chrome.a
        val showError = chrome.terminalError && !a.miniMode
        if (!showError) {
            if (errorCard.visibility != View.GONE) {
                errorCard.visibility = View.GONE
            }
            return
        }
        val statusText = chrome.overlayState.statusText
        var detail =
            if (statusText != null && statusText.trim().isNotEmpty()) {
                statusText.trim()
            } else if (a.playStatus != null && a.playStatus!!.text != null) {
                a.playStatus!!.text.toString().trim()
            } else {
                "播放异常，请重试或切换线路"
            }

        val rateLimitedErr =
            KinoPlaybackStageTracker.isRateLimited() ||
                detail.contains("限速") ||
                detail.contains("超时") ||
                detail.contains("SocketTimeout") ||
                detail.contains("timed out") ||
                detail.contains("429") ||
                detail.contains("503")
        val linkExpiredErr =
            !rateLimitedErr &&
                (detail.contains("403") ||
                    detail.contains("401") ||
                    detail.contains("404") ||
                    detail.contains("410") ||
                    detail.contains("Forbidden") ||
                    detail.contains("Not Found") ||
                    detail.contains("失效") ||
                    detail.contains("过期"))
        val networkErr =
            !rateLimitedErr &&
                !linkExpiredErr &&
                (detail.contains("UnknownHost") ||
                    detail.contains("ConnectException") ||
                    detail.contains("ECONNREFUSED") ||
                    detail.contains("无网络") ||
                    detail.contains("无法连接"))
        val codecOrIsoErr =
            !rateLimitedErr &&
                !linkExpiredErr &&
                !networkErr &&
                (detail.contains("未正常出画") ||
                    detail.contains("DECODING") ||
                    detail.contains("FORMAT") ||
                    detail.contains("StuckPlayer") ||
                    detail.contains("ISO") ||
                    detail.contains("不兼容") ||
                    detail.contains("1004"))

        when {
            rateLimitedErr -> {
                chrome.errorTitleView.text = "线路疑似限速或超时"
                if (!detail.contains("限速") && KinoPlaybackStageTracker.isRateLimited()) {
                    detail = "当前网盘线路疑似触发临时限速，按确认即可直接切换其他线路。\n$detail"
                } else if (!detail.contains("建议")) {
                    detail = "当前线路响应较慢或拥堵，建议直接切换其他线路或稍后重试。\n$detail"
                }
            }
            linkExpiredErr -> {
                chrome.errorTitleView.text = "当前线路链接已失效"
                if (!detail.contains("建议")) {
                    detail = "该线路地址已过期或暂不可访问，按确认即可切换其他可用线路。\n$detail"
                }
            }
            networkErr -> {
                chrome.errorTitleView.text = "网络连接异常"
                if (!detail.contains("建议")) {
                    detail = "暂时无法连接片源服务器，请检查电视网络或尝试切换线路。\n$detail"
                }
            }
            detail.contains("未正常出画") -> {
                chrome.errorTitleView.text = "画面未就绪"
                if (!detail.contains("建议")) {
                    detail = "解码器未能输出首帧画面，可按确认切换内核或兼容解码重试。\n$detail"
                }
            }
            codecOrIsoErr -> {
                chrome.errorTitleView.text = "当前内核不兼容该片源"
                if (!detail.contains("建议")) {
                    detail = "该片源编码或封装格式较特殊，按确认切换播放内核通常可解决。\n$detail"
                }
            }
            else -> {
                chrome.errorTitleView.text = "暂时无法播放"
            }
        }
        chrome.errorDetailView.text = detail

        val hasAltLines =
            a.playbackControls != null && a.playbackControls!!.hasAlternativeLines()
        val showLogQr = a.isTvDevice()
        chrome.errorRetryBtn.visibility = View.VISIBLE
        chrome.errorSwitchLineBtn.visibility = if (hasAltLines) View.VISIBLE else View.GONE
        chrome.errorDecoderBtn.visibility = View.VISIBLE
        chrome.errorLogBtn.visibility = if (showLogQr) View.VISIBLE else View.GONE

        val vis = ArrayList<Button>(4)
        vis.add(chrome.errorRetryBtn)
        if (hasAltLines) vis.add(chrome.errorSwitchLineBtn)
        vis.add(chrome.errorDecoderBtn)
        if (showLogQr) vis.add(chrome.errorLogBtn)

        var downTargetId = View.NO_ID
        val lastBtn = a.playbackControls?.lastFocusedModernButton
        if (lastBtn != null && lastBtn.visibility == View.VISIBLE) {
            downTargetId = lastBtn.id
        }
        val count = vis.size
        for (i in 0 until count) {
            val cur = vis[i]
            val prev = vis[(i - 1 + count) % count]
            val next = vis[(i + 1) % count]
            cur.nextFocusLeftId = prev.id
            cur.nextFocusRightId = next.id
            cur.nextFocusUpId = cur.id
            cur.nextFocusDownId = if (downTargetId != View.NO_ID) downTargetId else cur.id
        }
        if (errorCard.visibility != View.VISIBLE) {
            errorCard.visibility = View.VISIBLE
        }
    }

    @JvmStatic
    fun isErrorCardFocused(chrome: PlayerChrome, v: View?): Boolean {
        val errorCard = chrome.errorCard
        if (!chrome.terminalError ||
            errorCard == null ||
            errorCard.visibility != View.VISIBLE ||
            v == null
        ) {
            return false
        }
        return v === chrome.errorRetryBtn ||
            v === chrome.errorSwitchLineBtn ||
            v === chrome.errorDecoderBtn ||
            v === chrome.errorLogBtn
    }

    @JvmStatic
    fun resolveRecommendedErrorButton(chrome: PlayerChrome): Button? {
        val title = chrome.errorTitleView?.text?.toString() ?: ""
        if (title.contains("限速") || title.contains("超时") || title.contains("失效")) {
            val switchBtn = chrome.errorSwitchLineBtn
            if (switchBtn != null && switchBtn.visibility == View.VISIBLE) {
                return switchBtn
            }
        } else if (title.contains("不兼容") || title.contains("未就绪")) {
            val decBtn = chrome.errorDecoderBtn
            if (decBtn != null && decBtn.visibility == View.VISIBLE) {
                return decBtn
            }
        }
        return chrome.errorRetryBtn
    }

    @JvmStatic
    fun focusPrimaryErrorAction(chrome: PlayerChrome) {
        val errorCard = chrome.errorCard ?: return
        val a = chrome.a
        if (!chrome.terminalError || a.miniMode) return
        syncErrorPanel(chrome)
        val primary = resolveRecommendedErrorButton(chrome)
        if (primary != null && primary.visibility == View.VISIBLE) {
            primary.requestFocus()
            primary.post {
                if (chrome.terminalError &&
                    errorCard.visibility == View.VISIBLE &&
                    (a.playbackControls == null || !a.playbackControls!!.dialogOpen) &&
                    !errorCard.hasFocus()
                ) {
                    primary.requestFocus()
                }
            }
        }
    }

    @JvmStatic
    fun syncLoadingPillPlacement(chrome: PlayerChrome, compactCorner: Boolean) {
        val loadingPill = chrome.loadingPill ?: return
        if (chrome.loadingPillCompactCornerMode == compactCorner) return
        chrome.loadingPillCompactCornerMode = compactCorner
        val a = chrome.a
        val rawLp = loadingPill.layoutParams
        val lp =
            if (rawLp is FrameLayout.LayoutParams) {
                rawLp
            } else {
                FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
            }
        if (compactCorner) {
            // Scheme A: Top-right compact optical ring micro-pill, zero dimming
            lp.gravity = Gravity.TOP or Gravity.END
            lp.topMargin = a.dp(22f)
            lp.rightMargin = a.dp(26f)
            loadingPill.orientation = LinearLayout.HORIZONTAL
            loadingPill.gravity = Gravity.CENTER_VERTICAL
            loadingPill.minimumWidth = 0
            loadingPill.setPadding(a.dp(14f), a.dp(9f), a.dp(16f), a.dp(9f))
            loadingPill.background = chrome.chromeSurface(0xd2141418.toInt(), 20f, 0x34ffffff)
            chrome.loadingTitleText.visibility = View.GONE
            val compactSize = a.dp(26f)
            chrome.loadingIndicatorSlot?.let { slot ->
                val slotLp = LinearLayout.LayoutParams(compactSize, compactSize)
                slotLp.topMargin = 0
                slot.layoutParams = slotLp
            }
            chrome.brandLoader?.let { loader ->
                loader.setStyle(BrandLogoLoaderView.Style.OPTICAL_RING)
                loader.layoutParams = FrameLayout.LayoutParams(compactSize, compactSize, Gravity.CENTER)
            }
            chrome.loadingSpeedText?.let { spd ->
                val spdLp = LinearLayout.LayoutParams(-2, -2)
                spdLp.leftMargin = a.dp(9f)
                spdLp.topMargin = 0
                spd.layoutParams = spdLp
            }
        } else {
            // Scheme B: Clean centered liquid frosted obsidian capsule (no English brand wordmark)
            lp.gravity = Gravity.CENTER
            lp.topMargin = 0
            lp.rightMargin = 0
            loadingPill.orientation = LinearLayout.VERTICAL
            loadingPill.gravity = Gravity.CENTER_HORIZONTAL
            loadingPill.minimumWidth = a.dp(if (a.isTvDevice()) 288f else 228f)
            loadingPill.setPadding(a.dp(24f), a.dp(18f), a.dp(24f), a.dp(18f))
            loadingPill.background = chrome.chromeSurface(0xd8141418.toInt(), 18f, 0x2effffff)
            val hasTitle = chrome.loadingTitleText.text?.toString()?.trim()?.isNotEmpty() == true
            chrome.loadingTitleText.visibility = if (hasTitle) View.VISIBLE else View.GONE
            val barW = a.dp(if (a.isTvDevice()) 240f else 184f)
            val barH = a.dp(if (a.isTvDevice()) 26f else 22f)
            chrome.loadingIndicatorSlot?.let { slot ->
                val slotLp = LinearLayout.LayoutParams(barW, barH)
                slotLp.topMargin = if (hasTitle) a.dp(14f) else 0
                slot.layoutParams = slotLp
            }
            chrome.brandLoader?.let { loader ->
                loader.setStyle(BrandLogoLoaderView.Style.WIDESCREEN_FILAMENTS)
                loader.layoutParams = FrameLayout.LayoutParams(barW, barH, Gravity.CENTER)
            }
            chrome.loadingSpeedText?.let { spd ->
                val spdLp = LinearLayout.LayoutParams(-2, -2)
                spdLp.leftMargin = 0
                spdLp.topMargin = a.dp(12f)
                spd.layoutParams = spdLp
            }
        }
        loadingPill.layoutParams = lp
    }

    @JvmStatic
    fun applyLoadingCardBounds(chrome: PlayerChrome, containerWidth: Int) {
        val loadingText = chrome.loadingText ?: return
        val loadingSubText = chrome.loadingSubText ?: return
        val a = chrome.a
        val cardMax =
            KinoPlayerChromeSupport.resolveLoadingCardMaxWidthPx(
                containerWidth,
                a.dp(40f),
                a.dp(180f),
                a.dp(if (a.isTvDevice()) 640f else 320f),
            )
        val textMax = maxOf(a.dp(140f), cardMax - a.dp(32f))
        loadingText.maxWidth = textMax
        loadingSubText.maxWidth = textMax
        chrome.loadingSpeedText?.maxWidth = textMax
    }

    @JvmStatic
    fun resolveInitialLoadingHeadline(episode: Cms.Episode?): String {
        if (episode != null) {
            val media = episode.media
            if (media != null) {
                val qIdx = media.optInt("_qualityIdx", 0)
                val qualities = media.optJSONArray("qualities")
                if (qIdx > 0 && qualities != null && qIdx < qualities.length()) {
                    val q = qualities.optJSONObject(qIdx)
                    val qName = q?.optString("name", "")?.trim() ?: ""
                    if (qName.isNotEmpty()) {
                        return "正在切换至 ${KinoPlayerChromeSupport.clampLoadingText(qName, 14)}…"
                    }
                }
                if (BlurayIsoProxy.isIsoSource(
                        Uri.parse(episode.url ?: ""),
                        episode.name,
                        media.optString("fileName", ""),
                        media.optString("format", ""),
                    )
                ) {
                    return "正在解析蓝光原盘目录…"
                }
            }
            val url = (episode.url ?: "").lowercase(Locale.US)
            if (url.contains("quark") ||
                url.contains("uc.cn") ||
                url.contains("baidu") ||
                url.contains("alipan") ||
                url.contains("115")
            ) {
                return "正在获取网盘直链…"
            }
        }
        return "正在解析播放地址…"
    }

    @JvmStatic
    fun setLoadingStatus(chrome: PlayerChrome, headline: String?, subtitle: String?) {
        val loadingText = chrome.loadingText
        if (loadingText != null && headline != null && headline.trim().isNotEmpty()) {
            val clamped = KinoPlayerChromeSupport.clampLoadingText(headline, 22)
            loadingText.text = clamped
            chrome.loadingPill?.contentDescription = clamped
        }
        val loadingSubText = chrome.loadingSubText
        if (loadingSubText != null && subtitle != null) {
            val sub = KinoPlayerChromeSupport.clampLoadingText(subtitle, 34)
            loadingSubText.text = sub
            loadingSubText.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            if (sub.isNotEmpty()) {
                chrome.loadingTitleText.text = sub
                if (!chrome.loadingPillCompactCornerMode) {
                    chrome.loadingTitleText.visibility = View.VISIBLE
                }
            }
        }
    }

    @JvmStatic
    fun resetLoadingSpeedSession(chrome: PlayerChrome) {
        chrome.loadingSpeedText?.text = NetworkSpeedMonitor.formatSpeedLabel(0L)
        chrome.loadingSpeedMonitor?.resetSession()
    }
}
