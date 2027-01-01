// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Zero-copy OpenGL ES 2.0 hardware tone-mapping surface for 4K Dolby Vision Profile 5 (IPTPQc2).
 *
 * Decodes Profile 5 HEVC 10-bit directly into a GPU [SurfaceTexture] and renders SDR BT.709 output
 * to the TV display [Surface] using an FP16 merged matrix, rational PQ EOTF (without `pow()`), and
 * single-`sqrt` BT.1886 gamma curve.
 */
internal class DvProfile5GlToneMapSurface private constructor(
    displaySurface: Surface,
    onReady: ((DvProfile5GlToneMapSurface?) -> Unit)? = null,
) :
    SurfaceTexture.OnFrameAvailableListener {

    private val glThread: HandlerThread
    private val glHandler: Handler
    private val texMatrix = FloatArray(16)
    private val quadBuf: FloatBuffer

    private var eglDisplay: EGLDisplay? = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext? = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface? = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var oesTexId = 0
    private var aPosLoc = 0
    private var aTexLoc = 0
    private var uTexMatrixLoc = 0
    private var uTexLoc = 0
    private var inputTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null

    @Volatile
    private var released = false

    init {
        quadBuf = ByteBuffer.allocateDirect(QUAD_COORDS.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        quadBuf.put(QUAD_COORDS).position(0)

        glThread = HandlerThread("kino-dv5-gl", Process.THREAD_PRIORITY_DISPLAY)
        glThread.start()
        glHandler = Handler(glThread.looper)

        if (onReady != null) {
            val posted = glHandler.post {
                if (released) {
                    destroyGl()
                    glThread.quitSafely()
                    onReady(null)
                    return@post
                }
                try {
                    initGl(displaySurface)
                } catch (err: Exception) {
                    AppLog.w("DvToneMap", "GL setup error: ${err.message}", null)
                    destroyGl()
                }
                val input = inputSurface
                if (!released && input != null && input.isValid) {
                    onReady(this)
                } else {
                    release()
                    onReady(null)
                }
            }
            if (!posted) {
                release()
                onReady(null)
            }
        } else {
            val latch = CountDownLatch(1)
            glHandler.post {
                try {
                    initGl(displaySurface)
                } catch (err: Exception) {
                    AppLog.w("DvToneMap", "GL setup error: ${err.message}", null)
                    destroyGl()
                } finally {
                    latch.countDown()
                }
            }
            try {
                latch.await(1500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    fun getInputSurface(): Surface? = inputSurface

    private fun initGl(displaySurface: Surface) {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        eglDisplay = display
        val ver = IntArray(2)
        if (display == null || display == EGL14.EGL_NO_DISPLAY ||
            !EGL14.eglInitialize(display, ver, 0, ver, 1)
        ) {
            throw IllegalStateException("eglInitialize failed")
        }
        val cfgAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numCfg = IntArray(1)
        if (!EGL14.eglChooseConfig(display, cfgAttribs, 0, configs, 0, 1, numCfg, 0) ||
            numCfg[0] <= 0 || configs[0] == null
        ) {
            throw IllegalStateException("eglChooseConfig failed")
        }
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        eglContext = context
        if (context == null || context == EGL14.EGL_NO_CONTEXT) {
            throw IllegalStateException("eglCreateContext failed")
        }
        val surfAttribs = intArrayOf(EGL14.EGL_NONE)
        val surface = EGL14.eglCreateWindowSurface(display, configs[0], displaySurface, surfAttribs, 0)
        eglSurface = surface
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            throw IllegalStateException("eglCreateWindowSurface failed")
        }
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
            throw IllegalStateException("eglMakeCurrent failed")
        }

        val vs = compileShader(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vs)
        GLES20.glAttachShader(program, fs)
        GLES20.glLinkProgram(program)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            throw IllegalStateException("GL link failed: ${GLES20.glGetProgramInfoLog(program)}")
        }

        aPosLoc = GLES20.glGetAttribLocation(program, "aPos")
        aTexLoc = GLES20.glGetAttribLocation(program, "aTex")
        uTexMatrixLoc = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uTexLoc = GLES20.glGetUniformLocation(program, "uTex")

        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        oesTexId = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
        )
        GLES20.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
        )

        val texture = SurfaceTexture(oesTexId)
        texture.setOnFrameAvailableListener(this, glHandler)
        inputTexture = texture
        inputSurface = Surface(texture)
    }

    override fun onFrameAvailable(st: SurfaceTexture) {
        val display = eglDisplay
        val surface = eglSurface
        if (released || display == null || display == EGL14.EGL_NO_DISPLAY ||
            surface == null || surface == EGL14.EGL_NO_SURFACE
        ) {
            return
        }
        try {
            st.updateTexImage()
            st.getTransformMatrix(texMatrix)
            val dims = IntArray(2)
            EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, dims, 0)
            EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, dims, 1)
            if (dims[0] > 0 && dims[1] > 0) {
                GLES20.glViewport(0, 0, dims[0], dims[1])
            }
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES20.glUniform1i(uTexLoc, 0)
            GLES20.glUniformMatrix4fv(uTexMatrixLoc, 1, false, texMatrix, 0)

            quadBuf.position(0)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
            GLES20.glEnableVertexAttribArray(aPosLoc)
            quadBuf.position(2)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
            GLES20.glEnableVertexAttribArray(aTexLoc)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGL14.eglSwapBuffers(display, surface)
        } catch (_: Exception) {
        }
    }

    fun release() {
        if (released) return
        released = true
        val posted = try {
            glHandler.post {
                destroyGl()
                try {
                    glThread.quitSafely()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            false
        }
        if (!posted) {
            try {
                glThread.quitSafely()
            } catch (_: Exception) {
            }
        }
    }

    private fun destroyGl() {
        try {
            inputSurface?.release()
        } catch (_: Exception) {
        } finally {
            inputSurface = null
        }
        try {
            inputTexture?.let {
                it.setOnFrameAvailableListener(null)
                it.release()
            }
        } catch (_: Exception) {
        } finally {
            inputTexture = null
        }
        try {
            if (oesTexId != 0) {
                GLES20.glDeleteTextures(1, intArrayOf(oesTexId), 0)
                oesTexId = 0
            }
            if (program != 0) {
                GLES20.glDeleteProgram(program)
                program = 0
            }
        } catch (_: Exception) {
        }
        try {
            val display = eglDisplay
            if (display != null && display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT
                )
                val surface = eglSurface
                if (surface != null && surface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(display, surface)
                }
                val context = eglContext
                if (context != null && context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(display, context)
                }
                EGL14.eglTerminate(display)
            }
        } catch (_: Exception) {
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
    }

    companion object {
        private const val VERTEX_SHADER =
            "attribute vec4 aPos;\n" +
                "attribute vec4 aTex;\n" +
                "uniform mat4 uTexMatrix;\n" +
                "varying vec2 vTex;\n" +
                "void main() {\n" +
                "  gl_Position = aPos;\n" +
                "  vTex = (uTexMatrix * aTex).xy;\n" +
                "}\n"

        // Zero-copy IPTPQc2 -> BT.709 SDR tone-mapping shader (no pow(), single sqrt gamma).
        private const val FRAGMENT_SHADER =
            "#extension GL_OES_EGL_image_external : require\n" +
                "precision mediump float;\n" +
                "uniform samplerExternalOES uTex;\n" +
                "varying vec2 vTex;\n" +
                "vec3 pqToLinearFast(vec3 v) {\n" +
                "  vec3 x = clamp(v, 0.0, 1.0);\n" +
                "  vec3 x2 = x * x;\n" +
                "  vec3 x4 = x2 * x2;\n" +
                "  vec3 num = max(x * 0.145 + x2 * 0.56 + x4 * 0.295 - 0.012, 0.0);\n" +
                "  vec3 den = max(1.0 - 0.86 * x + 0.12 * x2, 0.035);\n" +
                "  return (num * num) / (den * den);\n" +
                "}\n" +
                "void main() {\n" +
                "  vec3 ipt = texture2D(uTex, vTex).rgb;\n" +
                "  float I = clamp((ipt.r - 0.0627) * 1.1644, 0.0, 1.0);\n" +
                "  float P = (ipt.g - 0.5) * 1.1384;\n" +
                "  float T = (ipt.b - 0.5) * 1.1384;\n" +
                "  vec3 lmsPq = vec3(\n" +
                "      I + 0.0976 * P + 0.2052 * T,\n" +
                "      I - 0.1139 * P + 0.1332 * T,\n" +
                "      I + 0.0326 * P - 0.6769 * T);\n" +
                "  vec3 lms = pqToLinearFast(lmsPq);\n" +
                "  vec3 rgb709 = vec3(\n" +
                "       5.4722 * lms.r - 4.6419 * lms.g + 0.1697 * lms.b,\n" +
                "      -1.1252 * lms.r + 2.2932 * lms.g - 0.1680 * lms.b,\n" +
                "       0.0298 * lms.r - 0.1932 * lms.g + 1.1634 * lms.b);\n" +
                "  rgb709 = max(rgb709, 0.0);\n" +
                "  float peak = max(rgb709.r, max(rgb709.g, rgb709.b));\n" +
                "  float scale = peak > 0.0001 ? (peak / (1.0 + peak * 0.85)) / peak : 1.0;\n" +
                "  vec3 mapped = clamp(rgb709 * scale * 1.15, 0.0, 1.0);\n" +
                "  vec3 sdr = sqrt(mapped * (0.88 + 0.12 * mapped));\n" +
                "  gl_FragColor = vec4(sdr, 1.0);\n" +
                "}\n"

        private val QUAD_COORDS = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f
        )

        @JvmStatic
        fun createAsync(
            displaySurface: Surface?,
            onReady: (DvProfile5GlToneMapSurface?) -> Unit,
        ) {
            if (displaySurface == null || !displaySurface.isValid) {
                onReady(null)
                return
            }
            try {
                DvProfile5GlToneMapSurface(displaySurface, onReady)
            } catch (err: Exception) {
                AppLog.w("DvToneMap", "createAsync failed: ${err.message}", null)
                onReady(null)
            }
        }

        @JvmStatic
        fun create(displaySurface: Surface?): DvProfile5GlToneMapSurface? {
            if (displaySurface == null || !displaySurface.isValid) return null
            return try {
                val pipe = DvProfile5GlToneMapSurface(displaySurface)
                val input = pipe.inputSurface
                if (input != null && input.isValid) {
                    pipe
                } else {
                    pipe.release()
                    null
                }
            } catch (err: Exception) {
                AppLog.w("DvToneMap", "GLES20 DV Profile 5 init failed: ${err.message}", null)
                null
            }
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, src)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw IllegalStateException("Shader compile failed: $log")
            }
            return shader
        }
    }
}
