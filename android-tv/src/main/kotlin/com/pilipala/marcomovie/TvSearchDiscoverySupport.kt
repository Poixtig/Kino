// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.util.Locale
import kotlin.math.max

/**
 * QR LAN search input dialog/server helpers and TV recent search history + hot recommendations
 * discovery panel, extracted from [GlobalSearchScreen].
 */
internal object TvSearchDiscoverySupport {
    private var cachedQrKey: String = ""
    private var cachedQrBitmap: Bitmap? = null
    private var activeCompanionSearchToken: String = ""

    @JvmStatic
    @Throws(Exception::class)
    fun ensureQrServer(host: GlobalSearchScreen, forceRefresh: Boolean): String {
        val a = host.a
        synchronized(host.qrLock) {
            val existing = host.qrServer
            if (!forceRefresh &&
                existing != null &&
                !existing.expired() &&
                !host.qrAddress.isNullOrEmpty()
            ) {
                return host.qrAddress
            }
            closeQrServer(host)
            val generation = host.qrGeneration
            val companionUrl =
                if (KinoCompanionServer.isRunning()) KinoCompanionServer.currentUrl() else ""
            if (companionUrl.isNotEmpty()) {
                val curKw = host.keyboard?.query()?.trim() ?: ""
                activeCompanionSearchToken = KinoCompanionServer.registerActivePrompt(
                    "全局搜索",
                    "输入片名、演员或拼音首字母",
                    curKw,
                ) { text, clear ->
                    a.ui.post {
                        val keyboard = host.keyboard
                        if (!host.current() || keyboard == null || generation != host.qrGeneration) {
                            return@post
                        }
                        val kw = if (clear || text == null) "" else text.trim()
                        if (!clear && kw.isNotEmpty()) {
                            val dlg = host.qrDialog
                            if (dlg != null && dlg.isShowing) dlg.dismiss()
                            TvQrInputHelper.dismissActive()
                        }
                        host.imeDraft.clear()
                        keyboard.set(kw)
                        host.changed()
                        if (!clear && kw.isNotEmpty()) {
                            host.submit(true)
                            a.toast("已接收手机同步搜索：$kw")
                        } else {
                            a.toast("已清空电视搜索框")
                        }
                    }
                }
                host.qrAddress = companionUrl
                return companionUrl
            }
            val ip = PhoneConfigDialog.lanAddress()
            val server = SearchInputServer(
                object : SearchInputServer.Listener {
                    override fun onKeyword(keyword: String?, submitNow: Boolean) {
                        a.ui.post {
                            val keyboard = host.keyboard
                            val curServer = host.qrServer
                            if (!host.current() ||
                                keyboard == null ||
                                generation != host.qrGeneration ||
                                curServer == null ||
                                curServer.expired()
                            ) {
                                return@post
                            }
                            if (submitNow) {
                                val dlg = host.qrDialog
                                if (dlg != null && dlg.isShowing) dlg.dismiss()
                                TvQrInputHelper.dismissActive()
                            }
                            host.imeDraft.clear()
                            keyboard.set(keyword ?: "")
                            host.changed()
                            when {
                                submitNow && !keyword.isNullOrEmpty() -> {
                                    host.submit(true)
                                    a.toast("已接收手机输入：$keyword")
                                }
                                keyword.isNullOrEmpty() -> a.toast("已清空电视搜索框")
                                else -> a.toast("已同步文字：$keyword")
                            }
                        }
                    }

                    override fun recentKeywords(): List<String> =
                        if (!host.current() || generation != host.qrGeneration || a.privateMode) {
                            emptyList()
                        } else {
                            host.history()
                        }

                    override fun currentKeyword(): String {
                        val keyboard = host.keyboard
                        return if (!host.current() ||
                            generation != host.qrGeneration ||
                            keyboard == null
                        ) {
                            ""
                        } else {
                            keyboard.query().trim()
                        }
                    }
                },
            )
            host.qrServer = server
            host.qrAddress = server.address(ip)
            return host.qrAddress
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun createQrBitmap(host: GlobalSearchScreen, content: String, sizePx: Int): Bitmap {
        val px = max(96, sizePx)
        val key = "$content|$px"
        synchronized(host.qrLock) {
            val cached = cachedQrBitmap
            if (key == cachedQrKey && cached != null && !cached.isRecycled) {
                return cached
            }
        }
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, px, px)
        val pixels = IntArray(px * px)
        for (y in 0 until px) {
            val rowOffset = y * px
            for (x in 0 until px) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val bmp = Bitmap.createBitmap(pixels, px, px, Bitmap.Config.ARGB_8888)
        synchronized(host.qrLock) {
            cachedQrKey = key
            cachedQrBitmap = bmp
        }
        return bmp
    }

    @JvmStatic
    fun showQrDialog(host: GlobalSearchScreen, forceRefresh: Boolean) {
        val a = host.a
        if (!host.current()) return
        host.qrDialog?.let { dlg ->
            if (dlg.isShowing) dlg.dismiss()
            host.qrDialog = null
        }
        try {
            val address = ensureQrServer(host, forceRefresh)
            val panel = a.vertical()
            panel.gravity = Gravity.CENTER_HORIZONTAL
            val note = a.text(
                "手机与电视连接同一局域网，用手机相机或浏览器扫码即可直接输入中文、英文或拼音并推送到电视全站搜索。",
                14f,
                MainActivity.MUTED,
            )
            note.setLineSpacing(a.dp(4f).toFloat(), 1f)
            panel.addView(note)
            a.gap(panel, 12)
            val qrSize = a.dp(186f)
            val qr = ImageView(a)
            qr.tag = "search-qr-dialog-image"
            qr.contentDescription = "手机扫码输入搜索词二维码"
            qr.setImageBitmap(createQrBitmap(host, address, qrSize))
            qr.setPadding(a.dp(8f), a.dp(8f), a.dp(8f), a.dp(8f))
            qr.background = a.bg(Color.WHITE, 12f)
            panel.addView(
                qr,
                LinearLayout.LayoutParams(qrSize + a.dp(16f), qrSize + a.dp(16f)),
            )
            val url = a.text(address, 12f, 0xff7cb8ff.toInt())
            url.tag = "search-qr-dialog-address"
            url.gravity = Gravity.CENTER
            url.setPadding(0, a.dp(10f), 0, a.dp(4f))
            panel.addView(url)
            panel.addView(a.text("二维码 10 分钟内有效 · 退出搜索页后自动停止监听", 12f, MainActivity.MUTED))
            val dlg = AppDialog.Builder(a)
                .setTitle("手机扫码输入搜索词")
                .setView(panel)
                .setPositiveButton("刷新二维码") { _, _ -> showQrDialog(host, true) }
                .setNegativeButton("关闭", null)
                .create()
            host.qrDialog = dlg
            dlg.show()
            dlg.getButton(-2)?.requestFocus()
        } catch (_: Exception) {
            a.toast("未检测到局域网连接，请确认电视已连接 Wi-Fi 或有线网络")
        }
    }

    @JvmStatic
    fun closeQrServer(host: GlobalSearchScreen) {
        synchronized(host.qrLock) {
            host.qrGeneration++
            if (activeCompanionSearchToken.isNotEmpty()) {
                KinoCompanionServer.clearActivePrompt(activeCompanionSearchToken)
                activeCompanionSearchToken = ""
            }
            host.qrServer?.let {
                it.close()
                host.qrServer = null
            }
            host.qrAddress = ""
        }
    }

    @JvmStatic
    fun collectTvHotRecommendations(host: GlobalSearchScreen): List<Cms.Video> {
        val a = host.a
        val catalog = TvCuratedHome.peekOrSeed(if (a.privateMode) null else a)
        val merged = ArrayList<Cms.Video>()
        val seen = LinkedHashSet<String>()
        if (catalog != null) {
            val pools = arrayOf(
                catalog.hotDramas,
                catalog.hotMovies,
                catalog.hotAnime,
                catalog.hotVariety,
            )
            for (round in 0 until 3) {
                if (merged.size >= 8) break
                for (pool in pools) {
                    if (merged.size >= 8) break
                    if (pool == null || round >= pool.size) continue
                    val v = pool[round]
                    if (v != null && v.title != null && v.title.trim().isNotEmpty()) {
                        val key = TvSearchMatcher.normalizeStrict(v.title)
                        if (key.isNotEmpty() && seen.add(key)) merged.add(v)
                    }
                }
            }
            for (pool in pools) {
                if (pool == null) continue
                for (v in pool) {
                    if (merged.size >= 8) break
                    if (v != null && v.title != null && v.title.trim().isNotEmpty()) {
                        val key = TvSearchMatcher.normalizeStrict(v.title)
                        if (key.isNotEmpty() && seen.add(key)) merged.add(v)
                    }
                }
            }
        }
        return merged
    }

    @JvmStatic
    fun showTvHistory(host: GlobalSearchScreen) {
        val a = host.a
        val recentContainer = host.tvRecentContainer ?: return
        host.tvResultRecycler?.visibility = View.GONE
        host.tvStateContainer?.visibility = View.GONE
        host.tvFooterRow?.visibility = View.GONE
        host.filterScrollView?.visibility = View.GONE
        host.tvRecentScroll?.let { sc ->
            sc.visibility = View.VISIBLE
            sc.scrollTo(0, 0)
        }
        recentContainer.removeAllViews()
        recentContainer.visibility = View.VISIBLE
        host.updateResultHeader()

        if (a.privateMode) {
            val priv = a.text(
                "隐私模式已开启 · 不记录也不展示历史搜索词，仍可从下方热门推荐快速查找。",
                13f,
                GlobalSearchScreen.TEXT_SECONDARY,
            )
            priv.setLineSpacing(a.dp(4f).toFloat(), 1f)
            val privLp = LinearLayout.LayoutParams(-1, -2)
            privLp.bottomMargin = a.dp(12f)
            recentContainer.addView(priv, privLp)
        } else {
            val history = host.history()
            if (history.isNotEmpty()) {
                val recentHead = a.row()
                recentHead.gravity = Gravity.CENTER_VERTICAL
                recentHead.clipChildren = false
                recentHead.clipToPadding = false
                val recTitle = a.text("最近搜索", 14.5f, GlobalSearchScreen.TEXT_PRIMARY)
                recTitle.setTypeface(null, Typeface.BOLD)
                recTitle.includeFontPadding = false
                recentHead.addView(recTitle, LinearLayout.LayoutParams(0, -2, 1f))

                val clearBtn = host.makeTvActionPill("清除记录", "search-clear-history", false) {
                    if (!host.current()) return@makeTvActionPill
                    a.prefs?.edit()?.remove(Prefs.GLOBAL_SEARCH_HISTORY)?.apply()
                    host.showHistory()
                    val keyboard = host.keyboard
                    if (keyboard != null && TvSearchMatcher.isBlankQuery(keyboard.query())) {
                        host.populateTvDefaultLeftSuggestions()
                    }
                }
                clearBtn.textSize = 11.5f
                clearBtn.setPadding(a.dp(12f), 0, a.dp(12f), 0)
                recentHead.addView(clearBtn, LinearLayout.LayoutParams(-2, a.dp(30f)))
                val rhLp = LinearLayout.LayoutParams(-1, -2)
                rhLp.bottomMargin = a.dp(8f)
                recentContainer.addView(recentHead, rhLp)

                val perRow = if (host.columns >= 4) 4 else 3
                var chipRow: LinearLayout? = null
                for (i in history.indices) {
                    val value = history[i]
                    val isRowStart = i % perRow == 0
                    if (isRowStart) {
                        val row = a.row()
                        row.clipChildren = false
                        row.clipToPadding = false
                        val rLp = LinearLayout.LayoutParams(-1, -2)
                        rLp.bottomMargin = a.dp(8f)
                        recentContainer.addView(row, rLp)
                        chipRow = row
                    }
                    val chip = Button(a)
                    chip.text = value
                    chip.tag = "search-history:$value"
                    chip.isAllCaps = false
                    chip.includeFontPadding = false
                    chip.stateListAnimator = null
                    chip.outlineProvider = null
                    chip.setSingleLine(true)
                    chip.ellipsize = TextUtils.TruncateAt.END
                    chip.maxWidth = a.dp(180f)
                    chip.minWidth = a.dp(66f)
                    chip.minimumWidth = a.dp(66f)
                    chip.minHeight = 0
                    chip.minimumHeight = 0
                    chip.textSize = 13f
                    chip.setPadding(a.dp(15f), 0, a.dp(15f), 0)
                    val bg = GradientDrawable()
                    bg.setColor(GlobalSearchScreen.BG_FILTER)
                    bg.cornerRadius = a.dp(17f).toFloat()
                    chip.background = bg
                    chip.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
                    UiCompat.setDefaultFocusHighlightEnabled(chip, false)
                    chip.isFocusable = true
                    chip.isFocusableInTouchMode = true
                    chip.setOnClickListener {
                        if (!host.current()) return@setOnClickListener
                        host.imeDraft.clear()
                        host.keyboard?.set(value)
                        host.changed()
                        host.submit()
                    }
                    val chipSpring = FocusMotion.bindCustomSpring(a, chip, 1.04f) { p ->
                        bg.setColor(
                            FocusMotion.lerpColor(
                                GlobalSearchScreen.BG_FILTER,
                                TvV17Theme.FOCUS,
                                p,
                            ),
                        )
                        chip.setTextColor(
                            FocusMotion.lerpColor(
                                GlobalSearchScreen.TEXT_PRIMARY,
                                GlobalSearchScreen.TEXT_ON_LIGHT,
                                p,
                            ),
                        )
                    }
                    chip.setOnFocusChangeListener { _, focused -> chipSpring.setFocused(focused) }
                    if (isRowStart) {
                        chip.setOnKeyListener { _, keyCode, event ->
                            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                                event.action == KeyEvent.ACTION_DOWN
                            ) {
                                host.restoreLeftFocus()
                            } else {
                                false
                            }
                        }
                    }
                    val cLp = LinearLayout.LayoutParams(-2, a.dp(34f))
                    cLp.rightMargin = a.dp(9f)
                    chipRow?.addView(chip, cLp)
                }
            }
        }

        // Apple TV Trending / Hot Shows Discovery Grid (zero CMS source calls on blank search!)
        val hotList = collectTvHotRecommendations(host)
        if (hotList.isNotEmpty()) {
            val hotHead = a.row()
            hotHead.gravity = Gravity.CENTER_VERTICAL
            val hotTitle = a.text("热门推荐", 15f, GlobalSearchScreen.TEXT_PRIMARY)
            hotTitle.setTypeface(null, Typeface.BOLD)
            hotTitle.includeFontPadding = false
            hotHead.addView(hotTitle, LinearLayout.LayoutParams(-2, -2))
            val hotSub = a.text("  ·  热门剧集与电影，确认即搜", 11.5f, GlobalSearchScreen.TEXT_MUTED)
            hotSub.setSingleLine(true)
            hotSub.ellipsize = TextUtils.TruncateAt.END
            hotSub.includeFontPadding = false
            hotHead.addView(hotSub, LinearLayout.LayoutParams(0, -2, 1f))
            val hhLp = LinearLayout.LayoutParams(-1, -2)
            hhLp.topMargin = a.dp(8f)
            hhLp.bottomMargin = a.dp(10f)
            recentContainer.addView(hotHead, hhLp)

            val hotCols = 2
            var row: LinearLayout? = null
            for (i in hotList.indices) {
                val item = hotList[i]
                val hotQuery = item.title.trim()
                val rowStart = i % hotCols == 0
                if (rowStart) {
                    val r = a.row()
                    r.clipChildren = false
                    r.clipToPadding = false
                    val rl = LinearLayout.LayoutParams(-1, -2)
                    rl.bottomMargin = a.dp(9f)
                    recentContainer.addView(r, rl)
                    row = r
                }
                val tile = a.row()
                tile.tag = "search-hot:$hotQuery"
                tile.gravity = Gravity.CENTER_VERTICAL
                tile.setPadding(a.dp(13f), a.dp(10f), a.dp(13f), a.dp(10f))
                tile.isFocusable = true
                tile.isFocusableInTouchMode = true
                tile.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(tile, false)
                val tileBg = GradientDrawable()
                tileBg.setColor(GlobalSearchScreen.BG_HOT_CARD)
                tileBg.cornerRadius = a.dp(13f).toFloat()
                tile.background = tileBg

                val rankNum = i + 1
                val rankIdleColor =
                    if (rankNum <= 3) 0xfff5c16c.toInt() else GlobalSearchScreen.TEXT_MUTED
                val rankView =
                    a.text(String.format(Locale.ROOT, "%02d", rankNum), 14f, rankIdleColor)
                rankView.setTypeface(null, Typeface.BOLD)
                rankView.includeFontPadding = false
                val rkLp = LinearLayout.LayoutParams(a.dp(28f), -2)
                rkLp.rightMargin = a.dp(8f)
                tile.addView(rankView, rkLp)

                val textCol = a.vertical()
                val nameView = a.text(hotQuery, 13.5f, GlobalSearchScreen.TEXT_PRIMARY)
                nameView.setTypeface(null, Typeface.BOLD)
                nameView.setSingleLine(true)
                nameView.ellipsize = TextUtils.TruncateAt.END
                nameView.includeFontPadding = false
                textCol.addView(nameView, LinearLayout.LayoutParams(-1, -2))

                val metaSb = StringBuilder()
                if (item.year != null && item.year.trim().isNotEmpty()) {
                    metaSb.append(item.year.trim())
                }
                if (item.genre != null && item.genre.trim().isNotEmpty()) {
                    if (metaSb.isNotEmpty()) metaSb.append(" · ")
                    metaSb.append(item.genre.trim())
                }
                if (item.doubanScore != null && item.doubanScore.trim().isNotEmpty()) {
                    if (metaSb.isNotEmpty()) metaSb.append(" · ")
                    metaSb.append("豆 ").append(item.doubanScore.trim())
                }
                val subView = a.text(
                    if (metaSb.isNotEmpty()) metaSb.toString() else "热门推荐",
                    11f,
                    GlobalSearchScreen.TEXT_MUTED,
                )
                subView.setSingleLine(true)
                subView.ellipsize = TextUtils.TruncateAt.END
                subView.includeFontPadding = false
                val subLp = LinearLayout.LayoutParams(-1, -2)
                subLp.topMargin = a.dp(3f)
                textCol.addView(subView, subLp)
                tile.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))

                val chevron = a.text("›", 16f, GlobalSearchScreen.TEXT_MUTED)
                chevron.includeFontPadding = false
                val chevLp = LinearLayout.LayoutParams(-2, -2)
                chevLp.leftMargin = a.dp(8f)
                tile.addView(chevron, chevLp)

                tile.contentDescription = "$hotQuery ${subView.text}"
                tile.setOnClickListener {
                    if (!host.current()) return@setOnClickListener
                    host.imeDraft.clear()
                    host.keyboard?.set(hotQuery)
                    host.changed()
                    host.submit()
                }
                val tileSpring = FocusMotion.bindCustomSpring(a, tile, 1.026f) { p ->
                    tileBg.setColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.BG_HOT_CARD,
                            TvV17Theme.FOCUS,
                            p,
                        ),
                    )
                    rankView.setTextColor(
                        FocusMotion.lerpColor(rankIdleColor, 0xffb4690e.toInt(), p),
                    )
                    nameView.setTextColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.TEXT_PRIMARY,
                            GlobalSearchScreen.TEXT_ON_LIGHT,
                            p,
                        ),
                    )
                    subView.setTextColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.TEXT_MUTED,
                            0xff465568.toInt(),
                            p,
                        ),
                    )
                    chevron.setTextColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.TEXT_MUTED,
                            GlobalSearchScreen.TEXT_ON_LIGHT,
                            p,
                        ),
                    )
                }
                tile.setOnFocusChangeListener { _, focused -> tileSpring.setFocused(focused) }
                if (rowStart) {
                    tile.setOnKeyListener { _, keyCode, event ->
                        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                            event.action == KeyEvent.ACTION_DOWN
                        ) {
                            host.restoreLeftFocus()
                        } else {
                            false
                        }
                    }
                }
                val tLp = LinearLayout.LayoutParams(0, -2, 1f)
                if (rowStart) tLp.rightMargin = a.dp(10f)
                row?.addView(tile, tLp)
            }
            if (hotList.size % hotCols != 0 && row != null) {
                row.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
            }
        }
    }
}
