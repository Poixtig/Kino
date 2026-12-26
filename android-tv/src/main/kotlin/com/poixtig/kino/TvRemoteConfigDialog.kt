// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.view.WindowManager
import android.widget.TextView
import com.poixtig.kino.compose.ComposeQrModalHandle
import com.poixtig.kino.compose.ComposeQrModalState
import com.poixtig.kino.compose.KinoComposeQrModal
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
 * TV QR modal and [TvRemoteConfigServer.AdminDelegate] bridge for the LAN mobile web console.
 */
internal object TvRemoteConfigDialog {

    @JvmStatic
    fun createAdminDelegate(a: MainActivity?): TvRemoteConfigServer.AdminDelegate {
        val pendingRecreate = AtomicBoolean(false)
        val pendingRefresh = AtomicBoolean(false)
        return RemoteAdminBridge(
            hostActivity = a,
            needsRecreate = pendingRecreate,
            onStatus = MainActivity.Done { msg ->
                if (a == null || a.ui == null || a.isFinishing || a.isDestroyed) return@Done
                if (pendingRecreate.get()) {
                    a.ui.post {
                        if (!a.isFinishing && !a.isDestroyed && pendingRecreate.getAndSet(false)) {
                            a.recreate()
                        }
                    }
                    return@Done
                }
                if (msg != null && (msg.contains("导航栏") || msg.contains("设置")) && pendingRefresh.compareAndSet(false, true)) {
                    a.ui.postDelayed(
                        {
                            pendingRefresh.set(false)
                            if (a.isFinishing || a.isDestroyed) return@postDelayed
                            if (pendingRecreate.getAndSet(false)) a.recreate() else a.refresh()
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
        val normalized = initialTab.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return baseUrl
        val sep = if (baseUrl.contains("?")) "&tab=" else "?tab="
        return "$baseUrl$sep$normalized"
    }

    @JvmStatic
    fun show(a: MainActivity?, onDone: Runnable?) {
        show(a, onDone, null)
    }

    @JvmStatic
    fun show(a: MainActivity?, onDone: Runnable?, initialTab: String?) {
        if (a == null || a.isFinishing) return
        if (!KinoCompanionServer.isRunning()) {
            runCatching { KinoCompanionServer.start(a) }
        }
        if (KinoCompanionServer.isRunning()) {
            KinoCompanionServer.showQrDialog(a, initialTab)
            return
        }

        val lanIp = try {
            PhoneConfigDialog.lanAddress()?.trim()
        } catch (_: Exception) {
            null
        }
        if (lanIp.isNullOrEmpty()) {
            a.toast("未检测到局域网 IP，请确保电视已连接 Wi-Fi 或网线")
            return
        }

        val modified = AtomicBoolean(false)
        val needsRecreate = AtomicBoolean(false)
        val statusViewRef = AtomicReference<TextView?>(null)
        val modalHandleRef = AtomicReference<ComposeQrModalHandle?>(null)

        val onStatusUpdate = MainActivity.Done<String> { msg ->
            modified.set(true)
            a.ui?.post {
                if (a.isFinishing) return@post
                modalHandleRef.get()?.updateStatus("✓ $msg")
                statusViewRef.get()?.let { tv ->
                    tv.text = "✓ $msg"
                    tv.setTextColor(0xFFE8ECF2.toInt())
                }
            }
        }

        val server = try {
            TvRemoteConfigServer(lanIp, RemoteAdminBridge(a, needsRecreate, onStatusUpdate))
        } catch (err: Exception) {
            a.toast("无法启动局域网全能配置服务：${a.message(err)}")
            return
        }

        KinoCompanionServer.registerActiveRoute("remote", "电视全能配置", server.port())
        val companionUrl = if (KinoCompanionServer.isRunning()) KinoCompanionServer.currentRouteUrl("remote") else ""
        val targetUrl = appendTabParam(if (companionUrl.isNotEmpty()) companionUrl else server.url(), initialTab)
        val qrPx = min(a.dp(176f), max(a.dp(132f), (a.windowHeight() * 0.30f).roundToInt()))
        val qrBitmap: Bitmap? = runCatching { TvQrInputHelper.renderQrBitmap(targetUrl, qrPx) }.getOrNull()

        if (!a.isTvDevice()) return

        val expiryRef = AtomicReference<Runnable?>(null)
        val handle = KinoComposeQrModal.show(
            a = a,
            initialState = ComposeQrModalState(
                title = "手机扫码全能配置",
                subtitle = "同一局域网手机浏览器扫码，一站配置导航栏、多仓订阅、线路核验、TMDB、弹幕字幕与云同步 · 有效 15 分钟",
                urlText = targetUrl,
                statusText = "等待手机扫码连接…",
                qrBitmap = qrBitmap,
            ),
            onDismissed = {
                expiryRef.get()?.let { a.ui?.removeCallbacks(it) }
                server.close()
                runCatching { a.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                when {
                    needsRecreate.get() -> a.recreate()
                    modified.get() -> if (onDone != null) onDone.run() else a.refresh()
                }
            },
        )
        modalHandleRef.set(handle)
        runCatching {
            handle.dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            a.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val expireTask = Runnable {
            if (handle.dialog.isShowing) {
                handle.dismiss()
                a.toast("全能配置二维码已过期，可重新打开")
            }
        }
        expiryRef.set(expireTask)
        a.ui?.postDelayed(expireTask, TvRemoteConfigServer.TTL_MS)
    }

    private class RemoteAdminBridge(
        private val hostActivity: MainActivity?,
        private val needsRecreate: AtomicBoolean,
        private val onStatus: MainActivity.Done<String>,
    ) : TvRemoteConfigServer.AdminDelegate {

        private fun interface UiBlock {
            @Throws(Exception::class)
            fun execute()
        }

        @Throws(Exception::class)
        private fun runSyncOnUi(block: UiBlock) {
            val host = hostActivity
            if (host == null || host.isFinishing || host.isDestroyed) throw Exception("电视已离线")
            val handler = host.ui
            if (handler == null) {
                block.execute()
                return
            }
            val latch = CountDownLatch(1)
            val failure = AtomicReference<Throwable?>()
            handler.post {
                try {
                    if (!host.isFinishing && !host.isDestroyed) block.execute()
                } catch (err: Throwable) {
                    failure.set(err)
                } finally {
                    latch.countDown()
                }
            }
            if (!latch.await(12, TimeUnit.SECONDS)) throw Exception("电视响应超时")
            val thrown = failure.get()
            if (thrown != null) throw if (thrown is Exception) thrown else Exception(thrown)
        }

        private fun okResponse(message: String): JSONObject =
            JSONObject().put("ok", true).put("message", message)

        @Throws(Exception::class)
        override fun buildStateJson(): JSONObject {
            val host = requireNotNull(hostActivity)
            val selectedKey = host.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
            val selectedName = host.config?.sites?.firstOrNull { it != null && it.key == selectedKey }?.name ?: ""

            val navObj = JSONObject().apply {
                put("mode", if (host.useLeftDock()) 1 else 0)
                put("items", JSONObject(TvNavConfig.toJson(TvNavConfig.load(host))).optJSONArray("items"))
            }

            return JSONObject().apply {
                put("version", UpdateManager.installedVersion(host))
                put("currentSiteKey", selectedKey)
                put("currentSiteName", selectedName)
                put("nav", navObj)
                put("subs", buildSubscriptionsArray(host, selectedKey))
                put("depots", buildDepotsArray(host))
                put("sites", buildSitesArray(host, selectedKey))
                put("removedSites", buildRemovedSitesArray(host))
                put("verify", TvSourceHealthTools.snapshot().toJson())
                put("cache", TvCacheManager.measure(host).toJson())
                put("cachePolicy", TvCacheManager.policyToJson(host))
                put("settings", buildSettingsSnapshot(host))
            }
        }

        private fun buildSubscriptionsArray(host: MainActivity, selectedKey: String): JSONArray {
            val out = JSONArray()
            if (host.multiSourceStore == null || host.configStore == null || host.privateMode) return out
            val lib = ConfigLibrary(host.configStore.directory)
            val state = host.multiSourceStore.ensureMigrated(lib, host.config?.raw ?: "", host.configOrigin ?: "", selectedKey)
            for (rec in state.subscriptions) {
                out.put(
                    JSONObject().apply {
                        put("id", rec.id)
                        put("name", SourceDisplayName.format(host, rec.name))
                        put("origin", rec.origin ?: "")
                        put("http", rec.origin != null && Cms.isHttp(rec.origin))
                        put("enabled", rec.enabled)
                        put("current", rec.enabled && rec.id == state.currentSubscriptionId)
                        put("totalSiteCount", rec.totalSiteCount)
                        put("loadedSiteCount", rec.loadedSiteCount)
                        put("lastError", rec.lastError ?: "")
                    },
                )
            }
            return out
        }

        private fun buildDepotsArray(host: MainActivity): JSONArray {
            val out = JSONArray()
            val depots = host.config?.depots ?: return out
            for (i in 0 until depots.length()) {
                val item = depots.optJSONObject(i) ?: continue
                val depotUrl = item.optString("url", "")
                out.put(
                    JSONObject().apply {
                        put("name", SourceDisplayName.format(host, item.optString("name", "子仓库 ${i + 1}")))
                        put("url", depotUrl)
                        put("active", depotUrl.isNotEmpty() && depotUrl == host.config!!.origin)
                    },
                )
            }
            return out
        }

        private fun buildSitesArray(host: MainActivity, selectedKey: String): JSONArray {
            val out = JSONArray()
            val sites = host.config?.sites ?: return out
            val overridden = SourcePicker.overriddenSiteIds(host, host.config)
            for (site in sites) {
                if (site == null) continue
                val avail = host.available(site)
                val siteId = site.siteId()
                out.put(
                    JSONObject().apply {
                        put("key", site.key ?: "")
                        put("siteId", siteId)
                        put("name", SourceDisplayName.format(host, site.name))
                        put("group", SourceDisplayName.format(host, SourcePicker.siteGroup(site)))
                        put("api", site.api ?: "")
                        put("playUrl", site.playUrl ?: "")
                        put("ext", site.ext?.toString() ?: "")
                        put("searchable", site.searchable)
                        put("available", avail)
                        put("current", selectedKey == site.key)
                        put("preferred", avail && SourcePreferences.isPreferred(host, site))
                        put("overridden", overridden.contains(siteId) || (site.key != null && overridden.contains(site.key)))
                    },
                )
            }
            return out
        }

        private fun buildRemovedSitesArray(host: MainActivity): JSONArray {
            val out = JSONArray()
            for (pair in SourcePicker.listRemovedSitesProgrammatic(host)) {
                out.put(JSONObject().put("id", pair[0]).put("name", SourceDisplayName.format(host, pair[1])))
            }
            return out
        }

        private fun buildSettingsSnapshot(host: MainActivity): JSONObject {
            val all: Map<String, *> = host.prefs?.all ?: Collections.emptyMap<String, Any>()
            val dm = DanmuSettingsPanel.loadConfig(host, true)
            return JSONObject().apply {
                put("subscription_auto_update", readBool(all, Prefs.SUBSCRIPTION_AUTO_UPDATE, true))
                put("search_threads", readInt(all, Prefs.SEARCH_THREADS, 8))
                put("search_timeout", readInt(all, Prefs.SEARCH_TIMEOUT, 20))
                put("webview_js_fallback", readBool(all, Prefs.WEBVIEW_JS_FALLBACK, true))
                put("experimental_csp", readBool(all, Prefs.EXPERIMENTAL_CSP, true))
                put("only_allow_https_plugins", readBool(all, Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false))
                put("live_epg_url", readStr(all, Prefs.LIVE_EPG_URL, ""))
                put("live_udpxy_url", readStr(all, Prefs.LIVE_UDPXY_URL, ""))
                put("live_high_quality", readBool(all, Prefs.LIVE_HIGH_QUALITY, true))
                put("live_merge_sources", readBool(all, Prefs.LIVE_MERGE_SOURCES, true))
                put("tmdb_api_key", "")
                put("tmdb_api_key_set", TvTmdbArtworkClient.hasValidApiKey(host))
                put("tmdb_api_proxy", TvTmdbArtworkClient.getApiProxy(host))
                put("tmdb_image_proxy", TvTmdbArtworkClient.getImageProxy(host))
                put("player_prewarm", readBool(all, Prefs.PLAYER_PREWARM, true))
                put("auto_play_detail", readBool(all, Prefs.AUTO_PLAY_DETAIL, false))
                put("auto_next", readBool(all, Prefs.AUTO_NEXT, true))
                put("aspect", readInt(all, Prefs.ASPECT, 0))
                put("community_skip_enabled", TvCommunitySkipClient.isEnabled(host))
                put("player_skip_countdown", PlayerHudPrefs.isSkipCountdownEnabled(host))
                put("repeat_mode", readInt(all, Prefs.REPEAT_MODE, 0))
                put("audio_effect", readInt(all, Prefs.AUDIO_EFFECT, 0))
                put("loudness_boost", readInt(all, Prefs.LOUDNESS_BOOST, 0))
                put("picture_effect", readInt(all, Prefs.PICTURE_EFFECT, 0))
                put("player_engine", readInt(all, Prefs.PLAYER_ENGINE, 0))
                put("decoder_mode", readInt(all, Prefs.DECODER_MODE, 0))
                put("video_output", readInt(all, Prefs.VIDEO_OUTPUT, 0))
                put("tunneled_playback", readBool(all, Prefs.TUNNELED_PLAYBACK, false))
                put("hdr_tone_mapping", readBool(all, Prefs.HDR_TONE_MAPPING, true))
                put("anime4k_enabled", readBool(all, Prefs.ANIME4K_ENABLED, false))
                put("hls_proxy_enabled", readBool(all, Prefs.HLS_PROXY_ENABLED, true))
                put("hls_ad_strip", readBool(all, Prefs.HLS_AD_STRIP, true))
                put("media_cache_mb", readInt(all, Prefs.MEDIA_CACHE_MB, 256))
                put("buffer_seconds", readInt(all, Prefs.BUFFER_SECONDS, 30))
                put("software_audio", readBool(all, Prefs.SOFTWARE_AUDIO, false))
                put("prefer_aac", readBool(all, Prefs.PREFER_AAC, false))
                put("danmaku_default", readBool(all, Prefs.DANMAKU_DEFAULT, true))
                put("danmu_enabled", dm.enabled)
                put("danmu_server_urls", dm.serverUrls)
                put("danmu_display_area", dm.displayArea.toString())
                put("danmu_font_size", dm.fontSizeSp.roundToInt())
                put("danmu_opacity", dm.opacity.toString())
                put("danmu_max_rows", dm.maxRows)
                put("danmu_show_scroll", dm.showScroll)
                put("danmu_show_top", dm.showTop)
                put("danmu_show_bottom", dm.showBottom)
                put("subtitle_size", Prefs.clampSubtitleSize(readInt(all, Prefs.SUBTITLE_SIZE, 45)))
                put("subtitle_bottom", Prefs.clampSubtitleBottom(readInt(all, Prefs.SUBTITLE_BOTTOM, 24)))
                put("subtitle_style", Prefs.clampSubtitleStyle(readInt(all, Prefs.SUBTITLE_STYLE, 0)))
                put("audio_track_preference", readInt(all, Prefs.AUDIO_TRACK_PREFERENCE, 0))
                put("tv_bg_mode", HomeAmbient.effectiveBgMode(host))
                put("tv_glow_preset", Prefs.clampGlowPreset(readInt(all, Prefs.TV_GLOW_PRESET, 0)))
                put("tv_ambient_percent", readInt(all, Prefs.TV_AMBIENT_PERCENT, 80))
                put("tv_player_style", readInt(all, Prefs.TV_PLAYER_STYLE, 0))
                put("ui_scale_percent", TvLayoutPolicy.percent(readInt(all, Prefs.UI_SCALE_PERCENT, 100)))
                put("nav_scale_percent", Prefs.clampNavScale(readInt(all, Prefs.NAV_SCALE_PERCENT, 100)))
                put("home_columns", readInt(all, Prefs.HOME_COLUMNS, 5))
                put("tv_glass_tier", TvGlassTier.clampPref(readInt(all, Prefs.TV_GLASS_TIER, 0)))
                put("tv_focus_sound", readBool(all, Prefs.TV_FOCUS_SOUND, true))
                put("reduced_transparency", readBool(all, Prefs.REDUCED_TRANSPARENCY, false))
                put("reduced", readBool(all, Prefs.REDUCED, false))
                put("tv_player_top_right_hud", readBool(all, Prefs.TV_PLAYER_TOP_RIGHT_HUD, true))
                put("player_slim_progress", PlayerHudPrefs.isSlimProgressEnabled(host))
                put("player_start_spec_hud", PlayerHudPrefs.isStartSpecHudEnabled(host))
                put("cache_auto_mode", TvCacheManager.getAutoMode(host))
                put("cache_limit_mb", TvCacheManager.getCacheLimitMb(host))
                put("webdav_url", readStr(all, Prefs.WEBDAV_URL, ""))
                put("webdav_user", readStr(all, Prefs.WEBDAV_USER, ""))
                put("webdav_auto", readBool(all, Prefs.WEBDAV_AUTO, false))
                put("webdav_sync_subs", readBool(all, Prefs.WEBDAV_SYNC_SUBS, true))
                put("update_mode", UpdateManager.get(host).mode())
            }
        }

        @Throws(Exception::class)
        override fun handleNavAction(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            if (body.optBoolean("reset", false)) {
                runSyncOnUi {
                    TvNavConfig.reset(host)
                    host.prefs.edit()
                        .putInt(Prefs.TV_NAVIGATION_MODE, 0)
                        .putInt(Prefs.TV_DOCK_POSITION, 1)
                        .apply()
                }
                onStatus.accept("已恢复默认导航栏配置")
                return okResponse("已恢复默认导航栏 ✓")
            }
            val mode = if (body.optInt("mode", if (host.useLeftDock()) 1 else 0) == 1) 1 else 0
            val config = if (body.has("items")) TvNavConfig.parseJson(body.toString()) else TvNavConfig.load(host)
            runSyncOnUi {
                TvNavConfig.save(host, config)
                val editor = host.prefs.edit()
                if (mode == 0) {
                    editor.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1)
                } else {
                    editor.putInt(Prefs.TV_NAVIGATION_MODE, 1)
                }
                editor.apply()
            }
            val visibleCount = TvNavConfig.visibleModules(config).size
            onStatus.accept("已同步导航栏（显示 $visibleCount 个板块）")
            return okResponse("导航栏已保存到电视（显示 $visibleCount 个板块）✓")
        }

        @Throws(Exception::class)
        override fun handleSubsAction(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            when (val action = body.optString("action", "").trim()) {
                "import" -> {
                    val specs = SubscriptionManager.parseImportSpecsStrict(body.optString("urls", "").trim())
                    val merged = SourceController.fetchAndMergeImportSpecs(host, specs, body.optBoolean("append", true))
                    runSyncOnUi { host.saveConfig(merged.config, merged.origin) }
                    val msg = "已导入 ${merged.sourceCount} 个源（共 ${merged.config.sites.size} 条线路）"
                    onStatus.accept(msg)
                    return okResponse(msg)
                }
                "refreshAll" -> {
                    runSyncOnUi { SourceController.runDailyAutoUpdateIfNeeded(host, true) }
                    onStatus.accept("已触发刷新全部在线订阅源")
                    return okResponse("正在后台刷新全部在线订阅源…")
                }
                "switchDepot" -> return handleSwitchDepot(host, body)
                else -> return handleMultiStoreSubAction(host, action, body)
            }
        }

        @Throws(Exception::class)
        private fun handleSwitchDepot(host: MainActivity, body: JSONObject): JSONObject {
            val idx = body.optInt("index", -1)
            val depots = host.config?.depots
            if (depots == null || idx !in 0 until depots.length()) throw Exception("子仓库索引无效")
            val row = depots.optJSONObject(idx) ?: throw Exception("子仓库数据无效")
            val url = row.optString("url", "").trim()
            val depotName = row.optString("name", url)
            val subId = row.optString("_subId", "")
            val rootUrl = row.optString("_warehouseRoot", "").ifEmpty { host.config!!.warehouse ?: "" }
            val selected = Cms.parseConfig(SourceController.fetchImport(host, url), url)

            if (host.multiSourceStore != null && host.configStore != null && !host.privateMode && host.multiSourceStore.readState().initialized) {
                val lib = ConfigLibrary(host.configStore.directory)
                host.multiSourceStore.switchSubscriptionDepot(lib, subId, rootUrl, selected, System.currentTimeMillis())
                val built = host.multiSourceStore.buildEffectiveConfig(lib, host.prefs.getString(Prefs.PREFERRED_SITE, "")) { cfg, st ->
                    SourceController.available(host, cfg, st)
                }
                runSyncOnUi { host.applyMultiSourceEffectiveBuild(built, false, 0, 0, "已切换子仓库：$depotName") }
            } else {
                val combined = Warehouse.retainDirectory(selected.raw, selected.origin, host.config?.raw ?: "{}") { raw ->
                    JSONObject(Cms.withoutComments(raw))
                }
                val parsed = Cms.parseConfig(combined, selected.origin)
                runSyncOnUi { host.saveConfig(parsed, selected.origin) }
            }
            onStatus.accept("已切换子仓库：$depotName")
            return okResponse("已切换子仓库：$depotName")
        }

        @Throws(Exception::class)
        private fun handleMultiStoreSubAction(host: MainActivity, action: String, body: JSONObject): JSONObject {
            if (host.multiSourceStore == null || host.configStore == null || host.privateMode) {
                throw Exception("当前模式暂不支持多仓管理")
            }
            val store = host.multiSourceStore
            val lib = ConfigLibrary(host.configStore.directory)
            val subId = body.optString("id", "").trim()
            if (subId.isEmpty()) throw Exception("缺少订阅 ID")

            return when (action) {
                "toggle" -> {
                    val enabled = body.optBoolean("enabled", true)
                    store.setSubscriptionEnabled(subId, enabled)
                    rebuildMultiSource(store, lib, if (enabled) "已启用订阅" else "已停用订阅")
                    okResponse(if (enabled) "已启用订阅 ✓" else "已停用订阅 ✓")
                }
                "setCurrent" -> {
                    val rec = store.readState().findById(subId) ?: throw Exception("未找到该订阅")
                    val firstSite = store.listSitesInSubscription(lib, rec)
                        .firstOrNull { it != null && !rec.disabledSiteKeys.contains(it.key) }
                        ?: throw Exception("该订阅内暂无可用线路")
                    store.setCurrentSite(TvMultiSourceStore.stableSiteKey(rec.id, firstSite.key), rec.id, firstSite.key)
                    val displayName = SourceDisplayName.format(host, rec.name)
                    rebuildMultiSource(store, lib, "当前浏览已切换为「$displayName」")
                    okResponse("当前浏览已切换为「$displayName」")
                }
                "rename" -> {
                    val newName = body.optString("name", "").trim()
                    if (newName.isEmpty()) throw Exception("名称不能为空")
                    store.renameSubscription(lib, subId, newName)
                    rebuildMultiSource(store, lib, "已重命名订阅为「$newName」")
                    okResponse("已重命名为「$newName」")
                }
                "refresh" -> {
                    val updated = store.refreshSingleSubscription(
                        lib,
                        subId,
                        { url -> SourceController.fetchImport(host, url) },
                        System.currentTimeMillis(),
                    )
                    rebuildMultiSource(store, lib, if (updated) "已刷新订阅" else "订阅已是最新")
                    okResponse(if (updated) "已刷新订阅 ✓" else "订阅已是最新 ✓")
                }
                "delete" -> {
                    store.deleteSubscription(lib, subId)
                    rebuildMultiSource(store, lib, "已删除订阅")
                    okResponse("已删除订阅 ✓")
                }
                else -> throw Exception("未知的多仓操作：$action")
            }
        }

        @Throws(Exception::class)
        private fun rebuildMultiSource(store: TvMultiSourceStore, lib: ConfigLibrary, msg: String) {
            val host = requireNotNull(hostActivity)
            val built = store.buildEffectiveConfig(lib, host.prefs.getString(Prefs.PREFERRED_SITE, "")) { cfg, st ->
                SourceController.available(host, cfg, st)
            }
            runSyncOnUi {
                SourcePicker.invalidatePickerCache()
                host.applyMultiSourceEffectiveBuild(built, false, 0, 0, msg)
            }
            onStatus.accept(msg)
        }

        @Throws(Exception::class)
        override fun handleSitesAction(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            return when (val action = body.optString("action", "").trim()) {
                "select" -> {
                    val key = body.optString("key", "").trim()
                    val ok = AtomicBoolean(false)
                    runSyncOnUi { ok.set(SourcePicker.selectSiteProgrammatic(host, key)) }
                    if (!ok.get()) throw Exception("该线路暂不可用或不存在")
                    onStatus.accept("已切换默认线路")
                    okResponse("已切换默认线路 ✓")
                }
                "prefer" -> {
                    val key = body.optString("key", "").trim()
                    val preferred = AtomicBoolean(false)
                    runSyncOnUi { preferred.set(SourcePicker.togglePreferredSiteProgrammatic(host, key)) }
                    val msg = if (preferred.get()) "已设为默认偏好源" else "已取消默认偏好源"
                    onStatus.accept(msg)
                    okResponse(msg)
                }
                "move" -> {
                    val key = body.optString("key", "").trim()
                    val dir = body.optString("direction", "top").trim()
                    val ok = AtomicBoolean(false)
                    runSyncOnUi { ok.set(SourcePicker.moveSiteProgrammatic(host, key, dir)) }
                    if (!ok.get()) throw Exception("调整顺序失败")
                    onStatus.accept("已调整片源顺序")
                    okResponse("已更新片源顺序 ✓")
                }
                "reorder" -> {
                    val keys = extractNonBlankStrings(body.optJSONArray("keys"))
                    if (keys.isEmpty()) throw Exception("缺少排序列表")
                    val ok = AtomicBoolean(false)
                    runSyncOnUi { ok.set(SourceSiteManager.reorderSitesProgrammatic(host, keys)) }
                    if (!ok.get()) throw Exception("拖拽排序保存失败")
                    onStatus.accept("已保存拖拽后的片源顺序")
                    okResponse("已保存最新片源顺序 ✓")
                }
                "batchGroup" -> {
                    val group = body.optString("group", "").trim()
                    if (group.isEmpty()) throw Exception("分组名称不能为空")
                    val keys = extractNonBlankStrings(body.optJSONArray("keys"))
                    if (keys.isEmpty()) throw Exception("请至少勾选一条线路")
                    val count = intArrayOf(0)
                    runSyncOnUi { count[0] = SourceSiteManager.batchGroupSitesProgrammatic(host, keys, group) }
                    val msg = "已将 ${count[0]} 条线路移至「$group」"
                    onStatus.accept(msg)
                    okResponse("$msg ✓")
                }
                "edit" -> {
                    val key = body.optString("key", "").trim()
                    val name = body.optString("name", "").trim()
                    val group = body.optString("group", "").trim()
                    val api = body.optString("api", "").trim()
                    val playUrl = body.optString("playUrl", "").trim()
                    val ext = body.optString("ext", "")
                    val searchable = body.optBoolean("searchable", true)
                    val ok = AtomicBoolean(false)
                    runSyncOnUi {
                        ok.set(SourcePicker.editSiteProgrammatic(host, key, name, group, api, playUrl, ext, searchable))
                    }
                    if (!ok.get()) throw Exception("线路名称与接口地址不能为空")
                    onStatus.accept("已修改线路「$name」")
                    okResponse("已保存线路修改 ✓")
                }
                "delete" -> {
                    val keys = extractNonBlankStrings(body.optJSONArray("keys"))
                    val count = intArrayOf(0)
                    runSyncOnUi { count[0] = SourcePicker.removeSitesProgrammatic(host, keys) }
                    onStatus.accept("已删除 ${count[0]} 条线路")
                    okResponse("已删除 ${count[0]} 条线路 ✓")
                }
                "restore" -> {
                    val id = body.optString("id", "").trim()
                    val count = intArrayOf(0)
                    runSyncOnUi { count[0] = SourcePicker.restoreSitesProgrammatic(host, id) }
                    onStatus.accept("已恢复 ${count[0]} 条线路")
                    okResponse("已恢复 ${count[0]} 条线路 ✓")
                }
                else -> throw Exception("未知的源管理操作：$action")
            }
        }

        @Throws(Exception::class)
        override fun handleVerifyAction(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            if (body.optString("action", "start").trim() == "cancel") {
                TvSourceHealthTools.cancelVerify()
                onStatus.accept("已停止线路核验")
                return JSONObject().put("ok", true).put("data", TvSourceHealthTools.snapshot().toJson())
            }
            val snap = TvSourceHealthTools.startVerify(host, null)
            onStatus.accept("手机端已启动一键核验（共 ${snap.total} 条）")
            return JSONObject().put("ok", true).put("data", snap.toJson())
        }

        override fun getVerifyStatusJson(): JSONObject = TvSourceHealthTools.snapshot().toJson()

        @Throws(Exception::class)
        override fun handleCleanAction(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            return when (val action = body.optString("action", "").trim()) {
                "failedSites" -> {
                    val includeEmpty = body.optBoolean("includeEmpty", false)
                    val includeUnsupported = body.optBoolean("includeUnsupported", true)
                    val resultRef = AtomicReference<TvSourceHealthTools.CleanResult>()
                    runSyncOnUi {
                        resultRef.set(TvSourceHealthTools.cleanFailedSites(host, includeEmpty, includeUnsupported))
                    }
                    val msg = resultRef.get().message
                    onStatus.accept(msg)
                    okResponse(msg)
                }
                "caches" -> {
                    val outcome = TvCacheManager.cleanManual(host, body.optString("category", TvCacheManager.CATEGORY_ALL))
                    onStatus.accept(outcome.message)
                    okResponse(outcome.message)
                }
                "cachePolicy" -> {
                    if (body.has("autoMode")) {
                        TvCacheManager.setAutoMode(host, body.optInt("autoMode", TvCacheManager.DEFAULT_AUTO_MODE))
                    }
                    if (body.has("limitMb")) {
                        TvCacheManager.setCacheLimitMb(host, body.optInt("limitMb", TvCacheManager.DEFAULT_LIMIT_MB))
                    }
                    var msg =
                        "已保存缓存策略：${TvCacheManager.autoModeLabel(TvCacheManager.getAutoMode(host))} · 上限 " +
                            TvCacheManager.limitLabel(TvCacheManager.getCacheLimitMb(host))
                    if (TvCacheManager.getCacheLimitMb(host) > 0) {
                        val trim = TvCacheManager.enforceLimitNow(host)
                        if (trim.freedBytes > 0L) msg = "$msg（${trim.message}）"
                    }
                    onStatus.accept(msg)
                    okResponse(msg)
                }
                "searchHistory" -> {
                    runSyncOnUi { host.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply() }
                    onStatus.accept("已清空搜索记录")
                    okResponse("已清空全站搜索记录 ✓")
                }
                "resetSettings" -> {
                    runSyncOnUi {
                        val ed = host.prefs.edit()
                        for (k in Prefs.KEYS) ed.remove(k)
                        ed.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER)
                        ed.remove(Prefs.TV_SETTINGS_LAST_CATEGORY)
                        ed.apply()
                        SettingsScreen.resetTvNavigationMemory()
                        TvNavConfig.reset(host)
                        host.reduced = false
                        needsRecreate.set(true)
                    }
                    onStatus.accept("已恢复默认设置（关闭弹窗生效）")
                    okResponse("已恢复默认播放与外观设置 ✓")
                }
                else -> throw Exception("未知的清理操作：$action")
            }
        }

        @Throws(Exception::class)
        override fun handleSettingsSave(body: JSONObject): JSONObject {
            val host = requireNotNull(hostActivity)
            val prevScale = host.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)
            val restartEngines = AtomicBoolean(false)

            runSyncOnUi {
                val ed = host.prefs.edit()
                applyBoolPref(body, ed, "subscription_auto_update", Prefs.SUBSCRIPTION_AUTO_UPDATE)
                if (body.has("webview_js_fallback")) {
                    ed.putBoolean(Prefs.WEBVIEW_JS_FALLBACK, body.optBoolean("webview_js_fallback", true))
                    restartEngines.set(true)
                }
                if (body.has("experimental_csp")) {
                    ed.putBoolean(Prefs.EXPERIMENTAL_CSP, body.optBoolean("experimental_csp", true))
                    restartEngines.set(true)
                }
                if (body.has("only_allow_https_plugins")) {
                    ed.putBoolean(Prefs.ONLY_ALLOW_HTTPS_PLUGINS, body.optBoolean("only_allow_https_plugins", false))
                    restartEngines.set(true)
                }
                applyBoolPref(body, ed, "live_high_quality", Prefs.LIVE_HIGH_QUALITY)
                applyBoolPref(body, ed, "live_merge_sources", Prefs.LIVE_MERGE_SOURCES)
                applyBoolPref(body, ed, "player_prewarm", Prefs.PLAYER_PREWARM)
                applyBoolPref(body, ed, "auto_play_detail", Prefs.AUTO_PLAY_DETAIL)
                applyBoolPref(body, ed, "auto_next", Prefs.AUTO_NEXT)
                applyBoolPref(body, ed, "tunneled_playback", Prefs.TUNNELED_PLAYBACK)
                applyBoolPref(body, ed, "hdr_tone_mapping", Prefs.HDR_TONE_MAPPING)
                applyBoolPref(body, ed, "anime4k_enabled", Prefs.ANIME4K_ENABLED)
                applyBoolPref(body, ed, "hls_proxy_enabled", Prefs.HLS_PROXY_ENABLED)
                applyBoolPref(body, ed, "hls_ad_strip", Prefs.HLS_AD_STRIP)
                applyBoolPref(body, ed, "software_audio", Prefs.SOFTWARE_AUDIO)
                applyBoolPref(body, ed, "prefer_aac", Prefs.PREFER_AAC)
                applyBoolPref(body, ed, "danmaku_default", Prefs.DANMAKU_DEFAULT)
                applyBoolPref(body, ed, "tv_focus_sound", Prefs.TV_FOCUS_SOUND)
                TvFocusSound.invalidateEnabledCache()
                applyBoolPref(body, ed, "reduced_transparency", Prefs.REDUCED_TRANSPARENCY)
                applyBoolPref(body, ed, "reduced", Prefs.REDUCED)
                applyBoolPref(body, ed, "tv_player_top_right_hud", Prefs.TV_PLAYER_TOP_RIGHT_HUD)
                applyBoolPref(body, ed, "webdav_auto", Prefs.WEBDAV_AUTO)
                applyBoolPref(body, ed, "webdav_sync_subs", Prefs.WEBDAV_SYNC_SUBS)

                if (body.has("search_threads")) {
                    ed.putInt(Prefs.SEARCH_THREADS, body.optInt("search_threads", 6).coerceIn(2, 6))
                }
                if (body.has("search_timeout")) {
                    ed.putInt(Prefs.SEARCH_TIMEOUT, Prefs.clampSearchTimeoutSeconds(body.optInt("search_timeout", 20)))
                }
                applyClampedIntPref(body, ed, "aspect", Prefs.ASPECT, 0, 4, 0)
                applyClampedIntPref(body, ed, "repeat_mode", Prefs.REPEAT_MODE, 0, 2, 0)
                applyClampedIntPref(body, ed, "audio_effect", Prefs.AUDIO_EFFECT, 0, 3, 0)
                applyClampedIntPref(body, ed, "loudness_boost", Prefs.LOUDNESS_BOOST, 0, 12, 0)
                applyClampedIntPref(body, ed, "picture_effect", Prefs.PICTURE_EFFECT, 0, 3, 0)
                applyClampedIntPref(body, ed, "player_engine", Prefs.PLAYER_ENGINE, 0, 3, 0)
                applyClampedIntPref(body, ed, "decoder_mode", Prefs.DECODER_MODE, 0, 2, 0)
                applyClampedIntPref(body, ed, "video_output", Prefs.VIDEO_OUTPUT, 0, 1, 0)
                applyClampedIntPref(body, ed, "media_cache_mb", Prefs.MEDIA_CACHE_MB, 0, 1024, 256)
                applyClampedIntPref(body, ed, "buffer_seconds", Prefs.BUFFER_SECONDS, 10, 90, 30)
                if (body.has("subtitle_size")) {
                    ed.putInt(Prefs.SUBTITLE_SIZE, Prefs.clampSubtitleSize(body.optInt("subtitle_size", 45)))
                }
                if (body.has("subtitle_bottom")) {
                    ed.putInt(Prefs.SUBTITLE_BOTTOM, Prefs.clampSubtitleBottom(body.optInt("subtitle_bottom", 24)))
                }
                if (body.has("subtitle_style")) {
                    ed.putInt(Prefs.SUBTITLE_STYLE, Prefs.clampSubtitleStyle(body.optInt("subtitle_style", 0)))
                }
                applyClampedIntPref(body, ed, "audio_track_preference", Prefs.AUDIO_TRACK_PREFERENCE, 0, 2, 0)
                if (body.has("tv_bg_mode")) {
                    ed.putInt(Prefs.TV_BG_MODE, Prefs.clampBgMode(body.optInt("tv_bg_mode", 0)))
                }
                if (body.has("tv_glow_preset")) {
                    ed.putInt(Prefs.TV_GLOW_PRESET, Prefs.clampGlowPreset(body.optInt("tv_glow_preset", 0)))
                }
                applyClampedIntPref(body, ed, "tv_ambient_percent", Prefs.TV_AMBIENT_PERCENT, 0, 100, 80)
                applyClampedIntPref(body, ed, "tv_player_style", Prefs.TV_PLAYER_STYLE, 0, 1, 0)
                if (body.has("ui_scale_percent")) {
                    val nextScale = TvLayoutPolicy.percent(body.optInt("ui_scale_percent", 100))
                    ed.putInt(Prefs.UI_SCALE_PERCENT, nextScale)
                    if (nextScale != prevScale) needsRecreate.set(true)
                }
                if (body.has("nav_scale_percent")) {
                    ed.putInt(Prefs.NAV_SCALE_PERCENT, Prefs.clampNavScale(body.optInt("nav_scale_percent", 100)))
                }
                applyClampedIntPref(body, ed, "home_columns", Prefs.HOME_COLUMNS, 5, 8, 5)
                if (body.has("tv_glass_tier")) {
                    ed.putInt(Prefs.TV_GLASS_TIER, TvGlassTier.clampPref(body.optInt("tv_glass_tier", 0)))
                }

                if (body.has("live_epg_url")) ed.putString(Prefs.LIVE_EPG_URL, body.optString("live_epg_url", "").trim())
                if (body.has("live_udpxy_url")) ed.putString(Prefs.LIVE_UDPXY_URL, body.optString("live_udpxy_url", "").trim())
                if (body.has("webdav_url")) ed.putString(Prefs.WEBDAV_URL, body.optString("webdav_url", "").trim())
                if (body.has("webdav_user")) ed.putString(Prefs.WEBDAV_USER, body.optString("webdav_user", "").trim())
                val incomingWebdavPass = if (body.has("webdav_pass")) body.optString("webdav_pass", "") else ""
                ed.apply()
                if (incomingWebdavPass.isNotEmpty()) SecureStorage.setWebdavPass(host, incomingWebdavPass)

                applyAuxComponentSettings(host, body)

                host.reduced = host.prefs.getBoolean(Prefs.REDUCED, false)
                host.root?.let { GlassworkSurface.invalidateBackdrop(it) }
                if (restartEngines.get()) host.closeEngines()
            }

            if (body.has("cache_limit_mb") && TvCacheManager.getCacheLimitMb(host) > 0) {
                TvCacheManager.enforceLimitNow(host)
            }
            val msg = if (needsRecreate.get()) "全部设置已保存（界面大小将在关闭弹窗后重新载入生效）" else "全部电视设置已实时保存 ✓"
            onStatus.accept("已同步全部电视设置")
            return okResponse(msg)
        }

        private fun applyAuxComponentSettings(host: MainActivity, body: JSONObject) {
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
                val newKey = if (body.has("tmdb_api_key")) body.optString("tmdb_api_key", "").trim() else ""
                TvTmdbArtworkClient.saveConfig(
                    host,
                    newKey.ifEmpty { TvTmdbArtworkClient.getApiKey(host) },
                    if (body.has("tmdb_api_proxy")) body.optString("tmdb_api_proxy", "") else TvTmdbArtworkClient.getApiProxy(host),
                    if (body.has("tmdb_image_proxy")) body.optString("tmdb_image_proxy", "") else TvTmdbArtworkClient.getImageProxy(host),
                )
            }
            if (hasAnyDanmuKey(body)) {
                val builder = DanmuSettingsPanel.loadConfig(host, true).toBuilder()
                if (body.has("danmu_enabled")) builder.enabled = body.optBoolean("danmu_enabled", builder.enabled)
                if (body.has("danmu_server_urls")) builder.serverUrls = body.optString("danmu_server_urls", "").trim()
                if (body.has("danmu_display_area")) {
                    body.optString("danmu_display_area", "").toFloatOrNull()?.let { builder.displayArea = it }
                }
                if (body.has("danmu_font_size")) {
                    builder.fontSizeSp = body.optDouble("danmu_font_size", builder.fontSizeSp.toDouble()).toFloat()
                }
                if (body.has("danmu_opacity")) {
                    body.optString("danmu_opacity", "").toFloatOrNull()?.let { builder.opacity = it }
                }
                if (body.has("danmu_max_rows")) builder.maxRows = body.optInt("danmu_max_rows", builder.maxRows)
                if (body.has("danmu_show_scroll")) builder.showScroll = body.optBoolean("danmu_show_scroll", builder.showScroll)
                if (body.has("danmu_show_top")) builder.showTop = body.optBoolean("danmu_show_top", builder.showTop)
                if (body.has("danmu_show_bottom")) builder.showBottom = body.optBoolean("danmu_show_bottom", builder.showBottom)
                DanmuSettingsPanel.saveConfig(host, builder.build())
            }
            if (body.has("cache_auto_mode")) {
                TvCacheManager.setAutoMode(host, body.optInt("cache_auto_mode", TvCacheManager.DEFAULT_AUTO_MODE))
            }
            if (body.has("cache_limit_mb")) {
                TvCacheManager.setCacheLimitMb(host, body.optInt("cache_limit_mb", TvCacheManager.DEFAULT_LIMIT_MB))
            }
            if (body.has("update_mode")) {
                val mode = body.optString("update_mode", "notify").trim()
                if (mode == "notify" || mode == "download" || mode == "off") {
                    UpdateManager.get(host).setMode(mode)
                }
            }
        }

        private fun hasAnyDanmuKey(body: JSONObject): Boolean =
            body.has("danmu_enabled") ||
                body.has("danmu_server_urls") ||
                body.has("danmu_display_area") ||
                body.has("danmu_font_size") ||
                body.has("danmu_opacity") ||
                body.has("danmu_max_rows") ||
                body.has("danmu_show_scroll") ||
                body.has("danmu_show_top") ||
                body.has("danmu_show_bottom")

        @Throws(Exception::class)
        override fun handleTmdbTest(body: JSONObject): JSONObject {
            val rawKey = body.optString("apiKey", "").trim()
            val key = rawKey.ifEmpty { hostActivity?.let { TvTmdbArtworkClient.getApiKey(it) }.orEmpty() }
            val proxy = body.optString("apiProxy", "").trim()
            val connected = TvTmdbArtworkClient.testConnectivity(key, proxy)
            return JSONObject()
                .put("ok", true)
                .put("connected", connected)
                .put("detail", TvTmdbArtworkClient.getLastProbeError())
        }

        companion object {
            private fun extractNonBlankStrings(array: JSONArray?): ArrayList<String> {
                val out = ArrayList<String>()
                if (array == null) return out
                for (i in 0 until array.length()) {
                    val item = array.optString(i, "").trim()
                    if (item.isNotEmpty()) out.add(item)
                }
                return out
            }

            private fun readInt(all: Map<String, *>?, key: String?, def: Int): Int {
                if (all == null || key == null) return def
                return when (val v = all[key]) {
                    is Number -> v.toInt()
                    is String -> v.trim().toIntOrNull() ?: def
                    else -> def
                }
            }

            private fun readBool(all: Map<String, *>?, key: String?, def: Boolean): Boolean {
                if (all == null || key == null) return def
                return when (val v = all[key]) {
                    is Boolean -> v
                    is Number -> v.toInt() != 0
                    is String -> when (v.trim().lowercase(Locale.ROOT)) {
                        "true", "1" -> true
                        "false", "0" -> false
                        else -> def
                    }
                    else -> def
                }
            }

            private fun readStr(all: Map<String, *>?, key: String?, def: String): String {
                if (all == null || key == null) return def
                return all[key]?.toString() ?: def
            }

            private fun applyBoolPref(body: JSONObject, ed: SharedPreferences.Editor, jsonKey: String, prefKey: String) {
                if (body.has(jsonKey)) ed.putBoolean(prefKey, body.optBoolean(jsonKey, false))
            }

            private fun applyClampedIntPref(
                body: JSONObject,
                ed: SharedPreferences.Editor,
                jsonKey: String,
                prefKey: String,
                minVal: Int,
                maxVal: Int,
                def: Int,
            ) {
                if (body.has(jsonKey)) {
                    ed.putInt(prefKey, body.optInt(jsonKey, def).coerceIn(minVal, maxVal))
                }
            }
        }
    }
}
