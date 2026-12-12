package com.pilipala.marcomovie;

/** Decode enough pixels for the displayed artwork while bounding TV memory. */
final class ImageDecodePolicy {
    static int sample(
            int width, int height, int boxWidth, int boxHeight, boolean crop, boolean detail) {
        return com.poixtig.kino.core.KinoImageBudget.computeSampleSize(
                width, height, boxWidth, boxHeight, crop, detail);
    }

    static int targetWidth(int viewWidth, boolean detail) {
        return Math.max(
                1, Math.min(detail ? 1080 : 480, viewWidth > 64 ? viewWidth : detail ? 720 : 320));
    }

    static int targetHeight(int viewHeight, boolean detail) {
        return Math.max(
                1,
                Math.min(detail ? 1620 : 720, viewHeight > 64 ? viewHeight : detail ? 1080 : 480));
    }

    static String cacheKey(String address, int width, int height, boolean crop, boolean detail) {
        return address
                + "|"
                + width
                + "x"
                + height
                + "|"
                + (crop ? "crop" : "fit")
                + (detail ? "|detail" : "");
    }

    static int cacheBytes(int memoryClassMb) {
        return com.poixtig.kino.core.KinoImageBudget.computeCacheBytes(memoryClassMb);
    }

    static int sampleTransparent(int width, int height, int maxW, int maxH) {
        if (width <= 0 || height <= 0) return 1;
        int boundW = maxW > 0 ? maxW : 960;
        int boundH = maxH > 0 ? maxH : 320;
        int sample = 1;
        while (sample <= 16384
                && (width / (sample * 2)) >= boundW
                && (height / (sample * 2)) >= boundH) {
            sample *= 2;
        }
        return sample;
    }
}
