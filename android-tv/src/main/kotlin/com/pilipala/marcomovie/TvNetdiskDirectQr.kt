// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import kotlin.math.min

/**
 * Native official QR login service for Android TV covering Quark, UC Web (扫码①), Baidu, and
 * Aliyun Drive.
 */
class TvNetdiskDirectQr @JvmOverloads constructor(endpoints: Endpoints? = null) {
    enum class PollState {
        WAITING,
        SCANNED,
        CONFIRMED,
        EXPIRED,
        ERROR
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
        @JvmField val activeConn: AtomicReference<HttpURLConnection?> = AtomicReference(null)

        fun abort() {
            aborted.set(true)
            val conn = activeConn.getAndSet(null)
            if (conn != null) {
                try {
                    conn.disconnect()
                } catch (_: Throwable) {
                }
            }
        }
    }

    class PollResult(
        @JvmField val state: PollState,
        credential: String?,
        quarkMobileTicket: String?,
        message: String?
    ) {
        @JvmField val credential: String = credential?.trim() ?: ""
        @JvmField val quarkMobileTicket: String = quarkMobileTicket?.trim() ?: ""
        @JvmField val message: String = message ?: ""
    }

    class HttpResult(@JvmField val code: Int, body: String?) {
        @JvmField val body: String = body ?: ""
    }

    private val endpoints: Endpoints = endpoints ?: Endpoints()

    @Throws(IOException::class)
    fun startSession(driveKey: String?): QrSession {
        if (driveKey == null) throw IOException("网盘类型为空")
        return when (driveKey.trim().lowercase(Locale.ROOT)) {
            "quark" -> startQuark()
            "uc" -> startUc()
            "baidu" -> startBaidu()
            "ali" -> startAli()
            else -> throw IOException("不支持内置扫码的网盘：$driveKey")
        }
    }

    fun pollSession(session: QrSession?): PollResult {
        if (session == null || session.aborted.get()) {
            return PollResult(PollState.ERROR, "", "", "扫码会话已取消")
        }
        return try {
            when (session.driveKey) {
                "quark" -> pollQuark(session)
                "uc" -> pollUc(session)
                "baidu" -> pollBaidu(session)
                "ali" -> pollAli(session)
                else -> PollResult(PollState.ERROR, "", "", "不支持的网盘类型")
            }
        } catch (_: IOException) {
            if (session.aborted.get()) {
                PollResult(PollState.ERROR, "", "", "扫码已取消")
            } else {
                PollResult(PollState.WAITING, "", "", "网络波动，继续等待确认…")
            }
        } catch (t: Throwable) {
            PollResult(PollState.ERROR, "", "", t.javaClass.simpleName)
        }
    }

    // ---- Quark ----

    @Throws(IOException::class)
    private fun startQuark(): QrSession {
        val now = System.currentTimeMillis()
        val url = "${endpoints.quarkUopBase}/cas/ajax/getTokenForQrcodeLogin?client_id=532&v=1.2&request_id=$now"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Origin" to endpoints.quarkPanBase,
            "Referer" to "${endpoints.quarkPanBase}/",
            "Cache-Control" to "no-cache"
        )
        val res = httpGet(url, headers, 12_000, null, null)
        val json = parseJson(res.body)
        if (json.optInt("status", -1) != 2000000) {
            throw IOException("获取夸克登录二维码失败（status=${json.optInt("status", -1)}）")
        }
        val members = json.optJSONObject("data")?.optJSONObject("members")
        val token = members?.optString("token", "")?.trim() ?: ""
        if (token.isEmpty()) throw IOException("夸克二维码 token 为空")
        val qrUrl =
            "${endpoints.quarkSuBase}/4_eMHBJ?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token=" +
                urlEncode(token) +
                "&client_id=532&ssb=weblogin&uc_biz_str=S%3Acustom%7COPT%3ASAREA%400%7COPT%3AIMMERSIVE%401%7COPT%3ABACK_BTN_STYLE%400"
        return QrSession("quark", qrUrl, token, "")
    }

    @Throws(IOException::class)
    private fun pollQuark(session: QrSession): PollResult {
        var st = session.cachedTicket.get()
        if (st.isNullOrEmpty()) {
            val now = System.currentTimeMillis()
            val url =
                "${endpoints.quarkUopBase}/cas/ajax/getServiceTicketByQrcodeToken?client_id=532&v=1.2&token=" +
                    "${urlEncode(session.token)}&request_id=$now"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Origin" to endpoints.quarkPanBase,
                "Referer" to "${endpoints.quarkPanBase}/"
            )
            val res = httpGet(url, headers, 12_000, null, session)
            val json = parseJson(res.body)
            val status = json.optInt("status", -1)
            if (status == 50004001) {
                return PollResult(PollState.WAITING, "", "", "夸克 App 扫码 · 支持全源同步")
            }
            if (status == 50004002) {
                return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
            }
            if (status != 2000000) {
                return PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…")
            }
            val members = json.optJSONObject("data")?.optJSONObject("members")
            st = members?.optString("service_ticket", "")?.trim() ?: ""
            if (st.isEmpty()) {
                return PollResult(PollState.WAITING, "", "", "等待夸克 App 确认…")
            }
            session.cachedTicket.set(st)
        }
        val exchanged = exchangeQuarkServiceTicket(st, session)
        if (exchanged == null || exchanged.size < 2 || !hasUsableQuarkOrUcCookie(exchanged[0])) {
            return PollResult(PollState.ERROR, "", "", "夸克未返回有效 Cookie，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, exchanged[0], exchanged[1], "夸克网盘登录成功")
    }

    @Throws(IOException::class)
    fun exchangeQuarkServiceTicket(st: String?, session: QrSession?): Array<String>? {
        if (st.isNullOrBlank()) return null
        val ticket = st.trim()
        val jar: MutableMap<String, String> = session?.cookies ?: ConcurrentHashMap()
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${endpoints.quarkPanBase}/"
        )
        try {
            httpGet(
                "${endpoints.quarkPanBase}/account/info?st=${urlEncode(ticket)}&lw=scan",
                headers,
                15_000,
                jar,
                session
            )
        } catch (e: IOException) {
            if (session != null && session.aborted.get()) throw e
        }
        var mobileTicket = ""
        for (client in arrayOf("h5", "pc")) {
            try {
                val mHeaders = LinkedHashMap(headers)
                val ck = formatCookieMap(jar)
                if (ck.isNotEmpty()) mHeaders["Cookie"] = ck
                val mRes = httpGet(
                    "${endpoints.quarkPanBase}/account/mobileinfo?pr=ucpro&fr=$client&st=${urlEncode(ticket)}",
                    mHeaders,
                    8_000,
                    jar,
                    session
                )
                val mData = parseJsonSafe(mRes.body)?.optJSONObject("data")
                if (mData != null) {
                    val pus = mData.optString("__pus", "").trim()
                    if (pus.isNotEmpty()) jar["__pus"] = pus
                    val tk = mData.optString("serviceTicket", "").trim()
                    if (mobileTicket.isEmpty() && TvFtyQuarkSession.validQuarkServiceTicket(tk)) {
                        mobileTicket = tk
                    }
                }
                if (mobileTicket.isNotEmpty() && hasCookie(jar, "__pus")) break
            } catch (e: IOException) {
                if (session != null && session.aborted.get()) throw e
            }
        }
        var cookieHeader = formatCookieMap(jar)
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) {
            val fallbackUrls = arrayOf(
                "${endpoints.quarkPanBase}/account/info?fr=pc&platform=pc&st=${urlEncode(ticket)}",
                "${endpoints.quarkDriveBase}/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true&st=${urlEncode(ticket)}"
            )
            for (fUrl in fallbackUrls) {
                try {
                    httpGet(fUrl, headers, 10_000, jar, session)
                    cookieHeader = formatCookieMap(jar)
                    if (hasUsableQuarkOrUcCookie(cookieHeader)) break
                } catch (e: IOException) {
                    if (session != null && session.aborted.get()) throw e
                }
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookieHeader)) return null
        try {
            val memberHeaders = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${endpoints.quarkPanBase}/",
                "Cookie" to cookieHeader
            )
            httpGet(
                "${endpoints.quarkDriveBase}/1/clouddrive/member?pr=ucpro&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true",
                memberHeaders,
                10_000,
                jar,
                session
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

    // ---- UC Web (扫码①) ----

    @Throws(IOException::class)
    private fun startUc(): QrSession {
        val now = System.currentTimeMillis()
        val url = "${endpoints.ucOpenBase}/cas/ajax/getTokenForQrcodeLogin?client_id=381&v=1.2&request_id=$now"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Origin" to endpoints.ucDriveBase,
            "Referer" to "${endpoints.ucDriveBase}/"
        )
        val res = httpGet(url, headers, 12_000, null, null)
        val json = parseJson(res.body)
        if (json.optInt("status", -1) != 2000000) {
            throw IOException("获取 UC 网盘二维码失败（status=${json.optInt("status", -1)}）")
        }
        val members = json.optJSONObject("data")?.optJSONObject("members")
        val token = members?.optString("token", "")?.trim() ?: ""
        if (token.isEmpty()) throw IOException("UC 二维码 token 为空")
        val qrUrl =
            "${endpoints.ucSuBase}/1_n0ZCv?uc_param_str=dsdnfrpfbivesscpgimibtbmnijblauputogpintnwktprchmt&token=" +
                urlEncode(token) +
                "&client_id=381&uc_biz_str=S%3Acustom%7CC%3Atitlebar_fix"
        return QrSession("uc", qrUrl, token, "")
    }

    @Throws(IOException::class)
    private fun pollUc(session: QrSession): PollResult {
        var st = session.cachedTicket.get()
        if (st.isNullOrEmpty()) {
            val now = System.currentTimeMillis()
            val url =
                "${endpoints.ucOpenBase}/cas/ajax/getServiceTicketByQrcodeToken?client_id=381&v=1.2&token=" +
                    "${urlEncode(session.token)}&request_id=$now"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Origin" to endpoints.ucDriveBase,
                "Referer" to "${endpoints.ucDriveBase}/"
            )
            val res = httpGet(url, headers, 12_000, null, session)
            val json = parseJson(res.body)
            val status = json.optInt("status", -1)
            if (status == 50004001) {
                return PollResult(PollState.WAITING, "", "", "UC App 扫码① · 网页分享凭据")
            }
            if (status == 50004002) {
                return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
            }
            if (status != 2000000) {
                return PollResult(PollState.WAITING, "", "", "等待 UC App 确认…")
            }
            val members = json.optJSONObject("data")?.optJSONObject("members")
            st = members?.optString("service_ticket", "")?.trim() ?: ""
            if (st.isEmpty()) {
                return PollResult(PollState.WAITING, "", "", "等待 UC App 确认…")
            }
            session.cachedTicket.set(st)
        }
        val cookie = exchangeUcServiceTicket(st, session)
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            return PollResult(PollState.ERROR, "", "", "UC 登录未返回有效 Cookie，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, cookie, "", "UC 网盘登录成功")
    }

    @Throws(IOException::class)
    fun exchangeUcServiceTicket(st: String?, session: QrSession?): String {
        if (st.isNullOrBlank()) return ""
        val ticket = st.trim()
        val jar: MutableMap<String, String> = session?.cookies ?: ConcurrentHashMap()
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${endpoints.ucDriveBase}/"
        )
        val res = httpGet(
            "${endpoints.ucDriveBase}/account/mobileinfo?pr=UCBrowser&fr=h5&st=${urlEncode(ticket)}",
            headers,
            15_000,
            jar,
            session
        )
        val pus = parseJsonSafe(res.body)?.optJSONObject("data")?.optString("__pus", "")?.trim() ?: ""
        if (pus.isNotEmpty()) jar["__pus"] = pus
        var cookie = formatCookieMap(jar)
        if (!hasUsableQuarkOrUcCookie(cookie)) {
            try {
                httpGet(
                    "${endpoints.ucDriveBase}/account/info?st=${urlEncode(ticket)}&lw=scan",
                    headers,
                    10_000,
                    jar,
                    session
                )
                cookie = formatCookieMap(jar)
            } catch (_: IOException) {
            }
        }
        if (!hasUsableQuarkOrUcCookie(cookie)) return ""
        if (endpoints.warmUcPcCookie) {
            try {
                val warmed = refreshedUcCookie(cookie)
                if (hasUsableQuarkOrUcCookie(warmed)) {
                    cookie = warmed
                }
            } catch (_: Throwable) {
            }
        }
        return cookie
    }

    // ---- Baidu ----

    @Throws(IOException::class)
    private fun startBaidu(): QrSession {
        val now = System.currentTimeMillis()
        val gid = UUID.randomUUID().toString().uppercase(Locale.ROOT)
        val cb = "tangram_guid_$now"
        val url =
            "${endpoints.baiduPassportBase}/v2/api/getqrcode?lp=pc&qrloginfrom=pc&gid=${urlEncode(gid)}" +
                "&callback=$cb&apiver=v3&tt=$now&tpl=netdisk&logPage=traceId:pc_loginv5_$now,logPage:loginv5&_=$now"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${endpoints.baiduPanBase}/"
        )
        val temp = QrSession("baidu", "", "", gid)
        val res = httpGet(url, headers, 12_000, temp.cookies, null)
        val json = parseJsonpOrJson(res.body)
        val sign = json.optString("sign", "").trim()
        if (sign.isEmpty()) throw IOException("获取百度网盘二维码失败")
        val serverSec = json.optLong("time", now / 1000L)
        val qrUrl =
            "${endpoints.baiduWappassBase}/wp/?qrlogin&t=$serverSec&error=0&sign=${urlEncode(sign)}" +
                "&cmd=login&lp=pc&adapter=3&qrloginfrom=pc"
        val ready = QrSession("baidu", qrUrl, sign, gid)
        ready.cookies.putAll(temp.cookies)
        return ready
    }

    @Throws(IOException::class)
    private fun pollBaidu(session: QrSession): PollResult {
        var ticket = session.cachedTicket.get()
        if (ticket.isNullOrEmpty()) {
            val now = System.currentTimeMillis()
            val cb = "tangram_guid_$now"
            val url =
                "${endpoints.baiduPassportBase}/channel/unicast?channel_id=${urlEncode(session.token)}" +
                    "&gid=${urlEncode(session.extra)}&tpl=netdisk&_sdkFrom=1&callback=$cb&apiver=v3&tt=$now&_=$now"
            val headers = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${endpoints.baiduPanBase}/"
            )
            if (session.cookies.isNotEmpty()) {
                headers["Cookie"] = formatCookieMap(session.cookies)
            }
            val res = httpGet(url, headers, 38_000, session.cookies, session)
            val json = parseJsonpOrJson(res.body)
            val errno = json.optInt("errno", -1)
            if (errno == 1) {
                return PollResult(PollState.WAITING, "", "", "百度网盘 App 扫码 · 支持全源同步")
            }
            if (errno != 0) {
                return PollResult(PollState.WAITING, "", "", "等待百度网盘确认…")
            }
            val channelVRaw = json.optString("channel_v", "").trim()
            val channelV =
                if (channelVRaw.startsWith("{")) parseJsonSafe(channelVRaw)
                else json.optJSONObject("channel_v")
            if (channelV == null) {
                return PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…")
            }
            val st = channelV.optInt("status", -1)
            if (st == 1) return PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录")
            if (st == 2) return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
            if (st != 0) return PollResult(PollState.WAITING, "", "", "等待百度网盘扫码…")
            ticket = channelV.optString("v", "").trim()
            if (ticket.isEmpty()) return PollResult(PollState.WAITING, "", "", "等待确认…")
            session.cachedTicket.set(ticket)
        }

        val now = System.currentTimeMillis()
        val exchangeUrl =
            "${endpoints.baiduPassportBase}/v3/login/main/qrbdusslogin?v=$now&bduss=${urlEncode(ticket)}" +
                "&u=${urlEncode("${endpoints.baiduPanBase}/disk/home")}&loginVersion=v4&qrcode=1&tpl=netdisk&apiver=v3&tt=$now"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Referer" to "${endpoints.baiduPanBase}/"
        )
        if (session.cookies.isNotEmpty()) {
            headers["Cookie"] = formatCookieMap(session.cookies)
        }
        val exRes = httpGet(exchangeUrl, headers, 15_000, session.cookies, session)
        val exJson = parseJsonpOrJson(exRes.body)
        val sess = exJson.optJSONObject("data")?.optJSONObject("session")
        if (sess != null) {
            putIfNonEmpty(session.cookies, "BDUSS", sess.optString("bduss", ""))
            putIfNonEmpty(session.cookies, "STOKEN", sess.optString("stoken", ""))
            putIfNonEmpty(session.cookies, "PTOKEN", sess.optString("ptoken", ""))
        }
        try {
            val panHeaders = linkedMapOf(
                "User-Agent" to DESKTOP_UA,
                "Referer" to "${endpoints.baiduPanBase}/",
                "Cookie" to formatCookieMap(session.cookies)
            )
            httpGet("${endpoints.baiduPanBase}/disk/home", panHeaders, 10_000, session.cookies, session)
        } catch (_: IOException) {
        }
        val finalBduss = cookieIgnoreCase(session.cookies, "BDUSS")
        if (finalBduss.isEmpty() || finalBduss == ticket) {
            return PollResult(PollState.ERROR, "", "", "百度凭据交换失败，请刷新重试")
        }
        return PollResult(PollState.CONFIRMED, formatCookieMap(session.cookies), "", "百度网盘登录成功")
    }

    // ---- Ali (Alipan) ----

    @Throws(IOException::class)
    private fun startAli(): QrSession {
        val now = System.currentTimeMillis()
        val url =
            "${endpoints.aliPassportBase}/newlogin/qrcode/generate.do?appName=aliyun_drive&fromSite=52" +
                "&appEntrance=web&_csrf_token=&isMobile=false&lang=zh_CN&returnUrl=&hsbegin=$now"
        val headers = linkedMapOf("User-Agent" to DESKTOP_UA)
        val res = httpGet(url, headers, 12_000, null, null)
        val json = parseJson(res.body)
        val data = json.optJSONObject("content")?.optJSONObject("data")
            ?: throw IOException("获取阿里云盘二维码失败")
        val codeContent = data.optString("codeContent", "").trim()
        val ck = data.optString("ck", "").trim()
        val t = data.opt("t").toString()
        if (codeContent.isEmpty() || ck.isEmpty()) throw IOException("阿里云盘二维码数据不完整")
        return QrSession("ali", codeContent, ck, t)
    }

    @Throws(IOException::class)
    private fun pollAli(session: QrSession): PollResult {
        val url = "${endpoints.aliPassportBase}/newlogin/qrcode/query.do?appName=aliyun_drive&fromSite=52&_bx-v=2.2.3"
        val form =
            "ck=${urlEncode(session.token)}&t=${urlEncode(session.extra)}" +
                "&appName=aliyun_drive&appEntrance=web&fromSite=52&isMobile=false&lang=zh_CN"
        val headers = linkedMapOf(
            "User-Agent" to DESKTOP_UA,
            "Content-Type" to "application/x-www-form-urlencoded; charset=UTF-8"
        )
        val res = httpPostForm(url, headers, form, 12_000, session)
        val json = parseJson(res.body)
        val data = json.optJSONObject("content")?.optJSONObject("data")
            ?: return PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步")
        val status = data.optString("qrCodeStatus", "").trim().uppercase(Locale.ROOT)
        if (status == "NEW" || status.isEmpty()) {
            return PollResult(PollState.WAITING, "", "", "阿里云盘 App 扫码 · 支持全源同步")
        }
        if (status == "SCANED") {
            return PollResult(PollState.SCANNED, "", "", "已扫码，请在手机端确认登录")
        }
        if (status == "EXPIRED" || status == "CANCELED") {
            return PollResult(PollState.EXPIRED, "", "", "二维码已过期 · 按确定键刷新")
        }
        if (status != "CONFIRMED") {
            return PollResult(PollState.WAITING, "", "", "等待手机端确认…")
        }
        val rt = parseAliRefreshTokenFromBizExt(data.optString("bizExt", "").trim())
        if (rt.isEmpty()) {
            return PollResult(PollState.ERROR, "", "", "阿里云盘未返回有效 refreshToken")
        }
        return PollResult(PollState.CONFIRMED, rt, "", "阿里云盘登录成功")
    }

    companion object {
        const val DESKTOP_UA: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

        @JvmStatic
        fun supports(driveKey: String?): Boolean = KinoNetdiskDirectQrSupport.supports(driveKey)

        @JvmStatic
        fun scanPromptHint(driveKey: String?): String =
            KinoNetdiskDirectQrSupport.scanPromptHint(driveKey)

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
            urlStr: String,
            headers: Map<String, String>?,
            timeoutMs: Int,
            cookieJar: MutableMap<String, String>?,
            session: QrSession?
        ): HttpResult {
            val conn = ProxyAddress.openHttpConnection(URL(urlStr))
            session?.activeConn?.set(conn)
            return try {
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = min(12_000, timeoutMs)
                conn.readTimeout = timeoutMs
                if (headers != null) {
                    for ((k, v) in headers) conn.setRequestProperty(k, v)
                }
                val code = conn.responseCode
                collectSetCookies(conn, cookieJar)
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val body = if (stream != null) readUtf8(stream, 2 * 1024 * 1024) else ""
                HttpResult(code, body)
            } finally {
                session?.activeConn?.compareAndSet(conn, null)
                conn.disconnect()
            }
        }

        @Throws(IOException::class)
        private fun httpPostForm(
            urlStr: String,
            headers: Map<String, String>?,
            formBody: String,
            timeoutMs: Int,
            session: QrSession?
        ): HttpResult {
            val conn = ProxyAddress.openHttpConnection(URL(urlStr))
            session?.activeConn?.set(conn)
            return try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.instanceFollowRedirects = false
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                if (headers != null) {
                    for ((k, v) in headers) conn.setRequestProperty(k, v)
                }
                val payload = formBody.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(payload.size)
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                val body = if (stream != null) readUtf8(stream, 2 * 1024 * 1024) else ""
                HttpResult(code, body)
            } finally {
                session?.activeConn?.compareAndSet(conn, null)
                conn.disconnect()
            }
        }

        private fun collectSetCookies(conn: HttpURLConnection, jar: MutableMap<String, String>?) {
            KinoNetdiskDirectQrSupport.collectSetCookies(conn, jar)
        }

        private fun hasCookie(jar: Map<String, String>, key: String): Boolean =
            cookieIgnoreCase(jar, key).isNotEmpty()

        private fun cookieIgnoreCase(jar: Map<String, String>, key: String): String =
            KinoNetdiskDirectQrSupport.cookieIgnoreCase(jar, key)

        private fun hasUsableQuarkOrUcCookie(cookie: String?): Boolean =
            KinoNetdiskDirectQrSupport.hasUsableQuarkOrUcCookie(cookie)

        private fun formatCookieMap(jar: Map<String, String>): String =
            KinoNetdiskDirectQrSupport.formatCookieMap(jar)

        private fun putIfNonEmpty(map: MutableMap<String, String>, key: String, value: String?) {
            val trimmed = value?.trim()
            if (!trimmed.isNullOrEmpty()) map[key] = trimmed
        }

        @Throws(IOException::class)
        private fun readUtf8(input: InputStream, maxBytes: Int): String = input.use { stream ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n == -1) break
                total += n
                if (total > maxBytes) throw IOException("响应体超出大小限制")
                bos.write(buf, 0, n)
            }
            String(bos.toByteArray(), StandardCharsets.UTF_8)
        }

        @Throws(IOException::class)
        private fun parseJson(body: String?): JSONObject =
            KinoNetdiskDirectQrSupport.parseJson(body)

        private fun parseJsonSafe(body: String?): JSONObject? =
            KinoNetdiskDirectQrSupport.parseJsonSafe(body)

        @JvmStatic
        @Throws(IOException::class)
        fun parseJsonpOrJson(body: String?): JSONObject =
            KinoNetdiskDirectQrSupport.parseJsonpOrJson(body)

        private fun urlEncode(s: String?): String = KinoNetdiskDirectQrSupport.urlEncode(s)

        @JvmStatic
        fun decodeBase64(input: String?): ByteArray =
            KinoNetdiskDirectQrSupport.decodeBase64(input ?: "")

        @JvmStatic
        @Throws(IOException::class)
        fun refreshedUcCookie(grantedCookie: String?): String {
            if (grantedCookie.isNullOrBlank()) return ""
            val cookies = LinkedHashMap<String, String>()
            val parts = grantedCookie.trim().split(';')
            var hasPus = false
            for (part in parts) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isEmpty()) continue
                if (k.equals("__pus", ignoreCase = true) && v.isNotEmpty()) hasPus = true
                cookies[k] = v
            }
            if (hasPus) {
                val it = cookies.keys.iterator()
                while (it.hasNext()) {
                    if (it.next().equals("__puus", ignoreCase = true)) it.remove()
                }
            }
            val urls = arrayOf(
                "https://pc-api.uc.cn/1/clouddrive/config?pr=UCBrowser&fr=pc",
                "https://pc-api.uc.cn/1/clouddrive/member?pr=UCBrowser&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true"
            )
            for (i in urls.indices) {
                val conn = URL(urls[i]).openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 10000
                    conn.readTimeout = 10000
                    conn.setRequestProperty("User-Agent", DESKTOP_UA)
                    conn.setRequestProperty("Referer", "https://drive.uc.cn/")
                    conn.setRequestProperty("Origin", "https://drive.uc.cn")
                    val hdr = StringBuilder()
                    for ((k, v) in cookies) {
                        if (hdr.isNotEmpty()) hdr.append("; ")
                        hdr.append(k).append('=').append(v)
                    }
                    if (hdr.isNotEmpty()) conn.setRequestProperty("Cookie", hdr.toString())
                    val code = conn.responseCode
                    val respHeaders = conn.headerFields
                    if (respHeaders != null) {
                        for ((hk, hv) in respHeaders) {
                            if (hk == null || !hk.equals("Set-Cookie", ignoreCase = true) || hv == null) {
                                continue
                            }
                            for (sc in hv) {
                                if (sc == null) continue
                                val semi = sc.indexOf(';')
                                val pair = if (semi >= 0) sc.substring(0, semi) else sc
                                val eq = pair.indexOf('=')
                                if (eq <= 0) continue
                                val ck = pair.substring(0, eq).trim()
                                val cv = pair.substring(eq + 1).trim()
                                if (ck.isNotEmpty()) cookies[ck] = cv
                            }
                        }
                    }
                    if (i == 0 && code == 401) {
                        throw IOException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步")
                    }
                } finally {
                    conn.disconnect()
                }
                val hasPuus = cookies.any { (k, v) ->
                    k.equals("__puus", ignoreCase = true) && v.isNotEmpty()
                }
                if (hasPuus) break
            }
            val out = StringBuilder()
            for ((k, v) in cookies) {
                if (out.isNotEmpty()) out.append("; ")
                out.append(k).append('=').append(v)
            }
            return out.toString()
        }
    }
}
