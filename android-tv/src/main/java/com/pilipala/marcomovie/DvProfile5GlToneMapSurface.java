// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.graphics.SurfaceTexture;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Zero-copy OpenGL ES 2.0 hardware tone-mapping surface for 4K Dolby Vision Profile 5 (IPTPQc2).
 *
 * <p>Decodes Profile 5 HEVC 10-bit directly into a GPU {@link SurfaceTexture} and renders SDR
 * BT.709 output to the TV display {@link Surface} using an FP16 merged matrix, rational PQ EOTF
 * (without {@code pow()}), and single-{@code sqrt} BT.1886 gamma curve.
 */
final class DvProfile5GlToneMapSurface implements SurfaceTexture.OnFrameAvailableListener {
    private static final String VERTEX_SHADER =
            "attribute vec4 aPos;\n"
                    + "attribute vec4 aTex;\n"
                    + "uniform mat4 uTexMatrix;\n"
                    + "varying vec2 vTex;\n"
                    + "void main() {\n"
                    + "  gl_Position = aPos;\n"
                    + "  vTex = (uTexMatrix * aTex).xy;\n"
                    + "}\n";

    // Zero-copy IPTPQc2 -> BT.709 SDR tone-mapping shader (no pow(), single sqrt gamma).
    private static final String FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n"
                    + "precision mediump float;\n"
                    + "uniform samplerExternalOES uTex;\n"
                    + "varying vec2 vTex;\n"
                    + "vec3 pqToLinearFast(vec3 v) {\n"
                    + "  vec3 x = clamp(v, 0.0, 1.0);\n"
                    + "  vec3 x2 = x * x;\n"
                    + "  vec3 x4 = x2 * x2;\n"
                    + "  vec3 num = max(x * 0.145 + x2 * 0.56 + x4 * 0.295 - 0.012, 0.0);\n"
                    + "  vec3 den = max(1.0 - 0.86 * x + 0.12 * x2, 0.035);\n"
                    + "  return (num * num) / (den * den);\n"
                    + "}\n"
                    + "void main() {\n"
                    + "  vec3 ipt = texture2D(uTex, vTex).rgb;\n"
                    + "  float I = clamp((ipt.r - 0.0627) * 1.1644, 0.0, 1.0);\n"
                    + "  float P = (ipt.g - 0.5) * 1.1384;\n"
                    + "  float T = (ipt.b - 0.5) * 1.1384;\n"
                    + "  vec3 lmsPq = vec3(\n"
                    + "      I + 0.0976 * P + 0.2052 * T,\n"
                    + "      I - 0.1139 * P + 0.1332 * T,\n"
                    + "      I + 0.0326 * P - 0.6769 * T);\n"
                    + "  vec3 lms = pqToLinearFast(lmsPq);\n"
                    + "  vec3 rgb709 = vec3(\n"
                    + "       5.4722 * lms.r - 4.6419 * lms.g + 0.1697 * lms.b,\n"
                    + "      -1.1252 * lms.r + 2.2932 * lms.g - 0.1680 * lms.b,\n"
                    + "       0.0298 * lms.r - 0.1932 * lms.g + 1.1634 * lms.b);\n"
                    + "  rgb709 = max(rgb709, 0.0);\n"
                    + "  float peak = max(rgb709.r, max(rgb709.g, rgb709.b));\n"
                    + "  float scale = peak > 0.0001 ? (peak / (1.0 + peak * 0.85)) / peak : 1.0;\n"
                    + "  vec3 mapped = clamp(rgb709 * scale * 1.15, 0.0, 1.0);\n"
                    + "  vec3 sdr = sqrt(mapped * (0.88 + 0.12 * mapped));\n"
                    + "  gl_FragColor = vec4(sdr, 1.0);\n"
                    + "}\n";

    private static final float[] QUAD_COORDS = {
        -1f, -1f, 0f, 0f,
         1f, -1f, 1f, 0f,
        -1f,  1f, 0f, 1f,
         1f,  1f, 1f, 1f
    };

    private final HandlerThread glThread;
    private final Handler glHandler;
    private final float[] texMatrix = new float[16];
    private final FloatBuffer quadBuf;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private int program;
    private int oesTexId;
    private int aPosLoc;
    private int aTexLoc;
    private int uTexMatrixLoc;
    private int uTexLoc;
    private SurfaceTexture inputTexture;
    private Surface inputSurface;
    private volatile boolean released;

    static DvProfile5GlToneMapSurface create(Surface displaySurface) {
        if (displaySurface == null || !displaySurface.isValid()) return null;
        try {
            DvProfile5GlToneMapSurface pipe = new DvProfile5GlToneMapSurface(displaySurface);
            if (pipe.inputSurface != null && pipe.inputSurface.isValid()) {
                return pipe;
            }
            pipe.release();
        } catch (Throwable err) {
            AppLog.w("DvToneMap", "GLES20 DV Profile 5 init failed: " + err.getMessage(), null);
        }
        return null;
    }

    private DvProfile5GlToneMapSurface(Surface displaySurface) {
        quadBuf =
                ByteBuffer.allocateDirect(QUAD_COORDS.length * 4)
                        .order(ByteOrder.nativeOrder())
                        .asFloatBuffer();
        quadBuf.put(QUAD_COORDS).position(0);

        glThread = new HandlerThread("kino-dv5-gl", android.os.Process.THREAD_PRIORITY_DISPLAY);
        glThread.start();
        glHandler = new Handler(glThread.getLooper());

        CountDownLatch latch = new CountDownLatch(1);
        glHandler.post(
                () -> {
                    try {
                        initGl(displaySurface);
                    } catch (Throwable err) {
                        AppLog.w("DvToneMap", "GL setup error: " + err.getMessage(), null);
                        destroyGl();
                    } finally {
                        latch.countDown();
                    }
                });
        try {
            latch.await(1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    Surface getInputSurface() {
        return inputSurface;
    }

    private void initGl(Surface displaySurface) {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] ver = new int[2];
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) {
            throw new IllegalStateException("eglInitialize failed");
        }
        int[] cfgAttribs = {
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] numCfg = new int[1];
        if (!EGL14.eglChooseConfig(eglDisplay, cfgAttribs, 0, configs, 0, 1, numCfg, 0)
                || numCfg[0] <= 0) {
            throw new IllegalStateException("eglChooseConfig failed");
        }
        int[] ctxAttribs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0);
        if (eglContext == null || eglContext == EGL14.EGL_NO_CONTEXT) {
            throw new IllegalStateException("eglCreateContext failed");
        }
        int[] surfAttribs = {EGL14.EGL_NONE};
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, configs[0], displaySurface, surfAttribs, 0);
        if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) {
            throw new IllegalStateException("eglCreateWindowSurface failed");
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            throw new IllegalStateException("eglMakeCurrent failed");
        }

        int vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER);
        int fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, vs);
        GLES20.glAttachShader(program, fs);
        GLES20.glLinkProgram(program);
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        int[] linked = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0);
        if (linked[0] == 0) {
            throw new IllegalStateException("GL link failed: " + GLES20.glGetProgramInfoLog(program));
        }

        aPosLoc = GLES20.glGetAttribLocation(program, "aPos");
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex");
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix");
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex");

        int[] tex = new int[1];
        GLES20.glGenTextures(1, tex, 0);
        oesTexId = tex[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        inputTexture = new SurfaceTexture(oesTexId);
        inputTexture.setOnFrameAvailableListener(this, glHandler);
        inputSurface = new Surface(inputTexture);
    }

    private static int compileShader(int type, String src) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, src);
        GLES20.glCompileShader(shader);
        int[] status = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0);
        if (status[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(shader);
            GLES20.glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return shader;
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        if (released || eglDisplay == EGL14.EGL_NO_DISPLAY || eglSurface == EGL14.EGL_NO_SURFACE) {
            return;
        }
        try {
            st.updateTexImage();
            st.getTransformMatrix(texMatrix);
            int[] dims = new int[2];
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_WIDTH, dims, 0);
            EGL14.eglQuerySurface(eglDisplay, eglSurface, EGL14.EGL_HEIGHT, dims, 1);
            if (dims[0] > 0 && dims[1] > 0) {
                GLES20.glViewport(0, 0, dims[0], dims[1]);
            }
            GLES20.glUseProgram(program);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId);
            GLES20.glUniform1i(uTexLoc, 0);
            GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0);

            quadBuf.position(0);
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf);
            GLES20.glEnableVertexAttribArray(aPosLoc);
            quadBuf.position(2);
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf);
            GLES20.glEnableVertexAttribArray(aTexLoc);

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            EGL14.eglSwapBuffers(eglDisplay, eglSurface);
        } catch (Throwable ignored) {
        }
    }

    void release() {
        if (released) return;
        released = true;
        CountDownLatch latch = new CountDownLatch(1);
        try {
            glHandler.post(
                    () -> {
                        destroyGl();
                        latch.countDown();
                    });
            latch.await(500L, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
        try {
            glThread.quitSafely();
        } catch (Throwable ignored) {
        }
    }

    private void destroyGl() {
        try {
            if (inputSurface != null) {
                inputSurface.release();
                inputSurface = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (inputTexture != null) {
                inputTexture.setOnFrameAvailableListener(null);
                inputTexture.release();
                inputTexture = null;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (oesTexId != 0) {
                GLES20.glDeleteTextures(1, new int[] {oesTexId}, 0);
                oesTexId = 0;
            }
            if (program != 0) {
                GLES20.glDeleteProgram(program);
                program = 0;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                        eglDisplay,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_SURFACE,
                        EGL14.EGL_NO_CONTEXT);
                if (eglSurface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(eglDisplay, eglSurface);
                }
                if (eglContext != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(eglDisplay, eglContext);
                }
                EGL14.eglTerminate(eglDisplay);
            }
        } catch (Throwable ignored) {
        }
        eglSurface = EGL14.EGL_NO_SURFACE;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglDisplay = EGL14.EGL_NO_DISPLAY;
    }
}
