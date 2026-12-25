// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections
import kotlin.math.max
import kotlin.math.min
import com.poixtig.kino.core.KinoAppHost

/**
 * RecyclerView adapters, ViewHolders, item decoration, and TV focus-locking grid layout manager
 * extracted from [SourcePicker].
 */
internal object SourcePickerAdapters {
    class GapItemDecoration(private val gap: Int) : RecyclerView.ItemDecoration() {
        override fun getItemOffsets(
            outRect: Rect,
            view: View,
            parent: RecyclerView,
            state: RecyclerView.State
        ) {
            outRect.set(gap, gap, gap, gap)
        }
    }

    class SiteViewHolder(a: KinoAppHost, @JvmField val tv: Boolean) :
        RecyclerView.ViewHolder(LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }) {
        @JvmField val card: LinearLayout = itemView as LinearLayout
        @JvmField val titleView: TextView
        @JvmField val statusPill: TextView
        @JvmField val subView: TextView
        @JvmField val hintView: TextView
        @JvmField val cardBg: GradientDrawable
        @JvmField val strokePx: Int
        @JvmField val focusSpring: FocusMotion.SpringHandle
        @JvmField var boundRow: SourcePicker.SiteRow? = null
        @JvmField var boundTitle: String = ""
        @JvmField var boundSub: String = ""
        @JvmField var boundBadge: String = ""
        @JvmField var lastFocusedState: Boolean = false
        @JvmField var visualInitialized: Boolean = false

        init {
            card.layoutParams =
                RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )

            strokePx = max(1, a.dpPx(if (tv) 2f else 1f))
            cardBg = SourcePicker.makeCardDrawable(a, TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.STROKE_HAIRLINE, 1, 14)

            card.isFocusable = true
            card.isFocusableInTouchMode = tv
            card.isClickable = true
            card.gravity = Gravity.CENTER_VERTICAL
            card.setPadding(
                a.dpPx(if (tv) 16f else 12f),
                a.dpPx(if (tv) 12f else 10f),
                a.dpPx(if (tv) 16f else 12f),
                a.dpPx(if (tv) 12f else 10f)
            )
            card.minimumHeight = a.dpPx(if (tv) 78f else 64f)
            UiCompat.setDefaultFocusHighlightEnabled(card, false)
            card.background = cardBg

            val headerRow = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            headerRow.gravity = Gravity.CENTER_VERTICAL

            titleView = pickerText(a, "", if (tv) 16f else 14.5f, 0xfff5f5f7.toInt())
            titleView.setTypeface(null, Typeface.BOLD)
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            titleView.setLineSpacing(a.dpPx(2f).toFloat(), 1.05f)
            SourcePicker.applyFastTextProps(titleView)
            headerRow.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

            statusPill = pickerText(a, "", if (tv) 11.5f else 10.5f, 0xfff5f5f7.toInt())
            statusPill.setTypeface(null, Typeface.BOLD)
            statusPill.setSingleLine(true)
            statusPill.setPadding(a.dpPx(8f), a.dpPx(2f), a.dpPx(8f), a.dpPx(2f))
            statusPill.background = SourcePicker.makeCardDrawable(a, TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.STROKE_SPECULAR, 1, 999)
            statusPill.visibility = View.GONE
            val badgeLp = LinearLayout.LayoutParams(-2, -2)
            badgeLp.leftMargin = a.dpPx(8f)
            headerRow.addView(statusPill, badgeLp)
            card.addView(headerRow, LinearLayout.LayoutParams(-1, -2))

            val metaRow = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            metaRow.gravity = Gravity.CENTER_VERTICAL
            val mlp = LinearLayout.LayoutParams(-1, -2)
            mlp.topMargin = a.dpPx(5f)

            subView = pickerText(a, "", if (tv) 12.5f else 11.5f, 0xffa6a6ad.toInt())
            subView.setSingleLine(true)
            subView.ellipsize = TextUtils.TruncateAt.END
            SourcePicker.applyFastTextProps(subView)
            metaRow.addView(subView, LinearLayout.LayoutParams(0, -2, 1f))

            hintView = pickerText(a, "菜单管理", if (tv) 11f else 10f, 0xffd1d1d6.toInt())
            hintView.setSingleLine(true)
            hintView.visibility = View.GONE
            val hlp = LinearLayout.LayoutParams(-2, -2)
            hlp.leftMargin = a.dpPx(8f)
            metaRow.addView(hintView, hlp)
            card.addView(metaRow, mlp)

            focusSpring =
                FocusMotion.bindCustomSpring(a, card, if (tv) 1.022f else 1.015f) { p ->
                    val r = boundRow ?: return@bindCustomSpring
                    val idleFill =
                        if (r.current) TvDesignTokens.SURFACE_GLASS_MID else TvDesignTokens.SURFACE_GLASS_LOW
                    val focusFill = if (r.current) 0xf0222736.toInt() else 0xe81c202c.toInt()
                    val idleStroke = if (r.current) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE
                    val focusStroke = TvDesignTokens.FOCUS_RIM_WHITE
                    val idleTitle =
                        if (r.available) 0xfff5f5f7.toInt() else 0xff8e8e93.toInt()
                    val idleSub =
                        when {
                            r.current -> 0xffe5e5ea.toInt()
                            r.available -> 0xffa1a1a8.toInt()
                            else -> 0xff787880.toInt()
                        }
                    val focusSub =
                        if (r.current) 0xffffffff.toInt() else 0xffe5e5ea.toInt()
                    cardBg.setColor(FocusMotion.lerpColor(idleFill, focusFill, p))
                    cardBg.setStroke(strokePx, FocusMotion.lerpColor(idleStroke, focusStroke, p))
                    titleView.setTextColor(
                        FocusMotion.lerpColor(idleTitle, 0xfff5f5f7.toInt(), p)
                    )
                    subView.setTextColor(FocusMotion.lerpColor(idleSub, focusSub, p))
                }
        }

        fun applyVisualState(focused: Boolean) {
            if (boundRow == null) return
            visualInitialized = true
            lastFocusedState = focused
            hintView.visibility = if (tv && focused) View.VISIBLE else View.GONE
            focusSpring.setFocused(focused)
            focusSpring.refresh()
        }
    }

    interface SiteRowListener {
        fun onFocus(row: SourcePicker.SiteRow, position: Int)
        fun onClick(row: SourcePicker.SiteRow)
        fun onMenu(row: SourcePicker.SiteRow)
        fun onKey(row: SourcePicker.SiteRow, position: Int, keyCode: Int, ev: KeyEvent): Boolean
    }

    class SiteGridAdapter(
        private val a: KinoAppHost,
        private val tv: Boolean,
        private val listener: SiteRowListener
    ) : RecyclerView.Adapter<SiteViewHolder>() {
        private var items: List<SourcePicker.SiteRow> = Collections.emptyList()
        private var allGroupView: Boolean = true

        init {
            setHasStableIds(true)
        }

        fun submit(next: List<SourcePicker.SiteRow>?, allGroupView: Boolean) {
            val resolved = next ?: Collections.emptyList()
            if (this.items === resolved && this.allGroupView == allGroupView) {
                return
            }
            this.items = resolved
            this.allGroupView = allGroupView
            notifyDataSetChanged()
        }

        fun indexOfKey(siteKey: String?): Int {
            if (siteKey.isNullOrEmpty()) return -1
            for (i in items.indices) {
                if (siteKey == items[i].key) return i
            }
            return -1
        }

        override fun getItemId(position: Int): Long = items[position].stableId

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SiteViewHolder {
            val vh = SiteViewHolder(a, tv)
            vh.card.setOnClickListener {
                vh.boundRow?.let { listener.onClick(it) }
            }
            vh.card.setOnLongClickListener {
                vh.boundRow?.let { listener.onMenu(it) }
                true
            }
            vh.card.setOnFocusChangeListener { _, focused ->
                vh.applyVisualState(focused)
                if (focused) {
                    vh.boundRow?.let { listener.onFocus(it, vh.bindingAdapterPosition) }
                }
            }
            vh.card.setOnKeyListener { _, keyCode, ev ->
                val row = vh.boundRow
                row != null && listener.onKey(row, vh.bindingAdapterPosition, keyCode, ev)
            }
            return vh
        }

        override fun onBindViewHolder(vh: SiteViewHolder, position: Int) {
            val row = items[position]
            val prev = vh.boundRow
            vh.boundRow = row
            vh.card.tag = "source-choice:${row.key}"
            vh.card.contentDescription = row.previewLine
            if (row.name != vh.boundTitle) {
                vh.boundTitle = row.name
                vh.titleView.text = row.name
            }
            val badgeText =
                when {
                    row.current -> "使用中"
                    row.preferred -> "★ 置顶"
                    !row.available -> "暂不可用"
                    else -> ""
                }
            if (badgeText != vh.boundBadge) {
                vh.boundBadge = badgeText
                if (badgeText.isEmpty()) {
                    vh.statusPill.visibility = View.GONE
                } else {
                    vh.statusPill.text = badgeText
                    vh.statusPill.visibility = View.VISIBLE
                }
            }
            val sub = if (allGroupView) row.subtitleMultiGroup else row.subtitleSingleGroup
            if (sub.isEmpty()) {
                if (vh.subView.visibility != View.GONE) {
                    vh.subView.visibility = View.GONE
                }
                vh.boundSub = ""
            } else {
                if (vh.subView.visibility != View.VISIBLE) {
                    vh.subView.visibility = View.VISIBLE
                }
                if (sub != vh.boundSub) {
                    vh.boundSub = sub
                    vh.subView.text = sub
                }
            }
            val focused = vh.card.hasFocus()
            if (!vh.visualInitialized ||
                focused != vh.lastFocusedState ||
                prev == null ||
                prev.current != row.current ||
                prev.available != row.available
            ) {
                vh.applyVisualState(focused)
            }
        }
    }

    class SubscriptionViewHolder(a: KinoAppHost, tv: Boolean, cardGap: Int) :
        RecyclerView.ViewHolder(FrameLayout(a.asActivity())) {
        @JvmField val card: LinearLayout
        @JvmField val titleView: TextView
        @JvmField val metaView: TextView
        @JvmField val enabledBadge: TextView
        @JvmField val enabledBadgeBg: GradientDrawable
        @JvmField val currentBadge: TextView
        @JvmField val cardBg: GradientDrawable
        @JvmField val strokePx: Int
        @JvmField val focusSpring: FocusMotion.SpringHandle
        @JvmField var boundRec: TvMultiSourceStore.SubscriptionRecord? = null
        @JvmField var boundCurrent: Boolean = false

        init {
            val wrap = itemView as FrameLayout
            wrap.clipChildren = false
            wrap.clipToPadding = false
            wrap.setPadding(cardGap, cardGap, cardGap, cardGap)
            wrap.layoutParams =
                RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )

            strokePx = max(1, a.dpPx(2f))
            cardBg = SourcePicker.makeCardDrawable(a, 0x18ffffff, 0x2cffffff, 1, 14)

            card = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
            card.isFocusable = true
            card.isFocusableInTouchMode = tv
            card.isClickable = true
            card.setPadding(a.dpPx(18f), a.dpPx(14f), a.dpPx(18f), a.dpPx(14f))
            card.minimumHeight = a.dpPx(if (tv) 112f else 92f)
            UiCompat.setDefaultFocusHighlightEnabled(card, false)
            card.background = cardBg

            titleView = pickerText(a, "", if (tv) 18f else 15.5f, 0xfff5f5f7.toInt())
            titleView.setTypeface(null, Typeface.BOLD)
            titleView.maxLines = 2
            titleView.ellipsize = TextUtils.TruncateAt.END
            card.addView(titleView, LinearLayout.LayoutParams(-1, -2))

            metaView = pickerText(a, "", if (tv) 13f else 12f, 0xffb9c4cf.toInt())
            metaView.maxLines = 2
            metaView.ellipsize = TextUtils.TruncateAt.END
            val mlp = LinearLayout.LayoutParams(-1, -2)
            mlp.topMargin = a.dpPx(5f)
            card.addView(metaView, mlp)

            val statesRow = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            statesRow.gravity = Gravity.CENTER_VERTICAL
            val srLp = LinearLayout.LayoutParams(-1, -2)
            srLp.topMargin = a.dpPx(10f)

            enabledBadge = pickerText(a, "", if (tv) 12.5f else 11.5f, 0xffe5e7eb.toInt())
            enabledBadge.setTypeface(null, Typeface.BOLD)
            enabledBadge.setPadding(a.dpPx(8f), a.dpPx(2f), a.dpPx(8f), a.dpPx(2f))
            enabledBadgeBg = pickerBg(a, 0x26ffffff, 999f)
            enabledBadge.background = enabledBadgeBg
            statesRow.addView(enabledBadge, LinearLayout.LayoutParams(-2, -2))

            currentBadge = pickerText(a, "当前浏览", if (tv) 12.5f else 11.5f, 0xffffffff.toInt())
            currentBadge.setTypeface(null, Typeface.BOLD)
            currentBadge.setPadding(a.dpPx(8f), a.dpPx(2f), a.dpPx(8f), a.dpPx(2f))
            currentBadge.background = pickerBg(a, 0x38ffffff, 999f)
            val cbLp = LinearLayout.LayoutParams(-2, -2)
            cbLp.leftMargin = a.dpPx(8f)
            statesRow.addView(currentBadge, cbLp)

            val subHint = pickerText(a, "确认管理 · 菜单开关", if (tv) 11f else 10f, 0xff9e9ea6.toInt())
            subHint.setSingleLine(true)
            val shLp = LinearLayout.LayoutParams(-2, -2)
            shLp.leftMargin = a.dpPx(10f)
            statesRow.addView(subHint, shLp)

            card.addView(statesRow, srLp)
            wrap.addView(card, FrameLayout.LayoutParams(-1, -2))

            focusSpring =
                FocusMotion.bindCustomSpring(a, card, 1.018f) { p ->
                    val idleFill = if (boundCurrent) 0x2cffffff else 0x18ffffff
                    val focusFill = if (boundCurrent) 0x42ffffff else 0x30ffffff
                    val idleStroke = if (boundCurrent) 0x99ffffff.toInt() else 0x2effffff
                    cardBg.setColor(FocusMotion.lerpColor(idleFill, focusFill, p))
                    cardBg.setStroke(
                        strokePx,
                        FocusMotion.lerpColor(idleStroke, 0xfff5f5f7.toInt(), p)
                    )
                }
        }

        fun applyVisualState(focused: Boolean) {
            focusSpring.setFocused(focused)
            focusSpring.refresh()
        }
    }

    interface SubscriptionCardListener {
        fun onClick(rec: TvMultiSourceStore.SubscriptionRecord)
        fun onFocus(rec: TvMultiSourceStore.SubscriptionRecord, position: Int)
        fun onKey(
            rec: TvMultiSourceStore.SubscriptionRecord,
            pos: Int,
            keyCode: Int,
            ev: KeyEvent
        ): Boolean
    }

    class SubscriptionGridAdapter(
        private val a: KinoAppHost,
        private val tv: Boolean,
        private val cardGap: Int,
        private val listener: SubscriptionCardListener
    ) : RecyclerView.Adapter<SubscriptionViewHolder>() {
        private var items: List<TvMultiSourceStore.SubscriptionRecord> = Collections.emptyList()
        private var currentSubId: String = ""

        init {
            setHasStableIds(true)
        }

        fun submit(next: List<TvMultiSourceStore.SubscriptionRecord>?, currentSubId: String?) {
            this.items = next ?: Collections.emptyList()
            this.currentSubId = currentSubId ?: ""
            notifyDataSetChanged()
        }

        fun indexOfId(subId: String?): Int {
            if (subId.isNullOrEmpty()) return -1
            for (i in items.indices) {
                if (subId == items[i].id) return i
            }
            return -1
        }

        override fun getItemId(position: Int): Long {
            val id = items[position].id ?: return position.toLong()
            var h = 1125899906842597L
            for (i in 0 until id.length) h = 31L * h + id[i].code
            return h
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SubscriptionViewHolder {
            val vh = SubscriptionViewHolder(a, tv, cardGap)
            vh.card.setOnClickListener {
                vh.boundRec?.let { listener.onClick(it) }
            }
            vh.card.setOnFocusChangeListener { _, focused ->
                vh.applyVisualState(focused)
                if (focused) {
                    vh.boundRec?.let { listener.onFocus(it, vh.bindingAdapterPosition) }
                }
            }
            vh.card.setOnKeyListener { _, keyCode, ev ->
                val rec = vh.boundRec
                rec != null && listener.onKey(rec, vh.bindingAdapterPosition, keyCode, ev)
            }
            return vh
        }

        override fun onBindViewHolder(vh: SubscriptionViewHolder, position: Int) {
            val rec = items[position]
            vh.boundRec = rec
            vh.boundCurrent = rec.enabled && rec.id != null && rec.id == currentSubId
            vh.card.tag = "sub-card:${rec.id}"
            val cleanSubName = SourceDisplayName.format(rec.name)
            vh.titleView.text = cleanSubName.ifEmpty { "未命名订阅" }

            val meta = StringBuilder()
            val recoveryHint =
                a.subscriptionRecoveryHint(rec.id)
            val warningText =
                if (!rec.lastError.isNullOrEmpty()) rec.lastError else recoveryHint
            if (!warningText.isNullOrEmpty()) {
                meta.append("提示：").append(warningText)
                vh.metaView.setTextColor(0xffd1d5db.toInt())
            } else {
                vh.metaView.setTextColor(0xffb9c4cf.toInt())
                if (rec.totalSiteCount > 0) {
                    if (rec.loadedSiteCount > 0 && rec.loadedSiteCount < rec.totalSiteCount) {
                        meta.append("已载入 ")
                            .append(rec.loadedSiteCount)
                            .append(" / ")
                            .append(rec.totalSiteCount)
                            .append(" 站")
                    } else {
                        meta.append("共 ").append(rec.totalSiteCount).append(" 站")
                    }
                } else {
                    meta.append("本地已保存订阅")
                }
                if (rec.disabledSiteKeys.isNotEmpty()) {
                    meta.append(" · 已单独停用 ").append(rec.disabledSiteKeys.size).append(" 站")
                }
                val stamp = SourceController.formatShortTimestamp(rec.lastUpdated)
                if (stamp.isNotEmpty()) meta.append(" · 更新 ").append(stamp)
            }
            vh.metaView.text = meta.toString()

            vh.enabledBadge.text = if (rec.enabled) "已启用" else "已停用"
            vh.enabledBadge.setTextColor(
                if (rec.enabled) 0xffe5e7eb.toInt() else 0xffa1a8b3.toInt()
            )
            vh.enabledBadgeBg.setColor(if (rec.enabled) 0x26ffffff else 0x18ffffff)
            vh.currentBadge.visibility = if (vh.boundCurrent) View.VISIBLE else View.GONE

            val desc = StringBuilder(cleanSubName.ifEmpty { "未命名订阅" })
            desc.append(" · ").append(if (rec.enabled) "已启用" else "已停用")
            if (vh.boundCurrent) desc.append(" · 当前浏览")
            if (meta.isNotEmpty()) desc.append(" · ").append(meta)
            vh.card.contentDescription = desc.toString()
            vh.applyVisualState(vh.card.hasFocus())
        }
    }

    /**
     * Locks D-Pad DOWN/UP focus inside the RecyclerView while more rows exist below/above,
     * preventing rapid long-press bursts from outrunning async ViewHolder layout and escaping focus
     * back to the top tab bar.
     */
    class TvFocusLockGridLayoutManager(ctx: Context, spanCount: Int) :
        GridLayoutManager(ctx, spanCount) {
        private var hostRv: RecyclerView? = null

        fun attachRecyclerView(rv: RecyclerView?) {
            this.hostRv = rv
        }

        private fun resolveFocusableTarget(itemView: View?): View? {
            if (itemView == null) return null
            if (itemView.isFocusable) return itemView
            if (itemView is ViewGroup) {
                for (i in 0 until itemView.childCount) {
                    val c = itemView.getChildAt(i)
                    if (c != null && c.visibility == View.VISIBLE && c.isFocusable) {
                        return c
                    }
                }
            }
            return null
        }

        override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
            if (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP) {
                val itemView = findContainingItemView(focused)
                if (itemView != null) {
                    val pos = getPosition(itemView)
                    val span = max(1, spanCount)
                    val count = itemCount
                    if (direction == View.FOCUS_DOWN && pos >= 0 && pos + span < count) {
                        val target = min(count - 1, pos + span)
                        val next = resolveFocusableTarget(findViewByPosition(target))
                        if (next != null) return next
                        scrollToPosition(target)
                        val rv = hostRv
                        rv?.post {
                            if (!rv.isAttachedToWindow) return@post
                            resolveFocusableTarget(findViewByPosition(target))?.requestFocus()
                        }
                        return focused
                    }
                    if (direction == View.FOCUS_UP && pos >= span) {
                        val target = max(0, pos - span)
                        val prev = resolveFocusableTarget(findViewByPosition(target))
                        if (prev != null) return prev
                        scrollToPosition(target)
                        val rv = hostRv
                        rv?.post {
                            if (!rv.isAttachedToWindow) return@post
                            resolveFocusableTarget(findViewByPosition(target))?.requestFocus()
                        }
                        return focused
                    }
                }
            }
            return super.onInterceptFocusSearch(focused, direction)
        }
    }

    /** O(1) uniform span lookup so scrolling to item #185+ never walks 0..N on the UI thread. */
    class UniformSpanSizeLookup : GridLayoutManager.SpanSizeLookup() {
        override fun getSpanSize(position: Int): Int = 1

        override fun getSpanIndex(position: Int, spanCount: Int): Int =
            if (spanCount > 0) position % spanCount else 0

        override fun getSpanGroupIndex(adapterPosition: Int, spanCount: Int): Int =
            if (spanCount > 0) adapterPosition / spanCount else 0
    }

    private fun pickerBg(host: KinoAppHost, color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radius).toFloat()
        }

    private fun pickerText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
