// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.poixtig.kino.ui.KinoTvSearchArtTheme
import com.poixtig.kino.ui.KinoTvSearchPosterArtView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * DiffUtil-backed RecyclerView adapter for TV 2:3 poster wall and netdisk wide search cards,
 * extracted from [GlobalSearchScreen].
 */
internal class TvSearchPosterAdapter(
    private val host: GlobalSearchScreen
) : RecyclerView.Adapter<TvSearchPosterAdapter.CardHolder>() {

    @JvmField
    val items: MutableList<TvSearchMatcher.Hit> = ArrayList()
    private var artTheme: KinoTvSearchArtTheme? = null
    private var netdiskThumbTheme: KinoTvSearchArtTheme? = null
    private val a: MainActivity = host.a

    private fun ensureArtTheme(): KinoTvSearchArtTheme {
        val current = artTheme
        if (current == null
            || current.artW != host.tvCardPosterWidthPx
            || current.artH != host.tvCardPosterHeightPx
        ) {
            val dm = a.resources.displayMetrics
            artTheme = KinoTvSearchArtTheme(
                host.tvCardPosterWidthPx,
                host.tvCardPosterHeightPx,
                dm.density,
                dm.scaledDensity,
                GlobalSearchScreen.BG_PAGE
            )
        }
        return artTheme!!
    }

    private fun ensureNetdiskThumbTheme(): KinoTvSearchArtTheme {
        val current = netdiskThumbTheme
        if (current == null) {
            val dm = a.resources.displayMetrics
            netdiskThumbTheme = KinoTvSearchArtTheme(
                a.dp(74f),
                a.dp(106f),
                dm.density,
                dm.scaledDensity,
                GlobalSearchScreen.BG_PAGE
            )
        }
        return netdiskThumbTheme!!
    }

    override fun getItemViewType(position: Int): Int = VIEW_TYPE_POSTER

    fun refreshThemeAndSizes(rv: RecyclerView?) {
        val theme = ensureArtTheme()
        if (rv == null) return
        for (i in 0 until rv.childCount) {
            val child = rv.getChildAt(i)
            val vh = rv.getChildViewHolder(child)
            if (vh is CardHolder) {
                if (vh.isWide) continue
                vh.posterArt.updateTheme(theme)
                vh.posterArt.layoutParams?.let { pLp ->
                    pLp.width = host.tvCardPosterWidthPx
                    pLp.height = host.tvCardPosterHeightPx
                    vh.posterArt.layoutParams = pLp
                }
                vh.title.layoutParams?.let { tLp ->
                    tLp.width = host.tvCardPosterWidthPx
                    vh.title.layoutParams = tLp
                }
                vh.meta.layoutParams?.let { mLp ->
                    mLp.width = host.tvCardPosterWidthPx
                    vh.meta.layoutParams = mLp
                }
            }
        }
        rv.requestLayout()
    }

    fun clearAll() {
        val n = items.size
        if (n == 0) return
        items.clear()
        notifyItemRangeRemoved(0, n)
    }

    fun submitList(next: List<TvSearchMatcher.Hit>?) {
        val oldList = ArrayList(items)
        val newList = next ?: emptyList()
        val diff = DiffUtil.calculateDiff(
            object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldList.size

                override fun getNewListSize(): Int = newList.size

                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    oldList[oldPos].stableKey() == newList[newPos].stableKey()

                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                    val o = oldList[oldPos]
                    val n = newList[newPos]
                    return o.hitId() == n.hitId()
                        && o.sourceCount == n.sourceCount
                        && TextUtils.equals(o.qualityBadge, n.qualityBadge)
                        && TextUtils.equals(o.video.title, n.video.title)
                        && TextUtils.equals(o.video.year, n.video.year)
                        && TextUtils.equals(o.video.remarks, n.video.remarks)
                        && TextUtils.equals(o.video.tag, n.video.tag)
                        && TextUtils.equals(o.video.poster, n.video.poster)
                        && TextUtils.equals(o.site.name, n.site.name)
                }
            },
            true
        )
        items.clear()
        items.addAll(newList)
        diff.dispatchUpdatesTo(this)
    }

    fun indexOfTag(fullTag: String?): Int {
        if (fullTag == null) return -1
        for (i in items.indices) {
            if ("global-result:${items[i].stableKey()}" == fullTag) return i
        }
        return -1
    }

    override fun getItemCount(): Int = items.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
        if (viewType == VIEW_TYPE_NETDISK_WIDE) {
            val card = a.row().apply {
                gravity = Gravity.CENTER_VERTICAL
                clipChildren = true
                clipToPadding = false
                setPadding(a.dp(10f), a.dp(10f), a.dp(12f), a.dp(10f))
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
            }
            val wideBg = GradientDrawable().apply {
                cornerRadius = a.dp(10f).toFloat()
                setColor(0xaa1e1e22.toInt())
            }
            card.background = wideBg
            UiCompat.setDefaultFocusHighlightEnabled(card, false)

            val thumbTheme = ensureNetdiskThumbTheme()
            val posterArt = KinoTvSearchPosterArtView(a, thumbTheme)
            card.addView(posterArt, LinearLayout.LayoutParams(thumbTheme.artW, thumbTheme.artH))

            val infoCol = a.vertical()
            val colLp = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = a.dp(12f) }
            card.addView(infoCol, colLp)

            val title = a.text("", 14f, 0xfff4f4f7.toInt()).apply {
                setTypeface(null, Typeface.BOLD)
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(a.dp(1.5f).toFloat(), 1f)
                includeFontPadding = false
            }
            infoCol.addView(title, LinearLayout.LayoutParams(-1, -2))

            val specs = a.text("", 14f, 0xffd8d8db.toInt()).apply {
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            val specsLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(5f) }
            infoCol.addView(specs, specsLp)

            val meta = a.text("", 14f, GlobalSearchScreen.TEXT_MUTED).apply {
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }
            val metaLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(4f) }
            infoCol.addView(meta, metaLp)

            val cellLp = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(a.dp(3f), a.dp(2f), a.dp(3f), a.dp(6f))
            }
            card.layoutParams = cellLp

            return CardHolder(card, wideBg, posterArt, title, specs, meta, true)
        }

        val card = a.vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(7f))
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
        }
        UiCompat.setDefaultFocusHighlightEnabled(card, false)

        val currentTheme = ensureArtTheme()
        val posterArt = KinoTvSearchPosterArtView(a, currentTheme)
        if (Build.VERSION.SDK_INT >= 21) {
            posterArt.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    val w = max(1, view.width)
                    val h = max(1, view.height)
                    outline.setRoundRect(0, 0, w, h, currentTheme.cornerSizePx.toFloat())
                    outline.alpha = 0.74f
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                posterArt.outlineAmbientShadowColor = 0x99000000.toInt()
                posterArt.outlineSpotShadowColor = 0xc4000000.toInt()
            }
        }
        val posterLp = LinearLayout.LayoutParams(
            host.tvCardPosterWidthPx,
            host.tvCardPosterHeightPx
        ).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        card.addView(posterArt, posterLp)

        val title = a.text("", 14.5f, 0xffe1e1e4.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(a.dp(1.5f).toFloat(), 1f)
            includeFontPadding = false
        }
        val titleLp = LinearLayout.LayoutParams(host.tvCardPosterWidthPx, -2).apply {
            topMargin = a.dp(7f)
        }
        card.addView(title, titleLp)

        val meta = a.text("", 11.5f, GlobalSearchScreen.TEXT_MUTED).apply {
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val metaLp = LinearLayout.LayoutParams(host.tvCardPosterWidthPx, -2).apply {
            topMargin = a.dp(3f)
        }
        card.addView(meta, metaLp)

        val cellLp = RecyclerView.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            setMargins(0, 0, 0, a.dp(3f))
        }
        card.layoutParams = cellLp

        return CardHolder(card, null, posterArt, title, null, meta, false)
    }

    override fun onBindViewHolder(holder: CardHolder, position: Int) {
        val hit = items[position]
        val site = hit.site
        val video = hit.video
        val cardTag = "global-result:${hit.stableKey()}"

        holder.boundKey = hit.stableKey()
        val seq = ++holder.bindSeq
        holder.itemView.tag = cardTag
        val displayTitle = TvTitleNormalizer.cleanDisplayTitle(video.title)
        val cardMeta = KinoSearchResultsController.formatHitMeta(hit)
        holder.title.text = displayTitle
        holder.meta.text = cardMeta
        holder.specs?.text = host.formatNetdiskSpecLine(video)
        holder.itemView.contentDescription = "$displayTitle $cardMeta"

        val artW = if (holder.isWide) ensureNetdiskThumbTheme().artW else host.tvCardPosterWidthPx
        val artH = if (holder.isWide) ensureNetdiskThumbTheme().artH else host.tvCardPosterHeightPx
        val scope = host.searchArtworkScope
        ImageLoader.unbindBitmapTarget(holder.posterArt)
        val cached = ImageLoader.cachedPosterBitmap(a, video.poster, artW, artH)
        holder.posterArt.setPosterBitmap(cached)
        if (cached == null && !video.poster.isNullOrEmpty()) {
            ImageLoader.loadPosterBitmap(
                a,
                video.poster,
                artW,
                artH,
                host.pageTicket,
                scope,
                holder.posterArt
            ) { bmp ->
                if (host.current()
                    && holder.bindSeq == seq
                    && scope == host.searchArtworkScope
                    && !ImageLoader.isScopeCancelled(scope)
                ) {
                    holder.posterArt.setPosterBitmap(bmp)
                }
            }
        }

        // Show immediate / RAM-cached Douban rating with zero background HTTP thread storm
        // during active TV remote browsing.
        var badgeLabel = ""
        if (!SourceController.isConfigOrNetdiskActionCard(site, video)) {
            var score = DoubanScoreRepository.extractImmediateScore(video)
            if (score < 2.0 && !a.privateMode) {
                val lookupKey = DoubanScoreRepository.normalizeLookupKey(video.title, video.year)
                val entry = DoubanScoreRepository.getCached(a, lookupKey)
                if (entry != null && entry.score >= 2.0) {
                    score = entry.score
                }
            }
            if (score >= 2.0) {
                badgeLabel = DoubanScoreRepository.formatBadgeText(score)
            }
        }
        holder.posterArt.setBadgeText(badgeLabel)

        holder.applyFocusVisual(holder.itemView.hasFocus(), false)

        val query = host.submitted
        holder.itemView.setOnClickListener {
            if (!host.current()) return@setOnClickListener
            if (!a.isSiteEnabledInMultiSource(site.key)) {
                a.toast("该片源所属订阅已停用，请先重新启用来源")
                return@setOnClickListener
            }
            host.sourceFocus[host.activeFilter] = cardTag
            host.rememberSourcePosition()
            host.saveHistory(query)
            a.openListing(site, video)
        }
        holder.itemView.setOnFocusChangeListener { v, focused ->
            holder.pendingPrefetch?.let {
                v.removeCallbacks(it)
                holder.pendingPrefetch = null
            }
            if (focused) {
                host.sourceFocus[host.activeFilter] = cardTag
                host.deferPendingPhoneticLearn()
                if (!a.reduced && a.isSiteEnabledInMultiSource(site.key)) {
                    val prefetchTask = Runnable {
                        holder.pendingPrefetch = null
                        if (host.current()
                            && v.hasFocus()
                            && holder.bindSeq == seq
                            && a.isSiteEnabledInMultiSource(site.key)
                        ) {
                            SourceController.prefetchDetail(a, site, video)
                        }
                    }
                    holder.pendingPrefetch = prefetchTask
                    v.postDelayed(prefetchTask, 260)
                }
            } else if (host.deferredRerankPending && host.tvResultRecycler != null) {
                host.tvResultRecycler!!.post {
                    if (host.current()
                        && host.deferredRerankPending
                        && host.focusedTag(host.tvResultRecycler) == null
                    ) {
                        host.renderTvResults()
                    }
                }
            }
            holder.applyFocusVisual(focused, !a.reduced)
        }
        holder.itemView.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || items.isEmpty()) return@setOnKeyListener false
            val ssl = host.tvResultLayout?.spanSizeLookup
            val cols = max(1, host.columns)
            val spanIdx = ssl?.getSpanIndex(pos, cols) ?: (pos % cols)
            val spanSize = ssl?.getSpanSize(pos) ?: 1
            val groupIdx = ssl?.getSpanGroupIndex(pos, cols) ?: (pos / cols)
            when {
                keyCode == KeyEvent.KEYCODE_DPAD_UP && groupIdx == 0 -> {
                    if (host.sourceFilters != null
                        && host.sourceFilters!!.isShown
                        && host.focusActiveFilterPill()
                    ) {
                        return@setOnKeyListener true
                    }
                    if (host.suggestionScroll != null
                        && host.suggestionScroll!!.visibility == View.VISIBLE
                        && host.titleSuggestions != null
                    ) {
                        val firstSug = GlobalSearchScreen.findFirstFocusable(host.titleSuggestions)
                        if (firstSug != null) {
                            firstSug.requestFocus()
                            return@setOnKeyListener true
                        }
                    }
                    return@setOnKeyListener host.focusActiveFilterPill()
                }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT && spanIdx == 0 ->
                    return@setOnKeyListener host.restoreLeftFocus()
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                    && (spanIdx + spanSize >= cols || pos == items.size - 1) ->
                    return@setOnKeyListener true
                keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                    val lastIdx = items.size - 1
                    val lastGroup = ssl?.getSpanGroupIndex(lastIdx, cols) ?: (lastIdx / cols)
                    if (groupIdx >= lastGroup
                        && host.moreResults != null
                        && host.moreResults!!.visibility == View.VISIBLE
                    ) {
                        host.moreResults!!.requestFocus()
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }
    }

    override fun onViewRecycled(holder: CardHolder) {
        super.onViewRecycled(holder)
        holder.bindSeq++
        holder.pendingPrefetch?.let {
            holder.itemView.removeCallbacks(it)
            holder.pendingPrefetch = null
        }
        holder.stopFocusSpring()
        ImageLoader.unbindBitmapTarget(holder.posterArt)
        holder.posterArt.clearPoster()
        holder.itemView.setOnClickListener(null)
        holder.itemView.onFocusChangeListener = null
        holder.itemView.setOnKeyListener(null)
    }

    inner class CardHolder(
        itemView: View,
        @JvmField val wideBg: GradientDrawable?,
        @JvmField val posterArt: KinoTvSearchPosterArtView,
        @JvmField val title: TextView,
        @JvmField val specs: TextView?,
        @JvmField val meta: TextView,
        @JvmField val isWide: Boolean
    ) : RecyclerView.ViewHolder(itemView) {

        @JvmField
        val liftProgress = MotionSpring(0f, 17.5f, 0.002f)
        @JvmField
        var liftStep: MotionLoop.Step? = null
        @JvmField
        var boundKey = ""
        @JvmField
        var bindSeq = 0
        @JvmField
        var pendingPrefetch: Runnable? = null

        fun stopFocusSpring() {
            liftStep?.let {
                MotionLoop.remove(it)
                liftStep = null
            }
        }

        fun applyLiftProgress(p: Float) {
            val clamped = max(0f, min(1f, p))
            val scale = 1f + 0.062f * clamped
            posterArt.scaleX = scale
            posterArt.scaleY = scale
            if (Build.VERSION.SDK_INT >= 21) {
                val tz = a.dp(4f) * clamped
                if (abs(posterArt.translationZ - tz) > 0.05f) {
                    posterArt.translationZ = tz
                }
                if (abs(itemView.translationZ - tz) > 0.05f) {
                    itemView.translationZ = tz
                }
            }
            posterArt.setFocusProgress(clamped)
            title.setTextColor(FocusMotion.lerpColor(0xffa6a6a9.toInt(), 0xfff5f5f7.toInt(), clamped))
            meta.setTextColor(FocusMotion.lerpColor(GlobalSearchScreen.TEXT_MUTED, 0xffd5d5d8.toInt(), clamped))
            val ty = a.dp(4f) * clamped
            title.translationY = ty
            meta.translationY = ty
        }

        fun applyFocusVisual(focused: Boolean, animate: Boolean) {
            if (wideBg != null) {
                stopFocusSpring()
                posterArt.setArtFocused(focused)
                wideBg.setColor(if (focused) 0xff1e1e22.toInt() else 0xaa1e1e22.toInt())
                wideBg.setStroke(
                    if (focused) max(2, a.dp(1.8f)) else 0,
                    if (focused) TvV17Theme.FOCUS else Color.TRANSPARENT
                )
                title.setTextColor(if (focused) 0xfff5f5f7.toInt() else 0xffa6a6a9.toInt())
                specs?.setTextColor(if (focused) 0xffe8e8eb.toInt() else 0xffd8d8db.toInt())
                meta.setTextColor(if (focused) 0xffd5d5d8.toInt() else GlobalSearchScreen.TEXT_MUTED)
                return
            }
            val reduced = a.reduced
            val targetP = if (!reduced && focused) 1f else 0f
            posterArt.animate().cancel()
            title.animate().cancel()
            meta.animate().cancel()
            if (!animate || reduced || !posterArt.isAttachedToWindow) {
                stopFocusSpring()
                liftProgress.snap(targetP)
                applyLiftProgress(targetP)
                if (reduced && focused) {
                    posterArt.setFocusProgress(1f)
                    title.setTextColor(0xfff5f5f7.toInt())
                    meta.setTextColor(0xffd5d5d8.toInt())
                }
            } else {
                liftProgress.target(targetP)
                if (!liftProgress.step(0f)) {
                    stopFocusSpring()
                    applyLiftProgress(liftProgress.value)
                } else {
                    applyLiftProgress(liftProgress.value)
                    if (liftStep == null) {
                        val step = MotionLoop.Step { dt ->
                            if (!posterArt.isAttachedToWindow) {
                                liftStep = null
                                return@Step false
                            }
                            val moving = liftProgress.step(dt)
                            applyLiftProgress(liftProgress.value)
                            if (!moving) liftStep = null
                            moving
                        }
                        liftStep = step
                        MotionLoop.add(step)
                    }
                }
            }
        }
    }

    companion object {
        const val VIEW_TYPE_POSTER: Int = 0
        const val VIEW_TYPE_NETDISK_WIDE: Int = 1
    }
}
