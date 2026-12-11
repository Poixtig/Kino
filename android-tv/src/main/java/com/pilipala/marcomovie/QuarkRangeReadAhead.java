package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Bounded 6-lane parallel HTTP 206 read-ahead accelerator for netdisk & ISO loopback proxy streams.
 *
 * <p>Tuned for Xiaomi TV S Pro Mini LED (192 MB Dalvik heap): caps total in-flight read-ahead to
 * 24 MB across up to 6 concurrent lanes while accelerating Quark, UC, Baidu, Aliyun, 115, PikPak,
 * WebDAV, and virtual Blu-ray/DVD ISO streams.
 */
final class QuarkRangeReadAhead implements AutoCloseable {
    private static final int LANES = 6;
    private static final long MAX_INFLIGHT_BYTES = 24L * 1024 * 1024;
    private static final ThreadPoolExecutor WORKERS =
            new ThreadPoolExecutor(
                    LANES,
                    LANES,
                    15,
                    TimeUnit.SECONDS,
                    new SynchronousQueue<>(),
                    job -> {
                        Thread thread = new Thread(job, "kino-tv-range");
                        thread.setDaemon(true);
                        return thread;
                    });

    static {
        WORKERS.allowCoreThreadTimeOut(true);
    }

    static boolean suitableSlice(long total, long size) {
        return total >= 32L * 1024 * 1024 && size >= 64 * 1024 && size <= 4 * 1024 * 1024;
    }

    static boolean applies(DataSpec spec, long[] range) {
        Uri uri = spec.uri;
        if (spec.httpMethod != DataSpec.HTTP_METHOD_GET
                || spec.length != C.LENGTH_UNSET
                || !ProxyAddress.isLoopbackHost(uri.getHost())
                || range[0] != spec.position
                || range[1] >= range[2] - 1) return false;
        long size = range[1] - range[0] + 1;
        if (!suitableSlice(range[2], size)) return false;
        String path = uri.getPath();
        if (path != null && path.startsWith("/iso/")) return true;
        if (!"/proxy".equals(path)) return false;
        String query = uri.getEncodedQuery();
        if (query != null) {
            String lower = query.toLowerCase(Locale.ROOT);
            for (String pair : lower.split("&")) {
                if ("do=quark".equals(pair)
                        || "do=uc".equals(pair)
                        || "do=ali".equals(pair)
                        || "do=alipan".equals(pair)
                        || "do=baidu".equals(pair)
                        || "do=115".equals(pair)
                        || "do=pikpak".equals(pair)
                        || "do=webdav".equals(pair)
                        || "do=pan".equals(pair)
                        || "do=cloud".equals(pair)) {
                    return true;
                }
            }
        }
        return false;
    }

    interface RangeReader {
        byte[] read(long start, int count) throws IOException;
    }

    private final RangeReader reader;
    private final long limit;
    private final int stride;
    private final int maxPending;
    private final ArrayDeque<Future<byte[]>> pending = new ArrayDeque<>();
    private long nextConsume;
    private long nextRequest;

    static QuarkRangeReadAhead forProxy(
            DataSource.Factory factory,
            DataSpec spec,
            long[] range,
            List<TransferListener> listeners,
            String etag) {
        List<TransferListener> snapshot = new ArrayList<>(listeners);
        return new QuarkRangeReadAhead(
                range[1] + 1,
                range[2],
                (int) (range[1] - range[0] + 1),
                (start, count) ->
                        readProxyRange(factory, spec, snapshot, etag, range[2], start, count));
    }

    QuarkRangeReadAhead(long start, long limit, int stride, RangeReader reader) {
        this.nextConsume = this.nextRequest = start;
        this.limit = limit;
        this.stride = stride;
        this.reader = reader;
        int byMemory = stride > 0 ? (int) Math.max(2, MAX_INFLIGHT_BYTES / stride) : LANES;
        this.maxPending = Math.min(LANES, byMemory);
    }

    byte[] take(long offset) throws IOException {
        if (offset != nextConsume) return null;
        fill();
        Future<byte[]> first = pending.peekFirst();
        if (first == null) return null;
        try {
            byte[] bytes = first.get();
            pending.removeFirst();
            if (bytes != null) {
                nextConsume += bytes.length;
                fill();
            }
            return bytes;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted during range read");
        } catch (ExecutionException e) {
            return null;
        }
    }

    private void fill() {
        while (pending.size() < maxPending && nextRequest < limit) {
            final long start = nextRequest;
            final int count = (int) Math.min(stride, limit - start);
            try {
                pending.addLast(WORKERS.submit(() -> reader.read(start, count)));
            } catch (RejectedExecutionException busy) {
                break;
            }
            nextRequest += count;
        }
    }

    private static byte[] readProxyRange(
            DataSource.Factory factory,
            DataSpec spec,
            List<TransferListener> listeners,
            String etag,
            long total,
            long start,
            int count)
            throws IOException {
        DataSource source = factory.createDataSource();
        for (TransferListener listener : listeners) source.addTransferListener(listener);
        long end = start + count - 1;
        Map<String, String> headers = new LinkedHashMap<>(spec.httpRequestHeaders);
        headers.put(MoviePlayer.ChunkedProxyDataSource.HEADER_CHUNKED_CLIENT, "1");
        headers.put("Range", "bytes=" + start + "-" + end);
        DataSpec slice =
                spec.buildUpon()
                        .setPosition(0)
                        .setLength(C.LENGTH_UNSET)
                        .setHttpRequestHeaders(headers)
                        .build();
        try {
            source.open(slice);
            long[] range =
                    MoviePlayer.ChunkedProxyDataSource.parseResponseContentRange(
                            source.getResponseHeaders());
            if (range == null
                    || range[0] != start
                    || range[1] != end
                    || range[2] != total
                    || (etag != null && !etag.equals(etag(source.getResponseHeaders()))))
                return null;
            byte[] bytes = new byte[count];
            int done = 0;
            while (done < count && !Thread.currentThread().isInterrupted()) {
                int n = source.read(bytes, done, count - done);
                if (n <= 0) return null;
                done += n;
            }
            return done == count ? bytes : null;
        } finally {
            source.close();
        }
    }

    static String etag(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if ("ETag".equalsIgnoreCase(entry.getKey()) && !entry.getValue().isEmpty())
                return entry.getValue().get(0);
        }
        return null;
    }

    @Override
    public void close() {
        for (Future<byte[]> job : pending) job.cancel(true);
        pending.clear();
    }
}
