// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.content.DialogInterface
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.DanmuSettingsPanel
import com.poixtig.kino.MainActivity
import com.poixtig.kino.TvDialogFocusCoordinator
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Jetpack Compose TV Danmu Settings Modal replacing [DanmuSettingsPanel] View inflation
 * on Android TV while keeping 100% parity with [DanmuSettingsPanel.DanmuConfig] persistence.
 */
internal object KinoComposeDanmuSettingsModal {

    fun show(
        ma: MainActivity,
        series: String,
        listener: DanmuSettingsPanel.OnConfigChangedListener?,
        afterDismiss: DialogInterface.OnDismissListener?,
    ): Dialog {
        val dlg = Dialog(ma, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val initialCfg = DanmuSettingsPanel.loadConfig(ma, true, series)

        val cv = KinoComposeHostBridge.createComposeView(ma) {
            DanmuSettingsContent(
                activity = ma,
                series = series,
                initialConfig = initialCfg,
                onApply = { nextCfg, toggledEnabled ->
                    if (toggledEnabled) {
                        DanmuSettingsPanel.setEnabled(ma, series, nextCfg.enabled)
                    }
                    DanmuSettingsPanel.saveConfig(ma, nextCfg)
                    listener?.onDanmuConfigChanged(nextCfg)
                },
                onClose = { dlg.dismiss() },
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
        dlg.setOnDismissListener { d ->
            TvDialogFocusCoordinator.release(focusToken)
            afterDismiss?.onDismiss(d)
        }
        focusToken = TvDialogFocusCoordinator.acquire(ma, dlg)
        dlg.show()
        return dlg
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DanmuSettingsContent(
    activity: MainActivity,
    series: String,
    initialConfig: DanmuSettingsPanel.DanmuConfig,
    onApply: (DanmuSettingsPanel.DanmuConfig, Boolean) -> Unit,
    onClose: () -> Unit,
) {
    var cfg by remember { mutableStateOf(initialConfig) }
    var serverUrlsText by remember { mutableStateOf(initialConfig.serverUrls) }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(60)
        try {
            firstFocus.requestFocus()
        } catch (_: Throwable) {
        }
    }

    fun update(toggledEnabled: Boolean = false, mutate: DanmuSettingsPanel.DanmuConfig.Builder.() -> Unit) {
        val next = cfg.toBuilder().apply(mutate).build()
        cfg = next
        onApply(next, toggledEnabled)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xAD000000))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp &&
                    (ev.key == Key.Back || ev.key == Key.Escape)
                ) {
                    onClose()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 660.dp, max = 820.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xF511131A))
                .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(24.dp))
                .padding(horizontal = 28.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        text = "弹幕设置",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = if (series.isNotEmpty()) {
                            "当前剧集独立开关 · 外观与速度全局即时生效"
                        } else {
                            "全局弹幕显示参数 · 修改后即时生效"
                        },
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                        ),
                    )
                }
                TvComposeFilterChip(
                    label = "关闭",
                    selected = false,
                    onClick = onClose,
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DanmuSectionLabel("开关与类型")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TvComposeFilterChip(
                        label = if (cfg.enabled) "弹幕：已开启" else "弹幕：已关闭",
                        selected = cfg.enabled,
                        focusRequester = firstFocus,
                        onClick = { update(toggledEnabled = true) { enabled = !cfg.enabled } },
                    )
                    TvComposeFilterChip(
                        label = "滚动弹幕",
                        selected = cfg.showScroll,
                        onClick = { update { showScroll = !cfg.showScroll } },
                    )
                    TvComposeFilterChip(
                        label = "顶部弹幕",
                        selected = cfg.showTop,
                        onClick = { update { showTop = !cfg.showTop } },
                    )
                    TvComposeFilterChip(
                        label = "底部弹幕",
                        selected = cfg.showBottom,
                        onClick = { update { showBottom = !cfg.showBottom } },
                    )
                }

                DanmuSectionLabel("透明度 · ${(cfg.opacity * 100f).roundToInt()}%")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DanmuSettingsPanel.OPACITY_PRESETS.forEach { preset ->
                        val selected = abs(cfg.opacity - preset) < 0.04f
                        TvComposeFilterChip(
                            label = "${(preset * 100f).roundToInt()}%",
                            selected = selected,
                            onClick = { update { opacity = preset } },
                        )
                    }
                }

                DanmuSectionLabel("显示区域")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DanmuSettingsPanel.AREA_OPTIONS.forEachIndexed { idx, area ->
                        val label = DanmuSettingsPanel.AREA_PRESET_LABELS.getOrElse(idx) { "${(area * 100).roundToInt()}%" }
                        val selected = abs(cfg.displayArea - area) < 0.04f
                        TvComposeFilterChip(
                            label = label,
                            selected = selected,
                            onClick = { update { displayArea = area } },
                        )
                    }
                }

                DanmuSectionLabel("字号与速度")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DanmuSettingsPanel.TV_FONT_PRESETS.forEachIndexed { idx, sz ->
                        val label = "字号 ${DanmuSettingsPanel.FONT_PRESET_LABELS.getOrElse(idx) { "${sz.roundToInt()}" }}"
                        val selected = abs(cfg.fontSizeSp - sz) < 1.5f
                        TvComposeFilterChip(
                            label = label,
                            selected = selected,
                            onClick = { update { fontSizeSp = sz } },
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DanmuSettingsPanel.SPEED_OPTIONS.forEachIndexed { idx, spd ->
                        val label = "速度 ${DanmuSettingsPanel.SPEED_PRESET_LABELS.getOrElse(idx) { "${spd}x" }}"
                        val selected = abs(cfg.speedMultiplier - spd) < 0.08f
                        TvComposeFilterChip(
                            label = label,
                            selected = selected,
                            onClick = { update { speedMultiplier = spd } },
                        )
                    }
                }

                DanmuSectionLabel("最大行数 · ${cfg.maxRows} 行")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DanmuSettingsPanel.TV_ROW_PRESETS.forEach { rows ->
                        TvComposeFilterChip(
                            label = "$rows 行",
                            selected = cfg.maxRows == rows,
                            onClick = { update { maxRows = rows } },
                        )
                    }
                }

                val offsetSec = cfg.timeOffsetMs / 1000.0
                DanmuSectionLabel("时间偏移 · ${if (offsetSec >= 0) "+" else ""}${String.format("%.1fs", offsetSec)}")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(-5000L to "-5s", -1000L to "-1s", 0L to "重置 0s", 1000L to "+1s", 5000L to "+5s").forEach { (delta, lbl) ->
                        TvComposeFilterChip(
                            label = lbl,
                            selected = delta == 0L && cfg.timeOffsetMs == 0L,
                            onClick = {
                                update {
                                    timeOffsetMs = if (delta == 0L) 0L else cfg.timeOffsetMs + delta
                                }
                            },
                        )
                    }
                }

                DanmuSectionLabel("自定义弹幕服务地址（可选，多个地址以逗号或换行分隔）")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x1CFFFFFF))
                            .border(1.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        BasicTextField(
                            value = serverUrlsText,
                            onValueChange = { serverUrlsText = it },
                            singleLine = true,
                            cursorBrush = SolidColor(Color.White),
                            textStyle = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 14.sp,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (serverUrlsText.isEmpty()) {
                            BasicText(
                                text = "留空则仅使用片源自带弹幕与本地弹幕",
                                style = TextStyle(color = KinoComposeTokens.TextMuted, fontSize = 13.5.sp),
                            )
                        }
                    }
                    TvComposeFilterChip(
                        label = "保存地址",
                        selected = true,
                        onClick = {
                            update { serverUrls = serverUrlsText.trim() }
                            activity.toast("已保存弹幕服务配置")
                        },
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun DanmuSectionLabel(text: String) {
    BasicText(
        text = text,
        style = TextStyle(
            color = KinoComposeTokens.TextSecondary,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        ),
    )
}
