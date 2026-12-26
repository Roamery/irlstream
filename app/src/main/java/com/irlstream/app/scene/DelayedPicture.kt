package com.irlstream.app.scene

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MAX_BYTES = 120L * 1024 * 1024

/**
 * One camera's picture from a while ago, at [width] x [height]: each frame the camera (an external texture) is
 * copied into an ordinary one, kept in a [FrameRing], and the frame that is due is drawn into another. GL thread.
 */
class DelayedPicture(val width: Int, val height: Int, fps: Int) {
    private val ring = FrameRing(width, height, fps, MAX_BYTES)
    private val textures = IntArray(2)
    private val fbos = IntArray(2)
    private val binding = IntArray(1)
    private val vertices = ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply { put(QUAD).position(0) }
    private val program = CameraLayerFilter.buildProgram(VERTEX, COPY)
    private val aPosition = GLES20.glGetAttribLocation(program, "aPosition")
    private val aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
    private val uCamera = GLES20.glGetUniformLocation(program, "uCamera")
    private val uStMatrix = GLES20.glGetUniformLocation(program, "uStMatrix")

    init {
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, binding, 0)
        GLES20.glGenTextures(2, textures, 0)
        GLES20.glGenFramebuffers(2, fbos, 0)
        for (i in 0..1) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[i])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[i])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, textures[i], 0)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, binding[0])
    }

    /**
     * Takes the camera's current frame and returns the texture with the one from [delay] ms ago (0 while there is
     * none). Restores the framebuffer, but not the viewport.
     */
    fun update(camera: Int, stMatrix: FloatArray, delay: Int): Int {
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, binding, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[0])
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(program)
        vertices.position(0)
        GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aPosition)
        vertices.position(2)
        GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
        GLES20.glEnableVertexAttribArray(aTexCoord)
        GLES20.glUniformMatrix4fv(uStMatrix, 1, false, stMatrix, 0)
        GLES20.glUniform1i(uCamera, 5)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE5)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, camera)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        val frame = ring.exchange(textures[0], delay, SystemClock.uptimeMillis())
        if (frame != 0) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbos[1])
            GLES20.glViewport(0, 0, width, height)
            ring.bind(frame)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, binding[0])
        return if (frame != 0) textures[1] else 0
    }

    fun release() {
        ring.release()
        GLES20.glDeleteProgram(program)
        GLES20.glDeleteFramebuffers(2, fbos, 0)
        GLES20.glDeleteTextures(2, textures, 0)
    }

    private companion object {
        val QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        const val VERTEX = """
            attribute vec4 aPosition;
            attribute vec2 aTexCoord;
            varying vec2 vTexCoord;
            void main() {
                gl_Position = aPosition;
                vTexCoord = aTexCoord;
            }
        """
        const val COPY = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTexCoord;
            uniform samplerExternalOES uCamera;
            uniform mat4 uStMatrix;
            void main() {
                gl_FragColor = texture2D(uCamera, (uStMatrix * vec4(vTexCoord, 0.0, 1.0)).xy);
            }
        """
    }
}
