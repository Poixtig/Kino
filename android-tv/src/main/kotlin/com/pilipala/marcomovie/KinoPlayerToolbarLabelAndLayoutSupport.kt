// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.TvPlayerToolbarOrder.TooltipPlacement
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal object KinoPlayerToolbarLabelAndLayoutSupport {
    @JvmStatic
    fun moveItem(order: MutableList<String>?, fromIndex: Int, delta: Int): Boolean {
        if (order.isNullOrEmpty() || delta == 0) return false
        if (fromIndex < 0 || fromIndex >= order.size) return false
        val target = fromIndex + delta
        if (target < 0 || target >= order.size) return false
        val item = order.removeAt(fromIndex)
        order.add(target, item)
        return true
    }

    @JvmStatic
    fun settingsLabel(key: String?): String {
        if (key == null) return ""
        return when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> "播放 / 暂停"
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> "下一集 / 下台"
            TvPlayerToolbarOrder.KEY_EPISODES -> "选集 / 频道"
            TvPlayerToolbarOrder.KEY_LINES -> "线路 / 画质"
            TvPlayerToolbarOrder.KEY_DANMAKU -> "弹幕"
            TvPlayerToolbarOrder.KEY_SPEED -> "倍速"
            TvPlayerToolbarOrder.KEY_ASPECT -> "画面比例"
            TvPlayerToolbarOrder.KEY_EPG -> "节目单"
            TvPlayerToolbarOrder.KEY_SUBTITLES -> "字幕"
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> "音轨"
            TvPlayerToolbarOrder.KEY_DECODER -> "解码 / 播放器"
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> "定时关闭（独立按钮）"
            TvPlayerToolbarOrder.KEY_SKIP_INTRO -> "跳过片头（独立按钮）"
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> "跳过片尾（独立按钮）"
            TvPlayerToolbarOrder.KEY_MORE -> "更多"
            else -> key
        }
    }

    @JvmStatic
    fun shortChipLabel(key: String?): String {
        if (key == null) return ""
        return when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> "播放"
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> "下集"
            TvPlayerToolbarOrder.KEY_EPISODES -> "选集"
            TvPlayerToolbarOrder.KEY_LINES -> "线路"
            TvPlayerToolbarOrder.KEY_DANMAKU -> "弹幕"
            TvPlayerToolbarOrder.KEY_SPEED -> "倍速"
            TvPlayerToolbarOrder.KEY_ASPECT -> "比例"
            TvPlayerToolbarOrder.KEY_EPG -> "节目单"
            TvPlayerToolbarOrder.KEY_SUBTITLES -> "字幕"
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> "音轨"
            TvPlayerToolbarOrder.KEY_DECODER -> "解码"
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> "定时"
            TvPlayerToolbarOrder.KEY_SKIP_INTRO -> "片头"
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> "片尾"
            TvPlayerToolbarOrder.KEY_MORE -> "更多"
            else -> key
        }
    }

    @JvmStatic
    fun settingsSummary(savedRaw: String?, modernTv: Boolean): String {
        if (TvPlayerToolbarOrder.isDefaultOrder(savedRaw, modernTv)) {
            return "默认顺序（${TvPlayerToolbarOrder.defaultOrder(modernTv).size} 项）"
        }
        val order = TvPlayerToolbarOrder.resolveOrder(savedRaw, modernTv, false)
        val sb = StringBuilder("已自定义 · ")
        val previewCount = minOf(4, order.size)
        for (i in 0 until previewCount) {
            if (i > 0) sb.append(" / ")
            sb.append(shortChipLabel(order[i]))
        }
        if (order.size > previewCount) {
            sb.append(" …")
        }
        return sb.toString()
    }

    @JvmStatic
    fun tooltipLabel(
        key: String?,
        live: Boolean,
        playing: Boolean,
        speed: Float,
        introSec: Int,
        outroSec: Int,
        engineMode: Int,
    ): String {
        if (key == null) return ""
        return when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> if (playing) "暂停" else "播放"
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> if (live) "下一频道" else "下一集"
            TvPlayerToolbarOrder.KEY_EPISODES -> if (live) "频道列表" else "选集"
            TvPlayerToolbarOrder.KEY_LINES -> if (live) "切换线路" else "线路 / 画质"
            TvPlayerToolbarOrder.KEY_DANMAKU -> "弹幕"
            TvPlayerToolbarOrder.KEY_SPEED ->
                if (abs(speed - 1f) < 0.01f) "倍速" else "倍速 ${formatSpeed(speed)}"
            TvPlayerToolbarOrder.KEY_ASPECT -> "画面比例"
            TvPlayerToolbarOrder.KEY_EPG -> "节目单"
            TvPlayerToolbarOrder.KEY_SUBTITLES -> "字幕"
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> "音轨"
            TvPlayerToolbarOrder.KEY_DECODER -> {
                val eng =
                    when (engineMode) {
                        3 -> "MPV"
                        2 -> "IJK"
                        1 -> "系统"
                        else -> "Exo"
                    }
                "解码 · $eng"
            }
            TvPlayerToolbarOrder.KEY_SKIP_INTRO ->
                if (introSec > 0) "跳过片头 ${formatClockSeconds(introSec)}" else "跳过片头"
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO ->
                if (outroSec > 0) "跳过片尾 ${formatClockSeconds(outroSec)}" else "跳过片尾"
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> "定时关闭"
            TvPlayerToolbarOrder.KEY_MORE -> "更多"
            else -> ""
        }
    }

    @JvmStatic
    fun classicPillLabel(
        key: String?,
        live: Boolean,
        speed: Float,
        playing: Boolean,
        engineMode: Int,
    ): String {
        if (key == null) return ""
        return when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> if (playing) "暂停" else "播放"
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> if (live) "下台" else "下集"
            TvPlayerToolbarOrder.KEY_EPISODES -> if (live) "频道" else "选集"
            TvPlayerToolbarOrder.KEY_LINES -> "线路"
            TvPlayerToolbarOrder.KEY_DANMAKU -> "弹幕"
            TvPlayerToolbarOrder.KEY_SPEED ->
                if (abs(speed - 1f) < 0.01f) "倍速" else formatSpeed(speed)
            TvPlayerToolbarOrder.KEY_ASPECT -> "比例"
            TvPlayerToolbarOrder.KEY_EPG -> "节目单"
            TvPlayerToolbarOrder.KEY_SUBTITLES -> "字幕"
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> "音轨"
            TvPlayerToolbarOrder.KEY_DECODER -> {
                val eng =
                    when (engineMode) {
                        3 -> "MPV"
                        2 -> "IJK"
                        1 -> "系统"
                        else -> "Exo"
                    }
                "解码·$eng"
            }
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> "定时"
            TvPlayerToolbarOrder.KEY_SKIP_INTRO -> "片头"
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> "片尾"
            TvPlayerToolbarOrder.KEY_MORE -> "更多"
            else -> shortChipLabel(key)
        }
    }

    @JvmStatic
    fun computeTooltipPlacement(
        containerWidth: Int,
        containerHeight: Int,
        anchorCenterX: Int,
        anchorTopY: Int,
        bubbleWidth: Int,
        bubbleHeight: Int,
        edgeMarginPx: Int,
        gapPx: Int,
        minArrowInsetPx: Float,
    ): TooltipPlacement {
        val safeEdge = maxOf(0, edgeMarginPx)
        val safeW = maxOf(1, bubbleWidth)
        val safeH = maxOf(1, bubbleHeight)
        val maxLeft = maxOf(safeEdge, containerWidth - safeW - safeEdge)
        val desiredLeft = anchorCenterX - safeW / 2
        val left = maxOf(safeEdge, minOf(maxLeft, desiredLeft))

        val maxTop = maxOf(safeEdge, containerHeight - safeH - safeEdge)
        val desiredTop = anchorTopY - safeH - maxOf(0, gapPx)
        val top = maxOf(safeEdge, minOf(maxTop, desiredTop))

        val clampedInset = maxOf(0f, minOf(minArrowInsetPx, safeW * 0.5f))
        val rawArrow = (anchorCenterX - left).toFloat()
        val arrowCenterX = maxOf(clampedInset, minOf(safeW - clampedInset, rawArrow))
        return TooltipPlacement(left, top, arrowCenterX)
    }

    @JvmStatic
    fun joinKeys(keys: List<String>?): String {
        if (keys.isNullOrEmpty()) return ""
        val sb = StringBuilder()
        for (k in keys) {
            if (k.isNullOrBlank()) continue
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(k.trim())
        }
        return sb.toString()
    }

    private fun formatSpeed(speed: Float): String {
        val rounded = speed.roundToInt()
        if (abs(speed - rounded) < 0.01f) {
            return "${rounded}×"
        }
        var raw = String.format(Locale.ROOT, "%.2f", speed)
        while (raw.endsWith("0")) {
            raw = raw.substring(0, raw.length - 1)
        }
        if (raw.endsWith(".")) {
            raw = raw.substring(0, raw.length - 1)
        }
        return "${raw}×"
    }

    private fun formatClockSeconds(seconds: Int): String {
        val sec = maxOf(0, seconds)
        if (sec >= 3600) {
            return String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60)
        }
        return String.format(Locale.ROOT, "%02d:%02d", sec / 60, sec % 60)
    }
}
