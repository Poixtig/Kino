// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Transparently chains loopback 206 byte-range chunks for {@link LocalProxy}.
 *
 * <p>Media3's {@code DefaultHttpDataSource} computes stream length from {@code (b - a + 1)} rather
 * than {@code /total}, which would otherwise truncate multi-GB MKV/MP4 files at the first chunk.
 * This wrapper exposes {@code total - position} to the extractor, chains subsequent chunks on
 * demand, retries transient chunk drops/truncations from exact byte offsets, and closes each chunk
 * cleanly in sub-millisecond time when {@code MatroskaExtractor} seeks to end-of-file {@code Cues}.
 */
class MoviePlayerChunkedDataSource implements DataSource {
    static final String HEADER_CHUNKED_CLIENT = "X-Movie-Chunked-Client";
    static final int MAX_CHUNK_RETRIES =
            com.poixtig.kino.media.KinoStallRecoveryPolicy.MAX_CHUNK_RETRIES;

    private final DataSource.Factory innerFactory;
    private final DataSource inner;
    private final List<TransferListener> listeners = new ArrayList<>();
    private QuarkRangeReadAhead readAhead;
    private ByteArrayInputStream bufferedSlice;
    private final MoviePlayer.StartupState startupState;
    private final MoviePlayer.ChunkedProxyDataSource.BooleanSupplierCompat disableReadAheadSupplier;
    private DataSpec baseSpec;
    private Uri lastUri;
    private Map<String, List<String>> lastHeaders = Collections.emptyMap();
    private boolean innerOpen;
    private boolean chunkMode;
    private long totalLength = C.LENGTH_UNSET;
    private long currentPos;
    private long chunkRemaining;
    private int consecutiveReadRecoveries;

    MoviePlayerChunkedDataSource(
            DataSource.Factory innerFactory,
            MoviePlayer.StartupState startupState,
            MoviePlayer.ChunkedProxyDataSource.BooleanSupplierCompat disableReadAheadSupplier) {
        this.innerFactory = innerFactory;
        this.inner = innerFactory.createDataSource();
        this.startupState = startupState;
        this.disableReadAheadSupplier = disableReadAheadSupplier;
    }

    static int resolveOpenMaxRetries(long position, boolean playbackStarted, Throwable error) {
        return com.poixtig.kino.media.KinoStallRecoveryPolicy.resolveOpenMaxRetries(
                position, playbackStarted, MoviePlayer.isSocketTimeout(error));
    }

    static boolean isRetryableChunkError(Throwable error) {
        if (error == null || Thread.currentThread().isInterrupted()) return false;
        if (MoviePlayer.isSocketTimeout(error)) return true;
        if (error instanceof InterruptedIOException) return false;
        if (error instanceof HttpDataSource.InvalidResponseCodeException) {
            int code = ((HttpDataSource.InvalidResponseCodeException) error).responseCode;
            return com.poixtig.kino.media.KinoStallRecoveryPolicy.isRetryableHttpCode(code);
        }
        return error instanceof IOException;
    }

    private static void sleepRetryBackoff(int attempt) throws IOException {
        long delayMs =
                com.poixtig.kino.media.KinoStallRecoveryPolicy.computeChunkRetryBackoffMs(attempt);
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted during chunk retry");
        }
    }

    @Override
    public void addTransferListener(TransferListener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
        inner.addTransferListener(listener);
    }

    @Override
    public long open(DataSpec spec) throws IOException {
        stopReadAhead();
        closeInnerQuietly();
        baseSpec = spec;
        chunkMode = false;
        totalLength = C.LENGTH_UNSET;
        currentPos = Math.max(0L, spec.position);
        chunkRemaining = 0L;
        consecutiveReadRecoveries = 0;
        lastUri = spec.uri;
        lastHeaders = Collections.emptyMap();

        String uriPath = spec.uri != null ? spec.uri.getPath() : null;
        boolean isProxyRoute = "/proxy".equals(uriPath);
        boolean eligible =
                spec.uri != null
                        && ProxyAddress.isLoopbackHost(spec.uri.getHost())
                        && isProxyRoute
                        && spec.length == C.LENGTH_UNSET;
        if (!eligible) {
            long len = inner.open(spec);
            innerOpen = true;
            if (inner.getUri() != null) lastUri = inner.getUri();
            lastHeaders = inner.getResponseHeaders();
            return len;
        }

        boolean started = startupState == null || startupState.isPlaybackStarted();
        IOException lastError = null;
        for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
            try {
                long innerLen = inner.open(buildChunkSpec(spec, currentPos));
                innerOpen = true;
                if (inner.getUri() != null) lastUri = inner.getUri();
                lastHeaders = inner.getResponseHeaders();
                long[] cr = parseResponseContentRange(lastHeaders);
                if (cr != null && (cr[2] == C.LENGTH_UNSET || cr[2] > currentPos)) {
                    if (cr[0] > currentPos || cr[1] < currentPos) {
                        throw new IOException(
                                "Unexpected Content-Range "
                                        + cr[0]
                                        + "-"
                                        + cr[1]
                                        + " at offset "
                                        + currentPos);
                    }
                    if (cr[0] < currentPos) {
                        skipInnerFully(currentPos - cr[0]);
                    }
                    chunkMode = true;
                    totalLength = cr[2];
                    chunkRemaining = (cr[1] - currentPos) + 1L;
                    boolean readAheadDisabled =
                            disableReadAheadSupplier != null
                                    && disableReadAheadSupplier.getAsBoolean();
                    if (!readAheadDisabled && QuarkRangeReadAhead.applies(spec, cr)) {
                        readAhead =
                                QuarkRangeReadAhead.forProxy(
                                        innerFactory,
                                        spec,
                                        cr,
                                        listeners,
                                        QuarkRangeReadAhead.etag(lastHeaders));
                    }
                    return totalLength != C.LENGTH_UNSET
                            ? (totalLength - currentPos)
                            : C.LENGTH_UNSET;
                }
                return innerLen;
            } catch (IOException e) {
                closeInnerQuietly();
                lastError = e;
                int maxRetries = resolveOpenMaxRetries(currentPos, started, e);
                if (attempt >= maxRetries || !isRetryableChunkError(e)) {
                    throw e;
                }
                sleepRetryBackoff(attempt);
            } catch (RuntimeException e) {
                closeInnerQuietly();
                throw e;
            }
        }
        throw lastError != null ? lastError : new IOException("Chunk open failed");
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) return 0;
        if (!chunkMode) {
            return inner.read(buffer, offset, length);
        }
        if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
            return C.RESULT_END_OF_INPUT;
        }
        while (true) {
            while (chunkRemaining <= 0L) {
                if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
                    return C.RESULT_END_OF_INPUT;
                }
                if (!openNextChunk()) {
                    return C.RESULT_END_OF_INPUT;
                }
            }
            int toRead = (int) Math.min((long) length, chunkRemaining);
            try {
                int n =
                        bufferedSlice != null
                                ? bufferedSlice.read(buffer, offset, toRead)
                                : inner.read(buffer, offset, toRead);
                if (n == C.RESULT_END_OF_INPUT) {
                    bufferedSlice = null;
                    if (totalLength != C.LENGTH_UNSET && currentPos >= totalLength) {
                        return C.RESULT_END_OF_INPUT;
                    }
                    if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES
                            && !Thread.currentThread().isInterrupted()) {
                        int attempt = consecutiveReadRecoveries++;
                        closeInnerQuietly();
                        chunkRemaining = 0L;
                        sleepRetryBackoff(attempt);
                        continue;
                    }
                    throw new EOFException(
                            "Chunk stream truncated at offset "
                                    + currentPos
                                    + " (missing "
                                    + chunkRemaining
                                    + " bytes)");
                }
                if (n > 0) {
                    consecutiveReadRecoveries = 0;
                    currentPos += n;
                    chunkRemaining -= n;
                    if (chunkRemaining <= 0L) {
                        bufferedSlice = null;
                    }
                }
                return n;
            } catch (IOException e) {
                bufferedSlice = null;
                if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES && isRetryableChunkError(e)) {
                    int attempt = consecutiveReadRecoveries++;
                    closeInnerQuietly();
                    chunkRemaining = 0L;
                    sleepRetryBackoff(attempt);
                    continue;
                }
                throw e;
            }
        }
    }

    @Override
    public Uri getUri() {
        Uri active = innerOpen ? inner.getUri() : null;
        return active != null ? active : lastUri;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return innerOpen ? inner.getResponseHeaders() : lastHeaders;
    }

    @Override
    public void close() throws IOException {
        stopReadAhead();
        chunkMode = false;
        chunkRemaining = 0L;
        consecutiveReadRecoveries = 0;
        closeInner();
    }

    private void stopReadAhead() {
        if (readAhead != null) readAhead.close();
        readAhead = null;
        bufferedSlice = null;
    }

    private boolean openNextChunk() throws IOException {
        bufferedSlice = null;
        if (readAhead != null) {
            closeInnerQuietly();
            byte[] bytes = readAhead.take(currentPos);
            if (bytes != null) {
                bufferedSlice = new ByteArrayInputStream(bytes);
                chunkRemaining = bytes.length;
                return true;
            }
            stopReadAhead();
        }
        IOException lastError = null;
        for (int attempt = 0; attempt <= MAX_CHUNK_RETRIES; attempt++) {
            closeInnerQuietly();
            long innerLen;
            try {
                innerLen = inner.open(buildChunkSpec(baseSpec, currentPos));
                innerOpen = true;
            } catch (HttpDataSource.InvalidResponseCodeException e) {
                closeInnerQuietly();
                if (e.responseCode == 416
                        && (totalLength == C.LENGTH_UNSET || currentPos >= totalLength)) {
                    return false;
                }
                lastError = e;
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e;
                }
                sleepRetryBackoff(attempt);
                continue;
            } catch (IOException e) {
                closeInnerQuietly();
                lastError = e;
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e;
                }
                sleepRetryBackoff(attempt);
                continue;
            }
            try {
                if (inner.getUri() != null) lastUri = inner.getUri();
                lastHeaders = inner.getResponseHeaders();
                long[] cr = parseResponseContentRange(lastHeaders);
                if (cr != null) {
                    if (cr[2] > 0) {
                        totalLength = cr[2];
                    }
                    if (cr[0] > currentPos || cr[1] < currentPos) {
                        throw new IOException(
                                "Unexpected Content-Range "
                                        + cr[0]
                                        + "-"
                                        + cr[1]
                                        + " at offset "
                                        + currentPos);
                    }
                    if (cr[0] < currentPos) {
                        skipInnerFully(currentPos - cr[0]);
                    }
                    chunkRemaining = (cr[1] - currentPos) + 1L;
                    return chunkRemaining > 0L;
                }
                if (innerLen == 0L) {
                    return false;
                }
                chunkRemaining = innerLen != C.LENGTH_UNSET ? innerLen : Long.MAX_VALUE;
                return true;
            } catch (IOException e) {
                closeInnerQuietly();
                lastError = e;
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e;
                }
                sleepRetryBackoff(attempt);
            } catch (RuntimeException e) {
                closeInnerQuietly();
                throw e;
            }
        }
        throw lastError != null ? lastError : new IOException("Next chunk open failed");
    }

    private void skipInnerFully(long bytesToSkip) throws IOException {
        if (bytesToSkip <= 0L) return;
        byte[] scratch = new byte[(int) Math.min(16384L, bytesToSkip)];
        long remaining = bytesToSkip;
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int n = inner.read(scratch, 0, (int) Math.min((long) scratch.length, remaining));
            if (n == C.RESULT_END_OF_INPUT) {
                throw new EOFException("Unexpected EOF skipping " + bytesToSkip + " bytes");
            }
            remaining -= n;
        }
    }

    private void closeInner() throws IOException {
        if (innerOpen) {
            innerOpen = false;
            inner.close();
        }
    }

    private void closeInnerQuietly() {
        if (innerOpen) {
            innerOpen = false;
            try {
                inner.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static DataSpec buildChunkSpec(DataSpec template, long offset) {
        Map<String, String> reqHeaders = new LinkedHashMap<>(template.httpRequestHeaders);
        reqHeaders.put(HEADER_CHUNKED_CLIENT, "1");
        reqHeaders.put("Range", "bytes=" + offset + "-");
        return template.buildUpon()
                .setPosition(offset)
                .setLength(C.LENGTH_UNSET)
                .setHttpRequestHeaders(reqHeaders)
                .build();
    }

    static long[] parseResponseContentRange(Map<String, List<String>> responseHeaders) {
        if (responseHeaders == null) return null;
        for (Map.Entry<String, List<String>> e : responseHeaders.entrySet()) {
            if (e.getKey() != null
                    && "Content-Range".equalsIgnoreCase(e.getKey())
                    && e.getValue() != null
                    && !e.getValue().isEmpty()) {
                long[] parsed = LocalProxy.parseContentRange(e.getValue().get(0));
                if (parsed != null) {
                    if (parsed[2] < 0) parsed[2] = C.LENGTH_UNSET;
                    return parsed;
                }
            }
        }
        return null;
    }
}
