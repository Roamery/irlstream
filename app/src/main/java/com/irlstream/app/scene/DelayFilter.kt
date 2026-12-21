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
 * (at most [maxBytes] of GPU memory; for long delays it keeps fewer frames per second). Layers drawn after this
 * filter (other cameras, text) are not delayed.
 *
 * Frames are kept as YUV 4:2:0, 1.5 bytes per pixel instead of 4, so a 2 s delay at 1080p fits every frame. The
 * encoder brings the picture down to 4:2:0 anyway. One frame is one RGBA texture of width/4 x height*3/2: four
 * brightness values per texel on top, then U on the left and V on the right half of the rows below.
 */
class DelayFilter(private val fps: Int, private val maxBytes: Long = 400L * 1024 * 1024) : BaseFilterRender(), SkippableFilter {
    @Volatile var delayMs: Int = 0

    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(QUAD).position(0) }
    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uTex = 0
    private var packProgram = 0
    private var uPackTex = 0
    private var uPackSize = 0
    private var unpackProgram = 0
    private var uUnpackTex = 0
    private var uUnpackSize = 0

    private val textures = ArrayList<Int>()
    private val fbos = ArrayList<Int>()
    private val times = ArrayList<Long>()
    private var next = 0
    private var nextStore = 0L
    private var outTex = 0
    private val fboBinding = IntArray(1)

    override fun initGlFilter(context: Context) {
        program = CameraLayerFilter.buildProgram(VERTEX, FRAGMENT)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        packProgram = CameraLayerFilter.buildProgram(VERTEX, PACK)
        uPackTex = GLES20.glGetUniformLocation(packProgram, "uTex")
        uPackSize = GLES20.glGetUniformLocation(packProgram, "uSize")
        unpackProgram = CameraLayerFilter.buildProgram(VERTEX, UNPACK)
        uUnpackTex = GLES20.glGetUniformLocation(unpackProgram, "uTex")
        uUnpackSize = GLES20.glGetUniformLocation(unpackProgram, "uSize")
    }

    /** Without a delay the picture passes through untouched. */
    override fun skip(inputTexId: Int): Boolean {
        if (delayMs > 0) return false
        if (textures.isNotEmpty()) freeSlots()
        releaseMonitor()
        return true
    }

    private fun maxSlots(): Int {
        val frameBytes = width.toLong() * height * 3 / 2
        return (maxBytes / frameBytes.coerceAtLeast(1)).toInt().coerceIn(8, 150)
    }

    override fun drawFilter() {
        val delay = delayMs
        outTex = 0
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fboBinding, 0)
        val now = SystemClock.uptimeMillis()
        val cap = maxSlots()
        val interval = maxOf(1000.0 / fps.coerceAtLeast(1) * 0.9, (delay + 100.0) / (cap - 1)).toLong()
        val wanted = minOf(cap, ((delay + 100) / interval + 2).toInt())
        // Frames come a little unevenly: going by when one is due, not by the gap to the last, a slightly early one is
        // kept too. On average still at most one per interval, so the ring always reaches back far enough.
        if (now >= nextStore - interval / 3) {
            nextStore = maxOf(nextStore, now - interval) + interval
            val slot = if (textures.size < wanted) allocSlot() else next % textures.size
            next = (slot + 1) % wanted
            times[slot] = now
            pack(previousTexId, fbos[slot])
        }
        // The newest stored frame that is at least `delay` old; else the oldest one there is.
        var best = -1
        var oldest = -1
        for (i in times.indices) {
            val t = times[i]
            if (t <= 0) continue
            if (oldest < 0 || t < times[oldest]) oldest = i
            if (now - t >= delay && (best < 0 || t > times[best])) best = i
        }
        val pick = if (best >= 0) best else oldest
        if (pick >= 0) outTex = textures[pick]
        drawMonitor(now)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboBinding[0])
        GLES20.glViewport(0, 0, width, height)
        if (outTex == 0) return bindDraw(previousTexId)
        bindDraw(outTex, unpackProgram, uUnpackTex)
        GLES20.glUniform2f(uUnpackSize, width.toFloat(), height.toFloat())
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

    private fun bindDraw(tex: Int, program: Int = this.program, uTex: Int = this.uTex) {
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

    private fun pack(src: Int, fbo: Int) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, width / 4, height * 3 / 2)
        bindDraw(src, packProgram, uPackTex)
        GLES20.glUniform2f(uPackSize, width.toFloat(), height.toFloat())
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun allocSlot(): Int {
        val tex = IntArray(1)
        val fbo = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width / 4, height * 3 / 2, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        // Exact texels: neighbours are other pixels' values, not to be blended.
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glGenFramebuffers(1, fbo, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0)
        val status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER)
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) Log.w("sync", "Delay frame buffer incomplete: $status")
        textures += tex[0]
        fbos += fbo[0]
        times += 0L
        if (textures.size % 10 == 1) Log.i("sync", "Phone video delay: ${textures.size} frames kept (${width}x$height)")
        return textures.lastIndex
    }

    private fun freeSlots() {
        GLES20.glDeleteFramebuffers(fbos.size, fbos.toIntArray(), 0)
        GLES20.glDeleteTextures(textures.size, textures.toIntArray(), 0)
        fbos.clear(); textures.clear(); times.clear()
        next = 0
    }

    override fun disableResources() {
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    override fun release() {
        releaseMonitor()
        if (program != 0) GLES20.glDeleteProgram(program)
        if (packProgram != 0) GLES20.glDeleteProgram(packProgram)
        if (unpackProgram != 0) GLES20.glDeleteProgram(unpackProgram)
        program = 0
        packProgram = 0
        unpackProgram = 0
        freeSlots()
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

        // Full-range BT.709. Positions are whole pixels, counted from the bottom left in both directions.
        private const val PACK = """
            precision highp float;
            uniform sampler2D uTex;
            uniform vec2 uSize;
            vec3 pixel(float x, float y) { return texture2D(uTex, vec2(x, y) / uSize).rgb; }
            float luma(float x, float y) { return dot(pixel(x, y), vec3(0.2126, 0.7152, 0.0722)); }
            void main() {
                vec2 p = floor(gl_FragCoord.xy);
                if (p.y < uSize.y) {
                    float x = p.x * 4.0 + 0.5;
                    float y = p.y + 0.5;
                    gl_FragColor = vec4(luma(x, y), luma(x + 1.0, y), luma(x + 2.0, y), luma(x + 3.0, y));
                    return;
                }
                // Between four pixels, so the texture filter averages them.
                float half8 = uSize.x / 8.0;
                bool isV = p.x >= half8;
                float x = (isV ? p.x - half8 : p.x) * 8.0 + 1.0;
                float y = (p.y - uSize.y) * 2.0 + 1.0;
                vec3 k = isV ? vec3(0.5, -0.4542, -0.0458) : vec3(-0.1146, -0.3854, 0.5);
                gl_FragColor = 0.50196 + vec4(dot(pixel(x, y), k), dot(pixel(x + 2.0, y), k),
                    dot(pixel(x + 4.0, y), k), dot(pixel(x + 6.0, y), k));
            }
        """
        private const val UNPACK = """
            precision highp float;
            uniform sampler2D uTex;
            uniform vec2 uSize;
            float value(float x, float y) {
                float texel = floor(x / 4.0);
                float i = x - texel * 4.0;
                vec4 four = texture2D(uTex, vec2((texel + 0.5) / (uSize.x / 4.0), (y + 0.5) / (uSize.y * 1.5)));
                return i < 0.5 ? four.r : i < 1.5 ? four.g : i < 2.5 ? four.b : four.a;
            }
            void main() {
                vec2 p = floor(gl_FragCoord.xy);
                vec2 c = floor(p / 2.0);
                float y = value(p.x, p.y);
                float u = value(c.x, uSize.y + c.y) - 0.50196;
                float v = value(c.x + uSize.x / 2.0, uSize.y + c.y) - 0.50196;
                gl_FragColor = vec4(y + 1.5748 * v, y - 0.1873 * u - 0.4681 * v, y + 1.8556 * u, 1.0);
            }
        """
    }
}
