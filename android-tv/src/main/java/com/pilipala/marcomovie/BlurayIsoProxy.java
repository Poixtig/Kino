// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.net.Uri;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-download Blu-ray (UDF 2.50 / BDMV MPLS) and DVD (ISO-9660 / VIDEO_TS) streaming proxy.
 *
 * <p>Mounts local or HTTP-Range {@code .iso} images by reading only the volume/playlist metadata
 * sectors, then exposes the main feature as a seekable loopback HTTP 206 {@code .m2ts}/{@code .vob}
 * stream at {@code /iso/<id>/main.m2ts} via {@link LocalProxy}.
 */
final class BlurayIsoProxy {
    private static final int SECTOR_SIZE = 2048;
    private static final int STREAM_CHUNK = 128 * 1024;
    private static final int MAX_SESSIONS = 6;

    private static final ConcurrentHashMap<String, IsoSession> SESSIONS = new ConcurrentHashMap<>();

    static void installRouteHandler() {
        LocalProxy.isoRouteHandler = BlurayIsoProxy::handleRoute;
    }

    static boolean isIsoSource(
            Uri uri, String episodeName, String fileName, String declaredMime) {
        String mime = declaredMime == null ? "" : declaredMime.trim().toLowerCase(Locale.ROOT);
        if ("application/x-iso9660-image".equals(mime) || mime.contains("iso9660")) {
            return true;
        }
        if (endsWithIso(uri == null ? null : uri.getPath())) return true;
        if (uri != null && uri.isHierarchical() && uri.getEncodedQuery() != null) {
            if (endsWithIso(uri.getQueryParameter("filename"))
                    || endsWithIso(uri.getQueryParameter("fileName"))
                    || endsWithIso(uri.getQueryParameter("name"))
                    || endsWithIso(uri.getQueryParameter("path"))) {
                return true;
            }
        }
        return endsWithIso(episodeName) || endsWithIso(fileName);
    }

    private static boolean endsWithIso(String s) {
        if (s == null || s.isEmpty()) return false;
        String clean = s.trim().toLowerCase(Locale.ROOT);
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int h = clean.indexOf('#');
        if (h >= 0) clean = clean.substring(0, h);
        return clean.endsWith(".iso");
    }

    static String mount(Uri uri, Map<String, String> requestHeaders) throws IOException {
        installRouteHandler();
        if (ProxyAddress.port <= 0 || ProxyAddress.token == null) {
            throw new IOException("LocalProxy not running");
        }
        IsoReader reader = openReader(uri, requestHeaders);
        try {
            MountPlan plan = parseIso(reader);
            if (plan == null || plan.segments.isEmpty() || plan.totalLength <= 0) {
                reader.close();
                throw new IOException("No playable BDMV or VIDEO_TS stream found in ISO");
            }
            evictOldSessions();
            String id = UUID.randomUUID().toString().replace("-", "");
            IsoSession session = new IsoSession(id, reader, plan);
            SESSIONS.put(id, session);
            AppLog.i(
                    "BlurayIsoProxy",
                    "Mounted ISO ("
                            + plan.kind
                            + ") segments="
                            + plan.segments.size()
                            + " totalBytes="
                            + plan.totalLength);
            return "http://127.0.0.1:"
                    + ProxyAddress.port
                    + "/iso/"
                    + id
                    + "/"
                    + plan.virtualName
                    + "?_mm_token="
                    + ProxyAddress.token;
        } catch (IOException | RuntimeException e) {
            try {
                reader.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }

    private static void evictOldSessions() {
        while (SESSIONS.size() >= MAX_SESSIONS) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, IsoSession> e : SESSIONS.entrySet()) {
                if (e.getValue().createdAtMs < oldestTs) {
                    oldestTs = e.getValue().createdAtMs;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey == null) break;
            IsoSession removed = SESSIONS.remove(oldestKey);
            if (removed != null) {
                try {
                    removed.reader.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    static boolean handleRoute(
            String path,
            String method,
            Map<String, String> queryParams,
            Map<String, String> headers,
            OutputStream out)
            throws IOException {
        if (path == null || !path.startsWith("/iso/")) return false;
        String rest = path.substring(5);
        int slash = rest.indexOf('/');
        String id = slash > 0 ? rest.substring(0, slash) : rest;
        IsoSession session = SESSIONS.get(id);
        if (session == null) {
            writeStatus(out, 404, "ISO session not found");
            return false;
        }
        long total = session.plan.totalLength;
        String rangeHeader = headers.get("range");
        long start = 0;
        long end = total - 1;
        boolean partial = false;
        if (rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
            String spec = rangeHeader.substring(6).trim();
            int comma = spec.indexOf(',');
            if (comma >= 0) spec = spec.substring(0, comma).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                String a = spec.substring(0, dash).trim();
                String b = spec.substring(dash + 1).trim();
                try {
                    if (a.isEmpty() && !b.isEmpty()) {
                        long suffix = Long.parseLong(b);
                        start = Math.max(0, total - suffix);
                    } else {
                        start = Long.parseLong(a);
                        if (!b.isEmpty()) end = Math.min(total - 1, Long.parseLong(b));
                    }
                    partial = true;
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (start < 0 || start >= total || end < start) {
            String resp =
                    "HTTP/1.1 416 Range Not Satisfiable\r\n"
                            + "Content-Range: bytes */"
                            + total
                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
            out.write(resp.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            return false;
        }
        long length = end - start + 1;
        StringBuilder sb = new StringBuilder(256);
        sb.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        sb.append("Content-Type: ").append(session.plan.mimeType).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Content-Length: ").append(length).append("\r\n");
        if (partial) {
            sb.append("Content-Range: bytes ")
                    .append(start)
                    .append('-')
                    .append(end)
                    .append('/')
                    .append(total)
                    .append("\r\n");
        }
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if ("HEAD".equalsIgnoreCase(method)) return false;

        streamVirtualRange(session, start, length, out);
        out.flush();
        return false;
    }

    private static void streamVirtualRange(
            IsoSession session, long virtualOffset, long remaining, OutputStream out)
            throws IOException {
        byte[] buf = new byte[STREAM_CHUNK];
        long cursor = virtualOffset;
        long left = remaining;
        List<Segment> segs = session.plan.segments;
        for (int i = 0; i < segs.size() && left > 0; i++) {
            Segment seg = segs.get(i);
            if (cursor >= seg.virtualEnd) continue;
            long inSegOffset = Math.max(0, cursor - seg.virtualStart);
            long segAvail = seg.length - inSegOffset;
            long toRead = Math.min(left, segAvail);
            long isoPos = seg.isoOffset + inSegOffset;
            while (toRead > 0) {
                int want = (int) Math.min(buf.length, toRead);
                int got = session.reader.readAt(isoPos, buf, 0, want);
                if (got <= 0) return;
                out.write(buf, 0, got);
                isoPos += got;
                cursor += got;
                left -= got;
                toRead -= got;
            }
        }
    }

    private static void writeStatus(OutputStream out, int code, String msg) throws IOException {
        byte[] body = msg.getBytes(StandardCharsets.UTF_8);
        String header =
                "HTTP/1.1 "
                        + code
                        + " "
                        + msg
                        + "\r\nContent-Type: text/plain\r\nContent-Length: "
                        + body.length
                        + "\r\nConnection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private static IsoReader openReader(Uri uri, Map<String, String> headers) throws IOException {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("file".equals(scheme) || scheme.isEmpty()) {
            String path = uri.getPath();
            if (path == null) throw new IOException("Empty ISO file path");
            return new LocalFileIsoReader(new File(path));
        }
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return new HttpRangeIsoReader(uri.toString(), headers);
        }
        throw new IOException("Unsupported ISO scheme: " + scheme);
    }

    // ==================== ISO Filesystem Parsing (UDF 2.50 + ISO-9660) ====================

    private static MountPlan parseIso(IsoReader reader) throws IOException {
        IsoFs fs = tryMountUdf(reader);
        if (fs == null) {
            fs = tryMountIso9660(reader);
        }
        if (fs == null) return null;

        MountPlan bdmv = buildBdmvPlan(reader, fs);
        if (bdmv != null) return bdmv;
        return buildDvdPlan(fs);
    }

    private static MountPlan buildBdmvPlan(IsoReader reader, IsoFs fs) throws IOException {
        List<FsEntry> streams = fs.listDir("BDMV/STREAM");
        if (streams == null || streams.isEmpty()) return null;
        Map<String, FsEntry> streamByUpper = new LinkedHashMap<>();
        for (FsEntry e : streams) {
            if (!e.isDir && e.size > 0) {
                streamByUpper.put(e.name.toUpperCase(Locale.ROOT), e);
            }
        }
        if (streamByUpper.isEmpty()) return null;

        // 1. Parse all MPLS playlists to find longest main-feature title
        List<FsEntry> playlists = fs.listDir("BDMV/PLAYLIST");
        List<String> bestClips = null;
        long bestDurationTicks = -1;
        if (playlists != null) {
            for (FsEntry p : playlists) {
                if (p.isDir || !p.name.toUpperCase(Locale.ROOT).endsWith(".MPLS")) continue;
                if (p.size <= 0 || p.size > 4 * 1024 * 1024) continue;
                byte[] mpls = readEntryBytes(reader, p);
                MplsInfo info = parseMpls(mpls);
                if (info != null && !info.clips.isEmpty() && info.durationTicks > bestDurationTicks) {
                    boolean allPresent = true;
                    for (String clip : info.clips) {
                        if (!streamByUpper.containsKey(clip + ".M2TS")) {
                            allPresent = false;
                            break;
                        }
                    }
                    if (allPresent) {
                        bestDurationTicks = info.durationTicks;
                        bestClips = info.clips;
                    }
                }
            }
        }

        List<FsEntry> chosen = new ArrayList<>();
        if (bestClips != null) {
            for (String clip : bestClips) {
                FsEntry entry = streamByUpper.get(clip + ".M2TS");
                if (entry != null) chosen.add(entry);
            }
        }
        if (chosen.isEmpty()) {
            // Fallback: pick largest single M2TS clip
            FsEntry largest = null;
            for (FsEntry e : streamByUpper.values()) {
                if (e.name.toUpperCase(Locale.ROOT).endsWith(".M2TS")
                        && (largest == null || e.size > largest.size)) {
                    largest = e;
                }
            }
            if (largest != null) chosen.add(largest);
        }
        if (chosen.isEmpty()) return null;

        return buildPlanFromEntries("BDMV", "main.m2ts", "video/mp2t", chosen);
    }

    private static MountPlan buildDvdPlan(IsoFs fs) throws IOException {
        List<FsEntry> vobs = fs.listDir("VIDEO_TS");
        if (vobs == null || vobs.isEmpty()) return null;
        Map<String, List<FsEntry>> titleSets = new LinkedHashMap<>();
        for (FsEntry e : vobs) {
            if (e.isDir || e.size <= 0) continue;
            String upper = e.name.toUpperCase(Locale.ROOT);
            if (upper.startsWith("VTS_")
                    && upper.endsWith(".VOB")
                    && upper.length() == 12
                    && !upper.endsWith("_0.VOB")) {
                String ts = upper.substring(4, 6);
                List<FsEntry> list = titleSets.get(ts);
                if (list == null) {
                    list = new ArrayList<>();
                    titleSets.put(ts, list);
                }
                list.add(e);
            }
        }
        List<FsEntry> best = null;
        long bestBytes = -1;
        for (List<FsEntry> group : titleSets.values()) {
            long sum = 0;
            for (FsEntry e : group) sum += e.size;
            if (sum > bestBytes) {
                bestBytes = sum;
                best = group;
            }
        }
        if (best == null || best.isEmpty()) return null;
        Collections.sort(best, Comparator.comparing(a -> a.name.toUpperCase(Locale.ROOT)));
        return buildPlanFromEntries("DVD", "main.vob", "video/mpeg", best);
    }

    private static MountPlan buildPlanFromEntries(
            String kind, String virtualName, String mime, List<FsEntry> entries) {
        List<Segment> segments = new ArrayList<>();
        long virtualCursor = 0;
        for (FsEntry entry : entries) {
            long entryLeft = entry.size;
            for (Extent ext : entry.extents) {
                if (entryLeft <= 0) break;
                long take = Math.min(entryLeft, ext.length);
                if (take <= 0) continue;
                segments.add(new Segment(virtualCursor, virtualCursor + take, ext.isoOffset, take));
                virtualCursor += take;
                entryLeft -= take;
            }
        }
        return new MountPlan(kind, virtualName, mime, segments, virtualCursor);
    }

    private static byte[] readEntryBytes(IsoReader reader, FsEntry entry) throws IOException {
        if (entry.inlineData != null) return entry.inlineData;
        byte[] out = new byte[(int) entry.size];
        int pos = 0;
        for (Extent ext : entry.extents) {
            if (pos >= out.length) break;
            int want = (int) Math.min(out.length - pos, ext.length);
            int got = 0;
            while (got < want) {
                int n = reader.readAt(ext.isoOffset + got, out, pos + got, want - got);
                if (n <= 0) break;
                got += n;
            }
            pos += got;
        }
        return out;
    }

    private static MplsInfo parseMpls(byte[] data) {
        if (data == null || data.length < 58) return null;
        if (data[0] != 'M' || data[1] != 'P' || data[2] != 'L' || data[3] != 'S') return null;
        int playListStart = u32be(data, 8);
        if (playListStart <= 0 || playListStart + 10 > data.length) return null;
        int numItems = u16be(data, playListStart + 6);
        int off = playListStart + 10;
        List<String> clips = new ArrayList<>();
        long totalTicks = 0;
        for (int i = 0; i < numItems; i++) {
            if (off + 2 > data.length) break;
            int itemLen = u16be(data, off);
            off += 2;
            if (itemLen < 22 || off + itemLen > data.length) break;
            String clipName = new String(data, off, 5, StandardCharsets.US_ASCII);
            long inTime = u32beUnsigned(data, off + 14);
            long outTime = u32beUnsigned(data, off + 18);
            if (outTime > inTime) totalTicks += (outTime - inTime);
            clips.add(clipName.toUpperCase(Locale.ROOT));
            off += itemLen;
        }
        return new MplsInfo(clips, totalTicks);
    }

    // ==================== Minimal UDF 2.50 / 2.60 Reader ====================

    private static IsoFs tryMountUdf(IsoReader reader) {
        try {
            byte[] avdp = reader.readSector(256);
            if (avdp == null || u16le(avdp, 0) != 2) return null;
            int mvdsLen = (int) u32le(avdp, 16);
            int mvdsLoc = (int) u32le(avdp, 20);
            int sectors = Math.min(64, Math.max(1, mvdsLen / SECTOR_SIZE));

            long partStart = -1;
            int fsdBlock = -1;
            for (int i = 0; i < sectors; i++) {
                byte[] sec = reader.readSector(mvdsLoc + i);
                if (sec == null) break;
                int tag = u16le(sec, 0);
                if (tag == 8) break; // Terminating Descriptor
                if (tag == 5) { // Partition Descriptor
                    partStart = u32le(sec, 188);
                } else if (tag == 6) { // Logical Volume Descriptor
                    // LogicalVolumeContentsUse (long_ad) at offset 248: len(4), loc(4), partRef(2)
                    fsdBlock = (int) u32le(sec, 252);
                }
            }
            if (partStart < 0 || fsdBlock < 0) return null;
            byte[] fsd = reader.readSector(partStart + fsdBlock);
            if (fsd == null || u16le(fsd, 0) != 256) return null;
            // RootDirectoryICB (long_ad) at offset 400: len(4), loc(4), partRef(2)
            int rootIcb = (int) u32le(fsd, 404);
            return new UdfFs(reader, partStart, rootIcb);
        } catch (IOException e) {
            return null;
        }
    }

    private static final class UdfFs implements IsoFs {
        private final IsoReader reader;
        private final long partStart;
        private final int rootIcb;

        UdfFs(IsoReader reader, long partStart, int rootIcb) {
            this.reader = reader;
            this.partStart = partStart;
            this.rootIcb = rootIcb;
        }

        @Override
        public List<FsEntry> listDir(String path) throws IOException {
            int icb = rootIcb;
            for (String part : path.split("/")) {
                if (part.isEmpty()) continue;
                List<FsEntry> entries = readDir(icb);
                FsEntry match = null;
                for (FsEntry e : entries) {
                    if (e.isDir && e.name.equalsIgnoreCase(part)) {
                        match = e;
                        break;
                    }
                }
                if (match == null) return null;
                icb = match.udfIcbBlock;
            }
            return readDir(icb);
        }

        private List<FsEntry> readDir(int dirIcb) throws IOException {
            FsEntry dirEntry = readFileEntry("dir", true, dirIcb);
            if (dirEntry == null) return Collections.emptyList();
            byte[] dirBytes = readEntryBytes(reader, dirEntry);
            List<FsEntry> out = new ArrayList<>();
            int off = 0;
            while (off + 38 <= dirBytes.length) {
                int tag = u16le(dirBytes, off);
                if (tag != 257) break;
                int fileChars = dirBytes[off + 18] & 0xFF;
                int lFi = dirBytes[off + 19] & 0xFF;
                int childIcb = (int) u32le(dirBytes, off + 24); // ICB long_ad loc
                int lIu = u16le(dirBytes, off + 36);
                int nameOff = off + 38 + lIu;
                if (nameOff + lFi > dirBytes.length) break;
                boolean isParent = (fileChars & 0x08) != 0;
                boolean isDeleted = (fileChars & 0x04) != 0;
                boolean isDir = (fileChars & 0x02) != 0;
                if (!isParent && !isDeleted && lFi > 0) {
                    String name = decodeOstaCs0(dirBytes, nameOff, lFi);
                    if (!name.isEmpty()) {
                        FsEntry fe = readFileEntry(name, isDir, childIcb);
                        if (fe != null) out.add(fe);
                    }
                }
                int recLen = 38 + lIu + lFi;
                recLen = (recLen + 3) & ~3;
                if (recLen <= 0) break;
                off += recLen;
            }
            return out;
        }

        private FsEntry readFileEntry(String name, boolean isDir, int icbBlock) throws IOException {
            byte[] sec = reader.readSector(partStart + icbBlock);
            if (sec == null) return null;
            int tag = u16le(sec, 0);
            boolean extended;
            if (tag == 261) extended = false;
            else if (tag == 266) extended = true;
            else return null;

            int icbFlags = u16le(sec, 34);
            int adType = icbFlags & 0x07;
            long infoLen = u64le(sec, 56);
            int lEa = (int) u32le(sec, extended ? 208 : 168);
            int lAd = (int) u32le(sec, extended ? 212 : 172);
            int adOff = (extended ? 216 : 176) + lEa;
            if (adOff + lAd > sec.length) lAd = Math.max(0, sec.length - adOff);

            if (adType == 3) {
                byte[] inline = new byte[Math.min((int) infoLen, lAd)];
                System.arraycopy(sec, adOff, inline, 0, inline.length);
                return new FsEntry(name, isDir, inline.length, Collections.emptyList(), inline, icbBlock);
            }
            List<Extent> extents = new ArrayList<>();
            if (adType == 0) { // Short AD (8 bytes each)
                for (int p = adOff; p + 8 <= adOff + lAd; p += 8) {
                    long lenField = u32le(sec, p);
                    long len = lenField & 0x3FFFFFFFL;
                    long loc = u32le(sec, p + 4);
                    if (len > 0) extents.add(new Extent((partStart + loc) * SECTOR_SIZE, len));
                }
            } else if (adType == 1) { // Long AD (16 bytes each)
                for (int p = adOff; p + 16 <= adOff + lAd; p += 16) {
                    long lenField = u32le(sec, p);
                    long len = lenField & 0x3FFFFFFFL;
                    long loc = u32le(sec, p + 4);
                    if (len > 0) extents.add(new Extent((partStart + loc) * SECTOR_SIZE, len));
                }
            }
            return new FsEntry(name, isDir, infoLen, extents, null, icbBlock);
        }

        private static String decodeOstaCs0(byte[] data, int off, int len) {
            if (len <= 1) return "";
            int compId = data[off] & 0xFF;
            if (compId == 8) {
                return new String(data, off + 1, len - 1, StandardCharsets.ISO_8859_1);
            }
            if (compId == 16) {
                return new String(data, off + 1, len - 1, StandardCharsets.UTF_16BE);
            }
            return new String(data, off, len, StandardCharsets.ISO_8859_1);
        }
    }

    // ==================== Minimal ISO-9660 Fallback Reader ====================

    private static IsoFs tryMountIso9660(IsoReader reader) {
        try {
            byte[] pvd = reader.readSector(16);
            if (pvd == null
                    || pvd[0] != 1
                    || pvd[1] != 'C'
                    || pvd[2] != 'D'
                    || pvd[3] != '0'
                    || pvd[4] != '0'
                    || pvd[5] != '1') {
                return null;
            }
            long rootLba = u32le(pvd, 156 + 2);
            long rootSize = u32le(pvd, 156 + 10);
            return new Iso9660Fs(reader, rootLba, rootSize);
        } catch (IOException e) {
            return null;
        }
    }

    private static final class Iso9660Fs implements IsoFs {
        private final IsoReader reader;
        private final long rootLba;
        private final long rootSize;

        Iso9660Fs(IsoReader reader, long rootLba, long rootSize) {
            this.reader = reader;
            this.rootLba = rootLba;
            this.rootSize = rootSize;
        }

        @Override
        public List<FsEntry> listDir(String path) throws IOException {
            long lba = rootLba;
            long size = rootSize;
            for (String part : path.split("/")) {
                if (part.isEmpty()) continue;
                List<FsEntry> entries = readDir(lba, size);
                FsEntry match = null;
                for (FsEntry e : entries) {
                    if (e.isDir && e.name.equalsIgnoreCase(part)) {
                        match = e;
                        break;
                    }
                }
                if (match == null || match.extents.isEmpty()) return null;
                lba = match.extents.get(0).isoOffset / SECTOR_SIZE;
                size = match.size;
            }
            return readDir(lba, size);
        }

        private List<FsEntry> readDir(long lba, long size) throws IOException {
            int len = (int) Math.min(size, 2 * 1024 * 1024);
            byte[] data = new byte[len];
            int got = 0;
            while (got < len) {
                int n = reader.readAt(lba * SECTOR_SIZE + got, data, got, len - got);
                if (n <= 0) break;
                got += n;
            }
            List<FsEntry> out = new ArrayList<>();
            int off = 0;
            while (off < got) {
                int recLen = data[off] & 0xFF;
                if (recLen == 0) {
                    off = ((off / SECTOR_SIZE) + 1) * SECTOR_SIZE;
                    continue;
                }
                if (off + recLen > got || recLen < 34) break;
                long extLba = u32le(data, off + 2);
                long extSize = u32le(data, off + 10);
                int flags = data[off + 25] & 0xFF;
                int idLen = data[off + 32] & 0xFF;
                if (idLen > 0 && off + 33 + idLen <= got) {
                    if (!(idLen == 1 && (data[off + 33] == 0 || data[off + 33] == 1))) {
                        String raw =
                                new String(data, off + 33, idLen, StandardCharsets.ISO_8859_1);
                        int semi = raw.indexOf(';');
                        if (semi >= 0) raw = raw.substring(0, semi);
                        if (raw.endsWith(".")) raw = raw.substring(0, raw.length() - 1);
                        List<Extent> exts =
                                Collections.singletonList(
                                        new Extent(extLba * SECTOR_SIZE, extSize));
                        out.add(new FsEntry(raw, (flags & 2) != 0, extSize, exts, null, 0));
                    }
                }
                off += recLen;
            }
            return out;
        }
    }

    // ==================== Readers (Local + HTTP Range with LRU Block Cache) ====================

    private interface IsoReader extends Closeable {
        int readAt(long offset, byte[] dst, int dstOff, int len) throws IOException;

        default byte[] readSector(long lba) throws IOException {
            byte[] sec = new byte[SECTOR_SIZE];
            int got = 0;
            while (got < SECTOR_SIZE) {
                int n = readAt(lba * SECTOR_SIZE + got, sec, got, SECTOR_SIZE - got);
                if (n <= 0) return null;
                got += n;
            }
            return sec;
        }
    }

    private static final class LocalFileIsoReader implements IsoReader {
        private final RandomAccessFile raf;

        LocalFileIsoReader(File file) throws IOException {
            this.raf = new RandomAccessFile(file, "r");
        }

        @Override
        public synchronized int readAt(long offset, byte[] dst, int dstOff, int len)
                throws IOException {
            raf.seek(offset);
            return raf.read(dst, dstOff, len);
        }

        @Override
        public void close() throws IOException {
            raf.close();
        }
    }

    private static final class HttpRangeIsoReader implements IsoReader {
        private static final int CACHE_BLOCK = 64 * 1024;
        private static final int CACHE_SLOTS = 16; // 1 MB max metadata cache

        private final String url;
        private final Map<String, String> headers;
        private final LinkedHashMap<Long, byte[]> blockCache =
                new LinkedHashMap<Long, byte[]>(CACHE_SLOTS, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<Long, byte[]> eldest) {
                        return size() > CACHE_SLOTS;
                    }
                };

        HttpRangeIsoReader(String url, Map<String, String> headers) {
            this.url = url;
            this.headers =
                    headers == null ? Collections.emptyMap() : new LinkedHashMap<>(headers);
        }

        @Override
        public int readAt(long offset, byte[] dst, int dstOff, int len) throws IOException {
            // Small reads (UDF/ISO metadata & MPLS) go through the 64 KB block cache
            if (len <= CACHE_BLOCK) {
                long blockIdx = offset / CACHE_BLOCK;
                int inBlock = (int) (offset % CACHE_BLOCK);
                byte[] block;
                synchronized (blockCache) {
                    block = blockCache.get(blockIdx);
                }
                if (block == null) {
                    block = fetchRange(blockIdx * CACHE_BLOCK, CACHE_BLOCK);
                    if (block == null || block.length == 0) return -1;
                    synchronized (blockCache) {
                        blockCache.put(blockIdx, block);
                    }
                }
                if (inBlock >= block.length) return -1;
                int copy = Math.min(len, block.length - inBlock);
                System.arraycopy(block, inBlock, dst, dstOff, copy);
                return copy;
            }
            byte[] direct = fetchRange(offset, len);
            if (direct == null || direct.length == 0) return -1;
            int copy = Math.min(len, direct.length);
            System.arraycopy(direct, 0, dst, dstOff, copy);
            return copy;
        }

        private byte[] fetchRange(long start, int count) throws IOException {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            for (Map.Entry<String, String> h : headers.entrySet()) {
                if (h.getKey() == null || h.getValue() == null) continue;
                if ("range".equalsIgnoreCase(h.getKey())) continue;
                conn.setRequestProperty(h.getKey(), h.getValue());
            }
            conn.setRequestProperty("Range", "bytes=" + start + "-" + (start + count - 1));
            int code = conn.getResponseCode();
            if (code != 206 && code != 200) {
                conn.disconnect();
                throw new IOException("ISO HTTP Range failed: HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                byte[] out = new byte[count];
                int pos = 0;
                while (pos < count) {
                    int n = in.read(out, pos, count - pos);
                    if (n < 0) break;
                    pos += n;
                }
                if (pos == count) return out;
                byte[] trimmed = new byte[pos];
                System.arraycopy(out, 0, trimmed, 0, pos);
                return trimmed;
            } catch (EOFException e) {
                return new byte[0];
            } finally {
                conn.disconnect();
            }
        }

        @Override
        public void close() {
            synchronized (blockCache) {
                blockCache.clear();
            }
        }
    }

    // ==================== Models & Little/Big Endian Helpers ====================

    private interface IsoFs {
        List<FsEntry> listDir(String path) throws IOException;
    }

    private static final class Extent {
        final long isoOffset;
        final long length;

        Extent(long isoOffset, long length) {
            this.isoOffset = isoOffset;
            this.length = length;
        }
    }

    private static final class FsEntry {
        final String name;
        final boolean isDir;
        final long size;
        final List<Extent> extents;
        final byte[] inlineData;
        final int udfIcbBlock;

        FsEntry(
                String name,
                boolean isDir,
                long size,
                List<Extent> extents,
                byte[] inlineData,
                int udfIcbBlock) {
            this.name = name;
            this.isDir = isDir;
            this.size = size;
            this.extents = extents;
            this.inlineData = inlineData;
            this.udfIcbBlock = udfIcbBlock;
        }
    }

    private static final class Segment {
        final long virtualStart;
        final long virtualEnd;
        final long isoOffset;
        final long length;

        Segment(long virtualStart, long virtualEnd, long isoOffset, long length) {
            this.virtualStart = virtualStart;
            this.virtualEnd = virtualEnd;
            this.isoOffset = isoOffset;
            this.length = length;
        }
    }

    private static final class MountPlan {
        final String kind;
        final String virtualName;
        final String mimeType;
        final List<Segment> segments;
        final long totalLength;

        MountPlan(
                String kind,
                String virtualName,
                String mimeType,
                List<Segment> segments,
                long totalLength) {
            this.kind = kind;
            this.virtualName = virtualName;
            this.mimeType = mimeType;
            this.segments = segments;
            this.totalLength = totalLength;
        }
    }

    private static final class MplsInfo {
        final List<String> clips;
        final long durationTicks;

        MplsInfo(List<String> clips, long durationTicks) {
            this.clips = clips;
            this.durationTicks = durationTicks;
        }
    }

    private static final class IsoSession {
        final String id;
        final IsoReader reader;
        final MountPlan plan;
        final long createdAtMs = System.currentTimeMillis();

        IsoSession(String id, IsoReader reader, MountPlan plan) {
            this.id = id;
            this.reader = reader;
            this.plan = plan;
        }
    }

    private static int u16le(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8);
    }

    private static long u32le(byte[] b, int o) {
        return (b[o] & 0xFFL)
                | ((b[o + 1] & 0xFFL) << 8)
                | ((b[o + 2] & 0xFFL) << 16)
                | ((b[o + 3] & 0xFFL) << 24);
    }

    private static long u64le(byte[] b, int o) {
        return u32le(b, o) | (u32le(b, o + 4) << 32);
    }

    private static int u16be(byte[] b, int o) {
        return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF);
    }

    private static int u32be(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24)
                | ((b[o + 1] & 0xFF) << 16)
                | ((b[o + 2] & 0xFF) << 8)
                | (b[o + 3] & 0xFF);
    }

    private static long u32beUnsigned(byte[] b, int o) {
        return u32be(b, o) & 0xFFFFFFFFL;
    }
}
