package com.pilipala.marcomovie;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Loopback HLS proxy with real-time 64 KiB MPEG-TS sync detection (strips fake PNG/GIF/JPEG
 * disguise headers without full-segment buffering), nested playlist/key URI rewriting, and opt-in
 * heuristic discontinuity ad-block stripping.
 *
 * Pure playlist parsing, URI resolution, MPEG-TS sync probing, and VOD ad-block stripping live in
 * {@link KinoHlsPlaylistRewriter}.
 */
public final class HlsStreamProxy {
    private static final java.util.regex.Pattern QUERY_OR_HASH_PAT = java.util.regex.Pattern.compile("[?#]");
    static final int PROBE_LIMIT = 64 * 1024;
    static final int TS_PACKET_SIZE = 188;
    private static final int MAX_SESSIONS = 64;
    private static final int MAX_SESSION_URLS = 4096;
    private static final int SINGLE_FLIGHT_MAX_BYTES = 6 * 1024 * 1024;
    private static final byte[] CRLF = new byte[] {13, 10};
    private static final byte[] CHUNKED_EOF = "0\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

    static final class Session {
        final String id;
        final Map<String, String> headers;
        final boolean stripAds;
        final ConcurrentHashMap<Integer, String> idToUrl = new ConcurrentHashMap<>();
        final ConcurrentHashMap<String, Integer> urlToId = new ConcurrentHashMap<>();
        final AtomicInteger nextId = new AtomicInteger(0);

        Session(String id, Map<String, String> headers, boolean stripAds) {
            this.id = id;
            this.headers =
                    headers == null
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.stripAds = stripAds;
        }

        int registerUrl(String url) {
            Integer existing = urlToId.get(url);
            if (existing != null) return existing;
            int assigned = nextId.getAndIncrement();
            Integer raced = urlToId.putIfAbsent(url, assigned);
            if (raced != null) return raced;
            idToUrl.put(assigned, url);
            // Bound Live HLS segment URL maps so 24/7 IPTV sessions never leak memory.
            if (idToUrl.size() > MAX_SESSION_URLS) {
                int cutoff = assigned - (MAX_SESSION_URLS / 2);
                for (Map.Entry<Integer, String> e : idToUrl.entrySet()) {
                    Integer key = e.getKey();
                    if (key != null && key < cutoff) {
                        if (idToUrl.remove(key, e.getValue())) {
                            urlToId.remove(e.getValue(), key);
                        }
                    }
                }
            }
            return assigned;
        }

        String resolveId(int index) {
            return idToUrl.get(index);
        }
    }

    private static final Map<String, Session> SESSIONS =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, Session>(32, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Session> eldest) {
                            return size() > MAX_SESSIONS;
                        }
                    });

    private static final ConcurrentHashMap<String, SegmentFlight> IN_FLIGHT_SEGMENTS =
            new ConcurrentHashMap<>();

    private static final class SegmentFlight {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicInteger waiters = new AtomicInteger(0);
        volatile byte[] payload;
        volatile String contentType;
        volatile int statusCode;
    }

    public interface LinkRewriter {
        String rewrite(String resolvedUrl, boolean playlist, boolean raw);
    }

    private HlsStreamProxy() {}

    public static boolean looksLikeHls(String url, String declaredMime) {
        if (declaredMime != null && declaredMime.toLowerCase(Locale.ROOT).contains("mpegurl")) {
            return true;
        }
        if (url == null || !Cms.isHttp(url)) return false;
        String lower = url.toLowerCase(Locale.ROOT);
        if (ProxyAddress.isLoopbackHost(safeHost(url))
                && (lower.contains("/hls?") || lower.contains("/seg?"))) {
            return false;
        }
        String path = QUERY_OR_HASH_PAT.split(lower, 2)[0];
        return path.endsWith(".m3u8")
                || path.endsWith(".m3u")
                || lower.contains(".m3u8?")
                || lower.contains(".m3u8&");
    }

    private static String safeHost(String url) {
        try {
            return new URI(url).getHost();
        } catch (Exception ignored) {
            return "";
        }
    }

    public static String register(
            String playlistUrl, Map<String, String> headers, boolean stripAds) {
        LocalProxy.hlsRouteHandler = HlsStreamProxy::handle;
        String sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Session session = new Session(sid, headers, stripAds);
        int rootId = session.registerUrl(playlistUrl);
        SESSIONS.put(sid, session);
        return buildLocalUrl("/hls", sid, rootId, false);
    }

    static String buildLocalUrl(String route, String sid, int targetId, boolean raw) {
        StringBuilder sb =
                new StringBuilder(ProxyAddress.base())
                        .append(route)
                        .append("?sid=")
                        .append(sid)
                        .append("&t=")
                        .append(targetId);
        if (raw) sb.append("&raw=1");
        String tok = ProxyAddress.token;
        if (tok != null && !tok.isEmpty()) {
            sb.append("&_mm_token=").append(tok);
        }
        return sb.toString();
    }

    /**
     * Locates the first MPEG-TS sync byte ({@code 0x47}) aligned on a 188-byte packet stride.
     * Returns {@code 0} if the buffer already begins with TS packets or if no valid TS sync stride
     * is present (e.g., fMP4 / AAC / WebVTT segments).
     */
    public static int findTsSyncOffset(byte[] buf, int length) {
        return KinoHlsPlaylistRewriter.findTsSyncOffset(buf, length);
    }

    static String resolveUrl(String baseUrl, String relative) {
        return KinoHlsPlaylistRewriter.resolveUrl(baseUrl, relative);
    }

    static String rewritePlaylist(
            String content, String baseUrl, boolean stripAds, LinkRewriter rewriter) {
        return KinoHlsPlaylistRewriter.rewritePlaylist(content, baseUrl, stripAds, rewriter);
    }

    static List<String> stripDiscontinuityAds(List<String> lines, String baseUrl) {
        return KinoHlsPlaylistRewriter.stripDiscontinuityAds(lines, baseUrl);
    }

    static List<String> stripMinorityClusterAds(List<String> lines, String baseUrl) {
        return KinoHlsPlaylistRewriter.stripMinorityClusterAds(lines, baseUrl);
    }

    static boolean handle(
            String path,
            String method,
            Map<String, String> queryParams,
            Map<String, String> requestHeaders,
            OutputStream out)
            throws IOException {
        String sid = queryParams.get("sid");
        String targetStr = queryParams.get("t");
        if (sid == null || targetStr == null) {
            LocalProxy.simple(out, 400, "Missing HLS session parameters");
            return false;
        }
        Session session = SESSIONS.get(sid);
        if (session == null) {
            LocalProxy.simple(out, 404, "HLS session expired");
            return false;
        }
        int targetId;
        try {
            targetId = Integer.parseInt(targetStr);
        } catch (NumberFormatException invalid) {
            LocalProxy.simple(out, 400, "Invalid HLS target");
            return false;
        }
        String targetUrl = session.resolveId(targetId);
        if (targetUrl == null || !Cms.isHttp(targetUrl)) {
            LocalProxy.simple(out, 404, "HLS target not found");
            return false;
        }
        if ("/hls".equals(path)) {
            return servePlaylist(session, targetUrl, method, out);
        }
        boolean raw = "1".equals(queryParams.get("raw"));
        String rangeHdr = requestHeaders != null ? requestHeaders.get("range") : null;
        if (!raw && !"HEAD".equals(method) && (rangeHdr == null || rangeHdr.isEmpty())) {
            scheduleNextSegmentPrefetch(session, targetId + 1);
            scheduleNextSegmentPrefetch(session, targetId + 2);
            scheduleNextSegmentPrefetch(session, targetId + 3);
            com.poixtig.kino.media.KinoHlsPrefetcher.CachedSegment cached =
                    com.poixtig.kino.media.KinoHlsPrefetcher.take(session.id, targetId);
            if (cached != null) {
                String hdr =
                        "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: "
                                + cached.getContentType()
                                + "\r\nContent-Length: "
                                + cached.getBytes().length
                                + "\r\n\r\n";
                out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
                out.write(cached.getBytes());
                out.flush();
                return false;
            }
        }
        return serveSegment(session, targetUrl, method, raw, requestHeaders, out);
    }

    private static void scheduleNextSegmentPrefetch(Session session, int nextId) {
        String nextUrl = session.resolveId(nextId);
        if (nextUrl == null || !Cms.isHttp(nextUrl)) return;
        String lower = QUERY_OR_HASH_PAT.split(nextUrl, 2)[0].toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m3u8") || lower.endsWith(".key") || lower.endsWith(".vtt")) return;
        com.poixtig.kino.media.KinoHlsPrefetcher.prefetch(
                session.id,
                nextId,
                nextUrl,
                url -> {
                    try (MediaDiskCache.UpstreamCall up =
                            MediaDiskCache.openUpstreamCall(url, session.headers, null)) {
                        if (up.response.code() >= 400 || up.response.body() == null) return null;
                        String ct = up.response.header("Content-Type");
                        String safeCt =
                                ct != null && LocalProxy.safe(ct) ? ct : "video/mp2t";
                        long expectedLen = parseOkHttpContentLength(up.response);
                        byte[] bytes =
                                readAllBounded(up.response.body().byteStream(), 4 * 1024 * 1024);
                        if (bytes.length == 0 || (expectedLen > 0 && bytes.length < expectedLen)) {
                            return null;
                        }
                        String finalPath =
                                QUERY_OR_HASH_PAT.split(up.response.request().url().toString(), 2)[0]
                                        .toLowerCase(Locale.ROOT);
                        boolean skipProbe =
                                finalPath.endsWith(".m4s")
                                        || finalPath.endsWith(".mp4")
                                        || finalPath.endsWith(".key")
                                        || finalPath.endsWith(".vtt");
                        if (!skipProbe) {
                            int syncOff = findTsSyncOffset(bytes, bytes.length);
                            if (syncOff > 0 && syncOff < bytes.length) {
                                byte[] stripped = new byte[bytes.length - syncOff];
                                System.arraycopy(bytes, syncOff, stripped, 0, stripped.length);
                                bytes = stripped;
                                safeCt = "video/mp2t";
                            }
                        }
                        return new com.poixtig.kino.media.KinoHlsPrefetcher.CachedSegment(
                                bytes, safeCt);
                    } catch (Throwable ignored) {
                        return null;
                    }
                });
    }

    private static boolean servePlaylist(
            Session session, String targetUrl, String method, OutputStream out) throws IOException {
        try (MediaDiskCache.UpstreamCall up =
                MediaDiskCache.openUpstreamCall(targetUrl, session.headers, null)) {
            int code = up.response.code();
            String finalUrl = up.response.request().url().toString();
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream playlist HTTP " + code);
                return false;
            }
            okhttp3.ResponseBody body = up.response.body();
            byte[] rawBytes =
                    body != null ? readAllBounded(body.byteStream(), 8 * 1024 * 1024) : new byte[0];
            String text = new String(rawBytes, StandardCharsets.UTF_8);
            final int[] warmSegIds = new int[] {-1, -1};
            String rewritten =
                    rewritePlaylist(
                            text,
                            finalUrl,
                            session.stripAds,
                            (resolved, isPlaylist, isRaw) -> {
                                int id = session.registerUrl(resolved);
                                if (!isPlaylist && !isRaw) {
                                    if (warmSegIds[0] < 0) warmSegIds[0] = id;
                                    else if (warmSegIds[1] < 0) warmSegIds[1] = id;
                                }
                                return buildLocalUrl(
                                        isPlaylist ? "/hls" : "/seg", session.id, id, isRaw);
                            });
            byte[] payload = rewritten.getBytes(StandardCharsets.UTF_8);
            String headers =
                    "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/vnd.apple.mpegurl; charset=utf-8\r\n"
                            + "Cache-Control: no-store\r\n"
                            + "Connection: close\r\n"
                            + "Content-Length: "
                            + payload.length
                            + "\r\n\r\n";
            out.write(headers.getBytes(StandardCharsets.ISO_8859_1));
            if (!"HEAD".equals(method)) {
                out.write(payload);
            }
            out.flush();
            if (!"HEAD".equals(method)) {
                if (warmSegIds[0] >= 0) scheduleNextSegmentPrefetch(session, warmSegIds[0]);
                if (warmSegIds[1] >= 0) scheduleNextSegmentPrefetch(session, warmSegIds[1]);
            }
            return false;
        }
    }

    private static boolean serveSegment(
            Session session,
            String targetUrl,
            String method,
            boolean raw,
            Map<String, String> requestHeaders,
            OutputStream out)
            throws IOException {
        String range = requestHeaders != null ? requestHeaders.get("range") : null;
        boolean canCoalesce = "GET".equals(method) && range == null && !raw;
        String flightKey = canCoalesce ? (session.id + "|" + targetUrl) : null;
        SegmentFlight joinedFlight = null;
        SegmentFlight ownFlight = null;
        if (flightKey != null) {
            SegmentFlight candidate = new SegmentFlight();
            SegmentFlight existing = IN_FLIGHT_SEGMENTS.putIfAbsent(flightKey, candidate);
            if (existing != null) {
                existing.waiters.incrementAndGet();
                joinedFlight = existing;
            } else {
                ownFlight = candidate;
            }
        }
        if (joinedFlight != null) {
            try {
                if (joinedFlight.done.await(12, TimeUnit.SECONDS)
                        && joinedFlight.payload != null
                        && joinedFlight.statusCode >= 200
                        && joinedFlight.statusCode < 300) {
                    byte[] data = joinedFlight.payload;
                    String mime =
                            joinedFlight.contentType != null
                                    ? joinedFlight.contentType
                                    : "video/mp2t";
                    String head =
                            "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Type: "
                                    + mime
                                    + "\r\nContent-Length: "
                                    + data.length
                                    + "\r\n\r\n";
                    out.write(head.getBytes(StandardCharsets.ISO_8859_1));
                    out.write(data);
                    out.flush();
                    return false;
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            try (MediaDiskCache.UpstreamCall up =
                    MediaDiskCache.openUpstreamCall(targetUrl, session.headers, range)) {
                int code = up.response.code();
                if (code >= 400) {
                    LocalProxy.simple(out, code, "Upstream segment HTTP " + code);
                    return false;
                }
                String contentType = up.response.header("Content-Type");
                long upstreamLength = parseOkHttpContentLength(up.response);
                String contentRange = up.response.header("Content-Range");
                if ("HEAD".equals(method)) {
                    StringBuilder head =
                            new StringBuilder("HTTP/1.1 ")
                                    .append(code)
                                    .append(code == 206 ? " Partial Content" : " OK")
                                    .append("\r\nConnection: close\r\nContent-Type: ")
                                    .append(
                                            contentType != null && LocalProxy.safe(contentType)
                                                    ? contentType
                                                    : "video/mp2t")
                                    .append("\r\n");
                    if (upstreamLength >= 0) {
                        head.append("Content-Length: ").append(upstreamLength).append("\r\n");
                    }
                    head.append("\r\n");
                    out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
                    out.flush();
                    return false;
                }

                String finalUrl = up.response.request().url().toString();
                String lowerPath = QUERY_OR_HASH_PAT.split(finalUrl, 2)[0].toLowerCase(Locale.ROOT);
                boolean skipProbe =
                        raw
                                || range != null
                                || lowerPath.endsWith(".m4s")
                                || lowerPath.endsWith(".mp4")
                                || lowerPath.endsWith(".key")
                                || lowerPath.endsWith(".vtt");

                okhttp3.ResponseBody body = up.response.body();
                try (InputStream upstream =
                        body != null ? body.byteStream() : new ByteArrayInputStream(new byte[0])) {
                    InputStream bodyStream = upstream;
                    int strippedOffset = 0;
                    if (!skipProbe) {
                        byte[] probe = new byte[PROBE_LIMIT];
                        int filled = readFullyUpTo(upstream, probe, probe.length);
                        strippedOffset = findTsSyncOffset(probe, filled);
                        ByteArrayInputStream prefixStream =
                                new ByteArrayInputStream(
                                        probe, strippedOffset, Math.max(0, filled - strippedOffset));
                        bodyStream = new SequenceInputStream(prefixStream, upstream);
                    }

                    String responseMime =
                            strippedOffset > 0
                                    ? "video/mp2t"
                                    : (contentType != null && LocalProxy.safe(contentType)
                                            ? contentType
                                            : "video/mp2t");
                    long finalLength =
                            upstreamLength >= 0
                                    ? Math.max(0L, upstreamLength - strippedOffset)
                                    : -1L;
                    StringBuilder head =
                            new StringBuilder("HTTP/1.1 ")
                                    .append(code)
                                    .append(code == 206 ? " Partial Content" : " OK")
                                    .append("\r\nConnection: close\r\nContent-Type: ")
                                    .append(responseMime)
                                    .append("\r\n");
                    if (contentRange != null
                            && strippedOffset == 0
                            && LocalProxy.safe(contentRange)) {
                        head.append("Content-Range: ").append(contentRange).append("\r\n");
                    }
                    if (finalLength >= 0) {
                        head.append("Content-Length: ").append(finalLength).append("\r\n\r\n");
                    } else {
                        head.append("Transfer-Encoding: chunked\r\n\r\n");
                    }
                    out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));

                    ByteArrayOutputStream flightCapture =
                            (ownFlight != null
                                            && (finalLength < 0
                                                    || finalLength <= SINGLE_FLIGHT_MAX_BYTES))
                                    ? new ByteArrayOutputStream(
                                            finalLength > 0
                                                    ? (int) Math.min(finalLength, 256 * 1024)
                                                    : 64 * 1024)
                                    : null;
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    boolean completedFullBody = true;
                    if (finalLength >= 0) {
                        long remaining = finalLength;
                        while (remaining > 0
                                && (n =
                                                bodyStream.read(
                                                        buf,
                                                        0,
                                                        (int) Math.min(buf.length, remaining)))
                                        != -1) {
                            if (n > 0) {
                                MediaDiskCache.recordUpstreamBytes(n);
                                out.write(buf, 0, n);
                                if (flightCapture != null) {
                                    if (flightCapture.size() + n <= SINGLE_FLIGHT_MAX_BYTES) {
                                        flightCapture.write(buf, 0, n);
                                    } else {
                                        flightCapture = null;
                                    }
                                }
                                remaining -= n;
                            }
                        }
                        if (remaining > 0) {
                            completedFullBody = false;
                        }
                    } else {
                        while ((n = bodyStream.read(buf)) != -1) {
                            if (n == 0) continue;
                            MediaDiskCache.recordUpstreamBytes(n);
                            out.write(
                                    (Integer.toHexString(n) + "\r\n")
                                            .getBytes(StandardCharsets.US_ASCII));
                            out.write(buf, 0, n);
                            out.write(CRLF);
                            if (flightCapture != null) {
                                if (flightCapture.size() + n <= SINGLE_FLIGHT_MAX_BYTES) {
                                    flightCapture.write(buf, 0, n);
                                } else {
                                    flightCapture = null;
                                }
                            }
                        }
                        out.write(CHUNKED_EOF);
                    }
                    out.flush();
                    if (ownFlight != null
                            && flightCapture != null
                            && completedFullBody
                            && ownFlight.waiters.get() > 0) {
                        ownFlight.statusCode = code;
                        ownFlight.contentType = responseMime;
                        ownFlight.payload = flightCapture.toByteArray();
                    }
                    return false;
                }
            }
        } finally {
            if (ownFlight != null && flightKey != null) {
                IN_FLIGHT_SEGMENTS.remove(flightKey, ownFlight);
                ownFlight.done.countDown();
            }
        }
    }

    private static long parseOkHttpContentLength(okhttp3.Response resp) {
        String header = resp.header("Content-Length");
        if (header != null) {
            try {
                return Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        okhttp3.ResponseBody body = resp.body();
        return body != null ? body.contentLength() : -1L;
    }

    private static int readFullyUpTo(InputStream in, byte[] dst, int maxBytes) throws IOException {
        int total = 0;
        while (total < maxBytes) {
            int n = in.read(dst, total, maxBytes - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    private static byte[] readAllBounded(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[8192];
        int n;
        int total = 0;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) throw new IOException("HLS response too large");
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
