// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.WeakHashMap

/**
 * Centralized TV dialog focus-continuity coordinator.
 *
 * Tracks active nested [Dialog] windows per [MainActivity] so that:
 * 1. Opening any dialog captures the exact triggering view — even when launched from inside a
 *    parent dialog window.
 * 2. Every dialog gets deterministic initial focus on its primary actionable control.
 * 3. Dismissing any dialog via BACK or Close cleanly restores focus to the exact origin view (or
 *    its semantic tag if the host screen re-rendered in place) once window focus returns, without
 *    ever stealing focus from a newly opened child dialog or navigated screen.
 */
internal object TvDialogFocusCoordinator {
    const val RESTORE_NONE: Int = 0
    const val RESTORE_ORIGIN_VIEW: Int = 1
    const val RESTORE_ORIGIN_TAG: Int = 2

    class Token(
        dialog: Dialog?,
        parentDialog: Dialog?,
        originView: View?,
        originTag: String?,
        @JvmField val originGeneration: Int,
        activity: MainActivity? = null,
    ) {
        @JvmField val dialogRef: WeakReference<Dialog?> = WeakReference(dialog)
        @JvmField val parentDialogRef: WeakReference<Dialog>? =
            if (parentDialog == null) null else WeakReference(parentDialog)
        @JvmField val originViewRef: WeakReference<View>? =
            if (originView == null) null else WeakReference(originView)
        @JvmField val activityRef: WeakReference<MainActivity>? =
            if (activity == null) null else WeakReference(activity)
        @JvmField val originTag: String = originTag ?: ""
        @JvmField var dismissed: Boolean = false

        fun restore(suppressRestore: Boolean = false) {
            TvDialogFocusCoordinator.onDismiss(activityRef?.get(), dialogRef.get(), this, suppressRestore)
        }
    }

    private val STACKS = WeakHashMap<MainActivity, ArrayDeque<WeakReference<Dialog>>>()

    /** Pure JVM-testable decision matrix for post-dismiss focus restoration. */
    @JvmStatic
    fun decideRestoreAction(
        suppressRestore: Boolean,
        activityFinishing: Boolean,
        newerDialogOnTop: Boolean,
        hasParentDialog: Boolean,
        parentStillShowing: Boolean,
        sameGeneration: Boolean,
        originViewRestorable: Boolean,
        hasOriginTag: Boolean,
    ): Int {
        if (suppressRestore || activityFinishing || newerDialogOnTop) {
            return RESTORE_NONE
        }
        if (hasParentDialog) {
            if (!parentStillShowing) return RESTORE_NONE
        } else if (!sameGeneration) {
            return RESTORE_NONE
        }
        if (originViewRestorable) return RESTORE_ORIGIN_VIEW
        if (hasOriginTag) return RESTORE_ORIGIN_TAG
        return RESTORE_NONE
    }

    private fun stackFor(a: MainActivity): ArrayDeque<WeakReference<Dialog>> {
        var stack = STACKS[a]
        if (stack == null) {
            stack = ArrayDeque()
            STACKS[a] = stack
        }
        return stack
    }

    private fun pruneStack(stack: ArrayDeque<WeakReference<Dialog>>) {
        val it = stack.iterator()
        while (it.hasNext()) {
            if (it.next().get() == null) it.remove()
        }
    }

    @JvmStatic
    fun peekTopShowingDialog(a: MainActivity?, exclude: Dialog?): Dialog? {
        if (a == null) return null
        val stack = STACKS[a]
        if (stack == null || stack.isEmpty()) return null
        pruneStack(stack)
        for (ref in stack) {
            val d = ref.get()
            if (d != null && d !== exclude && safeIsShowing(d)) {
                return d
            }
        }
        return null
    }

    private fun safeIsShowing(d: Dialog?): Boolean {
        if (d == null) return false
        return try {
            d.isShowing
        } catch (_: Throwable) {
            false
        }
    }

    private fun safeCurrentFocus(d: Dialog?): View? {
        if (d == null) return null
        return try {
            d.currentFocus
        } catch (_: Throwable) {
            null
        }
    }

    private fun safeActivityFocus(a: MainActivity?): View? {
        if (a == null) return null
        return try {
            a.currentFocus
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractStringTag(v: View?): String {
        if (v == null) return ""
        val tag = v.tag
        if (tag is String) {
            val s = tag.trim()
            if (s.isNotEmpty()) return s
        }
        return ""
    }

    /**
     * Captures the active origin focus (checking any currently showing parent dialog first, then
     * [MainActivity.getCurrentFocus]) and pushes [dialog] onto the activity's dialog stack.
     */
    @JvmStatic
    fun captureAndRegister(
        a: MainActivity?,
        dialog: Dialog?,
        explicitOrigin: View?,
        fallbackTag: String?,
    ): Token {
        if (a == null || dialog == null) {
            return Token(dialog, null, explicitOrigin, fallbackTag, 0)
        }
        var parent = peekTopShowingDialog(a, dialog)
        var origin = explicitOrigin
        if (origin == null && parent != null) {
            origin = safeCurrentFocus(parent)
        }
        if (origin == null) {
            origin = safeActivityFocus(a)
            if (origin != null && parent != null) {
                // Origin actually lives in the Activity window, not parent dialog.
                val pw = parent.window
                if (pw == null || origin.rootView !== pw.decorView) {
                    parent = null
                }
            }
        }
        var tag = extractStringTag(origin)
        if (tag.isEmpty() && fallbackTag != null) {
            tag = fallbackTag.trim()
        }
        val stack = stackFor(a)
        pruneStack(stack)
        // Remove stale duplicate entry for the same dialog if re-shown (e.g. cached PickerShell).
        val it = stack.iterator()
        while (it.hasNext()) {
            val existing = it.next().get()
            if (existing == null || existing === dialog) it.remove()
        }
        stack.push(WeakReference(dialog))
        return Token(dialog, parent, origin, tag, a.generation, a)
    }

    @JvmStatic
    @JvmOverloads
    fun acquire(
        a: MainActivity?,
        dialog: Dialog?,
        explicitOrigin: View? = null,
        fallbackTag: String? = null,
    ): Token = captureAndRegister(a, dialog, explicitOrigin, fallbackTag)

    @JvmStatic
    @JvmOverloads
    fun release(token: Token?, suppressRestore: Boolean = false) {
        token?.restore(suppressRestore)
    }

    private fun isViewVisible(v: View?): Boolean {
        if (v == null || v.visibility != View.VISIBLE) return false
        return try {
            v.isShown
        } catch (_: Throwable) {
            true
        }
    }

    private fun isViewAttached(v: View?): Boolean {
        if (v == null) return false
        return try {
            v.isAttachedToWindow
        } catch (_: Throwable) {
            true
        }
    }

    private fun isViewEnabled(v: View?): Boolean {
        if (v == null) return false
        return try {
            v.isEnabled
        } catch (_: Throwable) {
            true
        }
    }

    private fun safeIsFinishing(a: MainActivity?): Boolean {
        if (a == null) return true
        try {
            if (a.isFinishing) return true
        } catch (_: Throwable) {
        }
        return try {
            a.isDestroyed
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Guarantees deterministic TV initial focus inside [dialog] once laid out, falling back to the
     * first visible focusable descendant if [preferred] cannot take focus.
     */
    @JvmStatic
    fun ensureDialogInitialFocus(dialog: Dialog?, preferred: View?) {
        if (dialog == null) return
        val w = dialog.window
        val decor = w?.decorView
        val apply = Runnable {
            if (!safeIsShowing(dialog)) return@Runnable
            if (preferred != null &&
                isViewAttached(preferred) &&
                isViewVisible(preferred) &&
                preferred.isFocusable
            ) {
                if (!preferred.hasFocus()) {
                    preferred.requestFocus()
                }
                return@Runnable
            }
            if (safeCurrentFocus(dialog) != null) return@Runnable
            val fallback = findFirstFocusable(decor)
            fallback?.requestFocus()
        }
        if (preferred != null && preferred.isFocusable) {
            preferred.requestFocus()
        }
        decor?.post(apply)
    }

    @JvmStatic
    fun findFirstFocusable(root: View?): View? {
        if (root == null) return null
        val focusables = ArrayList<View>()
        try {
            root.addFocusables(focusables, View.FOCUS_FORWARD)
        } catch (_: Throwable) {
        }
        for (v in focusables) {
            if (v != null && v !== root && isViewVisible(v) && v.isFocusable && isViewEnabled(v)) {
                return v
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findFirstFocusable(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun isRestorable(v: View?): Boolean =
        v != null && isViewAttached(v) && isViewVisible(v) && v.isFocusable && isViewEnabled(v)

    /**
     * Unregisters [dialog] and restores focus cleanly to the captured origin view (or its semantic
     * tag) once the underlying parent dialog or activity window regains focus.
     */
    @JvmStatic
    fun onDismiss(
        a: MainActivity?,
        dialog: Dialog?,
        token: Token?,
        suppressRestore: Boolean,
    ) {
        if (a == null) return
        val stack = STACKS[a]
        if (stack != null) {
            val it = stack.iterator()
            while (it.hasNext()) {
                val existing = it.next().get()
                if (existing == null || existing === dialog) it.remove()
            }
        }
        if (token == null || token.dismissed) return
        token.dismissed = true
        if (suppressRestore || safeIsFinishing(a)) return

        val parentDialog = token.parentDialogRef?.get()
        val restorePass = Runnable {
            val finishing = safeIsFinishing(a)
            val topShowing = peekTopShowingDialog(a, dialog)
            val newerDialogOnTop = topShowing != null && topShowing !== parentDialog
            val hasParent = parentDialog != null
            val parentShowing = hasParent && safeIsShowing(parentDialog)
            val sameGen = a.generation == token.originGeneration
            val originView = token.originViewRef?.get()
            val action =
                decideRestoreAction(
                    suppressRestore,
                    finishing,
                    newerDialogOnTop,
                    hasParent,
                    parentShowing,
                    sameGen,
                    isRestorable(originView),
                    token.originTag.isNotEmpty(),
                )
            if (action == RESTORE_ORIGIN_VIEW && originView != null) {
                if (!originView.hasFocus()) {
                    originView.requestFocus()
                }
            } else if (action == RESTORE_ORIGIN_TAG) {
                val searchRoot: View? =
                    if (hasParent && parentDialog?.window != null) {
                        parentDialog.window?.decorView
                    } else {
                        a.root
                    }
                if (searchRoot != null) {
                    val tagged =
                        MainActivity.findVisibleFocusableByTag(searchRoot, token.originTag)
                    if (tagged != null && !tagged.hasFocus()) {
                        tagged.requestFocus()
                    }
                }
            }
        }

        // Attempt an immediate restore AND a post-frame restore after WindowManager finishes
        // transferring window focus back from the dismissed Dialog window (Android 9 TV guard).
        restorePass.run()
        if (a.ui != null) {
            a.ui.post(restorePass)
            a.ui.postDelayed(
                {
                    if (safeIsFinishing(a)) return@postDelayed
                    val topShowing = peekTopShowingDialog(a, dialog)
                    if (topShowing != null && topShowing !== parentDialog) return@postDelayed
                    val cur =
                        if (parentDialog != null && safeIsShowing(parentDialog)) {
                            safeCurrentFocus(parentDialog)
                        } else {
                            safeActivityFocus(a)
                        }
                    if (cur == null) {
                        restorePass.run()
                    }
                },
                48L,
            )
        }
    }
}
