// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.content.DialogInterface
import android.content.SharedPreferences
import android.os.Environment
import org.json.JSONObject
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * Cross-source netdisk credential vault & synchronizer for Android TV.
 *
 * Only after the user confirms sharing, harvests cookies/refresh tokens from spider storage
 * (loose `TV/` text files, unified JSON files such as `tokenm.json`/`pan_config.json`/`wex.json`/
 * `config.json`, and spider-owned `SharedPreferences`), persists them into a global vault
 * (`kino_netdisk_vault`), and mirrors them across every added source, spider storage flavor,
 * QuickJS per-site storage, and in-memory [Cms.Site.ext] JSON payloads so users can deliberately
 * share one login across sources. Startup and source initialization must not call this
 * synchronizer: two sources may intentionally use different accounts.
 */
object NetdiskCookieSync {
    const val VAULT_PREF_NAME = "kino_netdisk_vault"

    @JvmField
    val EXTRA_WEX_PREFS = arrayOf("AiWex_preferences", "AiWex", "WexFnw_preferences")

    private val OBSERVED_PLUGIN_PREF_KEYS = ConcurrentHashMap<String, MutableSet<String>>()

    @JvmStatic
    fun observedPluginPrefNames(): Set<String> {
        return LinkedHashSet(OBSERVED_PLUGIN_PREF_KEYS.keys)
    }

    private const val MAX_OBSERVED_PREF_NAMES = 64
    private const val MAX_OBSERVED_KEYS_PER_PREF = 128

    @JvmStatic
    fun recordObservedPluginPrefKey(prefName: String?, key: String?) {
        if (prefName.isNullOrEmpty()) return
        var set = OBSERVED_PLUGIN_PREF_KEYS[prefName]
        if (set == null) {
            if (OBSERVED_PLUGIN_PREF_KEYS.size >= MAX_OBSERVED_PREF_NAMES) return
            val created = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
            val prev = OBSERVED_PLUGIN_PREF_KEYS.putIfAbsent(prefName, created)
            set = prev ?: created
        }
        if (!key.isNullOrEmpty() && set.size < MAX_OBSERVED_KEYS_PER_PREF) {
            set.add(key)
        }
    }

    private const val KEY_CRED_PREFIX = "cred_"
    private const val KEY_TS_PREFIX = "ts_"

    @JvmField
    val SUPPORTED_DRIVES = arrayOf(
        "quark", "uc", "ali", "baidu", "115", "pikpak", "thunder", "189", "139", "123", "bili",
    )

    @JvmField
    val UNIFIED_JSON_NAMES = arrayOf(
        "tokenm.json",
        "pan_config.json",
        "config.json",
        "token.json",
        "cookie.json",
        "cookies.json",
        "drive.json",
        "wex.json",
        "wex_config.json",
        "local_config.json",
    )

    // File mirroring and purging run only on workers. Never take this lock for a UI save.
    @JvmField
    val SYNC_LOCK = Any()

    // Serializes short read/modify/apply vault transactions, without filesystem or engine calls.
    private val VAULT_LOCK = Any()
    private const val KEY_MIRROR_PREFIX = "mirror_hash_"

    private val PAT_COOKIE_PUS: Pattern = Pattern.compile("(?:^|;\\s*)__pus=[^;\\s]+")
    private val PAT_COOKIE_BDUSS: Pattern = Pattern.compile("(?:^|;\\s*)BDUSS=[^;\\s]+")
    private val PAT_COOKIE_STOKEN: Pattern = Pattern.compile("(?:^|;\\s*)STOKEN=[^;\\s]+")

    private val PG_CACHE_FILES = arrayOf(
        ".quark_user.pg",
        ".uc_user.pg",
        ".baidu_user.pg",
        ".115.pg",
        ".ali.pg",
        ".yd_user.pg",
        ".ty_user.pg",
        ".xunlei_user.pg",
        ".pikpak.pg",
    )

    private class SyncSummary(
        val driveCount: Int,
        val accountChanged: Boolean = false,
    )

    @JvmStatic
    fun isValidCredentialForDrive(driveKey: String?, raw: String?): Boolean {
        if (raw == null) return false
        val s = raw.trim()
        if (s.length < 8) return false
        val lower = s.lowercase(Locale.ROOT)
        if (lower == "null"
            || lower == "undefined"
            || s == "{}"
            || s == "[]"
            || lower == "none"
            || lower == "<none>"
        ) {
            return false
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return false
        }
        if (lower.contains("<html")
            || lower.contains("<!doctype")
            || lower.contains("404 not found")
            || lower.contains("502 bad gateway")
            || lower.contains("nginx/")
            || lower.startsWith("basic <html")
        ) {
            return false
        }
        if (s.startsWith("./") || s.startsWith("/")) {
            return false
        }
        if (s.contains("未登录") || s.contains("未绑定") || s.contains("请扫码")) {
            return false
        }
        if ("ali".equals(driveKey, ignoreCase = true)) {
            return s.length >= 16
        }
        return s.length >= 10
    }

    private fun normalizeCredentialValue(driveKey: String?, raw: String?): String {
        if (raw == null) return ""
        val s = raw.trim()
        if ("ali".equals(driveKey, ignoreCase = true) && s.startsWith("{") && s.endsWith("}")) {
            try {
                val obj = JSONObject(s)
                for (k in arrayOf("refresh_token", "ali_token", "aliToken", "token", "refreshToken")) {
                    val inner = obj.optString(k, "").trim()
                    if (isValidCredentialForDrive("ali", inner)) {
                        return inner
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return if (isValidCredentialForDrive(driveKey, s)) s else ""
    }

    /**
     * Read only the provider selected in the active QR flow. A rewritten file with unchanged
     * login data is not evidence of a new login. Keep fingerprints for the baseline, never log them.
     */
    @JvmStatic
    fun qrLoginRecords(ctx: Context?, drive: String?, verifiedPanStore: Boolean): Map<String, String> {
        val records = LinkedHashMap<String, String>()
        if (ctx == null || drive == null || !SUPPORTED_DRIVES.contains(drive)) {
            return records
        }
        // General TV/PG caches may be updated by any source during this QR session.
        // They are eligible only for the separately confirmed cross-source sync.
        // The Pan QR helper stores these providers as user.cookie or user.cookies, while its
        // playback init consumes a flat cookie header via the source's approved file URL.
        if (verifiedPanStore) addQrLogin(records, drive, panQrCookie(drive))
        return records
    }

    @JvmStatic
    fun panQrCookie(drive: String?): String {
        if (drive != "quark" && drive != "uc" && drive != "baidu") return ""
        return try {
            val file = File(File(Environment.getExternalStorageDirectory(), "DuoDuo"), ".$drive")
            if (!file.isFile || file.length() > 64 * 1024) return ""
            val user = JSONObject(readTextFile(file, 64 * 1024)).getJSONObject("user")
            var cookie = user.optString("cookie", "")
            if (drive == "baidu" && !acceptsPanLogin(drive, cookie)) {
                val fields = user.optJSONObject("cookies") ?: return ""
                val names = ArrayList<String>()
                val it = fields.keys()
                while (it.hasNext()) names.add(it.next())
                names.sort()
                val header = StringBuilder()
                for (key in names) {
                    val value = fields.opt(key)
                    if (value !is String
                        || value.isEmpty()
                        || !isCookieKeyValid(key)
                        || containsCookieBreak(value)
                    ) {
                        continue
                    }
                    if (header.isNotEmpty()) header.append("; ")
                    header.append(key).append('=').append(value)
                }
                cookie = header.toString()
            }
            if (acceptsPanLogin(drive, cookie)) cookie else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun addQrLogin(records: MutableMap<String, String>, drive: String, raw: String?) {
        val value = normalizeCredentialValue(drive, raw)
        if (value.isNotEmpty() && !isCredentialPointer(value)) {
            records[sha256(value)] = value
        }
    }

    @JvmStatic
    fun newQrLogin(before: Set<String>, current: Map<String, String>): String {
        var changed = ""
        for ((key, value) in current) {
            if (before.contains(key)) continue
            if (changed.isNotEmpty()) return "" // Multiple distinct accounts are ambiguous.
            changed = value
        }
        return changed
    }

    @JvmStatic
    fun writeVaultCredential(ctx: Context?, driveKey: String?, rawCred: String?): Boolean {
        if (ctx == null || driveKey == null || rawCred == null) return false
        val drive = driveKey.trim().lowercase(Locale.ROOT)
        val norm = normalizeCredentialValue(drive, rawCred)
        if (norm.isEmpty() || !isValidCredentialForDrive(drive, norm)) return false
        return try {
            val prefs = ctx.applicationContext
                .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val existing = prefs.getString(KEY_CRED_PREFIX + drive, "") ?: ""
            if (drive == "uc_tv" && isRedundantUcTvDowngrade(existing, norm)) {
                return true
            }
            prefs.edit()
                .putString(KEY_CRED_PREFIX + drive, norm)
                .putLong(KEY_TS_PREFIX + drive, System.currentTimeMillis())
                .apply()
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun hasVaultCredential(ctx: Context?, driveKey: String?): Boolean {
        if (ctx == null || driveKey.isNullOrBlank()) return false
        return try {
            val sp = ctx.applicationContext
                .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val value = sp.getString(KEY_CRED_PREFIX + driveKey.trim().lowercase(Locale.ROOT), "")
            isValidCredentialForDrive(driveKey, value)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun readVaultCredential(ctx: Context?, driveKey: String?): String {
        if (ctx == null || driveKey.isNullOrBlank()) return ""
        try {
            val sp = ctx.applicationContext
                .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val value = sp.getString(KEY_CRED_PREFIX + driveKey.trim().lowercase(Locale.ROOT), "")
            if (isValidCredentialForDrive(driveKey, value) && value != null) return value
        } catch (_: Throwable) {
        }
        return panQrCookie(driveKey.trim().lowercase(Locale.ROOT))
    }

    private fun nextRevision(prefs: SharedPreferences, drive: String): Long {
        return maxOf(System.currentTimeMillis(), prefs.getLong(KEY_TS_PREFIX + drive, 0L) + 1L)
    }

    private fun revokeDriveGrants(
        prefs: SharedPreferences,
        edit: SharedPreferences.Editor,
        drive: String,
    ) {
        for ((key, value) in prefs.all) {
            if (!key.startsWith("share_") || value !is String) continue
            try {
                val grant = JSONObject(value)
                if (grant.remove(drive) == null) continue
                if (grant.length() == 0) edit.remove(key)
                else edit.putString(key, grant.toString())
            } catch (_: Exception) {
                edit.remove(key)
            }
        }
    }

    @JvmStatic
    fun clearDriveFromVault(ctx: Context, drive: String): String {
        val prefs = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
        synchronized(VAULT_LOCK) {
            val outgoing = prefs.getString(KEY_CRED_PREFIX + drive, "") ?: ""
            val edit = prefs.edit()
                .remove(KEY_CRED_PREFIX + drive)
                .putLong(KEY_TS_PREFIX + drive, nextRevision(prefs, drive))
            revokeDriveGrants(prefs, edit, drive)
            edit.apply()
            return outgoing
        }
    }

    @JvmStatic
    fun readVaultMap(ctx: Context?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (ctx == null) return out
        try {
            val sp = ctx.applicationContext
                .getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val snapshot = sp.all
            for (drive in SUPPORTED_DRIVES) {
                val raw = snapshot[KEY_CRED_PREFIX + drive]
                val v = raw as? String ?: ""
                if (isValidCredentialForDrive(drive, v)) {
                    out[drive] = v.trim()
                }
            }
        } catch (_: Throwable) {
        }
        return out
    }

    /** Exact filename -> drive mapping for standalone spider cookie/token files. */
    @JvmStatic
    fun exactFilesForDrive(driveKey: String?): Array<String> {
        return when (driveKey) {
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
                "uc_openapi_token.txt",
                "uc_tv_token.txt",
                "ucck.txt",
                "ucpan.txt",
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
            "baidu" -> arrayOf(
                "baidu.txt",
                ".baidu",
                "bd_cookie.txt",
                "baidu_cookie.txt",
                "baiduck.txt",
                "baidupan.txt",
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
            "bili" -> arrayOf("bili.txt", "bili_cookie.txt", "bilibili.txt")
            else -> emptyArray()
        }
    }

    /** Canonical files written when mirroring a logged-in drive outward to spiders. */
    @JvmStatic
    fun writeTargetsForDrive(driveKey: String?): Array<String> {
        return when (driveKey) {
            "quark" -> arrayOf("quark.txt", "quark_cookie.txt", ".quark")
            "uc" -> arrayOf("uc.txt", "uc_cookie.txt", ".uc")
            "ali" -> arrayOf("ali.txt", "ali_token.txt", "aliyundrive.txt", "token.txt")
            "baidu" -> arrayOf("baidu.txt", "bd_cookie.txt", ".baidu")
            "115" -> arrayOf("115.txt", "115_cookie.txt", ".115")
            "pikpak" -> arrayOf("pikpak.txt", "guangya.txt", ".pikpak")
            "189" -> arrayOf("189.txt", "tianyi.txt")
            "139" -> arrayOf("139.txt", "ydyun.txt")
            "123" -> arrayOf("123.txt", "pan123.txt")
            "thunder" -> arrayOf("thunder.txt", "xunlei.txt")
            "bili" -> arrayOf("bili.txt", "bili_cookie.txt")
            else -> emptyArray()
        }
    }

    private fun canonicalJsonKeysForDrive(driveKey: String?): Array<String> {
        return when (driveKey) {
            "quark" -> arrayOf("quark_cookie", "quarkCookie", "quark")
            "uc" -> arrayOf(
                "uc_cookie", "ucCookie", "uc_token", "uc_openapi_token",
                "ucOpenApiToken", "uc_tv_token", "uc",
            )
            "ali" -> arrayOf("ali_token", "aliToken", "refresh_token", "token", "ali")
            "baidu" -> arrayOf("baidu_cookie", "baiduCookie", "bd_cookie", "bduss")
            "115" -> arrayOf("115_cookie", "cookie_115", "pan115_cookie")
            "pikpak" -> arrayOf(
                "pikpak_cookie", "pikpak_token", "pikpak", "guangya_cookie", "guangya",
            )
            "189" -> arrayOf("189_cookie", "ty_auth", "tianyi_cookie")
            "139" -> arrayOf("139_cookie", "yd_auth", "ydyun_cookie")
            "123" -> arrayOf("123_cookie", "pan123_cookie")
            "thunder" -> arrayOf("thunder_cookie", "xunlei_cookie")
            "bili" -> arrayOf("bili_cookie", "biliCookie")
            else -> emptyArray()
        }
    }

    @JvmStatic
    fun driveForJsonOrPrefKey(rawKey: String?): String? {
        if (rawKey == null) return null
        val k = rawKey.trim().lowercase(Locale.ROOT)
        if (k.isEmpty()) return null
        if (k.contains("quark") || k.contains("kuake") || k.contains("夸克") || k.contains("夸父")) {
            return "quark"
        }
        if (k == "uc"
            || k.startsWith("uc_")
            || k.startsWith("uc\n")
            || k.contains("uccookie")
            || k.contains("ucpan")
            || k.contains("优汐")
            || k.contains("优视网盘")
        ) {
            return "uc"
        }
        if (k.contains("pikpak") || k.contains("guangya") || k.contains("光鸭") || k.contains("光雅")) {
            return "pikpak"
        }
        if (k.contains("阿里")
            || k.contains("阿狸")
            || k.contains("ali_token")
            || k.contains("alitoken")
            || k.contains("alipan")
            || k.contains("aliyun")
            || k == "refresh_token"
            || k == "ali"
            || k.startsWith("ali\n")
            || k == "token"
        ) {
            return "ali"
        }
        if (k.contains("百度")
            || k.contains("baidu")
            || k.contains("bd_cookie")
            || k.contains("bduss")
        ) {
            return "baidu"
        }
        if (k.contains("115") || k.contains("pan115")) return "115"
        if (k.contains("天翼") || k.contains("189") || k.contains("tianyi") || k == "ty_auth") {
            return "189"
        }
        if (k.contains("移动云")
            || k.contains("139")
            || k.contains("ydyun")
            || k.contains("yun139")
            || k == "yd_auth"
        ) {
            return "139"
        }
        if (k.contains("123") || k.contains("pan123")) return "123"
        if (k.contains("迅雷") || k.contains("thunder") || k.contains("xunlei")) return "thunder"
        if (k.contains("bili")) return "bili"
        return null
    }

    @JvmStatic
    fun isCredentialLikeKey(rawKey: String?): Boolean {
        if (rawKey == null) return false
        val k = rawKey.trim().lowercase(Locale.ROOT)
        return k.contains("cookie")
            || k.contains("token")
            || k.contains("auth")
            || k.endsWith("ck")
            || k == "bduss"
            || k == "quark"
            || k == "uc"
            || k == "ali"
            || k == "pikpak"
            || k == "guangya"
            || k == "baidu"
            || k == "115"
            || k == "189"
            || k == "139"
            || k == "123"
            || k == "thunder"
            || k == "bili"
    }

    /** Harvests newest valid credentials per drive from all loose files, JSONs & XML prefs. */
    @JvmStatic
    fun harvestDirectorySet(
        searchDirs: List<File?>?,
        prefXmlFiles: List<File?>?,
    ): Map<String, String> {
        return harvestDirectorySet(searchDirs, prefXmlFiles, LinkedHashMap())
    }

    private fun harvestDirectorySet(
        searchDirs: List<File?>?,
        prefXmlFiles: List<File?>?,
        bestMtime: MutableMap<String, Long>,
    ): Map<String, String> {
        val best = LinkedHashMap<String, String>()

        if (searchDirs != null) {
            for (dir in searchDirs) {
                if (dir == null || !dir.isDirectory) continue
                sanitizeAndHarvestPgFiles(dir, best, bestMtime)
                for (drive in SUPPORTED_DRIVES) {
                    for (name in exactFilesForDrive(drive)) {
                        val f = File(dir, name)
                        if (!f.isFile || f.length() < 8 || f.length() > 64 * 1024) continue
                        val raw = readTextFile(f, 64 * 1024)
                        val value = normalizeCredentialValue(drive, raw)
                        if (value.isNotEmpty()) {
                            considerCandidate(best, bestMtime, drive, value, f.lastModified())
                        }
                    }
                }
                for (jsonName in UNIFIED_JSON_NAMES) {
                    val jf = File(dir, jsonName)
                    if (!jf.isFile || jf.length() < 12 || jf.length() > 512 * 1024) continue
                    val text = readTextFile(jf, 512 * 1024)
                    harvestFromJsonText(text, jf.lastModified(), best, bestMtime)
                }
            }
        }
        if (prefXmlFiles != null) {
            for (xf in prefXmlFiles) {
                if (xf == null || !xf.isFile || !xf.name.endsWith(".xml")) continue
                if (isExcludedAppPrefName(xf.name)) continue
                if (xf.length() < 32 || xf.length() > 256 * 1024) continue
                val xml = readTextFile(xf, 256 * 1024)
                harvestFromXmlPrefs(xml, xf.lastModified(), best, bestMtime)
            }
        }
        return best
    }

    private fun driveForPgCacheFile(fileName: String): String? {
        return when (fileName) {
            ".quark_user.pg" -> "quark"
            ".uc_user.pg" -> "uc"
            ".baidu_user.pg" -> "baidu"
            ".115.pg" -> "115"
            ".pikpak.pg" -> "pikpak"
            else -> null
        }
    }

    private fun pgCacheFileForDrive(drive: String?): String? {
        return when (drive) {
            "quark" -> ".quark_user.pg"
            "uc" -> ".uc_user.pg"
            "baidu" -> ".baidu_user.pg"
            else -> null
        }
    }

    @JvmStatic
    fun allPgCacheFileForDrive(drive: String?): String? {
        return when (drive) {
            "quark" -> ".quark_user.pg"
            "uc" -> ".uc_user.pg"
            "baidu" -> ".baidu_user.pg"
            "115" -> ".115.pg"
            "ali" -> ".ali.pg"
            "139" -> ".yd_user.pg"
            "189" -> ".ty_user.pg"
            "thunder" -> ".xunlei_user.pg"
            "pikpak" -> ".pikpak.pg"
            else -> null
        }
    }

    private fun isPoisonedPgContent(rawInput: String?): Boolean {
        if (rawInput == null) return false
        var raw = rawInput
        if (raw.trim().startsWith("{")) {
            try {
                // A profile may have an avatar or endpoint URL alongside its valid cookie.
                val cookie = JSONObject(raw).opt("cookie")
                if (cookie !is String) return false
                raw = cookie
            } catch (_: Exception) {
                return false
            }
        }
        val lower = raw.lowercase(Locale.ROOT)
        return lower.contains("<html")
            || lower.contains("<!doctype")
            || lower.contains("404 not found")
            || lower.contains("nginx/")
            || lower.contains("http://")
            || lower.contains("https://")
            || lower.contains("./lib/")
    }

    @JvmStatic
    fun sanitizeAndHarvestPgFiles(
        dir: File?,
        best: MutableMap<String, String>?,
        bestMtime: MutableMap<String, Long>?,
    ) {
        if (dir == null || !dir.isDirectory) return
        for (pgName in PG_CACHE_FILES) {
            val f = File(dir, pgName)
            if (!f.isFile || f.length() == 0L || f.length() > 512 * 1024) continue
            val raw = readTextFile(f, 512 * 1024)
            if (isPoisonedPgContent(raw)) {
                try {
                    f.delete()
                } catch (_: Throwable) {
                }
                continue
            }
            val drive = driveForPgCacheFile(pgName)
            if (drive != null && best != null && bestMtime != null && raw.trim().startsWith("{")) {
                try {
                    val obj = JSONObject(raw.trim())
                    val cookie = normalizeCredentialValue(drive, obj.optString("cookie", ""))
                    if (cookie.isNotEmpty()) {
                        considerCandidate(best, bestMtime, drive, cookie, f.lastModified())
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun writePgCredentialFile(dir: File?, drive: String?, cred: String?): Boolean {
        val pgName = pgCacheFileForDrive(drive)
        if (pgName == null || dir == null || !isValidCredentialForDrive(drive, cred) || cred == null) {
            return false
        }
        val pgFile = File(dir, pgName)
        var obj: JSONObject? = null
        if (pgFile.isFile && pgFile.length() > 0 && pgFile.length() < 512 * 1024) {
            val raw = readTextFile(pgFile, 512 * 1024).trim()
            if (!isPoisonedPgContent(raw) && raw.startsWith("{")) {
                try {
                    obj = JSONObject(raw)
                    if (cred == obj.optString("cookie", "").trim()) {
                        return false
                    }
                } catch (_: Throwable) {
                    obj = null
                }
            }
        }
        if (obj == null) obj = JSONObject()
        val now = System.currentTimeMillis()
        return try {
            obj.put("cookie", cred)
            obj.put("cookie_time", now)
            if (drive == "quark" || drive == "uc") {
                obj.put("last_refresh_time", now)
                obj.remove("member_type") // A different login must refresh its own account tier.
                obj.put("last_update_time", now)
            }
            writeTextIfChanged(pgFile, obj.toString())
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractUcTvField(jsonText: String?, field: String?): String {
        if (jsonText == null || field == null) return ""
        try {
            val obj = JSONObject(jsonText.trim())
            val direct = obj.optString(field, "").trim()
            if (direct.isNotEmpty()) return direct
            val data = obj.optJSONObject("data")
            if (data != null) {
                val nested = data.optString(field, "").trim()
                if (nested.isNotEmpty()) return nested
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    private fun ucTvRichness(raw: String?): Int {
        if (raw.isNullOrBlank()) return 0
        val s = raw.trim()
        if (!s.startsWith("{")) return 1
        val hasRt = extractUcTvField(s, "refresh_token").isNotEmpty()
        val hasDev = extractUcTvField(s, "device_id").isNotEmpty()
        val hasAt = extractUcTvField(s, "access_token").isNotEmpty()
        if (hasAt && hasRt && hasDev) return 4
        if (hasRt && hasDev) return 3
        if (hasRt || hasAt) return 2
        return 0
    }

    private fun ucTvRefreshTokenValue(raw: String?): String {
        if (raw == null) return ""
        val s = raw.trim()
        if (s.isEmpty()) return ""
        return if (s.startsWith("{")) extractUcTvField(s, "refresh_token") else s
    }

    @JvmStatic
    fun isRedundantUcTvDowngrade(richerExisting: String?, candidate: String?): Boolean {
        if (richerExisting == null || candidate == null) return false
        val exRank = ucTvRichness(richerExisting)
        val candRank = ucTvRichness(candidate)
        if (exRank <= candRank) return false
        val exRt = ucTvRefreshTokenValue(richerExisting)
        val candRt = ucTvRefreshTokenValue(candidate)
        return exRt.isNotEmpty() && exRt == candRt
    }

    private fun considerCandidate(
        best: MutableMap<String, String>,
        bestMtime: MutableMap<String, Long>,
        drive: String?,
        value: String?,
        mtime: Long,
    ) {
        if (drive == null || value.isNullOrEmpty()) return
        val prev = best[drive]
        if (drive == "uc_tv") {
            if (isRedundantUcTvDowngrade(prev, value)) {
                return
            }
            if (isRedundantUcTvDowngrade(value, prev)) {
                best[drive] = value
                val prevTs = bestMtime[drive]
                bestMtime[drive] = if (prevTs == null) mtime else maxOf(prevTs, mtime)
                return
            }
        }
        val prevTs = bestMtime[drive]
        if (prevTs == null || mtime >= prevTs) {
            best[drive] = value
            bestMtime[drive] = mtime
        }
    }

    private fun harvestFromJsonText(
        text: String?,
        mtime: Long,
        best: MutableMap<String, String>,
        bestMtime: MutableMap<String, Long>,
    ) {
        if (text == null) return
        val trimmed = text.trim()
        if (!trimmed.startsWith("{")) return
        try {
            val obj = JSONObject(trimmed)
            val pairedRt = obj.optString("uc_refresh_token", "").trim()
            val pairedDev = obj.optString("Wex_ucpan_device_id", "").trim()
            if (pairedRt.isNotEmpty()
                && pairedDev.isNotEmpty()
                && isValidCredentialForDrive("uc_tv", pairedRt)
            ) {
                val bundle = JSONObject()
                bundle.put("refresh_token", pairedRt)
                bundle.put("device_id", pairedDev)
                val normBundle = normalizeCredentialValue("uc_tv", bundle.toString())
                if (normBundle.isNotEmpty()) {
                    considerCandidate(best, bestMtime, "uc_tv", normBundle, mtime)
                }
            }
            harvestJsonObjectRecursive(obj, "", mtime, best, bestMtime, 0)
        } catch (_: Throwable) {
        }
    }

    private fun harvestJsonObjectRecursive(
        obj: JSONObject?,
        parentKey: String,
        mtime: Long,
        best: MutableMap<String, String>,
        bestMtime: MutableMap<String, Long>,
        depth: Int,
    ) {
        if (obj == null || depth > 6) return
        val it = obj.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = obj.opt(k)
            if (v is JSONObject) {
                val hint = detectDriveHint(k, "")
                harvestJsonObjectRecursive(
                    v,
                    hint ?: parentKey,
                    mtime,
                    best,
                    bestMtime,
                    depth + 1,
                )
            } else if (v is String) {
                val rawVal = v.trim()
                val drive = unifiedFieldDrive(parentKey.ifEmpty { null }, k, depth)
                if (drive != null) {
                    val normalized = normalizeCredentialValue(drive, rawVal)
                    if (normalized.isNotEmpty()) {
                        considerCandidate(best, bestMtime, drive, normalized, mtime)
                    }
                }
            }
        }
    }

    private fun harvestFromXmlPrefs(
        xml: String?,
        mtime: Long,
        best: MutableMap<String, String>,
        bestMtime: MutableMap<String, Long>,
    ) {
        if (xml.isNullOrEmpty()) return
        var idx = 0
        while (idx >= 0 && idx < xml.length) {
            val tagStart = xml.indexOf("<string ", idx)
            if (tagStart < 0) break
            val nameAttr = xml.indexOf("name=\"", tagStart)
            val tagClose = xml.indexOf('>', tagStart)
            val endTag = if (tagClose > 0) xml.indexOf("</string>", tagClose) else -1
            if (nameAttr > tagStart && nameAttr < tagClose && endTag > tagClose) {
                val qEnd = xml.indexOf('"', nameAttr + 6)
                if (qEnd > nameAttr + 6 && qEnd < tagClose) {
                    val prefKey = xml.substring(nameAttr + 6, qEnd)
                    val rawVal = unescapeBasicXml(xml.substring(tagClose + 1, endTag).trim())
                    val drive = driveForJsonOrPrefKey(prefKey)
                    if (drive != null && isCredentialLikeKey(prefKey)) {
                        val norm = normalizeCredentialValue(drive, rawVal)
                        if (norm.isNotEmpty()) {
                            considerCandidate(best, bestMtime, drive, norm, mtime)
                        }
                    }
                }
            }
            idx = if (endTag > 0) endTag + 9 else tagStart + 8
        }
    }

    private fun unescapeBasicXml(s: String): String {
        if (s.indexOf('&') < 0) return s
        return s.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    }

    @JvmStatic
    fun isExcludedAppPrefName(name: String?): Boolean {
        if (name == null) return true
        val lower = name.lowercase(Locale.ROOT)
        return lower.contains("poixtig.kino")
            || lower.contains("kino_netdisk_vault")
            || lower.contains("tv_nav_custom")
            || lower.contains("series_scrape")
            || lower.contains("kino_player_hud")
            || lower.startsWith("js-source-")
            || lower.startsWith("wvjs-source-")
            || lower.startsWith("webview")
            || lower.startsWith("chromium")
            || lower.startsWith("com.google.")
    }

    /**
     * Mirrors vaulted credentials outward into loose files and unified JSONs across the given
     * target directories without clobbering unrelated keys.
     */
    @JvmStatic
    fun mirrorVaultToDirectories(
        vault: Map<String, String>?,
        primaryTvDirs: List<File?>?,
        secondaryDirs: List<File?>?,
        jsonSearchDirs: List<File?>?,
    ): Int {
        if (vault.isNullOrEmpty()) return 0
        var written = 0

        val allWriteDirs = ArrayList<File?>()
        if (primaryTvDirs != null) allWriteDirs.addAll(primaryTvDirs)
        if (secondaryDirs != null) allWriteDirs.addAll(secondaryDirs)

        for (dir in allWriteDirs) {
            if (dir == null) continue
            if (!ensureWritableDirectory(dir)) continue
            for ((drive, cred) in vault) {
                if (!isValidCredentialForDrive(drive, cred)) continue
                val names = LinkedHashSet<String>(writeTargetsForDrive(drive).asList())
                for (alias in exactFilesForDrive(drive)) {
                    if (File(dir, alias).isFile) names.add(alias)
                }
                for (fileName in names) {
                    val out = File(dir, fileName)
                    if (writeTextIfChanged(out, cred)) {
                        written++
                    }
                }
            }
        }

        // Write/update canonical unified JSON & PG cache files in primary TV directories
        if (primaryTvDirs != null) {
            for (tvDir in primaryTvDirs) {
                if (tvDir == null || !ensureWritableDirectory(tvDir)) continue
                sanitizeAndHarvestPgFiles(tvDir, null, null)
                for (canonicalJson in arrayOf("tokenm.json", "pan_config.json")) {
                    if (mergeVaultIntoJsonFile(File(tvDir, canonicalJson), vault, true)) {
                        written++
                    }
                }
                for ((drive, cred) in vault) {
                    if (writePgCredentialFile(tvDir, drive, cred)) {
                        written++
                    }
                }
            }
        }

        // Non-destructively merge into existing unified JSON configs anywhere spiders placed them
        if (jsonSearchDirs != null) {
            for (dir in jsonSearchDirs) {
                if (dir == null || !dir.isDirectory) continue
                sanitizeAndHarvestPgFiles(dir, null, null)
                for (jsonName in UNIFIED_JSON_NAMES) {
                    val existing = File(dir, jsonName)
                    if (existing.isFile && existing.canWrite()) {
                        if (mergeVaultIntoJsonFile(existing, vault, false)) {
                            written++
                        }
                    }
                }
            }
        }
        return written
    }

    @JvmStatic
    fun mergeVaultIntoJsonFile(
        file: File?,
        vault: Map<String, String>?,
        createIfMissing: Boolean,
    ): Boolean {
        if (file == null || vault.isNullOrEmpty()) return false
        if (!file.exists() && !createIfMissing) return false
        var obj: JSONObject? = null
        if (file.isFile && file.length() > 0 && file.length() < 512 * 1024) {
            val raw = readTextFile(file, 512 * 1024).trim()
            if (raw.startsWith("{")) {
                try {
                    obj = JSONObject(raw)
                } catch (_: Throwable) {
                    return false
                }
            } else if (raw.isNotEmpty()) {
                // Do not overwrite non-JSON files
                return false
            }
        }
        if (obj == null) {
            if (!createIfMissing) return false
            obj = JSONObject()
        }
        var modified: Boolean
        try {
            modified = enrichCredentialFields(obj, null, vault, 0, true)
            if (createIfMissing) {
                for ((drive, value) in vault) {
                    if (!isValidCredentialForDrive(drive, value)) continue
                    for (alias in canonicalJsonKeysForDrive(drive)) {
                        if (!obj.has(alias) || obj.isNull(alias)) {
                            obj.put(alias, value)
                            modified = true
                        }
                    }
                }
            }
        } catch (_: Exception) {
            return false
        }
        if (!modified && file.isFile) return false
        return writeTextIfChanged(file, obj.toString())
    }

    @JvmStatic
    fun enrichExtObject(
        rawExt: Any?,
        siteName: String?,
        siteApi: String?,
        vault: Map<String, String>?,
    ): Any? {
        if (rawExt == null || vault.isNullOrEmpty()) return rawExt
        if (rawExt is String) {
            return enrichExtJson(rawExt, siteName, siteApi, vault)
        }
        if (rawExt is JSONObject) {
            val enriched = enrichExtJson(rawExt.toString(), siteName, siteApi, vault) ?: return rawExt
            return try {
                JSONObject(enriched)
            } catch (_: Throwable) {
                rawExt
            }
        }
        return rawExt
    }

    @JvmStatic
    fun rewriteSiteExtForRuntime(
        rawExt: Any?,
        siteName: String?,
        siteApi: String?,
        vault: Map<String, String>?,
        localProxyPort: Int,
    ): Any? {
        if (rawExt == null || vault.isNullOrEmpty()) return rawExt
        val enriched = enrichExtObject(rawExt, siteName, siteApi, vault)
        if (localProxyPort <= 0) return enriched
        if (enriched is String) {
            return rewriteExtStringForRuntime(enriched, localProxyPort)
        }
        if (enriched is JSONObject) {
            val rewritten = rewriteExtStringForRuntime(enriched.toString(), localProxyPort)
                ?: return enriched
            return try {
                JSONObject(rewritten)
            } catch (_: Throwable) {
                enriched
            }
        }
        return enriched
    }

    private fun rewriteExtStringForRuntime(raw: String?, localProxyPort: Int): String? {
        if (raw == null || localProxyPort <= 0) return raw
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return raw
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            return try {
                val obj = JSONObject(trimmed)
                var changed = false
                val it = obj.keys()
                val keys = ArrayList<String>()
                while (it.hasNext()) keys.add(it.next())
                for (k in keys) {
                    val v = obj.opt(k)
                    if (v !is String) continue
                    if (scriptStorageDrive(k, '\n') == null && !isCredentialLikeKey(k)) continue
                    val mapped = mapTokenPointerUrl(v, localProxyPort)
                    if (v != mapped) {
                        obj.put(k, mapped)
                        changed = true
                    }
                }
                if (changed) obj.toString() else raw
            } catch (_: Throwable) {
                raw
            }
        }
        return mapTokenPointerUrl(trimmed, localProxyPort)
    }

    private fun mapTokenPointerUrl(rawPointer: String?, localProxyPort: Int): String? {
        if (rawPointer == null || localProxyPort <= 0) return rawPointer
        val s = rawPointer.trim()
        val lower = s.lowercase(Locale.ROOT)
        if (lower.startsWith("http://127.0.0.1:9978/file/")) {
            return "http://127.0.0.1:$localProxyPort/file/${s.substring("http://127.0.0.1:9978/file/".length)}"
        }
        if (lower.startsWith("http://localhost:9978/file/")) {
            return "http://127.0.0.1:$localProxyPort/file/${s.substring("http://localhost:9978/file/".length)}"
        }
        if (lower.endsWith("/tokenm.json")
            || lower == "tokenm.json"
            || lower.endsWith("/pan_config.json")
            || lower == "pan_config.json"
        ) {
            val targetName = if (lower.endsWith("pan_config.json")) "pan_config.json" else "tokenm.json"
            return "http://127.0.0.1:$localProxyPort/file/TV/$targetName"
        }
        if (!lower.contains("://")
            && !lower.startsWith("/")
            && !lower.contains("..")
            && !lower.contains("\\")
            && !lower.contains("?")
        ) {
            val name = lower.substring(lower.lastIndexOf('/') + 1)
            if (lower == name
                || lower == "./$name"
                || lower == "tv/$name"
                || lower == "./tv/$name"
            ) {
                for (drive in SUPPORTED_DRIVES) {
                    for (alias in writeTargetsForDrive(drive)) {
                        if (alias == name) {
                            return "http://127.0.0.1:$localProxyPort/file/TV/$alias"
                        }
                    }
                }
            }
        }
        return rawPointer
    }

    @JvmStatic
    fun enrichExtJson(
        rawExt: String?,
        siteName: String?,
        siteApi: String?,
        vault: Map<String, String>?,
    ): String? {
        if (rawExt == null || vault.isNullOrEmpty() || !rawExt.trim().startsWith("{")) {
            return rawExt
        }
        return try {
            val obj = JSONObject(rawExt.trim())
            val provider = detectDriveHint(siteApi, "") ?: detectDriveHint(siteName, "")
            if (enrichCredentialFields(obj, provider, vault, 0, false)) obj.toString() else rawExt
        } catch (_: Exception) {
            rawExt
        }
    }

    @Throws(Exception::class)
    private fun enrichCredentialFields(
        obj: JSONObject,
        provider: String?,
        vault: Map<String, String>,
        depth: Int,
        unified: Boolean,
    ): Boolean {
        if (depth > 6) return false
        var changed = false
        val fields = obj.keys()
        while (fields.hasNext()) {
            val field = fields.next()
            val current = obj.opt(field)
            if (current is JSONObject) {
                val declared = detectDriveHint(field, "")
                changed = changed or enrichCredentialFields(
                    current,
                    declared ?: provider,
                    vault,
                    depth + 1,
                    unified,
                )
                continue
            }
            if (current !is String && !obj.isNull(field)) continue
            val drive = if (unified) {
                unifiedFieldDrive(provider, field, depth)
            } else {
                driveForStorageField(provider, field)
            }
            if (drive == null) continue
            val replacement = vault[drive]
            if (replacement == null
                || (replacement.isNotEmpty() && !isValidCredentialForDrive(drive, replacement))
            ) {
                continue
            }
            val old = obj.optString(field, "").trim()
            if (isCredentialPointer(old) || old == replacement) continue
            obj.put(field, replacement)
            changed = true
        }
        return changed
    }

    private fun unifiedFieldDrive(provider: String?, field: String, depth: Int): String? {
        if (depth == 0
            && provider == null
            && (field == "token" || field == "refresh_token")
        ) {
            return "ali"
        }
        return driveForStorageField(provider, field)
    }

    private fun driveForStorageField(provider: String?, field: String): String? {
        val key = field.lowercase(Locale.ROOT).replace("-", "").replace("_", "")
        return when (key) {
            "cookie", "cookies", "ck" -> if (provider == "ali") null else provider
            "token", "refreshtoken" -> if (provider == "ali") provider else null
            else -> if (isCredentialLikeKey(field) || key.endsWith("ck")) {
                driveForJsonOrPrefKey(field)
            } else {
                null
            }
        }
    }

    private fun grantKey(config: Cms.Config, site: Cms.Site): String {
        return "share_" + sha256(
            config.origin + "\n" +
                site.key + "\n" +
                site.api + "\n" +
                site.primaryJar(config) + "\n" +
                site.ext,
        )
    }

    @JvmStatic
    fun approvedCredentials(
        ctx: Context,
        config: Cms.Config?,
        site: Cms.Site?,
    ): Map<String, String> {
        val approved = LinkedHashMap<String, String>()
        if (config == null || site == null) return approved
        try {
            val prefs = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val key = grantKey(config, site)
            val snapshot = prefs.all
            val approval = snapshot[key]
            if (approval !is String) return approved
            val fingerprints = JSONObject(approval)
            for (drive in SUPPORTED_DRIVES) {
                val raw = snapshot[KEY_CRED_PREFIX + drive]
                val value = (raw as? String)?.trim() ?: ""
                if (isValidCredentialForDrive(drive, value)
                    && sha256(value) == fingerprints.optString(drive)
                ) {
                    approved[drive] = value
                }
            }
        } catch (_: Exception) {
        }
        return approved
    }

    @JvmStatic
    fun approvedExt(ctx: Context, config: Cms.Config?, site: Cms.Site): Any? {
        return rewriteSiteExtForRuntime(
            site.ext,
            site.name,
            site.api,
            approvedCredentials(ctx, config, site),
            ProxyAddress.port,
        )
    }

    @JvmStatic
    fun panFileExt(ctx: Context, original: Any?, approved: Map<String, String>): Any? {
        if (approved.isEmpty() || ProxyAddress.port <= 0 || ctx.filesDir == null) {
            return original
        }
        return try {
            val raw = original?.toString()?.trim() ?: ""
            val copy = if (raw.isEmpty()) JSONObject() else JSONObject(raw)
            val dir = File(ctx.filesDir, "TV")
            val fields = arrayOf(
                arrayOf("quark", "quark"),
                arrayOf("uc", "uc"),
                arrayOf("baidu", "baidu"),
                arrayOf("189", "tianyi"),
                arrayOf("123", "p123"),
                arrayOf("thunder", "xunlei"),
            )
            for (field in fields) {
                val drive = field[0]
                val value = approved[drive]
                if (!acceptsPanLogin(drive, value)) continue
                val file = writeTargetsForDrive(drive)[0]
                if (value != readTextFile(File(dir, file), 64 * 1024).trim()) continue
                copy.put(field[1], "http://127.0.0.1:${ProxyAddress.port}/file/TV/$file")
            }
            copy
        } catch (_: Exception) {
            original
        }
    }

    private fun isCookieKeyValid(key: String?): Boolean {
        if (key.isNullOrEmpty()) return false
        for (i in 0 until key.length) {
            val c = key[i]
            val ok = (c in 'A'..'Z')
                || (c in 'a'..'z')
                || (c in '0'..'9')
                || c == '_'
                || c == '-'
            if (!ok) return false
        }
        return true
    }

    private fun containsCookieBreak(value: String?): Boolean {
        if (value.isNullOrEmpty()) return false
        for (i in 0 until value.length) {
            val c = value[i]
            if (c == ';' || c == '\r' || c == '\n') return true
        }
        return false
    }

    private fun containsStandaloneAsciiWord(haystackLower: String?, wordLower: String?): Boolean {
        if (haystackLower == null || wordLower.isNullOrEmpty()) return false
        val hLen = haystackLower.length
        val wLen = wordLower.length
        if (wLen > hLen) return false
        var idx = haystackLower.indexOf(wordLower, 0)
        while (idx >= 0) {
            val beforeOk = idx == 0 || !isAsciiLowerAlnum(haystackLower[idx - 1])
            val end = idx + wLen
            val afterOk = end == hLen || !isAsciiLowerAlnum(haystackLower[end])
            if (beforeOk && afterOk) return true
            idx = haystackLower.indexOf(wordLower, idx + 1)
        }
        return false
    }

    private fun isAsciiLowerAlnum(c: Char): Boolean {
        return (c in 'a'..'z') || (c in '0'..'9')
    }

    private fun acceptsPanLogin(drive: String?, value: String?): Boolean {
        if (value.isNullOrEmpty()) return false
        if (drive == "quark" || drive == "uc") {
            return PAT_COOKIE_PUS.matcher(value).find()
        }
        if (drive == "baidu") {
            return PAT_COOKIE_BDUSS.matcher(value).find()
                && PAT_COOKIE_STOKEN.matcher(value).find()
        }
        return try {
            val login = JSONObject(value)
            login.opt("username") is String
                && login.getString("username").isNotEmpty()
                && login.opt("password") is String
                && login.getString("password").isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun readScriptCredential(
        approved: Map<String, String>,
        key: String,
        separator: Char,
        local: String,
    ): String {
        if (approved.isEmpty() || isCredentialPointer(local.trim())) return local
        val drive = scriptStorageDrive(key, separator)
        if (drive == null || isValidCredentialForDrive(drive, local)) return local
        return approved[drive] ?: local
    }

    private fun scriptStorageDrive(key: String, separator: Char): String? {
        val split = key.lastIndexOf(separator)
        val scope = if (split > 0) key.substring(0, split) else ""
        val field = if (split > 0) key.substring(split + 1) else key
        return driveForStorageField(detectDriveHint(scope, ""), field)
    }

    private fun isCredentialPointer(value: String): Boolean {
        return value.startsWith("http://")
            || value.startsWith("https://")
            || value.startsWith("file:")
            || value.startsWith("clan:")
            || value.startsWith("/")
            || value.startsWith("./")
            || value.startsWith("../")
    }

    private fun detectDriveHint(siteName: String?, siteApi: String?): String? {
        val api = siteApi?.trim() ?: ""
        val combined = (siteName ?: "") + " " + if (api.startsWith("csp_")) api.substring(4) else ""
        val lower = combined.lowercase(Locale.ROOT)
        val aliases = arrayOf(
            arrayOf("quark", "quark", "kuake", "夸克", "夸父"),
            arrayOf("uc", "ucpan", "uc4k", "ucdrive", "ucsearch", "优汐", "优视网盘", "神马网盘"),
            arrayOf("pikpak", "pikpak", "guangya", "光鸭", "光雅", "派克"),
            arrayOf("ali", "alipan", "aliyun", "alydrive", "阿里", "阿狸", "阿盘"),
            arrayOf("baidu", "baidu", "百度", "嘟嘟"),
            arrayOf("115", "115"),
            arrayOf("189", "189", "天翼"),
            arrayOf("139", "139", "移动云", "移动网盘", "和彩云"),
            arrayOf("123", "123"),
            arrayOf("thunder", "thunder", "xunlei", "迅雷"),
            arrayOf("bili", "bilibili", "哔哩"),
        )
        var found: String? = null
        for (names in aliases) {
            var matches = containsStandaloneAsciiWord(lower, names[0])
            var i = 1
            while (!matches && i < names.size) {
                matches = lower.contains(names[i])
                i++
            }
            if (!matches) continue
            if (found != null) return null
            found = names[0]
        }
        return found
    }

    @JvmStatic
    fun addUniqueDir(list: MutableList<File>, dir: File?) {
        if (dir == null) return
        for (existing in list) {
            if (existing == dir) return
        }
        list.add(dir)
    }

    @JvmStatic
    fun buildPrimaryTvDirs(ctx: Context): List<File> {
        val out = ArrayList<File>()
        val filesDir = ctx.filesDir
        if (filesDir != null) addUniqueDir(out, File(filesDir, "TV"))
        val extFiles = ctx.getExternalFilesDir(null)
        if (extFiles != null) addUniqueDir(out, File(extFiles, "TV"))
        val cacheDir = ctx.cacheDir
        if (cacheDir != null) addUniqueDir(out, File(cacheDir, "TV"))
        try {
            val extRoot = Environment.getExternalStorageDirectory()
            val extTv = File(extRoot, "TV")
            if (extTv.isDirectory && extTv.canWrite()) {
                addUniqueDir(out, extTv)
            } else if (extRoot != null && extRoot.canWrite()) {
                addUniqueDir(out, extTv)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @JvmStatic
    fun buildSecondaryWriteDirs(ctx: Context): List<File> {
        val out = ArrayList<File>()
        val filesDir = ctx.filesDir
        if (filesDir != null) {
            addUniqueDir(out, filesDir)
            for (sub in arrayOf("tvfan", "fatcat")) {
                addUniqueDir(out, File(filesDir, sub))
            }
            for (sub in arrayOf("tv", "wex", "pan", "pg")) {
                val d = File(filesDir, sub)
                if (d.isDirectory) addUniqueDir(out, d)
            }
        }
        val cacheDir = ctx.cacheDir
        if (cacheDir != null) {
            for (sub in arrayOf("tv", "wex")) {
                val d = File(cacheDir, sub)
                if (d.isDirectory) addUniqueDir(out, d)
            }
        }
        return out
    }

    @JvmStatic
    fun buildHarvestDirs(ctx: Context): List<File> {
        val dirs = ArrayList<File>()
        val extRoot = Environment.getExternalStorageDirectory()
        val roots = arrayOf(
            ctx.filesDir,
            ctx.cacheDir,
            ctx.getExternalFilesDir(null),
            ctx.externalCacheDir,
            File(extRoot, "TV"),
            File(extRoot, "tvbox/TV"),
            File(extRoot, "Download/TV"),
        )
        val subs = arrayOf(
            "TV", "tv", "TVData", "tvdata", "wex", "aiwex", "catpaw", "drpy", "guard", "cpython",
            "pan", "pg", "ok", "cfg", "config", "token", "cookie", "drive", "catvod", "box",
        )
        for (r in roots) {
            if (r == null || !r.isDirectory) continue
            addUniqueDir(dirs, r)
            for (sub in subs) {
                val s = File(r, sub)
                if (s.isDirectory) addUniqueDir(dirs, s)
            }
        }
        return dirs
    }

    @JvmStatic
    fun listSpiderPrefXmlFiles(ctx: Context): List<File> {
        val xmls = ArrayList<File>()
        try {
            val dataDir = ctx.filesDir?.parentFile ?: return xmls
            val spDir = File(dataDir, "shared_prefs")
            val files = if (spDir.isDirectory) spDir.listFiles() else null
            if (files != null) {
                for (f in files) {
                    if (f != null && f.isFile && f.name.endsWith(".xml")) {
                        if (!isExcludedAppPrefName(f.name)) {
                            xmls.add(f)
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return xmls
    }

    private fun mirrorToScriptSites(
        ctx: Context,
        config: Cms.Config?,
        vault: Map<String, String>,
    ) {
        if (config == null) return
        val sites = config.sites ?: return
        for (site in sites) {
            if (site == null || site.key.isNullOrEmpty() || !JsEngine.eligible(site)) continue
            val digest = sha256(site.key)
            updateScriptStorage(
                ctx.getSharedPreferences("js-source-$digest", Context.MODE_PRIVATE),
                '\n',
                vault,
                true,
            )
            updateScriptStorage(
                ctx.getSharedPreferences(
                    "wvjs-source-${digest.substring(0, 16)}",
                    Context.MODE_PRIVATE,
                ),
                ':',
                vault,
                true,
            )
        }
    }

    @JvmStatic
    fun updateScriptStorage(
        prefs: SharedPreferences,
        separator: Char,
        vault: Map<String, String>,
        addCanonical: Boolean,
    ) {
        val editor = prefs.edit()
        var changed = false
        for ((key, value) in prefs.all) {
            if (value !is String) continue
            val drive = scriptStorageDrive(key, separator) ?: continue
            if (!vault.containsKey(drive)) continue
            val replacement = vault[drive] ?: ""
            if (replacement.isEmpty()) {
                editor.remove(key)
            } else if (!isCredentialPointer(value.trim()) && replacement != value) {
                editor.putString(key, replacement)
            } else {
                continue
            }
            changed = true
        }
        if (addCanonical) {
            for ((drive, value) in vault) {
                val canonical = "$drive$separator${if (drive == "ali") "token" else "cookie"}"
                if (!prefs.contains(canonical)) {
                    editor.putString(canonical, value)
                    changed = true
                }
            }
        }
        if (changed) editor.apply()
    }

    private fun mirrorToExistingSpiderSharedPrefs(
        ctx: Context?,
        prefXmlFiles: List<File?>?,
        vault: Map<String, String>?,
    ) {
        if (ctx == null || prefXmlFiles == null || vault.isNullOrEmpty()) return
        for (xf in prefXmlFiles) {
            if (xf == null) continue
            val fileName = xf.name
            if (!fileName.endsWith(".xml") || isExcludedAppPrefName(fileName)) continue
            val prefName = fileName.substring(0, fileName.length - 4)
            try {
                val sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                val all = sp.all
                if (all.isNullOrEmpty()) continue
                val ed = sp.edit()
                var dirty = false
                for ((key, value) in all) {
                    if (value !is String) continue
                    val drive = driveForJsonOrPrefKey(key)
                    if (drive != null && isCredentialLikeKey(key)) {
                        val cred = vault[drive]
                        val existingVal = value.trim()
                        if (isValidCredentialForDrive(drive, cred)
                            && cred != null
                            && cred != existingVal
                            && !existingVal.startsWith("http://127.0.0.1")
                        ) {
                            ed.putString(key, cred)
                            dirty = true
                        }
                    }
                }
                if (dirty) ed.apply()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun confirmedRevisions(ctx: Context): MutableMap<String, Long> {
        val snapshot = ctx.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE).all
        val revisions = LinkedHashMap<String, Long>()
        for (drive in SUPPORTED_DRIVES) {
            val value = snapshot[KEY_TS_PREFIX + drive]
            revisions[drive] = if (value is Long) value else 0L
        }
        return revisions
    }

    private fun syncAllSources(
        ctx: Context?,
        config: Cms.Config?,
        confirmed: Map<String, Long>,
    ): SyncSummary {
        if (ctx == null) return SyncSummary(0)
        val app = ctx.applicationContext
        synchronized(SYNC_LOCK) {
            val prefs = app.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
            val harvestDirs = buildHarvestDirs(app)
            val spiderXmls = listSpiderPrefXmlFiles(app)
            val diskTimes = LinkedHashMap<String, Long>()
            val diskBest = harvestDirectorySet(harvestDirs, spiderXmls, diskTimes)
            val siteGrants = ArrayList<String>()
            val sites = config?.sites
            if (config != null && sites != null) {
                for (site in sites) {
                    if (site != null) siteGrants.add(grantKey(config, site))
                }
            }

            val vault = LinkedHashMap<String, String>()
            val revisions = LinkedHashMap<String, Long>()
            var changedDuringHarvest = false
            synchronized(VAULT_LOCK) {
                val edit = prefs.edit()
                for (drive in SUPPORTED_DRIVES) {
                    var stored = prefs.getString(KEY_CRED_PREFIX + drive, "") ?: ""
                    var revision = prefs.getLong(KEY_TS_PREFIX + drive, 0L)
                    val unchanged = confirmed[drive] == revision
                    val disk = diskBest[drive]
                    if (!unchanged) {
                        // This confirmation predates the replacement account. Its new owner
                        // must confirm sharing before we grant or copy that credential.
                        changedDuringHarvest = true
                        if (isValidCredentialForDrive(drive, disk) && disk != null) {
                            edit.putString(KEY_MIRROR_PREFIX + drive, sha256(disk))
                        }
                        continue
                    }
                    val diskTime = diskTimes[drive]
                    // A delayed worker or an older mirrored file cannot supersede an interactive
                    // save/clear.
                    if (diskTime != null
                        && diskTime > revision
                        && isValidCredentialForDrive(drive, disk)
                        && disk != null
                        && disk != stored
                        && sha256(disk) != (prefs.getString(KEY_MIRROR_PREFIX + drive, "") ?: "")
                    ) {
                        stored = disk
                        revision = nextRevision(prefs, drive)
                        edit.putString(KEY_CRED_PREFIX + drive, disk)
                            .putLong(KEY_TS_PREFIX + drive, revision)
                    }
                    if (isValidCredentialForDrive(drive, stored)) {
                        vault[drive] = stored.trim()
                        revisions[drive] = revision
                    }
                }
                edit.apply()
            }
            if (vault.isEmpty()) return SyncSummary(0, changedDuringHarvest)
            mirrorVaultToDirectories(
                vault,
                buildPrimaryTvDirs(app),
                buildSecondaryWriteDirs(app),
                harvestDirs,
            )
            mirrorToExistingSpiderSharedPrefs(app, spiderXmls, vault)
            mirrorToScriptSites(app, config, vault)
            mirrorToCatPawConfig(app.filesDir, vault)

            val fingerprints = JSONObject()
            synchronized(VAULT_LOCK) {
                val grants = prefs.edit()
                for ((drive, value) in vault) {
                    val fingerprint = sha256(value)
                    grants.putString(KEY_MIRROR_PREFIX + drive, fingerprint)
                    if (prefs.getLong(KEY_TS_PREFIX + drive, 0L) != revisions[drive]) continue
                    try {
                        fingerprints.put(drive, fingerprint)
                    } catch (invalid: Exception) {
                        throw IllegalStateException("无法保存同步授权", invalid)
                    }
                }
                for (site in siteGrants) {
                    var grant: JSONObject = try {
                        JSONObject(prefs.getString(site, "{}") ?: "{}")
                    } catch (_: Exception) {
                        JSONObject()
                    }
                    for (drive in SUPPORTED_DRIVES) {
                        val expected = if (revisions.containsKey(drive)) {
                            revisions[drive]
                        } else {
                            confirmed[drive]
                        }
                        if (prefs.getLong(KEY_TS_PREFIX + drive, 0L) != expected) continue
                        if (!fingerprints.has(drive)) {
                            grant.remove(drive)
                        } else {
                            try {
                                grant.put(drive, fingerprints.getString(drive))
                            } catch (invalid: Exception) {
                                throw IllegalStateException("无法保存同步授权", invalid)
                            }
                        }
                    }
                    grants.putString(site, grant.toString())
                }
                grants.apply()
            }
            return SyncSummary(
                fingerprints.length(),
                changedDuringHarvest || fingerprints.length() < vault.size,
            )
        }
    }

    @JvmStatic
    fun confirmSyncAllSources(a: MainActivity?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val confirmedConfig = a.config
        val center = AccountPanel.findConfigCenterSite(a)
        AppDialog.Builder(a)
            .setTitle("同步网盘登录到全部源？")
            .setMessage("每家网盘会选用一个已保存的登录，并可能覆盖其他片源原有的不同账号。如果你想保留各片源的账号，请取消。")
            .setNegativeButton("取消", null)
            .setPositiveButton("确认同步") { _, _ ->
                syncAllSourcesAsync(a, confirmedConfig, center)
            }
            .setDefaultFocusButton(DialogInterface.BUTTON_NEGATIVE)
            .show()
    }

    private fun syncAllSourcesAsync(
        a: MainActivity?,
        confirmedConfig: Cms.Config?,
        center: Cms.Site?,
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || a.worker == null) return
        // This is the positive button callback. Snapshot before queueing any work.
        val confirmed = confirmedRevisions(a)
        val remembered = ArrayList(AccountPanel.scopedPanLogins(a, center))
        try {
            a.worker.execute {
                try {
                    if (a.isFinishing || a.isDestroyed) {
                        return@execute
                    }
                    if (a.config !== confirmedConfig) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.toast("片源配置已切换，请重新确认同步")
                            }
                        }
                        return@execute
                    }
                    if (ProxyAddress.port <= 0 && confirmedConfig != null) {
                        try {
                            SourceController.ensureProxy(a, confirmedConfig)
                        } catch (_: Throwable) {
                        }
                    }
                    remembered.retainAll(AccountPanel.scopedPanLogins(a, center))
                    if (remembered.isNotEmpty() && center != null && confirmedConfig != null) {
                        // The user explicitly chose to sync this config. A different or
                        // fallback JAR cannot supply the older provider account record.
                        try {
                            val engine = a.engine(center)
                            if (a.config === confirmedConfig
                                && AccountPanel.findConfigCenterSite(a) === center
                                && AccountPanel.isVerifiedPanEngine(engine)
                            ) {
                                restoreLegacyPanLogins(a, remembered, confirmed)
                            }
                        } catch (_: Exception) {
                            // Other already-saved accounts can still be shared.
                        }
                    }
                    if (a.config !== confirmedConfig
                        || AccountPanel.findConfigCenterSite(a) !== center
                    ) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.toast("片源配置已切换，请重新确认同步")
                            }
                        }
                        return@execute
                    }
                    val summary = syncAllSources(a, confirmedConfig, confirmed)
                    val vault = readVaultMap(a)
                    remembered.removeAll(vault.keys)
                    for (drive in vault.keys) {
                        AccountPanel.promoteGlobalVaultLogin(a, drive)
                    }

                    val evictedCount = if (summary.driveCount > 0) {
                        SourceController.evictIdleVodEnginesForCookieSync(a)
                    } else {
                        0
                    }
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed) return@post
                        AccountPanel.notifyLiveRefreshIfShowing()
                        if (summary.accountChanged) {
                            a.toast("同步期间网盘登录已变化，请再次确认同步")
                        } else if (summary.driveCount <= 0) {
                            a.toast(
                                if (remembered.isEmpty()) {
                                    "没有可同步的网盘凭据，请在账号页扫码或填写凭据"
                                } else {
                                    "该线路显示已登录，但尚无可同步的凭据，请重新扫码或填写凭据"
                                },
                            )
                        } else {
                            a.toast(
                                "已同步 ${summary.driveCount} 个网盘登录，适配的线路将读取新凭据" +
                                    (if (remembered.isEmpty()) "" else "；部分账号未取得可同步凭据") +
                                    if (evictedCount > 0) "（已刷新 $evictedCount 个缓存引擎）" else "",
                            )
                        }
                    }
                } catch (err: Throwable) {
                    AppLog.w("NetdiskCookieSync", "Cross-source cookie sync failed", err)
                    a.ui.post {
                        if (!a.isFinishing && !a.isDestroyed) {
                            a.toast("同步失败：" + a.message(err))
                        }
                    }
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    private fun restoreLegacyPanLogins(
        a: MainActivity,
        scopedDrives: List<String>,
        confirmed: MutableMap<String, Long>,
    ) {
        val prefs = a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE)
        for (drive in scopedDrives) {
            var revision: Long
            synchronized(VAULT_LOCK) {
                if (isValidCredentialForDrive(drive, prefs.getString(KEY_CRED_PREFIX + drive, ""))) {
                    continue
                }
                revision = prefs.getLong(KEY_TS_PREFIX + drive, 0L)
                if (confirmed[drive] != revision) continue
            }
            val login: String
            synchronized(SYNC_LOCK) {
                // A purge clears the vault before removing its matching on-disk account.
                // Do not inspect the plugin record between those two steps.
                login = panQrCookie(drive)
            }
            if (login.isNotEmpty()) {
                val restored = storeLogin(a, prefs, drive, login, revision)
                // Admit only the exact write made by this confirmation, never a later save.
                if (restored >= 0L) confirmed[drive] = restored
            }
        }
    }

    private fun storeLogin(
        a: MainActivity,
        prefs: SharedPreferences,
        drive: String,
        value: String,
        ifEmptyAt: Long?,
    ): Long {
        val revision: Long
        synchronized(VAULT_LOCK) {
            val stored = prefs.getString(KEY_CRED_PREFIX + drive, "") ?: ""
            if (ifEmptyAt != null
                && (isValidCredentialForDrive(drive, stored)
                    || prefs.getLong(KEY_TS_PREFIX + drive, 0L) != ifEmptyAt)
            ) {
                return -1L
            }
            val edit = prefs.edit()
            if (value != stored) revokeDriveGrants(prefs, edit, drive)
            revision = nextRevision(prefs, drive)
            edit.putString(KEY_CRED_PREFIX + drive, value)
                .putLong(KEY_TS_PREFIX + drive, revision)
                .apply()
        }
        a.ui.post { AccountPanel.markDriveLoggedIn(a, drive, hasVaultCredential(a, drive)) }
        return revision
    }

    @JvmStatic
    fun saveDirectDriveCredential(a: MainActivity?, driveKey: String?, rawCred: String?): Boolean {
        if (a == null || driveKey == null) return false
        val drive = driveKey.trim().lowercase(Locale.ROOT)
        if (!SUPPORTED_DRIVES.contains(drive)) return false
        val login = normalizeCredentialValue(drive, rawCred)
        if (login.isEmpty()) return false
        return storeLogin(
            a,
            a.getSharedPreferences(VAULT_PREF_NAME, Context.MODE_PRIVATE),
            drive,
            login,
            null,
        ) >= 0L
    }

    @JvmStatic
    fun purgeDriveCredentialsEverywhere(
        a: MainActivity?,
        driveKey: String?,
        onDone: Runnable?,
    ) {
        NetdiskCookiePurgeAndCatPawSupport.purgeDriveCredentialsEverywhere(a, driveKey, onDone)
    }

    private fun deleteFileQuietly(f: File?) {
        NetdiskCookiePurgeAndCatPawSupport.deleteFileQuietly(f)
    }

    private fun ensureWritableDirectory(dir: File?): Boolean {
        return NetdiskCookiePurgeAndCatPawSupport.ensureWritableDirectory(dir)
    }

    private fun writeTextIfChanged(file: File?, content: String?): Boolean {
        return NetdiskCookiePurgeAndCatPawSupport.writeTextIfChanged(file, content)
    }

    @JvmStatic
    fun mirrorToCatPawConfig(filesDir: File?, vault: Map<String, String>?): Boolean {
        return NetdiskCookiePurgeAndCatPawSupport.mirrorToCatPawConfig(filesDir, vault)
    }

    private fun readTextFile(file: File, maxBytes: Int): String {
        return NetdiskCookiePurgeAndCatPawSupport.readTextFile(file, maxBytes)
    }

    private fun sha256(value: String): String {
        return NetdiskCookiePurgeAndCatPawSupport.sha256(value)
    }
}
