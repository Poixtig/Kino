// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.os.Environment
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Extracted drive credential purge, CatPaw mirror, and atomic file I/O helpers. */
object NetdiskCookiePurgeAndCatPawSupport {

    @JvmStatic
    fun purgeDriveCredentialsEverywhere(
        a: MainActivity?,
        driveKey: String?,
        onDone: Runnable?,
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || driveKey == null || driveKey.trim().isEmpty()) return
        val dk = driveKey.trim().lowercase(Locale.ROOT)
        val worker = a.worker ?: return
        worker.execute {
            try {
                val app = a.applicationContext
                synchronized(NetdiskCookieSync.SYNC_LOCK) {
                    val outgoing = NetdiskCookieSync.clearDriveFromVault(app, dk)
                    clearMatchingPanCache(dk, outgoing)
                    clearDriveFromCatPawConfig(app.filesDir, dk)
                    val allDirs = ArrayList<File>()
                    for (d in NetdiskCookieSync.buildPrimaryTvDirs(app)) {
                        NetdiskCookieSync.addUniqueDir(allDirs, d)
                    }
                    for (d in NetdiskCookieSync.buildSecondaryWriteDirs(app)) {
                        NetdiskCookieSync.addUniqueDir(allDirs, d)
                    }
                    for (d in NetdiskCookieSync.buildHarvestDirs(app)) {
                        NetdiskCookieSync.addUniqueDir(allDirs, d)
                    }

                    val exact = NetdiskCookieSync.exactFilesForDrive(dk)
                    val targets = NetdiskCookieSync.writeTargetsForDrive(dk)
                    val pgName = NetdiskCookieSync.allPgCacheFileForDrive(dk)
                    val removing = mapOf(dk to "")

                    for (dir in allDirs) {
                        if (!dir.isDirectory) continue
                        for (n in exact) {
                            deleteFileQuietly(File(dir, n))
                        }
                        for (n in targets) {
                            deleteFileQuietly(File(dir, n))
                        }
                        if (pgName != null) {
                            deleteFileQuietly(File(dir, pgName))
                        }
                        for (jName in NetdiskCookieSync.UNIFIED_JSON_NAMES) {
                            NetdiskCookieSync.mergeVaultIntoJsonFile(File(dir, jName), removing, false)
                        }
                    }

                    clearDriveKeysFromSpiderPrefs(app, dk)
                    clearDriveKeysFromScriptPrefs(app, a.config, dk)
                }
                SourceController.evictIdleVodEnginesForCookieSync(a)
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    val replaced = NetdiskCookieSync.hasVaultCredential(a, dk)
                    AccountPanel.markDriveLoggedIn(a, dk, replaced)
                    a.toast(if (replaced) "已清除旧登录，已保留新保存的账号" else "已清除该网盘登录凭据")
                    onDone?.run()
                }
            } catch (err: Exception) {
                AppLog.w("NetdiskCookieSync", "Purge drive credential failed: $dk", err)
            }
        }
    }

    private fun clearMatchingPanCache(drive: String, outgoing: String?) {
        if (outgoing.isNullOrEmpty()) return
        val name = when (drive) {
            "quark", "uc", "baidu" -> drive
            "189" -> "tianyi"
            "123" -> "p123"
            "thunder" -> "xunlei"
            else -> return
        }
        val file = File(File(Environment.getExternalStorageDirectory(), "DuoDuo"), ".$name")
        try {
            val record = JSONObject(readTextFile(file, 64 * 1024))
            val user = if ("189" == drive) record else record.getJSONObject("user")
            if (outgoing == user.optString("cookie")) {
                deleteFileQuietly(file)
            } else if (outgoing.startsWith("{")) {
                val login = JSONObject(outgoing)
                val userName = user.optString("username")
                val userPass = user.optString("password")
                if (userName.isNotEmpty()
                    && userName == login.optString("username")
                    && userPass.isNotEmpty()
                    && userPass == login.optString("password")
                ) {
                    deleteFileQuietly(file)
                }
            } else if ("baidu" == drive && user.optJSONObject("cookies") != null) {
                val bduss = user.getJSONObject("cookies").optString("BDUSS")
                if (bduss.isNotEmpty()) {
                    for (part in outgoing.split(';')) {
                        if (part.trim() == "BDUSS=$bduss") {
                            deleteFileQuietly(file)
                            break
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Other plugin versions may own a different account record at this path.
        }
    }

    @JvmStatic
    fun deleteFileQuietly(f: File?) {
        if (f == null || !f.isFile) return
        try {
            f.delete()
        } catch (_: RuntimeException) {
        }
    }

    private fun clearDriveKeysFromSpiderPrefs(ctx: Context, driveKey: String) {
        for (xf in NetdiskCookieSync.listSpiderPrefXmlFiles(ctx)) {
            val name = xf.name
            if (!name.endsWith(".xml") || NetdiskCookieSync.isExcludedAppPrefName(name)) continue
            val prefName = name.substring(0, name.length - 4)
            try {
                val sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                val all = sp.all
                if (all.isNullOrEmpty()) continue
                val ed = sp.edit()
                var dirty = false
                for ((k, v) in all) {
                    if (v !is String) continue
                    if (driveKey == NetdiskCookieSync.driveForJsonOrPrefKey(k)
                        && NetdiskCookieSync.isCredentialLikeKey(k)
                    ) {
                        ed.remove(k)
                        dirty = true
                    }
                }
                if (dirty) ed.apply()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun clearDriveKeysFromScriptPrefs(
        ctx: Context,
        config: Cms.Config?,
        drive: String,
    ) {
        if (config == null) return
        val sites = config.sites ?: return
        val removal = mapOf(drive to "")
        for (site in sites) {
            if (site == null || site.key.isNullOrEmpty() || !JsEngine.eligible(site)) continue
            val digest = sha256(site.key)
            NetdiskCookieSync.updateScriptStorage(
                ctx.getSharedPreferences("js-source-$digest", Context.MODE_PRIVATE),
                '\n',
                removal,
                false,
            )
            NetdiskCookieSync.updateScriptStorage(
                ctx.getSharedPreferences(
                    "wvjs-source-${digest.substring(0, 16)}",
                    Context.MODE_PRIVATE,
                ),
                ':',
                removal,
                false,
            )
        }
    }

    @JvmStatic
    fun ensureWritableDirectory(dir: File?): Boolean {
        if (dir == null) return false
        return try {
            if (!dir.exists() && !dir.mkdirs()) return false
            dir.isDirectory && dir.canWrite()
        } catch (_: RuntimeException) {
            false
        }
    }

    @JvmStatic
    fun writeTextIfChanged(file: File?, content: String?): Boolean {
        if (file == null || content == null) return false
        return try {
            if (file.isFile && file.length() > 0 && file.length() < 512 * 1024) {
                val existing = readTextFile(file, 512 * 1024)
                if (content == existing || content.trim() == existing.trim()) {
                    return false
                }
            }
            val parent = file.parentFile
            if (parent != null && !parent.exists()) parent.mkdirs()
            val payload = content.toByteArray(StandardCharsets.UTF_8)
            val tmp = File(parent ?: file.parentFile, file.name + ".tmp")
            var renamed = false
            try {
                FileOutputStream(tmp, false).use { out ->
                    out.write(payload)
                    out.flush()
                    renamed = tmp.renameTo(file)
                }
            } catch (_: IOException) {
                deleteFileQuietly(tmp)
            } catch (_: RuntimeException) {
                deleteFileQuietly(tmp)
            }
            if (!renamed) {
                deleteFileQuietly(tmp)
                FileOutputStream(file, false).use { out ->
                    out.write(payload)
                    out.flush()
                }
            }
            true
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    @JvmStatic
    fun mirrorToCatPawConfig(filesDir: File?, vault: Map<String, String>?): Boolean {
        if (filesDir == null || vault.isNullOrEmpty()) return false
        return try {
            val catpawDir = File(filesDir, "catpaw")
            if (!catpawDir.isDirectory && !catpawDir.mkdirs()) return false
            val cfgFile = File(catpawDir, "wexfnwconfig.json")
            var root = JSONObject()
            if (cfgFile.isFile) {
                try {
                    val existing = readTextFile(cfgFile, 256 * 1024)
                    if (existing.trim().isNotEmpty()) {
                        root = JSONObject(existing)
                    }
                } catch (_: Exception) {
                    root = JSONObject()
                }
            }
            var pan = root.optJSONObject("pan")
            if (pan == null) {
                pan = JSONObject()
                root.put("pan", pan)
            }
            var changed = false
            for ((dk, rawVal) in vault) {
                val clean = rawVal.trim()
                if (dk.isEmpty() || clean.isEmpty()) continue
                var driveObj = pan.optJSONObject(dk)
                if (driveObj == null) {
                    driveObj = JSONObject()
                    pan.put(dk, driveObj)
                }
                if (clean != driveObj.optString("cookie", "")) {
                    driveObj.put("cookie", clean)
                    changed = true
                }
                when (dk) {
                    "quark" -> {
                        root.put("quarkCookie", clean)
                        root.put("quark_cookie", clean)
                    }
                    "uc" -> {
                        root.put("ucCookie", clean)
                        root.put("uc_cookie", clean)
                    }
                    "uc_tv" -> {
                        root.put("ucTvToken", clean)
                        root.put("uc_tv_token", clean)
                    }
                    "baidu" -> {
                        root.put("baiduCookie", clean)
                        root.put("baidu_cookie", clean)
                    }
                    "ali" -> {
                        root.put("aliToken", clean)
                        root.put("ali_token", clean)
                    }
                }
            }
            if (!changed && cfgFile.isFile) return false
            writeTextIfChanged(cfgFile, root.toString(2))
        } catch (_: Exception) {
            false
        }
    }

    private fun clearDriveFromCatPawConfig(filesDir: File?, driveKey: String?) {
        if (filesDir == null || driveKey.isNullOrBlank()) return
        try {
            val cfgFile = File(File(filesDir, "catpaw"), "wexfnwconfig.json")
            if (!cfgFile.isFile) return
            val existing = readTextFile(cfgFile, 256 * 1024)
            if (existing.trim().isEmpty()) return
            val root = JSONObject(existing)
            val dk = driveKey.trim().lowercase(Locale.ROOT)
            val pan = root.optJSONObject("pan")
            pan?.remove(dk)
            when (dk) {
                "quark" -> {
                    root.remove("quarkCookie")
                    root.remove("quark_cookie")
                }
                "uc" -> {
                    root.remove("ucCookie")
                    root.remove("uc_cookie")
                }
                "uc_tv" -> {
                    root.remove("ucTvToken")
                    root.remove("uc_tv_token")
                }
                "baidu" -> {
                    root.remove("baiduCookie")
                    root.remove("baidu_cookie")
                }
                "ali" -> {
                    root.remove("aliToken")
                    root.remove("ali_token")
                }
            }
            writeTextIfChanged(cfgFile, root.toString(2))
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun readTextFile(file: File, maxBytes: Int): String {
        return try {
            FileInputStream(file).use { input ->
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                var remaining = maxBytes
                while (remaining > 0) {
                    val n = input.read(buf, 0, minOf(buf.size, remaining))
                    if (n < 0) break
                    baos.write(buf, 0, n)
                    remaining -= n
                }
                String(baos.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (_: IOException) {
            ""
        } catch (_: RuntimeException) {
            ""
        }
    }

    @JvmStatic
    fun sha256(value: String): String {
        return try {
            val bytes = MessageDigest.getInstance("SHA-256")
                .digest(value.toByteArray(StandardCharsets.UTF_8))
            val s = StringBuilder(bytes.size * 2)
            for (b in bytes) {
                s.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
            }
            s.toString()
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }
    }
}
