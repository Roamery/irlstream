package com.irlstream.app.scene

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Shows the picture from [delayMs] ago: the first filter when the phone camera is the background, so the phone
 * picture lines up with external cameras that arrive later over Wi-Fi. Keeps recent frames in a ring of textures
 * (see [FrameRing]). Layers drawn after this filter are not delayed by it; the phone's own cameras as layers delay
 * themselves ([CameraLayerFilter.delayMs]).
 */
class DelayFilter(private val fps: Int, private val maxBytes: Long = 400L * 1024 * 1024) : BaseFilterRender(), SkippableFilter {
    @Volatile var delayMs: Int = 0

    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(QUAD).position(0) }
    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uTex = 0
    private var ring: FrameRing? = null
    private val fboBinding = IntArray(1)

    override fun initGlFilter(context: Context) {
        program = CameraLayerFilter.buildProgram(VERTEX, FRAGMENT)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
    }

    /** Without a delay the picture passes through untouched. */
    override fun skip(inputTexId: Int): Boolean {
        if (delayMs > 0) return false
        ring?.release()
        ring = null
        releaseMonitor()
        return true
    }

    override fun drawFilter() {
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fboBinding, 0)
        val now = SystemClock.uptimeMillis()
        val frames = ring ?: FrameRing(width, height, fps, maxBytes).also { ring = it }
        val frame = frames.exchange(previousTexId, delayMs, now)
        drawMonitor(now)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboBinding[0])
        GLES20.glViewport(0, 0, width, height)
        // The framework draws what is bound when this returns: the delayed frame, or the live picture while there is none.
        if (frame == 0) return bindDraw(previousTexId)
        frames.bind(frame)
    }

    // --- Live (undelayed) picture for framing, drawn into a small view on the phone screen only ---

    private val monitorLock = Any()
    private var monitor: Surface? = null
    private var monitorEgl: EGLSurface? = null
    private var monitorFor: Surface? = null
    private var lastMonitor = 0L

    /** A small on-screen view's Surface (null when it goes away); fed only while the picture is delayed. */
    fun setMonitor(s: Surface?) = synchronized(monitorLock) { monitor = s }

    private fun drawMonitor(now: Long) { synchronized(monitorLock) { drawMonitorLocked(now) } }

    private fun drawMonitorLocked(now: Long) {
        val target = monitor
        if (target !== monitorFor) releaseMonitor()
        if (target == null || !target.isValid || now - lastMonitor < 40) return
        lastMonitor = now
        val display = EGL14.eglGetCurrentDisplay()
        val context = EGL14.eglGetCurrentContext()
        val draw = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        val read = EGL14.eglGetCurrentSurface(EGL14.EGL_READ)
        try {
            var egl = monitorEgl
            if (egl == null) {
                val id = IntArray(1)
                EGL14.eglQueryContext(display, context, EGL14.EGL_CONFIG_ID, id, 0)
                val configs = arrayOfNulls<EGLConfig>(1)
                val n = IntArray(1)
                EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_CONFIG_ID, id[0], EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
                egl = EGL14.eglCreateWindowSurface(display, configs[0], target, intArrayOf(EGL14.EGL_NONE), 0)
                if (egl == null || egl == EGL14.EGL_NO_SURFACE) {
                    Log.w("sync", "Cannot draw the live picture: EGL error ${EGL14.eglGetError()}")
                    monitor = null
                    return
                }
                monitorEgl = egl
                monitorFor = target
            }
            if (EGL14.eglMakeCurrent(display, egl, egl, context)) {
                val size = IntArray(2)
                EGL14.eglQuerySurface(display, egl, EGL14.EGL_WIDTH, size, 0)
                EGL14.eglQuerySurface(display, egl, EGL14.EGL_HEIGHT, size, 1)
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glViewport(0, 0, size[0], size[1])
                bindDraw(previousTexId)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                EGL14.eglSwapBuffers(display, egl)
            }
        } catch (e: Exception) {
            Log.w("sync", "Live picture failed", e)
        } finally {
            EGL14.eglMakeCurrent(display, draw, read, context)
        }
    }

    private fun releaseMonitor() {
        monitorEgl?.let { EGL14.eglDestroySurface(EGL14.eglGetCurrentDisplay(), it) }
        monitorEgl = null
        monitorFor = null
    }

    private fun bindDraw(tex: Int) {
        GLES20.glUseProgram(program)
        vertices.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aPosition)
        vertices.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniform1i(uTex, 4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
    }

    override fun disableResources() {
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    override fun release() {
        releaseMonitor()
        if (program != 0) GLES20.glDeleteProgram(program)
        program = 0
        ring?.release()
        ring = null
    }

    companion object {
        private val QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        private const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """
        private const val FRAGMENT = """
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uTex;
            void main() {
                gl_FragColor = texture2D(uTex, vTexCoord);
            }
        """
    }
}
