package com.irlstream.app.scene

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** Where and how a camera layer is drawn. Rect and crop are fractions (0..1) with the origin top-left. */
data class CameraLayerLook(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    /** Part of the camera picture to show: left, top, right, bottom fractions cut away. */
    val cropLeft: Float = 0f,
    val cropTop: Float = 0f,
    val cropRight: Float = 0f,
    val cropBottom: Float = 0f,
    /** Corner radius as a fraction of the layer's shorter side (0..0.5). */
    val radius: Float = 0f,
    /** Quarter turns clockwise to stand a phone camera's picture upright. */
    val turns: Int = 0,
    val mirror: Boolean = false,
)

/**
 * Draws one camera (a decoder rendering into [surface]) over the scene, cropped and with rounded, anti-aliased
 * corners. A full-frame pass: outside the layer it copies the scene drawn so far (the previous filter's texture),
 * inside it shows the camera. [onSurfaceReady] fires on the GL thread once the Surface exists.
 */
/**
 * Also used for browser layers: [bufferWidth] x [bufferHeight] is the page size and [useAlpha] keeps the
 * page's transparent parts see-through (the Surface holds premultiplied RGBA).
 */
open class CameraLayerFilter(
    private val bufferWidth: Int = 1920,
    private val bufferHeight: Int = 1080,
    private val useAlpha: Boolean = false,
    private val onSurfaceReady: (Surface) -> Unit,
) : BaseFilterRender() {
    /**
     * Set to draw the background picture again (the back camera in a box) instead of an own camera; returns the
     * texture [BackgroundTap] noted this frame.
     */
    var background: BackgroundTap? = null

    /**
     * Set for the phone's own cameras: how far behind the camera is shown, in ms, read every frame (see CameraSync).
     * The frames wait in a [FrameRing] at no more than the size the box is drawn at.
     */
    var delayMs: (() -> Int)? = null
    /** Frames per second to keep while delayed. */
    var delayFps = 30
    private var delayed: DelayedPicture? = null

    @Volatile var look = CameraLayerLook(0.65f, 0.05f, 0.3f, 0.3f)

    var surface: Surface? = null
        private set
    private var surfaceTexture: SurfaceTexture? = null
    private val oesTexture = IntArray(1)
    private val stMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    private val vertices: FloatBuffer = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(QUAD).position(0) }

    private var program = 0
    private var aPosition = 0
    private var aTexCoord = 0
    private var uScene = 0
    private var uCamera = 0
    private var uStMatrix = 0
    private var uRect = 0
    private var uCrop = 0
    private var uRadius = 0
    private var uFrameSize = 0
    private var uUseAlpha = 0
    private var uTurn = 0
    private var uBackground = 0
    private var uUseBackground = 0

    override fun initGlFilter(context: Context) {
        program = buildProgram(VERTEX, FRAGMENT)
        aPosition = GLES20.glGetAttribLocation(program, "aPosition")
        aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
        uScene = GLES20.glGetUniformLocation(program, "uScene")
        uCamera = GLES20.glGetUniformLocation(program, "uCamera")
        uStMatrix = GLES20.glGetUniformLocation(program, "uStMatrix")
        uRect = GLES20.glGetUniformLocation(program, "uRect")
        uCrop = GLES20.glGetUniformLocation(program, "uCrop")
        uRadius = GLES20.glGetUniformLocation(program, "uRadius")
        uFrameSize = GLES20.glGetUniformLocation(program, "uFrameSize")
        uUseAlpha = GLES20.glGetUniformLocation(program, "uUseAlpha")
        uTurn = GLES20.glGetUniformLocation(program, "uTurn")
        uBackground = GLES20.glGetUniformLocation(program, "uBackground")
        uUseBackground = GLES20.glGetUniformLocation(program, "uUseBackground")

        GLES20.glGenTextures(1, oesTexture, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val st = SurfaceTexture(oesTexture[0]).apply { setDefaultBufferSize(bufferWidth, bufferHeight) }
        surfaceTexture = st
        val s = Surface(st)
        surface = s
        onSurfaceReady(s)
    }

    override fun drawFilter() {
        surfaceTexture?.let {
            runCatching { it.updateTexImage() }
            it.getTransformMatrix(stMatrix)
        }
        val l = look
        val past = delayedTexture(l)
        GLES20.glUseProgram(program)
        vertices.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aPosition)
        vertices.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uStMatrix, 1, false, stMatrix, 0)
        GLES20.glUniform4f(uRect, l.left, l.top, l.left + l.width, l.top + l.height)
        GLES20.glUniform4f(uCrop, l.cropLeft, l.cropTop, 1f - l.cropRight, 1f - l.cropBottom)
        GLES20.glUniform2f(uFrameSize, width.toFloat(), height.toFloat())
        GLES20.glUniform1f(uUseAlpha, if (useAlpha) 1f else 0f)
        val shortSidePx = minOf(l.width * width, l.height * height)
        GLES20.glUniform1f(uRadius, l.radius.coerceIn(0f, 0.5f) * shortSidePx)

        // Turn (and mirror) the picture around its middle: the columns of a 2x2 matrix.
        val (c, s) = when (l.turns.mod(4)) { 1 -> 0f to 1f; 2 -> -1f to 0f; 3 -> 0f to -1f; else -> 1f to 0f }
        val m = if (l.mirror) -1f else 1f
        GLES20.glUniform4f(uTurn, c * m, -s * m, s, c)
        val tap = background
        // Both are ordinary textures laid out like the camera's picture, drawn in place of the live one.
        val still = tap?.textureId ?: past
        GLES20.glUniform1f(uUseBackground, if (still != 0) 1f else 0f)
        GLES20.glUniform1i(uBackground, 6)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE6)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, still)

        GLES20.glUniform1i(uScene, 4)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE4)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, previousTexId)
        GLES20.glUniform1i(uCamera, 5)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexture[0])
    }

    /** The camera as it was [delayMs] ago, or 0 to show it live (no delay, or nothing from the camera yet). */
    private fun delayedTexture(l: CameraLayerLook): Int {
        val delay = delayMs?.invoke() ?: 0
        if (delay <= 0) {
            releaseDelayed()
            return 0
        }
        if ((surfaceTexture?.timestamp ?: 0L) == 0L) return 0
        // The box shows the uncropped part of the picture, so this is how wide the whole picture would be drawn.
        val drawn = l.width * width / (1f - l.cropLeft - l.cropRight).coerceAtLeast(0.05f)
        val turned = l.turns.mod(2) != 0
        val current = delayed?.let { maxOf(it.width, it.height) } ?: 0
        val (w, h) = delayFrameSize(delayFrameWidth(current, drawn), turned)
        if (w != delayed?.width || h != delayed?.height) {
            releaseDelayed()
            delayed = DelayedPicture(w, h, delayFps)
        }
        val texture = delayed?.update(oesTexture[0], stMatrix, delay) ?: 0
        GLES20.glViewport(0, 0, width, height)
        return texture
    }

    private fun releaseDelayed() {
        delayed?.release()
        delayed = null
    }

    override fun disableResources() {
        GLES20.glDisableVertexAttribArray(aPosition)
        GLES20.glDisableVertexAttribArray(aTexCoord)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    override fun release() {
        releaseDelayed()
        if (program != 0) GLES20.glDeleteProgram(program)
        program = 0
        GLES20.glDeleteTextures(1, oesTexture, 0)
        surface?.release()
        surfaceTexture?.release()
        surface = null
        surfaceTexture = null
    }

    companion object {
        private const val TAG = "scene"

        // x, y, u, v as a triangle strip over the whole frame.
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

        // vTexCoord has its origin bottom-left; layer rect and crop are top-left based.
        private const val FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform sampler2D uScene;
            uniform samplerExternalOES uCamera;
            uniform mat4 uStMatrix;
            uniform vec4 uRect;
            uniform vec4 uCrop;
            uniform float uRadius;
            uniform vec2 uFrameSize;
            uniform float uUseAlpha;
            uniform vec4 uTurn;
            uniform sampler2D uBackground;
            uniform float uUseBackground;
            void main() {
                vec4 scene = texture2D(uScene, vTexCoord);
                vec2 p = vec2(vTexCoord.x, 1.0 - vTexCoord.y);
                vec2 size = uRect.zw - uRect.xy;
                vec2 local = (p - uRect.xy) / size;
                if (local.x < 0.0 || local.y < 0.0 || local.x > 1.0 || local.y > 1.0) {
                    gl_FragColor = scene;
                    return;
                }
                vec2 src = mix(uCrop.xy, uCrop.zw, local);
                src = mat2(uTurn.xy, uTurn.zw) * (src - 0.5) + 0.5;
                vec4 cam = uUseBackground > 0.5
                    ? texture2D(uBackground, vec2(src.x, 1.0 - src.y))
                    : texture2D(uCamera, (uStMatrix * vec4(src.x, 1.0 - src.y, 0.0, 1.0)).xy);
                // Rounded corners: signed distance to a rounded box, in pixels, softened over one pixel.
                vec2 halfPx = size * uFrameSize * 0.5;
                vec2 q = abs((local - 0.5) * size * uFrameSize) - (halfPx - vec2(uRadius));
                float dist = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
                float alpha = clamp(0.5 - dist, 0.0, 1.0);
                if (uUseAlpha > 0.5) {
                    // Premultiplied: the layer's colour plus what shows through its transparent parts.
                    gl_FragColor = vec4(cam.rgb * alpha + scene.rgb * (1.0 - cam.a * alpha), 1.0);
                } else {
                    gl_FragColor = mix(scene, vec4(cam.rgb, 1.0), alpha);
                }
            }
        """

        internal fun buildProgram(vertex: String, fragment: String): Int {
            fun compile(type: Int, src: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, src)
                GLES20.glCompileShader(shader)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) Log.e(TAG, "Shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}")
                return shader
            }
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(program)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(program)}")
            return program
        }
    }
}

/** Draws nothing; notes the picture as it is before any layer, so a layer can show the background again. */
class BackgroundTap : BaseFilterRender(), SkippableFilter {
    var textureId = 0
        private set

    override fun skip(inputTexId: Int): Boolean {
        textureId = inputTexId
        return true
    }

    override fun initGlFilter(context: Context) {}
    override fun initFBOLink() {}
    override fun drawFilter() {}
    override fun disableResources() {}
    override fun release() {}
}
