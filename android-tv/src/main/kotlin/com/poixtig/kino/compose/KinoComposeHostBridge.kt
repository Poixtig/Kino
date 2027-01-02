// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import com.poixtig.kino.core.KinoAppHost
import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import java.util.WeakHashMap

/**
 * Lightweight bridge allowing Jetpack Compose [ComposeView] screens to run cleanly inside a plain
 * [android.app.Activity] (such as a [com.poixtig.kino.core.KinoAppHost]) without altering its
 * inheritance hierarchy or disrupting legacy TV D-pad window focus.
 *
 * Installs a single Activity-scoped [LifecycleOwner], [SavedStateRegistryOwner], and
 * [ViewModelStoreOwner] directly on [Activity.getWindow]'s `decorView` (and `android.R.id.content`)
 * BEFORE any [ComposeView] attaches to the window, so Compose's `WindowRecomposer` always resolves
 * a live, already-restored owner on cold start. Lifecycle transitions are synced with
 * [Application.ActivityLifecycleCallbacks] so backgrounding pauses recomposition and finishing the
 * Activity destroys the owner with zero leaks.
 */
internal object KinoComposeHostBridge {
    private val activityOwners = WeakHashMap<Activity, ActivityComposeOwner>()

    private class ActivityComposeOwner :
        LifecycleOwner,
        SavedStateRegistryOwner,
        ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val savedStateController = SavedStateRegistryController.create(this)
        override val viewModelStore: ViewModelStore = ViewModelStore()

        override val lifecycle: Lifecycle
            get() = registry

        override val savedStateRegistry: SavedStateRegistry
            get() = savedStateController.savedStateRegistry

        private var initialized = false
        private var destroyed = false

        fun isDestroyed(): Boolean = destroyed

        fun ensureResumed() {
            if (destroyed) return
            if (!initialized) {
                savedStateController.performAttach()
                savedStateController.performRestore(Bundle())
                registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
                initialized = true
            }
            if (!registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
            if (!registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun onStarted() {
            if (destroyed || !initialized) return
            if (!registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
        }

        fun onResumed() {
            if (destroyed || !initialized) return
            if (!registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            }
            if (!registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
        }

        fun onPaused() {
            if (destroyed || !initialized) return
            if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
        }

        fun onStopped() {
            if (destroyed || !initialized) return
            if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            }
        }

        fun onDestroyed() {
            if (destroyed) return
            destroyed = true
            if (initialized) {
                if (registry.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                }
                if (registry.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                }
                if (registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
                    registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                }
            }
            viewModelStore.clear()
        }
    }

    private fun attachOwnersToView(view: View?, owner: ActivityComposeOwner) {
        if (view == null) return
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setViewTreeViewModelStoreOwner(owner)
    }

    private fun ensureActivityOwner(activity: Activity): ActivityComposeOwner {
        val existing = activityOwners[activity]
        val owner = if (existing != null && !existing.isDestroyed()) {
            existing
        } else {
            ActivityComposeOwner().also { created ->
                activityOwners[activity] = created
                created.ensureResumed()
                val app = activity.application
                if (app != null) {
                    val cb = object : Application.ActivityLifecycleCallbacks {
                        override fun onActivityCreated(act: Activity, savedInstanceState: Bundle?) = Unit
                        override fun onActivityStarted(act: Activity) {
                            if (act === activity) created.onStarted()
                        }

                        override fun onActivityResumed(act: Activity) {
                            if (act === activity) created.onResumed()
                        }

                        override fun onActivityPaused(act: Activity) {
                            if (act === activity) created.onPaused()
                        }

                        override fun onActivityStopped(act: Activity) {
                            if (act === activity) created.onStopped()
                        }

                        override fun onActivitySaveInstanceState(act: Activity, outState: Bundle) = Unit

                        override fun onActivityDestroyed(act: Activity) {
                            if (act === activity) {
                                created.onDestroyed()
                                activityOwners.remove(activity)
                                app.unregisterActivityLifecycleCallbacks(this)
                            }
                        }
                    }
                    app.registerActivityLifecycleCallbacks(cb)
                }
            }
        }

        val decor = activity.window?.decorView
        attachOwnersToView(decor, owner)
        attachOwnersToView(decor?.findViewById(android.R.id.content), owner)
        return owner
    }
    fun ensureInstalled(activity: Activity) {
        ensureActivityOwner(activity)
    }
    fun attachToDialog(activity: Activity, dialog: android.app.Dialog, composeView: ComposeView) {
        val owner = ensureActivityOwner(activity)
        attachOwnersToView(dialog.window?.decorView, owner)
        attachOwnersToView(composeView, owner)
    }

    /**
     * SSOT Dialog-Compose focus binder (matching the proven Playback Tool Modal contract):
     * hands Android View focus directly to the inner AndroidComposeView (`getChildAt(0)`) on
     * attach, show, and window-focus-gain so D-Pad focus lands on Press 0 without stalling on the
     * outer ComposeView wrapper.
     */
    fun bindDialogFocus(activity: Activity, dialog: android.app.Dialog, composeView: ComposeView) {
        composeView.isFocusable = false
        composeView.isFocusableInTouchMode = false
        composeView.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        attachToDialog(activity, dialog, composeView)
        fun requestInnerFocus() {
            if (!dialog.isShowing) return
            composeView.post {
                if (dialog.isShowing) {
                    val inner = composeView.getChildAt(0)
                    if (inner != null && !inner.hasFocus()) {
                        inner.requestFocus()
                    }
                }
            }
        }
        val tvDlg = dialog as? com.poixtig.kino.TvRemoteDialog
        if (tvDlg != null) {
            val prev = tvDlg.onWindowFocusGained
            tvDlg.onWindowFocusGained = {
                prev?.invoke()
                requestInnerFocus()
            }
        }
        composeView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                requestInnerFocus()
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        })
    }
    fun createComposeView(
        host: KinoAppHost,
        content: @Composable () -> Unit,
    ): ComposeView = createComposeView(host.asActivity(), content)

    fun createComposeView(
        activity: Activity,
        content: @Composable () -> Unit,
    ): ComposeView {
        val owner = ensureActivityOwner(activity)
        return ComposeView(activity).apply {
            tag = "kino-compose-view"
            isFocusable = true
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            attachOwnersToView(this, owner)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                KinoEnsureTvKeyboardModeOnWindowFocus()
                content()
            }
        }
    }
}
