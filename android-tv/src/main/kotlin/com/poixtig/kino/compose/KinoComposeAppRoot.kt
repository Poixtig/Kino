// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.MainActivity
import com.poixtig.kino.TvDialogFocusCoordinator
import kotlinx.coroutines.delay

/**
 * Unified Jetpack Compose TV application root coordinator & alert modal host.
 *
 * Centralizes Activity-level Compose owner installation, full-screen Compose page mounting,
 * and pure-Compose TV notice/confirmation modals so [MainActivity] remains a thin lifecycle shell.
 */
internal object KinoComposeAppRoot {

    /** Pre-installs the Activity-scoped Lifecycle/SavedState/ViewModel owners for Compose. */
    fun ensureInstalled(activity: MainActivity) {
        try {
            KinoComposeHostBridge.ensureInstalled(activity)
        } catch (_: Throwable) {
        }
    }

    /** Mounts a full-screen Jetpack Compose surface directly onto [MainActivity.root]. */
    fun mountFullScreen(
        activity: MainActivity,
        tag: String,
        content: @Composable () -> Unit,
    ): Boolean {
        val root = activity.root ?: return false
        return try {
            val cv = KinoComposeHostBridge.createComposeView(activity, content)
            cv.tag = tag
            activity.scroll?.visibility = View.GONE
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

    /** Shows a pure Jetpack Compose TV notice modal (replacing legacy AlertDialog/AppDialog). */
    fun showNotice(
        activity: MainActivity,
        title: String = "提示",
        message: String?,
        positiveLabel: String = "知道了",
        onConfirm: (() -> Unit)? = null,
    ): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        return showConfirm(
            activity = activity,
            title = title,
            message = message.orEmpty(),
            positiveLabel = positiveLabel,
            negativeLabel = null,
            onConfirm = onConfirm,
        )
    }

    /** Shows a pure Jetpack Compose TV confirmation modal with 1 or 2 action pills. */
    fun showConfirm(
        activity: MainActivity,
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String?,
        onConfirm: (() -> Unit)? = null,
    ): Dialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val dlg = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(activity) {
            ComposeAlertModalContent(
                title = title,
                message = message,
                positiveLabel = positiveLabel,
                negativeLabel = negativeLabel,
                onConfirm = {
                    dlg.dismiss()
                    onConfirm?.invoke()
                },
                onDismiss = { dlg.dismiss() },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        dlg.window?.let { w ->
            w.decorView.tag = "app-dialog"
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
        dlg.show()
        return dlg
    }
}

@Composable
private fun ComposeAlertModalContent(
    title: String,
    message: String,
    positiveLabel: String,
    negativeLabel: String?,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val primaryFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(50)
        try {
            primaryFocus.requestFocus()
        } catch (_: Throwable) {
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xA6000000))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 560.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF511131A))
                .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(22.dp))
                .padding(horizontal = 26.dp, vertical = 22.dp),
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
                BasicText(
                    text = message,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 14.5.sp,
                        lineHeight = 22.sp,
                    ),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!negativeLabel.isNullOrEmpty()) {
                    TvComposeFilterChip(
                        label = negativeLabel,
                        selected = false,
                        onClick = onDismiss,
                        modifier = Modifier.padding(end = 10.dp),
                    )
                }
                TvComposeFilterChip(
                    label = positiveLabel,
                    selected = true,
                    focusRequester = primaryFocus,
                    onClick = onConfirm,
                )
            }
        }
    }
}
