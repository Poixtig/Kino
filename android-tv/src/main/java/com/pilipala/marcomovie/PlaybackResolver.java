package com.pilipala.marcomovie;


import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;

/**
 * Playback stream URL resolver, loopback proxy unwrapper, probe budget, fresh-line re-resolution,
 * and CMS parser engine extracted from {@link PlaybackController}.
 */
final class PlaybackResolver {
    private static final java.util.regex.Pattern GO_PROXY_BRAND_PAT = java.util.regex.Pattern.compile(".*(?:夸克|夸父|UC|优汐|阿里|百度|嘟嘟|115|123|天翼|移动|迅雷)\\s*GO.*");
    private static final java.util.regex.Pattern WS_STRIP_PAT = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern QUERY_OR_HASH_PAT = java.util.regex.Pattern.compile("[?#]");
    private PlaybackResolver() {}

    static boolean looksLikeNetdiskLine(Cms.Site s, Cms.Line line, String url) {
        String combined =
                ((s != null && s.name != null ? s.name : "")
                                + " "
                                + (s != null && s.api != null ? s.api : "")
                                + " "
                                + (line != null && line.name != null ? line.name : "")
                                + " "
                                + (url != null ? url : ""))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("原画")
                || combined.contains("原畫")
                || combined.contains("网盘")
                || combined.contains("云盘")
                || combined.contains("百度")
                || combined.contains("摆渡")
                || combined.contains("夸克")
                || combined.contains("夸父")
                || combined.contains("阿里")
                || combined.contains("天翼")
                || combined.contains("移动")
                || combined.contains("优汐")
                || combined.contains("嘟嘟")
                || combined.contains("迅雷")
                || combined.contains("雷鲸")
                || combined.contains("玩偶")
                || combined.contains("盘他")
                || combined.contains("扫码")
                || combined.contains("115")
                || combined.contains("123")
                || combined.contains("uc")
                || combined.contains("pan")
                || combined.contains("quark")
                || combined.contains("baidu")
                || combined.contains("wogg")
                || combined.contains("bpanso")
                || combined.contains("dudu")
                || combined.contains("youxi")
                || combined.contains("qr")
                || combined.contains("/proxy/play");
    }

    private static final long LOOPBACK_PROBE_TTL_MS = 8_000L;
    private static final java.util.concurrent.ConcurrentHashMap<Integer, long[]>
            LOOPBACK_PORT_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    static void clearLoopbackPortCache() {
        LOOPBACK_PORT_CACHE.clear();
    }

    static void markLoopbackPortUnreachable(int port) {
        if (port > 0 && port <= 65535 && port != ProxyAddress.port) {
            LOOPBACK_PORT_CACHE.put(port, new long[] {0L, System.currentTimeMillis()});
        }
    }

    private static boolean isOnAndroidMainThread() {
        try {
            android.os.Looper main = android.os.Looper.getMainLooper();
            return main != null && main == android.os.Looper.myLooper();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static int extractExternalLoopbackPort(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return -1;
        try {
            java.net.URI uri = new java.net.URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()));
            if (!"http".equalsIgnoreCase(uri.getScheme())) return -1;
            if (!ProxyAddress.isLoopbackHost(uri.getHost())) return -1;
            int port = uri.getPort();
            if (port <= 0 || port == ProxyAddress.port) return -1;
            return port;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    static boolean isLoopbackPortReachable(int port) {
        if (port <= 0 || port > 65535) return false;
        if (port == ProxyAddress.port) return true;
        long now = System.currentTimeMillis();
        long[] cached = LOOPBACK_PORT_CACHE.get(port);
        if (cached != null && now - cached[1] >= 0 && now - cached[1] < LOOPBACK_PROBE_TTL_MS) {
            return cached[0] == 1L;
        }
        if (isOnAndroidMainThread()) {
            return cached == null || cached[0] == 1L;
        }
        boolean reachable = false;
        java.net.Socket sock = new java.net.Socket();
        try {
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", port), 120);
            reachable = true;
        } catch (Throwable ignored) {
            reachable = false;
        } finally {
            try {
                sock.close();
            } catch (Throwable ignored) {
            }
        }
        LOOPBACK_PORT_CACHE.put(port, new long[] {reachable ? 1L : 0L, now});
        return reachable;
    }

    static boolean isUnreachableExternalLoopbackUrl(String rawUrl) {
        int port = extractExternalLoopbackPort(rawUrl);
        return port > 0 && !isLoopbackPortReachable(port);
    }

    static String unwrapUnreachableLoopbackProxyUrl(String rawUrl, Map<String, String> headersOut) {
        int deadPort = extractExternalLoopbackPort(rawUrl);
        if (deadPort <= 0) return "";
        try {
            java.net.URI uri = new java.net.URI(ProxyAddress.sanitizePathAndQuery(rawUrl.trim()));
            String rawQuery = uri.getRawQuery();
            String path = uri.getPath() == null ? "" : uri.getPath();
            String nestedUrl = "";
            String headerParam = "";
            boolean hasDoParam = false;
            if (rawQuery != null && !rawQuery.isEmpty()) {
                for (String pair : rawQuery.split("&")) {
                    if (pair.isEmpty()) continue;
                    int eq = pair.indexOf('=');
                    String k =
                            eq >= 0
                                    ? java.net.URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                                    : java.net.URLDecoder.decode(pair, "UTF-8");
                    String v =
                            eq >= 0
                                    ? java.net.URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                                    : "";
                    String kl = k.trim().toLowerCase(Locale.ROOT);
                    if ("do".equals(kl) && !v.trim().isEmpty()) {
                        hasDoParam = true;
                    } else if (("header".equals(kl) || "headers".equals(kl))
                            && !v.trim().isEmpty()
                            && headerParam.isEmpty()) {
                        headerParam = v.trim();
                    } else if (("url".equals(kl)
                                    || "u".equals(kl)
                                    || "target".equals(kl)
                                    || "src".equals(kl)
                                    || "link".equals(kl)
                                    || "playurl".equals(kl))
                            && !v.trim().isEmpty()
                            && nestedUrl.isEmpty()) {
                        String cand = v.trim();
                        if (cand.startsWith("http%3A")
                                || cand.startsWith("https%3A")
                                || cand.startsWith("http%3a")
                                || cand.startsWith("https%3a")) {
                            try {
                                cand = java.net.URLDecoder.decode(cand, "UTF-8").trim();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (cand.regionMatches(true, 0, "http://", 0, 7)
                                || cand.regionMatches(true, 0, "https://", 0, 8)
                                || cand.regionMatches(true, 0, "proxy://", 0, 8)) {
                            nestedUrl = cand;
                        }
                    }
                }
            }
            if (!headerParam.isEmpty() && headersOut != null && headerParam.startsWith("{")) {
                try {
                    JSONObject hj = new JSONObject(headerParam);
                    java.util.Iterator<String> it = hj.keys();
                    while (it.hasNext()) {
                        String hk = it.next();
                        String hv = hj.optString(hk, "").trim();
                        if (!hv.isEmpty()) {
                            putHeaderIfAbsentIgnoreCase(headersOut, hk, hv);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!nestedUrl.isEmpty()) {
                String rewritten = LocalProxy.rewrite(nestedUrl);
                int nestedPort = extractExternalLoopbackPort(rewritten);
                if (nestedPort != deadPort
                        && Cms.isMedia(rewritten)
                        && !isUnreachableExternalLoopbackUrl(rewritten)) {
                    return rewritten;
                }
            }
            if (hasDoParam
                    && ProxyAddress.port > 0
                    && ("/proxy".equals(path) || path.startsWith("/proxy/"))
                    && rawQuery != null
                    && !rawQuery.isEmpty()) {
                String rerouted =
                        LocalProxy.rewrite(
                                "http://127.0.0.1:" + ProxyAddress.port + "/proxy?" + rawQuery);
                if (Cms.isMedia(rerouted)) {
                    return rerouted;
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void putHeaderIfAbsentIgnoreCase(
            Map<String, String> target, String key, String value) {
        if (target == null || key == null || key.trim().isEmpty() || value == null) return;
        for (String existing : target.keySet()) {
            if (existing != null && existing.equalsIgnoreCase(key)) return;
        }
        target.put(key, value);
    }

    static boolean ensureReachablePlayableUrl(Cms.Site s, Cms.Episode ep) {
        if (ep == null || ep.url == null || ep.url.trim().isEmpty()) return false;
        String current = ep.url.trim();
        if (!isUnreachableExternalLoopbackUrl(current)) {
            return true;
        }
        String unwrapped = unwrapUnreachableLoopbackProxyUrl(current, ep.headers);
        if (!unwrapped.isEmpty()) {
            ep.url = unwrapped;
            return true;
        }
        JSONArray qualities = ep.media != null ? ep.media.optJSONArray("qualities") : null;
        if (qualities != null && qualities.length() > 0) {
            for (int i = 0; i < qualities.length(); i++) {
                JSONObject q = qualities.optJSONObject(i);
                if (q == null) continue;
                String qUrl = q.optString("url", "").trim();
                if (qUrl.isEmpty()) continue;
                if (isUnreachableExternalLoopbackUrl(qUrl)) {
                    Map<String, String> extraH = new java.util.LinkedHashMap<>();
                    String qUnwrapped = unwrapUnreachableLoopbackProxyUrl(qUrl, extraH);
                    if (qUnwrapped.isEmpty()) continue;
                    PlaybackController.applyCandidateHeaders(s, ep, q);
                    for (Map.Entry<String, String> entry : extraH.entrySet()) {
                        putHeaderIfAbsentIgnoreCase(ep.headers, entry.getKey(), entry.getValue());
                    }
                    ep.url = qUnwrapped;
                    try {
                        ep.media.put("_qualityIdx", i);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
                String rewritten = LocalProxy.rewrite(qUrl);
                if (Cms.isMedia(rewritten) || rewritten.startsWith("magnet:?")) {
                    PlaybackController.applyCandidateHeaders(s, ep, q);
                    ep.url = rewritten;
                    try {
                        ep.media.put("_qualityIdx", i);
                    } catch (Throwable ignored) {
                    }
                    return true;
                }
            }
        }
        return false;
    }

    static boolean isQrOrAuthPromptLine(Cms.Line line, Cms.Episode ep) {
        String combined =
                ((line != null && line.name != null ? line.name : "")
                                + " "
                                + (ep != null && ep.name != null ? ep.name : "")
                                + " "
                                + (ep != null && ep.url != null ? ep.url : ""))
                        .toLowerCase(Locale.ROOT);
        return combined.contains("扫码")
                || combined.contains("二维码")
                || combined.contains("qr-required")
                || combined.contains("qrcode")
                || combined.contains("登录")
                || combined.contains("登入")
                || combined.contains("授权");
    }

    static boolean isGoProxyLineName(String lineName) {
        if (lineName == null || lineName.trim().isEmpty()) return false;
        String upper = lineName.trim().toUpperCase(Locale.ROOT);
        return upper.contains("GO原画")
                || upper.contains("GO原畫")
                || upper.contains("GOPROXY")
                || upper.contains("ALIPROXY")
                || GO_PROXY_BRAND_PAT.matcher(upper).matches();
    }

    static String extractCloudDriveFamily(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String lower = text.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("夸克") || lower.contains("夸父") || lower.contains("quark")) {
            return "quark";
        }
        if (lower.contains("uc") || lower.contains("优汐") || lower.contains("youxi")) {
            return "uc";
        }
        if (lower.contains("百度")
                || lower.contains("摆渡")
                || lower.contains("嘟嘟")
                || lower.contains("baidu")
                || lower.contains("dudu")) {
            return "baidu";
        }
        if (lower.contains("阿里") || lower.contains("阿狸") || lower.contains("ali")) {
            return "ali";
        }
        if (lower.contains("115")) return "115";
        if (lower.contains("123")) return "123";
        if (lower.contains("天翼") || lower.contains("189")) return "189";
        if (lower.contains("移动") || lower.contains("139")) return "139";
        if (lower.contains("迅雷") || lower.contains("雷鲸") || lower.contains("thunder")) {
            return "thunder";
        }
        return "";
    }

    static boolean shouldFreshReResolveOriginalLine(
            Cms.Site s,
            Cms.Line line,
            Cms.Episode ep,
            boolean prepared,
            int currentPos,
            WatchHistory.Entry historyFallback) {
        if (s == null || "live".equals(s.key) || line == null || ep == null) return false;
        if (ep.media != null && ep.media.optBoolean("_freshReResolve", false)) return false;
        String u = ep.url == null ? "" : ep.url.trim();
        boolean startupFailure = !prepared || currentPos <= 0;
        if (!startupFailure) return false;
        return !s.supported()
                || historyFallback != null
                || looksLikeNetdiskLine(s, line, u)
                || ProxyAddress.isSourceProxy(u)
                || u.contains("/proxy/");
    }

    static boolean canAutoHopToLine(Cms.Site s, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (candidateLine == null || candidateEp == null) return false;
        return !looksLikeNetdiskLine(s, candidateLine, candidateEp.url);
    }

    /**
     * Context-aware auto-hop policy: preserves R10.2 refusal to hop onto unrelated netdisk/QR
     * backup lines, while permitting safe same-drive fallback when a GO-proxy line (e.g.
     * {@code 夸克GO原画} / {@code UCGO原画}) fails on an unreachable local Go proxy port.
     */
    static boolean canAutoHopToLine(
            Cms.Site s, Cms.Line failedLine, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (candidateLine == null || candidateEp == null) return false;
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false;
        if (canAutoHopToLine(s, candidateLine, candidateEp)) return true;
        if (failedLine == null || candidateLine == failedLine) return false;
        String failedFam = extractCloudDriveFamily(failedLine.name);
        String candFam = extractCloudDriveFamily(candidateLine.name);
        if (!failedFam.isEmpty()
                && failedFam.equals(candFam)
                && !isGoProxyLineName(candidateLine.name)) {
            return true;
        }
        return false;
    }

    static boolean isDeadGoProxyLine(Cms.Line line) {
        if (line == null || !isGoProxyLineName(line.name)) return false;
        if (isOnAndroidMainThread()) return false;
        return !isLoopbackPortReachable(10078);
    }

    /**
     * Tier-2 sibling auto-hop policy: used ONLY after all same-drive / direct candidates fail on
     * the current video. Permits hopping from a failed cloud-drive line (e.g. {@code UCGO原画} +
     * {@code UC预覧画质} both expired) to another non-GO, non-QR cloud-drive line on the SAME video
     * (e.g. {@code 夸克预覧画质} / {@code 夸克原画}), while still refusing QR/login lines and keeping
     * non-netdisk direct lines strictly isolated (R10.2).
     */
    static boolean canAutoHopCrossDriveFallback(
            Cms.Site s, Cms.Line failedLine, Cms.Line candidateLine, Cms.Episode candidateEp) {
        if (failedLine == null
                || candidateLine == null
                || candidateLine == failedLine
                || candidateEp == null) {
            return false;
        }
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false;
        if (isGoProxyLineName(candidateLine.name)) return false;
        String failedFam = extractCloudDriveFamily(failedLine.name);
        String candFam = extractCloudDriveFamily(candidateLine.name);
        return !failedFam.isEmpty() && !candFam.isEmpty() && !failedFam.equals(candFam);
    }

    private static java.util.Set<String> readTriedLineNames(Cms.Episode ep, Cms.Line activeLine) {
        java.util.Set<String> tried = new java.util.LinkedHashSet<>();
        if (activeLine != null && activeLine.name != null && !activeLine.name.trim().isEmpty()) {
            tried.add(activeLine.name.trim());
        }
        if (ep != null && ep.media != null) {
            org.json.JSONArray arr = ep.media.optJSONArray("_triedLines");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String n = arr.optString(i, "").trim();
                    if (!n.isEmpty()) tried.add(n);
                }
            }
        }
        return tried;
    }

    private static void recordTriedLineNames(Cms.Episode nextEp, java.util.Set<String> tried) {
        if (nextEp == null || nextEp.media == null || tried == null || tried.isEmpty()) return;
        try {
            org.json.JSONArray arr = new org.json.JSONArray();
            for (String n : tried) {
                if (n != null && !n.trim().isEmpty()) arr.put(n.trim());
            }
            nextEp.media.put("_triedLines", arr);
        } catch (Exception ignored) {
        }
    }

    private static final int MAX_BACKUP_LINES = 3;

    static final class PlayerProbeBudget {
        private final java.util.Set<List<String>> tried = new java.util.HashSet<>();
        private int backups;

        boolean remember(Cms.Site site, String flag, String id) {
            if (id == null || id.trim().isEmpty()) return false;
            return tried.add(
                    java.util.Arrays.asList(site.key, flag == null ? "" : flag.trim(), id.trim()));
        }

        boolean hasBackup(boolean reserveSearch) {
            return backups < MAX_BACKUP_LINES - (reserveSearch ? 1 : 0);
        }

        boolean takeBackup(Cms.Site site, String flag, String id, boolean reserveSearch) {
            if (!hasBackup(reserveSearch) || !remember(site, flag, id)) return false;
            backups++;
            return true;
        }
    }

    static PlaybackController.FreshOriginalTarget nextLineAfterPlaybackFailure(
            Cms.Site site,
            Cms.Video video,
            Cms.Line activeLine,
            Cms.Episode original,
            Cms.Episode resolved) {
        if (resolved == null
                || resolved.media == null
                || video == null
                || activeLine == null
                || !video.lines.contains(activeLine)) return null;
        int hops = resolved.media.optInt("_lineHopCount", 0);
        if (hops >= Math.min(MAX_BACKUP_LINES, video.lines.size() - 1)) return null;
        java.util.Set<String> tried = readTriedLineNames(resolved, activeLine);
        List<Cms.Line> candidates = rankSiblingFallbackLines(site, activeLine, video.lines);
        for (int tier = 0; tier < 2; tier++) {
            for (Cms.Line candidate : candidates) {
                if (candidate.name != null && tried.contains(candidate.name.trim())) continue;
                Cms.Episode next =
                        findMatchingEpisode(
                                candidate, activeLine, original != null ? original : resolved);
                boolean eligible =
                        tier == 0
                                ? canAutoHopToLine(site, activeLine, candidate, next)
                                : canAutoHopCrossDriveFallback(site, activeLine, candidate, next);
                if (!eligible) continue;
                if (next.media == null) next.media = new JSONObject();
                MediaOptions.copyRecoveryState(resolved, next);
                try {
                    next.media.put("_lineHopCount", hops + 1);
                } catch (org.json.JSONException ignored) {
                    return null;
                }
                recordTriedLineNames(next, tried);
                return new PlaybackController.FreshOriginalTarget(candidate, next);
            }
        }
        return null;
    }

    static List<Cms.Line> rankSiblingFallbackLines(
            Cms.Site s, Cms.Line failedLine, List<Cms.Line> allLines) {
        return com.poixtig.kino.core.NetdiskLineSelector.rankFallbackLines(
                s == null ? null : s.key,
                failedLine,
                allLines,
                new com.poixtig.kino.core.NetdiskLineSelector.LineClassifier<Cms.Line>() {
                    @Override
                    public String lineName(Cms.Line item) {
                        return item != null && item.name != null ? item.name : "";
                    }

                    @Override
                    public boolean hasEpisodes(Cms.Line item) {
                        return item != null && item.episodes != null && !item.episodes.isEmpty();
                    }

                    @Override
                    public String cloudDriveFamily(String name) {
                        return extractCloudDriveFamily(name);
                    }

                    @Override
                    public boolean isGoProxy(String name) {
                        return isGoProxyLineName(name);
                    }

                    @Override
                    public boolean isNetdisk(Cms.Line item) {
                        return looksLikeNetdiskLine(s, item, "");
                    }
                });
    }

    static Cms.Video searchFreshVideoOnSameSite(
            MainActivity a, Cms.Site s, String title, String oldVodId) {
        if (a == null || s == null || !s.searchable || title == null || title.trim().isEmpty()) {
            return null;
        }
        try {
            String cleanKw = HistoryResumeMatcher.cleanSearchTitle(title);
            if (cleanKw.isEmpty()) return null;
            WatchHistory.Entry probe = new WatchHistory.Entry();
            probe.title = title.trim();
            probe.id = oldVodId == null ? "" : oldVodId.trim();
            TvSearchContext scope = new TvSearchContext(a.config, a.privateMode, a.engineEpoch);
            List<Cms.Video> cands = TvNativeCheckClient.fetchPage(a, scope, s, cleanKw, 1).videos;
            if (cands == null || cands.isEmpty()) return null;
            Cms.Video bestDifferent = null;
            int bestDiffScore = 54;
            Cms.Video bestAny = null;
            int bestAnyScore = 54;
            for (Cms.Video cand : cands) {
                if (cand == null) continue;
                int sc = HistoryResumeMatcher.scoreTitleMatch(probe, cand);
                boolean sameOldId =
                        oldVodId != null
                                && !oldVodId.trim().isEmpty()
                                && oldVodId.trim().equals(cand.id);
                if (!sameOldId && sc > bestDiffScore) {
                    bestDiffScore = sc;
                    bestDifferent = cand;
                }
                if (sc > bestAnyScore) {
                    bestAnyScore = sc;
                    bestAny = cand;
                }
            }
            Cms.Video picked = bestDifferent != null ? bestDifferent : bestAny;
            if (picked == null) return null;
            Cms.Video loaded = null;
            if (picked.lines != null && !picked.lines.isEmpty()) {
                loaded = picked;
            } else if (picked.id != null && !picked.id.trim().isEmpty()) {
                String cacheKey =
                        a.engineEpoch + ":" + s.key.length() + ":" + s.key + picked.id.trim();
                a.detailCache.remove(cacheKey);
                SourceController.invalidateDetailDiskCache(a, s, picked.id.trim());
                String rawDet = SourceController.engine(a, s, scope).detail(picked.id.trim());
                Cms.Listing detList = Cms.listing(rawDet);
                if (!detList.videos.isEmpty()) {
                    loaded = detList.videos.get(0);
                    if (loaded.id == null || loaded.id.trim().isEmpty()) {
                        loaded.id = picked.id.trim();
                    }
                }
            }
            if (loaded != null) {
                if (loaded.title == null || loaded.title.trim().isEmpty()) {
                    loaded.title =
                            picked.title != null && !picked.title.isEmpty()
                                    ? picked.title
                                    : title.trim();
                }
                if (loaded.poster == null || loaded.poster.trim().isEmpty()) {
                    loaded.poster = picked.poster;
                }
            }
            return loaded;
        } catch (Throwable err) {
            AppLog.w("PlaybackController", "same-site search recovery failed", err);
            return null;
        }
    }

    static PlaybackController.FreshOriginalTarget resolveFallbackNonGoSameDriveTarget(
            Cms.Video freshVideo,
            Cms.Line origLine,
            Cms.Episode origEp,
            String origLineName,
            String origEpName,
            int origEpIdx) {
        if (freshVideo == null || freshVideo.lines == null || freshVideo.lines.isEmpty()) {
            return new PlaybackController.FreshOriginalTarget(null, null);
        }
        String failedFam = extractCloudDriveFamily(origLineName);
        if (failedFam.isEmpty()) return new PlaybackController.FreshOriginalTarget(null, null);
        for (Cms.Line candLine : freshVideo.lines) {
            if (candLine == null || candLine.episodes == null || candLine.episodes.isEmpty()) {
                continue;
            }
            if (isQrOrAuthPromptLine(candLine, null)) continue;
            if (isGoProxyLineName(candLine.name)) continue;
            if (!failedFam.equals(extractCloudDriveFamily(candLine.name))) continue;
            PlaybackController.FreshOriginalTarget sub =
                    resolveFreshOriginalTarget(
                            freshVideo, origLine, origEp, candLine.name, origEpName, origEpIdx);
            if (sub != null && sub.line != null && sub.episode != null) {
                return sub;
            }
        }
        return new PlaybackController.FreshOriginalTarget(null, null);
    }

    static void triggerFreshOriginalLineReResolve(
            final MainActivity a,
            final int ticket,
            final Cms.Site s,
            final Cms.Video v,
            final Cms.Line origLine,
            final Cms.Episode origEp,
            final int resumePos) {
        final int serial = a.playbackResolveSerial;
        final String origLineName = origLine != null && origLine.name != null ? origLine.name : "";
        final String origEpName = origEp != null && origEp.name != null ? origEp.name : "";
        final int origEpIdx =
                (origLine != null && origLine.episodes != null && origEp != null)
                        ? origLine.episodes.indexOf(origEp)
                        : -1;
        a.resumeAt = Math.max(0, resumePos);
        if (a.playStatus != null) {
            a.playStatus.setText("播放地址已失效，正在重新解析原片源…");
        }
        Future<?> req =
                RequestScope.submit(
                        PlaybackController.PLAYER_RESOLVE,
                        () -> {
                            Cms.Video freshVideo = null;
                            Cms.Line freshLine = null;
                            Cms.Episode freshEp = null;
                            try {
                                if (v != null && v.id != null && !v.id.trim().isEmpty()) {
                                    String cacheKey =
                                            a.engineEpoch
                                                    + ":"
                                                    + s.key.length()
                                                    + ":"
                                                    + s.key
                                                    + v.id;
                                    a.detailCache.remove(cacheKey);
                                    SourceController.invalidateDetailDiskCache(a, s, v.id);
                                    String rawDetail = a.engine(s).detail(v.id);
                                    Cms.Listing listing = Cms.listing(rawDetail);
                                    if (!listing.videos.isEmpty()) {
                                        freshVideo = listing.videos.get(0);
                                        if (freshVideo.id == null || freshVideo.id.isEmpty()) {
                                            freshVideo.id = v.id;
                                        }
                                        if (freshVideo.title == null
                                                || freshVideo.title.isEmpty()) {
                                            freshVideo.title = v.title;
                                        }
                                        if (freshVideo.poster == null
                                                || freshVideo.poster.isEmpty()) {
                                            freshVideo.poster = v.poster;
                                        }
                                        if (isGoProxyLineName(origLineName)
                                                && !isLoopbackPortReachable(10078)) {
                                            PlaybackController.FreshOriginalTarget nonGo =
                                                    resolveFallbackNonGoSameDriveTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            origEpIdx);
                                            if (nonGo.line != null && nonGo.episode != null) {
                                                freshLine = nonGo.line;
                                                freshEp = nonGo.episode;
                                            }
                                        }
                                        if (freshLine == null || freshEp == null) {
                                            PlaybackController.FreshOriginalTarget matched =
                                                    resolveFreshOriginalTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            origEpIdx);
                                            freshLine = matched.line;
                                            freshEp = matched.episode;
                                        }
                                        if ((freshLine == null || freshEp == null)
                                                && isGoProxyLineName(origLineName)) {
                                            PlaybackController.FreshOriginalTarget nonGo =
                                                    resolveFallbackNonGoSameDriveTarget(
                                                            freshVideo,
                                                            origLine,
                                                            origEp,
                                                            origLineName,
                                                            origEpName,
                                                            origEpIdx);
                                            if (nonGo.line != null && nonGo.episode != null) {
                                                freshLine = nonGo.line;
                                                freshEp = nonGo.episode;
                                            }
                                        }
                                        if (freshLine != null
                                                && freshEp != null
                                                && !freshVideo.lines.isEmpty()) {
                                            a.detailCache.put(cacheKey, rawDetail);
                                            SourceController.updateDetailDiskCache(
                                                    a, s, v.id, rawDetail);
                                        }
                                    }
                                }
                            } catch (Throwable err) {
                                AppLog.w(
                                        "PlaybackController",
                                        "fresh detail re-resolve failed, falling back to search/player()",
                                        err);
                            }
                            // If old vod_id failed, vanished, or returned the exact same expired
                            // episode URL, re-search the EXACT SAME site by title to obtain fresh
                            // vod_id & play URLs (fixing history stale-ID failures where searching
                            // the same site works!).
                            String origUrlNorm =
                                    origEp != null && origEp.url != null ? origEp.url.trim() : "";
                            boolean sameStaleDirectUrl =
                                    freshEp != null
                                            && freshEp.url != null
                                            && !origUrlNorm.isEmpty()
                                            && origUrlNorm.equals(freshEp.url.trim())
                                            && (s.supported()
                                                    || isUnreachableExternalLoopbackUrl(
                                                            origUrlNorm));
                            if ((freshVideo == null
                                            || freshLine == null
                                            || freshEp == null
                                            || sameStaleDirectUrl)
                                    && s != null
                                    && s.searchable
                                    && v != null
                                    && v.title != null
                                    && !v.title.trim().isEmpty()) {
                                Cms.Video searchedVideo =
                                        searchFreshVideoOnSameSite(a, s, v.title, v.id);
                                if (searchedVideo != null
                                        && searchedVideo.lines != null
                                        && !searchedVideo.lines.isEmpty()) {
                                    PlaybackController.FreshOriginalTarget sMatch =
                                            resolveFreshOriginalTarget(
                                                    searchedVideo,
                                                    origLine,
                                                    origEp,
                                                    origLineName,
                                                    origEpName,
                                                    origEpIdx);
                                    Cms.Line sLine = sMatch.line;
                                    Cms.Episode sEp = sMatch.episode;
                                    if ((sLine == null || sEp == null)
                                            && isGoProxyLineName(origLineName)) {
                                        PlaybackController.FreshOriginalTarget nonGo =
                                                resolveFallbackNonGoSameDriveTarget(
                                                        searchedVideo,
                                                        origLine,
                                                        origEp,
                                                        origLineName,
                                                        origEpName,
                                                        origEpIdx);
                                        if (nonGo.line != null && nonGo.episode != null) {
                                            sLine = nonGo.line;
                                            sEp = nonGo.episode;
                                        }
                                    }
                                    if (sLine == null || sEp == null) {
                                        WatchHistory.Entry synth = new WatchHistory.Entry();
                                        synth.title = v.title;
                                        synth.line = origLineName;
                                        synth.episode = origEpName;
                                        synth.index = Math.max(0, origEpIdx);
                                        HistoryResumeMatcher.EpisodeMatch hm =
                                                HistoryResumeMatcher.matchEpisode(
                                                        searchedVideo, synth);
                                        if (hm != null
                                                && hm.line != null
                                                && hm.episode != null
                                                && !isQrOrAuthPromptLine(hm.line, hm.episode)) {
                                            int origSeason =
                                                    TvSeriesScraper.extractSeasonNumber(origEpName);
                                            int candSeason =
                                                    TvSeriesScraper.extractSeasonNumber(
                                                            hm.episode.name);
                                            boolean seasonSafe =
                                                    origSeason <= 0
                                                            ? candSeason <= 1
                                                            : (candSeason == origSeason);
                                            if (seasonSafe) {
                                                sLine = hm.line;
                                                sEp = hm.episode;
                                            }
                                        }
                                    }
                                    if (sLine != null && sEp != null) {
                                        freshVideo = searchedVideo;
                                        freshLine = sLine;
                                        freshEp = sEp;
                                    }
                                }
                            }
                            final boolean refreshedDetailReturned = freshVideo != null;
                            if (refreshedDetailReturned && (freshLine == null || freshEp == null)) {
                                // Original line or episode vanished / could not be uniquely
                                // confirmed (e.g. wrong season or QR/netdisk backup occupying the
                                // old index); preserve saved progress and let the user retry or
                                // pick manually.
                                final String msg;
                                if (freshLine == null) {
                                    String missingLabel =
                                            origLineName.isEmpty()
                                                    ? "原线路"
                                                    : "原线路「" + origLineName + "」";
                                    msg = missingLabel + "已下线或更换，已保留观看进度，请重试或手动切换其他线路";
                                } else {
                                    String epLabel =
                                            origEpName.isEmpty()
                                                    ? "原剧集"
                                                    : "原剧集「" + origEpName + "」";
                                    msg = epLabel + "未能唯一确认或已下线，已保留观看进度，请重试或手动选集";
                                }
                                a.ui.post(
                                        () -> {
                                            if (ticket != a.generation
                                                    || serial != a.playbackResolveSerial
                                                    || a.isFinishing()) return;
                                            a.resumeAt = Math.max(0, resumePos);
                                            PlaybackController.clearPlaybackLoading(a);
                                            if (a.playStatus != null) {
                                                a.playStatus.setText(msg);
                                            }
                                            if (a.playerChrome != null) {
                                                a.playerChrome.setTerminalError(msg);
                                            }
                                            if (a.playbackControls != null) {
                                                PlaybackController.showControls(a, true);
                                            }
                                        });
                                return;
                            }
                            final Cms.Video targetVideo = freshVideo != null ? freshVideo : v;
                            final Cms.Line targetLine = freshLine != null ? freshLine : origLine;
                            final Cms.Episode targetEp = freshEp != null ? freshEp : origEp;
                            a.ui.post(
                                    () -> {
                                        if (ticket != a.generation
                                                || serial != a.playbackResolveSerial
                                                || a.isFinishing()) return;
                                        a.resumeAt = Math.max(0, resumePos);
                                        if (targetVideo != null
                                                && targetLine != null
                                                && targetEp != null) {
                                            MediaOptions.copyRecoveryState(origEp, targetEp);
                                            PlaybackController.rememberEpisodeOnBackStack(a, targetLine, targetEp);
                                            resolveWithinPlayRequest(
                                                    a, s, targetVideo, targetLine, targetEp);
                                        }
                                    });
                        });
        a.pageRequests.add(req);
    }


    static PlaybackController.FreshOriginalTarget resolveFreshOriginalTarget(
            Cms.Video freshVideo,
            Cms.Line origLine,
            Cms.Episode origEp,
            String origLineName,
            String origEpName,
            int origEpIdx) {
        if (freshVideo == null || freshVideo.lines == null || freshVideo.lines.isEmpty()) {
            return new PlaybackController.FreshOriginalTarget(null, null);
        }
        String cleanLineName = origLineName == null ? "" : origLineName.trim();
        String normOrigLine = normalizeLineIdentity(cleanLineName);
        Cms.Line freshLine = null;
        if (!cleanLineName.isEmpty()) {
            for (Cms.Line candLine : freshVideo.lines) {
                if (candLine != null
                        && cleanLineName.equals(candLine.name)
                        && !candLine.episodes.isEmpty()) {
                    freshLine = candLine;
                    break;
                }
            }
        }
        if (freshLine == null && !normOrigLine.isEmpty()) {
            for (Cms.Line candLine : freshVideo.lines) {
                if (candLine != null
                        && normOrigLine.equals(normalizeLineIdentity(candLine.name))
                        && !candLine.episodes.isEmpty()) {
                    freshLine = candLine;
                    break;
                }
            }
        }
        // NEVER fall back by old list index when origLineName vanished:
        // another line (e.g. QR/netdisk backup "优汐扫码") may now occupy the old index.
        if (freshLine == null || freshLine.episodes.isEmpty()) {
            return new PlaybackController.FreshOriginalTarget(null, null);
        }
        Cms.Episode freshEp = null;
        String origStableId = extractStableEpisodeId(origEp);
        if (!origStableId.isEmpty()) {
            List<Cms.Episode> byId = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && origStableId.equals(extractStableEpisodeId(candEp))) {
                    byId.add(candEp);
                }
            }
            if (byId.size() == 1) {
                freshEp = byId.get(0);
            }
        }
        String cleanEpName = origEpName == null ? "" : origEpName.trim();
        String normOrigEp = normalizeLineIdentity(cleanEpName);
        if (freshEp == null && !cleanEpName.isEmpty()) {
            List<Cms.Episode> exactMatches = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && cleanEpName.equals(candEp.name)) {
                    exactMatches.add(candEp);
                }
            }
            if (exactMatches.size() == 1) {
                freshEp = exactMatches.get(0);
            }
        }
        if (freshEp == null && !normOrigEp.isEmpty()) {
            List<Cms.Episode> normMatches = new ArrayList<>();
            for (Cms.Episode candEp : freshLine.episodes) {
                if (candEp != null && normOrigEp.equals(normalizeLineIdentity(candEp.name))) {
                    normMatches.add(candEp);
                }
            }
            if (normMatches.size() == 1) {
                freshEp = normMatches.get(0);
            }
        }
        if (freshEp == null && !cleanEpName.isEmpty()) {
            int origSeason = TvSeriesScraper.extractSeasonNumber(cleanEpName);
            int origNum = TvSeriesScraper.extractEpisodeNumber(cleanEpName);
            boolean origSpecial = TvSeriesScraper.isSpecialEpisode(cleanEpName);
            if (origNum > 0) {
                List<Cms.Episode> equivMatches = new ArrayList<>();
                for (Cms.Episode candEp : freshLine.episodes) {
                    if (candEp == null) continue;
                    String candName = candEp.name == null ? "" : candEp.name.trim();
                    if (TvSeriesScraper.isSpecialEpisode(candName) != origSpecial) continue;
                    if (TvSeriesScraper.extractEpisodeNumber(candName) != origNum) continue;
                    int candSeason = TvSeriesScraper.extractSeasonNumber(candName);
                    if (origSeason > 0) {
                        // Explicit season on bookmark (e.g. S02E01 / 第二季 第1集):
                        // require the SAME explicit season so S02E01 NEVER silently falls back
                        // to S01E01 or an untagged episode!
                        if (candSeason != origSeason) continue;
                    } else {
                        // Unspecified season on bookmark (e.g. 第01集): never jump to Season 2+.
                        if (candSeason > 1) continue;
                    }
                    equivMatches.add(candEp);
                }
                if (equivMatches.size() == 1) {
                    freshEp = equivMatches.get(0);
                }
            }
        }
        if (freshEp == null
                && cleanEpName.isEmpty()
                && origStableId.isEmpty()
                && origEpIdx >= 0
                && origEpIdx < freshLine.episodes.size()) {
            freshEp = freshLine.episodes.get(origEpIdx);
        }
        return new PlaybackController.FreshOriginalTarget(freshLine, freshEp);
    }

    static String extractStableEpisodeId(Cms.Episode ep) {
        if (ep == null || ep.media == null) return "";
        String[] keys = {"episode_id", "episodeId", "file_id", "fileId", "fid", "share_file_id"};
        for (String key : keys) {
            String val = Cms.optSafeString(ep.media, key, "").trim();
            if (!val.isEmpty()) return key + ":" + val;
        }
        return "";
    }

    static String normalizeLineIdentity(String name) {
        if (name == null) return "";
        return WS_STRIP_PAT.matcher(name.trim()).replaceAll("").toLowerCase(Locale.ROOT);
    }

    private static Cms.Episode findMatchingEpisode(
            Cms.Line targetLine, Cms.Line fromLine, Cms.Episode ep) {
        return TvSeriesScraper.findMatchingEpisodeAcrossLines("", targetLine, fromLine, ep, null);
    }

    static DanmuOwnership.RequestContext beginDanmuContext(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Line line,
            Cms.Episode ep,
            boolean isSwitch) {
        String siteKey = s != null && s.key != null ? s.key : "";
        String vid = v != null && v.id != null ? v.id : "";
        String lineName = line != null && line.name != null ? line.name : "";
        String epName = ep != null && ep.name != null ? ep.name : "";
        String epUrl = ep != null && ep.url != null ? ep.url : "";
        int epIdx = (line != null && ep != null) ? line.episodes.indexOf(ep) : -1;
        DanmuOwnership.RequestContext ctx =
                DanmuOwnership.GLOBAL.beginResolve(
                        siteKey, vid, lineName, epName, epUrl, epIdx, isSwitch);
        if (a != null) {
            a.activeDanmuContext = ctx;
        }
        return ctx;
    }

    static DanmuOwnership.RequestContext ensureDanmuContext(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        String siteKey = s != null && s.key != null ? s.key : "";
        String vid = v != null && v.id != null ? v.id : "";
        String lineName = line != null && line.name != null ? line.name : "";
        String epName = ep != null && ep.name != null ? ep.name : "";
        String epUrl = ep != null && ep.url != null ? ep.url : "";
        int epIdx = (line != null && ep != null) ? line.episodes.indexOf(ep) : -1;
        DanmuOwnership.RequestContext ctx =
                DanmuOwnership.GLOBAL.ensureActiveContext(
                        siteKey, vid, lineName, epName, epUrl, epIdx);
        if (a != null) {
            a.activeDanmuContext = ctx;
        }
        return ctx;
    }

    static void prefetchDetailDualLines(
            MainActivity a,
            Cms.Site s,
            Cms.Video v,
            Cms.Line activeLine,
            Cms.Episode activeEpisode) {
        if (a == null || s == null || s.supported() || v == null || v.lines == null) return;
        com.poixtig.kino.core.KinoDetailWarmup.warmupPrimaryAndBestBackup(
                s.key,
                activeLine,
                v.lines,
                new com.poixtig.kino.core.KinoDetailWarmup.WarmupCallback<Cms.Line>() {
                    @Override
                    public String lineName(Cms.Line line) {
                        return line != null && line.name != null ? line.name : "";
                    }

                    @Override
                    public boolean isDeadGoProxy(Cms.Line line) {
                        return isDeadGoProxyLine(line);
                    }

                    @Override
                    public void warmupLine(Cms.Line line) {
                        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
                            return;
                        }
                        Cms.Episode ep =
                                line == activeLine && activeEpisode != null
                                        ? activeEpisode
                                        : findMatchingEpisode(line, activeLine, activeEpisode);
                        if (ep == null) ep = line.episodes.get(0);
                        prefetchEpisode(a, s, line, ep);
                    }
                });
    }

    static void prefetchEpisode(MainActivity a, Cms.Site s, Cms.Line line, Cms.Episode ep) {
        if (a == null || s == null || s.supported() || line == null || ep == null) return;
        if (isDeadGoProxyLine(line)) return;
        String flag = line.name == null ? "" : line.name;
        String id = ep.url == null ? "" : ep.url.trim();
        if (id.isEmpty() || id.regionMatches(true, 0, "push://", 0, 7)) return;
        if (Cms.isDirectStreamUrl(LocalProxy.rewrite(id))) return;
        com.poixtig.kino.core.NetdiskResolveCache.prefetch(
                s.key, flag, id, () -> a.engine(s).player(flag, id));
    }

    static void resolvePlayer(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        resolvePlayer(a, s, v, line, ep, false);
    }

    static void resolvePlayer(MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line,
            Cms.Episode ep, boolean quiet) {
        if (a.playbackLoading != null && !s.supported()) return;
        a.quietResolveGeneration = quiet ? a.generation : -1;
        a.playbackResolveSerial++;
        MediaOptions.copyRecoveryState(null, ep);
        resolveWithinPlayRequest(a, s, v, line, ep);
    }

    static void resolveWithinPlayRequest(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Line line, Cms.Episode ep) {
        PlaybackController.clearMismatchedHistoryMigration(a, s, v);
        if (a.miniMode) {
            a.changingMiniEpisode = true;
            PlaybackController.showEpisodeDetails(a, s, v);
        }
        boolean switchingExisting =
                a.activeDanmuContext != null
                        || (a.activeEpisode != null && a.activeEpisode != ep)
                        || (a.activeLine != null && a.activeLine != line);
        final DanmuOwnership.RequestContext resolveDanmuCtx =
                beginDanmuContext(a, s, v, line, ep, switchingExisting);
        a.activeLine = line;
        a.activeEpisode = ep;
        if (a.resumeAt == 0) {
            WatchHistory.Entry saved = PlaybackController.lookupSavedBookmark(a, s, v, line, ep);
            if (saved != null) {
                a.resumeAt = saved.resume();
            }
        }
        if (s.supported()) {
            String rewrittenEpUrl = LocalProxy.rewrite(ep.url);
            String cleanPath =
                    rewrittenEpUrl == null
                            ? ""
                            : QUERY_OR_HASH_PAT.split(rewrittenEpUrl, 2)[0].toLowerCase(Locale.ROOT);
            boolean looksLikeWebPage =
                    cleanPath.endsWith(".html")
                            || cleanPath.endsWith(".htm")
                            || cleanPath.endsWith(".shtml")
                            || cleanPath.contains("/share/");
            if (!Cms.isNetdiskSharePage(rewrittenEpUrl)
                    && (Cms.isDirectStreamUrl(rewrittenEpUrl)
                            || (!s.requiresParser
                                    && Cms.isMedia(rewrittenEpUrl)
                                    && !looksLikeWebPage))) {
                PlaybackController.openPlayer(a, s, v, ep);
                return;
            }
            if (v != null && v.lines != null) {
                java.util.Set<String> triedLines = readTriedLineNames(ep, line);
                for (Cms.Line sibling : v.lines) {
                    if (sibling == null
                            || sibling == line
                            || (sibling.name != null && triedLines.contains(sibling.name.trim())))
                        continue;
                    Cms.Episode match = findMatchingEpisode(sibling, line, ep);
                    if (match != null && Cms.isDirectStreamUrl(LocalProxy.rewrite(match.url))) {
                        MediaOptions.copyRecoveryState(ep, match);
                        recordTriedLineNames(match, triedLines);
                        a.activeLine = sibling;
                        a.activeEpisode = match;
                        beginDanmuContext(a, s, v, sibling, match, true);
                        PlaybackController.rememberEpisodeOnBackStack(a, sibling, match);
                        PlaybackController.openPlayer(a, s, v, match);
                        return;
                    }
                }
            }
            resolveCmsWithParser(a, s, v, ep, s.playUrl);
            return;
        }
        if (a.playbackLoading != null) return;
        PlaybackController.showPlaybackLoading(a);
        PluginDialogStyler.watch(a);
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        Future<?> request =
                RequestScope.submit(
                        PlaybackController.PLAYER_RESOLVE,
                        () -> {
                            try {
                                Cms.Site targetSite = s;
                                Cms.Line chosenLine = line;
                                Cms.Episode chosenEp = ep;
                                java.util.Set<String> triedSibs = readTriedLineNames(ep, line);
                                // Proactive dead-GO-proxy bypass: on 32-bit TVs where aliproxy
                                // (127.0.0.1:10078) cannot execute, GO原画 lines return local
                                // proxy URLs that immediately fail with ECONNREFUSED. Prefer the
                                // reachable same-drive non-GO sibling line up front so playback
                                // starts cleanly without flashing "播放地址已失效".
                                if (isDeadGoProxyLine(chosenLine)
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1) {
                                    String deadFam = extractCloudDriveFamily(chosenLine.name);
                                    for (Cms.Line altLine :
                                            rankSiblingFallbackLines(s, chosenLine, v.lines)) {
                                        if (altLine == null
                                                || altLine == chosenLine
                                                || altLine.episodes == null
                                                || altLine.episodes.isEmpty()) {
                                            continue;
                                        }
                                        if ((altLine.name != null
                                                        && triedSibs.contains(altLine.name.trim()))
                                                || isGoProxyLineName(altLine.name)
                                                || !deadFam.equals(
                                                        extractCloudDriveFamily(altLine.name))) {
                                            continue;
                                        }
                                        Cms.Episode altEp =
                                                findMatchingEpisode(altLine, chosenLine, chosenEp);
                                        if (altEp != null
                                                && altEp.url != null
                                                && !altEp.url.trim().isEmpty()
                                                && canAutoHopToLine(
                                                        s, chosenLine, altLine, altEp)) {
                                            chosenLine = altLine;
                                            chosenEp = altEp;
                                            break;
                                        }
                                    }
                                }
                                String targetFlag = chosenLine != null ? chosenLine.name : "";
                                String targetId = chosenEp.url != null ? chosenEp.url : "";
                                if (targetId.regionMatches(true, 0, "push://", 0, 7)) {
                                    Cms.Site pushSite = PlaybackController.findPushSite(a);
                                    if (pushSite != null) {
                                        targetSite = pushSite;
                                        String pushTarget = targetId.substring(7);
                                        Cms.Listing pushList =
                                                Cms.listing(a.engine(pushSite).detail(pushTarget));
                                        if (!pushList.videos.isEmpty()
                                                && !pushList.videos.get(0).lines.isEmpty()
                                                && !pushList.videos
                                                        .get(0)
                                                        .lines
                                                        .get(0)
                                                        .episodes
                                                        .isEmpty()) {
                                            Cms.Line pLine = pushList.videos.get(0).lines.get(0);
                                            targetFlag = pLine.name;
                                            targetId = pLine.episodes.get(0).url;
                                        }
                                    }
                                }
                                JSONObject result = null;
                                Cms.Episode resolvedCandidate = null;
                                Exception primaryError = null;
                                PlayerProbeBudget probes = new PlayerProbeBudget();
                                probes.remember(targetSite, targetFlag, targetId);
                                try {
                                    DanmuOwnership.RequestContext prevScope =
                                            DanmuOwnership.GLOBAL.bindThreadScope(resolveDanmuCtx);
                                    try {
                                        final Cms.Site resolveSite = targetSite;
                                        final String resolveFlag = targetFlag;
                                        final String resolveId = targetId;
                                        long resolveStartMs = System.currentTimeMillis();
                                        boolean resolveOk = false;
                                        try {
                                            String rawJson =
                                                    com.poixtig.kino.core.NetdiskResolveCache
                                                            .resolveOrAwait(
                                                                    resolveSite.key,
                                                                    resolveFlag,
                                                                    resolveId,
                                                                    () ->
                                                                            a.engine(resolveSite)
                                                                                    .player(
                                                                                            resolveFlag,
                                                                                            resolveId));
                                            result = new JSONObject(rawJson == null ? "{}" : rawJson);
                                            resolveOk =
                                                    result.optString("url", "").trim().length() > 0;
                                        } finally {
                                            com.poixtig.kino.core.NetdiskFastRace.recordResult(
                                                    resolveSite.key,
                                                    resolveFlag,
                                                    System.currentTimeMillis() - resolveStartMs,
                                                    resolveOk);
                                        }
                                    } finally {
                                        DanmuOwnership.GLOBAL.restoreThreadScope(prevScope);
                                    }
                                    resolvedCandidate = pluginEpisode(targetSite, chosenEp, result);
                                    if (resolvedCandidate.url.regionMatches(
                                            true, 0, "push://", 0, 7)) {
                                        Cms.Site pushSite = PlaybackController.findPushSite(a);
                                        if (pushSite != null) {
                                            String pushTarget = resolvedCandidate.url.substring(7);
                                            Cms.Listing pushList =
                                                    Cms.listing(
                                                            a.engine(pushSite).detail(pushTarget));
                                            if (!pushList.videos.isEmpty()
                                                    && !pushList.videos.get(0).lines.isEmpty()
                                                    && !pushList.videos
                                                            .get(0)
                                                            .lines
                                                            .get(0)
                                                            .episodes
                                                            .isEmpty()) {
                                                Cms.Line pLine =
                                                        pushList.videos.get(0).lines.get(0);
                                                if (!probes.remember(
                                                        pushSite,
                                                        pLine.name,
                                                        pLine.episodes.get(0).url)) {
                                                    throw new java.io.IOException(
                                                            "此剧集的推送播放地址无效或重复");
                                                }
                                                JSONObject pushRes;
                                                DanmuOwnership.RequestContext prevPushScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                resolveDanmuCtx);
                                                try {
                                                    pushRes =
                                                            new JSONObject(
                                                                    a.engine(pushSite)
                                                                            .player(
                                                                                    pLine.name,
                                                                                    pLine.episodes
                                                                                            .get(0)
                                                                                            .url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevPushScope);
                                                }
                                                resolvedCandidate =
                                                        pluginEpisode(pushSite, chosenEp, pushRes);
                                                result = pushRes;
                                            }
                                        }
                                    }
                                } catch (Throwable e) {
                                    if (targetSite.api != null && targetSite.api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)
                                            && e instanceof Exception) throw (Exception) e;
                                    propagateLoginRequired(e);
                                    primaryError =
                                            e instanceof Exception
                                                    ? (Exception) e
                                                    : new java.io.IOException(
                                                            "运行环境或扩展异常："
                                                                    + e.getClass().getSimpleName(),
                                                            e);
                                }

                                boolean primaryPlayable =
                                        resolvedCandidate != null
                                                && resolvedCandidate.url != null
                                                && !resolvedCandidate.url.trim().isEmpty()
                                                && ((result != null
                                                                && (result.optInt("parse", 0) != 0
                                                                        || result.optInt("jx", 0)
                                                                                != 0))
                                                        || ((Cms.isMedia(
                                                                                resolvedCandidate
                                                                                        .url.trim())
                                                                        || resolvedCandidate
                                                                                .url
                                                                                .trim()
                                                                                .startsWith(
                                                                                        "magnet:?"))
                                                                && ensureReachablePlayableUrl(
                                                                        targetSite,
                                                                        resolvedCandidate)));
                                if (!primaryPlayable
                                        && s != null
                                        && !"live".equals(s.key)
                                        && v != null
                                        && v.id != null
                                        && !v.id.trim().isEmpty()
                                        && !"0".equals(v.id.trim())
                                        && !"1".equals(v.id.trim())) {
                                    // Netdisk/CMS/Spider detail URLs may carry short-lived tokens;
                                    // invalidate stale cache and do one live detail refresh first.
                                    try {
                                        String dCacheKey =
                                                a.engineEpoch
                                                        + ":"
                                                        + s.key.length()
                                                        + ":"
                                                        + s.key
                                                        + v.id.trim();
                                        a.detailCache.remove(dCacheKey);
                                        SourceController.invalidateDetailDiskCache(
                                                a, s, v.id.trim());
                                        Cms.Listing freshList =
                                                Cms.listing(a.engine(s).detail(v.id.trim()));
                                        if (!freshList.videos.isEmpty()) {
                                            Cms.Video freshVideo = freshList.videos.get(0);
                                            int curIdx =
                                                    line != null
                                                            ? line.episodes.indexOf(chosenEp)
                                                            : 0;
                                            PlaybackController.FreshOriginalTarget freshTarget =
                                                    resolveFreshOriginalTarget(
                                                            freshVideo,
                                                            line,
                                                            chosenEp,
                                                            line != null ? line.name : "",
                                                            chosenEp != null ? chosenEp.name : "",
                                                            Math.max(0, curIdx));
                                            if (freshTarget != null
                                                    && freshTarget.line != null
                                                    && freshTarget.episode != null
                                                    && probes.remember(
                                                            s,
                                                            freshTarget.line.name,
                                                            freshTarget.episode.url)) {
                                                DanmuOwnership.RequestContext freshCtx =
                                                        beginDanmuContext(
                                                                a,
                                                                s,
                                                                freshVideo,
                                                                freshTarget.line,
                                                                freshTarget.episode,
                                                                true);
                                                DanmuOwnership.RequestContext prevFreshScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                freshCtx);
                                                JSONObject freshRes;
                                                try {
                                                    freshRes =
                                                            new JSONObject(
                                                                    a.engine(s)
                                                                            .player(
                                                                                    freshTarget
                                                                                            .line
                                                                                            .name,
                                                                                    freshTarget
                                                                                            .episode
                                                                                            .url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevFreshScope);
                                                }
                                                Cms.Episode freshResolved =
                                                        pluginEpisode(
                                                                s, freshTarget.episode, freshRes);
                                                String freshUrl =
                                                        freshResolved.url == null
                                                                ? ""
                                                                : freshResolved.url.trim();
                                                if (!freshUrl.isEmpty()
                                                        && ((freshRes.optInt("parse", 0) != 0
                                                                        || freshRes.optInt("jx", 0)
                                                                                != 0)
                                                                || ((Cms.isMedia(freshUrl)
                                                                                || freshUrl
                                                                                        .startsWith(
                                                                                                "magnet:?"))
                                                                        && ensureReachablePlayableUrl(
                                                                                s,
                                                                                freshResolved)))) {
                                                    result = freshRes;
                                                    resolvedCandidate = freshResolved;
                                                    chosenLine = freshTarget.line;
                                                    chosenEp = freshTarget.episode;
                                                    primaryError = null;
                                                    primaryPlayable = true;
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        propagateLoginRequired(ignored);
                                    }
                                }
                                boolean canSearch =
                                        s != null
                                                && !"live".equals(s.key)
                                                && s.searchable
                                                && v != null
                                                && v.title != null
                                                && !v.title.trim().isEmpty();
                                if (!primaryPlayable
                                        && v != null
                                        && v.lines != null
                                        && v.lines.size() > 1) {
                                    if (chosenLine != null && chosenLine.name != null) {
                                        triedSibs.add(chosenLine.name.trim());
                                    }
                                    List<Cms.Line> rankedSibs =
                                            rankSiblingFallbackLines(s, line, v.lines);
                                    for (int tier = 0; tier < 2 && !primaryPlayable; tier++) {
                                        for (Cms.Line altLine : rankedSibs) {
                                            if (!probes.hasBackup(canSearch)) break;
                                            if (altLine == null
                                                    || altLine == line
                                                    || altLine == chosenLine
                                                    || altLine.episodes.isEmpty()) {
                                                continue;
                                            }
                                            String altName =
                                                    altLine.name == null ? "" : altLine.name.trim();
                                            if (!altName.isEmpty() && triedSibs.contains(altName)) {
                                                continue;
                                            }
                                            Cms.Episode altEp =
                                                    findMatchingEpisode(altLine, line, ep);
                                            if (altEp == null || altEp.url == null) continue;
                                            boolean allowed =
                                                    tier == 0
                                                            ? canAutoHopToLine(
                                                                    s, line, altLine, altEp)
                                                            : canAutoHopCrossDriveFallback(
                                                                    s, line, altLine, altEp);
                                            if (!allowed
                                                    || !probes.takeBackup(
                                                            s, altLine.name, altEp.url, canSearch))
                                                continue;
                                            if (!altName.isEmpty()) triedSibs.add(altName);
                                            try {
                                                DanmuOwnership.RequestContext altCtx =
                                                        beginDanmuContext(
                                                                a, s, v, altLine, altEp, true);
                                                DanmuOwnership.RequestContext prevAltScope =
                                                        DanmuOwnership.GLOBAL.bindThreadScope(
                                                                altCtx);
                                                JSONObject altRes;
                                                try {
                                                    altRes =
                                                            new JSONObject(
                                                                    a.engine(s)
                                                                            .player(
                                                                                    altLine.name,
                                                                                    altEp.url));
                                                } finally {
                                                    DanmuOwnership.GLOBAL.restoreThreadScope(
                                                            prevAltScope);
                                                }
                                                Cms.Episode altResolved =
                                                        pluginEpisode(s, altEp, altRes);
                                                String altUrl =
                                                        altResolved.url == null
                                                                ? ""
                                                                : altResolved.url.trim();
                                                if (!altUrl.isEmpty()
                                                        && ((altRes.optInt("parse", 0) != 0
                                                                        || altRes.optInt("jx", 0)
                                                                                != 0)
                                                                || ((Cms.isMedia(altUrl)
                                                                                || altUrl
                                                                                        .startsWith(
                                                                                                "magnet:?"))
                                                                        && ensureReachablePlayableUrl(
                                                                                s, altResolved)))) {
                                                    result = altRes;
                                                    resolvedCandidate = altResolved;
                                                    chosenLine = altLine;
                                                    chosenEp = altEp;
                                                    primaryError = null;
                                                    primaryPlayable = true;
                                                    break;
                                                }
                                            } catch (Throwable ignored) {
                                                propagateLoginRequired(ignored);
                                            }
                                        }
                                    }
                                }
                                if (!primaryPlayable && canSearch) {
                                    // Same-site search rebind: when history's saved vod_id rotated
                                    // or expired on the exact same site, searching by title gets
                                    // the fresh vod_id & playable URLs without leaving the site!
                                    try {
                                        Cms.Video searchedVideo =
                                                searchFreshVideoOnSameSite(a, s, v.title, v.id);
                                        if (searchedVideo != null
                                                && searchedVideo.lines != null
                                                && !searchedVideo.lines.isEmpty()) {
                                            int curIdx =
                                                    line != null
                                                            ? Math.max(
                                                                    0,
                                                                    line.episodes.indexOf(chosenEp))
                                                            : 0;
                                            String origLName = line != null ? line.name : "";
                                            String origEName =
                                                    chosenEp != null ? chosenEp.name : "";
                                            PlaybackController.FreshOriginalTarget sTarget =
                                                    resolveFreshOriginalTarget(
                                                            searchedVideo,
                                                            line,
                                                            chosenEp,
                                                            origLName,
                                                            origEName,
                                                            curIdx);
                                            List<Cms.Line> tryLines = new ArrayList<>();
                                            if (sTarget.line != null && sTarget.episode != null) {
                                                tryLines.add(sTarget.line);
                                            }
                                            for (Cms.Line rl :
                                                    rankSiblingFallbackLines(
                                                            s, line, searchedVideo.lines)) {
                                                if (rl != null && !tryLines.contains(rl)) {
                                                    tryLines.add(rl);
                                                }
                                            }
                                            for (Cms.Line candLine : tryLines) {
                                                if (!probes.hasBackup(false)) break;
                                                if (candLine == null
                                                        || candLine.episodes == null
                                                        || candLine.episodes.isEmpty()) {
                                                    continue;
                                                }
                                                Cms.Episode candEp =
                                                        candLine == sTarget.line
                                                                ? sTarget.episode
                                                                : findMatchingEpisode(
                                                                        candLine, line, chosenEp);
                                                if (candEp == null
                                                        || candEp.url == null
                                                        || isQrOrAuthPromptLine(candLine, candEp)
                                                        || !probes.takeBackup(
                                                                s,
                                                                candLine.name,
                                                                candEp.url,
                                                                false)) {
                                                    continue;
                                                }
                                                try {
                                                    DanmuOwnership.RequestContext sCtx =
                                                            beginDanmuContext(
                                                                    a,
                                                                    s,
                                                                    searchedVideo,
                                                                    candLine,
                                                                    candEp,
                                                                    true);
                                                    DanmuOwnership.RequestContext prevSScope =
                                                            DanmuOwnership.GLOBAL.bindThreadScope(
                                                                    sCtx);
                                                    JSONObject sRes;
                                                    try {
                                                        sRes =
                                                                new JSONObject(
                                                                        a.engine(s)
                                                                                .player(
                                                                                        candLine.name,
                                                                                        candEp.url));
                                                    } finally {
                                                        DanmuOwnership.GLOBAL.restoreThreadScope(
                                                                prevSScope);
                                                    }
                                                    Cms.Episode sResolved =
                                                            pluginEpisode(s, candEp, sRes);
                                                    String sUrl =
                                                            sResolved.url == null
                                                                    ? ""
                                                                    : sResolved.url.trim();
                                                    if (!sUrl.isEmpty()
                                                            && ((sRes.optInt("parse", 0) != 0
                                                                            || sRes.optInt("jx", 0)
                                                                                    != 0)
                                                                    || ((Cms.isMedia(sUrl)
                                                                                    || sUrl
                                                                                            .startsWith(
                                                                                                    "magnet:?"))
                                                                            && ensureReachablePlayableUrl(
                                                                                    s,
                                                                                    sResolved)))) {
                                                        if (searchedVideo.id != null
                                                                && !searchedVideo
                                                                        .id
                                                                        .trim()
                                                                        .isEmpty()) {
                                                            v.id = searchedVideo.id.trim();
                                                        }
                                                        v.lines.clear();
                                                        v.lines.addAll(searchedVideo.lines);
                                                        result = sRes;
                                                        resolvedCandidate = sResolved;
                                                        chosenLine = candLine;
                                                        chosenEp = candEp;
                                                        primaryError = null;
                                                        primaryPlayable = true;
                                                        break;
                                                    }
                                                } catch (Throwable ignored) {
                                                    propagateLoginRequired(ignored);
                                                }
                                            }
                                        }
                                    } catch (Throwable ignored) {
                                        propagateLoginRequired(ignored);
                                    }
                                }
                                if (primaryError != null && resolvedCandidate == null) {
                                    throw primaryError;
                                }
                                if (!primaryPlayable
                                        && resolvedCandidate != null
                                        && isUnreachableExternalLoopbackUrl(
                                                resolvedCandidate.url)) {
                                    throw new java.io.IOException("此剧集的本地播放代理未响应，请重试或切换线路");
                                }
                                final JSONObject finalResult =
                                        result != null ? result : new JSONObject();
                                final Cms.Episode resolved =
                                        resolvedCandidate != null
                                                ? resolvedCandidate
                                                : MediaOptions.episode(
                                                        targetSite, chosenEp, finalResult);
                                final Cms.Line finalLine = chosenLine;
                                final Cms.Episode finalEp = chosenEp;
                                final boolean switchedLine =
                                        chosenLine != line && chosenLine != null;
                                a.ui.post(
                                        () -> {
                                            if (serial != a.playbackResolveSerial
                                                    || ticket != a.generation
                                                    || a.isFinishing()) {
                                                JSONObject unused =
                                                        resolved.media.optJSONObject("embySession");
                                                if (unused != null
                                                        && s != null
                                                        && s.api != null
                                                        && s.api.startsWith(
                                                                com.pilipala.emby.EmbyLibrary
                                                                        .PREFIX))
                                                    try {
                                                        com.pilipala.emby.EmbyAccounts.open(
                                                                        a, s.api)
                                                                .track(unused)
                                                                .stop(0);
                                                    } catch (Exception ignored) {
                                                    }
                                                return;
                                            }
                                            try {
                                                MediaOptions.copyRecoveryState(ep, finalEp);
                                                recordTriedLineNames(finalEp, triedSibs);
                                                MediaOptions.copyRecoveryState(finalEp, resolved);
                                                if (switchedLine) {
                                                    a.activeLine = finalLine;
                                                    a.activeEpisode = finalEp;
                                                    a.toast("当前线路响应异常，已自动切换至 " + finalLine.name);
                                                }
                                                String url =
                                                        resolved.url == null
                                                                ? ""
                                                                : resolved.url.trim();
                                                String sourceMessage =
                                                        MediaOptions.playerMessage(finalResult);
                                                boolean netdisk =
                                                        looksLikeNetdiskLine(
                                                                s, finalLine, finalEp.url);
                                                boolean requiresLogin =
                                                        netdisk
                                                                && PlaybackFailure
                                                                        .requiresNetdiskLogin(
                                                                                sourceMessage);
                                                if (url.isEmpty()
                                                        && sourceMessage.isEmpty()
                                                        && finalEp.url != null) {
                                                    String fallbackEpUrl =
                                                            LocalProxy.rewrite(finalEp.url.trim());
                                                    if ((Cms.isMedia(fallbackEpUrl)
                                                                    && !Cms.isNetdiskSharePage(
                                                                            fallbackEpUrl))
                                                            || fallbackEpUrl.startsWith(
                                                                    "magnet:?")) {
                                                        url = fallbackEpUrl;
                                                        resolved.url = fallbackEpUrl;
                                                    }
                                                }
                                                if (!url.isEmpty()
                                                        && (finalResult.optInt("parse", 0) != 0
                                                                || finalResult.optInt("jx", 0)
                                                                        != 0)) {
                                                    String playPrefix =
                                                            finalResult.optString(
                                                                    "playUrl", s.playUrl);
                                                    if ((playPrefix == null || playPrefix.isEmpty())
                                                            && a.config != null
                                                            && !a.config.parses.isEmpty()) {
                                                        PlaybackController.clearPlaybackLoading(a);
                                                        resolveCmsWithParser(a, s, v, resolved, "");
                                                        return;
                                                    }
                                                    PlaybackController.resolveWebPage(a, s, v, resolved, playPrefix);
                                                    return;
                                                }
                                                PlaybackController.clearPlaybackLoading(a);
                                                if (url.isEmpty()) {
                                                    a.changingMiniEpisode = false;
                                                    if (!requiresLogin
                                                            && PlaybackController.tryHistoryCrossSourceFailover(
                                                                    a,
                                                                    s,
                                                                    v,
                                                                    a.resumeAt,
                                                                    netdisk
                                                                            ? "原网盘线路未返回播放地址"
                                                                            : "原片源未返回有效播放地址")) {
                                                        return;
                                                    }
                                                    PlaybackController.failInPlaceSwitch(
                                                            a,
                                                            sourceMessage.isEmpty()
                                                                    ? PlaybackFailure
                                                                            .unresolvedAddress(
                                                                                    netdisk, true)
                                                                    : sourceMessage);
                                                    return;
                                                }
                                                if (!Cms.isMedia(url)
                                                        && !url.startsWith("magnet:?")) {
                                                    a.changingMiniEpisode = false;
                                                    PlaybackController.failInPlaceSwitch(
                                                            a,
                                                            sourceMessage.isEmpty()
                                                                    ? PlaybackFailure
                                                                            .unresolvedAddress(
                                                                                    netdisk
                                                                                            || looksLikeNetdiskLine(
                                                                                                    s,
                                                                                                    finalLine,
                                                                                                    url),
                                                                                    false)
                                                                    : sourceMessage);
                                                    return;
                                                }
                                                PlaybackController.openPlayer(a, s, v, resolved);
                                            } catch (Throwable error) {
                                                AppLog.w(
                                                        "PlaybackController",
                                                        "parse player response failed",
                                                        error);
                                                a.changingMiniEpisode = false;
                                                PlaybackController.clearPlaybackLoading(a);
                                                PlaybackController.failInPlaceSwitch(a, "播放信息无法读取，请重试");
                                            }
                                        });
                            } catch (Throwable error) {
                                AppLog.w("PlaybackController", "engine.player failed", error);
                                a.ui.post(
                                        () -> {
                                            if (serial != a.playbackResolveSerial
                                                    || ticket != a.generation) return;
                                            a.changingMiniEpisode = false;
                                            PlaybackController.clearPlaybackLoading(a);
                                            if (error instanceof LoginRequired) {
                                                PlaybackController.failInPlaceSwitch(a, error.getMessage());
                                                return;
                                            }
                                            if (PlaybackController.tryHistoryCrossSourceFailover(
                                                    a, s, v, a.resumeAt, "原片源解析失败")) {
                                                return;
                                            }
                                            PlaybackController.failInPlaceSwitch(a, a.message(error));
                                        });
                            }
                        });
        a.pageRequests.add(request);
    }

    static final class LoginRequired extends java.io.IOException {
        LoginRequired(String message) {
            super(message);
        }
    }

    static Cms.Episode pluginEpisode(Cms.Site site, Cms.Episode original, JSONObject response)
            throws Exception {
        Cms.Episode resolved = MediaOptions.episode(site, original, response);
        String message = MediaOptions.playerMessage(response);
        if (PlaybackFailure.requiresNetdiskLogin(message)) {
            String url = resolved.url == null ? "" : resolved.url.trim();
            boolean canResolve =
                    !url.isEmpty()
                            && (response.optInt("parse", 0) != 0
                                    || response.optInt("jx", 0) != 0
                                    || MediaOptions.looksLikePlayableUrl(url)
                                    || url.regionMatches(true, 0, "webview://", 0, 10));
            if (!canResolve) throw new LoginRequired(message);
        }
        return resolved;
    }

    private static void propagateLoginRequired(Throwable error) throws LoginRequired {
        if (error instanceof LoginRequired) throw (LoginRequired) error;
        if (PlaybackFailure.requiresNetdiskLogin(error.getMessage())) {
            throw new LoginRequired(error.getMessage());
        }
    }

    private static String extractEmbeddedStreamUrl(String baseUrl, String body) {
        if (body == null || body.isEmpty()) return "";
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile(
                                "(?:const|var|let)?\\s*(?:url|main|playurl|src|vid)\\s*[:=]\\s*[\"']([^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?)[\"']",
                                java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(body);
        if (!m.find()) {
            m =
                    java.util.regex.Pattern.compile(
                                    "[\"']((?:https?:)?//[^\"']+\\.(?:m3u8|mp4)(?:\\?[^\"']*)?|/[^\"'\\s<>]+\\.(?:m3u8|mp4)(?:\\?[^\"'\\s<>]*)?)[\"']",
                                    java.util.regex.Pattern.CASE_INSENSITIVE)
                            .matcher(body);
            if (!m.find()) return "";
        }
        String found = m.group(1).trim().replace("\\/", "/");
        if (found.isEmpty()) return "";
        try {
            if (found.startsWith("//")) return "https:" + found;
            if (Cms.isHttp(found)) return found;
            if (baseUrl != null && Cms.isHttp(baseUrl)) {
                return new java.net.URI(baseUrl).resolve(found).toString();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    static void resolveCmsWithParser(
            MainActivity a, Cms.Site s, Cms.Video v, Cms.Episode ep, String preferredPrefix) {
        if (a.playbackLoading != null) return;
        PlaybackController.showPlaybackLoading(a);
        PluginDialogStyler.watch(a);
        final int serial = a.playbackResolveSerial, ticket = a.generation;
        Future<?> request =
                RequestScope.submit(
                        PlaybackController.PLAYER_RESOLVE,
                        () -> {
                            // 0. If ep.url is an HTML share wrapper with an embedded .m3u8/.mp4,
                            // extract it directly before falling back to external parsers.
                            if (ep.url != null
                                    && Cms.isHttp(ep.url)
                                    && !Cms.isNetdiskSharePage(ep.url)) {
                                try {
                                    String html = Cms.fetch(ep.url, s.headers);
                                    String embedded = extractEmbeddedStreamUrl(ep.url, html);
                                    if (Cms.isDirectStreamUrl(embedded)) {
                                        final Cms.Episode directEp = new Cms.Episode();
                                        directEp.name = ep.name;
                                        directEp.url = embedded;
                                        MediaOptions.copyRecoveryState(ep, directEp);
                                        directEp.headers.putAll(
                                                Cms.inheritedHeaders(s.api, embedded, s.headers));
                                        a.ui.post(
                                                () -> {
                                                    if (serial != a.playbackResolveSerial
                                                            || ticket != a.generation
                                                            || a.isFinishing()) return;
                                                    PlaybackController.clearPlaybackLoading(a);
                                                    PlaybackController.openPlayer(a, s, v, directEp);
                                                });
                                        return;
                                    }
                                } catch (Exception ignored) {
                                }
                            }
                            // 1. Try preferredPrefix or JSON parsers in config.parses
                            List<Cms.Parse> candidates = new java.util.ArrayList<>();
                            if (preferredPrefix != null && Cms.isHttp(preferredPrefix)) {
                                Cms.Parse direct = new Cms.Parse();
                                direct.name = s.name;
                                direct.url = preferredPrefix;
                                direct.type = 1;
                                direct.headers.putAll(s.headers);
                                candidates.add(direct);
                            }
                            if (a.config != null && a.config.parses != null) {
                                for (Cms.Parse p : a.config.parses) {
                                    if (p != null && Cms.isHttp(p.url)) candidates.add(p);
                                }
                            }
                            String webFallbackPrefix =
                                    preferredPrefix != null ? preferredPrefix : "";
                            for (int i = 0; i < Math.min(4, candidates.size()); i++) {
                                if (Thread.currentThread().isInterrupted()) return;
                                Cms.Parse p = candidates.get(i);
                                if (p.type == 0 && webFallbackPrefix.isEmpty()) {
                                    webFallbackPrefix = p.url;
                                }
                                if (p.type == 1 || p.type == 2 || p.type == 3 || i == 0) {
                                    try {
                                        String targetUrl =
                                                p.url + java.net.URLEncoder.encode(ep.url, "UTF-8");
                                        String resp = Cms.fetch(targetUrl, p.headers);
                                        if (resp != null && resp.trim().startsWith("{")) {
                                            JSONObject jo = new JSONObject(resp.trim());
                                            String mediaUrl = jo.optString("url", "").trim();
                                            if (Cms.isMedia(mediaUrl)
                                                    && !Cms.isNetdiskSharePage(mediaUrl)) {
                                                final Cms.Episode resolved =
                                                        MediaOptions.episode(s, ep, jo);
                                                a.ui.post(
                                                        () -> {
                                                            if (serial != a.playbackResolveSerial
                                                                    || ticket != a.generation
                                                                    || a.isFinishing()) return;
                                                            PlaybackController.clearPlaybackLoading(a);
                                                            PlaybackController.openPlayer(a, s, v, resolved);
                                                        });
                                                return;
                                            }
                                        }
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                            final String finalPrefix = webFallbackPrefix;
                            a.ui.post(
                                    () -> {
                                        if (serial != a.playbackResolveSerial
                                                || ticket != a.generation
                                                || a.isFinishing()) return;
                                        if (Cms.isHttp(finalPrefix + ep.url)) {
                                            PlaybackController.resolveWebPage(a, s, v, ep, finalPrefix);
                                        } else if (Cms.isMedia(ep.url)
                                                && !Cms.isNetdiskSharePage(ep.url)) {
                                            PlaybackController.clearPlaybackLoading(a);
                                            PlaybackController.openPlayer(a, s, v, ep);
                                        } else {
                                            a.changingMiniEpisode = false;
                                            PlaybackController.clearPlaybackLoading(a);
                                            PlaybackController.failInPlaceSwitch(a, "此剧集需要外部解析，未找到可用解析接口");
                                        }
                                    });
                        });
        a.pageRequests.add(request);
    }

}
