package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.pilipala.marcomovie.ImmersivePoster.MAX_DISK_IMAGE_BYTES;
import static com.pilipala.marcomovie.ImmersivePoster.SUB_PROBE_POOL;
import static com.pilipala.marcomovie.ImmersivePoster.extractFourDigitYear;
import static com.pilipala.marcomovie.ImmersivePoster.normalizeForStrictCompare;
import static com.pilipala.marcomovie.ImmersivePoster.normalizeTitleForBackdrop;

/**
 * Extracted Bing wide-landscape fallback scraper and pooled/DoH HTTP artwork transport helpers
 * from {@link ImmersiveMetadataScraper}.
 */
final class ImmersiveScraperBingAndHttpSupport {
    private ImmersiveScraperBingAndHttpSupport() {}

    private static final Pattern BING_WIDE_CARD_PATTERN =
            Pattern.compile(
                    "m=(?:\"(\\{[^\"<>]*?\\})\"|'(\\{[^'<>]*?\\})'|&quot;(\\{[^\"<>]*?\\})&quot;)");
    private static final Pattern BING_WIDE_T_ESC =
            Pattern.compile("&quot;t&quot;\\s*:\\s*&quot;([^&]{2,160})&quot;");
    private static final Pattern BING_WIDE_T_RAW =
            Pattern.compile("\"t\"\\s*:\\s*\"([^\"\\\\]{2,160})\"");
    private static final Pattern BING_WIDE_MURL_ESC =
            Pattern.compile("&quot;murl&quot;\\s*:\\s*&quot;(https?://[^&\"']+)&quot;");
    private static final Pattern BING_WIDE_MURL_RAW =
            Pattern.compile("\"murl\"\\s*:\\s*\"(https?://[^\"'\\\\]+)\"");
    private static final Pattern BING_WIDE_OIP = Pattern.compile("OIP(?:-C)?\\.([A-Za-z0-9_-]+)");
    private static final Pattern BING_PORTRAIT_OIP_SUFFIX =
            Pattern.compile("Ha[KNLMP][A-Za-z0-9]$");
    private static final Pattern BING_NON_ENTERTAINMENT_CAPTION =
            Pattern.compile(
                    "(?i)(?:节气|二十四节气|雨生百谷|春山雨前|春茶|茗茶|茶叶|养生|诗词|古诗|"
                            + "手抄报|模板|素材|设计|海报设计|展板|易拉宝|宣传画|公众号首图|"
                            + "主播|解说|电竞|自拍|头像|个人资料|简历|"
                            + "千图|昵图|包图|花瓣|站酷|红动中国|图怪兽|稿定设计|千库网|摄图网|设图网|"
                            + "美图设计室|Canva可画|壁纸|插画|矢量|PPT|广告图|设计图库|年货节|礼盒|"
                            + "国乒|男篮|女排|国足|世界杯|奥运会|CBA|NBA|主帅|新岗位|正式任命|版主|"
                            + "政协委员|董事长|获刑|港股|汉语成语|成语大全|成语解释|换帅|论坛版主|"
                            + "手游网|全集下载|游戏下载|端游|官方手游)");
    private static final Pattern BING_ENTERTAINMENT_CONTEXT =
            Pattern.compile(
                    "剧|集|电影|电视|海报|剧照|番|动画|动漫|综|片|预告|饰|演|导|独播|开机|杀青|官宣|"
                            + "预约|卫视|视频|腾讯|优酷|爱奇艺|芒果|喜剧|古装|民国|悬疑|新剧|定档|开播|主演");
    private static final Pattern BING_GENERIC_INTRO_PREFIX =
            Pattern.compile(
                    "预告|花絮|剧照|国漫|新剧|电视剧|电影|动漫|动画|喜剧|古装|民国|悬疑|精选|高清|"
                            + "官方|独家|专访|定档|开播|杀青|热播|重磅|精彩|高能|最新|终极");
    private static final Pattern BING_BOOK_QUOTES = Pattern.compile("《([^》]{1,24})》");
    private static final Pattern BING_URL_YEAR_HINT =
            Pattern.compile(
                    "(?i)(?:/|sinakd|sinacn|photo/|item/|uploads/allimg/)(19\\d{2}|20\\d{2})(?:\\d{2,4})?(?:/|s|[-_])");

    /**
     * Pure static parser for Bing China wide HD landscape fallback results. Validates captions
     * against target title, work-form, year, and entertainment context, prefers allowlisted CDN
     * {@code murl}s, and falls back to 1280x720 Bing {@code tse1-mm.cn.bing.net} OIP thumbnails
     * while rejecting portrait OIP IDs and avatar/person URLs.
     */
    static java.util.List<String> parseBingLandscapeCandidates(
            String html, String targetTitle, String targetYear) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (html == null || html.isEmpty() || targetTitle == null || targetTitle.trim().isEmpty()) {
            return out;
        }
        String cleanTitle = normalizeTitleForBackdrop(targetTitle);
        if (cleanTitle.isEmpty()) return out;
        int yearInt = parseYearInt(extractFourDigitYear(targetYear));
        boolean wantMotionComic = targetTitle.contains("动态漫");

        Set<String> primaryUrls = new LinkedHashSet<>();
        Set<String> secondaryUrls = new LinkedHashSet<>();

        Matcher cm = BING_WIDE_CARD_PATTERN.matcher(html);
        while (cm.find()) {
            String cardAttr = cm.group(1);
            if (cardAttr == null) cardAttr = cm.group(2);
            if (cardAttr == null) cardAttr = cm.group(3);
            if (cardAttr == null || cardAttr.isEmpty()) continue;

            String rawCap = extractBingCardField(cardAttr, BING_WIDE_T_ESC, BING_WIDE_T_RAW);
            String rawMurl =
                    TvClearLogoResolver.normalizeCandidateImageUrl(
                            extractBingCardField(cardAttr, BING_WIDE_MURL_ESC, BING_WIDE_MURL_RAW));
            if (!rawMurl.isEmpty()) {
                rawMurl = ImageLoader.upgradePosterUrl(rawMurl, true, true);
            }

            if (!matchesBingLandscapeCaption(rawCap, cleanTitle, yearInt, wantMotionComic, rawMurl)
                    || BING_NON_ENTERTAINMENT_CAPTION.matcher(cardAttr).find()) {
                continue;
            }
            if (!rawMurl.isEmpty() && !TvClearLogoResolver.isPersonOrAvatarImageUrl(rawMurl)) {
                if (TvClearLogoResolver.isAllowedArtworkCdnHost(rawMurl)
                        && !rawMurl.toLowerCase(Locale.ROOT).endsWith(".svg")) {
                    primaryUrls.add(rawMurl);
                }
            }
            Matcher oipMatcher = BING_WIDE_OIP.matcher(cardAttr);
            if (oipMatcher.find()) {
                String fullId = oipMatcher.group(0);
                String coreId = oipMatcher.group(1);
                if (coreId != null && !BING_PORTRAIT_OIP_SUFFIX.matcher(coreId).find()) {
                    secondaryUrls.add(
                            "https://tse1-mm.cn.bing.net/th/id/"
                                    + fullId
                                    + "?w=1280&h=720&c=7&r=0&o=5&pid=1.7");
                }
            }
        }

        Set<String> merged = new LinkedHashSet<>();
        merged.addAll(primaryUrls);
        merged.addAll(secondaryUrls);
        for (String u : merged) {
            out.add(u);
            if (out.size() >= 12) break;
        }
        return out;
    }

    private static String extractBingCardField(String cardAttr, Pattern esc, Pattern raw) {
        Matcher m = esc.matcher(cardAttr);
        String val = null;
        if (m.find()) {
            val = m.group(1);
        } else {
            m = raw.matcher(cardAttr);
            if (m.find()) val = m.group(1);
        }
        if (val == null) return "";
        return KinoScraperTextNormalizer.stripAsciiControl(
                        val.replace("&amp;", "&")
                                .replace("&quot;", "\"")
                                .replace("&#39;", "'")
                                .replace("&lt;", "<")
                                .replace("&gt;", ">"))
                .trim();
    }

    static boolean matchesBingLandscapeCaption(
            String rawCap,
            String cleanTitle,
            int targetYear,
            boolean wantMotionComic,
            String imageUrl) {
        String cap = rawCap == null ? "" : rawCap.trim();
        String title = cleanTitle == null ? "" : cleanTitle.trim();
        if (cap.isEmpty() || title.isEmpty()) return false;
        if (BING_NON_ENTERTAINMENT_CAPTION.matcher(cap).find()) return false;

        boolean capIsMc = cap.contains("动态漫") || cap.contains("漫剧");
        if (capIsMc != wantMotionComic) return false;
        if (!wantMotionComic
                && (cap.contains("有声书") || cap.contains("音频") || cap.contains("荣耀篇"))) {
            return false;
        }

        String normCap = normalizeForStrictCompare(cap);
        String normTitle = normalizeForStrictCompare(title);
        String strippedBase = TvTmdbArtworkClient.stripSeasonQualifier(title);
        String normBase = normalizeForStrictCompare(strippedBase);
        if (normCap.isEmpty() || (normTitle.isEmpty() && normBase.isEmpty())) return false;
        boolean containsTitle =
                (!normTitle.isEmpty() && normCap.contains(normTitle))
                        || (!normBase.isEmpty()
                                && normBase.length() >= 2
                                && normCap.contains(normBase));
        if (!containsTitle) return false;

        // Reject captions quoting a different show in 《...》
        Matcher qm = BING_BOOK_QUOTES.matcher(cap);
        boolean hasQuote = false;
        boolean matchedQuote = false;
        while (qm.find()) {
            String qt = qm.group(1);
            if (qt == null || qt.trim().isEmpty()) continue;
            hasQuote = true;
            String nq = normalizeForStrictCompare(qt);
            if ((!normTitle.isEmpty()
                            && (nq.equals(normTitle)
                                    || nq.contains(normTitle)
                                    || normTitle.contains(nq)))
                    || (!normBase.isEmpty()
                            && normBase.length() >= 2
                            && (nq.equals(normBase)
                                    || nq.contains(normBase)
                                    || normBase.contains(nq)))) {
                matchedQuote = true;
                break;
            }
        }
        if (hasQuote && !matchedQuote) return false;

        // Reject clip captions prefixed by another show name before ':' / '：'
        int colonIdx = -1;
        for (int i = 0; i < cap.length(); i++) {
            char ch = cap.charAt(i);
            if (ch == ':' || ch == '：') {
                colonIdx = i;
                break;
            }
        }
        if (colonIdx >= 2 && colonIdx <= 16) {
            String prefix = cap.substring(0, colonIdx).trim();
            String normPrefix = normalizeForStrictCompare(prefix);
            boolean prefixMatches =
                    (!normTitle.isEmpty()
                                    && (normPrefix.contains(normTitle)
                                            || normTitle.contains(normPrefix)))
                            || (!normBase.isEmpty()
                                    && normBase.length() >= 2
                                    && (normPrefix.contains(normBase)
                                            || normBase.contains(normPrefix)));
            if (!prefixMatches && !BING_GENERIC_INTRO_PREFIX.matcher(prefix).find()) {
                return false;
            }
        }

        // Reject clearly stale-year articles/images when targetYear is known
        if (targetYear > 0) {
            java.util.Set<Integer> years = new java.util.HashSet<>();
            Matcher ym = KinoScraperTextNormalizer.STANDALONE_YEAR_PAT.matcher(cap);
            while (ym.find()) {
                int y = parseYearInt(ym.group(1));
                if (y >= 1980 && y <= 2035) years.add(Integer.valueOf(y));
            }
            if (imageUrl != null && !imageUrl.isEmpty()) {
                Matcher uym = BING_URL_YEAR_HINT.matcher(imageUrl);
                while (uym.find()) {
                    int y = parseYearInt(uym.group(1));
                    if (y >= 1980 && y <= 2035) years.add(Integer.valueOf(y));
                }
            }
            if (!years.isEmpty()) {
                boolean anyCompatible = false;
                boolean allStale = true;
                for (Integer yObj : years) {
                    int y = yObj.intValue();
                    if (y >= targetYear - 1 && y <= targetYear + 3) anyCompatible = true;
                    if (y > targetYear - 2) allStale = false;
                }
                if (!anyCompatible && allStale) return false;
            }
        }

        boolean explicitlyQuoted =
                cap.contains("《" + title + "》")
                        || cap.contains("「" + title + "」")
                        || cap.contains("【" + title + "】")
                        || cap.contains("#" + title + "#")
                        || cap.contains("“" + title + "”");
        boolean hasContext = BING_ENTERTAINMENT_CONTEXT.matcher(cap).find();

        if (title.length() <= 2) {
            if (!hasContext) return false;
            if (!explicitlyQuoted) {
                if (!KinoScraperTextNormalizer.containsStandaloneCjkToken(cap, title)) {
                    return false;
                }
            }
        } else if (title.length() >= 3 && title.length() <= 4 && KinoScraperTextNormalizer.isAllCjk(title)) {
            if (!explicitlyQuoted && !hasContext) return false;
            String lowerUrl = imageUrl == null ? "" : imageUrl.toLowerCase(Locale.ROOT);
            if ((lowerUrl.contains("vpic_cover") || lowerUrl.contains("vpic-cover"))
                    && !explicitlyQuoted) {
                if (!normCap.startsWith(normTitle)
                        || cap.startsWith(title + "！")
                        || cap.startsWith(title + "!")) {
                    return false;
                }
            }
        }
        return true;
    }

    static void collectBingLandscapeFallback(
            String cleanTitle, String cleanYear, Set<String> out) {
        if (cleanTitle == null || cleanTitle.trim().isEmpty()) return;
        boolean wantMc = cleanTitle.contains("动态漫");
        String yearHint = (cleanYear != null && !cleanYear.isEmpty()) ? (cleanYear + " ") : "";
        String[] queries =
                wantMc
                        ? new String[] {
                            "\"" + cleanTitle + "\" 动态漫画 " + yearHint + "剧照",
                            "\"" + cleanTitle + "\" 动态漫画 横版海报"
                        }
                        : new String[] {
                            "\"" + cleanTitle + "\" " + yearHint + "剧照 -动态漫画 -动态漫 -手游 -成语 -模板 -素材",
                            "\"" + cleanTitle + "\" " + yearHint + "横版海报 -动态漫画 -动态漫 -手游 -成语 -模板 -素材"
                        };
        java.util.List<java.util.concurrent.Future<java.util.List<String>>> futs =
                new java.util.ArrayList<>(queries.length);
        for (final String qText : queries) {
            futs.add(
                    SUB_PROBE_POOL.submit(
                            () -> {
                                if (Thread.currentThread().isInterrupted()) {
                                    return java.util.Collections.emptyList();
                                }
                                try {
                                    String url =
                                            "https://cn.bing.com/images/async?q="
                                                    + URLEncoder.encode(qText, "UTF-8")
                                                    + "&first=1&count=20&qft="
                                                    + URLEncoder.encode(
                                                            "+filterui:aspect-wide+filterui:imagesize-large",
                                                            "UTF-8");
                                    String html =
                                            httpGetText(url, "https://cn.bing.com/", false, 1800);
                                    if (html == null || html.isEmpty()) {
                                        return java.util.Collections.emptyList();
                                    }
                                    return parseBingLandscapeCandidates(
                                            html, cleanTitle, cleanYear);
                                } catch (Exception ignored) {
                                    return java.util.Collections.emptyList();
                                }
                            }));
        }
        long deadlineNs =
                System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(2100L);
        try {
            for (java.util.concurrent.Future<java.util.List<String>> f : futs) {
                if (out.size() >= 6 || Thread.currentThread().isInterrupted()) break;
                long remNs = Math.max(40_000_000L, deadlineNs - System.nanoTime());
                try {
                    java.util.List<String> list =
                            f.get(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (list != null) out.addAll(list);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ignored) {
                }
            }
        } finally {
            for (java.util.concurrent.Future<java.util.List<String>> f : futs) {
                if (!f.isDone()) f.cancel(true);
            }
        }
    }

    private static int parseYearInt(String y) {
        return KinoImmersiveFactAndCastSupport.parseYearInt(y);
    }

    private static String normalizeCoverUrl(String raw) {
        return KinoImmersiveFactAndCastSupport.normalizeCoverUrl(raw);
    }

    static String httpGetText(
            String urlStr, String referer, boolean mobileUa, int timeoutMs) {
        if (urlStr == null || urlStr.trim().isEmpty() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        if (TvArtworkHttp.canUsePooledClient(urlStr)) {
            java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
            headers.put(
                    "User-Agent",
                    mobileUa
                            ? "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X)"
                                    + " AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
                                    + " MicroMessenger/8.0.40"
                            : "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML,"
                                    + " like Gecko) Chrome/126.0.0.0 Safari/537.36");
            headers.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (urlStr.contains("bilibili.com")) {
                headers.put("Cookie", ImmersiveMetadataScraper.SESSION_BILI_COOKIE);
                headers.put("Accept", "application/json, text/plain, */*");
            } else if (urlStr.contains("douban.com")) {
                headers.put("Cookie", "bid=" + ImmersiveMetadataScraper.SESSION_DOUBAN_BID);
                headers.put("Accept", "application/json, text/html, */*");
            }
            if (referer != null && !referer.isEmpty()) {
                headers.put("Referer", referer);
            }
            return TvArtworkHttp.getText(urlStr, headers, timeoutMs, timeoutMs, 2 * 1024 * 1024);
        }
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            RequestScope.attach(conn);
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty(
                    "User-Agent",
                    mobileUa
                            ? "Mozilla/5.0 (iPhone; CPU iPhone OS 16_0 like Mac OS X)"
                                    + " AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"
                                    + " MicroMessenger/8.0.40"
                            : "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML,"
                                    + " like Gecko) Chrome/126.0.0.0 Safari/537.36");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
            if (urlStr != null && urlStr.contains("bilibili.com")) {
                conn.setRequestProperty("Cookie", ImmersiveMetadataScraper.SESSION_BILI_COOKIE);
                conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            } else if (urlStr != null && urlStr.contains("douban.com")) {
                conn.setRequestProperty("Cookie", "bid=" + ImmersiveMetadataScraper.SESSION_DOUBAN_BID);
                conn.setRequestProperty("Accept", "application/json, text/html, */*");
            }
            if (referer != null && !referer.isEmpty()) {
                conn.setRequestProperty("Referer", referer);
            }
            try (InputStream in = conn.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 2 * 1024 * 1024) break;
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                RequestScope.detach(conn);
                conn.disconnect();
            }
        }
    }

    static byte[] downloadImageBytes(
            android.content.Context ctx, String urlStr, int timeoutMs) {
        if (urlStr == null || urlStr.trim().isEmpty()) return null;
        String currentUrl = TvTmdbArtworkClient.rewriteImageUrl(ctx, urlStr.trim());
        if (currentUrl.startsWith("//")) currentUrl = "https:" + currentUrl;
        if (currentUrl.contains("img9.doubanio.com")) {
            currentUrl = currentUrl.replace("img9.doubanio.com", "img3.doubanio.com");
        }
        if (TvArtworkHttp.canUsePooledClient(currentUrl)) {
            java.util.Map<String, String> embyHeaders =
                    ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl);
            if (embyHeaders.isEmpty()) {
                java.util.Map<String, String> headers = new java.util.LinkedHashMap<>();
                headers.put(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like"
                                + " Gecko) Chrome/126.0.0.0 Safari/537.36");
                String ref = ImageLoader.defaultArtworkReferer(currentUrl);
                if (!ref.isEmpty()) headers.put("Referer", ref);
                byte[] fast =
                        TvArtworkHttp.getBytes(
                                currentUrl, headers, timeoutMs, timeoutMs, MAX_DISK_IMAGE_BYTES);
                if (fast != null && fast.length >= 128) return fast;
            }
        }
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                boolean useDoh = TvTmdbArtworkClient.shouldUseDohForHost(u.getHost());
                conn =
                        useDoh
                                ? TvTmdbArtworkClient.openDohConnection(
                                        u, true, timeoutMs, timeoutMs)
                                : ProxyAddress.openHttpConnection(u);
                RequestScope.attach(conn);
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like"
                                + " Gecko) Chrome/126.0.0.0 Safari/537.36");
                java.util.Map<String, String> embyHeaders =
                        ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl);
                for (java.util.Map.Entry<String, String> h : embyHeaders.entrySet()) {
                    conn.setRequestProperty(h.getKey(), h.getValue());
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream();
                        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (out.size() + n > 8 * 1024 * 1024) return null;
                        out.write(buf, 0, n);
                    }
                    return out.toByteArray();
                }
            } catch (Exception e) {
                return null;
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn);
                    conn.disconnect();
                }
            }
        }
        return null;
    }
}
