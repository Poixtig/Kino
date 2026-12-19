package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;

/**
 * Persistent 256 KiB block-aligned HTTP Range disk cache for direct VOD streams.
 *
 * <p>Stores blocks on disk under {@code <cacheDir>/media-cache/<sha256>/b_<index>.bin} with
 * bounded LRU eviction, full HTTP 206 Range serving, and automatic 416 non-Range fallback for
 * upstream servers that reject partial requests.
 */
public final class MediaDiskCache {
    public static final int BLOCK_SIZE = 2 * 1024 * 1024;
    private static final int STREAM_CHUNK_SIZE = 64 * 1024;
    private static final int PARALLEL_SLICE_BYTES = 2 * 1024 * 1024;
    private static final long PARALLEL_MIN_FILE_BYTES = 32L * 1024L * 1024L;
    private static final int CLOUD_LANES = 6;
    private static final int CLOUD_SLICE = 512 * 1024;
    private static final long CLOUD_SLIDING_MAX_BLOCKS = 63L;
    private static final long CLOUD_HEDGE_TIMEOUT_MS = 1_200L;
    private static final long CLOUD_HEDGE_MAX_WAIT_MS = 12_000L;

    private static final class InflightSlice {
        final long start;
        final int len;
        final Future<byte[]> future;

        InflightSlice(long start, int len, Future<byte[]> future) {
            this.start = start;
            this.len = len;
            this.future = future;
        }
    }

    private static boolean is32BitProcess() {
        try {
            String[] abis64 = android.os.Build.SUPPORTED_64_BIT_ABIS;
            if (abis64 != null) return abis64.length == 0;
        } catch (Throwable ignored) {
        }
        String arch = System.getProperty("os.arch", "");
        return arch != null && !arch.contains("64");
    }
    private static final int COLD_NETDISK_PROBE_BYTES = 64 * 1024;
    private static final long AUTO_BURST_MIN_FILE_BYTES = 15L * 1024L * 1024L * 1024L;
    private static final long CLOUD_MIN_FILE_BYTES = 16L * 1024L * 1024L;
    private static final long CLOUD_MIN_SPAN_BYTES = 1024L * 1024L;
    private static final int MAX_PENDING_BLOCKS = 8;
    private static final int MAX_SESSIONS = 64;
    private static final int MAX_REDIRECT_CACHE = 64;
    private static final long REDIRECT_CACHE_TTL_MS = 180_000L;
    private static final int NETDISK_PARALLEL_LANES = 6;
    private static volatile OkHttpClient sharedCloudParallelClient;
    private static final AtomicInteger CLOUD_THREAD_SEQ = new AtomicInteger(1);
    private static final ThreadPoolExecutor CLOUD_POOL = createCloudPool();
    private static final ThreadPoolExecutor CLOUD_HEDGE_POOL = createCloudHedgePool();

    private static ThreadPoolExecutor createCloudHedgePool() {
        ThreadPoolExecutor exec =
                new ThreadPoolExecutor(
                        2,
                        4,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(8),
                        r -> {
                            Thread t =
                                    new Thread(
                                            r,
                                            "marco-tv-cloud-hedge-"
                                                    + CLOUD_THREAD_SEQ.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.DiscardPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static ThreadPoolExecutor createCloudPool() {
        ThreadPoolExecutor exec =
                new ThreadPoolExecutor(
                        12,
                        12,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(64),
                        r -> {
                            Thread t =
                                    new Thread(
                                            r,
                                            "marco-tv-cloud-cache-"
                                                    + CLOUD_THREAD_SEQ.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.CallerRunsPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static OkHttpClient getCloudParallelClient() {
        OkHttpClient existing = sharedCloudParallelClient;
        if (existing != null) return existing;
        synchronized (MediaDiskCache.class) {
            if (sharedCloudParallelClient == null) {
                Dispatcher disp = MoviePlayer.createSafeDispatcher("kino-cloud-ok", 32, 16);
                sharedCloudParallelClient =
                        MoviePlayer.mediaHttpClient()
                                .newBuilder()
                                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                                .connectionPool(new ConnectionPool(16, 5, TimeUnit.MINUTES))
                                .dispatcher(disp)
                                .build();
            }
            return sharedCloudParallelClient;
        }
    }
    private static final java.util.concurrent.atomic.AtomicLong UPSTREAM_BYTES_TRANSFERRED =
            new java.util.concurrent.atomic.AtomicLong(0L);

    static long totalUpstreamBytes() {
        return UPSTREAM_BYTES_TRANSFERRED.get();
    }

    static void recordUpstreamBytes(int bytes) {
        if (bytes > 0) UPSTREAM_BYTES_TRANSFERRED.addAndGet(bytes);
    }
    private static final String QUARK_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 "
                    + "Safari/537.36 Channel/pckk_other_ch";
    private static final String BAIDU_DEFAULT_UA = "netdisk;P2SP;3.0.10.22";
    private static final String CHROME_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/124.0.0.0 Safari/537.36";
    private static final ConcurrentHashMap<String, CachedRedirect> REDIRECT_CACHE =
            new ConcurrentHashMap<>();
    private static volatile MediaDiskCache shared;
    private static volatile int transportModePref = 0;
    private static volatile long lastGlobalTtfbMs = 0L;
    private static volatile String lastGlobalHost = "";

    static {
        com.poixtig.kino.core.NetdiskResolveCache.setOnResignListener(
                MediaDiskCache::clearRedirectCache);
    }

    public static void clearRedirectCache() {
        REDIRECT_CACHE.clear();
    }

    public static void setTransportModePref(int prefMode) {
        transportModePref = Math.max(0, Math.min(2, prefMode));
    }

    public static final class SessionDiagSnapshot {
        public final String sid;
        public final String provider;
        public final String modeCode;
        public final long bitrateKbps;
        public final long rateBytesPerSec;
        public final String host;
        public final int sliceBytes;
        public final int lanes;
        public final long ttfbMs;
        public final int retries;
        public final int cacheHitPercent;

        SessionDiagSnapshot(
                String sid,
                String provider,
                String modeCode,
                long bitrateKbps,
                long rateBytesPerSec,
                String host,
                int sliceBytes,
                int lanes,
                long ttfbMs,
                int retries,
                int cacheHitPercent) {
            this.sid = sid;
            this.provider = provider;
            this.modeCode = modeCode;
            this.bitrateKbps = bitrateKbps;
            this.rateBytesPerSec = rateBytesPerSec;
            this.host = host;
            this.sliceBytes = sliceBytes;
            this.lanes = lanes;
            this.ttfbMs = ttfbMs;
            this.retries = retries;
            this.cacheHitPercent = cacheHitPercent;
        }
    }

    private static final class CachedRedirect {
        final String targetUrl;
        final boolean crossOrigin;
        final long expiresAtMs;

        CachedRedirect(String targetUrl, boolean crossOrigin, long expiresAtMs) {
            this.targetUrl = targetUrl;
            this.crossOrigin = crossOrigin;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static final class Session {
        final String id;
        volatile String url;
        volatile Map<String, String> headers;
        volatile String fallbackUrl;
        volatile Map<String, String> fallbackHeaders;
        volatile boolean fallbackToProxy;
        volatile boolean directVerified;
        final java.util.concurrent.atomic.AtomicInteger deliveredCloudSlices =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final String cacheKey;
        final boolean quark;
        final boolean baidu;
        final boolean uc;
        volatile boolean cancelled;
        final java.util.Set<Call> activeCalls =
                java.util.Collections.newSetFromMap(new ConcurrentHashMap<Call, Boolean>());
        volatile long knownContentLength = -1L;
        volatile com.poixtig.kino.media.KinoTransportMode.ModeController modeController;
        final com.poixtig.kino.media.KinoTransportMode.RateEstimator rateEstimator =
                new com.poixtig.kino.media.KinoTransportMode.RateEstimator(5_000L);
        volatile long lastModeEvalMs;
        volatile int lastEvalRetryCount;
        volatile String lastLoggedMode;
        volatile String lastLoggedTier;
        volatile long bitrateBps;
        final java.util.concurrent.atomic.AtomicInteger retryCount =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger cacheHits =
                new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger cacheMisses =
                new java.util.concurrent.atomic.AtomicInteger(0);

        String providerName() {
            if (quark) return "quark";
            if (uc) return "uc";
            if (baidu) return "baidu";
            return "direct";
        }

        Session(String id, String url, Map<String, String> headers, String cacheKey) {
            this.id = id;
            this.url = url;
            this.headers =
                    headers == null
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.cacheKey = cacheKey;
            boolean isQuark = matchHost(url, "quark.cn");
            boolean isBaidu = matchHost(url, "baidupcs.com") || matchHost(url, "pcs.baidu.com");
            boolean isUc = matchHost(url, "uc.cn");
            for (Map.Entry<String, String> header : this.headers.entrySet()) {
                if ("Referer".equalsIgnoreCase(header.getKey())
                        || "Origin".equalsIgnoreCase(header.getKey())) {
                    String hv = header.getValue();
                    isQuark |= matchHost(hv, "quark.cn");
                    isBaidu |= matchHost(hv, "baidupcs.com") || matchHost(hv, "pcs.baidu.com");
                    isUc |= matchHost(hv, "uc.cn");
                }
            }
            this.quark = isQuark;
            this.baidu = isBaidu;
            this.uc = isUc;
        }

        boolean isMajorNetdisk() {
            return !fallbackToProxy && (quark || baidu || uc);
        }

        static boolean matchHost(String value, String suffix) {
            if (value == null || suffix == null) return false;
            try {
                String host = new URI(value).getHost();
                if (host == null) return false;
                String lower = host.toLowerCase(Locale.ROOT);
                return lower.equals(suffix) || lower.endsWith("." + suffix);
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    public static final class RateLimitedException extends IOException {
        public RateLimitedException(String message) {
            super(message);
        }
    }

    static final class Meta {
        long contentLength = -1L;
        String contentType = "application/octet-stream";
        boolean rangeSupported = true;
        boolean cappedRanges;
    }

    private final File rootDir;
    private volatile long maxBytes;
    private final Map<String, Session> sessions =
            Collections.synchronizedMap(
                    new LinkedHashMap<String, Session>(32, 0.75f, true) {
                        @Override
                        protected boolean removeEldestEntry(Map.Entry<String, Session> eldest) {
                            return size() > MAX_SESSIONS;
                        }
                    });

    public MediaDiskCache(File rootDir, long maxBytes) {
        this.rootDir = rootDir;
        this.maxBytes = Math.max(0L, maxBytes);
        if (this.rootDir != null && !this.rootDir.exists()) {
            this.rootDir.mkdirs();
        }
    }

    public static MediaDiskCache getInstance(File cacheDir, int maxMb) {
        long cap = Math.max(0L, (long) maxMb) * 1024L * 1024L;
        MediaDiskCache existing = shared;
        if (existing != null) {
            existing.setMaxBytes(cap);
            return existing;
        }
        synchronized (MediaDiskCache.class) {
            if (shared == null) {
                shared = new MediaDiskCache(new File(cacheDir, "media-cache-v2"), cap);
                final File legacyDir = new File(cacheDir, "media-cache");
                if (legacyDir.exists()) {
                    Thread cleanup =
                            new Thread(
                                    () -> deleteRecursive(legacyDir),
                                    "kino-legacy-cache-clean");
                    cleanup.setDaemon(true);
                    cleanup.start();
                }
            } else {
                shared.setMaxBytes(cap);
            }
            return shared;
        }
    }

    static MediaDiskCache currentInstance() {
        return shared;
    }

    static String cacheKeyFor(String url) {
        if (url == null) return sha256("");
        try {
            URI u = new URI(url);
            String host = u.getHost();
            String path = u.getPath();
            if (host != null && path != null && path.length() > 12) {
                String lower = host.toLowerCase(Locale.ROOT);
                String family;
                if (lower.equals("quark.cn") || lower.endsWith(".quark.cn")) {
                    family = "quark";
                } else if (lower.equals("uc.cn") || lower.endsWith(".uc.cn")) {
                    family = "uc";
                } else if (lower.equals("baidupcs.com")
                        || lower.endsWith(".baidupcs.com")
                        || lower.equals("pcs.baidu.com")
                        || lower.endsWith(".baidu.com")) {
                    family = "baidu";
                } else {
                    family = lower;
                }
                return sha256(family + "|" + path);
            }
        } catch (Exception ignored) {
        }
        return sha256(url);
    }

    long cachedContentLength(String url) {
        if (url == null || rootDir == null) return -1L;
        File entryDir = new File(rootDir, cacheKeyFor(url));
        if (!entryDir.isDirectory()) return -1L;
        Meta meta = loadMeta(entryDir);
        return meta != null && meta.contentLength > 0 ? meta.contentLength : -1L;
    }

    int readCachedRange(String url, long position, byte[] dest, int offset, int count) {
        if (url == null || rootDir == null || position < 0 || count <= 0) return -1;
        File entryDir = new File(rootDir, cacheKeyFor(url));
        if (!entryDir.isDirectory()) return -1;
        Meta meta = loadMeta(entryDir);
        if (meta == null || meta.contentLength <= 0 || position >= meta.contentLength) return -1;
        long blockIndex = position / (long) BLOCK_SIZE;
        try {
            byte[] block = readCachedBlock(entryDir, blockIndex, meta.contentLength);
            if (block == null) return -1;
            int blockOffset = (int) (position - blockIndex * (long) BLOCK_SIZE);
            if (blockOffset < 0 || blockOffset >= block.length) return -1;
            int n = Math.min(count, block.length - blockOffset);
            System.arraycopy(block, blockOffset, dest, offset, n);
            return n;
        } catch (IOException ignored) {
            return -1;
        }
    }

    public void setMaxBytes(long bytes) {
        this.maxBytes = Math.max(0L, bytes);
    }

    public long getMaxBytes() {
        return maxBytes;
    }

    public static boolean isCacheableDirectUrl(String url, String declaredMime) {
        if (url == null || !Cms.isHttp(url)) return false;
        if (HlsStreamProxy.looksLikeHls(url, declaredMime)) return false;
        if (declaredMime != null && declaredMime.toLowerCase(Locale.ROOT).contains("dash")) {
            return false;
        }
        try {
            URI u = new URI(url);
            if (ProxyAddress.isLoopbackHost(u.getHost())) return false;
        } catch (Exception ignored) {
            return false;
        }
        String lower = url.split("[?#]", 2)[0].toLowerCase(Locale.ROOT);
        if (lower.contains("/proxy/play") || lower.contains("/proxy/")) {
            return false;
        }
        if (lower.endsWith(".mpd") || lower.endsWith(".m3u8") || lower.endsWith(".m3u")) {
            return false;
        }
        return true;
    }

    public String register(String url, Map<String, String> headers) {
        return register(url, headers, null, null);
    }

    public String register(
            String url,
            Map<String, String> headers,
            String fallbackUrl,
            Map<String, String> fallbackHeaders) {
        LocalProxy.diskCacheRouteHandler =
                (path, method, queryParams, reqHeaders, out) ->
                        MediaDiskCache.handleRoute(path, method, reqHeaders, out);
        String sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String key = cacheKeyFor(url);
        Session session = new Session(sid, url, headers, key);
        if (fallbackUrl != null && !fallbackUrl.trim().isEmpty()) {
            session.fallbackUrl = fallbackUrl.trim();
            session.fallbackHeaders =
                    fallbackHeaders == null
                            ? Collections.emptyMap()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(fallbackHeaders));
        }
        sessions.put(sid, session);
        String tok = ProxyAddress.token;
        StringBuilder sb = new StringBuilder(ProxyAddress.base()).append("/kcache/").append(sid);
        if (tok != null && !tok.isEmpty()) {
            sb.append("?_mm_token=").append(tok);
        }
        return sb.toString();
    }

    Session getSession(String sid) {
        return sid == null ? null : sessions.get(sid);
    }

    public static String extractSid(String kcacheUrl) {
        if (kcacheUrl == null) return null;
        int idx = kcacheUrl.indexOf("/kcache/");
        if (idx < 0) return null;
        String sid = kcacheUrl.substring(idx + "/kcache/".length());
        int q = sid.indexOf('?');
        if (q >= 0) sid = sid.substring(0, q);
        int slash = sid.indexOf('/');
        if (slash >= 0) sid = sid.substring(0, slash);
        return sid.isEmpty() ? null : sid;
    }

    void cancelSessionByUrl(String kcacheUrl) {
        String sid = extractSid(kcacheUrl);
        if (sid == null) return;
        Session s = sessions.remove(sid);
        if (s != null) {
            s.cancelled = true;
            for (Call c : s.activeCalls) {
                try {
                    c.cancel();
                } catch (Throwable ignored) {
                }
            }
            s.activeCalls.clear();
        }
    }

    public void configureBitrate(String kcacheUrl, long bitrateBps) {
        if (bitrateBps <= 0L) return;
        String sid = extractSid(kcacheUrl);
        if (sid == null) return;
        Session s = sessions.get(sid);
        if (s != null) {
            s.bitrateBps = bitrateBps;
            s.modeController =
                    new com.poixtig.kino.media.KinoTransportMode.ModeController(
                            bitrateBps, transportModePref);
        }
    }

    public SessionDiagSnapshot snapshotSessionDiag(String sid) {
        if (sid == null) return null;
        Session s = getSession(sid);
        if (s == null) return null;
        com.poixtig.kino.media.KinoTransportMode.TransportMode mode =
                s.modeController != null
                        ? s.modeController.currentMode()
                        : com.poixtig.kino.media.KinoTransportMode.TransportMode.STEADY;
        long nowMs = android.os.SystemClock.elapsedRealtime();
        s.rateEstimator.sample(nowMs, totalUpstreamBytes());
        long rateBps = s.rateEstimator.bytesPerSec(nowMs);
        int hits = s.cacheHits.get();
        int misses = s.cacheMisses.get();
        int totalOps = hits + misses;
        int hitPct = totalOps > 0 ? (int) ((hits * 100L) / totalOps) : 0;
        String host = lastGlobalHost;
        if (host == null || host.isEmpty()) {
            try {
                host = java.net.URI.create(s.url).getHost();
            } catch (Throwable ignored) {
                host = "";
            }
        }
        boolean abi32 = is32BitProcess();
        int effSlice =
                com.poixtig.kino.media.KinoTransportMode.resolveEffectiveSliceBytes(
                        mode, s.knownContentLength, s.bitrateBps);
        int effLanes =
                com.poixtig.kino.media.KinoTransportMode.resolveEffectiveLanes(
                        mode, s.knownContentLength, s.bitrateBps, abi32);
        return new SessionDiagSnapshot(
                s.id,
                s.providerName(),
                mode.getCode(),
                s.bitrateBps > 0L ? (s.bitrateBps / 1000L) : 0L,
                rateBps,
                host == null ? "" : host,
                effSlice,
                effLanes,
                lastGlobalTtfbMs,
                s.retryCount.get(),
                hitPct);
    }

    public com.poixtig.kino.media.KinoTransportMode.TransportMode currentTransportMode(String sid) {
        Session s = getSession(sid);
        if (s == null || s.modeController == null) {
            return com.poixtig.kino.media.KinoTransportMode.TransportMode.STEADY;
        }
        return s.modeController.currentMode();
    }

    public long sessionContentLength(String sid) {
        Session s = getSession(sid);
        if (s == null) return -1L;
        if (s.knownContentLength > 0L) return s.knownContentLength;
        if (rootDir == null) return -1L;
        Meta m = loadMeta(new File(rootDir, s.cacheKey));
        return m != null && m.contentLength > 0L ? m.contentLength : -1L;
    }

    /**
     * Single-connection sequential disk prefetcher used by NetdiskAheadPrefetcher (P1-1).
     * Skips already-cached 2 MiB blocks, writes missing full blocks to disk without holding heap,
     * and throws RateLimitedException on HTTP 429/503 without degrading main playback lanes.
     */
    public void prefetchRange(String sid, long fromByte, long toByteInclusive, int sliceBytes)
            throws IOException {
        if (maxBytes <= 0L || rootDir == null) return;
        Session session = getSession(sid);
        if (session == null || session.cancelled || session.fallbackToProxy) return;
        File entryDir = new File(rootDir, session.cacheKey);
        Meta meta = loadMeta(entryDir);
        if (meta == null || meta.contentLength <= 0L || !meta.rangeSupported) return;
        long total = meta.contentLength;
        long startBlock = Math.max(0L, fromByte / (long) BLOCK_SIZE);
        long endBlock = Math.min((total - 1L) / (long) BLOCK_SIZE, toByteInclusive / (long) BLOCK_SIZE);
        int step = Math.max(256 * 1024, Math.min(BLOCK_SIZE, sliceBytes));
        int fetchedBlocks = 0;
        for (long b = startBlock; b <= endBlock && fetchedBlocks < 4; b++) {
            if (session.cancelled || Thread.currentThread().isInterrupted()) return;
            if (hasCachedBlock(entryDir, b)) continue;
            long blockStart = b * (long) BLOCK_SIZE;
            int blockLen = (int) Math.min((long) BLOCK_SIZE, total - blockStart);
            if (blockLen <= 0) break;
            byte[] blockData = new byte[blockLen];
            int filled = 0;
            while (filled < blockLen) {
                if (session.cancelled || Thread.currentThread().isInterrupted()) return;
                int want = Math.min(step, blockLen - filled);
                long reqStart = blockStart + filled;
                long reqEnd = reqStart + want - 1L;
                try (UpstreamCall up =
                        openUpstreamCallWithClient(
                                getCloudParallelClient(),
                                session.url,
                                session.headers,
                                "bytes=" + reqStart + "-" + reqEnd)) {
                    up.bindSession(session);
                    int code = up.response.code();
                    if (code == 429 || code == 503) {
                        throw new RateLimitedException("Prefetch HTTP " + code);
                    }
                    if (code != 206 || up.response.body() == null) {
                        return;
                    }
                    InputStream in = up.response.body().byteStream();
                    int got = 0;
                    while (got < want) {
                        if (session.cancelled || Thread.currentThread().isInterrupted()) return;
                        int n = in.read(blockData, filled + got, want - got);
                        if (n <= 0) return;
                        recordUpstreamBytes(n);
                        got += n;
                    }
                    filled += got;
                }
            }
            if (filled == blockLen) {
                enqueueBlockWrite(entryDir, b, blockData);
                fetchedBlocks++;
            }
        }
    }

    static boolean handleRoute(
            String path, String method, Map<String, String> requestHeaders, OutputStream out)
            throws IOException {
        MediaDiskCache cache = currentInstance();
        if (cache == null) {
            LocalProxy.simple(out, 404, "Disk cache unavailable");
            return false;
        }
        return cache.handle(path, method, requestHeaders, out);
    }

    boolean handle(String path, String method, Map<String, String> requestHeaders, OutputStream out)
            throws IOException {
        if (path == null || !path.startsWith("/kcache/")) {
            LocalProxy.simple(out, 404, "Not found");
            return false;
        }
        String sid = path.substring("/kcache/".length());
        int slash = sid.indexOf('/');
        if (slash >= 0) sid = sid.substring(0, slash);
        Session session = getSession(sid);
        if (session == null) {
            LocalProxy.simple(out, 404, "Cache session expired");
            return false;
        }
        String rangeHeader = requestHeaders != null ? requestHeaders.get("range") : null;
        return serveSession(session, method, rangeHeader, out);
    }

    boolean serveSession(Session session, String method, String rangeHeader, OutputStream out)
            throws IOException {
        File entryDir = new File(rootDir, session.cacheKey);
        if (!entryDir.exists()) entryDir.mkdirs();

        Meta meta = loadMeta(entryDir);
        if (meta == null) {
            return serveCold(session, entryDir, method, rangeHeader, out);
        }
        return serveWithMeta(session, entryDir, method, rangeHeader, out, meta, null, -1);
    }

    private boolean serveWithMeta(
            Session session,
            File entryDir,
            String method,
            String rangeHeader,
            OutputStream out,
            Meta meta,
            UpstreamCall initial,
            long initialEnd)
            throws IOException {
        touchMeta(entryDir);

        if (meta == null || meta.contentLength <= 0 || !meta.rangeSupported) {
            return passthroughStream(session, method, rangeHeader, out);
        }

        long total = meta.contentLength;
        session.knownContentLength = total;
        long start = 0L;
        long end = total - 1L;
        boolean isPartial = false;
        if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
            long[] parsed = parseRangeHeader(rangeHeader, total);
            if (parsed == null) {
                String resp =
                        "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                + "Content-Range: bytes */"
                                + total
                                + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return false;
            }
            start = parsed[0];
            end = parsed[1];
            isPartial = true;
        }

        long length = (end - start) + 1L;
        StringBuilder head =
                new StringBuilder("HTTP/1.1 ")
                        .append(isPartial ? "206 Partial Content" : "200 OK")
                        .append("\r\nConnection: close\r\nAccept-Ranges: bytes\r\nContent-Type: ")
                        .append(
                                LocalProxy.safe(meta.contentType)
                                        ? meta.contentType
                                        : "application/octet-stream")
                        .append("\r\nContent-Length: ")
                        .append(length)
                        .append("\r\n");
        if (isPartial) {
            head.append("Content-Range: bytes ")
                    .append(start)
                    .append('-')
                    .append(end)
                    .append('/')
                    .append(total)
                    .append("\r\n");
        }
        head.append("\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if ("HEAD".equals(method)) {
            out.flush();
            return false;
        }

        long pos = start;
        if (initial != null) {
            // The metadata and the first bytes belong to the same validated 206 response.
            // Feed the player as bytes arrive; the normal block writer keeps completed blocks.
            pos =
                    pumpUpstreamAndCacheBlocks(
                            entryDir,
                            meta,
                            initial.response.body().byteStream(),
                            0,
                            start,
                            end,
                            initialEnd / BLOCK_SIZE,
                            initialEnd,
                            out);
            initial.close();
            if (pos <= start) throw new IOException("Empty initial media range");
        }
        while (pos <= end) {
            long blockIndex = pos / BLOCK_SIZE;
            int offsetInBlock = (int) (pos % BLOCK_SIZE);
            byte[] cached = readCachedBlock(entryDir, blockIndex, total);
            if (cached != null) {
                session.cacheHits.incrementAndGet();
                if (offsetInBlock >= cached.length) break;
                int available = cached.length - offsetInBlock;
                int toWrite = (int) Math.min((long) available, (end - pos) + 1L);
                out.write(cached, offsetInBlock, toWrite);
                pos += toWrite;
                if (pos > end) {
                    out.flush();
                }
                continue;
            }
            session.cacheMisses.incrementAndGet();
            // Bound filesystem lookups before the first byte; use a 128 MiB sliding span for
            // major netdisks to eliminate the every-16-MiB batch-drain stall on 100+ Mbps Remuxes.
            long maxSpanBlocks =
                    (session.isMajorNetdisk() && !meta.cappedRanges)
                            ? CLOUD_SLIDING_MAX_BLOCKS
                            : 7L;
            long endBlock = Math.min(end / (long) BLOCK_SIZE, blockIndex + maxSpanBlocks);
            long lastMissBlock = blockIndex;
            while (lastMissBlock + 1L <= endBlock
                    && !hasCachedBlock(entryDir, lastMissBlock + 1L)) {
                lastMissBlock++;
            }
            long advancedTo =
                    streamContiguousMiss(
                            session, entryDir, meta, pos, end, blockIndex, lastMissBlock, out);
            if (advancedTo <= pos) {
                break;
            }
            pos = advancedTo;
        }
        out.flush();
        scheduleTrimAsync();
        return false;
    }

    private final ConcurrentHashMap<String, byte[]> pendingBlocks = new ConcurrentHashMap<>();
    private final Semaphore pendingWritePermits = new Semaphore(MAX_PENDING_BLOCKS);
    private final ThreadPoolExecutor diskWriteExecutor = createDiskWriteExecutor();

    private static ThreadPoolExecutor createDiskWriteExecutor() {
        ThreadPoolExecutor exec =
                new ThreadPoolExecutor(
                        1,
                        1,
                        30L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<Runnable>(MAX_PENDING_BLOCKS * 2),
                        r -> {
                            Thread t = new Thread(r, "kino-tv-cache-writer");
                            t.setDaemon(true);
                            return t;
                        },
                        new ThreadPoolExecutor.AbortPolicy());
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }
    private void scheduleTrimAsync() {
        String key = rootDir != null ? rootDir.getAbsolutePath() : "media-disk-cache";
        com.poixtig.kino.core.KinoDiskCachePolicy.scheduleTrim(key, this::trimIfNeeded);
    }

    private static String pendingBlockKey(File entryDir, long blockIndex) {
        return entryDir.getName() + ":" + blockIndex;
    }

    private boolean hasCachedBlock(File entryDir, long blockIndex) {
        if (pendingBlocks.containsKey(pendingBlockKey(entryDir, blockIndex))) {
            return true;
        }
        File blockFile = new File(entryDir, "b_" + blockIndex + ".bin");
        return blockFile.isFile() && blockFile.length() > 0;
    }

    private byte[] readCachedBlock(File entryDir, long blockIndex, long total) throws IOException {
        long expected = Math.min((long) BLOCK_SIZE, total - blockIndex * (long) BLOCK_SIZE);
        byte[] pending = pendingBlocks.get(pendingBlockKey(entryDir, blockIndex));
        if (pending != null && pending.length == expected) {
            return pending;
        }
        File blockFile = new File(entryDir, "b_" + blockIndex + ".bin");
        if (expected > 0 && blockFile.length() == expected) {
            try {
                byte[] bytes = readFile(blockFile);
                return bytes.length == expected ? bytes : null;
            } catch (java.io.FileNotFoundException evicted) {
                return null;
            }
        }
        return null;
    }

    private void enqueueBlockWrite(final File entryDir, final long blockIndex, final byte[] data) {
        if (maxBytes <= 0 || data == null || data.length == 0) return;
        final String key = pendingBlockKey(entryDir, blockIndex);
        if (pendingBlocks.containsKey(key)) {
            return;
        }
        // Best-effort non-blocking disk cache enqueue: never stall video delivery waiting for slow TV flash.
        if (!pendingWritePermits.tryAcquire()) {
            return;
        }
        if (pendingBlocks.putIfAbsent(key, data) != null) {
            pendingWritePermits.release();
            return;
        }
        final File target = new File(entryDir, "b_" + blockIndex + ".bin");
        try {
            diskWriteExecutor.execute(
                    () -> {
                        try {
                            writeAtomically(target, data);
                            touchMeta(entryDir);
                            if ((blockIndex & 15L) == 0L) scheduleTrimAsync();
                        } catch (Throwable ignored) {
                        } finally {
                            pendingBlocks.remove(key, data);
                            pendingWritePermits.release();
                        }
                    });
        } catch (Throwable rejected) {
            pendingBlocks.remove(key, data);
            pendingWritePermits.release();
        }
    }

    private long streamContiguousMiss(
            Session session,
            File entryDir,
            Meta meta,
            long startPos,
            long endPos,
            long firstMissBlock,
            long lastMissBlock,
            OutputStream out)
            throws IOException {
        long missStart = meta.cappedRanges ? startPos : firstMissBlock * (long) BLOCK_SIZE;
        long fullAlignEnd =
                Math.min(meta.contentLength - 1L, (lastMissBlock + 1L) * (long) BLOCK_SIZE - 1L);
        if (missStart > fullAlignEnd) return startPos;
        long windowEnd = Math.min(fullAlignEnd, endPos);
        boolean isTailMetadataProbe =
                meta.contentLength > 16L * 1024L * 1024L
                        && missStart >= meta.contentLength - 8L * 1024L * 1024L;
        if (session.isMajorNetdisk()
                && !meta.cappedRanges
                && !isTailMetadataProbe
                && meta.rangeSupported
                && meta.contentLength >= CLOUD_MIN_FILE_BYTES
                && (windowEnd - startPos + 1L) >= CLOUD_MIN_SPAN_BYTES) {
            return streamCloudParallelMiss(
                    session, entryDir, meta, startPos, endPos, windowEnd, lastMissBlock, out);
        }
        boolean tryParallel =
                !session.fallbackToProxy
                        && !meta.cappedRanges
                        && !isTailMetadataProbe
                        && meta.rangeSupported
                        && meta.contentLength >= PARALLEL_MIN_FILE_BYTES
                        && (windowEnd - missStart + 1L) >= 2L * (long) PARALLEL_SLICE_BYTES;
        long alignEnd =
                tryParallel
                        ? Math.min(fullAlignEnd, missStart + (long) PARALLEL_SLICE_BYTES - 1L)
                        : fullAlignEnd;
        int parallelSlice = 0;
        String rangeSpec =
                alignEnd == meta.contentLength - 1L
                        ? ("bytes=" + missStart + "-")
                        : ("bytes=" + missStart + "-" + alignEnd);

        try (UpstreamCall up = openUpstreamCall(session, rangeSpec)) {
            int code = up.response.code();
            if (code == 416) {
                up.close();
                return streamMissWithoutRange(
                        session, entryDir, meta, startPos, endPos, missStart, fullAlignEnd, out);
            }
            if (code != 206 && code != 200) {
                throw new IOException("Upstream block HTTP " + code);
            }
            ResponseBody body = up.response.body();
            if (body == null) throw new IOException("Upstream empty body");
            if (code == 206) {
                long[] cr = LocalProxy.parseContentRange(up.response.header("Content-Range"));
                if (cr != null && cr[0] != missStart) {
                    throw new IOException(
                            "Upstream Content-Range mismatch: expected "
                                    + missStart
                                    + " got "
                                    + cr[0]);
                }
                if (cr != null && cr[1] < alignEnd) {
                    if (cr[1] < cr[0]) throw new IOException("Invalid upstream range");
                    meta.cappedRanges = true;
                    if (cr[1] < startPos) {
                        // The origin capped this aligned response before the requested offset.
                        // Retry once at the exact client position; a matching range now covers it.
                        up.close();
                        return streamContiguousMiss(
                                session,
                                entryDir,
                                meta,
                                startPos,
                                endPos,
                                firstMissBlock,
                                lastMissBlock,
                                out);
                    }
                    alignEnd = cr[1];
                }
                if (cr != null && cr[2] == meta.contentLength) {
                    long size = cr[1] - cr[0] + 1;
                    if (!session.fallbackToProxy
                            && (tryParallel || meta.cappedRanges || session.isMajorNetdisk())
                            && QuarkRangeReadAhead.suitableSlice(cr[2], size)) {
                        parallelSlice = (int) size;
                    }
                }
            } else {
                if (missStart > 2L * 1024L * 1024L) {
                    throw new IOException("Upstream ignored Range for offset " + missStart);
                }
                skipExact(body.byteStream(), missStart);
            }
            long pos =
                    pumpUpstreamAndCacheBlocks(
                            entryDir,
                            meta,
                            body.byteStream(),
                            missStart,
                            startPos,
                            endPos,
                            lastMissBlock,
                            alignEnd,
                            out);
            if (parallelSlice == 0 || pos != alignEnd + 1 || pos > windowEnd) return pos;
            String etag = up.response.header("ETag");
            up.close();
            com.poixtig.kino.media.NetdiskRangeReadAhead.LaneTier cacheTier =
                    com.poixtig.kino.media.NetdiskRangeReadAhead.resolveTier(meta.contentLength);
            if (!cacheTier.getName().equals(session.lastLoggedTier)) {
                session.lastLoggedTier = cacheTier.getName();
                AppLog.i(
                        "RateTier",
                        "kcache tier="
                                + cacheTier.getName()
                                + " size="
                                + com.poixtig.kino.media.NetdiskRangeReadAhead.formatBytesGiB(
                                        meta.contentLength)
                                + " lanes="
                                + cacheTier.getLanes()
                                + " window="
                                + (cacheTier.getMaxInFlightBytes() / (1024L * 1024L))
                                + "MiB");
            }
            try (QuarkRangeReadAhead ahead =
                    new QuarkRangeReadAhead(
                            pos,
                            windowEnd + 1,
                            parallelSlice,
                            cacheTier.getLanes(),
                            cacheTier.getMaxInFlightBytes(),
                            (offset, count) ->
                                    readQuarkRange(
                                            session, meta.contentLength, etag, offset, count))) {
                while (pos <= windowEnd) {
                    byte[] bytes = ahead.take(pos);
                    if (bytes == null)
                        break; // Retry the exact unread position via the normal cache loop.
                    pos =
                            pumpUpstreamAndCacheBlocks(
                                    entryDir,
                                    meta,
                                    new ByteArrayInputStream(bytes),
                                    pos,
                                    pos,
                                    endPos,
                                    lastMissBlock,
                                    pos + bytes.length - 1,
                                    out);
                }
            }
            return pos;
        }
    }

    private long streamCloudParallelMiss(
            Session session,
            File entryDir,
            Meta meta,
            long startPos,
            long endPos,
            long windowEnd,
            long lastMissBlock,
            OutputStream out)
            throws IOException {
        if (session.modeController == null
                && transportModePref == com.poixtig.kino.media.KinoTransportMode.PREF_AUTO
                && session.isMajorNetdisk()
                && meta.contentLength >= AUTO_BURST_MIN_FILE_BYTES) {
            session.modeController =
                    new com.poixtig.kino.media.KinoTransportMode.ModeController(
                            48_000_000L, transportModePref);
        }
        com.poixtig.kino.media.KinoTransportMode.TransportMode activeMode =
                session.modeController != null
                        ? session.modeController.currentMode()
                        : com.poixtig.kino.media.KinoTransportMode.TransportMode.STEADY;
        final boolean abi32 = is32BitProcess();
        int initLanes =
                com.poixtig.kino.media.KinoTransportMode.resolveEffectiveLanes(
                        activeMode, meta.contentLength, session.bitrateBps, abi32);
        int initSlice =
                com.poixtig.kino.media.KinoTransportMode.resolveEffectiveSliceBytes(
                        activeMode, meta.contentLength, session.bitrateBps);
        if (!activeMode.getCode().equals(session.lastLoggedMode)) {
            session.lastLoggedMode = activeMode.getCode();
            AppLog.i(
                    "RateTier",
                    "kcache mode="
                            + activeMode.getCode()
                            + " lanes="
                            + initLanes
                            + " slice="
                            + initSlice
                            + " window="
                            + ((long) initLanes * (long) initSlice)
                            + " size="
                            + com.poixtig.kino.media.NetdiskRangeReadAhead.formatBytesGiB(
                                    meta.contentLength));
        }
        ArrayDeque<InflightSlice> inflight = new ArrayDeque<>();
        long nextLaunch = startPos;
        long pos = startPos;
        try {
            while (pos <= windowEnd) {
                RequestScope.checkCurrent();
                if (session.cancelled) {
                    throw new java.io.InterruptedIOException("kcache session cancelled");
                }
                if (session.modeController != null) {
                    com.poixtig.kino.media.KinoTransportMode.TransportMode synced =
                            session.modeController.currentMode();
                    if (synced != activeMode) {
                        activeMode = synced;
                        session.lastLoggedMode = activeMode.getCode();
                    }
                }
                long nowMs = android.os.SystemClock.elapsedRealtime();
                session.rateEstimator.sample(nowMs, totalUpstreamBytes());
                if (session.modeController != null && nowMs - session.lastModeEvalMs >= 5_000L) {
                    session.lastModeEvalMs = nowMs;
                    long rateBps = session.rateEstimator.bytesPerSec(nowMs);
                    int curRetries = session.retryCount.get();
                    int recentRetries = Math.max(0, curRetries - session.lastEvalRetryCount);
                    session.lastEvalRetryCount = curRetries;
                    com.poixtig.kino.media.KinoTransportMode.TransportMode nextMode =
                            session.modeController.evaluate(nowMs, rateBps, recentRetries);
                    if (nextMode != activeMode) {
                        String prevCode = activeMode.getCode();
                        activeMode = nextMode;
                        session.lastLoggedMode = activeMode.getCode();
                        AppLog.i(
                                "PlaybackRoute",
                                "modeSwitch sid="
                                        + session.id
                                        + " "
                                        + prevCode
                                        + "->"
                                        + activeMode.getCode()
                                        + " lanes="
                                        + com.poixtig.kino.media.KinoTransportMode
                                                .resolveEffectiveLanes(
                                                        activeMode,
                                                        meta.contentLength,
                                                        session.bitrateBps,
                                                        abi32)
                                        + " slice="
                                        + (com.poixtig.kino.media.KinoTransportMode
                                                        .resolveEffectiveSliceBytes(
                                                                activeMode,
                                                                meta.contentLength,
                                                                session.bitrateBps)
                                                / 1024)
                                        + "K rate="
                                        + (rateBps / 1024L)
                                        + "KBps retries="
                                        + recentRetries
                                        + " reason="
                                        + session.modeController.lastSwitchReason());
                        if (activeMode
                                == com.poixtig.kino.media.KinoTransportMode.TransportMode.RESCUE) {
                            com.poixtig.kino.media.KinoPlaybackStageTracker.setStage(
                                    "当前网盘线路较慢，已自动切入稳健预载模式…");
                        }
                    }
                }
                int fullLanes =
                        com.poixtig.kino.media.KinoTransportMode.resolveEffectiveLanes(
                                activeMode, meta.contentLength, session.bitrateBps, abi32);
                int deliveredSoFar = session.deliveredCloudSlices.get();
                int targetLanes =
                        deliveredSoFar == 0
                                ? Math.min(fullLanes, 2)
                                : (deliveredSoFar == 1 ? Math.min(fullLanes, 6) : fullLanes);
                int targetSlice =
                        com.poixtig.kino.media.KinoTransportMode.resolveEffectiveSliceBytes(
                                activeMode, meta.contentLength, session.bitrateBps);
                while (inflight.size() < targetLanes && nextLaunch <= windowEnd) {
                    final long sliceStart = nextLaunch;
                    final int sliceLen =
                            (int) Math.min((long) targetSlice, windowEnd - sliceStart + 1L);
                    nextLaunch += sliceLen;
                    Future<byte[]> fut =
                            CLOUD_POOL.submit(
                                    () ->
                                            readCloudSliceWithRetry(
                                                    session,
                                                    meta.contentLength,
                                                    sliceStart,
                                                    sliceLen));
                    inflight.addLast(new InflightSlice(sliceStart, sliceLen, fut));
                }
                InflightSlice head = inflight.pollFirst();
                if (head == null) break;
                byte[] bytes = awaitCloudSliceWithHedge(session, meta.contentLength, head);
                if (bytes == null || bytes.length == 0) {
                    // Cancel remaining parallel slices and fall back to a single-lane Range
                    // request from the exact failed offset so seeks never suffer silent EOF.
                    while (!inflight.isEmpty()) {
                        InflightSlice rem = inflight.pollFirst();
                        if (rem != null) rem.future.cancel(true);
                    }
                    long fallbackEnd = Math.min(windowEnd, endPos);
                    String fallbackRange =
                            fallbackEnd >= meta.contentLength - 1L
                                    ? ("bytes=" + pos + "-")
                                    : ("bytes=" + pos + "-" + fallbackEnd);
                    for (int fbTry = 0; fbTry < 2; fbTry++) {
                        try (UpstreamCall up = openUpstreamCall(session, fallbackRange)) {
                            int fbCode = up.response.code();
                            if (fbCode >= 400
                                    && fbCode != 416
                                    && !session.directVerified
                                    && session.fallbackUrl != null) {
                                AppLog.w(
                                        "PlaybackRoute",
                                        "kcache warm direct HTTP "
                                                + fbCode
                                                + "; falling back to proxy URL");
                                session.url = session.fallbackUrl;
                                session.headers =
                                        session.fallbackHeaders != null
                                                ? session.fallbackHeaders
                                                : Collections.emptyMap();
                                session.fallbackToProxy = true;
                                session.fallbackUrl = null;
                                session.fallbackHeaders = null;
                                continue;
                            }
                            ResponseBody fbBody = up.response.body();
                            if ((fbCode == 206 || fbCode == 200) && fbBody != null) {
                                session.directVerified = true;
                                session.fallbackUrl = null;
                                session.fallbackHeaders = null;
                            long fbAlignEnd = fallbackEnd;
                            if (fbCode == 206) {
                                long[] fbCr = LocalProxy.parseContentRange(up.response.header("Content-Range"));
                                if (fbCr != null && fbCr[0] == pos && fbCr[1] >= pos) {
                                    fbAlignEnd = Math.min(fallbackEnd, fbCr[1]);
                                }
                            } else if (pos > 0L) {
                                skipExact(fbBody.byteStream(), pos);
                            }
                            pos =
                                    pumpUpstreamAndCacheBlocks(
                                            entryDir,
                                            meta,
                                            fbBody.byteStream(),
                                            pos,
                                            pos,
                                            endPos,
                                            lastMissBlock,
                                            fbAlignEnd,
                                            out);
                            } else {
                                throw new IOException("Cloud slice fallback HTTP " + fbCode + " at " + pos);
                            }
                            break;
                        }
                    }
                    break;
                }
                if ((pos % (long) BLOCK_SIZE) == 0L
                        && (bytes.length == BLOCK_SIZE
                                || pos + (long) bytes.length == meta.contentLength)
                        && pos + (long) bytes.length - 1L <= endPos) {
                    out.write(bytes, 0, bytes.length);
                    enqueueBlockWrite(entryDir, pos / (long) BLOCK_SIZE, bytes);
                    pos += bytes.length;
                } else {
                    pos =
                            pumpUpstreamAndCacheBlocks(
                                    entryDir,
                                    meta,
                                    new ByteArrayInputStream(bytes),
                                    pos,
                                    pos,
                                    endPos,
                                    lastMissBlock,
                                    pos + bytes.length - 1L,
                                    out);
                }
                session.deliveredCloudSlices.incrementAndGet();
            }
            return pos;
        } finally {
            while (!inflight.isEmpty()) {
                InflightSlice f = inflight.pollFirst();
                if (f != null) f.future.cancel(true);
            }
        }
    }

    private static byte[] awaitCloudSliceWithHedge(
            Session session, long total, InflightSlice head) throws IOException {
        if (session.fallbackToProxy) {
            try {
                return head.future.get();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("Interrupted waiting for cloud slice");
            } catch (java.util.concurrent.ExecutionException ee) {
                return null;
            }
        }
        try {
            return head.future.get(CLOUD_HEDGE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new java.io.InterruptedIOException("Interrupted waiting for cloud slice");
        } catch (java.util.concurrent.ExecutionException ee) {
            return null;
        } catch (java.util.concurrent.TimeoutException te) {
            if (session.cancelled) {
                head.future.cancel(true);
                throw new java.io.InterruptedIOException("kcache session cancelled");
            }
            Future<byte[]> hedge =
                    CLOUD_HEDGE_POOL.submit(
                            () -> {
                                try {
                                    byte[] d = readCloudSlice(session, total, head.start, head.len);
                                    return (d != null && d.length == head.len) ? d : null;
                                } catch (IOException ignored) {
                                    return null;
                                }
                            });
            long deadline =
                    android.os.SystemClock.elapsedRealtime() + CLOUD_HEDGE_MAX_WAIT_MS;
            boolean primaryDone = false;
            boolean hedgeDone = false;
            try {
                while (!session.cancelled
                        && android.os.SystemClock.elapsedRealtime() < deadline) {
                    if (!primaryDone && head.future.isDone()) {
                        primaryDone = true;
                        byte[] res = safeGetDone(head.future);
                        if (res != null && res.length > 0) {
                            hedge.cancel(true);
                            return res;
                        }
                    }
                    if (!hedgeDone && hedge.isDone()) {
                        hedgeDone = true;
                        byte[] res = safeGetDone(hedge);
                        if (res != null && res.length > 0) {
                            head.future.cancel(true);
                            return res;
                        }
                    }
                    if (primaryDone && hedgeDone) {
                        return null;
                    }
                    try {
                        Thread.sleep(40L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException(
                                "Interrupted waiting for hedged cloud slice");
                    }
                }
                head.future.cancel(true);
                hedge.cancel(true);
                return null;
            } finally {
                if (!head.future.isDone()) head.future.cancel(true);
                if (!hedge.isDone()) hedge.cancel(true);
            }
        }
    }

    private static byte[] safeGetDone(Future<byte[]> f) {
        try {
            return f.get();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readCloudSliceWithRetry(
            Session session, long total, long start, int count) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (session.cancelled || Thread.currentThread().isInterrupted()) return null;
            try {
                byte[] data = readCloudSlice(session, total, start, count);
                if (data != null && data.length == count) return data;
            } catch (IOException ignored) {
            }
            if (attempt == 0) {
                session.retryCount.incrementAndGet();
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        }
        return null;
    }

    private static byte[] readCloudSlice(
            Session session, long total, long start, int count) throws IOException {
        long end = start + count - 1L;
        try (UpstreamCall up =
                openUpstreamCallWithClient(
                        getCloudParallelClient(),
                        session.url,
                        session.headers,
                        "bytes=" + start + "-" + end)) {
            up.bindSession(session);
            Response response = up.response;
            int statusCode = response.code();
            if (statusCode == 429 || statusCode == 503) {
                throw new IOException("Upstream rate limited HTTP " + statusCode);
            }
            long[] cr = LocalProxy.parseContentRange(response.header("Content-Range"));
            if (statusCode != 206
                    || cr == null
                    || cr[0] != start
                    || cr[1] < start
                    || cr[1] > end
                    || cr[2] != total
                    || response.body() == null) {
                return null;
            }
            int actualCount = (int) (cr[1] - start + 1L);
            if (actualCount <= 0 || actualCount > count) {
                return null;
            }
            if (!session.directVerified) {
                session.directVerified = true;
                session.fallbackUrl = null;
                session.fallbackHeaders = null;
            }
            byte[] bytes = new byte[actualCount];
            InputStream in = response.body().byteStream();
            int read = 0;
            while (read < actualCount && !session.cancelled && !Thread.currentThread().isInterrupted()) {
                int n = in.read(bytes, read, actualCount - read);
                if (n <= 0) return null;
                recordUpstreamBytes(n);
                read += n;
            }
            return read == actualCount ? bytes : null;
        }
    }

    private static byte[] readQuarkRange(
            Session session, long total, String etag, long start, int count) throws IOException {
        long end = start + count - 1;
        try (UpstreamCall up =
                openUpstreamCall(session, "bytes=" + start + "-" + end)) {
            Response response = up.response;
            int statusCode = response.code();
            if (statusCode == 429 || statusCode == 503) {
                throw new IOException("Upstream rate limited HTTP " + statusCode);
            }
            long[] cr = LocalProxy.parseContentRange(response.header("Content-Range"));
            if (statusCode != 206
                    || cr == null
                    || cr[0] != start
                    || cr[1] != end
                    || cr[2] != total
                    || (etag != null && !etag.equals(response.header("ETag")))
                    || response.body() == null) return null;
            byte[] bytes = new byte[count];
            InputStream in = response.body().byteStream();
            int read = 0;
            while (read < count && !Thread.currentThread().isInterrupted()) {
                int n = in.read(bytes, read, count - read);
                if (n <= 0) return null;
                recordUpstreamBytes(n);
                read += n;
            }
            return read == count ? bytes : null;
        }
    }

    private long streamMissWithoutRange(
            Session session,
            File entryDir,
            Meta meta,
            long startPos,
            long endPos,
            long missStart,
            long alignEnd,
            OutputStream out)
            throws IOException {
        if (missStart > 2L * 1024L * 1024L) {
            throw new IOException("Upstream rejected Range for tail offset " + missStart);
        }
        try (UpstreamCall retry = openUpstreamCall(session, null)) {
            int code = retry.response.code();
            if (code < 200 || code >= 300) {
                throw new IOException("Upstream fallback HTTP " + code);
            }
            ResponseBody body = retry.response.body();
            if (body == null) throw new IOException("Upstream fallback empty body");
            InputStream in = body.byteStream();
            skipExact(in, missStart);
            return pumpUpstreamAndCacheBlocks(
                    entryDir,
                    meta,
                    in,
                    missStart,
                    startPos,
                    endPos,
                    alignEnd / (long) BLOCK_SIZE,
                    alignEnd,
                    out);
        }
    }

    private long pumpUpstreamAndCacheBlocks(
            File entryDir,
            Meta meta,
            InputStream in,
            long streamPos,
            long clientPos,
            long endPos,
            long lastMissBlock,
            long alignEnd,
            OutputStream out)
            throws IOException {
        long curPos = clientPos;
        long curBlockIdx = streamPos / (long) BLOCK_SIZE;
        int leadingPartial = (int) (streamPos % (long) BLOCK_SIZE);
        int skipCacheBytes = leadingPartial == 0 ? 0 : BLOCK_SIZE - leadingPartial;
        if (skipCacheBytes > 0) curBlockIdx++;
        int blockFilled = 0;
        byte[] blockBuf = null;
        byte[] ioBuf = new byte[STREAM_CHUNK_SIZE];
        boolean firstFlushed = false;
        boolean drainPartialFinalBlock =
                alignEnd > endPos && (alignEnd - endPos) <= (long) BLOCK_SIZE;
        while (true) {
            RequestScope.checkCurrent();
            int n = in.read(ioBuf);
            if (n < 0) break;
            if (n == 0) continue;
            if (!(in instanceof ByteArrayInputStream)) {
                recordUpstreamBytes(n);
            }

            long chunkStart = streamPos;
            long chunkEnd = streamPos + (long) n - 1L;
            if (curPos <= endPos && chunkEnd >= curPos) {
                int srcOff = (int) Math.max(0L, curPos - chunkStart);
                long sendEnd = Math.min(endPos, chunkEnd);
                int sendLen = (int) (sendEnd - curPos + 1L);
                if (sendLen > 0) {
                    out.write(ioBuf, srcOff, sendLen);
                    curPos += sendLen;
                    if (!firstFlushed) {
                        out.flush();
                        firstFlushed = true;
                    }
                }
            }

            if (maxBytes > 0) {
                // A range-limited origin may resume inside a block. Its missing prefix must
                // never be written as zeroes into a later cached read.
                int off = Math.min(skipCacheBytes, n);
                skipCacheBytes -= off;
                while (off < n) {
                    if (blockBuf == null) {
                        long blockStart = curBlockIdx * (long) BLOCK_SIZE;
                        int targetLen = (int) Math.min(BLOCK_SIZE, meta.contentLength - blockStart);
                        if (targetLen <= 0 || blockStart + targetLen - 1L > alignEnd) break;
                        blockBuf = new byte[targetLen];
                        blockFilled = 0;
                    }
                    int copy = Math.min(n - off, blockBuf.length - blockFilled);
                    System.arraycopy(ioBuf, off, blockBuf, blockFilled, copy);
                    blockFilled += copy;
                    off += copy;
                    if (blockFilled == blockBuf.length) {
                        enqueueBlockWrite(entryDir, curBlockIdx, blockBuf);
                        blockBuf = null;
                        curBlockIdx++;
                        blockFilled = 0;
                    }
                }
            }
            streamPos += n;

            if (curPos > endPos) {
                out.flush();
                if (!drainPartialFinalBlock
                        || streamPos > alignEnd
                        || curBlockIdx > lastMissBlock) {
                    break;
                }
            }
        }
        return curPos;
    }

    private static void skipExact(InputStream in, long bytesToSkip) throws IOException {
        if (bytesToSkip <= 0L) return;
        byte[] discard = new byte[16384];
        long rem = bytesToSkip;
        while (rem > 0L) {
            RequestScope.checkCurrent();
            int n = in.read(discard, 0, (int) Math.min(discard.length, rem));
            if (n < 0) throw new IOException("Upstream EOF while skipping");
            rem -= n;
        }
    }

    private static long initialRangeEnd(String method, String rangeHeader) {
        if (!"GET".equals(method)) return -1;
        long[] range =
                rangeHeader == null || rangeHeader.trim().isEmpty()
                        ? new long[] {0, Long.MAX_VALUE - 1}
                        : parseRangeHeader(rangeHeader, Long.MAX_VALUE);
        if (range == null || range[0] != 0) return -1;
        long lastBlock = Math.min(7, range[1] / BLOCK_SIZE);
        return (lastBlock + 1) * BLOCK_SIZE - 1;
    }

    private boolean serveCold(
            Session session, File entryDir, String method, String rangeHeader, OutputStream out)
            throws IOException {
        long initialEnd = initialRangeEnd(method, rangeHeader);
        long requestedEnd = Math.max(BLOCK_SIZE - 1L, initialEnd);
        long probeCap =
                session.isMajorNetdisk()
                        ? (long) COLD_NETDISK_PROBE_BYTES - 1L
                        : (long) CLOUD_SLICE - 1L;
        requestedEnd = Math.min(requestedEnd, probeCap);
        Meta meta = new Meta();
        UpstreamCall handoffUp = null;
        long handoffEnd = -1L;
        while (true) {
            UpstreamCall up = null;
            boolean transferred = false;
            try {
                up = openUpstreamCall(session, "bytes=0-" + requestedEnd);
                Response resp = up.response;
                int code = resp.code();
                if (code >= 400 && code != 416 && session.fallbackUrl != null) {
                    AppLog.w(
                            "PlaybackRoute",
                            "kcache direct HTTP " + code + "; falling back to proxy URL");
                    session.url = session.fallbackUrl;
                    session.headers =
                            session.fallbackHeaders != null
                                    ? session.fallbackHeaders
                                    : Collections.emptyMap();
                    session.fallbackToProxy = true;
                    session.fallbackUrl = null;
                    session.fallbackHeaders = null;
                    continue;
                }
                if ((code == 400 || code == 413 || code == 416) && requestedEnd > BLOCK_SIZE - 1L) {
                    // Some servers only accept a smaller initial Range.
                    requestedEnd = BLOCK_SIZE - 1L;
                    continue;
                }
                String ct = resp.header("Content-Type");
                if (ct != null && !ct.trim().isEmpty()) meta.contentType = ct.trim();
                ResponseBody body = resp.body();
                if (code == 206 && body != null) {
                    long[] cr = LocalProxy.parseContentRange(resp.header("Content-Range"));
                    if (cr != null && cr[2] > 0) {
                        if (cr[0] != 0L) throw new IOException("Unexpected upstream probe offset");
                        long expectedEnd = Math.min(requestedEnd, cr[2] - 1);
                        long length = body.contentLength();
                        if (cr[1] > expectedEnd || (length >= 0 && length != cr[1] + 1)) {
                            throw new IOException("Inconsistent upstream probe range");
                        }
                        // Direct URL succeeded with valid HTTP 206; clear proxy fallback so a
                        // later downstream ExoPlayer socket close/seek never triggers fallback.
                        session.directVerified = true;
                        session.fallbackUrl = null;
                        session.fallbackHeaders = null;
                        meta.contentLength = cr[2];
                        meta.rangeSupported = true;
                        meta.cappedRanges = cr[1] < expectedEnd;
                        if (initialEnd >= 0 && length >= 0) {
                            saveMeta(entryDir, meta);
                            handoffUp = up;
                            handoffEnd = cr[1];
                            transferred = true;
                            break;
                        }
                        int firstSize = (int) Math.min((long) BLOCK_SIZE, meta.contentLength);
                        byte[] firstBlock = readExactUpTo(body.byteStream(), firstSize);
                        if (maxBytes > 0 && firstBlock.length == firstSize) {
                            writeAtomically(new File(entryDir, "b_0.bin"), firstBlock);
                        }
                        saveMeta(entryDir, meta);
                    }
                } else if (code == 200 && body != null) {
                    session.directVerified = true;
                    session.fallbackUrl = null;
                    session.fallbackHeaders = null;
                    long len = parseOkHttpContentLength(resp);
                    meta.contentLength = len;
                    meta.rangeSupported = "bytes".equalsIgnoreCase(resp.header("Accept-Ranges"));
                    if (len > 0 && len <= BLOCK_SIZE) {
                        byte[] whole = readExactUpTo(body.byteStream(), (int) len);
                        meta.contentLength = whole.length;
                        meta.rangeSupported = true;
                        if (maxBytes > 0 && whole.length > 0) {
                            writeAtomically(new File(entryDir, "b_0.bin"), whole);
                        }
                        saveMeta(entryDir, meta);
                    }
                } else if (code == 416) {
                    meta.rangeSupported = false;
                }
                break;
            } catch (IOException directErr) {
                if (!session.cancelled && session.fallbackUrl != null) {
                    AppLog.w(
                            "PlaybackRoute",
                            "kcache direct IO error ("
                                    + directErr.getClass().getSimpleName()
                                    + "); falling back to proxy URL");
                    session.url = session.fallbackUrl;
                    session.headers =
                            session.fallbackHeaders != null
                                    ? session.fallbackHeaders
                                    : Collections.emptyMap();
                    session.fallbackToProxy = true;
                    session.fallbackUrl = null;
                    session.fallbackHeaders = null;
                    continue;
                }
                throw directErr;
            } finally {
                if (up != null && !transferred) {
                    up.close();
                }
            }
        }
        if (handoffUp != null) {
            try (UpstreamCall up = handoffUp) {
                return serveWithMeta(
                        session, entryDir, method, rangeHeader, out, meta, up, handoffEnd);
            }
        }
        return serveWithMeta(session, entryDir, method, rangeHeader, out, meta, null, -1);
    }

    private boolean passthroughStream(
            Session session, String method, String rangeHeader, OutputStream out)
            throws IOException {
        UpstreamCall up = openUpstreamCall(session, rangeHeader);
        try {
            int code = up.response.code();
            if (code == 416 && rangeHeader != null) {
                up.close();
                up = openUpstreamCall(session, null);
                code = up.response.code();
            }
            if (code >= 400) {
                LocalProxy.simple(out, code, "Upstream HTTP " + code);
                return false;
            }
            String ct = up.response.header("Content-Type");
            long len = parseOkHttpContentLength(up.response);
            String cr = up.response.header("Content-Range");
            StringBuilder head =
                    new StringBuilder("HTTP/1.1 ")
                            .append(code)
                            .append(code == 206 ? " Partial Content" : " OK")
                            .append("\r\nConnection: close\r\nContent-Type: ")
                            .append(
                                    ct != null && LocalProxy.safe(ct)
                                            ? ct
                                            : "application/octet-stream")
                            .append("\r\n");
            if (cr != null && LocalProxy.safe(cr)) {
                head.append("Content-Range: ").append(cr).append("\r\n");
            }
            if (len >= 0) {
                head.append("Content-Length: ").append(len).append("\r\n\r\n");
            } else {
                head.append("Transfer-Encoding: chunked\r\n\r\n");
            }
            out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
            ResponseBody body = up.response.body();
            if (!"HEAD".equals(method) && body != null) {
                byte[] buf = new byte[STREAM_CHUNK_SIZE];
                int n;
                InputStream in = body.byteStream();
                if (len >= 0) {
                    long rem = len;
                    while (rem > 0
                            && (n = in.read(buf, 0, (int) Math.min(buf.length, rem))) != -1) {
                        if (n > 0) {
                            out.write(buf, 0, n);
                            rem -= n;
                        }
                    }
                } else {
                    while ((n = in.read(buf)) != -1) {
                        if (n == 0) continue;
                        out.write(
                                (Integer.toHexString(n) + "\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                        out.write(buf, 0, n);
                        out.write(new byte[] {13, 10});
                    }
                    out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                }
            }
            out.flush();
            return false;
        } finally {
            up.close();
        }
    }

    static final class UpstreamCall implements java.io.Closeable {
        final Call call;
        final Response response;
        final Runnable cancelHook;
        volatile Session ownerSession;

        UpstreamCall(Call call, Response response, Runnable cancelHook) {
            this.call = call;
            this.response = response;
            this.cancelHook = cancelHook;
        }

        UpstreamCall bindSession(Session s) {
            this.ownerSession = s;
            if (s != null) {
                if (s.cancelled) {
                    try {
                        call.cancel();
                    } catch (Throwable ignored) {
                    }
                } else {
                    s.activeCalls.add(call);
                }
            }
            return this;
        }

        @Override
        public void close() {
            Session s = ownerSession;
            if (s != null) {
                s.activeCalls.remove(call);
            }
            RequestScope.offCancel(cancelHook);
            try {
                response.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean sameHostIgnoreCase(String urlA, String urlB) {
        if (urlA == null || urlB == null) return false;
        try {
            String hostA = new URI(urlA).getHost();
            String hostB = new URI(urlB).getHost();
            return hostA != null && hostB != null && hostA.equalsIgnoreCase(hostB);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String defaultUserAgentForUrl(String url, Map<String, String> headers) {
        boolean isQuark = Session.matchHost(url, "quark.cn");
        boolean isUc = Session.matchHost(url, "uc.cn");
        boolean isBaidu =
                Session.matchHost(url, "baidupcs.com") || Session.matchHost(url, "pcs.baidu.com");
        if (!isQuark && !isUc && !isBaidu && headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("Referer".equalsIgnoreCase(e.getKey())
                        || "Origin".equalsIgnoreCase(e.getKey())) {
                    isQuark |= Session.matchHost(e.getValue(), "quark.cn");
                    isUc |= Session.matchHost(e.getValue(), "uc.cn");
                    isBaidu |=
                            Session.matchHost(e.getValue(), "baidupcs.com")
                                    || Session.matchHost(e.getValue(), "pcs.baidu.com");
                }
            }
        }
        if (isBaidu) return BAIDU_DEFAULT_UA;
        if (isQuark) return QUARK_DEFAULT_UA;
        if (isUc) return TvUcTvOpenApi.TV_UA;
        return CHROME_DEFAULT_UA;
    }

    static UpstreamCall openUpstreamCall(
            Session session, String rangeHeader) throws IOException {
        if (session != null && session.cancelled) {
            throw new java.io.InterruptedIOException("kcache session cancelled");
        }
        UpstreamCall up =
                openUpstreamCallWithClient(
                        MoviePlayer.mediaHttpClient(), session.url, session.headers, rangeHeader);
        return up.bindSession(session);
    }

    static UpstreamCall openUpstreamCall(
            String url, Map<String, String> headers, String rangeHeader) throws IOException {
        return openUpstreamCallWithClient(MoviePlayer.mediaHttpClient(), url, headers, rangeHeader);
    }

    private static UpstreamCall openUpstreamCallWithClient(
            OkHttpClient client, String url, Map<String, String> headers, String rangeHeader)
            throws IOException {
        if (!Cms.isHttp(url)) {
            throw new IOException("不支持的媒体地址");
        }
        RequestScope.checkCurrent();
        long nowMs = System.currentTimeMillis();
        CachedRedirect cached = REDIRECT_CACHE.get(url);
        boolean usedCachedRedirect = false;
        String effectiveUrl = url;
        boolean stripCookie = false;
        if (cached != null) {
            if (cached.expiresAtMs > nowMs) {
                effectiveUrl = cached.targetUrl;
                stripCookie = cached.crossOrigin;
                usedCachedRedirect = true;
            } else {
                REDIRECT_CACHE.remove(url, cached);
            }
        }
        UpstreamCall result =
                executeUpstreamRequest(
                        client, url, effectiveUrl, headers, rangeHeader, stripCookie);
        int code = result.response.code();
        if (usedCachedRedirect && (code == 401 || code == 403 || code == 404 || code == 410)) {
            REDIRECT_CACHE.remove(url);
            result.close();
            result = executeUpstreamRequest(client, url, url, headers, rangeHeader, false);
            code = result.response.code();
        }
        if (code == 200 || code == 206) {
            String finalUrl = result.response.request().url().toString();
            if (finalUrl != null && !finalUrl.equals(url) && Cms.isHttp(finalUrl)) {
                if (REDIRECT_CACHE.size() >= MAX_REDIRECT_CACHE) {
                    for (Map.Entry<String, CachedRedirect> e : REDIRECT_CACHE.entrySet()) {
                        if (nowMs >= e.getValue().expiresAtMs) {
                            REDIRECT_CACHE.remove(e.getKey(), e.getValue());
                        }
                    }
                    while (REDIRECT_CACHE.size() >= MAX_REDIRECT_CACHE) {
                        String oldestKey = null;
                        long oldestExp = Long.MAX_VALUE;
                        for (Map.Entry<String, CachedRedirect> e : REDIRECT_CACHE.entrySet()) {
                            if (e.getValue().expiresAtMs < oldestExp) {
                                oldestExp = e.getValue().expiresAtMs;
                                oldestKey = e.getKey();
                            }
                        }
                        if (oldestKey == null) break;
                        REDIRECT_CACHE.remove(oldestKey);
                    }
                }
                boolean crossOrigin = !sameHostIgnoreCase(url, finalUrl);
                long ttlMs =
                        Math.min(
                                REDIRECT_CACHE_TTL_MS,
                                com.poixtig.kino.core.NetdiskResolveCache.computeUrlTtlMs(
                                        finalUrl, nowMs));
                REDIRECT_CACHE.put(
                        url, new CachedRedirect(finalUrl, crossOrigin, nowMs + ttlMs));
            }
        }
        return result;
    }

    private static UpstreamCall executeUpstreamRequest(
            OkHttpClient client,
            String originUrl,
            String targetUrl,
            Map<String, String> headers,
            String rangeHeader,
            boolean stripCrossOriginCookie)
            throws IOException {
        Request.Builder rb = new Request.Builder().url(targetUrl);
        boolean hasUa = false;
        boolean hasReferer = false;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null
                        || v == null
                        || k.equalsIgnoreCase("Host")
                        || k.equalsIgnoreCase("Range")
                        || k.equalsIgnoreCase("Accept-Encoding")) {
                    continue;
                }
                if (stripCrossOriginCookie && k.equalsIgnoreCase("Cookie")) {
                    continue;
                }
                if (k.equalsIgnoreCase("User-Agent")) hasUa = true;
                if (k.equalsIgnoreCase("Referer")) hasReferer = true;
                rb.header(k, v);
            }
        }
        if (!hasUa) {
            rb.header("User-Agent", defaultUserAgentForUrl(originUrl, headers));
        }
        if (!hasReferer && Session.matchHost(originUrl, "quark.cn")) {
            rb.header("Referer", "https://pan.quark.cn/");
        } else if (!hasReferer && Session.matchHost(originUrl, "uc.cn")) {
            rb.header("Referer", "https://drive.uc.cn/");
        }
        rb.header("Accept-Encoding", "identity");
        if (rangeHeader != null && !rangeHeader.isEmpty()) {
            rb.header("Range", rangeHeader);
        }
        Call call = client.newCall(rb.build());
        Runnable cancelHook = call::cancel;
        RequestScope.onCancel(cancelHook);
        long t0 = System.nanoTime();
        try {
            Response resp = call.execute();
            long ttfbMs = (System.nanoTime() - t0) / 1_000_000L;
            lastGlobalTtfbMs = ttfbMs;
            try {
                String h = resp.request().url().host();
                if (h != null && !h.isEmpty()) lastGlobalHost = h;
            } catch (Throwable ignored) {
            }
            int code = resp.code();
            if (code >= 400 || ttfbMs >= 600L || rangeHeader == null || rangeHeader.startsWith("bytes=0-")) {
                String host = "";
                try {
                    host = resp.request().url().host();
                } catch (Throwable ignored) {
                }
                AppLog.i(
                        "UpstreamHttp",
                        "HTTP "
                                + code
                                + " host="
                                + host
                                + " ttfb="
                                + ttfbMs
                                + "ms range="
                                + (rangeHeader == null ? "full" : rangeHeader));
            }
            return new UpstreamCall(call, resp, cancelHook);
        } catch (IOException err) {
            long failMs = (System.nanoTime() - t0) / 1_000_000L;
            String host = "";
            try {
                host = new URI(targetUrl).getHost();
            } catch (Throwable ignored) {
            }
            AppLog.w(
                    "UpstreamHttp",
                    "FAIL host=" + (host == null ? "" : host) + " after=" + failMs + "ms",
                    err);
            RequestScope.offCancel(cancelHook);
            throw err;
        }
    }

    private static long parseOkHttpContentLength(Response resp) {
        String header = resp.header("Content-Length");
        if (header != null) {
            try {
                return Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        ResponseBody body = resp.body();
        return body != null ? body.contentLength() : -1L;
    }

    static long[] parseRangeHeader(String rangeHeader, long total) {
        if (rangeHeader == null || total <= 0) return null;
        String s = rangeHeader.trim();
        if (!s.regionMatches(true, 0, "bytes=", 0, 6)) return null;
        String spec = s.substring(6).trim();
        int comma = spec.indexOf(',');
        if (comma >= 0) spec = spec.substring(0, comma).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) return null;
        String startPart = spec.substring(0, dash).trim();
        String endPart = spec.substring(dash + 1).trim();
        try {
            long start;
            long end;
            if (startPart.isEmpty()) {
                long suffix = Long.parseLong(endPart);
                if (suffix <= 0) return null;
                start = Math.max(0L, total - suffix);
                end = total - 1L;
            } else {
                start = Long.parseLong(startPart);
                end =
                        endPart.isEmpty()
                                ? total - 1L
                                : Math.min(total - 1L, Long.parseLong(endPart));
            }
            if (start < 0 || start >= total || end < start) return null;
            return new long[] {start, end};
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    public synchronized void trimIfNeeded() {
        if (rootDir == null || !rootDir.isDirectory()) return;
        File[] children = rootDir.listFiles();
        if (children == null || children.length == 0) return;
        long total = 0L;
        List<File> dirs = new ArrayList<>();
        for (File child : children) {
            if (child.isDirectory()) {
                dirs.add(child);
                total += directoryBytes(child);
            }
        }
        if (total <= maxBytes) return;
        Collections.sort(
                dirs,
                new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return Long.compare(entryLastUsed(a), entryLastUsed(b));
                    }
                });
        for (File dir : dirs) {
            if (total <= maxBytes) break;
            long size = directoryBytes(dir);
            deleteRecursive(dir);
            total -= size;
        }
    }

    public synchronized void clear() {
        if (rootDir == null || !rootDir.isDirectory()) return;
        File[] children = rootDir.listFiles();
        if (children == null) return;
        for (File child : children) {
            deleteRecursive(child);
        }
    }

    long totalCachedBytes() {
        return directoryBytes(rootDir);
    }

    private static long entryLastUsed(File dir) {
        File meta = new File(dir, "meta.json");
        return meta.isFile() ? meta.lastModified() : dir.lastModified();
    }

    private static long directoryBytes(File file) {
        if (file == null || !file.exists()) return 0L;
        if (file.isFile()) return file.length();
        File[] list = file.listFiles();
        if (list == null) return 0L;
        long sum = 0L;
        for (File item : list) sum += directoryBytes(item);
        return sum;
    }

    private static void deleteRecursive(File file) {
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] list = file.listFiles();
            if (list != null) {
                for (File item : list) deleteRecursive(item);
            }
        }
        file.delete();
    }

    private static Meta loadMeta(File entryDir) {
        File file = new File(entryDir, "meta.json");
        if (!file.isFile()) return null;
        try {
            JSONObject obj = new JSONObject(new String(readFile(file), StandardCharsets.UTF_8));
            Meta meta = new Meta();
            meta.contentLength = obj.optLong("contentLength", -1L);
            meta.contentType = obj.optString("contentType", "application/octet-stream");
            meta.rangeSupported = obj.optBoolean("rangeSupported", true);
            meta.cappedRanges = obj.optBoolean("cappedRanges", false);
            return meta;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static void saveMeta(File entryDir, Meta meta) {
        try {
            JSONObject obj =
                    new JSONObject()
                            .put("contentLength", meta.contentLength)
                            .put("contentType", meta.contentType)
                            .put("rangeSupported", meta.rangeSupported)
                            .put("cappedRanges", meta.cappedRanges);
            writeAtomically(
                    new File(entryDir, "meta.json"),
                    obj.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static void touchMeta(File entryDir) {
        File meta = new File(entryDir, "meta.json");
        if (meta.isFile()) {
            meta.setLastModified(System.currentTimeMillis());
        }
    }

    private static byte[] readExactUpTo(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, 65536));
        byte[] buf = new byte[16384];
        int remaining = maxBytes;
        while (remaining > 0) {
            int n = in.read(buf, 0, Math.min(buf.length, remaining));
            if (n < 0) break;
            if (n > 0) {
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
        return out.toByteArray();
    }

    private static byte[] readSliceFromFull(InputStream in, long skip, int length)
            throws IOException {
        byte[] discard = new byte[16384];
        long rem = skip;
        while (rem > 0) {
            int n = in.read(discard, 0, (int) Math.min(discard.length, rem));
            if (n < 0) return new byte[0];
            rem -= n;
        }
        return readExactUpTo(in, length);
    }

    private static byte[] readFile(File file) throws IOException {
        byte[] data = new byte[(int) file.length()];
        int offset = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (offset < data.length) {
                int n = in.read(data, offset, data.length - offset);
                if (n < 0) break;
                offset += n;
            }
        }
        if (offset == data.length) return data;
        byte[] trimmed = new byte[offset];
        System.arraycopy(data, 0, trimmed, 0, offset);
        return trimmed;
    }

    private static void writeAtomically(File target, byte[] data) throws IOException {
        File tmp =
                new File(
                        target.getParentFile(),
                        target.getName() + "." + Thread.currentThread().getId() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        }
        if (!tmp.renameTo(target)) {
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(data);
            } finally {
                tmp.delete();
            }
        }
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
