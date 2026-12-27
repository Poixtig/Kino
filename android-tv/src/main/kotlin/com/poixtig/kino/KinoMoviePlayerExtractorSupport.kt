// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import com.poixtig.kino.media.KinoIsoEngine
import java.net.URL

/**
 * Media3 extractor factory wrapping (disguised-MP3 reordering + Blu-ray TS injection) and bounded
 * media MIME sniffing extracted from [MoviePlayer].
 */
internal object KinoMoviePlayerExtractorSupport {

    @JvmStatic
    fun wrapDisguisedMp3Extractors(
        base: DefaultExtractorsFactory,
        tsFlags: Int,
        preferBluRayTs: Boolean,
        bluRayAudioFallbackLevel: Int,
        multiPmtBluRay: Boolean,
        isoSeekIndex: KinoIsoEngine.IsoSeekIndex?,
    ): ExtractorsFactory {
        return object : ExtractorsFactory {
            private var textTrackTranscodingEnabled = true
            private var subtitleParserFactory: SubtitleParser.Factory =
                KinoMultiObjectPgsParser.wrapParserFactory(DefaultSubtitleParserFactory()).also {
                    base.setSubtitleParserFactory(it)
                }

            @Suppress("OVERRIDE_DEPRECATION")
            override fun experimentalSetTextTrackTranscodingEnabled(
                enabled: Boolean,
            ): ExtractorsFactory {
                textTrackTranscodingEnabled = enabled
                base.experimentalSetTextTrackTranscodingEnabled(enabled)
                return this
            }

            override fun setSubtitleParserFactory(
                factory: SubtitleParser.Factory,
            ): ExtractorsFactory {
                val wrapped = KinoMultiObjectPgsParser.wrapParserFactory(factory)
                subtitleParserFactory = wrapped
                base.setSubtitleParserFactory(wrapped)
                return this
            }

            override fun createExtractors(): Array<Extractor> {
                val baseList =
                    KinoBluRaySeekSupport.injectBluRayTsExtractor(
                        KinoBluRaySeekSupport.reorderDisguisedMp3Extractors(base.createExtractors()),
                        tsFlags,
                        preferBluRayTs,
                        bluRayAudioFallbackLevel,
                        multiPmtBluRay,
                        textTrackTranscodingEnabled,
                        subtitleParserFactory,
                        isoSeekIndex,
                    ) ?: emptyArray()
                return KinoTrueHdSeamRepairFilter.wrapExtractors(KinoDolbyVisionBitstreamFilter.wrapExtractors(baseList))
            }

            override fun createExtractors(
                uri: Uri,
                responseHeaders: Map<String, List<String>>,
            ): Array<Extractor> {
                val baseList =
                    KinoBluRaySeekSupport.injectBluRayTsExtractor(
                        KinoBluRaySeekSupport.reorderDisguisedMp3Extractors(
                            base.createExtractors(uri, responseHeaders)
                        ),
                        tsFlags,
                        preferBluRayTs,
                        bluRayAudioFallbackLevel,
                        multiPmtBluRay,
                        textTrackTranscodingEnabled,
                        subtitleParserFactory,
                        isoSeekIndex,
                    ) ?: emptyArray()
                return KinoTrueHdSeamRepairFilter.wrapExtractors(KinoDolbyVisionBitstreamFilter.wrapExtractors(baseList))
            }
        }
    }

    @JvmStatic
    fun sniffMime(
        context: Context,
        address: Uri?,
        requestHeaders: Map<String, String>?,
        scope: RequestScope?,
    ): String? {
        if (address == null || (scope != null && scope.cancelled)) return null
        return try {
            val scheme = address.scheme
            if ("file".equals(scheme, ignoreCase = true) ||
                "content".equals(scheme, ignoreCase = true)
            ) {
                val signal = CancellationSignal()
                val cancel = Runnable { signal.cancel() }
                RequestScope.onCancel(cancel)
                try {
                    context.contentResolver.openAssetFileDescriptor(address, "r", signal).use { fd ->
                        if (fd == null || fd.parcelFileDescriptor.statSize < 0) return null
                        fd.createInputStream().use { stream ->
                            return MediaContentProbe.probeFile(stream)
                        }
                    }
                } finally {
                    RequestScope.offCancel(cancel)
                }
            }
            val probeHeaders = LinkedHashMap<String, String>()
            if (requestHeaders != null) {
                probeHeaders.putAll(requestHeaders)
            }
            if (ProxyAddress.isLoopbackHost(address.host)) {
                probeHeaders[MoviePlayerChunkedDataSource.HEADER_CHUNKED_CLIENT] = "1"
            }
            MediaContentProbe.probe(
                URL(address.toString()),
                probeHeaders,
                MoviePlayer.defaultUserAgent(context),
                scope,
            )
        } catch (_: Exception) {
            null
        }
    }
}
