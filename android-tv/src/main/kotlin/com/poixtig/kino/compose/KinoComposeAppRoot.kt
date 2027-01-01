// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import java.util.WeakHashMap
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Unified Jetpack Compose TV application root coordinator, same-window overlay host,
 * and deterministic DPAD alert modal host.
 *
 * Centralizes Activity-level Compose owner installation, full-screen Compose page mounting,
 * zero-window-switch same-window overlays, and pure-Compose TV notice/confirmation modals.
 */
internal object KinoComposeAppRoot {

    private class ActiveOverlay(
        val view: View,
        val onDispatchKey: ((KeyEvent) -> Boolean)?,
        val onDismiss: (() -> Unit)?,
    )

    private val activeOverlays = WeakHashMap<KinoAppHost, ActiveOverlay>()

    /** Pre-installs the Activity-scoped Lifecycle/SavedState/ViewModel owners for Compose. */
    fun ensureInstalled(activity: KinoAppHost) {
        try {
            KinoComposeHostBridge.ensureInstalled(activity.asActivity())
        } catch (_: Throwable) {
        }
    }

    /** Mounts a full-screen Jetpack Compose surface directly onto [KinoAppHost.hostRootView]. */
    fun mountFullScreen(
        activity: KinoAppHost,
        tag: String,
        content: @Composable () -> Unit,
    ): Boolean {
        val root = activity.hostRootView ?: return false
        return try {
            val cv = KinoComposeHostBridge.createComposeView(activity.asActivity(), content)
            cv.tag = tag
            activity.hostScrollView?.visibility = View.GONE
            root.removeAllViews()
            root.addView(
                cv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Mounts a same-window Compose overlay directly on `android.R.id.content` without creating
     * a separate Android [Dialog] window — avoiding `onWindowFocusChanged` loss on Android TV.
     */
    fun showInWindowOverlay(
        activity: KinoAppHost,
        tag: String = "kino-compose-overlay",
        onDispatchKey: ((KeyEvent) -> Boolean)? = null,
        onDismiss: (() -> Unit)? = null,
        content: @Composable () -> Unit,
    ): Boolean {
        if (!activity.isHostAlive()) return false
        val contentHost = activity.asActivity().window?.decorView?.findViewById<ViewGroup>(android.R.id.content)
            ?: return false
        dismissInWindowOverlay(activity, invokeCallback = false)
        return try {
            val cv = KinoComposeHostBridge.createComposeView(activity.asActivity(), content)
            cv.tag = tag
            cv.isFocusable = true
            cv.isFocusableInTouchMode = false
            contentHost.addView(
                cv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            activeOverlays[activity] = ActiveOverlay(cv, onDispatchKey, onDismiss)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun dismissInWindowOverlay(activity: KinoAppHost, invokeCallback: Boolean = true) {
        val existing = activeOverlays.remove(activity) ?: return
        try {
            (existing.view.parent as? ViewGroup)?.removeView(existing.view)
        } catch (_: Throwable) {
        }
        if (invokeCallback) {
            existing.onDismiss?.invoke()
        }
    }

    fun hasInWindowOverlay(activity: KinoAppHost): Boolean = activeOverlays.containsKey(activity)

    /** Routes Activity-level DPAD/Back keys to any active same-window Compose overlay. */
    fun dispatchOverlayKeyEvent(activity: KinoAppHost, event: KeyEvent?): Boolean {
        if (event == null) return false
        val overlay = activeOverlays[activity] ?: return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    TvFocusSound.onConfirmKey(activity)
                KeyEvent.KEYCODE_BACK ->
                    TvFocusSound.onBackKey(activity)
            }
        }
        val handler = overlay.onDispatchKey
        if (handler != null && handler.invoke(event)) {
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) {
                dismissInWindowOverlay(activity, invokeCallback = true)
            }
            return true
        }
        return true
    }

    /** Shows a pure Jetpack Compose TV notice modal with deterministic DPAD focus. */
    fun showNotice(
        activity: KinoAppHost,
        title: String = "提示",
        message: String?,
        positiveLabel: String = "知道了",
        onConfirm: (() -> Unit)? = null,
    ): Dialog? {
        if (!activity.isHostAlive()) return null
        return showConfirm(
            activity = activity,
            title = title,
            message = message.orEmpty(),
            positiveLabel = positiveLabel,
            negativeLabel = null,
            onConfirm = onConfirm,
        )
    }

    /** Shows a pure Jetpack Compose TV confirmation modal with deterministic native DPAD state. */
    fun showConfirm(
        activity: KinoAppHost,
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String?,
        onConfirm: (() -> Unit)? = null,
    ): Dialog? {
        if (!activity.isHostAlive()) return null
        val hasNegative = !negativeLabel.isNullOrEmpty()
        val btnCount = if (hasNegative) 2 else 1
        val activeBtn = mutableIntStateOf(if (hasNegative) 1 else 0)

        val dlg = TvRemoteDialog(activity.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.diagName = "compose-confirm"
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        fun triggerActive() {
            val isPositive = if (hasNegative) activeBtn.intValue == 1 else true
            TvDialogFocusCoordinator.safeDismiss(dlg)
            if (isPositive) {
                onConfirm?.invoke()
            }
        }

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && btnCount > 1) {
                        activeBtn.intValue = 0
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && btnCount > 1) {
                        activeBtn.intValue = 1
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                    if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0) {
                        triggerActive()
                    }
                    true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP) {
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                    }
                    true
                }
                else -> false
            }
        }

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(activity.asActivity()) {
            ComposeAlertModalContent(
                title = title,
                message = message,
                positiveLabel = positiveLabel,
                negativeLabel = negativeLabel,
                activeBtnIndex = activeBtn.intValue,
                onConfirm = {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    onConfirm?.invoke()
                },
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        KinoComposeHostBridge.bindDialogFocus(activity.asActivity(), dlg, cv)
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
            w.setWindowAnimations(0)
            w.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            w.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
            )
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
        }
        focusToken = TvDialogFocusCoordinator.acquire(activity, dlg)
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }
}

@Composable
private fun ComposeAlertModalContent(
    title: String,
    message: String,
    positiveLabel: String,
    negativeLabel: String?,
    activeBtnIndex: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasNegative = !negativeLabel.isNullOrEmpty()
    val negFocused = hasNegative && activeBtnIndex == 0
    val posFocused = if (hasNegative) activeBtnIndex == 1 else true

    val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).coerceAtLeast(300f).dp
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim)
            .padding(horizontal = 28.dp, vertical = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 580.dp)
                .heightIn(max = maxModalHeight)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 26.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (title.isNotEmpty()) {
                BasicText(
                    text = title,
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            if (message.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                ) {
                    BasicText(
                        text = message,
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 14.5.sp,
                            lineHeight = 22.sp,
                        ),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                negativeLabel?.takeIf { it.isNotBlank() }?.let { negLabel ->
                    DeterministicModalPill(
                        label = negLabel,
                        focused = negFocused,
                        onClick = onDismiss,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                }
                DeterministicModalPill(
                    label = positiveLabel,
                    focused = posFocused,
                    onClick = onConfirm,
                )
            }
        }
    }
}

@Composable
private fun DeterministicModalPill(
    label: String,
    focused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.SurfaceChipRest
    val border = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.SurfaceChipSoft
    val textColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(if (focused) 2.dp else 1.dp, border, RoundedCornerShape(999.dp))
            .tvConfirmKey(onClick = onClick)
            .focusable()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            style = TextStyle(
                color = textColor,
                fontSize = 14.sp,
                fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
            ),
        )
    }
}
