// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import kotlin.math.max

/**
 * Search EditText (with guarded IME InputConnectionWrapper and DPAD key routing) and keyboard
 * exact/fuzzy match-mode toggle extracted from [GlobalSearchScreen].
 */
internal object GlobalSearchInputSupport {
    @JvmStatic
    fun createSearchEditText(g: GlobalSearchScreen, tvStyle: Boolean): EditText {
        val a = g.a
        val field = object : EditText(a, null, 0) {
            override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
                val base = super.onCreateInputConnection(info) ?: return null
                val owner = this
                return object : InputConnectionWrapper(base, false) {
                    private fun edit(change: () -> Boolean): Boolean {
                        if (!g.current() || !g.imeActive || g.input !== owner) return false
                        g.imeConnectionDepth++
                        return try {
                            change()
                        } finally {
                            g.imeConnectionDepth--
                            g.captureImeUpdate()
                        }
                    }

                    override fun setComposingText(text: CharSequence?, cursor: Int): Boolean =
                        edit { super.setComposingText(text, cursor) }

                    override fun setComposingRegion(start: Int, end: Int): Boolean =
                        edit { super.setComposingRegion(start, end) }

                    override fun commitText(text: CharSequence?, cursor: Int): Boolean =
                        edit { super.commitText(text, cursor) }

                    override fun finishComposingText(): Boolean =
                        edit { super.finishComposingText() }

                    override fun setSelection(start: Int, end: Int): Boolean =
                        edit { super.setSelection(start, end) }

                    override fun deleteSurroundingText(before: Int, after: Int): Boolean =
                        edit { super.deleteSurroundingText(before, after) }
                }
            }

            override fun onKeyPreIme(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode == KeyEvent.KEYCODE_BACK && g.imeActive) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        g.finishSystemIme(false)
                        g.hideSystemIme()
                        isCursorVisible = false
                        showSoftInputOnFocus = false
                    }
                    return true
                }
                return super.onKeyPreIme(keyCode, event)
            }

            override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
                val leftScroll = g.tvLeftSuggestionScroll
                val leftSuggestions = g.tvLeftSuggestions
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                    !g.imeActive &&
                    leftScroll != null &&
                    leftScroll.isShown &&
                    leftSuggestions != null &&
                    leftSuggestions.childCount > 0 &&
                    leftSuggestions.getChildAt(0)?.requestFocus() == true
                ) {
                    return true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    if (event.repeatCount == 0) {
                        performClick()
                    }
                    return true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    (!g.imeActive &&
                        (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))
                ) {
                    return false
                }
                return super.onKeyDown(keyCode, event)
            }

            override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    return true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    (!g.imeActive &&
                        (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))
                ) {
                    return false
                }
                return super.onKeyUp(keyCode, event)
            }
        }
        field.textSize = if (tvStyle) 14.5f else 18f
        field.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
        field.setHintTextColor(GlobalSearchScreen.TEXT_MUTED)
        field.hint = if (tvStyle) "输入片名 · 双击输入法" else "输入片名…（双击调出输入法）"
        field.gravity = Gravity.CENTER_VERTICAL
        field.includeFontPadding = false
        field.tag = "primary"
        field.contentDescription = "搜索内容"
        field.isSingleLine = true
        field.inputType = InputType.TYPE_CLASS_TEXT
        field.imeOptions = EditorInfo.IME_ACTION_SEARCH
        field.showSoftInputOnFocus = false
        field.isCursorVisible = false
        field.ellipsize = if (tvStyle) TextUtils.TruncateAt.END else TextUtils.TruncateAt.START
        field.setPadding(
            if (tvStyle) a.dp(2f) else a.dp(12f),
            if (tvStyle) 0 else a.dp(6f),
            if (tvStyle) a.dp(2f) else a.dp(10f),
            if (tvStyle) 0 else a.dp(6f)
        )
        field.background = if (tvStyle) null else a.bg(0xff29292e.toInt(), 10f)
        UiCompat.setDefaultFocusHighlightEnabled(field, false)
        field.isFocusable = true
        field.isFocusableInTouchMode = true
        field.isClickable = true
        val capsuleFocusStrokePx = max(2, a.dp(1.8f))
        val capsule = g.tvInputCapsule
        if (tvStyle && capsule != null) {
            g.tvInputCapsuleSpring = FocusMotion.bindCustomSpring(
                a,
                capsule,
                1.022f
            ) { p ->
                val bg = g.tvInputCapsuleBg
                if (bg != null) {
                    bg.setColor(
                        FocusMotion.lerpColor(
                            GlobalSearchScreen.BG_FIELD,
                            GlobalSearchScreen.BG_FIELD_FOCUS,
                            p
                        )
                    )
                    bg.setStroke(
                        if (p > 0.25f) capsuleFocusStrokePx else 0,
                        FocusMotion.lerpColor(Color.TRANSPARENT, TvTheme.FOCUS, p)
                    )
                }
                g.tvSearchGlyphFocusProgress = p
                g.tvSearchGlyph?.invalidate()
            }
        }
        field.setOnFocusChangeListener { _, f ->
            if (f) g.lastLeftFocusTag = "primary"
            if (!f && g.imeActive) {
                g.finishSystemIme(false)
                field.isCursorVisible = false
                field.showSoftInputOnFocus = false
                g.hideSystemIme()
            }
            if (tvStyle) {
                val spring = g.tvInputCapsuleSpring
                if (spring != null) {
                    spring.setFocused(f)
                } else {
                    val bg = g.tvInputCapsuleBg
                    if (bg != null) {
                        bg.setColor(
                            if (f) GlobalSearchScreen.BG_FIELD_FOCUS
                            else GlobalSearchScreen.BG_FIELD
                        )
                        bg.setStroke(
                            if (f) capsuleFocusStrokePx else 0,
                            if (f) TvTheme.FOCUS else Color.TRANSPARENT
                        )
                    }
                    g.tvSearchGlyph?.invalidate()
                }
            } else {
                FocusMotion.style(
                    a,
                    field,
                    f,
                    0xff29292e.toInt(),
                    0xff35353e.toInt(),
                    10,
                    0xfff5f5f7.toInt(),
                    0xfff5f5f7.toInt(),
                    true,
                    1.01f
                )
            }
        }
        field.setOnClickListener { g.handleInputClick() }
        field.setOnEditorActionListener { _, _, _ ->
            g.finishSystemIme(true)
            g.hideSystemIme()
            g.submit()
            true
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!g.current() || g.syncingInput || g.keyboard == null) return
                g.syncSearchInputEllipsize()
                if (g.imeActive) {
                    if (g.imeConnectionDepth == 0) {
                        g.pendingImeRead?.let { a.ui.removeCallbacks(it) }
                        val readTask = Runnable {
                            g.pendingImeRead = null
                            g.captureImeUpdate()
                        }
                        g.pendingImeRead = readTask
                        a.ui.post(readTask)
                    }
                    return
                } else {
                    g.imeDraft.clear()
                    g.keyboard?.set(s?.toString() ?: "")
                }
                g.updateAfterImeInput()
            }
        })
        field.setOnKeyListener { _, key, event -> g.physicalKey(key, event) }
        if (tvStyle && Build.VERSION.SDK_INT >= 21) {
            field.showSoftInputOnFocus = false
        }
        return field
    }

    @JvmStatic
    fun createKeyboardMatchModeToggle(g: GlobalSearchScreen, row: LinearLayout): Button {
        val a = g.a
        val b = Button(a)
        b.text = if (g.exactMatchMode) "精确搜索" else "模糊搜索"
        b.tag = "search-match-mode"
        b.contentDescription = "切换精确搜索或模糊搜索"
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
        b.setPadding(a.dp(4f), 0, a.dp(4f), 0)
        val bg = GradientDrawable()
        bg.cornerRadius = a.dp(7f).toFloat()
        b.background = bg
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.setOnClickListener {
            if (!g.current()) return@setOnClickListener
            b.requestFocus()
            g.setExactMatchMode(!g.exactMatchMode)
        }
        b.setOnFocusChangeListener { _, focused ->
            if (focused) g.lastLeftFocusTag = "search-match-mode"
            g.matchModeToggleSpring?.setFocused(focused)
        }
        b.setOnKeyListener { v, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val idx = row.indexOfChild(v)
                    if (idx > 0) {
                        val prev = row.getChildAt(idx - 1)
                        if (prev != null && prev.isFocusable) prev.requestFocus()
                    }
                }
                return@setOnKeyListener true
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    g.focusRightFromLeft()
                }
                return@setOnKeyListener true
            }
            g.physicalKey(keyCode, event)
        }
        val strokePx = max(1, a.dp(1.2f))
        g.matchModeToggleBg = bg
        g.matchModeToggleSpring = FocusMotion.bindCustomSpring(
            a,
            b,
            1.04f
        ) { p ->
            val exact = g.exactMatchMode
            val baseFill = if (exact) GlobalSearchScreen.BG_FILTER_SELECTED else 0x1effffff
            val baseStroke = if (exact) GlobalSearchScreen.BORDER_FILTER_SELECTED else 0x26ffffff
            val baseText = if (exact) GlobalSearchScreen.TEXT_PRIMARY else 0xffd8d8e0.toInt()
            bg.setColor(FocusMotion.lerpColor(baseFill, TvTheme.FOCUS, p))
            bg.setStroke(strokePx, FocusMotion.lerpColor(baseStroke, Color.TRANSPARENT, p))
            b.setTextColor(FocusMotion.lerpColor(baseText, GlobalSearchScreen.TEXT_ON_LIGHT, p))
            b.setTypeface(null, if (exact || p > 0.35f) Typeface.BOLD else Typeface.NORMAL)
        }
        return b
    }
}
