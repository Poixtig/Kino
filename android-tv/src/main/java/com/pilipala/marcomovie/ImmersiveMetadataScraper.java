package com.pilipala.marcomovie;

import android.util.LruCache;

import com.pilipala.marcomovie.ImmersivePoster.CastMember;
import com.pilipala.marcomovie.ImmersivePoster.Ratings;
import com.pilipala.marcomovie.ImmersivePoster.SubjectDetails;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.pilipala.marcomovie.ImmersivePoster.MAX_DISK_IMAGE_BYTES;
import static com.pilipala.marcomovie.ImmersivePoster.RATING_POOL;
import static com.pilipala.marcomovie.ImmersivePoster.SUB_PROBE_POOL;
import static com.pilipala.marcomovie.ImmersivePoster.extractDirectDoubanId;
import static com.pilipala.marcomovie.ImmersivePoster.extractFourDigitYear;
import static com.pilipala.marcomovie.ImmersivePoster.extractSequelPrefixBeforeSubtitle;
import static com.pilipala.marcomovie.ImmersivePoster.normalizeForStrictCompare;
import static com.pilipala.marcomovie.ImmersivePoster.normalizeTitleForBackdrop;

/**
 * Modular Douban/Bilibili/Bing metadata, rating, subject details, and verified widescreen artwork
 * scraper extracted from {@link ImmersivePoster} (Phase F3).
 */
final class ImmersiveMetadataScraper {

    private ImmersiveMetadataScraper() {}

    private static final LruCache<String, Double> DOUBAN_RATING_CACHE = new LruCache<>(96);
    private static final LruCache<String, Integer> RT_RATING_CACHE = new LruCache<>(96);
    private static final LruCache<String, Ratings> MEDIA_RATINGS_CACHE = new LruCache<>(128);
    private static final LruCache<String, SubjectDetails> SUBJECT_DETAILS_CACHE =
            new LruCache<>(64);
    static final LruCache<String, java.util.List<DoubanCandidate>> DOUBAN_SUBJECT_CACHE =
            new LruCache<>(96);
    private static final LruCache<String, String> DOUBAN_REXXAR_JSON_CACHE = new LruCache<>(96);
    private static final Object[] DOUBAN_SUBJECT_STRIPES = createLockStripes(32);

    private static Object[] createLockStripes(int count) {
        Object[] stripes = new Object[count];
        for (int i = 0; i < count; i++) {
            stripes[i] = new Object();
        }
        return stripes;
    }
    private static final java.util.concurrent.ConcurrentHashMap<
                    String, java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<Ratings>>>
            INFLIGHT_RATINGS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<
                    String,
                    java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<SubjectDetails>>>
            INFLIGHT_SUBJECT_DETAILS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final String SESSION_DOUBAN_BID = generateDoubanBid();
    private static final String SESSION_BILI_COOKIE = generateBiliSessionCookie();

    private static String generateDoubanBid() {
        final String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        java.util.Random rnd = new java.util.Random();
        StringBuilder sb = new StringBuilder(11);
        for (int i = 0; i < 11; i++) {
            sb.append(chars.charAt(rnd.nextInt(chars.length())));
        }
        return sb.toString();
    }

    private static String generateBiliSessionCookie() {
        String uuid = java.util.UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        int tail = 10000 + new java.util.Random().nextInt(90000);
        long bNut = System.currentTimeMillis() / 1000L;
        return "buvid3=" + uuid + tail + "infoc; b_nut=" + bNut;
    }

    static final class DoubanCandidate {
        final String id;
        final String imgUrl;
        final double rating;
        final int score;
        final boolean isTv;
        final String subTitle;

        DoubanCandidate(
                String id, String imgUrl, double rating, int score, boolean isTv, String subTitle) {
            this.id = id;
            this.imgUrl = imgUrl;
            this.rating = rating;
            this.score = score;
            this.isTv = isTv;
            this.subTitle = subTitle == null ? "" : subTitle.trim();
        }
    }

    static double extractDoubanScoreFromText(String text) {
        if (text == null || text.isEmpty()) return 0.0;
        String clean = text.replace('\u3000', ' ').replace('\u00A0', ' ');
        Matcher m =
                Pattern.compile(
                                "(?:豆瓣(?:评分)?|Douban(?:\\s*评分)?|评分)\\s*[:：为是]?\\s*([2-9]\\.[0-9]|10\\.0)\\s*分?",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(clean);
        if (m.find()) {
            try {
                double v = Double.parseDouble(m.group(1));
                if (v >= 2.0 && v <= 9.9) return v;
            } catch (NumberFormatException ignored) {
            }
        }
        return 0.0;
    }

    static int extractRtPercentFromText(String text) {
        if (text == null || text.isEmpty()) return -1;
        String clean = text.replace('\u3000', ' ').replace('\u00A0', ' ');
        Matcher m =
                Pattern.compile(
                                "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n"
                                        + "，。；！？]{0,8}|Tomatometer[^0-9%\\n"
                                        + "]{0,18}|Rotten\\s*Tomatoes[^0-9%\\n"
                                        + "]{0,24})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer)",
                                Pattern.CASE_INSENSITIVE)
                        .matcher(clean);
        if (m.find()) {
            String grp = m.group(1) != null ? m.group(1) : m.group(2);
            if (grp != null) {
                try {
                    int pct = Integer.parseInt(grp);
                    if (pct >= 1 && pct <= 100) return pct;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return -1;
    }

    private static String stripHtmlSnippet(String rawHtml) {
        if (rawHtml == null || rawHtml.isEmpty()) return "";
        return rawHtml.replaceAll("<[^>]*>", " ")
                .replace("&nbsp;", " ")
                .replace('\u3000', ' ')
                .replace('\u00A0', ' ')
                .replace("&quot;", "\"")
                .replace("&amp;", "&")
                .replace("&#39;", "'")
                .replace("&middot;", "·")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static boolean snippetMatchesTitleAndYear(
            String plain, String rawTitle, String englishTitle, int targetYear) {
        if (plain == null || plain.isEmpty()) return false;
        String lowerPlain = plain.toLowerCase(Locale.ROOT);
        String compactPlain = normalizeForStrictCompare(plain);
        String cleanTitle = normalizeTitleForBackdrop(rawTitle);
        String lowerClean = cleanTitle.toLowerCase(Locale.ROOT);
        String compactClean = normalizeForStrictCompare(cleanTitle);

        boolean titleMatched =
                (!lowerClean.isEmpty() && lowerPlain.contains(lowerClean))
                        || (!compactClean.isEmpty() && compactPlain.contains(compactClean));
        if (!titleMatched && englishTitle != null && englishTitle.trim().length() >= 3) {
            String lowerEn = englishTitle.trim().toLowerCase(Locale.ROOT);
            String compactEn = normalizeForStrictCompare(englishTitle);
            titleMatched =
                    lowerPlain.contains(lowerEn)
                            || (compactEn.length() >= 3 && compactPlain.contains(compactEn));
        }
        if (!titleMatched) return false;

        if (targetYear > 0) {
            Matcher ym = Pattern.compile("\\b((?:19|20)\\d{2})\\b").matcher(plain);
            boolean anyNear = false;
            boolean anyFar = false;
            int count = 0;
            while (ym.find()) {
                int y = parseYearInt(ym.group(1));
                if (y <= 0) continue;
                count++;
                int diff = Math.abs(y - targetYear);
                if (diff <= 2) anyNear = true;
                if (diff >= 4) anyFar = true;
            }
            if (count > 0 && !anyNear && anyFar) {
                return false;
            }
        }
        return true;
    }

    static int extractRtPercentFromBingHtml(
            String html, String rawTitle, String englishTitle, int targetYear) {
        if (html == null || html.isEmpty()) return -1;
        Matcher algoBlocks =
                Pattern.compile("<li\\s+class=\"b_algo\"[\\s\\S]*?</li>", Pattern.CASE_INSENSITIVE)
                        .matcher(html);
        Pattern rtPat =
                Pattern.compile(
                        "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n"
                                + "，。；！？]{0,8}|Rotten\\s*Tomatoes[^0-9%\\n"
                                + "]{0,28}|Tomatometer[^0-9%\\n"
                                + "]{0,22})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer|on\\s+Rotten\\s+Tomatoes)",
                        Pattern.CASE_INSENSITIVE);
        while (algoBlocks.find()) {
            String block = algoBlocks.group(0);
            String plain = stripHtmlSnippet(block);
            if (!snippetMatchesTitleAndYear(plain, rawTitle, englishTitle, targetYear)) {
                continue;
            }
            boolean fromRtSite = block.toLowerCase(Locale.ROOT).contains("rottentomatoes.com");
            Matcher rtm = rtPat.matcher(plain);
            if (rtm.find()) {
                String grp = rtm.group(1) != null ? rtm.group(1) : rtm.group(2);
                if (grp != null) {
                    try {
                        int pct = Integer.parseInt(grp);
                        if (pct >= 1 && pct <= 100) return pct;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            if (fromRtSite) {
                Matcher directPct = Pattern.compile("\\b(\\d{1,3})%").matcher(plain);
                if (directPct.find()) {
                    try {
                        int pct = Integer.parseInt(directPct.group(1));
                        if (pct >= 1 && pct <= 100) return pct;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return -1;
    }

    static double extractDoubanScoreFromBingHtml(String html, String rawTitle, int targetYear) {
        if (html == null || html.isEmpty()) return 0.0;
        Matcher algoBlocks =
                Pattern.compile("<li\\s+class=\"b_algo\"[\\s\\S]*?</li>", Pattern.CASE_INSENSITIVE)
                        .matcher(html);
        Pattern dbPat =
                Pattern.compile(
                        "(?:豆瓣(?:评分)?|Douban[^0-9\\n]{0,16})\\s*[:：为是]?\\s*([2-9]\\.[0-9])\\s*分?",
                        Pattern.CASE_INSENSITIVE);
        while (algoBlocks.find()) {
            String block = algoBlocks.group(0);
            String plain = stripHtmlSnippet(block);
            if (!snippetMatchesTitleAndYear(plain, rawTitle, "", targetYear)) {
                continue;
            }
            Matcher dm = dbPat.matcher(plain);
            if (dm.find()) {
                try {
                    double v = Double.parseDouble(dm.group(1));
                    if (v >= 2.0 && v <= 9.9) return v;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return 0.0;
    }

    private static String fetchDoubanRexxarJson(String kind, String subjectId, int timeoutMs) {
        if (kind == null || kind.isEmpty() || subjectId == null || subjectId.isEmpty()) return null;
        String cacheKey = kind + ":" + subjectId;
        String cached = DOUBAN_REXXAR_JSON_CACHE.get(cacheKey);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String url = "https://m.douban.com/rexxar/api/v2/" + kind + "/" + subjectId;
        String referer = "https://m.douban.com/movie/subject/" + subjectId + "/";
        String json = httpGetText(url, referer, true, timeoutMs);
        if (json != null && json.trim().startsWith("{")) {
            DOUBAN_REXXAR_JSON_CACHE.put(cacheKey, json);
            return json;
        }
        return null;
    }

    static String localizedTitleForWebLogo(
            Cms.Video item, String title, String year, boolean series) {
        String subject = extractDirectDoubanId(item);
        if (subject.isEmpty()) {
            java.util.List<DoubanCandidate> matches = findVerifiedDoubanSubjects(title, year);
            if (matches.isEmpty()) return "";
            subject = matches.get(0).id;
            series = series || matches.get(0).isTv;
        }
        String[] kinds = series ? new String[] {"tv", "movie"} : new String[] {"movie", "tv"};
        for (String kind : kinds) {
            if (Thread.currentThread().isInterrupted()) return "";
            String json = fetchDoubanRexxarJson(kind, subject, 2000);
            if (json == null) continue;
            try {
                JSONObject info = new JSONObject(json);
                String localized = info.optString("title", "").trim();
                if (TvTmdbArtworkClient.containsCjk(localized)) return localized;
                JSONArray languages = info.optJSONArray("languages");
                String spoken = languages == null ? "" : languages.optString(0, "");
                String language =
                        ("英语".equals(spoken) || "English".equalsIgnoreCase(spoken)) ? "en" : spoken;
                if (TvTmdbArtworkClient.usesOriginalEnglishTitle(
                        title, localized, info.optString("original_title", ""), language)) {
                    return localized;
                }
            } catch (org.json.JSONException ignored) {
            }
        }
        return "";
    }

    static java.util.List<DoubanCandidate> findVerifiedDoubanSubjects(
            String title, String year) {
        String normTarget = normalizeForStrictCompare(title);
        if (normTarget.isEmpty()) return new java.util.ArrayList<>();
        String cleanYear = extractFourDigitYear(year);
        String subjectCacheKey = normTarget + "#" + cleanYear;
        java.util.List<DoubanCandidate> cached = DOUBAN_SUBJECT_CACHE.get(subjectCacheKey);
        if (cached != null) {
            return new java.util.ArrayList<>(cached);
        }
        Object lock =
                DOUBAN_SUBJECT_STRIPES[
                        (subjectCacheKey.hashCode() & 0x7fffffff) % DOUBAN_SUBJECT_STRIPES.length];
        synchronized (lock) {
            cached = DOUBAN_SUBJECT_CACHE.get(subjectCacheKey);
            if (cached != null) {
                return new java.util.ArrayList<>(cached);
            }
            java.util.List<DoubanCandidate> fetched =
                    findVerifiedDoubanSubjectsUncached(title, normTarget, cleanYear);
            if (!fetched.isEmpty()) {
                DOUBAN_SUBJECT_CACHE.put(
                        subjectCacheKey,
                        java.util.Collections.unmodifiableList(new java.util.ArrayList<>(fetched)));
            }
            return fetched;
        }
    }

    private static java.util.List<DoubanCandidate> findVerifiedDoubanSubjectsUncached(
            String title, String normTarget, String cleanYear) {
        java.util.List<DoubanCandidate> results = new java.util.ArrayList<>();
        String altTitle = extractSequelPrefixBeforeSubtitle(title);
        String normAlt = normalizeForStrictCompare(altTitle);
        int targetYear = parseYearInt(cleanYear);
        TvSeriesScraper.ParsedScrapeQuery parsedQuery = TvSeriesScraper.parseScrapeQuery(title);
        final int targetSeason = parsedQuery.seasonNumber;
        final String targetBase =
                parsedQuery.baseTitle.isEmpty() ? title : parsedQuery.baseTitle;

        java.util.LinkedHashSet<String> querySet = new java.util.LinkedHashSet<>();
        if (targetSeason >= 2 && !targetBase.isEmpty()) {
            querySet.add(parsedQuery.toChineseSeasonTitle());
            querySet.add(parsedQuery.toArabicSeasonTitle());
            querySet.add(title);
            querySet.add(targetBase);
        } else {
            querySet.add(title);
            if (!altTitle.equals(title)) querySet.add(altTitle);
            if (!targetBase.isEmpty() && !targetBase.equals(title)) querySet.add(targetBase);
        }
        String[] queries = querySet.toArray(new String[0]);

        // 1. Primary fast JSON resolver: movie.douban.com/j/subject_suggest (with session bid
        // cookie)
        for (String qStr : queries) {
            try {
                String suggestUrl =
                        "https://movie.douban.com/j/subject_suggest?q="
                                + URLEncoder.encode(qStr, "UTF-8");
                String json = httpGetText(suggestUrl, "https://movie.douban.com/", false, 2800);
                if (json != null && json.trim().startsWith("[")) {
                    JSONArray arr = new JSONArray(json);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject item = arr.optJSONObject(i);
                        if (item == null) continue;
                        String itemUrl = item.optString("url", "");
                        String itemType = item.optString("type", "");
                        if (itemUrl.contains("/celebrity/")
                                || itemUrl.contains("/personage/")
                                || "celebrity".equalsIgnoreCase(itemType)) {
                            continue;
                        }
                        String id = item.optString("id").trim();
                        if (id.isEmpty()) continue;
                        String rawItemTitle = item.optString("title");
                        String rawSubTitle = item.optString("sub_title");
                        String itTitle = normalizeForStrictCompare(rawItemTitle);
                        String itTitleAlt =
                                normalizeForStrictCompare(
                                        extractSequelPrefixBeforeSubtitle(rawItemTitle));
                        String itSub = normalizeForStrictCompare(rawSubTitle);
                        boolean seasonEquivMatch =
                                TvSeriesScraper.isSameWorkSeasonMatch(
                                        targetBase, targetSeason, rawItemTitle);
                        boolean strictTitleMatch =
                                normTarget.equals(itTitle)
                                        || normTarget.equals(itTitleAlt)
                                        || normTarget.equals(itSub)
                                        || normAlt.equals(itTitle);
                        if (!seasonEquivMatch && !strictTitleMatch) {
                            continue;
                        }
                        TvSeriesScraper.ParsedScrapeQuery candParsed =
                                TvSeriesScraper.parseScrapeQuery(rawItemTitle);
                        if (targetSeason >= 2
                                && candParsed.seasonNumber != targetSeason) {
                            continue;
                        }
                        int itYear = parseYearInt(extractFourDigitYear(item.optString("year")));
                        int score = (targetSeason >= 2 && candParsed.seasonNumber == targetSeason) ? 80 : 45;
                        if (targetYear > 0 && itYear > 0) {
                            int diff = Math.abs(targetYear - itYear);
                            if (diff == 0) score = 100;
                            else if (diff == 1) score = 65;
                            else continue;
                        }
                        boolean isTv = !item.optString("episode", "").trim().isEmpty();
                        results.add(
                                new DoubanCandidate(
                                        id,
                                        item.optString("img", "").trim(),
                                        0.0,
                                        score,
                                        isTv,
                                        rawSubTitle));
                    }
                }
                if (!results.isEmpty()) break;
            } catch (Exception ignored) {
            }
        }

        // Skip slow mobile HTML search when subject_suggest already found a strong verified ID;
        // Rexxar API will return authoritative rating/metadata using that exact subject ID.
        boolean strongSuggestHit = false;
        for (DoubanCandidate c : results) {
            if (c.score >= 45 && !c.id.isEmpty()) {
                strongSuggestHit = true;
                break;
            }
        }

        // 2. Mobile HTML search fallback: only when subject_suggest yielded no verified match
        if (!strongSuggestHit) {
            for (String qStr : queries) {
                try {
                    String searchUrl =
                            "https://m.douban.com/search/?query="
                                    + URLEncoder.encode(qStr, "UTF-8")
                                    + "&type=movie";
                    String html = httpGetText(searchUrl, "https://m.douban.com/", true, 3200);
                    if (html != null && html.contains("/movie/subject/")) {
                        Matcher itemMatcher =
                                Pattern.compile(
                                                "<a\\s+href=\"/movie/subject/(\\d+)/\"[^>]*>([\\s\\S]*?)</a>",
                                                Pattern.CASE_INSENSITIVE)
                                        .matcher(html);
                        while (itemMatcher.find()) {
                            String sid = itemMatcher.group(1).trim();
                            String body = itemMatcher.group(2);
                            Matcher tm =
                                    Pattern.compile(
                                                    "<span\\s+class=\"subject-title\"[^>]*>([^<]+)</span>",
                                                    Pattern.CASE_INSENSITIVE)
                                            .matcher(body);
                            if (!tm.find()) continue;
                            String rawSubTitle = tm.group(1).trim();
                            String normSub = normalizeForStrictCompare(rawSubTitle);
                            String normSubAlt =
                                    normalizeForStrictCompare(
                                            extractSequelPrefixBeforeSubtitle(rawSubTitle));
                            boolean htmlSeasonMatch =
                                    TvSeriesScraper.isSameWorkSeasonMatch(
                                            targetBase, targetSeason, rawSubTitle);
                            boolean htmlStrictMatch =
                                    normTarget.equals(normSub)
                                            || normAlt.equals(normSub)
                                            || normTarget.equals(normSubAlt);
                            if (!htmlSeasonMatch && !htmlStrictMatch) {
                                continue;
                            }
                            if (targetSeason >= 2
                                    && TvSeriesScraper.parseScrapeQuery(rawSubTitle).seasonNumber
                                            != targetSeason) {
                                continue;
                            }
                            boolean hasDefaultImg = body.contains("default");
                            boolean unreleased = body.contains("尚未");
                            String imgUrl = "";
                            Matcher im = Pattern.compile("src=\"(https?://[^\"]+)\"").matcher(body);
                            if (im.find() && !hasDefaultImg) {
                                imgUrl = im.group(1).trim();
                            }
                            double rating = 0.0;
                            Matcher rm =
                                    Pattern.compile(
                                                    "data-rating=\"([0-9.]+)\"|<span[^>]*>([2-9]\\.[0-9]|10\\.0)(?:分)?</span>")
                                            .matcher(body);
                            if (rm.find()) {
                                String rStr = rm.group(1) != null ? rm.group(1) : rm.group(2);
                                try {
                                    double rawR = Double.parseDouble(rStr);
                                    if (rawR > 10.0) rawR = rawR / 10.0;
                                    if (rawR >= 2.0 && rawR <= 9.9) rating = rawR;
                                } catch (Exception ignored) {
                                }
                            }
                            int score =
                                    (hasDefaultImg ? 0 : 40)
                                            + (unreleased ? 0 : 30)
                                            + (rating >= 2.0 ? 35 : 0);
                            boolean updatedExisting = false;
                            for (int k = 0; k < results.size(); k++) {
                                DoubanCandidate ex = results.get(k);
                                if (ex.id.equals(sid)) {
                                    if (rating >= 2.0 && ex.rating < 2.0) {
                                        results.set(
                                                k,
                                                new DoubanCandidate(
                                                        ex.id,
                                                        ex.imgUrl.isEmpty() ? imgUrl : ex.imgUrl,
                                                        rating,
                                                        Math.max(ex.score, score),
                                                        ex.isTv,
                                                        ex.subTitle));
                                    }
                                    updatedExisting = true;
                                    break;
                                }
                            }
                            if (!updatedExisting) {
                                results.add(
                                        new DoubanCandidate(sid, imgUrl, rating, score, false, ""));
                            }
                        }
                    }
                    boolean hasRated = false;
                    for (DoubanCandidate c : results) {
                        if (c.rating >= 2.0) {
                            hasRated = true;
                            break;
                        }
                    }
                    if (hasRated) break;
                } catch (Exception ignored) {
                }
            }
        }

        java.util.Collections.sort(results, (a, b) -> Integer.compare(b.score, a.score));
        for (DoubanCandidate c : results) {
            if (c.rating >= 2.0 && c.rating <= 9.9) {
                DOUBAN_RATING_CACHE.put(normTarget + "#" + cleanYear, c.rating);
                DOUBAN_RATING_CACHE.put(normTarget + "#", c.rating);
                break;
            }
        }
        return results;
    }

    static void collectVerifiedDoubanPosters(
            String title, String year, String actor, String director, Set<String> out) {
        try {
            String normTarget = normalizeForStrictCompare(title);
            if (normTarget.isEmpty()) return;
            java.util.List<DoubanCandidate> cands = findVerifiedDoubanSubjects(title, year);
            if (cands.isEmpty()) return;

            for (int i = 0; i < Math.min(2, cands.size()); i++) {
                DoubanCandidate cand = cands.get(i);
                if (!cand.imgUrl.isEmpty()) {
                    out.add(ImageLoader.upgradePosterUrl(cand.imgUrl, true));
                }
                String[] kinds =
                        cand.isTv ? new String[] {"tv", "movie"} : new String[] {"movie", "tv"};
                for (String kind : kinds) {
                    String rexxarJson = fetchDoubanRexxarJson(kind, cand.id, 3200);
                    if (rexxarJson != null && rexxarJson.trim().startsWith("{")) {
                        JSONObject obj = new JSONObject(rexxarJson);
                        JSONObject ratingObj = obj.optJSONObject("rating");
                        if (ratingObj != null) {
                            double rv = ratingObj.optDouble("value", 0.0);
                            if (rv >= 2.0 && rv <= 9.9) {
                                DOUBAN_RATING_CACHE.put(
                                        normTarget + "#" + extractFourDigitYear(year), rv);
                                DOUBAN_RATING_CACHE.put(normTarget + "#", rv);
                            }
                        }
                        String intro = obj.optString("intro", "");
                        int introRt = extractRtPercentFromText(intro);
                        if (introRt > 0) {
                            RT_RATING_CACHE.put(
                                    normTarget + "#" + extractFourDigitYear(year), introRt);
                            RT_RATING_CACHE.put(normTarget + "#", introRt);
                        }
                        JSONObject pic = obj.optJSONObject("pic");
                        if (pic != null) {
                            String large = pic.optString("large", "").trim();
                            if (!large.isEmpty()) {
                                out.add(ImageLoader.upgradePosterUrl(large, true));
                            }
                            String normal = pic.optString("normal", "").trim();
                            if (!normal.isEmpty()) {
                                out.add(ImageLoader.upgradePosterUrl(normal, true));
                            }
                        }
                        break;
                    }
                }
                if (!out.isEmpty()) break;
            }
        } catch (Exception ignored) {
        }
    }

    private static int fetchVerifiedRtPercent(
            String cleanTitle, String englishTitle, int targetYear) {
        String normTarget = normalizeForStrictCompare(cleanTitle);
        String cleanYear = targetYear > 0 ? String.valueOf(targetYear) : "";
        Integer cached = RT_RATING_CACHE.get(normTarget + "#" + cleanYear);
        if (cached == null) cached = RT_RATING_CACHE.get(normTarget + "#");
        if (cached != null && cached > 0) return cached;

        String altTitle = extractSequelPrefixBeforeSubtitle(cleanTitle);
        String primary = !altTitle.isEmpty() ? altTitle : cleanTitle;
        String yearHint = targetYear > 0 ? (targetYear + " ") : "";

        // 1. Chinese Bing search snippet ("<title>" [year] 烂番茄 新鲜度)
        try {
            String q = URLEncoder.encode("\"" + primary + "\" " + yearHint + "烂番茄 新鲜度", "UTF-8");
            String html =
                    httpGetText(
                            "https://cn.bing.com/search?q=" + q,
                            "https://cn.bing.com/",
                            false,
                            2800);
            int pct = extractRtPercentFromBingHtml(html, cleanTitle, englishTitle, targetYear);
            if (pct > 0) {
                RT_RATING_CACHE.put(normTarget + "#" + cleanYear, pct);
                RT_RATING_CACHE.put(normTarget + "#", pct);
                return pct;
            }
        } catch (Exception ignored) {
        }

        // 2. If verified original English title is available (e.g. from Douban sub_title), query RT
        // snippet
        if (englishTitle != null && englishTitle.trim().length() >= 3) {
            String en = englishTitle.trim();
            if (!en.equalsIgnoreCase(primary)) {
                try {
                    String qEn =
                            URLEncoder.encode(
                                    "\"" + en + "\" " + yearHint + "\"Rotten Tomatoes\"", "UTF-8");
                    String htmlEn =
                            httpGetText(
                                    "https://cn.bing.com/search?q=" + qEn,
                                    "https://cn.bing.com/",
                                    false,
                                    2800);
                    int pctEn = extractRtPercentFromBingHtml(htmlEn, cleanTitle, en, targetYear);
                    if (pctEn > 0) {
                        RT_RATING_CACHE.put(normTarget + "#" + cleanYear, pctEn);
                        RT_RATING_CACHE.put(normTarget + "#", pctEn);
                        return pctEn;
                    }
                } catch (Exception ignored) {
                }
            }
        }

        // 3. Baidu Baike summary check (often records Rotten Tomatoes Tomatometer for major
        // releases)
        try {
            String baikeUrl = "https://baike.baidu.com/item/" + URLEncoder.encode(primary, "UTF-8");
            String baikeHtml = httpGetText(baikeUrl, "https://baike.baidu.com/", false, 2600);
            if (baikeHtml != null && !baikeHtml.isEmpty()) {
                Matcher metaDesc =
                        Pattern.compile(
                                        "<meta\\s+name=\"description\"\\s+content=\"([^\"]+)\"",
                                        Pattern.CASE_INSENSITIVE)
                                .matcher(baikeHtml);
                if (metaDesc.find()) {
                    String desc = stripHtmlSnippet(metaDesc.group(1));
                    if (snippetMatchesTitleAndYear(desc, cleanTitle, englishTitle, targetYear)) {
                        int pctBk = extractRtPercentFromText(desc);
                        if (pctBk > 0) {
                            RT_RATING_CACHE.put(normTarget + "#" + cleanYear, pctBk);
                            RT_RATING_CACHE.put(normTarget + "#", pctBk);
                            return pctBk;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    static Ratings extractImmediateRatings(Cms.Video v) {
        if (v == null) return new Ratings(0.0, -1, 0L);
        double db = Cms.parseValidDoubanScore(v.doubanScore);
        String blob =
                (v.remarks == null ? "" : v.remarks)
                        + " "
                        + (v.description == null ? "" : v.description);
        if (db < 2.0) {
            db = extractDoubanScoreFromText(blob);
        }
        int rt = extractRtPercentFromText(blob);
        String cleanTitle = normalizeTitleForBackdrop(v.title);
        String normTarget = normalizeForStrictCompare(cleanTitle);
        String cleanYear = extractFourDigitYear(v.year);
        if (!normTarget.isEmpty()) {
            if (db < 2.0) {
                Double cDb = DOUBAN_RATING_CACHE.get(normTarget + "#" + cleanYear);
                if (cDb == null) cDb = DOUBAN_RATING_CACHE.get(normTarget + "#");
                if (cDb != null && cDb >= 2.0) db = cDb;
            }
            if (rt <= 0) {
                Integer cRt = RT_RATING_CACHE.get(normTarget + "#" + cleanYear);
                if (cRt == null) cRt = RT_RATING_CACHE.get(normTarget + "#");
                if (cRt != null && cRt > 0) rt = cRt;
            }
        }
        return new Ratings(db, rt, 0L);
    }

    private static final class DoubanSubjectBundle {
        final SubjectDetails details;
        final String englishTitle;
        final double doubanScore;
        final int rtPercent;

        DoubanSubjectBundle(
                SubjectDetails details, String englishTitle, double doubanScore, int rtPercent) {
            this.details = details;
            this.englishTitle = englishTitle == null ? "" : englishTitle;
            this.doubanScore = doubanScore;
            this.rtPercent = rtPercent;
        }
    }

    private static final LruCache<String, DoubanSubjectBundle> DOUBAN_SUBJECT_BUNDLE_CACHE =
            new LruCache<>(64);
    private static final SingleFlight<DoubanSubjectBundle> DOUBAN_SUBJECT_BUNDLE_FLIGHT =
            new SingleFlight<>();

    private static DoubanSubjectBundle resolveDoubanSubjectShared(
            String cleanTitle, String cleanYear, String directDoubanId, boolean likelyTvSeries) {
        String normTarget = normalizeForStrictCompare(cleanTitle);
        String bundleKey =
                normTarget
                        + "#"
                        + cleanYear
                        + "#"
                        + (likelyTvSeries ? "tv" : "mv")
                        + "#"
                        + (directDoubanId == null ? "" : directDoubanId);
        DoubanSubjectBundle cached = DOUBAN_SUBJECT_BUNDLE_CACHE.get(bundleKey);
        if (cached != null
                && cached.details != null
                && (System.currentTimeMillis() - cached.details.fetchedAtMs) < 10 * 60 * 1000L) {
            return cached;
        }
        try {
            return DOUBAN_SUBJECT_BUNDLE_FLIGHT.get(
                    bundleKey,
                    () -> {
                        DoubanSubjectBundle recheck = DOUBAN_SUBJECT_BUNDLE_CACHE.get(bundleKey);
                        if (recheck != null
                                && recheck.details != null
                                && (System.currentTimeMillis() - recheck.details.fetchedAtMs)
                                        < 10 * 60 * 1000L) {
                            return recheck;
                        }
                        java.util.List<DoubanCandidate> cands = new java.util.ArrayList<>();
                        if (directDoubanId != null && !directDoubanId.isEmpty()) {
                            cands.add(
                                    new DoubanCandidate(
                                            directDoubanId, "", 0.0, 120, likelyTvSeries, ""));
                        } else {
                            cands.addAll(findVerifiedDoubanSubjects(cleanTitle, cleanYear));
                        }
                        String englishTitle = "";
                        double bestScore = 0.0;
                        int bestRt = -1;
                        for (DoubanCandidate c : cands) {
                            if (englishTitle.isEmpty() && !c.subTitle.isEmpty()) {
                                englishTitle = c.subTitle;
                            }
                            if (bestScore < 2.0 && c.rating >= 2.0) {
                                bestScore = c.rating;
                            }
                        }
                        SubjectDetails resolvedDetails = null;
                        for (int i = 0;
                                i < Math.min(2, cands.size()) && resolvedDetails == null;
                                i++) {
                            DoubanCandidate cand = cands.get(i);
                            String[] kinds =
                                    (cand.isTv || likelyTvSeries)
                                            ? new String[] {"tv", "movie"}
                                            : new String[] {"movie", "tv"};
                            for (String kind : kinds) {
                                String subjectJson = fetchDoubanRexxarJson(kind, cand.id, 3000);
                                if (subjectJson == null || !subjectJson.trim().startsWith("{")) {
                                    continue;
                                }
                                String base =
                                        "https://m.douban.com/rexxar/api/v2/"
                                                + kind
                                                + "/"
                                                + cand.id;
                                String referer =
                                        "https://m.douban.com/movie/subject/" + cand.id + "/";
                                String creditsJson =
                                        httpGetText(base + "/credits", referer, true, 3000);
                                SubjectDetails parsed =
                                        parseDoubanSubjectJson(subjectJson, creditsJson);
                                if (englishTitle.isEmpty()) {
                                    try {
                                        JSONObject obj = new JSONObject(subjectJson);
                                        JSONArray aka = obj.optJSONArray("aka");
                                        if (aka != null) {
                                            for (int k = 0; k < aka.length(); k++) {
                                                String ak = aka.optString(k, "").trim();
                                                if (ak.matches(".*[A-Za-z]{3,}.*")) {
                                                    englishTitle = ak;
                                                    break;
                                                }
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                                if (parsed.originalTitle != null
                                        && !parsed.originalTitle.isEmpty()) {
                                    if (englishTitle.isEmpty()) {
                                        englishTitle = parsed.originalTitle;
                                    }
                                } else if (!englishTitle.isEmpty()) {
                                    parsed =
                                            new SubjectDetails(
                                                    parsed.year,
                                                    parsed.countries,
                                                    parsed.episodesCount,
                                                    parsed.seasonsCount,
                                                    parsed.duration,
                                                    parsed.genres,
                                                    parsed.intro,
                                                    parsed.posterUrl,
                                                    parsed.doubanScore,
                                                    parsed.rtPercent,
                                                    parsed.cast,
                                                    parsed.fetchedAtMs,
                                                    englishTitle);
                                }
                                if (parsed.doubanScore >= 2.0) {
                                    bestScore = parsed.doubanScore;
                                }
                                if (parsed.rtPercent > 0) {
                                    bestRt = parsed.rtPercent;
                                }
                                if (!parsed.year.isEmpty()
                                        || !parsed.countries.isEmpty()
                                        || parsed.episodesCount > 0
                                        || !parsed.cast.isEmpty()
                                        || !parsed.intro.isEmpty()
                                        || !parsed.posterUrl.isEmpty()
                                        || parsed.doubanScore >= 2.0) {
                                    resolvedDetails = parsed;
                                    break;
                                }
                            }
                        }
                        if (bestScore >= 2.0) {
                            DOUBAN_RATING_CACHE.put(normTarget + "#" + cleanYear, bestScore);
                            DOUBAN_RATING_CACHE.put(normTarget + "#", bestScore);
                        }
                        if (bestRt > 0) {
                            RT_RATING_CACHE.put(normTarget + "#" + cleanYear, bestRt);
                            RT_RATING_CACHE.put(normTarget + "#", bestRt);
                        }
                        DoubanSubjectBundle out =
                                new DoubanSubjectBundle(
                                        resolvedDetails, englishTitle, bestScore, bestRt);
                        if (resolvedDetails != null) {
                            DOUBAN_SUBJECT_BUNDLE_CACHE.put(bundleKey, out);
                        }
                        return out;
                    });
        } catch (Exception ignored) {
            return null;
        }
    }

    static void resolveMediaRatings(
            final MainActivity a, final Cms.Video v, final MainActivity.Done<Ratings> onResolved) {
        if (a == null || v == null || onResolved == null) return;
        final Ratings immediate = extractImmediateRatings(v);
        if (immediate.douban >= 2.0 || immediate.rtPercent > 0) {
            try {
                onResolved.accept(immediate);
            } catch (Exception ignored) {
            }
        }
        if (immediate.douban >= 2.0 && immediate.rtPercent > 0) {
            return;
        }
        final String cleanTitle = normalizeTitleForBackdrop(v.title);
        final String normTarget = normalizeForStrictCompare(cleanTitle);
        if (normTarget.isEmpty()) return;
        final String cleanYear = extractFourDigitYear(v.year);
        final int targetYear = parseYearInt(cleanYear);
        final boolean likelyTvSeries =
                v.lines != null
                        && !v.lines.isEmpty()
                        && v.lines.get(0) != null
                        && v.lines.get(0).episodes != null
                        && v.lines.get(0).episodes.size() > 1;
        final String directDoubanId = extractDirectDoubanId(v);
        final String cacheKey = normTarget + "#" + cleanYear;
        Ratings cached = MEDIA_RATINGS_CACHE.get(cacheKey);
        long now = System.currentTimeMillis();
        if (cached != null && (now - cached.fetchedAtMs) < 10 * 60 * 1000L) {
            double mergedDb = immediate.douban >= 2.0 ? immediate.douban : cached.douban;
            int mergedRt = immediate.rtPercent > 0 ? immediate.rtPercent : cached.rtPercent;
            if (mergedDb >= 2.0 || mergedRt > 0) {
                try {
                    onResolved.accept(new Ratings(mergedDb, mergedRt, cached.fetchedAtMs));
                } catch (Exception ignored) {
                }
            }
            return;
        }
        String detailsCacheKey =
                normTarget + "#" + cleanYear + "#" + (likelyTvSeries ? "tv" : "mv");
        SubjectDetails existingDetails = SUBJECT_DETAILS_CACHE.get(detailsCacheKey);
        if (existingDetails != null
                && (now - existingDetails.fetchedAtMs) < 10 * 60 * 1000L
                && existingDetails.doubanScore >= 2.0) {
            double mergedDb =
                    immediate.douban >= 2.0 ? immediate.douban : existingDetails.doubanScore;
            int mergedRt =
                    immediate.rtPercent > 0 ? immediate.rtPercent : existingDetails.rtPercent;
            try {
                onResolved.accept(new Ratings(mergedDb, mergedRt, existingDetails.fetchedAtMs));
            } catch (Exception ignored) {
            }
            if (mergedRt > 0) return;
        }

        final int generation = a.generation;
        final MainActivity.Done<Ratings> uiCallback =
                resolved -> {
                    a.ui.post(
                            () -> {
                                if (generation == a.generation && !a.isFinishing()) {
                                    try {
                                        onResolved.accept(resolved);
                                    } catch (Exception ignored) {
                                    }
                                }
                            });
                };

        java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<Ratings>> listeners =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        listeners.add(uiCallback);
        java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<Ratings>> existing =
                INFLIGHT_RATINGS.putIfAbsent(cacheKey, listeners);
        if (existing != null) {
            existing.add(uiCallback);
            return;
        }

        RATING_POOL.execute(
                () -> {
                    double db = immediate.douban;
                    int rt = immediate.rtPercent;
                    String englishTitle = "";
                    try {
                        DoubanSubjectBundle shared =
                                resolveDoubanSubjectShared(
                                        cleanTitle, cleanYear, directDoubanId, likelyTvSeries);
                        if (shared != null) {
                            if (!shared.englishTitle.isEmpty()) englishTitle = shared.englishTitle;
                            if (db < 2.0 && shared.doubanScore >= 2.0) db = shared.doubanScore;
                            if (rt <= 0 && shared.rtPercent > 0) rt = shared.rtPercent;
                        }
                        if (db < 2.0) {
                            String yearHint = targetYear > 0 ? (targetYear + " ") : "";
                            String bq =
                                    URLEncoder.encode(
                                            "\"" + cleanTitle + "\" " + yearHint + "豆瓣评分", "UTF-8");
                            String bHtml =
                                    httpGetText(
                                            "https://cn.bing.com/search?q=" + bq,
                                            "https://cn.bing.com/",
                                            false,
                                            2600);
                            double bDb =
                                    extractDoubanScoreFromBingHtml(bHtml, cleanTitle, targetYear);
                            if (bDb >= 2.0) {
                                db = bDb;
                                DOUBAN_RATING_CACHE.put(cacheKey, bDb);
                                DOUBAN_RATING_CACHE.put(normTarget + "#", bDb);
                            }
                        }
                        if (db >= 2.0) {
                            DoubanScoreRepository.seedScore(a, cleanTitle, cleanYear, db);
                        }
                        // Deliver Douban score immediately while RT continues if needed
                        if (db >= 2.0 && rt <= 0) {
                            Ratings partial = new Ratings(db, -1, System.currentTimeMillis());
                            java.util.List<MainActivity.Done<Ratings>> cur =
                                    INFLIGHT_RATINGS.get(cacheKey);
                            if (cur != null) {
                                for (MainActivity.Done<Ratings> cb : cur) {
                                    try {
                                        cb.accept(partial);
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        }
                        if (rt <= 0) {
                            rt = fetchVerifiedRtPercent(cleanTitle, englishTitle, targetYear);
                        }
                    } catch (Exception ignored) {
                    } finally {
                        Ratings done = new Ratings(db, rt, System.currentTimeMillis());
                        MEDIA_RATINGS_CACHE.put(cacheKey, done);
                        java.util.List<MainActivity.Done<Ratings>> waiters =
                                INFLIGHT_RATINGS.remove(cacheKey);
                        if (waiters != null && (db >= 2.0 || rt > 0)) {
                            for (MainActivity.Done<Ratings> cb : waiters) {
                                try {
                                    cb.accept(done);
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                });
    }

    static SubjectDetails parseDoubanSubjectJson(String subjectJson, String creditsJson) {
        String year = "";
        String countries = "";
        int episodesCount = 0;
        int seasonsCount = 0;
        String duration = "";
        String genres = "";
        String intro = "";
        String posterUrl = "";
        String originalTitle = "";
        double doubanScore = 0.0;
        int rtPercent = -1;
        java.util.List<CastMember> cast = new java.util.ArrayList<>();
        java.util.Set<String> seenNames = new java.util.LinkedHashSet<>();

        if (subjectJson != null && subjectJson.trim().startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(subjectJson);
                year = extractFourDigitYear(obj.optString("year", ""));
                originalTitle = obj.optString("original_title", "").trim();
                if (originalTitle.isEmpty()) {
                    originalTitle = obj.optString("sub_title", "").trim();
                }
                if (originalTitle.isEmpty()) {
                    JSONArray aka = obj.optJSONArray("aka");
                    if (aka != null) {
                        for (int k = 0; k < aka.length(); k++) {
                            String ak = aka.optString(k, "").trim();
                            if (ak.matches(".*[A-Za-z]{3,}.*")) {
                                originalTitle = ak;
                                break;
                            }
                        }
                    }
                }
                countries = joinJsonStringArray(obj.optJSONArray("countries"), " / ", 2);
                episodesCount = Math.max(0, obj.optInt("episodes_count", 0));
                seasonsCount = Math.max(0, obj.optInt("seasons_count", 0));
                if (seasonsCount <= 0) {
                    seasonsCount = Math.max(0, obj.optInt("season_count", 0));
                }
                if (seasonsCount <= 1) {
                    JSONArray seasonsArr = obj.optJSONArray("seasons");
                    if (seasonsArr != null && seasonsArr.length() > seasonsCount) {
                        seasonsCount = seasonsArr.length();
                    }
                }
                if (seasonsCount <= 1) {
                    JSONArray relSeasons = obj.optJSONArray("related_seasons");
                    if (relSeasons != null && relSeasons.length() > seasonsCount) {
                        seasonsCount = relSeasons.length();
                    }
                }
                duration = joinJsonStringArray(obj.optJSONArray("durations"), " / ", 1);
                genres = joinJsonStringArray(obj.optJSONArray("genres"), " / ", 3);
                intro = obj.optString("intro", "").trim();
                JSONObject pic = obj.optJSONObject("pic");
                if (pic != null) {
                    String large = pic.optString("large", "").trim();
                    String normal = pic.optString("normal", "").trim();
                    posterUrl = normalizeCoverUrl(!large.isEmpty() ? large : normal);
                }
                JSONObject ratingObj = obj.optJSONObject("rating");
                if (ratingObj != null) {
                    double rv = ratingObj.optDouble("value", 0.0);
                    if (rv >= 2.0 && rv <= 9.9) doubanScore = rv;
                }
                rtPercent = extractRtPercentFromText(intro);
                appendDoubanPeopleArray(obj.optJSONArray("directors"), true, cast, seenNames);
                appendDoubanPeopleArray(obj.optJSONArray("actors"), false, cast, seenNames);
            } catch (Exception ignored) {
            }
        }

        if (creditsJson != null && creditsJson.trim().startsWith("{")) {
            try {
                JSONObject cr = new JSONObject(creditsJson);
                java.util.List<CastMember> richer = new java.util.ArrayList<>();
                java.util.Set<String> richerSeen = new java.util.LinkedHashSet<>();
                JSONArray items = cr.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length() && richer.size() < 16; i++) {
                        JSONObject item = items.optJSONObject(i);
                        if (item == null) continue;
                        String category = item.optString("category", "").trim();
                        boolean isDir =
                                category.contains("导演") || "director".equalsIgnoreCase(category);
                        boolean isActor =
                                category.contains("演员")
                                        || category.contains("主演")
                                        || category.contains("配音")
                                        || "actor".equalsIgnoreCase(category);
                        if (!isDir && !isActor && !category.isEmpty()) continue;
                        CastMember member = parseDoubanPersonObject(item, isDir);
                        if (member != null
                                && !member.name.isEmpty()
                                && richerSeen.add(member.name)) {
                            richer.add(member);
                        }
                    }
                }
                // Also support real Douban Rexxar /credits grouped schema:
                // {"credits": [{"title": "导演", "celebrities": [...]}, {"title": "演员",
                // "celebrities": [...]}]}
                JSONArray creditGroups = cr.optJSONArray("credits");
                if (creditGroups != null) {
                    for (int g = 0; g < creditGroups.length() && richer.size() < 16; g++) {
                        JSONObject group = creditGroups.optJSONObject(g);
                        if (group == null) continue;
                        String gTitle = group.optString("title", "").trim();
                        boolean isDir =
                                gTitle.contains("导演") || "director".equalsIgnoreCase(gTitle);
                        boolean isActor =
                                gTitle.contains("演员")
                                        || gTitle.contains("主演")
                                        || gTitle.contains("配音")
                                        || gTitle.contains("Cast")
                                        || "actor".equalsIgnoreCase(gTitle);
                        if (!isDir && !isActor && !gTitle.isEmpty()) continue;
                        JSONArray celebs = group.optJSONArray("celebrities");
                        if (celebs == null) celebs = group.optJSONArray("items");
                        appendDoubanPeopleArray(celebs, isDir, richer, richerSeen);
                    }
                }
                appendDoubanPeopleArray(cr.optJSONArray("directors"), true, richer, richerSeen);
                appendDoubanPeopleArray(cr.optJSONArray("actors"), false, richer, richerSeen);
                if (!richer.isEmpty()) {
                    cast = richer;
                }
            } catch (Exception ignored) {
            }
        }

        return new SubjectDetails(
                year,
                countries,
                episodesCount,
                seasonsCount,
                duration,
                genres,
                intro,
                posterUrl,
                doubanScore,
                rtPercent,
                cast,
                System.currentTimeMillis(),
                originalTitle);
    }

    private static String joinJsonStringArray(JSONArray arr, String sep, int maxItems) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        int count = 0;
        for (int i = 0; i < arr.length() && count < maxItems; i++) {
            String s = arr.optString(i, "").trim();
            if (s.isEmpty() || !seen.add(normalizeFactTokenKey(s))) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
            count++;
        }
        return sb.toString();
    }

    static String normalizeFactTokenKey(String raw) {
        if (raw == null) return "";
        String s = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if (s.equals("大陆") || s.equals("内地") || s.equals("国产") || s.equals("中国内地")) {
            return "中国大陆";
        }
        if (s.equals("香港")) return "中国香港";
        if (s.equals("台湾")) return "中国台湾";
        return s;
    }

    private static void appendDoubanPeopleArray(
            JSONArray arr,
            boolean isDirector,
            java.util.List<CastMember> out,
            java.util.Set<String> seen) {
        if (arr == null) return;
        for (int i = 0; i < arr.length() && out.size() < 16; i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            CastMember m = parseDoubanPersonObject(p, isDirector);
            if (m != null && !m.name.isEmpty() && seen.add(m.name)) {
                out.add(m);
            }
        }
    }

    private static CastMember parseDoubanPersonObject(JSONObject p, boolean isDirector) {
        String name = p.optString("name", "").trim();
        if (name.isEmpty()) return null;
        String role = p.optString("character", "").trim();
        if (role.isEmpty()) {
            JSONArray roles = p.optJSONArray("roles");
            if (roles != null && roles.length() > 0) {
                role = roles.optString(0, "").trim();
            }
        }
        if (role.startsWith("饰 ") || role.startsWith("饰:")) {
            role = role.substring(2).trim();
        }
        if (role.isEmpty()) {
            role = isDirector ? "导演" : "演员";
        }
        String avatarUrl = "";
        JSONObject avatar = p.optJSONObject("avatar");
        if (avatar != null) {
            avatarUrl = avatar.optString("normal", "").trim();
            if (avatarUrl.isEmpty()) avatarUrl = avatar.optString("large", "").trim();
        }
        if (avatarUrl.isEmpty()) {
            avatarUrl = p.optString("cover_url", "").trim();
        }
        if (avatarUrl.contains("celebrity-default") || avatarUrl.contains("personage-default")) {
            avatarUrl = "";
        }
        avatarUrl = normalizeCoverUrl(avatarUrl);
        return new CastMember(name, role, avatarUrl, isDirector);
    }

    static java.util.List<CastMember> parseCastNamesFallback(String director, String actor) {
        java.util.List<CastMember> out = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        addSplitCast(director, "导演", true, out, seen, 3);
        addSplitCast(actor, "主演", false, out, seen, 12);
        return out;
    }

    private static void addSplitCast(
            String raw,
            String role,
            boolean isDirector,
            java.util.List<CastMember> out,
            java.util.Set<String> seen,
            int maxAdd) {
        if (raw == null || raw.trim().isEmpty()) return;
        String[] parts = raw.split("[,，、/|;；]+");
        int added = 0;
        for (String part : parts) {
            String name = part.trim();
            if (name.isEmpty() || "未知".equals(name) || "暂无".equals(name) || "内详".equals(name)) {
                continue;
            }
            if (seen.add(name)) {
                out.add(new CastMember(name, role, "", isDirector));
                if (++added >= maxAdd) break;
            }
        }
    }

    private static boolean isRedundantRegionCategoryLabel(String token) {
        return "国产剧".equals(token)
                || "大陆剧".equals(token)
                || "内地剧".equals(token)
                || "港剧".equals(token)
                || "港台剧".equals(token)
                || "台剧".equals(token)
                || "美剧".equals(token)
                || "欧美剧".equals(token)
                || "韩剧".equals(token)
                || "日韩剧".equals(token)
                || "日剧".equals(token)
                || "英剧".equals(token)
                || "泰剧".equals(token);
    }

    static java.util.List<String> buildOfficialFactBadges(
            Cms.Video v, SubjectDetails official, int detectedSeasons) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        java.util.Set<String> seenTokens = new java.util.LinkedHashSet<>();
        String videoYear = v == null ? "" : extractFourDigitYear(v.year);
        String officialYear = official != null ? extractFourDigitYear(official.year) : "";
        String year = !officialYear.isEmpty() ? officialYear : videoYear;
        if (v != null && !videoYear.isEmpty() && !officialYear.isEmpty()) {
            int inferredS = TvSeriesScraper.inferVideoSeasonNumber(v);
            try {
                int vy = Integer.parseInt(videoYear);
                int oy = Integer.parseInt(officialYear);
                if (inferredS >= 2 && oy + 1 < vy) {
                    // Do not let a Season-1 Douban record clobber a later season's release year
                    year = videoYear;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (!year.isEmpty() && seenTokens.add(normalizeFactTokenKey(year))) {
            parts.add(year);
        }

        String rawRegion =
                official != null && !official.countries.isEmpty()
                        ? official.countries
                        : (v == null || v.area == null ? "" : v.area.trim());
        if (!rawRegion.isEmpty()) {
            String[] rParts = rawRegion.split("[/,，、;；\\s]+");
            StringBuilder rBuf = new StringBuilder();
            int rAdded = 0;
            for (String r : rParts) {
                String clean = r.trim();
                if (clean.isEmpty()) continue;
                if (!seenTokens.add(normalizeFactTokenKey(clean))) continue;
                if (rBuf.length() > 0) rBuf.append(" / ");
                rBuf.append(clean);
                if (++rAdded >= 2) break;
            }
            if (rBuf.length() > 0) parts.add(rBuf.toString());
        }

        int seasons =
                Math.max(
                        official != null ? official.seasonsCount : 0, Math.max(0, detectedSeasons));
        if (seasons > 1) {
            parts.add("共 " + seasons + " 季");
        }

        String episodeOrDuration = "";
        if (official != null && official.episodesCount > 0) {
            episodeOrDuration = "全 " + official.episodesCount + " 集";
        } else if (v != null && v.lines != null && !v.lines.isEmpty()) {
            int maxEp = 0;
            for (Cms.Line line : v.lines) {
                if (line != null && line.episodes != null && line.episodes.size() > maxEp) {
                    maxEp = line.episodes.size();
                }
            }
            if (maxEp > 1) {
                episodeOrDuration = "共 " + maxEp + " 集";
            } else if (official != null && !official.duration.isEmpty()) {
                episodeOrDuration = official.duration;
            } else if (v.remarks != null && !v.remarks.trim().isEmpty()) {
                episodeOrDuration = v.remarks.trim();
            }
        } else if (official != null && !official.duration.isEmpty()) {
            episodeOrDuration = official.duration;
        } else if (v != null && v.remarks != null && !v.remarks.trim().isEmpty()) {
            episodeOrDuration = v.remarks.trim();
        }
        if (!episodeOrDuration.isEmpty()
                && seenTokens.add(normalizeFactTokenKey(episodeOrDuration))) {
            parts.add(episodeOrDuration);
        }

        String genreText =
                official != null && !official.genres.isEmpty()
                        ? official.genres
                        : (v != null && v.genre != null && !v.genre.trim().isEmpty()
                                ? v.genre.trim()
                                : (v == null || v.tag == null ? "" : v.tag.trim()));
        boolean hasRegionBadge = !rawRegion.isEmpty();
        if (!genreText.isEmpty()) {
            String[] gParts = genreText.split("[/,，、;；\\s]+");
            StringBuilder gBuf = new StringBuilder();
            int gAdded = 0;
            for (String g : gParts) {
                String clean = g.trim();
                if (clean.isEmpty()) continue;
                if (hasRegionBadge && isRedundantRegionCategoryLabel(clean)) continue;
                String normKey = normalizeFactTokenKey(clean);
                if (!seenTokens.add(normKey)) continue;
                if (gBuf.length() > 0) gBuf.append(" / ");
                gBuf.append(clean);
                if (++gAdded >= 2) break;
            }
            if (gBuf.length() > 0) parts.add(gBuf.toString());
        }
        return parts;
    }

    static String formatOfficialFactLine(Cms.Video v, SubjectDetails official) {
        java.util.List<String> parts = buildOfficialFactBadges(v, official, 0);
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) joined.append("  ·  ");
            joined.append(parts.get(i));
        }
        return joined.toString();
    }

    static void resolveSubjectDetails(
            final MainActivity a,
            final Cms.Video v,
            final MainActivity.Done<SubjectDetails> onResolved) {
        if (a == null || v == null || onResolved == null) return;
        if (v.poster != null && v.poster.contains("fixture.test")) return;
        final String rawCleanTitle = normalizeTitleForBackdrop(v.title);
        final int inferredSeason = TvSeriesScraper.inferVideoSeasonNumber(v);
        final TvSeriesScraper.ParsedScrapeQuery parsedTitle =
                TvSeriesScraper.parseScrapeQuery(rawCleanTitle);
        final String cleanTitle =
                (inferredSeason >= 2
                                && parsedTitle.seasonNumber <= 0
                                && !parsedTitle.baseTitle.isEmpty())
                        ? (parsedTitle.baseTitle
                                + " 第"
                                + TvSeriesScraper.toChineseNumeral(inferredSeason)
                                + "季")
                        : rawCleanTitle;
        final String normTarget = normalizeForStrictCompare(cleanTitle);
        if (normTarget.isEmpty() || "选集响应样本".equals(cleanTitle) || "独立调度".equals(cleanTitle)) {
            return;
        }
        final String cleanYear = extractFourDigitYear(v.year);
        final boolean likelyTvSeries =
                inferredSeason > 0
                        || (v.lines != null
                                && !v.lines.isEmpty()
                                && v.lines.get(0) != null
                                && v.lines.get(0).episodes != null
                                && v.lines.get(0).episodes.size() > 1);
        final String cacheKey =
                normTarget + "#s" + inferredSeason + "#" + cleanYear + "#" + (likelyTvSeries ? "tv" : "mv");
        SubjectDetails cached = SUBJECT_DETAILS_CACHE.get(cacheKey);
        if (cached != null && (System.currentTimeMillis() - cached.fetchedAtMs) < 10 * 60 * 1000L) {
            try {
                onResolved.accept(cached);
            } catch (Exception ignored) {
            }
            return;
        }

        final int generation = a.generation;
        final MainActivity.Done<SubjectDetails> uiCallback =
                details ->
                        a.ui.post(
                                () -> {
                                    if (generation == a.generation && !a.isFinishing()) {
                                        try {
                                            onResolved.accept(details);
                                        } catch (Exception ignored) {
                                        }
                                    }
                                });

        java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<SubjectDetails>> listeners =
                new java.util.concurrent.CopyOnWriteArrayList<>();
        listeners.add(uiCallback);
        java.util.concurrent.CopyOnWriteArrayList<MainActivity.Done<SubjectDetails>> existing =
                INFLIGHT_SUBJECT_DETAILS.putIfAbsent(cacheKey, listeners);
        if (existing != null) {
            existing.add(uiCallback);
            return;
        }

        final String directDoubanId = extractDirectDoubanId(v);
        RATING_POOL.execute(
                () -> {
                    SubjectDetails resolved = null;
                    try {
                        DoubanSubjectBundle shared =
                                resolveDoubanSubjectShared(
                                        cleanTitle, cleanYear, directDoubanId, likelyTvSeries);
                        if (shared != null && shared.details != null) {
                            resolved = shared.details;
                            if (resolved.doubanScore >= 2.0) {
                                DoubanScoreRepository.seedScore(
                                        a, cleanTitle, cleanYear, resolved.doubanScore);
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (resolved != null) {
                            SUBJECT_DETAILS_CACHE.put(cacheKey, resolved);
                        }
                        java.util.List<MainActivity.Done<SubjectDetails>> waiters =
                                INFLIGHT_SUBJECT_DETAILS.remove(cacheKey);
                        if (waiters != null && resolved != null) {
                            for (MainActivity.Done<SubjectDetails> cb : waiters) {
                                try {
                                    cb.accept(resolved);
                                } catch (Exception ignored) {
                                }
                            }
                        }
                    }
                });
    }

    static void collectVerifiedBilibiliVerticalCovers(
            String title, String year, Set<String> out) {
        String normTarget = normalizeForStrictCompare(title);
        if (normTarget.isEmpty()) return;
        String normAlt = normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(title));
        int targetYear = parseYearInt(year);

        String[] types = {"media_bangumi", "media_ft"};
        for (String type : types) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                String url =
                        "https://api.bilibili.com/x/web-interface/search/type?search_type="
                                + type
                                + "&keyword="
                                + URLEncoder.encode(title, "UTF-8");
                String json = httpGetText(url, "https://www.bilibili.com/", false, 3800);
                if (json == null || json.isEmpty()) continue;
                JSONObject root = new JSONObject(json);
                JSONObject data = root.optJSONObject("data");
                if (data == null) continue;
                JSONArray results = data.optJSONArray("result");
                if (results == null || results.length() == 0) continue;

                for (int i = 0; i < Math.min(4, results.length()); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String rawItemTitle = item.optString("title");
                    String itemTitle = normalizeForStrictCompare(rawItemTitle);
                    String itemTitleAlt =
                            normalizeForStrictCompare(
                                    extractSequelPrefixBeforeSubtitle(rawItemTitle));
                    if (!normTarget.equals(itemTitle)
                            && !normAlt.equals(itemTitle)
                            && !normTarget.equals(itemTitleAlt)) {
                        continue;
                    }

                    if (targetYear > 0) {
                        long pubtime = item.optLong("pubtime", 0L);
                        if (pubtime > 0) {
                            Calendar cal = Calendar.getInstance();
                            cal.setTimeInMillis(pubtime * 1000L);
                            int pubYear = cal.get(Calendar.YEAR);
                            if (Math.abs(pubYear - targetYear) > 1) continue;
                        }
                    }

                    String vCover = normalizeCoverUrl(item.optString("cover"));
                    if (!vCover.isEmpty()) {
                        out.add(vCover);
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static final String[] REJECTED_PHOTO_KEYWORDS = {
        "花絮",
        "发布会",
        "开机",
        "杀青",
        "路透",
        "首映",
        "宣传",
        "访谈",
        "采访",
        "幕后",
        "片场",
        "工作照",
        "现场",
        "截图",
        "字幕",
        "合影",
        "签名",
        "红毯",
        "颁奖",
        "活动",
        "粉丝",
        "杂志",
        "写真",
        "动图",
        "表情包",
        "gif",
        "meme",
        "behind the scenes",
        "premiere",
        "press",
        "interview",
        "event",
        "backstage"
    };

    private static final String[] OFFICIAL_POSTER_KEYWORDS = {
        "海报",
        "壁纸",
        "横版",
        "横屏",
        "官方",
        "主视觉",
        "概念",
        "终极",
        "定档",
        "剧集海报",
        "poster",
        "wallpaper",
        "key art",
        "banner"
    };

    /**
     * Pure landscape artwork scorer: strongly prefers official HD horizontal wallpapers (W) and
     * official landscape posters (R) over stills (S), enforces 16:9-friendly aspect ratio and HD
     * resolution, and rejects behind-the-scenes/event/subtitle/portrait frames.
     */
    static int scoreLandscapePhoto(int w, int h, String desc, String photoType) {
        if (w < 800 || h < 420) return -1;
        float ar = (float) w / h;
        if (ar < 1.45f || ar > 2.45f) return -1;
        String low = desc == null ? "" : desc.trim().toLowerCase(Locale.ROOT);
        if (!low.isEmpty()) {
            for (String kw : REJECTED_PHOTO_KEYWORDS) {
                if (low.contains(kw)) return -1;
            }
        }
        int score;
        if ("W".equalsIgnoreCase(photoType)) score = 140;
        else if ("R".equalsIgnoreCase(photoType)) score = 120;
        else if ("H".equalsIgnoreCase(photoType)) score = 110;
        else score = 55;

        if (w >= 1920) score += 36;
        else if (w >= 1280) score += 24;
        else if (w >= 1000) score += 12;

        float arDiff = Math.abs(ar - 1.778f);
        if (arDiff <= 0.14f) score += 28;
        else if (arDiff <= 0.28f) score += 14;
        else if (arDiff > 0.45f) score -= 12;

        if (!low.isEmpty()) {
            for (String kw : OFFICIAL_POSTER_KEYWORDS) {
                if (low.contains(kw)) {
                    score += 20;
                    break;
                }
            }
        }
        return score;
    }

    static java.util.List<String> extractBestDoubanLandscapeUrls(
            String photosJson, String photoType) {
        java.util.List<String> result = new java.util.ArrayList<>();
        if (photosJson == null || !photosJson.trim().startsWith("{")) return result;
        try {
            JSONObject root = new JSONObject(photosJson);
            JSONArray photos = root.optJSONArray("photos");
            if (photos == null || photos.length() == 0) return result;
            java.util.List<Object[]> scored = new java.util.ArrayList<>();
            for (int i = 0; i < photos.length(); i++) {
                JSONObject p = photos.optJSONObject(i);
                if (p == null) continue;
                JSONObject img = p.optJSONObject("image");
                if (img == null) continue;
                JSONObject chosen = img.optJSONObject("raw");
                if (chosen == null || chosen.optString("url", "").trim().isEmpty()) {
                    chosen = img.optJSONObject("large");
                }
                if (chosen == null || chosen.optString("url", "").trim().isEmpty()) {
                    chosen = img.optJSONObject("normal");
                }
                if (chosen == null) continue;
                int w = chosen.optInt("width", 0);
                int h = chosen.optInt("height", 0);
                String u = chosen.optString("url", "").trim();
                if (u.isEmpty()) continue;
                if (w <= 0 || h <= 0) {
                    JSONObject large = img.optJSONObject("large");
                    if (large != null) {
                        w = large.optInt("width", w);
                        h = large.optInt("height", h);
                    }
                }
                String desc =
                        (p.optString("description", "")
                                        + " "
                                        + p.optString("title", "")
                                        + " "
                                        + p.optString("subtype", ""))
                                .trim();
                int score = scoreLandscapePhoto(w, h, desc, photoType);
                if (score > 0) {
                    long pixelArea = (long) w * (long) h;
                    scored.add(
                            new Object[] {
                                Integer.valueOf(score),
                                Long.valueOf(pixelArea),
                                ImageLoader.upgradePosterUrl(u, true, true)
                            });
                }
            }
            java.util.Collections.sort(
                    scored,
                    (a, b) -> {
                        int cmp = Integer.compare((Integer) b[0], (Integer) a[0]);
                        return cmp != 0 ? cmp : Long.compare((Long) b[1], (Long) a[1]);
                    });
            for (int i = 0; i < Math.min(4, scored.size()); i++) {
                result.add((String) scored.get(i)[2]);
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static void collectDoubanOfficialPhotosParallel(
            final String subjectId, String primaryKind, String secondaryKind, Set<String> out) {
        if (subjectId == null || subjectId.isEmpty() || Thread.currentThread().isInterrupted()) {
            return;
        }
        final String referer = "https://m.douban.com/movie/subject/" + subjectId + "/";
        final String[][] specs = {
            {primaryKind, "W", "12"},
            {primaryKind, "R", "16"},
            {secondaryKind, "W", "12"}
        };
        java.util.List<java.util.concurrent.Future<java.util.List<String>>> futs =
                new java.util.ArrayList<>(specs.length);
        for (final String[] spec : specs) {
            futs.add(
                    SUB_PROBE_POOL.submit(
                            () -> {
                                if (Thread.currentThread().isInterrupted()) {
                                    return java.util.Collections.emptyList();
                                }
                                String photosUrl =
                                        "https://m.douban.com/rexxar/api/v2/"
                                                + spec[0]
                                                + "/"
                                                + subjectId
                                                + "/photos?type="
                                                + spec[1]
                                                + "&count="
                                                + spec[2];
                                String photosJson = httpGetText(photosUrl, referer, true, 1500);
                                return extractBestDoubanLandscapeUrls(photosJson, spec[1]);
                            }));
        }
        long deadlineNs =
                System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(1750L);
        try {
            for (int i = 0; i < futs.size(); i++) {
                if (Thread.currentThread().isInterrupted()) break;
                long remNs = Math.max(40_000_000L, deadlineNs - System.nanoTime());
                try {
                    java.util.List<String> ranked =
                            futs.get(i).get(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                    if (ranked != null && !ranked.isEmpty()) {
                        out.addAll(ranked);
                        if (i == 0) break;
                    }
                } catch (Throwable ignored) {
                }
            }
        } finally {
            for (java.util.concurrent.Future<java.util.List<String>> f : futs) {
                if (!f.isDone()) f.cancel(true);
            }
        }
    }

    static void collectDoubanOfficialPhotosById(
            String subjectId, boolean likelyTvSeries, Set<String> out) {
        if (subjectId == null || subjectId.isEmpty()) return;
        String primaryKind = likelyTvSeries ? "tv" : "movie";
        String secondaryKind = likelyTvSeries ? "movie" : "tv";
        collectDoubanOfficialPhotosParallel(subjectId, primaryKind, secondaryKind, out);
    }

    static void collectDoubanStillsById(
            String subjectId, boolean likelyTvSeries, Set<String> out) {
        if (subjectId == null || subjectId.isEmpty()) return;
        String[] kinds =
                likelyTvSeries ? new String[] {"tv", "movie"} : new String[] {"movie", "tv"};
        String referer = "https://m.douban.com/movie/subject/" + subjectId + "/";
        for (String kind : kinds) {
            if (Thread.currentThread().isInterrupted()) return;
            String photosUrl =
                    "https://m.douban.com/rexxar/api/v2/"
                            + kind
                            + "/"
                            + subjectId
                            + "/photos?type=S&count=20";
            String photosJson = httpGetText(photosUrl, referer, true, 1600);
            java.util.List<String> ranked = extractBestDoubanLandscapeUrls(photosJson, "S");
            if (!ranked.isEmpty()) {
                out.addAll(ranked);
                return;
            }
        }
    }

    static void collectVerifiedDoubanOfficialLandscape(
            String title,
            String year,
            String actor,
            String director,
            boolean likelyTvSeries,
            Set<String> out) {
        try {
            java.util.List<DoubanCandidate> cands = findVerifiedDoubanSubjects(title, year);
            if (cands.isEmpty()) return;
            for (int cIdx = 0; cIdx < Math.min(2, cands.size()) && out.isEmpty(); cIdx++) {
                DoubanCandidate cand = cands.get(cIdx);
                String bestId = cand.id;
                if (bestId == null || bestId.isEmpty()) continue;
                String primaryKind = (cand.isTv || likelyTvSeries) ? "tv" : "movie";
                String secondaryKind = "tv".equals(primaryKind) ? "movie" : "tv";
                collectDoubanOfficialPhotosParallel(bestId, primaryKind, secondaryKind, out);
            }
        } catch (Exception ignored) {
        }
    }

    static void collectVerifiedDoubanOfficialLandscape(
            String title,
            String year,
            String actor,
            String director,
            boolean likelyTvSeries,
            Set<String> out,
            String photoType) {
        try {
            java.util.List<DoubanCandidate> cands = findVerifiedDoubanSubjects(title, year);
            if (cands.isEmpty()) return;

            String[] officialTypes = {photoType};
            for (int cIdx = 0; cIdx < Math.min(2, cands.size()) && out.isEmpty(); cIdx++) {
                DoubanCandidate cand = cands.get(cIdx);
                String bestId = cand.id;
                if (bestId == null || bestId.isEmpty()) continue;
                String[] kinds =
                        (cand.isTv || likelyTvSeries)
                                ? new String[] {"tv", "movie"}
                                : new String[] {"movie", "tv"};
                String referer = "https://m.douban.com/movie/subject/" + bestId + "/";
                for (String kind : kinds) {
                    for (String pType : officialTypes) {
                        if (Thread.currentThread().isInterrupted()) return;
                        String photosUrl =
                                "https://m.douban.com/rexxar/api/v2/"
                                        + kind
                                        + "/"
                                        + bestId
                                        + "/photos?type="
                                        + pType
                                        + "&count="
                                        + ("W".equals(pType) ? 12 : 16);
                        String photosJson = httpGetText(photosUrl, referer, true, 2200);
                        java.util.List<String> ranked =
                                extractBestDoubanLandscapeUrls(photosJson, pType);
                        if (!ranked.isEmpty()) {
                            out.addAll(ranked);
                            return;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    static void collectVerifiedDoubanStillsFallback(
            String title, String year, boolean likelyTvSeries, Set<String> out) {
        try {
            java.util.List<DoubanCandidate> cands = findVerifiedDoubanSubjects(title, year);
            if (cands.isEmpty()) return;

            for (int cIdx = 0; cIdx < Math.min(2, cands.size()) && out.isEmpty(); cIdx++) {
                DoubanCandidate cand = cands.get(cIdx);
                String bestId = cand.id;
                if (bestId == null || bestId.isEmpty()) continue;
                String[] kinds =
                        (cand.isTv || likelyTvSeries)
                                ? new String[] {"tv", "movie"}
                                : new String[] {"movie", "tv"};
                String referer = "https://m.douban.com/movie/subject/" + bestId + "/";
                for (String kind : kinds) {
                    if (!out.isEmpty() || Thread.currentThread().isInterrupted()) break;
                    String photosUrl =
                            "https://m.douban.com/rexxar/api/v2/"
                                    + kind
                                    + "/"
                                    + bestId
                                    + "/photos?type=S&count=20";
                    String photosJson = httpGetText(photosUrl, referer, true, 3600);
                    java.util.List<String> ranked = extractBestDoubanLandscapeUrls(photosJson, "S");
                    if (!ranked.isEmpty()) {
                        out.addAll(ranked);
                        return;
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    static void collectVerifiedBilibiliHorizontalCovers(
            String title, String year, Set<String> out) {
        String normTarget = normalizeForStrictCompare(title);
        if (normTarget.isEmpty()) return;
        String normAlt = normalizeForStrictCompare(extractSequelPrefixBeforeSubtitle(title));
        boolean wantMotionComic = title != null && title.contains("动态漫");
        int targetYear = parseYearInt(year);

        String[] types = {"media_bangumi", "media_ft"};
        for (String type : types) {
            if (Thread.currentThread().isInterrupted()) return;
            try {
                String url =
                        "https://api.bilibili.com/x/web-interface/search/type?search_type="
                                + type
                                + "&keyword="
                                + URLEncoder.encode(title, "UTF-8");
                String json = httpGetText(url, "https://search.bilibili.com/", false, 2200);
                if (json == null || json.isEmpty()) continue;
                JSONObject root = new JSONObject(json);
                JSONObject data = root.optJSONObject("data");
                if (data == null) continue;
                JSONArray results = data.optJSONArray("result");
                if (results == null || results.length() == 0) continue;

                for (int i = 0; i < Math.min(5, results.length()); i++) {
                    JSONObject item = results.optJSONObject(i);
                    if (item == null) continue;
                    String rawItemTitle = item.optString("title", "");
                    String stylesDesc =
                            item.optString("styles", "") + " " + item.optString("desc", "");
                    boolean candMotionComic =
                            rawItemTitle.contains("动态漫") || stylesDesc.contains("动态漫");
                    if (candMotionComic != wantMotionComic) continue;

                    String itemTitle = normalizeForStrictCompare(rawItemTitle);
                    String itemTitleAlt =
                            normalizeForStrictCompare(
                                    extractSequelPrefixBeforeSubtitle(rawItemTitle));
                    if (!normTarget.equals(itemTitle)
                            && !normAlt.equals(itemTitle)
                            && !normTarget.equals(itemTitleAlt)) {
                        continue;
                    }

                    if (targetYear > 0) {
                        long pubtime = item.optLong("pubtime", 0L);
                        if (pubtime > 0) {
                            Calendar cal = Calendar.getInstance();
                            cal.setTimeInMillis(pubtime * 1000L);
                            int pubYear = cal.get(Calendar.YEAR);
                            if (Math.abs(pubYear - targetYear) > 1) continue;
                        }
                    }

                    int before = out.size();
                    String[] coverFields = {
                        "horizontal_cover_16_9", "horizontal_cover_16_10", "horizontal_cover"
                    };
                    for (String field : coverFields) {
                        String hCover = normalizeCoverUrl(item.optString(field, ""));
                        if (!hCover.isEmpty()
                                && !TvClearLogoResolver.isPersonOrAvatarImageUrl(hCover)) {
                            out.add(hCover);
                        }
                    }
                    JSONArray eps = item.optJSONArray("eps");
                    if (eps != null) {
                        for (int e = 0; e < Math.min(3, eps.length()); e++) {
                            JSONObject ep = eps.optJSONObject(e);
                            if (ep == null) continue;
                            String epCover = normalizeCoverUrl(ep.optString("cover", ""));
                            if (!epCover.isEmpty()
                                    && !TvClearLogoResolver.isPersonOrAvatarImageUrl(epCover)) {
                                out.add(epCover);
                            }
                        }
                    }
                    if (out.size() > before) {
                        return;
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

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
        return val.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replaceAll("[\\u0000-\\u001f]", "")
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
            Matcher ym = Pattern.compile("(?<!\\d)(19\\d{2}|20\\d{2})(?!\\d)").matcher(cap);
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
                String escaped = Pattern.quote(title);
                if (!Pattern.compile("(?<![\\u4e00-\\u9fff])" + escaped + "(?![\\u4e00-\\u9fff])")
                        .matcher(cap)
                        .find()) {
                    return false;
                }
            }
        } else if (title.length() <= 4 && title.matches("^[\\u4e00-\\u9fff]{3,4}$")) {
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
                } catch (Throwable ignored) {
                }
            }
        } finally {
            for (java.util.concurrent.Future<java.util.List<String>> f : futs) {
                if (!f.isDone()) f.cancel(true);
            }
        }
    }

    private static int parseYearInt(String y) {
        if (y == null || y.isEmpty()) return 0;
        try {
            return Integer.parseInt(y.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static String normalizeCoverUrl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String url = raw.trim();
        if (url.startsWith("//")) url = "https:" + url;
        else if (url.startsWith("http://")) url = "https://" + url.substring(7);
        if (url.contains("img9.doubanio.com")) {
            url = url.replace("img9.doubanio.com", "img3.doubanio.com");
        }
        int at = url.indexOf('@');
        if (at > 0) url = url.substring(0, at);
        return url;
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
                headers.put("Cookie", SESSION_BILI_COOKIE);
                headers.put("Accept", "application/json, text/plain, */*");
            } else if (urlStr.contains("douban.com")) {
                headers.put("Cookie", "bid=" + SESSION_DOUBAN_BID);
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
                conn.setRequestProperty("Cookie", SESSION_BILI_COOKIE);
                conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            } else if (urlStr != null && urlStr.contains("douban.com")) {
                conn.setRequestProperty("Cookie", "bid=" + SESSION_DOUBAN_BID);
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
                if (conn != null) conn.disconnect();
            }
        }
        return null;
    }

}
