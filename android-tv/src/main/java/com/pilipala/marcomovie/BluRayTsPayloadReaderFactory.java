package com.pilipala.marcomovie;

import android.util.SparseArray;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.ParsableByteArray;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.TrackOutput;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.ElementaryStreamReader;
import androidx.media3.extractor.ts.PesReader;
import androidx.media3.extractor.ts.TsExtractor;
import androidx.media3.extractor.ts.TsPayloadReader;

import java.util.Arrays;

/**
 * Extends Media3's {@link DefaultTsPayloadReaderFactory} with Blu-ray HDMV PMT stream types that
 * Media3 otherwise drops:
 * <ul>
 *   <li>{@code 0x83} Dolby TrueHD / Atmos (extracts the interleaved AC-3 5.1 core)</li>
 *   <li>{@code 0x84} / {@code 0xA1} Blu-ray HDMV E-AC-3 (Dolby Digital Plus)</li>
 *   <li>{@code 0x85} / {@code 0x86} / {@code 0xA2} Blu-ray HDMV DTS-HD HR / MA / Express</li>
 *   <li>{@code 0x90} Blu-ray HDMV PGS presentation graphics subtitles</li>
 * </ul>
 */
final class BluRayTsPayloadReaderFactory implements TsPayloadReader.Factory {
    static final int STREAM_TYPE_HDMV_TRUEHD = 0x83;
    static final int STREAM_TYPE_HDMV_EAC3 = 0x84;
    static final int STREAM_TYPE_HDMV_DTS_HD_HR = 0x85;
    static final int STREAM_TYPE_HDMV_DTS_HD_MA = 0x86;
    static final int STREAM_TYPE_HDMV_PGS = 0x90;
    static final int STREAM_TYPE_HDMV_SECONDARY_EAC3 = 0xA1;
    static final int STREAM_TYPE_HDMV_SECONDARY_DTS = 0xA2;

    private final DefaultTsPayloadReaderFactory delegate;
    private final boolean bluRayIsoMode;
    private final boolean safeAudioMode;
    private boolean primaryHevcCreated;

    BluRayTsPayloadReaderFactory(@DefaultTsPayloadReaderFactory.Flags int flags) {
        this(flags, false, false);
    }

    BluRayTsPayloadReaderFactory(
            @DefaultTsPayloadReaderFactory.Flags int flags, boolean bluRayIsoMode) {
        this(flags, bluRayIsoMode, false);
    }

    BluRayTsPayloadReaderFactory(
            @DefaultTsPayloadReaderFactory.Flags int flags,
            boolean bluRayIsoMode,
            boolean safeAudioMode) {
        this.delegate = new DefaultTsPayloadReaderFactory(flags);
        this.bluRayIsoMode = bluRayIsoMode;
        this.safeAudioMode = safeAudioMode;
    }

    @Override
    public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
        return delegate.createInitialPayloadReaders();
    }

    @Override
    @Nullable
    public TsPayloadReader createPayloadReader(int streamType, TsPayloadReader.EsInfo esInfo) {
        // UHD Blu-ray dual-layer Dolby Vision discs advertise a second HEVC stream (PID 0x1015)
        // in the PMT for the 1080p Enhancement Layer. Ignore secondary HEVC tracks in Blu-ray ISO
        // mode so ExoPlayer always binds the primary 4K Base Layer (PID 0x1011) instead of
        // flickering or black-screening on the EL track.
        if (bluRayIsoMode && streamType == TsExtractor.TS_STREAM_TYPE_H265) {
            if (primaryHevcCreated) {
                return null;
            }
            primaryHevcCreated = true;
        }
        TsPayloadReader base = delegate.createPayloadReader(streamType, esInfo);
        if (base != null) {
            return base;
        }
        switch (streamType) {
            case STREAM_TYPE_HDMV_TRUEHD:
                // Blu-ray TrueHD/Atmos (0x83) carries an interleaved AC-3 5.1 core on the same PID.
                // In safeAudioMode (after an FfmpegAudioDecoder NPE), skip 0x83 while preserving
                // all PGS subtitles (0x90), DTS-HD, E-AC-3, and standard AC-3 tracks.
                if (safeAudioMode) {
                    return null;
                }
                return wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_AC3, esInfo));
            case STREAM_TYPE_HDMV_EAC3:
            case STREAM_TYPE_HDMV_SECONDARY_EAC3:
                return wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, esInfo));
            case STREAM_TYPE_HDMV_DTS_HD_HR:
            case STREAM_TYPE_HDMV_DTS_HD_MA:
            case STREAM_TYPE_HDMV_SECONDARY_DTS:
                return wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, esInfo));
            case STREAM_TYPE_HDMV_PGS:
                return new PesReader(
                        new BluRayPgsElementaryStreamReader(
                                esInfo != null ? esInfo.language : null,
                                esInfo != null ? esInfo.getRoleFlags() : 0));
            default:
                return null;
        }
    }

    @Nullable
    private static TsPayloadReader wrapSafe(@Nullable TsPayloadReader delegate) {
        if (delegate == null) return null;
        return new TsPayloadReader() {
            @Override
            public void init(
                    androidx.media3.common.util.TimestampAdjuster timestampAdjuster,
                    ExtractorOutput extractorOutput,
                    TrackIdGenerator idGenerator) {
                delegate.init(timestampAdjuster, extractorOutput, idGenerator);
            }

            @Override
            public void seek() {
                delegate.seek();
            }

            @Override
            public void consume(ParsableByteArray data, @Flags int flags)
                    throws androidx.media3.common.ParserException {
                try {
                    delegate.consume(data, flags);
                } catch (IndexOutOfBoundsException ignored) {
                    // Drop corrupt/interleaved Blu-ray HDMV audio sub-packet safely.
                    data.setPosition(data.limit());
                }
            }
        };
    }

    /**
     * Reassembles Blu-ray HDMV PGS segments ({@code 0x14}..{@code 0x17} terminated by {@code 0x80}
     * END_OF_DISPLAY_SET) from MPEG-TS PES packets into complete display-set samples for Media3's
     * built-in {@code PgsParser}.
     */
    static final class BluRayPgsElementaryStreamReader implements ElementaryStreamReader {
        private static final int SEGMENT_TYPE_END = 0x80;
        private static final int INITIAL_BUFFER_BYTES = 16 * 1024;
        private static final int MAX_DISPLAY_SET_BYTES = 512 * 1024;

        @Nullable private final String language;
        private final int roleFlags;

        @Nullable private TrackOutput output;
        private byte[] pendingBuf = new byte[INITIAL_BUFFER_BYTES];
        private int pendingLength = 0;
        private long pendingTimeUs = C.TIME_UNSET;
        private final ParsableByteArray sampleScratch = new ParsableByteArray();

        BluRayPgsElementaryStreamReader(@Nullable String language, int roleFlags) {
            this.language = language;
            this.roleFlags = roleFlags;
        }

        @Override
        public void seek() {
            pendingLength = 0;
            pendingTimeUs = C.TIME_UNSET;
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            idGenerator.generateNewId();
            output = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_TEXT);
            output.format(
                    new Format.Builder()
                            .setId(idGenerator.getFormatId())
                            .setSampleMimeType(MimeTypes.APPLICATION_PGS)
                            .setLanguage(language)
                            .setRoleFlags(roleFlags)
                            .build());
        }

        @Override
        public void packetStarted(long pesTimeUs, @TsPayloadReader.Flags int flags) {
            if (pesTimeUs != C.TIME_UNSET && (pendingLength == 0 || pendingTimeUs == C.TIME_UNSET)) {
                pendingTimeUs = pesTimeUs;
            }
        }

        @Override
        public void consume(ParsableByteArray data) {
            int bytesAvailable = data.bytesLeft();
            if (bytesAvailable <= 0) {
                return;
            }
            if (pendingLength + bytesAvailable > MAX_DISPLAY_SET_BYTES) {
                // Corrupt or unframed stream guard: drop oversized buffer before appending.
                pendingLength = 0;
                if (bytesAvailable > MAX_DISPLAY_SET_BYTES) {
                    data.skipBytes(bytesAvailable);
                    return;
                }
            }
            ensureCapacity(pendingLength + bytesAvailable);
            data.readBytes(pendingBuf, pendingLength, bytesAvailable);
            pendingLength += bytesAvailable;
            flushCompleteDisplaySets();
        }

        @Override
        public void packetFinished() {
            flushCompleteDisplaySets();
        }

        @Override
        public void endOfInputReached() {
            flushCompleteDisplaySets();
        }

        private void ensureCapacity(int required) {
            if (pendingBuf.length >= required) {
                return;
            }
            int nextSize = Math.max(pendingBuf.length * 2, required);
            if (nextSize > MAX_DISPLAY_SET_BYTES) {
                nextSize = MAX_DISPLAY_SET_BYTES;
            }
            pendingBuf = Arrays.copyOf(pendingBuf, nextSize);
        }

        private void flushCompleteDisplaySets() {
            int pos = 0;
            while (pos + 3 <= pendingLength) {
                int segType = pendingBuf[pos] & 0xFF;
                int segLen =
                        ((pendingBuf[pos + 1] & 0xFF) << 8) | (pendingBuf[pos + 2] & 0xFF);
                int nextPos = pos + 3 + segLen;
                if (nextPos > pendingLength) {
                    break;
                }
                pos = nextPos;
                if (segType == SEGMENT_TYPE_END) {
                    if (output != null && pendingTimeUs != C.TIME_UNSET) {
                        sampleScratch.reset(pendingBuf, pos);
                        output.sampleData(sampleScratch, pos);
                        output.sampleMetadata(
                                pendingTimeUs, C.BUFFER_FLAG_KEY_FRAME, pos, 0, null);
                    }
                    int remaining = pendingLength - pos;
                    if (remaining > 0) {
                        System.arraycopy(pendingBuf, pos, pendingBuf, 0, remaining);
                    }
                    pendingLength = remaining;
                    pendingTimeUs = C.TIME_UNSET;
                    pos = 0;
                }
            }
        }
    }
}
