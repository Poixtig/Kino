package com.pilipala.marcomovie;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Source result order, displayable records and stable identity for the TV search pages. */
public final class TvSearchMatcher {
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
        return KinoSearchMatcherScoringSupport.normalizeStrict(raw);
    }

    static boolean isBlankQuery(String raw) {
        return normalizeStrict(raw).isEmpty();
    }

    static String encodeKeyPart(String raw) {
        return KinoSearchMatcherScoringSupport.encodeKeyPart(raw);
    }

    static String decodeKeyPart(String encoded) {
        return KinoSearchMatcherScoringSupport.decodeKeyPart(encoded);
    }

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
        final int sourceCount;
        final String qualityBadge;
        final int qualityScore;
        final String masterKey;

        Hit(Cms.Site site, Cms.Video video) {
            this(site, video, 1, qualityBadge(site, video), qualityScore(site, video), "");
        }

        Hit(
                Cms.Site site,
                Cms.Video video,
                int sourceCount,
                String qualityBadge,
                int qualityScore,
                String masterKey) {
            this.site = site;
            this.video = video;
            this.hitId = new HitId(site.key, video.id);
            this.sourceCount = Math.max(1, sourceCount);
            this.qualityBadge = qualityBadge == null ? "" : qualityBadge;
            this.qualityScore = qualityScore;
            this.masterKey = masterKey == null ? "" : masterKey;
        }

        HitId hitId() {
            return hitId;
        }

        String stableKey() {
            return !masterKey.isEmpty() ? masterKey : hitId.stableKey();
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
        return KinoSearchMatcherScoringSupport.normalizeCompact(raw);
    }

    public static int matchTier(String rawTitle, String rawQuery, boolean exactMode) {
        return KinoSearchMatcherScoringSupport.matchTier(rawTitle, rawQuery, exactMode);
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

    public static int qualityScore(Cms.Site site, Cms.Video video) {
        return KinoSearchMatcherScoringSupport.qualityScore(site, video);
    }

    public static String qualityBadge(Cms.Site site, Cms.Video video) {
        return KinoSearchMatcherScoringSupport.qualityBadge(site, video);
    }

    static String masterTitleKey(Cms.Video video) {
        return KinoSearchMatcherScoringSupport.masterTitleKey(video);
    }

    private static final class MasterGroup {
        final String titleKey;
        String year;
        final int firstIndex;
        final Set<String> siteKeys = new HashSet<>();
        Hit bestHit;
        int bestMatchTier;
        int bestQualityScore;

        MasterGroup(String titleKey, String year, int firstIndex, Hit initialHit, int tier, int score) {
            this.titleKey = titleKey;
            this.year = year;
            this.firstIndex = firstIndex;
            this.bestHit = initialHit;
            this.bestMatchTier = tier;
            this.bestQualityScore = score;
            if (initialHit.site != null && initialHit.site.key != null) {
                siteKeys.add(initialHit.site.key);
            }
        }

        void absorb(Hit hit, int tier, int score, String candidateYear) {
            if (hit.site != null && hit.site.key != null) {
                siteKeys.add(hit.site.key);
            }
            if (year.isEmpty() && !candidateYear.isEmpty()) {
                year = candidateYear;
            }
            if (tier > bestMatchTier) {
                bestMatchTier = tier;
            }
            if (score > bestQualityScore) {
                bestQualityScore = score;
                bestHit = hit;
            }
        }

        String masterKey() {
            return "master:" + titleKey + (year.isEmpty() ? "" : "|" + year);
        }
    }

    /**
     * Folds multi-source duplicate hits sharing the same normalized title + release year into a
     * single Master Card, selecting the highest quality/media-weighted source as the default
     * recommendation and sorting stably by (relevance tier, quality score, source count, arrival).
     */
    public static List<Hit> aggregateMasterHits(
            List<Hit> rankedHits, String rawQuery, boolean exactMode) {
        if (rankedHits == null || rankedHits.isEmpty()) {
            return new ArrayList<>();
        }
        List<MasterGroup> groups = new ArrayList<>();
        Map<String, List<MasterGroup>> byTitle = new HashMap<>();

        for (int i = 0; i < rankedHits.size(); i++) {
            Hit h = rankedHits.get(i);
            if (h == null || h.site == null || h.video == null) continue;
            String titleKey = masterTitleKey(h.video);
            if (titleKey.isEmpty()) {
                titleKey = h.hitId.stableKey();
            }
            String year = TvTitleNormalizer.extractYearFallback(h.video.year, h.video.title);
            String cleanTitle = TvTitleNormalizer.cleanDisplayTitle(h.video.title);
            int tier =
                    isBlankQuery(rawQuery)
                            ? 1
                            : Math.max(
                                    matchTier(h.video.title, rawQuery, exactMode),
                                    matchTier(cleanTitle, rawQuery, exactMode));
            int score = qualityScore(h.site, h.video);

            List<MasterGroup> candidates = byTitle.get(titleKey);
            MasterGroup target = null;
            if (candidates != null) {
                if (!year.isEmpty()) {
                    for (int c = 0; c < candidates.size(); c++) {
                        MasterGroup g = candidates.get(c);
                        if (year.equals(g.year)) {
                            target = g;
                            break;
                        }
                    }
                    if (target == null) {
                        for (int c = 0; c < candidates.size(); c++) {
                            MasterGroup g = candidates.get(c);
                            if (g.year.isEmpty()) {
                                target = g;
                                break;
                            }
                        }
                    }
                } else if (!candidates.isEmpty()) {
                    target = candidates.get(0);
                }
            }

            if (target != null) {
                target.absorb(h, tier, score, year);
            } else {
                MasterGroup created = new MasterGroup(titleKey, year, i, h, tier, score);
                groups.add(created);
                if (candidates == null) {
                    candidates = new ArrayList<>();
                    byTitle.put(titleKey, candidates);
                }
                candidates.add(created);
            }
        }

        Collections.sort(
                groups,
                new Comparator<MasterGroup>() {
                    @Override
                    public int compare(MasterGroup a, MasterGroup b) {
                        if (a.bestMatchTier != b.bestMatchTier) {
                            return b.bestMatchTier - a.bestMatchTier;
                        }
                        if (a.bestQualityScore != b.bestQualityScore) {
                            return b.bestQualityScore - a.bestQualityScore;
                        }
                        int countA = a.siteKeys.size();
                        int countB = b.siteKeys.size();
                        if (countA != countB) {
                            return countB - countA;
                        }
                        return a.firstIndex - b.firstIndex;
                    }
                });

        List<Hit> out = new ArrayList<>(groups.size());
        for (int i = 0; i < groups.size(); i++) {
            MasterGroup g = groups.get(i);
            Hit w = g.bestHit;
            out.add(
                    new Hit(
                            w.site,
                            w.video,
                            Math.max(1, g.siteKeys.size()),
                            qualityBadge(w.site, w.video),
                            g.bestQualityScore,
                            g.masterKey()));
        }
        return out;
    }
}
