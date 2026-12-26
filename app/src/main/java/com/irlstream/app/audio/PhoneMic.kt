package com.irlstream.app.audio

import android.util.Log
import com.irlstream.app.ingest.INGEST_SAMPLE_RATE
import com.irlstream.app.sync.CameraSync
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.library.generic.GenericStream

private const val TAG = "stream"

/**
 * The phone microphone, and who runs it. While it is the stream's audio and the stream is running, RootEncoder
 * owns it. Otherwise it runs only to move its meter while the preview is on, and it has to be stopped before
 * RootEncoder touches audio: both changeAudioSource and prepareAudio re-create the source's recorder, which
 * breaks a running mic, and offline a running mic would make RootEncoder start the new source.
 */
class PhoneMic(private val sync: CameraSync) {
    /** Level of the phone microphone (silent while muted, like on air), for the meters on the main screen. */
    val levels = LevelMeter()

    val source by lazy {
        MicrophoneSource().apply {
            setAudioEffect(object : com.pedro.encoder.input.audio.CustomAudioEffect() {
                override fun process(pcmBuffer: ByteArray): ByteArray {
                    val channels = if (isStereo) 2 else 1
                    levels.feedInterleaved(pcmBuffer, 0, if (isMuted()) 0 else pcmBuffer.size, channels)
                    sync.micTrack.feedInterleaved(pcmBuffer, pcmBuffer.size, channels, INGEST_SAMPLE_RATE)
                    // Delayed to line up with the external cameras (see CameraSync); the meter and the measuring use it undelayed.
                    return sync.micDelay.process(pcmBuffer, channels)
                }
            })
        }
    }

    /** Takes the mic's sound while it is not the stream's audio, so its meter moves anyway. */
    private val discard = object : com.pedro.encoder.input.audio.GetMicrophoneData {
        override fun inputPCMData(frame: com.pedro.encoder.Frame) {}
    }

    val running: Boolean get() = source.isRunning()

    fun setMuted(muted: Boolean) {
        if (muted) source.mute() else source.unMute()
    }

    /**
     * Keeps the mic running while the preview is on, so its meter moves before going live and while a camera's
     * sound is on air. Starting the stream only swaps a running mic's receiver, so nothing restarts.
     */
    fun syncMeter(stream: GenericStream) {
        if (stream.isStreaming && stream.audioSource === source) return
        try {
            if (stream.isOnPreview) {
                if (!source.isRunning()) {
                    if (!source.created) source.init(INGEST_SAMPLE_RATE, true, false, false)
                    source.start(discard)
                }
            } else {
                stopMeter()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Mic meter unavailable", e)
        }
    }

    /** Before RootEncoder re-creates or takes over the source. */
    fun stopMeter() {
        if (source.isRunning()) source.stop()
    }
}
