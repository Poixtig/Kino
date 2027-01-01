// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoSearchAggregator
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * TV search left-column suggestion pills, guide badges, and async title autocomplete controller
 * extracted from [KinoSearchKeyboardController] in Stage 7.
 */
object KinoSearchSuggestionController {

    private const val COLOR_LEFT_SUG_BG = 0xff1e1e24.toInt()
    private const val COLOR_LEFT_SUG_BORDER = 0x16ffffff
    private const val COLOR_GUIDE_BG = 0x10ffffff

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())

    private fun dp(a: MainActivity, v: Float): Int = a.dp(v)

    private fun tvLeftSuggestionChipHeightPx(host: GlobalSearchScreen): Int {
        val slotDp = host.tvLeftMetrics?.suggestSlotHDp ?: 36
        return dp(host.a, max(22, slotDp - 8))
    }

    private fun collectTvDefaultLeftSuggestions(host: GlobalSearchScreen): List<String> {
        if (host.a.privateMode) return emptyList()
        val merged = LinkedHashSet<String>()
        val recent = host.history()
        var i = 0
        while (i < recent.size && merged.size < 4) {
            val item = recent[i]
            if (!item.isNullOrBlank()) merged.add(item.trim())
            i++
        }
        val hotCached = HotTitleCatalog.cachedTitles()
        if (hotCached != null) {
            var j = 0
            while (j < hotCached.size && merged.size < 6) {
                val t = hotCached[j]
                if (!t.isNullOrBlank()) merged.add(t.trim())
                j++
            }
        }
        if (merged.size < 6) {
            val curated = host.collectTvHotRecommendations()
            var k = 0
            while (k < curated.size && merged.size < 6) {
                val v = curated[k]
                if (v != null && !v.title.isNullOrBlank()) {
                    merged.add(v.title.trim())
                }
                k++
            }
        }
        return ArrayList(merged)
    }

    @JvmStatic
    fun renderTvLeftSuggestionGuide(host: GlobalSearchScreen, text: String) {
        val container = host.tvLeftSuggestions ?: return
        val scroll = host.tvLeftSuggestionScroll ?: return
        val a = host.a
        val hadFocus = GlobalSearchScreen.isFocusInside(container, a.currentFocus)
        container.removeAllViews()
        val guide = a.text(text, 11f, GlobalSearchScreen.TEXT_MUTED)
        guide.tag = "search-left-sug-guide"
        guide.isSingleLine = true
        guide.ellipsize = TextUtils.TruncateAt.END
        guide.includeFontPadding = false
        guide.gravity = Gravity.CENTER_VERTICAL
        guide.alpha = 0.72f
        guide.isFocusable = false
        guide.isFocusableInTouchMode = false
        guide.isClickable = false
        guide.setPadding(dp(a, 10), 0, dp(a, 10), 0)
        val chipH = tvLeftSuggestionChipHeightPx(host)
        val gBg = GradientDrawable()
        gBg.setColor(COLOR_GUIDE_BG)
        gBg.setStroke(max(1, dp(a, 0.8f)), COLOR_LEFT_SUG_BORDER)
        gBg.cornerRadius = chipH * 0.5f
        guide.background = gBg
        container.addView(guide, LinearLayout.LayoutParams(-2, chipH))
        scroll.scrollTo(0, 0)
        scroll.visibility = View.VISIBLE
        val inputView = host.input
        if (hadFocus && inputView != null && inputView.isShown) {
            inputView.requestFocus()
        }
    }

    @JvmStatic
    fun renderTvLeftSuggestionPills(
        host: GlobalSearchScreen,
        titles: List<String>?,
        expectedTicket: Int,
        requireTicketMatch: Boolean,
    ) {
        val container = host.tvLeftSuggestions ?: return
        val scroll = host.tvLeftSuggestionScroll ?: return
        if (titles.isNullOrEmpty()) {
            renderTvLeftSuggestionGuide(
                host,
                if (requireTicketMatch) "继续输入可实时联想片名…" else "输入首字母实时联想片名…",
            )
            return
        }
        val a = host.a
        val hadFocus = GlobalSearchScreen.isFocusInside(container, a.currentFocus)
        container.removeAllViews()
        val leftCap = min(if (requireTicketMatch) 5 else 6, titles.size)
        val chipH = tvLeftSuggestionChipHeightPx(host)
        val chipStrokePx = max(1, dp(a, 0.8f))
        var firstChip: Button? = null
        for (i in 0 until leftCap) {
            val lTitle = titles[i]
            val isLastLeftSug = i == leftCap - 1
            val chipTag = "search-left-sug:$i"
            val lChip = Button(a)
            lChip.text = lTitle
            lChip.tag = chipTag
            lChip.isAllCaps = false
            lChip.includeFontPadding = false
            lChip.stateListAnimator = null
            lChip.outlineProvider = null
            UiCompat.setDefaultFocusHighlightEnabled(lChip, false)
            lChip.textSize = 11.5f
            lChip.isSingleLine = true
            lChip.maxWidth = dp(a, 146)
            lChip.ellipsize = TextUtils.TruncateAt.END
            lChip.minWidth = 0
            lChip.minimumWidth = 0
            lChip.minHeight = 0
            lChip.minimumHeight = 0
            lChip.setPadding(dp(a, 10), 0, dp(a, 10), 0)
            val lBg = GradientDrawable()
            lBg.setColor(COLOR_LEFT_SUG_BG)
            lBg.setStroke(chipStrokePx, COLOR_LEFT_SUG_BORDER)
            lBg.cornerRadius = chipH * 0.5f
            lChip.background = lBg
            lChip.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
            lChip.isFocusable = true
            lChip.isFocusableInTouchMode = true
            lChip.setOnClickListener {
                if (!host.current() || a.privateMode || host.imeDraft.composing()) {
                    return@setOnClickListener
                }
                if (requireTicketMatch && expectedTicket != host.suggestionSerial) {
                    return@setOnClickListener
                }
                host.imeDraft.clear()
                host.keyboard?.set(lTitle)
                host.changed()
                host.submit(true)
            }
            val lChipSpring =
                FocusMotion.bindCustomSpring(a, lChip, 1.04f) { p ->
                    lBg.setColor(FocusMotion.lerpColor(COLOR_LEFT_SUG_BG, TvTheme.FOCUS, p))
                    lBg.setStroke(
                        chipStrokePx,
                        FocusMotion.lerpColor(COLOR_LEFT_SUG_BORDER, Color.TRANSPARENT, p),
                    )
                    lChip.setTextColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.TEXT_PRIMARY,
                            GlobalSearchScreen.TEXT_ON_LIGHT,
                            p,
                        ),
                    )
                }
            lChip.setOnFocusChangeListener { _, focused ->
                if (focused) {
                    host.lastLeftFocusTag = chipTag
                    scroll.post {
                        val s = host.tvLeftSuggestionScroll ?: return@post
                        if (lChip.parent == null) return@post
                        val sw = s.width
                        if (sw > 0) {
                            val tx = max(0, lChip.left - (sw - lChip.width) / 2)
                            s.smoothScrollTo(tx, 0)
                        }
                    }
                }
                lChipSpring.setFocused(focused)
            }
            lChip.setOnKeyListener { _, keyCode, event ->
                if (isLastLeftSug &&
                    keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                    event.action == KeyEvent.ACTION_DOWN
                ) {
                    return@setOnKeyListener host.focusRightFromLeft()
                }
                host.physicalKey(keyCode, event)
            }
            val lLp = LinearLayout.LayoutParams(-2, chipH)
            lLp.rightMargin = dp(a, 6)
            container.addView(lChip, lLp)
            if (firstChip == null) firstChip = lChip
        }
        scroll.scrollTo(0, 0)
        scroll.visibility = View.VISIBLE
        if (hadFocus && firstChip != null) {
            firstChip.requestFocus()
        }
    }

    @JvmStatic
    fun populateTvDefaultLeftSuggestions(host: GlobalSearchScreen) {
        if (host.tvReservedSuggestZone == null || host.tvLeftSuggestions == null) {
            return
        }
        if (host.a.privateMode || host.imeDraft.composing()) {
            renderTvLeftSuggestionGuide(
                host,
                if (host.imeDraft.composing()) "输入法组词中，确认后联想…" else "输入首字母实时联想片名…",
            )
            return
        }
        val defaults = collectTvDefaultLeftSuggestions(host)
        if (defaults.isEmpty()) {
            renderTvLeftSuggestionGuide(host, "输入首字母实时联想片名…")
        } else {
            renderTvLeftSuggestionPills(host, defaults, host.suggestionSerial, false)
        }
    }

    @JvmStatic
    fun cancelSuggestions(host: GlobalSearchScreen) {
        host.suggestionSerial++
        host.suggestedQuery = null
        KinoSearchAggregator.cancelSuggestions()
        host.titleSuggestions?.removeAllViews()
        host.suggestionScroll?.visibility = View.GONE
        if (host.tvReservedSuggestZone != null) {
            host.tvLeftSuggestionScroll?.visibility = View.VISIBLE
        }
    }

    @JvmStatic
    fun updateTitleSuggestions(host: GlobalSearchScreen) {
        val a = host.a
        val keyboard = host.keyboard ?: return
        if (host.suggestionScroll == null || !host.current()) return
        if (a.privateMode || host.imeDraft.composing()) {
            cancelSuggestions(host)
            if (a.isTvDevice() && host.tvReservedSuggestZone != null) {
                populateTvDefaultLeftSuggestions(host)
            }
            return
        }
        val rawQuery = keyboard.query()
        val query = if (TvSearchMatcher.isBlankQuery(rawQuery)) "" else rawQuery.trim()
        if (query == host.suggestedQuery) {
            val leftSuggestions = host.tvLeftSuggestions
            if (query.isEmpty() &&
                a.isTvDevice() &&
                host.tvReservedSuggestZone != null &&
                leftSuggestions != null &&
                leftSuggestions.childCount == 0
            ) {
                populateTvDefaultLeftSuggestions(host)
            }
            return
        }
        cancelSuggestions(host)
        host.predictedTitle = ""
        host.predictedFor = ""
        host.suggestedQuery = query
        if (query.isEmpty()) {
            if (a.isTvDevice() && host.tvReservedSuggestZone != null) {
                populateTvDefaultLeftSuggestions(host)
            }
            return
        }
        val ticket = host.suggestionSerial
        val pinyinInput = a.isTvDevice() && keyboard.composition().isNotEmpty()
        KinoSearchAggregator.launchSuggestion(
            Callable {
                if (a.phonetic == null) {
                    try {
                        a.phoneticReady.await(8, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return@Callable emptyList()
                    }
                }
                if (Thread.currentThread().isInterrupted) return@Callable emptyList()
                val index = a.phonetic
                val localList = index?.suggestTitles(query, 8, pinyinInput) ?: emptyList()
                val merged = LinkedHashSet<String>(localList)
                if (merged.size < 8 && !Thread.currentThread().isInterrupted) {
                    val online = KinoSearchSuggestClient.fetch(a, query, 8)
                    for (item in online) {
                        if (merged.size >= 8) break
                        merged.add(item)
                    }
                }
                ArrayList(merged)
            },
        ) { values ->
            if (!host.acceptsTitleSuggestions(ticket, query)) return@launchSuggestion
            val cbKeyboard = host.keyboard
            if (a.isTvDevice() && cbKeyboard != null && cbKeyboard.composition().isNotEmpty()) {
                host.predictedFor = query
                host.predictedTitle = if (values.isEmpty()) "" else values[0]
                host.scheduleSearch()
            }
            val titleSuggestions = host.titleSuggestions ?: return@launchSuggestion
            val suggestionScroll = host.suggestionScroll ?: return@launchSuggestion
            titleSuggestions.removeAllViews()
            if (values.isEmpty()) {
                suggestionScroll.visibility = View.GONE
                if (a.isTvDevice() && host.tvReservedSuggestZone != null) {
                    renderTvLeftSuggestionGuide(host, "继续输入可实时联想片名…")
                }
                return@launchSuggestion
            }
            if (a.isTvDevice() &&
                host.tvLeftSuggestions != null &&
                host.tvLeftSuggestionScroll != null
            ) {
                renderTvLeftSuggestionPills(host, values, ticket, true)
            }
            val label = a.text("片名补全", 11.5f, GlobalSearchScreen.TEXT_MUTED)
            label.setTypeface(null, Typeface.BOLD)
            label.setPadding(0, 0, dp(a, 8), 0)
            titleSuggestions.addView(label)
            for (sugIdx in values.indices) {
                val title = values[sugIdx]
                val isFirstSuggestion = sugIdx == 0
                val choice = Button(a)
                choice.text = title
                choice.tag = "search-title:$title"
                choice.isAllCaps = false
                choice.includeFontPadding = false
                choice.stateListAnimator = null
                choice.outlineProvider = null
                UiCompat.setDefaultFocusHighlightEnabled(choice, false)
                choice.textSize = 12.5f
                choice.isSingleLine = true
                choice.maxWidth = dp(a, 210)
                choice.ellipsize = TextUtils.TruncateAt.END
                choice.minWidth = 0
                choice.minimumWidth = 0
                choice.minHeight = 0
                choice.minimumHeight = 0
                choice.setPadding(dp(a, 14), 0, dp(a, 14), 0)
                val cBg = GradientDrawable()
                cBg.setColor(GlobalSearchScreen.BG_FILTER)
                cBg.cornerRadius = dp(a, 16).toFloat()
                choice.background = cBg
                choice.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
                choice.isFocusable = true
                choice.isFocusableInTouchMode = true
                choice.setOnClickListener {
                    if (!host.current() ||
                        ticket != host.suggestionSerial ||
                        a.privateMode ||
                        host.imeDraft.composing()
                    ) {
                        return@setOnClickListener
                    }
                    host.imeDraft.clear()
                    host.keyboard?.set(title)
                    host.changed()
                    host.submit(true)
                }
                val cSpring =
                    FocusMotion.bindCustomSpring(a, choice, 1.04f) { p ->
                        cBg.setColor(
                            FocusMotion.lerpColor(
                                GlobalSearchScreen.BG_FILTER,
                                TvTheme.FOCUS,
                                p,
                            ),
                        )
                        choice.setTextColor(
                            FocusMotion.lerpColor(
                                GlobalSearchScreen.TEXT_PRIMARY,
                                GlobalSearchScreen.TEXT_ON_LIGHT,
                                p,
                            ),
                        )
                    }
                choice.setOnFocusChangeListener { _, focused ->
                    if (focused) {
                        val scroll = host.suggestionScroll
                        if (scroll != null) {
                            host.userMovedRightPaneFocus = true
                            scroll.post {
                                val s = host.suggestionScroll ?: return@post
                                if (choice.parent == null) return@post
                                val sw = s.width
                                if (sw > 0) {
                                    val tx = max(0, choice.left - (sw - choice.width) / 2)
                                    s.smoothScrollTo(tx, 0)
                                }
                            }
                        }
                    }
                    cSpring.setFocused(focused)
                }
                if (a.isTvDevice()) {
                    choice.setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        if (isFirstSuggestion && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                            return@setOnKeyListener host.restoreLeftFocus()
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (host.focusSelectedResultsInternal()) return@setOnKeyListener true
                            val recent = host.tvRecentContainer
                            if (recent != null && recent.visibility == View.VISIBLE) {
                                val dCard =
                                    GlobalSearchScreen.findFirstDiscoverCard(recent)
                                        ?: GlobalSearchScreen.findFirstFocusable(recent)
                                if (dCard != null) {
                                    dCard.requestFocus()
                                    return@setOnKeyListener true
                                }
                            }
                            return@setOnKeyListener host.focusActiveFilterPill()
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                            if (host.focusActiveFilterPill()) return@setOnKeyListener true
                            val groupBtn = host.groupScopeBtn
                            if (groupBtn != null && groupBtn.isShown) {
                                groupBtn.requestFocus()
                                return@setOnKeyListener true
                            }
                        }
                        false
                    }
                }
                val size = LinearLayout.LayoutParams(-2, dp(a, 28))
                size.rightMargin = dp(a, 8)
                titleSuggestions.addView(choice, size)
            }
            suggestionScroll.scrollTo(0, 0)
            suggestionScroll.visibility = View.VISIBLE
        }
    }
}
