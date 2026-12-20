package com.pilipala.marcomovie;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.FrameLayout;

/** SurfaceView preserves the decoder's HDR output; TextureView remains an explicit fallback. */
final class VideoOutput extends FrameLayout
        implements com.pilipala.glass.GlassworkSurface.FrameSource {
    interface Listener {
        void available(Surface surface);

        default void resized(int width, int height) {}

        void destroyed();
    }

    private Listener listener;
    private Surface current;
    private final TextureView texture;
    private SurfaceView surfaceView;
    private final boolean tvDevice;
    private volatile boolean hdrContent;
    private volatile boolean externalNativeRenderer;
    private Bitmap glassFrame;
    private boolean framePending, advancing;
    private long frameAt;
    private int frameGeneration;
    private final java.util.ArrayList<Runnable> frameWaiters = new java.util.ArrayList<>();
    private final Paint glassPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect glassDstRect = new Rect();
    private float desiredFrameRate;
    private float appliedFrameRate = -1f;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    static boolean detectTvContext(Context context) {
        return KinoVideoOutputPolicySupport.detectTvContext(context);
    }

    static boolean displaySupportsHdr(Context context) {
        return KinoVideoOutputPolicySupport.displaySupportsHdr(context);
    }

    static boolean displaySupportsWideColorGamut(Context context) {
        return KinoVideoOutputPolicySupport.displaySupportsWideColorGamut(context);
    }

    static boolean shouldRequestWindowHdrColorMode(
            int sdkInt,
            boolean tvDevice,
            boolean hdrSurfaceActive,
            boolean displaySupportsHdr,
            boolean displayWideColorGamut) {
        return KinoVideoOutputPolicySupport.shouldRequestWindowHdrColorMode(
                sdkInt, tvDevice, hdrSurfaceActive, displaySupportsHdr, displayWideColorGamut);
    }

    static void setWindowHdrMode(Activity activity, boolean enableHdr) {
        KinoVideoOutputPolicySupport.setWindowHdrMode(activity, enableHdr);
    }

    static boolean shouldUseTextureView(int sdkInt, boolean tvDevice, boolean compatible) {
        return KinoVideoOutputPolicySupport.shouldUseTextureView(sdkInt, tvDevice, compatible);
    }

    VideoOutput(Context context, boolean compatible) {
        super(context);
        this.tvDevice = detectTvContext(context);
        setTag("video-output");
        setFocusable(false);
        if (shouldUseTextureView(Build.VERSION.SDK_INT, tvDevice, compatible)) {
            texture = new TextureView(context);
            addView(texture, new LayoutParams(-1, -1));
            texture.setSurfaceTextureListener(
                    new TextureView.SurfaceTextureListener() {
                        public void onSurfaceTextureAvailable(SurfaceTexture value, int w, int h) {
                            ready(new Surface(value));
                        }

                        public void onSurfaceTextureSizeChanged(
                                SurfaceTexture value, int w, int h) {
                            if (listener != null) listener.resized(w, h);
                        }

                        public boolean onSurfaceTextureDestroyed(SurfaceTexture value) {
                            gone();
                            return true;
                        }

                        public void onSurfaceTextureUpdated(SurfaceTexture value) {}
                    });
        } else {
            texture = null;
            SurfaceView surface = new SurfaceView(context);
            surfaceView = surface;
            addView(surface, new LayoutParams(-1, -1));
            surface.getHolder()
                    .addCallback(
                            new SurfaceHolder.Callback() {
                                public void surfaceCreated(SurfaceHolder holder) {
                                    ready(holder.getSurface());
                                }

                                public void surfaceChanged(
                                        SurfaceHolder holder, int format, int w, int h) {
                                    if (listener != null) listener.resized(w, h);
                                }

                                public void surfaceDestroyed(SurfaceHolder holder) {
                                    gone();
                                }
                            });
        }
    }

    void listen(Listener value) {
        listener = value;
        if (current != null && current.isValid()) listener.available(current);
    }

    private void ready(Surface value) {
        current = value;
        appliedFrameRate = -1f;
        if (desiredFrameRate > 0f) {
            applySurfaceFrameRate(value, desiredFrameRate);
        }
        if (listener != null) listener.available(value);
    }

    private void gone() {
        frameGeneration++;
        glassFrame = null;
        framePending = false;
        finishGlassFrame();
        Surface old = current;
        current = null;
        appliedFrameRate = -1f;
        if (old != null && old.isValid()) {
            applySurfaceFrameRate(old, 0f);
        }
        if (listener != null) listener.destroyed();
        if (texture != null && old != null) old.release();
    }

    void setFrameRate(float frameRate) {
        float normalized = KinoVideoOutputPolicySupport.normalizeFrameRate(frameRate);
        desiredFrameRate = normalized;
        Surface surface = current;
        if (surface == null || !surface.isValid()) return;
        applySurfaceFrameRate(surface, normalized);
    }

    private void applySurfaceFrameRate(Surface surface, float fps) {
        appliedFrameRate =
                KinoVideoOutputPolicySupport.applySurfaceFrameRate(surface, fps, appliedFrameRate);
    }

    boolean supportsPicture() {
        return texture != null;
    }

    boolean usesSurfaceView() {
        return surfaceView != null;
    }

    void setHdrContent(boolean hdr) {
        if (this.hdrContent == hdr) return;
        this.hdrContent = hdr;
        if (hdr && surfaceView != null) {
            glassFrame = null;
        }
    }

    String outputName() {
        return texture == null ? "SurfaceView · 保真输出" : "TextureView · 兼容输出";
    }

    void picture(int preset) {
        if (texture != null) PlaybackEffects.picture(texture, preset);
    }

    void setExternalNativeRenderer(boolean enabled) {
        if (externalNativeRenderer == enabled) return;
        externalNativeRenderer = enabled;
        if (enabled && surfaceView != null) {
            frameGeneration++;
            framePending = false;
            glassFrame = null;
            finishGlassFrame();
        }
    }

    static boolean shouldSkipSurfacePixelCopy(
            boolean hasSurfaceView,
            boolean tvDevice,
            boolean hdrContent,
            boolean externalNativeRenderer) {
        return KinoVideoOutputPolicySupport.shouldSkipSurfacePixelCopy(
                hasSurfaceView, tvDevice, hdrContent, externalNativeRenderer);
    }

    void setFrameAdvancing(boolean value) {
        if (advancing == value) return;
        advancing = value;
        if (!shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            com.pilipala.glass.GlassworkSurface.invalidateBackdrop(this);
        }
    }

    public boolean glassFrameAdvancing() {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            return false;
        }
        return advancing && current != null;
    }

    /** All visible controls share one bounded readback per 100 ms. */
    public void prepareGlassFrame(Runnable ready) {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null, tvDevice, hdrContent, externalNativeRenderer)) {
            glassFrame = null;
            ready.run();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (current == null
                || !current.isValid()
                || getWidth() <= 0
                || getHeight() <= 0
                || (frameAt > 0 && now - frameAt < 100)) {
            ready.run();
            return;
        }
        frameWaiters.add(ready);
        if (framePending) return;
        framePending = true;
        final int token = frameGeneration;
        int[] dims = KinoVideoOutputPolicySupport.computeGlassBitmapDims(getWidth(), getHeight());
        final Bitmap frame = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888);
        if (texture != null) {
            try {
                glassFrame = texture.getBitmap(frame);
                frameAt = now;
            } catch (RuntimeException unavailable) {
                frame.recycle();
                glassFrame = null;
            }
            frameAt = now;
            framePending = false;
            finishGlassFrame();
        } else if (Build.VERSION.SDK_INT >= 24 && surfaceView != null) {
            try {
                PixelCopy.request(
                        surfaceView,
                        frame,
                        result -> {
                            if (token != frameGeneration) {
                                frame.recycle();
                                return;
                            }
                            glassFrame = result == PixelCopy.SUCCESS ? frame : null;
                            if (glassFrame == null) frame.recycle();
                            frameAt = android.os.SystemClock.uptimeMillis();
                            framePending = false;
                            finishGlassFrame();
                        },
                        mainHandler);
            } catch (RuntimeException unavailable) {
                frame.recycle();
                glassFrame = null;
                frameAt = now;
                framePending = false;
                finishGlassFrame();
            }
        } else {
            frame.recycle();
            framePending = false;
            finishGlassFrame();
        }
    }

    interface EpisodePicture {
        void accept(Bitmap bitmap);
    }

    /** One reduced SDR output image from this video surface; never copies the window or overlays. */
    void readEpisodePicture(int width, int height, EpisodePicture callback) {
        if (externalNativeRenderer
                || hdrContent
                || current == null
                || !current.isValid()
                || width <= 0
                || height <= 0
                || !isShown()
                || !hasWindowFocus()
                || (texture == null && (surfaceView == null || Build.VERSION.SDK_INT < 24))) {
            callback.accept(null);
            return;
        }
        int[] dims = KinoVideoOutputPolicySupport.computeEpisodeBitmapDims(width, height);
        final Bitmap bitmap = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888);
        final int token = frameGeneration;
        try {
            if (texture != null) {
                Bitmap result = texture.getBitmap(bitmap);
                if (result != bitmap) bitmap.recycle();
                callback.accept(result);
            } else {
                PixelCopy.request(
                        surfaceView,
                        bitmap,
                        result -> {
                            if (result == PixelCopy.SUCCESS && token == frameGeneration)
                                callback.accept(bitmap);
                            else {
                                bitmap.recycle();
                                callback.accept(null);
                            }
                        },
                        mainHandler);
            }
        } catch (RuntimeException unavailable) {
            if (!bitmap.isRecycled()) bitmap.recycle();
            callback.accept(null);
        }
    }

    private void finishGlassFrame() {
        java.util.ArrayList<Runnable> callbacks = new java.util.ArrayList<>(frameWaiters);
        frameWaiters.clear();
        for (Runnable callback : callbacks) callback.run();
    }

    @Override
    public void draw(Canvas canvas) {
        if (com.pilipala.glass.GlassworkSurface.isCapturingBackdrop()) {
            if (glassFrame != null && !glassFrame.isRecycled()) {
                glassDstRect.set(0, 0, getWidth(), getHeight());
                canvas.drawBitmap(glassFrame, null, glassDstRect, glassPaint);
            }
            else canvas.drawColor(com.pilipala.glass.GlassworkMaterial.DARK_TINT);
            return;
        }
        super.draw(canvas);
    }
}
