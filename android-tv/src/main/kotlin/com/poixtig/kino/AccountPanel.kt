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
    fun setTvOverlaySuspended(a: MainActivity?, suspended: Boolean, excludingDecor: View? = null) {
        val dlg = a?.accountDialog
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
            if (a.appDialog?.isShowing == true) return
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
                if (a.accountDialog?.isShowing != true || tvOverlaySuspended) {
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

    private fun buildTvSectionHeader(a: MainActivity, title: String, subtitle: String?): View {
        val row = a.row()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(a.dp(2), a.dp(4), a.dp(2), a.dp(6))
        val t = a.text(title, 12.5f, 0xffe6e6e9.toInt())
        t.setTypeface(null, Typeface.BOLD)
        t.setSingleLine(true)
        row.addView(t)
        if (!subtitle.isNullOrEmpty()) {
            val sub = a.text("  ·  $subtitle", 11f, MainActivity.MUTED)
            sub.setSingleLine(true)
            sub.ellipsize = TextUtils.TruncateAt.END
            row.addView(sub, LinearLayout.LayoutParams(0, -2, 1f))
        }
        return row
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
        val actual = if (engine is QueuedSourceEngine) engine.delegate else engine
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
    fun recordObservedSpiderRow(a: MainActivity?, accountLabel: String?, statusLabel: String?) {
        if (a == null || a.prefs == null || accountLabel == null) return
        val key = PluginDialogStyler.detectDriveKeyFromLabel(accountLabel) ?: return

        val nextLogin = sourceLoginStatus("$accountLabel ${statusLabel ?: ""}")
        if (nextLogin < 0) return

        val enabled = statusLabel != null &&
            (statusLabel.contains("启用中") || statusLabel.contains("已启用"))

        val nextEnabled = if (enabled) 1 else 0
        val scope = configScopePrefix(a)
        val scopedLoginKey = PREF_LOGIN_PREFIX + scope + key
        val scopedEnabledKey = PREF_ENABLED_PREFIX + scope + key
        LIVE_SPIDER_DRIVE_STATUS[scope + key] = nextLogin
        val prevLogin = a.prefs.getInt(scopedLoginKey, -1)
        val prevEnabled = a.prefs.getInt(scopedEnabledKey, -1)
        if (prevLogin != nextLogin || prevEnabled != nextEnabled) {
            val ed = a.prefs.edit()
            ed.putInt(scopedLoginKey, nextLogin)
            ed.putInt(scopedEnabledKey, nextEnabled)
            ed.apply()
            val refresh = activePageRefresh
            if (refresh != null) {
                a.ui.post(refresh)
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
        if (a.isTvDevice()) {
            a.accountDialog = com.poixtig.kino.compose.KinoComposeAccountModal.show(a)
            return
        }
        showTvDialog(a, anchor)
    }

    private fun showTvDialog(a: MainActivity, anchor: View?) {
        val dialog: Dialog = TvRemoteDialog(a)
        a.accountDialog = dialog
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.decorView?.tag = "app-dialog"
        a.worker.execute {
            try {
                a.ensureProxy(a.config)
                TvLanConfigBridge.arm(
                    a.application,
                    a.config,
                    CspEngine::proxy,
                    ProxyAddress.port,
                    TvLanConfigBridge.DEFAULT_ARM_MS,
                )
            } catch (_: Throwable) {
            }
        }
        val allConfigCenters = findAllConfigCenterSites(a)
        val activeSiteRef = arrayOf<Cms.Site?>(if (allConfigCenters.isEmpty()) null else allConfigCenters[0])

        var panelW = minOf(a.dp(1080), a.windowWidth() - minOf(a.dp(72), a.windowWidth() / 10))
        val panelH = a.windowHeight() - minOf(a.dp(48), a.windowHeight() / 10)
        val gridColumns = maxOf(1, minOf(3, (panelW - a.dp(48)) / a.dp(208)))
        val panel = a.vertical()
        panel.tag = "account-panel"
        val padH = a.dp(22)
        val padTop = a.dp(16)
        val padBottom = a.dp(14)
        panel.setPadding(padH, padTop, padH, padBottom)
        panel.clipChildren = false
        panel.clipToPadding = false
        val cardBg = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM),
        )
        cardBg.cornerRadius = a.dp(24).toFloat()
        cardBg.setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
        panel.background = if (a.isTvDevice()) {
            TvGlassTier.createLiquidPanel(a, a.dp(24).toFloat(), TvGlassTier.currentTier(a))
        } else {
            cardBg
        }

        // Header row: title + storage permission pill
        val headRow = a.row()
        headRow.gravity = Gravity.CENTER_VERTICAL
        headRow.clipChildren = false
        headRow.clipToPadding = false
        headRow.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
        val titleCol = a.vertical()
        val heading = a.text("网盘与配置中心", 20f, MainActivity.WHITE)
        heading.setTypeface(null, Typeface.BOLD)
        titleCol.addView(heading)
        val note = a.text("", 12f, MainActivity.MUTED)
        note.setSingleLine(true)
        note.ellipsize = TextUtils.TruncateAt.END
        note.setPadding(0, a.dp(2), 0, 0)
        titleCol.addView(note)
        headRow.addView(titleCol, LinearLayout.LayoutParams(0, -2, 1f))

        val permOk = a.hasFullStoragePermission() || a.hasLegacyStorageWritePermission()
        val permBtn = a.button(
            if (permOk) "✓ 存储权限已就绪" else "未开启存储权限 · 去授权",
            "account-storage-permission",
        ) {
            if (Build.VERSION.SDK_INT >= 30) {
                a.openTvStoragePermissionSettings()
            } else {
                a.requestRuntimeStoragePermission { show(a, anchor) }
            }
        }
        UiCompat.setDefaultFocusHighlightEnabled(permBtn, false)
        permBtn.textSize = 14f
        permBtn.setSingleLine(true)
        permBtn.setPadding(a.dp(12), 0, a.dp(12), 0)
        permBtn.minHeight = a.dp(34)
        permBtn.minimumHeight = a.dp(34)
        val permNormalBg = if (permOk) 0x2EFFFFFF else 0x38ff453a
        val permNormalFg = if (permOk) 0xffececef.toInt() else 0xffff8a80.toInt()
        permBtn.background = a.bg(permNormalBg, 999f)
        permBtn.setTextColor(permNormalFg)
        permBtn.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                permBtn,
                f,
                permNormalBg,
                MainActivity.WHITE,
                999,
                permNormalFg,
                MainActivity.DARK,
                false,
                1.02f,
            )
        }
        val permLp = LinearLayout.LayoutParams(-2, a.dp(34))
        permLp.leftMargin = a.dp(12)
        headRow.addView(permBtn, permLp)
        panel.addView(headRow, LinearLayout.LayoutParams(-1, -2))
        a.gap(panel, 8)

        // Scrollable content body wrapped in a clip-guarded viewport
        val body = a.vertical()
        body.clipChildren = false
        body.clipToPadding = false
        body.setPadding(a.dp(8), a.dp(6), a.dp(8), a.dp(10))

        val driveButtons = LinkedHashMap<String, Button>()
        val refreshDriveStatesRef = arrayOfNulls<Runnable>(1)
        val reloadEmbeddedConfigRef = arrayOfNulls<Runnable>(1)

        body.addView(
            buildTvSectionHeader(a, "核心网盘账号区", "支持跨源自动同步 · 按菜单键/长按可填 Cookie"),
            LinearLayout.LayoutParams(-1, -2),
        )
        val multiSubMergeSlot = a.vertical()
        multiSubMergeSlot.clipChildren = false
        multiSubMergeSlot.clipToPadding = false
        body.addView(multiSubMergeSlot, LinearLayout.LayoutParams(-1, -2))

        // Keep provider actions and status together as the available TV viewport changes.
        var rowIdx = 0
        while (rowIdx < DRIVES.size) {
            val gridRow = a.row()
            gridRow.weightSum = gridColumns.toFloat()
            gridRow.clipChildren = false
            gridRow.clipToPadding = false
            for (col in 0 until gridColumns) {
                val idx = rowIdx + col
                if (idx >= DRIVES.size) break
                val drive = DRIVES[idx]
                val driveCard = a.button("", "account-drive:${drive.key}") {}
                driveCard.setOnClickListener {
                    a.ensureStoragePermissionForNetdisk {
                        savedTvFocusRef = WeakReference(driveCard)
                        NetdiskQrBubble.arm(
                            a,
                            driveCard,
                            drive.key,
                            drive.providerName,
                            activeSiteRef[0],
                        ) {
                            refreshDriveStatesRef[0]?.run()
                            reloadEmbeddedConfigRef[0]?.run()
                        }
                        dispatchDriveLoginAction(a, activeSiteRef[0], drive, false)
                    }
                }
                driveCard.setOnLongClickListener {
                    savedTvFocusRef = WeakReference(driveCard)
                    showDriveCardMenu(
                        a,
                        driveCard,
                        drive,
                        activeSiteRef[0],
                        refreshDriveStatesRef[0],
                        reloadEmbeddedConfigRef[0],
                    )
                    true
                }
                driveCard.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_UP && keyCode == KeyEvent.KEYCODE_MENU) {
                        savedTvFocusRef = WeakReference(driveCard)
                        showDriveCardMenu(
                            a,
                            driveCard,
                            drive,
                            activeSiteRef[0],
                            refreshDriveStatesRef[0],
                            reloadEmbeddedConfigRef[0],
                        )
                        true
                    } else {
                        false
                    }
                }
                UiCompat.setDefaultFocusHighlightEnabled(driveCard, false)
                driveCard.setSingleLine(false)
                driveCard.maxLines = 2
                driveCard.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                driveCard.textSize = 15f
                TvPageSurface.button(a, driveCard, 15)
                driveCard.setLineSpacing(a.dp(2).toFloat(), 1f)
                driveCard.setPadding(a.dp(14), a.dp(7), a.dp(14), a.dp(7))
                driveCard.minHeight = a.dp(64)
                driveCard.minimumHeight = a.dp(64)
                driveButtons[drive.key] = driveCard
                val dLp = LinearLayout.LayoutParams(0, -2, 1f)
                if (col + 1 < gridColumns) dLp.rightMargin = a.dp(10)
                dLp.bottomMargin = a.dp(7)
                gridRow.addView(driveCard, dLp)
            }
            body.addView(gridRow, LinearLayout.LayoutParams(-1, -2))
            rowIdx += gridColumns
        }

        refreshDriveStatesRef[0] = Runnable {
            val cs = activeSiteRef[0]
            note.text = if (cs != null) {
                "同步全部源需先确认 · 配置中心 [${SourcePicker.siteGroup(cs)}] ${cs.name} · 按菜单键/长按可填 Cookie 或清除凭据"
            } else {
                "点击网盘扫码，登录后可选择同步全部源，按菜单键/长按可填 Cookie 或清除凭据"
            }
            for (drive in DRIVES) {
                val btn = driveButtons[drive.key] ?: continue
                val inVault = NetdiskCookieSync.hasVaultCredential(a, drive.key)
                val ucDualReady = "uc" == drive.key &&
                    inVault &&
                    NetdiskCookieSync.hasVaultCredential(a, "uc_tv")
                val loggedIn = inVault || isDriveLoggedIn(a, drive.key)
                val titleLine = if (drive.providerName == drive.tvAlias) {
                    drive.providerName
                } else {
                    "${drive.providerName} · ${drive.tvAlias}"
                }
                val stateBadge = when {
                    ucDualReady -> "已入库 · 双端加速已就绪"
                    inVault -> "已入库 · 可同步全源"
                    loggedIn -> "站源已登录 · 待同步全源"
                    else -> "未登录 · 点击扫码登录"
                }
                val label = SpannableString("$titleLine\n$stateBadge")
                label.setSpan(
                    StyleSpan(Typeface.BOLD),
                    0,
                    titleLine.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                label.setSpan(
                    RelativeSizeSpan(0.76f),
                    titleLine.length + 1,
                    label.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                btn.text = label
                btn.isSelected = loggedIn
            }
        }
        refreshDriveStatesRef[0]?.run()

        // Section 2: Utility Action Row (keeps AccountPanel open!)
        body.addView(
            buildTvSectionHeader(a, "全局顺序与同步工具区", "多源凭据同步与网盘优先级排序"),
            LinearLayout.LayoutParams(-1, -2),
        )
        val labels = arrayOf("一键体检与测速", "同步到全部源", "Cookie 凭据", "网盘优先顺序", "网盘搜索顺序")
        val actions = arrayOf("netdiskHealthCheck", "syncAllSources", "pushCkShow", "panSortShow", "panSourceSortShow")
        var actRow = a.row()
        actRow.clipChildren = false
        actRow.clipToPadding = false
        val actionColumns = if (gridColumns == 1) 2 else labels.size
        actRow.weightSum = actionColumns.toFloat()
        for (c in labels.indices) {
            val action = actions[c]
            val item = a.button(labels[c], "account-action:$action") {}
            item.setOnClickListener {
                savedTvFocusRef = WeakReference(item)
                a.ensureStoragePermissionForNetdisk {
                    if ("netdiskHealthCheck" == action) {
                        KinoNetdiskHealthChecker.showDialog(a)
                        return@ensureStoragePermissionForNetdisk
                    }
                    if ("syncAllSources" == action) {
                        NetdiskCookieSync.confirmSyncAllSources(a)
                        return@ensureStoragePermissionForNetdisk
                    }
                    PluginDialogStyler.clearDirectDriveForward()
                    PluginDialogStyler.watch(a)
                    SettingsScreen(a).accountAction(action, activeSiteRef[0])
                }
            }
            UiCompat.setDefaultFocusHighlightEnabled(item, false)
            item.minWidth = 0
            item.minimumWidth = 0
            item.setSingleLine(true)
            item.ellipsize = TextUtils.TruncateAt.END
            item.textSize = 14f
            item.setPadding(a.dp(8), 0, a.dp(8), 0)
            item.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_LOW, a.dp(14f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
            item.elevation = 0f
            item.setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    item,
                    f,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    MainActivity.WHITE,
                    14,
                    MainActivity.WHITE,
                    MainActivity.DARK,
                    false,
                    1.015f,
                )
            }
            val aLp = LinearLayout.LayoutParams(0, a.dp(42), 1f)
            if ((c + 1) % actionColumns != 0) aLp.rightMargin = a.dp(10)
            aLp.bottomMargin = a.dp(8)
            actRow.addView(item, aLp)
            if ((c + 1) % actionColumns == 0 || c + 1 == labels.size) {
                body.addView(actRow, LinearLayout.LayoutParams(-1, -2))
                if (c + 1 < labels.size) {
                    actRow = a.row()
                    actRow.clipChildren = false
                    actRow.weightSum = actionColumns.toFloat()
                }
            }
        }

        // Section 3: Embedded Auto-Compatible Subscription Source Config Center & Extensions
        body.addView(
            buildTvSectionHeader(a, "订阅源配置扩展区", "源内扩展菜单、AList 挂载与本机配置"),
            LinearLayout.LayoutParams(-1, -2),
        )
        val configEmbedBox = a.vertical()
        configEmbedBox.tag = "account-config-center-embed"
        configEmbedBox.clipChildren = false
        configEmbedBox.clipToPadding = false
        if (activeSiteRef[0] != null) {
            body.addView(configEmbedBox, LinearLayout.LayoutParams(-1, -2))
        }

        val embedReqGen = intArrayOf(0)
        val cachedCategories = ArrayList<Cms.Category>()
        val homeReturnedVideos = booleanArrayOf(false)
        val activeCatId = arrayOf("")
        val folderStack = ArrayList<Array<String?>>()

        val renderEmbedCardsRef = arrayOfNulls<Runnable>(1)
        val renderCenterTabsRef = arrayOfNulls<Runnable>(1)
        val currentEmbedVideos = ArrayList<Cms.Video>()
        val embedStatusTv = a.text("", 12f, MainActivity.MUTED)
        val centerTabsRow = a.row()
        centerTabsRow.clipChildren = false
        val embedCatsRow = a.row()
        embedCatsRow.clipChildren = false
        val embedGridHost = a.vertical()
        embedGridHost.clipChildren = false

        val loadEmbedCategory = EmbedCategoryLoader { catId, folderTitle ->
            val cs = activeSiteRef[0] ?: return@EmbedCategoryLoader
            val req = ++embedReqGen[0]
            embedStatusTv.text = if (!folderTitle.isNullOrEmpty()) {
                "正在加载 $folderTitle…"
            } else {
                "正在读取订阅源配置中心…"
            }
            embedStatusTv.visibility = View.VISIBLE
            a.worker.execute {
                val cats = ArrayList<Cms.Category>()
                val vids = ArrayList<Cms.Video>()
                var err = ""
                try {
                    CspEngine.syncAllPluginActivities(a)
                    val eng = a.engine(cs)
                    if (catId.isNullOrEmpty()) {
                        val homeRaw = eng.home()
                        if (!homeRaw.isNullOrBlank()) {
                            val parsedCats = Cms.categories(homeRaw)
                            if (parsedCats != null) cats.addAll(parsedCats)
                            val homeList = Cms.listing(homeRaw)
                            if (homeList?.videos != null) {
                                vids.addAll(homeList.videos)
                            }
                        }
                        if (vids.isEmpty()) {
                            try {
                                val hvRaw = eng.homeVideos()
                                if (!hvRaw.isNullOrBlank()) {
                                    val hv = Cms.listing(hvRaw)
                                    if (hv?.videos != null) {
                                        vids.addAll(hv.videos)
                                    }
                                }
                            } catch (_: Throwable) {
                            }
                        }
                        if (vids.isEmpty() && cats.isNotEmpty()) {
                            val firstRaw = eng.category(cats[0].id, 1)
                            if (!firstRaw.isNullOrBlank()) {
                                val first = Cms.listing(firstRaw)
                                if (first?.videos != null) {
                                    vids.addAll(first.videos)
                                }
                            }
                        }
                    } else {
                        val catRaw = eng.category(catId, 1)
                        if (!catRaw.isNullOrBlank()) {
                            val listing = Cms.listing(catRaw)
                            if (listing?.videos != null) {
                                vids.addAll(listing.videos)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    err = a.message(t)
                }
                val finalErr = err
                a.ui.post {
                    if (a.isFinishing || !dialog.isShowing || req != embedReqGen[0]) {
                        return@post
                    }
                    if (catId.isNullOrEmpty()) {
                        cachedCategories.clear()
                        cachedCategories.addAll(cats)
                        homeReturnedVideos[0] = vids.isNotEmpty()
                        activeCatId[0] = if (vids.isEmpty() && cats.isNotEmpty()) cats[0].id else ""
                    }
                    currentEmbedVideos.clear()
                    for (item in vids) {
                        if (!isRedundantEmbeddedNetdiskCard(item)) {
                            currentEmbedVideos.add(item)
                        }
                    }
                    if (findConfigCenterSite(a) === cs) {
                        harvestConfigCenterVideos(a, vids)
                    }
                    refreshDriveStatesRef[0]?.run()
                    if (finalErr.isNotEmpty() && vids.isEmpty()) {
                        embedStatusTv.text = "配置中心加载失败：$finalErr"
                        embedStatusTv.visibility = View.VISIBLE
                    } else {
                        embedStatusTv.visibility = View.GONE
                    }
                    renderEmbedCardsRef[0]?.run()
                }
            }
        }

        reloadEmbeddedConfigRef[0] = Runnable {
            if (activeSiteRef[0] == null) return@Runnable
            if (folderStack.isNotEmpty()) {
                val top = folderStack[folderStack.size - 1]
                loadEmbedCategory.load(top[0], top[1])
            } else {
                loadEmbedCategory.load(activeCatId[0], "")
            }
        }

        renderEmbedCardsRef[0] = Runnable {
            embedCatsRow.removeAllViews()
            if (folderStack.isNotEmpty()) {
                val backFolder = a.button("‹ 返回上级", "account-embed-back") {
                    folderStack.removeAt(folderStack.size - 1)
                    reloadEmbeddedConfigRef[0]?.run()
                }
                styleTvCompatPill(a, backFolder, TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.TEXT_PRIMARY)
                val blp = LinearLayout.LayoutParams(-2, a.dp(34))
                blp.rightMargin = a.dp(8)
                embedCatsRow.addView(backFolder, blp)
            }
            if (cachedCategories.isNotEmpty()) {
                if (homeReturnedVideos[0]) {
                    val homeSel = folderStack.isEmpty() && activeCatId[0].isEmpty()
                    val homePill = a.button("全部功能", "account-embed-cat:home") {
                        folderStack.clear()
                        activeCatId[0] = ""
                        loadEmbedCategory.load("", "")
                    }
                    styleTvCompatPill(
                        a,
                        homePill,
                        if (homeSel) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                        if (homeSel) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY,
                    )
                    val hlp = LinearLayout.LayoutParams(-2, a.dp(34))
                    hlp.rightMargin = a.dp(6)
                    embedCatsRow.addView(homePill, hlp)
                }
                for (ci in cachedCategories.indices) {
                    val cat = cachedCategories[ci]
                    val sel = folderStack.isEmpty() && (
                        cat.id == activeCatId[0] ||
                            (!homeReturnedVideos[0] && activeCatId[0].isEmpty() && ci == 0)
                        )
                    val pill = a.button(cat.name, "account-embed-cat:${cat.id}") {
                        folderStack.clear()
                        activeCatId[0] = cat.id
                        loadEmbedCategory.load(cat.id, cat.name)
                    }
                    styleTvCompatPill(
                        a,
                        pill,
                        if (sel) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                        if (sel) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY,
                    )
                    val clp = LinearLayout.LayoutParams(-2, a.dp(34))
                    clp.rightMargin = a.dp(6)
                    embedCatsRow.addView(pill, clp)
                }
            }

            embedGridHost.removeAllViews()
            val total = currentEmbedVideos.size
            var i = 0
            while (i < total) {
                val row = a.row()
                row.clipChildren = false
                for (col in 0 until 2) {
                    val idx = i + col
                    if (idx >= total) {
                        row.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
                        break
                    }
                    val item = currentEmbedVideos[idx]
                    val isFolder = "folder".equals(item.tag, ignoreCase = true)
                    val titleLine = (item.title?.trim() ?: "") + if (isFolder) "  ›" else ""
                    val rem = item.remarks?.trim() ?: ""
                    val cardLabel = if (rem.isEmpty()) titleLine else "$titleLine\n$rem"
                    val cardLogged = rem.contains("已登录")
                        || rem.contains("已绑定")
                        || rem.contains("VIP")
                        || titleLine.contains("已登录")
                    val cBg = if (cardLogged) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                    val cFg = TvDesignTokens.TEXT_PRIMARY
                    val actBtn = a.button(cardLabel, "account-embed-item:$idx") {}
                    actBtn.setOnClickListener {
                        val cs = activeSiteRef[0] ?: return@setOnClickListener
                        if (isFolder) {
                            folderStack.add(arrayOf(item.id, item.title))
                            loadEmbedCategory.load(item.id, item.title)
                            return@setOnClickListener
                        }
                        if (item.action.isNullOrBlank()
                            && !SourceController.isConfigOrNetdiskActionCard(cs, item)
                            && (folderStack.isNotEmpty()
                                || SourceController.looksLikePersonalNetdiskMediaFile(
                                    item.title,
                                    item.remarks,
                                    item.id,
                                ))
                        ) {
                            NetdiskQrBubble.dismissActive(false)
                            dialog.dismiss()
                            a.openListing(cs, item)
                            return@setOnClickListener
                        }
                        a.ensureStoragePermissionForNetdisk {
                            savedTvFocusRef = WeakReference(actBtn)
                            val detectedDrive = PluginDialogStyler.detectDriveKeyFromLabel(
                                "${item.title} ${item.remarks}",
                            )
                            if (shouldArmQrBubbleForEmbedItem(item, detectedDrive)) {
                                NetdiskQrBubble.arm(
                                    a,
                                    actBtn,
                                    detectedDrive ?: "",
                                    item.title,
                                    cs,
                                ) {
                                    refreshDriveStatesRef[0]?.run()
                                    reloadEmbeddedConfigRef[0]?.run()
                                }
                            } else {
                                NetdiskQrBubble.dismissActive(false)
                            }
                            val actCode = if (!item.action.isNullOrBlank()) {
                                item.action.trim()
                            } else {
                                item.id?.trim() ?: ""
                            }
                            PluginDialogStyler.clearDirectDriveForward()
                            PluginDialogStyler.watch(a)
                            SourceController.sourceAction(a, cs, actCode, true)
                        }
                    }
                    UiCompat.setDefaultFocusHighlightEnabled(actBtn, false)
                    actBtn.setSingleLine(false)
                    actBtn.maxLines = 2
                    actBtn.ellipsize = TextUtils.TruncateAt.END
                    actBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    actBtn.textSize = 14f
                    actBtn.setLineSpacing(a.dp(2).toFloat(), 1f)
                    actBtn.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8))
                    actBtn.minHeight = a.dp(50)
                    actBtn.minimumHeight = a.dp(50)
                    actBtn.background = a.bg(cBg, 14f)
                    actBtn.setTextColor(cFg)
                    actBtn.setOnFocusChangeListener { _, f ->
                        FocusMotion.style(
                            a,
                            actBtn,
                            f,
                            cBg,
                            MainActivity.WHITE,
                            14,
                            cFg,
                            MainActivity.DARK,
                            false,
                            1.015f,
                        )
                    }
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (col == 0) lp.rightMargin = a.dp(10)
                    lp.bottomMargin = a.dp(8)
                    row.addView(actBtn, lp)
                }
                embedGridHost.addView(row, LinearLayout.LayoutParams(-1, -2))
                i += 2
            }
            val showEmbedSection = currentEmbedVideos.isNotEmpty()
                || cachedCategories.isNotEmpty()
                || folderStack.isNotEmpty()
                || allConfigCenters.size > 1
                || embedStatusTv.visibility == View.VISIBLE
            configEmbedBox.visibility = if (showEmbedSection) View.VISIBLE else View.GONE
        }

        renderCenterTabsRef[0] = Runnable {
            centerTabsRow.removeAllViews()
            if (allConfigCenters.size <= 1) return@Runnable
            val cur = activeSiteRef[0]
            for (candidate in allConfigCenters) {
                val isCurrent = cur != null && cur.key == candidate.key
                val grp = SourcePicker.siteGroup(candidate)
                val tabLabel = (if (isCurrent) "✓ " else "") +
                    if (SourcePicker.DEFAULT_GROUP == grp) candidate.name else "[$grp] ${candidate.name}"
                val tabBtn = a.button(tabLabel, "account-center-tab:${candidate.key}") {
                    if (activeSiteRef[0] != null && activeSiteRef[0]?.key == candidate.key) {
                        return@button
                    }
                    NetdiskQrBubble.dismissActive(false)
                    activeSiteRef[0] = candidate
                    a.prefs?.edit()
                        ?.putString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, candidate.key)
                        ?.apply()
                    folderStack.clear()
                    cachedCategories.clear()
                    homeReturnedVideos[0] = false
                    activeCatId[0] = ""
                    refreshDriveStatesRef[0]?.run()
                    renderCenterTabsRef[0]?.run()
                    loadEmbedCategory.load("", "")
                }
                styleTvCompatPill(
                    a,
                    tabBtn,
                    if (isCurrent) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                    if (isCurrent) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY,
                )
                val tlp = LinearLayout.LayoutParams(-2, a.dp(34))
                tlp.rightMargin = a.dp(8)
                centerTabsRow.addView(tabBtn, tlp)
            }
        }

        if (activeSiteRef[0] != null) {
            val embedHeader = a.row()
            embedHeader.gravity = Gravity.CENTER_VERTICAL
            embedHeader.setPadding(0, a.dp(6), 0, a.dp(6))
            val embedTitle = a.text(
                if (allConfigCenters.size > 1) {
                    "订阅源配置中心 · 已识别 ${allConfigCenters.size} 个订阅源"
                } else {
                    "订阅源配置中心 · 全部功能自动兼容"
                },
                13.5f,
                0xffe6e6e9.toInt(),
            )
            embedTitle.setTypeface(null, Typeface.BOLD)
            embedHeader.addView(embedTitle, LinearLayout.LayoutParams(0, -2, 1f))
            if (allConfigCenters.size > 1) {
                val switchCenterBtn = a.button(
                    "切换配置中心 (${allConfigCenters.size})",
                    "account-action:switch-config-center",
                ) {
                    dialog.dismiss()
                    showConfigCenterSwitcher(a, allConfigCenters, activeSiteRef[0], anchor)
                }
                styleTvCompatPill(a, switchCenterBtn, TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.TEXT_PRIMARY)
                embedHeader.addView(switchCenterBtn, LinearLayout.LayoutParams(-2, a.dp(34)))
            }
            configEmbedBox.addView(embedHeader, LinearLayout.LayoutParams(-1, -2))

            if (allConfigCenters.size > 1) {
                val centerScroll = HorizontalScrollView(a)
                centerScroll.tag = "account-config-center-tabs"
                centerScroll.isHorizontalScrollBarEnabled = false
                centerScroll.clipChildren = false
                centerScroll.addView(centerTabsRow, FrameLayout.LayoutParams(-2, -2))
                val cslp = LinearLayout.LayoutParams(-1, -2)
                cslp.bottomMargin = a.dp(8)
                configEmbedBox.addView(centerScroll, cslp)
                renderCenterTabsRef[0]?.run()
            }

            val catScroll = HorizontalScrollView(a)
            catScroll.isHorizontalScrollBarEnabled = false
            catScroll.clipChildren = false
            catScroll.addView(embedCatsRow, FrameLayout.LayoutParams(-2, -2))
            val csLp = LinearLayout.LayoutParams(-1, -2)
            csLp.bottomMargin = a.dp(8)
            configEmbedBox.addView(catScroll, csLp)

            embedStatusTv.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(8))
            configEmbedBox.addView(embedStatusTv, LinearLayout.LayoutParams(-1, -2))
            configEmbedBox.addView(embedGridHost, LinearLayout.LayoutParams(-1, -2))

            val refreshEmbedBtn = a.button("刷新配置中心状态", "account-action:refresh-config-center") {
                refreshDriveStatesRef[0]?.run()
                reloadEmbeddedConfigRef[0]?.run()
                a.toast("正在刷新配置中心与登录状态…")
            }
            styleTvCompatPill(a, refreshEmbedBtn, TvDesignTokens.SURFACE_GLASS_LOW, TvDesignTokens.TEXT_PRIMARY)
            val ocLp = LinearLayout.LayoutParams(-1, a.dp(36))
            ocLp.bottomMargin = a.dp(8)
            configEmbedBox.addView(refreshEmbedBtn, ocLp)
        }

        val alistBtn = a.button(
            "挂载 AList 网盘 / 媒体库  ·  ${AlistAccounts.list(a).size} 个已挂载",
            "account-action:alist",
        ) {
            dialog.dismiss()
            AlistAccounts.openManager(a)
        }
        UiCompat.setDefaultFocusHighlightEnabled(alistBtn, false)
        alistBtn.setSingleLine(true)
        alistBtn.ellipsize = TextUtils.TruncateAt.END
        alistBtn.textSize = 14f
        alistBtn.elevation = 0f
        alistBtn.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(14f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
        alistBtn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        alistBtn.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                alistBtn,
                f,
                TvDesignTokens.SURFACE_GLASS_MID,
                TvDesignTokens.FOCUS_FILL_PEARL,
                14,
                TvDesignTokens.TEXT_PRIMARY,
                MainActivity.DARK,
                false,
                1.015f,
            )
        }
        val alistLp = LinearLayout.LayoutParams(-1, a.dp(40))
        alistLp.bottomMargin = a.dp(8)
        body.addView(alistBtn, alistLp)

        val scrollViewport = FrameLayout(a)
        scrollViewport.tag = "scroll-viewport-clip"
        scrollViewport.clipChildren = true
        scrollViewport.clipToPadding = true
        val scroller: ScrollView = TvScrollView(a)
        scroller.clipChildren = false
        scroller.clipToPadding = false
        scroller.isVerticalScrollBarEnabled = false
        scroller.addView(body, FrameLayout.LayoutParams(-1, -2))
        scrollViewport.addView(scroller, FrameLayout.LayoutParams(-1, -1))

        val footer = a.row()
        footer.gravity = Gravity.RIGHT
        footer.clipChildren = false
        footer.clipToPadding = false
        footer.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4))
        val close = a.navButton("完成", "account-close") { dialog.dismiss() }
        footer.addView(close, LinearLayout.LayoutParams(a.dp(120), a.dp(40)))

        val visibleRect = Rect()
        a.window?.decorView?.getWindowVisibleDisplayFrame(visibleRect)
        val visibleW = if (visibleRect.width() > 0) {
            minOf(a.windowWidth(), visibleRect.width())
        } else {
            a.windowWidth()
        }
        val visibleH = if (visibleRect.height() > 0) {
            minOf(a.windowHeight(), visibleRect.height())
        } else {
            a.windowHeight()
        }
        panelW = maxOf(a.dp(320), minOf(panelW, visibleW - a.dp(48)))
        val innerW = maxOf(a.dp(240), panelW - padH * 2)
        headRow.measure(
            View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        footer.measure(
            View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val maxBodyH = computeTvMaxBodyHeight(
            visibleH,
            headRow.measuredHeight,
            footer.measuredHeight,
            padTop + padBottom + a.dp(16),
            a.dp(36),
        )

        panel.addView(scrollViewport, LinearLayout.LayoutParams(-1, maxBodyH))
        body.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val desired = minOf(maxBodyH, maxOf(a.dp(140), b - t))
            val svLp = scrollViewport.layoutParams
            if (svLp != null && svLp.height != desired) {
                svLp.height = desired
                scrollViewport.layoutParams = svLp
            }
        }

        a.gap(panel, 8)
        panel.addView(footer, LinearLayout.LayoutParams(-1, -2))

        val tvLiveRefresh = Runnable {
            if (!dialog.isShowing || a.isFinishing) return@Runnable
            refreshDriveStatesRef[0]?.run()
        }
        activePageRefresh = tvLiveRefresh

        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dialog, anchor, null)
        dialog.setContentView(panel)
        dialog.setOnDismissListener {
            if (activePageRefresh === tvLiveRefresh) activePageRefresh = null
            tvOverlaySuspended = false
            savedTvFocusRef = null
            NetdiskQrBubble.dismissActive(false)
            a.accountDialog = null
            TvDialogFocusCoordinator.onDismiss(a, dialog, focusToken, false)
        }
        dialog.show()
        val window = dialog.window
        if (window != null) {
            window.decorView.tag = "app-dialog"
            window.decorView.minimumWidth = 0
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setLayout(panelW, panelH)
            window.setGravity(Gravity.CENTER)
            val lp = window.attributes
            lp.dimAmount = 0.58f
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.attributes = lp
        }
        panel.post {
            if (!a.reduced) {
                panel.scaleX = 0.95f
                panel.scaleY = 0.95f
                panel.alpha = 0f
                panel.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(160)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            val first = if (permOk) {
                panel.findViewWithTag<View>("account-drive:quark")
            } else {
                panel.findViewWithTag<View>("account-storage-permission")
            }
            first?.requestFocus()
            if (activeSiteRef[0] != null) {
                loadEmbedCategory.load("", "")
            }
            // Async probe for multiple unmerged subscriptions saved in ConfigLibrary
            if (a.configStore != null) {
                val snapCfg = a.config
                a.worker.execute {
                    try {
                        val lib = ConfigLibrary(a.configStore.directory)
                        val mergeable = ArrayList<ConfigLibrary.Entry>()
                        for (e in lib.entries()) {
                            if (e != null && !SubscriptionManager.isMergedOrigin(e.origin)) {
                                mergeable.add(e)
                            }
                        }
                        val activeMergedCount = if (snapCfg?.raw != null) {
                            SubscriptionManager.readMultiSourceMeta(snapCfg.raw).size
                        } else {
                            0
                        }
                        if (mergeable.size >= 2 && activeMergedCount < mergeable.size) {
                            a.ui.post {
                                if (a.isFinishing
                                    || !dialog.isShowing
                                    || multiSubMergeSlot.childCount > 0
                                ) {
                                    return@post
                                }
                                val mergeAllBtn = a.button(
                                    "检测到 ${mergeable.size} 个已添加订阅源 · 点击合并显示全部线路与配置中心",
                                    "account-merge-all-subscriptions",
                                ) {
                                    dialog.dismiss()
                                    SourceController.mergeSavedSubscriptions(a, mergeable)
                                }
                                styleTvCompatPill(a, mergeAllBtn, TvDesignTokens.SURFACE_GLASS_MID, TvDesignTokens.TEXT_PRIMARY)
                                val mlp = LinearLayout.LayoutParams(-1, a.dp(38))
                                mlp.bottomMargin = a.dp(10)
                                multiSubMergeSlot.addView(mergeAllBtn, mlp)
                            }
                        }
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun styleTvCompatPill(a: MainActivity, item: Button, normalBg: Int, normalFg: Int) {
        AccountPanelDriveRoutingSupport.styleTvCompatPill(a, item, normalBg, normalFg)
    }

    private fun showDriveCardMenu(
        a: MainActivity,
        driveCard: Button,
        drive: DriveSpec,
        activeSite: Cms.Site?,
        refreshDriveStates: Runnable?,
        reloadEmbeddedConfig: Runnable?,
    ) {
        AccountPanelDriveRoutingSupport.showDriveCardMenu(
            a,
            driveCard,
            drive,
            activeSite,
            refreshDriveStates,
            reloadEmbeddedConfig,
        )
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

    private fun showConfigCenterSwitcher(
        a: MainActivity,
        centers: List<Cms.Site>,
        activeCenter: Cms.Site?,
        anchor: View?,
    ) {
        AccountPanelDriveRoutingSupport.showConfigCenterSwitcher(a, centers, activeCenter, anchor)
    }

    @JvmStatic
    fun resolveDirectDriveRoute(configSite: Cms.Site?, driveKey: String?): String {
        return AccountPanelDriveRoutingSupport.resolveDirectDriveRoute(configSite, driveKey)
    }

    private fun dispatchDriveLoginAction(
        a: MainActivity,
        preferredSite: Cms.Site?,
        drive: DriveSpec,
        toggleEnableOnly: Boolean = false,
    ) {
        AccountPanelDriveRoutingSupport.dispatchDriveLoginAction(
            a,
            preferredSite,
            drive,
            toggleEnableOnly,
        )
    }
}
