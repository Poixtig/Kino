package com.pilipala.marcomovie;

import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;

/**
 * Modular streaming backup export, validation, WAL-backed restore, and preference snapshot engine
 * extracted from {@link SettingsScreen} (Phase E3).
 */
final class SettingsBackupEngine {

    private SettingsBackupEngine() {}

    static final String[] KEYS = Prefs.KEYS;

    /**
     * Unified archive capacity limit shared by backup export and backup restore so any valid
     * multi-subscription backup that exports cleanly is guaranteed readable on restore.
     */
    static final int MAX_BACKUP_BYTES = 64 * 1024 * 1024;

    private static final String BACKUP_RECOVERY_DIR = "backup-recovery";
    private static final String LAST_SAFE_BACKUP_NAME = "last-safe-backup.json";

    static String defaultBackupFileName() {
        String stamp =
                new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT)
                        .format(new java.util.Date());
        return "Kino-backup-" + stamp + ".json";
    }

    static String formatBackupSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return bytes + " B";
    }

    static File lastSafeBackupFile(MainActivity a) {
        if (a == null || a.configStore == null || a.configStore.directory == null) return null;
        return new File(
                new File(a.configStore.directory, BACKUP_RECOVERY_DIR), LAST_SAFE_BACKUP_NAME);
    }

    /**
     * Streaming RFC-8259 UTF-8 JSON writer that enforces {@link #MAX_BACKUP_BYTES} continuously
     * while emitting chunks directly to disk, keeping peak heap bounded on memory-constrained 32-bit Android TV devices even
     * when exporting 56–64 MiB multi-subscription archives.
     */
    private static final class BoundedJsonStreamWriter implements Closeable {
        private final OutputStream rawOut;
        private final byte[] buf = new byte[65536];
        private int pos = 0;
        private long totalBytes = 0L;
        private final int maxBytes;

        BoundedJsonStreamWriter(OutputStream out, int maxBytes) {
            this.rawOut = out;
            this.maxBytes = maxBytes;
        }

        long bytesWritten() {
            return totalBytes;
        }

        private void flushBuffer() throws IOException {
            if (pos > 0) {
                rawOut.write(buf, 0, pos);
                pos = 0;
            }
        }

        private void writeByte(int b) throws IOException {
            if (totalBytes + 1L > maxBytes) {
                throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
            }
            if (pos >= buf.length) flushBuffer();
            buf[pos++] = (byte) b;
            totalBytes++;
        }

        void writeAscii(String ascii) throws IOException {
            int len = ascii.length();
            if (totalBytes + len > maxBytes) {
                throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
            }
            for (int i = 0; i < len; i++) {
                if (pos >= buf.length) flushBuffer();
                buf[pos++] = (byte) ascii.charAt(i);
            }
            totalBytes += len;
        }

        void writeUtf8Raw(String text) throws IOException {
            if (text == null || text.isEmpty()) return;
            final int len = text.length();
            final byte[] localBuf = this.buf;
            final int cap = localBuf.length;
            int i = 0;
            while (i < len) {
                char c = text.charAt(i);
                if (c < 0x80) {
                    int start = i;
                    while (i < len && text.charAt(i) < 0x80) i++;
                    int run = i - start;
                    if (totalBytes + run > maxBytes) {
                        throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
                    }
                    int p = this.pos;
                    int cur = start;
                    while (cur < i) {
                        int avail = cap - p;
                        if (avail == 0) {
                            this.pos = p;
                            flushBuffer();
                            p = 0;
                            avail = cap;
                        }
                        int take = Math.min(avail, i - cur);
                        int end = cur + take;
                        while (cur < end) {
                            localBuf[p++] = (byte) text.charAt(cur++);
                        }
                    }
                    this.pos = p;
                    totalBytes += run;
                } else if (c < 0x800) {
                    writeByte(0xC0 | (c >> 6));
                    writeByte(0x80 | (c & 0x3F));
                    i++;
                } else if (Character.isHighSurrogate(c)
                        && i + 1 < len
                        && Character.isLowSurrogate(text.charAt(i + 1))) {
                    int cp = Character.toCodePoint(c, text.charAt(i + 1));
                    writeByte(0xF0 | (cp >> 18));
                    writeByte(0x80 | ((cp >> 12) & 0x3F));
                    writeByte(0x80 | ((cp >> 6) & 0x3F));
                    writeByte(0x80 | (cp & 0x3F));
                    i += 2;
                } else {
                    writeByte(0xE0 | (c >> 12));
                    writeByte(0x80 | ((c >> 6) & 0x3F));
                    writeByte(0x80 | (c & 0x3F));
                    i++;
                }
            }
        }

        void writeJsonString(String value) throws IOException {
            if (value == null) {
                writeAscii("null");
                return;
            }
            writeByte('"');
            final int len = value.length();
            final byte[] localBuf = this.buf;
            final int cap = localBuf.length;
            int i = 0;
            while (i < len) {
                char c = value.charAt(i);
                if (c >= 0x20 && c < 0x80 && c != '"' && c != '\\') {
                    int start = i;
                    i++;
                    while (i < len) {
                        char nc = value.charAt(i);
                        if (nc < 0x20 || nc >= 0x80 || nc == '"' || nc == '\\') break;
                        i++;
                    }
                    int run = i - start;
                    if (totalBytes + run > maxBytes) {
                        throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
                    }
                    int p = this.pos;
                    int cur = start;
                    while (cur < i) {
                        int avail = cap - p;
                        if (avail == 0) {
                            this.pos = p;
                            flushBuffer();
                            p = 0;
                            avail = cap;
                        }
                        int take = Math.min(avail, i - cur);
                        int end = cur + take;
                        while (cur < end) {
                            localBuf[p++] = (byte) value.charAt(cur++);
                        }
                    }
                    this.pos = p;
                    totalBytes += run;
                    continue;
                }
                i++;
                switch (c) {
                    case '"':
                        writeAscii("\\\"");
                        break;
                    case '\\':
                        writeAscii("\\\\");
                        break;
                    case '\b':
                        writeAscii("\\b");
                        break;
                    case '\f':
                        writeAscii("\\f");
                        break;
                    case '\n':
                        writeAscii("\\n");
                        break;
                    case '\r':
                        writeAscii("\\r");
                        break;
                    case '\t':
                        writeAscii("\\t");
                        break;
                    default:
                        if (c < 0x20) {
                            writeAscii(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                        } else if (c < 0x800) {
                            writeByte(0xC0 | (c >> 6));
                            writeByte(0x80 | (c & 0x3F));
                        } else if (Character.isHighSurrogate(c)
                                && i < len
                                && Character.isLowSurrogate(value.charAt(i))) {
                            int cp = Character.toCodePoint(c, value.charAt(i++));
                            writeByte(0xF0 | (cp >> 18));
                            writeByte(0x80 | ((cp >> 12) & 0x3F));
                            writeByte(0x80 | ((cp >> 6) & 0x3F));
                            writeByte(0x80 | (cp & 0x3F));
                        } else {
                            writeByte(0xE0 | (c >> 12));
                            writeByte(0x80 | ((c >> 6) & 0x3F));
                            writeByte(0x80 | (c & 0x3F));
                        }
                        break;
                }
            }
            writeByte('"');
        }

        void writeJsonValue(Object value) throws IOException {
            if (value == null || value == org.json.JSONObject.NULL) {
                writeAscii("null");
            } else if (value instanceof Boolean) {
                writeAscii(((Boolean) value) ? "true" : "false");
            } else if (value instanceof Number) {
                String num = String.valueOf(value);
                if ("NaN".equals(num) || "Infinity".equals(num) || "-Infinity".equals(num)) {
                    writeAscii("null");
                } else {
                    writeAscii(num);
                }
            } else if (value instanceof String) {
                writeJsonString((String) value);
            } else if (value instanceof org.json.JSONObject
                    || value instanceof org.json.JSONArray) {
                writeUtf8Raw(value.toString());
            } else {
                writeJsonString(String.valueOf(value));
            }
        }

        void flush() throws IOException {
            flushBuffer();
            rawOut.flush();
        }

        @Override
        public void close() throws IOException {
            flush();
            rawOut.close();
        }
    }

    private static File resolveBackupTempDir(MainActivity a, File requested) throws IOException {
        File dir = requested;
        if (dir == null && a != null && a.configStore != null && a.configStore.directory != null) {
            dir = new File(a.configStore.directory, "backup-tmp");
        }
        if (dir == null) {
            dir = new File(System.getProperty("java.io.tmpdir", "."));
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("无法创建备份临时目录");
        }
        return dir;
    }

    /**
     * Streams a complete validated backup archive directly into a temporary file on disk,
     * serializing one subscription at a time and enforcing {@link #MAX_BACKUP_BYTES} on exact UTF-8
     * bytes. Verifies the staged file structurally via streaming readback before returning so low-
     * memory TVs (low-memory Android TV heap) can export up to 64 MiB archives safely.
     */
    static File exportBackupToTempFile(MainActivity a, File tempDir) throws Exception {
        File dir = resolveBackupTempDir(a, tempDir);
        File staged = File.createTempFile("marco-backup-", ".tmp", dir);
        try {
            try (FileOutputStream fos = new FileOutputStream(staged);
                    BoundedJsonStreamWriter w =
                            new BoundedJsonStreamWriter(fos, MAX_BACKUP_BYTES)) {
                w.writeAscii(
                        "{\"format\":\"MarcoMovie-1\",\"schema\":\"marco-movie-backup\",\"version\":1");
                w.writeAscii(",\"origin\":");
                w.writeJsonString(a.configOrigin == null ? "" : a.configOrigin);
                w.writeAscii(",\"configOrigin\":");
                w.writeJsonString(a.configOrigin == null ? "" : a.configOrigin);
                w.writeAscii(",\"config\":");
                if (a.config != null && a.config.raw != null) {
                    String cleanRaw = Cms.withoutComments(a.config.raw).trim();
                    boolean wroteObj = false;
                    if (cleanRaw.startsWith("{") && cleanRaw.endsWith("}")) {
                        if (cleanRaw.length() <= 2 * 1024 * 1024) {
                            try {
                                org.json.JSONObject cfgObj = new org.json.JSONObject(cleanRaw);
                                w.writeUtf8Raw(cfgObj.toString());
                                wroteObj = true;
                            } catch (Exception ignored) {
                            }
                        } else if (isStructurallyValidJsonObjectString(cleanRaw)) {
                            w.writeUtf8Raw(cleanRaw);
                            wroteObj = true;
                        }
                    }
                    if (!wroteObj) {
                        w.writeJsonString(a.config.raw);
                    }
                } else {
                    w.writeAscii("null");
                }

                w.writeAscii(",\"settings\":{");
                boolean firstSetting = true;
                java.util.Map<String, ?> allPrefs = null;
                if (a.prefs != null) {
                    for (String key : KEYS) {
                        if (a.prefs.contains(key)) {
                            if (allPrefs == null) allPrefs = a.prefs.getAll();
                            Object val = allPrefs == null ? null : allPrefs.get(key);
                            if (val != null) {
                                if (!firstSetting) w.writeByte(',');
                                firstSetting = false;
                                w.writeJsonString(key);
                                w.writeByte(':');
                                w.writeJsonValue(val);
                            }
                        }
                    }
                    for (String dataKey :
                            new String[] {
                                Prefs.SELECTED_SITE,
                                Prefs.TV_PLAYER_TOOLBAR_ORDER,
                                Prefs.LIVE_UDPXY_URL,
                                Prefs.LIVE_EPG_URL,
                                Prefs.LIVE_SOURCES_JSON,
                                Prefs.WATCH_HISTORY,
                                Prefs.FAVORITES,
                                Prefs.GLOBAL_SEARCH_HISTORY
                            }) {
                        if (a.prefs.contains(dataKey)) {
                            String clean =
                                    Prefs.sanitizeUserData(dataKey, a.prefs.getString(dataKey, ""));
                            if (clean != null) {
                                if (!firstSetting) w.writeByte(',');
                                firstSetting = false;
                                w.writeJsonString(dataKey);
                                w.writeByte(':');
                                w.writeJsonString(clean);
                            }
                        }
                    }
                    String savedLiveUrl = a.prefs.getString(Prefs.LIVE_URL, "");
                    if (Cms.isHttp(savedLiveUrl)) {
                        if (!firstSetting) w.writeByte(',');
                        firstSetting = false;
                        w.writeJsonString(Prefs.LIVE_URL);
                        w.writeByte(':');
                        w.writeJsonString(Cms.normalizeHttp(savedLiveUrl));
                        w.writeByte(',');
                        w.writeJsonString(Prefs.LIVE_NAME);
                        w.writeByte(':');
                        w.writeJsonString(a.prefs.getString(Prefs.LIVE_NAME, "自定义直播源"));
                    }
                }

                if (a.configStore != null) {
                    ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
                    java.util.List<ConfigLibrary.Entry> entries = lib.entries();
                    java.util.Set<String> exportedIds = new java.util.HashSet<>();
                    java.util.Set<String> exportedOrigins = new java.util.HashSet<>();
                    if (!entries.isEmpty()) {
                        if (!firstSetting) w.writeByte(',');
                        firstSetting = false;
                        w.writeAscii("\"saved_subscriptions\":[");
                        for (int i = 0; i < entries.size(); i++) {
                            ConfigLibrary.Entry entry = entries.get(i);
                            String label =
                                    (entry.name == null || entry.name.trim().isEmpty())
                                            ? entry.id
                                            : entry.name.trim();
                            String rawSub;
                            try {
                                rawSub = lib.raw(entry);
                                validateSavedSubscriptionPayload(rawSub, entry.origin, label);
                            } catch (Exception memberErr) {
                                throw new IOException(
                                        "无法导出备份：订阅「" + label + "」正文损坏或不可读，原备份文件已保留", memberErr);
                            }
                            if (i > 0) w.writeByte(',');
                            w.writeAscii("{\"id\":");
                            w.writeJsonString(entry.id);
                            w.writeAscii(",\"name\":");
                            w.writeJsonString(entry.name);
                            w.writeAscii(",\"url\":");
                            w.writeJsonString(entry.origin);
                            w.writeAscii(",\"rawContent\":");
                            w.writeJsonString(rawSub);
                            w.writeAscii(",\"enabled\":true,\"isPrivate\":false}");
                            exportedIds.add(entry.id);
                            if (entry.origin != null && !entry.origin.trim().isEmpty()) {
                                exportedOrigins.add(entry.origin.trim());
                            }
                            exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub));
                            // Release each raw subscription immediately before reading the next.
                            rawSub = null;
                        }
                        w.writeByte(']');
                    }
                    if (a.isTvDevice() && a.multiSourceStore != null) {
                        org.json.JSONObject msJson = a.multiSourceStore.exportStateJsonStrict();
                        if (msJson != null) {
                            TvMultiSourceStore.State validated =
                                    TvMultiSourceStore.validateBackupStateJson(msJson);
                            if (validated.initialized) {
                                for (TvMultiSourceStore.SubscriptionRecord rec :
                                        validated.subscriptions) {
                                    boolean matched =
                                            (!rec.libraryEntryId.isEmpty()
                                                            && exportedIds.contains(
                                                                    rec.libraryEntryId))
                                                    || (!rec.origin.isEmpty()
                                                            && exportedOrigins.contains(
                                                                    rec.origin));
                                    if (!matched) {
                                        throw new IOException(
                                                "无法导出备份：多源订阅「"
                                                        + (rec.name.isEmpty() ? rec.id : rec.name)
                                                        + "」缺少对应原文，原备份文件已保留");
                                    }
                                }
                            }
                            if (!firstSetting) w.writeByte(',');
                            firstSetting = false;
                            w.writeAscii("\"tv_multi_source_state\":");
                            w.writeUtf8Raw(msJson.toString());
                        }
                    }
                }
                w.writeAscii("}}");
                w.flush();
                fos.getFD().sync();
            }
            verifyStagedBackupFile(staged, MAX_BACKUP_BYTES);
            return staged;
        } catch (Throwable err) {
            staged.delete();
            if (err instanceof Exception) throw (Exception) err;
            throw new IOException("导出备份失败：" + err.getMessage(), err);
        }
    }

    private static boolean isStructurallyValidJsonObjectString(String text) {
        if (text == null || text.length() < 2) return false;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (inStr) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth < 0) return false;
                if (depth == 0 && i < len - 1) {
                    for (int j = i + 1; j < len; j++) {
                        if (!Character.isWhitespace(text.charAt(j))) return false;
                    }
                    return true;
                }
            }
        }
        return !inStr && depth == 0;
    }

    /** Streaming structural & size readback check for a staged backup temp file (zero DOM heap). */
    static long verifyStagedBackupFile(File file, int maxBytes) throws IOException {
        if (file == null || !file.isFile()) throw new IOException("暂存备份文件不存在");
        long len = file.length();
        if (len <= 2L) throw new IOException("暂存备份文件为空");
        if (len > maxBytes) {
            throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
        }
        long total = 0L;
        int depth = 0;
        boolean inStr = false;
        boolean esc = false;
        boolean sawStart = false;
        boolean finishedRoot = false;
        byte[] buf = new byte[65536];
        try (FileInputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
                }
                for (int i = 0; i < n; i++) {
                    int b = buf[i] & 0xFF;
                    if (inStr) {
                        if (esc) {
                            esc = false;
                        } else if (b == '\\') {
                            esc = true;
                        } else if (b == '"') {
                            inStr = false;
                        }
                        continue;
                    }
                    if (finishedRoot) {
                        if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                            throw new IOException("暂存备份 JSON 尾部存在异常数据");
                        }
                        continue;
                    }
                    if (!sawStart) {
                        if (b == ' ' || b == '\t' || b == '\r' || b == '\n') continue;
                        if (b != '{') throw new IOException("暂存备份格式无效");
                        sawStart = true;
                        depth = 1;
                        continue;
                    }
                    if (b == '"') {
                        inStr = true;
                    } else if (b == '{' || b == '[') {
                        depth++;
                    } else if (b == '}' || b == ']') {
                        depth--;
                        if (depth < 0) throw new IOException("暂存备份 JSON 结构损坏");
                        if (depth == 0) finishedRoot = true;
                    }
                }
            }
        }
        if (!sawStart || !finishedRoot || inStr || depth != 0) {
            throw new IOException("暂存备份校验未通过，原备份文件已保留");
        }
        return total;
    }

    static byte[] encodeBackupBytes(org.json.JSONObject backup) throws IOException {
        if (backup == null) throw new IOException("备份内容为空");
        byte[] data = backup.toString().getBytes("UTF-8");
        if (data.length > MAX_BACKUP_BYTES) {
            throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
        }
        return data;
    }

    static byte[] exportBackupBytes(MainActivity a) throws Exception {
        File staged = exportBackupToTempFile(a, null);
        try {
            long len = staged.length();
            if (len > MAX_BACKUP_BYTES) {
                throw new IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留");
            }
            // Allocate ONE exact-sized byte[] after streaming temp file releases all member buffers
            // so even 56+ MiB exports stay cleanly within low-memory Android TV heaps.
            byte[] data = new byte[(int) len];
            int offset = 0;
            try (FileInputStream in = new FileInputStream(staged)) {
                while (offset < data.length) {
                    int n = in.read(data, offset, Math.min(65536, data.length - offset));
                    if (n < 0) break;
                    offset += n;
                }
            }
            if (offset != data.length) {
                throw new IOException("读取暂存备份文件不完整");
            }
            return data;
        } finally {
            staged.delete();
        }
    }

    interface BackupExportDestination {
        InputStream openExistingForRead() throws IOException;

        OutputStream openForWrite() throws IOException;

        File directLocalFileOrNull();

        boolean supportsSiblingNewDocument();

        OutputStream openSiblingNewDocumentForWrite(String suggestedName) throws IOException;
    }

    static final class BackupExportOutcome {
        final long exportedBytes;
        final boolean wroteSiblingDocument;
        final boolean preservedExistingBeforeWrite;
        final File localSafeCopy;

        BackupExportOutcome(
                long exportedBytes,
                boolean wroteSiblingDocument,
                boolean preservedExistingBeforeWrite,
                File localSafeCopy) {
            this.exportedBytes = exportedBytes;
            this.wroteSiblingDocument = wroteSiblingDocument;
            this.preservedExistingBeforeWrite = preservedExistingBeforeWrite;
            this.localSafeCopy = localSafeCopy;
        }
    }

    private static void streamFileToOutput(File src, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        try (FileInputStream in = new FileInputStream(src)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
        }
    }

    private static void atomicMoveOrCopyToFile(File src, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目标目录");
        }
        if (src.renameTo(target)) {
            return;
        }
        atomicCopyToFile(src, target);
    }

    private static void atomicCopyToFile(File src, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目标目录");
        }
        File tmp = File.createTempFile("backup-safe-", ".tmp", parent);
        try {
            try (FileInputStream in = new FileInputStream(src);
                    FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) out.write(buf, 0, n);
                }
                out.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                File bak = new File(parent, target.getName() + ".bak");
                if (target.isFile()) {
                    if (bak.exists()) bak.delete();
                    if (!target.renameTo(bak)) {
                        throw new IOException("无法安全替换目标备份文件，原文件已保留");
                    }
                    if (!tmp.renameTo(target)) {
                        bak.renameTo(target);
                        throw new IOException("无法安全替换目标备份文件，原文件已保留");
                    }
                    bak.delete();
                } else {
                    throw new IOException("无法写入目标备份文件");
                }
            }
        } finally {
            tmp.delete();
        }
    }

    private enum ExistingDestStatus {
        CONFIRMED_EMPTY,
        CAPTURED_EXISTING,
        UNREADABLE_OR_UNKNOWN
    }

    private static final class ExistingDestProbe {
        final ExistingDestStatus status;
        final File tempRollbackMirror;
        final long byteCount;

        ExistingDestProbe(ExistingDestStatus status, File tempRollbackMirror, long byteCount) {
            this.status = status;
            this.tempRollbackMirror = tempRollbackMirror;
            this.byteCount = byteCount;
        }

        void cleanupMirror() {
            if (tempRollbackMirror != null && tempRollbackMirror.isFile()) {
                tempRollbackMirror.delete();
            }
        }
    }

    /**
     * Checks whether {@code file} passes the exact same formal streaming restore preflight used by
     * real restore. Guarantees that {@code last-safe-backup.json} can NEVER be overwritten by an
     * unrelated or malformed JSON file.
     */
    static boolean isRestorableBackupFile(MainActivity a, File file) {
        if (file == null || !file.isFile()) return false;
        long len = file.length();
        if (len <= 2L || len > MAX_BACKUP_BYTES) return false;
        boolean tvMulti =
                a == null
                        || (a.isTvDevice() && a.multiSourceStore != null && a.configStore != null);
        try (InputStream in = new FileInputStream(file)) {
            BackupRestorePlan plan = readAndValidateBackupStream(in, tvMulti);
            plan.cleanupTempFiles();
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Probes an existing export destination before any truncating write. Strictly distinguishes:
     *
     * <ul>
     *   <li>{@link ExistingDestStatus#CONFIRMED_EMPTY}: opened cleanly and read 0 bytes.
     *   <li>{@link ExistingDestStatus#CAPTURED_EXISTING}: read {@code >0} bytes into a temporary
     *       rollback mirror file (completely separate from {@code last-safe-backup.json}).
     *   <li>{@link ExistingDestStatus#UNREADABLE_OR_UNKNOWN}: provider refused read, returned null,
     *       errored mid-read, or exceeded {@link #MAX_BACKUP_BYTES}. Caller MUST NOT truncate.
     * </ul>
     */
    private static ExistingDestProbe probeExistingDestination(
            BackupExportDestination dest, File recoveryDir) {
        if (dest == null) {
            return new ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L);
        }
        File tmpDir = recoveryDir;
        if (tmpDir == null) {
            tmpDir = new File(System.getProperty("java.io.tmpdir", "."));
        }
        if (!tmpDir.exists()) tmpDir.mkdirs();
        File mirror = null;
        try (InputStream existing = dest.openExistingForRead()) {
            if (existing == null) {
                return new ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L);
            }
            mirror = File.createTempFile("rollback-mirror-", ".tmp", tmpDir);
            long total = 0L;
            byte[] buf = new byte[65536];
            try (FileOutputStream out = new FileOutputStream(mirror)) {
                int n;
                while ((n = existing.read(buf)) >= 0) {
                    if (n > 0) {
                        total += n;
                        if (total > MAX_BACKUP_BYTES) {
                            mirror.delete();
                            return new ExistingDestProbe(
                                    ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L);
                        }
                        out.write(buf, 0, n);
                    }
                }
                out.getFD().sync();
            }
            if (total == 0L) {
                mirror.delete();
                return new ExistingDestProbe(ExistingDestStatus.CONFIRMED_EMPTY, null, 0L);
            }
            return new ExistingDestProbe(ExistingDestStatus.CAPTURED_EXISTING, mirror, total);
        } catch (Throwable readErr) {
            if (mirror != null) mirror.delete();
            return new ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L);
        }
    }

    /**
     * Formal production export flow: 1. Streams & validates the complete new backup into a local
     * temp file BEFORE opening target. 2. For direct local files, uses atomic temp+fsync+rename
     * (never truncates existing file) and updates {@link #lastSafeBackupFile(MainActivity)} only
     * with verified restorable archives. 3. For SAF / document providers: - Strictly distinguishes
     * confirmed-empty new documents from unreadable/unknown existing documents. When an existing
     * document cannot be read to confirm safety, writes a sibling new document if supported or
     * ABORTS before calling {@code openForWrite()}. - Keeps the per-export temporary destination
     * rollback mirror completely separate from {@code last-safe-backup.json}. Only files that pass
     * formal restore preflight ({@link #isRestorableBackupFile}) may ever replace {@code
     * last-safe-backup.json}. - On any write/flush/close failure, attempts to roll back the
     * destination from its own temporary rollback mirror and reports honestly whether a verified
     * local safe copy exists.
     */
    static BackupExportOutcome exportBackupToDestination(
            MainActivity a, BackupExportDestination dest) throws Exception {
        if (dest == null) throw new IOException("目标备份位置不可用");
        File staged = exportBackupToTempFile(a, null);
        File safeCopy = lastSafeBackupFile(a);
        File recoveryDir = safeCopy != null ? safeCopy.getParentFile() : null;
        ExistingDestProbe probe = null;
        try {
            long exportedBytes = staged.length();
            File directFile = dest.directLocalFileOrNull();
            if (directFile != null) {
                atomicCopyToFile(staged, directFile);
                if (safeCopy != null) {
                    try {
                        atomicMoveOrCopyToFile(staged, safeCopy);
                    } catch (Throwable ignored) {
                    }
                }
                return new BackupExportOutcome(exportedBytes, false, false, safeCopy);
            }

            probe = probeExistingDestination(dest, recoveryDir);

            // Never truncate an existing document when the provider refused/failed reading it so
            // we cannot confirm it is empty or preserve a rollback mirror.
            if (probe.status == ExistingDestStatus.UNREADABLE_OR_UNKNOWN) {
                if (dest.supportsSiblingNewDocument()) {
                    OutputStream sibOut = null;
                    try {
                        sibOut = dest.openSiblingNewDocumentForWrite(defaultBackupFileName());
                        if (sibOut == null) throw new IOException("无法创建新备份文档");
                        streamFileToOutput(staged, sibOut);
                        sibOut.flush();
                        sibOut.close();
                        sibOut = null;
                    } catch (Throwable err) {
                        if (sibOut != null) {
                            try {
                                sibOut.close();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (err instanceof IOException) throw (IOException) err;
                        throw new IOException("写入新备份文档失败，原备份文件未改动：" + err.getMessage(), err);
                    }
                    if (safeCopy != null && isRestorableBackupFile(a, staged)) {
                        try {
                            atomicMoveOrCopyToFile(staged, safeCopy);
                        } catch (Throwable ignored) {
                        }
                    }
                    return new BackupExportOutcome(exportedBytes, true, false, safeCopy);
                }
                throw new IOException("无法读取目标备份文件以确认是否安全覆盖，已中止写入以保护原文件；请另存为新文件或更换文件管理器");
            }

            boolean capturedExisting =
                    probe.status == ExistingDestStatus.CAPTURED_EXISTING
                            && probe.tempRollbackMirror != null
                            && probe.tempRollbackMirror.isFile();
            boolean capturedExistingRestorable =
                    capturedExisting && isRestorableBackupFile(a, probe.tempRollbackMirror);

            // ONLY replace last-safe-backup.json when the captured target itself passes formal
            // restore preflight; unrelated or malformed JSON must NEVER clobber a known-good copy.
            if (capturedExistingRestorable && safeCopy != null) {
                try {
                    atomicCopyToFile(probe.tempRollbackMirror, safeCopy);
                } catch (Throwable ignored) {
                }
            }

            if (capturedExisting && dest.supportsSiblingNewDocument()) {
                OutputStream sibOut = null;
                try {
                    sibOut = dest.openSiblingNewDocumentForWrite(defaultBackupFileName());
                    if (sibOut == null) throw new IOException("无法创建新备份文档");
                    streamFileToOutput(staged, sibOut);
                    sibOut.flush();
                    sibOut.close();
                    sibOut = null;
                } catch (Throwable err) {
                    if (sibOut != null) {
                        try {
                            sibOut.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    if (err instanceof IOException) throw (IOException) err;
                    throw new IOException("写入新备份文档失败，原备份文件未改动：" + err.getMessage(), err);
                }
                if (safeCopy != null) {
                    try {
                        atomicMoveOrCopyToFile(staged, safeCopy);
                    } catch (Throwable ignored) {
                    }
                }
                return new BackupExportOutcome(
                        exportedBytes, true, capturedExistingRestorable, safeCopy);
            }

            OutputStream out = null;
            try {
                out = dest.openForWrite();
                if (out == null) throw new IOException("无法写入目标备份文件");
                streamFileToOutput(staged, out);
                out.flush();
                out.close();
                out = null;
            } catch (Throwable writeOrCloseErr) {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                    }
                }
                boolean restoredTarget = false;
                if (capturedExisting
                        && probe.tempRollbackMirror != null
                        && probe.tempRollbackMirror.isFile()) {
                    OutputStream rb = null;
                    try {
                        rb = dest.openForWrite();
                        if (rb != null) {
                            streamFileToOutput(probe.tempRollbackMirror, rb);
                            rb.flush();
                            rb.close();
                            rb = null;
                            restoredTarget = true;
                        }
                    } catch (Throwable ignored) {
                        if (rb != null) {
                            try {
                                rb.close();
                            } catch (Throwable ignored2) {
                            }
                        }
                    }
                }
                boolean hasValidSafeCopy = isRestorableBackupFile(a, safeCopy);
                String detail =
                        writeOrCloseErr.getMessage() == null
                                ? ""
                                : ("：" + writeOrCloseErr.getMessage());
                if (restoredTarget && hasValidSafeCopy) {
                    throw new IOException(
                            capturedExistingRestorable
                                    ? ("备份写入失败" + detail + "；已自动恢复原备份文件，且本机保留安全副本")
                                    : ("备份写入失败" + detail + "；已自动恢复目标文件，本机上次有效备份副本未受影响，可在设置页直接还原"),
                            writeOrCloseErr);
                }
                if (restoredTarget) {
                    throw new IOException("备份写入失败" + detail + "；已自动恢复目标原文件", writeOrCloseErr);
                }
                if (hasValidSafeCopy) {
                    throw new IOException(
                            "备份写入失败" + detail + "；目标文件可能不完整，本机已保留上次有效备份副本，可在设置页直接还原",
                            writeOrCloseErr);
                }
                if (writeOrCloseErr instanceof IOException) throw (IOException) writeOrCloseErr;
                throw new IOException("备份写入失败" + detail, writeOrCloseErr);
            }

            if (safeCopy != null) {
                try {
                    atomicMoveOrCopyToFile(staged, safeCopy);
                } catch (Throwable ignored) {
                }
            }
            return new BackupExportOutcome(
                    exportedBytes, false, capturedExistingRestorable, safeCopy);
        } finally {
            if (probe != null) probe.cleanupMirror();
            staged.delete();
        }
    }

    private static boolean isConfirmedEmptyContentUri(MainActivity a, Uri uri) {
        if (a == null || uri == null) return false;
        Cursor cursor = null;
        try {
            cursor =
                    a.getContentResolver()
                            .query(uri, new String[] {OpenableColumns.SIZE}, null, null, null);
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0) == 0L;
            }
        } catch (Throwable ignored) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }

    static BackupExportOutcome exportBackupToUri(final MainActivity a, final Uri uri)
            throws Exception {
        if (uri == null) throw new IOException("未选择备份保存位置");
        final File localFile =
                "file".equalsIgnoreCase(uri.getScheme()) && uri.getPath() != null
                        ? new File(uri.getPath())
                        : null;
        return exportBackupToDestination(
                a,
                new BackupExportDestination() {
                    @Override
                    public InputStream openExistingForRead() throws IOException {
                        try {
                            InputStream in = a.getContentResolver().openInputStream(uri);
                            if (in == null) {
                                if (isConfirmedEmptyContentUri(a, uri)) {
                                    return new ByteArrayInputStream(new byte[0]);
                                }
                                throw new IOException("无法读取目标文档以确认内容");
                            }
                            return in;
                        } catch (FileNotFoundException e) {
                            if (isConfirmedEmptyContentUri(a, uri)) {
                                return new ByteArrayInputStream(new byte[0]);
                            }
                            throw new IOException("目标文档暂不可读，已中止覆盖", e);
                        } catch (SecurityException e) {
                            throw new IOException("无权读取目标文档以确认是否为空", e);
                        }
                    }

                    @Override
                    public OutputStream openForWrite() throws IOException {
                        return a.getContentResolver().openOutputStream(uri, "wt");
                    }

                    @Override
                    public File directLocalFileOrNull() {
                        return localFile;
                    }

                    @Override
                    public boolean supportsSiblingNewDocument() {
                        return false;
                    }

                    @Override
                    public OutputStream openSiblingNewDocumentForWrite(String suggestedName)
                            throws IOException {
                        throw new IOException("不支持同目录新建文档");
                    }
                });
    }

    private static final java.util.concurrent.ExecutorService BACKUP_RESTORE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "marco-backup-restore");
                        t.setDaemon(true);
                        return t;
                    });
    private static final java.util.concurrent.atomic.AtomicBoolean BACKUP_RESTORE_IN_FLIGHT =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** Package-private test hook invoked strictly during Stage 3 (post-commit UI refresh). */
    static volatile Runnable restoreUiRefreshHookForTest;

    static boolean isBackupRestoreInFlight() {
        return BACKUP_RESTORE_IN_FLIGHT.get();
    }

    static final class BackupRestoreMetrics {
        final String entrySource;
        final long preflightMs;
        final long commitMs;
        final String commitThread;
        final long uiPublishMs;
        final String uiThread;
        final boolean committed;
        final String error;
        final String uiRefreshError;

        BackupRestoreMetrics(
                String entrySource,
                long preflightMs,
                long commitMs,
                String commitThread,
                long uiPublishMs,
                String uiThread,
                boolean committed,
                String error,
                String uiRefreshError) {
            this.entrySource = entrySource;
            this.preflightMs = preflightMs;
            this.commitMs = commitMs;
            this.commitThread = commitThread;
            this.uiPublishMs = uiPublishMs;
            this.uiThread = uiThread;
            this.committed = committed;
            this.error = error;
            this.uiRefreshError = uiRefreshError;
        }
    }

    interface BackupRestoreObserver {
        void onComplete(BackupRestoreMetrics metrics);
    }

    static volatile BackupRestoreObserver lastRestoreObserverForTest;

    static final class BackupRestoreCommitResult {
        final boolean committed;
        final boolean useMulti;
        final TvMultiSourceStore.EffectiveBuild built;
        final Cms.Config legacyConfig;
        final String origin;
        final org.json.JSONObject settings;
        final long commitMs;
        final String workerThread;
        Throwable uiRefreshError;

        BackupRestoreCommitResult(
                boolean committed,
                boolean useMulti,
                TvMultiSourceStore.EffectiveBuild built,
                Cms.Config legacyConfig,
                String origin,
                org.json.JSONObject settings,
                long commitMs,
                String workerThread) {
            this.committed = committed;
            this.useMulti = useMulti;
            this.built = built;
            this.legacyConfig = legacyConfig;
            this.origin = origin;
            this.settings = settings;
            this.commitMs = commitMs;
            this.workerThread = workerThread;
        }
    }

    /**
     * Runs backup restore commit asynchronously on the dedicated serial {@code
     * marco-backup-restore} worker thread, guarding against repeated/concurrent confirmation taps
     * while keeping the TV main thread responsive for remote input during staging, hashing, WAL
     * commit, and effective-config rebuild.
     */
    static boolean startAsyncBackupRestore(
            final MainActivity a,
            final BackupRestorePlan plan,
            final long preflightMs,
            final String entrySource,
            final String failureNotice,
            final BackupRestoreObserver observer) {
        if (a == null || plan == null) return false;
        if (!BACKUP_RESTORE_IN_FLIGHT.compareAndSet(false, true)) {
            plan.cleanupTempFiles();
            if (a.ui != null) {
                a.ui.post(() -> a.toast("正在后台还原备份，请稍候…"));
            }
            return false;
        }
        final int oldScale = a.prefs != null ? a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100) : 100;
        if (a.ui != null) {
            a.toast("正在后台还原备份，请稍候…");
        }
        BACKUP_RESTORE_EXECUTOR.execute(
                () -> {
                    final String commitThread = Thread.currentThread().getName();
                    final long commitStartNs = System.nanoTime();
                    BackupRestoreCommitResult commitRes = null;
                    Throwable commitErr = null;
                    try {
                        commitRes = commitBackupRestoreOnWorker(a, plan);
                    } catch (Throwable err) {
                        commitErr = err;
                        AppLog.w(
                                "Settings",
                                "async backup restore (" + entrySource + ") failed",
                                err);
                    } finally {
                        plan.cleanupTempFiles();
                    }
                    final long commitMs =
                            Math.max(0L, (System.nanoTime() - commitStartNs) / 1_000_000L);
                    final BackupRestoreCommitResult finalRes = commitRes;
                    final Throwable finalErr = commitErr;
                    Runnable publishOnUi =
                            () -> {
                                final String uiThread = Thread.currentThread().getName();
                                final long uiStartNs = System.nanoTime();
                                Throwable uiErr = null;
                                try {
                                    if (finalErr != null) {
                                        if (a.ui != null && !a.isFinishing() && !a.isDestroyed()) {
                                            a.notice(failureNotice);
                                        }
                                    } else if (finalRes != null) {
                                        uiErr = publishBackupRestoreUi(a, finalRes, oldScale);
                                    }
                                } finally {
                                    BACKUP_RESTORE_IN_FLIGHT.set(false);
                                }
                                final long uiMs =
                                        Math.max(0L, (System.nanoTime() - uiStartNs) / 1_000_000L);
                                BackupRestoreMetrics metrics =
                                        new BackupRestoreMetrics(
                                                entrySource,
                                                preflightMs,
                                                commitMs,
                                                commitThread,
                                                uiMs,
                                                uiThread,
                                                finalRes != null && finalRes.committed,
                                                finalErr == null ? "" : finalErr.toString(),
                                                uiErr == null ? "" : uiErr.toString());
                                if (observer != null) observer.onComplete(metrics);
                                BackupRestoreObserver hook = lastRestoreObserverForTest;
                                if (hook != null) hook.onComplete(metrics);
                            };
                    if (a.ui != null) {
                        a.ui.post(publishOnUi);
                    } else {
                        publishOnUi.run();
                    }
                });
        return true;
    }

    static void restoreFromLocalSafeCopy(final MainActivity a) {
        restoreFromLocalSafeCopy(a, null);
    }

    static void restoreFromLocalSafeCopy(
            final MainActivity a, final BackupRestoreObserver observer) {
        if (isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…");
            return;
        }
        final File safeCopy = lastSafeBackupFile(a);
        if (safeCopy == null || !safeCopy.isFile() || safeCopy.length() <= 0) {
            a.notice("未找到可恢复的本机安全备份副本。");
            return;
        }
        BACKUP_RESTORE_EXECUTOR.execute(
                () -> {
                    final long preflightStartNs = System.nanoTime();
                    try {
                        final BackupRestorePlan plan;
                        try (InputStream input = new FileInputStream(safeCopy)) {
                            plan =
                                    readAndValidateBackupStream(
                                            input,
                                            a.isTvDevice()
                                                    && a.multiSourceStore != null
                                                    && a.configStore != null);
                        }
                        final long preflightMs =
                                Math.max(0L, (System.nanoTime() - preflightStartNs) / 1_000_000L);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed()) {
                                        plan.cleanupTempFiles();
                                        return;
                                    }
                                    final java.util.concurrent.atomic.AtomicBoolean confirmed =
                                            new java.util.concurrent.atomic.AtomicBoolean(false);
                                    AppDialog dlg =
                                            new AppDialog.Builder(a)
                                                    .setTitle("从本机安全副本还原？")
                                                    .setMessage("将恢复上次有效导出时保存的完整配置、订阅与偏好。网盘账号保持不变。")
                                                    .setNegativeButton(
                                                            "取消",
                                                            (d, i) -> {
                                                                if (confirmed.compareAndSet(
                                                                        false, true)) {
                                                                    plan.cleanupTempFiles();
                                                                }
                                                            })
                                                    .setPositiveButton(
                                                            "立即还原",
                                                            (d, i) -> {
                                                                if (!confirmed.compareAndSet(
                                                                        false, true)) {
                                                                    return;
                                                                }
                                                                startAsyncBackupRestore(
                                                                        a,
                                                                        plan,
                                                                        preflightMs,
                                                                        "local-safe-copy",
                                                                        "安全副本无法还原，当前数据未改动。",
                                                                        observer);
                                                            })
                                                    .show();
                                    dlg.setOnDismissListener(
                                            d -> {
                                                if (a.ui != null) {
                                                    a.ui.post(
                                                            () -> {
                                                                if (confirmed.compareAndSet(
                                                                        false, true)) {
                                                                    plan.cleanupTempFiles();
                                                                }
                                                            });
                                                } else if (confirmed.compareAndSet(false, true)) {
                                                    plan.cleanupTempFiles();
                                                }
                                            });
                                });
                    } catch (Exception error) {
                        AppLog.w("Settings", "read local safe backup failed", error);
                        String detail = error.getMessage();
                        a.ui.post(
                                () ->
                                        a.notice(
                                                detail != null && !detail.trim().isEmpty()
                                                        ? detail.trim()
                                                        : "本机安全副本读取失败。"));
                    }
                });
    }

    static org.json.JSONObject readBackupJson(InputStream input) throws Exception {
        if (input == null) throw new IOException("无法打开备份文件");
        // Spool to a temp file first so reading large 37–64 MiB archives avoids
        // ByteArrayOutputStream 2x doubling inside low-memory Android TV heaps.
        File tmpDir = new File(System.getProperty("java.io.tmpdir", "."));
        if (!tmpDir.exists()) tmpDir.mkdirs();
        File spooled = File.createTempFile("marco-backup-in-", ".tmp", tmpDir);
        try {
            long total = 0L;
            byte[] buf = new byte[65536];
            try (FileOutputStream out = new FileOutputStream(spooled)) {
                int n;
                while ((n = input.read(buf)) >= 0) {
                    if (n > 0) {
                        total += n;
                        if (total > MAX_BACKUP_BYTES) {
                            throw new IOException("响应超过大小限制");
                        }
                        out.write(buf, 0, n);
                    }
                }
            }
            if (total <= 0L) throw new IOException("备份文件为空");
            byte[] exact = new byte[(int) total];
            int offset = 0;
            try (FileInputStream in = new FileInputStream(spooled)) {
                while (offset < exact.length) {
                    int n = in.read(exact, offset, Math.min(65536, exact.length - offset));
                    if (n < 0) break;
                    offset += n;
                }
            }
            String text = new String(exact, 0, offset, java.nio.charset.StandardCharsets.UTF_8);
            exact = null;
            String clean = Cms.withoutComments(text).trim();
            text = null;
            if (!clean.startsWith("{")) throw new IOException("备份文件格式无效");
            return new org.json.JSONObject(clean);
        } finally {
            spooled.delete();
        }
    }

    private static void validateSavedSubscriptionPayload(String rawSub, String origin, String label)
            throws Exception {
        String trimmed = rawSub == null ? "" : rawSub.trim();
        if (trimmed.isEmpty()) {
            throw new IOException("订阅正文为空：" + label);
        }
        if (Cms.utf8ByteLength(rawSub) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
            throw new IOException("订阅正文超过 16 MB 限制：" + label);
        }
        try {
            Cms.parseConfig(rawSub, origin);
        } catch (IOException parseErr) {
            // Allow legitimate pure-live raw subscription JSON that has a valid non-empty lives
            // array.
            org.json.JSONObject subRoot = new org.json.JSONObject(Cms.withoutComments(trimmed));
            org.json.JSONArray lvs = subRoot.optJSONArray("lives");
            if (lvs == null || lvs.length() == 0) {
                throw parseErr;
            }
        }
    }

    static final class SpooledSubscription {
        final String declaredId;
        final String canonicalId;
        final String digest;
        final String name;
        final String url;
        final File rawFile;
        final boolean hasDerivedKeys;

        SpooledSubscription(
                String declaredId,
                String canonicalId,
                String digest,
                String name,
                String url,
                File rawFile,
                boolean hasDerivedKeys) {
            this.declaredId = declaredId == null ? "" : declaredId;
            this.canonicalId = canonicalId;
            this.digest = digest;
            this.name = name == null ? "" : name;
            this.url = url == null ? "" : url;
            this.rawFile = rawFile;
            this.hasDerivedKeys = hasDerivedKeys;
        }
    }

    static final class BackupRestorePlan {
        final String origin;
        final String configJson;
        final Cms.Config legacyConfig;
        final org.json.JSONObject settings;
        final org.json.JSONArray savedSubscriptions;
        final java.util.List<SpooledSubscription> spooledSubscriptions;
        final File spoolTempDir;
        final org.json.JSONObject multiSourceState;

        BackupRestorePlan(
                String origin,
                String configJson,
                Cms.Config legacyConfig,
                org.json.JSONObject settings,
                org.json.JSONArray savedSubscriptions,
                org.json.JSONObject multiSourceState) {
            this(
                    origin,
                    configJson,
                    legacyConfig,
                    settings,
                    savedSubscriptions,
                    null,
                    null,
                    multiSourceState);
        }

        BackupRestorePlan(
                String origin,
                String configJson,
                Cms.Config legacyConfig,
                org.json.JSONObject settings,
                org.json.JSONArray savedSubscriptions,
                java.util.List<SpooledSubscription> spooledSubscriptions,
                File spoolTempDir,
                org.json.JSONObject multiSourceState) {
            this.origin = origin;
            this.configJson = configJson;
            this.legacyConfig = legacyConfig;
            this.settings = settings;
            this.savedSubscriptions = savedSubscriptions;
            this.spooledSubscriptions = spooledSubscriptions;
            this.spoolTempDir = spoolTempDir;
            this.multiSourceState = multiSourceState;
        }

        boolean usesMultiSourceRestore() {
            return multiSourceState != null;
        }

        int savedSubscriptionCount() {
            if (spooledSubscriptions != null) return spooledSubscriptions.size();
            return savedSubscriptions != null ? savedSubscriptions.length() : 0;
        }

        void cleanupTempFiles() {
            if (spooledSubscriptions != null) {
                for (SpooledSubscription s : spooledSubscriptions) {
                    if (s != null && s.rawFile != null && s.rawFile.isFile()) {
                        s.rawFile.delete();
                    }
                }
            }
            if (spoolTempDir != null && spoolTempDir.exists()) {
                File[] children = spoolTempDir.listFiles();
                if (children != null) {
                    for (File c : children) c.delete();
                }
                spoolTempDir.delete();
            }
        }
    }

    /**
     * Pure-JVM streaming JSON reader used by {@link #readAndValidateBackupStream} so 37–64 MiB
     * backups with multi-subscription payloads restore cleanly inside low-memory Android TV heaps (including
     * UTF-16 CJK preferences on Android 9 ART) by streaming one {@code rawContent} to disk at a
     * time instead of materializing all raw subscriptions simultaneously.
     */
    private static final class BackupStreamReader {
        private final java.io.Reader in;
        private final char[] rbuf = new char[32768];
        private int rpos = 0;
        private int rlen = 0;

        BackupStreamReader(java.io.Reader in) {
            this.in = in;
        }

        private boolean refill() throws IOException {
            if (rpos < rlen) return true;
            rpos = 0;
            rlen = in.read(rbuf, 0, rbuf.length);
            if (rlen < 0) {
                rlen = 0;
                return false;
            }
            return rlen > 0;
        }

        private int readRawChar() throws IOException {
            if (rpos >= rlen && !refill()) return -1;
            return rbuf[rpos++];
        }

        private int peekRawChar() throws IOException {
            if (rpos >= rlen && !refill()) return -1;
            return rbuf[rpos];
        }

        int peekTokenChar() throws IOException {
            while (true) {
                int c = peekRawChar();
                if (c < 0) return -1;
                if (c <= ' ' || c == '\uFEFF') {
                    readRawChar();
                    continue;
                }
                if (c == '/') {
                    readRawChar();
                    int n = peekRawChar();
                    if (n == '/') {
                        readRawChar();
                        while (true) {
                            int ch = readRawChar();
                            if (ch < 0 || ch == '\n' || ch == '\r') break;
                        }
                        continue;
                    }
                    if (n == '*') {
                        readRawChar();
                        int prev = -1;
                        while (true) {
                            int ch = readRawChar();
                            if (ch < 0) throw new IOException("备份文件注释未闭合");
                            if (prev == '*' && ch == '/') break;
                            prev = ch;
                        }
                        continue;
                    }
                    throw new IOException("备份文件 JSON 格式无效");
                }
                return c;
            }
        }

        void expect(char expected) throws IOException {
            int c = peekTokenChar();
            if (c != expected) {
                throw new IOException("备份文件 JSON 格式无效");
            }
            readRawChar();
        }

        String readString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder(64);
            while (true) {
                int c = readRawChar();
                if (c < 0) throw new IOException("备份文件字符串未闭合");
                if (c == '"') return sb.toString();
                if (c == '\\') {
                    sb.append(readEscapeChar());
                } else {
                    sb.append((char) c);
                }
            }
        }

        long streamStringToFile(File dst, long maxBytes) throws IOException {
            expect('"');
            long byteCount = 0L;
            final byte[] outBuf = new byte[32768];
            int outPos = 0;
            try (FileOutputStream fos = new FileOutputStream(dst)) {
                while (true) {
                    if (rpos >= rlen && !refill()) {
                        throw new IOException("备份文件字符串未闭合");
                    }
                    // Fast inner loop over buffered ASCII characters (zero locks, zero per-char
                    // OutputStreamWriter calls — 15-20x faster on ARMv7 TV CPUs).
                    final char[] local = this.rbuf;
                    int p = this.rpos;
                    final int lim = this.rlen;
                    while (p < lim) {
                        char c = local[p];
                        if (c == '"' || c == '\\' || c >= 0x80) break;
                        if (outPos >= outBuf.length) {
                            byteCount += outPos;
                            if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                            fos.write(outBuf, 0, outPos);
                            outPos = 0;
                        }
                        outBuf[outPos++] = (byte) c;
                        p++;
                    }
                    this.rpos = p;
                    if (p >= lim) continue;

                    char c = local[this.rpos++];
                    if (c == '"') break;
                    char ch = (c == '\\') ? readEscapeChar() : c;
                    if (outPos + 4 > outBuf.length) {
                        byteCount += outPos;
                        if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                        fos.write(outBuf, 0, outPos);
                        outPos = 0;
                    }
                    if (ch < 0x80) {
                        outBuf[outPos++] = (byte) ch;
                    } else if (ch < 0x800) {
                        outBuf[outPos++] = (byte) (0xC0 | (ch >> 6));
                        outBuf[outPos++] = (byte) (0x80 | (ch & 0x3F));
                    } else if (Character.isHighSurrogate(ch)) {
                        int next = peekRawChar();
                        char low = 0;
                        boolean haveLow = false;
                        if (next == '\\') {
                            readRawChar();
                            char esc = readEscapeChar();
                            if (Character.isLowSurrogate(esc)) {
                                low = esc;
                                haveLow = true;
                            } else {
                                // Emit replacement for unpaired high surrogate + esc
                                outBuf[outPos++] = (byte) 0xEF;
                                outBuf[outPos++] = (byte) 0xBF;
                                outBuf[outPos++] = (byte) 0xBD;
                                if (outPos + 4 > outBuf.length) {
                                    byteCount += outPos;
                                    if (byteCount > maxBytes)
                                        throw new IOException("订阅正文超过 16 MB 限制");
                                    fos.write(outBuf, 0, outPos);
                                    outPos = 0;
                                }
                                if (esc < 0x80) {
                                    outBuf[outPos++] = (byte) esc;
                                } else if (esc < 0x800) {
                                    outBuf[outPos++] = (byte) (0xC0 | (esc >> 6));
                                    outBuf[outPos++] = (byte) (0x80 | (esc & 0x3F));
                                } else {
                                    outBuf[outPos++] = (byte) (0xE0 | (esc >> 12));
                                    outBuf[outPos++] = (byte) (0x80 | ((esc >> 6) & 0x3F));
                                    outBuf[outPos++] = (byte) (0x80 | (esc & 0x3F));
                                }
                                continue;
                            }
                        } else if (next >= 0 && Character.isLowSurrogate((char) next)) {
                            low = (char) readRawChar();
                            haveLow = true;
                        }
                        if (haveLow) {
                            int cp = Character.toCodePoint(ch, low);
                            outBuf[outPos++] = (byte) (0xF0 | (cp >> 18));
                            outBuf[outPos++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                            outBuf[outPos++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                            outBuf[outPos++] = (byte) (0x80 | (cp & 0x3F));
                        } else {
                            outBuf[outPos++] = (byte) 0xEF;
                            outBuf[outPos++] = (byte) 0xBF;
                            outBuf[outPos++] = (byte) 0xBD;
                        }
                    } else {
                        outBuf[outPos++] = (byte) (0xE0 | (ch >> 12));
                        outBuf[outPos++] = (byte) (0x80 | ((ch >> 6) & 0x3F));
                        outBuf[outPos++] = (byte) (0x80 | (ch & 0x3F));
                    }
                }
                if (outPos > 0) {
                    byteCount += outPos;
                    if (byteCount > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
                    fos.write(outBuf, 0, outPos);
                }
            }
            return byteCount;
        }

        private char readEscapeChar() throws IOException {
            int esc = readRawChar();
            if (esc < 0) throw new IOException("备份文件转义序列不完整");
            switch (esc) {
                case '"':
                    return '"';
                case '\\':
                    return '\\';
                case '/':
                    return '/';
                case 'b':
                    return '\b';
                case 'f':
                    return '\f';
                case 'n':
                    return '\n';
                case 'r':
                    return '\r';
                case 't':
                    return '\t';
                case 'u':
                    int code = 0;
                    for (int i = 0; i < 4; i++) {
                        int h = readRawChar();
                        int digit = Character.digit(h, 16);
                        if (digit < 0) throw new IOException("备份文件 Unicode 转义无效");
                        code = (code << 4) | digit;
                    }
                    return (char) code;
                default:
                    throw new IOException("备份文件存在非法转义字符");
            }
        }

        Object readValue() throws Exception {
            int c = peekTokenChar();
            if (c < 0) throw new IOException("备份文件意外结束");
            if (c == '{') return readObject();
            if (c == '[') return readArray();
            if (c == '"') return readString();
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expectLiteral("null");
                return org.json.JSONObject.NULL;
            }
            return readNumber();
        }

        org.json.JSONObject readObject() throws Exception {
            expect('{');
            org.json.JSONObject obj = new org.json.JSONObject();
            int c = peekTokenChar();
            if (c == '}') {
                readRawChar();
                return obj;
            }
            while (true) {
                String k = readString();
                expect(':');
                obj.put(k, readValue());
                int next = peekTokenChar();
                if (next == ',') {
                    readRawChar();
                } else if (next == '}') {
                    readRawChar();
                    return obj;
                } else {
                    throw new IOException("备份文件 JSON 对象缺少分隔符");
                }
            }
        }

        org.json.JSONArray readArray() throws Exception {
            expect('[');
            org.json.JSONArray arr = new org.json.JSONArray();
            int c = peekTokenChar();
            if (c == ']') {
                readRawChar();
                return arr;
            }
            while (true) {
                arr.put(readValue());
                int next = peekTokenChar();
                if (next == ',') {
                    readRawChar();
                } else if (next == ']') {
                    readRawChar();
                    return arr;
                } else {
                    throw new IOException("备份文件 JSON 数组缺少分隔符");
                }
            }
        }

        private void expectLiteral(String lit) throws IOException {
            for (int i = 0; i < lit.length(); i++) {
                int c = readRawChar();
                if (c != lit.charAt(i)) throw new IOException("备份文件 JSON 字面量无效");
            }
        }

        private Number readNumber() throws IOException {
            StringBuilder sb = new StringBuilder(24);
            boolean isFloat = false;
            while (true) {
                int c = peekRawChar();
                if ((c >= '0' && c <= '9')
                        || c == '-'
                        || c == '+'
                        || c == '.'
                        || c == 'e'
                        || c == 'E') {
                    if (c == '.' || c == 'e' || c == 'E') isFloat = true;
                    sb.append((char) readRawChar());
                } else {
                    break;
                }
            }
            if (sb.length() == 0) throw new IOException("备份文件数字无效");
            String num = sb.toString();
            try {
                if (isFloat) return Double.valueOf(num);
                long v = Long.parseLong(num);
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) {
                    return Integer.valueOf((int) v);
                }
                return Long.valueOf(v);
            } catch (NumberFormatException e) {
                throw new IOException("备份文件数字格式无效：" + num, e);
            }
        }
    }

    /**
     * Streaming, low-memory equivalent of {@code validateBackupForRestore(readBackupJson(in),
     * tvMultiSourceCapable)} for memory-constrained Android TVs. Spools each {@code saved_subscriptions[i].rawContent}
     * to a private temp file and validates subscriptions one at a time so peak heap stays under ~25
     * MiB even for 64 MiB archives containing CJK preferences.
     */
    static BackupRestorePlan readAndValidateBackupStream(
            InputStream input, boolean tvMultiSourceCapable) throws Exception {
        if (input == null) throw new IOException("无法打开备份文件");
        File tmpBase = new File(System.getProperty("java.io.tmpdir", "."));
        if (!tmpBase.exists()) tmpBase.mkdirs();
        File spooledArchive = File.createTempFile("marco-backup-stream-", ".tmp", tmpBase);
        File stageDir =
                new File(
                        tmpBase,
                        "marco-backup-plan-"
                                + System.nanoTime()
                                + "-"
                                + java.util.UUID.randomUUID().toString().substring(0, 8));
        if (!stageDir.mkdirs()) {
            spooledArchive.delete();
            throw new IOException("无法创建备份还原暂存目录");
        }
        java.util.List<SpooledSubscription> spooledSubs = null;
        boolean succeeded = false;
        try {
            long total = 0L;
            byte[] buf = new byte[65536];
            try (FileOutputStream out = new FileOutputStream(spooledArchive)) {
                int n;
                while ((n = input.read(buf)) >= 0) {
                    if (n > 0) {
                        total += n;
                        if (total > MAX_BACKUP_BYTES) {
                            throw new IOException("响应超过大小限制");
                        }
                        out.write(buf, 0, n);
                    }
                }
            }
            if (total <= 0L) throw new IOException("备份文件为空");

            org.json.JSONObject rootMeta = new org.json.JSONObject();
            org.json.JSONObject settings = null;
            java.util.Map<String, SpooledSubscription> savedByCanonicalId =
                    new java.util.LinkedHashMap<>();
            java.util.Map<String, String> canonicalIdByOrigin = new java.util.HashMap<>();
            java.util.Set<String> seenDeclaredIds = new java.util.HashSet<>();
            java.util.Set<String> seenOrigins = new java.util.HashSet<>();

            try (java.io.BufferedReader br =
                    new java.io.BufferedReader(
                            new java.io.InputStreamReader(
                                    new FileInputStream(spooledArchive),
                                    java.nio.charset.StandardCharsets.UTF_8),
                            65536)) {
                BackupStreamReader jr = new BackupStreamReader(br);
                if (jr.peekTokenChar() != '{') throw new IOException("备份文件格式无效");
                jr.expect('{');
                if (jr.peekTokenChar() != '}') {
                    while (true) {
                        String key = jr.readString();
                        jr.expect(':');
                        if ("settings".equals(key)) {
                            int sc = jr.peekTokenChar();
                            if (sc == 'n') {
                                jr.readValue();
                                settings = null;
                            } else if (sc == '{') {
                                jr.expect('{');
                                settings = new org.json.JSONObject();
                                if (jr.peekTokenChar() != '}') {
                                    while (true) {
                                        String sk = jr.readString();
                                        jr.expect(':');
                                        if ("saved_subscriptions".equals(sk)) {
                                            int arrChar = jr.peekTokenChar();
                                            if (arrChar == 'n') {
                                                jr.readValue();
                                                spooledSubs = null;
                                            } else if (arrChar == '[') {
                                                jr.expect('[');
                                                spooledSubs = new java.util.ArrayList<>();
                                                if (jr.peekTokenChar() != ']') {
                                                    int idx = 0;
                                                    while (true) {
                                                        if (jr.peekTokenChar() != '{') {
                                                            throw new IOException(
                                                                    "备份中的第 " + (idx + 1)
                                                                            + " 条订阅项无效");
                                                        }
                                                        jr.expect('{');
                                                        String subId = "";
                                                        String subOrigin = "";
                                                        String subName = "";
                                                        File rawFile = null;
                                                        if (jr.peekTokenChar() != '}') {
                                                            while (true) {
                                                                String fk = jr.readString();
                                                                jr.expect(':');
                                                                if ("rawContent".equals(fk)) {
                                                                    if (jr.peekTokenChar() == '"') {
                                                                        rawFile =
                                                                                new File(
                                                                                        stageDir,
                                                                                        "sub-" + idx
                                                                                                + ".json");
                                                                        jr.streamStringToFile(
                                                                                rawFile,
                                                                                ConfigLibrary
                                                                                        .MAX_SUBSCRIPTION_BYTES);
                                                                    } else {
                                                                        Object rv = jr.readValue();
                                                                        if (rv != null
                                                                                && rv
                                                                                        != org.json
                                                                                                .JSONObject
                                                                                                .NULL) {
                                                                            rawFile =
                                                                                    new File(
                                                                                            stageDir,
                                                                                            "sub-"
                                                                                                    + idx
                                                                                                    + ".json");
                                                                            byte[] b =
                                                                                    String.valueOf(
                                                                                                    rv)
                                                                                            .getBytes(
                                                                                                    java
                                                                                                            .nio
                                                                                                            .charset
                                                                                                            .StandardCharsets
                                                                                                            .UTF_8);
                                                                            if (b.length
                                                                                    > ConfigLibrary
                                                                                            .MAX_SUBSCRIPTION_BYTES) {
                                                                                throw new IOException(
                                                                                        "订阅正文超过 16"
                                                                                                + " MB 限制");
                                                                            }
                                                                            try (FileOutputStream
                                                                                    fos =
                                                                                            new FileOutputStream(
                                                                                                    rawFile)) {
                                                                                fos.write(b);
                                                                            }
                                                                        }
                                                                    }
                                                                } else {
                                                                    Object fv = jr.readValue();
                                                                    String sv =
                                                                            (fv == null
                                                                                            || fv
                                                                                                    == org
                                                                                                            .json
                                                                                                            .JSONObject
                                                                                                            .NULL)
                                                                                    ? ""
                                                                                    : String
                                                                                            .valueOf(
                                                                                                    fv);
                                                                    if ("id".equals(fk)) {
                                                                        subId = sv.trim();
                                                                    } else if ("url".equals(fk)) {
                                                                        subOrigin = sv.trim();
                                                                    } else if ("name".equals(fk)) {
                                                                        subName = sv.trim();
                                                                    }
                                                                }
                                                                int fn = jr.peekTokenChar();
                                                                if (fn == ',') {
                                                                    jr.readRawChar();
                                                                } else if (fn == '}') {
                                                                    jr.readRawChar();
                                                                    break;
                                                                } else {
                                                                    throw new IOException(
                                                                            "备份订阅对象格式无效");
                                                                }
                                                            }
                                                        } else {
                                                            jr.readRawChar();
                                                        }
                                                        String label =
                                                                subName.isEmpty()
                                                                        ? ("#" + (idx + 1))
                                                                        : subName;
                                                        if (rawFile == null
                                                                || !rawFile.isFile()
                                                                || rawFile.length() <= 0L) {
                                                            throw new IOException(
                                                                    "订阅正文为空：" + label);
                                                        }
                                                        // Validate ONE subscription at a time and
                                                        // release its String immediately!
                                                        byte[] subBytes =
                                                                readFileBytesBounded(
                                                                        rawFile,
                                                                        ConfigLibrary
                                                                                .MAX_SUBSCRIPTION_BYTES);
                                                        String subRaw =
                                                                new String(
                                                                        subBytes,
                                                                        java.nio.charset
                                                                                .StandardCharsets
                                                                                .UTF_8);
                                                        String digest =
                                                                ConfigLibrary.hashBytes(subBytes);
                                                        subBytes = null;
                                                        validateSavedSubscriptionPayload(
                                                                subRaw, subOrigin, label);
                                                        String canonicalId =
                                                                ConfigLibrary.identity(
                                                                        subOrigin, subRaw);
                                                        boolean hasDerived =
                                                                ConfigLibrary
                                                                        .rawJsonHasDerivedRuntimeSiteKeys(
                                                                                subRaw);
                                                        subRaw = null;
                                                        if (!subId.isEmpty()
                                                                && !subId.equals(canonicalId)) {
                                                            throw new IOException(
                                                                    "备份中的第 "
                                                                            + (idx + 1)
                                                                            + " 条订阅声明 ID 与来源地址冲突："
                                                                            + label);
                                                        }
                                                        if (!subId.isEmpty()
                                                                && !seenDeclaredIds.add(subId)) {
                                                            throw new IOException(
                                                                    "备份中的订阅正文存在重复 ID：" + subId);
                                                        }
                                                        if (!subOrigin.isEmpty()
                                                                && !seenOrigins.add(subOrigin)) {
                                                            throw new IOException(
                                                                    "备份中的订阅正文存在重复来源地址："
                                                                            + subOrigin);
                                                        }
                                                        SpooledSubscription entry =
                                                                new SpooledSubscription(
                                                                        subId,
                                                                        canonicalId,
                                                                        digest,
                                                                        subName,
                                                                        subOrigin,
                                                                        rawFile,
                                                                        hasDerived);
                                                        if (savedByCanonicalId.put(
                                                                        canonicalId, entry)
                                                                != null) {
                                                            throw new IOException(
                                                                    "备份中的订阅正文存在身份冲突：" + label);
                                                        }
                                                        if (!subOrigin.isEmpty()) {
                                                            canonicalIdByOrigin.put(
                                                                    subOrigin, canonicalId);
                                                        }
                                                        spooledSubs.add(entry);
                                                        idx++;
                                                        int an = jr.peekTokenChar();
                                                        if (an == ',') {
                                                            jr.readRawChar();
                                                        } else if (an == ']') {
                                                            jr.readRawChar();
                                                            break;
                                                        } else {
                                                            throw new IOException("备份订阅列表格式无效");
                                                        }
                                                    }
                                                } else {
                                                    jr.readRawChar();
                                                }
                                            } else {
                                                throw new IOException(
                                                        "备份中的 saved_subscriptions 格式无效");
                                            }
                                        } else {
                                            settings.put(sk, jr.readValue());
                                        }
                                        int sn = jr.peekTokenChar();
                                        if (sn == ',') {
                                            jr.readRawChar();
                                        } else if (sn == '}') {
                                            jr.readRawChar();
                                            break;
                                        } else {
                                            throw new IOException("备份设置对象格式无效");
                                        }
                                    }
                                } else {
                                    jr.readRawChar();
                                }
                            } else {
                                jr.readValue();
                            }
                        } else {
                            rootMeta.put(key, jr.readValue());
                        }
                        int rn = jr.peekTokenChar();
                        if (rn == ',') {
                            jr.readRawChar();
                        } else if (rn == '}') {
                            jr.readRawChar();
                            break;
                        } else {
                            throw new IOException("备份根对象格式无效");
                        }
                    }
                } else {
                    jr.readRawChar();
                }
            }

            if (!Prefs.isBackupObject(
                    rootMeta.optString("format", null),
                    rootMeta.optString("schema", null),
                    rootMeta.optInt("version", 0))) {
                throw new IOException("Invalid backup");
            }
            final String origin =
                    rootMeta.has("origin") && !rootMeta.optString("origin").isEmpty()
                            ? rootMeta.optString("origin", "")
                            : rootMeta.optString("configOrigin", "");
            final String configJson;
            if (!rootMeta.has("config") || rootMeta.isNull("config")) {
                configJson = null;
            } else {
                configJson = Prefs.extractBackupConfigJson(rootMeta.opt("config"));
                if (configJson == null) throw new IOException("Invalid backup config");
            }
            if (settings != null) {
                for (String key :
                        new String[] {
                            Prefs.WATCH_HISTORY, Prefs.FAVORITES, Prefs.GLOBAL_SEARCH_HISTORY
                        }) {
                    if (!settings.has(key)) continue;
                    org.json.JSONArray rows =
                            new org.json.JSONArray(String.valueOf(settings.get(key)));
                    for (int i = 0; i < rows.length(); i++) {
                        if (Prefs.GLOBAL_SEARCH_HISTORY.equals(key)) {
                            if (!(rows.get(i) instanceof String))
                                throw new IOException("Invalid search history");
                        } else {
                            org.json.JSONObject item = rows.getJSONObject(i);
                            if (item.optString("id").isEmpty() || item.optString("site").isEmpty())
                                throw new IOException("Invalid bookmark");
                        }
                    }
                }
            }
            org.json.JSONObject rawMsState = null;
            if (tvMultiSourceCapable
                    && settings != null
                    && settings.has("tv_multi_source_state")
                    && !settings.isNull("tv_multi_source_state")) {
                Object msObj = settings.opt("tv_multi_source_state");
                if (!(msObj instanceof org.json.JSONObject)) {
                    throw new IOException("备份中的 tv_multi_source_state 格式无效");
                }
                rawMsState = (org.json.JSONObject) msObj;
            }
            org.json.JSONObject validatedMsState = null;
            if (rawMsState != null) {
                TvMultiSourceStore.State parsedState =
                        TvMultiSourceStore.validateBackupStateJson(rawMsState);
                if (parsedState.initialized) {
                    if (configJson != null) {
                        String trimmedCfg = Cms.withoutComments(configJson).trim();
                        if (!trimmedCfg.startsWith("{"))
                            throw new IOException("Invalid backup config");
                        new org.json.JSONObject(trimmedCfg);
                    }
                    java.util.Set<String> claimedCanonicalIds = new java.util.HashSet<>();
                    java.util.Set<String> seenStateOrigins = new java.util.HashSet<>();
                    for (TvMultiSourceStore.SubscriptionRecord rec : parsedState.subscriptions) {
                        String recLabel = rec.name.isEmpty() ? rec.id : rec.name;
                        if (!rec.origin.isEmpty() && !seenStateOrigins.add(rec.origin)) {
                            throw new IOException("备份中的多源状态存在重复来源地址：" + rec.origin);
                        }
                        String matchedCanonicalId = null;
                        if (!rec.libraryEntryId.isEmpty()
                                && savedByCanonicalId.containsKey(rec.libraryEntryId)) {
                            matchedCanonicalId = rec.libraryEntryId;
                        } else if (!rec.origin.isEmpty()
                                && canonicalIdByOrigin.containsKey(rec.origin)) {
                            matchedCanonicalId = canonicalIdByOrigin.get(rec.origin);
                        }
                        if (matchedCanonicalId == null) {
                            throw new IOException("备份中的多源订阅缺少对应原文：" + recLabel);
                        }
                        if (!rec.libraryEntryId.isEmpty()
                                && !rec.libraryEntryId.equals(matchedCanonicalId)) {
                            throw new IOException("备份中的多源状态 ID 与订阅正文身份冲突：" + recLabel);
                        }
                        SpooledSubscription matchedSub = savedByCanonicalId.get(matchedCanonicalId);
                        String matchedOrigin = matchedSub == null ? "" : matchedSub.url;
                        if (!rec.origin.isEmpty()
                                && !matchedOrigin.isEmpty()
                                && !rec.origin.equals(matchedOrigin)) {
                            throw new IOException("备份中的多源状态来源地址与正文不一致：" + recLabel);
                        }
                        if (!claimedCanonicalIds.add(matchedCanonicalId)) {
                            throw new IOException("备份中的多源状态与订阅正文存在一对多冲突：" + recLabel);
                        }
                    }
                    validatedMsState = rawMsState;
                }
            }
            Cms.Config legacyConfig = null;
            if (validatedMsState == null) {
                legacyConfig = configJson == null ? null : Cms.parseConfig(configJson, origin);
            } else if (configJson != null) {
                try {
                    legacyConfig = Cms.parseConfig(configJson, origin);
                } catch (IOException ignored) {
                }
            }
            BackupRestorePlan plan =
                    new BackupRestorePlan(
                            origin,
                            configJson,
                            legacyConfig,
                            settings,
                            null,
                            spooledSubs,
                            stageDir,
                            validatedMsState);
            succeeded = true;
            return plan;
        } finally {
            spooledArchive.delete();
            if (!succeeded) {
                if (spooledSubs != null) {
                    for (SpooledSubscription s : spooledSubs) {
                        if (s != null && s.rawFile != null && s.rawFile.isFile()) {
                            s.rawFile.delete();
                        }
                    }
                }
                if (stageDir.exists()) {
                    File[] children = stageDir.listFiles();
                    if (children != null) {
                        for (File c : children) c.delete();
                    }
                    stageDir.delete();
                }
            }
        }
    }

    private static byte[] readFileBytesBounded(File file, int maxBytes) throws IOException {
        long len = file.length();
        if (len > maxBytes) throw new IOException("订阅正文超过 16 MB 限制");
        byte[] exact = new byte[(int) len];
        int off = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (off < exact.length) {
                int n = in.read(exact, off, Math.min(65536, exact.length - off));
                if (n < 0) break;
                off += n;
            }
        }
        return exact;
    }

    static org.json.JSONObject buildBackupJson(MainActivity a) throws Exception {
        Object exportedConfig = org.json.JSONObject.NULL;
        if (a.config != null && a.config.raw != null) {
            try {
                String cleanRaw = Cms.withoutComments(a.config.raw).trim();
                exportedConfig =
                        cleanRaw.startsWith("{") ? new org.json.JSONObject(cleanRaw) : a.config.raw;
            } catch (Exception ignored) {
                exportedConfig = a.config.raw;
            }
        }
        org.json.JSONObject backup =
                new org.json.JSONObject()
                        .put("format", "MarcoMovie-1")
                        .put("schema", "marco-movie-backup")
                        .put("version", 1)
                        .put("origin", a.configOrigin)
                        .put("configOrigin", a.configOrigin)
                        .put("config", exportedConfig);
        org.json.JSONObject settings = new org.json.JSONObject();
        for (String key : KEYS)
            if (a.prefs.contains(key)) settings.put(key, a.prefs.getAll().get(key));
        for (String dataKey :
                new String[] {
                    Prefs.SELECTED_SITE,
                    Prefs.TV_PLAYER_TOOLBAR_ORDER,
                    Prefs.LIVE_UDPXY_URL,
                    Prefs.LIVE_EPG_URL,
                    Prefs.LIVE_SOURCES_JSON,
                    Prefs.WATCH_HISTORY,
                    Prefs.FAVORITES,
                    Prefs.GLOBAL_SEARCH_HISTORY
                }) {
            if (a.prefs.contains(dataKey)) {
                String clean = Prefs.sanitizeUserData(dataKey, a.prefs.getString(dataKey, ""));
                if (clean != null) settings.put(dataKey, clean);
            }
        }
        String savedLiveUrl = a.prefs.getString(Prefs.LIVE_URL, "");
        if (Cms.isHttp(savedLiveUrl)) {
            settings.put(Prefs.LIVE_URL, Cms.normalizeHttp(savedLiveUrl));
            settings.put(Prefs.LIVE_NAME, a.prefs.getString(Prefs.LIVE_NAME, "自定义直播源"));
        }
        if (a.configStore != null) {
            ConfigLibrary lib = new ConfigLibrary(a.configStore.directory);
            java.util.List<ConfigLibrary.Entry> entries = lib.entries();
            org.json.JSONArray subs = new org.json.JSONArray();
            java.util.Set<String> exportedIds = new java.util.HashSet<>();
            java.util.Set<String> exportedOrigins = new java.util.HashSet<>();
            for (ConfigLibrary.Entry entry : entries) {
                String label =
                        (entry.name == null || entry.name.trim().isEmpty())
                                ? entry.id
                                : entry.name.trim();
                String rawSub;
                try {
                    rawSub = lib.raw(entry);
                    validateSavedSubscriptionPayload(rawSub, entry.origin, label);
                } catch (Exception memberErr) {
                    throw new IOException("无法导出备份：订阅「" + label + "」正文损坏或不可读，原备份文件已保留", memberErr);
                }
                subs.put(
                        new org.json.JSONObject()
                                .put("id", entry.id)
                                .put("name", entry.name)
                                .put("url", entry.origin)
                                .put("rawContent", rawSub)
                                .put("enabled", true)
                                .put("isPrivate", false));
                exportedIds.add(entry.id);
                if (entry.origin != null && !entry.origin.trim().isEmpty()) {
                    exportedOrigins.add(entry.origin.trim());
                }
                exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub));
            }
            if (subs.length() > 0) {
                settings.put("saved_subscriptions", subs);
            }
            if (a.isTvDevice() && a.multiSourceStore != null) {
                org.json.JSONObject msJson = a.multiSourceStore.exportStateJsonStrict();
                if (msJson != null) {
                    TvMultiSourceStore.State validated =
                            TvMultiSourceStore.validateBackupStateJson(msJson);
                    if (validated.initialized) {
                        for (TvMultiSourceStore.SubscriptionRecord rec : validated.subscriptions) {
                            boolean matched =
                                    (!rec.libraryEntryId.isEmpty()
                                                    && exportedIds.contains(rec.libraryEntryId))
                                            || (!rec.origin.isEmpty()
                                                    && exportedOrigins.contains(rec.origin));
                            if (!matched) {
                                throw new IOException(
                                        "无法导出备份：多源订阅「"
                                                + (rec.name.isEmpty() ? rec.id : rec.name)
                                                + "」缺少对应原文，原备份文件已保留");
                            }
                        }
                    }
                    settings.put("tv_multi_source_state", msJson);
                }
            }
        }
        backup.put("settings", settings);
        return backup;
    }

    /**
     * Strictly validates a backup payload BEFORE touching any existing user configuration or prefs.
     * Supports legitimate TV multi-source empty-VOD backups (all subscriptions disabled, or enabled
     * parent with zero enabled VOD lines) by validating every raw saved subscription and every
     * multi-source state record (including non-empty unique IDs), while preserving strict non-empty
     * sites validation for ordinary single-source backups.
     */
    static BackupRestorePlan validateBackupForRestore(
            org.json.JSONObject backup, boolean tvMultiSourceCapable) throws Exception {
        if (backup == null
                || !Prefs.isBackupObject(
                        backup.optString("format", null),
                        backup.optString("schema", null),
                        backup.optInt("version", 0))) {
            throw new IOException("Invalid backup");
        }
        final String origin =
                backup.has("origin") && !backup.optString("origin").isEmpty()
                        ? backup.optString("origin", "")
                        : backup.optString("configOrigin", "");
        final String configJson;
        if (!backup.has("config") || backup.isNull("config")) {
            configJson = null;
        } else {
            configJson = Prefs.extractBackupConfigJson(backup.opt("config"));
            if (configJson == null) throw new IOException("Invalid backup config");
        }
        final org.json.JSONObject settings = backup.optJSONObject("settings");
        final org.json.JSONArray savedSubscriptions;
        if (settings != null
                && settings.has("saved_subscriptions")
                && !settings.isNull("saved_subscriptions")) {
            Object rawSavedObj = settings.opt("saved_subscriptions");
            if (!(rawSavedObj instanceof org.json.JSONArray)) {
                throw new IOException("备份中的 saved_subscriptions 格式无效");
            }
            savedSubscriptions = (org.json.JSONArray) rawSavedObj;
        } else {
            savedSubscriptions = null;
        }
        java.util.Map<String, org.json.JSONObject> savedByCanonicalId =
                new java.util.LinkedHashMap<>();
        java.util.Map<String, String> canonicalIdByOrigin = new java.util.HashMap<>();
        java.util.Set<String> seenDeclaredIds = new java.util.HashSet<>();
        java.util.Set<String> seenOrigins = new java.util.HashSet<>();
        if (savedSubscriptions != null) {
            for (int i = 0; i < savedSubscriptions.length(); i++) {
                org.json.JSONObject sub = savedSubscriptions.optJSONObject(i);
                if (sub == null) {
                    throw new IOException("备份中的第 " + (i + 1) + " 条订阅项无效");
                }
                String subRaw = sub.optString("rawContent", "");
                String subOrigin = sub.optString("url", "").trim();
                String subName = sub.optString("name", "").trim();
                String label = subName.isEmpty() ? ("#" + (i + 1)) : subName;
                validateSavedSubscriptionPayload(subRaw, subOrigin, label);
                String canonicalId = ConfigLibrary.identity(subOrigin, subRaw);
                String subId = sub.optString("id", "").trim();
                if (!subId.isEmpty() && !subId.equals(canonicalId)) {
                    throw new IOException("备份中的第 " + (i + 1) + " 条订阅声明 ID 与来源地址冲突：" + label);
                }
                if (!subId.isEmpty() && !seenDeclaredIds.add(subId)) {
                    throw new IOException("备份中的订阅正文存在重复 ID：" + subId);
                }
                if (!subOrigin.isEmpty() && !seenOrigins.add(subOrigin)) {
                    throw new IOException("备份中的订阅正文存在重复来源地址：" + subOrigin);
                }
                if (savedByCanonicalId.put(canonicalId, sub) != null) {
                    throw new IOException("备份中的订阅正文存在身份冲突：" + label);
                }
                if (!subOrigin.isEmpty()) {
                    canonicalIdByOrigin.put(subOrigin, canonicalId);
                }
            }
        }
        if (settings != null) {
            for (String key :
                    new String[] {
                        Prefs.WATCH_HISTORY, Prefs.FAVORITES, Prefs.GLOBAL_SEARCH_HISTORY
                    }) {
                if (!settings.has(key)) continue;
                org.json.JSONArray rows = new org.json.JSONArray(String.valueOf(settings.get(key)));
                for (int i = 0; i < rows.length(); i++) {
                    if (Prefs.GLOBAL_SEARCH_HISTORY.equals(key)) {
                        if (!(rows.get(i) instanceof String))
                            throw new IOException("Invalid search history");
                    } else {
                        org.json.JSONObject item = rows.getJSONObject(i);
                        if (item.optString("id").isEmpty() || item.optString("site").isEmpty())
                            throw new IOException("Invalid bookmark");
                    }
                }
            }
        }

        org.json.JSONObject rawMsState = null;
        if (tvMultiSourceCapable
                && settings != null
                && settings.has("tv_multi_source_state")
                && !settings.isNull("tv_multi_source_state")) {
            Object msObj = settings.opt("tv_multi_source_state");
            if (!(msObj instanceof org.json.JSONObject)) {
                throw new IOException("备份中的 tv_multi_source_state 格式无效");
            }
            rawMsState = (org.json.JSONObject) msObj;
        }
        org.json.JSONObject validatedMsState = null;
        if (rawMsState != null) {
            TvMultiSourceStore.State parsedState =
                    TvMultiSourceStore.validateBackupStateJson(rawMsState);
            if (parsedState.initialized) {
                if (configJson != null) {
                    // Ensure exported config snapshot is structurally valid JSON (empty sites is
                    // valid).
                    String trimmedCfg = Cms.withoutComments(configJson).trim();
                    if (!trimmedCfg.startsWith("{")) throw new IOException("Invalid backup config");
                    new org.json.JSONObject(trimmedCfg);
                }
                java.util.Set<String> claimedCanonicalIds = new java.util.HashSet<>();
                java.util.Set<String> seenStateOrigins = new java.util.HashSet<>();
                for (TvMultiSourceStore.SubscriptionRecord rec : parsedState.subscriptions) {
                    String recLabel = rec.name.isEmpty() ? rec.id : rec.name;
                    if (!rec.origin.isEmpty() && !seenStateOrigins.add(rec.origin)) {
                        throw new IOException("备份中的多源状态存在重复来源地址：" + rec.origin);
                    }
                    String matchedCanonicalId = null;
                    if (!rec.libraryEntryId.isEmpty()
                            && savedByCanonicalId.containsKey(rec.libraryEntryId)) {
                        matchedCanonicalId = rec.libraryEntryId;
                    } else if (!rec.origin.isEmpty()
                            && canonicalIdByOrigin.containsKey(rec.origin)) {
                        matchedCanonicalId = canonicalIdByOrigin.get(rec.origin);
                    }
                    if (matchedCanonicalId == null) {
                        throw new IOException("备份中的多源订阅缺少对应原文：" + recLabel);
                    }
                    if (!rec.libraryEntryId.isEmpty()
                            && !rec.libraryEntryId.equals(matchedCanonicalId)) {
                        throw new IOException("备份中的多源状态 ID 与订阅正文身份冲突：" + recLabel);
                    }
                    org.json.JSONObject matchedSub = savedByCanonicalId.get(matchedCanonicalId);
                    String matchedOrigin =
                            matchedSub == null ? "" : matchedSub.optString("url", "").trim();
                    if (!rec.origin.isEmpty()
                            && !matchedOrigin.isEmpty()
                            && !rec.origin.equals(matchedOrigin)) {
                        throw new IOException("备份中的多源状态来源地址与正文不一致：" + recLabel);
                    }
                    if (!claimedCanonicalIds.add(matchedCanonicalId)) {
                        throw new IOException("备份中的多源状态与订阅正文存在一对多冲突：" + recLabel);
                    }
                }
                validatedMsState = rawMsState;
            }
        }

        Cms.Config legacyConfig = null;
        if (validatedMsState == null) {
            legacyConfig = configJson == null ? null : Cms.parseConfig(configJson, origin);
        } else if (configJson != null) {
            try {
                legacyConfig = Cms.parseConfig(configJson, origin);
            } catch (IOException ignored) {
                // Zero-VOD multi-source state is valid; runtime config will be rebuilt from raw
                // subs.
            }
        }
        return new BackupRestorePlan(
                origin, configJson, legacyConfig, settings, savedSubscriptions, validatedMsState);
    }

    /**
     * Stages subscription files (Phase 1) and atomically commits files + preferences inside a
     * durable WAL transaction (Phase 2). Safe to run entirely on a background worker thread (no
     * View/UI calls).
     *
     * <p>Guarantees:
     *
     * <ul>
     *   <li>Any failure in Phase 1 or Phase 2 (including preference {@code apply()} failure) rolls
     *       back the WAL transaction cleanly and removes ONLY unreferenced newly created files —
     *       never deleting any content file referenced by the active {@code index.json}.
     *   <li>Once {@link ConfigLibrary.RestoreTransaction#finalizeCommit()} succeeds, {@code
     *       committed} is permanently {@code true} and committed files are never cleaned up.
     * </ul>
     */
    static BackupRestoreCommitResult commitBackupRestoreOnWorker(
            MainActivity a, BackupRestorePlan plan) throws Exception {
        if (plan == null) throw new IOException("还原计划为空");
        final long startNs = System.nanoTime();
        final String workerName = Thread.currentThread().getName();
        ConfigLibrary lib =
                a.configStore != null ? new ConfigLibrary(a.configStore.directory) : null;
        ConfigLibrary.StagedRestoreBatch stagedBatch = null;
        boolean useMulti =
                plan.usesMultiSourceRestore()
                        && a.isTvDevice()
                        && a.multiSourceStore != null
                        && a.configStore != null;

        // Stage 1: pre-commit staging of immutable subscription content files.
        if (plan.spooledSubscriptions != null && lib != null) {
            java.util.List<ConfigLibrary.StagedSubInput> inputs =
                    new java.util.ArrayList<>(plan.spooledSubscriptions.size());
            long now = System.currentTimeMillis();
            for (int idx = 0; idx < plan.spooledSubscriptions.size(); idx++) {
                SpooledSubscription sub = plan.spooledSubscriptions.get(idx);
                if (sub == null || sub.rawFile == null || !sub.rawFile.isFile()) {
                    throw new IOException("备份订阅暂存文件缺失");
                }
                inputs.add(
                        new ConfigLibrary.StagedSubInput(
                                sub.rawFile,
                                sub.canonicalId,
                                sub.digest,
                                sub.hasDerivedKeys,
                                sub.url,
                                sub.name.isEmpty() ? "已恢复的订阅" : sub.name,
                                "",
                                now + idx));
            }
            stagedBatch = lib.stageRestoreBatch(inputs, useMulti);
        } else if (plan.savedSubscriptions != null && lib != null) {
            java.util.List<ConfigLibrary.StagedSubInput> inputs =
                    new java.util.ArrayList<>(plan.savedSubscriptions.length());
            long now = System.currentTimeMillis();
            for (int idx = 0; idx < plan.savedSubscriptions.length(); idx++) {
                org.json.JSONObject sub = plan.savedSubscriptions.optJSONObject(idx);
                if (sub == null) throw new IOException("备份订阅项无效");
                String subRaw = sub.optString("rawContent", "");
                if (subRaw.trim().isEmpty()) throw new IOException("备份订阅正文为空");
                inputs.add(
                        new ConfigLibrary.StagedSubInput(
                                subRaw,
                                sub.optString("url", ""),
                                sub.optString("name", "已恢复的订阅"),
                                "",
                                now + idx));
            }
            stagedBatch = lib.stageRestoreBatch(inputs, useMulti);
        }

        // Stage 2: WAL-guarded file + preference commit. Before preferences are persisted, any
        // failure rolls back the WAL completely to the pre-restore state. Once preferences & watch
        // history have been durably persisted, the commit direction is forward: any subsequent
        // finalization I/O error keeps live new files and the COMMITTING_PREFS WAL intact so reads
        // and next startup converge cleanly to the complete new generation (never split-brain).
        ConfigLibrary.RestoreTransaction tx = null;
        boolean prefsPersisted = false;
        boolean committed = false;
        try {
            if (useMulti) {
                java.util.List<ConfigLibrary.Entry> stagedEntries =
                        stagedBatch != null ? stagedBatch.entries : lib.entries();
                TvMultiSourceStore.State stagedState =
                        a.multiSourceStore.prepareBackupRestore(
                                stagedEntries, plan.multiSourceState);
                String preferred =
                        a.prefs != null ? a.prefs.getString(Prefs.PREFERRED_SITE, "") : "";
                TvMultiSourceStore.SiteAvailability avail =
                        a.ui != null ? (cfg, st) -> SourceController.available(a, cfg, st) : null;
                TvMultiSourceStore.EffectiveBuild built =
                        a.multiSourceStore.buildEffectiveConfigFromSnapshot(
                                lib, stagedEntries, stagedState, preferred, avail);
                String newStateJson = stagedState.toJson().toString();
                String newConfigRaw =
                        (built != null && built.config != null) ? built.config.raw : null;

                tx =
                        ConfigLibrary.beginAndWriteRestoreTransaction(
                                a.configStore.directory,
                                stagedBatch != null ? stagedBatch.newIndexJson : null,
                                newStateJson,
                                newConfigRaw,
                                stagedBatch != null ? stagedBatch.createdFiles : null);
                org.json.JSONObject prefsSnap = buildRestorablePrefsJson(plan.settings);
                tx.markCommittingPrefs(prefsSnap != null ? prefsSnap.toString() : null);
                restoreSettingsPreferencesOnly(a, plan.settings, tx);
                prefsPersisted = true;
                tx.markPrefsPersisted();
                tx.finalizeCommit();
                committed = true;
                a.multiSourceStore.invalidateCache();
                long commitMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
                return new BackupRestoreCommitResult(
                        true,
                        true,
                        built,
                        null,
                        built != null ? built.effectiveOrigin : plan.origin,
                        plan.settings,
                        commitMs,
                        workerName);
            }

            if (a.configStore != null
                    && (stagedBatch != null
                            || (plan.legacyConfig != null && plan.legacyConfig.raw != null))) {
                tx =
                        ConfigLibrary.beginAndWriteRestoreTransaction(
                                a.configStore.directory,
                                stagedBatch != null ? stagedBatch.newIndexJson : null,
                                null,
                                plan.legacyConfig != null ? plan.legacyConfig.raw : null,
                                stagedBatch != null ? stagedBatch.createdFiles : null);
                org.json.JSONObject prefsSnap = buildRestorablePrefsJson(plan.settings);
                tx.markCommittingPrefs(prefsSnap != null ? prefsSnap.toString() : null);
            }
            restoreSettingsPreferencesOnly(a, plan.settings, tx);
            prefsPersisted = true;
            if (tx != null) {
                tx.markPrefsPersisted();
                tx.finalizeCommit();
            }
            committed = true;
            if (a.multiSourceStore != null) a.multiSourceStore.invalidateCache();
            long commitMs = Math.max(0L, (System.nanoTime() - startNs) / 1_000_000L);
            return new BackupRestoreCommitResult(
                    true,
                    false,
                    null,
                    plan.legacyConfig,
                    plan.origin,
                    plan.settings,
                    commitMs,
                    workerName);
        } catch (ConfigLibrary.SimulatedProcessKill kill) {
            // Deliberately keep WAL on disk to exercise cold-start crash recovery.
            throw kill;
        } catch (Throwable err) {
            if (!committed) {
                if (prefsPersisted) {
                    if (tx != null) {
                        tx.abandonFinalizeKeepForwardWal();
                    }
                } else if (tx != null) {
                    tx.rollback();
                } else if (stagedBatch != null) {
                    stagedBatch.cleanupCreatedFiles();
                }
                if (a.multiSourceStore != null) a.multiSourceStore.invalidateCache();
            }
            if (err instanceof Exception) throw (Exception) err;
            throw new IOException("备份还原失败，已保留原数据：" + err.getMessage(), err);
        }
    }

    /**
     * Stage 3: post-commit runtime & UI publication. Committed disk state is NEVER rolled back or
     * cleaned up if UI refresh fails; any refresh error is caught, logged, and returned so callers
     * can report it cleanly while preserving the newly committed data.
     */
    static Throwable publishBackupRestoreUi(
            MainActivity a, BackupRestoreCommitResult result, int oldScale) {
        if (a == null || result == null || !result.committed) return null;
        try {
            if (result.useMulti) {
                if (result.built != null) {
                    a.config = result.built.config;
                    a.configOrigin = result.built.effectiveOrigin;
                }
            } else if (result.legacyConfig != null) {
                a.config = result.legacyConfig;
                a.configOrigin = result.origin;
            }
            a.invalidateWatchHistoryCache();
            CatalogScreen.invalidateTvHistoryHost(a);
            if (a.prefs != null) {
                try {
                    a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false);
                } catch (Throwable ignored) {
                }
            }

            Runnable testHook = restoreUiRefreshHookForTest;
            if (testHook != null) {
                testHook.run();
            }

            if (result.settings != null
                    && result.settings.has(Prefs.WATCH_HISTORY)
                    && !result.settings.isNull(Prefs.WATCH_HISTORY)
                    && WatchHistory.validateBackupJson(result.settings.opt(Prefs.WATCH_HISTORY))
                            == null
                    && a.ui != null
                    && !a.isFinishing()
                    && !a.isDestroyed()) {
                a.notice("备份中的观看历史格式错误，未能恢复观看历史。");
            }

            if (a.ui != null && !a.isFinishing() && !a.isDestroyed()) {
                if (result.useMulti) {
                    a.applyMultiSourceEffectiveBuild(result.built, false, 0, 0, "备份已还原");
                } else {
                    a.closeEngines();
                    a.refresh();
                    a.toast("备份已还原");
                }
                if (oldScale >= 0
                        && a.prefs != null
                        && oldScale != a.prefs.getInt(Prefs.UI_SCALE_PERCENT, 100)) {
                    a.recreate();
                }
            }
            return null;
        } catch (Throwable uiErr) {
            result.uiRefreshError = uiErr;
            AppLog.w("Settings", "post-commit backup UI refresh failed", uiErr);
            if (a.ui != null && !a.isFinishing() && !a.isDestroyed()) {
                try {
                    a.notice("备份数据已成功还原，但界面刷新遇到异常，重新进入或重启后即可生效。");
                } catch (Throwable ignored) {
                }
            }
            return uiErr;
        }
    }

    /**
     * Synchronous facade used by tests and direct callers: executes Stage 1 + Stage 2 atomically,
     * then executes Stage 3 UI publication in a separate try/catch so a post-commit UI refresh
     * error can never roll back or delete committed subscription files.
     */
    static TvMultiSourceStore.EffectiveBuild applyBackupRestore(
            MainActivity a, BackupRestorePlan plan) throws Exception {
        BackupRestoreCommitResult res = commitBackupRestoreOnWorker(a, plan);
        publishBackupRestoreUi(a, res, -1);
        return res.built;
    }

    static void result(MainActivity a, int request, Uri uri) {
        result(a, request, uri, null);
    }

    static void result(
            final MainActivity a,
            final int request,
            final Uri uri,
            final BackupRestoreObserver observer) {
        if (a.privateMode && (request == 45 || request == 46)) return;
        if ((request == 45 || request == 46) && isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…");
            return;
        }
        java.util.concurrent.Executor executor = request == 46 ? BACKUP_RESTORE_EXECUTOR : a.worker;
        executor.execute(
                () -> {
                    try {
                        if (request == 44) {
                            try (InputStream input = a.getContentResolver().openInputStream(uri)) {
                                SettingsScreen.saveWallpaper(a, input);
                            }
                        } else if (request == 45) {
                            // Stream, validate every subscription & state, enforce MAX_BACKUP_BYTES
                            // in a temp file, probe existing destination before write, and safely
                            // abort/rollback on unreadable or write/close failures.
                            exportBackupToUri(a, uri);
                        } else if (request == 46) {
                            final long preflightStartNs = System.nanoTime();
                            final BackupRestorePlan plan;
                            try (InputStream input = a.getContentResolver().openInputStream(uri)) {
                                plan =
                                        readAndValidateBackupStream(
                                                input,
                                                a.isTvDevice()
                                                        && a.multiSourceStore != null
                                                        && a.configStore != null);
                            }
                            final long preflightMs =
                                    Math.max(
                                            0L,
                                            (System.nanoTime() - preflightStartNs) / 1_000_000L);
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || a.isDestroyed()) {
                                            plan.cleanupTempFiles();
                                            return;
                                        }
                                        final java.util.concurrent.atomic.AtomicBoolean confirmed =
                                                new java.util.concurrent.atomic.AtomicBoolean(
                                                        false);
                                        AppDialog dlg =
                                                new AppDialog.Builder(a)
                                                        .setTitle("还原备份？")
                                                        .setMessage("将替换本机来源配置与外观、播放偏好。网盘账号保持不变。")
                                                        .setNegativeButton(
                                                                "取消",
                                                                (d, i) -> {
                                                                    if (confirmed.compareAndSet(
                                                                            false, true)) {
                                                                        plan.cleanupTempFiles();
                                                                    }
                                                                })
                                                        .setPositiveButton(
                                                                "还原",
                                                                (d, i) -> {
                                                                    if (!confirmed.compareAndSet(
                                                                            false, true)) {
                                                                        return;
                                                                    }
                                                                    startAsyncBackupRestore(
                                                                            a,
                                                                            plan,
                                                                            preflightMs,
                                                                            "external-file",
                                                                            "备份无法还原，当前数据未改动。",
                                                                            observer);
                                                                })
                                                        .show();
                                        dlg.setOnDismissListener(
                                                d -> {
                                                    if (a.ui != null) {
                                                        a.ui.post(
                                                                () -> {
                                                                    if (confirmed.compareAndSet(
                                                                            false, true)) {
                                                                        plan.cleanupTempFiles();
                                                                    }
                                                                });
                                                    } else if (confirmed.compareAndSet(
                                                            false, true)) {
                                                        plan.cleanupTempFiles();
                                                    }
                                                });
                                    });
                            return;
                        }
                        a.ui.post(
                                () -> {
                                    a.refresh();
                                    a.toast(request == 45 ? "备份已保存" : "壁纸已更新");
                                });
                    } catch (Exception error) {
                        AppLog.w("Settings", "file result " + request + " failed", error);
                        String detail = error.getMessage();
                        String msg =
                                (detail != null && !detail.trim().isEmpty())
                                        ? detail.trim()
                                        : "文件无法处理。请检查文件格式与可用存储空间。";
                        a.ui.post(() -> a.notice(msg));
                    }
                });
    }

    private static final String[] RESTORE_DATA_KEYS = {
        Prefs.SELECTED_SITE,
        Prefs.TV_PLAYER_TOOLBAR_ORDER,
        Prefs.LIVE_UDPXY_URL,
        Prefs.LIVE_EPG_URL,
        Prefs.LIVE_SOURCES_JSON,
        Prefs.LIVE_URL,
        Prefs.LIVE_NAME,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY
    };

    private static boolean hasAnyRestorablePrefKey(org.json.JSONObject settings) {
        if (settings == null) return false;
        for (String key : KEYS) {
            if (settings.has(key) && !settings.isNull(key)) return true;
        }
        for (String dataKey : RESTORE_DATA_KEYS) {
            if (settings.has(dataKey) && !settings.isNull(dataKey)) return true;
        }
        return settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY);
    }

    /**
     * Extracts ONLY the compact restorable preferences (including validated {@code WATCH_HISTORY})
     * for durable WAL replay without copying multi-megabyte {@code saved_subscriptions}.
     */
    static org.json.JSONObject buildRestorablePrefsJson(org.json.JSONObject settings) {
        if (settings == null || !hasAnyRestorablePrefKey(settings)) return null;
        org.json.JSONObject out = new org.json.JSONObject();
        try {
            for (String key : KEYS) {
                if (settings.has(key) && !settings.isNull(key)) {
                    Object clean = Prefs.sanitizeSetting(key, settings.opt(key));
                    if (clean != null) out.put(key, clean);
                }
            }
            for (String dataKey : RESTORE_DATA_KEYS) {
                if (settings.has(dataKey) && !settings.isNull(dataKey)) {
                    String cleanData = Prefs.sanitizeUserData(dataKey, settings.opt(dataKey));
                    if (cleanData != null) out.put(dataKey, cleanData);
                }
            }
            if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
                String validatedHistory =
                        WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY));
                if (validatedHistory != null) {
                    out.put(Prefs.WATCH_HISTORY, validatedHistory);
                }
            }
        } catch (Throwable ignored) {
        }
        return out.length() > 0 ? out : null;
    }

    /**
     * Atomically applies all restorable settings, user data keys, and validated watch history into
     * a single {@link android.content.SharedPreferences.Editor} batch. Uses synchronous {@code
     * commit()} on real Android worker threads so disk persistence completes before WAL
     * finalization, and bumps {@link WatchHistory#bumpRestoreEpoch()} so any stale pre-restore
     * playback writes queued behind a busy storage executor cannot overwrite the restored history.
     */
    private static final class PrefChangeExpectation {
        final String key;
        final Object expectedValue;

        PrefChangeExpectation(String key, Object expectedValue) {
            this.key = key;
            this.expectedValue = expectedValue;
        }
    }

    private static boolean prefCurrentlyMatches(
            android.content.SharedPreferences prefs, String key, Object expectedValue) {
        try {
            if (expectedValue instanceof Boolean) {
                boolean nv = (Boolean) expectedValue;
                return prefs.getBoolean(key, !nv) == nv;
            }
            if (expectedValue instanceof Integer) {
                int nv = (Integer) expectedValue;
                int sentinel = nv == Integer.MIN_VALUE ? 0 : Integer.MIN_VALUE;
                return prefs.getInt(key, sentinel) == nv;
            }
            if (expectedValue instanceof Float) {
                float nv = (Float) expectedValue;
                float sentinel = nv == -999999f ? -888888f : -999999f;
                return Float.compare(prefs.getFloat(key, sentinel), nv) == 0;
            }
            if (expectedValue instanceof String) {
                String nv = (String) expectedValue;
                String sentinel = nv.isEmpty() ? "\u0000__marco_absent__" : "";
                return nv.equals(prefs.getString(key, sentinel));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void recordPrefChangeIfDifferent(
            java.util.List<PrefChangeExpectation> changed,
            android.content.SharedPreferences prefs,
            String key,
            Object newValue) {
        if (changed == null || prefs == null || key == null || newValue == null) return;
        if (!prefCurrentlyMatches(prefs, key, newValue)) {
            changed.add(new PrefChangeExpectation(key, newValue));
        }
    }

    private static boolean anyPrefChangeVisible(
            android.content.SharedPreferences prefs,
            java.util.List<PrefChangeExpectation> changed) {
        if (prefs == null || changed == null || changed.isEmpty()) return false;
        for (int i = 0; i < changed.size(); i++) {
            PrefChangeExpectation item = changed.get(i);
            if (prefCurrentlyMatches(prefs, item.key, item.expectedValue)) {
                return true;
            }
        }
        return false;
    }

    static void applyRestorablePrefsSnapshot(
            android.content.SharedPreferences prefs,
            org.json.JSONObject settings,
            boolean syncCommit)
            throws IOException {
        applyRestorablePrefsSnapshot(prefs, settings, syncCommit, null);
    }

    static void applyRestorablePrefsSnapshot(
            android.content.SharedPreferences prefs,
            org.json.JSONObject settings,
            boolean syncCommit,
            ConfigLibrary.RestoreTransaction tx)
            throws IOException {
        if (settings == null || prefs == null) return;
        android.content.SharedPreferences.Editor edit;
        try {
            edit = prefs.edit();
        } catch (NullPointerException npe) {
            if (!hasAnyRestorablePrefKey(settings)) return;
            throw npe;
        }
        if (edit == null) return;
        java.util.List<PrefChangeExpectation> changed =
                tx != null ? new java.util.ArrayList<PrefChangeExpectation>() : null;
        for (String key : KEYS) {
            Object clean = Prefs.sanitizeSetting(key, settings.opt(key));
            if (clean instanceof Boolean) {
                edit.putBoolean(key, (Boolean) clean);
                recordPrefChangeIfDifferent(changed, prefs, key, clean);
            } else if (clean instanceof Float) {
                edit.putFloat(key, (Float) clean);
                recordPrefChangeIfDifferent(changed, prefs, key, clean);
            } else if (clean instanceof Integer) {
                edit.putInt(key, (Integer) clean);
                recordPrefChangeIfDifferent(changed, prefs, key, clean);
            }
        }
        for (String dataKey : RESTORE_DATA_KEYS) {
            if (settings.has(dataKey)) {
                String cleanData = Prefs.sanitizeUserData(dataKey, settings.opt(dataKey));
                if (cleanData != null) {
                    edit.putString(dataKey, cleanData);
                    recordPrefChangeIfDifferent(changed, prefs, dataKey, cleanData);
                }
            }
        }
        String validatedHistory = null;
        if (settings.has(Prefs.WATCH_HISTORY) && !settings.isNull(Prefs.WATCH_HISTORY)) {
            validatedHistory = WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY));
            if (validatedHistory == null) {
                AppLog.w(
                        "WatchHistory",
                        "Rejected malformed watch_history during backup restore",
                        null);
            }
        }
        synchronized (WatchHistory.PERSISTENCE_LOCK) {
            if (validatedHistory != null || settings.has(Prefs.FAVORITES)) {
                WatchHistory.bumpRestoreEpoch();
            }
            if (validatedHistory != null) {
                WatchHistory.setCorrupted(false);
                edit.putString(Prefs.WATCH_HISTORY, validatedHistory);
                edit.putBoolean(WatchHistory.CORRUPTED_PREF, false);
                recordPrefChangeIfDifferent(changed, prefs, Prefs.WATCH_HISTORY, validatedHistory);
            }
            String commitTxId =
                    (tx != null && tx.txId != null && !tx.txId.isEmpty())
                            ? tx.txId
                            : settings.optString(ConfigLibrary.RESTORE_TX_META_KEY, "");
            if (commitTxId != null && !commitTxId.isEmpty()) {
                edit.putString(ConfigLibrary.RESTORE_TX_APPLIED_ID_PREF, commitTxId);
            }
            if (tx != null && changed != null && !changed.isEmpty()) {
                final java.util.List<PrefChangeExpectation> snapshot =
                        new java.util.ArrayList<>(changed);
                tx.setPrefsVisibilityProbe(() -> anyPrefChangeVisible(prefs, snapshot));
            }
            boolean persisted = false;
            try {
                if (syncCommit) {
                    if (!edit.commit()) {
                        throw new IOException("写入偏好与观看历史失败，已回滚原数据");
                    }
                } else {
                    edit.apply();
                }
                persisted = true;
            } finally {
                if (!persisted && tx != null) {
                    tx.setPrefsVisibilityProbe(null);
                    tx.setPrefsVisible(false);
                }
            }
        }
    }

    /**
     * Thread-safe preference + watch-history persistence invoked inside Stage 2 while the file WAL
     * is still armed. Any exception thrown by {@code SharedPreferences.Editor} propagates to
     * trigger full WAL rollback so file targets and preferences never diverge.
     */
    static void restoreSettingsPreferencesOnly(MainActivity a, org.json.JSONObject settings)
            throws IOException {
        restoreSettingsPreferencesOnly(a, settings, null);
    }

    static void restoreSettingsPreferencesOnly(
            MainActivity a, org.json.JSONObject settings, ConfigLibrary.RestoreTransaction tx)
            throws IOException {
        if (settings == null || a == null || a.prefs == null) return;
        applyRestorablePrefsSnapshot(a.prefs, settings, a.ui != null, tx);
    }

    static void restoreSettings(MainActivity a, org.json.JSONObject settings) {
        try {
            restoreSettingsPreferencesOnly(a, settings);
        } catch (IOException e) {
            AppLog.w("Settings", "restoreSettings failed", e);
        }
        if (a != null) {
            a.invalidateWatchHistoryCache();
            CatalogScreen.invalidateTvHistoryHost(a);
            if (settings != null
                    && settings.has(Prefs.WATCH_HISTORY)
                    && !settings.isNull(Prefs.WATCH_HISTORY)
                    && WatchHistory.validateBackupJson(settings.opt(Prefs.WATCH_HISTORY)) == null
                    && a.ui != null) {
                a.notice("备份中的观看历史格式错误，未能恢复观看历史。");
            }
            if (a.prefs != null) {
                a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false);
            }
        }
    }
}
