package com.pilipala.marcomovie;

/**
 * Progress-driven 1-second tick startup watchdog for VOD playback (P0-3).
 *
 * <p>Replaces fixed blind timeouts with byte-progress and sustained-rate checks:
 * <ul>
 *   <li>6s with zero bytes received (no first byte) -&gt; fallback.
 *   <li>6s with zero new bytes after initial data (stalled stream) -&gt; fallback.
 *   <li>Sustained throughput &ge; 0.5x bitrate (over 5s window) -&gt; extend up to 30s (+5s if video
 *       track is already confirmed).
 *   <li>Sustained throughput &lt; 0.5x bitrate for 8s -&gt; fallback with visible status reason.
 * </ul>
 */
final class StartupWatchdog {
    static final long TICK_INTERVAL_MS = 1_000L;
    static final long NO_FIRST_BYTE_MS = 6_000L;
    static final long NO_PROGRESS_MS = 6_000L;
    static final long SPEED_WINDOW_MS = 5_000L;
    static final long LOW_SPEED_CUT_MS = 8_000L;
    static final long MAX_DEADLINE_MS = 30_000L;
    static final long TRACK_CONFIRMED_GRACE_MS = 5_000L;
    private static final long DEFAULT_MIN_BYTES_PER_SEC = 128L * 1024L;

    static final class Decision {
        final boolean shouldFallback;
        final String reason;

        private Decision(boolean shouldFallback, String reason) {
            this.shouldFallback = shouldFallback;
            this.reason = reason;
        }

        static final Decision WAIT = new Decision(false, "");

        static Decision fallback(String reason) {
            return new Decision(true, reason);
        }
    }

    private final long startMs;
    private final long baseBytes;
    private long lastDeltaBytes;
    private long lastProgressMs;
    private long windowStartMs;
    private long windowStartBytes;
    private long lowSpeedStartMs;
    private long lastBufferedPosMs;

    StartupWatchdog(long nowMs, long initialUpstreamBytes) {
        this.startMs = nowMs;
        this.baseBytes = Math.max(0L, initialUpstreamBytes);
        this.lastDeltaBytes = 0L;
        this.lastProgressMs = nowMs;
        this.windowStartMs = nowMs;
        this.windowStartBytes = 0L;
        this.lowSpeedStartMs = 0L;
        this.lastBufferedPosMs = 0L;
    }

    /**
     * Evaluates startup progress on each 1s tick.
     *
     * @param nowMs monotonic elapsedRealtime in ms
     * @param currentUpstreamBytes current cumulative upstream byte counter
     * @param bufferedPositionMs current player buffered position in ms (fallback signal for
     *     non-kcache streams)
     * @param estimatedBitrateBps estimated media bitrate in bits/sec (0 if unknown)
     * @param trackConfirmed whether a video track has already been parsed and confirmed
     */
    Decision tick(
            long nowMs,
            long currentUpstreamBytes,
            long bufferedPositionMs,
            long estimatedBitrateBps,
            boolean trackConfirmed) {
        long deltaBytes = Math.max(0L, currentUpstreamBytes - baseBytes);
        boolean madeByteProgress = deltaBytes > lastDeltaBytes;
        boolean madeLiveSpeedProgress = bufferedPositionMs > 0L;
        if (madeByteProgress) {
            lastDeltaBytes = deltaBytes;
            lastProgressMs = nowMs;
        }
        if (madeLiveSpeedProgress) {
            lastBufferedPosMs = Math.max(lastBufferedPosMs, bufferedPositionMs);
            lastProgressMs = nowMs;
        }

        long elapsedMs = Math.max(0L, nowMs - startMs);
        long maxDeadline =
                trackConfirmed ? (MAX_DEADLINE_MS + TRACK_CONFIRMED_GRACE_MS) : MAX_DEADLINE_MS;
        if (elapsedMs >= maxDeadline) {
            return Decision.fallback("主线路起播超时");
        }

        boolean hasAnyData = deltaBytes > 0L || lastBufferedPosMs > 0L;
        if (!hasAnyData) {
            if (elapsedMs >= NO_FIRST_BYTE_MS) {
                return Decision.fallback("主线路无首字节响应");
            }
            return Decision.WAIT;
        }

        if (nowMs - lastProgressMs >= NO_PROGRESS_MS) {
            return Decision.fallback("主线路数据流停滞");
        }

        // Only evaluate throughput when kcache upstream bytes are flowing.
        if (deltaBytes > 0L && nowMs - windowStartMs >= SPEED_WINDOW_MS) {
            long winMs = Math.max(1L, nowMs - windowStartMs);
            long bytesPerSec = ((deltaBytes - windowStartBytes) * 1000L) / winMs;
            long minBytesPerSec =
                    estimatedBitrateBps > 0L
                            ? Math.max(DEFAULT_MIN_BYTES_PER_SEC, estimatedBitrateBps / 16L)
                            : DEFAULT_MIN_BYTES_PER_SEC;
            windowStartMs = nowMs;
            windowStartBytes = deltaBytes;
            if (bytesPerSec >= minBytesPerSec) {
                lowSpeedStartMs = 0L;
            } else {
                if (lowSpeedStartMs == 0L) {
                    lowSpeedStartMs = nowMs;
                }
            }
        }
        if (lowSpeedStartMs > 0L && nowMs - lowSpeedStartMs >= LOW_SPEED_CUT_MS) {
            return Decision.fallback("主线路下载速率过低");
        }
        return Decision.WAIT;
    }
}
