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
    private static final java.util.regex.Pattern RX_LATIN_WORD = java.util.regex.Pattern.compile(".*[A-Za-z]{3,}.*");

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
    static final String SESSION_DOUBAN_BID = generateDoubanBid();
    static final String SESSION_BILI_COOKIE = generateBiliSessionCookie();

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
        return KinoImmersiveFactAndCastSupport.extractDoubanScoreFromText(text);
    }

    static int extractRtPercentFromText(String text) {
        return KinoImmersiveFactAndCastSupport.extractRtPercentFromText(text);
    }

    private static String stripHtmlSnippet(String rawHtml) {
        return KinoScraperTextNormalizer.stripHtmlSnippet(rawHtml);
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
            Matcher ym = KinoScraperTextNormalizer.WORD_YEAR_PAT.matcher(plain);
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
        Matcher algoBlocks = KinoScraperTextNormalizer.BING_ALGO_BLOCK_PAT.matcher(html);
        Pattern rtPat = KinoScraperTextNormalizer.BING_RT_PAT;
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
                Matcher directPct = KinoScraperTextNormalizer.DIRECT_PCT_PAT.matcher(plain);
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
        Matcher algoBlocks = KinoScraperTextNormalizer.BING_ALGO_BLOCK_PAT.matcher(html);
        Pattern dbPat = KinoScraperTextNormalizer.BING_DOUBAN_PAT;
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
                                KinoScraperTextNormalizer.DOUBAN_SUBJECT_ITEM_PAT.matcher(html);
                        while (itemMatcher.find()) {
                            String sid = itemMatcher.group(1).trim();
                            String body = itemMatcher.group(2);
                            Matcher tm =
                                    KinoScraperTextNormalizer.DOUBAN_SUBJECT_TITLE_PAT.matcher(body);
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
                            Matcher im = KinoScraperTextNormalizer.HTML_IMG_SRC_PAT.matcher(body);
                            if (im.find() && !hasDefaultImg) {
                                imgUrl = im.group(1).trim();
                            }
                            double rating = 0.0;
                            Matcher rm =
                                    KinoScraperTextNormalizer.DOUBAN_RATING_ATTR_PAT.matcher(body);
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
                Matcher metaDesc = KinoScraperTextNormalizer.META_DESC_PAT.matcher(baikeHtml);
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
                                                if (RX_LATIN_WORD.matcher(ak).matches()) {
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
                            if (RX_LATIN_WORD.matcher(ak).matches()) {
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
        return KinoImmersiveFactAndCastSupport.joinJsonStringArray(arr, sep, maxItems);
    }

    static String normalizeFactTokenKey(String raw) {
        return KinoImmersiveFactAndCastSupport.normalizeFactTokenKey(raw);
    }

    private static void appendDoubanPeopleArray(
            JSONArray arr,
            boolean isDirector,
            java.util.List<CastMember> out,
            java.util.Set<String> seen) {
        KinoImmersiveFactAndCastSupport.appendDoubanPeopleArray(arr, isDirector, out, seen);
    }

    private static CastMember parseDoubanPersonObject(JSONObject p, boolean isDirector) {
        return KinoImmersiveFactAndCastSupport.parseDoubanPersonObject(p, isDirector);
    }

    static java.util.List<CastMember> parseCastNamesFallback(String director, String actor) {
        return KinoImmersiveFactAndCastSupport.parseCastNamesFallback(director, actor);
    }

    static java.util.List<String> buildOfficialFactBadges(
            Cms.Video v, SubjectDetails official, int detectedSeasons) {
        return KinoImmersiveFactAndCastSupport.buildOfficialFactBadges(v, official, detectedSeasons);
    }

    static String formatOfficialFactLine(Cms.Video v, SubjectDetails official) {
        return KinoImmersiveFactAndCastSupport.formatOfficialFactLine(v, official);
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

    static int scoreLandscapePhoto(int w, int h, String desc, String photoType) {
        return KinoImmersiveFactAndCastSupport.scoreLandscapePhoto(w, h, desc, photoType);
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

    static java.util.List<String> parseBingLandscapeCandidates(
            String html, String targetTitle, String targetYear) {
        return ImmersiveScraperBingAndHttpSupport.parseBingLandscapeCandidates(
                html, targetTitle, targetYear);
    }

    static boolean matchesBingLandscapeCaption(
            String rawCap,
            String cleanTitle,
            int targetYear,
            boolean wantMotionComic,
            String imageUrl) {
        return ImmersiveScraperBingAndHttpSupport.matchesBingLandscapeCaption(
                rawCap, cleanTitle, targetYear, wantMotionComic, imageUrl);
    }

    static void collectBingLandscapeFallback(
            String cleanTitle, String cleanYear, Set<String> out) {
        ImmersiveScraperBingAndHttpSupport.collectBingLandscapeFallback(cleanTitle, cleanYear, out);
    }

    private static int parseYearInt(String y) {
        return KinoImmersiveFactAndCastSupport.parseYearInt(y);
    }

    private static String normalizeCoverUrl(String raw) {
        return KinoImmersiveFactAndCastSupport.normalizeCoverUrl(raw);
    }

    static String httpGetText(
            String urlStr, String referer, boolean mobileUa, int timeoutMs) {
        return ImmersiveScraperBingAndHttpSupport.httpGetText(urlStr, referer, mobileUa, timeoutMs);
    }

    static byte[] downloadImageBytes(
            android.content.Context ctx, String urlStr, int timeoutMs) {
        return ImmersiveScraperBingAndHttpSupport.downloadImageBytes(ctx, urlStr, timeoutMs);
    }
}
