// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.search

import com.poixtig.kino.*

/** Plain-memory IME draft, independent of Android View/Editable and never persisted. */
internal class TvSearchImeState {
    @JvmField var before: PinyinKeyboardModel.Snapshot? = null
    @JvmField var text: String? = null
    @JvmField var start: Int = -1
    @JvmField var end: Int = -1
    @JvmField var selection: Int = 0
    @JvmField var changed: Boolean = false
    @JvmField var contentChanged: Boolean = false

    fun open(keyboard: PinyinKeyboardModel) {
        if (before != null && !composing() && !sameKeyboard(before, keyboard.snapshot())) clear()
        if (before != null) return
        before = keyboard.snapshot()
        val current = keyboard.query()
        text = current
        selection = current.length
    }

    fun composing(): Boolean {
        val cur = text ?: return false
        return start >= 0 && end > start && end <= cur.length
    }

    fun update(value: String, from: Int, to: Int, cursor: Int, keyboard: PinyinKeyboardModel) {
        if (before == null) open(keyboard)
        val nextSelection = cursor.coerceIn(0, value.length)
        val wasComposing = composing()
        if (value != text) contentChanged = true
        if (value != text || start != from || end != to || selection != nextSelection) {
            changed = true
        }
        text = value
        start = from
        end = to
        selection = nextSelection
        if (wasComposing && !composing()) contentChanged = true
        // A composing region belongs to the IME. Never flatten it into a submitted query.
        if (!composing() && contentChanged) keyboard.set(value)
    }

    fun close(keyboard: PinyinKeyboardModel) {
        val snapshot = before ?: return
        // Uncommitted IME text stays as a distinct draft for the next open/return.
        if (composing()) return
        if (!contentChanged) keyboard.restore(snapshot)
        val cur = text
        if (cur != null && selection != cur.length) {
            before = keyboard.snapshot()
            changed = false
            contentChanged = false
        } else {
            clear()
        }
    }

    fun keyboardChanged(keyboard: PinyinKeyboardModel): Boolean =
        !sameKeyboard(before, keyboard.snapshot())

    fun commit(keyboard: PinyinKeyboardModel) {
        text?.let { keyboard.set(it) }
        clear()
    }

    fun clear() {
        before = null
        text = null
        start = -1
        end = -1
        selection = 0
        changed = false
        contentChanged = false
    }

    fun copy(): TvSearchImeState = TvSearchImeState().also { out ->
        out.before = before
        out.text = text
        out.start = start
        out.end = end
        out.selection = selection
        out.changed = changed
        out.contentChanged = contentChanged
    }

    companion object {
        @JvmStatic
        fun sameKeyboard(
            left: PinyinKeyboardModel.Snapshot?,
            right: PinyinKeyboardModel.Snapshot?,
        ): Boolean =
            left != null &&
                right != null &&
                left.mode == right.mode &&
                left.committed == right.committed &&
                left.composition == right.composition
    }
}
