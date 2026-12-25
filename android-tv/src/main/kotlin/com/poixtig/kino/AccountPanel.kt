// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Environment
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.FileInputStream
import java.lang.ref.WeakReference
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.poixtig.kino.core.KinoAppHost

/**
 * Unified netdisk login & QR credential center.
 *
 * Keeps the anchored D-pad menu on Android TV and supports cross-source netdisk credential sync.
 */
object AccountPanel {
    private const val PREF_LOGIN_PREFIX = "netdisk_obs_login_v2_"
    private const val PREF_ENABLED_PREFIX = "netdisk_obs_enabled_v2_"

    private var activePageRefresh: Runnable? = null

    @JvmField
    var savedTvFocusRef: WeakReference<View>? = null

    private var tvOverlaySuspended: Boolean = false

    private val LIVE_SPIDER_DRIVE_STATUS = ConcurrentHashMap<String, Int>()

    private fun interface EmbedCategoryLoader {
        fun load(catId: String?, folderTitle: String?)
    }

    class DriveSpec(
        @JvmField val key: String,
        @JvmField val tvAlias: String,
        @JvmField val providerName: String,
        @JvmField val lineSubtitle: String,
        @JvmField val panConfigCode: String,
        @JvmField val wexConfigCode: String,
    )

    @JvmField
    val DRIVES: Array<DriveSpec> = arrayOf(
        DriveSpec("quark", "我的夸父", "夸克网盘", "对应线路：夸父 / 夸克4K", "quark", "quarkcookie"),
        DriveSpec("uc", "我的优汐", "UC网盘", "对应线路：优汐 / UC4K", "uccookie", "ucpancookie"),
        DriveSpec("uc_tv", "扫码② 双端加速", "UC TV 原画", "第2次扫码 · 免会员满速原画加速", "uctoken", "uctvpancookie"),
        DriveSpec("baidu", "我的嘟嘟", "百度网盘", "对应线路：嘟嘟 / 百度原画", "baidu", "baidupanlogin"),
        DriveSpec("ali", "我的阿狸", "阿里云盘", "对应线路：阿狸 / 阿里原画", "LoginShow", "aliyuntoken"),
        DriveSpec("115", "115网盘", "115网盘", "对应线路：115原画 / 115盘", "pan115", "115pancookie"),
        DriveSpec("pikpak", "光鸭网盘", "PikPak", "对应线路：光鸭 / PikPak磁力", "guangya", "pikpak"),
        DriveSpec("thunder", "迅雷云盘", "迅雷网盘", "对应线路：迅雷云盘 / 4K", "thunder", "panxunleiuser"),
        DriveSpec("189", "天翼云盘", "天翼189", "对应线路：天翼189 / 原画", "pan189", "tianyilogin"),
        DriveSpec("139", "移动云盘", "移动139", "对应线路：移动云盘 / 和彩云", "pan139", "ydyuncookie"),
        DriveSpec("123", "123云盘", "123网盘", "对应线路：123云盘 / 直链", "pan123manual", "pan123login"),
    )

    @JvmStatic
    fun shouldArmQrBubbleForEmbedItem(item: Cms.Video?, detectedDrive: String?): Boolean {
        if (item == null || "folder".equals(item.tag, ignoreCase = true)) return false
        val title = item.title?.trim() ?: ""
        val remarks = item.remarks?.trim() ?: ""
        val act = item.action?.trim() ?: ""
        val id = item.id?.trim() ?: ""
        val combined = "$title $remarks $act $id".lowercase(Locale.ROOT)
        if (combined.contains("开关")
            || combined.contains("启用")
            || combined.contains("停用")
            || combined.contains("切换")
            || combined.contains("排序")
            || combined.contains("顺序")
            || combined.contains("清除")
            || combined.contains("清空")
            || combined.contains("删除")
            || combined.contains("注销")
            || combined.contains("kaiguan")
            || combined.contains("switch")
            || combined.contains("toggle")
            || combined.contains("sort")
            || combined.contains("order")
            || combined.contains("paixu")
            || combined.contains("clear")
            || combined.contains("delete")
            || combined.contains("pushck")
        ) {
            return false
        }
        val explicitQr = combined.contains("扫码")
            || combined.contains("二维码")
            || combined.contains("扫一扫")
            || combined.contains("qrcode")
            || combined.contains("qr")
        if (explicitQr) return true
        if (combined.contains("线路")
            || combined.contains("设置")
            || combined.contains("画质")
            || combined.contains("cookie")
        ) {
            return false
        }
        if (!detectedDrive.isNullOrBlank()) {
            return combined.contains("登录")
                || combined.contains("登入")
                || combined.contains("授权")
                || combined.contains("绑定")
                || combined.contains("login")
        }
        return false
    }

    @JvmStatic
    fun computeTvMaxBodyHeight(
        visibleH: Int,
        headH: Int,
        footerH: Int,
        verticalGapsPx: Int,
        outerMarginYPx: Int,
    ): Int {
        val budget = maxOf(0, visibleH - maxOf(0, outerMarginYPx))
        val avail = budget - maxOf(0, headH) - maxOf(0, footerH) - maxOf(0, verticalGapsPx)
        return maxOf(0, avail)
    }

    @JvmStatic
    @JvmOverloads
    fun setTvOverlaySuspended(a: KinoAppHost?, suspended: Boolean, excludingDecor: View? = null) {
        val dlg = a?.activeAccountDialog
        if (dlg == null || !dlg.isShowing) {
            tvOverlaySuspended = false
            return
        }
        val win = dlg.window ?: return
        val decor = win.decorView ?: return
        if (suspended) {
            if (NetdiskQrBubble.isBubblePopupShowing()) return
            val curFocus = decor.findFocus()
            if (curFocus != null) {
                savedTvFocusRef = WeakReference(curFocus)
            }
            tvOverlaySuspended = true
            decor.visibility = View.INVISIBLE
            decor.alpha = 0f
            val lp = win.attributes
            if (lp != null) {
                lp.flags = (
                    lp.flags
                        or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    ) and WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                lp.dimAmount = 0f
                win.attributes = lp
            }
        } else {
            if (!tvOverlaySuspended) return
            if (a.activeAppDialog?.isShowing == true) return
            if (PluginDialogStyler.hasVisibleNonQrPluginDialog(a, excludingDecor)) return
            tvOverlaySuspended = false
            decor.visibility = View.VISIBLE
            decor.alpha = 1f
            val lp = win.attributes
            if (lp != null) {
                lp.flags = (lp.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND) and
                    (
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        ).inv()
                lp.dimAmount = 0.58f
                win.attributes = lp
            }
            val restoreTarget = savedTvFocusRef?.get()
            val fallback = decor.findViewWithTag<View>("account-drive:quark")
            decor.post {
                if (a.activeAccountDialog?.isShowing != true || tvOverlaySuspended) {
                    return@post
                }
                if (restoreTarget != null && restoreTarget.isAttachedToWindow) {
                    restoreTarget.requestFocus()
                } else if (fallback != null && fallback.isAttachedToWindow) {
                    fallback.requestFocus()
                }
            }
        }
    }

    @JvmStatic
    fun isLikelyConfigCenterSite(site: Cms.Site?): Boolean {
        if (site == null) return false
        if (SourceController.isDedicatedConfigSite(site)) return true
        val api = site.api?.lowercase(Locale.ROOT) ?: ""
        val key = site.key?.lowercase(Locale.ROOT) ?: ""
        val name = site.name ?: ""
        return api.contains("mydrive")
            || key.contains("mydrive")
            || api.contains("configcenter")
            || api.contains("localconfig")
            || api.contains("panconfig")
            || api.contains("wexconfig")
            || api.contains("wexokconfig")
            || key.contains("configcenter")
            || key.contains("panconfig")
            || key.contains("wexconfig")
            || name.contains("我的云盘")
            || name.contains("我的网盘")
            || name.contains("我的┃网盘")
            || name.contains("我的丨网盘")
            || api.contains("csp_config")
            || api.contains("csp_setting")
            || name.contains("配置中心")
            || name.contains("配置丨中心")
            || name.contains("配置┃中心")
            || name.contains("网盘设置")
            || name.contains("云盘设置")
            || name.contains("网盘扫码")
            || name.contains("扫码登录")
            || (name.contains("配置") && name.contains("中心"))
            || (name.contains("设置") && (name.contains("网盘") || name.contains("云盘") || name.contains("摸鱼") || name.contains("配置")))
    }

    /**
     * Collects all compatible Config Center sites across single or merged multi-source configs,
     * prioritizing: (1) explicitly selected Config Center key, (2) Config Center in the active
     * site's group, and (3) all other Config Centers in subscription order.
     */
    @JvmStatic
    fun collectConfigCenterSites(
        sites: List<Cms.Site?>?,
        activeGroup: String?,
        preferredKey: String?,
    ): List<Cms.Site> {
        val primary = ArrayList<Cms.Site>()
        val fallback = ArrayList<Cms.Site>()
        if (sites.isNullOrEmpty()) return primary
        for (site in sites) {
            if (site == null) continue
            if (isLikelyConfigCenterSite(site)) {
                primary.add(site)
            } else {
                val api = site.api?.lowercase(Locale.ROOT) ?: ""
                val name = site.name ?: ""
                if (api.contains("wogg")
                    || api.contains("mogg")
                    || name.contains("玩偶")
                    || name.contains("木偶")
                ) {
                    fallback.add(site)
                }
            }
        }
        val candidates = primary.ifEmpty { fallback }
        if (candidates.size <= 1) return candidates
        val ordered = ArrayList<Cms.Site>(candidates.size)
        val added = HashSet<String?>()
        val cleanPref = preferredKey?.trim() ?: ""
        val cleanGroup = activeGroup?.trim() ?: ""
        if (cleanPref.isNotEmpty()) {
            for (s in candidates) {
                if (cleanPref == s.key && added.add(s.key)) {
                    ordered.add(s)
                }
            }
        }
        if (cleanGroup.isNotEmpty()) {
            for (s in candidates) {
                if (cleanGroup == SourcePicker.siteGroup(s) && added.add(s.key)) {
                    ordered.add(s)
                }
            }
        }
        for (s in candidates) {
            if (added.add(s.key)) ordered.add(s)
        }
        return ordered
    }

    @JvmStatic
    fun findAllConfigCenterSites(a: MainActivity?): List<Cms.Site> {
        val config = a?.config ?: return emptyList()
        var activeGroup = ""
        val selectedKey = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        if (selectedKey.isNotEmpty()) {
            for (s in config.sites) {
                if (s != null && selectedKey == s.key) {
                    activeGroup = SourcePicker.siteGroup(s)
                    break
                }
            }
        }
        val preferredCenter = a.prefs?.getString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, "") ?: ""
        return collectConfigCenterSites(config.sites, activeGroup, preferredCenter)
    }

    @JvmStatic
    fun findConfigCenterSite(a: MainActivity?): Cms.Site? {
        val all = findAllConfigCenterSites(a)
        return if (all.isEmpty()) null else all[0]
    }

    private fun configScopePrefix(a: MainActivity?): String {
        val site = findConfigCenterSite(a)
        val origin = a?.configOrigin ?: ""
        val siteId = site?.key ?: ""
        val raw = "$origin|$siteId"
        return Integer.toHexString(raw.hashCode()) + "_"
    }

    @JvmStatic
    fun scopedPanLogins(a: MainActivity, site: Cms.Site?): List<String> {
        val drives = ArrayList<String>()
        if (site == null || a.prefs == null || findConfigCenterSite(a) !== site) return drives
        val scope = configScopePrefix(a)
        for (drive in arrayOf("quark", "uc", "baidu")) {
            if (a.prefs.getInt(PREF_LOGIN_PREFIX + scope + drive, 0) == 1) drives.add(drive)
        }
        return drives
    }

    @JvmStatic
    fun isVerifiedPanEngine(engine: SourceEngine?): Boolean {
        val actual = KinoSpiderDispatcher.unwrap(engine)
        return actual is CspEngine && actual.verifiedPanAccountStore
    }

    @JvmStatic
    fun isAvailable(a: MainActivity?): Boolean {
        return findConfigCenterSite(a) != null
    }

    @JvmStatic
    fun onPluginConfigRefreshed() {
        NetdiskQrBubble.onPluginConfigRefreshed()
        val a = MainActivity.activeActivity
        val refresh = activePageRefresh
        if (a != null && !a.isFinishing && refresh != null) {
            a.ui.post(refresh)
        }
    }

    @JvmStatic
    fun notifyLiveRefreshIfShowing() {
        val a = MainActivity.activeActivity
        val refresh = activePageRefresh
        if (a != null && !a.isFinishing && refresh != null) {
            a.ui.post(refresh)
        }
    }

    @JvmStatic
    fun promoteGlobalVaultLogin(a: MainActivity?, driveKey: String?) {
        if (a == null || driveKey.isNullOrBlank()) return
        val key = driveKey.trim().lowercase(Locale.ROOT)
        val scope = configScopePrefix(a)
        LIVE_SPIDER_DRIVE_STATUS[scope + key] = 1
        LIVE_SPIDER_DRIVE_STATUS["global_$key"] = 1
        a.prefs?.edit()
            ?.putInt(PREF_LOGIN_PREFIX + "global_" + key, 1)
            ?.putInt(PREF_LOGIN_PREFIX + scope + key, 1)
            ?.apply()
    }

    @JvmStatic
    fun resolveEffectiveLoginState(
        observedPref: Int,
        hasLiveCredential: Boolean,
        liveSpiderCardStatus: Int,
    ): Boolean {
        if (hasLiveCredential) return true
        if (liveSpiderCardStatus == 1) return true
        if (observedPref == 1) return true
        return false
    }

    @JvmStatic
    fun markDriveLoggedIn(a: MainActivity?, driveKey: String?, loggedIn: Boolean) {
        if (a == null || driveKey.isNullOrBlank()) return
        val key = driveKey.trim().lowercase(Locale.ROOT)
        val scope = configScopePrefix(a)
        val flag = if (loggedIn) 1 else 0
        LIVE_SPIDER_DRIVE_STATUS[scope + key] = flag
        LIVE_SPIDER_DRIVE_STATUS["global_$key"] = flag
        if (a.prefs != null) {
            val ed = a.prefs.edit()
            ed.putInt(PREF_LOGIN_PREFIX + scope + key, flag)
            ed.putInt(PREF_LOGIN_PREFIX + "global_" + key, flag)
            if (loggedIn) {
                ed.putInt(PREF_ENABLED_PREFIX + scope + key, 1)
                ed.putInt(PREF_ENABLED_PREFIX + "global_" + key, 1)
            }
            ed.apply()
        }
        val refresh = activePageRefresh
        if (refresh != null) {
            a.ui.post(refresh)
        }
    }

    @JvmStatic
    fun harvestConfigCenterVideos(a: MainActivity?, videos: List<Cms.Video?>?) {
        if (a == null || videos.isNullOrEmpty()) return
        val scope = configScopePrefix(a)
        var changed = false
        for (v in videos) {
            if (v == null) continue
            val combined = "${v.title ?: ""} ${v.remarks ?: ""}"
            val key = PluginDialogStyler.detectDriveKeyFromLabel(combined) ?: continue
            val status = sourceLoginStatus(combined)
            if (status < 0) continue
            val prev = LIVE_SPIDER_DRIVE_STATUS.put(scope + key, status)
            if (prev == null || prev != status) changed = true
            if (a.prefs != null && a.prefs.getInt(PREF_LOGIN_PREFIX + scope + key, -1) != status) {
                a.prefs.edit().putInt(PREF_LOGIN_PREFIX + scope + key, status).apply()
            }
        }
        if (changed) {
            val refresh = activePageRefresh
            if (refresh != null) a.ui.post(refresh)
        }
    }

    private fun sourceLoginStatus(text: String): Int {
        if (text.contains("未登录")
            || text.contains("未绑定")
            || text.contains("未授权")
            || text.contains("已退出")
            || text.contains("已注销")
            || text.contains("已解绑")
            || text.contains("登录已过期")
        ) {
            return 0
        }
        if (text.contains("已登录")
            || text.contains("已绑定")
            || text.contains("已配置")
            || text.contains("已授权")
        ) {
            return 1
        }
        return -1
    }

    @JvmStatic
    fun recordObservedSpiderRow(a: KinoAppHost?, accountLabel: String?, statusLabel: String?) {
        if (a == null || accountLabel == null) return
        val key = PluginDialogStyler.detectDriveKeyFromLabel(accountLabel) ?: return

        val nextLogin = sourceLoginStatus("$accountLabel ${statusLabel ?: ""}")
        if (nextLogin < 0) return

        val enabled = statusLabel != null &&
            (statusLabel.contains("启用中") || statusLabel.contains("已启用"))

        val nextEnabled = if (enabled) 1 else 0
        val scope = configScopePrefix(a as? MainActivity)
        val scopedLoginKey = PREF_LOGIN_PREFIX + scope + key
        val scopedEnabledKey = PREF_ENABLED_PREFIX + scope + key
        LIVE_SPIDER_DRIVE_STATUS[scope + key] = nextLogin
        val prevLogin = a.hostPrefs.getInt(scopedLoginKey, -1)
        val prevEnabled = a.hostPrefs.getInt(scopedEnabledKey, -1)
        if (prevLogin != nextLogin || prevEnabled != nextEnabled) {
            val ed = a.hostPrefs.edit()
            ed.putInt(scopedLoginKey, nextLogin)
            ed.putInt(scopedEnabledKey, nextEnabled)
            ed.apply()
            val refresh = activePageRefresh
            if (refresh != null) {
                a.uiHandler.post(refresh)
            }
        }
    }

    @JvmStatic
    fun isDriveLoggedIn(a: MainActivity?, driveKey: String?): Boolean {
        if (a == null || driveKey == null) return false
        val key = driveKey.trim().lowercase(Locale.ROOT)
        val scope = configScopePrefix(a)
        val scopedObs = a.prefs?.getInt(PREF_LOGIN_PREFIX + scope + key, -1) ?: -1
        if (scopedObs == 0) return false
        val hasFile = hasNonEmptyCookieFile(a, key) || NetdiskCookieSync.hasVaultCredential(a, key)
        val globalObs = a.prefs?.getInt(PREF_LOGIN_PREFIX + "global_" + key, -1) ?: -1
        var obs = if (scopedObs != -1) scopedObs else globalObs
        if (globalObs == 1) obs = 1
        val liveObj = LIVE_SPIDER_DRIVE_STATUS[scope + key]
            ?: LIVE_SPIDER_DRIVE_STATUS["global_$key"]
        val live = liveObj ?: -1
        return resolveEffectiveLoginState(obs, hasFile, live)
    }

    private fun driveFileNames(driveKey: String?): Array<String> {
        if (driveKey == null) return emptyArray()
        return when (driveKey.lowercase(Locale.ROOT)) {
            "quark" -> arrayOf(
                "quark.txt",
                ".quark",
                "quark_cookie.txt",
                "quark_cookie",
                "quarkck.txt",
                "quark_token.txt",
            )
            "uc" -> arrayOf(
                "uc.txt",
                ".uc",
                "uc_cookie.txt",
                "uc_cookie",
                "uc_token.txt",
                "ucck.txt",
                "ucpan.txt",
            )
            "baidu" -> arrayOf(
                "baidu.txt",
                ".baidu",
                "bd_cookie.txt",
                "baidu_cookie.txt",
                "baiduck.txt",
                "baidupan.txt",
            )
            "ali" -> arrayOf(
                "ali.txt",
                ".ali",
                "aliyundrive.txt",
                "ali_token.txt",
                "token.txt",
                "alipan.txt",
                "alitoken.txt",
            )
            "115" -> arrayOf(
                "115.txt", ".115", "115_cookie.txt", "pan115.txt", "cookie115.txt",
            )
            "pikpak" -> arrayOf(
                "pikpak.txt",
                ".pikpak",
                "pikpak_cookie.txt",
                "pikpak_token.txt",
                "guangya.txt",
                "guangya_cookie.txt",
            )
            "189" -> arrayOf(
                "189.txt", "tianyi.txt", "cloud189.txt", "189_cookie.txt", "ty.txt",
            )
            "139" -> arrayOf(
                "139.txt", "ydyun.txt", "yun139.txt", "139_cookie.txt", "yd.txt",
            )
            "123" -> arrayOf("123.txt", "pan123.txt", "123_cookie.txt", "123_token.txt")
            "thunder" -> arrayOf(
                "thunder.txt", "thunder_cookie.txt", "xunlei.txt", "xl.txt", "xunlei_cookie.txt",
            )
            else -> emptyArray()
        }
    }

    private fun driveKeywordTokens(driveKey: String?): Array<String> {
        if (driveKey == null) return emptyArray()
        return when (driveKey.lowercase(Locale.ROOT)) {
            "quark" -> arrayOf("quark_cookie", "quarkcookie", "\"quark\"", "kuake")
            "uc" -> arrayOf("uc_cookie", "uccookie", "ucpan", "uc_token", "\"uc\"")
            "baidu" -> arrayOf("baidu_cookie", "baiducookie", "bd_cookie", "bduss", "\"baidu\"")
            "ali" -> arrayOf("ali_token", "alitoken", "alipan", "aliyun", "refresh_token", "\"ali\"")
            "115" -> arrayOf("115_cookie", "cookie_115", "pan115", "115pan", "\"115\"")
            "pikpak" -> arrayOf("pikpak_cookie", "pikpak_token", "pikpak", "guangya")
            "189" -> arrayOf("189_cookie", "tianyi_cookie", "ty_auth", "cloud189", "tianyilogin", "\"189\"")
            "139" -> arrayOf("139_cookie", "ydyun_cookie", "yd_auth", "yun139", "ydyun", "\"139\"")
            "123" -> arrayOf("123_cookie", "pan123_cookie", "pan123", "\"123\"")
            "thunder" -> arrayOf("thunder_cookie", "xunlei_cookie", "panxunlei", "\"thunder\"", "\"xunlei\"")
            else -> emptyArray()
        }
    }

    private fun credentialSearchDirs(a: MainActivity): Array<File> {
        val dirs = ArrayList<File>()
        val roots = arrayOf(
            a.cacheDir,
            a.filesDir,
            a.externalCacheDir,
            a.getExternalFilesDir(null),
            File(Environment.getExternalStorageDirectory(), "TV"),
        )
        val subNames = arrayOf(
            "TV", "tv", "wex", "pan", "ok", "cfg", "config", "token", "cookie", "drive", "catvod", "box",
        )
        for (r in roots) {
            if (r == null || !r.isDirectory) continue
            dirs.add(r)
            for (sub in subNames) {
                val s = File(r, sub)
                if (s.isDirectory) dirs.add(s)
            }
        }
        return dirs.toTypedArray()
    }

    private fun hasNonEmptyCookieFile(a: MainActivity, driveKey: String): Boolean {
        try {
            val names = driveFileNames(driveKey)
            val keywords = driveKeywordTokens(driveKey)
            if (names.isEmpty() && keywords.isEmpty()) return false
            val dirs = credentialSearchDirs(a)
            val unifiedJsonNames = arrayOf(
                "pan_config.json",
                "config.json",
                "token.json",
                "cookie.json",
                "drive.json",
                "local_config.json",
                "wex.json",
            )
            for (dir in dirs) {
                for (name in names) {
                    val f = File(dir, name)
                    if (f.isFile && f.length() >= 8 && f.length() < 128 * 1024) {
                        val raw = readSmallTextFile(f, 64 * 1024)
                        if (isPlausibleCredentialString(raw)) return true
                    }
                }
                for (jName in unifiedJsonNames) {
                    val jf = File(dir, jName)
                    if (jf.isFile && jf.length() > 16 && jf.length() < 512 * 1024) {
                        if (jsonFileHasDriveCredential(jf, keywords)) return true
                    }
                }
            }
            // Also probe spider-owned SharedPreferences XML files (excluding our own prefs)
            val dataDir = a.filesDir?.parentFile
            if (dataDir != null) {
                val spDir = File(dataDir, "shared_prefs")
                val xmls = if (spDir.isDirectory) spDir.listFiles() else null
                if (xmls != null) {
                    for (xf in xmls) {
                        if (xf == null || !xf.isFile || !xf.name.endsWith(".xml")) continue
                        val n = xf.name
                        if (n.contains("poixtig.kino")
                            || n.contains("tv_nav_custom")
                            || n.contains("series_scrape")
                            || n.contains("kino_player_hud")
                        ) {
                            continue
                        }
                        if (xf.length() > 32 && xf.length() < 256 * 1024) {
                            if (xmlPrefHasDriveCredential(xf, keywords)) return true
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun jsonFileHasDriveCredential(file: File?, keywords: Array<String>?): Boolean {
        if (file == null || keywords.isNullOrEmpty()) return false
        return try {
            FileInputStream(file).use { input ->
                val buf = ByteArray(minOf(file.length(), 131072L).toInt())
                val read = input.read(buf)
                if (read <= 0) return false
                val text = String(buf, 0, read, StandardCharsets.UTF_8)
                textHasDriveCredentialValue(text, keywords)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun xmlPrefHasDriveCredential(file: File?, keywords: Array<String>?): Boolean {
        if (file == null || keywords.isNullOrEmpty()) return false
        try {
            FileInputStream(file).use { input ->
                val buf = ByteArray(minOf(file.length(), 131072L).toInt())
                val read = input.read(buf)
                if (read <= 0) return false
                val text = String(buf, 0, read, StandardCharsets.UTF_8)
                val lower = text.lowercase(Locale.ROOT)
                for (kw in keywords) {
                    val kwLower = kw.lowercase(Locale.ROOT)
                    var idx = lower.indexOf(kwLower)
                    while (idx >= 0) {
                        val gt = text.indexOf('>', idx)
                        val lt = if (gt > 0) text.indexOf("</string>", gt) else -1
                        if (gt > 0 && lt > gt) {
                            val value = text.substring(gt + 1, lt).trim()
                            if (isPlausibleCredentialString(value)) return true
                        }
                        idx = lower.indexOf(kwLower, idx + kw.length)
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun readSmallTextFile(file: File, maxBytes: Int): String {
        return KinoAccountCredentialScanner.readSmallTextFile(file, maxBytes)
    }

    private fun isPlausibleCredentialString(raw: String?): Boolean {
        return KinoAccountCredentialScanner.isPlausibleCredentialString(raw)
    }

    @JvmStatic
    fun textHasDriveCredentialValue(raw: String?, keywords: Array<String>?): Boolean {
        return KinoAccountCredentialScanner.textHasDriveCredentialValue(raw, keywords)
    }

    @JvmStatic
    @JvmOverloads
    fun show(a: MainActivity?, anchor: View? = null) {
        if (a == null) return
        a.accountDialog = com.poixtig.kino.compose.KinoComposeAccountModal.show(a)
    }

    @JvmStatic
    fun isRedundantEmbeddedNetdiskCard(item: Cms.Video?): Boolean {
        return AccountPanelDriveRoutingSupport.isRedundantEmbeddedNetdiskCard(item)
    }

    @JvmStatic
    fun isMyDriveSupportedKey(driveKey: String?): Boolean {
        return AccountPanelDriveRoutingSupport.isMyDriveSupportedKey(driveKey)
    }

    @JvmStatic
    fun selectBestConfigSiteForDrive(
        allCenters: List<Cms.Site>?,
        activeSite: Cms.Site?,
        driveKey: String?,
    ): Cms.Site? {
        return AccountPanelDriveRoutingSupport.selectBestConfigSiteForDrive(
            allCenters,
            activeSite,
            driveKey,
        )
    }

    @JvmStatic
    fun resolveDirectDriveRoute(configSite: Cms.Site?, driveKey: String?): String {
        return AccountPanelDriveRoutingSupport.resolveDirectDriveRoute(configSite, driveKey)
    }

}
