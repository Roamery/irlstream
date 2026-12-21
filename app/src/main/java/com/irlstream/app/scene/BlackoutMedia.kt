package com.irlstream.app.scene

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.pedro.encoder.input.gl.render.filters.BaseFilterRender
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import java.io.File

/**
 * The user's own picture, GIF or video, shown full frame while the video is blacked out. [filters] go on top of
 * the scene in this order; [release] stops the video or animation. Still pictures are one image filter; GIFs and
 * animated WebPs are drawn into a [CameraLayerFilter]'s Surface on their own thread; videos play muted and looping
 * through a [MediaPlayer] into a [CameraLayerFilter], over a black frame (for the bars when it doesn't fill).
 */
class BlackoutMedia private constructor(val filters: List<BaseFilterRender>, private val onRelease: () -> Unit) {
    /** True when the picture never changes (the encoder then sends almost nothing). */
    var isStill = false
        private set

    fun release() = onRelease()

    companion object {
        private const val TAG = "stream"

        /**
         * Null when the file is gone or cannot be read as a picture. [frameW] x [frameH] is the size of the
         * pictures drawn here (aspect of the stream). [onError] runs on the main thread if a video cannot play.
         */
        fun create(
            path: String,
            video: Boolean,
            frameW: Int,
            frameH: Int,
            fill: Boolean,
            onError: () -> Unit,
        ): BlackoutMedia? {
            val file = File(path)
            if (!file.isFile) return null
            return try {
                if (video) video(file, frameW, frameH, fill, onError) else picture(file, frameW, frameH, fill)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot show the blackout media", e)
                null
            }
        }

        private fun fullFrame(bitmap: Bitmap) = ImageObjectFilterRender().apply {
            setImage(bitmap)
            setScale(100f, 100f)
            setPosition(0f, 0f)
        }

        /** Where a [w] x [h] picture goes in a [frameW] x [frameH] frame: centred, fitted or filling it. */
        private fun placement(w: Int, h: Int, frameW: Int, frameH: Int, fill: Boolean): RectF {
            val scale = if (fill) maxOf(frameW / w.toFloat(), frameH / h.toFloat()) else minOf(frameW / w.toFloat(), frameH / h.toFloat())
            val dw = w * scale
            val dh = h * scale
            return RectF((frameW - dw) / 2f, (frameH - dh) / 2f, (frameW + dw) / 2f, (frameH + dh) / 2f)
        }

        private fun picture(file: File, frameW: Int, frameH: Int, fill: Boolean): BlackoutMedia? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // ImageDecoder turns phone photos the right way up (EXIF) and knows animated GIF / WebP.
                val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longSide = maxOf(info.size.width, info.size.height)
                    if (longSide > 2 * frameW) decoder.setTargetSampleSize(longSide / frameW)
                }
                if (drawable is AnimatedImageDrawable) return animated(drawable, frameW, frameH, fill)
                return still(frameW, frameH) { canvas -> drawFitted(canvas, drawable, frameW, frameH, fill) }
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
            return still(frameW, frameH) { canvas ->
                canvas.drawBitmap(bitmap, null, placement(bitmap.width, bitmap.height, frameW, frameH, fill), null)
            }
        }

        private fun drawFitted(canvas: Canvas, drawable: Drawable, frameW: Int, frameH: Int, fill: Boolean) {
            val w = drawable.intrinsicWidth.coerceAtLeast(1)
            val h = drawable.intrinsicHeight.coerceAtLeast(1)
            val r = placement(w, h, frameW, frameH, fill)
            drawable.bounds = Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
            canvas.save()
            canvas.clipRect(0, 0, frameW, frameH)
            drawable.draw(canvas)
            canvas.restore()
        }

        private fun still(frameW: Int, frameH: Int, draw: (Canvas) -> Unit): BlackoutMedia {
            val bitmap = Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.BLACK)
            draw(canvas)
            return BlackoutMedia(listOf(fullFrame(bitmap))) {}.apply { isStill = true }
        }

        private fun animated(drawable: AnimatedImageDrawable, frameW: Int, frameH: Int, fill: Boolean): BlackoutMedia {
            drawable.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            val thread = HandlerThread("blackout-gif").apply { start() }
            val handler = Handler(thread.looper)
            val released = java.util.concurrent.atomic.AtomicBoolean(false)
            var surface: Surface? = null
            val tick = object : Runnable {
                override fun run() {
                    val s = surface ?: return
                    if (released.get()) return
                    try {
                        val canvas = s.lockCanvas(null)
                        canvas.drawColor(Color.BLACK)
                        drawFitted(canvas, drawable, frameW, frameH, fill)
                        s.unlockCanvasAndPost(canvas)
                    } catch (e: Exception) {
                        return // Surface gone with its filter
                    }
                    handler.postDelayed(this, 33)
                }
            }
            val filter = CameraLayerFilter(frameW, frameH) { s ->
                handler.post {
                    surface = s
                    drawable.start()
                    tick.run()
                }
            }
            filter.look = CameraLayerLook(0f, 0f, 1f, 1f)
            return BlackoutMedia(listOf(filter)) {
                released.set(true)
                handler.post { drawable.stop() }
                thread.quitSafely()
            }
        }

        private fun video(file: File, frameW: Int, frameH: Int, fill: Boolean, onError: () -> Unit): BlackoutMedia {
            val black = Bitmap.createBitmap(64, (64f * frameH / frameW).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                .apply { eraseColor(Color.BLACK) }
            val main = Handler(Looper.getMainLooper())
            var player: MediaPlayer? = null
            var released = false
            lateinit var layer: CameraLayerFilter
            // Size known once playing: fit with bars, or fill and cut the edges.
            val sizeListener = MediaPlayer.OnVideoSizeChangedListener { _, w, h ->
                if (w <= 0 || h <= 0) return@OnVideoSizeChangedListener
                val media = w / h.toFloat()
                val frame = frameW / frameH.toFloat()
                layer.look = when {
                    fill && media > frame -> ((1 - frame / media) / 2).let { c -> CameraLayerLook(0f, 0f, 1f, 1f, cropLeft = c, cropRight = c) }
                    fill -> ((1 - media / frame) / 2).let { c -> CameraLayerLook(0f, 0f, 1f, 1f, cropTop = c, cropBottom = c) }
                    media > frame -> (frame / media).let { hgt -> CameraLayerLook(0f, (1 - hgt) / 2, 1f, hgt) }
                    else -> (media / frame).let { wd -> CameraLayerLook((1 - wd) / 2, 0f, wd, 1f) }
                }
            }
            layer = CameraLayerFilter(1920, 1080) { s ->
                main.post {
                    if (released) return@post
                    player = try {
                        MediaPlayer().apply {
                            setDataSource(file.absolutePath)
                            setSurface(s)
                            isLooping = true
                            setVolume(0f, 0f) // the stream keeps the microphone (or camera) audio
                            setOnVideoSizeChangedListener(sizeListener)
                            setOnPreparedListener { it.start() }
                            setOnErrorListener { _, what, extra ->
                                Log.w(TAG, "Blackout video cannot play ($what/$extra)")
                                onError()
                                true
                            }
                            prepareAsync()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Blackout video cannot play", e)
                        onError()
                        null
                    }
                }
            }
            layer.look = CameraLayerLook(0f, 0f, 1f, 1f)
            return BlackoutMedia(listOf(fullFrame(black), layer)) {
                released = true
                player?.release()
                player = null
            }
        }
    }
}
