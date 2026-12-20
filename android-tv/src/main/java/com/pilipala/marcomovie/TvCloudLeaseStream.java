package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.List;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HTTP Range lease resolution, keep-alive connection handoff, and multi-lane parallel range
 * prefetch stream extracted from {@link TvCloudShareResolver}.
 */
final class TvCloudLeaseStream {

    private TvCloudLeaseStream() {}

    private static final class OpenedConn {
        final HttpURLConnection conn;
        final int code;
        final String finalUrl;

        OpenedConn(HttpURLConnection conn, int code, String finalUrl) {
            this.conn = conn;
            this.code = code;
            this.finalUrl = finalUrl;
        }
    }

    private static OpenedConn openLeaseConnection(
            TvCloudShareResolver.StreamLease lease, String rangeHeader, Set<HttpURLConnection> activeSet)
            throws IOException {
        String cached = lease.cachedResolvedUrl();
        if (cached != null) {
            try {
                OpenedConn direct = openSingleUrl(lease, cached, rangeHeader, activeSet);
                if (direct != null) {
                    if (direct.code == 401
                            || direct.code == 403
                            || direct.code == 404
                            || direct.code == 410) {
                        lease.invalidateResolvedUrl();
                        closeQuietlyDisconnect(direct.conn, activeSet);
                    } else if (direct.code >= 300 && direct.code < 400) {
                        lease.invalidateResolvedUrl();
                        closeQuietlyDisconnect(direct.conn, activeSet);
                    } else {
                        return direct;
                    }
                }
            } catch (IOException ignored) {
                lease.invalidateResolvedUrl();
            }
        }
        String current = lease.upstreamUrl;
        for (int hop = 0; hop < 6; hop++) {
            OpenedConn step = openSingleUrl(lease, current, rangeHeader, activeSet);
            if (step == null) return null;
            int code = step.code;
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = step.conn.getHeaderField("Location");
                closeQuietlyDisconnect(step.conn, activeSet);
                if (loc == null || loc.trim().isEmpty()) return null;
                current = new URL(new URL(current), loc.trim()).toString();
                continue;
            }
            if (code >= 200 && code < 300) {
                lease.cacheResolvedUrl(current);
            }
            return step;
        }
        return null;
    }

    private static OpenedConn openSingleUrl(
            TvCloudShareResolver.StreamLease lease,
            String targetUrl,
            String rangeHeader,
            Set<HttpURLConnection> activeSet)
            throws IOException {
        URL url = new URL(targetUrl);
        HttpURLConnection conn = ProxyAddress.openHttpConnection(url);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(25_000);
        conn.setRequestMethod("GET");
        String host = url.getHost() == null ? "" : url.getHost().toLowerCase(Locale.ROOT);
        boolean allowCookie =
                !lease.cookieDomainSuffix.isEmpty() && host.endsWith(lease.cookieDomainSuffix);
        for (Map.Entry<String, String> h : lease.headers.entrySet()) {
            if ("cookie".equalsIgnoreCase(h.getKey()) && !allowCookie) continue;
            conn.setRequestProperty(h.getKey(), h.getValue());
        }
        conn.setRequestProperty("Accept-Encoding", "identity");
        if (rangeHeader != null && !rangeHeader.trim().isEmpty()) {
            conn.setRequestProperty("Range", rangeHeader.trim());
        }
        if (activeSet != null) {
            synchronized (activeSet) {
                activeSet.add(conn);
            }
        }
        try {
            int code = conn.getResponseCode();
            return new OpenedConn(conn, code, targetUrl);
        } catch (IOException err) {
            closeQuietlyDisconnect(conn, activeSet);
            throw err;
        }
    }

    private static void closeQuietlyDisconnect(
            HttpURLConnection conn, Set<HttpURLConnection> activeSet) {
        if (conn == null) return;
        if (activeSet != null) {
            synchronized (activeSet) {
                activeSet.remove(conn);
            }
        }
        try {
            InputStream err = conn.getErrorStream();
            if (err != null) err.close();
        } catch (Throwable ignored) {
        }
        try {
            conn.disconnect();
        } catch (Throwable ignored) {
        }
    }


    static Object[] resolveLease(String leaseId, Map<String, String> requestHeaders)
            throws IOException {
        if (leaseId == null || leaseId.isEmpty()) return null;
        TvCloudShareResolver.StreamLease lease = TvCloudShareResolver.LEASES.get(leaseId);
        if (lease == null) return null;
        if (System.currentTimeMillis() > lease.expiresAtMs
                || (lease.guard != null && !lease.guard.isCurrent())) {
            TvCloudShareResolver.LEASES.remove(leaseId);
            return null;
        }
        String rawRange = null;
        if (requestHeaders != null) {
            rawRange = requestHeaders.get("range");
            if (rawRange == null) rawRange = requestHeaders.get("Range");
        }
        boolean hasRange = rawRange != null && !rawRange.trim().isEmpty();
        long[] clientRange = hasRange ? TvCloudShareResolver.parseClientRange(rawRange) : null;
        long reqStart = clientRange != null ? clientRange[0] : 0L;
        long reqEnd = clientRange != null ? clientRange[1] : -1L;
        boolean eligibleParallelProbe =
                (!hasRange || clientRange != null)
                        && (reqEnd < 0 || (reqEnd - reqStart + 1L) >= TvCloudShareResolver.parallelMinSpanBytes);

        String upstreamRange =
                eligibleParallelProbe
                        ? ("bytes=" + reqStart + "-" + (reqStart + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L))
                        : (hasRange ? rawRange.trim() : null);

        OpenedConn opened = openLeaseConnection(lease, upstreamRange, null);
        if (opened == null) return null;
        HttpURLConnection conn = opened.conn;
        int code = opened.code;
        InputStream rawStream =
                code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
        if (rawStream == null) {
            closeQuietlyDisconnect(conn, null);
            return new Object[] {code, "application/octet-stream", new byte[0]};
        }
        String mime = conn.getContentType();
        if (mime == null || mime.trim().isEmpty()) mime = "application/octet-stream";

        if (eligibleParallelProbe && code == 206) {
            long[] cr = TvCloudShareResolver.parseContentRange(conn.getHeaderField("Content-Range"));
            if (cr != null && cr[0] == reqStart && cr[2] > 0) {
                long total = cr[2];
                long firstEnd = cr[1];
                long clientEnd = reqEnd >= 0 ? Math.min(reqEnd, total - 1L) : total - 1L;
                if (reqStart > clientEnd) {
                    closeQuietlyDisconnect(conn, null);
                    Map<String, String> errHeaders = new LinkedHashMap<>();
                    errHeaders.put("Content-Range", "bytes */" + total);
                    return new Object[] {416, "application/octet-stream", new byte[0], errHeaders};
                }
                long clientLen = clientEnd - reqStart + 1L;
                int responseCode = hasRange ? 206 : 200;
                Map<String, String> respHeaders = new LinkedHashMap<>();
                respHeaders.put("Content-Length", Long.toString(clientLen));
                respHeaders.put("Accept-Ranges", "bytes");
                if (hasRange) {
                    respHeaders.put(
                            "Content-Range", "bytes " + reqStart + "-" + clientEnd + "/" + total);
                }
                TvCloudShareResolver.copyHeaderIfPresent(conn, respHeaders, "ETag");

                if (firstEnd >= clientEnd) {
                    // First bounded slice already satisfies the entire client request.
                    InputStream bounded = new KeepAliveStream(rawStream, conn, clientLen);
                    return new Object[] {responseCode, mime, bounded, respHeaders};
                }
                int lanes =
                        (total >= TvCloudShareResolver.parallelMinFileBytes && clientLen >= TvCloudShareResolver.parallelMinSpanBytes)
                                ? TvCloudShareResolver.PARALLEL_LANES
                                : 1;
                InputStream parallel =
                        new ParallelRangeInputStream(
                                lease, conn, rawStream, reqStart, firstEnd, clientEnd, total,
                                lanes);
                return new Object[] {responseCode, mime, parallel, respHeaders};
            }
        }

        Map<String, String> respHeaders = new LinkedHashMap<>();
        TvCloudShareResolver.copyHeaderIfPresent(conn, respHeaders, "Content-Length");
        TvCloudShareResolver.copyHeaderIfPresent(conn, respHeaders, "Content-Range");
        TvCloudShareResolver.copyHeaderIfPresent(conn, respHeaders, "Accept-Ranges");
        TvCloudShareResolver.copyHeaderIfPresent(conn, respHeaders, "ETag");
        long declaredLen = -1L;
        String cl = respHeaders.get("Content-Length");
        if (cl != null) {
            try {
                declaredLen = Long.parseLong(cl);
            } catch (NumberFormatException ignored) {
            }
        }
        return new Object[] {
            code, mime, new KeepAliveStream(rawStream, conn, declaredLen), respHeaders
        };
    }

    /**
     * Preserves Android's HTTP/1.1 keep-alive connection pool when a stream is read completely to
     * EOF, and disconnects promptly if the consumer closes early (e.g. player seek/exit).
     */
    private static final class KeepAliveStream extends FilterInputStream {
        private final HttpURLConnection conn;
        private final long expectedBytes;
        private long readBytes;
        private boolean reachedEof;
        private boolean closed;

        KeepAliveStream(InputStream in, HttpURLConnection conn, long expectedBytes) {
            super(in);
            this.conn = conn;
            this.expectedBytes = expectedBytes;
        }

        @Override
        public int read() throws IOException {
            if (expectedBytes >= 0 && readBytes >= expectedBytes) {
                reachedEof = true;
                return -1;
            }
            int b = super.read();
            if (b < 0) reachedEof = true;
            else {
                readBytes++;
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (expectedBytes >= 0) {
                long rem = expectedBytes - readBytes;
                if (rem <= 0) {
                    reachedEof = true;
                    return -1;
                }
                if (len > rem) len = (int) rem;
            }
            int n = super.read(b, off, len);
            if (n < 0) reachedEof = true;
            else {
                readBytes += n;
                if (expectedBytes >= 0 && readBytes >= expectedBytes) reachedEof = true;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            if (closed) return;
            closed = true;
            try {
                super.close();
            } finally {
                if (!reachedEof) {
                    TvCloudShareResolver.DISCONNECT_POOL.execute(
                            () -> {
                                try {
                                    conn.disconnect();
                                } catch (Throwable ignored) {
                                }
                            });
                }
            }
        }
    }

    /**
     * Bounded multi-lane HTTP/1.1 parallel range prefetcher for cloud-drive streams (Quark/UC).
     *
     * <p>Streams the already-opened initial slice immediately while prefetching up to {@code lanes}
     * concurrent 512 KiB slices ahead (bounded to 3 MiB in-flight RAM at 6 lanes). Cancels all
     * active sockets promptly on {@link #close()}.
     */
    private static final class ParallelRangeInputStream extends InputStream {
        private final TvCloudShareResolver.StreamLease lease;
        private final long finalEnd;
        private final long totalLength;
        private final int lanes;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final Set<HttpURLConnection> activeConns = new HashSet<>();
        private final ArrayDeque<Future<byte[]>> queue = new ArrayDeque<>();

        private HttpURLConnection firstConn;
        private InputStream firstStream;
        private long firstRemaining;
        private long nextPrefetchStart;

        private byte[] currentBuf;
        private int currentPos;
        private long cursor;

        ParallelRangeInputStream(
                TvCloudShareResolver.StreamLease lease,
                HttpURLConnection firstConn,
                InputStream firstStream,
                long firstStart,
                long firstEnd,
                long finalEnd,
                long totalLength,
                int lanes) {
            this.lease = lease;
            this.firstConn = firstConn;
            this.firstStream = firstStream;
            this.firstRemaining = (firstEnd - firstStart) + 1L;
            this.finalEnd = finalEnd;
            this.totalLength = totalLength;
            this.lanes = Math.max(1, Math.min(TvCloudShareResolver.PARALLEL_LANES, lanes));
            this.cursor = firstStart;
            this.nextPrefetchStart = firstEnd + 1L;
            synchronized (activeConns) {
                activeConns.add(firstConn);
            }
            fillPrefetchWindow();
        }

        private void fillPrefetchWindow() {
            while (!closed.get() && queue.size() < lanes && nextPrefetchStart <= finalEnd) {
                final long sliceStart = nextPrefetchStart;
                final long sliceEnd = Math.min(finalEnd, sliceStart + TvCloudShareResolver.PARALLEL_SLICE_BYTES - 1L);
                nextPrefetchStart = sliceEnd + 1L;
                try {
                    queue.addLast(TvCloudShareResolver.PREFETCH_POOL.submit(() -> fetchSlice(sliceStart, sliceEnd)));
                } catch (Throwable rejected) {
                    nextPrefetchStart = sliceStart;
                    break;
                }
            }
        }

        private byte[] fetchSlice(long sliceStart, long sliceEnd) throws IOException {
            int expected = (int) (sliceEnd - sliceStart + 1L);
            byte[] buf = new byte[expected];
            int filled = 0;
            int retries = 0;
            while (filled < expected) {
                if (closed.get() || Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException("Cloud range prefetch cancelled");
                }
                if (lease.guard != null && !lease.guard.isCurrent()) {
                    throw new IOException("Cloud lease invalidated");
                }
                long reqFrom = sliceStart + filled;
                String rangeHeader = "bytes=" + reqFrom + "-" + sliceEnd;
                OpenedConn opened = null;
                boolean reachedChunkEof = false;
                try {
                    opened = openLeaseConnection(lease, rangeHeader, activeConns);
                    if (opened == null) throw new IOException("Cloud range open failed");
                    int code = opened.code;
                    if (code != 206 && !(code == 200 && reqFrom == 0)) {
                        throw new IOException("Cloud range HTTP " + code);
                    }
                    long[] cr =
                            code == 206
                                    ? TvCloudShareResolver.parseContentRange(opened.conn.getHeaderField("Content-Range"))
                                    : null;
                    int chunkLen = expected - filled;
                    if (cr != null) {
                        if (cr[0] != reqFrom || cr[2] != totalLength) {
                            throw new IOException("Cloud range mismatch");
                        }
                        chunkLen = (int) Math.min(chunkLen, cr[1] - cr[0] + 1L);
                    }
                    int got = 0;
                    try (InputStream in = opened.conn.getInputStream()) {
                        while (got < chunkLen) {
                            if (closed.get() || Thread.currentThread().isInterrupted()) {
                                throw new InterruptedIOException("Cloud range cancelled");
                            }
                            int n = in.read(buf, filled + got, chunkLen - got);
                            if (n < 0) break;
                            got += n;
                        }
                        if (got == chunkLen) {
                            // Full bounded 206 read complete -> keep HTTP/1.1 socket reusable!
                            reachedChunkEof = true;
                        }
                    }
                    if (got <= 0) {
                        throw new IOException("Empty cloud range response");
                    }
                    filled += got;
                    synchronized (activeConns) {
                        activeConns.remove(opened.conn);
                    }
                    if (!reachedChunkEof) {
                        closeQuietlyDisconnect(opened.conn, activeConns);
                    }
                } catch (IOException err) {
                    if (opened != null) {
                        closeQuietlyDisconnect(opened.conn, activeConns);
                    }
                    if (closed.get() || Thread.currentThread().isInterrupted()) {
                        throw new InterruptedIOException("Cloud range cancelled");
                    }
                    if (++retries <= 2) {
                        lease.invalidateResolvedUrl();
                        continue;
                    }
                    throw err;
                }
            }
            return buf;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n < 0 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (closed.get()) return -1;
            if (cursor > finalEnd) return -1;

            if (firstStream != null) {
                if (firstRemaining > 0) {
                    int want = (int) Math.min(len, firstRemaining);
                    int n = firstStream.read(b, off, want);
                    if (n > 0) {
                        firstRemaining -= n;
                        cursor += n;
                        if (firstRemaining <= 0) finishFirstStream(true);
                        return n;
                    }
                    if (n < 0) {
                        // Upstream ended first slice early; resume seamlessly from cursor.
                        long missingStart = cursor;
                        finishFirstStream(false);
                        if (missingStart < nextPrefetchStart) {
                            // Rare early EOF on first slice: fetch the exact gap synchronously.
                            byte[] gap = fetchSlice(missingStart, nextPrefetchStart - 1L);
                            currentBuf = gap;
                            currentPos = 0;
                        }
                    }
                } else {
                    finishFirstStream(true);
                }
            }

            while (currentBuf == null || currentPos >= currentBuf.length) {
                if (cursor > finalEnd || closed.get()) return -1;
                fillPrefetchWindow();
                Future<byte[]> next = queue.pollFirst();
                if (next == null) return -1;
                fillPrefetchWindow();
                try {
                    currentBuf = next.get();
                    currentPos = 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Cloud range interrupted");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException) throw (IOException) cause;
                    throw new IOException("Cloud range prefetch failed", cause);
                }
            }

            int avail = currentBuf.length - currentPos;
            int copy = (int) Math.min(Math.min(len, avail), (finalEnd - cursor) + 1L);
            System.arraycopy(currentBuf, currentPos, b, off, copy);
            currentPos += copy;
            cursor += copy;
            if (currentPos >= currentBuf.length) {
                currentBuf = null;
                currentPos = 0;
            }
            return copy;
        }

        private void finishFirstStream(boolean normalEof) {
            InputStream s = firstStream;
            HttpURLConnection c = firstConn;
            firstStream = null;
            firstConn = null;
            if (c != null) {
                synchronized (activeConns) {
                    activeConns.remove(c);
                }
            }
            if (s != null) {
                try {
                    s.close();
                } catch (Throwable ignored) {
                }
            }
            if (!normalEof && c != null) {
                TvCloudShareResolver.DISCONNECT_POOL.execute(
                        () -> {
                            try {
                                c.disconnect();
                            } catch (Throwable ignored) {
                            }
                        });
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed.compareAndSet(false, true)) return;
            for (Future<byte[]> f : queue) {
                f.cancel(true);
            }
            queue.clear();
            currentBuf = null;
            finishFirstStream(firstRemaining <= 0);
            final List<HttpURLConnection> toClose;
            synchronized (activeConns) {
                toClose = new ArrayList<>(activeConns);
                activeConns.clear();
            }
            if (!toClose.isEmpty()) {
                TvCloudShareResolver.DISCONNECT_POOL.execute(
                        () -> {
                            for (HttpURLConnection c : toClose) {
                                try {
                                    c.disconnect();
                                } catch (Throwable ignored) {
                                }
                            }
                        });
            }
        }
    }

}
