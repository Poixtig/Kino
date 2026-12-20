// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.poixtig.kino.media.NetdiskRangeReadAhead
import java.io.IOException
import java.util.Locale

/**
 * Compatibility facade delegating 6-lane parallel HTTP 206 read-ahead to Kotlin structured
 * concurrency engine [NetdiskRangeReadAhead].
 */
internal class QuarkRangeReadAhead @JvmOverloads constructor(
    start: Long,
    limit: Long,
    stride: Int,
    reader: RangeReader,
    maxLanes: Int = NetdiskRangeReadAhead.resolveTier(limit).lanes,
    maxInFlightBytes: Long = NetdiskRangeReadAhead.resolveTier(limit).maxInFlightBytes,
) : AutoCloseable {
    fun interface RangeReader {
        @Throws(IOException::class)
        fun read(start: Long, count: Int): ByteArray?
    }

    private val delegate: NetdiskRangeReadAhead =
        NetdiskRangeReadAhead(start, limit, stride, { s, c -> reader.read(s, c) }, maxLanes, maxInFlightBytes)

    constructor(
        start: Long,
        limit: Long,
        stride: Int,
        maxLanes: Int,
        maxInFlightBytes: Long,
        reader: RangeReader,
    ) : this(start, limit, stride, reader, maxLanes, maxInFlightBytes)

    constructor(
        start: Long,
        limit: Long,
        stride: Int,
        maxLanes: Int,
        reader: RangeReader,
    ) : this(start, limit, stride, reader, maxLanes, NetdiskRangeReadAhead.resolveTier(limit).maxInFlightBytes)

    @Throws(IOException::class)
    fun take(offset: Long): ByteArray? = delegate.take(offset)

    override fun close() {
        delegate.close()
    }

    companion object {
        private val SUPPORTED_DO_PARAMS = setOf(
            "do=quark", "do=uc", "do=ali", "do=alipan", "do=baidu",
            "do=115", "do=pikpak", "do=webdav", "do=pan", "do=cloud",
        )

        @JvmStatic
        fun suitableSlice(total: Long, size: Long): Boolean =
            NetdiskRangeReadAhead.isSuitableSlice(total, size)

        @JvmStatic
        fun applies(spec: DataSpec, range: LongArray): Boolean {
            val uri = spec.uri
            if (spec.httpMethod != DataSpec.HTTP_METHOD_GET ||
                spec.length != C.LENGTH_UNSET.toLong() ||
                !ProxyAddress.isLoopbackHost(uri.host) ||
                range[0] != spec.position ||
                range[1] >= range[2] - 1L
            ) {
                return false
            }
            val size = range[1] - range[0] + 1L
            if (!suitableSlice(range[2], size)) return false
            val path = uri.path
            if (path != null && path.startsWith("/iso/")) return true
            if (path != "/proxy") return false
            val query = uri.encodedQuery ?: return false
            val lower = query.lowercase(Locale.ROOT)
            return lower.split('&').any { it in SUPPORTED_DO_PARAMS }
        }

        @JvmStatic
        fun forProxy(
            factory: DataSource.Factory,
            spec: DataSpec,
            range: LongArray,
            listeners: List<TransferListener>,
            etag: String?,
        ): QuarkRangeReadAhead {
            val snapshot = ArrayList(listeners)
            val tier = NetdiskRangeReadAhead.resolveTier(range[2])
            AppLog.i(
                "RateTier",
                "proxy tier=${tier.name} size=${NetdiskRangeReadAhead.formatBytesGiB(range[2])} " +
                    "lanes=${tier.lanes} window=${tier.maxInFlightBytes / (1024L * 1024L)}MiB",
            )
            return QuarkRangeReadAhead(
                range[1] + 1L,
                range[2],
                (range[1] - range[0] + 1L).toInt(),
                tier.lanes,
                tier.maxInFlightBytes,
            ) { start, count ->
                readProxyRange(factory, spec, snapshot, etag, range[2], start, count)
            }
        }

        @Throws(IOException::class)
        private fun readProxyRange(
            factory: DataSource.Factory,
            spec: DataSpec,
            listeners: List<TransferListener>,
            etag: String?,
            total: Long,
            start: Long,
            count: Int,
        ): ByteArray? {
            val source = factory.createDataSource()
            for (listener in listeners) source.addTransferListener(listener)
            val end = start + count - 1L
            val headers = LinkedHashMap(spec.httpRequestHeaders)
            headers[MoviePlayer.ChunkedProxyDataSource.HEADER_CHUNKED_CLIENT] = "1"
            headers["Range"] = "bytes=$start-$end"
            val slice = spec.buildUpon()
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .setHttpRequestHeaders(headers)
                .build()
            return try {
                source.open(slice)
                val range = MoviePlayer.ChunkedProxyDataSource.parseResponseContentRange(source.responseHeaders)
                if (range == null ||
                    range[0] != start ||
                    range[1] != end ||
                    range[2] != total ||
                    (etag != null && etag != etag(source.responseHeaders))
                ) {
                    return null
                }
                val bytes = ByteArray(count)
                var done = 0
                while (done < count && !Thread.currentThread().isInterrupted) {
                    val n = source.read(bytes, done, count - done)
                    if (n <= 0) return null
                    done += n
                }
                if (done == count) bytes else null
            } finally {
                source.close()
            }
        }

        @JvmStatic
        fun etag(headers: Map<String, List<String>>): String? {
            for ((key, value) in headers) {
                if ("ETag".equals(key, ignoreCase = true) && value.isNotEmpty()) {
                    return value[0]
                }
            }
            return null
        }
    }
}
