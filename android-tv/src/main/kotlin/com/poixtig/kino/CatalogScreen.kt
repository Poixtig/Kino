// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Category listing, paginated video grid browsing, and watch history management extracted from
 * [MainActivity].
 */
internal object CatalogScreen {
    private const val LISTING_CACHE_TTL_MS: Long = 5L * 60L * 1000L
    private const val LISTING_CACHE_MAX: Int = 24

    private fun interface ListingPairRenderer {
        fun render(pair: Array<Any?>)
    }

    private class CachedListing(
        val listing: Cms.Listing,
        val savedAtMs: Long,
    )

    private val LISTING_CACHE: MutableMap<String, CachedListing> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, CachedListing>(LISTING_CACHE_MAX + 1, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CachedListing>?,
                ): Boolean {
                    return size > LISTING_CACHE_MAX
                }
            },
        )

    private fun listingCacheKey(
        a: MainActivity,
        s: Cms.Site,
        cat: String?,
        page: Int,
        search: String?,
    ): String {
        return KinoCatalogScreenPolicySupport.listingCacheKey(
            a.engineEpoch.toLong(),
            s,
            cat,
            page,
            search,
        )
    }

    /** Modern 10-foot Chinese page header replacing legacy ASCII eyebrows and 82x32dp back buttons. */
    @JvmStatic
    fun addModernHeader(
        a: MainActivity,
        titleText: String?,
        metaText: String?,
        vararg actions: View?,
    ) {
        val header = a.row()
        header.tag = "catalog-modern-header"
        header.gravity = Gravity.CENTER_VERTICAL
        header.clipChildren = false
        header.clipToPadding = false

        val heading = a.text(titleText ?: "", 28f, TvTheme.TEXT)
        heading.setTypeface(null, Typeface.BOLD)
        heading.isSingleLine = true
        heading.ellipsize = TextUtils.TruncateAt.END
        header.addView(heading, LinearLayout.LayoutParams(-2, -2))

        if (!metaText.isNullOrBlank()) {
            val pill = a.text(metaText.trim(), TvDesignTokens.CAPTION_META_SP, TvDesignTokens.TEXT_SECONDARY)
            pill.setTypeface(null, Typeface.BOLD)
            pill.isSingleLine = true
            pill.ellipsize = TextUtils.TruncateAt.END
            pill.setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
            pill.background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_LOW,
                a.dp(999f).toFloat(),
                TvDesignTokens.STROKE_HAIRLINE,
                maxOf(1, a.dp(0.8f)),
            )
            TvDesignTokens.applyTabularNums(pill)
            val pillLp = LinearLayout.LayoutParams(-2, -2)
            pillLp.leftMargin = a.dp(14f)
            header.addView(pill, pillLp)
        }

        header.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))

        for (act in actions) {
            if (act == null) continue
            val alp = LinearLayout.LayoutParams(-2, a.dp(38f))
            alp.leftMargin = a.dp(10f)
            header.addView(act, alp)
        }
        a.body!!.addView(header, LinearLayout.LayoutParams(-1, -2))
        a.gap(a.body!!, 18)
    }

    @JvmStatic
    fun buildHeaderPill(
        a: MainActivity,
        label: String,
        tag: String,
        onClick: Runnable,
    ): Button {
        val b = a.navButton(label, tag, onClick)
        b.minimumHeight = a.dp(38f)
        b.minHeight = a.dp(38f)
        b.setPadding(a.dp(16f), 0, a.dp(16f), 0)
        return b
    }

    @JvmStatic
    fun categories(a: MainActivity, s: Cms.Site) {
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed()
        }
        a.prefs.edit().putString(Prefs.SELECTED_SITE, s.key).apply()
        a.renderPage("", "")
        a.body!!.setPadding(a.dp(48f), a.dp(24f), a.dp(48f), a.dp(36f))
        a.body!!.clipChildren = false
        a.body!!.clipToPadding = false

        val searchBtn = buildHeaderPill(a, "全局搜索", "search") { a.globalSearchDialog() }
        val latestBtn =
            buildHeaderPill(a, "最新内容", "latest") {
                a.open(MainActivity.Screen { videos(a, s, "", "最新内容", 1, null) }, true)
            }
        val backBtn = buildHeaderPill(a, "‹ 返回", "catalog-back") { a.onBackPressed() }
        addModernHeader(a, s.name, "选择分类", searchBtn, latestBtn, backBtn)

        a.load(
            "正在读取分类…",
            { Cms.categories(a.engine(s).home()) },
        ) { cats ->
            if (cats.isEmpty()) {
                a.paragraph("来源没有返回分类，可尝试“最新内容”或搜索。")
                return@load
            }
            if (a.isTvDevice() && com.poixtig.kino.compose.KinoComposeCatalogScreen.mountCategories(
                    a,
                    s,
                    cats,
                ) { c ->
                    a.open(MainActivity.Screen { videos(a, s, c.id, c.name, 1, null) }, true)
                }
            ) {
                return@load
            }
            val cols = if (a.isTvDevice()) 4 else 2
            val pills = ArrayList<View>(cats.size)
            var row: LinearLayout? = null
            for (i in cats.indices) {
                val c = cats[i]
                if (i % cols == 0) {
                    row = a.row()
                    row.clipChildren = false
                    row.clipToPadding = false
                    val rlp = LinearLayout.LayoutParams(-1, -2)
                    rlp.bottomMargin = a.dp(12f)
                    a.body!!.addView(row, rlp)
                }
                val pill = Button(a)
                pill.id = View.generateViewId()
                pill.tag = "category:${c.id}"
                pill.text = c.name
                pill.isAllCaps = false
                pill.textSize = 15f
                pill.setTypeface(null, Typeface.BOLD)
                pill.isSingleLine = true
                pill.ellipsize = TextUtils.TruncateAt.END
                pill.gravity = Gravity.CENTER
                pill.setPadding(a.dp(16f), a.dp(14f), a.dp(16f), a.dp(14f))
                pill.minHeight = a.dp(52f)
                pill.minimumHeight = a.dp(52f)
                pill.isFocusable = true
                pill.isFocusableInTouchMode = true
                pill.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(pill, false)
                val bg = TvSurface.rounded(TvTheme.SURFACE_CARD, a.dp(14f).toFloat(), 0, 0)
                pill.background = bg
                pill.setTextColor(TvTheme.TEXT)
                a.pressFeedback(pill)
                pill.setOnClickListener {
                    a.open(MainActivity.Screen { videos(a, s, c.id, c.name, 1, null) }, true)
                }
                val spring =
                    FocusMotion.bindCustomSpring(a, pill, 1.045f) { p ->
                        FocusMotion.unclipAncestors(pill)
                        bg.setColor(FocusMotion.lerpColor(TvTheme.SURFACE_CARD, TvTheme.FOCUS, p))
                        pill.setTextColor(FocusMotion.lerpColor(TvTheme.TEXT, TvTheme.FOCUS_TEXT, p))
                    }
                pill.setOnFocusChangeListener { _, f -> spring.setFocused(f) }
                val lp = LinearLayout.LayoutParams(0, a.dp(56f), 1f)
                if (i % cols < cols - 1) lp.rightMargin = a.dp(12f)
                row!!.addView(pill, lp)
                pills.add(pill)
                if (i == 0 && a.isTvDevice()) a.tvInitialFocus = pill
            }
            val rem = cats.size % cols
            if (rem > 0 && row != null) {
                for (k in rem until cols) {
                    val blank = LinearLayout.LayoutParams(0, 1, 1f)
                    if (k < cols - 1) blank.rightMargin = a.dp(12f)
                    row.addView(View(a), blank)
                }
            }
            for (i in pills.indices) {
                val cur = pills[i]
                val r = i / cols
                val col = i % cols
                if (col > 0) cur.nextFocusLeftId = pills[i - 1].id
                if (col + 1 < cols && i + 1 < pills.size) cur.nextFocusRightId = pills[i + 1].id
                if (r > 0) cur.nextFocusUpId = pills[(r - 1) * cols + col].id
                val downIdx = (r + 1) * cols + col
                if (downIdx < pills.size) cur.nextFocusDownId = pills[downIdx].id
            }
            val focusTarget = a.tvInitialFocus
            if (focusTarget != null) {
                a.ui.post { focusTarget.requestFocus() }
            }
        }
    }

    @JvmStatic
    fun probeEmptyFolderDetail(
        selected: SourceEngine?,
        folderId: String?,
        fallbackTitle: String?,
    ): Cms.Video? {
        if (selected == null || folderId.isNullOrBlank()) return null
        return try {
            val raw = selected.detail(folderId.trim())
            if (raw.isNullOrBlank()) return null
            val det = Cms.listing(raw)
            if (det == null || det.videos.isEmpty()) return null
            val v = det.videos[0]
            if (v == null || v.lines == null || v.lines.isEmpty()) return null
            if (v.id.isNullOrBlank()) v.id = folderId.trim()
            if (v.title.isNullOrBlank() && !fallbackTitle.isNullOrBlank()) {
                v.title = fallbackTitle.trim()
            }
            v.tag = ""
            v
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun videos(
        a: MainActivity,
        s: Cms.Site,
        cat: String?,
        title: String?,
        page: Int,
        search: String?,
    ) {
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed()
        }
        a.renderPage("", "")
        a.body!!.setPadding(a.dp(48f), a.dp(24f), a.dp(48f), a.dp(36f))
        a.body!!.clipChildren = false
        a.body!!.clipToPadding = false

        val backBtn = buildHeaderPill(a, "‹ 返回", "catalog-back") { a.onBackPressed() }
        addModernHeader(a, title, "${s.name} · 第 $page 页", backBtn)

        val cacheKey = listingCacheKey(a, s, cat, page, search)
        val updateComposeVideos = if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeCatalogScreen.mountVideosHost(
                a = a,
                initialState = com.poixtig.kino.compose.ComposeCatalogVideosState(
                    title = title ?: "",
                    subtitle = "${s.name} · 第 $page 页",
                    page = page,
                    pageCount = 0,
                    loading = true,
                ),
                onOpenVideo = { v ->
                    if ("folder" == v.tag) {
                        a.open(MainActivity.Screen { videos(a, s, v.id, v.title, 1, null) }, true)
                    } else {
                        a.detail(s, v)
                    }
                },
                onPrevPage = {
                    if (page > 1) {
                        a.open(MainActivity.Screen { videos(a, s, cat, title, page - 1, search) }, false)
                    }
                },
                onNextPage = {
                    a.open(MainActivity.Screen { videos(a, s, cat, title, page + 1, search) }, false)
                },
            )
        } else {
            null
        }
        val renderListingPair = ListingPairRenderer { pair ->
            val fallbackVideo = pair[1] as Cms.Video?
            if (fallbackVideo != null) {
                a.detail(s, fallbackVideo)
                return@ListingPairRenderer
            }
            val list = pair[0] as Cms.Listing?
            if (updateComposeVideos != null) {
                updateComposeVideos(
                    com.poixtig.kino.compose.ComposeCatalogVideosState(
                        title = title ?: "",
                        subtitle = "${s.name} · 第 $page 页",
                        page = page,
                        pageCount = list?.pageCount ?: 0,
                        loading = false,
                        videos = list?.videos ?: emptyList(),
                    ),
                )
                return@ListingPairRenderer
            }
            if (list == null || list.videos.isEmpty()) a.paragraph("这一页没有影片。")
            val cols =
                TvLayoutPolicy.catalogColumns(
                    a.windowWidth() / a.resources.displayMetrics.density,
                    a.formFactor,
                    a.isPortrait(),
                )
            val availPx = Math.max(a.dp(480f), a.windowWidth() - a.dp(48f) * 2)
            val cellMarginH = a.dp(6f)
            val cardPadH = a.dp(5f)
            val posterWPx =
                Math.max(
                    a.dp(88f),
                    (availPx / Math.max(1, cols)) - cellMarginH * 2 - cardPadH * 2,
                )
            val posterHPx = Math.round(posterWPx * 1.5f)
            val rowPosterViews = ArrayList<MutableList<ImageView>>()
            val rowCards = ArrayList<MutableList<View>>()
            val lastLoadedCenterRow = intArrayOf(-1)
            var cards: LinearLayout? = null
            val videosList = list?.videos ?: emptyList()
            for (i in videosList.indices) {
                val rowIdx = i / Math.max(1, cols)
                if (i % cols == 0) {
                    cards = a.row()
                    cards.gravity = Gravity.TOP
                    cards.clipChildren = false
                    cards.clipToPadding = false
                    a.body!!.addView(cards)
                    rowPosterViews.add(ArrayList())
                    rowCards.add(ArrayList())
                }
                val v = videosList[i]
                val alistFolder =
                    s.api != null &&
                        s.api.startsWith(AlistEngine.PREFIX) &&
                        "folder".equals(v.tag, ignoreCase = true)
                val card = a.vertical()
                card.id = View.generateViewId()
                card.setPadding(cardPadH, a.dp(5f), cardPadH, a.dp(10f))
                card.gravity = Gravity.CENTER_HORIZONTAL
                card.clipChildren = false
                card.clipToPadding = false
                val lp = LinearLayout.LayoutParams(0, -2, 1f)
                lp.setMargins(cellMarginH, a.dp(5f), cellMarginH, a.dp(18f))
                cards!!.addView(card, lp)
                rowCards[rowIdx].add(card)

                val img = ImageView(a)
                TvPosterCard.artwork(a, img)
                val art = TvPosterCard.wrapArtworkWithDoubanBadge(a, img, v, false)
                if (!alistFolder && !SourceController.isConfigOrNetdiskActionCard(s, v)) {
                    TvPosterCard.attachDoubanBadge(a, art, v)
                }
                card.addView(
                    art,
                    LinearLayout.LayoutParams(
                        posterWPx,
                        if (alistFolder) Math.max(a.dp(80f), posterWPx / 2) else posterHPx,
                    ),
                )
                if (!alistFolder || !TextUtils.isEmpty(v.poster)) {
                    img.tag = v.poster
                    rowPosterViews[rowIdx].add(img)
                    if (rowIdx < 3) {
                        a.poster(v.poster, img)
                    }
                }

                val label = a.text(v.title, 15f, TvTheme.TEXT)
                label.setTypeface(null, Typeface.BOLD)
                label.setPadding(a.dp(3f), a.dp(9f), a.dp(3f), 0)
                label.maxLines = 2
                label.ellipsize = TextUtils.TruncateAt.END
                if (alistFolder) {
                    label.gravity = Gravity.CENTER_VERTICAL
                    label.setPadding(a.dp(10f), a.dp(4f), a.dp(12f), a.dp(4f))
                    label.setBackgroundColor(
                        if (TextUtils.isEmpty(v.poster)) TvTheme.SURFACE_CARD else TvDesignTokens.SURFACE_GLASS_MID,
                    )
                    art.addView(label, FrameLayout.LayoutParams(-1, -1))
                    card.contentDescription = v.title
                } else {
                    card.addView(label, LinearLayout.LayoutParams(-1, -2))
                    val remark = a.text(v.remarks, TvDesignTokens.CAPTION_META_SP, TvTheme.MUTED)
                    remark.maxLines = 1
                    remark.ellipsize = TextUtils.TruncateAt.END
                    remark.setPadding(a.dp(3f), a.dp(2f), a.dp(3f), 0)
                    card.addView(remark, LinearLayout.LayoutParams(-1, -2))
                }

                card.isFocusable = a.isTvDevice()
                card.isFocusableInTouchMode = a.isTvDevice()
                card.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(card, false)
                card.tag = if (i == 0) "primary" else "video:${v.id}"
                if (i == 0) a.tvInitialFocus = card
                card.setOnClickListener { a.openListing(s, v) }
                if (a.isTvDevice()) {
                    TvPosterCard.focus(a, card, label, false)
                }
                card.setOnFocusChangeListener { _, focus ->
                    if (a.isTvDevice()) {
                        TvPosterCard.focus(a, card, label, focus)
                        if (focus && rowIdx != lastLoadedCenterRow[0]) {
                            lastLoadedCenterRow[0] = rowIdx
                            val minR = Math.max(0, rowIdx - 1)
                            val maxR = Math.min(rowPosterViews.size - 1, rowIdx + 3)
                            for (r in minR..maxR) {
                                for (iv in rowPosterViews[r]) {
                                    if (iv.drawable == null && iv.tag is String) {
                                        a.poster(iv.tag as String, iv)
                                    }
                                }
                            }
                        }
                    } else {
                        FocusMotion.style(
                            a,
                            card,
                            focus,
                            0,
                            TvTheme.SURFACE_CARD,
                            12,
                            MainActivity.WHITE,
                            MainActivity.WHITE,
                            true,
                            1.035f,
                        )
                    }
                }
            }
            if (cards != null) {
                val remainder = videosList.size % cols
                if (remainder > 0) {
                    for (i in remainder until cols) {
                        val blank = LinearLayout.LayoutParams(0, 1, 1f)
                        blank.setMargins(cellMarginH, a.dp(5f), cellMarginH, a.dp(18f))
                        cards.addView(View(a), blank)
                    }
                }
            }
            if (a.isTvDevice() && rowCards.size > 1) {
                for (r in rowCards.indices) {
                    val curRow = rowCards[r]
                    val prevRow = if (r > 0) rowCards[r - 1] else null
                    val nextRow = if (r + 1 < rowCards.size) rowCards[r + 1] else null
                    for (c in curRow.indices) {
                        val cell = curRow[c]
                        if (!prevRow.isNullOrEmpty()) {
                            cell.nextFocusUpId = prevRow[Math.min(c, prevRow.size - 1)].id
                        }
                        if (!nextRow.isNullOrEmpty()) {
                            cell.nextFocusDownId = nextRow[Math.min(c, nextRow.size - 1)].id
                        }
                    }
                }
            }
            val paging = a.row()
            paging.clipChildren = false
            paging.clipToPadding = false
            paging.setPadding(0, a.dp(8f), 0, a.dp(6f))
            if (page > 1) {
                val prevBtn =
                    buildHeaderPill(a, "‹ 上一页", "previous") {
                        a.open(
                            MainActivity.Screen { videos(a, s, cat, title, page - 1, search) },
                            false,
                        )
                    }
                val plp = LinearLayout.LayoutParams(-2, a.dp(38f))
                plp.rightMargin = a.dp(12f)
                paging.addView(prevBtn, plp)
            }
            if (list != null && page < list.pageCount) {
                val nextBtn =
                    buildHeaderPill(a, "下一页 ›", "next") {
                        a.open(
                            MainActivity.Screen { videos(a, s, cat, title, page + 1, search) },
                            false,
                        )
                    }
                paging.addView(nextBtn, LinearLayout.LayoutParams(-2, a.dp(38f)))
            }
            a.body!!.addView(paging)
            a.restore(a.current)
        }

        val cached = LISTING_CACHE[cacheKey]
        if (cached != null &&
            cached.listing.videos != null &&
            cached.listing.videos.isNotEmpty() &&
            SystemClock.elapsedRealtime() - cached.savedAtMs <= LISTING_CACHE_TTL_MS
        ) {
            renderListingPair.render(arrayOf<Any?>(cached.listing, null))
            return
        }

        a.load(
            "正在读取影片…",
            {
                val selected = a.engine(s)
                var listing: Cms.Listing? = null
                var categoryErr: Exception? = null
                try {
                    listing =
                        Cms.listing(
                            if (search != null) {
                                selected.search(search, page)
                            } else {
                                selected.category(cat, page)
                            },
                        )
                } catch (err: Exception) {
                    if (search != null || page != 1 || cat.isNullOrBlank()) {
                        throw err
                    }
                    categoryErr = err
                }
                if (search == null &&
                    page == 1 &&
                    (listing == null || listing.videos.isEmpty()) &&
                    !cat.isNullOrBlank()
                ) {
                    val detailFallback = probeEmptyFolderDetail(selected, cat, title)
                    if (detailFallback != null) {
                        return@load arrayOf<Any?>(listing, detailFallback)
                    }
                }
                if (categoryErr != null) throw categoryErr
                if (listing != null && listing.videos != null && listing.videos.isNotEmpty()) {
                    LISTING_CACHE[cacheKey] =
                        CachedListing(listing, SystemClock.elapsedRealtime())
                }
                arrayOf<Any?>(listing, null)
            },
        ) { pair -> renderListingPair.render(pair) }
    }

    @JvmStatic
    fun historyLabel(e: WatchHistory.Entry?): String {
        return KinoCatalogScreenPolicySupport.formatHistoryLabel(e)
    }

    @JvmStatic
    fun collectAlternativeHistorySites(a: MainActivity?, failedSiteKey: String?): List<Cms.Site> {
        if (a == null || a.config == null || a.config!!.sites == null) {
            return emptyList()
        }
        val selectedKey = a.prefs.getString(Prefs.SELECTED_SITE, "")
        val pool =
            TvDetailHost.cardSearchSites(
                a,
                TvDetailHost.collectUserSearchableSites(a),
                selectedKey,
            )
        return TvDetailHost.selectPreSearchSources(pool, selectedKey, failedSiteKey, pool.size)
    }

    @JvmStatic
    fun hasAlternativeHistorySources(a: MainActivity?, failedSiteKey: String?): Boolean {
        return collectAlternativeHistorySites(a, failedSiteKey).isNotEmpty()
    }

    @JvmStatic
    fun resumeHistory(a: MainActivity?, e: WatchHistory.Entry?) {
        if (a == null || e == null) return
        if (a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null &&
            !a.privateMode
        ) {
            val msState = a.multiSourceStore.readState()
            if (msState.initialized) {
                val lib = ConfigLibrary(a.configStore.directory)
                val res = a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib)
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED &&
                    res.activeSite != null &&
                    a.available(res.activeSite)
                ) {
                    openHistoryOnSite(a, e, res.activeSite)
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val targetStableKey = res.stableSiteKey
                    AppDialog.Builder(a)
                        .setTitle("「${SourceDisplayName.format(a, sub.name)}」当前已停用")
                        .setMessage(
                            "这条观看历史来自已停用的订阅源「${SourceDisplayName.format(a, sub.name)}」。可直接重新启用来源并继续播放，或从其他已启用片源查找。",
                        )
                        .setPositiveButton("启用来源") { _, _ ->
                            try {
                                a.multiSourceStore.setSubscriptionEnabled(sub.id, true)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已重新启用「${SourceDisplayName.format(a, sub.name)}」",
                                )
                                val target = findSiteByKey(a.config, targetStableKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("启用来源失败：${a.message(err)}")
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val rawKey = res.rawSiteKey
                    val targetStableKey = res.stableSiteKey
                    AppDialog.Builder(a)
                        .setTitle("线路「${SourceDisplayName.format(a, res.siteName)}」已停用")
                        .setMessage("该历史记录对应的线路已单独停用。可重新启用该线路并继续观看，或从其他来源搜索。")
                        .setPositiveButton("启用线路") { _, _ ->
                            try {
                                a.multiSourceStore.setSiteDisabled(sub.id, rawKey, false)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已重新启用线路「${SourceDisplayName.format(a, res.siteName)}」",
                                )
                                val target = findSiteByKey(a.config, targetStableKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("启用线路失败：${a.message(err)}")
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS &&
                    !res.candidates.isEmpty()
                ) {
                    val labels =
                        Array<String?>(res.candidates.size) { i ->
                            val c = res.candidates[i]
                            c.subscription.name +
                                " · " +
                                c.siteName +
                                if (c.subscription.enabled) "" else "（已停用）"
                        }
                    AppDialog.Builder(a)
                        .setTitle("选择该历史记录的来源")
                        .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
                        .setItems(labels) { _, idx ->
                            val pick = res.candidates[idx]
                            try {
                                if (!pick.subscription.enabled) {
                                    a.multiSourceStore.setSubscriptionEnabled(pick.subscription.id, true)
                                }
                                if (pick.siteDisabled) {
                                    a.multiSourceStore.setSiteDisabled(
                                        pick.subscription.id,
                                        pick.rawSiteKey,
                                        false,
                                    )
                                }
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "")
                                val target = findSiteByKey(a.config, pick.stableSiteKey)
                                if (target != null && a.available(target)) {
                                    openHistoryOnSite(a, e, target)
                                }
                            } catch (err: Exception) {
                                a.notice("打开来源失败：${a.message(err)}")
                            }
                        }
                        .setNegativeButton("保留记录", null)
                        .show()
                    return
                }
            }
        }
        if (a.config == null) {
            val origin = a.prefs?.getString(Prefs.ORIGIN, "")
            if (!origin.isNullOrBlank()) {
                a.toast("正在加载片源配置，请稍后再点击继续观看")
            } else {
                a.notice("当前尚未导入片源配置，导入片源后即可继续观看该历史记录。")
            }
            return
        }
        val site = findSiteByKey(a.config, e.site)
        if (site == null || !a.available(site)) {
            if (!e.title.isNullOrBlank() && hasAlternativeHistorySources(a, e.site)) {
                resumeHistoryFromAlternativeSources(a, e, e.site, "原片源不在当前订阅中", false)
                return
            }
            if (!e.title.isNullOrBlank()) {
                AppDialog.Builder(a)
                    .setTitle("原片源不在当前订阅中")
                    .setMessage("这条观看记录来自其他设备或旧订阅源，是否在当前片库中全网搜索「${e.title}」？")
                    .setPositiveButton("全网搜索") { _, _ -> a.openSearch(e.title) }
                    .setNegativeButton("保留记录", null)
                    .show()
                return
            }
            a.notice("这条记录的来源已不可用，记录仍保留在本机。")
            return
        }
        openHistoryOnSite(a, e, site)
    }

    private fun resolvePreferredHistorySite(a: MainActivity?, e: WatchHistory.Entry?): Cms.Site? {
        if (a == null || e == null || a.config == null) return null
        if (a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null &&
            !a.privateMode
        ) {
            try {
                val msState = a.multiSourceStore.readState()
                if (msState.initialized) {
                    val lib = ConfigLibrary(a.configStore.directory)
                    val res = a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib)
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED &&
                        res.activeSite != null &&
                        a.available(res.activeSite)
                    ) {
                        return res.activeSite
                    }
                    if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION ||
                        res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE ||
                        res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS
                    ) {
                        return null
                    }
                }
            } catch (_: Throwable) {
            }
        }
        val direct = findSiteByKey(a.config, e.site)
        return if (direct != null && a.available(direct)) direct else null
    }

    @JvmStatic
    fun prefetchHistoryEntry(a: MainActivity?, e: WatchHistory.Entry?) {
        if (a == null || e == null || a.privateMode || "live" == e.site) return
        val site = resolvePreferredHistorySite(a, e) ?: return
        val rawId = e.id?.trim() ?: ""
        val shareUrl = e.shareUrl
        val id =
            if ((rawId.isEmpty() || rawId == "0" || rawId == "1") && !shareUrl.isNullOrBlank()) {
                shareUrl.trim()
            } else {
                e.id
            }
        val trimmedId = id?.trim() ?: ""
        if (trimmedId.isEmpty() || trimmedId == "0" || trimmedId == "1") return
        val v = Cms.Video()
        v.id = id ?: ""
        v.title = e.title ?: ""
        v.poster = e.poster ?: ""
        SourceController.prefetchDetail(a, site, v)
    }

    private fun findSiteByKey(cfg: Cms.Config?, key: String?): Cms.Site? {
        if (cfg == null || key == null) return null
        for (s in cfg.sites) {
            if (s != null && key == s.key) return s
        }
        return null
    }

    private fun openHistoryOnSite(a: MainActivity, e: WatchHistory.Entry, selected: Cms.Site) {
        val forwarded = WatchHistory.cloneEntry(e)
        if (forwarded != null && !selected.key.isNullOrEmpty()) {
            if (selected.key != e.site && !e.id.isNullOrEmpty()) {
                a.pendingHistoryMigration =
                    WatchHistory.PendingMigration(e.key(), selected.key, e.id)
            }
            forwarded.site = selected.key
        }
        a.historyFallbackBookmark = forwarded
        a.historyFallbackInFlight = false
        val listing = Cms.Video()
        val rawId = e.id?.trim() ?: ""
        val shareUrl = e.shareUrl
        listing.id = (
            if ((rawId.isEmpty() || rawId == "0" || rawId == "1") && !shareUrl.isNullOrBlank()) {
                shareUrl.trim()
            } else {
                e.id
            }) ?: ""
        listing.title = e.title ?: ""
        listing.poster = e.poster ?: ""
        a.open(MainActivity.Screen { a.detail(selected, listing) }, true)
    }

    private fun interface HistoryDetailResult {
        fun accept(detail: Cms.Video?)
    }

    private class AltHistoryHit(
        val site: Cms.Site,
        val video: Cms.Video,
        val score: Int,
    )

    @JvmStatic
    fun resumeHistoryFromAlternativeSources(
        a: MainActivity?,
        rawBookmark: WatchHistory.Entry?,
        failedSiteKey: String?,
        reason: String?,
        replaceCurrentScreen: Boolean,
    ) {
        if (a == null || rawBookmark == null || a.isFinishing) return
        val bookmark = WatchHistory.cloneEntry(rawBookmark) ?: return
        val title = bookmark.title?.trim() ?: ""
        if (title.isEmpty()) {
            a.historyFallbackInFlight = false
            a.notice("该观看记录缺少片名，无法自动匹配其他片源。")
            return
        }
        val work = Cms.Video()
        work.title = title
        val candidates = collectAlternativeHistorySites(a, failedSiteKey)
        if (candidates.isEmpty()) {
            a.historyFallbackInFlight = false
            AppDialog.Builder(a)
                .setTitle("原片源暂不可用")
                .setMessage("$reason，当前没有其他可用片源可自动切换，是否前往全网搜索「$title」？")
                .setPositiveButton("全网搜索") { _, _ -> a.openSearch(title) }
                .setNegativeButton("保留记录", null)
                .show()
            return
        }

        a.historyFallbackInFlight = true
        val ctx = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        val ticket = a.generation
        val cancelled = AtomicBoolean(false)
        val resolvedOk = AtomicBoolean(false)
        val coordRef = arrayOfNulls<SearchCoordinator>(1)

        val statusText =
            a.text(
                "$reason，正在从其他 ${candidates.size} 个片源自动匹配《$title》…",
                14.5f,
                MainActivity.WHITE,
            )
        statusText.setLineSpacing(a.dp(4f).toFloat(), 1f)
        val progressDialog =
            AppDialog.Builder(a)
                .setTitle("自动切换可用片源")
                .setView(statusText)
                .setNegativeButton("取消") { _, _ ->
                    cancelled.set(true)
                    a.historyFallbackInFlight = false
                    coordRef[0]?.close()
                }
                .create()
        progressDialog.setOnDismissListener {
            cancelled.set(true)
            a.historyFallbackInFlight = false
            coordRef[0]?.close()
        }
        progressDialog.show()

        val hits = ArrayList<AltHistoryHit>()
        val finishedCount = intArrayOf(0)
        val detailChecking = booleanArrayOf(false)
        val tryNextHitRef = arrayOfNulls<Runnable>(1)

        val handleAllExhausted = Runnable {
            if (cancelled.get() || resolvedOk.get() || a.isFinishing) return@Runnable
            a.historyFallbackInFlight = false
            coordRef[0]?.close()
            if (progressDialog.isShowing) progressDialog.dismiss()
            AppDialog.Builder(a)
                .setTitle("未找到可直接续播的备用源")
                .setMessage("已尝试当前订阅中的其他片源，暂未匹配到《$title》的可播剧集。是否打开全网搜索手动挑选？")
                .setPositiveButton("全网搜索") { _, _ -> a.openSearch(title) }
                .setNegativeButton("保留记录", null)
                .show()
        }

        tryNextHitRef[0] = Runnable {
            if (cancelled.get() ||
                resolvedOk.get() ||
                detailChecking[0] ||
                a.isFinishing ||
                !ctx.matches(a.config, a.privateMode, a.engineEpoch)
            ) {
                return@Runnable
            }
            if (hits.isEmpty()) {
                if (finishedCount[0] >= candidates.size) handleAllExhausted.run()
                return@Runnable
            }
            detailChecking[0] = true
            val hit = hits.removeAt(0)
            statusText.text =
                "已匹配到「${SourceDisplayName.format(a, hit.site.name)}」，正在拉取剧集并恢复上次进度…"
            val verifyDetail = HistoryDetailResult { detail ->
                detailChecking[0] = false
                if (cancelled.get() || resolvedOk.get() || a.isFinishing) return@HistoryDetailResult
                if (ticket != a.generation || !ctx.matches(a.config, a.privateMode, a.engineEpoch)) {
                    progressDialog.dismiss()
                    return@HistoryDetailResult
                }
                val sameWork =
                    TvDetailHost.detailMatchesListing(hit.video, detail) &&
                        TvDetailHost.sameEdition(work, detail)
                val readyVideo = if (sameWork) detail else null
                val matched =
                    if (sameWork) {
                        HistoryResumeMatcher.matchAlternativeEpisode(detail, bookmark)
                    } else {
                        null
                    }
                if (readyVideo != null && matched != null) {
                    if (readyVideo.poster.isNullOrEmpty()) {
                        readyVideo.poster =
                            (if (hit.video.poster.isNullOrEmpty()) bookmark.poster else hit.video.poster) ?: ""
                    }
                    resolvedOk.set(true)
                    coordRef[0]?.close()
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    val resumePos = bookmark.resume()
                    val oldKey = bookmark.key()
                    val migration =
                        WatchHistory.PendingMigration(oldKey, hit.site.key, readyVideo.id)
                    a.pendingHistoryMigration =
                        if (migration.matchesTarget(hit.site.key, readyVideo.id)) {
                            migration
                        } else {
                            null
                        }
                    a.historyFallbackBookmark = null
                    a.resumeAt = resumePos
                    if (replaceCurrentScreen && a.current != null && !a.current!!.player) {
                        a.open(
                            MainActivity.Screen { a.detail(hit.site, readyVideo, readyVideo) },
                            false,
                        )
                    } else if (a.current == null || !a.current!!.player) {
                        a.open(
                            MainActivity.Screen { a.detail(hit.site, readyVideo, readyVideo) },
                            true,
                        )
                    }
                    val epName = matched.episode.name?.trim() ?: ""
                    val epHint = if (epName.isNotEmpty()) " · $epName" else ""
                    val posHint =
                        if (resumePos > 0) "（续播 ${PlaybackController.formatTime(resumePos)}）" else ""
                    a.toast("原源已失效，已自动切换至「${hit.site.name}」$epHint$posHint")
                    a.resolvePlayer(hit.site, readyVideo, matched.line, matched.episode)
                } else {
                    tryNextHitRef[0]?.let { next -> a.ui.post(next) }
                }
            }
            if (HistoryResumeMatcher.matchAlternativeEpisode(hit.video, bookmark) != null) {
                verifyDetail.accept(hit.video)
            } else {
                a.loadDetail(
                    hit.site,
                    hit.video.id,
                    { detail -> verifyDetail.accept(detail) },
                    { verifyDetail.accept(null) },
                )
            }
        }

        val maxConc = Math.max(2, Math.min(4, a.prefs.getInt(Prefs.SEARCH_THREADS, 8)))
        SearchCoordinator.configureThreads(a.prefs.getInt(Prefs.SEARCH_THREADS, 8))
        val requestMs = TvDetailHost.cardSearchRequestMs(a, candidates.size)
        val coordinator =
            SearchCoordinator(
                { site, q -> TvDetailHost.searchCardMatches(a, ctx, site, work, q) },
                { site, videos, _ ->
                    a.ui.post {
                        if (cancelled.get() || resolvedOk.get() || a.isFinishing) return@post
                        if (ticket != a.generation ||
                            !ctx.matches(a.config, a.privateMode, a.engineEpoch)
                        ) {
                            progressDialog.dismiss()
                            return@post
                        }
                        finishedCount[0]++
                        for (candidate in videos) {
                            hits.add(
                                AltHistoryHit(
                                    site,
                                    candidate,
                                    HistoryResumeMatcher.scoreTitleMatch(bookmark, candidate),
                                ),
                            )
                        }
                        hits.sortWith { x, y -> Integer.compare(y.score, x.score) }
                        if (!detailChecking[0]) {
                            statusText.text =
                                KinoCatalogScreenPolicySupport.formatAlternativeSearchStatus(
                                    title,
                                    finishedCount[0],
                                    candidates.size,
                                )
                            tryNextHitRef[0]?.run()
                        }
                    }
                },
                requestMs,
                SearchCoordinator.computeSessionTimeoutMs(candidates.size, requestMs, maxConc),
                8,
                maxConc,
            )
        coordRef[0] = coordinator
        coordinator.start(candidates, title)
    }

    @JvmStatic
    fun playBookmark(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        bookmark: WatchHistory.Entry,
    ) {
        val matched = HistoryResumeMatcher.matchEpisode(video, bookmark)
        if (matched == null) {
            a.notice("上次的线路或集数已变更，请在下方重新选集。")
            return
        }
        val forwarded = WatchHistory.cloneEntry(bookmark)
        if (forwarded != null && !site.key.isNullOrEmpty()) {
            if (KinoCatalogScreenPolicySupport.shouldCreateHistoryMigration(
                    bookmark,
                    site.key,
                    a.pendingHistoryMigration != null,
                )
            ) {
                a.pendingHistoryMigration =
                    WatchHistory.PendingMigration(bookmark.key(), site.key, bookmark.id)
            }
            forwarded.site = site.key
        }
        a.historyFallbackBookmark = forwarded
        a.historyFallbackInFlight = false
        a.resumeAt = bookmark.resume()
        a.resolvePlayer(site, video, matched.line, matched.episode)
    }

    @JvmStatic
    fun invalidateTvHistoryHost(a: MainActivity?) {
        TvHistoryPage.invalidateTvHistoryHost(a)
    }

    @JvmStatic
    fun prewarmTvHistoryThemeAsync(a: MainActivity?) {
        TvHistoryPage.prewarmTvHistoryThemeAsync(a)
    }

    @JvmStatic
    fun prewarmTvHistoryOnIdle(a: MainActivity?) {
        TvHistoryPage.prewarmTvHistoryOnIdle(a)
    }

    @JvmStatic
    fun historyPage(a: MainActivity?) {
        if (a == null) return
        TvHistoryPage.historyPage(a)
    }

    @JvmStatic
    fun historyEntriesFingerprint(entries: List<WatchHistory.Entry>?): String {
        return TvHistoryPage.historyEntriesFingerprint(entries)
    }
}
