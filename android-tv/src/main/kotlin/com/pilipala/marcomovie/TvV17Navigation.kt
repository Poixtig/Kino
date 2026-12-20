// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.View

/** Remembers a content tag rather than holding a potentially detached View. */
internal class TvV17Navigation {
    private var returnTag: String? = null

    fun remember(view: View?) {
        val tag = view?.tag
        if (tag is String) returnTag = tag
    }

    fun restore(root: View?, fallback: View?): View? {
        val tag = returnTag
        val target = if (tag == null || root == null) null else root.findViewWithTag<View>(tag)
        return when {
            usable(target) -> target
            usable(fallback) -> fallback
            else -> null
        }
    }

    private fun usable(view: View?): Boolean =
        view != null &&
            view.isAttachedToWindow &&
            view.isShown &&
            view.isFocusable &&
            view.isEnabled
}
