package com.pilipala.marcomovie;

import java.util.List;
import java.util.Map;

/** Observes one linear HTTP transfer during initial preparation of one progressive movie. */
final class StartupTransferRate {
    private static final long WINDOW_MS = 300;
    private static final long MAX_GAP_MS = 200;
    private static final long MIN_START_US = 1_000_000;
    private static final long MIN_BYTES = 1024 * 1024;
    private volatile Object active;
    private boolean opened;
    private long fileLength;
    private long previousWindowBps, lastWindowBps;
    private long startMs, lastMs = -1, windowBytes, totalBytes;

    // Unknown full length is acceptable only with a trustworthy selected track bitrate.
    // A partial HTTP response, including an initial range capped by a proxy, is ineligible.
    static long fullLength(Map<String, List<String>> headers) {
        return com.poixtig.kino.media.KinoStartupRateMeter.parseFullLength(headers);
    }

    synchronized void open(Object source, boolean fullGet, long length) {
        if (opened || !fullGet || length < -1) {
            abandon();
            return;
        }
        opened = true;
        active = source;
        fileLength = length;
    }

    synchronized void abandon() {
        opened = true;
        active = null;
    }

    boolean observing(Object source) {
        return source == active;
    }

    void end(Object source) {
        if (active == source) abandon();
    }

    void bytes(Object source, long now, int count) {
        if (source != active || count <= 0) return;
        synchronized (this) {
            if (active != source) return;
            if (lastMs < 0 || now < lastMs || now - lastMs > MAX_GAP_MS) {
                // Discard the first arriving block and any buffered burst after a gap.
                lastMs = startMs = now;
                previousWindowBps = lastWindowBps = windowBytes = totalBytes = 0;
                return;
            }
            windowBytes += count;
            totalBytes += count;
            lastMs = now;
            if (now - startMs >= WINDOW_MS) {
                previousWindowBps = lastWindowBps;
                lastWindowBps = windowBytes * 8000L / (now - startMs);
                startMs = now;
                windowBytes = 0;
            }
        }
    }

    synchronized boolean sustained(long now, long reserveUs, long durationUs, long selectedBps) {
        if (active == null) return false;
        return com.poixtig.kino.media.KinoStartupRateMeter.isSustainedTransfer(
                now,
                lastMs,
                startMs,
                reserveUs,
                totalBytes,
                fileLength,
                durationUs,
                selectedBps,
                previousWindowBps,
                lastWindowBps,
                windowBytes);
    }
}
