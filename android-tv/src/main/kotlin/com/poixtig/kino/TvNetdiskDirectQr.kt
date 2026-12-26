// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoHttpClient
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min
import okhttp3.Call
import org.json.JSONObject

/**
 * Direct QR-code sign-in client for Android TV supporting Quark, UC Web, Baidu Netdisk, and Aliyun Drive.
 */
class TvNetdiskDirectQr @JvmOverloads constructor(endpoints: Endpoints? = null) {
    enum class PollState {
        WAITING,
        SCANNED,
        CONFIRMED,
        EXPIRED,
        ERROR,
    }

    class Endpoints {
        @JvmField var quarkUopBase: String = "https://uop.quark.cn"
        @JvmField var quarkSuBase: String = "https://su.quark.cn"
        @JvmField var quarkPanBase: String = "https://pan.quark.cn"
        @JvmField var quarkDriveBase: String = "https://drive-pc.quark.cn"

        @JvmField var ucOpenBase: String = "https://api.open.uc.cn"
        @JvmField var ucSuBase: String = "https://su.uc.cn"
        @JvmField var ucDriveBase: String = "https://drive.uc.cn"
        @JvmField var warmUcPcCookie: Boolean = true

        @JvmField var baiduPassportBase: String = "https://passport.baidu.com"
        @JvmField var baiduWappassBase: String = "https://wappass.baidu.com"
        @JvmField var baiduPanBase: String = "https://pan.baidu.com"

        @JvmField var aliPassportBase: String = "https://passport.aliyundrive.com"
    }

    class QrSession(driveKey: String?, qrUrl: String?, token: String?, extra: String?) {
        @JvmField val driveKey: String = driveKey?.trim()?.lowercase(Locale.ROOT) ?: ""
        @JvmField val qrUrl: String = qrUrl?.trim() ?: ""
        @JvmField val token: String = token?.trim() ?: ""
        @JvmField val extra: String = extra?.trim() ?: ""
        @JvmField val cookies: MutableMap<String, String> = ConcurrentHashMap()
        @JvmField val cachedTicket: AtomicReference<String> = AtomicReference("")
        @JvmField val aborted: AtomicBoolean = AtomicBoolean(false)
        @JvmField val activeCall: AtomicReference<Call?> = AtomicReference(null)

        fun abort() {
            aborted.set(true)
            val inflight = activeCall.getAndSet(null)
            if (inflight != null) {
                try {
                    inflight.cancel()
                } catch (_: Throwable) {
                }
            }
        }
    }

    class PollResult(
        @JvmField val state: PollState,
        credential: String?,
        quarkMobileTicket: String?,
        message: String?,
    ) {
        @JvmField val credential: String = credential?.trim() ?: ""
        @JvmField val quarkMobileTicket: String = quarkMobileTicket?.trim() ?: ""
        @JvmField val message: String = message ?: ""
    }

    class HttpResult(@JvmField val code: Int, body: String?) {
        @JvmField val body: String = body ?: ""
    }

    private val cfg: Endpoints = endpoints ?: Endpoints()

    @Throws(IOException::class)
    fun startSession(driveKey: String?): QrSession {
        val key = driveKey?.trim()?.lowercase(Locale.ROOT) ?: throw IOException("网盘类型为空")
        return when (key) {
            "quark" -> beginQuarkQr()
            "uc" -> beginUcQr()
            "baidu" -> beginBaiduQr()
            "ali" -> beginAliQr()
            else -> throw IOException("不支持内置扫码的网盘：$driveKey")
        }
    }

    fun pollSession(session: QrSession?): PollResult {
        if (session == null || session.aborted.get()) {
            return PollResult(PollState.ERROR, "", "", "扫码会话已取消")
        }
        return try {
            when (session.driveKey) {
                "quark" -> pollQuarkQr(session)
                "uc" -> pollUcQr(session)
                "baidu" -> pollBaiduQr(session)
                "ali" -> pollAliQr(session)
                else -> PollResult(PollState.ERROR, "", "", "不支持的网盘类型")
            }
        } catch (_: IOException) {
            if (session.aborted.get()) {
                PollResult(PollState.ERROR, "", "", "扫码已取消")
            } else {
                PollResult(PollState.WAITING, "", "", "网络波动，继续等待确认…")
            }
        } catch (err: Throwable) {
            PollResult(PollState.ERROR, "", "", err.javaClass.simpleName)
        }
    }

    // ---- Quark ----

    @Throws(IOException::class)
    private fun beginQuarkQr(): QrSession {
        val ts = System.currentTimeMillis()
        val url = "${cfg.quarkUopBase}/cas/ajax/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id=$ts"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Origin" to cfg.quarkPanBase,
            "Referer" to "${cfg.quarkPanBase}/",
            "Cache-Control" to "no-cache",
        )
        val json = parseJson(httpGet(url, headers, 12_000, null, null).body)
        val status = json.optInt("status", -1)
        if (status != 2000000) {
            throw IOException("获取夸克登录二维码失败（status=$status）")
        }
        val token = json.optJSONObject("data")?.optJSONObject("members")?.optString("token", "")?.trim() ?: ""
        if (token.isEmpty()) throw IOException("夸克二维码 token 为空")
        val qrUrl =
            "${cfg.quarkSuBase}/4_eMHBJ?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token=" +
                urlEncode(token) +
                "&client_id=532&ssb=weblogin&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400"
        return QrSession("quark", qrUrl, token, "")
    }

    @Throws(IOException::class)
    private fun pollQuarkQr(session: QrSession): PollResult {
        var ticket = session.cachedTicket.get()
        if (ticket.isNullOrEmpty()) {
            val ts = System.currentTimeMillis()
            val url =
                "${cfg.quarkUopBase}/cas/ajax/getServiceTicketByQrcodeToken?client_id=532&v=1.2" +
                    "&token=${urlEncode(session.token)}&request_id=$ts"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Origin" to cfg.quarkPanBase,
                "Referer" to "${cfg.quarkPanBase}/",
            )
            val json = parseJson(httpGet(url, headers, 12_000, null, session).body)
            when (json.optInt("status", -1)) {
                50004001 -> return PollResult(PollState.WAITING, "", "", "夸克 App 扫码 · 支持全源同步")
                50004002 -> return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
                2000000 -> Unit
                else -> return PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…")
            }
            ticket = json.optJSONObject("data")?.optJSONObject("members")?.optString("service_ticket", "")?.trim() ?: ""
            if (ticket.isEmpty()) {
                return PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…")
            }
            session.cachedTicket.set(ticket)
        }
        val pair = exchangeQuarkServiceTicket(ticket, session)
        if (pair == null || pair.size < 2 || !hasUsableQuarkOrUcCookie(pair[0])) {
            return PollResult(PollState.ERROR, "", "", "夸克未返回有效 Cookie，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, pair[0], pair[1], "夸克网盘登录成功")
    }

    @Throws(IOException::class)
    fun exchangeQuarkServiceTicket(st: String?, session: QrSession?): Array<String>? {
        val ticket = st?.trim() ?: return null
        if (ticket.isEmpty()) return null
        val jar: MutableMap<String, String> = session?.cookies ?: ConcurrentHashMap()
        val baseHeaders = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${cfg.quarkPanBase}/",
        )
        runIgnoringNonAbortIo(session) {
            httpGet("${cfg.quarkPanBase}/account/info?st=${urlEncode(ticket)}&lw=scan", baseHeaders, 15_000, jar, session)
        }

        var mobileTicket = ""
        for (client in arrayOf("h5", "pc")) {
            runIgnoringNonAbortIo(session) {
                val reqHeaders = LinkedHashMap(baseHeaders)
                val ck = formatCookieMap(jar)
                if (ck.isNotEmpty()) reqHeaders["Cookie"] = ck
                val res = httpGet(
                    "${cfg.quarkPanBase}/account/mobileinfo?pr=ucpro&fr=$client&st=${urlEncode(ticket)}",
                    reqHeaders,
                    8_000,
                    jar,
                    session,
                )
                val data = parseJsonSafe(res.body)?.optJSONObject("data")
                if (data != null) {
                    val pus = data.optString("__pus", "").trim()
                    if (pus.isNotEmpty()) jar["__pus"] = pus
                    val candidateTk = data.optString("serviceTicket", "").trim()
                    if (mobileTicket.isEmpty() && TvFtyQuarkSession.validQuarkServiceTicket(candidateTk)) {
                        mobileTicket = candidateTk
                    }
                }
            }
            if (mobileTicket.isNotEmpty() && hasCookie(jar, "__pus")) break
        }

        var cookieHeader = formatCookieMap(jar)
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) {
            val fallbacks = arrayOf(
                "${cfg.quarkPanBase}/account/info?fr=pc&platform=pc&st=${urlEncode(ticket)}",
                "${cfg.quarkDriveBase}/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true&st=${urlEncode(ticket)}",
            )
            for (fallbackUrl in fallbacks) {
                runIgnoringNonAbortIo(session) {
                    httpGet(fallbackUrl, baseHeaders, 10_000, jar, session)
                    cookieHeader = formatCookieMap(jar)
                }
                if (hasUsableQuarkOrUcCookie(cookieHeader)) break
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) return null

        try {
            val warmHeaders = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${cfg.quarkPanBase}/",
                "Cookie" to cookieHeader,
            )
            httpGet(
                "${cfg.quarkDriveBase}/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
                warmHeaders,
                10_000,
                jar,
                session,
            )
            val warmed = formatCookieMap(jar)
            if (hasUsableQuarkOrUcCookie(warmed)) cookieHeader = warmed
        } catch (_: IOException) {
        }

        if (mobileTicket.isEmpty() && TvFtyQuarkSession.validQuarkServiceTicket(ticket)) {
            mobileTicket = ticket
        }
        return arrayOf(cookieHeader, mobileTicket)
    }

    // ---- UC Web ----

    @Throws(IOException::class)
    private fun beginUcQr(): QrSession {
        val ts = System.currentTimeMillis()
        val url = "${cfg.ucOpenBase}/cas/ajax/getTokenForQrcodeLogin?client_id=381&v=1.2&request_id=$ts"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Origin" to cfg.ucDriveBase,
            "Referer" to "${cfg.ucDriveBase}/",
        )
        val json = parseJson(httpGet(url, headers, 12_000, null, null).body)
        val status = json.optInt("status", -1)
        if (status != 2000000) {
            throw IOException("获取 UC 网盘二维码失败（status=$status）")
        }
        val token = json.optJSONObject("data")?.optJSONObject("members")?.optString("token", "")?.trim() ?: ""
        if (token.isEmpty()) throw IOException("UC 二维码 token 为空")
        val qrUrl =
            "${cfg.ucSuBase}/1_n0ZCv?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token=" +
                urlEncode(token) +
                "&client_id=381&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix"
        return QrSession("uc", qrUrl, token, "")
    }

    @Throws(IOException::class)
    private fun pollUcQr(session: QrSession): PollResult {
        var ticket = session.cachedTicket.get()
        if (ticket.isNullOrEmpty()) {
            val ts = System.currentTimeMillis()
            val url =
                "${cfg.ucOpenBase}/cas/ajax/getServiceTicketByQrcodeToken?client_id=381&v=1.2" +
                    "&token=${urlEncode(session.token)}&request_id=$ts"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Origin" to cfg.ucDriveBase,
                "Referer" to "${cfg.ucDriveBase}/",
            )
            val json = parseJson(httpGet(url, headers, 12_000, null, session).body)
            when (json.optInt("status", -1)) {
                50004001 -> return PollResult(PollState.WAITING, "", "", "UC App 扫码① · 网页分享凭据")
                50004002 -> return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
                2000000 -> Unit
                else -> return PollResult(PollState.WAITING, "", "", "等待 UC App 确认…")
            }
            ticket = json.optJSONObject("data")?.optJSONObject("members")?.optString("service_ticket", "")?.trim() ?: ""
            if (ticket.isEmpty()) {
                return PollResult(PollState.WAITING, "", "", "等待 UC App 确认…")
            }
            session.cachedTicket.set(ticket)
        }
        val cookie = exchangeUcServiceTicket(ticket, session)
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            return PollResult(PollState.ERROR, "", "", "UC 登录未返回有效 Cookie，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, cookie, "", "UC 网盘登录成功")
    }

    @Throws(IOException::class)
    fun exchangeUcServiceTicket(st: String?, session: QrSession?): String {
        val ticket = st?.trim() ?: return ""
        if (ticket.isEmpty()) return ""
        val jar: MutableMap<String, String> = session?.cookies ?: ConcurrentHashMap()
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${cfg.ucDriveBase}/",
        )
        val res = httpGet(
            "${cfg.ucDriveBase}/account/mobileinfo?pr=UCBrowser&fr=h5&st=${urlEncode(ticket)}",
            headers,
            15_000,
            jar,
            session,
        )
        val pus = parseJsonSafe(res.body)?.optJSONObject("data")?.optString("__pus", "")?.trim() ?: ""
        if (pus.isNotEmpty()) jar["__pus"] = pus

        var cookie = formatCookieMap(jar)
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            try {
                httpGet("${cfg.ucDriveBase}/account/info?st=${urlEncode(ticket)}&lw=scan", headers, 10_000, jar, session)
                cookie = formatCookieMap(jar)
            } catch (_: IOException) {
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookie)) return ""
        if (cfg.warmUcPcCookie) {
            try {
                val warmed = refreshedUcCookie(cookie)
                if (hasUsableQuarkOrUcCookie(warmed)) cookie = warmed
            } catch (_: Throwable) {
            }
        }
        return cookie
    }

    // ---- Baidu ----

    @Throws(IOException::class)
    private fun beginBaiduQr(): QrSession {
        val ts = System.currentTimeMillis()
        val gid = UUID.randomUUID().toString().uppercase(Locale.ROOT)
        val callback = "tangram_guid_$ts"
        val url =
            "${cfg.baiduPassportBase}/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid=${urlEncode(gid)}" +
                "&callback=$callback&apiver=v3&tt=$ts&tpl=netdisk&logPage=traceId:pc_loginv5_$ts,logPage:loginv5&_=$ts"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${cfg.baiduPanBase}/",
        )
        val tempJar = ConcurrentHashMap<String, String>()
        val json = parseJsonpOrJson(httpGet(url, headers, 12_000, tempJar, null).body)
        val sign = json.optString("sign", "").trim()
        if (sign.isEmpty()) throw IOException("获取百度网盘二维码失败")
        val serverSec = json.optLong("time", ts / 1000L)
        val qrUrl =
            "${cfg.baiduWappassBase}/wp/?qrlogin&t=$serverSec&error=0&sign=${urlEncode(sign)}" +
                "&cmd=login&lp=pc&adapter=3&qrloginfrom=pc"
        val session = QrSession("baidu", qrUrl, sign, gid)
        session.cookies.putAll(tempJar)
        return session
    }

    @Throws(IOException::class)
    private fun pollBaiduQr(session: QrSession): PollResult {
        var ticket = session.cachedTicket.get()
        if (ticket.isNullOrEmpty()) {
            val ts = System.currentTimeMillis()
            val callback = "tangram_guid_$ts"
            val url =
                "${cfg.baiduPassportBase}/channel/unicast?channel_id=${urlEncode(session.token)}" +
                    "&gid=${urlEncode(session.extra)}&tpl=netdisk&_sdkFrom=1&callback=$callback&apiver=v3&tt=$ts&_=$ts"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${cfg.baiduPanBase}/",
            )
            if (session.cookies.isNotEmpty()) headers["Cookie"] = formatCookieMap(session.cookies)
            val json = parseJsonpOrJson(httpGet(url, headers, 38_000, session.cookies, session).body)
            val errno = json.optInt("errno", -1)
            if (errno == 1) return PollResult(PollState.WAITING, "", "", "百度网盘 App 扫码 · 支持全源同步")
            if (errno != 0) return PollResult(PollState.WAITING, "", "", "等待百度网盘确认…")

            val rawChannelV = json.optString("channel_v", "").trim()
            val channelObj = if (rawChannelV.startsWith("{")) parseJsonSafe(rawChannelV) else json.optJSONObject("channel_v")
            if (channelObj == null) return PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…")

            when (channelObj.optInt("status", -1)) {
                1 -> return PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录")
                2 -> return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
                0 -> Unit
                else -> return PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…")
            }
            ticket = channelObj.optString("v", "").trim()
            if (ticket.isEmpty()) return PollResult(PollState.WAITING, "", "", "等待确认…")
            session.cachedTicket.set(ticket)
        }

        val ts = System.currentTimeMillis()
        val exchangeUrl =
            "${cfg.baiduPassportBase}/v3/login/main/qrbdusslogin?v=$ts&bduss=${urlEncode(ticket)}" +
                "&u=${urlEncode("${cfg.baiduPanBase}/disk/home")}&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3&tt=$ts"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${cfg.baiduPanBase}/",
        )
        if (session.cookies.isNotEmpty()) headers["Cookie"] = formatCookieMap(session.cookies)

        val exJson = parseJsonpOrJson(httpGet(exchangeUrl, headers, 15_000, session.cookies, session).body)
        val sessionObj = exJson.optJSONObject("data")?.optJSONObject("session")
        if (sessionObj != null) {
            putNonEmpty(session.cookies, "BDUSS", sessionObj.optString("bduss", ""))
            putNonEmpty(session.cookies, "STOKEN", sessionObj.optString("stoken", ""))
            putNonEmpty(session.cookies, "PTOKEN", sessionObj.optString("ptoken", ""))
        }
        try {
            val panHeaders = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${cfg.baiduPanBase}/",
                "Cookie" to formatCookieMap(session.cookies),
            )
            httpGet("${cfg.baiduPanBase}/disk/home", panHeaders, 10_000, session.cookies, session)
        } catch (_: IOException) {
        }
        val finalBduss = cookieIgnoreCase(session.cookies, "BDUSS")
        if (finalBduss.isEmpty() || finalBduss == ticket) {
            return PollResult(PollState.ERROR, "", "", "百度凭据交换失败，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, formatCookieMap(session.cookies), "", "百度网盘登录成功")
    }

    // ---- Aliyun Drive ----

    @Throws(IOException::class)
    private fun beginAliQr(): QrSession {
        val ts = System.currentTimeMillis()
        val url =
            "${cfg.aliPassportBase}/newlogin/qrcode/generate.do?appName=aliyun_drive&fromSite=52" +
                "&appEntrance=web&_csrf_token=&isMobile=false&lang=zh_CN&returnUrl=&hsbegin=$ts"
        val json = parseJson(httpGet(url, linkedMapOf("User-Agent" to DESKTOP_UA), 12_000, null, null).body)
        val data = json.optJSONObject("content")?.optJSONObject("data") ?: throw IOException("获取阿里云盘二维码失败")
        val content = data.optString("codeContent", "").trim()
        val ck = data.optString("ck", "").trim()
        val t = data.opt("t").toString()
        if (content.isEmpty() || ck.isEmpty()) throw IOException("阿里云盘二维码数据不完整")
        return QrSession("ali", content, ck, t)
    }

    @Throws(IOException::class)
    private fun pollAliQr(session: QrSession): PollResult {
        val url = "${cfg.aliPassportBase}/newlogin/qrcode/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3"
        val body =
            "ck=${urlEncode(session.token)}&t=${urlEncode(session.extra)}" +
                "&appName=aliyun_drive&appEntrance=web&fromSite=52&isMobile=false&lang=zh_CN"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8",
        )
        val json = parseJson(httpPostForm(url, headers, body, 12_000, session).body)
        val data = json.optJSONObject("content")?.optJSONObject("data")
            ?: return PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步")
        return when (data.optString("qrCodeStatus", "").trim().uppercase(Locale.ROOT)) {
            "", "NEW" -> PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步")
            "SCANED" -> PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录")
            "EXPIRED", "CANCELED" -> PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
            "CONFIRMED" -> {
                val refreshToken = parseAliRefreshTokenFromBizExt(data.optString("bizExt", "").trim())
                if (refreshToken.isEmpty()) {
                    PollResult(PollState.ERROR, "", "", "阿里云盘未返回有效 refreshToken")
                } else {
                    PollResult(PollState.CONFIRMED, refreshToken, "", "阿里云盘登录成功")
                }
            }
            else -> PollResult(PollState.WAITING, "", "", "等待手机端确认…")
        }
    }

    private inline fun runIgnoringNonAbortIo(session: QrSession?, block: () -> Unit) {
        try {
            block()
        } catch (err: IOException) {
            if (session != null && session.aborted.get()) throw err
        }
    }

    companion object {
        const val DESKTOP_UA: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        @JvmStatic
        fun supports(driveKey: String?): Boolean = KinoNetdiskDirectQrSupport.supports(driveKey)

        @JvmStatic
        fun scanPromptHint(driveKey: String?): String = KinoNetdiskDirectQrSupport.scanPromptHint(driveKey)

        @JvmStatic
        fun exchangeQuarkServiceTicket(st: String?): Array<String>? = try {
            TvNetdiskDirectQr().exchangeQuarkServiceTicket(st, null)
        } catch (_: IOException) {
            null
        }

        @JvmStatic
        fun exchangeUcServiceTicket(st: String?): String = try {
            TvNetdiskDirectQr().exchangeUcServiceTicket(st, null)
        } catch (_: IOException) {
            ""
        }

        @JvmStatic
        fun parseAliRefreshTokenFromBizExt(base64: String?): String =
            KinoNetdiskDirectQrSupport.parseAliRefreshTokenFromBizExt(base64)

        @Throws(IOException::class)
        private fun httpGet(
            url: String,
            headers: Map<String, String>?,
            timeoutMs: Int,
            cookieJar: MutableMap<String, String>?,
            session: QrSession?,
        ): HttpResult = executeRequest("GET", url, headers, null, null, timeoutMs, cookieJar, session)

        @Throws(IOException::class)
        private fun httpPostForm(
            url: String,
            headers: Map<String, String>?,
            formBody: String,
            timeoutMs: Int,
            session: QrSession?,
        ): HttpResult {
            val contentType = headers?.entries
                ?.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
                ?.value
                ?: "application/x-www-form-urlencoded; charset=utf-8"
            return executeRequest(
                method = "POST",
                url = url,
                headers = headers,
                bodyBytes = formBody.toByteArray(StandardCharsets.UTF_8),
                contentType = contentType,
                timeoutMs = timeoutMs,
                cookieJar = null,
                session = session,
            )
        }

        @Throws(IOException::class)
        private fun executeRequest(
            method: String,
            url: String,
            headers: Map<String, String>?,
            bodyBytes: ByteArray?,
            contentType: String?,
            timeoutMs: Int,
            cookieJar: MutableMap<String, String>?,
            session: QrSession?,
        ): HttpResult {
            var trackedCall: Call? = null
            return try {
                val resp = KinoHttpClient.request(
                    method = method,
                    url = url,
                    bodyBytes = bodyBytes,
                    contentType = contentType,
                    headers = headers,
                    connectMs = if (method == "GET") min(12_000, timeoutMs) else timeoutMs,
                    readMs = timeoutMs,
                    maxBytes = 2 * 1024 * 1024,
                    followRedirects = false,
                    includeErrorBody = true,
                    throwOnOverflow = true,
                    onCallCreated = { call ->
                        trackedCall = call
                        session?.activeCall?.set(call)
                        if (session?.aborted?.get() == true) call.cancel()
                    },
                )
                if (cookieJar != null) {
                    KinoNetdiskDirectQrSupport.collectSetCookies(resp.headers, cookieJar)
                }
                HttpResult(resp.code, resp.bodyString())
            } finally {
                trackedCall?.let { session?.activeCall?.compareAndSet(it, null) }
            }
        }

        private fun hasCookie(jar: Map<String, String>, key: String): Boolean =
            cookieIgnoreCase(jar, key).isNotEmpty()

        private fun cookieIgnoreCase(jar: Map<String, String>, key: String): String =
            KinoNetdiskDirectQrSupport.cookieIgnoreCase(jar, key)

        private fun hasUsableQuarkOrUcCookie(cookie: String?): Boolean =
            KinoNetdiskDirectQrSupport.hasUsableQuarkOrUcCookie(cookie)

        private fun formatCookieMap(jar: Map<String, String>): String =
            KinoNetdiskDirectQrSupport.formatCookieMap(jar)

        private fun putNonEmpty(map: MutableMap<String, String>, key: String, value: String?) {
            val trimmed = value?.trim()
            if (!trimmed.isNullOrEmpty()) map[key] = trimmed
        }

        @Throws(IOException::class)
        private fun parseJson(body: String?): JSONObject = KinoNetdiskDirectQrSupport.parseJson(body)

        private fun parseJsonSafe(body: String?): JSONObject? = KinoNetdiskDirectQrSupport.parseJsonSafe(body)

        @JvmStatic
        @Throws(IOException::class)
        fun parseJsonpOrJson(body: String?): JSONObject = KinoNetdiskDirectQrSupport.parseJsonpOrJson(body)

        private fun urlEncode(s: String?): String = KinoNetdiskDirectQrSupport.urlEncode(s)

        @JvmStatic
        fun decodeBase64(input: String?): ByteArray = KinoNetdiskDirectQrSupport.decodeBase64(input ?: "")

        @JvmStatic
        @Throws(IOException::class)
        fun refreshedUcCookie(grantedCookie: String?): String {
            if (grantedCookie.isNullOrBlank()) return ""
            val jar = LinkedHashMap<String, String>()
            var hasPus = false
            for (segment in grantedCookie.trim().split(';')) {
                val eq = segment.indexOf('=')
                if (eq <= 0) continue
                val key = segment.substring(0, eq).trim()
                val value = segment.substring(eq + 1).trim()
                if (key.isEmpty()) continue
                if (key.equals("__pus", ignoreCase = true) && value.isNotEmpty()) hasPus = true
                jar[key] = value
            }
            if (hasPus) {
                val iter = jar.keys.iterator()
                while (iter.hasNext()) {
                    if (iter.next().equals("__puus", ignoreCase = true)) iter.remove()
                }
            }

            val endpoints = arrayOf(
                "https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc",
                "https://pc-api.uc.cn/1/clouddrive/member?pr=UCBrowser&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
            )
            for (idx in endpoints.indices) {
                val reqHeaders = linkedMapOf(
                    "User-Agent" to DESKTOP_UA,
                    "Referer" to "https://drive.uc.cn/",
                    "Origin" to "https://drive.uc.cn",
                )
                val cookieStr = serializeCookies(jar)
                if (cookieStr.isNotEmpty()) reqHeaders["Cookie"] = cookieStr
                val resp = KinoHttpClient.get(
                    url = endpoints[idx],
                    headers = reqHeaders,
                    connectMs = 10_000,
                    readMs = 10_000,
                    maxBytes = 256 * 1024,
                    followRedirects = true,
                    includeErrorBody = false,
                )
                for (sc in resp.headers("Set-Cookie")) {
                    val pair = sc.substringBefore(';')
                    val eq = pair.indexOf('=')
                    if (eq <= 0) continue
                    val ck = pair.substring(0, eq).trim()
                    val cv = pair.substring(eq + 1).trim()
                    if (ck.isNotEmpty()) jar[ck] = cv
                }
                if (idx == 0 && resp.code == 401) {
                    throw IOException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步")
                }
                if (jar.any { (k, v) -> k.equals("__puus", ignoreCase = true) && v.isNotEmpty() }) break
            }
            return serializeCookies(jar)
        }

        private fun serializeCookies(jar: Map<String, String>): String =
            jar.entries.joinToString("; ") { (k, v) -> "$k=$v" }
    }
}
