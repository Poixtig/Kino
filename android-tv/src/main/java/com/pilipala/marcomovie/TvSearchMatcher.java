package com.pilipala.marcomovie;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Source result order, displayable records and stable identity for the TV search pages. */
public final class TvSearchMatcher {
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern DECOR_PUNCT =
            Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\]+");

    private TvSearchMatcher() {}

    /**
     * Strict title/query normalization:
     * <ul>
     *   <li>Unicode NFKC (folds full-width Latin/digits/ideographic spaces cleanly)</li>
     *   <li>trim leading/trailing whitespace and collapse repeated whitespace to a single space</li>
     *   <li>{@code Locale.ROOT} lowercase folding</li>
     *   <li>PRESERVES meaningful punctuation (e.g. {@code C++} vs {@code C}), digits, season tags
     *       ({@code 第一季}/{@code 第二季}), sequel numerals, editions, and subtitles</li>
     * </ul>
     */
    public static String normalizeStrictPublic(String raw) {
        return normalizeStrict(raw);
    }

    static String normalizeStrict(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        String trimmed = nfkc.trim();
        if (trimmed.isEmpty()) return "";
        return MULTI_SPACE.matcher(trimmed).replaceAll(" ").toLowerCase(Locale.ROOT);
    }

    /** Returns true when {@code raw} contains only ASCII or Unicode whitespace (e.g. U+3000, U+00A0). */
    static boolean isBlankQuery(String raw) {
        return normalizeStrict(raw).isEmpty();
    }

    /**
     * Escapes {@code %} and {@code :} so {@link #stableKey(String, String)} is bijective across
     * arbitrary {@code (siteKey, vodId)} pairs while leaving plain keys (without colons or percent
     * signs) unchanged.
     */
    static String encodeKeyPart(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int len = raw.length();
        boolean needsEscape = false;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '%' || c == ':') {
                needsEscape = true;
                break;
            }
        }
        if (!needsEscape) return raw;
        StringBuilder sb = new StringBuilder(len + 8);
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '%') sb.append("%25");
            else if (c == ':') sb.append("%3A");
            else sb.append(c);
        }
        return sb.toString();
    }

    /** Exact inverse of {@link #encodeKeyPart(String)}. */
    static String decodeKeyPart(String encoded) {
        if (encoded == null || encoded.isEmpty()) return "";
        if (encoded.indexOf('%') < 0) return encoded;
        int len = encoded.length();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = encoded.charAt(i);
            if (c == '%' && i + 2 < len) {
                char h1 = encoded.charAt(i + 1);
                char h2 = encoded.charAt(i + 2);
                if (h1 == '3' && (h2 == 'A' || h2 == 'a')) {
                    sb.append(':');
                    i += 2;
                    continue;
                }
                if (h1 == '2' && h2 == '5') {
                    sb.append('%');
                    i += 2;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** Bijective canonical string key for a {@code (siteKey, vodId)} pair. */
    static String stableKey(String siteKey, String vodId) {
        return encodeKeyPart(siteKey) + ":" + encodeKeyPart(vodId);
    }

    /** Unambiguous two-field identity for a search hit ({@code siteKey}, {@code vodId}). */
    public static final class HitId {
        final String siteKey;
        final String vodId;

        HitId(String siteKey, String vodId) {
            this.siteKey = siteKey == null ? "" : siteKey;
            this.vodId = vodId == null ? "" : vodId;
        }

        String stableKey() {
            return TvSearchMatcher.stableKey(siteKey, vodId);
        }

        /**
         * Decodes a canonical {@link #stableKey()} containing exactly one unescaped {@code ':'}.
         * Returns {@code null} for malformed or legacy unencoded multi-colon strings.
         */
        static HitId parseKey(String rawKey) {
            if (rawKey == null || rawKey.isEmpty()) return null;
            int sep = rawKey.indexOf(':');
            if (sep <= 0 || rawKey.indexOf(':', sep + 1) >= 0) return null;
            String site = decodeKeyPart(rawKey.substring(0, sep));
            String vod = decodeKeyPart(rawKey.substring(sep + 1));
            if (site.isEmpty() || vod.isEmpty()) return null;
            return new HitId(site, vod);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof HitId)) return false;
            HitId other = (HitId) obj;
            return siteKey.equals(other.siteKey) && vodId.equals(other.vodId);
        }

        @Override
        public int hashCode() {
            return 31 * siteKey.hashCode() + vodId.hashCode();
        }

        @Override
        public String toString() {
            return stableKey();
        }
    }

    public static final class Hit {
        final Cms.Site site;
        final Cms.Video video;
        final HitId hitId;

        Hit(Cms.Site site, Cms.Video video) {
            this.site = site;
            this.video = video;
            this.hitId = new HitId(site.key, video.id);
        }

        HitId hitId() {
            return hitId;
        }

        String stableKey() {
            return hitId.stableKey();
        }
    }

    private static final class SourceVideoOrder
            implements SearchVariants.VideoMatch, SearchVariants.VideoRanker {
        public boolean test(Cms.Video video) {
            return isSourceVideo(video);
        }

        public void rank(List<Cms.Video> videos, String siteName) {
            // A plain predicate would trigger the shared pipeline's fallback genre ranking.
        }
    }

    static final SearchVariants.VideoMatch SOURCE_VIDEOS = new SourceVideoOrder();

    static boolean isSourceVideo(Cms.Video video) {
        return video != null
                && video.id != null
                && !video.id.isEmpty()
                && !video.id.startsWith("msearch:")
                && video.title != null
                && !video.title.trim().isEmpty();
    }

    /** Keep source arrival order and the order supplied by each site, including same-title editions. */
    static List<Hit> sourceHits(
            Iterable<GlobalSearchScreen.SourceResult> sources, String activeFilter) {
        List<Hit> hits = new ArrayList<>();
        LinkedHashSet<HitId> seen = new LinkedHashSet<>();
        for (GlobalSearchScreen.SourceResult group : sources) {
            if (group == null || group.site == null || group.videos == null) continue;
            if (activeFilter != null
                    && !activeFilter.isEmpty()
                    && !activeFilter.equals(group.site.key)) continue;
            for (Cms.Video video : group.videos) {
                if (!isSourceVideo(video)) continue;
                Hit hit = new Hit(group.site, video);
                if (seen.add(hit.hitId)) hits.add(hit);
            }
        }
        return hits;
    }

    public static String normalizeCompact(String raw) {
        String s = normalizeStrict(raw);
        if (s.isEmpty()) return "";
        return DECOR_PUNCT.matcher(s).replaceAll("");
    }

    private static boolean isOrderedSubsequence(String text, String pattern) {
        if (pattern.isEmpty()) return true;
        int pi = 0;
        int plen = pattern.length();
        for (int i = 0; i < text.length() && pi < plen; i++) {
            if (text.charAt(i) == pattern.charAt(pi)) pi++;
        }
        return pi == plen;
    }

    private static int matchedUniqueCharCount(String text, String pattern) {
        if (text.isEmpty() || pattern.isEmpty()) return 0;
        int matched = 0;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (text.indexOf(c) >= 0) matched++;
        }
        return matched;
    }

    /**
     * Computes match relevance tier for a video title against a query.
     *
     * <p>Exact mode ({@code exactMode == true}): strictly requires exact title equality, prefix
     * match, contiguous substring containment, or (for multi-word queries) every token present.
     * Unrelated results return {@code 0} and are excluded.
     *
     * <p>Fuzzy mode ({@code exactMode == false}): keeps exact/prefix/substring/sequel-variant/
     * ordered-subsequence/partial-overlap hits sorted by relevance, and filters out zero-overlap
     * CMS spam when at least one relevant hit exists.
     */
    public static int matchTier(String rawTitle, String rawQuery, boolean exactMode) {
        String strictQ = normalizeStrict(rawQuery);
        if (strictQ.isEmpty()) return 1;
        String strictT = normalizeStrict(rawTitle);
        if (strictT.isEmpty()) return 0;
        String compactQ = normalizeCompact(strictQ);
        String compactT = normalizeCompact(strictT);
        if (compactQ.isEmpty() || compactT.isEmpty()) return 0;

        if (strictT.equals(strictQ) || compactT.equals(compactQ)) return 5;
        if (strictT.startsWith(strictQ) || compactT.startsWith(compactQ)) return 4;
        if (strictT.contains(strictQ) || compactT.contains(compactQ)) return 3;

        String[] tokens = strictQ.split(" ");
        if (tokens.length > 1) {
            boolean allTokens = true;
            for (String tok : tokens) {
                String ct = normalizeCompact(tok);
                if (!ct.isEmpty() && !compactT.contains(ct)) {
                    allTokens = false;
                    break;
                }
            }
            if (allTokens) return 3;
        }

        if (exactMode) {
            return 0;
        }

        // Fuzzy mode: check sequel numeral variants (e.g. "三体2" <-> "三体第二季")
        List<String> variants = SearchVariants.sequelVariants(rawQuery);
        for (String v : variants) {
            String cv = normalizeCompact(v);
            if (!cv.isEmpty() && compactT.contains(cv)) return 2;
        }

        // Ordered subsequence (e.g. "流浪2" -> "流浪地球2")
        if (compactQ.length() >= 2 && isOrderedSubsequence(compactT, compactQ)) {
            return 2;
        }

        // Partial character overlap (>= 50% of query characters present in title)
        int overlap = matchedUniqueCharCount(compactT, compactQ);
        if (compactQ.length() == 1) {
            return overlap >= 1 ? 1 : 0;
        }
        if (overlap * 2 >= compactQ.length()) {
            return 1;
        }
        return 0;
    }

    /**
     * Filters and stably ranks hits according to {@code exactMode}.
     * Within each relevance tier, original source arrival order is strictly preserved.
     */
    public static List<Hit> filterAndRankHits(
            List<Hit> rawHits, String rawQuery, boolean exactMode) {
        if (rawHits == null || rawHits.isEmpty()) return rawHits == null ? new ArrayList<>() : rawHits;
        if (isBlankQuery(rawQuery)) return rawHits;

        List<Hit> t5 = new ArrayList<>();
        List<Hit> t4 = new ArrayList<>();
        List<Hit> t3 = new ArrayList<>();
        List<Hit> t2 = new ArrayList<>();
        List<Hit> t1 = new ArrayList<>();
        List<Hit> t0 = new ArrayList<>();

        for (Hit h : rawHits) {
            String title = h != null && h.video != null ? h.video.title : "";
            int tier = matchTier(title, rawQuery, exactMode);
            switch (tier) {
                case 5:
                    t5.add(h);
                    break;
                case 4:
                    t4.add(h);
                    break;
                case 3:
                    t3.add(h);
                    break;
                case 2:
                    t2.add(h);
                    break;
                case 1:
                    t1.add(h);
                    break;
                default:
                    t0.add(h);
                    break;
            }
        }

        int relevantCount = t5.size() + t4.size() + t3.size() + t2.size() + t1.size();
        List<Hit> out = new ArrayList<>(exactMode ? relevantCount : rawHits.size());
        out.addAll(t5);
        out.addAll(t4);
        out.addAll(t3);
        if (!exactMode) {
            out.addAll(t2);
            out.addAll(t1);
            // Only keep zero-overlap CMS fallback items if no relevant hit exists at all
            if (relevantCount == 0) {
                out.addAll(t0);
            }
        }
        return out;
    }
}
