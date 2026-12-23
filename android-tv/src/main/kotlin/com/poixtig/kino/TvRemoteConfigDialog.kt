// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.glass.GlassworkSurface
import com.poixtig.kino.hud.PlayerHudPrefs
import com.poixtig.kino.source.Warehouse
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * Wide TV QR modal hosting the All-in-One LAN Mobile Web Admin Console ([TvRemoteConfigServer]).
 * Keeps screen awake during configuration and applies every phone edit directly to the TV state
 * with live activity feedback.
 */
internal object TvRemoteConfigDialog {

    @JvmStatic
    fun createAdminDelegate(a: MainActivity?): TvRemoteConfigServer.AdminDelegate {
        val needsRecreate = AtomicBoolean(false)
        val refreshQueued = AtomicBoolean(false)
        return TvAdminDelegate(
            a,
            needsRecreate,
            MainActivity.Done { msg ->
                if (a == null || a.ui == null || a.isFinishing || a.isDestroyed) return@Done
                if (needsRecreate.get()) {
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed) return@post
                        if (needsRecreate.getAndSet(false)) a.recreate()
                    }
                    return@Done
                }
                if (msg != null
                    && (msg.contains("导航栏") || msg.contains("设置"))
                    && refreshQueued.compareAndSet(false, true)
                ) {
                    a.ui.postDelayed(
                        {
                            refreshQueued.set(false)
                            if (a.isFinishing || a.isDestroyed) return@postDelayed
                            if (needsRecreate.getAndSet(false)) a.recreate() else a.refresh()
                        },
                        200L,
                    )
                }
            },
        )
    }

    @JvmStatic
    fun appendTabParam(baseUrl: String?, initialTab: String?): String {
        if (baseUrl.isNullOrEmpty() || initialTab == null) return baseUrl ?: ""
        val clean = initialTab.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return baseUrl
        return baseUrl + (if (baseUrl.contains("?")) "&tab=" else "?tab=") + clean
    }

    @JvmStatic
    fun show(a: MainActivity?, onDone: Runnable?) {
        show(a, onDone, null)
    }

    @JvmStatic
    fun show(a: MainActivity?, onDone: Runnable?, initialTab: String?) {
        if (a == null || a.isFinishing) return
        if (!KinoCompanionServer.isRunning()) {
            try {
                KinoCompanionServer.start(a)
            } catch (_: Throwable) {
            }
        }
        if (KinoCompanionServer.isRunning()) {
            KinoCompanionServer.showQrDialog(a, initialTab)
            return
        }
        val ip: String? =
            try {
                PhoneConfigDialog.lanAddress()
            } catch (_: Exception) {
                a.toast("未检测到局域网 IP，请确保电视已连接 Wi-Fi 或网线")
                return
            }
        if (ip == null || ip.trim().isEmpty()) {
            a.toast("未检测到局域网 IP，请确保电视已连接 Wi-Fi 或网线")
            return
        }

        val changed = AtomicBoolean(false)
        val needsRecreate = AtomicBoolean(false)
        val statusRef = arrayOfNulls<TextView>(1)
        val composeHandleRef = arrayOfNulls<com.poixtig.kino.compose.ComposeQrModalHandle>(1)

        val pushStatus =
            MainActivity.Done<String> { msg ->
                changed.set(true)
                if (a.ui != null) {
                    a.ui.post {
                        if (!a.isFinishing) {
                            composeHandleRef[0]?.updateStatus("✓ $msg")
                            val tv = statusRef[0]
                            if (tv != null) {
                                tv.text = "✓ $msg"
                                tv.setTextColor(0xFFE8ECF2.toInt())
                            }
                        }
                    }
                }
            }

        val server: TvRemoteConfigServer =
            try {
                TvRemoteConfigServer(ip, TvAdminDelegate(a, needsRecreate, pushStatus))
            } catch (err: Exception) {
                a.toast("无法启动局域网全能配置服务：" + a.message(err))
                return
            }

        KinoCompanionServer.registerActiveRoute("remote", "电视全能配置", server.port())
        val companionUrl =
            if (KinoCompanionServer.isRunning()) KinoCompanionServer.currentRouteUrl("remote") else ""
        val baseUrl = if (companionUrl.isNotEmpty()) companionUrl else server.url()
        val url = appendTabParam(baseUrl, initialTab)
        val qrSize = min(a.dp(176f), max(a.dp(132f), (a.windowHeight() * 0.30f).roundToInt()))
        var qrBmp: Bitmap? = null
        try {
            qrBmp = TvQrInputHelper.renderQrBitmap(url, qrSize)
        } catch (_: Throwable) {
        }

        if (a.isTvDevice()) {
            val expiryHolder = arrayOfNulls<Runnable>(1)
            val handle = com.poixtig.kino.compose.KinoComposeQrModal.show(
                a = a,
                initialState = com.poixtig.kino.compose.ComposeQrModalState(
                    title = "手机扫码全能配置",
                    subtitle = "同一局域网手机浏览器扫码，一站配置导航栏、多仓订阅、线路核验、TMDB、弹幕字幕与云同步 · 有效 15 分钟",
                    urlText = url,
                    statusText = "等待手机扫码连接…",
                    qrBitmap = qrBmp,
                ),
                onDismissed = {
                    expiryHolder[0]?.let { a.ui?.removeCallbacks(it) }
                    server.close()
                    try {
                        a.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } catch (_: Throwable) {
                    }
                    if (needsRecreate.get()) {
                        a.recreate()
                    } else if (changed.get()) {
                        if (onDone != null) onDone.run() else a.refresh()
                    }
                },
            )
            composeHandleRef[0] = handle
            try {
                handle.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                a.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } catch (_: Throwable) {
            }
            val expiry = Runnable {
                if (handle.dialog.isShowing) {
                    handle.dismiss()
                    a.toast("全能配置二维码已过期，可重新打开")
                }
            }
            expiryHolder[0] = expiry
            a.ui?.postDelayed(expiry, TvRemoteConfigServer.TTL_MS)
            return
        }

        val panel = a.row()
        panel.tag = "tv-remote-config-panel"
        panel.clipChildren = false
        panel.clipToPadding = false
        panel.gravity = Gravity.CENTER_VERTICAL
        panel.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))

        val leftCol = a.vertical()
        leftCol.gravity = Gravity.CENTER_HORIZONTAL
        val qrFrame = FrameLayout(a)
        val quiet = GradientDrawable().apply {
            setColor(Color.WHITE)
            cornerRadius = a.dp(12f).toFloat()
        }
        qrFrame.background = quiet
        val qPad = a.dp(8f)
        qrFrame.setPadding(qPad, qPad, qPad, qPad)
        val qrImg = ImageView(a)
        qrImg.tag = "tv-remote-config-qr"
        qrImg.contentDescription = "手机扫码全能配置二维码"
        if (qrBmp != null) qrImg.setImageBitmap(qrBmp)
        qrFrame.addView(qrImg, FrameLayout.LayoutParams(qrSize, qrSize))
        leftCol.addView(qrFrame, LinearLayout.LayoutParams(-2, -2))

        val ttlCap = a.text("有效 15 分钟 · 关闭即停止服务", 11.5f, MainActivity.MUTED)
        ttlCap.gravity = Gravity.CENTER
        ttlCap.setPadding(0, a.dp(6f), 0, 0)
        leftCol.addView(ttlCap)
        val leftLp = LinearLayout.LayoutParams(-2, -2)
        leftLp.rightMargin = a.dp(20f)
        panel.addView(leftCol, leftLp)

        val rightCol = a.vertical()
        rightCol.clipChildren = false
        rightCol.clipToPadding = false

        val headline = a.text("同一局域网手机浏览器扫码，一站配置电视全部内容", 14.5f, MainActivity.WHITE)
        headline.setTypeface(null, Typeface.BOLD)
        rightCol.addView(headline)
        a.gap(rightCol, 6)

        val features =
            a.text(
                "• 顶部导航栏：自由显示/隐藏板块、排序、改名与切换布局\n" +
                    "• 多仓管理：批量粘贴导入仓库、启停/刷新/切换子仓库\n" +
                    "• 源管理：搜索筛选、切换默认线路、置顶/改分组/编辑/删改恢复\n" +
                    "• 一键核验与清理：并发检测全源耗时、清理失效源与电视缓存\n" +
                    "• 全部电视设置：TMDB Key、播放解码、弹幕字幕、外观与云同步",
                12.5f,
                0xffcbd6e6.toInt(),
            )
        features.setLineSpacing(a.dp(3f).toFloat(), 1.05f)
        rightCol.addView(features)
        a.gap(rightCol, 10)

        val urlTv = a.text(url, 12f, 0xff7dd3fc.toInt())
        urlTv.tag = "tv-remote-config-url"
        urlTv.isSingleLine = true
        urlTv.ellipsize = TextUtils.TruncateAt.MIDDLE
        urlTv.setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
        urlTv.background = TvSurface.rounded(0x28000000, a.dp(10f).toFloat(), 0x2cffffff, 1)
        rightCol.addView(urlTv, LinearLayout.LayoutParams(-1, -2))
        a.gap(rightCol, 8)

        val statusTv = a.text("等待手机扫码连接…", 12.5f, 0xff93c5fd.toInt())
        statusTv.tag = "tv-remote-config-status"
        statusRef[0] = statusTv
        rightCol.addView(statusTv)

        panel.addView(rightCol, LinearLayout.LayoutParams(0, -2, 1f))

        val dialog =
            AppDialog.Builder(a)
                .setTitle("手机扫码全能配置")
                .setWide(true)
                .setView(panel)
                .setNeutralButton("本地一键核验") { _, _ -> TvSourceHealthTools.showVerifyDialog(a, onDone) }
                .setPositiveButton("刷新二维码") { _, _ -> show(a, onDone) }
                .setNegativeButton("完成", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
                .create()

        val expiry = Runnable {
            if (dialog.isShowing) {
                dialog.dismiss()
                a.toast("全能配置二维码已过期，可重新打开")
            }
        }
        dialog.setOnDismissListener {
            a.ui?.removeCallbacks(expiry)
            server.close()
            releaseKeepScreenOn(a, dialog)
            if (needsRecreate.get()) {
                a.recreate()
            } else if (changed.get()) {
                if (onDone != null) onDone.run() else a.refresh()
            }
        }
        dialog.show()
        acquireKeepScreenOn(a, dialog)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.requestFocus()
        a.ui?.postDelayed(expiry, TvRemoteConfigServer.TTL_MS)
    }

    private fun acquireKeepScreenOn(a: MainActivity?, dialog: AppDialog?) {
        try {
            dialog?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            a?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } catch (_: Throwable) {
        }
    }

    private fun releaseKeepScreenOn(a: MainActivity?, dialog: AppDialog?) {
        try {
            dialog?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (a != null && a.player == null) {
                a.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (_: Throwable) {
        }
    }

    private class TvAdminDelegate(
        private val a: MainActivity?,
        private val needsRecreate: AtomicBoolean,
        private val pushStatus: MainActivity.Done<String>,
    ) : TvRemoteConfigServer.AdminDelegate {

        private fun interface UiTask {
            @Throws(Exception::class)
            fun run()
        }

        @Throws(Exception::class)
        private fun runOnUiSync(task: UiTask) {
            if (a == null || a.isFinishing || a.isDestroyed) {
                throw Exception("电视已离线")
            }
            if (a.ui == null) {
                task.run()
                return
            }
            val latch = CountDownLatch(1)
            val err = AtomicReference<Throwable?>()
            a.ui.post {
                try {
                    if (!a.isFinishing && !a.isDestroyed) task.run()
                } catch (t: Throwable) {
                    err.set(t)
                } finally {
                    latch.countDown()
                }
            }
            if (!latch.await(12, TimeUnit.SECONDS)) {
                throw Exception("电视响应超时")
            }
            val thrown = err.get()
            if (thrown != null) {
                throw if (thrown is Exception) thrown else Exception(thrown)
            }
        }

        @Throws(Exception::class)
        private fun okMsg(message: String): JSONObject =
            JSONObject().put("ok", true).put("message", message)

        @Throws(Exception::class)
        override fun buildStateJson(): JSONObject {
            val host = requireNotNull(a)
            val root = JSONObject()
            root.put("version", UpdateManager.installedVersion(host))
            val selectedKey = if (host.prefs != null) host.prefs.getString(Prefs.SELECTED_SITE, "") else ""
            var currentSiteName = ""
            if (host.config?.sites != null) {
                for (s in host.config!!.sites) {
                    if (s != null && selectedKey == s.key) {
                        currentSiteName = s.name
                        break
                    }
                }
            }
            root.put("currentSiteKey", selectedKey)
            root.put("currentSiteName", currentSiteName)

            val nav = JSONObject()
            nav.put("mode", if (host.useLeftDock()) 1 else 0)
            val navRaw = JSONObject(TvNavConfig.toJson(TvNavConfig.load(host)))
            nav.put("items", navRaw.optJSONArray("items"))
            root.put("nav", nav)

            val subsArr = JSONArray()
            if (host.multiSourceStore != null && host.configStore != null && !host.privateMode) {
                val lib = ConfigLibrary(host.configStore.directory)
                val activeRaw = host.config?.raw ?: ""
                val activeOrigin = host.configOrigin ?: ""
                val st = host.multiSourceStore.ensureMigrated(lib, activeRaw, activeOrigin, selectedKey)
                for (r in st.subscriptions) {
                    val o = JSONObject()
                    o.put("id", r.id)
                    o.put("name", SourceDisplayName.format(host, r.name))
                    o.put("origin", r.origin ?: "")
                    o.put("http", r.origin != null && Cms.isHttp(r.origin))
                    o.put("enabled", r.enabled)
                    o.put("current", r.enabled && r.id == st.currentSubscriptionId)
                    o.put("totalSiteCount", r.totalSiteCount)
                    o.put("loadedSiteCount", r.loadedSiteCount)
                    o.put("lastError", r.lastError ?: "")
                    subsArr.put(o)
                }
            }
            root.put("subs", subsArr)

            val depotsArr = JSONArray()
            val depots = host.config?.depots
            if (depots != null) {
                for (i in 0 until depots.length()) {
                    val d = depots.optJSONObject(i) ?: continue
                    val dUrl = d.optString("url", "")
                    val out = JSONObject()
                    out.put("name", SourceDisplayName.format(host, d.optString("name", "子仓库 ${i + 1}")))
                    out.put("url", dUrl)
                    out.put("active", dUrl.isNotEmpty() && dUrl == host.config!!.origin)
                    depotsArr.put(out)
                }
            }
            root.put("depots", depotsArr)

            val sitesArr = JSONArray()
            if (host.config?.sites != null) {
                val overriddenIds = SourcePicker.overriddenSiteIds(host, host.config)
                for (s in host.config!!.sites) {
                    if (s == null) continue
                    val avail = host.available(s)
                    val sid = s.siteId()
                    val o = JSONObject()
                    o.put("key", s.key ?: "")
                    o.put("siteId", sid)
                    o.put("name", SourceDisplayName.format(host, s.name))
                    o.put("group", SourceDisplayName.format(host, SourcePicker.siteGroup(s)))
                    o.put("api", s.api ?: "")
                    o.put("playUrl", s.playUrl ?: "")
                    o.put("ext", if (s.ext == null) "" else s.ext.toString())
                    o.put("searchable", s.searchable)
                    o.put("available", avail)
                    o.put("current", selectedKey == s.key)
                    o.put("preferred", avail && SourcePreferences.isPreferred(host, s))
                    o.put("overridden", overriddenIds.contains(sid) || (s.key != null && overriddenIds.contains(s.key)))
                    sitesArr.put(o)
                }
            }
            root.put("sites", sitesArr)

            val removedArr = JSONArray()
            for (pair in SourcePicker.listRemovedSitesProgrammatic(host)) {
                removedArr.put(JSONObject().put("id", pair[0]).put("name", SourceDisplayName.format(host, pair[1])))
            }
            root.put("removedSites", removedArr)

            root.put("verify", TvSourceHealthTools.snapshot().toJson())
            root.put("cache", TvCacheManager.measure(host).toJson())
            root.put("cachePolicy", TvCacheManager.policyToJson(host))
            root.put("settings", buildSettingsJson())
            return root
        }

        @Throws(Exception::class)
        private fun buildSettingsJson(): JSONObject {
            val host = requireNotNull(a)
            val s = JSONObject()
            val all: Map<String, *> = host.prefs?.all ?: Collections.emptyMap<String, Any>()
            s.put("subscription_auto_update", safeBool(all, Prefs.SUBSCRIPTION_AUTO_UPDATE, true))
            s.put("search_threads", safeInt(all, Prefs.SEARCH_THREADS, 8))
            s.put("search_timeout", safeInt(all, Prefs.SEARCH_TIMEOUT, 20))
            s.put("webview_js_fallback", safeBool(all, Prefs.WEBVIEW_JS_FALLBACK, true))
            s.put("experimental_csp", safeBool(all, Prefs.EXPERIMENTAL_CSP, true))
            s.put("only_allow_https_plugins", safeBool(all, Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false))
            s.put("live_epg_url", safeStr(all, Prefs.LIVE_EPG_URL, ""))
            s.put("live_udpxy_url", safeStr(all, Prefs.LIVE_UDPXY_URL, ""))
            s.put("live_high_quality", safeBool(all, Prefs.LIVE_HIGH_QUALITY, true))
            s.put("live_merge_sources", safeBool(all, Prefs.LIVE_MERGE_SOURCES, true))
            s.put("tmdb_api_key", "")
            s.put("tmdb_api_key_set", TvTmdbArtworkClient.hasValidApiKey(host))
            s.put("tmdb_api_proxy", TvTmdbArtworkClient.getApiProxy(host))
            s.put("tmdb_image_proxy", TvTmdbArtworkClient.getImageProxy(host))
            s.put("player_prewarm", safeBool(all, Prefs.PLAYER_PREWARM, true))
            s.put("auto_play_detail", safeBool(all, Prefs.AUTO_PLAY_DETAIL, false))
            s.put("auto_next", safeBool(all, Prefs.AUTO_NEXT, true))
            s.put("aspect", safeInt(all, Prefs.ASPECT, 0))
            s.put("community_skip_enabled", TvCommunitySkipClient.isEnabled(host))
            s.put("player_skip_countdown", PlayerHudPrefs.isSkipCountdownEnabled(host))
            s.put("repeat_mode", safeInt(all, Prefs.REPEAT_MODE, 0))
            s.put("audio_effect", safeInt(all, Prefs.AUDIO_EFFECT, 0))
            s.put("loudness_boost", safeInt(all, Prefs.LOUDNESS_BOOST, 0))
            s.put("picture_effect", safeInt(all, Prefs.PICTURE_EFFECT, 0))
            s.put("player_engine", safeInt(all, Prefs.PLAYER_ENGINE, 0))
            s.put("decoder_mode", safeInt(all, Prefs.DECODER_MODE, 0))
            s.put("video_output", safeInt(all, Prefs.VIDEO_OUTPUT, 0))
            s.put("tunneled_playback", safeBool(all, Prefs.TUNNELED_PLAYBACK, false))
            s.put("hdr_tone_mapping", safeBool(all, Prefs.HDR_TONE_MAPPING, true))
            s.put("anime4k_enabled", safeBool(all, Prefs.ANIME4K_ENABLED, false))
            s.put("hls_proxy_enabled", safeBool(all, Prefs.HLS_PROXY_ENABLED, true))
            s.put("hls_ad_strip", safeBool(all, Prefs.HLS_AD_STRIP, true))
            s.put("media_cache_mb", safeInt(all, Prefs.MEDIA_CACHE_MB, 256))
            s.put("buffer_seconds", safeInt(all, Prefs.BUFFER_SECONDS, 30))
            s.put("software_audio", safeBool(all, Prefs.SOFTWARE_AUDIO, false))
            s.put("prefer_aac", safeBool(all, Prefs.PREFER_AAC, false))
            s.put("danmaku_default", safeBool(all, Prefs.DANMAKU_DEFAULT, true))
            val dm = DanmuSettingsPanel.loadConfig(host, true)
            s.put("danmu_enabled", dm.enabled)
            s.put("danmu_server_urls", dm.serverUrls)
            s.put("danmu_display_area", dm.displayArea.toString())
            s.put("danmu_font_size", dm.fontSizeSp.roundToInt())
            s.put("danmu_opacity", dm.opacity.toString())
            s.put("danmu_max_rows", dm.maxRows)
            s.put("danmu_show_scroll", dm.showScroll)
            s.put("danmu_show_top", dm.showTop)
            s.put("danmu_show_bottom", dm.showBottom)
            s.put("subtitle_size", Prefs.clampSubtitleSize(safeInt(all, Prefs.SUBTITLE_SIZE, 45)))
            s.put("subtitle_bottom", Prefs.clampSubtitleBottom(safeInt(all, Prefs.SUBTITLE_BOTTOM, 24)))
            s.put("subtitle_style", Prefs.clampSubtitleStyle(safeInt(all, Prefs.SUBTITLE_STYLE, 0)))
            s.put("audio_track_preference", safeInt(all, Prefs.AUDIO_TRACK_PREFERENCE, 0))
            s.put("tv_bg_mode", HomeAmbient.effectiveBgMode(host))
            s.put("tv_glow_preset", Prefs.clampGlowPreset(safeInt(all, Prefs.TV_GLOW_PRESET, 0)))
            s.put("tv_ambient_percent", safeInt(all, Prefs.TV_AMBIENT_PERCENT, 80))
            s.put("tv_player_style", safeInt(all, Prefs.TV_PLAYER_STYLE, 0))
            s.put("ui_scale_percent", TvLayoutPolicy.percent(safeInt(all, Prefs.UI_SCALE_PERCENT, 100)))
            s.put("nav_scale_percent", Prefs.clampNavScale(safeInt(all, Prefs.NAV_SCALE_PERCENT, 100)))
            s.put("home_columns", safeInt(all, Prefs.HOME_COLUMNS, 5))
            s.put("tv_glass_tier", TvGlassTier.clampPref(safeInt(all, Prefs.TV_GLASS_TIER, 0)))
            s.put("tv_focus_sound", safeBool(all, Prefs.TV_FOCUS_SOUND, true))
            s.put("reduced_transparency", safeBool(all, Prefs.REDUCED_TRANSPARENCY, false))
            s.put("reduced", safeBool(all, Prefs.REDUCED, false))
            s.put("tv_player_top_right_hud", safeBool(all, Prefs.TV_PLAYER_TOP_RIGHT_HUD, true))
            s.put("player_slim_progress", PlayerHudPrefs.isSlimProgressEnabled(host))
            s.put("player_start_spec_hud", PlayerHudPrefs.isStartSpecHudEnabled(host))
            s.put("cache_auto_mode", TvCacheManager.getAutoMode(host))
            s.put("cache_limit_mb", TvCacheManager.getCacheLimitMb(host))
            s.put("webdav_url", safeStr(all, Prefs.WEBDAV_URL, ""))
            s.put("webdav_user", safeStr(all, Prefs.WEBDAV_USER, ""))
            s.put("webdav_auto", safeBool(all, Prefs.WEBDAV_AUTO, false))
            s.put("webdav_sync_subs", safeBool(all, Prefs.WEBDAV_SYNC_SUBS, true))
            s.put("update_mode", UpdateManager.get(host).mode())
            return s
        }

        @Throws(Exception::class)
        override fun handleNavAction(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            if (body.optBoolean("reset", false)) {
                runOnUiSync {
                    TvNavConfig.reset(host)
                    host.prefs
                        .edit()
                        .putInt(Prefs.TV_NAVIGATION_MODE, 0)
                        .putInt(Prefs.TV_DOCK_POSITION, 1)
                        .apply()
                }
                pushStatus.accept("已恢复默认导航栏配置")
                return okMsg("已恢复默认导航栏 ✓")
            }
            val mode = if (body.optInt("mode", if (host.useLeftDock()) 1 else 0) == 1) 1 else 0
            val parsed =
                if (body.has("items")) TvNavConfig.parseJson(body.toString()) else TvNavConfig.load(host)
            runOnUiSync {
                TvNavConfig.save(host, parsed)
                val ed = host.prefs.edit()
                if (mode == 0) {
                    ed.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1)
                } else {
                    ed.putInt(Prefs.TV_NAVIGATION_MODE, 1)
                }
                ed.apply()
            }
            val visibleCount = TvNavConfig.visibleModules(parsed).size
            pushStatus.accept("已同步导航栏（显示 $visibleCount 个板块）")
            return okMsg("导航栏已保存到电视（显示 $visibleCount 个板块）✓")
        }

        @Throws(Exception::class)
        override fun handleSubsAction(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            val action = body.optString("action", "").trim()
            if ("import" == action) {
                val urls = body.optString("urls", "").trim()
                val append = body.optBoolean("append", true)
                val specs = SubscriptionManager.parseImportSpecsStrict(urls)
                val merged = SourceController.fetchAndMergeImportSpecs(host, specs, append)
                runOnUiSync { host.saveConfig(merged.config, merged.origin) }
                val msg = "已导入 ${merged.sourceCount} 个源（共 ${merged.config.sites.size} 条线路）"
                pushStatus.accept(msg)
                return okMsg(msg)
            }
            if ("refreshAll" == action) {
                runOnUiSync { SourceController.runDailyAutoUpdateIfNeeded(host, true) }
                pushStatus.accept("已触发刷新全部在线订阅源")
                return okMsg("正在后台刷新全部在线订阅源…")
            }
            if ("switchDepot" == action) {
                val idx = body.optInt("index", -1)
                val depots = host.config?.depots
                if (depots == null || idx < 0 || idx >= depots.length()) {
                    throw Exception("子仓库索引无效")
                }
                val rowObj = depots.optJSONObject(idx) ?: throw Exception("子仓库数据无效")
                val url = rowObj.optString("url", "").trim()
                val dName = rowObj.optString("name", url)
                val rowSubId = rowObj.optString("_subId", "")
                val rowWarehouseRoot =
                    if (rowObj.optString("_warehouseRoot", "").isNotEmpty()) {
                        rowObj.optString("_warehouseRoot", "")
                    } else {
                        host.config!!.warehouse ?: ""
                    }
                val selected = Cms.parseConfig(SourceController.fetchImport(host, url), url)
                if (host.multiSourceStore != null
                    && host.configStore != null
                    && !host.privateMode
                    && host.multiSourceStore.readState().initialized
                ) {
                    val lib = ConfigLibrary(host.configStore.directory)
                    host.multiSourceStore.switchSubscriptionDepot(
                        lib, rowSubId, rowWarehouseRoot, selected, System.currentTimeMillis()
                    )
                    val built =
                        host.multiSourceStore.buildEffectiveConfig(
                            lib,
                            host.prefs.getString(Prefs.PREFERRED_SITE, ""),
                        ) { cfg, st -> SourceController.available(host, cfg, st) }
                    runOnUiSync {
                        host.applyMultiSourceEffectiveBuild(built, false, 0, 0, "已切换子仓库：$dName")
                    }
                } else {
                    val previous = host.config
                    val combined =
                        Warehouse.retainDirectory(
                            selected.raw,
                            selected.origin,
                            previous?.raw ?: "{}",
                        ) { raw -> JSONObject(Cms.withoutComments(raw)) }
                    val ready = Cms.parseConfig(combined, selected.origin)
                    runOnUiSync { host.saveConfig(ready, selected.origin) }
                }
                pushStatus.accept("已切换子仓库：$dName")
                return okMsg("已切换子仓库：$dName")
            }
            if (host.multiSourceStore == null || host.configStore == null || host.privateMode) {
                throw Exception("当前模式暂不支持多仓管理")
            }
            val store = host.multiSourceStore
            val lib = ConfigLibrary(host.configStore.directory)
            val subId = body.optString("id", "").trim()
            if (subId.isEmpty()) throw Exception("缺少订阅 ID")
            if ("toggle" == action) {
                val enabled = body.optBoolean("enabled", true)
                store.setSubscriptionEnabled(subId, enabled)
                applyMultiSourceBuild(store, lib, if (enabled) "已启用订阅" else "已停用订阅")
                return okMsg(if (enabled) "已启用订阅 ✓" else "已停用订阅 ✓")
            }
            if ("setCurrent" == action) {
                val rec = store.readState().findById(subId) ?: throw Exception("未找到该订阅")
                val sites = store.listSitesInSubscription(lib, rec)
                val pick = sites.firstOrNull { it != null && !rec.disabledSiteKeys.contains(it.key) }
                    ?: throw Exception("该订阅内暂无可用线路")
                val stableKey = TvMultiSourceStore.stableSiteKey(rec.id, pick.key)
                store.setCurrentSite(stableKey, rec.id, pick.key)
                val cleanRec = SourceDisplayName.format(host, rec.name)
                applyMultiSourceBuild(store, lib, "当前浏览已切换为「$cleanRec」")
                return okMsg("当前浏览已切换为「$cleanRec」")
            }
            if ("rename" == action) {
                val name = body.optString("name", "").trim()
                if (name.isEmpty()) throw Exception("名称不能为空")
                store.renameSubscription(lib, subId, name)
                applyMultiSourceBuild(store, lib, "已重命名订阅为「$name」")
                return okMsg("已重命名为「$name」")
            }
            if ("refresh" == action) {
                val updated =
                    store.refreshSingleSubscription(
                        lib,
                        subId,
                        { url -> SourceController.fetchImport(host, url) },
                        System.currentTimeMillis(),
                    )
                applyMultiSourceBuild(store, lib, if (updated) "已刷新订阅" else "订阅已是最新")
                return okMsg(if (updated) "已刷新订阅 ✓" else "订阅已是最新 ✓")
            }
            if ("delete" == action) {
                store.deleteSubscription(lib, subId)
                applyMultiSourceBuild(store, lib, "已删除订阅")
                return okMsg("已删除订阅 ✓")
            }
            throw Exception("未知的多仓操作：$action")
        }

        @Throws(Exception::class)
        private fun applyMultiSourceBuild(store: TvMultiSourceStore, lib: ConfigLibrary, msg: String) {
            val host = requireNotNull(a)
            val built =
                store.buildEffectiveConfig(
                    lib,
                    host.prefs.getString(Prefs.PREFERRED_SITE, ""),
                ) { cfg, st -> SourceController.available(host, cfg, st) }
            runOnUiSync {
                SourcePicker.invalidatePickerCache()
                host.applyMultiSourceEffectiveBuild(built, false, 0, 0, msg)
            }
            pushStatus.accept(msg)
        }

        @Throws(Exception::class)
        override fun handleSitesAction(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            val action = body.optString("action", "").trim()
            if ("select" == action) {
                val key = body.optString("key", "").trim()
                val ok = AtomicBoolean(false)
                runOnUiSync { ok.set(SourcePicker.selectSiteProgrammatic(host, key)) }
                if (!ok.get()) throw Exception("该线路暂不可用或不存在")
                pushStatus.accept("已切换默认线路")
                return okMsg("已切换默认线路 ✓")
            }
            if ("prefer" == action) {
                val key = body.optString("key", "").trim()
                val nowPref = AtomicBoolean(false)
                runOnUiSync { nowPref.set(SourcePicker.togglePreferredSiteProgrammatic(host, key)) }
                val msg = if (nowPref.get()) "已设为默认偏好源" else "已取消默认偏好源"
                pushStatus.accept(msg)
                return okMsg(msg)
            }
            if ("move" == action) {
                val key = body.optString("key", "").trim()
                val dir = body.optString("direction", "top").trim()
                val ok = AtomicBoolean(false)
                runOnUiSync { ok.set(SourcePicker.moveSiteProgrammatic(host, key, dir)) }
                if (!ok.get()) throw Exception("调整顺序失败")
                pushStatus.accept("已调整片源顺序")
                return okMsg("已更新片源顺序 ✓")
            }
            if ("reorder" == action) {
                val keysArr = body.optJSONArray("keys")
                val orderedKeys = ArrayList<String>()
                if (keysArr != null) {
                    for (i in 0 until keysArr.length()) {
                        val k = keysArr.optString(i, "").trim()
                        if (k.isNotEmpty()) orderedKeys.add(k)
                    }
                }
                if (orderedKeys.isEmpty()) throw Exception("缺少排序列表")
                val ok = AtomicBoolean(false)
                runOnUiSync { ok.set(SourceSiteManager.reorderSitesProgrammatic(host, orderedKeys)) }
                if (!ok.get()) throw Exception("拖拽排序保存失败")
                pushStatus.accept("已保存拖拽后的片源顺序")
                return okMsg("已保存最新片源顺序 ✓")
            }
            if ("batchGroup" == action) {
                val keysArr = body.optJSONArray("keys")
                val group = body.optString("group", "").trim()
                if (group.isEmpty()) throw Exception("分组名称不能为空")
                val keys = ArrayList<String>()
                if (keysArr != null) {
                    for (i in 0 until keysArr.length()) {
                        val k = keysArr.optString(i, "").trim()
                        if (k.isNotEmpty()) keys.add(k)
                    }
                }
                if (keys.isEmpty()) throw Exception("请至少勾选一条线路")
                val updated = intArrayOf(0)
                runOnUiSync { updated[0] = SourceSiteManager.batchGroupSitesProgrammatic(host, keys, group) }
                pushStatus.accept("已将 ${updated[0]} 条线路移至「$group」")
                return okMsg("已将 ${updated[0]} 条线路移至「$group」✓")
            }
            if ("edit" == action) {
                val key = body.optString("key", "").trim()
                val name = body.optString("name", "").trim()
                val group = body.optString("group", "").trim()
                val api = body.optString("api", "").trim()
                val playUrl = body.optString("playUrl", "").trim()
                val ext = body.optString("ext", "")
                val searchable = body.optBoolean("searchable", true)
                val ok = AtomicBoolean(false)
                runOnUiSync {
                    ok.set(SourcePicker.editSiteProgrammatic(host, key, name, group, api, playUrl, ext, searchable))
                }
                if (!ok.get()) throw Exception("线路名称与接口地址不能为空")
                pushStatus.accept("已修改线路「$name」")
                return okMsg("已保存线路修改 ✓")
            }
            if ("delete" == action) {
                val keysArr = body.optJSONArray("keys")
                val keys = ArrayList<String>()
                if (keysArr != null) {
                    for (i in 0 until keysArr.length()) {
                        val k = keysArr.optString(i, "").trim()
                        if (k.isNotEmpty()) keys.add(k)
                    }
                }
                val removed = intArrayOf(0)
                runOnUiSync { removed[0] = SourcePicker.removeSitesProgrammatic(host, keys) }
                pushStatus.accept("已删除 ${removed[0]} 条线路")
                return okMsg("已删除 ${removed[0]} 条线路 ✓")
            }
            if ("restore" == action) {
                val id = body.optString("id", "").trim()
                val restored = intArrayOf(0)
                runOnUiSync { restored[0] = SourcePicker.restoreSitesProgrammatic(host, id) }
                pushStatus.accept("已恢复 ${restored[0]} 条线路")
                return okMsg("已恢复 ${restored[0]} 条线路 ✓")
            }
            throw Exception("未知的源管理操作：$action")
        }

        @Throws(Exception::class)
        override fun handleVerifyAction(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            val action = body.optString("action", "start").trim()
            if ("cancel" == action) {
                TvSourceHealthTools.cancelVerify()
                pushStatus.accept("已停止线路核验")
                return JSONObject().put("ok", true).put("data", TvSourceHealthTools.snapshot().toJson())
            }
            val snap = TvSourceHealthTools.startVerify(host, null)
            pushStatus.accept("手机端已启动一键核验（共 ${snap.total} 条）")
            return JSONObject().put("ok", true).put("data", snap.toJson())
        }

        override fun getVerifyStatusJson(): JSONObject = TvSourceHealthTools.snapshot().toJson()

        @Throws(Exception::class)
        override fun handleCleanAction(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            val action = body.optString("action", "").trim()
            if ("failedSites" == action) {
                val includeEmpty = body.optBoolean("includeEmpty", false)
                val includeUnsupported = body.optBoolean("includeUnsupported", true)
                val res = AtomicReference<TvSourceHealthTools.CleanResult>()
                runOnUiSync {
                    res.set(TvSourceHealthTools.cleanFailedSites(host, includeEmpty, includeUnsupported))
                }
                pushStatus.accept(res.get().message)
                return okMsg(res.get().message)
            }
            if ("caches" == action) {
                val category = body.optString("category", TvCacheManager.CATEGORY_ALL)
                val res = TvCacheManager.cleanManual(host, category)
                pushStatus.accept(res.message)
                return okMsg(res.message)
            }
            if ("cachePolicy" == action) {
                if (body.has("autoMode")) {
                    TvCacheManager.setAutoMode(host, body.optInt("autoMode", TvCacheManager.DEFAULT_AUTO_MODE))
                }
                if (body.has("limitMb")) {
                    TvCacheManager.setCacheLimitMb(host, body.optInt("limitMb", TvCacheManager.DEFAULT_LIMIT_MB))
                }
                var msg =
                    "已保存缓存策略：" +
                        TvCacheManager.autoModeLabel(TvCacheManager.getAutoMode(host)) +
                        " · 上限 " +
                        TvCacheManager.limitLabel(TvCacheManager.getCacheLimitMb(host))
                if (TvCacheManager.getCacheLimitMb(host) > 0) {
                    val trim = TvCacheManager.enforceLimitNow(host)
                    if (trim.freedBytes > 0L) {
                        msg = "$msg（${trim.message}）"
                    }
                }
                pushStatus.accept(msg)
                return okMsg(msg)
            }
            if ("searchHistory" == action) {
                runOnUiSync { host.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply() }
                pushStatus.accept("已清空搜索记录")
                return okMsg("已清空全站搜索记录 ✓")
            }
            if ("resetSettings" == action) {
                runOnUiSync {
                    val ed = host.prefs.edit()
                    for (key in Prefs.KEYS) ed.remove(key)
                    ed.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER)
                    ed.remove(Prefs.TV_SETTINGS_LAST_CATEGORY)
                    ed.apply()
                    SettingsScreen.resetTvNavigationMemory()
                    TvNavConfig.reset(host)
                    host.reduced = false
                    needsRecreate.set(true)
                }
                pushStatus.accept("已恢复默认设置（关闭弹窗生效）")
                return okMsg("已恢复默认播放与外观设置 ✓")
            }
            throw Exception("未知的清理操作：$action")
        }

        @Throws(Exception::class)
        override fun handleSettingsSave(body: JSONObject): JSONObject {
            val host = requireNotNull(a)
            val prevUiScale = host.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)
            val closeEnginesNeeded = AtomicBoolean(false)
            runOnUiSync {
                val ed = host.prefs.edit()
                putBoolIfHas(body, ed, "subscription_auto_update", Prefs.SUBSCRIPTION_AUTO_UPDATE)
                if (body.has("webview_js_fallback")) {
                    ed.putBoolean(Prefs.WEBVIEW_JS_FALLBACK, body.optBoolean("webview_js_fallback", true))
                    closeEnginesNeeded.set(true)
                }
                if (body.has("experimental_csp")) {
                    ed.putBoolean(Prefs.EXPERIMENTAL_CSP, body.optBoolean("experimental_csp", true))
                    closeEnginesNeeded.set(true)
                }
                if (body.has("only_allow_https_plugins")) {
                    ed.putBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, body.optBoolean("only_allow_https_plugins", false))
                    closeEnginesNeeded.set(true)
                }
                putBoolIfHas(body, ed, "live_high_quality", Prefs.LIVE_HIGH_QUALITY)
                putBoolIfHas(body, ed, "live_merge_sources", Prefs.LIVE_MERGE_SOURCES)
                putBoolIfHas(body, ed, "player_prewarm", Prefs.PLAYER_PREWARM)
                putBoolIfHas(body, ed, "auto_play_detail", Prefs.AUTO_PLAY_DETAIL)
                putBoolIfHas(body, ed, "auto_next", Prefs.AUTO_NEXT)
                putBoolIfHas(body, ed, "tunneled_playback", Prefs.TUNNELED_PLAYBACK)
                putBoolIfHas(body, ed, "hdr_tone_mapping", Prefs.HDR_TONE_MAPPING)
                putBoolIfHas(body, ed, "anime4k_enabled", Prefs.ANIME4K_ENABLED)
                putBoolIfHas(body, ed, "hls_proxy_enabled", Prefs.HLS_PROXY_ENABLED)
                putBoolIfHas(body, ed, "hls_ad_strip", Prefs.HLS_AD_STRIP)
                putBoolIfHas(body, ed, "software_audio", Prefs.SOFTWARE_AUDIO)
                putBoolIfHas(body, ed, "prefer_aac", Prefs.PREFER_AAC)
                putBoolIfHas(body, ed, "danmaku_default", Prefs.DANMAKU_DEFAULT)
                putBoolIfHas(body, ed, "tv_focus_sound", Prefs.TV_FOCUS_SOUND)
                TvFocusSound.invalidateEnabledCache()
                putBoolIfHas(body, ed, "reduced_transparency", Prefs.REDUCED_TRANSPARENCY)
                putBoolIfHas(body, ed, "reduced", Prefs.REDUCED)
                putBoolIfHas(body, ed, "tv_player_top_right_hud", Prefs.TV_PLAYER_TOP_RIGHT_HUD)
                putBoolIfHas(body, ed, "webdav_auto", Prefs.WEBDAV_AUTO)
                putBoolIfHas(body, ed, "webdav_sync_subs", Prefs.WEBDAV_SYNC_SUBS)

                if (body.has("search_threads")) {
                    val v = max(2, min(6, body.optInt("search_threads", 6)))
                    ed.putInt(Prefs.SEARCH_THREADS, v)
                }
                if (body.has("search_timeout")) {
                    ed.putInt(Prefs.SEARCH_TIMEOUT, Prefs.clampSearchTimeoutSeconds(body.optInt("search_timeout", 20)))
                }
                putIntRange(body, ed, "aspect", Prefs.ASPECT, 0, 4, 0)
                putIntRange(body, ed, "repeat_mode", Prefs.REPEAT_MODE, 0, 2, 0)
                putIntRange(body, ed, "audio_effect", Prefs.AUDIO_EFFECT, 0, 3, 0)
                putIntRange(body, ed, "loudness_boost", Prefs.LOUDNESS_BOOST, 0, 12, 0)
                putIntRange(body, ed, "picture_effect", Prefs.PICTURE_EFFECT, 0, 3, 0)
                putIntRange(body, ed, "player_engine", Prefs.PLAYER_ENGINE, 0, 3, 0)
                putIntRange(body, ed, "decoder_mode", Prefs.DECODER_MODE, 0, 2, 0)
                putIntRange(body, ed, "video_output", Prefs.VIDEO_OUTPUT, 0, 1, 0)
                putIntRange(body, ed, "media_cache_mb", Prefs.MEDIA_CACHE_MB, 0, 1024, 256)
                putIntRange(body, ed, "buffer_seconds", Prefs.BUFFER_SECONDS, 10, 90, 30)
                if (body.has("subtitle_size")) {
                    ed.putInt(Prefs.SUBTITLE_SIZE, Prefs.clampSubtitleSize(body.optInt("subtitle_size", 45)))
                }
                if (body.has("subtitle_bottom")) {
                    ed.putInt(Prefs.SUBTITLE_BOTTOM, Prefs.clampSubtitleBottom(body.optInt("subtitle_bottom", 24)))
                }
                if (body.has("subtitle_style")) {
                    ed.putInt(Prefs.SUBTITLE_STYLE, Prefs.clampSubtitleStyle(body.optInt("subtitle_style", 0)))
                }
                putIntRange(body, ed, "audio_track_preference", Prefs.AUDIO_TRACK_PREFERENCE, 0, 2, 0)
                if (body.has("tv_bg_mode")) {
                    ed.putInt(Prefs.TV_BG_MODE, Prefs.clampBgMode(body.optInt("tv_bg_mode", 0)))
                }
                if (body.has("tv_glow_preset")) {
                    ed.putInt(Prefs.TV_GLOW_PRESET, Prefs.clampGlowPreset(body.optInt("tv_glow_preset", 0)))
                }
                putIntRange(body, ed, "tv_ambient_percent", Prefs.TV_AMBIENT_PERCENT, 0, 100, 80)
                putIntRange(body, ed, "tv_player_style", Prefs.TV_PLAYER_STYLE, 0, 1, 0)
                if (body.has("ui_scale_percent")) {
                    val nextScale = TvLayoutPolicy.percent(body.optInt("ui_scale_percent", 100))
                    ed.putInt(Prefs.UI_SCALE_PERCENT, nextScale)
                    if (nextScale != prevUiScale) needsRecreate.set(true)
                }
                if (body.has("nav_scale_percent")) {
                    ed.putInt(Prefs.NAV_SCALE_PERCENT, Prefs.clampNavScale(body.optInt("nav_scale_percent", 100)))
                }
                putIntRange(body, ed, "home_columns", Prefs.HOME_COLUMNS, 5, 8, 5)
                if (body.has("tv_glass_tier")) {
                    ed.putInt(Prefs.TV_GLASS_TIER, TvGlassTier.clampPref(body.optInt("tv_glass_tier", 0)))
                }

                if (body.has("live_epg_url")) {
                    ed.putString(Prefs.LIVE_EPG_URL, body.optString("live_epg_url", "").trim())
                }
                if (body.has("live_udpxy_url")) {
                    ed.putString(Prefs.LIVE_UDPXY_URL, body.optString("live_udpxy_url", "").trim())
                }
                if (body.has("webdav_url")) {
                    ed.putString(Prefs.WEBDAV_URL, body.optString("webdav_url", "").trim())
                }
                if (body.has("webdav_user")) {
                    ed.putString(Prefs.WEBDAV_USER, body.optString("webdav_user", "").trim())
                }
                val newWebdavPass =
                    if (body.has("webdav_pass")) body.optString("webdav_pass", "") else ""
                ed.apply()
                if (newWebdavPass.isNotEmpty()) {
                    SecureStorage.setWebdavPass(host, newWebdavPass)
                }

                if (body.has("community_skip_enabled")) {
                    TvCommunitySkipClient.setEnabled(host, body.optBoolean("community_skip_enabled", true))
                }
                if (body.has("player_skip_countdown")) {
                    PlayerHudPrefs.setSkipCountdownEnabled(host, body.optBoolean("player_skip_countdown", false))
                }
                if (body.has("player_slim_progress")) {
                    PlayerHudPrefs.setSlimProgressEnabled(host, body.optBoolean("player_slim_progress", true))
                }
                if (body.has("player_start_spec_hud")) {
                    PlayerHudPrefs.setStartSpecHudEnabled(host, body.optBoolean("player_start_spec_hud", true))
                }
                if (body.has("tmdb_api_key") || body.has("tmdb_api_proxy") || body.has("tmdb_image_proxy")) {
                    val incomingKey =
                        if (body.has("tmdb_api_key")) body.optString("tmdb_api_key", "").trim() else ""
                    TvTmdbArtworkClient.saveConfig(
                        host,
                        if (incomingKey.isNotEmpty()) incomingKey else TvTmdbArtworkClient.getApiKey(host),
                        if (body.has("tmdb_api_proxy")) body.optString("tmdb_api_proxy", "") else TvTmdbArtworkClient.getApiProxy(host),
                        if (body.has("tmdb_image_proxy")) body.optString("tmdb_image_proxy", "") else TvTmdbArtworkClient.getImageProxy(host),
                    )
                }
                if (body.has("danmu_enabled")
                    || body.has("danmu_server_urls")
                    || body.has("danmu_display_area")
                    || body.has("danmu_font_size")
                    || body.has("danmu_opacity")
                    || body.has("danmu_max_rows")
                    || body.has("danmu_show_scroll")
                    || body.has("danmu_show_top")
                    || body.has("danmu_show_bottom")
                ) {
                    val curDm = DanmuSettingsPanel.loadConfig(host, true)
                    val b = curDm.toBuilder()
                    if (body.has("danmu_enabled")) b.enabled = body.optBoolean("danmu_enabled", b.enabled)
                    if (body.has("danmu_server_urls")) b.serverUrls = body.optString("danmu_server_urls", "").trim()
                    if (body.has("danmu_display_area")) {
                        try {
                            b.displayArea = body.optString("danmu_display_area", b.displayArea.toString()).toFloat()
                        } catch (_: NumberFormatException) {
                        }
                    }
                    if (body.has("danmu_font_size")) {
                        b.fontSizeSp = body.optDouble("danmu_font_size", b.fontSizeSp.toDouble()).toFloat()
                    }
                    if (body.has("danmu_opacity")) {
                        try {
                            b.opacity = body.optString("danmu_opacity", b.opacity.toString()).toFloat()
                        } catch (_: NumberFormatException) {
                        }
                    }
                    if (body.has("danmu_max_rows")) b.maxRows = body.optInt("danmu_max_rows", b.maxRows)
                    if (body.has("danmu_show_scroll")) b.showScroll = body.optBoolean("danmu_show_scroll", b.showScroll)
                    if (body.has("danmu_show_top")) b.showTop = body.optBoolean("danmu_show_top", b.showTop)
                    if (body.has("danmu_show_bottom")) b.showBottom = body.optBoolean("danmu_show_bottom", b.showBottom)
                    DanmuSettingsPanel.saveConfig(host, b.build())
                }
                if (body.has("cache_auto_mode")) {
                    TvCacheManager.setAutoMode(host, body.optInt("cache_auto_mode", TvCacheManager.DEFAULT_AUTO_MODE))
                }
                if (body.has("cache_limit_mb")) {
                    TvCacheManager.setCacheLimitMb(host, body.optInt("cache_limit_mb", TvCacheManager.DEFAULT_LIMIT_MB))
                }
                if (body.has("update_mode")) {
                    val m = body.optString("update_mode", "notify").trim()
                    if ("notify" == m || "download" == m || "off" == m) {
                        UpdateManager.get(host).setMode(m)
                    }
                }

                host.reduced = host.prefs.getBoolean(Prefs.REDUCED, false)
                if (host.root != null) {
                    GlassworkSurface.invalidateBackdrop(host.root)
                }
                if (closeEnginesNeeded.get()) {
                    host.closeEngines()
                }
            }
            if (body.has("cache_limit_mb") && TvCacheManager.getCacheLimitMb(host) > 0) {
                TvCacheManager.enforceLimitNow(host)
            }
            val msg = if (needsRecreate.get()) "全部设置已保存（界面大小将在关闭弹窗后重新载入生效）" else "全部电视设置已实时保存 ✓"
            pushStatus.accept("已同步全部电视设置")
            return okMsg(msg)
        }

        @Throws(Exception::class)
        override fun handleTmdbTest(body: JSONObject): JSONObject {
            val rawKey = body.optString("apiKey", "").trim()
            val key = if (rawKey.isNotEmpty()) rawKey else a?.let { TvTmdbArtworkClient.getApiKey(it) }.orEmpty()
            val proxy = body.optString("apiProxy", "").trim()
            val connected = TvTmdbArtworkClient.testConnectivity(key, proxy)
            return JSONObject()
                .put("ok", true)
                .put("connected", connected)
                .put("detail", TvTmdbArtworkClient.getLastProbeError())
        }

        companion object {
            private fun safeInt(all: Map<String, *>?, key: String?, def: Int): Int {
                if (all == null || key == null) return def
                val v = all[key]
                if (v is Number) return v.toInt()
                if (v is String) {
                    try {
                        return v.trim().toInt()
                    } catch (_: Exception) {
                    }
                }
                return def
            }

            private fun safeBool(all: Map<String, *>?, key: String?, def: Boolean): Boolean {
                if (all == null || key == null) return def
                val v = all[key]
                if (v is Boolean) return v
                if (v is String) {
                    val s = v.trim().lowercase(Locale.ROOT)
                    if ("true" == s || "1" == s) return true
                    if ("false" == s || "0" == s) return false
                }
                if (v is Number) return v.toInt() != 0
                return def
            }

            private fun safeStr(all: Map<String, *>?, key: String?, def: String): String {
                if (all == null || key == null) return def
                return all[key]?.toString() ?: def
            }

            private fun putBoolIfHas(body: JSONObject, ed: SharedPreferences.Editor, jsonKey: String, prefKey: String) {
                if (body.has(jsonKey)) {
                    ed.putBoolean(prefKey, body.optBoolean(jsonKey, false))
                }
            }

            private fun putIntRange(
                body: JSONObject,
                ed: SharedPreferences.Editor,
                jsonKey: String,
                prefKey: String,
                minVal: Int,
                maxVal: Int,
                def: Int,
            ) {
                if (body.has(jsonKey)) {
                    ed.putInt(prefKey, max(minVal, min(maxVal, body.optInt(jsonKey, def))))
                }
            }
        }
    }
}
