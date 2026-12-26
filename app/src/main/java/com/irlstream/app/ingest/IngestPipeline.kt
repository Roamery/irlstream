package com.irlstream.app.ingest

import android.graphics.ImageFormat
import android.media.ImageReader
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "ingest"
const val INGEST_SAMPLE_RATE = 48000

/**
 * Turns an RTMP publisher's H.264/H.265 + AAC into decoded video on a Surface (the stream's OpenGL
 * input) and 48 kHz stereo PCM. Frames wait in a jitter buffer of [latencyMs] before decoding, like
 * Moblin's ingest latency setting, so Wi-Fi hiccups between camera and phone don't stutter the stream.
 * Everything runs on one handler thread, including the MediaCodec callbacks.
 *
 * With several cameras, every pipeline keeps decoding all the time: the one on air renders into the stream's
 * Surface, the others into a private off-screen Surface without rendering. Switching cameras just moves the
 * decoders' output ([setOutput]), so the new picture is there at once, without waiting for a keyframe.
 */
class IngestPipeline(
    @Volatile var latencyMs: Int,
    private val name: String = "ingest",
    private val onState: (connected: Boolean, info: String) -> Unit,
) : IngestSink {
    /** Receives decoded camera audio: 16-bit little-endian stereo PCM at [INGEST_SAMPLE_RATE]. */
    @Volatile var audioOut: ((ByteArray) -> Unit)? = null
    @Volatile var muted = false
    /** Level of this camera's sound (silent while muted, like on air), for the meters on the main screen. */
    val levels = com.irlstream.app.audio.LevelMeter()
    /** This camera's recent sound (on air or not, muted or not), for lining it up with the phone mic. */
    val sound = com.irlstream.app.sync.SoundTrack()
    /** Extra wait on top of [latencyMs], so a faster camera lines up with a slower one. */
    @Volatile var extraDelayMs: Int = 0

    private val thread = HandlerThread("decode-$name").apply { start() }
    private val handler = Handler(thread.looper)
    private val token = Any()

    /** The stream's Surface while this camera is on air, else null. */
    private var surface: Surface? = null
    /** Where the decoder points while off air; nothing is rendered into it. */
    private var offscreen: ImageReader? = null
    private var connected = false
    private var clockBase: Long? = null

    private var videoCodec: IngestCodec? = null
    private var parameterSets: List<ByteArray> = emptyList()
    private var videoDecoder: MediaCodec? = null
    private val freeVideoInputs = ArrayDeque<Int>()
    private val pendingVideo = ArrayDeque<VideoFrame>()
    private var needKeyframe = true
    private var renderedFrames = 0L
    private var width = 1920
    private var height = 1080
    private var fps = 0.0

    private var audioConfig: ByteArray? = null
    private var audioDecoder: MediaCodec? = null
    private val freeAudioInputs = ArrayDeque<Int>()
    private val pendingAudio = ArrayDeque<AudioFrame>()
    private var audioRate = INGEST_SAMPLE_RATE
    private var audioChannels = 2
    /** When a lost audio decoder may next be created again. */
    private var audioRetryAt = 0L

    private class VideoFrame(val ptsMs: Long, val keyframe: Boolean, val data: ByteArray)
    private class AudioFrame(val ptsMs: Long, val data: ByteArray)

    /**
     * Puts this camera on air (render into [s]) or off air (null). [done] runs on this pipeline's thread once
     * the decoder has let go of the previous Surface, so the caller can hand that Surface to another camera.
     */
    fun setOutput(s: Surface?, done: (() -> Unit)? = null) = handler.post {
        if (s !== surface) {
            Log.i(TAG, "$name ${if (s == null) "off air" else "on air"}")
            surface = s
            val decoder = videoDecoder
            if (decoder != null) {
                try {
                    decoder.setOutputSurface(outputSurface())
                } catch (e: Exception) {
                    Log.w(TAG, "$name: cannot move decoder output, restarting it at the next keyframe", e)
                    releaseVideoDecoder()
                }
            }
        }
        done?.invoke()
    }

    /** Moves the decoder off [s] if it renders there; [done] runs on this pipeline's thread afterwards. */
    fun leave(s: Surface, done: () -> Unit) = handler.post {
        if (surface === s) {
            surface = null
            Log.i(TAG, "$name off air (source stopped)")
            videoDecoder?.let { decoder ->
                try {
                    decoder.setOutputSurface(outputSurface())
                } catch (e: Exception) {
                    releaseVideoDecoder()
                }
            }
        }
        done()
    }

    private fun outputSurface(): Surface = surface ?: (offscreen ?: ImageReader.newInstance(
        1920, 1080, ImageFormat.PRIVATE, 2,
    ).also { offscreen = it }).surface

    fun release() {
        handler.post {
            handler.removeCallbacks(statsTick)
            resetAll()
            offscreen?.close()
            offscreen = null
            thread.quitSafely()
        }
    }

    // --- IngestSink (connection thread) ---

    override fun onPublishStart(remote: String, streamName: String) {
        handler.post {
            resetAll()
            connected = true
            publishState()
        }
    }

    override fun onPublishEnd() {
        handler.post {
            resetAll()
            connected = false
            publishState()
        }
    }

    override fun onMetadata(width: Int, height: Int, fps: Double) {
        handler.post {
            if (width > 0 && height > 0) { this.width = width; this.height = height }
            this.fps = fps
            publishState()
        }
    }

    override fun onVideoConfig(codec: IngestCodec, parameterSets: List<ByteArray>) {
        handler.post {
            val changed = codec != videoCodec || parameterSets.size != this.parameterSets.size ||
                parameterSets.zip(this.parameterSets).any { (a, b) -> !a.contentEquals(b) }
            if (!changed) return@post
            Log.i(TAG, "Video config: $codec, ${parameterSets.size} parameter sets")
            videoCodec = codec
            this.parameterSets = parameterSets
            releaseVideoDecoder()
            publishState()
        }
    }

    override fun onVideoFrame(dtsMs: Long, ptsMs: Long, keyframe: Boolean, annexB: ByteArray) {
        handler.post {
            statFrames++
            statBytes += annexB.size
            schedule(dtsMs) { feedVideo(VideoFrame(ptsMs, keyframe, annexB)) }
        }
    }

    // --- measured frame rate and bitrate of what the camera really sends ---

    private var statFrames = 0
    private var statBytes = 0L
    private var statSince = SystemClock.uptimeMillis()
    private var measuredFps = 0.0
    private var measuredKbps = 0L
    private val statsTick = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val elapsed = (now - statSince).coerceAtLeast(1)
            if (elapsed >= 2000) {
                val fpsNow = statFrames * 1000.0 / elapsed
                val kbpsNow = statBytes * 8 / elapsed
                statFrames = 0
                statBytes = 0
                statSince = now
                if (connected && (Math.round(fpsNow) != Math.round(measuredFps) || kotlin.math.abs(kbpsNow - measuredKbps) > 200)) {
                    measuredFps = fpsNow
                    measuredKbps = kbpsNow
                    Log.i(TAG, "Measured %.1f fps, %d kbps".format(fpsNow, kbpsNow))
                    publishState()
                }
            }
            handler.postDelayed(this, 500)
        }
    }

    init {
        handler.post(statsTick)
    }

    override fun onAudioConfig(audioSpecificConfig: ByteArray) {
        handler.post {
            if (audioConfig?.contentEquals(audioSpecificConfig) == true) return@post
            audioConfig = audioSpecificConfig
            releaseAudioDecoder()
            createAudioDecoder()
        }
    }

    override fun onAudioFrame(ptsMs: Long, aac: ByteArray) {
        handler.post { schedule(ptsMs) { feedAudio(AudioFrame(ptsMs, aac)) } }
    }

    // --- jitter buffer ---

    /** Earliest arrival relative to the camera clock (now - timestamp), per second of the last ten. */
    private val arrivalMins = ArrayDeque<LongArray>()
    private var lastAdjustMs = 0L

    private fun schedule(tsMs: Long, action: () -> Unit) {
        val now = SystemClock.uptimeMillis()
        val target = latencyMs + extraDelayMs
        val offset = now - tsMs
        val second = now / 1000
        val last = arrivalMins.lastOrNull()
        if (last != null && last[0] == second) last[1] = minOf(last[1], offset) else arrivalMins.addLast(longArrayOf(second, offset))
        while (arrivalMins.size > 10) arrivalMins.removeFirst()
        var base = clockBase
        // (Re)anchor on the first frame, and when the camera's clock jumps or we fall far behind.
        if (base == null || base + tsMs < now - 1000 || base + tsMs > now + target + 3000) {
            base = now + target - tsMs
            arrivalMins.clear()
            arrivalMins.addLast(longArrayOf(second, offset))
        } else if (now - lastAdjustMs >= 100) {
            // Keep the buffer at `target` above the quickest arrival of the last seconds: a late first frame (a burst
            // at connect) no longer adds lag for good, and a changed extra delay is reached gently.
            // At most 5 ms per 100 ms, so frames stay in order.
            lastAdjustMs = now
            val ideal = arrivalMins.minOf { it[1] } + target
            val diff = ideal - base
            if (kotlin.math.abs(diff) > 8) base += diff.coerceIn(-5, 5)
        }
        clockBase = base
        appliedBufferMs = (base - arrivalMins.minOf { it[1] }).toInt()
        handler.postAtTime({ action() }, token, base + tsMs)
    }

    /** The wait in effect right now, buffer plus extra (it moves towards [bufferMs] gently), for measuring a camera's own lag. */
    @Volatile var appliedBufferMs: Int = 0
        private set

    /** How long frames now wait between arriving and being shown, at best (the camera buffer plus extra delay). */
    val bufferMs: Int get() = latencyMs + extraDelayMs

    private fun resetAll() {
        handler.removeCallbacksAndMessages(token)
        clockBase = null
        arrivalMins.clear()
        sound.clear()
        releaseVideoDecoder()
        releaseAudioDecoder()
        videoCodec = null
        parameterSets = emptyList()
        audioConfig = null
        audioRetryAt = 0L
        fps = 0.0
        measuredFps = 0.0
        measuredKbps = 0
        statFrames = 0
        statBytes = 0
        statSince = SystemClock.uptimeMillis()
    }

    private fun publishState() {
        val info = buildString {
            videoCodec?.let { append(if (it == IngestCodec.H264) "H.264 " else "H.265 ") }
            append("${width}×$height")
            when {
                measuredFps > 0 -> append(" · %.0f fps · %.1f Mbps".format(measuredFps, measuredKbps / 1000.0))
                fps > 0 -> append(" · %.0f fps".format(fps))
            }
        }
        onState(connected, info)
    }

    // --- video ---

    private fun feedVideo(frame: VideoFrame) {
        if (videoDecoder == null) {
            if (!frame.keyframe || videoCodec == null) return
            createVideoDecoder() ?: return
        }
        if (needKeyframe) {
            if (!frame.keyframe) return
            needKeyframe = false
        }
        pendingVideo.addLast(frame)
        if (pendingVideo.size > 90) {
            Log.w(TAG, "Video decoder is not keeping up; waiting for next keyframe")
            pendingVideo.clear()
            needKeyframe = true
            return
        }
        drainVideo()
    }

    private fun drainVideo() {
        val decoder = videoDecoder ?: return
        while (pendingVideo.isNotEmpty() && freeVideoInputs.isNotEmpty()) {
            val frame = pendingVideo.removeFirst()
            val index = freeVideoInputs.removeFirst()
            try {
                val buf = decoder.getInputBuffer(index) ?: continue
                if (frame.data.size > buf.capacity()) {
                    decoder.queueInputBuffer(index, 0, 0, frame.ptsMs * 1000, 0)
                    continue
                }
                buf.clear()
                buf.put(frame.data)
                val flags = if (frame.keyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                decoder.queueInputBuffer(index, 0, frame.data.size, frame.ptsMs * 1000, flags)
            } catch (e: Exception) {
                Log.w(TAG, "Video decode failed", e)
                releaseVideoDecoder()
                return
            }
        }
    }

    private fun createVideoDecoder(): MediaCodec? {
        val codec = videoCodec ?: return null
        val out = outputSurface()
        return try {
            val format = MediaFormat.createVideoFormat(codec.mime, width, height)
            if (codec == IngestCodec.H264) {
                val sps = parameterSets.filter { (it[4].toInt() and 0x1f) == 7 }
                val pps = parameterSets.filter { (it[4].toInt() and 0x1f) == 8 }
                if (sps.isNotEmpty()) format.setByteBuffer("csd-0", ByteBuffer.wrap(sps.reduce { a, b -> a + b }))
                if (pps.isNotEmpty()) format.setByteBuffer("csd-1", ByteBuffer.wrap(pps.reduce { a, b -> a + b }))
            } else if (parameterSets.isNotEmpty()) {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(parameterSets.reduce { a, b -> a + b }))
            }
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1024 * 1024)
            if (Build.VERSION.SDK_INT >= 30) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            val decoder = MediaCodec.createDecoderByType(codec.mime)
            decoder.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
                    if (c !== videoDecoder) return
                    freeVideoInputs.addLast(index)
                    drainVideo()
                }

                override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (c !== videoDecoder) return
                    runCatching { c.releaseOutputBuffer(index, surface != null) }
                    if (++renderedFrames % 300 == 1L) Log.d(TAG, "Rendered $renderedFrames frames, ${info.size} bytes")
                }

                override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                    if (c !== videoDecoder) return
                    Log.w(TAG, "Video decoder error", e)
                    releaseVideoDecoder()
                }

                override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
                    if (c !== videoDecoder) return
                    val w = format.getInteger(MediaFormat.KEY_WIDTH)
                    val h = format.getInteger(MediaFormat.KEY_HEIGHT)
                    if (w > 0 && h > 0) { width = w; height = h; publishState() }
                }
            }, handler)
            decoder.configure(format, out, null, 0)
            decoder.start()
            videoDecoder = decoder
            needKeyframe = true
            Log.i(TAG, "Video decoder started: ${decoder.name}")
            decoder
        } catch (e: Exception) {
            Log.w(TAG, "Cannot create video decoder", e)
            null
        }
    }

    private fun releaseVideoDecoder() {
        val decoder = videoDecoder ?: return
        videoDecoder = null
        freeVideoInputs.clear()
        pendingVideo.clear()
        needKeyframe = true
        runCatching { decoder.stop() }
        runCatching { decoder.release() }
    }

    // --- audio ---

    private fun createAudioDecoder() {
        val asc = audioConfig ?: return
        if (asc.size < 2) return
        try {
            val freqIndex = ((asc[0].toInt() and 0x07) shl 1) or ((asc[1].toInt() and 0xff) shr 7)
            val rate = AAC_RATES.getOrNull(freqIndex) ?: INGEST_SAMPLE_RATE
            val channels = ((asc[1].toInt() and 0x78) shr 3).coerceIn(1, 2)
            audioRate = rate
            audioChannels = channels
            val format = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, channels)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
            format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
            val decoder = MediaCodec.createDecoderByType("audio/mp4a-latm")
            decoder.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
                    if (c !== audioDecoder) return
                    freeAudioInputs.addLast(index)
                    drainAudio()
                }

                override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (c !== audioDecoder) return
                    try {
                        val buf = c.getOutputBuffer(index)
                        if (buf != null && info.size > 0) {
                            buf.position(info.offset).limit(info.offset + info.size)
                            deliverPcm(buf.slice().order(ByteOrder.LITTLE_ENDIAN))
                        }
                        c.releaseOutputBuffer(index, false)
                    } catch (e: Exception) {
                        Log.w(TAG, "Audio output failed", e)
                    }
                }

                override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                    if (c !== audioDecoder) return
                    Log.w(TAG, "Audio decoder error", e)
                    releaseAudioDecoder()
                }

                override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
                    if (c !== audioDecoder) return
                    audioRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    audioChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }, handler)
            decoder.configure(format, null, null, 0)
            decoder.start()
            audioDecoder = decoder
            Log.i(TAG, "Audio decoder started: $rate Hz, $channels ch")
        } catch (e: Exception) {
            Log.w(TAG, "Cannot create audio decoder", e)
        }
    }

    private fun feedAudio(frame: AudioFrame) {
        if (audioDecoder == null) {
            // Lost to an error: the camera sends its config only once, so create it again from the one we have.
            val now = SystemClock.uptimeMillis()
            if (audioConfig == null || now < audioRetryAt) return
            audioRetryAt = now + 1000
            createAudioDecoder()
            if (audioDecoder == null) return
        }
        pendingAudio.addLast(frame)
        if (pendingAudio.size > 100) pendingAudio.removeFirst()
        drainAudio()
    }

    private fun drainAudio() {
        val decoder = audioDecoder ?: return
        while (pendingAudio.isNotEmpty() && freeAudioInputs.isNotEmpty()) {
            val frame = pendingAudio.removeFirst()
            val index = freeAudioInputs.removeFirst()
            try {
                val buf = decoder.getInputBuffer(index) ?: continue
                buf.clear()
                val n = minOf(frame.data.size, buf.capacity())
                buf.put(frame.data, 0, n)
                decoder.queueInputBuffer(index, 0, n, frame.ptsMs * 1000, 0)
            } catch (e: Exception) {
                Log.w(TAG, "Audio decode failed", e)
                releaseAudioDecoder()
                return
            }
        }
    }

    private fun releaseAudioDecoder() {
        val decoder = audioDecoder ?: return
        audioDecoder = null
        freeAudioInputs.clear()
        pendingAudio.clear()
        runCatching { decoder.stop() }
        runCatching { decoder.release() }
    }

    /** Converts decoded PCM to 48 kHz stereo (linear resampling, channel up/down mix) and hands it on. */
    private fun deliverPcm(pcm: ByteBuffer) {
        val channels = audioChannels.coerceAtLeast(1)
        val frames = pcm.remaining() / 2 / channels
        if (frames == 0) return
        val left = ShortArray(frames)
        val right = ShortArray(frames)
        val shorts = pcm.asShortBuffer()
        for (i in 0 until frames) {
            val l = shorts.get(i * channels)
            left[i] = l
            right[i] = if (channels >= 2) shorts.get(i * channels + 1) else l
        }
        sound.feed(left, right, frames, audioRate)
        levels.feed(left, right, if (muted) 0 else frames)
        val sink = audioOut ?: return
        val outFrames = if (audioRate == INGEST_SAMPLE_RATE) frames
        else (frames.toLong() * INGEST_SAMPLE_RATE / audioRate).toInt()
        val out = ByteArray(outFrames * 4)
        if (!muted) {
            val step = audioRate.toDouble() / INGEST_SAMPLE_RATE
            for (i in 0 until outFrames) {
                val pos = i * step
                val i0 = pos.toInt().coerceAtMost(frames - 1)
                val i1 = (i0 + 1).coerceAtMost(frames - 1)
                val f = pos - i0
                val l = (left[i0] + (left[i1] - left[i0]) * f).toInt()
                val r = (right[i0] + (right[i1] - right[i0]) * f).toInt()
                out[i * 4] = l.toByte(); out[i * 4 + 1] = (l shr 8).toByte()
                out[i * 4 + 2] = r.toByte(); out[i * 4 + 3] = (r shr 8).toByte()
            }
        }
        sink(out)
    }

    companion object {
        private val AAC_RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}
