// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.poixtig.kino.media.KinoStallRecoveryPolicy
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.Collections

/**
 * Transparently chains loopback 206 byte-range chunks for [LocalProxy].
 *
 * Media3's `DefaultHttpDataSource` computes stream length from `(b - a + 1)` rather than `/total`,
 * which would otherwise truncate multi-GB MKV/MP4 files at the first chunk. This wrapper exposes
 * `total - position` to the extractor, chains subsequent chunks on demand, retries transient chunk
 * drops/truncations from exact byte offsets, and closes each chunk cleanly in sub-millisecond time
 * when `MatroskaExtractor` seeks to end-of-file `Cues`.
 */
internal open class MoviePlayerChunkedDataSource(
    private val innerFactory: DataSource.Factory,
    private val startupState: MoviePlayer.StartupState?,
    private val disableReadAheadSupplier: MoviePlayer.ChunkedProxyDataSource.BooleanSupplierCompat?
) : DataSource {

    private val inner: DataSource = innerFactory.createDataSource()
    private val listeners = ArrayList<TransferListener>()
    private var readAhead: QuarkRangeReadAhead? = null
    private var bufferedSlice: ByteArrayInputStream? = null
    private var baseSpec: DataSpec? = null
    private var lastUri: Uri? = null
    private var lastHeaders: Map<String, List<String>> = Collections.emptyMap()
    private var innerOpen = false
    private var chunkMode = false
    private var totalLength: Long = C.LENGTH_UNSET.toLong()
    private var currentPos: Long = 0L
    private var chunkRemaining: Long = 0L
    private var consecutiveReadRecoveries = 0

    override fun addTransferListener(transferListener: TransferListener) {
        if (!listeners.contains(transferListener)) listeners.add(transferListener)
        inner.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        stopReadAhead()
        closeInnerQuietly()
        baseSpec = dataSpec
        chunkMode = false
        totalLength = C.LENGTH_UNSET.toLong()
        currentPos = maxOf(0L, dataSpec.position)
        chunkRemaining = 0L
        consecutiveReadRecoveries = 0
        lastUri = dataSpec.uri
        lastHeaders = Collections.emptyMap()

        val uriPath = dataSpec.uri.path
        val isProxyRoute = "/proxy" == uriPath
        val eligible =
            ProxyAddress.isLoopbackHost(dataSpec.uri.host) &&
                isProxyRoute &&
                dataSpec.length == C.LENGTH_UNSET.toLong()
        if (!eligible) {
            val len = inner.open(dataSpec)
            innerOpen = true
            inner.uri?.let { lastUri = it }
            lastHeaders = inner.responseHeaders
            return len
        }

        val started = startupState == null || startupState.isPlaybackStarted()
        var lastError: IOException? = null
        for (attempt in 0..MAX_CHUNK_RETRIES) {
            try {
                val innerLen = inner.open(buildChunkSpec(dataSpec, currentPos))
                innerOpen = true
                inner.uri?.let { lastUri = it }
                lastHeaders = inner.responseHeaders
                val cr = parseResponseContentRange(lastHeaders)
                if (cr != null && (cr[2] == C.LENGTH_UNSET.toLong() || cr[2] > currentPos)) {
                    if (cr[0] > currentPos || cr[1] < currentPos) {
                        throw IOException(
                            "Unexpected Content-Range ${cr[0]}-${cr[1]} at offset $currentPos"
                        )
                    }
                    if (cr[0] < currentPos) {
                        skipInnerFully(currentPos - cr[0])
                    }
                    chunkMode = true
                    totalLength = cr[2]
                    chunkRemaining = (cr[1] - currentPos) + 1L
                    val readAheadDisabled =
                        disableReadAheadSupplier != null && disableReadAheadSupplier.getAsBoolean()
                    if (!readAheadDisabled && QuarkRangeReadAhead.applies(dataSpec, cr)) {
                        readAhead = QuarkRangeReadAhead.forProxy(
                            innerFactory,
                            dataSpec,
                            cr,
                            listeners,
                            QuarkRangeReadAhead.etag(lastHeaders)
                        )
                    }
                    return if (totalLength != C.LENGTH_UNSET.toLong()) {
                        totalLength - currentPos
                    } else {
                        C.LENGTH_UNSET.toLong()
                    }
                }
                return innerLen
            } catch (e: IOException) {
                closeInnerQuietly()
                lastError = e
                val maxRetries = resolveOpenMaxRetries(currentPos, started, e)
                if (attempt >= maxRetries || !isRetryableChunkError(e)) {
                    throw e
                }
                sleepRetryBackoff(attempt)
            } catch (e: RuntimeException) {
                closeInnerQuietly()
                throw e
            }
        }
        throw lastError ?: IOException("Chunk open failed")
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!chunkMode) {
            return inner.read(buffer, offset, length)
        }
        if (totalLength != C.LENGTH_UNSET.toLong() && currentPos >= totalLength) {
            return C.RESULT_END_OF_INPUT
        }
        while (true) {
            while (chunkRemaining <= 0L) {
                if (totalLength != C.LENGTH_UNSET.toLong() && currentPos >= totalLength) {
                    return C.RESULT_END_OF_INPUT
                }
                if (!openNextChunk()) {
                    return C.RESULT_END_OF_INPUT
                }
            }
            val toRead = minOf(length.toLong(), chunkRemaining).toInt()
            try {
                val slice = bufferedSlice
                val n = if (slice != null) {
                    slice.read(buffer, offset, toRead)
                } else {
                    inner.read(buffer, offset, toRead)
                }
                if (n == C.RESULT_END_OF_INPUT) {
                    bufferedSlice = null
                    if (totalLength != C.LENGTH_UNSET.toLong() && currentPos >= totalLength) {
                        return C.RESULT_END_OF_INPUT
                    }
                    if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES &&
                        !Thread.currentThread().isInterrupted
                    ) {
                        val attempt = consecutiveReadRecoveries++
                        closeInnerQuietly()
                        chunkRemaining = 0L
                        sleepRetryBackoff(attempt)
                        continue
                    }
                    throw EOFException(
                        "Chunk stream truncated at offset $currentPos (missing $chunkRemaining bytes)"
                    )
                }
                if (n > 0) {
                    consecutiveReadRecoveries = 0
                    currentPos += n
                    chunkRemaining -= n
                    if (chunkRemaining <= 0L) {
                        bufferedSlice = null
                    }
                }
                return n
            } catch (e: IOException) {
                bufferedSlice = null
                if (consecutiveReadRecoveries < MAX_CHUNK_RETRIES && isRetryableChunkError(e)) {
                    val attempt = consecutiveReadRecoveries++
                    closeInnerQuietly()
                    chunkRemaining = 0L
                    sleepRetryBackoff(attempt)
                    continue
                }
                throw e
            }
        }
    }

    override fun getUri(): Uri? {
        val active = if (innerOpen) inner.uri else null
        return active ?: lastUri
    }

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (innerOpen) inner.responseHeaders else lastHeaders

    @Throws(IOException::class)
    override fun close() {
        stopReadAhead()
        chunkMode = false
        chunkRemaining = 0L
        consecutiveReadRecoveries = 0
        closeInner()
    }

    private fun stopReadAhead() {
        readAhead?.close()
        readAhead = null
        bufferedSlice = null
    }

    @Throws(IOException::class)
    private fun openNextChunk(): Boolean {
        bufferedSlice = null
        val ra = readAhead
        if (ra != null) {
            closeInnerQuietly()
            val bytes = ra.take(currentPos)
            if (bytes != null) {
                bufferedSlice = ByteArrayInputStream(bytes)
                chunkRemaining = bytes.size.toLong()
                return true
            }
            stopReadAhead()
        }
        val spec = baseSpec ?: return false
        var lastError: IOException? = null
        for (attempt in 0..MAX_CHUNK_RETRIES) {
            closeInnerQuietly()
            val innerLen: Long
            try {
                innerLen = inner.open(buildChunkSpec(spec, currentPos))
                innerOpen = true
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                closeInnerQuietly()
                if (e.responseCode == 416 &&
                    (totalLength == C.LENGTH_UNSET.toLong() || currentPos >= totalLength)
                ) {
                    return false
                }
                lastError = e
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e
                }
                sleepRetryBackoff(attempt)
                continue
            } catch (e: IOException) {
                closeInnerQuietly()
                lastError = e
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e
                }
                sleepRetryBackoff(attempt)
                continue
            }
            try {
                inner.uri?.let { lastUri = it }
                lastHeaders = inner.responseHeaders
                val cr = parseResponseContentRange(lastHeaders)
                if (cr != null) {
                    if (cr[2] > 0) {
                        totalLength = cr[2]
                    }
                    if (cr[0] > currentPos || cr[1] < currentPos) {
                        throw IOException(
                            "Unexpected Content-Range ${cr[0]}-${cr[1]} at offset $currentPos"
                        )
                    }
                    if (cr[0] < currentPos) {
                        skipInnerFully(currentPos - cr[0])
                    }
                    chunkRemaining = (cr[1] - currentPos) + 1L
                    return chunkRemaining > 0L
                }
                if (innerLen == 0L) {
                    return false
                }
                chunkRemaining = if (innerLen != C.LENGTH_UNSET.toLong()) innerLen else Long.MAX_VALUE
                return true
            } catch (e: IOException) {
                closeInnerQuietly()
                lastError = e
                if (attempt >= MAX_CHUNK_RETRIES || !isRetryableChunkError(e)) {
                    throw e
                }
                sleepRetryBackoff(attempt)
            } catch (e: RuntimeException) {
                closeInnerQuietly()
                throw e
            }
        }
        throw lastError ?: IOException("Next chunk open failed")
    }

    @Throws(IOException::class)
    private fun skipInnerFully(bytesToSkip: Long) {
        if (bytesToSkip <= 0L) return
        val scratch = ByteArray(minOf(16384L, bytesToSkip).toInt())
        var remaining = bytesToSkip
        while (remaining > 0L) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            val n = inner.read(scratch, 0, minOf(scratch.size.toLong(), remaining).toInt())
            if (n == C.RESULT_END_OF_INPUT) {
                throw EOFException("Unexpected EOF skipping $bytesToSkip bytes")
            }
            remaining -= n
        }
    }

    @Throws(IOException::class)
    private fun closeInner() {
        if (innerOpen) {
            innerOpen = false
            inner.close()
        }
    }

    private fun closeInnerQuietly() {
        if (innerOpen) {
            innerOpen = false
            try {
                inner.close()
            } catch (_: IOException) {
            }
        }
    }

    companion object {
        const val HEADER_CHUNKED_CLIENT: String = "X-Movie-Chunked-Client"

        @JvmField
        val MAX_CHUNK_RETRIES: Int = KinoStallRecoveryPolicy.MAX_CHUNK_RETRIES

        @JvmStatic
        fun resolveOpenMaxRetries(position: Long, playbackStarted: Boolean, error: Throwable?): Int =
            KinoStallRecoveryPolicy.resolveOpenMaxRetries(
                position, playbackStarted, MoviePlayer.isSocketTimeout(error)
            )

        @JvmStatic
        fun isRetryableChunkError(error: Throwable?): Boolean {
            if (error == null || Thread.currentThread().isInterrupted) return false
            if (MoviePlayer.isSocketTimeout(error)) return true
            if (error is InterruptedIOException) return false
            if (error is HttpDataSource.InvalidResponseCodeException) {
                return KinoStallRecoveryPolicy.isRetryableHttpCode(error.responseCode)
            }
            return error is IOException
        }

        @Throws(IOException::class)
        private fun sleepRetryBackoff(attempt: Int) {
            val delayMs = KinoStallRecoveryPolicy.computeChunkRetryBackoffMs(attempt)
            try {
                Thread.sleep(delayMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("Interrupted during chunk retry")
            }
        }

        private fun buildChunkSpec(template: DataSpec, offset: Long): DataSpec {
            val reqHeaders = LinkedHashMap<String, String>(template.httpRequestHeaders)
            reqHeaders[HEADER_CHUNKED_CLIENT] = "1"
            reqHeaders["Range"] = "bytes=$offset-"
            return template.buildUpon()
                .setPosition(offset)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(reqHeaders)
                .build()
        }

        @JvmStatic
        fun parseResponseContentRange(responseHeaders: Map<String, @JvmSuppressWildcards List<String>>?): LongArray? {
            if (responseHeaders == null) return null
            for ((k, v) in responseHeaders) {
                if ("Content-Range".equals(k, ignoreCase = true) && !v.isNullOrEmpty()) {
                    val parsed = LocalProxy.parseContentRange(v[0])
                    if (parsed != null) {
                        if (parsed[2] < 0) parsed[2] = C.LENGTH_UNSET.toLong()
                        return parsed
                    }
                }
            }
            return null
        }
    }
}
