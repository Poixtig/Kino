// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.max

/**
 * Extracted Bing wide-landscape fallback scraper and pooled/DoH HTTP artwork transport helpers
 * from [ImmersiveMetadataScraper].
 */
internal object ImmersiveScraperBingAndHttpSupport {

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148 MicroMessenger/8.0.40"

    private val BING_WIDE_CARD_PATTERN: Pattern = Pattern.compile(
        "m=(?:\"(\\{[^\"<>]*?\\})\"|'(\\{[^'<>]*?\\})'|&quot;(\\{[^\"<>]*?\\})&quot;)",
    )
    private val BING_WIDE_T_ESC: Pattern =
        Pattern.compile("&quot;t&quot;\\s*:\\s*&quot;([^&]{2,160})&quot;")
    private val BING_WIDE_T_RAW: Pattern =
        Pattern.compile("\"t\"\\s*:\\s*\"([^\"\\\\]{2,160})\"")
    private val BING_WIDE_MURL_ESC: Pattern =
        Pattern.compile("&quot;murl&quot;\\s*:\\s*&quot;(https?://[^&\"']+)&quot;")
    private val BING_WIDE_MURL_RAW: Pattern =
        Pattern.compile("\"murl\"\\s*:\\s*\"(https?://[^\"'\\\\]+)\"")
    private val BING_WIDE_OIP: Pattern = Pattern.compile("OIP(?:-C)?\\.([A-Za-z0-9_-]+)")
    private val BING_PORTRAIT_OIP_SUFFIX: Pattern = Pattern.compile("Ha[KNLMP][A-Za-z0-9]$")
    private val BING_NON_ENTERTAINMENT_CAPTION: Pattern = Pattern.compile(
        "(?i)(?:节气|二十四节气|雨生百谷|春山雨前|春茶|茗茶|茶叶|养生|诗词|古诗|" +
            "手抄报|模板|素材|设计|海报设计|展板|易拉宝|宣传画|公众号首图|" +
            "主播|解说|电竞|自拍|头像|个人资料|简历|" +
            "千图|昵图|包图|花瓣|站酷|红动中国|图怪兽|稿定设计|千库网|摄图网|设图网|" +
            "美图设计室|Canva可画|壁纸|插画|矢量|PPT|广告图|设计图库|年货节|礼盒|" +
            "国乒|男篮|女排|国足|世界杯|奥运会|CBA|NBA|主帅|新岗位|正式任命|版主|" +
            "政协委员|董事长|获刑|港股|汉语成语|成语大全|成语解释|换帅|论坛版主|" +
            "手游网|全集下载|游戏下载|端游|官方手游)",
    )
    private val BING_ENTERTAINMENT_CONTEXT: Pattern = Pattern.compile(
        "剧|集|电影|电视|海报|剧照|番|动画|动漫|综|片|预告|饰|演|导|独播|开机|杀青|官宣|" +
            "预约|卫视|视频|腾讯|优酷|爱奇艺|芒果|喜剧|古装|民国|悬疑|新剧|定档|开播|主演",
    )
    private val BING_GENERIC_INTRO_PREFIX: Pattern = Pattern.compile(
        "预告|花絮|剧照|国漫|新剧|电视剧|电影|动漫|动画|喜剧|古装|民国|悬疑|精选|高清|" +
            "官方|独家|专访|定档|开播|杀青|热播|重磅|精彩|高能|最新|终极",
    )
    private val BING_BOOK_QUOTES: Pattern = Pattern.compile("《([^》]{1,24})》")
    private val BING_URL_YEAR_HINT: Pattern = Pattern.compile(
        "(?i)(?:/|sinakd|sinacn|photo/|item/|uploads/allimg/)(19\\d{2}|20\\d{2})(?:\\d{2,4})?(?:/|s|[-_])",
    )

    /**
     * Pure static parser for Bing China wide HD landscape fallback results. Validates captions
     * against target title, work-form, year, and entertainment context, prefers allowlisted CDN
     * `murl`s, and falls back to 1280x720 Bing `tse1-mm.cn.bing.net` OIP thumbnails while
     * rejecting portrait OIP IDs and avatar/person URLs.
     */
    @JvmStatic
    fun parseBingLandscapeCandidates(
        html: String?,
        targetTitle: String?,
        targetYear: String?,
    ): List<String> {
        val out = ArrayList<String>()
        if (html.isNullOrEmpty() || targetTitle == null || targetTitle.trim().isEmpty()) {
            return out
        }
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(targetTitle)
        if (cleanTitle.isEmpty()) return out
        val yearInt = parseYearInt(ImmersivePoster.extractFourDigitYear(targetYear))
        val wantMotionComic = targetTitle.contains("动态漫")

        val primaryUrls = LinkedHashSet<String>()
        val secondaryUrls = LinkedHashSet<String>()

        val cm = BING_WIDE_CARD_PATTERN.matcher(html)
        while (cm.find()) {
            val cardAttr = cm.group(1) ?: cm.group(2) ?: cm.group(3)
            if (cardAttr.isNullOrEmpty()) continue

            val rawCap = extractBingCardField(cardAttr, BING_WIDE_T_ESC, BING_WIDE_T_RAW)
            var rawMurl = TvClearLogoResolver.normalizeCandidateImageUrl(
                extractBingCardField(cardAttr, BING_WIDE_MURL_ESC, BING_WIDE_MURL_RAW),
            )
            if (rawMurl.isNotEmpty()) {
                rawMurl = ImageLoader.upgradePosterUrl(rawMurl, true, true)
            }

            if (!matchesBingLandscapeCaption(rawCap, cleanTitle, yearInt, wantMotionComic, rawMurl) ||
                BING_NON_ENTERTAINMENT_CAPTION.matcher(cardAttr).find()
            ) {
                continue
            }
            if (rawMurl.isNotEmpty() && !TvClearLogoResolver.isPersonOrAvatarImageUrl(rawMurl)) {
                if (TvClearLogoResolver.isAllowedArtworkCdnHost(rawMurl) &&
                    !rawMurl.lowercase(Locale.ROOT).endsWith(".svg")
                ) {
                    primaryUrls.add(rawMurl)
                }
            }
            val oipMatcher = BING_WIDE_OIP.matcher(cardAttr)
            if (oipMatcher.find()) {
                val fullId = oipMatcher.group(0)
                val coreId = oipMatcher.group(1)
                if (coreId != null && !BING_PORTRAIT_OIP_SUFFIX.matcher(coreId).find()) {
                    secondaryUrls.add(
                        "https://tse1-mm.cn.bing.net/th/id/$fullId?w=1280&h=720&c=7&r=0&o=5&pid=1.7",
                    )
                }
            }
        }

        val merged = LinkedHashSet<String>(primaryUrls.size + secondaryUrls.size)
        merged.addAll(primaryUrls)
        merged.addAll(secondaryUrls)
        for (u in merged) {
            out.add(u)
            if (out.size >= 12) break
        }
        return out
    }

    private fun extractBingCardField(cardAttr: String, esc: Pattern, raw: Pattern): String {
        val m1 = esc.matcher(cardAttr)
        val value = if (m1.find()) {
            m1.group(1)
        } else {
            val m2 = raw.matcher(cardAttr)
            if (m2.find()) m2.group(1) else null
        } ?: return ""
        return KinoScraperTextNormalizer.stripAsciiControl(
            value
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">"),
        ).trim()
    }

    @JvmStatic
    fun matchesBingLandscapeCaption(
        rawCap: String?,
        cleanTitle: String?,
        targetYear: Int,
        wantMotionComic: Boolean,
        imageUrl: String?,
    ): Boolean {
        val cap = rawCap?.trim() ?: ""
        val title = cleanTitle?.trim() ?: ""
        if (cap.isEmpty() || title.isEmpty()) return false
        if (BING_NON_ENTERTAINMENT_CAPTION.matcher(cap).find()) return false

        val capIsMc = cap.contains("动态漫") || cap.contains("漫剧")
        if (capIsMc != wantMotionComic) return false
        if (!wantMotionComic &&
            (cap.contains("有声书") || cap.contains("音频") || cap.contains("荣耀篇"))
        ) {
            return false
        }

        val normCap = ImmersivePoster.normalizeForStrictCompare(cap)
        val normTitle = ImmersivePoster.normalizeForStrictCompare(title)
        val strippedBase = TvTmdbArtworkClient.stripSeasonQualifier(title)
        val normBase = ImmersivePoster.normalizeForStrictCompare(strippedBase)
        if (normCap.isEmpty() || (normTitle.isEmpty() && normBase.isEmpty())) return false
        val containsTitle =
            (normTitle.isNotEmpty() && normCap.contains(normTitle)) ||
                (normBase.length >= 2 && normCap.contains(normBase))
        if (!containsTitle) return false

        // Reject captions quoting a different show in 《...》
        val qm = BING_BOOK_QUOTES.matcher(cap)
        var hasQuote = false
        var matchedQuote = false
        while (qm.find()) {
            val qt = qm.group(1)
            if (qt == null || qt.trim().isEmpty()) continue
            hasQuote = true
            val nq = ImmersivePoster.normalizeForStrictCompare(qt)
            if ((normTitle.isNotEmpty() &&
                    (nq == normTitle || nq.contains(normTitle) || normTitle.contains(nq))) ||
                (normBase.length >= 2 &&
                    (nq == normBase || nq.contains(normBase) || normBase.contains(nq)))
            ) {
                matchedQuote = true
                break
            }
        }
        if (hasQuote && !matchedQuote) return false

        // Reject clip captions prefixed by another show name before ':' / '：'
        var colonIdx = -1
        for (i in cap.indices) {
            val ch = cap[i]
            if (ch == ':' || ch == '：') {
                colonIdx = i
                break
            }
        }
        if (colonIdx in 2..16) {
            val prefix = cap.substring(0, colonIdx).trim()
            val normPrefix = ImmersivePoster.normalizeForStrictCompare(prefix)
            val prefixMatches =
                (normTitle.isNotEmpty() &&
                    (normPrefix.contains(normTitle) || normTitle.contains(normPrefix))) ||
                    (normBase.length >= 2 &&
                        (normPrefix.contains(normBase) || normBase.contains(normPrefix)))
            if (!prefixMatches && !BING_GENERIC_INTRO_PREFIX.matcher(prefix).find()) {
                return false
            }
        }

        // Reject clearly stale-year articles/images when targetYear is known
        if (targetYear > 0) {
            val years = HashSet<Int>()
            val ym = KinoScraperTextNormalizer.STANDALONE_YEAR_PAT.matcher(cap)
            while (ym.find()) {
                val y = parseYearInt(ym.group(1))
                if (y in 1980..2035) years.add(y)
            }
            if (!imageUrl.isNullOrEmpty()) {
                val uym = BING_URL_YEAR_HINT.matcher(imageUrl)
                while (uym.find()) {
                    val y = parseYearInt(uym.group(1))
                    if (y in 1980..2035) years.add(y)
                }
            }
            if (years.isNotEmpty()) {
                var anyCompatible = false
                var allStale = true
                for (y in years) {
                    if (y in (targetYear - 1)..(targetYear + 3)) anyCompatible = true
                    if (y > targetYear - 2) allStale = false
                }
                if (!anyCompatible && allStale) return false
            }
        }

        val explicitlyQuoted =
            cap.contains("《$title》") ||
                cap.contains("「$title」") ||
                cap.contains("【$title】") ||
                cap.contains("#$title#") ||
                cap.contains("“$title”")
        val hasContext = BING_ENTERTAINMENT_CONTEXT.matcher(cap).find()

        if (title.length <= 2) {
            if (!hasContext) return false
            if (!explicitlyQuoted &&
                !KinoScraperTextNormalizer.containsStandaloneCjkToken(cap, title)
            ) {
                return false
            }
        } else if (title.length in 3..4 && KinoScraperTextNormalizer.isAllCjk(title)) {
            if (!explicitlyQuoted && !hasContext) return false
            val lowerUrl = imageUrl?.lowercase(Locale.ROOT) ?: ""
            if ((lowerUrl.contains("vpic_cover") || lowerUrl.contains("vpic-cover")) &&
                !explicitlyQuoted
            ) {
                if (!normCap.startsWith(normTitle) ||
                    cap.startsWith("$title！") ||
                    cap.startsWith("$title!")
                ) {
                    return false
                }
            }
        }
        return true
    }

    @JvmStatic
    fun collectBingLandscapeFallback(
        cleanTitle: String?,
        cleanYear: String?,
        out: MutableSet<String>,
    ) {
        if (cleanTitle == null || cleanTitle.trim().isEmpty()) return
        val wantMc = cleanTitle.contains("动态漫")
        val yearHint = if (!cleanYear.isNullOrEmpty()) "$cleanYear " else ""
        val queries = if (wantMc) {
            arrayOf(
                "\"$cleanTitle\" 动态漫画 ${yearHint}剧照",
                "\"$cleanTitle\" 动态漫画 横版海报",
            )
        } else {
            arrayOf(
                "\"$cleanTitle\" ${yearHint}剧照 -动态漫画 -动态漫 -手游 -成语 -模板 -素材",
                "\"$cleanTitle\" ${yearHint}横版海报 -动态漫画 -动态漫 -手游 -成语 -模板 -素材",
            )
        }
        val futs = ArrayList<Future<List<String>>>(queries.size)
        for (qText in queries) {
            try {
                futs.add(
                    ImmersivePoster.SUB_PROBE_POOL.submit(
                        Callable {
                            if (Thread.currentThread().isInterrupted) {
                                return@Callable emptyList<String>()
                            }
                            try {
                                val url =
                                    "https://cn.bing.com/images/async?q=" +
                                        URLEncoder.encode(qText, "UTF-8") +
                                        "&first=1&count=20&qft=" +
                                        URLEncoder.encode(
                                            "+filterui:aspect-wide+filterui:imagesize-large",
                                            "UTF-8",
                                        )
                                val html = httpGetText(url, "https://cn.bing.com/", false, 1800)
                                if (html.isNullOrEmpty()) return@Callable emptyList<String>()
                                parseBingLandscapeCandidates(html, cleanTitle, cleanYear)
                            } catch (_: Exception) {
                                emptyList<String>()
                            }
                        },
                    ),
                )
            } catch (_: RejectedExecutionException) {
                // Pool shutting down; skip remaining fallback probes cleanly.
            }
        }
        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2100L)
        try {
            for (f in futs) {
                if (out.size >= 6 || Thread.currentThread().isInterrupted) break
                val remNs = max(40_000_000L, deadlineNs - System.nanoTime())
                try {
                    val list = f.get(remNs, TimeUnit.NANOSECONDS)
                    if (list != null) out.addAll(list)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                } catch (_: Exception) {
                }
            }
        } finally {
            for (f in futs) {
                if (!f.isDone) f.cancel(true)
            }
        }
    }

    private fun parseYearInt(y: String?): Int = KinoImmersiveFactAndCastSupport.parseYearInt(y)

    @JvmStatic
    fun httpGetText(
        urlStr: String?,
        referer: String?,
        mobileUa: Boolean,
        timeoutMs: Int,
    ): String? {
        if (urlStr == null || urlStr.trim().isEmpty() || Thread.currentThread().isInterrupted) {
            return null
        }
        val ua = if (mobileUa) MOBILE_UA else DESKTOP_UA
        if (TvArtworkHttp.canUsePooledClient(urlStr)) {
            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = ua
            headers["Accept-Language"] = "zh-CN,zh;q=0.9,en;q=0.8"
            if (urlStr.contains("bilibili.com")) {
                headers["Cookie"] = ImmersiveMetadataScraper.SESSION_BILI_COOKIE
                headers["Accept"] = "application/json, text/plain, */*"
            } else if (urlStr.contains("douban.com")) {
                headers["Cookie"] = "bid=${ImmersiveMetadataScraper.SESSION_DOUBAN_BID}"
                headers["Accept"] = "application/json, text/html, */*"
            }
            if (!referer.isNullOrEmpty()) {
                headers["Referer"] = referer
            }
            return TvArtworkHttp.getText(urlStr, headers, timeoutMs, timeoutMs, 2 * 1024 * 1024)
        }
        Cms.ensureApi23RootTrust()
        var conn: HttpURLConnection? = null
        return try {
            conn = ProxyAddress.openHttpConnection(URL(urlStr))
            RequestScope.attach(conn)
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", ua)
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            if (urlStr.contains("bilibili.com")) {
                conn.setRequestProperty("Cookie", ImmersiveMetadataScraper.SESSION_BILI_COOKIE)
                conn.setRequestProperty("Accept", "application/json, text/plain, */*")
            } else if (urlStr.contains("douban.com")) {
                conn.setRequestProperty(
                    "Cookie",
                    "bid=${ImmersiveMetadataScraper.SESSION_DOUBAN_BID}",
                )
                conn.setRequestProperty("Accept", "application/json, text/html, */*")
            }
            if (!referer.isNullOrEmpty()) {
                conn.setRequestProperty("Referer", referer)
            }
            val code = conn.responseCode
            if (code !in 200..299) return null
            conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    if (out.size() + n > 2 * 1024 * 1024) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), StandardCharsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                RequestScope.detach(it)
                it.disconnect()
            }
        }
    }

    @JvmStatic
    fun downloadImageBytes(ctx: Context?, urlStr: String?, timeoutMs: Int): ByteArray? {
        if (urlStr == null || urlStr.trim().isEmpty()) return null
        var currentUrl = TvTmdbArtworkClient.rewriteImageUrl(ctx, urlStr.trim())
        if (currentUrl.startsWith("//")) currentUrl = "https:$currentUrl"
        if (currentUrl.contains("img9.doubanio.com")) {
            currentUrl = currentUrl.replace("img9.doubanio.com", "img3.doubanio.com")
        }
        if (TvArtworkHttp.canUsePooledClient(currentUrl)) {
            val embyHeaders = ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl)
            if (embyHeaders.isEmpty()) {
                val headers = LinkedHashMap<String, String>()
                headers["User-Agent"] = DESKTOP_UA
                val ref = ImageLoader.defaultArtworkReferer(currentUrl)
                if (ref.isNotEmpty()) headers["Referer"] = ref
                val fast = TvArtworkHttp.getBytes(
                    currentUrl,
                    headers,
                    timeoutMs,
                    timeoutMs,
                    ImmersivePoster.MAX_DISK_IMAGE_BYTES,
                )
                if (fast != null && fast.size >= 128) return fast
            }
        }
        Cms.ensureApi23RootTrust()
        for (hop in 0 until 4) {
            var conn: HttpURLConnection? = null
            try {
                val u = URL(currentUrl)
                val useDoh = TvTmdbArtworkClient.shouldUseDohForHost(u.host)
                conn = if (useDoh) {
                    TvTmdbArtworkClient.openDohConnection(u, true, timeoutMs, timeoutMs)
                } else {
                    ProxyAddress.openHttpConnection(u)
                }
                RequestScope.attach(conn)
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", DESKTOP_UA)
                val embyHeaders = ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl)
                for ((k, v) in embyHeaders) {
                    conn.setRequestProperty(k, v)
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders)
                val code = conn.responseCode
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    val loc = conn.getHeaderField("Location")
                    if (loc == null || loc.trim().isEmpty()) return null
                    currentUrl = URL(u, loc.trim()).toString()
                    continue
                }
                if (code !in 200..299) return null
                return conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var n: Int
                    while (input.read(buf).also { n = it } != -1) {
                        if (out.size() + n > 8 * 1024 * 1024) return@use null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
            } catch (_: Exception) {
                return null
            } finally {
                conn?.let {
                    RequestScope.detach(it)
                    it.disconnect()
                }
            }
        }
        return null
    }
}
