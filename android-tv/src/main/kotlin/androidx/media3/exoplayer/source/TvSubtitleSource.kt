// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package androidx.media3.exoplayer.source

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Consumer
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.IndexSeekMap
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.text.CuesWithTiming
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import androidx.media3.extractor.text.SubtitleParser
import java.io.IOException
import kotlin.math.max

/**
 * Preserves the final cue's duration for TV sideloaded subtitles. Media3's package-private
 * single-track preparation publishes the format without opening an unselected subtitle.
 */
@UnstableApi
object TvSubtitleSource {
    @JvmStatic
    fun create(
        factory: DefaultMediaSourceFactory,
        data: DataSource.Factory,
        item: MediaItem,
    ): MediaSource {
        val local = item.localConfiguration ?: return factory.createMediaSource(item)
        val subtitles = local.subtitleConfigurations
        if (subtitles.isEmpty()) return factory.createMediaSource(item)
        val parsers = DefaultSubtitleParserFactory()
        val fallback = ArrayList<MediaItem.SubtitleConfiguration>()
        val sources = ArrayList<MediaSource>()
        for (subtitle in subtitles) {
            val format = Format.Builder()
                .setSampleMimeType(subtitle.mimeType)
                .setLanguage(subtitle.language)
                .setSelectionFlags(subtitle.selectionFlags)
                .setRoleFlags(subtitle.roleFlags)
                .setLabel(subtitle.label)
                .setId(subtitle.id)
                .build()
            if (!parsers.supportsFormat(format)) {
                fallback.add(subtitle)
                continue
            }
            val cueFormat = format.buildUpon()
                .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
                .setCodecs(format.sampleMimeType)
                .setCueReplacementBehavior(parsers.getCueReplacementBehavior(format))
                .build()
            sources.add(
                ProgressiveMediaSource.Factory(
                    data,
                    ExtractorsFactory { arrayOf<Extractor>(DurationExtractor(parsers.create(format))) },
                )
                    .enableLazyLoadingWithSingleTrack(SubtitleExtractor.TRACK_ID, cueFormat)
                    .createMediaSource(MediaItem.fromUri(subtitle.uri)),
            )
        }
        if (sources.isEmpty()) return factory.createMediaSource(item)
        sources.add(0, factory.createMediaSource(item.buildUpon().setSubtitleConfigurations(fallback).build()))
        return MergingMediaSource(*sources.toTypedArray())
    }

    internal class DurationParser(private val delegate: SubtitleParser) : SubtitleParser {
        @JvmField var durationUs: Long = 0L
        @JvmField var unknown: Boolean = false

        override fun parse(
            data: ByteArray,
            offset: Int,
            length: Int,
            options: SubtitleParser.OutputOptions,
            output: Consumer<CuesWithTiming>,
        ) {
            delegate.parse(data, offset, length, options) { cues ->
                val end = finiteEnd(cues.startTimeUs, cues.durationUs)
                if (end == C.TIME_UNSET) {
                    unknown = true
                } else {
                    durationUs = max(durationUs, end)
                }
                output.accept(cues)
            }
        }

        override fun getCueReplacementBehavior(): Int = delegate.cueReplacementBehavior

        override fun reset() {
            delegate.reset()
            durationUs = 0L
            unknown = false
        }
    }

    @JvmStatic
    internal fun finiteEnd(startUs: Long, durationUs: Long): Long {
        if (startUs == C.TIME_UNSET || durationUs == C.TIME_UNSET || durationUs < 0L ||
            startUs > Long.MAX_VALUE - durationUs
        ) {
            return C.TIME_UNSET
        }
        return max(0L, startUs + durationUs)
    }

    private class DurationExtractor private constructor(private val parser: DurationParser) :
        SubtitleExtractor(parser, null) {
        private var output: ExtractorOutput? = null

        constructor(parser: SubtitleParser) : this(DurationParser(parser))

        override fun init(output: ExtractorOutput) {
            this.output = output
            super.init(output)
        }

        @Throws(IOException::class)
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            val result = super.read(input, seekPosition)
            if (result == Extractor.RESULT_END_OF_INPUT) {
                output?.seekMap(
                    IndexSeekMap(
                        longArrayOf(0L),
                        longArrayOf(0L),
                        if (parser.unknown) Long.MAX_VALUE else parser.durationUs,
                    ),
                )
            }
            return result
        }
    }
}
