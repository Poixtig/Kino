// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.danmu.KinoDanmuSettingsFormattingAndClamps

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.DanmuProvider.BlockFilter
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Self-contained Android danmu preferences store and Apple TV / iOS frosted-glass settings modal.
 *
 * Persists exclusively under `danmu_*` keys in [SharedPreferences] without touching `Prefs.java`.
 * Default server URL list is strictly empty (`""`).
 */
object DanmuSettingsPanel {

    const val PREFS_FILE = "movie"
    const val KEY_ENABLED = "danmu_enabled"
    const val KEY_SERVER_URLS = "danmu_server_urls"
    const val KEY_APP_ID = "danmu_app_id"
    const val KEY_APP_SECRET = "danmu_app_secret"
    const val KEY_OPACITY = "danmu_opacity"
    const val KEY_DISPLAY_AREA = "danmu_display_area"
    const val KEY_FONT_SIZE = "danmu_font_size"
    const val KEY_SPEED_MULTIPLIER = "danmu_speed_multiplier"
    const val KEY_TIME_OFFSET_MS = "danmu_time_offset_ms"
    const val KEY_SHOW_SCROLL = "danmu_show_scroll"
    const val KEY_SHOW_TOP = "danmu_show_top"
    const val KEY_SHOW_BOTTOM = "danmu_show_bottom"
    const val KEY_MAX_ROWS = "danmu_max_rows"
    const val KEY_BLOCK_RULES = "danmu_block_rules"

    const val DEFAULT_OPACITY = 0.72f
    const val DEFAULT_DISPLAY_AREA = 0.35f
    const val DEFAULT_MOBILE_FONT_SIZE = 20f
    const val DEFAULT_TV_FONT_SIZE = 22f
    const val DEFAULT_SPEED_MULTIPLIER = 1.0f
    const val DEFAULT_TIME_OFFSET_MS = 0L
    const val DEFAULT_MOBILE_MAX_ROWS = 14
    const val DEFAULT_TV_MAX_ROWS = 5

    @JvmField val AREA_OPTIONS = floatArrayOf(0.25f, 0.35f, 0.50f, 0.75f, 1.00f)
    @JvmField val SPEED_OPTIONS = floatArrayOf(0.75f, 1.00f, 1.25f, 1.50f)

    @JvmField val TV_ROW_PRESETS = intArrayOf(3, 4, 5, 8)
    @JvmField val MOBILE_ROW_PRESETS = intArrayOf(4, 6, 10, 14)
    @JvmField val TV_FONT_PRESETS = floatArrayOf(18f, 22f, 26f, 30f)
    @JvmField val MOBILE_FONT_PRESETS = floatArrayOf(16f, 20f, 24f, 28f)
    @JvmField val OPACITY_PRESETS = floatArrayOf(0.45f, 0.72f, 0.85f, 1.00f)
    @JvmField val FONT_PRESET_LABELS = arrayOf("小", "标准", "大", "特大")
    @JvmField val SPEED_PRESET_LABELS = arrayOf("慢", "标准", "较快", "快")
    @JvmField val AREA_PRESET_LABELS = arrayOf("1/4屏", "影院上区", "半屏", "3/4屏", "全屏")

    private const val COLOR_MODAL_BG = TvDesignTokens.SURFACE_GLASS_HIGH
    private const val COLOR_MODAL_OPAQUE = TvDesignTokens.BG_ELEVATED
    private const val COLOR_CARD_BG = TvDesignTokens.SURFACE_GLASS_LOW
    private const val COLOR_CARD_STROKE = TvDesignTokens.STROKE_HAIRLINE
    private const val COLOR_TRACK_BG = TvDesignTokens.PROGRESS_TRACK
    private const val COLOR_TRACK_STROKE = TvDesignTokens.STROKE_HAIRLINE
    private const val COLOR_DIVIDER = TvDesignTokens.STROKE_HAIRLINE
    private const val COLOR_ACCENT = TvDesignTokens.TEXT_PRIMARY
    private const val COLOR_ACCENT_SOFT = TvDesignTokens.SURFACE_GLASS_MID
    private const val COLOR_ACCENT_TEXT = TvDesignTokens.TEXT_PRIMARY
    private const val COLOR_GREEN = TvDesignTokens.TEXT_PRIMARY
    private const val COLOR_GREEN_SOFT = TvDesignTokens.SURFACE_GLASS_HIGH
    private const val COLOR_GREEN_STROKE = TvDesignTokens.STROKE_STRONG
    private const val COLOR_FOCUS_FILL = TvDesignTokens.FOCUS_FILL_PEARL
    private const val COLOR_FOCUS_TEXT = TvDesignTokens.TEXT_ON_FOCUS
    private const val COLOR_TEXT_PRIMARY = TvDesignTokens.TEXT_PRIMARY
    private const val COLOR_TEXT_SECONDARY = 0xFFAAAAAD.toInt()
    private const val COLOR_PILL_IDLE = TvDesignTokens.REST_SURFACE
    private const val COLOR_PILL_IDLE_TEXT = TvDesignTokens.TEXT_SECONDARY

    private const val SERIES_PREFIX = "danmu_series_enabled:"

    fun interface OnConfigChangedListener {
        fun onDanmuConfigChanged(config: DanmuConfig)
    }

    class DanmuConfig(
        @JvmField val enabled: Boolean,
        serverUrls: String?,
        appId: String?,
        appSecret: String?,
        opacity: Float,
        displayArea: Float,
        fontSizeSp: Float,
        speedMultiplier: Float,
        timeOffsetMs: Long,
        @JvmField val showScroll: Boolean,
        @JvmField val showTop: Boolean,
        @JvmField val showBottom: Boolean,
        maxRows: Int,
        blockRules: List<String>?,
        @JvmField val tvProfile: Boolean,
    ) {
        @JvmField val serverUrls: String = serverUrls?.trim() ?: ""
        @JvmField val appId: String = appId?.trim() ?: ""
        @JvmField val appSecret: String = appSecret?.trim() ?: ""
        @JvmField val opacity: Float = clampOpacity(opacity)
        @JvmField val displayArea: Float = snapArea(displayArea)
        @JvmField val fontSizeSp: Float = clampFontSize(fontSizeSp, tvProfile)
        @JvmField val speedMultiplier: Float = snapSpeed(speedMultiplier)
        @JvmField val timeOffsetMs: Long = clampTimeOffsetMs(timeOffsetMs)
        @JvmField val maxRows: Int = clampMaxRows(maxRows, tvProfile)
        @JvmField val blockRules: List<String> = sanitizeBlockRules(blockRules)

        fun createProvider(): DandanplayProvider =
            DandanplayProvider(serverUrls, appId, appSecret)

        fun createBlockFilter(): BlockFilter = BlockFilter.compile(blockRules)

        fun toBuilder(): Builder = Builder(this)

        class Builder internal constructor(src: DanmuConfig) {
            @JvmField var enabled: Boolean = src.enabled
            @JvmField var serverUrls: String = src.serverUrls
            @JvmField var appId: String = src.appId
            @JvmField var appSecret: String = src.appSecret
            @JvmField var opacity: Float = src.opacity
            @JvmField var displayArea: Float = src.displayArea
            @JvmField var fontSizeSp: Float = src.fontSizeSp
            @JvmField var speedMultiplier: Float = src.speedMultiplier
            @JvmField var timeOffsetMs: Long = src.timeOffsetMs
            @JvmField var showScroll: Boolean = src.showScroll
            @JvmField var showTop: Boolean = src.showTop
            @JvmField var showBottom: Boolean = src.showBottom
            @JvmField var maxRows: Int = src.maxRows
            @JvmField var blockRules: MutableList<String> = ArrayList(src.blockRules)
            @JvmField var tvProfile: Boolean = src.tvProfile

            fun build(): DanmuConfig =
                DanmuConfig(
                    enabled,
                    serverUrls,
                    appId,
                    appSecret,
                    opacity,
                    displayArea,
                    fontSizeSp,
                    speedMultiplier,
                    timeOffsetMs,
                    showScroll,
                    showTop,
                    showBottom,
                    maxRows,
                    blockRules,
                    tvProfile,
                )
        }

        companion object {
            @JvmStatic
            fun defaults(isTv: Boolean): DanmuConfig =
                DanmuConfig(
                    false,
                    DandanplayProvider.DEFAULT_SERVER_URLS,
                    "",
                    "",
                    DEFAULT_OPACITY,
                    DEFAULT_DISPLAY_AREA,
                    if (isTv) DEFAULT_TV_FONT_SIZE else DEFAULT_MOBILE_FONT_SIZE,
                    DEFAULT_SPEED_MULTIPLIER,
                    DEFAULT_TIME_OFFSET_MS,
                    true,
                    true,
                    true,
                    if (isTv) DEFAULT_TV_MAX_ROWS else DEFAULT_MOBILE_MAX_ROWS,
                    emptyList(),
                    isTv,
                )
        }
    }

    @JvmStatic
    fun rowPresets(isTv: Boolean): IntArray =
        KinoDanmuSettingsFormattingAndClamps.rowPresets(isTv)

    @JvmStatic
    fun fontSizePresets(isTv: Boolean): FloatArray =
        KinoDanmuSettingsFormattingAndClamps.fontSizePresets(isTv)

    @JvmStatic
    fun opacityPresets(): FloatArray =
        KinoDanmuSettingsFormattingAndClamps.opacityPresets()

    @JvmStatic
    fun resetDisplayDefaults(current: DanmuConfig?): DanmuConfig =
        KinoDanmuSettingsFormattingAndClamps.resetDisplayDefaults(current)

    @JvmStatic
    fun formatAreaShort(area: Float): String =
        KinoDanmuSettingsFormattingAndClamps.formatAreaShort(area)

    @JvmStatic
    fun formatSpeedShort(mult: Float): String =
        KinoDanmuSettingsFormattingAndClamps.formatSpeedShort(mult)

    @JvmStatic
    fun formatOffsetShort(offsetMs: Long): String =
        KinoDanmuSettingsFormattingAndClamps.formatOffsetShort(offsetMs)

    @JvmStatic
    fun formatCompactStatus(config: DanmuConfig?): String =
        KinoDanmuSettingsFormattingAndClamps.formatCompactStatus(config)

    @JvmStatic
    fun formatConfigSummary(config: DanmuConfig?): String =
        KinoDanmuSettingsFormattingAndClamps.formatConfigSummary(config)

    @JvmStatic
    fun clampOpacity(value: Float): Float =
        KinoDanmuSettingsFormattingAndClamps.clampOpacity(value)

    @JvmStatic
    fun snapArea(value: Float): Float =
        KinoDanmuSettingsFormattingAndClamps.snapArea(value)

    @JvmStatic
    fun clampFontSize(sp: Float, isTv: Boolean): Float =
        KinoDanmuSettingsFormattingAndClamps.clampFontSize(sp, isTv)

    @JvmStatic
    fun snapSpeed(value: Float): Float =
        KinoDanmuSettingsFormattingAndClamps.snapSpeed(value)

    @JvmStatic
    fun clampTimeOffsetMs(offsetMs: Long): Long =
        KinoDanmuSettingsFormattingAndClamps.clampTimeOffsetMs(offsetMs)

    @JvmStatic
    fun clampMaxRows(rows: Int, isTv: Boolean): Int =
        KinoDanmuSettingsFormattingAndClamps.clampMaxRows(rows, isTv)

    @JvmStatic
    fun sanitizeBlockRules(rawRules: List<String>?): List<String> =
        KinoDanmuSettingsFormattingAndClamps.sanitizeBlockRules(rawRules)

    @JvmStatic
    @JvmOverloads
    fun loadConfig(context: Context?, isTv: Boolean, series: String = ""): DanmuConfig {
        if (context == null) return DanmuConfig.defaults(isTv)
        val prefs = preferences(context)
        val def = DanmuConfig.defaults(isTv)
        val rawRules = prefs.getString(KEY_BLOCK_RULES, "")
        val rules = ArrayList<String>()
        if (!rawRules.isNullOrBlank()) {
            for (line in rawRules.split('\n')) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) rules.add(trimmed)
            }
        }
        val enabledVal =
            if (series.isNotEmpty() && prefs.contains(SERIES_PREFIX + series)) {
                prefs.getBoolean(SERIES_PREFIX + series, false)
            } else {
                prefs.getBoolean(KEY_ENABLED, def.enabled)
            }
        return DanmuConfig(
            enabledVal,
            prefs.getString(KEY_SERVER_URLS, def.serverUrls),
            prefs.getString(KEY_APP_ID, def.appId),
            prefs.getString(KEY_APP_SECRET, def.appSecret),
            prefs.getFloat(KEY_OPACITY, def.opacity),
            prefs.getFloat(KEY_DISPLAY_AREA, def.displayArea),
            prefs.getFloat(KEY_FONT_SIZE, def.fontSizeSp),
            prefs.getFloat(KEY_SPEED_MULTIPLIER, def.speedMultiplier),
            prefs.getLong(KEY_TIME_OFFSET_MS, def.timeOffsetMs),
            prefs.getBoolean(KEY_SHOW_SCROLL, def.showScroll),
            prefs.getBoolean(KEY_SHOW_TOP, def.showTop),
            prefs.getBoolean(KEY_SHOW_BOTTOM, def.showBottom),
            prefs.getInt(KEY_MAX_ROWS, def.maxRows),
            rules,
            isTv,
        )
    }

    private fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(
            if (context is com.poixtig.kino.core.KinoAppHost && context.isPrivateMode) "movie-private" else PREFS_FILE,
            Context.MODE_PRIVATE,
        )

    @JvmStatic
    fun setEnabled(context: Context, series: String, enabled: Boolean) {
        val prefs = preferences(context)
        val editor = prefs.edit()
        if (series.isEmpty()) {
            for (key in prefs.all.keys) {
                if (key.startsWith(SERIES_PREFIX)) editor.remove(key)
            }
            editor.putBoolean(KEY_ENABLED, enabled)
        } else {
            editor.putBoolean(SERIES_PREFIX + series, enabled)
        }
        editor.apply()
    }

    @JvmStatic
    fun saveConfig(context: Context?, config: DanmuConfig?) {
        saveConfig(context, config, true)
    }

    private fun saveConfig(context: Context?, config: DanmuConfig?, saveEnabled: Boolean) {
        if (context == null || config == null) return
        val prefs = preferences(context)
        val rulesJoined = config.blockRules.joinToString("\n")
        val editor = prefs.edit()
        if (saveEnabled) editor.putBoolean(KEY_ENABLED, config.enabled)
        editor
            .putString(KEY_SERVER_URLS, config.serverUrls)
            .putString(KEY_APP_ID, config.appId)
            .putString(KEY_APP_SECRET, config.appSecret)
            .putFloat(KEY_OPACITY, config.opacity)
            .putFloat(KEY_DISPLAY_AREA, config.displayArea)
            .putFloat(KEY_FONT_SIZE, config.fontSizeSp)
            .putFloat(KEY_SPEED_MULTIPLIER, config.speedMultiplier)
            .putLong(KEY_TIME_OFFSET_MS, config.timeOffsetMs)
            .putBoolean(KEY_SHOW_SCROLL, config.showScroll)
            .putBoolean(KEY_SHOW_TOP, config.showTop)
            .putBoolean(KEY_SHOW_BOTTOM, config.showBottom)
            .putInt(KEY_MAX_ROWS, config.maxRows)
            .putString(KEY_BLOCK_RULES, rulesJoined)
            .apply()
    }

    @JvmStatic
    @JvmName("showAppDialog")
    internal fun showAppDialog(
        ma: com.poixtig.kino.core.KinoAppHost,
        isTv: Boolean,
        listener: OnConfigChangedListener?,
        afterDismiss: DialogInterface.OnDismissListener?,
    ): Dialog = showAppDialog(ma, isTv, "", listener, afterDismiss)

    @JvmStatic
    @JvmName("showAppDialog")
    internal fun showAppDialog(
        ma: com.poixtig.kino.core.KinoAppHost,
        isTv: Boolean,
        series: String,
        listener: OnConfigChangedListener?,
        afterDismiss: DialogInterface.OnDismissListener?,
    ): Dialog =
        run {
            val ctx = ma.asActivity()
            var cfg = loadConfig(ctx, isTv, series)
            val fontPresets = if (isTv) TV_FONT_PRESETS else MOBILE_FONT_PRESETS

            fun emitUpdate(next: DanmuConfig, saveEnabledFlag: Boolean = false) {
                cfg = next
                if (saveEnabledFlag) {
                    setEnabled(ctx, series, next.enabled)
                }
                saveConfig(ctx, next, series.isEmpty())
                listener?.onDanmuConfigChanged(next)
            }

            fun copyConfig(
                enabled: Boolean = cfg.enabled,
                opacity: Float = cfg.opacity,
                displayArea: Float = cfg.displayArea,
                fontSizeSp: Float = cfg.fontSizeSp,
                speedMultiplier: Float = cfg.speedMultiplier,
                showScroll: Boolean = cfg.showScroll,
                showTop: Boolean = cfg.showTop,
                showBottom: Boolean = cfg.showBottom,
            ): DanmuConfig = DanmuConfig(
                enabled,
                cfg.serverUrls,
                cfg.appId,
                cfg.appSecret,
                opacity,
                displayArea,
                fontSizeSp,
                speedMultiplier,
                cfg.timeOffsetMs,
                showScroll,
                showTop,
                showBottom,
                cfg.maxRows,
                cfg.blockRules,
                isTv,
            )

            var dialogRef: Dialog? = null
            val dlg = TvNativeDialogKit.showRightDrawer(
                a = ma,
                diagName = "danmu-settings-drawer",
                title = "弹幕设置",
                subtitle = "方向键选择参数，立即生效",
                widthDp = 450f,
                maxScrollFraction = 0.62f,
                contentBuilder = { _, container ->
                    val refreshCallbacks = ArrayList<() -> Unit>()
                    fun refreshAll() {
                        for (cb in refreshCallbacks) cb()
                    }

                    val toggleBtn = TvNativeDialogKit.createRowButton(
                        a = ma,
                        label = if (cfg.enabled) "弹幕开关：已开启" else "弹幕开关：已关闭",
                        selected = cfg.enabled,
                    ) {
                        val next = copyConfig(enabled = !cfg.enabled)
                        emitUpdate(next, saveEnabledFlag = true)
                        refreshAll()
                    }
                    refreshCallbacks.add {
                        toggleBtn.text = if (cfg.enabled) "✓  弹幕开关：已开启" else "弹幕开关：已关闭"
                        toggleBtn.background = TvNativeDialogKit.createFocusDrawable(ma, 14f, selected = cfg.enabled)
                    }
                    container.addView(
                        toggleBtn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = ma.dpPx(12f)
                        },
                    )

                    fun addPillSection(
                        sectionTitle: String,
                        labels: Array<String>,
                        isSelectedAt: (Int) -> Boolean,
                        onPick: (Int) -> Unit,
                    ) {
                        container.addView(
                            TextView(ctx).apply {
                                text = sectionTitle
                                textSize = 13f
                                setTextColor(TvNativeDialogKit.MUTED_TEXT)
                                setTypeface(null, Typeface.BOLD)
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = ma.dpPx(6f)
                            },
                        )
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            clipChildren = false
                            clipToPadding = false
                        }
                        val btns = ArrayList<android.widget.Button>(labels.size)
                        for (i in labels.indices) {
                            val b = TvNativeDialogKit.createPillButton(
                                a = ma,
                                label = labels[i],
                                selected = isSelectedAt(i),
                                textSizeSp = 12.5f,
                            ) {
                                onPick(i)
                                refreshAll()
                            }
                            row.addView(
                                b,
                                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                    if (i > 0) leftMargin = ma.dpPx(6f)
                                },
                            )
                            btns.add(b)
                        }
                        refreshCallbacks.add {
                            for (i in btns.indices) {
                                val sel = isSelectedAt(i)
                                btns[i].background = TvNativeDialogKit.createFocusDrawable(ma, 99f, selected = sel)
                                btns[i].setTypeface(null, if (sel || btns[i].isFocused) Typeface.BOLD else Typeface.NORMAL)
                            }
                        }
                        container.addView(
                            row,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = ma.dpPx(12f)
                            },
                        )
                    }

                    addPillSection(
                        "透明度",
                        arrayOf("45%", "72%", "85%", "100%"),
                        isSelectedAt = { i -> abs(cfg.opacity - OPACITY_PRESETS[i]) < 0.05f },
                        onPick = { i -> emitUpdate(copyConfig(opacity = OPACITY_PRESETS[i])) },
                    )
                    addPillSection(
                        "显示区域",
                        AREA_PRESET_LABELS,
                        isSelectedAt = { i -> abs(cfg.displayArea - AREA_OPTIONS[i]) < 0.04f },
                        onPick = { i -> emitUpdate(copyConfig(displayArea = AREA_OPTIONS[i])) },
                    )
                    addPillSection(
                        "字体大小",
                        FONT_PRESET_LABELS,
                        isSelectedAt = { i -> abs(cfg.fontSizeSp - fontPresets[i]) < 1.5f },
                        onPick = { i -> emitUpdate(copyConfig(fontSizeSp = fontPresets[i])) },
                    )
                    addPillSection(
                        "弹幕速度",
                        SPEED_PRESET_LABELS,
                        isSelectedAt = { i -> abs(cfg.speedMultiplier - SPEED_OPTIONS[i]) < 0.05f },
                        onPick = { i -> emitUpdate(copyConfig(speedMultiplier = SPEED_OPTIONS[i])) },
                    )
                    addPillSection(
                        "弹幕类型",
                        arrayOf("滚动", "顶部", "底部"),
                        isSelectedAt = { i ->
                            when (i) {
                                0 -> cfg.showScroll
                                1 -> cfg.showTop
                                else -> cfg.showBottom
                            }
                        },
                        onPick = { i ->
                            when (i) {
                                0 -> emitUpdate(copyConfig(showScroll = !cfg.showScroll))
                                1 -> emitUpdate(copyConfig(showTop = !cfg.showTop))
                                else -> emitUpdate(copyConfig(showBottom = !cfg.showBottom))
                            }
                        },
                    )

                    val resetBtn = TvNativeDialogKit.createRowButton(ma, "恢复默认弹幕设置", selected = false) {
                        val def = DanmuConfig.defaults(isTv)
                        emitUpdate(
                            copyConfig(
                                opacity = def.opacity,
                                displayArea = def.displayArea,
                                fontSizeSp = def.fontSizeSp,
                                speedMultiplier = def.speedMultiplier,
                                showScroll = def.showScroll,
                                showTop = def.showTop,
                                showBottom = def.showBottom,
                            ),
                        )
                        refreshAll()
                    }
                    container.addView(
                        resetBtn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                    )
                    toggleBtn
                },
                onDismiss = {
                    afterDismiss?.onDismiss(dialogRef)
                },
            )
            dialogRef = dlg
            dlg
        }
}
