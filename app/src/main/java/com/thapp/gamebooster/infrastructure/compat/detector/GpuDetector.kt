package com.thapp.gamebooster.infrastructure.compat.detector

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GpuDetector @Inject constructor() {

    @Volatile
    private var cachedRenderer: String? = null

    @Volatile
    private var cachedDriver: String? = null

    fun detectGpuDriver(): String? {
        detectGpuRenderer()
        return cachedDriver
    }

    fun detectGpuRenderer(): String? {
        cachedRenderer?.let { return it }

        val detected = queryOpenGlRenderer()
        if (!detected.isNullOrBlank()) {
            cachedRenderer = detected
        }
        return detected
    }

    private fun queryOpenGlRenderer(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null

        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
            return null
        }

        var surface = EGL14.EGL_NO_SURFACE
        var context = EGL14.EGL_NO_CONTEXT

        return try {
            val configAttribs = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val numConfigs = IntArray(1)
            if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, 1, numConfigs, 0) ||
                numConfigs[0] <= 0
            ) {
                return null
            }
            val config = configs[0] ?: return null

            val contextAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                EGL14.EGL_NONE,
            )
            context = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                contextAttribs,
                0,
            )
            if (context == EGL14.EGL_NO_CONTEXT) return null

            val surfaceAttribs = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE,
            )
            surface = EGL14.eglCreatePbufferSurface(display, config, surfaceAttribs, 0)
            if (surface == EGL14.EGL_NO_SURFACE) return null

            if (!EGL14.eglMakeCurrent(display, surface, surface, context)) {
                return null
            }

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR).orEmpty().trim()
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER).orEmpty().trim()
            cachedDriver = GLES20.glGetString(GLES20.GL_VERSION)?.trim()?.takeIf { it.isNotEmpty() }

            when {
                renderer.isBlank() -> null
                vendor.isNotBlank() && !renderer.startsWith(vendor, ignoreCase = true) ->
                    "$vendor $renderer"
                else -> renderer
            }
        } catch (_: Throwable) {
            null
        } finally {
            try {
                EGL14.eglMakeCurrent(
                    display,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_SURFACE,
                    EGL14.EGL_NO_CONTEXT,
                )
                if (surface != EGL14.EGL_NO_SURFACE) {
                    EGL14.eglDestroySurface(display, surface)
                }
                if (context != EGL14.EGL_NO_CONTEXT) {
                    EGL14.eglDestroyContext(display, context)
                }
                EGL14.eglTerminate(display)
            } catch (_: Exception) {
            }
        }
    }
}
