// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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
            if (context is MainActivity && context.privateMode) "movie-private" else PREFS_FILE,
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
    fun showDialog(
        context: Context,
        isTv: Boolean,
        listener: OnConfigChangedListener?,
    ): AlertDialog = showLegacyAlertDialog(context, isTv, listener)

    @JvmStatic
    @JvmName("showAppDialog")
    internal fun showAppDialog(
        ma: MainActivity,
        isTv: Boolean,
        listener: OnConfigChangedListener?,
        afterDismiss: DialogInterface.OnDismissListener?,
    ): Dialog = showAppDialog(ma, isTv, "", listener, afterDismiss)

    @JvmStatic
    @JvmName("showAppDialog")
    internal fun showAppDialog(
        ma: MainActivity,
        isTv: Boolean,
        series: String,
        listener: OnConfigChangedListener?,
        afterDismiss: DialogInterface.OnDismissListener?,
    ): Dialog {
        if (isTv) {
            return com.poixtig.kino.compose.KinoComposeDanmuSettingsModal.show(
                ma = ma,
                series = series,
                listener = listener,
                afterDismiss = afterDismiss,
            )
        }
        val dm = ma.resources.displayMetrics
        val visibleRect = Rect()
        ma.window?.decorView?.getWindowVisibleDisplayFrame(visibleRect)
        val visibleW =
            if (visibleRect.width() > 0) {
                minOf(ma.windowWidth(), visibleRect.width())
            } else {
                if (ma.windowWidth() > 0) ma.windowWidth() else dm.widthPixels
            }
        val visibleH =
            if (visibleRect.height() > 0) {
                minOf(ma.windowHeight(), visibleRect.height())
            } else {
                if (ma.windowHeight() > 0) ma.windowHeight() else dm.heightPixels
            }
        val marginH = if (isTv) ma.dp(minOf(72, maxOf(24, visibleW / 14)).toFloat()) else ma.dp(24f)
        val outerMarginY = ma.dp(if (isTv) 48f else 64f)
        val bounds =
            AppDialog.computeDialogWindowBounds(
                visibleW,
                visibleH,
                ma.dp(if (isTv) 840f else 440f),
                marginH,
                outerMarginY,
                ma.dp(if (isTv) 22f else 20f),
            )
        val d = dm.density
        val maxBodyH =
            maxOf(
                dp(d, 96f),
                AppDialog.computeMaxContentHeight(
                    visibleH,
                    dp(d, if (isTv) 116f else 158f),
                    bounds.outerMarginY,
                    dp(d, 96f),
                ),
            )
        val dialogRef = arrayOfNulls<AppDialog>(1)
        val initialFocusRef = arrayOfNulls<View>(1)
        val panel =
            buildPanelView(
                ma,
                isTv,
                series,
                listener,
                Runnable { dialogRef[0]?.dismiss() },
                initialFocusRef,
                maxBodyH,
            )
        UiCompat.setBackground(panel, null)
        panel.setPadding(0, 0, 0, 0)

        val appDialog =
            AppDialog.Builder(ma)
                .setWide(isTv)
                .setDisableContentScroll(true)
                .setView(panel)
                .create()
        dialogRef[0] = appDialog
        appDialog.setOnDismissListener { dialog ->
            TvQrInputHelper.dismissActive()
            afterDismiss?.onDismiss(dialog)
        }
        appDialog.show()
        if (isTv && initialFocusRef[0] != null) {
            val target = initialFocusRef[0]!!
            target.post { target.requestFocus() }
        }
        return appDialog
    }

    private fun showLegacyAlertDialog(
        context: Context,
        isTv: Boolean,
        listener: OnConfigChangedListener?,
    ): AlertDialog {
        val dm = context.resources.displayMetrics
        val winW = dm.widthPixels
        val winH = dm.heightPixels
        val d = dm.density
        val availW = maxOf(dp(d, 220f), winW - ((if (isTv) 64f else 24f) * d).roundToInt())
        val targetW = minOf(((if (isTv) 700f else 432f) * d).roundToInt(), availW)
        val maxAllowedH = maxOf(dp(d, 160f), winH - ((if (isTv) 28f else 40f) * d).roundToInt())
        val maxDialogH =
            minOf(
                maxAllowedH,
                maxOf(dp(d, 160f), (winH * (if (isTv) 0.90f else 0.86f)).roundToInt()),
            )
        val chromeReserve = ((if (isTv) 86f else 138f) * d).roundToInt()
        val maxBodyH = maxOf(dp(d, 72f), maxDialogH - chromeReserve)
        val dialogRef = arrayOfNulls<AlertDialog>(1)
        val initialFocusRef = arrayOfNulls<View>(1)
        val panel =
            buildPanelView(
                context,
                isTv,
                "",
                listener,
                Runnable { dialogRef[0]?.dismiss() },
                initialFocusRef,
                maxBodyH,
            )
        val bounded =
            object : FrameLayout(context) {
                override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                    val capped = MeasureSpec.makeMeasureSpec(maxDialogH, MeasureSpec.AT_MOST)
                    super.onMeasure(widthMeasureSpec, capped)
                }
            }
        bounded.clipChildren = false
        bounded.clipToPadding = false
        bounded.addView(
            panel,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        val dialog =
            AlertDialog.Builder(context, R.style.KinoAlertDialogTheme)
                .setView(bounded)
                .create()
        if (isTv && context is MainActivity) {
            dialog.setOnKeyListener { _, _, event -> context.handleQuickExit(event) }
        }
        dialogRef[0] = dialog
        dialog.show()
        val win = dialog.window
        if (win != null) {
            win.decorView.tag = "app-dialog"
            win.decorView.minimumWidth = 0
            win.decorView.setPadding(0, 0, 0, 0)
            win.setBackgroundDrawableResource(android.R.color.transparent)
            win.setDimAmount(if (isTv) 0.48f else 0.54f)
            win.setLayout(targetW, WindowManager.LayoutParams.WRAP_CONTENT)
            win.setGravity(Gravity.CENTER)
            if (isTv && context is MainActivity) {
                TvGlassTier.frostWindow(context, win)
            }
        }
        if (isTv && initialFocusRef[0] != null) {
            val target = initialFocusRef[0]!!
            target.post { target.requestFocus() }
        }
        return dialog
    }

    private fun buildPanelView(
        context: Context,
        isTv: Boolean,
        series: String,
        listener: OnConfigChangedListener?,
        onClose: Runnable?,
        initialFocusOut: Array<View?>?,
        maxScrollHeightPx: Int,
    ): View {
        val state = arrayOf(loadConfig(context, isTv, series))
        val activeTab = intArrayOf(0)
        val d = context.resources.displayMetrics.density
        val prefs = preferences(context)
        val reducedMotion = prefs.getBoolean(Prefs.REDUCED, false)
        val reducedTransparency = prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val shell = LinearLayout(context)
        shell.orientation = LinearLayout.VERTICAL
        shell.clipChildren = false
        shell.clipToPadding = false
        UiCompat.setBackground(
            shell,
            roundedShape(
                if (reducedTransparency) COLOR_MODAL_OPAQUE else COLOR_MODAL_BG,
                24f * d,
                TvDesignTokens.STROKE_SPECULAR,
                maxOf(1, dp(d, 1f)),
            ),
        )
        if (isTv && context is MainActivity) {
            shell.background =
                TvGlassTier.createLiquidPanel(
                    context,
                    context.dp(24f).toFloat(),
                    TvGlassTier.currentTier(context),
                )
        }
        val hPad = dp(d, if (isTv) 18f else 16f)
        val topPad = dp(d, if (isTv) 12f else 14f)
        val bottomPad = dp(d, if (isTv) 12f else 14f)
        shell.setPadding(hPad, topPad, hPad, bottomPad)

        // ----- Header Chrome (Title + Live Summary + Tab Switcher + Reset / Done) -----
        val summaryLine = TextView(context)
        summaryLine.setTextColor(COLOR_TEXT_SECONDARY)
        summaryLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 11.5f)
        summaryLine.isSingleLine = true
        summaryLine.ellipsize = TextUtils.TruncateAt.END

        val tabDisplay = makePill(context, "显示样式", d, isTv, reducedMotion, PillStyle.SEGMENT)
        val tabAdvanced = makePill(context, "源与屏蔽", d, isTv, reducedMotion, PillStyle.SEGMENT)
        val resetBtn = makePill(context, "恢复默认", d, isTv, reducedMotion, PillStyle.SUBTLE)
        val doneBtn =
            if (onClose != null) {
                makePill(context, "完成", d, isTv, reducedMotion, PillStyle.SUBTLE)
            } else {
                null
            }

        val tabTrack = makeSegmentTrack(context, d)
        val tabLp =
            LinearLayout.LayoutParams(
                if (isTv) ViewGroup.LayoutParams.WRAP_CONTENT else 0,
                dp(d, if (isTv) 32f else 34f),
                if (isTv) 0f else 1f,
            )
        tabDisplay.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
        tabAdvanced.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
        tabTrack.addView(tabDisplay, tabLp)
        tabTrack.addView(tabAdvanced, LinearLayout.LayoutParams(tabLp))

        val titleCol = LinearLayout(context)
        titleCol.orientation = LinearLayout.VERTICAL
        val titleView = TextView(context)
        titleView.text = "弹幕偏好 · 思源黑体"
        titleView.setTextColor(COLOR_TEXT_PRIMARY)
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 19f else 18f)
        titleView.setTypeface(null, Typeface.BOLD)
        titleView.isSingleLine = true
        titleCol.addView(titleView)
        val sumLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        sumLp.topMargin = dp(d, 2f)
        titleCol.addView(summaryLine, sumLp)

        val headerTop = LinearLayout(context)
        headerTop.orientation = LinearLayout.HORIZONTAL
        headerTop.isBaselineAligned = false
        headerTop.gravity = Gravity.CENTER_VERTICAL
        headerTop.clipChildren = false
        headerTop.clipToPadding = false
        headerTop.addView(
            titleCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        if (isTv) {
            val trackLp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            trackLp.leftMargin = dp(d, 10f)
            headerTop.addView(tabTrack, trackLp)
        }

        val actionLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 34f))
        actionLp.leftMargin = dp(d, 8f)
        resetBtn.setPadding(dp(d, 12f), 0, dp(d, 12f), 0)
        headerTop.addView(resetBtn, actionLp)
        if (doneBtn != null && onClose != null) {
            val doneLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 34f))
            doneLp.leftMargin = dp(d, 6f)
            doneBtn.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
            headerTop.addView(doneBtn, doneLp)
            doneBtn.setOnClickListener { onClose.run() }
        }
        shell.addView(headerTop)

        if (!isTv) {
            val mobileTabLp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            mobileTabLp.topMargin = dp(d, 10f)
            shell.addView(tabTrack, mobileTabLp)
        }

        // Subtle divider between fixed header and body
        val headerDivider = View(context)
        headerDivider.setBackgroundColor(COLOR_DIVIDER)
        val hdLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        hdLp.topMargin = dp(d, if (isTv) 8f else 10f)
        hdLp.bottomMargin = dp(d, if (isTv) 8f else 10f)
        shell.addView(headerDivider, hdLp)

        // ----- Scrollable Body Container -----
        val scroll: ScrollView
        if (context is MainActivity) {
            scroll = TvScrollView(context)
            scroll.isVerticalScrollBarEnabled = false
            scroll.clipChildren = false
            scroll.clipToPadding = false
            scroll.setPadding(dp(d, 4f), dp(d, 4f), dp(d, 4f), dp(d, 4f))
            scroll.overScrollMode = View.OVER_SCROLL_NEVER
            val scrollCap =
                object : FrameLayout(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val capped =
                            if (maxScrollHeightPx > 0) {
                                MeasureSpec.makeMeasureSpec(maxScrollHeightPx, MeasureSpec.AT_MOST)
                            } else {
                                heightMeasureSpec
                            }
                        super.onMeasure(widthMeasureSpec, capped)
                    }
                }
            scrollCap.clipChildren = false
            scrollCap.clipToPadding = false
            scrollCap.addView(
                scroll,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
            shell.addView(
                scrollCap,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        } else {
            scroll =
                object : ScrollView(context) {
                    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                        val capped =
                            if (maxScrollHeightPx > 0) {
                                MeasureSpec.makeMeasureSpec(maxScrollHeightPx, MeasureSpec.AT_MOST)
                            } else {
                                heightMeasureSpec
                            }
                        super.onMeasure(widthMeasureSpec, capped)
                    }
                }
            scroll.isVerticalScrollBarEnabled = false
            scroll.clipChildren = false
            scroll.clipToPadding = false
            scroll.setPadding(dp(d, 4f), dp(d, 4f), dp(d, 4f), dp(d, 4f))
            scroll.overScrollMode = View.OVER_SCROLL_NEVER
            shell.addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }

        val bodyStack = FrameLayout(context)
        bodyStack.clipChildren = false
        bodyStack.clipToPadding = false
        scroll.addView(
            bodyStack,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // =========================================================================
        // TAB 0: 显示样式 (Clean, 1-screen Apple TV appearance controls)
        // =========================================================================
        val displayPane = LinearLayout(context)
        displayPane.orientation = LinearLayout.VERTICAL
        displayPane.clipChildren = false
        displayPane.clipToPadding = false

        // Master Toggle Banner
        val masterCard = makeGlassCard(context, d, 16f)
        masterCard.orientation = LinearLayout.HORIZONTAL
        masterCard.gravity = Gravity.CENTER_VERTICAL
        masterCard.setPadding(
            dp(d, 14f),
            dp(d, if (isTv) 7f else 9f),
            dp(d, 12f),
            dp(d, if (isTv) 7f else 9f),
        )

        val masterTextCol = LinearLayout(context)
        masterTextCol.orientation = LinearLayout.VERTICAL
        val masterTitle = TextView(context)
        masterTitle.text = "显示弹幕"
        masterTitle.setTextColor(COLOR_TEXT_PRIMARY)
        masterTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        masterTitle.setTypeface(null, Typeface.BOLD)
        val masterSub = TextView(context)
        masterSub.text = "调整行数、字号、速度与透明度后立即生效"
        masterSub.setTextColor(COLOR_TEXT_SECONDARY)
        masterSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 11.5f)
        masterSub.isSingleLine = true
        masterSub.ellipsize = TextUtils.TruncateAt.END
        masterTextCol.addView(masterTitle)
        masterTextCol.addView(masterSub)
        masterCard.addView(
            masterTextCol,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )

        val masterToggle = makePill(context, "已关闭", d, isTv, reducedMotion, PillStyle.SWITCH)
        masterToggle.minWidth = dp(d, 86f)
        masterToggle.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
        val toggleLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                dp(d, if (isTv) 30f else 34f),
            )
        toggleLp.leftMargin = dp(d, 10f)
        masterCard.addView(masterToggle, toggleLp)
        if (initialFocusOut != null && initialFocusOut.isNotEmpty()) {
            initialFocusOut[0] = masterToggle
        }
        val masterCardLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        masterCardLp.bottomMargin = dp(d, if (isTv) 8f else 10f)
        displayPane.addView(masterCard, masterCardLp)

        // Grouped Appearance Controls Card
        val controlsCard = makeGlassCard(context, d, 18f)
        controlsCard.orientation = LinearLayout.VERTICAL
        controlsCard.setPadding(0, dp(d, 2f), 0, dp(d, 2f))

        val rowPresetValues = rowPresets(isTv)
        val fontPresetValues = fontSizePresets(isTv)
        val opacityPresetValues = opacityPresets()

        val rowsBadge = makeValueBadge(context, d)
        val fontBadge = makeValueBadge(context, d)
        val speedBadge = makeValueBadge(context, d)
        val opacityBadge = makeValueBadge(context, d)
        val areaBadge = makeValueBadge(context, d)
        val offsetBadge = makeValueBadge(context, d)

        val rowPills = arrayOfNulls<TextView>(rowPresetValues.size)
        val fontPills = arrayOfNulls<TextView>(fontPresetValues.size)
        val speedPills = arrayOfNulls<TextView>(SPEED_OPTIONS.size)
        val opacityPills = arrayOfNulls<TextView>(opacityPresetValues.size)
        val areaPills = arrayOfNulls<TextView>(AREA_OPTIONS.size)
        val scrollChip = makePill(context, "滚动", d, isTv, reducedMotion, PillStyle.CHIP)
        val topChip = makePill(context, "顶部", d, isTv, reducedMotion, PillStyle.CHIP)
        val bottomChip = makePill(context, "底部", d, isTv, reducedMotion, PillStyle.CHIP)
        val offsetMinus = makePill(context, "-0.5s", d, isTv, reducedMotion, PillStyle.SEGMENT)
        val offsetReset = makePill(context, "归零", d, isTv, reducedMotion, PillStyle.SEGMENT)
        val offsetPlus = makePill(context, "+0.5s", d, isTv, reducedMotion, PillStyle.SEGMENT)

        // 1. 显示行数 (maxRows)
        val rowTrack = makeSegmentTrack(context, d)
        for (i in rowPresetValues.indices) {
            val rows = rowPresetValues[i]
            val pill = makePill(context, "${rows}行", d, isTv, reducedMotion, PillStyle.SEGMENT)
            rowPills[i] = pill
            addSegmentPill(rowTrack, pill, d, isTv)
        }
        addControlRow(controlsCard, context, "显示行数", rowsBadge, rowTrack, d, isTv, false)

        // 2. 字体大小 (fontSizeSp)
        val fontTrack = makeSegmentTrack(context, d)
        for (i in fontPresetValues.indices) {
            val label =
                if (i < FONT_PRESET_LABELS.size) {
                    FONT_PRESET_LABELS[i]
                } else {
                    "${fontPresetValues[i].roundToInt()}sp"
                }
            val pill = makePill(context, label, d, isTv, reducedMotion, PillStyle.SEGMENT)
            fontPills[i] = pill
            addSegmentPill(fontTrack, pill, d, isTv)
        }
        addControlRow(controlsCard, context, "字体大小", fontBadge, fontTrack, d, isTv, true)

        // 3. 移动速度 (speedMultiplier)
        val speedTrack = makeSegmentTrack(context, d)
        for (i in SPEED_OPTIONS.indices) {
            val label =
                if (i < SPEED_PRESET_LABELS.size) {
                    SPEED_PRESET_LABELS[i]
                } else {
                    formatSpeedShort(SPEED_OPTIONS[i])
                }
            val pill = makePill(context, label, d, isTv, reducedMotion, PillStyle.SEGMENT)
            speedPills[i] = pill
            addSegmentPill(speedTrack, pill, d, isTv)
        }
        addControlRow(controlsCard, context, "移动速度", speedBadge, speedTrack, d, isTv, true)

        // 4. 不透明度 (opacity)
        val opacityTrack = makeSegmentTrack(context, d)
        for (i in opacityPresetValues.indices) {
            val label = "${(opacityPresetValues[i] * 100f).roundToInt()}%"
            val pill = makePill(context, label, d, isTv, reducedMotion, PillStyle.SEGMENT)
            opacityPills[i] = pill
            addSegmentPill(opacityTrack, pill, d, isTv)
        }
        addControlRow(controlsCard, context, "不透明度", opacityBadge, opacityTrack, d, isTv, true)

        // 5. 显示区域 (displayArea)
        val areaTrack = makeSegmentTrack(context, d)
        for (i in AREA_OPTIONS.indices) {
            val label =
                if (i < AREA_PRESET_LABELS.size) {
                    AREA_PRESET_LABELS[i]
                } else {
                    "${(AREA_OPTIONS[i] * 100f).roundToInt()}%"
                }
            val pill = makePill(context, label, d, isTv, reducedMotion, PillStyle.SEGMENT)
            areaPills[i] = pill
            addSegmentPill(areaTrack, pill, d, isTv)
        }
        addControlRow(controlsCard, context, "显示区域", areaBadge, areaTrack, d, isTv, true)

        // 6. 显示位置 (滚动 / 顶部 / 底部)
        val posRow = LinearLayout(context)
        posRow.orientation = LinearLayout.HORIZONTAL
        posRow.isBaselineAligned = false
        posRow.gravity = Gravity.CENTER_VERTICAL
        posRow.clipChildren = false
        posRow.clipToPadding = false
        addChip(posRow, scrollChip, d, isTv, true)
        addChip(posRow, topChip, d, isTv, true)
        addChip(posRow, bottomChip, d, isTv, false)
        addControlRow(controlsCard, context, "显示位置", null, posRow, d, isTv, true)

        // 7. 时间校准 (timeOffsetMs)
        val offsetTrack = makeSegmentTrack(context, d)
        addSegmentPill(offsetTrack, offsetMinus, d, isTv)
        addSegmentPill(offsetTrack, offsetReset, d, isTv)
        addSegmentPill(offsetTrack, offsetPlus, d, isTv)
        addControlRow(controlsCard, context, "时间校准", offsetBadge, offsetTrack, d, isTv, true)

        displayPane.addView(controlsCard)
        bodyStack.addView(
            displayPane,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // =========================================================================
        // TAB 1: 源与屏蔽 (Custom Danmu API Servers + Keyword/Regex Blocklist)
        // =========================================================================
        val advancedPane = LinearLayout(context)
        advancedPane.orientation = LinearLayout.VERTICAL
        advancedPane.clipChildren = false
        advancedPane.clipToPadding = false
        advancedPane.visibility = View.GONE

        val hostActivity = context as? MainActivity

        // Card A: Custom Server Sources
        val serverCard = makeGlassCard(context, d, 18f)
        serverCard.orientation = LinearLayout.VERTICAL
        serverCard.setPadding(dp(d, 14f), dp(d, 12f), dp(d, 14f), dp(d, 12f))

        val serverBadge = makeValueBadge(context, d)
        serverCard.addView(makeCardHeader(context, "自定义兼容弹幕服务", serverBadge, d))
        serverCard.addView(
            makeCardCaption(context, "每行填写一个 HTTP / HTTPS 地址（最多 8 个），默认留空", d),
        )

        val serverUrlsInput =
            makeInput(context, state[0].serverUrls, "https://danmu.example", true, d)
        val urlsLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        urlsLp.topMargin = dp(d, 6f)
        serverCard.addView(
            if (hostActivity != null) {
                TvQrInputHelper.wrap(
                    hostActivity,
                    serverUrlsInput,
                    "弹幕服务地址",
                    true,
                    false,
                    false,
                    null,
                )
            } else {
                serverUrlsInput
            },
            urlsLp,
        )

        serverCard.addView(makeCardCaption(context, "可选 Open API 凭据（AppId / AppSecret，可留空）", d))

        val appIdInput = makeInput(context, state[0].appId, "AppId（可选）", false, d)
        val appSecretInput = makeInput(context, state[0].appSecret, "AppSecret（可选）", false, d)
        appSecretInput.inputType =
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        val wrappedAppId: View =
            if (hostActivity != null) {
                TvQrInputHelper.wrap(hostActivity, appIdInput, "弹幕 AppId") ?: appIdInput
            } else {
                appIdInput
            }
        val wrappedAppSecret: View =
            if (hostActivity != null) {
                TvQrInputHelper.wrap(
                    hostActivity,
                    appSecretInput,
                    "弹幕 AppSecret",
                    false,
                    true,
                    false,
                    null,
                ) ?: appSecretInput
            } else {
                appSecretInput
            }

        val credContainer = LinearLayout(context)
        credContainer.orientation = if (isTv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        credContainer.isBaselineAligned = false
        credContainer.clipChildren = false
        credContainer.clipToPadding = false
        val credWrapLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        credWrapLp.topMargin = dp(d, 6f)
        if (isTv) {
            val leftLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            leftLp.rightMargin = dp(d, 8f)
            credContainer.addView(wrappedAppId, leftLp)
            credContainer.addView(
                wrappedAppSecret,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        } else {
            val firstLp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            firstLp.bottomMargin = dp(d, 8f)
            credContainer.addView(wrappedAppId, firstLp)
            credContainer.addView(
                wrappedAppSecret,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        serverCard.addView(credContainer, credWrapLp)

        val serverFooter = LinearLayout(context)
        serverFooter.orientation = LinearLayout.HORIZONTAL
        serverFooter.isBaselineAligned = false
        serverFooter.gravity = Gravity.CENTER_VERTICAL
        serverFooter.clipChildren = false
        serverFooter.clipToPadding = false
        val sfLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        sfLp.topMargin = dp(d, 10f)
        val saveServerBtn =
            makePill(context, "保存服务配置", d, isTv, reducedMotion, PillStyle.PRIMARY)
        saveServerBtn.setPadding(dp(d, 16f), 0, dp(d, 16f), 0)
        serverFooter.addView(
            saveServerBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 34f)),
        )
        val serverFeedback = TextView(context)
        serverFeedback.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        serverFeedback.setTextColor(COLOR_GREEN)
        serverFeedback.visibility = View.GONE
        val fbLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        fbLp.leftMargin = dp(d, 10f)
        serverFooter.addView(serverFeedback, fbLp)
        serverCard.addView(serverFooter, sfLp)

        val serverCardLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        serverCardLp.bottomMargin = dp(d, 10f)
        advancedPane.addView(serverCard, serverCardLp)

        // Card B: Keyword & Regex Blocklist
        val blockCard = makeGlassCard(context, d, 18f)
        blockCard.orientation = LinearLayout.VERTICAL
        blockCard.setPadding(dp(d, 14f), dp(d, 12f), dp(d, 14f), dp(d, 12f))

        val rulesBadge = makeValueBadge(context, d)
        blockCard.addView(makeCardHeader(context, "屏蔽词管理", rulesBadge, d))
        blockCard.addView(makeCardCaption(context, "支持普通关键词或 re: 正则表达式，最多 100 条", d))

        val ruleInput = makeInput(context, "", "输入关键词或 re:剧透|打卡", false, d)
        val ruleInputLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        ruleInputLp.topMargin = dp(d, 6f)
        blockCard.addView(
            if (hostActivity != null) {
                TvQrInputHelper.wrap(hostActivity, ruleInput, "弹幕屏蔽规则")
            } else {
                ruleInput
            },
            ruleInputLp,
        )

        val ruleError = TextView(context)
        ruleError.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        ruleError.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        ruleError.visibility = View.GONE
        val errLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        errLp.topMargin = dp(d, 4f)
        blockCard.addView(ruleError, errLp)

        val ruleActions = LinearLayout(context)
        ruleActions.orientation = LinearLayout.HORIZONTAL
        ruleActions.isBaselineAligned = false
        ruleActions.gravity = Gravity.CENTER_VERTICAL
        ruleActions.clipChildren = false
        ruleActions.clipToPadding = false
        val raLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        raLp.topMargin = dp(d, 8f)
        val addRuleBtn = makePill(context, "添加屏蔽规则", d, isTv, reducedMotion, PillStyle.PRIMARY)
        addRuleBtn.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
        val clearRulesBtn = makePill(context, "清空规则", d, isTv, reducedMotion, PillStyle.SUBTLE)
        clearRulesBtn.setPadding(dp(d, 14f), 0, dp(d, 14f), 0)
        ruleActions.addView(
            addRuleBtn,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 34f)),
        )
        val clrLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(d, 34f))
        clrLp.leftMargin = dp(d, 8f)
        ruleActions.addView(clearRulesBtn, clrLp)
        blockCard.addView(ruleActions, raLp)

        val rulesSummary = TextView(context)
        rulesSummary.setTextColor(COLOR_TEXT_SECONDARY)
        rulesSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        val rsLp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        rsLp.topMargin = dp(d, 8f)
        blockCard.addView(rulesSummary, rsLp)

        advancedPane.addView(blockCard)
        bodyStack.addView(
            advancedPane,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        // =========================================================================
        // State Refresh & Wiring
        // =========================================================================
        val refreshAll = Runnable {
            val cfg = state[0]
            val originCount = cfg.createProvider().configuredOrigins.size

            summaryLine.text = formatConfigSummary(cfg)

            // Tab state
            tabDisplay.isSelected = activeTab[0] == 0
            tabAdvanced.isSelected = activeTab[0] == 1
            val advCount = originCount + cfg.blockRules.size
            tabAdvanced.text = if (advCount > 0) "源与屏蔽 · $advCount" else "源与屏蔽"
            stylePill(tabDisplay, tabDisplay.hasFocus(), d, isTv, reducedMotion)
            stylePill(tabAdvanced, tabAdvanced.hasFocus(), d, isTv, reducedMotion)
            displayPane.visibility = if (activeTab[0] == 0) View.VISIBLE else View.GONE
            advancedPane.visibility = if (activeTab[0] == 1) View.VISIBLE else View.GONE

            // Master switch
            masterToggle.isSelected = cfg.enabled
            masterToggle.text = if (cfg.enabled) "● 已开启" else "已关闭"
            stylePill(masterToggle, masterToggle.hasFocus(), d, isTv, reducedMotion)
            controlsCard.alpha = if (cfg.enabled) 1.0f else 0.72f

            // Badges
            rowsBadge.text = "${cfg.maxRows}行"
            fontBadge.text = "${cfg.fontSizeSp.roundToInt()}sp"
            speedBadge.text = formatSpeedShort(cfg.speedMultiplier)
            opacityBadge.text = "${(cfg.opacity * 100f).roundToInt()}%"
            areaBadge.text = formatAreaShort(cfg.displayArea)
            offsetBadge.text = formatOffsetShort(cfg.timeOffsetMs)

            // Row presets
            for (i in rowPresetValues.indices) {
                val pill = rowPills[i] ?: continue
                pill.isSelected = cfg.maxRows == rowPresetValues[i]
                stylePill(pill, pill.hasFocus(), d, isTv, reducedMotion)
            }
            // Font presets
            for (i in fontPresetValues.indices) {
                val pill = fontPills[i] ?: continue
                pill.isSelected = abs(cfg.fontSizeSp - fontPresetValues[i]) < 0.5f
                stylePill(pill, pill.hasFocus(), d, isTv, reducedMotion)
            }
            // Speed presets
            for (i in SPEED_OPTIONS.indices) {
                val pill = speedPills[i] ?: continue
                pill.isSelected = abs(cfg.speedMultiplier - SPEED_OPTIONS[i]) < 0.01f
                stylePill(pill, pill.hasFocus(), d, isTv, reducedMotion)
            }
            // Opacity presets
            for (i in opacityPresetValues.indices) {
                val pill = opacityPills[i] ?: continue
                pill.isSelected = abs(cfg.opacity - opacityPresetValues[i]) < 0.01f
                stylePill(pill, pill.hasFocus(), d, isTv, reducedMotion)
            }
            // Area presets
            for (i in AREA_OPTIONS.indices) {
                val pill = areaPills[i] ?: continue
                pill.isSelected = abs(cfg.displayArea - AREA_OPTIONS[i]) < 0.01f
                stylePill(pill, pill.hasFocus(), d, isTv, reducedMotion)
            }

            // Position chips
            scrollChip.isSelected = cfg.showScroll
            scrollChip.text = if (cfg.showScroll) "✓ 滚动" else "滚动"
            stylePill(scrollChip, scrollChip.hasFocus(), d, isTv, reducedMotion)

            topChip.isSelected = cfg.showTop
            topChip.text = if (cfg.showTop) "✓ 顶部" else "顶部"
            stylePill(topChip, topChip.hasFocus(), d, isTv, reducedMotion)

            bottomChip.isSelected = cfg.showBottom
            bottomChip.text = if (cfg.showBottom) "✓ 底部" else "底部"
            stylePill(bottomChip, bottomChip.hasFocus(), d, isTv, reducedMotion)

            // Time offset zero indicator
            offsetReset.isSelected = cfg.timeOffsetMs == 0L
            stylePill(offsetReset, offsetReset.hasFocus(), d, isTv, reducedMotion)

            // Advanced tab badges & rules summary
            serverBadge.text = if (originCount > 0) "已配置 $originCount 个" else "未配置"
            rulesBadge.text = "${cfg.blockRules.size} / ${BlockFilter.MAX_RULES}"
            rulesSummary.text = formatRulesSummary(cfg.blockRules)
        }
        refreshAll.run()

        // Tab switchers
        tabDisplay.setOnClickListener {
            if (activeTab[0] == 0) return@setOnClickListener
            activeTab[0] = 0
            scroll.scrollTo(0, 0)
            refreshAll.run()
        }
        tabAdvanced.setOnClickListener {
            if (activeTab[0] == 1) return@setOnClickListener
            activeTab[0] = 1
            scroll.scrollTo(0, 0)
            refreshAll.run()
        }

        // Reset display defaults (keeps custom server URLs & blocklist intact)
        resetBtn.setOnClickListener {
            state[0] = resetDisplayDefaults(state[0])
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }

        // Master enable switch
        masterToggle.setOnClickListener {
            val enable = !state[0].enabled
            val apply: (String) -> Unit = { scope ->
                setEnabled(context, scope, enable)
                state[0] = loadConfig(context, isTv, series)
                listener?.onDanmuConfigChanged(state[0])
                refreshAll.run()
            }
            if (series.isEmpty() || context !is MainActivity) {
                apply("")
            } else {
                AppDialog.Builder(context)
                    .setTitle(if (enable) "开启弹幕" else "关闭弹幕")
                    .setItems(arrayOf("本剧集", "全局")) { _, index ->
                        apply(if (index == 0) series else "")
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }

        // Row presets
        for (i in rowPresetValues.indices) {
            val rows = rowPresetValues[i]
            rowPills[i]?.setOnClickListener {
                val b = state[0].toBuilder()
                b.maxRows = rows
                state[0] = b.build()
                persistAndNotify(context, state[0], listener)
                refreshAll.run()
            }
        }

        // Font presets
        for (i in fontPresetValues.indices) {
            val fontSp = fontPresetValues[i]
            fontPills[i]?.setOnClickListener {
                val b = state[0].toBuilder()
                b.fontSizeSp = fontSp
                state[0] = b.build()
                persistAndNotify(context, state[0], listener)
                refreshAll.run()
            }
        }

        // Speed presets
        for (i in SPEED_OPTIONS.indices) {
            val speed = SPEED_OPTIONS[i]
            speedPills[i]?.setOnClickListener {
                val b = state[0].toBuilder()
                b.speedMultiplier = speed
                state[0] = b.build()
                persistAndNotify(context, state[0], listener)
                refreshAll.run()
            }
        }

        // Opacity presets
        for (i in opacityPresetValues.indices) {
            val opacity = opacityPresetValues[i]
            opacityPills[i]?.setOnClickListener {
                val b = state[0].toBuilder()
                b.opacity = opacity
                state[0] = b.build()
                persistAndNotify(context, state[0], listener)
                refreshAll.run()
            }
        }

        // Area presets
        for (i in AREA_OPTIONS.indices) {
            val area = AREA_OPTIONS[i]
            areaPills[i]?.setOnClickListener {
                val b = state[0].toBuilder()
                b.displayArea = area
                state[0] = b.build()
                persistAndNotify(context, state[0], listener)
                refreshAll.run()
            }
        }

        // Position toggles
        scrollChip.setOnClickListener {
            val b = state[0].toBuilder()
            b.showScroll = !state[0].showScroll
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }
        topChip.setOnClickListener {
            val b = state[0].toBuilder()
            b.showTop = !state[0].showTop
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }
        bottomChip.setOnClickListener {
            val b = state[0].toBuilder()
            b.showBottom = !state[0].showBottom
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }

        // Time offset stepper
        offsetMinus.setOnClickListener {
            val b = state[0].toBuilder()
            b.timeOffsetMs = clampTimeOffsetMs(state[0].timeOffsetMs - 500L)
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }
        offsetReset.setOnClickListener {
            val b = state[0].toBuilder()
            b.timeOffsetMs = 0L
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }
        offsetPlus.setOnClickListener {
            val b = state[0].toBuilder()
            b.timeOffsetMs = clampTimeOffsetMs(state[0].timeOffsetMs + 500L)
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }

        // Save server config
        saveServerBtn.setOnClickListener {
            val b = state[0].toBuilder()
            b.serverUrls = serverUrlsInput.text.toString().trim()
            b.appId = appIdInput.text.toString().trim()
            b.appSecret = appSecretInput.text.toString().trim()
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            val origins = state[0].createProvider().configuredOrigins.size
            serverFeedback.text =
                if (origins > 0) "✓ 已保存，生效 $origins 个服务源" else "已保存（当前未配置服务源）"
            serverFeedback.setTextColor(if (origins > 0) COLOR_GREEN else COLOR_TEXT_SECONDARY)
            serverFeedback.visibility = View.VISIBLE
            refreshAll.run()
        }

        // Blocklist actions
        addRuleBtn.setOnClickListener {
            val candidate = ruleInput.text.toString().trim()
            val vr = BlockFilter.validateRule(candidate)
            if (!vr.valid) {
                ruleError.text = vr.error
                ruleError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            if (state[0].blockRules.size >= BlockFilter.MAX_RULES) {
                ruleError.text = "屏蔽规则已达 100 条上限"
                ruleError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            ruleError.visibility = View.GONE
            val b = state[0].toBuilder()
            if (!b.blockRules.contains(candidate)) {
                b.blockRules.add(candidate)
            }
            state[0] = b.build()
            ruleInput.setText("")
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }
        clearRulesBtn.setOnClickListener {
            ruleError.visibility = View.GONE
            val b = state[0].toBuilder()
            b.blockRules.clear()
            state[0] = b.build()
            persistAndNotify(context, state[0], listener)
            refreshAll.run()
        }

        return shell
    }

    private fun persistAndNotify(
        context: Context,
        config: DanmuConfig,
        listener: OnConfigChangedListener?,
    ) {
        saveConfig(context, config, false)
        listener?.onDanmuConfigChanged(config)
    }

    private fun formatRulesSummary(rules: List<String>): String =
        KinoDanmuSettingsFormattingAndClamps.formatRulesSummary(rules)

    private enum class PillStyle {
        SEGMENT,
        CHIP,
        SWITCH,
        PRIMARY,
        SUBTLE,
    }

    private fun dp(density: Float, value: Float): Int = (value * density).roundToInt()

    private fun roundedShape(
        color: Int,
        radiusPx: Float,
        strokeColor: Int,
        strokePx: Int,
    ): GradientDrawable {
        val bg = GradientDrawable()
        bg.setColor(color)
        bg.cornerRadius = radiusPx
        if (strokePx > 0) {
            bg.setStroke(strokePx, strokeColor)
        }
        return bg
    }

    private fun makeGlassCard(context: Context, d: Float, radiusDp: Float): LinearLayout {
        val card = LinearLayout(context)
        card.clipChildren = false
        card.clipToPadding = false
        UiCompat.setBackground(
            card,
            roundedShape(COLOR_CARD_BG, radiusDp * d, COLOR_CARD_STROKE, maxOf(1, dp(d, 1f))),
        )
        return card
    }

    private fun makeSegmentTrack(context: Context, d: Float): LinearLayout {
        val track = LinearLayout(context)
        track.orientation = LinearLayout.HORIZONTAL
        track.isBaselineAligned = false
        track.gravity = Gravity.CENTER_VERTICAL
        track.clipChildren = false
        track.clipToPadding = false
        val p = dp(d, 2f)
        track.setPadding(p, p, p, p)
        UiCompat.setBackground(
            track,
            roundedShape(COLOR_TRACK_BG, 999f * d, COLOR_TRACK_STROKE, maxOf(1, dp(d, 1f))),
        )
        return track
    }

    private fun addSegmentPill(track: LinearLayout, pill: TextView, d: Float, isTv: Boolean) {
        val lp = LinearLayout.LayoutParams(0, dp(d, if (isTv) 28f else 34f), 1f)
        track.addView(pill, lp)
    }

    private fun addChip(
        row: LinearLayout,
        chip: TextView,
        d: Float,
        isTv: Boolean,
        addEndGap: Boolean,
    ) {
        val lp = LinearLayout.LayoutParams(0, dp(d, if (isTv) 30f else 36f), 1f)
        if (addEndGap) lp.rightMargin = dp(d, 6f)
        row.addView(chip, lp)
    }

    private fun makeValueBadge(context: Context, d: Float): TextView {
        val badge = TextView(context)
        badge.setTextColor(COLOR_ACCENT_TEXT)
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        badge.setTypeface(null, Typeface.BOLD)
        badge.isSingleLine = true
        badge.gravity = Gravity.CENTER
        badge.setPadding(dp(d, 8f), dp(d, 2f), dp(d, 8f), dp(d, 2f))
        UiCompat.setBackground(badge, roundedShape(COLOR_ACCENT_SOFT, 999f * d, 0, 0))
        return badge
    }

    private fun addControlRow(
        parent: LinearLayout,
        context: Context,
        label: String,
        valueBadge: TextView?,
        control: View,
        d: Float,
        isTv: Boolean,
        addTopDivider: Boolean,
    ) {
        if (addTopDivider) {
            val divider = View(context)
            divider.setBackgroundColor(COLOR_DIVIDER)
            val dlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
            dlp.leftMargin = dp(d, 14f)
            dlp.rightMargin = dp(d, 14f)
            parent.addView(divider, dlp)
        }

        val row = LinearLayout(context)
        row.clipChildren = false
        row.clipToPadding = false

        val title = TextView(context)
        title.text = label
        title.setTextColor(COLOR_TEXT_PRIMARY)
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 13.5f)
        title.setTypeface(null, Typeface.BOLD)
        title.isSingleLine = true

        if (isTv) {
            row.orientation = LinearLayout.HORIZONTAL
            row.isBaselineAligned = false
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(d, 14f), dp(d, 5f), dp(d, 14f), dp(d, 5f))

            val leftMeta = LinearLayout(context)
            leftMeta.orientation = LinearLayout.HORIZONTAL
            leftMeta.isBaselineAligned = false
            leftMeta.gravity = Gravity.CENTER_VERTICAL
            leftMeta.addView(title)
            if (valueBadge != null) {
                val blp =
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                blp.leftMargin = dp(d, 8f)
                leftMeta.addView(valueBadge, blp)
            }
            val leftLp = LinearLayout.LayoutParams(dp(d, 156f), ViewGroup.LayoutParams.WRAP_CONTENT)
            leftLp.rightMargin = dp(d, 12f)
            row.addView(leftMeta, leftLp)
            row.addView(
                control,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
        } else {
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(dp(d, 12f), dp(d, 9f), dp(d, 12f), dp(d, 9f))

            val header = LinearLayout(context)
            header.orientation = LinearLayout.HORIZONTAL
            header.isBaselineAligned = false
            header.gravity = Gravity.CENTER_VERTICAL
            header.addView(
                title,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
            )
            if (valueBadge != null) {
                header.addView(valueBadge)
            }
            row.addView(header)
            val ctlLp =
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            ctlLp.topMargin = dp(d, 7f)
            row.addView(control, ctlLp)
        }

        parent.addView(row)
    }

    private fun makeCardHeader(
        context: Context,
        title: String,
        badge: TextView?,
        d: Float,
    ): LinearLayout {
        val header = LinearLayout(context)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val tv = TextView(context)
        tv.text = title
        tv.setTextColor(COLOR_TEXT_PRIMARY)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
        tv.setTypeface(null, Typeface.BOLD)
        header.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (badge != null) {
            header.addView(badge)
        }
        return header
    }

    private fun makeCardCaption(context: Context, text: String, d: Float): TextView {
        val tv = TextView(context)
        tv.text = text
        tv.setTextColor(COLOR_TEXT_SECONDARY)
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        val lp =
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        lp.topMargin = dp(d, 4f)
        tv.layoutParams = lp
        return tv
    }

    private fun makePill(
        context: Context,
        text: String,
        d: Float,
        isTv: Boolean,
        reducedMotion: Boolean,
        style: PillStyle,
    ): TextView {
        val pill = TextView(context)
        pill.text = text
        pill.tag = style
        pill.gravity = Gravity.CENTER
        pill.isSingleLine = true
        pill.ellipsize = TextUtils.TruncateAt.END
        pill.isFocusable = true
        pill.isClickable = true
        pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 12.5f)
        pill.setPadding(dp(d, 8f), 0, dp(d, 8f), 0)
        UiCompat.setDefaultFocusHighlightEnabled(pill, false)
        stylePill(pill, false, d, isTv, reducedMotion)
        pill.setOnFocusChangeListener { _, hasFocus ->
            stylePill(pill, hasFocus, d, isTv, reducedMotion)
        }
        return pill
    }

    private fun stylePill(
        pill: TextView,
        focused: Boolean,
        d: Float,
        isTv: Boolean,
        reducedMotion: Boolean,
    ) {
        val style = (pill.tag as? PillStyle) ?: PillStyle.SEGMENT
        val selected = pill.isSelected
        val bg: GradientDrawable
        val textColor: Int
        val bold = focused || selected || style == PillStyle.PRIMARY

        if (focused) {
            bg = roundedShape(COLOR_FOCUS_FILL, 999f * d, TvDesignTokens.FOCUS_RIM_WHITE, maxOf(2, dp(d, 2f)))
            textColor = COLOR_FOCUS_TEXT
        } else if (style == PillStyle.SWITCH) {
            if (selected) {
                bg = roundedShape(COLOR_GREEN_SOFT, 999f * d, COLOR_GREEN_STROKE, maxOf(1, dp(d, 1f)))
                textColor = COLOR_TEXT_PRIMARY
            } else {
                bg = roundedShape(COLOR_PILL_IDLE, 999f * d, COLOR_CARD_STROKE, maxOf(1, dp(d, 1f)))
                textColor = COLOR_TEXT_SECONDARY
            }
        } else if (style == PillStyle.PRIMARY) {
            bg = roundedShape(TvDesignTokens.SURFACE_GLASS_HIGH, 999f * d, TvDesignTokens.STROKE_STRONG, maxOf(1, dp(d, 1f)))
            textColor = COLOR_TEXT_PRIMARY
        } else if (style == PillStyle.SUBTLE) {
            bg = roundedShape(COLOR_PILL_IDLE, 999f * d, COLOR_CARD_STROKE, maxOf(1, dp(d, 1f)))
            textColor = COLOR_PILL_IDLE_TEXT
        } else if (style == PillStyle.CHIP) {
            if (selected) {
                bg = roundedShape(TvDesignTokens.SURFACE_GLASS_HIGH, 999f * d, TvDesignTokens.STROKE_STRONG, maxOf(1, dp(d, 1f)))
                textColor = COLOR_TEXT_PRIMARY
            } else {
                bg = roundedShape(TvDesignTokens.SURFACE_GLASS_LOW, 999f * d, COLOR_TRACK_STROKE, maxOf(1, dp(d, 1f)))
                textColor = COLOR_TEXT_SECONDARY
            }
        } else {
            // SEGMENT
            if (selected) {
                bg = roundedShape(TvDesignTokens.SURFACE_GLASS_HIGH, 999f * d, TvDesignTokens.STROKE_SPECULAR, maxOf(1, dp(d, 1f)))
                textColor = COLOR_TEXT_PRIMARY
            } else {
                bg = roundedShape(0x00000000, 999f * d, 0, 0)
                textColor = COLOR_PILL_IDLE_TEXT
            }
        }

        UiCompat.setBackground(pill, bg)
        pill.setTextColor(textColor)
        pill.setTypeface(null, if (bold) Typeface.BOLD else Typeface.NORMAL)
        val scale = if (focused && isTv && !reducedMotion) TvDesignTokens.PILL_FOCUS_SCALE else 1.0f
        pill.scaleX = scale
        pill.scaleY = scale
        UiCompat.setElevation(pill, 0f)
    }

    private fun makeInput(
        context: Context,
        initial: String,
        hint: String,
        multiline: Boolean,
        d: Float,
    ): EditText {
        val et = EditText(context)
        et.setText(initial)
        et.hint = hint
        et.setTextColor(COLOR_TEXT_PRIMARY)
        et.setHintTextColor(COLOR_TEXT_SECONDARY)
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        et.isFocusable = true
        et.setPadding(dp(d, 12f), dp(d, 8f), dp(d, 12f), dp(d, 8f))
        UiCompat.setDefaultFocusHighlightEnabled(et, false)
        UiCompat.setBackground(
            et,
            roundedShape(TvDesignTokens.SURFACE_GLASS_LOW, 12f * d, TvDesignTokens.STROKE_HAIRLINE, maxOf(1, dp(d, 1f))),
        )
        et.setOnFocusChangeListener { _, hasFocus ->
            UiCompat.setBackground(
                et,
                roundedShape(
                    if (hasFocus) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                    12f * d,
                    if (hasFocus) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                    maxOf(1, dp(d, if (hasFocus) 2f else 1f)),
                ),
            )
        }
        if (multiline) {
            et.inputType =
                InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    InputType.TYPE_TEXT_VARIATION_URI
            et.minLines = 2
            et.maxLines = 3
            et.gravity = Gravity.TOP or Gravity.LEFT
        } else {
            et.isSingleLine = true
        }
        return et
    }
}
