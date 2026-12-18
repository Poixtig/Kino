// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.view.View;
import java.io.File;
import java.io.FileOutputStream;

/**
 * Subtle matte Apple TV-style acoustic tick on D-pad navigation and confirm actions. Synthesized in
 * memory (~7ms PCM WAV) and cached in {@link Context#getCacheDir()}, costing zero bundled APK
 * assets and zero main-thread I/O.
 */
final class TvFocusSound {
    static final int SAMPLE_RATE_HZ = 44100;
    static final long MIN_TICK_INTERVAL_MS = 38L;

    static final long MIN_BOUNDARY_INTERVAL_MS = 180L;

    private static final float FOCUS_VOLUME = 0.16f;
    private static final float CONFIRM_VOLUME = 0.20f;
    private static final float BOUNDARY_VOLUME = 0.15f;
    private static final float BACK_VOLUME = 0.14f;

    private static SoundPool pool;
    private static int tickSoundId;
    private static int confirmSoundId;
    private static int boundarySoundId;
    private static int backSoundId;
    private static volatile boolean loading;
    private static volatile boolean ready;
    private static volatile Boolean cachedEnabled;
    private static long lastTickUptimeMs;
    private static long lastBoundaryUptimeMs;

    private static final java.util.concurrent.Executor INIT_POOL =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("kino-focus-sound", 1, 8);

    private TvFocusSound() {}

    static void invalidateEnabledCache() {
        cachedEnabled = null;
    }

    static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        Boolean cached = cachedEnabled;
        if (cached != null) return cached;
        boolean val = ctx.getSharedPreferences(Prefs.FILE, 0).getBoolean(Prefs.TV_FOCUS_SOUND, true);
        cachedEnabled = val;
        return val;
    }

    private static void playAsync(final int soundId, final float volume) {
        final SoundPool activePool = pool;
        if (activePool == null || soundId == 0) return;
        try {
            INIT_POOL.execute(
                    () -> {
                        try {
                            activePool.play(soundId, volume, volume, 1, 0, 1.0f);
                        } catch (Throwable ignored) {
                        }
                    });
        } catch (Throwable ignored) {
        }
    }

    static boolean shouldPlayTick(
            boolean soundEnabled,
            boolean isTv,
            boolean inHiddenFullscreenPlayer,
            long nowUptimeMs,
            long lastPlayedUptimeMs) {
        if (!soundEnabled || !isTv || inHiddenFullscreenPlayer) return false;
        return nowUptimeMs - lastPlayedUptimeMs >= MIN_TICK_INTERVAL_MS;
    }

    /** Synthesizes a click-free 16-bit mono PCM WAV tick (~7.2ms nav tick / ~11.3ms confirm). */
    static byte[] buildTickWavBytes(boolean confirm) {
        int sampleCount = confirm ? 500 : 320;
        int dataBytes = sampleCount * 2;
        byte[] wav = new byte[44 + dataBytes];

        // RIFF header
        wav[0] = 'R';
        wav[1] = 'I';
        wav[2] = 'F';
        wav[3] = 'F';
        writeIntLe(wav, 4, 36 + dataBytes);
        wav[8] = 'W';
        wav[9] = 'A';
        wav[10] = 'V';
        wav[11] = 'E';

        // fmt chunk
        wav[12] = 'f';
        wav[13] = 'm';
        wav[14] = 't';
        wav[15] = ' ';
        writeIntLe(wav, 16, 16); // PCM chunk size
        writeShortLe(wav, 20, 1); // PCM format
        writeShortLe(wav, 22, 1); // Mono
        writeIntLe(wav, 24, SAMPLE_RATE_HZ);
        writeIntLe(wav, 28, SAMPLE_RATE_HZ * 2);
        writeShortLe(wav, 32, 2); // Block align
        writeShortLe(wav, 34, 16); // Bits per sample

        // data chunk
        wav[36] = 'd';
        wav[37] = 'a';
        wav[38] = 't';
        wav[39] = 'a';
        writeIntLe(wav, 40, dataBytes);

        double attackSec = 0.0008;
        double decayTau = confirm ? 0.0024 : 0.0015;
        double peakAmp = confirm ? 0.44 : 0.36;
        for (int i = 0; i < sampleCount; i++) {
            double t = i / (double) SAMPLE_RATE_HZ;
            double env = Math.exp(-t / decayTau);
            if (t < attackSec) {
                env *= 0.5 * (1.0 - Math.cos(Math.PI * (t / attackSec)));
            }
            if (i >= sampleCount - 24) {
                env *= (sampleCount - 1 - i) / 24.0;
            }
            double wave;
            if (confirm) {
                wave =
                        0.65 * Math.sin(2.0 * Math.PI * 520.0 * t)
                                + 0.35 * Math.sin(2.0 * Math.PI * 780.0 * t);
            } else {
                double freq = 660.0 - 350.0 * (i / (double) sampleCount);
                wave = Math.sin(2.0 * Math.PI * freq * t);
            }
            short sample = (short) Math.round(wave * env * peakAmp * 32767.0);
            writeShortLe(wav, 44 + i * 2, sample);
        }
        return wav;
    }

    /** Synthesizes a muted low woody thud (~9ms) for D-pad edge boundary hits. */
    static byte[] buildBoundaryWavBytes() {
        int sampleCount = 400;
        int dataBytes = sampleCount * 2;
        byte[] wav = new byte[44 + dataBytes];
        writeWavHeader(wav, dataBytes);
        double attackSec = 0.0009;
        double decayTau = 0.0022;
        double peakAmp = 0.42;
        for (int i = 0; i < sampleCount; i++) {
            double t = i / (double) SAMPLE_RATE_HZ;
            double env = Math.exp(-t / decayTau);
            if (t < attackSec) env *= 0.5 * (1.0 - Math.cos(Math.PI * (t / attackSec)));
            if (i >= sampleCount - 24) env *= (sampleCount - 1 - i) / 24.0;
            double freq = 210.0 - 75.0 * (i / (double) sampleCount);
            double wave = 0.78 * Math.sin(2.0 * Math.PI * freq * t)
                    + 0.22 * Math.sin(2.0 * Math.PI * (freq * 0.5) * t);
            short sample = (short) Math.round(wave * env * peakAmp * 32767.0);
            writeShortLe(wav, 44 + i * 2, sample);
        }
        return wav;
    }

    /** Synthesizes a soft downward tone (~8.2ms) for Back/dismiss actions. */
    static byte[] buildBackWavBytes() {
        int sampleCount = 360;
        int dataBytes = sampleCount * 2;
        byte[] wav = new byte[44 + dataBytes];
        writeWavHeader(wav, dataBytes);
        double attackSec = 0.0008;
        double decayTau = 0.0019;
        double peakAmp = 0.34;
        for (int i = 0; i < sampleCount; i++) {
            double t = i / (double) SAMPLE_RATE_HZ;
            double env = Math.exp(-t / decayTau);
            if (t < attackSec) env *= 0.5 * (1.0 - Math.cos(Math.PI * (t / attackSec)));
            if (i >= sampleCount - 24) env *= (sampleCount - 1 - i) / 24.0;
            double freq = 520.0 - 180.0 * (i / (double) sampleCount);
            double wave = Math.sin(2.0 * Math.PI * freq * t);
            short sample = (short) Math.round(wave * env * peakAmp * 32767.0);
            writeShortLe(wav, 44 + i * 2, sample);
        }
        return wav;
    }

    private static void writeWavHeader(byte[] wav, int dataBytes) {
        wav[0] = 'R';
        wav[1] = 'I';
        wav[2] = 'F';
        wav[3] = 'F';
        writeIntLe(wav, 4, 36 + dataBytes);
        wav[8] = 'W';
        wav[9] = 'A';
        wav[10] = 'V';
        wav[11] = 'E';
        wav[12] = 'f';
        wav[13] = 'm';
        wav[14] = 't';
        wav[15] = ' ';
        writeIntLe(wav, 16, 16);
        writeShortLe(wav, 20, 1);
        writeShortLe(wav, 22, 1);
        writeIntLe(wav, 24, SAMPLE_RATE_HZ);
        writeIntLe(wav, 28, SAMPLE_RATE_HZ * 2);
        writeShortLe(wav, 32, 2);
        writeShortLe(wav, 34, 16);
        wav[36] = 'd';
        wav[37] = 'a';
        wav[38] = 't';
        wav[39] = 'a';
        writeIntLe(wav, 40, dataBytes);
    }

    private static void writeIntLe(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value & 0xff);
        dst[offset + 1] = (byte) ((value >>> 8) & 0xff);
        dst[offset + 2] = (byte) ((value >>> 16) & 0xff);
        dst[offset + 3] = (byte) ((value >>> 24) & 0xff);
    }

    private static void writeShortLe(byte[] dst, int offset, int value) {
        dst[offset] = (byte) (value & 0xff);
        dst[offset + 1] = (byte) ((value >>> 8) & 0xff);
    }

    private static void ensureLoadedAsync(Context ctx) {
        if (ready || loading || ctx == null) return;
        final Context app = ctx.getApplicationContext();
        loading = true;
        INIT_POOL.execute(
                () -> {
                    try {
                        File cacheDir = app.getCacheDir();
                        if (cacheDir == null) return;
                        File tickFile = new File(cacheDir, "tv_focus_tick_v1.wav");
                        File confirmFile = new File(cacheDir, "tv_focus_confirm_v1.wav");
                        File boundaryFile = new File(cacheDir, "tv_focus_boundary_v1.wav");
                        File backFile = new File(cacheDir, "tv_focus_back_v1.wav");
                        if (!tickFile.isFile() || tickFile.length() <= 44) {
                            writeFileBytes(tickFile, buildTickWavBytes(false));
                        }
                        if (!confirmFile.isFile() || confirmFile.length() <= 44) {
                            writeFileBytes(confirmFile, buildTickWavBytes(true));
                        }
                        if (!boundaryFile.isFile() || boundaryFile.length() <= 44) {
                            writeFileBytes(boundaryFile, buildBoundaryWavBytes());
                        }
                        if (!backFile.isFile() || backFile.length() <= 44) {
                            writeFileBytes(backFile, buildBackWavBytes());
                        }
                        AudioAttributes attrs =
                                new AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                        .build();
                        SoundPool nextPool =
                                new SoundPool.Builder()
                                        .setMaxStreams(3)
                                        .setAudioAttributes(attrs)
                                        .build();
                        int tId = nextPool.load(tickFile.getAbsolutePath(), 1);
                        int cId = nextPool.load(confirmFile.getAbsolutePath(), 1);
                        int bId = nextPool.load(boundaryFile.getAbsolutePath(), 1);
                        int kId = nextPool.load(backFile.getAbsolutePath(), 1);
                        pool = nextPool;
                        tickSoundId = tId;
                        confirmSoundId = cId;
                        boundarySoundId = bId;
                        backSoundId = kId;
                        ready = tId != 0 && cId != 0;
                    } catch (Throwable ignored) {
                    } finally {
                        loading = false;
                    }
                });
    }

    private static void writeFileBytes(File file, byte[] bytes) throws Exception {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static boolean isInHiddenFullscreenPlayback(MainActivity a) {
        return a != null
                && a.current != null
                && a.current.player
                && !a.miniMode
                && !a.controlsVisible;
    }

    static void prewarm(MainActivity a) {
        if (a != null && a.isTvDevice() && isEnabled(a)) {
            ensureLoadedAsync(a);
        }
    }

    static void onFocusMoved(MainActivity a, View oldFocus, View newFocus) {
        if (a == null || oldFocus == null || newFocus == null || oldFocus == newFocus) return;
        if (!a.isTvDevice() || !isEnabled(a)) return;
        long now = SystemClock.uptimeMillis();
        if (!shouldPlayTick(true, true, isInHiddenFullscreenPlayback(a), now, lastTickUptimeMs)) {
            return;
        }
        lastTickUptimeMs = now;
        if (!ready || pool == null || tickSoundId == 0) {
            ensureLoadedAsync(a);
            return;
        }
        playAsync(tickSoundId, FOCUS_VOLUME);
    }

    static void onConfirmKey(MainActivity a) {
        if (a == null || !a.isTvDevice() || !isEnabled(a)) return;
        if (isInHiddenFullscreenPlayback(a)) return;
        if (!ready || pool == null || confirmSoundId == 0) {
            ensureLoadedAsync(a);
            return;
        }
        lastTickUptimeMs = SystemClock.uptimeMillis();
        playAsync(confirmSoundId, CONFIRM_VOLUME);
    }

    static void onBoundaryHit(MainActivity a) {
        if (a == null || !a.isTvDevice() || !isEnabled(a)) return;
        if (isInHiddenFullscreenPlayback(a)) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastBoundaryUptimeMs < MIN_BOUNDARY_INTERVAL_MS) return;
        lastBoundaryUptimeMs = now;
        if (!ready || pool == null || boundarySoundId == 0) {
            ensureLoadedAsync(a);
            return;
        }
        playAsync(boundarySoundId, BOUNDARY_VOLUME);
    }

    static void onBackKey(MainActivity a) {
        if (a == null || !a.isTvDevice() || !isEnabled(a)) return;
        if (isInHiddenFullscreenPlayback(a)) return;
        if (!ready || pool == null || backSoundId == 0) {
            ensureLoadedAsync(a);
            return;
        }
        lastTickUptimeMs = SystemClock.uptimeMillis();
        playAsync(backSoundId, BACK_VOLUME);
    }
}
