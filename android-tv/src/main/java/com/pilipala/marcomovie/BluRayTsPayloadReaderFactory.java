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
    static final int STREAM_TYPE_HDMV_LPCM = 0x80;
    static final int STREAM_TYPE_HDMV_TRUEHD = 0x83;
    static final int STREAM_TYPE_HDMV_EAC3 = 0x84;
    static final int STREAM_TYPE_HDMV_DTS_HD_HR = 0x85;
    static final int STREAM_TYPE_HDMV_DTS_HD_MA = 0x86;
    static final int STREAM_TYPE_HDMV_PGS = 0x90;
    static final int STREAM_TYPE_HDMV_SECONDARY_EAC3 = 0xA1;
    static final int STREAM_TYPE_HDMV_SECONDARY_DTS = 0xA2;

    static final int PGS_FLAG_FORCED = 1;
    static final int PGS_FLAG_EFFECTS = 2;
    static final int PGS_FLAG_BILINGUAL_MULTILINE = 4;
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> PGS_FEATURE_HINTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    static void clearPgsFeatureHints() {
        PGS_FEATURE_HINTS.clear();
    }

    static int getPgsFeatureFlags(@Nullable String formatId) {
        if (formatId == null || formatId.isEmpty()) return 0;
        Integer flags = PGS_FEATURE_HINTS.get(formatId);
        return flags != null ? flags : 0;
    }

    static String describePgsFeatures(@Nullable String formatId) {
        int flags = getPgsFeatureFlags(formatId);
        if (flags == 0) return "";
        StringBuilder sb = new StringBuilder();
        if ((flags & PGS_FLAG_EFFECTS) != 0) sb.append("特效");
        if ((flags & PGS_FLAG_BILINGUAL_MULTILINE) != 0) {
            if (sb.length() > 0) sb.append("·");
            sb.append("多行/双语");
        }
        return sb.toString();
    }

    private final DefaultTsPayloadReaderFactory delegate;
    private final boolean bluRayIsoMode;
    /**
     * 0 = full HDMV audio (incl. 0x80 LPCM), 1 = skip 0x83 TrueHD,
     * 2 = skip HDMV ext audio (0x80/0x83/0x84/0x85/0x86),
     * 3 = emergency single primary audio track only (breaks silent secondary AC-3 deadlocks).
     */
    private final int audioFallbackLevel;
    private boolean primaryHevcCreated;
    private boolean primaryAvcCreated;
    private int createdAudioTracks;
    private int createdPgsTracks;
    private final StringBuilder pmtTypesLog = new StringBuilder();
    private boolean pmtLogged;
    private static volatile String lastPmtSummary = "";

    static String getLastPmtSummary() {
        return lastPmtSummary;
    }

    static void clearLastPmtSummary() {
        lastPmtSummary = "";
    }

    private void recordPmtMapping(int streamType, String mapped) {
        if (!bluRayIsoMode) return;
        if (pmtTypesLog.length() < 320) {
            if (pmtTypesLog.length() > 0) pmtTypesLog.append(',');
            pmtTypesLog
                    .append("0x")
                    .append(Integer.toHexString(streamType).toUpperCase(java.util.Locale.US))
                    .append("->")
                    .append(mapped);
            lastPmtSummary = "lvl=" + audioFallbackLevel + " [" + pmtTypesLog + "]";
        }
        if (!pmtLogged && (streamType == STREAM_TYPE_HDMV_PGS || pmtTypesLog.length() >= 96)) {
            pmtLogged = true;
            AppLog.i("IsoPmt", "types=[" + pmtTypesLog + "] lvl=" + audioFallbackLevel);
            com.poixtig.kino.media.KinoIsoEngine.onIsoPmtParsed();
        }
    }

    private static String readerLabel(@Nullable TsPayloadReader reader) {
        if (reader == null) return "null";
        String name = reader.getClass().getSimpleName();
        return name.isEmpty() ? "Wrapped" : name;
    }

    BluRayTsPayloadReaderFactory(@DefaultTsPayloadReaderFactory.Flags int flags) {
        this(flags, false, 0);
    }

    BluRayTsPayloadReaderFactory(
            @DefaultTsPayloadReaderFactory.Flags int flags, boolean bluRayIsoMode) {
        this(flags, bluRayIsoMode, 0);
    }

    BluRayTsPayloadReaderFactory(
            @DefaultTsPayloadReaderFactory.Flags int flags,
            boolean bluRayIsoMode,
            boolean safeAudioMode) {
        this(flags, bluRayIsoMode, safeAudioMode ? 1 : 0);
    }

    BluRayTsPayloadReaderFactory(
            @DefaultTsPayloadReaderFactory.Flags int flags,
            boolean bluRayIsoMode,
            int audioFallbackLevel) {
        this.delegate = new DefaultTsPayloadReaderFactory(flags);
        this.bluRayIsoMode = bluRayIsoMode;
        this.audioFallbackLevel = Math.max(0, audioFallbackLevel);
    }

    @Override
    public SparseArray<TsPayloadReader> createInitialPayloadReaders() {
        return delegate.createInitialPayloadReaders();
    }

    private static boolean isBluRayHdmvStreamType(int streamType) {
        switch (streamType) {
            case STREAM_TYPE_HDMV_LPCM:
            case STREAM_TYPE_HDMV_TRUEHD:
            case STREAM_TYPE_HDMV_EAC3:
            case STREAM_TYPE_HDMV_DTS_HD_HR:
            case STREAM_TYPE_HDMV_DTS_HD_MA:
            case STREAM_TYPE_HDMV_PGS:
            case STREAM_TYPE_HDMV_SECONDARY_EAC3:
            case STREAM_TYPE_HDMV_SECONDARY_DTS:
                return true;
            default:
                return false;
        }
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
                recordPmtMapping(streamType, "SKIP(el_hevc)");
                return null;
            }
            primaryHevcCreated = true;
        }
        if (bluRayIsoMode && streamType == TsExtractor.TS_STREAM_TYPE_H264) {
            if (primaryAvcCreated) {
                recordPmtMapping(streamType, "SKIP(sec_avc)");
                return null;
            }
            primaryAvcCreated = true;
        }
        // CRITICAL (v0.1.62): In Blu-ray ISO mode, intercept HDMV stream types BEFORE Media3's
        // DefaultTsPayloadReaderFactory! Media3 maps 0x80 (TS_STREAM_TYPE_DC2_H262) to H262Reader
        // (MPEG-2 video!) and 0x86 to SCTE-35 splice info. Delegating 0x80 to Media3 creates a
        // phantom MPEG-2 video SampleQueue on LPCM audio PIDs that never emits format(), permanently
        // deadlocking ProgressiveMediaPeriod.maybeFinishPrepare() until 128MiB fills -> StuckPlayer.
        if (bluRayIsoMode && isBluRayHdmvStreamType(streamType)) {
            return createHdmvPayloadReader(streamType, esInfo);
        }
        boolean isStandardAudio =
                streamType == TsExtractor.TS_STREAM_TYPE_AC3
                        || streamType == TsExtractor.TS_STREAM_TYPE_E_AC3
                        || streamType == TsExtractor.TS_STREAM_TYPE_DTS
                        || streamType == TsExtractor.TS_STREAM_TYPE_AAC_ADTS
                        || streamType == TsExtractor.TS_STREAM_TYPE_AAC_LATM
                        || streamType == TsExtractor.TS_STREAM_TYPE_MPA
                        || streamType == TsExtractor.TS_STREAM_TYPE_MPA_LSF;
        if (isStandardAudio) {
            int maxAudio = audioFallbackLevel >= 3 ? 1 : (audioFallbackLevel >= 2 ? 2 : Integer.MAX_VALUE);
            if (createdAudioTracks >= maxAudio) {
                recordPmtMapping(streamType, "SKIP(cap=" + maxAudio + ")");
                return null;
            }
            TsPayloadReader baseAudio = delegate.createPayloadReader(streamType, esInfo);
            if (baseAudio != null) {
                createdAudioTracks++;
            }
            recordPmtMapping(streamType, baseAudio != null ? "StdAudio" : "null");
            return baseAudio;
        }
        TsPayloadReader base = delegate.createPayloadReader(streamType, esInfo);
        if (base != null) {
            String lbl =
                    streamType == TsExtractor.TS_STREAM_TYPE_H264
                            ? "H264"
                            : streamType == TsExtractor.TS_STREAM_TYPE_H265
                                    ? "H265"
                                    : streamType == TsExtractor.TS_STREAM_TYPE_H262
                                            ? "H262"
                                            : readerLabel(base);
            recordPmtMapping(streamType, lbl);
            return base;
        }
        return createHdmvPayloadReader(streamType, esInfo);
    }

    @Nullable
    private TsPayloadReader createHdmvPayloadReader(int streamType, TsPayloadReader.EsInfo esInfo) {
        int maxHdmvAudio = audioFallbackLevel >= 3 ? 1 : (audioFallbackLevel >= 2 ? 2 : Integer.MAX_VALUE);
        switch (streamType) {
            case STREAM_TYPE_HDMV_LPCM:
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(lpcm_lvl=" + audioFallbackLevel + ")");
                    return null;
                }
                createdAudioTracks++;
                recordPmtMapping(streamType, "BluRayLpcm");
                return new PesReader(
                        new BluRayLpcmElementaryStreamReader(
                                esInfo != null ? esInfo.language : null,
                                esInfo != null ? esInfo.getRoleFlags() : 0));
            case STREAM_TYPE_HDMV_TRUEHD:
                // Blu-ray TrueHD/Atmos (0x83) interleaves TrueHD (PES sub-stream 0x72) and
                // AC-3 5.1 core (PES sub-stream 0x76 per FFmpeg mpegts.c) on the same PID.
                // Filter strictly to 0x76 so Ac3Reader never ingests TrueHD MLP bytes.
                if (audioFallbackLevel >= 1 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(thd_lvl=" + audioFallbackLevel + ")");
                    return null;
                }
                TsPayloadReader thdReader =
                        wrapTrueHdAc3Core(
                                delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_AC3, esInfo));
                if (thdReader != null) createdAudioTracks++;
                recordPmtMapping(streamType, thdReader != null ? "TrueHdAc3Core" : "null");
                return thdReader;
            case STREAM_TYPE_HDMV_EAC3:
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(eac3_lvl=" + audioFallbackLevel + ")");
                    return null;
                }
                TsPayloadReader eac3Reader =
                        wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, esInfo));
                if (eac3Reader != null) createdAudioTracks++;
                recordPmtMapping(streamType, eac3Reader != null ? "HdmvEac3" : "null");
                return eac3Reader;
            case STREAM_TYPE_HDMV_SECONDARY_EAC3:
                // BonusView PiP secondary audio (0xA1) is often silent at movie start; registering
                // a SampleQueue for it in Blu-ray ISO mode can stall maybeFinishPrepare() at 144MiB.
                if (bluRayIsoMode || audioFallbackLevel >= 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(sec_eac3)");
                    return null;
                }
                TsPayloadReader secEac3 =
                        wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_E_AC3, esInfo));
                if (secEac3 != null) createdAudioTracks++;
                recordPmtMapping(streamType, secEac3 != null ? "SecEac3" : "null");
                return secEac3;
            case STREAM_TYPE_HDMV_DTS_HD_HR:
            case STREAM_TYPE_HDMV_DTS_HD_MA:
                // At lvl=2, skip DTS-HD so standard AC-3 (0x81) tracks aren't crowded out
                // on multi-track discs where 0x86 appears before 0x81 in the PMT.
                // At lvl>=3 (emergency single-track mode), allow 1 primary track if needed.
                if (audioFallbackLevel == 2 || createdAudioTracks >= maxHdmvAudio) {
                    recordPmtMapping(streamType, "SKIP(dtshd_lvl=" + audioFallbackLevel + ")");
                    return null;
                }
                TsPayloadReader dtsReader =
                        wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, esInfo));
                if (dtsReader != null) createdAudioTracks++;
                recordPmtMapping(streamType, dtsReader != null ? "DtsHd" : "null");
                return dtsReader;
            case STREAM_TYPE_HDMV_SECONDARY_DTS:
                if (bluRayIsoMode || audioFallbackLevel >= 2) {
                    recordPmtMapping(streamType, "SKIP(sec_dts)");
                    return null;
                }
                TsPayloadReader secDts =
                        wrapSafe(delegate.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, esInfo));
                recordPmtMapping(streamType, secDts != null ? "SecDts" : "null");
                return secDts;
            case STREAM_TYPE_HDMV_PGS:
                if (audioFallbackLevel >= 3 && createdPgsTracks >= 2) {
                    recordPmtMapping(streamType, "SKIP(pgs_cap)");
                    return null;
                }
                createdPgsTracks++;
                recordPmtMapping(streamType, "BluRayPgs#" + createdPgsTracks);
                return new PesReader(
                        new BluRayPgsElementaryStreamReader(
                                esInfo != null ? esInfo.language : null,
                                esInfo != null ? esInfo.getRoleFlags() : 0));
            default:
                recordPmtMapping(streamType, "SKIP(unknown)");
                return null;
        }
    }

    @Nullable
    private static TsPayloadReader wrapTrueHdAc3Core(@Nullable TsPayloadReader delegate) {
        if (delegate == null) return null;
        return new TsPayloadReader() {
            private boolean passCurrentPes = false;

            @Override
            public void init(
                    androidx.media3.common.util.TimestampAdjuster timestampAdjuster,
                    ExtractorOutput extractorOutput,
                    TrackIdGenerator idGenerator) {
                delegate.init(timestampAdjuster, extractorOutput, idGenerator);
            }

            @Override
            public void seek() {
                passCurrentPes = false;
                delegate.seek();
            }

            @Override
            public void consume(ParsableByteArray data, @Flags int flags)
                    throws androidx.media3.common.ParserException {
                if ((flags & FLAG_PAYLOAD_UNIT_START_INDICATOR) != 0) {
                    passCurrentPes = (parseHdmvSubStreamId(data) == 0x76);
                }
                if (!passCurrentPes) {
                    data.setPosition(data.limit());
                    return;
                }
                try {
                    delegate.consume(data, flags);
                } catch (IndexOutOfBoundsException ignored) {
                    data.setPosition(data.limit());
                }
            }
        };
    }

    /**
     * Extracts the Blu-ray HDMV PES extension sub-stream ID without advancing {@code data}.
     * Returns {@code 0x76} for AC-3 5.1 core (or standard {@code 0xBD} AC-3), {@code 0x72} for
     * TrueHD MLP, or {@code -1} if unrecognized.
     */
    private static int parseHdmvSubStreamId(ParsableByteArray data) {
        int start = data.getPosition();
        int limit = data.limit();
        if (limit - start < 9) return -1;
        byte[] b = data.getData();
        if ((b[start] & 0xFF) != 0x00
                || (b[start + 1] & 0xFF) != 0x00
                || (b[start + 2] & 0xFF) != 0x01) {
            return -1;
        }
        int streamId = b[start + 3] & 0xFF;
        if (streamId == 0xBD) {
            return 0x76;
        }
        if (streamId != 0xFD) {
            return -1;
        }
        int flags2 = b[start + 7] & 0xFF;
        int headerLen = b[start + 8] & 0xFF;
        int headerEnd = start + 9 + headerLen;
        if ((flags2 & 0x01) == 0 || headerEnd > limit) {
            return -1;
        }
        int p = start + 9;
        int ptsDts = (flags2 >> 6) & 0x03;
        if (ptsDts == 2) p += 5;
        else if (ptsDts == 3) p += 10;
        if ((flags2 & 0x20) != 0) p += 6;
        if ((flags2 & 0x10) != 0) p += 3;
        if ((flags2 & 0x08) != 0) p += 1;
        if ((flags2 & 0x04) != 0) p += 1;
        if ((flags2 & 0x02) != 0) p += 2;
        if (p >= headerEnd) return -1;
        int extFlags = b[p++] & 0xFF;
        if ((extFlags & 0x80) != 0) p += 16;
        if ((extFlags & 0x40) != 0) {
            if (p >= headerEnd) return -1;
            int packLen = b[p++] & 0xFF;
            p += packLen;
        }
        if ((extFlags & 0x20) != 0) p += 2;
        if ((extFlags & 0x10) != 0) p += 2;
        if ((extFlags & 0x01) == 0 || p + 2 > headerEnd) return -1;
        int extFieldLen = b[p++] & 0x7F;
        if (extFieldLen < 1 || p >= headerEnd) return -1;
        return b[p] & 0x7F;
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

        @Nullable private String formatId;
        @Nullable private TrackOutput output;
        private byte[] pendingBuf = new byte[INITIAL_BUFFER_BYTES];
        private int pendingLength = 0;
        private long pendingTimeUs = C.TIME_UNSET;
        private int sniffedDisplaySets = 0;
        private int detectedFeatureFlags = 0;
        private int lastVideoHeight = 1080;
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
            formatId = idGenerator.getFormatId();
            output = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_TEXT);
            output.format(
                    new Format.Builder()
                            .setId(formatId)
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


        private void sniffPgsSegmentHeader(int segType, int off, int len) {
            if (formatId == null) return;
            int found = 0;
            if (segType == 0x16 && len >= 11) {
                // PCS: only inspect standard forced_on_flag (0x40); avoid speculative bilingual/effects tags.
                int vh = ((pendingBuf[off + 2] & 0xFF) << 8) | (pendingBuf[off + 3] & 0xFF);
                if (vh >= 480 && vh <= 2160) lastVideoHeight = vh;
                int numObj = pendingBuf[off + 10] & 0xFF;
                int p = off + 11;
                int end = off + len;
                for (int i = 0; i < numObj && p + 8 <= end; i++) {
                    int flags = pendingBuf[p + 3] & 0xFF;
                    boolean cropped = (flags & 0x80) != 0;
                    if ((flags & 0x40) != 0) {
                        found |= PGS_FLAG_FORCED;
                    }
                    p += cropped ? 16 : 8;
                }
            }
            if (found != 0) {
                int merged = detectedFeatureFlags | found;
                if (merged != detectedFeatureFlags) {
                    detectedFeatureFlags = merged;
                    PGS_FEATURE_HINTS.put(formatId, merged);
                }
            }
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
                if (sniffedDisplaySets < 16 && segLen > 0) {
                    sniffPgsSegmentHeader(segType, pos + 3, segLen);
                }
                pos = nextPos;
                if (segType == SEGMENT_TYPE_END) {
                    if (sniffedDisplaySets < 16 && pos > 3) {
                        sniffedDisplaySets++;
                    }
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
    /**
     * Parses Blu-ray HDMV LPCM ({@code 0x80}) PES packets by stripping the 4-byte BD-LPCM header
     * and emitting standard big-endian PCM samples to Media3's raw audio pipeline.
     */
    static final class BluRayLpcmElementaryStreamReader implements ElementaryStreamReader {
        @Nullable private final String language;
        private final int roleFlags;
        @Nullable private String formatId;
        @Nullable private TrackOutput output;
        private boolean formatSent;
        private boolean headerParsed;
        private final byte[] headerBuf = new byte[4];
        private int headerPos;
        private long packetTimeUs = C.TIME_UNSET;
        private int packetSampleBytes;
        private int channelCount = 2;
        private int sampleRate = 48000;
        private int pcmEncoding = C.ENCODING_PCM_16BIT_BIG_ENDIAN;

        BluRayLpcmElementaryStreamReader(@Nullable String language, int roleFlags) {
            this.language = language;
            this.roleFlags = roleFlags;
        }

        @Override
        public void seek() {
            headerParsed = false;
            headerPos = 0;
            packetTimeUs = C.TIME_UNSET;
            packetSampleBytes = 0;
        }

        @Override
        public void createTracks(
                ExtractorOutput extractorOutput, TsPayloadReader.TrackIdGenerator idGenerator) {
            idGenerator.generateNewId();
            formatId = idGenerator.getFormatId();
            output = extractorOutput.track(idGenerator.getTrackId(), C.TRACK_TYPE_AUDIO);
            output.format(
                    new Format.Builder()
                            .setId(formatId)
                            .setSampleMimeType(MimeTypes.AUDIO_RAW)
                            .setChannelCount(channelCount)
                            .setSampleRate(sampleRate)
                            .setPcmEncoding(pcmEncoding)
                            .setLanguage(language)
                            .setRoleFlags(roleFlags)
                            .build());
        }

        @Override
        public void packetStarted(long pesTimeUs, @TsPayloadReader.Flags int flags) {
            if (packetSampleBytes > 0) {
                packetFinished();
            }
            headerParsed = false;
            headerPos = 0;
            packetSampleBytes = 0;
            if (pesTimeUs != C.TIME_UNSET) {
                packetTimeUs = pesTimeUs;
            }
        }

        @Override
        public void consume(ParsableByteArray data) {
            if (output == null) {
                data.setPosition(data.limit());
                return;
            }
            if (!headerParsed) {
                int need = 4 - headerPos;
                int avail = Math.min(need, data.bytesLeft());
                if (avail <= 0) return;
                data.readBytes(headerBuf, headerPos, avail);
                headerPos += avail;
                if (headerPos < 4) return;
                headerParsed = true;
                int chCode = (headerBuf[2] & 0xF0) >>> 4;
                int srCode = headerBuf[2] & 0x0F;
                int bpsCode = (headerBuf[3] & 0xC0) >>> 6;
                int parsedCh = mapLpcmChannels(chCode);
                // Blu-ray HDMV LPCM pads odd channel layouts (1/3/5/7ch) with a silent channel
                // to an even channel count (2/4/6/8ch) in the bitstream; align so AudioTrack
                // frame size always divides the PES payload evenly.
                if ((parsedCh & 1) == 1) {
                    parsedCh += 1;
                }
                int parsedSr = srCode == 4 ? 96000 : srCode == 5 ? 192000 : 48000;
                // bpsCode: 1=16-bit, 2=20-bit (packed in 24-bit big-endian), 3=24-bit.
                int parsedEnc =
                        (bpsCode == 2 || bpsCode == 3)
                                ? C.ENCODING_PCM_24BIT_BIG_ENDIAN
                                : C.ENCODING_PCM_16BIT_BIG_ENDIAN;
                if (!formatSent
                        || parsedCh != channelCount
                        || parsedSr != sampleRate
                        || parsedEnc != pcmEncoding) {
                    channelCount = parsedCh;
                    sampleRate = parsedSr;
                    pcmEncoding = parsedEnc;
                    formatSent = true;
                    output.format(
                            new Format.Builder()
                                    .setId(formatId)
                                    .setSampleMimeType(MimeTypes.AUDIO_RAW)
                                    .setChannelCount(channelCount)
                                    .setSampleRate(sampleRate)
                                    .setPcmEncoding(pcmEncoding)
                                    .setLanguage(language)
                                    .setRoleFlags(roleFlags)
                                    .build());
                }
            }
            int remaining = data.bytesLeft();
            if (remaining > 0) {
                output.sampleData(data, remaining);
                packetSampleBytes += remaining;
            }
        }

        @Override
        public void packetFinished() {
            if (output != null && packetSampleBytes > 0 && packetTimeUs != C.TIME_UNSET) {
                output.sampleMetadata(
                        packetTimeUs, C.BUFFER_FLAG_KEY_FRAME, packetSampleBytes, 0, null);
                packetSampleBytes = 0;
            }
        }

        @Override
        public void endOfInputReached() {
            packetFinished();
        }

        private static int mapLpcmChannels(int code) {
            switch (code) {
                case 1: return 1;
                case 3: return 2;
                case 4:
                case 5: return 3;
                case 6:
                case 7: return 4;
                case 8: return 5;
                case 9: return 6;
                case 10: return 7;
                case 11: return 8;
                default: return 2;
            }
        }
    }
}

