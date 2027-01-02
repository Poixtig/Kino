// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.os.SystemClock
import com.poixtig.kino.catpaw.CatPawHost
import com.poixtig.kino.core.KinoSiteHealthTracker
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URLEncoder

internal class CatPawEngine(
    activity: MainActivity?,
    private val config: Cms.Config?,
    private val site: Cms.Site?
) : SourceEngine {

    private val appContext: Context? = activity?.applicationContext
    private val host: CatPawHost = CatPawHost(requireNotNull(activity))
    private val api: String = site?.api.orEmpty()

    constructor(activity: MainActivity?, site: Cms.Site?) : this(activity, activity?.config, site)

    @Throws(Exception::class)
    private fun query(vararg pairs: String?): String {
        val address = StringBuilder(api)
        var i = 0
        while (i + 1 < pairs.size) {
            val k = pairs[i].orEmpty()
            val v = pairs[i + 1].orEmpty()
            address.append(if (address.indexOf("?") < 0) '?' else '&')
            address.append(URLEncoder.encode(k, "UTF-8"))
                .append('=')
                .append(URLEncoder.encode(v, "UTF-8"))
            i += 2
        }
        val siteKey = site?.key
        val readTimeoutMs = if (KinoSiteHealthTracker.isDegraded(siteKey)) 4_500 else 0
        val startedAt = SystemClock.elapsedRealtime()
        try {
            val out = host.read(
                address.toString(),
                object : CatPawHost.ConnectionObserver {
                    @Throws(IOException::class)
                    override fun opened(connection: HttpURLConnection) {
                        RequestScope.attach(connection)
                    }

                    override fun closed(connection: HttpURLConnection) {
                        RequestScope.detach(connection)
                    }
                },
                readTimeoutMs
            )
            KinoSiteHealthTracker.recordSuccess(siteKey, SystemClock.elapsedRealtime() - startedAt)
            return out
        } catch (err: Exception) {
            KinoSiteHealthTracker.recordFailure(siteKey, err.message)
            throw err
        }
    }

    @Throws(Exception::class)
    override fun home(): String = query()

    @Throws(Exception::class)
    override fun homeVideos(): String = query()

    @Throws(Exception::class)
    override fun category(id: String?, page: Int): String =
        query("ac", "detail", "t", id, "pg", page.toString())

    @Throws(Exception::class)
    override fun category(id: String?, page: Int, filters: Map<String, String>?): String =
        query(
            "ac",
            "detail",
            "t",
            id,
            "pg",
            page.toString(),
            "filter",
            "true",
            "ext",
            JSONObject(filters ?: emptyMap<String, String>()).toString()
        )

    @Throws(Exception::class)
    override fun detail(id: String?): String = query("ac", "detail", "ids", id)

    @Throws(Exception::class)
    override fun search(word: String?, page: Int): String =
        query("wd", word, "pg", page.toString())

    @Throws(Exception::class)
    override fun player(flag: String?, id: String?): String {
        try {
            val result = JSONObject(query("play", id, "flag", flag))
            resolveLocal(result)
            val url = result.optString("url", "").trim()
            if (url.isNotEmpty() || result.opt("url") is JSONArray) {
                return result.toString()
            }
            val recovered = tryDirectNetdiskFallback(flag, id)
            if (!recovered.isNullOrEmpty()) {
                return recovered
            }
            return result.toString()
        } catch (err: Exception) {
            val recovered = tryDirectNetdiskFallback(flag, id)
            if (!recovered.isNullOrEmpty()) {
                return recovered
            }
            val friendly = buildNetdiskPlayFailureMessage(flag, err)
            if (friendly != null) {
                throw IOException(friendly, err)
            }
            throw err
        }
    }

    private fun tryDirectNetdiskFallback(flag: String?, id: String?): String? {
        val ctx = appContext ?: return null
        val cfg = config ?: return null
        val s = site ?: return null
        val drive = TvCloudShareResolver.detectDriveFromLineName(flag)
        if (drive != "quark" && drive != "uc") return null
        val approved = NetdiskCookieSync.approvedCredentials(ctx, cfg, s)
        return try {
            when {
                drive == "quark" && approved.containsKey("quark") -> {
                    val spec = TvCloudShareResolver.parseQuarkShareSpec(id)
                    if (spec != null) {
                        TvCloudShareResolver.resolveQuarkSharePlayerJson(
                            ctx, cfg, s, spec, approved["quark"], flag
                        )
                    } else null
                }
                drive == "uc" && approved.containsKey("uc") -> {
                    TvCloudShareResolver.resolveUcSharePlayerJson(
                        ctx, cfg, s, id, approved["uc"], approved["uc_tv"]
                    )
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildNetdiskPlayFailureMessage(flag: String?, err: Exception?): String? {
        val msg = err?.message.orEmpty()
        if (!msg.contains("HTTP 500") && !msg.contains("HTTP 401") && !msg.contains("HTTP 403")) {
            return null
        }
        val drive = TvCloudShareResolver.detectDriveFromLineName(flag)
        if (drive.isEmpty()) return null
        val label = driveLabelForMessage(drive)
        val ctx = appContext
        if (ctx != null) {
            val approved = if (config != null && site != null) {
                NetdiskCookieSync.approvedCredentials(ctx, config, site)
            } else {
                emptyMap()
            }
            if (!approved.containsKey(drive)) {
                return if (NetdiskCookieSync.hasVaultCredential(ctx, drive)) {
                    "该网盘（$label）尚未同步到此片源，请在「网盘」页点击「同步到全部源」"
                } else {
                    "该网盘（$label）未登录到全源凭据库，请在「网盘」页扫码并点击「同步到全部源」"
                }
            }
        }
        return "该网盘（$label）线路解析失败（可能分享链接已失效或凭据已过期），请切换其他线路或重新扫码"
    }

    @Throws(Exception::class)
    private fun resolveLocal(value: Any?): Any? {
        if (value is String && value.startsWith("catpaw://")) {
            return host.resolve(value)
        }
        if (value is JSONObject) {
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                value.put(key, resolveLocal(value.opt(key)))
            }
        } else if (value is JSONArray) {
            for (i in 0 until value.length()) {
                value.put(i, resolveLocal(value.opt(i)))
            }
        }
        return value
    }

    @Throws(Exception::class)
    override fun action(action: String?): String = query("ac", "action", "action", action ?: "")

    override fun requiresExternalRuntime(): Boolean = false

    companion object {
        @JvmStatic
        fun eligible(site: Cms.Site?): Boolean =
            site?.api?.startsWith("catpaw://") == true

        @JvmStatic
        fun driveLabelForMessage(drive: String?): String = when (drive) {
            "quark" -> "夸克网盘"
            "uc" -> "UC网盘"
            "baidu" -> "百度网盘"
            "ali" -> "阿里云盘"
            "115" -> "115网盘"
            "189" -> "天翼云盘"
            "139" -> "移动云盘"
            "123" -> "123云盘"
            "thunder" -> "迅雷云盘"
            "pikpak" -> "PikPak"
            else -> ""
        }
    }
}
