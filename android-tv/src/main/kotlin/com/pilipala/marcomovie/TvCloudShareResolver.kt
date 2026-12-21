// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.media.MediaCodecList
import com.poixtig.kino.core.KinoExecutors
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Direct Quark & UC share playback resolver and loopback lease proxy for Android TV.
 *
 * Allows FTY `*Guard` sources (such as `csp_WoGGGuard`) to play user-approved Quark and UC
 * web-cookie shares cleanly without triggering spurious spider QR login popups or failing on dead
 * plugin-internal loopback ports (`127.0.0.1:6677`).
 */
internal object TvCloudShareResolver {
    internal const val ACTION = "mm_cloud_share"

    private const val QUARK_DRIVE_BASE = "https://drive-pc.quark.cn"
    private const val QUARK_REFERER = "https://pan.quark.cn/"
    private const val QUARK_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 " +
            "Electron/18.3.5.4-b478491100 Safari/537.36 Channel/pckk_other_ch"

    private const val UC_API_BASE = "https://pc-api.uc.cn"
    private const val UC_ORIGIN = "https://drive.uc.cn"
    private const val UC_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) uc-cloud-drive/2.5.20 Chrome/100.0.4896.160 Safari/537.36"

    private const val TEMP_FOLDER_NAME = "marco_temp"
    private const val LEASE_TTL_MS = 6L * 3600L * 1000L
    private const val RESOLVED_URL_TTL_MS = 3L * 60L * 1000L
    private const val MAX_LEASES = 48
    internal const val PARALLEL_LANES = 6
    internal const val PARALLEL_SLICE_BYTES = 512 * 1024

    @Volatile
    @JvmField
    var parallelMinFileBytes: Long = 16L * 1024L * 1024L

    @Volatile
    @JvmField
    var parallelMinSpanBytes: Long = 2L * 1024L * 1024L

    @JvmField
    val LEASES: ConcurrentHashMap<String, StreamLease> = ConcurrentHashMap()

    @JvmField
    val PREFETCH_POOL: ThreadPoolExecutor = createPrefetchPool()

    @JvmField
    val DISCONNECT_POOL: ExecutorService =
        KinoExecutors.newBoundedPool("tv-cloud-disconnect", 2, 30L)

    private fun createPrefetchPool(): ThreadPoolExecutor {
        val pool =
            ThreadPoolExecutor(
                12,
                12,
                30L,
                TimeUnit.SECONDS,
                LinkedBlockingQueue(64),
            ) { r ->
                Thread(r, "tv-cloud-range").apply { isDaemon = true }
            }
        pool.allowCoreThreadTimeOut(true)
        return pool
    }

    internal fun interface AccessGuard {
        fun isCurrent(): Boolean
    }

    internal class CloudAuthExpiredException(message: String?) : IOException(message)

    internal class StreamLease(
        @JvmField val upstreamUrl: String,
        headers: Map<String, String>?,
        cookieDomainSuffix: String?,
        @JvmField val guard: AccessGuard?,
    ) {
        @JvmField val id: String = UUID.randomUUID().toString().replace("-", "")
        @JvmField val headers: Map<String, String> =
            if (headers == null) {
                emptyMap()
            } else {
                Collections.unmodifiableMap(LinkedHashMap(headers))
            }
        @JvmField val cookieDomainSuffix: String = cookieDomainSuffix?.lowercase(Locale.ROOT) ?: ""
        @JvmField val expiresAtMs: Long = System.currentTimeMillis() + LEASE_TTL_MS
        @Volatile @JvmField var resolvedUrl: String? = null
        @Volatile @JvmField var resolvedAtMs: Long = 0L

        fun cachedResolvedUrl(): String? {
            val u = resolvedUrl
            if (u.isNullOrEmpty()) return null
            if (System.currentTimeMillis() - resolvedAtMs > RESOLVED_URL_TTL_MS) {
                resolvedUrl = null
                return null
            }
            return u
        }

        fun cacheResolvedUrl(finalUrl: String?) {
            if (!finalUrl.isNullOrEmpty()) {
                resolvedUrl = finalUrl
                resolvedAtMs = System.currentTimeMillis()
            }
        }

        fun invalidateResolvedUrl() {
            resolvedUrl = null
            resolvedAtMs = 0L
        }
    }

    internal class QuarkShareSpec(
        shareId: String?,
        fid: String?,
        shareToken: String?,
        fileToken: String?,
        pdirFid: String?,
        passcode: String?,
        expectedSize: Long,
        @JvmField val allowTokenSwap: Boolean,
    ) {
        @JvmField val shareId: String = shareId?.trim() ?: ""
        @JvmField val fid: String = fid?.trim() ?: ""
        @JvmField val shareToken: String = shareToken?.trim() ?: ""
        @JvmField val fileToken: String = fileToken?.trim() ?: ""
        @JvmField val pdirFid: String = pdirFid?.trim()?.takeIf { it.isNotEmpty() } ?: "0"
        @JvmField val passcode: String = passcode?.trim() ?: ""
        @JvmField val expectedSize: Long = max(0L, expectedSize)
    }

    private class HttpRes(val code: Int, body: String?) {
        val body: String = body ?: ""
    }

    private class ResolvedShareFile(
        val fid: String,
        val stoken: String,
        val fileToken: String,
        val parentFid: String,
    )

    @JvmStatic
    fun detectDriveFromLineName(flag: String?): String =
        KinoCmsUrlRules.detectDriveFromLineName(flag)

    @JvmStatic
    fun isFtyLocalProxyUrl(address: String?): Boolean =
        KinoCmsUrlRules.isFtyLocalProxyUrl(address)

    @JvmStatic
    fun deliversLocalProxyBytes(url: String?, headers: Map<String, String>?): Boolean {
        if (url.isNullOrBlank()) return false
        var conn: HttpURLConnection? = null
        return try {
            conn = ProxyAddress.openHttpConnection(URL(url))
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 1500
            conn.readTimeout = 3000
            if (headers != null) {
                for ((k, v) in headers) {
                    if (v.isNotEmpty()) {
                        conn.setRequestProperty(k, v)
                    }
                }
            }
            conn.setRequestProperty("Range", "bytes=0-15")
            val status = conn.responseCode
            if (status != 200 && status != 206) {
                false
            } else {
                conn.inputStream.use { input -> input.read() >= 0 }
            }
        } catch (_: IOException) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    @JvmStatic
    fun parseQuarkShareSpec(rawId: String?): QuarkShareSpec? =
        KinoCloudShareSpecParser.parseQuarkShareSpec(rawId)

    /**
     * Resolves a Quark share episode using the site-authorized Quark web cookie via official
     * `drive-pc.quark.cn` APIs and returns a CatVod player JSON with loopback proxy lease URLs.
     */
    @JvmStatic
    @Throws(IOException::class, JSONException::class)
    fun resolveQuarkSharePlayerJson(
        context: Context?,
        config: Cms.Config?,
        site: Cms.Site?,
        spec: QuarkShareSpec?,
        grantedCookie: String?,
        flag: String?,
    ): String? {
        if (context == null ||
            spec == null ||
            spec.shareId.isEmpty() ||
            spec.fid.isEmpty() ||
            grantedCookie.isNullOrBlank() ||
            ProxyAddress.port <= 0
        ) {
            return null
        }
        val app = context.applicationContext
        val granted = grantedCookie.trim()
        val guard = AccessGuard {
            granted == NetdiskCookieSync.approvedCredentials(app, config, site)["quark"]
        }
        if (!guard.isCurrent()) return null

        val cookies = LinkedHashMap<String, String>(parseCookieMap(granted))
        val tempDirFid = ensureQuarkTempFolder(cookies, guard)
        if (tempDirFid.isEmpty() || !guard.isCurrent()) return null
        trimQuarkTempFolderBestEffort(tempDirFid, cookies, guard)

        var ownedFid = ""
        if (spec.shareToken.isNotEmpty() && spec.fileToken.isNotEmpty()) {
            ownedFid =
                saveQuarkShareFile(
                    spec.shareId,
                    spec.fid,
                    spec.shareToken,
                    spec.fileToken,
                    spec.pdirFid,
                    tempDirFid,
                    spec.expectedSize,
                    cookies,
                    guard,
                )
        }
        if (ownedFid.isEmpty() && guard.isCurrent()) {
            val refreshed = refreshQuarkShareFile(spec, cookies, guard)
            if (refreshed != null && guard.isCurrent()) {
                ownedFid =
                    saveQuarkShareFile(
                        spec.shareId,
                        refreshed.fid,
                        refreshed.stoken,
                        refreshed.fileToken,
                        refreshed.parentFid,
                        tempDirFid,
                        spec.expectedSize,
                        cookies,
                        guard,
                    )
            }
        }
        if (ownedFid.isEmpty() || !guard.isCurrent()) return null

        val qualityPairs = ArrayList<String>()
        val preferTranscoded =
            flag != null && (flag.contains("智") || flag.contains("普画") || flag.contains("流畅"))

        // 1. Original download URL (原画 / 4K HDR)
        var originalProxyUrl: String? = null
        val dlUrl = "$QUARK_DRIVE_BASE/1/clouddrive/file/download?pr=ucpro&fr=pc"
        val dlBody = JSONObject().put("fids", JSONArray().put(ownedFid))
        var dlRes: HttpRes? = null
        var dlJson: JSONObject? = null
        var dlCode = -1
        for (attempt in 0 until 2) {
            if (!guard.isCurrent()) break
            dlRes = httpRequest("POST", dlUrl, quarkCookieHeaders(cookies, true), dlBody.toString(), cookies)
            checkQuarkAuthFailure(dlRes)
            dlJson = parseJsonSafe(dlRes.body)
            dlCode = dlJson?.optInt("code", 0) ?: -1
            if (dlRes.code == 200 &&
                dlJson != null &&
                dlJson.optInt("status", 200) == 200 &&
                dlCode == 0
            ) {
                break
            }
            if (attempt == 0 && (dlRes.code == 404 || dlCode == 21001)) {
                try {
                    Thread.sleep(350L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return null
                }
                continue
            }
            break
        }
        if (dlRes != null &&
            dlRes.code == 200 &&
            dlJson != null &&
            dlJson.optInt("status", 200) == 200 &&
            dlCode == 0
        ) {
            val rows = dlJson.optJSONArray("data")
            val row = if (rows != null && rows.length() > 0) rows.optJSONObject(0) else null
            if (row != null) {
                val actualSize = row.optLong("size", 0L)
                if (spec.expectedSize <= 0L || actualSize <= 0L || actualSize == spec.expectedSize) {
                    val address = normalizeHttpsUrl(row.optString("download_url", ""))
                    if (address != null) {
                        val mediaHeaders = buildQuarkMediaHeaders(address, cookies)
                        originalProxyUrl = registerLease(address, mediaHeaders, ".quark.cn", guard)
                    }
                }
            }
        }

        // 2. Transcoded fMP4 variants (4K / 2K / 超清 / 高清 / 流畅)
        val transcodedPairs = ArrayList<String>()
        var topTranscodedVariant: JSONObject? = null
        try {
            val playApi = "$QUARK_DRIVE_BASE/1/clouddrive/file/v2/play?pr=ucpro&fr=pc"
            val playBody =
                JSONObject()
                    .put("fid", ownedFid)
                    .put("resolutions", "4k,2k,super,high,normal,low")
                    .put("supports", "fmp4")
            val pRes =
                httpRequest("POST", playApi, quarkCookieHeaders(cookies, true), playBody.toString(), cookies)
            checkQuarkAuthFailure(pRes)
            val pJson = parseJsonSafe(pRes.body)
            val pData = pJson?.optJSONObject("data")
            val vList = pData?.optJSONArray("video_list")
            if (vList != null) {
                val sorted = ArrayList<JSONObject>()
                for (i in 0 until vList.length()) {
                    vList.optJSONObject(i)?.let { sorted.add(it) }
                }
                sorted.sortWith { a, b ->
                    quarkResolutionRank(b.optString("resolution", ""))
                        .compareTo(quarkResolutionRank(a.optString("resolution", "")))
                }
                for (v in sorted) {
                    val vi = v.optJSONObject("video_info")
                    val u = normalizeHttpsUrl(vi?.optString("url", "") ?: "") ?: continue
                    if (topTranscodedVariant == null) topTranscodedVariant = v
                    val label = formatQuarkResLabel(v.optString("resolution", ""))
                    val playHeaders = buildQuarkMediaHeaders(u, cookies)
                    val proxyUrl = registerLease(u, playHeaders, ".quark.cn", guard)
                    transcodedPairs.add(label)
                    transcodedPairs.add(proxyUrl)
                }
            }
        } catch (authErr: CloudAuthExpiredException) {
            throw authErr
        } catch (_: Exception) {
        }

        val promoteOriginalForHwDecode =
            preferTranscoded &&
                originalProxyUrl != null &&
                shouldPreferOriginalOverTranscoded4k(
                    topTranscodedVariant,
                    deviceSupportsHardwareAvc4k60(),
                )
        if (preferTranscoded && transcodedPairs.isNotEmpty() && !promoteOriginalForHwDecode) {
            qualityPairs.addAll(transcodedPairs)
            if (originalProxyUrl != null) {
                qualityPairs.add("原画")
                qualityPairs.add(originalProxyUrl)
            }
        } else {
            if (originalProxyUrl != null) {
                qualityPairs.add("原画")
                qualityPairs.add(originalProxyUrl)
            }
            qualityPairs.addAll(transcodedPairs)
        }

        if (qualityPairs.isEmpty() || !guard.isCurrent()) return null

        val result = JSONObject()
        result.put("parse", 0)
        if (qualityPairs.size == 2) {
            result.put("url", qualityPairs[1])
        } else {
            val arr = JSONArray()
            for (s in qualityPairs) arr.put(s)
            result.put("url", arr)
        }
        AppLog.i(
            "CloudPlayback",
            "TV Quark share resolved directly (${qualityPairs.size / 2} variants)",
        )
        return result.toString()
    }

    /** Refreshes a UC cookie header via official `pc-api.uc.cn/1/clouddrive/config`. */
    @JvmStatic
    @Throws(IOException::class)
    fun refreshedUcCookie(grantedCookie: String?): String {
        if (grantedCookie.isNullOrBlank()) return ""
        val parsed = parseCookieMap(grantedCookie.trim())
        val cookies = LinkedHashMap<String, String>()
        val hasPus = cookieValueIgnoreCase(parsed, "__pus").isNotEmpty()
        for ((k, v) in parsed) {
            if (hasPus && "__puus".equals(k, ignoreCase = true)) continue
            cookies[k] = v
        }
        val url = "$UC_API_BASE/1/clouddrive/config?pr=UCBrowser&fr=pc"
        val res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies)
        val json = parseJsonSafe(res.body)
        if (res.code == 401 ||
            (json != null && (json.optInt("status", 200) == 401 || json.optInt("code", 0) == 31001))
        ) {
            throw CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步")
        }
        if (cookieValueIgnoreCase(cookies, "__puus").isEmpty()) {
            try {
                val memberUrl =
                    "$UC_API_BASE/1/clouddrive/member?pr=UCBrowser&fr=pc&uc_param_str=&fetch_subscribe=true&_ch=home&fetch_identity=true"
                httpRequest("GET", memberUrl, ucHeaders(cookies, false), null, cookies)
            } catch (_: IOException) {
            }
        }
        return formatCookieMap(cookies)
    }

    /**
     * Resolves a UC share episode JSON (`{"fid","sId","sToken","share_fid_token",...}`) via
     * dual-mode UC TV OpenAPI acceleration (when [grantedUcTvToken] is also approved) with
     * graceful fallback to direct `pc-api.uc.cn` share download.
     */
    @JvmStatic
    @JvmOverloads
    @Throws(IOException::class, JSONException::class)
    fun resolveUcSharePlayerJson(
        context: Context?,
        config: Cms.Config?,
        site: Cms.Site?,
        rawId: String?,
        grantedCookie: String?,
        grantedUcTvToken: String? = null,
    ): String? {
        if (context == null ||
            rawId.isNullOrBlank() ||
            grantedCookie.isNullOrBlank() ||
            ProxyAddress.port <= 0
        ) {
            return null
        }
        val app = context.applicationContext
        val granted = grantedCookie.trim()
        val grantedTv = grantedUcTvToken?.trim() ?: ""
        val guard = AccessGuard {
            granted == NetdiskCookieSync.approvedCredentials(app, config, site)["uc"]
        }
        val tvGuard = AccessGuard {
            val approvedNow = NetdiskCookieSync.approvedCredentials(app, config, site)
            granted == approvedNow["uc"] && grantedTv == approvedNow["uc_tv"]
        }
        if (!guard.isCurrent()) return null

        var fid = ""
        var shareId = ""
        var shareToken = ""
        var fileToken = ""
        var pdirFid = ""
        var passcode = ""
        var expectedSize = 0L
        val trimmedId = rawId.trim()
        if (trimmedId.startsWith("{")) {
            val item = JSONObject(trimmedId)
            fid = optNonNullString(item, "fid", "file_id", "fileId")
            shareId = optNonNullString(item, "sId", "sid", "pwd_id", "pwdId", "share_id", "shareId")
            shareToken =
                decodeUrlTokenIfEncoded(
                    optNonNullString(item, "sToken", "stoken", "share_token", "shareToken"),
                )
            fileToken =
                optNonNullString(item, "share_fid_token", "fid_token", "fidToken", "fileToken")
            pdirFid = optNonNullString(item, "pdir_fid", "pdirFid", "parent", "parent_fid")
            passcode = optNonNullString(item, "passcode", "pwd", "share_pwd", "code")
            expectedSize = item.optLong("size", 0L)
        } else {
            val parsedSpec = parseQuarkShareSpec(trimmedId)
            if (parsedSpec != null) {
                fid = parsedSpec.fid
                shareId = parsedSpec.shareId
                shareToken = parsedSpec.shareToken
                fileToken = parsedSpec.fileToken
                pdirFid = parsedSpec.pdirFid
                passcode = parsedSpec.passcode
                expectedSize = parsedSpec.expectedSize
            }
        }
        if (fid.isEmpty() || shareId.isEmpty()) {
            AppLog.w(
                "CloudPlayback",
                "TV UC share spec unparsed: isJson=${trimmedId.startsWith("{")} len=${trimmedId.length}" +
                    " hasStar=${trimmedId.contains("*")} hasPipe=${trimmedId.contains("|")}" +
                    " hasPlus2=${trimmedId.contains("++")} hasSlash=${trimmedId.contains("/")}" +
                    " hasPct=${trimmedId.contains("%")} hasColon=${trimmedId.contains(":")}",
            )
            return null
        }

        val freshCookie = refreshedUcCookie(granted)
        if (freshCookie.isEmpty() || !guard.isCurrent()) return null
        val cookies = LinkedHashMap<String, String>(parseCookieMap(freshCookie))

        // 0. UC Dual-Mode TV OpenAPI acceleration (save with PC Cookie① + stream via UC TV Token②)
        if (grantedTv.isNotEmpty() &&
            TvUcTvOpenApi.parseTokenBundle(grantedTv) != null &&
            tvGuard.isCurrent()
        ) {
            try {
                val tvResolved =
                    tryResolveUcDualTvOpenApiJson(
                        fid,
                        shareId,
                        shareToken,
                        fileToken,
                        pdirFid,
                        passcode,
                        expectedSize,
                        cookies,
                        grantedTv,
                        tvGuard,
                    )
                if (!tvResolved.isNullOrEmpty()) {
                    return tvResolved
                }
            } catch (authErr: CloudAuthExpiredException) {
                throw authErr
            } catch (tvErr: Exception) {
                AppLog.w(
                    "CloudPlayback",
                    "TV UC dual-mode OpenAPI fallback to PC cookie: ${tvErr.javaClass.simpleName} ${tvErr.message}",
                )
            }
        }

        var dlUrl: String? = null
        if (shareToken.isNotEmpty() && fileToken.isNotEmpty()) {
            dlUrl = fetchUcShareDownloadUrl(fid, shareId, shareToken, fileToken, expectedSize, cookies)
        }
        if (dlUrl.isNullOrEmpty() && guard.isCurrent()) {
            val refreshed = refreshUcShareFile(shareId, fid, pdirFid, passcode, cookies, guard)
            if (refreshed != null && guard.isCurrent()) {
                dlUrl =
                    fetchUcShareDownloadUrl(
                        refreshed.fid,
                        shareId,
                        refreshed.stoken,
                        refreshed.fileToken,
                        expectedSize,
                        cookies,
                    )
            }
        }
        val normalized = normalizeHttpsUrl(dlUrl)
        if (normalized == null || !guard.isCurrent()) return null

        val mediaHeaders = LinkedHashMap<String, String>()
        mediaHeaders["User-Agent"] = UC_UA
        mediaHeaders["Referer"] = "$UC_ORIGIN/"
        val effectiveCookie = formatCookieMap(cookies)
        if (effectiveCookie.isNotEmpty()) mediaHeaders["Cookie"] = effectiveCookie
        val proxyUrl = registerLease(normalized, mediaHeaders, ".uc.cn", guard)
        AppLog.i("CloudPlayback", "TV UC share resolved directly")
        return JSONObject().put("url", proxyUrl).put("parse", 0).toString()
    }

    /** Parses simple HTTP byte range headers: returns {start, endOrMinus1} or null if unsupported. */
    @JvmStatic
    fun parseClientRange(rangeHeader: String?): LongArray? =
        KinoCmsUrlRules.parseClientRange(rangeHeader)

    /** Parses Content-Range: bytes start-end/total -> {start, end, total} or null. */
    @JvmStatic
    fun parseContentRange(header: String?): LongArray? =
        KinoCmsUrlRules.parseContentRange(header)

    @JvmStatic
    @Throws(IOException::class)
    fun resolveLease(leaseId: String?, requestHeaders: Map<String, String>?): Array<Any?>? =
        TvCloudLeaseStream.resolveLease(leaseId, requestHeaders)

    @JvmStatic
    fun clearAllLeases() {
        LEASES.clear()
    }

    @Volatile
    private var cachedHardwareAvc4k60: Boolean? = null

    /**
     * Checks whether this device advertises a hardware H.264/AVC decoder capable of 4K@60fps
     * (Level 5.2). Many Android TV SoCs (e.g. Amlogic T962X/S905X) support 4K@60fps in HEVC/H.265
     * hardware but cap H.264/AVC hardware at 4K@30fps, causing severe frame drops on Quark's
     * H.264-transcoded 4K@60fps "智能" streams.
     */
    @JvmStatic
    fun deviceSupportsHardwareAvc4k60(): Boolean {
        val cached = cachedHardwareAvc4k60
        if (cached != null) return cached
        var supported = true
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            val infos = list.codecInfos
            if (infos != null && infos.isNotEmpty()) {
                var foundHwAvc = false
                var hwSupports4k60 = false
                for (info in infos) {
                    if (info == null || info.isEncoder) continue
                    val name = info.name?.lowercase(Locale.ROOT) ?: ""
                    if (name.startsWith("omx.google.") || name.startsWith("c2.android.")) continue
                    for (type in info.supportedTypes) {
                        if (!"video/avc".equals(type, ignoreCase = true)) continue
                        foundHwAvc = true
                        val caps = info.getCapabilitiesForType(type)
                        val vc = caps?.videoCapabilities
                        if (vc != null && vc.areSizeAndRateSupported(3840, 1616, 60.0)) {
                            hwSupports4k60 = true
                            break
                        }
                    }
                    if (hwSupports4k60) break
                }
                if (foundHwAvc) {
                    supported = hwSupports4k60
                }
            }
        } catch (_: Throwable) {
            supported = true
        }
        cachedHardwareAvc4k60 = supported
        return supported
    }

    @JvmStatic
    fun shouldPreferOriginalOverTranscoded4k(
        topTranscoded: JSONObject?,
        hwSupportsAvc4k60: Boolean,
    ): Boolean = KinoCmsUrlRules.shouldPreferOriginalOverTranscoded4k(topTranscoded, hwSupportsAvc4k60)

    @JvmStatic
    fun registerLease(
        upstreamUrl: String,
        mediaHeaders: Map<String, String>?,
        cookieDomainSuffix: String?,
        guard: AccessGuard?,
    ): String {
        if (LEASES.size >= MAX_LEASES) {
            val now = System.currentTimeMillis()
            val it = LEASES.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (now > e.value.expiresAtMs ||
                    (e.value.guard != null && !e.value.guard.isCurrent())
                ) {
                    it.remove()
                }
            }
            while (LEASES.size >= MAX_LEASES) {
                var oldestKey: String? = null
                var oldestExp = Long.MAX_VALUE
                for ((k, v) in LEASES) {
                    if (v.expiresAtMs < oldestExp) {
                        oldestExp = v.expiresAtMs
                        oldestKey = k
                    }
                }
                if (oldestKey == null) break
                LEASES.remove(oldestKey)
            }
        }
        val lease = StreamLease(upstreamUrl, mediaHeaders, cookieDomainSuffix, guard)
        LEASES[lease.id] = lease
        return LocalProxy.rewrite("http://127.0.0.1:9978/proxy?do=$ACTION&lease=${lease.id}")
    }

    @JvmStatic
    fun copyHeaderIfPresent(conn: HttpURLConnection, out: MutableMap<String, String>, name: String) {
        val value = conn.getHeaderField(name)
        if (!value.isNullOrBlank()) {
            out[name] = value.trim()
        }
    }

    // ---- Quark API helpers ----

    private fun quarkOkData(response: HttpRes): JSONObject? {
        val json = parseJsonSafe(response.body)
        return if (response.code == 200 &&
            json != null &&
            json.optInt("status", 200) == 200 &&
            json.optInt("code", 0) == 0
        ) {
            json.optJSONObject("data")
        } else {
            null
        }
    }

    @Throws(CloudAuthExpiredException::class)
    private fun checkQuarkAuthFailure(response: HttpRes) {
        val json = parseJsonSafe(response.body)
        val status = json?.optInt("status", 200) ?: 200
        val code = json?.optInt("code", 0) ?: 0
        if (response.code == 401 || status == 401 || code == 31001) {
            throw CloudAuthExpiredException("夸克网盘授权已失效，请在「网盘登录」重新扫码并同步")
        }
    }

    private fun extractSavedQuarkFid(data: JSONObject?): String {
        if (data == null) return ""
        val saveAs = data.optJSONObject("save_as")
        if (saveAs != null) {
            val fids = saveAs.optJSONArray("save_as_top_fids")
            if (fids != null && fids.length() > 0) {
                val f = fids.optString(0, "").trim()
                if (f.isNotEmpty()) return f
            }
        }
        val taskResp = data.optJSONObject("task_resp")
        if (taskResp != null) {
            return extractSavedQuarkFid(taskResp.optJSONObject("data"))
        }
        return ""
    }

    @Throws(IOException::class, JSONException::class)
    private fun ensureQuarkTempFolder(
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        for (page in 1..10) {
            if (!guard.isCurrent()) break
            val url =
                "$QUARK_DRIVE_BASE/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=0&_page=$page" +
                    "&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies)
            checkQuarkAuthFailure(res)
            val data = quarkOkData(res)
            val rows = data?.optJSONArray("list") ?: break
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                if (isDir && TEMP_FOLDER_NAME == row.optString("file_name", "")) {
                    val fid = row.optString("fid", "").trim()
                    if (fid.isNotEmpty()) return fid
                }
            }
            if (rows.length() < 100) break
        }
        if (!guard.isCurrent()) return ""
        val createUrl = "$QUARK_DRIVE_BASE/1/clouddrive/file?pr=ucpro&fr=pc"
        val createBody =
            JSONObject()
                .put("pdir_fid", "0")
                .put("file_name", TEMP_FOLDER_NAME)
                .put("dir_path", "")
                .put("dir_init_lock", false)
        val created =
            httpRequest("POST", createUrl, quarkCookieHeaders(cookies, true), createBody.toString(), cookies)
        checkQuarkAuthFailure(created)
        val data = quarkOkData(created)
        return data?.optString("fid", "")?.trim() ?: ""
    }

    private fun trimQuarkTempFolderBestEffort(
        tempDirFid: String?,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ) {
        if (tempDirFid.isNullOrEmpty() || !guard.isCurrent()) return
        try {
            val url =
                "$QUARK_DRIVE_BASE/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=${urlEncode(tempDirFid)}" +
                    "&_page=1&_size=50&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies)
            val data = quarkOkData(res)
            val rows = data?.optJSONArray("list")
            if (rows == null || rows.length() == 0) return
            var totalSize = 0L
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i)
                if (row != null) totalSize += max(0L, row.optLong("size", 0L))
            }
            val keepCount = if (totalSize > 1_500_000_000L) 0 else 1
            if (rows.length() <= keepCount) return
            val toDelete = JSONArray()
            for (i in keepCount until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val f = row.optString("fid", "").trim()
                if (f.isNotEmpty()) toDelete.put(f)
            }
            if (toDelete.length() == 0) return
            val delUrl = "$QUARK_DRIVE_BASE/1/clouddrive/file/delete?pr=ucpro&fr=pc"
            val delBody =
                JSONObject()
                    .put("action_type", 2)
                    .put("filelist", toDelete)
                    .put("exclude_fids", JSONArray())
            httpRequest("POST", delUrl, quarkCookieHeaders(cookies, true), delBody.toString(), cookies)
        } catch (_: Exception) {
        }
    }

    private fun findSavedFileInTempFolder(
        tempDirFid: String?,
        expectedSize: Long,
        savedAfterMs: Long,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        if (tempDirFid.isNullOrEmpty() || !guard.isCurrent()) return ""
        try {
            val url =
                "$QUARK_DRIVE_BASE/1/clouddrive/file/sort?pr=ucpro&fr=pc&pdir_fid=${urlEncode(tempDirFid)}" +
                    "&_page=1&_size=20&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies)
            val data = quarkOkData(res)
            val rows = data?.optJSONArray("list") ?: return ""
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                if (isDir) continue
                val rowFid = row.optString("fid", "").trim()
                if (rowFid.isEmpty()) continue
                val actualSize = row.optLong("size", 0L)
                val updatedAt = row.optLong("updated_at", row.optLong("created_at", 0L))
                if (expectedSize > 0L) {
                    if (actualSize == expectedSize) return rowFid
                } else if (updatedAt >= savedAfterMs - 5000L) {
                    return rowFid
                }
            }
        } catch (_: Exception) {
        }
        return ""
    }

    @Throws(IOException::class, JSONException::class)
    private fun saveQuarkShareFile(
        shareId: String,
        fid: String,
        stoken: String,
        fileToken: String,
        parentFid: String?,
        tempDirFid: String,
        expectedSize: Long,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        if (!guard.isCurrent()) return ""
        val saveStartedMs = System.currentTimeMillis()
        val saveUrl = "$QUARK_DRIVE_BASE/1/clouddrive/share/sharepage/save?pr=ucpro&fr=pc"
        val body =
            JSONObject()
                .put("fid_list", JSONArray().put(fid))
                .put("fid_token_list", JSONArray().put(fileToken))
                .put("to_pdir_fid", tempDirFid)
                .put("pwd_id", shareId)
                .put("stoken", stoken)
                .put("pdir_fid", if (parentFid.isNullOrEmpty()) "0" else parentFid)
                .put("scene", "link")
        val res = httpRequest("POST", saveUrl, quarkCookieHeaders(cookies, true), body.toString(), cookies)
        checkQuarkAuthFailure(res)
        val data = quarkOkData(res) ?: return ""
        val taskId = data.optString("task_id", "").trim()
        val finishedImmediately = data.optBoolean("finish", false) || taskId.isEmpty()
        var owned = if (finishedImmediately) extractSavedQuarkFid(data) else ""
        if (owned.isEmpty() && taskId.isNotEmpty()) {
            for (i in 0 until 15) {
                if (!guard.isCurrent()) break
                val taskUrl =
                    "$QUARK_DRIVE_BASE/1/clouddrive/task?pr=ucpro&fr=pc&task_id=${urlEncode(taskId)}&retry_index=$i"
                val taskRes = httpRequest("GET", taskUrl, quarkCookieHeaders(cookies, false), null, cookies)
                checkQuarkAuthFailure(taskRes)
                val taskData = quarkOkData(taskRes)
                val status = taskData?.optInt("status", -1) ?: -1
                if (status == 2) {
                    owned = extractSavedQuarkFid(taskData)
                    if (owned.isEmpty()) {
                        owned =
                            findSavedFileInTempFolder(
                                tempDirFid,
                                expectedSize,
                                saveStartedMs,
                                cookies,
                                guard,
                            )
                    }
                    break
                }
                if (status != 0 && status != 1) break
                if (i < 14) {
                    try {
                        Thread.sleep(350L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return ""
                    }
                }
            }
        }
        return owned
    }

    @Throws(IOException::class, JSONException::class)
    private fun refreshQuarkShareFile(
        spec: QuarkShareSpec,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): ResolvedShareFile? {
        if (!guard.isCurrent()) return null
        val tokenUrl = "$QUARK_DRIVE_BASE/1/clouddrive/share/sharepage/token?pr=ucpro&fr=pc&uc_param_str="
        val tokenBody =
            JSONObject()
                .put("pwd_id", spec.shareId)
                .put("passcode", spec.passcode)
        val tokenRes =
            httpRequest("POST", tokenUrl, quarkCookieHeaders(cookies, true), tokenBody.toString(), cookies)
        checkQuarkAuthFailure(tokenRes)
        val tokenData = quarkOkData(tokenRes)
        val stoken = tokenData?.optString("stoken", "")?.trim() ?: ""
        if (stoken.isEmpty()) return null

        val queue = ArrayDeque<String>()
        val visited = HashSet<String>()
        val initialParent = spec.pdirFid.ifEmpty { "0" }
        queue.add(initialParent)
        visited.add(initialParent)
        if ("0" != initialParent) {
            queue.add("0")
            visited.add("0")
        }

        var foldersChecked = 0
        while (queue.isNotEmpty() && foldersChecked < 16 && guard.isCurrent()) {
            val dirFid = queue.poll() ?: break
            foldersChecked++
            for (page in 1..3) {
                if (!guard.isCurrent()) break
                val url =
                    "$QUARK_DRIVE_BASE/1/clouddrive/share/sharepage/detail?pr=ucpro&fr=pc&uc_param_str=" +
                        "&pwd_id=${urlEncode(spec.shareId)}" +
                        "&stoken=${urlEncode(stoken)}" +
                        "&pdir_fid=${urlEncode(dirFid)}" +
                        "&_page=$page&_size=100&_fetch_banner=0&_fetch_share=0&_fetch_total=1"
                val res = httpRequest("GET", url, quarkCookieHeaders(cookies, false), null, cookies)
                checkQuarkAuthFailure(res)
                val data = quarkOkData(res)
                val list = data?.optJSONArray("list")
                if (list == null || list.length() == 0) break
                for (i in 0 until list.length()) {
                    val row = list.optJSONObject(i) ?: continue
                    val rowFid = row.optString("fid", "").trim()
                    if (rowFid.isEmpty()) continue
                    val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                    if (isDir) {
                        if (visited.size < 24 && visited.add(rowFid)) {
                            queue.add(rowFid)
                        }
                        continue
                    }
                    val matched =
                        spec.fid == rowFid ||
                            (spec.allowTokenSwap && spec.fileToken.isNotEmpty() && spec.fileToken == rowFid)
                    if (!matched) continue
                    val actualSize = row.optLong("size", 0L)
                    if (spec.expectedSize > 0L && actualSize > 0L && actualSize != spec.expectedSize) {
                        return null
                    }
                    val token = row.optString("share_fid_token", "").trim()
                    if (token.isEmpty()) return null
                    return ResolvedShareFile(rowFid, stoken, token, dirFid)
                }
                if (list.length() < 100) break
            }
        }
        return null
    }

    // ---- UC API helpers ----

    private fun ucOkData(response: HttpRes): JSONObject? {
        val json = parseJsonSafe(response.body)
        return if (response.code == 200 &&
            json != null &&
            json.optInt("status", 200) == 200 &&
            json.optInt("code", 0) == 0
        ) {
            json.optJSONObject("data")
        } else {
            null
        }
    }

    @Throws(CloudAuthExpiredException::class)
    private fun checkUcAuthFailure(response: HttpRes) {
        val json = parseJsonSafe(response.body)
        val status = json?.optInt("status", 200) ?: 200
        val code = json?.optInt("code", 0) ?: 0
        if (response.code == 401 || status == 401 || code == 31001) {
            throw CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步")
        }
    }

    @Throws(IOException::class, JSONException::class)
    private fun ensureUcTempFolder(
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        for (page in 1..10) {
            if (!guard.isCurrent()) break
            val url =
                "$UC_API_BASE/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid=0&_page=$page" +
                    "&_size=100&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies)
            checkUcAuthFailure(res)
            val data = ucOkData(res)
            val rows = data?.optJSONArray("list") ?: break
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                if (isDir && TEMP_FOLDER_NAME == row.optString("file_name", "")) {
                    val fid = row.optString("fid", "").trim()
                    if (fid.isNotEmpty()) return fid
                }
            }
            if (rows.length() < 100) break
        }
        if (!guard.isCurrent()) return ""
        val createUrl = "$UC_API_BASE/1/clouddrive/file?pr=UCBrowser&fr=pc"
        val createBody =
            JSONObject()
                .put("pdir_fid", "0")
                .put("file_name", TEMP_FOLDER_NAME)
                .put("dir_path", "")
                .put("dir_init_lock", false)
        val created =
            httpRequest("POST", createUrl, ucHeaders(cookies, true), createBody.toString(), cookies)
        checkUcAuthFailure(created)
        val data = ucOkData(created)
        return data?.optString("fid", "")?.trim() ?: ""
    }

    private fun trimUcTempFolderBestEffort(
        tempDirFid: String?,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ) {
        if (tempDirFid.isNullOrEmpty() || !guard.isCurrent()) return
        try {
            val url =
                "$UC_API_BASE/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid=${urlEncode(tempDirFid)}" +
                    "&_page=1&_size=50&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies)
            val data = ucOkData(res)
            val rows = data?.optJSONArray("list")
            if (rows == null || rows.length() == 0) return
            var totalSize = 0L
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i)
                if (row != null) totalSize += max(0L, row.optLong("size", 0L))
            }
            val keepCount = if (totalSize > 1_500_000_000L) 0 else 1
            if (rows.length() <= keepCount) return
            val toDelete = JSONArray()
            for (i in keepCount until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val f = row.optString("fid", "").trim()
                if (f.isNotEmpty()) toDelete.put(f)
            }
            if (toDelete.length() == 0) return
            val delUrl = "$UC_API_BASE/1/clouddrive/file/delete?pr=UCBrowser&fr=pc"
            val delBody =
                JSONObject()
                    .put("action_type", 2)
                    .put("filelist", toDelete)
                    .put("exclude_fids", JSONArray())
            httpRequest("POST", delUrl, ucHeaders(cookies, true), delBody.toString(), cookies)
        } catch (_: Exception) {
        }
    }

    private fun findSavedUcFileInTempFolder(
        tempDirFid: String?,
        expectedSize: Long,
        savedAfterMs: Long,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        if (tempDirFid.isNullOrEmpty() || !guard.isCurrent()) return ""
        try {
            val url =
                "$UC_API_BASE/1/clouddrive/file/sort?pr=UCBrowser&fr=pc&pdir_fid=${urlEncode(tempDirFid)}" +
                    "&_page=1&_size=20&_fetch_total=1&_fetch_sub_dirs=0&_sort=file_type:asc,updated_at:desc"
            val res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies)
            val data = ucOkData(res)
            val rows = data?.optJSONArray("list") ?: return ""
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                if (isDir) continue
                val rowFid = row.optString("fid", "").trim()
                if (rowFid.isEmpty()) continue
                val actualSize = row.optLong("size", 0L)
                val updatedAt = row.optLong("updated_at", row.optLong("created_at", 0L))
                if (expectedSize > 0L) {
                    if (actualSize == expectedSize) return rowFid
                } else if (updatedAt >= savedAfterMs - 5000L) {
                    return rowFid
                }
            }
        } catch (_: Exception) {
        }
        return ""
    }

    @Throws(IOException::class, JSONException::class)
    private fun saveUcShareFile(
        shareId: String,
        fid: String,
        stoken: String,
        fileToken: String,
        parentFid: String?,
        tempDirFid: String,
        expectedSize: Long,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): String {
        if (!guard.isCurrent()) return ""
        val saveStartedMs = System.currentTimeMillis()
        val saveUrl = "$UC_API_BASE/1/clouddrive/share/sharepage/save?pr=UCBrowser&fr=pc"
        val body =
            JSONObject()
                .put("fid_list", JSONArray().put(fid))
                .put("fid_token_list", JSONArray().put(fileToken))
                .put("to_pdir_fid", tempDirFid)
                .put("pwd_id", shareId)
                .put("stoken", stoken)
                .put("pdir_fid", if (parentFid.isNullOrEmpty()) "0" else parentFid)
                .put("scene", "link")
        val res = httpRequest("POST", saveUrl, ucHeaders(cookies, true), body.toString(), cookies)
        checkUcAuthFailure(res)
        val data = ucOkData(res)
        if (data == null) {
            val errJson = parseJsonSafe(res.body)
            AppLog.w(
                "CloudPlayback",
                "UC share save failed: http=${res.code} status=${errJson?.optInt("status", -1) ?: -1}" +
                    " code=${errJson?.optInt("code", -1) ?: -1}",
            )
            return ""
        }
        val taskId = data.optString("task_id", "").trim()
        val finishedImmediately = data.optBoolean("finish", false) || taskId.isEmpty()
        var owned = if (finishedImmediately) extractSavedQuarkFid(data) else ""
        if (owned.isEmpty() && taskId.isNotEmpty()) {
            for (i in 0 until 15) {
                if (!guard.isCurrent()) break
                val taskUrl =
                    "$UC_API_BASE/1/clouddrive/task?pr=UCBrowser&fr=pc&task_id=${urlEncode(taskId)}&retry_index=$i"
                val taskRes = httpRequest("GET", taskUrl, ucHeaders(cookies, false), null, cookies)
                checkUcAuthFailure(taskRes)
                val taskData = ucOkData(taskRes)
                val status = taskData?.optInt("status", -1) ?: -1
                if (status == 2) {
                    owned = extractSavedQuarkFid(taskData)
                    if (owned.isEmpty()) {
                        owned =
                            findSavedUcFileInTempFolder(
                                tempDirFid,
                                expectedSize,
                                saveStartedMs,
                                cookies,
                                guard,
                            )
                    }
                    break
                }
                if (status != 0 && status != 1) break
                if (i < 14) {
                    try {
                        Thread.sleep(350L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return ""
                    }
                }
            }
        }
        return owned
    }

    @Throws(IOException::class, JSONException::class)
    private fun tryResolveUcDualTvOpenApiJson(
        fid: String,
        shareId: String,
        shareToken: String,
        fileToken: String,
        pdirFid: String,
        passcode: String,
        expectedSize: Long,
        cookies: MutableMap<String, String>,
        grantedUcTvToken: String,
        tvGuard: AccessGuard,
    ): String? {
        val tempDirFid = ensureUcTempFolder(cookies, tvGuard)
        if (tempDirFid.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w("CloudPlayback", "UC dual-mode aborted: tempDirFid empty")
            return null
        }
        trimUcTempFolderBestEffort(tempDirFid, cookies, tvGuard)

        var ownedFid = ""
        if (shareToken.isNotEmpty() && fileToken.isNotEmpty()) {
            ownedFid =
                saveUcShareFile(
                    shareId,
                    fid,
                    shareToken,
                    fileToken,
                    pdirFid,
                    tempDirFid,
                    expectedSize,
                    cookies,
                    tvGuard,
                )
        }
        if (ownedFid.isEmpty() && tvGuard.isCurrent()) {
            val refreshed = refreshUcShareFile(shareId, fid, pdirFid, passcode, cookies, tvGuard)
            if (refreshed != null && tvGuard.isCurrent()) {
                ownedFid =
                    saveUcShareFile(
                        shareId,
                        refreshed.fid,
                        refreshed.stoken,
                        refreshed.fileToken,
                        refreshed.parentFid,
                        tempDirFid,
                        expectedSize,
                        cookies,
                        tvGuard,
                    )
            }
        }
        if (ownedFid.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w("CloudPlayback", "UC dual-mode aborted: ownedFid empty")
            return null
        }

        val tvMediaHeaders = LinkedHashMap<String, String>()
        tvMediaHeaders["User-Agent"] = TvUcTvOpenApi.TV_UA
        val pairs = ArrayList<String>()

        val dlPayload = TvUcTvOpenApi.requestTvFile("download", ownedFid, grantedUcTvToken)
        var dlUrl = normalizeHttpsUrl(TvUcTvOpenApi.extractDownloadUrl(dlPayload, expectedSize))

        val streamPayload = TvUcTvOpenApi.requestTvFile("streaming", ownedFid, grantedUcTvToken)
        val variants = TvUcTvOpenApi.extractStreamingVariants(streamPayload)

        val skipNagDownload =
            !dlUrl.isNullOrEmpty() &&
                variants.isNotEmpty() &&
                isUcNonVipNagClipUrl(dlUrl, tvMediaHeaders, expectedSize)
        if (skipNagDownload) {
            AppLog.i(
                "CloudPlayback",
                "Skipped UC TV non-VIP nag clip on download; promoting streaming variant",
            )
            dlUrl = null
        }
        if (!dlUrl.isNullOrEmpty() && tvGuard.isCurrent()) {
            pairs.add("UC TV 原画")
            pairs.add(registerLease(dlUrl, tvMediaHeaders, "", tvGuard))
        }
        var anyDirectHls = false
        for (v in variants) {
            val u = normalizeHttpsUrl(v.url)
            if (u == null || !tvGuard.isCurrent()) continue
            pairs.add(v.label)
            if (isHlsStreamUrl(u)) {
                pairs.add(u)
                anyDirectHls = true
            } else {
                pairs.add(registerLease(u, tvMediaHeaders, "", tvGuard))
            }
        }
        if (pairs.isEmpty() || !tvGuard.isCurrent()) {
            AppLog.w("CloudPlayback", "UC dual-mode aborted: TV OpenAPI returned 0 playable streams")
            return null
        }

        val result = JSONObject()
        result.put("parse", 0)
        if (anyDirectHls) {
            result.put("header", JSONObject().put("User-Agent", TvUcTvOpenApi.TV_UA))
        }
        if (pairs.size == 2) {
            result.put("url", pairs[1])
        } else {
            val arr = JSONArray()
            for (s in pairs) arr.put(s)
            result.put("url", arr)
        }
        AppLog.i(
            "CloudPlayback",
            "TV UC dual-mode OpenAPI resolved directly (${pairs.size / 2} variants, first=${pairs[0]}${if (anyDirectHls) ", hls" else ""})",
        )
        return result.toString()
    }

    @JvmStatic
    fun isHlsStreamUrl(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val lower = url.lowercase(Locale.ROOT)
        val q = lower.indexOf('?')
        val path = if (q >= 0) lower.substring(0, q) else lower
        return path.endsWith(".m3u8") ||
            path.contains(".m3u8/") ||
            lower.contains("format=m3u8") ||
            lower.contains("type=m3u8")
    }

    @JvmStatic
    fun isUcNonVipNagClipUrl(
        targetUrl: String?,
        headers: Map<String, String>?,
        expectedSize: Long,
    ): Boolean = KinoCloudShareSpecParser.isUcNonVipNagClipUrl(targetUrl, headers, expectedSize)

    @Throws(IOException::class, JSONException::class)
    private fun fetchUcShareDownloadUrl(
        fid: String,
        shareId: String,
        shareToken: String,
        fileToken: String,
        expectedSize: Long,
        cookies: MutableMap<String, String>,
    ): String {
        val url = "$UC_API_BASE/1/clouddrive/file/download?entry=ft&fr=pc&pr=UCBrowser"
        val body =
            JSONObject()
                .put("fids", JSONArray().put(fid))
                .put("pwd_id", shareId)
                .put("stoken", shareToken)
                .put("fids_token", JSONArray().put(fileToken))
        val res = httpRequest("POST", url, ucHeaders(cookies, true), body.toString(), cookies)
        val json = parseJsonSafe(res.body)
        if (res.code == 401 ||
            (json != null && (json.optInt("status", 200) == 401 || json.optInt("code", 0) == 31001))
        ) {
            throw CloudAuthExpiredException("UC 网盘授权已失效，请在「网盘登录」重新扫码并同步")
        }
        if (res.code != 200 ||
            json == null ||
            json.optInt("code", 0) != 0 ||
            json.optInt("status", 200) != 200
        ) {
            return ""
        }
        val data = json.optJSONArray("data")
        val first = if (data != null && data.length() == 1) data.optJSONObject(0) else null
        if (first == null) return ""
        if ("ffc6341c056de41cf4ab95343d9c22fe".equals(first.optString("md5", ""), ignoreCase = true)) {
            return ""
        }
        val returnedFid = if (first.isNull("fid")) "" else first.optString("fid", "").trim()
        if (returnedFid.isNotEmpty() && fid != returnedFid) return ""
        val actualSize = first.optLong("size", 0L)
        if (actualSize > 0L && expectedSize > 0L && actualSize != expectedSize) return ""
        return first.optString("download_url", "").trim()
    }

    @Throws(IOException::class, JSONException::class)
    private fun refreshUcShareFile(
        shareId: String,
        fid: String,
        pdirFid: String?,
        passcode: String?,
        cookies: MutableMap<String, String>,
        guard: AccessGuard,
    ): ResolvedShareFile? {
        val base = "$UC_API_BASE/1/clouddrive/share/sharepage/"
        val query = "?pr=UCBrowser&fr=pc"
        val body =
            JSONObject()
                .put("pwd_id", shareId)
                .put("passcode", passcode ?: "")
        val tokenRes =
            httpRequest("POST", "${base}token$query", ucHeaders(cookies, true), body.toString(), cookies)
        val tokenJson = parseJsonSafe(tokenRes.body)
        val tokenData =
            if (tokenRes.code == 200 && tokenJson != null && tokenJson.optInt("code", 0) == 0) {
                tokenJson.optJSONObject("data")
            } else {
                null
            }
        val stoken = tokenData?.optString("stoken", "")?.trim() ?: ""
        if (stoken.isEmpty()) return null
        val queue = ArrayDeque<String>()
        val visited = HashSet<String>()
        val initialParent = if (pdirFid.isNullOrEmpty()) "0" else pdirFid
        queue.add(initialParent)
        visited.add(initialParent)
        if ("0" != initialParent) {
            queue.add("0")
            visited.add("0")
        }
        var foldersChecked = 0
        while (queue.isNotEmpty() && foldersChecked < 16 && guard.isCurrent()) {
            val dirFid = queue.poll() ?: break
            foldersChecked++
            for (page in 1..3) {
                if (!guard.isCurrent()) break
                val url =
                    "${base}detail$query" +
                        "&pwd_id=${urlEncode(shareId)}" +
                        "&stoken=${urlEncode(stoken)}" +
                        "&pdir_fid=${urlEncode(dirFid)}" +
                        "&_page=$page&_size=100&_fetch_banner=0&_fetch_share=0&_fetch_total=1"
                val res = httpRequest("GET", url, ucHeaders(cookies, false), null, cookies)
                val json = parseJsonSafe(res.body)
                val data =
                    if (res.code == 200 && json != null && json.optInt("code", 0) == 0) {
                        json.optJSONObject("data")
                    } else {
                        null
                    }
                val list = data?.optJSONArray("list")
                if (list == null || list.length() == 0) break
                for (i in 0 until list.length()) {
                    val row = list.optJSONObject(i) ?: continue
                    val rowFid = row.optString("fid", "").trim()
                    if (rowFid.isEmpty()) continue
                    val isDir = row.optBoolean("dir", false) || row.optInt("file_type", 1) == 0
                    if (isDir) {
                        if (visited.size < 24 && visited.add(rowFid)) {
                            queue.add(rowFid)
                        }
                        continue
                    }
                    if (fid == rowFid) {
                        val ft = row.optString("share_fid_token", "").trim()
                        if (ft.isNotEmpty()) return ResolvedShareFile(fid, stoken, ft, dirFid)
                    }
                }
                if (list.length() < 100) break
            }
        }
        return null
    }

    // ---- Shared HTTP / cookie / string utilities ----

    private fun quarkCookieHeaders(
        cookies: Map<String, String>,
        jsonContentType: Boolean,
    ): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["Cookie"] = formatCookieMap(cookies)
        h["User-Agent"] = QUARK_UA
        h["Referer"] = QUARK_REFERER
        h["Accept"] = "application/json"
        if (jsonContentType) h["Content-Type"] = "application/json; charset=UTF-8"
        return h
    }

    private fun ucHeaders(
        cookies: Map<String, String>,
        jsonContentType: Boolean,
    ): Map<String, String> {
        val h = LinkedHashMap<String, String>()
        h["Cookie"] = formatCookieMap(cookies)
        h["User-Agent"] = UC_UA
        h["Referer"] = "$UC_ORIGIN/"
        h["Origin"] = UC_ORIGIN
        h["Accept"] = "application/json"
        if (jsonContentType) h["Content-Type"] = "application/json; charset=UTF-8"
        return h
    }

    private fun buildQuarkMediaHeaders(
        address: String,
        cookies: Map<String, String>,
    ): Map<String, String> {
        val media = LinkedHashMap<String, String>()
        media["User-Agent"] = QUARK_UA
        media["Referer"] = QUARK_REFERER
        try {
            val uri = URI.create(address)
            val host = uri.host?.lowercase(Locale.ROOT) ?: ""
            if (host.endsWith(".quark.cn")) {
                val effectiveCookie = formatCookieMap(cookies)
                if (effectiveCookie.isNotEmpty()) media["Cookie"] = effectiveCookie
            }
        } catch (_: IllegalArgumentException) {
        }
        return media
    }

    @Throws(IOException::class)
    private fun httpRequest(
        method: String,
        urlStr: String,
        headers: Map<String, String>?,
        jsonBody: String?,
        cookieJar: MutableMap<String, String>?,
    ): HttpRes {
        val conn = ProxyAddress.openHttpConnection(URL(urlStr))
        return try {
            conn.requestMethod = method
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.instanceFollowRedirects = true
            if (headers != null) {
                for ((k, v) in headers) {
                    if (v.isNotEmpty()) {
                        conn.setRequestProperty(k, v)
                    }
                }
            }
            if (jsonBody != null) {
                conn.doOutput = true
                val payload = jsonBody.toByteArray(StandardCharsets.UTF_8)
                conn.outputStream.use { os -> os.write(payload) }
            }
            val code = conn.responseCode
            if (cookieJar != null) {
                val respHeaders = conn.headerFields
                if (respHeaders != null) {
                    for ((k, values) in respHeaders) {
                        if (!"Set-Cookie".equals(k, ignoreCase = true) || values == null) continue
                        for (sc in values) {
                            if (sc.isNullOrEmpty()) continue
                            val semi = sc.indexOf(';')
                            val firstPart = (if (semi >= 0) sc.substring(0, semi) else sc).trim()
                            val eq = firstPart.indexOf('=')
                            if (eq > 0) {
                                val ck = firstPart.substring(0, eq).trim()
                                val cv = firstPart.substring(eq + 1).trim()
                                if (ck.isNotEmpty() && cv.isNotEmpty()) cookieJar[ck] = cv
                            }
                        }
                    }
                }
            }
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            if (stream == null) {
                HttpRes(code, "")
            } else {
                stream.use { input ->
                    val baos = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < 2 * 1024 * 1024) {
                        val n = input.read(buf)
                        if (n == -1) break
                        baos.write(buf, 0, n)
                        total += n
                    }
                    HttpRes(code, String(baos.toByteArray(), StandardCharsets.UTF_8))
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    @JvmStatic
    fun parseCookieMap(cookie: String?): Map<String, String> =
        KinoCloudShareCookieAndUrlSupport.parseCookieMap(cookie)

    @JvmStatic
    fun formatCookieMap(cookies: Map<String, String>?): String =
        KinoCloudShareCookieAndUrlSupport.formatCookieMap(cookies)

    private fun cookieValueIgnoreCase(cookies: Map<String, String>, name: String): String =
        KinoCloudShareCookieAndUrlSupport.cookieValueIgnoreCase(cookies, name)

    private fun parseJsonSafe(raw: String?): JSONObject? =
        KinoCloudShareCookieAndUrlSupport.parseJsonSafe(raw)

    private fun normalizeHttpsUrl(address: String?): String? =
        KinoCloudShareCookieAndUrlSupport.normalizeHttpsUrl(address)

    private fun quarkResolutionRank(res: String?): Int =
        KinoCloudShareCookieAndUrlSupport.quarkResolutionRank(res)

    private fun formatQuarkResLabel(res: String?): String =
        KinoCloudShareCookieAndUrlSupport.formatQuarkResLabel(res)

    private fun urlEncode(s: String?): String =
        KinoCloudShareCookieAndUrlSupport.urlEncode(s)

    private fun optNonNullString(obj: JSONObject, vararg keys: String): String =
        KinoCloudShareSpecParser.optNonNullString(obj, *keys)

    private fun decodeUrlTokenIfEncoded(raw: String?): String =
        KinoCloudShareSpecParser.decodeUrlTokenIfEncoded(raw)
}
