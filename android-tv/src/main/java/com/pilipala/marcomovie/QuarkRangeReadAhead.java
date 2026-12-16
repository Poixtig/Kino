package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import com.poixtig.kino.media.NetdiskRangeReadAhead;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Compatibility facade delegating 6-lane parallel HTTP 206 read-ahead to Kotlin structured
 * concurrency engine {@link NetdiskRangeReadAhead}.
 */
final class QuarkRangeReadAhead implements AutoCloseable {
    interface RangeReader {
        byte[] read(long start, int count) throws IOException;
    }

    private final NetdiskRangeReadAhead delegate;

    static boolean suitableSlice(long total, long size) {
        return NetdiskRangeReadAhead.isSuitableSlice(total, size);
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

    static QuarkRangeReadAhead forProxy(
            DataSource.Factory factory,
            DataSpec spec,
            long[] range,
            List<TransferListener> listeners,
            String etag) {
        List<TransferListener> snapshot = new ArrayList<>(listeners);
        NetdiskRangeReadAhead.LaneTier tier = NetdiskRangeReadAhead.resolveTier(range[2]);
        AppLog.i(
                "RateTier",
                "proxy tier="
                        + tier.getName()
                        + " size="
                        + NetdiskRangeReadAhead.formatBytesGiB(range[2])
                        + " lanes="
                        + tier.getLanes()
                        + " window="
                        + (tier.getMaxInFlightBytes() / (1024L * 1024L))
                        + "MiB");
        return new QuarkRangeReadAhead(
                range[1] + 1,
                range[2],
                (int) (range[1] - range[0] + 1),
                tier.getLanes(),
                tier.getMaxInFlightBytes(),
                (start, count) ->
                        readProxyRange(factory, spec, snapshot, etag, range[2], start, count));
    }

    QuarkRangeReadAhead(long start, long limit, int stride, RangeReader reader) {
        this(
                start,
                limit,
                stride,
                NetdiskRangeReadAhead.resolveTier(limit).getLanes(),
                NetdiskRangeReadAhead.resolveTier(limit).getMaxInFlightBytes(),
                reader);
    }

    QuarkRangeReadAhead(long start, long limit, int stride, int maxLanes, RangeReader reader) {
        this(
                start,
                limit,
                stride,
                maxLanes,
                NetdiskRangeReadAhead.resolveTier(limit).getMaxInFlightBytes(),
                reader);
    }

    QuarkRangeReadAhead(
            long start,
            long limit,
            int stride,
            int maxLanes,
            long maxInFlightBytes,
            RangeReader reader) {
        this.delegate =
                new NetdiskRangeReadAhead(
                        start, limit, stride, reader::read, maxLanes, maxInFlightBytes);
    }

    byte[] take(long offset) throws IOException {
        return delegate.take(offset);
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
        delegate.close();
    }
}
