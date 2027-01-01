// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoSearchAggregator
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Modular Kotlin controller for the TV search left keyboard dock, pinyin candidate strip,
 * left/top title suggestion pills, and coroutine-backed dictionary prewarm & title lookup.
 * Extracted from GlobalSearchScreen.java in Phase K1.
 */
object KinoSearchKeyboardController {

    private const val COLOR_LEFT_SUG_BG = 0xff1e1e24.toInt()
    private const val COLOR_LEFT_SUG_BORDER = 0x16ffffff
    private const val COLOR_MODE_IDLE = 0x16ffffff
    private const val COLOR_GUIDE_BG = 0x10ffffff
    private const val COLOR_KEY_FOCUS = 0xfff5f5f7.toInt()

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())

    private fun dp(a: MainActivity, v: Float): Int = a.dp(v)

    @JvmStatic
    fun prewarmDictionaryAsync(activity: MainActivity?) {
        if (activity == null || PinyinKeyboardModel.hasWarmSharedDictionary()) return
        KinoSearchAggregator.launchIo(
            Runnable {
                try {
                    if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                        PinyinKeyboardModel.warmSharedDictionary(
                            activity.assets.open("search/pinyin-characters.tsv"),
                        )
                    }
                } catch (_: Throwable) {
                }
            },
        )
    }

    @JvmStatic
    fun modeLabel(host: GlobalSearchScreen, mode: PinyinKeyboardModel.Mode): String {
        return when (mode) {
            PinyinKeyboardModel.Mode.PINYIN -> "拼音"
            PinyinKeyboardModel.Mode.LETTERS -> "字母"
            else -> if (host.a.isTvDevice()) "123" else "数字"
        }
    }

    @JvmStatic
    fun modeButton(
        host: GlobalSearchScreen,
        row: LinearLayout,
        title: String,
        mode: PinyinKeyboardModel.Mode,
        fixedW: Int,
    ) {
        val a = host.a
        val tag = "search-mode:${mode.name}"
        if (a.isTvDevice()) {
            val b = Button(a)
            b.text = title
            b.tag = tag
            b.contentDescription = "键盘类型 $title"
            b.isAllCaps = false
            b.gravity = Gravity.CENTER
            b.includeFontPadding = false
            b.stateListAnimator = null
            b.outlineProvider = null
            b.isSingleLine = true
            b.minWidth = 0
            b.minimumWidth = 0
            b.minHeight = 0
            b.minimumHeight = 0
            b.textSize = 11.5f
            b.setPadding(dp(a, 4), 0, dp(a, 4), 0)
            val bg = GradientDrawable()
            bg.cornerRadius = dp(a, 7).toFloat()
            b.background = bg
            UiCompat.setDefaultFocusHighlightEnabled(b, false)
            b.isFocusable = true
            b.isFocusableInTouchMode = true
            b.setOnClickListener {
                if (!host.current()) return@setOnClickListener
                if (host.imeDraft.composing()) {
                    a.toast("输入法文字尚未确认，请双击输入框继续或取消")
                    return@setOnClickListener
                }
                // Anchor focus before replacing a focused grid key (including pointer activation).
                b.requestFocus()
                host.keyboard?.mode(mode)
                host.candidatePage = 0
                host.rebuildKeys()
                host.changed()
            }
            val modeSpring =
                FocusMotion.bindCustomSpring(a, b, 1.04f) { p ->
                    val selected = host.keyboard?.mode() == mode
                    val baseFill =
                        if (selected) GlobalSearchScreen.BG_KEY_SELECTED else COLOR_MODE_IDLE
                    val baseText =
                        if (selected) GlobalSearchScreen.TEXT_PRIMARY else GlobalSearchScreen.TEXT_MUTED
                    bg.setColor(FocusMotion.lerpColor(baseFill, TvTheme.FOCUS, p))
                    bg.setStroke(0, Color.TRANSPARENT)
                    b.setTextColor(
                        FocusMotion.lerpColor(baseText, GlobalSearchScreen.TEXT_ON_LIGHT, p),
                    )
                }
            b.setOnFocusChangeListener { _, focused ->
                if (focused) host.lastLeftFocusTag = tag
                val selected = host.keyboard?.mode() == mode
                b.isSelected = selected
                b.setTypeface(null, if (selected || focused) Typeface.BOLD else Typeface.NORMAL)
                modeSpring.setFocused(focused)
            }
            b.setOnKeyListener { v, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val step = if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                        val neighbor = row.getChildAt(row.indexOfChild(v) + step)
                        if (neighbor != null && neighbor.isFocusable) {
                            neighbor.requestFocus()
                        }
                    }
                    return@setOnKeyListener true
                }
                host.physicalKey(keyCode, event)
            }
            val metrics = host.tvLeftMetrics
            val modeBtnH =
                if (metrics != null) dp(a, max(22, metrics.kbdModeRowHDp - 2)) else dp(a, 26)
            val lp =
                if (fixedW > 0) {
                    LinearLayout.LayoutParams(fixedW, modeBtnH)
                } else {
                    LinearLayout.LayoutParams(0, modeBtnH, 1f)
                }
            lp.setMargins(dp(a, 3), dp(a, 1), dp(a, 3), dp(a, 1))
            row.addView(b, lp)
            host.modeButtons[mode] = b
            host.modeButtonBgs[mode] = bg
            host.modeButtonSprings[mode] = modeSpring
            styleKeyboardModeButton(host, b, mode, false)
            return
        }
        val b =
            keyButtonFixedWidth(
                host,
                row,
                title,
                tag,
                Runnable {
                    host.keyboard?.mode(mode)
                    host.candidatePage = 0
                    host.rebuildKeys()
                    host.changed()
                },
                1f,
                fixedW,
                false,
            )
        host.modeButtons[mode] = b
    }

    @JvmStatic
    fun styleKeyboardModeButton(
        host: GlobalSearchScreen,
        b: Button?,
        mode: PinyinKeyboardModel.Mode,
        focused: Boolean,
    ) {
        val kb = host.keyboard
        if (b == null || kb == null) return
        val selected = kb.mode() == mode
        b.isSelected = selected
        b.setTypeface(null, if (selected || focused) Typeface.BOLD else Typeface.NORMAL)
        val sh = host.modeButtonSprings[mode]
        if (sh != null) {
            if (sh.focused != focused) sh.setFocused(focused) else sh.refresh()
            return
        }
        val bg = host.modeButtonBgs[mode]
        if (bg != null) {
            bg.setColor(
                when {
                    focused -> TvTheme.FOCUS
                    selected -> GlobalSearchScreen.BG_KEY_SELECTED
                    else -> COLOR_MODE_IDLE
                },
            )
            bg.setStroke(0, Color.TRANSPARENT)
        }
        b.setTextColor(
            when {
                focused -> GlobalSearchScreen.TEXT_ON_LIGHT
                selected -> GlobalSearchScreen.TEXT_PRIMARY
                else -> GlobalSearchScreen.TEXT_MUTED
            },
        )
    }

    @JvmStatic
    fun keyButtonFixedWidth(
        host: GlobalSearchScreen,
        row: LinearLayout,
        label: String,
        tag: String,
        action: Runnable,
        weight: Float,
        fixedW: Int,
        gridKey: Boolean,
    ): Button {
        val a = host.a
        val b = Button(a)
        b.text = label
        b.tag = tag
        b.isAllCaps = false
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
        b.outlineProvider = null
        b.isSingleLine = true
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.textSize = if (tag.startsWith("search-key:")) 16f else 13.5f
        b.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
        b.setPadding(dp(a, 2), 0, dp(a, 2), 0)
        if (Build.VERSION.SDK_INT >= 23) {
            b.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            b.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
        val keyBg = GradientDrawable()
        keyBg.setColor(GlobalSearchScreen.BG_KEY)
        keyBg.cornerRadius = dp(a, 9).toFloat()
        b.background = keyBg
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.setOnClickListener {
            if (!host.current()) return@setOnClickListener
            if ("search-clear" == tag) host.imeDraft.clear()
            if (host.imeDraft.composing()) {
                a.toast("输入法文字尚未确认，请双击输入框继续或取消")
                return@setOnClickListener
            }
            action.run()
        }
        val keySpring =
            FocusMotion.bindCustomSpring(a, b, 1.06f) { p ->
                keyBg.setColor(FocusMotion.lerpColor(GlobalSearchScreen.BG_KEY, COLOR_KEY_FOCUS, p))
                b.setTextColor(
                    FocusMotion.lerpColor(
                        GlobalSearchScreen.TEXT_PRIMARY,
                        GlobalSearchScreen.TEXT_ON_LIGHT,
                        p,
                    ),
                )
            }
        b.setOnFocusChangeListener { _, focus ->
            if (focus) host.lastLeftFocusTag = tag
            keySpring.setFocused(focus)
        }
        b.setOnKeyListener { v, key, event ->
            if (gridKey && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val step = if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                    val neighbor = row.getChildAt(row.indexOfChild(v) + step)
                    if (neighbor != null && neighbor.isFocusable) {
                        neighbor.requestFocus()
                    }
                }
                return@setOnKeyListener true
            }
            host.physicalKey(key, event)
        }

        val metrics = host.tvLeftMetrics
        val keyHeightPx =
            if (a.isTvDevice() && metrics != null) {
                dp(a, metrics.keyHeightDp)
            } else if (a.isTvDevice()) {
                dp(a, 34)
            } else {
                dp(a, 28)
            }
        val keyMarginHPx =
            if (a.isTvDevice() && metrics != null) dp(a, metrics.keyMarginHDp) else dp(a, 2)
        val keyMarginVPx =
            if (a.isTvDevice() && metrics != null) dp(a, metrics.keyMarginVDp) else dp(a, 1.5f)
        val size =
            if (fixedW > 0) {
                LinearLayout.LayoutParams(fixedW, keyHeightPx)
            } else {
                LinearLayout.LayoutParams(0, keyHeightPx, weight)
            }
        size.setMargins(keyMarginHPx, keyMarginVPx, keyMarginHPx, keyMarginVPx)
        row.addView(b, size)
        return b
    }

    @JvmStatic
    fun rebuildKeys(host: GlobalSearchScreen) {
        val a = host.a
        val keysContainer = host.keys ?: return
        val kb = host.keyboard ?: return
        keysContainer.removeAllViews()
        val characters =
            when (kb.mode()) {
                PinyinKeyboardModel.Mode.NUMBERS -> "1234567890-_:.,!?@#&/"
                PinyinKeyboardModel.Mode.LETTERS -> "abcdefghijklmnopqrstuvwxyz"
                else -> "abcdefghijklmnopqrstuvwxyz'"
            }
        val metrics = host.tvLeftMetrics
        val tvGrid = a.isTvDevice() && metrics != null
        val keyHeightPx =
            if (tvGrid && metrics != null) dp(a, metrics.keyHeightDp) else if (a.isTvDevice()) dp(a, 34) else dp(a, 28)
        val keyMarginHPx = if (tvGrid && metrics != null) dp(a, metrics.keyMarginHDp) else dp(a, 2)
        val keyMarginVPx = if (tvGrid && metrics != null) dp(a, metrics.keyMarginVDp) else dp(a, 1.5f)
        val keyColumns = 6
        var totalRows = (characters.length + keyColumns - 1) / keyColumns
        if (tvGrid && metrics != null) totalRows = max(metrics.keyRows, totalRows)
        val fixedKeyW =
            if (!tvGrid && a.isTvDevice() && host.tvLeftInnerWidthPx > 0) {
                max(dp(a, 28), (host.tvLeftInnerWidthPx - dp(a, 4) * keyColumns) / keyColumns)
            } else {
                0
            }
        for (rowIdx in 0 until totalRows) {
            val start = rowIdx * keyColumns
            val row = a.row()
            row.clipChildren = false
            row.clipToPadding = false
            keysContainer.addView(row)
            for (column in 0 until keyColumns) {
                val index = start + column
                if (index >= characters.length) {
                    val blankLp =
                        if (fixedKeyW > 0) {
                            LinearLayout.LayoutParams(fixedKeyW, keyHeightPx)
                        } else {
                            LinearLayout.LayoutParams(0, keyHeightPx, 1f)
                        }
                    blankLp.setMargins(keyMarginHPx, keyMarginVPx, keyMarginHPx, keyMarginVPx)
                    row.addView(View(a), blankLp)
                    continue
                }
                val letter = characters.substring(index, index + 1)
                keyButtonFixedWidth(
                    host,
                    row,
                    letter.uppercase(Locale.ROOT),
                    "search-key:$letter",
                    Runnable {
                        host.keyboard?.input(letter)
                        host.changed()
                    },
                    1f,
                    fixedKeyW,
                    true,
                )
            }
            if (a.isTvDevice()) {
                var prevKey: View? = null
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    if (!child.isFocusable) continue
                    if (child.id == View.NO_ID) child.id = View.generateViewId()
                    if (prevKey != null) {
                        prevKey.nextFocusRightId = child.id
                        child.nextFocusLeftId = prevKey.id
                    }
                    prevKey = child
                }
                if (prevKey != null) {
                    prevKey.nextFocusRightId = View.NO_ID
                }
            }
        }
        for ((mode, btn) in host.modeButtons.entries) {
            if (a.isTvDevice()) {
                btn.text = modeLabel(host, mode)
                styleKeyboardModeButton(host, btn, mode, btn.hasFocus())
            } else {
                btn.text = (if (mode == host.keyboard?.mode()) "● " else "") + modeLabel(host, mode)
            }
        }
    }

    @JvmStatic
    fun syncTvPinyinBarVisibility(host: GlobalSearchScreen) {
        val a = host.a
        val imeMode = host.imeActive || host.imeDraft.composing()
        val composing = !imeMode && host.keyboard?.composition()?.isNotEmpty() == true
        val reserved = host.tvReservedSuggestZone
        if (reserved != null) {
            reserved.visibility = View.VISIBLE
            host.tvLeftSuggestionScroll?.visibility = View.VISIBLE
            host.tvPinyinSlot?.visibility = View.VISIBLE
            host.tvPinyinIdleHint?.visibility = if (imeMode || composing) View.GONE else View.VISIBLE
            val comp = host.composition
            if (comp != null) {
                if (imeMode) {
                    comp.background = null
                    comp.setPadding(dp(a, 2), 0, dp(a, 2), 0)
                    comp.setTextColor(GlobalSearchScreen.TEXT_SECONDARY)
                    comp.setTypeface(null, Typeface.NORMAL)
                    comp.maxWidth = Integer.MAX_VALUE
                    comp.ellipsize = TextUtils.TruncateAt.END
                    comp.visibility = View.VISIBLE
                } else if (composing) {
                    host.tvCompositionBadgeBg?.let { comp.background = it }
                    comp.setPadding(dp(a, 7), dp(a, 2), dp(a, 7), dp(a, 2))
                    comp.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
                    comp.setTypeface(null, Typeface.BOLD)
                    comp.maxWidth = dp(a, 74)
                    comp.ellipsize = TextUtils.TruncateAt.START
                    comp.text = host.keyboard?.composition().orEmpty()
                    comp.visibility = View.VISIBLE
                } else {
                    comp.visibility = View.GONE
                }
            }
            host.candidates?.visibility = if (composing) View.VISIBLE else View.GONE
            return
        }
        val showCand = composing
        val comp = host.composition
        if (comp != null) {
            if (!showCand && !host.imeActive && !host.imeDraft.composing()) {
                comp.text =
                    val activeKb = host.keyboard
                    if (a.privateMode && activeKb != null) {
                        modeLabel(host, activeKb.mode())
                    } else {
                        "候选联想"
                    }
            }
            comp.visibility = if (showCand) View.GONE else View.VISIBLE
        }
        host.candidates?.visibility = if (showCand) View.VISIBLE else View.GONE
    }

    @JvmStatic
    fun renderTvLeftSuggestionGuide(host: GlobalSearchScreen, text: String) =
        KinoSearchSuggestionController.renderTvLeftSuggestionGuide(host, text)

    @JvmStatic
    fun renderTvLeftSuggestionPills(
        host: GlobalSearchScreen,
        titles: List<String>?,
        expectedTicket: Int,
        requireTicketMatch: Boolean,
    ) = KinoSearchSuggestionController.renderTvLeftSuggestionPills(host, titles, expectedTicket, requireTicketMatch)

    @JvmStatic
    fun populateTvDefaultLeftSuggestions(host: GlobalSearchScreen) =
        KinoSearchSuggestionController.populateTvDefaultLeftSuggestions(host)

    @JvmStatic
    fun cancelSuggestions(host: GlobalSearchScreen) =
        KinoSearchSuggestionController.cancelSuggestions(host)

    @JvmStatic
    fun updateTitleSuggestions(host: GlobalSearchScreen) =
        KinoSearchSuggestionController.updateTitleSuggestions(host)

    @JvmStatic
    fun addTvCandidateButton(
        host: GlobalSearchScreen,
        row: LinearLayout,
        label: String,
        tag: String,
        action: Runnable,
        fixedW: Int,
        weight: Float,
        enabled: Boolean,
        rightEdgeToContent: Boolean,
    ): Button {
        val a = host.a
        val b = Button(a)
        b.text = label
        b.tag = tag
        b.isAllCaps = false
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
        b.outlineProvider = null
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.textSize = 12f
        b.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
        b.setPadding(dp(a, 2), 0, dp(a, 2), 0)
        if (Build.VERSION.SDK_INT >= 23) {
            b.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            b.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
        val slotDp = host.tvLeftMetrics?.pinyinSlotHDp ?: 32
        val btnH = dp(a, max(20, slotDp - 6))
        val bg = GradientDrawable()
        bg.setColor(GlobalSearchScreen.BG_KEY)
        bg.cornerRadius = dp(a, 7).toFloat()
        b.background = bg
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isEnabled = enabled
        b.isFocusable = enabled
        b.isFocusableInTouchMode = enabled
        b.isClickable = enabled
        b.alpha = if (enabled) 1f else 0.32f
        b.setOnClickListener {
            if (!host.current() || !b.isEnabled) return@setOnClickListener
            if (host.imeDraft.composing()) {
                a.toast("输入法文字尚未确认，请双击输入框继续或取消")
                return@setOnClickListener
            }
            action.run()
        }
        val candSpring =
            FocusMotion.bindCustomSpring(a, b, 1.04f) { p ->
                bg.setColor(FocusMotion.lerpColor(GlobalSearchScreen.BG_KEY, TvTheme.FOCUS, p))
                b.setTextColor(
                    FocusMotion.lerpColor(
                        GlobalSearchScreen.TEXT_PRIMARY,
                        GlobalSearchScreen.TEXT_ON_LIGHT,
                        p,
                    ),
                )
            }
        b.setOnFocusChangeListener { _, focus ->
            if (focus) host.lastLeftFocusTag = tag
            candSpring.setFocused(focus)
        }
        b.setOnKeyListener { _, keyCode, event ->
            if (rightEdgeToContent &&
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                event.action == KeyEvent.ACTION_DOWN
            ) {
                return@setOnKeyListener host.focusRightFromLeft()
            }
            host.physicalKey(keyCode, event)
        }
        val lp =
            if (fixedW > 0) {
                LinearLayout.LayoutParams(fixedW, btnH)
            } else {
                LinearLayout.LayoutParams(0, btnH, weight)
            }
        lp.setMargins(dp(a, 2), 0, dp(a, 2), 0)
        row.addView(b, lp)
        return b
    }

    @JvmStatic
    fun renderCandidates(host: GlobalSearchScreen) {
        val candRow = host.candidates ?: return
        val kbd = host.keyboard ?: return
        val a = host.a
        val prevFocusedTag = host.focusedTag(candRow)
        candRow.removeAllViews()
        syncTvPinyinBarVisibility(host)
        val values = kbd.candidates()
        if (values.isEmpty()) {
            val hint =
                a.text(
                    if (kbd.composition().isEmpty()) "" else "无匹配字 · 可直接搜索",
                    11f,
                    GlobalSearchScreen.TEXT_MUTED,
                )
            hint.isSingleLine = true
            hint.ellipsize = TextUtils.TruncateAt.END
            hint.includeFontPadding = false
            hint.isFocusable = false
            candRow.addView(hint)
            return
        }
        if (a.isTvDevice() && host.tvReservedSuggestZone != null) {
            val perPage = if (host.tvFontScale > 1.15f) 4 else 5
            val pages = (values.size + perPage - 1) / perPage
            host.candidatePage = max(0, min(host.candidatePage, pages - 1))
            val page = host.candidatePage
            val startIdx = page * perPage
            val endIdx = min(values.size, startIdx + perPage)
            val prevEnabled = page > 0
            val nextEnabled = page < pages - 1
            val navW = dp(a, 20)
            val prevBtn =
                addTvCandidateButton(
                    host,
                    candRow,
                    "‹",
                    "candidate-previous",
                    Runnable {
                        host.candidatePage = max(0, host.candidatePage - 1)
                        renderCandidates(host)
                    },
                    navW,
                    0f,
                    prevEnabled,
                    false,
                )
            var firstCand: Button? = null
            for (i in startIdx until endIdx) {
                val candidate = values[i]
                val isLastVisibleAndNoNext = i == endIdx - 1 && !nextEnabled
                val cb =
                    addTvCandidateButton(
                        host,
                        candRow,
                        candidate.text,
                        "candidate:${candidate.text}",
                        Runnable {
                            kbd.select(candidate)
                            host.changed()
                            val first = a.root?.findViewWithTag<View>("search-key:a")
                            first?.requestFocus()
                        },
                        0,
                        1f,
                        true,
                        isLastVisibleAndNoNext,
                    )
                if (firstCand == null) firstCand = cb
            }
            val nextBtn =
                addTvCandidateButton(
                    host,
                    candRow,
                    "›",
                    "candidate-next",
                    Runnable {
                        host.candidatePage = min(pages - 1, host.candidatePage + 1)
                        renderCandidates(host)
                    },
                    navW,
                    0f,
                    nextEnabled,
                    true,
                )
            if ("candidate-previous" == prevFocusedTag) {
                if (prevBtn.isFocusable) prevBtn.requestFocus() else firstCand?.requestFocus()
            } else if ("candidate-next" == prevFocusedTag) {
                if (nextBtn.isFocusable) nextBtn.requestFocus() else firstCand?.requestFocus()
            }
            return
        }
        val pages = (values.size + 5) / 6
        host.candidatePage = max(0, min(host.candidatePage, pages - 1))
        val page = host.candidatePage
        host.keyButton(
            candRow,
            "‹",
            "candidate-previous",
            Runnable {
                host.candidatePage = max(0, host.candidatePage - 1)
                renderCandidates(host)
            },
            1f,
        ).isEnabled = page > 0
        for (i in page * 6 until min(values.size, page * 6 + 6)) {
            val candidate = values[i]
            host.keyButton(
                candRow,
                candidate.text,
                "candidate:${candidate.text}",
                Runnable {
                    kbd.select(candidate)
                    host.changed()
                    if (a.isTvDevice()) host.submit(false)
                    val first = a.root?.findViewWithTag<View>("search-key:a")
                    first?.requestFocus()
                },
                1f,
            )
        }
        host.keyButton(
            candRow,
            "›",
            "candidate-next",
            Runnable {
                host.candidatePage = min(pages - 1, host.candidatePage + 1)
                renderCandidates(host)
            },
            1f,
        ).isEnabled = page < pages - 1
    }
}
