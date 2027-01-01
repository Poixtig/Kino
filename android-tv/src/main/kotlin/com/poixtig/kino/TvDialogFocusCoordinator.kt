// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import com.poixtig.kino.core.KinoAppHost
import java.lang.ref.WeakReference
import java.util.ArrayDeque
import java.util.WeakHashMap

/**
 * Coordinates TV D-pad focus continuity across nested [Dialog] windows per [KinoAppHost].
 * Captures the triggering control on dialog open, guarantees deterministic initial focus
 * inside the dialog, and restores focus to the exact origin view (or semantic tag) on dismiss
 * without stealing focus from newer dialogs or navigated screens.
 */
internal object TvDialogFocusCoordinator {
    const val RESTORE_NONE: Int = 0
    const val RESTORE_ORIGIN_VIEW: Int = 1
    const val RESTORE_ORIGIN_TAG: Int = 2

    private const val WINDOW_FOCUS_SETTLE_DELAY_MS: Long = 48L

    class Token(
        dialog: Dialog?,
        parentDialog: Dialog?,
        originView: View?,
        originTag: String?,
        @JvmField val originGeneration: Int,
        activity: KinoAppHost? = null,
    ) {
        @JvmField val dialogRef: WeakReference<Dialog?> = WeakReference(dialog)
        @JvmField val parentDialogRef: WeakReference<Dialog>? =
            parentDialog?.let { WeakReference(it) }
        @JvmField val originViewRef: WeakReference<View>? =
            originView?.let { WeakReference(it) }
        @JvmField val activityRef: WeakReference<KinoAppHost>? =
            activity?.let { WeakReference(it) }
        @JvmField val originTag: String = originTag.orEmpty()
        @JvmField var dismissed: Boolean = false

        fun restore(suppressRestore: Boolean = false) {
            onDismiss(activityRef?.get(), dialogRef.get(), this, suppressRestore)
        }
    }

    private val dialogStacks = WeakHashMap<KinoAppHost, ArrayDeque<WeakReference<Dialog>>>()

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
        if (suppressRestore || activityFinishing || newerDialogOnTop) return RESTORE_NONE
        if (hasParentDialog) {
            if (!parentStillShowing) return RESTORE_NONE
        } else if (!sameGeneration) {
            return RESTORE_NONE
        }
        return when {
            originViewRestorable -> RESTORE_ORIGIN_VIEW
            hasOriginTag -> RESTORE_ORIGIN_TAG
            else -> RESTORE_NONE
        }
    }

    @JvmStatic
    fun peekTopShowingDialog(a: KinoAppHost?, exclude: Dialog?): Dialog? {
        if (a == null) return null
        val stack = dialogStacks[a] ?: return null
        if (stack.isEmpty()) return null
        pruneClearedRefs(stack)
        for (ref in stack) {
            val candidate = ref.get()
            if (candidate != null && candidate !== exclude && isDialogShowing(candidate)) {
                return candidate
            }
        }
        return null
    }

    @JvmStatic
    fun captureAndRegister(
        a: KinoAppHost?,
        dialog: Dialog?,
        explicitOrigin: View?,
        fallbackTag: String?,
    ): Token {
        if (a == null || dialog == null) {
            return Token(dialog, null, explicitOrigin, fallbackTag, 0)
        }

        var parentDialog = peekTopShowingDialog(a, dialog)
        var origin = explicitOrigin ?: parentDialog?.let(::currentDialogFocus)
        if (origin == null) {
            origin = currentActivityFocus(a)
            if (origin != null && parentDialog != null) {
                val parentDecor = parentDialog.window?.decorView
                if (parentDecor == null || origin.rootView !== parentDecor) {
                    parentDialog = null
                }
            }
        }

        val resolvedTag = extractViewTag(origin).ifEmpty { fallbackTag?.trim().orEmpty() }
        val stack = dialogStacks.getOrPut(a) { ArrayDeque() }
        removeFromStack(stack, dialog)
        stack.push(WeakReference(dialog))

        return Token(dialog, parentDialog, origin, resolvedTag, a.hostGeneration, a)
    }

    @JvmStatic
    @JvmOverloads
    fun acquire(
        a: KinoAppHost?,
        dialog: Dialog?,
        explicitOrigin: View? = null,
        fallbackTag: String? = null,
    ): Token = captureAndRegister(a, dialog, explicitOrigin, fallbackTag)

    @JvmStatic
    @JvmOverloads
    fun release(token: Token?, suppressRestore: Boolean = false) {
        token?.restore(suppressRestore)
    }

    @JvmStatic
    fun ensureDialogInitialFocus(dialog: Dialog?, preferred: View?) {
        if (dialog == null) return
        val decor = dialog.window?.decorView
        val applyInitialFocus = Runnable {
            if (!isDialogShowing(dialog)) return@Runnable
            if (preferred != null && isRestorableView(preferred)) {
                if (!preferred.hasFocus()) preferred.requestFocus()
                return@Runnable
            }
            if (currentDialogFocus(dialog) != null) return@Runnable
            findFirstFocusable(decor)?.requestFocus()
        }
        if (preferred != null && preferred.isFocusable) {
            preferred.requestFocus()
        }
        decor?.post(applyInitialFocus)
    }

    @JvmStatic
    fun findFirstFocusable(root: View?): View? {
        if (root == null) return null
        val candidates = ArrayList<View>()
        try {
            root.addFocusables(candidates, View.FOCUS_FORWARD)
        } catch (_: Throwable) {
        }
        for (view in candidates) {
            if (view !== root && isVisible(view) && view.isFocusable && isEnabled(view)) {
                return view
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

    @JvmStatic
    fun onDismiss(
        a: KinoAppHost?,
        dialog: Dialog?,
        token: Token?,
        suppressRestore: Boolean,
    ) {
        if (a == null) return
        dialogStacks[a]?.let { removeFromStack(it, dialog) }
        if (token == null || token.dismissed) return
        token.dismissed = true
        if (suppressRestore || isHostFinishing(a)) return

        val parentDialog = token.parentDialogRef?.get()
        val restoreTask = Runnable {
            val topShowing = peekTopShowingDialog(a, dialog)
            val newerOnTop = topShowing != null && topShowing !== parentDialog
            val hasParent = parentDialog != null
            val parentShowing = hasParent && isDialogShowing(parentDialog)
            val originView = token.originViewRef?.get()

            val decision = decideRestoreAction(
                suppressRestore = suppressRestore,
                activityFinishing = isHostFinishing(a),
                newerDialogOnTop = newerOnTop,
                hasParentDialog = hasParent,
                parentStillShowing = parentShowing,
                sameGeneration = a.hostGeneration == token.originGeneration,
                originViewRestorable = isRestorableView(originView),
                hasOriginTag = token.originTag.isNotEmpty(),
            )

            when (decision) {
                RESTORE_ORIGIN_VIEW -> {
                    if (originView != null && !originView.hasFocus()) {
                        originView.requestFocus()
                    }
                }
                RESTORE_ORIGIN_TAG -> {
                    val searchRoot =
                        if (hasParent) parentDialog?.window?.decorView ?: a.hostRootView
                        else a.hostRootView
                    val tagged = searchRoot?.let { a.findVisibleFocusableByTag(it, token.originTag) }
                    if (tagged != null && !tagged.hasFocus()) {
                        tagged.requestFocus()
                    }
                }
            }
        }

        restoreTask.run()
        a.uiHandler.post(restoreTask)
        a.uiHandler.postDelayed(
            {
                if (isHostFinishing(a)) return@postDelayed
                val topShowing = peekTopShowingDialog(a, dialog)
                if (topShowing != null && topShowing !== parentDialog) return@postDelayed
                val activeFocus =
                    if (parentDialog != null && isDialogShowing(parentDialog)) {
                        currentDialogFocus(parentDialog)
                    } else {
                        currentActivityFocus(a)
                    }
                if (activeFocus == null) restoreTask.run()
            },
            WINDOW_FOCUS_SETTLE_DELAY_MS,
        )
    }

    private fun pruneClearedRefs(stack: ArrayDeque<WeakReference<Dialog>>) {
        val it = stack.iterator()
        while (it.hasNext()) {
            if (it.next().get() == null) it.remove()
        }
    }

    private fun removeFromStack(stack: ArrayDeque<WeakReference<Dialog>>, target: Dialog?) {
        val it = stack.iterator()
        while (it.hasNext()) {
            val current = it.next().get()
            if (current == null || current === target) it.remove()
        }
    }

    private fun isDialogShowing(dialog: Dialog?): Boolean =
        try {
            dialog?.isShowing == true
        } catch (_: Throwable) {
            false
        }

    private fun currentDialogFocus(dialog: Dialog?): View? =
        try {
            dialog?.currentFocus
        } catch (_: Throwable) {
            null
        }

    private fun currentActivityFocus(host: KinoAppHost?): View? =
        try {
            host?.asActivity()?.currentFocus
        } catch (_: Throwable) {
            null
        }

    private fun isHostFinishing(host: KinoAppHost?): Boolean =
        try {
            host == null || !host.isHostAlive()
        } catch (_: Throwable) {
            true
        }

    private fun extractViewTag(view: View?): String =
        (view?.tag as? String)?.trim().orEmpty()

    private fun isVisible(view: View?): Boolean {
        if (view == null || view.visibility != View.VISIBLE) return false
        return try {
            view.isShown
        } catch (_: Throwable) {
            true
        }
    }

    private fun isAttached(view: View?): Boolean {
        if (view == null) return false
        return try {
            view.isAttachedToWindow
        } catch (_: Throwable) {
            true
        }
    }

    private fun isEnabled(view: View?): Boolean {
        if (view == null) return false
        return try {
            view.isEnabled
        } catch (_: Throwable) {
            true
        }
    }

    private fun isRestorableView(view: View?): Boolean =
        view != null && isAttached(view) && isVisible(view) && view.isFocusable && isEnabled(view)

    @JvmStatic
    fun safeShow(dialog: Dialog?): Boolean {
        if (dialog == null) return false
        return try {
            dialog.show()
            true
        } catch (t: Throwable) {
            AppLog.w("TvDialog", "Dialog.show failed safely", t)
            false
        }
    }

    @JvmStatic
    fun safeDismiss(dialog: android.content.DialogInterface?) {
        if (dialog is Dialog) {
            safeDismiss(dialog)
        } else {
            try {
                dialog?.dismiss()
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun safeDismiss(dialog: Dialog?) {
        if (dialog == null) return
        try {
            if (dialog.isShowing) {
                dialog.dismiss()
            }
        } catch (t: Throwable) {
            AppLog.w("TvDialog", "Dialog.dismiss failed safely", t)
        }
    }
}
